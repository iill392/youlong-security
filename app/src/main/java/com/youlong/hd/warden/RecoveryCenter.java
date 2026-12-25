// 业务逻辑
package com.youlong.hd.warden;

import android.content.Context;

import com.youlong.hd.StellarUtils;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;



















public final class RecoveryCenter {

    private static final Object LOCK = new Object();
    private static final String FILE = "recovery.jsonl";

    private RecoveryCenter() {
    }

    
    public static final class Record {
        public final String id;
        public final long ts;
        public final String op;
        public final String pkg;
        public final String label;
        public final String cmd;
        public final String apk;
        public final boolean restored;

        Record(String id, long ts, String op, String pkg, String label, String cmd,
               String apk, boolean restored) {
            this.id = id;
            this.ts = ts;
            this.op = op == null ? "" : op;
            this.pkg = pkg == null ? "" : pkg;
            this.label = label == null ? "" : label;
            this.cmd = cmd == null ? "" : cmd;
            this.apk = apk == null ? "" : apk;
            this.restored = restored;
        }

        
        public String text() {
            return (restored ? "已恢复 · " : "可恢复 · ") + label
                    + (pkg.isEmpty() ? "" : "（" + pkg + "）");
        }
    }

    private static File file(Context c) {
        File dir = new File(c.getFilesDir(), "shield");
        
        dir.mkdirs();
        return new File(dir, FILE);
    }

    






