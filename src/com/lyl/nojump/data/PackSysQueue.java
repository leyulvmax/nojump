package com.lyl.nojump.data;

import com.lyl.nojump.core.Rules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 系统侧派发队列（sysq.json）与合并代数（v15 §6.5）。
 *
 * <p>这个类只做三件事：<b>排队</b>、<b>算净效果</b>、<b>改状态</b>。它不派发
 * （派发是 PackInstaller.drain 的事），也不碰镜像与 packs.json。
 *
 * <p>为什么合并代数必须写对（§6.3 的原始反例）：
 * 旧队列 {@code Q1={add:K}}（从未派发），新事务 {@code Q2={del:K, add:K2}}，
 * 净效果是 {@code {add:K2}}。若把两条计划直接串起来执行，那条 {@code del:K}
 * 会删掉"Q1 之前就存在于系统侧、本设计从未声明过"的 K —— 这不是回滚，是误删。
 * 所以合并的语义是"后执行的那条覆盖前者"，不是"两条求并集"。
 */
public final class PackSysQueue {

    private PackSysQueue() {
    }

    // ---- 状态（§6.5.5） ----
    public static final String QUEUED = "QUEUED";
    public static final String SENT = "SENT";
    public static final String CONFIRMED = "CONFIRMED";
    public static final String EXPIRED = "EXPIRED";
    public static final String SUPERSEDED = "SUPERSEDED";

    // ---- 错误码 / Result（§13、§15.2） ----
    public static final String ERR_SYSQ_FULL = "ERR_SYSQ_FULL";
    public static final String ERR_SYSQ_CONFLICT = "ERR_SYSQ_CONFLICT";
    public static final String ERR_IO_SYSQ = "ERR_IO_SYSQ";
    public static final String ERR_DEL_PROOF_INVALID = "ERR_DEL_PROOF_INVALID";

    public static final String R_QUEUED = "R_QUEUED";
    public static final String R_ALREADY_QUEUED = "R_ALREADY_QUEUED";
    public static final String R_CONFLICT = "R_CONFLICT";

    /** 活跃条目上限（§6.5.3）。 */
    public static final int MAX_ACTIVE = 32;

    // ------------------------------------------------------------------
    // 数据结构
    // ------------------------------------------------------------------

    /** del 的一项：key + 删除授权证明（不是裸四元组，§6.5 注）。 */
    public static final class DelItem {
        public final Rules.Rule key;
        public final PackStore.Proof proof;

        public DelItem(Rules.Rule key, PackStore.Proof proof) {
            this.key = key;
            this.proof = proof;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("key", ruleJson(key));
                if (proof != null) {
                    o.put("proof", proofJson(proof));
                }
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
            return o;
        }

        static DelItem fromJson(JSONObject o) {
            Object k = o.opt("key");
            if (!(k instanceof JSONObject)) {
                return null;
            }
            Rules.Rule key = ruleFromJson((JSONObject) k);
            Object p = o.opt("proof");
            PackStore.Proof proof = p instanceof JSONObject ? proofFromJson((JSONObject) p) : null;
            return new DelItem(key, proof);
        }
    }

    /** 一个队列条目。add 的元素是含 allow 的完整规则（不是 key）。 */
    public static final class Entry {
        public final long seq;
        public final String at;
        public final String packId;
        public final String op;
        public final List<DelItem> del = new ArrayList<DelItem>();
        public final List<Rules.Rule> add = new ArrayList<Rules.Rule>();
        public String state = QUEUED;
        public final List<Long> mergedFrom = new ArrayList<Long>();
        public String sentAt;
        public String note = "";

        public Entry(long seq, String at, String packId, String op) {
            this.seq = seq;
            this.at = at;
            this.packId = packId;
            this.op = op;
        }

        public Entry copy() {
            Entry e = new Entry(seq, at, packId, op);
            e.del.addAll(del);
            for (int i = 0; i < add.size(); i++) {
                Rules.Rule r = add.get(i);
                Rules.Rule c = new Rules.Rule(r.src, r.dst, r.host, r.act, r.allow);
                c.group = r.group;
                e.add.add(c);
            }
            e.state = state;
            e.mergedFrom.addAll(mergedFrom);
            e.sentAt = sentAt;
            e.note = note;
            return e;
        }

