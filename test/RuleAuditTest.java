import com.lyl.nojump.core.RuleAudit;
import com.lyl.nojump.core.Rules;

import java.util.List;

/**
 * RuleAudit 的只读体检测试。
 *
 * <p>两类断言：
 * <ol>
 *   <li>体检结论对不对（该报的报、不该报的不报）；</li>
 *   <li>体检和真实判定是否一致 —— 每条「永不生效」的结论都要拿
 *       {@link Rules#findRule} / {@link Rules#findActRule} 实测一遍，
 *       否则提示就成了「看起来很有道理」的假话。</li>
 * </ol>
 */
public final class RuleAuditTest {
    private static int pass = 0;

    private static void check(boolean ok, String name) {
        if (!ok) {
            throw new AssertionError("FAIL: " + name);
        }
        pass++;
    }

    private static void eqStr(String actual, String expect, String name) {
        check(actual == null ? expect == null : actual.equals(expect),
                name + " -> " + expect + " (actual " + actual + ")");
    }

    private static int count(List<RuleAudit.Note> notes, int kind) {
        int n = 0;
        for (RuleAudit.Note note : notes) {
            if (note.kind == kind) {
                n++;
            }
        }
        return n;
    }

    private static RuleAudit.Note first(List<RuleAudit.Note> notes, int kind) {
        for (RuleAudit.Note note : notes) {
            if (note.kind == kind) {
                return note;
            }
        }
        return null;
    }

    public static void main(String[] args) {
        emptySet();
        duplicate();
        conflict();
        wideBeforeNarrow();
        narrowBeforeWide();
        crossLayer();
        groupOff();
        deadRule();
        noFalsePositive();
        readOnly();
        agreeWithEngine();

        System.out.println("ALL PASS (" + pass + " checks)");
    }

    /** 没有规则就没有提示 */
    private static void emptySet() {
        List<RuleAudit.Note> notes = RuleAudit.scan(new Rules());
        check(notes.isEmpty(), "空规则集不产生提示");
        check(!RuleAudit.hasIssue(notes), "空规则集 hasIssue=false");
        check(RuleAudit.seriousCount(notes) == 0, "空规则集 serious=0");
        check(RuleAudit.scan(null).isEmpty(), "null 不炸");
    }

