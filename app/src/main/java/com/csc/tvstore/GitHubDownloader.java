package com.csc.tvstore;

import android.content.Context;
import android.text.TextUtils;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * GitHub 下载加速：
 * 默认直连 github.com，失败（超时 / 403 / 半截文件）再依次回退到国内镜像；
 * 也可以在界面上手动锁定某个通道（或强制直连）。
 *
 * 镜像规则统一是「前缀 + 原始 URL」，例如：
 * https://ghfast.top/https://github.com/.../PushTV_v1.7.2.apk
 */
public final class GitHubDownloader {

    /** 国内常用 GitHub 加速前缀，按经验速度排序。 */
    public static final String[] MIRRORS = {
            "https://gh-proxy.com/",      // 实测能代理 api.github.com 与 release 资产
            "https://ghfast.top/",
            "https://ghproxy.net/",
            "https://ghproxy.cc/",
            "https://mirror.ghproxy.com/"
    };

    public static final String MODE_AUTO = "auto";
    public static final String MODE_DIRECT = "direct";
    /** 手动锁定某个镜像，格式 mirror:序号 */
    public static final String MODE_MIRROR = "mirror:";

    /** 自动模式下的测速结果缓存：同一个会话内不再重复测。 */
    private static volatile String autoChannel;
    private static volatile long autoChannelAt;
    private static final long AUTO_TTL_MS = 30L * 60 * 1000;
    /** 测速用的小文件：github.com 上的 robots.txt，几百字节，代价可忽略。 */
    private static final String PROBE_URL = "https://github.com/robots.txt";

    private GitHubDownloader() {
    }

    public static String mode(Context context) {
        String mode = PreferenceStore.getGhChannel(context);
        return TextUtils.isEmpty(mode) ? MODE_AUTO : mode;
    }

    public static void setMode(Context context, String mode) {
        PreferenceStore.setGhChannel(context, mode);
    }

    /** 界面上显示当前通道的文字，例如「自动（直连优先）」「直连」「镜像 ghfast.top」。 */
    public static String modeLabel(Context context) {
        String mode = mode(context);
        if (MODE_AUTO.equals(mode)) {
            String probed = autoChannelLabel();
            return "直连".equals(probed)
                    ? "自动（直连优先，失败走镜像）"
                    : "自动（已选 " + probed + "，失败自动换）";
        }
        if (MODE_DIRECT.equals(mode)) {
            return "直连 github.com";
        }
        if (mode.startsWith(MODE_MIRROR)) {
            int index = parseMirrorIndex(mode);
            if (index >= 0 && index < MIRRORS.length) {
                return "镜像 " + hostOf(MIRRORS[index]);
            }
        }
        return "自动（直连优先，失败走镜像）";
    }

