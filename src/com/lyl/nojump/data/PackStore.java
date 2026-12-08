package com.lyl.nojump.data;

import com.lyl.nojump.core.Rules;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.Charset;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;

/**
 * 规则包的本地记录（packs.json）与删除授权证明（DelProof）。
 *
 * <p>对应 v15 §5.1-§5.5（所有权）、§5.9（D1-D4）、§5.11（DelProof）、§12.1。
 *
 * <p>两条容易写错的语义，先写在最前面：
 * <ul>
 *   <li>key 不含 allow，所以"同 key"不等于"同一条规则"。判定归属必须
 *       <b>key + allow 一起比</b>（C1），否则用户把判定从禁止改成放行后，
 *       卸载会把这条改过的规则删掉。</li>
 *   <li>DelProof 的 digest 输入不是竖线拼接，而是 §5.11.6 的
 *       "带长度前缀的定序文本 + UTF-8"。值里含 ':' / 含 LF 都不会有歧义。</li>
 * </ul>
 */
public final class PackStore {

    private PackStore() {
    }

    // ---- 错误码（§13） ----
    public static final String ERR_IO_META = "ERR_IO_META";
    public static final String ERR_DEL_PROOF_INVALID = "ERR_DEL_PROOF_INVALID";
    public static final String ERR_PACK_OWNERSHIP_CONFLICT = "ERR_PACK_OWNERSHIP_CONFLICT";

    /** detached[].why 的四个取值（§5.3）。 */
    public static final String WHY_C1_ALLOW = "C1_ALLOW";
    public static final String WHY_C2_MISSING = "C2_MISSING";
    public static final String WHY_C3_GROUP = "C3_GROUP";
    public static final String WHY_C4_DETACHED = "C4_DETACHED";

    private static final Charset UTF8 = Charset.forName("UTF-8");

    // ------------------------------------------------------------------
    // 数据结构
    // ------------------------------------------------------------------

    /** 一条归属记录：key 的四个字段 + allow（allow 必须一起比，见 §5.1 C1）。 */
    public static final class Record {
        public final String src;
        public final String dst;
        public final String host;
        public final String act;
        public final boolean allow;

        public Record(String src, String dst, String host, String act, boolean allow) {
            this.src = src;
            this.dst = dst;
            this.host = host;
            this.act = act;
            this.allow = allow;
        }

        public Record(Rules.Rule r) {
            this(r.src, r.dst, r.host, r.act, r.allow);
        }

        /** 与 {@link PackCond#key(Rules.Rule)} 同口径：host 恒 "*"、act 折叠。 */
        public String key() {
            String folded = act == null ? "" : Rules.canonicalAct(act);
            return (src == null ? "" : src) + "|" + (dst == null ? "" : dst)
                    + "|*|" + (folded == null ? "" : folded);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("src", src == null ? "" : src);
                o.put("dst", dst == null ? "" : dst);
                o.put("host", host == null ? "*" : host);
                o.put("act", act == null ? "" : act);
                o.put("allow", allow);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
            return o;
        }

        static Record fromJson(JSONObject o) {
            return new Record(str(o, "src"), str(o, "dst"), str(o, "host"),
                    str(o, "act"), bool(o, "allow"));
        }
    }

    /** 已脱离本包管理的规则：为什么脱离、什么时候脱离。 */
    public static final class Detached {
        public final Record record;
        public final String at;
        public final String why;

        public Detached(Record record, String at, String why) {
            this.record = record;
            this.at = at;
            this.why = why;
        }

        public JSONObject toJson() {
            JSONObject o = record.toJson();
            try {
                o.put("at", at);
                o.put("why", why);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
            return o;
        }

        static Detached fromJson(JSONObject o) {
            return new Detached(Record.fromJson(o), str(o, "at"), str(o, "why"));
        }
    }

    /** packs.json 里的一条包记录。 */
    public static final class Pack {
        public final String packId;
        public final String groupId;
        public final String name;
        public final int packVersion;
        public final String installedAt;
        public final long installSeq;
        public final List<Record> rules = new ArrayList<Record>();
        public final List<Detached> detached = new ArrayList<Detached>();

