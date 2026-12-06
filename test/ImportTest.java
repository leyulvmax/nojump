import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.RuleFile;

/**
 * 规则导入的健壮性测试（纯逻辑，不依赖 Context / 文件系统）。
 *
 * <p>覆盖指导书里点名的几类边界：非法 JSON、字段缺失、字段类型错误、未知字段、
 * 重复规则、空维度、Activity 短写、域名大小写与末尾点、重复导入、旧版本升级。
 *
 * <p>全部走 {@link RuleFile#parse} + {@link RuleFile#merge} 这两个不碰磁盘的入口，
 * 所以能在 JVM 上真跑，不会因为「在手机上才有效果」而漏测。
 */
public final class ImportTest {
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

    private static void eqInt(int actual, int expect, String name) {
        check(actual == expect, name + " -> " + expect + " (actual " + actual + ")");
    }

    private static boolean throwsIAE(String text) {
        try {
            RuleFile.parse(text);
            return false;
        } catch (IllegalArgumentException e) {
            return e.getMessage() != null && !e.getMessage().isEmpty();
        }
    }

    public static void main(String[] args) {
        rejectsGarbage();
        skipsBadEntries();
        normalizes();
        futureVersion();
        oldVersionCollapse();
        mergeBasics();
        mergeConflict();
        idempotent();
        namesOnlyWhenPresent();
        roundTrip();
        emptyFile();

        System.out.println("ALL PASS (" + pass + " checks)");
    }

    /** 结构性错误整份拒绝，而且消息要能给人看 */
    private static void rejectsGarbage() {
        check(throwsIAE(null), "null 被拒");
        check(throwsIAE("   "), "空白被拒");
        check(throwsIAE("这不是 JSON"), "非 JSON 被拒");
        check(throwsIAE("[1,2,3]"), "顶层是数组被拒");
        check(throwsIAE("{\"foo\":1}"), "没有已知字段被拒");
        String msg = null;
        try {
            RuleFile.parse("{\"rules\":\"oops\"}");
        } catch (IllegalArgumentException e) {
            msg = e.getMessage();
        }
        check(msg != null && msg.contains("rules"), "rules 不是数组时点名 rules");
        check(throwsIAE("{\"rules\":[],\"denyCallerPackages\":{}}"), "名单不是数组被拒");
    }

    /** 单条坏数据跳过并计数，不连累整份文件 */
    private static void skipsBadEntries() {
        String json = "{\"version\":8,\"rules\":["
                + "{\"src\":\"com.a\",\"dst\":\"com.b\"},"
                + "{\"dst\":\"com.b\"},"
                + "{\"src\":\"com.a\"},"
                + "{\"src\":\"com.a\",\"dst\":\"com.b\",\"allow\":false},"
                + "\"not-an-object\","
                + "{\"src\":\"com.a\",\"dst\":\"com.b\",\"act\":\"com.b.P\"}"
                + "]}";
        RuleFile.Parsed parsed = RuleFile.parse(json);
        eqInt(parsed.skipped, 3, "三条坏条目被跳过（缺来源、缺目标、非对象）");
        eqInt(parsed.rules.size(), 3, "三条正常规则保留");
        check(RuleFile.warningOf(parsed).contains("3 条无效"), "提醒里带跳过条数");
    }

    /** 字段规范化：空维度补默认、Activity 短写补全类名 */
    private static void normalizes() {
        String json = "{\"version\":8,\"rules\":["
                + "{\"src\":\"com.a\",\"dst\":\"com.b\",\"host\":\"\",\"act\":\"\",\"allow\":true},"
                + "{\"src\":\"com.a\",\"dst\":\"com.b\",\"act\":\".ui.PayActivity\",\"allow\":false},"
                + "{\"src\":\"com.a\",\"dst\":\"com.b\",\"act\":\"PayActivity\",\"allow\":true},"
                + "{\"src\":\"com.a\",\"dst\":\"com.b\",\"act\":\"*.WebUI\",\"allow\":false}"
                + "]}";
        RuleFile.Parsed parsed = RuleFile.parse(json);
        eqInt(parsed.rules.size(), 4, "四条都合法");
        eqStr(parsed.rules.get(0).host, "*", "空 host 补成通配");
        eqStr(parsed.rules.get(0).act, "*", "空 act 补成整应用");
        eqStr(parsed.rules.get(1).act, "com.b.ui.PayActivity", "前导点的 Activity 按目标包补全");
        eqStr(parsed.rules.get(2).act, "PayActivity", "短类名原样保留（靠末段匹配）");
        eqStr(parsed.rules.get(3).act, "*.WebUI", "通配原样保留");

        // 数字被误写成字符串以外的类型：按文本处理并计数
        String loose = "{\"rules\":[{\"src\":123,\"dst\":\"com.b\",\"allow\":\"false\"}]}";
        RuleFile.Parsed p2 = RuleFile.parse(loose);
        eqStr(p2.rules.get(0).src, "123", "数字来源按文本处理");
        check(!p2.rules.get(0).allow, "字符串 \"false\" 解析成 false");
        check(p2.fixed >= 2, "字段类型纠正被计数");
    }

