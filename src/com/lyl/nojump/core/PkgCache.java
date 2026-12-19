package com.lyl.nojump.core;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 包信息缓存。
 *
 * 原版反射 IPackageManager 是为了支持多用户；现在仍统一用 system_server 的 PackageManager
 * 查主用户（user 0）的包表：分身（XSpace，userId=999）里的应用包名/组件与主用户一致，
 * 规则和判定都按包名/组件匹配，不需要按用户分别查；其它非主用户（企业资料等）在
 * StarterHook 里按 other-user 放行。
 */
public final class PkgCache {

    private static final long TTL_MS = 300000L;
    /** 解析失败（包不可见等）的负缓存，短一些，避免每次都去问 PM */
    private static final long NEG_TTL_MS = 60000L;

    private static Context ctx;
    private static PackageManager pm;
    private static ClassLoader sCl;
    private static long lastTryMs = 0L;

    private static final Map<String, AppInfo> APPS = new ConcurrentHashMap<String, AppInfo>();
    private static final Map<String, ResolveEntry> RESOLVES = new ConcurrentHashMap<String, ResolveEntry>();
    private static final Map<Integer, String[]> UID_PKGS = new ConcurrentHashMap<Integer, String[]>();

    public static final class AppInfo {
        public final String label;
        public final boolean system;
        public final int uid;

        AppInfo(int i, boolean z, String str) {
            this.uid = i;
            this.system = z;
            this.label = str;
        }
    }

    private static final class ResolveEntry {
        final String pkg;
        /** 解析出来的目标 Activity 全类名，可能为 null */
        final String act;
        final long ts;

        ResolveEntry(String str, String str2, long j) {
            this.pkg = str;
            this.act = str2;
            this.ts = j;
        }
    }

    private PkgCache() {
    }

    public static void setClassLoader(ClassLoader classLoader) {
        sCl = classLoader;
    }

    public static synchronized boolean init(ClassLoader classLoader) {
        if (pm != null) {
            return true;
        }
        if (classLoader != null) {
            sCl = classLoader;
        }
        lastTryMs = System.currentTimeMillis();
        try {
            Class<?> at = Class.forName("android.app.ActivityThread", false, sCl);
            Object thread = at.getMethod("currentActivityThread").invoke(null);
            ctx = (Context) at.getMethod("getSystemContext").invoke(thread);
            if (ctx != null) {
                pm = ctx.getPackageManager();
            }
            Diag.log("PkgCache init: pm=" + pm);
        } catch (Throwable th) {
            Diag.log("PkgCache init 失败: " + th);
        }
        return pm != null;
    }

    public static synchronized boolean ensureInit() {
        if (pm != null) {
            return true;
        }
        // 测试模式下不去反射 ActivityThread（JVM 里没有），调用方按「PM 不可用」处理
        if (testReady) {
            return false;
        }
        // 失败后别每次都重试，system_server 里查包很贵
        if (System.currentTimeMillis() - lastTryMs < 5000L) {
            return false;
        }
        return init(sCl);
    }

    public static boolean isReady() {
        return pm != null || testReady;
    }

    /** system_server 的 system context，给心跳 / Settings 写入用 */
    public static Context context() {
        if (ctx == null) {
            ensureInit();
        }
        return ctx;
    }

    public static void clear() {
        APPS.clear();
        RESOLVES.clear();
        UID_PKGS.clear();
    }

    // ------------------------------------------------------ 单测钩子（生产路径不使用）

    /**
     * 测试模式：不碰真的 PackageManager。
     *
     * <p>Engine 的判定链第一件事就是 {@link #isReady()}，JVM 里没有 PM，于是永远返回
     * "no-pm" —— 完整跳转流程在单测里一行都走不到。这里让测试能声明「PM 有这些包」，
     * 生产代码只要不调用这两个方法就完全不受影响。
     */
    private static volatile boolean testReady;

    /** 测试用：声明 PM 可用 */
    public static void setReadyForTest(boolean ready) {
        testReady = ready;
    }

    /** 测试用：预置一个包（uid / 是否系统应用），命中缓存后不会去问 PM */
    public static void putAppForTest(String pkg, int uid, boolean system) {
        if (pkg != null) {
            APPS.put(pkg, new AppInfo(uid, system, pkg));
        }
    }

    /** 测试用：清掉测试态，别把假包留给下一个用例 */
    public static void resetForTest() {
        testReady = false;
        APPS.clear();
        RESOLVES.clear();
        UID_PKGS.clear();
        Chooser.clearCandidatesForTest();
        homePkgReset();
    }

    /** 单测用：预置这个 Intent 的解析结果（JVM 里没有 PackageManager） */
    public static void putResolveForTest(Intent intent, String pkg, String act) {
        if (intent == null) {
            return;
        }
        try {
            RESOLVES.put(resolveKey(intent), new ResolveEntry(pkg, act, System.currentTimeMillis()));
        } catch (Throwable unused) {
        }
    }

    private static void homePkgReset() {
        Engine.resetHomeForTest();
    }

