package com.lyl.nojump.core;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * 判定链上异常的归类、计数和限频记账。
 *
 * <p>为什么要它：以前 {@code decide()} 捕获异常后只有一句「安全放行」，
 * 外加一行 {@code LogSink.error} 打到 logcat。异常持续发生时，用户看到的仍是
 * 「模块正常工作、只是不拦了」，诊断页里也看不出「拦不住」和「没在拦」的区别。
 *
 * <p>这里只做记账，**不参与判定**：调用方仍然是拿到异常就安全放行，异常路径的
 * 决策结果与改造前逐字一致。记账本身也按 fail-open 写：它自己出错一律吞掉。
 *
 * <p>三条硬约束（都在 system_server 的 binder 线程上跑）：
 * <ol>
 *   <li>不清空、不覆盖上一次的信息 —— 「最近一次异常」是排障最需要的字段；</li>
 *   <li>同类异常 60 秒内只写一行，每累计 100 次补一行，避免刷屏；</li>
 *   <li>消息先脱敏再落盘：去掉换行和控制字符，URI 只留 scheme，防止把
 *       token / 订单号 / 页面参数写进诊断文件。</li>
 * </ol>
 */
public final class Fault {

    /** 判定主链异常（decideInner 及其分支） */
    public static final int DECIDE = 0;
    /** 辅助信息读取异常（PackageManager、解析、流程态） */
    public static final int AUX = 1;
    /** Hook 安装 / 回调异常 */
    public static final int HOOK = 2;
    /** 诊断自身写入异常 */
    public static final int DIAG = 3;
    /** 规则文件读写异常 */
    public static final int STORE = 4;

    public static final int KINDS = 5;

    private static final String[] NAMES = {"判定", "辅助信息", "Hook", "诊断", "规则"};

    /** 同一类异常两行诊断之间的最小间隔 */
    private static final long QUIET_MS = 60000L;
    /** 被限频压住的异常，每累计这么多次补一行「还在继续」 */
    private static final int EVERY = 100;
    /** 单条错误摘要的最大长度 */
    static final int MAX_MSG = 96;

    private static final class Slot {
        final AtomicInteger count = new AtomicInteger();
        volatile long lastTs;
        volatile long lastLogTs;
        volatile String stage = "";
        volatile String msg = "";
    }

    private static final Slot[] SLOTS = new Slot[KINDS];

    static {
        for (int i = 0; i < KINDS; i++) {
            SLOTS[i] = new Slot();
        }
    }

    /** 写诊断的出口；单测里换成内存收集器，免得跑测试时去动 /data/system */
    public interface Sink {
        void log(String s);
    }

    private static volatile Sink sink = new Sink() {
        @Override
        public void log(String s) {
            Diag.log(s);
        }
    };

    private Fault() {
    }

    public static void setSinkForTest(Sink s) {
        sink = s == null ? new Sink() {
            @Override
            public void log(String s) {
                Diag.log(s);
            }
        } : s;
    }

    public static void note(int kind, String stage, Throwable th) {
        noteAt(kind, stage, th, System.currentTimeMillis());
    }

    /**
     * 记账一次。返回「这一次是否真的落了一行诊断」——限频逻辑因此可以被单测直接验证，
     * 不用去猜 diag.txt 里有没有。
     */
    public static boolean noteAt(int kind, String stage, Throwable th, long now) {
        if (kind < 0 || kind >= KINDS) {
            return false;
        }
        Slot s = SLOTS[kind];
        int n = s.count.incrementAndGet();
        s.lastTs = now;
        s.stage = stage == null ? "" : stage;
        s.msg = brief(th);
        // 第一次必记；之后每 60 秒一行；被压住的期间每 100 次补一行
        if (n != 1 && now - s.lastLogTs < QUIET_MS && n % EVERY != 0) {
            return false;
        }
        s.lastLogTs = now;
        String line = "fault kind=" + NAMES[kind] + " stage=" + s.stage + " n=" + n + " err=" + s.msg;
        try {
            sink.log(line);
        } catch (Throwable unused) {
            // 诊断写不进去也不能反过来影响判定（fail-open）
        }
        return true;
    }

