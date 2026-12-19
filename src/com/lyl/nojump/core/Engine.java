package com.lyl.nojump.core;

import android.content.ComponentName;
import android.content.Intent;
import android.os.Bundle;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/* JADX INFO: loaded from: classes.dex */
public final class Engine {
    private static final Map<String, Long> PAY_JUMPS = new ConcurrentHashMap();
    private static volatile String homePkg;
    /** 上一次尝试解析桌面的时间：解析失败也别每次跳转都重试一遍 */
    private static volatile long homeTryMs;

    private Engine() {
    }

    /**
     * 支付宝这一跳是不是在「收钱」。
     *
     * 以前只要目标包是支付宝就整段放行，理由是「付款来回别打断」。可支付宝对外只暴露一个通用
     * 入口 {@code alipays://platformapi/startapp}：广告、生活号、小程序、扫一扫全都走它 ——
     * 于是点广告一声不响进支付宝，和商店那条是同一个毛病。
     *
     * 免确认只留「扫一扫 / 付款码」一条：{@code saId=10000007} 或 {@code alipayqr://}。
     * <p>
     * {@code appId=20000067} 以前也被当成收银台（App 支付确实用它），但实测波点音乐里的
     * 广告唤起支付宝用的就是 {@code alipays://platformapi/startapp?appId=20000067} ——
     * 放行它等于广告照样静默跳支付宝，所以不再作为判据。付款那次多弹一次确认，点「允许」
     * 后照常跳到收银台，流程不会断。
     * <p>
     * 其余一律按普通跨应用跳转处理，该问就问；被问的那次会把完整链接记进诊断，
     * 方便再遇到「点广告直接进支付宝」时看真实参数。
     */
    private static boolean isAlipayCashier(Intent intent) {
        try {
            return isAlipayCashierUri(intent == null ? null : intent.getDataString());
        } catch (Throwable unused) {
            return false;
        }
    }

    /** 纯字符串判据，方便在 JVM 里测（Intent 在本地跑不了） */
    static boolean isAlipayCashierUri(String strData) {
        if (strData == null) {
            return false;
        }
        return hasParam(strData, "saId=10000007") || strData.startsWith("alipayqr://");
    }

    /** 参数必须整段相等：appId=200000670 不是收银台 */
    private static boolean hasParam(String strData, String strPair) {
        int i = strData.indexOf(strPair);
        if (i < 0) {
            return false;
        }
        int iEnd = i + strPair.length();
        return iEnd >= strData.length() || strData.charAt(iEnd) == '&' || strData.charAt(iEnd) == '#' || strData.charAt(iEnd) == '/';
    }

    /**
     * 支付宝 App 支付 SDK 的入口页：外部 App 直接拉起它进收银台，Intent 里没有 data 链接
     * （实测高德 / 京东付款：caller -> com.eg.android.AlipayGphone，act 就是这一页）。
     */
    private static final String ALI_PAY_TRANS = "com.alipay.android.app.TransProcessPayActivity";
    /** 支付宝收银台窗口（App 支付实际展示付款页的那一页，高德也是直接起它） */
    private static final String ALI_PAY_FLYBIRD = "com.alipay.android.app.flybird.ui.window.FlyBirdWindowActivity";
    /**
     * 支付宝 MSP 容器：一次 App 支付里紧跟在 TransProcess 后面（0.8~3 秒），但它本身是
     * 通用 H5 容器 —— 外部 App 也能用它打开支付宝里的任意页面，所以不能单凭类名放行，
     * 只在同一对「发起方 → 支付宝」已经进入支付流程后的短窗口里认。
     */
    private static final String ALI_PAY_MSP = "com.alipay.android.msp.ui.views.MspContainerActivity";
    /** 支付流程后续页的窗口：SDK 从点付款到收银台落地实测 1~10 秒，留足余量 */
    private static final long PAY_FOLLOW_MS = 60000L;

    /** 纯字符串判据：这个页面本身是不是支付宝收银台流程的一部分（不是广告落地页） */
    static boolean isAlipayPayActivity(String strAct) {
        return ALI_PAY_TRANS.equals(strAct) || ALI_PAY_FLYBIRD.equals(strAct);
    }

    /** MSP 容器：只有同一次支付刚放行过才认 */
    static boolean isAlipayPayFollowActivity(String strAct) {
        return ALI_PAY_MSP.equals(strAct);
    }

    private static Decision checkPayment(Rules rules, Intent intent, String str, String str2, String str3) {
        long jCurrentTimeMillis = System.currentTimeMillis();
        if (rules.aliPkg != null && rules.aliPkg.equals(str2)) {
            String strAct = activityOfResolved(intent);
            if (isAlipayCashier(intent) || isAlipayPayActivity(strAct)
                    || (isAlipayPayFollowActivity(strAct) && isPayFollow(str, str2, jCurrentTimeMillis))) {
                rememberPay(str, str2, jCurrentTimeMillis);
                return Decision.allow("pay:alipay", str2, str3);
            }
            // 不是收银台：把具体链接与页面记一行，下次再有人反馈「点广告直接进支付宝」，
            // 能直接看出广告用的是哪个 appId / 哪一页，不用猜。
            String strData = intent == null ? null : intent.getDataString();
            String strLogKey = "alipay-ad:" + strData + "@" + strAct;
            if (Diag.first(strLogKey)) {
                Diag.log("alipay not cashier: caller=" + str + " act=" + strAct + " data=" + strData);
            }
        }
        if (rules.wxPkg != null && rules.wxPkg.equals(str2) && intent.getIntExtra("_wxapi_command_type", -1) == rules.wxPayCmd) {
            rememberPay(str, str2, jCurrentTimeMillis);
            return Decision.allow("pay:wechat", str2, str3);
        }
        Long l = PAY_JUMPS.get(str2 + "|" + str);
        if (l == null || jCurrentTimeMillis - l.longValue() >= ((long) rules.payBackTtlSec) * 1000) {
            return null;
        }
        return Decision.allow("pay:back", str2, str3);
    }

    /** 同一对 caller → 支付宝 刚按支付放行过：短窗内同链路的后续页属于这一次付款 */
    private static boolean isPayFollow(String str, String str2, long j) {
        try {
            Long l = PAY_JUMPS.get(str + "|" + str2);
            return l != null && j - l.longValue() <= PAY_FOLLOW_MS;
        } catch (Throwable unused) {
            return false;
        }
    }

    /**
     * 用户手写的允许规则放行了支付页（页面级 / 包级）时也要记下支付会话：
     * 否则后面的 MSP 容器拿不到「刚付过款」的上下文，又会弹一次确认框。
     */
    private static void rememberPayIfPayActivity(Rules rules, String str, String str2, String strAct) {
        if (rules == null || str == null || str2 == null) {
            return;
        }
        if (rules.aliPkg != null && rules.aliPkg.equals(str2)
                && (isAlipayPayActivity(strAct) || isAlipayPayFollowActivity(strAct))) {
            rememberPay(str, str2, System.currentTimeMillis());
        }
    }

