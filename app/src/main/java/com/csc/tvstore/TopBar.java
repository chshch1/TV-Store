package com.csc.tvstore;

import android.app.Activity;
import android.content.Intent;
import android.content.res.TypedArray;
import android.graphics.Typeface;
import android.widget.Button;
import android.widget.TextView;

/**
 * 顶部工具条导航：WebDav、GitHub、备份、其它、设置五个入口。
 * 当前页对应的按钮加粗并使用深灰色文字，其余按钮保持常规浅色。
 */
public final class TopBar {

    public static final int MAIN = 0;
    public static final int UPDATE = 1;
    public static final int APPS = 2;
    public static final int UPLOAD = 3;
    public static final int SETTINGS = 4;
    /** 网盘版本对比页：顶栏没有对应按钮，传它表示五个按钮都不高亮 */
    public static final int NETDISK = 5;

    /** 兜底色，仅在主题属性读取失败时使用（正常走 ?attr/colorTextPrimary / colorTextSecondary）。 */
    private static final int FALLBACK_PRIMARY = 0xFFECEFF4;
    private static final int FALLBACK_SECONDARY = 0xFF9AA5B1;

    private TopBar() {
    }

    public static void setup(Activity host, int current) {
        TextView title = host.findViewById(R.id.top_title);
        if (title != null) {
            int titleRes;
            if (current == MAIN) {
                titleRes = R.string.title_main;
            } else if (current == APPS) {
                titleRes = R.string.app_list_title;
            } else if (current == SETTINGS) {
                titleRes = R.string.settings_title;
            } else if (current == UPDATE) {
                titleRes = R.string.github_update_title;
            } else if (current == NETDISK) {
                titleRes = R.string.netdisk_title;
            } else {
                titleRes = R.string.title_picker;
            }
            title.setText(titleRes);
        }

        Button home = host.findViewById(R.id.btn_home);
        Button update = host.findViewById(R.id.btn_update);
        Button apps = host.findViewById(R.id.btn_apps);
        Button upload = host.findViewById(R.id.btn_upload);
        Button settings = host.findViewById(R.id.btn_settings);

        home.setOnClickListener(v -> host.startActivity(
                new Intent(host, MainActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)));

        if (update != null) {
            update.setOnClickListener(v -> host.startActivity(
                    new Intent(host, GithubUpdateActivity.class)));
        }

        apps.setOnClickListener(v -> {
            Intent intent = new Intent(host, AppListActivity.class);
            String remoteDir = host.getIntent().getStringExtra(AppListActivity.EXTRA_REMOTE_DIR);
            if (remoteDir != null) {
                intent.putExtra(AppListActivity.EXTRA_REMOTE_DIR, remoteDir);
            }
            host.startActivity(intent);
        });

        upload.setOnClickListener(v -> host.startActivity(
                new Intent(host, LocalPickerActivity.class)));

        settings.setOnClickListener(v -> host.startActivity(
                new Intent(host, SettingsActivity.class)));

        applyStyle(host, current);
    }

    /** 只刷新按钮的加粗 / 颜色状态，不重新绑定点击事件（主页保留自己的回调时使用）。 */
    public static void applyStyle(Activity host, int current) {
        Button home = host.findViewById(R.id.btn_home);
        Button update = host.findViewById(R.id.btn_update);
        Button apps = host.findViewById(R.id.btn_apps);
        Button upload = host.findViewById(R.id.btn_upload);
        Button settings = host.findViewById(R.id.btn_settings);

        // 不再写死颜色：浅色主题下硬编码的浅灰/近白字对比度不够
        TypedArray attrs = host.obtainStyledAttributes(new int[]{
                R.attr.colorTextPrimary, R.attr.colorTextSecondary});
        int activeText = attrs.getColor(0, FALLBACK_PRIMARY);
        int normalText = attrs.getColor(1, FALLBACK_SECONDARY);
        attrs.recycle();

        Button[] buttons = {home, update, apps, upload, settings};
        for (int i = 0; i < buttons.length; i++) {
            Button button = buttons[i];
            if (button == null) {
                continue;
            }
            boolean active = i == current;
            button.setTypeface(Typeface.defaultFromStyle(active ? Typeface.BOLD : Typeface.NORMAL));
            button.setTextColor(active ? activeText : normalText);
        }
    }
}
