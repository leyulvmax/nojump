package com.lyl.nojump.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 微信小程序页面级规则的归一测试（不需要设备）。
 *
 * 编译与运行（在 jgfork 目录下）：
 *   javac -cp "build/classes" -d build/test test/AppBrandRuleTest.java
 *   java  -cp "build/classes;build/test" com.lyl.nojump.core.AppBrandRuleTest
 */
public final class AppBrandRuleTest {
    private static int pass;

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
        String prefix = "com.tencent.mm.plugin.appbrand.";
        String launch = prefix + "launching.AppBrandLaunchProxyUI";
        String process = prefix + "ipc.AppBrandProcessProxyUI";
        String container = prefix + "ui.AppBrandUI01";
        String canonical = prefix + "*";

        // 归一：小程序内部页面折成一类，外部页面原样
        eqStr(Rules.canonicalAct(launch), canonical, "canonical launch proxy");
        eqStr(Rules.canonicalAct(process), canonical, "canonical process proxy");
        eqStr(Rules.canonicalAct(container), canonical, "canonical container");
        eqStr(Rules.canonicalAct("com.tencent.mm.ui.LauncherUI"), "com.tencent.mm.ui.LauncherUI", "launcher untouched");
        eqStr(Rules.canonicalAct(null), null, "null untouched");

        // 外部唤起时先落的中转页也算「打开小程序」，否则页面级规则换个落点就漏
        String bizEntry = "com.tencent.mm.plugin.base.stub.WXBizEntryActivity";
        String schemeEntry = "com.tencent.mm.plugin.base.stub.WXCustomSchemeEntryActivity";
        eqStr(Rules.canonicalAct(bizEntry), canonical, "canonical biz entry");
        eqStr(Rules.canonicalAct(schemeEntry), canonical, "canonical scheme entry");
        // 同一个 stub 包里的登录 / 分享回跳页不能跟着折进去
        eqStr(Rules.canonicalAct("com.tencent.mm.plugin.base.stub.WXEntryActivity"),
                "com.tencent.mm.plugin.base.stub.WXEntryActivity", "other stub pages untouched");
        check(Rules.isMiniProgramAct(bizEntry) && Rules.isMiniProgramAct(launch), "isMiniProgramAct true");
        check(!Rules.isMiniProgramAct("com.tencent.mm.ui.LauncherUI"), "isMiniProgramAct false");

        // 统一键本身要幂等：Engine 拿它当规则键后，弹框再折一次不能变成 "**"
        eqStr(Rules.WX_APPBRAND_ANY, canonical, "WX_APPBRAND_ANY value");
        eqStr(Rules.canonicalAct(Rules.WX_APPBRAND_ANY), canonical, "canonical is idempotent");

