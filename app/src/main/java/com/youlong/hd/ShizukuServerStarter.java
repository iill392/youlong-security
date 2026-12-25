// 特权逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
















public final class ShizukuServerStarter {

    private static final String TAG = "ShizukuServerStarter";

    
    private static final String HOOK_LIB = "libyl_exec_hook.so";

    





    private static final String WORK_DIR = "/data/local/tmp/stellar_guard";
    private static volatile long lastEnforceAt = 0L;
    private static volatile long lastStellarEnforceAt = 0L;

    

    private static String hookPath(Context ctx) {
        return WORK_DIR + "/yl_exec_hook_v10_" + pkgTag(ctx) + ".so";
    }

    
    private static String pkgTag(Context ctx) {
        try {
            android.content.pm.PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return Long.toString(pi.lastUpdateTime / 1000L);
        } catch (Throwable t) {
            return "0";
        }
    }

    

    public static String hookPathIfReady(Context ctx) {
        try {
            File f = new File(hookPath(ctx));
            return (f.isFile() && f.length() > 0) ? f.getAbsolutePath() : null;
        } catch (Throwable t) {
            return null;
        }
    }

    
    public static String ensureHook(Context ctx) {
        try {
            return prepareHook(ctx);
        } catch (Throwable t) {
            return null;
        }
    }

    private ShizukuServerStarter() {}

    







