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
 * 两个地址按顺序尝试，第一个是给国内网络准备的（raw.githubusercontent 经常连不上）。
 */
public final class UpdateChecker {

    /**
     * 更新清单地址，按顺序尝试，第一个成功就用它。
     *
     * 主源在 GitHub；国内直连 github 的两个域名经常连不上，所以后面跟了 jsDelivr
     * （它镜像 GitHub、国内一般能通），最后才是 Gitee 的旧地址兜底。
     * 三个地址放的是同一份 update.json，谁先回来听谁的。
     */
    private static final String[] URLS = {
            "https://raw.githubusercontent.com/leyulvmax/nojump/main/update.json",
            "https://cdn.jsdelivr.net/gh/leyulvmax/nojump@main/update.json",
            "https://gitee.com/leyulvmax/appjump/raw/master/update.json",
    };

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

    private static Result fetch(Context ctx) {
        String[] urls = URLS;
        boolean configured = false;
        for (String u : urls) {
            if (u.contains("CHANGE_ME")) {
                continue;
            }
            configured = true;
            try {
                return parse(ctx, get(u));
            } catch (Throwable th) {
                // 换下一个镜像；全都失败再把最后一个错误报出去
                if (u.equals(urls[urls.length - 1])) {
                    return Result.fail(brief(th));
                }
            }
        }
        return Result.fail(configured ? "网络不可用" : "未配置更新地址");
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
