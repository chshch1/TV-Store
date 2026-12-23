package com.csc.tvstore;

import android.text.TextUtils;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 把一条网盘分享链接解析成「某个包的远程版本」，供 GitHub 更新页复用。
 *
 * 一行来源既可以是 owner/repo，也可以是网盘分享链接，两种来源走同一套比较逻辑：
 * 拿到远程 versionName → VersionComparator 与本机比 → 可升级 / 已最新。
 *
 * 来源写法：
 * <pre>
 *   https://wfy.lanzout.com/b0izqfjwb#123456           # 后面是提取码
 *   https://wfy.lanzout.com/b0izqfjwb#123456|Ku9.apk   | 后面强制指定文件名
 * </pre>
 *
 * 一个分享里有多个 APK 时，优先按包名匹配：逐个用 Range 预读包名/版本（每次约 200KB），
 * 命中目标包名就用它；匹配不到再看是否只有一个 APK；都不行就报错要求带文件名。
 */
public final class NetDiskReleaseFetcher {

    /** 蓝奏直链不带分享页 Referer 会被防盗链挡成网页。 */
    private static final String LANZOU_REFERER = "https://www.lanzoum.com/";

    /** 解析结果：远程版本 + 直链，够 GitHub 页做对比和下载。 */
    public static final class Info {
        public final String sourceName;
        public final String fileName;
        public final String directUrl;
        public final String versionName;
        public final long versionCode;
        public final long size;
        public final String packageName;
        /** 版本是从文件名 / 目录名猜的（直链读不到包时为 true）。 */
        public final boolean guessed;

        Info(String sourceName, String fileName, String directUrl, String versionName,
             long versionCode, long size, String packageName, boolean guessed) {
            this.sourceName = sourceName;
            this.fileName = fileName;
            this.directUrl = directUrl;
            this.versionName = versionName == null ? "" : versionName;
            this.versionCode = versionCode;
            this.size = size;
            this.packageName = packageName == null ? "" : packageName;
            this.guessed = guessed;
        }
    }

    /** 一条已拆开的来源：链接 + 提取码 + 指定文件名。 */
    public static final class Source {
        public final String url;
        public final String pwd;
        public final String fileName;

        Source(String url, String pwd, String fileName) {
            this.url = url;
            this.pwd = pwd;
            this.fileName = fileName;
        }
    }

    /** 分享里候选的 APK，供“有多个包时让用户选一个”用。 */
    public static final class Candidate {
        public final String name;
        public final String sizeText;
        public final String timeText;

        Candidate(String name, String sizeText, String timeText) {
            this.name = name;
            this.sizeText = sizeText == null ? "" : sizeText;
            this.timeText = timeText == null ? "" : timeText;
        }
    }

    private static final Pattern VERSION = Pattern.compile("[vV]?(\\d+(?:\\.\\d+){1,3})");
    private static final Pattern CODE = Pattern.compile("\\((\\d{2,9})\\)");
    private static final int MAX_PROBE = 6;
    /** 选择框最多列多少个候选。 */
    private static final int MAX_CANDIDATES = 30;

    private NetDiskReleaseFetcher() {
    }

    public static boolean isNetDisk(String source) {
        return kindOf(source) >= 0;
    }

    /** 蓝奏云 / -1（不是网盘链接）。 */
    public static int kindOf(String source) {
        if (TextUtils.isEmpty(source)) {
            return -1;
        }
        String lower = source.toLowerCase(Locale.ROOT);
        if (lower.contains("lanzou") || lower.contains("woozooo") || lower.contains("ilanzou")) {
            return NetDiskSource.LANZOU;
        }
        return -1;
    }

    public static String kindName(String source) {
        switch (kindOf(source)) {
            case NetDiskSource.LANZOU:
                return "蓝奏云";
            default:
                return "网盘";
        }
    }

    /** 拆 "链接#提取码|文件名"。 */
    public static Source parse(String source) {
        String raw = source == null ? "" : source.trim();
        String fileName = "";
        int bar = raw.lastIndexOf('|');
        if (bar > 0) {
            fileName = raw.substring(bar + 1).trim();
            raw = raw.substring(0, bar).trim();
        }
        String pwd = "";
        int hash = raw.lastIndexOf('#');
        if (hash > 0) {
            pwd = raw.substring(hash + 1).trim();
            raw = raw.substring(0, hash).trim();
        }
        return new Source(raw, pwd, fileName);
    }