        public Pack(String packId, String groupId, String name, int packVersion,
                    String installedAt, long installSeq) {
            this.packId = packId;
            this.groupId = groupId;
            this.name = name;
            this.packVersion = packVersion;
            this.installedAt = installedAt;
            this.installSeq = installSeq;
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("packId", packId);
                o.put("groupId", groupId == null ? "pkg:" + packId : groupId);
                o.put("name", name == null ? "" : name);
                o.put("packVersion", packVersion);
                o.put("installedAt", installedAt == null ? "" : installedAt);
                o.put("installSeq", installSeq);
                JSONArray rs = new JSONArray();
                for (int i = 0; i < rules.size(); i++) {
                    rs.put(rules.get(i).toJson());
                }
                o.put("rules", rs);
                JSONArray ds = new JSONArray();
                for (int i = 0; i < detached.size(); i++) {
                    ds.put(detached.get(i).toJson());
                }
                o.put("detached", ds);
            } catch (JSONException e) {
                throw new IllegalStateException(e);
            }
            return o;
        }

        static Pack fromJson(JSONObject o) {
            Pack p = new Pack(str(o, "packId"),
                    str(o, "groupId"),
                    str(o, "name"),
                    (int) num(o, "packVersion", 0),
                    str(o, "installedAt"),
                    (long) num(o, "installSeq", 0));
            JSONArray rs = array(o, "rules");
            for (int i = 0; i < rs.length(); i++) {
                Object item = rs.opt(i);
                if (item instanceof JSONObject) {
                    p.rules.add(Record.fromJson((JSONObject) item));
                }
            }
            JSONArray ds = array(o, "detached");
            for (int i = 0; i < ds.length(); i++) {
                Object item = ds.opt(i);
                if (item instanceof JSONObject) {
                    p.detached.add(Detached.fromJson((JSONObject) item));
                }
            }
            return p;
        }
    }

    /** packs.json 的内存形态。 */
    public static final class Store {
        public final List<Pack> packs = new ArrayList<Pack>();

        public Pack find(String packId) {
            for (int i = 0; i < packs.size(); i++) {
                if (packs.get(i).packId.equals(packId)) {
                    return packs.get(i);
                }
            }
            return null;
        }
    }

    // ------------------------------------------------------------------
    // packs.json 读写
    // ------------------------------------------------------------------

    public static Store fromJson(String text) {
        Store store = new Store();
        if (text == null || text.trim().isEmpty()) {
            return store;   // 空文件 = 没有任何包；不是错误
        }
        JSONObject top;
        try {
            top = new JSONObject(text);
        } catch (JSONException e) {
            throw new IllegalStateException(ERR_IO_META + "：packs.json 无法解析", e);
        }
        JSONArray arr = array(top, "packs");
        for (int i = 0; i < arr.length(); i++) {
            Object item = arr.opt(i);
            if (item instanceof JSONObject) {
                store.packs.add(Pack.fromJson((JSONObject) item));
            }
        }
        return store;
    }

