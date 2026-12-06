package com.lyl.nojump.core;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/**
 * 熔断与恢复的回归测试。
 *
 * 用临时目录代替 /data/system/appjump（CircuitBreaker.useDirForTest），
 * 所以能真的走一遍「文件残留 → 计数 → 禁用 → 恢复」的完整状态机，
 * 而不是只验证方法被调用。
 *
 * 覆盖的是这次改动最容易出错的地方：
 *  - 熔断后 shouldLoad() 仍然不写文件（否则每次开机都重算，用户的手动恢复会被立刻推翻）；
 *  - 装上新版本自动解禁，但同一版本不会无限给机会；
 *  - markBootOk 之后计数确实归零，否则一次历史崩溃会一直挂在 bad 上。
 */
public final class CircuitBreakerTest {

    private static int passed = 0;
    private static int failed = 0;
    private static File dir;

    public static void main(String[] args) throws Exception {
        dir = new File(System.getProperty("java.io.tmpdir"), "nojump-cbtest-" + System.nanoTime());
        dir.mkdirs();
        CircuitBreaker.useDirForTest(dir.getAbsolutePath());

        // ① 干净启动：可以装，落 loading，bad=0
        eq(CircuitBreaker.shouldLoad(), true, "干净启动允许装配");
        eq(loading(), true, "装配期留下 loading 标记");
        eq(CircuitBreaker.badCount(), 0, "首次 bad=0");
        eq(readBoot().optInt("bad", -1), 0, "boot.json 里 bad=0");

        // ② 模拟「装配中途崩了」：不调 markBootOk，直接重来
        eq(CircuitBreaker.shouldLoad(), true, "第一次中断后仍允许重试");
        eq(CircuitBreaker.badCount(), 1, "中断一次 bad=1");
        eq(CircuitBreaker.shouldLoad(), true, "第二次中断后仍允许重试");
        eq(CircuitBreaker.badCount(), 2, "中断两次 bad=2");

        // ③ 第三次中断 → 熔断
        eq(CircuitBreaker.shouldLoad(), false, "连续三次中断触发熔断");
        eq(CircuitBreaker.isDisabled(), true, "熔断状态可读");
        eq(CircuitBreaker.badCount(), 3, "熔断时 bad=3");
        yes(CircuitBreaker.reason().length() > 0, "熔断有原因：" + CircuitBreaker.reason());
        eq(new File(dir, "disable").exists(), true, "落下 disable 文件");
        eq(loading(), false, "熔断时清掉 loading（用户手动恢复后是干净状态）");

        // ④ 熔断状态下再启动：原样拒绝，且不再改动任何文件
        long bootLen = new File(dir, "boot.json").length();
        long bootTs = new File(dir, "boot.json").lastModified();
        eq(CircuitBreaker.shouldLoad(), false, "熔断后保持拒绝");
        eq(loading(), false, "熔断后不能再落 loading");
        eq(readBoot().optInt("bad", -1), 3, "熔断后 bad 不被重算");
        eq(new File(dir, "boot.json").length(), bootLen, "熔断后 boot.json 长度不变");
        eq(new File(dir, "boot.json").lastModified(), bootTs, "熔断后 boot.json 不被重写");

        // ⑤ markBootOk：计数归零、loading 清掉
        CircuitBreaker.markBootOk();
        eq(CircuitBreaker.badCount(), 0, "装配成功后 bad 归零");
        eq(loading(), false, "装配成功后 loading 被删除");
        eq(readBoot().optInt("bad", -1), 0, "boot.json 里 bad 归零");

        // ⑥ 同一版本、disable 仍在：不解禁
        CircuitBreaker.useDirForTest(dir.getAbsolutePath());
        touch("disable");
        writeBoot(3, 3, HookStatus.VER);
        eq(CircuitBreaker.shouldLoad(), false, "同版本的熔断标记不会被自动解除");
        eq(new File(dir, "disable").exists(), true, "disable 仍在");

        // ⑦ 换版本：自动解禁，bad 重新从 0 开始
        CircuitBreaker.useDirForTest(dir.getAbsolutePath());
        writeBoot(3, 3, "0.0.1");
        eq(new File(dir, "disable").exists(), true, "前置条件：disable 存在");
        eq(CircuitBreaker.shouldLoad(), true, "换版本后自动解禁");
        eq(new File(dir, "disable").exists(), false, "disable 被删除");
        eq(CircuitBreaker.isDisabled(), false, "状态不再是熔断");
        eq(CircuitBreaker.badCount(), 0, "解禁后 bad 从 0 开始");
        yes(CircuitBreaker.reason().contains("变为"), "原因里写清是版本变化：" + CircuitBreaker.reason());

        // ⑧ 换版本也只给 3 次：连续中断 3 次照样再熔断
        CircuitBreaker.shouldLoad();     // bad=1
        CircuitBreaker.shouldLoad();     // bad=2
        eq(CircuitBreaker.shouldLoad(), false, "新版本同样只给三次机会");
        eq(CircuitBreaker.isDisabled(), true, "再次熔断");

        // ⑨ 旧 schema 残留（老版本的 boot.json 没有 ver/schema）：自动解禁
        CircuitBreaker.useDirForTest(dir.getAbsolutePath());
        writeBootRaw("{\"bad\":3}");
        touch("disable");
        eq(CircuitBreaker.shouldLoad(), true, "旧格式熔断标记自动解禁");
        eq(new File(dir, "disable").exists(), false, "旧格式 disable 被删除");

        // ⑩ 正常启动 + markBootOk 之后被 kill：不算崩溃
        CircuitBreaker.useDirForTest(dir.getAbsolutePath());
        eq(CircuitBreaker.shouldLoad(), true, "正常启动");
        CircuitBreaker.markBootOk();
        eq(CircuitBreaker.badCount(), 0, "装配成功后 bad=0");

        System.out.println(failed == 0 ? "ALL PASS (" + passed + " checks)" : "FAIL " + failed + " / " + (passed + failed));
        if (failed != 0) {
            System.exit(1);
        }
    }

