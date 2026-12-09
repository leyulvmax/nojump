package com.lyl.nojump.data;

import com.lyl.nojump.core.Rules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * 外部规则包的严格解析器（只给外部包用）。
 *
 * <p>对应设计：阶段 0 v15 §3.2（严格分类器）、§3.3（两条正则）、§3.4（接受/拒绝表）、
 * §14（严格 JSON schema）、§13（错误码）。
 *
 * <p><b>与 {@code RuleFile.parse} 的分工是硬边界</b>：本类不得调用
 * {@code RuleFile.parse / importText / actOf / hostOf / boolOf / stringOf}
 * （T01 静态检查）。入口 A（旧备份/手写文本）继续走 RuleFile，语义宽松；
 * 入口 B（外部包）只走本类，任何不合规都拒绝，不存在“宽松兜底”。
 *
 * <p>两类失败必须分开表达，这不是风格问题：
 * <ul>
 *   <li><b>单条失败</b> -> {@link Parsed#rejected}，带 index 与错误码，其余条目继续；
 *       这是“包里有一条不合规”的正常情况。</li>
 *   <li><b>整包失败</b> -> 抛 {@link PackException}，一条都不接受。
 *       结构错、版本错、条数越界都属于这一类 —— 结构都不对，逐条判断没有意义。</li>
 * </ul>
 */
public final class PackSpec {

    private PackSpec() {
    }

    // ------------------------------------------------------------------
    // 常量（§14）
    // ------------------------------------------------------------------

    /** 顶层 format 的唯一合法值。 */
    public static final String FORMAT = "nojump-pack";
    /** 顶层 schema 的唯一合法值。 */
    public static final int SCHEMA = 1;
    /** 唯一支持的 version（与 Rules.VERSION 对齐）。 */
    public static final int SUPPORTED_VERSION = 8;
    /** 包体上限 512 KB（按 UTF-8 字节计）。 */
    public static final int MAX_BYTES = 512 * 1024;
    /** 单包最多 100 条。 */
    public static final int MAX_RULES = 100;
    /** 单字段上限 256 字节（按 UTF-8 字节计，不是 String.length()）。 */
    public static final int MAX_FIELD_BYTES = 256;
    /** 全包四字段（src/dst/host/act）合计上限 64 KB。 */
    public static final int MAX_FIELDS_TOTAL_BYTES = 64 * 1024;

    /** 名称上限 64 字节。 */
    public static final int MAX_META_TEXT_BYTES = 64;

    /** 包名 / 全类名正则（§3.3）：至少两段，每段字母开头，只允许字母数字下划线。 */
    private static final String NAME_PATTERN =
            "[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+";

    /** 日期格式（§14.1）。 */
    private static final String DATE_PATTERN = "\\d{4}-\\d{2}-\\d{2}";

    private static final Charset UTF8 = Charset.forName("UTF-8");

    // ---- 错误码（§13，逐字同名，便于对表） ----
    public static final String ERR_ACT_MISSING = "ERR_ACT_MISSING";
    public static final String ERR_ACT_NULL = "ERR_ACT_NULL";
    public static final String ERR_ACT_EMPTY = "ERR_ACT_EMPTY";
    public static final String ERR_ACT_WHITESPACE = "ERR_ACT_WHITESPACE";
    public static final String ERR_ACT_WHOLE_APP = "ERR_ACT_WHOLE_APP";
    public static final String ERR_ACT_LEAD_WILDCARD = "ERR_ACT_LEAD_WILDCARD";
    public static final String ERR_ACT_SIMPLE_NAME = "ERR_ACT_SIMPLE_NAME";
    public static final String ERR_ACT_BAD_PREFIX = "ERR_ACT_BAD_PREFIX";
    public static final String ERR_ACT_MULTI_STAR = "ERR_ACT_MULTI_STAR";
    public static final String ERR_ACT_RELATIVE_NO_DST = "ERR_ACT_RELATIVE_NO_DST";
    public static final String ERR_ACT_FORMAT = "ERR_ACT_FORMAT";
    public static final String ERR_SRC_WILDCARD = "ERR_SRC_WILDCARD";
    public static final String ERR_DST_WILDCARD = "ERR_DST_WILDCARD";
    public static final String ERR_HOST_MISSING = "ERR_HOST_MISSING";
    public static final String ERR_HOST_NOT_WILDCARD = "ERR_HOST_NOT_WILDCARD";
    /**
     * 历史码：allow=true 曾经一律拒绝。
     *
     * <p>2.2.6 起放行规则可以进包（用户要求：自己的白名单也要能分享）。常量保留只为
     * 兼容旧调用点/测试的引用，生产路径<b>不再产生</b>这个码。
     */
    public static final String ERR_ALLOW_TRUE = "ERR_ALLOW_TRUE";
    /** allow 缺失。不再有「缺省=允许」：放行必须显式写 true，不许靠默认值猜。 */
    public static final String ERR_ALLOW_MISSING = "ERR_ALLOW_MISSING";
    public static final String ERR_ALLOW_TYPE = "ERR_ALLOW_TYPE";
    public static final String ERR_FIELD_MISSING = "ERR_FIELD_MISSING";
    public static final String ERR_FIELD_NULL = "ERR_FIELD_NULL";
    public static final String ERR_FIELD_UNKNOWN = "ERR_FIELD_UNKNOWN";
    public static final String ERR_FIELD_LONG = "ERR_FIELD_LONG";

    public static final String ERR_PACK_TOO_BIG = "ERR_PACK_TOO_BIG";
    public static final String ERR_TOP_NOT_OBJECT = "ERR_TOP_NOT_OBJECT";
    public static final String ERR_RULES_NOT_ARRAY = "ERR_RULES_NOT_ARRAY";
    public static final String ERR_RULE_NOT_OBJECT = "ERR_RULE_NOT_OBJECT";
    public static final String ERR_TOO_MANY = "ERR_TOO_MANY";
    public static final String ERR_TOO_FEW = "ERR_TOO_FEW";
    public static final String ERR_FIELDS_TOO_BIG = "ERR_FIELDS_TOO_BIG";
    public static final String ERR_VERSION_MISSING = "ERR_VERSION_MISSING";
    public static final String ERR_VERSION_TYPE = "ERR_VERSION_TYPE";
    public static final String ERR_VERSION_UNSUPPORTED = "ERR_VERSION_UNSUPPORTED";
    public static final String ERR_FORMAT_MISMATCH = "ERR_FORMAT_MISMATCH";
    public static final String ERR_SCHEMA_MISMATCH = "ERR_SCHEMA_MISMATCH";
    public static final String ERR_NAMES_NOT_EMPTY = "ERR_NAMES_NOT_EMPTY";
    public static final String ERR_NAMES_TYPE = "ERR_NAMES_TYPE";
    public static final String ERR_UNKNOWN_FIELD = "ERR_UNKNOWN_FIELD";
    public static final String ERR_RUNTIME_FIELD = "ERR_RUNTIME_FIELD";
    public static final String ERR_META_NAME = "ERR_META_NAME";
    public static final String ERR_META_UPDATED = "ERR_META_UPDATED";

    // ------------------------------------------------------------------
    // 结果类型
    // ------------------------------------------------------------------

    /** 严格分类器的形态（§3.2 的 11 步 + 两个拒绝细分）。 */
    public enum ActKind {
        FULL,
        RELATIVE,
        PREFIX_WILDCARD,
        WHOLE_APP,
        LEAD_WILDCARD,
        SIMPLE_NAME,
        BAD_WILDCARD,
        BAD_PREFIX,
        MULTI_STAR,
        WHITESPACE,
        MISSING,
        EMPTY,
        NULL,
        BAD_FORMAT,
        RELATIVE_NO_DST
    }

    /** 被拒的一条。index 是它在 rules 数组里的下标，从 0 开始。 */
    public static final class Rejected {
        public final int index;
        public final String src;
        public final String dst;
        public final String host;
        public final String act;
        public final String code;

        Rejected(int index, String src, String dst, String host, String act, String code) {
            this.index = index;
            this.src = src;
            this.dst = dst;
            this.host = host;
            this.act = act;
            this.code = code;
        }

        @Override
        public String toString() {
            return "Rejected{#" + index + " " + code + " act=" + act + "}";
        }
    }

    /** 解析结果。整包失败不会走到这里（抛 PackException）。 */
    public static final class Parsed {
        public final int version;
        public final List<Rules.Rule> accepted;
        public final List<Rejected> rejected;
        public final List<String> warnings;
        /** 最终写入形态含 '*' 的条数（§3.5）。 */
        public final int wildcardCount;

        Parsed(int version, List<Rules.Rule> accepted, List<Rejected> rejected,
               List<String> warnings, int wildcardCount) {
            this.version = version;
            this.accepted = accepted;
            this.rejected = rejected;
            this.warnings = warnings;
            this.wildcardCount = wildcardCount;
        }

        public int total() {
            return accepted.size() + rejected.size();
        }

        /**
         * 放行条目数（{@code allow=true}）。
         *
         * <p>放行能进包之后，安装端必须在动手之前把这件事说清楚：放行 = 这些跳转
         * 不再询问、直接通过。不加统计，界面上「接受 12 条」和「接受 11 条拦截 + 1 条放行」
         * 长得一模一样，用户没有机会发现自己是把某个支付跳转放开了。
         */
        public int allowCount() {
            int n = 0;
            for (int i = 0; i < accepted.size(); i++) {
                if (accepted.get(i).allow) {
                    n++;
                }
            }
            return n;
        }
    }

    /**
     * 整包失败。携带 §13 的错误码与（可选）下标。
     *
     * <p>放在 PackSpec 内部而不是新开一个顶层类：§12.1 规定生产类只能有 7 个，
     * 不为一个异常类型动文件清单。
     */
    public static final class PackException extends IllegalArgumentException {
        private static final long serialVersionUID = 1L;

        public final String code;
        public final int index;

        PackException(String code, int index, String message) {
            super(code + (index >= 0 ? " @" + index : "") + (message == null ? "" : "：" + message));
            this.code = code;
            this.index = index;
        }

        PackException(String code, String message) {
            this(code, -1, message);
        }
    }

    // ------------------------------------------------------------------
    // 严格分类器（§3.2，只给外部包用）
    // ------------------------------------------------------------------

    /**
     * 外部条目的形态判定。<b>不做 trim</b>：带空白一律拒绝。
     *
     * <p>本方法不接收 dst，所以 {@link ActKind#RELATIVE} 只表示“语法上是相对类名”；
     * 能不能展开、展开后合不合法由 {@link #parseStrict} 用两参数重载判断。
     * 本机规则<b>不得</b>用它 —— 本机用 {@link PackCond#classifyLocal(String)}，
     * 否则合法的 {@code com.a.F*} 会被判成 BAD_WILDCARD（§3.7）。
     */
    public static ActKind classifyExternal(String raw) {
        if (raw == null) {
            return ActKind.NULL;
        }
        if (raw.isEmpty()) {
            return ActKind.EMPTY;
        }
        if (hasWhitespace(raw)) {
            return ActKind.WHITESPACE;
        }
        if ("*".equals(raw)) {
            return ActKind.WHOLE_APP;
        }
        if (raw.charAt(0) == '*') {
            return ActKind.LEAD_WILDCARD;
        }
        if (raw.endsWith(".*")) {
            String prefix = raw.substring(0, raw.length() - 2);
            if (prefix.indexOf('*') >= 0) {
                return ActKind.MULTI_STAR;
            }
            if (!prefix.matches(NAME_PATTERN)) {
                return ActKind.BAD_PREFIX;
            }
            return ActKind.PREFIX_WILDCARD;
        }
        if (raw.indexOf('*') >= 0) {
            // 覆盖 com.example.F*、com.*.Foo、com.example.**、com.example.*.Foo
            return ActKind.BAD_WILDCARD;
        }
        if (raw.charAt(0) == '.') {
            return ActKind.RELATIVE;
        }
        if (raw.indexOf('.') < 0) {
            return ActKind.SIMPLE_NAME;
        }
        if (raw.matches(NAME_PATTERN)) {
            return ActKind.FULL;
        }
        return ActKind.BAD_FORMAT;
    }

    /**
     * 带 dst 的完整判定：只比无 dst 版本多一步“相对类名能不能展开”。
     *
     * <p>展开规则：{@code dst + raw}（raw 以 '.' 开头），展开后必须落 FULL，
     * 否则 BAD_FORMAT —— 这条防的是 {@code "."} 这种“相对一个空类名”的写法。
     */
    private static ActKind classifyExternal(String raw, String dst) {
        ActKind kind = classifyExternal(raw);
        if (kind != ActKind.RELATIVE) {
            return kind;
        }
        if (dst == null || !dst.matches(NAME_PATTERN)) {
            return ActKind.RELATIVE_NO_DST;
        }
        String expanded = dst + raw;
        ActKind after = classifyExternal(expanded);
        return after == ActKind.FULL ? ActKind.RELATIVE : ActKind.BAD_FORMAT;
    }

    /** 展开相对类名；只对已经判定为 RELATIVE 的条目调用。 */
    private static String expandRelative(String dst, String raw) {
        return dst + raw;
    }

    private static boolean hasWhitespace(String s) {
        for (int i = 0; i < s.length(); i++) {
            if (Character.isWhitespace(s.charAt(i))) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // 严格解析入口
    // ------------------------------------------------------------------

    /**
     * 严格解析一份外部包文本。
     *
     * @throws PackException 整包失败（结构、版本、条数、体积、字段总长）
     */
    public static Parsed parseStrict(String text) {
        if (text == null) {
            throw new PackException(ERR_TOP_NOT_OBJECT, "文本为 null");
        }
        int bytes = text.getBytes(UTF8).length;
        if (bytes > MAX_BYTES) {
            throw new PackException(ERR_PACK_TOO_BIG, "包体 " + bytes + " 字节，上限 " + MAX_BYTES);
        }

        JSONObject top;
        try {
            top = new JSONObject(text);
        } catch (JSONException e) {
            // 顶层是数组、或根本不是 JSON：两者都无法当成包，统一按“不是对象”拒绝
            throw new PackException(ERR_TOP_NOT_OBJECT, e.getMessage());
        }

        checkTopLevelFields(top);
        String format = optStringOrNull(top, "format");
        if (!FORMAT.equals(format)) {
            throw new PackException(ERR_FORMAT_MISMATCH, "format=" + format);
        }
        if (!isIntOne(top.opt("schema"))) {
            throw new PackException(ERR_SCHEMA_MISMATCH, "schema=" + top.opt("schema"));
        }
        int version = readVersion(top);
        checkOptionalMeta(top);
        checkNameLists(top);

        Object rulesValue = top.opt("rules");
        if (!(rulesValue instanceof JSONArray)) {
            throw new PackException(ERR_RULES_NOT_ARRAY, "rules 不是数组");
        }
        JSONArray rules = (JSONArray) rulesValue;
        int count = rules.length();
        // 先判条数，再逐条校验（§14.5）
        if (count < 1) {
            throw new PackException(ERR_TOO_FEW, "0 条");
        }
        if (count > MAX_RULES) {
            throw new PackException(ERR_TOO_MANY, count + " 条，上限 " + MAX_RULES);
        }

        List<Rules.Rule> accepted = new ArrayList<Rules.Rule>(count);
        List<Rejected> rejected = new ArrayList<Rejected>();
        List<String> warnings = new ArrayList<String>();
        long fieldBytesTotal = 0;
        int wildcardCount = 0;

        for (int i = 0; i < count; i++) {
            Object item = rules.opt(i);
            if (!(item instanceof JSONObject)) {
                // 元素不是对象时没法取四字段，Rejected 里全填 null
                rejected.add(new Rejected(i, null, null, null, null, ERR_RULE_NOT_OBJECT));
                continue;
            }
            JSONObject obj = (JSONObject) item;
            Object vSrc = obj.opt("src");
            Object vDst = obj.opt("dst");
            Object vHost = obj.opt("host");
            Object vAct = obj.opt("act");
            String sSrc = vSrc instanceof String ? (String) vSrc : null;
            String sDst = vDst instanceof String ? (String) vDst : null;
            String sHost = vHost instanceof String ? (String) vHost : null;
            String sAct = vAct instanceof String ? (String) vAct : null;

            fieldBytesTotal += byteLen(sSrc) + byteLen(sDst) + byteLen(sHost) + byteLen(sAct);

            String code = checkOneRule(obj, sSrc, sDst, sHost, sAct);
            if (code != null) {
                rejected.add(new Rejected(i, sSrc, sDst, sHost, sAct, code));
                continue;
            }

            // 到这里四字段与 allow 都已合法，act 按分类结果决定是否展开
            String finalAct = sAct;
            if (classifyExternal(sAct, sDst) == ActKind.RELATIVE) {
                finalAct = expandRelative(sDst, sAct);
                warnings.add("#" + i + " 相对类名已展开为 " + finalAct);
            }
            // checkOneRule 已确认 allow 是显式布尔。放行（true）与拦截（false）都按原意进包：
            // 包只是「规则的一种传输形态」，结论该由规则本身带，而不是由包格式决定。
            boolean bAllow = Boolean.TRUE.equals(obj.opt("allow"));
            Rules.Rule rule = new Rules.Rule(sSrc, sDst, sHost, finalAct, bAllow);
            accepted.add(rule);
            if (finalAct.indexOf('*') >= 0) {
                wildcardCount++;
            }
        }

        // 四字段合计按“全包”算：100 条 × 四字段各 200 字节 = 80000 > 65536（§14、T19）
        if (fieldBytesTotal > MAX_FIELDS_TOTAL_BYTES) {
            throw new PackException(ERR_FIELDS_TOO_BIG,
                    "四字段合计 " + fieldBytesTotal + " 字节，上限 " + MAX_FIELDS_TOTAL_BYTES);
        }

        return new Parsed(version, accepted, rejected, warnings, wildcardCount);
    }

    /** 顶层白名单与运行态字段（§14.1）。 */
    private static void checkTopLevelFields(JSONObject top) {
        Iterator<String> keys = top.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (RUNTIME_FIELDS.contains(key)) {
                throw new PackException(ERR_RUNTIME_FIELD, key);
            }
            if (!TOP_FIELDS.contains(key)) {
                throw new PackException(ERR_UNKNOWN_FIELD, key);
            }
        }
    }

    private static int readVersion(JSONObject top) {
        if (!top.has("version")) {
            throw new PackException(ERR_VERSION_MISSING, "无 version 字段");
        }
        Object v = top.opt("version");
        if (v == null || v == JSONObject.NULL) {
            throw new PackException(ERR_VERSION_MISSING, "version 为 null");
        }
        // §14.6：整型与浮点可区分；Android 给 Integer、测试桩给 Long，两者都算整数
        if (!(v instanceof Number) || v instanceof Double || v instanceof Float) {
            throw new PackException(ERR_VERSION_TYPE, "version 类型：" + v.getClass().getSimpleName());
        }
        int version = ((Number) v).intValue();
        if (version != SUPPORTED_VERSION) {
            throw new PackException(ERR_VERSION_UNSUPPORTED, "version=" + version);
        }
        return version;
    }

    /** 可选元信息：name / author / updated（§14.1）。 */
    private static void checkOptionalMeta(JSONObject top) {
        if (top.has("name")) {
            Object v = top.opt("name");
            if (!(v instanceof String)) {
                throw new PackException(ERR_META_NAME, "name 不是字符串");
            }
            int len = byteLen((String) v);
            if (len < 1 || len > MAX_META_TEXT_BYTES) {
                throw new PackException(ERR_META_NAME, "name 长度 " + len);
            }
        }
        if (top.has("author")) {
            Object v = top.opt("author");
            if (!(v instanceof String)) {
                throw new PackException(ERR_META_NAME, "author 不是字符串");
            }
            if (byteLen((String) v) > MAX_META_TEXT_BYTES) {
                throw new PackException(ERR_FIELD_LONG, "author 超过 64 字节");
            }
        }
        if (top.has("updated")) {
            Object v = top.opt("updated");
            if (!(v instanceof String) || !((String) v).matches(DATE_PATTERN)) {
                throw new PackException(ERR_META_UPDATED, "updated=" + v);
            }
        }
    }

    /** 三个名单字段必须为空数组（§14.1）。 */
    private static void checkNameLists(JSONObject top) {
        String[] names = {"denyCallerPackages", "allowCallerPackages", "allowTargetPackages"};
        for (int i = 0; i < names.length; i++) {
            String name = names[i];
            if (!top.has(name)) {
                continue;   // 缺失 = 视为空
            }
            Object v = top.opt(name);
            if (!(v instanceof JSONArray)) {
                // 含显式 null：都不能当成“空数组”糊过去
                throw new PackException(ERR_NAMES_TYPE, name);
            }
            if (((JSONArray) v).length() > 0) {
                throw new PackException(ERR_NAMES_NOT_EMPTY, name);
            }
        }
    }

    /**
     * 校验一条规则，返回错误码；合法返回 null。
     *
     * <p>顺序：白名单 -> 字段存在性/类型 -> 字节长度 -> 具体取值。
     * 这个顺序让“字段写错类型”与“字段超长”各自得到最贴切的码，而不是被后面的检查掩盖。
     */
    private static String checkOneRule(JSONObject obj, String src, String dst, String host, String act) {
        Iterator<String> keys = obj.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            if (!RULE_FIELDS.contains(key)) {
                return ERR_FIELD_UNKNOWN;
            }
        }

        // src / dst：缺失与 null 分开报
        if (!obj.has("src")) {
            return ERR_FIELD_MISSING;
        }
        if (isJsonNull(obj, "src")) {
            return ERR_FIELD_NULL;
        }
        if (src == null) {
            return ERR_FIELD_MISSING;   // 类型不是字符串：按“当它没写”处理，warnings 里可见原值
        }
        if (!obj.has("dst")) {
            return ERR_FIELD_MISSING;
        }
        if (isJsonNull(obj, "dst")) {
            return ERR_FIELD_NULL;
        }
        if (dst == null) {
            return ERR_FIELD_MISSING;
        }

        // host：缺失与 null 同码（§14.3 明确）
        if (!obj.has("host")) {
            return ERR_HOST_MISSING;
        }
        if (isJsonNull(obj, "host")) {
            return ERR_HOST_MISSING;
        }
        if (host == null || !"*".equals(host)) {
            return ERR_HOST_NOT_WILDCARD;
        }

        // allow：必须显式写 true 或 false。
        // 以前这里允许缺省（缺省=允许 -> 一律拒绝）；现在放行也能进包，缺省就出现
        // 「没写 allow 的一条到底是放行还是拦截」的歧义。一条放行足以让对方的跳转
        // 被静默放过，所以不允许靠默认值猜，必须由作者写清楚。
        if (!obj.has("allow")) {
            return ERR_ALLOW_MISSING;
        }
        if (isJsonNull(obj, "allow")) {
            return ERR_ALLOW_TYPE;
        }
        Object allow = obj.opt("allow");
        if (!(allow instanceof Boolean)) {
            return ERR_ALLOW_TYPE;
        }

        // 单字段 256 字节（UTF-8），在取值校验之前判，避免超长串被分类器当成合法 FULL
        if (byteLen(src) > MAX_FIELD_BYTES) {
            return ERR_FIELD_LONG;
        }
        if (byteLen(dst) > MAX_FIELD_BYTES) {
            return ERR_FIELD_LONG;
        }
        if (byteLen(host) > MAX_FIELD_BYTES) {
            return ERR_FIELD_LONG;
        }
        if (act != null && byteLen(act) > MAX_FIELD_BYTES) {
            return ERR_FIELD_LONG;
        }

        // 相对类名的错误必须比“dst 是通配”更早报：T14 的期望是
        // act=".A" + dst="*" -> ERR_ACT_RELATIVE_NO_DST，而不是 ERR_DST_WILDCARD。
        // 理由：此时 act 本身就没法解释，报 dst 的错会把人引到错误的方向。
        if (act != null && !act.isEmpty() && act.charAt(0) == '.') {
            ActKind rel = classifyExternal(act, dst);
            if (rel == ActKind.RELATIVE_NO_DST) {
                return ERR_ACT_RELATIVE_NO_DST;
            }
            if (rel == ActKind.BAD_FORMAT) {
                return ERR_ACT_FORMAT;
            }
        }

        if ("*".equals(src)) {
            return ERR_SRC_WILDCARD;
        }
        if ("*".equals(dst)) {
            return ERR_DST_WILDCARD;
        }

        // §14.2 要求 src/dst 符合 §3.3 的包名语法。§13 没有为“包名格式错”单列错误码，
        // 这里沿用 ERR_FIELD_MISSING（语义 = 这一侧的字段不可用），并在报告里登记为
        // 待设计确认项：要么补一个码，要么明确“语法错也算 MISSING”。
        //
        // 不校验会更糟：src=" com.a"（带空格）能被 equals 匹配到才怪，但它会以合法条目
        // 进 accepted、进 owned，最后表现为“装了却拦不住”，比直接拒绝难查得多。
        if (!src.matches(NAME_PATTERN)) {
            return ERR_FIELD_MISSING;
        }
        if (!dst.matches(NAME_PATTERN)) {
            return ERR_FIELD_MISSING;
        }

        // act：缺失 / null / 空 / 空白 / 语法
        if (!obj.has("act")) {
            return ERR_ACT_MISSING;
        }
        if (isJsonNull(obj, "act")) {
            return ERR_ACT_NULL;
        }
        if (act == null) {
            return ERR_ACT_FORMAT;   // 非字符串（数字/对象）：语法层拒绝
        }
        return codeOf(classifyExternal(act, dst));
    }

    /** 把分类结果映射到错误码；接受形态返回 null。 */
    private static String codeOf(ActKind kind) {
        switch (kind) {
            case FULL:
            case RELATIVE:
            case PREFIX_WILDCARD:
                return null;
            case WHOLE_APP:
                return ERR_ACT_WHOLE_APP;
            case LEAD_WILDCARD:
                return ERR_ACT_LEAD_WILDCARD;
            case SIMPLE_NAME:
                return ERR_ACT_SIMPLE_NAME;
            case BAD_PREFIX:
                return ERR_ACT_BAD_PREFIX;
            case MULTI_STAR:
                return ERR_ACT_MULTI_STAR;
            case WHITESPACE:
                return ERR_ACT_WHITESPACE;
            case EMPTY:
                return ERR_ACT_EMPTY;
            case NULL:
                return ERR_ACT_NULL;
            case MISSING:
                return ERR_ACT_MISSING;
            case RELATIVE_NO_DST:
                return ERR_ACT_RELATIVE_NO_DST;
            case BAD_WILDCARD:
            case BAD_FORMAT:
            default:
                return ERR_ACT_FORMAT;
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    private static boolean isJsonNull(JSONObject obj, String key) {
        if (!obj.has(key)) {
            return false;
        }
        Object v = obj.opt(key);
        return v == null || v == JSONObject.NULL;
    }

    private static String optStringOrNull(JSONObject obj, String key) {
        Object v = obj.opt(key);
        return v instanceof String ? (String) v : null;
    }

    private static boolean isIntOne(Object v) {
        if (!(v instanceof Number) || v instanceof Double || v instanceof Float) {
            return false;
        }
        return ((Number) v).intValue() == SCHEMA;
    }

    private static int byteLen(String s) {
        return s == null ? 0 : s.getBytes(UTF8).length;
    }

    // ---- 白名单 ----

    private static final Set<String> TOP_FIELDS = new HashSet<String>();

    static {
        TOP_FIELDS.add("format");
        TOP_FIELDS.add("schema");
        TOP_FIELDS.add("version");
        TOP_FIELDS.add("name");
        TOP_FIELDS.add("author");
        TOP_FIELDS.add("updated");
        TOP_FIELDS.add("rules");
        TOP_FIELDS.add("denyCallerPackages");
        TOP_FIELDS.add("allowCallerPackages");
        TOP_FIELDS.add("allowTargetPackages");
    }

    private static final Set<String> RULE_FIELDS = new HashSet<String>();

    static {
        RULE_FIELDS.add("src");
        RULE_FIELDS.add("dst");
        RULE_FIELDS.add("host");
        RULE_FIELDS.add("act");
        RULE_FIELDS.add("allow");
    }

    /** 运行态字段：出现在外部包里一律 ERR_RUNTIME_FIELD，而不是“未知字段”。 */
    private static final Set<String> RUNTIME_FIELDS = new HashSet<String>();

    static {
        RUNTIME_FIELDS.add("enabled");
        RUNTIME_FIELDS.add("logOnly");
        RUNTIME_FIELDS.add("allowPayment");
        RUNTIME_FIELDS.add("askAll");
        RUNTIME_FIELDS.add("enhance");
        RUNTIME_FIELDS.add("askAppBrand");
        RUNTIME_FIELDS.add("wxPkg");
        RUNTIME_FIELDS.add("aliPkg");
        RUNTIME_FIELDS.add("systemAppExceptions");
        RUNTIME_FIELDS.add("disabledGroups");
        RUNTIME_FIELDS.add("keepLog");
        RUNTIME_FIELDS.add("logExtras");
        RUNTIME_FIELDS.add("bypassWakepath");
        RUNTIME_FIELDS.add("diag");
        RUNTIME_FIELDS.add("payBackTtlSec");
        RUNTIME_FIELDS.add("wxPayCmd");
    }
}
