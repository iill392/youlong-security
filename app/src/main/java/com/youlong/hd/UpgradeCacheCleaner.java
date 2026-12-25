// 业务逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.util.Log;

import java.io.File;








public final class UpgradeCacheCleaner {

    private static final String TAG = "UpgradeCacheCleaner";
    private static final String PREFS = "shield_prefs";
    private static final String KEY_CLEANED_VERSION = "last_cache_cleaned_version";

    private static volatile boolean webViewClearPending = false;

    private UpgradeCacheCleaner() {
    }

    
    public static void maybeClean(Context c) {
        if (c == null) return;
        try {
            long ver = versionCode(c);
            SharedPreferences sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            if (sp.getLong(KEY_CLEANED_VERSION, -1L) == ver) return;
            webViewClearPending = true;
            try {
                RuntimeEventLog.log(c, "APP", "版本升级，开始清理旧缓存 ver=" + ver);
            } catch (Throwable ignored) {
            }
            Thread t = new Thread(() -> {
                int deleted = 0;
                java.io.RandomAccessFile lockFile = null;
                java.nio.channels.FileLock lock = null;
                try {
                    
                    lockFile = new java.io.RandomAccessFile(
                            new File(c.getFilesDir(), "upgrade_cache.lock"), "rw");
                    lock = lockFile.getChannel().tryLock();
                    if (lock == null) return;
                    if (sp.getLong(KEY_CLEANED_VERSION, -1L) == ver) return;
                    deleted += deleteChildren(c.getCacheDir());
                    deleted += deleteChildren(c.getExternalCacheDir());
                    try {
                        deleted += deleteChildren(c.getCodeCacheDir());
                    } catch (Throwable ignored) {
                    }
                    try {
                        File ext = c.getExternalFilesDir(null);
                        if (ext != null) deleted += deleteChildren(new File(ext, "cache"));
                    } catch (Throwable ignored) {
                    }
                    
                    sp.edit().putLong(KEY_CLEANED_VERSION, ver).apply();
                    try {
                        RuntimeEventLog.log(c, "APP",
                                "版本升级缓存清理完成 ver=" + ver + " deleted=" + deleted);
                    } catch (Throwable ignored) {
                    }
                } catch (Throwable tr) {
                    try {
                        RuntimeEventLog.log(c, "APP",
                                "版本升级缓存清理失败 ver=" + ver + " deleted=" + deleted
                                        + " err=" + tr);
                    } catch (Throwable ignored) {
                    }
                } finally {
                    try { if (lock != null) lock.release(); } catch (Throwable ignored) {}
                    try { if (lockFile != null) lockFile.close(); } catch (Throwable ignored) {}
                }
            }, "upgrade-cache-clean");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            Log.w(TAG, "升级缓存清理调度失败", t);
        }
    }

    
    public static boolean consumeWebViewClear() {
        boolean v = webViewClearPending;
        webViewClearPending = false;
        return v;
    }

    
    public static void clearNow(Context c) {
        if (c == null) return;
        webViewClearPending = true;
        new Thread(() -> cleanFiles(c), "manual-cache-clean").start();
    }

    private static void cleanFiles(Context c) {
        try {
            deleteChildren(c.getCacheDir());
            deleteChildren(c.getExternalCacheDir());
            try {
                deleteChildren(c.getCodeCacheDir());
            } catch (Throwable ignored) {
            }
            
            try {
                File ext = c.getExternalFilesDir(null);
                if (ext != null) deleteChildren(new File(ext, "cache"));
            } catch (Throwable ignored) {
            }
            Log.i(TAG, "旧版本缓存清理完成");
        } catch (Throwable t) {
            Log.w(TAG, "清理旧版本缓存失败", t);
        }
    }

    private static int deleteChildren(File dir) {
        if (dir == null || !dir.isDirectory()) return 0;
        File[] children = dir.listFiles();
        if (children == null) return 0;
        int n = 0;
        for (File f : children) {
            try {
                n += deleteRecursively(f);
            } catch (Throwable ignored) {
            }
        }
        return n;
    }

    private static int deleteRecursively(File f) {
        if (f == null || !f.exists()) return 0;
        int n = 0;
        if (f.isDirectory()) {
            File[] cs = f.listFiles();
            if (cs != null) for (File c : cs) n += deleteRecursively(c);
        }
        
        
        return f.delete() ? n + 1 : n;
    }

    private static long versionCode(Context c) {
        try {
            PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
            return android.os.Build.VERSION.SDK_INT >= 28
                    ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Throwable t) {
            return -1L;
        }
    }
}
