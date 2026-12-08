import com.lyl.nojump.core.Rules;
import com.lyl.nojump.data.PackCond;
import com.lyl.nojump.data.PackStore;
import com.lyl.nojump.data.PackInstaller;
import com.lyl.nojump.data.PackIo;
import com.lyl.nojump.data.PackSpec;
import com.lyl.nojump.data.PackSysQueue;

/**
 * 事务与队列的测试。
 *
 * <p>本批覆盖：合并代数（§6.5.2）、入队幂等与冲突（§6.5.1）、状态迁移、sysq 往返。
 * 事务三段（①-⑧）与 drain 的用例在 PackInstaller 落地后追加到本文件，
 * 现在**不写**占位用例 —— 占位测试会让人以为覆盖了。
 */
public final class PackTxnTest {

    private static int pass = 0;
    private static int fail = 0;

    private static void check(String name, boolean ok) {
        if (ok) {
            pass++;
        } else {
            fail++;
            System.out.println("FAIL " + name);
        }
    }

    private static void eq(String name, String expected, String actual) {
        check(name + "（期望 " + expected + "，实际 " + actual + "）",
                expected == null ? actual == null : expected.equals(actual));
    }

    public static void main(String[] args) {
        testMergeEmpty();
        testMergeLaterWins();
        testProofRetention();
        testCrossPack();
        testEnqueue();
        testStateAndJson();

        testInstallHappy();
        testInstallDuplicate();
        testUpdate();
        testUninstall();
        testUninstallProtectsUserRule();
        testProofTampered();
        testSysqWriteFail();
        testDispatchFail();
        testSyncFail();
        testMarkSentFail();
        testPayloadPreserved();
        testQueueOrderAndOneSync();
        testRecoverRebuild();
        testReplayIdempotent();

        System.out.println("PackTxnTest: PASS " + pass + " / FAIL " + fail);
        if (fail != 0) {
            System.exit(1);
        }
    }

    // ---------------- 合并：净效果为空 ----------------

    private static void testMergeEmpty() {
        PackSysQueue.Queue q = new PackSysQueue.Queue();
        Rules.Rule k = rule("com.b.A");

        PackSysQueue.Entry q1 = entry(1, "p", "install");
        q1.add.add(k);
        q.entries.add(q1);

        PackSysQueue.Entry q2 = entry(2, "p", "uninstall");
        q2.del.add(del(k, 2, "uninstall"));
        q.entries.add(q2);

        PackSysQueue.Plan plan = PackSysQueue.plan(q, q2);
        check("Q1{add K} + Q2{del K} -> 净效果为空", plan.queueAfter == null);
        eq("被合并的旧条目是 Q1", "1",
                String.valueOf(plan.superseded.size() == 0 ? -1 : plan.superseded.get(0).seq));
    }

    // ---------------- 合并：后者覆盖 ----------------

    private static void testMergeLaterWins() {
        PackSysQueue.Queue q = new PackSysQueue.Queue();
        Rules.Rule k1 = rule("com.b.A");
        Rules.Rule k2 = rule("com.c.B");

        PackSysQueue.Entry q1 = entry(1, "p", "install");
        q1.add.add(k1);
        q.entries.add(q1);

        PackSysQueue.Entry q2 = entry(2, "p", "update");
        q2.del.add(del(k1, 2, "update"));
        q2.add.add(k2);
        q.entries.add(q2);

        PackSysQueue.Plan plan = PackSysQueue.plan(q, q2);
        check("净效果非空", plan.queueAfter != null);
        eq("净效果只剩 1 条 add", "1", String.valueOf(plan.queueAfter.add.size()));
        eq("净效果没有 del", "0", String.valueOf(plan.queueAfter.del.size()));
        eq("剩下的是 K2", PackCond.key(k2), PackCond.key(plan.queueAfter.add.get(0)));
        eq("mergedFrom 记录 Q1", "[1]", plan.queueAfter.mergedFrom.toString());
        eq("新条目 seq 用本事务的", "2", String.valueOf(plan.queueAfter.seq));

        // DEL 后 ADD：旧的 del 被 ADD 抵消
        PackSysQueue.Queue q3 = new PackSysQueue.Queue();
        PackSysQueue.Entry a = entry(3, "p", "uninstall");
        a.del.add(del(k1, 3, "uninstall"));
        q3.entries.add(a);
        PackSysQueue.Entry b = entry(4, "p", "install");
        b.add.add(k1);
        q3.entries.add(b);
        PackSysQueue.Plan p2 = PackSysQueue.plan(q3, b);
        eq("A.del K + B.add K -> 只有 add", "1",
                String.valueOf(p2.queueAfter.add.size()));
        eq("A.del K + B.add K -> 没有 del", "0",
                String.valueOf(p2.queueAfter.del.size()));
    }

