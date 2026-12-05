package com.lyl.nojump.core;

import java.util.ArrayList;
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
     * 默认关：关着时热路径只有一次 volatile 读，不构造对象。
     */
    public boolean diag = false;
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
            return str2 != null && (str2.equals(str) || str2.endsWith(new StringBuilder(".").append(str).toString()));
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
    public static final int VERSION = 6;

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
        int iLastIndexOf = str.lastIndexOf('.');
        return iLastIndexOf >= 0 ? str.substring(iLastIndexOf + 1) : str;
    }

    public static Rules defaults() {
        Rules rules = new Rules();
        rules.systemAppExceptions.add("com.heytap.market");
        // 小米「智能服务」：第三方应用通过 msa://deeplink 让它代拉起目标应用，
        // callingUid 是它自己（系统签名），不列进来就会被「系统应用放行」整条跳过。
        rules.systemAppExceptions.add("com.miui.systemAdSolution");
        // 应用商店不进白名单：从应用内跳商店同样要确认
        rules.systemAppExceptions.add("com.xiaomi.market");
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
            rulesDefaults.diag = jSONObject.optBoolean("diag", false);
            rulesDefaults.askAppBrand = jSONObject.optBoolean("askAppBrand", true);
            rulesDefaults.wxPayCmd = jSONObject.optInt("wxPayCmd", 5);
            rulesDefaults.wxPkg = jSONObject.optString("wxPkg", "com.tencent.mm");
            rulesDefaults.aliPkg = jSONObject.optString("aliPkg", "com.eg.android.AlipayGphone");
            rulesDefaults.payBackTtlSec = jSONObject.optInt("payBackTtlSec", 300);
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
            if (iOptInt < VERSION) {
                if (!rulesDefaults.systemAppExceptions.contains("com.miui.systemAdSolution")) {
                    rulesDefaults.systemAppExceptions.add("com.miui.systemAdSolution");
                }
                if (!rulesDefaults.systemAppExceptions.contains("com.xiaomi.market")) {
                    rulesDefaults.systemAppExceptions.add("com.xiaomi.market");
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
        String strWild = null;
        for (Rule rule : this.rules) {
            if (!rule.isActRule() || !groupEnabled(rule.group)) {
                continue;
            }
            if (!Rule.eq(rule.src, str) || !Rule.eq(rule.dst, str2) || !Rule.eqHost(rule.host, str4) || !actMatches(rule.act, str3)) {
                continue;
            }
            String strDecision = rule.allow ? "rule:allow" : "rule:block";
            if (rule.act.indexOf('*') < 0) {
                return strDecision;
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
