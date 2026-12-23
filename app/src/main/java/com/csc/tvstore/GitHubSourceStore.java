package com.csc.tvstore;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 已安装应用 ↔ GitHub 仓库 的对应表。
 * 存成 {"包名":"owner/repo"} 的 JSON，放在已有的偏好文件里，不额外建库。
 */
public final class GitHubSourceStore {

    private static final String KEY_SOURCES = "gh_sources";

    private GitHubSourceStore() {
    }

    private static SharedPreferences prefs(Context context) {
        return PreferenceStore.prefs(context);
    }

    /** 包名 → owner/repo，按加入顺序返回。 */
    public static Map<String, String> all(Context context) {
        Map<String, String> map = new LinkedHashMap<>();
        String raw = prefs(context).getString(KEY_SOURCES, "");
        if (TextUtils.isEmpty(raw)) {
            return map;
        }
        try {
            JSONObject json = new JSONObject(raw);
            Iterator<String> keys = json.keys();
            while (keys.hasNext()) {
                String pkg = keys.next();
                String repo = json.optString(pkg, "");
                if (!TextUtils.isEmpty(pkg) && !TextUtils.isEmpty(repo)) {
                    map.put(pkg, repo);
                }
            }
        } catch (JSONException ignored) {
            // 存坏了就当空表，重新添加即可
        }
        return map;
    }

    public static String repoOf(Context context, String packageName) {
        return all(context).get(packageName);
    }

    public static void put(Context context, String packageName, String repo) throws JSONException {
        if (TextUtils.isEmpty(packageName) || TextUtils.isEmpty(repo)) {
            return;
        }
        JSONObject json = toJson(all(context));
        json.put(packageName, repo.trim());
        prefs(context).edit().putString(KEY_SOURCES, json.toString()).apply();
    }

    public static void remove(Context context, String packageName) throws JSONException {
        JSONObject json = toJson(all(context));
        json.remove(packageName);
        prefs(context).edit().putString(KEY_SOURCES, json.toString()).apply();
    }

    public static void clear(Context context) {
        prefs(context).edit().remove(KEY_SOURCES).apply();
    }

    /** 整表覆盖（导入备份时用）：先清空再写入，避免旧来源残留。 */
    public static void saveAll(Context context, Map<String, String> sources) throws JSONException {
        if (sources == null || sources.isEmpty()) {
            clear(context);
            return;
        }
        prefs(context).edit().putString(KEY_SOURCES, toJson(sources).toString()).apply();
    }

    /** 判断一个通道值是否合法：auto / direct / mirror:序号。 */
    public static boolean isValidChannel(String channel) {
        if ("auto".equals(channel) || "direct".equals(channel)) {
            return true;
        }
        if (channel != null && channel.startsWith("mirror:")) {
            try {
                int index = Integer.parseInt(channel.substring("mirror:".length()));
                return index >= 0 && index < GitHubDownloader.MIRRORS.length;
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        return false;
    }

    private static JSONObject toJson(Map<String, String> map) throws JSONException {
        JSONObject json = new JSONObject();
        for (Map.Entry<String, String> entry : map.entrySet()) {
            json.put(entry.getKey(), entry.getValue());
        }
        return json;
    }

    /**
     * 把用户粘贴的各种 GitHub 地址归一成 owner/repo。
     * 支持：owner/repo、https://github.com/owner/repo、.../releases、.../releases/tag/v1.2.3、带 .git 后缀。
     *
     * @return 归一结果；格式不合法返回 null
     */
    public static String normalizeRepo(String input) {
        if (input == null) {
            return null;
        }
        String raw = input.trim();
        if (raw.isEmpty()) {
            return null;
        }
        if (raw.startsWith("http://") || raw.startsWith("https://")) {
            raw = raw.replaceFirst("^(https?://)?(www\\.)?github\\.com/", "");
            // 去掉 query / anchor
            int cut = raw.indexOf('?');
            if (cut < 0) {
                cut = raw.indexOf('#');
            }
            if (cut >= 0) {
                raw = raw.substring(0, cut);
            }
            // 只保留前两段：owner/repo，后面 releases 等一律丢掉
            String[] parts = raw.split("/");
            List<String> keep = new ArrayList<>();
            for (String part : parts) {
                if (!part.isEmpty()) {
                    keep.add(part);
                }
            }
            if (keep.size() < 2) {
                return null;
            }
            raw = keep.get(0) + "/" + keep.get(1);
        }
        raw = raw.replaceAll("\\.git$", "");
        if (!raw.matches("[A-Za-z0-9._-]+/[A-Za-z0-9._-]+")) {
            return null;
        }
        return raw;
    }

    public static String ownerOf(String repo) {
        int slash = repo == null ? -1 : repo.indexOf('/');
        return slash > 0 ? repo.substring(0, slash) : "";
    }

    public static String nameOf(String repo) {
        int slash = repo == null ? -1 : repo.indexOf('/');
        return slash > 0 && slash + 1 < repo.length() ? repo.substring(slash + 1) : "";
    }

    public static String webUrl(String source) {
        if (isNetDisk(source)) {
            return NetDiskReleaseFetcher.parse(source).url;
        }
        return "https://github.com/" + (source == null ? "" : source);
    }

    /** 来源是不是网盘分享链接（而不是 owner/repo）。 */
    public static boolean isNetDisk(String source) {
        return NetDiskReleaseFetcher.isNetDisk(source);
    }

    /** 列表里显示的来源短名：owner/repo，或「蓝奏云分享」。 */
    public static String labelOf(String source) {
        if (TextUtils.isEmpty(source)) {
            return "";
        }
        return isNetDisk(source) ? NetDiskReleaseFetcher.kindName(source) + "分享" : source;
    }

    /**
     * 来源归一：GitHub 地址 → owner/repo；网盘分享链接原样保留（去掉空格）。
     * 支持一条来源直接指向某个包：链接#提取码|文件名。
     *
     * @return 归一结果；两种格式都不合法时返回 null
     */
    public static String normalizeSource(String input) {
        if (input == null) {
            return null;
        }
        String raw = input.trim();
        if (raw.isEmpty()) {
            return null;
        }
        if (NetDiskReleaseFetcher.isNetDisk(raw)) {
            return raw.replace(" ", "");
        }
        return normalizeRepo(raw);
    }
}
