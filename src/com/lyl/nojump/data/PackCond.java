package com.lyl.nojump.data;

import com.lyl.nojump.core.Rules;

/**
 * 规则条件（act）的规范化、分类、比较与匹配。
 *
 * <p>对应设计：阶段 0 v15 §3.7（两个分类器必须分开）、§4.1（唯一入口）、
 * §4.2（key 的构造）、§4.4（covers 的 5 个返回值）、§4.4.2（36 格定义域与规范序）、
 * §4.4.4（双通配 9 格）、§4.4.6（EMPTY）。
 *
 * <p>三条不可混用的边界（实现时最容易顺手写错的地方，先写在最前面）：
 * <ul>
 *   <li>{@link #key(Rules.Rule)} 与 {@link Rules.Rule#key()} <b>语义不同</b>：
 *       前者 host 恒为 "*"、act 先 canonicalAct 折叠、<b>不含 allow</b>；
 *       后者是原值拼接、含 host 与 allow。不要互相替代。</li>
 *   <li>{@link #covers(String, String)} 与 {@code RuleAudit.covers(Rules.Rule, Rules.Rule)}
 *       <b>同名不同义</b>：前者是两个 act 串的纯函数（返回值 0/1/2/3/9/DUP），
 *       后者是两条规则的审计判定（boolean）。不要互相替代。</li>
 *   <li>折叠（canonicalAct）<b>只用于“比同不同”</b>，不用于“分形态”：
 *       分类用原始串，折叠只发生在 {@link #shapeOf} 与 {@link #key} 内部。</li>
 * </ul>
 *
 * <p>不修改任何受保护文件；本类只读调用 {@link Rules#canonicalAct(String)}。
 */
public final class PackCond {

    private PackCond() {
    }

    // ------------------------------------------------------------------
    // 返回值
    // ------------------------------------------------------------------

    /** 不相交。 */
    public static final int DISJOINT = 0;
    /** a 覆盖 b（a 更宽）。 */
    public static final int A_COVERS_B = 1;
    /** b 覆盖 a（b 更宽）。 */
    public static final int B_COVERS_A = 2;
    /** 相交但不包含。合法域内不可达（§4.4.3），保留常量用于“将来把 9 拆成 3”。 */
    public static final int OVERLAP = 3;
    /** 无法判定，保守按相交处理。 */
    public static final int UNKNOWN = 9;

    /**
     * 折叠后同键（同一条规则）。
     *
     * <p>设计文档只写“5 个返回值 + DUP”，未给 DUP 的数值。本实现取 <b>4</b>：
     * 0/1/2/3/9 已被占用，4 紧邻 3，便于记忆“同键优先于相交”。
     * 这是实现细节取值，不改变任何判定语义；测试与调用方一律用常量，不写字面量。
     */
    public static final int DUP = 4;

    // ------------------------------------------------------------------
    // Kind：6 个值（EMPTY 不进 36 格；APPBRAND 不是 Kind 成员）
    // ------------------------------------------------------------------

    /**
     * 本机 act 的形态。
     *
     * <p>共 <b>6 个</b>成员：WHOLE / LEAD / TRAIL / SIMPLE / FULL / EMPTY。
     * 枚举里没有第七个值 —— APPBRAND 是 {@link #isAppbrand(String)} 判出的
     * <b>附加标记</b>，不是 Kind（§4.4.6 两层定义）。
     */
    public enum Kind {
        /** act == "*"：匹配全集。 */
        WHOLE,
        /** 首字符 '*'：以 suffix 结尾。 */
        LEAD,
        /** 末字符 '*'：以 prefix 开头（不要求 prefix 以 '.' 结尾）。 */
        TRAIL,
        /** 不含点：与末段相等。 */
        SIMPLE,
        /** 其余：按 equals 比的具体类名。 */
        FULL,
        /** null / 空串：匹配集恒为 ∅，不进入匹配矩阵。 */
        EMPTY
    }

    // ------------------------------------------------------------------
    // 分类与标记
    // ------------------------------------------------------------------