    // ---------------- 合并：proof 归属 ----------------

    private static void testProofRetention() {
        PackSysQueue.Queue q = new PackSysQueue.Queue();
        Rules.Rule k = rule("com.b.A");

        PackSysQueue.Entry a = entry(1, "p", "uninstall");
        a.del.add(del(k, 1, "uninstall"));
        q.entries.add(a);

        PackSysQueue.Entry b = entry(2, "p", "uninstall");
        b.del.add(del(k, 2, "uninstall"));
        q.entries.add(b);

        PackSysQueue.Plan plan = PackSysQueue.plan(q, b);
        eq("A.del K + B.del K -> 只保留 1 条", "1",
                String.valueOf(plan.queueAfter.del.size()));
        eq("保留的是 B 的 proof（seq=2）", "2",
                String.valueOf(plan.queueAfter.del.get(0).proof.seq));

        // 误留 A 的 proof 必须被 ① 判成非法计划，而不是发出去
        PackSysQueue.Entry bad = entry(3, "p", "uninstall");
        bad.del.add(del(k, 1, "uninstall"));   // 故意用 seq=1 的 proof
        boolean threw = false;
        try {
            PackSysQueue.plan(new PackSysQueue.Queue(), bad);
        } catch (IllegalStateException e) {
            threw = e.getMessage() != null
                    && e.getMessage().startsWith(PackSysQueue.ERR_DEL_PROOF_INVALID);
        }
        check("proof.seq 与事务 seq 不符 -> 判非法计划", threw);
    }

    // ---------------- 跨包不合并 ----------------

    private static void testCrossPack() {
        PackSysQueue.Queue q = new PackSysQueue.Queue();
        Rules.Rule k = rule("com.b.A");

        PackSysQueue.Entry a = entry(1, "packA", "uninstall");
        a.del.add(del(k, 1, "uninstall"));
        q.entries.add(a);

        PackSysQueue.Entry b = entry(2, "packB", "install");
        b.add.add(k);
        q.entries.add(b);

        PackSysQueue.Plan plan = PackSysQueue.plan(q, b);
        eq("不同包 -> 不合并，只有自己的 add", "1",
                String.valueOf(plan.queueAfter.add.size()));
        eq("不同包 -> 没有被合并的旧条目", "0",
                String.valueOf(plan.superseded.size()));

        // 已 SENT 的旧条目也不参与合并（历史保留）
        PackSysQueue.Entry sent = entry(3, "packC", "install");
        sent.add.add(k);
        sent.state = PackSysQueue.SENT;
        q.entries.add(sent);
        PackSysQueue.Entry c = entry(4, "packC", "uninstall");
        c.del.add(del(k, 4, "uninstall"));
        q.entries.add(c);
        PackSysQueue.Plan p2 = PackSysQueue.plan(q, c);
        eq("SENT 不参与合并 -> superseded=0", "0",
                String.valueOf(p2.superseded.size()));
    }

    // ---------------- 入队 ----------------

