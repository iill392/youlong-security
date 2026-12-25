// 界面逻辑
package com.youlong.hd;

import android.content.Context;
import android.os.PowerManager;











public final class ScreenState {

    private static final long TTL_MS = 2000L;

    private static volatile long sLastCheckAt = 0L;
    private static volatile boolean sLastOn = true;

    private ScreenState() {
    }

    
    public static boolean isScreenOn(Context context) {
        long now = System.currentTimeMillis();
        long lastAt = sLastCheckAt;
        if (lastAt != 0L && now - lastAt < TTL_MS && now >= lastAt) {
            return sLastOn;
        }
        boolean on = true;
        try {
            android.content.Context app = context == null ? null : context.getApplicationContext();
            if (app == null) app = context;
            PowerManager pm = app == null ? null
                    : (PowerManager) app.getSystemService(Context.POWER_SERVICE);
            if (pm != null) on = pm.isInteractive();
        } catch (Throwable ignored) {
        }
        sLastOn = on;
        sLastCheckAt = now;
        return on;
    }

    
    public static void setScreenOn(boolean on) {
        sLastOn = on;
        sLastCheckAt = System.currentTimeMillis();
    }
}
