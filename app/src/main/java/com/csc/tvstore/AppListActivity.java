package com.csc.tvstore;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 已安装应用多选页：勾选若干应用后批量备份（上传）到当前 WebDAV 目录。
 * 文件名沿用 PushTV 规则 `<应用名>_v<版本号>.apk`。
 */
public class AppListActivity extends Activity {

    /** onCreate 时实际应用的主题资源，onResume 与当前偏好比对，变了就重建。 */
    private int appliedThemeRes;

    public static final String EXTRA_REMOTE_DIR = "remote_dir";
    public static final String EXTRA_PATHS = "apk_paths";
    public static final String EXTRA_NAMES = "apk_names";

    private GridView listView;
    private TextView title;
    private TextView subtitle;
    private TextView emptyText;
    private TextView selectionText;
    private Button selectAllButton;
    private Button uploadButton;
    private android.view.View pathRow;
    /** 手动刷新时，重新扫描完把焦点还给副标题行而不是列表 */
    private boolean keepFocusOnRefresh;
    /** 首次铺满列表后把焦点交给「上传」，之后刷新不再抢 */
    private boolean initialFocusDone;
    /** 上传完成重扫后，焦点仍留在「上传」上 */
    private boolean focusUploadAfterReload;
    private CheckBox showSystemBox;
    private LinearLayout uploadPanel;
    private ProgressBar uploadBar;
    private TextView uploadText;
    private volatile boolean uploading;

    private AppAdapter adapter;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private List<InstalledApp> allApps = new ArrayList<>();
    private final Map<String, String> cloudTexts = new HashMap<>();
    private final Map<String, Integer> cloudColors = new HashMap<>();
    private static final int CLOUD_OK = 0xFF7BD88F;
    private static final int CLOUD_PENDING = 0xFFFF4D4F;
    private static final int CLOUD_NEWER = 0xFF4FC3F7;   // 需更新：青色，与"未安装/提示类"同一色系
    private static final int CLOUD_MUTED = 0xFF9AA5B1;
    /** 默认只显示用户应用，系统应用需要手动勾选后才显示（避免一次列出几十项预装应用）。 */
    private boolean showSystemApps = false;
    private String remoteDir;

    @Override
    protected void onResume() {
        super.onResume();
        // 在设置页切换深浅主题后，本页还持有旧主题；重建一次让配色跟着变
        if (appliedThemeRes != ThemeHelper.resolve(this)) {
            recreate();
            return;
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedThemeRes = ThemeHelper.apply(this);   // 必须早于 super.onCreate
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_app_list);
        TopBar.setup(this, TopBar.APPS);

        remoteDir = getIntent().getStringExtra(EXTRA_REMOTE_DIR);
        // 从其它页面经工具条进入时可能不带目录参数，回退到配置的远端根目录完整 URL，避免协议缺失报错
        if (remoteDir == null || remoteDir.isEmpty()) {
            WebDavConfig cfg = PreferenceStore.loadConfig(this);
            remoteDir = new WebDavClient(cfg).rootUrl();
        }

        listView = findViewById(R.id.app_list);
        title = findViewById(R.id.app_title);
        subtitle = findViewById(R.id.app_subtitle);
        emptyText = findViewById(R.id.app_empty);
        selectionText = findViewById(R.id.app_selection);
        selectAllButton = findViewById(R.id.btn_select_all);
        uploadButton = findViewById(R.id.btn_upload_selected);
        showSystemBox = findViewById(R.id.app_show_system);
        showSystemBox.setChecked(showSystemApps);
        showSystemBox.setOnCheckedChangeListener((buttonView, isChecked) -> {
            showSystemApps = isChecked;
            applyFilter();
        });
        // 文字与勾选框是分开的两个控件（为了分别对齐列表里的勾选框与图标），点文字也能切换
        TextView showSystemLabel = findViewById(R.id.app_show_system_label);
        if (showSystemLabel != null) {
            showSystemLabel.setOnClickListener(v ->
                    showSystemBox.setChecked(!showSystemBox.isChecked()));
        }

        title.setText(R.string.app_list_title);
        subtitle.setText(remoteDir == null ? "" : remoteDir);

        adapter = new AppAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> {
            adapter.toggle(position);
            updateSelection();
        });

        selectAllButton.setOnClickListener(v -> {
            if (adapter.selectedCount() == adapter.getCount() && adapter.getCount() > 0) {
                adapter.clearSelection();
            } else {
                adapter.selectAll();
            }
            updateSelection();
        });

        uploadButton.setOnClickListener(v -> startUpload());

