// 业务逻辑
package com.youlong.hd.shield;

import android.util.Base64;

import java.io.File;
import java.nio.charset.StandardCharsets;


public final class ShieldShell {

    public static final String DIR = "/data/adb/shield";
    public static final String BIN = DIR + "/bin";
    public static final String CONF = DIR + "/conf";
    public static final String LOGS = DIR + "/logs";
    public static final String SERVICE_D = "/data/adb/service.d";

    private ShieldShell() {}

    public static String run(String command, long timeoutMs) {
        try {
            String out = com.youlong.hd.StellarUtils.runCommand(command, timeoutMs);
            return out == null ? "" : out;
        } catch (Throwable t) {
            return "ERROR:" + t;
        }
    }

    public static String runRoot(String command, long timeoutMs) {
        return run(command, timeoutMs);
    }

    public static boolean isRoot() {
        
        
        
        
        
        try {
            if (com.youlong.hd.RootProxy.isRootAvailable()) return true;
        } catch (Throwable ignored) {
        }
        
        String out = run("id -u 2>/dev/null", 3000).trim();
        if ("0".equals(out)) return true;
        
        
        String[] probes = {
                "/system_ext/bin/magisk su -c 'id -u' 2>/dev/null",
                "/debug_ramdisk/su -c 'id -u' 2>/dev/null",
                "/data/adb/ksu/bin/su -c 'id -u' 2>/dev/null",
                "/system/bin/su -c 'id -u' 2>/dev/null",
                "/system/xbin/su -c 'id -u' 2>/dev/null",
                "su -c 'id -u' 2>/dev/null"
        };
        for (String cmd : probes) {
            out = run(cmd, 8000).trim();
            if ("0".equals(out)) return true;
        }
        return false;
    }

    public static boolean exists(String path) {
        return run("[ -e " + quote(path) + " ] && echo 1 || echo 0", 3000).contains("1");
    }

    public static void ensureDirs() {
        run("mkdir -p " + BIN + " " + CONF + " " + LOGS + " " + SERVICE_D
                + " && chmod 0755 " + DIR + " " + BIN + " " + CONF + " " + LOGS, 5000);
    }

    public static boolean writeFile(String path, String content) {
        try {
            byte[] bytes = content == null ? new byte[0]
                    : content.getBytes(StandardCharsets.UTF_8);
            String b64 = Base64.encodeToString(bytes, Base64.NO_WRAP);
            String parent = path.contains("/") ? path.substring(0, path.lastIndexOf('/')) : "";
            String cmd = (parent.isEmpty() ? "" : "mkdir -p " + quote(parent) + " && ")
                    + "printf '%s' '" + b64 + "' | base64 -d > " + quote(path)
                    + " && chmod 0600 " + quote(path);
            String out = run(cmd + " 2>&1; echo SHIELD_WROTE", 6000);
            return out.contains("SHIELD_WROTE");
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean writeExecutable(String path, String content) {
        if (!writeFile(path, content)) return false;
        run("chmod 0755 " + quote(path), 3000);
        return true;
    }

    public static String readFile(String path) {
        return run("cat " + quote(path) + " 2>/dev/null", 4000);
    }

    public static boolean remove(String path) {
        return run("rm -rf " + quote(path), 5000).isEmpty()
                || !exists(path);
    }

    public static String quote(String s) {
        if (s == null) return "''";
        return "'" + s.replace("'", "'\\''") + "'";
    }

    public static String serviceScript() {
        return "#!/system/bin/sh\n"
                + "# 游龙安全护盾 Shield Core 开机自启（非 Magisk/KSU 模块）\n"
                + "LOG=" + LOGS + "/boot.log\n"
                + "mkdir -p " + LOGS + " 2>/dev/null\n"
                + "echo \"$(date) shield boot start\" >> \"$LOG\" 2>/dev/null\n"
                + "/system/bin/am start-foreground-service -n com.youlong.hd/.RootProxyService >/dev/null 2>&1\n"
                + "echo \"$(date) shield boot done\" >> \"$LOG\" 2>/dev/null\n";
    }
}
