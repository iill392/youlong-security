// 守护逻辑
package com.youlong.hd;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import java.util.Locale;

import roro.stellar.server.service.process.policy.ScriptFacts;







public final class PhoenixCommandGuard {

    private static final String PREFS = "phoenix_guard_prefs";

    




    private static boolean isTrustedManagerPkg(String pkg) {
        if (pkg == null) return false;
        return "roro.stellar.manager".equals(pkg)
                || "mio.lock.kill".equals(pkg)
                || "moe.shizuku.privileged.api".equals(pkg)
                || "com.youlong.hd".equals(pkg);
    }
    
    private static final String OUR_PACKAGE = "com.youlong.hd";

    private PhoenixCommandGuard() {}

    public static boolean confirm(Context context, String command, boolean dangerous) {
        return confirm(context, null, command, dangerous);
    }

    



    public static boolean confirm(Context context, String callerPkg, String command, boolean dangerous) {
        if (context == null) return false;

        
        String riskyScript = scriptRisk(context, command);
        if (riskyScript != null) {
            guardLog(context, "脚本内容拦截 " + riskyScript + " :: " + command);
            try {
                PhoenixCommandGuardOverlay.decide(context, command, true, null,
                        "脚本内容拦截", "极高");
            } catch (Throwable ignored) {
            }
            audit(context, null, command, "DENY_BLOCKED");
            return false;
        }

        
        

        final String pkg = resolvePkg(callerPkg, command);
        final String verb = verbOf(command);

        if (isTrustedManagerPkg(pkg)) {
            try {
                audit(context, pkg, command, "ALLOW_MANAGER");
            } catch (Throwable ignored) {
            }
            return true;
        }

        if (dangerous) {
            
            
            
            
            
            
            
            
            
            
            
            String fg = effectiveForeground();
            boolean background;
            String why;
            if (pkg == null) {
                background = fg == null || fg.isEmpty();
                why = background ? "发起方未归因且无前台窗口" : "发起方未归因";
            } else if (pkg.equals(OUR_PACKAGE)) {
                background = false;
                why = "发起方就是本应用";
            } else if (fg == null || fg.isEmpty()) {
                background = true;
                why = "取不到前台窗口(锁屏/切换中)";
            } else {
                background = !fg.equals(pkg);
                why = background ? "发起方在后台" : "发起方在前台";
            }

            
            
            guardLog(context, "命令审批 pkg=" + nz(pkg) + " fg=" + nz(fg)
                    + "（" + why + "）:: " + command);

            
        }

        String decision;
        try {
            decision = askViaActivity(context, command, dangerous);
            if (decision == null) {
                decision = dangerous
                        ? PhoenixCommandGuardOverlay.decideWithAllow(context, command, true,
                        null, "危险 ADB 命令", "极高")
                        : PhoenixCommandGuardOverlay.decide(context, command, false,
                        null, "", "");
            }
        } finally {
            if (dangerous) releasePopupSlot();
        }
        String upper = decision == null ? "" : decision.trim().toUpperCase(Locale.ROOT);

        if (upper.contains("ALWAYS_ALLOW")) {
            
            
            if (!ApprovalPolicy.sandboxAllowed(context)) return true;
            return "ALLOW".equals(SandboxOverlay.runCommandAndDecide(context, command));
        }
        boolean allow = upper.startsWith("ALLOW");
        
        if (allow && ApprovalPolicy.sandboxAllowed(context)) {
            allow = "ALLOW".equals(SandboxOverlay.runCommandAndDecide(context, command));
        }
        if (!allow && dangerous) {
            rememberDenied(pkg, verb);
            noteDenial(pkg, verb);
        }
        guardLog(context, "用户选择=" + (allow ? "允许" : "拒绝") + " pkg=" + nz(pkg)
                + " verb=" + verb + " :: " + command);
        return allow;
    }

    
    
    
    
    
    
    private static final Pattern SCRIPT_REF =
            Pattern.compile("(?i)([\\w./\\-]+\\.sh)");
    private static final Pattern SCRIPT_REF_QUOTED =
            Pattern.compile("(?i)['\"]([^'\"\\r\\n]+\\.sh)['\"]");
    private static final Pattern SCRIPT_REF_ABS =
            Pattern.compile("(?i)(/[^\\s;|&<>'\"`$(){}]+\\.[s][h])");
    private static final Pattern DANGEROUS_SCRIPT = Pattern.compile(
            "(?is)(rm\\s+-rf\\s+/(system|data|sdcard|storage|\\s|$)"
                    + "|mkfs\\s|dd\\s+if=.*of=/dev|reboot\\b|shutdown\\b"
                    + "|pm\\s+clear\\b|pm\\s+uninstall\\s+-k|wipe\\s+(data|all)"
                    + "|chmod\\s+-R\\s+777\\s+/|>\\s*/system/|format\\s+"
                    + "|base64\\s+-d\\s*\\|\\s*(sh|bash)"
                    + "|(curl|wget)[^\\n|]*\\|\\s*(sh|bash)"
                    + "|:?\\s*\\(\\s*\\)\\s*\\{\\s*:\\|:&)");
    private static final long MAX_SCRIPT = 1024L * 1024L;
    private static final ThreadLocal<Boolean> SCRIPT_READING = new ThreadLocal<>();
    private static final ThreadLocal<String> LAST_SCRIPT_PATH = new ThreadLocal<>();
    private static final String MARK_FOR_LARGE = "YLGUARD";

