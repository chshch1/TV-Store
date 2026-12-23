package com.csc.tvstore;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 蓝奏云「网页验证下载」页。
 *
 * 蓝奏对机房/宽带出口会回一张「系统发现您的网络异常，需要验证后下载文件」的验证页，
 * 纯 HTTP 代码过不去（挑战值能解，验证页的 file/ajax.php 需要真人点击）。
 * 这里用系统 WebView 当真实浏览器：由页面自己的 JS 过验证、发起真正的下载请求，
 * 我们只负责在 WebView 侧截住那个「真·下载地址」和当前会话 Cookie，
 * 交给 RemoteApk.download 下到本地，全程不依赖任何逆向出来的算法。
 *
 * 截获三条路：
 *  1) DownloadListener：服务器回 Content-Disposition 时 WebView 直接触发下载，最可靠；
 *  2) shouldOverrideUrlLoading / shouldInterceptRequest 里出现 .apk 地址；
 *  3) 蓝奏下载域的 /file/ 地址：主线程放行让页面自己跑，后台用同一份 Cookie 探一次
 *     内容类型，是 APK 就立刻返回，是网页（验证页）就继续等用户在页面上点。
 */
public class LanzouWebActivity extends Activity {

    public static final String EXTRA_URL = "url";
    public static final String EXTRA_PWD = "pwd";
    public static final String EXTRA_TITLE = "title";

    public static final String RESULT_URL = "dl_url";
    public static final String RESULT_COOKIE = "dl_cookie";
    public static final String RESULT_REFERER = "dl_referer";

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";