    /** 来自更新版本：不拒绝，但明确告诉用户可能丢字段 */
    private static void futureVersion() {
        RuleFile.Parsed parsed = RuleFile.parse("{\"version\":99,\"rules\":"
                + "[{\"src\":\"com.a\",\"dst\":\"com.b\"}]}");
        check(parsed.tooNew, "未来版本被标记");
        check(RuleFile.warningOf(parsed).contains("v99"), "提醒里带版本号");
        eqInt(parsed.rules.size(), 1, "已知字段照常读出来");
    }

    /** 旧版本按具体页面存的小程序规则要折成一条，否则导入后又得拒两次 */
    private static void oldVersionCollapse() {
        String json = "{\"version\":7,\"rules\":["
                + "{\"src\":\"com.hupu\",\"dst\":\"com.tencent.mm\",\"act\":"
                + "\"com.tencent.mm.plugin.appbrand.launching.AppBrandLaunchProxyUI\",\"allow\":false},"
                + "{\"src\":\"com.hupu\",\"dst\":\"com.tencent.mm\",\"act\":"
                + "\"com.tencent.mm.plugin.appbrand.ipc.AppBrandProcessProxyUI\",\"allow\":false}"
                + "]}";
        RuleFile.Parsed parsed = RuleFile.parse(json);
        eqInt(parsed.rules.size(), 1, "两条小程序页面规则折叠成一条");
        eqStr(parsed.rules.get(0).act, Rules.WX_APPBRAND_ANY, "折成小程序通配");
    }

    /** 合并且不覆盖本机：新条目进来，已有条目不动 */
    private static void mergeBasics() {
        Rules local = new Rules();
        local.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        RuleFile.Parsed parsed = RuleFile.parse("{\"version\":8,\"rules\":["
                + "{\"src\":\"com.a\",\"dst\":\"com.b\"},"
                + "{\"src\":\"com.c\",\"dst\":\"com.d\",\"allow\":false}"
                + "]}");
        RuleFile.ImportResult result = RuleFile.merge(local, parsed, "导入规则1");
        eqInt(result.addedRules, 1, "只新增没有的那条");
        eqInt(result.keptRules, 1, "已有且结论相同的被保留");
        eqInt(result.totalRules, 2, "合并后总数");
        eqInt(result.conflicts, 0, "没有冲突");
        eqStr(local.rules.get(0).allow ? "allow" : "block", "allow", "本机原有判定没被改");
        eqStr(local.rules.get(1).group, "导入规则1", "新条目归到导入组");

        // 文件里自带 group 的（本机导出的备份）保留原组
        Rules local2 = new Rules();
        RuleFile.Parsed in2 = RuleFile.parse("{\"rules\":[{\"src\":\"com.x\",\"dst\":\"com.y\","
                + "\"group\":\"老备份\"}]}");
        RuleFile.merge(local2, in2, "导入规则2");
        eqStr(local2.rules.get(0).group, "老备份", "原有分组不被导入组覆盖");
    }

