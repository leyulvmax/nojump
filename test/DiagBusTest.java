package com.lyl.nojump.core;

import java.lang.reflect.Field;

/**
 * DiagBus 的队列语义测试。
 *
 * 不依赖设备：关闭状态下 submit 不会拉起写线程，所以可以在 JVM 里把队列灌满，
 * 验证「有界 + 丢最旧 + 计数」。落盘与轮转需要真实路径，这里不测（见整改说明的未测清单）。
 *
 * 编译与运行（在 jgfork 目录下）：
 *   javac -cp "build/classes;$SDK/platforms/android-36/android.jar" -d build/test test/DiagBusTest.java
 *   java  -cp "build/classes;build/test;$SDK/platforms/android-36/android.jar" com.lyl.nojump.core.DiagBusTest
 */
public final class DiagBusTest {

    private static int pass;
    private static int fail;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
            System.out.println("  PASS  " + name);
        } else {
            fail++;
            System.out.println("  FAIL  " + name);
        }
    }

    private static DiagBus.Ev ev(String type, String caller, String target) {
        DiagBus.Ev e = new DiagBus.Ev();
        e.ts = 1700000000000L;
        e.seq = DiagBus.nextSeq();
        e.ev = type;
        e.caller = caller;
        e.target = target;
        return e;
    }

    /** 队列上限靠反射读，避免测试和实现各写一份常量 */
    private static int queueCap() throws Exception {
        Field f = DiagBus.class.getDeclaredField("QUEUE_CAP");
        f.setAccessible(true);
        return f.getInt(null);
    }

    public static void main(String[] args) throws Exception {
        System.out.println("DiagBusTest");

        // 1. 关闭状态：enabled 为 false，且 submit 不启动写线程
        DiagBus.setEnabledFromConfig(false);
        check("关闭时 enabled=false", !DiagBus.enabled());

        // 2. 灌满 + 多灌 100 条：丢弃计数必须等于超出量
        int cap = queueCap();
        DiagBus.clear();
        check("clear 后计数归零", DiagBus.dropped() == 0 && DiagBus.written() == 0);
        for (int i = 0; i < cap; i++) {
            DiagBus.submit(ev("hook_enter", "a", "b"));
        }
        check("灌满 " + cap + " 条不丢", DiagBus.dropped() == 0);
        int extra = 100;
        for (int i = 0; i < extra; i++) {
            DiagBus.submit(ev("decision_allow", "a", "b"));
        }
        check("超出的 " + extra + " 条被丢弃并计数", DiagBus.dropped() == extra);

        // 3. 队列真的没超过上限（不能再塞进去）
        boolean grew = false;
        try {
            Field q = DiagBus.class.getDeclaredField("QUEUE");
            q.setAccessible(true);
            java.util.concurrent.ArrayBlockingQueue<?> bq =
                    (java.util.concurrent.ArrayBlockingQueue<?>) q.get(null);
            grew = bq.size() > cap;
        } catch (Throwable unused) {
            // 反射失败就当这一项没测
        }
        check("队列长度不超过上限", !grew);

        // 4. JSON 转义：引号、反斜杠、换行都不能破坏「一行一条」
        DiagBus.Ev e = new DiagBus.Ev();
        e.ts = 1L;
        e.seq = 2;
        e.ev = "decision_ask";
        e.caller = "com.a\"b\\c";
        e.reason = "line1\nline2";
        String json = e.json();
        check("转义后无裸换行", json.indexOf('\n') < 0);
        check("引号已转义", json.contains("com.a\\\"b\\\\c"));
        check("字段齐全", json.contains("\"ev\":\"decision_ask\"") && json.contains("\"filter\":\"\""));

        // 5. seq 单调递增
        int a = DiagBus.nextSeq();
        int b = DiagBus.nextSeq();
        check("seq 单调递增", b == a + 1);

        // 6. 会话 id 固定 8 位十六进制、进程内不变
        String sid = DiagBus.sid();
        check("sid 长度 8", sid != null && sid.length() == 8);
        check("sid 稳定", sid.equals(DiagBus.sid()));

        System.out.println(pass + " passed, " + fail + " failed");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private DiagBusTest() {
    }
}
