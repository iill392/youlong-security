// 特权逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.util.concurrent.atomic.AtomicInteger;












public final class PhoenixProxyController {

    private static final String TAG = "PhoenixProxy";
    public static final String PHOENIX_PKG = "com.phoenix.host";
    
    private static final String[] PHOENIX_PKGS = {
            "com.phoenix.host",
            "com.nightjar.core",
            "com.nightjars.helix",
            "com.phoenix.host.pro",
            "com.phoenix.host.pro2"
    };
    private static final String WD_FLAG = "/data/local/tmp/.youlong_phoenix_wd_v4";
    private static final String WD_LOG = "/data/local/tmp/.youlong_phoenix_wd_v4.log";
    private static final String OLD_WD_FLAG_V3 = "/data/local/tmp/.youlong_phoenix_wd_v3";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicInteger RETRY = new AtomicInteger(0);
    private static volatile boolean retryScheduled = false;

    private PhoenixProxyController() {}

    public static boolean isPhoenixInstalled(Context context) {
        if (context == null) return false;
        for (String pkg : PHOENIX_PKGS) {
            try {
                context.getPackageManager().getPackageInfo(pkg, 0);
                return true;
            } catch (PackageManager.NameNotFoundException ignored) {
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    
    public static void ensureStarted(Context context) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        if (app == null) return;
        
        
        

        
        
        if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
            Log.i(TAG, "Stellar 尚未就绪，延迟启动 ADB 代理");
            scheduleRetry(app);
            return;
        }

        try {
            
            
            
            Intent i = new Intent(app, PhoenixProbeService.class);
            app.startService(i);
        } catch (Throwable tr) {
            Log.w(TAG, "启动代理服务失败", tr);
        }
        startShellWatchdog(app);
    }

    private static void scheduleRetry(Context context) {
        if (retryScheduled) return;
        if (RETRY.incrementAndGet() > 30) {
            Log.i(TAG, "Stellar 长时间未就绪，停止自动重试；打开 App 会重新尝试");
            return;
        }
        retryScheduled = true;
        MAIN.postDelayed(() -> {
            retryScheduled = false;
            ensureStarted(context);
        }, 3000);
    }

    


















    public static void startShellWatchdog(Context context) {
        
        SelfDefense.ensureRunning(context);
    }

    


    private static void startInlineLegacyWatchdog(Context context) {
        try {
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                Log.i(TAG, "Stellar 未就绪，暂不启动 watchdog");
                return;
            }
            final String pkg = context.getPackageName();
            final String ND = "/data/local/tmp/.sysd";
            final String script = ND + "/wd";
            final String log = ND + "/wd.log";
            java.io.File dir = context.getExternalFilesDir(null);
            final String hb = (dir == null
                    ? "/storage/emulated/0/Android/data/" + pkg + "/files"
                    : dir.getAbsolutePath()) + "/probe_heartbeat";
            String prep = "ND='" + ND + "'; mkdir -p \"$ND/lib/arm64\"; "
                    + "APK=$(pm path " + pkg + " | sed -n 's/^package://p' | head -1); "
                    + "[ -n \"$APK\" ] || exit 1; "
                    + "LIBDIR=$(dirname \"$APK\")/lib/arm64; "
                    + "cp -f \"$LIBDIR\"/*.so \"$ND/lib/arm64\"/ 2>/dev/null; "
                    + "cp -f \"$LIBDIR/libstellar.so\" \"$ND/libstellar.so\" 2>/dev/null; "
                    + "ln -sf \"$APK\" \"$ND/core.apk\"; "
                    + "chmod 755 \"$ND/libstellar.so\" \"$ND/lib/arm64\"/*.so 2>/dev/null; echo SYS_PREP";
            try { StellarUtils.runCommand(prep, 8000); } catch (Throwable ignored) {}
            String body = "#!/system/bin/sh\n"
                    + "ND='" + ND + "'\n"
                    + "for p in $(pgrep -f 'youlong_phoenix_wd' 2>/dev/null); do [ \"$p\" != \"$$\" ] && kill $p 2>/dev/null; done\n"
                    + "for p in $(pgrep -f '/data/local/tmp/.sysd/wd' 2>/dev/null); do [ \"$p\" != \"$$\" ] && kill $p 2>/dev/null; done\n"
                    + "HB='" + hb + "'\n"
                    + "SDIR=$(dirname \"$HB\")\n"
                    + "LAST_REV=0\nLAST_VER=0\nLAST_MIG=0\nCNT=0\n"
                    + "while true; do\n"
                    + "NOW=$(date +%s)\n"
                    + "MT=$(stat -c %Y \"$HB\" 2>/dev/null)\n"
                    + "AGE=99999\n"
                    + "[ -n \"$MT\" ] && AGE=$((NOW - MT))\n"
                    + "PRIV=$(pidof sysd 2>/dev/null)\n"
                    + "[ -z \"$PRIV\" ] && PRIV=$(pidof youlong_server 2>/dev/null)\n"
                    + "if [ -z \"$PRIV\" ] && [ -x \"$ND/libstellar.so\" ]; then\n"
                    + "  APK=$(pm path " + pkg + " | head -1 | cut -d: -f2-); [ -n \"$APK\" ] && ln -sf \"$APK\" \"$ND/core.apk\"\n"
                    + "  if [ -f \"$ND/core.apk\" ]; then\n"
                    + "    YL_SERVER_NAME=sysd nohup \"$ND/libstellar.so\" --apk=\"$ND/core.apk\" >>\"$ND/server.log\" 2>&1 &\n"
                    + "    sleep 2\n"
                    + "    PRIV=$(pidof sysd 2>/dev/null)\n"
                    + "  fi\n"
                    + "fi\n"
                    + "APP_PID=$(pidof " + pkg + " 2>/dev/null)\n"
                    + "if [ -z \"$APP_PID\" ] || [ \"$AGE\" -gt 30 ]; then touch \"$ND/need_neutral\"; fi\n"
                    + "if [ -f \"$ND/need_neutral\" ] && [ -x \"$ND/libstellar.so\" ] && [ $((NOW - LAST_MIG)) -ge 10 ]; then\n"
                    + "  if [ -z \"$(pidof sysd 2>/dev/null)\" ] || [ \"$AGE\" -gt 30 ]; then\n"
                    + "    LAST_MIG=$NOW\n"
                    + "    [ -n \"$PRIV\" ] && kill -9 $PRIV 2>/dev/null\n"
                    + "    APK=$(pm path " + pkg + " | head -1 | cut -d: -f2-); [ -n \"$APK\" ] && ln -sf \"$APK\" \"$ND/core.apk\"\n"
                    + "    sleep 1\n"
                    + "    if [ -f \"$ND/core.apk\" ]; then YL_SERVER_NAME=sysd nohup \"$ND/libstellar.so\" --apk=\"$ND/core.apk\" >>\"$ND/server.log\" 2>&1 & sleep 2; fi\n"
                    + "    PRIV=$(pidof sysd 2>/dev/null)\n"
                    + "  fi\n"
                    + "  if [ -n \"$(pidof sysd 2>/dev/null)\" ] && [ \"$AGE\" -le 30 ]; then rm -f \"$ND/need_neutral\"; fi\n"
                    + "fi\n"
                    + "if [ $((CNT % 6)) -eq 0 ]; then APPV=$(dumpsys package " + pkg
                    + " | sed -n 's/.*versionCode=\\([0-9]*\\).*/\\1/p' | head -1); fi\n"
                    + "CNT=$((CNT+1))\n"
                    + "SRVV=$(cat \"$SDIR/server_version\" 2>/dev/null)\n"
                    + "if [ -n \"$PRIV\" ] && [ -n \"$APPV\" ] && [ -n \"$SRVV\" ] && [ \"$SRVV\" != \"$APPV\" ] && [ $((NOW - LAST_VER)) -ge 30 ]; then\n"
                    + "  LAST_VER=$NOW\n"
                    + "  kill -9 $PRIV 2>/dev/null\n"
                    + "  if [ -x \"$ND/libstellar.so\" ] && [ -f \"$ND/core.apk\" ]; then\n"
                    + "    YL_SERVER_NAME=sysd nohup \"$ND/libstellar.so\" --apk=\"$ND/core.apk\" >>\"$ND/server.log\" 2>&1 &\n"
                    + "  fi\n"
                    + "  sleep 2\n"
                    + "  if [ -n \"$(pidof sysd 2>/dev/null)\" ]; then\n"
                    + "    am force-stop " + pkg + "\n"
                    + "    sleep 1\n"
                    + "    am start-service -n " + pkg + "/.PhoenixProbeService >/dev/null 2>&1\n"
                    + "    am broadcast --user 0 -n " + pkg + "/.SelfDefenseReviveReceiver -a com.youlong.hd.SELF_DEFENSE_REVIVE -f 32 >/dev/null 2>&1\n"
                    + "  fi\n"
                    + "fi\n"
                    + "if [ -n \"$PRIV\" ] && [ ! -f \"$SDIR/stellar_user_stopped\" ] && { [ -z \"$APP_PID\" ] || [ \"$AGE\" -gt 20 ]; } && [ $((NOW - LAST_REV)) -ge 8 ]; then\n"
                    + "  LAST_REV=$NOW\n"
                    + "  pm unsuspend " + pkg + " >/dev/null 2>&1\n"
                    + "  pm enable " + pkg + " >/dev/null 2>&1\n"
                    + "  appops set " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1\n"
                    + "  OUT=$(am start-service -n " + pkg + "/.PhoenixProbeService 2>&1)\n"
                    + "  case \"$OUT\" in *Not*found*)\n"
                    + "    am force-stop " + pkg + "\n"
                    + "    sleep 1\n"
                    + "    am start-service -n " + pkg + "/.PhoenixProbeService >/dev/null 2>&1\n"
                    + "    ;;\n"
                    + "  esac\n"
                    + "  am broadcast --user 0 -n " + pkg + "/.SelfDefenseReviveReceiver -a com.youlong.hd.SELF_DEFENSE_REVIVE -f 32 >/dev/null 2>&1\n"
                    + "fi\n"
                    + "sleep 4\n"
                    + "done\n";
            String escaped = body.replace("'", "'\\''");
            String cmd = "printf '%s' '" + escaped + "' > " + script + "; "
                    + "chmod 755 " + script + "; "
                    + "nohup setsid /system/bin/sh " + script
                    + " >>" + log + " 2>&1 & echo WD_OK";
            String out = StellarUtils.runCommand(cmd, 5000);
            Log.i(TAG, "neutral watchdog: " + out);
        } catch (Throwable tr) {
            Log.w(TAG, "启动中立 watchdog 失败", tr);
        }
    }