    public static String toJson(Store store) {
        JSONObject top = new JSONObject();
        JSONArray arr = new JSONArray();
        try {
            for (int i = 0; i < store.packs.size(); i++) {
                arr.put(store.packs.get(i).toJson());
            }
            top.put("packs", arr);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
        return top.toString();
    }

    // ------------------------------------------------------------------
    // 所有权
    // ------------------------------------------------------------------

    public static List<Record> owned(Store store, String packId) {
        Pack p = store.find(packId);
        if (p == null) {
            return new ArrayList<Record>();
        }
        return new ArrayList<Record>(p.rules);
    }

    public static void put(Store store, Pack p) {
        Pack old = store.find(p.packId);
        if (old != null) {
            store.packs.remove(old);
        }
        store.packs.add(p);
    }

    public static void remove(Store store, String packId) {
        Pack old = store.find(packId);
        if (old != null) {
            store.packs.remove(old);
        }
    }

    /** 把一条 owned 记为"已脱离"，同时从 owned 移除（§5.4）。 */
    public static void markDetached(Store store, String packId, Rules.Rule rule, String why) {
        Pack p = store.find(packId);
        if (p == null || rule == null) {
            return;
        }
        Record rec = new Record(rule);
        p.detached.add(new Detached(rec, nowIso(), why));
        for (int i = p.rules.size() - 1; i >= 0; i--) {
            if (p.rules.get(i).key().equals(rec.key())
                    && p.rules.get(i).allow == rec.allow) {
                p.rules.remove(i);
            }
        }
    }

    /**
     * 这条 owned 记录现在还能不能删（§5.9 的 D1-D4）。
     *
     * <p>D1 由"调用方手里就有这条 owned 记录"隐含；D2/D3/D4 在这里判。
     * <b>快照不参与</b>：快照只能说明"曾经有什么"，不能授权删除"现在有什么"。
     */
    public static boolean deletable(Record e, Rules mirror, String groupId) {
        if (e == null || mirror == null) {
            return false;
        }
        Rules.Rule r = findByKey(mirror, e.key());
        if (r == null) {
            return false;                                   // D2 失配
        }
        if (r.allow != e.allow) {
            return false;                                   // C1 的 allow 部分
        }
        if (groupId == null || !groupId.equals(r.group)) {
            return false;                                   // D3：用户改了分组
        }
        return true;                                        // D4 由 owned 不含 detached 保证
    }

    /** 按 key 在镜像里找规则；找不到返回 null。 */
    public static Rules.Rule findByKey(Rules mirror, String key) {
        if (mirror == null || key == null) {
            return null;
        }
        for (int i = 0; i < mirror.rules.size(); i++) {
            Rules.Rule r = mirror.rules.get(i);
            if (PackCond.key(r).equals(key)) {
                return r;
            }
        }
        return null;
    }

    /**
     * 重新托管一条 detached 记录（§5.10）。必须显式调用，不自动接管。
     *
     * <p>条件：镜像里有同 key 且 allow 相同的规则，且该 key 当前不属于任何包。
     * 成功返回 true，并把记录从 detached 移回 rules。
     */
    public static boolean reclaim(Store store, String packId, Rules mirror, Record rec) {
        Pack p = store.find(packId);
        if (p == null || rec == null || mirror == null) {
            return false;
        }
        Rules.Rule r = findByKey(mirror, rec.key());
        if (r == null || r.allow != rec.allow) {
            return false;
        }
        // 该 key 不能再被别的包认领（包括本包已经拥有）
        for (int i = 0; i < store.packs.size(); i++) {
            Pack other = store.packs.get(i);
            for (int k = 0; k < other.rules.size(); k++) {
                if (other.rules.get(k).key().equals(rec.key())) {
                    return false;
                }
            }
        }
        int idx = -1;
        for (int i = 0; i < p.detached.size(); i++) {
            Detached d = p.detached.get(i);
            if (d.record.key().equals(rec.key()) && d.record.allow == rec.allow) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            return false;
        }
        p.detached.remove(idx);
        p.rules.add(rec);
        return true;
    }

    /**
     * 按镜像重算 owned（§5.9）。<b>只认领"本次恢复真正新增的"</b>，不认领孤儿。
     *
     * @param ownedBefore   恢复前的 owned key 集合
     * @param addedByRestore 本次恢复新增到镜像的 key 集合
     */
    public static void rebuildOwned(Store store, String packId, Rules mirror,
                                    java.util.Set<String> ownedBefore,
                                    java.util.Set<String> addedByRestore) {
        Pack p = store.find(packId);
        if (p == null || mirror == null) {
            return;
        }
        String group = "pkg:" + packId;
        List<Record> next = new ArrayList<Record>();
        // 1) 原来就属于本包、且当前仍满足 C1-C4 的，保留
        for (int i = 0; i < p.rules.size(); i++) {
            Record e = p.rules.get(i);
            if (ownedBefore != null && !ownedBefore.contains(e.key())) {
                continue;
            }
            Rules.Rule r = findByKey(mirror, e.key());
            if (r == null || r.allow != e.allow || !group.equals(r.group)) {
                continue;
            }
            next.add(e);
        }
        // 2) 本次恢复新增的，认领
        if (addedByRestore != null) {
            for (Iterator<String> it = addedByRestore.iterator(); it.hasNext(); ) {
                String key = it.next();
                Rules.Rule r = findByKey(mirror, key);
                if (r == null) {
                    continue;
                }
                if (!group.equals(r.group)) {
                    continue;       // 恢复时没写进本包的分组，不认领
                }
                Record rec = new Record(r);
                if (!containsKey(next, rec.key())) {
                    next.add(rec);
                }
            }
        }
        p.rules.clear();
        p.rules.addAll(next);
    }

    private static boolean containsKey(List<Record> list, String key) {
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).key().equals(key)) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------
    // DelProof（§5.11）
    // ------------------------------------------------------------------

