// 病毒检测
package com.youlong.hd;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;








































public final class VirusScanner {

    private static final String TAG = "VirusScanner";

    





    private static final long CONTENT_SCAN_BUDGET_MS = 8000L;

    private VirusScanner() {}

    



    public static String status(Context ctx) {
        try {
            VirusDb.Data db = VirusDb.get(ctx);
            JSONObject o = new JSONObject();
            o.put("ready", !db.isEmpty());
            o.put("total", db.total());
            o.put("refreshing", VirusDb.isRefreshing());
            o.put("reachable", VirusDb.isServerReachable());
            o.put("lastSuccess", VirusDb.getLastSuccess());
            o.put("fetchTime", VirusDb.getCachedFetchTime());
            
            
            o.put("contentReady", safeContentReady(ctx));
            o.put("contentVersion", safeContentVersion(ctx));
            o.put("contentChecked", 0);
            o.put("contentTruncated", false);
            
            o.put("contentPeriodic", safePeriodicStarted());
            o.put("contentPollIntervalMs", safePollIntervalMs());
            o.put("contentPollCount", safePollCount());
            o.put("contentLastPoll", safeLastPollAt());
            return o.toString();
        } catch (Throwable tr) {
            Log.e(TAG, "status error", tr);
            return "{\"ready\":false,\"total\":0,\"refreshing\":false,"
                    + "\"contentReady\":false,\"contentVersion\":\"\","
                    + "\"contentChecked\":0,\"contentTruncated\":false}";
        }
    }

    







    public static String scan(Context ctx) {
        long started = System.currentTimeMillis();
        try {
            VirusDb.Data db = VirusDb.get(ctx);

            
            
            try { VirusDb.refreshAsync(ctx); } catch (Throwable ignored) {}

            if (db.isEmpty()) {
                
                VirusDb.refreshAsync(ctx);
                JSONObject o = new JSONObject();
                o.put("ready", false);
                o.put("dbTotal", 0);
                o.put("scanned", 0);
                o.put("certain", new JSONArray());
                o.put("suspect", new JSONArray());
                
                o.put("contentReady", safeContentReady(ctx));
                o.put("contentVersion", safeContentVersion(ctx));
                o.put("contentChecked", 0);
                o.put("contentTruncated", false);
                return o.toString();
            }

            PackageManager pm = ctx.getPackageManager();
            Map<String, AppEntry> apps = collectInstalledApps(ctx, pm);

            final List<Hit> certain = new ArrayList<>();
            final List<Hit> suspect = new ArrayList<>();
            int scanned = 0;

            for (AppEntry e : apps.values()) {
                if (e == null || e.pkg == null || e.pkg.isEmpty()) continue;
                if (e.pkg.equals(ctx.getPackageName())) continue;
                
                
                if ("com.youlong.zoo".equals(e.pkg) || "com.youlong.tool".equals(e.pkg)) continue;
                
                if (VirusAutoScanner.isWhitelisted(ctx, e.pkg)) continue;
                
                if (e.system) continue;

                String label = e.label == null || e.label.isEmpty() ? e.pkg : e.label;
                scanned++;
                try {
                    if (db.isCertain(e.pkg, label)) {
                        certain.add(new Hit(e.pkg, label, "病毒", true));
                    } else {
                        String why = db.matchSuspect(e.pkg, label);
                        if (why != null) {
                            suspect.add(new Hit(e.pkg, label, why, false));
                        }
                    }
                } catch (Throwable tr) {
                    Log.w(TAG, "比对失败: " + e.pkg, tr);
                }
            }

            
            
            
            
            
            
            
            
            
            
            
            
            
            final boolean contentReady = false;
            final String contentVersion = "";
            final int contentChecked = 0;
            final boolean contentTruncated = false;

            
            Comparator<Hit> byName = new Comparator<Hit>() {
                @Override
                public int compare(Hit a, Hit b) {
                    return a.name.compareToIgnoreCase(b.name);
                }
            };
            Collections.sort(certain, byName);
            Collections.sort(suspect, byName);

            
            
            try {
                java.util.List<String> matched = new ArrayList<>();
                for (int i = 0; i < certain.size(); i++) matched.add(certain.get(i).pkg);
                for (int i = 0; i < suspect.size(); i++) matched.add(suspect.get(i).pkg);
                VirusContentDb.onPackagesMatched(ctx, matched);
            } catch (Throwable tr) {
                Log.w(TAG, "记录内置特权黑名单失败", tr);
            }

            JSONObject o = new JSONObject();
            o.put("ready", true);
            o.put("dbTotal", db.total());
            o.put("scanned", scanned);
            o.put("elapsed", System.currentTimeMillis() - started);
            o.put("certain", toJson(certain));
            o.put("suspect", toJson(suspect));
            
            o.put("contentReady", contentReady);
            o.put("contentVersion", contentVersion);
            o.put("contentChecked", contentChecked);
            o.put("contentTruncated", contentTruncated);
            Log.i(TAG, "扫描完成: 应用=" + scanned + " 100%病毒=" + certain.size()
                    + " 可疑=" + suspect.size()
                    + " 内容检测=" + contentChecked + (contentTruncated ? "(截断)" : "")
                    + " 耗时=" + (System.currentTimeMillis() - started) + "ms");
            return o.toString();
        } catch (Throwable tr) {
            Log.e(TAG, "scan error", tr);
            try {
                JSONObject o = new JSONObject();
                o.put("ready", false);
                o.put("error", tr.getClass().getSimpleName());
                o.put("certain", new JSONArray());
                o.put("suspect", new JSONArray());
                o.put("contentReady", false);
                o.put("contentVersion", "");
                o.put("contentChecked", 0);
                o.put("contentTruncated", false);
                return o.toString();
            } catch (Throwable ignored) {
                return "{\"ready\":false,\"certain\":[],\"suspect\":[],"
                        + "\"contentReady\":false,\"contentVersion\":\"\","
                        + "\"contentChecked\":0,\"contentTruncated\":false}";
            }
        }
    }

    
    
    
    
