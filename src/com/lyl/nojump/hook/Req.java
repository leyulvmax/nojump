package com.lyl.nojump.hook;

import android.content.Intent;
import android.os.Binder;
import android.os.IBinder;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.LogSink;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

/* JADX INFO: loaded from: classes.dex */
public final class Req {
    private static Field fActivityInfo;
    private static Field fActivityOptions;
    private static Field fCaller;
    private static Field fCallingPackage;
    private static Field fCallingPid;
    private static Field fCallingUid;
    private static Field fIntent;
    private static Field fLaunchFlags;
    private static Field fRealCallingUid;
    private static Field fRealCallingPid;
    private static Field fRequest;
    private static Field fRequestCode;
    private static Field fResolveInfo;
    private static Field fResultTo;
    private static Field fResultWho;
    private static Field fUserId;
    /** Android 16 起 Request 多了「这份 Intent 的创建者」两个字段，判定 Intent 重定向用 */
    private static Field fIntentCreatorPackage;
    private static Field fIntentCreatorUid;
    /** ActivityStarter$Request 的类型，用来做整份请求的快照/还原 */
    private static Class<?> requestClass;

    private Req() {
    }

    public static boolean bind(Class<?> cls) {
        try {
            Field fieldFindField = findField(cls, "mRequest", "request");
            fRequest = fieldFindField;
            if (fieldFindField == null) {
                Diag.log("Req.bind: mRequest 字段未找到，类字段有 " + fieldNames(cls));
                return false;
            }
            Class<?> type = fieldFindField.getType();
            requestClass = type;
            fIntent = findField(type, "intent", "mIntent");
            fCaller = findField(type, "caller", "mCaller");
            fCallingUid = findField(type, "callingUid", "mCallingUid");
            fRealCallingUid = findField(type, "realCallingUid", "mRealCallingUid");
            fRealCallingPid = findField(type, "realCallingPid", "mRealCallingPid");
            fCallingPid = findField(type, "callingPid", "mCallingPid");
            fCallingPackage = findField(type, "callingPackage", "mCallingPackage");
            fResultTo = findField(type, "resultTo", "mResultTo");
            fResultWho = findField(type, "resultWho", "mResultWho");
            fRequestCode = findField(type, "requestCode", "mRequestCode");
            fUserId = findField(type, "userId", "mUserId");
            fActivityOptions = findField(type, "activityOptions", "mActivityOptions");
            fActivityInfo = findField(type, "activityInfo", "mActivityInfo");
            fResolveInfo = findField(type, "resolveInfo", "mResolveInfo");
            fLaunchFlags = findField(type, "launchFlags", "mLaunchFlags");
            fIntentCreatorUid = findField(type, "intentCreatorUid");
            fIntentCreatorPackage = findField(type, "intentCreatorPackage");
            Diag.log("Req.bind: intent=" + (fIntent != null) + " uid=" + (fCallingUid != null) + " pkg=" + (fCallingPackage != null) + " resultTo=" + (fResultTo != null) + " code=" + (fRequestCode != null) + " user=" + (fUserId != null) + " | Request 字段: " + fieldNames(type));
            return fIntent != null;
        } catch (Throwable th) {
            LogSink.error("Req.bind", th);
            return false;
        }
    }

