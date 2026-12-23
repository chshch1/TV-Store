package com.csc.tvstore;

import android.content.Context;
import android.content.SharedPreferences;
import android.text.TextUtils;

/**
 * 应用内所有本地配置的持久化入口。
 * 除 WebDAV 连接参数外，还保存主题、GitHub 来源与 Token、下载通道、安装后清理开关，以及应用显示名记忆表。
 */
public final class PreferenceStore {

    private static final String FILE = "webdav_prefs";

    private static final String KEY_SERVER = "server_url";
    private static final String KEY_USER = "username";
    private static final String KEY_PASSWORD = "password";
    private static final String KEY_ROOT = "remote_root";
    private static final String KEY_INSECURE = "insecure_tls";
    /** 记录"上次用哪个版本植入的默认配置"，升到新版本时会重新补空，但不覆盖用户填过的值。 */
    private static final String KEY_SEEDED_VERSION = "defaults_seeded_version";
    /** 安装成功后是否自动删除下载目录里的 APK 和公共目录的副本。 */
    private static final String KEY_AUTO_CLEAN = "auto_clean_after_install";
    /** 是否使用浅色主题；默认深色。 */
    private static final String KEY_THEME_LIGHT = "theme_light";
    /** GitHub 下载通道：auto（直连优先）/ direct / mirror:序号。 */
    private static final String KEY_GH_CHANNEL = "gh_channel";
    /** 可选的 GitHub Token：填了就把接口限额从 60 次/小时提到 5000 次/小时。 */
    private static final String KEY_GH_TOKEN = "gh_token";
    /** 包名 → 应用名。应用卸载后就查不到 label 了，记一份让列表继续显示软件名。 */
    private static final String KEY_APP_NAMES = "app_names";
    /** 以前版本内置过的默认地址：命中就整组替换成当前内置默认，否则用户会一直连着旧服务器。 */
    private static final String[] LEGACY_DEFAULT_URLS = {
            "https://dav.jianguoyun.com/dav"
    };

    private PreferenceStore() {
    }

    public static SharedPreferences prefs(Context context) {
        SharedPreferences prefs =
                context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
        seedDefaults(prefs);
        return prefs;
    }

    /**
     * 把编译期写入的默认 WebDAV 配置补到"空字段"上。
     * 每个版本只做一次：升版本时再补一遍空值，装了带默认值的新包无需卸载即可生效；
     * 用户已经填过的字段永远不会被默认值覆盖。
     */
    private static void seedDefaults(SharedPreferences prefs) {
        if (prefs.getInt(KEY_SEEDED_VERSION, 0) == BuildConfig.VERSION_CODE) {
            return;
        }
        SharedPreferences.Editor editor = prefs.edit().putInt(KEY_SEEDED_VERSION, BuildConfig.VERSION_CODE);

        // 之前内置过的默认地址 → 整组迁移到当前默认（连同用户名/密码/根目录）
        String stored = prefs.getString(KEY_SERVER, "");
        for (String legacy : LEGACY_DEFAULT_URLS) {
            if (!TextUtils.isEmpty(stored) && stored.trim().equalsIgnoreCase(legacy)) {
                editor.putString(KEY_SERVER, BuildConfig.DAV_URL);
                editor.putString(KEY_USER, BuildConfig.DAV_USER);
                editor.putString(KEY_PASSWORD, BuildConfig.DAV_PASSWORD);
                editor.putString(KEY_ROOT, BuildConfig.DAV_ROOT);
                editor.apply();
                return;
            }
        }

        if (TextUtils.isEmpty(prefs.getString(KEY_SERVER, null))) {
            editor.putString(KEY_SERVER, BuildConfig.DAV_URL);
        }
        if (TextUtils.isEmpty(prefs.getString(KEY_USER, null))) {
            editor.putString(KEY_USER, BuildConfig.DAV_USER);
        }
        if (TextUtils.isEmpty(prefs.getString(KEY_PASSWORD, null))) {
            editor.putString(KEY_PASSWORD, BuildConfig.DAV_PASSWORD);
        }
        if (TextUtils.isEmpty(prefs.getString(KEY_ROOT, null))) {
            editor.putString(KEY_ROOT, BuildConfig.DAV_ROOT);
        }
        if (!prefs.contains(KEY_INSECURE)) {
            editor.putBoolean(KEY_INSECURE, BuildConfig.DAV_INSECURE);
        }
        editor.apply();
    }

    public static boolean isAutoCleanAfterInstall(Context c) {
        return prefs(c).getBoolean(KEY_AUTO_CLEAN, true);
    }

    public static void setAutoCleanAfterInstall(Context c, boolean value) {
        prefs(c).edit().putBoolean(KEY_AUTO_CLEAN, value).apply();
    }

    public static String getGhChannel(Context c) {
        return prefs(c).getString(KEY_GH_CHANNEL, "");
    }

    public static void setGhChannel(Context c, String channel) {
        prefs(c).edit().putString(KEY_GH_CHANNEL, channel == null ? "" : channel).apply();
    }


    public static String getGitHubToken(Context c) {
        return prefs(c).getString(KEY_GH_TOKEN, "");
    }

    public static void setGitHubToken(Context c, String token) {
        prefs(c).edit().putString(KEY_GH_TOKEN, token == null ? "" : token.trim()).apply();
    }

