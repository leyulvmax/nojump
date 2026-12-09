package com.lyl.nojump.data;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;

/**
 * GitHub 设备码授权（OAuth Device Flow）+ 用拿到的 token 直接建 Issue。
 *
 * <p><b>为什么是设备码，不是网页登录</b>：网页回调那套（authorization code）要求在应用里
 * 起一个浏览器、再配 redirect_uri 并从回调 URL 里捡 code —— 那还是「跳出去」。
 * 设备码是 GitHub 给命令行工具设计的那条：应用请求一个 8 位码 → 用户在自己已经登录着的
 * 浏览器里确认一次 → 应用轮询拿到 token。所以只有<b>第一次</b>要开浏览器，之后这个 token
 * 一直存在本机，「打包并提交」全程在应用内完成。
 *
 * <p><b>token 的代价得说清</b>：建 Issue 需要 {@code public_repo}，这是 GitHub 给出的
 * 最小权限，但它等于「能往你名下所有公开仓库写东西（issue/label/PR）」。所以 token 只存本机
 * prefs、不上传、不进日志，界面上留一个「退出登录」把它删掉。
 *
 * <p><b>client_id 是绕不过去的</b>：设备码第一步就要 OAuth App 的 client id，而且要在
 * App 设置里打开 Device Flow 开关，否则接口回 {@code device_flow_disabled}。client id 不是
 * 密钥（可以不保密），所以直接编进包里；没编时支持在界面上手填一次，存 prefs。
 */
public final class GitHubAuth {

    /** 编译进包的 client id。留空时界面上会要求手填（存 prefs）。 */
    public static final String CLIENT_ID = "";

    /** 建 Issue 的最小权限。没有「只给某一个仓库开 issue」这种更细的授权。 */
    public static final String SCOPE = "public_repo";

    /** 用户在浏览器里要打开的页面（要在上面输 8 位码）。 */
    public static final String VERIFY_PAGE = "https://github.com/login/device";

    /** 建 OAuth App 的页面（只有维护者需要，一次）。 */
    public static final String NEW_APP = "https://github.com/settings/applications/new";

    private static final String DEVICE_URL = "https://github.com/login/device/code";
    private static final String TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String API = "https://api.github.com";

    /**
     * 连 github.com 花多久算失败。
     *
     * <p>原来 8 秒 —— 国内移动网络下 TLS 握手 + 首次包经常就卡在这 8 秒的边缘，
     * 于是「时好时坏」：偶尔能拿到码，多数时候直接 timeout。放宽到 15 秒，
     * 代价只是真的断网时多等一会儿。
     */
    private static final int CONNECT_MS = 15000;
    private static final int READ_MS = 20000;

    public static final String SP = "appjump_github";
    public static final String K_TOKEN = "token";
    public static final String K_LOGIN = "login";
    public static final String K_CLIENT = "client_id";
    // 未完成的设备码流程：页面被关、进程被杀之后还能接着轮询，
    // 不能让人在浏览器里授权完了、回来却从零开始
    public static final String K_DCODE = "dev_code";
    public static final String K_DCID = "dev_client";
    public static final String K_DUSER = "dev_user_code";
    public static final String K_DUNTIL = "dev_until";
    public static final String K_DINTERVAL = "dev_interval";

    // 轮询状态，与 GitHub 的错误码一一对应，不要自己造词
    public static final String OK = "ok";
    public static final String PENDING = "authorization_pending";
    public static final String SLOW_DOWN = "slow_down";
    public static final String EXPIRED = "expired_token";
    public static final String DENIED = "access_denied";

    /** GitHub 单条 issue 正文上限 65536 字符，留一点余量。超了就走剪贴板那条老路。 */
    public static final int MAX_BODY = 60000;

    private GitHubAuth() {
    }

    // ------------------------------------------------------------------
    // 数据
    // ------------------------------------------------------------------

    /** 第一步的应答：8 位码 + 轮询要用的 device_code。 */
    public static final class Device {
        public String userCode = "";
        public String deviceCode = "";
        public String verifyUri = VERIFY_PAGE;
        public int interval = 5;
        public int expiresIn = 900;
    }

    /** 轮询结果：status 为 {@link #OK} 时 token 有效。 */
    public static final class Poll {
        public String status = "";
        public String token = "";
        public String error = "";
    }

    /** 存在本机的未完成设备码流程 */
    public static final class Pending {
        public String clientId = "";
        public String deviceCode = "";
        public String userCode = "";
        public int interval = 5;
        public long until;
    }

