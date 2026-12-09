package com.lyl.nojump.data;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * 规则包的「赞」和「我装了」。
 *
 * <p><b>数字从哪来</b>：Action 每 3 小时把每个包的统计卡 Issue 上的 reaction 数一遍，
 * 写进 {@code rules/stats.json}（见 {@code scripts/stats.py}）。App 只读这个静态文件，
 * 和读清单走同一批下载源 —— 所以<b>不登录也能看到数字</b>，也不会碰 API 速率限制。
 *
 * <p><b>为什么用 reaction 当计数器</b>：GitHub 对同一个账号的同一种 reaction 天然去重，
 * 「一人一票」不用自己实现；也不需要另建数据库或服务器。
 *
 * <p><b>投票为什么要点按钮而不是自动上报</b>：reaction 是公开的，谁都能看到
 * 「某某账号装了这个包」。安装成功后自动上报等于替用户公开了他的使用记录，
 * 所以两次投票都必须由用户主动点。
 *
 * <p>本地记住「我投过」（{@link #liked}/{@link #installed}）只为把按钮显示成
 * 「已赞 / 已装」；数字以 stats.json 为准，本地只做「不低于我投完那一刻的回读值」，
 * 避免刚投完刷新一下数字又掉回去。
 */
public final class PackStats {

    /** 仓库里的统计文件；不在清单里，单独取 */
    public static final String STATS = "rules/stats.json";

    /** GitHub 的反应名：👍 和 👀 */
    static final String LIKE = "+1";
    static final String INSTALL = "eyes";

    /** 本地记录的键前缀（投过没有 + 投完回读到的数） */
    public static final String SP = "appjump_pack_stats";

    private static final int MAX_BYTES = 64 * 1024;
    private static final int CONNECT_MS = 12000;
    private static final int READ_MS = 20000;

    private static final String ISSUES =
            "https://api.github.com/repos/" + RulesRemote.repoSlug() + "/issues/";

    private PackStats() {
    }

    // ------------------------------------------------------------------
    // 读
    // ------------------------------------------------------------------

    /** 顺手取一份数字贴到清单上。取不到就什么都不改 —— 列表照常能用，只是没有数字。 */
    public static void attach(RulesRemote.Index idx) {
        if (idx == null || idx.base == null || idx.base.length() == 0) {
            return;
        }
        try {
            merge(idx, get(idx.base + STATS + "?t=" + (System.currentTimeMillis() / 1000L)));
        } catch (Throwable ignored) {
            // 仓库还没跑过汇总（404）、或这个源取不到：都不是错误，静默跳过
        }
    }

    /**
     * 把 stats.json 合并进清单。纯解析，不碰网络 —— 单测只测这一段。
     *
     * <p>只认 {@code packs[<id>].likes/installs/issue} 三个键；清单里没有的包、
     * 数字为负/不是数字的，一律按 0 处理，不让一个坏字段把整份清单弄崩。
     */
    public static void merge(RulesRemote.Index idx, String json) throws Exception {
        if (idx == null || json == null || json.length() == 0) {
            return;
        }
        JSONObject packs = new JSONObject(json).optJSONObject("packs");
        if (packs == null) {
            return;
        }
        for (int i = 0; i < idx.packs.size(); i++) {
            RulesRemote.Entry e = idx.packs.get(i);
            JSONObject o = packs.optJSONObject(e.id);
            if (o == null) {
                continue;
            }
            e.likes = Math.max(0, o.optInt("likes", 0));
            e.installs = Math.max(0, o.optInt("installs", 0));
            e.issue = Math.max(0, o.optInt("issue", 0));
        }
    }

    /** 本地投完那一刻回读到的数：只用来防止「刚赞完，刷新一下又变回旧值」。 */
    public static void applyLocal(Context c, RulesRemote.Index idx) {
        if (c == null || idx == null) {
            return;
        }
        SharedPreferences sp = sp(c);
        for (int i = 0; i < idx.packs.size(); i++) {
            RulesRemote.Entry e = idx.packs.get(i);
            e.likes = Math.max(e.likes, sp.getInt("like_n_" + e.id, 0));
            e.installs = Math.max(e.installs, sp.getInt("inst_n_" + e.id, 0));
        }
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(2500);
        c.setReadTimeout(3500);
        c.setInstanceFollowRedirects(true);
        c.setRequestMethod("GET");
        c.setRequestProperty("User-Agent", "NoJump-PackStats");
        try {
            if (c.getResponseCode() != 200) {
                throw new IllegalStateException("HTTP " + c.getResponseCode());
            }
            return read(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    // ------------------------------------------------------------------
    // 投
    // ------------------------------------------------------------------

    public static boolean liked(Context c, String id) {
        return sp(c).getBoolean("like_" + id, false);
    }

    public static boolean installed(Context c, String id) {
        return sp(c).getBoolean("inst_" + id, false);
    }

    /**
     * 给这个包投一票；已经投过就撤掉（同一个按钮来回切）。
     *
     * <p>投完立刻回读这张卡上的真实条数，写回 {@code e} 和本地缓存 ——
     * stats.json 要等下一次汇总（最多 3 小时），不回读的话人点完会以为没生效。
     */
    public static void vote(Context ctx, RulesRemote.Entry e, boolean install)
            throws RulesRemote.RemoteException {
        String token = GitHubAuth.token(ctx);
        if (token.length() == 0) {
            throw new RulesRemote.RemoteException("要先登录 GitHub 才能投票");
        }
        if (e == null || e.issue <= 0) {
            throw new RulesRemote.RemoteException("这个包还没有统计卡（等汇总跑一次再来）");
        }
        String content = install ? INSTALL : LIKE;
        boolean voted = install ? installed(ctx, e.id) : liked(ctx, e.id);
        SharedPreferences sp = sp(ctx);
        try {
            if (voted) {
                Integer rid = reactionId(token, e.issue, content, GitHubAuth.login(ctx));
                if (rid != null) {
                    send(token, "DELETE", ISSUES + e.issue + "/reactions/" + rid, null);
                }
                sp.edit().putBoolean((install ? "inst_" : "like_") + e.id, false).apply();
            } else {
                send(token, "POST", ISSUES + e.issue + "/reactions",
                        "{\"content\":\"" + content + "\"}");
                sp.edit().putBoolean((install ? "inst_" : "like_") + e.id, true).apply();
            }
            int[] now = counts(token, e.issue);
            e.likes = now[0];
            e.installs = now[1];
            sp.edit()
                    .putInt("like_n_" + e.id, now[0])
                    .putInt("inst_n_" + e.id, now[1])
                    .apply();
        } catch (RulesRemote.RemoteException re) {
            throw re;
        } catch (Throwable th) {
            throw new RulesRemote.RemoteException(errorText(th));
        }
    }

    /** 我在这张卡上的那种反应（撤销要用它的 id）。找不到（没投过/换了账号）返回 null。 */
    private static Integer reactionId(String token, int issue, String content, String me)
            throws Exception {
        String body = send(token, "GET", ISSUES + issue + "/reactions?per_page=100", null);
        JSONArray arr = new JSONArray(body);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null || !content.equals(o.optString("content", ""))) {
                continue;
            }
            JSONObject user = o.optJSONObject("user");
            String login = user == null ? "" : user.optString("login", "");
            if (me.length() == 0 || login.equalsIgnoreCase(me)) {
                return Integer.valueOf(o.optInt("id", 0));
            }
        }
        return null;
    }

    /** 一张卡上的 (赞, 装)。 */
    private static int[] counts(String token, int issue) throws Exception {
        String body = send(token, "GET", ISSUES + issue, null);
        JSONObject r = new JSONObject(body).optJSONObject("reactions");
        int like = r == null ? 0 : Math.max(0, r.optInt(LIKE, 0));
        int inst = r == null ? 0 : Math.max(0, r.optInt(INSTALL, 0));
        return new int[]{like, inst};
    }

    private static String send(String token, String method, String url, String body)
            throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(CONNECT_MS);
        c.setReadTimeout(READ_MS);
        c.setRequestMethod(method);
        c.setRequestProperty("Authorization", "Bearer " + token);
        c.setRequestProperty("Accept", "application/vnd.github+json");
        c.setRequestProperty("X-GitHub-Api-Version", "2022-11-28");
        c.setRequestProperty("User-Agent", "NoJump-PackStats");
        try {
            if (body != null) {
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                OutputStream os = c.getOutputStream();
                try {
                    os.write(body.getBytes("UTF-8"));
                } finally {
                    os.close();
                }
            }
            int code = c.getResponseCode();
            if (code == 204) {
                return "";
            }
            if (code != 200 && code != 201) {
                throw new IllegalStateException("HTTP " + code + " " + detail(c));
            }
            return read(c.getInputStream());
        } finally {
            c.disconnect();
        }
    }

    private static String detail(HttpURLConnection c) {
        try {
            InputStream es = c.getErrorStream();
            if (es == null) {
                return "";
            }
            String s = read(es);
            JSONObject o = new JSONObject(s);
            return o.optString("message", "");
        } catch (Throwable th) {
            return "";
        }
    }

    private static String errorText(Throwable th) {
        String m = th == null || th.getMessage() == null ? "" : th.getMessage();
        if (m.startsWith("HTTP 401")) {
            return "登录过期了，去登录页重新授权一次";
        }
        if (m.startsWith("HTTP 403")) {
            return "GitHub 暂时拒绝（多半是频率限制），过几分钟再试";
        }
        if (m.startsWith("HTTP 404")) {
            return "统计卡不在了（可能被删了），等汇总重建";
        }
        if (m.startsWith("HTTP ")) {
            return "GitHub 没接受：" + m;
        }
        return GitHubAuth.netErrorText(th);
    }

    private static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        try {
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                if (out.size() > MAX_BYTES) {
                    break;
                }
            }
        } finally {
            in.close();
        }
        return out.toString("UTF-8");
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(SP, 0);
    }
}
