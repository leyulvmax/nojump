package com.lyl.nojump.hook;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Binder;
import com.lyl.nojump.core.Chooser;
import com.lyl.nojump.core.Decision;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.Engine;
import com.lyl.nojump.core.Flow;
import com.lyl.nojump.core.HookStatus;
import com.lyl.nojump.core.K;
import com.lyl.nojump.core.LogSink;
import com.lyl.nojump.core.PkgCache;
import com.lyl.nojump.core.RuleOps;
import com.lyl.nojump.core.RuleStore;
import com.lyl.nojump.core.Rules;
import com.lyl.nojump.core.TokenRegistry;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;
import java.util.ArrayDeque;
import java.util.concurrent.atomic.AtomicInteger;

/* JADX INFO: loaded from: classes.dex */
public final class StarterHook {
    /**
     * 澎湃「链式启动确认」（com.miui.securitycenter 的 com.miui.wakepath.ui.ConfirmStartActivity）
     * 放在 Intent 里的真实来源 / 目标包名。这个确认框本身由 system 身份的
     * com.miui.securitycenter.remote 拉起，只看 callingUid 是查不出谁在跳的。
     */
    private static final String EXTRA_WK_CALLER = "CallerPkgName";
    private static final String EXTRA_WK_CALLEE = "CalleePkgName";
    private static final AtomicInteger HITS = new AtomicInteger();
    private static volatile boolean installed = false;
    /** 本次调用是不是「用户点打开」后的重放，用来只给重放打失败日志 */
    private static final ThreadLocal<Boolean> REPLAYING = new ThreadLocal<Boolean>();
    /**
     * 每层 execute() 一个栈帧，存进来的原始线程身份（0 表示这层没动过）。
     * 重放时要把线程身份临时换成原始调用方，出栈时必须还原，否则这个 binder 线程会带着错的身份继续服务别的调用。
     */
    private static final ThreadLocal<ArrayDeque<long[]>> IDENT = new ThreadLocal<ArrayDeque<long[]>>() {
        @Override // java.lang.ThreadLocal
        protected ArrayDeque<long[]> initialValue() {
            return new ArrayDeque<>();
        }
    };

    private StarterHook() {
    }

    private static String componentOf(Intent intent) {
        return intent.getComponent() == null ? "" : intent.getComponent().flattenToShortString();
    }

    private static String dataOf(Intent intent) {
        return intent.getData() == null ? "" : intent.getData().toString();
    }

    private static String decisionName(int i) {
        if (i == 1) {
            return "ask";
        }
        return i == 2 ? "block" : "allow";
    }

    private static boolean hasMethod(Class<?> cls, String str) {
        while (true) {
            if (cls == null || cls == Object.class) {
                break;
            }
            for (Method method : cls.getDeclaredMethods()) {
                if (method.getName().equals(str)) {
                    return true;
                }
            }
            cls = cls.getSuperclass();
        }
        return false;
    }

