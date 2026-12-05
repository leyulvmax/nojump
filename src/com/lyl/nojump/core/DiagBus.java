package com.lyl.nojump.core;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 跳转诊断事件总线。
 *
 * 和 {@link Diag} 的分工：
 * <ul>
 *   <li>Diag 是「一段人看的文字」，同步写 diag.txt，调用点几乎都在 ActivityStarter 的
 *       binder 线程上 —— 它本身就是热路径同步 I/O，只是量小没人管。</li>
 *   <li>DiagBus 是「一条可解析的事件」，走有界队列 + 独立线程批量落盘，热路径只做
 *       offer。诊断模式因此可以放开记，也不会把启动拖慢。</li>
 * </ul>
 *
 * 硬约束（任何一条破掉都可能让 system_server 卡住）：
 * <ol>
 *   <li>关闭时热路径只有一次 volatile 读，不构造对象、不拼字符串；</li>
 *   <li>队列有界，满了丢最旧并计数，绝不无限增长；</li>
 *   <li>不持有任何业务锁，不从写线程回调业务代码；</li>
 *   <li>任何异常一律吞掉 —— 诊断死掉可以，启动流程不能停（fail-open）。</li>
 * </ol>
 */
public final class DiagBus {

    /** 单文件上限，超过就轮转到 .1（覆盖旧的那份） */
    private static final long MAX_BYTES = 1048576L;
    /** 队列上限：正常一次复现几十条，2048 是给「狂点 + 多应用并发」留的余量 */
    private static final int QUEUE_CAP = 2048;
    /** 一批最多写这么多条，剩下的下一轮 */
    private static final int BATCH = 64;
    /** meta.json 的最小重写间隔：界面上的计数晚几秒无感，省下的是一次文件打开 */
    private static final long META_MS = 5000L;

    private static final ArrayBlockingQueue<Ev> QUEUE = new ArrayBlockingQueue<Ev>(QUEUE_CAP);
    private static final AtomicLong DROPPED = new AtomicLong();
    private static final AtomicLong WRITTEN = new AtomicLong();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static volatile boolean on = false;
    private static volatile boolean started = false;
    private static volatile long lastTs = 0L;
    private static volatile long lastMeta = 0L;
    private static final String SID = newSid();

    private DiagBus() {
    }

    /** 会话 id：进程启动时随机生成，用来把一次复现里的事件串起来；不含任何设备信息 */
    private static String newSid() {
        try {
            byte[] b = new byte[4];
            new SecureRandom().nextBytes(b);
            StringBuilder sb = new StringBuilder(8);
            for (byte v : b) {
                sb.append(Character.forDigit((v >> 4) & 0xF, 16));
                sb.append(Character.forDigit(v & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable unused) {
            return "00000000";
        }
    }

    public static boolean enabled() {
        return on;
    }

    /**
     * 开关。只在系统侧（RuleOps 应用配置时）调用；App 进程里打开没有意义，
     * 因为热路径根本不在那个进程。
     */
    public static void setEnabled(boolean z) {
        on = z;
        if (z) {
            ensureStarted();
        }
    }

    public static void setEnabledFromConfig(boolean z) {
        on = z;
        if (z) {
            ensureStarted();
        }
    }

    public static String sid() {
        return SID;
    }

    public static long dropped() {
        return DROPPED.get();
    }

    public static long written() {
        return WRITTEN.get();
    }

    public static long lastTs() {
        return lastTs;
    }

    /** 取一条事件的编号；只在 on 为 true 时调用 */
    public static int nextSeq() {
        return SEQ.incrementAndGet();
    }

    /**
     * 提交一条事件。**调用方必须已经在 on 为 true 的分支里**，否则等于白构造。
     * 队列满时丢最旧的一条 —— 排障时最近的事件比最早的有用。
     */
    public static void submit(Ev ev) {
        if (ev == null) {
            return;
        }
        try {
            if (!QUEUE.offer(ev)) {
                // 满了：扔掉队首给新的让位，并记账。丢掉多少必须能被界面读出来，
                // 否则用户看到「事件不连续」会以为是 Hook 漏了。
                if (QUEUE.poll() != null) {
                    DROPPED.incrementAndGet();
                }
                if (!QUEUE.offer(ev)) {
                    DROPPED.incrementAndGet();
                }
            }
            lastTs = ev.ts;
            // 只在开着的时候拉线程：关闭状态下 submit 不该启动任何东西
            // （单测也会在关闭状态下灌队列，验证丢弃计数）
            if (on) {
                ensureStarted();
            }
        } catch (Throwable unused) {
        }
    }

    private static synchronized void ensureStarted() {
        if (started) {
            return;
        }
        started = true;
        try {
            Thread t = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "AppJumpDiag");
            t.setDaemon(true);
            t.start();
        } catch (Throwable unused) {
        }
    }

    private static void loop() {
        ArrayList<Ev> batch = new ArrayList<Ev>(BATCH);
        while (true) {
            try {
                // take() 而不是 poll(2s)：空闲时线程真正挂起，一次定时唤醒都没有。
                // 默认开启后这个线程会伴随整个开机周期，2 秒一次的轮询没必要。
                Ev first = QUEUE.take();
                if (first == null) {
                    continue;
                }
                batch.clear();
                batch.add(first);
                QUEUE.drainTo(batch, BATCH - 1);
                flush(batch);
            } catch (InterruptedException unused) {
                return;
            } catch (Throwable th) {
                // 写失败就丢这一批：宁可少几条事件，也不能让线程带着异常退出后无限空转
                try {
                    LogSink.error("DiagBus.loop", th);
                } catch (Throwable unused2) {
                }
            }
        }
    }

    private static File dir() {
        return new File(K.DIAG_DIR);
    }

    private static void flush(ArrayList<Ev> batch) {
        try {
            File d = dir();
            if (!d.exists() && !d.mkdirs()) {
                return;
            }
            File f = new File(d, "events.jsonl");
            if (f.length() > MAX_BYTES) {
                File old = new File(d, "events.1.jsonl");
                if (old.exists()) {
                    old.delete();
                }
                f.renameTo(old);
            }
            StringBuilder sb = new StringBuilder(batch.size() * 220);
            for (int i = 0; i < batch.size(); i++) {
                sb.append(batch.get(i).json()).append('\n');
            }
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, true), StandardCharsets.UTF_8);
            try {
                w.write(sb.toString());
            } finally {
                try {
                    w.close();
                } catch (Throwable unused) {
                }
            }
            WRITTEN.addAndGet(batch.size());
            // meta 只是给界面看「写了多少、丢了多少」，没必要每批都重写一遍文件。
            // 5 秒一次足够，省掉一半的 open/write/close。
            long now = System.currentTimeMillis();
            if (now - lastMeta > META_MS) {
                lastMeta = now;
                writeMeta(d);
            }
        } catch (Throwable unused) {
        }
    }

