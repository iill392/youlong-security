// 特权逻辑
package com.youlong.hd;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
















public final class RootProvider {

    public static final String MAGISK = "MAGISK";
    public static final String KERNELSU = "KernelSU";
    public static final String APATCH = "APatch";
    public static final String OTHER = "other";
    public static final String NO_VERSION = "NO_VERSION";
    
    public static final String PROBE_TIMEOUT = "probe_timeout";
    public static final String PROBE_FAILED = "probe_failed";

    
    public static final String R_NO_PERSISTENT = "no_persistent_root";
    public static final String R_TIMEOUT = "probe_timeout";
    public static final String R_FAILED = "probe_failed";

    
    private static final String[] MANAGERS = {
            "/data/adb/magisk",   
            "/data/adb/ksu",      
            "/data/adb/ap",       
    };
    private static final String SERVICE_D = "/data/adb/service.d";
    





    private static final long PROBE_TIMEOUT_MS = 8000L;

    private RootProvider() {
    }

    
    public static final class Facts {
        public final String provider;
        
        public final String managerDir;
        public final boolean serviceDPre;
        public final boolean suBindMounted;

        public Facts(String provider, String managerDir, boolean serviceDPre, boolean suBindMounted) {
            this.provider = provider;
            this.managerDir = managerDir;
            this.serviceDPre = serviceDPre;
            this.suBindMounted = suBindMounted;
        }
    }

    









    public static String decide(Facts f) {
        if (f == null) return R_FAILED;
        if (PROBE_TIMEOUT.equals(f.provider)) return R_TIMEOUT;
        if (PROBE_FAILED.equals(f.provider)) return R_FAILED;
        if (f.managerDir == null) return R_NO_PERSISTENT;
        return null;
    }

    
    public static final class Probe {
        public final String provider;
        public final String managerDir;
        public final boolean serviceDPre;
        public final boolean suBindMounted;
        public final String reason;

        Probe(String provider, String managerDir, boolean serviceDPre,
              boolean suBindMounted, String reason) {
            this.provider = provider;
            this.managerDir = managerDir;
            this.serviceDPre = serviceDPre;
            this.suBindMounted = suBindMounted;
            this.reason = reason;
        }

        
        public String summary() {
            return "reason=" + (reason == null ? "ok" : reason)
                    + " su_provider=" + provider
                    + " manager=" + (managerDir == null ? "-" : managerDir)
                    + " service_d=" + serviceDPre
                    + " su_bind_mount=" + suBindMounted;
        }

        
        public String userMessage() {
            if (R_TIMEOUT.equals(reason)) {
                
                
                return "探测 root 类型超时（本次未启用一次性反代理）。可重试一次；"
                        + "若持续超时，说明当前 root 环境的 su 响应过慢。";
            }
            if (R_FAILED.equals(reason)) {
                return "没能探测到这台设备的 root 类型（" + provider + "），本次未启用一次性反代理。"
                        + "请确认 root 仍然可用后重试。";
            }
            
            
            
            return "当前是临时 root，本次只开启一次性反代理（持久接管需要 Magisk / KernelSU / APatch）：\n"
                    + "· 走 ADB 反代 / 内置特权通道的 root 命令：照常审查并留审计\n"
                    + "· 应用直接调 su、或已经拿到 root 的进程：只记录，不拦截\n"
                    + "· 重启后临时 root 本身即失效，与本功能无关";
        }
    }

    
















    public static Probe probe(String suPath) {
        String provider = probeVersion(suPath);
        String manager = findManagerViaShell();
        boolean serviceD = dirExistsViaShell(SERVICE_D);
        boolean bind = suBindMounted();
        String managerOrPath = manager != null ? manager
                : (isPersistentSuPath(suPath) ? "su-path:" + suPath : null);

        String reason = decide(new Facts(provider, managerOrPath, serviceD, bind));
        return new Probe(provider, managerOrPath, serviceD, bind, reason);
    }

    
    private static String findManagerViaShell() {
        try {
            String out = StellarUtils.runCommand(
                    "for d in /data/adb/magisk /data/adb/ksu /data/adb/ap; do "
                            + "[ -d \"$d\" ] && echo \"$d\"; done 2>/dev/null", 4000);
            if (out == null) return null;
            String found = null;
            for (String line : out.split("\n")) {
                String t = line.trim();
                if (t.startsWith("/data/adb/")) found = t;
            }
            return found;
        } catch (Throwable t) {
            return null;
        }
    }

    
    private static boolean dirExistsViaShell(String path) {
        try {
            String out = StellarUtils.runCommand(
                    "[ -d " + path + " ] && echo YES || echo NO", 3000);
            return out != null && out.contains("YES");
        } catch (Throwable t) {
            return false;
        }
    }

    






    private static boolean isPersistentSuPath(String suPath) {
        if (suPath == null || suPath.isEmpty()) return false;
        String p = suPath.trim();
        if (!p.startsWith("/")) return false;
        return p.startsWith("/system/") || p.startsWith("/sbin/")
                || p.startsWith("/debug_ramdisk/") || p.startsWith("/vendor/bin/")
                || p.startsWith("/data/adb/") || p.startsWith("/su/");
    }

    
    private static String probeVersion(String suPath) {
        if (suPath == null || suPath.isEmpty()) return PROBE_FAILED;
        try {
            
            String cmd = suPath + " -c 'su --version 2>/dev/null || echo NO_VERSION'";
            String out = StellarUtils.runCommand(cmd, PROBE_TIMEOUT_MS);
            if (out == null) return PROBE_TIMEOUT;
            String v = out.trim();
            if (v.isEmpty()) return PROBE_TIMEOUT;
            String up = v.toUpperCase(java.util.Locale.ROOT);
            if (up.contains("MAGISK")) return MAGISK;
            if (up.contains("KERNELSU") || up.contains("KSU")) return KERNELSU;
            if (up.contains("APATCH")) return APATCH;
            if (up.contains("NO_VERSION")) return NO_VERSION;
            return OTHER;
        } catch (Throwable t) {
            return PROBE_FAILED;
        }
    }

    
    private static boolean suBindMounted() {
        BufferedReader br = null;
        try {
            br = new BufferedReader(new FileReader("/proc/mounts"));
            String line;
            while ((line = br.readLine()) != null) {
                if (line.contains("/system/bin/su") || line.contains("/data/adb/youlong")) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) {
                try {
                    br.close();
                } catch (Throwable ignored) {
                }
            }
        }
        return false;
    }
}