        public boolean isEmpty() {
            return del.isEmpty() && add.isEmpty();
        }
    }

    /** 整个队列。 */
    public static final class Queue {
        public final List<Entry> entries = new ArrayList<Entry>();

        public Entry find(long seq) {
            for (int i = 0; i < entries.size(); i++) {
                if (entries.get(i).seq == seq) {
                    return entries.get(i);
                }
            }
            return null;
        }

        /** 活跃（QUEUED）条目，按 seq 升序 —— 派发顺序的唯一来源。 */
        public List<Entry> queued() {
            List<Entry> out = new ArrayList<Entry>();
            for (int i = 0; i < entries.size(); i++) {
                if (QUEUED.equals(entries.get(i).state)) {
                    out.add(entries.get(i));
                }
            }
            sortBySeq(out);
            return out;
        }

        /** 所有条目的最大 seq（§6.3.1 的来源 1）。 */
        public long maxSeq() {
            long max = 0;
            for (int i = 0; i < entries.size(); i++) {
                max = Math.max(max, entries.get(i).seq);
            }
            return max;
        }
    }

    /** 合并结果：净效果 + 被合并掉的旧条目。 */
    public static final class Plan {
        /** 净效果为空时为 null（不建条目、不派发，§6.5.2）。 */
        public final Entry queueAfter;
        public final List<Entry> superseded;

        Plan(Entry queueAfter, List<Entry> superseded) {
            this.queueAfter = queueAfter;
            this.superseded = superseded;
        }
    }

    /** 轻量 Result：只带码，不带文案（文案在 UI 层，§15.2）。 */
    public static final class Result {
        public final boolean ok;
        public final String code;

        Result(boolean ok, String code) {
            this.ok = ok;
            this.code = code;
        }
    }

    // ------------------------------------------------------------------
    // 读写
    // ------------------------------------------------------------------

    public static Queue fromJson(String text) {
        Queue q = new Queue();
        if (text == null || text.trim().isEmpty()) {
            return q;
        }
        JSONObject top;
        try {
            top = new JSONObject(text);
        } catch (JSONException e) {
            throw new IllegalStateException(ERR_IO_SYSQ + "：sysq.json 无法解析", e);
        }
        JSONArray arr = optArray(top, "entries");
        for (int i = 0; i < arr.length(); i++) {
            Object item = arr.opt(i);
            if (!(item instanceof JSONObject)) {
                continue;
            }
            JSONObject o = (JSONObject) item;
            Entry e = new Entry((long) num(o, "seq", 0), str(o, "at"),
                    str(o, "packId"), str(o, "op"));
            JSONArray del = optArray(o, "del");
            for (int k = 0; k < del.length(); k++) {
                Object d = del.opt(k);
                if (d instanceof JSONObject) {
                    DelItem di = DelItem.fromJson((JSONObject) d);
                    if (di != null) {
                        e.del.add(di);
                    }
                }
            }
            JSONArray add = optArray(o, "add");
            for (int k = 0; k < add.length(); k++) {
                Object a = add.opt(k);
                if (a instanceof JSONObject) {
                    e.add.add(ruleFromJson((JSONObject) a));
                }
            }
            String state = str(o, "state");
            e.state = state == null ? QUEUED : state;
            JSONArray mf = optArray(o, "mergedFrom");
            for (int k = 0; k < mf.length(); k++) {
                Object m = mf.opt(k);
                if (m instanceof Number) {
                    e.mergedFrom.add(((Number) m).longValue());
                }
            }
            e.sentAt = str(o, "sentAt");
            e.note = str(o, "note");
            q.entries.add(e);
        }
        sortBySeq(q.entries);
        return q;
    }

