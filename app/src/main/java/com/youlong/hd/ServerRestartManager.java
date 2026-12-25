// 业务逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.util.Log;

import java.io.File;
import java.util.concurrent.atomic.AtomicBoolean;














public final class ServerRestartManager {

    private static final String TAG = "ServerRestart";
    private static final String PREFS = "shield_prefs";
    private static final String KEY_LAST_APP_VERSION = "last_app_version_code";
    private static final String KEY_PENDING_VERSION = "server_pending_version";
    private static final String KEY_LAST_RESTART_ATTEMPT = "server_restart_last_attempt";
    private static final String KEY_RESTART_FAILURES = "server_restart_failures";
    private static final String KEY_WAIT_FAILURES = "server_wait_failures";
    
    private static final String KEY_REPAIR_COOLDOWN = "server_repair_cooldown_until";
    private static final long REPAIR_COOLDOWN_MS = 30 * 60_000L;
    private static final String MARKER_NAME = "server_version";
    private static final long RESTART_RETRY_BACKOFF_MS = 60_000L;
    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);

    private ServerRestartManager() {
    }

    public static void checkAsync(Context context) {
        if (context == null) return;
        if (!RUNNING.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                check(app);
            } catch (Throwable tr) {
                Log.w(TAG, "检查/重启服务端失败", tr);
            } finally {
                RUNNING.set(false);
            }
        }, "ServerRestartManager").start();
    }

    private static void check(Context context) {
        int appVersion = appVersionCode(context);
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int lastVersion = sp.getInt(KEY_LAST_APP_VERSION, -1);
        
        
        if (sp.getBoolean("stellar_activation_in_progress", false)) {
            
            
            
            long started = sp.getLong("activation_started_at", 0L);
            long age = System.currentTimeMillis() - started;
            if (started > 0L && age < 120_000L) {
                Log.i(TAG, "激活进行中，跳过服务端自动重启 age=" + age);
                return;
            }
            sp.edit().putBoolean("stellar_activation_in_progress", false)
                    .remove("activation_started_at").apply();
            Log.w(TAG, "清除过期的 activation_in_progress 标记 age=" + age);
        }
        
        if (SelfDefense.isUserStopped(context)) {
            boolean alreadyLogged = sp.getBoolean("server_stop_skip_logged", false);
            if (!alreadyLogged) {
                sp.edit().remove(KEY_PENDING_VERSION)
                        .remove(KEY_LAST_RESTART_ATTEMPT)
                        .putBoolean("server_stop_skip_logged", true).apply();
                Log.i(TAG, "用户已停止内置特权，跳过版本自动重启");
                RuntimeEventLog.log(context, "AUTO",
                        "用户已停止内置特权，跳过版本自动重启");
            }
            return;
        }
        if (sp.getBoolean("server_stop_skip_logged", false)) {
            sp.edit().remove("server_stop_skip_logged").apply();
        }

        
        
        
        
        if (lastVersion <= 0) {
            String marker0 = readMarker(context);
            boolean oldServer = marker0 != null && !marker0.trim().isEmpty()
                    && !marker0.trim().equals(String.valueOf(appVersion));
            sp.edit()
                    .putInt(KEY_LAST_APP_VERSION, appVersion)
                    .remove(KEY_LAST_RESTART_ATTEMPT)
                    .apply();
            if (!oldServer) {
                sp.edit().remove(KEY_PENDING_VERSION).apply();
                Log.i(TAG, "首次安装，仅记录版本 " + appVersion + "，不重启服务端");
                RuntimeEventLog.log(context, "AUTO",
                        "首次安装，记录版本 " + appVersion + "，不重启服务端");
                return;
            }
            
            
            sp.edit().putInt(KEY_PENDING_VERSION, appVersion).apply();
            Log.i(TAG, "首次记录但检测到旧服务端 marker=" + marker0
                    + "，补重启到 " + appVersion);
            RuntimeEventLog.log(context, "AUTO",
                    "首次记录但旧服务端 marker=" + marker0 + "，补重启到 " + appVersion);
        }

        if (lastVersion != appVersion) {
            
            
            
            sp.edit()
                    .putInt(KEY_LAST_APP_VERSION, appVersion)
                    .putInt(KEY_PENDING_VERSION, appVersion)
                    .remove(KEY_LAST_RESTART_ATTEMPT)
                    .commit();
            Log.i(TAG, "检测到版本变化: " + lastVersion + " -> " + appVersion
                    + "，准备重启旧 Stellar 服务端");
            RuntimeEventLog.log(context, "AUTO",
                    "检测到 App 版本变化 " + lastVersion + " -> " + appVersion
                            + "，准备重启旧 Stellar 服务端");
        }

        int pending = sp.getInt(KEY_PENDING_VERSION, 0);
        String marker = readMarker(context);
        
        
        
        
        
        if (marker != null && marker.trim().equals(String.valueOf(appVersion))) {
            
            sp.edit().remove(KEY_REPAIR_COOLDOWN).apply();
            if (pending != 0) {
                sp.edit()
                        .remove(KEY_PENDING_VERSION)
                        .remove(KEY_LAST_RESTART_ATTEMPT)
                        .apply();
                Log.i(TAG, "服务端版本已匹配: " + appVersion + "，清除 pending");
                RuntimeEventLog.log(context, "AUTO", "服务端版本已匹配 " + appVersion + "，无需重启");
            }
            return;
        }

        if (pending == 0) {
            
            
            if (marker != null && !marker.trim().isEmpty()
                    && !marker.trim().equals(String.valueOf(appVersion))) {
                
                
                
                long repairUntil = sp.getLong(KEY_REPAIR_COOLDOWN, 0L);
                if (ServerRestartPolicy.inRepairCooldown(System.currentTimeMillis(), repairUntil)) {
                    Log.i(TAG, "修复提示冷却中，跳过补重启");
                    return;
                }
                if (repairUntil > 0L) sp.edit().remove(KEY_REPAIR_COOLDOWN).apply();
                pending = appVersion;
                sp.edit().putInt(KEY_PENDING_VERSION, pending)
                        .remove(KEY_LAST_RESTART_ATTEMPT).commit();
                RuntimeEventLog.log(context, "AUTO",
                        "服务端 marker=" + marker + " 与 App=" + appVersion + " 不一致，补重启");
            } else {
                return;
            }
        }

        
        
        long now = System.currentTimeMillis();
        long lastAttempt = sp.getLong(KEY_LAST_RESTART_ATTEMPT, 0L);
        if (lastAttempt > 0L && now - lastAttempt < RESTART_RETRY_BACKOFF_MS) {
            Log.i(TAG, "服务端重启仍在退避期，跳过本次");
            return;
        }
        sp.edit().putLong(KEY_LAST_RESTART_ATTEMPT, now).apply();

        Log.i(TAG, "服务端需要重启: marker=" + marker + ", expected=" + appVersion);
        boolean connected = false;
        for (int i = 0; i < 20; i++) {
            if (StellarUtils.isStellarAvailable()) {
                connected = true;
                break;
            }
            sleep(500);
        }
        if (!connected) {
            
            
            
            int waits = sp.getInt(KEY_WAIT_FAILURES, 0) + 1;
            sp.edit().putInt(KEY_WAIT_FAILURES, waits).apply();
            Log.w(TAG, "旧服务端 Binder 不可用（第 " + waits + " 次），等待下次启动/守护自启后重试");
            RuntimeEventLog.log(context, "AUTO",
                    "服务端需要重启，但旧服务端 Binder 不可用（第 " + waits + " 次）");
            if (waits >= 5) {
                sp.edit().remove(KEY_PENDING_VERSION)
                        .remove(KEY_LAST_RESTART_ATTEMPT)
                        .remove(KEY_WAIT_FAILURES)
                        
                        
                        
                        .putLong(KEY_REPAIR_COOLDOWN,
                                System.currentTimeMillis() + REPAIR_COOLDOWN_MS)
                        .apply();
                Log.w(TAG, "多次等待旧服务端失败，停止自动重启并进入冷却");
                RuntimeEventLog.log(context, "AUTO",
                        "内置特权长时间未恢复，已停止自动重启并进入冷却");
            }
            return;
        }
        sp.edit().remove(KEY_WAIT_FAILURES).apply();

        
        
        
        
        for (int i = 0; i < 10; i++) {
            String markerNow = readMarker(context);
            if (markerNow != null
                    && markerNow.trim().equals(String.valueOf(appVersion))) {
                sp.edit()
                        .remove(KEY_PENDING_VERSION)
                        .remove(KEY_LAST_RESTART_ATTEMPT)
                        .apply();
                Log.i(TAG, "服务端启动后 marker 已匹配 " + appVersion + "，取消重启");
                RuntimeEventLog.log(context, "AUTO",
                        "服务端启动后版本已匹配 " + appVersion + "，取消重启");
                return;
            }
            sleep(300);
        }

        if (SelfDefense.isUserStopped(context)) {
            Log.i(TAG, "开始重启前用户已停止内置特权，取消版本重启");
            return;
        }
        RuntimeEventLog.log(context, "AUTO",
                "旧服务端 Binder 可用，开始自动重启（目标 versionCode=" + appVersion + "）");
        if (!restartServer(context)) {
            Log.w(TAG, "重启命令未成功发出");
            RuntimeEventLog.log(context, "AUTO", "服务端自动重启命令发送失败");
            recordVersionRestartFailure(context, sp, appVersion);
            return;
        }

        
        
        
        
        boolean confirmed = false;
        for (int i = 0; i < 12; i++) {
            sleep(500);
            if (!StellarUtils.isStellarAvailable()) continue;
            String markerAfter = readMarker(context);
            String probe = StellarUtils.runCommand("echo yl_server_ok", 2500, false);
            if (ServerRestartPolicy.launchConfirmed(markerAfter, appVersion, probe)) {
                confirmed = true;
                break;
            }
        }
        if (confirmed) {
            sp.edit().remove(KEY_PENDING_VERSION)
                    .remove(KEY_LAST_RESTART_ATTEMPT)
                    .remove(KEY_RESTART_FAILURES)
                    .remove(KEY_REPAIR_COOLDOWN)
                    .apply();
            Log.i(TAG, "服务端自动重启完成，Binder/命令均正常: " + appVersion);
            RuntimeEventLog.log(context, "AUTO", "服务端自动重启完成，新版本=" + appVersion);
            return;
        }

        recordVersionRestartFailure(context, sp, appVersion);
    }

    private static void recordVersionRestartFailure(
            Context context, SharedPreferences sp, int appVersion) {
        int failures = sp.getInt(KEY_RESTART_FAILURES, 0) + 1;
        sp.edit().putInt(KEY_RESTART_FAILURES, failures).apply();
        if (failures >= 3) {
            sp.edit().remove(KEY_PENDING_VERSION)
                    .remove(KEY_LAST_RESTART_ATTEMPT)
                    .remove(KEY_RESTART_FAILURES)
                    
                    .putLong(KEY_REPAIR_COOLDOWN,
                            System.currentTimeMillis() + REPAIR_COOLDOWN_MS)
                    .apply();
            Log.w(TAG, "服务端连续 " + failures + " 次重启后仍不可用，停止自动重启");
            RuntimeEventLog.log(context, "AUTO",
                    "服务端连续 " + failures + " 次重启失败，需要用户重新激活内置特权");
            return;
        }
        Log.w(TAG, "服务端重启后仍不可用（第 " + failures + " 次），保留 pending 稍后重试");
        RuntimeEventLog.log(context, "AUTO",
                "服务端重启后仍不可用（第 " + failures + " 次），稍后自动重试");
    }

    private static boolean restartServer(Context context) {
        try {
            if (SelfDefense.isUserStopped(context)) return false;
            ApplicationInfo ai = context.getApplicationInfo();
            String lib = new File(ai.nativeLibraryDir, "libstellar.so").getAbsolutePath();
            if (!new File(lib).isFile()) {
                Log.w(TAG, "libstellar.so 不存在: " + lib);
                return false;
            }
            
            try {
                String detached = RootProxy.restartServerDetached(lib);
                Log.i(TAG, "独立重启输出: " + detached);
                RuntimeEventLog.log(context, "AUTO",
                        "独立重启服务端输出=" + (detached == null ? "null" : detached.trim()));
                if (detached != null && detached.contains("YL_SERVER_RESTARTED")) {
                    return true;
                }
            } catch (Throwable t) {
                RuntimeEventLog.log(context, "AUTO", "独立重启失败: " + t);
            }
            
            
            
            
            
            String apkPath = context.getApplicationInfo().sourceDir;
            String launch = "YL_SERVER_NAME=sysd nohup setsid \"" + lib + "\" --apk=\""
                    + apkPath + "\" --restart >/dev/null 2>&1 & ";
            String command =
                    "for f in /data/local/tmp/youlong_stellar_server.pid "
                            + "/data/local/tmp/youlong/stellar_server.pid "
                            + "/sdcard/Android/data/com.youlong.hd/files/stellar_server.pid; do "
                            + "if [ -f \"$f\" ]; then p=$(cat \"$f\" 2>/dev/null); "
                            
                            
                            + "if [ -n \"$p\" ] && [ \"$p\" != \"$$\" ] "
                            + "&& tr '\\000' ' ' < \"/proc/$p/cmdline\" 2>/dev/null | grep -Eq 'youlong_server|sysd|stellar_server'; "
                            + "then kill -9 \"$p\" 2>/dev/null; fi; fi; done; "
                            + "sleep 1; " + launch
                            + "echo SERVER_RESTARTED";
            String out = StellarUtils.runCommand(command, 8000);
            Log.i(TAG, "服务端重启命令输出: " + out);
            
            
            return out != null && out.contains("SERVER_RESTARTED");
        } catch (Throwable tr) {
            Log.w(TAG, "执行服务端重启命令失败", tr);
            return false;
        }
    }

    private static int appVersionCode(Context context) {
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                return (int) pi.getLongVersionCode();
            }
            return pi.versionCode;
        } catch (Throwable tr) {
            return -1;
        }
    }

    private static String readMarker(Context context) {
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) return null;
            File f = new File(dir, MARKER_NAME);
            if (!f.isFile()) return null;
            return readText(f);
        } catch (Throwable tr) {
            return null;
        }
    }

    private static String readText(File file) {
        try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), 128)];
            int n = in.read(buf);
            if (n <= 0) return "";
            return new String(buf, 0, n, "UTF-8");
        } catch (Throwable tr) {
            return null;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
