package com.csc.tvstore;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;

/**
 * 把系统 AlertDialog 的直角窗口背景换成圆角面板，视觉上和页面里的卡片一致。
 * 深色主题用 #161B22，浅色主题用白色，圆角 18dp。
 */
public final class RoundDialog {

    private static final int RADIUS_DP = 18;
    private static final int PANEL_DARK = 0xFF161B22;
    private static final int PANEL_LIGHT = 0xFFFFFFFF;

    private RoundDialog() {
    }

    /** 在 dialog.show() 之后（或 show 之前）调用都可以。 */
    public static void apply(Dialog dialog) {
        apply(dialog, -1);
    }

    /**
     * 同上，并把焦点放到指定按钮上（DialogInterface.BUTTON_*）。
     * 必须走这里而不是自己 setOnShowListener，否则会顶掉按钮样式。
     */
    public static void apply(Dialog dialog, final int focusButton) {
        if (dialog == null) {
            return;
        }
        Window window = dialog.getWindow();
        if (window == null) {
            return;
        }
        float density = dialog.getContext().getResources().getDisplayMetrics().density;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setColor(PreferenceStore.isLightTheme(dialog.getContext()) ? PANEL_LIGHT : PANEL_DARK);
        bg.setCornerRadius(RADIUS_DP * density);
        window.setBackgroundDrawable(bg);

        // 弹窗里的按钮也换成页面统一的 TvButton 背景，遥控器上才看得到焦点落在哪个按钮
        if (dialog instanceof AlertDialog) {
            final AlertDialog alert = (AlertDialog) dialog;
            alert.setOnShowListener(d -> {
                styleButtons(alert);
                if (focusButton != -1) {
                    focusButton(alert, focusButton);
                }
            });
        }
    }


    /**
     * 让指定按钮拿到初始焦点。
     * 只 requestFocus 没用：AlertDialog 的按钮栏按「左→右 = negative→positive」排，
     * 系统算默认焦点时取的是第一个可聚焦按钮，随后的焦点分配会把我们抢到的焦点顶掉。
     * 所以这里直接把目标按钮挪到按钮栏首位，再补两次请求（当帧 + 260ms）兜底。
     */
    private static void focusButton(AlertDialog alert, int focusButton) {
        final Button target = alert.getButton(focusButton);
        if (target == null) {
            return;
        }
        ViewParent parent = target.getParent();
        if (parent instanceof ViewGroup) {
            ViewGroup bar = (ViewGroup) parent;
            if (bar.indexOfChild(target) > 0) {
                bar.removeView(target);
                bar.addView(target, 0);
            }
        }
        final Runnable grab = () -> {
            if (target.isShown() && !target.isFocused()) {
                target.setFocusable(true);
                target.setFocusableInTouchMode(true);
                target.requestFocus();
            }
        };
        target.post(grab);
        target.postDelayed(grab, 260);
    }


    /**
     * 用自绘按钮栏替换系统按钮：系统 ButtonBarLayout 的初始焦点固定给最左按钮，
     * 且顺序改不动，所以确认类弹窗一律走这里，焦点才真正可控。
     */
    public static AlertDialog actionDialog(android.app.Activity activity, int titleRes,
                                           CharSequence message, Runnable onConfirm) {
        View bar = activity.getLayoutInflater().inflate(R.layout.dialog_action_buttons, null);
        final AlertDialog alert = new AlertDialog.Builder(activity)
                .setTitle(titleRes)
                .setMessage(message)
                .setView(bar)
                .create();
        apply(alert);
        Button ok = bar.findViewById(R.id.btn_dialog_ok);
        Button cancel = bar.findViewById(R.id.btn_dialog_cancel);
        ok.setOnClickListener(v -> {
            alert.dismiss();
            if (onConfirm != null) {
                onConfirm.run();
            }
        });
        cancel.setOnClickListener(v -> alert.dismiss());
        alert.show();
        final Runnable grab = () -> {
            if (ok.isShown() && !ok.isFocused()) {
                ok.requestFocus();
            }
        };
        ok.post(grab);
        ok.postDelayed(grab, 300);
        return alert;
    }

    /** 表单提交回调：返回 false 表示校验没通过，弹窗保持打开。 */
    public interface Submit {
        boolean onSubmit();
    }

    /** 一栏空白按钮容器，按钮按传入顺序从左到右排。 */
    private static LinearLayout emptyBar(android.app.Activity activity) {
        LinearLayout bar = new LinearLayout(activity);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        int padH = UiUtils.dp(activity, 24);
        bar.setPadding(padH, UiUtils.dp(activity, 12), padH, UiUtils.dp(activity, 8));
        return bar;
    }

