// 特权逻辑
package com.youlong.hd;

import android.content.Context;
import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import roro.stellar.server.service.process.policy.ScriptFacts;

















final class FakeRootBroker {

    private static final String DIR = "/data/local/tmp/youlong_fake";
    private static final String QDIR = DIR + "/q";
    private static final long POLL_MS = 300L;

    private static final Object LOCK = new Object();
    private static final Set<String> INFLIGHT = ConcurrentHashMap.newKeySet();
    private static volatile boolean running = false;
    private static Thread thread;

    private FakeRootBroker() {
    }

    
    static void ensureRunning(Context c) {
        if (c == null || !RootProxy.isEnabled(c) || !RootProxy.isFakeMode(c)) {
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
            }, "yl-fake-root");
            thread.setDaemon(true);
            thread.start();
        }
    }

    static void stop() {
        synchronized (LOCK) {
            running = false;
            if (thread != null) {
                thread.interrupt();
                thread = null;
            }
        }
    }

    
    static boolean isBusy() {
        return running && !INFLIGHT.isEmpty();
    }

    private static void loop() {
        while (running) {
            try {
                Context ctx = MainActivity.getAppContext();
                if (ctx == null) {
                    sleep(1000L);
                    continue;
                }
                if (!RootProxy.isFakeMode(ctx)) {
                    running = false;
                    break;
                }
                pollOnce(ctx);
            } catch (Throwable t) {
                
            }
            sleep(POLL_MS);
        }
    }

    private static void pollOnce(Context c) {
        String ls = sh("ls -1 " + QDIR + " 2>/dev/null", 3000);
        if (ls == null || ls.trim().isEmpty()) return;
        String mode = sh("cat " + QDIR + "/.cap 2>/dev/null", 1000);
        if (mode == null || !mode.contains("stdin")) {
            
            sh("printf '%s' 'stdin' > " + QDIR + "/.cap 2>/dev/null; chmod 0666 " + QDIR + "/.cap 2>/dev/null", 3000);
        }
        for (String name : ls.split("\n")) {
            String n = name.trim();
            if (!n.endsWith(".req")) continue;
            final String id = n.substring(0, n.length() - 4);
            if (id.isEmpty() || !INFLIGHT.add(id)) continue;
            try {
                handle(c, id);
            } catch (Throwable t) {
                deny(c, id, "游龙安全护盾：伪 root 处理失败（" + t.getClass().getSimpleName() + "），命令未执行");
                cleanup(id);
            } finally {
                INFLIGHT.remove(id);
            }
        }
    }

    private static void handle(Context c, String id) {
        
        sh("printf '1' > " + QDIR + "/" + id + ".ack 2>/dev/null; chmod 0666 "
                + QDIR + "/" + id + ".ack 2>/dev/null", 3000);

        String b64 = sh("cat " + QDIR + "/" + id + ".req 2>/dev/null", 3000);
        if (b64 == null) b64 = "";
        b64 = b64.replace("\r", "").replace("\n", "").trim();
        String cmd = "";
        try {
            cmd = new String(Base64.decode(b64, Base64.NO_WRAP), StandardCharsets.UTF_8);
        } catch (Throwable ignored) {
        }
        if (cmd.trim().isEmpty()) {
            cleanup(id);
            return;
        }
        int uid = parseInt(firstLine(sh("stat -c %u " + QDIR + "/" + id + ".req 2>/dev/null", 3000)), -1);
        String pkg = null;
        String bucket = "unknown";
        try {
            PeerUid.Attr attr = PeerUid.attribute(uid);
            if (PeerUid.Attr.UNIQUE.equals(attr.state)) {
                pkg = attr.pkg;
                bucket = "attributed";
            } else if (PeerUid.Attr.SHARED.equals(attr.state)) {
                bucket = "shared";
            }
        } catch (Throwable ignored) {
        }

        ScriptFacts facts = null;
        String decision;
        String message;
        if (pkg != null && VirusAutoScanner.isWhitelisted(c, pkg)) {
            
            decision = "ALLOW_NO_ROOT_FAIL";
            message = "游龙安全护盾：白名单应用已放行（本机没有真实 root，命令未执行）";
        } else try {
            facts = CommandAudit.review(cmd);
            
            
            if (CommandAudit.hardBlock(facts, cmd) || CommandAudit.isDangerous(facts)) {
                decision = "DENY_DANGEROUS";
                message = "游龙安全护盾：已拦截恶意/高危 root 命令（未执行）";
                
                
                try {
                    String sig = facts == null ? "" : ("score=" + facts.getScore()
                            + (facts.getSignals() == null || facts.getSignals().isEmpty()
                            ? "" : " 命中危险规则"));
                    PhoenixCommandGuardOverlay.decide(c, cmd, true, id, sig, "极高");
                } catch (Throwable ignored) {
                }
            } else {
                String verdict = PhoenixCommandGuard.confirmRoot(c, pkg, cmd, cmd, id, facts);
                if (PhoenixCommandGuard.isAllow(verdict)) {
                    
                    decision = "ALLOW_NO_ROOT_FAIL";
                    message = "游龙安全护盾：设备无法获取 root 权限，无法执行（已放行，但本机没有真实 root）";
                } else {
                    decision = verdict == null ? "DENY_USER" : verdict;
                    message = denyMessage(verdict);
                }
            }
        } catch (Throwable t) {
            decision = "DENY_NO_UI";
            message = "游龙安全护盾：确认界面没有起来，命令未执行";
        }
        writeResponse(id, decision, message);
        try {
            CommandAudit.record(c, "fake", pkg, cmd, facts, decision, id,
                    PhoenixCommandGuard.titlePkgOf(cmd), bucket, uid,
                    PhoenixCommandGuard.allowKey8(pkg, PhoenixCommandGuard.MODE_ROOT, cmd));
        } catch (Throwable ignored) {
        }
        try {
            RuntimeEventLog.log(c, "ROOT", "伪 root " + decision
                    + " pkg=" + (pkg == null ? "?" : pkg) + " :: " + brief(cmd));
        } catch (Throwable ignored) {
        }
        cleanup(id);
    }

    private static void writeResponse(String id, String decision, String message) {
        String msgB64 = Base64.encodeToString(message.getBytes(StandardCharsets.UTF_8),
                Base64.NO_WRAP);
        String payload;
        if ("ALLOW_NO_ROOT_FAIL".equals(decision)) {
            
            payload = "OK 1 @" + msgB64;
        } else {
            payload = "DENY " + msgB64;
        }
        sh("printf '%s' '" + shellQuote(payload) + "' > " + QDIR + "/" + id + ".resp 2>/dev/null; chmod 0666 "
                + QDIR + "/" + id + ".resp 2>/dev/null", 3000);
    }

    private static void deny(Context c, String id, String message) {
        writeResponse(id, "DENY", message);
        cleanup(id);
    }

    private static String denyMessage(String verdict) {
        if (PhoenixCommandGuard.DENY_VIRUSDB.equals(verdict)) {
            return "游龙安全护盾：该应用已被标记为恶意，root 命令未执行";
        }
        if (PhoenixCommandGuard.DENY_HARD.equals(verdict)) {
            return "游龙安全护盾：已拦截高危 root 命令（未执行）";
        }
        if (PhoenixCommandGuard.NO_UI.equals(verdict)) {
            return "游龙安全护盾：确认界面没有起来，命令未执行";
        }
        return "游龙安全护盾：已拒绝此次 root 请求，命令未执行";
    }

    private static void cleanup(String id) {
        sh("rm -f " + QDIR + "/" + id + ".* " + QDIR + "/" + id + ".req 2>/dev/null", 2000);
    }

    private static String sh(String cmd, int timeout) {
        try {
            return StellarUtils.runCommand(cmd, timeout);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return (i >= 0 ? s.substring(0, i) : s).trim();
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    private static String brief(String cmd) {
        String s = cmd.replace('\n', ' ').trim();
        return s.length() > 120 ? s.substring(0, 120) + "…" : s;
    }

    private static String shellQuote(String s) {
        return s.replace("'", "'\\''");
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
