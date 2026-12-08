import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.PackStore;

import java.nio.charset.Charset;

/**
 * PackStore 的测试：DelProof 规范序列化（§5.11.6 的两组固定向量）、
 * packs.json 往返、D1-D4 删除判定。
 */
public final class PackStoreTest {

    private static int pass = 0;
    private static int fail = 0;
    private static final Charset UTF8 = Charset.forName("UTF-8");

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
        testVectors();
        testNegative();
        testJsonRoundTrip();
        testDeletable();

        System.out.println("PackStoreTest: PASS " + pass + " / FAIL " + fail);
        if (fail != 0) {
            System.exit(1);
        }
    }

    // ---------------- §5.11.6 的固定向量 ----------------

    private static void testVectors() {
        PackStore.Proof v1 = new PackStore.Proof("bodian-ads", 17, "uninstall",
                "2026-12-08T13:00:00Z", "com.example.a", "com.example.b", "*",
                "com.example.c.MainActivity", false, "pkg:bodian-ads", null);
        String c1 = PackStore.proofCanonical(v1);
        String expect1 =
                "NoJump-DelProof-v1\n"
                        + "packId:10:bodian-ads\n"
                        + "seq:2:17\n"
                        + "by:9:uninstall\n"
                        + "at:20:2026-12-08T13:00:00Z\n"
                        + "key.src:13:com.example.a\n"
                        + "key.dst:13:com.example.b\n"
                        + "key.host:1:*\n"
                        + "key.act:26:com.example.c.MainActivity\n"
                        + "allow:5:false\n"
                        + "group:14:pkg:bodian-ads\n";
        eq("V1 规范文本逐字相等", expect1, c1);
        eq("V1 字节数 230", "230", String.valueOf(c1.getBytes(UTF8).length));
        eq("V1 digest", "b54ea7df78ec596f4d5f01f2dc3b01914b2d38116cce704b79720dee96a8be03",
                PackStore.proofDigest(v1));

        PackStore.Proof v2 = new PackStore.Proof("p1", 1, "update",
                "2026-01-02T03:04:05Z", "com.a:x", "", null,
                "活动页.Activity", true, "pkg:p1", null);
        String c2 = PackStore.proofCanonical(v2);
        eq("V2 字节数 178", "178", String.valueOf(c2.getBytes(UTF8).length));
        eq("V2 digest", "958155094ba3a968709a8b6147a546260f6836402828c013b6391dcd03777921",
                PackStore.proofDigest(v2));
        check("V2 空串与 null 可区分（0 vs -1）",
                c2.contains("key.dst:0:\n") && c2.contains("key.host:-1:\n"));
        check("V2 冒号不产生歧义", c2.contains("key.src:7:com.a:x\n"));
        check("V2 中文按 3 字节计", c2.contains("key.act:18:活动页.Activity\n"));

        // 按字节 + 长度前缀反解析，必须能原样取回
        PackStore.Proof back = PackStore.proofParse(c1);
        eq("V1 反解析 packId", "bodian-ads", back.packId);
        eq("V1 反解析 seq", "17", String.valueOf(back.seq));
        eq("V1 反解析 key.act", "com.example.c.MainActivity", back.act);
        check("V1 反解析 allow", !back.allow);
        eq("V1 反解析后再序列化逐字相等", c1, PackStore.proofCanonical(back));

        PackStore.Proof back2 = PackStore.proofParse(c2);
        check("V2 反解析 dst 是空串（不是 null）", "".equals(back2.dst));
        check("V2 反解析 host 是 null", back2.host == null);
        eq("V2 反解析后再序列化逐字相等", c2, PackStore.proofCanonical(back2));
    }

    // ---------------- 负向向量 ----------------

    private static void testNegative() {
        Rules.Rule r = new Rules.Rule("com.example.a", "com.example.b", "*",
                "com.example.c.MainActivity", false);
        r.group = "pkg:bodian-ads";

        PackStore.Proof ok = PackStore.proofMake("bodian-ads", 17, "uninstall",
                "2026-12-08T13:00:00Z", r);
        check("proofMake 产出 64 位小写 hex", ok.digest.matches("^[0-9a-f]{64}$"));
        check("S1 正常证明通过", PackStore.proofVerify(ok, r, 17, "bodian-ads"));
        check("S1 seq 不符则失败", !PackStore.proofVerify(ok, r, 18, "bodian-ads"));
        check("S1 packId 不符则失败", !PackStore.proofVerify(ok, r, 17, "other-pack"));
        check("S1 act 被改则失败", !PackStore.proofVerify(ok,
                new Rules.Rule("com.example.a", "com.example.b", "*",
                        "com.example.c.OtherActivity", false), 17, "bodian-ads"));

        // 篡改任一字段后 digest 必须变（否则"改一位"检不出来）
        PackStore.Proof tampered = new PackStore.Proof(ok.packId, ok.seq, ok.by, ok.at,
                ok.src, ok.dst, ok.host, "com.example.c.OtherActivity", ok.allow, ok.group,
                ok.digest);
        check("篡改 act 后 digest 不一致", !ok.digest.equals(PackStore.proofDigest(tampered)));

        // at 格式非法必须拒绝
        boolean threw = false;
        try {
            PackStore.proofMake("bodian-ads", 17, "uninstall",
                    "2026-12-08T13:00:00.000Z", r);
        } catch (IllegalArgumentException e) {
            threw = true;
        }
        check("at 带毫秒必须拒绝", threw);

        // 值里含 LF 时，按行 split 会错位；按长度前缀读必须正确
        Rules.Rule withLf = new Rules.Rule("com.example.a", "com.example.b", "*",
                "com.example.c.MainActivity", false);
        withLf.group = "pkg:a\nb";
        PackStore.Proof lf = PackStore.proofMake("bodian-ads", 2, "update",
                "2026-12-08T13:00:00Z", withLf);
        PackStore.Proof lfBack = PackStore.proofParse(PackStore.proofCanonical(lf));
        eq("T165(c) group 含 LF 能原样取回", "pkg:a\nb", lfBack.group);
        check("T165(c) 含 LF 的 proof 仍自洽",
                lf.digest.equals(PackStore.proofDigest(lfBack)));
    }

    // ---------------- packs.json 往返 ----------------

    private static void testJsonRoundTrip() {
        PackStore.Store store = new PackStore.Store();
        PackStore.Pack p = new PackStore.Pack("bodian-ads", "pkg:bodian-ads", "广告拦截",
                3, "2026-12-08T13:00:00Z", 17);
        p.rules.add(new PackStore.Record("com.a", "com.b", "*", "com.b.A", false));
        p.detached.add(new PackStore.Detached(
                new PackStore.Record("com.a", "com.c", "*", "com.c.A", true),
                "2026-12-08T13:01:00Z", PackStore.WHY_C1_ALLOW));
        store.packs.add(p);

        String json = PackStore.toJson(store);
        PackStore.Store back = PackStore.fromJson(json);
        eq("packs 往返条数", "1", String.valueOf(back.packs.size()));
        PackStore.Pack bp = back.find("bodian-ads");
        check("往返后能按 packId 找到", bp != null);
        eq("往返 name", "广告拦截", bp.name);
        eq("往返 packVersion", "3", String.valueOf(bp.packVersion));
        eq("往返 installSeq", "17", String.valueOf(bp.installSeq));
        eq("往返 owned 条数", "1", String.valueOf(bp.rules.size()));
        eq("往返 detached 条数", "1", String.valueOf(bp.detached.size()));
        eq("往返 detached why", PackStore.WHY_C1_ALLOW, bp.detached.get(0).why);
        eq("往返 detached 保留 allow", "true", String.valueOf(bp.detached.get(0).record.allow));

        // 空文本 = 没有包（不是错误）
        eq("空 packs.json 视为空", "0",
                String.valueOf(PackStore.fromJson("").packs.size()));

        // 损坏的 packs.json 必须报 ERR_IO_META
        boolean threw = false;
        try {
            PackStore.fromJson("{not json");
        } catch (IllegalStateException e) {
            threw = e.getMessage() != null && e.getMessage().startsWith(PackStore.ERR_IO_META);
        }
        check("损坏的 packs.json -> ERR_IO_META", threw);
    }

    // ---------------- D1-D4 ----------------

    private static void testDeletable() {
        Rules mirror = new Rules();
        Rules.Rule r = new Rules.Rule("com.a", "com.b", "*", "com.b.A", false);
        r.group = "pkg:p1";
        mirror.rules.add(r);

        PackStore.Record rec = new PackStore.Record(r);
        check("D1-D4 全满足 -> 可删",
                PackStore.deletable(rec, mirror, "pkg:p1"));

        r.group = "我的组";
        check("用户改了 group -> 不可删",
                !PackStore.deletable(rec, mirror, "pkg:p1"));

        r.group = "pkg:p1";
        r.allow = true;
        check("用户改了 allow -> 不可删",
                !PackStore.deletable(rec, mirror, "pkg:p1"));

        Rules empty = new Rules();
        check("镜像里没有这条 -> 不可删",
                !PackStore.deletable(rec, empty, "pkg:p1"));
    }
}
