package com.lyl.nojump.core;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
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

    /**
     * 候选缓存：多候选是常态（点任何一条链接都会走到），查一次 PM 就记住一小会儿。
     *
     * 访问者是 ActivityStarter 的 Binder 线程池，多个跳转可以同时在跑，
     * 所以这里必须是并发容器 —— 以前用 HashMap，并发 put 时既可能丢条目，
     * 也可能在 clear() 与 put() 交错时把整张表搞成不完整状态。
     *
     * 空结果（查询失败或 0 个候选）用 {@link #NONE} 占位：ConcurrentHashMap 不收 null 值。
     */
    private static final java.util.concurrent.ConcurrentHashMap<String, Slot> CAND =
            new java.util.concurrent.ConcurrentHashMap<String, Slot>();
    /** 单测钩子：JVM 里没有 PackageManager，按缓存键预置候选列表 */
    private static final java.util.concurrent.ConcurrentHashMap<String, String[]> TEST_CAND =
            new java.util.concurrent.ConcurrentHashMap<String, String[]>();

    /** 单测用：预置这个 Intent 的候选应用（空数组表示无候选） */
    public static void putCandidatesForTest(Intent intent, String... pkgs) {
        if (intent == null || pkgs == null) {
            return;
        }
        try {
            TEST_CAND.put(cacheKey(intent), pkgs);
        } catch (Throwable unused) {
        }
    }

    /** 单测用：清掉预置的候选，别留给下一个用例 */
    static void clearCandidatesForTest() {
        TEST_CAND.clear();
    }
    private static final String[] NONE = new String[0];
    private static final long CAND_TTL_MS = 60000L;
    private static final int CAND_MAX = 64;

    private static final class Slot {
        final String[] pkgs;
        final long ts;

        Slot(String[] strArr, long j) {
            this.pkgs = strArr;
            this.ts = j;
        }
    }

    /**
     * 缓存键：必须覆盖一切会改变 {@code queryIntentActivities} 结果的字段。
     *
     * 之前只用 scheme，于是 {@code https://a.com/x} 和 {@code https://b.com/y} 共用一条，
     * 而候选集实际上取决于完整 URI：App Links 按 host 验证、部分应用只注册特定 path，
     * 甚至同一 host 不同 path 在 intent-filter 里可以走不同应用。类型、包限制、显式组件、
     * categories 同理，任何一个进了查询条件就必须进 key。
     *
     * 不进 key 的两项，理由写在后面：
     * - launch flags：查询用的是 {@code queryIntentActivities(intent, 0)}，第二个参数是
     *   PackageManager 的 MATCH_* 标志位，和 Intent 上的启动 flag 不是一回事；
     * - userId：查询固定用 system_server 的 Context（用户 0），结果不随调用者用户变化；
     *   分身（XSpace user 999）里的应用与主用户同包名/组件，照常参与判定。
     */
    private static String cacheKey(Intent intent) {
        StringBuilder sb = new StringBuilder(128);
        sb.append(intent.getAction()).append('\u0001');
        // 完整 URI：scheme/authority/path/query 全都影响解析，不能只取 scheme
        sb.append(intent.getData() == null ? "" : intent.getData().toString()).append('\u0001');
        sb.append(intent.getType() == null ? "" : intent.getType()).append('\u0001');
        sb.append(intent.getPackage() == null ? "" : intent.getPackage()).append('\u0001');
        ComponentName componentName = intent.getComponent();
        sb.append(componentName == null ? "" : componentName.flattenToShortString()).append('\u0001');
        // categories 是集合，Set 的遍历顺序不保证稳定，排序后再拼，避免同一条请求算出两个 key
        java.util.Set<String> categories = intent.getCategories();
        if (categories != null && !categories.isEmpty()) {
            for (String str : new java.util.TreeSet<String>(categories)) {
                sb.append(str).append('\u0002');
            }
        }
        return sb.toString();
    }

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
            key = cacheKey(intent);
        } catch (Throwable unused) {
            return null;
        }
        String[] preset = TEST_CAND.get(key);
        if (preset != null) {
            return preset.length == 0 ? null : preset;
        }
        long now = System.currentTimeMillis();
        Slot hit = CAND.get(key);
        if (hit != null) {
            if (now - hit.ts <= CAND_TTL_MS) {
                return hit.pkgs == NONE ? null : hit.pkgs;
            }
            // 过期：只删自己读到的那一条，别把别人刚写进来的新值一起抹掉
            CAND.remove(key, hit);
        }
        String[] result = query(intent);
        prune(now);
        CAND.put(key, new Slot(result == null ? NONE : result, now));
        return result;
    }

    /** 真正查一次 PM。查询失败返回 null，和「0 个候选」在缓存里共用一个占位。 */
    private static String[] query(Intent intent) {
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
                    return pkgs.toArray(new String[0]);
                }
            }
        } catch (Throwable unused) {
        }
        return null;
    }

    /**
     * 容量控制：先清过期项；仍然超限就按时间戳淘汰较旧的一半。
     *
     * 保持原来的「上限 64」不变，但不再 {@code clear()} 整表 —— 并发下全清会让
     * 正在跑的那几次查询同时穿透到 PackageManager。
     */
    private static void prune(long now) {
        if (CAND.size() <= CAND_MAX) {
            return;
        }
        java.util.Iterator<java.util.Map.Entry<String, Slot>> it = CAND.entrySet().iterator();
        while (it.hasNext()) {
            if (now - it.next().getValue().ts > CAND_TTL_MS) {
                it.remove();
            }
        }
        if (CAND.size() <= CAND_MAX) {
            return;
        }
        java.util.List<java.util.Map.Entry<String, Slot>> all =
                new java.util.ArrayList<java.util.Map.Entry<String, Slot>>(CAND.entrySet());
        java.util.Collections.sort(all, new java.util.Comparator<java.util.Map.Entry<String, Slot>>() {
            @Override // java.util.Comparator
            public int compare(java.util.Map.Entry<String, Slot> a, java.util.Map.Entry<String, Slot> b) {
                return Long.compare(a.getValue().ts, b.getValue().ts);
            }
        });
        int drop = all.size() - CAND_MAX / 2;
        for (int i = 0; i < drop; i++) {
            java.util.Map.Entry<String, Slot> e = all.get(i);
            CAND.remove(e.getKey(), e.getValue());
        }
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

    /**
     * 系统默认浏览器（RoleManager ROLE_BROWSER 的持有者）。
     *
     * 多候选的 VIEW 询问要显示「实际会打开的应用」的图标和名字：没有默认包名可显示时，
     * 卡片只能画空白方块 + 泛称「浏览器」，而系统随后会按默认浏览器（如 Via）直接打开。
     *
     * 只在 system_server 侧（StarterHook）调用：App 进程调 RoleManager.getRoleHolders 会被
     * RoleService 以权限不足拒绝；在这里带系统上下文 + 清掉调用身份去查。
     */
    public static String defaultBrowserPkg() {
        try {
            if (!PkgCache.isReady() && !PkgCache.ensureInit()) {
                return null;
            }
            Context ctx = PkgCache.context();
            if (ctx == null) {
                return null;
            }
            Object rm = ctx.getSystemService(Context.ROLE_SERVICE);
            if (rm == null) {
                return null;
            }
            long tok = Binder.clearCallingIdentity();
            try {
                java.lang.reflect.Method m = rm.getClass().getMethod("getRoleHolders", String.class);
                Object o = m.invoke(rm, "android.app.role.BROWSER");
                if (o instanceof java.util.List && !((java.util.List<?>) o).isEmpty()) {
                    Object p = ((java.util.List<?>) o).get(0);
                    return p instanceof String ? (String) p : null;
                }
            } finally {
                Binder.restoreCallingIdentity(tok);
            }
        } catch (Throwable th) {
            Diag.once("defaultBrowserPkg err: " + th);
        }
        return null;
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
