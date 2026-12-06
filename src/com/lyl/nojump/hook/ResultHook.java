package com.lyl.nojump.hook;

import com.lyl.nojump.core.Health;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.Flow;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import java.lang.reflect.Field;

/**
 * 结果回传观测点。
 *
 * 「授权完返回，游戏提示取消了授权」这件事，只有看到 QQ 到底回了什么才能定性：
 * 是 QQ 自己回 RESULT_CANCELED（那说明它的子页面没拿到结果），
 * 还是回了 OK 但接收方不对（那说明 resultTo 被改坏了）。
 *
 * 只在链路窗口内（用户刚批准过一跳）记录，平时完全静默。
 */
public final class ResultHook {
    private static Field fPkg;
    private static Field fResultTo;
    private static volatile boolean installed = false;

    private ResultHook() {
    }

    private static Object get(Field field, Object obj) {
        if (field == null || obj == null) {
            return null;
        }
        try {
            return field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    private static Field field(Class<?> cls, String str) {
        while (cls != null && cls != Object.class) {
            try {
                Field declaredField = cls.getDeclaredField(str);
                declaredField.setAccessible(true);
                return declaredField;
            } catch (Throwable unused) {
                cls = cls.getSuperclass();
            }
        }
        return null;
    }

    /**
     * @return true = sendResult 真的挂上了。这是纯观测点（只写诊断，不改行为），
     *         装不上不影响拦截，调用方只把它记成「部分可用」。
     */
    public static boolean install(ClassLoader classLoader) {
        if (installed) {
            return true;
        }
        installed = true;
        try {
            Class<?> clsFindClass = XposedHelpers.findClass("com.android.server.wm.ActivityRecord", classLoader);
            fPkg = field(clsFindClass, "packageName");
            fResultTo = field(clsFindClass, "resultTo");
            java.util.Set<XC_MethodHook.Unhook> unhooks = XposedBridge.hookAllMethods(clsFindClass, "sendResult", new XC_MethodHook() {
                @Override // de.robv.android.xposed.XC_MethodHook
                protected void beforeHookedMethod(XC_MethodHook.MethodHookParam methodHookParam) {
                    // 命中打点：区分「hook 挂上了」和「hook 真的被调用过」（无 I/O）
                    Health.markAuxHit(Health.AUX_RESULT);
                    try {
                        if (!Flow.active()) {
                            return;
                        }
                        int iIntValue = (methodHookParam.args.length <= 0 || !(methodHookParam.args[0] instanceof Integer))
                                ? -999 : ((Integer) methodHookParam.args[0]).intValue();
                        Object obj = get(fResultTo, methodHookParam.thisObject);
                        Diag.log("result " + pkg(methodHookParam.thisObject) + " code=" + iIntValue
                                + " -> " + pkg(obj));
                    } catch (Throwable unused) {
                    }
                }
            });
            if (unhooks == null || unhooks.isEmpty()) {
                Diag.log("未挂上 ActivityRecord#sendResult");
                return false;
            }
            Diag.log("hook 已安装：ActivityRecord#sendResult");
            return true;
        } catch (Throwable th) {
            Diag.log("无 sendResult：" + th.getClass().getSimpleName());
            return false;
        }
    }

    private static String pkg(Object obj) {
        if (obj == null) {
            return "?";
        }
        Object obj2 = get(fPkg, obj);
        return obj2 instanceof String ? (String) obj2 : "?";
    }
}
