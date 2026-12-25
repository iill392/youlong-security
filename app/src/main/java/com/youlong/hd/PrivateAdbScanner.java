// 特权逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import java.io.File;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;



















public final class PrivateAdbScanner {

    private static final String TAG = "PrivateAdbScanner";

    
    private static final long UID_CACHE_TTL_MS = 300_000L;
    
    private static final long DEX_READ_LIMIT = 12L * 1024L * 1024L;

    private final Context context;
    private volatile boolean running;
    private Thread thread;
    private int scanCycles = 0;

    
    private volatile Map<Integer, String> uidCache;
    private volatile long uidCacheAt = 0L;

    






    private final Map<String, long[]> apkScanMemo = new HashMap<>();

    
    private final Set<String> reported = new HashSet<>();

    public PrivateAdbScanner(Context context) {
        this.context = context.getApplicationContext();
    }

    public void start() {
        if (running) return;
        running = true;
        thread = new Thread(() -> {
            long lastProcessScanAt = 0L;
            long lastPackageScanAt = 0L;
            while (running) {
                boolean screenOn = true;
                try {
                    screenOn = ScreenState.isScreenOn(context);
                    scanOnce();
                    long now = System.currentTimeMillis();
                    
                    if (now - lastProcessScanAt >= (screenOn ? 60_000L : 300_000L)) {
                        lastProcessScanAt = now;
                        scanProcesses();
                    }
                    
                    if (now - lastPackageScanAt >= (screenOn ? 120_000L : 600_000L)) {
                        lastPackageScanAt = now;
                        scanPackages();
                    }
                    scanCycles++;
                } catch (Throwable tr) {
                    Log.w(TAG, "scan 异常", tr);
                }
                try {
                    Thread.sleep(screenOn ? 15_000L : 60_000L);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "youlong-private-adb-scan");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    


    private void onDetected(String pkg, String reason) {
        if (pkg == null || pkg.isEmpty()) return;
        String key = pkg + "|" + reason;
        if (!reported.add(key)) return;
        String msg = "检测到私有 ADB 特征: " + pkg + " (" + reason + ")";
        Log.w(TAG, msg);
        RuntimeEventLog.log(context, "PRIVADB", msg);
        if (reason != null && reason.contains("libadb-shell")) {
            try { VirusAutoScanner.scanPackage(context, pkg); } catch (Throwable ignored) {}
            try {
                if (looksLikeLockerFamily(pkg)) VirusAutoScanner.forceLockerHijack(context, pkg);
            } catch (Throwable ignored) {}
        }
    }

    
    private boolean looksLikeLockerFamily(String pkg) {
        return isLockerFamilyApk(context, pkg);
    }

    public static boolean isLockerFamilyApk(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return false;
        ZipFile zip = null;
        try {
            ApplicationInfo ai = ctx.getPackageManager().getApplicationInfo(pkg, 0);
            zip = new ZipFile(ai.sourceDir);
            boolean killFast = false, sweep = false, a11yBlock = false;
            boolean hunt = false, huntKeeper = false, suppress = false;
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if (!n.startsWith("assets/bin/")) continue;
                String b = n.substring("assets/bin/".length()).toLowerCase(Locale.US);
                if (b.equals("kill_fast") || b.equals("kill_fast.sh")) killFast = true;
                if (b.equals("sweep") || b.equals("sweep.sh")) sweep = true;
                if (b.equals("a11y_block") || b.equals("a11y_block.sh")) a11yBlock = true;
                if (b.equals("hunt") || b.equals("hunt.sh")) hunt = true;
                if (b.equals("hunt_keeper") || b.equals("hunt_keeper.sh")) huntKeeper = true;
                if (b.equals("suppress") || b.equals("suppress.sh")) suppress = true;
            }
            return killFast || sweep || a11yBlock || (hunt && huntKeeper && suppress);
        } catch (Throwable ignored) {
            return false;
        } finally {
            try { if (zip != null) zip.close(); } catch (Throwable ignored) {}
        }
    }

    private void scanOnce() {
        if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) return;

        Map<Integer, String> uidToPackage = loadUidPackages();
        String tcp = StellarUtils.runCommand(
                "cat /proc/net/tcp /proc/net/tcp6 2>/dev/null", 2000);
        if (tcp == null || tcp.isEmpty()) return;

        int probes = 0;
        String[] lines = tcp.split("\n");
        for (String line : lines) {
            if (probes >= 16) break;
            String[] f = line.trim().split("\\s+");
            if (f.length < 8) continue;
            try {
                
                int st = Integer.parseInt(f[3], 16);
                if (st != 0x0A) continue; 
                String local = f[1];
                int colon = local.indexOf(':');
                if (colon < 0) continue;
                String addr = local.substring(0, colon);
                int port = Integer.parseInt(local.substring(colon + 1), 16);
                if (port <= 0 || port > 65535) continue;
                if (!isLocalOrWildcard(addr)) continue;
                int uid = Integer.parseInt(f[7]);
                if (uid < 10000) continue;               
                if (uid == context.getApplicationInfo().uid) continue; 
                String pkg = uidToPackage.get(uid);
                if (pkg == null || pkg.isEmpty()) continue;
                if (isProtectedPackage(pkg)) continue;

                
                probes++;
                if (looksLikeAdb(port)) {
                    onDetected(pkg, "私有 ADB server 端口 " + port);
                }
            } catch (Throwable ignored) {}
        }
    }

    





    private void scanProcesses() {
        if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) return;
        try {
            Map<Integer, String> uidToPackage = loadUidPackages();
            String out = StellarUtils.runCommand(
                    "ps -A -o PID,PPID,UID,NAME,ARGS 2>/dev/null", 2500);
            if (out == null || out.isEmpty()) return;
            String[] lines = out.split("\n");
            Map<Integer, Integer> ppidMap = new HashMap<>();
            for (String line : lines) {
                String[] f = line.trim().split("\\s+", 5);
                if (f.length < 5) continue;
                try {
                    int pid = Integer.parseInt(f[0]);
                    int ppid = Integer.parseInt(f[1]);
                    ppidMap.put(pid, ppid);
                    int uid = Integer.parseInt(f[2]);
                    if (uid < 10000) continue;
                    if (uid == context.getApplicationInfo().uid) continue;
                    String name = f[3];
                    String args = f[4].toLowerCase(Locale.US);
                    String blob = (name + " " + args).toLowerCase(Locale.US);
                    boolean risky = blob.contains("phoenix_bridge")
                            || blob.contains("libphoenix")
                            || blob.contains("adbd")
                            || blob.contains("libadb")
                            || blob.contains("app_process");
                    if (!risky) continue;
                    String pkg = uidToPackage.get(uid);
                    if (pkg == null || pkg.isEmpty() || isProtectedPackage(pkg)) continue;
                    Log.w(TAG, "发现可疑 App 子进程: " + pkg + " pid=" + pid
                            + " ppid=" + ppid + " cmd=" + f[3] + " " + f[4]);
                    onDetected(pkg, "子进程 " + f[3]);
                } catch (Throwable ignored) {}
            }
        } catch (Throwable tr) {
            Log.w(TAG, "进程扫描异常", tr);
        }
    }

    private void scanPackages() {
        if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) return;
        try {
            PackageManager pm = context.getPackageManager();
            java.util.List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            for (ApplicationInfo ai : apps) {
                if (ai == null || ai.packageName == null) continue;
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                if (ai.uid < 10000) continue;
                String pkg = ai.packageName;
                if (pkg.equals(context.getPackageName()) || isProtectedPackage(pkg)) continue;
                String path = ai.sourceDir;
                if (path == null || path.isEmpty()) continue;

                
                File apkFile = new File(path);
                long size = apkFile.length();
                long mtime = apkFile.lastModified();
                long[] memo = apkScanMemo.get(path);
                if (memo != null && memo[0] == size && memo[1] == mtime) {
                    if (memo[2] > 0) {
                        onDetected(pkg, "APK 特征 " + apkReasonName((int) memo[2]));
                    }
                    continue;
                }

                int code = highRiskApkReasonCode(path);
                apkScanMemo.put(path, new long[]{size, mtime, code});
                if (code > 0) {
                    onDetected(pkg, "APK 特征 " + apkReasonName(code));
                }
            }
            
            if (apkScanMemo.size() > 512) apkScanMemo.clear();
        } catch (Throwable tr) {
            Log.w(TAG, "静态扫描异常", tr);
        }
    }

    
    private static String apkReasonName(int code) {
        switch (code) {
            case 1: return "libphoenix";
            case 2: return "libadbd";
            case 3: return "IPrivileged-phoenix";
            case 4: return "NshellBridgeProvider";
            case 5: return "shizuku";
            case 6: return "libadb-shell";
            default: return "";
        }
    }

    
    private static final byte[][] DEX_NEEDLES = {
            "com.phoenix.host.bridge.IPrivileged".getBytes(StandardCharsets.US_ASCII),
            "phoenix.bridge".getBytes(StandardCharsets.US_ASCII),
            "com.phoenix.nshell.bridge".getBytes(StandardCharsets.US_ASCII),
            "NshellBridgeProvider".getBytes(StandardCharsets.US_ASCII),
            "rikka.shizuku".getBytes(StandardCharsets.US_ASCII),
            "adb shell".getBytes(StandardCharsets.US_ASCII),
            "CNXN".getBytes(StandardCharsets.US_ASCII)
    };
    private static final int N_BRIDGE = 0, N_PHOENIX = 1, N_NSHELL = 2,
            N_NSHELL_PROVIDER = 3, N_SHIZUKU = 4, N_ADBSHELL = 5, N_CNXN = 6;
    private static final int ALL_NEEDLES_MASK = (1 << DEX_NEEDLES.length) - 1;
    private static final int MAX_NEEDLE_LEN;

