package com.lyl.nojump.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;

/* JADX INFO: loaded from: classes.dex */
public final class Diag {
    private static final Object LOCK = new Object();
    /** 最多记这么多种「不同的」一次性消息，防止日志被刷爆 */
    private static final int MAX_UNIQUE = 200;
    private static final java.util.HashSet<String> SEEN = new java.util.HashSet<String>();

    private Diag() {
    }

    /**
     * 测试用：只把消息交给 LogSink，不落盘。
     *
     * <p>JVM 里 {@link K#DIR}（{@code /data/system/appjump}）会被当成当前盘根目录，
     * 每跑一次判定就在系统盘上建一个 C:\data\... 并追加写，既污染机器又拖慢测试。
     * 生产代码不会设置它。
     */
    private static volatile boolean testQuiet;

    public static void setQuietForTest(boolean quiet) {
        testQuiet = quiet;
    }

    public static void log(String str) {
        LogSink.info(str);
        if (testQuiet) {
            return;
        }
        synchronized (LOCK) {
            try {
                File file = new File(K.DIR);
                if (!file.exists()) {
                    file.mkdirs();
                }
                File file2 = new File(K.DIR, "diag.txt");
                if (file2.length() > 262144) {
                    // 转一份再重开。以前是直接 delete：出问题的时候最需要的那段现场
                    // 恰好被自己删掉，回过头只剩「规则没生效」这个结果，查不动。
                    File file3 = new File(K.DIR, "diag.1.txt");
                    file3.delete();
                    file2.renameTo(file3);
                    file2 = new File(K.DIR, "diag.txt");
                }
                OutputStreamWriter outputStreamWriter = new OutputStreamWriter(new FileOutputStream(file2, true), StandardCharsets.UTF_8);
                try {
                    outputStreamWriter.write(System.currentTimeMillis() + " " + Thread.currentThread().getName() + " " + str + "\n");
                    outputStreamWriter.close();
                } catch (Throwable th) {
                    try {
                        outputStreamWriter.close();
                    } catch (Throwable th2) {
                        th.addSuppressed(th2);
                    }
                    throw th;
                }
            } catch (Throwable unused) {
            }
        }
    }

    /**
     * 「这条消息还没记过吗」。
     *
     * 热路径上必须先问这一句再拼字符串：原来 `Diag.once("rule lookup: src=" + ...)`
     * 每拦一次跳转就要拼一个几百字符的串（不管打不打），ActivityStarter 的
     * binder 线程上白烧 CPU。
     */
    public static boolean first(String str) {
        if (str == null) {
            return false;
        }
        synchronized (LOCK) {
            if (SEEN.size() >= MAX_UNIQUE) {
                SEEN.clear();
            }
            return SEEN.add(str);
        }
    }

    /**
     * 同一条消息只记一次。
     *
     * 原版是「总共只给 40 条名额」，名额用完就彻底瞎掉 —— 排查时最需要日志的时候
     * 反而什么都没了。这里改成按内容去重：每条不同的判定都留痕，只是不重复刷。
     */
    public static void once(String str) {
        if (str == null) {
            return;
        }
        boolean z;
        synchronized (LOCK) {
            if (SEEN.size() >= MAX_UNIQUE) {
                // 满了就清空重来，而不是从此不再记录
                SEEN.clear();
            }
            z = SEEN.add(str);
        }
        if (z) {
            log(str);
        }
    }
}