    public static String callingPackage(Object obj) {
        try {
            Field field = fCallingPackage;
            if (field == null) {
                return null;
            }
            return (String) field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 原始发起方进程的 IApplicationThread。
     *
     * executeRequest 里有一段会把 callingUid 重新按 caller 所在进程算一遍
     * （callerApp.mInfo.uid），所以只改 Request.callingUid 是会被覆盖掉的。
     * 要把 caller 一起换回去，系统才会拿原应用的 uid 做 URI 授权校验。
     */
    public static Object caller(Object obj) {
        try {
            Field field = fCaller;
            if (field == null) {
                return null;
            }
            return field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    public static void setCaller(Object obj, Object obj2) {
        try {
            Field field = fCaller;
            if (field != null) {
                field.set(obj, obj2);
            }
        } catch (Throwable unused) {
        }
    }

    public static void setCallingPid(Object obj, int i) {
        try {
            Field field = fCallingPid;
            if (field != null && i > 0) {
                field.set(obj, Integer.valueOf(i));
            }
        } catch (Throwable unused) {
        }
    }

    /** 原始 resultTo（ActivityRecord 的 token），跨进程跳转拿结果全靠它 */
    public static Object resultToObj(Object obj) {
        try {
            Field field = fResultTo;
            if (field == null) {
                return null;
            }
            return field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    public static String resultWho(Object obj) {
        try {
            Field field = fResultWho;
            if (field == null) {
                return null;
            }
            return (String) field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 重放时把「谁在等结果」还回去。
     * 不还的话目标应用 startActivityForResult 的结果没有接收方，
     * 授权页一结束就退回桌面/任务栈首位，发起方永远等不到 onActivityResult。
     */
    public static void setResultContext(Object obj, Object obj2, String str, int i) {
        try {
            Field field = fResultTo;
            if (field != null) {
                field.set(obj, obj2);
            }
        } catch (Throwable unused) {
        }
        try {
            Field field2 = fResultWho;
            if (field2 != null) {
                field2.set(obj, str);
            }
        } catch (Throwable unused) {
        }
        try {
            Field field3 = fRequestCode;
            if (field3 != null && i >= 0) {
                field3.setInt(obj, i);
            }
        } catch (Throwable unused) {
        }
    }

    public static int callingPid(Object obj) {
        return intOf(fCallingPid, obj, -1);
    }

    public static int callingUid(Object obj) {
        return intOf(fCallingUid, obj, -1);
    }

    public static int callingUidOrBinder(Object obj) {
        int iIntOf = intOf(fCallingUid, obj, -1);
        if (iIntOf >= 0) {
            return iIntOf;
        }
        int iIntOf2 = intOf(fRealCallingUid, obj, -1);
        if (iIntOf2 >= 0) {
            return iIntOf2;
        }
        try {
            return Binder.getCallingUid();
        } catch (Throwable unused) {
            return -1;
        }
    }

    /**
     * 真实发起这次 binder 调用的 uid。
     *
     * 只有 startActivityAsCaller 这条路上它才和 callingUid 不一样：callingUid 被写成
     * 「原应用」（选择器要把这次启动记在原应用头上），而真正在跑的是系统选择器。
     * 两者不一致，就是「用户已经在选择器里点过某个应用」的可靠标志。
     */
    public static int realCallingUid(Object obj) {
        return intOf(fRealCallingUid, obj, -1);
    }

    public static int realCallingPid(Object obj) {
        return intOf(fRealCallingPid, obj, -1);
    }

    /**
     * 恢复「真正发起这次启动的那个 uid/pid」。
     *
     * 系统做 URI 授权校验时用的是 realCallingUid，不是 callingUid，也不是 Binder 身份——
     * 只把 callingUid 换回原应用，校验仍然会拿我们自己的 uid 去问文件提供者要权限，
     * 于是 {@code SecurityException: UID xxxx does not have permission to content://...}，
     * 目标应用起来了却读不到文件（装 APK 报「无法获取内容提供者」就是这一条）。
     */
    public static void setRealCalling(Object obj, int i, int i2) {
        try {
            if (fRealCallingUid != null && i > 0) {
                fRealCallingUid.set(obj, Integer.valueOf(i));
            }
        } catch (Throwable unused) {
        }
        try {
            if (fRealCallingPid != null && i2 > 0) {
                fRealCallingPid.set(obj, Integer.valueOf(i2));
            }
        } catch (Throwable unused2) {
        }
    }

    public static void clearResultContext(Object obj) {
        setNull(fResultTo, obj);
        setNull(fResultWho, obj);
        setNull(fActivityOptions, obj);
        try {
            Field field = fRequestCode;
            if (field != null) {
                field.setInt(obj, -1);
            }
        } catch (Throwable unused) {
        }
    }

    /**
     * 把「这一次启动」改造成我们的确认框。
     *
     * 确认框是独立的一次启动，不是「替调用方等结果」的那一步，所以：
     * - resultTo / requestCode / activityOptions 必须断开。不断开的话，调用方的 for-result
     *   关系会被确认框吃掉：确认框 finish() 时系统会替它回一个 RESULT_CANCELED，
     *   于是用户明明点了「打开」、也在 QQ 里授权成功，游戏那边拿到的仍是「取消授权」。
     * - activityInfo / resolveInfo 是原目标的解析结果。留着的话系统会按它建 ActivityRecord，
     *   等于把我们自己的确认 Intent 投递给原目标应用。清掉，让系统按新 Intent 重新解析。
     * - launchFlags 换成 NEW_TASK|MULTIPLE_TASK|NO_ANIMATION：确认框有自己的 taskAffinity，
     *   必须落在独立任务里。否则它 finish() 时会把调用方任务顶回前台，
     *   授权流程被判定为中断，同样表现为「取消了授权」。
     */
    public static void shapeConfirm(Object obj) {
        clearResultContext(obj);
        setNull(fActivityInfo, obj);
        setNull(fResolveInfo, obj);
        setLaunchFlags(obj, 0x18010000);
        // 确认框自己这一跳绝对不能带「清任务 / 并排启动」：这两条标志属于原始请求，
        // 由用户点允许后的重放带回目标应用。这里再显式清一遍，避免确认框把
        // 自己的任务或者调用方的任务清掉。
        Intent it = intent(obj);
        if (it != null) {
            try {
                it.setFlags(it.getFlags() & ~32768 & ~4096);
            } catch (Throwable unused) {
            }
        }
    }

    private static void setLaunchFlags(Object obj, int i) {
        try {
            Field field = fLaunchFlags;
            if (field != null) {
                field.setInt(obj, i);
            }
        } catch (Throwable unused) {
        }
    }

    private static String fieldNames(Class<?> cls) {
        try {
            StringBuilder sb = new StringBuilder();
            while (cls != null && cls != Object.class) {
                for (Field field : cls.getDeclaredFields()) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(field.getName());
                }
                cls = cls.getSuperclass();
            }
            return sb.toString();
        } catch (Throwable unused) {
            return "?";
        }
    }

    private static Field findField(Class<?> cls, String... strArr) {
        while (cls != null && cls != Object.class) {
            for (String str : strArr) {
                try {
                    Field declaredField = cls.getDeclaredField(str);
                    declaredField.setAccessible(true);
                    return declaredField;
                } catch (Throwable unused) {
                }
            }
            cls = cls.getSuperclass();
        }
        return null;
    }

    /**
     * 这次启动是不是「改道后一定收不回来」的形态。
     *
     * 只剩 FLAG_ACTIVITY_LAUNCH_ADJACENT（分屏相邻启动）：它要求新页面和调用方并排显示，
     * 而我们改道去的是确认框，并排语义必然丢失；而且它基本只出现在系统 UI 的分屏/画中画里，
     * 用户在那边点的就是一次明确选择。这类继续放行。
     *
     * FLAG_ACTIVITY_CLEAR_TASK 原本也在这里，是过度保守：它清的是「目标应用的任务栈」，
     * 确认框跑在自己的任务里（launchFlags 已被 shapeConfirm 换掉），用户点允许后
     * 原样重放，CLEAR_TASK 依旧作用在目标应用上，语义完整。菜鸟跳淘宝首页、
     * 支付宝跳淘宝详情这类主流电商链路全是 CLEAR_TASK，排除掉等于整条链路拦不住。
     */
    public static boolean hasFragileContext(Object obj, Intent intent) {
        if (intent == null) {
            return false;
        }
        try {
            return (intent.getFlags() & 4096) != 0;
        } catch (Throwable unused) {
            return false;
        }
    }

    /** 这次启动会清掉目标应用的任务栈（FLAG_ACTIVITY_CLEAR_TASK） */
    public static boolean clearsTask(Intent intent) {
        if (intent == null) {
            return false;
        }
        try {
            return (intent.getFlags() & 32768) != 0;
        } catch (Throwable unused) {
            return false;
        }
    }

    private static int intOf(Field field, Object obj, int i) {
        if (field == null) {
            return i;
        }
        try {
            return field.getInt(obj);
        } catch (Throwable unused) {
            return i;
        }
    }

    /**
     * 把 Request 的调用者身份换回去。
     *
     * 重放时这次 startActivity 是 BridgeActivity 发起的，callingUid 是 AppJump 自己，
     * 系统做 URI 授权检查时就会认为"授权方无权转授"，于是 SecurityException。
     * 这里换回原始应用，权限校验/包可见性都按原应用算。
     */
    public static boolean setCallingUid(Object obj, int i, String str) {
        boolean z = false;
        try {
            Field field = fCallingUid;
            if (field != null) {
                field.set(obj, Integer.valueOf(i));
                z = true;
            }
        } catch (Throwable unused) {
        }
        try {
            Field field2 = fRealCallingUid;
            if (field2 != null) {
                field2.set(obj, Integer.valueOf(i));
            }
        } catch (Throwable unused) {
        }
        if (str != null) {
            try {
                Field field3 = fCallingPackage;
                if (field3 != null) {
                    field3.set(obj, str);
                }
            } catch (Throwable unused) {
            }
        }
        return z;
    }

    public static Intent intent(Object obj) {
        try {
            Field field = fIntent;
            if (field == null) {
                return null;
            }
            return (Intent) field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    public static Object request(Object obj) {
        try {
            Field field = fRequest;
            if (field == null) {
                return null;
            }
            return field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 取本次调用里的 Request。
     * hook 到 execute() 时它只在字段 mRequest 里；hook 到 executeRequest(Request) 时是第 0 个参数。
     */
    public static Object pick(Object starter, Object[] args) {
        if (args != null && args.length > 0 && args[0] != null && requestClass != null
                && requestClass.isInstance(args[0])) {
            return args[0];
        }
        return request(starter);
    }

    /**
     * 整份 Request 的字段快照。
     *
     * ActivityStarter 的 mRequest 只有一个实例，执行完 onExecutionComplete() 会 reset() 原地清空并复用，
     * 存它的引用等于存了个空壳。所以这里 new 一个同类型对象，把每个字段搬过去。
     */
    public static Object copyRequest(Object src) {
        if (src == null || requestClass == null) {
            return null;
        }
        try {
            Constructor<?> constructor = requestClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            Object dst = constructor.newInstance();
            if (!copyFields(src, dst)) {
                return null;
            }
            return Intent.class.isInstance(intent(dst)) ? dst : null;
        } catch (Throwable th) {
            LogSink.error("Req.copyRequest", th);
            Diag.log("Request 快照失败: " + th);
            return null;
        }
    }

    /** 把快照写回当前请求：字段级还原，等于把这次启动换成「当初那一模一样的一次」 */
    public static boolean copyInto(Object src, Object dst) {
        return src != null && dst != null && copyFields(src, dst);
    }

    /**
     * 重放要用的 Intent。
     *
     * Android 16 给 Intent 加了「创建者令牌」：同一个 Intent 被非创建方拿去启动时，
     * 会被判成 Intent 重定向，走 logAndAbortForIntentRedirect 直接抛 SecurityException
     * （就是澎湃上看到的 [IntentRedirect Hardening]）。还有一条「令牌缺失/无效」的路径也直接抛。
     *
     * 我们这里重放的本来就是用户自己刚刚点的那一次跳转，所以把这块加固关掉，
     * 语义等同于 Android 15。先拷贝一份，不动原始对象。
     */
    public static Intent replayIntent(Intent intent) {
        if (intent == null) {
            return null;
        }
        Intent intent2;
        try {
            intent2 = new Intent(intent);
        } catch (Throwable unused) {
            intent2 = intent;
        }
        stripLaunchProtection(intent2);
        return intent2;
    }

    private static void stripLaunchProtection(Intent intent) {
        // Android 16 官方开关优先（API 36）
        boolean zDone = callNoArg(intent, "removeLaunchSecurityProtection");
        if (!zDone) {
            zDone = callNoArg(intent, "removeCreatorToken");
        }
        if (!zDone) {
            // 兜底：直接把创建者令牌抹掉
            setNullField(intent, "mExtendedInfo", "mCreatorToken", "mIntentCreatorToken");
        }
        // 「令牌缺失/无效」的标志位单独清一次，这条路径会直接抛异常
        setIntField(intent, "mExtendedFlags", 0);
    }

    private static boolean callNoArg(Object obj, String str) {
        try {
            Method method = obj.getClass().getMethod(str);
            method.setAccessible(true);
            method.invoke(obj);
            return true;
        } catch (Throwable unused) {
            return false;
        }
    }

    private static void setNullField(Object obj, String... strArr) {
        for (String str : strArr) {
            try {
                Field field = obj.getClass().getDeclaredField(str);
                field.setAccessible(true);
                field.set(obj, null);
            } catch (Throwable unused) {
            }
        }
    }

    private static void setIntField(Object obj, String str, int i) {
        try {
            Field field = obj.getClass().getDeclaredField(str);
            field.setAccessible(true);
            field.setInt(obj, i);
        } catch (Throwable unused) {
        }
    }

    /** 还原后把「Intent 创建者」清掉，等于告诉系统：这就是调用方自己发起的一次普通启动 */
    public static void clearIntentCreator(Object obj) {
        try {
            Field field = fIntentCreatorUid;
            if (field != null) {
                field.setInt(obj, -1);
            }
        } catch (Throwable unused) {
        }
        setNull(fIntentCreatorPackage, obj);
    }

    private static boolean copyFields(Object src, Object dst) {
        boolean zAny = false;
        try {
            Class<?> cls = src.getClass();
            while (cls != null && cls != Object.class) {
                for (Field field : cls.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    try {
                        field.setAccessible(true);
                        field.set(dst, field.get(src));
                        zAny = true;
                    } catch (Throwable unused) {
                        // final 字段之类，跳过即可
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable th) {
            LogSink.error("Req.copyFields", th);
        }
        return zAny;
    }

    public static int requestCode(Object obj) {
        return intOf(fRequestCode, obj, -1);
    }

    public static IBinder resultTo(Object obj) {
        try {
            Field field = fResultTo;
            if (field == null) {
                return null;
            }
            return (IBinder) field.get(obj);
        } catch (Throwable unused) {
            return null;
        }
    }

    public static boolean setIntent(Object obj, Intent intent) {
        try {
            Field field = fIntent;
            if (field == null) {
                return false;
            }
            field.set(obj, intent);
            return true;
        } catch (Throwable th) {
            LogSink.error("Req.setIntent", th);
            return false;
        }
    }

    private static void setNull(Field field, Object obj) {
        if (field != null) {
            try {
                field.set(obj, null);
            } catch (Throwable unused) {
            }
        }
    }

    public static int userId(Object obj) {
        return intOf(fUserId, obj, 0);
    }
}
