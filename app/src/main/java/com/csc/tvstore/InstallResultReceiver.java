package com.csc.tvstore;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.text.TextUtils;
import android.widget.Toast;

/**
 * 会话安装的结果回调：成功提示安装完成，失败把系统给的 status message 直接给用户看。
 * 只用于 ApkInstaller 走 PackageInstaller 会话的那条链路（主页仍用自己的 receiver）。
 */
public class InstallResultReceiver extends BroadcastReceiver {

    public static final String EXTRA_APK_NAME = "apk_name";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) {
            return;
        }
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -1);
        String apkName = intent.getStringExtra(EXTRA_APK_NAME);
        if (TextUtils.isEmpty(apkName)) {
            apkName = "";
        }
        // -1 = STATUS_PENDING_USER_ACTION：系统不是拒绝，而是要求用户在一个系统界面上点「安装」
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirmation = null;
            try {
                confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            } catch (Throwable ignored) {
                // 取不到就下面提示
            }
            if (confirmation != null) {
                confirmation.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    context.startActivity(confirmation);
                    return;
                } catch (Throwable ignored) {
                    // 后台启动被拦，退回提示
                }
            }
            Toast.makeText(context, R.string.install_need_confirm, Toast.LENGTH_LONG).show();
            return;
        }
        if (status == PackageInstaller.STATUS_SUCCESS) {
            Toast.makeText(context, context.getString(R.string.install_ok_short, apkName),
                    Toast.LENGTH_SHORT).show();
            return;
        }
        String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
        if (TextUtils.isEmpty(message)) {
            message = describeStatus(status);
        }
        Toast.makeText(context, context.getString(R.string.install_failed_toast, message),
                Toast.LENGTH_LONG).show();
    }

    /** 系统有时只回一个 status 码不带说明，这里翻成人话（用字面量，避免个别常量在某些 SDK 上缺失）。 */
    private static String describeStatus(int status) {
        switch (status) {
            case 1:  // STATUS_FAILURE
                return "系统拒绝安装（常见原因：签名不一致、版本降级或被安全策略拦截）";
            case 2:  // STATUS_FAILURE_BLOCKED
                return "安装被系统阻止（可能被设备管理策略或安全软件拦截）";
            case 3:  // STATUS_FAILURE_ABORTED
                return "安装被中止";
            case 4:  // STATUS_FAILURE_INVALID
                return "安装包无效或已损坏";
            case 5:  // STATUS_FAILURE_CONFLICT
                return "与已安装的同包名应用冲突，请先卸载";
            case 6:  // STATUS_FAILURE_STORAGE
            case 8:  // STATUS_FAILURE_INSUFFICIENT_STORAGE
                return "存储空间不足";
            case 7:  // STATUS_FAILURE_INCOMPATIBLE
                return "设备与安装包不兼容";
            default:
                return "status=" + status;
        }
    }
}