    /** 四维和结论都一样：后一条纯重复 */
    private static void duplicate() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        RuleAudit.Note note = first(notes, RuleAudit.DUPLICATE);
        check(note != null, "重复规则被报出来");
        check(note.index == 1 && note.other == 0, "重复规则指向后一条、关联前一条");
        check(count(notes, RuleAudit.CONFLICT) == 0, "重复不算冲突");
        // 重复不改变命中：去掉后一条结果一样
        eqStr(rules.findRule("com.a", "com.b", null), "rule:allow", "重复规则命中结果不变");
    }

    /** 同条件反结论：第二条永远轮不到 */
    private static void conflict() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        RuleAudit.Note note = first(notes, RuleAudit.CONFLICT);
        check(note != null, "同条件反结论被报出来");
        check(note.index == 1 && note.other == 0, "冲突指向后面那条");
        // 真实判定确认：只有第一条生效
        eqStr(rules.findRule("com.a", "com.b", null), "rule:allow", "冲突时前一条生效");

        // 页面级同理
        Rules page = new Rules();
        page.rules.add(new Rules.Rule("com.a", "com.b", "*", "com.b.P", false));
        page.rules.add(new Rules.Rule("com.a", "com.b", "*", "com.b.P", true));
        check(first(RuleAudit.scan(page), RuleAudit.CONFLICT) != null, "页面级冲突也能报");
        eqStr(page.findActRule("com.a", "com.b", "com.b.P", null), "rule:block",
                "页面级冲突时前一条生效");
    }

    /** 宽规则在前、具体规则在后且结论相反：后面这条永远轮不到 */
    private static void wideBeforeNarrow() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("*", "com.b", "*", "*", true));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        RuleAudit.Note note = first(notes, RuleAudit.SHADOWED);
        check(note != null, "宽规则在后压迫窄规则被报出来");
        check(note.index == 1, "被覆盖的是后面那条");
        // 实测：确实是宽的那条先命中
        eqStr(rules.findRule("com.a", "com.b", null), "rule:allow", "宽规则先命中，窄规则无效");
    }

    /** 具体规则在前、宽规则在后：宽规则只对剩下的范围生效（正常写法，但要说明） */
    private static void narrowBeforeWide() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        rules.rules.add(new Rules.Rule("*", "com.b", "*", "*", true));
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        RuleAudit.Note note = first(notes, RuleAudit.SHADOWED);
        check(note != null, "窄规则在前也要说明宽规则不管用");
        check(note.index == 1, "提示落在宽规则上");
        eqStr(rules.findRule("com.a", "com.b", null), "rule:block", "具体规则先命中");
        eqStr(rules.findRule("com.c", "com.b", null), "rule:allow", "其他来源仍按宽规则放行");
    }

    /** 整应用规则 vs 页面规则：同一个页面上页面规则赢 */
    private static void crossLayer() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "com.b.Pay", true));
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        RuleAudit.Note note = first(notes, RuleAudit.PAGE_OVERRIDE);
        check(note != null, "跨层相反被汇总成一条");
        // 实测：这个页面按页面规则放行，其他页面按整应用规则拦住
        eqStr(rules.findActRule("com.a", "com.b", "com.b.Pay", null), "rule:allow",
                "页面规则赢");
        check(rules.findActRule("com.a", "com.b", "com.b.Other", null) == null,
                "其他页面没有页面规则");
        eqStr(rules.findRule("com.a", "com.b", null), "rule:block", "其他页面仍按整应用规则拦");

        // 结论相同的跨层不报
        Rules same = new Rules();
        same.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        same.rules.add(new Rules.Rule("com.a", "com.b", "*", "com.b.Pay", false));
        check(first(RuleAudit.scan(same), RuleAudit.PAGE_OVERRIDE) == null,
                "结论一致时跨层不提示");
    }

    /** 停用分组：报一次，说清条数；空组名也要报 */
    private static void groupOff() {
        Rules rules = new Rules();
        Rules.Rule a = new Rules.Rule("com.a", "com.b", "*", "*", true);
        a.group = "G1";
        Rules.Rule b = new Rules.Rule("com.c", "com.d", "*", "*", true);
        b.group = "G1";
        rules.rules.add(a);
        rules.rules.add(b);
        rules.disabledGroups.add("G1");
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        RuleAudit.Note note = first(notes, RuleAudit.GROUP_OFF);
        check(note != null && note.detail.contains("2 条"), "停用组汇总成一条并带条数");
        check(note.index == 0, "停在第一条组内规则上");

        // 空组名：一条规则都没有，但还留在停用表里
        Rules stale = new Rules();
        stale.disabledGroups.add("导入规则3");
        RuleAudit.Note empty = first(RuleAudit.scan(stale), RuleAudit.GROUP_OFF);
        check(empty != null && empty.index == -1, "空的停用组也被指出");
        check(empty.detail.contains("导入规则3"), "空组提示带组名");
    }

    /** 来源/目标为空：永远命中不了 */
    private static void deadRule() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("", "com.b", "*", "*", true));
        rules.rules.add(new Rules.Rule("com.a", null, "*", "*", false));
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        check(count(notes, RuleAudit.DEAD) == 2, "两条空维度都被报");
        // 与真实判定对照：空来源永远不会命中
        check(rules.findRule("com.a", "com.b", null) == null, "空来源的规则不会命中");
    }

    /** 八竿子打不着的规则不许报 */
    private static void noFalsePositive() {
        Rules rules = new Rules();
        // 不同来源/目标：互不相干
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        rules.rules.add(new Rules.Rule("com.c", "com.d", "*", "*", false));
        // 同来源/目标，但域名和页面都不同：范围没有交集
        rules.rules.add(new Rules.Rule("com.x", "com.y", "a.com", "com.y.P", false));
        rules.rules.add(new Rules.Rule("com.x", "com.y", "b.com", "com.y.Q", true));
        check(RuleAudit.scan(rules).isEmpty(), "不相关的规则不产生提示");

        // 两个不同通配 act 不猜包含关系
        Rules wild = new Rules();
        wild.rules.add(new Rules.Rule("com.a", "com.b", "*", "*.A", true));
        wild.rules.add(new Rules.Rule("com.a", "com.b", "*", "*.B", false));
        check(RuleAudit.scan(wild).isEmpty(), "两个不相交的通配 act 不报");
    }

    /** 只读：扫完之后规则一模一样 */
    private static void readOnly() {
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        rules.rules.add(new Rules.Rule("", "com.b", "*", "*", true));
        String before = rules.toJson();
        RuleAudit.scan(rules);
        eqStr(rules.toJson(), before, "体检不修改任何规则");
    }

    /** 体检结论和真实判定逐条对照：被报「永远轮不到」的，实际确实命中不到 */
    private static void agreeWithEngine() {
        // 三层同条件，只有第一条有效
        Rules rules = new Rules();
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        rules.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        List<RuleAudit.Note> notes = RuleAudit.scan(rules);
        check(count(notes, RuleAudit.CONFLICT) == 2, "后两条都被报冲突");
        eqStr(rules.findRule("com.a", "com.b", null), "rule:block", "只有第一条生效");

        // 宽在前：删掉被覆盖的那条，命中结果不变
        Rules shadow = new Rules();
        shadow.rules.add(new Rules.Rule("*", "com.b", "*", "*", true));
        shadow.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", false));
        String withNarrow = shadow.findRule("com.a", "com.b", null);
        shadow.rules.remove(1);
        eqStr(shadow.findRule("com.a", "com.b", null), withNarrow,
                "删掉被覆盖的规则后命中结果不变");
    }
}
