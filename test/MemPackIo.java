import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.PackCond;
import com.lyl.nojump.data.PackIo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 内存版 {@link PackIo}（v15 §12.1 的 MemPackIo）：四份文件都在字段里，带故障注入。
 *
 * <p>它的存在意义只有两个：① 让 §6.4 的 ①-⑧ 可以在 JVM 里逐点注入"第几步失败"；
 * ② 记录 <b>派发调用的有序序列</b>，让 T145/T148/T163 这类"顺序"断言有东西可断言
 * （§6.5.7 明确要求：不允许在测试里自己排序再断言，那样测的是测试代码）。
 *
 * <p>调用日志 {@link #calls} 的格式固定为 {@code DEL <key>} / {@code ADD <key>} / {@code SYNC}，
 * 顺序就是真实调用顺序。
 */
public final class MemPackIo implements PackIo {

    public String rules = "";
    public String meta = "";
    public String txn = "";
    public String sysq = "";

    /** 真实调用序列（DEL/ADD/SYNC），断言顺序就靠它。 */
    public final List<String> calls = new ArrayList<String>();
    /** 实际交给 dispatch 的 add 规则（原样引用），用来断言 payload 没被折叠。 */
    public final List<Rules.Rule> dispatchedAdds = new ArrayList<Rules.Rule>();

    public int dispatchCalls = 0;
    public int syncCalls = 0;

    // ---------------- 故障注入 ----------------

    public boolean failWriteRules = false;
    public boolean failWriteMeta = false;
    /** ④ 的整份原子替换失败 -> 期望 R_IO_SYSQ + 回滚。 */
    public boolean failWriteSysqAtomic = false;
    /** 阶段三 markSent 落盘失败 -> 期望 R_DISPATCH_STATE_PENDING。 */
    public boolean failWriteSysq = false;
    public boolean failSync = false;
    /** 整个 dispatch 直接抛异常（适配器自己炸了）。 */
    public boolean throwOnDispatch = false;
    /** 让 clearTxn() 变成空操作：用来模拟"⑤ 写完就断电"，把 txn 留到 recover() 里。 */
    public boolean keepTxnOnClear = false;

    /** 全局第 N 条（从 0 计）DEL/ADD 抛异常；用 {@link #dispatchStep} 计数。 */
    public final Set<Integer> failAtStep = new HashSet<Integer>();
    public int dispatchStep = 0;

    // ---------------- 读 ----------------

    public String readRules() {
        return rules;
    }

    public String readMeta() {
        return meta;
    }

    public String readTxn() {
        return txn;
    }

    public String readSysq() {
        return sysq;
    }

    // ---------------- 写 ----------------

    public boolean writeRules(String text) {
        if (failWriteRules) {
            return false;
        }
        rules = text;
        return true;
    }

    public boolean writeMeta(String text) {
        if (failWriteMeta) {
            return false;
        }
        meta = text;
        return true;
    }

    public boolean writeTxn(String text) {
        txn = text;
        return true;
    }

    public void clearTxn() {
        if (!keepTxnOnClear) {
            txn = "";
        }
    }

    public boolean writeSysq(String text) {
        if (failWriteSysq) {
            return false;
        }
        sysq = text;
        return true;
    }

    public boolean writeSysqAtomic(String text) {
        if (failWriteSysqAtomic) {
            return false;
        }
        sysq = text;
        return true;
    }

    // ---------------- 派发 ----------------

    /**
     * 逐条派发，<b>一条抛了继续发下一条</b>（§6.4 三条禁令之 3 的"单条目内尽力完成"）。
     */
    public int dispatch(List<Rules.Rule> del, List<Rules.Rule> add) {
        dispatchCalls++;
        if (throwOnDispatch) {
            throw new IllegalStateException("注入：dispatch 整体抛异常");
        }
        int exc = 0;
        for (int i = 0; i < del.size(); i++) {
            calls.add("DEL " + PackCond.key(del.get(i)));
            if (failAtStep.contains(dispatchStep)) {
                exc++;
            }
            dispatchStep++;
        }
        for (int i = 0; i < add.size(); i++) {
            dispatchedAdds.add(add.get(i));
            calls.add("ADD " + PackCond.key(add.get(i)));
            if (failAtStep.contains(dispatchStep)) {
                exc++;
            }
            dispatchStep++;
        }
        return exc;
    }

    public boolean sync() {
        syncCalls++;
        calls.add("SYNC");
        return !failSync;
    }
}
