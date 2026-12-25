// 守护逻辑
package com.youlong.hd;

import android.app.ActivityManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.PowerManager;
import android.util.Log;

import androidx.core.content.ContextCompat;

















public class KeepAliveReceiver extends BroadcastReceiver {

    private static final String TAG = "KeepAliveReceiver";

    
    private static volatile long sLastServiceStartAt = 0L;
    private static final long SERVICE_START_MIN_INTERVAL_MS = 8_000L;

    @Override
    public void onReceive(Context context, Intent intent) {
        
        
        boolean forceProbe = intent != null
                && SelfDefenseReviveReceiver.ACTION_REVIVE.equals(intent.getAction());
        startGuard(context, forceProbe);
    }

    





    static void startGuard(Context context) {
        startGuard(context, false);
    }

    static void startGuard(Context context, boolean forceProbe) {
        SharedPreferences prefs = context.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE);
        boolean protectOn = prefs.getBoolean("protect_on", false);
        boolean shakeOn = prefs.getBoolean("shake_trigger_on", false);
        boolean volumeOn = prefs.getBoolean("volume_trigger_on", false);
        
        boolean autoBlockOn = prefs.getBoolean("auto_block_on", true);

        
        if (!protectOn && !shakeOn && !volumeOn && !autoBlockOn) {
            Log.i(TAG, "守护已全部关闭，保活闹钟不再续期");
            KeepAliveAlarm.cancel(context);
            return;
        }

        PowerManager.WakeLock wl = null;
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wl = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG + ":alarm");
                wl.acquire(10_000L);
            }
        } catch (Throwable ignored) {}

        try {
            
            KeepAliveAlarm.schedule(context);

            
            
            
            
            boolean fresh = System.currentTimeMillis() - sLastServiceStartAt
                    >= SERVICE_START_MIN_INTERVAL_MS;
            boolean startedAny = false;
            boolean probeStarted = false;

            
            if (!isServiceRunning(context, ProtectService.class) && fresh) {
                Log.w(TAG, "ProtectService 已停止，自动重启...");
                try {
                    if (protectOn) {
                        ContextCompat.startForegroundService(context,
                                new Intent(context, ProtectService.class));
                    } else {
                        context.startService(new Intent(context, ProtectService.class));
                    }
                    startedAny = true;
                } catch (Throwable tr) {
                    Log.w(TAG, "拉起 ProtectService 失败", tr);
                }
            }

            
            if (protectOn) {
                if (!isServiceRunning(context, ForegroundService.class) && fresh) {
                    Log.w(TAG, "ForegroundService 已停止，自动重启...");
                    try {
                        ContextCompat.startForegroundService(context,
                                new Intent(context, ForegroundService.class));
                        startedAny = true;
                    } catch (Throwable tr) {
                        
                        Log.w(TAG, "拉起 ForegroundService 失败", tr);
                    }
                }
            } else {
                try {
                    context.stopService(new Intent(context, ForegroundService.class));
                } catch (Throwable ignored) {}
            }
            
            
            
            
            if (protectOn || autoBlockOn) {
                
                
                boolean stellarReady;
                try {
                    stellarReady = StellarUtils.isStellarAvailable()
                            && StellarUtils.hasStellarPermission();
                } catch (Throwable t) {
                    stellarReady = false;
                }
                
                
                
                
                
                
                boolean probeMissing = forceProbe
                        || !isServiceRunning(context, PhoenixProbeService.class)
                        || !probeAlive(context);
                
                
                
                
                
                if (stellarReady && serverVersionMatches(context) && probeMissing
                        && (forceProbe || fresh) && !stellarUserStopped(context)) {
                    Log.w(TAG, "PhoenixProbeService 已停止，自动重启...");
                    try {
                        context.startService(new Intent(context, PhoenixProbeService.class));
                        startedAny = true;
                        probeStarted = true;
                    } catch (Throwable ignored) {
                    }
                }
                
                
                
                if (!probeStarted && !stellarUserStopped(context) && privilegeWanted(context)) {
                    KeepAliveAlarm.scheduleFast(context, 20_000L);
                }
            }
            if (startedAny) sLastServiceStartAt = System.currentTimeMillis();
            else if (!isServiceRunning(context, ProtectService.class)
                    || !isServiceRunning(context, PhoenixProbeService.class)) {
                
                
                
                Log.w(TAG, "服务没起来（可能被后台限制），20 秒后补一次");
                KeepAliveAlarm.scheduleFast(context, 20_000L);
            }
        } catch (Throwable tr) {
            Log.e(TAG, "保活唤醒处理失败", tr);
        } finally {
            if (wl != null && wl.isHeld()) {
                try { wl.release(); } catch (Throwable ignored) {}
            }
        }
    }

    
    private static boolean privilegeWanted(Context ctx) {
        try {
            android.content.SharedPreferences sp = StellarUtils.managerPrefs(ctx);
            if (sp == null) return false;
            String m = sp.getString("last_launch_method", "UNKNOWN");
            return "ADB".equals(m) || "ROOT".equals(m);
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static boolean stellarUserStopped(Context ctx) {
        return SelfDefense.isUserStopped(ctx);
    }

    






    private static boolean serverVersionMatches(Context ctx) {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            long app = android.os.Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
            java.io.File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return false;
            java.io.File f = new java.io.File(dir, "server_version");
            if (!f.isFile()) return false;
            byte[] buf = new byte[(int) Math.min(f.length(), 64)];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int n = in.read(buf);
                if (n <= 0) return false;
                return new String(buf, 0, n, "UTF-8").trim().equals(String.valueOf(app));
            }
        } catch (Throwable t) {
            return false;
        }
    }

    




    private static boolean probeAlive(Context ctx) {
        try {
            java.io.File dir = ctx.getExternalFilesDir(null);
            if (dir == null) return false;
            java.io.File hb = new java.io.File(dir, "probe_heartbeat");
            return hb.exists() && System.currentTimeMillis() - hb.lastModified() < 90_000L;
        } catch (Throwable t) {
            return false;
        }
    }

    




    static void ensureProbe(Context ctx) {
        try {
            if (stellarUserStopped(ctx)) return;
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) return;
            if (!serverVersionMatches(ctx)) return;
            if (isServiceRunning(ctx, PhoenixProbeService.class) && probeAlive(ctx)) return;
            ctx.startService(new Intent(ctx, PhoenixProbeService.class));
        } catch (Throwable ignored) {
        }
    }

    private static boolean isServiceRunning(Context ctx, Class<?> serviceClass) {
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                for (ActivityManager.RunningServiceInfo s : am.getRunningServices(Integer.MAX_VALUE)) {
                    if (serviceClass.getName().equals(s.service.getClassName())) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
