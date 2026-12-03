package com.lyl.nojump.data;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/* JADX INFO: loaded from: classes.dex */
public final class RootShell {
    private RootShell() {
    }

    public static boolean available() {
        try {
            String strExec = exec("id");
            return strExec != null && strExec.contains("uid=0");
        } catch (Throwable unused) {
            return false;
        }
    }

    public static boolean delete(String str) {
        exec("rm -f " + str);
        return true;
    }

    private static String dirOf(String str) {
        int iLastIndexOf = str.lastIndexOf(47);
        return iLastIndexOf > 0 ? str.substring(0, iLastIndexOf) : "/data/system";
    }

    public static boolean ensureDir(String str) {
        exec("mkdir -p " + str + " && chmod 775 " + str + " && chown 1000:1000 " + str);
        return true;
    }

    public static String exec(String str) {
        return exec(str, 10000L);
    }

    /**
     * 带超时的版本。
     *
     * su 第一次被调用会弹授权框，用户不点就一直挂着。要跑在界面链路里（比如回到前台
     * 对账）的命令必须能自己退出，否则一个 su 卡住就把后面的同步全堵死。
     *
     * 只适合输出很小的命令（stat / id）：这里是等进程结束再读管道，
     * 输出超过管道缓冲区（64KB）会死锁，大文件请用 read()。
     */
    public static String exec(String str, long timeoutMs) {
        Process processStart = null;
        try {
            processStart = new ProcessBuilder("su", "-c", str).redirectErrorStream(true).start();
            if (!processStart.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) {
                return null;
            }
            return readAll(processStart.getInputStream());
        } catch (Throwable unused) {
            return null;
        } finally {
            if (processStart != null) {
                try {
                    processStart.destroy();
                } catch (Throwable unused2) {
                }
            }
        }
    }

    /**
     * 读文件内容。
     *
     * 这里必须「边读边取」（先 readAll 消费管道再等进程结束）：history.jsonl 能到 512KB，
     * 远超管道缓冲区，先 waitFor() 会直接死锁 —— 表现为记录永远读不回来。
     */
    public static String read(String str) {
        Process process = null;
        try {
            process = new ProcessBuilder("su", "-c", "cat " + str + " 2>/dev/null")
                    .redirectErrorStream(true).start();
            String all = readAll(process.getInputStream());
            process.waitFor();
            return all == null ? null : all.trim();
        } catch (Throwable unused) {
            return null;
        } finally {
            if (process != null) {
                try {
                    process.destroy();
                } catch (Throwable unused2) {
                }
            }
        }
    }

    private static String readAll(InputStream inputStream) {
        try {
            ByteArrayOutputStream byteArrayOutputStream = new ByteArrayOutputStream();
            byte[] bArr = new byte[8192];
            while (true) {
                int i = inputStream.read(bArr);
                if (i <= 0) {
                    return byteArrayOutputStream.toString("UTF-8");
                }
                byteArrayOutputStream.write(bArr, 0, i);
            }
        } catch (Throwable unused) {
            return null;
        }
    }

    public static boolean touch(String str) {
        exec("mkdir -p " + dirOf(str) + " && touch " + str + " && chmod 644 " + str);
        return true;
    }

    public static boolean write(String str, String str2) {
        Process processStart = null;
        try {
            processStart = new ProcessBuilder("su", "-c", "cat > " + str).redirectErrorStream(true).start();
            OutputStream outputStream = processStart.getOutputStream();
            try {
                outputStream.write(str2.getBytes(StandardCharsets.UTF_8));
                if (outputStream != null) {
                    outputStream.close();
                }
                processStart.waitFor();
                exec("chmod 644 " + str);
                if (processStart != null) {
                    try {
                        processStart.destroy();
                    } catch (Throwable unused) {
                    }
                }
                return true;
            } catch (Throwable th) {
                if (outputStream != null) {
                    try {
                        outputStream.close();
                    } catch (Throwable th2) {
                        th.addSuppressed(th2);
                    }
                }
                throw th;
            }
        } catch (Throwable unused2) {
            if (processStart != null) {
                try {
                    processStart.destroy();
                } catch (Throwable unused3) {
                }
            }
            return false;
        }
    }
}
