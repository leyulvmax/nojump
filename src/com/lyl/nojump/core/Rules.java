package com.lyl.nojump.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/* JADX INFO: loaded from: classes.dex */
public class Rules {
    public boolean enabled = true;
    public boolean logOnly = false;
    public boolean allowSameApp = true;
    public boolean allowSystemApps = true;
    public boolean allowPayment = true;
    public boolean keepLog = true;
    /**
     * 是否把 Intent 的 extras 键名也记进日志。
     *
     * 默认关：取 extras 会触发 Bundle.unparcel，微信分享那种带着缩略图 byte[]
     * 的 Intent 一次要反序列化几百 KB，而这一步是在 ActivityStarter 的
     * binder 线程上同步做的 —— 表现就是「偶尔卡一下才出确认框」。
     * 需要排查具体参数时再打开。
     */
    public boolean logExtras = false;
    /**
     * 移除澎湃/米UI 自己的「链式启动确认」（「XXX 想要打开 XXX」那个系统弹窗）。
     *
     * 做法是在 system_server 里把 {@code com.miui.server.WakePathChecker} 的两个判定
     * 直接返回 true（与 HyperCeiler 的 BypassWakePathChecker 一致），于是系统不再插手，
     * 每次跨应用跳转只由本模块问一次，不会再出现「我们的卡片点完、又弹一个系统框」。
     *
     * 只在 {@link #enabled} 打开时生效：模块自己关掉/熔断时必须把这道系统保护还回去。
     */
    public boolean bypassWakepath = true;
    /**
     * 跳转诊断模式：把 Hook 捕获、解析、过滤、决策、重放各阶段写成可解析的事件。
     *
     * 与 keepLog 完全正交 —— 它不受「记录拦截日志」影响，也不往 history 里塞东西。
     *
     * 恒开（1.8.7 起无开关）：绝大多数反馈都是「拦不住」，而这类问题的答案往往就在
     * 「被哪个条件过滤掉了」这一行里。留个开关让用户关掉，等于让现场证据随手消失，
     * 等反馈上来时只能让对方再复现一次。
     * 代价可控 —— 走有界队列异步落盘（1MB 滚动、最多 2MB），空闲时写线程完全挂起，
     * 热路径只剩一次 volatile 读；配置里的 diag 字段仅为兼容旧版本读写，不参与判定。
     */
    public boolean diag = true;
    /**
     * 微信小程序唤起确认。
     *
     * 外部 App 把「打开某小程序」的指令交给微信时，微信会在自己进程里起
     * {@code .plugin.appbrand.ipc.AppBrandProcessProxyUI} 这个透明代理页，再由此拉起 AppBrandUI。
     * 微信内部自己点小程序（聊天卡片、发现、扫一扫）**不经过**这个代理页，所以它是外部唤起的确切标志。
     *
     * 关掉等于允许「点一个广告就直接进小程序」。
     */
    public boolean askAppBrand = true;
    /**
     * 增强模式：认不出广告特征的「额外窗口」也问。
     *
     * 广告 SDK 的展示页（穿山甲激励视频这类）默认就会拦，靠 {@code Engine.isAdActivity}
     * 按 SDK 包名认，不需要这个开关。但便宜的自研广告、渠道定制页、插件化加载的页面
     * 类名里不带任何 SDK 特征，认不出来 —— 它们往往就是「在自己的栈上另起一个窗口盖上来」。
     *
     * 打开后补这一档：同包启动且带新任务语义时也问一句
     * （{@code NEW_TASK / MULTIPLE_TASK / NEW_DOCUMENT / CLEAR_TASK}）。这些标志意味着
     * 会另开一个任务或另建一个文档窗口，也就是最近任务里多出一张卡片，而不是在当前页面上
     * 往前翻一页。已经认出是广告页的不会再走这一档。
     *
     * 代价：应用里凡是从 Service、通知、WebView 用 NEW_TASK 起页面的地方都会问一次，
     * 所以默认关。
     */
    public boolean enhance = false;
    /**
     * 全部询问：把「默认放行」的跳转也全改成询问，用来快速写规则。
     *
     * 与 {@link #enhance} 不是一回事。增强模式只在「应用自己另起一个窗口」时补问，
     * 跨应用那一套默认策略（系统应用放行、目标白名单、同应用翻页……）一个字都不动。
     * 这个模式反过来：**只覆盖默认策略**，凡是本来要静默放行的，都停下来问一句 ——
     * 包括同应用内部的普通翻页、目标是系统应用、目标在白名单里、来源在白名单里。
     *
     * 定位是「临时工具」而不是「日常模式」：开着的时候应用里几乎每点一下都会弹框，
     * 顺着弹框点进去、在弹层里存成规则，攒完就关。默认关。
     *
     * 仍然不动的几类（问了等于卡死或断链，见 Engine.askAllUpgrade 的注释）：
     * <ul>
     *   <li>用户自己存的显式规则（页面级 / 包级 / 同应用）与黑名单 —— 他们比模式更具体；</li>
     *   <li>桌面 → 应用、应用 → 桌面（否则每次开应用都要点一下）；</li>
     *   <li>系统选择器、分享面板（这两处是用户自己在挑，改道会把链掐断）；</li>
     *   <li>用户刚点过「允许」的那一跳及其重放、回程（否则自己问自己，无限循环）；</li>
     *   <li>支付往返（钱的事不打断，链路断了会回「已取消」）。</li>
     * </ul>
     */
    public boolean askAll = false;
    public int wxPayCmd = 5;
    public String wxPkg = "com.tencent.mm";
    public String aliPkg = "com.eg.android.AlipayGphone";
    public int payBackTtlSec = 300;
    public final List<String> systemAppExceptions = new ArrayList();
    public final List<String> allowCallerPackages = new ArrayList();
    public final List<String> allowTargetPackages = new ArrayList();
    /** 黑名单：这些应用发起的任何跨应用跳转一律拦掉，连询问都不给 */
    public final List<String> denyCallerPackages = new ArrayList();
    public final List<Rule> rules = new ArrayList();

