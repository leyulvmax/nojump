package com.lyl.nojump.data;

import android.content.Context;

import com.lyl.nojump.core.Rules;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 规则文件的导入 / 导出。
 *
 * 只搬「规则 + 三份名单」，不搬开关：开关是本机的运行偏好（仅记录、记录 extras、
 * 移除系统弹窗、支付免确认……），照搬别人手机上的设置只会让人一脸问号，
 * 真正值得互相传的只有「哪些跳转放行、哪些拦掉」。
 *
 * 文件本身就是一份能直接喂给 {@link Rules#fromJson(String)} 的配置，多出来的
 * format / exportedAt 只是给人看的，导入侧忽略即可。
 *
 * 导入是**合并**而不是替换：本机已有同一条匹配（来源 / 目标 / host / 页面）时保留本机的判定，
 * 不会因为导入一份别人的规则把这边已经调舒服的结果覆盖掉，重复导入也不会翻倍。
 */
public final class RuleFile {
    public static final String FORMAT = "nojump-rules";
    /** 上限 512KB：正常规则文件只有几 KB，超过这个数基本是选错了文件 */
    private static final int MAX_BYTES = 512 * 1024;

    private RuleFile() {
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
     * @return {新增规则数, 新增名单条目数, 合并后规则总数}
     * @throws IllegalArgumentException 文件不是规则文件（给界面直接 toast 用）
     */
    public static int[] importText(Context context, String text) {
        return importText(context, text, null);
    }

    /**
     * 带分组的导入。
     *
     * @param groupName 这一批规则的组名。文件里规则自己带了 group（本机导出的备份）就保留原组，
     *                  没带的（别人手写的、老版本导出的）统一归到这个组名下，方便整组开关。
     */
    public static int[] importText(Context context, String text, String groupName) {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("文件是空的");
        }
        String json = text.trim();
        try {
            JSONObject head = new JSONObject(json);
            if (!head.has("rules") && !head.has("denyCallerPackages") && !head.has("allowCallerPackages")) {
                throw new IllegalArgumentException("不是规则文件");
            }
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Throwable th) {
            throw new IllegalArgumentException("JSON 格式不对");
        }

        Rules incoming = Rules.fromJson(json);
        Rules local = RulesRepo.load(context);
        int addedRules = 0;
        for (Rules.Rule rule : incoming.rules) {
            // 文件里没写分组的，归到这次导入的组；写了就按原样保留
            if ((rule.group == null || rule.group.isEmpty())
                    && groupName != null && !groupName.isEmpty()) {
                rule.group = groupName;
            }
            if (!hasRule(local.rules, rule)) {
                local.rules.add(rule);
                addedRules++;
            }
        }
        int addedNames = 0;
        addedNames += addMissing(local.denyCallerPackages, incoming.denyCallerPackages);
        addedNames += addMissing(local.allowCallerPackages, incoming.allowCallerPackages);
        addedNames += addMissing(local.allowTargetPackages, incoming.allowTargetPackages);

        if (addedRules > 0 || addedNames > 0) {
            // 先落本机镜像，再让系统侧按并集收拢：OP_SYNC 只增不删，
            // 所以这一步失败也只是「暂存在镜像里」，下次打开 App 会自动补送。
            RulesRepo.saveSnapshot(context, local.toJson());
            RulesRepo.sync(context);
        }
        return new int[]{addedRules, addedNames, local.rules.size()};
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

    /** 同一条匹配只比较四个维度，不看 allow：本机已经对这条匹配做过决定就保留本机的 */
    private static boolean hasRule(List<Rules.Rule> list, Rules.Rule target) {
        String src = target.src == null ? "*" : target.src;
        String dst = target.dst == null ? "*" : target.dst;
        String host = target.host == null ? "*" : target.host;
        String act = target.act == null || target.act.isEmpty() ? "*" : target.act;
        for (Rules.Rule rule : list) {
            if (src.equals(rule.src) && dst.equals(rule.dst)
                    && host.equals(rule.host) && act.equals(rule.act)) {
                return true;
            }
        }
        return false;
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
