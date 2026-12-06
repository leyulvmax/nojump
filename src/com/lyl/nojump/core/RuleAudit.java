package com.lyl.nojump.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则集合的只读体检。
 *
 * <p>规则有四个维度（来源 / 目标 / 域名 / 页面）和两层优先级，用户攒了十几条之后很难自己
 * 说清「哪条其实没生效」。这里只做分析，不改任何规则，也不参与判定 —— 输出是给人看的提示，
 * 不是拦截依据。
 *
 * <p>判定语义必须和 {@link Rules#findRule} / {@link Rules#findActRule} 完全一致，否则提示会
 * 骗人。两层结构是：
 * <ol>
 *   <li>页面级规则（act ≠ "*"）先查，命中就结束 —— 所以它对同一个页面总是压过整应用规则；</li>
 *   <li>页面级内部，精确类名（不含 *）优先于通配，剩下的先出现者先命中；</li>
 *   <li>整应用规则（act = "*"）后查，遍历顺序，第一个命中即返回。</li>
 * </ol>
 * 因此「同条件、反结论」的第二条永远轮不到；「范围更宽、排在前面」会吃掉后面具体的那条。
 * 这两种都是用户最容易踩的坑，也是这里最该说的两件事。
 *
 * <p>覆盖关系本身不是错误。用户完全可能故意写「整应用放行 + 某个页面拦掉」，所以提示只描述
 * 事实（哪条对哪条不生效），不判对错、不建议删。
 */
public final class RuleAudit {

    /** 两条规则四个维度与结论完全一样，后一条纯属重复 */
    public static final int DUPLICATE = 0;
    /** 四个维度一样、结论相反：只有排在前面的那条生效 */
    public static final int CONFLICT = 1;
    /** 与另一条存在包含关系、且结论相反：一方在对方的范围内不生效 */
    public static final int SHADOWED = 2;
    /** 整应用规则与页面规则结论相反：那些页面按页面规则走 */
    public static final int PAGE_OVERRIDE = 3;
    /** 所在导入分组被停用，这一批当前都不参与判定 */
    public static final int GROUP_OFF = 4;
    /** 来源 / 目标为空串或 null，永远不会命中 */
    public static final int DEAD = 5;

    /** 一条提示。index / other 都是 {@code rules.rules} 里的下标，-1 表示没有关联条目 */
    public static final class Note {
        public final int kind;
        public final int index;
        public final int other;
        /** 一句话分类，给列表左侧的小标题用 */
        public final String title;
        /** 具体原因，说清「为什么这条不生效」 */
        public final String detail;

        Note(int iKind, int iIndex, int iOther, String strTitle, String strDetail) {
            this.kind = iKind;
            this.index = iIndex;
            this.other = iOther;
            this.title = strTitle;
            this.detail = strDetail;
        }
    }

    private RuleAudit() {
    }

    /**
     * 扫一遍规则集合。
     *
     * <p>纯函数：不读文件、不写文件、不改入参。调用方可以放心在界面线程上直接跑
     * （规则通常只有几十条，两层遍历是平方级但基数很小）。
     *
     * @return 按「严重程度 + 出现顺序」排好的提示；没有任何问题时返回空列表
     */
    public static List<Note> scan(Rules rules) {
        List<Note> out = new ArrayList<Note>();
        if (rules == null) {
            return out;
        }
        List<Rules.Rule> list = rules.rules;
        int n = list.size();
        int crossLayer = 0;
        int crossLayerFirst = -1;

        for (int i = 0; i < n; i++) {
            Rules.Rule rule = list.get(i);
            // 1) 单条自身：空维度永远对不上任何跳转
            if (blank(rule.src) || blank(rule.dst)) {
                out.add(new Note(DEAD, i, -1, "不会命中",
                        (blank(rule.src) ? "来源" : "目标") + "为空，任何跳转都对不上"));
            }
            if (blank(rule.src) || blank(rule.dst)) {
                continue;
            }
            for (int j = i + 1; j < n; j++) {
                Rules.Rule b = list.get(j);
                if (blank(b.src) || blank(b.dst)) {
                    continue;
                }
                if (sameCond(rule, b)) {
                    if (rule.allow == b.allow) {
                        out.add(new Note(DUPLICATE, j, i, "重复规则",
                                "和第 " + (i + 1) + " 条完全一样，删掉不影响结果"));
                    } else {
                        out.add(new Note(CONFLICT, j, i, "结论被前面的压住",
                                "条件和第 " + (i + 1) + " 条一致但结论相反，系统只用前一条"));
                    }
                    continue;
                }
                if (!sameLayer(rule, b)) {
                    continue;
                }
                if (rule.allow == b.allow || !overlaps(rule, b)) {
                    continue;
                }
                if (covers(rule, b)) {
                    // 前面的更宽：后面这条永远轮不到
                    out.add(new Note(SHADOWED, j, i, "被前面的宽规则覆盖",
                            "第 " + (i + 1) + " 条范围更大且排在前面，这一条永远轮不到"));
                } else if (covers(b, rule)) {
                    // 后面的更宽：它对这个更具体的范围不生效，但这是「专条优先」的正常写法
                    out.add(new Note(SHADOWED, j, i, "对这个范围不管用",
                            "第 " + (i + 1) + " 条更具体且排在前面，这一条只对剩下的范围生效"));
                }
            }
        }

        // 跨层：同一对应用上，整应用规则说「放行/拦」，某个页面规则说反话。
        // 逐对报会和页面数相乘，这里只汇总一条：提示「涉及的那些页面按页面规则走」。
        for (int i = 0; i < n; i++) {
            Rules.Rule app = list.get(i);
            if (!isAppRule(app) || blank(app.src) || blank(app.dst)) {
                continue;
            }
            for (int j = 0; j < n; j++) {
                if (i == j) {
                    continue;
                }
                Rules.Rule page = list.get(j);
                if (!isActRule(page) || blank(page.src) || blank(page.dst)) {
                    continue;
                }
                if (!same(app.src, page.src) || !same(app.dst, page.dst)
                        || app.allow == page.allow) {
                    continue;
                }
                if (!overlapHost(hostOf(app), hostOf(page))) {
                    continue;
                }
                crossLayer++;
                if (crossLayerFirst < 0) {
                    crossLayerFirst = j;
                }
                break;
            }
        }

        if (crossLayer > 0) {
            out.add(new Note(PAGE_OVERRIDE, crossLayerFirst, -1, "页面规则优先",
                    crossLayer + " 处页面规则和整应用规则结论相反，涉及的那些页面按页面规则走"));
        }

        // 2) 整组停用：逐条报会把列表刷满，按组汇总成一条
        for (String group : rules.disabledGroups) {
            int first = -1;
            int count = 0;
            for (int i = 0; i < n; i++) {
                if (group.equals(list.get(i).group)) {
                    if (first < 0) {
                        first = i;
                    }
                    count++;
                }
            }
            if (count > 0) {
                out.add(new Note(GROUP_OFF, first, -1, "分组已停用",
                        "「" + group + "」这一组 " + count + " 条当前都不生效，重新启用就恢复"));
            } else {
                // 停用表里留着已经没有规则的空组名：以后导入同名组会直接被停掉，很难查
                out.add(new Note(GROUP_OFF, -1, -1, "空的停用组",
                        "「" + group + "」一条规则都没有，但名字还留在停用表里；"
                                + "以后导入同名分组会直接不生效"));
            }
        }
        return out;
    }

    /** 有没有需要用户看一眼的东西 */
    public static boolean hasIssue(List<Note> notes) {
        return notes != null && !notes.isEmpty();
    }

    /** 真正「会改变结果」的条数：停用组和重复只是提示，冲突/覆盖才影响命中 */
    public static int seriousCount(List<Note> notes) {
        int n = 0;
        if (notes == null) {
            return 0;
        }
        for (Note note : notes) {
            if (note.kind == CONFLICT || note.kind == SHADOWED || note.kind == DEAD) {
                n++;
            }
        }
        return n;
    }

    // -------------------------------------------------------------- 判定辅助

    private static boolean blank(String str) {
        return str == null || str.isEmpty();
    }

    /** act 是 "*" 的是整应用规则；其余都是页面级 */
    static boolean isAppRule(Rules.Rule rule) {
        return rule.act == null || "*".equals(rule.act);
    }

    static boolean isActRule(Rules.Rule rule) {
        return !isAppRule(rule);
    }

    /** 同一层才会互相「先到先得」；跨层由页面级无条件优先 */
    private static boolean sameLayer(Rules.Rule a, Rules.Rule b) {
        return isAppRule(a) == isAppRule(b);
    }

    /** 四个维度是否完全一样（不看结论） */
    static boolean sameCond(Rules.Rule a, Rules.Rule b) {
        return same(a.src, b.src) && same(a.dst, b.dst)
                && same(hostOf(a), hostOf(b)) && same(actOf(a), actOf(b));
    }

    /**
     * 两条规则有没有可能同时命中同一个跳转。
     *
     * <p>只在同层、结论相反时用来决定值不值得提示。这里按「四维各自有交集」判断，
     * 宁可少报也不要把两条八竿子打不着的规则说成冲突。
     */
    static boolean overlaps(Rules.Rule a, Rules.Rule b) {
        return overlapStr(a.src, b.src) && overlapStr(a.dst, b.dst)
                && overlapHost(hostOf(a), hostOf(b))
                && overlapAct(actOf(a), actOf(b));
    }

    /**
     * a 的匹配范围是否包含 b（a 更宽或相等）。
     *
     * <p>域名按 {@link Rules.Rule} 的语义比（{@code *} 通配、后缀匹配），页面按
     * {@link Rules#actMatches} 的语义比。拿不准的（两个不同通配 act 谁包含谁）一律返回 false。
     */
    static boolean covers(Rules.Rule a, Rules.Rule b) {
        if (!wildcardOrSame(a.src, b.src) || !wildcardOrSame(a.dst, b.dst)) {
            return false;
        }
        String hostA = hostOf(a);
        String hostB = hostOf(b);
        if (!"*".equals(hostA) && !(hostB.equals(hostA) || hostB.endsWith("." + hostA))) {
            return false;
        }
        String actA = actOf(a);
        String actB = actOf(b);
        if ("*".equals(actA)) {
            return true;
        }
        if ("*".equals(actB)) {
            // 页面级规则覆盖不到整应用规则
            return false;
        }
        if (actA.indexOf('*') >= 0) {
            if (actB.indexOf('*') < 0) {
                return Rules.actMatches(actA, actB);
            }
            return actA.equals(actB);
        }
        return actA.equals(actB);
    }

    private static boolean wildcardOrSame(String strA, String strB) {
        return "*".equals(strA) || same(strA, strB);
    }

    private static boolean overlapStr(String strA, String strB) {
        return "*".equals(strA) || "*".equals(strB) || same(strA, strB);
    }

    private static boolean overlapHost(String hostA, String hostB) {
        if ("*".equals(hostA) || "*".equals(hostB)) {
            return true;
        }
        // 域名按后缀比：a.com 与 x.a.com 有交集（后者是前者子域）
        return hostA.equals(hostB) || hostB.endsWith("." + hostA) || hostA.endsWith("." + hostB);
    }

    private static boolean overlapAct(String actA, String actB) {
        if ("*".equals(actA) || "*".equals(actB)) {
            return true;
        }
        if (actA.equals(actB)) {
            return true;
        }
        // 通配对人名无交集就罢了；有一个通配时，只要它俩不互斥就算有交集。
        // 精确类名之间：actMatches 双向判断即可。
        if (actA.indexOf('*') < 0 && actB.indexOf('*') < 0) {
            return false;
        }
        if (actA.indexOf('*') >= 0 && actB.indexOf('*') < 0) {
            return Rules.actMatches(actA, actB);
        }
        if (actB.indexOf('*') >= 0 && actA.indexOf('*') < 0) {
            return Rules.actMatches(actB, actA);
        }
        // 两个通配：只有「同一前缀通配」才算确定有交集，其余不报
        return actA.equals(actB);
    }

    private static String hostOf(Rules.Rule rule) {
        return rule.host == null || rule.host.isEmpty() ? "*" : rule.host;
    }

    private static String actOf(Rules.Rule rule) {
        return rule.act == null || rule.act.isEmpty() ? "*" : rule.act;
    }

    private static boolean same(String str, String str2) {
        return str == null ? str2 == null : str.equals(str2);
    }
}
