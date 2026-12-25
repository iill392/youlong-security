// 策略逻辑
package com.youlong.hd.warden;

import android.content.Context;

import com.youlong.hd.RootProxy;
import com.youlong.hd.StellarUtils;















public final class WardenCore {

    private static final long CACHE_MS = 15_000L;

    private static volatile long cacheAt = 0L;
    private static volatile String cacheText = "";
    private static volatile WardenTier cacheTier = WardenTier.S0;
    private static volatile boolean cacheStripped = false;

    private WardenCore() {
    }

    
    public static final class Status {
        public final WardenTier tier;
        public final boolean entryCovered;
        public final boolean managerStripped;
        public final boolean livePolicy;
        public final boolean jail;
        public final String notes;

        Status(WardenTier tier, boolean entryCovered, boolean managerStripped,
               boolean livePolicy, boolean jail, String notes) {
            this.tier = tier;
            this.entryCovered = entryCovered;
            this.managerStripped = managerStripped;
            this.livePolicy = livePolicy;
            this.jail = jail;
            this.notes = notes == null ? "" : notes;
        }

        
        public String text() {
            return tier.desc() + "（" + tier.promise + "）"
                    + (notes.isEmpty() ? "" : " · " + notes);
        }
    }

    public static Status status(Context context) {
        boolean entry = false;
        String note = "";
        try {
            entry = "active".equals(RootProxy.readStatus());
        } catch (Throwable ignored) {
        }
        boolean stripped = false;
        try {
            
            
            String flag = com.youlong.hd.shield.ShieldShell
                    .readFile(com.youlong.hd.shield.ShieldShell.CONF + "/stripped").trim();
            stripped = "1".equals(flag);
            String n = com.youlong.hd.shield.ShieldShell
                    .readFile(com.youlong.hd.shield.ShieldShell.CONF + "/stripped_note").trim();
            if (!n.isEmpty()) note = n;
        } catch (Throwable ignored) {
        }
        boolean live = false;
        try {
            
            
            
            String out = StellarUtils.runCommand(
                    "for p in magiskpolicy /debug_ramdisk/magiskpolicy "
                            + "/data/adb/magisk/magiskpolicy; do "
                            + "b=$(command -v \"$p\" 2>/dev/null); [ -n \"$b\" ] || continue; "
                            + "[ -x \"$b\" ] || continue; "
                            + "\"$b\" --live --help >/dev/null 2>&1 && { echo YES; break; }; "
                            + "done; true", 5000);
            live = out != null && out.contains("YES");
        } catch (Throwable ignored) {
        }
        boolean jail = false;
        try {
            
            
            String flag = com.youlong.hd.shield.ShieldShell
                    .readFile("/data/adb/youlong/jail").trim();
            if (flag.isEmpty()) {
                String out = StellarUtils.runCommand(
                        "command -v unshare >/dev/null 2>&1 && unshare -m true >/dev/null 2>&1 "
                                + "&& echo YES || echo NO", 5000);
                jail = out != null && out.contains("YES");
            } else {
                jail = "1".equals(flag);
            }
        } catch (Throwable ignored) {
        }
        boolean overlay = false;
        try {
            String ov = com.youlong.hd.shield.ShieldShell
                    .readFile("/data/adb/youlong/jail_overlay").trim();
            overlay = "1".equals(ov);
        } catch (Throwable ignored) {
        }
        
        
        
        String alt = "";
        try {
            
            
            
            String out = StellarUtils.runCommand(
                    "for p in /data/adb/ksu/bin/ksud /data/adb/ksud "
                            + "/data/adb/magisk/magisk /debug_ramdisk/magisk "
                            + "/debug_ramdisk/ksud /data/adb/ap/bin/apd; do "
                            + "[ -x \"$p\" ] && echo \"$p\"; done; true",
                    5000);
            if (out != null) {
                StringBuilder sb = new StringBuilder();
                for (String line : out.split("\n")) {
                    String t = line.trim();
                    if (t.isEmpty() || t.startsWith("ERROR")) continue;
                    if (sb.length() > 0) sb.append("、");
                    sb.append(t.replace("/data/adb/", "").replace("/debug_ramdisk/", "debug_ramdisk/"));
                }
                if (sb.length() > 0) alt = "另有提权客户端未接管：" + sb;
            }
        } catch (Throwable ignored) {
        }
        WardenTier tier = WardenTier.S0;
        if (entry) tier = stripped ? (live ? WardenTier.S2 : WardenTier.S1) : WardenTier.S1;
        
        
        int covered = 0;
        java.util.List<String> uncovered = new java.util.ArrayList<>();
        java.util.List<String> skipped = new java.util.ArrayList<>();
        try {
            boolean hasLedger = false;
            
            String covTsv = com.youlong.hd.shield.ShieldShell
                    .readFile("/data/adb/youlong/coverage.tsv").trim();
            if (!covTsv.isEmpty()) {
                hasLedger = true;
                for (String line : covTsv.split("\n")) {
                    String[] cols = line.trim().split("\t");
                    if (cols.length < 2) continue;
                    String path = cols[0].trim();
                    String state = cols[1].trim();
                    if ("covered".equals(state)) {
                        covered++;
                    } else if ("failed".equals(state)) {
                        uncovered.add(path);
                    } else if ("skipped".equals(state)) {
                        skipped.add(cols.length > 2 ? path + " -> " + cols[2].trim() : path);
                    }
                }
            }
            if (!hasLedger) {
                String cov = com.youlong.hd.shield.ShieldShell
                        .readFile("/data/adb/youlong/coverage").trim();
                if (!cov.isEmpty()) {
                    hasLedger = true;
                    for (String line : cov.split("\n")) {
                        String t = line.trim();
                        if (t.startsWith("covered ")) {
                            covered++;
                        } else if (t.startsWith("uncovered ")) {
                            uncovered.add(t.substring("uncovered ".length()).trim());
                        } else if (t.startsWith("skipped ")) {
                            
                            
                            skipped.add(t.substring("skipped ".length()).trim());
                        }
                    }
                }
            }
            if (!hasLedger) {
                String mounted = com.youlong.hd.shield.ShieldShell
                        .readFile("/data/adb/youlong/mounted").trim();
                if (!mounted.isEmpty()) {
                    for (String line : mounted.split("\n")) {
                        if (!line.trim().isEmpty()) covered++;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        
        
        
        if (!uncovered.isEmpty() && uncovered.size() <= 6) {
            try {
                StringBuilder sb = new StringBuilder("for p in ");
                java.util.List<String> safe = new java.util.ArrayList<>();
                for (String p : uncovered) {
                    if (p != null && p.matches("^/[A-Za-z0-9_./-]+$")) {
                        safe.add(p);
                        sb.append(p).append(' ');
                    }
                }
                if (!safe.isEmpty()) {
                    sb.append("; do ")
                            .append("if [ ! -e \"$p\" ] && [ ! -L \"$p\" ]; then echo \"gone|$p\"; ")
                            .append("elif head -c 200 \"$p\" 2>/dev/null | grep -q -e YLRP -e YLFR1; ")
                            .append("then echo \"covered|$p\"; else echo \"uncovered|$p\"; fi; done");
                    String out = com.youlong.hd.shield.ShieldShell.run(sb.toString(), 8000);
                    java.util.List<String> recheck = new java.util.ArrayList<>();
                    if (out != null) {
                        for (String line : out.split("\n")) {
                            String t = line.trim();
                            if (t.startsWith("covered|")) {
                                covered++;
                            } else if (t.startsWith("uncovered|")) {
                                recheck.add(t.substring("uncovered|".length()).trim());
                            }
                        }
                    }
                    uncovered = recheck;
                }
            } catch (Throwable ignored) {
            }
        }
        String liveText = "";
        try {
            liveText = LivePolicy.preflight(context).text();
        } catch (Throwable ignored) {
        }
        String notes;
        String coverText = entry ? ("已接管 " + covered + " 个 su 入口") : "";
        if (!uncovered.isEmpty()) {
            StringBuilder ub = new StringBuilder();
            int n = 0;
            for (String p : uncovered) {
                if (n >= 2) {
                    ub.append("…");
                    break;
                }
                if (ub.length() > 0) ub.append("、");
                ub.append(p);
                n++;
            }
            coverText = coverText + "；未覆盖 " + uncovered.size() + " 个（" + ub + "）";
        }
        if (!skipped.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (String p : skipped) {
                if (n >= 2) {
                    sb.append("…");
                    break;
                }
                if (sb.length() > 0) sb.append("、");
                sb.append(p);
                n++;
            }
            coverText = coverText + "；跳过管理器符号链接 " + skipped.size() + " 个（" + sb + "）";
        }
        if (!entry) {
            notes = "未接管 su 入口";
        } else if (!stripped) {
            notes = "管理器未收权：内嵌客户端可能绕过";
        } else if (!live) {
            notes = "live 策略未启用";
        } else {
            notes = note.isEmpty() ? "入口/收权/策略均就绪" : note;
        }
        if (!coverText.isEmpty()) notes = coverText + "；" + notes;
        if (entry) {
            if (!jail) {
                notes = notes + "；执行舱未启用";
            } else if (!overlay) {
                notes = notes + "；执行舱无 overlay（/system 写入会落地）";
            } else {
                notes = notes + "；执行舱 overlay 零残留";
            }
        }
        if (!liveText.isEmpty()) notes = notes + "；" + liveText;
        if (!alt.isEmpty()) {
            notes = notes + "；" + alt;
        }
        return new Status(tier, entry, stripped, live, jail, notes);
    }

    
    public static String summary(Context context) {
        long now = System.currentTimeMillis();
        if (now - cacheAt < CACHE_MS && !cacheText.isEmpty()) return cacheText;
        try {
            Status st = status(context);
            cacheTier = st.tier;
            cacheStripped = st.managerStripped;
            cacheText = "Root 卫士 " + st.text();
        } catch (Throwable t) {
            cacheText = "Root 卫士 S0（状态不可读）";
        }
        cacheAt = now;
        return cacheText;
    }

    public static WardenTier tier(Context context) {
        summary(context);
        return cacheTier;
    }

    public static boolean managerStripped(Context context) {
        summary(context);
        return cacheStripped;
    }

    
    public static void invalidate() {
        cacheAt = 0L;
        cacheText = "";
    }
}
