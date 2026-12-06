import android.content.Intent;

import com.lyl.nojump.core.Decision;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.Engine;
import com.lyl.nojump.core.PkgCache;
import com.lyl.nojump.core.RuleStore;
import com.lyl.nojump.core.Rules;

/**
 * Engine 完整判定链的集成测试（JVM）。
 *
 * <p>规则匹配本身已经由 RuleTest 覆盖，这里验的是**分支顺序** —— 也就是「同一份规则，
 * 先被哪一档拦住」。指导书点名的几个易错点都在这里：
 * 页面规则压过整应用规则、黑名单压过放行规则、目标白名单压过默认询问、
 * 同应用默认放行但广告页要问、分享不打扰。
 *
 * <p>依赖两个只在测试里用的入口：{@link PkgCache#setReadyForTest} /
 * {@link RuleStore#setForTest}。生产路径不调用它们，行为不变；{@link Diag#setQuietForTest}
 * 只是让 JVM 里别真往 /data/system/appjump 写日志。
 */
public final class EngineFlowTest {
    private static int pass = 0;

    /** caller 的 uid / 目标应用的 uid，都不能是 1000（1000 直接按系统调用放行） */
    private static final int UID_CALLER = 10100;
    private static final int UID_TARGET = 10200;

    private static void check(boolean ok, String name) {
        if (!ok) {
            throw new AssertionError("FAIL: " + name);
        }
        pass++;
    }

    /** 断言「动作 + 原因」两件事：只对原因会让「怎么拦的」和「为什么拦」脱节 */
    private static void expect(String name, Intent intent, String caller, Rules rules,
                               int action, String reason) {
        RuleStore.setForTest(rules);
        Decision decision = Engine.decide(intent, UID_CALLER, caller, 0);
        check(decision != null, name + " 有判定结果");
        String actual = decision.action + ":" + decision.reason;
        String want = action + ":" + reason;
        check(actual.equals(want), name + " 期望 " + want + "，实际 " + actual);
    }

    /** 一个普通的跨应用显式跳转 */
    private static Intent jumpTo(String pkg) {
        Intent intent = new Intent();
        intent.setPackage(pkg);
        return intent;
    }

    /** 一个跳到具体页面的显式跳转 */
    private static Intent jumpTo(String pkg, String act) {
        Intent intent = new Intent();
        intent.setClassName(pkg, act);
        return intent;
    }

    public static void main(String[] args) {
        Diag.setQuietForTest(true);
        PkgCache.resetForTest();
        PkgCache.setReadyForTest(true);
        PkgCache.putAppForTest("com.a", UID_CALLER, false);
        PkgCache.putAppForTest("com.b", UID_TARGET, false);
        PkgCache.putAppForTest("com.sys", 10300, true);

        plainCrossApp();
        appRule();
        pageRule();
        pageBeatsApp();
        hostRule();
        blacklistBeatsRule();
        targetAllowlist();
        shareAllowed();
        sameApp();
        sameApp();
        systemApp();
        logOnly();
        flowReuse();

        System.out.println("ALL PASS (" + pass + " checks)");
    }

    /** 没有规则：跨应用要问 */
    private static void plainCrossApp() {
        expect("无规则的跨应用跳转", jumpTo("com.b"), "com.a", new Rules(),
                Decision.ASK, "cross-app");
    }

    /** 应用级规则直接给结论，不再问 */
    private static void appRule() {
        Rules allow = new Rules();
        allow.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        expect("应用级放行规则", jumpTo("com.b"), "com.a", allow,
                Decision.ALLOW, "rule-allow");

        Rules block = new Rules();
        block.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        expect("应用级拦截规则", jumpTo("com.b"), "com.a", block,
                Decision.BLOCK, "rule-block");
    }

