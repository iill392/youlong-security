// 业务逻辑
package com.youlong.hd;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;





public class RuntimeEventReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.youlong.hd.action.RUNTIME_EVENT";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        String event = intent.getStringExtra("event");
        String detail = intent.getStringExtra("detail");
        if (event == null || event.isEmpty()) event = "事件";
        RuntimeEventLog.log(context, "UI", event + (detail == null || detail.isEmpty() ? "" : "（" + detail + "）"));
    }
}