    /** 条件一样、结论相反：保留本机，但必须计数让用户知道 */
    private static void mergeConflict() {
        Rules local = new Rules();
        local.rules.add(new Rules.Rule("com.a", "com.b", "*", "*", true));
        RuleFile.Parsed parsed = RuleFile.parse("{\"rules\":["
                + "{\"src\":\"com.a\",\"dst\":\"com.b\",\"allow\":false}]}");
        RuleFile.ImportResult result = RuleFile.merge(local, parsed, null);
        eqInt(result.addedRules, 0, "冲突条目不新增");
        eqInt(result.conflicts, 1, "冲突被计数");
        eqInt(local.rules.size(), 1, "规则条数没变");
        check(local.rules.get(0).allow, "本机的放行判定仍在");

        // 域名大小写 / 末尾点不同，视为同一条匹配
        Rules local2 = new Rules();
        local2.rules.add(new Rules.Rule("com.a", "com.b", "Example.COM", "*", true));
        RuleFile.Parsed in2 = RuleFile.parse("{\"rules\":[{\"src\":\"com.a\",\"dst\":\"com.b\","
                + "\"host\":\"example.com.\",\"allow\":false}]}");
        RuleFile.ImportResult r2 = RuleFile.merge(local2, in2, null);
        eqInt(r2.addedRules, 0, "域名大小写/尾点不同视为同一条");
        eqInt(r2.conflicts, 1, "并报为冲突");
    }

    /** 同一份文件导入两遍：第二遍什么都不加 */
    private static void idempotent() {
        Rules local = new Rules();
        String json = "{\"version\":8,\"rules\":["
                + "{\"src\":\"com.a\",\"dst\":\"com.b\"},"
                + "{\"src\":\"com.c\",\"dst\":\"com.d\",\"act\":\"com.d.P\"}"
                + "],\"denyCallerPackages\":[\"com.evil\"]}";
        RuleFile.ImportResult first = RuleFile.merge(local, RuleFile.parse(json), "G1");
        eqInt(first.addedRules, 2, "第一次新增两条");
        eqInt(first.addedNames, 1, "第一次新增一个名单");
        RuleFile.ImportResult second = RuleFile.merge(local, RuleFile.parse(json), "G1");
        eqInt(second.addedRules, 0, "第二次不新增规则");
        eqInt(second.addedNames, 0, "第二次不新增名单");
        eqInt(second.keptRules, 2, "第二次全部识别为已有");
        eqInt(local.rules.size(), 2, "总数没有翻倍");
        eqInt(local.denyCallerPackages.size(), 1, "名单没有重复");
    }

    /** 文件里没写的名单，不能凭空给本机加 */
    private static void namesOnlyWhenPresent() {
        Rules local = new Rules();
        int before = local.allowTargetPackages.size();
        RuleFile.merge(local, RuleFile.parse("{\"rules\":[{\"src\":\"com.a\",\"dst\":\"com.b\"}]}"),
                null);
        eqInt(local.allowTargetPackages.size(), before, "文件没带名单时不动本机名单");

        Rules local2 = new Rules();
        RuleFile.ImportResult r2 = RuleFile.merge(local2,
                RuleFile.parse("{\"allowTargetPackages\":[\"com.foo\",\"com.foo\",\"\",\"com.bar\"]}"),
                null);
        eqInt(r2.addedNames, 2, "名单去重且跳过空串");
    }

    /** 导出格式的关键字段能被自己读回来 */
    private static void roundTrip() {
        String exported = "{\"format\":\"nojump-rules\",\"version\":8,"
                + "\"exportedAt\":\"2026-12-06 12:00:00\","
                + "\"rules\":[{\"src\":\"com.a\",\"dst\":\"com.b\",\"host\":\"*\","
                + "\"act\":\"com.b.P\",\"allow\":false,\"group\":\"导入规则1\"}],"
                + "\"denyCallerPackages\":[\"com.evil\"],"
                + "\"allowCallerPackages\":[],\"allowTargetPackages\":[]}";
        RuleFile.Parsed parsed = RuleFile.parse(exported);
        eqStr(parsed.format, RuleFile.FORMAT, "format 被读出来（仅作参考）");
        eqInt(parsed.rules.size(), 1, "规则读回来");
        eqStr(parsed.rules.get(0).group, "导入规则1", "分组读回来");
        eqStr(parsed.rules.get(0).act, "com.b.P", "页面读回来");
        check(!parsed.rules.get(0).allow, "判定读回来");
        eqInt(parsed.denyCallerPackages.size(), 1, "黑名单读回来");
    }

    /** 空规则表是合法的（有人只导名单），不该报错 */
    private static void emptyFile() {
        RuleFile.Parsed parsed = RuleFile.parse("{\"rules\":[]}");
        check(parsed.rules.isEmpty(), "空规则表合法");
        eqStr(RuleFile.warningOf(parsed), null, "空规则表没有提醒");
        Rules local = new Rules();
        RuleFile.ImportResult r = RuleFile.merge(local, parsed, "G");
        check(!r.changed(), "空文件不算有变化");
    }
}
