// 守护逻辑
package com.youlong.hd.noroot;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.os.Build;
import android.os.Environment;
import android.os.FileObserver;

import com.youlong.hd.RootProxy;
import com.youlong.hd.RuntimeEventLog;
import com.youlong.hd.PhoenixCommandGuardOverlay;
import com.youlong.hd.VirusAutoScanner;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;












public final class NoRootGuard {

    private static final String TAG = "NOROOT";
    private static final long SCAN_INTERVAL_MS = 30_000L;
    private static final int MAX_FILES_PER_SCAN = 20000;
    private static final int MAX_DEPTH = 12;
    private static final long NOTIFY_GAP_MS = 10_000L;
    private static final int MAX_SEEN = 200_000;

    private static final Object LOCK = new Object();
    private static volatile boolean running = false;
    private static Thread thread;
    private static volatile Context appCtx;

    private static final Map<String, String> SEEN = new HashMap<>();
    private static volatile long scanned = 0L;
    private static volatile long blocked = 0L;
    private static volatile String lastPath = "";
    private static volatile long lastTs = 0L;
    private static volatile String lastNote = "";

    private static long lastNotifyAt = 0L;
    private static final List<FileObserver> OBSERVERS = new ArrayList<>();

    private NoRootGuard() {
    }

    
    
    

