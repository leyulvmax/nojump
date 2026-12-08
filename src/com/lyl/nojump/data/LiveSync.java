package com.lyl.nojump.data;

import android.content.Context;
import android.util.Log;

import com.lyl.nojump.core.K;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;

/**
 * 把系统侧（/data/system/appjump）的规则和记录拉回 App 私有镜像。
 *
 * 以前只有 onCreate 里的 sync() 会把快照推回来，App 进程只要还活着，
 * 回到前台看到的就永远是「打开那一刻」的数据 —— 必须停止应用再打开才会刷新。
 *
 * 这里改成按 mtime 判断：
 *  - 系统侧文件变了（hook 侧写入新记录/规则）→ root 直接读回来写本地镜像；
 *  - 本地镜像自己变了（弹层里点了「记住」）→ 也要让界面重画。
 * 没有 root 时退回旧的 sync 推送（限频，避免每次切前后台都拉起 BridgeActivity）。
 */
public final class LiveSync {
    /** 两次自动同步的最小间隔：快速来回切前后台时不要反复 fork su */
    private static final long MIN_GAP_MS = 1000L;
    /** 无 root 时退回推送的间隔 */
    private static final long FALLBACK_GAP_MS = 30000L;

    private static boolean running;
    private static long lastRunMs;
    private static long lastFallbackMs;

    private static long sysRuleMtime = -1L;
    private static long sysLogMtime = -1L;
    private static long localRuleMtime = -1L;
    private static long localLogMtime = -1L;

    private LiveSync() {
    }

    /**
     * 后台对一次账。
     *
     * @param onChanged 数据有变化时回调（在后台线程，调用方自己切主线程）
     */
    public static void pull(final Context context, final Runnable onChanged) {
        pull(context, onChanged, false);
    }

    /**
     * @param force true = 用户在界面上主动点了「刷新」，跳过节流
     */
    public static void pull(final Context context, final Runnable onChanged, final boolean force) {
        if (context == null) {
            return;
        }
        final Context app = context.getApplicationContext() != null
                ? context.getApplicationContext() : context;
        synchronized (LiveSync.class) {
            long now = System.currentTimeMillis();
            if (running || (!force && now - lastRunMs < MIN_GAP_MS)) {
                return;
            }
            running = true;
            lastRunMs = now;
        }
        Thread thread = new Thread(new Runnable() {
            @Override
            public void run() {
                boolean changed = false;
                try {
                    changed = sync(app);
                } catch (Throwable th) {
                    Log.w(K.TAG, "LiveSync 失败", th);
                } finally {
                    synchronized (LiveSync.class) {
                        running = false;
                    }
                }
                if (changed && onChanged != null) {
                    onChanged.run();
                }
            }
        }, "LiveSync");
        thread.setDaemon(true);
        thread.start();
    }

    private static boolean sync(Context context) {
        boolean changed = false;
        long[] remote = remoteMtimes();
        if (remote != null) {
            if (remote[0] > 0 && remote[0] != sysRuleMtime) {
                String json = readPath(K.RULES);
                if (json == null) {
                    json = RootShell.read(K.RULES);
                }
                if (json != null && json.startsWith("{")) {
                    // 不能直接覆盖：系统侧那份是 Hook 用 Rules.toJson() 整份重写的，
                    // 它不知道「包分组」（group = "pkg:<packId>"）和 disabledGroups，
                    // 直接盖回来会把分组抹掉 —— 分组一没，包卸载的 C3 判据就永远不成立，
                    // 规则装得进去却删不掉。这里只把 App 独有的字段合回来。
                    RulesRepo.saveSnapshot(context, MirrorMerge.mergeWithLocal(context, json));
                    sysRuleMtime = remote[0];
                    changed = true;
                }
            }
            if (remote[1] > 0 && remote[1] != sysLogMtime) {
                String history = readPath(K.HISTORY);
                if (history == null) {
                    history = RootShell.read(K.HISTORY);
                }
                if (history != null) {
                    RulesRepo.saveLog(context, history);
                    sysLogMtime = remote[1];
                    changed = true;
                }
            }
        } else {
            // 没 root（或 stat 不可用）：让 hook 侧把最近记录推回来。
            long now = System.currentTimeMillis();
            if (now - lastFallbackMs > FALLBACK_GAP_MS) {
                lastFallbackMs = now;
                RulesRepo.sync(context);
                try {
                    // 推送是异步的，等它落到 BridgeActivity 再让界面重读
                    Thread.sleep(400L);
                } catch (Throwable unused) {
                }
                changed = true;
            }
        }

        // 本地镜像也可能被本进程的界面直接改过（确认框里点了「记住」），
        // 这时系统侧 mtime 可能还没变，但界面同样要重画。
        long ruleLocal = new File(context.getFilesDir(), "rules.json").lastModified();
        if (ruleLocal > 0 && ruleLocal != localRuleMtime) {
            localRuleMtime = ruleLocal;
            changed = true;
        }
        long logLocal = new File(context.getFilesDir(), "log.jsonl").lastModified();
        if (logLocal > 0 && logLocal != localLogMtime) {
            localLogMtime = logLocal;
            changed = true;
        }
        return changed;
    }

    /** 直接读系统侧文件；没有权限返回 null，由调用方退回 su */
    private static String readPath(String path) {
        try {
            File file = new File(path);
            if (!file.exists() || !file.canRead()) {
                return null;
            }
            FileInputStream in = new FileInputStream(file);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.min(file.length(), 1 << 20));
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) > 0) {
                    out.write(buffer, 0, read);
                }
                return out.toString("UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 系统侧两个文件的 mtime（秒）。拿不到返回 null。
     * 一次 su 里跑两条 stat：单独两次 fork 会明显拖慢回到前台的速度。
     */
    private static long[] remoteMtimes() {
        // 先试直读：/data/system/appjump 的权限如果被放宽过，App 自己就能 stat，
        // 完全不用 su（也就不会弹 root 授权框）。
        long directRule = new File(K.RULES).lastModified();
        long directLog = new File(K.HISTORY).lastModified();
        if (directRule > 0 || directLog > 0) {
            return new long[]{directRule, directLog};
        }
        String out = RootShell.exec("stat -c %Y " + K.RULES + " 2>/dev/null; stat -c %Y " + K.HISTORY + " 2>/dev/null");
        if (out == null) {
            return null;
        }
        long[] result = new long[]{0L, 0L};
        int index = 0;
        for (String line : out.split("\n")) {
            String text = line.trim();
            if (text.isEmpty()) {
                continue;
            }
            try {
                result[index] = Long.parseLong(text);
            } catch (Throwable unused) {
                // su 的错误信息会混在 stdout 里，跳过
                continue;
            }
            index++;
            if (index >= result.length) {
                break;
            }
        }
        return index == 0 ? null : result;
    }
}
