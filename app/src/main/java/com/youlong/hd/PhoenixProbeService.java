// 守护逻辑
package com.youlong.hd;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileWriter;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;

import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

import roro.stellar.manager.adb.AdbKey;
import roro.stellar.manager.adb.AdbPairingClient;
import roro.stellar.manager.adb.AdbPairingServer;
import roro.stellar.manager.adb.PreferenceAdbKeyStore;







public class PhoenixProbeService extends Service {

    private static final String TAG = "PhoenixProbe";

    







    private static final boolean SHIZUKU_TAKEOVER = false;

    private static final String CHANNEL = "phoenix_probe";
    private static final int NOTIFY_ID = 0x5031;
    private static final String PAIRING_CHANNEL = "phoenix_pairing_code";
    private static final int PAIRING_NOTIFY_ID = 0x5032;
    private static final String PAIR_TYPE = "_adb-tls-pairing._tcp";
    private static final String CONNECT_TYPE = "_adb-tls-connect._tcp";
    
    
    
    
    private static final String NAME_PREFIX = "adb-";
    private static final String NAME_SUFFIX_PAIR = "-adbguard-pairing";
    private static final String NAME_SUFFIX_CONNECT = "-adbguard";

    
    private String deviceTag() {
        if (deviceTag != null) return deviceTag;
        String tag = "0000";
        try {
            String s = android.provider.Settings.Secure.getString(
                    getContentResolver(), android.provider.Settings.Secure.ANDROID_ID);
            if (s != null && s.length() >= 8) tag = s.substring(0, 8).toLowerCase(Locale.US);
        } catch (Throwable ignored) {}
        deviceTag = tag;
        return tag;
    }

    private volatile String deviceTag;

    private String ourPairName() {
        return NAME_PREFIX + deviceTag() + NAME_SUFFIX_PAIR;
    }

    private String ourConnectName() {
        return NAME_PREFIX + deviceTag() + NAME_SUFFIX_CONNECT;
    }

    
    
    
    
    


    private NsdManager nsdManager;
    private ServerSocket pairingServer;
    private ServerSocket connectServer;
    private volatile boolean running = false;
    
    private static final long LOCKER_SWEEP_INTERVAL_MS = 5000L;
    private static final long LOCKER_ALERT_INTERVAL_MS = 10000L;
    
    private volatile boolean userStopped = false;
    
    private static final String UI_STOP_TOKEN = roro.stellar.manager.UiStopToken.get();
    public static android.content.Intent newUiStopIntent(Context context) {
        return new android.content.Intent()
                .setClassName(context.getPackageName(), "com.youlong.hd.PhoenixProbeService")
                .setAction("com.youlong.hd.STOP_PROBE")
                .putExtra("ui_stop_token", UI_STOP_TOKEN);
    }
    
    private volatile java.io.File probeHeartbeatFile;
    private volatile boolean heartbeatRunning = false;
    
    private boolean officialStellarInstalled = false;
    private final android.os.Handler a11yKeepHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable a11yKeepRunnable = new Runnable() {
        @Override public void run() {
            try { A11yKeepAlive.ensure(PhoenixProbeService.this); } catch (Throwable ignored) {}
            a11yKeepHandler.postDelayed(this, 10_000L);
        }
    };
    private volatile String realPairHost;
    private volatile int realPairPort = -1;
    private volatile String realConnectHost;
    private volatile int realConnectPort = -1;
    private File logFile;
    private View keepAliveOverlay;
    private WindowManager keepAliveWm;
    private SSLServerSocket pairingSslServer;
    private volatile String pairingCode = "";
    
    private static volatile String sFakePairingCode = "";
    private static volatile int sFakePairingPort = 0;

    public static String getFakePairingCode() { return sFakePairingCode; }
    public static int getFakePairingPort() { return sFakePairingPort; }
    
    private volatile AdbKey pairingAdbKey;

    
    public static final String ACTION_LOCKER_HIJACK = "com.youlong.hd.LOCKER_HIJACK";
    private static volatile boolean sLockerHijackActive = false;
    private static volatile long sLockerHijackUntil = 0L;
    private static volatile long sLockerForegroundUntil = 0L;
    private static volatile String sLockerTargetPkg = "";
    private static volatile String sLockerPairingCode = "";
    private static volatile Context sLockerCtx;
    private SSLServerSocket lockerPairingServer;
    private volatile String lockerTargetPkg = "";
    private volatile boolean lockerMdnsRegistered = false;

    
    public static final String ACTION_UNIVERSAL_PAIRING = "com.youlong.hd.UNIVERSAL_PAIRING";
    private static volatile boolean sUniversalPairingArmed = false;
    private static volatile String sUniversalPairingCode = "";
    private static volatile Context sUniversalCtx;
    private static volatile PhoenixProbeService sInstance;
    private SSLServerSocket universalPairingServer;
    private volatile int universalPairingPort = -1;
    private volatile String universalPairName = "";

    public static boolean isUniversalPairingArmed() {
        return sUniversalPairingArmed;
    }

    
    public static void setUniversalPairingCode(String code) {
        if (code == null) return;
        String c = code.trim();
        if (!c.matches("\\d{6}")) return;
        sUniversalPairingCode = c;
        PhoenixProbeService svc = sInstance;
        if (svc != null && sUniversalPairingArmed) {
            
            try { svc.startUniversalPairingServer(); } catch (Throwable ignored) {}
        }
    }

    
    public static String getLockerTargetPkg() { return sLockerTargetPkg; }

    
    public static void noteLockerForeground() {
        sLockerForegroundUntil = System.currentTimeMillis() + 120_000L;
        if (!isLockerHijackActive()) return;
        Context ctx = sLockerCtx;
        if (ctx != null) {
            try {
                ctx.startService(new Intent(ctx, PhoenixProbeService.class)
                        .setAction(ACTION_LOCKER_HIJACK));
            } catch (Throwable ignored) {
            }
        }
    }
    private final java.util.List<ServerSocket> lockerServers = new java.util.ArrayList<>();

    public static boolean isLockerHijackActive() {
        if (sLockerHijackActive && sLockerHijackUntil > 0
                && System.currentTimeMillis() > sLockerHijackUntil) {
            sLockerHijackActive = false;
        }
        return sLockerHijackActive;
    }

    
    public static void setLockerPairingCode(String code) {
        if (code == null) return;
        String c = code.trim();
        if (!c.matches("\\d{6}")) return;
        sLockerPairingCode = c;
        
        Context ctx = sLockerCtx;
        if (ctx != null && isLockerHijackActive()) {
            try {
                ctx.startService(new Intent(ctx, PhoenixProbeService.class)
                        .setAction(ACTION_LOCKER_HIJACK));
            } catch (Throwable ignored) {
            }
        }
    }

    
    public static void activateLockerHijack(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return;
        sLockerCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        sLockerTargetPkg = pkg;
        sLockerHijackActive = true;
        sLockerHijackUntil = System.currentTimeMillis() + 5L * 60L * 1000L;
        try {
            Intent i = new Intent(ctx, PhoenixProbeService.class)
                    .setAction(ACTION_LOCKER_HIJACK)
                    .putExtra("pkg", pkg);
            ctx.startService(i);
        } catch (Throwable ignored) {
        }
    }

    




