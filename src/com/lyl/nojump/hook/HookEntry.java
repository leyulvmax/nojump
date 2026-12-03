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
                    boolean ok = false;
                    try {
                        PkgCache.setClassLoader(loadPackageParam.classLoader);
                        StarterHook.install(loadPackageParam.classLoader);
                        ResultHook.install(loadPackageParam.classLoader);
                        // 移除澎湃自己的「XXX 想要打开 XXX」：判定在 system_server 里，和我们在同一个进程
                        WakepathHook.install(loadPackageParam.classLoader);
                        ok = true;
                    } catch (Throwable th) {
                        LogSink.error("HookEntry.install", th);
                    }
                    if (ok) {
                        CircuitBreaker.markBootOk();
                        Diag.log("hook 装配完成");
                    } else {
                        Diag.log("hook 装配失败，保留 loading 标记待下次判定");
                    }
                }
            }
        } catch (Throwable th) {
            LogSink.error("HookEntry", th);
        }
    }
}