        // 存成归一形式的规则：微信换哪条通道都命中
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("cn.wenyu.bodian", "com.tencent.mm", "*", canonical, false));
        eqStr(rules.findActRule("cn.wenyu.bodian", "com.tencent.mm", launch, null), "rule:block", "canonical rule hits launch");
        eqStr(rules.findActRule("cn.wenyu.bodian", "com.tencent.mm", process, null), "rule:block", "canonical rule hits process");
        eqStr(rules.findActRule("cn.wenyu.bodian", "com.tencent.mm", container, null), "rule:block", "canonical rule hits container");
        check(rules.findActRule("cn.wenyu.bodian", "com.tencent.mm", "com.tencent.mm.ui.LauncherUI", null) == null,
                "canonical rule leaves LauncherUI alone");

        // 老版本存下的全类名精确规则，也要能命中另一条通道（升级后不必再存一次）
        Rules old = new Rules();
        old.rules.add(new Rules.Rule("cn.wenyu.bodian", "com.tencent.mm", "*", launch, false));
        eqStr(old.findActRule("cn.wenyu.bodian", "com.tencent.mm", process, null), "rule:block", "old exact rule hits process");
        check(old.findActRule("cn.wenyu.bodian", "com.tencent.mm", "com.tencent.mm.ui.LauncherUI", null) == null,
                "old exact rule leaves LauncherUI alone");

        // 非小程序页面之间仍然严格区分
        Rules plain = new Rules();
        plain.rules.add(new Rules.Rule("com.src", "com.dst", "*", "com.dst.PayUI", false));
        check(plain.findActRule("com.src", "com.dst", "com.dst.Home", null) == null, "plain pages stay exact");

        // 界面显示
        eqStr(Rules.shortAct(canonical), "微信（小程序）", "short name");
        eqStr(Rules.shortAct(schemeEntry), "微信（小程序）", "short name for entry page");

        // 由中转页存下来的规则，也要能命中代理页（反过来同理）
        Rules cross = new Rules();
        cross.rules.add(new Rules.Rule("com.lyl.wxjump", "com.tencent.mm", "*", schemeEntry, false));
        eqStr(cross.findActRule("com.lyl.wxjump", "com.tencent.mm", launch, null), "rule:block", "entry rule hits proxy");
        eqStr(cross.findActRule("com.lyl.wxjump", "com.tencent.mm", bizEntry, null), "rule:block", "entry rule hits other entry");
        check(cross.findActRule("com.lyl.wxjump", "com.tencent.mm", "com.tencent.mm.ui.LauncherUI", null) == null,
                "entry rule leaves LauncherUI alone");

        // v8 迁移：老配置里两条重复的小程序页面规则，合并成一条
        List<Rules.Rule> list = new ArrayList<Rules.Rule>();
        list.add(new Rules.Rule("cn.wenyu.bodian", "com.tencent.mm", "*", launch, false));
        list.add(new Rules.Rule("cn.wenyu.bodian", "com.tencent.mm", "*", process, false));
        list.add(new Rules.Rule("cn.wenyu.bodian", "com.tencent.mm", "*", "com.tencent.mm.ui.LauncherUI", false));
        Rules.collapseAppBrandRules(list);
        check(list.size() == 2, "migration merges duplicate appbrand rules, size=" + list.size());
        eqStr(list.get(0).act, canonical, "migrated act canonical");
        eqStr(list.get(1).act, "com.tencent.mm.ui.LauncherUI", "migration keeps other pages");

        Rules migrated = new Rules();
        migrated.rules.addAll(list);
        eqStr(migrated.findActRule("cn.wenyu.bodian", "com.tencent.mm", process, null), "rule:block", "migrated rule still hits");

        // 迁移不该吞掉不同来源 / 不同方向的规则
        List<Rules.Rule> list2 = new ArrayList<Rules.Rule>();
        list2.add(new Rules.Rule("app.a", "com.tencent.mm", "*", launch, false));
        list2.add(new Rules.Rule("app.b", "com.tencent.mm", "*", process, false));
        list2.add(new Rules.Rule("app.a", "com.tencent.mm", "*", process, true));
        Rules.collapseAppBrandRules(list2);
        check(list2.size() == 3, "migration keeps different src/allow, size=" + list2.size());

        // ---- 增强模式：应用在自己内部另开一个窗口 ----

        // 只有「另开任务 / 另建文档 / 清任务」才算额外窗口；普通翻页不算
        check(!Engine.isExtraWindow(0), "plain start is not an extra window");
        check(!Engine.isExtraWindow(0x20000000), "SINGLE_TOP alone is not an extra window");
        check(!Engine.isExtraWindow(0x04000000 | 0x00200000), "CLEAR_TOP|SINGLE_TOP is not an extra window");
        check(Engine.isExtraWindow(0x10000000), "NEW_TASK is an extra window");
        check(Engine.isExtraWindow(0x08000000), "MULTIPLE_TASK is an extra window");
        check(Engine.isExtraWindow(0x00080000), "NEW_DOCUMENT is an extra window");
        check(Engine.isExtraWindow(0x00008000), "CLEAR_TASK is an extra window");
        check(Engine.isExtraWindow(0x10000000 | 0x00000004), "NEW_TASK with extras still counts");

        // findInnerRule：只认「自己 → 自己」且两个包名都写实
        Rules inner = new Rules();
        inner.rules.add(new Rules.Rule("com.kugou.android", "com.kugou.android", "*", "com.kugou.android.AdActivity", false));
        eqStr(inner.findInnerRule("com.kugou.android", "com.kugou.android.AdActivity", null), "rule:block",
                "inner rule hits same page");
        check(inner.findInnerRule("com.kugou.android", "com.kugou.android.MainActivity", null) == null,
                "inner rule leaves other pages alone");
        check(inner.findInnerRule("com.kugou.android", null, null) == null,
                "inner rule needs a page to match");

        // 一条 src=* 的粗规则不能把应用内部跳全拦了（否则应用点哪都没反应）
        Rules coarse = new Rules();
        coarse.rules.add(new Rules.Rule("*", "com.kugou.android", "*", "*", false));
        check(coarse.findInnerRule("com.kugou.android", "com.kugou.android.AdActivity", null) == null,
                "wildcard src rule does not hit inner window");
        eqStr(coarse.findRule("com.kugou.android", "com.kugou.android", "*"), "rule:block",
                "wildcard src rule still hits normal lookup");

        // hasInnerRule：先做一次纯内存判断，没有「自己 → 自己」的规则就不去查 PMS
        check(inner.hasInnerRule("com.kugou.android"), "hasInnerRule sees same-app rule");
        check(!inner.hasInnerRule("com.other.app"), "hasInnerRule ignores other apps");
        check(!coarse.hasInnerRule("com.kugou.android"), "wildcard src is not an inner rule");

        // 包级「自己 → 自己」的规则是允许的：它只影响这一个应用的内部跳
        Rules innerAll = new Rules();
        innerAll.rules.add(new Rules.Rule("com.kugou.android", "com.kugou.android", "*", "*", false));
        check(innerAll.hasInnerRule("com.kugou.android"), "hasInnerRule sees package-level inner rule");
        eqStr(innerAll.findInnerRule("com.kugou.android", "com.kugou.android.AnyActivity", null), "rule:block",
                "inner package rule hits");
        check(innerAll.findInnerRule("com.other.app", "com.other.app.AnyActivity", null) == null,
                "inner package rule is scoped to its own app");

        // 增强模式默认关：这条路噪声大，必须是用户自己打开的
        check(!Rules.defaults().enhance, "enhance off by default");

        // 广告 SDK 展示页：注册在宿主包里、同任务启动，只能靠类名认
        check(Engine.isAdActivity("com.coolapk.market.com.bytedance.sdk.openadsdk.core.component.reward.activity.TTFullScreenVideoActivity"),
                "pangle reward page is ad page");
        check(Engine.isAdActivity("com.kuaishou.nebula.com.kwad.components.ad.fullscreen.KsFullScreenVideoActivity"),
                "kwad fullscreen page is ad page");
        check(Engine.isAdActivity("com.tencent.mm.com.qq.e.ads.ADActivity"), "gdt ad page is ad page");
        check(!Engine.isAdActivity("com.coolapk.market.view.feed.FeedDetailActivityV8"),
                "normal feed page is not ad page");
        check(!Engine.isAdActivity(null), "null class is not ad page");
        // 国内渠道与聚合：这些 SDK 的展示页同样注册在宿主包里
        check(Engine.isAdActivity("com.example.app.com.bytedance.msdk.adapter.gromore.GMRewardActivity"),
                "gromore page is ad page");
        check(Engine.isAdActivity("com.example.app.com.anythink.core.activity.ATActivity"),
                "topon page is ad page");
        check(Engine.isAdActivity("com.example.app.com.huawei.hms.ads.ui.activity.RewardActivity"),
                "huawei ads page is ad page");
        check(Engine.isAdActivity("com.example.app.com.opos.mobad.activity.webview.WebViewActivity"),
                "oppo ad page is ad page");
        check(Engine.isAdActivity("com.example.app.com.vivo.mobilead.interstitial.InterstitialActivity"),
                "vivo ad page is ad page");
        check(Engine.isAdActivity("com.example.app.com.tradplusad.interstitial.InterstitialAdActivity"),
                "tradplus page is ad page");

        System.out.println("ALL PASS (" + pass + " checks)");
    }
}
