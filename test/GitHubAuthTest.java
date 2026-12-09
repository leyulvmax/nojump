import com.lyl.nojump.data.GitHubAuth;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 设备码授权里能纯逻辑验证的那几段：设备码解析、轮询状态映射、Issue 正文、错误码翻译。
 *
 * <p>不测网络也不测真机登录（那两步只能靠真机走一遍）：这里锁的是容易悄悄坏掉、
 * 坏了又很难看出来的地方 —— 状态名对不上 GitHub 就永远 pending、正文里少一个换行
 * 就会让仓库那边的正则取不到包。
 */
public final class GitHubAuthTest {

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
        testParseDevice();
        testParseToken();
        testIssueBody();
        testIssueError();
        System.out.println("GitHubAuthTest: PASS " + pass + " / FAIL " + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    // ---------------- 设备码 ----------------

    private static void testParseDevice() {
        String json = "{\"device_code\":\"3584d835\",\"user_code\":\"WDJB-MJHT\","
                + "\"verification_uri\":\"https://github.com/login/device\","
                + "\"expires_in\":900,\"interval\":5}";
        GitHubAuth.Device d = GitHubAuth.parseDevice(json);
        eq("device_code 取到", "3584d835", d.deviceCode);
        eq("user_code 取到", "WDJB-MJHT", d.userCode);
        eq("interval 取到", "5", String.valueOf(d.interval));
        eq("expires_in 取到", "900", String.valueOf(d.expiresIn));
        eq("verification_uri 取到", "https://github.com/login/device", d.verifyUri);

        // GitHub 不保证这个字段，缺了要能退回默认授权页
        GitHubAuth.Device noUri = GitHubAuth.parseDevice(
                "{\"device_code\":\"x\",\"user_code\":\"AAAA-BBBB\"}");
        eq("缺 verification_uri 用默认页", GitHubAuth.VERIFY_PAGE, noUri.verifyUri);
        eq("缺 interval 用 5", "5", String.valueOf(noUri.interval));
        eq("缺 expires_in 用 900", "900", String.valueOf(noUri.expiresIn));

        // interval 给 0 会让轮询变成死循环打接口，必须抬到 5
        GitHubAuth.Device zero = GitHubAuth.parseDevice(
                "{\"device_code\":\"x\",\"user_code\":\"A\",\"interval\":0}");
        eq("interval=0 抬到 5", "5", String.valueOf(zero.interval));

        GitHubAuth.Device bad = GitHubAuth.parseDevice("<html>404</html>");
        eq("非 JSON 时没有设备码", "", bad.deviceCode);
        check("非 JSON 时 start() 会抛（deviceCode 为空即为判据）", bad.deviceCode.isEmpty());

        GitHubAuth.Device disabled = GitHubAuth.parseDevice(
                "{\"error\":\"device_flow_disabled\",\"error_description\":\"Device flow is disabled\"}");
        check("device_flow_disabled 也算失败", disabled.deviceCode.isEmpty());
    }

    // ---------------- 轮询 ----------------

    private static void testParseToken() {
        GitHubAuth.Poll ok = GitHubAuth.parseToken(
                "{\"access_token\":\"gho_16C7\",\"token_type\":\"bearer\",\"scope\":\"public_repo\"}");
        eq("拿到 token 的状态", GitHubAuth.OK, ok.status);
        eq("token 取到", "gho_16C7", ok.token);

        // 关键：这几个状态名必须和 GitHub 一模一样，写错一个就永远卡在等待
        eq("待授权", GitHubAuth.PENDING, GitHubAuth.parseToken(
                "{\"error\":\"authorization_pending\"}").status);
        eq("被要求慢一点", GitHubAuth.SLOW_DOWN, GitHubAuth.parseToken(
                "{\"error\":\"slow_down\",\"interval\":10}").status);
        eq("码过期", GitHubAuth.EXPIRED, GitHubAuth.parseToken(
                "{\"error\":\"expired_token\"}").status);
        eq("用户拒绝", GitHubAuth.DENIED, GitHubAuth.parseToken(
                "{\"error\":\"access_denied\"}").status);

        GitHubAuth.Poll pending = GitHubAuth.parseToken(
                "{\"error\":\"authorization_pending\",\"error_description\":\"Pending\"}");
        check("pending 不该带 token", pending.token.isEmpty());
        eq("error_description 带出来", "Pending", pending.error);

        eq("空对象算未知", "unknown", GitHubAuth.parseToken("{}").status);
        eq("非 JSON 算未知", "unknown", GitHubAuth.parseToken("oops").status);

        // 有 token 但格式怪：只有 access_token 也算成功
        eq("只有 access_token", GitHubAuth.OK, GitHubAuth.parseToken(
                "{\"access_token\":\"x\"}").status);
    }

    // ---------------- Issue 正文 ----------------

    private static void testIssueBody() {
        String pack = "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,"
                + "\"name\":\"波点广告拦截\",\"rules\":[]}";
        String body = GitHubAuth.issueBody(pack, "波点音乐", 2);
        // 仓库 Action 认的就是这一行：标签只有 push 权限能打，靠标签触发的话
        // 陌生人提交时 Action 根本不启动，所以标记必须在正文里、且排在最前。
        check("首行是给 Action 认的标记", body.startsWith(GitHubAuth.MARKER));
        check("标记是 HTML 注释（渲染后看不见）", GitHubAuth.MARKER.startsWith("<!--")
                && GitHubAuth.MARKER.endsWith("-->"));
        check("带条数", body.contains("- 条数：2"));
        check("带作用应用", body.contains("- 作用于：波点音乐"));
        check("正文以代码块收尾", body.trim().endsWith("```"));
        check("包在 json 代码块里", body.contains("```json\n" + pack + "\n```"));

        // 仓库那边取的是「最后一个」代码块：包必须是最后一个，后面不能再有围栏
        Pattern p = Pattern.compile("```(?:json)?\\s*\\n(.*?)\\n```", Pattern.DOTALL);
        Matcher m = p.matcher(body);
        String last = null;
        while (m.find()) {
            last = m.group(1);
        }
        eq("最后一个代码块就是包本体", pack, last);

        String noApps = GitHubAuth.issueBody(pack, "", 1);
        check("没应用名就不写这一行", !noApps.contains("作用于"));

        // 上限要低于 GitHub 的 65536，也不能低到正常包都放不下
        check("正文上限合理（1000 < MAX_BODY < 65536）",
                GitHubAuth.MAX_BODY > 1000 && GitHubAuth.MAX_BODY < 65536);
    }

    // ---------------- 错误码 ----------------

    private static void testIssueError() {
        check("401 提示重新登录", GitHubAuth.issueError(401, "").contains("重新登录"));
        check("403 提示频率限制", GitHubAuth.issueError(403, "").contains("频率"));
        check("404 提示仓库不可见", GitHubAuth.issueError(404, "").contains("仓库"));
        String e422 = GitHubAuth.issueError(422, "{\"message\":\"Validation Failed\"}");
        check("422 带出 message", e422.contains("Validation Failed"));
        check("422 提示正文太长", e422.contains("太长"));
        String unknown = GitHubAuth.issueError(500, "");
        check("其它码带状态码", unknown.contains("500"));
        // 错误体是 HTML（代理/网关）时不能把整页糊进结果区
        String html = GitHubAuth.issueError(502, "<html><body>" + repeat("x", 400) + "</body></html>");
        check("非 JSON 错误体不会崩", html.contains("502"));
    }

    private static String repeat(String s, int n) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n; i++) {
            sb.append(s);
        }
        return sb.toString();
    }
}
