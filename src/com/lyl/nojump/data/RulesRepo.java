package com.lyl.nojump.data;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;
import com.lyl.nojump.core.Engine;
import com.lyl.nojump.core.HostKey;
import com.lyl.nojump.core.K;
import com.lyl.nojump.core.Rules;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/* JADX INFO: loaded from: classes.dex */
public final class RulesRepo {
    private static final String FILE_NAME = "rules.json";
    private static final String KEY_JSON = "rules_json";
    private static final String PREFS = "appjump";
    /** 桌面/系统进程包名，用于过滤历史记录里的噪声条目 */
    private static volatile Set<String> SHELLS;

    private RulesRepo() {
    }

    public static void addRule(Context context, String str, String str2, String str3, boolean z) {
        addRule(context, str, str2, str3, "*", z);
    }

    /** act = 目标 Activity 全类名；"*" 表示整个应用 */
    public static void addRule(Context context, String str, String str2, String str3, String str4, boolean z) {
        String str5 = (str4 == null || str4.isEmpty()) ? "*" : str4;
        Rules rulesLoad = load(context);
        Iterator<Rules.Rule> it = rulesLoad.rules.iterator();
        while (it.hasNext()) {
            Rules.Rule next = it.next();
            if (next.src.equals(str) && next.dst.equals(str2) && next.host.equals(str3) && next.act.equals(str5)) {
                it.remove();
            }
        }
        rulesLoad.rules.add(0, new Rules.Rule(str, str2, str3, str5, z));
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_ADD_RULE, context);
        intentOp.putExtra(K.EXTRA_OP_SRC, str);
        intentOp.putExtra(K.EXTRA_OP_DST, str2);
        intentOp.putExtra(K.EXTRA_OP_HOST, str3);
        intentOp.putExtra(K.EXTRA_OP_ACT, str5);
        intentOp.putExtra(K.EXTRA_OP_ALLOW, z);
        send(context, intentOp);
    }

    public static void clearLog(Context context) {
        // 本地镜像一起清：系统侧删掉之后，界面读的是本地那份，
        // 不同步清掉的话点了「清空」记录还在，看着就像没生效。
        saveLog(context, "");
        send(context, op(K.OP_CLEAR_LOG, context));
    }

    /** 名单：mode = "caller"（这个应用发起跳转不问） / "target"（打开这个应用不问） / "deny"（这个应用不许跳转） */
    public static void setAllow(Context context, String str, boolean z, String str2) {
        Rules rulesLoad = load(context);
        List<String> list = "target".equals(str2) ? rulesLoad.allowTargetPackages
                : ("deny".equals(str2) ? rulesLoad.denyCallerPackages : rulesLoad.allowCallerPackages);
        list.remove(str);
        if (z) {
            list.add(str);
            // 同一应用不能既在黑名单又在白名单：后设的那个赢
            if ("deny".equals(str2)) {
                rulesLoad.allowCallerPackages.remove(str);
            } else if ("caller".equals(str2)) {
                rulesLoad.denyCallerPackages.remove(str);
            }
        }
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_ALLOW, context);
        intentOp.putExtra(K.EXTRA_OP_SRC, str);
        intentOp.putExtra(K.EXTRA_OP_ALLOW, z);
        intentOp.putExtra(K.EXTRA_OP_ALLOW_MODE, str2);
        send(context, intentOp);
    }

    public static void delRule(Context context, Rules.Rule rule) {
        Rules rulesLoad = load(context);
        String str = rule.act == null ? "*" : rule.act;
        Iterator<Rules.Rule> it = rulesLoad.rules.iterator();
        while (it.hasNext()) {
            Rules.Rule next = it.next();
            if (next.src.equals(rule.src) && next.dst.equals(rule.dst) && next.host.equals(rule.host) && next.act.equals(str)) {
                it.remove();
                break;
            }
        }
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_DEL_RULE, context);
        intentOp.putExtra(K.EXTRA_OP_SRC, rule.src);
        intentOp.putExtra(K.EXTRA_OP_DST, rule.dst);
        intentOp.putExtra(K.EXTRA_OP_HOST, rule.host);
        intentOp.putExtra(K.EXTRA_OP_ACT, str);
        send(context, intentOp);
    }

    /**
     * 「以后询问」：把这一对应用上会命中这次跳转的规则全撤掉，下次回到询问。
     *
     * 为什么不只删本页那条：规则匹配还有「整个应用」（act = "*"）这一层，
     * 只清页面规则的话，剩下的整应用规则照样替用户做决定，点完还是不问。
     * 只认 src + dst 完全相同的规则，不动白名单 / 黑名单。
     *
     * @param str3 页面（全类名）；为 null 或空时只清「整个应用」那一层
     * @return 实际删掉的条数
     */
    public static int forgetRules(Context context, String str, String str2, String str3) {
        Rules rulesLoad = load(context);
        List<Rules.Rule> list = new ArrayList<>();
        for (Rules.Rule rule : rulesLoad.rules) {
            if (!rule.src.equals(str) || !rule.dst.equals(str2)) {
                continue;
            }
            String str4 = rule.act == null ? "*" : rule.act;
            if ("*".equals(str4) || (str3 != null && str3.equals(str4))) {
                list.add(rule);
            }
        }
        for (Rules.Rule rule : list) {
            delRule(context, rule);
        }
        return list.size();
    }

    public static Rules load(Context context) {        String local = readLocal(context);
        if (local == null || !local.startsWith("{")) {
            local = prefs(context).getString(KEY_JSON, null);
        }
        return (local == null || !local.startsWith("{")) ? Rules.defaults() : Rules.fromJson(local);
    }

    private static Intent op(String str, Context context) {
        Intent intent = new Intent(K.ACTION_RULE);
        intent.setPackage(K.OWN);
        intent.setClassName(K.OWN, K.BRIDGE);
        intent.putExtra(K.EXTRA_OP, str);
        // NEW_TASK | NO_ANIMATION：不要转场动画
        intent.addFlags(268500992);
        // MULTIPLE_TASK：Bridge 用默认 taskAffinity，只带 NEW_TASK 会被塞进「跳转拦截」
        // 自己的任务栈，等于把主界面一起带到前台 —— 用户刚在确认框点了保存，就跳到功能页。
        // 强制开一个独立任务，Bridge 是 noHistory 且不可见，用完即散。
        intent.addFlags(524288);
        return intent;
    }

    private static String[] parse(String str) {
        String[] strArr = new String[8];
        strArr[0] = str(str, "t");
        strArr[1] = str(str, "caller");
        strArr[2] = str(str, "target");
        strArr[4] = str(str, "decision");
        strArr[5] = str(str, "reason");
        strArr[7] = str(str, "comp");
        String str2 = str(str, "data");
        strArr[6] = str2;
        String strOf = HostKey.of(str2);
        if (strOf == null) {
            strOf = "";
        }
        strArr[3] = strOf;
        return strArr;
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, 0);
    }

    private static String readLocal(Context context) {
        try {
            File file = new File(context.getFilesDir(), FILE_NAME);
            if (!file.exists()) {
                return null;
            }
            InputStreamReader inputStreamReader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8);
            try {
                StringBuilder sb = new StringBuilder(8192);
                char[] cArr = new char[8192];
                while (true) {
                    int i = inputStreamReader.read(cArr);
                    if (i <= 0) {
                        break;
                    }
                    sb.append(cArr, 0, i);
                }
                String string = sb.toString();
                inputStreamReader.close();
                return string;
            } catch (Throwable th) {
                try {
                    inputStreamReader.close();
                } catch (Throwable th2) {
                    th.addSuppressed(th2);
                }
                throw th;
            }
        } catch (Throwable unused) {
            return null;
        }
    }

    public static void saveLog(Context context, String str) {
        if (str == null) {
            return;
        }
        try {
            FileOutputStream fileOutputStream = new FileOutputStream(new File(context.getFilesDir(), "log.jsonl"), false);
            try {
                fileOutputStream.write(str.getBytes(StandardCharsets.UTF_8));
                fileOutputStream.flush();
                fileOutputStream.getFD().sync();
                fileOutputStream.close();
            } catch (Throwable th) {
                try {
                    fileOutputStream.close();
                } catch (Throwable th2) {
                    th.addSuppressed(th2);
                }
                throw th;
            }
        } catch (Throwable unused) {
        }
    }

    private static void saveMirror(Context context, Rules rules) {
        writeLocal(context, rules.toJson());
    }

    public static void saveSnapshot(Context context, String str) {
        writeLocal(context, str);
    }

    /**
     * 只写本机镜像，返回是否真的写成功。
     *
     * <p>导入走这一条：写失败必须让界面知道，不能界面说「已导入」、重启后什么都没有。
     */
    public static boolean saveSnapshotChecked(Context context, String str) {
        return writeLocal(context, str);
    }

    private static void send(Context context, Intent intent) {
        try {
            context.startActivity(intent);
        } catch (Throwable th) {
            // 以前这里是完全静默的：规则只写进镜像、没送进系统侧，用户看到的现象
            // 就是「明明点了记住，下次照样弹窗」。至少要留下痕迹。
            Log.w(K.TAG, "规则指令发送失败（镜像已写，下次打开 App 会自动补）", th);
        }
    }

    public static void setFlags(Context context, boolean z, boolean z2, boolean z3) {
        Rules rulesLoad = load(context);
        rulesLoad.enabled = z;
        rulesLoad.logOnly = z2;
        rulesLoad.keepLog = z3;
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_FLAGS, context);
        intentOp.putExtra(K.EXTRA_OP_ENABLED, z);
        intentOp.putExtra(K.EXTRA_OP_LOGONLY, z2);
        intentOp.putExtra(K.EXTRA_OP_KEEP_LOG, z3);
        send(context, intentOp);
    }

    /** 只改「系统应用放行 / 支付免确认」，其它 flag 保持不动 */
    public static void setAllowFlags(Context context, boolean z, boolean z2) {
        Rules rulesLoad = load(context);
        rulesLoad.allowSystemApps = z;
        rulesLoad.allowPayment = z2;
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_FLAGS, context);
        intentOp.putExtra(K.EXTRA_OP_ENABLED, rulesLoad.enabled);
        intentOp.putExtra(K.EXTRA_OP_LOGONLY, rulesLoad.logOnly);
        intentOp.putExtra(K.EXTRA_OP_KEEP_LOG, rulesLoad.keepLog);
        intentOp.putExtra(K.EXTRA_OP_SYS, z);
        intentOp.putExtra(K.EXTRA_OP_PAY, z2);
        send(context, intentOp);
    }

    /** 只改「记录 extras」，其它 flag 保持不动 */
    public static void setLogExtras(Context context, boolean z) {
        Rules rulesLoad = load(context);
        rulesLoad.logExtras = z;
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_FLAGS, context);
        intentOp.putExtra(K.EXTRA_OP_ENABLED, rulesLoad.enabled);
        intentOp.putExtra(K.EXTRA_OP_LOGONLY, rulesLoad.logOnly);
        intentOp.putExtra(K.EXTRA_OP_KEEP_LOG, rulesLoad.keepLog);
        intentOp.putExtra(K.EXTRA_OP_EXTRAS, z);
        send(context, intentOp);
    }

    /** 只改「移除系统链式启动弹窗」，其它 flag 保持不动 */
    public static void setBypassWakepath(Context context, boolean z) {
        Rules rulesLoad = load(context);
        rulesLoad.bypassWakepath = z;
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_FLAGS, context);
        intentOp.putExtra(K.EXTRA_OP_ENABLED, rulesLoad.enabled);
        intentOp.putExtra(K.EXTRA_OP_LOGONLY, rulesLoad.logOnly);
        intentOp.putExtra(K.EXTRA_OP_KEEP_LOG, rulesLoad.keepLog);
        intentOp.putExtra(K.EXTRA_OP_WAKEPATH, z);
        send(context, intentOp);
    }

    /** 只改「微信小程序唤起确认」，其它 flag 保持不动 */
    public static void setAskAppBrand(Context context, boolean z) {
        Rules rulesLoad = load(context);
        rulesLoad.askAppBrand = z;
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_FLAGS, context);
        intentOp.putExtra(K.EXTRA_OP_ENABLED, rulesLoad.enabled);
        intentOp.putExtra(K.EXTRA_OP_LOGONLY, rulesLoad.logOnly);
        intentOp.putExtra(K.EXTRA_OP_KEEP_LOG, rulesLoad.keepLog);
        intentOp.putExtra(K.EXTRA_OP_APPBRAND, z);
        send(context, intentOp);
    }

    /** 只改「增强模式：应用自己另开窗口也问」，其它 flag 保持不动 */
    public static void setEnhance(Context context, boolean z) {
        Rules rulesLoad = load(context);
        rulesLoad.enhance = z;
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_FLAGS, context);
        intentOp.putExtra(K.EXTRA_OP_ENABLED, rulesLoad.enabled);
        intentOp.putExtra(K.EXTRA_OP_LOGONLY, rulesLoad.logOnly);
        intentOp.putExtra(K.EXTRA_OP_KEEP_LOG, rulesLoad.keepLog);
        intentOp.putExtra(K.EXTRA_OP_ENHANCE, z);
        send(context, intentOp);
    }

    /** 只改「全部询问：默认放行的也问一句」，其它 flag 保持不动 */
    public static void setAskAll(Context context, boolean z) {
        Rules rulesLoad = load(context);
        rulesLoad.askAll = z;
        saveMirror(context, rulesLoad);
        Intent intentOp = op(K.OP_SET_FLAGS, context);
        intentOp.putExtra(K.EXTRA_OP_ENABLED, rulesLoad.enabled);
        intentOp.putExtra(K.EXTRA_OP_LOGONLY, rulesLoad.logOnly);
        intentOp.putExtra(K.EXTRA_OP_KEEP_LOG, rulesLoad.keepLog);
        intentOp.putExtra(K.EXTRA_OP_ASKALL, z);
        send(context, intentOp);
    }

    /** 清空诊断事件（系统侧删文件 + 归零计数） */
    public static void clearDiag(Context context) {
        try {
            send(context, op(K.OP_CLEAR_DIAG, context));
        } catch (Throwable unused) {
        }
    }

    /**
     * 整组启用 / 停用某批导入的规则。
     *
     * 只动停用表，不碰规则本身 —— 停用只是判定时跳过，重新打开就恢复，
     * 所以用户可以放心地整组关掉试，不用怕规则丢了。
     */
    public static void setGroupEnabled(Context context, String strGroup, boolean z) {
        if (strGroup == null || strGroup.isEmpty()) {
            return;
        }
        Rules rulesLoad = load(context);
        rulesLoad.disabledGroups.remove(strGroup);
        if (!z) {
            rulesLoad.disabledGroups.add(strGroup);
        }
        saveMirror(context, rulesLoad);
        sync(context);
    }

    /**
     * 给整组规则改名。规则内容一条都不动，只把 group 换掉；
     * 停用表里的旧组名要跟着挪，否则改完这组会当成「新组」重新生效。
     */
    public static void renameGroup(Context context, String strOld, String strNew) {
        if (strOld == null || strOld.isEmpty() || strNew == null || strNew.isEmpty()
                || strOld.equals(strNew)) {
            return;
        }
        Rules rulesLoad = load(context);
        for (Rules.Rule rule : rulesLoad.rules) {
            if (strOld.equals(rule.group)) {
                rule.group = strNew;
            }
        }
        if (rulesLoad.disabledGroups.remove(strOld)) {
            rulesLoad.disabledGroups.add(strNew);
        }
        saveMirror(context, rulesLoad);
        sync(context);
    }

    private static String str(String str, String str2) {        int length;
        int iIndexOf;
        String str3 = "\"" + str2 + "\":\"";
        int iIndexOf2 = str.indexOf(str3);
        return (iIndexOf2 >= 0 && (iIndexOf = str.indexOf(34, (length = iIndexOf2 + str3.length()))) >= 0) ? str.substring(length, iIndexOf) : "";
    }

    /**
     * 和系统侧对一次账。
     *
     * 顺带把 App 侧镜像的规则一起发过去：万一之前某次 op 被后台启动限制挡掉了，
     * 规则只落在镜像里，这里会让系统侧把它补回来 —— 不然用户会觉得「明明点过记住，
     * 下次还是弹窗」。
     */
    public static void sync(Context context) {
        Intent intent = op(K.OP_SYNC, context);
        try {
            intent.putExtra(K.EXTRA_RULES, load(context).toJson());
        } catch (Throwable th) {
            Log.w(K.TAG, "sync 附带镜像失败", th);
        }
        send(context, intent);
    }

    /**
     * 取最近记录，按栏分开。
     *
     * @param bucket 0 = 其他应用（跨应用跳转）、1 = 系统应用自动放行、2 = 同应用内部。
     *               分栏是因为后两类的量都比跨应用大得多、大多时候用户不看，但一旦
     *               某个广告落在商店、权限框这类系统应用上，或者落在应用自己的页面里，
     *               他得能翻到并据此建规则 —— 混在一栏里会把真正要看的淹没。
     */
    public static List<String[]> tailLog(Context context, int i, int bucket) {
        ArrayList arrayList = new ArrayList();
        String string = null;
        try {
            File file = new File(context.getFilesDir(), "log.jsonl");
            if (file.exists()) {
                InputStreamReader inputStreamReader = new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8);
                try {
                    StringBuilder sb = new StringBuilder(8192);
                    char[] cArr = new char[8192];
                    while (true) {
                        int i2 = inputStreamReader.read(cArr);
                        if (i2 <= 0) {
                            break;
                        }
                        sb.append(cArr, 0, i2);
                    }
                    string = sb.toString();
                    inputStreamReader.close();
                } catch (Throwable th) {
                    try {
                        inputStreamReader.close();
                    } catch (Throwable th2) {
                        th.addSuppressed(th2);
                    }
                    throw th;
                }
            }
        } catch (Throwable unused) {
        }
        if (string != null && !string.isEmpty()) {
            Set<String> shells = shells(context);
            String[] strArrSplit = string.split("\n");
            for (int length = strArrSplit.length - 1; length >= 0 && arrayList.size() < i; length--) {
                String strTrim = strArrSplit[length].trim();
                if (strTrim.startsWith("{")) {
                    String[] parsed = parse(strTrim);
                    // 桌面/系统之间的条目一律不显示：发起方或目标任一头是桌面、安卓系统，
                    // 都只是「系统把桌面拉到前台」这类用户操作，混在拦截记录里既没信息量，
                    // 也会让人顺手拿它去建规则。
                    if (shells.contains(parsed[1]) || shells.contains(parsed[2])) {
                        continue;
                    }
                    // 来源为空的旧记录（界面显示成「系统 → XX」）：没有来源就无从判断，
                    // 也建不出能命中的规则，一样不显示。
                    if (parsed[1] == null || parsed[1].length() == 0) {
                        continue;
                    }
                    // 三栏各归各位。来源和目标相同的先归「同应用」（第三栏），
                    // 剩下的再按「系统应用自动放行」分第二栏 / 第一栏。
                    // 这样第一栏仍然是「真正跨应用、会弹框或被拦」的那些，不被淹掉。
                    boolean isSameApp = parsed[1].equals(parsed[2]);
                    boolean isSystemApp = parsed[5] != null && parsed[5].startsWith("system-app");
                    int rowBucket = isSameApp ? 2 : (isSystemApp ? 1 : 0);
                    if (rowBucket != bucket) {
                        continue;
                    }
                    arrayList.add(parsed);
                }
            }
        }
        return arrayList;
    }

    /** 桌面（HOME）与系统进程的包名集合，静态缓存一次 */
    private static Set<String> shells(Context context) {
        Set<String> cached = SHELLS;
        if (cached != null) {
            return cached;
        }
        HashSet<String> result = new HashSet<String>();
        // 系统进程：android（uid 1000）、shell、系统界面
        result.add("android");
        result.add("com.android.shell");
        result.add("com.android.systemui");
        // 桌面：静态表先垫上，PMS 查不到（或只能查到当前这一套桌面）时也不会漏
        for (String str : Engine.launcherPackages()) {
            result.add(str);
        }
        try {
            android.content.pm.PackageManager pm = context.getPackageManager();
            android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN)
                    .addCategory(android.content.Intent.CATEGORY_HOME);
            List<android.content.pm.ResolveInfo> list = pm.queryIntentActivities(home, 0);
            if (list != null) {
                for (android.content.pm.ResolveInfo resolveInfo : list) {
                    if (resolveInfo != null && resolveInfo.activityInfo != null) {
                        result.add(resolveInfo.activityInfo.packageName);
                    }
                }
            }
        } catch (Throwable unused) {
        }
        SHELLS = result;
        return result;
    }

    /**
     * 写本机镜像（files/rules.json）。
     *
     * <p>先写临时文件再 rename：直接覆盖写时，中途失败（磁盘满、进程被杀）会留下半截 JSON，
     * 下次启动 {@link #load} 读到它不是以 "{" 开头就会回退到默认规则 —— 用户会看到
     * 「规则全没了」。rename 是原子的，要么旧文件完整，要么新文件完整。
     *
     * @return 是否落盘成功（prefs 那一份是兜底，不算失败）
     */
    private static boolean writeLocal(Context context, String str) {
        if (str == null || !str.startsWith("{")) {
            return false;
        }
        boolean ok = false;
        try {
            File dir = context.getFilesDir();
            if (dir == null || (!dir.exists() && !dir.mkdirs())) {
                return false;
            }
            File target = new File(dir, FILE_NAME);
            File tmp = new File(dir, FILE_NAME + ".tmp");
            FileOutputStream fileOutputStream = new FileOutputStream(tmp, false);
            try {
                fileOutputStream.write(str.getBytes(StandardCharsets.UTF_8));
                fileOutputStream.flush();
                fileOutputStream.getFD().sync();
                fileOutputStream.close();
            } catch (Throwable th) {
                try {
                    fileOutputStream.close();
                } catch (Throwable th2) {
                    th.addSuppressed(th2);
                }
                throw th;
            }
            ok = tmp.renameTo(target);
            if (!ok) {
                // 有的实现 rename 不覆盖已存在目标：删掉再试一次
                target.delete();
                ok = tmp.renameTo(target);
            }
            if (!ok) {
                tmp.delete();
            }
        } catch (Throwable unused) {
        }
        // prefs 这一份跟文件内容保持一致：文件读不到（或写坏了）时 load 会退到这里
        boolean prefsOk = false;
        try {
            prefsOk = prefs(context).edit().putString(KEY_JSON, str).commit();
        } catch (Throwable unused) {
        }
        return ok || prefsOk;
    }
}
