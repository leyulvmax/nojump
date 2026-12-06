package com.lyl.nojump.hook;

import com.lyl.nojump.core.Health;
import android.content.ComponentName;
import android.content.Intent;
import android.os.Binder;

import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.DiagBus;
import com.lyl.nojump.core.PkgCache;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * Service 通道观测（只记录，不参与任何判定）。
 *
 * 为什么需要它：ActivityStarter 只能看到「有人要显示一个界面」。而微信这类应用被
 * 「点了一下」时，大量场景走的是 {@code startService} / {@code bindService} ——
 * 外部应用把请求投递给微信的常驻进程，微信自己决定什么时候、要不要起界面。
 * 表现出来就是「跳转过去了、微信后台收到了、界面还没动，切回去才跳小程序」：
 * 前两段全在 Service 里，ActivityStarter 一个事件都不会有。
 *
 * 代价与克制：
 * <ul>
 *   <li>Service 启动的频率比 Activity 高一个数量级，所以只对「关注包」记账：
 *       caller 或 target 命中微信/支付宝/淘宝/QQ 才继续，其余在读完包名后立刻返回；</li>
 *   <li>诊断关闭时只多一次 volatile 读，不构造事件、不解析 URI；</li>
 *   <li>只做 before 观察，不 setResult、不修改参数 —— 这条链上的行为一个字都不改；</li>
 *   <li>同一 (caller,target,component) 800ms 内只记一次，防止 bindService 刷屏。</li>
 * </ul>
 */
public final class ServiceHook {

    /** 关注包：这些应用被谁拉起、又被拉起了什么，才是排障要看的东西 */
    private static final String[] WATCH = {
            "com.tencent.mm",
            "com.eg.android.AlipayGphone",
            "com.taobao.taobao",
            "com.tencent.mobileqq"
    };

    private static final long THROTTLE_MS = 800L;

    private static volatile String lastKey = "";
    private static volatile long lastTs = 0L;
    private static volatile boolean installed = false;

    private ServiceHook() {
    }

    public static boolean install(ClassLoader classLoader) {
        if (installed) {
            return true;
        }
        try {
            Class<?> cls = XposedHelpers.findClass("com.android.server.am.ActiveServices", classLoader);
            int n = 0;
            n += hookMethod(cls, "startServiceLocked", "svc_start");
            n += hookMethod(cls, "bindServiceLocked", "svc_bind");
            if (n == 0) {
                Diag.log("ServiceHook：ActiveServices 上没找到可挂的启动方法，跳过");
                return false;
            }
            installed = true;
            Diag.log("hook 已安装：ActiveServices（" + n + " 个重载）");
            return true;
        } catch (Throwable th) {
            // 非 AOSP 结构 / 方法改名都会走到这里，属于「这项观测没有」，不影响拦截
            Diag.log("ServiceHook 跳过：" + th.getClass().getSimpleName());
            return false;
        }
    }

    private static int hookMethod(Class<?> cls, String name, final String type) {
        try {
            java.util.Set<XC_MethodHook.Unhook> set = XposedBridge.hookAllMethods(cls, name,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            Health.markAuxHit(Health.AUX_SVC);
                            try {
                                onCall(param.args, type);
                            } catch (Throwable unused) {
                                // 观测失败不能影响 Service 启动
                            }
                        }
                    });
            return set == null ? 0 : set.size();
        } catch (Throwable th) {
            Diag.log("ServiceHook." + name + " 未挂上：" + th.getClass().getSimpleName());
            return 0;
        }
    }

    private static void onCall(Object[] args, String type) {
        if (!DiagBus.enabled() || args == null) {
            return;
        }
        Intent intent = null;
        for (int i = 0; i < args.length; i++) {
            if (args[i] instanceof Intent) {
                intent = (Intent) args[i];
                break;
            }
        }
        if (intent == null) {
            return;
        }
        String target = targetOf(intent);
        if (target == null) {
            return;
        }
        int uid;
        try {
            uid = Binder.getCallingUid();
        } catch (Throwable unused) {
            uid = -1;
        }
        String caller = uid > 0 ? PkgCache.packageOfUid(uid) : null;
        if (!watch(caller) && !watch(target)) {
            return;
        }
        String comp = intent.getComponent() == null ? "" : intent.getComponent().flattenToShortString();
        // bindService 一次点击能连着来十几条，同一条链只看第一眼就够
        String key = (caller == null ? "" : caller) + ">" + target + "|" + comp;
        long now = System.currentTimeMillis();
        if (key.equals(lastKey) && now - lastTs < THROTTLE_MS) {
            return;
        }
        lastKey = key;
        lastTs = now;

        DiagBus.Ev ev = new DiagBus.Ev();
        ev.ts = now;
        ev.seq = DiagBus.nextSeq();
        ev.ev = type;
        ev.ch = "svc";
        ev.caller = caller == null ? "" : caller;
        ev.uid = uid;
        ev.target = target;
        ev.comp = comp;
        int creator = creatorOf(intent);
        if (creator > 0) {
            String cp = PkgCache.packageOfUid(creator);
            ev.creator = cp != null ? cp : ("uid:" + creator);
        }
        DiagBus.submit(ev);
    }

    /**
     * 目标包名：只读 component / package 两个字段，绝不 resolve。
     *
     * resolve 会走 PackageManagerService，一次几十微秒到几毫秒，而这里每次 Service 启动都会进来；
     * 拿不到就当成「没有明确目标」直接放弃观测，宁可少记一条也不拖慢系统。
     */
    private static String targetOf(Intent intent) {
        try {
            ComponentName c = intent.getComponent();
            if (c != null && c.getPackageName() != null) {
                return c.getPackageName();
            }
            return intent.getPackage();
        } catch (Throwable unused) {
            return null;
        }
    }

    private static boolean watch(String pkg) {
        if (pkg == null) {
            return false;
        }
        for (int i = 0; i < WATCH.length; i++) {
            if (WATCH[i].equals(pkg)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Intent 里若带着 PendingIntent，取它的创建者 —— 和 Activity 侧同一套判断：
     * 谁授权了这次调用，比「谁发出了这次调用」更能说明问题。
     */
    private static int creatorOf(Intent intent) {
        try {
            java.lang.reflect.Method m = Intent.class.getMethod("getCreatorUid");
            Object v = m.invoke(intent);
            if (v instanceof Integer) {
                return ((Integer) v).intValue();
            }
        } catch (Throwable unused) {
        }
        return 0;
    }
}
