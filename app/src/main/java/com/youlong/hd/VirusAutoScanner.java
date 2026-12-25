// 病毒检测
package com.youlong.hd;

import android.app.ActivityManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;

import androidx.core.app.NotificationCompat;
import androidx.core.app.NotificationManagerCompat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

















public final class VirusAutoScanner {

    private static final String TAG = "VirusAutoScanner";

    private static final String PREF = "virus_auto_scan";
    private static final String K_ALERTED_PREFIX = "alerted_";

    
    private static final String CHANNEL_ID = "virus_db_alert";

    
    private static final long SCAN_BUDGET_MS = 45000L;

    
    private static final long SINGLE_SCAN_BUDGET_MS = 15000L;

    private static final AtomicBoolean RUNNING = new AtomicBoolean(false);
    
    private static final AtomicInteger CURSOR = new AtomicInteger(0);
    
    private static final Object ALERT_LOCK = new Object();

    
    private static Set<String> effectiveWhitelist(Context ctx) {
        Set<String> out = new HashSet<>(WhitelistActivity.DEFAULT_TRUSTED_PKGS);
        try {
            out.addAll(WhitelistPolicy.parseCsv(ctx.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getString("whitelist_pkgs", "")));
        } catch (Throwable ignored) {
        }
        return out;
    }

    public static boolean isWhitelisted(Context ctx, String pkg) {
        return ctx != null && WhitelistPolicy.contains(effectiveWhitelist(ctx), pkg);
    }

    



    private static volatile Set<String> A11Y_PKGS = Collections.emptySet();

    private VirusAutoScanner() {}

    
    
    

    





