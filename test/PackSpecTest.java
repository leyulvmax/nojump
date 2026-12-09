import com.lyl.nojump.data.PackSpec;

/**
 * PackSpec 的严格解析测试（对应 v15 §16.1 的 T01-T22 中可在纯 JVM 完成的部分）。
 *
 * <p>T01 是静态检查（PackSpec / PackInstaller 不得出现 RuleFile.parse 等），
 * 用 grep 做，不在本类里重复实现 —— 用字符串搜索冒充“静态检查”很容易假绿。
 */
public final class PackSpecTest {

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
        testHappyPath();
        testActSyntax();
        testFieldRules();
        testPackLevel();
        testRejectedIndex();
        testVersionAndTop();

        System.out.println("PackSpecTest: PASS " + pass + " / FAIL " + fail);
        if (fail != 0) {
            System.exit(1);
        }
    }

    // ---------------- T02 ----------------

    private static void testHappyPath() {
        String text = pack(
                rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.TargetActivity\"", "false")
                        + "," + rule("\"com.a\"", "\"com.c\"", "\"*\"", "\"com.c.*\"", "false")
                        + "," + rule("\"com.a\"", "\"com.d\"", "\"*\"", "\"LauncherUI\"", "false")
                        + "," + rule("\"com.a\"", "\"com.e\"", "\"*\"", "\"*\"", "false")
                        + "," + rule("\"com.a\"", "\"com.f\"", "\"*\"", "\"com.f.A\"", "true")
                        + "," + rule("\"com.a\"", "\"com.g\"", "\"*\"", "\"com.g.B\"", "false"),
                null);
        PackSpec.Parsed p = PackSpec.parseStrict(text);
        // 这 6 条里故意混了 2 条不合规的（短类名 / 整应用）；allow=true 从 2.2.6 起合法，
        // 所以 accepted=4、rejected=2：T02 要验的是“逐条独立判定、不互相污染”。
        eq("T02 accepted=4", "4", String.valueOf(p.accepted.size()));
        eq("T02 rejected=2", "2", String.valueOf(p.rejected.size()));
        // 只有 com.c.* 是写入形态带 '*' 的通配；LauncherUI / "*" 都被拒
        eq("T02 wildcardCount", "1", String.valueOf(p.wildcardCount));
    }

    // ---------------- T04-T13：act 语法 ----------------

    private static void testActSyntax() {
        eq("T04 FULL", "FULL",
                PackSpec.classifyExternal("com.example.TargetActivity").name());
        eq("T06 前缀通配", "PREFIX_WILDCARD",
                PackSpec.classifyExternal("com.example.*").name());
        eq("T07 整应用", "ERR_ACT_WHOLE_APP", codeOf("com.example", "*"));
        eq("T08 首星", "ERR_ACT_LEAD_WILDCARD", codeOf("com.example", "*.FooActivity"));
        eq("T08 双星", "ERR_ACT_LEAD_WILDCARD", codeOf("com.example", "*.*"));
        eq("T09 短类名", "ERR_ACT_SIMPLE_NAME", codeOf("com.example", "LauncherUI"));
        eq("T10 中间星", "ERR_ACT_FORMAT", codeOf("com.example", "com.*.Foo"));
        eq("T11 半段前缀", "ERR_ACT_FORMAT", codeOf("com.example", "com.example.F*"));
        eq("T11 双星结尾", "ERR_ACT_FORMAT", codeOf("com.example", "com.example.**"));
        eq("T11 首星带点", "ERR_ACT_LEAD_WILDCARD", codeOf("com.example", "*.Foo"));
        eq("T12 单段前缀", "ERR_ACT_BAD_PREFIX", codeOf("com.example", "com.*"));
        eq("T12 多星", "ERR_ACT_MULTI_STAR", codeOf("com.example", "com.example.a.*.*"));
        eq("T13 空白", "ERR_ACT_WHITESPACE", codeOf("com.example", "  com.example.A  "));
        eq("T13 单点", "ERR_ACT_FORMAT", codeOf("com.example", "."));

        // T05：相对类名按 dst 展开，写入时必须写展开后的全类名
        String text = pack(rule("\"com.a\"", "\"com.example\"", "\"*\"",
                "\".TargetActivity\"", "false"), null);
        PackSpec.Parsed p = PackSpec.parseStrict(text);
        eq("T05 相对类名被接受", "1", String.valueOf(p.accepted.size()));
        eq("T05 展开为全类名", "com.example.TargetActivity", p.accepted.get(0).act);
        // 相对类名 + 非法 dst
        eq("T14 相对类名但 dst 是通配", "ERR_ACT_RELATIVE_NO_DST",
                codeOfWithDst("\".A\"", "\"*\""));
    }

    // ---------------- T14-T18：字段级 ----------------

    private static void testFieldRules() {
        // act 缺失 / null / 空串
        String noAct = "{\"src\":\"com.a\",\"dst\":\"com.b\",\"host\":\"*\",\"allow\":false}";
        eq("T14 act 缺失", "ERR_ACT_MISSING", firstCode(noAct));
        eq("T14 act=null", "ERR_ACT_NULL",
                firstCode(rule("\"com.a\"", "\"com.b\"", "\"*\"", "null", "false")));
        eq("T14 act 空串", "ERR_ACT_EMPTY",
                firstCode(rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"\"", "false")));

        // T15：src / dst 通配
        eq("T15 src 通配", "ERR_SRC_WILDCARD",
                firstCode(rule("\"*\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false")));
        eq("T15 dst 通配", "ERR_DST_WILDCARD",
                firstCode(rule("\"com.a\"", "\"*\"", "\"*\"", "\"com.b.A\"", "false")));

        // T16：allow 必须显式布尔。true 从 2.2.6 起合法（放行规则能进包），
        // 但「省略」不再默认成任何一侧 —— 放行和拦截都必须由作者写出来。
        eq("T16 allow 缺失", "ERR_ALLOW_MISSING", firstCode(
                "{\"src\":\"com.a\",\"dst\":\"com.b\",\"host\":\"*\",\"act\":\"com.b.A\"}"));
        eq("T16 allow=\"false\"", "ERR_ALLOW_TYPE",
                firstCode(rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "\"false\"")));
        PackSpec.Parsed allowPack = PackSpec.parseStrict(pack(
                rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "true"), null));
        eq("T16 allow=true 接受", "1", String.valueOf(allowPack.accepted.size()));
        eq("T16 allow=true 原样保留", "true",
                String.valueOf(allowPack.accepted.get(0).allow));
        eq("T16 放行条数计入 allowCount", "1",
                String.valueOf(allowPack.allowCount()));

        // T17 / T18：字节长度（UTF-8，不是 String.length()）
        String ok255 = "com.a." + rep('b', 249);        // 6 + 249 = 255
        String bad258 = "com.a." + rep('b', 252);       // 258
        eq("T17 255 字节通过", null,
                codeOf("com.a", ok255));
        eq("T17 258 字节拒绝", "ERR_FIELD_LONG",
                codeOf("com.a", bad258));
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 65; i++) {
            emoji.append("\uD83D\uDE00");               // 每个 4 字节，共 260
        }
        eq("T18 emoji 按 4 字节计", "ERR_FIELD_LONG",
                codeOf("com.a", emoji.toString()));
        // 64 个 emoji = 256 字节，长度刚好过关（语法仍然非法 -> ERR_ACT_FORMAT）
        StringBuilder emoji64 = new StringBuilder();
        for (int i = 0; i < 64; i++) {
            emoji64.append("\uD83D\uDE00");
        }
        // 256 字节刚好通过长度检查，紧跟着被语法拦下（无点全是 emoji -> SIMPLE_NAME）。
        // 这条断言的重点是“不是 ERR_FIELD_LONG”：上一行与这一行合起来才证明
        // 长度判据用的是 UTF-8 字节数、且边界值确实放行到下一层检查。
        eq("T18 256 字节边界通过长度检查", "ERR_ACT_SIMPLE_NAME",
                codeOf("com.a", emoji64.toString()));
    }

    // ---------------- T19-T21：包级 ----------------

    private static void testPackLevel() {
        // T19：100 条 × 四字段各 200 字节 = 80000 > 65536 -> 整包拒绝
        String src = "a." + rep('b', 198);
        String act = "com." + rep('c', 196);
        StringBuilder rules = new StringBuilder();
        for (int i = 0; i < 100; i++) {
            if (i > 0) {
                rules.append(",");
            }
            rules.append(rule(q(src), q(src), q(rep('h', 200)), q(act), "false"));
        }
        eq("T19 四字段合计超 64KB", "ERR_FIELDS_TOO_BIG",
                thrown(pack(rules.toString(), null)));

        // T20：条数
        StringBuilder many = new StringBuilder();
        for (int i = 0; i < 101; i++) {
            if (i > 0) {
                many.append(",");
            }
            many.append(rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false"));
        }
        eq("T20 101 条", "ERR_TOO_MANY", thrown(pack(many.toString(), null)));
        eq("T20 0 条", "ERR_TOO_FEW", thrown(pack("", null)));

        // T21：host 与三名单
        eq("T21 host 非通配", "ERR_HOST_NOT_WILDCARD",
                firstCode(rule("\"com.a\"", "\"com.b\"", "\"example.com\"", "\"com.b.A\"", "false")));
        eq("T21 host 缺失", "ERR_HOST_MISSING", firstCode(
                "{\"src\":\"com.a\",\"dst\":\"com.b\",\"act\":\"com.b.A\",\"allow\":false}"));
        eq("T21 名单非空", "ERR_NAMES_NOT_EMPTY", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,"
                        + "\"denyCallerPackages\":[\"com.x\"],\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false")
                        + "]}"));
        eq("T21 名单不是数组", "ERR_NAMES_TYPE", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,"
                        + "\"allowCallerPackages\":\"x\",\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false")
                        + "]}"));
    }

    // ---------------- 单条拒绝的下标 ----------------

    private static void testRejectedIndex() {
        String text = pack(
                rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false")
                        + "," + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"*\"", "false")
                        + "," + rule("\"com.a\"", "\"com.c\"", "\"*\"", "\"com.c.A\"", "false"),
                null);
        PackSpec.Parsed p = PackSpec.parseStrict(text);
        eq("拒绝 1 条", "1", String.valueOf(p.rejected.size()));
        eq("拒绝下标是 1", "1", String.valueOf(p.rejected.get(0).index));
        eq("拒绝码", "ERR_ACT_WHOLE_APP", p.rejected.get(0).code);
        eq("接受 2 条", "2", String.valueOf(p.accepted.size()));

        // 元素不是对象
        String notObject = pack("\"x\"", null);
        PackSpec.Parsed p2 = PackSpec.parseStrict(notObject);
        eq("元素不是对象 -> ERR_RULE_NOT_OBJECT", "ERR_RULE_NOT_OBJECT",
                p2.rejected.get(0).code);

        // 未知字段
        String unknown = pack("{\"src\":\"com.a\",\"dst\":\"com.b\",\"host\":\"*\","
                + "\"act\":\"com.b.A\",\"allow\":false,\"extra\":1}", null);
        eq("条目未知字段 -> ERR_FIELD_UNKNOWN", "ERR_FIELD_UNKNOWN",
                PackSpec.parseStrict(unknown).rejected.get(0).code);
    }

    // ---------------- T22：顶层与版本 ----------------

    private static void testVersionAndTop() {
        eq("T22 version=7", "ERR_VERSION_UNSUPPORTED", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":7,\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false") + "]}"));
        eq("T22 version 缺失", "ERR_VERSION_MISSING", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false") + "]}"));
        eq("T22 version=\"8\"", "ERR_VERSION_TYPE", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":\"8\",\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false") + "]}"));
        eq("T22 顶层是数组", "ERR_TOP_NOT_OBJECT", thrown("[]"));
        eq("T22 rules 不是数组", "ERR_RULES_NOT_ARRAY", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,\"rules\":{}}"));
        eq("T22 format 不符", "ERR_FORMAT_MISMATCH", thrown(
                "{\"format\":\"nojump-rules\",\"schema\":1,\"version\":8,\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false") + "]}"));
        eq("T22 schema 不符", "ERR_SCHEMA_MISMATCH", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":2,\"version\":8,\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false") + "]}"));
        eq("T22 运行态字段", "ERR_RUNTIME_FIELD", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,\"askAll\":true,\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false") + "]}"));
        eq("T22 未知顶层字段", "ERR_UNKNOWN_FIELD", thrown(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,\"foo\":1,\"rules\":["
                        + rule("\"com.a\"", "\"com.b\"", "\"*\"", "\"com.b.A\"", "false") + "]}"));
    }

    // ---------------- 工具 ----------------

    private static String pack(String rules, String ignored) {
        return "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,\"rules\":["
                + rules + "]}";
    }

    private static String rule(String src, String dst, String host, String act, String allow) {
        StringBuilder b = new StringBuilder("{");
        boolean first = true;
        if (src != null) {
            b.append("\"src\":").append(src);
            first = false;
        }
        if (dst != null) {
            if (!first) {
                b.append(",");
            }
            b.append("\"dst\":").append(dst);
            first = false;
        }
        if (host != null) {
            if (!first) {
                b.append(",");
            }
            b.append("\"host\":").append(host);
            first = false;
        }
        if (act != null) {
            if (!first) {
                b.append(",");
            }
            b.append("\"act\":").append(act);
            first = false;
        }
        if (allow != null) {
            if (!first) {
                b.append(",");
            }
            b.append("\"allow\":").append(allow);
        }
        return b.append("}").toString();
    }

    private static String q(String s) {
        return "\"" + s + "\"";
    }

    private static String rep(char c, int n) {
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            b.append(c);
        }
        return b.toString();
    }

    /** 单条规则的拒绝码；接受则返回 null。 */
    private static String firstCode(String ruleJson) {
        PackSpec.Parsed p = PackSpec.parseStrict(pack(ruleJson, null));
        if (p.rejected.isEmpty()) {
            return null;
        }
        return p.rejected.get(0).code;
    }

    /** 用给定 dst 与 act 组一条规则，返回拒绝码；接受返回 null。 */
    private static String codeOf(String dst, String act) {
        return firstCode(rule("\"com.a\"", q(dst), "\"*\"", q(act), "false"));
    }

    private static String codeOfWithDst(String actJson, String dstJson) {
        return firstCode(rule("\"com.a\"", dstJson, "\"*\"", actJson, "false"));
    }

    /** 整包失败时返回错误码；成功返回 null。 */
    private static String thrown(String text) {
        try {
            PackSpec.parseStrict(text);
            return null;
        } catch (PackSpec.PackException e) {
            return e.code;
        }
    }
}