    public static Decision decide(Intent intent, int i, String str, int i2) {
        try {
            return decideInner(intent, i, str, i2);
        } catch (Throwable th) {
            // 安全放行原则不动：模块异常不能把用户困在打不开应用的状态里。
            // 但现在要留下「出了什么事」——以前只有一行 logcat，诊断页里看不到，
            // 用户会觉得「模块开着，只是不拦了」其实是判定链崩了。
            LogSink.error("Engine.decide", th);
            Fault.note(Fault.DECIDE, "decide", th);
            return Decision.allow("exception", null, null);
        }
    }

    /**
     * 「全部询问」模式的作用面。
     *
     * 只列「默认放行」的那几档 —— 它们正是用户平时看不到、广告却能借道溜过去的地方：
     * <ul>
     *   <li>same-app / same-uid：应用内部翻页。增强模式只问「另起窗口」，这里连普通翻页也问；</li>
     *   <li>system-app*：目标是系统应用（相册、商店、安装器、权限框）；</li>
     *   <li>target-allowlist / caller-allowlist：两个白名单；</li>
     *   <li>appbrand-allowed：小程序确认关掉之后的那条放行。</li>
     * </ul>
     *
     * 不在表里的放行一律不升级，最重要的是这几条：
     * <ul>
     *   <li>rule-allow / act-allow / inner-rule-allow：用户自己存的显式规则，比模式更具体。
     *       否则「在弹层里点允许并存成规则」这件事会失效 —— 存完还问，等于死循环；</li>
     *   <li>launcher / launcher-target：桌面点图标、应用退回桌面。问了手机就没法用了；</li>
     *   <li>share / chooser：分享面板与系统选择器，这两处是用户在挑，改道会把链掐断；</li>
     *   <li>flow / inner-flow / appbrand-allowed-recent：用户刚点过「允许」的那一跳及其重放；</li>
     *   <li>pay:back：支付回程，钱的事不打断（resultTo 断了会回「已取消」）；</li>
     *   <li>unresolved / disabled / off / self / sys-caller / exception：本来就不该问。</li>
     * </ul>
     */
    private static boolean askAllCovers(String str) {
        if (str == null) {
            return false;
        }
        switch (str) {
            case "same-app":
            case "same-uid":
            case "system-app":
            case "system-app-uri":
            case "system-app-content":
            case "target-allowlist":
            case "caller-allowlist":
            case "appbrand-allowed":
                return true;
            default:
                return false;
        }
    }

    /**
     * 决定完了之后再收一道：「全部询问」模式下把默认放行改成询问。
     *
     * 放在这里而不是散在十几个 return 上，是为了让这个模式只有一处生效点 ——
     * 加新的默认放行分支时不会漏，改豁免项时也只改 {@link #askAllCovers} 一张表。
     *
     * 升级成询问而不是直接抛 ask，是为了复用既有链路：askOrFlow 那套「刚批准过的
     * 一跳别再问」的窗口仍然有效，否则用户点允许之后的重放会被自己再问一次。
     */
    private static Decision askAllUpgrade(Decision decision, Intent intent, int i, String str) {
        try {
            if (decision == null || decision.action != Decision.ALLOW) {
                return decision;
            }
            Rules rules = RuleStore.get();
            // logOnly 优先：只记录的模式下不弹框，否则「只记录」名不副实
            if (rules == null || !rules.askAll || rules.logOnly) {
                return decision;
            }
            if (!askAllCovers(decision.reason)) {
                return decision;
            }
            String strTarget = decision.targetPkg;
            if (strTarget == null || strTarget.length() == 0) {
                return decision;
            }
            String strCaller = str;
            if (strCaller == null) {
                String[] strArr = PkgCache.packagesForUid(i);
                if (strArr != null && strArr.length > 0) {
                    strCaller = strArr[0];
                }
            }
            // 用户刚点过「允许」：同一次点击被系统拆成几次 start、或者我们自己在重放，
            // 都属于同一个决定，不能再弹第二个框。
            int flowDir = Flow.hit(strCaller, strTarget);
            if (flowDir != Flow.MISS) {
                // 结论没变：还是放行。变的只是 reason —— 以前这里原样返回上层判定，
                // 诊断里永远写着 same-app / system-app，看不出这一跳其实是被豁免掉的。
                return Decision.allow(flowReason(flowDir), strTarget, decision.host, decision.act);
            }
            String strAct = decision.act != null ? decision.act : activityOf(intent);
            String strHost = decision.host != null ? decision.host : hostOf(intent);
            if (Diag.first("ask-all:" + strCaller + ">" + strTarget + "@" + strAct)) {
                Diag.log("ask-all: " + strCaller + " -> " + strTarget + " act=" + strAct
                        + " 原来是 " + decision.reason);
            }
            return Decision.ask("ask-all", strTarget, strHost, strAct);
        } catch (Throwable th) {
            // 升级失败就当没开这个模式，绝不能让判定链崩掉
            Fault.note(Fault.DECIDE, "ask-all", th);
            return decision;
        }
    }

    private static Decision decideInner(Intent intent, int i, String str, int i2) {
        return askAllUpgrade(decideCore(intent, i, str, i2), intent, i, str);
    }

