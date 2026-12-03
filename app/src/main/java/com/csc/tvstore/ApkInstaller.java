package com.csc.tvstore;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.text.TextUtils;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;

/**
 * 安装链路（详情页等非主页场景共用）：会话安装 → 显式/隐式 content:// → 公共目录 file://。
 * 主页有额外的安装结果回写与旧备份清理，仍走 MainActivity 自己的实现；这里只管"把安装器叫起来"。
 */
public final class ApkInstaller {

    public static final String APK_MIME = "application/vnd.android.package-archive";
    private static final String TAG = "ApkInstaller";

    private ApkInstaller() {
    }

    /** 返回 true 表示已经成功把安装界面交给系统。 */
    public static boolean install(Activity activity, File apk) {
        if (activity == null || apk == null || !apk.exists()) {
            return false;
        }
        // Android 8.0+ 需要"安装未知应用"权限
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !activity.getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(activity, R.string.allow_unknown_sources, Toast.LENGTH_LONG).show();
            try {
                activity.startActivity(new Intent("android.settings.MANAGE_UNKNOWN_APP_SOURCES",
                        Uri.parse("package:" + activity.getPackageName())));
            } catch (Exception ignored) {
                // 老系统没有这个设置页
            }
            return true;
        }

        // 装之前先自查：降级覆盖 / 签名不一致，系统只会回报一个含糊的 status=-1
        String blocked = precheck(activity, apk);
        if (blocked != null) {
            Toast.makeText(activity, blocked, Toast.LENGTH_LONG).show();
            return true;
        }