    /** 批量记住“包名 → 应用名”，下次该应用被卸载后仍能显示软件名。 */
    public static void rememberAppNames(Context c, java.util.Map<String, String> names) {
        if (names == null || names.isEmpty()) {
            return;
        }
        try {
            String raw = prefs(c).getString(KEY_APP_NAMES, "");
            org.json.JSONObject json =
                    TextUtils.isEmpty(raw) ? new org.json.JSONObject() : new org.json.JSONObject(raw);
            boolean changed = false;
            for (java.util.Map.Entry<String, String> e : names.entrySet()) {
                String name = e.getValue() == null ? "" : e.getValue().trim();
                if (TextUtils.isEmpty(name) || name.equals(e.getKey())) {
                    continue;
                }
                if (!name.equals(json.optString(e.getKey(), ""))) {
                    json.put(e.getKey(), name);
                    changed = true;
                }
            }
            if (changed) {
                prefs(c).edit().putString(KEY_APP_NAMES, json.toString()).apply();
            }
        } catch (Exception ignored) {
            // 名字缓存是锦上添花，写失败不影响主流程
        }
    }

    /** 整份“包名 → 应用名”表，导出备份用；没有记录时返回空对象。 */
    public static org.json.JSONObject appNames(Context c) {
        try {
            String raw = prefs(c).getString(KEY_APP_NAMES, "");
            if (TextUtils.isEmpty(raw)) {
                return new org.json.JSONObject();
            }
            return new org.json.JSONObject(raw);
        } catch (Exception e) {
            return new org.json.JSONObject();
        }
    }

    /** 导入备份时合并名字表：备份里的值优先，本机有而备份里没有的继续保留。 */
    public static void mergeAppNames(Context c, org.json.JSONObject incoming) {
        if (incoming == null || incoming.length() == 0) {
            return;
        }
        try {
            org.json.JSONObject merged = appNames(c);
            java.util.Iterator<String> keys = incoming.keys();
            while (keys.hasNext()) {
                String pkg = keys.next();
                String name = incoming.optString(pkg, "").trim();
                if (TextUtils.isEmpty(pkg) || TextUtils.isEmpty(name)) {
                    continue;
                }
                merged.put(pkg, name);
            }
            prefs(c).edit().putString(KEY_APP_NAMES, merged.toString()).apply();
        } catch (Exception ignored) {
            // 合并失败就用原来的表，不影响设置项本身
        }
    }

    /** 取记住的应用名；没有记录时返回空串。 */
    public static String getAppName(Context c, String packageName) {
        if (TextUtils.isEmpty(packageName)) {
            return "";
        }
        try {
            String raw = prefs(c).getString(KEY_APP_NAMES, "");
            if (TextUtils.isEmpty(raw)) {
                return "";
            }
            return new org.json.JSONObject(raw).optString(packageName, "");
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean isLightTheme(Context c) {
        return prefs(c).getBoolean(KEY_THEME_LIGHT, false);
    }

    public static void setLightTheme(Context c, boolean value) {
        prefs(c).edit().putBoolean(KEY_THEME_LIGHT, value).apply();
    }

    public static String getServerUrl(Context c) {
        return prefs(c).getString(KEY_SERVER, "");
    }

    public static String getUsername(Context c) {
        return prefs(c).getString(KEY_USER, "");
    }

    public static String getPassword(Context c) {
        return prefs(c).getString(KEY_PASSWORD, "");
    }

    public static String getRemoteRoot(Context c) {
        String root = prefs(c).getString(KEY_ROOT, "/");
        if (TextUtils.isEmpty(root)) {
            root = "/";
        }
        if (!root.startsWith("/")) {
            root = "/" + root;
        }
        return root;
    }

    public static boolean isInsecureTls(Context c) {
        return prefs(c).getBoolean(KEY_INSECURE, false);
    }

    public static void save(Context c, String serverUrl, String username, String password,
                           String remoteRoot, boolean insecureTls) {
        prefs(c).edit()
                .putString(KEY_SERVER, trim(serverUrl))
                .putString(KEY_USER, trim(username))
                .putString(KEY_PASSWORD, password == null ? "" : password)
                .putString(KEY_ROOT, normalizeRoot(remoteRoot))
                .putBoolean(KEY_INSECURE, insecureTls)
                .apply();
    }

    public static void clear(Context c) {
        prefs(c).edit().clear().apply();
    }

    /** 导入完整配置后调用：本次配置已齐全，不需要再用内置默认值补空。 */
    public static void markDefaultsSeeded(Context c) {
        prefs(c).edit().putInt(KEY_SEEDED_VERSION, BuildConfig.VERSION_CODE).apply();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    static String normalizeRoot(String root) {
        if (root == null) {
            return "/";
        }
        String trimmed = root.trim();
        if (trimmed.isEmpty()) {
            return "/";
        }
        if (!trimmed.startsWith("/")) {
            trimmed = "/" + trimmed;
        }
        if (!trimmed.endsWith("/")) {
            trimmed = trimmed + "/";
        }
        // 收敛重复斜杠
        while (trimmed.contains("//")) {
            trimmed = trimmed.replace("//", "/");
        }
        return trimmed;
    }

    /** 由存储的字段拼出一个可用的 WebDavConfig。 */
    public static WebDavConfig loadConfig(Context c) {
        return new WebDavConfig(getServerUrl(c), getUsername(c), getPassword(c),
                getRemoteRoot(c), isInsecureTls(c));
    }
}
