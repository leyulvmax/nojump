package com.lyl.nojump.data;

import com.lyl.nojump.core.Rules;

import java.util.ArrayList;
import java.util.List;

/**
 * 规则包流程的存储/派发适配器（v15 §12.1）。
 *
 * <p>生产实现走 {@code RulesRepo} / {@code RuleOps}；测试实现走 {@code MemPackIo}
 * （内存 + 故障注入）。安装器只依赖这个接口，因此"事务第几步失败"可以在测试里
 * 逐点注入，而不需要真的把文件写坏。
 *
 * <p><b>观测边界</b>（§11.1，必须写在接口上，否则调用方一定会夸大）：
 * {@link #dispatch} 只能回答"本应用调用派发入口时有没有抛异常"。
 * 它<b>不能</b>回答 RuleOps 内部是否成功、system_server 是否收到、规则是否落盘、
 * 是否生效 —— RuleOps.apply 全 catch 吞异常只写 Diag，所以"调用返回了"
 * 既可能是成功，也可能是被吞掉的失败。
 */
public interface PackIo {

    String readRules();

    boolean writeRules(String text);

    String readMeta();

    boolean writeMeta(String text);

    String readTxn();

    boolean writeTxn(String text);

    void clearTxn();

    String readSysq();

    boolean writeSysq(String text);

    /** 整份原子替换 sysq（§6.4 ④ 的载体）。 */
    boolean writeSysqAtomic(String text);

    /**
     * 派发一个条目的 DEL 段与 ADD 段（先 del 后 add，各自保持传入顺序）。
     *
     * <p><b>不在这里发 SYNC</b>：SYNC 是<b>批级</b>的，由 {@link #sync()} 在批尾调用一次
     * （§6.5.7 阶段二）。把它塞进 dispatch 就等于回到 v8 的逐条 SYNC，第八轮 P1-2 已否决。
     *
     * <p>del 与 add 都为空时<b>不会被调用</b>（§6.7 的派发次数口径）。
     *
     * @return 本次调用中<b>抛异常的次数</b>（≤ del.size()+add.size()）；全部正常返回 0。
     *         实现必须"一条抛了继续发下一条"，因为 §6.4 的三条禁令之 3 要求单条目内
     *         尽力完成 —— 抛异常只影响本条目的 applied 判定，不打断剩余项。
     */
    int dispatch(List<Rules.Rule> del, List<Rules.Rule> add);

    /**
     * 批尾一次 SYNC（OP_SYNC，按当前完整镜像补齐）。
     *
     * @return 只有"这次调用没向调用方抛异常"为 true。
     *         <b>不表示</b>系统侧同步成功、已接收、已写盘或已可见（§6.4 观测边界）。
     */
    boolean sync();

    /** 批次报告（§12.1）。字段语义见各注释，三层不得互相替代。 */
    final class DispatchReport {
        /** 按 seq 升序；只含实际处理过的条目（含被 break 的那条）。 */
        public final List<EntryReport> entries = new ArrayList<EntryReport>();
        /** 本次调用传入的 currentSeq（原样）。 */
        public long currentSeq;
        /** 本轮是否真的处理到它（全 stale 跳过也算 true）。 */
        public boolean currentProcessed;
        /** 因失败停止时的 seq；正常走完为 -1。 */
        public long stoppedAtSeq = -1;
        /** == (stoppedAtSeq == -1)；<b>不表示</b>"调用无异常"。 */
        public boolean loopCompleted = true;
        /** 接续轮数 1..MAX_ROUNDS。 */
        public int rounds = 1;
        /** 是否因达 MAX_ROUNDS 主动停止（剩余仍 QUEUED）。 */
        public boolean roundsCapped;
        /** Σ entries[].attemptedCount + (syncIssued ? 1 : 0)。 */
        public int attemptedCount;
        /** 含 SYNC 那一次的异常。 */
        public int callExceptionCount;
        /** 轮内串联下标（DEL 段在前、ADD 段在后、SYNC 最后）。 */
        public final List<Integer> failedIndexes = new ArrayList<Integer>();
        /** 本批是否发过 SYNC（整批最多一次）。 */
        public boolean syncIssued;
        /**
         * 只表示"调用方观测到本次 SYNC 没有抛异常"（未发时为 false = 不适用）。
         * <b>不表示</b>系统侧同步成功、已接收或已可见。
         */
        public boolean syncOk;
        public final List<String> notes = new ArrayList<String>();

        public boolean hasException() {
            return callExceptionCount > 0;
        }
    }

    /** 单条报告（§12.1）。 */
    final class EntryReport {
        public long seq;
        /** n(e) = del + add（不含 SYNC）。 */
        public int attemptedCount;
        public int callExceptionCount;
        /** DEL/ADD 已发出（或全 stale 判定完成）。 */
        public boolean applied;
        /** 阶段三是否已成功置 SENT。 */
        public boolean sentStatePersisted;
        /** 被 S2 跳过的 del 项（key_recreated）。 */
        public final List<String> skippedKeys = new ArrayList<String>();
        /** R_DISPATCH_ATTEMPTED / _PARTIAL / _STATE_PENDING / R_STALE_SKIPPED /
         *  R_APPLIED_AWAITING_BATCH。 */
        public String result;
        public final List<String> notes = new ArrayList<String>();
    }
}
