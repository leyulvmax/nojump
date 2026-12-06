package com.lyl.nojump.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 兼容性探测测试。
 *
 * <p>探测层的价值全在「说人话且不误报」：核心项缺了必须明确报不可用，
 * 可选项缺了只能降级、不能把整个模块判死，ROM 特有项缺了要算不适用。
 * 这三条都只用假 Detector 验证，不依赖真机。
 */
public final class HookCompatTest {

    private static int passed = 0;
    private static int failed = 0;

    private static final String STARTER = "com.android.server.wm.ActivityStarter";
    private static final String REQUEST = "com.android.server.wm.ActivityStarter$Request";
    private static final String RECORD = "com.android.server.wm.ActivityRecord";
    private static final String SERVICES = "com.android.server.am.ActiveServices";
    private static final String WAKEPATH = "com.miui.server.WakePathChecker";

    public static void main(String[] args) {
        // ① 一套完整的 AOSP 结构：核心全绿，可选项全绿，ROM 项不适用
        HookCompat.Report r = HookCompat.probe(null, aosp());
        yes(r != null, "探测有结果");
        yes(r.coreOk(), "核心项齐全 → coreOk");
        eq(r.count(HookCompat.LV_CORE, true), 4, "核心项 4 个全绿");
        eq(r.count(HookCompat.LV_CORE, false), 0, "核心项没有缺的");
        eq(r.coreMissing(), "", "没有缺失项时 coreMissing 为空");
        eq(r.count(HookCompat.LV_AUX, true), 6, "可选项 6 个全绿");
        no(r.line().contains("缺 "), "全绿时不写「缺」：" + r.line());
        yes(r.line().contains("核心 4/4"), "摘要带核心通过数：" + r.line());
        yes(r.line().contains("可选 6/6"), "摘要带可选通过数：" + r.line());
        yes(r.line().contains("ROM 项不适用"), "非澎湃机型标 ROM 不适用：" + r.line());
        yes(r.ok(WAKEPATH) == false, "非澎湃时 WakePathChecker 记为不存在");
        yes(r.ok("ActivityStarter.mRequest"), "Request 类被识别（mRequest 指向它）");
        yes(r.text().contains(REQUEST), "报告写出 Request 的真实类型：" + r.text());

        // ② ActivityStarter 上没有 mRequest：核心直接不可用，并说明原因
        Fake broken = aosp();
        broken.fields.remove(STARTER);
        HookCompat.Report r2 = HookCompat.probe(null, broken);
        no(r2.coreOk(), "找不到 mRequest → 核心不可用");
        eq(r2.coreMissing(), "ActivityStarter.mRequest", "缺失项点名到字段");
        yes(r2.text().contains("mRequest"), "报告里写出缺的字段：" + r2.text());

        // ③ intent 字段类型不对：照样算核心缺失
        Fake wrongType = aosp();
        wrongType.field(REQUEST, "intent", "android.os.Bundle");
        HookCompat.Report r3 = HookCompat.probe(null, wrongType);
        no(r3.coreOk(), "intent 类型不对 → 核心不可用");
        eq(r3.coreMissing(), "Request.intent", "缺失项点名到 intent");
        yes(r3.text().contains("类型是 android.os.Bundle"), "报告写出实际类型：" + r3.text());

        // ④ 只缺可选项：核心仍可用，但摘要要点出少了几项
        Fake noUid = aosp();
        noUid.fieldRemove(REQUEST, "callingUid");
        HookCompat.Report r4 = HookCompat.probe(null, noUid);
        yes(r4.coreOk(), "缺 callingUid 不影响核心结论");
        eq(r4.count(HookCompat.LV_AUX, false), 1, "可选项缺 1 个");
        yes(r4.line().contains("可选 5/6"), "摘要标出可选缺项：" + r4.line());
        yes(r4.text().contains("✗ 可选 Request.callingUid"), "报告点出缺的字段：" + r4.text());
        yes(r4.text().contains("双开"), "缺 uid 时说明影响范围");

        // ⑤ 澎湃机型有 WakePathChecker：不再写「不适用」
        Fake miui = aosp();
        miui.cls(WAKEPATH).method(WAKEPATH, "checkAllowStartActivity");
        HookCompat.Report r5 = HookCompat.probe(null, miui);
        yes(r5.ok(WAKEPATH), "有 WakePathChecker 时记为存在");
        no(r5.line().contains("ROM 项不适用"), "有 ROM 项时不写不适用：" + r5.line());

        // ⑥ 什么都没有：不能抛，结论是不可用而不是正常
        HookCompat.Report r6 = HookCompat.probe(null, new Fake());
        yes(r6 != null, "空结构也能出报告");
        no(r6.coreOk(), "空结构 → 核心不可用");
        yes(r6.text().contains("ActivityStarter"), "报告仍写清缺什么");
        eq(r6.count(HookCompat.LV_ROM, true), 0, "空结构没有 ROM 项");

        // ⑦ 缓存：心跳线程读的是缓存，不重复扫类
        HookCompat.probe(null, aosp());
        yes(HookCompat.last() != null, "探测后有缓存");
        eq(HookCompat.line(), HookCompat.last().line(), "line() 与缓存一致");
        yes(HookCompat.text().length() > 0, "text() 非空");

        System.out.println(failed == 0 ? "ALL PASS (" + passed + " checks)" : "FAIL " + failed + " / " + (passed + failed));
        if (failed != 0) {
            System.exit(1);
        }
    }

