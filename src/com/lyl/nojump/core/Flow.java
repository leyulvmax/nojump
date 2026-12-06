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

    /** 未命中：这一跳不属于「刚批准过的那一次」 */
    public static final int MISS = 0;
    /** 同方向命中：来源→目标，与批准时一致 */
    public static final int FORWARD = 1;
    /** 反方向命中：目标→来源，授权完回传结果 */
    public static final int BACK = 2;
    /** 同应用命中：来源就是目标，只有 1.2 秒那一档 */
    public static final int SAME = 3;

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
     * 这一跳属于「用户刚刚批准过的那一次」的哪个方向。
     *
     * 判据和时间窗一点没动，只是把「命中」拆成三种，好让调用方在诊断里写清楚
     * 这次放行到底是被哪一档豁免掉的 —— 以前只知道命中了，看不出方向。
     *
     * 顺带修了同应用的一处错：同应用的来源和目标同名，正向 key 与反向 key 拼出来
     * 是同一个字符串，于是 1.2 秒的那一档会被反向的 15 秒顶掉。现在同应用只认
     * 1.2 秒，命中记为 {@link #SAME}。
     */
    public static int hit(String str, String str2) {
        if (str == null || str2 == null) {
            return MISS;
        }
        long jCurrentTimeMillis = System.currentTimeMillis();
        boolean zSame = str.equals(str2);
        synchronized (PAIRS) {
            prune(jCurrentTimeMillis);
            Long lForward = PAIRS.get(key(str, str2));
            if (lForward != null && jCurrentTimeMillis - lForward.longValue() < REPEAT_TTL_MS) {
                return zSame ? SAME : FORWARD;
            }
            // 同应用没有「回程」可言：它就是自己。不挡住的话这一档会变成 15 秒。
            if (zSame) {
                return MISS;
            }
            Long lBack = PAIRS.get(key(str2, str));
            return lBack != null && jCurrentTimeMillis - lBack.longValue() < REVERSE_TTL_MS ? BACK : MISS;
        }
    }

    /**
     * 这一跳是否属于「用户刚刚批准过的那一次」。
     *
     * 只剩两种：同方向的重来（1.2 秒内，一次点击被拆成几次 start），
     * 和反方向的回程（15 秒内，授权完把结果送回来）。
     * 「刚放行的应用自己发起的下一步」不再放行 —— 那正是「授权后一段时间随便跳」的来源。
     *
     * 同应用（来源 == 目标）只有 1.2 秒，没有 15 秒那一档 —— 否则「回程」的 key
     * 会和正向重合，用户点过一次允许，同应用里十几秒都不再问。
     */
    public static boolean isHot(String str, String str2) {
        return hit(str, str2) != MISS;
    }

    /**
     * 这次启动是否真的成立 —— 只有成立才允许建立上面的记忆。
     *
     * 以前 {@link #mark} 在「取到 token、换回原始请求」之后立刻调用，可那时
     * execute 还没返回。系统真把这次启动挡掉（返回码 4 起）时，窗口照样留下，
     * 于是「一次没成功的启动」也能换来后续十几秒的豁免 —— 等于用时间掩盖失败。
     *
     * 判定沿用项目里已有的口径：0 SUCCESS / 1 RETURN_INTENT_TO_CALLER /
     * 2 TASK_TO_FRONT / 3 DELIVERED_TO_TOP 都算成立，4 起才算被挡。
     * 抛异常、拿不到返回值，一律不算成立。
     *
     * <p>只接受 {@code 0 <= code < 4} 的闭区间：负数一律不算。真机上
     * {@code ActivityStarter#execute} 返回的是 AOSP 的 {@code ActivityManager.START_*}，
     * 取值只有 0~6，负数不会出现 —— 这一条是防御性收窄，不是行为变更。
     *
     * <p>{@code START_RESTARTED = 6} 本轮仍然排除（见下），理由不是「它一定是失败」，
     * 而是**没有项目内实测证据**证明它在相关路径上都代表目标已按预期启动：
     * Flow 的作用是「放宽拦截」，证据不足时取保守口径，宁可多问一次，
     * 也不扩大静默放行的范围。将来要改，须单独提交多例实测证据。
     */
    public static boolean startOk(Throwable th, Object result) {
        if (th != null || !(result instanceof Integer)) {
            return false;
        }
        int i = ((Integer) result).intValue();
        return i >= 0 && i < 4;
    }

    /**
     * 启动成立才建立记录：{@link #startOk} 通过才 {@link #mark}。
     *
     * 收成一个方法是为了让「成功才记」这条规则只写一遍 —— 重放的 after 阶段直接调它，
     * 测试也直接打它，不会出现「测试里复制的判断和生产代码里的判断悄悄走偏」。
     *
     * @return 这次是否真的建立了记录（只在诊断和测试里用）
     */
    public static boolean markIfStarted(String str, String str2, Throwable th, Object result) {
        if (!startOk(th, result)) {
            return false;
        }
        mark(str, str2);
        return true;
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
