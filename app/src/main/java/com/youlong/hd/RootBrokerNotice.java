// 特权逻辑
package com.youlong.hd;

import android.content.Context;
import android.util.Base64;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;




















public final class RootBrokerNotice {

    private static final String TAG = "RootBrokerNotice";
    private static final long POLL_MS = 800;

    
    private static final java.util.Set<String> INFLIGHT =
            java.util.Collections.synchronizedSet(new java.util.HashSet<>());

    private RootBrokerNotice() {
    }

    
    public static File dir(Context c) {
        File d = new File(c.getFilesDir(), "youlong_notice");
        if (!d.exists()) {
            
            d.mkdirs();
        }
        return d;
    }

    







    public static void start(final Context ctx) {
        ensureRunning(ctx);
    }

    private static volatile Thread THREAD;
    private static final Object LOCK = new Object();
    private static final AtomicBoolean SWEPT = new AtomicBoolean(false);

    public static void ensureRunning(final Context ctx) {
        if (ctx == null) return;
        synchronized (LOCK) {
            if (THREAD != null && THREAD.isAlive()) return;
            if (SWEPT.compareAndSet(false, true)) {
                
                
                sweepStale(ctx);
            }
            Thread t = new Thread(() -> {
                try {
                    loop(ctx);
                } finally {
                    synchronized (LOCK) {
                        if (THREAD == Thread.currentThread()) THREAD = null;
                    }
                }
            }, "ylroot-notice");
            t.setDaemon(true);
            THREAD = t;
            t.start();
        }
    }