    /**
     * 被整组停用的导入组名。停用只是判定时跳过，规则本身还在，
     * 所以随时能重新打开，不用重新导入一遍。
     */
    public final List<String> disabledGroups = new ArrayList();

    public static class Rule {
        public boolean allow;
        public String dst;
        public String host;
        public String src;
        /** 目标 Activity：全类名 / "*.XxxActivity" / "XxxActivity" / "*"（整个应用） */
        public String act;
        /**
         * 规则来路。空串 = 本机自己建的「自定义」；
         * 其余是导入时给的组名（默认取文件名），同一批导入共用，
         * 整组可以一键停用，不用逐条删。
         */
        public String group = "";

        public Rule() {
            this.src = "*";
            this.dst = "*";
            this.host = "*";
            this.act = "*";
            this.allow = true;
        }

        public Rule(String str, String str2, String str3, boolean z) {
            this(str, str2, str3, "*", z);
        }

        public Rule(String str, String str2, String str3, String str4, boolean z) {
            this.src = str;
            this.dst = str2;
            this.host = str3;
            this.act = (str4 == null || str4.isEmpty()) ? "*" : str4;
            this.allow = z;
        }

        private static boolean eq(String str, String str2) {
            if ("*".equals(str)) {
                return true;
            }
            return str != null && str.equals(str2);
        }

        private static boolean eqHost(String str, String str2) {
            if ("*".equals(str)) {
                return true;
            }
            if (str == null) {
                return str2 == null;
            }
            if (str2 == null) {
                return false;
            }
            // 快路径：绝大多数规则和链接写法完全一致，不走下面的规范化
            if (str2.equals(str) || str2.endsWith("." + str)) {
                return true;
            }
            // 域名不区分大小写，末尾的点等价（"Example.COM." 与 "example.com" 是同一台）。
            // 只在快路径不相等时才算，热路径不受影响。
            String a = canonHost(str);
            if (a.isEmpty()) {
                return false;
            }
            String b = canonHost(str2);
            return b.equals(a) || b.endsWith("." + a);
        }

