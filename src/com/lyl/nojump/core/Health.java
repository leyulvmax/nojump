package com.lyl.nojump.core;

/**
 * 模块运行状态分级。
 *
 * <p>为什么不能只用 {@link HookStatus}：心跳只回答「最近有没有写过时间戳」，
 * 于是四件完全不同的事在界面上坍成一句「模块已激活 / 未激活」：
 * <ol>
 *   <li>APK 装上了（App 自己就能知道）；</li>
 *   <li>LSPosed 把模块注入到 system_server 了（handleLoadPackage 进来了）；</li>
 *   <li>关键 Hook 真的挂到目标方法上了（install 没抛异常 ≠ 挂上了）；</li>
 *   <li>Hook 真的被调用过（有没有命中）。</li>
 * </ol>
 *
 * <p>这个类只保存事实，不做探测：谁装上了就由谁调 {@code mark*} 打点，
 * 热路径上只是几个 volatile 赋值，没有任何 I/O、没有反射扫描。
 * 状态在心跳线程里被读出来写进 Settings.System，App 侧免 root 读。
 */
public final class Health {

    /** 缺足够信息，不能报成正常 */
    public static final int UNKNOWN = 0;
    /** 核心 Hook 没挂上，或者已熔断 */
    public static final int DEAD = 1;
    /** 核心可用，辅助 Hook / 探测缺项 */
    public static final int PARTIAL = 2;
    public static final int OK = 3;

    public static final String[] NAMES = {"未知", "不可用", "部分可用", "正常"};

    /** 可选 Hook 的位图：核心不在里面 —— 核心缺失直接是 DEAD，不是「少一位」 */
    public static final int AUX_RESULT = 1;
    public static final int AUX_WAKEPATH = 1 << 1;
    public static final int AUX_SVC = 1 << 2;
    public static final int AUX_ALL = AUX_RESULT | AUX_WAKEPATH | AUX_SVC;

    /** 可选 Hook 的命中计数：下标 0/1/2 对应 result / wakepath / svc */
    private static final int[] AUX_HIT = new int[3];
    private static final long[] AUX_HIT_TS = new long[3];

    private static volatile boolean entered;
    private static volatile long enteredTs;
    private static volatile boolean assembled;
    private static volatile boolean coreOk;
    private static volatile int auxMask;
    /** 这家 ROM 本来就没有的可选 Hook（例如非澎湃没有 WakePathChecker），不算缺项 */
    private static volatile int auxNaMask;
    private static volatile String failStage = "";
    private static volatile String failErr = "";
    private static volatile long lastHitTs;
    private static volatile int hits;

    private Health() {
    }

    /** handleLoadPackage 进到了预期的 android/android 进程 */
    public static void markEntered() {
        enteredTs = System.currentTimeMillis();
        entered = true;
    }

    /** 装配流程走完（不论成败）；此前一律算「未知」 */
    public static void markAssembled() {
        assembled = true;
    }

    public static void markCoreOk() {
        coreOk = true;
        failStage = "";
        failErr = "";
    }

    public static void markCoreFail(String stage, Throwable th) {
        coreOk = false;
        failStage = stage == null ? "" : stage;
        failErr = th == null ? "" : Fault.brief(th);
    }

    /** 可选 Hook 装上了没有 */
    public static void markAux(int bit, boolean ok) {
        if (ok) {
            auxMask |= bit;
        } else {
            auxMask &= ~bit;
        }
    }

    /**
     * 这项在本 ROM 上不适用（类根本不存在，不是挂失败）。
     *
     * <p>以前非澎湃机型上 WakePathChecker 找不到，被记成「缺一项」，
     * 于是所有非 MIUI 设备的状态永远停在「部分可用」。这不是用户的错，也不该让他去查。
     */
    public static void markAuxNa(int bit) {
        auxNaMask |= bit;
        auxMask &= ~bit;
    }

    /** 可选 Hook 的命中打点：只是为了区分「挂上了」和「真的被调用过」 */
    public static void markAuxHit(int bit) {
        int i = index(bit);
        if (i < 0) {
            return;
        }
        AUX_HIT[i] = AUX_HIT[i] + 1;
        AUX_HIT_TS[i] = System.currentTimeMillis();
    }

    public static int auxHits(int bit) {
        int i = index(bit);
        return i < 0 ? 0 : AUX_HIT[i];
    }

    public static long auxHitTs(int bit) {
        int i = index(bit);
        return i < 0 ? 0L : AUX_HIT_TS[i];
    }

    private static int index(int bit) {
        if (bit == AUX_RESULT) {
            return 0;
        }
        if (bit == AUX_WAKEPATH) {
            return 1;
        }
        if (bit == AUX_SVC) {
            return 2;
        }
        return -1;
    }

