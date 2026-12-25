// 病毒检测
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;


final class SandboxNameDb {
    private static final String URL =
            "https://yl-tool-data.pages.dev/geji.json";
    private static final String PREFS = "shield_prefs";
    private static final String KEY = "sandbox_danger_names";
    private static final String KEY_AT = "sandbox_danger_names_at";

    private static volatile List<String> names;
    private static volatile long lastRefresh;
    private static volatile boolean loading;

    private SandboxNameDb() {}

    static boolean isDangerousName(Context c, String nameOrPath) {
        if (c == null || nameOrPath == null || nameOrPath.isEmpty()) return false;
        ensureLoaded(c);
        String low = nameOrPath.toLowerCase(Locale.ROOT);
        for (String n : names) {
            if (n.length() >= 2 && low.contains(n)) return true;
        }
        return false;
    }

    static void refreshAsync(Context c) {
        if (c == null || loading) return;
        final Context app = c.getApplicationContext();
        if (app == null) return;
        loading = true;
        new Thread(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(URL);
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                conn.setRequestProperty("User-Agent", "YouLong-Shield");
                if (conn.getResponseCode() / 100 != 2) return;
                InputStream in = conn.getInputStream();
                StringBuilder sb = new StringBuilder();
                BufferedReader br = new BufferedReader(
                        new InputStreamReader(in, StandardCharsets.UTF_8));
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
                br.close();
                List<String> found = new ArrayList<>();
                collect(sb.toString(), found);
                if (found.isEmpty()) return;
                JSONArray arr = new JSONArray();
                for (String n : found) arr.put(n);
                SharedPreferences sp = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
                sp.edit().putString(KEY, arr.toString())
                        .putLong(KEY_AT, System.currentTimeMillis()).apply();
                names = found;
                lastRefresh = System.currentTimeMillis();
            } catch (Throwable ignored) {
            } finally {
                if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
                loading = false;
            }
        }, "yl-sandbox-names").start();
    }

    private static void ensureLoaded(Context c) {
        if (names != null) {
            if (System.currentTimeMillis() - lastRefresh > 6L * 60L * 60L * 1000L) {
                refreshAsync(c);
            }
            return;
        }
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String json = sp.getString(KEY, "");
            List<String> out = new ArrayList<>();
            if (json != null && !json.isEmpty()) {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim().toLowerCase(Locale.ROOT);
                    if (s.length() >= 2) out.add(s);
                }
            }
            names = out;
            lastRefresh = sp.getLong(KEY_AT, 0L);
        } catch (Throwable ignored) {
            names = new ArrayList<>();
        }
        refreshAsync(c);
    }

    
    private static void collect(String json, List<String> out) {
        try {
            Object o = new JSONArray(json);
            collectJson(o, out);
            return;
        } catch (Throwable ignored) {
        }
        try {
            collectJson(new JSONObject(json), out);
        } catch (Throwable ignored) {
        }
    }

    private static void collectJson(Object o, List<String> out) {
        if (o == null) return;
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            for (int i = 0; i < a.length(); i++) collectJson(a.opt(i), out);
            return;
        }
        if (o instanceof JSONObject) {
            JSONObject obj = (JSONObject) o;
            java.util.Iterator<String> it = obj.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = obj.opt(k);
                String kl = k == null ? "" : k.toLowerCase(Locale.ROOT);
                if (v instanceof String && (kl.contains("name") || kl.contains("file")
                        || kl.contains("title") || kl.contains("keyword"))) {
                    add((String) v, out);
                } else {
                    collectJson(v, out);
                }
            }
            return;
        }
        if (o instanceof String) add((String) o, out);
    }

    private static void add(String s, List<String> out) {
        if (s == null) return;
        String v = s.trim().toLowerCase(Locale.ROOT);
        if (v.length() < 2 || v.length() > 80) return;
        if (v.startsWith("http://") || v.startsWith("https://")) return;
        if (!out.contains(v)) out.add(v);
    }
}
