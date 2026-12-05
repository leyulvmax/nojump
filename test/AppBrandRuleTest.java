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

        System.out.println("ALL PASS (" + pass + " checks)");
    }
}