        // Android 6/7 的盒子多认「公共目录 + file://」，先走这条老路
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.N) {
            if (installFromPublicCopy(activity, apk)) {
                return true;
            }
            if (installBySession(activity, apk)) {
                return true;
            }
            return installVisible(activity, apk);
        }

        // Android 8+ 会话安装最稳
        if (installBySession(activity, apk)) {
            return true;
        }
        if (installVisible(activity, apk)) {
            return true;
        }
        return installFromPublicCopy(activity, apk);
    }

    /** 显式组件 → 隐式 content Intent */
    private static boolean installVisible(Activity activity, File apk) {
        Uri uri = LocalFileProvider.uriFor(activity, apk);
        if (installExplicit(activity, uri)) {
            return true;
        }
        Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        if (tryStart(activity, install)) {
            return true;
        }
        Intent view = new Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, APK_MIME)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
        return tryStart(activity, view);
    }

    private static boolean installExplicit(Activity activity, Uri uri) {
        String[][] candidates = {
                {"com.android.packageinstaller", "com.android.packageinstaller.PackageInstallerActivity"},
                {"com.google.android.packageinstaller", "com.android.packageinstaller.PackageInstallerActivity"},
                {"com.android.packageinstaller", "com.android.packageinstaller.InstallAppProgress"},
                {"com.lenovo.packageinstaller", "com.lenovo.packageinstaller.PackageInstallerActivity"}
        };
        for (String[] candidate : candidates) {
            Intent view = new Intent(Intent.ACTION_VIEW)
                    .setClassName(candidate[0], candidate[1])
                    .setDataAndType(uri, APK_MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (tryStart(activity, view)) {
                return true;
            }
            Intent install = new Intent(Intent.ACTION_INSTALL_PACKAGE)
                    .setClassName(candidate[0], candidate[1])
                    .setDataAndType(uri, APK_MIME)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION
                            | Intent.FLAG_ACTIVITY_NEW_TASK);
            if (tryStart(activity, install)) {
                return true;
            }
        }
        return false;
    }

    /** 会话安装：不弹系统安装器界面，结果由 InstallResultReceiver 回报 */
    private static boolean installBySession(Activity activity, File apk) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            return false;
        }
        PackageInstaller installer = activity.getPackageManager().getPackageInstaller();
        PackageInstaller.Session session = null;
        int sessionId = -1;
        try {
            PackageInstaller.SessionParams params =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            sessionId = installer.createSession(params);
            session = installer.openSession(sessionId);

            FileInputStream input = new FileInputStream(apk);
            OutputStream output = session.openWrite("base.apk", 0, apk.length());
            try {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) != -1) {
                    output.write(buffer, 0, read);
                }
                output.flush();
                session.fsync(output);
            } finally {
                try {
                    output.close();
                } catch (Exception ignored) {
                    // 忽略
                }
                input.close();
            }

            Intent result = new Intent(activity, InstallResultReceiver.class)
                    .putExtra(InstallResultReceiver.EXTRA_APK_NAME, apk.getName());
            PendingIntent pending = PendingIntent.getBroadcast(activity, sessionId, result,
                    PendingIntent.FLAG_UPDATE_CURRENT);
            session.commit(pending.getIntentSender());
            session.close();
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "会话安装失败，改用可见安装器", t);
            if (session != null) {
                try {
                    session.close();
                } catch (Exception ignored) {
                    // 忽略
                }
            }
            if (sessionId != -1) {
                try {
                    installer.abandonSession(sessionId);
                } catch (Exception ignored) {
                    // 忽略
                }
            }
            return false;
        }
    }

    /**
     * 安装前的本地自查，命中就直接给明确原因，不用等系统回一个 status=-1。
     * 返回 null 表示没发现问题。
     */
    private static String precheck(Activity activity, File apk) {
        PackageManager pm = activity.getPackageManager();
        PackageInfo archive;
        try {
            archive = pm.getPackageArchiveInfo(apk.getAbsolutePath(),
                    PackageManager.GET_SIGNATURES);
        } catch (Throwable t) {
            archive = null;
        }
        if (archive == null) {
            return "安装包无法解析，文件可能下载不完整或已损坏";
        }
        PackageInfo installed;
        try {
            installed = pm.getPackageInfo(archive.packageName, PackageManager.GET_SIGNATURES);
        } catch (PackageManager.NameNotFoundException e) {
            // 本机没装过，全新安装，没有覆盖冲突
            return null;
        } catch (Throwable t) {
            return null;
        }
        if (installed.versionCode > archive.versionCode) {
            return "装不了：目标 versionCode " + archive.versionCode
                    + " 低于已安装的 " + installed.versionCode
                    + "，Android 不允许降级覆盖，请先卸载再安装";
        }
        if (!sameSignature(installed, archive)) {
            return "装不了：安装包签名与已装版本不一致，请先卸载再安装";
        }
        return null;
    }

    private static boolean sameSignature(PackageInfo installed, PackageInfo archive) {
        try {
            if (installed.signatures == null || archive.signatures == null
                    || installed.signatures.length == 0 || archive.signatures.length == 0) {
                return true;
            }
            return installed.signatures[0].equals(archive.signatures[0]);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 复制到公共下载目录后走 file:// —— 只对 Android 6/7 有效（7.0 起 file:// 被 FileProvider 策略拦截） */
    private static boolean installFromPublicCopy(Activity activity, File apk) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            return false;
        }
        try {
            File publicDir = Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_DOWNLOADS);
            if (publicDir == null || (!publicDir.exists() && !publicDir.mkdirs())) {
                return false;
            }
            File copy = FileUtils.uniqueFile(publicDir, apk.getName());
            if (copy == null) {
                return false;
            }
            FileUtils.copyFile(apk, copy);
            if (!copy.exists() || copy.length() != apk.length()) {
                return false;
            }
            Intent intent = new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(Uri.fromFile(copy), APK_MIME)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            return tryStart(activity, intent);
        } catch (Throwable t) {
            Log.w(TAG, "公共目录安装失败", t);
            return false;
        }
    }

    private static boolean tryStart(Activity activity, Intent intent) {
        try {
            if (intent.resolveActivity(activity.getPackageManager()) == null) {
                return false;
            }
            activity.startActivity(intent);
            return true;
        } catch (Exception e) {
            Log.w(TAG, "启动安装器失败：" + intent, e);
            return false;
        }
    }
}
