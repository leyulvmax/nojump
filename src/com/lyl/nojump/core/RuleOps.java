package com.lyl.nojump.core;

import android.content.Intent;
import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Iterator;

/* JADX INFO: loaded from: classes.dex */
public final class RuleOps {
    private RuleOps() {
    }

    public static synchronized void apply(Intent intent) {
        try {
            String stringExtra = intent.getStringExtra(K.EXTRA_OP);
            if (stringExtra == null) {
                return;
            }
            if (K.OP_CLEAR_LOG.equals(stringExtra)) {
                new File(K.HISTORY).delete();
                new File("/data/system/appjump/history.jsonl.1").delete();
                Diag.log("op: clear_log");
                return;
            }
            if (K.OP_CLEAR_DIAG.equals(stringExtra)) {
                DiagBus.clear();
                // 异常计数属于诊断数据：清空之后还留着「异常 37 次」，用户会以为刚又出错了
                Fault.reset();
                Diag.log("op: clear_diag");
                return;
            }
            if (K.OP_SYNC.equals(stringExtra)) {
                // App 侧的镜像和系统侧对不齐时（op 被后台启动限制挡掉、写入失败等），
                // 以「并集」收拢：宁可多留一条，也不能让用户点过「记住」的规则悄悄消失。
                int iMerged = mergeMirror(intent.getStringExtra(K.EXTRA_RULES));
                RuleStore.invalidate();
                Diag.log("op: sync merged=" + iMerged);
                return;
            }
            Rules rulesLoadFresh = loadFresh();
            if (K.OP_ADD_RULE.equals(stringExtra)) {
                String stringExtra2 = intent.getStringExtra(K.EXTRA_OP_SRC);
                String stringExtra3 = intent.getStringExtra(K.EXTRA_OP_DST);
                String stringExtra4 = intent.getStringExtra(K.EXTRA_OP_HOST);
                String stringExtra4b = intent.getStringExtra(K.EXTRA_OP_ACT);
                boolean booleanExtra = intent.getBooleanExtra(K.EXTRA_OP_ALLOW, true);
                if (stringExtra2 != null && stringExtra3 != null) {
                    if (stringExtra4 == null || stringExtra4.isEmpty()) {
                        stringExtra4 = "*";
                    }
                    if (stringExtra4b == null || stringExtra4b.isEmpty()) {
                        stringExtra4b = "*";
                    }
                    Iterator<Rules.Rule> it = rulesLoadFresh.rules.iterator();
                    while (it.hasNext()) {
                        Rules.Rule next = it.next();
                        if (next.src.equals(stringExtra2) && next.dst.equals(stringExtra3)
                                && next.host.equals(stringExtra4) && next.act.equals(stringExtra4b)) {
                            it.remove();
                        }
                    }
                    rulesLoadFresh.rules.add(0, new Rules.Rule(stringExtra2, stringExtra3, stringExtra4, stringExtra4b, booleanExtra));
                    Diag.log("op: add_rule " + stringExtra2 + " -> " + stringExtra3 + " [" + stringExtra4 + "] act=" + stringExtra4b + " allow=" + booleanExtra);
                    // 原版这里漏了落盘：改完内存就 return，rules.json 永远不变，
                    // 于是「记住我的选择」看起来生效、重启后全丢。补上。
                    write(rulesLoadFresh);
                }
                return;
            }
            if (K.OP_DEL_RULE.equals(stringExtra)) {
                String stringExtra5 = intent.getStringExtra(K.EXTRA_OP_SRC);
                String stringExtra6 = intent.getStringExtra(K.EXTRA_OP_DST);
                String stringExtra7 = intent.getStringExtra(K.EXTRA_OP_HOST);
                String stringExtra8 = intent.getStringExtra(K.EXTRA_OP_ACT);
                if (stringExtra8 == null || stringExtra8.isEmpty()) {
                    stringExtra8 = "*";
                }
                Iterator<Rules.Rule> it2 = rulesLoadFresh.rules.iterator();
                while (it2.hasNext()) {
                    Rules.Rule next2 = it2.next();
                    if (eq(next2.src, stringExtra5) && eq(next2.dst, stringExtra6)
                            && eq(next2.host, stringExtra7) && eq(next2.act, stringExtra8)) {
                        it2.remove();
                        Diag.log("op: del_rule " + next2.src + " -> " + next2.dst + " [" + next2.host + "] act=" + next2.act);
                    }
                }
                write(rulesLoadFresh);
                return;
            }
            if (K.OP_SET_ALLOW.equals(stringExtra)) {
                // 名单：放行（caller/target）、黑名单（deny），同一个应用只有一个归属
                String strPkg = intent.getStringExtra(K.EXTRA_OP_SRC);
                boolean booleanExtra = intent.getBooleanExtra(K.EXTRA_OP_ALLOW, false);
                if (strPkg != null) {
                    String strMode = intent.getStringExtra(K.EXTRA_OP_ALLOW_MODE);
                    java.util.List<String> list = "target".equals(strMode)
                            ? rulesLoadFresh.allowTargetPackages
                            : ("deny".equals(strMode) ? rulesLoadFresh.denyCallerPackages : rulesLoadFresh.allowCallerPackages);
                    list.remove(strPkg);
                    if (booleanExtra) {
                        list.add(strPkg);
                        if ("deny".equals(strMode)) {
                            rulesLoadFresh.allowCallerPackages.remove(strPkg);
                        } else if ("caller".equals(strMode)) {
                            rulesLoadFresh.denyCallerPackages.remove(strPkg);
                        }
                    }
                    Diag.log("op: set_allow " + strPkg + "=" + booleanExtra + " mode=" + strMode
                            + " n=" + list.size() + " deny=" + rulesLoadFresh.denyCallerPackages.size());
                    write(rulesLoadFresh);
                }
                return;
            }
            if (!K.OP_SET_FLAGS.equals(stringExtra)) {
                return;
            }
            rulesLoadFresh.enabled = intent.getBooleanExtra(K.EXTRA_OP_ENABLED, rulesLoadFresh.enabled);
            rulesLoadFresh.logOnly = intent.getBooleanExtra(K.EXTRA_OP_LOGONLY, rulesLoadFresh.logOnly);
            rulesLoadFresh.keepLog = intent.getBooleanExtra(K.EXTRA_OP_KEEP_LOG, rulesLoadFresh.keepLog);
            // 这两个只在显式带上时才改，老的调用方（App 旧版本）不会误清
            if (intent.hasExtra(K.EXTRA_OP_SYS)) {
                rulesLoadFresh.allowSystemApps = intent.getBooleanExtra(K.EXTRA_OP_SYS, true);
            }
            if (intent.hasExtra(K.EXTRA_OP_PAY)) {
                rulesLoadFresh.allowPayment = intent.getBooleanExtra(K.EXTRA_OP_PAY, true);
            }
            if (intent.hasExtra(K.EXTRA_OP_EXTRAS)) {
                rulesLoadFresh.logExtras = intent.getBooleanExtra(K.EXTRA_OP_EXTRAS, false);
            }
            if (intent.hasExtra(K.EXTRA_OP_WAKEPATH)) {
                rulesLoadFresh.bypassWakepath = intent.getBooleanExtra(K.EXTRA_OP_WAKEPATH, true);
            }
            // 诊断恒开：旧版界面还会下发 EXTRA_OP_DIAG=false，这里不采纳，落盘时写回 true。
            rulesLoadFresh.diag = true;
            if (intent.hasExtra(K.EXTRA_OP_APPBRAND)) {
                rulesLoadFresh.askAppBrand = intent.getBooleanExtra(K.EXTRA_OP_APPBRAND, true);
            }
            if (intent.hasExtra(K.EXTRA_OP_ENHANCE)) {
                rulesLoadFresh.enhance = intent.getBooleanExtra(K.EXTRA_OP_ENHANCE, false);
            }
            if (intent.hasExtra(K.EXTRA_OP_ASKALL)) {
                rulesLoadFresh.askAll = intent.getBooleanExtra(K.EXTRA_OP_ASKALL, false);
            }
            Diag.log("op: set_flags enabled=" + rulesLoadFresh.enabled + " logOnly=" + rulesLoadFresh.logOnly
                    + " keepLog=" + rulesLoadFresh.keepLog + " sys=" + rulesLoadFresh.allowSystemApps
                    + " pay=" + rulesLoadFresh.allowPayment + " wakepath=" + rulesLoadFresh.bypassWakepath
                    + " diag=" + rulesLoadFresh.diag + " appbrand=" + rulesLoadFresh.askAppBrand
                    + " enhance=" + rulesLoadFresh.enhance + " askAll=" + rulesLoadFresh.askAll);
            write(rulesLoadFresh);
        } catch (Throwable th) {
            Diag.log("RuleOps 异常: " + th);
        }
    }

