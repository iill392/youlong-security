// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;







public final class ZygiskShield {

    public static final String MODULE_ID = "youlong_zygisk";
    public static final String MODULE_DIR = "/data/adb/modules/" + MODULE_ID;

    private static final String MODULE_PROP =
            "id=youlong_zygisk\n"
            + "name=YL Zygisk Root Gate\n"
            + "version=1.0\n"
            + "versionCode=1\n"
            + "author=YL\n"
            + "description=YL root gate zygisk module\n";

    private static final String SERVICE_SH =
            "#!/system/bin/sh\n"
            + "MODDIR=${0%/*}\n"
            + "YLDIR=/data/adb/youlong\n"
            + "if [ -x \"$YLDIR/ylsu\" ]; then\n"
            + "  cp -f \"$YLDIR/ylsu\" /data/y 2>/dev/null\n"
            + "  chmod 0755 /data/y 2>/dev/null\n"
            + "  chown 0:0 /data/y 2>/dev/null\n"
            + "  chcon u:object_r:system_file:s0 /data/y 2>/dev/null\n"
            + "fi\n"
            + "[ -x \"$YLDIR/broker_launch.sh\" ] && \"$YLDIR/broker_launch.sh\" >/dev/null 2>&1 &\n"
            + "i=0; while [ $i -lt 60 ]; do [ \"$(getprop sys.boot_completed)\" = \"1\" ] && break; sleep 2; i=$((i+1)); done\n"
            + "am start-foreground-service -n com.youlong.hd/.RootProxyService >/dev/null 2>&1\n";

    private ZygiskShield() {
    }

    public static String install(Context c) {
        if (c == null) return "FAIL null context";
        if (!ShieldShell.isRoot()) return "FAIL 需要 root";
        if (!zygiskAvailable(c)) {
            return "FAIL 本机未检测到 Zygisk/ZygiskNext；MuMu/KSU 无 Zygisk 时请用防格机";
        }
        String abi = pickAbi();
        if (abi == null) return "FAIL 不支持的 ABI";
        try {
            ShieldShell.run("mkdir -p " + MODULE_DIR + "/zygisk", 8000);
            ShieldShell.writeFile(MODULE_DIR + "/module.prop", MODULE_PROP);
            ShieldShell.writeFile(MODULE_DIR + "/post-fs-data.sh", SERVICE_SH);
            ShieldShell.writeFile(MODULE_DIR + "/service.sh", SERVICE_SH);
            ShieldShell.run("chmod 0755 " + MODULE_DIR + "/post-fs-data.sh "
                    + MODULE_DIR + "/service.sh", 5000);

            int rawId = rawFor(abi);
            File tmp = new File(c.getFilesDir(), "yl_zygisk.so");
            if (!copyRaw(c, rawId, tmp)) return "FAIL 读取 " + abi + " 模块失败";
            String dst = MODULE_DIR + "/zygisk/" + abi + ".so";
            ShieldShell.run("cp -f " + q(tmp.getAbsolutePath()) + " " + dst, 15000);
            ShieldShell.run("chmod 0644 " + dst + "; chown 0:0 " + dst, 5000);
            long srcLen = tmp.length();
            long dstLen = parseLong(ShieldShell.run(
                    "stat -c %s " + dst + " 2>/dev/null", 4000), -1);
            if (dstLen != srcLen) {
                
                ShieldShell.run("cat " + q(tmp.getAbsolutePath()) + " > " + dst,
                        15000);
                ShieldShell.run("chmod 0644 " + dst + "; chown 0:0 " + dst, 5000);
                dstLen = parseLong(ShieldShell.run(
                        "stat -c %s " + dst + " 2>/dev/null", 4000), -1);
            }
            if (dstLen != srcLen) {
                
                
                if (writeBinaryViaRoot(c, rawId, dst)) {
                    dstLen = parseLong(ShieldShell.run(
                            "stat -c %s " + dst + " 2>/dev/null", 4000), -1);
                }
            }
            if (dstLen != srcLen) {
                return "FAIL 模块大小不一致 " + dstLen + "/" + srcLen;
            }

            if (ShieldShell.exists("/data/adb/magisk")
                    || ShieldShell.exists("/debug_ramdisk/magisk")
                    || ShieldShell.exists("/system_ext/bin/magisk")) {
                ShieldShell.run("/debug_ramdisk/magisk --sqlite "
                        + "\"insert or replace into settings(key,value) values('zygisk',1);\"",
                        8000);
            }
            markInstalled(c);
            return "OK " + abi + " -> " + MODULE_DIR;
        } catch (Throwable t) {
            return "FAIL " + t;
        }
    }

    
    public static String installAndReboot(Context c) {
        String r = install(c);
        if (r != null && r.startsWith("OK")) {
            ShieldShell.run("svc power reboot", 3000);
        }
        return r;
    }

