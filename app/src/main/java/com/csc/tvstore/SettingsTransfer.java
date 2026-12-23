package com.csc.tvstore;

import android.content.Context;
import android.text.TextUtils;

import org.json.JSONException;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 设置项导入导出：把 WebDAV 地址/账号/密码/根目录、清理开关、深浅主题
 * 打包成一个 JSON，既能写成本机文件，也能放到云端根目录，换台电视直接导入。
 *
 * 备份文件里密码是明文，导出前界面会提示；导入时如果文件里没有 password 字段，
 * 就保留本机原有密码，方便分享"只含服务器信息"的配置给家人。
 */
public final class SettingsTransfer {

    /** 云端备份文件名（放在配置的远端根目录下）。 */
    public static final String CLOUD_FILE = "TVStore_settings.json";

    private static final String TYPE = "tvstore-settings";

    private SettingsTransfer() {
    }

    /** 本机备份固定用这个名字：不带时间戳，每次导出直接覆盖上一份。 */
    public static String localFileName() {
        return "TVStore_settings.json";
    }

    /** 按当前已保存的偏好生成 JSON 文本。 */
    public static String build(Context context) throws JSONException {
        String exportedAt = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssZ", Locale.US)
                .format(new Date());
        JSONObject json = new JSONObject();
        json.put("type", TYPE);
        json.put("app", context.getPackageName());
        json.put("version_code", BuildConfig.VERSION_CODE);
        json.put("version_name", BuildConfig.VERSION_NAME);
        json.put("exported_at", exportedAt);
        json.put("server_url", PreferenceStore.getServerUrl(context));
        json.put("username", PreferenceStore.getUsername(context));
        json.put("password", PreferenceStore.getPassword(context));
        json.put("remote_root", PreferenceStore.getRemoteRoot(context));
        json.put("insecure_tls", PreferenceStore.isInsecureTls(context));
        json.put("auto_clean_after_install", PreferenceStore.isAutoCleanAfterInstall(context));
        json.put("theme_light", PreferenceStore.isLightTheme(context));
        // GitHub 更新页的配置一起带走：应用↔仓库对应表、下载通道、可选 Token
        JSONObject sources = new JSONObject();
        for (Map.Entry<String, String> entry : GitHubSourceStore.all(context).entrySet()) {
            sources.put(entry.getKey(), entry.getValue());
        }
        json.put("gh_sources", sources);
        json.put("gh_channel", PreferenceStore.getGhChannel(context));
        json.put("gh_token", PreferenceStore.getGitHubToken(context));
        // “包名 → 应用名”记忆表：换台设备后，未安装的条目也能直接显示软件名
        json.put("app_names", PreferenceStore.appNames(context));
        return json.toString(2);
    }

    /** GitHub 更新页的配置：来源表整表覆盖，通道校验后才写，Token 有才写。 */
    private static void applyGitHub(Context context, JSONObject json) throws JSONException {
        if (json.has("gh_sources")) {
            JSONObject sources = json.optJSONObject("gh_sources");
            Map<String, String> map = new LinkedHashMap<>();
            if (sources != null) {
                Iterator<String> keys = sources.keys();
                while (keys.hasNext()) {
                    String pkg = keys.next();
                    // 必须用 normalizeSource：它先判网盘链接原样保留，
                    // 用 normalizeRepo 会把蓝奏分享（含 #提取码、|文件名）判成非法而丢弃
                    String repo = GitHubSourceStore.normalizeSource(sources.optString(pkg, ""));
                    if (repo != null) {
                        map.put(pkg, repo);
                    }
                }
            }
            GitHubSourceStore.saveAll(context, map);
        }
        if (json.has("gh_channel")) {
            String channel = json.optString("gh_channel", "");
            // 通道值可能来自旧备份，序号越界或格式不对就保留本机现值
            if (GitHubSourceStore.isValidChannel(channel)) {
                PreferenceStore.setGhChannel(context, channel);
            }
        }
        if (json.has("gh_token")) {
            PreferenceStore.setGitHubToken(context, json.optString("gh_token", ""));
        }
    }

    /**
     * 把 JSON 文本写进偏好。校验不通过时抛 IllegalArgumentException（消息可直接展示）。
     *
     * @return 导入后的服务器地址，供调用方提示"已导入 <地址>"
     */
    public static String apply(Context context, String text) throws JSONException {
        if (TextUtils.isEmpty(text)) {
            throw new IllegalArgumentException("文件是空的");
        }
        JSONObject json = new JSONObject(text.trim());
        String type = json.optString("type", "");
        String server = json.optString("server_url", "").trim();
        if (!TYPE.equals(type) && TextUtils.isEmpty(server)) {
            throw new IllegalArgumentException("内容不是本应用的设置备份");
        }
        if (TextUtils.isEmpty(server)) {
            throw new IllegalArgumentException("备份里没有服务器地址");
        }

        String username = json.optString("username", "");
        String password = json.has("password")
                ? json.optString("password", "") : PreferenceStore.getPassword(context);
        String root = json.optString("remote_root", "/");
        boolean insecure = json.optBoolean("insecure_tls", false);

        PreferenceStore.save(context, server, username, password, root, insecure);
        if (json.has("auto_clean_after_install")) {
            PreferenceStore.setAutoCleanAfterInstall(context,
                    json.optBoolean("auto_clean_after_install", true));
        }
        if (json.has("theme_light")) {
            PreferenceStore.setLightTheme(context, json.optBoolean("theme_light", false));
        }
        applyGitHub(context, json);
        // 老备份里没有这个字段，跳过即可
        if (json.has("app_names")) {
            PreferenceStore.mergeAppNames(context, json.optJSONObject("app_names"));
        }

        // 导入的是完整配置：标记为已植入默认值，避免下次启动再把默认值补进来
        PreferenceStore.markDefaultsSeeded(context);
        return PreferenceStore.getServerUrl(context);
    }
}