    /**
     * 解析一条网盘来源，返回目标包的远程版本与直链。
     *
     * @param source      来源写法，见类注释
     * @param packageName 要匹配的包名；为空时退化成「分享里只有一个 APK 就用它」
     */
    public static Info fetch(String source, String packageName) throws IOException {
        Source parsed = parse(source);
        int kind = kindOf(parsed.url);
        if (kind < 0) {
            throw new IOException("不是可识别的网盘链接（只支持蓝奏云）");
        }
        return fetchLanzou(parsed, packageName);
    }

    /** 日志里只留域名 + 路径尾巴，避免把几百字符的令牌铺满屏幕。 */
    static String shortUrl(String url) {
        if (url == null) {
            return "";
        }
        String u = url;
        int q = u.indexOf('?');
        if (q > 0) {
            u = u.substring(0, Math.min(u.length(), q + 8)) + "…";
        }
        return u.length() > 90 ? u.substring(0, 90) + "…" : u;
    }

    private static Info fetchLanzou(Source source, String packageName) throws IOException {
        LanzouClient client = new LanzouClient();
        LanzouClient.Share share = client.openShare(source.url, source.pwd);
        List<LanzouClient.Item> apks = new ArrayList<>();
        for (LanzouClient.Item item : share.items) {
            if (!item.folder && item.name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                apks.add(item);
            }
        }
        if (apks.isEmpty()) {
            throw new IOException("分享里没有 APK 文件");
        }
        LanzouClient.Item target = pickByName(apks, source.fileName);
        if (target == null) {
            throw new IOException(tooMany(apks.size(), "蓝奏云"));
        }

        List<LanzouClient.Item> ordered = new ArrayList<>();
        ordered.add(target);
        for (LanzouClient.Item item : apks) {
            if (item != target && ordered.size() < MAX_PROBE) {
                ordered.add(item);
            }
        }
        if (TextUtils.isEmpty(source.fileName)) {
            // 没指定文件名时按包名挑：逐个读直链 + Range 探包名
            Info byPackage = probeLanzou(client, share, source, ordered, packageName);
            if (byPackage != null) {
                return byPackage;
            }
            if (apks.size() > 1) {
                throw new IOException(tooMany(apks.size(), "蓝奏云"));
            }
        }

        String link = "";
        String note = "";
        ApkVersionProbe.Info probed = null;
        try {
            link = client.directLink(share, target, source.pwd);
            Trace.add("directLink → " + shortUrl(link));
            // 先探 directLink 真正返回的地址：v0.5.3 起它可能是 302 出去的 CDN 直链，
            // 以前这里只探 lastCandidates()（中转页），把好地址白白丢掉
            probed = probeLanzouLink(client, link);
            if (probed == null) {
                Trace.add("  直链读包失败，退到候选地址");
            }
            // 蓝奏 inf=1 时 /file/xxx 只是中转页，按候选顺序挨个试
            for (String candidate : client.lastCandidates()) {
                if (probed != null) {
                    break;
                }
                ApkVersionProbe.Info hit = probeLanzouLink(client, candidate);
                Trace.add("  候选 " + shortUrl(candidate) + (hit != null ? " 命中" : " 失败"));
                if (hit != null) {
                    probed = hit;
                    link = candidate;
                    break;
                }
                note = "直链打开是网页而不是安装包（链接过期或 IP 被风控）";
            }
            if (probed == null && !TextUtils.isEmpty(note)) {
                throw new IOException(note);
            }
            if (probed != null && !TextUtils.isEmpty(packageName)
                    && !packageName.equals(probed.packageName)) {
                throw new IOException("分享里的包名是 " + probed.packageName + "，不是 " + packageName);
            }
        } catch (IOException e) {
            note = e.getMessage();
        }
        if (probed != null) {
            return new Info("蓝奏云", target.name, link, probed.versionName, probed.versionCode,
                    parseSize(target.sizeText), probed.packageName, false);
        }
        // 直链被风控时退回按文件名里的版本号猜；猜不到就明确报错
        String version = versionFromName(target.name);
        if (TextUtils.isEmpty(version)) {
            throw new IOException(TextUtils.isEmpty(note)
                    ? "蓝奏直链读不到包版本" : note);
        }
        return new Info("蓝奏云", target.name, link, version, codeFromName(target.name),
                parseSize(target.sizeText), "", true);
    }

    /**
     * 蓝奏直链读包：带上会话 Cookie 和浏览器 UA 试一遍，不行再退回裸请求。
     * dmpdmp 这类下载域名偶尔要求与会话同一套 Cookie，只带 Referer 会回 HTML 页面。
     */
    static ApkVersionProbe.Info probeLanzouLink(LanzouClient client, String link) {
        String ua = LanzouClient.userAgent();
        String cookie = client == null ? "" : client.cookieHeader();
        String[][] combos = {
                {LANZOU_REFERER, ua, cookie},
                {LANZOU_REFERER, ua, ""},
                {"", ua, ""}
        };
        for (String[] combo : combos) {
            try {
                return RemoteApk.probeUrl(link, combo[0], combo[1], combo[2]);
            } catch (IOException ignored) {
                // 换一组头继续
            }
        }
        return null;
    }

