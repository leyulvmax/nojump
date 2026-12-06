package com.lyl.nojump.core;

import java.util.ArrayList;
import java.util.List;

/**
 * Fault 记账的单元测试。
 *
 * 目的：证明三件事能同时成立 ——
 * ① 异常被分类计数（判定 / 辅助 / Hook / 诊断 / 规则 各自独立）；
 * ② 同类异常被限频，不会把 diag.txt 刷爆，但每 100 次会补一行「还在继续」；
 * ③ 落盘的消息已经脱敏（URI 只留 scheme），不会把链接参数写进诊断文件。
 *
 * 这些都是纯逻辑，不依赖 Android 运行期；写诊断的出口被换成内存收集器，
 * 所以跑测试不会去碰 /data/system/appjump。
 */
public final class FaultTest {

    private static int passed = 0;
    private static int failed = 0;
    private static final List<String> LOGS = new ArrayList<String>();

    public static void main(String[] args) {
        Fault.setSinkForTest(new Fault.Sink() {
            @Override
            public void log(String s) {
                LOGS.add(s);
            }
        });
        Fault.reset();
        LOGS.clear();

        // ① 首次必记
        boolean first = Fault.noteAt(Fault.DECIDE, "decide", new NullPointerException("boom"), 1000L);
        eq(first, true, "首次异常必须落一行");
        eq(Fault.count(Fault.DECIDE), 1, "计数加一");
        eq(LOGS.size(), 1, "只落一行");
        yes(LOGS.get(0).contains("kind=判定"), "行里有分类名");
        yes(LOGS.get(0).contains("stage=decide"), "行里有阶段");
        yes(LOGS.get(0).contains("NullPointerException"), "行里有异常类型");

        // ② 1 秒后再来一次：同类被限频，计数照加
        boolean second = Fault.noteAt(Fault.DECIDE, "decide", new NullPointerException("boom"), 2000L);
        eq(second, false, "60 秒内同类不再落行");
        eq(Fault.count(Fault.DECIDE), 2, "被限频时计数仍然加");
        eq(LOGS.size(), 1, "日志条数不变");

        // ③ 不同类别互不影响
        boolean aux = Fault.noteAt(Fault.AUX, "blacklist", new IllegalStateException("x"), 2000L);
        eq(aux, true, "另一类别首次照常记录");
        eq(Fault.count(Fault.AUX), 1, "辅助信息单独计数");

        // ④ 超过 60 秒再来一次：补一行
        boolean later = Fault.noteAt(Fault.DECIDE, "decideInner", new NullPointerException("boom"), 62000L);
        eq(later, true, "超过 60 秒补一行");
        eq(LOGS.size(), 3, "累计三行");
        eq(Fault.lastStage(Fault.DECIDE), "decideInner", "最近阶段被更新");

        // ⑤ 被压住的期间，第 100 次必须补一行（时间不变，只能靠计数触发）
        Fault.reset();
        LOGS.clear();
        Fault.noteAt(Fault.AUX, "flow", new RuntimeException("x"), 5000L);
        eq(LOGS.size(), 1, "重新计数后首条落行");
        boolean hit100 = false;
        for (int i = 2; i <= 100; i++) {
            boolean due = Fault.noteAt(Fault.AUX, "flow", new RuntimeException("x"), 5000L);
            if (i == 100) {
                hit100 = due;
            } else {
                eq(due, false, "第 " + i + " 次被限频");
            }
        }
        eq(hit100, true, "第 100 次补一行");
        eq(LOGS.size(), 2, "限频期间只有首条 + 第 100 次两条");
        yes(LOGS.get(1).contains("n=100"), "补的那行带累计次数");

        // ⑥ 摘要与最近一条
        String s = Fault.summary();
        yes(s.contains("辅助信息 100 次"), "摘要里带各类次数：" + s);
        yes(Fault.latest().contains("flow"), "最近异常包含阶段");

        // ⑦ 脱敏：URI 只留 scheme
        String cleaned = Fault.clean("open failed: https://shop.example.com/item?id=123&token=secret");
        yes(cleaned.contains("https://"), "保留 scheme：" + cleaned);
        no(cleaned.contains("token"), "不得带 query：" + cleaned);
        no(cleaned.contains("secret"), "不得带参数值：" + cleaned);
        yes(cleaned.length() <= Fault.MAX_MSG + 12, "长度受限：" + cleaned.length());

        // ⑧ 换行 / 控制字符被压平
        String flat = Fault.clean("line1\nline2\r\tend");
        no(flat.contains("\n"), "去掉换行");
        no(flat.contains("\t"), "去掉制表符");

        // ⑨ 超长消息截断
        StringBuilder longMsg = new StringBuilder();
        for (int i = 0; i < 500; i++) {
            longMsg.append('x');
        }
        eq(Fault.clean(longMsg.toString()).length(), Fault.MAX_MSG, "超长消息被截断到上限");

        // ⑩ 诊断出口自己抛异常时不能反过来影响判定
        Fault.setSinkForTest(new Fault.Sink() {
            @Override
            public void log(String s) {
                throw new IllegalStateException("sink 挂了");
            }
        });
        boolean ok = true;
        try {
            Fault.noteAt(Fault.STORE, "rulefile", new RuntimeException("y"), 9000L);
        } catch (Throwable th) {
            ok = false;
        }
        eq(ok, true, "诊断写出错必须被吞掉（fail-open）");

        // ⑪ null 异常也不能炸
        eq(Fault.brief(null), "", "null 摘要给空串，不写看着像报错的 null");
        boolean nullOk = true;
        try {
            Fault.noteAt(Fault.HOOK, "install", null, 10000L);
        } catch (Throwable th) {
            nullOk = false;
        }
        eq(nullOk, true, "null Throwable 不抛异常");

        // ⑫ 归零
        Fault.reset();
        eq(Fault.total(), 0, "reset 后总数为 0");
        eq(Fault.summary(), "", "reset 后摘要为空");
        eq(Fault.latest(), "", "reset 后没有最近异常");

        // ⑬ 非法类别被忽略，不能抛
        eq(Fault.noteAt(-1, "x", new RuntimeException(), 1L), false, "非法类别被忽略");
        eq(Fault.noteAt(Fault.KINDS, "x", new RuntimeException(), 1L), false, "越界类别被忽略");

        System.out.println(failed == 0 ? "ALL PASS (" + passed + " checks)" : "FAIL " + failed + " / " + (passed + failed));
        if (failed != 0) {
            System.exit(1);
        }
    }

    private static void eq(Object a, Object b, String what) {
        if (a == null ? b == null : a.equals(b)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + what + "：得到 " + a + "，期望 " + b);
        }
    }

    private static void eq(int a, int b, String what) {
        eq(Integer.valueOf(a), Integer.valueOf(b), what);
    }

    private static void eq(boolean a, boolean b, String what) {
        eq(Boolean.valueOf(a), Boolean.valueOf(b), what);
    }

    private static void yes(boolean z, String what) {
        eq(z, true, what);
    }

    private static void no(boolean z, String what) {
        eq(z, false, what);
    }
}