    /** 单条目的 JSON（txn 的 queueAfter 也要用它，所以单独抽出来）。 */
    public static JSONObject entryJson(Entry e) {
        JSONObject o = new JSONObject();
        try {
            o.put("seq", e.seq);
            o.put("at", e.at == null ? "" : e.at);
            o.put("packId", e.packId == null ? "" : e.packId);
            o.put("op", e.op == null ? "" : e.op);
            JSONArray del = new JSONArray();
            for (int k = 0; k < e.del.size(); k++) {
                del.put(e.del.get(k).toJson());
            }
            o.put("del", del);
            JSONArray add = new JSONArray();
            for (int k = 0; k < e.add.size(); k++) {
                add.put(ruleJson(e.add.get(k)));
            }
            o.put("add", add);
            o.put("state", e.state);
            JSONArray mf = new JSONArray();
            for (int k = 0; k < e.mergedFrom.size(); k++) {
                mf.put(e.mergedFrom.get(k).longValue());
            }
            o.put("mergedFrom", mf);
            if (e.sentAt != null) {
                o.put("sentAt", e.sentAt);
            }
            o.put("note", e.note == null ? "" : e.note);
        } catch (JSONException ex) {
            throw new IllegalStateException(ex);
        }
        return o;
    }

    public static String toJson(Queue q) {
        JSONObject top = new JSONObject();
        JSONArray arr = new JSONArray();
        try {
            for (int i = 0; i < q.entries.size(); i++) {
                arr.put(entryJson(q.entries.get(i)));
            }
            top.put("entries", arr);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return top.toString();
    }

    // ------------------------------------------------------------------
    // 入队（§6.5.1）
    // ------------------------------------------------------------------

    /**
     * 幂等入队。同 seq 且等价 -> no-op；同 seq 但内容不同 -> CONFLICT，<b>不覆盖</b>。
     *
     * <p>"不覆盖"是刻意的：能出现"同 seq 不同内容"说明有别的写入者或文件被改过，
     * 此时覆盖会把对方的意图抹掉，而且让 §6.6 的恢复流程失去判断依据。
     */
    public static Result enqueue(Queue q, Entry e) {
        Entry old = q.find(e.seq);
        if (old != null) {
            return sameContent(old, e)
                    ? new Result(true, R_ALREADY_QUEUED)
                    : new Result(false, R_CONFLICT);
        }
        if (q.queued().size() >= MAX_ACTIVE) {
            return new Result(false, ERR_SYSQ_FULL);
        }
        q.entries.add(e);
        sortBySeq(q.entries);
        return new Result(true, R_QUEUED);
    }

    /** 归一化等价：del 按 key 集合、add 按含 allow 的集合比较，不看顺序。 */
    static boolean sameContent(Entry a, Entry b) {
        if (!eq(a.packId, b.packId) || !eq(a.op, b.op)) {
            return false;
        }
        if (a.del.size() != b.del.size() || a.add.size() != b.add.size()) {
            return false;
        }
        Map<String, Rules.Rule> am = new LinkedHashMap<String, Rules.Rule>();
        for (int i = 0; i < a.del.size(); i++) {
            am.put(keyOf(a.del.get(i).key), a.del.get(i).key);
        }
        for (int i = 0; i < b.del.size(); i++) {
            String k = keyOf(b.del.get(i).key);
            if (!am.containsKey(k)) {
                return false;
            }
            am.remove(k);
        }
        if (!am.isEmpty()) {
            return false;
        }
        Map<String, String> addA = new LinkedHashMap<String, String>();
        for (int i = 0; i < a.add.size(); i++) {
            addA.put(keyOf(a.add.get(i)), a.add.get(i).allow ? "1" : "0");
        }
        for (int i = 0; i < b.add.size(); i++) {
            String k = keyOf(b.add.get(i));
            String v = addA.remove(k);
            if (v == null || !v.equals(b.add.get(i).allow ? "1" : "0")) {
                return false;
            }
        }
        return addA.isEmpty();
    }

    // ------------------------------------------------------------------
    // 合并（§6.5.2）
    // ------------------------------------------------------------------

    /**
     * 算净效果：把本事务的计划与同包的全部 QUEUED 旧条目按 seq 升序合并。
     *
     * <p>数学语义：对每个 key，结果 = <b>最后执行的那条</b>的操作。
     * 依据是 ADD/DEL 都是集合语义且幂等（upsert / delete）。
     */
    public static Plan plan(Queue q, Entry current) {
        List<Entry> olds = new ArrayList<Entry>();
        for (int i = 0; i < q.entries.size(); i++) {
            Entry e = q.entries.get(i);
            if (QUEUED.equals(e.state) && e.seq != current.seq
                    && eq(e.packId, current.packId)) {
                olds.add(e);
            }
        }
        sortBySeq(olds);

        // 从"最早的那条"开始逐步吸收，保证"后写者覆盖前者"
        Entry acc = new Entry(current.seq, current.at, current.packId, current.op);
        acc.del.addAll(olds.isEmpty() ? current.del : olds.get(0).del);
        acc.add.addAll(olds.isEmpty() ? current.add : olds.get(0).add);
        int from = olds.isEmpty() ? 1 : 1;
        if (!olds.isEmpty()) {
            for (int i = 1; i < olds.size(); i++) {
                absorb(acc, olds.get(i));
            }
            absorb(acc, current);
        }

        // 合并后回填 mergedFrom（升序）
        for (int i = 0; i < olds.size(); i++) {
            acc.mergedFrom.add(olds.get(i).seq);
        }
        sortLongs(acc.mergedFrom);

        // 校验每个 del 的 proof.seq 必须等于本事务 seq（§6.5.2 的跨事务 proof 规则）
        for (int i = 0; i < acc.del.size(); i++) {
            DelItem item = acc.del.get(i);
            // proof.seq 允许两种来源：a) == 本事务 seq（本条在 ① 新生成）；
            // b) ∈ acc.mergedFrom（从更早的 QUEUED 入口吸收过来的）。
            // 只认 "== current.seq" 是错的：§5.11.2 只要求**同 key** 时保留后写者的
            // proof，其它 key 的旧 del 会原样保留旧 proof（它的 T0 才是授权点）。
            // 要求 re-stamp 成新 seq，会让"先卸载一条、再安装一条"这种正常合并被
            // 判成非法。反过来，既非本条也非合并来源的 proof 仍然必须拦下。
            boolean own = item.proof != null && item.proof.seq == current.seq;
            boolean merged = item.proof != null && acc.mergedFrom.contains(item.proof.seq);
            if (!own && !merged) {
                throw new IllegalStateException(ERR_DEL_PROOF_INVALID
                        + "：合并后 del 的 proof 既不属于本事务也不属于任何合并来源（seq="
                        + (item.proof == null ? "null" : item.proof.seq) + "）");
            }
            String recomputed = PackStore.proofDigest(item.proof);
            if (!recomputed.equals(item.proof.digest)) {
                throw new IllegalStateException(ERR_DEL_PROOF_INVALID + "：proof digest 不自洽");
            }
        }

        Entry after = acc.isEmpty() ? null : acc;
        return new Plan(after, olds);
    }

    /** 把 b 的操作吸收进 acc：后写者覆盖。 */
    static void absorb(Entry acc, Entry b) {
        for (int i = 0; i < b.del.size(); i++) {
            DelItem d = b.del.get(i);
            String k = keyOf(d.key);
            // A.add K 之后 B.del K = 净效果为空（两条都从计划里消失）。
            // 这一条不能写成"删掉 add 再补一条 del"：那条 del 会去删一个
            // 本设计从未声明过的系统侧规则（§6.3 的原始反例）。
            boolean hadAdd = removeAdd(acc, k);
            removeDel(acc, k);
            if (!hadAdd) {
                acc.del.add(d);
            }
        }
        for (int i = 0; i < b.add.size(); i++) {
            Rules.Rule r = b.add.get(i);
            String k = keyOf(r);
            removeDel(acc, k);
            removeAdd(acc, k);
            acc.add.add(r);
        }
    }

    /** 移除同 key 的 add；返回是否确实移除了（用于“ADD 后 DEL = 净空”的判定）。 */
    private static boolean removeAdd(Entry e, String key) {
        boolean removed = false;
        for (int i = e.add.size() - 1; i >= 0; i--) {
            if (keyOf(e.add.get(i)).equals(key)) {
                e.add.remove(i);
                removed = true;
            }
        }
        return removed;
    }

    private static void removeDel(Entry e, String key) {
        for (int i = e.del.size() - 1; i >= 0; i--) {
            if (keyOf(e.del.get(i).key).equals(key)) {
                e.del.remove(i);
            }
        }
    }

    // ------------------------------------------------------------------
    // 状态迁移（§6.5.5、§6.5.7 的三阶段）
    // ------------------------------------------------------------------

    /** 阶段三：整批置 SENT（批尾 SYNC 之后一次性调用，不是逐条）。 */
    public static void markSent(Queue q, List<Entry> batch, String at) {
        for (int i = 0; i < batch.size(); i++) {
            Entry e = q.find(batch.get(i).seq);
            if (e != null && QUEUED.equals(e.state)) {
                e.state = SENT;
                e.sentAt = at;
            }
        }
    }

    public static void markConfirmed(Queue q, long seq) {
        Entry e = q.find(seq);
        if (e != null) {
            e.state = CONFIRMED;
        }
    }

    public static void expire(Queue q, long seq, String note) {
        Entry e = q.find(seq);
        if (e != null && SENT.equals(e.state)) {
            e.state = EXPIRED;
            e.note = note == null ? "系统侧状态未知" : note;
        }
    }

    public static void supersede(Queue q, long seq) {
        Entry e = q.find(seq);
        if (e != null) {
            e.state = SUPERSEDED;
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 与 PackCond.key 同口径，但只吃 act 四元组，不碰 allow。 */
    public static String keyOf(Rules.Rule r) {
        return PackCond.key(r);
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    private static void sortBySeq(List<Entry> list) {
        for (int i = 1; i < list.size(); i++) {
            Entry key = list.get(i);
            int j = i - 1;
            while (j >= 0 && list.get(j).seq > key.seq) {
                list.set(j + 1, list.get(j));
                j--;
            }
            list.set(j + 1, key);
        }
    }

    private static void sortLongs(List<Long> list) {
        for (int i = 1; i < list.size(); i++) {
            long key = list.get(i);
            int j = i - 1;
            while (j >= 0 && list.get(j) > key) {
                list.set(j + 1, list.get(j));
                j--;
            }
            list.set(j + 1, key);
        }
    }

    private static JSONObject ruleJson(Rules.Rule r) {
        JSONObject o = new JSONObject();
        try {
            o.put("src", r.src == null ? "" : r.src);
            o.put("dst", r.dst == null ? "" : r.dst);
            o.put("host", r.host == null ? "*" : r.host);
            o.put("act", r.act == null ? "" : r.act);
            o.put("allow", r.allow);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    private static Rules.Rule ruleFromJson(JSONObject o) {
        Rules.Rule r = new Rules.Rule(str(o, "src"), str(o, "dst"), str(o, "host"),
                str(o, "act"), bool(o, "allow"));
        return r;
    }

    private static JSONObject proofJson(PackStore.Proof p) {
        JSONObject o = new JSONObject();
        try {
            o.put("packId", p.packId);
            o.put("seq", p.seq);
            o.put("by", p.by);
            o.put("at", p.at);
            o.put("src", p.src == null ? "" : p.src);
            o.put("dst", p.dst == null ? "" : p.dst);
            o.put("host", p.host == null ? "" : p.host);
            o.put("act", p.act == null ? "" : p.act);
            o.put("allow", p.allow);
            o.put("group", p.group == null ? "" : p.group);
            o.put("digest", p.digest);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    private static PackStore.Proof proofFromJson(JSONObject o) {
        return new PackStore.Proof(str(o, "packId"), (long) num(o, "seq", 0),
                str(o, "by"), str(o, "at"), str(o, "src"), str(o, "dst"),
                str(o, "host"), str(o, "act"), bool(o, "allow"), str(o, "group"),
                str(o, "digest"));
    }

    private static String str(JSONObject o, String key) {
        Object v = o.opt(key);
        if (v == null || v == JSONObject.NULL) {
            return null;
        }
        return v instanceof String ? (String) v : String.valueOf(v);
    }

    private static boolean bool(JSONObject o, String key) {
        Object v = o.opt(key);
        return v instanceof Boolean && ((Boolean) v).booleanValue();
    }

    private static double num(JSONObject o, String key, double dflt) {
        Object v = o.opt(key);
        return v instanceof Number ? ((Number) v).doubleValue() : dflt;
    }

    private static JSONArray optArray(JSONObject o, String key) {
        Object v = o.opt(key);
        return v instanceof JSONArray ? (JSONArray) v : new JSONArray();
    }
}
