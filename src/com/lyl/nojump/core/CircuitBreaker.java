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
 * schema 用来区分旧版残留：旧版 boot.json 没有 schema 字段，升级后第一次启动自动解禁。
 */
public final class CircuitBreaker {
    /** 连续这么多次装配中断就禁用 */
    private static final int MAX_BAD = 3;

    /** boot.json 的格式版本；旧版没有该字段，读出来是 0 */
    private static final int SCHEMA = 2;

    private CircuitBreaker() {
    }

    public static boolean shouldLoad() {
        try {
            File dir = new File(K.DIR);
            if (!dir.exists()) {
                dir.mkdirs();
            }

            JSONObject boot = readBoot();
            boolean disabled = new File(K.DISABLE).exists();

            // 旧版只会写 disable、不会写 schema。升级后第一次启动自动解禁，
            // 否则这批用户会一直卡在「模块装了什么都没发生」的状态。
            if (disabled && boot.optInt("schema", 0) < SCHEMA) {
                removeDisable();
                disabled = false;
                LogSink.info("熔断标记来自旧版本，已自动解禁");
            }

            // 已熔断：原样返回，不要动 boot.json / loading。
            // 否则每次开机都重算一遍，用户手动恢复也会立刻被重新判定为异常。
            if (disabled) {
                return false;
            }

            boolean crashed = new File(K.LOADING).exists();
            int bad = crashed ? boot.optInt("bad", 0) + 1 : 0;

            if (bad >= MAX_BAD) {
                touchDisable();
                // 已经禁用了，装配标记没有意义。清掉它，用户删掉 disable 之后
                // 下次启动就回到干净状态，不用再记着去清第三个文件。
                removeLoading();
                write(bad);
                LogSink.info("熔断触发：连续 " + bad + " 次装配中断，已自动禁用");
                return false;
            }

            write(bad);
            touchLoading();
            return true;
        } catch (Throwable th) {
            // 熔断本身出错时宁可放行：模块不可用比误禁用更糟
            LogSink.error("CircuitBreaker", th);
            return true;
        }
    }

    /** HookEntry 在全部 hook 装配成功之后调用 */
    public static void markBootOk() {
        try {
            removeLoading();
            write(0);
        } catch (Throwable unused) {
        }
    }

    private static JSONObject readBoot() {
        try {
            File file = new File(K.BOOT);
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
            File dir = new File(K.DIR);
            if (!dir.exists() && !dir.mkdirs()) {
                return;
            }
            JSONObject json = new JSONObject();
            json.put("bad", bad);
            json.put("schema", SCHEMA);
            json.put("ts", System.currentTimeMillis());
            try (OutputStreamWriter writer = new OutputStreamWriter(new FileOutputStream(K.BOOT, false), StandardCharsets.UTF_8)) {
                writer.write(json.toString());
            }
        } catch (Throwable unused) {
        }
    }

    private static void touchLoading() {
        try {
            new FileOutputStream(K.LOADING).close();
        } catch (Throwable unused) {
        }
    }

    private static void removeLoading() {
        try {
            new File(K.LOADING).delete();
        } catch (Throwable unused) {
        }
    }

    private static void touchDisable() {
        try {
            File dir = new File(K.DIR);
            if (!dir.exists()) {
                dir.mkdirs();
            }
            new FileOutputStream(K.DISABLE).close();
        } catch (Throwable unused) {
        }
    }

    private static void removeDisable() {
        try {
            new File(K.DISABLE).delete();
        } catch (Throwable unused) {
        }
    }
}