    public static boolean hasAllFiles(Context c) {
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return Environment.isExternalStorageManager();
            } catch (Throwable t) {
                return false;
            }
        }
        return true;
    }

    
    public static boolean modeAllowed(Context c) {
        try {
            return RootProxy.isFakeMode(c);
        } catch (Throwable t) {
            return false;
        }
    }

    
    private static boolean shouldRun(Context c) {
        try {
            
            if (!RootProxy.isFakeMode(c)) return false;
            if (RootProxy.isPermanentActive(c)) return false;
            if (!NoRootPolicy.scanningEnabled(c)) return false;
            if (!hasAllFiles(c)) return false;
            return RootProxy.isEnabled(c) || NoRootPolicy.armed(c);
        } catch (Throwable t) {
            return false;
        }
    }

    
    public static void ensureRunning(Context c) {
        if (c == null) return;
        appCtx = c.getApplicationContext();
        if (!shouldRun(c)) {
            stop();
            return;
        }
        synchronized (LOCK) {
            if (running) return;
            running = true;
            thread = new Thread(new Runnable() {
                @Override
                public void run() {
                    loop();
                }
            }, "yl-noroot");
            thread.setDaemon(true);
            thread.start();
            startObservers();
        }
    }

    public static void stop() {
        synchronized (LOCK) {
            running = false;
            if (thread != null) {
                thread.interrupt();
                thread = null;
            }
            stopObservers();
        }
    }

    
    public static void stopAndRestore(Context c) {
        stop();
        try {
            int n = HeadGuard.revertAll(c);
            if (n > 0) log(c, "RESTORE_ALL", "已去头恢复 " + n + " 个脚本");
        } catch (Throwable ignored) {
        }
    }

    
    
    

    private static void loop() {
        int round = 0;
        while (running) {
            try {
                Context c = appCtx;
                if (c == null) {
                    sleep(1000);
                    continue;
                }
                if (!shouldRun(c)) {
                    break;
                }
                scanOnce(c);
                round++;
            } catch (Throwable t) {
                lastNote = "扫描异常：" + t;
            }
            sleep(round <= 2 ? 3000L : SCAN_INTERVAL_MS);
        }
        running = false;
    }

    private static void scanOnce(Context c) {
        File root = null;
        try {
            root = Environment.getExternalStorageDirectory();
        } catch (Throwable ignored) {
        }
        if (root == null || !root.isDirectory()) {
            lastNote = "共享存储不可读";
            return;
        }
        int[] budget = new int[]{MAX_FILES_PER_SCAN};
        long t0 = System.currentTimeMillis();
        walk(c, root, 0, budget);
        lastNote = "本轮扫描 " + (MAX_FILES_PER_SCAN - budget[0]) + " 个文件，用时 "
                + (System.currentTimeMillis() - t0) + "ms";
        if (SEEN.size() > MAX_SEEN) SEEN.clear();
    }

    
    public static java.util.List<String> customPaths(Context c) {
        java.util.List<String> out = new java.util.ArrayList<>();
        try {
            String raw = c.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getString("no_root_custom_paths", "");
            if (raw == null || raw.isEmpty()) return out;
            for (String line : raw.split("\\r?\\n")) {
                String p = line == null ? "" : line.trim();
                if (p.startsWith("/storage/") || p.startsWith("/sdcard")) {
                    if (!out.contains(p)) out.add(p);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static void walk(Context c, File dir, int depth, int[] budget) {
        if (!running || budget[0] <= 0) return;
        if (dir == null || depth > MAX_DEPTH) return;
        File[] fs;
        try {
            fs = dir.listFiles();
        } catch (Throwable t) {
            return;
        }
        if (fs == null) return;
        for (File f : fs) {
            if (!running || budget[0] <= 0) return;
            String name;
            try {
                name = f.getName();
            } catch (Throwable t) {
                continue;
            }
            if (name == null || name.isEmpty() || name.startsWith(".")) continue;
            boolean isDir;
            try {
                isDir = f.isDirectory();
            } catch (Throwable t) {
                continue;
            }
            if (isDir) {
                if (isSkippedDir(c, f)) continue;
                walk(c, f, depth + 1, budget);
            } else {
                budget[0]--;
                try {
                    visit(c, f);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static String ownerPackageOfPath(String p) {
        if (p == null) return null;
        for (String marker : new String[]{"/Android/data/", "/Android/media/", "/Android/obb/"}) {
            int i = p.indexOf(marker);
            if (i < 0) continue;
            String rest = p.substring(i + marker.length());
            int slash = rest.indexOf('/');
            String pkg = slash >= 0 ? rest.substring(0, slash) : rest;
            if (pkg.matches("^[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+$")) return pkg;
        }
        return null;
    }

    private static boolean isSkippedDir(Context c, File d) {
        String p = d.getAbsolutePath();
        if (p == null) return true;
        if (p.contains("/Android/data/com.youlong.hd")) return true;
        if (p.contains("/Android/media/com.youlong.hd")) return true;
        String owner = ownerPackageOfPath(p);
        if (owner != null && VirusAutoScanner.isWhitelisted(c, owner)) return true;
        if (p.endsWith("/lost+found")) return true;
        return false;
    }

    private static void visit(Context c, File f) {
        long len;
        long mtime;
        try {
            len = f.length();
            mtime = f.lastModified();
        } catch (Throwable t) {
            return;
        }
        if (len <= 2 || len > ScriptSniffer.MAX_BYTES) return;
        scanned++;
        String path = f.getAbsolutePath();
        String sig = len + ":" + mtime;
        if (sig.equals(SEEN.get(path))) return;
        if (HeadGuard.isGuarded(f)) {
            SEEN.put(path, sig);
            return;
        }
        ScriptSniffer.Verdict v = ScriptSniffer.sniff(f);
        SEEN.put(path, sig);
        if (v.kind == ScriptSniffer.BLOCK) {
            handleBlock(c, f, v);
        } else if (v.kind == ScriptSniffer.SUSPECT) {
            notifyOne(c, "发现可疑脚本（未改动文件）", path);
        }
    }

    private static void handleBlock(Context c, File f, ScriptSniffer.Verdict v) {
        String path = f.getAbsolutePath();
        if (!NoRootPolicy.blockEnabled(c)) {
            notifyOne(c, "发现危险脚本（仅告警，未改动文件）", path);
            log(c, "ALERT", path + " rule=" + v.reason);
            return;
        }
        byte[] raw = HeadGuard.readAll(f, HeadGuard.MAX_APPLY);
        if (raw == null) {
            notifyOne(c, "发现危险脚本（文件过大，未处理）", path);
            log(c, "SKIP_LARGE", path + " len=" + f.length());
            return;
        }
        String sha = HeadGuard.sha256(raw);
        if (NoRootPolicy.isAllowed(c, sha, raw.length)) return;
        
        
        
        if (!v.lethal) {
            boolean allow = false;
            try {
                allow = "ALLOW".equals(PhoenixCommandGuardOverlay.decide(
                        c, "脚本：" + path + "\n命中规则：" + v.reason, true, null));
            } catch (Throwable ignored) {
            }
            if (allow) {
                log(c, "ALLOW_SCRIPT", path + " rule=" + v.reason);
                return;
            }
        }
        if (HeadGuard.apply(c, f, raw, sha, v.reason)) {
            blocked++;
            lastPath = path;
            lastTs = System.currentTimeMillis() / 1000L;
            notifyOne(c, "已阻止危险脚本执行", path);
            
            try {
                if (v.lethal) {
                    PhoenixCommandGuardOverlay.notifyBlocked(c, path,
                            "检测到毁灭级危险脚本（删除系统/用户数据/分区），已阻止执行");
                }
            } catch (Throwable ignored) {}
            log(c, "BLOCK", path + " rule=" + v.reason + " risk=" + v.risk);
        } else {
            notifyOne(c, "检测到危险脚本（写入失败）", path);
            log(c, "BLOCK_FAIL", path);
        }
    }

    
    
    

    private static void startObservers() {
        synchronized (OBSERVERS) {
            if (!OBSERVERS.isEmpty()) return;
            List<File> dirs = new ArrayList<>();
            Context c = appCtx;
            try {
                File root = Environment.getExternalStorageDirectory();
                if (root != null) {
                    dirs.add(root);
                    File[] fs = root.listFiles();
                    if (fs != null) {
                        int n = 0;
                        for (File f : fs) {
                            if (n >= 48) break;
                            if (f.isDirectory() && !f.getName().startsWith(".")
                                    && !isSkippedDir(c, f)) {
                                dirs.add(f);
                                n++;
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (dirs.isEmpty()) return;
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    FileObserver ob = new FileObserver(dirs,
                            FileObserver.CREATE | FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO) {
                        @Override
                        public void onEvent(int event, String path) {
                            if (path == null) return;
                            scheduleScan();
                        }
                    };
                    ob.startWatching();
                    OBSERVERS.add(ob);
                } else {
                    int n = 0;
                    for (File d : dirs) {
                        if (n >= 24) break;
                        try {
                            FileObserver ob = new FileObserver(d.getAbsolutePath(),
                                    FileObserver.CREATE | FileObserver.CLOSE_WRITE
                                            | FileObserver.MOVED_TO) {
                                @Override
                                public void onEvent(int event, String path) {
                                    if (path == null) return;
                                    scheduleScan();
                                }
                            };
                            ob.startWatching();
                            OBSERVERS.add(ob);
                            n++;
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
    }

    private static volatile long lastScheduleAt = 0L;

    private static void scheduleScan() {
        long now = System.currentTimeMillis();
        if (now - lastScheduleAt < 1500L) return;
        lastScheduleAt = now;
        try {
            if (thread != null) thread.interrupt();
        } catch (Throwable ignored) {
        }
    }

    private static void stopObservers() {
        synchronized (OBSERVERS) {
            for (FileObserver ob : OBSERVERS) {
                try {
                    ob.stopWatching();
                } catch (Throwable ignored) {
                }
            }
            OBSERVERS.clear();
        }
    }

    
    
    

    private static void notifyOne(Context c, String title, String path) {
        long now = System.currentTimeMillis();
        if (now - lastNotifyAt < NOTIFY_GAP_MS) return;
        lastNotifyAt = now;
        try {
            NotificationManager nm = (NotificationManager)
                    c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String ch = "noroot_guard";
            if (Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new NotificationChannel(ch,
                        "无 root 脚本防护", NotificationManager.IMPORTANCE_DEFAULT));
            }
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, ch) : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle(title)
                    .setContentText(path)
                    .setAutoCancel(true);
            nm.notify(8801, b.build());
        } catch (Throwable ignored) {
        }
    }

    private static void log(Context c, String what, String detail) {
        try {
            RuntimeEventLog.log(c, TAG, what + " " + detail);
        } catch (Throwable ignored) {
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            try {
                Thread.sleep(200);
            } catch (InterruptedException ignored2) {
            }
        }
    }

    
    
    

    public static String stateJson(Context c) {
        JSONObject o = new JSONObject();
        try {
            o.put("tier", NoRootPolicy.tier(c));
            o.put("running", running);
            o.put("scanned", scanned);
            o.put("blocked", blocked);
            o.put("guarded", HeadGuard.list(c).size());
            o.put("lastPath", lastPath == null ? "" : lastPath);
            o.put("lastTs", lastTs);
            o.put("note", lastNote == null ? "" : lastNote);
            o.put("hasAllFiles", hasAllFiles(c));
            o.put("modeAllowed", modeAllowed(c));
        } catch (Throwable ignored) {
        }
        return o.toString();
    }

    public static String listJson(Context c) {
        JSONArray arr = new JSONArray();
        try {
            for (JSONObject e : HeadGuard.list(c)) {
                JSONObject o = new JSONObject();
                o.put("path", e.optString("path"));
                o.put("rule", e.optString("rule"));
                o.put("ts", e.optLong("ts"));
                arr.put(o);
            }
        } catch (Throwable ignored) {
        }
        return arr.toString();
    }

    public static boolean restore(Context c, String path) {
        if (c == null || path == null || path.isEmpty()) return false;
        try {
            File f = new File(path);
            JSONObject e = HeadGuard.lookup(c, path);
            if (e != null) {
                
                NoRootPolicy.allow(c, e.optString("sha_before"), e.optLong("size_before", 0));
            }
            boolean ok = HeadGuard.revert(c, f);
            if (ok) log(c, "RESTORE", path);
            return ok;
        } catch (Throwable t) {
            return false;
        }
    }

    public static int restoreAll(Context c) {
        int n = 0;
        try {
            
            
            for (JSONObject e : HeadGuard.list(c)) {
                if (restore(c, e.optString("path"))) n++;
            }
        } catch (Throwable ignored) {
        }
        if (n > 0) log(c, "RESTORE_ALL", "已去头恢复 " + n + " 个脚本");
        return n;
    }
}
