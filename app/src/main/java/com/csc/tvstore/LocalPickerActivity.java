package com.csc.tvstore;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.view.KeyEvent;
import android.view.View;
import android.widget.GridView;
import android.widget.TextView;
import android.text.TextUtils;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 本地文件选择器：用于把电视本机的文件上传到 WebDAV。
 * 不依赖系统文件选择器，全部由方向键操作，兼容老电视盒子。
 */
public class LocalPickerActivity extends Activity {

    /** onCreate 时实际应用的主题资源，onResume 与当前偏好比对，变了就重建。 */
    private int appliedThemeRes;

    public static final String EXTRA_PICKED_PATH = "picked_path";
    /** 只显示该后缀的文件（如 ".json"）；为空则显示全部。 */
    public static final String EXTRA_SUFFIX = "suffix";
    /** 直接从应用私有目录开始浏览，不用从 /sdcard 一级级点进去。 */
    public static final String EXTRA_START_IN_APP_DIR = "start_in_app_dir";
    /** 直接从公共下载目录（/sdcard/Download）开始浏览。 */
    public static final String EXTRA_START_IN_DOWNLOADS = "start_in_downloads";

    private String suffixFilter;
    /** 当前是否处于"文件过滤"浏览（只列符合后缀的文件）。 */
    private boolean filtered;
    /** 只在应用私有目录里浏览：无需存储权限，也不用从 /sdcard 一层层点。 */
    private boolean appDirOnly;

    private static final int REQUEST_STORAGE = 3001;

    private GridView listView;
    private TextView pathText;
    private TextView titleText;
    private EntryAdapter adapter;

    private File currentDir;
    private File homeDir;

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
        setContentView(R.layout.activity_picker);
        TopBar.setup(this, TopBar.UPLOAD);

        listView = findViewById(R.id.picker_list);
        pathText = findViewById(R.id.picker_path);
        titleText = findViewById(R.id.picker_title);

