package com.lyl.nojump.data;

import android.content.Context;

import com.lyl.nojump.core.Rules;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;

/**
 * 系统侧快照 → 本机镜像的"保留合并"。
 *
 * <p><b>为什么需要它：</b>{@code /data/system/appjump/rules.json} 是 Hook 侧用
 * {@link Rules#toJson()} 整份重写的，而 App 侧的"包分组"（{@code group = "pkg:<packId>"}）
 * 只有 App 知道。派发链路是这样丢的：
 *
 * <ol>
 *   <li>装包 drain 逐条发 {@code OP_ADD_RULE}，Hook 侧 {@code new Rules.Rule(...)}
 *       不带 group —— 落盘的那一条 group 是空串；</li>
 *   <li>Hook 紧接着把 {@code RuleOps.snapshot()} 通过 {@code EXTRA_SNAPSHOT} 推回
 *       BridgeActivity，后者直接 {@code saveSnapshot} 覆盖镜像 → 分组当场没了；</li>
 *   <li>{@code LiveSync} 按 mtime 拉取时又来一遍；</li>
 * </ol>
 *
 * <p>分组一丢，{@link PackStore#deletable} 的 C3（{@code mirror.group == "pkg:P"}）在真机
 * 永不成立，卸载包就恒回 {@code R_LOCAL_ONLY} —— 规则装进去了却永远删不掉。
 *
 * <p><b>合并规则（只读 App 独有的字段，其余一律以系统侧为准）：</b>
 *
 * <ul>
 *   <li>规则按 {@code (src, dst, host, act)} <b>精确四元组</b>配对。不做
 *       {@code canonicalAct} 折叠，也不用 {@code PackCond.key} 反构 —— 派发时载荷是照抄镜像的，
 *       折叠会把"小程序若干中转页"合成一个 key，反而配错。</li>
 *   <li>系统侧那条<b>已有非空 group 就一律不动</b>（系统侧可能刚被 SYNC 合并过、
 *       或者 App 侧镜像反而旧了）。</li>
 *   <li>{@code disabledGroups} 以镜像为准：这张表只有 App 会写，系统侧只是被动接收。
 *       镜像里没有这个字段（老版本文件）时不动系统侧那份。</li>
 * </ul>
 *
 * <p>没发生任何改动时<b>原样返回入参</b>：避免无谓地重写文件、把 mtime 搅动起来，
 * 那会让 {@code LiveSync} 和自己互相触发出一次多余的界面重绘。
 */
public final class MirrorMerge {

    private MirrorMerge() {
    }

    /**
     * 合并一份系统侧 JSON 与一份镜像 JSON。
     *
     * @param systemJson 系统侧 {@code rules.json} 正文；不是 JSON 对象时原样返回
     * @param mirrorJson 本机镜像正文；为 null / 不是 JSON 时原样返回 systemJson
     * @return 合并后的正文（未改动时就是 systemJson 本身）
     */
    public static String merge(String systemJson, String mirrorJson) {
        if (systemJson == null || !systemJson.startsWith("{")) {
            return systemJson;
        }
        if (mirrorJson == null || !mirrorJson.startsWith("{")) {
            return systemJson;
        }
        try {
            Rules sys = Rules.fromJson(systemJson);
            Rules mir = Rules.fromJson(mirrorJson);
            boolean touched = false;

            Map<String, String> groups = new HashMap<String, String>();
            for (int i = 0; i < mir.rules.size(); i++) {
                Rules.Rule r = mir.rules.get(i);
                if (r.group != null && !r.group.isEmpty()) {
                    groups.put(key(r), r.group);
                }
            }
            if (!groups.isEmpty()) {
                for (int i = 0; i < sys.rules.size(); i++) {
                    Rules.Rule r = sys.rules.get(i);
                    if (r.group != null && !r.group.isEmpty()) {
                        continue;                       // 系统侧已有分组：它更新，别覆盖
                    }
                    String g = groups.get(key(r));
                    if (g != null) {
                        r.group = g;
                        touched = true;
                    }
                }
            }

            // disabledGroups：只有 App 会改，镜像即权威。
            // 但要确认镜像里真有这个字段 —— 老版本镜像没有它，此时清空会把用户关掉的组全打开。
            if (hasKey(mirrorJson, "disabledGroups")
                    && !sameList(sys.disabledGroups, mir.disabledGroups)) {
                sys.disabledGroups.clear();
                sys.disabledGroups.addAll(mir.disabledGroups);
                touched = true;
            }

            return touched ? sys.toJson() : systemJson;
        } catch (Throwable unused) {
            // 合并是"锦上添花"：任何异常都退回系统侧原文，绝不能让一次拉取失败。
            return systemJson;
        }
    }

    /**
     * 读本地镜像 → 合并 → 返回可落盘的正文。读不到镜像时原样返回 systemJson。
     */
    public static String mergeWithLocal(Context context, String systemJson) {
        return merge(systemJson, readMirror(context));
    }

    /** 读 {@code files/rules.json} 原文；不存在 / 读失败返回 null（不是空串）。 */
    public static String readMirror(Context context) {
        if (context == null) {
            return null;
        }
        try {
            File dir = context.getFilesDir();
            if (dir == null) {
                return null;
            }
            File file = new File(dir, "rules.json");
            if (!file.isFile()) {
                return null;
            }
            FileInputStream in = new FileInputStream(file);
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream(8192);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                return new String(out.toByteArray(), "UTF-8");
            } finally {
                in.close();
            }
        } catch (Throwable unused) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 工具

    /**
     * 精确四元组。act 的 {@code null}/空串按 {@code "*"} 归一 —— 与
     * {@link Rules.Rule#Rule(String, String, String, String, boolean)} 的构造语义一致，
     * 否则 OP_ADD 补过星的那条会和镜像里那条永远配不上。
     */
    static String key(Rules.Rule r) {
        String act = (r.act == null || r.act.isEmpty()) ? "*" : r.act;
        return nz(r.src) + "\u0001" + nz(r.dst) + "\u0001" + nz(r.host) + "\u0001" + act;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    private static boolean sameList(List<String> a, List<String> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            String x = a.get(i);
            String y = b.get(i);
            if (x == null ? y != null : !x.equals(y)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasKey(String json, String name) {
        try {
            return new JSONObject(json).has(name);
        } catch (Throwable unused) {
            return false;
        }
    }

    /** 只在测试/排查时用：把分组情况打成人读的一行。 */
    static String dumpGroups(Rules rules) {
        StringBuilder sb = new StringBuilder();
        for (Iterator<Rules.Rule> it = rules.rules.iterator(); it.hasNext(); ) {
            Rules.Rule r = it.next();
            if (r.group != null && !r.group.isEmpty()) {
                if (sb.length() > 0) {
                    sb.append(", ");
                }
                sb.append(r.src).append("->").append(r.dst).append('[').append(r.act).append("]=").append(r.group);
            }
        }
        return sb.toString();
    }
}
