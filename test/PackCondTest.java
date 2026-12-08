import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.PackCond;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * PackCond / Shape 的契约测试（对应 v15 §16.2 的 T23-T28，以及 §16.15 T114/T115、
 * §16.30 T150/T171、§16.35 T173 的落点）。
 *
 * <p>纯 JVM：只依赖 Rules 的静态方法与 PackCond 本身，不启动 Android。
 *
 * <p>关于反射：Shape 是 PackCond 的<b>私有内部类型</b>（§12.1 要求不新增 .java），
 * 因此 folded() 的七条契约只能通过反射读五个字段来断言（§4.4.2 原文允许
 * “用反射或只读访问器断言”）。反射只出现在测试里，生产 API 一个都没多。
 */
public final class PackCondTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(String name, int expected, int actual) {
        check(name + "（期望 " + expected + "，实际 " + actual + "）", expected == actual);
    }

    private static void eq(String name, String expected, String actual) {
        check(name + "（期望 " + expected + "，实际 " + actual + "）",
                expected == null ? actual == null : expected.equals(actual));
    }

    public static void main(String[] args) throws Exception {
        testKeyAndSame();
        testRowTable();
        testInvariants();
        testEmptiness();
        testAppbrandTrap();
        testFoldedContracts();
        testEffectConflict();

        System.out.println("PackCondTest: PASS " + pass + " / FAIL " + fail);
        if (fail != 0) {
            System.exit(1);
        }
    }

    // ---------------- key / same ----------------

    private static void testKeyAndSame() {
        // T23：src 大小写不同 -> key 不同（Engine 用 equals，口径必须一致）
        Rules.Rule a = new Rules.Rule("Com.A", "com.b", "*", "com.a.B", false);
        Rules.Rule b = new Rules.Rule("com.a", "com.b", "*", "com.a.B", false);
        check("T23 src 大小写不同 key 不同", !PackCond.key(a).equals(PackCond.key(b)));

        // key 的 host 恒为 "*"，不受 rule.host 影响；也不含 allow
        Rules.Rule c = new Rules.Rule("com.a", "com.b", "example.com", "com.a.B", true);
        eq("key 形状 = src|dst|*|act", "com.a|com.b|*|com.a.B", PackCond.key(c));

        // T24：同四元组、allow 相反 -> same() 为 true（allow 不进 key）
        Rules.Rule d = new Rules.Rule("com.a", "com.b", "*", "com.a.B", true);
        Rules.Rule e = new Rules.Rule("com.a", "com.b", "*", "com.a.B", false);
        check("T24 allow 相反仍然 same", PackCond.same(d, e));

        // key 里 act 先折叠：两个 stub 与 appbrand 前缀折成同一个键
        Rules.Rule r1 = new Rules.Rule("com.a", "com.b", "*", "com.tencent.mm.plugin.base.stub.WXBizEntryActivity", false);
        Rules.Rule r2 = new Rules.Rule("com.a", "com.b", "*", "com.tencent.mm.plugin.base.stub.WXCustomSchemeEntryActivity", false);
        Rules.Rule r3 = new Rules.Rule("com.a", "com.b", "*",
                "com.tencent.mm.plugin.appbrand.ui.AppBrandUI", false);
        check("T27 stub 折叠到同一 key", PackCond.same(r1, r2));
        check("T27 stub 与前缀页同一 key", PackCond.same(r1, r3));
        eq("折叠后的 key 是 appbrand 通配", "com.a|com.b|*|com.tencent.mm.plugin.appbrand.*",
                PackCond.key(r1));
    }

    // ---------------- §4.4 的 11 行期望值 ----------------

    private static void testRowTable() {
        // 行 2：本机 FULL、外部 TRAIL，类名落在外面前缀里 -> 外部更宽 = 2
        eq("T25 行2 FULL × TRAIL 覆盖类名", PackCond.B_COVERS_A,
                PackCond.covers("com.a.B", "com.a.*"));
        // 行 3：镜像
        eq("行3 TRAIL × FULL", PackCond.A_COVERS_B,
                PackCond.covers("com.a.*", "com.a.B"));
        // 行 1
        eq("行1 FULL × FULL 同键", PackCond.DUP,
                PackCond.covers("com.a.B", "com.a.B"));
        eq("行1 FULL × FULL 不同键", PackCond.DISJOINT,
                PackCond.covers("com.a.B", "com.a.C"));
        // 行 4
        eq("行4 TRAIL 同键", PackCond.DUP, PackCond.covers("com.a.*", "com.a.*"));
        eq("行4 P1 以 P2 开头 -> b 更宽", PackCond.B_COVERS_A,
                PackCond.covers("com.a.b.*", "com.a.*"));
        eq("行4 P2 以 P1 开头 -> a 更宽", PackCond.A_COVERS_B,
                PackCond.covers("com.a.*", "com.a.b.*"));
        eq("行4 互不为前缀", PackCond.DISJOINT,
                PackCond.covers("com.a.*", "com.b.*"));
        // 行 5 / 6
        eq("行5 LEAD × FULL 命中后缀", PackCond.A_COVERS_B,
                PackCond.covers("*.Activity", "com.a.ui.Activity"));
        eq("行5 LEAD × FULL 未命中", PackCond.DISJOINT,
                PackCond.covers("*.Activity", "com.a.B"));
        eq("行6 LEAD × TRAIL 无法判定", PackCond.UNKNOWN,
                PackCond.covers("*.Activity", "com.a.*"));
        // 行 7 / 8
        eq("行7 SIMPLE × FULL 末段相等", PackCond.A_COVERS_B,
                PackCond.covers("LauncherUI", "com.a.LauncherUI"));
        eq("行7 SIMPLE × FULL 末段不等", PackCond.DISJOINT,
                PackCond.covers("LauncherUI", "com.a.Other"));
        eq("行8 SIMPLE × TRAIL 无法判定", PackCond.UNKNOWN,
                PackCond.covers("LauncherUI", "com.a.*"));
        // 行 9
        eq("行9 WHOLE 最宽", PackCond.A_COVERS_B, PackCond.covers("*", "com.a.B"));
        eq("行9 WHOLE × TRAIL", PackCond.A_COVERS_B, PackCond.covers("*", "com.a.*"));
        // 行 10 / 11
        eq("行10 双 APPBRAND 同键", PackCond.DUP,
                PackCond.covers("com.tencent.mm.plugin.base.stub.WXBizEntryActivity", "com.tencent.mm.plugin.base.stub.WXCustomSchemeEntryActivity"));
        eq("行11 APPBRAND × FULL 同键", PackCond.DUP,
                PackCond.covers("com.tencent.mm.plugin.base.stub.WXBizEntryActivity", "com.tencent.mm.plugin.appbrand.ui.AppBrandUI"));
        eq("行10 折叠后不同键 -> 走矩阵（0）", PackCond.DISJOINT,
                PackCond.covers("com.tencent.mm.plugin.base.stub.WXBizEntryActivity", "com.a.B"));

        // §4.4.4 双通配 9 格
        eq("双通配 LEAD 后缀包含 a 更宽", PackCond.A_COVERS_B,
                PackCond.covers("*.Activity", "*.ui.Activity"));
        eq("双通配 LEAD 后缀包含 b 更宽", PackCond.B_COVERS_A,
                PackCond.covers("*.ui.Activity", "*.Activity"));
        eq("双通配 LEAD 互不为后缀", PackCond.DISJOINT,
                PackCond.covers("*.Activity", "*.Service"));
        eq("双通配 LEAD × SIMPLE -> 9", PackCond.UNKNOWN,
                PackCond.covers("*.Activity", "FooActivity"));
        eq("双通配 SIMPLE × LEAD -> 9", PackCond.UNKNOWN,
                PackCond.covers("FooActivity", "*.Activity"));
        eq("双通配 SIMPLE 同键", PackCond.DUP,
                PackCond.covers("LauncherUI", "LauncherUI"));
        eq("双通配 SIMPLE 不同末段", PackCond.DISJOINT,
                PackCond.covers("LauncherUI", "MainUI"));
        eq("双通配 WHOLE × LEAD", PackCond.A_COVERS_B, PackCond.covers("*", "*.Activity"));
        eq("双通配 LEAD × WHOLE", PackCond.B_COVERS_A, PackCond.covers("*.Activity", "*"));
        eq("双通配 WHOLE × WHOLE", PackCond.DUP, PackCond.covers("*", "*"));
    }

    // ---------------- 36 格全定义 + 互换不变式 + 3 不可达 ----------------

    private static void testInvariants() {
        String[] acts = {
                "*",              // WHOLE
                "*.Activity",     // LEAD
                "com.a.*",        // TRAIL
                "LauncherUI",     // SIMPLE
                "com.a.B",        // FULL
                "com.tencent.mm.plugin.base.stub.WXBizEntryActivity" // APPBRAND（原始形态 FULL，折叠后 TRAIL）
        };
        int[] counts = new int[10];
        int pairs = 0;
        boolean undefined = false;
        boolean swapBroken = false;

        for (int i = 0; i < acts.length; i++) {
            for (int j = 0; j < acts.length; j++) {
                int ab = PackCond.covers(acts[i], acts[j]);
                int ba = PackCond.covers(acts[j], acts[i]);
                pairs++;
                if (!(ab == 0 || ab == 1 || ab == 2 || ab == 3 || ab == 9 || ab == PackCond.DUP)) {
                    undefined = true;
                }
                if (ab < counts.length) {
                    counts[ab]++;
                }
                // swap 按 §12.1 是包内可见（static int swap，没有 public），
                // 测试在默认包里够不着，这里就地复算同一映射：1<->2，其余不变
                int expectSwap = ba == 1 ? 2 : (ba == 2 ? 1 : ba);
                if (ab != expectSwap) {
                    swapBroken = true;
                    System.out.println("  swap 不同：" + acts[i] + " × " + acts[j]
                            + " covers=" + ab + " 反向=" + ba);
                }
            }
        }

        eq("T150 36 格全部有定义（6×6）", 36, pairs);
        check("T150 结果只在 0/1/2/3/9/DUP 内", !undefined);
        check("T115(e2) 11 格互换不变式", !swapBroken);
        // T115(e3)：3 在合法域内不可达
        eq("T115(e3) 3 的计数 == 0", 0, counts[3]);
        check("0 的计数 > 0", counts[0] > 0);
        check("1 的计数 > 0", counts[1] > 0);
        check("2 的计数 > 0", counts[2] > 0);
        check("9 的计数 > 0", counts[9] > 0);
        check("DUP 的计数 > 0", counts[PackCond.DUP] > 0);
    }

    // ---------------- EMPTY ----------------

    private static void testEmptiness() {
        eq("EMPTY × EMPTY -> DUP", PackCond.DUP, PackCond.covers(null, null));
        eq("EMPTY × FULL -> 0", PackCond.DISJOINT, PackCond.covers("", "com.a.B"));
        eq("WHOLE × EMPTY -> 0", PackCond.DISJOINT, PackCond.covers("*", ""));
        eq("null × WHOLE -> 0", PackCond.DISJOINT, PackCond.covers(null, "*"));
        // §4.4.7：EMPTY 不参与重叠判定
        // 注意：Rules.Rule 的构造函数会把空 act 补成 "*"，所以这里必须直接写字段，
        // 否则测的就不是 EMPTY 而是 WHOLE（会得到“冲突”，与本条要验的东西相反）
        Rules.Rule local = new Rules.Rule("com.a", "com.b", "*", "com.a.*", true);
        local.act = "";
        Rules.Rule ext = new Rules.Rule("com.a", "com.b", "*", "com.a.B", false);
        check("EMPTY 规则不构成 conflict", !PackCond.effectConflict(local, ext));
    }

    // ---------------- APPBRAND 的 stub 陷阱 ----------------

    private static void testAppbrandTrap() {
        // 事实核对（写在测试里，防下一次又按“短类名”想）：真实 act 是
        // com.tencent.mm.plugin.base.stub.WXBizEntryActivity —— 有点，classifyLocal 给 FULL；
        // 设计文档 §0.3(r)/T171(d) 里写的 "WXBizEntryActivity" 是**短类名简称**，
        // 按那个串跑 canonicalAct 并不会折叠（Rules.isWechatMiniEntry 比的是全类名）。
        String stub1 = "com.tencent.mm.plugin.base.stub.WXBizEntryActivity";
        String stub2 = "com.tencent.mm.plugin.base.stub.WXCustomSchemeEntryActivity";

        check("stub 原始形态是 FULL（不是 SIMPLE）",
                PackCond.classifyLocal(stub1) == PackCond.Kind.FULL);
        check("短类名才是 SIMPLE（文档简称的来源）",
                PackCond.classifyLocal("WXBizEntryActivity") == PackCond.Kind.SIMPLE);
        check("isAppbrand 认全类名 stub", PackCond.isAppbrand(stub1));
        check("isAppbrand 不认短类名", !PackCond.isAppbrand("WXBizEntryActivity"));
        check("isAppbrand 认前缀页",
                PackCond.isAppbrand("com.tencent.mm.plugin.appbrand.ui.AppBrandUI"));
        check("isAppbrand 不认普通类", !PackCond.isAppbrand("com.a.B"));

        // 这两条是“先折叠”的判别性用例：若按原始 FULL + 原始 act 比较，
        // 第一条会得 0（startsWith 不成立）、第二条会得 0（endsWith 不成立）。
        eq("T171(a) stub × appbrand 前缀 = DUP（不折叠会得 0）",
                PackCond.DUP, PackCond.covers(stub1, "com.tencent.mm.plugin.appbrand.*"));
        eq("T171(a) stub × 后缀集 = 9（不折叠会得 0）",
                PackCond.UNKNOWN, PackCond.covers(stub1, "*.Activity"));
        eq("T171(d) stub × 更宽带 = 2",
                PackCond.B_COVERS_A, PackCond.covers(stub1, "com.tencent.mm.*"));
        eq("T171(d) 更宽带 × stub = 1",
                PackCond.A_COVERS_B, PackCond.covers("com.tencent.mm.*", stub1));
        eq("T171(d) 只有 b 是 APPBRAND 也闭合",
                PackCond.A_COVERS_B, PackCond.covers("com.tencent.mm.*", stub2));
        eq("Kind 一共 6 个值（APPBRAND 不在其中）", 6, PackCond.Kind.values().length);
    }

    // ---------------- folded() 七条契约（反射读私有 Shape） ----------------

    private static void testFoldedContracts() throws Exception {
        Class<?> shapeCls = Class.forName("com.lyl.nojump.data.PackCond$Shape");
        Method shapeOf = PackCond.class.getDeclaredMethod("shapeOf", String.class);
        shapeOf.setAccessible(true);
        Method folded = shapeCls.getDeclaredMethod("folded");
        folded.setAccessible(true);
        Field fRaw = shapeCls.getDeclaredField("raw");
        Field fAct = shapeCls.getDeclaredField("act");
        Field fKind = shapeCls.getDeclaredField("kind");
        Field fFoldKind = shapeCls.getDeclaredField("foldKind");
        Field fAppbrand = shapeCls.getDeclaredField("appbrand");
        fRaw.setAccessible(true);
        fAct.setAccessible(true);
        fKind.setAccessible(true);
        fFoldKind.setAccessible(true);
        fAppbrand.setAccessible(true);

        Object s = shapeOf.invoke(null, "com.tencent.mm.plugin.base.stub.WXBizEntryActivity");
        String rawBefore = (String) fRaw.get(s);
        String actBefore = (String) fAct.get(s);
        Object kindBefore = fKind.get(s);
        Object foldKindBefore = fFoldKind.get(s);
        boolean appbrandBefore = fAppbrand.getBoolean(s);

        check("S1 raw 保留原始串",
                "com.tencent.mm.plugin.base.stub.WXBizEntryActivity".equals(rawBefore));
        check("S1 act 是折叠键",
                "com.tencent.mm.plugin.appbrand.*".equals(actBefore));
        check("S1 原始 kind 是 FULL（全类名有点）", kindBefore == PackCond.Kind.FULL);
        check("S1 foldKind 是 TRAIL", foldKindBefore == PackCond.Kind.TRAIL);
        check("S1 appbrand 为 true", appbrandBefore);

        Object f = folded.invoke(s);

        // 契约 1：不改 this
        check("T173(a) folded() 不改 raw", rawBefore.equals(fRaw.get(s)));
        check("T173(a) folded() 不改 act", actBefore.equals(fAct.get(s)));
        check("T173(a) folded() 不改 kind", kindBefore == fKind.get(s));
        check("T173(a) folded() 不改 foldKind", foldKindBefore == fFoldKind.get(s));
        check("T173(a) folded() 不改 appbrand", appbrandBefore == fAppbrand.getBoolean(s));
        // 契约 2：kind <- foldKind
        check("T173(b) 折叠后 kind == TRAIL", fKind.get(f) == PackCond.Kind.TRAIL);
        // 契约 3：foldKind 不重算（结果仍等于折叠串的分类）
        check("T173(b) 折叠后 foldKind 仍是 TRAIL", fFoldKind.get(f) == PackCond.Kind.TRAIL);
        // 契约 4：appbrand <- false
        check("T173(b) 折叠后 appbrand == false", !fAppbrand.getBoolean(f));
        // 契约 5：act / raw 原样
        check("T173(b) 折叠后 act 不重算", actBefore.equals(fAct.get(f)));
        check("T173(b) 折叠后 raw 原样", rawBefore.equals(fRaw.get(f)));
        // 幂等：再折一次完全相等
        Object ff = folded.invoke(f);
        check("T173(b) 折叠幂等（kind）", fKind.get(ff) == fKind.get(f));
        check("T173(b) 折叠幂等（act）", fAct.get(ff).equals(fAct.get(f)));
        // 契约 7：非 appbrand 恒等
        Object s4 = shapeOf.invoke(null, "com.a.B");
        Object f4 = folded.invoke(s4);
        check("T173(c) 非 appbrand 恒等（kind）", fKind.get(f4) == fKind.get(s4));
        check("T173(c) 非 appbrand 恒等（act）", fAct.get(f4).equals(fAct.get(s4)));
        // 契约 6：EMPTY 抛 IllegalStateException
        Object empty = shapeOf.invoke(null, "");
        boolean threw = false;
        try {
            folded.invoke(empty);
        } catch (java.lang.reflect.InvocationTargetException e) {
            threw = e.getCause() instanceof IllegalStateException;
        }
        check("T173(e) EMPTY 调 folded() 抛 ISE", threw);
        // T173(c) 单向断言：act 被改动 => 必是 appbrand
        String[] samples = {
                "com.tencent.mm.plugin.base.stub.WXBizEntryActivity",
                "com.tencent.mm.plugin.base.stub.WXCustomSchemeEntryActivity",
                "com.tencent.mm.plugin.appbrand.ui.AppBrandUI",
                "com.tencent.mm.plugin.appbrand.*", "com.a.B", "com.a.*", "LauncherUI"
        };
        int bad = 0;
        for (int i = 0; i < samples.length; i++) {
            String canon = Rules.canonicalAct(samples[i]);
            boolean changed = !canon.equals(samples[i]);
            if (changed && !PackCond.isAppbrand(samples[i])) {
                bad++;
            }
        }
        eq("T173(c) 改了 act 却不是 appbrand 的样本数 == 0", 0, bad);
    }

    // ---------------- effectConflict ----------------

    private static void testEffectConflict() {
        // 本机通配（allow=true）+ 外部精确 -> 冲突（外部 specific 会抢在前面）
        Rules.Rule wildcard = new Rules.Rule("com.a", "com.b", "*", "com.a.*", true);
        Rules.Rule exact = new Rules.Rule("com.a", "com.b", "*", "com.a.B", false);
        check("T26 本机通配 allow=true 与外层精确冲突",
                PackCond.effectConflict(wildcard, exact));

        // 本机精确 + 外部通配：本机 specific 先命中，安全，不是冲突
        Rules.Rule exactAllow = new Rules.Rule("com.a", "com.b", "*", "com.a.B", true);
        Rules.Rule trail = new Rules.Rule("com.a", "com.b", "*", "com.a.*", false);
        check("本机 specific 不被外部通配顶掉（不冲突）",
                !PackCond.effectConflict(exactAllow, trail));

        // 两条都是 deny：重叠无害
        Rules.Rule denyLocal = new Rules.Rule("com.a", "com.b", "*", "com.a.*", false);
        check("两条都 deny 不冲突", !PackCond.effectConflict(denyLocal, exact));

        // 不相交
        Rules.Rule other = new Rules.Rule("com.a", "com.b", "*", "com.x.B", false);
        check("不相交不冲突", !PackCond.effectConflict(wildcard, other));
    }
}