    private static boolean loading() {
        return new File(dir, "loading").exists();
    }

    private static void touch(String name) {
        try {
            new FileOutputStream(new File(dir, name)).close();
        } catch (Exception e) {
            System.out.println("前置条件失败：" + e);
        }
    }

    private static JSONObject readBoot() {
        try {
            FileInputStream in = new FileInputStream(new File(dir, "boot.json"));
            InputStreamReader r = new InputStreamReader(in, StandardCharsets.UTF_8);
            StringBuilder sb = new StringBuilder();
            char[] buf = new char[1024];
            int n;
            while ((n = r.read(buf)) > 0) {
                sb.append(buf, 0, n);
            }
            r.close();
            return new JSONObject(sb.toString());
        } catch (Exception e) {
            return new JSONObject();
        }
    }

    private static void writeBoot(int bad, int schema, String ver) {
        try {
            JSONObject o = new JSONObject();
            o.put("bad", bad);
            o.put("schema", schema);
            o.put("ver", ver);
            o.put("ts", 1L);
            writeBootRaw(o.toString());
        } catch (Exception e) {
            System.out.println("前置条件失败：" + e);
        }
    }

    private static void writeBootRaw(String s) {
        try {
            OutputStreamWriter w = new OutputStreamWriter(
                    new FileOutputStream(new File(dir, "boot.json"), false), StandardCharsets.UTF_8);
            w.write(s);
            w.close();
        } catch (Exception e) {
            System.out.println("前置条件失败：" + e);
        }
    }

    private static void eq(Object a, Object b, String what) {
        if (a == null ? b == null : a.equals(b)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + what + "：得到 " + a + "，期望 " + b);
        }
    }

    private static void eq(int a, int b, String what) {
        eq(Integer.valueOf(a), Integer.valueOf(b), what);
    }

    private static void eq(long a, long b, String what) {
        eq(Long.valueOf(a), Long.valueOf(b), what);
    }

    private static void eq(boolean a, boolean b, String what) {
        eq(Boolean.valueOf(a), Boolean.valueOf(b), what);
    }

    private static void yes(boolean z, String what) {
        eq(z, true, what);
    }
}
