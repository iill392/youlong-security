// 策略逻辑
package com.youlong.hd;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;




















public final class DeletePolicy {

    
    public static final String SMART = "smart";
    public static final String DENY = "deny";
    public static final String ASK = "ask";
    public static final String ALLOW = "allow";

    private static final String PREFS = "shield_prefs";
    private static final String KEY = "delete_policy";

    
    public static final String MIRROR_FILE = "/data/adb/youlong/delete_policy";
    
    public static final String ALLOW_FILE = "/data/adb/youlong/delete_allow.txt";

    



    private static final String[] BUILTIN_PREFIXES = {
            "/dev/null", "/proc/", "/sys/", "/data/local/tmp/youlong/",
            "/data/adb/youlong/", "/data/adb/modules/youlong_gate/"
    };

    private DeletePolicy() {
    }

    
    public static String normalize(String v) {
        if (v == null) return SMART;
        String t = v.trim().toLowerCase(java.util.Locale.ROOT);
        if (ASK.equals(t)) return ASK;
        if (ALLOW.equals(t)) return ALLOW;
        if (DENY.equals(t)) return DENY;
        return SMART;
    }

    
    public static String get(Context c) {
        if (c == null) return SMART;
        try {
            return normalize(c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY, SMART));
        } catch (Throwable t) {
            return SMART;
        }
    }

    




    public static boolean set(Context c, String policy) {
        if (c == null) return false;
        final String p = normalize(policy);
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY, p).apply();
        } catch (Throwable t) {
            return false;
        }
        mirror(c, p);
        return true;
    }

    
    public static boolean syncMirror(Context c) {
        return mirror(c, get(c));
    }

    
    public static boolean mirror(Context c, String policy) {
        final String p = normalize(policy);
        try {
            boolean ok = RootProxy.writeRootFile(MIRROR_FILE, p + "\n", false);
            
            RootProxy.runAsRoot("chmod 0600 " + MIRROR_FILE + " 2>/dev/null || true\n", 8000L);
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static List<String> allowPrefixes(Context c) {
        List<String> out = new ArrayList<>();
        try {
            
            String raw = RootProxy.readRootFile(ALLOW_FILE, 64 * 1024);
            if (raw == null || raw.isEmpty()) return out;
            for (String line : raw.split("\n")) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) continue;
                out.add(t);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    





    public static boolean isDeleteAllowed(Context c, String path) {
        if (path == null) return false;
        String p = path.trim();
        if (p.isEmpty()) return false;
        for (String pre : BUILTIN_PREFIXES) {
            if (p.equals(pre) || p.startsWith(pre)) return true;
        }
        for (String pre : allowPrefixes(c)) {
            if (pre.isEmpty()) continue;
            if (p.equals(pre) || p.startsWith(pre)) return true;
        }
        return false;
    }

    







    public static boolean appendSessionAllow(Context c, String path) {
        if (path == null) return false;
        String p = path.trim();
        if (p.isEmpty()) return false;
        try {
            if (isDeleteAllowed(c, p)) return true;
            List<String> lines = allowPrefixes(c);
            if (lines.contains(p)) return true;
            lines.add(p);
            StringBuilder sb = new StringBuilder();
            for (String line : lines) sb.append(line).append('\n');
            boolean ok = RootProxy.writeRootFile(ALLOW_FILE, sb.toString(), false);
            if (ok) {
                RootProxy.runAsRoot("chmod 0600 " + ALLOW_FILE + " 2>/dev/null || true\n", 8000L);
            }
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static String describe(Context c) {
        switch (get(c)) {
            case DENY:
                return "全部拦截（所有删除直接拒绝，只审计）";
            case ASK:
                return "全部询问（每次删除都弹卡，20 秒不选自动拒绝）";
            case ALLOW:
                return "全部放行（只审计，不弹卡）";
            case SMART:
            default:
                return "智能（推荐：只询问删除关键数据/系统文件，普通清理直接执行）";
        }
    }
}
