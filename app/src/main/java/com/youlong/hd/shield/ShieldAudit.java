// 业务逻辑
package com.youlong.hd.shield;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;


public final class ShieldAudit {

    private static final String PREFS = "shield_audit_prefs";
    private static final String KEY_LAST = "last_hash";
    private static final Object LOCK = new Object();

    private ShieldAudit() {}

    public static void record(Context context, String source, int uid, String pkg,
                              String op, String target, String decision, String detail) {
        if (context == null) return;
        synchronized (LOCK) {
            try {
                JSONObject o = new JSONObject();
                o.put("ts", System.currentTimeMillis());
                o.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                        .format(new Date()));
                o.put("source", nz(source));
                o.put("uid", uid);
                o.put("pkg", nz(pkg));
                o.put("op", nz(op));
                o.put("target", nz(target));
                o.put("decision", nz(decision));
                o.put("detail", nz(detail));
                SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                String prev = sp.getString(KEY_LAST, "GENESIS");
                o.put("prev", prev);
                String hash = sha256(prev + "|" + o);
                o.put("hash", hash);
                File dir = new File(context.getFilesDir(), "shield");
                
                dir.mkdirs();
                File f = new File(dir, "audit.log");
                FileOutputStream out = new FileOutputStream(f, true);
                try {
                    out.write((o.toString() + "\n").getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } finally {
                    try { out.close(); } catch (Throwable ignored) {}
                }
                sp.edit().putString(KEY_LAST, hash).apply();
            } catch (Throwable ignored) {
            }
        }
    }

    public static List<String> tail(Context context, int max) {
        List<String> lines = new ArrayList<>();
        if (context == null) return lines;
        File f = new File(new File(context.getFilesDir(), "shield"), "audit.log");
        if (!f.isFile()) return lines;
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    lines.add(line);
                    if (lines.size() > max * 2) lines.remove(0);
                }
            } finally {
                r.close();
            }
        } catch (Throwable ignored) {
        }
        if (lines.size() > max) return lines.subList(lines.size() - max, lines.size());
        return lines;
    }

    public static boolean verify(Context context) {
        if (context == null) return false;
        File f = new File(new File(context.getFilesDir(), "shield"), "audit.log");
        if (!f.isFile()) return true;
        String prev = "GENESIS";
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), StandardCharsets.UTF_8));
            try {
                String line;
                while ((line = r.readLine()) != null) {
                    JSONObject o = new JSONObject(line);
                    String stored = o.optString("hash", "");
                    o.remove("hash");
                    String calc = sha256(prev + "|" + o);
                    if (!stored.equals(calc)) return false;
                    prev = stored;
                }
            } finally {
                r.close();
            }
        } catch (Throwable t) {
            return false;
        }
        return true;
    }

    private static String sha256(String s) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "ERR";
        }
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }
}