    private static Decision decideCore(Intent intent, int i, String str, int i2) {
        Decision decisionBlock;
        Decision decisionCheckPayment;
        String[] strArrPackagesForUid;
        Rules rules = RuleStore.get();
        if (RuleStore.isDisabled()) {
            return Decision.allow("disabled", null, null);
        }
        if (rules == null || !rules.enabled) {
            return Decision.allow("off", null, null);
        }
        if (!PkgCache.isReady()) {
            return Decision.allow("no-pm", null, null);
        }
        if (intent == null) {
            return Decision.allow("null-intent", null, null);
        }
        ComponentName component = intent.getComponent();
        if (component != null && K.OWN.equals(component.getPackageName())) {
            return Decision.allow("self", null, null);
        }
        if (str == null && (strArrPackagesForUid = PkgCache.packagesForUid(i)) != null && strArrPackagesForUid.length > 0) {
            str = strArrPackagesForUid[0];
        }
        if (str == null) {
            str = "uid:" + i;
        }
        if (K.OWN.equals(str)) {
            return Decision.allow("own-caller", null, null);
        }
        if (i == 1000) {
            return Decision.allow("sys-caller", null, null);
        }
        if (str != null && (str.contains("smartsidebar") || str.contains("floatwindow"))) {
            return Decision.allow("sidebar", null, null);
        }
        String packageName = component != null ? component.getPackageName() : intent.getPackage();
        if (packageName == null) {
            packageName = PkgCache.resolve(intent, i2);
            // 隐式 VIEW 被解析到系统选择器（intentresolver）时**不能**当成「用户在挑一个」直接放行：
            // Android 16 + 小米上，即使有默认/角色浏览器、系统真正启动时根本不显示选择器，
            // resolveActivity() 仍会返回 ResolverActivity（MIUI 的 ActivityStarterImpl 随后用
            // AppContinuityRouterStub.updateIntentAvoidShowResolverActivity 改写成具体应用）。
            // 实测记录：酷安广告先问微信、取消后再发隐式 VIEW
            // https://offsiteact.meituan.com/... ——这里变成 target=com.android.intentresolver
            // reason=chooser 放行，logcat 里紧接着直接 START 了 mark.via.gp/mark.via.Shell，
            // 一个确认框都没有，记录里也查不到浏览器那一跳。
            // 退回候选判断：单候选按真实目标走规则/询问，多候选弹「浏览器」确认。
            if (Chooser.isResolverPkg(packageName) && Chooser.isViewIntent(intent)) {
                if (Diag.first("view-resolver:" + str + ">" + hostOf(intent))) {
                    Diag.log("view 落到选择器，按候选处理: caller=" + str + " -> " + packageName);
                }
                packageName = null;
            }
        }
        if (packageName == null) {
            // 解析不到唯一目标。最常见的原因是「两个以上应用都能接、又没有设默认」——
            // 装了两个浏览器再点链接就是这样：resolveActivity 遇到歧义直接返回 null。
            // 以前这个 null 一路变成 unresolved 放行，于是「跳浏览器」这类跳转
            // 既不弹框也不记录，看着像拦截失效。这里补上：
            //   恰好一个候选 → 就当它是目标，照常走规则/询问；
            //   多个候选     → 目标由用户在系统选择器里定，但「要跳出去」本身仍然要问一次。
            String[] strArrCand = Chooser.candidates(intent);
            if (strArrCand != null && strArrCand.length == 1) {
                packageName = strArrCand[0];
            } else if (strArrCand != null && strArrCand.length > 1) {
                // 黑名单在这里也要生效：名单里的应用跳浏览器同样该拦，不能借「多候选」绕过去
                Decision decisionBlack = blacklist(rules, str, intent, null);
                if (decisionBlack != null) {
                    return decisionBlack;
                }
                String strHostCand = hostOf(intent);
                if (Diag.first("chooser-view:" + strHostCand)) {
                    Diag.log("multi-candidate " + str + " -> " + strArrCand.length + " apps host=" + strHostCand);
                }
                return rules.logOnly
                        ? Decision.allow("logonly:chooser-view", null, strHostCand)
                        : Decision.ask("chooser-view", null, strHostCand);
            }
        }
        if (packageName == null) {
            return Decision.allow("unresolved", null, null);
        }
        // 外部 App 唤起微信小程序。
        //
        // 实测（Android 13 / 微信 8.x）外部指令进门后微信会连起三跳，调用方全是 com.tencent.mm：
        //   LauncherUI → .plugin.base.stub.WXBizEntryActivity（dat=weixin://dl/...）→ .plugin.appbrand.*.*ProxyUI
        // 判 same-app 会把这三跳全放掉，用户看到的就是「没点确认就已经进微信了」。
        // 所以判据落在内容上：weixin://dl/business 协议 + appbrand 代理页，见 isAppBrandIntent。
        //
        // 必须放在 same-app 之前：这些请求的调用方和目标都是 com.tencent.mm，放后面永远走不到。
        //
        // 增强模式（enhance）：微信自己点小程序也走这条分支。
        // 那种跳转不带 weixin://dl/business，落点也不是 ProxyUI 而是容器页 AppBrandUI00/01，
        // 所以 isAppBrandIntent 认不出来，默认走下面的 same-app 直接放行。
        // 「最近有外部应用想进来」的窗口里不算 —— 那是外部唤起链路的中间跳，
        // 已经由外层那一跳问过了，再问就是「又得拒两次」。
        boolean isInner = rules.enhance && rules.askAppBrand
                && packageName.equals(str) && AppBrandWatch.recent() == null
                && isAppBrandContainer(intent);
        if (isInner || isAppBrandIntent(intent, packageName, rules.wxPkg)) {
            String strProxyAct = activityOfResolved(intent);
            String strHost = hostOf(intent);
            // 走到这里已经确认是小程序链路（带 weixin://dl/business，或直接落在代理页）。
            // 微信这次落在外层主界面、中转页、代理页还是容器页，对用户都是同一件事：
            // 打开小程序。所以规则一律按「小程序」这一类去存和查 ——
            // 否则用户按「仅相同目标页面」存下的规则只认当时那一个落点，微信换条路又问一遍，
            // 表现就是「得拒绝两次」。
            String strKeyAct = Rules.WX_APPBRAND_ANY;
            if (Diag.first("appbrand-act:" + strProxyAct)) {
                Diag.log("小程序链路页面=" + strProxyAct + " caller=" + str);
            }
            // 「记住选择」写出来的规则，src 是真实发起方（虎牙、波点、中国银行……），而这一跳的 caller
            // 是微信自己。照 caller 查规则永远查不到，用户点了「以后都拒绝」还是会被一次次地问。
            // 所以用 AppBrandWatch 记下的发起方去查；页面级规则优先于包级规则。
            //
            // 但发起方不一定拿得到：微信自己被 PendingIntent / 自己的 IPC 唤起时，
            // ActivityStarter 这一层根本看不到外部应用，AppBrandWatch 是空的，弹框上写的
            // 就是「微信」。这时候用户点「记住」，规则就存在 微信 → 微信 名下。
            //
            // 「两个都查」只用于发起方拿不到的时候。一旦拿到了外部发起方，就只认它的规则 ——
            // 以前不管拿没拿到都把 caller（微信）再查一遍，于是只要存过一条「微信 → 微信 小程序允许」
            // （在来源显示成微信的弹框上点了允许，或在全部询问模式里顺手记住），任何外部 App
            // 唤起小程序都会垫着这条规则静默放行：弹框永远不弹，拒绝/询问都拦不住。
            String strOrigin = AppBrandWatch.recent();
            String[] strSrcs = (strOrigin != null && !strOrigin.equals(packageName))
                    ? new String[]{strOrigin}
                    : new String[]{str};
            for (String strSrc : strSrcs) {
                if (strSrc == null || strSrc.length() == 0) {
                    continue;
                }
                String strSrcRule = rules.findActRule(strSrc, packageName, strKeyAct, strHost);
                if (strSrcRule == null) {
                    // 兼容 1.8.9 及以前按具体页面存的老规则（LauncherUI / 某个 ProxyUI）
                    strSrcRule = rules.findActRule(strSrc, packageName, strProxyAct, strHost);
                }
                if (strSrcRule == null) {
                    strSrcRule = rules.findRule(strSrc, packageName, strHost);
                }
                if ("rule:block".equals(strSrcRule)) {
                    return Decision.block("appbrand-rule-block", packageName, strHost, strKeyAct);
                }
                if ("rule:allow".equals(strSrcRule)) {
                    return Decision.allow("appbrand-rule-allow", packageName, strHost, strKeyAct);
                }
            }
            if (rules.logOnly) {
                return Decision.allow("logonly:appbrand", packageName, null, strKeyAct);
            }
            // 用户刚点了「允许」：我们重放外层请求之后，微信会接着发起自己的内部跳。
            // 这一次属于同一个决定的后续动作，不该再问一遍。
            // 分身 / 系统的「用哪个应用打开」还会把同一次启动再发一遍，caller 仍是原来那个
            // 应用，也一并放行 —— 否则用户点完允许又冒出第二个框。
            if (AppBrandWatch.allowedRecently()
                    && (packageName.equals(str) || str.equals(AppBrandWatch.allowedCaller()))) {
                return Decision.allow("appbrand-allowed-recent", packageName, strHost, strKeyAct);
            }
            // 外层那条刚弹过框、用户还没做决定，内层又来一条。再弹一个框就是「得拒绝两次」。
            // 内层这条先按「等决定」挡住；用户点允许时重放会重新走一遍，联同上一条一起放行。
            //
            // 只在「有外部发起方」时这么做：那说明确实是外部 App 点的广告。用户自己在微信里
            // 点小程序时 AppBrandWatch 是空的，不该被这条挡住。
            if (packageName.equals(str) && AppBrandWatch.recent() != null
                    && AppBrandWatch.askedRecently(0L)) {
                return Decision.block("appbrand-dedup", packageName, strHost, strKeyAct);
            }
            // 增强模式：微信自己点小程序。这里没有外部发起方，不能存成规则 ——
            // 「微信 → 微信 小程序」这条一旦存下来，外部 App 唤起小程序时也会命中
            // （查规则时会退到 caller 自己那一侧），等于把广告唤起一起放掉了。
            // 所以只做一次性询问，确认页那边也不会显示「记住选择」。
            if (isInner) {
                if (AppBrandWatch.innerAskedRecently(0L)) {
                    return Decision.block("appbrand-dedup", packageName, strHost, strKeyAct);
                }
                AppBrandWatch.noteInnerAsk();
                return Decision.ask("appbrand-inner", packageName, null, strKeyAct);
            }
            if (rules.askAppBrand) {
                AppBrandWatch.noteAsk();
                return Decision.ask("appbrand-external", packageName, null, strKeyAct);
            }
            return Decision.allow("appbrand-allowed", packageName, null, strKeyAct);
        }
        if (packageName.equals(str)) {
            // 外部 App 刚把「打开小程序」的指令塞给微信，那一跳已经弹框了。此刻微信会用
            // SAW 权限从后台把自己拽到前台（LauncherUI / 小程序容器），调用方和目标都是
            // com.tencent.mm。用户还没做决定，微信不该先闪出来 —— 直接挡掉，等点「允许」再重放。
            //
            // 两个条件都必须带：
            //   1) recent()：窗口里确实有一次「要唤起小程序」的外部请求（StarterHook 只对
            //      带 weixin://dl/business、中转页或 appbrand 页面的请求打点，桌面启动微信
            //      不会再打点 —— 以前打点，导致从桌面点微信后 10 秒内自己开小程序被静默挡掉）；
            //   2) askedRecently()：那一跳真的弹了框、还在等用户决定。只看 recent 的话，
            //      用户已经拒绝 / 框已超时之后，微信自己开小程序还会被无声拦截。
            //
            // 用户点「允许」时重放的是通道 A 的原始请求，那条的 caller 是外部应用，
            // 不会进这个分支；重放前 AppBrandWatch 会被清空，所以微信随后的正常启动不受影响。
            //
            // WXBizEntryActivity 也要一起挡：它是外部指令进来后的中转页，实测里
            // 「波点 → LauncherUI」被规则挡掉之后，紧接着就是「微信 → WXBizEntryActivity」
            // 走 same-app 放行 —— 这一跳会把微信的任务整体提到前台，用户先看到一下白屏，
            // 80ms 后我们的确认框才盖上来。挡掉它，微信在用户做决定之前一个窗口都不会露。
            if (AppBrandWatch.recent() != null && AppBrandWatch.askedRecently(0L)
                    && (isWechatLauncher(intent) || isAppBrandContainer(intent) || isWechatBizEntry(intent))) {
                return Decision.block("appbrand-wakeup", packageName, null);
            }
            // 应用在自己内部再起一个页面/窗口。
            //
            // 默认放行同包启动是因为「用户自己在应用里点下一页」，但广告全屏页、浮层页、
            // 小程序容器走的也是同一条路 —— 它们不改包名，只是另开一个窗口盖上来，
            // 从系统角度看和翻页没有区别。所以分两档认：
            //
            // 第一档（默认开，不需要增强模式）：认得出是广告 SDK 的展示页。
            // 激励视频 / 插屏这类页面常常就在宿主任务里直接 startActivity，一个标志都不带
            // （实测酷安点广告，弹框的同时穿山甲的 TTFullScreenVideoActivity 已经起来了），
            // 只能靠页面类名认，见 isAdActivity。判据只匹配各 SDK 自己的包名，
            // 不猜「类名带 ad/reward」，所以正常业务页不会被误判。这是拦截效果最实在的一档，
            // 默认就生效。
            //
            // 第二档（增强模式）：认不出广告特征，但这次启动确实另起了一个窗口。
            // 判据落在 Intent 标志上：NEW_TASK、MULTIPLE_TASK、NEW_DOCUMENT、CLEAR_TASK
            // 任一命中，也就是最近任务里会多出一张自己的卡片。普通翻页不带这些标志，
            // 所以不受影响。这一档噪声比第一档大（有些应用每个详情页都是新任务），
            // 因此留给用户自己决定开不开。
            //
            // 规则只认「自己 → 自己」且来源写实的那些（见 Rules.findInnerRule）。
            // 一条 src=* 的粗规则（比如整包拦某个应用）不能拿来做这件事，否则
            // 打开该应用点任何一下都会被拦，应用等于废了。
            String strInnerAct = activityOfResolved(intent);
            String strInnerHost = hostOf(intent);
            // 先让用户自己给这个应用存过的「同应用」规则说话。
            // 记录页的「同应用」栏里点一条、选「只拦这个页面」存出来的就是
            // src = dst = 应用 的规则；这类规则既不参与跨应用判定，也不该被下面的
            // 「是否广告页」决定要不要看 —— 否则用户存了规则却一点效果都没有。
            if (rules.hasInnerRule(packageName)) {
                String strInnerRule = rules.findInnerRule(packageName, strInnerAct, strInnerHost);
                if (strInnerRule != null) {
                    if ("rule:block".equals(strInnerRule)) {
                        return Decision.block("inner-rule-block", packageName, strInnerHost, strInnerAct);
                    }
                    return Decision.allow("inner-rule-allow", packageName, strInnerHost, strInnerAct);
                }
            }
            boolean zAdPage = isAdActivity(strInnerAct);
            boolean zNewWindow = !zAdPage && rules.enhance && isExtraWindow(intent.getFlags());
            if (zAdPage || zNewWindow) {
                // 用户刚点了「允许」，我们正在重放原始请求 —— 不再问第二遍。
                // 不加这一条，点一次「允许」会被自己的重放再拦一次，来回无限。
                int flowDir = Flow.hit(str, packageName);
                if (flowDir != Flow.MISS) {
                    return Decision.allow(flowReason(flowDir), packageName, null, strInnerAct);
                }
                if (rules.logOnly) {
                    return Decision.allow(zAdPage ? "logonly:ad-activity" : "logonly:inner-window",
                            packageName, null, strInnerAct);
                }
                return Decision.ask(zAdPage ? "ad-activity" : "inner-window", packageName, null, strInnerAct);
            }
            return Decision.allow("same-app", packageName, null);
        }
        PkgCache.AppInfo appInfo = PkgCache.appInfo(packageName, i2);
        if (appInfo != null && appInfo.uid == i) {
            return Decision.allow("same-uid", packageName, null);
        }
        // 桌面拉起应用是用户最正常的一次操作。这条必须放在黑名单之前：万一有人照着
        // 历史记录误把桌面加进了黑名单，桌面点任何图标都会被拦，手机等于废了，
        // 只能连电脑删文件救回来。所以这里没有开关，永远放行。
        if (isLauncher(str, i2)) {
            return Decision.allow("launcher", packageName, hostOf(intent));
        }
        // 反过来：目标就是桌面（应用里点「返回桌面」、退到后台）也不该弹确认框，
        // 更不该被拉黑名单拦下来 —— 那样连回桌面都回不去。
        if (isLauncher(packageName, i2)) {
            return Decision.allow("launcher-target", packageName, hostOf(intent));
        }
        // 应用黑名单：名单里的应用发起的任何跨应用跳转一律拦掉，连询问都不给。
        // 放在所有规则之前 —— 这是对整个应用的定性，单条「放行某页面」的规则不该推翻它。
        // 注意只拦跨应用：它自己内部的 Activity 跳转在上面的 same-app / same-uid 已经放行，
        // 否则应用本身就是打不开的状态。
        Decision decisionBlack = blacklist(rules, str, intent, packageName);
        if (decisionBlack != null) {
            return decisionBlack;
        }
        // 选择器中转：目标落在 intentresolver 上，说明这一跳是「让用户从多个应用里挑一个」，
        // 真正要打开的应用此刻还没定。给它弹确认框只会显示成「→ IntentResolver」，
        // 建的规则也记在这个中转应用头上 —— 而选择器本身就是一次用户选择，直接放行。
        // （只有一个候选的情况在 StarterHook 里已经解包成真实目标，走不到这里。）
        if (Chooser.isResolverPkg(packageName)) {
            return Decision.allow("chooser", packageName, null);
        }
        // 页面级规则优先级最高：它比「目标白名单」「系统应用放行」「URI 授权默认询问」
        // 都更具体，只有这样才谈得上「拦一个页面、其余照常」。
        String strAct = activityOf(intent);
        if (strAct == null && rules.hasActRules()) {
            strAct = PkgCache.resolveAct(intent);
        }
        String strActHost = hostOf(intent);
        String strActRule = str == null ? null : rules.findActRule(str, packageName, strAct, strActHost);
        if (strActRule != null) {
            if (Diag.first("act:" + strAct)) {
                Diag.log("act rule: " + strAct + " -> " + strActRule);
            }
            if ("rule:allow".equals(strActRule)) {
                rememberPayIfPayActivity(rules, str, packageName, strAct);
            }
            Decision decisionAct = "rule:allow".equals(strActRule)
                    ? Decision.allow("act-allow", packageName, strActHost, strAct)
                    : Decision.block("act-block", packageName, strActHost, strAct);
            if (!rules.logOnly || decisionAct.action == 0) {
                return decisionAct;
            }
            return Decision.allow("logonly:act-block", packageName, strActHost, strAct);
        }
        String strHostOf = hostOf(intent);
        // 显式规则优先于所有默认策略。以前包级规则只在「普通跳转」那一支里查，
        // 于是带 URI 授权的跳转（分享文件、装 APK、相机→相册）明明写了拦截规则
        // 还是照样弹窗 —— 弹窗里点「以后都拒绝」等于没生效。
        String strFindRule = rules.findRule(str, packageName, strHostOf);
        // 以前这里按「进程内只记一次」去重，于是反馈里最想看的那个现场永远不出现：
        // 用户说「加了规则还是弹」，日志里既看不到查了没查、也看不到 src / act 对不对。
        // 改成按「src + 目标 + 页面 + 结果」这一组去重：同一组合只记一行，不同组合都记，
        // 日志量仍然有上限，但一次跳转到底查了什么、命中没有，一眼能看出来。
        String strLookupKey = "rule:" + str + ">" + packageName + "@" + strAct + "=" + strFindRule;
        if (Diag.first(strLookupKey)) {
            Diag.log("rule lookup: src=" + str + " dst=" + packageName + " act=" + strAct
                    + " host=" + strHostOf + " n=" + rules.rules.size() + " hit=" + strFindRule);
        }
        if ("rule:allow".equals(strFindRule)) {
            rememberPayIfPayActivity(rules, str, packageName, strAct);
            return Decision.allow("rule-allow", packageName, strHostOf);
        }
        if ("rule:block".equals(strFindRule)) {
            return rules.logOnly
                    ? Decision.allow("logonly:rule-block", packageName, strHostOf)
                    : Decision.block("rule-block", packageName, strHostOf);
        }
        if (rules.allowTargetPackages.contains(packageName)) {
            return Decision.allow("target-allowlist", packageName, strHostOf);
        }
        // 分享不询问。
        //
        // 分享的两次动作都是用户自己做的：点应用里的「分享」，再在系统面板里挑一个目标。
        // 以前这里按「带 URI 授权的跳转」弹确认框，后果是这条链被改道掐断 —— 请求挂在
        // 选择器的 ActivityRecord 上，选择器选完立刻 finish()，确认页被判成同一条启动的
        // 一部分跟着消失，于是「选完应用没反应，文件也发不出去」。
        // 想拦某个分享目标，用规则或黑名单，它们在上面已经判过了。
        String strAction = intent.getAction();
        if (Intent.ACTION_SEND.equals(strAction) || Intent.ACTION_SEND_MULTIPLE.equals(strAction)) {
            return Decision.allow("share", packageName, strHostOf);
        }
        try {
            int flags = intent.getFlags();
            if ((flags & 1) == 0 && (flags & 2) == 0 && (flags & 64) == 0) {
                if (intent.getClipData() != null && intent.getData() != null && "content".equals(intent.getData().getScheme())) {
                    // 同理：目标是系统应用就放行，别让系统内的正常接力也弹窗
                    if (rules.allowSystemApps && appInfo != null && appInfo.system
                            && !rules.systemAppExceptions.contains(packageName)) {
                        return Decision.allow("system-app-content", packageName, strHostOf);
                    }
                    return askOrFlow("content-handoff", packageName, strHostOf, str);
                }
                if (rules.allowCallerPackages.contains(str)) {
                    return Decision.allow("caller-allowlist", packageName, strHostOf);
                }
                if (rules.allowPayment && (decisionCheckPayment = checkPayment(rules, intent, str, packageName, strHostOf)) != null) {
                    return decisionCheckPayment;
                }
                if (rules.allowSystemApps && appInfo != null && appInfo.system && !rules.systemAppExceptions.contains(packageName)) {
                    return Decision.allow("system-app", packageName, strHostOf);
                }
                // 走到这里说明没有任何显式规则命中，只能是问（或命中刚批准的流程链）
                decisionBlock = askOrFlow("cross-app", packageName, strHostOf, str);
                if (decisionBlock.action == 1 && rules.wxPkg != null
                        && rules.wxPkg.equals(packageName)
                        && str != null && !rules.wxPkg.equals(str)
                        && (isWechatLauncher(intent) || isWechatBizEntry(intent))) {
                    // 外部 App 起微信主界面并已经弹了框：微信可能正从另一条通道（OpenSDK 的
                    // IPC / Service）被唤起，紧接着就会自己起 WXBizEntryActivity、代理页。
                    // 记下「刚问过」，让那些内层跳走 appbrand-dedup / appbrand-wakeup 静默等待 ——
                    // 否则用户会先被问一次「某应用 → 微信」，紧接着又被问一次「微信（小程序）」。
                    AppBrandWatch.noteAsk();
                }
                return (!rules.logOnly || decisionBlock.action == 0) ? decisionBlock : Decision.allow("logonly:" + decisionBlock.reason, packageName, strHostOf);
            }
            // 带 URI 授权的跳转（分享文件、装 APK、相机→相册）：这是第三方应用
            // 唯一能绕过链式启动限制的口子，所以默认要问。
            // 但如果目标是系统应用、又不在例外名单里，就放行 —— 否则相册、安装器
            // 这类系统内接力每走一步都要点一次确认。
            if (rules.allowSystemApps && appInfo != null && appInfo.system
                    && !rules.systemAppExceptions.contains(packageName)) {
                return Decision.allow("system-app-uri", packageName, strHostOf);
            }
            return askOrFlow("uri-grant", packageName, strHostOf, str);
        } catch (Throwable th) {
            // 这一支原来吞掉异常、静默放行，判定结果变成 reason="error" ——
            // 用户只会看到「这次没问我就跳了」，日志里什么都查不到。
            Fault.note(Fault.DECIDE, "uri-branch", th);
        }
        return Decision.allow("error", packageName, null);
    }

