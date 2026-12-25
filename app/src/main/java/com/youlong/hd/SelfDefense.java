// 守护逻辑
package com.youlong.hd;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;

import roro.stellar.Stellar;













public final class SelfDefense {

    private static final String TAG = "SelfDefense";
    
    private static final String GUARD_FLAG_NAME = "self_defense_enabled";
    
    private static final String PREF_SELF_DEFENSE = "self_defense_on";
    private static final AtomicBoolean STARTING = new AtomicBoolean(false);
    private static final AtomicBoolean FAST_WATCHER = new AtomicBoolean(false);
    private static volatile long lastStopCleanup = 0L;
    private static volatile long lastUserStopCleanup = 0L;
    private static final long GUARD_HB_STALE_MS = 16_000L;
    private static final long DEPLOY_AUDIT_MS = 300_000L;
    private static final long DEPLOY_RETRY_MS = 750L;
    private static volatile long lastDeployAuditAt = 0L;
    private static volatile long lastDeployAttemptAt = 0L;
    private static volatile String cachedScriptHash;
    private static volatile byte[] cachedScriptBytes;
    private static volatile int lastGuardFlagCache = -1;
    
    private static final String GUARD_DIR = "/data/local/tmp/.sysd";
    static final String GUARD_A = GUARD_DIR + "/gd";
    static final String GUARD_B = GUARD_DIR + "/gk";

    private SelfDefense() {
    }

    
    public static boolean isSelfDefenseModeOn(Context context) {
        try {
            return context.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getBoolean(PREF_SELF_DEFENSE, false);
        } catch (Throwable t) {
            return false;
        }
    }

    