    /**
     * 把 App 侧镜像里「系统侧还没有」的规则并进来。
     *
     * 只增不删：删除永远走 OP_DEL_RULE 显式指令，这样即便镜像过期，
     * 也不会因为一次 sync 把用户建过的规则抹掉。
     */
    private static int mergeMirror(String str) {
        if (str == null || str.length() < 2) {
            return 0;
        }
        try {
            Rules rulesMirror = Rules.fromJson(str);
            Rules rulesCurrent = loadFresh();
            int iAdded = 0;
            int iRenamed = 0;
            for (Rules.Rule rule : rulesMirror.rules) {
                Rules.Rule ruleHit = null;
                for (Rules.Rule rule2 : rulesCurrent.rules) {
                    if (rule2.src.equals(rule.src) && rule2.dst.equals(rule.dst)
                            && rule2.host.equals(rule.host) && rule2.act.equals(rule.act)
                            && rule2.allow == rule.allow) {
                        ruleHit = rule2;
                        break;
                    }
                }
                if (ruleHit == null) {
                    rulesCurrent.rules.add(rule);
                    iAdded++;
                } else if (!eq(ruleHit.group, rule.group)) {
                    // 组名可能在 App 侧被改过（重命名 / 重新导入）。这里必须跟着更新，
                    // 否则系统侧还留着旧组名，改完名的那组停用开关就失灵了。
                    ruleHit.group = rule.group;
                    iRenamed++;
                }
            }
            int iLists = 0;
            for (String str2 : rulesMirror.denyCallerPackages) {
                if (!rulesCurrent.denyCallerPackages.contains(str2)) {
                    rulesCurrent.denyCallerPackages.add(str2);
                    iLists++;
                }
            }
            for (String str3 : rulesMirror.allowCallerPackages) {
                if (!rulesCurrent.allowCallerPackages.contains(str3)) {
                    rulesCurrent.allowCallerPackages.add(str3);
                    iLists++;
                }
            }
            for (String str4 : rulesMirror.allowTargetPackages) {
                if (!rulesCurrent.allowTargetPackages.contains(str4)) {
                    rulesCurrent.allowTargetPackages.add(str4);
                    iLists++;
                }
            }
            // 导入组的停用状态只在 App 侧改，这里按镜像全量对齐：
            // 镜像里没有的组名 = 用户重新启用了，必须从停用表里删掉，否则关掉就再也打不开。
            int iGroups = 0;
            for (String strGroup : rulesMirror.disabledGroups) {
                if (!rulesCurrent.disabledGroups.contains(strGroup)) {
                    rulesCurrent.disabledGroups.add(strGroup);
                    iGroups++;
                }
            }
            Iterator<String> itGroups = rulesCurrent.disabledGroups.iterator();
            while (itGroups.hasNext()) {
                if (!rulesMirror.disabledGroups.contains(itGroups.next())) {
                    itGroups.remove();
                    iGroups++;
                }
            }
            if (iAdded > 0 || iLists > 0 || iGroups > 0 || iRenamed > 0) {
                write(rulesCurrent);
                Diag.log("sync 合并：规则+" + iAdded + " 名单+" + iLists
                        + " 分组状态" + iGroups + " 改名" + iRenamed);
            }
            return iAdded + iLists + iGroups + iRenamed;
        } catch (Throwable th) {
            Diag.log("mergeMirror 异常: " + th);
            return 0;
        }
    }