    /** 建好的 Issue。 */
    /**
     * Issue 正文第一行的标记，给仓库的 Action 认。
     *
     * <p>为什么不用标签：GitHub 只允许有 push 权限的人给 Issue 打标签，普通用户的
     * labels 参数会被静默丢弃 —— 靠标签触发的话，陌生人提交会「Issue 建成功、
     * 但 Action 压根不启动」。标记写在正文里，谁都能带上，也改不了别人的。
     */
    public static final String MARKER = "<!-- nojump-pack v1 -->";

    public static final class Issue {
        public int number;
        public String url = "";
    }

    // ------------------------------------------------------------------
    // 存储
    // ------------------------------------------------------------------

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, 0);
    }

    /** 编进包的优先；没编就用用户手填的。两者都没有返回空串。 */
    public static String clientId(Context c) {
        String baked = CLIENT_ID == null ? "" : CLIENT_ID.trim();
        if (baked.length() > 0) {
            return baked;
        }
        try {
            return sp(c).getString(K_CLIENT, "").trim();
        } catch (Throwable th) {
            return "";
        }
    }

    public static void setClientId(Context c, String id) {
        sp(c).edit().putString(K_CLIENT, id == null ? "" : id.trim()).apply();
    }

    public static String token(Context c) {
        try {
            return sp(c).getString(K_TOKEN, "");
        } catch (Throwable th) {
            return "";
        }
    }

    public static String login(Context c) {
        try {
            return sp(c).getString(K_LOGIN, "");
        } catch (Throwable th) {
            return "";
        }
    }

    public static boolean loggedIn(Context c) {
        return token(c).length() > 0;
    }

    public static void save(Context c, String token, String login) {
        sp(c).edit().putString(K_TOKEN, token == null ? "" : token)
                .putString(K_LOGIN, login == null ? "" : login).apply();
    }

    public static void savePending(Context c, String clientId, Device d) {
        long until = System.currentTimeMillis() + Math.max(60, d.expiresIn) * 1000L;
        sp(c).edit().putString(K_DCODE, d.deviceCode)
                .putString(K_DCID, clientId == null ? "" : clientId)
                .putString(K_DUSER, d.userCode)
                .putLong(K_DUNTIL, until)
                .putInt(K_DINTERVAL, d.interval).apply();
    }

    /** 还没过期的那次设备码流程；没有或已过期返回 null（过期的顺手清掉） */
    public static Pending pending(Context c) {
        try {
            SharedPreferences p = sp(c);
            String code = p.getString(K_DCODE, "");
            if (code == null || code.length() == 0) {
                return null;
            }
            long until = p.getLong(K_DUNTIL, 0L);
            if (until <= System.currentTimeMillis()) {
                clearPending(c);
                return null;
            }
            Pending d = new Pending();
            d.deviceCode = code;
            d.clientId = p.getString(K_DCID, "");
            d.userCode = p.getString(K_DUSER, "");
            d.interval = p.getInt(K_DINTERVAL, 5);
            d.until = until;
            return d;
        } catch (Throwable th) {
            return null;
        }
    }

    public static void clearPending(Context c) {
        sp(c).edit().remove(K_DCODE).remove(K_DCID).remove(K_DUSER)
                .remove(K_DUNTIL).remove(K_DINTERVAL).apply();
    }

    /** 登录状态变了要通知谁（规则中心的「GitHub 账号」那一行）。页面关掉时记得清空。 */
    private static volatile Runnable listener;

    public static void setListener(Runnable r) {
        listener = r;
    }

    static void notifyChanged() {
        if (listener == null) {
            return;
        }
        new Handler(Looper.getMainLooper()).post(new Runnable() {
            @Override
            public void run() {
                Runnable r = listener;
                if (r != null) {
                    r.run();
                }
            }
        });
    }

    /**
     * 回到前台时补一次轮询。
     *
     * <p>人去浏览器输码的那几分钟里，App 可能被系统收走（页面没了、甚至进程没了），
     * 原来跑在页面线程里的轮询就跟着消失 —— 回来一看永远「未登录」，其实授权早成功了。
     * 这里用存下来的 device_code 主动问一次 GitHub：成了就直接存 token。
     */
    public static void resumePending(final Context app, final boolean notify) {
        final Pending p = pending(app);
        if (p == null || p.deviceCode.length() == 0 || p.clientId.length() == 0) {
            return;
        }
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Poll r = poll(p.clientId, p.deviceCode);
                    if (OK.equals(r.status)) {
                        String login = whoami(r.token);
                        save(app, r.token, login);
                        clearPending(app);
                        if (notify) {
                            notifyChanged();
                        }
                    } else if (EXPIRED.equals(r.status) || DENIED.equals(r.status)) {
                        clearPending(app);
                    }
                } catch (Throwable th) {
                    // 网络不通就留着，下次回前台再试 —— 别把用户刚输过的授权弄丢
                }
            }
        }, "gh-resume").start();
    }

    /** 退出登录：把 token 从本机删干净。GitHub 那边的授权还在，要去网页撤销才算彻底。 */
    public static void clear(Context c) {
        sp(c).edit().remove(K_TOKEN).remove(K_LOGIN).apply();
    }

    // ------------------------------------------------------------------
    // 授权
    // ------------------------------------------------------------------

    /** 申请设备码。抛异常表示网络/配置问题（client_id 不合法会回 HTTP 404/400）。 */
    public static Device start(String clientId) throws Exception {
        String body = "client_id=" + enc(clientId) + "&scope=" + enc(SCOPE);
        String json = post(DEVICE_URL, body);
        Device d = parseDevice(json);
        if (d.deviceCode.length() == 0) {
            throw new IllegalStateException(d.userCode.length() == 0
                    ? "GitHub 没给设备码，检查 client id 是否正确" : d.userCode);
        }
        return d;
    }

    /** 轮询一次。状态是 {@link #PENDING} 就隔 interval 秒再调。 */
    public static Poll poll(String clientId, String deviceCode) throws Exception {
        String body = "client_id=" + enc(clientId)
                + "&device_code=" + enc(deviceCode)
                + "&grant_type=" + enc("urn:ietf:params:oauth:grant-type:device_code");
        return parseToken(post(TOKEN_URL, body));
    }

    /** 拿 token 换用户名，用来在界面上显示「已登录 @xxx」。失败不抛，返回空。 */
    public static String whoami(String token) {
        try {
            HttpURLConnection c = open(API + "/user", "GET", token, null);
            try {
                if (c.getResponseCode() != 200) {
                    return "";
                }
                return new JSONObject(read(c.getInputStream())).optString("login", "");
            } finally {
                c.disconnect();
            }
        } catch (Throwable th) {
            return "";
        }
    }

    /**
     * 用 token 建 Issue（带 rules-pack 标签，Action 看到标签才动手）。
     * 仓库那边的脚本只取正文里最后一个 ```json 块，所以包原样贴进去就行。
     */
    public static Issue createIssue(String token, String repo, String title, String body,
                                    String label) throws Exception {
        JSONObject o = new JSONObject();
        o.put("title", title);
        o.put("body", body);
        if (label != null && label.length() > 0) {
            JSONArray labels = new JSONArray();
            labels.put(label);
            o.put("labels", labels);
        }
        HttpURLConnection c = open(API + "/repos/" + repo + "/issues", "POST", token, o.toString());
        try {
            int code = c.getResponseCode();
            String text = code >= 200 && code < 300
                    ? read(c.getInputStream()) : err(c);
            if (code != 201 && code != 200) {
                throw new IllegalStateException(issueError(code, text));
            }
            JSONObject r = new JSONObject(text);
            Issue issue = new Issue();
            issue.number = r.optInt("number", 0);
            issue.url = r.optString("html_url", "");
            return issue;
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------------
    // 纯函数（单测直接打这些）
    // ------------------------------------------------------------------

    public static Device parseDevice(String json) {
        Device d = new Device();
        try {
            JSONObject o = new JSONObject(json);
            d.userCode = o.optString("user_code", "");
            d.deviceCode = o.optString("device_code", "");
            String uri = o.optString("verification_uri", "");
            if (uri.length() > 0) {
                d.verifyUri = uri;
            }
            d.interval = o.optInt("interval", 5);
            d.expiresIn = o.optInt("expires_in", 900);
            // GitHub 不返回 verification_uri_complete，8 位码只能让用户自己粘
            if (d.interval <= 0) {
                d.interval = 5;
            }
        } catch (Throwable th) {
            d.deviceCode = "";
        }
        return d;
    }

    public static Poll parseToken(String json) {
        Poll p = new Poll();
        try {
            JSONObject o = new JSONObject(json);
            String token = o.optString("access_token", "");
            if (token.length() > 0) {
                p.status = OK;
                p.token = token;
                return p;
            }
            p.status = o.optString("error", "");
            p.error = o.optString("error_description", "");
            if (p.status.length() == 0) {
                p.status = "unknown";
            }
        } catch (Throwable th) {
            p.status = "unknown";
            p.error = "响应解析失败";
        }
        return p;
    }

    /**
     * Issue 正文：一句人看的话 + 包本体。
     *
     * <p>包必须在最后的 ```json 块里 —— check_pack.py 取的是 {@code blocks[-1]}，
     * 前面再加别的代码块会把真正的包挤掉。
     */
    public static String issueBody(String packJson, String apps, int count) {
        StringBuilder sb = new StringBuilder();
        sb.append(MARKER).append("\n\n");
        sb.append("由 NoJump 规则中心提交。\n\n");
        sb.append("- 条数：").append(count).append('\n');
        if (apps != null && apps.length() > 0) {
            sb.append("- 作用于：").append(apps).append('\n');
        }
        sb.append("\n```json\n").append(packJson).append("\n```\n");
        return sb.toString();
    }

    /**
     * 网络异常翻成能看懂的话。
     *
     * <p>原来直接把 {@code failed to connect to github.com/57.155.223.240 (port 443) from
     * /10.163.232.103 (port 59158) after 8000ms} 摆在状态行上 —— 信息是对的，
     * 但没人能从里面读出「换 Wi-Fi 就好了」。
     */
    public static String netErrorText(Throwable th) {
        String m = th == null || th.getMessage() == null ? "" : th.getMessage();
        String low = m.toLowerCase();
        if (low.contains("timeout") || low.contains("timed out")
                || low.contains("failed to connect") || low.contains("connection")
                || low.contains("unreachable") || low.contains("refused")
                || low.contains("socket") || low.contains("host")) {
            return "连不上 github.com（超时或被网络挡住了）。换 Wi-Fi 或稍后再试。";
        }
        if (m.length() == 0) {
            return th == null ? "网络异常" : th.getClass().getSimpleName();
        }
        return m;
    }

    /** 状态码换成能看懂的话。422 一般是正文过长或标签不存在。 */
    public static String issueError(int code, String body) {
        String detail = "";
        try {
            detail = new JSONObject(body).optString("message", "");
        } catch (Throwable th) {
            detail = "";
        }
        if (code == 401) {
            return "登录已失效，重新登录一次";
        }
        if (code == 403) {
            return "被 GitHub 拒绝（可能是频率限制）";
        }
        if (code == 404) {
            return "仓库不可见或没有权限";
        }
        if (code == 422) {
            return "GitHub 不接受这次提交" + (detail.length() == 0 ? "" : "：" + detail)
                    + "（常见原因是正文太长）";
        }
        return "提交失败 HTTP " + code + (detail.length() == 0 ? "" : "：" + detail);
    }

    // ------------------------------------------------------------------
    // HTTP
    // ------------------------------------------------------------------

    private static String post(String url, String form) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(CONNECT_MS);
        c.setReadTimeout(READ_MS);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Accept", "application/json");
        c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded");
        c.setRequestProperty("User-Agent", "NoJump-RulesCenter");
        byte[] bytes = form.getBytes("UTF-8");
        c.setFixedLengthStreamingMode(bytes.length);
        OutputStream out = c.getOutputStream();
        try {
            out.write(bytes);
            out.flush();
        } finally {
            out.close();
        }
        try {
            int code = c.getResponseCode();
            String text = code >= 200 && code < 300 ? read(c.getInputStream()) : err(c);
            if (code != 200) {
                // 设备码接口对无效的 client id 回 404 {"error":"Not Found"}，
                // 直接把这串 JSON 摆给用户看毫无意义，翻译成人话
                if (code == 404) {
                    throw new IllegalStateException("client id 无效或已被删除（GitHub 返回 404）");
                }
                throw new IllegalStateException("HTTP " + code
                        + (text.length() == 0 ? "" : "：" + shorten(text)));
            }
            return text;
        } finally {
            c.disconnect();
        }
    }

    private static HttpURLConnection open(String url, String method, String token, String body)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(CONNECT_MS);
        c.setReadTimeout(25000);
        c.setRequestMethod(method);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", "NoJump-RulesCenter");
        if (token != null && token.length() > 0) {
            c.setRequestProperty("Authorization", "Bearer " + token);
        }
        if (body != null) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.getBytes("UTF-8");
            c.setFixedLengthStreamingMode(bytes.length);
            OutputStream out = c.getOutputStream();
            try {
                out.write(bytes);
                out.flush();
            } finally {
                out.close();
            }
        }
        return c;
    }

    private static String read(InputStream in) throws Exception {
        try {
            ByteArrayOutputStream bos = new ByteArrayOutputStream(4096);
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > 262144) {
                    throw new IllegalStateException("响应过大");
                }
            }
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            in.close();
        }
    }

    private static String err(HttpURLConnection c) {
        try {
            InputStream in = c.getErrorStream();
            return in == null ? "" : read(in).replace('\n', ' ');
        } catch (Throwable th) {
            return "";
        }
    }

    static String shorten(String text) {
        String s = text.replace('\n', ' ').trim();
        return s.length() <= 160 ? s : s.substring(0, 160) + "…";
    }

    private static String enc(String s) throws Exception {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }
}
