package com.csc.tvstore;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.text.method.ScrollingMovementMethod;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.GridView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 单个应用的 GitHub 详情页：拉该仓库最近多个 release，
 * 逐个和本机版本比对，点某个版本看更新日志与安装包，安装包按当前通道下载。
 */
public class GithubDetailActivity extends Activity {

    public static final String EXTRA_PACKAGE = "gh_package";
    public static final String EXTRA_REPO = "gh_repo";
    public static final String EXTRA_APP_NAME = "gh_app_name";

    private static final String APK_MIME = "application/vnd.android.package-archive";
    private static final int MAX_RELEASES = 15;

    /** onCreate 时实际应用的主题资源，onResume 与当前偏好比对，变了就重建。 */
    private int appliedThemeRes;

    private TextView statusText;
    private TextView channelLine;
    private TextView emptyText;
    private GridView listView;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<GitHubClient.Release> releases = new ArrayList<>();
    private ReleaseAdapter adapter;

    private String packageName;
    private String repo;
    private String appName;

    private InstalledApp installed;
    private String latestVersion = "";
    private boolean loading;
    private volatile boolean downloading;
    /** 更新日志弹窗：点安装包开始下载时要先收掉，避免叠在进度窗后面 */
    private AlertDialog detailDialog;

    @Override
    protected void onResume() {
        super.onResume();
        if (appliedThemeRes != ThemeHelper.resolve(this)) {
            recreate();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        appliedThemeRes = ThemeHelper.apply(this);   // 必须早于 super.onCreate
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_github_detail);
        TopBar.setup(this, TopBar.UPDATE);

        Intent intent = getIntent();
        packageName = intent == null ? "" : intent.getStringExtra(EXTRA_PACKAGE);
        repo = GitHubSourceStore.normalizeRepo(
                intent == null ? "" : intent.getStringExtra(EXTRA_REPO));
        appName = intent == null ? "" : intent.getStringExtra(EXTRA_APP_NAME);
        if (repo == null) {
            repo = "";
        }

        statusText = findViewById(R.id.gh_status);
        channelLine = findViewById(R.id.gh_channel_line);
        emptyText = findViewById(R.id.gh_empty);
        listView = findViewById(R.id.release_list);

        adapter = new ReleaseAdapter(this);
        listView.setAdapter(adapter);
        listView.setOnItemClickListener((parent, view, position, id) -> showReleaseDetail(position));

        // 详情页没有独立的重试按钮：焦点落到顶部状态条上按确认即可重新检测
        View statusRow = findViewById(R.id.gh_status_row);
        if (statusRow != null) {
            statusRow.setOnClickListener(v -> {
                if (!loading) {
                    check();
                }
            });
        }

        updateChannelLine();
        check();
    }

    private void updateChannelLine() {
        channelLine.setText(GitHubChannelDialog.channelLine(this));
    }

    private void check() {
        if (loading) {
            return;
        }
        if (TextUtils.isEmpty(repo)) {
            statusText.setTextColor(ThemeHelper.tone(this, ThemeHelper.TONE_UPGRADE));
            statusText.setText(R.string.gh_src_input_invalid);
            return;
        }
        loading = true;
        statusText.setTextColor(UiUtils.secondaryColor(this));
        statusText.setText(R.string.gh_status_checking);
        new Thread(() -> {
            try {
                List<GitHubClient.Release> fetched =
                        GitHubClient.fetchReleases(GithubDetailActivity.this, repo, MAX_RELEASES);
                final InstalledApp found = findInstalled(packageName);
                UiUtils.runOnUi(this, ui, () -> {
                    loading = false;
                    releases.clear();
                    releases.addAll(fetched);
                    installed = found;
                    latestVersion = pickLatest(fetched);
                    adapter.notifyDataSetChanged();
                    emptyText.setVisibility(releases.isEmpty() ? View.VISIBLE : View.GONE);
                    updateStatus();
                });
            } catch (final Exception e) {
                UiUtils.runOnUi(this, ui, () -> {
                    loading = false;
                    statusText.setTextColor(ThemeHelper.tone(GithubDetailActivity.this,
                            ThemeHelper.TONE_UPGRADE));
                    statusText.setText(getString(R.string.gh_status_failed, UiUtils.describe(e)));
                });
            }
        }, "gh-check").start();
    }

    /** 最新版本优先取第一个正式发布，只有预发布时退而用第一个。 */
    private static String pickLatest(List<GitHubClient.Release> list) {
        for (GitHubClient.Release release : list) {
            if (!release.prerelease) {
                return release.version();
            }
        }
        return list.isEmpty() ? "" : list.get(0).version();
    }

    private InstalledApp findInstalled(String pkg) {
        if (TextUtils.isEmpty(pkg)) {
            return null;
        }
        try {
            for (InstalledApp app : InstalledAppRepository.load(this)) {
                if (pkg.equals(app.packageName)) {
                    return app;
                }
            }
        } catch (Exception ignored) {
            // 拿不到已装列表就当作未安装
        }
        return null;
    }