    private static void testEnqueue() {
        PackSysQueue.Queue q = new PackSysQueue.Queue();
        Rules.Rule k = rule("com.b.A");

        PackSysQueue.Entry e = entry(5, "p", "install");
        e.add.add(k);
        eq("首次入队", PackSysQueue.R_QUEUED, PackSysQueue.enqueue(q, e).code);

        PackSysQueue.Entry same = entry(5, "p", "install");
        same.add.add(rule("com.b.A"));
        PackSysQueue.Result r = PackSysQueue.enqueue(q, same);
        check("同 seq 同内容 -> ALREADY_QUEUED",
                r.ok && PackSysQueue.R_ALREADY_QUEUED.equals(r.code));
        eq("幂等不新增条目", "1", String.valueOf(q.entries.size()));

        PackSysQueue.Entry diff = entry(5, "p", "install");
        diff.add.add(rule("com.b.B"));
        PackSysQueue.Result r2 = PackSysQueue.enqueue(q, diff);
        check("同 seq 不同内容 -> CONFLICT", !r2.ok
                && PackSysQueue.R_CONFLICT.equals(r2.code));
        eq("冲突不覆盖，条目数不变", "1", String.valueOf(q.entries.size()));

        // 32 条上限
        PackSysQueue.Queue full = new PackSysQueue.Queue();
        for (int i = 1; i <= PackSysQueue.MAX_ACTIVE; i++) {
            PackSysQueue.Entry x = entry(i, "p", "install");
            x.add.add(rule("com.b.A" + i));
            PackSysQueue.enqueue(full, x);
        }
        PackSysQueue.Entry over = entry(99, "p", "install");
        over.add.add(rule("com.b.Over"));
        PackSysQueue.Result r3 = PackSysQueue.enqueue(full, over);
        check("超 32 条 -> ERR_SYSQ_FULL", !r3.ok
                && PackSysQueue.ERR_SYSQ_FULL.equals(r3.code));
        eq("拒绝后队列不变", "32", String.valueOf(full.entries.size()));
    }

    // ---------------- 状态与 JSON ----------------

    private static void testStateAndJson() {
        PackSysQueue.Queue q = new PackSysQueue.Queue();
        Rules.Rule k = rule("com.b.A");
        PackSysQueue.Entry e = entry(7, "p", "install");
        e.add.add(k);
        q.entries.add(e);

        PackSysQueue.markSent(q, q.queued(), "2026-12-08T13:00:00Z");
        eq("markSent 置 SENT", PackSysQueue.SENT, q.entries.get(0).state);
        eq("markSent 后 queued 为空", "0", String.valueOf(q.queued().size()));

        PackSysQueue.markConfirmed(q, 7);
        eq("markConfirmed", PackSysQueue.CONFIRMED, q.entries.get(0).state);

        String json = PackSysQueue.toJson(q);
        PackSysQueue.Queue back = PackSysQueue.fromJson(json);
        eq("sysq 往返回条数", "1", String.valueOf(back.entries.size()));
        eq("sysq 往返保留 allow", "false",
                String.valueOf(back.entries.get(0).add.get(0).allow));
        eq("sysq 往返保留 state", PackSysQueue.CONFIRMED, back.entries.get(0).state);

        // SUPERSEDED 也保留在文件里（审计）
        PackSysQueue.supersede(q, 7);
        eq("supersede", PackSysQueue.SUPERSEDED, q.entries.get(0).state);
        eq("SUPERSEDED 不算活跃", "0", String.valueOf(q.queued().size()));
    }


    // ================================================================
    // 事务（§6.4 ①-⑧）与 drain（§6.5.7）
    // ================================================================

    private static final String AT = "2026-12-08T13:00:00Z";

    private static PackSpec.Parsed parse(String... acts) {
        StringBuilder sb = new StringBuilder(
                "{\"format\":\"nojump-pack\",\"schema\":1,\"version\":8,\"rules\":[");
        for (int i = 0; i < acts.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append("{\"src\":\"com.a\",\"dst\":\"com.b\",\"host\":\"*\",\"act\":\"")
                    .append(acts[i]).append("\",\"allow\":false}");
        }
        sb.append("]}");
        return PackSpec.parseStrict(sb.toString());
    }

    private static String keyOf(String act) {
        return "com.a|com.b|*|" + act;
    }

    // ---------------- 正常安装 ----------------

    private static void testInstallHappy() {
        MemPackIo io = new MemPackIo();
        PackInstaller.Result r =
                PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);

        eq("安装 -> R_DISPATCH_ATTEMPTED", PackInstaller.R_DISPATCH_ATTEMPTED, r.code);
        eq("调用序列 = ADD -> SYNC",
                "[ADD " + keyOf("com.b.A") + ", SYNC]", io.calls.toString());
        eq("批尾只发 1 次 SYNC", "1", String.valueOf(io.syncCalls));

