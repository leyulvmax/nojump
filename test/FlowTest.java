import com.lyl.nojump.core.Flow;

public class FlowTest {
    private static int fail = 0;

    private static void eq(boolean z, boolean z2, String str) {        if (z != z2) {
            fail++;
            System.out.println("FAIL " + str + " 期望=" + z2 + " 实际=" + z);
        } else {
            System.out.println("ok   " + str);
        }
    }

    private static void sleep(long j) {
        try {
            Thread.sleep(j);
        } catch (InterruptedException unused) {
        }
    }

    public static void main(String[] args) {
        String game = "com.tencent.tm";
        String qq = "com.tencent.tim";
        String other = "com.example.other";

        // 什么都没批准过：不能放行
        eq(Flow.isHot(game, qq), false, "未批准时不放行");
        eq(Flow.active(), false, "未批准时链路不活跃");

        Flow.mark(game, qq);

        eq(Flow.isHot(game, qq), true, "批准的同一对放行");
        eq(Flow.isHot(qq, game), true, "反方向（回传结果）放行");
        eq(Flow.isHot(qq, other), false, "刚放行的应用跳别的应用仍要问");
        eq(Flow.isHot(game, other), false, "游戏发起别的跳转仍要问");
        eq(Flow.isHot(other, game), false, "无关应用仍要问");
        eq(Flow.active(), true, "批准后链路活跃");

        // 另一条链路互不影响
        Flow.mark("com.a", "com.b");
        eq(Flow.isHot("com.c", "com.d"), false, "不相干的组合不受影响");
        eq(Flow.isHot("com.a", "com.b"), true, "第二条链路自身生效");

        // 「放行之后退回来又点一次」：两三秒的事，必须重新问，不能吃旧账
        Flow.mark("com.x", "com.y");
        sleep(1300);
        eq(Flow.isHot("com.x", "com.y"), false, "超过 1.2 秒的同方向重来要重新问");
        eq(Flow.isHot("com.y", "com.x"), true, "回程（授权回传）仍在 15 秒窗口内放行");

        // 同应用：来源和目标同一个包，正反 key 会重合。不能因此吃上「回程」的 15 秒，
        // 否则用户批准一次之后，同应用里接下来十几秒怎么点都不再问。
        Flow.clearForTest();
        Flow.mark("com.same", "com.same");
        eq(Flow.isHot("com.same", "com.same"), true, "同应用刚批准的那一下要放行（重放不能自己问自己）");
        sleep(1300);
        eq(Flow.isHot("com.same", "com.same"), false, "同应用超过 1.2 秒必须重新问，不能借用回程窗口");

        // 命中方向要能分辨：诊断靠它写 flow:forward / flow:back / flow:same
        Flow.clearForTest();
        Flow.mark("com.p", "com.q");
        eq(Flow.hit("com.p", "com.q") == Flow.FORWARD, true, "同方向命中报 FORWARD");
        eq(Flow.hit("com.q", "com.p") == Flow.BACK, true, "反方向命中报 BACK");
        eq(Flow.hit("com.p", "com.z") == Flow.MISS, true, "毫不相干的包名报 MISS");
        Flow.clearForTest();
        Flow.mark("com.p", "com.p");
        eq(Flow.hit("com.p", "com.p") == Flow.SAME, true, "同应用命中报 SAME");

        // 只有启动真的成立才允许建立记录（被系统挡掉的不能留下豁免窗口）
        eq(Flow.startOk(null, Integer.valueOf(0)), true, "START=0 算成立");
        eq(Flow.startOk(null, Integer.valueOf(1)), true, "START=1 算成立（本轮口径不变，语义待观察）");
        eq(Flow.startOk(null, Integer.valueOf(2)), true, "START=2 算成立");
        eq(Flow.startOk(null, Integer.valueOf(3)), true, "START=3 算成立");
        eq(Flow.startOk(null, Integer.valueOf(4)), false, "START=4 不算成立");
        eq(Flow.startOk(null, Integer.valueOf(6)), false, "START=6（RESTARTED）本轮不纳入成立");
        eq(Flow.startOk(null, Integer.valueOf(-1)), false, "START=-1 不算成立（负数一律排除）");
        eq(Flow.startOk(null, Integer.valueOf(Integer.MIN_VALUE)), false, "START=Integer.MIN_VALUE 不算成立");
        eq(Flow.startOk(new RuntimeException("boom"), Integer.valueOf(0)), false, "抛异常不算成立");
        eq(Flow.startOk(null, null), false, "拿不到返回码不算成立");
        eq(Flow.startOk(null, "0"), false, "返回码不是 Integer 不算成立");

        Flow.clearForTest();
        eq(Flow.markIfStarted("com.m", "com.n", null, Integer.valueOf(0)), true, "成立时建立记录");
        eq(Flow.isHot("com.m", "com.n"), true, "成立之后记录确实生效");
        Flow.clearForTest();
        eq(Flow.markIfStarted("com.m", "com.n", null, Integer.valueOf(5)), false, "失败时不建立记录");
        eq(Flow.isHot("com.m", "com.n"), false, "失败之后没有留下任何豁免");

        // 空值不应炸
        eq(Flow.isHot(null, qq), false, "src 为 null");
        eq(Flow.isHot(game, null), false, "dst 为 null");
        Flow.mark(null, null);
        Flow.mark("", "");

        System.out.println(fail == 0 ? "ALL PASS" : ("FAILED " + fail));
        if (fail != 0) {
            System.exit(1);
        }
    }
}