    /**
     * 装上拦截点。
     *
     * @return true 只有一种情况：ActivityStarter 找到了、Request 结构绑上了、
     *         并且 hookAllMethods 真的挂上了至少一个方法。其它一切路径（类找不到、
     *         字段改名、方法改名、hook 抛异常）都返回 false —— 调用方据此决定
     *         能不能把这次启动记成「装配成功」。
     */
    public static boolean install(ClassLoader classLoader) {
        String str = "executeRequest";
        if (installed) {
            return true;
        }
        try {
            Class clsFindClass = XposedHelpers.findClass("com.android.server.wm.ActivityStarter", classLoader);
            Diag.log("找到 ActivityStarter");
            if (!Req.bind(clsFindClass)) {
                Diag.log("放弃：ActivityStarter.Request 结构不匹配");
                return false;
            }
            if (hasMethod(clsFindClass, "execute")) {
                str = "execute";
            } else if (!hasMethod(clsFindClass, "executeRequest")) {
                Diag.log("放弃：execute/executeRequest 都不存在");
                return false;
            }
            java.util.Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(clsFindClass, str, new XC_MethodHook() { // from class: com.lyl.nojump.hook.StarterHook.1
                protected void beforeHookedMethod(XC_MethodHook.MethodHookParam methodHookParam) {
                    REPLAYING.remove();
                    StarterHook.pushFrame();
                    try {
                        if (StarterHook.onStartRequest(methodHookParam.thisObject, methodHookParam.args)) {
                            // 直接掐掉这次启动：不询问、不改道，也不让 executeRequest 跑起来 ——
                            // 系统的链式启动确认也就没机会替我们「放行」。
                            // START_CANCELED=4，调用方会看到「没起来」。
                            if (methodHookParam.method instanceof Method
                                    && ((Method) methodHookParam.method).getReturnType() == Integer.TYPE) {
                                methodHookParam.setResult(Integer.valueOf(4));
                            } else {
                                methodHookParam.setResult(null);
                            }
                        }
                    } catch (Throwable th) {
                        LogSink.error("StarterHook.onStart", th);
                    }
                }

                protected void afterHookedMethod(XC_MethodHook.MethodHookParam methodHookParam) {
                    boolean zReplaying = Boolean.TRUE.equals(REPLAYING.get());
                    REPLAYING.remove();
                    // 先还原线程身份：不管上面成功还是抛异常，这一层用过的身份都要退回去
                    StarterHook.popFrame();
                    // 只关心「用户点打开之后」那一次重放：它失败时用户只会看到
                    // 目标应用没起来，没有任何提示，必须记下来才查得动。
                    if (zReplaying) {
                        Throwable th = methodHookParam.getThrowable();
                        if (th != null) {
                            LogSink.error("放行失败（系统拒绝重放）", th);
                            Diag.log("放行失败: " + th.getClass().getName() + ": " + th.getMessage());
                        } else {
                            Object obj = methodHookParam.getResult();
                            if (obj instanceof Integer) {
                                int code = ((Integer) obj).intValue();
                                // ActivityManager 的返回码：0 SUCCESS、1 RETURN_INTENT_TO_CALLER、
                                // 2 TASK_TO_FRONT、3 DELIVERED_TO_TOP 都表示「这次启动成立了」；
                                // 4 起（CANCELED / NOT_VISIBLE / …）才是系统真把这次启动挡了。
                                // 以前只认 0，把「目标已经在栈顶，把任务带到前台」(2) 也记成了失败。
                                if (code >= 4) {
                                    Diag.log("放行结果 START=" + code);
                                    LogSink.info("放行未成功，系统返回 START=" + code);
                                }
                            }
                        }
                    }
                }
            });
            // 一个都没挂上 = 这次启动链路上没有拦截点，不能报成功
            if (unhooks == null || unhooks.isEmpty()) {
                Diag.log("放弃：hookAllMethods 未挂上任何 " + str);
                return false;
            }
            installed = true;
            Diag.log("hook 已安装：ActivityStarter#" + str + "（" + unhooks.size() + " 个）");
            muteIntentRedirect(clsFindClass);
            // 心跳：装好就告诉 App「系统侧活了」，不用插线看 logcat
            HookStatus.markAlive(0, true);
            return true;
        } catch (Throwable th) {
            Diag.log("StarterHook.install 异常: " + th);
            return false;
        }
    }

    /**
     * 关掉 Android 16 的 Intent 重定向拦截，只在「用户点过打开、正在重放」的这一次调用里生效。
     *
     * 系统里的执法点是 ActivityStarter 的这两个方法：一个返回 boolean（true = 中止），一个直接抛异常。
     * 用线程标记把它们按在重放这一次上，其它应用的加固完全不受影响。
     */
    private static void muteIntentRedirect(Class<?> cls) {
        String[] strArr = {"logAndAbortForIntentRedirect", "logAndThrowExceptionForIntentRedirect"};
        for (String str : strArr) {
            try {
                XposedBridge.hookAllMethods(cls, str, new XC_MethodHook() {
                    @Override // de.robv.android.xposed.XC_MethodHook
                    protected void beforeHookedMethod(XC_MethodHook.MethodHookParam methodHookParam) {
                        if (!Boolean.TRUE.equals(REPLAYING.get())) {
                            return;
                        }
                        // 按真实返回类型给值：boolean 给 false（不中止），void 给 null，避免拆箱 NPE
                        Class<?> cls2 = methodHookParam.method instanceof Method
                                ? ((Method) methodHookParam.method).getReturnType() : null;
                        if (cls2 == Boolean.TYPE) {
                            methodHookParam.setResult(Boolean.FALSE);
                        } else if (cls2 == Integer.TYPE) {
                            methodHookParam.setResult(0);
                        } else {
                            methodHookParam.setResult(null);
                        }
                    }
                });
                Diag.log("hook 已安装：ActivityStarter#" + str);
            } catch (Throwable th) {
                // 老系统上没有这两个方法，正常
                Diag.log("无 " + str + "：" + th.getClass().getSimpleName());
            }
        }
    }

