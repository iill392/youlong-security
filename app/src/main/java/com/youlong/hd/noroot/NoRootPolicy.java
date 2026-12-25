// 特权逻辑
package com.youlong.hd.noroot;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;















public final class NoRootPolicy {

    public static final int TIER_OFF = 0;
    public static final int TIER_ALERT = 1;
    public static final int TIER_BLOCK = 2;

    private static final String PREFS = "no_root_guard";
    private static final String KEY_TIER = "tier";
    private static final String KEY_ARMED = "armed";
    private static final String KEY_ALL_NOTICE = "notified_all";

    private NoRootPolicy() {
    }

    









    public static boolean armed(Context c) {
        if (c == null) return false;
        try {
            return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getBoolean(KEY_ARMED, false);
        } catch (Throwable t) {
            return false;
        }
    }

    public static void setArmed(Context c, boolean on) {
        if (c == null) return;
        try {
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putBoolean(KEY_ARMED, on).apply();
        } catch (Throwable ignored) {
        }
    }

    public static int tier(Context c) {
        if (c == null) return TIER_BLOCK;
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            int t = sp.getInt(KEY_TIER, TIER_BLOCK);
            if (t < TIER_OFF || t > TIER_BLOCK) return TIER_BLOCK;
            return t;
        } catch (Throwable t) {
            return TIER_BLOCK;
        }
    }

    public static void setTier(Context c, int tier) {
        if (c == null) return;
        try {
            int t = tier;
            if (t < TIER_OFF) t = TIER_OFF;
            if (t > TIER_BLOCK) t = TIER_BLOCK;
            c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putInt(KEY_TIER, t).apply();
        } catch (Throwable ignored) {
        }
    }

    public static boolean scanningEnabled(Context c) {
        return tier(c) >= TIER_ALERT;
    }

    public static boolean blockEnabled(Context c) {
        return tier(c) >= TIER_BLOCK;
    }

    
    
    

    private static File allowFile(Context c) {
        File dir = new File(c.getFilesDir(), "noroot");
        
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "allow.txt");
    }

    private static String key(String sha, long size) {
        return (sha == null ? "" : sha) + ":" + size;
    }

    public static boolean isAllowed(Context c, String sha, long size) {
        if (c == null || sha == null || sha.isEmpty()) return false;
        String want = key(sha, size);
        for (String line : readLines(allowFile(c))) {
            if (line.trim().equals(want)) return true;
        }
        return false;
    }

    public static void allow(Context c, String sha, long size) {
        if (c == null || sha == null || sha.isEmpty()) return;
        String want = key(sha, size);
        Set<String> all = new HashSet<>(readLines(allowFile(c)));
        if (all.add(want)) writeLines(allowFile(c), all);
    }

    public static void clearAllow(Context c) {
        if (c == null) return;
        
        allowFile(c).delete();
    }

    private static Set<String> readLines(File f) {
        Set<String> out = new HashSet<>();
        try {
            if (!f.isFile() || f.length() <= 0 || f.length() > 1024 * 512) return out;
            byte[] raw = new byte[(int) f.length()];
            try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
                int off = 0;
                while (off < raw.length) {
                    int n = in.read(raw, off, raw.length - off);
                    if (n <= 0) break;
                    off += n;
                }
            }
            String text = new String(raw, StandardCharsets.UTF_8);
            for (String line : text.split("\n")) {
                String s = line.trim();
                if (!s.isEmpty()) out.add(s);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void writeLines(File f, Set<String> lines) {
        StringBuilder sb = new StringBuilder();
        for (String s : lines) {
            if (s != null && !s.isEmpty()) sb.append(s).append('\n');
        }
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable ignored) {
        }
    }
}