        /** 域名规范化：去掉末尾的点、转小写 */
        private static String canonHost(String str) {
            int end = str.length();
            while (end > 0 && str.charAt(end - 1) == '.') {
                end--;
            }
            String trimmed = end == str.length() ? str : str.substring(0, end);
            return trimmed.toLowerCase(java.util.Locale.US);
        }

        /** 这条规则是不是针对具体页面（而不是整个应用） */
        public boolean isActRule() {
            return this.act != null && !"*".equals(this.act);
        }

        public String key() {
            return this.src + "|" + this.dst + "|" + this.host + "|" + this.act + "|" + this.allow;
        }

        public boolean matches(String str, String str2, String str3) {
            return eq(this.src, str) && eq(this.dst, str2) && eqHost(this.host, str3);
        }
    }

    private static JSONArray arr(List<String> list) {
        JSONArray jSONArray = new JSONArray();
        Iterator<String> it = list.iterator();
        while (it.hasNext()) {
            jSONArray.put(it.next());
        }
        return jSONArray;
    }

    /** 这份配置的身份：老版本（<4）读到后会自动补齐下面的系统应用例外 */
    public static final int VERSION = 8;

    /**
     * 把 Intent 里的 className 补成全类名。
     * 调用方常写 ".ui.LauncherUI" 或 "ui.LauncherUI"，直接拿去比会永远不匹配。
     */
    public static String normalizeAct(String str, String str2) {
        if (str2 == null || str2.isEmpty()) {
            return null;
        }
        if (str == null || str.isEmpty()) {
            return str2;
        }
        if (str2.startsWith(".")) {
            return str + str2;
        }
        if (str2.indexOf('.') < 0) {
            return str + "." + str2;
        }
        return str2;
    }

    /**
     * Activity 匹配：
     * "*"            整个应用
     * 全类名          精确
     * "*.WXEntryActivity" / "com.tencent.mm.*"  前缀/后缀通配
     * "WXEntryActivity" 只写短名，按末段比
     */
    /**
     * 微信小程序的「代理页 / 容器页」都归成同一类页面。
     *
     * 外部唤起小程序时，微信会在两条通道里二选一：冷启动走 launching.AppBrandLaunchProxyUI，
     * 已经有进程时走 ipc.AppBrandProcessProxyUI，容器又是 ui.AppBrandUI00/01。它们的类名不同、
     * 意义完全一样（都是「打开某个小程序」）。以前页面级规则按全类名精确匹配，用户点「仅相同
     * 目标页面」保存，下一次微信换了条通道就又不命中 —— 表现为「得拒绝两次才不再问」。
     */
    private static final String WX_APPBRAND_PREFIX = "com.tencent.mm.plugin.appbrand.";

    /**
     * 「小程序」这一类页面在规则里的统一键。
     *
     * 外部唤起小程序时微信会连起几跳（主界面 → 中转页 → 代理页 → 容器页），对用户都是
     * 同一件事。规则一律按这个键存与查，一次保存覆盖整条链路；否则用户在弹框里选
     * 「仅相同目标页面」，只能拦住当时那一个落点，微信换条路就又问一遍。
     */
    public static final String WX_APPBRAND_ANY = WX_APPBRAND_PREFIX + "*";

    /**
     * 「打开小程序」的中转页。
     *
     * 外部应用发 {@code weixin://dl/business/...} 进来，微信第一跳并不一定落在 appbrand
     * 的代理页上，实测常常先落到这两个 stub 页面（具体落哪个跟微信进程状态有关）。
     * 它们和小程序代理页是同一件事，用户视角就是「打开小程序」，所以一起折进
     * {@link #WX_APPBRAND_PREFIX} 通配 —— 否则按「仅相同目标页面」保存的规则只认其中
     * 一个，微信换了落点就又问一次，等于又要拒绝两次。
     *
     * 只列这两个具体类，不折整个 plugin.base.stub：那个包里还有登录、分享、支付的回跳页。
     */
    private static final String[] WX_MINI_ENTRY = {
            "com.tencent.mm.plugin.base.stub.WXBizEntryActivity",
            "com.tencent.mm.plugin.base.stub.WXCustomSchemeEntryActivity",
    };