    public static void remember(Context context, WardenOp op, String pkg, String cmd) {
        if (context == null || op == null) return;
        try {
            String apk = "";
            if ("PM_UNINSTALL".equals(op.code) && pkg != null && !pkg.isEmpty()) {
                apk = backupApk(context, pkg);
            }
            JSONObject o = new JSONObject();
            o.put("t", "add");
            o.put("id", newId());
            o.put("ts", System.currentTimeMillis());
            o.put("op", op.code);
            o.put("pkg", pkg == null ? "" : pkg);
            o.put("label", op.action);
            o.put("cmd", cmd == null ? "" : cmd);
            o.put("apk", apk);
            synchronized (LOCK) {
                append(context, o);
            }
        } catch (Throwable t) {
            try {
                com.youlong.hd.RuntimeEventLog.log(context, "WARDEN",
                        "恢复中心登记失败: " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    
    public static List<Record> list(Context context) {
        Map<String, Record> map = new LinkedHashMap<>();
        try {
            synchronized (LOCK) {
                for (JSONObject o : readAll(context)) {
                    String t = o.optString("t", "");
                    String id = o.optString("id", "");
                    if (id.isEmpty()) continue;
                    if ("add".equals(t)) {
                        map.put(id, new Record(id, o.optLong("ts", 0L),
                                o.optString("op", ""), o.optString("pkg", ""),
                                o.optString("label", ""), o.optString("cmd", ""),
                                o.optString("apk", ""), false));
                    } else if ("restore".equals(t)) {
                        Record r = map.get(id);
                        if (r != null && !r.restored) {
                            map.put(id, new Record(r.id, r.ts, r.op, r.pkg, r.label,
                                    r.cmd, r.apk, true));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        List<Record> out = new ArrayList<>(map.values());
        out.sort((a, b) -> Long.compare(b.ts, a.ts));
        return out;
    }

    public static int pendingCount(Context context) {
        int n = 0;
        for (Record r : list(context)) if (!r.restored) n++;
        return n;
    }

    




    public static String restore(Context context, String id) {
        if (context == null || id == null || id.isEmpty()) return "恢复失败：记录不存在";
        Record target = null;
        for (Record r : list(context)) {
            if (id.equals(r.id)) {
                target = r;
                break;
            }
        }
        if (target == null) return "恢复失败：记录不存在";
        if (target.restored) return "这条已经恢复过了";
        String cmd;
        String okText;
        switch (target.op) {
            case "PM_DISABLE":
                cmd = "pm enable " + q(target.pkg);
                okText = "已解冻 " + target.pkg;
                break;
            case "PM_SUSPEND":
                cmd = "pm unsuspend " + q(target.pkg) + " || pm enable " + q(target.pkg);
                okText = "已取消挂起 " + target.pkg;
                break;
            case "PM_HIDE":
                cmd = "pm unhide " + q(target.pkg);
                okText = "已恢复显示 " + target.pkg;
                break;
            case "PM_UNINSTALL":
                if (!target.apk.isEmpty()) {
                    cmd = "pm install -r " + q(target.apk);
                    okText = "已重装 " + target.pkg;
                } else {
                    cmd = "pm install-existing " + q(target.pkg);
                    okText = "已恢复系统应用 " + target.pkg;
                }
                break;
            case "AM_FORCE_STOP":
                cmd = "monkey -p " + q(target.pkg) + " -c android.intent.category.LAUNCHER 1";
                okText = "已尝试重新拉起 " + target.pkg;
                break;
            case "PM_CLEAR":
                return "清数据不可恢复（没有备份）——只能重装应用或从你之前的备份恢复";
            case "SYSTEM_WRITE":
                return "系统分区写入不可自动回滚——请从备份恢复或重刷";
            case "USER_DATA_DELETE":
            case "FILE_DELETE":
                return "删除的文件不可恢复——只能从你的备份恢复";
            default:
                return "这条操作没有可用的恢复动作";
        }
        try {
            String out = StellarUtils.runCommand(cmd + " 2>&1; echo RC=$?", 12000);
            boolean ok = out != null && out.contains("RC=0");
            JSONObject o = new JSONObject();
            o.put("t", "restore");
            o.put("id", target.id);
            o.put("ts", System.currentTimeMillis());
            o.put("ok", ok);
            o.put("out", out == null ? "" : out.trim());
            synchronized (LOCK) {
                append(context, o);
            }
            try {
                com.youlong.hd.shield.ShieldAudit.record(context, "recovery", -1,
                        target.pkg, target.op, target.pkg,
                        ok ? "RESTORED" : "RESTORE_FAILED",
                        target.label + " :: " + (out == null ? "" : out.trim()));
            } catch (Throwable ignored) {
            }
            return ok ? okText : ("恢复失败：" + oneLine(out));
        } catch (Throwable t) {
            return "恢复失败：" + t;
        }
    }

    
    public static String backupApk(Context context, String pkg) {
        try {
            String out = StellarUtils.runCommand("pm path " + q(pkg) + " 2>/dev/null", 6000);
            if (out == null) return "";
            String apk = "";
            for (String line : out.split("\n")) {
                String t = line.trim();
                if (t.startsWith("package:")) {
                    apk = t.substring("package:".length()).trim();
                    break;
                }
            }
            if (apk.isEmpty()) return "";
            String dir = "/data/adb/shield/apk";
            String dst = dir + "/" + pkg + "-" + System.currentTimeMillis() + ".apk";
            String r = StellarUtils.runCommand(
                    "mkdir -p " + q(dir) + " && chmod 0700 " + q(dir)
                            + " && cp -f " + q(apk) + " " + q(dst)
                            + " && chmod 0600 " + q(dst)
                            + " && [ -f " + q(dst) + " ] && echo BAK_OK", 15000);
            return r != null && r.contains("BAK_OK") ? dst : "";
        } catch (Throwable t) {
            return "";
        }
    }

    

    private static String newId() {
        return "rc" + Long.toHexString(System.currentTimeMillis())
                + Integer.toHexString((int) (Math.random() * 0xffff));
    }

    private static void append(Context c, JSONObject o) throws Exception {
        File f = file(c);
        FileOutputStream out = new FileOutputStream(f, true);
        try {
            out.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
        } finally {
            try {
                out.close();
            } catch (Throwable ignored) {
            }
        }
    }

    private static List<JSONObject> readAll(Context c) {
        List<JSONObject> list = new ArrayList<>();
        File f = file(c);
        if (!f.isFile()) return list;
        BufferedReader br = null;
        try {
            br = new BufferedReader(new InputStreamReader(new FileInputStream(f),
                    StandardCharsets.UTF_8));
            String line;
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                if (t.isEmpty()) continue;
                try {
                    list.add(new JSONObject(t));
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        } finally {
            if (br != null) try {
                br.close();
            } catch (Throwable ignored) {
            }
        }
        return list;
    }

    private static String q(String s) {
        return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
    }

    private static String oneLine(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 160 ? t.substring(0, 160) + "…" : t;
    }
}