    /**
     * 需要询问时，先看这一跳是不是「用户刚批准过的那条链」上的。
     *
     * 游戏拉 QQ 登录，QQ 内部还要再拉一次自己的授权页/另一个包，回来时又是反方向的一跳；
     * 每一步都弹窗不但烦，而且中间任何一步被我们改道，它的 resultTo 就断了，
     * 上游应用会收到 RESULT_CANCELED（表现就是「返回后提示取消了授权」）。
     * 用户已经对这条链投过票，就不用再问第二次。
     */
    /**
     * 应用黑名单：名单里的应用发起的任何跨应用跳转一律拦掉，连询问都不给。
     *
     * 只拦跨应用 —— 它自己内部的 Activity 跳转在 same-app / same-uid 已经放行，
     * 否则名单里的应用连自己都打不开。返回 null 表示不属于名单。
     */
    private static Decision blacklist(Rules rules, String str, Intent intent, String strTarget) {
        try {
            if (rules == null || str == null || !rules.denyCallerPackages.contains(str)) {
                return null;
            }
            String strHostBlack = hostOf(intent);
            if (Diag.first("bl:" + str)) {
                Diag.log("blacklist: " + str);
            }
            return rules.logOnly
                    ? Decision.allow("logonly:blacklist", strTarget, strHostBlack, activityOf(intent))
                    : Decision.block("caller-blacklist", strTarget, strHostBlack, activityOf(intent));
        } catch (Throwable th) {
            // 黑名单没判成就等于放行一次；至少要让人能在诊断里看见
            Fault.note(Fault.AUX, "blacklist", th);
            return null;
        }
    }