    /**
     * 本机口径的形态判定（§3.7）。顺序与 {@code Rules.actMatches} 的四个分支逐条对应。
     *
     * <p><b>永不失败</b>：Engine 的 actMatches 本身不做合法性校验，所以本机域里不存在
     * “非法 act”，只有“Engine 按哪条分支匹配”。外部条目的拒绝表在
     * {@code PackSpec.classifyExternal}，两个分类器不得合并。
     */
    public static Kind classifyLocal(String act) {
        if (act == null || act.isEmpty()) {
            return Kind.EMPTY;
        }
        if ("*".equals(act)) {
            return Kind.WHOLE;
        }
        if (act.charAt(0) == '*') {
            return Kind.LEAD;
        }
        if (act.charAt(act.length() - 1) == '*') {
            return Kind.TRAIL;
        }
        if (act.indexOf('.') < 0) {
            return Kind.SIMPLE;
        }
        return Kind.FULL;
    }

    /**
     * 是不是“打开小程序”那一类页面（§3.6 的 APPBRAND 附加标记）。
     *
     * <p>判据是 canonicalAct 折叠后落在 {@link Rules#WX_APPBRAND_ANY} 上：
     * appbrand 前缀本身、以及两个 stub 中转页都算。
     */
    public static boolean isAppbrand(String act) {
        if (act == null || act.isEmpty()) {
            return false;
        }
        return Rules.WX_APPBRAND_ANY.equals(Rules.canonicalAct(act));
    }

    // ------------------------------------------------------------------
    // Shape：covers 内部的私有值对象（不新增 .java）
    // ------------------------------------------------------------------

    /**
     * 一个 act 的五个侧面。五字段全部 final、顺序与 §4.4.2 逐字一致。
     *
     * <p>不可变是 folded() 七条契约的结构前提：没有 setter、没有非 final 字段，
     * “原地改 this”在编译期就写不出来。
     */
    private static final class Shape {
        /** 传入的原始 act（只用于断言与调试，不参与比较）。 */
        final String raw;
        /** canonicalAct(raw)：唯一参与矩阵比较的串。 */
        final String act;
        /** classifyLocal(raw)：6 个值，永不是 APPBRAND。 */
        final Kind kind;
        /** classifyLocal(act)。 */
        final Kind foldKind;
        /** isAppbrand(raw)：附加标记。 */
        final boolean appbrand;

        Shape(String raw, String act, Kind kind, Kind foldKind, boolean appbrand) {
            this.raw = raw;
            this.act = act;
            this.kind = kind;
            this.foldKind = foldKind;
            this.appbrand = appbrand;
        }

        /**
         * 折叠：把附加标记并入 kind/act，返回<b>新对象</b>（§4.4.2 七条契约）。
         *
         * <p>1 不改 this；2 kind&lt;-foldKind；3 foldKind 不重算；4 appbrand&lt;-false；
         * 5 act/raw 原样、不重算 canonicalAct；6 EMPTY 抛 ISE；7 非 appbrand 恒等。
         */
        Shape folded() {
            // 契约 6：EMPTY 不得调用 folded()，控制流写错就应当炸
            if (kind == Kind.EMPTY) {
                throw new IllegalStateException("EMPTY 不得进入匹配矩阵（§4.4.2 契约 6）");
            }
            // 契约 2/3/4/5：新对象；kind 取 foldKind 且不重算；appbrand 置 false；act/raw 原样
            return new Shape(raw, act, foldKind, foldKind, false);
        }
    }

