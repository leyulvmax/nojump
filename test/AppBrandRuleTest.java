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
        eqStr(Rules.shortAct(canonical), "微信小程序", "short name");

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
