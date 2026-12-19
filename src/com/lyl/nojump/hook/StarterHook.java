package com.lyl.nojump.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import com.lyl.nojump.core.AppBrandWatch;
import com.lyl.nojump.core.Chooser;
import com.lyl.nojump.core.Decision;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.DiagBus;
import com.lyl.nojump.core.Engine;
import com.lyl.nojump.core.Fault;
import com.lyl.nojump.core.Flow;
import com.lyl.nojump.core.Health;
import com.lyl.nojump.core.HookFrames;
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
    /*
     * 本层状态 —— 重放标记、改道标记、待建立的 Flow 记录、临时的线程身份 —— 统一放在
     * com.lyl.nojump.core.HookFrames 的栈帧里，一次 execute 一帧。
     *
     * 以前这里是四个各自独立的 ThreadLocal：REPLAYING、REDIRECTING、PENDING_FLOW
     * 加一个只存身份的 ArrayDeque<long[]>。它们各清各的，可一旦发生嵌套 execute
     * （同线程上外层重放里又走进一层启动），before 一进门就把外层的两个标记抹掉，
     * pendingFlow 又是单值 —— 内层 after 会把外层那一份取走，外层 after 再也看不到
     * 「我刚才在重放」。一次本该建立的豁免就这样丢了：用户多被问一次（方向保守，
     * 不会多放），但确实是错的。
     *
     * 现在入栈保存外层、出栈恢复外层，四样东西同属一帧，内层读不到外层的。
     */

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

    /** 是不是「打开小程序」这一类询问：外部唤起（appbrand-external）与增强模式的内部跳 */
    private static boolean isAppBrandReason(String str) {
        return "appbrand-external".equals(str) || "appbrand-inner".equals(str);
    }

    // ---------------------------------------------------------------- 诊断事件

    /**
     * 造一条事件。只在 {@link DiagBus#enabled()} 为 true 的分支里调用 ——
     * 关着的时候连这个对象都不该 new，否则每跳一次就多一次分配。
     */
    private static DiagBus.Ev ev(String type, String channel) {
        DiagBus.Ev ev = new DiagBus.Ev();
        ev.ts = System.currentTimeMillis();
        ev.seq = DiagBus.nextSeq();
        ev.ev = type;
        ev.ch = channel;
        return ev;
    }

    private static void emit(DiagBus.Ev ev) {
        DiagBus.submit(ev);
    }

    /** 放行事件要再分一层：被既有条件过滤掉的「放行」和规则判定的「放行」不是一回事 */
    private static String decisionEventType(Decision d) {
        if (d == null) {
            return "hook_error";
        }
        if (d.action == 2) {
            return "decision_block";
        }
        return filterOf(d.reason).length() > 0 ? "decision_filtered" : "decision_allow";
    }

    private static int iFlagsForDiag(Intent intent) {
        try {
            return intent == null ? 0 : intent.getFlags();
        } catch (Throwable unused) {
            return 0;
        }
    }

    /**
     * 「本来要问，但走到某个静默出口直接放行了」。
     *
     * 这类事件对排障最重要：用户看到的现象是「没弹框就跳了」，而 history 里只会留一条
     * allow。诊断里必须能看出是哪一条出口把它放掉的（分身用户 / 分屏相邻 / 快照失败 /
     * 确认页构造失败 / 改道失败）。
     */
    private static void emitFiltered(boolean dg, String caller, int uid, String target,
                                     String comp, int flags, String reason) {
        if (!dg) {
            return;
        }
        DiagBus.Ev e = ev("decision_filtered", "act");
        e.caller = caller;
        e.uid = uid;
        e.target = target == null ? "" : target;
        e.comp = comp == null ? "" : comp;
        e.flags = flags;
        e.decision = "allow";
        e.reason = reason;
        e.filter = reason;
        e.resolved = target != null;
        emit(e);
    }

    /**
     * 把 Engine 的 reason 归到「过滤类别」。
     *
     * 这一步只是给界面聚合用：reason 本身是判定细节，filter 是「为什么连询问都没走到」。
     * 两张表都来自 Engine 的真实返回，不是这里猜的。
     */
    private static String filterOf(String reason) {
        if (reason == null) {
            return "";
        }
        if (reason.startsWith("logonly:")) {
            return "logonly";
        }
        if ("same-app".equals(reason)) {
            return "same-app";
        }
        if ("same-uid".equals(reason)) {
            return "same-uid";
        }
        if ("launcher".equals(reason) || "launcher-target".equals(reason)) {
            return "launcher";
        }
        if (reason.startsWith("system-app")) {
            return "system-app";
        }
        if ("chooser".equals(reason) || "chooser-view".equals(reason)) {
            return "chooser";
        }
        if ("share".equals(reason)) {
            return "share";
        }
        if ("delegated".equals(reason) || "resolver-pick".equals(reason)) {
            return "delegated";
        }
        if (reason.startsWith("pay:")) {
            return "payment";
        }
        if ("flow".equals(reason) || "inner-flow".equals(reason)) {
            return "flow";
        }
        if ("target-allowlist".equals(reason)) {
            return "target-allowlist";
        }
        if ("caller-allowlist".equals(reason)) {
            return "caller-allowlist";
        }
        if ("unresolved".equals(reason)) {
            return "unresolved";
        }
        if ("disabled".equals(reason) || "off".equals(reason) || "no-pm".equals(reason)
                || "null-intent".equals(reason) || "self".equals(reason)
                || "own-caller".equals(reason) || "sys-caller".equals(reason)
                || "sidebar".equals(reason)) {
            return "bypass";
        }
        return "";
    }

    /**
     * 解析结果填进事件：只取判据需要的字段。
     *
     * URI 只留 scheme + host，path/query/fragment 一律不进 —— 小程序链接、广告落地页、
     * 支付回调的参数全在 query 里，记下来等于把账号和设备标识写进日志。
     */
    private static void fillIntent(DiagBus.Ev ev, Intent intent) {
        try {
            if (intent == null) {
                return;
            }
            ev.action = intent.getAction() == null ? "" : intent.getAction();
            ev.pkg = intent.getPackage() == null ? "" : intent.getPackage();
            ev.comp = componentOf(intent);
            ev.flags = intent.getFlags();
            ev.explicit = intent.getComponent() != null;
            android.net.Uri data = intent.getData();
            if (data != null) {
                ev.scheme = data.getScheme() == null ? "" : data.getScheme();
                ev.host = data.getHost() == null ? "" : data.getHost();
            }
            ev.mime = intent.getType() == null ? "" : intent.getType();
            ev.act = Engine.activityOf(intent) == null ? "" : Engine.activityOf(intent);
        } catch (Throwable unused) {
        }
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
                    // 入栈 = 建立本层状态。外层的重放/改道标记留在外层帧里，本层从「什么都没发生」开始。
                    // 以前这里只是把两个标记 remove 掉，等于**丢掉**外层的状态，出栈时也无从恢复。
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
                        // 这一段是「异常 → 原样放行」的兜底，用户只会看到「这次没弹框」。
                        // 记进 Fault 才能在诊断页里看出是拦截链崩了，不是模块没工作。
                        Fault.note(Fault.HOOK, "onStart", th);
                        if (DiagBus.enabled()) {
                            DiagBus.Ev e = ev("hook_error", "act");
                            e.err = th.getClass().getSimpleName() + ": " + th.getMessage();
                            emit(e);
                        }
                    }
                }

                protected void afterHookedMethod(XC_MethodHook.MethodHookParam methodHookParam) {
                    // 本层状态在出栈前从**自己这一帧**读：不读线程投影，也不许读别人的帧。
                    // 放在 try/finally 里是因为下面的诊断本身也可能抛异常，身份必须还原。
                    boolean zReplaying;
                    boolean zRedirecting;
                    String[] pendingFlow;
                    Intent retryIntent = null;
                    try {
                        HookFrames.Frame frame = HookFrames.peek();
                        zReplaying = frame != null && frame.replaying;
                        zRedirecting = frame != null && frame.redirecting;
                        // 系统没把确认页这一跳发出去时，用它从系统侧补发（见 zRedirecting 分支）
                        if (frame != null && frame.retryIntent instanceof Intent) {
                            retryIntent = (Intent) frame.retryIntent;
                        }
                        // 读的同时清空本层，一次 execute 只能消费一次
                        pendingFlow = HookFrames.pending();
                    } finally {
                        // 先还原线程身份：不管上面成功还是抛异常，这一层用过的身份都要退回去。
                        // popFrame 同时把外层的重放/改道标记写回线程 —— 外层 after 才看得到自己的状态。
                        StarterHook.popFrame();
                    }
                    // 只关心「用户点打开之后」那一次重放：它失败时用户只会看到
                    // 目标应用没起来，没有任何提示，必须记下来才查得动。
                    if (zReplaying) {
                        Throwable th = methodHookParam.getThrowable();
                        if (th != null) {
                            LogSink.error("放行失败（系统拒绝重放）", th);
                            Diag.log("放行失败: " + th.getClass().getName() + ": " + th.getMessage());
                            if (DiagBus.enabled()) {
                                DiagBus.Ev e = ev("replay_failed", "act");
                                e.reason = "exception";
                                e.err = th.getClass().getSimpleName() + ": " + th.getMessage();
                                emit(e);
                            }
                        } else {
                            Object obj = methodHookParam.getResult();
                            if (obj instanceof Integer) {
                                int code = ((Integer) obj).intValue();
                                // ActivityManager 的返回码：0 SUCCESS、1 RETURN_INTENT_TO_CALLER、
                                // 2 TASK_TO_FRONT、3 DELIVERED_TO_TOP 都表示「这次启动成立了」；
                                // 其余（4 起的 CANCELED，以及负数的 START_CLASS_NOT_FOUND(-92) /
                                // START_INTENT_NOT_RESOLVED(-91) 等）都是系统真把这次启动挡了。
                                // 以前写的是 `code >= 4`，负数全漏了 —— 重放被解析失败挡掉时
                                // 诊断里一行都没有，用户只看到「跳转已失效」。
                                if (code != 0 && code != 1 && code != 2 && code != 3) {
                                    Diag.log("放行结果 START=" + code);
                                    LogSink.info("放行未成功，系统返回 START=" + code);
                                    if (DiagBus.enabled()) {
                                        DiagBus.Ev e = ev("replay_failed", "act");
                                        e.reason = "START=" + code;
                                        emit(e);
                                    }
                                }
                            }
                        }
                        // 只有这次启动真的成立，才把「用户批准过这一对」记下来。
                        // 被系统挡掉（START>=4）、抛异常、拿不到返回码，一律不记 ——
                        // 否则一次没成功的启动也会换来后续一段时间的静默放行。
                        // 一次 execute 只会走到这里一次，不会重复 mark。
                        if (pendingFlow != null) {
                            Flow.markIfStarted(pendingFlow[0], pendingFlow[1],
                                    methodHookParam.getThrowable(), methodHookParam.getResult());
                        }
                    }
                    // 改道这一跳（弹确认页）的结果。以前这里什么都不看，于是「记录里写了询问、
                    // 屏幕上没东西」只能靠猜；写一行 START 码，看一眼诊断就知道是系统把这次
                    // 启动挡了，还是确认页自己没起来。
                    if (zRedirecting) {
                        Throwable th = methodHookParam.getThrowable();
                        Object obj = methodHookParam.getResult();
                        int code = obj instanceof Integer ? ((Integer) obj).intValue() : -1;
                        if (th != null) {
                            Diag.log("确认页没起来: " + th.getClass().getSimpleName() + ": " + th.getMessage());
                            Fault.note(Fault.HOOK, "confirm-launch", th);
                        } else if (code != 0) {
                            // 0 成功；1 回给调用方；2 任务提到前台；3 送到栈顶（旧实例复用）算成立，
                            // 2/3 只是历史诊断口径，不重试。0/1/2/3 以外才是系统真没发出去：
                            // -92 = START_CLASS_NOT_FOUND（确认页解析没出来，历史上反复出现：
                            // 原请求带 resolvedType / 解析偶发为空），102 = MIUI 内部 abort。
                            Diag.log("确认页没起来 START=" + code
                                    + (retryIntent != null ? "，从系统侧补发" : "，无重试 Intent"));
                            if (retryIntent != null && code != 1 && code != 2 && code != 3) {
                                retryConfirm(retryIntent, code);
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
            Fault.note(Fault.HOOK, "install", th);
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
                        // 重放和改道都是「我们自己把 intent 换掉了」，系统这两条路上都会判重定向：
                        // 重放是用户点过打开的那一次，改道是确认页本身这一跳，都得放过去。
                        if (!HookFrames.isReplaying() && !HookFrames.isRedirecting()) {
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
    /** 同包记录的去重：同一 (来源, 目标页面) 1.5 秒内只写一条 */
    private static volatile String lastSameKey;
    private static volatile long lastSameTs;

    private static boolean samePkgDup(String caller, String act) {
        String key = caller + "\u0001" + (act == null ? "" : act);
        long now = System.currentTimeMillis();
        if (key.equals(lastSameKey) && now - lastSameTs < 1500L) {
            return true;
        }
        lastSameKey = key;
        lastSameTs = now;
        return false;
    }

    private static boolean isShellDecision(String reason, String caller, String target, int uid) {        if ("launcher".equals(reason) || "launcher-target".equals(reason)
                || "sys-caller".equals(reason) || "sidebar".equals(reason)) {
            return true;
        }
        // system-app / system-app-content 以前整批不记，理由是「系统应用接力太多，全是噪声」。
        // 但用户要从记录里发现「原来这个跳转被自动放行了」，不然永远不知道该加哪条规则
        // （装应用、打开商店、跳权限框，这些正是广告最爱的落地页）。现在照记，噪声交给
        // 界面分栏挡住：记录页把 system-app* 单独放进第二栏，默认那一栏保持干净。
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

    /**
     * 进一层 execute：压帧。
     *
     * <p>帧里同时装着本层的身份、重放/改道标记和待建立的 Flow 记录，所以「入栈」
     * 就是「本层从干净状态开始」，「出栈」就是「把外层的状态还回去」。
     */
    private static void pushFrame() {
        try {
            HookFrames.push();
        } catch (Throwable unused) {
        }
    }

    /**
     * 出一层 execute：弹帧、还原线程身份、恢复外层标记。
     *
     * <p>必须在 after 的 finally 里调用 —— 诊断代码自己抛异常时，身份也不能留在
     * 伪造的那一个上，否则这个复用的 binder 线程会带着错身份去服务别的调用。
     */
    private static void popFrame() {
        try {
            HookFrames.Frame frame = HookFrames.poll();
            if (frame != null && frame.identity != 0) {
                Binder.restoreCallingIdentity(frame.identity);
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
            HookFrames.Frame frame = HookFrames.peek();
            if (frame == null) {
                return;
            }
            frame.identity = Binder.clearCallingIdentity();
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
            HookFrames.Frame frame = HookFrames.peek();
            if (frame == null) {
                return;
            }
            frame.identity = Binder.clearCallingIdentity();
            Binder.restoreCallingIdentity(1000L << 32);
        } catch (Throwable th) {
            LogSink.error("StarterHook.asSystem", th);
        }
    }

    /**
     * 改道这一跳被系统挡下时，从系统侧把确认页补发一次。
     *
     * <p>实测（小米 25102RKBEC / Android 17）：暗区突围、王者荣耀、bilibili、快看等应用
     * 的询问都会偶发 <code>START=-92</code>（START_CLASS_NOT_FOUND）—— 记录里写了 ask，
     * 确认页一条 START 都没建出来。用「android / uid 1000」的 system context 直接
     * startActivity，PM 按系统身份解析，不再受调用方可见性 / 原请求残留字段影响。
     * 补发本身还会经过一次 ActivityStarter.execute，调用方是 android，会被判成
     * sys-caller 直接放行，不会再弹第二次询问。
     */
    private static void retryConfirm(Intent intent, int code) {
        try {
            Class<?> cls = Class.forName("android.app.ActivityThread");
            Object thread = cls.getMethod("currentActivityThread").invoke(null);
            if (thread == null) {
                Diag.log("确认页补发跳过：ActivityThread 为空");
                return;
            }
            Context ctx = (Context) cls.getMethod("getSystemContext").invoke(thread);
            if (ctx == null) {
                Diag.log("确认页补发跳过：system context 为空");
                return;
            }
            ctx.startActivity(new Intent(intent));
            Diag.log("确认页补发已发出 (原 START=" + code + ")");
        } catch (Throwable th) {
            Diag.log("确认页补发失败: " + th.getClass().getSimpleName() + ": " + th.getMessage());
        }
    }

    /* JADX INFO: Access modifiers changed from: private */
    public static boolean onStartRequest(Object obj, Object[] objArr) {
        // 这一整段跑在 ActivityStarter 的 binder 线程里，确认框要到 setIntent 之后才真正发出，
        // 所以这里的耗时是「点了之后多久才弹」的第一段，值得记下来。
        long tStart = android.os.SystemClock.elapsedRealtime();
        int iIncrementAndGet = HITS.incrementAndGet();
        // 命中打点：只写几个 volatile，没有 I/O。它的意义是区分「Hook 装上了」
        // 和「Hook 真的被调用过」—— 装配成功但一次都没命中，说明挂错了位置。
        Health.markHit(iIncrementAndGet);
        if (iIncrementAndGet <= 30 || iIncrementAndGet % 200 == 0) {
            Diag.log("hit#" + iIncrementAndGet);
        }
        // 每 5 次刷新一次心跳（内部还有 20s 节流），App 界面能看到拦截是否在工作
        if (iIncrementAndGet % 5 == 0) {
            HookStatus.markAlive(iIncrementAndGet, false);
        }
        // 诊断开关只读一次 volatile：后面每个埋点都复用这个布尔，不重复读
        boolean dg = DiagBus.enabled();
        if (dg) {
            DiagBus.Ev e = ev("hook_enter", "act");
            e.reason = "hit#" + iIncrementAndGet;
            emit(e);
        }
        if (RuleStore.isDisabled()) {
            if (dg) {
                DiagBus.Ev e = ev("decision_filtered", "act");
                e.reason = "disabled";
                e.filter = "bypass";
                e.decision = "filtered";
                emit(e);
            }
            return false;
        }
        Object objRequest = Req.pick(obj, objArr);
        if (objRequest == null) {
            Diag.once("req==null #" + iIncrementAndGet);
            if (dg) {
                DiagBus.Ev e = ev("request_unresolved", "act");
                e.err = "req==null";
                emit(e);
            }
            return false;
        }
        Intent intent = Req.intent(objRequest);
        if (intent == null) {
            Diag.once("intent==null #" + iIncrementAndGet);
            if (dg) {
                DiagBus.Ev e = ev("request_unresolved", "act");
                e.err = "intent==null";
                emit(e);
            }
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
                // 标记落在**本层帧**上：这个 binder 线程如果正被外层 execute 使用（嵌套），
                // 外层帧里的重放标记不会被这里覆盖，出栈时会各自恢复。
                HookFrames.setReplaying(true);
                if (dg) {
                    DiagBus.Ev e = ev("replay_start", "act");
                    e.caller = entry.callerPkg;
                    e.target = entry.targetPkg;
                    e.uid = entry.callingUid;
                    e.host = entry.host;
                    e.token = "consumed";
                    e.resolved = true;
                    emit(e);
                }
                // 用户已经对这一对应用投过票：接下来同一条链上的每一跳（QQ 自己再拉授权页、
                // 授权完再反向回游戏）都不再询问，也就不会被我们改写，结果链路完好。
                // 记录不在这一步建立 —— execute 还没返回，得等 after 确认启动成立，
                // 否则被系统挡掉的那次也会留下豁免窗口。这里只放「待建立」的一对包名，
                // 而且只放进本层帧：内层 execute 读不到，也就抢不走外层的这一份。
                HookFrames.setPending(entry.callerPkg, entry.targetPkg);
                // 用户已经投过票了，这次外部指令的后续不必再挡：微信可以正常起了。
                boolean zTargetWx = entry.targetPkg != null && entry.targetPkg.equals("com.tencent.mm");
                AppBrandWatch.clear();
                // 重放之后微信会接着发起自己的内部跳 —— 那是同一个决定的后续动作。
                // 记一个短时窗口，Engine 见到它就直接放行，不再问第二遍。
                if (zTargetWx) {
                    AppBrandWatch.noteAllow(entry.callerPkg);
                }
                // 关键：把「我们自己发出的 bridge 启动」整份换回当初那个原始请求。
                // 只改 Intent + callingUid 是不够的 —— caller、resultTo、launchFlags、
                // activityOptions、后台启动凭据全都还是我们这个 Bridge 的，
                // 系统按 caller 所在进程算 resolvedCallingUid、按 resultTo 算 sourceRecord，
                // 于是 URI 授权按我们自己的身份转授（SecurityException）、结果也没有接收方。
                if (Diag.first("replay-snap " + entry.callerPkg + ">" + entry.targetPkg)) {
                    Diag.log("replay-snap " + Req.describeReq(entry.request) + " | intent=" + Req.intent(entry.request));
                }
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
                    if (Diag.first("replay-req " + entry.callerPkg + ">" + entry.targetPkg + ">" + entry.host)) {
                        Diag.log("replay-req entry callerUid=" + entry.callingUid + " pid=" + entry.callingPid
                                + " real=" + entry.realUid + "/" + entry.realPid
                                + " | before=" + Req.describeReq(objRequest)
                                + " | intent=" + intentSafe);
                    }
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
                    if (dg) {
                        DiagBus.Ev e = ev("replay_submitted", "act");
                        e.caller = entry.callerPkg;
                        e.target = entry.targetPkg;
                        e.uid = entry.callingUid;
                        e.host = entry.host;
                        e.token = "consumed";
                        e.resolved = true;
                        e.reason = "request-restored";
                        emit(e);
                    }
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
                if (dg) {
                    DiagBus.Ev e = ev("replay_submitted", "act");
                    e.caller = entry.callerPkg;
                    e.target = entry.targetPkg;
                    e.uid = entry.callingUid;
                    e.host = entry.host;
                    e.token = "consumed";
                    e.resolved = true;
                    e.reason = "intent-only";
                    emit(e);
                }
                return false;
            }
            // 不存在 / 已消费 / 已过期，都是「这次重放不成立」。token 不打原文，只留前四位便于对日志。
            String strTokenBad = intent.getStringExtra(K.EXTRA_TOKEN);
            LogSink.info("放行失败：token 已失效或已用过（"
                    + (strTokenBad == null ? "null"
                    : strTokenBad.substring(0, Math.min(4, strTokenBad.length())) + "…")
                    + "）");
            if (dg) {
                DiagBus.Ev e = ev("replay_failed", "act");
                e.token = strTokenBad == null ? "invalid" : "expired";
                e.reason = "token";
                emit(e);
            }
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
            if (dg) {
                DiagBus.Ev e = ev("share_detected", "act");
                e.caller = strCallingPackage;
                e.uid = iCallingUidOrBinder;
                fillIntent(e, intent);
                emit(e);
            }
        }
        if (dg) {
            DiagBus.Ev pe = ev("request_parsed", "act");
            pe.caller = strCallingPackage;
            pe.uid = iCallingUidOrBinder;
            fillIntent(pe, intent);
            pe.resolved = intent.getComponent() != null || intent.getPackage() != null;
            // PendingIntent 来源：这次 startActivity 是它自己发出的，creator 才是当初
            // 授权这次跳转的应用。微信「后台收到、切回去才起小程序」就看这个字段。
            int pendingUid = Req.pendingCreatorUid(objRequest);
            if (pendingUid > 0) {
                String pendingPkg = PkgCache.packageOfUid(pendingUid);
                pe.creator = pendingPkg != null ? pendingPkg : ("uid:" + pendingUid);
            }
            emit(pe);

            DiagBus.Ev ds = ev("decision_start", "act");
            ds.caller = strCallingPackage;
            ds.uid = iCallingUidOrBinder;
            ds.comp = componentOf(intent);
            emit(ds);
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
            if (dg) {
                DiagBus.Ev e = ev("delegated_detected", "act");
                e.caller = strCallingPackage;
                e.uid = iCallingUidOrBinder;
                e.target = decisionDecide.targetPkg == null ? "" : decisionDecide.targetPkg;
                e.creator = delegatedPkg == null ? "" : delegatedPkg;
                e.reason = "real-uid=" + iRealUid;
                emit(e);
            }
        }
        String delegatedReason = Chooser.isResolverPkg(delegatedPkg) ? "resolver-pick" : "delegated";
        if (delegated && decisionDecide.action == 1) {
            decisionDecide = Decision.allow(delegatedReason, decisionDecide.targetPkg, decisionDecide.host);
        }
        // 决策落定（delegated 降级之后再记，否则记到的是改写前的结果）。
        // action==ASK 不在这里发：它还没变成「真的弹了框」，要等 setIntent 成功 ——
        // 1.8.4 修过一次「记录说问了其实没弹」，同一个坑不能踩第二遍。
        if (dg && decisionDecide.action != 1) {
            DiagBus.Ev e = ev(decisionEventType(decisionDecide), "act");
            e.caller = strCallingPackage;
            e.uid = iCallingUidOrBinder;
            e.target = decisionDecide.targetPkg == null ? "" : decisionDecide.targetPkg;
            e.act = decisionDecide.act == null ? "" : decisionDecide.act;
            e.host = decisionDecide.host == null ? "" : decisionDecide.host;
            e.comp = componentOf(intent);
            e.flags = iFlagsForDiag(intent);
            e.decision = decisionName(decisionDecide.action);
            e.reason = decisionDecide.reason;
            e.filter = filterOf(decisionDecide.reason);
            e.resolved = decisionDecide.targetPkg != null;
            emit(e);
        }
        // 先问「还要不要记」，再拼字符串：这行以前不管记不记都把五个字段拼一遍，
        // 而它跑在 ActivityStarter 的 binder 线程里，每次都白烧一次分配。
        // key 必须带内容：之前这里是常量 "decide"，一个进程只会留下第一条判定，
        // 后面所有决策都静默 —— 排查时看着就像 hook 根本没跑。
        if (Diag.first("decide " + strCallingPackage + ">" + decisionDecide.targetPkg + "|" + decisionDecide.action + "|" + decisionDecide.reason)) {
            Diag.log("decide caller=" + strCallingPackage + " uid=" + iCallingUidOrBinder + " target=" + decisionDecide.targetPkg + " action=" + decisionName(decisionDecide.action) + " reason=" + decisionDecide.reason);
        }
        // 记下「谁要跳微信」。外部 App 唤起小程序其实走两条并行通道：
        //   通道 A（ActivityStarter）：外部 App → 微信某个页面   ← 就是这一跳
        //   通道 B（微信自己的 IPC）：外部 App → 微信进程，再由微信起 AppBrandProcessProxyUI
        // 通道 B 不看通道 A 的判定结果，所以不管这一跳是 ask / allow / block 都要记下来，
        // 等代理页出现时才知道该显示谁的名字。
        //
        // 但只有「唤起小程序」的请求才记：桌面启动微信、分享到微信、登录授权同样是
        // 「某应用 → 微信」，记下来之后十秒内微信自己开小程序会被当成外部唤起的中间跳，
        // 直接静默挡掉（用户反馈：没点拦截，小程序却打不开）。
        //
        // 中国银行这类的微信 OpenSDK 唤起是另一副样子：外层只起 com.tencent.mm.ui.LauncherUI，
        // Intent 上没有 weixin:// 链接也没有小程序类名（参数都在 extras 里），上面这条强判据
        // 认不出；而通道 B 的内层跳（WXBizEntryActivity 带 weixin://dl/jumpWxa/、代理页）
        // 就在几十到两三百毫秒后到达。不记的话内层跳的发起方永远是「微信」，
        // 既认不出外部 App，还会被「微信 → 微信 小程序」的旧规则垫掉。
        // 所以对非桌面的外部调用方补一条弱信号（短窗口，见 AppBrandWatch.WEAK_WINDOW_MS）。
        if ("com.tencent.mm".equals(decisionDecide.targetPkg)) {
            if (!"com.tencent.mm".equals(strCallingPackage)
                    && Engine.looksLikeAppBrandLaunch(intent)) {
                AppBrandWatch.note(strCallingPackage);
            } else if (strCallingPackage != null && !strCallingPackage.isEmpty()
                    && !"com.tencent.mm".equals(strCallingPackage)
                    && !Engine.isShellCaller(strCallingPackage)
                    && Engine.isWechatLauncher(intent)) {
                AppBrandWatch.noteWeak(strCallingPackage);
            }
            // 外层这一跳被拦下（规则拦截 / 应用黑名单）也一样要收住内层：微信可能仍从通道 B
            // 收到请求并接着起 WXBizEntryActivity / 代理页 / 容器页 —— 那边判不到黑名单，
            // 没这个窗口就会冒出一次「某应用 → 微信（小程序）」的询问，或者直接被旧规则放走。
            if (decisionDecide.action == 2
                    && strCallingPackage != null && !strCallingPackage.isEmpty()
                    && !"com.tencent.mm".equals(strCallingPackage)
                    && (Engine.isWechatLauncher(intent) || Engine.isWechatBizEntry(intent))) {
                AppBrandWatch.noteAsk();
            }
        }
        // 目标页面只解析一次：这条链路上「记录」和「确认框的 EXTRA_ACT」都要它。
        String strActResolved = (RuleStore.get().keepLog || decisionDecide.action == 1)
                ? Engine.activityOfResolved(intent) : null;
        // 选择器（多候选）不写记录：那一条的目标永远是 intentresolver，对用户没有任何意义。
        // 记录用的几个串只拼一次：这段跑在 ActivityStarter 的 binder 线程上，白拼一次就是白分配一次。
        //
        // 「调用方 = 目标」也记：应用在自己内部起一个页面（点进详情页、弹广告页、
        // 起小程序容器）时来源和目标相同，以前整条不记，于是用户想拦某个内部页面时
        // 在记录里根本找不到它 —— 列表里只有跨应用的那些。现在这类单独进「同应用」栏。
        //
        // 代价是量比跨应用大得多：应用里每翻一屏都可能是一条。所以同一对
        // (来源, 目标页面) 在 1.5 秒内只记一次；带具体 reason 的那几条
        // （小程序、广告页、新窗口、内部规则）不受去重影响，它们是用户真正要看的线索。
        boolean zSamePkg = decisionDecide.targetPkg != null
                && decisionDecide.targetPkg.equals(strCallingPackage);
        boolean zSameNamed = "appbrand-external".equals(decisionDecide.reason)
                || "appbrand-inner".equals(decisionDecide.reason)
                || "appbrand-rule-block".equals(decisionDecide.reason)
                || "appbrand-wakeup".equals(decisionDecide.reason)
                || "ad-activity".equals(decisionDecide.reason)
                || "inner-window".equals(decisionDecide.reason)
                || "inner-rule-block".equals(decisionDecide.reason)
                || "inner-rule-allow".equals(decisionDecide.reason);
        boolean logWanted = decisionDecide.targetPkg != null && !"chooser".equals(decisionDecide.reason)
                && !"resolver-pick".equals(decisionDecide.reason)
                && !"delegated".equals(decisionDecide.reason)
                && !"share".equals(decisionDecide.reason)
                && (!zSamePkg || zSameNamed || !samePkgDup(strCallingPackage, strActResolved))
                && RuleStore.get().keepLog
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
        // 分身（小米 XSpace，userId=999）：确认页在我们自己的应用里、只装在主用户 0，
        // 按 999 解析不到 com.lyl.nojump/.ui.ConfirmActivity，原样改道只会
        // START_CLASS_NOT_FOUND —— 这是以前这里把非主用户一律 other-user 放行的原因。
        // 但双开应用一样要能拦/能问：快照照旧按 999 拍下（用户允许后重放靠它把目标解析回
        // 该去的空间），快照拍完后把「这一次改道」的 userId 临时切到 0，让确认页在主用户拉起。
        // 其它非主用户（企业资料 / 访客 / 手机分身 user 10 等）XSpace 不接管，照旧放行。
        int iRequestUser = Req.userId(objRequest);
        boolean zXSpace = iRequestUser == 999;
        if (iRequestUser != 0 && !zXSpace) {
            Diag.log("user-profile 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg
                    + " userId=" + iRequestUser);
            emitFiltered(dg, strCallingPackage, iCallingUidOrBinder, decisionDecide.targetPkg,
                    strActLog, iFlagsLog, "other-user");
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
            emitFiltered(dg, strCallingPackage, iCallingUidOrBinder, decisionDecide.targetPkg,
                    strActLog, iFlagsLog, "adjacent");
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
            emitFiltered(dg, strCallingPackage, iCallingUidOrBinder, decisionDecide.targetPkg,
                    strActLog, iFlagsLog, "snapshot-fail");
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "snapshot-fail");
            }
            return false;
        }
        if (zXSpace) {
            if (!Req.setUserId(objRequest, 0)) {
                // userId 字段写不动（个别 ROM 可能 final）：退回原来的放行，别把跳转弄丢
                Diag.log("分身改道失败：userId 不可写，照旧放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg);
                emitFiltered(dg, strCallingPackage, iCallingUidOrBinder, decisionDecide.targetPkg,
                        strActLog, iFlagsLog, "other-user");
                if (logWanted) {
                    LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                            decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "other-user");
                }
                return false;
            }
            Diag.log("分身改道 userId 999 -> 0 caller=" + strCallingPackage + " -> " + decisionDecide.targetPkg);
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
        // 小程序代理页那一跳的调用方是微信自己，照直显示就成了「微信 想打开 微信」。
        // 换成刚记下的真实发起方，用户才知道该拦还是该放，点「记住选择」也才有意义。
        // 注意只替换弹框用的名字：TokenRegistry 里存的仍是真实调用身份，重放不受影响。
        String strAskCaller = strCallingPackage;
        if ("appbrand-external".equals(decisionDecide.reason)) {
            String strOrigin = AppBrandWatch.recent();
            if (strOrigin != null) {
                strAskCaller = strOrigin;
            }
        }
        // 增强模式下「微信自己点小程序」：确认页不给「记住选择」。
        // 这种跳转的来源和目标都是微信，存出来的规则（微信 → 微信 小程序）在外部
        // 唤起时也会被当成「caller 自己那一侧」命中，等于把广告唤起一起放掉了。
        boolean zInner = "appbrand-inner".equals(decisionDecide.reason);
        Intent intentBuildConfirm = Router.buildConfirm(strToken, decisionDecide, strAskCaller, decisionDecide.targetPkg, decisionDecide.host, strDataLog, z, iRequestCode);
        if (intentBuildConfirm == null) {
            Diag.log("confirm-null 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg);
            emitFiltered(dg, strCallingPackage, iCallingUidOrBinder, decisionDecide.targetPkg,
                    strActLog, iFlagsLog, "confirm-null");
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "confirm-null");
            }
            return false;
        }
        if (zInner) {
            intentBuildConfirm.putExtra(K.EXTRA_ONESHOT, true);
        }
        // 小程序唤起的目标包就是微信本身，显示成「微信」等于没说清要发生什么。
        // 写成「微信（小程序）」：既表明还是微信，又点出这次是小程序。
        // 增强模式下「微信自己点小程序」同理 —— 目标同样是微信，只有来源不同。
        if (isAppBrandReason(decisionDecide.reason)) {
            intentBuildConfirm.putExtra(K.EXTRA_TARGET_LABEL, "微信（小程序）");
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
            // 多候选（选择器）：把系统默认浏览器带给确认框，卡片上显示它的图标和真实名字
            // （如 Via），而不是空白方块 + 泛称「浏览器」。只用于显示，规则目标仍为空。
            String prefBrowser = null;
            try {
                String lbl = Chooser.labelFor(intent);
                if ("浏览器".equals(lbl)) {
                    prefBrowser = Chooser.defaultBrowserPkg();
                }
            } catch (Throwable unused) {
            }
            if (prefBrowser != null && !prefBrowser.isEmpty()) {
                intentBuildConfirm.putExtra(K.EXTRA_TARGET_DISPLAY_PKG, prefBrowser);
                Diag.once("chooser-view display=" + prefBrowser);
            }
        }
        Req.shapeConfirm(objRequest);
        if (Req.setIntent(objRequest, intentBuildConfirm)) {
            HookFrames.Frame frameRetry = HookFrames.peek();
            if (frameRetry != null) {
                frameRetry.retryIntent = intentBuildConfirm;
            }
            // Android 16 起的 Intent 重定向加固：经由 PendingIntent 发出的启动，intent 上带着
            // 「创建者令牌」，请求里也记着 intentCreatorUid。我们把 intent 换成自己的确认页之后
            // 令牌和记录必然对不上，系统会在 executeRequest 里判成重定向、直接中止这次启动 ——
            // 表现就是记录里有「询问」、屏幕上什么都没有。负一屏点天气、点小部件、点通知都是
            // 这条路（普通应用直接 startActivity 的询问没令牌，所以一直正常）。
            // 重放路径早就处理过同一件事（replayIntent + clearIntentCreator），这里补上。
            Req.clearIntentCreator(objRequest);
            // 同一次 execute 里把加固的执法点按掉；作用域只有这一跳，别的应用照旧受保护。
            // 标记写在本层帧上，同时投影到线程 —— 执法点是同一个 execute 内部调的，读线程即可。
            HookFrames.setRedirecting(true);
            // 这里**不再**把调用者改写成 uid 1000 / "android"。
            // 改写之后 uid 和包名就对不上了：MIUI 的 ActivityStarterImpl.isAllowedStartActivity
            // 在 executeRequest 里拿这两个值做 AppOps 校验，直接
            //   SecurityException: Specified package "android" under uid 10140 but it is not
            // 然后整次启动被取消（AppOps 那几行 logcat 就是这么来的），确认页永远不会出现。
            // 身份保持「原应用 uid + 原应用包名」是自洽的，AppOps / 包可见性都按调用方算；
            // 绕过澎湃的链式启动确认靠下面的 asSystem（只换 binder 身份，不动请求字段）。
            asSystem();
            Diag.log("ask " + strCallingPackage + " -> " + decisionDecide.targetPkg
                    + " flags=0x" + Integer.toHexString(iFlagsLog)
                    + " hook=" + (android.os.SystemClock.elapsedRealtime() - tStart) + "ms");
            // 到这一步确认框才真的发出去了，decision_ask 只能写在这里
            if (dg) {
                DiagBus.Ev e = ev("decision_ask", "act");
                e.caller = strCallingPackage;
                e.uid = iCallingUidOrBinder;
                e.target = decisionDecide.targetPkg == null ? "" : decisionDecide.targetPkg;
                e.act = strActLog == null ? "" : strActLog;
                e.host = decisionDecide.host == null ? "" : decisionDecide.host;
                e.comp = componentOf(intent);
                e.flags = iFlagsLog;
                e.decision = "ask";
                e.reason = decisionDecide.reason;
                e.filter = filterOf(decisionDecide.reason);
                e.resolved = decisionDecide.targetPkg != null;
                e.token = "valid";
                emit(e);
            }
            // 到这一步才是「真的问了」：记录跟着改道结果走，不再提前写。
            if (logWanted) {
                LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                        decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "ask", decisionDecide.reason);
            }
            return false;
        }
        Diag.log("redirect-fail 放行 " + strCallingPackage + " -> " + decisionDecide.targetPkg);
        LogSink.info("改道失败：mRequest.intent 不可写，本次放行");
        emitFiltered(dg, strCallingPackage, iCallingUidOrBinder, decisionDecide.targetPkg,
                strActLog, iFlagsLog, "redirect-fail");
        if (logWanted) {
            LogSink.record(System.currentTimeMillis(), strCallingPackage, iCallingUidOrBinder,
                    decisionDecide.targetPkg, strActLog, strDataLog, strExtrasLog, iFlagsLog, "allow", "redirect-fail");
        }
        return false;
    }
}