    private static void startLegacyShellWatchdog(Context context) {
        try {
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                Log.i(TAG, "Stellar 未就绪，暂不启动 watchdog");
                return;
            }
            final String pkg = context.getPackageName();
            final String script = "/data/local/tmp/.youlong_phoenix_wd_v6.sh";
            final String log = "/data/local/tmp/.youlong_phoenix_wd_v6.log";
            java.io.File dir = context.getExternalFilesDir(null);
            final String hb = (dir == null
                    ? "/storage/emulated/0/Android/data/" + pkg + "/files"
                    : dir.getAbsolutePath()) + "/probe_heartbeat";
            
            
            
            String body = "#!/system/bin/sh\n"
                    + "for p in $(pgrep -f 'youlong_phoenix_wd' 2>/dev/null); do "
                    + "[ \"$p\" != \"$$\" ] && kill $p 2>/dev/null; done\n"
                    + "HB='" + hb + "'\n"
                    + "SDIR=$(dirname \"$HB\")\n"
                    + "LAST_REV=0\n"
                    + "LAST_VER=0\n"
                    + "CNT=0\n"
                    + "while true; do\n"
                    + "NOW=$(date +%s)\n"
                    + "MT=$(stat -c %Y \"$HB\" 2>/dev/null)\n"
                    + "AGE=99999\n"
                    + "[ -n \"$MT\" ] && AGE=$((NOW - MT))\n"
                    
                    
                    
                    
                    
                    
                    + "PRIV=$(pidof youlong_server 2>/dev/null)\n"
                    
                    
                    
                    
                    
                    
                    + "if [ $((CNT % 6)) -eq 0 ]; then APPV=$(dumpsys package " + pkg
                    + " | sed -n 's/.*versionCode=\\([0-9]*\\).*/\\1/p' | head -1); fi\n"
                    + "CNT=$((CNT+1))\n"
                    + "SRVV=$(cat \"$SDIR/server_version\" 2>/dev/null)\n"
                    
                    
                    
                    
                    
                    
                    + "if [ -n \"$PRIV\" ] && [ -n \"$APPV\" ] && [ -n \"$SRVV\" ]"
                    + " && [ \"$SRVV\" != \"$APPV\" ] && [ $((NOW - LAST_VER)) -ge 30 ]; then\n"
                    + "  LAST_VER=$NOW\n"
                    + "  kill -9 $PRIV 2>/dev/null\n"
                    + "  APK=$(pm path " + pkg + " | sed -n 's/^package://p' | head -1)\n"
                    + "  LIB=$(dirname \"$APK\")/lib/arm64/libstellar.so\n"
                    + "  [ -x \"$LIB\" ] && nohup setsid \"$LIB\" --apk=\"$APK\" >/dev/null 2>&1 &\n"
                    
                    
                    
                    + "  sleep 2\n"
                    
                    
                    + "  if [ -n \"$(pidof youlong_server 2>/dev/null)\" ]; then\n"
                    + "  am force-stop " + pkg + "\n"
                    + "  sleep 1\n"
                    + "  am start-service -n " + pkg + "/.PhoenixProbeService >/dev/null 2>&1\n"
                    + "  am broadcast --user 0 -n " + pkg + "/.SelfDefenseReviveReceiver"
                    + " -a com.youlong.hd.SELF_DEFENSE_REVIVE -f 32 >/dev/null 2>&1\n"
                    + "  fi\n"
                    + "fi\n"
                    + "if [ -n \"$PRIV\" ] && [ ! -f \"$SDIR/stellar_user_stopped\" ]"
                    + " && [ \"$AGE\" -gt 90 ] && [ $((NOW - LAST_REV)) -ge 30 ]; then\n"
                    + "  LAST_REV=$NOW\n"
                    + "  pm unsuspend " + pkg + " >/dev/null 2>&1\n"
                    + "  pm enable " + pkg + " >/dev/null 2>&1\n"
                    + "  appops set " + pkg + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1\n"
                    + "  OUT=$(am start-service -n " + pkg + "/.PhoenixProbeService 2>&1)\n"
                    
                    
                    
                    + "  case \"$OUT\" in *Not*found*)\n"
                    + "    am force-stop " + pkg + "\n"
                    + "    sleep 1\n"
                    + "    am start-service -n " + pkg + "/.PhoenixProbeService >/dev/null 2>&1\n"
                    + "    ;;\n"
                    + "  esac\n"
                    
                    
                    
                    + "  am broadcast --user 0 -n " + pkg + "/.SelfDefenseReviveReceiver"
                    + " -a com.youlong.hd.SELF_DEFENSE_REVIVE -f 32 >/dev/null 2>&1\n"
                    + "fi\n"
                    + "sleep 5\n"
                    + "done\n";
            
            
            
            
            String escaped = body.replace("'", "'\\''");
            String cmd = "printf '%s' '" + escaped + "' > " + script + "; "
                    + "chmod 755 " + script + "; "
                    + "nohup setsid /system/bin/sh " + script
                    + " >>" + log + " 2>&1 & echo WD_OK";
            String out = StellarUtils.runCommand(cmd, 5000);
            Log.i(TAG, "watchdog: " + out);
        } catch (Throwable tr) {
            Log.w(TAG, "启动 watchdog 失败", tr);
        }
    }

    
    public static void stopShellWatchdog() {
        try {
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) return;
            String cmd = "rm -f " + WD_FLAG + "; "
                    + "for p in $(pgrep -f 'youlong_phoenix_wd' 2>/dev/null); do "
                    + "kill $p 2>/dev/null; done; "
                    + "for p in $(pgrep -f '/data/local/tmp/.sysd/wd' 2>/dev/null); do "
                    + "kill $p 2>/dev/null; done; echo WD_STOP";
            StellarUtils.runCommand(cmd, 3000);
        } catch (Throwable ignored) {}
    }
}
