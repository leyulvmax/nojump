import android.content.Intent;
import com.lyl.nojump.hook.Req;
import java.lang.reflect.Field;

/**
 * 验证「整份 Request 字段快照 / 还原」这段纯反射逻辑。
 * 用一个形状接近 ActivityStarter$Request 的假类：包私有构造器、静态字段、final 字段、父子类字段。
 *
 * <p>intent 字段用真的 Intent 类型（test/androidstub 里的最小桩）：{@code Req.intent()} 会把它
 * 强转成 Intent，字段声明成 Object 会直接 ClassCastException —— 以前这个测试因此一直被
 * 标成 ENV-LIMITED，实际一行断言都没跑过。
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
        Intent intent = new Intent();
        Object caller = "CALLER-THREAD";
        String callingPackage = "com.tencent.tm";
        int callingUid = 10456;
        int callingPid = 3300;
        Object resultTo = "ACTIVITY-TOKEN";
        String resultWho = "who";
        int requestCode = 7;
        int launchFlags = 0x10000000;
        int userId = 999;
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
        check(dst.intent == src.intent, "intent 被还原（同一引用）");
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
        eqInt(dst.userId, 999, "userId 被还原（分身用户 999）");
        eqInt(Request.STATIC_SHOULD_NOT_COPY, 0, "静态字段不被写入");

        // 快照拿到的必须是一个独立对象，不能是原对象本身
        Request snapshotSrc = new Request();
        Object snapshot = Req.copyRequest(snapshotSrc);
        check(snapshot != null && snapshot != snapshotSrc, "快照是新对象，不是原请求本身");
        check(Req.intent(snapshot) == snapshotSrc.intent, "快照里的 Intent 与源请求同一个引用");
        check(Req.copyInto(snapshot, dst2()) , "快照可以再写回另一个请求");

        // 没有 Intent 的请求不许当有效快照：重放一个空请求比不弹框更糟
        Request noIntent = new Request();
        noIntent.intent = null;
        eq(Req.copyRequest(noIntent), null, "没有 Intent 时快照返回 null（不冒险）");

        // 分身（XSpace user 999）改道确认页：快照先拍（里面仍是 999），再把当前请求的
        // userId 临时切到 0 让确认页能在主用户解析到；重放时整体写回，userId 必须还是 999。
        Request dual = new Request();
        dual.intent = new Intent();
        dual.userId = 999;
        Object dualSnap = Req.copyRequest(dual);
        check(Req.setUserId(dual, 0), "分身改道：setUserId 写成功");
        eqInt(Req.userId(dual), 0, "分身改道：当前请求 userId 切到 0");
        Request dualDst = dst2();
        dualDst.userId = 0;
        check(Req.copyInto(dualSnap, dualDst), "分身快照可写回");
        eqInt(dualDst.userId, 999, "重放后 userId 还原成 999（XSpace 才能按原样解析目标）");
        check(!Req.setUserId(null, 0), "setUserId(null) 返回 false，不抛异常");

        // 重放去掉「只要非浏览器 / 只要默认应用」（X 文章链接带的 0x600）：
        // 不去掉时系统按限制过滤后解析为空（-91 START_INTENT_NOT_RESOLVED），
        // 用户点了允许只看到「跳转已失效」。保留 NEW_TASK 等其它标志，且不改原 Intent。
        Intent linkIntent = new Intent(Intent.ACTION_VIEW);
        linkIntent.setFlags(0x10000600);
        Intent linkReplay = Req.replayIntent(linkIntent);
        eqInt(linkReplay.getFlags(), 0x10000000, "重放去掉 REQUIRE_NON_BROWSER|REQUIRE_DEFAULT，保留 NEW_TASK");
        eqInt(linkIntent.getFlags(), 0x10000600, "原 Intent 的 flags 不被改动");

        System.out.println("通过 " + pass + " 项，失败 " + fail + " 项");
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static Request dst2() {
        Request dst = new Request();
        dst.reset();
        return dst;
    }

    private static void check(boolean ok, String str) {
        if (ok) {
            pass++;
        } else {
            fail(str + "：断言不成立");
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
