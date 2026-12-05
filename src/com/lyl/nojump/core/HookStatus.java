package com.lyl.nojump.core;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

/**
 * 系统框架侧的心跳。
 *
 * system_server 里的 hook 装好之后，把「我在这里、我是哪个版本、拦了多少次」
 * 写进 Settings.System，App 界面免 root 直接读出来显示。
 * 这样不用连电脑看 logcat，也能一眼判断模块到底有没有被 LSPosed 注入。
 */
public final class HookStatus {

    /**
     * 注入侧版本号，跟着 App 的 versionName 走（发版时一起改）。
     *
     * 以前这里停在 1.1.0 没动过，导出的日志里「App 1.8.4 / Hook 1.1.0」看着像装了两个版本，
     * 排查时先要花时间解释这件事。它唯一的作用就是「系统侧装的是哪一版」，必须和 APK 一致。
     */
    public static final String VER = "1.8.10";

    public static final String KEY_TS = "appjump_hook_ts";
    public static final String KEY_VER = "appjump_hook_ver";
    public static final String KEY_HITS = "appjump_hook_hits";

    /** 两次写入的最小间隔，避免每次跳转都写一次设置库 */
    private static final long MIN_INTERVAL_MS = 20000L;

    private static volatile long lastWrite = 0L;

    /** 上一轮心跳还在等 SettingsProvider 就绪，避免重试期间叠出一堆线程 */
    private static volatile boolean beating = false;

    private HookStatus() {
    }

    /** 系统侧：标记存活。hits < 0 表示只更新版本、不动计数。 */
    public static void markAlive(final int hits, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastWrite < MIN_INTERVAL_MS) {
            return;
        }
        lastWrite = now;
        if (beating) {
            return;
        }
        beating = true;
        // 写设置库要落数据库，别堵在 ActivityStarter 的关键路径上
        Thread thread = new Thread(new Runnable() { // from class: com.lyl.nojump.core.HookStatus.1
            @Override // java.lang.Runnable
            public void run() {
                Throwable last = null;
                try {
                    // 开机早期 system_server 的 getContentProvider 还没就绪，直接写必抛 NPE。
                    // 以前一失败就记一条，每次开机都在诊断里留一行「心跳写入失败」的噪声；
                    // 现在退避重试，只有四次都不成才算真的写不进去。
                    for (int i = 0; i < 4; i++) {
                        if (i > 0) {
                            try {
                                Thread.sleep(6000L * i);   // 6s / 12s / 18s，合计约 36s
                            } catch (InterruptedException e) {
                                return;
                            }
                        }
                        try {
                            Context ctx = PkgCache.context();
                            if (ctx == null) {
                                last = new IllegalStateException("context 未就绪");
                                continue;
                            }
                            ContentResolver cr = ctx.getContentResolver();
                            Settings.System.putLong(cr, KEY_TS, System.currentTimeMillis());
                            Settings.System.putString(cr, KEY_VER, VER);
                            if (hits >= 0) {
                                Settings.System.putInt(cr, KEY_HITS, hits);
                            }
                            return;
                        } catch (Throwable th) {
                            last = th;
                        }
                    }
                    // 重试都失败：机型确实不给 system_server 写 SETTINGS，
                    // 界面退回只看文件日志，这里留一条方便定位
                    Diag.once("心跳写入失败: " + last);
                } finally {
                    beating = false;
                }
            }
        }, "AppJumpBeat");
        thread.setDaemon(true);
        thread.start();
    }

    /** App 侧：上次心跳时间戳，0 表示从没注入过 */
    public static long ts(Context ctx) {
        try {
            return Settings.System.getLong(ctx.getContentResolver(), KEY_TS, 0L);
        } catch (Throwable unused) {
            return 0L;
        }
    }

    /** App 侧：注入的模块版本 */
    public static String ver(Context ctx) {
        try {
            String str = Settings.System.getString(ctx.getContentResolver(), KEY_VER);
            return str == null ? "" : str;
        } catch (Throwable unused) {
            return "";
        }
    }

    /** App 侧：累计命中次数 */
    public static int hits(Context ctx) {
        try {
            return Settings.System.getInt(ctx.getContentResolver(), KEY_HITS, 0);
        } catch (Throwable unused) {
            return 0;
        }
    }
}
