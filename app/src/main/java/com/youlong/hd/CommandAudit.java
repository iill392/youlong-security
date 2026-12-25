// 指令校验
package com.youlong.hd;

import android.content.Context;
import android.util.Log;

import java.util.Locale;

import roro.stellar.server.service.process.policy.ScriptFacts;
import roro.stellar.server.service.process.policy.ShellScriptAnalyzer;



















public final class CommandAudit {

    private static final String TAG = "CommandAudit";
    private static final String AUDIT_FILE = "/data/local/tmp/stellar_guard/shell_audit.jsonl";

    
    private static final java.util.Map<String, Long> RECENT = new java.util.HashMap<>();

    private CommandAudit() {}

    
    public static ScriptFacts review(String command) {
        try {
            return ShellScriptAnalyzer.INSTANCE.analyze(command == null ? "" : command);
        } catch (Throwable tr) {
            Log.w(TAG, "命令审查失败", tr);
            try {
                return ShellScriptAnalyzer.INSTANCE.analyze("");
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    



    public static boolean hardBlock(ScriptFacts f) {
        return hardBlock(f, null);
    }

    







    public static boolean hardBlock(ScriptFacts f, String command) {
        if (f == null) return false;
        if (f.getPolicyTamper() || !f.getProtectedTargets().isEmpty()) return true;
        
        
        
        
        return false;
    }

    public static boolean isDangerous(ScriptFacts f) {
        return f != null && (f.getDangerous() || f.getScore() > 0
                || !f.getSignals().isEmpty());
    }

    
    public static void record(Context ctx, String source, String clientPkg,
                              String command, ScriptFacts f, String decision) {
        recordInternal(ctx, source, clientPkg, command, f, decision, null, false);
    }

    
    
    
    
    
    
    
    
    
    
    
    
    

    
    private static final class Extras {
        final String id;
        final String titlePkg;
        final String bucket;
        final int uid;
        final String allowKey8;

        Extras(String id, String titlePkg, String bucket, int uid, String allowKey8) {
            this.id = id;
            this.titlePkg = titlePkg;
            this.bucket = bucket;
            this.uid = uid;
            this.allowKey8 = allowKey8;
        }
    }

    









    public static void record(Context ctx, String source, String clientPkg,
                              String command, ScriptFacts f, String decision,
                              String auditId, String titlePkg, String bucket,
                              int uid, String allowKey8) {
        recordInternal(ctx, source, clientPkg, command, f, decision,
                new Extras(auditId, titlePkg, bucket, uid, allowKey8), true);
    }

    
    public static void record(Context ctx, String source, String clientPkg,
                              String command, ScriptFacts f, String decision,
                              String auditId, String titlePkg, String bucket, int uid) {
        record(ctx, source, clientPkg, command, f, decision,
                auditId, titlePkg, bucket, uid, null);
    }

    
    public static void record(Context ctx, String source, String clientPkg,
                              String command, ScriptFacts f, String decision,
                              String auditId, String titlePkg, String bucket) {
        record(ctx, source, clientPkg, command, f, decision,
                auditId, titlePkg, bucket, -1, null);
    }

    
    
    
    private static final ThreadLocal<Integer> TEST_MODE = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<Integer> PKG_COUNT = ThreadLocal.withInitial(() -> 0);
    private static final ThreadLocal<String> PKG_STATE = new ThreadLocal<>();

    public static void setTestMode(int mode) {
        TEST_MODE.set(mode == 1 ? 1 : 0);
    }

    public static int testMode() {
        Integer v = TEST_MODE.get();
        return v == null ? 0 : v;
    }

    
    public static void setPkgState(String state, int count) {
        PKG_STATE.set(state == null || state.isEmpty() ? "unknown" : state);
        PKG_COUNT.set(count < 0 ? 0 : count);
    }

    public static void resetPkgState() {
        PKG_STATE.remove();
        PKG_COUNT.set(0);
    }

    public static String currentPkgState() {
        String s = PKG_STATE.get();
        return s == null || s.isEmpty() ? "unknown" : s;
    }

    public static int currentPkgCount() {
        Integer v = PKG_COUNT.get();
        return v == null ? 0 : v;
    }

    private static void recordInternal(Context ctx, String source, String clientPkg,
                                       String command, ScriptFacts f, String decision,
                                       Extras extras, boolean withExtras) {
        if (command == null || command.isEmpty()) return;
        String key = source + "|" + decision + "|" + command
                + (extras != null && extras.id != null ? "|" + extras.id : "");
        synchronized (RECENT) {
            long now = System.currentTimeMillis();
            Long last = RECENT.get(key);
            if (last != null && now - last < 3000L) return;
            RECENT.put(key, now);
            if (RECENT.size() > 200) RECENT.clear();
        }

        String line = build(source, clientPkg, command, f, decision, extras, withExtras);
        writeLine(ctx, source, clientPkg, command, decision, line);
    }

    
    private static void writeLine(Context ctx, String source, String clientPkg,
                                  String command, String decision, String line) {
        try {
            String quoted = line.replace("'", "'\\''");
            String cmd = "mkdir -p /data/local/tmp/stellar_guard; "
                    + "printf '%s\\n' '" + quoted + "' >> " + AUDIT_FILE + "; "
                    + "chmod 0600 " + AUDIT_FILE + " 2>/dev/null";
            StellarUtils.runCommand(cmd, 3000);
        } catch (Throwable tr) {
            Log.w(TAG, "写审计失败", tr);
        }
        try {
            RuntimeEventLog.log(ctx, "AUDIT",
                    decision + " [" + source + "] " + (clientPkg == null ? "-" : clientPkg)
                            + " :: " + command);
        } catch (Throwable ignored) {}
    }

    private static String build(String source, String clientPkg,
                                String command, ScriptFacts f, String decision) {
        return build(source, clientPkg, command, f, decision, null, false);
    }

    private static String build(String source, String clientPkg,
                                String command, ScriptFacts f, String decision,
                                Extras extras, boolean withExtras) {
        StringBuilder sb = new StringBuilder(320);
        sb.append('{');
        field(sb, "ts", String.valueOf(System.currentTimeMillis()));
        field(sb, "source", source == null ? "" : source);
        field(sb, "pkg", clientPkg == null ? "" : clientPkg);
        field(sb, "uid", extras != null && extras.uid >= 0 ? String.valueOf(extras.uid) : "");
        
        field(sb, "kind", "root".equals(source) ? "root" : "adb");
        field(sb, "argv", command);
        field(sb, "decision", decision);
        if (withExtras) {
            
            
            
            field(sb, "id", extras != null && extras.id != null ? extras.id : "");
            field(sb, "title_pkg", extras != null && extras.titlePkg != null
                    ? extras.titlePkg : "");
            field(sb, "bucket", extras != null && extras.bucket != null
                    ? extras.bucket : "");
            numField(sb, "test_mode", testMode());
            String pkgState = currentPkgState();
            if (pkgState != null && !pkgState.isEmpty()) {
                field(sb, "pkg_state", pkgState);
                numField(sb, "pkg_count", currentPkgCount());
            }
            if (extras != null && extras.allowKey8 != null && !extras.allowKey8.isEmpty()) {
                field(sb, "allow_key8", extras.allowKey8);
            }
        }
        if (f != null) {
            field(sb, "score", String.valueOf(f.getScore()));
            field(sb, "scopes", join(f.getScopes()));
            field(sb, "signals", join(f.getSignals()));
            field(sb, "reasons", join(f.getReasons()));
            field(sb, "targets", join(f.getDangerousTargets()));
            field(sb, "protected", join(f.getProtectedTargets()));
            field(sb, "policyTamper", String.valueOf(f.getPolicyTamper()));
            field(sb, "encodedOrDynamic", String.valueOf(f.getEncodedOrDynamic()));
        }
        sb.append('}');
        return sb.toString();
    }

    private static String join(java.util.Collection<?> c) {
        if (c == null || c.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (Object o : c) {
            if (o == null) continue;
            if (sb.length() > 0) sb.append(',');
            sb.append(o instanceof roro.stellar.server.service.process.policy.Capability
                    ? ((roro.stellar.server.service.process.policy.Capability) o).getLabel()
                    : String.valueOf(o));
        }
        return sb.toString();
    }

    private static void field(StringBuilder sb, String name, String value) {
        if (sb.length() > 1) sb.append(',');
        sb.append('"').append(name).append("\":\"").append(escape(value)).append('"');
    }

    
    private static void numField(StringBuilder sb, String name, long value) {
        if (sb.length() > 1) sb.append(',');
        sb.append('"').append(name).append("\":").append(value);
    }

    private static String escape(String v) {
        if (v == null || v.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(v.length() + 16);
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            switch (c) {
                case '"': sb.append("\\\""); break;
                case '\\': sb.append("\\\\"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < ' ') sb.append('?'); else sb.append(c);
            }
        }
        return sb.toString();
    }

    
    
    private static final java.util.Map<String, Boolean> BL_CACHE = new java.util.HashMap<>();
    private static final java.util.Map<String, Long> BL_CACHE_AT = new java.util.HashMap<>();

    public static boolean isBlacklistedApp(Context ctx, String pkg) {
        if (ctx == null || pkg == null || pkg.isEmpty()) return false;
        synchronized (BL_CACHE) {
            Long at = BL_CACHE_AT.get(pkg);
            if (at != null && System.currentTimeMillis() - at < 60_000L) {
                Boolean v = BL_CACHE.get(pkg);
                return v != null && v;
            }
        }
        boolean hit = false;
        try {
            String label = null;
            try {
                android.content.pm.PackageManager pm = ctx.getPackageManager();
                label = String.valueOf(pm.getApplicationLabel(
                        pm.getApplicationInfo(pkg, 0)));
            } catch (Throwable ignored) {}
            VirusDb.Data data = VirusDb.get(ctx);
            hit = data != null && data.isBlacklisted(pkg, label);
        } catch (Throwable tr) {
            hit = false;
        }
        synchronized (BL_CACHE) {
            BL_CACHE.put(pkg, hit);
            BL_CACHE_AT.put(pkg, System.currentTimeMillis());
            if (BL_CACHE.size() > 200) { BL_CACHE.clear(); BL_CACHE_AT.clear(); }
        }
        return hit;
    }

    









    
    private static final java.util.ArrayDeque<Long> NOTICE_TIMES = new java.util.ArrayDeque<>();
    private static final long NOTICE_MIN_GAP_MS = 3000L;
    private static final long NOTICE_WINDOW_MS = 60_000L;
    private static final int NOTICE_MAX_PER_WINDOW = 5;
    private static final java.util.concurrent.atomic.AtomicBoolean NOTICE_BUSY =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    private static boolean acquireNoticeSlot() {
        long now = System.currentTimeMillis();
        synchronized (NOTICE_TIMES) {
            while (!NOTICE_TIMES.isEmpty() && now - NOTICE_TIMES.peekFirst() > NOTICE_WINDOW_MS) {
                NOTICE_TIMES.pollFirst();
            }
            if (NOTICE_TIMES.size() >= NOTICE_MAX_PER_WINDOW) return false;
            if (!NOTICE_TIMES.isEmpty() && now - NOTICE_TIMES.peekLast() < NOTICE_MIN_GAP_MS) {
                return false;
            }
            if (!NOTICE_BUSY.compareAndSet(false, true)) return false;
            NOTICE_TIMES.addLast(now);
            return true;
        }
    }

    private static void releaseNoticeSlot() {
        NOTICE_BUSY.set(false);
    }

    
    public static void showVirusBlocked(Context ctx, String pkg, String command) {
        tryShowNotice(ctx, pkg, command,
                "执行恶意命令已被我们强行阻止。【游龙安全护盾提醒你】",
                "critical",
                "该命令已被安全策略直接拦截，不会执行。");
    }

    







    public static boolean showBlockedNotice(Context ctx, String pkg, String command,
                                            String reason, String riskLevel, String analysis) {
        return tryShowNotice(ctx, pkg, command, reason, riskLevel, analysis);
    }

    private static boolean tryShowNotice(Context ctx, String pkg, String command,
                                         String reason, String riskLevel, String analysis) {
        String key = pkg == null ? "" : pkg;
        try {
            
            if (PhoenixCommandGuard.isPopupInFlight()) {
                record(ctx, "guard", pkg, command, null, "NOTICE_DEFERRED");
                return false;
            }
            
            if (!acquireNoticeSlot()) {
                record(ctx, "guard", pkg, command, null, "NOTICE_RATE");
                return false;
            }
            try {
                String safeReason = (reason == null ? "" : reason).replace("'", "");
                String safeAnalysis = (analysis == null ? safeReason : analysis).replace("'", "");
                String b64 = android.util.Base64.encodeToString(
                        (command == null ? "" : command)
                                .getBytes(java.nio.charset.StandardCharsets.UTF_8),
                        android.util.Base64.NO_WRAP);
                
                
                
                
                String cmd = "am start -f 0x14000000 -n com.youlong.hd"
                        + "/roro.stellar.manager.authorization.CommandGuardActivity"
                        + " --el id " + System.nanoTime()
                        + " --es kind block"
                        + " --es packageName '" + (pkg == null ? "" : pkg.replace("'", "")) + "'"
                        + " --es reason '" + safeReason + "'"
                        + " --es riskLevel " + (riskLevel == null ? "high" : riskLevel)
                        + " --es analysis '" + safeAnalysis + "'"
                        + " --es command_b64 " + b64;
                StellarUtils.runCommand(cmd, 6000);
                return true;
            } finally {
                releaseNoticeSlot();
            }
        } catch (Throwable tr) {
            Log.w(TAG, "弹出拦截告示失败", tr);
            return false;
        }
    }

    
    public static String summarize(ScriptFacts f) {
        if (f == null) return "";
        
        
        
        String scopes = join(f.getScopes());
        String signals = join(f.getSignals());
        int score = f.getScore();
        if (score <= 0 && (scopes == null || scopes.isEmpty())
                && (signals == null || signals.isEmpty())) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        if (score > 0) sb.append("score=").append(score);
        if (scopes != null && !scopes.isEmpty()) {
            if (sb.length() > 0) sb.append(' ');
            sb.append("能力=").append(scopes);
        }
        if (signals != null && !signals.isEmpty()) {
            if (sb.length() > 0) sb.append(' ');
            sb.append("信号=").append(signals);
        }
        return sb.toString();
    }
}
