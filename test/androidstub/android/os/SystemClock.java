package android.os;

/** 测试桩：uptimeMillis 用进程启动以来的毫秒数模拟，够 RuleStore 做节流判断 */
public final class SystemClock {
    private SystemClock() {
    }

    public static long uptimeMillis() {
        return System.nanoTime() / 1000000L;
    }

    public static long elapsedRealtime() {
        return uptimeMillis();
    }
}