        titleText.setText(R.string.pick_local_file);
        adapter = new EntryAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> onEntryClicked(position));

        // 副标题行即刷新入口：重新读当前目录
        View pathRow = findViewById(R.id.picker_path_row);
        if (pathRow != null) {
            pathRow.setOnClickListener(v -> {
                if (currentDir != null) {
                    load(currentDir);
                }
            });
        }

        Intent intent = getIntent();
        suffixFilter = intent == null ? null : intent.getStringExtra(EXTRA_SUFFIX);
        filtered = !TextUtils.isEmpty(suffixFilter);
        appDirOnly = intent != null && intent.getBooleanExtra(EXTRA_START_IN_APP_DIR, false);
        boolean startInDownloads = intent != null
                && intent.getBooleanExtra(EXTRA_START_IN_DOWNLOADS, false);
        if (startInDownloads) {
            homeDir = resolveDownloadsDir();
        } else {
            homeDir = appDirOnly ? resolveAppDir() : resolveHomeDir();
        }
        currentDir = homeDir;
        ensurePermissionThenLoad();
    }

    private File resolveDownloadsDir() {
        File downloads = Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_DOWNLOADS);
        if (downloads != null) {
            if (!downloads.exists() && !downloads.mkdirs()) {
                // 建不出来就退回应用目录，至少还能选文件
                return resolveAppDir();
            }
            return downloads;
        }
        return resolveAppDir();
    }

    private File resolveAppDir() {
        File external = getExternalFilesDir(null);
        if (external != null) {
            return external;
        }
        return getFilesDir();
    }

    private File resolveHomeDir() {
        File external = Environment.getExternalStorageDirectory();
        if (external != null && external.exists()) {
            return external;
        }
        File fallback = getExternalFilesDir(null);
        return fallback != null ? fallback : getFilesDir();
    }

    private void ensurePermissionThenLoad() {
        if (appDirOnly) {
            // 应用自己的外部目录不受 READ_EXTERNAL_STORAGE 约束
            load(currentDir);
            return;
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                && checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.READ_EXTERNAL_STORAGE},
                    REQUEST_STORAGE);
            return;
        }
        load(currentDir);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == REQUEST_STORAGE) {
            boolean granted = results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED;
            if (!granted) {
                toast(getString(R.string.storage_permission_denied));
                // 退回应用私有目录，仍可选择其中的文件
                currentDir = getExternalFilesDir(null);
                if (currentDir == null) {
                    currentDir = getFilesDir();
                }
            }
            load(currentDir);
        }
    }

    private void load(File dir) {
        if (dir == null || !dir.exists() || !dir.isDirectory()) {
            toast(getString(R.string.cannot_access_directory));
            return;
        }
        currentDir = dir;
        File[] files = dir.listFiles();
        List<RowItem> rows = new ArrayList<>();
        if (files != null) {
            List<File> fileList = new ArrayList<>();
            Collections.addAll(fileList, files);
            Collections.sort(fileList, (a, b) -> {
                if (a.isDirectory() != b.isDirectory()) {
                    return a.isDirectory() ? -1 : 1;
                }
                return a.getName().toLowerCase(Locale.US).compareTo(b.getName().toLowerCase(Locale.US));
            });
            for (File file : fileList) {
                if (file.isDirectory()) {
                    rows.add(new RowItem(file.getName(), getString(R.string.type_folder), true, file));
                    continue;
                }
                String meta = FileUtils.humanSize(file.length());
                if (ApkFileNames.isApk(file.getName())) {
                    // 与首页一致：只显示应用名，版本放到副标题
                    String display = displayNameOf(file.getName());
                    String version = versionOf(file.getName());
                    if (!version.isEmpty()) {
                        meta = getString(R.string.row_version_size, version, meta);
                    }
                    RowItem row = new RowItem(display, meta, false, file);
                    row.icon = getDrawable(R.drawable.ic_apk);
                    rows.add(row);
                } else if (filtered && !file.getName().toLowerCase(Locale.US)
                        .endsWith(suffixFilter.toLowerCase(Locale.US))) {
                    // 过滤模式（如导入设置）只列匹配的文件，避免满屏 APK 干扰
                    continue;
                } else {
                    rows.add(new RowItem(file.getName(), meta, false, file));
                }
            }
        }
        adapter.submit(rows);
        pathText.setText(currentDir.getAbsolutePath());
        if (adapter.getCount() > 0) {
            listView.requestFocus();
            listView.setSelection(0);
        }
    }

    private static String displayNameOf(String fileName) {
        if (fileName == null) {
            return "";
        }
        String stem = ApkFileNames.isApk(fileName)
                ? fileName.substring(0, fileName.length() - 4) : fileName;
        int index = stem.toLowerCase(Locale.US).lastIndexOf("_v");
        if (index > 0) {
            String tail = stem.substring(index + 2);
            if (!tail.isEmpty() && Character.isDigit(tail.charAt(0))) {
                stem = stem.substring(0, index);
            }
        }
        return stem;
    }

    private static String versionOf(String fileName) {
        String[] parsed = ApkFileNames.parse(fileName);
        return parsed == null ? "" : parsed[1];
    }

    private void onEntryClicked(int position) {
        RowItem row = adapter.getItemAt(position);
        if (row == null || !(row.tag instanceof File)) {
            return;
        }
        File file = (File) row.tag;
        if (file.isDirectory()) {
            load(file);
        } else {
            Intent result = new Intent();
            result.putExtra(EXTRA_PICKED_PATH, file.getAbsolutePath());
            setResult(RESULT_OK, result);
            finish();
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        if (event.getKeyCode() == KeyEvent.KEYCODE_MENU
                || event.getKeyCode() == KeyEvent.KEYCODE_SETTINGS) {
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override
    public void onBackPressed() {
        if (currentDir != null && homeDir != null
                && !currentDir.equals(homeDir) && currentDir.getParentFile() != null) {
            load(currentDir.getParentFile());
            return;
        }
        super.onBackPressed();
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
