// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;
























public final class MagiskShieldAdapter extends BaseShieldAdapter {

    private static final String DB = "/data/adb/magisk.db";
    private static final String BACKUP_DIR = ShieldShell.DIR + "/backup";

    




    private static String bin() {
        for (String p : new String[]{"/debug_ramdisk/magisk",
                "/data/adb/magisk/magisk", "/system/bin/magisk"}) {
            try {
                if (ShieldShell.exists(p)) return p;
            } catch (Throwable ignored) {
            }
        }
        return "magisk";
    }

    




    private static String query(String sql, long timeoutMs) {
        String out = ShieldShell.run(bin() + " --sqlite \"" + sql + "\" 2>/dev/null",
                timeoutMs);
        if (out != null && !out.startsWith("ERROR") && !out.trim().isEmpty()) {
            return out.trim();
        }
        android.util.Log.d("YLShield", "magisk --sqlite fallback: [" + oneLine(out)
                + "] sql=" + sql);
        String fb = ShieldShell.run("/system/bin/sqlite3 " + quote(DB)
                + " \"" + sql + "\" 2>/dev/null", timeoutMs);
        return fb == null ? "" : fb.trim();
    }

    
    private static boolean exec(String sql) {
        ShieldShell.run(bin() + " --sqlite \"" + sql + "\" 2>/dev/null", 12000);
        String fb = ShieldShell.run("/system/bin/sqlite3 " + quote(DB)
                + " \"" + sql + "\" 2>/dev/null", 12000);
        return fb != null && !fb.startsWith("ERROR");
    }

    
    private static java.util.List<Integer> installedUids() {
        java.util.List<Integer> out = new java.util.ArrayList<>();
        try {
            String s = ShieldShell.run("pm list packages -U 2>/dev/null", 8000);
            if (s != null) {
                for (String line : s.split("\n")) {
                    int i = line.indexOf("uid:");
                    if (i < 0) continue;
                    String num = line.substring(i + 4).trim();
                    try {
                        int uid = Integer.parseInt(num);
                        if (uid >= 10000 && !out.contains(uid)) out.add(uid);
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    
    private static int managerUid(Context c) {
        String[] pkgs = {"com.topjohnwu.magisk", "me.weishu.kernelsu",
                "me.bmax.apatch", "com.rifsxd.ksunext", "io.github.vvb2060.magisk"};
        for (String p : pkgs) {
            try {
                int uid = c.getPackageManager().getPackageUid(p, 0);
                if (uid > 0) return uid;
            } catch (Throwable ignored) {
            }
        }
        
        
        
        try {
            String s = ShieldShell.run("pm list packages -U 2>/dev/null", 8000);
            if (s != null) {
                for (String line : s.split("\n")) {
                    String t = line.trim();
                    for (String p : pkgs) {
                        if (!t.startsWith("package:" + p + " ")) continue;
                        int i = t.indexOf("uid:");
                        if (i < 0) continue;
                        int uid = Integer.parseInt(t.substring(i + 4).trim());
                        if (uid > 0) return uid;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        
        try {
            String s = ShieldShell.run(
                    "cat /data/system/packages.list 2>/dev/null", 8000);
            if (s != null) {
                for (String line : s.split("\n")) {
                    String t = line.trim();
                    for (String p : pkgs) {
                        if (!t.startsWith(p + " ")) continue;
                        String[] parts = t.split("\\s+");
                        if (parts.length >= 2) {
                            int uid = Integer.parseInt(parts[1]);
                            if (uid > 0) return uid;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    

    static java.util.Set<Integer> whitelistUids(Context c) {
        java.util.Set<Integer> out = new java.util.HashSet<>();
        if (c == null) return out;
        try {
            String raw = c.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getString("whitelist_pkgs", "");
            if (raw == null || raw.isEmpty()) return out;
            for (String p : raw.split(",")) {
                String t = p.trim();
                if (t.isEmpty()) continue;
                try {
                    int uid = c.getPackageManager().getPackageUid(t, 0);
                    if (uid > 0) out.add(uid);
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String uidList(java.util.Collection<Integer> uids) {
        StringBuilder sb = new StringBuilder();
        for (Integer u : uids) {
            if (u == null || u <= 0) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(u);
        }
        return sb.toString();
    }

    
    static int unauthorizedAllowCount(Context c) {
        try {
            int self = appUid(c);
            int mgr = managerUid(c);
            if (self <= 0) return 0;
            StringBuilder ids = new StringBuilder().append(self);
            if (mgr > 0) ids.append(',').append(mgr);
            String wl = uidList(whitelistUids(c));
            if (!wl.isEmpty()) ids.append(',').append(wl);
            String q = "SELECT count(*) FROM policies WHERE policy<>0 AND uid NOT IN ("
                    + ids + ");";
            String s = query(q, 6000).trim();
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(\\d+)").matcher(s);
            return m.find() ? Integer.parseInt(m.group(1)) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    @Override
    public String id() {
        return "magisk";
    }

    @Override
    public ShieldCapability probe(Context context) {
        String ver = ShieldShell.run(
                bin() + " -v 2>/dev/null", 5000).trim();
        boolean found = ver.matches("(?s).*[0-9]+\\.[0-9]+.*") && !ver.startsWith("ERROR");
        if (!found) {
            return new ShieldCapability(id(), ShieldTier.L0, false, false,
                    false, false, false, "Magisk not found");
        }
        Schema schema = readSchema();
        boolean serviceD = ShieldShell.exists(ShieldShell.SERVICE_D);
        ShieldTier tier = schema.ok ? ShieldTier.L2 : ShieldTier.L1;
        String notes = "magisk=" + oneLine(ver)
                + "; schema=" + (schema.ok ? "ok" : schema.why)
                + "; 收权=" + (schema.ok ? "全量拒绝(仅本应用/管理器放行)" : "跳过(降档 S1)");
        return new ShieldCapability(id(), tier, serviceD, schema.ok,
                false, false, false, notes);
    }

    @Override
    public boolean apply(Context context, ShieldCapability capability) {
        
        if (!deployCore(context, capability)) return false;
        boolean stripped = false;
        String why = "";
        try {
            int appUid = appUid(context);
            Schema schema = readSchema();
            if (!schema.ok || appUid <= 0) {
                why = schema.ok ? "拿不到本应用 uid" : schema.why;
            } else {
                
                
                String existing = ShieldShell.run(
                        "cat " + ShieldShell.CONF + "/magisk_backup 2>/dev/null", 3000)
                        .trim();
                String backup;
                if (!existing.isEmpty() && ShieldShell.exists(existing)) {
                    backup = existing;
                } else {
                    backup = backupDb();
                    if (backup != null) {
                        ShieldShell.writeFile(ShieldShell.CONF + "/magisk_backup", backup);
                    }
                }
                if (backup == null) {
                    why = "备份 magisk.db 失败，放弃收权";
                } else {
                    int mgrUid = managerUid(context);
                    
                    
                    
                    
                    java.util.Set<Integer> wl = whitelistUids(context);
                    String wlList = uidList(wl);
                    StringBuilder deny = new StringBuilder();
                    if (!wlList.isEmpty()) {
                        deny.append("DELETE FROM policies WHERE policy=0 AND uid IN (")
                                .append(wlList).append(");");
                    }
                    StringBuilder keepIds = new StringBuilder().append(appUid);
                    if (mgrUid > 0) keepIds.append(',').append(mgrUid);
                    if (!wlList.isEmpty()) keepIds.append(',').append(wlList);
                    deny.append("UPDATE policies SET policy=0 WHERE uid NOT IN (")
                            .append(keepIds).append(");");
                    for (int uid : installedUids()) {
                        if (uid == appUid || uid == mgrUid || wl.contains(uid)) continue;
                        deny.append("INSERT OR REPLACE INTO policies")
                                .append("(uid,policy,until,logging,notification)")
                                .append(" VALUES(").append(uid)
                                .append(",0,0,0,0);");
                    }
                    deny.append("INSERT OR REPLACE INTO policies")
                            .append("(uid,policy,until,logging,notification) VALUES(")
                            .append(appUid).append(",1,0,0,0);");
                    if (mgrUid > 0) {
                        deny.append("INSERT OR REPLACE INTO policies")
                                .append("(uid,policy,until,logging,notification) VALUES(")
                                .append(mgrUid).append(",1,0,0,0);");
                    }
                    exec(deny.toString());
                    String leftQ = "SELECT count(*) FROM policies WHERE policy<>0 AND uid NOT IN ("
                            + keepIds + ");";
                    String left = query(leftQ, 8000);
                    stripped = left.trim().equals("0");
                    if (!stripped) {
                        
                        left = query(leftQ, 8000);
                        stripped = left.trim().equals("0");
                    }
                    android.util.Log.d("YLShield", "deny-all self=" + appUid
                            + " mgr=" + mgrUid + " left=[" + oneLine(left)
                            + "] stripped=" + stripped);
                    if (!stripped) {
                        why = "全量拒绝校验未通过（剩余允许行：" + oneLine(left) + "），已还原备份";
                        ShieldShell.run("cp -f " + quote(backup) + " " + quote(DB)
                                + " 2>/dev/null; chmod 600 " + quote(DB), 10000);
                    }
                }
            }
            ShieldShell.writeFile(ShieldShell.CONF + "/magisk_version",
                    ShieldShell.run(bin() + " -v 2>/dev/null", 4000));
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped", stripped ? "1" : "0");
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped_note",
                    stripped ? "策略已改为全量拒绝（仅本应用/管理器放行）"
                            : ("未收权：" + (why.isEmpty() ? "未知原因" : why)));
            return true;
        } catch (Throwable t) {
            try {
                ShieldShell.writeFile(ShieldShell.CONF + "/stripped", "0");
            } catch (Throwable ignored) {
            }
            return false;
        }
    }

    @Override
    public boolean restore(Context context) {
        try {
            
            String latest = latestBackup();
            if (latest != null) {
                ShieldShell.run("cp -f " + quote(latest) + " " + quote(DB)
                        + " 2>/dev/null; chmod 600 " + quote(DB), 12000);
            }
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped", "0");
            ShieldShell.writeFile(ShieldShell.CONF + "/stripped_note", "已恢复管理器授权表");
            return undeployCore(context);
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean health(Context context) {
        String ver = ShieldShell.run(bin() + " -v 2>/dev/null", 4000);
        return ver.matches("(?s).*[0-9]+\\.[0-9]+.*") && !ver.startsWith("ERROR");
    }

    
    
    

    private static final class Schema {
        final boolean ok;
        final String why;

        Schema(boolean ok, String why) {
            this.ok = ok;
            this.why = why;
        }
    }

    





    private static Schema readSchema() {
        try {
            if (!ShieldShell.exists(DB)) return new Schema(false, "magisk.db 不存在");
            String info = query("PRAGMA table_info(policies);", 6000);
            android.util.Log.d("YLShield", "schema info=[" + oneLine(info) + "]");
            if (info == null || info.startsWith("ERROR") || info.trim().isEmpty()) {
                return new Schema(false, "policies 表不可读");
            }
            
            
            
            
            boolean hasUid = info.contains("|uid|") || info.contains("name=uid|")
                    || info.matches("(?s).*name=uid\\|.*");
            boolean hasPolicy = info.contains("|policy|") || info.contains("name=policy|")
                    || info.matches("(?s).*name=policy\\|.*");
            if (!hasUid || !hasPolicy) {
                return new Schema(false, "policies 列不匹配（uid=" + hasUid
                        + " policy=" + hasPolicy + "）");
            }
            String cnt = query("SELECT count(*) FROM policies;", 6000);
            if (cnt == null || cnt.startsWith("ERROR")) {
                return new Schema(false, "policies 不可查询");
            }
            return new Schema(true, "");
        } catch (Throwable t) {
            return new Schema(false, "schema 探测异常");
        }
    }

    private static String backupDb() {
        try {
            ShieldShell.run("mkdir -p " + quote(BACKUP_DIR) + " && chmod 0700 "
                    + quote(BACKUP_DIR), 5000);
            String path = BACKUP_DIR + "/magisk.db."
                    + System.currentTimeMillis();
            String out = ShieldShell.run("cp -f " + quote(DB) + " " + quote(path)
                    + " 2>&1; chmod 0600 " + quote(path)
                    + " 2>/dev/null; [ -f " + quote(path) + " ] && echo BAK_OK", 10000);
            return out != null && out.contains("BAK_OK") ? path : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String latestBackup() {
        try {
            String out = ShieldShell.run(
                    "ls -1t " + quote(BACKUP_DIR) + "/magisk.db.* 2>/dev/null | head -n 1", 4000);
            String p = out == null ? "" : out.trim();
            return p.startsWith("/") ? p : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int appUid(Context context) {
        try {
            return context.getApplicationInfo().uid;
        } catch (Throwable t) {
            return -1;
        }
    }

    private static String oneLine(String s) {
        if (s == null) return "";
        String t = s.replace('\n', ' ').replace('\r', ' ').trim();
        return t.length() > 120 ? t.substring(0, 120) + "…" : t;
    }

    private static String quote(String s) {
        return ShieldShell.quote(s);
    }
}