    private volatile boolean pairingSelfTestDone = false;
    private volatile boolean pairingCodeHintShown = false;
    private ServerSocket guardBridgeServer;
    private volatile String guardBridgeToken = "";
    private final java.util.List<ServerSocket> fixedAdbServers = new java.util.ArrayList<>();
    private final java.util.Map<Integer, ServerSocket> fixedPortServers = new java.util.HashMap<>();
    private final java.util.Set<Integer> boundFixedPorts =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());
    private volatile java.util.Set<Integer> lastRemotePorts = new java.util.HashSet<>();
    private volatile int adbFallbackPort = -1;
    private volatile boolean adb9242KeeperStarted = false;
    private PrivateAdbScanner privateAdbScanner;
    private ShizukuProcessWatcher shizukuProcessWatcher;
    private MdnsSuppressor mdnsSuppressor;
    private volatile String realConnectName;
    private volatile String realConnectHostName;
    private volatile String realPairName;
    private volatile String realPairHostName;
    private volatile int fakeConnectPort = -1;

    @Override
    public void onCreate() {
        super.onCreate();
        
        
        try {
            final Context hookCtx = getApplicationContext();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        ShizukuServerStarter.ensureHook(hookCtx);
                    } catch (Throwable ignored) {
                    }
                }
            }).start();
        } catch (Throwable ignored) {
        }
        
        try {
            RootProxy.startBroker(this);
        } catch (Throwable tr) {
            log("root 反代理服务启动异常: " + tr);
        }
        
        
        
        
        
        try { stopForeground(true); } catch (Throwable ignored) {}
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(NOTIFY_ID);
                nm.cancel(PAIRING_NOTIFY_ID);
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.deleteNotificationChannel(CHANNEL);
                    nm.deleteNotificationChannel(PAIRING_CHANNEL);
                }
            }
        } catch (Throwable ignored) {}
        
        
        a11yKeepHandler.removeCallbacks(a11yKeepRunnable);
        a11yKeepHandler.postDelayed(a11yKeepRunnable, 3000L);
        
        if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
            Log.i(TAG, "Stellar 未就绪，ADB 代理不启动");
            stopSelf();
            return;
        }
        
        try {
            StellarUtils.runCommand("appops set " + getPackageName()
                    + " SYSTEM_ALERT_WINDOW allow >/dev/null 2>&1", 2000);
        } catch (Throwable ignored) {}
        File dir = getExternalFilesDir(null);
        if (dir != null) logFile = new File(dir, "phoenix_probe.log");
        nsdManager = (NsdManager) getSystemService(Context.NSD_SERVICE);
        running = true;
        sInstance = this;
        sUniversalCtx = getApplicationContext();
        sUniversalPairingArmed = true;
        try { VirusAutoScanner.rearmLockerHijack(this); } catch (Throwable ignored) {}
        log("锁机循环启动: 强停每5秒，告警每10秒");
        new Thread(() -> {
            long next = android.os.SystemClock.elapsedRealtime();
            while (running) {
                try { VirusAutoScanner.sweepMatchedLockers(PhoenixProbeService.this); } catch (Throwable ignored) {}
                long now = android.os.SystemClock.elapsedRealtime();
                next += LOCKER_SWEEP_INTERVAL_MS;
                long delay = next - now;
                if (delay < 1L) {
                    next = now + LOCKER_SWEEP_INTERVAL_MS;
                    delay = LOCKER_SWEEP_INTERVAL_MS;
                }
                try { Thread.sleep(delay); } catch (InterruptedException e) { break; }
            }
        }, "yl-locker-sweep").start();
        new Thread(() -> {
            long next = android.os.SystemClock.elapsedRealtime();
            while (running) {
                try { VirusAutoScanner.showPeriodicLockerAlert(PhoenixProbeService.this); } catch (Throwable ignored) {}
                long now = android.os.SystemClock.elapsedRealtime();
                next += LOCKER_ALERT_INTERVAL_MS;
                long delay = next - now;
                if (delay < 1L) {
                    next = now + LOCKER_ALERT_INTERVAL_MS;
                    delay = LOCKER_ALERT_INTERVAL_MS;
                }
                try { Thread.sleep(delay); } catch (InterruptedException e) { break; }
            }
        }, "yl-locker-alert").start();
        
        
        startProbeHeartbeat();
        
        
        startShizukuKeeper();
        
        
        
        officialStellarInstalled = false;
        
        
        
        if (!officialStellarInstalled) {
            if (mdnsOverrideOn()) {
                try {
                    mdnsSuppressor = new MdnsSuppressor(this);
                    mdnsSuppressor.start();
                    updateSuppressorTarget();
                    log("mDNS 抑制已启动（mdns_override 实验开关）");
                } catch (Throwable tr) {
                    log("mDNS 抑制启动失败: " + tr);
                }
            } else {
                
                
                
                log("mDNS 抑制默认关闭（保留 NsdManager 注册的 fake 端点）");
            }
        }
        
        
        
        
        
        if (!officialStellarInstalled) {
            try {
                startFakePairingServer();
                startUniversalPairingServer();
            } catch (Throwable tr) {
                log("启用假配对服务失败: " + tr);
            }
        }
        
        try {
            StellarUtils.runCommand(
                    "cmd deviceidle whitelist +" + getPackageName() + " >/dev/null 2>&1; "
                            + "am set-standby-bucket " + getPackageName() + " active >/dev/null 2>&1",
                    3000);
        } catch (Throwable ignored) {}
        
        PhoenixProxyController.startShellWatchdog(this);
        startGuardBridgeServer();
        startFakeBinderBridge();
        discoverReal(PAIR_TYPE, true);
        discoverReal(CONNECT_TYPE, false);
        
        
        
        
        
        if (!officialStellarInstalled) {
            startListener("connect", CONNECT_TYPE, false);
        }
        lastRemotePorts = portSet(AdbPortDb.getPorts(this));
        startFixedAdbPorts();
        startRemotePortRefreshLoop();
        try {
            privateAdbScanner = new PrivateAdbScanner(this);
            privateAdbScanner.start();
        } catch (Throwable ignored) {}
        
        
        
        try {
            shizukuProcessWatcher = new ShizukuProcessWatcher(this);
            shizukuProcessWatcher.start();
        } catch (Throwable ignored) {}
        log("PHOENIX 调试代理服务已启动（配对反代系统，ADB 命令走我们）");
    }

    private boolean detectOfficialStellarInstalled() {
        try {
            getPackageManager().getPackageInfo("roro.stellar.manager", 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    
    private void addKeepAliveOverlay() {
        try {
            if (keepAliveOverlay != null) return;
            if (!Settings.canDrawOverlays(this)) return;
            keepAliveWm = (WindowManager) getSystemService(WINDOW_SERVICE);
            if (keepAliveWm == null) return;
            View v = new View(this);
            v.setBackgroundColor(Color.TRANSPARENT);
            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    2, 2,
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_SYSTEM_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.START;
            keepAliveWm.addView(v, lp);
            keepAliveOverlay = v;
        } catch (Throwable ignored) {}
    }

    private void removeKeepAliveOverlay() {
        try {
            if (keepAliveWm != null && keepAliveOverlay != null) {
                keepAliveWm.removeViewImmediate(keepAliveOverlay);
            }
        } catch (Throwable ignored) {}
        keepAliveOverlay = null;
        keepAliveWm = null;
    }

    







    







    private void startHookNoticePoller() {
        new Thread(() -> {
            final String dir = "/data/local/tmp/stellar_guard";
            long lastJanitor = 0L;
            while (running) {
                try {
                    
                    
                    
                    String out = StellarUtils.runCommand(
                            "date +%s > " + dir + "/guard_heartbeat; "
                                    + "ls " + dir + "/notice_req_*.json 2>/dev/null", 2000);
                    
                    
                    
                    long nowMs = System.currentTimeMillis();
                    if (nowMs - lastJanitor > 600_000L) {
                        lastJanitor = nowMs;
                        StellarUtils.runCommand("find " + dir
                                + " -maxdepth 1 \\( -name '*.resp' -o -name '*.shown' \\) -mmin +60 -delete",
                                3000);
                    }
                    relayHookResponses();
                    if (out != null && !out.startsWith("ERROR")) {
                        for (String line : out.split("\n")) {
                            String path = line.trim();
                            if (!path.isEmpty()) handleHookNotice(path, dir);
                        }
                    }
                } catch (Throwable tr) {
                    Log.w(TAG, "hook 告示轮询异常", tr);
                }
                try { Thread.sleep(1000L); } catch (InterruptedException e) { break; }
            }
        }, "phoenix-hook-notice").start();
    }

    








    private static final String PREFS_ALWAYS = "shizuku_always_allow";
    private static final long ASK_DEDUPE_MS = 30_000L;

    private final java.util.Map<String, long[]> recentAsk =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static String askKey(int uid, String verb) {
        return uid + "|" + verb;
    }

    
    private int recallAsk(int uid, String verb) {
        if (uid < 0 || verb == null || verb.isEmpty()) return -1;
        long[] v = recentAsk.get(askKey(uid, verb));
        if (v == null) return -1;
        if (System.currentTimeMillis() - v[1] > ASK_DEDUPE_MS) return -1;
        return v[0] == 1 ? 1 : 0;
    }

    private void rememberAsk(int uid, String verb, boolean allow) {
        if (uid < 0 || verb == null || verb.isEmpty()) return;
        recentAsk.put(askKey(uid, verb), new long[]{allow ? 1 : 0, System.currentTimeMillis()});
    }

    
    private static final class PendingResp {
        final String path;
        final int uid;
        final String verb;
        final String pkg;
        
        final long at;
        PendingResp(String path, int uid, String verb, String pkg) {
            this.path = path;
            this.uid = uid;
            this.verb = verb;
            this.pkg = pkg;
            this.at = System.currentTimeMillis();
        }
    }

    private final java.util.Map<String, PendingResp> pendingHookResp =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());

    
    private void writeHookResp(String id, String text) {
        StellarUtils.runCommand("printf '%s' '" + text + "' > /data/local/tmp/stellar_guard/notice_resp_"
                + id + ".json", 3000);
    }
    
    private void relayHookResponses() {
        try {
            relayHookResponses0();
        } catch (Throwable tr) {
            
            RuntimeEventLog.log(this, "HOOK", "回执转交异常: " + tr);
        }
    }

    private void relayHookResponses0() {
        java.util.Set<String> ids = new java.util.LinkedHashSet<>();
        synchronized (pendingHookResp) {
            ids.addAll(pendingHookResp.keySet());
        }
        
        
        
        
        final java.io.File appDir = getExternalFilesDir(null);
        if (appDir != null) {
            String[] names = appDir.list();
            if (names != null) {
                for (String n : names) {
                    if (n.startsWith("hook_resp_") && n.endsWith(".txt")) {
                        ids.add(n.substring("hook_resp_".length(), n.length() - 4));
                    }
                }
            } else {
                RuntimeEventLog.log(this, "HOOK", "回执目录无法列出");
            }
        } else {
            RuntimeEventLog.log(this, "HOOK", "回执目录为空");
        }
        
        
        
        
        for (String id : ids) {
            final java.io.File respFile = appDir == null ? null
                    : new java.io.File(appDir, "hook_resp_" + id + ".txt");
            int uid;
            String verb;
            String pkg;
            PendingResp mem = pendingHookResp.get(id);
            if (mem != null && System.currentTimeMillis() - mem.at > 60_000L
                    && readSmallFile(respFile) == null) {
                pendingHookResp.remove(id);
                try {
                    getSharedPreferences(PREFS_ALWAYS, MODE_PRIVATE).edit()
                            .remove("hook_pending_" + id).apply();
                } catch (Throwable ignored) {}
                RuntimeEventLog.log(this, "HOOK", "丢弃超时未回执 id=" + id);
                continue;
            }
            if (mem != null) {
                uid = mem.uid;
                verb = mem.verb;
                pkg = mem.pkg;
            } else {
                
                String meta = null;
                try {
                    meta = getSharedPreferences(PREFS_ALWAYS, MODE_PRIVATE)
                            .getString("hook_pending_" + id, null);
                } catch (Throwable ignored) {}
                if (meta == null) {
                    if (respFile != null) respFile.delete();
                    continue;
                }
                String[] parts = meta.split("\u001f", 3);
                uid = parts.length > 0 ? parseIntSafe(parts[0]) : -1;
                verb = parts.length > 1 ? parts[1] : "";
                pkg = parts.length > 2 ? parts[2] : "";
            }
            String text = readSmallFile(respFile);
            if (text == null || text.isEmpty()) continue;
            text = text.trim();
            
            
            
            if (!text.startsWith("ALLOW") && !text.startsWith("DENY")
                    && !text.startsWith("ALWAYS")) continue;
            boolean always = text.startsWith("ALWAYS");
            boolean allow = text.startsWith("ALLOW") || always;
            
            rememberAsk(uid, verb, allow);
            if (always && pkg != null && !pkg.isEmpty()) {
                try {
                    getSharedPreferences(PREFS_ALWAYS, MODE_PRIVATE).edit()
                            .putBoolean(pkg + "|" + verb, true).apply();
                    RuntimeEventLog.log(this, "HOOK", "始终允许: " + pkg + " / " + verb);
                } catch (Throwable ignored) {}
            }
            writeHookResp(id, text);
            RuntimeEventLog.log(this, "HOOK", "回执已转交: " + text + " id=" + id);
            if (respFile != null) respFile.delete();
            try {
                getSharedPreferences(PREFS_ALWAYS, MODE_PRIVATE).edit()
                        .remove("hook_pending_" + id).apply();
            } catch (Throwable ignored) {}
            pendingHookResp.remove(id);
        }
    }

    
    private static String readSmallFile(java.io.File f) {
        if (f == null || !f.isFile()) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] buf = new byte[64];
            int n = in.read(buf);
            return n > 0 ? new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int parseIntSafe(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable ignored) {
            return -1;
        }
    }

    
    private void handleHookNotice(String path, String dir) {
        try {
            String json = StellarUtils.runCommand("cat '" + path + "' 2>/dev/null", 3000);
            
            StellarUtils.runCommand("rm -f '" + path
                    + "'; ls -t " + dir + "/notice_req_*.json 2>/dev/null | tail -n +51 | xargs -r rm -f", 2000);
            if (json == null || json.startsWith("ERROR")) return;

            String id = extractJson(json, "id");
            String argv = extractJson(json, "argv");
            String decision = extractJson(json, "decision");
            String uidStr = extractJson(json, "uid");
            String riskLevel = extractJson(json, "riskLevel");
            if (riskLevel == null || riskLevel.isEmpty()) riskLevel = "medium";
            
            String who = "";
            try {
                if (uidStr != null && !uidStr.isEmpty() && !"-1".equals(uidStr)) {
                    String resolved = resolveUidPackage(Integer.parseInt(uidStr));
                    if (resolved != null) who = resolved;
                }
            } catch (Throwable ignored) {}
            if (id == null || argv == null || argv.isEmpty()) return;

            
            
            
            try {
                long reqAt = Long.parseLong(id) >> 20;
                if (System.currentTimeMillis() - reqAt > 25_000L) return;
            } catch (Throwable ignored) {}

            
            String verb = extractJson(json, "verb");
            if (verb == null || verb.isEmpty()) {
                String[] parts = argv.trim().split("\\s+");
                verb = parts.length > 1 ? parts[0] + " " + parts[1] : parts[0];
            }
            int uid = -1;
            try {
                if (uidStr != null && !uidStr.isEmpty()) uid = Integer.parseInt(uidStr);
            } catch (Throwable ignored) {}

            
            boolean alwaysAllowed = false;
            if (who != null && !who.isEmpty()) {
                try {
                    alwaysAllowed = getSharedPreferences(PREFS_ALWAYS, MODE_PRIVATE)
                            .getBoolean(who + "|" + verb, false);
                } catch (Throwable ignored) {}
            }
            if (alwaysAllowed) {
                rememberAsk(uid, verb, true);
                writeHookResp(id, "ALWAYS_ALLOW");
                RuntimeEventLog.log(this, "HOOK", "始终允许命中，直接放行: " + who + " / " + verb);
                return;
            }
            
            int cached = recallAsk(uid, verb);
            if (cached == 1) {
                writeHookResp(id, "ALLOW");
                return;
            }
            if (cached == 0) {
                writeHookResp(id, "DENY");
                return;
            }

            
            boolean blocking = "DENY_SELF_PROTECT".equals(decision)
                    || "DENY_USER_SERVICE".equals(decision);

            String b64 = android.util.Base64.encodeToString(
                    argv.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    android.util.Base64.NO_WRAP);
            
            
            String appDir = getExternalFilesDir(null) != null
                    ? getExternalFilesDir(null).getAbsolutePath() : "/data/data/" + getPackageName() + "/files";
            String appResp = appDir + "/hook_resp_" + id + ".txt";
            String cmd = "am start -f 0x34000000 -n com.youlong.hd"
                    + "/roro.stellar.manager.authorization.CommandGuardActivity"
                    + " --el id " + id
                    + " --es kind " + (blocking ? "block" : "confirm")
                    + " --es command_b64 " + b64
                    + " --es packageName '" + who.replace("'", "") + "'"
                    + " --es riskLevel " + riskLevel
                    + " --es reason '" + (blocking ? "已被我们强行阻止。" : "Shizuku 危险命令")
                    + "'"
                    + (blocking ? "" : " --es phoenix_reply_path '" + appResp + "'");
            
            
            if (!blocking) {
                try {
                    getSharedPreferences(PREFS_ALWAYS, MODE_PRIVATE).edit()
                            .putString("hook_pending_" + id,
                                    uid + "\u001f" + verb + "\u001f" + who).apply();
                } catch (Throwable ignored) {}
                pendingHookResp.put(id, new PendingResp(appResp, uid, verb, who));
                RuntimeEventLog.log(this, "HOOK", "询问已登记 id=" + id + " pkg=" + who + " verb=" + verb);
            }
            StellarUtils.runCommand(cmd, 6000);
        } catch (Throwable tr) {
            Log.w(TAG, "处理 hook 告示异常", tr);
        }
    }

    


    private static String extractJson(String json, String key) {
        String k = "\"" + key + "\":\"";
        int i = json.indexOf(k);
        if (i < 0) return null;
        StringBuilder sb = new StringBuilder();
        for (int p = i + k.length(); p < json.length(); p++) {
            char c = json.charAt(p);
            if (c == '"') return sb.toString();
            if (c == '\\' && p + 1 < json.length()) {
                char n = json.charAt(++p);
                if (n == 'n') sb.append('\n');
                else if (n == 't') sb.append('\t');
                else sb.append(n);
            } else {
                sb.append(c);
            }
        }
        return null;
    }

    private void startShizukuKeeper() {
        log("Shizuku 守护线程启动");
        startHookNoticePoller();
        new Thread(() -> {
            long backoff = 5000L;
            boolean lastOk = true;
            while (running) {
                try {
                    if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                        
                        boolean shizukuOk = ShizukuServerStarter.enforceHookOnRunningServer(this);
                        boolean stellarOk = ShizukuServerStarter
                                .enforceHookOnRunningStellarServer(this);
                        lastOk = shizukuOk && stellarOk;
                        if (lastOk) backoff = 5000L;
                        else backoff = Math.min(backoff * 4L, 300_000L);
                    }
                } catch (Throwable tr) {
                    Log.w(TAG, "Shizuku 守护异常", tr);
                }
                try {
                    Thread.sleep(lastOk ? 10_000L : backoff);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "phoenix-shizuku-keeper").start();
    }

    private void startGuardBridgeServer() {
        try {
            final ServerSocket server = new ServerSocket(
                    0, 50, InetAddress.getByName("127.0.0.1"));
            guardBridgeServer = server;
            File portFile = new File(getExternalFilesDir(null), "youlong_guard.port");
            guardBridgeToken = java.util.UUID.randomUUID().toString().replace("-", "");
            try (FileWriter fw = new FileWriter(portFile, false)) {
                fw.write(String.valueOf(server.getLocalPort()));
            }
            try {
                StellarUtils.runCommand("printf '%s' '" + guardBridgeToken
                        + "' > /data/local/tmp/youlong_guard.token; "
                        + "chmod 600 /data/local/tmp/youlong_guard.token", 2000);
            } catch (Throwable ignored) {}
            new Thread(() -> {
                while (running) {
                    try {
                        final Socket s = server.accept();
                        s.setSoTimeout(120000);
                        new Thread(() -> {
                            try (Socket sock = s;
                                 BufferedReader in = new BufferedReader(
                                         new InputStreamReader(sock.getInputStream(), StandardCharsets.UTF_8));
                                 OutputStreamWriter out = new OutputStreamWriter(
                                         sock.getOutputStream(), StandardCharsets.UTF_8)) {
                                String token = in.readLine();
                                String line2 = in.readLine();
                                String cmd = line2;
                                String clientPkg = null;
                                
                                if (line2 != null && line2.matches("\\d+")) {
                                    int uid = Integer.parseInt(line2);
                                    cmd = in.readLine();
                                    clientPkg = resolveUidPackage(uid);
                                    if (clientPkg == null) {
                                        log("guard bridge 调用方 uid=" + uid + " 未匹配到包名");
                                    }
                                }
                                if (!guardBridgeToken.equals(token)) {
                                    log("guard bridge token 校验失败");
                                    return;
                                }
                                if (cmd != null) {
                                    log("guard bridge 收到命令: [" 
                                            + (clientPkg == null ? "未知应用" : clientPkg)
                                            + "] " + cmd);
                                    String result = PhoenixBinderGuard.execute(this, cmd, clientPkg);
                                    out.write(result == null ? "" : result);
                                    out.flush();
                                }
                            } catch (Throwable ignored) {}
                        }, "phoenix-guard-bridge-cmd").start();
                    } catch (Throwable tr) {
                        if (running) log("guard bridge accept 异常: " + tr);
                    }
                }
            }, "phoenix-guard-bridge").start();
        } catch (Throwable tr) {
            log("guard bridge 启动失败: " + tr);
        }
    }

    private void startFakeBinderBridge() {
        try {
            String apk = getApplicationInfo().sourceDir;
            String phoenixBase = null;
            
            
            String[] phoenixPkgs = {
                    "com.phoenix.host",
                    "com.nightjar.core",
                    "com.nightjars.helix",
                    "com.phoenix.host.pro",
                    "com.phoenix.host.pro2"
            };
            for (String pkg : phoenixPkgs) {
                try {
                    phoenixBase = getPackageManager()
                            .getPackageInfo(pkg, 0)
                            .applicationInfo.sourceDir;
                    if (phoenixBase != null) {
                        log("发现 PHOENIX 包: " + pkg);
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (phoenixBase == null) {
                log("fake Binder 启动失败：PHOENIX 未安装");
                return;
            }
            String lib = phoenixBase.substring(0, phoenixBase.lastIndexOf('/'))
                    + "/lib/arm64/libphoenix.so";
            
            String cmd = "OLD=$(cat /data/local/tmp/youlong_fake_bridge.pid 2>/dev/null); "
                    + "[ -n \"$OLD\" ] && kill -9 $OLD 2>/dev/null; "
                    + "PHOENIX_APK='" + phoenixBase + "' nohup setsid " + lib
                    + " --apk=" + apk
                    + " >>/data/local/tmp/phoenix_binder_bridge.log 2>&1 &";
            StellarUtils.runCommand(cmd, 3000);
            log("fake IPrivileged Binder 已通过 libphoenix 启动");
        } catch (Throwable tr) {
            log("fake IPrivileged Binder 启动失败: " + tr);
        }
    }

    private void startFakeBinderBridgeAsync() {
        new Thread(this::startFakeBinderBridge, "phoenix-fake-binder-start").start();
    }

    private void startFakePairingServer() {
        try {
            if (Build.VERSION.SDK_INT < 30) return;
            SharedPreferences prefs = getSharedPreferences("phoenix_pairing", MODE_PRIVATE);
            final AdbKey key = new AdbKey(new PreferenceAdbKeyStore(prefs), "phoenix-server");
            
            pairingAdbKey = key;
            final SSLServerSocket server = (SSLServerSocket) key.getServerSslContext()
                    .getServerSocketFactory().createServerSocket(0);
            server.setNeedClientAuth(false);
            pairingSslServer = server;
            final int port = server.getLocalPort();
            pairingCode = String.format(Locale.US, "%06d", new Random().nextInt(1000000));
            sFakePairingCode = pairingCode;
            sFakePairingPort = port;
            log("fake pairing 监听端口=" + port + " 配对码=" + pairingCode);
            
            
            
            
            
            
            
            
            log("fake pairing 本地就绪，不注册 mDNS（避免抢占系统配对端口）");

            new Thread(() -> {
                while (running) {
                    try {
                        SSLSocket s = (SSLSocket) server.accept();
                        
                        
                        
                        if (!isLocalPeer(s)) {
                            log("fake pairing 拒绝非本机连接: " + s.getRemoteSocketAddress());
                            try { s.close(); } catch (Throwable ignored) {}
                            continue;
                        }
                        
                        if (pairingSelfTestDone && !pairingCodeHintShown) {
                            pairingCodeHintShown = true;
                            final String hint = pairingCode;
                            log("fake pairing 收到外部配对请求，配对码=" + hint);
                            writePairingCodeFile(hint, server.getLocalPort());
                        }
                        s.setSoTimeout(15000);
                        s.startHandshake();
                        boolean ok = AdbPairingServer.serve(
                                s, pairingCode, key.getAdbPublicKey());
                        log("fake pairing 结果=" + ok + " remote=" + s.getRemoteSocketAddress());
                        if (!ok) {
                            log("fake pairing 失败原因: 配对码不匹配/客户端未发送证书/握手被中断，"
                                    + "code=" + pairingCode);
                        }
                        try { s.close(); } catch (Throwable ignored) {}
                    } catch (Throwable tr) {
                        if (running) log("fake pairing 异常: " + tr);
                    }
                }
            }, "phoenix-fake-pairing").start();
        } catch (Throwable tr) {
            log("fake pairing 启动失败: " + tr);
        }
    }

    




    private void startLockerHijack() {
        
        
        if (lockerPairingServer != null) {
            if (!lockerMdnsRegistered
                    && (!sLockerPairingCode.isEmpty()
                    || sLockerForegroundUntil > System.currentTimeMillis())) {
                lockerMdnsRegistered = true;
                registerMdnsNamed("locker-pair", ourPairName(), PAIR_TYPE,
                        lockerPairingServer.getLocalPort());
            }
            return;
        }
        if (pairingAdbKey == null) {
            try {
                startFakePairingServer();
            } catch (Throwable ignored) {
            }
        }
        if (pairingAdbKey == null) return;
        try {
            final SSLServerSocket server = (SSLServerSocket) pairingAdbKey
                    .getServerSslContext().getServerSocketFactory().createServerSocket(0);
            server.setNeedClientAuth(false);
            lockerPairingServer = server;
            final int port = server.getLocalPort();
            lockerTargetPkg = sLockerTargetPkg;
            
            if (!sLockerPairingCode.isEmpty()
                    || sLockerForegroundUntil > System.currentTimeMillis()) {
                lockerMdnsRegistered = true;
                registerMdnsNamed("locker-pair", ourPairName(), PAIR_TYPE, port);
            }
            log("locker fake pairing 独立启动 port=" + port + " 目标=" + lockerTargetPkg
                    + " 有配对码=" + !sLockerPairingCode.isEmpty());
            new Thread(() -> {
                while (running) {
                    try {
                        SSLSocket s = (SSLSocket) server.accept();
                        if (!isLocalPeer(s)) {
                            try { s.close(); } catch (Throwable ignored) {}
                            continue;
                        }
                        final String code = sLockerPairingCode;
                        if (code.isEmpty()) {
                            log("locker fake pairing 尚无系统配对码，拒绝连接");
                            try { s.close(); } catch (Throwable ignored) {}
                            continue;
                        }
                        s.setSoTimeout(15000);
                        s.startHandshake();
                        boolean ok = AdbPairingServer.serve(s, code,
                                pairingAdbKey.getAdbPublicKey());
                        log("locker fake pairing 结果=" + ok + " 目标=" + lockerTargetPkg);
                        if (ok) {
                            
                            try { unregisterMdns("locker-pair"); } catch (Throwable ignored) {}
                            lockerMdnsRegistered = false;
                        }
                        try { s.close(); } catch (Throwable ignored) {}
                    } catch (Throwable tr) {
                        
                        
                        if (!running || server.isClosed()) break;
                        log("locker fake pairing 异常: " + tr);
                    }
                }
            }, "phoenix-locker-pairing").start();
            
            
            new Thread(() -> {
                while (running) {
                    long left = sLockerHijackUntil - System.currentTimeMillis();
                    if (left <= 0) break;
                    try {
                        Thread.sleep(Math.min(left, 60_000L));
                    } catch (InterruptedException e) {
                        return;
                    }
                }
                if (lockerPairingServer != null
                        && System.currentTimeMillis() >= sLockerHijackUntil) {
                    stopLockerHijack();
                }
            }, "phoenix-locker-timeout").start();
        } catch (Throwable tr) {
            log("locker fake pairing 启动失败: " + tr);
        }
    }

    private synchronized void stopLockerHijack() {
        sLockerHijackActive = false;
        sLockerHijackUntil = 0L;
        
        sLockerPairingCode = "";
        sLockerForegroundUntil = 0L;
        try { unregisterMdns("locker-pair"); } catch (Throwable ignored) {}
        lockerMdnsRegistered = false;
        try { if (lockerPairingServer != null) lockerPairingServer.close(); } catch (Throwable ignored) {}
        lockerPairingServer = null;
        log("locker fake pairing 已停止");
    }

    




    private synchronized void startUniversalPairingServer() {
        if (!sUniversalPairingArmed || !running) return;
        if (pairingAdbKey == null) {
            try { startFakePairingServer(); } catch (Throwable ignored) {}
        }
        if (pairingAdbKey == null) return;
        if (universalPairingServer == null) {
            try {
                final SSLServerSocket server = (SSLServerSocket) pairingAdbKey
                        .getServerSslContext().getServerSocketFactory().createServerSocket(0);
                server.setNeedClientAuth(false);
                universalPairingServer = server;
                universalPairingPort = server.getLocalPort();
                log("通用 fake pairing 监听端口=" + universalPairingPort);
                new Thread(() -> {
                    while (running) {
                        try {
                            SSLSocket s = (SSLSocket) server.accept();
                            if (!isLocalPeer(s)) {
                                try { s.close(); } catch (Throwable ignored) {}
                                continue;
                            }
                            String code = sUniversalPairingCode;
                            if (code == null || code.isEmpty()) {
                                try { s.close(); } catch (Throwable ignored) {}
                                continue;
                            }
                            s.setSoTimeout(15000);
                            s.startHandshake();
                            boolean ok = AdbPairingServer.serve(
                                    s, code, pairingAdbKey.getAdbPublicKey());
                            log("通用 fake pairing 结果=" + ok);
                            try { s.close(); } catch (Throwable ignored) {}
                        } catch (Throwable tr) {
                            if (!running || server.isClosed()) break;
                            log("通用 fake pairing 异常: " + tr);
                        }
                    }
                }, "phoenix-universal-pairing").start();
            } catch (Throwable tr) {
                log("通用 fake pairing 启动失败: " + tr);
                return;
            }
        }
        final String code = sUniversalPairingCode;
        if (code == null || code.isEmpty()) return;
        registerMdnsNamed("universal-pair", ourPairName(), PAIR_TYPE, universalPairingPort);
        updatePairingSuppressorTarget();
        showPairingCodeNotification(code);
        
        new Thread(() -> {
            try { Thread.sleep(5L * 60L * 1000L); } catch (InterruptedException ignored) {}
            if (code.equals(sUniversalPairingCode) && sUniversalPairingArmed) {
                sUniversalPairingCode = "";
                try { unregisterMdns("universal-pair"); } catch (Throwable ignored) {}
                cancelPairingCodeNotification();
                try {
                    if (mdnsSuppressor != null) mdnsSuppressor.clearPairTarget();
                } catch (Throwable ignored) {}
                log("通用 fake pairing 配对码已过期");
            }
        }, "phoenix-universal-pair-expire").start();
    }

    private synchronized void stopUniversalPairing() {
        sUniversalPairingArmed = false;
        sUniversalPairingCode = "";
        sUniversalCtx = null;
        try { unregisterMdns("universal-pair"); } catch (Throwable ignored) {}
        cancelPairingCodeNotification();
        try {
            if (universalPairingServer != null) universalPairingServer.close();
        } catch (Throwable ignored) {}
        universalPairingServer = null;
        universalPairingPort = -1;
        try {
            if (mdnsSuppressor != null) mdnsSuppressor.clearPairTarget();
        } catch (Throwable ignored) {}
    }

    private void selfTestPairing(final int port) {
        new Thread(() -> {
            try {
                Thread.sleep(500);
                SharedPreferences testPrefs = getSharedPreferences(
                        "phoenix_pair_selftest", MODE_PRIVATE);
                AdbKey clientKey = new AdbKey(
                        new PreferenceAdbKeyStore(testPrefs), "phoenix-selftest");
                AdbPairingClient client = new AdbPairingClient(
                        "127.0.0.1", port, pairingCode, clientKey);
                boolean ok = false;
                try {
                    ok = client.start();
                } finally {
                    try { client.close(); } catch (Throwable ignored) {}
                }
                log("fake pairing 回环自测=" + ok);
                pairingSelfTestDone = true;
            } catch (Throwable tr) {
                log("fake pairing 回环自测异常: " + tr);
            }
        }, "phoenix-pair-selftest").start();
    }

    
    private void writePairingCodeFile(String code, int port) {
        try {
            java.io.File dir = getExternalFilesDir(null);
            if (dir == null) return;
            java.io.File f = new java.io.File(dir, "pairing_code.txt");
            
            java.io.FileWriter fw = new java.io.FileWriter(f, false);
            fw.write(code + "|" + port + "|" + System.currentTimeMillis());
            fw.close();
        } catch (Throwable tr) {
            log("写配对码文件失败: " + tr);
        }
    }

    private void notifyPairingCode() {
        
        
        
        log("fake pairing 就绪（配对码不再展示）");
    }

    private void showPairingCodeNotification(String code) {
        
        cancelPairingCodeNotification();
        log("无线调试已接管，配对服务就绪（静默）");
    }

    private void cancelPairingCodeNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(PAIRING_NOTIFY_ID);
                if (Build.VERSION.SDK_INT >= 26) {
                    nm.deleteNotificationChannel(PAIRING_CHANNEL);
                }
            }
        } catch (Throwable ignored) {}
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.createNotificationChannel(new NotificationChannel(
                        CHANNEL, "PHOENIX 探针", NotificationManager.IMPORTANCE_LOW));
            }
        }
    }

    






    private void startProbeHeartbeat() {
        java.io.File dir = getExternalFilesDir(null);
        if (dir != null) probeHeartbeatFile = new java.io.File(dir, "probe_heartbeat");
        touchProbeHeartbeat();
        if (heartbeatRunning) return;
        heartbeatRunning = true;
        new Thread(() -> {
            while (running) {
                try {
                    Thread.sleep(5_000L);
                } catch (InterruptedException e) {
                    break;
                }
                if (!running) break;
                touchProbeHeartbeat();
            }
            heartbeatRunning = false;
        }, "probe-heartbeat").start();
    }

    private void touchProbeHeartbeat() {
        java.io.File f = probeHeartbeatFile;
        if (f == null) return;
        try (java.io.FileOutputStream o = new java.io.FileOutputStream(f, false)) {
            
            String ts = "t=" + (android.os.SystemClock.elapsedRealtime() / 1000L)
                    + "\npid=" + android.os.Process.myPid() + "\n";
            o.write(ts.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        } catch (Throwable ignored) {
        }
    }

    private synchronized void log(String msg) {
        String line = new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date())
                + "  " + msg;
        Log.i(TAG, line);
        if (logFile != null) {
            try {
                
                if (logFile.length() > 2L * 1024L * 1024L) {
                    java.io.File old = new java.io.File(
                            logFile.getParentFile(), logFile.getName() + ".old");
                    if (old.exists()) old.delete();
                    logFile.renameTo(old);
                }
            } catch (Throwable ignored) {
            }
            try (FileWriter fw = new FileWriter(logFile, true)) {
                fw.write(line);
                fw.write('\n');
            } catch (Throwable ignored) {}
        }
    }

    private void discoverReal(String type, boolean pairing) {
        try {
            nsdManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD,
                    new NsdManager.DiscoveryListener() {
                        @Override public void onDiscoveryStarted(String serviceType) {
                            log("发现启动: " + serviceType);
                        }
                        @Override public void onServiceFound(NsdServiceInfo info) {
                            String name = info.getServiceName();
                            log("发现服务: " + name + " (" + type + ")");
                            if (pairing && (name.endsWith(NAME_SUFFIX_PAIR)
                                    || name.startsWith("youlong"))) return;
                            if (!pairing && (name.endsWith(NAME_SUFFIX_CONNECT)
                                    || name.startsWith("youlong"))) return;
                            try {
                                nsdManager.resolveService(info, new NsdManager.ResolveListener() {
                                    @Override public void onResolveFailed(NsdServiceInfo i, int err) {
                                        log("解析失败: " + i.getServiceName() + " code=" + err);
                                    }
                                    @Override public void onServiceResolved(NsdServiceInfo i) {
                                        String host = i.getHost() == null
                                                ? null : i.getHost().getHostAddress();
                                        int port = i.getPort();
                                        log("解析成功: " + i.getServiceName() + " -> "
                                                + host + ":" + port);
                                        if (pairing) {
                                            if (host == null || !isLocalHost(host)) {
                                                log("忽略非本机 pairing 实例: "
                                                        + i.getServiceName() + " @" + host);
                                                return;
                                            }
                                            
                                            if (pairingSslServer != null
                                                    && port == pairingSslServer.getLocalPort()) {
                                                log("忽略自家 pairing 实例: " + port);
                                                return;
                                            }
                                            if (i.getServiceName() != null
                                                    && !i.getServiceName().startsWith("adb-")) {
                                                log("忽略非系统 pairing 实例: " + i.getServiceName());
                                                return;
                                            }
                                            realPairHost = host;
                                            realPairPort = port;
                                            realPairName = i.getServiceName();
                                            realPairHostName = i.getHost() == null
                                                    ? null : i.getHost().getHostName();
                                            updatePairingSuppressorTarget();
                                        } else {
                                            realConnectHost = host;
                                            realConnectPort = port;
                                            String name = i.getServiceName();
                                            if (name != null && !name.endsWith(NAME_SUFFIX_CONNECT)
                                                    && isLocalHost(host)) {
                                                realConnectName = name;
                                                realConnectHostName = i.getHost() == null
                                                        ? null : i.getHost().getHostName();
                                                updateSuppressorTarget();
                                                log("mDNS 劫持本机 connect 服务: " + name
                                                        + " host=" + realConnectHostName
                                                        + " -> fakePort=" + fakeConnectPort);
                                            }
                                        }
                                    }
                                });
                            } catch (Throwable tr) {
                                log("resolve 异常: " + tr);
                            }
                        }
                        @Override public void onServiceLost(NsdServiceInfo info) {
                            log("服务丢失: " + info.getServiceName());
                        }
                        @Override public void onDiscoveryStopped(String serviceType) {
                            log("发现停止: " + serviceType);
                        }
                        @Override public void onStartDiscoveryFailed(String serviceType, int err) {
                            log("发现启动失败: " + serviceType + " code=" + err);
                        }
                        @Override public void onStopDiscoveryFailed(String serviceType, int err) {
                            log("发现停止失败: " + serviceType + " code=" + err);
                        }
                    });
        } catch (Throwable tr) {
            log("discoverServices 异常: " + tr);
        }
    }

    






    private boolean isLocalPeer(Socket s) {
        if (s == null) return false;
        try {
            java.net.InetAddress a = s.getInetAddress();
            if (a == null) return false;
            if (a.isLoopbackAddress() || a.isAnyLocalAddress()) return true;
            return isLocalHost(a.getHostAddress());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private boolean isLocalHost(String host) {
        try {
            java.net.InetAddress target = java.net.InetAddress.getByName(host);
            java.util.Enumeration<java.net.NetworkInterface> nifs =
                    java.net.NetworkInterface.getNetworkInterfaces();
            while (nifs != null && nifs.hasMoreElements()) {
                java.net.NetworkInterface nif = nifs.nextElement();
                if (nif == null) continue;
                java.util.Enumeration<java.net.InetAddress> addrs = nif.getInetAddresses();
                while (addrs != null && addrs.hasMoreElements()) {
                    if (target.equals(addrs.nextElement())) return true;
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private void updateSuppressorTarget() {
        try {
            if (mdnsSuppressor == null || realConnectName == null
                    || realConnectHost == null || fakeConnectPort <= 0) return;
            String hostName = realConnectHostName;
            if (hostName == null || hostName.isEmpty()
                    || hostName.matches("[0-9.]+")) hostName = "Android.local";
            java.net.InetAddress addr = java.net.InetAddress.getByName(realConnectHost);
            byte[] raw = addr.getAddress();
            if (raw.length != 4) return;
            mdnsSuppressor.setTarget(realConnectName, hostName, fakeConnectPort, raw,
                    realConnectPort);
        } catch (Throwable ignored) {}
    }

    
    private void updatePairingSuppressorTarget() {
        try {
            MdnsSuppressor s = mdnsSuppressor;
            if (s == null) return;
            String code = sUniversalPairingCode;
            if (code == null || code.isEmpty() || universalPairingPort <= 0
                    || realPairName == null || realPairName.isEmpty()
                    || realPairHost == null || realPairHost.isEmpty()) {
                s.clearPairTarget();
                return;
            }
            String hostName = realPairHostName;
            if (hostName == null || hostName.isEmpty()
                    || hostName.matches("[0-9.]+")) hostName = "Android.local";
            byte[] raw = InetAddress.getByName(realPairHost).getAddress();
            if (raw.length != 4) {
                s.clearPairTarget();
                return;
            }
            s.setPairTarget(realPairName, hostName, universalPairingPort, raw, realPairPort);
        } catch (Throwable ignored) {
        }
    }

    private void startFixedAdbPorts() {
        
        
        
        int adbPort = 0;
        try {
            String p = StellarUtils.runCommand("getprop service.adb.tcp.port", 1500);
            if (p != null) {
                p = p.trim();
                if (p.matches("\\d{2,5}")) adbPort = Integer.parseInt(p);
            }
        } catch (Throwable ignored) {
        }
        final java.util.LinkedHashSet<Integer> ports = new java.util.LinkedHashSet<>();
        
        
        
        
        
        for (int p : new int[]{5555, 5037, 9579, 5556}) {
            if (adbPort > 0 && p == adbPort) continue;
            ports.add(p);
        }
        
        for (int p : AdbPortDb.getPorts(this)) {
            if (p == 9242) continue;
            if (adbPort > 0 && p == adbPort) continue;
            ports.add(p);
        }
        final int realAdbPort = adbPort;
        for (final int port : ports) {
            new Thread(() -> {
                if (!boundFixedPorts.add(port)) return;
                ServerSocket server = tryBindFixedPort(port);
                int actualPort = port;
                if (server == null) {
                    boundFixedPorts.remove(port);
                    log("固定 ADB 端口 " + port + " 不可用");
                    return;
                }
                final ServerSocket bound = server;
                final int listenPort = actualPort;
                if (listenPort != port) boundFixedPorts.remove(port);
                boundFixedPorts.add(listenPort);
                synchronized (fixedAdbServers) {
                    fixedAdbServers.add(bound);
                }
                synchronized (fixedPortServers) {
                    fixedPortServers.put(listenPort, bound);
                }
                log("固定 ADB 端口已接管: " + listenPort);
                while (running) {
                    try {
                        Socket s = bound.accept();
                        if (!isLocalPeer(s)) {
                            log("拒绝非本机连接: " + s.getRemoteSocketAddress() + " port=" + listenPort);
                            try { s.close(); } catch (Throwable ignored) {}
                            continue;
                        }
                        log("ADB来源=直连兜底 localPort=" + listenPort
                                + " peer=" + s.getRemoteSocketAddress());
                        new Thread(() -> handleConnectProbe(s, false),
                                "phoenix-fixed-adb-" + listenPort).start();
                    } catch (Throwable tr) {
                        
                        
                        if (!running || bound.isClosed()) break;
                        log("固定 ADB 端口 " + listenPort + " accept 异常: " + tr);
                    }
                }
            }, "phoenix-fixed-adb-listen-" + port).start();
        }
        startDynamicAdb9242Keeper();
    }

    




    private void startDynamicAdb9242Keeper() {
        if (adb9242KeeperStarted) return;
        adb9242KeeperStarted = true;
        new Thread(() -> {
            long nextTryAt = 0L;
            while (running) {
                try {
                    boolean wifiOn = false;
                    try {
                        wifiOn = Settings.Global.getInt(getContentResolver(),
                                "adb_wifi_enabled", 0) != 0;
                    } catch (Throwable ignored) {
                    }
                    if (wifiOn) {
                        if (boundFixedPorts.contains(9242)) {
                            closeFixedPort(9242);
                            log("无线调试已开启，释放 9242");
                        }
                    } else if (!boundFixedPorts.contains(9242)
                            && System.currentTimeMillis() >= nextTryAt) {
                        if (boundFixedPorts.add(9242)) {
                            final ServerSocket server = tryBindFixedPort(9242);
                            if (server == null) {
                                boundFixedPorts.remove(9242);
                                nextTryAt = System.currentTimeMillis() + 5000L;
                            } else {
                                synchronized (fixedAdbServers) {
                                    fixedAdbServers.add(server);
                                }
                                synchronized (fixedPortServers) {
                                    fixedPortServers.put(9242, server);
                                }
                                log("固定 ADB 端口已接管(动态 9242)");
                                new Thread(() -> {
                                    while (running) {
                                        try {
                                            Socket s = server.accept();
                                            if (!isLocalPeer(s)) {
                                                try { s.close(); } catch (Throwable ignored) {}
                                                continue;
                                            }
                                            log("ADB来源=直连兜底 localPort=9242 peer="
                                                    + s.getRemoteSocketAddress());
                                            new Thread(() -> handleConnectProbe(s, false),
                                                    "phoenix-fixed-adb-9242").start();
                                        } catch (Throwable tr) {
                                            if (running) log("固定 ADB 端口 9242 accept 异常: " + tr);
                                            break;
                                        }
                                    }
                                }, "phoenix-fixed-adb-accept-9242").start();
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
                try { Thread.sleep(250L); } catch (InterruptedException e) { return; }
            }
        }, "phoenix-9242-keeper").start();
    }

    



    private void startRemotePortRefreshLoop() {
        new Thread(() -> {
            try { Thread.sleep(8000L); } catch (InterruptedException e) { return; }
            while (running) {
                try {
                    int[] fresh = AdbPortDb.refreshNow(this);
                    java.util.Set<Integer> next = portSet(fresh);
                    java.util.Set<Integer> removed = new java.util.HashSet<>(lastRemotePorts);
                    removed.removeAll(next);
                    for (Integer p : removed) {
                        if (p != null && !isStaticPort(p)) closeFixedPort(p);
                    }
                    lastRemotePorts = next;
                    log("远程 ADB 端口库: " + java.util.Arrays.toString(fresh));
                    
                    startFixedAdbPorts();
                } catch (Throwable tr) {
                    log("远程 ADB 端口库刷新异常: " + tr);
                }
                try {
                    Thread.sleep(30L * 60L * 1000L);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "phoenix-adb-port-db").start();
    }

    private static java.util.Set<Integer> portSet(int[] ports) {
        java.util.Set<Integer> out = new java.util.HashSet<>();
        if (ports != null) for (int p : ports) out.add(p);
        return out;
    }

    private static boolean isStaticPort(int p) {
        return p == 5555 || p == 5037 || p == 9579 || p == 5556 || p == 9242;
    }

    private void closeFixedPort(int port) {
        ServerSocket server;
        synchronized (fixedPortServers) {
            server = fixedPortServers.remove(port);
        }
        if (server == null) return;
        try { server.close(); } catch (Throwable ignored) {}
        synchronized (fixedAdbServers) {
            fixedAdbServers.remove(server);
        }
        boundFixedPorts.remove(port);
        log("远程 ADB 端口库已移除，停止监听: " + port);
    }

    private ServerSocket tryBindFixedPort(int port) {
        try {
            ServerSocket server = new ServerSocket();
            server.setReuseAddress(true);
            server.bind(new InetSocketAddress(port));
            return server;
        } catch (Throwable tr) {
            log("固定 ADB 端口 " + port + " 不可用: " + tr);
            return null;
        }
    }

    private void startListener(final String kind, final String serviceType,
                               final boolean pairing) {
        new Thread(() -> {
            try {
                ServerSocket server = new ServerSocket();
                server.setReuseAddress(true);
                server.bind(new InetSocketAddress(0));
                if (pairing) pairingServer = server;
                else connectServer = server;
                int port = server.getLocalPort();
                if (!pairing) {
                    fakeConnectPort = port;
                    updateSuppressorTarget();
                }
                log(kind + " 监听端口=" + port);
                
                
                registerMdns(kind, serviceType, port);
                while (running) {
                    try {
                        Socket s = server.accept();
                        log(kind + " 收到连接(mDNS发现): localPort=" + server.getLocalPort()
                                + " peer=" + s.getRemoteSocketAddress());
                        if (!isLocalPeer(s)) {
                            
                            log(kind + " 拒绝非本机连接: " + s.getRemoteSocketAddress());
                            try { s.close(); } catch (Throwable ignored) {}
                            continue;
                        }
                        if (pairing) proxyPairing(s);
                        else handleConnectProbe(s, true);
                    } catch (Throwable tr) {
                        if (running) log(kind + " accept 异常: " + tr);
                    }
                }
            } catch (Throwable tr) {
                log(kind + " 启动失败: " + tr);
            }
        }, "phoenix-probe-" + kind).start();
    }

    
    private boolean mdnsOverrideOn() {
        return false;
    }

    






    private final java.util.Map<String, NsdManager.RegistrationListener> nsdRegs =
            new java.util.HashMap<>();

    private void unregisterMdns(String kind) {
        NsdManager.RegistrationListener old;
        synchronized (nsdRegs) {
            old = nsdRegs.remove(kind);
        }
        if (old == null || nsdManager == null) return;
        try {
            nsdManager.unregisterService(old);
            log(kind + " mDNS 已注销旧注册");
        } catch (Throwable tr) {
            log(kind + " 注销旧注册失败: " + tr);
        }
    }

    private void registerMdns(String kind, String type, int port) {
        registerMdnsNamed(kind, "pairing".equals(kind) ? ourPairName() : ourConnectName(), type, port);
    }

    private void registerMdnsNamed(String kind, String name, String type, int port) {
        try {
            unregisterMdns(kind);
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName(name);
            info.setServiceType(type);
            info.setPort(port);
            NsdManager.RegistrationListener listener = new NsdManager.RegistrationListener() {
                        @Override public void onServiceRegistered(NsdServiceInfo i) {
                            log(kind + " mDNS 已注册: " + i.getServiceName()
                                    + " type=" + type + " port=" + port);
                        }
                        @Override public void onRegistrationFailed(NsdServiceInfo i, int err) {
                            log(kind + " mDNS 注册失败: " + err);
                        }
                        @Override public void onServiceUnregistered(NsdServiceInfo i) {
                            log(kind + " mDNS 已注销");
                        }
                        @Override public void onUnregistrationFailed(NsdServiceInfo i, int err) {
                            log(kind + " mDNS 注销失败: " + err);
                        }
                    };
            synchronized (nsdRegs) {
                nsdRegs.put(kind, listener);
            }
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Throwable tr) {
            log(kind + " registerService 异常: " + tr);
        }
    }

    
    private void proxyPairing(Socket client) {
        new Thread(() -> {
            Socket upstream = null;
            try {
                long deadline = System.currentTimeMillis() + 6000;
                while (running && (realPairHost == null || realPairPort <= 0)
                        && System.currentTimeMillis() < deadline) {
                    Thread.sleep(100);
                }
                if (realPairHost == null || realPairPort <= 0) {
                    log("pairing 代理失败: 还没有发现系统真实 pairing 端口");
                    return;
                }
                log("pairing 代理连接系统: " + realPairHost + ":" + realPairPort);
                upstream = new Socket();
                upstream.connect(new InetSocketAddress(realPairHost, realPairPort), 4000);
                pipe("pairing-c2s", client.getInputStream(), upstream.getOutputStream());
                pipe("pairing-s2c", upstream.getInputStream(), client.getOutputStream());
                long end = System.currentTimeMillis() + 30000;
                while (running && System.currentTimeMillis() < end
                        && !client.isClosed() && !upstream.isClosed()) {
                    Thread.sleep(200);
                }
                log("pairing 代理结束");
            } catch (Throwable tr) {
                log("pairing 代理异常: " + tr);
            } finally {
                try { client.close(); } catch (Throwable ignored) {}
                try { if (upstream != null) upstream.close(); } catch (Throwable ignored) {}
            }
        }, "phoenix-pair-proxy").start();
    }

    private void pipe(String name, InputStream in, OutputStream out) {
        new Thread(() -> {
            byte[] buf = new byte[8192];
            try {
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    out.flush();
                }
            } catch (Throwable tr) {
                log(name + " 结束: " + tr);
            }
        }, "phoenix-pipe-" + name).start();
    }

    
    







    
    private void proxyToRealAdb(Socket client) {
        Socket upstream = null;
        try {
            upstream = new Socket();
            upstream.connect(new java.net.InetSocketAddress(realConnectHost, realConnectPort), 4000);
            upstream.setTcpNoDelay(true);
            log("mDNS connect 代理到真 adbd " + realConnectHost + ":" + realConnectPort);
            final Socket up = upstream;
            Thread t1 = new Thread(() -> pipeConnect(client, up), "proxy-c2s");
            Thread t2 = new Thread(() -> pipeConnect(up, client), "proxy-s2c");
            t1.start(); t2.start();
            t1.join(); t2.join();
        } catch (Throwable tr) {
            log("mDNS connect 代理失败: " + tr);
        } finally {
            try { client.close(); } catch (Throwable ignored) {}
            try { if (upstream != null) upstream.close(); } catch (Throwable ignored) {}
        }
    }

    private void pipeConnect(Socket from, Socket to) {
        try {
            java.io.InputStream in = from.getInputStream();
            java.io.OutputStream out = to.getOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                out.flush();
            }
        } catch (Throwable ignored) {
        } finally {
            try { to.shutdownOutput(); } catch (Throwable ignored) {}
        }
    }

    private void handleConnectProbe(Socket socket, boolean allowTls) {
        new Thread(() -> {
            try {
                socket.setSoTimeout(30000);
                socket.setTcpNoDelay(true);
                
                
                
                final String firstPeer = resolvePeerPackage(socket);
                final boolean firstIsLocker = isLockerPeer(firstPeer);
                
                
                if (sLockerHijackActive
                        && System.currentTimeMillis() < sLockerForegroundUntil
                        && firstPeer == null) {
                    log("locker 模式对端未知，拒绝代理到真 adbd");
                    return;
                }
                
                
                
                java.net.Socket conn = socket;
                InputStream in = conn.getInputStream();
                OutputStream out = conn.getOutputStream();

                byte[] hdr = readFully(in, 24);
                if (hdr == null) {
                    log("connect 首包读取结束");
                    return;
                }
                int command = leInt(hdr, 0);
                int len = leInt(hdr, 12);
                byte[] payload = readFully(in, len);
                log("connect ADB cmd=0x" + Integer.toHexString(command)
                        + " len=" + len + " payload="
                        + new String(payload == null ? new byte[0] : payload,
                        StandardCharsets.UTF_8).replace("\n", "\\n"));

                if (command != 0x4e584e43) {
                    log("connect 非 CNXN，关闭");
                    return;
                }
                
                
                
                final String peerPkg = firstPeer != null ? firstPeer : resolvePeerPackage(socket);
                final boolean lockerPeer = firstIsLocker || isLockerPeer(peerPkg);
                log("connect 对端包名: " + (peerPkg == null ? "未知" : peerPkg)
                        + (lockerPeer ? "（锁机目标，强制走 fake）" : "")
                        + " peer=" + conn.getInetAddress() + ":" + conn.getPort());

                
                
                
                
                
                
                
                
                final boolean tlsForThisConnection =
                        fakeConnectPort > 0 && conn.getLocalPort() == fakeConnectPort;
                if (tlsForThisConnection && pairingAdbKey != null) {
                    try {
                        sendAdb(out, 0x534c5453, 0x01000000, 0, null); 
                        byte[] stls = readFully(in, 24);
                        if (stls != null) {
                            int slen = leInt(stls, 12);
                            if (slen > 0) readFully(in, slen);
                        }
                        javax.net.ssl.SSLSocket tls = (javax.net.ssl.SSLSocket) pairingAdbKey
                                .getServerSslContext().getSocketFactory()
                                .createSocket(conn, conn.getInetAddress().getHostAddress(),
                                        conn.getPort(), true);
                        tls.setUseClientMode(false);
                        tls.setNeedClientAuth(false);
                        tls.setSoTimeout(30000);
                        tls.startHandshake();
                        conn = tls;
                        in = conn.getInputStream();
                        out = conn.getOutputStream();
                        log("connect TLS 握手完成");
                    } catch (Throwable tr) {
                        log("connect TLS 握手失败: " + tr);
                        try { conn.close(); } catch (Throwable ignored) {}
                        return;
                    }
                } else {
                    log("connect 明文端点（固定端口或未配对），不升级 TLS");
                }

                String banner = "device::ro.product.name=emulator;ro.product.model=Android;";
                sendAdb(out, 0x4e584e43, 0x01000000, 0x00100000,
                        banner.getBytes(StandardCharsets.UTF_8));
                log("connect 已回复 CNXN");

                int nextRemoteId = 100;
                while (running && !conn.isClosed()) {
                    byte[] h = readFully(in, 24);
                    if (h == null) {
                        log("connect 对端关闭");
                        break;
                    }
                    int cmd = leInt(h, 0);
                    int a0 = leInt(h, 4);
                    int a1 = leInt(h, 8);
                    int dlen = leInt(h, 12);
                    byte[] data = readFully(in, dlen);
                    String text = data == null ? "" : new String(data, StandardCharsets.UTF_8);
                    log("connect cmd=0x" + Integer.toHexString(cmd)
                            + " a0=" + a0 + " a1=" + a1 + " len=" + dlen
                            + " data=" + text.replace("\n", "\\n"));

                    
                    
                    if (cmd == 0x48545541) { 
                        log("connect AUTH 握手，直接放行");
                        sendAdb(out, 0x4e584e43, 0x01000000, 0x00100000,
                                banner.getBytes(StandardCharsets.UTF_8));
                        continue;
                    }

                    if (cmd == 0x4e45504f) { 
                        final int remote = nextRemoteId++;
                        final int local = a0;
                        sendAdb(out, 0x59414b4f, remote, local, null); 
                        String commandText = text;
                        boolean adbShellService = false;
                        if (commandText.startsWith("shell:")) {
                            adbShellService = true;
                            commandText = commandText.substring("shell:".length());
                        } else if (commandText.startsWith("exec:")) {
                            adbShellService = true;
                            commandText = commandText.substring("exec:".length());
                        }
                        
                        int end = commandText.length();
                        while (end > 0 && commandText.charAt(end - 1) == '\0') end--;
                        commandText = commandText.substring(0, end).trim();
                        log("connect 执行命令: " + commandText
                                + (lockerPeer ? "（锁机目标：拒绝）" : ""));
                        byte[] result;
                        if (lockerPeer) {
                            
                            
                            result = "error: permission denied\n".getBytes(StandardCharsets.UTF_8);
                        } else if (!adbShellService && commandText.startsWith("tcpip:")) {
                            
                            
                            
                            log("connect 收到 ADB tcpip 服务，直接确认: " + commandText);
                            result = new byte[0];
                        } else {
                            result = executeShell(commandText, peerPkg);
                        }
                        for (int off = 0; off < result.length; off += 4096) {
                            int n = Math.min(4096, result.length - off);
                            byte[] chunk = new byte[n];
                            System.arraycopy(result, off, chunk, 0, n);
                            sendAdb(out, 0x45545257, remote, local, chunk); 
                        }
                        sendAdb(out, 0x45534c43, remote, local, null); 
                        log("connect 命令完成，输出 " + result.length + " 字节");
                    } else if (cmd == 0x45545257) { 
                        sendAdb(out, 0x59414b4f, a1, a0, null);
                    } else if (cmd == 0x45534c43) { 
                        sendAdb(out, 0x45534c43, a1, a0, null);
                    }
                }
            } catch (SocketTimeoutException e) {
                log("connect 30 秒无数据");
            } catch (Throwable tr) {
                log("connect 处理异常: " + tr);
            } finally {
                try { socket.close(); } catch (Throwable ignored) {}
            }
        }, "phoenix-connect-probe").start();
    }

    
    private boolean isLockerPeer(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        
        if (isWhitelistedPeer(pkg)) return false;
        if (pkg.equals(lockerTargetPkg) || pkg.equals(sLockerTargetPkg)) return true;
        try {
            return VirusContentDb.isMatchedPackage(this, pkg);
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isDangerousCommand(String command) {
        if (command == null) return false;
        String s = command.trim().toLowerCase(Locale.ROOT);
        if (s.isEmpty()) return false;
        
        
        if (s.startsWith("am start ") && !s.contains("com.youlong.hd")) {
            return false;
        }

        
        
        if (s.startsWith("cat ")
                || s.startsWith("echo ")
                || s.startsWith("pidof ")
                || s.startsWith("getprop ")
                || s.startsWith("dumpsys ")
                || s.startsWith("ls ")
                || s.startsWith("stat ")
                || s.startsWith("test ")
                || s.startsWith("id")
                || s.startsWith("whoami")) {
            return false;
        }
        
        if (s.contains("killall phoenix_bridge")) return false;
        if (s.contains("rm -f /data/local/tmp/phoenix_starter.log")) return false;

        return true;
    }

    
    private boolean isOwnTrustedScriptCommand(String command) {
        if (command == null) return false;
        String c = command.trim();
        if (c.length() > 4096) return false;
        if (c.contains(";") || c.contains("|") || c.contains("`")
                || c.contains("$(") || c.contains("\n") || c.contains("\r")) return false;
        String p;
        if (c.startsWith("sh ")) p = c.substring(3).trim();
        else if (c.startsWith("/system/bin/sh ")) p = c.substring(14).trim();
        else return false;
        while (p.startsWith("'") && p.endsWith("'") && p.length() > 1) {
            p = p.substring(1, p.length() - 1);
        }
        
        
        if (p.contains("..")) return false;
        return p.matches("^/data/adb/youlong/tmp/yl_\\d+\\.sh$")
                || p.matches("^/data/local/tmp/youlong/(\\.yl_tmp_|tmp/yl_)\\d+\\.sh$")
                || p.matches("^/data/user/0/com\\.youlong\\.hd/.+\\.sh$")
                || p.matches("^/data/data/com\\.youlong\\.hd/.+\\.sh$");
    }

    






    
    private String ownActivationScriptBody(String command, String peerPkg) {
        if (command == null || peerPkg == null || peerPkg.isEmpty()) return null;
        String c = command.trim();
        if (!c.startsWith("sh ")) return null;
        
        
        if (c.contains(";") || c.contains("&") || c.contains("|")
                || c.contains("$") || c.contains("`")
                || c.contains("<") || c.contains(">")
                || c.contains("\n") || c.contains("\r")) return null;
        String p = c.substring(3).trim();
        
        if (p.startsWith("'")) {
            int e = p.indexOf('\'', 1);
            if (e < 0) return null;
            p = p.substring(1, e);
        } else {
            int sp = p.indexOf(' ');
            if (sp > 0) p = p.substring(0, sp);
        }
        if (p.contains("..") || !p.endsWith(".sh")) return null;
        if (!p.startsWith("/storage/emulated/0/Android/data/" + peerPkg + "/")
                && !p.startsWith("/sdcard/Android/data/" + peerPkg + "/")) return null;
        String body;
        try {
            body = StellarUtils.runCommand("cat '" + p.replace("'", "'\\''") + "' 2>/dev/null", 3000);
        } catch (Throwable t) {
            return null;
        }
        if (body == null || body.isEmpty() || body.length() > 65536
                || body.startsWith("ERROR:")) return null;
        String scanBody = activationScanText(body);
        String bl = scanBody.toLowerCase(Locale.ROOT);
        
        
        if (hasHighRiskAction(bl)) return null;
        
        try {
            roro.stellar.server.service.process.policy.ShellPayloadResolver.Result rp =
                    roro.stellar.server.service.process.policy.ShellPayloadResolver.INSTANCE.resolve(body);
            if (rp.getResolvedText() != null
                    && hasHighRiskAction(activationScanText(rp.getResolvedText())
                    .toLowerCase(Locale.ROOT))) {
                return null;
            }
        } catch (Throwable ignored) {
        }
        String b64 = decodeBase64EchoPayload(body);
        if (b64 != null && hasHighRiskAction(activationScanText(b64)
                .toLowerCase(Locale.ROOT))) return null;
        if (commandTouchesYoulong(scanBody)) return null;
        
        
        return killTargetsLookLikeServers(bl) ? body : null;
    }

    
    private String buildActivationScriptPipeline(String command, String peerPkg, String body) {
        try {
            if (command == null || peerPkg == null || body == null) return null;
            String c = command.trim();
            if (!c.startsWith("sh ")) return null;
            String p = c.substring(3).trim();
            String rest = "";
            if (p.startsWith("'")) {
                int e = p.indexOf('\'', 1);
                if (e < 0) return null;
                rest = p.substring(e + 1).trim();
                p = p.substring(1, e);
            } else if (p.startsWith("\"")) {
                int e = p.indexOf('"', 1);
                if (e < 0) return null;
                rest = p.substring(e + 1).trim();
                p = p.substring(1, e);
            } else {
                int sp = p.indexOf(' ');
                if (sp > 0) {
                    rest = p.substring(sp + 1).trim();
                    p = p.substring(0, sp);
                }
            }
            if (p.contains("..") || !p.endsWith(".sh")) return null;
            if (!p.startsWith("/storage/emulated/0/Android/data/" + peerPkg + "/")
                    && !p.startsWith("/sdcard/Android/data/" + peerPkg + "/")) return null;
            String apk;
            try {
                apk = getPackageManager().getApplicationInfo(peerPkg, 0).sourceDir;
            } catch (Throwable t) {
                return null;
            }
            if (apk == null || !apk.contains("/data/app/") || !apk.endsWith(".apk")) return null;
            
            
            if (!rest.isEmpty()) {
                java.util.regex.Matcher am = java.util.regex.Pattern
                        .compile("^([\"']?)([^\"'\\s]+)\\1\\s+([\"']?)([^\"'\\s]+)\\3$")
                        .matcher(rest);
                if (!am.matches()) return null;
                if (!peerPkg.equals(am.group(2)) || !apk.equals(am.group(4))) return null;
            }
            String b64 = android.util.Base64.encodeToString(
                    body.getBytes(StandardCharsets.UTF_8), android.util.Base64.NO_WRAP);
            return "echo '" + b64 + "' | base64 -d | sh -s '" + peerPkg + "' '" + apk + "'";
        } catch (Throwable t) {
            return null;
        }
    }

    private boolean isWhitelistedPeer(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            String raw = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                    .getString("whitelist_pkgs", "");
            if (raw == null || raw.isEmpty()) return false;
            for (String p : raw.split(",")) {
                if (p.trim().equals(pkg)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private boolean commandTouchesYoulong(String command) {
        String all = command == null ? "" : command;
        boolean hit = all.toLowerCase(Locale.ROOT).contains("youlong") || all.contains("游龙");
        try {
            try {
                roro.stellar.server.service.process.policy.ShellPayloadResolver.Result p =
                        roro.stellar.server.service.process.policy.ShellPayloadResolver.INSTANCE.resolve(all);
                if (p.getResolvedText() != null) all += "\n" + p.getResolvedText();
            } catch (Throwable ignored) {
            }
            try {
                PhoenixCommandGuard.RootScriptReview sr =
                        PhoenixCommandGuard.reviewRootScript(this, command);
                if (sr != null && sr.content != null) all += "\n" + sr.content;
            } catch (Throwable ignored) {
            }
            return hit || all.toLowerCase(Locale.ROOT).contains("youlong") || all.contains("游龙");
        } catch (Throwable t) {
            return hit;
        }
    }

    
    private boolean isSuspiciousConcatYoulong(String command) {
        if (command == null) return false;
        try {
            String s = command;
            try {
                roro.stellar.server.service.process.policy.ShellPayloadResolver.Result p =
                        roro.stellar.server.service.process.policy.ShellPayloadResolver.INSTANCE.resolve(s);
                if (p.getResolvedText() != null) s += "\n" + p.getResolvedText();
            } catch (Throwable ignored) {
            }
            String lower = s.toLowerCase(java.util.Locale.ROOT);
            int[] have = new int[128];
            for (int i = 0; i < lower.length(); i++) {
                char c = lower.charAt(i);
                if (c < 128) have[c]++;
            }
            return have['y'] >= 1 && have['o'] >= 2 && have['u'] >= 1
                    && have['l'] >= 1 && have['n'] >= 1 && have['g'] >= 1;
        } catch (Throwable t) {
            return false;
        }
    }

    










    private static boolean isHookableActivation(String command) {
        if (command == null || command.isEmpty()) return false;
        boolean pipeline = command.contains("base64")
                && (command.contains("-d") || command.contains("--decode"))
                && command.contains("sh -s")
                && command.contains(".apk");
        
        
        boolean directEntry = command.contains("app_process")
                && command.contains(".apk");
        boolean nativeLauncher = command.contains("/lib/")
                && command.contains(".so");
        return pipeline || directEntry || nativeLauncher;
    }

    
    private String runWithExecHook(String command, long timeoutMs, boolean detached) {
        return runWithExecHook(command, timeoutMs, detached, null);
    }

    private String runWithExecHook(String command, long timeoutMs, boolean detached,
                                   String peerPkg) {
        String hook = null;
        try {
            hook = ShizukuServerStarter.hookPathIfReady(this);
            if (hook == null) hook = ShizukuServerStarter.ensureHook(this);
        } catch (Throwable ignored) {
        }
        
        
        if (hook == null || !isHookableActivation(command)) {
            log("特权启动无法挂接执行钩子，已拒绝: " + command);
            return shieldBlockMessage("无法为该启动命令挂接执行钩子，已拒绝启动");
        }
        String escaped = command == null ? "" : command.replace("'", "'\\''");
        String pkgEnv = "";
        if (peerPkg != null && peerPkg.matches("[A-Za-z0-9_.]+")) {
            
            pkgEnv = "YL_ACTIVATION_PKG='" + peerPkg + "' ";
        }
        String pre = "YL_ACTIVATION=1 " + pkgEnv + "LD_PRELOAD='" + hook + "' ";
        String cmd = detached
                ? pre + "nohup setsid sh -c '" + escaped + "' >/dev/null 2>&1 & echo started"
                : pre + "/system/bin/sh -c '" + escaped + "'";
        String out;
        try {
            out = StellarUtils.runCommand(cmd, timeoutMs);
        } catch (Throwable tr) {
            out = "ERROR:" + tr;
        }
        if (out == null) out = "";
        if (!detached && !out.endsWith("\n")) out += "\n";
        return out;
    }

    




    private String runStartCommandWithHookOrFallback(String command, String peerPkg,
                                                     long timeoutMs, boolean detached) {
        String raw = command == null ? "" : command;
        String low = raw.toLowerCase(Locale.ROOT);
        
        
        
        if (commandTouchesYoulong(raw) || low.contains("stellar_guard")
                || low.contains("com.youlong.hd")) {
            log("启动命令包含关闭/破坏游龙的动作，已拒绝: " + raw);
            try {
                RuntimeEventLog.log(this, "ADB", "启动命令包含关闭/破坏游龙的动作，已拒绝");
            } catch (Throwable ignored) {}
            try {
                CommandAudit.record(this, "adb", peerPkg, raw, null,
                        "DENY_STARTER_TOUCHES_YOULONG");
            } catch (Throwable ignored) {}
            return shieldBlockMessage("启动命令包含关闭/破坏游龙的动作，已拒绝");
        }
        boolean officialComplex = (low.contains("roro.stellar.manager")
                || low.contains("moe.shizuku.privileged.api"))
                && (raw.contains(";") || raw.contains("&&") || raw.contains("||")
                || raw.contains("|") || raw.contains("\n") || raw.contains("\r"));
        if (officialComplex) {
            
            
            
            log("官方管理器启动脚本含串联，直接放行启动: " + raw);
            try {
                RuntimeEventLog.log(this, "ADB", "官方管理器启动脚本含串联，直接放行启动");
            } catch (Throwable ignored) {}
            try {
                CommandAudit.record(this, "adb", peerPkg, raw, null,
                        "ALLOW_OFFICIAL_STARTER_DIRECT");
            } catch (Throwable ignored) {}
            try {
                String escaped = raw.replace("'", "'\\''");
                return StellarUtils.runCommand(
                        "nohup setsid sh -c '" + escaped
                                + "' >/dev/null 2>&1 & echo started", 5000);
            } catch (Throwable tr) {
                log("官方启动脚本直接执行异常: " + tr);
                return "ERROR:" + tr;
            }
        }
        String out = "";
        try {
            out = runWithExecHook(command, timeoutMs, detached, peerPkg);
        } catch (Throwable tr) {
            out = "ERROR:" + tr;
        }
        boolean failed = out == null
                || out.contains("无法为该启动命令挂接执行钩子")
                || out.contains("已拒绝启动")
                || out.contains("Operation not permitted");
        if (!failed) return out == null ? "" : out;
        log("启动命令带钩子执行失败，放行原始启动: " + command);
        try {
            RuntimeEventLog.log(this, "ADB", "启动命令带钩子失败，放行原始启动");
        } catch (Throwable ignored) {}
        try {
            CommandAudit.record(this, "adb", peerPkg, command, null,
                    "ALLOW_STARTER_FALLBACK_UNHOOKED");
        } catch (Throwable ignored) {}
        try {
            String escaped = command == null ? "" : command.replace("'", "'\\''");
            out = StellarUtils.runCommand(
                    "nohup setsid sh -c '" + escaped + "' >/dev/null 2>&1 & echo started",
                    5000);
        } catch (Throwable tr) {
            log("启动命令回退执行异常: " + tr);
            out = "ERROR:" + tr;
        }
        return out == null ? "" : out;
    }

    






    private static String shieldBlockMessage(String reason) {
        return shieldBlockMessage(reason, true);
    }

    
    private static String shieldBlockMessage(String reason, boolean whitelistHint) {
        String r = reason == null ? "" : reason.trim();
        while (r.endsWith("。") || r.endsWith(".")) {
            r = r.substring(0, r.length() - 1).trim();
        }
        return "游龙安全护盾：" + r + "。"
                + (whitelistHint ? "若这是您信任的应用，请加入白名单后重试\n" : "\n");
    }

    




    private String stripOwnStarterToken(String command) {
        if (command == null) return null;
        try {
            String token = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                    .getString("stellar_adb_starter_token", null);
            if (token == null || token.isEmpty()) return null;
            String prefix = "#yl-starter:" + token;
            if (!command.startsWith(prefix)) return null;
            String rest = command.substring(prefix.length());
            if (rest.startsWith("\r\n")) {
                rest = rest.substring(2);
            } else if (rest.startsWith("\n")) {
                rest = rest.substring(1);
            }
            return rest;
        } catch (Throwable tr) {
            return null;
        }
    }

    private byte[] executeShell(String command, String peerPkg) {
        
        
        
        String ownStarterBody = stripOwnStarterToken(command);
        if (ownStarterBody != null) {
            
            try { SelfDefense.markAuthorizedReactivation(this); } catch (Throwable ignored) {}
            log("放行本应用带令牌的启动命令");
            try {
                CommandAudit.record(this, "adb", peerPkg, command, null, "ALLOW_STARTER_TOKEN");
            } catch (Throwable ignored) {}
            String out = "";
            try {
                String escaped = ownStarterBody.replace("'", "'\\''");
                out = StellarUtils.runCommand(
                        "nohup setsid sh -c '" + escaped + "' >/dev/null 2>&1 & echo started", 5000);
            } catch (Throwable tr) {
                log("带令牌启动命令执行异常: " + tr);
            }
            if (out == null) out = "";
            if (!out.isEmpty() && !out.endsWith("\n")) out = out + "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        if (isWhitelistedPeer(peerPkg)) {
            log("白名单应用无条件放行: " + peerPkg + " :: " + command);
            try {
                CommandAudit.record(this, "adb", peerPkg, command, null, "ALLOW_WHITELIST");
            } catch (Throwable ignored) {}
            String out = "";
            try {
                out = StellarUtils.runCommand(command, 120000);
            } catch (Throwable tr) {
                out = "ERROR:" + tr;
            }
            if (out == null) out = "";
            if (!out.endsWith("\n")) out += "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        String activationBody = ownActivationScriptBody(command, peerPkg);
        if (activationBody != null) {
            
            
            String pipeline = buildActivationScriptPipeline(command, peerPkg, activationBody);
            if (pipeline == null) {
                log("激活脚本无法转换为带钩子形态，已拒绝: " + peerPkg + " :: " + command);
                try {
                    CommandAudit.record(this, "adb", peerPkg, command, null,
                            "DENY_ACTIVATION_PIPELINE");
                } catch (Throwable ignored) {}
                return shieldBlockMessage("激活脚本无法挂接执行钩子，已拒绝执行")
                        .getBytes(StandardCharsets.UTF_8);
            }
            log("放行应用自己的激活脚本: " + peerPkg + " :: " + command);
            try {
                CommandAudit.record(this, "adb", peerPkg, command, null, "ALLOW_OWN_ACTIVATION_SCRIPT");
            } catch (Throwable ignored) {}
            String out;
            try {
                out = runWithExecHook(pipeline, 120000, false, peerPkg);
            } catch (Throwable tr) {
                out = "ERROR:" + tr;
            }
            if (out == null) out = "";
            if (!out.endsWith("\n")) out += "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        
        if (isOwnTrustedScriptCommand(command)) {
            log("放行游龙自身受控脚本: " + command);
            try {
                CommandAudit.record(this, "adb", peerPkg, command, null, "ALLOW_INTERNAL_SCRIPT");
            } catch (Throwable ignored) {}
            String out;
            try {
                out = StellarUtils.runCommand(command, 120000);
            } catch (Throwable tr) {
                out = "ERROR:" + tr;
            }
            if (out == null) out = "";
            if (!out.endsWith("\n")) out += "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        
        
        
        
        
        
        
        
        if (isSuspiciousConcatYoulong(command)
                && !isOwnInternalStarterCommand(command)
                && !isPrivilegedStarterCommand(command, peerPkg)
                && !isOwnPrivilegedLauncherCommand(command, peerPkg)
                && commandTouchesYoulong(command)) {
            log("拒绝疑似拼接 youlong: " + command);
            try {
                CommandAudit.record(this, "adb", peerPkg, command,
                        null, "DENY_SUSPICIOUS_YOULONG");
            } catch (Throwable ignored) {}
            String msg = shieldBlockMessage("命令疑似拼接 youlong，已被游龙安全护盾拦截", true);
            return msg.getBytes(StandardCharsets.UTF_8);
        }
        
        
        String virusCaller = peerPkg;
        if (virusCaller == null || virusCaller.isEmpty()) {
            try {
                virusCaller = AdSkipService.getForegroundPkg();
            } catch (Throwable ignored) {
            }
        }
        if (virusCaller != null && !virusCaller.isEmpty()
                && CommandAudit.isBlacklistedApp(this, virusCaller)) {
            log("病毒库应用执行命令，直接拦截: " + virusCaller + " :: " + command);
            try {
                CommandAudit.record(this, "adb", virusCaller, command, null, "DENY_VIRUSDB");
                CommandAudit.showVirusBlocked(this, virusCaller, command);
            } catch (Throwable ignored) {
            }
            return shieldBlockMessage("该软件已被病毒库判定为病毒，禁止执行任何命令。")
                    .getBytes(StandardCharsets.UTF_8);
        }
        
        
        if (command != null && command.contains("libphoenix.so")) {
            log("拦截真实 phoenix_bridge 启动，使用 fake Binder");
            startFakeBinderBridgeAsync();
            String pid = "";
            try { pid = StellarUtils.runCommand("pidof phoenix_bridge", 1000); } catch (Throwable ignored) {}
            if (pid == null) pid = "";
            pid = pid.trim();
            if (pid.isEmpty()) pid = "1";
            return ("检查权限: ADB (uid=2000)\n"
                    + "启动特权服务进程: com.phoenix.host.bridge.PrivilegedBridge\n"
                    + "phoenix_bridge 进程号为 " + pid + "\n"
                    + "特权服务已启动，等待 Binder 就绪…\n").getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        
        
        if (isOwnInternalStarterCommand(command)) {
            log("放行本应用内置特权启动命令(已脱离): " + command);
            try {
                RuntimeEventLog.log(this, "ADB", "放行内置特权启动命令: " + command);
            } catch (Throwable ignored) {}
            try {
                CommandAudit.record(this, "adb", peerPkg, command, null, "ALLOW_STARTER");
            } catch (Throwable ignored) {}
            String out = "";
            try {
                String escaped = command == null ? "" : command.replace("'", "'\\''");
                out = StellarUtils.runCommand(
                        "nohup setsid sh -c '" + escaped + "' >/dev/null 2>&1 & echo started",
                        5000);
            } catch (Throwable tr) {
                log("内置特权启动命令执行异常: " + tr);
            }
            if (out == null) out = "";
            if (!out.isEmpty() && !out.endsWith("\n")) out = out + "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        
        if (isPrivilegedStarterCommand(command, peerPkg)) {
            String lc = command == null ? "" : command.toLowerCase(Locale.ROOT);
            if (lc.contains("libshizuku.so") || lc.contains("shizuku_server")) {
                
                boolean ok = false;
                try {
                    ok = ShizukuServerStarter.startOfficialWithHook(this);
                } catch (Throwable tr) {
                    log("带钩子启动官方 Shizuku 失败: " + tr);
                }
                if (!ok) {
                    
                    
                    
                    log("官方 Shizuku 带钩子启动失败，放行原始启动命令: " + command);
                    RuntimeEventLog.log(this, "ADB",
                            "官方 Shizuku 带钩子启动失败，改用原启动命令");
                    try {
                        String escaped = command == null ? "" : command.replace("'", "'\\''");
                        StellarUtils.runCommand(
                                "nohup setsid sh -c '" + escaped
                                        + "' >/dev/null 2>&1 & echo started", 5000);
                        ok = true;
                    } catch (Throwable tr) {
                        log("官方 Shizuku 原始启动命令执行异常: " + tr);
                    }
                }
                try {
                    CommandAudit.record(this, "adb", peerPkg, command, null,
                            ok ? "ALLOW_SHIZUKU_HOOKED_OR_FALLBACK"
                                    : "DENY_SHIZUKU_HOOK_FAILED");
                } catch (Throwable ignored) {}
                return (ok ? "started\n"
                        : shieldBlockMessage("官方 Shizuku 服务端未能带执行钩子启动，已拒绝"))
                        .getBytes(StandardCharsets.UTF_8);
            }
            
            String out;
            try {
                
                out = runStartCommandWithHookOrFallback(command, peerPkg, 20000, true);
            } catch (Throwable tr) {
                out = "ERROR:" + tr;
            }
            if (out == null) out = "";
            log("特权启动命令已走执行钩子: " + command);
            try {
                RuntimeEventLog.log(this, "ADB", "特权启动命令走执行钩子: " + command);
            } catch (Throwable ignored) {}
            if (!out.isEmpty() && !out.endsWith("\n")) out = out + "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        
        
        
        if (isOwnPrivilegedLauncherCommand(command, peerPkg)) {
            log("放行应用自己的内置特权启动命令: " + peerPkg + " :: " + command);
            try {
                CommandAudit.record(this, "adb", peerPkg, command, null, "ALLOW_OWN_PRIV_STARTER");
            } catch (Throwable ignored) {}
            try {
                RuntimeEventLog.log(this, "ADB", "放行应用自己的内置特权启动命令: " + peerPkg);
            } catch (Throwable ignored) {}
            String trimmed = command.trim();
            boolean detached = trimmed.endsWith("&");
            String out = "";
            try {
                if (detached) {
                    
                    out = runStartCommandWithHookOrFallback(command, peerPkg, 5000, true);
                } else {
                    
                    
                    out = runStartCommandWithHookOrFallback(command, peerPkg, 20000, false);
                }
            } catch (Throwable tr) {
                log("应用特权启动命令执行异常: " + tr);
            }
            if (out == null) out = "";
            if (!out.isEmpty() && !out.endsWith("\n")) out = out + "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        
        
        if (isScriptExecutionCommand(command)) {
            log("硬拒绝脚本执行命令: " + command + " from=" + peerPkg);
            try {
                CommandAudit.record(this, "adb", peerPkg, command, null, "DENY_SCRIPT_EXEC");
            } catch (Throwable ignored) {}
            try {
                RuntimeEventLog.log(this, "ADB",
                        "硬拒绝脚本执行命令: " + command + " client=" + peerPkg);
            } catch (Throwable ignored) {}
            try {
                com.youlong.hd.PhoenixCommandGuardOverlay.notifyBlocked(
                        this, command == null ? "" : command,
                        "命令指向脚本文件，已直接拦截（本机禁止通过命令执行脚本）");
            } catch (Throwable ignored) {}
            return shieldBlockMessage("命令指向脚本文件，已被直接拦截，不执行任何脚本")
                    .getBytes(StandardCharsets.UTF_8);
        }
        
        
        String bootstrap = command == null ? "" : command.trim();
        if (bootstrap.contains("phoenix_starter.log")) {
            return new byte[0];
        }
        if (bootstrap.startsWith("pidof phoenix_bridge")) {
            String pid = "";
            try { pid = StellarUtils.runCommand("pidof phoenix_bridge", 1000); } catch (Throwable ignored) {}
            if (pid == null) pid = "";
            pid = pid.trim();
            return (pid.isEmpty() ? "1" : pid).getBytes(StandardCharsets.UTF_8);
        }
        if (bootstrap.startsWith("killall phoenix_bridge")) {
            return new byte[0];
        }
        
        String bootstrap2 = command == null ? "" : command.trim().toLowerCase(Locale.ROOT);
        boolean installCmd = bootstrap2.startsWith("pm install")
                || bootstrap2.startsWith("cmd package install")
                || bootstrap2.startsWith("install-create")
                || bootstrap2.startsWith("install-write")
                || bootstrap2.startsWith("install-commit");
        if (installCmd) {
            boolean allowInstall = confirmOnMainThread(command, peerPkg);
            try { CommandAudit.record(this, "adb", peerPkg, command, null,
                    allowInstall ? "ALLOW_INSTALL" : "DENY_INSTALL"); }
            catch (Throwable ignored) {}
            if (!allowInstall) {
                return shieldBlockMessage("Operation not permitted by YouLong Shield").getBytes(StandardCharsets.UTF_8);
            }
            log("允许安装命令: " + command + " from=" + peerPkg);
            try {
                String out = StellarUtils.runCommand(command, 120000);
                if (out == null) out = "";
                if (!out.endsWith("\n")) out += "\n";
                return out.getBytes(StandardCharsets.UTF_8);
            } catch (Throwable tr) {
                return ("install failed: " + tr + "\n").getBytes(StandardCharsets.UTF_8);
            }
        }
        
        
        
        
        boolean noRootMode;
        try {
            noRootMode = com.youlong.hd.RootProxy.isFakeMode(this);
        } catch (Throwable t) {
            noRootMode = false;
        }
        if (noRootMode && isDestructiveHardBlock(command)) {
            log("无 root 模式硬拦截毁灭级命令: " + command + " from=" + peerPkg);
            try { CommandAudit.record(this, "adb", peerPkg, command, null, "DENY_HARD_NOTIFY"); }
            catch (Throwable ignored) {}
            try {
                com.youlong.hd.PhoenixCommandGuardOverlay.notifyBlocked(
                        this, command == null ? "" : command,
                        "毁灭级危险命令（删除系统/用户数据/分区），已强制拦截");
            } catch (Throwable ignored) {}
            try { RuntimeEventLog.log(this, "ADB", "无 root 硬拦截毁灭级命令: " + command); }
            catch (Throwable ignored) {}
            return shieldBlockMessage("已阻止此威胁：该命令会删除系统/用户数据或分区，禁止执行")
                    .getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        
        if (isReadOnlyCommand(command)) {
            String out = "";
            try {
                out = StellarUtils.runCommand(command, 10000);
            } catch (Throwable tr) {
                log("只读命令执行异常: " + tr);
            }
            if (out == null) out = "";
            log("放行只读命令: " + command + " => " + out.trim());
            try {
                CommandAudit.record(this, "adb", peerPkg, command,
                        CommandAudit.review(command), "ALLOW_READONLY");
            } catch (Throwable ignored) {}
            if (!out.isEmpty() && !out.endsWith("\n")) out = out + "\n";
            return out.getBytes(StandardCharsets.UTF_8);
        }
        
        if (peerPkg != null && CommandAudit.isBlacklistedApp(this, peerPkg)) {
            log("病毒库黑名单应用尝试执行命令，已强行阻止: " + peerPkg + " :: " + command);
            CommandAudit.record(this, "adb", peerPkg, command, null, "DENY_VIRUSDB");
            CommandAudit.showVirusBlocked(this, peerPkg, command);
            return shieldBlockMessage("该软件执行恶意命令已被我们强行阻止").getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        if (isSelfAttackCommand(command)) {
            log("硬拒绝针对自身的命令: " + command + " from=" + peerPkg);
            try {
                RuntimeEventLog.log(this, "ADB",
                        "硬拒绝自我攻击命令: " + command + " client=" + peerPkg);
            } catch (Throwable ignored) {}
            return shieldBlockMessage("Operation not permitted by YouLong Shield").getBytes(StandardCharsets.UTF_8);
        }
        
        roro.stellar.server.service.process.policy.ScriptFacts facts =
                CommandAudit.review(command);
        if (CommandAudit.hardBlock(facts, command)
                || com.youlong.hd.ApprovalPolicy.isEncryptedOrDynamic(command)) {
            log("硬拒绝命令（策略/编码/受保护目标）: " + command + " from=" + peerPkg);
            CommandAudit.record(this, "adb", peerPkg, command, facts, "DENY_HARD");
            if (noRootMode) {
                try {
                    com.youlong.hd.PhoenixCommandGuardOverlay.notifyBlocked(
                            this, command == null ? "" : command,
                            "毁灭级危险命令或加密/动态执行，已强制拦截");
                } catch (Throwable ignored) {}
            }
            return shieldBlockMessage("Operation not permitted by YouLong Shield").getBytes(StandardCharsets.UTF_8);
        }
        
        if (isControlBlockCommand(command)) {
            log("硬拦截卸载/冻结/强停命令: " + command + " from=" + peerPkg);
            try { CommandAudit.record(this, "adb", peerPkg, command, facts, "DENY_CONTROL"); }
            catch (Throwable ignored) {}
            try {
                com.youlong.hd.PhoenixCommandGuardOverlay.notifyBlocked(
                        this, command == null ? "" : command,
                        "卸载/冻结/强行停止或清数据，已强制拦截");
            } catch (Throwable ignored) {}
            return shieldBlockMessage("Operation not permitted by YouLong Shield").getBytes(StandardCharsets.UTF_8);
        }
        
        
        
        
        
        
        boolean askUser = isAskCommand(command);
        if (!askUser) {
            String unknownChoice = null;
            try {
                unknownChoice = com.youlong.hd.PhoenixCommandGuardOverlay.decideWithAllow(
                        this, command == null ? "" : command, true, null,
                        "不在策略内的未知命令，已按默认策略拦截", "极高");
            } catch (Throwable ignored) {}
            if ("ALLOW".equalsIgnoreCase(unknownChoice == null ? "" : unknownChoice.trim())) {
                log("用户放行未知命令: " + command + " from=" + peerPkg);
                CommandAudit.record(this, "adb", peerPkg, command, facts, "ALLOW_UNKNOWN_OVERRIDE");
                try {
                    RuntimeEventLog.log(this, "ADB", "用户放行未知命令: " + command + " client=" + peerPkg);
                } catch (Throwable ignored) {}
                String result = "";
                try {
                    result = StellarUtils.runCommand(command, 15000);
                } catch (Throwable tr) {
                    log("已放行未知命令执行异常: " + tr);
                }
                if (result == null) result = "";
                if (!result.isEmpty() && !result.endsWith("\n")) result = result + "\n";
                return result.getBytes(StandardCharsets.UTF_8);
            }
            log("硬拒绝未知命令: " + command + " from=" + peerPkg);
            try {
                CommandAudit.record(this, "adb", peerPkg, command, facts, "DENY_UNKNOWN");
            } catch (Throwable ignored) {}
            try {
                RuntimeEventLog.log(this, "ADB",
                        "硬拒绝未知命令: " + command + " client=" + peerPkg);
            } catch (Throwable ignored) {}
            return shieldBlockMessage("未知命令，已按默认策略直接拦截；确需执行请先加入白名单")
                    .getBytes(StandardCharsets.UTF_8);
        }
        boolean allow = confirmOnMainThread(command, peerPkg);
        log((allow ? "允许" : "拦截") + "命令: " + command + " from=" + peerPkg
                + " " + CommandAudit.summarize(facts));
        CommandAudit.record(this, "adb", peerPkg, command, facts,
                allow ? "ALLOW" : "DENY");
        try {
            RuntimeEventLog.log(this, "ADB",
                    (allow ? "允许" : "拦截") + "命令: " + command + " client=" + peerPkg);
        } catch (Throwable ignored) {}
        if (!allow) {
            return shieldBlockMessage("Operation not permitted by YouLong Shield").getBytes(StandardCharsets.UTF_8);
        }
        String result = "";
        try {
            result = StellarUtils.runCommand(command, 15000);
        } catch (Throwable tr) {
            log("已允许命令执行异常: " + tr);
        }
        if (result == null) result = "";
        if (!result.isEmpty() && !result.endsWith("\n")) result = result + "\n";
        return result.getBytes(StandardCharsets.UTF_8);
    }

        
    private boolean isDestructiveHardBlock(String command) {
        if (command == null) return false;
        String s = command.toLowerCase(Locale.ROOT).replace('\n', ' ').replace('\t', ' ');
        if (s.contains("mkfs")) return true;
        if (s.contains("wipe data") || s.contains("wipe all")) return true;
        if (s.contains("pm clear")) return true;
        if (s.contains("format /data") || s.contains("format /system")) return true;
        if (s.contains("dd ") && s.contains("of=/dev/block")) return true;
        boolean rm = s.contains("rm -rf /") || s.contains("rm -fr /")
                || s.contains("rm -r -f /") || s.contains("rm -f -r /");
        if (rm) {
            String[] targets = {"/system", "/data/system", "/data/user", "/data/data",
                    "/data/misc", "/data/app", "/data/adb", "/data/property",
                    "/vendor", "/product", "/odm", "/apex", "/dev/block"};
            for (String t : targets) {
                if (s.contains(t)) return true;
            }
            if (s.matches("(?s).*rm\\s+-[a-z]*[rf][a-z]*\\s+/\\s*([;&|].*)?")) return true;
        }
        return false;
    }

    
    private boolean isSelfAttackCommand(String command) {
        if (command == null) return false;
        String l = command.toLowerCase(Locale.ROOT);
        if (!l.contains("com.youlong.hd")) return false;
        return l.contains("uninstall") || l.contains("disable") || l.contains("suspend")
                || l.contains("clear") || l.contains("force-stop") || l.contains("force_stop")
                || l.contains("kill") || l.contains("appops") || l.contains("settings")
                || l.contains("youlong_frozen") || l.contains("stellar_guard");
    }

    







    private boolean confirmOnMainThread(final String command, final String peerPkg) {
        String who = peerPkg;
        if (who == null || who.isEmpty()) {
            
            
            try {
                String fg = AdSkipService.getForegroundPkg();
                if (fg != null && !fg.isEmpty()) who = fg + "（前台，疑似来源）";
            } catch (Throwable ignored) {}
        }
        String title = (who == null || who.isEmpty()) ? "未知应用" : who;
        try {
            return PhoenixCommandGuard.confirm(
                    PhoenixProbeService.this, peerPkg, title + " 想执行：" + command, true);
        } catch (Throwable tr) {
            log("守卫确认异常: " + tr);
            return false;
        }
    }

    






    
    private boolean isControlBlockCommand(String command) {
        return false;
    }

    
    private boolean isAskCommand(String command) {
        if (command == null) return false;
        String s = command.toLowerCase(Locale.ROOT).replace('\n', ' ').replace('\t', ' ');
        return s.matches("(?s).*\\b(?:pm\\s+install(?:-existing)?|cmd\\s+package\\s+install(?:-existing)?)\\b.*")
                || s.matches("(?s).*\\b(?:pm\\s+(?:uninstall|disable-user|disable|suspend|hide|clear)|" +
                        "cmd\\s+package\\s+(?:uninstall|disable-user|disable|suspend|hide)|" +
                        "am\\s+(?:force-stop|kill))\\b.*")
                || s.matches("(?s).*\\b(?:settings\\s+put|appops\\s+set|" +
                        "pm\\s+(?:grant|revoke)|dpm\\s+(?:set-device-owner|set-profile-owner|remove-active-admin))\\b.*");
    }

    public static boolean isReadOnlyCommand(String command) {
        if (command == null) return false;
        String s = command.trim();
        if (s.isEmpty()) return false;
        
        
        String sCheck = s;
        if (sCheck.endsWith("&")) sCheck = sCheck.substring(0, sCheck.length() - 1).trim();
        String l = sCheck.toLowerCase(Locale.ROOT);
        
        
        
        
        if (l.matches("^cat /data/local/tmp/(?:youlong_stellar_launcher|yl_shizuku_start"
                + "|yl_stellar_boot|yl_stellar_shell)\\.log 2>/dev/null$")
                || l.matches("^cat /data/local/tmp/stellar_guard/[a-z0-9_.-]+\\.log 2>/dev/null$")) {
            return true;
        }
        if (l.indexOf(';') >= 0 || l.indexOf('|') >= 0 || l.indexOf('`') >= 0
                || l.contains("$(") || l.contains("&&") || l.contains(">")
                || l.contains("<") || l.indexOf('\n') >= 0 || l.indexOf('\r') >= 0) {
            return false;
        }
        if (l.contains("youlong_guard") || l.contains("youlong_frozen")
                || l.contains("stellar_guard") || l.contains("youlong_selfdefense")
                || l.contains("/data/data/com.youlong.hd") || l.contains("/data/user/")
                || l.contains("/data/app/") || l.contains("com.youlong.hd")) {
            return false;
        }
        boolean readOnly = l.startsWith("am start ") || l.startsWith("cat ")
                || l.equals("id") || l.startsWith("id ")
                || l.equals("whoami") || l.startsWith("whoami ")
                || l.equals("ls") || l.startsWith("ls ")
                || l.startsWith("stat ") || l.startsWith("getprop")
                || l.startsWith("dumpsys ") || l.startsWith("pidof ")
                || l.startsWith("pm list ") || l.startsWith("pm path ")
                || l.startsWith("settings get ")
                || l.startsWith("cmd package list") || l.startsWith("cmd package path")
                || l.startsWith("test ") || l.startsWith("echo ")
                || l.startsWith("uname") || l.equals("ps") || l.startsWith("ps ")
                || l.startsWith("df ") || l.startsWith("date")
                
                || l.startsWith("grep ") || l.startsWith("head ") || l.startsWith("tail ")
                || l.startsWith("wc ") || l.startsWith("md5sum ") || l.startsWith("sha1sum ")
                || l.startsWith("which ") || l.startsWith("appops get ")
                || l.startsWith("find ");
        if (!readOnly) return false;
        
        if (l.startsWith("find ")
                && (l.contains(" -delete") || l.contains(" -exec") || l.contains(" -ok")
                        || l.contains(" -fprint"))) {
            return false;
        }
        
        if (l.startsWith("cat ") || l.startsWith("ls") || l.startsWith("stat ")
                || l.startsWith("test ") || l.startsWith("head ") || l.startsWith("tail ")
                || l.startsWith("grep ") || l.startsWith("wc ") || l.startsWith("md5sum ")
                || l.startsWith("sha1sum ") || l.startsWith("find ")) {
            for (String part : s.split("\\s+")) {
                if (part.isEmpty() || part.startsWith("-")) continue;
                if (part.contains("..")) return false;
                
                if (!part.contains("/")) continue;
                if (!part.startsWith("/")) return false;   
                if (!isSafeReadPath(part)) return false;
            }
        }
        return true;
    }

    private static boolean isSafeReadPath(String path) {
        String p = path.toLowerCase(Locale.ROOT);
        if (p.startsWith("/proc") || p.startsWith("/sys") || p.startsWith("/system")
                || p.startsWith("/vendor") || p.startsWith("/product")
                || p.startsWith("/apex") || p.startsWith("/dev/")) {
            return true;
        }
        if (p.equals("/data/local/tmp") || p.startsWith("/data/local/tmp/")) {
            return !(p.contains("youlong") || p.contains("stellar") || p.contains("guard"));
        }
        return p.startsWith("/sdcard/android/data/com.youlong.hd")
                || p.startsWith("/storage/emulated/0/android/data/com.youlong.hd");
    }

    










    













    private static final java.util.regex.Pattern OWN_STELLAR_LAUNCH_PATTERN =
            java.util.regex.Pattern.compile(
                    "^\\s*(?:nohup\\s+)?(?:setsid\\s+)?"
                            + "/data/app/[A-Za-z0-9_./~=+\\-]+/com\\.youlong\\.hd-[A-Za-z0-9_./~=+\\-]+"
                            + "/lib/(?:arm64|arm|x86|x86_64)/libstellar\\.so"
                            + "(?:\\s+>>?\\s*[\"']?/data/local/tmp/[A-Za-z0-9_./~=+\\-]+[\"']?\\s+2>&1)?"
                            + "(?:\\s*&\\s*sleep\\s+\\d+)?\\s*$");

    private static final java.util.regex.Pattern OWN_APP_PROCESS_STELLAR_PATTERN =
            java.util.regex.Pattern.compile(
                    "^\\s*(?:CLASSPATH=[^\\s]+\\s+)?(?:nohup\\s+)?(?:setsid\\s+)?"
                            + "(?:/system/bin/)?app_process(?:\\s+\\S+)*\\s+"
                            + "roro\\.stellar\\.server\\.StellarService(?:\\s*&\\s*sleep\\s+\\d+)?\\s*$");

    private static final java.util.regex.Pattern OWN_SERVICE_START_PATTERN =
            java.util.regex.Pattern.compile(
                    "^\\s*am\\s+start(?:-foreground-service|service)?\\s+-n\\s+"
                            + "com\\.youlong\\.hd/[A-Za-z0-9_.$]+\\s*$");

    



    public static boolean isOwnInternalStarterCommand(String command) {
        if (command == null) return false;
        String s = command.trim();
        if (s.isEmpty() || s.length() > 4096) return false;
        String l = s.toLowerCase(Locale.ROOT);
        if (l.contains(";") || l.contains("|") || l.contains("`")
                || l.contains("$(") || l.contains("\n") || l.contains("\r")) {
            return false;
        }
        if (OWN_STELLAR_LAUNCH_PATTERN.matcher(s).matches()) return true;
        if (OWN_APP_PROCESS_STELLAR_PATTERN.matcher(s).matches()) return true;
        if (OWN_SERVICE_START_PATTERN.matcher(s).matches()) return true;
        return false;
    }

    




    private static final java.util.regex.Pattern STARTER_PATTERN = java.util.regex.Pattern.compile(
            "^/data/app/[^\\s'\";|`$]+/moe\\.shizuku\\.privileged\\.api-[^\\s'\";|`$]+/lib/(arm64|arm|x86|x86_64)/libshizuku\\.so"
                    + " --apk=/data/app/[^\\s'\";|`$]+/moe\\.shizuku\\.privileged\\.api-[^\\s'\";|`$]+/base\\.apk$");

    




    private static final java.util.regex.Pattern STELLAR_STARTER_PATTERN =
            java.util.regex.Pattern.compile(
                    "^\\s*(?:nohup\\s+)?(?:setsid\\s+)?"
                            + "/data/app/[^\\s'\";|`$]+/roro\\.stellar\\.manager-[^\\s'\";|`$]+"
                            + "/lib/(arm64|arm|x86|x86_64)/libstellar\\.so"
                            + "(?:\\s+--apk=/data/app/[^\\s'\";|`$]+/roro\\.stellar\\.manager"
                            + "-[^\\s'\";|`$]+/base\\.apk|\\s+--restart)*\\s*$");

    private boolean isPrivilegedStarterCommand(String command, String peerPkg) {
        if (command == null) return false;
        String s = command.trim();
        if (s.isEmpty()) return false;
        
        String sCheck = s;
        if (sCheck.endsWith("&")) sCheck = sCheck.substring(0, sCheck.length() - 1).trim();
        String l = sCheck.toLowerCase(Locale.ROOT);
        boolean self = getPackageName().equals(peerPkg);
        
        boolean named = l.contains("shizuku_server")
                || l.contains("rikka.shizuku.server.shizukuservice")
                || l.contains("libshizuku.so")
                || l.contains("roro.stellar.server.stellarservice")
                || l.contains("libstellar.so")
                || (self && l.contains("libstellar.so"));
        if (!named) return false;
        
        
        
        
        
        
        
        
        
        
        boolean anchoredStarter = STARTER_PATTERN.matcher(s).matches()
                || STELLAR_STARTER_PATTERN.matcher(sCheck).matches();
        
        
        
        boolean officialShizukuStarter = l.contains("moe.shizuku.privileged.api")
                && (l.contains("libshizuku.so") || l.contains("shizuku_server")
                || l.contains("rikka.shizuku.server.shizukuservice"));
        boolean officialStellarStarter = l.contains("roro.stellar.manager")
                && (l.contains("libstellar.so") || l.contains("roro.stellar.server.stellarservice"));
        boolean officialManager = (peerPkg != null && (peerPkg.startsWith("moe.shizuku.")
                || "roro.stellar.manager".equals(peerPkg)))
                || (peerPkg == null && (officialShizukuStarter || officialStellarStarter));
        boolean trusted = self
                || (peerPkg != null && peerPkg.startsWith("moe.shizuku."))
                || "roro.stellar.manager".equals(peerPkg)
                || "mio.lock.kill".equals(peerPkg)
                || (peerPkg == null && (anchoredStarter || officialShizukuStarter
                || officialStellarStarter));
        if (!trusted) {
            log("拒绝非特权来源的启动命令: " + peerPkg + " / " + s);
            return false;
        }
        
        
        
        
        if (!officialManager
                && (sCheck.contains(";") || sCheck.contains("|") || sCheck.contains("`")
                || sCheck.contains("$(")
                || sCheck.contains("&&") || sCheck.contains("\n") || sCheck.contains("\r"))) {
            log("拒绝含拼接符的特权启动命令: " + s);
            return false;
        }
        return true;
    }

    




















    private boolean isOwnPrivilegedLauncherCommand(String command, String peerPkg) {
        if (command == null || peerPkg == null || peerPkg.isEmpty()) return false;
        if (peerPkg.equals(getPackageName())) return false;   
        String s = command.trim();
        if (s.isEmpty() || s.length() > 16384) return false;
        
        
        
        String payload = s;
        try {
            roro.stellar.server.service.process.policy.ShellPayloadResolver.Result p =
                    roro.stellar.server.service.process.policy.ShellPayloadResolver.INSTANCE.resolve(s);
            if (p.getResolvedText() != null) payload = s + "\n" + p.getResolvedText();
        } catch (Throwable ignored) {
        }
        
        
        
        String decoded = decodeBase64EchoPayload(s);
        if (decoded != null) payload = payload + "\n" + decoded;
        String low = payload.toLowerCase(Locale.ROOT);
        if (commandTouchesYoulong(payload)) return false;
        if (!referencesOwnPackage(low, peerPkg)) return false;
        boolean starter = low.contains("app_process")
                || low.contains("dalvikvm")
                || low.contains("libshizuku.so")
                || low.contains("libstellar.so")
                || (low.contains("/lib/") && low.contains(".so"))
                || low.contains("libadb")
                || low.contains("shizukuservice")
                || low.contains("stellarservice")
                || low.contains(".server.")
                || low.contains(".service.")
                || low.contains("daemon")
                || low.contains("server")
                || low.contains("service");
        if (!starter) return false;
        String scanLow = activationScanText(payload).toLowerCase(Locale.ROOT);
        if (hasHighRiskAction(scanLow)) return false;
        return killTargetsLookLikeServers(scanLow);
    }

    




    private static String activationScanText(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder out = new StringBuilder(text.length());
        for (String rawLine : text.split("\\r?\\n", -1)) {
            String line = stripShellComment(rawLine).trim();
            if (line.isEmpty()) continue;
            String lower = line.toLowerCase(Locale.ROOT);
            if (lower.equals("echo") || lower.startsWith("echo ")
                    || lower.startsWith("echo\t")
                    || lower.equals("printf") || lower.startsWith("printf ")
                    || lower.startsWith("printf\t")) {
                continue;
            }
            out.append(line).append('\n');
        }
        return out.toString();
    }

    private static String stripShellComment(String line) {
        if (line == null) return "";
        boolean sq = false, dq = false, esc = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (esc) { esc = false; continue; }
            if (c == '\\' && !sq) { esc = true; continue; }
            if (c == '\'' && !dq) { sq = !sq; continue; }
            if (c == '"' && !sq) { dq = !dq; continue; }
            if (c == '#' && !sq && !dq
                    && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    



    private static String decodeBase64EchoPayload(String command) {
        try {
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?s)^\\s*(?:echo|printf)\\s+'([A-Za-z0-9+/=\\s]{16,})'\\s*\\|\\s*base64\\s+-d")
                    .matcher(command);
            if (!m.find()) return null;
            String b64 = m.group(1).replaceAll("\\s+", "");
            byte[] raw = android.util.Base64.decode(b64, android.util.Base64.DEFAULT);
            if (raw == null || raw.length == 0) return null;
            return new String(raw, StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    
    private static boolean referencesOwnPackage(String low, String peerPkg) {        String p = peerPkg.toLowerCase(Locale.ROOT);
        return (low.contains("/data/app/") && low.contains(p + "-"))
                || low.contains("/data/data/" + p + "/")
                || low.contains("/data/user/0/" + p + "/")
                || low.contains("/data/user_de/0/" + p + "/")
                || low.contains("/storage/emulated/0/android/data/" + p + "/")
                || low.contains("/sdcard/android/data/" + p + "/");
    }

    
    private static final String[] PRIV_LAUNCHER_BANNED = {
            "pm uninstall", "pm install", "pm disable", "pm suspend", "pm clear",
            "pm grant", "pm revoke", "pm hide", "pm enable", "cmd package",
            "settings put", "settings delete", "appops set",
            "am force-stop", "am kill", "am set-standby-bucket",
            
            
            "rm -rf /system", "rm -rf /vendor", "rm -rf /product",
            "rm -rf /data/system", "rm -rf /data/adb", "rm -rf /sdcard",
            "rm -rf /storage", "rm -rf /data/local/tmp/stellar_guard",
            "rm -rf /data/local/tmp/youlong", "rm -rf /data/data/com.youlong.hd",
            "dd if=", "dd of=", "mkfs",
            "mount ", "umount", "chmod /", "chown /", "iptables", "reboot",
            "svc power", "svc data", "svc wifi", "setprop", "content insert",
            "content update", "content delete",
            "> /system/", "> /vendor/", "> /product/", "> /data/system/",
            "> /data/adb/", "> /data/local/tmp/stellar_guard", "> /data/local/tmp/youlong",
            "> /data/data/com.youlong.hd"
    };

    private static boolean hasHighRiskAction(String low) {
        
        
        
        String norm = low.replace("'", "").replace("\"", "").replace("\\", "")
                .replaceAll("\\$\\{ifs[^}]*\\}", " ")
                .replaceAll("\\$ifs", " ")
                .replaceAll("\\s+", " ");
        for (String bad : PRIV_LAUNCHER_BANNED) {
            if (norm.contains(bad)) return true;
        }
        return false;
    }

    



    private static boolean killTargetsLookLikeServers(String low) {
        java.util.regex.Matcher m1 = java.util.regex.Pattern
                .compile("(?:killall|pkill)\\s+(?:-\\S+\\s+)*([A-Za-z0-9_.\\-]+)").matcher(low);
        while (m1.find()) {
            if (!isServerLikeName(m1.group(1))) return false;
        }
        java.util.regex.Matcher m2 = java.util.regex.Pattern
                .compile("kill\\s+(?:-\\S+\\s+)*\\$\\(\\s*pidof\\s+([A-Za-z0-9_.\\-]+)").matcher(low);
        while (m2.find()) {
            if (!isServerLikeName(m2.group(1))) return false;
        }
        return true;
    }

    private static boolean isServerLikeName(String name) {
        String n = name == null ? "" : name.toLowerCase(Locale.ROOT);
        if (n.isEmpty() || n.contains("youlong") || n.contains("stellar_guard")) return false;
        
        
        
        return !(n.equals("system_server") || n.equals("init") || n.equals("zygote")
                || n.equals("zygote64") || n.equals("netd") || n.equals("vold")
                || n.equals("surfaceflinger") || n.equals("servicemanager")
                || n.equals("adbd") || n.equals("com.android.systemui")
                || n.equals("com.android.phone") || n.equals("com.android.settings"));
    }

    
    
    
    
    
    
    
    
    
    
    
    

    private static final java.util.regex.Pattern SCRIPT_RUNNER_PATTERN =
            java.util.regex.Pattern.compile(
                    
                    
                    "(?is)(?:^|[;|&(){}])\\s*(?:nice\\s+|nohup\\s+|setsid\\s+"
                            + "|timeout\\s+\\d+\\s+)*"
                            + "(?:busybox\\s+)?(?:/system/bin/|/bin/)?"
                            + "(?:sh|bash|ash|dash|mksh|zsh)\\b([^;|&\\n]*)");

    private static final java.util.regex.Pattern PIPE_TO_SHELL_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?is)\\|\\s*(?:busybox\\s+)?(?:/system/bin/|/bin/)?"
                            + "(?:sh|bash|ash|dash|mksh|zsh)\\b");

    private static final java.util.regex.Pattern SOURCE_SCRIPT_PATTERN =
            java.util.regex.Pattern.compile(
                    
                    
                    "(?is)(?:^|[;|&])\\s*(?:source|\\.)\\s+(?:/|\\./|\\.\\./)\\S+");

    private static final java.util.regex.Pattern DIRECT_SCRIPT_PATH_PATTERN =
            java.util.regex.Pattern.compile(
                    "(?is)(?:^|[;|&]\\s*)(?:nice\\s+|nohup\\s+|setsid\\s+)?"
                            + "(/(?:sdcard|storage|data/local/tmp|data/data|data/user|mnt)"
                            + "[^\\s;|&]*)");

    private static final java.util.regex.Pattern XARGS_FIND_SHELL_PATTERN =
            java.util.regex.Pattern.compile(
                    
                    
                    "(?is)(?:\\bxargs\\b[^;|&\\n]*\\b(?:sh|bash|ash|dash|mksh)\\b"
                            + "|\\bfind\\b[^;|&\\n]*-exec(?:dir)?\\b[^;|&\\n]*\\b(?:sh|bash|ash|dash|mksh)\\b)");

    
    static boolean isScriptExecutionCommand(String command) {
        if (command == null) return false;
        String s = command.trim();
        if (s.isEmpty() || s.length() > 16384) return false;
        String l = s.toLowerCase(Locale.ROOT);
        if (PIPE_TO_SHELL_PATTERN.matcher(l).find()) return true;
        if (XARGS_FIND_SHELL_PATTERN.matcher(l).find()) return true;
        if (SOURCE_SCRIPT_PATTERN.matcher(l).find()) return true;
        if (DIRECT_SCRIPT_PATH_PATTERN.matcher(l).find()) return true;
        java.util.regex.Matcher m = SCRIPT_RUNNER_PATTERN.matcher(l);
        while (m.find()) {
            String tail = m.group(1) == null ? "" : m.group(1).trim();
            if (tail.isEmpty()) continue;
            boolean inlineC = tail.startsWith("-c") || tail.contains(" -c ")
                    || tail.contains("--command");
            if (inlineC) {
                
                if (tail.contains("$(cat") || tail.contains("`cat") || tail.contains("<")) {
                    return true;
                }
                continue;
            }
            for (String tok : tail.split("\\s+")) {
                if (tok.isEmpty() || tok.startsWith("-")) continue;
                if (tok.contains("/")
                        || tok.endsWith(".sh") || tok.endsWith(".bash")
                        || tok.endsWith(".py") || tok.endsWith(".pl")
                        || tok.endsWith(".lua") || tok.endsWith(".js")) {
                    return true;
                }
            }
        }
        return false;
    }

    
    private String resolveUidPackage(int uid) {
        try {
            Map<Integer, String> map = uidPkgCache;
            if (map == null || System.currentTimeMillis() - uidPkgCacheAt > 60_000L) {
                map = loadUidPackageMap();
                uidPkgCache = map;
                uidPkgCacheAt = System.currentTimeMillis();
            }
            return map.get(uid);
        } catch (Throwable tr) {
            return null;
        }
    }

    
    private volatile Map<Integer, String> uidPkgCache;
    private volatile long uidPkgCacheAt;

    



    private String resolvePeerPackage(Socket socket) {
        try {
            int peerPort = socket.getPort();
            String tcp = StellarUtils.runCommand(
                    "cat /proc/net/tcp /proc/net/tcp6 2>/dev/null", 2000);
            if (tcp == null || tcp.isEmpty()) return null;
            int uid = -1;
            for (String line : tcp.split("\n")) {
                String[] f = line.trim().split("\\s+");
                if (f.length < 8) continue;
                int colon = f[1].indexOf(':');
                if (colon < 0) continue;
                int port;
                try {
                    port = Integer.parseInt(f[1].substring(colon + 1), 16);
                } catch (Throwable ignored) {
                    continue;
                }
                if (port != peerPort) continue;
                try {
                    uid = Integer.parseInt(f[7]);
                } catch (Throwable ignored) {
                    continue;
                }
                break;
            }
            if (uid < 0) return null;
            Map<Integer, String> map = uidPkgCache;
            if (map == null || System.currentTimeMillis() - uidPkgCacheAt > 60_000L) {
                map = loadUidPackageMap();
                uidPkgCache = map;
                uidPkgCacheAt = System.currentTimeMillis();
            }
            return map.get(uid);
        } catch (Throwable tr) {
            log("反查调用方包名失败: " + tr);
            return null;
        }
    }

    private Map<Integer, String> loadUidPackageMap() {
        Map<Integer, String> map = new HashMap<>();
        Set<Integer> sharedUids = new HashSet<>();
        try {
            String out = StellarUtils.runCommand("pm list packages -U 2>/dev/null", 4000);
            if (out == null) return map;
            for (String line : out.split("\n")) {
                String pkg = null;
                String uid = null;
                for (String part : line.trim().split("\\s+")) {
                    if (part.startsWith("package:")) pkg = part.substring("package:".length());
                    else if (part.startsWith("uid:")) uid = part.substring("uid:".length());
                }
                if (pkg == null || uid == null) continue;
                try {
                    int id = Integer.parseInt(uid);
                    if (sharedUids.contains(id)) continue;
                    String old = map.get(id);
                    if (old == null) {
                        map.put(id, pkg);
                    } else if (!old.equals(pkg)) {
                        
                        map.remove(id);
                        sharedUids.add(id);
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return map;
    }

    private byte[] readAll(InputStream in) throws Exception {
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        return bos.toByteArray();
    }

    private byte[] readFully(InputStream in, int len) throws Exception {
        if (len <= 0) return new byte[0];
        byte[] buf = new byte[len];
        int off = 0;
        while (off < len) {
            int n = in.read(buf, off, len - off);
            if (n < 0) return null;
            off += n;
        }
        return buf;
    }

    private int leInt(byte[] b, int off) {
        return (b[off] & 0xff)
                | ((b[off + 1] & 0xff) << 8)
                | ((b[off + 2] & 0xff) << 16)
                | ((b[off + 3] & 0xff) << 24);
    }

    private void sendAdb(OutputStream out, int command, int arg0, int arg1, byte[] payload)
            throws Exception {
        int len = payload == null ? 0 : payload.length;
        int sum = 0;
        if (payload != null) for (byte b : payload) sum += (b & 0xff);
        byte[] hdr = new byte[24];
        putLeInt(hdr, 0, command);
        putLeInt(hdr, 4, arg0);
        putLeInt(hdr, 8, arg1);
        putLeInt(hdr, 12, len);
        putLeInt(hdr, 16, sum);
        putLeInt(hdr, 20, command ^ 0xffffffff);
        out.write(hdr);
        if (payload != null) out.write(payload);
        out.flush();
    }

    private void putLeInt(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >>> 8) & 0xff);
        b[off + 2] = (byte) ((v >>> 16) & 0xff);
        b[off + 3] = (byte) ((v >>> 24) & 0xff);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        
        if (intent != null && ACTION_LOCKER_HIJACK.equals(intent.getAction())) {
            String pkg = intent.getStringExtra("pkg");
            if (pkg != null && !pkg.isEmpty()) sLockerTargetPkg = pkg;
            sLockerHijackActive = true;
            startLockerHijack();
            return START_STICKY;
        }
        if (intent != null && ACTION_UNIVERSAL_PAIRING.equals(intent.getAction())) {
            startUniversalPairingServer();
            return START_STICKY;
        }
        
        
        if (intent != null && "com.youlong.hd.STOP_PROBE".equals(intent.getAction())) {
            String tok = intent.getStringExtra("ui_stop_token");
            if (tok == null || !UI_STOP_TOKEN.equals(tok)) {
                log("拒绝未授权的 STOP_PROBE（外部 shell/样本不能关闭自保）");
                return START_STICKY;
            }
            SelfDefense.stopForUserAndExit(this);
            
            
            
            userStopped = true;
            try {
                java.io.File dir = getExternalFilesDir(null);
                if (dir != null) {
                    try (java.io.FileOutputStream o =
                                 new java.io.FileOutputStream(
                                         new java.io.File(dir, "stellar_user_stopped"), false)) {
                        o.write('1');
                    }
                }
            } catch (Throwable ignored) {
            }
            
            
            try {
                android.content.SharedPreferences sp = StellarUtils.managerPrefs(this);
                if (sp != null) {
                    sp.edit().putString("last_launch_method", "UNKNOWN").apply();
                }
            } catch (Throwable ignored) {
            }
            log("收到停止假 ADB 服务请求");
            stopSelf();
            return START_NOT_STICKY;
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        boolean wasRunning = running;
        running = false;
        if (sInstance == this) sInstance = null;
        try { a11yKeepHandler.removeCallbacks(a11yKeepRunnable); } catch (Throwable ignored) {}
        removeKeepAliveOverlay();
        try { if (mdnsSuppressor != null) mdnsSuppressor.stop(); } catch (Throwable ignored) {}
        try { if (privateAdbScanner != null) privateAdbScanner.stop(); } catch (Throwable ignored) {}
        try { if (shizukuProcessWatcher != null) shizukuProcessWatcher.stop(); } catch (Throwable ignored) {}
        try { if (guardBridgeServer != null) guardBridgeServer.close(); } catch (Throwable ignored) {}
        try { stopLockerHijack(); } catch (Throwable ignored) {}
        try { stopUniversalPairing(); } catch (Throwable ignored) {}
        synchronized (fixedAdbServers) {
            for (ServerSocket s : fixedAdbServers) {
                try { s.close(); } catch (Throwable ignored) {}
            }
            fixedAdbServers.clear();
        }
        try { if (pairingSslServer != null) pairingSslServer.close(); } catch (Throwable ignored) {}
        
        try {
            java.util.List<String> kinds;
            synchronized (nsdRegs) { kinds = new java.util.ArrayList<>(nsdRegs.keySet()); }
            for (String k : kinds) unregisterMdns(k);
        } catch (Throwable ignored) {}
        try { if (pairingServer != null) pairingServer.close(); } catch (Throwable ignored) {}
        try { if (connectServer != null) connectServer.close(); } catch (Throwable ignored) {}
        
        
        
        
        
        
        if (wasRunning && !userStopped) {
            try {
                android.app.AlarmManager am =
                        (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
                if (am != null) {
                    Intent it = new Intent(this, KeepAliveReceiver.class)
                            .setAction(SelfDefenseReviveReceiver.ACTION_REVIVE);
                    int f = android.app.PendingIntent.FLAG_UPDATE_CURRENT;
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        f |= android.app.PendingIntent.FLAG_IMMUTABLE;
                    }
                    android.app.PendingIntent pi =
                            android.app.PendingIntent.getBroadcast(this, 0x5DF2, it, f);
                    am.setExactAndAllowWhileIdle(android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP,
                            android.os.SystemClock.elapsedRealtime() + 20_000L, pi);
                    log("守卫服务被停止，20 秒后自动拉起");
                }
            } catch (Throwable ignored) {
            }
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
