import com.lyl.nojump.data.PackStats;
import com.lyl.nojump.data.RulesRemote;

/**
 * 赞 / 安装数（stats.json）的解析与合并。
 *
 * <p>不测投票（那要真实 HTTP + token），也不测本地 SharedPreferences（JVM 下没有）。
 * 这里锁的是三件「错了不会报错、只会显示成 0」的事：
 * 数字没贴到正确的包上、清单里没有的包被塞进来、字段缺失把整份清单弄崩。
 */
public final class PackStatsTest {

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

    private static RulesRemote.Index index(String... ids) {
        RulesRemote.Index idx = new RulesRemote.Index();
        for (String id : ids) {
            RulesRemote.Entry e = new RulesRemote.Entry();
            e.id = id;
            e.name = id;
            e.file = "packs/" + id + ".json";
            e.count = 1;
            idx.packs.add(e);
        }
        return idx;
    }

    public static void main(String[] args) throws Exception {
        // 正常：三个包，只有两个有卡
        RulesRemote.Index idx = index("a", "b", "c");
        PackStats.merge(idx, "{\"schema\":1,\"packs\":{"
                + "\"a\":{\"likes\":5,\"installs\":9,\"issue\":11},"
                + "\"b\":{\"likes\":0,\"installs\":3},"
                + "\"gone\":{\"likes\":99,\"installs\":99,\"issue\":7}}}");
        eq("a 赞", "5", String.valueOf(idx.packs.get(0).likes));
        eq("a 装", "9", String.valueOf(idx.packs.get(0).installs));
        eq("a 卡号", "11", String.valueOf(idx.packs.get(0).issue));
        eq("b 赞 0", "0", String.valueOf(idx.packs.get(1).likes));
        eq("b 装 3", "3", String.valueOf(idx.packs.get(1).installs));
        eq("b 没卡号就是 0（不能投票）", "0", String.valueOf(idx.packs.get(1).issue));
        eq("没有卡的包保持 0", "0", String.valueOf(idx.packs.get(2).likes));
        eq("清单里没有的包不参与", "0", String.valueOf(idx.packs.get(2).installs));

        // 负数 / 非数字：夹到 0，不能让列表显示「-3 赞」
        RulesRemote.Index neg = index("a");
        PackStats.merge(neg, "{\"packs\":{\"a\":{\"likes\":-3,\"installs\":\"七\",\"issue\":-1}}}");
        eq("负赞夹到 0", "0", String.valueOf(neg.packs.get(0).likes));
        eq("非数字按 0", "0", String.valueOf(neg.packs.get(0).installs));
        eq("负卡号夹到 0", "0", String.valueOf(neg.packs.get(0).issue));

        // 空/坏结构：不抛异常，也不改任何字段（列表照旧能用）
        RulesRemote.Index keep = index("a");
        keep.packs.get(0).likes = 4;
        PackStats.merge(keep, "{\"schema\":1}");
        eq("没有 packs 对象时不动", "4", String.valueOf(keep.packs.get(0).likes));
        PackStats.merge(keep, "");
        PackStats.merge(keep, (String) null);
        PackStats.merge(null, "{\"packs\":{}}");
        eq("空输入不炸也不改", "4", String.valueOf(keep.packs.get(0).likes));

        try {
            PackStats.merge(index("a"), "不是 JSON");
            check("坏 JSON 应该抛出来（由调用方忽略）", false);
        } catch (Exception expected) {
            check("坏 JSON 应该抛出来（由调用方忽略）", true);
        }

        System.out.println("PackStatsTest: " + pass + " 通过, " + fail + " 失败");
        if (fail > 0) {
            System.exit(1);
        }
    }
}