    public static boolean enforceHookOnRunningServer(Context ctx) {
        try {
            if (ctx == null) return false;
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                return false;
            }
            String pid = pidOfServer();
            if (pid == null || pid.isEmpty()) return true;   
            if (serverHasOurHook(ctx, pid)) return true;
            long now = System.currentTimeMillis();
            
            if (now - lastEnforceAt < 15_000L) return true;
            lastEnforceAt = now;
            RuntimeEventLog.log(ctx, "SHIZUKU",
                    "发现未带执行钩子的 shizuku_server，重启注入钩子 pid=" + pid);
            return restartOfficialServerWithHook(ctx);
        } catch (Throwable tr) {
            Log.w(TAG, "enforceHookOnRunningServer 失败", tr);
            return false;
        }
    }

    





    public static boolean enforceHookOnRunningStellarServer(Context ctx) {
        try {
            if (ctx == null) return false;
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                return false;
            }
            String pid = pidOf("stellar_server");
            if (pid.isEmpty()) return true;
            if (serverHasOurHook(ctx, pid)) return true;
            long now = System.currentTimeMillis();
            if (now - lastStellarEnforceAt < 15_000L) return true;
            lastStellarEnforceAt = now;
            RuntimeEventLog.log(ctx, "STELLAR",
                    "发现未带执行钩子的 stellar_server，重启注入钩子 pid=" + pid);
            return restartStellarServerWithHook(ctx, pid);
        } catch (Throwable tr) {
            Log.w(TAG, "enforceHookOnRunningStellarServer 失败", tr);
            return false;
        }
    }

    private static synchronized boolean restartStellarServerWithHook(Context ctx, String pid)
            throws Exception {
        String classpath = readEnv(ctx, pid, "CLASSPATH");
        if (classpath == null || classpath.isEmpty()) {
            fail(ctx, "stellar_server 缺少 CLASSPATH，无法安全重启");
            return false;
        }
        if (classpath.contains("com.youlong.hd")) {
            
            return true;
        }
        String apk = classpath.contains(":") ? classpath.substring(0, classpath.indexOf(':'))
                : classpath;
        if (!apk.startsWith("/data/app/") || !apk.endsWith(".apk")) {
            fail(ctx, "stellar_server CLASSPATH 不是 APK: " + classpath);
            return false;
        }
        String dir = apk.substring(0, apk.lastIndexOf('/'));
        String libDir = dir + "/lib/arm64";
        String hook = prepareHook(ctx);
        if (hook == null) {
            fail(ctx, "钩子库准备失败，拒绝重启无钩子的 stellar_server");
            return false;
        }
        String cmd = "killall stellar_server 2>/dev/null; sleep 1; "
                + "CLASSPATH='" + apk + "' LD_PRELOAD='" + hook + "' nohup setsid "
                + "/system/bin/app_process -Djava.class.path='" + apk + "' "
                + "-Dstellar.library.path='" + libDir + "' "
                + "/system/bin --nice-name=stellar_server roro.stellar.server.StellarService"
                + " >>" + WORK_DIR + "/yl_stellar_start.log 2>&1 & sleep 3; echo \"EXIT:$?\"";
        StellarUtils.runCommand("/system/bin/sh -c \"" + cmd + "\"", 9000);
        Thread.sleep(2500);
        String npid = pidOf("stellar_server");
        boolean up = !npid.isEmpty();
        if (!up) {
            fail(ctx, "用钩子启动 stellar_server 失败");
            return false;
        }
        boolean hooked = serverHasOurHook(ctx, npid);
        appendAudit(hooked ? "STELLAR_REHOOKED" : "STELLAR_REHOOK_NOT_LOADED",
                "pid=" + npid);
        return hooked;
    }

    private static String readEnv(Context ctx, String pid, String key) {
        try {
            String out = StellarUtils.runCommand(
                    "tr '\\000' '\\n' < /proc/" + pid + "/environ 2>/dev/null | grep '^"
                            + key + "=' | head -1", 2000);
            if (out == null || out.startsWith("ERROR") || !out.startsWith(key + "=")) {
                return null;
            }
            return out.substring(key.length() + 1).trim();
        } catch (Throwable tr) {
            return null;
        }
    }

    
    public static boolean startOfficialWithHook(Context ctx) {
        try {
            if (ctx == null) return false;
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                return false;
            }
            String running = pidOfServer();
            if (running != null && !running.isEmpty() && serverHasOurHook(ctx, running)) {
                return true;   
            }
            lastEnforceAt = System.currentTimeMillis();
            return restartOfficialServerWithHook(ctx);
        } catch (Throwable tr) {
            Log.w(TAG, "startOfficialWithHook 失败", tr);
            return false;
        }
    }

    private static synchronized boolean restartOfficialServerWithHook(Context ctx) throws Exception {
        String apk = shizukuApkPath(ctx);
        if (apk == null) {
            fail(ctx, "未安装 Shizuku，无法启动官方服务端");
            return false;
        }
        String hook = prepareHook(ctx);
        if (hook == null) {
            fail(ctx, "钩子库准备失败，拒绝启动无钩子的 shizuku_server");
            return false;
        }
        String lib = shizukuLibPath(ctx);
        if (lib == null) {
            fail(ctx, "未找到 Shizuku 的 libshizuku.so（split APK/ABI 不匹配）");
            return false;
        }
        String cmd = "killall shizuku_server 2>/dev/null; sleep 1; "
                + "LD_PRELOAD=" + hook + " nohup setsid '" + lib + "' --apk='" + apk + "'"
                + " >>" + WORK_DIR + "/yl_shizuku_start.log 2>&1 & "
                + "sleep 1; echo \"EXIT:$?\"";
        StellarUtils.runCommand("/system/bin/sh -c \"" + cmd + "\"", 8000);
        Thread.sleep(2500);
        String npid = pidOfServer();
        boolean up = npid != null && !npid.trim().isEmpty();
        if (!up) {
            fail(ctx, "用钩子启动官方 shizuku_server 失败");
            return false;
        }
        boolean hooked = serverHasOurHook(ctx, npid);
        appendAudit(hooked ? "SHIZUKU_REHOOKED" : "SHIZUKU_REHOOK_NOT_LOADED",
                "pid=" + npid.trim());
        return hooked;
    }

    


    public static boolean ensureRunning(Context ctx) {
        try {
            
            
            
            if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                return true;
            }
            String pid = pidOfServer();
            boolean running = pid != null && !pid.isEmpty();
            if (running) {
                boolean hooked = serverHasOurHook(ctx, pid);
                if (hooked) {
                    return true;   
                }
                
                
                try {
                    if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                        RuntimeEventLog.log(ctx, "SHIZUKU",
                                "服务端已运行且 Binder 可用，跳过补钩子重启 pid=" + pid);
                        return true;
                    }
                } catch (Throwable ignored) {
                }
                RuntimeEventLog.log(ctx, "SHIZUKU",
                        "检测到服务端没带钩子（真 adbd 起的），准备用钩子重启 pid=" + pid);
            }
            String apk = shizukuApkPath(ctx);
            if (apk == null) {
                fail(ctx, "未安装 Shizuku，跳过启动");
                return false;
            }
            String hook = prepareHook(ctx);
            if (hook == null) {
                fail(ctx, "钩子库准备失败（解压或哈希校验不通过）");
                return false;
            }
            String lib = shizukuLibPath(ctx);
            if (lib == null) {
                fail(ctx, "未找到 Shizuku 的 libshizuku.so（split APK/ABI 不匹配）");
                return false;
            }
            
            
            String cmd = "killall shizuku_server 2>/dev/null; sleep 1; "
                    + "LD_PRELOAD=" + hook + " nohup setsid '" + lib + "' --apk='" + apk + "'"
                    + " >>" + WORK_DIR + "/yl_shizuku_start.log 2>&1 & "
                    + "sleep 1; echo \"EXIT:$?\"";
            String startOut = StellarUtils.runCommand("/system/bin/sh -c \"" + cmd + "\"", 8000);
            Thread.sleep(2500);
            String npid = pidOfServer();
            boolean up = npid != null && !npid.trim().isEmpty();
            if (up) {
                appendAudit("SHIZUKU_STARTED", "hook=" + hook + " pid=" + npid.trim());
                RuntimeEventLog.log(ctx, "SHIZUKU", "已用钩子拉起服务端 pid=" + npid.trim());
            } else {
                String lastErr = "";
                try {
                    String log = StellarUtils.runCommand("tail -c 200 " + WORK_DIR
                            + "/yl_shizuku_start.log 2>/dev/null", 2000);
                    if (log != null && !log.startsWith("ERROR")) lastErr = log.trim();
                } catch (Throwable ignored) {}
                fail(ctx, "拉起 Shizuku 服务端失败: out=" + (startOut == null ? "null" : startOut.trim())
                        + " | LD_PRELOAD=" + hook
                        + " | stderr末段=" + lastErr);
            }
            return up;
        } catch (Throwable tr) {
            Log.w(TAG, "ensureRunning 失败", tr);
            fail(ctx, "启动异常: " + tr);
            return false;
        }
    }

    private static String pidOfServer() {
        return pidOf("shizuku_server");
    }

    private static String pidOf(String name) {
        String out = StellarUtils.runCommand("pidof " + name, 2000);
        if (out == null) return "";
        String t = out.trim();
        
        if (t.startsWith("ERROR")) return "";
        
        
        for (String part : t.split("\\s+")) {
            if (part.matches("\\d+")) return part;
        }
        return "";
    }

    
    private static boolean serverHasOurHook(Context ctx, String pid) {
        try {
            String env = StellarUtils.runCommand(
                    "tr '\\000' '\\n' < /proc/" + pid + "/environ 2>/dev/null | grep LD_PRELOAD", 2000);
            if (env == null) return false;
            
            
            return env.contains(hookPath(ctx));
        } catch (Throwable tr) {
            return false;
        }
    }

    private static void fail(Context ctx, String msg) {
        RuntimeEventLog.log(ctx, "SHIZUKU", msg);
        appendAudit("SHIZUKU_FAIL", msg);
    }

    
    private static void appendAudit(String decision, String argv) {
        try {
            String line = "{\"ts\":\"" + System.currentTimeMillis()
                    + "\",\"source\":\"shizuku\",\"pkg\":\"\",\"uid\":\"\",\"kind\":\"adb\",\"argv\":\""
                    + argv.replace("\\", "\\\\").replace("\"", "\\\"")
                    + "\",\"decision\":\"" + decision + "\"}";
            String quoted = line.replace("'", "'\\''");
            StellarUtils.runCommand("mkdir -p " + WORK_DIR + "; printf '%s\\n' '" + quoted
                    + "' >> " + WORK_DIR + "/shell_audit.jsonl", 3000);
        } catch (Throwable ignored) {}
    }

    
    private static String shizukuApkPath(Context ctx) {
        try {
            PackageManager pm = ctx.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo("moe.shizuku.privileged.api", 0);
            return ai == null ? null : ai.sourceDir;
        } catch (Throwable ignored) {
            return null;
        }
    }

    
    private static String shizukuLibPath(Context ctx) {
        try {
            ApplicationInfo ai = ctx.getPackageManager()
                    .getApplicationInfo("moe.shizuku.privileged.api", 0);
            if (ai == null || ai.nativeLibraryDir == null) return null;
            File f = new File(ai.nativeLibraryDir, "libshizuku.so");
            return f.isFile() ? f.getAbsolutePath() : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    
    private static String prepareHook(Context ctx) {
        try {
            File dir = new File(WORK_DIR);
            if (!dir.exists()) dir.mkdirs();
            File target = new File(hookPath(ctx));
            
            
            
            
            File staging = new File(ctx.getExternalFilesDir(null), HOOK_LIB);
            File tmp = new File(staging.getAbsolutePath() + ".tmp");

            
            String expected = apkEntrySha(ctx);
            if (expected == null) {
                RuntimeEventLog.log(ctx, "SHIZUKU", "APK 里找不到 " + HOOK_LIB);
                return null;
            }

            
            String onDevice = sha256ViaShell(target.getAbsolutePath());
            if (onDevice != null && expected.equalsIgnoreCase(onDevice)) {
                return target.getAbsolutePath();
            }

            if (!extractFromApk(ctx, tmp)) {
                RuntimeEventLog.log(ctx, "SHIZUKU", "从 APK 解钩子库失败");
                return null;
            }
            String sha = sha256(tmp);
            if (!expected.equalsIgnoreCase(sha)) {
                RuntimeEventLog.log(ctx, "SHIZUKU", "钩子库与 APK 内容不一致，拒绝加载: " + sha);
                tmp.delete();
                return null;
            }
            
            String cp = StellarUtils.runCommand(
                    "cp -f '" + tmp.getAbsolutePath() + "' '" + target.getAbsolutePath()
                            + "' && chmod 644 '" + target.getAbsolutePath() + "' && echo OK", 5000);
            tmp.delete();
            if (cp == null || !cp.contains("OK")) {
                RuntimeEventLog.log(ctx, "SHIZUKU", "复制钩子库到策略目录失败: " + cp);
                return null;
            }
            String copied = sha256ViaShell(target.getAbsolutePath());
            if (copied == null || !expected.equalsIgnoreCase(copied)) {
                RuntimeEventLog.log(ctx, "SHIZUKU", "复制后哈希不一致: " + copied);
                return null;
            }
            return target.getAbsolutePath();
        } catch (Throwable tr) {
            RuntimeEventLog.log(ctx, "SHIZUKU", "准备钩子库异常: " + tr);
            return null;
        }
    }

    
    private static String sha256ViaShell(String path) {
        try {
            String out = StellarUtils.runCommand("sha256sum '" + path + "' 2>/dev/null", 3000);
            if (out == null || out.startsWith("ERROR")) return null;
            String t = out.trim();
            int sp = t.indexOf(' ');
            String sha = sp > 0 ? t.substring(0, sp) : t;
            return sha.matches("[0-9a-fA-F]{64}") ? sha : null;
        } catch (Throwable tr) {
            return null;
        }
    }

    
    private static String apkEntrySha(Context ctx) {
        try {
            java.util.zip.ZipFile zip =
                    new java.util.zip.ZipFile(ctx.getApplicationInfo().sourceDir);
            try {
                java.util.zip.ZipEntry entry = zip.getEntry("lib/arm64-v8a/" + HOOK_LIB);
                if (entry == null) return null;
                java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
                try (InputStream is = zip.getInputStream(entry)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
                }
                StringBuilder sb = new StringBuilder();
                for (byte b : md.digest()) sb.append(String.format("%02X", b));
                return sb.toString();
            } finally {
                try { zip.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable tr) {
            return null;
        }
    }

    
    private static boolean extractFromApk(Context ctx, File out) {
        try {
            String apkPath = ctx.getApplicationInfo().sourceDir;
            java.util.zip.ZipFile zip = new java.util.zip.ZipFile(apkPath);
            try {
                java.util.zip.ZipEntry entry = zip.getEntry("lib/arm64-v8a/" + HOOK_LIB);
                if (entry == null) return false;
                try (InputStream is = zip.getInputStream(entry);
                     FileOutputStream os = new FileOutputStream(out)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
                }
                return true;
            } finally {
                try { zip.close(); } catch (Throwable ignored) {}
            }
        } catch (Throwable tr) {
            Log.w(TAG, "从 APK 解钩子库失败", tr);
            return false;
        }
    }

    private static void copy(File in, File out) throws Exception {
        try (InputStream is = new FileInputStream(in);
             FileOutputStream os = new FileOutputStream(out)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) os.write(buf, 0, n);
        }
    }

    private static String sha256(File f) {
        try (FileInputStream is = new FileInputStream(f)) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[8192];
            int n;
            while ((n = is.read(buf)) > 0) md.update(buf, 0, n);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02X", b));
            return sb.toString();
        } catch (Throwable tr) {
            return "";
        }
    }
}
