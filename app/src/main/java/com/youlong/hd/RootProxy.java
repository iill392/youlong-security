// 特权逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;































public final class RootProxy {

    private static final String TAG = "RootProxy";

    
    private static final String WORK_DIR = "/data/local/tmp/youlong";

    



    private static final String ADB_DIR = "/data/adb/youlong";
    
    private static final String ADB_SHIM = ADB_DIR + "/su.sh";
    
    private static final String ADB_FLAG = ADB_DIR + "/enabled";
    
    private static final String ADB_MODE = ADB_DIR + "/mode";
    private static final String ADB_Y_BROKER = ADB_DIR + "/broker.sh";
    private static final String ADB_Y_LAUNCH = ADB_DIR + "/broker_launch.sh";
    private static final String ADB_Y_KEEPER = ADB_DIR + "/keeper.sh";
    private static final String ADB_Y_YLSH = ADB_DIR + "/ylsu";
    private static final String ADB_Y_YLSHUP = ADB_DIR + "/ylsupd";
    private static final String ADB_Y_MANIFEST = ADB_DIR + "/broker.sh.sha256";
    private static final String ADB_Y_SHIELD_TEXT = ADB_DIR + "/shield_text.sh";
    private static final String ADB_Y_SENSITIVE = ADB_DIR + "/sensitive_paths.txt";
    private static final String ADB_Y_READONLY = ADB_DIR + "/readonly_words.txt";
    private static final String ADB_Y_DELETE_POLICY = ADB_DIR + "/delete_policy";
    private static final String ADB_Y_COVERAGE = ADB_DIR + "/coverage.tsv";
    
    private static final String ADB_INSTALL_TEMP = ADB_DIR + "/install_temp.sh";
    private static final String ADB_TEARDOWN_TEMP = ADB_DIR + "/teardown_temp.sh";
    private static final String ADB_SU_REAL = ADB_DIR + "/su.real";
    



    private static final String ADB_UNHOOK = ADB_DIR + "/unhook.sh";
    private static final String ADB_HOOK_LOCAL = ADB_DIR + "/hook.sh";
    private static final String SERVICE_D = "/data/adb/service.d";
    private static final String ADB_HOOK = SERVICE_D + "/youlong_su_hook.sh";
    
    private static final String TEMP_FLAG = ADB_DIR + "/temp_session";
    
    private static final String TEMP_TARGETS = ADB_DIR + "/temp_targets";

    
    private static final String STATE_DIR = WORK_DIR;
    private static final String STATE_STATUS = STATE_DIR + "/status";
    private static final String STATE_LOG = STATE_DIR + "/hook.log";
    
    private static final String QUEUE_DIR = STATE_DIR + "/q";

    



    private static final String[] SU_TARGETS = {
            "/system/bin/su", "/system/xbin/su", "/system/sbin/su", "/sbin/su", "/su/bin/su",
            "/vendor/bin/su", "/vendor/xbin/su", "/product/bin/su", "/system_ext/bin/su",
            "/odm/bin/su", "/debug_ramdisk/su", "/dev/su", "/dev/ylsu/su",
            "/data/local/tmp/su", "/system/local/bin/su",
            "/data/adb/ksu/bin/su", "/data/adb/magisk/su", "/data/adb/ap/bin/su"
    };
    private static final String[] MANAGER_TARGETS = {
            "/debug_ramdisk/magisk", "/sbin/magisk", "/system/bin/magisk",
            "/system_ext/bin/magisk", "/data/adb/magisk/magisk", "/data/adb/ksud",
            "/data/adb/ksu/bin/ksud", "/data/adb/ap/bin/apd"
    };
    
    private static final String GATE_MARK = "YLSU";

    private static final String PREFS = "shield_prefs";
    private static final String KEY_ENABLED = "root_proxy_on";
    private static final String KEY_SU_PATH = "root_proxy_su_path";
    







    private static final String KEY_TEMP = "root_proxy_temp_session";
    
    private static final String KEY_FAKE = "root_proxy_fake_mode";
    
    private static final String KEY_FAKE_EXEC = "root_proxy_fake_exec";
    private static final String FAKE_DIR = "/data/local/tmp/youlong_fake";
    private static final String FAKE_QDIR = FAKE_DIR + "/q";
    private static final String FAKE_SHIM = FAKE_DIR + "/su_shim";
    private static final String FAKE_SHIELD = FAKE_DIR + "/shield_text.sh";
    private static final String FAKE_LOG = FAKE_DIR + "/fake_root.log";
    private static final String FAKE_CREATED = FAKE_DIR + "/created";
    private static final String FAKE_MARK = "YLFR1";
    
    private static final String[] FAKE_SU_PATHS = {
            "/data/local/tmp/su", "/data/local/bin/su", "/data/local/xbin/su"
    };

    private static final AtomicBoolean SERVER_STARTED = new AtomicBoolean(false);

    private RootProxy() {
    }

    
    
    

