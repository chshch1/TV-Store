package com.csc.tvstore;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/**
 * GitHub Releases 读取：支持任意 owner/repo，批量检测时每个仓库各取一次。
 * 请求本身也走「直连优先、失败走镜像」的通道，避免 api.github.com 被墙时整页失败。
 */
public final class GitHubClient {

    private GitHubClient() {
    }

    /** 一个 release 里的安装包。 */
    public static final class Asset {
        public final String name;
        public final long size;
        public final String url;

        Asset(String name, long size, String url) {
            this.name = name;
            this.size = size;
            this.url = url;
        }

        public boolean isApk() {
            return name != null && name.toLowerCase(Locale.US).endsWith(".apk");
        }
    }

    /** 一个 release（一个版本）。 */
    public static final class Release {
        public final String tag;
        public final String title;
        public final String body;
        public final String publishedAt;
        public final boolean prerelease;
        public final List<Asset> assets = new ArrayList<>();

        Release(String tag, String title, String body, String publishedAt, boolean prerelease) {
            this.tag = tag;
            this.title = title;
            this.body = body;
            this.publishedAt = publishedAt;
            this.prerelease = prerelease;
        }

        /** tag 去掉前导 v，便于和已安装 versionName 比较。 */
        public String version() {
            String t = tag == null ? "" : tag.trim();
            if (t.startsWith("v") || t.startsWith("V")) {
                t = t.substring(1);
            }
            return t;
        }

        public List<Asset> apks() {
            List<Asset> list = new ArrayList<>();
            for (Asset asset : assets) {
                if (asset.isApk()) {
                    list.add(asset);
                }
            }
            // 老电视（Android 6 / Arm32）优先 legacy 包，再 armeabi-v7a，arm64 放最后
            Collections.sort(list, (a, b) -> priority(a.name) - priority(b.name));
            return list;
        }

        private static int priority(String name) {
            String lower = name == null ? "" : name.toLowerCase(Locale.US);
            if (lower.contains("legacy")) {
                return 0;
            }
            if (lower.contains("armeabi-v7a") || lower.contains("arma")) {
                return 1;
            }
            if (lower.contains("arm64") || lower.contains("x86")) {
                return 2;
            }
            return 3;
        }
    }

    /**
     * 批量拉取某个仓库的 release 列表（一次请求拿到多个版本，用列表逐条和本机版本比对）。
     *
     * @param repo    owner/repo
     * @param perPage 最多取多少个版本，1~30
     */
    public static List<Release> fetchReleases(Context context, String repo, int perPage)
            throws IOException {
        String owner = GitHubSourceStore.ownerOf(repo);
        String name = GitHubSourceStore.nameOf(repo);
        if (TextUtils.isEmpty(owner) || TextUtils.isEmpty(name)) {
            throw new IOException("GitHub 仓库格式不是 owner/repo：" + repo);
        }
        int limit = Math.max(1, Math.min(30, perPage));
        String apiUrl = "https://api.github.com/repos/" + owner + "/" + name
                + "/releases?per_page=" + limit;
        String json = requestJson(context, apiUrl, repo);
        List<Release> releases = parse(json);
        // 新版本排在前面
        Collections.sort(releases, (a, b) -> {
            VersionComparator.Result order =
                    VersionComparator.compare(a.version(), b.version());
            if (order == VersionComparator.Result.REMOTE_NEWER) {
                return 1;
            }
            if (order == VersionComparator.Result.LOCAL_NEWER) {
                return -1;
            }
            return 0;
        });
        return releases;
    }

    /** 只取最新一个版本，批量检测用（每应用一次请求）。 */
    public static Release fetchLatest(Context context, String repo) throws IOException {
        String owner = GitHubSourceStore.ownerOf(repo);
        String name = GitHubSourceStore.nameOf(repo);
        if (TextUtils.isEmpty(owner) || TextUtils.isEmpty(name)) {
            throw new IOException("GitHub 仓库格式不是 owner/repo：" + repo);
        }
        String apiUrl = "https://api.github.com/repos/" + owner + "/" + name
                + "/releases/latest";
        String json = requestJson(context, apiUrl, repo);
        Release release = parseOne(json);
        if (release == null) {
            throw new IOException("该仓库还没有发布正式版本");
        }
        return release;
    }

    /** 共享一个 client：连接池与线程池复用，批量检测时不再每次重来一遍 TLS 握手。 */
    private static volatile OkHttpClient sharedClient;

