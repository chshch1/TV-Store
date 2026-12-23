package com.csc.tvstore;

import android.text.TextUtils;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.List;
import java.util.Locale;

/**
 * 网盘取直链的分步诊断：把「中继能不能连」「分享页能不能解析」「直链能不能读包」
 * 三件事拆开逐条测，结果拼成一段可直接截图发人的文本。
 *
 * 存在的理由：失败提示只能给出最后一环的现象（比如“直链打开是网页”），
 * 但同样是这个现象，可能是分享改版、也可能是网盘风控，靠猜分不出来。
 */
final class NetDiskDiag {

    private NetDiskDiag() {
    }

    /** 跑一遍诊断，返回多行文本。source 用来源字符串原样（链接[#码][|文件名]）。 */
    static String run(String source) {
        StringBuilder sb = new StringBuilder();
        NetDiskReleaseFetcher.Source parsed;
        try {
            parsed = NetDiskReleaseFetcher.parse(source);
        } catch (Exception e) {
            sb.append("来源解析失败：").append(UiUtils.describe(e));
            return sb.toString();
        }
        int kind = NetDiskReleaseFetcher.kindOf(parsed.url);
        sb.append("来源类型：").append(kind == NetDiskSource.LANZOU ? "蓝奏云" : "未知").append('\n');
        if (!TextUtils.isEmpty(parsed.fileName)) {
            sb.append("指定文件：").append(parsed.fileName).append('\n');
        }

        String link = "";
        try {
            if (kind == NetDiskSource.LANZOU) {
                LanzouClient client = new LanzouClient();
                LanzouClient.Share share = client.openShare(parsed.url, parsed.pwd);
                List<LanzouClient.Item> apks = new java.util.ArrayList<>();
                for (LanzouClient.Item item : share.items) {
                    if (!item.folder && item.name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
                        apks.add(item);
                    }
                }
                sb.append("分享页：OK，").append(apks.size()).append(" 个 APK\n");
                LanzouClient.Item target = apks.isEmpty() ? null : apks.get(0);
                for (LanzouClient.Item item : apks) {
                    if (!TextUtils.isEmpty(parsed.fileName)
                            && item.name.equalsIgnoreCase(parsed.fileName)) {
                        target = item;
                    }
                }
                if (target == null) {
                    sb.append("没找到目标文件\n");
                    return sb.toString();
                }
                link = client.directLink(share, target, parsed.pwd);
                sb.append("直链：").append(hostOf(link)).append("（inf=")
                        .append(TextUtils.isEmpty(client.lastInf()) ? "?" : client.lastInf())
                        .append("）\n");
                for (String candidate : client.lastCandidates()) {
                    sb.append("候选 ").append(shortUrl(candidate)).append("：")
                            .append(tryProbe(candidate, "https://www.lanzoum.com/")).append('\n');
                }
                sb.append("直链实际返回：").append(bodySnippet(link, "https://www.lanzoum.com/"))
                        .append('\n');
            } else {
                return sb.toString();
            }
        } catch (Exception e) {
            sb.append("解析失败：").append(UiUtils.describe(e)).append('\n');
            return sb.toString();
        }

        String referer = "https://www.lanzoum.com/";

        sb.append("直连读包：").append(tryProbe(link, referer)).append('\n');
        return sb.toString();
    }

    private static String tryProbe(String link, String referer) {
        try {
            ApkVersionProbe.Info info = RemoteApk.probeUrl(link, referer);
            return "OK，" + info.packageName + " " + info.versionName + " (" + info.versionCode + ")";
        } catch (Exception e) {
            return "失败：" + UiUtils.describe(e);
        }
    }

    /** 只取状态码、类型和大小，用来判断对面回的是不是网页。 */
    private static String httpProbe(String url) {
        HttpURLConnection conn = null;
        long start = System.currentTimeMillis();
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "TVStore-diag");
            int code = conn.getResponseCode();
            String type = conn.getContentType();
            long len = conn.getContentLength();
            long ms = System.currentTimeMillis() - start;
            return code + " · " + (type == null ? "?" : type) + " · " + len + "B · " + ms + "ms";
        } catch (Exception e) {
            return "失败：" + e.getClass().getSimpleName()
                    + (e.getMessage() == null ? "" : "(" + e.getMessage() + ")");
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    /** 取回来的正文开头（去掉标签和多余空白），用来判断对面是什么页面。 */
    private static String bodySnippet(String url, String referer) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(15000);
            conn.setInstanceFollowRedirects(true);
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9; SmartTV)");
            conn.setRequestProperty("Referer", referer);
            int code = conn.getResponseCode();
            String type = conn.getContentType();
            java.io.InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            byte[] buf = new byte[2048];
            int n = in == null ? 0 : in.read(buf);
            if (in != null) {
                in.close();
            }
            String text = n > 0 ? new String(buf, 0, n, "UTF-8") : "";
            text = text.replaceAll("(?is)<script[^>]*>.*?</script>", " ")
                    .replaceAll("(?is)<style[^>]*>.*?</style>", " ")
                    .replaceAll("(?is)<[^>]+>", " ")
                    .replaceAll("\\{[^{}]*\\}", " ")
                    .replaceAll("\\s+", " ").trim();
            if (text.length() > 240) {
                text = text.substring(0, 240) + "…";
            }
            return code + " · " + (type == null ? "?" : type) + " · " + text;
        } catch (Exception e) {
            return "失败：" + e.getClass().getSimpleName();
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String shortUrl(String url) {
        String plain = url.replace("https://", "").replace("http://", "");
        return plain.length() > 48 ? plain.substring(0, 48) + "…" : plain;
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (Exception e) {
            return url.length() > 60 ? url.substring(0, 60) + "…" : url;
        }
    }
}