    public static int count(int kind) {
        return kind < 0 || kind >= KINDS ? 0 : SLOTS[kind].count.get();
    }

    public static long lastTs(int kind) {
        return kind < 0 || kind >= KINDS ? 0L : SLOTS[kind].lastTs;
    }

    public static String lastStage(int kind) {
        return kind < 0 || kind >= KINDS ? "" : SLOTS[kind].stage;
    }

    public static String lastMsg(int kind) {
        return kind < 0 || kind >= KINDS ? "" : SLOTS[kind].msg;
    }

    public static int total() {
        int n = 0;
        for (int i = 0; i < KINDS; i++) {
            n += SLOTS[i].count.get();
        }
        return n;
    }

    /** 一行摘要，给诊断页和心跳带出去；没有异常时返回空串 */
    public static String summary() {
        StringBuilder sb = new StringBuilder(64);
        for (int i = 0; i < KINDS; i++) {
            int n = SLOTS[i].count.get();
            if (n <= 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(NAMES[i]).append(' ').append(n).append(" 次");
        }
        return sb.toString();
    }

    /** 最近一条异常的完整描述（含类型和阶段），给诊断页展开用 */
    public static String latest() {
        int bestKind = -1;
        long bestTs = 0L;
        for (int i = 0; i < KINDS; i++) {
            long ts = SLOTS[i].lastTs;
            if (SLOTS[i].count.get() > 0 && ts >= bestTs) {
                bestTs = ts;
                bestKind = i;
            }
        }
        if (bestKind < 0) {
            return "";
        }
        return NAMES[bestKind] + " · " + SLOTS[bestKind].stage + " · " + SLOTS[bestKind].msg;
    }

    /** 「清空诊断」时一并归零：计数属于诊断数据，留着只会让用户误以为刚又出错了 */
    public static void reset() {
        for (int i = 0; i < KINDS; i++) {
            SLOTS[i].count.set(0);
            SLOTS[i].lastTs = 0L;
            SLOTS[i].lastLogTs = 0L;
            SLOTS[i].stage = "";
            SLOTS[i].msg = "";
        }
    }

    /** 异常摘要：类型 + 脱敏后的消息 */
    static String brief(Throwable th) {
        if (th == null) {
            // 装配类问题经常是「只有结论、没有异常对象」（探测说字段缺了、install 却成功）。
            // 以前返回字符串 "null"，会原样出现在「最近异常：… · null」里，看着像程序出错。
            return "";
        }
        String cls;
        try {
            cls = th.getClass().getSimpleName();
        } catch (Throwable unused) {
            cls = "Throwable";
        }
        if (cls == null || cls.isEmpty()) {
            cls = "Throwable";
        }
        String m;
        try {
            m = th.getMessage();
        } catch (Throwable unused) {
            m = null;
        }
        m = clean(m);
        return m.isEmpty() ? cls : cls + ": " + m;
    }

    /**
     * 脱敏：消息里经常混着 Intent 的 data / extras，直接落盘等于把用户点的链接
     * （带邀请码、订单号、设备 id 的那种）写进诊断文件。
     * 这里只保留「出错的形状」：去掉换行与控制字符、截断，URI 只留下 scheme。
     */
    static String clean(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(Math.min(s.length(), MAX_MSG));
        for (int i = 0; i < s.length() && sb.length() < MAX_MSG; i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r' || c == '\t') {
                sb.append(' ');
            } else if (c >= ' ') {
                sb.append(c);
            }
        }
        String out = sb.toString();
        int u = out.indexOf("://");
        if (u >= 0) {
            int start = u;
            while (start > 0 && (Character.isLetterOrDigit(out.charAt(start - 1))
                    || out.charAt(start - 1) == '+' || out.charAt(start - 1) == '.')) {
                start--;
            }
            out = out.substring(0, start) + out.substring(start, u + 3) + "…（已省略）";
        }
        return out.trim();
    }
}
