package com.lyl.nojump.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import org.json.JSONObject;

/**
 * 检查更新。
 *
 * 只做一件事：GET 一个静态 JSON，比 versionCode。没有后台常驻、没有轮询、没有上报，
 * 请求里不带任何设备信息 —— 加了 INTERNET 权限就得对得起它。
 *
 * 地址留在这里而不是塞进资源里：改一行重新编译即可，不用碰别的代码。
 * 三个地址**同时**拉，谁报的 versionCode 大用谁（见 {@link #pickBest}）。
 */
public final class UpdateChecker {

    /**
     * 更新清单地址，并行请求，取 versionCode 最大的那一份。
     *
     * 清单只在 Gitee 维护（发版时改这一个文件就够），下载地址仍然指回 GitHub /
     * 备用页，装机包不从这里走。GitHub raw 和 jsDelivr 留着纯粹是冗余：国内
     * raw.githubusercontent 经常被解析到 127.0.0.1、cdn.jsdelivr 的 TLS 会被重置，
     * 但它俩在别的网络下又可能是唯一能通的，所以三个都问，谁新听谁的。
     *
     * 以前是「谁先回来听谁的」，结果国内必然落到最快回来的那个：
     * 镜像只要比主源旧，新版本就被这条旧清单盖住，界面显示「已是最新」。
     */
    private static final String[] URLS = {
            "https://gitee.com/leyulvmax/appjump/raw/master/update.json",
            "https://raw.githubusercontent.com/leyulvmax/nojump/main/update.json",
            "https://cdn.jsdelivr.net/gh/leyulvmax/nojump@main/update.json",
    };

    /** 三个源并行，等这么久还没回来的就不再等了（单个请求自己 6s/8s 会超时） */
    private static final long TOTAL_WAIT_MS = 10000L;

    private static final String SP = "appjump_update";
    private static final String K_TS = "checked_at";
    private static final String K_CODE = "latest_code";
    private static final String K_NAME = "latest_name";
    private static final String K_URL = "latest_url";
    private static final String K_URL_ALT = "latest_url_alt";
    private static final String K_NOTE = "latest_note";

    /**
     * 清单只有几百字节，所以不做时间节流：每次打开 App 都查一次。
     * 结果要么进缓存，要么就是一次 1 KB 的 GET；同一时刻只允许一个请求在飞（见 running），
     * 反复切前后台也不会堆出一串请求。
     */

    /** 清单不可能这么大，超过就当服务器返回了别的东西 */
    private static final int MAX_BYTES = 64 * 1024;

    private static volatile boolean running = false;

    public interface Callback {
        void onResult(Result r);
    }

    public static final class Result {
        /** 请求本身成功（不代表有新版） */
        public boolean ok;
        public boolean hasUpdate;
        public int latestCode;
        public String latestName = "";
        public String url = "";
        /** 备用下载页（国内打不开 GitHub 时用），空表示没有 */
        public String urlAlt = "";
        public String note = "";
        public String error = "";

        static Result fail(String why) {
            Result r = new Result();
            r.ok = false;
            r.error = why;
            return r;
        }
    }

    private UpdateChecker() {
    }