    /**
     * v8 迁移：小程序页面级规则并成一条。
     *
     * 1.8.7 之前按全类名精确匹配，同一个诉求会存出两条（LaunchProxyUI / ProcessProxyUI），
     * 用户得「拒绝两次」才不再被问。这里折成 com.tencent.mm.plugin.appbrand.*，
     * 同一 src / dst / host / 方向只留一条。
     */
    public static void collapseAppBrandRules(List<Rule> list) {
        HashMap<String, Rule> map = new HashMap<String, Rule>();
        ArrayList<Rule> out = new ArrayList<Rule>();
        for (Rule rule : list) {
            String strCanon = canonicalAct(rule.act);
            if (strCanon == null || strCanon.equals(rule.act)) {
                out.add(rule);
                continue;
            }
            rule.act = strCanon;
            if (map.containsKey(rule.key())) {
                continue;
            }
            map.put(rule.key(), rule);
            out.add(rule);
        }
        list.clear();
        list.addAll(out);
    }

    /**
     * 把「打开小程序」这一件事涉及的页面折成一个通配 act，其它页面原样返回。
     *
     * 折进去的有：appbrand 的代理页 / 容器页，以及外部唤起时先落的那两个 stub 中转页。
     * 这样「仅相同目标页面」存出来的一条规则，微信无论从哪个入口、哪条通道进来都命中，
     * 同时不会波及微信的登录、分享、支付页面 —— 它们不在这个前缀里。
     */
    public static String canonicalAct(String str) {
        if (str == null) {
            return null;
        }
        if (str.startsWith(WX_APPBRAND_PREFIX)) {
            return WX_APPBRAND_ANY;
        }
        if (isWechatMiniEntry(str)) {
            return WX_APPBRAND_ANY;
        }
        return str;
    }

    /** 这个页面是不是「打开小程序」那一类（页面级规则会被折成一条通配） */
    public static boolean isMiniProgramAct(String str) {
        String strCanon = canonicalAct(str);
        return strCanon != null && strCanon.startsWith(WX_APPBRAND_PREFIX);
    }

    /** 是不是外部唤起小程序时先落的那个中转页（见 {@link #WX_MINI_ENTRY}） */
    public static boolean isWechatMiniEntry(String str) {
        if (str == null) {
            return false;
        }
        for (int i = 0; i < WX_MINI_ENTRY.length; i++) {
            if (WX_MINI_ENTRY[i].equals(str)) {
                return true;
            }
        }
        return false;
    }

    public static boolean actMatches(String str, String str2) {
        if (str == null || str.isEmpty() || "*".equals(str)) {
            return true;
        }
        if (str2 == null) {
            return false;
        }
        if (str.equals(str2)) {
            return true;
        }
        if (str.charAt(0) == '*') {
            return str2.endsWith(str.substring(1));
        }
        if (str.charAt(str.length() - 1) == '*') {
            return str2.startsWith(str.substring(0, str.length() - 1));
        }
        if (str.indexOf('.') < 0) {
            int iLastIndexOf = str2.lastIndexOf('.');
            return str.equals(iLastIndexOf >= 0 ? str2.substring(iLastIndexOf + 1) : str2);
        }
        return false;
    }

    /** 全类名的末段，给界面显示用 */
    public static String shortAct(String str) {
        if (str == null || str.isEmpty()) {
            return "";
        }
        if ("*".equals(str)) {
            return "整个应用";
        }
        if (WX_APPBRAND_ANY.equals(str) || isWechatMiniEntry(str)) {
            return "微信（小程序）";
        }
        int iLastIndexOf = str.lastIndexOf('.');
        return iLastIndexOf >= 0 ? str.substring(iLastIndexOf + 1) : str;
    }

    /**
     * 全类名的末段，不带别名 —— 给「目标 Activity:」那一行用。
     *
     * {@link #shortAct} 会把小程序那一类页面显示成「微信（小程序）」，放在应用名下面还挺清楚，
     * 但放在「目标 Activity:」后面就变成「目标 Activity: 微信（小程序）」，等于没说。
     */
    public static String actClassName(String str) {
        if (str == null || str.isEmpty()) {
            return "";
        }
        if ("*".equals(str) || str.endsWith("*")) {
            return isMiniProgramAct(str) ? "小程序页面" : "*";
        }
        int iLastIndexOf = str.lastIndexOf('.');
        return iLastIndexOf >= 0 ? str.substring(iLastIndexOf + 1) : str;
    }

