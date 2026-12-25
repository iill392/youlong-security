// 特权逻辑
package com.youlong.hd;

import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;



















public final class StellarHealth {

    private static final String TAG = "StellarHealth";
    private static final String ACTION_REQUEST_BINDER = "roro.stellar.intent.action.REQUEST_BINDER";
    private static final String EXTRA_FORCE_RESTART = "force_restart";
    private static final String KEY_LAST_LAUNCH_METHOD = "last_launch_method";
    private static final String REPAIR_CHANNEL_ID = "stellar_repair";
    private static final int REPAIR_NOTIFICATION_ID = 2919;

    private static final Handler HANDLER = new Handler(Looper.getMainLooper());
    private static final Runnable CHECK = new Runnable() {
        @Override
        public void run() {
            check();
        }
    };

    private static Context appContext;
    private static int attempts;
    private static long lastRecoveryAt;
    private static final int MAX_ATTEMPTS = 5;
    private static final long RETRY_INTERVAL_MS = 15_000L;
    private static boolean recoveryExhausted;
    private static boolean recoveryActive;

    
    public interface RecoveryListener {
        void onRecoveryFailed(Context context, int attempts);
    }

    private static volatile RecoveryListener recoveryListener;

    public static void setRecoveryListener(RecoveryListener listener) {
        recoveryListener = listener;
    }

    
    public static boolean isRecoveryInProgress() {
        Context ctx = appContext;
        return ctx != null && recoveryActive && !recoveryExhausted && attempts <= MAX_ATTEMPTS
                && expectedRunning(ctx);
    }

    public static boolean isRecoveryExhausted() {
        return recoveryExhausted;
    }

    private StellarHealth() {
    }

    
    public static void onBinderDead(Context context) {
        if (context == null) return;
        appContext = context.getApplicationContext();
        recoveryActive = true;
        
        
        schedule(6000L);
        Log.i(TAG, "Binder 断开，6 秒后检查是否需要自动恢复");
    }

    
    public static void onAppStart(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        if (!expectedRunning(app)) return;
        if (isReady()) return;
        appContext = app;
        attempts = 0;
        recoveryExhausted = false;
        recoveryActive = true;
        lastRecoveryAt = 0L;
        schedule(5000L);
        Log.i(TAG, "App 启动时发现内置特权未连接，准备自动恢复");
    }

    
    public static void onBinderRestored(Context context) {
        HANDLER.removeCallbacks(CHECK);
        attempts = 0;
        recoveryExhausted = false;
        recoveryActive = false;
        lastRecoveryAt = 0L;
        Log.i(TAG, "Binder 已恢复，停止自动恢复看门狗");
        if (context != null) {
            RuntimeEventLog.log(context, "AUTO", "内置特权 Binder 已恢复");
            
            
            
            try {
                WhitelistActivity.syncToStellarAsync(context);
            } catch (Throwable ignored) {
            }
        }
    }

    private static void schedule(long delayMs) {
        HANDLER.removeCallbacks(CHECK);
        HANDLER.postDelayed(CHECK, delayMs);
    }

    private static void check() {
        Context ctx = appContext;
        if (ctx == null) return;
        if (isReady()) {
            attempts = 0;
            recoveryExhausted = false;
            recoveryActive = false;
            lastRecoveryAt = 0L;
            RuntimeEventLog.log(ctx, "AUTO", "内置特权 Binder 已恢复（看门狗确认）");
            return;
        }
        
        
        
        try {
            android.content.SharedPreferences sp = StellarUtils.managerPrefs(ctx);
            if (sp == null) {
                schedule(RETRY_INTERVAL_MS);
                return;
            }
            boolean activation = sp.getBoolean("activation_in_progress", false);
            if (activation) {
                long started = sp.getLong("activation_started_at", 0L);
                long age = System.currentTimeMillis() - started;
                if (started > 0L && age < 120_000L) {
                    Log.i(TAG, "激活流程进行中，看门狗延后 age=" + age);
                    schedule(10_000L);
                    return;
                }
                
                sp.edit().putBoolean("activation_in_progress", false)
                        .remove("activation_started_at").apply();
                Log.w(TAG, "清除过期的 activation_in_progress 标记 age=" + age);
            }
        } catch (Throwable ignored) {
        }
        if (!expectedRunning(ctx)) {
            recoveryActive = false;
            Log.i(TAG, "上次未成功激活过内置特权，停止自动恢复");
            return;
        }
        if (attempts >= MAX_ATTEMPTS) {
            if (recoveryExhausted) return;
            recoveryExhausted = true;
            recoveryActive = false;
            Log.w(TAG, "内置特权自动恢复已尝试 " + MAX_ATTEMPTS + " 次仍未连上，停止本轮重试");
            RuntimeEventLog.log(ctx, "AUTO",
                    "内置特权自动恢复 " + MAX_ATTEMPTS + " 次失败，已停止重试");
            RecoveryListener l = recoveryListener;
            if (l != null) {
                try {
                    l.onRecoveryFailed(ctx, MAX_ATTEMPTS);
                } catch (Throwable tr) {
                    Log.w(TAG, "恢复失败回调异常", tr);
                }
            }
            return;
        }

        long now = System.currentTimeMillis();
        if (now - lastRecoveryAt < 10_000L) {
            schedule(10_000L);
            return;
        }
        lastRecoveryAt = now;
        attempts++;

        try {
            Intent intent = new Intent(ACTION_REQUEST_BINDER);
            intent.setPackage(ctx.getPackageName());
            intent.putExtra(EXTRA_FORCE_RESTART, true);
            ctx.sendBroadcast(intent);
            Log.i(TAG, "已请求内置管理器强制重启服务端（第 " + attempts + "/" + MAX_ATTEMPTS + " 次）");
            RuntimeEventLog.log(ctx, "AUTO",
                    "内置特权掉线，请求自动恢复（第 " + attempts + "/" + MAX_ATTEMPTS + " 次）");
        } catch (Throwable tr) {
            Log.w(TAG, "请求自动恢复失败", tr);
        }

        
        schedule(RETRY_INTERVAL_MS);
    }

