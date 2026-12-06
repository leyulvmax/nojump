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
