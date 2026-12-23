package com.csc.tvstore;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * GitHub 批量更新页：把「已安装应用 ↔ GitHub 仓库」对应表里的每个应用各查一次
 * releases/latest，和本机版本比对，逐行显示可更新 / 已最新 / 未安装 / 失败。
 * 点某一行进入详情页看更新日志与安装包，下载走自动或手选的通道。
 */
public class GithubUpdateActivity extends Activity {

    /** onCreate 时实际应用的主题资源，onResume 与当前偏好比对，变了就重建。 */
    private int appliedThemeRes;

    private TextView statusText;
    private TextView channelLine;
    private TextView emptyText;
    private android.widget.GridView listView;
    private Button addButton;
    private Button channelButton;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<Row> rows = new ArrayList<>();
    private final List<InstalledApp> installed = new ArrayList<>();
    private EntryAdapter adapter;
    private boolean initialFocusDone;

    private volatile boolean checking;
    private ExecutorService pool;
    /** 正在下载的包名，非空时禁止重复点下载。 */
    private String downloadingRow = "";
    private volatile boolean downloadCancel;
    /** 网页验证下载抓到的会话 Cookie（蓝奏验证页过后就靠它）。 */
    private volatile String webCookie = "";
    /** 网页验证下载要先记着是哪一行、哪个文件名。 */
    private Row webRow;
    private String webFileName = "";
    private static final int REQ_WEB_VERIFY = 0x51;

    /** 一行 = 一个来源（包名 + 仓库）。 */
    private static final class Row {
        String packageName;
        String repo;
        /** 来源是不是网盘分享链接（而不是 owner/repo）。 */
        boolean netDisk;
        /** 网盘来源解析出来的直链，安装时用。 */
        String remoteUrl = "";
        String remoteFileName = "";
        String appName;
        String localVersion = "";
        String remoteVersion = "";
        String error = "";
        boolean checking;
        boolean installed;
        Drawable icon;

        static final int KIND_UPDATE = 0;
        static final int KIND_CURRENT = 1;
        static final int KIND_NOT_INSTALLED = 2;
        static final int KIND_ERROR = 3;
        static final int KIND_WAIT = 4;
        /** 分享里有多个 APK、需要用户选一个：这不是失败，别挂红字。 */
        static final int KIND_PICK = 5;

        /** 「分享里有 3 个 APK，按确认键选一个」这种属于待选择，不是检测失败。 */
        static boolean isPickHint(String text) {
            return text != null && text.contains("个 APK") && text.contains("选");
        }

        int kind() {
            if (checking) {
                return KIND_WAIT;
            }
            if (!TextUtils.isEmpty(error)) {
                return isPickHint(error) ? KIND_PICK : KIND_ERROR;
            }
            if (!installed) {
                return KIND_NOT_INSTALLED;
            }
            if (TextUtils.isEmpty(remoteVersion)) {
                return KIND_WAIT;
            }
            VersionComparator.Result order =
                    VersionComparator.compare(localVersion, remoteVersion);
            if (order == VersionComparator.Result.REMOTE_NEWER) {
                return KIND_UPDATE;
            }
            return KIND_CURRENT;
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (appliedThemeRes != ThemeHelper.resolve(this)) {
            recreate();
            return;
        }
        // 从详情页装完回来：本机版本可能变了，只重读已装列表并重算角标，不再打网络
        if (!rows.isEmpty()) {
            refreshInstalledOnly();
        }
    }

    private void refreshInstalledOnly() {
        new Thread(() -> {
            try {
                final List<InstalledApp> loaded =
                        InstalledAppRepository.load(GithubUpdateActivity.this);
                UiUtils.runOnUi(this, ui, () -> {
                    installed.clear();
                    installed.addAll(loaded);
                    rememberNames(loaded);
                    for (Row row : rows) {
                        InstalledApp app = findInstalled(row.packageName);
                        row.installed = app != null;
                        if (app != null) {
                            row.appName = app.label;
                            row.localVersion = app.versionName == null ? "" : app.versionName;
                            row.icon = app.icon;
                        } else {
                            // 卸载后本机查不到 label：退回记住的应用名（再退回仓库名/包名），
                            // 不能继续挂着卸载前读到的 label 却不刷新状态
                            row.appName = nameFor(row.packageName, row.repo);
                            row.localVersion = "";
                            row.icon = null;
                        }
                    }
                    sortRows();
                    render();
                });
            } catch (Exception ignored) {
                // 读不到就保持原样
            }
        }, "gh-refresh").start();
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedThemeRes = ThemeHelper.apply(this);   // 必须早于 super.onCreate
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_update);
        TopBar.setup(this, TopBar.UPDATE);

