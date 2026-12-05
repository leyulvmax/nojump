import com.lyl.nojump.hook.Req;
import java.lang.reflect.Field;

/**
 * 验证「整份 Request 字段快照 / 还原」这段纯反射逻辑。
 * 用一个形状接近 ActivityStarter$Request 的假类：包私有构造器、静态字段、final 字段、父子类字段。
 */
public final class ReqCopyTest {
    private static int pass = 0;
    private static int fail = 0;

    public static final class FakeStarter {
        Request mRequest;
    }

    static class RequestBase {
        int realCallingUid = 1000;
        String callingFeatureId;
        static int STATIC_SHOULD_NOT_COPY = 0;
    }

    public static final class Request extends RequestBase {
        Object intent = "ORIGINAL-INTENT";
        Object caller = "CALLER-THREAD";
        String callingPackage = "com.tencent.tm";
        int callingUid = 10456;
        int callingPid = 3300;
        Object resultTo = "ACTIVITY-TOKEN";
        String resultWho = "who";
        int requestCode = 7;
        int launchFlags = 0x10000000;
        Object activityOptions = "OPTIONS";
        Object backgroundStartPrivileges = "PRIVS";
        boolean ignoreTargetSecurity = true;
        final int finalField = 42;

        Request() {
        }

        void reset() {
            intent = null;
            caller = null;
            callingPackage = null;
            callingUid = -1;
            resultTo = null;
            requestCode = -1;
            launchFlags = 0;
        }
    }

    public static void main(String[] args) {
        if (!Req.bind(FakeStarter.class)) {
            fail("Req.bind 失败");
            return;
        }
        Request src = new Request();
        Request dst = new Request();
        dst.reset();
        dst.callingPackage = "com.lyl.nojump";   // 模拟 bridge 自己这一次启动的残留字段
        dst.launchFlags = 0x18000000;

        if (!Req.copyInto(src, dst)) {
            fail("copyInto 返回 false");
            return;
        }
        eq(dst.callingPackage, "com.tencent.tm", "callingPackage 被还原");
        eq(dst.intent, "ORIGINAL-INTENT", "intent 被还原");
        eq(dst.caller, "CALLER-THREAD", "caller 被还原");
        eq(dst.resultTo, "ACTIVITY-TOKEN", "resultTo 被还原");
        eq(dst.resultWho, "who", "resultWho 被还原");
        eqInt(dst.requestCode, 7, "requestCode 被还原");
        eqInt(dst.callingUid, 10456, "callingUid 被还原");
        eqInt(dst.launchFlags, 0x10000000, "launchFlags 被还原（不再被 bridge 的覆盖）");
        eq(dst.activityOptions, "OPTIONS", "activityOptions 被还原");
        eq(dst.backgroundStartPrivileges, "PRIVS", "后台启动凭据被还原");
        eqInt(dst.realCallingUid, 1000, "父类字段被还原");
        eq(dst.callingFeatureId, null, "null 字段也被还原");
        eqInt(dst.finalField, 42, "final 字段被跳过且不破坏对象");
        eqInt(Request.STATIC_SHOULD_NOT_COPY, 0, "静态字段不被写入");

        // 快照拿到的必须是一个独立对象，不能是原对象本身
        Request snapshotSrc = new Request();
        Object snapshot = Req.copyRequest(snapshotSrc);
        // 假 Request 里没有真的 android Intent，copyRequest 会走「没有 Intent 就不算数」的兜底
        eq(snapshot, null, "没有 Intent 时快照返回 null（不冒险）");

        System.out.println("通过 " + pass + " 项，失败 " + fail + " 项");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static void eq(Object obj, Object obj2, String str) {
        if (obj == null ? obj2 == null : obj.equals(obj2)) {
            pass++;
        } else {
            fail(str + "：期望 " + obj2 + "，实际 " + obj);
        }
    }

    private static void eqInt(int i, int i2, String str) {
        if (i == i2) {
            pass++;
        } else {
            fail(str + "：期望 " + i2 + "，实际 " + i);
        }
    }

    private static void fail(String str) {
        fail++;
        System.out.println("FAIL " + str);
    }
}