    /**
     * 桌面 / 系统进程之间的跳转不写历史记录。
     *
     * 一晚上能刷几十条「桌面 → XX」「系统 → 系统桌面」，真正的拦截记录全被挤掉；
     * 而且记录里点一条就能建规则，误给桌面建黑名单之后桌面点什么都打不开。
     *
     * 三个维度都挡：发起方是桌面/系统、目标是桌面/系统、以及「系统应用直接放行」这条
     * 本身就没什么信息量的分支。只要有一头是桌面，这条记录对用户就没有意义 ——
     * 它只是「系统把桌面拉到了前台」。
     */
    private static boolean isShellDecision(String reason, String caller, String target, int uid) {
        if ("launcher".equals(reason) || "launcher-target".equals(reason)
                || "sys-caller".equals(reason) || "sidebar".equals(reason)) {
            return true;
        }
        // system-app / system-app-content：系统应用被自动放行的分支，记下来只有噪声
        if (reason != null && reason.startsWith("system-app")) {
            return true;
        }
        // 来源根本拿不到（caller=null / uid=0）：系统内部发起的启动、am/monkey 这类
        // 没有调用身份的启动都长这样。界面上它会被显示成「系统 → XX」，既定位不到，
        // 也建不出能命中的规则，纯噪声。
        if (caller == null || caller.length() == 0 || uid <= 0) {
            return true;
        }
        // uid 1000 = system，2000 = shell。这类进程把应用拉到前台（回桌面、点通知、
        // 开机自启、系统界面代理启动…）和「用户自己点了一个跳转」不是一回事。
        if (uid == 1000 || uid == 2000) {
            return true;
        }
        return Engine.isShellCaller(caller) || Engine.isShellCaller(target);
    }

    private static boolean isOwnAction(Intent intent, String str) {
        if (!str.equals(intent.getAction())) {
            return false;
        }
        if (K.OWN.equals(intent.getPackage())) {
            return true;
        }
        ComponentName component = intent.getComponent();
        return component != null && K.OWN.equals(component.getPackageName());
    }

    private static void pushFrame() {
        try {
            IDENT.get().push(new long[1]);
        } catch (Throwable unused) {
        }
    }

    private static void popFrame() {
        try {
            long[] lArrPoll = IDENT.get().poll();
            if (lArrPoll != null && lArrPoll[0] != 0) {
                Binder.restoreCallingIdentity(lArrPoll[0]);
            }
        } catch (Throwable unused) {
        }
    }

    /**
     * 把当前 binder 线程的身份临时换成原始调用方。
     *
     * 重放这一次 execute() 是我们自己的进程在跑，系统里凡是读 Binder.getCallingUid() 的判断
     * 看到的都是 AppJump，而请求本身写的是原应用 —— 两边不一致，澎湃的 Intent 重定向加固、
     * 以及各种「谁在启动」的校验都会拿这个不一致做文章。
     * Binder.clearCallingIdentity() 的返回值就是 (uid&lt;&lt;32)|pid，直接拼一个原始身份塞回去即可，
     * 出栈时再由 popFrame() 还原，不会污染这个复用的 binder 线程。
     */
    private static void impersonate(Object objRequest) {
        int iCallingUid = Req.callingUid(objRequest);
        if (iCallingUid <= 0) {
            return;
        }
        int iCallingPid = Req.callingPid(objRequest);
        try {
            long[] lArrPeek = IDENT.get().peek();
            if (lArrPeek == null) {
                return;
            }
            lArrPeek[0] = Binder.clearCallingIdentity();
            Binder.restoreCallingIdentity((((long) iCallingUid) << 32) | (((long) iCallingPid) & 4294967295L));
            Diag.once("按原始身份重放 uid=" + iCallingUid + " pid=" + iCallingPid);
        } catch (Throwable th) {
            LogSink.error("StarterHook.impersonate", th);
        }
    }

