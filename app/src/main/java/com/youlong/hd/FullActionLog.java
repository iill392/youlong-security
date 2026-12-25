// 业务逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Process;
import android.util.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;











public final class FullActionLog {

    private static final String TAG = "FullActionLog";
    private static final String FILE_NAME = "full_startup.log";
    private static final long MAX_BYTES = 8L * 1024 * 1024;
    private static final Object LOCK = new Object();
    
    private static final ExecutorService LOG_WRITER =
            Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "full-action-log");
                t.setDaemon(true);
                return t;
            });
    private static final SimpleDateFormat TIME_FMT =
            new SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.CHINA);

    private static volatile String sProcessRole = null;

    private FullActionLog() {
    }

    public static File file(Context context) {
        if (context == null) return new File("/sdcard/Android/data/com.youlong.hd/files/" + FILE_NAME);
        File dir = context.getExternalFilesDir(null);
        if (dir == null) dir = context.getFilesDir();
        return new File(dir, FILE_NAME);
    }

    
    public static void log(Context context, String source, String action) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            Thread thread = Thread.currentThread();
            String line = "[" + now() + "] ["
                    + Process.myPid() + "/" + Process.myTid() + "/" + thread.getName() + "] [APP-"
                    + processRole(app) + "/" + source + "] " + action;
            final Context target = app;
            LOG_WRITER.execute(() -> append(target, line));
            Log.i(TAG, line);
        } catch (Throwable ignored) {
        }
    }

    public static void log(Context context, String source, String action, Throwable tr) {
        log(context, source, action + " | EX=" + (tr == null ? "null" : tr.toString()));
    }

    
    public static String processRole(Context context) {
        String role = sProcessRole;
        if (role != null) return role;
        String proc = null;
        try (BufferedReader br = new BufferedReader(new FileReader("/proc/self/cmdline"))) {
            proc = br.readLine();
            if (proc != null) {
                int nul = proc.indexOf('\0');
                if (nul >= 0) proc = proc.substring(0, nul);
                proc = proc.trim();
            }
        } catch (Throwable ignored) {
        }
        String pkg = context == null ? "" : context.getPackageName();
        if (proc == null || proc.isEmpty()) role = "?";
        else if (proc.equals(pkg)) role = "main";
        else if (proc.endsWith(":guard")) role = "guard";
        else if (proc.startsWith(pkg + ":")) role = proc.substring(pkg.length() + 1);
        else role = proc;
        sProcessRole = role;
        return role;
    }

    
    public static String buildFullLog(Context context) {
        StringBuilder sb = new StringBuilder(64 * 1024);
        try {
            SimpleDateFormat fmt = new SimpleDateFormat(
                    "yyyy-MM-dd HH:mm:ss.SSS", Locale.US);
            sb.append("========== 游龙安全护盾 · 完整日志 ==========\n");
            sb.append("导出时间: ").append(fmt.format(new Date())).append('\n');
            try {
                PackageInfo pi = context.getPackageManager()
                        .getPackageInfo(context.getPackageName(), 0);
                sb.append("版本: ").append(pi.versionName)
                        .append(" (").append(pi.versionCode).append(")\n");
            } catch (Throwable ignored) {
            }
            sb.append("进程: ").append(Process.myPid())
                    .append("  角色: ").append(processRole(context))
                    .append("  设备: ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                    .append("  Android ").append(Build.VERSION.RELEASE)
                    .append(" (SDK ").append(Build.VERSION.SDK_INT).append(")\n");
            SharedPreferences prefs = context.getSharedPreferences(
                    "shield_prefs", Context.MODE_PRIVATE);
            sb.append("状态: 模式=").append(prefs.getString("shield_mode", "basic"))
                    .append(" 实时守护=").append(prefs.getBoolean("protect_on", false))
                    .append(" 音量触发=").append(prefs.getBoolean("volume_trigger_on", false))
                    .append(" 摇一摇=").append(prefs.getBoolean("shake_trigger_on", false))
                    .append(" 自动拦截=").append(prefs.getBoolean("auto_block_on", true))
                    .append(" 权限管理引擎=").append(A11yKeepAlive.enabled(context))
                    .append('\n');

            File dir = context.getExternalFilesDir(null);
            if (dir == null) dir = context.getFilesDir();
            appendSection(sb, "full_startup.log",
                    new File(dir, FILE_NAME), 3 * 1024 * 1024);
            appendSection(sb, "runtime_events.log",
                    new File(dir, "runtime_events.log"), 1024 * 1024);
            appendSection(sb, "stellar_launcher.log",
                    new File(dir, "stellar_launcher.log"), 512 * 1024);

            sb.append("\n===== 运行轨迹 / 崩溃（CrashLogger）=====\n");
            try {
                sb.append(CrashLogger.buildDiagnostics(context));
            } catch (Throwable tr) {
                sb.append("（读取失败：").append(tr).append("）\n");
            }
        } catch (Throwable tr) {
            sb.append("（组装完整日志失败：").append(tr).append("）\n");
        }
        return sb.toString();
    }

    private static void appendSection(StringBuilder sb, String title, File f, int maxBytes) {
        sb.append("\n===== ").append(title).append(" =====\n");
        try {
            if (f == null || !f.isFile()) {
                sb.append("（暂无此文件：")
                        .append(f == null ? "null" : f.getAbsolutePath())
                        .append("）\n");
                return;
            }
            sb.append(readFileTail(f, maxBytes)).append('\n');
        } catch (Throwable tr) {
            sb.append("（读取失败：").append(tr).append("）\n");
        }
    }

    
    public static String readTail(Context context, int maxBytes) {
        File f = file(context);
        return readFileTail(f, maxBytes);
    }

    public static String readFileTail(File f, int maxBytes) {
        if (f == null || !f.isFile() || maxBytes <= 0) return "";
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "r")) {
            long len = raf.length();
            long start = Math.max(0L, len - maxBytes);
            raf.seek(start);
            byte[] buf = new byte[(int) (len - start)];
            raf.readFully(buf);
            String text = new String(buf, StandardCharsets.UTF_8);
            if (start > 0) {
                int nl = text.indexOf('\n');
                if (nl >= 0) text = text.substring(nl + 1);
                text = "...（日志过大，仅保留最后 " + maxBytes + " 字节）\n" + text;
            }
            return text;
        } catch (Throwable tr) {
            return "（读取失败：" + tr + "）\n";
        }
    }

    private static String now() {
        synchronized (TIME_FMT) {
            return TIME_FMT.format(new Date());
        }
    }

    private static void append(Context context, String line) {
        synchronized (LOCK) {
            try {
                File f = file(context);
                File parent = f.getParentFile();
                if (parent != null && !parent.exists()) parent.mkdirs();
                if (f.isFile() && f.length() > MAX_BYTES) {
                    File old = new File(parent, FILE_NAME + ".1");
                    if (old.exists()) old.delete();
                    f.renameTo(old);
                }
                try (FileOutputStream out = new FileOutputStream(f, true)) {
                    out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                }
            } catch (Throwable tr) {
                Log.w(TAG, "写完整动作日志失败", tr);
            }
        }
    }
}
