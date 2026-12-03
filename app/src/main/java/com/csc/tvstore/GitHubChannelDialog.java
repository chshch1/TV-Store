package com.csc.tvstore;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.text.InputType;
import android.text.TextUtils;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;

/**
 * 下载通道选择：自动（先测速再选最快的）、直连、逐个镜像，另外提供 GitHub Token 输入。
 * 批量更新页和单个应用详情页共用这一套。
 */
public final class GitHubChannelDialog {

    private GitHubChannelDialog() {
    }

    /** 通道说明文字，放在页面第二行。 */
    public static String channelLine(Context context) {
        return context.getString(R.string.gh_channel_line, GitHubDownloader.modeLabel(context));
    }

    public static void show(final Activity activity, final Runnable onChanged) {
        String[] labels = new String[3 + GitHubDownloader.MIRRORS.length];
        final String[] values = new String[labels.length];
        labels[0] = activity.getString(R.string.gh_channel_auto);
        values[0] = GitHubDownloader.MODE_AUTO;
        labels[1] = activity.getString(R.string.gh_channel_direct);
        values[1] = GitHubDownloader.MODE_DIRECT;
        for (int i = 0; i < GitHubDownloader.MIRRORS.length; i++) {
            labels[2 + i] = activity.getString(R.string.gh_channel_mirror,
                    GitHubDownloader.hostOf(GitHubDownloader.MIRRORS[i]));
            values[2 + i] = GitHubDownloader.MODE_MIRROR + i;
        }
        labels[labels.length - 1] = activity.getString(R.string.gh_token_title);
        values[labels.length - 1] = "token";

        AlertDialog alert = new AlertDialog.Builder(activity)
                .setTitle(R.string.gh_channel_title)
                .setItems(labels, (dialog, which) -> {
                    if ("token".equals(values[which])) {
                        showTokenDialog(activity, onChanged);
                        return;
                    }
                    GitHubDownloader.setMode(activity, values[which]);
                    if (GitHubDownloader.MODE_AUTO.equals(values[which])) {
                        // 自动模式顺手测一次速，选最快的通道作为首选
                        Toast.makeText(activity, R.string.gh_channel_probe,
                                Toast.LENGTH_SHORT).show();
                        new Thread(() -> {
                            GitHubDownloader.probeAutoChannel(activity);
                            activity.runOnUiThread(() -> {
                                Toast.makeText(activity,
                                        activity.getString(R.string.gh_channel_auto_probed,
                                                GitHubDownloader.autoChannelLabel()),
                                        Toast.LENGTH_SHORT).show();
                                if (onChanged != null) {
                                    onChanged.run();
                                }
                            });
                        }, "gh-probe").start();
                        return;
                    }
                    if (onChanged != null) {
                        onChanged.run();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        RoundDialog.apply(alert);
        alert.show();
    }

    private static void showTokenDialog(final Activity activity, final Runnable onChanged) {
        final EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint(R.string.gh_token_hint);
        input.setSingleLine(true);
        input.setText(PreferenceStore.getGitHubToken(activity));
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, 0, pad, 0);
        box.addView(input);
        RoundDialog.formDialog(activity, R.string.gh_token_title,
                activity.getString(R.string.gh_token_hint), box, R.string.confirm, () -> {
                    String token = input.getText().toString().trim();
                    if (!TextUtils.isEmpty(token) && !token.startsWith("ghp_")
                            && !token.startsWith("github_pat_")) {
                        Toast.makeText(activity, R.string.gh_token_prefix_hint,
                                Toast.LENGTH_SHORT).show();
                    }
                    PreferenceStore.setGitHubToken(activity, token);
                    if (onChanged != null) {
                        onChanged.run();
                    }
                    return true;
                });
    }
}
