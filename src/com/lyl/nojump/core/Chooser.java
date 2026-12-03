package com.lyl.nojump.core;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 「选择器」中转的解包。
 *
 * 应用用一个隐式 Intent 跳转、而系统里有两个以上应用能接的时候，真正被启动的不是目标应用，
 * 而是 {@code com.android.intentresolver} 里的 ChooserActivity / ResolverActivity。
 * 这一层对规则是透明的：界面会显示「某应用 → IntentResolver」，规则也只能记到 intentresolver 头上，
 * 用户看到的是一次莫名其妙的中转，而真正被打开的应用根本没被问过。
 *
 * 这里的处理分两种：
 * 1. 只有一个候选应用：把外层换成那个应用的显式 Intent，规则照常按真实目标判断，
 *    用户点「确定」后直接进目标（等于把选择器这一步省掉，结果完全一样）；
 * 2. 多个候选：选择器本身就是「让用户挑一个」的界面，不再套一层我们的确认框 ——
 *    Engine 见到 resolver 目标直接放行，也不写记录（记录里 intentresolver 毫无意义）。
 */
public final class Chooser {

    /** 各版本系统里承担选择器角色的包 */
    private static final Set<String> RESOLVERS = new HashSet<String>();

    static {
        RESOLVERS.add("com.android.intentresolver");
        RESOLVERS.add("com.google.android.intentresolver");
        RESOLVERS.add("com.android.internal.app");
        RESOLVERS.add("com.android.intentresolver.chooser");
    }

    private Chooser() {
    }

    /**
     * 分享 Intent。
     *
     * 这一类带着 content:// 的 clipData / EXTRA_STREAM 和 GRANT_READ_URI_PERMISSION，
     * 授权是系统在「真正启动目标」时按 callingUid 现算的。任何重写（换组件、换 Intent 对象、
     * 改调用方身份）都可能让这次转授落空，目标于是打开了却读不到文件。
     * 所以只要看到它，就一律原样放行，不拦、不改道、不换 Intent。
     */
    public static boolean isShareIntent(Intent intent) {
        if (intent == null) {
            return false;
        }
        String strAction = intent.getAction();
        return Intent.ACTION_SEND.equals(strAction) || Intent.ACTION_SEND_MULTIPLE.equals(strAction);
    }

    public static boolean isResolverPkg(String str) {
        if (str == null) {
            return false;
        }
        return RESOLVERS.contains(str) || str.startsWith("com.android.intentresolver");
    }

    /**
     * 是不是「用户点开一个东西」的 Intent（链接、文件、图片…）。
     * 只有这一类才值得为「多候选」询问；分享面板（ACTION_SEND）本身就是用户在挑，
     * 再套一层我们的框纯属打扰。
     */
    public static boolean isViewIntent(Intent intent) {
        try {
            return intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                    && (intent.getData() != null || intent.getType() != null);
        } catch (Throwable unused) {
            return false;
        }
    }

    /** 候选缓存：多候选是常态（点任何一条链接都会走到），查一次 PM 就记住一小会儿 */
    private static final java.util.Map<String, String[]> CAND = new java.util.HashMap<String, String[]>();
    private static final java.util.Map<String, Long> CAND_TS = new java.util.HashMap<String, Long>();
    private static final long CAND_TTL_MS = 60000L;

    /**
     * 能接这个 Intent 的应用包名（去重、去掉自己和选择器）。
     *
     * 为什么需要它：{@code PackageManager.resolveActivity} 在「两个以上应用都能接、
     * 又没有默认」时返回 null —— 多个浏览器同时装着就是这么个情况。以前这个 null
     * 一路变成 {@code unresolved} 直接放行，「点链接跳浏览器」整类跳转既不弹框也不记录。
     *
     * @return 非 VIEW 类 Intent 返回 null（不查，省一次 PM 调用）
     */
    public static String[] candidates(Intent intent) {
        if (!isViewIntent(intent)) {
            return null;
        }
        String key;
        try {
            key = intent.getAction() + "|" + intent.getType() + "|"
                    + (intent.getData() == null ? "" : intent.getData().getScheme()) + "|"
                    + intent.getPackage();
        } catch (Throwable unused) {
            return null;
        }
        long now = System.currentTimeMillis();
        Long ts = CAND_TS.get(key);
        if (ts != null && now - ts.longValue() <= CAND_TTL_MS) {
            return CAND.get(key);
        }
        String[] result = null;
        try {
            if (PkgCache.isReady() || PkgCache.ensureInit()) {
                PackageManager pm = PkgCache.context().getPackageManager();
                List<ResolveInfo> list = pm == null ? null : pm.queryIntentActivities(intent, 0);
                if (list != null) {
                    Set<String> pkgs = new HashSet<String>();
                    for (ResolveInfo ri : list) {
                        if (ri == null || ri.activityInfo == null) {
                            continue;
                        }
                        String p = ri.activityInfo.packageName;
                        if (p == null || K.OWN.equals(p) || isResolverPkg(p)) {
                            continue;
                        }
                        pkgs.add(p);
                    }
                    result = pkgs.toArray(new String[0]);
                }
            }
        } catch (Throwable unused) {
        }
        if (CAND.size() > 64) {
            CAND.clear();
            CAND_TS.clear();
        }
        CAND.put(key, result);
        CAND_TS.put(key, Long.valueOf(now));
        return result;
    }