    /**
     * 主流应用商店的包名。
     *
     * 它们全都是系统应用（priv-app 或 system/app），所以只要开着「系统应用自动放行」，
     * 从任何应用里点广告跳商店都会被静默放过，连记录都没有。这也是「谷歌广告点了
     * 直接进 Play 商店，拦不住」的根本原因 —— 不是判据写错了，是这个分支根本没执行。
     */
    private static final String[] STORE_PKGS = {
            "com.android.vending",              // Google Play
            "com.huawei.appmarket",             // 华为应用市场
            "com.hihonor.appmarket",            // 荣耀
            "com.bbk.appstore",                 // vivo
            "com.heytap.market",                // OPPO / 一加 / realme
            "com.oppo.market",                  // OPPO 旧包名
            "com.sec.android.app.samsungapps",  // 三星
            "com.tencent.android.qqdownloader", // 应用宝
            "com.qihoo.appstore",               // 360
            "com.baidu.appsearch",              // 百度
            "com.meizu.mstore",                 // 魅族
            "com.xiaomi.market",                // 小米
    };

    /** 把商店补进例外名单，已有的不重复加（defaults 与老配置迁移共用） */
    private static void addStoreExceptions(List<String> list) {
        for (String str : STORE_PKGS) {
            if (!list.contains(str)) {
                list.add(str);
            }
        }
    }

    public static Rules defaults() {
        Rules rules = new Rules();
        // 应用商店一律不享受「系统应用自动放行」。它们几乎全是 priv-app，正常判定里会被
        // 当成系统应用直接放过 —— 而「应用内点广告跳商店」恰恰是最常见的一种跳转，
        // 之前只单独排除了小米商店，结果是 V2VPN、浏览器、各种小游戏里点广告，
        // Play 商店一声不响就起来了。这里一次把主流商店全部列进来。
        addStoreExceptions(rules.systemAppExceptions);
        // 小米「智能服务」：第三方应用通过 msa://deeplink 让它代拉起目标应用，
        // callingUid 是它自己（系统签名），不列进来就会被「系统应用放行」整条跳过。
        rules.systemAppExceptions.add("com.miui.systemAdSolution");
        rules.allowCallerPackages.add("com.android.intentresolver");
        rules.allowCallerPackages.add("com.coloros.smartsidebar");
        rules.allowCallerPackages.add("com.oplus.smartsidebar");
        rules.allowTargetPackages.add("android");
        rules.allowTargetPackages.add("com.android.systemui");
        rules.allowTargetPackages.add("com.android.settings");
        rules.allowTargetPackages.add("com.android.permissioncontroller");
        rules.allowTargetPackages.add("com.google.android.permissioncontroller");
        rules.allowTargetPackages.add("com.android.packageinstaller");
        rules.allowTargetPackages.add("com.google.android.packageinstaller");
        rules.allowTargetPackages.add("com.android.incallui");
        rules.allowTargetPackages.add("com.android.dialer");
        return rules;
    }