        statusText = findViewById(R.id.gh_status);
        channelLine = findViewById(R.id.gh_channel_line);
        emptyText = findViewById(R.id.gh_empty);
        listView = findViewById(R.id.update_list);
        addButton = findViewById(R.id.btn_add_source);
        channelButton = findViewById(R.id.btn_channel);

        adapter = new EntryAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> openDetail(position));
        listView.setOnItemLongClickListener((parent, view, position, id) -> {
            showSourceMenu(position);
            return true;
        });

        // 摘要行本身就是刷新入口（「共 N 个来源 · M 个可升级」那行）
        android.view.View statusRow = findViewById(R.id.gh_status_row);
        if (statusRow != null) {
            statusRow.setOnClickListener(v -> {
                if (!checking) {
                    checkAll();
                }
            });
        }
        addButton.setOnClickListener(v -> showAddSourceDialog());
        channelButton.setOnClickListener(v -> GitHubChannelDialog.show(this, this::updateChannelLine));

        updateChannelLine();
        // 首帧把焦点交给版本列表，落到第一个版本上（列表为空时由 render() 在首次有数据时接）
        listView.requestFocus();
        loadInstalledThenCheck();
    }

    private void updateChannelLine() {
        if (channelLine != null) {
            channelLine.setText(GitHubChannelDialog.channelLine(this));
        }
    }

    /** 先读出已装应用（几百条要几秒），再按来源表铺行，最后自动跑一次批量检测。 */
    private void loadInstalledThenCheck() {
        final Map<String, String> sources = GitHubSourceStore.all(this);
        if (sources.isEmpty()) {
            renderEmpty();
            return;
        }
        statusText.setTextColor(UiUtils.secondaryColor(this));
        statusText.setText(R.string.gh_status_checking);
        new Thread(() -> {
            final List<InstalledApp> loaded;
            try {
                loaded = InstalledAppRepository.load(GithubUpdateActivity.this);
            } catch (Exception e) {
                UiUtils.runOnUi(this, ui, () -> statusText.setText(getString(R.string.gh_status_failed,
                        UiUtils.describe(e))));
                return;
            }
            UiUtils.runOnUi(this, ui, () -> {
                installed.clear();
                installed.addAll(loaded);
                rememberNames(loaded);
                buildRows(sources);
                checkAll();
            });
        }, "gh-installed").start();
    }

    private void buildRows(Map<String, String> sources) {
        rows.clear();
        for (Map.Entry<String, String> entry : sources.entrySet()) {
            InstalledApp app = findInstalled(entry.getKey());
            Row row = new Row();
            row.packageName = entry.getKey();
            row.repo = entry.getValue();
            row.netDisk = GitHubSourceStore.isNetDisk(row.repo);
            row.installed = app != null;
            row.appName = app != null ? app.label : nameFor(entry.getKey(), entry.getValue());
            row.localVersion = app != null && app.versionName != null ? app.versionName : "";
            row.icon = app != null ? app.icon : null;
            rows.add(row);
        }
        render();
        emptyText.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private InstalledApp findInstalled(String packageName) {
        for (InstalledApp app : installed) {
            if (packageName.equals(app.packageName)) {
                return app;
            }
        }
        return null;
    }

    /**
     * 列表标题用的显示名。已装的应用直接给 label；没装的应用查不到 label，
     * 依次退回“曾记住的名字 → 仓库名 → 包名”，这样未安装的行也能显示软件名。
     */
    private String nameFor(String packageName, String repo) {
        String remembered = PreferenceStore.getAppName(this, packageName);
        if (!TextUtils.isEmpty(remembered)) {
            return remembered;
        }
        String fromRepo = GitHubSourceStore.nameOf(repo);
        if (!TextUtils.isEmpty(fromRepo)) {
            return fromRepo;
        }
        return packageName;
    }

    /** 把这次扫到的“包名 → 应用名”存下来，供应用被卸载后继续显示软件名。 */
    private void rememberNames(List<InstalledApp> apps) {
        if (apps == null || apps.isEmpty()) {
            return;
        }
        Map<String, String> names = new java.util.HashMap<>();
        for (InstalledApp app : apps) {
            if (app != null && !TextUtils.isEmpty(app.label)) {
                names.put(app.packageName, app.label);
            }
        }
        PreferenceStore.rememberAppNames(this, names);
    }

    private void renderEmpty() {
        rows.clear();
        render();
        emptyText.setVisibility(View.VISIBLE);
        statusText.setTextColor(UiUtils.secondaryColor(this));
        // 副标题行只需一句短状态，完整解释留给中间的空提示，避免同一句话出现两遍
        statusText.setText(R.string.gh_status_no_source);
    }

    /** 批量检测：固定 4 个线程并发查，每查完一个就刷新那一行。 */
    private void checkAll() {
        if (checking || rows.isEmpty()) {
            return;
        }
        checking = true;
        statusText.setTextColor(UiUtils.secondaryColor(this));
        statusText.setText(R.string.gh_status_checking);
        for (Row row : rows) {
            row.checking = true;
            row.error = "";
        }
        render();

        if (pool != null) {
            pool.shutdownNow();
        }
        // 看门狗：线程被中断、回调丢失等异常情况下也要把 checking 放开
        ui.removeCallbacks(checkWatchdog);
        ui.postDelayed(checkWatchdog, 240_000);
        pool = Executors.newFixedThreadPool(4);
        final int total = rows.size();
        final AtomicInteger left = new AtomicInteger(total);
        final AtomicInteger done = new AtomicInteger(0);
        for (final Row row : rows) {
            pool.execute(() -> {
                String tag = null;
                String error = null;
                String link = "";
                String fileName = "";
                try {
                    if (row.netDisk) {
                        // 网盘来源：解析分享 → 直链 → Range 预读包内版本，比较方式与 GitHub 完全相同
                        NetDiskReleaseFetcher.Info info =
                                NetDiskReleaseFetcher.fetch(row.repo, row.packageName);
                        tag = info.versionName;
                        link = info.directUrl;
                        fileName = info.fileName;
                    } else {
                        GitHubClient.Release latest =
                                GitHubClient.fetchLatest(GithubUpdateActivity.this, row.repo);
                        tag = latest.version();
                    }
                } catch (Exception e) {
                    error = UiUtils.describe(e);
                }
                final String remote = tag;
                final String err = error;
                final String directUrl = link;
                final String apkName = fileName;
                UiUtils.runOnUi(this, ui, () -> {
                    try {
                        row.checking = false;
                        if (remote != null && !remote.isEmpty()) {
                            row.remoteVersion = remote;
                            row.remoteUrl = directUrl;
                            row.remoteFileName = apkName;
                            row.error = "";
                        } else {
                            row.error = err == null ? getString(R.string.gh_check_failed) : err;
                        }
                        final int finished = done.incrementAndGet();
                        if (checking) {
                            statusText.setTextColor(UiUtils.secondaryColor(this));
                            statusText.setText(getString(R.string.gh_status_progress, finished, total));
                        }
                        render();
                    } finally {
                        // 计数放在 finally：中途抛异常也要归零，否则 checking 永久卡住，
                        // 之后“刷新”再也不响应
                        if (left.decrementAndGet() == 0) {
                            finishCheck();
                        }
                    }
                });
            });
        }
    }

    private final Runnable checkWatchdog = () -> {
        if (checking) {
            for (Row row : rows) {
                row.checking = false;
            }
            finishCheck();
        }
    };

    private void finishCheck() {
        ui.removeCallbacks(checkWatchdog);
        checking = false;

        sortRows();
        render();
        int updates = 0;
        int failures = 0;
        int notInstalled = 0;
        int picks = 0;
        for (Row row : rows) {
            if (row.kind() == Row.KIND_UPDATE) {
                updates++;
            } else if (row.kind() == Row.KIND_ERROR) {
                failures++;
            } else if (row.kind() == Row.KIND_PICK) {
                picks++;
            } else if (row.kind() == Row.KIND_NOT_INSTALLED) {
                notInstalled++;
            }
        }
        // 汇总行统一灰色：状态本身已经由卡片角标表达，这里不再抢颜色
        statusText.setTextColor(UiUtils.secondaryColor(this));
        if (picks > 0) {
            statusText.setText(getString(R.string.gh_status_summary_pick, rows.size(), updates,
                    picks, failures));
        } else if (failures > 0 || updates > 0) {
            statusText.setText(getString(R.string.gh_status_summary, rows.size(), updates,
                    failures));
        } else if (notInstalled > 0) {
            statusText.setText(getString(R.string.gh_status_summary, rows.size(), 0,
                    notInstalled));
        } else {
            statusText.setText(getString(R.string.gh_status_summary_ok, rows.size()));
        }
    }

    /** 分区顺序：可升级 → 待选包 → 已最新 → 检测中 → 未安装 → 检测失败。 */
    private void sortRows() {
        Collections.sort(rows, (a, b) -> rank(a) - rank(b));
    }

    private static int rank(Row row) {
        switch (row.kind()) {
            case Row.KIND_UPDATE:
                return 0;
            case Row.KIND_PICK:
                return 1;
            case Row.KIND_CURRENT:
                return 2;
            case Row.KIND_WAIT:
                return 3;
            case Row.KIND_NOT_INSTALLED:
                return 4;
            case Row.KIND_ERROR:
                return 5;
            default:
                return 6;
        }
    }

    private Row rowAt(int position) {
        RowItem item = adapter.getItemAt(position);
        return item != null && item.tag instanceof Row ? (Row) item.tag : null;
    }

    private void openDetail(int position) {
        Row row = rowAt(position);
        if (row == null) {
            return;
        }
        if (row.netDisk) {
            // 网盘行：点一下就直接下，不再弹「下载并安装 / 查看直链 / 重新检测」菜单
            downloadDirect(row);
            return;
        }
        Intent intent = new Intent(this, GithubDetailActivity.class)
                .putExtra(GithubDetailActivity.EXTRA_PACKAGE, row.packageName)
                .putExtra(GithubDetailActivity.EXTRA_REPO, row.repo)
                .putExtra(GithubDetailActivity.EXTRA_APP_NAME, row.appName);
        startActivity(intent);
    }

    /**
     * 网盘行一键下载：没有直链就先解析（直链有时效，每次点都重新解析），拿到就开下。
     *
     * 只有在「分享里有多个 APK」这种无法自动判断的情况下才会退回选包框，
     * 其余情况一律不再插一层菜单。
     */
    private void downloadDirect(final Row row) {
        if (!TextUtils.isEmpty(downloadingRow)) {
            toast(getString(R.string.gh_netdisk_downloading, downloadingRow));
            return;
        }
        if (row.checking) {
            toast(getString(R.string.nd_resolving,
                    TextUtils.isEmpty(row.remoteFileName) ? row.appName : row.remoteFileName));
            return;
        }
        if (!TextUtils.isEmpty(row.remoteUrl)) {
            downloadAndInstall(row);
            return;
        }
        toast(getString(R.string.nd_resolving,
                TextUtils.isEmpty(row.remoteFileName) ? row.appName : row.remoteFileName));
        row.checking = true;
        render();
        new Thread(() -> {
            NetDiskReleaseFetcher.Info info = null;
            String error = null;
            try {
                info = NetDiskReleaseFetcher.fetch(row.repo, row.packageName);
            } catch (Exception e) {
                error = UiUtils.describe(e);
            }
            final NetDiskReleaseFetcher.Info got = info;
            final String err = error;
            UiUtils.runOnUi(this, ui, () -> {
                row.checking = false;
                if (isFinishing()) {
                    return;
                }
                if (got == null) {
                    row.error = err == null ? getString(R.string.gh_check_failed) : err;
                    render();
                    if (Row.isPickHint(row.error)) {
                        // 分享里多个包，没法替他决定，这时才让用户选
                        pickNetDiskFile(row);
                        return;
                    }
                    StringBuilder msg = new StringBuilder(row.error);
                    String trace = Trace.tail(9);
                    if (!trace.isEmpty()) {
                        msg.append("\n\n——取直链过程——\n").append(trace);
                    }
                    AlertDialog alert = new AlertDialog.Builder(this)
                            .setTitle(getString(R.string.nd_offer_failed_title, row.appName))
                            .setMessage(msg.toString())
                            .setPositiveButton(R.string.nd_retry, (d, w) -> downloadDirect(row))
                            .setNeutralButton(R.string.nd_open_web_verify,
                                    (d, w) -> openWebVerify(row.repo, row, row.remoteFileName))
                            .setNegativeButton(R.string.cancel, null)
                            .create();
                    RoundDialog.apply(alert);
                    alert.show();
                    return;
                }
                row.remoteUrl = got.directUrl;
                row.remoteFileName = got.fileName;
                row.remoteVersion = got.versionName;
                row.error = "";
                render();
                downloadAndInstall(row);
            });
        }, "nd-direct").start();
    }

    /** 分享里有多个 APK 时让用户指一个：选完把 |文件名 写回来源，再重检测。 */
    private void pickNetDiskFile(final Row row) {
        toast(getString(R.string.gh_netdisk_listing));
        new Thread(() -> {
            final List<NetDiskReleaseFetcher.Candidate> list;
            try {
                list = NetDiskReleaseFetcher.candidates(row.repo);
            } catch (final Exception e) {
                UiUtils.runOnUi(this, ui, () -> toast(UiUtils.describe(e)));
                return;
            }
            UiUtils.runOnUi(this, ui, () -> {
                if (isFinishing()) {
                    return;
                }
                if (list.isEmpty()) {
                    toast(getString(R.string.gh_netdisk_no_apk));
                    return;
                }
                final String[] labels = new String[list.size()];
                for (int i = 0; i < list.size(); i++) {
                    NetDiskReleaseFetcher.Candidate c = list.get(i);
                    StringBuilder sb = new StringBuilder(c.name);
                    if (!TextUtils.isEmpty(c.sizeText)) {
                        sb.append("  ·  ").append(c.sizeText);
                    }
                    if (!TextUtils.isEmpty(c.timeText)) {
                        sb.append("  ·  ").append(c.timeText);
                    }
                    labels[i] = sb.toString();
                }
                AlertDialog alert = new AlertDialog.Builder(this)
                        .setTitle(getString(R.string.gh_netdisk_pick_title, row.appName))
                        .setItems(labels, (dialog, which) -> {
                            String next = NetDiskReleaseFetcher.withFileName(row.repo, list.get(which).name);
                            try {
                                GitHubSourceStore.put(this, row.packageName, next);
                            } catch (Exception e) {
                                toast(UiUtils.describe(e));
                                return;
                            }
                            toast(getString(R.string.gh_netdisk_picked_refresh, list.get(which).name));
                            // 选完只刷新：把新文件名写回来源，重读已装应用 + 重跑批量检测，
                            // 列表上就能看到这个包的真实云端版本，要装再点那一行。
                            loadInstalledThenCheck();
                        })
                        .setNegativeButton(R.string.cancel, null)
                        .create();
                RoundDialog.apply(alert);
                alert.show();
            });
        }, "gh-netdisk-pick").start();
    }

    /**
     * 打开内置 WebView 让页面自己过蓝奏的网络验证，成功后把真实下载地址 + Cookie 带回来。
     *
     * 蓝奏的验证页要求真人点击（file/ajax.php 的 sign 只在浏览器环境里成立），
     * 纯 HTTP 怎么调都是「验证码错误 / SignError」，所以这一跳只能借 WebView。
     */
    private void openWebVerify(String source, Row row, String fileName) {
        try {
            NetDiskReleaseFetcher.Source parsed = NetDiskReleaseFetcher.parse(source);
            webRow = row;
            webFileName = TextUtils.isEmpty(fileName) ? parsed.fileName : fileName;
            Intent intent = new Intent(this, LanzouWebActivity.class);
            intent.putExtra(LanzouWebActivity.EXTRA_URL, parsed.url);
            intent.putExtra(LanzouWebActivity.EXTRA_PWD, parsed.pwd);
            intent.putExtra(LanzouWebActivity.EXTRA_TITLE, "蓝奏云 · " + row.appName);
            startActivityForResult(intent, REQ_WEB_VERIFY);
        } catch (Exception e) {
            toast(UiUtils.describe(e));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_WEB_VERIFY) {
            return;
        }
        final Row row = webRow;
        webRow = null;
        if (resultCode != RESULT_OK || data == null) {
            toast(getString(R.string.nd_web_cancelled));
            return;
        }
        String link = data.getStringExtra(LanzouWebActivity.RESULT_URL);
        if (TextUtils.isEmpty(link)) {
            toast(getString(R.string.nd_web_cancelled));
            return;
        }
        String cookie = data.getStringExtra(LanzouWebActivity.RESULT_COOKIE);
        webCookie = cookie == null ? "" : cookie;
        if (row == null) {
            return;
        }
        row.remoteUrl = link;
        if (!TextUtils.isEmpty(webFileName)) {
            row.remoteFileName = webFileName;
        }
        row.remoteVersion = "";
        row.error = "";
        render();
        toast(getString(R.string.nd_web_got_link));
        downloadAndInstall(row);
    }

    /** 用系统浏览器/网盘页打开分享链接——蓝奏要人工过验证时只能这样。 */
    private void openShareInBrowser(String source) {
        try {
            NetDiskReleaseFetcher.Source parsed = NetDiskReleaseFetcher.parse(source);
            startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(parsed.url)));
        } catch (Exception e) {
            toast(UiUtils.describe(e));
        }
    }

    /** 分步诊断：结果给一个可滚动、可长按复制的文本。 */
    private void showDiag(final String source) {
        toast(getString(R.string.nd_diag_running));
        new Thread(() -> {
            final String report = NetDiskDiag.run(source);
            UiUtils.runOnUi(this, ui, () -> {
                if (isFinishing()) {
                    return;
                }
                android.widget.TextView view = new android.widget.TextView(this);
                view.setText(report);
                view.setTextSize(13);
                view.setTextIsSelectable(true);
                int pad = Math.round(20 * getResources().getDisplayMetrics().density);
                view.setPadding(pad, pad, pad, pad);
                android.widget.ScrollView scroll = new android.widget.ScrollView(this);
                scroll.addView(view);
                new AlertDialog.Builder(this)
                        .setTitle(R.string.nd_diag_title)
                        .setView(scroll)
                        .setPositiveButton(R.string.confirm, null)
                        .create()
                        .show();
            });
        }, "nd-diag").start();
    }

    /** 蓝奏直链要分享页 Referer，否则会被防盗链挡成网页。 */
    private static String refererOf(Row row) {
        return "https://www.lanzoum.com/";
    }

    /** 下载并安装：网盘直链不走 GitHub 镜像前缀，直接原样下。 */
    private void downloadAndInstall(final Row row) {
        if (!TextUtils.isEmpty(downloadingRow)) {
            toast(getString(R.string.gh_netdisk_downloading, downloadingRow));
            return;
        }
        final File dir = downloadDir();
        if (dir == null) {
            toast(getString(R.string.storage_unavailable));
            return;
        }
        final String name = TextUtils.isEmpty(row.remoteFileName)
                ? row.packageName + ".apk" : row.remoteFileName;
        final File dest = new File(dir, name);
        downloadingRow = row.packageName;
        downloadCancel = false;   // 上一轮取消过的标记必须清掉，否则这次一点就自我取消
        final AlertDialog progress = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.gh_netdisk_downloading, name))
                .setMessage(getString(R.string.nd_download_progress, 0, "0 B", "0 B"))
                .setNegativeButton(R.string.cancel, (dialog, which) -> downloadCancel = true)
                .create();
        progress.setOnCancelListener(d -> downloadCancel = true);
        progress.show();
        RoundDialog.apply(progress);

        new Thread(() -> {
            String error = null;
            String link = row.remoteUrl;
            try {
                RemoteApk.download(link, dest, (done, total) -> {
                    final int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                    UiUtils.runOnUi(this, ui, () -> {
                        if (!isFinishing() && progress.isShowing()) {
                            progress.setMessage(getString(R.string.nd_download_progress, percent,
                                    FileUtils.humanSize(done), FileUtils.humanSize(total)));
                        }
                    });
                }, () -> downloadCancel, refererOf(row), webCookie);
            } catch (RemoteApk.CancelException e) {
                // 取消也必须把占用标记放掉，否则再点就是「正在处理，请稍候」
                UiUtils.runOnUi(this, ui, () -> {
                    progress.dismiss();
                    downloadingRow = "";
                    downloadCancel = false;
                    webCookie = "";
                    if (!isFinishing()) {
                        toast(getString(R.string.nd_download_cancelled));
                    }
                });
                return;
            } catch (Exception first) {
                // 蓝奏令牌有实效：重新解析一次再下一遍
                boolean cancelled = false;
                try {
                    NetDiskReleaseFetcher.Info info =
                            NetDiskReleaseFetcher.fetch(row.repo, row.packageName);
                    webCookie = "";
                    RemoteApk.download(info.directUrl, dest, null, () -> downloadCancel,
                            refererOf(row));
                    link = info.directUrl;
                } catch (RemoteApk.CancelException e) {
                    cancelled = true;
                } catch (Exception second) {
                    error = UiUtils.describe(first);
                }
                if (cancelled) {
                    UiUtils.runOnUi(this, ui, () -> {
                        progress.dismiss();
                        downloadingRow = "";
                        downloadCancel = false;
                        webCookie = "";
                        if (!isFinishing()) {
                            toast(getString(R.string.nd_download_cancelled));
                        }
                    });
                    return;
                }
            }
            final String failed = error;
            final String usedLink = link;
            UiUtils.runOnUi(this, ui, () -> {
                progress.dismiss();
                downloadingRow = "";
                downloadCancel = false;
                webCookie = "";
                if (isFinishing()) {
                    return;
                }
                if (failed != null) {
                    toast(getString(R.string.gh_download_failed, failed));
                    return;
                }
                String inside = "";
                try {
                    ApkVersionProbe.Info info = RemoteApk.probeFile(dest);
                    inside = "v" + info.versionName + " (" + info.versionCode + ")";
                } catch (Exception ignored) {
                    inside = "包内版本未知";
                }
                AlertDialog confirm = new AlertDialog.Builder(this)
                        .setTitle(getString(R.string.gh_netdisk_install_title))
                        .setMessage(getString(R.string.gh_netdisk_install_confirm, dest.getName(),
                                inside, "v" + (TextUtils.isEmpty(row.localVersion) ? "?" : row.localVersion)))
                        .setPositiveButton(R.string.nd_install, (d, w) -> {
                            if (!ApkInstaller.install(this, dest)) {
                                toast(getString(R.string.install_no_handler, dest.getAbsolutePath()));
                            }
                        })
                        .setNegativeButton(R.string.cancel, null)
                        .create();
                RoundDialog.apply(confirm);
                confirm.show();
                if (TextUtils.isEmpty(usedLink)) {
                    return;
                }
            });
        }, "gh-netdisk-download").start();
    }

    private File downloadDir() {
        File dir = getExternalFilesDir("downloads");
        if (dir == null) {
            dir = new File(getFilesDir(), "downloads");
        }
        return dir.exists() || dir.mkdirs() ? dir : null;
    }

    private void showSourceMenu(int position) {
        final Row row = rowAt(position);
        if (row == null) {
            return;
        }
        String[] items = {
                getString(R.string.gh_src_menu_detail),
                getString(R.string.gh_src_menu_change),
                getString(R.string.gh_src_menu_remove)
        };
        AlertDialog alert = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.gh_src_menu_title, row.appName))
                .setItems(items, (dialog, which) -> {
                    if (which == 0) {
                        openDetail(position);
                    } else if (which == 1) {
                        showRepoInputDialog(row.appName, row.repo, repo -> {
                            try {
                                GitHubSourceStore.put(this, row.packageName, repo);
                            } catch (Exception e) {
                                toast(getString(R.string.gh_download_failed, UiUtils.describe(e)));
                                return;
                            }
                            loadInstalledThenCheck();
                        });
                    } else {
                        try {
                            GitHubSourceStore.remove(this, row.packageName);
                            toast(getString(R.string.gh_src_removed, row.appName));
                        } catch (Exception e) {
                            toast(getString(R.string.gh_download_failed, UiUtils.describe(e)));
                        }
                        loadInstalledThenCheck();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        RoundDialog.apply(alert);
        alert.show();
    }

    /** 添加来源第一步：从已安装的用户应用里挑一个。 */
    private void showAddSourceDialog() {
        if (installed.isEmpty()) {
            toast(getString(R.string.gh_status_checking));
            new Thread(() -> {
                try {
                    final List<InstalledApp> loaded =
                            InstalledAppRepository.load(GithubUpdateActivity.this);
                    UiUtils.runOnUi(this, ui, () -> {
                        installed.clear();
                        installed.addAll(loaded);
                        showAddSourceDialog();
                    });
                } catch (Exception e) {
                    UiUtils.runOnUi(this, ui, () -> toast(getString(R.string.gh_download_failed, UiUtils.describe(e))));
                }
            }, "gh-installed-again").start();
            return;
        }
        List<InstalledApp> candidates = new ArrayList<>();
        for (InstalledApp app : installed) {
            if (!app.systemApp) {
                candidates.add(app);
            }
        }
        if (candidates.isEmpty()) {
            candidates.addAll(installed);
        }
        final String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            InstalledApp app = candidates.get(i);
            labels[i] = app.label + "  ·  v" + (TextUtils.isEmpty(app.versionName)
                    ? "?" : app.versionName);
        }
        AlertDialog alert = new AlertDialog.Builder(this)
                .setTitle(R.string.gh_src_dialog_title)
                .setItems(labels, (dialog, which) -> {
                    InstalledApp app = candidates.get(which);
                    String existing = GitHubSourceStore.repoOf(this, app.packageName);
                    showRepoInputDialog(app.label, existing, repo -> {
                        try {
                            GitHubSourceStore.put(this, app.packageName, repo);
                            toast(getString(R.string.gh_src_saved, app.label));
                        } catch (Exception e) {
                            toast(getString(R.string.gh_download_failed, UiUtils.describe(e)));
                            return;
                        }
                        loadInstalledThenCheck();
                    });
                })
                .setNegativeButton(R.string.cancel, null)
                .create();
        RoundDialog.apply(alert);
        alert.show();
    }

    private interface RepoCallback {
        void onRepo(String repo);
    }

    /** 添加来源第二步：输入 GitHub 仓库地址（支持整条 releases 链接）。 */
    private void showRepoInputDialog(String appName, String preset, RepoCallback callback) {
        final EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setHint(R.string.gh_src_input_hint);
        if (!TextUtils.isEmpty(preset)) {
            input.setText(preset);
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = UiUtils.dp(this, 24);
        box.setPadding(pad, 0, pad, 0);
        TextView desc = new TextView(this);
        desc.setText(R.string.gh_src_input_desc);
        desc.setTextSize(13);
        desc.setTextColor(UiUtils.secondaryColor(this));
        desc.setPadding(0, 0, 0, UiUtils.dp(this, 8));
        box.addView(desc);
        box.addView(input);

        RoundDialog.formDialog(this, R.string.gh_src_input_title, appName, box,
                R.string.confirm, () -> {
                    String source = GitHubSourceStore.normalizeSource(input.getText().toString());
                    if (source == null) {
                        toast(getString(R.string.gh_src_input_invalid));
                        return false;
                    }
                    callback.onRepo(source);
                    return true;
                });
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        // 撤掉看门狗：页面已经销毁，它再触发 finishCheck() 会去碰已消失的 View
        ui.removeCallbacks(checkWatchdog);
        if (pool != null) {
            pool.shutdownNow();
        }
    }

    /** 把 rows 铺成两栏卡片，样式与云端页面一致（同一套 EntryAdapter / row_entry）。 */
    private void render() {
        List<RowItem> items = new ArrayList<>();
        for (Row row : rows) {
            RowItem item = new RowItem(row.appName, metaText(row), false, row,
                    badgeText(row), ThemeHelper.tone(this, badgeTone(row)));
            item.badgeLarge = row.kind() == Row.KIND_UPDATE;
            item.icon = row.icon;
            items.add(item);
        }
        adapter.submit(items);
        // 列表第一次有内容时把焦点交还列表；之后刷新不再抢焦点，免得打断正在导航的用户
        if (!initialFocusDone && !items.isEmpty()) {
            initialFocusDone = true;
            listView.requestFocus();
            if (listView.getSelectedItemPosition() < 0) {
                listView.setSelection(0);
            }
        }
    }

    private static int badgeTone(Row row) {
        switch (row.kind()) {
            case Row.KIND_UPDATE:
            case Row.KIND_ERROR:
                return ThemeHelper.TONE_UPGRADE;
            case Row.KIND_PICK:
                return ThemeHelper.TONE_INFO;
            case Row.KIND_NOT_INSTALLED:
                return ThemeHelper.TONE_INFO;
            case Row.KIND_WAIT:
                return ThemeHelper.TONE_MUTED;
            default:
                return ThemeHelper.TONE_OK;
        }
    }

    private String badgeText(Row row) {
        switch (row.kind()) {
            case Row.KIND_UPDATE:
                return getString(R.string.gh_badge_update);
            case Row.KIND_ERROR:
                return getString(R.string.gh_badge_error);
            case Row.KIND_PICK:
                return getString(R.string.gh_badge_pick);
            case Row.KIND_NOT_INSTALLED:
                return getString(R.string.badge_not_installed);
            case Row.KIND_WAIT:
                return row.checking ? getString(R.string.gh_badge_checking)
                        : getString(R.string.gh_badge_old);
            default:
                return getString(R.string.gh_badge_same);
        }
    }

    private String metaText(Row row) {
        String remoteText = TextUtils.isEmpty(row.remoteVersion) ? "—" : "v" + row.remoteVersion;
        if (!TextUtils.isEmpty(row.error)) {
            return getString(R.string.gh_row_meta_error,
                    TextUtils.isEmpty(row.localVersion) ? "?" : row.localVersion, row.error);
        }
        String label = GitHubSourceStore.labelOf(row.repo);
        if (row.installed) {
            return getString(R.string.gh_row_meta_source, row.localVersion, remoteText, label);
        }
        return getString(R.string.gh_row_meta_not_installed, remoteText, label);
    }
}
