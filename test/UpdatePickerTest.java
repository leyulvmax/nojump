package com.lyl.nojump.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 只测「多个源的结果里挑哪个」这件事。
 *
 * 真机复现不了「旧镜像盖住新版本」：要等下架镜像、DNS 劫持、断网这些条件同时凑齐。
 * 所以把选择逻辑抽成 {@link UpdateChecker#pickBest} 在这里把边界案例走一遍。
 */
public class UpdatePickerTest {

    private static int pass;
    private static int fail;

    public static void main(String[] args) {
        // 1. 旧镜像 + 新主源：必须新版本赢，哪怕旧的那份先回来
        List<UpdateChecker.Result> list = new ArrayList<UpdateChecker.Result>();
        list.add(r(10802, "https://gitee.com/x", "1.8.2"));
        list.add(r(10810, "https://github.com/x", "1.8.10"));
        UpdateChecker.Result best = UpdateChecker.pickBest(list);
        check("取最大版本号", best != null && best.latestCode == 10810, best);
        check("跟着最大那份的下载地址", best != null && "https://github.com/x".equals(best.url), best);
        check("跟着最大那份的版本名", best != null && "1.8.10".equals(best.latestName), best);

        // 2. 顺序无关：新版本排在最后也一样
        List<UpdateChecker.Result> reversed = new ArrayList<UpdateChecker.Result>();
        reversed.add(r(10810, "https://github.com/x", "1.8.10"));
        reversed.add(r(10802, "https://gitee.com/x", "1.8.2"));
        check("顺序无关", UpdateChecker.pickBest(reversed).latestCode == 10810, null);

        // 3. versionCode 为 0 的是错误页 / 别的 JSON，不能当选
        List<UpdateChecker.Result> withJunk = new ArrayList<UpdateChecker.Result>();
        withJunk.add(r(0, "", ""));
        withJunk.add(r(10802, "https://gitee.com/x", "1.8.2"));
        check("跳过 versionCode=0", UpdateChecker.pickBest(withJunk).latestCode == 10802, null);

        // 4. 全是垃圾 → null，由调用方报「清单里没有版本号」
        List<UpdateChecker.Result> allJunk = new ArrayList<UpdateChecker.Result>();
        allJunk.add(r(0, "", ""));
        allJunk.add(null);
        check("全无效返回 null", UpdateChecker.pickBest(allJunk) == null, null);
        check("空列表返回 null", UpdateChecker.pickBest(new ArrayList<UpdateChecker.Result>()) == null, null);

        // 5. 版本号相同：保留先到的（不至于让下载地址来回跳）
        List<UpdateChecker.Result> tie = new ArrayList<UpdateChecker.Result>();
        tie.add(r(10817, "https://first", "1.8.17"));
        tie.add(r(10817, "https://second", "1.8.17"));
        check("同版本保留先到的", "https://first".equals(UpdateChecker.pickBest(tie).url), null);

        System.out.println("UpdatePickerTest: PASS " + pass + " / FAIL " + fail);
        if (fail > 0) {
            System.exit(1);
        }
    }

    private static UpdateChecker.Result r(int code, String url, String name) {
        UpdateChecker.Result r = new UpdateChecker.Result();
        r.ok = true;
        r.latestCode = code;
        r.url = url;
        r.latestName = name;
        return r;
    }

    private static void check(String what, boolean ok, UpdateChecker.Result best) {
        if (ok) {
            pass++;
            System.out.println("  PASS " + what);
        } else {
            fail++;
            System.out.println("  FAIL " + what + (best == null ? "" : " → " + best.latestCode + " "
                    + best.url + " " + best.latestName));
        }
    }
}