    /** 页面级规则：只对那一个页面生效，别的页面照常问 */
    private static void pageRule() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "com.b.Pay", false));
        expect("页面级拦截命中", jumpTo("com.b", "com.b.Pay"), "com.a", rules,
                Decision.BLOCK, "act-block");
        expect("同应用其他页面不受影响", jumpTo("com.b", "com.b.Home"), "com.a", rules,
                Decision.ASK, "cross-app");
    }

    /** 页面级放行 + 应用级拦截：那个页面按页面规则放行，其余仍按应用规则拦 */
    private static void pageBeatsApp() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "com.b.Pay", true));
        expect("页面放行压过应用拦截", jumpTo("com.b", "com.b.Pay"), "com.a", rules,
                Decision.ALLOW, "act-allow");
        expect("其他页面仍按应用规则拦", jumpTo("com.b", "com.b.Home"), "com.a", rules,
                Decision.BLOCK, "rule-block");
    }

    /** 域名规则：同一条规则按 host 决定命中与否，且大小写不敏感 */
    private static void hostRule() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "evil.com", "*", false));

        Intent hit = jumpTo("com.b");
        hit.setData(android.net.Uri.parse("https://evil.com/promo"));
        expect("域名命中", hit, "com.a", rules, Decision.BLOCK, "rule-block");

        Intent sub = jumpTo("com.b");
        sub.setData(android.net.Uri.parse("https://ads.evil.com/promo"));
        expect("子域名也算命中", sub, "com.a", rules, Decision.BLOCK, "rule-block");

        Intent miss = jumpTo("com.b");
        miss.setData(android.net.Uri.parse("https://good.com/promo"));
        expect("别的域名不命中", miss, "com.a", rules, Decision.ASK, "cross-app");

        Intent upper = jumpTo("com.b");
        upper.setData(android.net.Uri.parse("https://EVIL.COM/promo"));
        expect("域名大小写不敏感", upper, "com.a", rules, Decision.BLOCK, "rule-block");

        Intent trailing = jumpTo("com.b");
        trailing.setData(android.net.Uri.parse("https://evil.com./promo"));
        expect("域名末尾的点不敏感", trailing, "com.a", rules, Decision.BLOCK, "rule-block");
    }

    /** 黑名单是对整个应用的定性：单条放行规则不能推翻它 */
    private static void blacklistBeatsRule() {
        Rules rules = new Rules();
        rules.denyCallerPackages.add("com.a");
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        expect("黑名单压过放行规则", jumpTo("com.b"), "com.a", rules,
                Decision.BLOCK, "caller-blacklist");
    }

    /** 目标白名单：显式规则仍然优先，没有规则就静默放行 */
    private static void targetAllowlist() {
        Rules rules = new Rules();
        rules.allowTargetPackages.add("com.b");
        expect("目标白名单放行", jumpTo("com.b"), "com.a", rules,
                Decision.ALLOW, "target-allowlist");

        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        expect("显式拦截压过白名单", jumpTo("com.b"), "com.a", rules,
                Decision.BLOCK, "rule-block");
    }

    /** 分享不打扰：这是用户自己的两次点击 */
    private static void shareAllowed() {
        Intent intent = jumpTo("com.b");
        intent.setAction(Intent.ACTION_SEND);
        expect("分享跳转放行", intent, "com.a", new Rules(), Decision.ALLOW, "share");
    }

    /** 同应用：默认放行，但认得出的广告页要问 */
    private static void sameApp() {
        expect("同应用普通页面放行", jumpTo("com.a", "com.a.Main"), "com.a", new Rules(),
                Decision.ALLOW, "same-app");

        expect("同应用广告页要问",
                jumpTo("com.a", "com.bytedance.sdk.openadsdk.TTFullScreenVideoActivity"),
                "com.a", new Rules(), Decision.ASK, "ad-activity");

        // 用户自己给这个应用存过「同应用」规则：规则优先于「广告页要问」
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.a", "*",
                "com.bytedance.sdk.openadsdk.TTFullScreenVideoActivity", true));
        expect("同应用规则压过广告页识别",
                jumpTo("com.a", "com.bytedance.sdk.openadsdk.TTFullScreenVideoActivity"),
                "com.a", rules, Decision.ALLOW, "inner-rule-allow");
    }

    /** 系统应用默认放行（例外名单里的除外） */
    private static void systemApp() {
        expect("系统应用放行", jumpTo("com.sys"), "com.a", new Rules(),
                Decision.ALLOW, "system-app");

        Rules rules = new Rules();
        rules.systemAppExceptions.add("com.sys");
        expect("例外名单里的系统应用照常问", jumpTo("com.sys"), "com.a", rules,
                Decision.ASK, "cross-app");
    }

    /** 仅记录模式：拦的结论降级成放行，但原因里保留「本来要拦」 */
    private static void logOnly() {
        Rules rules = new Rules();
        rules.logOnly = true;
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        expect("仅记录模式不真拦", jumpTo("com.b"), "com.a", rules,
                Decision.ALLOW, "logonly:rule-block");
    }

    /**
     * 用户刚点过「允许」：同方向很快再来一次属于同一次点击的续集，直接放行；
     * 超过重复窗口（1.2 秒）就该重新问 —— 这是 1.9.2 修的那个「2~3 秒后不弹框直接跳」。
     */
    private static void flowReuse() {
        com.lyl.nojump.core.Flow.clearForTest();
        com.lyl.nojump.core.Flow.mark("com.a", "com.b");
        expect("刚放行过的同一跳放行", jumpTo("com.b"), "com.a", new Rules(),
                Decision.ALLOW, "flow");

        com.lyl.nojump.core.Flow.clearForTest();
        com.lyl.nojump.core.Flow.mark("com.a", "com.b");
        sleep(1400);
        expect("过了重复窗口要重新问", jumpTo("com.b"), "com.a", new Rules(),
                Decision.ASK, "cross-app");
        com.lyl.nojump.core.Flow.clearForTest();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException unused) {
            Thread.currentThread().interrupt();
        }
    }
}