    private static boolean isReady() {
        try {
            return StellarUtils.isStellarAvailable();
        } catch (Throwable tr) {
            return false;
        }
    }

    private static boolean expectedRunning(Context context) {
        try {
            if (SelfDefense.isUserStopped(context)) return false;
            
            android.content.SharedPreferences sp = StellarUtils.managerPrefs(context);
            if (sp == null) return false;
            String method = sp.getString(KEY_LAST_LAUNCH_METHOD, "UNKNOWN");
            return "ADB".equals(method) || "ROOT".equals(method);
        } catch (Throwable tr) {
            return false;
        }
    }

    



    public static void showRepairNotification(Context context) {
        if (context == null) return;
        try {
            NotificationManager nm = (NotificationManager)
                    context.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        REPAIR_CHANNEL_ID, "内置特权恢复",
                        NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("内置特权掉线后的恢复提示");
                nm.createNotificationChannel(ch);
            }
            Intent open = new Intent();
            open.setClassName(context.getPackageName(), "roro.stellar.manager.MainActivity");
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(context, 0x5A4, open,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M
                            ? PendingIntent.FLAG_IMMUTABLE : 0));
            androidx.core.app.NotificationCompat.Builder b =
                    new androidx.core.app.NotificationCompat.Builder(context, REPAIR_CHANNEL_ID)
                            .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                            .setContentTitle("内置特权未恢复")
                            .setContentText("请打开并重新配对无线调试（断/开一次即可）")
                            .setStyle(new androidx.core.app.NotificationCompat.BigTextStyle()
                                    .bigText("内置特权多次自动恢复失败。请点击打开内置特权服务，"
                                            + "断开无线调试后重新配对一次即可恢复。"))
                            .setPriority(androidx.core.app.NotificationCompat.PRIORITY_HIGH)
                            .setAutoCancel(true)
                            
                            .setOnlyAlertOnce(true)
                            .setContentIntent(pi)
                            .addAction(0, "重新配对", pi);
            nm.notify(REPAIR_NOTIFICATION_ID, b.build());
            Log.i(TAG, "已提示用户重新配对内置特权");
        } catch (Throwable tr) {
            Log.w(TAG, "显示重新配对通知失败", tr);
        }
    }

    
    
    
    
    private static int consecutiveCommandTimeouts;
    private static long lastForcedRestartAt;
    private static final long FORCED_RESTART_COOLDOWN_MS = 120_000L;

    
    public static synchronized void noteCommandTimeout() {
        consecutiveCommandTimeouts++;
        if (consecutiveCommandTimeouts < 3) return;
        consecutiveCommandTimeouts = 0;
        Context ctx = appContext;
        if (ctx == null || !expectedRunning(ctx)) return;
        long now = System.currentTimeMillis();
        if (now - lastForcedRestartAt < FORCED_RESTART_COOLDOWN_MS) return;
        lastForcedRestartAt = now;
        Log.w(TAG, "连续 3 次命令超时，判定服务端卡死，请求强制重启");
        RuntimeEventLog.log(ctx, "AUTO", "内置特权命令连续超时，已请求强制重启服务端");
        try {
            Intent intent = new Intent(ACTION_REQUEST_BINDER);
            intent.setPackage(ctx.getPackageName());
            intent.putExtra(EXTRA_FORCE_RESTART, true);
            ctx.sendBroadcast(intent);
        } catch (Throwable tr) {
            Log.w(TAG, "请求强制重启失败", tr);
        }
    }

    
    public static synchronized void noteCommandSuccess() {
        consecutiveCommandTimeouts = 0;
    }

    
    public static void attach(Context context) {
        if (context != null) appContext = context.getApplicationContext();
    }
}
