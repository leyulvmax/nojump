import com.lyl.nojump.core.HookFrames;

/**
 * 嵌套 execute 的状态隔离。
 *
 * <p>这套东西错不错，真机是试不出来的 —— 嵌套本来就不常见，靠人工点几十次也未必碰上一次；
 * 碰上了也只是「用户多被问一次」，没人会觉得是 bug。所以只能在这里把层次摆出来逐条断言。
 *
 * <p>核心要求（来自 1.9.7 任务书 Q2）：
 * 外层 replaying/pending → 内层初始状态不继承 → 内层结束（正常或抛异常）后
 * 外层状态恢复 → 外层 after 能且只能消费自己的 pending。
 */
public class HookFrameTest {
    private static int fail = 0;

    private static void eq(boolean z, boolean z2, String str) {
        if (z != z2) {
            fail++;
            System.out.println("FAIL " + str + " 期望=" + z2 + " 实际=" + z);
        } else {
            System.out.println("ok   " + str);
        }
    }

    private static void eq(Object a, Object b, String str) {
        boolean same = a == null ? b == null : a.equals(b);
        if (!same) {
            fail++;
            System.out.println("FAIL " + str + " 期望=" + b + " 实际=" + a);
        } else {
            System.out.println("ok   " + str);
        }
    }

    public static void main(String[] args) {
        emptyStack();
        nestedIsolation();
        nestedException();
        threeLevels();
        pendingOncePerFrame();
        HookFrames.reset();
        System.out.println(fail == 0 ? "ALL PASS" : ("FAILED " + fail));
        if (fail != 0) {
            System.exit(1);
        }
    }

    /** 不在任何 execute 里时，一切读操作都要安全。 */
    private static void emptyStack() {
        HookFrames.reset();
        eq(HookFrames.depth(), Integer.valueOf(0), "空栈深度为 0");
        eq(HookFrames.peek() == null, true, "空栈 peek 为 null");
        eq(HookFrames.isReplaying(), false, "空栈不报重放");
        eq(HookFrames.isRedirecting(), false, "空栈不报改道");
        eq(HookFrames.pending() == null, true, "空栈没有待建立记录");
        eq(HookFrames.poll() == null, true, "空栈出栈返回 null 不抛异常");
    }

    /** 外层重放 + 内层普通启动：内层不能继承外层的任何状态。 */
    private static void nestedIsolation() {
        HookFrames.reset();
        HookFrames.Frame outer = HookFrames.push();
        outer.identity = 42L;
        HookFrames.setReplaying(true);
        HookFrames.setPending("com.a", "com.b");

        eq(HookFrames.depth(), Integer.valueOf(1), "外层入栈深度 1");
        eq(HookFrames.isReplaying(), true, "外层是重放");
        eq(HookFrames.isRedirecting(), false, "外层不是改道");

        // ---- 内层进入：这是旧实现出错的地方 ----
        HookFrames.Frame inner = HookFrames.push();
        eq(HookFrames.depth(), Integer.valueOf(2), "内层入栈深度 2");
        eq(HookFrames.isReplaying(), false, "内层不继承外层的重放标记");
        eq(HookFrames.isRedirecting(), false, "内层不继承改道的默认值");
        eq(HookFrames.pending() == null, true, "内层读不到外层的待建立记录");

        inner.identity = 99L;
        HookFrames.setRedirecting(true);
        eq(HookFrames.isRedirecting(), true, "内层自己标记改道后可见");

        // ---- 内层退出 ----
        HookFrames.Frame back = HookFrames.poll();
        eq(back == inner, true, "出栈拿到的是内层帧");
        eq(back.identity, Long.valueOf(99L), "内层交还自己的身份 99");
        eq(HookFrames.depth(), Integer.valueOf(1), "内层退出后深度回到 1");
        eq(HookFrames.isReplaying(), true, "外层重放标记已恢复");
        eq(HookFrames.isRedirecting(), false, "外层没有被内层的改道污染");

        // ---- 外层 finally 消费自己的记录 ----
        String[] pending = HookFrames.pending();
        eq(pending == null, false, "外层能取到自己的待建立记录");
        eq(pending == null ? "" : pending[0], "com.a", "记录来源是外层写的那一对");
        eq(pending == null ? "" : pending[1], "com.b", "记录目标是外层写的那一对");

        HookFrames.Frame out = HookFrames.poll();
        eq(out == outer, true, "最后出栈拿到外层帧");
        eq(out.identity, Long.valueOf(42L), "外层交还自己的身份 42");
        eq(HookFrames.depth(), Integer.valueOf(0), "全部出栈后深度 0");
        eq(HookFrames.isReplaying(), false, "全部出栈后不再报重放");
    }