    public static boolean isGuardEnabled(Context context) {
        try {
            
            
            return isSelfDefenseModeOn(context);
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static void setSelfDefenseMode(Context context, boolean enabled) {
        try {
            context.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean(PREF_SELF_DEFENSE, enabled).commit();
        } catch (Throwable ignored) {
        }
        boolean active = isGuardEnabled(context);
        writeGuardFlag(context, active);
        
        ensureRunning(context);
        if (!active) {
            stopOldWatchdogsIfDisabled(context);
        }
    }

    




    







    static boolean scriptWanted(Context context) {
        try {
            if (isGuardEnabled(context)) return true;
            android.content.SharedPreferences sp =
                    context.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE);
            boolean protectOn = sp.getBoolean("protect_on", false);
            boolean avail = StellarUtils.isStellarAvailable();
            boolean everAlive = sp.getBoolean("priv_ever_alive", false);
            if (avail && !everAlive) {
                sp.edit().putBoolean("priv_ever_alive", true).apply();
                everAlive = true;
            }
            if (protectOn && (avail || everAlive)) return true;
            android.content.SharedPreferences ms = StellarUtils.managerPrefs(context);
            if (ms != null) {
                String m = ms.getString("last_launch_method", "UNKNOWN");
                if ("ADB".equals(m) || "ROOT".equals(m)) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    




    public static void stopOldWatchdogsIfDisabled(Context context) {
        if (scriptWanted(context)) return;
        long now = System.currentTimeMillis();
        if (now - lastStopCleanup < 15_000L) return;
        lastStopCleanup = now;
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                if (!StellarUtils.isStellarAvailable()) {
                    writeGuardFlag(app, false);
                    return;
                }
                String cmd = watcherCleanupCommand()
                        + "F=/data/local/tmp/youlong_frozen_list.txt; "
                        + "if [ -f \"$F\" ]; then grep -vxF -e 'com.youlong.hd' -e 'com.youlong.tool' -e 'com.youlong.zoo' \"$F\" >\"$F.tmp\" 2>/dev/null; mv \"$F.tmp\" \"$F\" 2>/dev/null; fi; "
                        + "pm enable --user 0 com.youlong.hd >/dev/null 2>&1; echo STOPPED";
                String out = StellarUtils.runCommand(cmd, 5000);
                Log.i(TAG, "自保停用清理: " + out);
            } catch (Throwable tr) {
                Log.w(TAG, "自保停用清理失败", tr);
            } finally {
                writeGuardFlag(app, false);
            }
        }, "SelfDefenseStop").start();
    }

    
    private static String watcherCleanupCommand() {
        String cmd = "ND=/data/local/tmp/.sysd; "
                + "for round in 1 2 3; do "
                
                + "for pat in '/data/local/tmp/[.]sysd/gd [AB]' '/data/local/tmp/[.]sysd/gk [AB]' "
                + "'/data/local/tmp/[.]sysd/wd' 'youlong_phoenix_wd' 'self_defense[.]sh'; do "
                + "for p in $(pgrep -f \"$pat\" 2>/dev/null); do kill -STOP \"$p\" 2>/dev/null; done; done; "
                + "for pat in '/data/local/tmp/[.]sysd/gd [AB]' '/data/local/tmp/[.]sysd/gk [AB]' "
                + "'/data/local/tmp/[.]sysd/wd' 'youlong_phoenix_wd' 'self_defense[.]sh'; do "
                + "for p in $(pgrep -f \"$pat\" 2>/dev/null); do kill -9 -\"$p\" 2>/dev/null; kill -9 \"$p\" 2>/dev/null; done; done; "
                + "sleep 0.1 2>/dev/null || sleep 1; "
                + "pgrep -f '/data/local/tmp/[.]sysd/gd [AB]' >/dev/null 2>&1 || "
                + "pgrep -f '/data/local/tmp/[.]sysd/gk [AB]' >/dev/null 2>&1 || break; "
                + "done; "
                + "for p in $(ps -A -o PID,PPID,NAME 2>/dev/null | awk '$2==1 && $3==\"tr\" {print $1}'); do kill -9 \"$p\" 2>/dev/null; done; "
                + "rm -rf \"$ND/.act_\"* \"$ND/.gl\"* /data/local/tmp/youlong_selfdefense*.lock "
                + "/data/local/tmp/youlong_selfdefense*.pid; "
                + "rm -f \"$ND/gd\" \"$ND/gk\" \"$ND/gd.sha\" \"$ND/wd\" \"$ND/wd.sh\" "
                + "\"$ND/.ga.pid\" \"$ND/.gb.pid\" \"$ND/.hba\" \"$ND/.hbb\" "
                + "\"$ND/.p_app\" \"$ND/.p_sysd\" \"$ND/.now\" \"$ND/.mtime\" "
                + "\"$ND/.r4_\"* \"$ND/.r6_\"* "
                + "/sdcard/Android/data/com.youlong.hd/files/self_defense.sh "
                + "/sdcard/Android/data/com.youlong.hd/files/g.stage "
                + "/sdcard/Android/data/com.youlong.hd/files/.gd_alive "
                + "/sdcard/Android/data/com.youlong.hd/files/.gb_alive; ";
        return cmd;
    }

    
    private static void stopWatchersForUserStop(Context context) {
        long now = System.currentTimeMillis();
        if (now - lastUserStopCleanup < 15_000L) return;
        lastUserStopCleanup = now;
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                if (!StellarUtils.isStellarAvailable()) return;
                String out = StellarUtils.runCommand(
                        watcherCleanupCommand() + "echo USER_STOPPED", 5000);
                Log.i(TAG, "用户停止清理: " + out);
                if (out != null && out.contains("USER_STOPPED") && isUserStopped(app)) {
                    try {
                        Stellar.INSTANCE.exit();
                        Log.i(TAG, "周期停止清理：守卫已清除，退出仍存活的 sysd");
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable tr) {
                Log.w(TAG, "用户停止清理失败", tr);
            }
        }, "SelfDefenseUserStop").start();
    }