    private static Decision askOrFlow(String str, String str2, String str3, String str4) {
        try {
            int flowDir = Flow.hit(str4, str2);
            if (flowDir != Flow.MISS) {
                return Decision.allow(flowReason(flowDir), str2, str3);
            }
        } catch (Throwable th) {
            Fault.note(Fault.AUX, "flow", th);
        }
        return Decision.ask(str, str2, str3);
    }

    /**
     * Flow 命中的诊断标签。
     *
     * 方向一律由 {@link Flow#hit} 给出，不在这里靠包名猜：同应用时来源和目标同名，
     * 光看两个字符串分不出前向还是后向，那正是上次把 1.2 秒错判成 15 秒的原因。
     */
    private static String flowReason(int i) {
        switch (i) {
            case Flow.BACK:
                return "flow:back";
            case Flow.SAME:
                return "flow:same";
            default:
                return "flow:forward";
        }
    }

    public static String describeExtras(Intent intent) {
        try {
            Bundle extras = intent.getExtras();
            if (extras != null && !extras.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (String str : extras.keySet()) {
                    if (sb.length() > 0) {
                        sb.append(',');
                    }
                    sb.append(str);
                    if (sb.length() > 200) {
                        break;
                    }
                }
                return sb.toString();
            }
        } catch (Throwable unused) {
        }
        return "";
    }