    private static boolean eq(String str, String str2) {
        if (str == null) {
            return str2 == null;
        }
        return str.equals(str2);
    }

    private static Rules loadFresh() {
        try {
            File file = new File(K.RULES);
            if (file.exists()) {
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
                    if (string.startsWith("{")) {
                        Rules rulesFromJson = Rules.fromJson(string);
                        inputStreamReader.close();
                        return rulesFromJson;
                    }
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
        return Rules.defaults();
    }

    public static String logTail(int i) {
        try {
            File file = new File(K.HISTORY);
            if (!file.exists()) {
                return "";
            }
            ArrayDeque arrayDeque = new ArrayDeque(i);
            BufferedReader bufferedReader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8));
            while (true) {
                try {
                    String line = bufferedReader.readLine();
                    if (line == null) {
                        break;
                    }
                    if (!line.trim().isEmpty()) {
                        if (arrayDeque.size() == i) {
                            arrayDeque.pollFirst();
                        }
                        arrayDeque.addLast(line);
                    }
                } catch (Throwable th) {
                    try {
                        bufferedReader.close();
                    } catch (Throwable th2) {
                        th.addSuppressed(th2);
                    }
                    throw th;
                }
            }
            bufferedReader.close();
            StringBuilder sb = new StringBuilder();
            Iterator it = arrayDeque.iterator();
            while (it.hasNext()) {
                sb.append((String) it.next()).append('\n');
            }
            return sb.toString();
        } catch (Throwable unused) {
            return "";
        }
    }

