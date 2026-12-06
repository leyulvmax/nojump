package com.lyl.nojump.hook;

import com.lyl.nojump.core.Health;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.LogSink;
import com.lyl.nojump.core.RuleStore;
import com.lyl.nojump.core.Rules;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Method;

/**
 * 移除澎湃 / 米UI 自己的「链式启动确认」——就是那句「XXX 想要打开 XXX」的系统弹窗。
 *
 * 做法和 HyperCeiler 的 {@code BypassWakePathChecker} 一致：system_server 里的
 * {@code com.miui.server.WakePathChecker} 负责判断这一次跨应用启动要不要交给人确认，
 * 把它的判定方法直接返回 true（= 允许），系统就不再插这一脚。
 *
 * 为什么放在这里而不是去 hook 那个弹窗界面：hook 界面只能替用户点「允许」，
 * 弹窗仍会创建、闪一下，而且点击是异步的；把判定掐掉，压根不会创建那个窗口。
 *
 * 边界：
 * 1. 只在 {@link Rules#enabled} 打开且用户勾了 {@link Rules#bypassWakepath} 时生效。
 *    模块关掉/熔断时必须把这道系统保护还回去，否则「关掉拦截」会变成「谁都能随便跳」。
 * 2. 找不到这个类（非澎湃系统）就安静跳过，不影响其它 hook。
 */
public final class WakepathHook {
    /** 判定「这次启动要不要弹确认框」的方法名，各版本名称一致、参数签名可能不同 */
    private static final String[] TARGETS = {"isAllowedByWakePathRule", "checkAllowStartActivity"};

    private static volatile boolean installed;

    private WakepathHook() {
    }

    /**
     * @return true = 至少接管了一个判定方法。找不到 WakePathChecker（AOSP、别家 ROM）
     *         或方法签名全变了，都返回 false —— 这两种情况都不影响拦截本身，
     *         只是「系统自带的那层确认」继续存在，调用方记成部分可用即可。
     */
    public static boolean install(ClassLoader classLoader) {
        if (installed) {
            return true;
        }
        try {
            Class<?> cls;
            try {
                cls = XposedHelpers.findClassIfExists("com.miui.server.WakePathChecker", classLoader);
            } catch (Throwable th) {
                cls = null;
            }
            if (cls == null) {
                Diag.log("WakePathChecker 不存在（非澎湃系统？），跳过链式启动弹窗移除");
                return false;
            }
            int iHooked = 0;
            for (Method method : cls.getDeclaredMethods()) {
                if (method.getReturnType() != boolean.class) {
                    continue;
                }
                if (!isTarget(method.getName())) {
                    continue;
                }
                try {
                    XposedBridge.hookMethod(method, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam methodHookParam) {
                            Health.markAuxHit(Health.AUX_WAKEPATH);
                            try {
                                Rules rules = RuleStore.get();
                                if (rules != null && rules.enabled && rules.bypassWakepath
                                        && !RuleStore.isDisabled()) {
                                    // true = 允许，系统不再为这一跳弹「XXX 想要打开 XXX」
                                    methodHookParam.setResult(Boolean.TRUE);
                                }
                            } catch (Throwable unused) {
                            }
                        }
                    });
                    iHooked++;
                } catch (Throwable th) {
                    LogSink.error("WakepathHook 挂 " + method.getName(), th);
                }
            }
            if (iHooked == 0) {
                Diag.log("WakePathChecker 存在但判定方法都对不上，跳过");
                return false;
            }
            installed = true;
            Diag.log("WakePathChecker 已接管 " + iHooked + " 个判定方法");
            return true;
        } catch (Throwable th) {
            LogSink.error("WakepathHook.install", th);
            return false;
        }
    }

    private static boolean isTarget(String str) {
        for (String str2 : TARGETS) {
            if (str2.equals(str)) {
                return true;
            }
        }
        return false;
    }
}
