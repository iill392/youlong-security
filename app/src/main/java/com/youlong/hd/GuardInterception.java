// 守护逻辑
package com.youlong.hd;

import android.content.Context;
import android.util.Log;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;















public final class GuardInterception {

    private static final String TAG = "GuardInterception";
    private static final String AUDIT_FILE = "/data/local/tmp/stellar_guard/shell_audit.jsonl";

    
    public static final class Bucket {
        public final String pkg;
        public int count;
        public long lastTs;
        public String lastDecision = "";
        public String lastCommand = "";
        public final Map<String, Integer> decisions = new LinkedHashMap<>();

        Bucket(String pkg) {
            this.pkg = pkg;
        }
    }

    private GuardInterception() {}

    public static boolean isInterceptDecision(String decision) {
        if (decision == null) return false;
        switch (decision) {
            case "DENY_BACKGROUND":
            case "DENY_VIRUSDB":
            case "DENY_HARD":
            case "DENY_RATE":
                return true;
            default:
                return false;
        }
    }

    




    public static List<Bucket> load(Context ctx, long windowMs) {
        List<Bucket> out = new ArrayList<>();
        final long since = System.currentTimeMillis() - windowMs;
        String data = readAuditTail(ctx);
        if (data == null || data.isEmpty()) return out;

        Map<String, Bucket> byPkg = new LinkedHashMap<>();
        
        
        
        
        Map<String, Long> lastEventAt = new LinkedHashMap<>();
        Map<String, String> eventDecision = new LinkedHashMap<>();
        for (String line : data.split("\n")) {
            if (line == null) continue;
            String s = line.trim();
            if (s.length() < 10 || s.charAt(0) != '{') continue;
            long ts = longField(s, "ts");
            if (ts <= 0 || ts < since) continue;
            String decision = strField(s, "decision");
            if (!isInterceptDecision(decision)) continue;
            String pkg = strField(s, "pkg");
            if (pkg == null || pkg.trim().isEmpty()) pkg = "未知来源";
            String argv = strField(s, "argv");
            Bucket b = byPkg.get(pkg);
            if (b == null) {
                b = new Bucket(pkg);
                byPkg.put(pkg, b);
            }
            String eventKey = pkg + "\u0000" + argv;
            Long prev = lastEventAt.get(eventKey);
            boolean sameEvent = prev != null && ts - prev <= 2000L;
            String best = eventDecision.get(eventKey);
            if (!sameEvent) {
                b.count++;
                lastEventAt.put(eventKey, ts);
                eventDecision.put(eventKey, decision);
                Integer d = b.decisions.get(decision);
                b.decisions.put(decision, d == null ? 1 : d + 1);
                best = decision;
            } else if (rank(decision) > rank(best)) {
                eventDecision.put(eventKey, decision);
                best = decision;
            }
            if (ts >= b.lastTs) {
                b.lastTs = ts;
                b.lastDecision = best == null ? decision : best;
                b.lastCommand = argv;
            }
        }
        out.addAll(byPkg.values());
        Collections.sort(out, new Comparator<Bucket>() {
            @Override
            public int compare(Bucket a, Bucket b) {
                if (a.count != b.count) return b.count - a.count;
                return Long.compare(b.lastTs, a.lastTs);
            }
        });
        return out;
    }

    private static int rank(String decision) {
        if (decision == null) return 0;
        switch (decision) {
            case "DENY_VIRUSDB": return 5;
            case "DENY_HARD": return 4;
            case "DENY_BACKGROUND": return 3;
            case "DENY_RATE": return 2;
            default: return 1;
        }
    }

    
    public static String summaryJson(Context ctx, long windowMs) {
        List<Bucket> list = load(ctx, windowMs);
        int total = 0;
        for (Bucket b : list) total += b.count;
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder(512);
        sb.append('{');
        sb.append("\"ok\":true");
        sb.append(",\"total\":").append(total);
        sb.append(",\"apps\":").append(list.size());
        sb.append(",\"windowHours\":").append(Math.max(1, windowMs / 3600_000L));
        sb.append(",\"now\":").append(now);
        sb.append(",\"items\":[");
        int n = 0;
        for (Bucket b : list) {
            if (n++ > 0) sb.append(',');
            sb.append("{\"pkg\":").append(q(b.pkg));
            sb.append(",\"label\":").append(q(labelOf(ctx, b.pkg)));
            sb.append(",\"count\":").append(b.count);
            sb.append(",\"last\":").append(b.lastTs);
            sb.append(",\"decision\":").append(q(decisionLabel(b.lastDecision)));
            sb.append(",\"cmd\":").append(q(b.lastCommand));
            sb.append(",\"decisions\":[");
            int m = 0;
            for (Map.Entry<String, Integer> e : b.decisions.entrySet()) {
                if (m++ > 0) sb.append(',');
                sb.append("{\"d\":").append(q(decisionLabel(e.getKey())))
                        .append(",\"n\":").append(e.getValue()).append('}');
            }
            sb.append("]}");
        }
        sb.append("]}");
        return sb.toString();
    }

    
    public static String decisionLabel(String d) {
        if (d == null) return "已拦截";
        switch (d) {
            case "DENY_BACKGROUND": return "后台拦截";
            case "DENY_VIRUSDB": return "恶意软件";
            case "DENY_HARD": return "危险命令";
            case "DENY_RATE": return "高频拦截";
            default: return "已拦截";
        }
    }

    private static String labelOf(Context ctx, String pkg) {
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            return String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)));
        } catch (Throwable ignored) {
            return pkg;
        }
    }

    



    private static String readAuditTail(Context ctx) {
        try {
            String out = StellarUtils.runCommand(
                    "tail -c 524288 " + AUDIT_FILE + " 2>/dev/null", 15000);
            if (out != null && !out.isEmpty()) return out;
        } catch (Throwable tr) {
            Log.w(TAG, "读审计失败", tr);
        }
        return null;
    }

    

    private static String strField(String line, String key) {
        String k = "\"" + key + "\":\"";
        int i = line.indexOf(k);
        if (i < 0) return "";
        int start = i + k.length();
        int end = start;
        while (end < line.length()) {
            char c = line.charAt(end);
            if (c == '\\') {
                end += 2;
                continue;
            }
            if (c == '"') break;
            end++;
        }
        if (end > line.length()) return "";
        return line.substring(start, Math.min(end, line.length()));
    }

    private static long longField(String line, String key) {
        String k = "\"" + key + "\":";
        int i = line.indexOf(k);
        if (i < 0) return -1;
        int start = i + k.length();
        
        if (start < line.length() && line.charAt(start) == '"') start++;
        int end = start;
        while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
        if (end <= start) return -1;
        try {
            return Long.parseLong(line.substring(start, end));
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static String q(String s) {
        if (s == null) return "\"\"";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        sb.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    else sb.append(c);
            }
        }
        sb.append('"');
        return sb.toString();
    }
}