    public static int parseMirrorIndex(String mode) {
        if (mode == null || !mode.startsWith(MODE_MIRROR)) {
            return -1;
        }
        try {
            return Integer.parseInt(mode.substring(MODE_MIRROR.length()));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        String stripped = url.replaceFirst("https://", "").replaceFirst("http://", "");
        int slash = stripped.indexOf('/');
        return slash > 0 ? stripped.substring(0, slash) : stripped;
    }

    /** 按当前通道设置给出候选 URL 顺序（直连 / 指定镜像 / 测速最佳 + 直连 + 其余镜像）。 */
    private static volatile OkHttpClient probeClientCache;
    private static volatile OkHttpClient downloadClientCache;

    /** 测速专用：短超时，共享连接池。 */
    private static OkHttpClient probeClient() {
        OkHttpClient current = probeClientCache;
        if (current == null) {
            synchronized (GitHubDownloader.class) {
                if (probeClientCache == null) {
                    probeClientCache = new OkHttpClient.Builder()
                            .connectTimeout(4, TimeUnit.SECONDS)
                            .readTimeout(6, TimeUnit.SECONDS)
                            .build();
                }
                current = probeClientCache;
            }
        }
        return current;
    }

    /** 下载专用：长读超时，共享连接池。 */
    private static OkHttpClient downloadClient() {
        OkHttpClient current = downloadClientCache;
        if (current == null) {
            synchronized (GitHubDownloader.class) {
                if (downloadClientCache == null) {
                    downloadClientCache = new OkHttpClient.Builder()
                            .connectTimeout(15, TimeUnit.SECONDS)
                            .readTimeout(45, TimeUnit.SECONDS)
                            .retryOnConnectionFailure(true)
                            .build();
                }
                current = downloadClientCache;
            }
        }
        return current;
    }

    public static List<String> candidates(Context context, String url) {
        List<String> list = new ArrayList<>();
        String mode = mode(context);
        if (MODE_DIRECT.equals(mode)) {
            list.add(url);
            return list;
        }
        if (mode.startsWith(MODE_MIRROR)) {
            int index = parseMirrorIndex(mode);
            if (index >= 0 && index < MIRRORS.length) {
                list.add(MIRRORS[index] + url);
            }
            list.add(url);
            return list;
        }
        // 自动：先放测速选出来的通道，再直连，最后其余镜像
        String best = autoChannel;
        if (best != null && System.currentTimeMillis() - autoChannelAt < AUTO_TTL_MS) {
            list.add(best + url);
        }
        list.add(url);
        for (String mirror : MIRRORS) {
            if (best != null && best.equals(mirror)) {
                continue;
            }
            list.add(mirror + url);
        }
        return list;
    }

    /** 一次测速：并发测直连与全部镜像，取最快返回的作为自动模式的优先通道。 */
    public static void probeAutoChannel(Context context) {
        final String[] prefixes = new String[MIRRORS.length + 1];
        prefixes[0] = "";
        System.arraycopy(MIRRORS, 0, prefixes, 1, MIRRORS.length);
        final long[] elapsed = new long[prefixes.length];
        final boolean[] done = new boolean[prefixes.length];
        java.util.concurrent.ExecutorService pool =
                java.util.concurrent.Executors.newFixedThreadPool(prefixes.length);
        final java.util.concurrent.CountDownLatch latch =
                new java.util.concurrent.CountDownLatch(prefixes.length);
        for (int i = 0; i < prefixes.length; i++) {
            final int index = i;
            pool.execute(() -> {
                long start = System.currentTimeMillis();
                try {
                    OkHttpClient client = probeClient();
                    Request request = new Request.Builder()
                            .url(prefixes[index] + PROBE_URL)
                            .header("Range", "bytes=0-0")
                            .header("User-Agent", "TVStore/" + BuildConfig.VERSION_NAME)
                            .build();
                    try (Response response = client.newCall(request).execute()) {
                        if (response.isSuccessful() || response.code() == 206) {
                            elapsed[index] = System.currentTimeMillis() - start;
                            done[index] = true;
                        }
                    }
                } catch (Exception ignored) {
                    // 该通道不可用，保持 done=false
                } finally {
                    latch.countDown();
                }
            });
        }
        try {
            latch.await(8, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        pool.shutdownNow();
        int bestIndex = -1;
        long bestMs = Long.MAX_VALUE;
        for (int i = 0; i < prefixes.length; i++) {
            if (done[i] && elapsed[i] < bestMs) {
                bestMs = elapsed[i];
                bestIndex = i;
            }
        }
        if (bestIndex >= 0) {
            autoChannel = prefixes[bestIndex];
            autoChannelAt = System.currentTimeMillis();
        }
    }

    /** 自动模式当前选中的通道名（未测速时返回"直连"）。 */
    public static String autoChannelLabel() {
        if (autoChannel == null || System.currentTimeMillis() - autoChannelAt >= AUTO_TTL_MS) {
            return "直连";
        }
        if (autoChannel.isEmpty()) {
            return "直连";
        }
        return hostOf(autoChannel);
    }

    /** 清掉测速缓存，下次下载重新选。 */
    public static void clearProbeCache() {
        autoChannel = null;
        autoChannelAt = 0;
    }

    /** 候选 URL 对应的可读名称，用于错误提示。 */
    public static String labelOf(String originalUrl, String candidate) {
        if (candidate.equals(originalUrl)) {
            return "直连";
        }
        for (String mirror : MIRRORS) {
            if (candidate.equals(mirror + originalUrl)) {
                return "镜像 " + hostOf(mirror);
            }
        }
        return "镜像";
    }

    /**
     * 按当前通道把安装包下载到 dest。失败会把每个尝试过的通道写进异常消息，方便排查。
     *
     * @param expectedSize 资产大小，>0 时用来校验下载是否完整（镜像截断能及时发现）
     */
    public static void download(Context context, String url, File dest, long expectedSize,
                                WebDavClient.ProgressListener listener) throws IOException {
        download(context, url, dest, expectedSize, listener, null);
    }

    /** 取消标记：返回 true 时下载立刻中止，当前半成品文件会被删掉。 */
    public interface Cancel {
        boolean isCancelled();
    }

    /** 用户主动取消：跟普通失败区分开，不再换通道重试。 */
    public static final class CancelException extends IOException {
        public CancelException() {
            super("已取消下载");
        }
    }

    public static void download(Context context, String url, File dest, long expectedSize,
                                WebDavClient.ProgressListener listener, Cancel cancel)
            throws IOException {
        List<String> candidates = candidates(context, url);
        IOException lastError = null;
        List<String> failures = new ArrayList<>();
        for (int i = 0; i < candidates.size(); i++) {
            String candidate = candidates.get(i);
            try {
                fetch(context, candidate, dest, expectedSize, listener, cancel);
                return;
            } catch (CancelException e) {
                if (dest.exists() && !dest.delete()) {
                    // 删不掉也无所谓，下次下载会覆盖
                }
                throw e;
            } catch (IOException e) {
                lastError = e;
                failures.add(labelOf(url, candidate) + "：" + describe(e));
                // 单个通道失败不影响下一次尝试，半截文件删掉再重来
                if (dest.exists() && !dest.delete()) {
                    // 删不掉也别当成成功
                }
            }
        }
        throw new IOException("全部通道均失败（" + TextUtils.join("；", failures) + "）", lastError);
    }

    private static void fetch(Context context, String url, File dest, long expectedSize,
                              WebDavClient.ProgressListener listener, Cancel cancel)
            throws IOException {
        OkHttpClient client = downloadClient();
        Request request = new Request.Builder()
                .url(url)
                .header("User-Agent", "TVStore/" + BuildConfig.VERSION_NAME)
                .build();
        try (Response response = client.newCall(request).execute()) {
            if (!response.isSuccessful() || response.body() == null) {
                throw new IOException("HTTP " + response.code());
            }
            long total = response.body().contentLength() > 0
                    ? response.body().contentLength() : expectedSize;
            InputStream input = response.body().byteStream();
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("无法创建下载目录：" + parent.getAbsolutePath());
            }
            FileOutputStream output = new FileOutputStream(dest);
            long done = 0;
            long lastNotify = 0;
            try {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    if (cancel != null && cancel.isCancelled()) {
                        throw new CancelException();
                    }
                    output.write(buffer, 0, read);
                    done += read;
                    if (listener != null && (done - lastNotify >= 256 * 1024 || done == total)) {
                        lastNotify = done;
                        listener.onProgress(done, total);
                    }
                }
                output.flush();
            } finally {
                try {
                    output.close();
                } catch (IOException ignored) {
                    // 关闭失败不掩盖主异常
                }
                try {
                    input.close();
                } catch (IOException ignored) {
                    // 同上
                }
            }
            if (done <= 0) {
                throw new IOException("下载到 0 字节");
            }
            // 镜像截断时长度会短于资产声明，按未完成处理，换下一个通道
            if (expectedSize > 0 && done < expectedSize) {
                throw new IOException("文件不完整（" + done + "/" + expectedSize + " 字节）");
            }
        }
    }

    private static String describe(Exception e) {
        String message = e.getMessage();
        return TextUtils.isEmpty(message) ? e.getClass().getSimpleName() : message;
    }
}