    static {
        int m = 1;
        for (byte[] n : DEX_NEEDLES) m = Math.max(m, n.length);
        MAX_NEEDLE_LEN = m;
    }

    






    private int highRiskApkReasonCode(String apkPath) {
        ZipFile zip = null;
        try {
            File f = new File(apkPath);
            if (!f.canRead() || f.length() > 180L * 1024L * 1024L) return 0;
            zip = new ZipFile(apkPath);
            boolean libPhoenix = false, libAdbd = false, libShizuku = false, libAdb = false;
            int mask = 0;
            Enumeration<? extends ZipEntry> en = zip.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName();
                if (name.startsWith("lib/")) {
                    String n = name.toLowerCase(Locale.US);
                    if (n.contains("libphoenix")) libPhoenix = true;
                    if (n.contains("libadbd")) libAdbd = true;
                    if (n.contains("libshizuku")) libShizuku = true;
                    if (n.contains("libadb")) libAdb = true;
                } else if (name.startsWith("classes") && name.endsWith(".dex")) {
                    mask = scanDexStream(zip, e, mask);
                    if (mask == ALL_NEEDLES_MASK) break;
                }
            }
            boolean phoenixBridge = has(mask, N_BRIDGE) && has(mask, N_PHOENIX);
            boolean nshellBridge = has(mask, N_NSHELL) && has(mask, N_NSHELL_PROVIDER);
            boolean shizuku = has(mask, N_SHIZUKU) && libShizuku;
            boolean embeddedAdb = libAdb && (has(mask, N_ADBSHELL) || has(mask, N_CNXN));
            if (libPhoenix) return 1;
            if (libAdbd) return 2;
            if (phoenixBridge) return 3;
            if (nshellBridge) return 4;
            if (shizuku) return 5;
            if (embeddedAdb) return 6;
        } catch (Throwable ignored) {
        } finally {
            try { if (zip != null) zip.close(); } catch (Throwable ignored) {}
        }
        return 0;
    }

    
    private int scanDexStream(ZipFile zip, ZipEntry e, int mask) {
        byte[] buf = new byte[256 * 1024];
        int carry = 0;
        long total = 0L;
        try (InputStream in = zip.getInputStream(e)) {
            while (mask != ALL_NEEDLES_MASK) {
                int n = in.read(buf, carry, buf.length - carry);
                if (n <= 0) break;
                int len = carry + n;
                total += n;
                mask = matchNeedles(buf, len, mask);
                carry = Math.min(MAX_NEEDLE_LEN - 1, len);
                if (carry > 0) System.arraycopy(buf, len - carry, buf, 0, carry);
                if (total >= DEX_READ_LIMIT) break;
            }
        } catch (Throwable ignored) {
        }
        return mask;
    }

    private static boolean has(int mask, int bit) {
        return (mask & (1 << bit)) != 0;
    }

    private static int matchNeedles(byte[] buf, int len, int mask) {
        for (int i = 0; i < DEX_NEEDLES.length; i++) {
            if ((mask & (1 << i)) != 0) continue;
            if (indexOf(buf, len, DEX_NEEDLES[i]) >= 0) mask |= 1 << i;
        }
        return mask;
    }

    
    private static int indexOf(byte[] buf, int len, byte[] needle) {
        if (needle.length == 0 || len < needle.length) return -1;
        int last = len - needle.length;
        byte first = needle[0];
        outer:
        for (int i = 0; i <= last; i++) {
            if (buf[i] != first) continue;
            for (int j = 1; j < needle.length; j++) {
                if (buf[i + j] != needle[j]) continue outer;
            }
            return i;
        }
        return -1;
    }

    




    private Map<Integer, String> loadUidPackages() {
        Map<Integer, String> cached = uidCache;
        long now = System.currentTimeMillis();
        if (cached != null && now - uidCacheAt < UID_CACHE_TTL_MS) return cached;
        Map<Integer, String> map = new HashMap<>();
        String out = StellarUtils.runCommand("pm list packages -U 2>/dev/null", 3000);
        if (out == null || out.isEmpty() || out.startsWith("ERROR:")) {
            return cached != null ? cached : map;
        }
        for (String line : out.split("\n")) {
            
            String p = null, u = null;
            int pi = line.indexOf("package:");
            int ui = line.indexOf("uid:");
            if (pi >= 0) p = line.substring(pi + 8).trim();
            if (ui >= 0) u = line.substring(ui + 4).trim();
            if (p == null || u == null) continue;
            int sp = p.indexOf(' ');
            if (sp >= 0) p = p.substring(0, sp);
            try {
                map.put(Integer.parseInt(u), p);
            } catch (Throwable ignored) {}
        }
        if (!map.isEmpty()) {
            uidCache = map;
            uidCacheAt = now;
        }
        return map;
    }

    private boolean isProtectedPackage(String pkg) {
        return "com.youlong.hd".equals(pkg)
                || pkg.startsWith("com.youlong.")
                || pkg.startsWith("com.android.")
                || pkg.equals("android");
    }

    private boolean isLocalOrWildcard(String hexAddr) {
        String a = hexAddr.toUpperCase(Locale.US);
        return a.equals("0100007F")          
                || a.equals("00000000")      
                || a.equals("00000000000000000000000001000000") 
                || a.equals("00000000000000000000000000000000") 
                
                || a.endsWith("0100007F")
                || a.endsWith("00000000");
    }

    
    private boolean looksLikeAdb(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", port), 700);
            s.setSoTimeout(900);
            byte[] payload = "host::".getBytes(StandardCharsets.UTF_8);
            ByteBuffer bb = ByteBuffer.allocate(24 + payload.length).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(0x4E584E43); 
            bb.putInt(0x01000000);
            bb.putInt(4096);
            bb.putInt(payload.length);
            bb.putInt(0);
            bb.putInt(0x4E584E43 ^ 0xFFFFFFFF);
            bb.put(payload);
            s.getOutputStream().write(bb.array());
            s.getOutputStream().flush();
            byte[] head = new byte[24];
            int off = 0;
            while (off < 24) {
                int n = s.getInputStream().read(head, off, 24 - off);
                if (n <= 0) break;
                off += n;
            }
            if (off < 4) return false;
            String cmd = new String(head, 0, 4, StandardCharsets.US_ASCII);
            return "CNXN".equals(cmd) || "AUTH".equals(cmd) || "STLS".equals(cmd);
        } catch (Throwable tr) {
            return false;
        }
    }
}