    private static final String PREFS = "shield_prefs";
    private static final String KEY_PRO_INSTALLED = "pro_module_installed";

    
    private static void markInstalled(Context c) {
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_PRO_INSTALLED, true).apply();
        } catch (Throwable ignored) {
        }
    }

    private static boolean isMarkedInstalled(Context c) {
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_PRO_INSTALLED, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean ready(Context c) {
        String abi = pickAbi();
        if (abi == null) return false;
        
        if (isMarkedInstalled(c)) return true;
        
        try {
            if (new File(MODULE_DIR + "/module.prop").isFile()
                    && new File(MODULE_DIR + "/zygisk/" + abi + ".so").isFile()) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return ShieldShell.exists(MODULE_DIR + "/module.prop")
                && ShieldShell.exists(MODULE_DIR + "/zygisk/" + abi + ".so");
    }

    
    public static boolean zygiskAvailable(Context c) {
        try {
            
            
            if (new File("/debug_ramdisk/magisk").exists()
                    || new File("/system_ext/bin/magisk").exists()) return true;
            if (ShieldShell.exists("/data/adb/magisk")
                    || ShieldShell.exists("/debug_ramdisk/magisk")
                    || ShieldShell.exists("/system_ext/bin/magisk")) return true;
            String[] next = {
                    "/data/adb/modules/zygisk_next/module.prop",
                    "/data/adb/modules/zygisksu/module.prop",
                    "/data/adb/modules/zygisk-next/module.prop"};
            for (String p : next) {
                if (ShieldShell.exists(p)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String pickAbi() {
        for (String a : Build.SUPPORTED_ABIS) {
            if ("arm64-v8a".equals(a) || "armeabi-v7a".equals(a)
                    || "x86_64".equals(a)) {
                return a;
            }
        }
        return null;
    }

    private static int rawFor(String abi) {
        if ("arm64-v8a".equals(abi)) return com.youlong.hd.R.raw.zygisk_arm64;
        if ("armeabi-v7a".equals(abi)) return com.youlong.hd.R.raw.zygisk_armv7;
        return com.youlong.hd.R.raw.zygisk_x86_64;
    }

    private static boolean copyRaw(Context c, int resId, File dst) {
        try {
            InputStream in = c.getResources().openRawResource(resId);
            FileOutputStream out = new FileOutputStream(dst);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.close();
            in.close();
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static boolean writeBinaryViaRoot(Context c, int resId, String dst) {
        try {
            InputStream in = c.getResources().openRawResource(resId);
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) > 0) all.write(buf, 0, n);
            in.close();
            byte[] data = all.toByteArray();
            String base = dst + ".b64";
            ShieldShell.run("rm -f " + base + " " + base + ".*", 5000);
            final int chunk = 24576;
            int idx = 0;
            for (int off = 0; off < data.length; off += chunk, idx++) {
                int len = Math.min(chunk, data.length - off);
                String b = android.util.Base64.encodeToString(
                        java.util.Arrays.copyOfRange(data, off, off + len),
                        android.util.Base64.NO_WRAP);
                ShieldShell.writeFile(base + "." + idx, b);
            }
            String cmd = "rm -f " + base + "; "
                    
                    + "i=0; while [ $i -lt " + idx + " ]; do "
                    + "cat " + base + ".$i >> " + base + "; i=$((i+1)); done; "
                    + "base64 -d " + base + " > " + dst + " 2>/dev/null "
                    + "|| /system/bin/toybox base64 -d " + base + " > " + dst + "; "
                    + "rm -f " + base + " " + base + ".*; "
                    + "chmod 0644 " + dst + "; chown 0:0 " + dst;
            ShieldShell.run(cmd, 20000);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static long parseLong(String s, long def) {
        try {
            String t = s == null ? "" : s.trim();
            int i = 0;
            while (i < t.length() && (t.charAt(i) < '0' || t.charAt(i) > '9')) i++;
            int j = i;
            while (j < t.length() && t.charAt(j) >= '0' && t.charAt(j) <= '9') j++;
            return j > i ? Long.parseLong(t.substring(i, j)) : def;
        } catch (Throwable t) {
            return def;
        }
    }
}
