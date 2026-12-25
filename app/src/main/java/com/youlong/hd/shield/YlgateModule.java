// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;
import android.content.SharedPreferences;

import com.youlong.hd.RootProxy;



















public final class YlgateModule {
    public static final String MODULE_ID = "youlong_gate";
    public static final String MODULE_DIR = "/data/adb/modules/" + MODULE_ID;
    public static final String MODULE_UPDATE_DIR = "/data/adb/modules_update/" + MODULE_ID;

    private static final String PREFS = "shield_prefs";
    private static final String KEY_INSTALLED = "ylgate_installed";
    private static final String KEY_TEMP = "ylgate_temp";

    
    private static final String YDIR = "/data/adb/youlong";
    private static final String TEMP_INSTALL = YDIR + "/install_temp.sh";
    private static final String TEMP_TEARDOWN = YDIR + "/teardown_temp.sh";

    





    private static final String[] MODULE_FILES = {
            "module.prop",
            "customize.sh",
            "post-fs-data.sh",
            "service.sh",
            "keeper.sh",
            "teardown.sh",
            "uninstall.sh",
            "broker.sh",
            "broker_launch.sh",
            "shield_text.sh",
            "readonly_words.txt",
            "sensitive_paths.txt"
    };

    
    private static final String[] MODULE_OPTIONAL_FILES = {
            "sepolicy.rule", "README.md"
    };

    
    private static final String[] MODULE_EXEC_FILES = {
            "customize.sh", "post-fs-data.sh", "service.sh", "keeper.sh",
            "teardown.sh", "uninstall.sh", "broker.sh", "broker_launch.sh", "shield_text.sh"
    };

    private YlgateModule() {
    }

    
    
    

    




