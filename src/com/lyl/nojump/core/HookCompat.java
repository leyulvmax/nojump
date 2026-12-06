package com.lyl.nojump.core;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Hook 兼容性探测：只读地检查「要挂的类 / 方法 / 字段还在不在」，产出人话报告。
 *
 * <p>为什么需要它：install 返回 true 只说明 hookAllMethods 挂上了东西，
 * 挂上之后字段改名、类型变了，回调里每个 get 都会抛异常被 catch 吞掉 ——
 * 表现是「模块显示正常，但一次都拦不下来」，用户和你都无从判断。
 * 反向的情况同样糟：装了模块却什么都不拦，也没有任何错误。
 *
 * <p>三条自我约束：
 * <ul>
 *   <li><b>只读</b>：不 hook、不改字段、不参与任何判定；报告出来只供展示与导出。</li>
 *   <li><b>不阻塞热路径</b>：只在装配时跑一次，结果缓存在静态字段里，
 *       心跳线程读缓存字符串，跳转路径上一行都不碰。</li>
 *   <li><b>不按版本号下结论</b>：ROM 是不是 MIUI 与能否拦截无关，
 *       判断一律基于「类/方法/字段实际在不在」，Android 版本只当背景信息展示。</li>
 * </ul>
 *
 * <p>分级：{@link #LV_CORE} 缺了就是拦不住（结论「不可用」）；
 * {@link #LV_AUX} 缺了只少一项观测（结论「部分可用」）；
 * {@link #LV_ROM} 是「这家 ROM 本来就没有」，缺了不算问题 ——
 * 以前非澎湃机型上 WakePathChecker 不存在，会被当成「部分可用」长期挂着，
 * 属于误报；现在单独记为不适用。
 */
public final class HookCompat {

    /** 环境信息，不参与结论 */
    public static final int LV_SYS = 0;
    /** 核心：缺了就拦不住 */
    public static final int LV_CORE = 1;
    /** 辅助观测：缺了少一项信息，不影响拦截 */
    public static final int LV_AUX = 2;
    /** 看 ROM 才有：不存在属正常 */
    public static final int LV_ROM = 3;

    private static final String CLS_STARTER = "com.android.server.wm.ActivityStarter";
    private static final String CLS_RECORD = "com.android.server.wm.ActivityRecord";
    private static final String CLS_SERVICES = "com.android.server.am.ActiveServices";
    private static final String CLS_WAKEPATH = "com.miui.server.WakePathChecker";

    public static final class Item {
        public final String key;
        public final int level;
        public final boolean ok;
        /** 缺失时给一句原因/补一句说明，正常时可为空 */
        public final String note;

        Item(String key, int level, boolean ok, String note) {
            this.key = key;
            this.level = level;
            this.ok = ok;
            this.note = note == null ? "" : note;
        }
    }

    /** 探测结果的抽象，便于在 JVM 单测里注入假实现（真机走反射） */
    public interface Detector {
        boolean hasClass(String cls);

        /** 任一同名方法存在即算有 */
        boolean hasMethod(String cls, String... names);

        /** 返回字段类型名；没有这个字段返回 null */
        String fieldType(String cls, String... names);
    }

    public static final class Report {
        private final List<Item> items;
        private final String sysLine;

        Report(List<Item> items, String sysLine) {
            this.items = items;
            this.sysLine = sysLine;
        }

        public List<Item> items() {
            return items;
        }

        /** 核心项是否全部就位 —— 与 install 的返回值交叉校验用 */
        public boolean coreOk() {
            for (Item it : items) {
                if (it.level == LV_CORE && !it.ok) {
                    return false;
                }
            }
            return true;
        }

        /** 核心缺失项的名称（第一个），没有则空串 */
        public String coreMissing() {
            for (Item it : items) {
                if (it.level == LV_CORE && !it.ok) {
                    return it.key;
                }
            }
            return "";
        }

        public int count(int level, boolean ok) {
            int n = 0;
            for (Item it : items) {
                if (it.level == level && it.ok == ok) {
                    n++;
                }
            }
            return n;
        }

        /** 某项是否存在（按 key 查）。没探测过的 key 一律算不存在 */
        public boolean ok(String key) {
            for (Item it : items) {
                if (it.key.equals(key)) {
                    return it.ok;
                }
            }
            return false;
        }

        /** 一行摘要，写进心跳细节 */
        public String line() {
            try {
                int coreAll = count(LV_CORE, true) + count(LV_CORE, false);
                int auxAll = count(LV_AUX, true) + count(LV_AUX, false);
                StringBuilder sb = new StringBuilder(48);
                sb.append("核心 ").append(count(LV_CORE, true)).append('/').append(coreAll);
                if (auxAll > 0) {
                    sb.append(" 可选 ").append(count(LV_AUX, true)).append('/').append(auxAll);
                }
                String miss = coreMissing();
                if (!miss.isEmpty()) {
                    sb.append(" 缺 ").append(miss);
                }
                if (count(LV_ROM, true) == 0) {
                    sb.append(" ROM 项不适用");
                }
                return sb.toString();
            } catch (Throwable unused) {
                return "";
            }
        }

        /** 多行报告，导出用 */
        public String text() {
            try {
                StringBuilder sb = new StringBuilder(400);
                if (!sysLine.isEmpty()) {
                    sb.append(sysLine).append('\n');
                }
                for (Item it : items) {
                    sb.append("  ").append(it.ok ? "✓ " : (it.level == LV_ROM ? "- " : "✗ "))
                            .append(levelName(it.level)).append(' ').append(it.key);
                    if (!it.note.isEmpty()) {
                        sb.append(" — ").append(it.note);
                    }
                    sb.append('\n');
                }
                return sb.toString();
            } catch (Throwable unused) {
                return "";
            }
        }
    }

    private static volatile Report cache;

    private HookCompat() {
    }

    /** 已探测过就返回缓存，不重复扫类结构 */
    public static Report last() {
        return cache;
    }

    /** 一行摘要（心跳用）；没探测过就是空串，不假装正常 */
    public static String line() {
        Report r = cache;
        return r == null ? "" : r.line();
    }

    public static String text() {
        Report r = cache;
        return r == null ? "" : r.text();
    }

    /**
     * 跑一次探测。可以传入自定义 {@link Detector}（单测），真机传 null 走反射。
     *
     * @return 报告；任何异常都不外抛 —— 探测失败不该影响装配本身
     */
    public static synchronized Report probe(ClassLoader cl, Detector detector) {
        try {
            Detector d = detector != null ? detector : new ReflectDetector(cl);
            List<Item> items = new ArrayList<Item>(12);
            items.add(new Item("系统", LV_SYS, true, sysInfo()));

            // ---- 核心：ActivityStarter 上的拦截点 ----
            boolean hasStarter = d.hasClass(CLS_STARTER);
            items.add(new Item(CLS_STARTER, LV_CORE, hasStarter,
                    hasStarter ? "" : "系统里没有这个类，拦截点不存在（ROM 结构差异或类被拆分）"));
            boolean hasEntry = hasStarter && d.hasMethod(CLS_STARTER, "execute", "executeRequest");
            items.add(new Item("ActivityStarter#execute(Request)", LV_CORE, hasEntry,
                    hasEntry ? "" : "execute / executeRequest 都不存在，无处可挂"));
            String reqType = hasStarter ? d.fieldType(CLS_STARTER, "mRequest", "request") : null;
            items.add(new Item("ActivityStarter.mRequest", LV_CORE, reqType != null,
                    reqType != null ? reqType : "找不到 mRequest/request 字段"));
            // intent 是唯一硬需求：Req.bind 就是以它为成败判据
            String intentType = reqType != null ? d.fieldType(reqType, "intent", "mIntent") : null;
            boolean intentOk = "android.content.Intent".equals(intentType);
            items.add(new Item("Request.intent", LV_CORE, intentOk,
                    intentOk ? "" : (intentType == null ? "没有 intent 字段" : "类型是 " + intentType)));
            // 下面这些缺了判定会退化，但不会挂不上 —— 记辅助
            String uidType = reqType != null ? d.fieldType(reqType, "callingUid", "mCallingUid") : null;
            items.add(new Item("Request.callingUid", LV_AUX, uidType != null,
                    uidType != null ? "" : "缺 uid 只能按包名判断，双开/共享 uid 场景可能误判"));
            String pkgType = reqType != null ? d.fieldType(reqType, "callingPackage", "mCallingPackage") : null;
            items.add(new Item("Request.callingPackage", LV_AUX, pkgType != null,
                    pkgType != null ? "" : "缺包名，来源应用名会显示为「未知」"));
            String rtType = reqType != null ? d.fieldType(reqType, "resultTo", "mResultTo") : null;
            items.add(new Item("Request.resultTo", LV_AUX, rtType != null,
                    rtType != null ? "" : "拿不到回传目标，支付往返/分享回跳的识别会变弱"));
            // Android 16 起才有；更早的系统没有属正常，所以列原因为「旧系统」
            String creatorType = reqType != null ? d.fieldType(reqType, "intentCreatorUid") : null;
            items.add(new Item("Request.intentCreatorUid", LV_AUX, creatorType != null,
                    creatorType != null ? "" : "Android 16 之前没有这个字段，Intent 重定向识别不可用"));

            // ---- 辅助观测 ----
            boolean hasRecord = d.hasClass(CLS_RECORD);
            boolean hasResult = hasRecord && d.hasMethod(CLS_RECORD, "sendResult");
            items.add(new Item("ActivityRecord#sendResult", LV_AUX, hasResult,
                    hasResult ? "" : (hasRecord ? "方法不存在" : "类不存在") + "，结果回传看不到"));
            boolean hasSvc = d.hasClass(CLS_SERVICES);
            boolean hasSvcMethod = hasSvc && d.hasMethod(CLS_SERVICES, "startServiceLocked", "bindServiceLocked");
            items.add(new Item("ActiveServices#startServiceLocked", LV_AUX, hasSvcMethod,
                    hasSvcMethod ? "" : (hasSvc ? "方法不存在" : "类不存在") + "，后台先起的 Service 通道看不到"));

            // ---- 本 ROM 特有：澎湃的链式启动确认 ----
            boolean hasWake = d.hasClass(CLS_WAKEPATH);
            items.add(new Item(CLS_WAKEPATH, LV_ROM, hasWake,
                    hasWake ? "" : "非澎湃机型本来就没有，链式启动确认由系统自己弹"));

            Report r = new Report(items, sysInfo());
            cache = r;
            return r;
        } catch (Throwable th) {
            Fault.note(Fault.HOOK, "compat", th);
            return null;
        }
    }

    public static String levelName(int level) {
        switch (level) {
            case LV_CORE:
                return "核心";
            case LV_AUX:
                return "可选";
            case LV_ROM:
                return "ROM ";
            default:
                return "信息";
        }
    }

    /** Android 版本只当背景，不当兼容结论 */
    static String sysInfo() {
        try {
            return "Android " + android.os.Build.VERSION.RELEASE
                    + " (SDK " + android.os.Build.VERSION.SDK_INT + ")"
                    + " · " + android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL
                    + " · build " + android.os.Build.ID;
        } catch (Throwable unused) {
            return "";
        }
    }

    /** 真机实现：反射查类/方法/字段，全部吞异常（探测自己不能崩） */
    static final class ReflectDetector implements Detector {
        private final ClassLoader cl;

        ReflectDetector(ClassLoader cl) {
            this.cl = cl;
        }

        @Override
        public boolean hasClass(String cls) {
            try {
                return Class.forName(cls, false, cl) != null;
            } catch (Throwable unused) {
                return false;
            }
        }

        private Class<?> load(String cls) {
            try {
                return Class.forName(cls, false, cl);
            } catch (Throwable unused) {
                return null;
            }
        }

        @Override
        public boolean hasMethod(String cls, String... names) {
            Class<?> c = load(cls);
            if (c == null) {
                return false;
            }
            try {
                // 只按名字找，不比对参数：参数表本身就随版本变，
                // 这里回答的是「这个方法名还在不在」，精确签名由 install 自己承担
                for (Method m : c.getDeclaredMethods()) {
                    for (String n : names) {
                        if (n.equals(m.getName())) {
                            return true;
                        }
                    }
                }
            } catch (Throwable unused) {
            }
            return false;
        }

        @Override
        public String fieldType(String cls, String... names) {
            Class<?> c = load(cls);
            if (c == null) {
                return null;
            }
            try {
                for (String n : names) {
                    try {
                        Field f = c.getDeclaredField(n);
                        if (f != null) {
                            return f.getType().getName();
                        }
                    } catch (Throwable unused) {
                    }
                }
            } catch (Throwable unused) {
            }
            return null;
        }
    }
}
