package com.lyl.nojump.data;

import com.lyl.nojump.core.Rules;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 规则包安装器（v15 §5、§6.4、§6.5.7）。
 *
 * <p>这里是整条数据安全链的落点。三条边界先写死，后面每一段实现都受它约束：
 *
 * <ol>
 *   <li><b>观测边界</b>（§6.4）：{@link PackIo#dispatch} 只回答"调用有没有抛异常"。
 *       它不回答 RuleOps 内部是否成功、system_server 是否收到、规则是否落盘或生效。
 *       所以本类里任何 "ok" / "sent" 都只是<b>调用层</b>的事实。</li>
 *   <li><b>顺序</b>（P0/P1/P2/P3）：DEL/ADD 的<b>调用顺序</b>严格按 seq 升序，前一条
 *       applied 且无异常才做下一条；批尾<b>一次</b> SYNC；不承诺逐条可见性隔离。</li>
 *   <li><b>删除授权</b>（§5.11）：DEL 的合法性在 T0（提交前）用 DelProof 冻结，
 *       T1（派发时）只验证明 + 抑制条件，<b>不再</b>回查 packs/owned。</li>
 * </ol>
 */
public final class PackInstaller {

    // ---------------------------------------------------------------- Result 码（§15.2）

    public static final String R_NO_CHANGE = "R_NO_CHANGE";
    public static final String R_LOCAL_ONLY = "R_LOCAL_ONLY";
    public static final String R_LOCAL_COMMITTED = "R_LOCAL_COMMITTED";
    public static final String R_QUEUED = "R_QUEUED";
    public static final String R_DISPATCH_ATTEMPTED = "R_DISPATCH_ATTEMPTED";
    public static final String R_DISPATCH_PARTIAL = "R_DISPATCH_PARTIAL";
    public static final String R_DISPATCH_STATE_PENDING = "R_DISPATCH_STATE_PENDING";
    public static final String R_APPLIED_AWAITING_BATCH = "R_APPLIED_AWAITING_BATCH";
    public static final String R_STALE_SKIPPED = "R_STALE_SKIPPED";
    public static final String R_QUEUE_FULL = "R_QUEUE_FULL";
    public static final String R_PACK_BUSY = "R_PACK_BUSY";
    public static final String R_ROLLED_BACK = "R_ROLLED_BACK";
    public static final String R_ROLLBACK_FAILED = "R_ROLLBACK_FAILED";
    public static final String R_CONFLICT = "R_CONFLICT";
    public static final String R_IO_FAIL = "R_IO_FAIL";
    public static final String R_IO_SYSQ = "R_IO_SYSQ";
    public static final String R_IO_RULES = "R_IO_RULES";
    public static final String R_IO_META = "R_IO_META";
    public static final String R_IO_TXN = "R_IO_TXN";
    public static final String R_DEL_PROOF_INVALID = "R_DEL_PROOF_INVALID";

    /** 接续轮上限（§6.5.7 步骤 6）。正常使用一轮就空，超了就交还锁让排队的调用者接手。 */
    public static final int MAX_ROUNDS = 3;

    /**
     * 派发互斥（§6.5.7）。公平锁；不进 sysq、不跨进程。
     *
     * <p>用"检测 + 抛异常"而不是依赖 ReentrantLock 的重入语义：同线程重入会拿到锁，
     * 造成两个逻辑实例嵌套执行，顺序就不再有保证。
     */
    private static final ReentrantLock DRAIN_LOCK = new ReentrantLock(true);

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private PackInstaller() {
    }

    // ---------------------------------------------------------------- 预览（§5.2）

    /** 预览结果。只描述"会发生什么"，不写任何文件。 */
    public static final class InstallPreview {
        /** 本次会写进镜像的条目（按包内顺序）。 */
        public final List<Rules.Rule> willInstall = new ArrayList<Rules.Rule>();
        /** 同 key 同 allow：已经在镜像里，不重复写。 */
        public final List<Rules.Rule> dup = new ArrayList<Rules.Rule>();
        /** 同 key 不同 allow：保留本机，列出来让用户看。 */
        public final List<Rules.Rule> conflict = new ArrayList<Rules.Rule>();
        /** 被解析器拒掉的条目（原样带过来，页面上显示错误码）。 */
        public final List<PackSpec.Rejected> rejected = new ArrayList<PackSpec.Rejected>();
        /** 最终写入形态含 '*' 的条数。 */
        public int wildcardCount;
        /** 镜像里 act 为空、被跳过的无效规则条数（§4.4.7 E2）。 */
        public int invalidSkipped;

        public int total() {
            return willInstall.size() + dup.size() + conflict.size();
        }
    }

    /**
     * 只读预览：算出"装下去会新增 / 重复 / 冲突 / 被拒"各多少条。
     *
     * <p>判重与冲突全部走 {@link PackCond#key}（host 恒 "*"、act 折叠、不含 allow），
     * 与本设计其它地方同一口径；不用 {@code Rules.Rule.key()}（它含 allow 与真实 host，
     * 用它判重会出现"预览说没重复，装完两条都在"）。
     *
     * <p>本方法<b>不写盘、不建目录、不写 txn</b>，因此可以在 UI 线程调用，
     * 也可以在用户还没点"安装"时反复调用。
     */
    public static InstallPreview preview(Rules mirror, PackSpec.Parsed parsed) {
        InstallPreview out = new InstallPreview();
        if (parsed == null) {
            return out;
        }
        out.rejected.addAll(parsed.rejected);
        if (mirror == null) {
            mirror = new Rules();
        }

        for (int i = 0; i < mirror.rules.size(); i++) {
            Rules.Rule r = mirror.rules.get(i);
            if (r.act == null || r.act.isEmpty()) {
                // §4.4.7 E2：镜像里的坏规则不参与判定、不计入 owned、也不去修它
                out.invalidSkipped++;
            }
        }

        for (int i = 0; i < parsed.accepted.size(); i++) {
            Rules.Rule r = parsed.accepted.get(i);
            if (r.act == null || r.act.isEmpty()) {
                // 理论上解析器已经挡住；这里是第二道闸，防将来有人绕过 PackSpec 直接构造
                out.invalidSkipped++;
                continue;
            }
            Rules.Rule same = findByKey(mirror, PackCond.key(r));
            if (same == null) {
                out.willInstall.add(r);
                if (r.act.indexOf('*') >= 0) {
                    out.wildcardCount++;
                }
            } else if (same.allow == r.allow) {
                out.dup.add(r);
            } else {
                out.conflict.add(r);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- 结果

    /** 一次安装/更新/卸载的结果。 */
    public static final class Result {
        public String code;
        /** 本次事务的 seq；未建事务时为 -1。 */
        public final long seq;
        public final int added;
        public final int removed;
        /** drain 的批次报告；未派发时为 null。 */
        public PackIo.DispatchReport report;
        /** 给人看的补充说明（错误细分、冲突原因）。 */
        public String note = "";

        Result(String code, long seq, int added, int removed) {
            this.code = code;
            this.seq = seq;
            this.added = added;
            this.removed = removed;
        }

        /** 本地两份是否已提交（不代表系统侧任何事）。 */
        public boolean committed() {
            return R_NO_CHANGE.equals(code) || R_LOCAL_ONLY.equals(code)
                    || R_LOCAL_COMMITTED.equals(code) || R_QUEUED.equals(code)
                    || R_DISPATCH_ATTEMPTED.equals(code) || R_DISPATCH_PARTIAL.equals(code)
                    || R_DISPATCH_STATE_PENDING.equals(code)
                    || R_APPLIED_AWAITING_BATCH.equals(code)
                    || R_STALE_SKIPPED.equals(code);
        }
    }

    private static Result fail(String code, String note) {
        Result r = new Result(code, -1, 0, 0);
        r.note = note;
        return r;
    }

    // ---------------------------------------------------------------- 安装 / 更新（§5.2、§5.4）

    /**
     * 安装一个规则包。
     *
     * <p>已存在同 packId 时按"更新"语义走 §5.4：遍历全部 oldOwned，只有 EFFECTIVE
     * 且不在新集合里的才删。从用户视角"同一个包再装一次"就是升级。
     */
    public static Result install(PackIo io, PackSpec.Parsed parsed, String packId,
                                 String name, int packVersion, String at) {
        if (io == null || parsed == null) {
            return fail(R_IO_FAIL, "参数为空");
        }
        if (busy(io)) {
            return fail(R_PACK_BUSY, "上一个操作尚未收尾（txn 仍在）");
        }

        Rules before = readRules(io);
        PackStore.Store meta = readMeta(io);
        PackSysQueue.Queue q = readQueue(io);

        InstallPreview pv = preview(before, parsed);
        PackStore.Pack old = meta.find(packId);

        List<Rules.Rule> adds = new ArrayList<Rules.Rule>();
        for (int i = 0; i < pv.willInstall.size(); i++) {
            adds.add(withGroup(pv.willInstall.get(i), groupOf(packId)));
        }

        List<Rules.Rule> dels = new ArrayList<Rules.Rule>();
        if (old != null) {
            // newSet 必须取**解析后的全集**，不能用 adds。
            // adds 只是"镜像里还没有的"，用它当新集合会把"上一版就已经是自己的规则"
            // 判成"不在新集合里"从而删掉 —— 重复安装一次就把规则清了。
            Set<String> newKeys = new HashSet<String>();
            for (int i = 0; i < parsed.accepted.size(); i++) {
                newKeys.add(PackCond.key(parsed.accepted.get(i)));
            }
            for (int i = 0; i < old.rules.size(); i++) {
                PackStore.Record e = old.rules.get(i);
                if (!PackStore.deletable(e, before, groupOf(packId))) {
                    continue;                       // 非 EFFECTIVE：进 detached，永不进 sysDel
                }
                if (newKeys.contains(e.key())) {
                    continue;
                }
                Rules.Rule r = PackStore.findByKey(before, e.key());
                if (r != null) {
                    dels.add(r);
                }
            }
        }

        if (adds.isEmpty() && dels.isEmpty()) {
            Result r = new Result(R_NO_CHANGE, -1, 0, 0);
            r.note = "没有需要改动的内容";
            return r;
        }

        Rules after = deriveRules(before, dels, adds);
        // seq 必须**先**算：newInstallSeq 要写进 packs.json，而它也是 §6.3.1 的 seq 来源之一。
        // 先 deriveMeta 再算 seq 会让新包的 installSeq 恒为 0（真机实测踩到过）。
        long seq = nextSeq(q, meta);
        PackStore.Store metaAfter = deriveMeta(meta, packId, name, packVersion, at, seq, adds, dels);

        return runTxn(io, old == null ? "install" : "update", packId, seq,
                before, after, meta, metaAfter, dels, adds, at);
    }

    /**
     * 卸载一个规则包（§5.5）。
     *
     * <p>删除集 = owned 中仍满足 C1∧C2∧C3∧C4 的规则。<b>只删这些</b>：
     * 用户改了 allow 或改了 group 的那些一律不动（那是"脱离"，不是"遗弃"）。
     */
    public static Result uninstall(PackIo io, String packId, String at) {
        if (io == null || packId == null) {
            return fail(R_IO_FAIL, "参数为空");
        }
        if (busy(io)) {
            return fail(R_PACK_BUSY, "上一个操作尚未收尾（txn 仍在）");
        }

        Rules before = readRules(io);
        PackStore.Store meta = readMeta(io);
        PackSysQueue.Queue q = readQueue(io);

        PackStore.Pack pack = meta.find(packId);
        if (pack == null) {
            return fail(R_CONFLICT, "packs.json 里没有这个包（可能已卸载）");
        }

        List<Rules.Rule> dels = new ArrayList<Rules.Rule>();
        for (int i = 0; i < pack.rules.size(); i++) {
            PackStore.Record e = pack.rules.get(i);
            if (!PackStore.deletable(e, before, groupOf(packId))) {
                continue;                            // D1-D4 任一不成立 -> 不删
            }
            Rules.Rule r = PackStore.findByKey(before, e.key());
            if (r != null) {
                dels.add(r);
            }
        }

        Rules after = deriveRules(before, dels, new ArrayList<Rules.Rule>());
        PackStore.Store metaAfter = PackStore.fromJson(PackStore.toJson(meta));
        PackStore.remove(metaAfter, packId);

        long seq = nextSeq(q, meta);
        return runTxn(io, "uninstall", packId, seq, before, after, meta, metaAfter,
                dels, new ArrayList<Rules.Rule>(), at);
    }

    // ---------------------------------------------------------------- 事务（§6.4 ①-⑧）

    private static Result runTxn(PackIo io, String op, String packId, long seq,
                                 Rules before, Rules after,
                                 PackStore.Store metaBefore, PackStore.Store metaAfter,
                                 List<Rules.Rule> dels, List<Rules.Rule> adds, String at) {

        PackSysQueue.Queue q = readQueue(io);

        // ---- ① 生成 DelProof（用提交前的 before 快照），再算合并 ----
        PackSysQueue.Entry current = new PackSysQueue.Entry(seq, at, packId, op);
        for (int i = 0; i < dels.size(); i++) {
            Rules.Rule r = dels.get(i);
            PackStore.Proof proof = PackStore.proofMake(packId, seq, op, at, r);
            current.del.add(new PackSysQueue.DelItem(clone(r), proof));
        }
        for (int i = 0; i < adds.size(); i++) {
            current.add.add(clone(adds.get(i)));
        }

        PackSysQueue.Plan plan;
        try {
            plan = PackSysQueue.plan(q, current);
        } catch (RuntimeException e) {
            // 非法计划（例如 proof 归属不对）：一份文件都不动
            return fail(R_DEL_PROOF_INVALID, String.valueOf(e.getMessage()));
        }

        String rulesBeforeText = before.toJson();
        String rulesAfterText = after.toJson();
        String metaBeforeText = PackStore.toJson(metaBefore);
        String metaAfterText = PackStore.toJson(metaAfter);
        String rulesAfterSha = sha(rulesAfterText);
        String metaAfterSha = sha(metaAfterText);

        boolean localOnly = plan.queueAfter == null && plan.superseded.isEmpty();

        String txnIntent = txnJson(seq, op, packId, sha(rulesBeforeText), rulesAfterSha,
                sha(metaBeforeText), metaAfterSha, rulesBeforeText, metaBeforeText,
                plan, "INTENT", at);

        if (!io.writeTxn(txnIntent)) {
            return fail(R_IO_TXN, "txn 写不进去（未改动任何规则）");
        }

        // ---- ② 写 rules.json 并读回校验 ----
        if (!io.writeRules(rulesAfterText) || !rulesAfterSha.equals(sha(io.readRules()))) {
            boolean ok = rollback(io, rulesBeforeText, metaBeforeText);
            return fail(ok ? R_ROLLED_BACK : R_ROLLBACK_FAILED,
                    ok ? "rules.json 写后校验失败，已回滚" : "回滚失败，规则可能处于中间状态");
        }

        // ---- ③ 写 packs.json 并读回校验 ----
        if (!io.writeMeta(metaAfterText) || !metaAfterSha.equals(sha(io.readMeta()))) {
            boolean ok = rollback(io, rulesBeforeText, metaBeforeText);
            return fail(ok ? R_ROLLED_BACK : R_ROLLBACK_FAILED,
                    ok ? "packs.json 写后校验失败，已回滚" : "回滚失败，规则可能处于中间状态");
        }

        // ---- ④ 整份原子替换 sysq ----
        for (int i = 0; i < plan.superseded.size(); i++) {
            plan.superseded.get(i).state = PackSysQueue.SUPERSEDED;
        }
        if (plan.queueAfter != null) {
            q.entries.add(plan.queueAfter);
        }
        if (!localOnly && !io.writeSysqAtomic(PackSysQueue.toJson(q))) {
            boolean ok = rollback(io, rulesBeforeText, metaBeforeText);
            io.clearTxn();
            if (!ok) {
                return fail(R_ROLLBACK_FAILED, "sysq 写入失败且回滚失败");
            }
            return fail(R_IO_SYSQ,
                    "sysq 写入失败，已回滚到操作前（不留\"本地已提交、队列没建\"的中间态）");
        }

        // ---- ⑤ txn 转 LOCAL_DONE ----
        io.writeTxn(txnJson(seq, op, packId, sha(rulesBeforeText), rulesAfterSha,
                sha(metaBeforeText), metaAfterSha, rulesBeforeText, metaBeforeText,
                plan, "LOCAL_DONE", at));

        Result out = new Result(R_LOCAL_COMMITTED, seq, adds.size(), dels.size());

        if (localOnly) {
            // 净效果为空：不派发、不发 SYNC（§6.4 ⑥ / T130）。
            // 旧的 QUEUED 也不会被"顺便"推平 —— 留给下一次 drain。
            io.clearTxn();
            out.code = R_LOCAL_ONLY;
            out.note = "本次没有系统规则改动";
            return out;
        }

        // ---- ⑥ 派发：唯一入口 drain（整队、按 seq 升序）----
        PackIo.DispatchReport rep = drain(io, q, seq);
        out.report = rep;
        out.code = resultOf(rep, seq);

        // ---- ⑧ 清 txn（本地两份已提交，剩余由启动 drain 接手）----
        io.clearTxn();
        return out;
    }

    /**
     * 回滚 ②③ 到 before：两份都写回并读回校验。
     *
     * @return 两份都写回成功为 true。失败时必须显示 R_ROLLBACK_FAILED，
     *         <b>禁止</b>显示成功（§6.6 末行）。
     */
    private static boolean rollback(PackIo io, String rulesBeforeText, String metaBeforeText) {
        boolean a = io.writeRules(rulesBeforeText) && sha(rulesBeforeText).equals(sha(io.readRules()));
        boolean b = io.writeMeta(metaBeforeText) && sha(metaBeforeText).equals(sha(io.readMeta()));
        return a && b;
    }

    private static String txnJson(long seq, String op, String packId,
                                  String rulesBeforeSha, String rulesAfterSha,
                                  String metaBeforeSha, String metaAfterSha,
                                  String rulesBefore, String metaBefore,
                                  PackSysQueue.Plan plan, String state, String at) {
        try {
            JSONObject o = new JSONObject();
            o.put("seq", seq);
            o.put("op", op);
            o.put("packId", packId);
            o.put("rulesBeforeSha", rulesBeforeSha);
            o.put("rulesAfterSha", rulesAfterSha);
            o.put("metaBeforeSha", metaBeforeSha);
            o.put("metaAfterSha", metaAfterSha);
            o.put("rulesBefore", rulesBefore);
            o.put("metaBefore", metaBefore);
            o.put("queueAfter",
                    plan.queueAfter == null ? JSONObject.NULL : PackSysQueue.entryJson(plan.queueAfter));
            JSONArray sup = new JSONArray();
            for (int i = 0; i < plan.superseded.size(); i++) {
                PackSysQueue.Entry e = plan.superseded.get(i);
                JSONObject s = new JSONObject();
                s.put("seq", e.seq);
                s.put("delDigest", digestOf(e.del, true));
                s.put("addDigest", digestOf(e.add, false));
                sup.put(s);
            }
            o.put("supersededBefore", sup);
            o.put("state", state);
            o.put("at", at);
            return o.toString();
        } catch (Exception e) {
            throw new IllegalStateException("拼 txn 失败：" + e.getMessage());
        }
    }

    /** 合并前后用于摘要的稳定串：del 只看四元组，add 还要看 allow；排序后取 sha。 */
    static String digestOf(List<?> items, boolean del) {
        List<String> keys = new ArrayList<String>();
        for (int i = 0; i < items.size(); i++) {
            Object it = items.get(i);
            Rules.Rule r = (it instanceof PackSysQueue.DelItem)
                    ? ((PackSysQueue.DelItem) it).key
                    : (Rules.Rule) it;
            keys.add(PackCond.key(r) + (del ? "" : ("|" + r.allow)));
        }
        java.util.Collections.sort(keys);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            sb.append(keys.get(i)).append('\n');
        }
        return sha(sb.toString());
    }

    // ---------------------------------------------------------------- drain（§6.5.7）

    /**
     * 有序派发唯一入口。
     *
     * <p>整队（全部 QUEUED、按 seq 升序），不是"只派发本事务那条"。理由见 §6.5.7 的反例：
     * 只派发本事务会让系统侧的调用序列变成"先 ADD 后 DEL"，与本设计承诺的顺序相反。
     *
     * <p><b>不得在 UI 主线程调</b>（同步阻塞，一次可能要几十次调用）。
     */
    public static PackIo.DispatchReport drain(PackIo io, PackSysQueue.Queue q, long currentSeq) {
        if (DRAIN_LOCK.isHeldByCurrentThread()) {
            throw new IllegalStateException(
                    "drain 不可重入：drain 内部不得再调 drain（§6.5.7）");
        }
        DRAIN_LOCK.lock();
        try {
            return drainLocked(io, q, currentSeq);
        } finally {
            DRAIN_LOCK.unlock();
        }
    }

    private static PackIo.DispatchReport drainLocked(PackIo io, PackSysQueue.Queue q,
                                                     long currentSeq) {
        PackIo.DispatchReport rep = new PackIo.DispatchReport();
        rep.currentSeq = currentSeq;

        int rounds = 0;
        while (true) {
            rounds++;
            rep.rounds = rounds;

            List<PackSysQueue.Entry> list = q.queued();
            if (list.isEmpty()) {
                rep.loopCompleted = true;
                rep.stoppedAtSeq = -1;
                return rep;
            }
            long snapMax = list.get(list.size() - 1).seq;

            // 每轮取一次镜像快照：S2（抑制）与 ADD 复核都以它为准。
            // 事务已经提交完，派发期间镜像不再由本进程改动。
            Rules mirror = readRules(io);
            Set<String> mirrorKeys = keysOf(mirror);

            List<PackSysQueue.Entry> applied = new ArrayList<PackSysQueue.Entry>();
            boolean batchHadAction = false;
            long failedAt = -1;
            boolean proofConflict = false;
            boolean markSentFailed = false;

            // ---- 阶段一：逐条 DEL/ADD，本条不发 SYNC ----
            for (int i = 0; i < list.size(); i++) {
                PackSysQueue.Entry e = list.get(i);
                PackIo.EntryReport er = new PackIo.EntryReport();
                er.seq = e.seq;
                rep.entries.add(er);

                List<Rules.Rule> dels = new ArrayList<Rules.Rule>();
                List<Rules.Rule> adds = new ArrayList<Rules.Rule>();

                // DEL 复核：S1 证明 -> S2 抑制 -> S3 派发
                for (int d = 0; d < e.del.size(); d++) {
                    PackSysQueue.DelItem item = e.del.get(d);
                    if (!proofOk(item, e)) {
                        // S1 失败：不猜，整条转 CONFLICT，停止自动处理
                        er.notes.add("ERR_DEL_PROOF_INVALID");
                        er.result = R_CONFLICT;
                        proofConflict = true;
                        failedAt = e.seq;
                        break;
                    }
                    String k = PackCond.key(item.key);
                    if (mirrorKeys.contains(k)) {
                        // S2：排队期间用户又建了同 key 规则 -> 宁可不删（红线 7）
                        er.skippedKeys.add(k);
                        continue;
                    }
                    dels.add(item.key);
                }
                if (proofConflict) {
                    break;
                }

                // ADD 复核：镜像里该 key 必须已经等于要加的那条（含 allow）
                for (int a = 0; a < e.add.size(); a++) {
                    Rules.Rule want = e.add.get(a);
                    Rules.Rule m = findByKey(mirror, PackCond.key(want));
                    if (m == null || m.allow != want.allow || !sameTuple(m, want)) {
                        er.skippedKeys.add(PackCond.key(want));
                        continue;
                    }
                    adds.add(want);
                }

                er.attemptedCount = dels.size() + adds.size();
                rep.attemptedCount += er.attemptedCount;
                er.applied = true;

                if (dels.isEmpty() && adds.isEmpty()) {
                    // 全部项被复核跳过：不调用派发入口，但算 applied，继续下一条
                    er.notes.add("all stale: 全部项被复核跳过");
                    applied.add(e);
                    if (e.seq == currentSeq) {
                        rep.currentProcessed = true;
                    }
                    continue;
                }

                batchHadAction = true;
                int exc;
                try {
                    exc = io.dispatch(dels, adds);
                } catch (RuntimeException ex) {
                    // 适配器自己炸了：按"这一条一条都没交出去"计
                    exc = er.attemptedCount;
                    er.notes.add("dispatch threw: " + ex.getClass().getSimpleName());
                }
                if (exc < 0) {
                    exc = 0;
                }
                er.callExceptionCount = exc;
                rep.callExceptionCount += exc;

                applied.add(e);
                if (e.seq == currentSeq) {
                    rep.currentProcessed = true;
                }

                if (exc > 0) {
                    // 单条目内已尽力完成；跨条目必须停，否则顺序会反转
                    er.result = R_DISPATCH_PARTIAL;
                    failedAt = e.seq;
                    break;
                }
            }

            // ---- 阶段二：批尾一次 SYNC ----
            if (!proofConflict && failedAt < 0 && batchHadAction) {
                rep.syncIssued = true;
                rep.attemptedCount += 1;
                boolean ok;
                try {
                    ok = io.sync();
                } catch (RuntimeException ex) {
                    ok = false;
                    rep.callExceptionCount += 1;
                }
                rep.syncOk = ok;
                if (!ok) {
                    failedAt = applied.isEmpty() ? -1 : applied.get(applied.size() - 1).seq;
                    rep.notes.add("sync failed");
                }
            }

            // ---- 阶段三：统一置 SENT（仅当批尾成功 / 本批无 SYNC 需求）----
            if (!proofConflict && failedAt < 0 && !applied.isEmpty()) {
                String at = nowStamp();
                for (int i = 0; i < applied.size(); i++) {
                    PackSysQueue.Entry e = applied.get(i);
                    e.state = PackSysQueue.SENT;
                    e.sentAt = at;
                }
                // 一次写入：全成或全不成。SENT 本来就是批级的，逐条写反而会留下
                // "前 k-1 条 SENT、第 k 条 QUEUED" 这种还得额外解释的中间态。
                if (!io.writeSysq(PackSysQueue.toJson(q))) {
                    for (int i = 0; i < applied.size(); i++) {
                        PackSysQueue.Entry e = applied.get(i);
                        e.state = PackSysQueue.QUEUED;
                        e.sentAt = null;
                    }
                    markSentFailed = true;
                    failedAt = applied.get(0).seq;
                    rep.notes.add("markSent failed");
                } else {
                    for (int i = 0; i < applied.size(); i++) {
                        PackIo.EntryReport er = reportOf(rep, applied.get(i).seq);
                        if (er != null) {
                            er.sentStatePersisted = true;
                        }
                    }
                }
            }

            // ---- 每条 Result（§15.2 唯一映射）----
            for (int i = 0; i < rep.entries.size(); i++) {
                PackIo.EntryReport er = rep.entries.get(i);
                if (er.result == null) {
                    er.result = resultOfEntry(rep, er, markSentFailed);
                }
            }

            // ---- 步骤 6：接续轮 ----
            rep.stoppedAtSeq = failedAt;
            rep.loopCompleted = (failedAt < 0);
            if (failedAt >= 0) {
                return rep;
            }
            boolean hasNew = false;
            List<PackSysQueue.Entry> rest = q.queued();
            for (int i = 0; i < rest.size(); i++) {
                if (rest.get(i).seq > snapMax) {
                    hasNew = true;
                    break;
                }
            }
            if (!hasNew) {
                return rep;
            }
            if (rounds >= MAX_ROUNDS) {
                rep.roundsCapped = true;
                rep.notes.add("rounds_capped");
                return rep;
            }
        }
    }

    /**
     * 单条 Result（§15.2）。
     *
     * <p>顺序很重要：R_DISPATCH_PARTIAL 优先于"未 SENT"；R_STALE_SKIPPED
     * <b>只在已置 SENT 时</b>使用（第九轮 P2 第 6 条）。
     */
    private static String resultOfEntry(PackIo.DispatchReport rep, PackIo.EntryReport er,
                                        boolean markSentFailed) {
        if (R_CONFLICT.equals(er.result)) {
            return R_CONFLICT;
        }
        if (er.callExceptionCount > 0) {
            return R_DISPATCH_PARTIAL;
        }
        if (er.sentStatePersisted) {
            if (er.attemptedCount == 0 && !er.skippedKeys.isEmpty()) {
                return R_STALE_SKIPPED;
            }
            return R_DISPATCH_ATTEMPTED;
        }
        if (markSentFailed && rep.syncOk) {
            return R_DISPATCH_STATE_PENDING;
        }
        return R_APPLIED_AWAITING_BATCH;
    }

    private static String resultOf(PackIo.DispatchReport rep, long seq) {
        PackIo.EntryReport er = reportOf(rep, seq);
        if (er == null) {
            // 没轮到自己（前面 break 了）：一个字都没派发
            return R_QUEUED;
        }
        return er.result == null ? R_QUEUED : er.result;
    }

    private static PackIo.EntryReport reportOf(PackIo.DispatchReport rep, long seq) {
        for (int i = 0; i < rep.entries.size(); i++) {
            if (rep.entries.get(i).seq == seq) {
                return rep.entries.get(i);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 证据与复核

    /**
     * S1：证明完整性。
     *
     * <p>四条全部成立才算通过：proof 存在、digest 重算逐字节相等、packId 与条目一致、
     * key 逐字段相等。seq 允许两种来源（本条 or 合并来源），见 §5.11.2 与 §6.5.2。
     */
    static boolean proofOk(PackSysQueue.DelItem item, PackSysQueue.Entry e) {
        if (item == null || item.proof == null || item.key == null) {
            return false;
        }
        PackStore.Proof p = item.proof;
        String recomputed;
        try {
            recomputed = PackStore.proofDigest(p);
        } catch (RuntimeException ex) {
            return false;
        }
        if (!recomputed.equals(p.digest)) {
            return false;
        }
        if (!eq(p.packId, e.packId)) {
            return false;
        }
        if (!eq(p.src, item.key.src) || !eq(p.dst, item.key.dst)
                || !eq(p.host, item.key.host) || !eq(p.act, item.key.act)) {
            return false;
        }
        if (p.seq == e.seq) {
            return true;
        }
        for (int i = 0; i < e.mergedFrom.size(); i++) {
            if (e.mergedFrom.get(i).longValue() == p.seq) {
                return true;
            }
        }
        return false;
    }

    private static boolean sameTuple(Rules.Rule a, Rules.Rule b) {
        return eq(a.src, b.src) && eq(a.dst, b.dst) && eq(a.host, b.host) && eq(a.act, b.act);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    // ---------------------------------------------------------------- 派生镜像与元数据

    /** before - dels + adds。dels 只按 key 删；adds 插到最前（与既有 add(0) 一致）。 */
    static Rules deriveRules(Rules before, List<Rules.Rule> dels, List<Rules.Rule> adds) {
        Set<String> delKeys = new HashSet<String>();
        for (int i = 0; i < dels.size(); i++) {
            delKeys.add(PackCond.key(dels.get(i)));
        }
        Rules out = parseRules(before.toJson());
        for (int i = out.rules.size() - 1; i >= 0; i--) {
            if (delKeys.contains(PackCond.key(out.rules.get(i)))) {
                out.rules.remove(i);
            }
        }
        for (int i = adds.size() - 1; i >= 0; i--) {
            out.rules.add(0, clone(adds.get(i)));
        }
        return out;
    }

    /** 派生 packs.json：写 owned / detached / 版本号（§5.2、§5.4）。 */
    static PackStore.Store deriveMeta(PackStore.Store before, String packId, String name,
                                      int packVersion, String at, long newInstallSeq,
                                      List<Rules.Rule> adds, List<Rules.Rule> dels) {
        PackStore.Store out = PackStore.fromJson(PackStore.toJson(before));
        PackStore.Pack exist = out.find(packId);
        // Pack 的字段是 final，升级要更新 name/packVersion/installedAt 只能整条替换；
        // installSeq 必须原样带过去 —— 它是 §6.3.1 的 seq 来源之一，换了会让 seq 回退。
        List<PackStore.Record> oldRules = new ArrayList<PackStore.Record>();
        List<PackStore.Detached> oldDetached = new ArrayList<PackStore.Detached>();
        long installSeq = newInstallSeq;
        if (exist != null) {
            oldRules.addAll(exist.rules);
            oldDetached.addAll(exist.detached);
            installSeq = exist.installSeq;
            PackStore.remove(out, packId);
        }
        PackStore.Pack p = new PackStore.Pack(packId, groupOf(packId), name, packVersion,
                at, installSeq);
        p.rules.addAll(oldRules);
        p.detached.addAll(oldDetached);
        out.packs.add(p);
        Set<String> delKeys = new HashSet<String>();
        for (int i = 0; i < dels.size(); i++) {
            delKeys.add(PackCond.key(dels.get(i)));
        }
        // 旧记录：被删的移除；其余保留（别的包一律不动）
        List<PackStore.Record> keep = new ArrayList<PackStore.Record>();
        for (int i = 0; i < p.rules.size(); i++) {
            PackStore.Record e = p.rules.get(i);
            if (!delKeys.contains(e.key())) {
                keep.add(e);
            }
        }
        p.rules.clear();
        p.rules.addAll(keep);
        // 新增的认领
        for (int i = 0; i < adds.size(); i++) {
            Rules.Rule r = adds.get(i);
            String k = PackCond.key(r);
            boolean exists = false;
            for (int j = 0; j < p.rules.size(); j++) {
                if (p.rules.get(j).key().equals(k)) {
                    exists = true;
                    break;
                }
            }
            if (!exists) {
                p.rules.add(new PackStore.Record(r));
            }
        }
        return out;
    }

    static String groupOf(String packId) {
        return "pkg:" + packId;
    }

    // ---------------------------------------------------------------- 启动恢复（§6.6）

    /**
     * 启动恢复：读 txn + 三份文件，按 §6.6 的矩阵决定"回滚 / 前滚 / 让人处理"。
     *
     * <p>本实现覆盖矩阵里**会真实发生**的六条主干（INTENT 全 before、INTENT 半 after、
     * LOCAL_DONE 全 after、队列丢失按 queueAfter 重建、净效果为空、无 txn 时的启动重放）。
     * 明确<b>不做</b>的两件事：txn 损坏不改名（{@link PackIo} 没有 rename，只清空并报
     * ERR_TXN_CORRUPT）；S4 的"人工改动"只报 CONFLICT，不提供两个按钮（那是 UI 的事）。
     *
     * @return code 为 R_ROLLED_BACK / R_CONFLICT / R_LOCAL_ONLY / R_NO_CHANGE /
     *         R_DISPATCH_* / R_ROLLBACK_FAILED
     */
    public static Result recover(PackIo io) {
        if (io == null) {
            return fail(R_IO_FAIL, "参数为空");
        }
        String raw = io.readTxn();
        if (raw == null || raw.trim().length() == 0) {
            PackSysQueue.Queue q = readQueue(io);
            if (q.queued().isEmpty()) {
                return new Result(R_NO_CHANGE, -1, 0, 0);
            }
            PackIo.DispatchReport rep = drain(io, q, -1);
            Result r = new Result(R_QUEUED, -1, 0, 0);
            r.report = rep;
            r.note = "无未完成事务；已重放剩余队列";
            return r;
        }

        JSONObject t;
        try {
            t = new JSONObject(raw);
        } catch (Exception e) {
            io.clearTxn();
            return fail(R_CONFLICT, "ERR_TXN_CORRUPT：txn 无法解析，已清掉（未改动规则）");
        }

        long seq = t.optLong("seq", 0);
        String state = t.optString("state", "");
        String rulesBefore = t.optString("rulesBefore", "");
        String metaBefore = t.optString("metaBefore", "");
        String rulesBeforeSha = t.optString("rulesBeforeSha", "");
        String rulesAfterSha = t.optString("rulesAfterSha", "");
        String metaBeforeSha = t.optString("metaBeforeSha", "");
        String metaAfterSha = t.optString("metaAfterSha", "");

        boolean rAfter = rulesAfterSha.equals(sha(io.readRules()));
        boolean rBefore = rulesBeforeSha.equals(sha(io.readRules()));
        boolean mAfter = metaAfterSha.equals(sha(io.readMeta()));
        boolean mBefore = metaBeforeSha.equals(sha(io.readMeta()));

        // ---- 第一步：两份文件的四象限 ----
        if (!(rAfter && mAfter)) {
            if (!"INTENT".equals(state)) {
                // LOCAL_DONE 但本地两份不是 after：状态互相矛盾，必须人工判断
                return fail(R_CONFLICT, "ERR_TXN_CONFLICT：LOCAL_DONE 但本地文件不是 after");
            }
            if (rBefore && mBefore) {
                io.clearTxn();
                Result r = new Result(R_ROLLED_BACK, seq, 0, 0);
                r.note = "上次操作未生效（两份都是 before），已清 txn";
                return r;
            }
            // 半 after：回滚到 before
            boolean ok = io.writeRules(rulesBefore) && io.writeMeta(metaBefore);
            if (!ok) {
                return fail(R_ROLLBACK_FAILED, "回滚写回失败，禁止显示成功");
            }
            io.clearTxn();
            Result r = new Result(R_ROLLED_BACK, seq, 0, 0);
            r.note = "上次操作只写了一半，已回滚到操作前";
            return r;
        }

        // ---- 第二步：两份都是 after，按 queueAfter 判定 ----
        PackSysQueue.Queue q = readQueue(io);

        // supersededBefore：只把旧条目标 SUPERSEDED，不删除
        JSONArray sup = t.optJSONArray("supersededBefore");
        if (sup != null) {
            for (int i = 0; i < sup.length(); i++) {
                Object o = sup.opt(i);
                if (!(o instanceof JSONObject)) {
                    continue;
                }
                long s2 = ((JSONObject) o).optLong("seq", -1);
                PackSysQueue.Entry old = q.find(s2);
                if (old != null && PackSysQueue.QUEUED.equals(old.state)) {
                    old.state = PackSysQueue.SUPERSEDED;
                }
            }
        }

        Object qaRaw = t.opt("queueAfter");
        if (qaRaw == null || qaRaw == JSONObject.NULL || !(qaRaw instanceof JSONObject)) {
            // 净效果为空：不派发、不发 SYNC
            io.writeSysqAtomic(PackSysQueue.toJson(q));
            io.clearTxn();
            Result r = new Result(R_LOCAL_ONLY, seq, 0, 0);
            r.note = "上次操作净效果为空，无需派发";
            return r;
        }

        PackSysQueue.Queue one = PackSysQueue.fromJson(
                "{\"entries\":[" + ((JSONObject) qaRaw).toString() + "]}");
        if (one.entries.isEmpty()) {
            return fail(R_CONFLICT, "ERR_SYSQ_CONFLICT：txn.queueAfter 解析不出条目");
        }
        PackSysQueue.Entry want = one.entries.get(0);

        PackSysQueue.Entry have = q.find(want.seq);
        if (have == null) {
            // 队列丢失 -> 按 queueAfter 重建（幂等）
            want.state = PackSysQueue.QUEUED;
            q.entries.add(want);
            java.util.Collections.sort(q.entries, new java.util.Comparator<PackSysQueue.Entry>() {
                public int compare(PackSysQueue.Entry a, PackSysQueue.Entry b) {
                    return a.seq < b.seq ? -1 : (a.seq == b.seq ? 0 : 1);
                }
            });
        } else if (!PackSysQueue.sameContent(have, want)) {
            return fail(R_CONFLICT, "ERR_SYSQ_CONFLICT：sysq 里的条目与 txn.queueAfter 不一致");
        }

        if (!io.writeSysqAtomic(PackSysQueue.toJson(q))) {
            return fail(R_IO_SYSQ, "恢复时 sysq 写不进去，保留 txn 等下次重试");
        }

        // ---- 前滚：调唯一入口 drain ----
        PackIo.DispatchReport rep = drain(io, q, seq);
        Result r = new Result(resultOf(rep, seq), seq, want.add.size(), want.del.size());
        r.report = rep;
        io.clearTxn();
        return r;
    }

    // ---------------------------------------------------------------- 小工具

    private static boolean busy(PackIo io) {
        String txn = io.readTxn();
        return txn != null && txn.trim().length() > 0;
    }

    private static Rules readRules(PackIo io) {
        try {
            return parseRules(io.readRules());
        } catch (RuntimeException e) {
            return new Rules();
        }
    }

    private static Rules parseRules(String text) {
        if (text == null || text.trim().length() == 0) {
            return new Rules();
        }
        try {
            return Rules.fromJson(text);
        } catch (RuntimeException e) {
            return new Rules();
        }
    }

    private static PackStore.Store readMeta(PackIo io) {
        try {
            return PackStore.fromJson(io.readMeta());
        } catch (RuntimeException e) {
            return new PackStore.Store();
        }
    }

    private static PackSysQueue.Queue readQueue(PackIo io) {
        try {
            return PackSysQueue.fromJson(io.readSysq());
        } catch (RuntimeException e) {
            return new PackSysQueue.Queue();
        }
    }

    private static Set<String> keysOf(Rules mirror) {
        Set<String> set = new HashSet<String>();
        for (int i = 0; i < mirror.rules.size(); i++) {
            Rules.Rule r = mirror.rules.get(i);
            if (r.act == null || r.act.isEmpty()) {
                continue;
            }
            set.add(PackCond.key(r));
        }
        return set;
    }

    private static Rules.Rule findByKey(Rules mirror, String key) {
        for (int i = 0; i < mirror.rules.size(); i++) {
            Rules.Rule r = mirror.rules.get(i);
            if (r.act == null || r.act.isEmpty()) {
                continue;
            }
            if (PackCond.key(r).equals(key)) {
                return r;
            }
        }
        return null;
    }

    /**
     * nextSeq（§6.3.1）：1 + max{sysq.seq, packs.installSeq, 快照目录名}。
     *
     * <p>本实现只取前两处 —— 快照目录还没接进 {@link PackIo}，第三条来源暂缺。
     * 影响：seq 只会偏小，绝不会与"已写进 sysq/packs"的 seq 撞号（那两处已覆盖），
     * 但可能与"只存在于快照目录名里的 seq"重号。登记为已知限制。
     */
    static long nextSeq(PackSysQueue.Queue q, PackStore.Store meta) {
        long max = 0;
        for (int i = 0; i < q.entries.size(); i++) {
            max = Math.max(max, q.entries.get(i).seq);
        }
        for (int i = 0; i < meta.packs.size(); i++) {
            max = Math.max(max, meta.packs.get(i).installSeq);
        }
        return max + 1;
    }

    static Rules.Rule clone(Rules.Rule r) {
        Rules.Rule c = new Rules.Rule(r.src, r.dst, r.host, r.act, r.allow);
        c.group = r.group;
        return c;
    }

    private static Rules.Rule withGroup(Rules.Rule r, String group) {
        Rules.Rule c = clone(r);
        c.group = group;
        return c;
    }

    private static String sha(String text) {
        return PackStore.sha256Hex(text == null ? new byte[0] : text.getBytes(UTF8));
    }

    /** UTC 时间戳，格式与 DelProof 的 at 一致。 */
    public static String nowStamp() {
        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date());
    }
}