    private WebView web;
    private String shareUrl = "";
    /** 已返回结果的地址，防重复 finish。 */
    private volatile boolean delivered;
    /** 已经后台探过的地址，避免每次重绘都重新探。 */
    private final Set<String> probed = new HashSet<>();

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        Intent intent = getIntent();
        String url = intent == null ? "" : intent.getStringExtra(EXTRA_URL);
        final String pwd = intent == null ? "" : intent.getStringExtra(EXTRA_PWD);
        String title = intent == null ? "" : intent.getStringExtra(EXTRA_TITLE);
        if (TextUtils.isEmpty(url)) {
            finish();
            return;
        }
        shareUrl = url;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        int pad = Math.round(10 * getResources().getDisplayMetrics().density);
        TextView bar = new TextView(this);
        bar.setText((TextUtils.isEmpty(title) ? "网页验证下载" : title)
                + "　（在页面上点「验证并下载」/文件条目；返回键退出）");
        bar.setTextSize(13);
        bar.setTextColor(Color.WHITE);
        bar.setBackgroundColor(0xFF1F2937);
        bar.setPadding(pad, pad, pad, pad);
        bar.setSingleLine(true);
        root.addView(bar, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        try {
            web = new WebView(this);
        } catch (Throwable t) {
            // 部分精简版 Android TV 固件根本没装 WebView 提供者（Chrome/WebView 被裁掉了），
            // 这里 new 出来就会抛 MissingWebViewPackageException，之前表现成“已取消网页验证”
            toast("本机没有可用的 WebView（系统精简固件），改用系统浏览器打开");
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)));
            } catch (Exception ignored) {
                // 连浏览器都没有就只能作罢
            }
            finish();
            return;
        }
        root.addView(web, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        if (android.os.Build.VERSION.SDK_INT >= 21) {
            cookies.setAcceptThirdPartyCookies(web, true);
        }

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setSupportMultipleWindows(false);
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUserAgentString(UA);
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        web.setBackgroundColor(Color.WHITE);

        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, String u) {
                if (looksLikeApk(u)) {
                    deliver(u);
                    return true;
                }
                return false;
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                String u = request == null || request.getUrl() == null
                        ? "" : request.getUrl().toString();
                if (looksLikeApk(u)) {
                    deliver(u);
                    return true;
                }
                return false;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, String u) {
                sniffl(u);
                return null;
            }

            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                if (request != null && request.getUrl() != null) {
                    sniffl(request.getUrl().toString());
                }
                return null;
            }

            @Override
            public void onPageFinished(WebView view, String u) {
                fillPwd(view, pwd);
            }
        });

        web.setDownloadListener((dlUrl, ua, contentDisposition, mimeType, contentLength) -> {
            if (!TextUtils.isEmpty(dlUrl)) {
                deliver(dlUrl);
            }
        });

        web.loadUrl(url);
        toast("已打开网页，验证通过后会自动抓取下载地址");
    }

    /** 分享页有密码时自动填上并提交，省得在 TV 上敲键盘。 */
    private void fillPwd(WebView view, String pwd) {
        if (TextUtils.isEmpty(pwd) || !view.getUrl().contains("lanzou")) {
            return;
        }
        String js = "(function(){try{"
                + "var i=document.getElementById('pwd');"
                + "if(!i){return;}"
                + "i.value='" + pwd.replace("\\", "\\\\").replace("'", "\\'") + "';"
                + "var f=i.form;"
                + "if(f){f.submit();return;}"
                + "var b=document.querySelector('input[type=submit],button[type=submit],.passwd button,.passwd input');"
                + "if(b){b.click();}"
                + "}catch(e){}})()";
        view.evaluateJavascript(js, null);
    }

    /** 蓝奏下载域的 /file/ 地址：后台探一次内容类型，是 APK 就直接交付。 */
    private void sniffl(String u) {
        if (TextUtils.isEmpty(u) || delivered) {
            return;
        }
        if (looksLikeApk(u)) {
            deliver(u);
            return;
        }
        if (!isDownloadHost(u) || !u.contains("/file/")) {
            return;
        }
        synchronized (probed) {
            if (!probed.add(u)) {
                return;
            }
        }
        final String target = u;
        new Thread(() -> {
            if (!probeApk(target)) {
                return;
            }
            // 探到了不代表页面这会儿能下，稍微等一下让用户在页面上点一下也无妨
            deliver(target);
        }, "lanzou-web-probe").start();
    }

    /** 用 WebView 当前 Cookie 摸一次，判断这个地址到底回的是 APK 还是网页。 */
    private boolean probeApk(String u) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(u).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("User-Agent", UA);
            conn.setRequestProperty("Referer", TextUtils.isEmpty(shareUrl) ? u : shareUrl);
            String cookie = CookieManager.getInstance().getCookie(u);
            if (!TextUtils.isEmpty(cookie)) {
                conn.setRequestProperty("Cookie", cookie);
            }
            int code = conn.getResponseCode();
            if (code != 200) {
                return false;
            }
            String type = String.valueOf(conn.getContentType()).toLowerCase(Locale.ROOT);
            if (type.contains("text/html") || type.contains("text/plain")) {
                return false;
            }
            long len = Math.max(conn.getContentLength(), 0);
            return !type.contains("html") && (len > 1024 * 1024 || len <= 0);
        } catch (IOException e) {
            return false;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static boolean looksLikeApk(String u) {
        if (TextUtils.isEmpty(u)) {
            return false;
        }
        String lower = u.toLowerCase(Locale.ROOT);
        return lower.contains(".apk") || lower.contains(".zip");
    }

    private static boolean isDownloadHost(String u) {
        String lower = u == null ? "" : u.toLowerCase(Locale.ROOT);
        if (lower.contains("lanzoux") || lower.contains("lanzouj") || lower.contains("lanzoui")
                || lower.contains("lanzout") || lower.contains("lanzou.com")) {
            // 分享站自己的页面不参与嗅探，免得把列表页当成包
            return false;
        }
        return lower.contains("dmpdmp") || lower.contains("lanzouc") || lower.contains("lanrar")
                || lower.contains("baidupan") || lower.contains("lanzou");
    }

    /** 交付结果：地址 + 当前会话 Cookie + 当前页面做 Referer。 */
    private void deliver(final String dlUrl) {
        if (delivered) {
            return;
        }
        delivered = true;
        String referer = web == null || TextUtils.isEmpty(web.getUrl()) ? shareUrl : web.getUrl();
        String cookie = CookieManager.getInstance().getCookie(dlUrl);
        if (TextUtils.isEmpty(cookie)) {
            cookie = CookieManager.getInstance().getCookie(shareUrl);
        }
        final Intent data = new Intent();
        data.putExtra(RESULT_URL, dlUrl);
        data.putExtra(RESULT_COOKIE, cookie == null ? "" : cookie);
        data.putExtra(RESULT_REFERER, referer == null ? "" : referer);
        runOnUiThread(() -> {
            // 给页面 JS 一点时间把 Cookie 落盘
            SystemClock.sleep(120);
            setResult(RESULT_OK, data);
            finish();
        });
    }

    private void toast(String text) {
        android.widget.Toast.makeText(this, text, android.widget.Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onBackPressed() {
        if (web != null && web.canGoBack()) {
            web.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (web != null) {
            try {
                web.stopLoading();
                web.destroy();
            } catch (Exception ignored) {
                // 销毁失败不影响退出
            }
            web = null;
        }
        super.onDestroy();
    }
}