    public static int myVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return (int) pi.getLongVersionCode();
        } catch (Throwable unused) {
            return 0;
        }
    }

    public static String myVersionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName == null ? "" : pi.versionName;
        } catch (Throwable unused) {
            return "";
        }
    }

    /** 上次检查的时间戳，0 表示从没查过 */
    public static long lastChecked(Context ctx) {
        try {
            return sp(ctx).getLong(K_TS, 0L);
        } catch (Throwable unused) {
            return 0L;
        }
    }

    /** 缓存里已知的最新版本号；没有缓存返回 0 */
    public static int cachedLatestCode(Context ctx) {
        try {
            return sp(ctx).getInt(K_CODE, 0);
        } catch (Throwable unused) {
            return 0;
        }
    }

    public static String cachedLatestName(Context ctx) {
        try {
            String s = sp(ctx).getString(K_NAME, "");
            return s == null ? "" : s;
        } catch (Throwable unused) {
            return "";
        }
    }

    public static String cachedUrl(Context ctx) {
        try {
            String s = sp(ctx).getString(K_URL, "");
            return s == null ? "" : s;
        } catch (Throwable unused) {
            return "";
        }
    }

    public static String cachedNote(Context ctx) {
        try {
            String s = sp(ctx).getString(K_NOTE, "");
            return s == null ? "" : s;
        } catch (Throwable unused) {
            return "";
        }
    }

    /** 备用下载页（Gitee），没配就是空串 */
    public static String cachedUrlAlt(Context ctx) {
        try {
            String s = sp(ctx).getString(K_URL_ALT, "");
            return s == null ? "" : s;
        } catch (Throwable unused) {
            return "";
        }
    }

    /** 缓存里是否已经有「比当前新」的版本 */
    public static boolean hasCachedUpdate(Context ctx) {
        int latest = cachedLatestCode(ctx);
        return latest > 0 && latest > myVersionCode(ctx);
    }

    /**
     * 每次打开 App 都查一次。不做时间节流，也不记「问过没有」——
     * 弹不弹由调用方决定，这里只管把最新结果拿回来。
     */
    public static void checkOnOpen(Context ctx, Callback cb) {
        check(ctx, cb);
    }

    public static void check(final Context ctx, final Callback cb) {
        if (running) {
            return;
        }
        running = true;
        final Context app = ctx.getApplicationContext() == null ? ctx : ctx.getApplicationContext();
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                Result r;
                try {
                    r = fetch(app);
                } catch (Throwable th) {
                    r = Result.fail(brief(th));
                } finally {
                    running = false;
                }
                if (r.ok) {
                    save(app, r);
                }
                if (cb != null) {
                    cb.onResult(r);
                }
            }
        }, "AppJumpUpdate");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * 三个源并行请求，全部回来（或等到 {@link #TOTAL_WAIT_MS}）后取版本号最大的那份。
     *
     * 并行是为了不让一个挂掉的源拖住整次检查：以前串行时，raw 被劫持到 127.0.0.1
     * 要白等一次连接，后面两个才开始；现在最慢的那个决定耗时，通常 0.3 秒内出结果。
     */
    private static Result fetch(final Context ctx) {
        final java.util.List<String> urls = new java.util.ArrayList<String>();
        for (String u : URLS) {
            if (!u.contains("CHANGE_ME")) {
                urls.add(u);
            }
        }
        if (urls.isEmpty()) {
            return Result.fail("未配置更新地址");
        }

        final java.util.List<Result> wins = new java.util.ArrayList<Result>();
        final java.util.List<String> errors = new java.util.ArrayList<String>();
        final Object lock = new Object();
        Thread[] threads = new Thread[urls.size()];
        for (int i = 0; i < threads.length; i++) {
            final String url = urls.get(i);
            threads[i] = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Result r = parse(ctx, get(url));
                        synchronized (lock) {
                            wins.add(r);
                        }
                    } catch (Throwable th) {
                        synchronized (lock) {
                            errors.add(brief(th));
                        }
                    }
                }
            }, "AppJumpUpdateFetch");
            // 界面随时可能被销毁，别让请求线程拖住进程
            threads[i].setDaemon(true);
            threads[i].start();
        }

        long deadline = System.currentTimeMillis() + TOTAL_WAIT_MS;
        for (Thread t : threads) {
            long left = deadline - System.currentTimeMillis();
            if (left <= 0) {
                break;
            }
            try {
                t.join(left);
            } catch (InterruptedException unused) {
                Thread.currentThread().interrupt();
                break;
            }
        }

        synchronized (lock) {
            Result best = pickBest(wins);
            if (best != null) {
                return best;
            }
            // 一个都没解析成功：把第一个错报出去，够用户判断是断网还是被拦
            return Result.fail(errors.isEmpty() ? "清单里没有版本号" : "所有更新源都失败 · " + errors.get(0));
        }
    }

    /**
     * 从成功解析的结果里挑 versionCode 最大的那份。
     *
     * 单独抽出来是为了能在 JVM 里直接测：这条选择逻辑一旦退回「谁先回来听谁的」，
     * 旧镜像就会把新版本盖住，而这种 bug 在真机上很难复现。
     *
     * @return 没有任何有效清单时返回 null（versionCode 为 0 视为无效，可能拿到的是错误页）
     */
    static Result pickBest(java.util.List<Result> wins) {
        Result best = null;
        for (Result r : wins) {
            if (r == null || r.latestCode <= 0) {
                continue;
            }
            if (best == null || r.latestCode > best.latestCode) {
                best = r;
            }
        }
        return best;
    }

    private static String get(String url) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(6000);
        c.setReadTimeout(8000);
        c.setInstanceFollowRedirects(true);
        c.setRequestMethod("GET");
        // 不带任何标识信息，只声明一个 UA 免得被 CDN 当爬虫挡掉
        c.setRequestProperty("User-Agent", "AppJump-UpdateCheck");
        try {
            int code = c.getResponseCode();
            if (code != 200) {
                throw new IllegalStateException("HTTP " + code);
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
                if (bos.size() > MAX_BYTES) {
                    throw new IllegalStateException("响应过大");
                }
            }
            in.close();
            return new String(bos.toByteArray(), "UTF-8");
        } finally {
            c.disconnect();
        }
    }

    private static Result parse(Context ctx, String text) throws Exception {
        JSONObject o = new JSONObject(text);
        Result r = new Result();
        r.ok = true;
        r.latestCode = o.optInt("versionCode", 0);
        r.latestName = o.optString("versionName", "");
        r.url = o.optString("url", "");
        r.urlAlt = o.optString("urlAlt", "");
        r.note = o.optString("note", "");
        r.hasUpdate = r.latestCode > 0 && r.latestCode > myVersionCode(ctx);
        return r;
    }

    private static void save(Context ctx, Result r) {
        try {
            sp(ctx).edit()
                    .putLong(K_TS, System.currentTimeMillis())
                    .putInt(K_CODE, r.latestCode)
                    .putString(K_NAME, r.latestName)
                    .putString(K_URL, r.url)
                    .putString(K_URL_ALT, r.urlAlt)
                    .putString(K_NOTE, r.note)
                    .apply();
        } catch (Throwable unused) {
        }
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences(SP, Context.MODE_PRIVATE);
    }

    private static String brief(Throwable th) {
        String m = th.getMessage();
        return m == null || m.isEmpty() ? th.getClass().getSimpleName() : m;
    }
}
