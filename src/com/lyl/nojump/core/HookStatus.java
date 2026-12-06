package com.lyl.nojump.core;

import android.content.ContentResolver;
import android.content.Context;
import android.provider.Settings;

/**
 * 系统框架侧的心跳。
 *
 * system_server 里的 hook 装好之后，把「我在这里、我是哪个版本、拦了多少次、
 * 现在是什么健康状态」写进 Settings.System，App 界面免 root 直接读出来显示。
 * 这样不用连电脑看 logcat，也能一眼判断模块到底有没有被 LSPosed 注入。
 *
 * <p>心跳里除了版本和命中数，还带上一份 {@link Health} 快照。原因是只写时间戳
 * 区分不了「装上了」「装了一半」「根本没挂上」：装配失败时没有命中，也就没有心跳，
 * 界面只会显示「未激活」，用户不知道该去查什么。现在失败也会主动推一次状态。
 */
public final class HookStatus {

    /**
     * 注入侧版本号，跟着 App 的 versionName 走（发版时一起改）。
     *
     * 以前这里停在 1.1.0 没动过，导出的日志里「App 1.8.4 / Hook 1.1.0」看着像装了两个版本，
     * 排查时先要花时间解释这件事。它唯一的作用就是「系统侧装的是哪一版」，必须和 APK 一致。
     */
    public static final String VER = "1.9.3";

    public static final String KEY_TS = "appjump_hook_ts";
    public static final String KEY_VER = "appjump_hook_ver";
    public static final String KEY_HITS = "appjump_hook_hits";
    /** Health 分级：0 未知 / 1 不可用 / 2 部分可用 / 3 正常 */
    public static final String KEY_STATE = "appjump_hook_state";
    /** 一行细节：核心/辅助 Hook、命中次数、熔断、异常计数 */
    public static final String KEY_DETAIL = "appjump_hook_detail";
    /** 最近一次命中时间（0 表示从没命中过） */
    public static final String KEY_LAST_HIT = "appjump_hook_last_hit";
    /** 最近一条异常的摘要（类别 · 阶段 · 类型），没有异常时为空 */
    public static final String KEY_FAULT = "appjump_hook_fault";
    /** Hook 兼容性探测报告（多行，导出用） */
    public static final String KEY_COMPAT = "appjump_hook_compat";

    /** 两次写入的最小间隔，避免每次跳转都写一次设置库 */
    private static final long MIN_INTERVAL_MS = 20000L;

    private static volatile long lastWrite = 0L;

    /** 上一轮心跳还在等 SettingsProvider 就绪，避免重试期间叠出一堆线程 */
    private static volatile boolean beating = false;

    /** 有人在这次写盘期间又要求刷新（典型场景：装配失败，必须把状态推出去） */
    private static volatile boolean dirty = false;

    /** 上一次请求的命中数，重推时沿用（hits < 0 表示不改计数） */
    private static volatile int lastHits = 0;
    /** 本进程有没有拿到过真实计数：没有就一直不写 KEY_HITS，免得把上一轮开机的数字顶掉 */
    private static volatile boolean lastHitsSet = false;

    private HookStatus() {
    }

    /** 系统侧：标记存活。hits < 0 表示只更新版本/状态、不动计数。 */
    public static void markAlive(final int hits, boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - lastWrite < MIN_INTERVAL_MS) {
            return;
        }
        lastWrite = now;
        if (hits >= 0) {
            lastHits = hits;
            lastHitsSet = true;
        }
        if (beating) {
            // 已经在写：把这次请求记下来，让那轮写完后补一次。
            // 以前这里直接 return —— 装配失败时正好撞上 StarterHook 刚发的第一次心跳，
            // 「不可用」这条状态就被悄悄丢掉了，界面永远停在「未激活」。
            dirty = true;
            return;
        }
        beating = true;
        final int hitsToWrite = lastHits;
        final boolean writeHits = lastHitsSet;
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
                            if (writeHits) {
                                // 取写盘这一刻的最新值。捕获的 hitsToWrite 是「请求时」的数，
                                // 而这次写盘可能比请求晚几十毫秒～几秒（重试退避），
                                // 期间命中过了就会写出一个比细节行更小的数：
                                // 界面上「已处理 0 次」和「命中 1 次」同时出现。
                                Settings.System.putInt(cr, KEY_HITS, Math.max(hitsToWrite, Health.hits()));
                            }
                            // 状态快照在这里才取：写盘可能比装配晚几十秒，取早了的快照是过期的
                            Settings.System.putInt(cr, KEY_STATE, Health.state());
                            Settings.System.putString(cr, KEY_DETAIL, Health.detail());
                            Settings.System.putLong(cr, KEY_LAST_HIT, Health.lastHitTs());
                            Settings.System.putString(cr, KEY_FAULT, Fault.latest());
                            Settings.System.putString(cr, KEY_COMPAT, HookCompat.text());
                            return;
                        } catch (Throwable th) {
                            last = th;
                        }
                    }
                    // 重试都失败：机型确实不给 system_server 写 SETTINGS，
                    // 界面退回只看文件日志，这里留一条方便定位
                    Diag.once("心跳写入失败: " + last);
                    Fault.note(Fault.DIAG, "heartbeat", last);
                } finally {
                    beating = false;
                    // 写盘期间有人要求刷新：补一轮。只补一次 —— dirty 先清掉再重入，
                    // 避免「一直有人在写、线程一直不停」。
                    if (dirty) {
                        dirty = false;
                        markAlive(-1, true);
                    }
                }
            }
        }, "AppJumpBeat");
        thread.setDaemon(true);
        thread.start();
    }

    /** 装配结束（不论成败）后主动推一次状态，App 不必等下一轮命中 */
    public static void publish() {
        markAlive(-1, true);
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

    /** App 侧：健康分级；读不到一律算「未知」，不误报成正常 */
    public static int state(Context ctx) {
        try {
            return Settings.System.getInt(ctx.getContentResolver(), KEY_STATE, Health.UNKNOWN);
        } catch (Throwable unused) {
            return Health.UNKNOWN;
        }
    }

    /** App 侧：一行细节 */
    public static String detail(Context ctx) {
        try {
            String str = Settings.System.getString(ctx.getContentResolver(), KEY_DETAIL);
            return str == null ? "" : str;
        } catch (Throwable unused) {
            return "";
        }
    }

    /** App 侧：最近一次命中的时间戳，0 表示从没命中过 */
    public static long lastHit(Context ctx) {
        try {
            return Settings.System.getLong(ctx.getContentResolver(), KEY_LAST_HIT, 0L);
        } catch (Throwable unused) {
            return 0L;
        }
    }

    /** App 侧：最近一条异常摘要，没有异常时为空串 */
    public static String fault(Context ctx) {
        try {
            String str = Settings.System.getString(ctx.getContentResolver(), KEY_FAULT);
            return str == null ? "" : str;
        } catch (Throwable unused) {
            return "";
        }
    }

    /** App 侧：兼容性探测报告（多行），没探测过为空串 */
    public static String compat(Context ctx) {
        try {
            String str = Settings.System.getString(ctx.getContentResolver(), KEY_COMPAT);
            return str == null ? "" : str;
        } catch (Throwable unused) {
            return "";
        }
    }
}