    /** 内层抛异常：finally 出栈后外层照样恢复（after 的 try/finally 就是这条路径）。 */
    private static void nestedException() {
        HookFrames.reset();
        HookFrames.push();
        HookFrames.setReplaying(true);
        HookFrames.setPending("com.x", "com.y");

        HookFrames.push();
        HookFrames.setRedirecting(true);
        try {
            throw new IllegalStateException("内层挂了");
        } catch (IllegalStateException ignored) {
            // 真机上这里是 after 里的 finally，异常继续往外抛，出栈照做
        } finally {
            HookFrames.poll();
        }

        eq(HookFrames.depth(), Integer.valueOf(1), "内层异常后深度回到 1");
        eq(HookFrames.isReplaying(), true, "内层异常后外层重放标记恢复");
        eq(HookFrames.isRedirecting(), false, "内层异常后外层没有被改道污染");
        String[] pending = HookFrames.pending();
        eq(pending == null ? "" : pending[0], "com.x", "内层异常后外层记录仍在");

        HookFrames.poll();
        eq(HookFrames.depth(), Integer.valueOf(0), "异常路径下也能完全出栈");
    }

    /** 三层：中间层不写记录时，最外层仍然只能看到自己的。 */
    private static void threeLevels() {
        HookFrames.reset();
        HookFrames.push();
        HookFrames.setPending("l0", "l0t");
        HookFrames.push();
        HookFrames.setPending("l1", "l1t");
        HookFrames.push();

        eq(HookFrames.depth(), Integer.valueOf(3), "三层深度 3");
        eq(HookFrames.pending() == null, true, "最内层没有自己的记录");

        HookFrames.poll();
        String[] mid = HookFrames.pending();
        eq(mid == null ? "" : mid[0], "l1", "回到第二层取到第二层自己的记录");
        HookFrames.poll();
        String[] out = HookFrames.pending();
        eq(out == null ? "" : out[0], "l0", "回到第一层取到第一层自己的记录");
        HookFrames.poll();
        eq(HookFrames.depth(), Integer.valueOf(0), "三层全部退出");
    }

    /** 一帧只能消费一次：after 只跑一次，但重复调用也不能把记录留在帧里。 */
    private static void pendingOncePerFrame() {
        HookFrames.reset();
        HookFrames.push();
        HookFrames.setPending("com.one", "com.two");
        eq(HookFrames.pending() == null, false, "第一次能取到");
        eq(HookFrames.pending() == null, true, "第二次取不到（已被消费清空）");
        HookFrames.Frame frame = HookFrames.poll();
        eq(frame.hasPending, false, "出栈时帧里没有残留记录");

        // 覆盖写入：同一层再次 setPending 应当替换，不是追加
        HookFrames.push();
        HookFrames.setPending("a1", "b1");
        HookFrames.setPending("a2", "b2");
        String[] p = HookFrames.pending();
        eq(p == null ? "" : p[0], "a2", "同层重复写入是替换");
        eq(p == null ? "" : p[1], "b2", "同层重复写入是替换（target）");
        HookFrames.poll();
    }
}