    public static boolean isEnabled(Context c) {
        if (c == null) return false;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_ENABLED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static volatile boolean sTakeoverActive = false;
    private static volatile long sTakeoverCheckedAt = 0L;

    



    public static boolean isTakeoverActive(Context c) {
        if (c == null) return false;
        if (isEnabled(c)) return true;
        long now = System.currentTimeMillis();
        if (now - sTakeoverCheckedAt < 2000L) return sTakeoverActive;
        sTakeoverCheckedAt = now;
        try {
            String s = StellarUtils.runCommand(
                    "cat /data/local/tmp/youlong/status 2>/dev/null", 1500);
            s = s == null ? "" : s.trim();
            sTakeoverActive = "active".equals(s) || "active-temp".equals(s);
        } catch (Throwable t) {
            sTakeoverActive = false;
        }
        return sTakeoverActive;
    }

    






    public static boolean hasLiveBroker(Context c) {
        if (c == null || !isEnabled(c) || isFakeMode(c)) return false;
        try {
            return ChannelState.rootBrokerAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    






    public static boolean detectModuleRunningRootless(Context c) {
        try {
            long now = System.currentTimeMillis();
            java.io.File st = new java.io.File("/data/local/tmp/youlong/status");
            
            
            
            if (st.isFile() && now - st.lastModified() < 90000L) {
                java.io.FileInputStream fi = new java.io.FileInputStream(st);
                byte[] buf = new byte[64];
                int n = fi.read(buf);
                fi.close();
                if (n > 0) {
                    String s = new String(buf, 0, n, "UTF-8").trim();
                    if ("active".equals(s) || "active-temp".equals(s)) return true;
                }
            }
            java.io.File hb = new java.io.File("/data/local/tmp/youlong/q/.root_hb");
            if (hb.isFile() && now - hb.lastModified() < 30000L) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    


    public static boolean isModuleInstalled(Context c) {
        try {
            return com.youlong.hd.shield.YlgateModule.isInstalled(c);
        } catch (Throwable t) {
            return false;
        }
    }

    






    public static boolean ensureModuleTakeover(Context c) {
        if (c == null) return false;
        try {
            if (isFakeMode(c)) return false;
            
            
            
            
            if (detectModuleRunningRootless(c)) {
                setEnabled(c, true);
                return true;
            }
            if (!isModuleInstalled(c)) return false;
            if (ChannelState.rootBrokerAlive()) {
                setEnabled(c, true);
                return true;
            }
            android.util.Log.i("RootProxy", "module installed but broker missing, recovering");
            recoverTakeover(c);
            if (!waitBrokerHeartbeat(8000L)) {
                logEvent(c, "module_heal_hb_missing");
                return false;
            }
            setEnabled(c, true);
            return true;
        } catch (Throwable t) {
            logEvent(c, "module_heal_ex " + t);
            return false;
        }
    }

    private static void setEnabled(Context c, boolean on) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_ENABLED, on).apply();
        } catch (Throwable ignored) {
        }
    }

    private static String suPath(Context c) {
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_SU_PATH, "");
        } catch (Throwable t) {
            return "";
        }
    }

    
    public static boolean isPermanentActive(Context c) {
        if (c == null || !isEnabled(c) || isTempSession(c) || isFakeMode(c)) return false;
        
        try {
            return ChannelState.rootBrokerAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static boolean isPermanentDeployed(Context c) {
        try {
            return "permanent".equals(readRootFile(ADB_MODE, 32).trim());
        } catch (Throwable t) {
            return false;
        }
    }

    





    public static boolean hasRealTakeover(Context c) {
        if (c == null || !isEnabled(c) || isFakeMode(c)) return false;
        try {
            return ChannelState.rootBrokerAlive();
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isTempSession(Context c) {
        if (c == null) return false;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_TEMP, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setTempSession(Context c, boolean on) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_TEMP, on).apply();
        } catch (Throwable ignored) {
        }
    }

    



    public static void retireFakeMode(Context c) {
        if (c == null || !isFakeMode(c)) return;
        try {
            setEnabled(c, false);
            removeFakeRoot(c);
            setFakeMode(c, false);
            try { RootProxyService.stop(c); } catch (Throwable ignored) {}
            logEvent(c, "fake_root_retired mode=fake removed");
        } catch (Throwable ignored) {
        }
    }

    
    public static boolean isFakeMode(Context c) {
        if (c == null) return false;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_FAKE, false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void setFakeMode(Context c, boolean on) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_FAKE, on).apply();
        } catch (Throwable ignored) {
        }
    }

    
    public static boolean isFakeExecutable(Context c) {
        if (c == null) return true;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_FAKE_EXEC, true);
        } catch (Throwable t) {
            return true;
        }
    }

    private static void setFakeExecutable(Context c, boolean on) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_FAKE_EXEC, on).apply();
        } catch (Throwable ignored) {
        }
    }

    private static void setSuPath(Context c, String path) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_SU_PATH, path == null ? "" : path).apply();
        } catch (Throwable ignored) {
        }
    }

    
    private static boolean hasPackage(Context c, String pkg) {
        if (c == null) return false;
        try {
            c.getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static String firstSuEntry() {
        String[] cands = {"/system/bin/su", "/system/xbin/su", "/data/adb/ksu/bin/su",
                "/data/adb/magisk/su", "/data/adb/ap/bin/su", "/debug_ramdisk/su",
                "/data/local/tmp/su", "/sbin/su", "/vendor/bin/su"};
        for (String p : cands) {
            try {
                String out = StellarUtils.runCommand(
                        "{ [ -e '" + p + "' ] || [ -L '" + p + "' ]; } && echo YES || echo NO", 3000);
                if (out != null && out.contains("YES")) return p;
            } catch (Throwable ignored) {
            }
        }
        String found = findSuPath();
        return found == null ? "" : found;
    }

    
    private static boolean pathExistsOrLink(String path) {
        try {
            String out = StellarUtils.runCommand(
                    "{ [ -e '" + path + "' ] || [ -L '" + path + "' ]; } && echo YES || echo NO", 3000);
            return out != null && out.contains("YES");
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static String tempRootMarkers() {
        try {
            String out = StellarUtils.runCommand(
                    "m=''; "
                    + "[ -f /data/local/tmp/su ] && m=\"$m TMP_SU\"; "
                    + "grep -q '^kernelsu ' /proc/modules 2>/dev/null && m=\"$m KSU_MODULE\"; "
                    + "[ -d /data/adb/ksu ] && m=\"$m KSU_DIR\"; "
                    + "[ -d /data/adb/magisk ] && m=\"$m MAGISK_DIR\"; "
                    + "[ -d /data/adb/ap ] && m=\"$m APATCH_DIR\"; "
                    + "[ -x /system/bin/su ] && m=\"$m SYSTEM_SU\"; "
                    + "echo \"$m\"", 6000);
            return out == null ? "" : out.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    







    




    public static String restartServerDetached(String lib) {
        if (lib == null || lib.isEmpty()) return "";
        String apk = lib.replaceAll("/lib/[^/]+/libstellar\\.so$", "/base.apk");
        String launch = "YL_SERVER_NAME=sysd nohup setsid \"" + lib + "\" --apk=\""
                + apk + "\" --restart >/dev/null 2>&1 &\n";
        String script =
                "for f in /data/local/tmp/youlong_stellar_server.pid "
                        + "/data/local/tmp/youlong/stellar_server.pid "
                        + "/sdcard/Android/data/com.youlong.hd/files/stellar_server.pid; do "
                        + "if [ -f \"$f\" ]; then p=$(cat \"$f\" 2>/dev/null); "
                        
                        
                        + "if [ -n \"$p\" ] && [ \"$p\" != \"$$\" ] "
                        + "&& tr '\\000' ' ' < \"/proc/$p/cmdline\" 2>/dev/null | grep -Eq 'youlong_server|sysd|stellar_server'; "
                        + "then kill -9 \"$p\" 2>/dev/null; fi; fi; done\n"
                        + "sleep 1\n"
                        + launch
                        + "sleep 1\n"
                        + "echo YL_SERVER_RESTARTED\n";
        try {
            String out = runAsRootDirect(script, 20000L);
            if (out != null && out.contains("YL_SERVER_RESTARTED")) return out;
        } catch (Throwable ignored) {
        }
        return "";
    }

    private static String runSuFromAppProcess(String suBin, String innerCommand, long timeoutMs) {
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(suBin, "-c", innerCommand);
            pb.redirectErrorStream(true);
            p = pb.start();
            try { p.getOutputStream().close(); } catch (Throwable ignored) {
            }
            final Process fp = p;
            final StringBuilder sb = new StringBuilder();
            Thread reader = new Thread(() -> {
                try {
                    byte[] buf = new byte[4096];
                    int n;
                    java.io.InputStream in = fp.getInputStream();
                    while ((n = in.read(buf)) != -1) {
                        sb.append(new String(buf, 0, n));
                    }
                } catch (Throwable ignored) {
                }
            });
            reader.start();
            boolean done = p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (!done) {
                p.destroyForcibly();
                try { reader.join(500); } catch (Throwable ignored) {
                }
                return null;
            }
            try { reader.join(1500); } catch (Throwable ignored) {
            }
            return sb.toString().trim();
        } catch (Throwable t) {
            return null;
        } finally {
            if (p != null) {
                try { p.destroy(); } catch (Throwable ignored) {
                }
            }
        }
    }

    













    public static boolean isRootAvailable() {
        long now = System.currentTimeMillis();
        
        if (rootCapAt > 0 && rootCap && now - rootCapAt < 60_000L) return true;
        
        
        if (rootCapAt > 0 && !rootCap && now - rootCapAt < 15_000L) return false;
        boolean available = false;
        StringBuilder tried = new StringBuilder();
        try {
            String self = StellarUtils.runCommand("id -u 2>/dev/null", 6000);
            tried.append("self=").append(trim(self).replace('\n', ' ')).append("; ");
            if (looksRoot(self)) {
                available = true;
                suMode = "direct";
            } else {
                
                
                if (fileExists(ADB_SU_REAL)) {
                    String[][] realForms = {
                            {"c", "-c 'id -u'"},
                            {"args", "0 id -u"},
                            {"s", "-s /system/bin/sh -c 'id -u'"}
                    };
                    for (String[] form : realForms) {
                        try {
                            String out = StellarUtils.runCommand(
                                    ADB_SU_REAL + " " + form[1] + " 2>/dev/null", 12000);
                            if (looksRoot(out)) {
                                available = true;
                                suMode = form[0];
                                detectedSu = ADB_SU_REAL;
                                tried.append(ADB_SU_REAL).append(" OK; ");
                                break;
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            if (!available) {
                
                
                String[] appBinsEarly = {"su", "/system/bin/su", "/data/local/tmp/su"};
                for (String bin : appBinsEarly) {
                    String out = runSuFromAppProcess(bin, "id -u", 8000);
                    if (looksRoot(out)) {
                        available = true;
                        suMode = "app";
                        detectedSu = bin;
                        tried.append("app-su ").append(bin).append(" OK; ");
                        break;
                    }
                    tried.append("app-su ").append(bin).append(" fail; ");
                }
            }
            if (!available) {
                java.util.LinkedHashSet<String> bins = new java.util.LinkedHashSet<>();
                String found = findSuPath();
                if (found != null) bins.add(found);
                
                
                bins.add("/data/adb/ksu/bin/su");
                bins.add("/data/adb/magisk/su");
                bins.add("/data/adb/ap/bin/su");
                bins.add("/system/bin/su");
                bins.add("/system/xbin/su");
                bins.add("/data/local/tmp/su");
                bins.add("/dev/su");
                bins.add("su");
                String[][] forms = {
                        {"c", "-c 'id -u'"},
                        {"args", "0 id -u"},
                        {"s", "-s /system/bin/sh -c 'id -u'"}
                };
                outer:
                for (String bin : bins) {
                    if (bin == null || bin.isEmpty()) continue;
                    
                    
                    if (bin.startsWith("/") && !fileExists(bin)
                            && !bin.equals("/system/bin/su")) continue;
                    
                    if (bin.startsWith("/") && looksLikeOurShim(bin)) continue;
                    for (String[] form : forms) {
                        String out;
                        try {
                            out = StellarUtils.runCommand(
                                    bin + " " + form[1] + " 2>/dev/null", 12000);
                        } catch (Throwable t) {
                            continue;
                        }
                        if (looksRoot(out)) {
                            available = true;
                            suMode = form[0];
                            detectedSu = bin;
                            tried.append(bin).append(" form=").append(form[0]).append(" OK; ");
                            break outer;
                        }
                        tried.append(bin).append(" form=").append(form[0]).append(" fail; ");
                    }
                }
                
                
                
                
                String markers = tempRootMarkers();
                if (!markers.isEmpty()) {
                    tried.append(" markers=[").append(markers).append("] retry; ");
                    
                    
                    String[] retryBins = {"/data/local/tmp/su", "su"};
                    String[][] retryForms = {{"c", "-c 'id -u'"}};
                    for (int round = 0; round < 1 && !available; round++) {
                        for (String bin : retryBins) {
                            if (bin == null || bin.isEmpty()) continue;
                            if (bin.startsWith("/") && !fileExists(bin)
                                    && !bin.equals("/system/bin/su")) continue;
                            if (bin.startsWith("/") && looksLikeOurShim(bin)) continue;
                            for (String[] form : retryForms) {
                                String out;
                                try {
                                    out = StellarUtils.runCommand(
                                            bin + " " + form[1] + " 2>/dev/null", 15000);
                                } catch (Throwable t) {
                                    continue;
                                }
                                if (looksRoot(out)) {
                                    available = true;
                                    suMode = form[0];
                                    detectedSu = bin;
                                    tried.append("retry ").append(bin)
                                            .append(" form=").append(form[0]).append(" OK; ");
                                    break;
                                }
                            }
                            if (available) break;
                        }
                        if (!available) {
                            try { Thread.sleep(3000L); } catch (InterruptedException ie) {
                                Thread.currentThread().interrupt();
                                break;
                            }
                        }
                    }
                }
                
                
                if (!available) {
                    String[] appBins = {"su", "/system/bin/su", "/data/local/tmp/su",
                            "/data/adb/ksu/bin/su"};
                    for (String bin : appBins) {
                        String out = runSuFromAppProcess(bin, "id -u", 8000);
                        if (looksRoot(out)) {
                            available = true;
                            suMode = "app";
                            detectedSu = bin;
                            tried.append("app-su ").append(bin).append(" OK; ");
                            break;
                        }
                        tried.append("app-su ").append(bin).append(" fail; ");
                    }
                }
            }
        } catch (Throwable t) {
            available = false;
        }
        rootCap = available;
        rootCapAt = now;
        try {
            RuntimeEventLog.log(MainActivity.getAppContext(), "ROOT",
                    "root_probe_" + (available ? "ok su=" + detectedSu + " mode=" + suMode
                            : "failed") + " tried=[" + tried + "]");
        } catch (Throwable ignored) {
        }
        return available;
    }

    private static boolean looksRoot(String out) {
        if (out == null) return false;
        String t = out.trim();
        if (t.isEmpty() || t.contains("NO_SU") || t.contains("not found")
                || t.contains("invalid") || t.contains("denied")) {
            return false;
        }
        return t.startsWith("0") || t.contains("uid=0");
    }

    
    private static volatile boolean rootCap = false;
    private static volatile long rootCapAt = 0L;

    
    public static void invalidateRootProbe() {
        rootCapAt = 0L;
        detectedSu = null;
    }
    
    private static volatile String suMode = "args";

    
    private static volatile String detectedSu = null;

    





    private static volatile String appCachedSu = null;

    
    private static volatile String suRealPath = null;

    





    private static String suCmd() {
        
        
        if ("app".equals(suMode)) {
            String cached = appCachedSu;
            if (cached != null && new java.io.File(cached).exists()) return cached;
            String d = detectedSu;
            return (d == null || d.isEmpty()) ? "su" : d;
        }
        String p = suRealPath;
        if (p != null) return p;
        try {
            String out = StellarUtils.runCommand(
                    "[ -x " + ADB_SU_REAL + " ] && echo YES || echo NO", 4000);
            if (out != null && out.contains("YES")) {
                suRealPath = ADB_SU_REAL;
                return ADB_SU_REAL;
            }
        } catch (Throwable ignored) {
        }
        String d = detectedSu;
        if (d != null && !d.isEmpty()) return d;
        return "su";
    }

    
    public static boolean isSuOurs(Context c) {
        return "active".equals(readStatus());
    }

    



    public static String readStatus() {
        try {
            String s = StellarUtils.runCommand("cat " + STATE_STATUS + " 2>/dev/null", 4000);
            if (s == null) return "";
            String t = s.trim();
            if (t.contains("\n")) t = t.substring(t.lastIndexOf('\n') + 1).trim();
            return t;
        } catch (Throwable t) {
            return "";
        }
    }

    
    public static String readHookTail() {
        try {
            String s = StellarUtils.runCommand("tail -n 6 " + STATE_LOG + " 2>/dev/null", 4000);
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    
    public static String describe(Context c) {
        String st = readStatus();
        boolean enabled = isEnabled(c);
        boolean temp = isTempSession(c);
        
        
        if (isFakeMode(c)) {
            
            return "已开启";
        }
        if (temp) {
            if (ChannelState.rootBrokerAlive()) return "临时 Root：会话级接管（重启后失效）";
            return "未接管：临时 Root 会话已失效（root 可能已被回收，重新拿到临时 root 后再开启）";
        }
        
        
        
        boolean moduleInstalled = isModuleInstalled(c);
        if (!enabled && moduleInstalled) {
            if (ensureModuleTakeover(c)) {
                return "永久 Root：模块已安装，已自动恢复接管（无需重复安装）";
            }
            return "未生效：模块已安装，但 root broker 未运行（请确认已授予 root 权限；"
                    + "无需重复安装，重启一次会自动生效）";
        }
        if (enabled && moduleInstalled && !ChannelState.rootBrokerAlive()) {
            ensureModuleTakeover(c);  
        }
        if (!enabled) {
            
            if ("active".equals(st) || "active-temp".equals(st)) {
                return "未接管：开关已关，但上次的入口覆盖还没还原干净（再点一次开关即可还原）";
            }
            return "未接管：防格机开关未开启";
        }
        if (!ChannelState.rootBrokerAlive()) {
            return "未接管：root broker 心跳消失（正在自动恢复；若 1 分钟仍无响应，请关掉再开启）";
        }
        refreshTakeoverFacts();
        if (!sGateOk) {
            return "未接管：入口校验未通过（$Y/ylsu --gate-check 没有输出 YLSU4）";
        }
        return "永久 Root：模块已接管（入口 " + sCoverCount + " 个，监护器 " + sSupdState + "）";
    }

    
    
    
    
    
    
    

    private static volatile long sFactsAt = 0L;
    private static volatile boolean sGateOk = false;
    private static volatile int sCoverCount = 0;
    private static volatile String sSupdState = "未知";

    private static void refreshTakeoverFacts() {
        long now = System.currentTimeMillis();
        if (now - sFactsAt < 5000L) return;
        sFactsAt = now;
        sGateOk = gateCheck();
        sCoverCount = coveredEntryCount();
        sSupdState = supdState();
    }

    






    public static boolean gateCheck() {
        try {
            String mark = runAsRoot(
                    "grep -aq YLSU4 " + ADB_Y_YLSH + " 2>/dev/null && echo YLSU4_MARK || echo NO\n",
                    8000L);
            if (mark == null || !mark.contains("YLSU4_MARK")) return false;
            String out = runAsRoot(ADB_Y_YLSH + " --gate-check 2>&1\n", 15000L);
            return out != null && out.contains("YLSU4");
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static boolean waitGateCheck(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(1000L, timeoutMs);
        do {
            if (gateCheck()) return true;
            try {
                Thread.sleep(500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return gateCheck();
            }
        } while (System.currentTimeMillis() < deadline);
        return gateCheck();
    }

    
    public static boolean waitBrokerHeartbeat(long timeoutMs) {
        long deadline = System.currentTimeMillis() + Math.max(1000L, timeoutMs);
        do {
            if (ChannelState.rootBrokerAlive()) return true;
            try {
                Thread.sleep(300L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return ChannelState.rootBrokerAlive();
            }
        } while (System.currentTimeMillis() < deadline);
        return ChannelState.rootBrokerAlive();
    }

    
    public static int coveredEntryCount() {
        try {
            String out = runAsRoot("wc -l < " + ADB_Y_COVERAGE + " 2>/dev/null\n", 8000L);
            if (out == null) return 0;
            for (String line : out.split("\n")) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                try {
                    int n = Integer.parseInt(t);
                    if (n >= 0 && n < 10000) return n;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    
    public static String supdState() {
        try {
            if (!rootFileExists(ADB_Y_YLSHUP)) return "缺失";
            String out = runAsRoot(ADB_Y_YLSHUP + " --probe 2>&1\n", 10000L);
            return out != null && out.contains("YLSUPD_OK") ? "正常" : "异常";
        } catch (Throwable t) {
            return "异常";
        }
    }

    
    
    
    
    
    
    
    

    
    private static String fakeSuWrapper() {
        return "#!/system/bin/sh\n"
                + "# " + FAKE_MARK + " 游龙安全护盾 伪 root（本机无真实 root）\n"
                + "YLRP_QDIR=${YLRP_QDIR:-" + FAKE_QDIR + "}\n"
                + "export YLRP_QDIR\n"
                + "exec " + FAKE_SHIM + " \"$@\"\n";
    }

    
    private static boolean deployFakeRoot(Context c) {
        try {
            String wrapperB64 = b64(fakeSuWrapper());
            String shim = readAsset("youlong_su.sh");
            String shield = readAsset("rootmodule/shield_text.sh");
            if (wrapperB64.isEmpty() || shim == null || shield == null) return false;
            String shimB64 = b64(shim);
            String shieldB64 = b64(shield);
            StringBuilder sb = new StringBuilder();
            sb.append("mkdir -p ").append(FAKE_DIR).append(" 2>/dev/null\n");
            sb.append("chmod 1777 ").append(FAKE_DIR).append(" 2>/dev/null\n");
            sb.append("mkdir -p ").append(FAKE_QDIR).append(" 2>/dev/null\n");
            sb.append("chmod 1733 ").append(FAKE_QDIR).append(" 2>/dev/null\n");
            sb.append("[ -f ").append(FAKE_LOG).append(" ] || : > ")
                    .append(FAKE_LOG).append(" 2>/dev/null\n");
            sb.append("chmod 0666 ").append(FAKE_LOG).append(" 2>/dev/null\n");
            sb.append(": > ").append(FAKE_CREATED).append(" 2>/dev/null; chmod 0666 ")
                    .append(FAKE_CREATED).append(" 2>/dev/null\n");
            sb.append("printf '%s' '").append(shimB64).append("' | base64 -d > ")
                    .append(FAKE_SHIM).append(" 2>/dev/null; chmod 0755 ")
                    .append(FAKE_SHIM).append(" 2>/dev/null\n");
            sb.append("printf '%s' '").append(shieldB64).append("' | base64 -d > ")
                    .append(FAKE_SHIELD).append(" 2>/dev/null; chmod 0644 ")
                    .append(FAKE_SHIELD).append(" 2>/dev/null\n");
            sb.append("printf 'stdin' > ").append(FAKE_QDIR)
                    .append("/.cap 2>/dev/null; chmod 0666 ")
                    .append(FAKE_QDIR).append("/.cap 2>/dev/null\n");
            sb.append("for p in");
            for (String p : FAKE_SU_PATHS) sb.append(" ").append(p);
            sb.append("; do\n");
            sb.append("  if [ -e \"$p\" ] && ! head -c 64 \"$p\" 2>/dev/null | grep -q '")
                    .append(FAKE_MARK).append("'; then continue; fi\n");
            sb.append("  mkdir -p \"${p%/*}\" 2>/dev/null; chmod 0755 \"${p%/*}\" 2>/dev/null\n");
            sb.append("  printf '%s' '").append(wrapperB64).append("' | base64 -d > \"$p\" 2>/dev/null || continue\n");
            sb.append("  chmod 0755 \"$p\" 2>/dev/null\n");
            sb.append("  echo \"$p\" >> ").append(FAKE_CREATED).append("\n");
            sb.append("done\n");
            sb.append("EXEC=0\n");
            sb.append("if [ -f ").append(FAKE_CREATED).append(" ]; then\n");
            sb.append("  while read -r p; do\n");
            sb.append("    [ -x \"$p\" ] || continue\n");
            sb.append("    if command -v timeout >/dev/null 2>&1; then\n");
            sb.append("      timeout 1 \"$p\" -c true >/dev/null 2>&1; rc=$?\n");
            sb.append("      case \"$rc\" in 124|0|1) EXEC=1 ;; esac\n");
            sb.append("    else\n");
            sb.append("      EXEC=1\n");
            sb.append("    fi\n");
            sb.append("  done < ").append(FAKE_CREATED).append("\n");
            sb.append("fi\n");
            sb.append("rm -f ").append(FAKE_QDIR).append("/* 2>/dev/null\n");
            sb.append("echo \"EXEC=$EXEC\"\n");
            sb.append("wc -l < ").append(FAKE_CREATED).append(" 2>/dev/null\n");
            String out = StellarUtils.runCommand(sb.toString(), 40000);
            if (out == null) return false;
            boolean countOk = false;
            for (String line : out.split("\n")) {
                String t = line.trim();
                if (t.equals("EXEC=1")) {
                    setFakeExecutable(c, true);
                } else if (t.equals("EXEC=0")) {
                    setFakeExecutable(c, false);
                } else if (t.matches("\\d+") && Integer.parseInt(t) > 0) {
                    countOk = true;
                }
            }
            if (countOk) {
                resetFakeSeen();
                return true;
            }
            return false;
        } catch (Throwable t) {
            logEvent(c, "fake_root_deploy_ex " + t);
            return false;
        }
    }

    
    private static void removeFakeRoot(Context c) {
        try {
            resetFakeSeen();
            StringBuilder sb = new StringBuilder();
            sb.append("if [ -f ").append(FAKE_CREATED).append(" ]; then\n");
            sb.append("  while read -r p; do\n");
            sb.append("    case \"$p\" in /data/local/tmp/su|/data/local/bin/su|/data/local/xbin/su)\n");
            sb.append("      if [ -f \"$p\" ] && head -c 64 \"$p\" 2>/dev/null | grep -q '")
                    .append(FAKE_MARK).append("'; then rm -f \"$p\"; fi ;;\n");
            sb.append("    esac\n");
            sb.append("  done < ").append(FAKE_CREATED).append("\n");
            sb.append("fi\n");
            sb.append("rm -rf ").append(FAKE_DIR).append("\n");
            StellarUtils.runCommand(sb.toString(), 15000);
        } catch (Throwable t) {
            logEvent(c, "fake_root_remove_ex " + t);
        }
    }

    
    private static volatile String fakeLastLine = "";

    private static void resetFakeSeen() {
        fakeLastLine = "";
    }

    public static void fakeRootMonitor(Context c) {
        try {
            if (c == null || !isEnabled(c) || !isFakeMode(c)) return;
            String out = StellarUtils.runCommand(
                    "tail -n 1 " + FAKE_LOG + " 2>/dev/null", 3000);
            String line = out == null ? "" : out.trim();
            if (line.isEmpty() || !line.contains("cmd=")) return;
            if (line.equals(fakeLastLine)) return;
            fakeLastLine = line;
            try {
                CommandAudit.record(c, "device", null, "fake_root: " + line,
                        null, "FAKE_ROOT_DENY");
            } catch (Throwable ignored) {
            }
            try {
                RuntimeEventLog.log(c, "ROOT", "伪 root 拦截: " + line);
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            
        }
    }

    
    
    

    
    private static void startScriptGuard(Context c) {
        try {
            
            
            
            if (!isFakeMode(c)) {
                ScriptGuard.stopAndRestore(c);
                if (isPermanentActive(c)) {
                    com.youlong.hd.shield.ShieldCore.ensureInitialized(c);
                }
                return;
            }
            if (!ScriptGuard.hasAllFiles()) {
                ScriptGuard.requestAllFiles(c);
            } else {
                ScriptGuard.ensureRunning(c);
            }
        } catch (Throwable ignored) {
        }
    }

    









    public static synchronized String enable(Context c) throws Exception {
        if (c == null) throw new Exception("context 为空");
        if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
            throw new Exception("内置特权还没就绪，无法接管 su");
        }
        
        rootCapAt = 0L;
        detectedSu = null;
        if (!isRootAvailable()) {
            
            recordDenied(c, "enable_no_root", "root 探测失败 markers=[" + tempRootMarkers() + "]");
            throw new Exception("未接管：没有检测到可用的 root。请先在 root 管理器"
                    + "（Magisk / KernelSU / APatch）里给『游龙安全护盾』授权后重试；"
                    + "如果本机只有临时 root，请改选「临时 root」。");
        }
        
        
        String realSu = findSuPath();
        if (realSu == null) {
            recordDenied(c, "enable_no_persistent_su", "findSuPath() 没有可接管的入口");
            throw new Exception("永久 Root 需要持久 root 管理器（Magisk / KernelSU / APatch）："
                    + "没有找到可接管的 su 入口。如果本机是临时 root，请改选「临时 root」。");
        }
        RootProvider.Probe capability = RootProvider.probe(realSu);
        if (capability.reason != null) {
            recordTakeoverState(c, capability, realSu, false);
            throw new Exception("永久 Root 需要持久 root 管理器（Magisk / KernelSU / APatch）："
                    + capability.userMessage());
        }
        suRealPath = null;
        setTempSession(c, false);
        setFakeMode(c, false);
        setEnabled(c, true);
        
        
        String missing = deployRuntimeFiles(c, realSu, false);
        if (missing != null) {
            rollbackEnable(c, false, "deploy_runtime_failed " + missing);
            throw new Exception(missing);
        }
        
        
        
        
        writeYFlags(c, "permanent");
        String modFs = moduleScript("post-fs-data.sh");
        if (modFs == null) {
            rollbackEnable(c, false, "module_missing");
            throw new Exception("永久 Root 模块未安装：缺少 "
                    + com.youlong.hd.shield.YlgateModule.MODULE_DIR + "/post-fs-data.sh。"
                    + "请先点「永久 root」安装模块。");
        }
        logTakeoverDiagnostics(c, realSu);
        runAsRoot("sh " + modFs + " 2>&1\n", 150000L);
        
        
        
        if (!ChannelState.rootBrokerAlive()) {
            startBrokerProcess();
            waitBrokerHeartbeat(10000L);
        }
        ensureKeeperProcess();
        
        if (!waitGateCheck(25000L)) {
            rollbackEnable(c, false, "gate_check_failed");
            throw new Exception("未接管：入口校验失败（$Y/ylsu --gate-check 没有输出 YLSU4）。"
                    + "已回滚，系统 su 未改动。");
        }
        if (!waitBrokerHeartbeat(20000L)) {
            rollbackEnable(c, false, "broker_hb_missing");
            throw new Exception("未接管：root broker 心跳没起来（入口已回滚，系统 su 未改动）。");
        }
        
        setSuPath(c, firstSuEntry());
        writeYFlags(c, "permanent");
        startBroker(c);
        try {
            RootProxyService.ensureStarted(c);
        } catch (Throwable ignored) {
        }
        startScriptGuard(c);
        try {
            com.youlong.hd.shield.ShieldCore.arm(c);
            com.youlong.hd.shield.ShieldCore.ensureInitialized(c);
        } catch (Throwable ignored) {
        }
        
        try {
            String killed = killUnauthorizedRootProcesses(c);
            if (killed != null && !killed.trim().startsWith("0")) {
                logEvent(c, "killed_unauthorized_root_apps " + killed.trim());
                com.youlong.hd.shield.ShieldAudit.record(c, "root", -1, "",
                        "kill_unauthorized", "", "ALLOW", killed.trim());
            }
        } catch (Throwable ignored) {
        }
        try {
            CommandAudit.record(c, "device", null,
                    "permanent_takeover_ok su=" + realSu + " gate=YLSU4 broker=alive",
                    null, "TAKEOVER_PERMANENT");
        } catch (Throwable ignored) {
        }
        sFactsAt = 0L;   
        return describe(c);
    }
    







    public static String enableFake(Context c) throws Exception {
        if (c == null) throw new Exception("context 为空");
        if (!deployFakeRoot(c)) {
            throw new Exception("伪 root 模式启用失败：本机放不下伪 su 入口"
                    + "（/data/local/tmp/su 等路径不可写或被系统禁止执行）");
        }
        setEnabled(c, true);
        setSuPath(c, "");
        setTempSession(c, false);
        setFakeMode(c, true);
        fakeUpgradeAt = System.currentTimeMillis();   
        startBroker(c);
        try {
            RootProxyService.ensureStarted(c);
        } catch (Throwable ignored) {
        }
        try {
            FakeRootBroker.ensureRunning(c);
        } catch (Throwable ignored) {
        }
        try {
            startScriptGuard(c);
        } catch (Throwable ignored) {
        }
        try {
            CommandAudit.record(c, "device", null,
                    "fake_root_mode deployed paths=" + java.util.Arrays.toString(FAKE_SU_PATHS)
                            + " exec=" + isFakeExecutable(c),
                    null, "TAKEOVER_FAKE_ROOT");
        } catch (Throwable ignored) {
        }
        if (!isFakeExecutable(c)) {
            return "已开启";
        }
        return "已开启";
    }

    












    




    private static void cleanupTempLeftovers(Context c) {
        try {
            String script =
                    "M=/data/adb/modules/youlong_gate; U=/data/adb/modules_update/youlong_gate; "
                            + "if [ -f \"$M/teardown.sh\" ]; then sh \"$M/teardown.sh\" >/dev/null 2>&1; fi; "
                            + "p=$(cat /data/adb/youlong/broker.lock/pid 2>/dev/null); "
                            + "case \"$p\" in ''|*[!0-9]*) : ;; *) kill -9 \"$p\" 2>/dev/null ;; esac; "
                            + "rm -rf \"$M\" \"$U\" /data/adb/youlong/broker.lock; "
                            + "echo CLEAN_OK";
            String out = runAsRoot(script, 12000L);
            logEvent(c, "temp_cleanup out=" + firstLine(out));
        } catch (Throwable t) {
            logEvent(c, "temp_cleanup failed=" + t.getMessage());
        }
    }

    public static synchronized String enableTempSession(Context c, String suHint) throws Exception {
        if (c == null) throw new Exception("context 为空");
        if (!isRootAvailable()) {
            recordDenied(c, "temp_no_root", "临时 root 探测失败 markers=[" + tempRootMarkers() + "]");
            throw new Exception("未接管：没有检测到可用的 root。临时 Root 需要先用提权工具"
                    + "（月虹提权助手 / KernelSU late-load 等）拿到 root，并给本应用授权。");
        }
        
        String terr = com.youlong.hd.shield.YlgateModule.deployTempScripts(c);
        if (terr != null) throw new Exception(terr);
        
        
        
        cleanupTempLeftovers(c);
        
        
        
        
        String perr = com.youlong.hd.shield.YlgateModule.deployModulePayload(c);
        if (perr != null) throw new Exception(perr);
        setEnabled(c, true);
        setSuPath(c, "");
        setTempSession(c, true);
        setFakeMode(c, false);
        String realSu = (suHint != null && !suHint.trim().isEmpty()) ? suHint.trim() : findSuPath();
        logEvent(c, "temp_takeover_start su=" + (realSu == null ? "none" : realSu));
        
        String missing = deployRuntimeFiles(c, realSu, true);
        if (missing != null) {
            rollbackEnable(c, true, "temp_deploy_failed " + missing);
            throw new Exception(missing);
        }
        
        String out = runAsRoot("if [ -x " + ADB_INSTALL_TEMP + " ]; then "
                + "sh " + ADB_INSTALL_TEMP + " 2>&1; echo YL_TEMP_RC=$?; "
                + "else echo YL_TEMP_MISSING; fi\n", 60000L);
        logEvent(c, "temp_install_temp out=[" + firstLine(out) + "]");
        if (out == null || out.contains("YL_TEMP_MISSING")) {
            rollbackEnable(c, true, "temp_install_script_missing");
            throw new Exception("临时 Root 未接管：$Y/install_temp.sh 不可执行（资源已回滚）");
        }
        
        
        
        
        if (!waitGateCheck(20000L) && !ChannelState.rootBrokerAlive()) {
            rollbackEnable(c, true, "temp_gate_check_failed");
            throw new Exception("临时 Root 未接管：入口校验失败（$Y/ylsu --gate-check 没有输出 YLSU4）。"
                    + "已回滚，系统 su 未改动。");
        }
        if (!waitBrokerHeartbeat(15000L)) {
            
            startBrokerProcess();
            if (!waitBrokerHeartbeat(10000L)) {
                rollbackEnable(c, true, "temp_broker_hb_missing");
                throw new Exception("临时 Root 未接管：root broker 心跳没起来（已回滚，系统 su 未改动）。");
            }
        }
        
        setSuPath(c, firstSuEntry());
        writeYFlags(c, "temp");
        writeTempMarkers(c, realSu);
        startBroker(c);
        try {
            RootProxyService.ensureStarted(c);
        } catch (Throwable ignored) {
        }
        startScriptGuard(c);
        try {
            CommandAudit.record(c, "device", null,
                    "temp_takeover_session su=" + (realSu == null ? "none" : realSu)
                            + " gate=YLSU4 broker=alive",
                    null, "TAKEOVER_TEMP_SESSION");
        } catch (Throwable ignored) {
        }
        sFactsAt = 0L;
        return describe(c);
    }

    
    public static synchronized String disable(Context c) {
        boolean wasTemp = isTempSession(c);
        boolean wasFake = isFakeMode(c);
        
        boolean wasReal = !wasFake && (isEnabled(c) || wasTemp);
        setEnabled(c, false);
        setTempSession(c, false);
        
        try {
            com.youlong.hd.warden.Sentinel.stop();
        } catch (Throwable ignored) {
        }
        try {
            com.youlong.hd.warden.WardenCore.invalidate();
        } catch (Throwable ignored) {
        }
        
        try {
            ScriptGuard.stopAndRestore(c);
        } catch (Throwable ignored) {
        }
        if (wasFake) {
            FakeRootBroker.stop();
            removeFakeRoot(c);
            setFakeMode(c, false);
            setFakeExecutable(c, true);
        }
        try {
            RootProxyService.stop(c);
        } catch (Throwable ignored) {
        }
        
        
        
        try {
            rootCapAt = 0L;
            detectedSu = null;
            isRootAvailable();
        } catch (Throwable ignored) {
        }
        String out = "";
        
        
        if (wasTemp) {
            out += runAsRootEither("if [ -x " + ADB_TEARDOWN_TEMP + " ]; then sh " + ADB_TEARDOWN_TEMP
                    + " 2>&1; echo YL_TEMP_TD_RC=$?; else echo YL_TEMP_TD_MISSING; fi\n", 60000L);
        }
        
        String modTeardown = moduleScript("teardown.sh");
        if (modTeardown != null) {
            out += runAsRootEither("sh " + modTeardown + " 2>&1\n", 90000L);
        } else {
            
            
            out += runAsRootEither(legacyRestoreScript(), 90000L);
        }
        
        String cleanup = "rm -f " + ADB_FLAG + " " + ADB_MODE + " " + TEMP_FLAG + " " + TEMP_TARGETS
                + " " + ADB_INSTALL_TEMP + " " + ADB_TEARDOWN_TEMP + "\n"
                + "rm -rf /data/adb/modules/youlong_gate /data/adb/modules_update/youlong_gate "
                + "/dev/ylgate_upper /dev/ylgate_work\n"
                + "echo YL_CLOSED\n";
        String closed = runAsRootEither(cleanup, 30000L);
        logEvent(c, "disable closed=[" + firstLine(closed) + "] out=[" + firstLine(out) + "]");
        try {
            com.youlong.hd.shield.YlgateModule.clearPrefs(c);
        } catch (Throwable ignored) {
        }
        appCachedSu = null;
        
        
        try {
            String gateState = gateOrFlagState();
            if (gateNeedsAttention(gateState)) {
                writeRestoreRequest();
            } else {
                new java.io.File("/data/local/tmp/youlong/q/.restore_request").delete();
            }
        } catch (Throwable ignored) {
        }
        sFactsAt = 0L;
        
        String gateState = gateOrFlagState();
        boolean gateVerified = gateState != null && gateState.contains("YL_CHECK_DONE");
        if (wasReal && !gateVerified) {
            return "已关闭，但当前无法确认我们的 su 入口是否已还原；已留下还原请求，"
                    + "重启后系统 su 会恢复。（还原输出：" + trim(out) + "）";
        }
        if (wasReal && gateNeedsAttention(gateState)) {
            return "已关闭，但当前这次启动仍残留我们的 su 入口；请重启一次，重启后系统 su 会恢复。"
                    + "（还原输出：" + trim(out) + "）";
        }
        suRealPath = null;
        return wasTemp ? "已关闭，临时接管的 su 入口已还原（系统未做永久改动）"
                : (wasFake ? "无 root：已关闭，伪 su 入口与脚本防护已移除（系统未做永久改动）"
                : "已关闭，系统 su 已还原");
    }

    






    private static String legacyRestoreScript() {
        StringBuilder sb = new StringBuilder();
        sb.append("# v1 遗留钩子：拆掉 service.d / $Y 里的旧 hook（v2 不再使用）\n");
        sb.append("if [ -x ").append(ADB_UNHOOK).append(" ]; then sh ").append(ADB_UNHOOK)
                .append(" --purge 2>&1 || true; fi\n");
        sb.append("rm -f ").append(ADB_HOOK).append(" ").append(ADB_HOOK_LOCAL).append("\n");
        sb.append("for p in");
        for (String p : SU_TARGETS) sb.append(' ').append(p);
        sb.append("; do\n");
        sb.append("  [ -e \"$p\" ] || continue\n");
        sb.append("  grep -aq '").append(GATE_MARK).append("' \"$p\" 2>/dev/null || continue\n");
        sb.append("  umount \"$p\" 2>/dev/null || umount -l \"$p\" 2>/dev/null\n");
        sb.append("done\n");
        sb.append("if grep -qs 'upperdir=/dev/ylgate_upper' /proc/mounts 2>/dev/null; then "
                + "umount /system/bin 2>/dev/null || umount -l /system/bin 2>/dev/null; fi\n");
        
        sb.append("if [ -x /data/adb/ksud ]; then v=$(cat ").append(ADB_DIR)
                .append("/ksu_su_compat 2>/dev/null); case \"$v\" in 0|1) ;; *) v=1 ;; esac; "
                + "/data/adb/ksud feature set su_compat \"$v\" >/dev/null 2>&1; fi\n");
        sb.append("rm -f ").append(ADB_DIR).append("/ksu_su_compat\n");
        sb.append("echo YL_LEGACY_RESTORE_DONE\n");
        return sb.toString();
    }

    
    private static String gateOrFlagState() {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("([ -e ").append(ADB_FLAG).append(" ] && echo YLFLAG); ");
            
            sb.append("for p in");
            for (String p : SU_TARGETS) sb.append(' ').append(p);
            sb.append("; do [ -e \"$p\" ] && grep -aq '").append(GATE_MARK)
                    .append("' \"$p\" 2>/dev/null && echo YLGATE; done; ");
            sb.append("grep -qs 'upperdir=/dev/ylgate_upper' /proc/mounts 2>/dev/null && echo YLOVERLAY; ");
            sb.append("echo YL_CHECK_DONE");
            
            
            return runAsRootEither(sb.toString(), 15000L);
        } catch (Throwable t) {
            return "";
        }
    }

    
    private static boolean gateNeedsAttention(String gateState) {
        if (gateState == null || !gateState.contains("YL_CHECK_DONE")) return true;
        return gateState.contains("YLFLAG") || gateState.contains("YLGATE")
                || gateState.contains("YLOVERLAY");
    }

    





    private static void writeRestoreRequest() {
        try {
            java.io.File dir = new java.io.File("/data/local/tmp/youlong/q");
            if (!dir.exists()) dir.mkdirs();
            java.io.File f = new java.io.File(dir, ".restore_request");
            java.io.FileOutputStream out = new java.io.FileOutputStream(f, false);
            out.write(("restore " + System.currentTimeMillis() + "\n").getBytes("UTF-8"));
            out.close();
            try {
                f.setReadable(true, false);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    







    public static void onBoot(Context c) {
        if (c == null || !isTempSession(c)) return;
        try {
            String st = readStatus();
            boolean active = "active-temp".equals(st) || "active".equals(st);
            if (active && ChannelState.rootBrokerAlive()) {
                
                return;
            }
            setEnabled(c, false);
            setTempSession(c, false);
            setSuPath(c, "");
            logEvent(c, "temp_takeover_expired st=" + st
                    + " broker_alive=" + ChannelState.rootBrokerAlive()
                    + "（临时 root 会话已结束，标记已清理）");
        } catch (Throwable t) {
            logEvent(c, "temp_takeover_cleanup_ex " + t);
        }
    }

    






    private static void logShimSourceApk(String shimPlain) throws Exception {
        Context ctx = MainActivity.getAppContext();
        if (ctx == null) return;
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        byte[] d = md.digest(shimPlain.getBytes("UTF-8"));
        StringBuilder hex = new StringBuilder(d.length * 2);
        for (byte b : d) hex.append(String.format("%02x", b));
        String bootId = "unknown";
        try {
            java.io.File f = new java.io.File("/proc/sys/kernel/random/boot_id");
            try (java.io.BufferedReader br = new java.io.BufferedReader(new java.io.FileReader(f))) {
                String line = br.readLine();
                if (line != null && !line.trim().isEmpty()) bootId = line.trim();
            }
        } catch (Throwable ignored) {
        }
        RuntimeEventLog.log(ctx, "ROOT",
                "shim_source=apk boot_id=" + bootId + " ts=" + System.currentTimeMillis()
                        + " sha=" + hex);
    }

    
















    









    private static void recordTakeoverState(Context ctx, RootProvider.Probe p, String suPath,
                                            boolean tempMode) {
        String detail = (tempMode ? "takeover_temp_mode " : "takeover_refused ") + p.summary()
                + " su=" + suPath;
        String decision = tempMode ? "TAKEOVER_TEMP_MODE" : "TAKEOVER_REFUSED";
        try {
            RuntimeEventLog.log(ctx, "ROOT", detail);
        } catch (Throwable ignored) {
        }
        try {
            CommandAudit.record(ctx, "device", null, detail, null, decision);
        } catch (Throwable ignored) {
        }
    }

    private static void logTakeoverDiagnostics(Context ctx, String suPath) {
        try {
            String script = ""
                    + "echo DIAG_BEGIN\n"
                    
                    
                    + "if [ -L " + suPath + " ]; then echo su_path_kind=symlink; "
                    + "elif [ -f " + suPath + " ]; then echo su_path_kind=file; "
                    + "else echo su_path_kind=missing; fi\n"
                    + "echo su_link=$(readlink -f " + suPath + " 2>/dev/null)\n"
                    + "for p in /data/adb/magisk/su /data/adb/ksu/bin/su /data/adb/ap/bin/su; do "
                    + "[ -x $p ] && echo persistent_su=$p; done\n"
                    + "[ -d /data/adb/service.d ] && echo service_d=yes || echo service_d=no\n"
                    + "echo system_ro_count=$(grep ' /system ' /proc/mounts | head -1 | cut -d' ' -f4 "
                    + "| tr ',' '\\n' | grep -c '^ro$')\n"
                    + "echo DIAG_END\n";
            String out = runAsRootScript(script, suPath, 15000);
            try {
                RuntimeEventLog.log(ctx, "ROOT",
                        "takeover_diag su=" + suPath + " begin>>>" + (out == null ? "(无输出)" : out) + "<<<end");
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
            
        }
    }

    





















    private static String deployRuntimeFiles(Context ctx, String realSu, boolean tempMode) {
        try {
            
            String shim = readAssetText(ctx, "youlong_su.sh");
            if (isEmpty(shim)) return "资源缺失: youlong_su.sh";
            String broker = readAssetText(ctx, "rootmodule/broker.sh");
            if (isEmpty(broker)) return "资源缺失: rootmodule/broker.sh";
            String launch = readAssetText(ctx, "rootmodule/broker_launch.sh");
            if (isEmpty(launch)) return "资源缺失: rootmodule/broker_launch.sh";
            String keeper = readAssetText(ctx, "rootmodule/keeper.sh");
            if (isEmpty(keeper)) return "资源缺失: rootmodule/keeper.sh";
            String shieldText = readAssetText(ctx, "rootmodule/shield_text.sh");
            if (isEmpty(shieldText)) return "资源缺失: rootmodule/shield_text.sh";
            String sensitive = readAssetText(ctx, "rootmodule/sensitive_paths.txt");
            if (isEmpty(sensitive)) return "资源缺失: rootmodule/sensitive_paths.txt";
            String readonly = readAssetText(ctx, "rootmodule/readonly_words.txt");
            if (isEmpty(readonly)) return "资源缺失: rootmodule/readonly_words.txt";
            byte[] ylsu = readRawByAbi(ctx, "ylsu");
            if (ylsu == null || ylsu.length == 0) return "资源缺失: ylsu_" + abiSuffix();
            byte[] ylsupd = readRawByAbi(ctx, "ylsupd");
            if (ylsupd == null || ylsupd.length == 0) {
                
                
                return "资源缺失: ylsupd_" + abiSuffix();
            }
            
            String manifest = sha256Hex(broker) + "  broker.sh\n"
                    + sha256Hex(shieldText) + "  shield_text.sh\n"
                    + sha256Hex(shim) + "  su.sh\n"
                    + sha256Hex(ylsupd) + "  ylsupd\n";
            
            String dirs = "mkdir -p " + ADB_DIR + " " + STATE_DIR + " " + QUEUE_DIR + "\n"
                    + "chown 0:0 " + ADB_DIR + " 2>/dev/null || true\n"
                    + "chmod 0710 " + ADB_DIR + "\n"
                    + "chmod 0755 " + STATE_DIR + "\n"
                    + "chmod 1733 " + QUEUE_DIR + "\n"
                    + "chcon u:object_r:app_data_file:s0 " + STATE_DIR + " 2>/dev/null || true\n"
                    + "chcon u:object_r:app_data_file:s0 " + QUEUE_DIR + " 2>/dev/null || true\n"
                    + "echo YL_DIRS_OK\n";
            String dout = runAsRoot(dirs, 15000L);
            if (dout == null || !dout.contains("YL_DIRS_OK")) {
                return "写入失败: /data/adb/youlong 目录不可写（root 权限不足？）";
            }
            
            
            if (!replaceRootFile(ADB_SHIM, shim, true)) return "写入失败: $Y/su.sh";
            if (!replaceRootFile(ADB_Y_BROKER, broker, true)) return "写入失败: $Y/broker.sh";
            if (!replaceRootFile(ADB_Y_LAUNCH, launch, true)) return "写入失败: $Y/broker_launch.sh";
            if (!replaceRootFile(ADB_Y_KEEPER, keeper, true)) return "写入失败: $Y/keeper.sh";
            if (!replaceRootFile(ADB_Y_SHIELD_TEXT, shieldText, true)) {
                return "写入失败: $Y/shield_text.sh";
            }
            if (!writeRootFile(ADB_Y_SENSITIVE, sensitive, false)) {
                return "写入失败: $Y/sensitive_paths.txt";
            }
            if (!writeRootFile(ADB_Y_READONLY, readonly, false)) {
                return "写入失败: $Y/readonly_words.txt";
            }
            if (!writeRootFile(ADB_Y_MANIFEST, manifest, false)) {
                return "写入失败: $Y/broker.sh.sha256";
            }
            
            if (!replaceRootFile(ADB_Y_YLSH, ylsu, true)) return "写入失败: $Y/ylsu";
            if (!replaceRootFile(ADB_Y_YLSHUP, ylsupd, true)) return "写入失败: $Y/ylsupd";
            runAsRoot("chcon u:object_r:system_file:s0 " + ADB_Y_YLSH + " 2>/dev/null || true\n"
                    + "chcon u:object_r:system_file:s0 " + ADB_Y_YLSHUP + " 2>/dev/null || true\n"
                    + "chown 0:0 " + ADB_Y_YLSH + " " + ADB_Y_YLSHUP + " 2>/dev/null || true\n"
                    + "echo YL_CHCON_OK\n", 10000L);
            
            if (!writeRootFile(ADB_Y_DELETE_POLICY, DeletePolicy.get(ctx) + "\n", false)) {
                return "写入失败: $Y/delete_policy";
            }
            String mu = brokerBypassUids(ctx);
            if (!writeRootFile(STATE_DIR + "/manager_uid", mu + "\n", false)) {
                return "写入失败: manager_uid";
            }
            writeRootFile(ADB_DIR + "/manager_uid", mu + "\n", false);
            if (!writeRootFile(ADB_MODE, (tempMode ? "temp" : "permanent") + "\n", false)) {
                return "写入失败: $Y/mode";
            }
            
            if (realSu != null && !realSu.trim().isEmpty()) {
                String rs = realSu.trim();
                String cp = "cp -f " + rs + " " + ADB_SU_REAL + " 2>/dev/null || true\n"
                        + "chown 0:0 " + ADB_SU_REAL + " 2>/dev/null || true\n"
                        + "chmod 4755 " + ADB_SU_REAL + " 2>/dev/null || true\n"
                        + "[ -x " + ADB_SU_REAL + " ] && echo YL_SUREAL_OK\n";
                String so = runAsRoot(cp, 15000L);
                if (so == null || !so.contains("YL_SUREAL_OK")) {
                    
                    
                    logEvent(ctx, "su_real_copy_failed su=" + rs);
                }
                if ("app".equals(suMode)) {
                    
                    
                    String ao = runAsRoot("cp -f " + rs + " " + WORK_DIR + "/appsu 2>/dev/null || true\n"
                            + "chmod 0755 " + WORK_DIR + "/appsu 2>/dev/null || true\n"
                            + "chown 0:0 " + WORK_DIR + "/appsu 2>/dev/null || true\n"
                            + "[ -f " + WORK_DIR + "/appsu ] && echo YL_APPSU_OK\n", 15000L);
                    if (ao != null && ao.contains("YL_APPSU_OK")) appCachedSu = WORK_DIR + "/appsu";
                }
            }
            
            if (tempMode) {
                if (!writeRootFile(TEMP_FLAG, "1\n", false)) return "写入失败: $Y/temp_session";
                if (realSu != null && !realSu.trim().isEmpty()) {
                    writeRootFile(TEMP_TARGETS, realSu.trim() + "\n", false);
                } else {
                    runAsRoot("rm -f " + TEMP_TARGETS + "\n", 8000L);
                }
            } else {
                runAsRoot("rm -f " + TEMP_FLAG + " " + TEMP_TARGETS + "\n", 8000L);
            }
            
            if (!verifyRootFileSha(ADB_Y_BROKER, broker)) return "写入校验失败: $Y/broker.sh";
            if (!verifyRootFileSha(ADB_Y_MANIFEST, manifest)) {
                return "写入校验失败: $Y/broker.sh.sha256";
            }
            if (!verifyRootFileSha(ADB_Y_YLSH, ylsu)) return "写入校验失败: $Y/ylsu";
            if (!verifyRootFileSha(ADB_Y_YLSHUP, ylsupd)) return "写入校验失败: $Y/ylsupd";
            
            if (!writeRootFile(ADB_FLAG, "1\n", false)) return "写入失败: $Y/enabled";
            runAsRoot("chmod 0600 " + ADB_FLAG + " " + ADB_MODE + " " + TEMP_FLAG
                    + " 2>/dev/null || true\n"
                    + "chmod 0600 " + ADB_Y_DELETE_POLICY + " 2>/dev/null || true\n"
                    + "chmod 0644 " + ADB_Y_READONLY + " " + ADB_Y_SENSITIVE + " "
                    + ADB_Y_MANIFEST + " 2>/dev/null || true\n", 10000L);
            try {
                logShimSourceApk(shim);
            } catch (Throwable ignored) {
            }
            return null;
        } catch (Throwable t) {
            logEvent(ctx, "deploy_runtime_ex " + t);
            return "写入失败: " + t;
        }
    }

    
    private static void writeYFlags(Context c, String mode) {
        String m = "temp".equals(mode) ? "temp" : "permanent";
        try {
            writeRootFile(ADB_MODE, m + "\n", false);
            writeRootFile(ADB_FLAG, "1\n", false);
            runAsRoot("chmod 0600 " + ADB_FLAG + " " + ADB_MODE + " 2>/dev/null || true\n", 8000L);
        } catch (Throwable ignored) {
        }
    }

    
    private static void writeTempMarkers(Context c, String realSu) {
        try {
            if (!isTempSession(c)) return;
            writeRootFile(TEMP_FLAG, "1\n", false);
            if (realSu != null && !realSu.trim().isEmpty()) {
                writeRootFile(TEMP_TARGETS, realSu.trim() + "\n", false);
            }
            runAsRoot("chmod 0600 " + TEMP_FLAG + " 2>/dev/null || true\n", 8000L);
        } catch (Throwable ignored) {
        }
    }

    
    private static String moduleScript(String name) {
        try {
            String p = com.youlong.hd.shield.YlgateModule.MODULE_DIR + "/" + name;
            return rootFileExists(p) ? p : null;
        } catch (Throwable t) {
            return null;
        }
    }

    



    private static void rollbackEnable(Context c, boolean tempMode, String reason) {
        logEvent(c, "takeover_rollback reason=" + reason + " temp=" + tempMode);
        try {
            if (tempMode) {
                if (rootFileExists(ADB_TEARDOWN_TEMP)) {
                    runAsRoot("sh " + ADB_TEARDOWN_TEMP + " 2>&1\n", 60000L);
                }
            } else {
                String td = moduleScript("teardown.sh");
                if (td != null) {
                    runAsRoot("sh " + td + " 2>&1\n", 90000L);
                } else {
                    runAsRoot(legacyRestoreScript(), 90000L);
                }
            }
            runAsRoot("rm -f " + ADB_FLAG + " " + ADB_MODE + " " + TEMP_FLAG + " "
                    + TEMP_TARGETS + "\n", 15000L);
        } catch (Throwable ignored) {
        }
        setEnabled(c, false);
        setTempSession(c, false);
        try {
            CommandAudit.record(c, "device", null, "takeover_rollback " + reason,
                    null, "TAKEOVER_FAILED");
        } catch (Throwable ignored) {
        }
    }

    
    private static void recordDenied(Context c, String code, String detail) {
        logEvent(c, code + " " + detail);
        try {
            CommandAudit.record(c, "device", null, code + " " + detail, null, "TAKEOVER_REFUSED");
        } catch (Throwable ignored) {
        }
    }

    






    private static void startBrokerProcess() { startBrokerProcess(false); }

    
    public static void restartBrokerProcess() {
        startBrokerProcess(true);
    }

    private static void startBrokerProcess(boolean recovery) {
        String script = "if [ -x " + ADB_Y_LAUNCH + " ]; then "
                + "if command -v setsid >/dev/null 2>&1; then "
                + "( nohup setsid /system/bin/sh " + ADB_Y_LAUNCH
                + " >>" + ADB_DIR + "/broker.log 2>&1 </dev/null & ); "
                + "else ( nohup /system/bin/sh " + ADB_Y_LAUNCH
                + " >>" + ADB_DIR + "/broker.log 2>&1 </dev/null & ); fi; "
                + "echo YL_BROKER_LAUNCHED; else echo YL_BROKER_LAUNCH_MISSING; fi\n";
        try {
            String out = recovery ? runAsRootDirect(script, 15000L)
                    : runAsRoot(script, 15000L);
            if (out == null || !out.contains("YL_BROKER_LAUNCHED")) {
                logEvent(MainActivity.getAppContext(), "broker_launch_missing recovery=" + recovery);
            }
        } catch (Throwable ignored) {
        }
    }

    
    private static void ensureKeeperProcess() { ensureKeeperProcess(false); }

    private static void ensureKeeperProcess(boolean recovery) {
        try {
            String check = "pgrep -f 'keeper\\.sh' >/dev/null 2>&1 && echo RUN\n";
            String out = recovery ? runAsRootDirect(check, 8000L) : runAsRoot(check, 8000L);
            if (out != null && out.contains("RUN")) return;
            String kp = ADB_Y_KEEPER;
            String run = "( nohup setsid /system/bin/sh " + kp + " >>" + ADB_DIR
                    + "/keeper.log 2>&1 </dev/null & )\n";
            if (recovery) runAsRootDirect(run, 10000L);
            else runAsRoot(run, 10000L);
        } catch (Throwable ignored) {
        }
    }

    
    private static String writeAppCacheScript(String scriptText) {
        try {
            Context ctx = MainActivity.getAppContext();
            java.io.File dir = ctx != null
                    ? new java.io.File(ctx.getCacheDir(), "ylroot")
                    : new java.io.File("/data/local/tmp");
            if (!dir.exists() && !dir.mkdirs()) return null;
            java.io.File f = new java.io.File(dir, "s" + System.nanoTime() + ".sh");
            java.io.FileOutputStream fos = new java.io.FileOutputStream(f);
            try {
                fos.write(scriptText.getBytes("UTF-8"));
                fos.flush();
                fos.getFD().sync();
            } finally {
                try { fos.close(); } catch (Throwable ignored) {
                }
            }
            
            f.setReadable(true, false);
            f.setExecutable(true, false);
            return f.getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    
    private static String firstLine(String s) {
        if (s == null) return "";
        String t = s.trim();
        int nl = t.indexOf('\n');
        if (nl > 0) t = t.substring(0, nl);
        if (t.length() > 160) t = t.substring(0, 160) + "…";
        return t;
    }

    
    
    
    
    
    
    

    



    private static String runAsRootDirect(String script, long timeoutMs) {
        try {
            String file = writeAppCacheScript(script);
            if (file == null) return "";
            String[] bins = new String[]{
                    ADB_SU_REAL, appCachedSu, detectedSu, findSuPath(),
                    "/debug_ramdisk/su", "/data/adb/ksu/bin/su",
                    "/data/adb/magisk/su", "/system/bin/su"
            };
            java.util.LinkedHashSet<String> tried = new java.util.LinkedHashSet<>();
            for (String bin : bins) {
                if (bin == null || bin.isEmpty() || !tried.add(bin)) continue;
                String out = runSuFromAppProcess(bin, "sh " + file, timeoutMs);
                if (out != null) {
                    try { new java.io.File(file).delete(); } catch (Throwable ignored) {}
                    return out;
                }
            }
            try { new java.io.File(file).delete(); } catch (Throwable ignored) {}
        } catch (Throwable t) {
            logEvent(MainActivity.getAppContext(), "recover_direct_ex " + t);
        }
        return "";
    }

    
    public static String runAsRoot(String script, long timeoutMs) {        
        
        
        if (!"app".equals(suMode)
                && (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission())) {
            return "";
        }
        try {
            String out = runAsRootScript(script, suCmd(), timeoutMs);
            return out == null ? "" : out;
        } catch (Throwable t) {
            Context c = MainActivity.getAppContext();
            logEvent(c, "run_as_root_ex " + t);
            return "";
        }
    }

    



    private static String runAsRootEither(String script, long timeoutMs) {
        String out = runAsRoot(script, timeoutMs);
        if (!isEmpty(out)) return out;
        try {
            String direct = runAsRootDirect(script, timeoutMs);
            return direct == null ? "" : direct;
        } catch (Throwable t) {
            return "";
        }
    }

    
    public static boolean writeRootFile(String path, byte[] data, boolean executable) {
        if (path == null || data == null) return false;
        final int chunk = 24 * 1024;   
        StringBuilder sb = new StringBuilder();
        sb.append(": > ").append(path).append(" || exit 9\n");
        for (int off = 0; off < data.length; off += chunk) {
            int n = Math.min(chunk, data.length - off);
            String b64 = android.util.Base64.encodeToString(
                    data, off, n, android.util.Base64.NO_WRAP);
            sb.append("printf '%s' '").append(b64).append("' | base64 -d >> ")
                    .append(path).append(" || exit 9\n");
        }
        sb.append("chmod ").append(executable ? "0755" : "0644").append(' ')
                .append(path).append(" 2>/dev/null || true\n");
        sb.append("chown 0:0 ").append(path).append(" 2>/dev/null || true\n");
        sb.append("echo YL_WROTE\n");
        String out = runAsRoot(sb.toString(), 40000L);
        if (out != null && out.contains("YL_WROTE")) return true;
        
        
        try {
            String direct = runAsRootDirect(sb.toString(), 40000L);
            return direct != null && direct.contains("YL_WROTE");
        } catch (Throwable ignored) {
            return false;
        }
    }

    
    public static boolean writeRootFile(String path, String content, boolean executable) {
        if (path == null) return false;
        byte[] data = content == null ? new byte[0]
                : content.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return writeRootFile(path, data, executable);
    }

    






    public static boolean replaceRootFile(String path, byte[] data, boolean executable) {
        if (path == null || data == null) return false;
        if (!writeRootFile(path + ".new", data, executable)) return false;
        String out = runAsRootEither("mv -f " + path + ".new " + path + " 2>/dev/null "
                + "&& echo YL_MOVED\n", 10000L);
        return out != null && out.contains("YL_MOVED");
    }

    
    public static boolean replaceRootFile(String path, String content, boolean executable) {
        if (content == null) return false;
        return replaceRootFile(path,
                content.getBytes(java.nio.charset.StandardCharsets.UTF_8), executable);
    }

    
    public static String readRootFile(String path, int maxBytes) {
        if (path == null) return "";
        try {
            String out = runAsRoot("cat " + path + " 2>/dev/null | head -c "
                    + Math.max(1, maxBytes) + "\n", 10000L);
            return out == null ? "" : out;
        } catch (Throwable t) {
            return "";
        }
    }

    
    public static boolean rootFileExists(String path) {
        if (path == null) return false;
        try {
            String out = runAsRoot("[ -e " + path + " ] && echo YES || echo NO\n", 8000L);
            return out != null && out.contains("YES");
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static boolean verifyRootFileSha(String path, byte[] expected) {
        if (path == null || expected == null) return false;
        String want = sha256Hex(expected);
        if (want.isEmpty()) return false;
        String out = runAsRoot("sha256sum " + path + " 2>/dev/null\n", 10000L);
        return out != null && out.contains(want);
    }

    
    public static boolean verifyRootFileSha(String path, String content) {
        if (content == null) return false;
        return verifyRootFileSha(path, content.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    
    private static boolean isEmpty(String s) {
        return s == null || s.isEmpty();
    }

    
    private static String sha256Hex(String text) {
        if (text == null) return "";
        return sha256Hex(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    
    private static String sha256Hex(byte[] data) {
        if (data == null) return "";
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(data);
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }


    





    public static String readAssetText(Context c, String name) {
        if (name == null || name.isEmpty()) return null;
        Context ctx = c != null ? c : MainActivity.getAppContext();
        if (ctx == null) return null;
        InputStream in = null;
        try {
            in = ctx.getAssets().open(name);
            byte[] raw = AssetsEncryptor.readAllBytes(in);
            byte[] plain;
            try {
                plain = AssetsEncryptor.decrypt(raw);
            } catch (Throwable notEncrypted) {
                
                plain = raw;
            }
            return new String(plain, "UTF-8");
        } catch (Throwable t) {
            Log.w(TAG, "读 assets 资源失败: " + name + " -> " + t);
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    
    private static String readAsset(String name) {
        return readAssetText(null, name);
    }

    
    public static String abiSuffix() {
        try {
            String abi = (Build.SUPPORTED_ABIS != null && Build.SUPPORTED_ABIS.length > 0)
                    ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
            if (abi.contains("x86")) return "x86_64";
            if (abi.contains("arm64")) return "arm64";
            return "armv7";
        } catch (Throwable t) {
            return "arm64";
        }
    }

    
    public static byte[] readRawByAbi(Context c, String base) {
        if (c == null || base == null) return null;
        try {
            int id;
            String abi = abiSuffix();
            if ("x86_64".equals(abi)) {
                id = "ylsu".equals(base) ? R.raw.ylsu_x86_64 : R.raw.ylsupd_x86_64;
            } else if ("arm64".equals(abi)) {
                id = "ylsu".equals(base) ? R.raw.ylsu_arm64 : R.raw.ylsupd_arm64;
            } else {
                id = "ylsu".equals(base) ? R.raw.ylsu_armv7 : R.raw.ylsupd_armv7;
            }
            return readRawResource(c, id);
        } catch (Throwable t) {
            Log.w(TAG, "按 ABI 读 raw 资源失败: " + base + " -> " + t);
            return null;
        }
    }

    private static byte[] readRawResource(Context ctx, int id) {
        if (ctx == null) ctx = MainActivity.getAppContext();
        if (ctx == null) return null;
        InputStream in = null;
        try {
            in = ctx.getResources().openRawResource(id);
            if (in == null) return null;
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        } catch (Throwable t) {
            Log.w(TAG, "读 raw 原生资源失败: id=" + id + " -> " + t);
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    
    private static String whitelistUids(Context c) {
        StringBuilder sb = new StringBuilder();
        try {
            String raw = c.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getString("whitelist_pkgs", "");
            if (raw != null && !raw.isEmpty()) {
                for (String p : raw.split(",")) {
                    String t = p.trim();
                    if (t.isEmpty()) continue;
                    try {
                        int uid = c.getPackageManager().getPackageUid(t, 0);
                        String[] owners = c.getPackageManager().getPackagesForUid(uid);
                        
                        if (uid > 0 && owners != null && owners.length == 1 && t.equals(owners[0])) {
                            sb.append(' ').append(uid);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return sb.toString().trim();
    }

    
    private static String managerUids(Context ctx) {        String[] pkgs = {"com.topjohnwu.magisk", "me.weishu.kernelsu",
                "me.bmax.apatch", "com.rifsxd.ksunext", "io.github.vvb2060.magisk"};
        StringBuilder sb = new StringBuilder();
        for (String p : pkgs) {
            try {
                int uid = ctx.getPackageManager().getPackageUid(p, 0);
                if (uid > 0) {
                    if (sb.length() > 0) sb.append(' ');
                    sb.append(uid);
                }
            } catch (Throwable ignored) {
            }
        }
        
        
        if (sb.length() == 0) {
            try {
                String s = StellarUtils.runCommand("pm list packages -U 2>/dev/null", 8000);
                if (s != null) {
                    for (String line : s.split("\n")) {
                        String t = line.trim();
                        for (String p : pkgs) {
                            if (!t.startsWith("package:" + p + " ")) continue;
                            int i = t.indexOf("uid:");
                            if (i < 0) continue;
                            try {
                                int uid = Integer.parseInt(t.substring(i + 4).trim());
                                if (uid > 0 && sb.indexOf(" " + uid) < 0
                                        && !sb.toString().equals(String.valueOf(uid))) {
                                    if (sb.length() > 0) sb.append(' ');
                                    sb.append(uid);
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        return sb.toString();
    }

    
    private static String brokerBypassUids(Context ctx) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        for (String group : new String[]{managerUids(ctx), whitelistUids(ctx)}) {
            if (group == null) continue;
            for (String id : group.trim().split("\\s+")) {
                if (!id.isEmpty()) ids.add(id);
            }
        }
        StringBuilder out = new StringBuilder();
        for (String id : ids) {
            if (out.length() > 0) out.append(' ');
            out.append(id);
        }
        return out.toString();
    }

    
    public static boolean syncWhitelistToBroker(Context ctx) {
        if (ctx == null) return false;
        try {
            if (!isTakeoverActive(ctx)) return false;
            String ids = brokerBypassUids(ctx);
            boolean local = writeRootFile(STATE_DIR + "/manager_uid", ids + "\n", false);
            boolean adb = writeRootFile(ADB_DIR + "/manager_uid", ids + "\n", false);
            return local && adb;
        } catch (Throwable ignored) {
            return false;
        }
    }

    






    private static final AtomicBoolean ROOT_PROC_SCAN_RUNNING = new AtomicBoolean(false);

    public static String killUnauthorizedRootProcesses(Context c) {
        if (c == null) return "0";
        
        
        if (!isEnabled(c)) return "0";
        
        if (!ROOT_PROC_SCAN_RUNNING.compareAndSet(false, true)) return "0";
        try {
            int own = c.getApplicationInfo().uid;
            String mgr = "";
            try {
                String m = StellarUtils.runCommand(
                        "cat /data/local/tmp/youlong/manager_uid 2>/dev/null", 3000);
                if (m != null && !m.startsWith("ERROR")) {
                    StringBuilder sb = new StringBuilder();
                    for (String t : m.trim().split("[^0-9]+")) {
                        if (!t.isEmpty()) sb.append(' ').append(t);
                    }
                    mgr = sb.toString().trim();
                }
            } catch (Throwable ignored) {
            }
            
            
            String wl = whitelistUids(c);
            String cmd = "own=" + own + "; mgr=' " + mgr + " '; wl=' " + wl + " '; "
                    + "pids=$(ps -A -o PID,UID,LABEL 2>/dev/null | awk "
                    + "-v own=\"$own\" -v mgr=\"$mgr\" -v wl=\"$wl\" "
                    + "'$1 ~ /^[0-9]+$/ && $2+0 >= 10000 && $2+0 != own "
                    + "&& index(mgr, \" \" $2 \" \") == 0 "
                    + "&& index(wl, \" \" $2 \" \") == 0 "
                    + "&& $3 ~ /su|magisk|ksud/ {print $1}'); "
                    + "n=0; killed=''; "
                    + "for pid in $pids; do kill -9 \"$pid\" 2>/dev/null "
                    + "&& { n=$((n+1)); killed=\"$killed $pid\"; }; done; "
                    + "echo \"$n$killed\"";
            String out = StellarUtils.runCommand(cmd, 8000);
            return out == null || out.trim().isEmpty() ? "0" : out.trim();
        } catch (Throwable t) {
            return "0";
        } finally {
            ROOT_PROC_SCAN_RUNNING.set(false);
        }
    }

    





    private static String runAsRootScript(String scriptText, String suBinary, long timeoutMs)
            throws Exception {
        
        
        if (suMode == null || suMode.isEmpty()) {
            try {
                rootCapAt = 0L;
                detectedSu = null;
                isRootAvailable();
            } catch (Throwable ignored) {
            }
        }
        if ("app".equals(suMode)) {
            
            
            
            String file = writeAppCacheScript(scriptText);
            if (file == null) throw new Exception("写临时脚本失败（应用缓存不可写）");
            try {
                String out = runSuFromAppProcess(suCmd(), "sh " + file, timeoutMs);
                if (out == null) {
                    throw new Exception("通过应用 su 执行脚本超时（请确认 root 管理器已授权本应用）");
                }
                return out;
            } finally {
                try { new java.io.File(file).delete(); } catch (Throwable ignored) {
                }
            }
        }
        String file = WORK_DIR + "/.yl_tmp_" + System.nanoTime() + ".sh";
        String b64 = android.util.Base64.encodeToString(
                scriptText.getBytes("UTF-8"), android.util.Base64.NO_WRAP);
        String write = "mkdir -p " + WORK_DIR + " && echo " + b64
                + " | base64 -d > " + file + " && chmod 0700 " + file + " && echo W_OK";
        String w = StellarUtils.runCommand(write, 10000);
        if (w == null || !w.contains("W_OK")) {
            
            
            
            String appScript = writeAppCacheScript(scriptText);
            if (appScript != null) {
                try {
                    String out = runSuFromAppProcess(suCmd(), "sh " + appScript, timeoutMs);
                    if (out != null) return out;
                } catch (Throwable ignored) {
                } finally {
                    try { new java.io.File(appScript).delete(); } catch (Throwable ignored) {}
                }
            }
            
            
            String altDir = ADB_DIR + "/tmp";
            String alt = altDir + "/yl_" + System.nanoTime() + ".sh";
            String altWrite = "mkdir -p " + altDir + " && echo " + b64
                    + " | base64 -d > " + alt + " && chmod 0700 " + alt + " && echo W_OK";
            String aw = StellarUtils.runCommand(altWrite, 10000);
            if (aw != null && aw.contains("W_OK")) {
                file = alt;
            } else {
                String fallbackDir = WORK_DIR + "/tmp";
                String fallback = fallbackDir + "/yl_" + System.nanoTime() + ".sh";
                String fw = StellarUtils.runCommand(
                        "mkdir -p " + fallbackDir + " && echo " + b64
                                + " | base64 -d > " + fallback
                                + " && chmod 0700 " + fallback + " && echo W_OK", 10000);
                if (fw == null || !fw.contains("W_OK")) {
                    throw new Exception("写临时脚本失败：" + trim(w));
                }
                file = fallback;
            }
        }
        String run;
        if ("direct".equals(suMode)) {
            
            run = "sh " + file;
        } else if ("c".equals(suMode)) {
            run = suBinary + " -c " + shellQuote("sh " + file);
        } else {
            run = suBinary + " 0 sh " + file;
        }
        String out = StellarUtils.runCommand(
                run + "; rc=$?; rm -f " + file + "; echo RC=$rc", timeoutMs);
        return out == null ? "" : out;
    }

    






    private static String findSuPath() {
        String[] candidates = {
                "/debug_ramdisk/su",         
                "/data/adb/ksu/bin/su",      
                "/data/adb/magisk/su",       
                "/data/adb/ap/bin/su",       
                "/system/bin/su",            
                "/system/xbin/su",           
                "/sbin/su", "/system/sbin/su", "/vendor/bin/su",
                "/su/bin/su",
                
                
                
                "/data/local/tmp/su",
                "/data/local/bin/su",
                "/dev/su",
                "/dev/ylsu/su",
                "/system/local/bin/su"
        };
        StringBuilder cmd = new StringBuilder();
        for (String p : candidates) {
            cmd.append("if [ -f ").append(p).append(" ]; then echo ").append(p).append("; fi; ");
        }
        
        cmd.append("for d in /data/local/tmp /data/local/bin /dev /data/adb; do "
                + "[ -f \"$d/su\" ] && [ -x \"$d/su\" ] && echo \"$d/su\"; done; ");
        cmd.append("command -v su 2>/dev/null");
        try {
            String out = StellarUtils.runCommand(cmd.toString(), 8000);
            if (out != null) {
                for (String line : out.split("\n")) {
                    String t = line.trim();
                    if (!t.startsWith("/") || !t.contains("su")) continue;
                    if (t.contains("/data/local/tmp/youlong/")) continue; 
                    
                    
                    
                    if (looksLikeOurShim(t)) continue;
                    return t;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    
    private static boolean looksLikeOurShim(String path) {
        try {
            String out = StellarUtils.runCommand(
                    "if head -c 200 '" + path.replace("'", "") + "' 2>/dev/null | grep -q YLRP; "
                            + "then echo SHIM; "
                            + "elif grep -a -q -E 'youlong|ylsu|YL_ROOT_SHELL|YLFR1' '"
                            + path.replace("'", "") + "' 2>/dev/null; "
                            + "then echo SHIM; else echo OK; fi", 3000);
            return out != null && out.contains("SHIM");
        } catch (Throwable t) {
            return false;
        }
    }

    
    
    

    














    public static void startBroker(final Context ctx) {
        if (ctx == null) return;
        if (!isEnabled(ctx)) return;
        boolean first = SERVER_STARTED.compareAndSet(false, true);
        logEvent(ctx, "broker_start first=" + first + " pid=" + android.os.Process.myPid()
                + " (notice-only)");
        if (!first) return;
        
        
        writeReadonlyWordsExpected(ctx);
        
        PhoenixCommandGuard.exportLimits(ctx);
        
        RootBrokerNotice.start(ctx);
    }

    
    private static void logEvent(Context ctx, String msg) {
        try {
            RuntimeEventLog.log(ctx, "ROOT", msg);
        } catch (Throwable ignored) {
        }
    }

    









    private static void writeReadonlyWordsExpected(Context ctx) {
        try {
            java.io.InputStream in = ctx.getAssets().open("rootmodule/readonly_words.txt");
            byte[] raw = AssetsEncryptor.readAllBytes(in);
            in.close();
            byte[] plain;
            try {
                plain = AssetsEncryptor.decrypt(raw);
            } catch (Throwable notEncrypted) {
                plain = raw;
            }
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(plain);
            StringBuilder hex = new StringBuilder(d.length * 2);
            for (byte b : d) hex.append(String.format("%02x", b));
            java.io.File f = new java.io.File(ctx.getFilesDir(), "readonly_words.expected.sha");
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(f, false)) {
                fo.write(hex.toString().getBytes("UTF-8"));
            }
            Log.i(TAG, "readonly_words.expected.sha 已写入 bytes=" + plain.length
                    + " sha=" + hex.substring(0, 12));
        } catch (Throwable t) {
            Log.w(TAG, "写 readonly_words.expected.sha 失败（只读直通将保持关闭）", t);
            try {
                RuntimeEventLog.log(ctx, "ROOT", "ASSET_DECRYPT_FAILED readonly_words: " + t);
            } catch (Throwable ignored) {}
        }
    }

    private static volatile long rbmAt = 0L;
    private static volatile boolean rbm = false;

    





    static boolean rootBrokerMode() {
        long now = System.currentTimeMillis();
        if (rbmAt != 0L && now - rbmAt < 5000L) return rbm;
        rbmAt = now;
        try {
            rbm = ChannelState.rootBrokerAlive();
        } catch (Throwable t) {
            rbm = false;
        }
        return rbm;
    }

    
    public static String readTakeoverStatus() {
        try {
            String s = StellarUtils.runCommand(
                    "cat " + STATE_DIR + "/takeover_status 2>/dev/null", 4000);
            return s == null ? "" : s.trim();
        } catch (Throwable t) {
            return "";
        }
    }

    
    
    
    
    
    
    
    
    

    










    public static synchronized void autoTakeoverTick(Context c) {
        try {
            if (c == null || !isEnabled(c)) return;
            if (isFakeMode(c)) {
                
                
                long now = System.currentTimeMillis();
                if (now - fakeUpgradeAt < 120_000L) return;
                
                if (FakeRootBroker.isBusy()) return;
                fakeUpgradeAt = now;
                rootCapAt = 0L;
                detectedSu = null;
                if (!isRootAvailable()) return;
                logEvent(c, "fake_root_upgrade_real_root");
                try {
                    disable(c);
                    String msg = enable(c);
                    logEvent(c, "fake_root_upgrade_ok " + msg);
                } catch (Throwable t) {
                    logEvent(c, "fake_root_upgrade_fail " + t.getMessage());
                }
                return;
            }
            if (ChannelState.rootBrokerAlive()) return;      
            
            
            
            
            
            if (!isTempSession(c) && !isPermanentActive(c) && !isPermanentDeployed(c)) {
                long now = System.currentTimeMillis();
                if (now - autoTakeoverAt < 60_000L) return;
                autoTakeoverAt = now;
                rootCapAt = 0L;
                detectedSu = null;
                if (!isRootAvailable()) return;
                logEvent(c, "takeover_retry_after_failure");
                try {
                    String msg = enableTempSession(c, findSuPath());
                    logEvent(c, "takeover_retry_ok " + msg);
                } catch (Throwable t) {
                    logEvent(c, "takeover_retry_fail " + t.getMessage());
                }
                return;
            }
            if (!isTempSession(c)) return;                   
            long now = System.currentTimeMillis();
            if (now - autoTakeoverAt < 60_000L) return;      
            autoTakeoverAt = now;
            rootCapAt = 0L;
            detectedSu = null;
            if (!isRootAvailable()) return;
            logEvent(c, "temp_session_recover_triggered");
            try {
                String msg = enableTempSession(c, findSuPath());
                logEvent(c, "temp_session_recover_ok " + msg);
            } catch (Throwable t) {
                logEvent(c, "temp_session_recover_fail " + t.getMessage());
            }
        } catch (Throwable t) {
            logEvent(c, "auto_takeover_ex " + t);
        }
    }

    private static volatile long autoTakeoverAt = 0L;
    private static volatile long fakeUpgradeAt = 0L;

    






    public static void watchdogTick(Context c) {
        try {
            if (c == null || !isEnabled(c) || isFakeMode(c)) return;
            if (ChannelState.rootBrokerAlive()) {
                
                
                try {
                    String cov = readRootFile(ADB_Y_COVERAGE, 128 * 1024);
                    
                    
                    if (!isEmpty(cov) && cov.contains("\tfailed\t")) {
                        logEvent(c, "coverage_gap 发现未覆盖的 su 入口，重跑入口覆盖");
                        recoverTakeover(c);
                    }
                } catch (Throwable ignored) {
                }
                return;
            }
            logEvent(c, "broker_watchdog_restart temp=" + isTempSession(c)
                    + " pid=" + android.os.Process.myPid());
            recoverTakeover(c);
        } catch (Throwable t) {
            logEvent(c, "broker_watchdog_ex " + t);
        }
    }

    




    private static void recoverTakeover(Context c) {
        try {
            
            String lock = runAsRootDirect(
                    "L=" + ADB_DIR + "/broker.lock; p=$(cat \"$L/pid\" 2>/dev/null); "
                            + "if [ -n \"$p\" ] && [ -r /proc/$p/cmdline ] && "
                            + "tr '\\000' ' ' </proc/$p/cmdline 2>/dev/null | grep -q 'broker\\.sh'; "
                            + "then echo YL_LOCK_ALIVE; else rm -rf \"$L\"; echo YL_LOCK_CLEARED; fi\n",
                    12000L);
            logEvent(c, "broker_lock " + firstLine(lock));
            if (isTempSession(c)) {
                if (rootFileExists(ADB_INSTALL_TEMP)) {
                    runAsRootDirect("sh " + ADB_INSTALL_TEMP + " 2>&1\n", 60000L);
                }
                if (!waitBrokerHeartbeat(6000L)) startBrokerProcess(true);
            } else {
                String modFs = moduleScript("post-fs-data.sh");
                if (modFs != null) runAsRootDirect("sh " + modFs + " 2>&1\n", 150000L);
                if (!ChannelState.rootBrokerAlive()) startBrokerProcess(true);
                ensureKeeperProcess(true);
            }
            boolean ok = waitBrokerHeartbeat(8000L);
            logEvent(c, "recover_takeover_result ok=" + ok);
        } catch (Throwable t) {
            logEvent(c, "recover_takeover_ex " + t);
        }
    }


    
    
    

    
    private static boolean fileExists(String path) {
        try {
            String out = StellarUtils.runCommand("[ -x " + path + " ] && echo YES || echo NO", 5000);
            return out != null && out.contains("YES");
        } catch (Throwable t) {
            return false;
        }
    }

    private static String b64(String s) {
        try {
            return android.util.Base64.encodeToString(
                    (s == null ? "" : s).getBytes("UTF-8"), android.util.Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static String shellQuote(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String trim(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 200 ? t.substring(0, 200) + "…" : t;
    }
}
