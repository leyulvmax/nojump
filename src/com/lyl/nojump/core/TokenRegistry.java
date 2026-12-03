package com.lyl.nojump.core;

import android.content.Intent;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/* JADX INFO: loaded from: classes.dex */
public final class TokenRegistry {
    private static final LinkedHashMap<String, Entry> MAP = new LinkedHashMap<>();
    private static final int MAX = 16;
    private static final long TTL_MS = 300000;

    public static final class Entry {
        public final String callerPkg;
        public final boolean hasResult;
        public final String host;
        /** 原始 Intent 的副本，只在快照不可用时兜底 */
        public final Intent intent;
        /** 原始 Request 的字段快照（见 Req.copyRequest） */
        public final Object request;
        public final String targetPkg;
        public final long ts;

        Entry(Object request, Intent intent, String str, String str2, String str3, boolean z, long j) {
            this.request = request;
            this.intent = intent;
            this.callerPkg = str;
            this.targetPkg = str2;
            this.host = str3;
            this.hasResult = z;
            this.ts = j;
        }
    }

    private TokenRegistry() {
    }

    public static Entry get(String str) {
        if (str == null) {
            return null;
        }
        LinkedHashMap<String, Entry> linkedHashMap = MAP;
        synchronized (linkedHashMap) {
            prune();
            Entry entry = linkedHashMap.get(str);
            if (entry == null) {
                return null;
            }
            if (System.currentTimeMillis() - entry.ts <= TTL_MS) {
                return entry;
            }
            linkedHashMap.remove(str);
            return null;
        }
    }

    private static void prune() {
        long jCurrentTimeMillis = System.currentTimeMillis();
        Iterator<Map.Entry<String, Entry>> it = MAP.entrySet().iterator();
        while (it.hasNext()) {
            if (jCurrentTimeMillis - it.next().getValue().ts > TTL_MS) {
                it.remove();
            }
        }
    }

    public static String put(Object request, Intent intent, String callerPkg, String targetPkg,
                             String host, boolean hasResult) {
        String strSubstring;
        LinkedHashMap<String, Entry> linkedHashMap = MAP;
        synchronized (linkedHashMap) {
            prune();
            if (linkedHashMap.size() >= MAX) {
                Iterator<Map.Entry<String, Entry>> it = linkedHashMap.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
            strSubstring = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            linkedHashMap.put(strSubstring, new Entry(request, intent, callerPkg, targetPkg, host, hasResult, System.currentTimeMillis()));
        }
        return strSubstring;
    }
}