    private void updateStatus() {
        if (TextUtils.isEmpty(latestVersion)) {
            statusText.setText(R.string.gh_empty_hint);
            return;
        }
        if (installed == null || TextUtils.isEmpty(installed.versionName)) {
            statusText.setTextColor(UiUtils.secondaryColor(this));
            statusText.setText(getString(R.string.gh_status_not_installed, latestVersion));
            return;
        }
        VersionComparator.Result order =
                VersionComparator.compare(installed.versionName, latestVersion);
        if (order == VersionComparator.Result.REMOTE_NEWER) {
            statusText.setTextColor(ThemeHelper.tone(this, ThemeHelper.TONE_UPGRADE));
            statusText.setText(getString(R.string.gh_status_newer,
                    installed.versionName, latestVersion));
        } else if (order == VersionComparator.Result.LOCAL_NEWER) {
            statusText.setTextColor(UiUtils.secondaryColor(this));
            statusText.setText(getString(R.string.gh_status_local_newer,
                    installed.versionName, latestVersion));
        } else {
            statusText.setTextColor(ThemeHelper.tone(this, ThemeHelper.TONE_OK));
            statusText.setText(getString(R.string.gh_status_newest,
                    installed.versionName, latestVersion));
        }
    }

    /** 单个版本的详情：更新日志 + 该版本的全部安装包（含 legacy 变体）。 */
    private void showReleaseDetail(int position) {
        if (position < 0 || position >= releases.size()) {
            return;
        }
        final GitHubClient.Release release = releases.get(position);
        ScrollView scroll = new ScrollView(this);
        scroll.setPadding(UiUtils.dp(this, 24), UiUtils.dp(this, 12), UiUtils.dp(this, 24), UiUtils.dp(this, 12));

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(box);

        TextView body = new TextView(this);
        body.setText(TextUtils.isEmpty(release.body)
                ? getString(R.string.gh_detail_no_body) : release.body);
        body.setTextSize(16);
        body.setTextColor(UiUtils.primaryColor(this));
        body.setMovementMethod(new ScrollingMovementMethod());
        box.addView(body);

        List<GitHubClient.Asset> assets = release.apks();
        if (!assets.isEmpty()) {
            TextView assetsTitle = new TextView(this);
            assetsTitle.setText(R.string.gh_detail_assets);
            assetsTitle.setTextSize(15);
            assetsTitle.setTextColor(UiUtils.primaryColor(this));
            assetsTitle.setPadding(0, UiUtils.dp(this, 16), 0, UiUtils.dp(this, 6));
            box.addView(assetsTitle);
        }

        for (final GitHubClient.Asset asset : assets) {
            // 用页面统一的 TvButton 背景：焦点态是整条高亮，遥控器上才看得出落在哪一行
            Button button = new Button(this, null, android.R.attr.buttonStyle);
            button.setBackgroundResource(R.drawable.bg_button);
            button.setTextColor(UiUtils.primaryColor(this));
            button.setTextSize(17);
            button.setAllCaps(false);
            button.setMinWidth(0);
            button.setMinimumWidth(0);
            button.setMinHeight(0);
            button.setMinimumHeight(0);
            button.setPadding(UiUtils.dp(this, 16), UiUtils.dp(this, 10),
                    UiUtils.dp(this, 16), UiUtils.dp(this, 10));
            button.setText(getString(R.string.gh_asset_item,
                    asset.name, FileUtils.humanSize(asset.size)));
            button.setOnClickListener(v -> downloadAsset(asset));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            params.topMargin = UiUtils.dp(this, 6);
            box.addView(button, params);
        }

        AlertDialog alert = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.gh_detail_title, release.tag))
                .setView(scroll)
                .setPositiveButton(R.string.gh_later, null)
                .create();
            RoundDialog.apply(alert);
                detailDialog = alert;
                alert.show();
    }

    private void downloadAsset(final GitHubClient.Asset asset) {
        if (asset == null || TextUtils.isEmpty(asset.url)) {
            toast(getString(R.string.gh_download_failed, "安装包地址为空"));
            return;
        }
        if (downloading) {
            toast(getString(R.string.gh_download_start, asset.name));
            return;
        }
        downloading = true;
        File dir = getExternalFilesDir("downloads");
        if (dir == null) {
            dir = new File(getFilesDir(), "downloads");
        }
        final File dest = new File(dir, asset.name);
        if (dest.exists() && !dest.delete()) {
            downloading = false;
            toast(getString(R.string.gh_download_failed, "无法覆盖旧文件：" + dest.getName()));
            return;
        }
        // 收掉更新日志弹窗，只留下载进度窗
        if (detailDialog != null && detailDialog.isShowing()) {
            detailDialog.dismiss();
        }
        final java.util.concurrent.atomic.AtomicBoolean cancelFlag =
                new java.util.concurrent.atomic.AtomicBoolean(false);
        final AlertDialog progress = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.gh_download_start, asset.name))
                .setMessage(getString(R.string.gh_download_progress, 0,
                        FileUtils.humanSize(0), FileUtils.humanSize(asset.size)))
                .setNegativeButton(R.string.cancel, (dialog, which) -> cancelFlag.set(true))
                .setCancelable(true)
                .create();
        progress.setOnCancelListener(d -> cancelFlag.set(true));
        progress.show();
        RoundDialog.apply(progress);

        new Thread(() -> {
            try {
                GitHubDownloader.download(this, asset.url, dest, asset.size, (done, total) -> {
                    final int percent = total > 0 ? (int) Math.min(100, done * 100 / total) : 0;
                    UiUtils.runOnUi(this, ui, () -> {
                        if (!isFinishing() && progress.isShowing()) {
                            progress.setMessage(getString(R.string.gh_download_progress,
                                    percent, FileUtils.humanSize(done), FileUtils.humanSize(total)));
                        }
                    });
                }, cancelFlag::get);
                UiUtils.runOnUi(this, ui, () -> {
                    downloading = false;
                    progress.dismiss();
                    if (isFinishing()) {
                        return;
                    }
                    installApk(dest);
                });
            } catch (final GitHubDownloader.CancelException e) {
                UiUtils.runOnUi(this, ui, () -> {
                    downloading = false;
                    progress.dismiss();
                    toast(getString(R.string.gh_download_cancelled));
                });
            } catch (final Exception e) {
                UiUtils.runOnUi(this, ui, () -> {
                    downloading = false;
                    progress.dismiss();
                    if (isFinishing()) {
                        return;
                    }
                    AlertDialog alert = new AlertDialog.Builder(this)
                            .setTitle(R.string.gh_download_ok)
                            .setMessage(getString(R.string.gh_download_failed, UiUtils.describe(e)))
                            .setPositiveButton(R.string.confirm, null)
                            .create();
                        RoundDialog.apply(alert);
                            alert.show();
                });
            }
        }, "gh-download").start();
    }

    /** 精简安装链路：未知来源检查 → content:// 安装器 → ACTION_VIEW 兜底。 */
    private void installApk(File apk) {
        if (ApkInstaller.install(this, apk)) {
            return;
        }
        toast(getString(R.string.install_no_handler, apk.getAbsolutePath()));
    }

    private boolean tryStart(Intent intent) {
        try {
            startActivity(intent);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    /** release 列表适配器：tag + 发布时间/安装包数 + 与本机版本的关系。 */
    private final class ReleaseAdapter extends BaseAdapter {

        private final LayoutInflater inflater;

        ReleaseAdapter(Context context) {
            this.inflater = LayoutInflater.from(context);
        }

        @Override
        public int getCount() {
            return releases.size();
        }

        @Override
        public GitHubClient.Release getItem(int position) {
            return releases.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            View view = convertView != null ? convertView
                    : inflater.inflate(R.layout.row_release, parent, false);
            GitHubClient.Release release = getItem(position);
            TextView tag = view.findViewById(R.id.release_tag);
            TextView meta = view.findViewById(R.id.release_meta);
            TextView badge = view.findViewById(R.id.release_badge);

            tag.setText(TextUtils.isEmpty(release.title) ? release.tag : release.title);
            meta.setText(getString(R.string.gh_row_meta,
                    shortDate(release.publishedAt), release.apks().size()));

            String badgeText = getString(R.string.gh_badge_old);
            int tone = ThemeHelper.TONE_MUTED;
            VersionComparator.Result order = installed == null
                    ? VersionComparator.Result.UNKNOWN
                    : VersionComparator.compare(installed.versionName, release.version());
            if (release.prerelease) {
                badgeText = getString(R.string.gh_badge_prerelease);
                tone = ThemeHelper.TONE_INFO;
            } else if (installed == null) {
                badgeText = getString(R.string.gh_badge_new);
                tone = ThemeHelper.TONE_INFO;
            } else if (order == VersionComparator.Result.EQUAL) {
                badgeText = getString(R.string.gh_badge_same);
                tone = ThemeHelper.TONE_OK;
            } else if (order == VersionComparator.Result.REMOTE_NEWER) {
                badgeText = getString(R.string.gh_badge_update);
                tone = ThemeHelper.TONE_UPGRADE;
            }
            badge.setText(badgeText);
            badge.setTextColor(ThemeHelper.tone(GithubDetailActivity.this, tone));
            badge.setTypeface(Typeface.defaultFromStyle(
                    VersionComparator.Result.REMOTE_NEWER == order
                            ? Typeface.BOLD : Typeface.NORMAL));
            return view;
        }

        private String shortDate(String iso) {
            if (TextUtils.isEmpty(iso) || iso.length() < 10) {
                return iso == null ? "" : iso;
            }
            return iso.substring(0, 10);
        }
    }
}
