package com.lyl.nojump.ui;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;
import com.lyl.nojump.core.K;
import com.lyl.nojump.data.MirrorMerge;
import com.lyl.nojump.data.RulesRepo;

/* JADX INFO: loaded from: classes.dex */
public class BridgeActivity extends Activity {
    @Override // android.app.Activity
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        String stringExtra = getIntent().getStringExtra(K.EXTRA_SNAPSHOT);
        if (stringExtra != null && stringExtra.startsWith("{")) {
            // 这是 Hook 侧在每次规则 op 之后推回的整份快照，同样不带 App 侧的包分组。
            // 直接覆盖会让 drain 期间每发一条 OP_ADD 就抹一次 group（C3 失配 → 包删不掉）。
            // 合并只在 App 独有字段上生效，其余仍以系统侧为准。
            RulesRepo.saveSnapshot(this, MirrorMerge.mergeWithLocal(this, stringExtra));
        }
        String stringExtra2 = getIntent().getStringExtra(K.EXTRA_LOGS);
        if (stringExtra2 != null) {
            RulesRepo.saveLog(this, stringExtra2);
        }
        if (!getIntent().getBooleanExtra(K.EXTRA_QUIET, false)) {
            Toast.makeText(this, "跳转已失效，请重新操作一次", 0).show();
        }
        finish();
    }
}
