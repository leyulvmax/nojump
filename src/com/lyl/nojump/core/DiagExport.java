package com.lyl.nojump.core;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import com.lyl.nojump.data.RootShell;

import java.io.File;
import java.io.FileInputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 反馈用的诊断导出。
 *
 * 目的只有一个：别人说「拦不住 / 没弹框 / 点不动」时，能一次拿到定位所需的最小材料 ——
 * 版本、机型、模块状态、diag 尾部、记录尾部、规则全文。用户把文件发过来就能直接看。
 *
 * 内容全部是本机自己的东西：包名、跳转链接、规则。不含任何账号或应用数据，
 * 但链接里可能带设备标识，所以导出后在文案里提示用户自己看一眼再发。
 */
public final class DiagExport {

    private static final String DIAG = "/data/system/appjump/diag.txt";
    /** diag 只取尾部：一次崩溃/一轮排查通常几十行就够，全文可能几千行 */
    private static final int DIAG_LINES = 600;
    private static final int HISTORY_LINES = 300;

    private DiagExport() {
    }

    public static String fileName() {
        return "nojump-diag-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".txt";
    }

    /** 拼出整份诊断文本（纯文本，方便任何聊天窗口直接发） */
    public static String build(Context ctx) {
        StringBuilder sb = new StringBuilder(1 << 17);
        sb.append("跳转拦截 · 诊断日志\n");
        sb.append("导出时间 : ").append(stamp()).append('\n');
        sb.append("版本     : ").append(versionName(ctx)).append(" (").append(versionCode(ctx)).append(")\n");
        sb.append("机型     : ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append('\n');
        sb.append("系统     : Android ").append(Build.VERSION.RELEASE)
                .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")")
                .append(Build.DISPLAY == null || Build.DISPLAY.isEmpty() ? "" : " / " + Build.DISPLAY)
                .append('\n');
        sb.append("包名     : ").append(ctx.getPackageName()).append('\n');

        // 模块是否真的在系统框架里跑起来了：这三项能直接区分「没启用」和「启用了但没命中」
        long ts = HookStatus.ts(ctx);
        int hits = HookStatus.hits(ctx);
        sb.append("模块     : ").append(ts > 0 ? "已激活" : "未激活")
                .append(" · 心跳 ").append(ts > 0 ? ago(ts) : "-")
                .append(" · 累计处理 ").append(hits).append(" 次\n");
        sb.append("Hook 版本: ").append(HookStatus.ver(ctx)).append('\n');
        sb.append("Root     : ").append(RootShell.available() ? "可用" : "不可用（日志只能读本地镜像）").append('\n');
        try {
            sb.append("规则数   : ").append(RuleStore.get().rules.size()).append('\n');
        } catch (Throwable unused) {
        }

        String diag = readSys(DIAG, null);
        String history = readSys(K.HISTORY, new File(ctx.getFilesDir(), "log.jsonl").getAbsolutePath());
        String rules = readSys(K.RULES, new File(ctx.getFilesDir(), "rules.json").getAbsolutePath());

        section(sb, "诊断日志 diag.txt（尾部 " + DIAG_LINES + " 行）",
                tail(diag, DIAG_LINES, "未读到：需要授予 root，或模块还没启动过"));
        section(sb, "跳转记录 history.jsonl（最近 " + HISTORY_LINES + " 条）",
                tail(history, HISTORY_LINES, "暂无记录"));
        section(sb, "规则 rules.json", empty(rules, "暂无规则"));

        sb.append("\n————————————\n");
        sb.append("说明：以上内容只包含本机的包名、跳转链接与规则配置。\n");
        sb.append("链接里可能带设备标识，发给别人前请自己过一眼。\n");
        return sb.toString();
    }

    /**
     * 把文本存到公共下载目录，返回可直接分享的 content:// 地址。
     *
     * 走 MediaStore 而不是 FileProvider：不用往清单里塞 provider，Android 10+ 写自己的
     * Downloads 也不需要任何权限，插入后拿到的 uri 天然可以授权给别的应用读。
     */
    public static Uri save(Context ctx, String text, String name) {
        OutputStream out = null;
        try {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/nojump");
            Uri uri = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (uri == null) {
                return null;
            }
            out = cr.openOutputStream(uri);
            if (out == null) {
                return null;
            }
            out.write(text.getBytes("UTF-8"));
            out.flush();
            return uri;
        } catch (Throwable unused) {
            return null;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable unused2) {
                }
            }
        }
    }

    // ---------------------------------------------------------------- 内部

    /** 先 root 读系统侧原文，失败再读 App 私有镜像；都没有就返回 null */
    private static String readSys(String sysPath, String localPath) {
        String str = RootShell.read(sysPath);
        if (str != null && str.length() > 0) {
            return str;
        }
        if (localPath == null) {
            return null;
        }
        FileInputStream in = null;
        try {
            File file = new File(localPath);
            if (!file.exists() || file.length() == 0) {
                return null;
            }
            in = new FileInputStream(file);
            byte[] buf = new byte[(int) Math.min(file.length(), 2 << 20)];
            int n = in.read(buf);
            return n <= 0 ? null : new String(buf, 0, n, "UTF-8");
        } catch (Throwable unused) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable unused2) {
                }
            }
        }
    }

    private static String tail(String text, int maxLines, String fallback) {
        if (text == null || text.isEmpty()) {
            return fallback;
        }
        String[] lines = text.split("\n");
        if (lines.length <= maxLines) {
            return text;
        }
        StringBuilder sb = new StringBuilder(text.length() / 2);
        for (int i = lines.length - maxLines; i < lines.length; i++) {
            sb.append(lines[i]).append('\n');
        }
        return sb.toString();
    }

    private static void section(StringBuilder sb, String title, String body) {
        sb.append("\n========== ").append(title).append(" ==========\n");
        sb.append(body).append('\n');
    }

    private static String empty(String str, String fallback) {
        return str == null || str.isEmpty() ? fallback : str;
    }

    private static String stamp() {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date());
    }

    private static String ago(long ts) {
        long d = System.currentTimeMillis() - ts;
        if (d < 0) {
            d = 0;
        }
        if (d < 60000L) {
            return (d / 1000) + " 秒前";
        }
        if (d < 3600000L) {
            return (d / 60000) + " 分钟前";
        }
        return (d / 3600000) + " 小时前";
    }

    private static String versionName(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Throwable unused) {
            return "?";
        }
    }

    private static long versionCode(Context ctx) {
        try {
            return Build.VERSION.SDK_INT >= 28
                    ? ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).getLongVersionCode()
                    : ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionCode;
        } catch (PackageManager.NameNotFoundException unused) {
            return -1;
        } catch (Throwable unused2) {
            return -1;
        }
    }
}