    /**
     * 「用户自己在点」的调用方：桌面、安卓系统（uid 1000 的 android 包）。
     * 这类跳转不写历史记录 —— 一晚上几十条，会把真正的拦截记录全挤掉；
     * 更不能让用户照着自己点出来的记录去建规则。
     */
    public static boolean isShellCaller(String str) {
        if (str == null || str.length() == 0) {
            return false;
        }
        if ("android".equals(str) || "com.android.shell".equals(str) || "com.android.systemui".equals(str)) {
            return true;
        }
        return isLauncher(str, 0);
    }

    /**
     * 常见桌面包名。homePkg() 在 system_server 里并不总是解析得出来（PMS 未就绪、
     * 多桌面并存时解析返回 null），一失败「桌面 → 某应用」就会被当成普通跳转写进历史，
     * 于是记录里全是「系统桌面 → XX」。静态表兜底，不依赖运行时解析。
     */
    private static final String[] LAUNCHER_PKGS = {
            "com.miui.home", "com.android.launcher", "com.android.launcher3",
            "com.android.launcher3u", "com.google.android.apps.nexuslauncher",
            "com.huawei.android.launcher", "com.hihonor.android.launcher",
            "com.oppo.launcher", "com.bbk.launcher2", "com.sec.android.app.launcher"
    };

