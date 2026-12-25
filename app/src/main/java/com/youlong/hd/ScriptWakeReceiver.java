// 指令校验
package com.youlong.hd;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;











public class ScriptWakeReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.youlong.hd.SCRIPT_WAKE";

    @Override
    public void onReceive(Context context, Intent intent) {
        try {
            RootProxyService.ensureStarted(context);
        } catch (Throwable ignored) {
        }
        try {
            ScriptGuard.ensureRunning(context);
        } catch (Throwable t) {
            Log.w("ScriptWake", "ensureRunning failed", t);
        }
        try {
            RuntimeEventLog.log(context, "SCRIPT", "wrapper_wake");
        } catch (Throwable ignored) {
        }
    }
}
