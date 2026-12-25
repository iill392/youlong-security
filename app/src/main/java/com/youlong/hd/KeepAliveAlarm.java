// 守护逻辑
package com.youlong.hd;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

























public final class KeepAliveAlarm {

    private static final String TAG = "KeepAliveAlarm";

    
    public static final String ACTION_KEEPALIVE = "com.youlong.hd.KEEPALIVE_ALARM";

    
    private static final int REQ_EXACT = 0x5A9;
    
    private static final int REQ_LEGACY = 0;

    
    private static final long INTERVAL_MS = 120_000L;

    private KeepAliveAlarm() {}

    
    public static boolean anyTriggerOn(Context ctx) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE);
            return sp.getBoolean("protect_on", false)
                    || sp.getBoolean("shake_trigger_on", false)
                    || sp.getBoolean("volume_trigger_on", false)
                    
                    || sp.getBoolean("auto_block_on", true);
        } catch (Throwable tr) {
            return false;
        }
    }

    



    public static void scheduleFast(Context ctx, long delayMs) {
        if (!anyTriggerOn(ctx)) return;
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        try {
            long triggerAt = SystemClock.elapsedRealtime() + Math.max(5_000L, delayMs);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt,
                        buildPendingIntent(ctx));
            } else {
                am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, buildPendingIntent(ctx));
            }
            Log.i(TAG, "补一次保活闹钟（" + delayMs + "ms 后）");
        } catch (Throwable tr) {
            Log.w(TAG, "补保活闹钟失败", tr);
        }
    }

    
    public static void schedule(Context ctx) {
        if (!anyTriggerOn(ctx)) {
            cancel(ctx);
            return;
        }
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;

        PendingIntent pi = buildPendingIntent(ctx);
        long triggerAt = SystemClock.elapsedRealtime() + INTERVAL_MS;

        
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            } else {
                am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            }
            Log.i(TAG, "保活闹钟已排定（精确，2 分钟后）");
            return;
        } catch (SecurityException se) {
            Log.w(TAG, "无精确闹钟权限，降级为 allowWhileIdle: " + se.getMessage());
        } catch (Throwable tr) {
            Log.w(TAG, "排精确闹钟失败，降级: " + tr.getMessage());
        }

        
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            }
            Log.i(TAG, "保活闹钟已排定（allowWhileIdle 降级）");
        } catch (Throwable tr) {
            Log.e(TAG, "排保活闹钟失败", tr);
        }
    }

    
    public static void cancel(Context ctx) {
        try {
            AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            am.cancel(buildPendingIntent(ctx));
            
            Intent legacy = new Intent(ctx, KeepAliveReceiver.class);
            PendingIntent legacyPi = PendingIntent.getBroadcast(ctx, REQ_LEGACY, legacy,
                    PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE);
            if (legacyPi != null) {
                am.cancel(legacyPi);
                legacyPi.cancel();
            }
            Log.i(TAG, "保活闹钟已取消");
        } catch (Throwable tr) {
            Log.w(TAG, "取消保活闹钟失败", tr);
        }
    }

    private static PendingIntent buildPendingIntent(Context ctx) {
        Intent i = new Intent(ctx, KeepAliveReceiver.class);
        i.setAction(ACTION_KEEPALIVE);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        return PendingIntent.getBroadcast(ctx, REQ_EXACT, i, flags);
    }
}
