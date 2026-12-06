package com.lyl.nojump.core;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 「用户刚刚批准过的那一次跳转」的短期记忆。
 *
 * 一次登录/授权从来不是一个 startActivity：游戏先拉 QQ，QQ 再拉自己的授权页、
 * 甚至拉另一个包（TIM/QQ 互通），回来时又是反方向的一跳。每一步都弹窗的后果不只是烦：
 * 只要中间某一跳被我们改道，那一跳的 resultTo 就断了，上游拿不到结果 → 回 RESULT_CANCELED
 * → 游戏提示「您取消了授权」。
 *
 * 所以用户点过一次「打开」，就把这一对包记下来（含反向、含刚放行的应用自己发起的后续跳转），
 * 窗口期内直接放行 —— 一次确认，整条链原样走完，一次改写都不做。
 */
public final class Flow {
    /**
     * 回程（目标应用反过来调起来源应用）：授权完把结果送回来，通常就几秒。
     * 以前给到 2 分钟，于是用户批准一次之后，两个应用之间来回跳很久都不再问 ——
     * 现在只留 15 秒，盖住「同一个动作的回声」，超时就重新问。
     */
    private static final long REVERSE_TTL_MS = 15000L;
    /**
     * 同方向再来一次：只覆盖「一次点击被系统拆成好几次 start」（重试、resolve 后再 start）。
     *
     * 这个窗口给到 5 秒是有过的，副作用很直接：用户点「确定放行」之后，跳过去的应用
     * 他马上又退回来、再点一次同一个入口（两三秒的事），这一跳就落在窗口里被当成
     * 「同一次点击的续集」直接放过去了，连框都不弹 —— 用户的理解是「放行一次之后，
     * 短时间内这个应用想跳谁跳谁」。
     *
     * 真正被系统拆开的那几次 start 都在毫秒级到几百毫秒内（重试几十毫秒，等
     * resolve 再启动也很少超过 1 秒），所以留 1.2 秒足够，再往后就是用户的第二次动作了。
     */
    private static final long REPEAT_TTL_MS = 1200L;
    /**
     * 链路是否还在进行（只给结果日志判断用，不再参与放行）。
     * 「刚放行的目标应用自己发起的下一步」这条以前会放行 45 秒，是「授权之后一段时间
     * 不用再问」最直接的来源，现在彻底不放行 —— 它跳谁就问谁。
     */
    private static final long ACTIVE_TTL_MS = 30000L;
    private static final int MAX_PAIRS = 12;
    private static final Map<String, Long> PAIRS = new LinkedHashMap<String, Long>();
    /** 最近一次被放行的目标应用：它自己发起的跳转视为同一条链 */
    private static volatile String contPkg;
    private static volatile long contTs;

    private Flow() {
    }

    private static String key(String str, String str2) {
        return str + "|" + str2;
    }

    /** 用户点了「打开」：这一对包进入放行窗口 */
    public static void mark(String str, String str2) {
        if (str == null || str2 == null || str.isEmpty() || str2.isEmpty()) {
            return;
        }
        long jCurrentTimeMillis = System.currentTimeMillis();
        synchronized (PAIRS) {
            prune(jCurrentTimeMillis);
            PAIRS.put(key(str, str2), Long.valueOf(jCurrentTimeMillis));
            if (PAIRS.size() > MAX_PAIRS) {
                Iterator<String> it = PAIRS.keySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                }
            }
        }
        contPkg = str2;
        contTs = jCurrentTimeMillis;
        Diag.log("flow+ " + str + " -> " + str2);
    }

    /**
     * 这一跳是否属于「用户刚刚批准过的那一次」。
     *
     * 只剩两种：同方向的重来（5 秒内，一次点击被拆成几次 start），
     * 和反方向的回程（15 秒内，授权完把结果送回来）。
     * 「刚放行的应用自己发起的下一步」不再放行 —— 那正是「授权后一段时间随便跳」的来源。
     */
    public static boolean isHot(String str, String str2) {
        if (str == null || str2 == null) {
            return false;
        }
        long jCurrentTimeMillis = System.currentTimeMillis();
        synchronized (PAIRS) {
            prune(jCurrentTimeMillis);
            Long lForward = PAIRS.get(key(str, str2));
            if (lForward != null && jCurrentTimeMillis - lForward.longValue() < REPEAT_TTL_MS) {
                return true;
            }
            Long lBack = PAIRS.get(key(str2, str));
            return lBack != null && jCurrentTimeMillis - lBack.longValue() < REVERSE_TTL_MS;
        }
    }

    /**
     * 测试用：清空放行窗口。
     *
     * <p>窗口状态是进程级静态的，一个用例 mark 过之后，下一个用例会在 1.2 秒内被判成
     * 「同一次点击的续集」，于是「该弹框」的断言全都被静默放行。生产代码不调用它。
     */
    public static void clearForTest() {
        synchronized (PAIRS) {
            PAIRS.clear();
        }
        contPkg = null;
        contTs = 0L;
    }

    /** 链路进行中（只给结果日志做判断用） */
    public static boolean active() {        long jCurrentTimeMillis = System.currentTimeMillis();
        synchronized (PAIRS) {
            prune(jCurrentTimeMillis);
            if (!PAIRS.isEmpty()) {
                return true;
            }
        }
        return jCurrentTimeMillis - contTs < ACTIVE_TTL_MS;
    }

    private static void prune(long j) {
        try {
            Iterator<Map.Entry<String, Long>> it = PAIRS.entrySet().iterator();
            while (it.hasNext()) {
                Long value = it.next().getValue();
                if (value == null || j - value.longValue() >= REVERSE_TTL_MS) {
                    it.remove();
                }
            }
        } catch (Throwable unused) {
        }
    }
}
