package com.lyl.nojump.core;

import android.os.SystemClock;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/* JADX INFO: loaded from: classes.dex */
public final class RuleStore {
    private static final long DISABLE_CHECK_MS = 800;
    /** 200ms 内不再重复 stat 规则文件：这是每次跳转都要走一次的热路径 */
    private static final long STAT_MS = 200L;
    private static volatile Rules cached = null;
    private static volatile long cachedMtime = -1;
    private static volatile long lastStat;
    private static volatile boolean disabled;
    private static volatile long lastDisableCheck;

    private RuleStore() {
    }

    public static Rules get() {
        Rules rules = cached;
        long jNow = System.currentTimeMillis();
        // 缓存还在、且刚刚 stat 过就直接用。规则文件变动由 RuleOps.write() 里的
        // invalidate() 立刻生效，不依赖这层兜底，所以挡 200ms 不会「没记住规则」。
        if (rules != null && jNow - lastStat < STAT_MS) {
            return rules;
        }
        lastStat = jNow;
        long jLastModified = 0L;
        try {
            File file = new File(K.RULES);
            jLastModified = file.exists() ? file.lastModified() : 0L;
        } catch (Throwable unused) {
        }
        if (rules != null && jLastModified == cachedMtime) {
            return rules;
        }
        Rules rulesFromJson = null;
        if (jLastModified != 0) {
            try {
                InputStreamReader inputStreamReader = new InputStreamReader(new FileInputStream(K.RULES), StandardCharsets.UTF_8);
                try {
                    StringBuilder sb = new StringBuilder(8192);
                    char[] cArr = new char[8192];
                    while (true) {
                        int i = inputStreamReader.read(cArr);
                        if (i <= 0) {
                            break;
                        }
                        sb.append(cArr, 0, i);
                    }
                    rulesFromJson = Rules.fromJson(sb.toString());
                    inputStreamReader.close();
                } catch (Throwable th) {
                    try {
                        inputStreamReader.close();
                    } catch (Throwable th2) {
                        th.addSuppressed(th2);
                    }
                    throw th;
                }
            } catch (Throwable unused2) {
            }
        }
        if (rulesFromJson == null) {
            rulesFromJson = Rules.defaults();
        }
        cached = rulesFromJson;
        cachedMtime = jLastModified;
        return rulesFromJson;
    }

    public static void invalidate() {
        cached = null;
        cachedMtime = -1L;
        lastStat = 0L;
    }

    /**
     * 测试用：直接塞一份规则，后续 {@link #get()} 不再去读文件。
     *
     * <p>{@code cachedMtime = 0} 对应「规则文件不存在」时的 mtime，于是 get() 里的
     * 「文件没变就用缓存」会立刻命中。生产代码不会调用它。
     */
    public static void setForTest(Rules rules) {
        cached = rules;
        cachedMtime = 0L;
        lastStat = 0L;
        disabled = false;
        lastDisableCheck = 0L;
    }

    public static boolean isDisabled() {
        long jUptimeMillis = SystemClock.uptimeMillis();
        if (jUptimeMillis - lastDisableCheck < DISABLE_CHECK_MS) {
            return disabled;
        }
        lastDisableCheck = jUptimeMillis;
        try {
            disabled = new File(K.DISABLE).exists();
        } catch (Throwable unused) {
        }
        return disabled;
    }
}
