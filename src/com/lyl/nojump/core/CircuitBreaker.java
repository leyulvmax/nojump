package com.lyl.nojump.core;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/**
 * 装配期熔断。
 *
 * 旧版用「活满 90 秒才算健康」当判据，问题是 system_server 被主动 kill、用户手动重启、
 * 开发期反复重启都活不满 90 秒，干净重启全被当成崩溃累积，三次就自我禁用；而且禁用之后
 * 没有任何代码会去删 DISABLE，用户除了 root 手动清文件没有第二条路。
 *
 * 现在改成「装配完成标记」：
 *  - shouldLoad() 先落一个 loading 文件，表示「本次装配开始」；
 *  - 全部 hook 装完，HookEntry 调 markBootOk() 删掉它；
 *  - 下次启动如果 loading 还在，才说明上一次装配中途抛异常/崩了，bad + 1。
 * 装配完成之后无论被谁 kill 都不再算账 —— 把「装配失败」和「装完被 kill」彻底分开。
 *
 * 恢复条件（1.9.3 起明确成两条，都可预测）：
 *  1. 装上另一个版本的模块 —— 版本号变了就自动解禁，重新给 MAX_BAD 次机会。
 *     兼容性通常是随版本修的，一个已熔断的旧版永远不可能自己变好；
 *     同时升级不会无限给机会：同一个版本装多少次，仍然是 3 次。
 *  2. root 删掉 {@code /data/system/appjump/disable}。
 * 除此之外不会自动重试 —— 装配崩在 system_server 里，反复重试的代价是整机起不来。
 *
 * schema 用来区分旧版残留：旧版 boot.json 没有 schema 字段，升级后第一次启动自动解禁。
 */
public final class CircuitBreaker {
    /** 连续这么多次装配中断就禁用 */
    private static final int MAX_BAD = 3;

    /** boot.json 的格式版本；旧版没有该字段，读出来是 0 */
    private static final int SCHEMA = 3;

    /** 文件目录：运行期就是 K.DIR；单测可以换到临时目录 */
    private static volatile String dir = K.DIR;

    /** 只读快照，给 Health / 诊断页用（不读文件，纯内存） */
    private static volatile boolean disabledNow = false;
    private static volatile int badNow = 0;
    private static volatile String reason = "";

    private CircuitBreaker() {
    }

    /** 仅单测使用：把 boot.json / loading / disable 换到临时目录 */
    static void useDirForTest(String d) {
        dir = d == null || d.isEmpty() ? K.DIR : d;
        disabledNow = false;
        badNow = 0;
        reason = "";
    }

    public static boolean isDisabled() {
        return disabledNow;
    }

    public static int badCount() {
        return badNow;
    }

    /** 当前熔断/恢复判定的原因，给状态卡用；正常时是空串 */
    public static String reason() {
        return reason;
    }

    public static boolean shouldLoad() {
        try {
            File d = new File(dir);
            if (!d.exists()) {
                d.mkdirs();
            }

            JSONObject boot = readBoot();
            boolean disabled = new File(d, "disable").exists();
            reason = "";

            // 旧版只会写 disable、不会写 schema。升级后第一次启动自动解禁，
            // 否则这批用户会一直卡在「模块装了什么都没发生」的状态。
            if (disabled && boot.optInt("schema", 0) < SCHEMA) {
                remove(d, "disable");
                disabled = false;
                reason = "旧版熔断标记，已自动解禁";
                LogSink.info("熔断标记来自旧版本，已自动解禁");
            }

            // 换版本 = 兼容性问题可能已被修掉，重新给一轮机会。
            // 用 boot.json 里记下的版本比，而不是「文件里有没有 ver」：
            // 没有 ver 的老文件按「版本变了」处理，和 schema 升级的语义一致。
            if (disabled) {
                String lastVer = boot.optString("ver", "");
                if (!HookStatus.VER.equals(lastVer)) {
                    remove(d, "disable");
                    disabled = false;
                    reason = "版本从 " + (lastVer.isEmpty() ? "旧版" : lastVer)
                            + " 变为 " + HookStatus.VER + "，已自动解禁";
                    LogSink.info(reason);
                }
            }

            // 已熔断：原样返回，不要动 boot.json / loading。
            // 否则每次开机都重算一遍，用户手动恢复也会立刻被重新判定为异常。
            if (disabled) {
                disabledNow = true;
                badNow = boot.optInt("bad", 0);
                if (reason.isEmpty()) {
                    reason = "连续 " + badNow + " 次装配中断，已自动禁用";
                }
                return false;
            }
            disabledNow = false;

            boolean crashed = new File(d, "loading").exists();
            int bad = crashed ? boot.optInt("bad", 0) + 1 : 0;
            badNow = bad;

            if (bad >= MAX_BAD) {
                touch(d, "disable");
                // 已经禁用了，装配标记没有意义。清掉它，用户删掉 disable 之后
                // 下次启动就回到干净状态，不用再记着去清第三个文件。
                remove(d, "loading");
                write(bad);
                disabledNow = true;
                reason = "连续 " + bad + " 次装配中断，已自动禁用";
                LogSink.info("熔断触发：" + reason);
                return false;
            }

            // 走到这里说明这一轮允许装配。reason 可能是「刚从上次熔断里解禁」，
            // 保留它 —— 界面需要知道「这次为什么又开始了」，不能一声不响地重来。
            write(bad);
            touch(d, "loading");
            return true;
        } catch (Throwable th) {
            // 熔断本身出错时宁可放行：模块不可用比误禁用更糟
            LogSink.error("CircuitBreaker", th);
            Fault.note(Fault.STORE, "circuit", th);
            return true;
        }
    }

    /** HookEntry 在全部 hook 装配成功之后调用 */
    public static void markBootOk() {
        try {
            remove(new File(dir), "loading");
            write(0);
            badNow = 0;
        } catch (Throwable unused) {
        }
    }

    private static JSONObject readBoot() {
        try {
            File file = new File(dir, "boot.json");
            if (!file.exists()) {
                return new JSONObject();
            }
            String str = readAll(file);
            return str.isEmpty() ? new JSONObject() : new JSONObject(str);
        } catch (Throwable unused) {
            return new JSONObject();
        }
    }

    private static String readAll(File file) {
        StringBuilder sb = new StringBuilder();
        try (InputStreamReader reader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8)) {
            char[] buf = new char[2048];
            while (true) {
                int i = reader.read(buf);
                if (i <= 0) {
                    break;
                }
                sb.append(buf, 0, i);
            }
        } catch (Throwable unused) {
            return "{}";
        }
        return sb.toString();
    }

    private static void write(int bad) {
        try {
            File d = new File(dir);
            if (!d.exists() && !d.mkdirs()) {
                return;
            }
            JSONObject json = new JSONObject();
            json.put("bad", bad);
            json.put("schema", SCHEMA);
            // 记下「是哪一版装配失败的」：下次启动据此判断要不要因为换版本而解禁
            json.put("ver", HookStatus.VER);
            json.put("ts", System.currentTimeMillis());
            try (OutputStreamWriter writer = new OutputStreamWriter(
                    new FileOutputStream(new File(d, "boot.json"), false), StandardCharsets.UTF_8)) {
                writer.write(json.toString());
            }
        } catch (Throwable unused) {
        }
    }

    private static void touch(File d, String name) {
        try {
            new FileOutputStream(new File(d, name)).close();
        } catch (Throwable unused) {
        }
    }

    private static void remove(File d, String name) {
        try {
            new File(d, name).delete();
        } catch (Throwable unused) {
        }
    }
}
