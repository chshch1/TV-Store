package com.csc.tvstore;

import android.app.Activity;
import android.content.Context;

/** 按本地偏好在页面创建前切换深色 / 浅色主题。 */
public final class ThemeHelper {

    /** 深色主题下的角标色（同时作为状态语义标记使用）。 */
    public static final int TONE_UPGRADE = 0xFFFF4D4F;   // 红：可升级 / 待上传
    public static final int TONE_OK = 0xFF7BD88F;        // 绿：已安装 / 已同步
    public static final int TONE_INFO = 0xFF4FC3F7;      // 青：未安装
    public static final int TONE_MUTED = 0xFF9AA5B1;     // 灰：无法比较 / 云端缺失

    private ThemeHelper() {
    }

    /**
     * 角标颜色的浅色主题替代值。
     * 深色主题那套高饱和色在浅底上对比度只有 1.6~3.0:1（几乎看不清），
     * 这里换同色系的深色调，浅底上 3.6~5.4:1。
     */
    public static int tone(Context context, int toneColor) {
        if (context == null || !PreferenceStore.isLightTheme(context)) {
            return toneColor;
        }
        switch (toneColor) {
            case TONE_UPGRADE:
                return 0xFFD9363E;
            case TONE_OK:
                return 0xFF1F9254;
            case TONE_INFO:
                return 0xFF0B69A3;
            case TONE_MUTED:
                return 0xFF5C6773;
            default:
                return toneColor;
        }
    }

    /** 当前偏好对应的主题资源，用于判断页面是否需要重建。 */
    public static int resolve(Activity activity) {
        return PreferenceStore.isLightTheme(activity)
                ? R.style.AppTheme_Light : R.style.AppTheme;
    }

    /**
     * 必须在 super.onCreate 之前调用：attach 阶段就会按 manifest 主题解析窗口背景，
     * 晚调的话浅色主题会先闪一下深色底。
     *
     * @return 本次实际应用的主题资源 id，记到字段里供 onResume 比对
     */
    public static int apply(Activity activity) {
        int res = resolve(activity);
        activity.setTheme(res);
        return res;
    }
}