    /**
     * 把「这一次改道」伪装成系统自己拉起的界面。
     *
     * 改道只是把 Intent 换成我们自己的确认页，请求里的调用方还是原应用。
     * 澎湃的链式启动确认（com.miui.wakepath）看到的是「微信要打开跳转拦截」，
     * 于是先弹它自己的确认框，用户点了允许才轮到我们 —— 又慢又多一层。
     * 确认页本来就是系统替我弹的，把调用方换成 uid 1000，这一跳就直接放过去了。
     */
    private static void asSystem() {
        try {
            long[] lArrPeek = IDENT.get().peek();
            if (lArrPeek == null) {
                return;
            }
            lArrPeek[0] = Binder.clearCallingIdentity();
            Binder.restoreCallingIdentity(1000L << 32);
        } catch (Throwable th) {
            LogSink.error("StarterHook.asSystem", th);
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static boolean onStartRequest(Object obj, Object[] objArr) {
        // 这一整段跑在 ActivityStarter 的 binder 线程里，确认框要到 setIntent 之后才真正发出，
        // 所以这里的耗时是「点了之后多久才弹」的第一段，值得记下来。
        long tStart = android.os.SystemClock.elapsedRealtime();
        int iIncrementAndGet = HITS.incrementAndGet();
        if (iIncrementAndGet <= 30 || iIncrementAndGet % 200 == 0) {
            Diag.log("hit#" + iIncrementAndGet);
        }
        // 每 5 次刷新一次心跳（内部还有 20s 节流），App 界面能看到拦截是否在工作
        if (iIncrementAndGet % 5 == 0) {
            HookStatus.markAlive(iIncrementAndGet, false);
        }
        if (RuleStore.isDisabled()) {
            return false;
        }
        Object objRequest = Req.pick(obj, objArr);
        if (objRequest == null) {
            Diag.once("req==null #" + iIncrementAndGet);
            return false;
        }
        Intent intent = Req.intent(objRequest);
        if (intent == null) {
            Diag.once("intent==null #" + iIncrementAndGet);
            return false;
        }
        if (isOwnAction(intent, K.ACTION_RULE)) {
            RuleOps.apply(intent);
            String strSnapshot = RuleOps.snapshot();
            Diag.log("rule op=" + intent.getStringExtra(K.EXTRA_OP) + " snapshot=" + (strSnapshot == null ? "null" : strSnapshot.length() + "B"));
            if (strSnapshot != null) {
                intent.putExtra(K.EXTRA_SNAPSHOT, strSnapshot);
            }
            intent.putExtra(K.EXTRA_QUIET, true);
            if (K.OP_SYNC.equals(intent.getStringExtra(K.EXTRA_OP))) {
                intent.putExtra(K.EXTRA_LOGS, RuleOps.logTail(30));
                return false;
            }
            return false;
        }
        if (isOwnAction(intent, K.ACTION_RESOLVE)) {
            // 重放入口只认自己。BridgeActivity 是本应用的组件，正常情况 binder uid 就是我们；
            // token 本身是 16 位随机串，但一旦从日志或录屏里漏出去，别的应用不该能拿它
            // 把一次跳转重放出来。查不到 uid 对应包名时（包缓存没就绪）不拒绝。
            int uidResolve = Req.callingUidOrBinder(objRequest);
            if (uidResolve > 0) {
                String pkgResolve = PkgCache.packageOfUid(uidResolve);
                if (pkgResolve != null && !K.OWN.equals(pkgResolve)) {
                    Diag.once("resolve 来源非本应用：" + pkgResolve + " uid=" + uidResolve);
                    return true;
                }
            }
            // 一次性消费：取到即删除。以前是 get() 之后不删，同一个 token 在 5 分钟内
            // 可以被重放多次；用户双击确认、系统重投、BridgeActivity 被再次启动，
            // 都会让目标应用被启动好几遍。
            TokenRegistry.Entry entry = TokenRegistry.consume(intent.getStringExtra(K.EXTRA_TOKEN));
            if (entry != null) {
                REPLAYING.set(Boolean.TRUE);
                // 用户已经对这一对应用投过票：接下来同一条链上的每一跳（QQ 自己再拉授权页、
                // 授权完再反向回游戏）都不再询问，也就不会被我们改写，结果链路完好。
                Flow.mark(entry.callerPkg, entry.targetPkg);
                // 关键：把「我们自己发出的 bridge 启动」整份换回当初那个原始请求。
                // 只改 Intent + callingUid 是不够的 —— caller、resultTo、launchFlags、
                // activityOptions、后台启动凭据全都还是我们这个 Bridge 的，
                // 系统按 caller 所在进程算 resolvedCallingUid、按 resultTo 算 sourceRecord，
                // 于是 URI 授权按我们自己的身份转授（SecurityException）、结果也没有接收方。
                if (Req.copyInto(entry.request, objRequest)) {
                    // Android 16：Intent 上带着「创建者令牌」，非创建方重放会被判成 Intent 重定向
                    // （[IntentRedirect Hardening]）。我们重放的就是用户自己点的那一次，把加固关掉。
                    Intent intentSafe = Req.replayIntent(Req.intent(objRequest));
                    if (intentSafe != null) {
                        Req.setIntent(objRequest, intentSafe);
                        // CLEAR_TASK 会先清空目标应用的任务再启动，这时挂着 resultTo 毫无意义：
                        // 接收方可能就在被清掉的那一层里。显式断开，别让一次「清任务启动」
                        // 把结果回调挂到一个马上要被销毁的 Activity 上。
                        if (Req.clearsTask(intentSafe) && Req.resultToObj(objRequest) != null) {
                            Req.clearResultContext(objRequest);
                            Diag.log("重放：CLEAR_TASK 与 resultTo 互斥，已断开结果回调");
                        }
                    }
                    Req.clearIntentCreator(objRequest);
                    // 线程身份也换成原始调用方，让系统里所有「谁在启动」的判断与请求本身一致
                    StarterHook.impersonate(objRequest);
                    // 但 URI 授权校验读的是 Request.realCallingUid —— 这一跳原本记在 Bridge 头上，
                    // 只换 callingUid 不够：系统会拿「跳转拦截」的 uid 去问文件提供者要转授权，
                    // 直接 SecurityException，目标应用起来了却读不到 content://（装包报「无法获取内容提供者」）。
                    // 身份一定要用「拦截时记下的那一份」显式写回去。
                    // 快照里的 uid 可能是 -1（字段复制不过去），而 -1 在系统里表示「用 Binder 身份」，
                    // 也就是重放这次调用的我们 —— URI 授权校验随即 SecurityException。
                    Req.setCallingUid(objRequest, entry.callingUid, entry.callerPkg);
                    Req.setCallingPid(objRequest, entry.callingPid);
                    Req.setRealCalling(objRequest,
                            entry.realUid > 0 ? entry.realUid : entry.callingUid,
                            entry.realPid > 0 ? entry.realPid : entry.callingPid);
                    Diag.log("重放身份 caller=" + entry.callerPkg + " uid=" + entry.callingUid
                            + " pid=" + entry.callingPid + " real=" + entry.realUid
                            + "/" + entry.realPid + " binder=" + Binder.getCallingUid());
                    if (entry.hasResult && Req.resultToObj(objRequest) == null) {
                        // 原请求是 for-result，但接收方没还原上：上游必然等不到结果
                        Diag.log("放行警告：for-result 请求的 resultTo 未恢复 " + entry.callerPkg + " -> " + entry.targetPkg);
                    }
                    LogSink.info("放行 " + entry.callerPkg + " -> " + entry.targetPkg + " " + entry.host
                            + " result=" + entry.hasResult + " (请求原样恢复)");
                    return false;
                }
                Req.setIntent(objRequest, Req.replayIntent(entry.intent));
                // 整份请求没还原成功，至少把调用方身份写回去，URI 授权校验还要用它
                Req.setCallingUid(objRequest, entry.callingUid, entry.callerPkg);
                Req.setCallingPid(objRequest, entry.callingPid);
                Req.setRealCalling(objRequest,
                        entry.realUid > 0 ? entry.realUid : entry.callingUid,
                        entry.realPid > 0 ? entry.realPid : entry.callingPid);
                LogSink.info("放行 " + entry.callerPkg + " -> " + entry.targetPkg + " (仅恢复 Intent 兜底)");
                return false;
            }
            // 不存在 / 已消费 / 已过期，都是「这次重放不成立」。token 不打原文，只留前四位便于对日志。
            String strTokenBad = intent.getStringExtra(K.EXTRA_TOKEN);
            LogSink.info("放行失败：token 已失效或已用过（"
                    + (strTokenBad == null ? "null"
                    : strTokenBad.substring(0, Math.min(4, strTokenBad.length())) + "…")
                    + "）");
            return false;
        }
        // 选择器中转：应用发的隐式 Intent 有两个以上候选时，系统启动的是
        // com.android.intentresolver 的 ChooserActivity，规则和确认框就全对着这个中转应用了。
        // 只有一个候选时直接换成那个应用的显式 Intent —— 用户点「确定」后一步到位，
        // 和「在选择器里点唯一那一项」结果完全一样，只是不再经过那层中转。
        Intent intentReal = Chooser.unwrap(intent, Req.userId(objRequest));
        if (intentReal != null && Req.setIntent(objRequest, intentReal)) {
            intent = intentReal;
        }
        int iCallingUidOrBinder = Req.callingUidOrBinder(objRequest);
        if (iCallingUidOrBinder < 0) {
            Diag.once("uid<0 #" + iIncrementAndGet);
            return false;
        }
        if (!PkgCache.isReady() && !PkgCache.ensureInit()) {
            Diag.once("包查询仍未就绪，本次放行");
            return false;
        }
        String strCallingPackage = Req.callingPackage(objRequest);
        // 系统自带的「链式启动确认」（澎湃的 com.miui.wakepath.ui.ConfirmStartActivity）会把真实的
        // 来源/目标放在 extras 里，而这一跳本身是 system（com.miui.securitycenter.remote）发起的：
        // Engine 见到 uid=1000 一律按「系统应用」放行，黑名单应用就借着这一跳绕过去了。
        // 这里只补「黑名单」一种判断 —— 来源在名单里就直接掐掉这个弹窗，整次跳转也就没了。
        String wkCaller = intent.getStringExtra(EXTRA_WK_CALLER);
        String wkCallee = intent.getStringExtra(EXTRA_WK_CALLEE);
        if (wkCaller != null && wkCallee != null && !wkCaller.equals(wkCallee)) {
            Rules rulesWk = RuleStore.get();
            if (rulesWk != null && rulesWk.enabled && !rulesWk.logOnly
                    && rulesWk.denyCallerPackages.contains(wkCaller)
                    && !Engine.isShellCaller(wkCaller)) {
                Diag.log("wakepath block " + wkCaller + " -> " + wkCallee);
                if (rulesWk.keepLog) {
                    LogSink.record(System.currentTimeMillis(), wkCaller, iCallingUidOrBinder, wkCallee,
                            componentOf(intent), dataOf(intent), "", intent.getFlags(),
                            "block", "caller-blacklist");
                }
                return true;
            }
            Diag.once("wakepath pass " + wkCaller + " -> " + wkCallee);
        }
        // 分享类跳转的自检信息：URI 授权全靠 clipData / grant flags 传下去，
        // 一旦目标「打开了但读不到文件」，先看这一行就知道请求本身是不是完整的。
        if (Chooser.isShareIntent(intent)
                && Diag.first("share:" + strCallingPackage + ":" + componentOf(intent))) {
            Diag.log("share " + strCallingPackage + " uid=" + iCallingUidOrBinder
                    + " flags=0x" + Integer.toHexString(intent.getFlags())
                    + " clip=" + (intent.getClipData() == null ? -1 : intent.getClipData().getItemCount())
                    + " scheme=" + (intent.getData() == null ? "-" : intent.getData().getScheme())
                    + " stream=" + intent.hasExtra(Intent.EXTRA_STREAM)
                    + " comp=" + componentOf(intent));
        }
        Decision decisionDecide = Engine.decide(intent, iCallingUidOrBinder, strCallingPackage, Req.userId(objRequest));
        // 代发启动（startActivityAsCaller）：用户在系统选择器里点了一个应用、或者权限控制器
        // 替某个应用拉起界面时，系统会把 callingUid 写成「原应用」，真正在跑 binder 调用的是
        // 另一个进程（realCallingUid）。两个 uid 不一致就是「这次不是普通应用发起的」。
        //
        // 这类请求绝对不能改道去确认页：它挂在代发方（选择器）的 ActivityRecord 上，
        // 代发方紧接着就 finish()，确认页会被连同任务一起收掉 —— 现象正是
        // 「记录里显示问过了，但没弹窗，目标也没起来」，分享/打开方式直接断链。
        // 而且用户在系统面板里点那一下，本身就是一次明确选择，不该再问。
        // 这里只把 ask 降级为 allow：黑名单、页面级规则在前面已经判过，该拦的照样拦。
        boolean delegated = false;
        String delegatedPkg = null;
        int iRealUid = Req.realCallingUid(objRequest);
        if (iRealUid > 0 && iRealUid != iCallingUidOrBinder) {
            delegated = true;
            delegatedPkg = PkgCache.packageOfUid(iRealUid);
            Diag.log("delegated " + strCallingPackage + " uid=" + iCallingUidOrBinder
                    + " real=" + iRealUid + "(" + delegatedPkg + ") -> " + decisionDecide.targetPkg
                    + " action=" + decisionName(decisionDecide.action));
        }
        String delegatedReason = Chooser.isResolverPkg(delegatedPkg) ? "resolver-pick" : "delegated";
        if (delegated && decisionDecide.action == 1) {
            decisionDecide = Decision.allow(delegatedReason, decisionDecide.targetPkg, decisionDecide.host);
        }
        // 先问「还要不要记」，再拼字符串：这行以前不管记不记都把五个字段拼一遍，
        // 而它跑在 ActivityStarter 的 binder 线程里，每次都白烧一次分配。
        // key 必须带内容：之前这里是常量 "decide"，一个进程只会留下第一条判定，
        // 后面所有决策都静默 —— 排查时看着就像 hook 根本没跑。
        if (Diag.first("decide " + strCallingPackage + ">" + decisionDecide.targetPkg + "|" + decisionDecide.action + "|" + decisionDecide.reason)) {
            Diag.log("decide caller=" + strCallingPackage + " uid=" + iCallingUidOrBinder + " target=" + decisionDecide.targetPkg + " action=" + decisionName(decisionDecide.action) + " reason=" + decisionDecide.reason);
        }
        // 目标页面只解析一次：这条链路上「记录」和「确认框的 EXTRA_ACT」都要它。
        String strActResolved = (RuleStore.get().keepLog || decisionDecide.action == 1)
                ? Engine.activityOfResolved(intent) : null;
        // 选择器（多候选）不写记录：那一条的目标永远是 intentresolver，对用户没有任何意义。
        // 记录用的几个串只拼一次：这段跑在 ActivityStarter 的 binder 线程上，白拼一次就是白分配一次。
        boolean logWanted = decisionDecide.targetPkg != null && !"chooser".equals(decisionDecide.reason)
                && !"resolver-pick".equals(decisionDecide.reason)
                && !"delegated".equals(decisionDecide.reason)
                && !"share".equals(decisionDecide.reason)
                && !decisionDecide.targetPkg.equals(strCallingPackage) && RuleStore.get().keepLog
                && !isShellDecision(decisionDecide.reason, strCallingPackage, decisionDecide.targetPkg, iCallingUidOrBinder);
        // 日志里记全类名：界面点一条记录就能直接建「只拦这个页面」的规则
        String strActLog = strActResolved != null ? strActResolved : componentOf(intent);
        // extras 默认不采集：getExtras() 会触发 Bundle 反序列化，分享类 Intent 动辄几百 KB，
        // 这一步是同步跑在 ActivityStarter 的线程上的。要排查具体参数再在设置里打开。
        String strExtrasLog = RuleStore.get().logExtras ? Engine.describeExtras(intent) : "";
        String strDataLog = dataOf(intent);
        int iFlagsLog = intent.getFlags();
        // ===== 记录时机 =====
        // 「询问」必须等确认框真的发出去之后再记。以前在决策那一刻就写 ask，而后面
        // 还有四条静默放行的出口，于是记录里显示「询问」、实际一个框都没弹，
        // 用户看到的就是「没点同意却已经跳过去了」。现在每个出口各记各的真实结果。
        if (decisionDecide.action == 2) {
            // 「拒绝」= 这次启动根本不发生。以前拒绝和询问走的是同一条路（改道去确认页），
            // 于是黑名单只是多弹一次框；而系统自己的链式启动确认会抢先接管这一次启动，
            // 用户在那边点「允许」就放行了 —— 黑名单等于没用，记录里也看不到。
            Diag.log("block " + strCallingPackage + " -> " + decisionDecide.targetPkg + " reason=" + decisionDecide.reason);
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "block", decisionDecide.reason);
            }
            return true;
        }
        if (decisionDecide.action == 0) {
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", decisionDecide.reason);
            }
            return false;
        }
        // 分身/工作资料里的应用：跨用户查包名不可靠，照旧放行，但记录要写「放行」而不是「询问」。
        if (Req.userId(objRequest) != 0) {
            Diag.log("user-profile 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg
                    + " userId=" + Req.userId(objRequest));
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "other-user");
            }
            return false;
        }
        // 分屏相邻启动：改道会丢掉并排语义，照旧放行。
        if (Req.hasFragileContext(objRequest, intent)) {
            Diag.log("adjacent 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg
                    + " flags=0x" + Integer.toHexString(iFlagsLog));
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "adjacent");
            }
            return false;
        }
        boolean z = Req.resultTo(objRequest) != null;
        int iRequestCode = Req.requestCode(objRequest);
        // 把「这一整次启动」存成快照，用户点「打开」时原样还给系统
        Object objSnapshot = Req.copyRequest(objRequest);
        if (objSnapshot == null) {
            Diag.log("snapshot-fail 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg);
            LogSink.info("快照失败，直接放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg);
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "snapshot-fail");
            }
            return false;
        }
        // 拦截这一刻的调用方身份，连同快照一起存下来。
        // 重放时才去读快照里的 uid 是不可靠的：Request 的 uid 字段在有些 ROM 上是 final，
        // 复制不过来就是 -1，而 -1 在系统里等于「用 Binder 身份」，也就是我们自己。
        int uidRecord = iCallingUidOrBinder;
        int pidRecord = Req.callingPid(objRequest);
        if (pidRecord <= 0) {
            try {
                pidRecord = Binder.getCallingPid();
            } catch (Throwable unused) {
                pidRecord = -1;
            }
        }
        int realUidRecord = Req.realCallingUid(objRequest);
        int realPidRecord = Req.realCallingPid(objRequest);
        if (realUidRecord <= 0) {
            realUidRecord = uidRecord;
        }
        if (realPidRecord <= 0) {
            realPidRecord = pidRecord;
        }
        String strToken = TokenRegistry.put(objSnapshot, new Intent(intent), strCallingPackage,
                decisionDecide.targetPkg, decisionDecide.host, z,
                uidRecord, pidRecord, realUidRecord, realPidRecord);
        Intent intentBuildConfirm = Router.buildConfirm(strToken, decisionDecide, strCallingPackage, decisionDecide.targetPkg, decisionDecide.host, strDataLog, z, iRequestCode);
        if (intentBuildConfirm == null) {
            Diag.log("confirm-null 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg);
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "confirm-null");
            }
            return false;
        }
        // 普通询问也要带上目标页面：用户第一次遇到就能直接选「只对这个页面生效」
        if (intentBuildConfirm.getStringExtra(K.EXTRA_ACT) == null) {
            String strActAsk = strActResolved != null ? strActResolved : Engine.activityOfResolved(intent);
            if (strActAsk != null) {
                intentBuildConfirm.putExtra(K.EXTRA_ACT, strActAsk);
            }
        }
        // 目标不唯一（多个候选，例如「用哪个浏览器打开」）：没有包名可以显示，
        // 给弹层一个人话称呼，别让它写成「想要打开 ""」。
        if (decisionDecide.targetPkg == null) {
            intentBuildConfirm.putExtra(K.EXTRA_TARGET_LABEL, Chooser.labelFor(intent));
        }
        Req.shapeConfirm(objRequest);
        if (Req.setIntent(objRequest, intentBuildConfirm)) {
            // 确认页是「系统替用户弹的」，别让澎湃把它当成调用方在启动别的应用
            Req.setCallingUid(objRequest, 1000, "android");
            asSystem();
            Diag.log("ask " + strCallingPackage + " -> " + decisionDecide.targetPkg
                    + " flags=0x" + Integer.toHexString(iFlagsLog)
                    + " hook=" + (android.os.SystemClock.elapsedRealtime() - tStart) + "ms");
            // 到这一步才是「真的问了」：记录跟着改道结果走，不再提前写。
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "ask", decisionDecide.reason);
            }
            return false;
        }
        Diag.log("redirect-fail 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg);
        LogSink.info("改道失败：mRequest.intent 不可写，本次放行");
        if (logWanted) {
            LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                    decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "redirect-fail");
        }
        return false;
    }
}
