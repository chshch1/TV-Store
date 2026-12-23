package com.csc.tvstore;

import android.text.TextUtils;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 远端 / 本地 APK 的版本探测与下载。
 *
 * 版本探测只读三小段字节（APK 尾部 EOCD + 中央目录 + AndroidManifest.xml），
 * 一个 25MB 的包通常只走 150~250KB 流量，电视盒子上也不会卡。
 */
public final class RemoteApk {

    private static final String UA = "Mozilla/5.0 (Linux; Android 9; SmartTV) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    public interface Progress {
        void onProgress(long done, long total);
    }

    public interface Cancel {
        boolean isCancelled();
    }

    public static final class CancelException extends IOException {
        CancelException() {
            super("已取消下载");
        }
    }

    /** 服务器忽略 Range 头、返回整包时抛这个，让上层给“无法只读版本”的提示而不是下载整包。 */
    public static final class NoRangeException extends IOException {
        NoRangeException(String message) {
            super(message);
        }
    }

    private static OkHttpClient client;

    private RemoteApk() {
    }

    private static synchronized OkHttpClient client() {
        if (client == null) {
            client = new OkHttpClient.Builder()
                    .followRedirects(true)
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(40, TimeUnit.SECONDS)
                    .callTimeout(35, TimeUnit.SECONDS)
                    .build();
        }
        return client;
    }

    /** 读远端 APK 的包名 / versionName / versionCode。 */
    public static ApkVersionProbe.Info probeUrl(String url) throws IOException {
        return probeUrl(url, null);
    }

    /** 带 Referer 的探测：蓝奏直链必须带分享页 Referer。 */
    public static ApkVersionProbe.Info probeUrl(String url, String referer) throws IOException {
        return probeUrl(url, referer, null, null);
    }

    /** 完整版：可指定 UA / Cookie，用来对齐网盘会话。 */
    public static ApkVersionProbe.Info probeUrl(String url, String referer, String ua, String cookie)
            throws IOException {
        return ApkVersionProbe.probe(new HttpSource(url, referer, ua, cookie));
    }

    /** 读本地 APK 的版本信息（下载完之后再比对用）。 */
    public static ApkVersionProbe.Info probeFile(File file) throws IOException {
        if (file == null || !file.isFile()) {
            throw new IOException("文件不存在");
        }
        final RandomAccessFile raf = new RandomAccessFile(file, "r");
        try {
            final long length = raf.length();
            return ApkVersionProbe.probe(new ApkVersionProbe.RangeSource() {
                @Override
                public long length() {
                    return length;
                }

                @Override
                public byte[] read(long start, long endInclusive) throws IOException {
                    int size = (int) Math.min(Integer.MAX_VALUE, endInclusive - start + 1);
                    byte[] buffer = new byte[size];
                    raf.seek(start);
                    raf.readFully(buffer);
                    return buffer;
                }
            });
        } finally {
            try {
                raf.close();
            } catch (IOException ignored) {
                // 关不掉不影响结果
            }
        }
    }

    /** 下载到 dest。遇到蓝奏风控页（HTML）会直接给出可读的失败原因。 */
    public static void download(String url, File dest, Progress progress, Cancel cancel)
            throws IOException, NoRangeException, CancelException {
        download(url, dest, progress, cancel, null, null);
    }

    public static void download(String url, File dest, Progress progress, Cancel cancel,
                                String referer)
            throws IOException {
        download(url, dest, progress, cancel, referer, null);
    }

    /**
     * 带 Referer / Cookie 的下载。蓝奏的下载域会先回一张 acw_sc__v2 挑战页，
     * 这里就地解出来带上 cookie 再请求一次，省得整个流程重来。
     */
    public static void download(String url, File dest, Progress progress, Cancel cancel,
                                String referer, String cookie)
            throws IOException {
        Response response = open(url, referer, cookie);
        try {
            if (!response.isSuccessful()) {
                throw new IOException("HTTP " + response.code());
            }
            ResponseBody body = response.body();
            if (body == null) {
                throw new IOException("服务器没有返回内容");
            }
            String type = body.contentType() == null ? "" : body.contentType().toString();
            if (type.contains("text/html")) {
                String html = body.string();
                String acw = AcwSolver.cookieFrom(html);
                response.close();
                if (acw == null) {
                    if (html.contains("需要验证后下载文件") || html.contains("网络异常")) {
                        throw new IOException("蓝奏要求人工验证（系统判定网络异常），请用浏览器打开分享页下载");
                    }
                    throw new IOException("下载被拦：服务器返回的是网页（蓝奏云对机房/代理 IP 有风控，家庭宽带下再试）");
                }
                String merged = TextUtils.isEmpty(cookie) ? acw : cookie + "; " + acw;
                response = open(url, referer, merged);
                if (!response.isSuccessful()) {
                    throw new IOException("HTTP " + response.code());
                }
                body = response.body();
                if (body == null) {
                    throw new IOException("服务器没有返回内容");
                }
                type = body.contentType() == null ? "" : body.contentType().toString();
                if (type.contains("text/html")) {
                    Trace.add("下载 " + NetDiskReleaseFetcher.shortUrl(url) + " → 仍是网页，判定被拦");
                    throw new IOException("蓝奏要求人工验证（系统判定网络异常），请用浏览器打开分享页下载");
                }
            }
            long total = body.contentLength();
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs()) {
                throw new IOException("无法创建下载目录");
            }
            InputStream in = body.byteStream();
            java.io.FileOutputStream out = new java.io.FileOutputStream(dest);
            try {
                byte[] buffer = new byte[64 * 1024];
                long done = 0;
                int read;
                while ((read = in.read(buffer)) != -1) {
                    if (cancel != null && cancel.isCancelled()) {
                        throw new CancelException();
                    }
                    out.write(buffer, 0, read);
                    done += read;
                    if (progress != null) {
                        progress.onProgress(done, total);
                    }
                }
            } finally {
                try {
                    out.close();
                } catch (IOException ignored) {
                    // 关不掉不影响结果
                }
                in.close();
            }
            if (total > 0 && dest.length() != total) {
                throw new IOException(String.format(Locale.ROOT,
                        "下载不完整（%d / %d 字节）", dest.length(), total));
            }
        } catch (IOException e) {
            if (dest.exists() && !dest.delete()) {
                // 删不掉就留着，下次下载会覆盖
            }
            throw e;
        } finally {
            response.close();
        }
    }

    private static Response open(String url, String referer, String cookie) throws IOException {
        Request.Builder builder = new Request.Builder()
                .url(url)
                .header("User-Agent", UA)
                .header("Referer", TextUtils.isEmpty(referer) ? url : referer)
                .header("Accept", "*/*");
        if (!TextUtils.isEmpty(cookie)) {
            builder.header("Cookie", cookie);
        }
        return client().newCall(builder.build()).execute();
    }

    /** 从直链里猜一个文件名（路径最后一段，去掉查询串）。 */
    public static String fileNameOf(String url) {
        if (url == null) {
            return "download.apk";
        }
        String path = url;
        int query = path.indexOf('?');
        if (query >= 0) {
            path = path.substring(0, query);
        }
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        return name.isEmpty() ? "download.apk" : name;
    }

    /** HTTP Range 版 RangeSource：只取需要的字节段。 */
    private static final class HttpSource implements ApkVersionProbe.RangeSource {
        private final String url;
        private final String referer;
        private final String ua;
        private String cookie;
        private int acwTries;
        private long length = -1;

        HttpSource(String url) {
            this(url, null);
        }

        HttpSource(String url, String referer) {
            this(url, referer, null, null);
        }

        HttpSource(String url, String referer, String ua, String cookie) {
            this.url = url;
            this.referer = referer;
            this.ua = TextUtils.isEmpty(ua) ? UA : ua;
            this.cookie = cookie;
        }

        /** 蓝奏直链要带分享页 Referer，否则回的是防盗链网页。 */
        private Request.Builder req() {
            Request.Builder b = new Request.Builder().url(url).header("User-Agent", ua);
            if (!TextUtils.isEmpty(referer)) {
                b.header("Referer", referer);
            }
            if (!TextUtils.isEmpty(cookie)) {
                b.header("Cookie", cookie);
            }
            return b;
        }

        @Override
        public long length() throws IOException {
            if (length >= 0) {
                return length;
            }
            // 先试 HEAD；CDN 常把 HEAD 关掉，失败再退到 Range: bytes=0-0 读 Content-Range
            try {
                Response response = client().newCall(req().head().build()).execute();
                try {
                    if (response.isSuccessful()) {
                        String type = response.body() == null || response.body().contentType() == null
                                ? "" : response.body().contentType().toString();
                        long size = type.contains("text/html") || response.body() == null
                                ? -1 : response.body().contentLength();
                        String range = response.header("Content-Range");
                        if (size <= 0 && range != null) {
                            size = totalOf(range);
                        }
                        if (size > 0) {
                            length = size;
                            return length;
                        }
                    }
                } finally {
                    response.close();
                }
            } catch (IOException ignored) {
                // HEAD 不支持，继续用 GET 探
            }
            Response response = client().newCall(req().header("Range", "bytes=0-0").build()).execute();
            try {
                ResponseBody probeBody = response.body();
                String probeType = probeBody == null || probeBody.contentType() == null
                        ? "" : probeBody.contentType().toString();
                if (probeType.contains("text/html") && absorbChallenge(response)) {
                    // 蓝奏下载域先回一张 acw_sc__v2 挑战页，解出来带上 cookie 再来一次
                    response.close();
                    response = client().newCall(req().header("Range", "bytes=0-0").build()).execute();
                    probeBody = response.body();
                    probeType = probeBody == null || probeBody.contentType() == null
                            ? "" : probeBody.contentType().toString();
                }
                if (probeType.contains("text/html")) {
                    Trace.add("  探测 " + NetDiskReleaseFetcher.shortUrl(url)
                            + " → 网页 " + response.code());
                    throw new IOException("直链打开是网页而不是安装包（链接过期或 IP 被风控）");
                }
                String range = response.header("Content-Range");
                if (range != null) {
                    length = totalOf(range);
                }
                if (length <= 0 && response.code() == 200 && response.body() != null) {
                    length = response.body().contentLength();
                }
            } finally {
                response.close();
            }
            if (length <= 0) {
                throw new IOException("无法得知文件大小（服务器不支持 Range）");
            }
            return length;
        }

        @Override
        public byte[] read(long start, long endInclusive) throws IOException {
            int want = (int) Math.min(Integer.MAX_VALUE, endInclusive - start + 1);
            Response response = client().newCall(req()
                    .header("Range", "bytes=" + start + "-" + endInclusive)
                    .build()).execute();
            try {
                ResponseBody body = response.body();
                if (body == null) {
                    throw new IOException("HTTP " + response.code() + "（空响应）");
                }
                if (response.code() == 206) {
                    byte[] data = new byte[want];
                    readFully(body.byteStream(), data);
                    return data;
                }
                if (response.code() == 200) {
                    String type = body.contentType() == null ? "" : body.contentType().toString();
                    if (type.contains("text/html") && absorbChallenge(response)) {
                        // 解完挑战重试一次（同一段 Range）
                        return read(start, endInclusive);
                    }
                    if (type.contains("text/html")) {
                        throw new IOException("服务器返回网页而不是安装包（链接失效或 IP 被拦）");
                    }
                    throw new NoRangeException("服务器不支持分段读取，无法只读版本信息");
                }
                throw new IOException("HTTP " + response.code());
            } finally {
                response.close();
            }
        }

        /** 响应是 acw_sc__v2 挑战页就解出来拼进 cookie，返回 true 表示可以重试。 */
        private boolean absorbChallenge(Response response) {
            try {
                ResponseBody body = response.body();
                if (body == null) {
                    return false;
                }
                String acw = AcwSolver.cookieFrom(body.string());
                if (acw == null || acwTries >= 2) {
                    return false;
                }
                acwTries++;
                cookie = TextUtils.isEmpty(cookie) ? acw : cookie + "; " + acw;
                return true;
            } catch (Exception e) {
                return false;
            }
        }

        private static void readFully(InputStream in, byte[] data) throws IOException {
            int offset = 0;
            while (offset < data.length) {
                int read = in.read(data, offset, data.length - offset);
                if (read < 0) {
                    throw new IOException("响应提前结束");
                }
                offset += read;
            }
        }

        private static long totalOf(String contentRange) {
            // 形如 bytes 0-0/25873561
            int slash = contentRange.lastIndexOf('/');
            if (slash < 0) {
                return -1;
            }
            try {
                return Long.parseLong(contentRange.substring(slash + 1).trim());
            } catch (NumberFormatException e) {
                return -1;
            }
        }
    }
}