    public static String install(Context c) {
        if (c == null) return "FAIL null context";
        try {
            
            if (!com.youlong.hd.StellarUtils.isStellarAvailable()
                    || !com.youlong.hd.StellarUtils.hasStellarPermission()) {
                return "FAIL 内置特权还没就绪（请先激活内置特权服务后重试）";
            }
            
            
            if (!ShieldShell.isRoot()) return "FAIL 需要 root";

            
            
            
            
            
            
            
            boolean alreadyInstalled = isInstalled(c);
            
            
            boolean wasTemp = RootProxy.isTempSession(c) || statusIsTemp();
            if (wasTemp) {
                
                try {
                    RootProxy.disable(c);
                } catch (Throwable ignored) {
                }
                alreadyInstalled = isInstalled(c);
            }
            if (alreadyInstalled && !wasTemp && RootProxy.ensureModuleTakeover(c)) {
                android.util.Log.i("YlgateModule", "module already installed & active, skip install");
                return "OK 永久 Root：模块已安装并已在运行（无需重复安装/重启）";
            }
            String err = deployModuleDir(c);
            if (err != null) {
                rollback(c);
                return "FAIL " + err;
            }
            
            if (!isInstalled(c)) {
                rollback(c);
                return "FAIL 模块文件未落盘（" + MODULE_DIR + "/module.prop 不存在）";
            }
            boolean fresh = !alreadyInstalled || wasTemp;
            String detail;
            try {
                
                detail = RootProxy.enable(c);
                if (fresh) {
                    
                    
                    detail = "永久 Root：模块已安装，请重启手机完成开机接管";
                } else {
                    detail = "永久 Root：模块已安装，已直接生效（无需重复安装/重启）";
                }
            } catch (Exception e) {
                String m = e.getMessage() == null ? e.toString() : e.getMessage();
                rollback(c);
                return "FAIL " + m;
            }
            try {
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_INSTALLED, true)
                        .putBoolean(KEY_TEMP, false).apply();
            } catch (Throwable ignored) {
            }
            return "OK " + detail;
        } catch (Throwable t) {
            rollback(c);
            return "FAIL " + t;
        }
    }

    
    private static boolean statusIsTemp() {
        try {
            java.io.File f = new java.io.File("/data/local/tmp/youlong/status");
            if (!f.isFile()) return false;
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] buf = new byte[64];
            int n = in.read(buf);
            in.close();
            return n > 0 && "active-temp".equals(new String(buf, 0, n, "UTF-8").trim());
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static String installTemp(Context c) {
        if (c == null) return "FAIL null context";
        try {
            if (!com.youlong.hd.StellarUtils.isStellarAvailable()
                    || !com.youlong.hd.StellarUtils.hasStellarPermission()) {
                return "FAIL 内置特权还没就绪（请先激活内置特权服务后重试）";
            }
            if (!ShieldShell.isRoot()) return "FAIL 需要 root";
            
            
            
            if (RootProxy.isPermanentActive(c)) {
                return "FAIL 永久 Root 正在接管中，请先关闭「防格机」，再选择临时 root";
            }
            String detail;
            try {
                detail = RootProxy.enableTempSession(c, null);
            } catch (Exception e) {
                String m = e.getMessage() == null ? e.toString() : e.getMessage();
                return "FAIL " + m;
            }
            
            
            if (!isInstalled(c)) {
                try {
                    RootProxy.disable(c);
                } catch (Throwable ignored) {
                }
                return "FAIL 临时模块未落盘（" + MODULE_DIR + "/module.prop 不存在，已回滚）";
            }
            detail = "临时 Root：模块已安装（会话级，重启后自动失效）";
            try {
                c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit().putBoolean(KEY_TEMP, true)
                        .putBoolean(KEY_INSTALLED, false).apply();
            } catch (Throwable ignored) {
            }
            return "OK " + detail;
        } catch (Throwable t) {
            return "FAIL " + t;
        }
    }

    







    public static String deployTempScripts(Context c) {
        if (c == null) return "资源缺失: context 为空";
        try {
            String install = RootProxy.readAssetText(c, "roottemp/install_temp.sh");
            if (install == null || install.isEmpty()) {
                return "资源缺失: roottemp/install_temp.sh";
            }
            String teardown = RootProxy.readAssetText(c, "roottemp/teardown_temp.sh");
            if (teardown == null || teardown.isEmpty()) {
                return "资源缺失: roottemp/teardown_temp.sh";
            }
            
            RootProxy.runAsRoot("mkdir -p " + YDIR + " 2>/dev/null || true\n", 8000L);
            if (!RootProxy.writeRootFile(TEMP_INSTALL, install, true)) {
                return "写入失败: $Y/install_temp.sh";
            }
            if (!RootProxy.writeRootFile(TEMP_TEARDOWN, teardown, true)) {
                return "写入失败: $Y/teardown_temp.sh";
            }
            return null;
        } catch (Throwable t) {
            return "写入失败: " + t;
        }
    }

    




    private static String deployModuleDir(Context c) {
        return deployTree(c, MODULE_DIR);
    }

    










    public static String deployModulePayload(Context c) {
        if (c == null) return "资源缺失: context 为空";
        return deployTree(c, YDIR + "/module_payload");
    }

    
    private static String deployTree(Context c, String dir) {
        
        java.util.LinkedHashMap<String, String> texts = new java.util.LinkedHashMap<>();
        for (String f : MODULE_FILES) {
            String t = RootProxy.readAssetText(c, "rootmodule/" + f);
            if (t == null || t.isEmpty()) return "资源缺失: rootmodule/" + f;
            texts.put(f, t);
        }
        for (String f : MODULE_OPTIONAL_FILES) {
            String t = RootProxy.readAssetText(c, "rootmodule/" + f);
            if (t != null && !t.isEmpty()) texts.put(f, t);
        }
        byte[] ylsu = RootProxy.readRawByAbi(c, "ylsu");
        if (ylsu == null || ylsu.length == 0) {
            return "资源缺失: ylsu_" + RootProxy.abiSuffix();
        }
        
        
        
        String mk = "rm -rf " + dir + " 2>/dev/null || true\n"
                + "mkdir -p " + dir + "/system/bin " + dir + "/system/xbin\n"
                + "chmod 0777 " + dir + " 2>/dev/null || true\n"
                + "chown 0:0 " + dir + " 2>/dev/null || true\n"
                + "echo YL_MODDIR_OK\n";
        String mo = RootProxy.runAsRoot(mk, 15000L);
        if (mo == null || !mo.contains("YL_MODDIR_OK")) {
            return "写入失败: 模块目录不可写（" + dir + "）";
        }
        
        for (java.util.Map.Entry<String, String> e : texts.entrySet()) {
            String name = e.getKey();
            boolean exec = isExecFile(name);
            boolean ok = exec
                    ? RootProxy.replaceRootFile(dir + "/" + name, e.getValue(), true)
                    : RootProxy.writeRootFile(dir + "/" + name, e.getValue(), false);
            if (!ok) {
                return "写入失败: " + name;
            }
        }
        if (!RootProxy.replaceRootFile(dir + "/system/bin/su", ylsu, true)) {
            return "写入失败: system/bin/su";
        }
        if (!RootProxy.replaceRootFile(dir + "/system/xbin/su", ylsu, true)) {
            return "写入失败: system/xbin/su";
        }
        
        if (!RootProxy.verifyRootFileSha(dir + "/module.prop", texts.get("module.prop"))) {
            return "写入校验失败: module.prop";
        }
        String fs = texts.get("post-fs-data.sh");
        if (fs != null && !RootProxy.verifyRootFileSha(dir + "/post-fs-data.sh", fs)) {
            return "写入校验失败: post-fs-data.sh";
        }
        if (!RootProxy.verifyRootFileSha(dir + "/system/bin/su", ylsu)) {
            return "写入校验失败: system/bin/su";
        }
        
        RootProxy.runAsRoot("chmod 0755 " + dir + "/system/bin/su "
                + dir + "/system/xbin/su 2>/dev/null || true\n"
                + "chcon u:object_r:system_file:s0 " + dir + "/system/bin/su "
                + "2>/dev/null || true\n"
                + "chcon u:object_r:system_file:s0 " + dir + "/system/xbin/su "
                + "2>/dev/null || true\n"
                + "echo YL_MODPERM_OK\n", 15000L);
        return null;
    }

    private static boolean isExecFile(String name) {
        if (name == null) return false;
        for (String f : MODULE_EXEC_FILES) {
            if (f.equals(name)) return true;
        }
        return false;
    }

    
    private static void rollback(Context c) {
        try {
            RootProxy.disable(c);
        } catch (Throwable ignored) {
        }
        try {
            RootProxy.runAsRoot("rm -rf " + MODULE_DIR + " " + MODULE_UPDATE_DIR + "\n", 30000L);
        } catch (Throwable ignored) {
        }
        clearPrefs(c);
    }

    
    
    

    
    






    public static boolean isInstalled(Context c) {
        try {
            String dir = MODULE_DIR;
            if (!RootProxy.rootFileExists(dir + "/module.prop")) {
                
                dir = MODULE_UPDATE_DIR;
                if (!RootProxy.rootFileExists(dir + "/module.prop")) return false;
            }
            if (RootProxy.rootFileExists(dir + "/disable")) return false;
            if (RootProxy.rootFileExists(dir + "/remove")) return false;
            String prop = RootProxy.readRootFile(dir + "/module.prop", 8192);
            return prop != null && prop.contains("id=youlong_gate");
        } catch (Throwable t) {
            return false;
        }
    }

    public static String status(Context c) {
        try {
            return RootProxy.describe(c);
        } catch (Throwable t) {
            return "未接管：状态读取失败（" + t.getClass().getSimpleName() + "）";
        }
    }

    





    public static void ensureKeeper(Context c) {
        if (c == null) return;
        try {
            if (!RootProxy.isEnabled(c)) return;
            String kp = null;
            if (RootProxy.rootFileExists(MODULE_DIR + "/keeper.sh")) {
                kp = MODULE_DIR + "/keeper.sh";
            } else if (RootProxy.rootFileExists(YDIR + "/keeper.sh")) {
                kp = YDIR + "/keeper.sh";
            }
            if (kp == null) return;
            String out = RootProxy.runAsRoot(
                    "pgrep -f 'keeper\\.sh' >/dev/null 2>&1 && echo RUN\n", 8000L);
            if (out != null && out.contains("RUN")) return;
            RootProxy.runAsRoot("( nohup setsid /system/bin/sh " + kp
                    + " >>" + YDIR + "/keeper.log 2>&1 </dev/null & )\n", 10000L);
        } catch (Throwable ignored) {
        }
    }

    






    public static void refreshGateBinary(Context c) {
        if (c == null) return;
        try {
            if (!RootProxy.isEnabled(c)) return;
            byte[] ylsu = RootProxy.readRawByAbi(c, "ylsu");
            if (ylsu != null && ylsu.length > 0) {
                for (String t : new String[]{MODULE_DIR + "/system/bin/su",
                        MODULE_DIR + "/system/xbin/su"}) {
                    String dir = t.substring(0, t.lastIndexOf('/'));
                    if (!RootProxy.rootFileExists(dir)) continue;
                    RootProxy.replaceRootFile(t, ylsu, true);
                }
                if (RootProxy.rootFileExists(YDIR + "/ylsu")) {
                    RootProxy.replaceRootFile(YDIR + "/ylsu", ylsu, true);
                }
            }
            byte[] supd = RootProxy.readRawByAbi(c, "ylsupd");
            if (supd != null && supd.length > 0 && RootProxy.rootFileExists(YDIR + "/ylsupd")) {
                RootProxy.replaceRootFile(YDIR + "/ylsupd", supd, true);
            }
        } catch (Throwable ignored) {
        }
    }

    



    public static void refreshModuleProp(Context c) {
        if (c == null) return;
        try {
            String prop = RootProxy.readAssetText(c, "rootmodule/module.prop");
            if (prop == null || prop.isEmpty()) return;
            if (!RootProxy.rootFileExists(MODULE_DIR + "/module.prop")) return;
            String cur = RootProxy.readRootFile(MODULE_DIR + "/module.prop", 8192);
            if (cur != null && cur.trim().equals(prop.trim())) return;
            RootProxy.writeRootFile(MODULE_DIR + "/module.prop", prop, false);
        } catch (Throwable ignored) {
        }
    }

    
    
    

    public static String installAndReboot(Context c) {
        String r = install(c);
        if (r != null && r.startsWith("OK")) {
            com.youlong.hd.shield.ShieldShell.run("svc power reboot", 3000);
        }
        return r;
    }

    public static boolean isMarked(Context c) {
        if (c == null) return false;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_INSTALLED, false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void clearPrefs(Context c) {
        if (c == null) return;
        try {
            SharedPreferences.Editor e = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_INSTALLED, false)
                    .putBoolean(KEY_TEMP, false);
            e.apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean ready(Context c) {
        if (c == null) return false;
        if (isMarked(c)) return true;
        try {
            return RootProxy.rootFileExists(MODULE_DIR + "/module.prop");
        } catch (Throwable t) {
            return false;
        }
    }

    
    
    

    private static int parseModuleVersion(String prop) {
        if (prop == null) return -1;
        for (String line : prop.split("\\n")) {
            String s = line.trim();
            if (s.startsWith("moduleVersionCode=")) {
                try { return Integer.parseInt(s.substring("moduleVersionCode=".length()).trim()); }
                catch (Throwable ignored) { return -1; }
            }
        }
        return -1;
    }

    






    public static String checkForUpdate(Context c) {
        if (c == null || !RootProxy.isEnabled(c)) return "skip:disabled";
        try {
            String prop = RootProxy.readAssetText(c, "rootmodule/module.prop");
            int want = parseModuleVersion(prop);
            if (want <= 0) return "skip:no-version";
            String installedProp = RootProxy.readRootFile(MODULE_DIR + "/module.prop", 8192);
            int have = parseModuleVersion(installedProp);
            int staged = parseModuleVersion(
                    RootProxy.readRootFile(MODULE_UPDATE_DIR + "/module.prop", 8192));
            String stamp = RootProxy.readRootFile(YDIR + "/module_version", 64).trim();
            int stampVer = -1;
            try { stampVer = Integer.parseInt(stamp); } catch (Throwable ignored) {}
            if (stampVer == want && (have == want || staged == want)) return "ok";
            
            String err = deployModulePayload(c);
            if (err != null) return "FAIL stage " + err;
            String payload = YDIR + "/module_payload";
            
            String shimText = RootProxy.readAssetText(c, "youlong_su.sh");
            if (shimText == null || shimText.isEmpty()) {
                return "FAIL 资源缺失 youlong_su.sh";
            }
            if (!RootProxy.writeRootFile(payload + "/su.sh", shimText, true)) {
                return "FAIL 写入 su.sh";
            }
            String check = RootProxy.runAsRoot(
                    "for f in broker.sh broker_launch.sh keeper.sh service.sh post-fs-data.sh su.sh; do "
                            + "sh -n " + payload + "/$f || exit 7; done; echo YL_UPDATE_SYNTAX_OK\n",
                    20000L);
            if (check == null || !check.contains("YL_UPDATE_SYNTAX_OK")) {
                return "FAIL syntax " + (check == null ? "" : check.trim());
            }
            long ts = System.currentTimeMillis();
            String backup = YDIR + "/update_backup_" + ts;
            String cmd = "set -e; "
                    + "B=" + backup + "; P=" + payload + "; Y=" + YDIR + "; "
                    + "mkdir -p $B; "
                    + "for f in broker.sh broker_launch.sh keeper.sh service.sh post-fs-data.sh su.sh "
                    + "shield_text.sh readonly_words.txt sensitive_paths.txt broker.sh.sha256 module_version; do "
                    + "[ -f $Y/$f ] && cp -f $Y/$f $B/$f || true; done; "
                    + "for f in broker.sh broker_launch.sh keeper.sh service.sh post-fs-data.sh su.sh "
                    + "shield_text.sh readonly_words.txt sensitive_paths.txt; do "
                    + "[ -f $P/$f ] || exit 8; cp -f $P/$f $Y/$f.tmp; chmod 0755 $Y/$f.tmp; "
                    + "chown 0:0 $Y/$f.tmp; mv -f $Y/$f.tmp $Y/$f; done; "
                    + "H=$(sha256sum $Y/broker.sh | cut -d' ' -f1); "
                    + "S=$(sha256sum $Y/shield_text.sh | cut -d' ' -f1); "
                    + "U=$(sha256sum $Y/su.sh | cut -d' ' -f1); "
                    + "P2=$(sha256sum $Y/ylsupd | cut -d' ' -f1); "
                    + "printf '%s  broker.sh\\n%s  shield_text.sh\\n%s  su.sh\\n%s  ylsupd\\n' "
                    + "\"$H\" \"$S\" \"$U\" \"$P2\" > $Y/broker.sh.sha256.tmp; "
                    + "chmod 0644 $Y/broker.sh.sha256.tmp; mv -f $Y/broker.sh.sha256.tmp $Y/broker.sh.sha256; "
                    + "printf '%s\\n' " + want + " > $Y/module_version; chmod 0644 $Y/module_version; "
                    + "echo YL_UPDATE_APPLIED\n";
            String applied = RootProxy.runAsRoot(cmd, 60000L);
            if (applied == null || !applied.contains("YL_UPDATE_APPLIED")) {
                restoreBackup(c, backup);
                return "FAIL apply " + (applied == null ? "" : applied.trim());
            }
            
            RootProxy.runAsRoot("p=$(cat " + YDIR + "/broker.lock/pid 2>/dev/null); "
                    + "case \"$p\" in ''|*[!0-9]*) : ;; *) kill -9 \"$p\" 2>/dev/null || true ;; esac\n",
                    10000L);
            try {
                RootProxy.restartBrokerProcess();
                RootProxy.startBroker(c);
            } catch (Throwable ignored) {}
            if (!RootProxy.waitBrokerHeartbeat(12000L)) {
                restoreBackup(c, backup);
                try {
                    RootProxy.restartBrokerProcess();
                    RootProxy.startBroker(c);
                } catch (Throwable ignored) {}
                return "FAIL heartbeat";
            }
            
            String published = RootProxy.runAsRoot(
                    "rm -rf " + MODULE_UPDATE_DIR + "; mkdir -p /data/adb/modules_update; "
                            + "cp -a " + payload + " " + MODULE_UPDATE_DIR + " && "
                            + "[ -f " + MODULE_UPDATE_DIR + "/module.prop ] && echo YL_UPDATE_PUBLISHED\n",
                    30000L);
            if (published == null || !published.contains("YL_UPDATE_PUBLISHED")) {
                return "FAIL publish staged";
            }
            return "updated:" + want;
        } catch (Throwable t) {
            return "FAIL " + t;
        }
    }

    private static void restoreBackup(Context c, String backup) {
        try {
            RootProxy.runAsRoot(
                    "B=" + backup + "; Y=" + YDIR + "; "
                            + "for f in broker.sh broker_launch.sh keeper.sh service.sh post-fs-data.sh su.sh "
                            + "shield_text.sh readonly_words.txt sensitive_paths.txt broker.sh.sha256 module_version; do "
                            + "[ -f $B/$f ] && cp -f $B/$f $Y/$f || true; done; "
                            + "[ -f $B/module_version ] || rm -f $Y/module_version; "
                            + "echo YL_UPDATE_ROLLED_BACK\n",
                    30000L);
            RootProxy.runAsRoot("p=$(cat " + YDIR + "/broker.lock/pid 2>/dev/null); "
                    + "case \"$p\" in ''|*[!0-9]*) : ;; *) kill -9 \"$p\" 2>/dev/null || true ;; esac\n",
                    10000L);
            RootProxy.restartBrokerProcess();
            RootProxy.startBroker(c);
        } catch (Throwable ignored) {
        }
    }

}