    /** 确认框里对「目标不确定」这一跳的称呼：按 scheme 猜一个人话 */
    public static String labelFor(Intent intent) {
        try {
            String scheme = intent.getData() == null ? null : intent.getData().getScheme();
            if (scheme != null) {
                if ("http".equals(scheme) || "https".equals(scheme)) {
                    return "浏览器";
                }
                if ("market".equals(scheme) || "appmarket".equals(scheme)) {
                    return "应用商店";
                }
            }
            if (intent.getType() != null && intent.getType().startsWith("image/")) {
                return "图片查看器";
            }
            if (intent.getType() != null && intent.getType().startsWith("video/")) {
                return "视频播放器";
            }
        } catch (Throwable unused) {
        }
        return "其他应用";
    }

    /** 这一跳是不是选择器 / 是走 createChooser 发出来的 */
    private static boolean looksLikeChooser(Intent intent) {
        try {
            if (Intent.ACTION_CHOOSER.equals(intent.getAction())) {
                return true;
            }
            ComponentName componentName = intent.getComponent();
            if (componentName == null) {
                return false;
            }
            String str = componentName.getClassName();
            return str != null && (str.endsWith("ChooserActivity") || str.endsWith("ResolverActivity"));
        } catch (Throwable unused) {
            return false;
        }
    }

    /**
     * 只有一个候选时，返回「直接打开那个应用」的显式 Intent；其余情况返回 null（保持原样）。
     *
     * @param outer 系统真正将要启动的那个 Intent（可能是选择器，也可能就是应用自己发的隐式 Intent）
     */
    public static Intent unwrap(Intent outer, int i) {
        try {
            if (outer == null) {
                return null;
            }
            // 分享一律不碰。
            // 分享的 URI 授权是挂在 Intent 的 clipData / EXTRA_STREAM 上的，由系统在真正
            // 启动目标的那一刻按 callingUid 转授。我们在这里换成一个新建的显式 Intent，
            // 哪怕字段复制全了，只要有一个没带上（clipData、grant flags、extras 里的
            // stream 列表），目标就会「打开了但读不到文件」—— 微信报「未获取到内容」、
            // QQ 分享窗口预览空白。这类请求原样交给系统，代价只是多一次选择器。
            if (isShareIntent(outer)) {
                return null;
            }
            String strTarget = outer.getComponent() != null
                    ? outer.getComponent().getPackageName() : outer.getPackage();
            if (strTarget == null) {
                strTarget = PkgCache.resolve(outer, i);
            }
            boolean zChooser = looksLikeChooser(outer);
            if (!zChooser && !isResolverPkg(strTarget)) {
                return null;
            }
            // createChooser 的真实目标在 EXTRA_INTENT 里；系统自己弹的选择器没有这一层，
            // 外层那个隐式 Intent 就是应用原本要发的东西。
            Intent intentInner = null;
            try {
                Object obj = outer.getParcelableExtra(Intent.EXTRA_INTENT);
                if (obj instanceof Intent) {
                    intentInner = (Intent) obj;
                }
            } catch (Throwable unused) {
            }
            if (intentInner != null && isShareIntent(intentInner)) {
                return null;
            }
            Intent intentProbe = intentInner != null ? intentInner : outer;
            if (intentProbe.getComponent() != null) {
                // 已经是显式 Intent，没有可解包的东西
                return null;
            }
            ResolveInfo resolveInfo = singleCandidate(intentProbe);
            if (resolveInfo == null) {
                return null;
            }
            Intent intentPicked = new Intent(intentProbe);
            intentPicked.setComponent(new ComponentName(resolveInfo.activityInfo.packageName, resolveInfo.activityInfo.name));
            // 外层的 flags / clipData 不能丢：分享文件时 URI 授权是挂在 clipData 上的
            intentPicked.setFlags(intentProbe.getFlags() | outer.getFlags());
            if (intentPicked.getClipData() == null && outer.getClipData() != null) {
                intentPicked.setClipData(outer.getClipData());
            }
            Diag.once("chooser unwrap -> " + resolveInfo.activityInfo.packageName);
            return intentPicked;
        } catch (Throwable unused) {
            return null;
        }
    }

    /** 候选应用恰好只有一个时返回它，否则 null（0 个或 2 个以上都不插手） */
    private static ResolveInfo singleCandidate(Intent intent) {
        if (!PkgCache.isReady() && !PkgCache.ensureInit()) {
            return null;
        }
        PackageManager pm;
        try {
            pm = PkgCache.context().getPackageManager();
        } catch (Throwable unused) {
            return null;
        }
        if (pm == null) {
            return null;
        }
        List<ResolveInfo> list;
        try {
            list = pm.queryIntentActivities(intent, 0);
        } catch (Throwable unused) {
            return null;
        }
        if (list == null || list.isEmpty()) {
            return null;
        }
        ResolveInfo resolveInfo = null;
        String strPkg = null;
        for (ResolveInfo resolveInfo2 : list) {
            if (resolveInfo2 == null || resolveInfo2.activityInfo == null) {
                continue;
            }
            String str = resolveInfo2.activityInfo.packageName;
            if (str == null || K.OWN.equals(str) || isResolverPkg(str)) {
                continue;
            }
            if (strPkg == null) {
                strPkg = str;
                resolveInfo = resolveInfo2;
            } else if (!strPkg.equals(str)) {
                // 有两个以上应用能接：这是真正的「选一个」，交给系统选择器
                return null;
            }
        }
        return resolveInfo;
    }
}
