package com.lyl.nojump.data;

import android.content.Context;

import com.lyl.nojump.core.Rules;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 规则文件的导入 / 导出。
 *
 * <p>只搬「规则 + 三份名单」，不搬开关：开关是本机的运行偏好（仅记录、记录 extras、
 * 移除系统弹窗、支付免确认……），照搬别人手机上的设置只会让人一脸问号，
 * 真正值得互相传的只有「哪些跳转放行、哪些拦掉」。
 *
 * <p>文件本身就是一份能直接喂给 {@link Rules#fromJson(String)} 的配置，多出来的
 * format / exportedAt 只是给人看的，导入侧忽略即可。
 *
 * <p>导入是**合并**而不是替换：本机已有同一条匹配（来源 / 目标 / host / 页面）时保留本机的判定，
 * 不会因为导入一份别人的规则把这边已经调舒服的结果覆盖掉，重复导入也不会翻倍。
 *
 * <p>导入分三步，任何一步失败都不会留下改了一半的规则：
 * <ol>
 *   <li>{@link #parse} 只读校验 —— 结构性错误（不是 JSON、rules 不是数组）直接拒绝整份文件，
 *       单条坏条目（缺来源/目标）跳过并计数；</li>
 *   <li>{@link #merge} 纯内存合并，只改传进来的 {@code local} 对象，不落盘；</li>
 *   <li>合并出了新内容才写一次盘（临时文件 + rename），写失败就报错，不假装成功。</li>
 * </ol>
 */
public final class RuleFile {
    public static final String FORMAT = "nojump-rules";
    /** 上限 512KB：正常规则文件只有几 KB，超过这个数基本是选错了文件 */
    private static final int MAX_BYTES = 512 * 1024;

    private RuleFile() {
    }

    /** 一次导入的结果，给界面拼提示文案用 */
    public static final class ImportResult {
        /** 真正新增的规则条数 */
        public int addedRules;
        /** 新增的名单条目数 */
        public int addedNames;
        /** 合并后本机规则总数 */
        public int totalRules;
        /** 本机已有同条件、判定相同，跳过 */
        public int keptRules;
        /** 本机已有同条件、判定相反，保留本机判定 */
        public int conflicts;
        /** 文件里无效、被跳过的条目 */
        public int skipped;
        /** 文件来自更新版本 / 字段被纠正等提醒，可空 */
        public String warning;

        /** 有没有任何新内容进来 */
        public boolean changed() {
            return addedRules > 0 || addedNames > 0;
        }
    }

    /** 校验后的文件内容。规则已规范化，但还没有和本机合并 */
    public static final class Parsed {
        public int version;
        public String format;
        /** 文件版本比本机认识的新：能读已知部分，但可能丢字段 */
        public boolean tooNew;
        /** 无效条目数（不是对象、缺来源/目标） */
        public int skipped;
        /** 字段类型不对、被纠正的条数 */
        public int fixed;
        public final List<Rules.Rule> rules = new ArrayList<Rules.Rule>();
        public final List<String> denyCallerPackages = new ArrayList<String>();
        public final List<String> allowCallerPackages = new ArrayList<String>();
        public final List<String> allowTargetPackages = new ArrayList<String>();
    }

    /** 当前规则 + 名单，序列化成导出文件内容 */
    public static String exportText(Context context) {
        Rules rules = RulesRepo.load(context);
        try {
            JSONObject json = new JSONObject();
            json.put("format", FORMAT);
            json.put("version", Rules.VERSION);
            json.put("exportedAt", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date()));
            json.put("rules", rulesArray(rules.rules));
            json.put("denyCallerPackages", strArray(rules.denyCallerPackages));
            json.put("allowCallerPackages", strArray(rules.allowCallerPackages));
            json.put("allowTargetPackages", strArray(rules.allowTargetPackages));
            return json.toString(2);
        } catch (Throwable th) {
            return "{}";
        }
    }

    /** 导出文件名：nojump-rules-20261204-1530.json */
    public static String fileName() {
        return "nojump-rules-" + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".json";
    }

    /**
     * 把文件内容并进本机规则。
     *
     * @throws IllegalArgumentException 文件不是规则文件（给界面直接 toast 用）
     */
    public static ImportResult importText(Context context, String text) {
        return importText(context, text, null);
    }

    /**
     * 带分组的导入。
     *
     * @param groupName 这一批规则的组名。文件里规则自己带了 group（本机导出的备份）就保留原组，
     *                  没带的（别人手写的、老版本导出的）统一归到这个组名下，方便整组开关。
     */
    public static ImportResult importText(Context context, String text, String groupName) {
        Parsed parsed = parse(text);
        Rules local = RulesRepo.load(context);
        ImportResult result = merge(local, parsed, groupName);
        result.skipped = parsed.skipped;
        result.warning = warningOf(parsed);
        if (result.changed()) {
            // 先落本机镜像，再让系统侧按并集收拢：OP_SYNC 只增不删，
            // 所以这一步失败也只是「暂存在镜像里」，下次打开 App 会自动补送。
            // 但镜像本身写不进去就必须报错 —— 否则界面说「已导入」，重启后什么都没有。
            if (!RulesRepo.saveSnapshotChecked(context, local.toJson())) {
                throw new IllegalStateException("写入本机规则失败，导入没有生效");
            }
            RulesRepo.sync(context);
        }
        return result;
    }

    /**
     * 只读校验 + 规范化。不改本机任何东西，也不依赖 Context —— 方便在 JVM 里直接测。
     *
     * @throws IllegalArgumentException 结构性错误，消息可直接给用户看
     */
    public static Parsed parse(String text) {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("文件是空的");
        }
        String json = text.trim();
        JSONObject head;
        try {
            head = new JSONObject(json);
        } catch (Throwable th) {
            throw new IllegalArgumentException("JSON 格式不对，不像规则文件");
        }
        if (!head.has("rules") && !head.has("denyCallerPackages")
                && !head.has("allowCallerPackages") && !head.has("allowTargetPackages")) {
            throw new IllegalArgumentException("不是规则文件");
        }
        // 结构性错误整份拒绝：半份规则导进去，用户根本没法制断哪里不对
        requireArray(head, "rules");
        requireArray(head, "denyCallerPackages");
        requireArray(head, "allowCallerPackages");
        requireArray(head, "allowTargetPackages");

        Parsed parsed = new Parsed();
        parsed.version = head.optInt("version", 1);
        parsed.format = head.optString("format", "");
        parsed.tooNew = parsed.version > Rules.VERSION;

        JSONArray rulesArray = head.optJSONArray("rules");
        if (rulesArray != null) {
            for (int i = 0; i < rulesArray.length(); i++) {
                Object raw = rulesArray.opt(i);
                if (!(raw instanceof JSONObject)) {
                    parsed.skipped++;
                    continue;
                }
                JSONObject item = (JSONObject) raw;
                String src = stringOf(item, "src");
                String dst = stringOf(item, "dst");
                // 来源/目标为空 = 这条规则永远不会命中。不改成 "*"（那会变成「任何来源」，
                // 比丢弃危险得多），直接跳过并计数。
                if (blank(src) || blank(dst)) {
                    parsed.skipped++;
                    continue;
                }
                String host = hostOf(stringOf(item, "host"));
                String act = actOf(stringOf(item, "act"), dst);
                boolean allow = boolOf(item, "allow", true);
                if (item.has("src") && !(item.opt("src") instanceof String)) {
                    parsed.fixed++;
                }
                if (item.has("allow") && !(item.opt("allow") instanceof Boolean)) {
                    parsed.fixed++;
                }
                Rules.Rule rule = new Rules.Rule(src.trim(), dst.trim(), host, act, allow);
                rule.group = stringOf(item, "group");
                if (rule.group == null) {
                    rule.group = "";
                }
                parsed.rules.add(rule);
            }
        }
        // 老版本按具体页面存的小程序规则折成一条（v8 迁移的同一套逻辑）
        if (parsed.version < 8) {
            Rules.collapseAppBrandRules(parsed.rules);
        }
        readNames(head, "denyCallerPackages", parsed.denyCallerPackages);
        readNames(head, "allowCallerPackages", parsed.allowCallerPackages);
        readNames(head, "allowTargetPackages", parsed.allowTargetPackages);
        return parsed;
    }

    /**
     * 纯内存合并：把 {@code parsed} 并进 {@code local}。
     *
     * <p>只改 {@code local}，不落盘、不碰 Context。返回的统计里 {@code conflicts}
     * 是「条件一样、结论和本机相反」的条数 —— 这部分按既有约定保留本机判定，
     * 但必须让用户知道，否则他会以为导入的拦截规则生效了。
     */
    public static ImportResult merge(Rules local, Parsed parsed, String groupName) {
        ImportResult result = new ImportResult();
        if (local == null) {
            return result;
        }
        if (parsed != null) {
            for (Rules.Rule rule : parsed.rules) {
                // 文件里没写分组的，归到这次导入的组；写了就按原样保留
                if (blank(rule.group) && groupName != null && !groupName.isEmpty()) {
                    rule.group = groupName;
                }
                int hit = findByCond(local.rules, rule);
                if (hit < 0) {
                    local.rules.add(rule);
                    result.addedRules++;
                } else if (local.rules.get(hit).allow == rule.allow) {
                    result.keptRules++;
                } else {
                    result.conflicts++;
                }
            }
            result.addedNames += addMissing(local.denyCallerPackages, parsed.denyCallerPackages);
            result.addedNames += addMissing(local.allowCallerPackages, parsed.allowCallerPackages);
            result.addedNames += addMissing(local.allowTargetPackages, parsed.allowTargetPackages);
        }
        result.totalRules = local.rules.size();
        return result;
    }

    /** 给界面拼一句提醒；没有问题返回 null */
    public static String warningOf(Parsed parsed) {
        if (parsed == null) {
            return null;
        }
        if (parsed.tooNew) {
            return "文件来自更新的版本（v" + parsed.version + "），只导入了本机能识别的部分";
        }
        if (parsed.skipped > 0 || parsed.fixed > 0) {
            StringBuilder sb = new StringBuilder();
            if (parsed.skipped > 0) {
                sb.append(parsed.skipped).append(" 条无效条目被跳过");
            }
            if (parsed.fixed > 0) {
                if (sb.length() > 0) {
                    sb.append("，");
                }
                sb.append(parsed.fixed).append(" 处字段类型不对，已按文本处理");
            }
            return sb.toString();
        }
        return null;
    }

    /** 读整个文件；超过上限直接拒绝，免得把几百 MB 的东西读进内存 */
    public static String readAll(InputStream in) throws Exception {
        if (in == null) {
            throw new IllegalStateException("打不开文件");
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
            byte[] buffer = new byte[8192];
            int total = 0;
            int read;
            while ((read = in.read(buffer)) > 0) {
                total += read;
                if (total > MAX_BYTES) {
                    throw new IllegalArgumentException("文件太大，不像是规则文件");
                }
                out.write(buffer, 0, read);
            }
            return out.toString("UTF-8");
        } finally {
            try {
                in.close();
            } catch (Throwable unused) {
            }
        }
    }

    // -------------------------------------------------------------- 内部

    /** 同一条匹配只比较四个维度，不看 allow：本机已经对这条匹配做过决定就保留本机的 */
    private static int findByCond(List<Rules.Rule> list, Rules.Rule target) {
        String src = text(target.src);
        String dst = text(target.dst);
        String host = hostOf(target.host);
        String act = actOf(target.act, dst);
        for (int i = 0; i < list.size(); i++) {
            Rules.Rule rule = list.get(i);
            String dst2 = text(rule.dst);
            if (src.equals(text(rule.src)) && dst.equals(dst2)
                    && sameHost(host, hostOf(rule.host))
                    && act.equals(actOf(rule.act, dst2))) {
                return i;
            }
        }
        return -1;
    }

    private static boolean sameHost(String hostA, String hostB) {
        return canonHost(hostA).equals(canonHost(hostB));
    }

    /** 域名按「不区分大小写、末尾的点可有可无」比 */
    private static String canonHost(String host) {
        String str = text(host);
        int end = str.length();
        while (end > 0 && str.charAt(end - 1) == '.') {
            end--;
        }
        return (end == str.length() ? str : str.substring(0, end)).toLowerCase(Locale.US);
    }

    private static void requireArray(JSONObject head, String key) {
        if (!head.has(key)) {
            return;
        }
        if (!(head.opt(key) instanceof JSONArray)) {
            throw new IllegalArgumentException(key + " 不是数组，文件已经损坏");
        }
    }

    private static void readNames(JSONObject head, String key, List<String> out) {
        JSONArray array = head.optJSONArray(key);
        if (array == null) {
            return;
        }
        for (int i = 0; i < array.length(); i++) {
            Object raw = array.opt(i);
            if (!(raw instanceof String)) {
                continue;
            }
            String name = ((String) raw).trim();
            if (!name.isEmpty() && !out.contains(name)) {
                out.add(name);
            }
        }
    }

    /** 字段值统一转字符串：数字/布尔被误写成非字符串时按文本处理，不算结构性损坏 */
    private static String stringOf(JSONObject item, String key) {
        if (!item.has(key)) {
            return null;
        }
        Object raw = item.opt(key);
        if (raw == null || raw == JSONObject.NULL) {
            return null;
        }
        if (raw instanceof String) {
            return (String) raw;
        }
        return String.valueOf(raw);
    }

    private static boolean boolOf(JSONObject item, String key, boolean def) {
        Object raw = item.has(key) ? item.opt(key) : null;
        if (raw instanceof Boolean) {
            return ((Boolean) raw).booleanValue();
        }
        if (raw instanceof String) {
            String str = ((String) raw).trim();
            if ("true".equalsIgnoreCase(str) || "1".equals(str)) {
                return true;
            }
            if ("false".equalsIgnoreCase(str) || "0".equals(str)) {
                return false;
            }
        }
        if (raw instanceof Number) {
            return ((Number) raw).intValue() != 0;
        }
        return def;
    }

    private static String hostOf(String host) {
        return blank(host) ? "*" : host.trim();
    }

    /**
     * 页面字段规范化。
     *
     * <p>手写规则常把 Activity 写成 {@code .ui.LauncherUI}（跟 manifest 里的写法一致），
     * 而真实匹配用的是全类名，不补全就永远对不上。含 {@code *} 的通配和短类名原样保留，
     * 交给 {@link Rules#actMatches} 的末段匹配处理。
     */
    private static String actOf(String act, String dst) {
        if (blank(act)) {
            return "*";
        }
        String str = act.trim();
        if ("*".equals(str) || str.indexOf('*') >= 0) {
            return str;
        }
        if (str.startsWith(".") && !blank(dst) && !"*".equals(dst)) {
            return dst + str;
        }
        return str;
    }

    private static String text(String str) {
        return str == null ? "" : str;
    }

    private static boolean blank(String str) {
        return str == null || str.isEmpty();
    }

    private static int addMissing(List<String> list, List<String> incoming) {
        int added = 0;
        for (String name : incoming) {
            if (name != null && !name.isEmpty() && !list.contains(name)) {
                list.add(name);
                added++;
            }
        }
        return added;
    }

    private static JSONArray rulesArray(List<Rules.Rule> rules) throws Exception {
        JSONArray array = new JSONArray();
        for (Rules.Rule rule : rules) {
            JSONObject item = new JSONObject();
            item.put("src", rule.src);
            item.put("dst", rule.dst);
            item.put("host", rule.host);
            item.put("act", rule.act);
            item.put("allow", rule.allow);
            // 带上分组：自己导出再导入时能回到原来的组，不会全变成「自定义」
            if (rule.group != null && !rule.group.isEmpty()) {
                item.put("group", rule.group);
            }
            array.put(item);
        }
        return array;
    }

    private static JSONArray strArray(List<String> list) {
        JSONArray array = new JSONArray();
        for (String name : list) {
            array.put(name);
        }
        return array;
    }
}
