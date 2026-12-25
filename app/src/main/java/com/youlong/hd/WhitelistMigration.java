// 策略逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import java.util.ArrayList;
import java.util.List;

















public final class WhitelistMigration {

    private static final String TAG = "WhitelistMigration";
    private static final String SHIELD_PREFS = "shield_prefs";
    private static final String KEY_WHITELIST = "whitelist_pkgs";

    private WhitelistMigration() {
    }

    
    public static void cleanupAsync(final Context context) {
        if (context == null) return;
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            try {
                int removed = cleanup(app);
                if (removed > 0) {
                    Log.i(TAG, "已清理旧版自动加入的系统白名单: " + removed);
                    RuntimeEventLog.log(app, "MIGRATION",
                            "清理旧版自动加入的系统白名单 " + removed + " 个");
                }
            } catch (Throwable tr) {
                Log.w(TAG, "清理旧版系统白名单失败", tr);
            }
        }, "Whitelist-Migration").start();
    }

    





    public static int cleanup(Context context) {
        if (context == null) return 0;
        PackageManager pm = context.getPackageManager();
        if (pm == null) return 0;

        List<ApplicationInfo> installed;
        try {
            installed = pm.getInstalledApplications(0);
        } catch (Throwable tr) {
            Log.w(TAG, "读取已安装应用失败，跳过迁移", tr);
            return 0;
        }
        if (installed == null || installed.isEmpty()) return 0;

        java.util.Set<String> systemPkgs = new java.util.HashSet<>();
        for (ApplicationInfo ai : installed) {
            if (ai == null || ai.packageName == null) continue;
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) {
                systemPkgs.add(ai.packageName);
            }
        }

        SharedPreferences prefs = context.getSharedPreferences(SHIELD_PREFS, Context.MODE_PRIVATE);
        String raw = prefs.getString(KEY_WHITELIST, "");
        if (raw == null) raw = "";

        List<String> keep = new ArrayList<>();
        int removed = 0;
        for (String part : raw.split(",")) {
            String pkg = part == null ? "" : part.trim();
            if (pkg.isEmpty()) continue;
            if (systemPkgs.contains(pkg)) {
                removed++;
            } else {
                keep.add(pkg);
            }
        }

        if (removed > 0) {
            StringBuilder sb = new StringBuilder();
            for (String pkg : keep) {
                if (sb.length() > 0) sb.append(',');
                sb.append(pkg);
            }
            prefs.edit().putString(KEY_WHITELIST, sb.toString()).apply();
        }

        
        
        
        WhitelistActivity.syncToStellar(context);
        return removed;
    }
}
