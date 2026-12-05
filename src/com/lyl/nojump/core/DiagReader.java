package com.lyl.nojump.core;

import android.content.Context;

import com.lyl.nojump.data.RootShell;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 读诊断事件给界面和导出用。
 *
 * 数据和 history 一样落在 /data/system/appjump/ 下，App 侧靠 root 读；
 * 读不到就返回空列表 —— 不报错、不弹窗，界面自己显示「暂无记录」。
 */
public final class DiagReader {

    private DiagReader() {
    }

    public static final class Item {
        public long t;
        public int seq;
        public String ev = "";
        public String ch = "";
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
        public String filter = "";
        public String token = "";
        public String creator = "";
        public String err = "";
        public int flags;
        public boolean explicit;
        public boolean resolved;

        /** 列表里那行「来源 → 目标」 */
        public String route() {
            String from = caller == null || caller.isEmpty() ? "未解析来源" : caller;
            String to;
            if (target != null && !target.isEmpty()) {
                to = target;
            } else if (creator != null && !creator.isEmpty()) {
                to = "（PendingIntent：" + creator + "）";
            } else {
                to = "未解析目标";
            }
            return from + " → " + to;
        }
    }

    /**
     * 尾部若干条，按时间正序返回。
     *
     * @param max 最多这么多条；<=0 表示不限
     */
    public static List<Item> tail(Context ctx, int max) {
        ArrayList<Item> out = new ArrayList<Item>();
        String text = readAll(ctx);
        if (text == null || text.isEmpty()) {
            return out;
        }
        String[] lines = text.split("\n");
        for (int i = 0; i < lines.length; i++) {
            String s = lines[i].trim();
            if (s.length() < 2 || s.charAt(0) != '{') {
                continue;
            }
            Item it = parse(s);
            if (it != null) {
                out.add(it);
            }
        }
        if (max > 0 && out.size() > max) {
            return new ArrayList<Item>(out.subList(out.size() - max, out.size()));
        }
        return out;
    }

    /** meta：总条数、丢弃数、最后时间。读不到就给 0，界面照常显示 */
    public static long[] meta(Context ctx) {
        long[] r = new long[]{0L, 0L, 0L};
        try {
            String s = readSys(K.DIAG_META, new File(ctx.getFilesDir(), "diag/meta.json").getAbsolutePath());
            if (s == null || s.isEmpty()) {
                return r;
            }
            JSONObject o = new JSONObject(s);
            r[0] = o.optLong("written", 0L);
            r[1] = o.optLong("dropped", 0L);
            r[2] = o.optLong("lastTs", 0L);
        } catch (Throwable unused) {
        }
        return r;
    }

    private static String readAll(Context ctx) {
        return readSys(K.DIAG_EVENTS, new File(ctx.getFilesDir(), "diag/events.jsonl").getAbsolutePath());
    }

    /** 系统侧优先（root），失败回落 App 私有镜像 */
    private static String readSys(String sysPath, String fallback) {
        try {
            if (RootShell.available()) {
                String s = RootShell.read(sysPath);
                if (s != null && !s.isEmpty()) {
                    return s;
                }
            }
        } catch (Throwable unused) {
        }
        try {
            File f = new File(fallback);
            if (!f.exists() || f.length() <= 0) {
                return null;
            }
            InputStreamReader r = new InputStreamReader(new FileInputStream(f), StandardCharsets.UTF_8);
            try {
                StringBuilder sb = new StringBuilder(8192);
                char[] buf = new char[8192];
                int n;
                while ((n = r.read(buf)) > 0) {
                    sb.append(buf, 0, n);
                }
                return sb.toString();
            } finally {
                try {
                    r.close();
                } catch (Throwable unused) {
                }
            }
        } catch (Throwable unused) {
            return null;
        }
    }

    private static Item parse(String s) {
        try {
            JSONObject o = new JSONObject(s);
            Item it = new Item();
            it.t = o.optLong("t", 0L);
            it.seq = o.optInt("seq", 0);
            it.ev = o.optString("ev", "");
            it.ch = o.optString("ch", "");
            it.caller = o.optString("caller", "");
            it.uid = o.optInt("uid", 0);
            it.target = o.optString("target", "");
            it.comp = o.optString("comp", "");
            it.act = o.optString("act", "");
            it.action = o.optString("action", "");
            it.pkg = o.optString("pkg", "");
            it.scheme = o.optString("scheme", "");
            it.host = o.optString("host", "");
            it.mime = o.optString("mime", "");
            it.decision = o.optString("decision", "");
            it.reason = o.optString("reason", "");
            it.filter = o.optString("filter", "");
            it.token = o.optString("token", "");
            it.creator = o.optString("creator", "");
            it.err = o.optString("err", "");
            it.flags = o.optInt("flags", 0);
            it.explicit = o.optBoolean("explicit", false);
            it.resolved = o.optBoolean("resolved", false);
            return it;
        } catch (Throwable unused) {
            return null;
        }
    }
}
