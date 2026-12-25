// 病毒检测
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;













final class AdbPortDb {

    private static final String TAG = "AdbPortDb";
    private static final String URL =
            "https://yl-tool-data.pages.dev/duankou.json";
    private static final String PREFS = "shield_prefs";
    private static final String KEY = "adb_extra_ports";
    private static final String KEY_AT = "adb_extra_ports_at";
    private static final long REFRESH_MS = 6L * 60L * 60L * 1000L;
    private static final int MAX_PORTS = 64;

    private static final Object LOCK = new Object();
    private static volatile int[] ports;
    private static volatile long lastRefresh;
    private static volatile boolean loading;

    private AdbPortDb() {}

    static int[] getPorts(Context c) {
        if (c == null) return new int[0];
        ensureLoaded(c);
        refreshAsync(c);
        synchronized (LOCK) {
            return ports == null ? new int[0] : ports.clone();
        }
    }

    static void refreshAsync(Context c) {
        if (c == null) return;
        final Context app = c.getApplicationContext();
        if (app == null) return;
        ensureLoaded(app);
        synchronized (LOCK) {
            if (loading) return;
            if (ports != null && ports.length > 0
                    && System.currentTimeMillis() - lastRefresh < REFRESH_MS) return;
            loading = true;
        }
        new Thread(() -> {
            try {
                fetchAndSave(app);
            } finally {
                synchronized (LOCK) {
                    loading = false;
                }
            }
        }, "yl-adb-port-db").start();
    }

    
    static int[] refreshNow(Context c) {
        if (c == null) return new int[0];
        final Context app = c.getApplicationContext();
        if (app == null) return new int[0];
        ensureLoaded(app);
        synchronized (LOCK) {
            if (loading) {
                return ports == null ? new int[0] : ports.clone();
            }
            loading = true;
        }
        try {
            fetchAndSave(app);
        } finally {
            synchronized (LOCK) {
                loading = false;
            }
        }
        synchronized (LOCK) {
            return ports == null ? new int[0] : ports.clone();
        }
    }

    private static void ensureLoaded(Context c) {
        if (ports != null) return;
        synchronized (LOCK) {
            if (ports != null) return;
            int[] loaded = loadFromPrefs(c);
            ports = loaded;
            lastRefresh = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getLong(KEY_AT, 0L);
        }
    }

    private static int[] loadFromPrefs(Context c) {
        try {
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String raw = sp.getString(KEY, "");
            if (raw == null || raw.isEmpty()) return new int[0];
            JSONArray arr = new JSONArray(raw);
            Set<Integer> out = new LinkedHashSet<>();
            for (int i = 0; i < arr.length() && out.size() < MAX_PORTS; i++) {
                int p = arr.optInt(i, -1);
                if (valid(p)) out.add(p);
            }
            return toArray(out);
        } catch (Throwable ignored) {
            return new int[0];
        }
    }

    private static void fetchAndSave(Context app) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(5000);
            conn.setReadTimeout(5000);
            conn.setRequestProperty("User-Agent", "YouLong-Shield");
            if (conn.getResponseCode() / 100 != 2) return;

            InputStream in = conn.getInputStream();
            BufferedReader br = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
                if (sb.length() > 64 * 1024) break; 
            }
            br.close();

            Set<Integer> found = parse(sb.toString());
            if (found.isEmpty()) return; 

            JSONArray arr = new JSONArray();
            for (Integer p : found) arr.put(p);
            int[] newPorts = toArray(found);
            synchronized (LOCK) {
                ports = newPorts;
                lastRefresh = System.currentTimeMillis();
                app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .edit()
                        .putString(KEY, arr.toString())
                        .putLong(KEY_AT, lastRefresh)
                        .apply();
            }
            Log.i(TAG, "ADB 端口库刷新成功: " + found.size() + " 个端口");
        } catch (Throwable tr) {
            Log.w(TAG, "ADB 端口库刷新失败，保留旧缓存", tr);
        } finally {
            if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) {}
        }
    }

    
    private static Set<Integer> parse(String text) {
        Set<Integer> out = new LinkedHashSet<>();
        if (text == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?<!\\d)(\\d{1,5})(?!\\d)")
                .matcher(text);
        while (m.find() && out.size() < MAX_PORTS) {
            try {
                int p = Integer.parseInt(m.group(1));
                if (valid(p)) out.add(p);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    private static boolean valid(int p) {
        return p >= 1024 && p <= 65535;
    }

    private static int[] toArray(Set<Integer> set) {
        int[] out = new int[set.size()];
        int i = 0;
        for (Integer p : set) out[i++] = p;
        return out;
    }
}
