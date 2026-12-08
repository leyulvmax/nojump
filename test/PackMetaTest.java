import com.lyl.nojump.data.PackMeta;

import org.json.JSONObject;

/**
 * PackMeta 的元数据校验测试（v15 §10.4，对应 T97 等）。
 */
public final class PackMetaTest {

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
        testParse();
        testUrl();

        System.out.println("PackMetaTest: PASS " + pass + " / FAIL " + fail);
        if (fail != 0) {
            System.exit(1);
        }
    }

    private static void testParse() {
        JSONObject ok = new JSONObject();
        try {
            ok.put("packId", "p1");
            ok.put("name", "广告拦截");
            ok.put("packVersion", 3);
            ok.put("updatedAt", "2026-12-08");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        PackMeta.Meta m = PackMeta.parse(ok);
        eq("最小合法元数据 packId", "p1", m.packId);
        eq("最小合法元数据 version", "3", String.valueOf(m.packVersion));

        eq("packId 非法", PackMeta.ERR_PACK_ID_FORMAT, codeOf(meta("Bad", "n", 1)));
        eq("name 空白", PackMeta.ERR_META_NAME, codeOf(meta("p1", "   ", 1)));
        eq("name 为空", PackMeta.ERR_META_NAME, codeOf(meta("p1", "", 1)));
        eq("name 65 字节", PackMeta.ERR_META_NAME, codeOf(meta("p1", rep('a', 65), 1)));
        eq("name 含控制字符", PackMeta.ERR_META_NAME, codeOf(meta("p1", "a\u0001b", 1)));
        eq("T97 packVersion=0", PackMeta.ERR_META_VERSION, codeOf(meta("p1", "n", 0)));
        eq("T97 packVersion=1000001", PackMeta.ERR_META_VERSION,
                codeOf(meta("p1", "n", 1000001)));
        eq("T97 packVersion=1.5", PackMeta.ERR_META_VERSION,
                codeOf(numMeta("p1", "n", 1.5)));
        eq("T97 packVersion=\"3\"", PackMeta.ERR_META_VERSION,
                codeOf(strMeta("p1", "n", "3")));
        eq("T97 packVersion=1 通过", null, codeOf(meta("p1", "n", 1)));
        eq("T97 packVersion=1000000 通过", null, codeOf(meta("p1", "n", 1000000)));

        JSONObject sha = meta("p1", "n", 1);
        put(sha, "sha256", "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
        eq("sha256 小写 64 位通过", null, codeOf(sha));
        JSONObject shaUpper = meta("p1", "n", 1);
        put(shaUpper, "sha256", "0123456789ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef");
        eq("sha256 含大写 -> ERR_META_SHA", PackMeta.ERR_META_SHA, codeOf(shaUpper));

        JSONObject badDate = meta("p1", "n", 1);
        put(badDate, "updatedAt", "2026-02-30");
        eq("updatedAt 不是真实日期", PackMeta.ERR_META_UPDATED, codeOf(badDate));

        JSONObject hint = meta("p1", "n", 1);
        put(hint, "appVerHint", rep('a', 33));
        eq("appVerHint 超过 32 字节 -> ERR_META_NAME", PackMeta.ERR_META_NAME, codeOf(hint));
    }

    private static void testUrl() {
        eq("https 正常", null, PackMeta.checkUrl("https://example.com/p.json", false));
        eq("http -> ERR_URL_SCHEME", PackMeta.ERR_URL_SCHEME,
                PackMeta.checkUrl("http://example.com/p.json", false));
        eq("重定向里的 http -> REDIRECT_SCHEME", "ERR_URL_REDIRECT_SCHEME",
                PackMeta.checkUrl("http://example.com/p.json", true));
        eq("userinfo -> ERR_URL_USERINFO", PackMeta.ERR_URL_USERINFO,
                PackMeta.checkUrl("https://user@example.com/p.json", false));
        eq("空 userinfo 也拒", PackMeta.ERR_URL_USERINFO,
                PackMeta.checkUrl("https://@example.com/p.json", false));
        eq("443 端口通过", null, PackMeta.checkUrl("https://example.com:443/p.json", false));
        eq("8080 端口 -> ERR_URL_PORT", PackMeta.ERR_URL_PORT,
                PackMeta.checkUrl("https://example.com:8080/p.json", false));
        eq("空端口 -> ERR_URL_PORT", PackMeta.ERR_URL_PORT,
                PackMeta.checkUrl("https://example.com:/p.json", false));
        eq("单标签域名 -> LABEL", PackMeta.ERR_URL_HOST_LABEL,
                PackMeta.checkUrl("https://localhost/p.json", false));
        eq("下划线 -> ERR_URL_HOST", PackMeta.ERR_URL_HOST,
                PackMeta.checkUrl("https://a_b.example.com/p.json", false));
        eq("双点 -> LABEL", PackMeta.ERR_URL_HOST_LABEL,
                PackMeta.checkUrl("https://a..b/p.json", false));
        // 反斜杠在 java.net.URI 的粗解析阶段就抛 URISyntaxException，
        // 所以按 §10.4.1 的步骤顺序落到 ERR_URL_SCHEME，而不是步骤 7 的 ERR_URL_HOST。
        // 两种码都表示"这一跳不可信"，但实现必须按步骤顺序给码，不能跳步。
        eq("反斜杠在粗解析阶段就被拒", PackMeta.ERR_URL_SCHEME,
                PackMeta.checkUrl("https://example.com\\@x/p.json", false));
        eq("方括号 IPv6（阶段 1 未实现，fail-closed）", PackMeta.ERR_URL_IP,
                PackMeta.checkUrl("https://[::1]/p.json", false));
        check("name 长度按 UTF-8 字节：21 个汉字=63B 通过",
                PackMeta.validName(rep('广', 21)));
        check("name 22 个汉字=66B 拒绝", !PackMeta.validName(rep('广', 22)));
    }

    // ---------------- 工具 ----------------

    private static JSONObject meta(String packId, String name, int version) {
        JSONObject o = new JSONObject();
        put(o, "packId", packId);
        put(o, "name", name);
        put(o, "packVersion", version);
        return o;
    }

    private static JSONObject numMeta(String packId, String name, double version) {
        JSONObject o = new JSONObject();
        put(o, "packId", packId);
        put(o, "name", name);
        put(o, "packVersion", version);
        return o;
    }

    private static JSONObject strMeta(String packId, String name, String version) {
        JSONObject o = new JSONObject();
        put(o, "packId", packId);
        put(o, "name", name);
        put(o, "packVersion", version);
        return o;
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String codeOf(JSONObject o) {
        try {
            PackMeta.parse(o);
            return null;
        } catch (PackMeta.PackMetaException e) {
            return e.code;
        }
    }

    private static String rep(char c, int n) {
        StringBuilder b = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            b.append(c);
        }
        return b.toString();
    }
}
