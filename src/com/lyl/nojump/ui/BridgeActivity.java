package com.lyl.nojump.ui;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;
import com.lyl.nojump.core.K;
import com.lyl.nojump.data.RulesRepo;

/* JADX INFO: loaded from: classes.dex */
public class BridgeActivity extends Activity {
    @Override // android.app.Activity
    protected void onCreate(Bundle bundle) {
        super.onCreate(bundle);
        String stringExtra = getIntent().getStringExtra(K.EXTRA_SNAPSHOT);
        if (stringExtra != null && stringExtra.startsWith("{")) {
            RulesRepo.saveSnapshot(this, stringExtra);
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