    /**
     * 构造 Shape。先判 EMPTY（不折叠），再算 canonicalAct。
     *
     * <p>appbrand 为真时断言 foldKind ∈ {FULL, TRAIL}（§0.3(r)：折叠后只可能是这两者）。
     */
    private static Shape shapeOf(String act) {
        if (act == null || act.isEmpty()) {
            return new Shape(act, act, Kind.EMPTY, Kind.EMPTY, false);
        }
        String canon = Rules.canonicalAct(act);
        if (canon == null) {
            // canonicalAct 对非 null 入参不会返回 null；这里只是防御，避免 NPE 掩盖真实原因
            canon = act;
        }
        Kind kind = classifyLocal(act);
        Kind foldKind = classifyLocal(canon);
        boolean appbrand = Rules.WX_APPBRAND_ANY.equals(canon);
        if (appbrand && foldKind != Kind.FULL && foldKind != Kind.TRAIL) {
            throw new IllegalStateException(
                    "appbrand 折叠后必须是 FULL 或 TRAIL，实际 " + foldKind + "（§0.3(r)）");
        }
        return new Shape(act, canon, kind, foldKind, appbrand);
    }

    // ------------------------------------------------------------------
    // covers：36 格全定义
    // ------------------------------------------------------------------

    /**
     * 两个 act 的覆盖关系（无角色纯函数）。
     *
     * <p>返回值见 {@link #DISJOINT}/{@link #A_COVERS_B}/{@link #B_COVERS_A}/
     * {@link #OVERLAP}/{@link #UNKNOWN}/{@link #DUP}。
     * 生产调用点约定传 (a=本机镜像规则, b=外部包规则)，但函数本身不区分角色。
     */
    public static int covers(String actA, String actB) {
        Shape sa = shapeOf(actA);
        Shape sb = shapeOf(actB);

        // 段 1：EMPTY，不折叠
        if (sa.kind == Kind.EMPTY || sb.kind == Kind.EMPTY) {
            return emptyVs(sa, sb);
        }

        // 段 2：先折叠，再按 Kind 分 18/9/9 —— 这里没有 APPBRAND 分支，也不需要
        Shape fa = sa.folded();
        Shape fb = sb.folded();

        // 注意 a3/b3 的含义（§4.4.2 的写法容易读反）：
        //   a3 == true 表示 a **不是** LEAD/SIMPLE/WHOLE，即 a ∈ {FULL, TRAIL}
        //   也就是“a 落在 18 格直定义的第二参数位置上”。
        boolean a3 = isPlain(fa.kind);
        boolean b3 = isPlain(fb.kind);
        if (b3) {
            return raw(fa, fb);              // 18 格（b ∈ FULL/TRAIL，含折叠后的 APPBRAND）
        }
        if (a3) {
            return swap(raw(fb, fa));        // 9 格（a 是 FULL/TRAIL，b 是三形态）
        }
        return wildcardPair(fa, fb);         // 9 格（双通配）
    }

    /** FULL / TRAIL：能站在 raw 的第二参数位置上的两个形态。 */
    private static boolean isPlain(Kind k) {
        return k == Kind.FULL || k == Kind.TRAIL;
    }

    /** LEAD / SIMPLE / WHOLE：通配一族。 */
    private static boolean isWildcard(Kind k) {
        return k == Kind.LEAD || k == Kind.SIMPLE || k == Kind.WHOLE;
    }

    /** EMPTY 与任何集合的相交判定（§4.4.6）。 */
    private static int emptyVs(Shape a, Shape b) {
        if (a.kind == Kind.EMPTY && b.kind == Kind.EMPTY) {
            // 两者 key 都是空串、匹配集都是 ∅，视为同一条无效规则
            return DUP;
        }
        // ∅ ∩ 任何集合 = ∅；不得判成 2（那会让无效规则被当成“本机更宽”放行）
        return DISJOINT;
    }

