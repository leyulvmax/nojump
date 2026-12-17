import android.content.Intent;
import android.net.Uri;

import com.lyl.nojump.core.AppBrandWatch;
import com.lyl.nojump.core.Decision;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.Engine;
import com.lyl.nojump.core.Flow;
import com.lyl.nojump.core.PkgCache;
import com.lyl.nojump.core.RuleStore;
import com.lyl.nojump.core.Rules;

/**
 * 外部 App 唤起微信小程序这条链的判定测试（JVM，无设备）。
 *
 * <p>来自 CoolApk 反馈 + 1.9.7 诊断日志「中国银行跳转微信小程序，不管拒绝还是询问都拦不了」：
 * <pre>
 *   10:04:05  bocmbci → com.tencent.mm / LauncherUI            decision=ask   cross-app
 *   10:04:05  com.tencent.mm → com.tencent.mm / WXBizEntryActivity
 *             data=weixin://dl/jumpWxa/?appid=...             decision=allow inner-rule-allow
 *   10:04:06  com.tencent.mm → AppBrandLaunchProxyUI           decision=allow appbrand-rule-allow
 *   10:04:06  com.tencent.mm → AppBrandUI00                    decision=allow inner-rule-allow
 *   10:05:57  bocmbci → LauncherUI                             decision=block rule-block（照样进）
 * </pre>
 * 三处断点：jumpWxa 没被认成小程序链接；规则查询在拿到外部发起方后仍回落到 caller 的
 * 「微信→微信 小程序允许」；外部 OpenSDK 只起 LauncherUI 时没记下发起方。
 */
public final class WeChatJumpTest {
    private static int pass = 0;

    private static final String WX = "com.tencent.mm";
    private static final String BOC = "com.chinamworld.bocmbci";
    private static final int UID_WX = 10273;
    private static final int UID_BOC = 10294;
    private static final String APPBRAND = Rules.WX_APPBRAND_ANY;

    private static void check(boolean ok, String name) {
        if (!ok) {
            throw new AssertionError("FAIL: " + name);
        }
        pass++;
    }

    private static void eq(String actual, String want, String name) {
        check(want.equals(actual), name + " 期望 " + want + "，实际 " + actual);
    }

    private static Intent launcher() {
        Intent intent = new Intent();
        intent.setClassName(WX, "com.tencent.mm.ui.LauncherUI");
        intent.setFlags(0x10000000);
        return intent;
    }

    private static Intent biz(String uri) {
        Intent intent = new Intent();
        intent.setClassName(WX, "com.tencent.mm.plugin.base.stub.WXBizEntryActivity");
        intent.setFlags(0x10000000);
        if (uri != null) {
            intent.setData(Uri.parse(uri));
        }
        return intent;
    }

    private static Intent proxy() {
        Intent intent = new Intent();
        intent.setClassName(WX, "com.tencent.mm.plugin.appbrand.launching.AppBrandLaunchProxyUI");
        intent.setFlags(0x10000000);
        return intent;
    }

    private static Intent container() {
        Intent intent = new Intent();
        intent.setClassName(WX, "com.tencent.mm.plugin.appbrand.ui.AppBrandUI00");
        intent.setFlags(0x10000000);
        return intent;
    }

    private static final String JUMP_WXA =
            "weixin://dl/jumpWxa/?appid=wxb1214b15f1e07e06&userName=gh_e12510ee9f83@app&path=%2Fpages%2Findex%2Findex";
    private static final String BUSINESS = "weixin://dl/business/?t=abc123";

    private static Decision decide(Intent intent, int uid, String caller, Rules rules) {
        RuleStore.setForTest(rules);
        return Engine.decide(intent, uid, caller, 0);
    }

    private static void expect(String name, Intent intent, int uid, String caller, Rules rules,
                               int action, String reason) {
        Decision d = decide(intent, uid, caller, rules);
        check(d != null, name + " 有判定");
        eq(d.action + ":" + d.reason, action + ":" + reason, name);
    }