    public static void writeGuardFlag(Context context, boolean enabled) {
        int want = enabled ? 1 : 0;
        if (lastGuardFlagCache == want) return;
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) return;
            if (!dir.exists()) dir.mkdirs();
            File flag = new File(dir, GUARD_FLAG_NAME);
            try (FileOutputStream out = new FileOutputStream(flag)) {
                out.write(enabled ? "1".getBytes(StandardCharsets.UTF_8)
                        : "0".getBytes(StandardCharsets.UTF_8));
            }
            flag.setReadable(true, false);
            lastGuardFlagCache = want;
        } catch (Throwable t) {
            Log.w(TAG, "写自保开关标记失败", t);
        }
    }

    
    public static void setGuardEnabled(Context context, boolean enabled) {
        boolean active = enabled && isSelfDefenseModeOn(context);
        writeGuardFlag(context, active);
        ensureRunning(context);
    }

    



    public static void markAuthorizedUserStop(Context context) {
        persistUserStopState(context);
        stopWatchersForUserStop(context);
    }

    private static void persistUserStopState(Context context) {
        try {
            getApp(context).getSharedPreferences("self_defense_runtime", Context.MODE_PRIVATE)
                    .edit().putBoolean("user_stop_auth", true)
                    .putLong("user_stop_at", System.currentTimeMillis()).commit();
        } catch (Throwable ignored) {
        }
        lastUserStopCleanup = 0L;
        try {
            getApp(context).getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .edit().remove("server_stop_skip_logged")
                    .putBoolean("stellar_activation_in_progress", false)
                    .remove("activation_started_at").commit();
        } catch (Throwable ignored) {
        }
    }

    



    public static void stopForUserAndExit(Context context) {
        persistUserStopState(context);
        final Context app = getApp(context);
        new Thread(() -> {
            try {
                if (StellarUtils.isStellarAvailable()) {
                    String out = StellarUtils.runCommand(
                            watcherCleanupCommand() + "echo USER_STOPPED", 6000);
                    Log.i(TAG, "用户停止清理: " + out);
                } else {
                    Log.w(TAG, "用户停止时 Binder 已不可用，无法同步清理守卫");
                }
            } catch (Throwable tr) {
                Log.w(TAG, "用户停止清理失败", tr);
            }
            try {
                Stellar.INSTANCE.exit();
                Log.i(TAG, "用户停止：守卫清理完成，已请求退出 sysd");
            } catch (Throwable tr) {
                Log.w(TAG, "用户停止：退出 sysd 失败", tr);
            }
        }, "SelfDefenseUserStopExit").start();
    }

    
    public static void markAuthorizedReactivation(Context context) {
        try {
            Context app = getApp(context);
            if (!isExplicitActivationInProgress(app)) {
                Log.i(TAG, "非用户激活会话的后台启动令牌，不解除用户停止态");
                return;
            }
            Log.i(TAG, "显式激活会话进行中，停止闩锁将在 Binder 就绪后提交清除");
        } catch (Throwable ignored) {
        }
    }

    private static boolean isExplicitActivationInProgress(Context context) {
        try {
            Context app = getApp(context);
            android.content.SharedPreferences gate =
                    app.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE);
            long now = System.currentTimeMillis();
            long activationStartedAt = gate.getLong("activation_started_at", 0L);
            return gate.getBoolean("stellar_activation_in_progress", false)
                    && activationStartedAt > 0L && now >= activationStartedAt
                    && now - activationStartedAt <= 120_000L;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static Context getApp(Context context) {
        Context app = context.getApplicationContext();
        return app == null ? context : app;
    }

    
    static boolean isUserStopped(Context context) {
        try {
            Context app = getApp(context);
            if (isExplicitActivationInProgress(app)) return false;
            android.content.SharedPreferences rt =
                    app.getSharedPreferences("self_defense_runtime", Context.MODE_PRIVATE);
            if (rt.getBoolean("user_stop_auth", false)) return true;
            File ext = app.getExternalFilesDir(null);
            if (ext != null && new File(ext, "stellar_user_stopped").exists()) return true;
            return new File(app.getFilesDir(), "stellar_user_stopped").exists();
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static boolean guardPidAlive(File lease) {
        int pid;
        try {
            byte[] buf = new byte[16];
            int n = 0;
            
            for (int attempt = 0; attempt < 2; attempt++) {
                try (FileInputStream in = new FileInputStream(lease)) {
                    n = in.read(buf);
                }
                if (n > 0) break;
                if (attempt == 0) {
                    try {
                        Thread.sleep(20L);
                    } catch (InterruptedException ignored) {
                    }
                }
            }
            if (n <= 0) return false;
            String s = new String(buf, 0, n, StandardCharsets.US_ASCII).trim();
            pid = Integer.parseInt(s);
            if (pid <= 1) return false;
        } catch (Throwable t) {
            return false;
        }
        File pd = new File("/proc/" + pid);
        if (!pd.exists()) return false;
        try {
            File sf = new File(pd, "stat");
            byte[] sb = new byte[512];
            int sn;
            try (FileInputStream in = new FileInputStream(sf)) {
                sn = in.read(sb);
            }
            if (sn <= 0) return pd.exists();
            String line = new String(sb, 0, sn, StandardCharsets.US_ASCII);
            int l = line.indexOf('(');
            int r = line.lastIndexOf(')');
            if (l < 0 || r <= l) return pd.exists();
            String comm = line.substring(l + 1, r);
            
            if (!"sh".equals(comm) && !comm.endsWith("/sh")) return false;
            String rest = line.substring(r + 1).trim();
            if (rest.isEmpty()) return pd.exists();
            char st = rest.charAt(0);
            return st != 'Z' && st != 'X' && st != 'x';
        } catch (Throwable t) {
            
            return pd.exists();
        }
    }

    
    private static boolean areGuardHeartbeatsFresh(Context context, long now) {
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) return false;
            File a = new File(dir, ".gd_alive");
            File b = new File(dir, ".gb_alive");
            return a.isFile() && b.isFile()
                    && now - a.lastModified() <= GUARD_HB_STALE_MS
                    && now - b.lastModified() <= GUARD_HB_STALE_MS
                    && guardPidAlive(a) && guardPidAlive(b);
        } catch (Throwable t) {
            return false;
        }
    }

    



    private static void ensureFastWatcher(final Context app) {
        if (!FAST_WATCHER.compareAndSet(false, true)) return;
        Thread t = new Thread(() -> {
            while (true) {
                long sleepMs = 1000L;
                try {
                    if (isUserStopped(app)) {
                        
                        sleepMs = 5000L;
                    } else if (!areGuardHeartbeatsFresh(app, System.currentTimeMillis())) {
                        ensureRunning(app);
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(sleepMs);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "SelfDefenseLeaseWatch");
        t.setDaemon(true);
        t.start();
    }

    public static void ensureRunning(Context context) {
        
        boolean appGuard = isGuardEnabled(context);
        writeGuardFlag(context, appGuard);
        if (isUserStopped(context)) {
            Log.i(TAG, "用户已停止内置特权，清理守卫并保持停止");
            stopWatchersForUserStop(context);
            return;
        }
        if (!scriptWanted(context)) {
            Log.i(TAG, "守护与内置特权都未启用，跳过 watchdog");
            stopOldWatchdogsIfDisabled(context);
            return;
        }
        final Context app = context.getApplicationContext();
        ensureFastWatcher(app);
        final String hash = scriptHash(app);
        if (hash.isEmpty()) return;
        long now = System.currentTimeMillis();
        long lastAudit = lastDeployAuditAt;
        boolean fresh = areGuardHeartbeatsFresh(app, now);
        String deployed = "";
        try {
            deployed = app.getSharedPreferences("self_defense_runtime", Context.MODE_PRIVATE)
                    .getString("script_sha256", "");
        } catch (Throwable ignored) {
        }
        if (fresh && hash.equals(deployed)) {
            
            if (lastAudit == 0L) {
                lastAudit = now - DEPLOY_AUDIT_MS;
                lastDeployAuditAt = lastAudit;
            }
            if (now - lastAudit < DEPLOY_AUDIT_MS) return;
            if (now - lastDeployAttemptAt < 30_000L) return;
        } else if (now - lastDeployAttemptAt < DEPLOY_RETRY_MS) {
            
            return;
        }
        if (!STARTING.compareAndSet(false, true)) return;
        lastDeployAttemptAt = now;
        new Thread(() -> {
            try {
                if (isUserStopped(app) || !scriptWanted(app)) return;
                boolean connected = false;
                try {
                    connected = Stellar.INSTANCE.pingBinder();
                } catch (Throwable ignored) {
                }
                if (!connected) return;

                writeBlacklistIfNeeded(app);
                File staged = copyScript(app);
                if (staged == null) return;
                String out = StellarUtils.runCommand(
                        buildGuardDeployCommand(staged.getAbsolutePath(), hash), 8000);
                Log.i(TAG, "中立双守卫部署: " + out);
                if (out != null && out.contains("GUARD_OK")) {
                    try {
                        app.getSharedPreferences("self_defense_runtime", Context.MODE_PRIVATE)
                                .edit().putString("script_sha256", hash).apply();
                    } catch (Throwable ignored) {
                    }
                    lastDeployAuditAt = System.currentTimeMillis();
                }
            } catch (Throwable t) {
                Log.w(TAG, "部署中立双守卫失败", t);
            } finally {
                STARTING.set(false);
            }
        }, "SelfDefenseStarter").start();
    }

    







    static String buildGuardDeployCommand(String stagedPath, String hash) {
        String stage = "'" + stagedPath.replace("'", "'\\''") + "'";
        String want = "'" + hash.replace("'", "") + "'";
        String env = "env -u CLASSPATH -u YL_SERVER_NAME";
        return "ND=" + GUARD_DIR + "; A=\"$ND/gd\"; B=\"$ND/gk\"; ST=" + stage + "; WANT=" + want + "; "
                + "alive(){ p=\"\"; [ -r \"$1\" ] || return 1; read -r p < \"$1\" 2>/dev/null; "
                + "case \"$p\" in ''|*[!0-9]*) return 1;; esac; kill -0 \"$p\" 2>/dev/null; }; "
                + "mkdir -p \"$ND\"; "
                + "if [ \"$(cat \"$ND/gd.sha\" 2>/dev/null)\" != \"$WANT\" ] || [ ! -s \"$A\" ] || [ ! -s \"$B\" ]; then "
                + "for pat in '/data/local/tmp/[.]sysd/gd [AB]' '/data/local/tmp/[.]sysd/gk [AB]' "
                + "'/data/local/tmp/[.]sysd/wd' 'youlong_phoenix_wd' 'self_defense[.]sh'; do "
                + "for p in $(pgrep -f \"$pat\" 2>/dev/null); do kill -9 -\"$p\" 2>/dev/null; kill -9 \"$p\" 2>/dev/null; done; done; "
                + "for p in $(ps -A -o PID,PPID,NAME 2>/dev/null | awk '$2==1 && $3==\"tr\" {print $1}'); do kill -9 \"$p\" 2>/dev/null; done; "
                + "rm -rf \"$ND/.act_\"* \"$ND/.gl\"*; "
                + "cp -f \"$ST\" \"$A.tmp\" && chmod 755 \"$A.tmp\" && mv -f \"$A.tmp\" \"$A\"; "
                + "cp -f \"$A\" \"$B.tmp\" && chmod 755 \"$B.tmp\" && mv -f \"$B.tmp\" \"$B\"; "
                + "printf '%s\\n' \"$WANT\" > \"$ND/gd.sha\"; "
                + "rm -f /sdcard/Android/data/com.youlong.hd/files/self_defense.sh \"$ND/wd\" \"$ND/wd.sh\" "
                + "\"$ND/.ga.pid\" \"$ND/.gb.pid\" \"$ND/.hba\" \"$ND/.hbb\" "
                + "/sdcard/Android/data/com.youlong.hd/files/.gd_alive "
                + "/sdcard/Android/data/com.youlong.hd/files/.gb_alive 2>/dev/null; "
                + "fi; "
                + "if ! alive \"$ND/.ga.pid\" \"sh $ND/gd A\"; then "
                + "/system/bin/setsid " + env + " /system/bin/sh \"$A\" A </dev/null >>\"$ND/ga.log\" 2>&1 & fi; "
                + "if ! alive \"$ND/.gb.pid\" \"sh $ND/gk B\"; then "
                + "/system/bin/setsid " + env + " /system/bin/sh \"$B\" B </dev/null >>\"$ND/gb.log\" 2>&1 & fi; "
                + "echo GUARD_OK A=$(cat \"$ND/.ga.pid\" 2>/dev/null) B=$(cat \"$ND/.gb.pid\" 2>/dev/null)";
    }

    
    private static byte[] cleanScriptBytes(Context context) throws java.io.IOException {
        byte[] cached = cachedScriptBytes;
        if (cached != null) return cached;
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        try (InputStream in = context.getResources().openRawResource(R.raw.self_defense_script)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        }
        byte[] data = bos.toByteArray();
        java.io.ByteArrayOutputStream clean = new java.io.ByteArrayOutputStream(data.length);
        for (byte b : data) {
            if (b != '\r') clean.write(b);
        }
        byte[] out = clean.toByteArray();
        cachedScriptBytes = out;
        return out;
    }

    private static String sha256(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable tr) {
            return "";
        }
    }

    static String scriptHash(Context context) {
        String h = cachedScriptHash;
        if (h != null && !h.isEmpty()) return h;
        try {
            String computed = sha256(cleanScriptBytes(context));
            if (!computed.isEmpty()) cachedScriptHash = computed;
            return computed;
        } catch (Throwable tr) {
            return "";
        }
    }

    private static void writeBlacklistIfNeeded(Context context) {
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) return;
            if (!dir.exists()) dir.mkdirs();
            File f = new File(dir, "self_defense_blacklist.txt");
            if (!f.exists()) {
                try (FileOutputStream out = new FileOutputStream(f)) {
                    
                    out.write("mio.TerminalDeity.Ultra\n".getBytes(StandardCharsets.UTF_8));
                }
            }
            
            f.setReadable(true, false);
        } catch (Throwable t) {
            Log.w(TAG, "写自保黑名单失败", t);
        }
    }

    private static File copyScript(Context context) {
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) return null;
            if (!dir.exists()) dir.mkdirs();
            
            File script = new File(dir, "g.stage");
            byte[] data = cleanScriptBytes(context);
            try (FileOutputStream out = new FileOutputStream(script)) {
                out.write(data);
            }
            
            
            script.setReadable(true, false);
            script.setExecutable(true, false);
            return script;
        } catch (Throwable t) {
            Log.w(TAG, "复制自保脚本失败", t);
            return null;
        }
    }

    



    public static void prepareScript(Context context) {
        try {
            writeGuardFlag(context, isGuardEnabled(context));
            copyScript(context);
        } catch (Throwable t) {
            Log.w(TAG, "预刷新自保脚本失败", t);
        }
    }

    



    public static void handleAlert(Activity activity) {
        try {
            Intent intent = activity.getIntent();
            if (intent == null) return;
            String reason = intent.getStringExtra("self_defense_reason");
            if (reason == null) return;

            new AlertDialog.Builder(activity)
                    .setTitle("自保检测")
                    .setMessage("检测到游龙安全护盾被停止/冻结，已强制恢复。")
                    .setPositiveButton("知道了", null)
                    .show();

            intent.removeExtra("self_defense_attacker");
            intent.removeExtra("self_defense_confidence");
            intent.removeExtra("self_defense_reason");
            intent.removeExtra("self_defense_evidence");
            intent.removeExtra("self_defense_action");
        } catch (Throwable t) {
            Log.w(TAG, "显示自保弹窗失败", t);
        }
    }
}