    /**
     * 18 格直定义（b ∈ {FULL, TRAIL}），对应 §4.4 的 11 行表。
     *
     * <p>入参断言：a.kind ∈ 5 个基础 Kind；b.kind ∈ {FULL, TRAIL}；两者 appbrand 均为 false。
     * 断言失败即编程错误，不返回 9 掩盖。
     */
    private static int raw(Shape a, Shape b) {
        if (a.kind == Kind.EMPTY || b.kind == Kind.EMPTY) {
            throw new IllegalStateException("raw 不接受 EMPTY");
        }
        if (a.appbrand || b.appbrand) {
            throw new IllegalStateException("raw 只接受折叠后的 Shape（appbrand == false）");
        }
        if (b.kind != Kind.FULL && b.kind != Kind.TRAIL) {
            throw new IllegalStateException("raw 的第二参数只可能是 FULL/TRAIL，实际 " + b.kind);
        }

        // 行 9：a 是全集，永远更宽
        if (a.kind == Kind.WHOLE) {
            return A_COVERS_B;
        }

        if (b.kind == Kind.FULL) {
            switch (a.kind) {
                case FULL:   // 行 1
                    return a.act.equals(b.act) ? DUP : DISJOINT;
                case TRAIL:  // 行 3：a 的前缀柱包住具体类名
                    return b.act.startsWith(prefixOf(a.act)) ? A_COVERS_B : DISJOINT;
                case LEAD:   // 行 5：a 的后缀集包住具体类名
                    return b.act.endsWith(suffixOf(a.act)) ? A_COVERS_B : DISJOINT;
                case SIMPLE: // 行 7：a 是末段集
                    return lastSegment(b.act).equals(a.act) ? A_COVERS_B : DISJOINT;
                default:
                    throw new IllegalStateException("raw 不接受的 a.kind: " + a.kind);
            }
        }

        // b.kind == TRAIL
        switch (a.kind) {
            case FULL:   // 行 2：外部前缀柱包住本机具体类名 -> b 更宽
                return a.act.startsWith(prefixOf(b.act)) ? B_COVERS_A : DISJOINT;
            case TRAIL:  // 行 4
                if (a.act.equals(b.act)) {
                    return DUP;
                }
                String pa = prefixOf(a.act);
                String pb = prefixOf(b.act);
                if (pa.startsWith(pb)) {
                    return B_COVERS_A;   // P1 以 P2 开头 -> b 的柱更宽
                }
                if (pb.startsWith(pa)) {
                    return A_COVERS_B;   // P2 以 P1 开头 -> a 的柱更宽
                }
                return DISJOINT;
            case LEAD:   // 行 6：后缀集 × 前缀柱，需要类名全集才能判，保守 9
                return UNKNOWN;
            case SIMPLE: // 行 8：同 6
                return UNKNOWN;
            default:
                throw new IllegalStateException("raw 不接受的 a.kind: " + a.kind);
        }
    }

    /**
     * 9 格双通配（§4.4.4）。两个实参的 kind 都 ∈ {LEAD, SIMPLE, WHOLE}。
     */
    private static int wildcardPair(Shape a, Shape b) {
        if (!isWildcard(a.kind) || !isWildcard(b.kind)) {
            throw new IllegalStateException(
                    "wildcardPair 只接受 LEAD/SIMPLE/WHOLE，实际 " + a.kind + " × " + b.kind);
        }
        if (a.appbrand || b.appbrand) {
            throw new IllegalStateException("wildcardPair 只接受折叠后的 Shape（appbrand == false）");
        }

        if (a.kind == Kind.WHOLE) {
            return b.kind == Kind.WHOLE ? DUP : A_COVERS_B;
        }
        if (b.kind == Kind.WHOLE) {
            return B_COVERS_A;
        }
        if (a.kind == Kind.LEAD && b.kind == Kind.LEAD) {
            String sa = suffixOf(a.act);
            String sb = suffixOf(b.act);
            if (sa.equals(sb)) {
                return DUP;
            }
            if (sb.endsWith(sa)) {
                return A_COVERS_B;   // LEAD(S') ⊂ LEAD(S)
            }
            if (sa.endsWith(sb)) {
                return B_COVERS_A;
            }
            // 一个类名不可能同时以两个互不为后缀的串结尾 -> 确定不相交
            return DISJOINT;
        }
        if (a.kind == Kind.SIMPLE && b.kind == Kind.SIMPLE) {
            return a.act.equals(b.act) ? DUP : DISJOINT;
        }
        // LEAD × SIMPLE 及其镜像：几何上可能部分相交，本设计保守给 9（不引入 3）
        return UNKNOWN;
    }

