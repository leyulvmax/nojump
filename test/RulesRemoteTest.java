import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.PackSpec;
import com.lyl.nojump.data.RulesRemote;

import java.util.ArrayList;
import java.util.List;

/**
 * 在线规则中心的纯逻辑：清单解析、路径拼接、打包（含"哪些规则进不了包"）。
 *
 * <p>不测网络，也不测 base64（那两样依赖 android.util.Base64 与真实 HTTP，
 * 属于只能真机验的部分）。这里锁的是最容易悄悄坏掉的地方：
 * 清单字段拿错、包 id 生成出非法路径、把一条非法规则塞进包导致整包被拒。
 */
public final class RulesRemoteTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(String name, String expected, String actual) {
        check(name + "（期望 " + expected + "，实际 " + actual + "）",
                expected == null ? actual == null : expected.equals(actual));
    }

    public static void main(String[] args) {
        testParseIndex();
        testParseIndexBroken();
        testAppsAndSearch();
        testJoinPath();
        testSlug();
        testToday();
        testGroupBySrc();
        testBuildPackFilters();
        testBuildPackJsonParses();
        testRanking();
        testRepoFiles();

        System.out.println("PASS " + pass + " / FAIL " + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    // ---------------- 清单 ----------------

    private static void testParseIndex() {
        String json = "{\"schema\":1,\"packs\":["
                + "{\"id\":\"a\",\"name\":\"甲\",\"file\":\"packs/a.json\",\"version\":3,\"count\":7,"
                + "\"updatedAt\":\"2026-12-08\",\"desc\":\"说明\","
                + "\"apps\":[\"com.douyin\",\"com.kugou\"]},"
                + "{\"id\":\"b\",\"file\":\"packs/b.json\"}]}";
        try {
            RulesRemote.Index idx = RulesRemote.parseIndex(json);
            eq("清单条数", "2", String.valueOf(idx.packs.size()));
            RulesRemote.Entry a = idx.find("a");
            check("按 id 能找回来", a != null);
            eq("name 取到", "甲", a.name);
            eq("file 取到", "packs/a.json", a.file);
            eq("version 取到", "3", String.valueOf(a.version));
            eq("count 取到", "7", String.valueOf(a.count));
            eq("apps 条数", "2", String.valueOf(a.apps.size()));
            eq("apps 第一个", "com.douyin", a.apps.get(0));
            eq("apps 第二个", "com.kugou", a.apps.get(1));
            check("副标题含条数与日期", a.subtitle().contains("7 条") && a.subtitle().contains("12/08"));
            RulesRemote.Entry b = idx.find("b");
            check("缺省字段有兜底", b != null && b.version == 1 && b.name.isEmpty());
            check("旧清单没有 apps 时是空列表（不报错）", b.apps.isEmpty());
        } catch (Throwable th) {
            check("正常清单不该抛：" + th, false);
        }
    }

    private static void testParseIndexBroken() {
        boolean threw = false;
        try {
            RulesRemote.parseIndex("{\"schema\":1}");
        } catch (RulesRemote.RemoteException e) {
            threw = true;
        }
        check("没有 packs 数组 -> 抛（不能拿半份清单误导用户）", threw);

        threw = false;
        try {
            RulesRemote.parseIndex("不是 JSON");
        } catch (RulesRemote.RemoteException e) {
            threw = true;
        }
        check("不是 JSON -> 抛", threw);

        try {
            RulesRemote.Index idx = RulesRemote.parseIndex("{\"packs\":["
                    + "{\"name\":\"缺 id\"},{\"id\":\"x\",\"file\":\"packs/x.json\"},"
                    + "{\"id\":\"x\",\"file\":\"packs/x2.json\"}]}");
            eq("缺 id/file 的条目跳过、同 id 只留一个", "1", String.valueOf(idx.packs.size()));
            eq("同 id 保留先出现的", "packs/x.json", idx.find("x").file);
        } catch (Throwable th) {
            check("单条坏不该整体失败：" + th, false);
        }
    }

    // ---------------- 作用于哪些应用 / 搜索 ----------------

    /**
     * 列表上的两件事：说清「管哪个 App」、能搜。
     *
     * <p>apps 必须走清单而不是下载后现算：列表要在不拉包的情况下显示应用，
     * 否则每开一次页面就得下载几十个包。
     */
    private static void testAppsAndSearch() {
        List<Rules.Rule> pool = new ArrayList<Rules.Rule>();
        pool.add(rule("com.a", "com.x", "com.x.A1", false));
        pool.add(rule("com.b", "com.y", "com.y.B1", false));
        pool.add(rule("com.a", "com.z", "com.z.C1", false));   // 与第一条同应用
        pool.add(rule("", "com.q", "com.q.Q1", false));        // src 空：不进 apps
        List<String> apps = RulesRemote.appsOf(pool);
        eq("apps 去重后两个", "2", String.valueOf(apps.size()));
        eq("apps 保序：第一个", "com.a", apps.get(0));
        eq("apps 保序：第二个", "com.b", apps.get(1));

        RulesRemote.Built built = RulesRemote.buildPack("测试", "我", "2026-12-08", pool);
        eq("打包结果也带 apps", "2", String.valueOf(built.apps.size()));
        eq("打包结果的 apps 与规则一致", "com.b", built.apps.get(1));

        RulesRemote.Entry e = new RulesRemote.Entry();
        e.id = "bodian-ads";
        e.name = "波点广告拦截";
        e.file = "packs/bodian-ads.json";
        e.desc = "拦掉激励视频";
        e.apps.add("cn.wenyu.bodian");
        check("按应用包名能搜", RulesRemote.matches(e, "wenyu"));
        check("按包 id 能搜", RulesRemote.matches(e, "bodian"));
        check("按说明能搜", RulesRemote.matches(e, "激励"));
        check("大小写不敏感", RulesRemote.matches(e, "BODIAN"));
        check("空词等于不筛选", RulesRemote.matches(e, "   "));
        check("不沾边就是 false", !RulesRemote.matches(e, "抖音"));
        check("null 查询词不炸", RulesRemote.matches(e, null));

        RulesRemote.Index idx = new RulesRemote.Index();
        idx.packs.add(e);
        String json = RulesRemote.toJson(idx);
        try {
            RulesRemote.Index back = RulesRemote.parseIndex(json);
            eq("apps 写出去还能读回来：条数", "1", String.valueOf(back.packs.get(0).apps.size()));
            eq("apps 写出去还能读回来：值", "cn.wenyu.bodian", back.packs.get(0).apps.get(0));
        } catch (Throwable th) {
            check("apps 往返不该抛：" + th, false);
        }
    }

    // ---------------- 路径 / id ----------------

    private static void testJoinPath() {
        eq("base 带斜杠", "https://a/b/index.json",
                RulesRemote.joinPath("https://a/b/", "index.json"));
        eq("base 不带斜杠", "https://a/b/index.json",
                RulesRemote.joinPath("https://a/b", "index.json"));
    }

    private static void testSlug() {
        eq("中文名给短哈希", "pack-" + Integer.toHexString("波点广告拦截".hashCode()),
                RulesRemote.slug("波点广告拦截"));
        eq("英文名转小写加连字符", "bodian-ads", RulesRemote.slug("Bodian Ads"));
        check("空名有兜底", RulesRemote.slug("").length() > 0);
        check("null 有兜底", RulesRemote.slug(null).equals("pack"));
        String s = RulesRemote.slug("广告 拦截 Ad Block 2026 版");
        check("id 只含 [a-z0-9-_]（仓库路径安全）：" + s, s.matches("[a-z0-9_-]+"));
        check("id 不超长：" + s, s.length() <= 40);
    }

    private static void testToday() {
        check("today() 是 yyyy-MM-dd：" + RulesRemote.today(),
                RulesRemote.today().matches("\\d{4}-\\d{2}-\\d{2}"));
    }

    // ---------------- 上传前挑规则 ----------------

    /**
     * 分组是"挑着发"的基础：组错了等于让人选错范围。
     */
    private static void testGroupBySrc() {
        List<Rules.Rule> pool = new ArrayList<Rules.Rule>();
        pool.add(rule("com.a", "com.x", "com.x.A1", false));
        pool.add(rule("com.b", "com.y", "com.y.B1", false));
        pool.add(rule("com.a", "com.x", "com.x.A2", false));   // 与第一条同组
        pool.add(rule("com.b", "com.y", "*", false));          // 整应用：能看见，但发不了
        pool.add(rule("com.b", "com.z", "com.z.B1", true));    // 放行：也发不了
        Rules.Rule noSrc = rule("", "com.q", "com.q.Q1", false);
        pool.add(noSrc);

        List<RulesRemote.SrcGroup> gs = RulesRemote.groupBySrc(pool);
        eq("分了几组", "3", String.valueOf(gs.size()));
        eq("顺序按首次出现：第一组", "com.a", gs.get(0).pkg);
        eq("同一应用聚到一起", "2", String.valueOf(gs.get(0).size()));
        eq("整组都能发", "2", String.valueOf(gs.get(0).usable));
        eq("跳向的目标数不重复计算", "1", String.valueOf(gs.get(0).targets));

        eq("第二组", "com.b", gs.get(1).pkg);
        eq("三条归一组", "3", String.valueOf(gs.get(1).size()));
        eq("其中 2 条能进包（整应用被挡，放行从 2.2.6 起合法）", "2",
                String.valueOf(gs.get(1).usable));
        eq("两个不同目标", "2", String.valueOf(gs.get(1).targets));

        eq("src 为空的单列一组", RulesRemote.PKG_UNKNOWN, gs.get(2).pkg);

        eq("空输入不炸", "0",
                String.valueOf(RulesRemote.groupBySrc(new ArrayList<Rules.Rule>()).size()));
        eq("null 不炸", "0", String.valueOf(RulesRemote.groupBySrc(null).size()));

        // 只发"选中的组"时，条数应当就是该组的全部规则
        List<Rules.Rule> onlyB = new ArrayList<Rules.Rule>();
        onlyB.addAll(gs.get(1).rules);
        eq("选中一组打包时只看这一组", "3", String.valueOf(onlyB.size()));
        RulesRemote.Built built = RulesRemote.buildPack("只有 b", "我", "2026-12-08", onlyB);
        eq("b 组里能发的有 2 条（拦截 + 放行）", "2", String.valueOf(built.accepted.size()));
        check("被挡的 1 条有原因", built.skipped.size() == 1);
    }

    // ---------------- 打包 ----------------

    private static void testBuildPackFilters() {
        List<Rules.Rule> pool = new ArrayList<Rules.Rule>();
        pool.add(rule("com.a", "com.b", "com.b.Main", false));           // 合法
        pool.add(rule("com.a", "com.b", "*", false));                    // 整应用：拒
        pool.add(rule("com.a", "com.b", "MainActivity", false));         // 简名：拒
        pool.add(rule("com.a", "com.b", "com.b.*", false));              // 整段通配：收
        pool.add(rule("com.a", "com.b", "com.b.Pay*", false));           // 半截通配：拒
        pool.add(rule("com.a", "com.b", "com.b.Allow", true));           // 放行：2.2.6 起收
        Rules.Rule host = rule("com.a", "com.b", "com.b.X", false);
        host.host = "b.com";                                            // 按域名过滤：拒
        pool.add(host);

        RulesRemote.Built built = RulesRemote.buildPack("测试包", "我", "2026-12-08", pool);
        eq("进包条数", "3", String.valueOf(built.accepted.size()));
        eq("跳过条数", "4", String.valueOf(built.skipped.size()));
        check("跳过原因里能看到「整应用」", joined(built.skipped).contains("整应用"));
        check("跳过原因里能看到「缺包名」", joined(built.skipped).contains("缺包名"));
        check("跳过原因里能看到「域名」", joined(built.skipped).contains("域名"));
        check("跳过原因里能看到「通配」", joined(built.skipped).contains("通配"));
        check("跳过原因里能看到「通配」", joined(built.skipped).contains("通配"));
        check("包正文非空", built.json.length() > 0);
    }

    private static void testBuildPackJsonParses() {
        List<Rules.Rule> pool = new ArrayList<Rules.Rule>();
        pool.add(rule("com.a", "com.b", "com.b.Main", false));
        pool.add(rule("com.c", "com.d", "com.d.PayActivity", false));
        pool.add(rule("com.e", "com.f", "com.f.Pay", true));   // 放行也要能原样往返
        RulesRemote.Built built = RulesRemote.buildPack("测试包", "我", "2026-12-08", pool);
        try {
            PackSpec.Parsed p = PackSpec.parseStrict(built.json);
            eq("打出来的包能被严格解析器原样接受", "3", String.valueOf(p.accepted.size()));
            eq("没有条目被拒", "0", String.valueOf(p.rejected.size()));
            eq("allow 照抄原值（前两条拦截）", "false",
                    String.valueOf(p.accepted.get(1).allow));
            eq("放行条原样进包", "true", String.valueOf(p.accepted.get(2).allow));
            eq("往返后放行条数不变", "1", String.valueOf(p.allowCount()));
        } catch (PackSpec.PackException pe) {
            check("打出来的包必须能装回来：" + pe.code, false);
        }

        RulesRemote.Built none = RulesRemote.buildPack("空", "我", "2026-12-08",
                new ArrayList<Rules.Rule>());
        eq("空池子打不出包", "", none.json);
    }

    // ---------------- 仓库里真放着的文件 ----------------

    private static void testRepoFiles() {
        String idx = readFile("rules/index.json");
        if (idx == null) {
            System.out.println("SKIP 仓库里没有 rules/index.json（不在项目根目录跑？）");
            return;
        }
        try {
            RulesRemote.Index index = RulesRemote.parseIndex(idx);
            check("仓库清单能解析、至少一个包", index.packs.size() >= 1);
            for (int i = 0; i < index.packs.size(); i++) {
                RulesRemote.Entry e = index.packs.get(i);
                String pack = readFile("rules/" + e.file);
                check("清单里的文件真的存在：" + e.file, pack != null);
                if (pack == null) {
                    continue;
                }
                try {
                    PackSpec.Parsed p = PackSpec.parseStrict(pack);
                    check("包 " + e.id + " 的条数与清单一致（清单 " + e.count + "，实际 "
                            + p.accepted.size() + "）", p.accepted.size() == e.count);
                    if (!e.apps.isEmpty()) {
                        check("清单的 apps 与包里的 src 对得上：" + e.id,
                                RulesRemote.appsOf(p.accepted).equals(e.apps));
                    }
                } catch (PackSpec.PackException pe) {
                    check("包 " + e.id + " 必须能被严格解析：" + pe.code, false);
                }
            }
        } catch (Throwable th) {
            check("仓库清单解析失败：" + th, false);
        }
    }

    // ---------------- 工具 ----------------

    private static Rules.Rule rule(String src, String dst, String act, boolean allow) {
        return new Rules.Rule(src, dst, "*", act, allow);
    }

    private static String joined(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            sb.append(list.get(i)).append("；");
        }
        return sb.toString();
    }

    // ---------------- 榜单顺序 ----------------

    private static RulesRemote.Entry pack(String id, int likes, int installs, String updatedAt) {
        RulesRemote.Entry e = new RulesRemote.Entry();
        e.id = id;
        e.name = id;
        e.likes = likes;
        e.installs = installs;
        e.updatedAt = updatedAt;
        return e;
    }

    private static String ids(List<RulesRemote.Entry> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
                sb.append(",");
            }
            sb.append(list.get(i).id);
        }
        return sb.toString();
    }

    /**
     * 顺序是「最难靠肉眼发现」的那类 bug：两个包都 0 赞时，怎么排看着都正常。
     * 所以三条规则和"稳定性"都钉死在这里。
     */
    private static void testRanking() {
        List<RulesRemote.Entry> src = new ArrayList<RulesRemote.Entry>();
        src.add(pack("a", 0, 0, "2026-12-09"));
        src.add(pack("b", 5, 0, "2026-12-01"));
        src.add(pack("c", 2, 9, "2026-12-09"));
        src.add(pack("d", 5, 3, "2026-12-02"));
        src.add(pack("e", 5, 3, "2026-12-08"));
        src.add(pack("f", 0, 0, "2026-12-09"));

        List<RulesRemote.Entry> got = RulesRemote.ranked(src);
        eq("赞多的在前 → 装了多的 → 更新的 → 全相同保持原顺序",
                "e,d,b,c,a,f", ids(got));
        eq("原清单顺序不被改动", "a,b,c,d,e,f", ids(src));
        check("一条不多一条不少", got.size() == src.size());
        check("空清单不炸", RulesRemote.ranked(new ArrayList<RulesRemote.Entry>()).isEmpty());
        check("null 不炸", RulesRemote.ranked(null).isEmpty());
    }

    private static String readFile(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.isFile()) {
                return null;
            }
            byte[] buf = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            try {
                int off = 0;
                while (off < buf.length) {
                    int n = in.read(buf, off, buf.length - off);
                    if (n <= 0) {
                        break;
                    }
                    off += n;
                }
            } finally {
                in.close();
            }
            return new String(buf, "UTF-8");
        } catch (Throwable th) {
            return null;
        }
    }
}