    public static String snapshot() {
        try {
            Rules rules = RuleStore.get();
            RuleStore.invalidate();
            return rules.toJson();
        } catch (Throwable unused) {
            return null;
        }
    }

    /**
     * 把规则写回 /data/system/appjump/rules.json。
     *
     * 这里原来是直接 new FileOutputStream(K.RULES)。只要那个文件的所有者不是 system
     * （比如被 root 手改过、或别的版本用 root 创建过），system_server 打开就会 EACCES，
     * 而调用方 loadFresh() 拿到的是**从文件读出来的新对象**，写不回去就等于这次修改凭空消失，
     * RuleStore 里的缓存也还是旧的 —— 表现就是「黑名单加了但完全没生效、规则有时候记不住」。
     *
     * 目录本身是 0777，所以改成「先写临时文件，再 rename 覆盖」：
     * rename 只需要目录写权限，不受目标文件所有者影响；rename 失败再退化成删了重建。
     */
    private static void write(Rules rules) {
        File dir = new File(K.DIR);
        try {
            if (!dir.exists() && !dir.mkdirs()) {
                Diag.log("RuleOps.write 异常: 目录建不出来 " + K.DIR);
                return;
            }
            String json = rules.toJson();
            File tmp = new File(dir, "rules.json.tmp");
            OutputStreamWriter outputStreamWriter = new OutputStreamWriter(new FileOutputStream(tmp, false), StandardCharsets.UTF_8);
            try {
                outputStreamWriter.write(json);
                outputStreamWriter.close();
            } catch (Throwable th) {
                try {
                    outputStreamWriter.close();
                } catch (Throwable th2) {
                    th.addSuppressed(th2);
                }
                throw th;
            }
            File target = new File(K.RULES);
            boolean ok = tmp.renameTo(target);
            if (!ok) {
                // 有的实现 rename 不覆盖已存在的目标：删掉再试一次
                target.delete();
                ok = tmp.renameTo(target);
            }
            if (!ok) {
                // 最后兜底：直接覆盖写（目标可写时能成）
                OutputStreamWriter outputStreamWriter2 = new OutputStreamWriter(new FileOutputStream(target, false), StandardCharsets.UTF_8);
                try {
                    outputStreamWriter2.write(json);
                    outputStreamWriter2.close();
                } catch (Throwable th3) {
                    try {
                        outputStreamWriter2.close();
                    } catch (Throwable th4) {
                        th3.addSuppressed(th4);
                    }
                    throw th3;
                }
                tmp.delete();
            }
            // 让 App 侧（不同 uid）也能读，下次自己还能覆盖写
            try {
                target.setReadable(true, false);
                target.setWritable(true, false);
            } catch (Throwable unused) {
            }
            RuleStore.invalidate();
            // 诊断开关跟着配置走：每次落盘都以文件里的值为准，
            // 这样「App 改了但进程没重启」也能立刻生效或立刻停。
            DiagBus.setEnabledFromConfig(rules.diag);
        } catch (Throwable th5) {
            Diag.log("RuleOps.write 异常: " + th5);
        }
    }
}