    /** 删除授权证明。digest 不参与自身计算。 */
    public static final class Proof {
        public final String packId;
        public final long seq;
        public final String by;
        public final String at;
        public final String src;
        public final String dst;
        public final String host;
        public final String act;
        public final boolean allow;
        public final String group;
        public final String digest;

        public Proof(String packId, long seq, String by, String at,
                     String src, String dst, String host, String act,
                     boolean allow, String group, String digest) {
            this.packId = packId;
            this.seq = seq;
            this.by = by;
            this.at = at;
            this.src = src;
            this.dst = dst;
            this.host = host;
            this.act = act;
            this.allow = allow;
            this.group = group;
            this.digest = digest;
        }
    }

    /**
     * 在事务 ① 之前生成一条证明（T0，此时镜像/owned 还是提交前状态）。
     *
     * @param by uninstall / update / restore
     */
    public static Proof proofMake(String packId, long seq, String by, String at, Rules.Rule target) {
        if (target == null) {
            throw new IllegalArgumentException("target == null");
        }
        if (seq < 1) {
            throw new IllegalArgumentException("seq 必须 >= 1，实际 " + seq);
        }
        if (at == null || !at.matches("^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}Z$")) {
            throw new IllegalArgumentException("at 必须是 yyyy-MM-dd'T'HH:mm:ss'Z'，实际 " + at);
        }
        Proof p = new Proof(packId, seq, by, at,
                target.src, target.dst, target.host, target.act, target.allow,
                target.group, null);
        String digest = proofDigest(p);
        return new Proof(packId, seq, by, at,
                target.src, target.dst, target.host, target.act, target.allow,
                target.group, digest);
    }

    /**
     * §5.11.6 的规范序列化：11 行、UTF-8、单 LF 结尾、无 BOM、无 CR。
     *
     * <p>字段顺序是定义的一部分，不得重排；长度一律按 <b>UTF-8 字节数</b>
     * （不是 String.length()，那是 UTF-16 单元数）；显式 UTF-8。
     */
    public static String proofCanonical(Proof p) {
        StringBuilder b = new StringBuilder(256);
        b.append("NoJump-DelProof-v1").append('\n');
        appendField(b, "packId", p.packId);
        appendField(b, "seq", Long.toString(p.seq));
        appendField(b, "by", p.by);
        appendField(b, "at", p.at);
        appendField(b, "key.src", p.src);
        appendField(b, "key.dst", p.dst);
        appendField(b, "key.host", p.host);
        appendField(b, "key.act", p.act);
        appendField(b, "allow", p.allow ? "true" : "false");
        appendField(b, "group", p.group);
        return b.toString();
    }

    private static void appendField(StringBuilder b, String name, String value) {
        b.append(name).append(':');
        if (value == null) {
            b.append("-1:");
        } else {
            b.append(value.getBytes(UTF8).length).append(':').append(value);
        }
        b.append('\n');
    }

    /** sha256(proofCanonical(p)) -> 64 个小写十六进制字符（共 256 bit）。 */
    public static String proofDigest(Proof p) {
        return sha256Hex(proofCanonical(p).getBytes(UTF8));
    }

    /**
     * §5.11.3 的 S1：证明是否仍然自洽，且指向的是这一条。
     *
     * <p>不成立就不发 DEL，条目转 CONFLICT —— 这是"sysq 被外部改动/版本不兼容"的信号，
     * 不能猜。
     */
    public static boolean proofVerify(Proof p, Rules.Rule item, long entrySeq, String entryPackId) {
        if (p == null || item == null) {
            return false;
        }
        String recomputed = proofDigest(p);
        if (p.digest == null || !p.digest.equals(recomputed)) {
            return false;
        }
        if (p.seq != entrySeq) {
            return false;
        }
        if (entryPackId == null || !entryPackId.equals(p.packId)) {
            return false;
        }
        return eq(p.src, item.src) && eq(p.dst, item.dst)
                && eq(p.host, item.host) && eq(p.act, item.act)
                && p.allow == item.allow;
    }