    private static Info probeLanzou(LanzouClient client, LanzouClient.Share share, Source source,
                                    List<LanzouClient.Item> items, String packageName)
            throws IOException {
        if (TextUtils.isEmpty(packageName)) {
            return null;
        }
        for (LanzouClient.Item item : items) {
            try {
                String link = client.directLink(share, item, source.pwd);
                ApkVersionProbe.Info probed = RemoteApk.probeUrl(link, LANZOU_REFERER);
                if (packageName.equals(probed.packageName)) {
                    return new Info("蓝奏云", item.name, link, probed.versionName,
                            probed.versionCode, parseSize(item.sizeText), probed.packageName, false);
                }
            } catch (IOException ignored) {
                // 单个包探不动就继续试下一个
            }
        }
        return null;
    }

    private static LanzouClient.Item pickByName(List<LanzouClient.Item> items, String fileName) {
        if (TextUtils.isEmpty(fileName)) {
            return items.size() == 1 ? items.get(0) : null;
        }
        for (LanzouClient.Item item : items) {
            if (item.name.equals(fileName)) {
                return item;
            }
        }
        for (LanzouClient.Item item : items) {
            if (item.name.startsWith(fileName)) {
                return item;
            }
        }
        return null;
    }

    /** 列出分享里所有 APK，供“有多个包时让用户选一个”。 */
    public static List<Candidate> candidates(String source) throws IOException {
        Source parsed = parse(source);
        int kind = kindOf(parsed.url);
        List<Candidate> out = new ArrayList<>();
        if (kind == NetDiskSource.LANZOU) {
            for (LanzouClient.Item item : new LanzouClient().openShare(parsed.url, parsed.pwd).items) {
                if (!item.folder && item.name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                    out.add(new Candidate(item.name, item.sizeText, item.timeText));
                }
            }
        }
        return out;
    }

    /** 把来源改写成指向指定文件：链接#提取码|文件名。 */
    public static String withFileName(String source, String fileName) {
        Source parsed = parse(source);
        StringBuilder sb = new StringBuilder(parsed.url);
        if (!TextUtils.isEmpty(parsed.pwd)) {
            sb.append('#').append(parsed.pwd);
        }
        if (!TextUtils.isEmpty(fileName)) {
            sb.append('|').append(fileName);
        }
        return sb.toString();
    }

    private static String tooMany(int count, String kind) {
        return "分享里有 " + count + " 个 APK，按确认键选一个";
    }

    /** 从 "应用管家v1.9.3(1937).apk"、"Ku9-release_v7.0.1.apk" 这类名字里抠版本。 */
    public static String versionFromName(String name) {
        if (TextUtils.isEmpty(name)) {
            return "";
        }
        Matcher matcher = VERSION.matcher(name);
        String found = "";
        while (matcher.find()) {
            String value = matcher.group(1);
            // 只要有小数点的，纯数字（如 20260303）当日期忽略
            if (value.contains(".")) {
                found = value;
            }
        }
        return found;
    }

    public static long codeFromName(String name) {
        if (TextUtils.isEmpty(name)) {
            return 0;
        }
        Matcher matcher = CODE.matcher(name);
        if (matcher.find()) {
            try {
                return Long.parseLong(matcher.group(1));
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    /** "25.0 M" / "18,667,520 B" 都归一成字节；解析不出来给 0。 */
    public static long parseSize(String text) {
        if (TextUtils.isEmpty(text)) {
            return 0;
        }
        String raw = text.replace(",", "").trim();
        Matcher matcher = Pattern.compile("([\\d.]+)\\s*([KMGT]?)B?", Pattern.CASE_INSENSITIVE)
                .matcher(raw);
        if (!matcher.find()) {
            return 0;
        }
        try {
            double value = Double.parseDouble(matcher.group(1));
            String unit = matcher.group(2).toUpperCase(Locale.ROOT);
            switch (unit) {
                case "T":
                    value *= 1024L * 1024L * 1024L * 1024L;
                    break;
                case "G":
                    value *= 1024L * 1024L * 1024L;
                    break;
                case "M":
                    value *= 1024L * 1024L;
                    break;
                case "K":
                    value *= 1024L;
                    break;
                default:
                    break;
            }
            return (long) value;
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}