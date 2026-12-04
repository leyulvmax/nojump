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
        /**
         * 拦截那一刻的调用方身份。
         *
         * 不能等到重放时再从快照里读：Request 的几个 uid 字段在部分 ROM 上是 final，
         * 快照复制不过来，读出来就是默认值 -1；而 -1 在系统里的含义是「用 Binder 身份」，
         * 也就是「跳转拦截」自己（1000 号之外的普通 uid），URI 授权校验必然
         * SecurityException。所以拦截时就把能用的值记下来，重放时原样写回。
         */
        public final int callingUid;
        public final int callingPid;
        public final int realUid;
        public final int realPid;

        Entry(Object request, Intent intent, String str, String str2, String str3, boolean z, long j,
              int i, int i2, int i3, int i4) {
            this.request = request;
            this.intent = intent;
            this.callerPkg = str;
            this.targetPkg = str2;
            this.host = str3;
            this.hasResult = z;
            this.ts = j;
            this.callingUid = i;
            this.callingPid = i2;
            this.realUid = i3;
            this.realPid = i4;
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
                             String host, boolean hasResult,
                             int callingUid, int callingPid, int realUid, int realPid) {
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
            linkedHashMap.put(strSubstring, new Entry(request, intent, callerPkg, targetPkg, host, hasResult,
                    System.currentTimeMillis(), callingUid, callingPid, realUid, realPid));
        }
        return strSubstring;
    }
}
