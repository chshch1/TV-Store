package com.csc.tvstore;

import android.text.TextUtils;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.FormBody;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 蓝奏云分享解析（2026-12 版页面）。
 *
 * 两步：
 * 1) 打开分享页 —— 文件夹分享要解 acw_sc__v2 反爬挑战，再 POST /filemoreajax.php 拿文件列表；
 * 2) 打开文件页 —— 新版把下载逻辑藏在 &lt;iframe src="/fn?..."&gt; 里，iframe 里 POST /ajaxfiles.php
 *    换直链；老版页面直接带 isngis 签名，POST /ajaxm.php 换直链。两套都保留，页面改版时自动切换。
 *
 * 只用 OkHttp + org.json，不带 Android API，方便在桌面 JVM 上跑通再塞进电视端。
 */
public final class LanzouClient {

    private static final String UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36";

    /** 下载域（dmpdmp/lanrar 一类）只认带完整导航头的请求。 */
    private static final String NAV_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,"
                    + "*/*;q=0.8,application/signed-exchange;v=b3;q=0.7";

    private static final Pattern P_ARG = Pattern.compile("var\\s+arg1\\s*=\\s*'([0-9A-Fa-f]+)'");
    private static final Pattern P_NAME_VAR = Pattern.compile("var\\s+\\w+\\s*=\\s*'([^']*)';\\s*\\n?\\s*document\\.title");
    private static final Pattern P_FOLDER_AJAX =
            Pattern.compile("url\\s*:\\s*'/filemoreajax\\.php\\?file=(\\d+)'");
    /**
     * 2026-12-22 起的新分享页：页面里没有 filemoreajax 了，只有一张密码框，
     * 密码校验走 <code>https://apifile2.woozooo.com/ajaxfolder.php?file=&lt;fid&gt;</code>，
     * <b>这个接口直接把文件列表 JSON 返回回来</b>（不再需要二次请求列表接口）。
     */
    private static final Pattern P_AJAX_FOLDER = Pattern.compile(
            "url\\s*:\\s*'(https?://[^']+/ajaxfolder\\.php\\?file=\\d+)'[\\s\\S]*?data\\s*:\\s*\\{([^}]+)\\}");
    /** 老页面里分页变量写作 `pgs = 1;`，参数块里引用成 pg:pgs，必须代入数字。 */
    private static final Pattern P_PGS = Pattern.compile("pgs\\s*=\\s*(\\d+)");
    private static final Pattern P_AJAX_BLOCK = Pattern.compile("data\\s*:\\s*\\{(.*?)\\}", Pattern.DOTALL);
    private static final Pattern P_PAIR = Pattern.compile(
            "'([A-Za-z0-9_]+)'\\s*:\\s*(?:'([^']*)'|(\\d+)|([A-Za-z_][A-Za-z0-9_]*))");
    private static final Pattern P_VAR = Pattern.compile("var\\s+([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*'([^']*)'");
    private static final Pattern P_IFRAME = Pattern.compile("src=\"(/fn\\?[^\"]+)\"");
    private static final Pattern P_AJAXFILES = Pattern.compile("ajaxfiles\\.php\\?file=(\\d+)");
    private static final Pattern P_ISNGIS = Pattern.compile("var\\s+isngis\\s*=\\s*'([^']+)'");
    private static final Pattern P_AJAXFILE = Pattern.compile("ajaxfile\\.php\\?file=(\\d+)");
    private static final Pattern P_WP_SIGN = Pattern.compile("var\\s+wp_sign\\s*=\\s*'([^']*)'");
    private static final Pattern P_AJAXDATA = Pattern.compile("var\\s+ajaxdata\\s*=\\s*'([^']*)'");
    /** 直链中转页里的验证参数：data : {'file':'…','el':3,'sign':'…'} */
    private static final Pattern P_DATA_BLOCK = Pattern.compile("data\\s*:\\s*\\{([^}]*)\\}");
    private static final Pattern P_FIELD_FILE = Pattern.compile("'file'\\s*:\\s*'([^']+)'");
    private static final Pattern P_FIELD_EL = Pattern.compile("down_r\\((\\d+)\\)");
    private static final Pattern P_FIELD_SIGN = Pattern.compile("'sign'\\s*:\\s*'([^']+)'");