    private static Button addBarButton(android.app.Activity activity, LinearLayout bar,
                                       CharSequence label) {
        Button button = (Button) activity.getLayoutInflater()
                .inflate(R.layout.dialog_tv_button, bar, false);
        button.setText(label);
        if (bar.getChildCount() > 0) {
            LinearLayout.LayoutParams lp =
                    (LinearLayout.LayoutParams) button.getLayoutParams();
            lp.setMarginStart(UiUtils.dp(activity, 16));
            button.setLayoutParams(lp);
        }
        bar.addView(button);
        return button;
    }

    /** 把焦点钉在某个按钮上：当帧 + 300ms 各请求一次，压过系统的默认焦点分配。 */
    private static void grabFocus(final View target) {
        if (target == null) {
            return;
        }
        final Runnable grab = () -> {
            if (target.isShown() && !target.isFocused()) {
                target.requestFocus();
            }
        };
        target.post(grab);
        target.postDelayed(grab, 300);
    }

    /**
     * 通用按钮栏弹窗：labels 从左到右排，focusIndex 指定初始焦点，
     * actions 与 labels 一一对应（null 表示点了只关闭）。
     */
    public static AlertDialog buttonsDialog(android.app.Activity activity, int titleRes,
                                            CharSequence message, CharSequence[] labels,
                                            int focusIndex, final Runnable[] actions) {
        LinearLayout bar = emptyBar(activity);
        final AlertDialog alert = new AlertDialog.Builder(activity)
                .setTitle(titleRes)
                .setMessage(message)
                .setView(bar)
                .create();
        apply(alert);
        Button[] buttons = new Button[labels.length];
        for (int i = 0; i < labels.length; i++) {
            final int index = i;
            buttons[i] = addBarButton(activity, bar, labels[i]);
            buttons[i].setOnClickListener(v -> {
                alert.dismiss();
                if (actions != null && index < actions.length && actions[index] != null) {
                    actions[index].run();
                }
            });
        }
        alert.show();
        if (focusIndex >= 0 && focusIndex < buttons.length) {
            grabFocus(buttons[focusIndex]);
        }
        return alert;
    }

    /**
     * 表单弹窗：content 里放输入框，按钮固定「确定 / 取消」，焦点在「确定」。
     * submit 返回 false 时弹窗不关，方便就地提示「名字不合法」。
     */
    public static AlertDialog formDialog(android.app.Activity activity, int titleRes,
                                         CharSequence message, View content, int confirmRes,
                                         final Submit submit) {
        LinearLayout container = new LinearLayout(activity);
        container.setOrientation(LinearLayout.VERTICAL);
        if (content != null) {
            ViewParent parent = content.getParent();
            if (parent instanceof ViewGroup) {
                ((ViewGroup) parent).removeView(content);
            }
            container.addView(content, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        LinearLayout bar = emptyBar(activity);
        container.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        final AlertDialog alert = new AlertDialog.Builder(activity)
                .setTitle(titleRes)
                .setMessage(message)
                .setView(container)
                .create();
        apply(alert);
        final Button ok = addBarButton(activity, bar,
                activity.getString(confirmRes > 0 ? confirmRes : R.string.confirm));
        Button cancel = addBarButton(activity, bar, activity.getString(R.string.cancel));
        ok.setOnClickListener(v -> {
            if (submit == null || submit.onSubmit()) {
                alert.dismiss();
            }
        });
        cancel.setOnClickListener(v -> alert.dismiss());
        alert.show();
        grabFocus(ok);
        return alert;
    }

    private static void styleButtons(AlertDialog alert) {
        Context context = alert.getContext();
        int[] kinds = {
                DialogInterface.BUTTON_POSITIVE,
                DialogInterface.BUTTON_NEGATIVE,
                DialogInterface.BUTTON_NEUTRAL
        };
        for (int kind : kinds) {
            Button button = alert.getButton(kind);
            if (button == null) {
                continue;
            }
            button.setBackgroundResource(R.drawable.bg_button);
            button.setTextColor(UiUtils.primaryColor(context));
            button.setAllCaps(false);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setMinHeight(0);
            button.setMinimumHeight(0);
            int padH = UiUtils.dp(context, 16);
            int padV = UiUtils.dp(context, 8);
            button.setPadding(padH, padV, padH, padV);
        }
    }
}
