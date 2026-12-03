package com.csc.tvstore;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.MediaScannerConnection;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.RadioGroup;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.Charset;

/** WebDAV 服务器配置页：地址、账号、密码、远端根目录、证书策略。 */
public class SettingsActivity extends Activity {

    /** onCreate 时实际应用的主题资源，onResume 与当前偏好比对，变了就重建。 */
    private int appliedThemeRes;

    private EditText serverInput;
    private EditText userInput;
    private EditText passwordInput;
    private EditText rootInput;
    private CheckBox insecureCheck;
    private Button testButton;
    private Button saveButton;
    private TextView statusText;
    private CheckBox autoCleanCheck;
    private RadioGroup themeGroup;
    private Button exportButton;
    private Button importButton;

    /** 从本机文件导入设置。 */
    private static final int REQUEST_IMPORT_LOCAL = 4001;
    /** 导出到公共下载目录前申请写权限。 */
    private static final int REQUEST_WRITE_STORAGE = 4002;

    private final Handler ui = new Handler(Looper.getMainLooper());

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
        setContentView(R.layout.activity_settings);
        TopBar.setup(this, TopBar.SETTINGS);

        serverInput = findViewById(R.id.input_server);
        userInput = findViewById(R.id.input_user);
        passwordInput = findViewById(R.id.input_password);
        rootInput = findViewById(R.id.input_root);
        insecureCheck = findViewById(R.id.check_insecure);
        testButton = findViewById(R.id.btn_test);
        saveButton = findViewById(R.id.btn_save);
        statusText = findViewById(R.id.settings_status);
        autoCleanCheck = findViewById(R.id.check_auto_clean);
        themeGroup = findViewById(R.id.theme_group);

        passwordInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);

        serverInput.setText(PreferenceStore.getServerUrl(this));
        userInput.setText(PreferenceStore.getUsername(this));
        passwordInput.setText(PreferenceStore.getPassword(this));
        rootInput.setText(PreferenceStore.getRemoteRoot(this));
        insecureCheck.setChecked(PreferenceStore.isInsecureTls(this));
        autoCleanCheck.setChecked(PreferenceStore.isAutoCleanAfterInstall(this));
        themeGroup.check(PreferenceStore.isLightTheme(this) ? R.id.theme_light : R.id.theme_dark);

        // 切换深浅色后立即持久化并重建当前页面，主题当场生效，不必退出重进
        themeGroup.setOnCheckedChangeListener((group, checkedId) -> {
            boolean light = checkedId == R.id.theme_light;
            if (light == PreferenceStore.isLightTheme(this)) {
                return;
            }
            PreferenceStore.setLightTheme(this, light);
            recreate();
        });

        updateStatusLine();

        testButton.setOnClickListener(v -> testConnection());
        saveButton.setOnClickListener(v -> save());
        exportButton = findViewById(R.id.btn_export);
        importButton = findViewById(R.id.btn_import);
        exportButton.setOnClickListener(v -> showTransferDialog(true));
        importButton.setOnClickListener(v -> showTransferDialog(false));

        // 进页即把焦点放到「测试」：遥控器上去就能按确认试通连接
        testButton.post(testButton::requestFocus);
    }

    /**
     * 顶部状态行：明确区分"已载入内置默认配置"和"空白待填"，
     * 避免输入框里的真值被误看成灰色占位提示。
     */
    private void updateStatusLine() {
        if (statusText == null) {
            return;
        }
        String url = serverInput.getText().toString().trim();
        String builtIn = BuildConfig.DAV_URL == null ? "" : BuildConfig.DAV_URL.trim();
        if (TextUtils.isEmpty(url)) {
            statusText.setText(R.string.settings_status_empty);
            statusText.setVisibility(View.VISIBLE);
        } else if (!builtIn.isEmpty() && url.equalsIgnoreCase(builtIn)) {
            statusText.setText(getString(R.string.settings_status_default, url));
            statusText.setVisibility(View.VISIBLE);
        } else {
            // 没有状态可显示时整行收起来，否则空 TextView 仍占一行高度，看起来像"多余空白"
            statusText.setText("");
            statusText.setVisibility(View.GONE);
        }
    }

    private WebDavConfig readConfig() {
        return new WebDavConfig(
                serverInput.getText().toString(),
                userInput.getText().toString(),
                passwordInput.getText().toString(),
                rootInput.getText().toString(),
                insecureCheck.isChecked());
    }

    private void testConnection() {
        final WebDavConfig config = readConfig();
        if (!config.isConfigured()) {
            toast(getString(R.string.error_no_server));
            return;
        }
        setFormEnabled(false);
        testButton.setText(R.string.testing);
        new Thread(() -> {
            try {
                WebDavClient client = new WebDavClient(config);
                client.testConnection();
                UiUtils.runOnUi(this, ui, () -> {
                    setFormEnabled(true);
                    testButton.setText(R.string.action_test);
                    toast(getString(R.string.test_ok));
                });
            } catch (final Exception e) {
                UiUtils.runOnUi(this, ui, () -> {
                    setFormEnabled(true);
                    testButton.setText(R.string.action_test);
                    String message = e.getMessage() == null ? e.getClass().getSimpleName()
                            : e.getMessage();
                    new AlertDialog.Builder(SettingsActivity.this)
                            .setTitle(R.string.test_failed)
                            .setMessage(message)
                            .setPositiveButton(R.string.confirm, null)
                            .show();
                });
            }
        }, "webdav-test").start();
    }

    private void save() {
        WebDavConfig config = readConfig();
        if (TextUtils.isEmpty(config.serverUrl)) {
            toast(getString(R.string.error_no_server));
            return;
        }
        PreferenceStore.save(this,
                config.serverUrl,
                config.username,
                config.password,
                config.remoteRoot,
                config.insecureTls);
        PreferenceStore.setAutoCleanAfterInstall(this, autoCleanCheck.isChecked());
        PreferenceStore.setLightTheme(this, themeGroup.getCheckedRadioButtonId() == R.id.theme_light);
        toast(getString(R.string.saved));
        // 保存后留在本页：配置刚存好，用户往往还要接着测连接或改别的项；
        // 结果先挂上，等真正返回时主页面再按 RESULT_OK 重建。
        setResult(RESULT_OK);
        if (saveButton != null) {
            saveButton.requestFocus();
        }
    }


    /** 导出 / 导入入口：都先让用户选"走本机文件还是走云端目录"。 */
    private void showTransferDialog(boolean exporting) {
        String[] items = exporting
                ? new String[]{getString(R.string.transfer_export_local),
                getString(R.string.transfer_export_cloud)}
                : new String[]{getString(R.string.transfer_import_local),
                getString(R.string.transfer_import_cloud)};
        new AlertDialog.Builder(this)
                .setTitle(exporting ? R.string.export_settings_title : R.string.import_settings_title)
                .setItems(items, (dialog, which) -> {
                    if (exporting) {
                        if (which == 0) {
                            exportLocal();
                        } else {
                            exportCloud();
                        }
                    } else {
                        if (which == 0) {
                            importLocal();
                        } else {
                            importCloud();
                        }
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** 导出前先把当前表单落盘，导出的是"屏幕上正在编辑的这份配置"。 */
    private void persistForm() {
        WebDavConfig config = readConfig();
        PreferenceStore.save(this, config.serverUrl, config.username, config.password,
                config.remoteRoot, config.insecureTls);
        PreferenceStore.setAutoCleanAfterInstall(this, autoCleanCheck.isChecked());
        PreferenceStore.setLightTheme(this, themeGroup.getCheckedRadioButtonId() == R.id.theme_light);
    }

    private void exportLocal() {
        persistForm();
        RoundDialog.buttonsDialog(this, R.string.export_settings_title,
                getString(R.string.export_contains_password),
                new CharSequence[]{getString(R.string.export_confirm), getString(R.string.cancel)},
                0,
                new Runnable[]{this::doExportLocal, null});
    }


    private void exportCloud() {
        persistForm();
        final WebDavConfig config = PreferenceStore.loadConfig(this);
        if (!config.isConfigured()) {
            toast(getString(R.string.error_no_server));
            return;
        }
        final File temp = new File(getCacheDir(), SettingsTransfer.CLOUD_FILE);
        toast(getString(R.string.exporting_cloud));
        setTransferBusy(true);
        new Thread(() -> {
            try {
                writeText(temp, SettingsTransfer.build(SettingsActivity.this));
                WebDavClient client = new WebDavClient(config);
                client.ensureRoot();
                client.upload(temp, client.rootUrl(), SettingsTransfer.CLOUD_FILE, null);
                final String where = WebDavClient.joinUrl(client.rootUrl(),
                        SettingsTransfer.CLOUD_FILE);
                UiUtils.runOnUi(this, ui, () -> {
                    setTransferBusy(false);
                    new AlertDialog.Builder(SettingsActivity.this)
                            .setTitle(R.string.export_settings_title)
                            .setMessage(getString(R.string.export_cloud_ok, where))
                            .setPositiveButton(R.string.confirm, null)
                            .show();
                });
            } catch (Exception e) {
                UiUtils.runOnUi(this, ui, () -> {
                    setTransferBusy(false);
                    showErrorDialog(R.string.export_settings_title,
                            getString(R.string.export_failed, UiUtils.describe(e)));
                });
            } finally {
                // 临时文件不留在本机
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }, "settings-export").start();
    }

    private void importLocal() {
        Intent intent = new Intent(this, LocalPickerActivity.class);
        // 只看 .json，并且从备份实际所在的地方开始：有读权限就是公共下载目录
        intent.putExtra(LocalPickerActivity.EXTRA_SUFFIX, ".json");
        if (canReadPublicStorage()) {
            intent.putExtra(LocalPickerActivity.EXTRA_START_IN_DOWNLOADS, true);
        } else {
            intent.putExtra(LocalPickerActivity.EXTRA_START_IN_APP_DIR, true);
        }
        startActivityForResult(intent, REQUEST_IMPORT_LOCAL);
    }

    /** Android 6 起权限是运行期授予的：没授权就退回应用自己的目录，仍然能导出。 */
    private boolean canWritePublicStorage() {
        return android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M
                || checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private boolean canReadPublicStorage() {
        return android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.M
                || checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** 公共下载目录：/sdcard/Download，文件管理器里能直接看到。 */
    private File publicDownloadDir() {
        File downloads = android.os.Environment.getExternalStoragePublicDirectory(
                android.os.Environment.DIRECTORY_DOWNLOADS);
        if (downloads == null) {
            File external = getExternalFilesDir(null);
            return external != null ? external : getFilesDir();
        }
        if (!downloads.exists() && !downloads.mkdirs()) {
            File external = getExternalFilesDir(null);
            return external != null ? external : getFilesDir();
        }
        return downloads;
    }

    private void importCloud() {
        persistForm();
        final WebDavConfig config = PreferenceStore.loadConfig(this);
        if (!config.isConfigured()) {
            toast(getString(R.string.error_no_server));
            return;
        }
        final File temp = new File(getCacheDir(), SettingsTransfer.CLOUD_FILE);
        toast(getString(R.string.importing_cloud));
        setTransferBusy(true);
        new Thread(() -> {
            try {
                WebDavClient client = new WebDavClient(config);
                String remote = WebDavClient.joinUrl(client.rootUrl(), SettingsTransfer.CLOUD_FILE);
                try {
                    client.download(remote, temp, null);
                } catch (IOException e) {
                    throw new IOException(getString(R.string.import_cloud_missing,
                            SettingsTransfer.CLOUD_FILE), e);
                }
                String text = readText(temp);
                final String server = SettingsTransfer.apply(SettingsActivity.this, text);
                UiUtils.runOnUi(this, ui, () -> {
                    setTransferBusy(false);
                    afterImport(server);
                });
            } catch (Exception e) {
                UiUtils.runOnUi(this, ui, () -> {
                    setTransferBusy(false);
                    showErrorDialog(R.string.import_settings_title,
                            getString(R.string.import_failed, UiUtils.describe(e)));
                });
            } finally {
                //noinspection ResultOfMethodCallIgnored
                temp.delete();
            }
        }, "settings-import").start();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                          int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQUEST_WRITE_STORAGE) {
            return;
        }
        boolean granted = grantResults.length > 0
                && grantResults[0] == android.content.pm.PackageManager.PERMISSION_GRANTED;
        if (granted) {
            doExportLocal();
            return;
        }
        // 拒绝写权限：仍然导出，但只能放应用目录
        toast(getString(R.string.export_app_dir_only));
        doExportLocalToAppDir();
    }

    /** 没拿到写权限时的兜底：写进应用自己的外部目录。 */
    private void doExportLocalToAppDir() {
        File dir = getExternalFilesDir(null);
        if (dir == null) {
            dir = getFilesDir();
        }
        writeExport(new File(dir, SettingsTransfer.localFileName()));
    }

    private void doExportLocal() {
        if (!canWritePublicStorage()) {
            requestPermissions(new String[]{android.Manifest.permission.WRITE_EXTERNAL_STORAGE},
                    REQUEST_WRITE_STORAGE);
            return;
        }
        writeExport(new File(publicDownloadDir(), SettingsTransfer.localFileName()));
    }

    private void writeExport(File target) {
        try {
            String json = SettingsTransfer.build(this);
            writeText(target, json);
            // 通知媒体库/文件管理器刷新，否则部分电视的文件管理器要重启才看得到新备份
            try {
                MediaScannerConnection.scanFile(this,
                        new String[]{target.getAbsolutePath()}, null, null);
            } catch (Exception ignored) {
            }
            if (isFinishing()) {
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle(R.string.export_settings_title)
                    .setMessage(getString(R.string.export_local_ok, target.getAbsolutePath()))
                    .setPositiveButton(R.string.confirm, null)
                    .show();
        } catch (Exception e) {
            showErrorDialog(R.string.export_settings_title,
                    getString(R.string.export_failed, UiUtils.describe(e)));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQUEST_IMPORT_LOCAL || resultCode != RESULT_OK || data == null) {
            return;
        }
        String path = data.getStringExtra(LocalPickerActivity.EXTRA_PICKED_PATH);
        if (TextUtils.isEmpty(path)) {
            return;
        }
        try {
            String text = readText(new File(path));
            String server = SettingsTransfer.apply(this, text);
            afterImport(server);
        } catch (Exception e) {
            showErrorDialog(R.string.import_settings_title,
                    getString(R.string.import_failed, UiUtils.describe(e)));
        }
    }

    /** 导入成功后：提示地址；主题可能变了，变了就重建页面，否则直接刷新表单。 */
    private void afterImport(String server) {
        toast(getString(R.string.import_ok, server));
        if (appliedThemeRes != ThemeHelper.resolve(this)) {
            recreate();
            return;
        }
        reloadForm();
    }

    private void reloadForm() {
        serverInput.setText(PreferenceStore.getServerUrl(this));
        userInput.setText(PreferenceStore.getUsername(this));
        passwordInput.setText(PreferenceStore.getPassword(this));
        rootInput.setText(PreferenceStore.getRemoteRoot(this));
        insecureCheck.setChecked(PreferenceStore.isInsecureTls(this));
        autoCleanCheck.setChecked(PreferenceStore.isAutoCleanAfterInstall(this));
        themeGroup.check(PreferenceStore.isLightTheme(this) ? R.id.theme_light : R.id.theme_dark);
        updateStatusLine();
    }

    private void setTransferBusy(boolean busy) {
        if (exportButton != null) {
            exportButton.setEnabled(!busy);
        }
        if (importButton != null) {
            importButton.setEnabled(!busy);
        }
        saveButton.setEnabled(!busy);
    }

    private static void writeText(File file, String text) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw new IOException("无法创建目录：" + parent.getAbsolutePath());
        }
        OutputStreamWriter writer = new OutputStreamWriter(
                new FileOutputStream(file), Charset.forName("UTF-8"));
        try {
            writer.write(text);
            writer.flush();
        } finally {
            writer.close();
        }
    }

    private static String readText(File file) throws IOException {
        BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), Charset.forName("UTF-8")));
        try {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } finally {
            reader.close();
        }
    }

    private void showErrorDialog(int titleRes, String message) {
        new AlertDialog.Builder(this)
                .setTitle(titleRes)
                .setMessage(message)
                .setPositiveButton(R.string.confirm, null)
                .show();
    }

    private void setFormEnabled(boolean enabled) {
        serverInput.setEnabled(enabled);
        userInput.setEnabled(enabled);
        passwordInput.setEnabled(enabled);
        rootInput.setEnabled(enabled);
        insecureCheck.setEnabled(enabled);
        autoCleanCheck.setEnabled(enabled);
        saveButton.setEnabled(enabled);
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }
}