    /** 每次命中都记时间；hits 由调用方给，避免这里再维护一个计数器 */
    public static void markHit(int totalHits) {
        hits = totalHits;
        lastHitTs = System.currentTimeMillis();
    }

    public static boolean entered() {
        return entered;
    }

    public static long enteredTs() {
        return enteredTs;
    }

    public static long lastHitTs() {
        return lastHitTs;
    }

    public static int hits() {
        return hits;
    }

    public static String failReason() {
        if (failStage.isEmpty()) {
            return failErr;
        }
        return failErr.isEmpty() ? failStage : failStage + " · " + failErr;
    }

    /** 分级。任何一项探测失败都不能让这个方法抛异常 —— 它被心跳线程调用 */
    public static int state() {
        try {
            if (!entered) {
                // 没注入进来：App 侧会显示「未激活」，但那是「没有信息」，不是「坏了」
                return UNKNOWN;
            }
            if (CircuitBreaker.isDisabled()) {
                return DEAD;
            }
            if (!assembled) {
                return UNKNOWN;
            }
            if (!coreOk) {
                return DEAD;
            }
            // 只把「装着装着缺了」算部分可用；本 ROM 没有的那项不参与
            int missing = AUX_ALL & ~auxMask & ~auxNaMask;
            return missing == 0 ? OK : PARTIAL;
        } catch (Throwable unused) {
            return UNKNOWN;
        }
    }

    public static String name(int state) {
        return state >= 0 && state < NAMES.length ? NAMES[state] : NAMES[UNKNOWN];
    }

    /**
     * 一行细节，随心跳写进 Settings.System。刻意压在一行里：
     * 界面上是「状态 + 展开详情」，不需要在这里排版。
     */
    public static String detail() {
        try {
            StringBuilder sb = new StringBuilder(160);
            sb.append(coreOk ? "核心 Hook 已装" : "核心 Hook 未装");
            if (!coreOk && !failStage.isEmpty()) {
                sb.append("（").append(failStage).append("）");
            }
            sb.append(" · 辅助 result=").append(bit(AUX_RESULT))
                    .append(" wakepath=").append(bit(AUX_WAKEPATH))
                    .append(" svc=").append(bit(AUX_SVC));
            if (auxNaMask != 0) {
                sb.append("（").append(naNames()).append(" 本机不适用）");
            }
            // 只有真的调用过才写，避免「一条都没发生」被读成「Hook 没生效」
            int auxSum = AUX_HIT[0] + AUX_HIT[1] + AUX_HIT[2];
            if (auxSum > 0) {
                sb.append(" · 辅助命中 r=").append(AUX_HIT[0])
                        .append(" s=").append(AUX_HIT[2])
                        .append(" w=").append(AUX_HIT[1]);
            }
            sb.append(" · 命中 ").append(hits).append(" 次");
            if (lastHitTs > 0) {
                sb.append("（最近 ").append(clock(lastHitTs)).append("）");
            }
            String compat = HookCompat.line();
            if (!compat.isEmpty()) {
                sb.append(" · 探测 ").append(compat);
            }
            sb.append(" · 熔断=").append(CircuitBreaker.isDisabled() ? "开" : "关");
            if (CircuitBreaker.isDisabled()) {
                sb.append("（连续 ").append(CircuitBreaker.badCount()).append(" 次装配中断）");
            }
            String f = Fault.summary();
            if (!f.isEmpty()) {
                sb.append(" · 异常 ").append(f);
            }
            return sb.toString();
        } catch (Throwable unused) {
            return "";
        }
    }

    private static int bit(int mask) {
        return (auxMask & mask) != 0 ? 1 : 0;
    }

    private static String naNames() {
        StringBuilder sb = new StringBuilder(24);
        if ((auxNaMask & AUX_RESULT) != 0) {
            sb.append(sb.length() == 0 ? "" : "/").append("result");
        }
        if ((auxNaMask & AUX_WAKEPATH) != 0) {
            sb.append(sb.length() == 0 ? "" : "/").append("wakepath");
        }
        if ((auxNaMask & AUX_SVC) != 0) {
            sb.append(sb.length() == 0 ? "" : "/").append("svc");
        }
        return sb.toString();
    }

    /** 只给诊断字符串用，异常时退回秒数，绝不因为格式化把心跳搞挂 */
    static String clock(long ts) {
        try {
            return new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date(ts));
        } catch (Throwable unused) {
            return String.valueOf(ts);
        }
    }

    /** 单测重置；运行期不用 */
    static void resetForTest() {
        entered = false;
        enteredTs = 0L;
        assembled = false;
        coreOk = false;
        auxMask = 0;
        auxNaMask = 0;
        failStage = "";
        failErr = "";
        lastHitTs = 0L;
        hits = 0;
        for (int i = 0; i < 3; i++) {
            AUX_HIT[i] = 0;
            AUX_HIT_TS[i] = 0L;
        }
    }
}
