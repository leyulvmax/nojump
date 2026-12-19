package com.lyl.nojump.core;

/* JADX INFO: loaded from: classes.dex */
public final class K {
    public static final String ACTION_RESOLVE = "com.lyl.nojump.RESOLVE";
    public static final String ACTION_RULE = "com.lyl.nojump.RULE";
    public static final String BOOT = "/data/system/appjump/boot.json";
    public static final String BRIDGE = "com.lyl.nojump.ui.BridgeActivity";
    public static final String CONFIRM = "com.lyl.nojump.ui.ConfirmActivity";
    public static final String DIR = "/data/system/appjump";
    public static final String DISABLE = "/data/system/appjump/disable";
    public static final String EXTRA_CALLER_LABEL = "aj.caller_label";
    public static final String EXTRA_CALLER_PKG = "aj.caller_pkg";
    /** 目标 Activity 全类名（规则里叫 act） */
    public static final String EXTRA_ACT = "aj.act";
    public static final String EXTRA_HAS_RESULT = "aj.has_result";
    public static final String EXTRA_HOST = "aj.host";
    public static final String EXTRA_LOGS = "aj.logs";
    public static final String EXTRA_MODE = "aj.mode";
    public static final String EXTRA_OP = "aj.op";
    public static final String EXTRA_OP_ALLOW = "aj.op_allow";
    public static final String EXTRA_OP_ACT = "aj.op_act";
    public static final String EXTRA_OP_DST = "aj.op_dst";
    public static final String EXTRA_OP_ENABLED = "aj.op_enabled";
    public static final String EXTRA_OP_HOST = "aj.op_host";
    public static final String EXTRA_OP_INDEX = "aj.op_index";
    public static final String EXTRA_OP_KEEP_LOG = "aj.op_keeplog";
    public static final String EXTRA_OP_LOGONLY = "aj.op_logonly";
    public static final String EXTRA_OP_SRC = "aj.op_src";
    public static final String EXTRA_ORIG = "aj.orig";
    public static final String EXTRA_QUIET = "aj.quiet";
    public static final String EXTRA_REASON = "aj.reason";
    public static final String EXTRA_REQUEST_CODE = "aj.req_code";
    public static final String EXTRA_SNAPSHOT = "aj.snapshot";
    /**
     * 这一次询问只对本次生效，确认页不显示「记住选择」与规则作用范围。
     *
     * 用在增强模式下「微信自己点小程序」：来源和目标都是微信，存成规则会连带
     * 影响外部 App 唤起小程序的判定（规则查询会退到 caller 自己那一侧）。
     */
    public static final String EXTRA_ONESHOT = "aj.oneshot";
    /** sync 时带上 App 侧镜像的规则 JSON，系统侧据此补齐缺失的规则 */
    public static final String EXTRA_RULES = "aj.rules";
    public static final String EXTRA_TARGET_LABEL = "aj.target_label";
    /** 多候选时用来展示图标/真实应用名的包（系统默认浏览器），只显示不参与规则 */
    public static final String EXTRA_TARGET_DISPLAY_PKG = "aj.target_display_pkg";
    public static final String EXTRA_TARGET_PKG = "aj.target_pkg";
    /** 系统侧发出确认框的时刻（elapsedRealtime），用来量「点了多久才弹出来」 */
    public static final String EXTRA_T0 = "aj.t0";
    public static final String EXTRA_TOKEN = "aj.token";
    public static final String EXTRA_URI = "aj.uri";
    public static final String HISTORY = "/data/system/appjump/history.jsonl";
    /** 装配期标记：shouldLoad() 落盘、全部 hook 装完由 markBootOk() 删除。残留即表示上次装配中途崩了 */
    public static final String LOADING = "/data/system/appjump/loading";
    public static final String OP_ADD_RULE = "add_rule";
    public static final String OP_CLEAR_LOG = "clear_log";
    public static final String OP_DEL_RULE = "del_rule";
    public static final String OP_SET_ALLOW = "set_allow";
    public static final String OP_SET_FLAGS = "set_flags";
    public static final String OP_SYNC = "sync";
    /** set_allow 的对象：调用方白名单 / 目标白名单 */
    public static final String EXTRA_OP_ALLOW_MODE = "aj.op_allow_mode";
    public static final String EXTRA_OP_PAY = "aj.op_pay";
    public static final String EXTRA_OP_SYS = "aj.op_sys";
    public static final String EXTRA_OP_EXTRAS = "aj.op_extras";
    /** 移除系统链式启动确认（WakePathChecker 放行） */
    public static final String EXTRA_OP_WAKEPATH = "aj.op_wakepath";
    /** 跳转诊断模式开关（只影响记录，不影响任何判定） */
    public static final String EXTRA_OP_DIAG = "aj.op_diag";
    /** 微信小程序唤起确认（关掉 = 允许外部 App 直接把你送进小程序） */
    public static final String EXTRA_OP_APPBRAND = "aj.op_appbrand";
    /** 增强模式：应用在自己内部另起一个窗口时也问 */
    public static final String EXTRA_OP_ENHANCE = "aj.op_enhance";
    /** 全部询问：默认放行的也问一句，用来快速写规则（临时工具） */
    public static final String EXTRA_OP_ASKALL = "aj.op_askall";

    /** 诊断事件目录：events.jsonl（一行一条）+ meta.json（计数） */
    public static final String DIAG_DIR = "/data/system/appjump/diag";
    public static final String DIAG_EVENTS = "/data/system/appjump/diag/events.jsonl";
    public static final String DIAG_META = "/data/system/appjump/diag/meta.json";
    public static final String OP_CLEAR_DIAG = "clear_diag";

    public static final String OWN = "com.lyl.nojump";
    public static final String RULES = "/data/system/appjump/rules.json";
    public static final String TAG = "AppJump";

    private K() {
    }
}