    /**
     * 计数单独存一个小文件。界面要显示「丢弃了多少」，只能从这里读 ——
     * 事件文件本身只存事件，不掺 meta 行，解析逻辑才能保持「一行一条」。
     */
    private static void writeMeta(File d) {
        try {
            String s = "{\"sid\":\"" + SID + "\",\"written\":" + WRITTEN.get()
                    + ",\"dropped\":" + DROPPED.get() + ",\"lastTs\":" + lastTs + "}";
            File f = new File(d, "meta.json");
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f, false), StandardCharsets.UTF_8);
            try {
                w.write(s);
            } finally {
                try {
                    w.close();
                } catch (Throwable unused) {
                }
            }
        } catch (Throwable unused) {
        }
    }

    /** 清空：只清事件与计数，开关状态保持不动 */
    public static void clear() {
        try {
            File d = dir();
            new File(d, "events.jsonl").delete();
            new File(d, "events.1.jsonl").delete();
            new File(d, "meta.json").delete();
            DROPPED.set(0L);
            WRITTEN.set(0L);
            lastTs = 0L;
            SEQ.set(0);
        } catch (Throwable unused) {
        }
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\n' || c == '\r') {
                sb.append(' ');
            } else if (c == '"') {
                sb.append("\\\"");
            } else if (c == '\\') {
                sb.append("\\\\");
            } else if (c < ' ') {
                sb.append(' ');
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /**
     * 一条事件。字段刻意做成扁平 public 的：热路径上只做赋值，不做 getter 链。
     * 没有 Intent、Bundle、Class 之类的引用 —— 那会把整个启动请求钉在内存里。
     */
    public static final class Ev {
        public long ts;
        public int seq;
        /** 事件类型，见 Doc: hook_enter / request_parsed / decision_ask … */
        public String ev = "";
        /** 观测通道：act = ActivityStarter，svc = ActiveServices，pending = PendingIntent 来源 */
        public String ch = "act";
        public String caller = "";
        public int uid;
        public String target = "";
        public String comp = "";
        public String act = "";
        public String action = "";
        public String pkg = "";
        public String scheme = "";
        public String host = "";
        public String mime = "";
        public String decision = "";
        public String reason = "";
        /** 过滤类别（same-app / chooser / share / delegated / system-app …），便于界面聚合 */
        public String filter = "";
        /** token 状态：valid / consumed / expired / invalid，绝不写原文 */
        public String token = "";
        public String err = "";
        /** PendingIntent 的 creator 包名（能拿到时），这是判断「谁真正发起的」关键 */
        public String creator = "";
        public int flags;
        public boolean explicit;
        public boolean resolved;

        public String json() {
            StringBuilder sb = new StringBuilder(240);
            sb.append("{\"t\":").append(ts);
            sb.append(",\"seq\":").append(seq);
            sb.append(",\"sid\":\"").append(DiagBus.SID).append('"');
            sb.append(",\"ev\":\"").append(esc(ev)).append('"');
            sb.append(",\"ch\":\"").append(esc(ch)).append('"');
            sb.append(",\"caller\":\"").append(esc(caller)).append('"');
            sb.append(",\"uid\":").append(uid);
            sb.append(",\"target\":\"").append(esc(target)).append('"');
            sb.append(",\"comp\":\"").append(esc(comp)).append('"');
            sb.append(",\"act\":\"").append(esc(act)).append('"');
            sb.append(",\"action\":\"").append(esc(action)).append('"');
            sb.append(",\"pkg\":\"").append(esc(pkg)).append('"');
            sb.append(",\"scheme\":\"").append(esc(scheme)).append('"');
            sb.append(",\"host\":\"").append(esc(host)).append('"');
            sb.append(",\"mime\":\"").append(esc(mime)).append('"');
            sb.append(",\"flags\":").append(flags);
            sb.append(",\"explicit\":").append(explicit);
            sb.append(",\"resolved\":").append(resolved);
            sb.append(",\"decision\":\"").append(esc(decision)).append('"');
            sb.append(",\"reason\":\"").append(esc(reason)).append('"');
            sb.append(",\"filter\":\"").append(esc(filter)).append('"');
            sb.append(",\"token\":\"").append(esc(token)).append('"');
            sb.append(",\"creator\":\"").append(esc(creator)).append('"');
            sb.append(",\"err\":\"").append(esc(err)).append('"');
            sb.append('}');
            return sb.toString();
        }
    }
}
