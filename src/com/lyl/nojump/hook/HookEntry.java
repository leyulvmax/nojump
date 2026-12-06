package com.lyl.nojump.hook;

import com.lyl.nojump.core.CircuitBreaker;
import com.lyl.nojump.core.Diag;
import com.lyl.nojump.core.Fault;
import com.lyl.nojump.core.Health;
import com.lyl.nojump.core.HookCompat;
import com.lyl.nojump.core.HookStatus;
import com.lyl.nojump.core.LogSink;
import com.lyl.nojump.core.PkgCache;
import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/* JADX INFO: loaded from: classes.dex */
public class HookEntry implements IXposedHookLoadPackage {

    /**
     * 每个进程只装一次。
     *
     * LSPosed 在某些场景下会对同一个进程回调多次 handleLoadPackage（例如 zygote 预加载类后
     * 又走一次 fork 路径）。以前没有守卫，重复进来就会：①同一方法被挂两次，回调跑两遍，
     * 一次跳转弹两个框；②熔断器看到残留的 loading 标记，把「重复装配」当成「上次崩了」，
     * bad 一路加满直接把模块禁用。两个后果都很糟，所以守卫放在最前面 —— 连熔断器之前。
     */
    private static volatile boolean assembled = false;

    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam loadPackageParam) {
        try {
            if ("android".equals(loadPackageParam.packageName) && "android".equals(loadPackageParam.processName)) {
                if (assembled) {
                    Diag.log("HookEntry 重复进入，已忽略（每个进程只装一次）");
                    return;
                }
                assembled = true;
                Health.markEntered();
                Diag.log("HookEntry 进入: " + loadPackageParam.packageName + "/" + loadPackageParam.processName);
                if (!CircuitBreaker.shouldLoad()) {
                    Diag.log("熔断开关为关，跳过全部 hook");
                    Health.markCoreFail("熔断", null);
                    Health.markAssembled();
                    // 必须推：熔断时一命中都没有，不主动推 App 就只能看到「未激活」
                    HookStatus.publish();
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
                        Fault.note(Fault.HOOK, "PkgCache", th);
                        LogSink.error("HookEntry.PkgCache", th);
                    }
                    // 兼容性探测：装配前跑一次，只读、只扫一次、结果缓存。
                    // 它和 install 的返回值互为交叉校验 —— 两边不一致本身就是线索：
                    // 探测说「类字段都在」但 install 失败 = 挂载本身出了问题；
                    // 探测说「核心字段缺了」但 install 成功 = 挂上了也大概率拦不住。
                    HookCompat.Report compat = HookCompat.probe(loadPackageParam.classLoader, null);
                    // 诊断开关的初值来自 rules.json：进程刚起时没人调 RuleOps，
                    // 不在这里同步一次，「上次开着诊断、这次重启」就会静默变成关。
                    try {
                        com.lyl.nojump.core.Rules rules0 = com.lyl.nojump.core.RuleStore.get();
                        if (rules0 != null) {
                            com.lyl.nojump.core.DiagBus.setEnabledFromConfig(rules0.diag);
                        }
                    } catch (Throwable th) {
                        Fault.note(Fault.HOOK, "DiagBus", th);
                        LogSink.error("HookEntry.DiagBus", th);
                    }
                    // 核心：ActivityStarter 上的拦截点。装不上就没有任何拦截能力。
                    Throwable coreErr = null;
                    try {
                        core = StarterHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        coreErr = th;
                        Fault.note(Fault.HOOK, "StarterHook", th);
                        LogSink.error("HookEntry.StarterHook", th);
                    }
                    if (core) {
                        Health.markCoreOk();
                    } else {
                        Health.markCoreFail("StarterHook", coreErr);
                    }
                    // 可选：结果回传观测（只写诊断，不参与判定）
                    try {
                        result = ResultHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        Fault.note(Fault.HOOK, "ResultHook", th);
                        LogSink.error("HookEntry.ResultHook", th);
                    }
                    Health.markAux(Health.AUX_RESULT, result);
                    // 可选：澎湃链式启动确认的移除（非澎湃系统上正常找不到）
                    try {
                        wake = WakepathHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        Fault.note(Fault.HOOK, "WakepathHook", th);
                        LogSink.error("HookEntry.WakepathHook", th);
                    }
                    if (wake) {
                        Health.markAux(Health.AUX_WAKEPATH, true);
                    } else if (compat != null && !compat.ok("com.miui.server.WakePathChecker")) {
                        // 这家 ROM 根本没有 WakePathChecker（AOSP / 别家）：记「不适用」。
                        // 以前一律记成「缺一项」，于是非澎湃机型的状态永远停在「部分可用」，
                        // 用户看着像是有问题，其实系统本来就不弹那层确认。
                        Health.markAuxNa(Health.AUX_WAKEPATH);
                    } else {
                        // 类在、但方法签名对不上：这才是真的缺
                        Health.markAux(Health.AUX_WAKEPATH, false);
                    }
                    // 可选：Service 通道观测（微信这类「后台先收到、切回去才起界面」只能在这里看到）
                    try {
                        svc = ServiceHook.install(loadPackageParam.classLoader);
                    } catch (Throwable th) {
                        Fault.note(Fault.HOOK, "ServiceHook", th);
                        LogSink.error("HookEntry.ServiceHook", th);
                    }
                    Health.markAux(Health.AUX_SVC, svc);
                    Health.markAssembled();
                    if (compat != null) {
                        Diag.log("兼容性探测：" + compat.line());
                        // 两边说法不一致时必须留痕：否则「装上了但拦不住」永远不会有人知道
                        if (core && !compat.coreOk()) {
                            Fault.note(Fault.HOOK, "compat 说核心项缺 " + compat.coreMissing() + " 但 install 成功", null);
                        } else if (!core && compat.coreOk()) {
                            Fault.note(Fault.HOOK, "compat 说核心项齐全但 install 失败（挂载环节）", null);
                        }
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
                    // 装配结束（成功或失败）都推一次状态：失败时没有命中、也就没有心跳，
                    // 不推的话界面只能显示「未激活」，用户无从判断是「没注入」还是「挂不上」。
                    HookStatus.publish();
                }
            }
        } catch (Throwable th) {
            Fault.note(Fault.HOOK, "HookEntry", th);
            LogSink.error("HookEntry", th);
        }
    }
}
