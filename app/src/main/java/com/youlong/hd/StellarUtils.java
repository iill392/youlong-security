// 特权逻辑
package com.youlong.hd;

import android.util.Log;

import roro.stellar.Stellar;





















public class StellarUtils {

    private static final String TAG = "StellarUtils";

    


    public static boolean isStellarAvailable() {
        try {
            return Stellar.INSTANCE.pingBinder();
        } catch (Exception e) {
            return false;
        }
    }

    


    public static boolean hasStellarPermission() {
        try {
            return Stellar.INSTANCE.checkSelfPermission("stellar");
        } catch (Exception e) {
            return false;
        }
    }

    









    public static android.content.SharedPreferences managerPrefs(android.content.Context ctx) {
        if (ctx == null) return null;
        try {
            android.content.Context de = ctx.createDeviceProtectedStorageContext();
            android.content.Context c = de != null ? de : ctx;
            return c.getSharedPreferences("settings", android.content.Context.MODE_PRIVATE);
        } catch (Throwable t) {
            return null;
        }
    }

    







    public static Process newPrivilegedProcess(String[] cmd, String[] env, String dir) {
        try {
            return Stellar.INSTANCE.newProcess(cmd, env, dir);
        } catch (Exception e) {
            throw new RuntimeException("Stellar.newProcess 不可用", e);
        }
    }

    







    public static String runCommand(final String command, long timeoutMs) {
        return runCommand(command, timeoutMs, true);
    }

    



    static String runCommand(final String command, long timeoutMs, boolean trackHealth) {
        if (!isStellarAvailable()) {
            return "ERROR:Stellar服务未启动";
        }
        if (!hasStellarPermission()) {
            return "ERROR:Stellar未授权";
        }

        final StringBuilder stdout = new StringBuilder();
        final StringBuilder stderr = new StringBuilder();
        Process process = null;

        try {
            String cleanCmd = command.trim();
            Log.d(TAG, "Exec: " + cleanCmd);

            
            process = Stellar.INSTANCE.newProcess(new String[]{"sh"}, null, null);
            final Process p = process;

            java.io.OutputStream stdin = p.getOutputStream();
            stdin.write((cleanCmd + "\nexit\n").getBytes("UTF-8"));
            stdin.flush();
            stdin.close();

            Thread outReader = new Thread(() -> {
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    java.io.InputStream in = p.getInputStream();
                    while ((n = in.read(buf)) != -1)
                        stdout.append(new String(buf, 0, n));
                } catch (Exception e) {
                    Log.e(TAG, "out read err", e);
                }
            });
            Thread errReader = new Thread(() -> {
                try {
                    byte[] buf = new byte[8192];
                    int n;
                    java.io.InputStream in = p.getErrorStream();
                    while ((n = in.read(buf)) != -1)
                        stderr.append(new String(buf, 0, n));
                } catch (Exception e) {
                    Log.e(TAG, "err read err", e);
                }
            });
            outReader.start();
            errReader.start();

            
            long deadline = System.currentTimeMillis() + timeoutMs;
            boolean done = false;
            while (!done) {
                long remaining = deadline - System.currentTimeMillis();
                if (remaining <= 0) break;
                try {
                    done = p.waitFor(Math.min(remaining, 200L), java.util.concurrent.TimeUnit.MILLISECONDS);
                } catch (Exception e) {
                    Log.w(TAG, "waitFor err: " + e.getMessage());
                    done = true;
                }
            }

            if (!done) {
                p.destroyForcibly();
                outReader.join(500);
                errReader.join(500);
                
                
                
                if (trackHealth && timeoutMs >= 4000) StellarHealth.noteCommandTimeout();
                return "ERROR:执行超时（" + timeoutMs + "ms）";
            }

            outReader.join(2000);
            errReader.join(2000);
            if (trackHealth) StellarHealth.noteCommandSuccess();

            int exitCode = 0;
            boolean exitOk = false;
            for (int i = 0; i < 5; i++) {
                try {
                    exitCode = p.exitValue();
                    exitOk = true;
                    break;
                } catch (Exception e) {
                    if (i < 4)
                        try { Thread.sleep(100); } catch (InterruptedException ie) { break; }
                }
            }

            String out = stdout.toString().trim();
            String err = stderr.toString().trim();

            Log.d(TAG, "exitOk=" + exitOk + " exitCode=" + exitCode + " outLen=" + out.length() + " errLen=" + err.length());

            if (out.length() > 0) return out;
            if (!exitOk) {
                if (err.length() > 0) return err;
                return "OK";
            }
            if (err.length() > 0) {
                if (exitCode != 0 && exitCode != -1)
                    return "ERROR:执行失败(code:" + exitCode + ") " + err;
                return err;
            }
            if (exitCode != 0 && exitCode != -1)
                return "ERROR:执行失败(code:" + exitCode + ")，无输出";

        } catch (Exception e) {
            Log.e(TAG, "Exception", e);
            return "ERROR:" + e.getClass().getSimpleName() + ": " + e.getMessage();
        }

        return "OK";
    }

    
    
    
    
    
    
    
    
    

    





    public static boolean writeVirusSnapshot(String json) {
        if (json == null || json.length() <= 2) return false;
        if (!isStellarAvailable()) {
            Log.w(TAG, "内置特权未启动，暂不推送特征库快照");
            return false;
        }
        if (!hasStellarPermission()) {
            Log.w(TAG, "内置特权未授权，暂不推送特征库快照");
            return false;
        }
        try {
            return Stellar.INSTANCE.writePolicyFile("content_snapshot.json", json);
        } catch (Throwable tr) {
            Log.w(TAG, "推送特征库快照失败", tr);
            return false;
        }
    }

    








    public static boolean writeCommandWhitelist(String packageList) {
        if (packageList == null) return false;
        if (!isStellarAvailable() || !hasStellarPermission()) {
            Log.w(TAG, "内置特权未连接，暂不同步指令白名单");
            return false;
        }
        try {
            return Stellar.INSTANCE.writePolicyFile("command_whitelist.txt", packageList);
        } catch (Throwable tr) {
            Log.w(TAG, "同步指令白名单失败", tr);
            return false;
        }
    }
}
