package com.lyl.nojump.hook;

import com.lyl.nojump.core.CircuitBreaker;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.LogSink;
import com.lyl.nojump.core.PkgCache;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/* JADX INFO: loaded from: classes.dex */
public class HookEntry implements IXposedHookLoadPackage {
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        try {
            if ("android".equals(loadPackageParam.packageName) && "android".equals(loadPackageParam.processName)) {
                Diag.log("HookEntry 进入: " + loadPackageParam.packageName + "/" + loadPackageParam.processName);
                if (!CircuitBreaker.shouldLoad()) {
                    Diag.log("熔断开关为关，跳过全部 hook");
                } else {
                    // 装配期标记：shouldLoad() 已经落了 loading，这里装完才删。
                    // 刻意不用 finally —— 装到一半抛异常时标记必须留着，
                    // 下次启动才认得出这是「装配失败」而不是「装完被 kill」。
                    //
                    // 每个 hook 自己报告是否真的挂上了：install 是 void 的年代，
                    // ActivityStarter 结构一变（字段改名、方法改名）install 内部直接 return，
                    // 外面什么都不知道，照样 markBootOk —— 熔断器记的是「启动成功」，
                    // 用户看到的是「模块开着但什么都不拦」。
                    boolean core = false;
                    boolean result = false;
                    boolean wake = false;
                    boolean svc = false;
                    try {
                        PkgCache.setClassLoader(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        LogSink.error("HookEntry.PkgCache", th);
                    }
                    // 诊断开关的初值来自 rules.json：进程刚起时没人调 RuleOps，
                    // 不在这里同步一次，「上次开着诊断、这次重启」就会静默变成关。
                    try {
                        com.lyl.nojump.core.Rules rules0 = com.lyl.nojump.core.RuleStore.get();
                        if (rules0 != null) {
                            com.lyl.nojump.core.DiagBus.setEnabledFromConfig(rules0.diag);
                        }
                    } catch (Throwable th) {
                        LogSink.error("HookEntry.DiagBus", th);
                    }
                    // 核心：ActivityStarter 上的拦截点。装不上就没有任何拦截能力。
                    try {
                        core = StarterHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        LogSink.error("HookEntry.StarterHook", th);
                    }
                    // 可选：结果回传观测（只写诊断，不参与判定）
                    try {
                        result = ResultHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        LogSink.error("HookEntry.ResultHook", th);
                    }
                    // 可选：澎湃链式启动确认的移除（非澎湃系统上正常找不到）
                    try {
                        wake = WakepathHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        LogSink.error("HookEntry.WakepathHook", th);
                    }
                    // 可选：Service 通道观测（微信这类「后台先收到、切回去才起界面」只能在这里看到）
                    try {
                        svc = ServiceHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        LogSink.error("HookEntry.ServiceHook", th);
                    }
                    if (core) {
                        CircuitBreaker.markBootOk();
                        Diag.log("hook 装配完成 core=1 result=" + (result ? 1 : 0)
                                + " wakepath=" + (wake ? 1 : 0) + " svc=" + (svc ? 1 : 0));
                    } else {
                        // 核心没装上：不删 loading，下次启动 bad+1；连续三次仍装不上就由熔断器禁用，
                        // 免得每台不兼容的机器都在 system_server 里跑一个什么都没挂的模块。
                        Diag.log("核心 hook 未安装，保留 loading 标记待下次判定");
                        LogSink.info("核心 hook 未安装（ActivityStarter 结构不匹配或挂载失败），本次不启用拦截");
                    }
                }
            }
        } catch (Throwable th) {
            LogSink.error("HookEntry", th);
        }
    }
}