    /**
     * 反解析一条规范序列化文本（§5.11.6 的"按字节 + 长度前缀读"）。
     *
     * <p><b>禁止</b>先按 LF split —— 值里含 LF 时字段边界会错位，
     * 长度前缀的全部价值就在这里。
     *
     * @throws IllegalArgumentException 结构不合法
     */
    public static Proof proofParse(String text) {
        if (text == null) {
            throw new IllegalArgumentException("proof == null");
        }
        byte[] bytes = text.getBytes(UTF8);
        int[] pos = {0};
        String header = readLine(bytes, pos);
        if (!"NoJump-DelProof-v1".equals(header)) {
            throw new IllegalArgumentException("首行不是 NoJump-DelProof-v1");
        }
        String[] names = {"packId", "seq", "by", "at", "key.src", "key.dst",
                "key.host", "key.act", "allow", "group"};
        String[] values = new String[names.length];
        for (int i = 0; i < names.length; i++) {
            String name = readUntil(bytes, pos, ':');
            if (!names[i].equals(name)) {
                throw new IllegalArgumentException("字段名错位：期望 " + names[i] + "，实际 " + name);
            }
            String lenText = readUntil(bytes, pos, ':');
            int len;
            try {
                len = Integer.parseInt(lenText);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("长度不是整数：" + lenText);
            }
            if (len < -1) {
                throw new IllegalArgumentException("长度非法：" + len);
            }
            int n = Math.max(0, len);
            if (pos[0] + n > bytes.length) {
                throw new IllegalArgumentException("值长度超出字节流");
            }
            String value = len < 0 ? null : new String(bytes, pos[0], n, UTF8);
            pos[0] += n;
            if (pos[0] >= bytes.length || bytes[pos[0]] != '\n') {
                throw new IllegalArgumentException("值后必须紧跟一个 LF");
            }
            pos[0]++;
            values[i] = value;
        }
        if (pos[0] != bytes.length) {
            throw new IllegalArgumentException("字段读完后仍有剩余字节");
        }
        long seq;
        try {
            seq = Long.parseLong(values[1]);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("seq 不是整数");
        }
        if (!"true".equals(values[8]) && !"false".equals(values[8])) {
            throw new IllegalArgumentException("allow 必须是 true/false");
        }
        return new Proof(values[0], seq, values[2], values[3], values[4], values[5],
                values[6], values[7], "true".equals(values[8]), values[9], null);
    }

    private static String readLine(byte[] bytes, int[] pos) {
        int start = pos[0];
        while (pos[0] < bytes.length && bytes[pos[0]] != '\n') {
            pos[0]++;
        }
        if (pos[0] >= bytes.length) {
            throw new IllegalArgumentException("缺少结尾 LF");
        }
        String s = new String(bytes, start, pos[0] - start, UTF8);
        pos[0]++;
        return s;
    }

    private static String readUntil(byte[] bytes, int[] pos, char stop) {
        int start = pos[0];
        while (pos[0] < bytes.length && bytes[pos[0]] != (byte) stop) {
            pos[0]++;
        }
        if (pos[0] >= bytes.length) {
            throw new IllegalArgumentException("缺少分隔符 " + stop);
        }
        String s = new String(bytes, start, pos[0] - start, UTF8);
        pos[0]++;
        return s;
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] out = md.digest(data);
            StringBuilder b = new StringBuilder(64);
            for (int i = 0; i < out.length; i++) {
                int v = out[i] & 0xFF;
                if (v < 16) {
                    b.append('0');
                }
                b.append(Integer.toHexString(v));
            }
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    // ------------------------------------------------------------------
    // 小工具
    // ------------------------------------------------------------------

    /** 固定 UTC 秒级时间戳，格式与 §5.11.6 的 at 一致。 */
    public static String nowIso() {
        java.text.SimpleDateFormat f =
                new java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US);
        f.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
        return f.format(new java.util.Date());
    }

    private static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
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

    private static JSONArray array(JSONObject o, String key) {
        Object v = o.opt(key);
        return v instanceof JSONArray ? (JSONArray) v : new JSONArray();
    }
}