    private static OkHttpClient client() {
        OkHttpClient current = sharedClient;
        if (current == null) {
            synchronized (GitHubClient.class) {
                if (sharedClient == null) {
                    sharedClient = new OkHttpClient.Builder()
                            .connectTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
                            .readTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
                            .build();
                }
                current = sharedClient;
            }
        }
        return current;
    }

    /** 致命错误：限流、仓库不存在这类换通道也没用的失败，必须直接上抛，不能继续打其余镜像。 */
    private static final class FatalException extends IOException {
        FatalException(String message) {
            super(message);
        }
    }

    private static String requestJson(Context context, String apiUrl, String repo)
            throws IOException {
        OkHttpClient client = client();
        IOException lastError = null;
        int lastCode = 0;
        // 直连被限流时不要立刻放弃：镜像走的是它们自己的出口、且是匿名配额，
        // 很可能在直连 403 时照样返回正常结果。只在全部通道都失败后才报限流。
        boolean sawRateLimit = false;
        for (String candidate : GitHubDownloader.candidates(context, apiUrl)) {
            Request.Builder builder = new Request.Builder()
                    .url(candidate)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "TVStore/" + BuildConfig.VERSION_NAME);
            // Token 只发给 GitHub 官方接口。镜像通道是第三方代理，带上就等于把令牌交出去。
            String token = PreferenceStore.getGitHubToken(context);
            if (!TextUtils.isEmpty(token) && isOfficialApi(candidate)) {
                builder.header("Authorization", "Bearer " + token);
            }
            try (Response response = client.newCall(builder.build()).execute()) {
                lastCode = response.code();
                if (response.isSuccessful() && response.body() != null) {
                    return response.body().string();
                }
                // 只有直连官方接口时的 403/404 才算致命（限流、仓库真的不存在）。
                // 第三方镜像经常会用 403/404 挡掉被它拦下的请求，那种情况必须继续换通道，
                // 否则一个镜像抽风就能把整批检测打断。
                boolean official = isOfficialApi(candidate);
                if (lastCode == 403 || lastCode == 429) {
                    if (official) {
                        // 直连限流，但镜像可能还能用 → 记下来继续试，不在这里放弃
                        sawRateLimit = true;
                        lastError = new IOException("GitHub 接口限流（未登录每小时 60 次）");
                    } else {
                        lastError = new IOException("镜像通道返回 HTTP " + lastCode);
                    }
                    continue;
                }
                if (lastCode == 404) {
                    if (official) {
                        throw new FatalException("仓库不存在或没有 Release：" + repo);
                    }
                    lastError = new IOException("镜像通道返回 HTTP 404");
                    continue;
                }
                lastError = new IOException("GitHub 返回 HTTP " + lastCode);
            } catch (FatalException fatal) {
                throw fatal;
            } catch (IOException e) {
                lastError = e;
            }
        }
        if (sawRateLimit) {
            throw new IOException("GitHub 接口限流（未登录每小时 60 次），镜像通道也不可用");
        }
        throw lastError != null ? lastError : new IOException("GitHub 返回 HTTP " + lastCode);
    }

    /** 判断候选地址是不是 GitHub 官方域名（镜像前缀过的都不算）。 */
    private static boolean isOfficialApi(String url) {
        return url != null && (url.startsWith("https://api.github.com/")
                || url.startsWith("https://github.com/"));
    }

    private static Release parseOne(String json) throws IOException {
        try {
            return parseRelease(new JSONObject(json));
        } catch (Exception e) {
            throw new IOException("GitHub 返回内容无法解析：" + e.getMessage(), e);
        }
    }

    private static List<Release> parse(String json) throws IOException {
        List<Release> result = new ArrayList<>();
        try {
            JSONArray array = new JSONArray(json);
            for (int i = 0; i < array.length(); i++) {
                Release release = parseRelease(array.getJSONObject(i));
                if (release != null) {
                    result.add(release);
                }
            }
        } catch (Exception e) {
            throw new IOException("GitHub 返回内容无法解析：" + e.getMessage(), e);
        }
        return result;
    }

    private static Release parseRelease(JSONObject item) throws Exception {
        Release release = new Release(
                item.optString("tag_name", ""),
                item.optString("name", ""),
                item.optString("body", ""),
                item.optString("published_at", ""),
                item.optBoolean("prerelease", false));
        JSONArray assets = item.optJSONArray("assets");
        if (assets != null) {
            for (int j = 0; j < assets.length(); j++) {
                JSONObject asset = assets.getJSONObject(j);
                release.assets.add(new Asset(
                        asset.optString("name", ""),
                        asset.optLong("size", 0),
                        asset.optString("browser_download_url", "")));
            }
        }
        return release;
    }
}