    /** 包名是不是桌面。静态表命中即返回，不查 PMS。 */
    public static boolean isLauncherPkg(String str) {
        if (str == null) {
            return false;
        }
        for (String str2 : LAUNCHER_PKGS) {
            if (str2.equals(str)) {
                return true;
            }
        }
        return false;
    }

    /** 静态桌面包名表（界面侧过滤历史记录复用，避免只靠 PMS 查询） */
    public static String[] launcherPackages() {
        return LAUNCHER_PKGS;
    }

    /** 测试用：清掉「桌面包名」的缓存，让每个用例都从干净状态开始 */
    public static void resetHomeForTest() {
        homePkg = null;
        homeTryMs = 0L;
    }

    /** 静态表 + 运行时解析，两条路任意一条命中就算桌面 */
    private static boolean isLauncher(String str, int i) {
        if (str == null) {
            return false;
        }
        if (isLauncherPkg(str)) {
            return true;
        }
        String strHome = homePkg(i);
        return strHome != null && strHome.equals(str);
    }

    private static String homePkg(int i) {
        String str = homePkg;
        if (str != null) {
            return str;
        }
        long jCurrentTimeMillis = System.currentTimeMillis();
        // 解析不出桌面（包可见性 / PM 还没起来）时不要每次跳转都重来一遍，
        // 那是一次遍历所有 launcher 的解析，慢得很。
        if (jCurrentTimeMillis - homeTryMs < 300000L) {
            return null;
        }
        homeTryMs = jCurrentTimeMillis;
        try {
            String strResolve = PkgCache.resolve(new Intent("android.intent.action.MAIN").addCategory("android.intent.category.HOME"), i);
            homePkg = strResolve;
            return strResolve;
        } catch (Throwable unused) {
            return null;
        }
    }

    /** 目标 Activity 全类名；隐式 Intent 返回 null */
    public static String activityOf(Intent intent) {
        try {
            ComponentName componentName = intent.getComponent();
            if (componentName != null) {
                return Rules.normalizeAct(componentName.getPackageName(), componentName.getClassName());
            }
        } catch (Throwable unused) {
        }
        return null;
    }

    /** 显式优先，拿不到就交给系统解析一次（结果有缓存），只给「记日志 / 弹窗」这类低频路径用 */
    public static String activityOfResolved(Intent intent) {
        String str = activityOf(intent);
        if (str == null) {
            try {
                str = PkgCache.resolveAct(intent);
            } catch (Throwable unused) {
            }
        }
        return str;
    }

