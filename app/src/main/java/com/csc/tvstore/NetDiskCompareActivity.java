package com.csc.tvstore;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.View;
import android.widget.AdapterView;
import android.widget.GridView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 网盘版本对比：把「蓝奏云 / 123 网盘分享里的包」和「本机已装版本」摆在一起比。
 *
 * 远程版本靠 HTTP Range 只读 APK 尾部清单（几十 KB），不整包下载；
 * 直链取不到时（123 免登录必然 5112）仍然显示文件名、大小、更新时间，并把原因写清楚。
 * 远程更新时可以直接「下载并安装」，或者把直链抄到别的下载器里。
 */
public class NetDiskCompareActivity extends Activity {

    private int appliedThemeRes;

    private TextView statusText;
    private TextView hintText;
    private TextView emptyText;
    private GridView listView;
    private EntryAdapter adapter;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Row> rows = new ArrayList<>();
    private final List<InstalledApp> installed = new ArrayList<>();
    /** 后台探测线程只读这份快照，避免和 UI 线程同时增删同一个 List */
    private volatile List<InstalledApp> installedSnapshot = new ArrayList<>();

    private volatile boolean checking;
    private ExecutorService pool;
    private boolean initialFocusDone;

    private final AtomicBoolean downloadCancel = new AtomicBoolean(false);
    private volatile boolean downloading;

    /** 一行 = 一个网盘来源。 */
    private static final class Row {
        final NetDiskSource source;
        String remoteName = "";
        long size;
        String sizeText = "";
        String timeText = "";
        String remoteVersion = "";
        long remoteCode = -1;
        String localVersion = "";
        long localCode = -1;
        boolean installed;
        String packageName = "";
        String directLink = "";
        /** 蓝奏直链要带的会话 cookie（acw_sc__v2 / phpsessid） */
        String cookie = "";
        /** 直链 / 版本读取受限的原因，展示在副标题里 */
        String note = "";
        /** 解析彻底失败 */
        String error = "";
        boolean checking;
        int state;

        static final int CHECKING = 0;
        static final int UPDATE = 1;
        static final int SAME = 2;
        static final int LOCAL_NEWER = 3;
        static final int NOT_INSTALLED = 4;
        static final int BLOCKED = 5;
        static final int FAILED = 6;