        PackSysQueue.Queue q = PackSysQueue.fromJson(io.sysq);
        eq("队列里 1 条", "1", String.valueOf(q.entries.size()));
        eq("已置 SENT", PackSysQueue.SENT, q.entries.get(0).state);
        eq("txn 已清", "", io.txn);

        check("镜像里有这条规则", io.rules.contains("com.b.A"));
        check("group 写成 pkg:p", io.rules.contains("pkg:p"));
        check("packs.json 记了 owned", io.meta.contains("com.b.A"));
        // installSeq 是 §6.3.1 的 seq 来源之一，绝不能是 0（真机实测踩过）
        check("installSeq 等于本事务 seq",
                io.meta.contains("\"installSeq\":" + r.seq));
    }

    // ---------------- 重复安装 ----------------

    private static void testInstallDuplicate() {
        MemPackIo io = new MemPackIo();
        PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        String rulesAfterFirst = io.rules;

        PackInstaller.Result r =
                PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        eq("重复安装 -> R_NO_CHANGE", PackInstaller.R_NO_CHANGE, r.code);
        // 关键：不能把"已经是自己的规则"当成"不在新集合里"而删掉
        eq("镜像没变（没把已有规则删掉）", rulesAfterFirst, io.rules);
        eq("没有再派发", "1", String.valueOf(io.dispatchCalls));
    }

    // ---------------- 更新 ----------------

    private static void testUpdate() {
        MemPackIo io = new MemPackIo();
        PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        io.calls.clear();

        PackInstaller.Result r =
                PackInstaller.install(io, parse("com.b.B"), "p", "示例包", 2, AT);
        eq("更新 -> R_DISPATCH_ATTEMPTED", PackInstaller.R_DISPATCH_ATTEMPTED, r.code);
        eq("调用序列 = DEL 旧的 -> ADD 新的 -> SYNC",
                "[DEL " + keyOf("com.b.A") + ", ADD " + keyOf("com.b.B") + ", SYNC]",
                io.calls.toString());
        check("新规则在镜像里", io.rules.contains("com.b.B"));
        check("旧规则已从镜像移除", !io.rules.contains("com.b.A"));
        check("owned 换成新的", io.meta.contains("com.b.B") && !io.meta.contains("com.b.A"));
    }

    // ---------------- 卸载 ----------------

    private static void testUninstall() {
        MemPackIo io = new MemPackIo();
        PackInstaller.install(io, parse("com.b.A", "com.b.B"), "p", "示例包", 1, AT);
        io.calls.clear();

        PackInstaller.Result r = PackInstaller.uninstall(io, "p", AT);
        eq("卸载 -> R_DISPATCH_ATTEMPTED", PackInstaller.R_DISPATCH_ATTEMPTED, r.code);
        // owned 的顺序就是安装时 adds 的顺序（A 先、B 后），DEL 按这个顺序发
        eq("两条 DEL 按 owned 顺序发出，末尾一次 SYNC",
                "[DEL " + keyOf("com.b.A") + ", DEL " + keyOf("com.b.B") + ", SYNC]",
                io.calls.toString());
        check("镜像里两条都没了",
                !io.rules.contains("com.b.A") && !io.rules.contains("com.b.B"));
        check("packs.json 里没有这个包了", !io.meta.contains("示例包"));
    }

    // ---------------- 卸载不动用户改过的规则 ----------------

    private static void testUninstallProtectsUserRule() {
        MemPackIo io = new MemPackIo();
        PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        io.calls.clear();
        io.dispatchCalls = 0;

        // 用户把这条改成"放行"：C1 的 allow 不再相等 -> 不再是本包的
        Rules mirror = Rules.fromJson(io.rules);
        for (int i = 0; i < mirror.rules.size(); i++) {
            if ("com.b.A".equals(mirror.rules.get(i).act)) {
                mirror.rules.get(i).allow = true;
            }
        }
        io.rules = mirror.toJson();

        PackInstaller.Result r = PackInstaller.uninstall(io, "p", AT);
        eq("用户改过 allow -> 不删，只清记录", PackInstaller.R_LOCAL_ONLY, r.code);
        eq("一条 DEL 都没发", "0", String.valueOf(io.dispatchCalls));
        check("用户那条规则还在镜像里", io.rules.contains("com.b.A"));
        check("但 packs.json 记录已移除", !io.meta.contains("示例包"));
    }

    // ---------------- 删除证明失效 ----------------

    private static void testProofTampered() {
        PackSysQueue.Queue q = new PackSysQueue.Queue();
        Rules.Rule k = rule("com.b.A");
        PackSysQueue.Entry e = entry(1, "p", "uninstall");
        PackStore.Proof p = PackStore.proofMake("p", 1, "uninstall", AT, k);
        // 篡改 digest：模拟 sysq 被外部改写 / 版本不兼容
        PackStore.Proof bad = new PackStore.Proof(p.packId, p.seq, p.by, p.at,
                p.src, p.dst, p.host, p.act, p.allow, p.group,
                "0000000000000000000000000000000000000000000000000000000000000000");
        e.del.add(new PackSysQueue.DelItem(k, bad));
        q.entries.add(e);

        MemPackIo io = new MemPackIo();
        io.rules = new Rules().toJson();
        PackIo.DispatchReport rep = PackInstaller.drain(io, q, 1);

        eq("证明损坏 -> CONFLICT", PackInstaller.R_CONFLICT, rep.entries.get(0).result);
        eq("一条 DEL 都没发", "0", String.valueOf(io.dispatchCalls));
        eq("没发 SYNC", "0", String.valueOf(io.syncCalls));
        eq("条目仍 QUEUED", PackSysQueue.QUEUED, q.entries.get(0).state);
    }

    // ---------------- ④ 写 sysq 失败 -> 回滚 ----------------

    private static void testSysqWriteFail() {
        MemPackIo io = new MemPackIo();
        io.failWriteSysqAtomic = true;

        PackInstaller.Result r =
                PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        eq("sysq 写失败 -> R_IO_SYSQ", PackInstaller.R_IO_SYSQ, r.code);
        check("rules.json 回到 before（没有这条）", !io.rules.contains("com.b.A"));
        check("packs.json 回到 before（没记 owned）", !io.meta.contains("示例包"));
        eq("txn 已清", "", io.txn);
        eq("一条都没派发", "0", String.valueOf(io.dispatchCalls));
    }

    // ---------------- DEL/ADD 调用异常 ----------------

    private static void testDispatchFail() {
        MemPackIo io = new MemPackIo();
        io.failAtStep.add(0);            // 第 0 条 ADD 抛异常

        PackInstaller.Result r =
                PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        eq("派发异常 -> R_DISPATCH_PARTIAL", PackInstaller.R_DISPATCH_PARTIAL, r.code);
        eq("抛异常就不发 SYNC", "[ADD " + keyOf("com.b.A") + "]", io.calls.toString());
        PackSysQueue.Queue q = PackSysQueue.fromJson(io.sysq);
        eq("条目保持 QUEUED 等重放", PackSysQueue.QUEUED, q.entries.get(0).state);
    }

    // ---------------- SYNC 抛异常 ----------------

    private static void testSyncFail() {
        MemPackIo io = new MemPackIo();
        io.failSync = true;

        PackInstaller.Result r =
                PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        eq("SYNC 失败 -> R_APPLIED_AWAITING_BATCH",
                PackInstaller.R_APPLIED_AWAITING_BATCH, r.code);
        eq("DEL/ADD 照发，SYNC 也发了（只是失败）",
                "[ADD " + keyOf("com.b.A") + ", SYNC]", io.calls.toString());
        PackSysQueue.Queue q = PackSysQueue.fromJson(io.sysq);
        eq("条目仍 QUEUED", PackSysQueue.QUEUED, q.entries.get(0).state);
    }

    // ---------------- 阶段三 markSent 落盘失败 ----------------

    private static void testMarkSentFail() {
        MemPackIo io = new MemPackIo();
        io.failWriteSysq = true;

        PackInstaller.Result r =
                PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        eq("markSent 失败 -> R_DISPATCH_STATE_PENDING",
                PackInstaller.R_DISPATCH_STATE_PENDING, r.code);
        check("条目没被标成 SENT（sysq 没写成）", !io.sysq.contains("SENT"));
    }

    // ---------------- 原始 payload 保真（§6.4 / B4） ----------------

    private static void testPayloadPreserved() {
        // stub 的真实 act：全类名，有点。canonicalAct 会把它折成 appbrand 键 ——
        // 派发载荷绝不能用折叠后的值，否则系统侧精确相等匹配会落空。
        String stub = "com.tencent.mm.plugin.base.stub.WXBizEntryActivity";
        MemPackIo io = new MemPackIo();
        PackInstaller.install(io, parse(stub), "p", "示例包", 1, AT);

        PackSysQueue.Queue q = PackSysQueue.fromJson(io.sysq);
        eq("sysq 里的 act 是原值（没被折叠）", stub,
                q.entries.get(0).add.get(0).act);
        eq("交给 dispatch 的 payload 也是原值", stub,
                io.dispatchedAdds.get(0).act);
        check("镜像里存的同样是原值", io.rules.contains(stub));
    }

    // ---------------- 跨条目顺序 + 批尾只一次 SYNC ----------------

    private static void testQueueOrderAndOneSync() {
        MemPackIo io = new MemPackIo();
        io.rules = new Rules().toJson();

        PackSysQueue.Queue q = new PackSysQueue.Queue();
        PackSysQueue.Entry e1 = entry(1, "p", "install");
        e1.add.add(rule("com.b.A"));
        PackSysQueue.Entry e2 = entry(2, "p2", "install");
        e2.add.add(rule("com.b.B"));
        q.entries.add(e1);
        q.entries.add(e2);

        // 镜像里要有这两条，ADD 复核才不会被跳过
        Rules mirror = new Rules();
        mirror.rules.add(rule("com.b.A"));
        mirror.rules.add(rule("com.b.B"));
        io.rules = mirror.toJson();

        PackInstaller.drain(io, q, 2);
        eq("两条按 seq 升序派发，SYNC 只在批尾一次",
                "[ADD " + keyOf("com.b.A") + ", ADD " + keyOf("com.b.B") + ", SYNC]",
                io.calls.toString());
        eq("两条都 SENT",
                PackSysQueue.SENT + "/" + PackSysQueue.SENT,
                q.entries.get(0).state + "/" + q.entries.get(1).state);
    }

    // ---------------- 恢复：队列丢失按 queueAfter 重建 ----------------

    private static void testRecoverRebuild() {
        MemPackIo io = new MemPackIo();
        io.keepTxnOnClear = true;              // 模拟"⑤ 写完 LOCAL_DONE 就断电"
        PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        check("txn 仍在（模拟中断）", io.txn.length() > 0);

        // 队列文件丢了：模拟 ④ 之后被清空
        io.sysq = "";
        io.keepTxnOnClear = false;             // 让 recover 能真的清 txn

        PackInstaller.Result r = PackInstaller.recover(io);
        eq("恢复后本地已提交（派发成功）",
                PackInstaller.R_DISPATCH_ATTEMPTED, r.code);
        PackSysQueue.Queue q = PackSysQueue.fromJson(io.sysq);
        eq("队列按 queueAfter 重建了 1 条", "1", String.valueOf(q.entries.size()));
        eq("重建后已置 SENT", PackSysQueue.SENT, q.entries.get(0).state);
        eq("恢复后 txn 清掉", "", io.txn);
    }

    // ---------------- 重复 drain 幂等 ----------------

    private static void testReplayIdempotent() {
        MemPackIo io = new MemPackIo();
        PackInstaller.install(io, parse("com.b.A"), "p", "示例包", 1, AT);
        int callsBefore = io.calls.size();

        PackSysQueue.Queue q = PackSysQueue.fromJson(io.sysq);
        PackInstaller.drain(io, q, 1);
        eq("已 SENT 的条目不再重放", String.valueOf(callsBefore),
                String.valueOf(io.calls.size()));
    }

    // ---------------- 工具 ----------------

    private static Rules.Rule rule(String act) {
        Rules.Rule r = new Rules.Rule("com.a", "com.b", "*", act, false);
        r.group = "pkg:p";
        return r;
    }

    private static PackSysQueue.Entry entry(long seq, String packId, String op) {
        return new PackSysQueue.Entry(seq, "2026-12-08T13:00:00Z", packId, op);
    }

    private static PackSysQueue.DelItem del(Rules.Rule key, long seq, String by) {
        PackStore.Proof p = PackStore.proofMake("p", seq, by,
                "2026-12-08T13:00:00Z", key);
        return new PackSysQueue.DelItem(key, p);
    }
}