    /** 列表里的一项（文件或子目录）。 */
    public static final class Item {
        public final String name;
        public final String sizeText;
        public final String timeText;
        public final boolean folder;
        /** 文件页地址里用的 id，如 iybh04kbfo4j；目录为空 */
        public final String id;

        Item(String name, String sizeText, String timeText, boolean folder, String id) {
            this.name = name == null ? "" : name;
            this.sizeText = sizeText == null ? "" : sizeText;
            this.timeText = timeText == null ? "" : timeText;
            this.folder = folder;
            this.id = id == null ? "" : id;
        }
    }

    /** 一次分享解析的结果。 */
    public static final class Share {
        /** 分享页最终落到的域名，后续请求都要用它（wfy.lanzout.com 会跳到 www.lanzoum.com） */
        public final String host;
        public final String title;
        public final boolean folder;
        /** 文件夹分享：列表；单文件分享：只有一个元素 */
        public final List<Item> items;
        /** 单文件分享时的文件页地址 */
        public final String filePageUrl;

        Share(String host, String title, boolean folder, List<Item> items, String filePageUrl) {
            this.host = host;
            this.title = title;
            this.folder = folder;
            this.items = items;
            this.filePageUrl = filePageUrl;
        }

        public Item find(String name) {
            for (Item item : items) {
                if (item.name.equalsIgnoreCase(name)) {
                    return item;
                }
            }
            for (Item item : items) {
                if (item.name.toLowerCase(Locale.ROOT).startsWith(name.toLowerCase(Locale.ROOT))) {
                    return item;
                }
            }
            return null;
        }
    }

    private final OkHttpClient client;
    /**
     * 下载域专用：<b>不跟随重定向</b>。
     *
     * 蓝奏的 /file/?token 一旦过了 acw 挑战就 302 到 CDN（lanosso.com）上的真包，
     * 跟着跳会把 25MB 的安装包当页面读进来；正确做法是读 Location 直接拿地址。
     * 这一步是 qaiu/netdisk-fast-download 的 LzTool 里 followFileUrl 的做法。
     */
    private final OkHttpClient navClient;
    private final MemoryCookies cookies = new MemoryCookies();
    /** 最近一次解析出的直链原料：蓝奏的 inf=1 时要再跳一次，这里把料留着。 */
    private String lastDom = "";
    private String lastPath = "";
    private String lastInf = "";

    /** 最近一次直链解析的候选地址：常规写法 + inf=1 时的二次写法。 */
    public java.util.List<String> lastCandidates() {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (lastDom.isEmpty() || lastPath.isEmpty()) {
            return out;
        }
        out.add(lastDom + "/file" + lastPath);
        if ("1".equals(lastInf)) {
            out.add(lastDom + lastPath);
            out.add(lastDom + "/file" + lastPath + "?");
        }
        return out;
    }

