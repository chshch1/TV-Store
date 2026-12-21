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

    /** 一行 = 一个来源（包名 + 仓库）。 */
    private static final class Row {
        String packageName;
        String repo;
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

        int kind() {
            if (checking) {
                return KIND_WAIT;
            }
            if (!TextUtils.isEmpty(error)) {
                return KIND_ERROR;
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
        ui.postDelayed(checkWatchdog, 90_000);
        pool = Executors.newFixedThreadPool(4);
        final AtomicInteger left = new AtomicInteger(rows.size());
        for (final Row row : rows) {
            pool.execute(() -> {
                String tag = null;
                String error = null;
                try {
                    GitHubClient.Release latest =
                            GitHubClient.fetchLatest(GithubUpdateActivity.this, row.repo);
                    tag = latest.version();
                } catch (Exception e) {
                    error = UiUtils.describe(e);
                }
                final String remote = tag;
                final String err = error;
                UiUtils.runOnUi(this, ui, () -> {
                    try {
                        row.checking = false;
                        if (remote != null) {
                            row.remoteVersion = remote;
                            row.error = "";
                        } else {
                            row.error = err == null ? getString(R.string.gh_check_failed) : err;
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
        for (Row row : rows) {
            if (row.kind() == Row.KIND_UPDATE) {
                updates++;
            } else if (row.kind() == Row.KIND_ERROR) {
                failures++;
            } else if (row.kind() == Row.KIND_NOT_INSTALLED) {
                notInstalled++;
            }
        }
        // 汇总行统一灰色：状态本身已经由卡片角标表达，这里不再抢颜色
        statusText.setTextColor(UiUtils.secondaryColor(this));
        if (failures > 0 || updates > 0) {
            statusText.setText(getString(R.string.gh_status_summary, rows.size(), updates,
                    failures));
        } else if (notInstalled > 0) {
            statusText.setText(getString(R.string.gh_status_summary, rows.size(), 0,
                    notInstalled));
        } else {
            statusText.setText(getString(R.string.gh_status_summary_ok, rows.size()));
        }
    }

    /** 可更新排最前，其次已最新、检测中、未安装，最后检测失败。 */
    private void sortRows() {
        Collections.sort(rows, (a, b) -> rank(a) - rank(b));
    }

    private static int rank(Row row) {
        switch (row.kind()) {
            case Row.KIND_UPDATE:
                return 0;
            case Row.KIND_CURRENT:
                return 1;
            case Row.KIND_WAIT:
                return 2;
            case Row.KIND_NOT_INSTALLED:
                return 3;
            case Row.KIND_ERROR:
                return 4;
            default:
                return 5;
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
        Intent intent = new Intent(this, GithubDetailActivity.class)
                .putExtra(GithubDetailActivity.EXTRA_PACKAGE, row.packageName)
                .putExtra(GithubDetailActivity.EXTRA_REPO, row.repo)
                .putExtra(GithubDetailActivity.EXTRA_APP_NAME, row.appName);
        startActivity(intent);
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
        box.addView(input);

        RoundDialog.formDialog(this, R.string.gh_src_input_title, appName, box,
                R.string.confirm, () -> {
                    String repo = GitHubSourceStore.normalizeRepo(input.getText().toString());
                    if (repo == null) {
                        toast(getString(R.string.gh_src_input_invalid));
                        return false;
                    }
                    callback.onRepo(repo);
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
            return getString(R.string.gh_row_meta_waiting, row.localVersion, row.error);
        }
        if (row.installed) {
            return getString(R.string.gh_row_meta_source, row.localVersion, remoteText, row.repo);
        }
        return getString(R.string.gh_row_meta_not_installed, remoteText, row.repo);
    }
}