    private static boolean safeContentReady(Context ctx) {
        return false;
    }

    
    private static String safeContentVersion(Context ctx) {
        return "";
    }

    
    private static boolean safePeriodicStarted() {
        try {
            return VirusContentDb.isPeriodicRefreshStarted();
        } catch (Throwable tr) {
            return false;
        }
    }

    private static long safePollIntervalMs() {
        try {
            return VirusContentDb.getPollIntervalMs();
        } catch (Throwable tr) {
            return 0L;
        }
    }

    private static int safePollCount() {
        try {
            return VirusContentDb.getPollCount();
        } catch (Throwable tr) {
            return 0;
        }
    }

    private static long safeLastPollAt() {
        try {
            return VirusContentDb.getLastPollAt();
        } catch (Throwable tr) {
            return 0L;
        }
    }

    
    
    
    private static Map<String, AppEntry> collectInstalledApps(Context ctx, PackageManager pm) {
        LinkedHashMap<String, AppEntry> map = new LinkedHashMap<>();

        
        try {
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            if (installed != null) {
                for (ApplicationInfo ai : installed) {
                    if (ai == null || ai.packageName == null) continue;
                    if (VirusAutoScanner.isWhitelisted(ctx, ai.packageName)) continue;
                    String label = "";
                    try {
                        CharSequence cs = pm.getApplicationLabel(ai);
                        if (cs != null) label = cs.toString().trim();
                    } catch (Throwable ignored) {}
                    map.put(ai.packageName, new AppEntry(ai.packageName, label, ai));
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "getInstalledApplications 失败", tr);
        }

        
        try {
            Intent main = new Intent(Intent.ACTION_MAIN);
            main.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> ris = pm.queryIntentActivities(main, 0);
            if (ris != null) {
                for (ResolveInfo ri : ris) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || map.containsKey(pkg)) continue;
                    if (VirusAutoScanner.isWhitelisted(ctx, pkg)) continue;
                    String label = "";
                    try {
                        CharSequence cs = ri.loadLabel(pm);
                        if (cs != null) label = cs.toString().trim();
                    } catch (Throwable ignored) {}
                    ApplicationInfo ai = ri.activityInfo.applicationInfo;
                    map.put(pkg, new AppEntry(pkg, label, ai));
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "queryIntentActivities 失败", tr);
        }

        return map;
    }

    private static JSONArray toJson(List<Hit> hits) throws Exception {
        JSONArray arr = new JSONArray();
        for (Hit h : hits) {
            JSONObject o = new JSONObject();
            o.put("pkg", h.pkg);
            o.put("name", h.name);
            o.put("why", h.why);
            o.put("certain", h.certain);
            arr.put(o);
        }
        return arr;
    }

    
    private static final class AppEntry {
        final String pkg;
        final String label;
        
        final boolean system;
        final int uid;

        AppEntry(String pkg, String label, ApplicationInfo ai) {
            this.pkg = pkg;
            this.label = label;
            boolean sys = false;
            int u = -1;
            if (ai != null) {
                sys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                u = ai.uid;
            }
            this.system = sys;
            this.uid = u;
        }
    }

    private static final class Hit {
        final String pkg;
        final String name;
        final String why;
        final boolean certain;

        Hit(String pkg, String name, String why, boolean certain) {
            this.pkg = pkg;
            this.name = name;
            this.why = why;
            this.certain = certain;
        }
    }
}