    private static String risk(String reason, String path) {
        LAST_SCRIPT_PATH.set(path);
        return reason;
    }

    
    static Set<String> scriptPaths(String command) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (command == null || command.isEmpty()) return out;
        Pattern[] pats = new Pattern[]{SCRIPT_REF_QUOTED, SCRIPT_REF_ABS, SCRIPT_REF};
        for (int i = 0; i < pats.length; i++) {
            Matcher m = pats[i].matcher(command);
            while (m.find()) {
                String path = m.group(1);
                if (path == null || path.isEmpty()) continue;
                
                
                if (i == 0 && !(path.startsWith("/") || path.startsWith("./")
                        || path.startsWith("../") || !path.contains(" "))) {
                    continue;
                }
                out.add(path);
            }
        }
        return out;
    }

    static String firstScriptPath(String command) {
        Set<String> all = scriptPaths(command);
        
        for (String p : all) {
            if (p.startsWith("/")) return p;
        }
        return all.isEmpty() ? null : all.iterator().next();
    }

    





    private static final Pattern SHELL_WRAPPER = Pattern.compile(
            "(?is)(^|[;|&]\\s*)(env|nohup|setsid|timeout|stdbuf|nice|ionice|xargs|find)\\b"
                    + "[^;|&\\n]*\\b(sh|bash|ash|dash|mksh)\\b");
    private static final Pattern SHELL_HAS_C = Pattern.compile(
            "(?s)(^|\\s)(-c|--command)(\\s|$)");

    static boolean isUnboundedShellWrapper(String command) {
        if (command == null || command.isEmpty()) return false;
        if (SHELL_HAS_C.matcher(command).find()) return false;
        if (command.matches("(?is).*\\.sh\\b.*")) return false;
        return SHELL_WRAPPER.matcher(command).find();
    }

    
    public static final class RootScriptReview {
        public final ScriptFacts facts;
        public final String content;
        public final boolean readable;
        public final boolean encrypted;
        RootScriptReview(ScriptFacts facts, String content, boolean readable, boolean encrypted) {
            this.facts = facts; this.content = content; this.readable = readable; this.encrypted = encrypted;
        }
    }

    private static final ThreadLocal<RootScriptReview> LAST_ROOT_SCRIPT = new ThreadLocal<>();

    
    public static RootScriptReview reviewRootScript(Context context, String command) {
        LAST_ROOT_SCRIPT.remove();
        try {
            String path = firstScriptPath(command);
            if (path == null) return null;
            File f = new File(path);
            byte[] data = null;
            if (f.isFile() && f.length() <= 1024L * 1024L) data = readLimited(f);
            if (data == null) {
                SCRIPT_READING.set(Boolean.TRUE);
                try {
                    String q = "'" + path.replace("'", "'\\''") + "'";
                    String b64 = StellarUtils.runCommand("base64 " + q + " 2>/dev/null", 5000);
                    if (b64 != null) {
                        StringBuilder sb = new StringBuilder();
                        for (String line : b64.split("\\n")) {
                            if (line.matches("^[A-Za-z0-9+/=]+$")) sb.append(line);
                        }
                        if (sb.length() > 0 && sb.length() <= 1024L * 1024L * 2) {
                            data = Base64.decode(sb.toString(), Base64.DEFAULT);
                        }
                    }
                } finally { SCRIPT_READING.remove(); }
            }
            if (data == null || data.length == 0) {
                RootScriptReview r = new RootScriptReview(null, "", false, true);
                LAST_ROOT_SCRIPT.set(r); return r;
            }
            for (byte b : data) if (b == 0) {
                RootScriptReview r = new RootScriptReview(null, "", true, true);
                LAST_ROOT_SCRIPT.set(r); return r;
            }
            String content = new String(data, StandardCharsets.UTF_8);
            ScriptFacts facts = CommandAudit.review(content);
            RootScriptReview r = new RootScriptReview(facts, content, true,
                    ApprovalPolicy.isEncryptedOrDynamic(content));
            LAST_ROOT_SCRIPT.set(r); return r;
        } catch (Throwable t) {
            RootScriptReview r = new RootScriptReview(null, "", false, true);
            LAST_ROOT_SCRIPT.set(r); return r;
        }
    }

    static RootScriptReview consumeRootScriptReview() {
        RootScriptReview r = LAST_ROOT_SCRIPT.get(); LAST_ROOT_SCRIPT.remove(); return r;
    }

    private static String scriptRisk(Context context, String command) {
        if (command == null || command.isEmpty()) return null;
        if (Boolean.TRUE.equals(SCRIPT_READING.get())) return null;
        Set<String> seen = new HashSet<>();
        for (String path : scriptPaths(command)) {
            if (path == null || path.isEmpty() || !seen.add(path)) continue;
            try {
                File f = new File(path);
                
                if (f.isFile() && f.length() > 1024L * 1024L) {
                    return risk("大文件脚本 " + path, path);
                }
                byte[] data = null;
                if (f.isFile() && f.length() > 0) {
                    data = readLimited(f);
                }
                if (data == null) {
                    
                    SCRIPT_READING.set(Boolean.TRUE);
                    try {
                        
                        
                        String q = "'" + path.replace("'", "'\\''") + "'";
                        String b64 = StellarUtils.runCommand(
                                "base64 " + q + " 2>/dev/null", 5000);
                        if (b64 != null) {
                            StringBuilder sb = new StringBuilder();
                            for (String line : b64.split("\\n")) {
                                if (line.length() > 0 && line.matches("^[A-Za-z0-9+/=]+$")) {
                                    sb.append(line);
                                }
                            }
                            if (sb.length() > 0 && sb.length() <= MAX_SCRIPT * 2) {
                                data = Base64.decode(sb.toString(), Base64.DEFAULT);
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        SCRIPT_READING.remove();
                    }
                }
                if (data == null || data.length == 0) continue;
                for (byte b : data) {
                    if (b == 0) return risk("加密/二进制脚本 " + path, path);
                }
                String content = new String(data, StandardCharsets.UTF_8);
                if (content.contains(MARK_FOR_LARGE)) {
                    Matcher om = Pattern.compile("(?m)^ORIG=\"?([^\"\\r\\n]+)\"?\\s*$")
                            .matcher(content);
                    if (om.find()) {
                        File orig = new File(om.group(1).trim());
                        if (orig.isFile() && orig.length() > 1024L * 1024L) {
                            return risk("大文件脚本 " + path, path);
                        }
                    }
                }
                if (DANGEROUS_SCRIPT.matcher(content).find()) {
                    return risk("危险脚本内容 " + path, path);
                }
                ScriptFacts facts = CommandAudit.review(content);
                if (facts != null && (CommandAudit.hardBlock(facts, content)
                        || CommandAudit.isDangerous(facts))) {
                    return risk("危险脚本规则 " + path, path);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static byte[] readLimited(File f) {
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            long total = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                total += n;
                if (total > MAX_SCRIPT) {
                    int remain = (int) (MAX_SCRIPT - (total - n));
                    if (remain > 0) out.write(buf, 0, remain);
                    break;
                }
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private static String resolvePkg(String callerPkg, String command) {
        if (callerPkg != null) {
            String p = callerPkg.trim();
            if (!p.isEmpty() && !p.contains("疑似来源") && !"未知应用".equals(p)) return p;
        }
        String raw = command == null ? "" : command;
        int sep = raw.indexOf(" 想执行：");
        if (sep <= 0) return null;
        String p = cleanPkg(raw.substring(0, sep).trim());
        return p == null || p.isEmpty() ? null : p;
    }

    
    private static String cleanPkg(String p) {
        if (p == null) return null;
        String s = p.replace("（前台，疑似来源）", "").replace("(前台，疑似来源)", "")
                .replace("（疑似来源）", "").trim();
        if (s.isEmpty() || "未知应用".equals(s) || s.contains("疑似来源")) return null;
        return s;
    }

    private static boolean isSelfPackage(String pkg) {
        return pkg != null && pkg.equals(OUR_PACKAGE);
    }

    private static String nz(String s) {
        return s == null || s.isEmpty() ? "-" : s;
    }

    
    private static void guardLog(Context ctx, String msg) {
        try {
            RuntimeEventLog.log(ctx, "GUARD", msg);
        } catch (Throwable ignored) {}
    }

    







    private static String verbOf(String command) {
        String raw = rawCommand(command);
        String[] parts = raw.trim().toLowerCase(Locale.ROOT).split("\\s+");
        String base;
        if (parts.length == 0 || parts[0].isEmpty()) {
            base = "";
        } else if (parts.length == 1) {
            base = parts[0];
        } else {
            base = parts[0] + " " + parts[1];
        }
        return base + "#" + Integer.toHexString(raw.trim().hashCode());
    }

    private static final String TITLE_SEP = " 想执行：";

    




    private static String rawCommand(String command) {
        String raw = command == null ? "" : command;
        int sep = raw.indexOf(TITLE_SEP);
        if (sep < 0) return raw;
        return raw.substring(sep + TITLE_SEP.length());
    }

    



    private static String foregroundPackage() {
        String fg = resumedPackage();
        if (fg == null || fg.isEmpty()) {
            try { fg = AdSkipService.getForegroundPkg(); } catch (Throwable ignored) {}
        }
        return fg;
    }

    







    private static volatile String lastRealFg = null;

    private static String effectiveForeground() {
        String fg = foregroundPackage();
        if (fg != null && !fg.isEmpty() && !isSelfPackage(fg)) {
            lastRealFg = fg;
            return fg;
        }
        return lastRealFg;
    }

    
    private static volatile String resumedCache = null;
    private static volatile long resumedCacheAt = 0L;

    private static String resumedPackage() {
        long now = System.currentTimeMillis();
        if (now - resumedCacheAt < 2000L) return resumedCache;
        String pkg = null;
        try {
            
            
            
            
            
            String out = StellarUtils.runCommand(
                    "dumpsys window 2>/dev/null | grep 'mCurrentFocus=Window' | tail -1", 1500);
            if (out == null || !out.contains("/")) {
                out = StellarUtils.runCommand(
                        "dumpsys activity activities 2>/dev/null | grep -m1 mResumedActivity", 1500);
            }
            if (out != null) {
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("([A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+)/")
                        .matcher(out);
                if (m.find()) pkg = m.group(1);
            }
        } catch (Throwable ignored) {}
        resumedCache = pkg;
        resumedCacheAt = now;
        return pkg;
    }

    





    private static final java.util.ArrayDeque<Long> POPUP_TIMES = new java.util.ArrayDeque<>();
    private static final java.util.concurrent.atomic.AtomicBoolean POPUP_BUSY =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private static final long POPUP_MIN_GAP_MS = 5000L;
    private static final long POPUP_WINDOW_MS = 60_000L;
    private static final int POPUP_MAX_PER_WINDOW = 3;

    private static synchronized boolean acquirePopupSlot() {
        long now = System.currentTimeMillis();
        while (!POPUP_TIMES.isEmpty() && now - POPUP_TIMES.peekFirst() > POPUP_WINDOW_MS) {
            POPUP_TIMES.pollFirst();
        }
        if (POPUP_TIMES.size() >= POPUP_MAX_PER_WINDOW) return false;
        if (!POPUP_TIMES.isEmpty() && now - POPUP_TIMES.peekLast() < POPUP_MIN_GAP_MS) return false;
        if (!POPUP_BUSY.compareAndSet(false, true)) return false;
        POPUP_TIMES.addLast(now);
        return true;
    }

    private static void releasePopupSlot() {
        POPUP_BUSY.set(false);
    }

    private static void audit(Context ctx, String pkg, String command, String decision) {
        try {
            
            CommandAudit.record(ctx, "guard", pkg, rawCommand(command), null, decision);
        } catch (Throwable ignored) {}
    }

    






    private static void showBackgroundBlocked(Context context, String pkg, String command) {
        try {
            String label = "未知应用";
            if (pkg != null && !pkg.isEmpty()) {
                try {
                    label = String.valueOf(context.getPackageManager().getApplicationLabel(
                            context.getPackageManager().getApplicationInfo(pkg, 0)));
                } catch (Throwable ignored) {
                    label = pkg;
                }
            }
            boolean shown = CommandAudit.showBlockedNotice(context, pkg, rawCommand(command),
                    "在后台尝试执行危险命令，已被我们强行阻止。",
                    "high",
                    "后台自动执行的危险命令一律拦截；如确需执行，请打开该应用后重新操作。");
            guardLog(context, (shown ? "已提示后台拦截: " : "后台拦截提示被限流/延后: ") + label);
        } catch (Throwable tr) {
            guardLog(context, "后台拦截提示失败: " + tr);
        }
    }

    
    public static boolean isPopupInFlight() {
        return POPUP_BUSY.get();
    }

    





    
    private static boolean startGuardActivityViaA11y(Context context, long id,
                                                     String b64, String pkg, File reply) {
        try {
            android.content.Intent i = new android.content.Intent();
            i.setClassName("com.youlong.hd",
                    "roro.stellar.manager.authorization.CommandGuardActivity");
            i.putExtra("id", id);
            i.putExtra("kind", "confirm");
            i.putExtra("command_b64", b64);
            i.putExtra("packageName", pkg == null ? "" : pkg);
            i.putExtra("reason", "危险 ADB 命令");
            i.putExtra("riskLevel", "critical");
            i.putExtra("analysis", "极高风险：该命令不在安全策略内，已按默认策略直接拦截。");
            i.putExtra("phoenix_reply_path", reply.getAbsolutePath());
            return AdSkipService.startActivityFromA11y(i);
        } catch (Throwable t) {
            return false;
        }
    }

    private static String askViaActivity(Context context, String command, boolean dangerous) {
        File reply = null;
        try {
            File dir = context.getExternalFilesDir(null);
            if (dir == null) return null;
            long id = System.nanoTime();
            reply = new File(dir, "cmdguard_" + id + ".resp");
            if (reply.exists()) reply.delete();

            String pkg = "";
            String raw = command == null ? "" : command;
            int sep = raw.indexOf(TITLE_SEP);
            if (sep > 0) {
                
                
                String parsed = cleanPkg(raw.substring(0, sep).trim());
                if (parsed != null) pkg = parsed;
            }

            
            
            String body = rawCommand(command);
            String b64 = android.util.Base64.encodeToString(
                    body.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                    android.util.Base64.NO_WRAP);
            
            
            
            String cmd = "am start -f 0x34000000 -n com.youlong.hd/roro.stellar.manager.authorization.CommandGuardActivity"
                    + " --el id " + id
                    + " --es kind confirm"
                    + " --es command_b64 " + b64
                    + " --es packageName '" + pkg.replace("'", "") + "'"
                    + " --es reason '危险 ADB 命令'"
                    + (dangerous
                    ? " --es riskLevel 'critical' --es analysis '极高风险：该命令不在安全策略内，已按默认策略直接拦截。'"
                    : "")
                    + " --es phoenix_reply_path '" + reply.getAbsolutePath() + "'";
            boolean a11yStarted = false;
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                a11yStarted = startGuardActivityViaA11y(context, id, b64, pkg, reply);
                guardLog(context, "内置特权不可用，改用无障碍拉起确认框=" + a11yStarted);
                if (!a11yStarted) return null;
            } else {
                String out = StellarUtils.runCommand(cmd, 8000);
                guardLog(context, "拉起确认框: " + brief(out));
                if (out == null || out.startsWith("ERROR:")
                        || out.toLowerCase(Locale.ROOT).contains("error")
                        || out.contains("Exception")) {
                    Log.w("PhoenixCommandGuard", "Activity 弹窗拉起失败，回退无障碍: " + out);
                    a11yStarted = startGuardActivityViaA11y(context, id, b64, pkg, reply);
                    if (!a11yStarted) return null;
                }
            }

            
            
            long visibleDeadline = System.currentTimeMillis() + 2500L;
            boolean visible = false;
            while (System.currentTimeMillis() < visibleDeadline) {
                if (reply.exists() && reply.length() > 0) break;
                if (isGuardActivityVisible()) { visible = true; break; }
                try { Thread.sleep(250L); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (!visible && !(reply.exists() && reply.length() > 0)) {
                if (!a11yStarted) {
                    a11yStarted = startGuardActivityViaA11y(context, id, b64, pkg, reply);
                    guardLog(context, "Activity 不可见，尝试无障碍拉起确认框=" + a11yStarted);
                }
                long a11yDeadline = System.currentTimeMillis() + 2500L;
                while (a11yStarted && System.currentTimeMillis() < a11yDeadline) {
                    if (reply.exists() && reply.length() > 0) { visible = true; break; }
                    if (isGuardActivityVisible()) { visible = true; break; }
                    try { Thread.sleep(250L); } catch (InterruptedException e) {
                        Thread.currentThread().interrupt(); break;
                    }
                }
            }
            if (!visible && !(reply.exists() && reply.length() > 0)) {
                guardLog(context, "Activity 与无障碍均不可用，回退悬浮窗");
                Log.w("PhoenixCommandGuard", "Activity 与无障碍均不可用，回退悬浮窗");
                return null;
            }
            guardLog(context, "确认框已在前台，等待用户选择");
            long deadline = System.currentTimeMillis() + 60_000L;
            while (System.currentTimeMillis() < deadline) {
                if (reply.exists() && reply.length() > 0) {
                    String text;
                    try (java.io.BufferedReader br = new java.io.BufferedReader(
                            new java.io.FileReader(reply))) {
                        text = br.readLine();
                    }
                    reply.delete();
                    guardLog(context, "确认框答复=" + brief(text));
                    return text == null ? "" : text.trim();
                }
                try { Thread.sleep(150L); } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            guardLog(context, "等待确认框答复超时");
            Log.w("PhoenixCommandGuard", "Activity 弹窗等待超时");
        } catch (Throwable tr) {
            guardLog(context, "确认框异常: " + tr);
            Log.w("PhoenixCommandGuard", "Activity 弹窗异常", tr);
        } finally {
            try { if (reply != null) reply.delete(); } catch (Throwable ignored) {}
        }
        return null;
    }

    private static String brief(String s) {
        if (s == null) return "-";
        String t = s.replace('\n', ' ').trim();
        return t.length() > 120 ? t.substring(0, 120) + "…" : t;
    }

    
    private static boolean isGuardActivityVisible() {
        try {
            String out = StellarUtils.runCommand(
                    "dumpsys window 2>/dev/null | grep 'mCurrentFocus=Window' | tail -1", 1500);
            return out != null && out.contains("CommandGuardActivity");
        } catch (Throwable tr) {
            return false;
        }
    }

    
    private static final java.util.Map<String, Long> DENY_AT = new java.util.HashMap<>();
    private static final long DENY_GAP_MS = 5 * 60 * 1000L;

    private static String denyKey(String pkg, String verb) {
        return (pkg == null ? "" : pkg) + "|" + (verb == null ? "" : verb);
    }

    private static boolean recentlyDenied(String pkg, String verb) {
        synchronized (DENY_AT) {
            Long at = DENY_AT.get(denyKey(pkg, verb));
            return at != null && System.currentTimeMillis() - at < DENY_GAP_MS;
        }
    }

    private static void rememberDenied(String pkg, String verb) {
        synchronized (DENY_AT) {
            DENY_AT.put(denyKey(pkg, verb), System.currentTimeMillis());
            if (DENY_AT.size() > 200) DENY_AT.clear();
        }
    }

    




    private static final java.util.Map<String, long[]> DENY_HITS = new java.util.HashMap<>();
    private static final java.util.Map<String, Long> SILENT_UNTIL = new java.util.HashMap<>();
    private static final long CB_WINDOW_MS = 60_000L;
    private static final int CB_MAX = 3;
    private static final long CB_SILENT_MS = 10 * 60 * 1000L;

    private static void noteDenial(String pkg, String verb) {
        String key = denyKey(pkg, verb);
        long now = System.currentTimeMillis();
        synchronized (DENY_HITS) {
            long[] hit = DENY_HITS.get(key);
            if (hit == null || now - hit[1] > CB_WINDOW_MS) {
                hit = new long[]{1, now};
            } else {
                hit[0]++;
            }
            DENY_HITS.put(key, hit);
            if (hit[0] >= CB_MAX) {
                SILENT_UNTIL.put(key, now + CB_SILENT_MS);
                DENY_HITS.remove(key);
            }
            if (DENY_HITS.size() > 200) DENY_HITS.clear();
            if (SILENT_UNTIL.size() > 200) SILENT_UNTIL.clear();
        }
    }

    private static boolean silenced(String pkg, String verb) {
        String key = denyKey(pkg, verb);
        synchronized (DENY_HITS) {
            Long until = SILENT_UNTIL.get(key);
            if (until == null) return false;
            if (System.currentTimeMillis() > until) {
                SILENT_UNTIL.remove(key);
                return false;
            }
            return true;
        }
    }

    private static String keyFor(String command) {
        return "cmd_" + Integer.toHexString((command == null ? "" : command).hashCode());
    }

    private static boolean allowKey(Context context, String command) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return sp.getBoolean(keyFor(command), false);
        } catch (Throwable tr) {
            return false;
        }
    }

    private static void rememberAllow(Context context, String command) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putBoolean(keyFor(command), true).apply();
        } catch (Throwable ignored) {}
    }

    
    
    
    
    
    
    
    
    
    
    
    
    
    

    public static final String ALLOW = "ALLOW";
    public static final String ALWAYS_ALLOW = "ALWAYS_ALLOW";
    public static final String ALLOW_ONCE = "ALLOW_ONCE";
    public static final String DENY_USER = "DENY_USER";
    
    public static final String DENY_BLOCKED = "DENY_BLOCKED";
    public static final String DENY_TIMEOUT = "DENY_TIMEOUT";
    public static final String DENY_ORPHANED = "DENY_ORPHANED";
    public static final String NO_UI = "NO_UI";
    public static final String DENY_BUSY = "DENY_BUSY";
    public static final String DENY_RATE = "DENY_RATE";
    public static final String DENY_SILENCED = "DENY_SILENCED";
    public static final String DENY_DEDUP = "DENY_DEDUP";
    public static final String DENY_BACKGROUND = "DENY_BACKGROUND";
    public static final String DENY_VIRUSDB = "DENY_VIRUSDB";
    public static final String DENY_HARD = "DENY_HARD";
    
    public static final String ALLOW_PERSISTED = "ALLOW_PERSISTED";
    public static final String MODE_ROOT = "root";
    public static final String MODE_ADB = "adb";
    public static final String MODE_BINDER = "binder";
    public static final String MODE_UNKNOWN = "unknown";

    
    private static final String ROOT_KEY_PREFIX = "cmd_v4_";

    
    public static boolean isAllow(String verdict) {
        return ALLOW.equals(verdict) || ALWAYS_ALLOW.equals(verdict)
                || ALLOW_ONCE.equals(verdict) || ALLOW_PERSISTED.equals(verdict);
    }

    



    public static String normalizeMode(String mode) {
        if (mode == null) return MODE_UNKNOWN;
        String m = mode.trim().toLowerCase(Locale.ROOT);
        if (m.isEmpty()) return MODE_UNKNOWN;
        if ("shell".equals(m) || "exec".equals(m)) return MODE_ROOT;
        if (MODE_ROOT.equals(m)) return MODE_ROOT;
        if (MODE_ADB.equals(m)) return MODE_ADB;
        if (MODE_BINDER.equals(m)) return MODE_BINDER;
        return MODE_UNKNOWN;
    }

    
    public static String titlePkgOf(String command) {
        String raw = command == null ? "" : command;
        int sep = raw.indexOf(TITLE_SEP);
        if (sep <= 0) return "";
        String p = cleanPkg(raw.substring(0, sep).trim());
        return p == null ? "" : p;
    }

    



    public static String allowKey8(String pkg, String mode, String rawCmd) {
        if (pkg == null || pkg.isEmpty()) return null;
        try {
            String k = rootKeyFor(pkg, rawCmd);
            return k.length() >= 8 ? k.substring(k.length() - 8) : k;
        } catch (Throwable t) {
            return null;
        }
    }

    
    private static final java.util.regex.Pattern SELF_STELLAR_PATTERN =
            java.util.regex.Pattern.compile(
                    "^(?:nohup\\s+setsid\\s+)?" +
                    "/data/app/[A-Za-z0-9_~+./=-]+/lib/[A-Za-z0-9_~+./=-]+/libstellar\\.so" +
                    "(?:\\s+--restart)?$");

    private static final java.util.regex.Pattern SELF_CHID_PATTERN =
            java.util.regex.Pattern.compile(
                    "^/data/app/[A-Za-z0-9_~+./=-]+/lib/[A-Za-z0-9_~+./=-]+/libchid\\.so" +
                    "\\s+2000\\s+" +
                    "/data/app/[A-Za-z0-9_~+./=-]+/lib/[A-Za-z0-9_~+./=-]+/libstellar\\.so" +
                    "(?:\\s+--restart)?$");

    
    private static boolean isSelfStellarCommand(String cmd) {
        if (cmd == null) return false;
        String c = cmd.trim();
        if (c.isEmpty()) return false;
        return SELF_STELLAR_PATTERN.matcher(c).matches()
                || SELF_CHID_PATTERN.matcher(c).matches();
    }

    








    public static String confirmRoot(Context context, String callerPkg,
                                     String displayCommand, String execCommand,
                                     String reqId, ScriptFacts facts) {
        if (context == null) return NO_UI;
        final String attributed = (callerPkg == null || callerPkg.trim().isEmpty())
                ? null : callerPkg.trim();
        if (attributed != null && !PKG_RE.matcher(attributed).matches()) {
            
            
        }
        final String rawCmd = (execCommand != null && !execCommand.isEmpty())
                ? execCommand : rawCommand(displayCommand);
        
        if (isTrustedManagerPkg(attributed)) {
            auditRoot(context, attributed, rawCmd, displayCommand, "ALLOW_MANAGER", reqId, facts);
            return ALLOW;
        }
        
        if (isSelfStellarCommand(rawCmd)) {
            auditRoot(context, attributed, rawCmd, displayCommand,
                    ALLOW_PERSISTED, reqId, facts);
            return ALLOW;
        }
        final String verb = verbOf(rawCmd);
        final ScriptFacts factsEff = facts != null ? facts : CommandAudit.review(rawCmd);

        
        
        
        
        
        
        
        
        
        com.youlong.hd.warden.WardenOp op;
        try {
            op = com.youlong.hd.warden.OpClassifier.classify(rawCmd, factsEff);
        } catch (Throwable t) {
            op = null;
        }
        boolean hard = false;
        try {
            hard = CommandAudit.hardBlock(factsEff, rawCmd);
        } catch (Throwable ignored) {
        }
        if (hard && (op == null || !op.isDirectDeny())) {
            java.util.List<String> sig = new java.util.ArrayList<>();
            if (op != null) sig.addAll(op.signals);
            sig.add("命中硬拦截规则（策略篡改 / 编码动态执行 / 受保护目标）");
            op = new com.youlong.hd.warden.WardenOp("HARD_BLOCK",
                    com.youlong.hd.warden.WardenOp.Kind.DIRECT_DENY,
                    com.youlong.hd.warden.WardenOp.Risk.EXTREME,
                    "执行被安全策略禁止的高危命令", "",
                    "命令命中硬拦截规则，执行会绕过整套审查", "不可自动撤销", sig);
        }
        if (op != null && op.isDirectDeny()) {
            String denyVerdict = hard ? DENY_HARD : DENY_BLOCKED;
            try {
                
                
                
                PhoenixCommandGuardOverlay.notifyBlocked(context, displayCommand,
                        op.summary() + (op.signals.isEmpty() ? ""
                                : "（" + joinShort(op.signals) + "）"));
            } catch (Throwable ignored) {
            }
            auditRoot(context, attributed, rawCmd, displayCommand, denyVerdict, reqId, factsEff);
            recordWarden(context, attributed, op, rawCmd, denyVerdict);
            return denyVerdict;
        }
        final com.youlong.hd.warden.WardenOp opEff = op;

        
        
        if (opEff != null && !hard
                && opEff.kind == com.youlong.hd.warden.WardenOp.Kind.ASK
                && opEff.risk == com.youlong.hd.warden.WardenOp.Risk.LOW) {
            auditRoot(context, attributed, rawCmd, displayCommand,
                    "ALLOW_READONLY", reqId, factsEff);
            return ALLOW;
        }

        
        
        
        
        if (RootProxy.hasRealTakeover(context) && ApprovalPolicy.sandboxAllowed(context)) {
            String permPath = firstScriptPath(rawCmd);
            if (permPath != null && new File(permPath).isFile()
                    && ScriptSandbox.isLargeOrEncrypted(new File(permPath))) {
                String choice = PhoenixCommandGuardOverlay.decide(context,
                        displayCommand, true, reqId, "大文件/加密脚本", "极高",
                        new PhoenixCommandGuardOverlay.SandboxAction() {
                            @Override public void run() { }
                        });
                if (choice != null && choice.toUpperCase(Locale.ROOT).contains("SANDBOX")) {
                    
                    
                    if (reqId != null) RootBrokerNotice.beginHold(context, reqId);
                    try {
                        String verdict = SandboxOverlay.runAndDecide(context,
                                permPath, displayCommand);
                        if ("ALLOW".equals(verdict)) {
                            ScriptGuard.approveRootExecution(permPath);
                            auditRoot(context, attributed, rawCmd, displayCommand,
                                    ALLOW, reqId, factsEff);
                            return ALLOW;
                        }
                    } finally {
                        if (reqId != null) RootBrokerNotice.endHold(context, reqId);
                    }
                }
                auditRoot(context, attributed, rawCmd, displayCommand,
                        DENY_BLOCKED, reqId, factsEff);
                return DENY_BLOCKED;
            }
        }

        
        
        if (ApprovalPolicy.sandboxAllowed(context)) {

        
        
        
        String riskyScript = scriptRisk(context, rawCmd);
        if (riskyScript != null) {
            String scriptPath = LAST_SCRIPT_PATH.get();
            LAST_SCRIPT_PATH.remove();
            guardLog(context, "脚本内容拦截 " + riskyScript + " :: " + rawCmd);
            
            if (scriptPath != null) {
                if (reqId != null) RootBrokerNotice.beginHold(context, reqId);
                String verdict;
                try {
                    verdict = SandboxOverlay.runAndDecide(context, scriptPath, displayCommand);
                } finally {
                    if (reqId != null) RootBrokerNotice.endHold(context, reqId);
                }
                if ("ALLOW".equals(verdict)) {
                    ScriptGuard.approveRootExecution(scriptPath);
                    auditRoot(context, attributed, rawCmd, displayCommand,
                            ALLOW, reqId, factsEff);
                    return ALLOW;
                }
                auditRoot(context, attributed, rawCmd, displayCommand,
                        DENY_BLOCKED, reqId, factsEff);
                return DENY_BLOCKED;
            }
            try {
                PhoenixCommandGuardOverlay.decide(context, displayCommand,
                        true, reqId, "脚本内容拦截", "极高");
            } catch (Throwable ignored) {
            }
            auditRoot(context, attributed, rawCmd, displayCommand,
                    DENY_BLOCKED, reqId, factsEff);
            return DENY_BLOCKED;
        }

        
        
        String scriptOnly = firstScriptPath(rawCmd);
        if (scriptOnly != null && new File(scriptOnly).isFile()) {
            guardLog(context, "root 脚本自动沙箱 " + scriptOnly + " :: " + rawCmd);
            if (reqId != null) RootBrokerNotice.beginHold(context, reqId);
            String verdict;
            try {
                verdict = SandboxOverlay.runAndDecide(context, scriptOnly,
                        displayCommand);
            } finally {
                if (reqId != null) RootBrokerNotice.endHold(context, reqId);
            }
            if ("ALLOW".equals(verdict)) {
                ScriptGuard.approveRootExecution(scriptOnly);
                auditRoot(context, attributed, rawCmd, displayCommand,
                        ALLOW, reqId, factsEff);
                return ALLOW;
            }
            auditRoot(context, attributed, rawCmd, displayCommand,
                    DENY_BLOCKED, reqId, factsEff);
            return DENY_BLOCKED;
        }

        }  

        
        
        
        
        
        
        
        
        
        String decision;
        try {
            
            
            decision = PhoenixCommandGuardOverlay.decideOp(context, displayCommand, reqId,
                    dangerSignalsOf(factsEff),
                    
                    
                    opEff != null ? opEff.risk.text : riskLevelOf(factsEff),
                    opEff == null ? "" : opEff.details(),
                    opEff != null && opEff.needsSecondConfirm(),
                    attributed);
        } catch (Throwable t) {
            decision = NO_UI;
        }
        if (decision == null || decision.trim().isEmpty()) decision = NO_UI;
        String upper = decision.trim().toUpperCase(Locale.ROOT);
        String verdict;
        if (upper.contains("ALWAYS_ALLOW")) {
            
            verdict = ALLOW;
        } else if (upper.startsWith("ALLOW")) {
            verdict = ALLOW;
        } else if (upper.startsWith("DENY_TIMEOUT")) {
            verdict = DENY_TIMEOUT;
        } else if (upper.startsWith("DENY_ORPHANED")) {
            verdict = DENY_ORPHANED;
        } else if (upper.startsWith("DENY_BUSY")) {
            verdict = DENY_BUSY;
        } else if (upper.startsWith("NO_UI")) {
            verdict = NO_UI;
        } else if (upper.startsWith("DENY")) {
            verdict = DENY_USER;
        } else {
            verdict = NO_UI;
        }
        
        
        
        
        if (DENY_USER.equals(verdict) || DENY_TIMEOUT.equals(verdict)) {
            rememberDenied(attributed, verb);
            noteDenial(attributed, verb);
        }
        
        
        if (ALLOW.equals(verdict) && opEff != null) {
            if (isDestructiveOp(opEff.code)) {
                com.youlong.hd.warden.RecoveryCenter.remember(context, opEff,
                        targetPkgOf(opEff), rawCmd);
            }
        }
        guardLog(context, "root 用户选择=" + verdict + " pkg=" + nz(attributed)
                + " op=" + (opEff == null ? "?" : opEff.code)
                + " verb=" + verb + " :: " + displayCommand);
        auditRoot(context, attributed, rawCmd, displayCommand, verdict, reqId, factsEff);
        recordWarden(context, attributed, opEff, rawCmd, verdict);
        try {
            int uid = -1;
            if (attributed != null) {
                
            }
            com.youlong.hd.shield.ShieldAudit.record(context, "root", uid,
                    attributed, "root_command", rawCmd, verdict, displayCommand);
        } catch (Throwable ignored) {
        }
        return verdict;
    }

    





    private static void recordWarden(Context context, String pkg,
                                     com.youlong.hd.warden.WardenOp op,
                                     String cmd, String decision) {
        if (context == null || op == null) return;
        try {
            com.youlong.hd.shield.ShieldAudit.record(context, "root", -1, pkg,
                    op.code, op.target, decision, op.summary() + " :: " + brief(cmd));
        } catch (Throwable ignored) {
        }
    }

    
    private static boolean isDestructiveOp(String code) {
        if (code == null) return false;
        switch (code) {
            case "PM_DISABLE":
            case "PM_SUSPEND":
            case "PM_HIDE":
            case "PM_UNINSTALL":
            case "PM_CLEAR":
            case "AM_FORCE_STOP":
            case "SYSTEM_WRITE":
            case "PM_GRANT":
                return true;
            default:
                return false;
        }
    }

    
    private static String targetPkgOf(com.youlong.hd.warden.WardenOp op) {
        String t = op == null ? "" : op.target;
        return t.matches("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+$") ? t : "";
    }

    
    private static String joinShort(java.util.List<String> list) {        StringBuilder sb = new StringBuilder();
        int n = 0;
        for (String s : list) {
            if (s == null || s.trim().isEmpty()) continue;
            if (n >= 3) {
                sb.append("…");
                break;
            }
            if (sb.length() > 0) sb.append("；");
            sb.append(s.trim());
            n++;
        }
        return sb.toString();
    }

    
    public static String confirmRoot(Context context, String callerPkg,
                                     String command, String reqId) {
        return confirmRoot(context, callerPkg, command, command, reqId, null);
    }

    












    private static void auditRoot(Context ctx, String pkg, String rawCmd,
                                  String displayCmd, String decision,
                                  String reqId, ScriptFacts facts) {
        final String bucket = pkg == null ? "unknown" : "attributed";
        final String titlePkg = titlePkgOf(displayCmd);
        final String key8 = allowKey8(pkg, MODE_ROOT, rawCmd);
        final Context app = ctx == null ? null : ctx.getApplicationContext();
        try {
            Thread t = new Thread(() -> {
                try {
                    CommandAudit.record(app, "guard", pkg, rawCmd, facts, decision,
                            reqId, titlePkg, bucket, -1, key8);
                } catch (Throwable ignored) {
                }
                try {
                    RuntimeEventLog.log(app, "GUARD", "root " + decision + " pkg=" + nz(pkg)
                            + " :: " + brief(displayCmd));
                } catch (Throwable ignored) {
                }
            }, "ylroot-audit");
            t.setDaemon(true);
            t.start();
        } catch (Throwable ignored) {
        }
    }

    
    private static String dangerSignalsOf(ScriptFacts facts) {
        try {
            return CommandAudit.summarize(facts);
        } catch (Throwable t) {
            return "";
        }
    }

    
    private static String riskLevelOf(ScriptFacts facts) {
        try {
            if (facts == null) return "";
            int score = facts.getScore();
            if (score >= 60) return "极高";
            if (score >= 40) return "高";
            if (score > 0) return "中";
            return "低";
        } catch (Throwable t) {
            return "";
        }
    }

    
    private static final java.util.regex.Pattern PKG_RE =
            java.util.regex.Pattern.compile("^[A-Za-z0-9._]+$");

    
    private static String rootKeyFor(String pkg, String rawCmd) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            String raw = pkg + "|" + MODE_ROOT + "|" + (rawCmd == null ? "" : rawCmd);
            byte[] d = md.digest(raw.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder(ROOT_KEY_PREFIX);
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return ROOT_KEY_PREFIX
                    + Math.abs((pkg + MODE_ROOT + rawCmd).hashCode());
        }
    }

    private static boolean rootAllowKey(Context context, String pkg, String rawCmd) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            return sp.getBoolean(rootKeyFor(pkg, rawCmd), false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void rememberRootAllow(Context context, String pkg, String rawCmd) {
        try {
            SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putBoolean(rootKeyFor(pkg, rawCmd), true).apply();
        } catch (Throwable ignored) {
        }
    }

    



    public static void exportLimits(Context ctx) {
        try {
            java.io.File f = new java.io.File(ctx.getFilesDir(), "limits.properties");
            String text = "dedup_ms=" + DENY_GAP_MS + "\n"
                    + "silence_ms=" + CB_SILENT_MS + "\n"
                    + "cb_window_ms=" + CB_WINDOW_MS + "\n"
                    + "cb_max=" + CB_MAX + "\n"
                    + "popup_gap_ms=" + POPUP_MIN_GAP_MS + "\n"
                    + "popup_window_ms=" + POPUP_WINDOW_MS + "\n"
                    + "popup_max=" + POPUP_MAX_PER_WINDOW + "\n"
                    + "key_pkg=attributed\n"
                    + "bucket_pkg=attributed\n";
            try (java.io.FileOutputStream fo = new java.io.FileOutputStream(f, false)) {
                fo.write(text.getBytes("UTF-8"));
            }
            f.setReadable(true, false);
        } catch (Throwable t) {
            try {
                CommandAudit.record(ctx, "device", null, "limits_export", null,
                        "LIMITS_EXPORT_FAILED");
            } catch (Throwable ignored) {
            }
        }
    }
}
