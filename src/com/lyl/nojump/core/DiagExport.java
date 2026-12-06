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
    /** 诊断事件比 history 细碎，但一条复现也很少超过这个数 */
    private static final int DIAG_ROWS = 300;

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
        // 运行状态：把「装了」「注入了」「装上了」「真的有命中」四件事分开写。
        // 以前只有「已激活 / 未激活」一行，用户报「拦不住」时无法判断是哪一段断了。
        int st = HookStatus.state(ctx);
        String detail = HookStatus.detail(ctx);
        sb.append("运行状态 : ").append(Health.name(st))
                .append(detail.isEmpty() ? "（系统侧未上报细节）" : " · " + detail).append('\n');
        long lastHit = HookStatus.lastHit(ctx);
        sb.append("最近命中 : ").append(lastHit > 0 ? ago(lastHit) : "本次开机后还没有命中过").append('\n');
        String fault = HookStatus.fault(ctx);
        if (fault != null && !fault.isEmpty()) {
            sb.append("最近异常 : ").append(fault).append('\n');
        }
        sb.append("Root     : ").append(RootShell.available() ? "可用" : "不可用（日志只能读本地镜像）").append('\n');
        // 兼容性报告整段带出来：用户报「拦不住」时，第一件事是确认
        // 要挂的类/方法/字段在这台机器上到底还在不在，而不是先猜版本号。
        String compat = HookStatus.compat(ctx);
        if (compat != null && !compat.isEmpty()) {
            sb.append("兼容性   :\n");
            for (String line : compat.split("\n")) {
                sb.append("  ").append(line).append('\n');
            }
        } else {
            sb.append("兼容性   : 系统侧未上报（旧版本模块或探测未执行）\n");
        }

        String diag = readSys(DIAG, null);
        String history = readSys(K.HISTORY, new File(ctx.getFilesDir(), "log.jsonl").getAbsolutePath());
        String rules = readSys(K.RULES, new File(ctx.getFilesDir(), "rules.json").getAbsolutePath());

        // 规则条数只能从系统侧那份文件里数：App 进程没有 root，RuleStore.get() 读不到
        // /data/system/appjump/rules.json，会回落到内置默认值 —— 之前这里恒等于 0，
        // 用户明明写了三条规则，导出的日志头上却写着「规则数 0」，白费一轮排查。
        int ruleCount = -1;
        if (rules != null && rules.length() > 0) {
            try {
                ruleCount = Rules.fromJson(rules).rules.size();
            } catch (Throwable unused) {
            }
        }
        if (ruleCount < 0) {
            try {
                ruleCount = RuleStore.get().rules.size();
            } catch (Throwable unused2) {
            }
        }
        sb.append("规则数   : ").append(ruleCount < 0 ? "-" : String.valueOf(ruleCount)).append('\n');

        section(sb, "诊断日志 diag.txt（尾部 " + DIAG_LINES + " 行）",
                tail(diag, DIAG_LINES, "未读到：需要授予 root，或模块还没启动过"));
        section(sb, "跳转记录 history.jsonl（最近 " + HISTORY_LINES + " 条）",
                tail(history, HISTORY_LINES, "暂无记录"));
        section(sb, "诊断事件 diag/events.jsonl（最近 " + DIAG_ROWS + " 条）", diagEvents(ctx));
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

    /**
     * 诊断事件段。
     *
     * 事件本身是一行一个 JSON，直接贴进反馈里没人愿意读，所以这里转成
     * 「时间 序号 通道 事件 来源→目标 原因」的定宽文本，同时说明读法边界。
     */
    private static String diagEvents(Context ctx) {
        StringBuilder sb = new StringBuilder(1 << 15);
        long[] meta;
        java.util.List<DiagReader.Item> items;
        try {
            meta = DiagReader.meta(ctx);
            items = DiagReader.tail(ctx, DIAG_ROWS);
        } catch (Throwable unused) {
            return "读取失败";
        }
        sb.append("诊断模式 : 常开（1.8.7 起无开关）").append('\n');
        sb.append("事件总数 : ").append(meta[0]).append("  队列丢弃 : ").append(meta[1]).append('\n');
        sb.append("读法     : 有记录只代表执行到了该阶段，不代表目标界面已显示；")
                .append("无记录不等于没跳转（可能未经过 Hook/写盘失败）\n\n");
        if (items.isEmpty()) {
            sb.append("暂无事件（需要先触发一次跳转）").append('\n');
            return sb.toString();
        }
        SimpleDateFormat f = new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US);
        for (int i = 0; i < items.size(); i++) {
            DiagReader.Item it = items.get(i);
            sb.append(f.format(new Date(it.t))).append("  #").append(it.seq)
                    .append("  ").append(it.ch)
                    .append("  ").append(it.ev);
            String from = it.caller == null || it.caller.isEmpty() ? "?" : it.caller;
            String to = it.target == null || it.target.isEmpty()
                    ? (it.creator == null || it.creator.isEmpty() ? "?" : "pi:" + it.creator)
                    : it.target;
            sb.append("  ").append(from).append("->").append(to);
            if (it.reason != null && it.reason.length() > 0) {
                sb.append("  ").append(it.reason);
            }
            if (it.filter != null && it.filter.length() > 0 && !it.filter.equals(it.reason)) {
                sb.append(" [").append(it.filter).append(']');
            }
            if (it.comp != null && it.comp.length() > 0) {
                sb.append("  ").append(it.comp);
            }
            if (it.err != null && it.err.length() > 0) {
                sb.append("  !").append(it.err);
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    /** 一步到位：拼内容 → 落 Downloads → 拉起分享面板 */
    public static void share(android.app.Activity act) {
        try {
            String text = build(act);
            String name = fileName();
            Uri uri = save(act, text, name);
            if (uri == null) {
                return;
            }
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_SEND);
            intent.setType("text/plain");
            intent.putExtra(android.content.Intent.EXTRA_STREAM, uri);
            intent.putExtra(android.content.Intent.EXTRA_SUBJECT, name);
            intent.addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            act.startActivity(android.content.Intent.createChooser(intent, "导出诊断日志"));
        } catch (Throwable unused) {
        }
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
