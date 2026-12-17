package com.lyl.nojump.core;

/**
 * 记住「最近一次是谁要在微信里打开小程序」。
 *
 * 外部 App 唤起小程序时，微信会先起 AppBrandProcessProxyUI，再起 AppBrandUI*。
 * 这两跳的调用方都是 com.tencent.mm，照直写弹框就成了「微信 想打开 微信」，
 * 用户根本判断不了该不该拦。这里留一份真实发起方，弹框和「记住选择」都用它。
 *
 * 用 nanoTime 而不是 SystemClock：判定逻辑要能在 JVM 单测里跑。
 */
public final class AppBrandWatch {

    /** 10 秒。实测「外部跳微信」到「微信起代理页」间隔 268ms，留足两个数量级余量 */
    private static final long WINDOW_MS = 10000L;

    /**
     * 「外部应用只起了微信主界面」这类弱信号的窗口。
     *
     * 微信 OpenSDK 唤起小程序时，外层那一跳只是 {@code com.tencent.mm.ui.LauncherUI}，
     * Intent 上既没有 weixin:// 链接也没有小程序类名（参数全在 extras 里），从判据上
     * 认不出它和小程序有关；但微信随后从自己的进程里起 WXBizEntryActivity /
     * AppBrandLaunchProxyUI，那几跳才是真信号（实测间隔 ~0.3s）。所以外层照记，
     * 但只留一个短窗口 —— 应用只是「打开微信」「微信登录」「分享到微信」时窗口很快过期，
     * 不会把十几秒后用户自己在微信里点的小程序算到它头上。
     */
    private static final long WEAK_WINDOW_MS = 2500L;

    /**
     * 「刚问过」的判定窗口。
     *
     * 外部唤起小程序时会同时冒出两条请求：外层的「酷狗 → 微信」和微信自己的
     * 「微信 → 代理页」。两条都弹框，用户就得拒绝两次。外层那条先到（日志里相差
     * 50~80ms），所以内层到了一看窗口里有刚弹过的框，就直接按「还在等用户决定」
     * 处理，不再弹第二个。
     */
    private static final long ASK_WINDOW_MS = 4000L;

    /**
     * 「刚允许」的判定窗口。
     *
     * 用户点允许之后我们重放外层请求，微信随即发起自己的内部跳 —— 这一次属于同一个
     * 决定的后续动作，不该再问一遍。8 秒足够覆盖冷启动微信 + 起容器的时间。
     */
    private static final long ALLOW_WINDOW_MS = 8000L;

    /**
     * 增强模式下「同一个小程序打开」的去重窗口。
     *
     * 微信起容器时偶尔会连发两次 AppBrandUI 启动（容器已存在时先 bringToFront、
     * 再补一次真正的 start），照直问就是两个框。四秒之内只问一次，第二个按
     * 「还在等用户决定」挡掉；用户点允许后重放的是第一条，小程序照常打开。
     */
    private static final long INNER_ASK_WINDOW_MS = 4000L;

    private static volatile long ts;
    private static volatile String pkg;
    private static volatile long weakTs;
    private static volatile String weakPkg;
    private static volatile long askTs;
    private static volatile long innerTs;
    private static volatile long allowTs;
    private static volatile String allowPkg;

    private AppBrandWatch() {
    }

    /** 记下发起方。只认包名，uid: 开头的占位串没有展示价值 */
    public static void note(String caller) {
        if (caller == null || caller.isEmpty() || caller.startsWith("uid:")) {
            return;
        }
        pkg = caller;
        ts = now();
    }

    /**
     * 弱信号：外部应用只是起了微信主界面（微信 OpenSDK 的常见形态），没有小程序特征。
     *
     * 不覆盖 {@link #note} 记下的强信号；只有强信号不在窗口内时 {@link #recent()} 才看它。
     */
    public static void noteWeak(String caller) {
        if (caller == null || caller.isEmpty() || caller.startsWith("uid:")) {
            return;
        }
        weakPkg = caller;
        weakTs = now();
    }

    /** 窗口内的发起方；没有或过期返回 null */
    public static String recent() {
        long at = ts;
        if (at > 0 && pkg != null && now() - at <= WINDOW_MS) {
            return pkg;
        }
        long wat = weakTs;
        if (wat > 0 && weakPkg != null && now() - wat <= WEAK_WINDOW_MS) {
            return weakPkg;
        }
        return null;
    }

    /** 刚给用户弹过小程序确认框（还没做决定） */
    public static void noteAsk() {
        askTs = now();
    }

    /** 时间窗口内是否弹过 -- ms 传 0 表示用默认窗口 */
    public static boolean askedRecently(long ms) {
        long at = askTs;
        long win = ms > 0 ? ms : ASK_WINDOW_MS;
        return at > 0 && now() - at <= win;
    }

    /**
     * 增强模式下给「微信自己点小程序」弹过一次框。
     *
     * 和 {@link #noteAsk()} 分开记：那一个的含义是「有外部应用想进来」，会被
     * 「等用户决定」那条逻辑拿去挡内层请求。微信内部这一跳没有外部发起方，
     * 只能记在单独的槽里，否则下一次正常的小程序唤起会被误判成「外部正在问」。
     */
    public static void noteInnerAsk() {
        innerTs = now();
    }

    /** 增强模式下刚问过同一次小程序打开（窗口内不重复弹框） */
    public static boolean innerAskedRecently(long ms) {
        long at = innerTs;
        long win = ms > 0 ? ms : INNER_ASK_WINDOW_MS;
        return at > 0 && now() - at <= win;
    }

    /** 用户刚点了「允许」：重放之前打点，让后续同一链路的内部跳直接放行 */
    public static void noteAllow(String caller) {
        allowTs = now();
        allowPkg = caller;
    }

    public static boolean allowedRecently() {
        long at = allowTs;
        return at > 0 && now() - at <= ALLOW_WINDOW_MS;
    }

    /** 刚被允许的那个发起方。分身 / 系统选择器会把同一次启动重发一遍，caller 仍是它 */
    public static String allowedCaller() {
        return allowPkg;
    }

    public static void clear() {
        ts = 0L;
        pkg = null;
        weakTs = 0L;
        weakPkg = null;
        askTs = 0L;
        innerTs = 0L;
        allowTs = 0L;
        allowPkg = null;
    }

    private static long now() {
        return System.nanoTime() / 1000000L;
    }
}