    public static AppInfo appInfo(String str, int i) {
        if (str == null) {
            return null;
        }
        AppInfo appInfo = APPS.get(str);
        if (appInfo != null) {
            return appInfo;
        }
        if (!ensureInit()) {
            return null;
        }
        try {
            ApplicationInfo applicationInfo = pm.getApplicationInfo(str, 0);
            boolean z = (applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                    || (applicationInfo.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
            String strValueOf;
            try {
                strValueOf = String.valueOf(pm.getApplicationLabel(applicationInfo));
            } catch (Throwable th) {
                strValueOf = str;
            }
            AppInfo appInfo2 = new AppInfo(applicationInfo.uid, z, strValueOf);
            APPS.put(str, appInfo2);
            return appInfo2;
        } catch (Throwable th2) {
            return null;
        }
    }

    public static String[] packagesForUid(int i) {
        String[] strArr = UID_PKGS.get(Integer.valueOf(i));
        if (strArr != null) {
            return strArr;
        }
        if (!ensureInit()) {
            return null;
        }
        try {
            String[] packagesForUid = pm.getPackagesForUid(i);
            if (packagesForUid != null) {
                UID_PKGS.put(Integer.valueOf(i), packagesForUid);
            }
            return packagesForUid;
        } catch (Throwable th) {
            return null;
        }
    }

    /** 一个 uid 只有一个包时直接用，省得每次取数组 */
    public static String packageOfUid(int i) {
        String[] strArr = packagesForUid(i);
        return (strArr == null || strArr.length == 0) ? null : strArr[0];
    }

    public static String resolve(Intent intent, int i) {
        if (intent == null) {
            return null;
        }
        if (intent.getPackage() != null) {
            return intent.getPackage();
        }
        if (intent.getComponent() != null) {
            return intent.getComponent().getPackageName();
        }
        ResolveEntry resolveEntry = resolveEntry(intent);
        return resolveEntry == null ? null : resolveEntry.pkg;
    }

    /**
     * 隐式 Intent 最终会落到哪个 Activity。
     * 链式启动里绝大多数跳转都不带 component（靠 action + package 让系统解析），
     * 不查这一步的话「只拦某个页面」就永远对不上。
     */
    public static String resolveAct(Intent intent) {
        if (intent == null) {
            return null;
        }
        if (intent.getComponent() != null) {
            return Rules.normalizeAct(intent.getComponent().getPackageName(), intent.getComponent().getClassName());
        }
        ResolveEntry resolveEntry = resolveEntry(intent);
        if (resolveEntry == null || resolveEntry.act == null) {
            return null;
        }
        return Rules.normalizeAct(resolveEntry.pkg, resolveEntry.act);
    }

    private static ResolveEntry resolveEntry(Intent intent) {
        String key = resolveKey(intent);
        long jCurrentTimeMillis = System.currentTimeMillis();
        ResolveEntry resolveEntry = RESOLVES.get(key);
        if (resolveEntry != null) {
            // 失败结果也缓存，但只缓存一小会儿：包可见性挡住的那次没必要每次都再去问 PM
            long ttl = resolveEntry.pkg == null ? NEG_TTL_MS : TTL_MS;
            if (jCurrentTimeMillis - resolveEntry.ts <= ttl) {
                return resolveEntry;
            }
            RESOLVES.remove(key);
        }
        if (!ensureInit()) {
            return null;
        }
        try {
            ResolveInfo resolveActivity = pm.resolveActivity(intent, 0);
            String str = null;
            String str2 = null;
            if (resolveActivity != null) {
                if (resolveActivity.activityInfo != null) {
                    str = resolveActivity.activityInfo.packageName;
                    str2 = resolveActivity.activityInfo.name;
                } else if (resolveActivity.serviceInfo != null) {
                    str = resolveActivity.serviceInfo.packageName;
                } else if (resolveActivity.providerInfo != null) {
                    str = resolveActivity.providerInfo.packageName;
                }
            }
            ResolveEntry resolveEntry2 = new ResolveEntry(str, str2, jCurrentTimeMillis);
            if (RESOLVES.size() > 512) {
                RESOLVES.clear();
            }
            RESOLVES.put(key, resolveEntry2);
            return resolveEntry2;
        } catch (Throwable th) {
            RESOLVES.put(key, new ResolveEntry(null, null, jCurrentTimeMillis));
            return null;
        }
    }

    /**
     * 缓存键：action | type | package | scheme://host。
     *
     * 不能把整个 data 拼进去 —— 微信里每次点开的网页 URL 都不一样，
     * 一个 key 只命中一次，等于没有缓存，于是每次跳转都要在 ActivityStarter
     * 持锁的线程上同步问一次 PackageManager，表现就是「有时候特别慢」。
     * 收敛到 host 之后，同一个网站/同一类 content 只解析一次。
     */
    private static String resolveKey(Intent intent) {
        String scheme = "";
        String head = "";
        try {
            Uri data = intent.getData();
            if (data != null) {
                scheme = data.getScheme() == null ? "" : data.getScheme();
                String host = data.getHost();
                if (host != null) {
                    head = host;
                } else {
                    String ssp = data.getSchemeSpecificPart();
                    if (ssp != null) {
                        // content://media/external/images/... 取前两段，够区分相册 / 下载目录
                        int seg = 0;
                        int cut = ssp.length();
                        for (int i = 0; i < ssp.length(); i++) {
                            if (ssp.charAt(i) == '/' && ++seg >= 2) {
                                cut = i;
                                break;
                            }
                        }
                        head = ssp.substring(0, Math.min(cut, 64));
                    }
                }
            }
        } catch (Throwable unused) {
        }
        String type = intent.getType();
        if (type != null && type.length() > 48) {
            type = type.substring(0, 48);
        }
        return String.valueOf(intent.getAction()) + "|" + type + "|"
                + (intent.getPackage() == null ? "" : intent.getPackage()) + "|" + scheme + "://" + head;
    }
}
