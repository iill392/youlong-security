// 策略逻辑
package com.youlong.hd.warden;

import android.content.Context;

import com.youlong.hd.StellarUtils;

import java.util.ArrayList;
import java.util.List;


















public final class LivePolicy {

    private LivePolicy() {
    }

    
    public static final class Rule {
        public final String statement;
        public final String verdict;   

        Rule(String statement, String verdict) {
            this.statement = statement;
            this.verdict = verdict;
        }

        public String text() {
            return verdict + "  " + statement;
        }
    }

    public static final class Report {
        public final String tool;          
        public final boolean canCheck;
        public final List<Rule> rules;
        public final String note;

        Report(String tool, boolean canCheck, List<Rule> rules, String note) {
            this.tool = tool == null ? "none" : tool;
            this.canCheck = canCheck;
            this.rules = rules == null ? new ArrayList<>() : rules;
            this.note = note == null ? "" : note;
        }

        public int okCount() {
            int n = 0;
            for (Rule r : rules) if ("OK".equals(r.verdict)) n++;
            return n;
        }

        public String text() {
            if ("none".equals(tool)) return "live 策略：本机无可用工具（未加载）";
            int ok = okCount();
            int fail = 0;
            int unchecked = 0;
            for (Rule r : rules) {
                if ("FAIL".equals(r.verdict)) fail++;
                else if (!"OK".equals(r.verdict)) unchecked++;
            }
            StringBuilder sb = new StringBuilder("live ").append(tool).append("：");
            if (canCheck) {
                sb.append("预检 OK ").append(ok).append('/').append(rules.size());
                if (unchecked > 0) sb.append("，未预检 ").append(unchecked);
                if (fail > 0) sb.append("，失败 ").append(fail);
            } else {
                sb.append("工具不支持 check（未预检）");
            }
            sb.append("，未加载");
            return sb.toString();
        }
    }

    



    private static final String[] PLANNED = {
            "deny untrusted_app block_device:blk_file write",
            "deny untrusted_app block_device:blk_file open",
    };

    
    public static Report preflight(Context context) {
        String tool = "none";
        String ksud = null;
        try {
            String out = StellarUtils.runCommand(
                    "for p in /data/adb/ksud /data/adb/ksu/bin/ksud; do "
                            + "[ -x \"$p\" ] && { echo \"$p\"; break; }; done", 4000);
            if (out != null) {
                for (String line : out.split("\n")) {
                    String t = line.trim();
                    if (t.startsWith("/")) {
                        ksud = t;
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        if (ksud != null) {
            tool = "ksud";
        } else {
            try {
                String out = StellarUtils.runCommand(
                        "for p in magiskpolicy /debug_ramdisk/magiskpolicy "
                                + "/data/adb/magisk/magiskpolicy; do "
                                + "b=$(command -v \"$p\" 2>/dev/null); [ -n \"$b\" ] && echo \"$b\" && break; "
                                + "done; true", 4000);
                if (out != null && out.contains("magiskpolicy")) tool = "magiskpolicy";
            } catch (Throwable ignored) {
            }
        }
        if ("none".equals(tool)) {
            return new Report(tool, false, new ArrayList<Rule>(),
                    "未找到 magiskpolicy/ksud");
        }

        boolean canCheck = false;
        if ("ksud".equals(tool)) {
            try {
                String help = StellarUtils.runCommand(
                        ksud + " sepolicy --help 2>&1", 5000);
                canCheck = help != null && help.contains("check");
            } catch (Throwable ignored) {
            }
        }

        List<Rule> rules = new ArrayList<>();
        if (canCheck) {
            for (String st : PLANNED) {
                String verdict = "UNCHECKED";
                try {
                    String q = st.replace("'", "'\\''");
                    String out = StellarUtils.runCommand(
                            ksud + " sepolicy check '" + q + "' 2>&1", 6000);
                    String low = out == null ? "" : out.toLowerCase(java.util.Locale.ROOT);
                    
                    
                    
                    if (low.contains("failed to parse") || low.contains("not supported")
                            || low.contains("unsupported") || low.contains("no such")) {
                        verdict = "UNCHECKED";
                    } else if (low.contains("error") || low.contains("fail")) {
                        verdict = "FAIL";
                    } else {
                        verdict = "OK";
                    }
                } catch (Throwable t) {
                    verdict = "UNCHECKED";
                }
                rules.add(new Rule(st, verdict));
            }
        } else {
            for (String st : PLANNED) rules.add(new Rule(st, "UNCHECKED"));
        }
        String note = canCheck ? "" : "工具不支持 check";
        return new Report(tool, canCheck, rules, note);
    }
}