    private static void loop(Context ctx) {
        while (true) {
            try {
                if (!RootProxy.isTakeoverActive(ctx)) {
                    Thread.sleep(800);
                    continue;
                }
                File d = dir(ctx);
                
                
                
                try {
                    writeAtomic(new File(d, "app_hb"),
                            String.valueOf(System.currentTimeMillis() / 1000L));
                } catch (Throwable ignored) {
                }
                String[] names = d.list();
                if (names != null) {
                    for (String n : names) {
                        
                        
                        
                        
                        if (n.startsWith("close_")) {
                            String cid = n.substring("close_".length());
                            if (!cid.isEmpty()) {
                                try { PhoenixCommandGuardOverlay.closeById(cid); } catch (Throwable ignored) {}
                                
                                try {
                                    DeleteApprovalOverlay.closeById(cid,
                                            DeleteApprovalOverlay.DENY_ORPHANED);
                                } catch (Throwable ignored) {}
                            }
                            
                            new File(d, n).delete();
                            continue;
                        }
                        
                        
                        if (n.startsWith("blocked_") && n.endsWith(".json")) {
                            handleBlocked(ctx, new File(d, n));
                            continue;
                        }
                        if (!n.startsWith("req_") || !n.endsWith(".json")) continue;
                        
                        
                        
                        
                        
                        if (INFLIGHT.size() >= 8) break;
                        if (!INFLIGHT.add(n)) continue;
                        final String name = n;
                        try {
                            Thread th = new Thread(() -> {
                                try {
                                    handle(ctx, d, name);
                                } catch (Throwable e) {
                                    Log.w(TAG, "处理 root 通知失败: " + name, e);
                                } finally {
                                    INFLIGHT.remove(name);
                                }
                            }, "ylroot-notice-" + n);
                            th.setDaemon(true);
                            th.start();
                        } catch (Throwable e) {
                            INFLIGHT.remove(n);   
                        }
                    }
                }
                Thread.sleep(POLL_MS);
            } catch (Throwable e) {
                try {
                    Thread.sleep(800);
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private static void handle(Context ctx, File d, String name) {
        File req = new File(d, name);
        JSONObject o;
        try {
            o = new JSONObject(new String(readAll(req), StandardCharsets.UTF_8));
        } catch (Throwable t) {
            
            
            
            
            long age = System.currentTimeMillis() - req.lastModified();
            if (age >= 0 && age < 2000) return;
            Log.e(TAG, "解析 root 请求失败: " + name, t);
            File bad = new File(d, name + ".bad");
            
            req.renameTo(bad);
            return;
        }
        String id = o.optString("id", "");
        String token = o.optString("token", "");
        int uid = o.optInt("uid", -1);
        String pkg = o.optString("pkg", "");
        
        
        
        String kind = o.optString("kind", "cmd");
        if (kind != null && "delete".equalsIgnoreCase(kind.trim())) {
            handleDelete(ctx, d, req, o, id, token, uid, pkg);
            return;
        }
        
        
        
        
        String mode = o.optString("mode", "shell");
        String cmd = renderCommand(mode, o);
        if (id.isEmpty() || token.isEmpty() || cmd.trim().isEmpty()) {
            
            req.delete();
            return;
        }
        if (pkg.isEmpty()) pkg = null;
        
        
        
        CommandAudit.setTestMode(o.optInt("test_mode", 0));
        
        
        
        
        try {
            String reqState = o.optString("pkg_state", "");
            int reqCount = o.optInt("pkg_count", -1);
            PeerUid.Attr attr = PeerUid.attribute(uid);
            if (reqState.isEmpty()) {
                reqState = attr.state;
                reqCount = attr.count;
            }
            if (PeerUid.Attr.SHARED.equals(reqState)) {
                pkg = null;
                CommandAudit.setPkgState(PeerUid.Attr.SHARED, reqCount < 0 ? 0 : reqCount);
            } else if (PeerUid.Attr.UNIQUE.equals(reqState)) {
                
                
                
                if (pkg == null || pkg.isEmpty()) pkg = attr.pkg;
                if (pkg != null && !pkg.isEmpty()) {
                    CommandAudit.setPkgState(PeerUid.Attr.UNIQUE,
                            reqCount < 0 ? 1 : reqCount);
                } else {
                    pkg = null;
                    CommandAudit.setPkgState(PeerUid.Attr.UNKNOWN, 0);
                }
            } else {
                
                
                
                PeerUid.Attr la = PeerUid.attribute(uid);
                if (PeerUid.Attr.UNIQUE.equals(la.state)) {
                    pkg = la.pkg;
                    CommandAudit.setPkgState(PeerUid.Attr.UNIQUE, 1);
                } else if (PeerUid.Attr.SHARED.equals(la.state)) {
                    pkg = null;
                    CommandAudit.setPkgState(PeerUid.Attr.SHARED, la.count);
                } else {
                    pkg = null;
                    CommandAudit.setPkgState(PeerUid.Attr.UNKNOWN, 0);
                }
            }
        } catch (Throwable ignored) {
        }
        
        
        
        
        if ((pkg == null || pkg.isEmpty()) && uid > 0) {
            try {
                String[] ps = ctx.getPackageManager().getPackagesForUid(uid);
                if (ps != null && ps.length == 1 && ps[0] != null && !ps[0].isEmpty()) {
                    pkg = ps[0];
                    CommandAudit.setPkgState(PeerUid.Attr.UNIQUE, 1);
                } else if (ps != null && ps.length > 1) {
                    pkg = null;
                    CommandAudit.setPkgState(PeerUid.Attr.SHARED, ps.length);
                }
            } catch (Throwable ignored) {
            }
        }
        try {

        File hb = new File(d, "hb_" + id);
        AtomicBoolean stopHb = new AtomicBoolean(false);
        Thread hbt = startHeartbeat(hb, stopHb);
        String verdict;
        
        roro.stellar.server.service.process.policy.ScriptFacts[] factsOut =
                new roro.stellar.server.service.process.policy.ScriptFacts[1];
        roro.stellar.server.service.process.policy.ScriptFacts decidedFacts = null;
        try {
            verdict = decide(ctx, uid, pkg, cmd, id, factsOut);
            decidedFacts = factsOut[0];
        } finally {
            stopHb.set(true);
            
            hb.delete();
            if (hbt != null) hbt.interrupt();
        }

        
        
        
        if (!req.exists()) {
            try {
                
                
                
                CommandAudit.record(ctx, "root", pkg, cmd, decidedFacts, "CANCELED_ORPHANED",
                        id, PhoenixCommandGuard.titlePkgOf(cmd),
                        pkg == null ? "unknown" : "attributed", uid,
                        PhoenixCommandGuard.allowKey8(pkg, PhoenixCommandGuard.MODE_ROOT, cmd));
            } catch (Throwable ignored) {
            }
            
            new File(d, "ui_" + id).delete();
            return;
        }
        
        
        boolean allow = PhoenixCommandGuard.isAllow(verdict);
        String payload;
        if (allow) {
            payload = (PhoenixCommandGuard.ALWAYS_ALLOW.equals(verdict)
                    ? "ALWAYS_ALLOW" : "ALLOW") + ":" + token;
        } else {
            payload = "DENY:" + token + ":" + Base64.encodeToString(
                    verdict.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }
        writeAtomic(new File(d, "resp_" + id), payload);
        try {
            
            
            
            
            
            String decision = allow ? "ALLOW_ROOT_BROKER" : verdict;
            
            
            
            CommandAudit.record(ctx, "root", pkg, cmd, decidedFacts, decision,
                    id, PhoenixCommandGuard.titlePkgOf(cmd),
                    pkg == null ? "unknown" : "attributed", uid,
                    PhoenixCommandGuard.allowKey8(pkg, PhoenixCommandGuard.MODE_ROOT, cmd));
        } catch (Throwable ignored) {
        }
        
        req.delete();
        
        
        new File(d, "ui_" + id).delete();
        } finally {
            
            CommandAudit.setTestMode(0);
            CommandAudit.resetPkgState();
        }
    }

    














    private static void handleDelete(Context ctx, File d, File req, JSONObject o,
                                     String id, String token, int uid, String pkg) {
        try {
            CommandAudit.setTestMode(o.optInt("test_mode", 0));
            if (id == null || id.isEmpty() || token == null || token.isEmpty()) {
                
                req.delete();
                return;
            }
            String op = o.optString("op", "unlink");
            String path = decodeB64(o.optString("path_b64", ""));
            String src = decodeB64(o.optString("src_b64", ""));
            String attrPkg = attributePkg(ctx, o, pkg, uid);
            
            if (isWhitelistedApp(ctx, attrPkg)) {
                String normPath = path == null ? "" : path.trim();
                if (!req.exists()) {
                    auditDelete(ctx, id, uid, pkg, op, normPath, src, "CANCELED_ORPHANED");
                    
                    new File(d, "ui_" + id).delete();
                    return;
                }
                writeAtomic(new File(d, "resp_" + id), "ALLOW:" + token);
                auditDelete(ctx, id, uid, pkg, op, normPath, src, "ALLOW_DELETE_WHITELIST");
                try {
                    RuntimeEventLog.log(ctx, "ROOT", "白名单应用删除无条件放行 id=" + id
                            + " op=" + op + " path=" + normPath + " pkg=" + attrPkg);
                } catch (Throwable ignored) {
                }
                
                req.delete();
                
                new File(d, "ui_" + id).delete();
                return;
            }
            if (path == null || path.trim().isEmpty()) {
                
                
                writeAtomic(new File(d, "resp_" + id),
                        "DENY:" + token + ":" + b64("危险操作请求缺少路径，无法判定"));
                auditDelete(ctx, id, uid, pkg, op, "", src, "DENY_NO_PATH");
                
                req.delete();
                
                new File(d, "ui_" + id).delete();
                return;
            }
            final String normPath = path.trim();
            String policy = DeletePolicy.get(ctx);
            boolean allow;
            boolean sessionAllow = false;
            String reason;
            if (DeletePolicy.ALLOW.equals(policy)) {
                allow = true;
                reason = "删除策略为放行（只审计）";
            } else if (DeletePolicy.DENY.equals(policy)) {
                
                allow = false;
                reason = "删除策略为拒绝（默认档），已在内核边界拦下";
            } else if (DeletePolicy.isDeleteAllowed(ctx, normPath)) {
                allow = true;
                reason = "路径命中删除白名单";
            } else {
                
                File hb = new File(d, "hb_" + id);
                AtomicBoolean stopHb = new AtomicBoolean(false);
                Thread hbt = startHeartbeat(hb, stopHb);
                String verdict;
                try {
                    verdict = DeleteApprovalOverlay.ask(ctx, id, op, normPath, src, attrPkg);
                } finally {
                    stopHb.set(true);
                    
                    hb.delete();
                    if (hbt != null) hbt.interrupt();
                }
                if (DeleteApprovalOverlay.ALLOW_ONCE.equals(verdict)) {
                    allow = true;
                    reason = "用户允许删除一次";
                } else if (DeleteApprovalOverlay.ALLOW_SESSION.equals(verdict)) {
                    allow = true;
                    sessionAllow = true;
                    reason = "用户允许本次会话删除该路径";
                } else {
                    allow = false;
                    reason = DeleteApprovalOverlay.DENY_USER.equals(verdict)
                            ? "用户拒绝删除"
                            : (DeleteApprovalOverlay.NO_UI.equals(verdict)
                            ? "无法显示删除审批卡（缺少悬浮窗权限），已按拒绝处理"
                            : "删除审批超时（20 秒内未确认），已按拒绝处理");
                }
            }
            
            
            if (!req.exists()) {
                auditDelete(ctx, id, uid, pkg, op, normPath, src, "CANCELED_ORPHANED");
                
                new File(d, "ui_" + id).delete();
                return;
            }
            if (allow && sessionAllow) {
                
                
                DeletePolicy.appendSessionAllow(ctx, normPath);
            }
            String payload;
            if (allow) {
                payload = (sessionAllow ? "ALWAYS_ALLOW:" : "ALLOW:") + token;
            } else {
                payload = "DENY:" + token + ":" + b64(reason);
            }
            writeAtomic(new File(d, "resp_" + id), payload);
            auditDelete(ctx, id, uid, pkg, op, normPath, src,
                    allow ? (sessionAllow ? "ALLOW_DELETE_SESSION" : "ALLOW_DELETE") : "DENY_DELETE");
            try {
                RuntimeEventLog.log(ctx, "ROOT", "删除审批 id=" + id + " op=" + op
                        + " path=" + normPath + " pkg=" + (attrPkg == null ? "?" : attrPkg)
                        + " policy=" + policy + " allow=" + allow + " session=" + sessionAllow
                        + " reason=" + reason);
            } catch (Throwable ignored) {
            }
            
            req.delete();
            
            
            new File(d, "ui_" + id).delete();
        } catch (Throwable t) {
            Log.w(TAG, "处理删除审批失败: " + id, t);
            try {
                writeAtomic(new File(d, "resp_" + id),
                        "DENY:" + token + ":" + b64("删除审批内部错误"));
            } catch (Throwable ignored) {
            }
            
            req.delete();
            
            new File(d, "ui_" + id).delete();
        } finally {
            CommandAudit.setTestMode(0);
            CommandAudit.resetPkgState();
        }
    }

    
    private static void auditDelete(Context ctx, String id, int uid, String pkg,
                                     String op, String path, String src, String decision) {
        try {
            String desc = "删除拦截 op=" + (op == null ? "?" : op)
                    + " path=" + (path == null ? "?" : path)
                    + (src == null || src.isEmpty() ? "" : " src=" + src);
            CommandAudit.record(ctx, "root", pkg, desc, null, decision,
                    id, "", pkg == null ? "unknown" : "attributed", uid);
        } catch (Throwable ignored) {
        }
    }

    



    private static String attributePkg(Context ctx, JSONObject o, String pkg, int uid) {
        String out = (pkg == null || pkg.trim().isEmpty()) ? null : pkg.trim();
        try {
            String reqState = o.optString("pkg_state", "");
            int reqCount = o.optInt("pkg_count", -1);
            PeerUid.Attr attr = PeerUid.attribute(uid);
            if (reqState == null || reqState.isEmpty()) reqState = attr.state;
            if (PeerUid.Attr.SHARED.equals(reqState)) {
                CommandAudit.setPkgState(PeerUid.Attr.SHARED,
                        reqCount < 0 ? Math.max(0, attr.count) : reqCount);
                return null;
            }
            if (PeerUid.Attr.UNIQUE.equals(reqState) && out == null) {
                out = (attr.pkg == null || attr.pkg.isEmpty()) ? null : attr.pkg;
            }
        } catch (Throwable ignored) {
        }
        if (out == null && uid > 0) {
            try {
                String[] ps = ctx.getPackageManager().getPackagesForUid(uid);
                if (ps != null && ps.length == 1 && ps[0] != null && !ps[0].isEmpty()) {
                    out = ps[0];
                    CommandAudit.setPkgState(PeerUid.Attr.UNIQUE, 1);
                } else if (ps != null && ps.length > 1) {
                    CommandAudit.setPkgState(PeerUid.Attr.SHARED, ps.length);
                }
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    
    private static String decodeB64(String s) {
        if (s == null || s.isEmpty()) return "";
        try {
            return new String(Base64.decode(s, Base64.NO_WRAP), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
    }

    
    private static String b64(String s) {
        try {
            return Base64.encodeToString((s == null ? "" : s).getBytes(StandardCharsets.UTF_8),
                    Base64.NO_WRAP);
        } catch (Throwable t) {
            return "";
        }
    }

    private static final java.util.Map<String, Object[]> HOLDS =
            java.util.Collections.synchronizedMap(new java.util.HashMap<>());

    public static void beginHold(Context c, final String id) {
        if (c == null || id == null || id.isEmpty()) return;
        final Context app = c.getApplicationContext() == null ? c : c.getApplicationContext();
        synchronized (HOLDS) {
            if (HOLDS.containsKey(id)) return;
            final File noticeDir = dir(app);
            final AtomicBoolean stop = new AtomicBoolean(false);
            Thread t = new Thread(() -> {
                while (!stop.get()) {
                    try {
                        writeAtomic(new File(noticeDir, "hold_" + id), "1");
                    } catch (Throwable ignored) {
                    }
                    try {
                        Thread.sleep(2000L);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            }, "ylroot-hold-" + id);
            t.setDaemon(true);
            t.start();
            HOLDS.put(id, new Object[]{t, stop});
        }
    }

    public static void endHold(Context c, String id) {
        if (c == null || id == null || id.isEmpty()) return;
        Object[] h;
        synchronized (HOLDS) {
            h = HOLDS.remove(id);
        }
        if (h != null) {
            try {
                ((AtomicBoolean) h[1]).set(true);
            } catch (Throwable ignored) {
            }
            try {
                ((Thread) h[0]).interrupt();
            } catch (Throwable ignored) {
            }
        }
        try {
            Context app = c.getApplicationContext() == null ? c : c.getApplicationContext();
            
            new File(dir(app), "hold_" + id).delete();
        } catch (Throwable ignored) {
        }
    }

    
    private static void sweepStale(Context ctx) {
        try {
            File d = dir(ctx);
            String[] names = d.list();
            if (names == null) return;
            long now = System.currentTimeMillis();
            for (String n : names) {
                if (n.startsWith("req_")) continue;
                if (!(n.startsWith("ui_") || n.startsWith("hb_")
                        || n.startsWith("close_") || n.startsWith("resp_")
                        || n.startsWith("hold_"))) continue;
                File f = new File(d, n);
                if (now - f.lastModified() > 10 * 60 * 1000L) {
                    
                    f.delete();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    





    private static String renderCommand(String mode, JSONObject o) {
        String raw = o.optString("cmd_b64", "");
        if (raw.isEmpty()) raw = o.optString("argv_b64", "");
        String decoded;
        try {
            decoded = new String(Base64.decode(raw, Base64.NO_WRAP), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return "";
        }
        if (!"exec".equalsIgnoreCase(mode)) {
            return decoded;
        }
        try {
            org.json.JSONArray arr = new org.json.JSONArray(decoded);
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                String a = arr.optString(i, "");
                if (sb.length() > 0) sb.append(' ');
                
                if (a.isEmpty() || a.matches(".*[\\s'\"$`;|&*?()<>].*")) {
                    sb.append('\'').append(a.replace("'", "'\\''")).append('\'');
                } else {
                    sb.append(a);
                }
            }
            return sb.toString();
        } catch (Throwable t) {
            return decoded;
        }
    }

    
    
    private static boolean isAppControlCommand(String cmd) {
        if (cmd == null || cmd.isEmpty()) return false;
        try {
            return Pattern.compile(
                    "(?is)\\b(pm\\s+(uninstall|disable-user|disable|suspend|hide|clear)|"
                            + "am\\s+(force-stop|kill)|"
                            + "cmd\\s+package\\s+(uninstall|disable-user|disable|suspend|hide))\\b")
                    .matcher(cmd).find();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isProtectedTargetCommand(String cmd) {
        if (cmd == null || cmd.isEmpty()) return false;
        try {
            return Pattern.compile(
                    "(?is)(\\bpm\\s+(uninstall|disable|disable-user|suspend|force-stop|hide|block|clear)\\b|"
                            + "\\bam\\s+force-stop\\b|"
                            + "\\bcmd\\s+package\\s+(uninstall|suspend|disable|clear)\\b)"
                            + "[^\\n]*(com\\.youlong\\.(hd|tool))").matcher(cmd).find();
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isInternalScriptPath(Context ctx, String path) {
        if (ctx == null || path == null) return false;
        String pkg = ctx.getPackageName();
        return path.startsWith("/data/user/0/" + pkg + "/")
                || path.startsWith("/data/data/" + pkg + "/")
                || path.startsWith("/data/adb/youlong/tmp/")
                || path.startsWith("/data/local/tmp/youlong/")
                || path.startsWith("/data/adb/youlong/")
                
                || path.equals("/data/adb/service.d/stellar.sh");
    }

    private static boolean isWhitelistedApp(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        try {
            String raw = ctx.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getString("whitelist_pkgs", "");
            if (raw == null || raw.isEmpty()) return false;
            for (String p : raw.split(",")) {
                if (p.trim().equals(pkg)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    






    private static void handleBlocked(Context ctx, File f) {
        try {
            JSONObject o = new JSONObject(new String(readAll(f), StandardCharsets.UTF_8));
            String op = o.optString("op", "删除");
            String path = decodeB64(o.optString("path_b64", ""));
            
            if ("danger".equals(op)) {
                PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                        "危险删除已强制拦截：" + path,
                        "该操作命中系统分区/用户数据等危险删除路径，已直接阻止，不提供允许。");
            } else if ("command".equals(op)) {
                PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                        "危险命令已强制拦截：" + path,
                        "该命令命中毁灭级危险规则（删除系统分区/用户数据等），已直接阻止，不提供允许。");
            } else {
                PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                        "删除已被拦截：" + path,
                        "检测到危险删除行为，已阻止此威胁。");
            }
            try {
                RuntimeEventLog.log(ctx, "DELETE", "blocked op=" + op + " path=" + path);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        } finally {
            
            f.delete();
        }
    }

    
    private static String decide(Context ctx, int uid, String pkg, String cmd, String reqId,
                                 roro.stellar.server.service.process.policy.ScriptFacts[] factsOut) {
        
        
        
        
        
        
        
        
        if (pkg != null && pkg.equals(ctx.getPackageName())) {
            return PhoenixCommandGuard.ALLOW;
        }
        
        try {
            if (isWhitelistedApp(ctx, pkg)) {
                RuntimeEventLog.log(ctx, "ROOT", "白名单应用无条件放行 pkg=" + pkg + " cmd=" + cmd);
                return PhoenixCommandGuard.ALLOW;
            }
        } catch (Throwable ignored) {
        }
        roro.stellar.server.service.process.policy.ScriptFacts facts = null;
        try {
            facts = CommandAudit.review(cmd);
            if (factsOut != null && factsOut.length > 0) factsOut[0] = facts;
        } catch (Throwable ignored) {
        }

        
        
        
        try {
            String selfScript = PhoenixCommandGuard.firstScriptPath(cmd);
            if (selfScript != null && isInternalScriptPath(ctx, selfScript)) {
                RuntimeEventLog.log(ctx, "SCRIPT", "自身内部脚本放行 :: " + selfScript);
                return PhoenixCommandGuard.ALLOW;
            }
        } catch (Throwable ignored) {
        }

        
        try {
            if (facts != null && CommandAudit.hardBlock(facts, cmd)) {
                return PhoenixCommandGuard.confirmRoot(ctx, pkg, cmd, cmd, reqId, facts);
            }
        } catch (Throwable ignored) {
        }

        
        String payloadText = cmd;
        try {
            roro.stellar.server.service.process.policy.ShellPayloadResolver.Result payload =
                    roro.stellar.server.service.process.policy.ShellPayloadResolver.INSTANCE.resolve(cmd);
            if (payload.getDynamic()) {
                return PhoenixCommandGuard.confirmRoot(ctx, pkg,
                        "【动态脚本无法静态审查】\n" + payload.getReason() + "\n\n" + cmd,
                        cmd, reqId, facts);
            }
            payloadText = payload.getResolvedText();
            facts = CommandAudit.review(payloadText);
            if (factsOut != null && factsOut.length > 0) factsOut[0] = facts;
        } catch (Throwable ignored) {
        }

        PhoenixCommandGuard.RootScriptReview scriptReview = null;
        try {
            scriptReview = PhoenixCommandGuard.reviewRootScript(ctx, cmd);
        } catch (Throwable ignored) {
        }
        String scriptContent = scriptReview == null || scriptReview.content == null
                ? "" : scriptReview.content;
        boolean unreadableScript = scriptReview != null && !scriptReview.readable;
        boolean dynamicScript = unreadableScript
                || (scriptReview != null && scriptReview.encrypted)
                || ApprovalPolicy.isEncryptedOrDynamic(cmd)
                || ApprovalPolicy.isEncryptedOrDynamic(payloadText)
                || scriptContent.indexOf('\u0000') >= 0;
        String display = cmd;
        if (!scriptContent.isEmpty()) {
            display = cmd + "\n\n【脚本内容】\n"
                    + (scriptContent.length() > 12000
                    ? scriptContent.substring(0, 12000) + "\n…（内容过长，已截断预览）"
                    : scriptContent);
            try {
                roro.stellar.server.service.process.policy.ScriptFacts combined = CommandAudit.review(payloadText + "\n" + scriptContent);
                facts = combined;
                if (factsOut != null && factsOut.length > 0) factsOut[0] = combined;
                
                
                if (CommandAudit.hardBlock(combined, payloadText + "\n" + scriptContent)) {
                    try {
                        PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                                "检测到疑似拼接 youlong",
                                "脚本通过变量赋值拼接 com.youlong.hd，已直接阻止。\n\n" + display);
                    } catch (Throwable ignored) {
                    }
                    RuntimeEventLog.log(ctx, "SCRIPT", "root 脚本拼接硬拦截 :: " + display);
                    return PhoenixCommandGuard.DENY_BLOCKED;
                }
            } catch (Throwable ignored) {
            }
        }
        if (dynamicScript) {
            
            try {
                PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                        "检测到加密/动态 shell 载荷",
                        "该命令通过 printf/echo/base64 等方式生成脚本后交给 shell，"
                                + "真实内容不可静态确认，已直接阻止。\n\n"
                                + (unreadableScript ? "脚本文件无法读取。\n" : "") + display);
            } catch (Throwable ignored) {
            }
            RuntimeEventLog.log(ctx, "SCRIPT", "root 动态脚本硬拦截 :: " + display);
            return PhoenixCommandGuard.DENY_BLOCKED;
        }
        String scriptPath = null;
        try {
            scriptPath = PhoenixCommandGuard.firstScriptPath(cmd);
            
            if (scriptPath != null && isInternalScriptPath(ctx, scriptPath)) {
                return PhoenixCommandGuard.ALLOW;
            }
        } catch (Throwable ignored) {
        }
        roro.stellar.server.service.process.policy.DangerousScriptDetector.Detection det = null;
        try {
            det = roro.stellar.server.service.process.policy.DangerousScriptDetector.INSTANCE
                    .detect(payloadText + "\n" + scriptContent);
        } catch (Throwable ignored) {
        }
        if (det != null) {
            boolean block = det.getAction()
                    == roro.stellar.server.service.process.policy.DangerousScriptDetector.Action.BLOCK;
            if (block) {
                try {
                    PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                            "检测到危险脚本",
                            det.getLabel() + "\n\n" + display);
                } catch (Throwable ignored) {
                }
                RuntimeEventLog.log(ctx, "SCRIPT",
                        "root 脚本硬拦截 " + det.getLabel() + " :: " + display);
                return PhoenixCommandGuard.DENY_BLOCKED;
            }
            try {
                return PhoenixCommandGuard.confirmRoot(ctx, pkg,
                        "【需要确认】" + det.getLabel() + "\n\n" + display,
                        cmd, reqId, facts);
            } catch (Throwable t) {
                return PhoenixCommandGuard.NO_UI;
            }
        }
        
        
        if (isAppControlCommand(payloadText + "\n" + scriptContent)) {
            try {
                return PhoenixCommandGuard.confirmRoot(ctx, pkg,
                        "【需要确认】普通应用卸载/冻结/强停\n\n" + display,
                        cmd, reqId, facts);
            } catch (Throwable ignored) {
                return PhoenixCommandGuard.NO_UI;
            }
        }
        
        
        
        if (PhoenixCommandGuard.isUnboundedShellWrapper(cmd)) {
            try {
                PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                        "检测到不受控 root shell",
                        "请改用 sh 脚本文件，或交互式 su 逐条审批"
                                + "（xargs/find/timeout 等套 shell 已被拒绝）");
            } catch (Throwable ignored) {
            }
            return PhoenixCommandGuard.DENY_BLOCKED;
        }
        
        if (isProtectedTargetCommand(payloadText + "\n" + scriptContent)) {
            try {
                PhoenixCommandGuardOverlay.notifyBlocked(ctx,
                        "检测到卸载/冻结游龙安全护盾",
                        "该命令尝试卸载、冻结或停用游龙安全护盾/游龙工具，已被直接拦截");
            } catch (Throwable ignored) {
            }
            return PhoenixCommandGuard.DENY_BLOCKED;
        }
        
        if ("__YL_ROOT_SHELL__".equals(cmd)) {
            return PhoenixCommandGuard.ALLOW;
        }
        try {
            if (pkg != null && CommandAudit.isBlacklistedApp(ctx, pkg)) {
                return PhoenixCommandGuard.DENY_VIRUSDB;
            }
        } catch (Throwable ignored) {
        }
        
        return PhoenixCommandGuard.ALLOW;
    }

    private static Thread startHeartbeat(final File hb, final AtomicBoolean stop) {
        Thread t = new Thread(() -> {
            while (!stop.get()) {
                try {
                    writeAtomic(hb, "1");
                    Thread.sleep(2000);
                } catch (Throwable ignored) {
                    return;
                }
            }
        }, "ylroot-hb");
        t.setDaemon(true);
        t.start();
        return t;
    }

    
    private static void writeAtomic(File f, String content) {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (FileOutputStream fo = new FileOutputStream(tmp)) {
            fo.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            
            tmp.delete();
            return;
        }
        if (!tmp.renameTo(f)) {
            
            tmp.delete();
        }
        
        f.setReadable(true, false);
    }

    private static byte[] readAll(File f) throws Exception {
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }
}
