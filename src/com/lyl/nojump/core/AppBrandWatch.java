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

    private static volatile long ts;
    private static volatile String pkg;

    private AppBrandWatch() {
    }

    /** 记下发起方。只认包名，uid: 开头的占位串没有展示价值 */
    public static void note(String caller) {
        if (caller == null || caller.isEmpty() || caller.startsWith("uid:")) {
            return;
        }
        pkg = caller;
        ts = System.nanoTime() / 1000000L;
    }

    /** 窗口内的发起方；没有或过期返回 null */
    public static String recent() {
        long now = System.nanoTime() / 1000000L;
        long at = ts;
        if (at <= 0 || now - at > WINDOW_MS) {
            return null;
        }
        return pkg;
    }

    public static void clear() {
        ts = 0L;
        pkg = null;
    }
}
