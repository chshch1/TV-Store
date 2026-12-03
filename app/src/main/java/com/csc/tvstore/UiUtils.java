package com.csc.tvstore;

import android.app.Activity;
import android.content.Context;
import android.content.res.TypedArray;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;

/**
 * 各页面共用的小工具：主题取色、dp 换算、异常文案，以及"页面还活着再更新 UI"的安全回调。
 * 以前这些方法在 5 个 Activity 里各抄了一份，改配色要改多处。
 */
public final class UiUtils {

    private UiUtils() {
    }

    public static int primaryColor(Context context) {
        return colorAttr(context, R.attr.colorTextPrimary, 0xFFECEFF4);
    }

    public static int secondaryColor(Context context) {
        return colorAttr(context, R.attr.colorTextSecondary, 0xFF9AA5B1);
    }

    private static int colorAttr(Context context, int attr, int fallback) {
        TypedArray attrs = context.obtainStyledAttributes(new int[]{attr});
        int color = attrs.getColor(0, fallback);
        attrs.recycle();
        return color;
    }

    public static int dp(Context context, int value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    public static String describe(Throwable e) {
        if (e == null) {
            return "";
        }
        String message = e.getMessage();
        return TextUtils.isEmpty(message) ? e.getClass().getSimpleName() : message;
    }

    /** 主线程回帖，但页面已经 finish/destroy 就丢掉这次更新，避免 BadTokenException 与空引用。 */
    public static void runOnUi(Activity activity, Handler handler, Runnable action) {
        if (action == null) {
            return;
        }
        Handler target = handler != null ? handler : new Handler(Looper.getMainLooper());
        target.post(() -> {
            if (activity == null) {
                action.run();
                return;
            }
            if (activity.isFinishing()) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1
                    && activity.isDestroyed()) {
                return;
            }
            action.run();
        });
    }

    public static void runOnUi(Activity activity, Runnable action) {
        runOnUi(activity, null, action);
    }
}