    public static Rules fromJson(String str) {
        Rules rulesDefaults = defaults();
        try {
            JSONObject jSONObject = new JSONObject(str);
            int iOptInt = jSONObject.optInt("version", 1);
            rulesDefaults.enabled = jSONObject.optBoolean("enabled", true);
            rulesDefaults.logOnly = jSONObject.optBoolean("logOnly", false);
            rulesDefaults.allowSameApp = jSONObject.optBoolean("allowSameApp", true);
            rulesDefaults.allowSystemApps = jSONObject.optBoolean("allowSystemApps", true);
            rulesDefaults.allowPayment = jSONObject.optBoolean("allowPayment", true);
            rulesDefaults.keepLog = jSONObject.optBoolean("keepLog", true);
            rulesDefaults.logExtras = jSONObject.optBoolean("logExtras", false);
            rulesDefaults.bypassWakepath = jSONObject.optBoolean("bypassWakepath", true);
            // 诊断模式恒开：1.8.7 起去掉开关，老配置里的 "diag":false 一律忽略。
            // 用户误关过一次，之后就再也拿不到「哪条规则把人拦了」的现场。
            rulesDefaults.diag = true;
            rulesDefaults.askAppBrand = jSONObject.optBoolean("askAppBrand", true);
            rulesDefaults.enhance = jSONObject.optBoolean("enhance", false);
            rulesDefaults.askAll = jSONObject.optBoolean("askAll", false);
            rulesDefaults.wxPayCmd = jSONObject.optInt("wxPayCmd", 5);
            rulesDefaults.wxPkg = jSONObject.optString("wxPkg", "com.tencent.mm");
            rulesDefaults.aliPkg = jSONObject.optString("aliPkg", "com.eg.android.AlipayGphone");
            // 0 会把「支付回程」窗口直接关死（老配置里残留过 0），退回默认 5 分钟
            int payTtl = jSONObject.optInt("payBackTtlSec", 300);
            rulesDefaults.payBackTtlSec = payTtl > 0 ? payTtl : 300;
            if (jSONObject.has("systemAppExceptions")) {
                rulesDefaults.systemAppExceptions.clear();
                rulesDefaults.systemAppExceptions.addAll(list(jSONObject.optJSONArray("systemAppExceptions")));
            }
            if (jSONObject.has("allowCallerPackages")) {
                rulesDefaults.allowCallerPackages.clear();
                rulesDefaults.allowCallerPackages.addAll(list(jSONObject.optJSONArray("allowCallerPackages")));
            }
            if (jSONObject.has("allowTargetPackages")) {
                rulesDefaults.allowTargetPackages.clear();
                rulesDefaults.allowTargetPackages.addAll(list(jSONObject.optJSONArray("allowTargetPackages")));
            }
            if (jSONObject.has("denyCallerPackages")) {
                rulesDefaults.denyCallerPackages.clear();
                rulesDefaults.denyCallerPackages.addAll(list(jSONObject.optJSONArray("denyCallerPackages")));
            }
            if (jSONObject.has("disabledGroups")) {
                rulesDefaults.disabledGroups.clear();
                rulesDefaults.disabledGroups.addAll(list(jSONObject.optJSONArray("disabledGroups")));
            }
            if (iOptInt < 2 && !rulesDefaults.allowCallerPackages.contains("com.android.intentresolver")) {
                rulesDefaults.allowCallerPackages.add("com.android.intentresolver");
            }
            if (!rulesDefaults.allowCallerPackages.contains("com.android.intentresolver")) {
                rulesDefaults.allowCallerPackages.add("com.android.intentresolver");
            }
            if (iOptInt < 3) {
                if (!rulesDefaults.allowCallerPackages.contains("com.coloros.smartsidebar")) {
                    rulesDefaults.allowCallerPackages.add("com.coloros.smartsidebar");
                }
                if (!rulesDefaults.allowCallerPackages.contains("com.oplus.smartsidebar")) {
                    rulesDefaults.allowCallerPackages.add("com.oplus.smartsidebar");
                }
            }
            // v4 迁移：把「智能服务」「应用商店」补进系统应用例外。
            // 老配置里 systemAppExceptions 是整体覆盖的，不补这两个的话，
            // 智能服务代拉起的跳转会被当成系统应用直接放行，等于没拦。
            // v7：商店从「只有小米」扩到全套主流商店 —— 已经升到 1.8.6 的用户配置里
            // 只有小米那一条，不补的话 Play 商店照样静默放行。
            if (iOptInt < VERSION) {
                addStoreExceptions(rulesDefaults.systemAppExceptions);
                if (!rulesDefaults.systemAppExceptions.contains("com.miui.systemAdSolution")) {
                    rulesDefaults.systemAppExceptions.add("com.miui.systemAdSolution");
                }
            }
            JSONArray jSONArrayOptJSONArray = jSONObject.optJSONArray("rules");
            if (jSONArrayOptJSONArray != null) {
                rulesDefaults.rules.clear();
                for (int i = 0; i < jSONArrayOptJSONArray.length(); i++) {
                    JSONObject jSONObjectOptJSONObject = jSONArrayOptJSONArray.optJSONObject(i);
                    if (jSONObjectOptJSONObject != null) {
                        Rule rule = new Rule(jSONObjectOptJSONObject.optString("src", "*"), jSONObjectOptJSONObject.optString("dst", "*"), jSONObjectOptJSONObject.optString("host", "*"), jSONObjectOptJSONObject.optString("act", "*"), jSONObjectOptJSONObject.optBoolean("allow", true));
                        rule.group = jSONObjectOptJSONObject.optString("group", "");
                        rulesDefaults.rules.add(rule);
                    }
                }
            }
            // v8：小程序页面的重复规则合并（见 collapseAppBrandRules）
            if (iOptInt < 8) {
                collapseAppBrandRules(rulesDefaults.rules);
            }
        } catch (Exception unused) {
        }
        return rulesDefaults;
    }

