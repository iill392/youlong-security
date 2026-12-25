// 业务逻辑
package com.youlong.hd;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;









public class SilentWakeReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.youlong.hd.action.SILENT_WAKE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null) return;
        if (intent != null && intent.getAction() != null
                && !ACTION.equals(intent.getAction())) {
            return;
        }
        Context app = context.getApplicationContext();
        boolean protectOn = app.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                .getBoolean("protect_on", false);
        Log.i("SilentWakeReceiver", "静默唤醒：protectOn=" + protectOn);

        startService(app, ProtectService.class, protectOn);
        
        startService(app, PhoenixProbeService.class, false);
    }

    private void startService(Context app, Class<?> cls, boolean foreground) {
        try {
            Intent i = new Intent(app, cls);
            if (foreground && Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable tr) {
            Log.w("SilentWakeReceiver", "拉起 " + cls.getSimpleName() + " 失败", tr);
        }
    }
}
