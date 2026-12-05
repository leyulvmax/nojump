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

    /**
     * 只读查询，**不会**消费条目。
     *
     * 重放流程一律用 {@link #consume}：这里取到之后再到别处 remove 是两个非原子步骤，
     * 并发下同一个 token 会被两个线程同时拿走，于是同一次跳转被放行两遍。
     * 保留这个方法只是为了诊断和排查，不要在启动链路上用。
     */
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

    /**
     * 一次性消费：取到即删除，同一个 token 在并发下最多只有一个调用者拿得到。
     *
     * 「检查存在」和「删除」必须在同一把锁里完成，所以这里是 remove 之后再看时间戳，
     * 而不是先 get 再 remove —— 后者两个线程可以都 get 成功。
     * 不存在、已消费、已过期、格式错，一律返回 null，由调用方安全地放弃这次重放。
     */
    public static Entry consume(String str) {
        if (str == null || str.length() == 0) {
            return null;
        }
        LinkedHashMap<String, Entry> linkedHashMap = MAP;
        synchronized (linkedHashMap) {
            prune();
            Entry entry = linkedHashMap.remove(str);
            if (entry == null) {
                return null;
            }
            return System.currentTimeMillis() - entry.ts <= TTL_MS ? entry : null;
        }
    }

    /** 明确丢弃（用户点了「阻止本次」或取消）：别让这条留给 5 分钟后的任何一次重放 */
    public static boolean discard(String str) {
        if (str == null || str.length() == 0) {
            return false;
        }
        LinkedHashMap<String, Entry> linkedHashMap = MAP;
        synchronized (linkedHashMap) {
            return linkedHashMap.remove(str) != null;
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