    /** 每个人群里最典型的那条规则：微信 → 微信 / 小程序页面 / 允许 */
    private static Rules wxInnerAllow() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule(WX, WX, "*", APPBRAND, true));
        return rules;
    }

    public static void main(String[] args) {
        Diag.setQuietForTest(true);
        PkgCache.resetForTest();
        PkgCache.setReadyForTest(true);
        PkgCache.putAppForTest(WX, UID_WX, false);
        PkgCache.putAppForTest(BOC, UID_BOC, false);

        jumpWxaRecognized();
        originRulesOnly();
        pendingAskDedupesChain();
        weakOrigin();
        allowReplayPassesChain();
        nonMiniWeixinUriUntouched();

        System.out.println("ALL PASS (" + pass + " checks)");
    }

    /** 1) weixin://dl/jumpWxa 必须识别成小程序链接；否则 WXBizEntryActivity 走 same-app 静默放行 */
    private static void jumpWxaRecognized() {
        AppBrandWatch.clear();
        Flow.clearForTest();
        expect("jumpWxa 被认成小程序（无规则时要求询问）",
                biz(JUMP_WXA), UID_WX, WX, new Rules(), Decision.ASK, "appbrand-external");

        AppBrandWatch.clear();
        Flow.clearForTest();
        expect("business 链接照旧识别",
                biz(BUSINESS), UID_WX, WX, new Rules(), Decision.ASK, "appbrand-external");

        // 同一个 WXBizEntryActivity，但链接不是小程序协议（扫一扫 / 朋友圈…）：仍按普通同应用放行
        AppBrandWatch.clear();
        Flow.clearForTest();
        expect("非小程序 weixin:// 链接不受影响",
                biz("weixin://dl/moments"), UID_WX, WX, new Rules(), Decision.ALLOW, "same-app");
    }

    /**
     * 2) 拿到外部发起方时只认它的规则，不能再回落到 caller（微信）名下的「小程序允许」。
     *
     * <p>诊断里 10:04:06 的 AppBrandLaunchProxyUI = appbrand-rule-allow 就是被
     * 「微信 → 微信 plugin.appbrand.* allow」垫过去的 —— 那是用户在来源显示为微信的
     * 弹框上点过记住（或全部询问模式里存的），对所有外部 App 都生效。
     */
    private static void originRulesOnly() {
        // 没有外部发起方时，老行为保留：微信 → 微信 允许 命中
        AppBrandWatch.clear();
        Flow.clearForTest();
        expect("无发起方：微信内部规则仍生效",
                biz(JUMP_WXA), UID_WX, WX, wxInnerAllow(), Decision.ALLOW, "appbrand-rule-allow");

        // 有外部发起方（中国银行）：微信内部规则不再兜底，必须询问
        AppBrandWatch.clear();
        Flow.clearForTest();
        AppBrandWatch.note(BOC);
        expect("有外部发起方：微信内部允许规则不兜底",
                biz(JUMP_WXA), UID_WX, WX, wxInnerAllow(), Decision.ASK, "appbrand-external");

        // 代理页同理（日志里就是这么被放过去的）
        AppBrandWatch.clear();
        Flow.clearForTest();
        AppBrandWatch.note(BOC);
        expect("有外部发起方：代理页也不再被微信规则放行",
                proxy(), UID_WX, WX, wxInnerAllow(), Decision.ASK, "appbrand-external");

        // 发起方自己的规则优先
        AppBrandWatch.clear();
        Flow.clearForTest();
        AppBrandWatch.note(BOC);
        Rules block = wxInnerAllow();
        block.rules.add(0, new Rules.Rule(BOC, WX, "*", APPBRAND, false));
        expect("发起方的拦截规则生效",
                biz(JUMP_WXA), UID_WX, WX, block, Decision.BLOCK, "appbrand-rule-block");

        AppBrandWatch.clear();
        Flow.clearForTest();
        AppBrandWatch.note(BOC);
        Rules allow = wxInnerAllow();
        allow.rules.add(0, new Rules.Rule(BOC, WX, "*", APPBRAND, true));
        expect("发起方自己的允许规则生效",
                biz(JUMP_WXA), UID_WX, WX, allow, Decision.ALLOW, "appbrand-rule-allow");
    }

    /**
     * 3) 外层「某应用 → 微信」已经弹框时，内层链路要静默等待，不能第二个框 / 直接放行。
     *
     * <p>模拟 StarterHook 在同一跳里记下弱发起方，之后的 WXBizEntry / 代理页 / 容器页
     * 都必须被 dedup / wakeup 挡下；用户点允许重放（clear + noteAllow）之后又必须放行。
     */
    private static void pendingAskDedupesChain() {
        AppBrandWatch.clear();
        Flow.clearForTest();
        Rules rules = wxInnerAllow();

        // 外层：中国银行 → 微信主界面：被询问，并记下「刚问过」
        expect("外层 中国银行 → 微信", launcher(), UID_BOC, BOC, rules, Decision.ASK, "cross-app");
        check(AppBrandWatch.askedRecently(0L), "外层询问后记下刚问过");

        // StarterHook 对 OpenSDK 这种「只起 LauncherUI」的调用方记弱发起方
        AppBrandWatch.noteWeak(BOC);
        eq(AppBrandWatch.recent(), BOC, "弱发起方可查");

        // 通道 B 立即触发微信自己的内层跳：不能第二个框，也不能被旧规则放走
        expect("等待决定时 WXBizEntry 静默挡下",
                biz(JUMP_WXA), UID_WX, WX, rules, Decision.BLOCK, "appbrand-dedup");
        expect("等待决定时代理页静默挡下",
                proxy(), UID_WX, WX, rules, Decision.BLOCK, "appbrand-dedup");
        expect("等待决定时容器页静默挡下",
                container(), UID_WX, WX, rules, Decision.BLOCK, "appbrand-wakeup");
    }

    /** 弱发起方只在短窗口内有效；强信号优先；清空后都没了 */
    private static void weakOrigin() {
        AppBrandWatch.clear();
        check(AppBrandWatch.recent() == null, "清空后没有发起方");
        AppBrandWatch.noteWeak("com.a");
        eq(AppBrandWatch.recent(), "com.a", "弱发起方可查");
        AppBrandWatch.note("com.b");
        eq(AppBrandWatch.recent(), "com.b", "强信号盖过弱信号");
        AppBrandWatch.clear();
        check(AppBrandWatch.recent() == null, "清空后弱发起方也清掉");

        // 桌面之类的系统调用方不是「外部 App」，StarterHook 侧已排除；这里只验记录入口的约束
        AppBrandWatch.noteWeak("uid:10294");
        check(AppBrandWatch.recent() == null, "uid: 占位串不记");
        AppBrandWatch.noteWeak("");
        check(AppBrandWatch.recent() == null, "空串不记");
        AppBrandWatch.clear();
    }

    /** 用户点「允许」后的重放：AppBrandWatch 被清空并记下 allowed，内层链应畅通 */
    private static void allowReplayPassesChain() {
        AppBrandWatch.clear();
        Flow.clearForTest();
        AppBrandWatch.noteAllow(WX);

        expect("重放后 WXBizEntry 走 allowed-recent",
                biz(JUMP_WXA), UID_WX, WX, new Rules(), Decision.ALLOW, "appbrand-allowed-recent");
        expect("重放后代理页走 allowed-recent",
                proxy(), UID_WX, WX, new Rules(), Decision.ALLOW, "appbrand-allowed-recent");
        expect("重放后容器页同应用放行",
                container(), UID_WX, WX, new Rules(), Decision.ALLOW, "same-app");
        AppBrandWatch.clear();
    }

    /** 不能为了认 jumpWxa 把整个 weixin://dl 都当成小程序 */
    private static void nonMiniWeixinUriUntouched() {
        AppBrandWatch.clear();
        Flow.clearForTest();
        Rules rules = new Rules();
        decide(biz("weixin://dl/moments"), UID_WX, WX, rules);
        check(AppBrandWatch.askedRecently(0L) == false, "非小程序链接不触发小程序询问");
    }
}