    private static List<String> list(JSONArray jSONArray) {
        ArrayList arrayList = new ArrayList();
        if (jSONArray != null) {
            for (int i = 0; i < jSONArray.length(); i++) {
                String strOptString = jSONArray.optString(i, null);
                if (strOptString != null && !strOptString.isEmpty()) {
                    arrayList.add(strOptString);
                }
            }
        }
        return arrayList;
    }

    /** 这条规则所在的分组是否在生效。自定义（空串）永远是启用的 */
    public boolean groupEnabled(String str) {
        return str == null || str.isEmpty() || !this.disabledGroups.contains(str);
    }

    /** 这个组名有没有人用：改名时要拦住重名，不然两组规则会混在一起、开关也分不清 */
    public boolean hasGroup(String str) {
        if (str == null || str.isEmpty()) {
            return false;
        }
        for (Rule rule : this.rules) {
            if (str.equals(rule.group)) {
                return true;
            }
        }
        return this.disabledGroups.contains(str);
    }

    /** 有没有页面级规则：没有就不必花一次包解析去查目标 Activity */
    public boolean hasActRules() {
        for (Rule rule : this.rules) {
            if (rule.isActRule() && groupEnabled(rule.group)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 包级规则：只匹配不带 Activity 维度的规则。
     * 带 act 的规则由 findActRule 处理，否则「拦微信某个页面」会顺带把这个包全拦了。
     */
    public String findRule(String str, String str2, String str3) {
        for (Rule rule : this.rules) {
            if (rule.isActRule() || !groupEnabled(rule.group)) {
                continue;
            }
            if (rule.matches(str, str2, str3)) {
                return rule.allow ? "rule:allow" : "rule:block";
            }
        }
        return null;
    }

    /**
     * Activity 级规则：只匹配带 act 的规则。
     * 全类名精确规则优先于通配规则，避免 "*.WebViewUI" 把明确放行的某个页面吃掉。
     */
    public String findActRule(String str, String str2, String str3, String str4) {
        if (str3 == null || str3.isEmpty()) {
            return null;
        }
        String strNow = canonicalAct(str3);
        String strWild = null;
        for (Rule rule : this.rules) {
            if (!rule.isActRule() || !groupEnabled(rule.group)) {
                continue;
            }
            if (!Rule.eq(rule.src, str) || !Rule.eq(rule.dst, str2) || !Rule.eqHost(rule.host, str4)
                    || !actMatches(canonicalAct(rule.act), strNow)) {
                continue;
            }
            String strDecision = rule.allow ? "rule:allow" : "rule:block";
            // 「具体」= 全类名精确，或者小程序那种被折成一类的通配；这两类都先命中先返回
            if (rule.act.indexOf('*') < 0 || rule.act.startsWith(WX_APPBRAND_PREFIX)) {
                return strDecision;
            }
            if (strWild == null) {
                strWild = strDecision;
            }
        }
        return strWild;
    }

    /**
     * 这个应用有没有存过「自己 → 自己」的规则。
     *
     * 同包启动是最高频的一条路径（应用内每点进一个页面都算），解析目标类名要查一次 PMS。
     * 先花一次纯内存遍历确认「根本没有这类规则」，没有就完全跳过解析，
     * 让常规翻页不为这个功能付出任何代价。
     */
    public boolean hasInnerRule(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        for (Rule rule : this.rules) {
            if (groupEnabled(rule.group) && pkg.equals(rule.src) && pkg.equals(rule.dst)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 「应用在自己内部另起一个窗口」用的规则查询（增强模式）。
     *
     * 和普通查询的区别只有一条：来源和目标都必须**精确**是发起应用自己。
     * 普通查询里 {@code *} 是通配，于是一条「整包拦掉某某应用」的粗规则会连带把这个
     * 应用的每一次内部启动都拦下来 —— 用户只是想拦住它往外跳，结果应用点哪都没反应。
     * 这里把通配挡在外面：只有明确写成「A → A」的规则才参与判定。
     *
     * @return "rule:allow" / "rule:block" / null
     */
    public String findInnerRule(String pkg, String act, String host) {
        if (pkg == null || pkg.isEmpty()) {
            return null;
        }
        String strAct = canonicalAct(act);
        String strWild = null;
        for (Rule rule : this.rules) {
            if (!groupEnabled(rule.group)) {
                continue;
            }
            // 必须是「自己 → 自己」且两个包名都写实
            if (!pkg.equals(rule.src) || !pkg.equals(rule.dst) || !Rule.eqHost(rule.host, host)) {
                continue;
            }
            String strDecision = rule.allow ? "rule:allow" : "rule:block";
            if (rule.isActRule()) {
                if (strAct == null || !actMatches(canonicalAct(rule.act), strAct)) {
                    continue;
                }
                // 具体页面（全类名 / 小程序那一类通配）先命中先返回
                if (rule.act.indexOf('*') < 0 || rule.act.startsWith(WX_APPBRAND_PREFIX)) {
                    return strDecision;
                }
            }
            if (strWild == null) {
                strWild = strDecision;
            }
        }
        return strWild;
    }

    public String toJson() {
        try {
            JSONObject jSONObject = new JSONObject();
            jSONObject.put("version", VERSION);
            jSONObject.put("enabled", this.enabled);
            jSONObject.put("logOnly", this.logOnly);
            jSONObject.put("allowSameApp", this.allowSameApp);
            jSONObject.put("allowSystemApps", this.allowSystemApps);
            jSONObject.put("allowPayment", this.allowPayment);
            jSONObject.put("keepLog", this.keepLog);
            jSONObject.put("logExtras", this.logExtras);
            jSONObject.put("bypassWakepath", this.bypassWakepath);
            jSONObject.put("diag", this.diag);
            jSONObject.put("askAppBrand", this.askAppBrand);
            jSONObject.put("enhance", this.enhance);
            jSONObject.put("askAll", this.askAll);
            jSONObject.put("wxPayCmd", this.wxPayCmd);
            jSONObject.put("wxPkg", this.wxPkg);
            jSONObject.put("aliPkg", this.aliPkg);
            jSONObject.put("payBackTtlSec", this.payBackTtlSec);
            jSONObject.put("systemAppExceptions", arr(this.systemAppExceptions));
            jSONObject.put("allowCallerPackages", arr(this.allowCallerPackages));
            jSONObject.put("allowTargetPackages", arr(this.allowTargetPackages));
            jSONObject.put("denyCallerPackages", arr(this.denyCallerPackages));
            jSONObject.put("disabledGroups", arr(this.disabledGroups));
            JSONArray jSONArray = new JSONArray();
            for (Rule rule : this.rules) {
                JSONObject jSONObject2 = new JSONObject();
                jSONObject2.put("src", rule.src);
                jSONObject2.put("dst", rule.dst);
                jSONObject2.put("host", rule.host);
                jSONObject2.put("act", rule.act);
                jSONObject2.put("allow", rule.allow);
                if (rule.group != null && !rule.group.isEmpty()) {
                    jSONObject2.put("group", rule.group);
                }
                jSONArray.put(jSONObject2);
            }
            jSONObject.put("rules", jSONArray);
            return jSONObject.toString(2);
        } catch (Exception unused) {
            return "{}";
        }
    }
}