    public static String hostOf(Intent intent) {
        try {
            return HostKey.of(intent.getDataString());
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 这次启动是不是「打开微信小程序」。
     *
     * 实测外部 App 唤起小程序要走三跳，每一跳的调用方都是 com.tencent.mm：
     * <pre>
     *   微信 → LauncherUI                     普通主界面
     *   微信 → .plugin.base.stub.WXBizEntryActivity   dat=weixin://dl/...（小程序协议）
     *   微信 → .plugin.appbrand.*.*ProxyUI      真正的容器代理页
     * </pre>
     * 判 same-app 会把三跳全放掉，所以只能认「内容」：
     * weixin://dl/business 这个协议是微信官方小程序跳转专用的，登录/分享/支付都不带它。
     */
    private static boolean isAppBrandIntent(Intent intent, String str, String str2) {
        try {
            if (intent == null || str == null) {
                return false;
            }
            if (str2 != null && !str2.equals(str)) {
                return false;
            }
            ComponentName component = intent.getComponent();
            if (component != null) {
                String className = component.getClassName();
                if (className != null && className.contains(".plugin.appbrand.")
                        && className.endsWith("ProxyUI")) {
                    return true;
                }
            }
            return isMiniProgramUri(intent.getData());
        } catch (Throwable unused) {
            return false;
        }
    }

    /**
     * 这一次「外部应用 → 微信」到底是不是在唤起小程序。
     *
     * 用来决定要不要在 {@link AppBrandWatch} 里记「发起来源」。桌面启动微信、
     * 分享到微信、微信登录授权，调用方和目标同样是「某应用 → com.tencent.mm」，
     * 但它们跟小程序无关；以前不区分地记下来，于是从桌面点开微信之后十秒内，
     * 微信自己起小程序容器会被当成「外部唤起的中间跳」直接挡掉 —— 用户看到的
     * 就是「没点拦截，小程序却打不开」。
     *
     * 判据与 {@link #isAppBrandIntent} 同源：官方小程序协议、中转页、appbrand 容器/代理页。
     */
    public static boolean looksLikeAppBrandLaunch(Intent intent) {
        try {
            if (intent == null) {
                return false;
            }
            ComponentName component = intent.getComponent();
            String className = component == null ? null : component.getClassName();
            if (className != null) {
                if (className.contains(".plugin.appbrand.")) {
                    return true;
                }
                if (className.equals("com.tencent.mm.plugin.base.stub.WXBizEntryActivity")
                        || className.equals("com.tencent.mm.plugin.base.stub.WXCustomSchemeEntryActivity")) {
                    return true;
                }
            }
            return isMiniProgramUri(intent.getData());
        } catch (Throwable unused) {
            return false;
        }
    }

    /**
     * 广告 SDK 的展示页。
     *
     * 激励视频、插屏、全屏广告这些页面往往就注册在宿主应用自己的包里（穿山甲是
     * {@code com.bytedance.sdk.openadsdk.core.component.reward.activity.TTFullScreenVideoActivity}），
     * 启动时跟普通翻页一样：同一个包、同一个任务、Intent 上不带任何标志。
     * 只看「另开窗口」的标志会把它当成翻页放过去 —— 用户点了广告，弹框还在，
     * 广告页已经盖满屏幕了。
     *
     * 只认各广告 SDK 的包名特征，不去猜「类名里带 ad/reward」：后者误伤面太大，
     * 正常业务页面叫 AdvertisementDetailActivity 的也不少。
     */
    private static final String[] AD_PAGE_MARKS = {
            // ---- 国内：头部媒体与聚合 ----
            "com.bytedance.sdk.openadsdk",   // 穿山甲 / Pangle
            "com.bytedance.sdk.pangle",      // Pangle 独立包
            "com.bytedance.msdk",            // GroMore（穿山甲聚合）
            "com.qq.e.",                     // 广点通 / 优量汇
            "com.tencent.gdt",
            "com.kwad.",                     // 快手
            "com.baidu.mobads",
            "com.sigmob.",                   // Sigmob
            "com.anythink",                  // TopOn 聚合
            "com.tradplusad",                // TradPlus 聚合
            "com.mbridge.",                  // Mintegral
            "com.mintegral.",
            "com.huawei.hms.ads",            // 华为 Ads
            "com.huawei.openalliance.ad",
            "com.opos.mobad",                // OPPO 广告联盟
            "com.vivo.mobilead",             // vivo 广告
            "com.xiaomi.ad",                 // 小米 MiAd
            "com.taobao.munion",             // 阿里妈妈
            // ---- 海外 ----
            "com.applovin.",
            "com.unity3d.services.ads",
            "com.unity3d.ads",
            "com.google.android.gms.ads",    // AdMob
            "com.facebook.ads",
            "com.ironsource.",
            "com.vungle.",
            "com.chartboost.",
            "com.inmobi.",
            "com.tapjoy.",
            "com.adcolony.",
            "com.startapp.",
            "com.mopub.",
            "com.pangle.",
            "com.yandex.mobile.ads",
            "com.amazon.device.ads",
            "com.smaato.",
            "com.fyber.",
            "com.ogury.",
            "com.criteo.",
            "com.pubmatic.",
            "com.liftoff.",
            "com.digitalturbine."
    };

    static boolean isAdActivity(String className) {
        if (className == null || className.length() == 0) {
            return false;
        }
        String str = className.toLowerCase();
        for (String mark : AD_PAGE_MARKS) {
            if (str.contains(mark)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 这次启动会不会「另起一个窗口」。
     *
     * 只看标志位，不看页面：应用内部的普通翻页（startActivity 到自己的下一个页面）不带
     * 任何一组标志，落在同一个任务、同一个窗口里往前推；而另开任务 / 另建文档 / 清空任务
     * 再启动，系统必须给它一个新的任务或新的窗口 —— 全屏广告、浮层页、小程序容器、
     * 「在浏览器里打开」都是这么起来的。
     *
     * 纯整数判据，方便在 JVM 单测里跑（Intent 在本地跑不了）。
     */
    static boolean isExtraWindow(int flags) {
        // NEW_TASK 0x10000000 | MULTIPLE_TASK 0x08000000 | NEW_DOCUMENT 0x00080000 | CLEAR_TASK 0x00008000
        return (flags & (0x10000000 | 0x08000000 | 0x00080000 | 0x00008000)) != 0;
    }

    /** 微信主界面。外部唤起小程序的第二跳就是它 */
    public static boolean isWechatLauncher(Intent intent) {
        try {
            ComponentName component = intent == null ? null : intent.getComponent();
            String className = component == null ? null : component.getClassName();
            return className != null && className.equals("com.tencent.mm.ui.LauncherUI");
        } catch (Throwable unused) {
            return false;
        }
    }

    /**
     * 小程序容器页（AppBrandUI00 / AppBrandUI01 / AppBrandUI1 …）。
     *
     * 外部指令进来后，微信不一定先走 ProxyUI：如果小程序容器已经在后台，它会直接
     * 起一个 AppBrandUI* 把界面显示出来。这一跳调用方仍是 com.tencent.mm，
     * 只看 same-app 会整段放掉，用户那边的观感就是「弹了确认框，同时小程序已打开」。
     */
    private static boolean isAppBrandContainer(Intent intent) {
        try {
            ComponentName component = intent == null ? null : intent.getComponent();
            String className = component == null ? null : component.getClassName();
            return className != null
                    && className.contains("plugin.appbrand.ui.AppBrandUI");
        } catch (Throwable unused) {
            return false;
        }
    }

    /**
     * 微信的中转页（com.tencent.mm.plugin.base.stub.WXBizEntryActivity）。
     *
     * 外部 app 用 weixin:// 协议拉小程序时，这一跳本身不带 data（参数在 extras 里），
     * 所以识别不了内容，只能认类名。它一旦起来就会把微信的任务整个提到前台，
     * 用户看到的就是「先闪一下微信，再弹我们的框」。
     */
    public static boolean isWechatBizEntry(Intent intent) {
        try {
            ComponentName component = intent == null ? null : intent.getComponent();
            String className = component == null ? null : component.getClassName();
            return className != null
                    && className.contains("plugin.base.stub.")
                    && className.endsWith("BizEntryActivity");
        } catch (Throwable unused) {
            return false;
        }
    }

    /**
     * 微信小程序专用的 weixin:// 链接。
     *
     * <ul>
     *   <li>{@code weixin://dl/business/...}：H5 唤起小程序的经典（官方最早）协议；</li>
     *   <li>{@code weixin://dl/jumpWxa/?appid=...&path=...}：微信 OpenSDK / 新版跳转用的
     *       「跳到小程序」协议。中国银行这类 App 唤起小程序走的就是它 —— 以前只认 business，
     *       这一跳落到 WXBizEntryActivity 后被当成普通「微信内部翻页」放行了。</li>
     * </ul>
     */
    private static boolean isMiniProgramUri(android.net.Uri uri) {
        try {
            if (uri == null) {
                return false;
            }
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (!"weixin".equalsIgnoreCase(scheme) || !"dl".equalsIgnoreCase(host)) {
                return false;
            }
            String path = uri.getPath();
            if (path == null) {
                return false;
            }
            String lower = path.toLowerCase();
            return lower.indexOf("business") >= 0 || lower.indexOf("jumpwxa") >= 0;
        } catch (Throwable unused) {
            return false;
        }
    }

    private static void rememberPay(String str, String str2, long j) {
        try {
            Map<String, Long> map = PAY_JUMPS;
            if (map.size() > 64) {
                map.clear();
            }
            map.put(str + "|" + str2, Long.valueOf(j));
        } catch (Throwable unused) {
        }
    }
}