        Row(NetDiskSource source) {
            this.source = source;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedThemeRes = ThemeHelper.apply(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_netdisk);
        TopBar.setup(this, TopBar.NETDISK);

        statusText = findViewById(R.id.nd_status);
        hintText = findViewById(R.id.nd_hint);
        emptyText = findViewById(R.id.nd_empty);
        listView = findViewById(R.id.nd_list);

        adapter = new EntryAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> showRowMenu(position));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            showLinkDialog(position);
            return true;
        });

        View statusRow = findViewById(R.id.nd_status_row);
        if (statusRow != null) {
            statusRow.setOnClickListener(v -> {
                if (!checking) {
                    checkAll();
                }
            });
        }

        for (NetDiskSource source : NetDiskSource.presets()) {
            rows.add(new Row(source));
        }
        listView.requestFocus();
        loadInstalledThenCheck();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (appliedThemeRes != ThemeHelper.resolve(this)) {
            recreate();
            return;
        }
        // 安装完回到本页：本机版本可能变了，重算角标（不再打网络）
        if (!rows.isEmpty() && !checking) {
            refreshInstalledOnly();
        }
    }

    private void refreshInstalledOnly() {
        new Thread(() -> {
            try {
                final List<InstalledApp> loaded = InstalledAppRepository.load(this);
                UiUtils.runOnUi(this, ui, () -> {
                    installed.clear();
                    installed.addAll(loaded);
                    installedSnapshot = new ArrayList<>(loaded);
                    for (Row row : rows) {
                        bindLocal(row);
                        row.state = stateOf(row);
                    }
                    render();
                });
            } catch (Exception ignored) {
                // 读不到就保持原样
            }
        }, "nd-installed").start();
    }

    private void loadInstalledThenCheck() {
        statusText.setTextColor(UiUtils.secondaryColor(this));
        statusText.setText(R.string.nd_status_checking);
        new Thread(() -> {
            List<InstalledApp> loaded = new ArrayList<>();
            try {
                loaded = InstalledAppRepository.load(this);
            } catch (Exception ignored) {
                // 读不到已装列表不致命，最多显示“未安装”
            }
            final List<InstalledApp> result = loaded;
            UiUtils.runOnUi(this, ui, () -> {
                installed.clear();
                installed.addAll(result);
                installedSnapshot = new ArrayList<>(result);
                for (Row row : rows) {
                    bindLocal(row);
                }
                render();
                checkAll();
            });
        }, "nd-installed").start();
    }

    /** 按包名把本机版本填进行里。 */
    private void bindLocal(Row row) {
        String pkg = !TextUtils.isEmpty(row.packageName) ? row.packageName : row.source.pkg;
        InstalledApp app = null;
        for (InstalledApp candidate : installedSnapshot) {
            if (candidate.packageName != null && candidate.packageName.equals(pkg)) {
                app = candidate;
                break;
            }
        }
        if (app == null) {
            row.installed = false;
            row.localVersion = "";
            row.localCode = -1;
            return;
        }
        row.installed = true;
        row.localVersion = app.versionName == null ? "" : app.versionName;
        row.localCode = app.versionCode;
    }

    // ------------------------------------------------------------------ 检测

    private void checkAll() {
        if (checking || rows.isEmpty()) {
            return;
        }
        checking = true;
        statusText.setTextColor(UiUtils.secondaryColor(this));
        statusText.setText(R.string.nd_status_checking);
        for (Row row : rows) {
            row.checking = true;
            row.error = "";
            row.note = "";
            row.state = Row.CHECKING;
        }
        render();

        if (pool != null) {
            pool.shutdownNow();
        }
        ui.removeCallbacks(watchdog);
        ui.postDelayed(watchdog, 120_000);
        pool = Executors.newFixedThreadPool(2);
        final AtomicInteger left = new AtomicInteger(rows.size());
        for (final Row row : rows) {
            pool.execute(() -> {
                probe(row);
                UiUtils.runOnUi(this, ui, () -> {
                    row.checking = false;
                    row.state = stateOf(row);
                    if (left.decrementAndGet() == 0) {
                        finishCheck();
                    } else {
                        render();
                    }
                });
            });
        }
    }

    private final Runnable watchdog = () -> {
        if (checking) {
            for (Row row : rows) {
                row.checking = false;
                row.state = stateOf(row);
            }
            finishCheck();
        }
    };

    private void finishCheck() {
        ui.removeCallbacks(watchdog);
        checking = false;
        for (Row row : rows) {
            row.checking = false;
            row.state = stateOf(row);
        }
        render();
        int updates = 0;
        int failures = 0;
        for (Row row : rows) {
            if (row.state == Row.UPDATE) {
                updates++;
            } else if (row.state == Row.FAILED) {
                failures++;
            }
        }
        statusText.setTextColor(UiUtils.secondaryColor(this));
        if (updates > 0 || failures > 0) {
            statusText.setText(getString(R.string.nd_status_summary, rows.size(), updates, failures));
        } else {
            statusText.setText(getString(R.string.nd_status_ok, rows.size()));
        }
    }

    /** 后台：解析分享 → 取直链 → Range 只读远程版本。 */
    private void probe(Row row) {
        String link = null;
        try {
            if (row.source.kind == NetDiskSource.LANZOU) {
                LanzouClient client = new LanzouClient();
                LanzouClient.Share share = client.openShare(row.source.shareUrl, row.source.pwd);
                LanzouClient.Item item = share.find(row.source.fileName);
                if (item == null) {
                    row.error = "分享里没有 " + row.source.fileName;
                    row.note = "";
                    return;
                }
                row.remoteName = item.name;
                row.sizeText = item.sizeText;
                row.timeText = item.timeText;
                link = client.directLink(share, item, row.source.pwd);
                row.cookie = client.cookieHeader();
            }
            if (!TextUtils.isEmpty(link)) {
                row.directLink = link;
                try {
                    ApkVersionProbe.Info info = RemoteApk.probeUrl(link);
                    row.remoteVersion = info.versionName;
                    row.remoteCode = info.versionCode;
                    row.packageName = info.packageName;
                    row.note = "";
                    bindLocal(row);
                } catch (RemoteApk.NoRangeException e) {
                    if (TextUtils.isEmpty(row.remoteVersion)) {
                        row.note = "服务器不支持分段读取，读不到远程版本";
                    }
                } catch (IOException e) {
                    if (TextUtils.isEmpty(row.remoteVersion)) {
                        row.note = UiUtils.describe(e);
                    }
                }
            }
            if (TextUtils.isEmpty(row.remoteVersion)) {
                applyNameVersion(row, row.source.fileName);
            }
        } catch (Exception e) {
            row.error = UiUtils.describe(e);
        }
        bindLocal(row);
    }

    /** 文件名/目录名里的版本：优先 “v1.9.3(1933)” 这种，退一步只要 (1933)。 */
    private static void applyNameVersion(Row row, String text) {
        if (text == null) {
            return;
        }
        if (TextUtils.isEmpty(row.remoteVersion)) {
            Matcher name = Pattern.compile("v(\\d+(?:\\.\\d+)+)", Pattern.CASE_INSENSITIVE).matcher(text);
            if (name.find()) {
                row.remoteVersion = name.group(1);
            }
        }
        if (row.remoteCode <= 0) {
            Matcher code = Pattern.compile("\\((\\d{3,})\\)").matcher(text);
            if (code.find()) {
                try {
                    row.remoteCode = Long.parseLong(code.group(1));
                } catch (NumberFormatException ignored) {
                    // 保持未知
                }
            }
        }
    }

    private int stateOf(Row row) {
        if (row.checking) {
            return Row.CHECKING;
        }
        if (!TextUtils.isEmpty(row.error)) {
            return Row.FAILED;
        }
        if (TextUtils.isEmpty(row.remoteVersion) && row.remoteCode <= 0) {
            return Row.BLOCKED;
        }
        if (!row.installed) {
            return Row.NOT_INSTALLED;
        }
        if (row.remoteCode > 0 && row.localCode > 0) {
            if (row.remoteCode > row.localCode) {
                return Row.UPDATE;
            }
            if (row.remoteCode < row.localCode) {
                return Row.LOCAL_NEWER;
            }
            return Row.SAME;
        }
        VersionComparator.Result order = VersionComparator.compare(row.localVersion, row.remoteVersion);
        if (order == VersionComparator.Result.REMOTE_NEWER) {
            return Row.UPDATE;
        }
        if (order == VersionComparator.Result.LOCAL_NEWER) {
            return Row.LOCAL_NEWER;
        }
        if (order == VersionComparator.Result.EQUAL) {
            return Row.SAME;
        }
        return Row.BLOCKED;
    }

    // ------------------------------------------------------------------ 渲染

    private void render() {
        List<RowItem> items = new ArrayList<>();
        for (Row row : rows) {
            RowItem item = new RowItem(titleOf(row), metaOf(row), false, row,
                    badgeOf(row), ThemeHelper.tone(this, toneOf(row)));
            item.badgeLarge = row.state == Row.UPDATE;
            items.add(item);
        }
        adapter.submit(items);
        int visible = items.size();
        emptyText.setVisibility(visible == 0 ? View.VISIBLE : View.GONE);
        if (!initialFocusDone && visible > 0) {
            initialFocusDone = true;
            listView.requestFocus();
            if (listView.getSelectedItemPosition() < 0) {
                listView.setSelection(0);
            }
        }
    }

    private String titleOf(Row row) {
        String name = TextUtils.isEmpty(row.remoteName) ? row.source.fileName : row.remoteName;
        return row.source.label + " · " + name;
    }

    private String metaOf(Row row) {
        if (!TextUtils.isEmpty(row.error)) {
            return row.source.kindName() + " · " + row.error;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(row.source.kindName());
        sb.append(" · 远程 ");
        String remote = remoteText(row);
        sb.append(remote);
        if (row.installed) {
            sb.append(" · 本机 v").append(TextUtils.isEmpty(row.localVersion) ? "?" : row.localVersion);
            if (row.localCode > 0) {
                sb.append(" (").append(row.localCode).append(')');
            }
        } else {
            sb.append(" · 本机未安装");
        }
        if (!TextUtils.isEmpty(row.sizeText)) {
            sb.append(" · ").append(row.sizeText);
        }
        if (!TextUtils.isEmpty(row.timeText)) {
            sb.append(" · ").append(row.timeText);
        }
        if (!TextUtils.isEmpty(row.note)) {
            sb.append(" · ").append(row.note);
        }
        return sb.toString();
    }

    private static String remoteText(Row row) {
        if (TextUtils.isEmpty(row.remoteVersion) && row.remoteCode <= 0) {
            return "版本未知";
        }
        StringBuilder sb = new StringBuilder();
        sb.append('v').append(TextUtils.isEmpty(row.remoteVersion) ? "?" : row.remoteVersion);
        if (row.remoteCode > 0) {
            sb.append(" (").append(row.remoteCode).append(')');
        }
        return sb.toString();
    }

    private String badgeOf(Row row) {
        switch (row.state) {
            case Row.UPDATE:
                return getString(R.string.nd_badge_update);
            case Row.SAME:
                return getString(R.string.nd_badge_same);
            case Row.LOCAL_NEWER:
                return getString(R.string.nd_badge_local_newer);
            case Row.NOT_INSTALLED:
                return getString(R.string.nd_badge_not_installed);
            case Row.BLOCKED:
                return getString(R.string.nd_badge_blocked);
            case Row.FAILED:
                return getString(R.string.nd_badge_failed);
            default:
                return getString(R.string.nd_badge_checking);
        }
    }

    private static int toneOf(Row row) {
        switch (row.state) {
            case Row.UPDATE:
                return ThemeHelper.TONE_UPGRADE;
            case Row.SAME:
                return ThemeHelper.TONE_OK;
            case Row.NOT_INSTALLED:
                return ThemeHelper.TONE_INFO;
            case Row.FAILED:
                return ThemeHelper.TONE_UPGRADE;
            default:
                return ThemeHelper.TONE_MUTED;
        }
    }

    // ------------------------------------------------------------------ 操作

    private Row rowAt(int position) {
        RowItem item = adapter.getItemAt(position);
        return item != null && item.tag instanceof Row ? (Row) item.tag : null;
    }

    private void showRowMenu(int position) {
        final Row row = rowAt(position);
        if (row == null) {
            return;
        }
        List<CharSequence> labels = new ArrayList<>();
        labels.add(getString(R.string.nd_menu_download));
        labels.add(getString(R.string.nd_menu_link));
        labels.add(getString(R.string.nd_menu_check));
        AlertDialog alert = new AlertDialog.Builder(this)
                .setTitle(titleOf(row))
                .setItems(labels.toArray(new CharSequence[0]), (dialog, which) -> {
                    if (which == 0) {
                        downloadAndInstall(row);
                    } else if (which == 1) {
                        showLinkDialog(row);
                    } else {
                        checkAll();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        RoundDialog.apply(alert);
        alert.show();
    }

    private void showLinkDialog(int position) {
        Row row = rowAt(position);
        if (row != null) {
            showLinkDialog(row);
        }
    }

    private void showLinkDialog(Row row) {
        StringBuilder message = new StringBuilder();
        message.append(row.source.kindName()).append(" · ").append(row.source.shareUrl).append("\n\n");
        if (TextUtils.isEmpty(row.directLink)) {
            message.append(getString(R.string.nd_link_missing));
            if (!TextUtils.isEmpty(row.note)) {
                message.append("\n原因：").append(row.note);
            }
        } else {
            message.append(row.directLink);
            message.append("\n\n").append(getString(R.string.nd_link_hint));
        }
        AlertDialog alert = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.nd_link_title, row.source.label))
                .setMessage(message.toString())
                .setPositiveButton(R.string.confirm, null)
                .create();
        RoundDialog.apply(alert);
        alert.show();
    }

    private void downloadAndInstall(final Row row) {
        if (downloading) {
            toast(getString(R.string.busy));
            return;
        }
        if (TextUtils.isEmpty(row.directLink)) {
            AlertDialog alert = new AlertDialog.Builder(this)
                    .setTitle(getString(R.string.nd_link_title, row.source.label))
                    .setMessage(getString(R.string.nd_link_missing)
                            + (TextUtils.isEmpty(row.note) ? "" : "\n原因：" + row.note)
                            + "\n\n" + getString(R.string.nd_blocked_hint))
                    .setPositiveButton(R.string.confirm, null)
                    .create();
            RoundDialog.apply(alert);
            alert.show();
            return;
        }
        File dest = downloadDest(row);
        if (dest == null) {
            toast(getString(R.string.storage_unavailable));
            return;
        }
        downloading = true;
        downloadCancel.set(false);
        final String name = TextUtils.isEmpty(row.remoteName) ? row.source.fileName : row.remoteName;
        final AlertDialog progress = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.nd_download_start, name))
                .setMessage(getString(R.string.nd_download_progress, 0, "0 B", "0 B"))
                .setNegativeButton(R.string.cancel, (dialog, which) -> downloadCancel.set(true))
                .setCancelable(true)
                .create();
        progress.setOnCancelListener(d -> downloadCancel.set(true));
        progress.show();
        RoundDialog.apply(progress);

        new Thread(() -> {
            try {
                RemoteApk.download(row.directLink, dest, (done, total) -> {
                    final int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                    UiUtils.runOnUi(this, ui, () -> {
                        if (!isFinishing() && progress.isShowing()) {
                            progress.setMessage(getString(R.string.nd_download_progress, percent,
                                    FileUtils.humanSize(done), FileUtils.humanSize(total)));
                        }
                    });
                }, downloadCancel::get, row.directLink, row.cookie);
                UiUtils.runOnUi(this, ui, () -> {
                    downloading = false;
                    progress.dismiss();
                    if (isFinishing()) {
                        return;
                    }
                    installAfterDownload(dest, row);
                });
            } catch (final RemoteApk.CancelException e) {
                UiUtils.runOnUi(this, ui, () -> {
                    downloading = false;
                    progress.dismiss();
                    toast(getString(R.string.nd_download_cancelled));
                });
            } catch (final Exception first) {
                // 蓝奏直链带令牌时效，隔久了会 403：先重解析一次再试，失败才报错
                if (row.source.kind == NetDiskSource.LANZOU && retryWithFreshLink(row, dest, progress)) {
                    UiUtils.runOnUi(this, ui, () -> {
                        downloading = false;
                        progress.dismiss();
                        if (!isFinishing()) {
                            installAfterDownload(dest, row);
                        }
                    });
                    return;
                }
                final Exception e = first;
                UiUtils.runOnUi(this, ui, () -> {
                    downloading = false;
                    progress.dismiss();
                    if (isFinishing()) {
                        return;
                    }
                    AlertDialog alert = new AlertDialog.Builder(this)
                            .setTitle(getString(R.string.nd_download_failed,
                                    TextUtils.isEmpty(e.getMessage()) ? "未知错误" : e.getMessage()))
                            .setMessage(row.directLink)
                            .setPositiveButton(R.string.confirm, null)
                            .create();
                    RoundDialog.apply(alert);
                    alert.show();
                });
            }
        }, "nd-download").start();
    }

    /** 重新解析一次直链再下载（蓝奏令牌有时效）。返回 true 表示这次下成功了。 */
    private boolean retryWithFreshLink(Row row, File dest, AlertDialog progress) {
        try {
            LanzouClient client = new LanzouClient();
            LanzouClient.Share share = client.openShare(row.source.shareUrl, row.source.pwd);
            LanzouClient.Item item = share.find(row.source.fileName);
            if (item == null) {
                return false;
            }
            final String link = client.directLink(share, item, row.source.pwd);
            row.directLink = link;
            RemoteApk.download(link, dest, (done, total) -> {
                final int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                UiUtils.runOnUi(this, ui, () -> {
                    if (!isFinishing() && progress.isShowing()) {
                        progress.setMessage(getString(R.string.nd_download_progress, percent,
                                FileUtils.humanSize(done), FileUtils.humanSize(total)));
                    }
                });
            }, downloadCancel::get, link, client.cookieHeader());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** 下载完成后先读一遍包里的真实版本，再把“远程 / 本机”摆出来让用户确认。 */
    private void installAfterDownload(final File apk, final Row row) {
        String localDesc = row.installed
                ? "v" + (TextUtils.isEmpty(row.localVersion) ? "?" : row.localVersion)
                + (row.localCode > 0 ? " (" + row.localCode + ")" : "")
                : "未安装";
        String remoteDesc = "包内版本未知";
        try {
            ApkVersionProbe.Info info = RemoteApk.probeFile(apk);
            remoteDesc = "v" + info.versionName + " (" + info.versionCode + ")";
        } catch (Exception ignored) {
            // 读不出来也照样允许安装
        }
        AlertDialog alert = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.nd_install_title))
                .setMessage(getString(R.string.nd_install_confirm, apk.getName(), remoteDesc, localDesc))
                .setPositiveButton(R.string.nd_install, (dialog, which) -> {
                    if (!ApkInstaller.install(this, apk)) {
                        toast(getString(R.string.install_no_handler, apk.getAbsolutePath()));
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        RoundDialog.apply(alert);
        alert.show();
    }

    private File downloadDest(Row row) {
        File dir = getExternalFilesDir("downloads");
        if (dir == null) {
            dir = new File(getFilesDir(), "downloads");
        }
        if (!dir.exists() && !dir.mkdirs()) {
            return null;
        }
        String name = TextUtils.isEmpty(row.remoteName) ? row.source.fileName : row.remoteName;
        if (!name.toLowerCase(Locale.ROOT).endsWith(".apk")) {
            name = name + ".apk";
        }
        return new File(dir, name);
    }

    private static String shortDate(String iso) {
        if (iso == null) {
            return "";
        }
        int t = iso.indexOf('T');
        return t > 0 ? iso.substring(0, t) : iso;
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                int position = listView.getSelectedItemPosition();
                if (position >= 0 && position < adapter.getCount()) {
                    showRowMenu(position);
                } else if (!checking) {
                    checkAll();
                }
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        ui.removeCallbacks(watchdog);
        downloadCancel.set(true);
        if (pool != null) {
            pool.shutdownNow();
        }
    }
}