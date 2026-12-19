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
    private static Field fResolvedType;
    private static Field fResultTo;
    private static Field fResultWho;
    private static Field fUserId;
    /** Android 16 起 Request 多了「这份 Intent 的创建者」两个字段，判定 Intent 重定向用 */
    private static Field fIntentCreatorPackage;
    private static Field fIntentCreatorUid;
    /** ActivityStarter$Request 的类型，用来做整份请求的快照/还原 */
    private static Class<?> requestClass;
    /**
     * PendingIntent 来源。
     *
     * 微信这类应用被「外部点了一下」拉起时，真正发出 startActivity 的往往是它自己进程
     * 里的一个 PendingIntent —— caller 与 target 因此都是微信，判定成 same-app 直接放行。
     * 这个字段是唯一能还原「谁授权了这次启动」的线索：PendingIntent.getCreatorUid()
     * 指向当初创建它的那个应用。拿不到就是 null，不影响任何既有逻辑。
     */
    private static Field fPendingIntent;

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
            fResolvedType = findField(type, "resolvedType", "mResolvedType");
            fLaunchFlags = findField(type, "launchFlags", "mLaunchFlags");
            fIntentCreatorUid = findField(type, "intentCreatorUid");
            fIntentCreatorPackage = findField(type, "intentCreatorPackage");
            fPendingIntent = findField(type, "originatingPendingIntent", "mOriginatingPendingIntent", "pendingIntent");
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
     * 这次启动是否由 PendingIntent 代理；返回创建者 uid，没有则 0。
     *
     * 只在诊断模式下调用（一次反射 + 一次 getCreatorUid），不进任何判定分支 ——
     * 「按 creator 拦」是另一个需求，得先确认微信真走这条路。
     */
    public static int pendingCreatorUid(Object obj) {
        try {
            if (fPendingIntent == null) {
                return 0;
            }
            Object pi = fPendingIntent.get(obj);
            if (pi instanceof android.app.PendingIntent) {
                return ((android.app.PendingIntent) pi).getCreatorUid();
            }
        } catch (Throwable unused) {
        }
        return 0;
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
        // resolvedType 是原目标解析出来的 MIME 类型。系统重新解析时会拿它去和确认页的
        // intent-filter 对比：原请求带着类型（文件打开、带 type 的分享等）而确认页没有
        // filter 时，解析结果被滤掉，整次改道直接变成 START_CLASS_NOT_FOUND(-92)，
        // 表现还是「记录里有询问、屏幕没弹框」。确认页是显式组件，不需要类型。
        setNull(fResolvedType, obj);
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
     *
     * uid 和包名必须一起改、且必须改成功 —— 两者对不上时 MIUI 的
     * ActivityStarterImpl.isAllowedStartActivity 会拿它们做 AppOps 校验，直接
     * SecurityException、整次启动被取消（logcat 里是「Bad call made by uid 1000.
     * Package "android" does not belong to uid 10140」，随后确认页永远不出现）。
     * 而 Android 17 的 Request 上 `callingUid` 可能是 final：反射写会静默失败。
     * 所以这里写完要读回来看一眼，改不动就保留原包名，绝不留下「uid 是原应用、
     * 包名却是 android」的半成品。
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
        int nowUid = callingUid(obj);
        // uid 没改成目标值（字段 final / 写被拒）时，包名保持原样，让 AppOps 校验自洽
        String pkg = nowUid == i ? str : callingPackage(obj);
        if (pkg != null) {
            try {
                Field field3 = fCallingPackage;
                if (field3 != null) {
                    field3.set(obj, pkg);
                }
            } catch (Throwable unused) {
            }
        }
        return z && nowUid == i;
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
     *
     * 成功判据只有一条，而且是「引用同一」级别：快照里的 intent 必须就是源对象里那个 Intent。
     * 以前是「任意一个字段复制成功就算成功」，于是 intent 没搬过来（构造器/字段名变了）时
     * 也会被当成有效快照，用户点「确定放行」后重放的是一个空请求。
     *
     * 字段分两类，不是一视同仁：
     * - 硬性：intent。它是重放的载体，缺了就没有任何东西可以还原，直接判失败；
     * - 软性：callingUid / realCallingUid / callingPid / resultTo / resultWho /
     *   requestCode / activityOptions / userId / launchFlags。这些在部分 ROM 上是 final，
     *   反射写不进去属于「预期内的能力缺失」，运行期有对应补偿（身份用 Entry 里记下的那一份，
     *   resultTo 缺失会在重放时单独告警），判失败反而会把整类询问变成静默放行。
     *   但绝不静默：具体哪几个字段没搬过去，会写进诊断日志。
     *
     * 字段名按 {@link #bind} 的绑定结果判断，不假设某一版的字段名 —— 各 Android 版本的
     * Request 字段集合本来就不一样（Android 16 多了 intentCreator*），绑不上的字段自然不存在。
     */
    public static Object copyRequest(Object src) {
        if (src == null || requestClass == null) {
            return null;
        }
        try {
            Constructor<?> constructor = requestClass.getDeclaredConstructor();
            constructor.setAccessible(true);
            Object dst = constructor.newInstance();
            String missed = copyFields(src, dst);
            Intent want = intent(src);
            if (want == null || intent(dst) != want) {
                Diag.log("Request 快照失败：intent 未复制" + (missed == null ? "" : "（不可写：" + missed + "）"));
                return null;
            }
            // for-result 请求的 resultTo 也是硬性的：它没搬过去，用户点「确定放行」后
            // 目标应用起来了、跑完了，结果却回不到原调用方 —— 表现就是「授权完返回，
            // 游戏说取消了授权」。宁可这次不弹框（原请求照常执行，结果链路完好），
            // 也不要弹了框再重放一个拿不到结果的请求。
            Object resultTo = resultToObj(src);
            if (resultTo != null && resultToObj(dst) != resultTo) {
                Diag.log("Request 快照失败：resultTo 未复制，放弃询问");
                return null;
            }
            if (missed != null) {
                Diag.once("快照部分字段不可写：" + missed);
            }
            return dst;
        } catch (Throwable th) {
            LogSink.error("Req.copyRequest", th);
            Diag.log("Request 快照失败: " + th);
            return null;
        }
    }

    /**
     * 把快照写回当前请求：字段级还原，等于把这次启动换成「当初那一模一样的一次」。
     *
     * 返回值同样是「intent 是否真的换回去了」，而不是「任意字段写成功」。
     * 调用方拿 false 会走「仅恢复 Intent」的兜底路径，那条路径至少能让目标起来。
     */
    public static boolean copyInto(Object src, Object dst) {
        if (src == null || dst == null) {
            return false;
        }
        String missed = copyFields(src, dst);
        Intent want = intent(src);
        if (want == null || intent(dst) != want) {
            Diag.log("重放：整份请求未还原" + (missed == null ? "" : "（不可写：" + missed + "）"));
            return false;
        }
        if (missed != null) {
            Diag.once("重放：部分字段不可写 " + missed);
        }
        return true;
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
        // FLAG_ACTIVITY_REQUIRE_NON_BROWSER(1024) | FLAG_ACTIVITY_REQUIRE_DEFAULT(512)：
        // 这两个「限制匹配」标志只在原应用自己发起的请求里成立。用户已经在确认框里点了允许，
        // 重放时再带着它们，系统会按「只要非浏览器 / 只要默认应用」过滤解析结果 ——
        // 本机只有浏览器能接 https 时直接解析为空（aInfo null），重放返回
        // START_INTENT_NOT_RESOLVED(-91)，用户点什么都是「跳转已失效」。
        // X 文章页点 myactivity.google.com 链接带的正是 0x600。
        // 放行就是把用户批准的那次跳转真打开：去掉这两个限制，交给系统解析（选择器/默认浏览器）。
        try {
            int oldFlags = intent2.getFlags();
            int newFlags = oldFlags & ~1024 & ~512;
            if (newFlags != oldFlags) {
                intent2.setFlags(newFlags);
            }
        } catch (Throwable unused) {
        }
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

    /**
     * 逐字段搬运，返回搬不动的字段名（逗号分隔），全部成功返回 null。
     *
     * 「搬不动」和「字段不存在」要分开：不存在的字段在 bind 阶段就没绑上，
     * 这里遍历的是源对象实际拥有的字段，绑不上的自然不会出现在结果里。
     *
     * 目标对象往往是 system_server 复用了很多次的那个 Request，写不进去的字段会留着
     * 上一次启动的数据（比如上一次的 resultTo），所以非 final 字段写失败时顺手抹成默认值 ——
     * 宁可让这次重放显式缺字段（有日志、有兜底），也不要把别人的请求串进来。
     */
    private static String copyFields(Object src, Object dst) {
        StringBuilder missed = null;
        try {
            Class<?> cls = src.getClass();
            while (cls != null && cls != Object.class) {
                for (Field field : cls.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers())) {
                        continue;
                    }
                    Object value;
                    try {
                        field.setAccessible(true);
                        value = field.get(src);
                    } catch (Throwable th) {
                        missed = appendMissed(missed, field.getName());
                        continue;
                    }
                    try {
                        field.set(dst, value);
                    } catch (Throwable th) {
                        missed = appendMissed(missed, field.getName());
                        if (!Modifier.isFinal(field.getModifiers())) {
                            resetField(dst, field);
                        }
                    }
                }
                cls = cls.getSuperclass();
            }
        } catch (Throwable th) {
            LogSink.error("Req.copyFields", th);
        }
        return missed == null ? null : missed.toString();
    }

    private static StringBuilder appendMissed(StringBuilder sb, String str) {
        if (sb == null) {
            return new StringBuilder(str);
        }
        return sb.append(',').append(str);
    }

    /** 把非 final 字段抹成默认值，清掉复用对象里上一次请求的残留 */
    private static void resetField(Object obj, Field field) {
        try {
            Class<?> t = field.getType();
            if (!t.isPrimitive()) {
                field.set(obj, null);
            } else if (t == Integer.TYPE) {
                field.setInt(obj, 0);
            } else if (t == Boolean.TYPE) {
                field.setBoolean(obj, false);
            } else if (t == Long.TYPE) {
                field.setLong(obj, 0L);
            }
        } catch (Throwable unused) {
        }
    }

    /** 诊断用：把 Request 上影响解析/启动的字段拼成一行（只进 Diag，不进历史记录） */
    public static String describeReq(Object obj) {
        if (obj == null) {
            return "req=null";
        }
        try {
            StringBuilder sb = new StringBuilder("user=").append(userId(obj))
                    .append(" callUid=").append(intOf(fCallingUid, obj, -9))
                    .append(" callPid=").append(intOf(fCallingPid, obj, -9))
                    .append(" realUid=").append(intOf(fRealCallingUid, obj, -9))
                    .append(" realPid=").append(intOf(fRealCallingPid, obj, -9))
                    .append(" flags=").append(Integer.toHexString(intOf(fLaunchFlags, obj, 0)))
                    .append(" rtype=").append(fResolvedType == null ? "?" : fResolvedType.get(obj))
                    .append(" aInfo=").append(fActivityInfo == null || fActivityInfo.get(obj) == null ? "null" : "set")
                    .append(" rInfo=").append(fResolveInfo == null || fResolveInfo.get(obj) == null ? "null" : "set")
                    .append(" ctorUid=").append(fIntentCreatorUid == null ? "?" : intOf(fIntentCreatorUid, obj, -9))
                    .append(" pkg=").append(callingPackage(obj));
            Field f = findField(obj.getClass(), "filterCallingUid", "mFilterCallingUid");
            if (f != null) {
                sb.append(" filterUid=").append(f.getInt(obj));
            }
            return sb.toString();
        } catch (Throwable th) {
            return "describeErr=" + th;
        }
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

    /**
     * 改「这一次启动」落到哪个用户。返回是否写成功（个别 ROM 上字段可能是 final）。
     *
     * 只用于分身（小米 XSpace，userId=999）改道确认页：确认页在我们自己的应用里、只装在
     * 主用户 0，按 999 解析不到；快照已在改之前拍下（里面仍是 999），重放时 write-back 回 999。
     */
    public static boolean setUserId(Object obj, int i) {
        try {
            Field field = fUserId;
            if (field == null || obj == null) {
                return false;
            }
            field.setInt(obj, i);
            return true;
        } catch (Throwable unused) {
            return false;
        }
    }
}
