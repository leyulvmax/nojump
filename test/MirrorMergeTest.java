import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.MirrorMerge;
import com.lyl.nojump.data.PackStore;

/**
 * 系统侧快照回灌镜像时的"保留合并"。
 *
 * <p>锁的是真机上那个致命链路：装包 drain 里每条 {@code OP_ADD_RULE} 都会被 Hook 用
 * {@code Rules.toJson()} 整份快照推回，那份快照不认识 {@code group = "pkg:<packId>"}；
 * 一旦直接覆盖，{@code PackStore.deletable} 的 C3 就永远失配，包装得进去、删不掉
 * （恒回 {@code R_LOCAL_ONLY}）。
 */
public final class MirrorMergeTest {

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

    private static void eq(String name, String expected, String actual) {
        check(name + "（期望 " + expected + "，实际 " + actual + "）",
                expected == null ? actual == null : expected.equals(actual));
    }

    public static void main(String[] args) {
        testGroupSurvives();
        testSystemGroupWins();
        testDifferentKeyNotMatched();
        testEmptyMirrorGroupNotWritten();
        testActStarNormalized();
        testDisabledGroupsMirrorWins();
        testDisabledGroupsAbsentInMirror();
        testNoChangeReturnsSameText();
        testBrokenInputPassThrough();
        testEndToEndC3();
        testHostMismatch();

        System.out.println("PASS " + pass + " / FAIL " + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    // ---------------- 基本保留 ----------------

    private static void testGroupSurvives() {
        String sys = systemJson("com.a", "com.b", "*", "com.b.A", false, null);
        String mir = mirrorJson("com.a", "com.b", "*", "com.b.A", false, "pkg:p");
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        eq("系统侧丢掉的 pkg 分组被镜像补回", "pkg:p", out.rules.get(0).group);
    }

    private static void testSystemGroupWins() {
        String sys = systemJson("com.a", "com.b", "*", "com.b.A", false, "pkg:fresh");
        String mir = mirrorJson("com.a", "com.b", "*", "com.b.A", false, "pkg:stale");
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        eq("系统侧已有分组时不覆盖", "pkg:fresh", out.rules.get(0).group);
    }

    private static void testDifferentKeyNotMatched() {
        String sys = systemJson("com.a", "com.b", "*", "com.b.Other", false, null);
        String mir = mirrorJson("com.a", "com.b", "*", "com.b.A", false, "pkg:p");
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        eq("act 不同不配对", "", out.rules.get(0).group);
    }

    private static void testHostMismatch() {
        String sys = systemJson("com.a", "com.b", "b.com", "com.b.A", false, null);
        String mir = mirrorJson("com.a", "com.b", "a.com", "com.b.A", false, "pkg:p");
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        eq("host 不同不配对", "", out.rules.get(0).group);
    }

    private static void testEmptyMirrorGroupNotWritten() {
        String sys = systemJson("com.a", "com.b", "*", "com.b.A", false, null);
        String mir = mirrorJson("com.a", "com.b", "*", "com.b.A", false, "");
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        eq("镜像那条是自定义（空分组）时不写", "", out.rules.get(0).group);
    }

    /** 派发载荷里 act 可能被补成 "*"，镜像里存的是空串：归一后才能配对。 */
    private static void testActStarNormalized() {
        String sys = mirrorJson("com.a", "com.b", "*", "*", false, null);
        String mir = mirrorJson("com.a", "com.b", "*", "", false, "pkg:p");
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        eq("act 空串与 * 视为同一条", "pkg:p", out.rules.get(0).group);
    }

    // ---------------- disabledGroups ----------------

    private static void testDisabledGroupsMirrorWins() {
        String sys = systemRaw("com.a", "com.b", "*", "com.b.A", null, "[\"pkg:old\"]");
        String mir = mirrorRaw("com.a", "com.b", "*", "com.b.A", "pkg:p", "[]");
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        check("停用表以镜像为准（用户重新启用后必须跟着打开）"
                        + "（实际 " + out.disabledGroups + "）",
                out.disabledGroups.isEmpty());
    }

    private static void testDisabledGroupsAbsentInMirror() {
        // 老版本镜像里没有 disabledGroups 字段：不能因此把系统侧的停用状态清掉
        String sys = systemRaw("com.a", "com.b", "*", "com.b.A", null, "[\"pkg:p\"]");
        String mir = legacyMirrorJson();
        Rules out = Rules.fromJson(MirrorMerge.merge(sys, mir));
        check("镜像缺字段时保留系统侧停用表（实际 " + out.disabledGroups + "）",
                out.disabledGroups.size() == 1 && "pkg:p".equals(out.disabledGroups.get(0)));
    }

    // ---------------- 幂等 / 容错 ----------------

    private static void testNoChangeReturnsSameText() {
        String sys = systemRaw("com.a", "com.b", "*", "com.b.A", "pkg:p", "[]");
        String mir = mirrorRaw("com.a", "com.b", "*", "com.b.A", "pkg:p", "[]");
        String out = MirrorMerge.merge(sys, mir);
        check("无需改动时原样返回（不重写文件、不动 mtime）", out == sys);
    }

    private static void testBrokenInputPassThrough() {
        String sys = "{not json";
        eq("系统侧坏 JSON 原样返回", sys, MirrorMerge.merge(sys, mirrorJson(
                "com.a", "com.b", "*", "com.b.A", false, "pkg:p")));
        String good = systemJson("com.a", "com.b", "*", "com.b.A", false, null);
        eq("镜像为 null 原样返回", good, MirrorMerge.merge(good, null));
        eq("镜像为空串原样返回", good, MirrorMerge.merge(good, ""));
        eq("镜像坏 JSON 原样返回", good, MirrorMerge.merge(good, "{oops"));
        eq("系统侧 null 原样返回", null, MirrorMerge.merge(null, good));
    }

    // ---------------- 端到端：C3 ----------------

    /**
     * 装包 → Hook 整份快照把 group 抹掉 → 合并回灌 → C3 仍成立。
     *
     * <p>这条用例就是真机上"规则装进去了却删不掉"的最小复现。
     */
    private static void testEndToEndC3() {
        // 1) 装包后镜像里这条带着 pkg:packet
        Rules mirror = new Rules();
        Rules.Rule owned = new Rules.Rule("com.a", "com.b", "*", "com.b.A", false);
        owned.group = "pkg:packet";
        mirror.rules.add(owned);
        String mirrorJson = mirror.toJson();

        // 2) Hook 侧快照：同一条规则，但没有 group
        String hookSnapshot = systemJson("com.a", "com.b", "*", "com.b.A", false, null);
        check("（前提）Hook 快照里确实没有分组", hookSnapshot.indexOf("\"group\"") < 0);

        // 3) 合并后落盘
        Rules after = Rules.fromJson(MirrorMerge.merge(hookSnapshot, mirrorJson));
        PackStore.Record rec = new PackStore.Record(owned);
        check("回灌后 C3 仍成立（可删）", PackStore.deletable(rec, after, "pkg:packet"));

        // 4) 反例：不合并直接覆盖，C3 失配 —— 卸载恒回 R_LOCAL_ONLY
        Rules withoutMerge = Rules.fromJson(hookSnapshot);
        check("（对照）直接覆盖则 C3 失配",
                !PackStore.deletable(rec, withoutMerge, "pkg:packet"));
    }

    // ---------------- 工具 ----------------

    private static String systemJson(String src, String dst, String host, String act,
                                     boolean allow, String group) {
        return body(src, dst, host, act, allow, group, "[]", true);
    }

    private static String mirrorJson(String src, String dst, String host, String act,
                                     boolean allow, String group) {
        return body(src, dst, host, act, allow, group, "[]", true);
    }

    private static String systemRaw(String src, String dst, String host, String act,
                                    String group, String disabled) {
        return body(src, dst, host, act, false, group, disabled, true);
    }

    private static String mirrorRaw(String src, String dst, String host, String act,
                                    String group, String disabled) {
        return body(src, dst, host, act, false, group, disabled, true);
    }

    /** 老镜像：整份 JSON 里没有 disabledGroups 这个键 */
    private static String legacyMirrorJson() {
        return "{\n"
                + "  \"version\": 8,\n"
                + "  \"rules\": [\n"
                + "    {\"src\":\"com.a\",\"dst\":\"com.b\",\"host\":\"*\",\"act\":\"com.b.A\","
                + "\"allow\":false,\"group\":\"pkg:p\"}\n"
                + "  ]\n"
                + "}";
    }

    private static String body(String src, String dst, String host, String act,
                               boolean allow, String group, String disabled, boolean withDisabled) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"version\": 8,\n  \"enabled\": true,\n");
        if (withDisabled) {
            sb.append("  \"disabledGroups\": ").append(disabled).append(",\n");
        }
        sb.append("  \"rules\": [\n    {\"src\":\"").append(src)
                .append("\",\"dst\":\"").append(dst)
                .append("\",\"host\":\"").append(host)
                .append("\",\"act\":\"").append(act)
                .append("\",\"allow\":").append(allow);
        if (group != null && !group.isEmpty()) {
            sb.append(",\"group\":\"").append(group).append("\"");
        }
        sb.append("}\n  ]\n}");
        return sb.toString();
    }
}
