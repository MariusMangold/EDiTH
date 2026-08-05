package de.messplan.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public class LogoStateReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        int state = intent.getIntExtra(
                LogoStateManager.EXTRA_STATE,
                LogoStateManager.STATE_BLACK
        );
        LogoStateManager.applyState(context, state, false);
    }
}