    public static void scanOnce(final Context ctx) {
        if (ctx == null) return;
        if (!RUNNING.compareAndSet(false, true)) {
            Log.d(TAG, "上一轮检测还没结束，跳过本次");
            return;
        }
        final Context app = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        try {
            
            final PackageManager pm = app.getPackageManager();
            A11Y_PKGS = readA11yPkgs(app);
            List<ApplicationInfo> installed = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            if (installed == null || installed.isEmpty()) return;

            final List<ApplicationInfo> candidates = new ArrayList<>();
            for (ApplicationInfo ai : installed) {
                if (ai == null || ai.packageName == null) continue;
                if (shouldSkip(app, ai)) continue;
                candidates.add(ai);
            }
            if (candidates.isEmpty()) return;

            final int size = candidates.size();
            final int start = Math.floorMod(CURSOR.get(), size);
            final long deadline = System.currentTimeMillis() + SCAN_BUDGET_MS;

            final AtomicInteger next = new AtomicInteger(0);
            final AtomicReference<Hit> found = new AtomicReference<>();
            final AtomicBoolean timedOut = new AtomicBoolean(false);

            final int workers = Math.min(3,
                    Math.max(1, Runtime.getRuntime().availableProcessors() / 2));
            Thread[] threads = new Thread[workers];
            for (int w = 0; w < workers; w++) {
                threads[w] = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        while (found.get() == null) {
                            int i = next.getAndIncrement();
                            if (i >= size) return;
                            if (System.currentTimeMillis() > deadline) {
                                timedOut.set(true);
                                return;
                            }
                            int idx = (start + i) % size;
                            ApplicationInfo ai = candidates.get(idx);
                            if (ai == null || ai.packageName == null) continue;
                            String label = labelOf(pm, ai);
                            String reason = matchReason(app, ai.packageName, label, deadline);
                            if (reason != null) {
                                found.compareAndSet(null,
                                        new Hit(ai.packageName, label, reason, idx));
                                return;
                            }
                        }
                    }
                }, "VirusScan-" + w);
                threads[w].start();
            }

            for (Thread t : threads) {
                try {
                    t.join(90000L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                }
            }

            rearmLockerHijack(app);
            Hit hit = found.get();
            if (hit != null) {
                CURSOR.set((start + hit.index + 1) % size);
                synchronized (ALERT_LOCK) {
                    
                    if (isWhitelisted(app, hit.pkg)) return;
                    boolean firstAlert = markAlerted(app, hit.pkg);
                    if (firstAlert) {
                        VirusContentDb.onPackageMatched(app, hit.pkg);
                        Log.w(TAG, "发现高风险应用: " + hit.pkg + "（" + hit.label + "）→ " + hit.reason);
                        
                        
                    }
                    if (hit.reason != null && hit.reason.startsWith("内容特征命中")) {
                        requestNeutralize(app, hit.pkg);
                    }
                }
                return;
            }

            if (timedOut.get()) {
                int done = Math.min(next.get(), size);
                CURSOR.set((start + done) % size);
                Log.i(TAG, "本轮检测达到时间预算，已检测 " + done + " 个，下轮继续");
            } else {
                CURSOR.set(0);
            }
        } catch (Throwable tr) {
            Log.w(TAG, "后台病毒库检测异常（下轮继续）", tr);
        } finally {
            RUNNING.set(false);
        }
    }

    
    
    

    



    public static void scanPackage(final Context ctx, final String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return;
        final Context app = ctx.getApplicationContext() != null
                ? ctx.getApplicationContext() : ctx;
        try {
            
            PackageManager pm = app.getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (shouldSkip(app, ai)) return;

            long deadline = System.currentTimeMillis() + SINGLE_SCAN_BUDGET_MS;
            String label = labelOf(pm, ai);
            String reason = matchReason(app, pkg, label, deadline);
            
            
            if (reason == null) {
                try {
                    VirusContentDb.Verdict v = VirusContentDb.inspectApk(app, pkg, deadline);
                    if (v != null && v.level == VirusContentDb.BLOCK) {
                        reason = "内容特征命中：" + v.reason;
                    }
                } catch (Throwable tr) {
                    Log.w(TAG, "新装应用内容检测失败: " + pkg, tr);
                }
            }
            if (reason == null) {
                
                VirusContentDb.removeMatchedPackage(app, pkg);
                return;
            }
            synchronized (ALERT_LOCK) {
                if (isWhitelisted(app, pkg)) return;
                boolean firstAlert = markAlerted(app, pkg);
                if (firstAlert) {
                    VirusContentDb.onPackageMatched(app, pkg);
                    Log.w(TAG, "新装应用命中黑名单: " + pkg + "（" + label + "）→ " + reason);
                    
                }
                if (reason != null && reason.startsWith("内容特征命中")) {
                    requestNeutralize(app, pkg);
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "单包检测异常: " + pkg, tr);
        }
    }

    
    private static final class Hit {
        final String pkg;
        final String label;
        final String reason;
        
        final int index;

        Hit(String pkg, String label, String reason, int index) {
            this.pkg = pkg;
            this.label = label;
            this.reason = reason;
            this.index = index;
        }
    }

    
    
    

    
    private static String matchReason(Context ctx, String pkg, String label, long deadline) {
        
        try {
            VirusDb.Data db = VirusDb.get(ctx);
            if (db != null && db.isBlacklisted(pkg, label)) {
                return "命中黑名单（safe1/safe2/名称库）";
            }
        } catch (Throwable tr) {
            Log.w(TAG, "黑名单比对失败: " + pkg, tr);
        }
        
        try {
            if (A11Y_PKGS.contains(pkg)) {
                VirusContentDb.Verdict v = VirusContentDb.inspectApk(ctx, pkg, deadline);
                if (v != null && v.level == VirusContentDb.BLOCK) {
                    return "内容特征命中：" + v.reason;
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "内容检测失败: " + pkg, tr);
        }
        return null;
    }

    




    private static void requestNeutralize(Context ctx, String pkg) {
        if (isWhitelisted(ctx, pkg)) return;
        try {
            PhoenixProbeService.activateLockerHijack(ctx, pkg);
            neutralizeLockerPackage(ctx, pkg);
        } catch (Throwable tr) {
            Log.w(TAG, "开启锁机样本独立 fake 失败: " + pkg, tr);
        }
    }

    
    public static void neutralizeLockerPackage(Context ctx, String pkg) {
        if (ctx == null) return;
        if (isWhitelisted(ctx, pkg)) return;
        try {
            String safePkg = pkg == null ? "" : pkg.replaceAll("[^A-Za-z0-9._-]", "");
            boolean localKillAttempted = false;
            if (!safePkg.isEmpty()) {
                if (safePkg.equals(AdSkipService.getCurrentPackage())
                        && AdSkipService.moveHomeForLocker()) {
                    try { Thread.sleep(250L); } catch (InterruptedException ignored) {}
                }
                try {
                    ActivityManager am = (ActivityManager)
                            ctx.getSystemService(Context.ACTIVITY_SERVICE);
                    if (am != null) {
                        am.killBackgroundProcesses(safePkg);
                        localKillAttempted = true;
                    }
                } catch (Throwable ignored) {}
            }
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                String msg = "周期停止 " + safePkg + " 内置特权不可用，本地killBackground="
                        + localKillAttempted;
                Log.i(TAG, msg);
                try { RuntimeEventLog.log(ctx, "LOCKER", msg); } catch (Throwable ignored) {}
                return;
            }
            StringBuilder cmd = new StringBuilder();
            if (!safePkg.isEmpty()) {
                cmd.append("am force-stop ").append(safePkg).append(" >/dev/null 2>&1; ");
            }
            cmd.append("for n in ball guard watchdog a11y_block hunt hunt_keeper suppress; do ");
            cmd.append("for p in $(pidof $n 2>/dev/null); do kill -9 $p 2>/dev/null; done; done; ");
            cmd.append("rm -rf /data/local/tmp/miozhi_ball; ");
            cmd.append("echo YL_LOCKER_NEUTRALIZED");
            String out = StellarUtils.runCommand(cmd.toString(), 3000);
            String msg = "周期停止 " + safePkg + " 本地killBackground=" + localKillAttempted
                    + " Stellar=" + (out == null ? "" : out.trim());
            Log.i(TAG, msg);
            try { RuntimeEventLog.log(ctx, "LOCKER", msg); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    
    public static void sweepMatchedLockers(Context ctx) {
        if (ctx == null) return;
        try {
            for (String p : VirusContentDb.matchedPackages(ctx)) {
                if (p != null && !p.isEmpty() && !isWhitelisted(ctx, p)) neutralizeLockerPackage(ctx, p);
            }
        } catch (Throwable ignored) {}
    }

    
    public static void onForegroundPackage(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return;
        try {
            if (pkg.equals(ctx.getPackageName())) return;
            if (isWhitelisted(ctx, pkg)) return;
            boolean locker = VirusContentDb.isMatchedPackage(ctx, pkg)
                    || PrivateAdbScanner.isLockerFamilyApk(ctx, pkg);
            if (locker) forceLockerHijack(ctx, pkg);
        } catch (Throwable ignored) {}
    }

    
    public static void showPeriodicLockerAlert(Context ctx) {
        if (ctx == null) return;
        try {
            
            PhoenixCommandGuardOverlay.dismissLockerBlockedContainingWhitelist(ctx);
            java.util.List<String> names = new java.util.ArrayList<>();
            java.util.List<String> packages = new java.util.ArrayList<>();
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            java.util.Set<String> whitelist = effectiveWhitelist(ctx);
            for (String p : VirusContentDb.matchedPackages(ctx)) {
                if (whitelist.contains(p)) continue;
                try {
                    android.content.pm.ApplicationInfo ai = pm.getApplicationInfo(p, 0);
                    CharSequence label = pm.getApplicationLabel(ai);
                    String name = label == null ? p : label.toString().trim();
                    if (name.isEmpty()) name = p;
                    if (!names.contains(name)) names.add(name);
                    if (!packages.contains(p)) packages.add(p);
                } catch (Throwable ignored) {}
            }
            if (names.isEmpty()) return;
            String appNames = android.text.TextUtils.join("、", names);
            boolean shown = PhoenixCommandGuardOverlay.showLockerBlocked(ctx, appNames,
                    "检测到可能为超高级窃取用户隐私，偷偷上传、用户资料与账户密码等行为。我们已强行阻止。",
                    packages.toArray(new String[0]));
            String msg = "周期告警 每10秒 命中=" + packages + " 已显示=" + shown;
            Log.i(TAG, msg);
            try { RuntimeEventLog.log(ctx, "LOCKER", msg); } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    
    public static void rearmLockerHijack(Context ctx) {
        if (ctx == null) return;
        try {
            for (String p : VirusContentDb.matchedPackages(ctx)) {
                if (p != null && !p.isEmpty() && !isWhitelisted(ctx, p)) {
                    PhoenixProbeService.activateLockerHijack(ctx, p);
                    neutralizeLockerPackage(ctx, p);
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "重新武装锁机 fake 失败", tr);
        }
    }

    
    public static void forceLockerHijack(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return;
        if (isWhitelisted(ctx, pkg)) return;
        try {
            VirusContentDb.onPackageMatched(ctx, pkg);
            requestNeutralize(ctx, pkg);
        } catch (Throwable tr) {
            Log.w(TAG, "强制锁机 fake 失败", tr);
        }
    }

    
    private static Set<String> readA11yPkgs(Context ctx) {
        Set<String> out = new HashSet<>();
        try {
            String cur = Settings.Secure.getString(ctx.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (cur != null) {
                for (String entry : cur.split(":")) {
                    String e = entry == null ? "" : entry.trim();
                    int slash = e.indexOf('/');
                    if (slash > 0) out.add(e.substring(0, slash));
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static boolean shouldSkip(Context ctx, ApplicationInfo ai) {
        String pkg = ai.packageName;
        if (pkg.equals(ctx.getPackageName())) return true;
        if (isWhitelisted(ctx, pkg)) return true;
        if ("com.youlong.tool".equals(pkg) || "com.youlong.zoo".equals(pkg)) return true;
        
        return (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
    }

    private static String labelOf(PackageManager pm, ApplicationInfo ai) {
        try {
            CharSequence cs = pm.getApplicationLabel(ai);
            if (cs != null) {
                String s = cs.toString().trim();
                if (!s.isEmpty()) return s;
            }
        } catch (Throwable ignored) {}
        return ai.packageName;
    }

    
    
    

    private static boolean markAlerted(Context ctx, String pkg) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
            String current = versionTag(ctx, pkg);
            String old = sp.getString(K_ALERTED_PREFIX + pkg, "");
            if (current.equals(old)) return false;
            sp.edit().putString(K_ALERTED_PREFIX + pkg, current).apply();
            return true;
        } catch (Throwable tr) {
            Log.w(TAG, "记录提示状态失败: " + pkg, tr);
            return true;
        }
    }

    private static String versionTag(Context ctx, String pkg) {
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageInfo(pkg, 0);
            return pi.versionCode + "|" + pi.lastUpdateTime;
        } catch (Throwable ignored) {
            return "0|0";
        }
    }

    
    
    

    




    public static void showNotificationOnly(Context ctx, String title, String text) {
        try {
            ensureChannel(ctx);
            Intent intent = new Intent(ctx, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                piFlags |= PendingIntent.FLAG_IMMUTABLE;
            }
            PendingIntent pi = PendingIntent.getActivity(ctx, 7999, intent, piFlags);
            NotificationCompat.Builder b = new NotificationCompat.Builder(ctx, CHANNEL_ID)
                    .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                    .setContentTitle(title)
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .setTimeoutAfter(60000L);
            NotificationManagerCompat.from(ctx).notify(7999, b.build());
        } catch (Throwable tr) {
            Log.w(TAG, "发自动拦截通知失败", tr);
        }
    }

    private static void ensureChannel(Context ctx) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null || nm.getNotificationChannel(CHANNEL_ID) != null) return;
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID,
                    ctx.getString(R.string.virus_alert_channel_name),
                    NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription(ctx.getString(R.string.virus_alert_channel_desc));
            ch.setShowBadge(true);
            nm.createNotificationChannel(ch);
        } catch (Throwable tr) {
            Log.w(TAG, "创建通知渠道失败", tr);
        }
    }
}