    /** 换位：把“a 覆盖 b”翻成“b 覆盖 a”，只翻 1/2，其余不变。 */
    static int swap(int coversResult) {
        if (coversResult == A_COVERS_B) {
            return B_COVERS_A;
        }
        if (coversResult == B_COVERS_A) {
            return A_COVERS_B;
        }
        return coversResult;
    }

    /**
     * TRAIL 的前缀：去掉末尾的 '*'。
     *
     * <p>不能直接拿 act 去比较 —— "com.a.*".startsWith("com.a.") 恒为 false，
     * 会把这个格全判成不相交。也不能假设前缀以 '.' 结尾：本机允许 com.a.F*。
     */
    private static String prefixOf(String trailAct) {
        return trailAct.substring(0, trailAct.length() - 1);
    }

    private static String suffixOf(String leadAct) {
        return leadAct.substring(1);
    }

    private static String lastSegment(String act) {
        int i = act.lastIndexOf('.');
        return i < 0 ? act : act.substring(i + 1);
    }

    // ------------------------------------------------------------------
    // key / same / effectConflict
    // ------------------------------------------------------------------

    /**
     * 条件 key：{@code src|dst|*|canonicalAct(act)}（§4.2 逐字段）。
     *
     * <p>host 恒为 "*"：外部包只接受 "*"，本机侧参与包流程的规则也按 "*" 归并；
     * allow <b>不进 key</b>（同 key 不同 allow 由 {@link #effectConflict} 判 conflict）。
     * src/dst/act 大小写敏感，不做 toLowerCase —— Engine 用 equals 比，口径必须一致。
     *
     * <p><b>不要</b>用 {@link Rules.Rule#key()} 代替本方法：那个含 host 与 allow、且不折叠 act。
     */
    public static String key(Rules.Rule r) {
        if (r == null) {
            throw new IllegalArgumentException("rule == null");
        }
        String act = r.act == null ? "" : Rules.canonicalAct(r.act);
        return safe(r.src) + "|" + safe(r.dst) + "|*|" + (act == null ? "" : act);
    }

    /** 两条规则是不是同一条（同 key）。 */
    public static boolean same(Rules.Rule a, Rules.Rule b) {
        if (a == null || b == null) {
            return a == b;
        }
        return key(a).equals(key(b));
    }

    /**
     * 装包时会不会改变现网行为（§4.5）。
     *
     * <p>2.2.6 起外部条目也可能是放行（allow=true），所以两侧结论都要看：
     * 结论相同（都拦或都放）时重叠无害，只记 note；结论相反时，本机 specific
     * （具体类名 / appbrand）先命中，现网不变，只有本机是通配/整应用才会被外部条目抢在前面。
     */
    public static boolean effectConflict(Rules.Rule local, Rules.Rule ext) {
        if (local == null || ext == null) {
            return false;
        }
        int c = covers(local.act, ext.act);
        if (c == DISJOINT) {
            return false;
        }
        if (local.allow == ext.allow) {
            // 两条结论相同：重叠与否行为一致，不算冲突（只记 note）
            return false;
        }
        if (c == DUP) {
            // 同一条规则、结论相反：无论谁 specific 都必须报 conflict，由用户决定
            return true;
        }
        // §4.5：本机是 specific（具体类名 / appbrand 折叠键）时先命中，外部通配只兜底，
        // 现网行为不变 -> 不是冲突；本机是通配时外部 specific 会抢在前面 -> 冲突。
        return !isSpecific(local.act);
    }

    /**
     * 本机这条是不是“具体到单个页面”。
     *
     * <p>FULL 与 appbrand 家族算 specific（§4.5 的“本机 specific 就安全”）；
     * LEAD / TRAIL / SIMPLE / WHOLE 都不算 —— 它们都是“一片”，谁插在列表前面谁赢。
     */
    public static boolean isSpecific(String act) {
        if (act == null || act.isEmpty()) {
            return false;
        }
        return classifyLocal(act) == Kind.FULL || isAppbrand(act);
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }
}
