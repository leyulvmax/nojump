package com.lyl.nojump.core;

/**
 * Health 分级测试。
 *
 * 这几个断言对应的是「不能误报」这条硬要求：
 * 没有信息必须是「未知」，核心没挂必须是「不可用」，辅助 Hook 缺才是「部分可用」。
 * 界面上把「不可用」显示成「正常」，比显示不出来更糟。
 */
public final class HealthTest {

    private static int passed = 0;
    private static int failed = 0;

    public static void main(String[] args) {
        Health.resetForTest();

        // ① 什么都没有：未知
        eq(Health.state(), Health.UNKNOWN, "没有任何信息时是未知");
        eq(Health.name(Health.UNKNOWN), "未知", "名称");

        // ② 注入了但还没装配完：仍然是未知，不能提前报正常
        Health.markEntered();
        eq(Health.state(), Health.UNKNOWN, "刚进入进程、装配未完成 → 未知");

        // ③ 核心没挂上：不可用
        Health.markCoreFail("StarterHook", new NoSuchMethodException("startActivity"));
        Health.markAssembled();
        eq(Health.state(), Health.DEAD, "核心 Hook 未装 → 不可用");
        yes(Health.failReason().contains("StarterHook"), "失败原因带阶段：" + Health.failReason());
        yes(Health.detail().contains("核心 Hook 未装"), "细节行说明核心未装");

        // ④ 核心挂上、辅助全缺：部分可用
        Health.resetForTest();
        Health.markEntered();
        Health.markCoreOk();
        Health.markAssembled();
        eq(Health.state(), Health.PARTIAL, "只有核心 → 部分可用");

        // ⑤ 补齐辅助 Hook 才算正常
        Health.markAux(Health.AUX_RESULT, true);
        Health.markAux(Health.AUX_WAKEPATH, true);
        eq(Health.state(), Health.PARTIAL, "还缺一个仍是部分可用");
        Health.markAux(Health.AUX_SVC, true);
        eq(Health.state(), Health.OK, "三件都装上 → 正常");
        eq(Health.name(Health.OK), "正常", "名称");
        yes(Health.detail().contains("svc=1"), "细节行带辅助位：" + Health.detail());

        // ⑥ 命中打点：区分「装上了」和「真的被调用过」
        eq(Health.hits(), 0, "初始命中为 0");
        eq(Health.lastHitTs(), 0L, "初始没有命中时间");
        Health.markHit(7);
        eq(Health.hits(), 7, "命中数被记录");
        yes(Health.lastHitTs() > 0L, "命中时间被记录");
        yes(Health.detail().contains("命中 7 次"), "细节行带命中数");

        // ⑦ 辅助 Hook 后装失败：从正常退回部分可用
        Health.markAux(Health.AUX_SVC, false);
        eq(Health.state(), Health.PARTIAL, "辅助 Hook 失败后降级为部分可用");

        // ⑧ 核心后来说失败（极端情况）：直接不可用
        Health.markCoreFail("熔断", null);
        eq(Health.state(), Health.DEAD, "核心失败 → 不可用");
        eq(Health.failReason(), "熔断", "null 异常不产生 'null' 文案：" + Health.failReason());

        // ⑨ 本 ROM 没有的可选 Hook：记「不适用」，不能算缺项
        Health.resetForTest();
        Health.markEntered();
        Health.markCoreOk();
        Health.markAux(Health.AUX_RESULT, true);
        Health.markAux(Health.AUX_SVC, true);
        Health.markAuxNa(Health.AUX_WAKEPATH);
        Health.markAssembled();
        eq(Health.state(), Health.OK, "非澎湃机型没有 WakePathChecker 时仍算正常");
        yes(Health.detail().contains("本机不适用"), "细节行说明哪项不适用：" + Health.detail());

        // ⑩ 可选 Hook 的命中计数：区分「挂上了」和「真的被调用过」
        eq(Health.auxHits(Health.AUX_SVC), 0, "初始辅助命中为 0");
        Health.markAuxHit(Health.AUX_SVC);
        Health.markAuxHit(Health.AUX_SVC);
        Health.markAuxHit(Health.AUX_RESULT);
        eq(Health.auxHits(Health.AUX_SVC), 2, "svc 命中累加");
        eq(Health.auxHits(Health.AUX_RESULT), 1, "result 命中累加");
        yes(Health.auxHitTs(Health.AUX_SVC) > 0L, "辅助命中时间被记录");
        yes(Health.detail().contains("辅助命中 r=1 s=2 w=0"), "细节行带辅助命中：" + Health.detail());
        eq(Health.auxHits(Health.AUX_WAKEPATH), 0, "没命中过的项是 0");
        eq(Health.auxHits(1 << 5), 0, "非法位返回 0 而不是崩");
        Health.markAuxHit(1 << 5);

        // ⑪ detail 在空状态下也不能抛
        Health.resetForTest();
        String d = Health.detail();
        no(d == null, "空状态也有细节字符串");
        eq(Health.name(99), "未知", "非法状态值退回未知");
        eq(Health.name(-1), "未知", "负数状态值退回未知");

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

    private static void eq(long a, long b, String what) {
        eq(Long.valueOf(a), Long.valueOf(b), what);
    }

    private static void yes(boolean z, String what) {
        eq(z, true, what);
    }

    private static void no(boolean z, String what) {
        eq(z, false, what);
    }
}
