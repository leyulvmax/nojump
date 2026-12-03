package com.lyl.nojump.hook;

import android.content.Intent;
import android.os.SystemClock;
import com.lyl.nojump.core.Decision;
import com.lyl.nojump.core.K;

/* JADX INFO: loaded from: classes.dex */
public final class Router {
    private Router() {
    }

    public static Intent buildConfirm(String str, Decision decision, String str2, String str3, String str4, String str5, boolean z, int i) {
        try {
            Intent intent = new Intent();
            intent.setClassName(K.OWN, K.CONFIRM);
            intent.putExtra(K.EXTRA_TOKEN, str);
            intent.putExtra(K.EXTRA_MODE, decision.action);
            intent.putExtra(K.EXTRA_REASON, decision.reason);
            intent.putExtra(K.EXTRA_CALLER_PKG, str2);
            intent.putExtra(K.EXTRA_TARGET_PKG, str3);
            intent.putExtra(K.EXTRA_HOST, str4);
            intent.putExtra(K.EXTRA_ACT, decision.act);
            intent.putExtra(K.EXTRA_URI, str5);
            intent.putExtra(K.EXTRA_REQUEST_CODE, i);
            // 起点时刻随 Intent 带过去，弹层创建时把差值打到 logcat，量「到底慢在哪一段」
            intent.putExtra(K.EXTRA_T0, SystemClock.elapsedRealtime());
            // NO_ANIMATION | EXCLUDE_FROM_RECENTS：不要系统那套 App 切换转场
            //（转场跑完窗口才真正亮，正是「弹得慢」的来源），弹层的进出场由 ConfirmActivity 自己画。
            intent.addFlags(8454144);
            // 只用 NEW_TASK。之前还带了 MULTIPLE_TASK，于是每次都要新建一个任务、
            // 再把整个任务提到前台 —— 多一层任务切换和转场开销。
            intent.addFlags(268435456);
            return intent;
        } catch (Throwable unused) {
            return null;
        }
    }
}