        uploadPanel = findViewById(R.id.upload_panel);
        uploadBar = findViewById(R.id.upload_bar);
        uploadText = findViewById(R.id.upload_text);

        pathRow = findViewById(R.id.app_path_row);
        pathRow.setOnClickListener(v -> refreshList());

        emptyText.setText(R.string.app_list_loading);
        emptyText.setVisibility(View.VISIBLE);
        loadApps();
    }

    /** 重新扫描本机应用并重拉云端目录，勾选状态保留 */
    private void refreshList() {
        keepFocusOnRefresh = true;
        loadApps();
    }

    private void loadApps() {
        emptyText.setText(R.string.app_list_loading);
        emptyText.setVisibility(View.VISIBLE);
        new Thread(() -> {
            List<InstalledApp> apps;
            try {
                InstalledAppRepository.invalidate();
                apps = InstalledAppRepository.load(this);
            } catch (Throwable t) {
                apps = new ArrayList<>();
            }

            // 同时拉取云端目录，做「本机 vs 云端」版本对比
            final Map<String, String> texts = new HashMap<>();
            final Map<String, Integer> colors = new HashMap<>();
            final Map<String, String> versions = new HashMap<>();
            // 只有「待上传」（本机版本较新）进页面默认勾上；
            // 「未备份」的条目只做状态提示，默认不勾，避免一进页面就把几百个应用全选上
            final List<InstalledApp> pending = new ArrayList<>();
            Map<String, String> cloudVersions = new HashMap<>();
            String cloudError = null;
            try {
                WebDavConfig config = PreferenceStore.loadConfig(this);
                if (!config.isConfigured()) {
                    throw new IOException("未配置服务器");
                }
                if (remoteDir == null || remoteDir.isEmpty()) {
                    throw new IOException("没有远端目录");
                }
                List<RemoteEntry> entries = new WebDavClient(config).list(remoteDir);
                for (RemoteEntry entry : entries) {
                    if (entry == null || entry.directory) {
                        continue;
                    }
                    String[] parsed = ApkFileNames.parse(entry.name);
                    if (parsed == null) {
                        continue;
                    }
                    String key = ApkFileNames.normalize(parsed[0]);
                    String existing = cloudVersions.get(key);
                    // 同一应用有多个备份版本时保留最高的那个
                    if (existing == null || VersionComparator.compare(existing, parsed[1])
                            == VersionComparator.Result.LOCAL_NEWER) {
                        cloudVersions.put(key, parsed[1]);
                    }
                }
            } catch (Throwable t) {
                cloudError = t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
            }

            for (InstalledApp app : apps) {
                String cloudVersion = cloudVersions.get(ApkFileNames.normalize(app.label));
                if (cloudError != null) {
                    texts.put(app.packageName, getString(R.string.cloud_error));
                    colors.put(app.packageName, CLOUD_MUTED);
                    continue;
                }
                if (cloudVersion == null) {
                    app.cloudRank = 2;
                    texts.put(app.packageName, getString(R.string.cloud_missing));
                    colors.put(app.packageName, CLOUD_MUTED);
                    // 未备份默认不勾选
                    continue;
                }
                versions.put(app.packageName, "v" + cloudVersion);
                VersionComparator.Result result = VersionComparator.compare(app.versionName, cloudVersion);
                switch (result) {
                    case LOCAL_NEWER:
                        app.cloudRank = 0;
                        texts.put(app.packageName, getString(R.string.cloud_outdated));
                        colors.put(app.packageName, CLOUD_PENDING);
                        pending.add(app);
                        break;
                    case REMOTE_NEWER:
                        app.cloudRank = 1;
                        texts.put(app.packageName, getString(R.string.cloud_newer));
                        colors.put(app.packageName, CLOUD_NEWER);
                        break;
                    case EQUAL:
                        app.cloudRank = 3;
                        texts.put(app.packageName, getString(R.string.cloud_synced));
                        colors.put(app.packageName, CLOUD_OK);
                        break;
                    default:
                        app.cloudRank = 4;
                        texts.put(app.packageName, getString(R.string.cloud_incomparable));
                        colors.put(app.packageName, CLOUD_MUTED);
                        break;
                }
            }

            final List<InstalledApp> loaded = apps;
            final String finalError = cloudError;
            // 只勾选当前筛选条件下真正可见的行，避免"已选 N"里混进被隐藏的系统应用
            final List<InstalledApp> pendingVisible = new ArrayList<>();
            for (InstalledApp app : pending) {
                if (!app.systemApp || showSystemApps) {
                    pendingVisible.add(app);
                }
            }
            final int autoCount = pendingVisible.size();
            UiUtils.runOnUi(this, ui, () -> {
                allApps = loaded;
                cloudTexts.clear();
                cloudTexts.putAll(texts);
                cloudColors.clear();
                cloudColors.putAll(colors);
                adapter.setCloudInfo(cloudTexts, cloudColors, versions);
                adapter.clearSelection();
                applyFilter();
                if (autoCount > 0) {
                    adapter.selectPackages(pendingVisible);
                    updateSelection();
                    toast(getString(R.string.cloud_auto_selected, autoCount));
                }
                if (finalError != null) {
                    toast(getString(R.string.cloud_read_failed, finalError));
                }
            });
        }, "app-list").start();
    }

    private void applyFilter() {
        List<InstalledApp> visible = new ArrayList<>();
        int systemCount = 0;
        for (InstalledApp app : allApps) {
            if (app.systemApp) {
                systemCount++;
            }
            if (app.systemApp && !showSystemApps) {
                continue;
            }
            visible.add(app);
        }
        subtitle.setText(getString(R.string.app_list_subtitle_fmt,
                allApps.size(), allApps.size() - systemCount, systemCount));
        // 切换“只看用户应用”时保留已勾选项，避免选完又被清空
        adapter.submit(visible, true);

        if (visible.isEmpty()) {
            if (allApps.isEmpty()) {
                String error = InstalledAppRepository.getLastError();
                emptyText.setText(getString(R.string.app_list_empty_diag,
                        InstalledAppRepository.getLastRawCount(),
                        error == null || error.isEmpty() ? "" : "（" + error + "）"));
            } else {
                emptyText.setText(R.string.app_list_empty);
            }
            emptyText.setVisibility(View.VISIBLE);
        } else {
            emptyText.setVisibility(View.GONE);
            if (keepFocusOnRefresh) {
                keepFocusOnRefresh = false;
                if (pathRow != null) {
                    pathRow.requestFocus();
                }
            } else if (focusUploadAfterReload) {
                focusUploadAfterReload = false;
                listView.setSelection(0);
                uploadButton.requestFocus();
            } else if (!initialFocusDone) {
                initialFocusDone = true;
                listView.setSelection(0);
                uploadButton.requestFocus();
            } else {
                listView.requestFocus();
                if (listView.getSelectedItemPosition() < 0) {
                    listView.setSelection(0);
                }
            }
        }
        updateSelection();
    }

    private void updateSelection() {
        int count = adapter.selectedCount();
        selectionText.setText(getString(R.string.app_selection,
                getString(R.string.app_list_hint), count, adapter.getCount()));
        uploadButton.setText(R.string.app_upload_action);
        // 保持可用：焦点要能落在「上传」上，未选时点了给提示
        selectAllButton.setText(count > 0 && count == adapter.getCount()
                ? R.string.app_select_none : R.string.app_select_all);
    }

    /** 在应用页直接上传，传完留在本页，不再跳回云端页。 */
    private void startUpload() {
        final List<InstalledApp> selected = adapter.selectedItems();
        if (selected.isEmpty()) {
            toast(getString(R.string.app_none_selected));
            return;
        }
        if (uploading) {
            return;
        }
        WebDavConfig config = PreferenceStore.loadConfig(this);
        if (!config.isConfigured()) {
            toast(getString(R.string.status_unconfigured));
            return;
        }
        final WebDavClient client = new WebDavClient(config);
        String dir = remoteDir;
        if (dir == null || dir.isEmpty()) {
            dir = client.rootUrl();
        }
        final String dirUrl = dir;
        final int total = selected.size();
        uploading = true;
        uploadButton.setEnabled(false);
        uploadPanel.setVisibility(View.VISIBLE);
        uploadBar.setIndeterminate(true);
        uploadText.setText(getString(R.string.upload_batch_start, total));

        new Thread(() -> {
            int success = 0;
            final List<String> failures = new ArrayList<>();
            final List<String> uploadedNames = new ArrayList<>();
            for (int i = 0; i < total; i++) {
                InstalledApp app = selected.get(i);
                final int index = i;
                final String name = app.remoteFileName();
                try {
                    File source = new File(app.sourceDir);
                    if (!source.isFile()) {
                        throw new IOException(getString(R.string.file_missing));
                    }
                    client.upload(source, dirUrl, name, (done, size) -> {
                        double fraction = size > 0 ? (double) done / size : 0;
                        int percent = (int) Math.min(100, (index + fraction) * 100 / total);
                        UiUtils.runOnUi(this, ui, () -> updateUploadProgress(index + 1, total, percent, name));
                    });
                    success++;
                    uploadedNames.add(name);
                } catch (Exception e) {
                    String m = e.getMessage();
                    failures.add(name + "：" + (m == null || m.isEmpty()
                            ? e.getClass().getSimpleName() : m));
                }
            }
            final int uploaded = success;
            final int cleaned = removeOlderBackups(client, dirUrl, uploadedNames);
            UiUtils.runOnUi(this, ui, () -> {
                uploading = false;
                uploadButton.setEnabled(true);
                uploadPanel.setVisibility(View.GONE);
                if (failures.isEmpty()) {
                    focusUploadAfterReload = true;
                    toast(cleaned > 0
                            ? getString(R.string.upload_batch_done_cleaned, uploaded, cleaned)
                            : getString(R.string.upload_batch_done, uploaded));
                    adapter.clearSelection();
                    loadApps();
                } else {
                    StringBuilder sb = new StringBuilder(
                            getString(R.string.upload_batch_failed, failures.size()));
                    for (int i = 0; i < Math.min(5, failures.size()); i++) {
                        sb.append('\n').append(failures.get(i));
                    }
                    if (failures.size() > 5) {
                        sb.append("\n…");
                    }
                    AlertDialog alert = new AlertDialog.Builder(this)
                            .setTitle(R.string.app_upload_action)
                            .setMessage(sb.toString())
                            .setPositiveButton(R.string.confirm, null)
                            .create();
                    RoundDialog.apply(alert);
                    alert.show();
                }
            });
        }, "app-upload").start();
    }

    private void updateUploadProgress(int index, int total, int percent, String fileName) {
        uploadPanel.setVisibility(View.VISIBLE);
        uploadBar.setIndeterminate(false);
        uploadBar.setMax(100);
        uploadBar.setProgress(percent);
        uploadText.setText(getString(R.string.upload_batch_progress, index, total, percent));
    }

    /** 上传新版本后清掉同目录里同名应用的旧备份（逻辑与云端页一致）。 */
    private int removeOlderBackups(WebDavClient client, String dirUrl, List<String> uploadedNames) {
        if (dirUrl == null || uploadedNames == null || uploadedNames.isEmpty()) {
            return 0;
        }
        Map<String, String> newVersions = new HashMap<>();
        for (String name : uploadedNames) {
            String[] parsed = ApkFileNames.parse(name);
            if (parsed != null) {
                newVersions.put(ApkFileNames.normalize(parsed[0]), parsed[1]);
            }
        }
        if (newVersions.isEmpty()) {
            return 0;
        }
        int deleted = 0;
        try {
            List<RemoteEntry> entries = client.list(dirUrl);
            for (RemoteEntry entry : entries) {
                if (entry == null || entry.directory) {
                    continue;
                }
                String[] parsed = ApkFileNames.parse(entry.name);
                if (parsed == null) {
                    continue;
                }
                String newVersion = newVersions.get(ApkFileNames.normalize(parsed[0]));
                if (newVersion == null) {
                    continue;
                }
                if (VersionComparator.compare(parsed[1], newVersion)
                        != VersionComparator.Result.REMOTE_NEWER) {
                    continue;
                }
                try {
                    client.delete(entry.url);
                    deleted++;
                } catch (Exception ignored) {
                    // 单个旧文件删不掉不影响整体
                }
            }
        } catch (Exception ignored) {
            // 列目录失败就跳过清理
        }
        return deleted;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (keyCode == KeyEvent.KEYCODE_MENU || keyCode == KeyEvent.KEYCODE_SETTINGS) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                showOptions();
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private void showOptions() {
        String systemLabel = showSystemApps
                ? getString(R.string.app_hide_system) : getString(R.string.app_show_system);
        String[] actions = {
                getString(R.string.app_select_all),
                getString(R.string.app_select_none),
                systemLabel,
                getString(R.string.app_reload)
        };
        new AlertDialog.Builder(this)
                .setTitle(R.string.app_list_title)
                .setItems(actions, (dialog, which) -> {
                    if (which == 0) {
                        adapter.selectAll();
                        updateSelection();
                    } else if (which == 1) {
                        adapter.clearSelection();
                        updateSelection();
                    } else if (which == 2) {
                        showSystemApps = !showSystemApps;
                        showSystemBox.setChecked(showSystemApps);
                        applyFilter();
                    } else {
                        loadApps();
                    }
                })
                .show();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