    /** 把当前会话的 Cookie 拼成请求头值，直链那一步可能要用同一套 Cookie。 */
    public String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        for (okhttp3.Cookie cookie : cookies.all()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(cookie.name()).append('=').append(cookie.value());
        }
        return sb.toString();
    }

    /** 解析直链用的浏览器 UA，读包时保持一致，避免被当成爬虫。 */
    public static String userAgent() {
        return UA;
    }

    public String lastInf() {
        return lastInf;
    }

    public LanzouClient() {
        this.client = new OkHttpClient.Builder()
                .cookieJar(cookies)
                .followRedirects(true)
                .followSslRedirects(true)
                .connectTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(40, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(40, java.util.concurrent.TimeUnit.SECONDS)
                .callTimeout(35, java.util.concurrent.TimeUnit.SECONDS)
                .build();
        this.navClient = client.newBuilder()
                .followRedirects(false)
                .followSslRedirects(false)
                .callTimeout(30, java.util.concurrent.TimeUnit.SECONDS)
                .build();
    }

    /** 打开分享页：文件夹返回文件列表，单文件返回一个元素。 */
    public Share openShare(String url, String pwd) throws IOException {
        Page page = load(url);
        String host = page.host();
        if (page.body.contains("取消分享") || page.body.contains("文件不存在")) {
            throw new IOException("分享已被取消或不存在");
        }

        Matcher folder = P_FOLDER_AJAX.matcher(page.body);
        boolean hasFolderAjax = folder.find();
        if (!hasFolderAjax) {
            // 新分享页：只有密码框，列表由 ajaxfolder.php 直接回
            Share byPwd = shareByPassword(page.body, page.url, pwd);
            if (byPwd != null) {
                return byPwd;
            }
        }
        if (hasFolderAjax) {
            String fid = folder.group(1);
            Map<String, String> form = parseAjaxForm(page.body);
            if (form.isEmpty()) {
                throw new IOException("文件夹页面解析失败（未找到 filemoreajax 参数）");
            }
            form.put("pwd", pwd == null ? "" : pwd);
            // pg 在页面里是 `pgs = 1` 这种非字符串赋值，变量表里查不到，缺了会被服务端当成“没有文件”
            if (!form.containsKey("pg")) {
                form.put("pg", "1");
            }
            if (!form.containsKey("rep")) {
                form.put("rep", "0");
            }
            String ajaxUrl = "https://" + host + "/filemoreajax.php?file=" + fid;
            FormBody.Builder body = new FormBody.Builder();
            for (Map.Entry<String, String> e : form.entrySet()) {
                body.add(e.getKey(), e.getValue());
            }
            Page result = post(ajaxUrl, body.build(), "https://" + host + "/" + sharePath(url));
            List<Item> items = parseFolderJson(result.body);
            String title = parseTitle(page.body);
            return new Share(host, title, true, items, null);
        }

        // 单文件分享：整个页面就是一个文件页
        String name = parseTitle(page.body);
        List<Item> single = new ArrayList<>();
        single.add(new Item(name, "", "", false, ""));
        return new Share(host, name, false, single, page.url);
    }

    /**
     * 新分享页（2026-12 起）：密码框 + `$.ajax` 到 apifile2.woozooo.com/ajaxfolder.php。
     *
     * 这个接口带 pwd 直接回 <code>{"zt":1,"text":[…]}</code>，也就是文件列表本身，
     * 不再需要老的 filemoreajax 那一跳。解析不到返回 null，交给单文件分支。
     */
    private Share shareByPassword(String html, String pageUrl, String pwd) throws IOException {
        Matcher call = P_AJAX_FOLDER.matcher(html);
        if (!call.find()) {
            return null;
        }
        String ajaxUrl = call.group(1);
        Map<String, String> form = parseAjaxPairs(call.group(2), html);
        if (!form.containsKey("fid")) {
            return null;
        }
        form.put("pwd", pwd == null ? "" : pwd);
        // 参数块里 pg 引用的是 pgs 变量，老解析器取不到值，这里兜底代入页码
        if (!form.containsKey("pg") || form.get("pg").isEmpty()) {
            Matcher pgs = P_PGS.matcher(html);
            form.put("pg", pgs.find() ? pgs.group(1) : "1");
        }
        if (!form.containsKey("rep")) {
            form.put("rep", "0");
        }
        FormBody.Builder body = new FormBody.Builder();
        for (Map.Entry<String, String> e : form.entrySet()) {
            body.add(e.getKey(), e.getValue());
        }
        Page result = post(ajaxUrl, body.build(), pageUrl);
        if (!result.body.trim().startsWith("{")) {
            return null;
        }
        List<Item> items = parseFolderJson(result.body);
        return new Share(shareHostOf(pageUrl), parseTitle(html), true, items, null);
    }

    /** 把 `data : { 'lx':2, 'puid':varName, … }` 展开成表单，变量按页面里 var 定义代入。 */
    private static Map<String, String> parseAjaxPairs(String block, String html) {
        Map<String, String> vars = new LinkedHashMap<>();
        Matcher var = P_VAR.matcher(html);
        while (var.find()) {
            vars.put(var.group(1), var.group(2));
        }
        Map<String, String> form = new LinkedHashMap<>();
        Matcher pair = P_PAIR.matcher(block);
        while (pair.find()) {
            String key = pair.group(1);
            String value;
            if (pair.group(2) != null) {
                value = pair.group(2);
            } else if (pair.group(3) != null) {
                value = pair.group(3);
            } else {
                String ref = vars.get(pair.group(4));
                value = ref == null ? "" : ref;
            }
            if (!value.isEmpty()) {
                form.put(key, value);
            }
        }
        return form;
    }

    private static String shareHostOf(String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        return parsed == null ? "" : parsed.host();
    }

    /**
     * 取某个文件的下载直链。
     *
     * @param share openShare 的结果
     * @param item  要下载的文件
     * @param pwd   分享密码，留空表示没有密码
     */
    public String directLink(Share share, Item item, String pwd) throws IOException {
        String page = rawDirectLink(share, item, pwd);
        // 2026-12 起，直链只是下载域上的一张中转页：
        // 过 acw 挑战后 302 到 CDN 真包，读 Location 就是直链（别跟随）
        try {
            String real = resolveDownload(page);
            if (!TextUtils.isEmpty(real)) {
                return real;
            }
        } catch (IOException ignored) {
            // 走不通再退到旧的两条路
        }
        try {
            String real = hopAjaxPage(page);
            if (!TextUtils.isEmpty(real)) {
                return real;
            }
        } catch (IOException ignored) {
            // 中转页解不动就退回原地址，交给上层按网页报错
        }
        return page;
    }

    /**
     * 下载域中转页 → CDN 真直链。
     *
     * 顺序照蓝奏网页的真实行为：
     * 1) 先认一个 down_ip=1 的域 cookie（下载域据此判断是不是“浏览器来的”）；
     * 2) GET /file/?token，遇 arg1 挑战就解出 acw_sc__v2 再请一次；
     * 3) 此时正常会 302 到 CDN，<b>Location 就是直链</b>；
     * 4) 个别出口仍回「系统发现您的网络异常，需要验证后下载文件」页，页面里有
     *    file / sign / el，等约 2.2 秒后 POST /file/ajax.php 换直链
     *    （立刻 POST 一定回 zt=1 + url=?SignError）。
     */
    private String resolveDownload(String downUrl) throws IOException {
        HttpUrl parsed = HttpUrl.parse(downUrl);
        if (parsed == null) {
            return null;
        }
        String host = parsed.host();
        String parent = parentDomain(host);
        cookies.put(new Cookie.Builder().name("down_ip").value("1")
                .hostOnlyDomain(host).path("/").build());
        if (!TextUtils.isEmpty(parent)) {
            cookies.put(new Cookie.Builder().name("down_ip").value("1")
                    .domain(parent).path("/").build());
        }
        String referer = "https://developer2.lanrar.com";
        Trace.add("下载域 " + host + "（父域 " + parent + "）");
        for (int attempt = 0; attempt < 3; attempt++) {
            Request request = new Request.Builder()
                    .url(downUrl)
                    .header("User-Agent", UA)
                    .header("Accept", NAV_ACCEPT)
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    .header("Cache-Control", "max-age=0")
                    .header("Upgrade-Insecure-Requests", "1")
                    .header("Sec-Fetch-Dest", "document")
                    .header("Sec-Fetch-Mode", "navigate")
                    .header("Sec-Fetch-Site", "cross-site")
                    .header("Sec-Fetch-User", "?1")
                    .header("Referer", referer)
                    .build();
            Response response;
            try {
                response = navClient.newCall(request).execute();
            } catch (IOException e) {
                return null;
            }
            try {
                String location = response.header("Location");
                Trace.add("GET " + head(downUrl) + " → " + response.code()
                        + " " + (response.body() == null ? "-" : String.valueOf(response.body().contentType()))
                        + (TextUtils.isEmpty(location) ? "" : " → " + head(location)));
                if (!TextUtils.isEmpty(location)) {
                    String full = location.startsWith("http") ? location
                            : location.startsWith("//") ? "https:" + location
                            : parsed.scheme() + "://" + host + (location.startsWith("/") ? location : "/" + location);
                    if (full.contains("SignError") || full.contains(".plist")
                            || full.contains("itms-services")) {
                        return null;
                    }
                    return full;
                }
                String body = bodyString(response);
                Matcher arg = P_ARG.matcher(body);
                if (arg.find()) {
                    // 下载域同样会先给一张 arg1 挑战页
                    Trace.add("  遇到 acw 挑战，解算后重试");
                    cookies.put(new Cookie.Builder().name("acw_sc__v2")
                            .value(solveChallenge(arg.group(1)))
                            .hostOnlyDomain(host).path("/").build());
                    continue;
                }
                if (body.contains("down_r") && body.contains("ajax.php")) {
                    String real = verifyDownloadPage(downUrl, body, referer);
                    if (!TextUtils.isEmpty(real)) {
                        return real;
                    }
                    continue;
                }
                return null;
            } finally {
                response.close();
            }
        }
        return null;
    }

    /** 验证页（file/sign/el）→ 直链；延迟 2.2 秒再 POST，太早必 SignError。 */
    private String verifyDownloadPage(String downUrl, String html, String referer)
            throws IOException {
        Matcher file = P_FIELD_FILE.matcher(html);
        Matcher sign = P_FIELD_SIGN.matcher(html);
        if (!file.find() || !sign.find()) {
            return null;
        }
        try {
            Thread.sleep(2200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        String origin = originOf(downUrl);
        Page reply = post(origin + "/file/ajax.php", new FormBody.Builder()
                .add("file", file.group(1))
                .add("el", "2")
                .add("sign", sign.group(1))
                .build(), downUrl);
        String body = reply.body.trim();
        Trace.add("  验证页 POST file/ajax.php → " + head(body));
        if (!body.startsWith("{")) {
            return null;
        }
        try {
            JSONObject json = new JSONObject(body);
            if (json.optInt("zt", 0) != 1) {
                return null;
            }
            String url = json.optString("url", "");
            if (TextUtils.isEmpty(url) || url.contains("SignError") || url.contains("/file/?")) {
                return null;
            }
            if (url.startsWith("//")) {
                return "https:" + url;
            }
            if (!url.startsWith("http")) {
                return url.startsWith("/") ? origin + url : origin + "/" + url;
            }
            return url;
        } catch (Exception e) {
            return null;
        }
    }

    /** slssctm.dmpdmp.com → dmpdmp.com：down_ip 要同时挂到父域上。 */
    private static String parentDomain(String host) {
        if (TextUtils.isEmpty(host) || host.matches("^[\\d.]+$")) {
            return "";
        }
        String[] parts = host.split("\\.");
        if (parts.length < 2) {
            return "";
        }
        return parts[parts.length - 2] + "." + parts[parts.length - 1];
    }

    /**
     * 中转页 → 真下载地址：页面把参数藏在 `$.ajax({data:{'file':…,'el':…,'sign':…}})`
     * 里，POST 同目录下的 ajax.php，回 {zt:'1', url:'…'}。
     */
    private String hopAjaxPage(String pageUrl) throws IOException {
        Page page = load(pageUrl);
        if (page.body.contains("需要验证后下载文件") || page.body.contains("网络异常")) {
            // 蓝奏对部分 IP 段直接上人机验证：页面里只有“验证并下载”，ajax.php 回“验证码错误”，
            // 这条路没法用代码走通，只能让用户拿浏览器自己过验证
            throw new IOException("蓝奏要求人工验证（系统判定网络异常），请在浏览器里打开分享页下载");
        }
        if (!page.body.contains("ajax.php") || !page.body.contains("'sign'")) {
            return null;
        }
        String el = "3";
        Matcher elMatcher = P_FIELD_EL.matcher(page.body);
        if (elMatcher.find()) {
            el = elMatcher.group(1);
        }
        Matcher block = P_DATA_BLOCK.matcher(page.body);
        while (block.find()) {
            String inner = block.group(1);
            Matcher f = P_FIELD_FILE.matcher(inner);
            Matcher g = P_FIELD_SIGN.matcher(inner);
            if (!f.find() || !g.find()) {
                continue;
            }
            String file = f.group(1);
            String sign = g.group(1);
            for (String api : new String[]{
                    "https://" + page.host() + "/file/ajax.php",
                    "https://" + page.host() + "/ajax.php"}) {
                String url = postAjax(api, file, el, sign, pageUrl);
                if (url != null) {
                    return url;
                }
            }
        }
        return null;
    }

    private String postAjax(String api, String file, String el, String sign, String referer)
            throws IOException {
        Page reply = post(api, new FormBody.Builder()
                .add("file", file)
                .add("el", el)
                .add("sign", sign)
                .build(), referer);
        String body = reply.body.trim();
        if (!body.startsWith("{")) {
            return null;
        }
        try {
            JSONObject json = new JSONObject(body);
            if (!"1".equals(json.optString("zt", ""))) {
                return null;
            }
            String url = json.optString("url", "");
            if (TextUtils.isEmpty(url)) {
                return null;
            }
            if (url.startsWith("//")) {
                return "https:" + url;
            }
            if (!url.startsWith("http")) {
                return url.startsWith("/")
                        ? "https://" + reply.host() + url
                        : "https://" + reply.host() + "/" + url;
            }
            return url;
        } catch (Exception e) {
            return null;
        }
    }

    /** 原本的「拼出 dom/file/?token」逻辑，保留原名给上面调用。 */
    private String rawDirectLink(Share share, Item item, String pwd) throws IOException {
        String filePageUrl = share.filePageUrl;
        if (filePageUrl == null || filePageUrl.isEmpty()) {
            filePageUrl = "https://" + share.host + "/" + item.id;
        }
        Page filePage = load(filePageUrl);
        String host = filePage.host();

        Matcher iframe = P_IFRAME.matcher(filePage.body);
        if (iframe.find()) {
            // 新版：iframe 里带 wp_sign / ajaxdata，POST ajaxfiles.php
            Page inner = load("https://" + host + iframe.group(1), filePageUrl);
            String innerHost = inner.host();
            Matcher ajaxFiles = P_AJAXFILES.matcher(inner.body);
            Matcher wpSign = P_WP_SIGN.matcher(inner.body);
            Matcher ajaxData = P_AJAXDATA.matcher(inner.body);
            if (ajaxFiles.find() && wpSign.find() && ajaxData.find()) {
                String formId = ajaxFiles.group(1);
                String sign = wpSign.group(1);
                String key = ajaxData.group(1);
                String url = "https://" + innerHost + "/ajaxfiles.php?file=" + formId;
                // 帧页里 var kdns=1/0 决定 kd，websign 固定为 2（照蓝奏自家网页脚本传）
                String kd = "1";
                Matcher kdMatcher = Pattern.compile("var\\s+kdns\\s*=\\s*(\\d)").matcher(inner.body);
                if (kdMatcher.find()) {
                    kd = kdMatcher.group(1);
                }
                // 有提取码时必须带上 p，否则拿回来的令牌是“文件未授权”，
                // 只会在下载域回一个 HTML 提示页
                FormBody.Builder first = new FormBody.Builder()
                        .add("action", "downprocess")
                        .add("websignkey", key)
                        .add("signs", key)
                        .add("sign", sign)
                        .add("websign", "2")
                        .add("kd", kd)
                        .add("ves", "1");
                if (pwd != null && !pwd.isEmpty()) {
                    first.add("p", pwd);
                }
                String link = postForLink(url, first.build(), inner.url);
                if (link != null) {
                    return link;
                }
                if (pwd != null && !pwd.isEmpty()) {
                    link = postForLink(url, new FormBody.Builder()
                            .add("action", "downprocess")
                            .add("websignkey", key)
                            .add("signs", key)
                            .add("sign", sign)
                            .add("websign", "2")
                            .add("kd", kd)
                            .add("ves", "1")
                            .add("p", pwd)
                            .build(), inner.url);
                    if (link != null) {
                        return link;
                    }
                }
            }
        }

        // 老版：页面直接给 isngis 签名，POST ajaxm.php
        Matcher isngis = P_ISNGIS.matcher(filePage.body);
        Matcher ajaxFile = P_AJAXFILE.matcher(filePage.body);
        if (isngis.find() && ajaxFile.find()) {
            String url = "https://" + host + "/ajaxm.php?file=" + ajaxFile.group(1);
            String link = postForLink(url, new FormBody.Builder()
                    .add("action", "downprocess")
                    .add("sign", isngis.group(1))
                    .add("kd", "1")
                    .add("p", pwd == null ? "" : pwd)
                    .build(), filePage.url);
            if (link != null) {
                return link;
            }
        }

        throw new IOException("未能取到直链（页面结构可能又改版了）");
    }

    /** 只判断分享里有没有目标文件，并顺手给出它的列表信息（版本对比页用）。 */
    public Item find(Share share, String fileName) {
        return share.find(fileName);
    }

    // ------------------------------------------------------------------ 内部

    private static final class Page {
        final String url;
        final String body;

        Page(String url, String body) {
            this.url = url;
            this.body = body;
        }

        String host() {
            HttpUrl parsed = HttpUrl.parse(url);
            return parsed == null ? "" : parsed.host();
        }
    }

    private static String sharePath(String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) {
            return "";
        }
        List<String> segments = parsed.pathSegments();
        return segments.isEmpty() ? "" : segments.get(segments.size() - 1);
    }

    private Page load(String url) throws IOException {
        return load(url, null);
    }

    /** GET 页面，遇到 acw_sc__v2 挑战就解一次再重试。referer 为 null 时按自身域名补。 */
    private Page load(String url, String referer) throws IOException {
        String current = url;
        IOException last = null;
        for (int i = 0; i < 4; i++) {
            Request.Builder builder = new Request.Builder()
                    .url(current)
                    .header("User-Agent", UA)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "zh-CN,zh;q=0.9");
            if (referer != null && !referer.isEmpty()) {
                builder.header("Referer", referer);
            }
            Request request = builder.build();
            Response response = client.newCall(request).execute();
            try {
                String body = bodyString(response);
                String finalUrl = response.request().url().toString();
                Matcher arg = P_ARG.matcher(body);
                if (arg.find()) {
                    String host = response.request().url().host();
                    cookies.put(new Cookie.Builder()
                            .name("acw_sc__v2")
                            .value(solveChallenge(arg.group(1)))
                            .domain(host)
                            .path("/")
                            .build());
                    current = finalUrl;
                    continue;
                }
                return new Page(finalUrl, body);
            } catch (IOException e) {
                last = e;
            } finally {
                response.close();
            }
        }
        if (last != null) {
            throw last;
        }
        throw new IOException("页面一直要求人机校验，未能通过");
    }

    private Page post(String url, FormBody form, String referer) throws IOException {
        Request request = new Request.Builder()
                .url(url)
                .post(form)
                .header("User-Agent", UA)
                .header("Accept", "application/json, text/javascript, */*; q=0.01")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Origin", originOf(url))
                .header("Referer", referer == null ? originOf(url) + "/" : referer)
                .build();
        Response response = client.newCall(request).execute();
        try {
            return new Page(response.request().url().toString(), bodyString(response));
        } finally {
            response.close();
        }
    }

    /** POST 拿直链；zt!=1 时返回 null，把 info 里的原因留给上层报错。 */
    private String postForLink(String url, FormBody form, String referer) throws IOException {
        Page page = post(url, form, referer);
        String body = page.body.trim();
        if (!body.startsWith("{")) {
            throw new IOException("接口返回的不是 JSON：" + head(body));
        }
        JSONObject json;
        try {
            json = new JSONObject(body);
        } catch (Exception e) {
            throw new IOException("接口返回的 JSON 解析失败：" + head(body));
        }
        if (json.optInt("zt", 0) != 1) {
            String info = json.optString("info", "");
            throw new IOException(info.isEmpty() ? "接口拒绝（zt=0）" : info);
        }
        String dom = json.optString("dom", "");
        String path = json.optString("url", "");
        lastDom = dom;
        lastPath = path.startsWith("/") ? path : "/" + path;
        lastInf = json.optString("inf", "");
        if (dom.isEmpty() || path.isEmpty()) {
            throw new IOException("接口没有返回直链");
        }
        if (!path.startsWith("/")) {
            path = "/" + path;
        }
        return dom + "/file" + path;
    }

    private static String originOf(String url) {
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) {
            return "";
        }
        return parsed.scheme() + "://" + parsed.host();
    }

    private static String bodyString(Response response) throws IOException {
        ResponseBody body = response.body();
        if (body == null) {
            return "";
        }
        if (!response.isSuccessful()) {
            throw new IOException("HTTP " + response.code());
        }
        return body.string();
    }

    private static String head(String text) {
        String trimmed = text.replace('\n', ' ').trim();
        return trimmed.length() > 120 ? trimmed.substring(0, 120) : trimmed;
    }

    private static List<Item> parseFolderJson(String body) throws IOException {
        String text = body.trim();
        if (!text.startsWith("{")) {
            throw new IOException("文件列表不是 JSON：" + head(text));
        }
        JSONObject json;
        try {
            json = new JSONObject(text);
        } catch (Exception e) {
            throw new IOException("文件列表解析失败：" + head(text));
        }
        if (json.optInt("zt", 0) != 1) {
            String info = json.optString("info", "");
            throw new IOException(info.isEmpty() ? "读取文件列表失败" : info);
        }
        JSONArray array = json.optJSONArray("text");
        List<Item> items = new ArrayList<>();
        if (array == null) {
            return items;
        }
        for (int i = 0; i < array.length(); i++) {
            JSONObject node = array.optJSONObject(i);
            if (node == null) {
                continue;
            }
            String icon = node.optString("icon", "");
            boolean folder = "folder".equals(icon) || node.optInt("t", 0) == 1 || node.has("folder_id");
            items.add(new Item(node.optString("name_all", node.optString("name", "")),
                    node.optString("size", ""), node.optString("time", ""), folder,
                    node.optString("id", "")));
        }
        return items;
    }

    /** 从文件夹页的 $.ajax({ data : { ... } }) 里抠出参数，t / k 是变量引用，要回查 var 赋值。 */
    private static Map<String, String> parseAjaxForm(String html) {
        Map<String, String> vars = new LinkedHashMap<>();
        Matcher var = P_VAR.matcher(html);
        while (var.find()) {
            vars.put(var.group(1), var.group(2));
        }
        Map<String, String> form = new LinkedHashMap<>();
        Matcher block = P_AJAX_BLOCK.matcher(html);
        if (!block.find()) {
            return form;
        }
        Matcher pair = P_PAIR.matcher(block.group(1));
        while (pair.find()) {
            String key = pair.group(1);
            String value;
            if (pair.group(2) != null) {
                value = pair.group(2);
            } else if (pair.group(3) != null) {
                value = pair.group(3);
            } else {
                String ref = vars.get(pair.group(4));
                value = ref == null ? "" : ref;
            }
            if (value.isEmpty()) {
                continue;
            }
            form.put(key, value);
        }
        return form;
    }

    private static String parseTitle(String html) {
        Matcher m = P_NAME_VAR.matcher(html);
        if (m.find()) {
            return m.group(1);
        }
        return "";
    }

    /** acw_sc__v2 求解，算法见 {@link AcwSolver}。 */
    static String solveChallenge(String arg1) {
        return AcwSolver.solve(arg1);
    }

    /** 极简 CookieJar：蓝奏只需要保住 acw_sc__v2 和 phpsessid 一类的会话 cookie。 */
    private static final class MemoryCookies implements CookieJar {
        private final Map<String, Cookie> store = new LinkedHashMap<>();

        @Override
        public synchronized void saveFromResponse(HttpUrl url, List<Cookie> cookies) {
            for (Cookie cookie : cookies) {
                store.put(cookie.name() + "@" + cookie.domain(), cookie);
            }
        }

        @Override
        public synchronized List<Cookie> loadForRequest(HttpUrl url) {
            List<Cookie> result = new ArrayList<>();
            for (Cookie cookie : store.values()) {
                if (cookie.matches(url)) {
                    result.add(cookie);
                }
            }
            return result;
        }

        synchronized java.util.List<Cookie> all() {
            return new ArrayList<>(store.values());
        }

        synchronized void put(Cookie cookie) {
            store.put(cookie.name() + "@" + cookie.domain(), cookie);
        }
    }
}