    /** 一份贴着 AOSP 现状的假结构 */
    private static Fake aosp() {
        Fake f = new Fake();
        f.cls(STARTER).cls(REQUEST).cls(RECORD).cls(SERVICES);
        f.method(STARTER, "executeRequest");
        f.method(RECORD, "sendResult");
        f.method(SERVICES, "startServiceLocked");
        f.field(STARTER, "mRequest", REQUEST);
        f.field(REQUEST, "intent", "android.content.Intent");
        f.field(REQUEST, "callingUid", "int");
        f.field(REQUEST, "callingPackage", "java.lang.String");
        f.field(REQUEST, "resultTo", "android.os.IBinder");
        f.field(REQUEST, "intentCreatorUid", "int");
        return f;
    }

    static final class Fake implements HookCompat.Detector {
        final Set<String> classes = new HashSet<String>();
        final Map<String, Set<String>> methods = new HashMap<String, Set<String>>();
        final Map<String, Map<String, String>> fields = new HashMap<String, Map<String, String>>();

        Fake cls(String name) {
            classes.add(name);
            return this;
        }

        Fake method(String cls, String... names) {
            Set<String> set = methods.get(cls);
            if (set == null) {
                set = new HashSet<String>();
                methods.put(cls, set);
            }
            for (String n : names) {
                set.add(n);
            }
            return this;
        }

        Fake field(String cls, String name, String type) {
            Map<String, String> map = fields.get(cls);
            if (map == null) {
                map = new HashMap<String, String>();
                fields.put(cls, map);
            }
            map.put(name, type);
            return this;
        }

        Fake fieldRemove(String cls, String name) {
            Map<String, String> map = fields.get(cls);
            if (map != null) {
                map.remove(name);
            }
            return this;
        }

        @Override
        public boolean hasClass(String cls) {
            return classes.contains(cls);
        }

        @Override
        public boolean hasMethod(String cls, String... names) {
            Set<String> set = methods.get(cls);
            if (set == null) {
                return false;
            }
            for (String n : names) {
                if (set.contains(n)) {
                    return true;
                }
            }
            return false;
        }

        @Override
        public String fieldType(String cls, String... names) {
            Map<String, String> map = fields.get(cls);
            if (map == null) {
                return null;
            }
            for (String n : names) {
                String t = map.get(n);
                if (t != null) {
                    return t;
                }
            }
            return null;
        }
    }

    private static void eq(Object a, Object b, String what) {
        if (a == null ? b == null : a.equals(b)) {
            passed++;
        } else {
            failed++;
            System.out.println("FAIL " + what + "：得到 " + a + "，期望 " + b);
        }
    }

    private static void eq(int a, int b, String what) {
        eq(Integer.valueOf(a), Integer.valueOf(b), what);
    }

    private static void yes(boolean z, String what) {
        eq(z, true, what);
    }

    private static void no(boolean z, String what) {
        eq(z, false, what);
    }
}
