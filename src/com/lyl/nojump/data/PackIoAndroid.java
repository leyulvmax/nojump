package com.lyl.nojump.data;

import android.content.Context;
import android.content.Intent;

import com.lyl.nojump.core.K;
import com.lyl.nojump.core.Rules;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.List;

/**
 * 生产实现（v15 §12.1 的"生产适配器"）。
 *
 * <p>四份文件：{@code files/rules.json}（既有镜像，由 RulesRepo 维护）、
 * {@code files/packs/packs.json}、{@code files/packs/sysq.json}、{@code files/packs/txn.json}。
 *
 * <p><b>派发就是发 Intent</b>：与 {@code RulesRepo.addRule} 走同一条链路（ACTION_RULE +
 * BridgeActivity），所以"调用成功"只等于 {@code startActivity} 没抛异常 —— 这正是
 * §6.4 观测边界说的那件事，不多不少。这里没有回执、没有 system_server 的答复。
 *
 * <p><b>不写 log.jsonl、不碰 diag</b>：派发的痕迹由 Hook 侧自己记，App 侧再记一遍只会
 * 出现两份互相矛盾的账。
 */
public final class PackIoAndroid implements PackIo {

    private final File filesDir;
    private final Context context;

    public PackIoAndroid(Context context) {
        this.context = context.getApplicationContext() == null
                ? context : context.getApplicationContext();
        this.filesDir = this.context.getFilesDir();
    }

    private File metaFile() {
        return new File(new File(filesDir, PackMeta.BASE_DIR), "packs.json");
    }

    private File sysqFile() {
        return new File(new File(filesDir, PackMeta.BASE_DIR), "sysq.json");
    }

    private File txnFile() {
        return new File(new File(filesDir, PackMeta.BASE_DIR), "txn.json");
    }

    private File rulesFile() {
        return new File(filesDir, "rules.json");
    }

    // ---------------------------------------------------------------- 读

    /**
     * 镜像以 {@code files/rules.json} 为准；文件不存在/不是 JSON 时回退到
     * {@link RulesRepo#load}（它还会看 prefs 兜底、再回退到 defaults）。
     * 不能在这里返回空串 —— 那会让事务把 before 当成"零条规则"，
     * 于是回滚写回就把用户规则清空了。
     */
    public String readRules() {
        String s = read(rulesFile());
        if (s == null || !s.startsWith("{")) {
            return RulesRepo.load(context).toJson();
        }
        return s;
    }

    public String readMeta() {
        return read(metaFile());
    }

    public String readTxn() {
        return read(txnFile());
    }

    public String readSysq() {
        return read(sysqFile());
    }

    // ---------------------------------------------------------------- 写

    public boolean writeRules(String text) {
        return write(rulesFile(), text);
    }

    public boolean writeMeta(String text) {
        return write(metaFile(), text);
    }

    public boolean writeTxn(String text) {
        return write(txnFile(), text);
    }

    public void clearTxn() {
        try {
            File f = txnFile();
            if (f.exists()) {
                f.delete();
            }
        } catch (Throwable ignored) {
        }
    }

    public boolean writeSysq(String text) {
        return write(sysqFile(), text);
    }

    /**
     * 整份原子替换（§6.4 ④）：先写 .tmp，再 rename。
     *
     * <p>rename 在同一目录内是原子的；不这么做就会出现"写到一半断电 -> sysq 半截 JSON"，
     * 而 sysq 是派发顺序的唯一权威。
     */
    public boolean writeSysqAtomic(String text) {
        File dst = sysqFile();
        File tmp = new File(dst.getParentFile(), "sysq.json.tmp");
        if (!write(tmp, text)) {
            return false;
        }
        try {
            if (dst.exists() && !dst.delete()) {
                return false;
            }
            return tmp.renameTo(dst);
        } catch (Throwable th) {
            return false;
        }
    }

    // ---------------------------------------------------------------- 派发

    /**
     * 逐条发 Intent。<b>一条抛了继续发下一条</b>（§6.4 三条禁令之 3）。
     *
     * @return 抛异常的次数。注意：0 只表示"都交出去了"，不表示 system_server 收到。
     */
    public int dispatch(List<Rules.Rule> del, List<Rules.Rule> add) {
        int exc = 0;
        for (int i = 0; i < del.size(); i++) {
            if (!sendDel(del.get(i))) {
                exc++;
            }
        }
        for (int i = 0; i < add.size(); i++) {
            if (!sendAdd(add.get(i))) {
                exc++;
            }
        }
        return exc;
    }

    /**
     * 批尾一次 SYNC（OP_SYNC 让系统侧按当前完整镜像补齐）。
     *
     * <p><b>必须附上镜像正文</b>：Hook 侧的 {@code OP_SYNC} 分支只做
     * {@code mergeMirror(EXTRA_RULES)}，没带正文就是空转（merged=0）。
     * 带上之后系统侧才会把 {@code group = "pkg:<packId>"} 一起落盘 —— 否则系统侧那份
     * rules.json 里一条 group 都没有，LiveSync 一拉回来，包分组就没了。
     */
    public boolean sync() {
        try {
            Intent it = op(K.OP_SYNC);
            it.putExtra(K.EXTRA_RULES, readRules());
            context.startActivity(it);
            return true;
        } catch (Throwable th) {
            return false;
        }
    }

    private boolean sendDel(Rules.Rule r) {
        try {
            Intent it = op(K.OP_DEL_RULE);
            // 载荷照抄镜像字段，一个都不重新计算（§6.4 / B4）：
            // 不调 canonicalAct、不用 PackCond.key 反构 —— 系统侧是精确 String 相等。
            it.putExtra(K.EXTRA_OP_SRC, r.src);
            it.putExtra(K.EXTRA_OP_DST, r.dst);
            it.putExtra(K.EXTRA_OP_HOST, r.host);
            it.putExtra(K.EXTRA_OP_ACT, r.act);
            context.startActivity(it);
            return true;
        } catch (Throwable th) {
            return false;
        }
    }

    private boolean sendAdd(Rules.Rule r) {
        try {
            Intent it = op(K.OP_ADD_RULE);
            it.putExtra(K.EXTRA_OP_SRC, r.src);
            it.putExtra(K.EXTRA_OP_DST, r.dst);
            it.putExtra(K.EXTRA_OP_HOST, r.host);
            it.putExtra(K.EXTRA_OP_ACT, r.act);
            it.putExtra(K.EXTRA_OP_ALLOW, r.allow);
            context.startActivity(it);
            return true;
        } catch (Throwable th) {
            return false;
        }
    }

    /** 与 RulesRepo.op() 逐字段一致（那份是 private，不能复用，只能照抄）。 */
    private static Intent op(String str) {
        Intent intent = new Intent(K.ACTION_RULE);
        intent.setPackage(K.OWN);
        intent.setClassName(K.OWN, K.BRIDGE);
        intent.putExtra(K.EXTRA_OP, str);
        intent.addFlags(268500992);
        intent.addFlags(524288);
        return intent;
    }

    // ---------------------------------------------------------------- 文件

    private static String read(File f) {
        if (f == null || !f.isFile()) {
            return "";
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return new String(bos.toByteArray(), "UTF-8");
        } catch (Throwable th) {
            return "";
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static boolean write(File f, String text) {
        if (f == null) {
            return false;
        }
        File parent = f.getParentFile();
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            return false;
        }
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(f, false);
            out.write(text == null ? new byte[0] : text.getBytes("UTF-8"));
            out.flush();
            return true;
        } catch (Throwable th) {
            return false;
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
