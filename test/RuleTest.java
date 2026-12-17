import com.lyl.nojump.core.Rules;

public class RuleTest {
    private static int pass = 0;

    private static void check(boolean z, String str) {
        if (!z) {
            throw new AssertionError("FAIL: " + str);
        }
        pass++;
    }

    private static void eqStr(String str, String str2, String str3) {
        check(str == null ? str2 == null : str.equals(str2), str3 + " -> " + str2 + " (actual " + str + ")");
    }

    public static void main(String[] args) {
        // normalizeAct：调用方常写 .ui.X / ui.X
        eqStr(Rules.normalizeAct("com.tencent.mm", ".plugin.base.stub.WXEntryActivity"),
                "com.tencent.mm.plugin.base.stub.WXEntryActivity", "normalize short");
        eqStr(Rules.normalizeAct("com.tencent.mm", "LauncherUI"),
                "com.tencent.mm.LauncherUI", "normalize dot-less");
        eqStr(Rules.normalizeAct("com.tencent.mm", "com.a.B"),
                "com.a.B", "normalize full");
        eqStr(Rules.normalizeAct("com.tencent.mm", ""), null, "normalize empty");

        // actMatches
        check(Rules.actMatches("*", "com.a.B"), "star matches all");
        check(Rules.actMatches("*", null), "star matches null");
        check(Rules.actMatches("com.a.B", "com.a.B"), "exact");
        check(!Rules.actMatches("com.a.B", "com.a.C"), "exact mismatch");
        check(Rules.actMatches("*.B", "com.a.B"), "suffix wildcard");
        check(!Rules.actMatches("*.C", "com.a.B"), "suffix wildcard mismatch");
        check(Rules.actMatches("com.a.*", "com.a.B"), "prefix wildcard");
        check(Rules.actMatches("B", "com.a.B"), "short name");
        check(!Rules.actMatches("B", "com.a.BC"), "short name must be whole segment");
        check(!Rules.actMatches("com.a.B", null), "pattern vs null");

        // 页面级规则：拦一个页面、其余不动
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.src", "com.dst", "*", "com.dst.PayUI", false));
        eqStr(rules.findActRule("com.src", "com.dst", "com.dst.PayUI", null), "rule:block", "act block hit");
        check(rules.findActRule("com.src", "com.dst", "com.dst.Home", null) == null, "other page no rule");
        check(rules.findRule("com.src", "com.dst", null) == null, "pkg lookup ignores act rule");

        // 包级放行 + 页面级拦截：包级规则不该被页面规则干扰
        rules.rules.add(new Rules.Rule("com.src", "com.dst", "*", "*", true));
        eqStr(rules.findRule("com.src", "com.dst", null), "rule:allow", "pkg allow");
        eqStr(rules.findActRule("com.src", "com.dst", "com.dst.PayUI", null), "rule:block", "act still wins");

        // 包级拦截 + 页面级放行：整体严格、单页放行
        Rules rules2 = new Rules();
        rules2.rules.add(new Rules.Rule("com.src", "com.dst", "*", "*", false));
        rules2.rules.add(new Rules.Rule("com.src", "com.dst", "*", "com.dst.Home", true));
        eqStr(rules2.findActRule("com.src", "com.dst", "com.dst.Home", null), "rule:allow", "page allow over app block");
        check(rules2.findActRule("com.src", "com.dst", "com.dst.Other", null) == null, "other page falls to app rule");
        eqStr(rules2.findRule("com.src", "com.dst", null), "rule:block", "app block");

        // 通配规则排在精确规则前面时，精确规则仍然优先
        Rules rules3 = new Rules();
        rules3.rules.add(new Rules.Rule("com.src", "com.dst", "*", "*.WebUI", false));
        rules3.rules.add(new Rules.Rule("com.src", "com.dst", "*", "com.dst.PayWebUI", true));
        eqStr(rules3.findActRule("com.src", "com.dst", "com.dst.PayWebUI", null), "rule:allow", "exact beats wildcard");

        // 来源/目标不匹配就不该命中
        check(rules3.findActRule("com.other", "com.dst", "com.dst.PayWebUI", null) == null, "src mismatch");
        check(rules3.findActRule("com.src", "com.other", "com.dst.PayWebUI", null) == null, "dst mismatch");

        // host 维度仍然有效
        Rules rules4 = new Rules();
        rules4.rules.add(new Rules.Rule("com.src", "com.dst", "evil.com", "com.dst.B", false));
        eqStr(rules4.findActRule("com.src", "com.dst", "com.dst.B", "evil.com"), "rule:block", "host matches");
        check(rules4.findActRule("com.src", "com.dst", "com.dst.B", "good.com") == null, "host mismatch");

        // hasActRules
        check(!new Rules().hasActRules(), "no act rules");
        check(rules3.hasActRules(), "has act rules");

        // Rule.key 带上 act，避免不同页面规则互相覆盖
        check(!new Rules.Rule("a", "b", "*", "*", true).key()
                .equals(new Rules.Rule("a", "b", "*", "a.B", true).key()), "key includes act");
        check(new Rules.Rule("a", "b", "*", "", true).act.equals("*"), "empty act -> star");

        // payBackTtlSec=0 是坏配置（残留值）：会把支付回程窗口直接关死，读入按默认 5 分钟兜底
        Rules rDefault = Rules.fromJson("{}");
        check(rDefault.payBackTtlSec == 300, "payBackTtlSec default 300, actual " + rDefault.payBackTtlSec);
        Rules rZero = Rules.fromJson("{\"payBackTtlSec\":0}");
        check(rZero.payBackTtlSec == 300, "payBackTtlSec 0 falls back to default 300, actual " + rZero.payBackTtlSec);
        Rules rFive = Rules.fromJson("{\"payBackTtlSec\":5}");
        check(rFive.payBackTtlSec == 5, "payBackTtlSec explicit 5 kept, actual " + rFive.payBackTtlSec);
        Rules rNeg = Rules.fromJson("{\"payBackTtlSec\":-1}");
        check(rNeg.payBackTtlSec == 300, "payBackTtlSec negative falls back to 300, actual " + rNeg.payBackTtlSec);

        System.out.println("ALL PASS (" + pass + " checks)");
    }
}
