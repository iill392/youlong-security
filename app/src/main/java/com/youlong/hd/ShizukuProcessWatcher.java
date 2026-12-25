// 守护逻辑
package com.youlong.hd;

import android.content.Context;
import android.util.Log;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;




















public final class ShizukuProcessWatcher {

    private static final String TAG = "ShizukuProcessWatcher";

    















    private static final long INTERVAL_SCREEN_ON_MS = 300L;
    private static final long INTERVAL_SCREEN_OFF_MS = 1200L;
    
    private static final long DISCOVERY_INTERVAL_MS = 30_000L;

    
    private static final String[] SERVER_MARKERS = {"shizuku_server", "youlong_server", "sysd"};

    
    private static final String SELF_PKG = "com.youlong.hd";

    
    private static final Pattern READONLY = Pattern.compile(
            "^(cat|ls|stat|test|id|whoami|ps|pidof|pgrep|getprop|dumpsys|"
                    + "pm\\s+list|cmd\\s+package\\s+(list|path|resolve-activity)|"
                    + "echo|printf|date|uptime|uname|df|md5|sha1sum|wc|head|tail|grep)\\b",
            Pattern.CASE_INSENSITIVE);

    
    private static final Pattern DANGEROUS = Pattern.compile(
            "(?i)("
                    + "\\bpm\\s+(uninstall|install|disable-user|disable|suspend|unsuspend|hide|unhide|clear|grant|revoke)\\b"
                    + "|\\bcmd\\s+package\\s+(uninstall|install|disable-user|suspend|unsuspend|clear|set-user-restriction)\\b"
                    + "|\\bpm\\s+-[kK]\\b"
                    + "|\\bsettings\\s+put\\b"
                    + "|\\bappops\\s+set\\b"
                    + "|\\bam\\s+(force-stop|kill|kill-all|set-standby-bucket)\\b"
                    + "|\\b(reboot|shutdown|halt)\\b"
                    + "|\\bsvc\\s+(power|data|wifi|bluetooth)\\b"
                    + "|\\bsetprop\\b"
                    + "|\\brm\\s+(?:-[A-Za-z]+\\s+)*/\\S*"
                    + "|\\bchmod\\s+[0-7]{3,4}\\s+/\\S*"
                    + "|\\bchown\\s+\\S+\\s+/\\S*"
                    + "|\\bcontent\\s+(insert|update|delete)\\b"
                    + "|\\b(killall|pkill)\\b"
                    
                    + "|\\bkill\\s+(?:-\\S+\\s+)*\\d+\\b"
                    + "|\\bdd\\s+.*\\bof=/\\S*"
                    + "|\\b(mount|umount)\\b"
                    + "|\\biptables\\b"
                    + ")");
    private static final Pattern APK_OWNER = Pattern.compile(
            "/([A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+)-[^/\\s]+/base\\.apk");

    private final Context context;
    private volatile boolean running;
    private Thread thread;

    
    private final Set<Integer> killedPids = new HashSet<>();

    
    private volatile String cachedServerPids = "";
    
    private final Set<Integer> cachedOwnServerPids = new HashSet<>();
    
    private long lastDiscoveryAt = 0L;

    public ShizukuProcessWatcher(Context context) {
        this.context = context.getApplicationContext();
    }

    public void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "youlong-shizuku-watch");
        thread.setDaemon(true);
        thread.start();
    }

    public void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    private void loop() {
        while (running) {
            long interval = INTERVAL_SCREEN_ON_MS;
            try {
                interval = ScreenState.isScreenOn(context)
                        ? INTERVAL_SCREEN_ON_MS : INTERVAL_SCREEN_OFF_MS;
                scanOnce();
            } catch (Throwable tr) {
                Log.w(TAG, "scan 异常", tr);
            }
            if (!running) break;
            try {
                Thread.sleep(interval);
            } catch (InterruptedException e) {
                break;
            }
        }
    }

    



    private void scanOnce() {
        if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
            cachedServerPids = "";
            cachedOwnServerPids.clear();
            return;
        }

        long now = System.currentTimeMillis();
        if (cachedServerPids.isEmpty()
                || now - lastDiscoveryAt >= DISCOVERY_INTERVAL_MS) {
            lastDiscoveryAt = now;
            discoverServerPids();
        }
        if (cachedServerPids.isEmpty()) return;

        String out = StellarUtils.runCommand(buildChildrenScanCommand(), 2500);
        if (out == null || out.isEmpty() || out.startsWith("ERROR:")) return;

        
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] p = t.split("\\|", 4);
            if (p.length < 3) continue;
            String pidStr = p[0].trim();
            String ppidStr = p[1].trim();
            String cmd = p[2].trim();
            if (pidStr.isEmpty() || !pidStr.matches("\\d+")) continue;
            if (cmd.isEmpty()) continue;
            
            
            
            
            int ppid = parseIntOr(ppidStr, -1);
            if (ppid > 0 && cachedOwnServerPids.contains(ppid)) continue;
            if (p.length >= 4) {
                String owner = serverOwnerPackage(p[3]);
                if (owner != null && VirusAutoScanner.isWhitelisted(context, owner)) continue;
            }
            if (isServerRestartCommand(cmd)) continue;
            
            
            String body = readScriptBody(cmd);
            if (body != null && (body.isEmpty() || isDangerous(withoutServerRestarts(body)))) {
                int pid = parseIntOr(pidStr, -1);
                if (pid > 0 && killedPids.add(pid)) {
                    killAndAudit(pid, cmd + " => "
                            + (body.isEmpty() ? "<脚本内容不可读，按可疑处理>"
                            : body.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ")));
                }
                continue;
            }
            
            
            String decoded = decodePayload(cmd);
            if (decoded != null) {
                String inner = readScriptBody(decoded);
                String text = inner != null ? inner : decoded;
                if (isDangerous(withoutServerRestarts(text))) {
                    int pid = parseIntOr(pidStr, -1);
                    if (pid > 0 && killedPids.add(pid)) {
                        killAndAudit(pid, cmd + " => " + text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " "));
                    }
                    continue;
                }
            }
            if (!isDangerous(cmd)) continue;
            int pid = parseIntOr(pidStr, -1);
            if (pid <= 0) continue;
            if (!killedPids.add(pid)) continue;
            killAndAudit(pid, cmd);
        }

        
        if (killedPids.size() > 256) killedPids.clear();
    }

    



    private void discoverServerPids() {
        Set<Integer> all = new HashSet<>();
        Set<Integer> own = new HashSet<>();
        String out = StellarUtils.runCommand(
                
                
                
                "for p in $(pgrep -f shizuku_server 2>/dev/null); do "
                        + "e=$(readlink /proc/$p/exe 2>/dev/null); "
                        + "grep -q yl_exec_hook /proc/$p/maps 2>/dev/null && continue; "
                        + "case \"$e\" in *app_process*) echo \"$p|s\";; esac; done; "
                        + "for p in $(pgrep -f youlong_server 2>/dev/null); do "
                        + "e=$(readlink /proc/$p/exe 2>/dev/null); "
                        + "grep -q yl_exec_hook /proc/$p/maps 2>/dev/null && continue; "
                        + "case \"$e\" in *app_process*) echo \"$p|y\";; esac; done; "
                        + "for p in $(pgrep -f sysd 2>/dev/null); do "
                        + "e=$(readlink /proc/$p/exe 2>/dev/null); "
                        + "grep -q yl_exec_hook /proc/$p/maps 2>/dev/null && continue; "
                        + "case \"$e\" in *app_process*) echo \"$p|y\";; esac; done; "
                        + "for p in $(pgrep -f stellar_server 2>/dev/null); do "
                        + "e=$(readlink /proc/$p/exe 2>/dev/null); "
                        + "grep -q yl_exec_hook /proc/$p/maps 2>/dev/null && continue; "
                        + "case \"$e\" in *app_process*) echo \"$p|o\";; esac; done",
                3000);
        parseDiscovery(out, all, own);
        if (all.isEmpty()) {
            
            String legacy = StellarUtils.runCommand(
                    "ps -A -o PID,NAME 2>/dev/null | grep -E '^( *[0-9]+ +)(shizuku_server|youlong_server|sysd|stellar_server)$'",
                    3000);
            if (legacy != null && !legacy.isEmpty() && !legacy.startsWith("ERROR:")) {
                for (String line : legacy.split("\n")) {
                    String s = line.trim();
                    if (s.isEmpty()) continue;
                    int sp = s.indexOf(' ');
                    if (sp <= 0) continue;
                    int pid = parseIntOr(s.substring(0, sp), -1);
                    if (pid <= 0) continue;
                    all.add(pid);
                    if (s.contains("youlong_server") || s.contains("sysd")) own.add(pid);
                }
            }
        }
        cachedOwnServerPids.clear();
        cachedOwnServerPids.addAll(own);
        StringBuilder sb = new StringBuilder();
        for (Integer pid : all) sb.append(pid).append(' ');
        cachedServerPids = sb.toString().trim();
    }

    private void parseDiscovery(String out, Set<Integer> all, Set<Integer> own) {
        if (out == null || out.isEmpty() || out.startsWith("ERROR:")) return;
        for (String line : out.split("\n")) {
            String s = line.trim();
            if (s.isEmpty()) continue;
            int bar = s.indexOf('|');
            String pidStr = bar > 0 ? s.substring(0, bar) : s;
            int pid = parseIntOr(pidStr, -1);
            if (pid <= 0) continue;
            all.add(pid);
            if (bar > 0 && bar + 1 < s.length() && s.charAt(bar + 1) == 'y') own.add(pid);
        }
    }

    






    private String buildChildrenScanCommand() {
        StringBuilder sb = new StringBuilder(420);
        sb.append("for s in ").append(cachedServerPids).append("; do ");
        sb.append("sc=$(tr '\\000' ' ' < /proc/$s/cmdline 2>/dev/null | head -c 2048); ");
        sb.append("for t in /proc/$s/task/*; do ");
        sb.append("[ -r \"$t/children\" ] || continue; ");
        sb.append("while read -r cs; do ");
        sb.append("for c in $cs; do ");
        sb.append("[ -d /proc/$c ] || continue; ");
        sb.append("n=$(tr '\\000' ' ' < /proc/$c/cmdline 2>/dev/null | head -c 1024); ");
        sb.append("echo \"$c|$s|$n|$sc\"; ");
        sb.append("done; done < \"$t/children\"; ");
        sb.append("done; done");
        return sb.toString();
    }

    private static String serverOwnerPackage(String serverCmdline) {
        if (serverCmdline == null || serverCmdline.isEmpty()) return null;
        try {
            java.util.regex.Matcher m = APK_OWNER.matcher(serverCmdline);
            return m.find() ? m.group(1) : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int parseIntOr(String s, int def) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    



    private static String withoutServerRestarts(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(text.length());
        for (String line : text.split("\n")) {
            String l = line.trim().toLowerCase(Locale.ROOT);
            if (l.isEmpty()) continue;
            if (isServerRestartCommand(l)) continue;
            sb.append(line).append('\n');
        }
        return sb.toString();
    }

    



    private static String decodePayload(String cmd) {
        try {
            String s = cmd == null ? "" : cmd;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("(?s)(?:echo|printf)\\s+'([A-Za-z0-9+/=\\s]{16,})'\\s*\\|\\s*base64\\s+-d")
                    .matcher(s);
            if (m.find()) {
                String b = m.group(1).replaceAll("\\s+", "");
                byte[] raw = android.util.Base64.decode(b, android.util.Base64.DEFAULT);
                if (raw != null && raw.length > 0) {
                    return new String(raw, java.nio.charset.StandardCharsets.UTF_8);
                }
            }
            java.util.regex.Matcher c = java.util.regex.Pattern
                    .compile("(?s)\\bsh\\s+-c\\s+(['\"])(.*?)\\1").matcher(s);
            if (c.find() && c.group(2) != null && !c.group(2).isEmpty()) {
                return c.group(2);
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    



    private String readScriptBody(String cmd) {
        try {
            String s = cmd == null ? "" : cmd.trim();
            String p;
            if (s.startsWith("sh ")) p = s.substring(3).trim();
            else if (s.startsWith("/system/bin/sh ")) p = s.substring(14).trim();
            else return null;
            if (p.startsWith("'") && p.indexOf('\'', 1) > 0) {
                p = p.substring(1, p.indexOf('\'', 1));
            } else {
                int sp = p.indexOf(' ');
                if (sp > 0) p = p.substring(0, sp);
            }
            if (p.isEmpty() || p.contains("..") || !p.endsWith(".sh")) return null;
            String q = p.replace("'", "'\\''");
            
            
            String out = StellarUtils.runCommand(
                    "[ -f '" + q + "' ] && cat '" + q + "' 2>/dev/null || echo __YL_NOFILE__", 800);
            if (out == null || out.startsWith("ERROR:")) return "";
            if (out.contains("__YL_NOFILE__")) return null;
            if (out.length() > 65536) return "";
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    



    private static boolean isServerRestartCommand(String cmd) {
        String s = cmd == null ? "" : cmd.trim().toLowerCase(Locale.ROOT);
        if (!s.contains("killall") && !s.contains("pkill")) return false;
        
        if (s.contains(";") || s.contains("&&") || s.contains("||") || s.contains("\n")) return false;
        if (s.contains(SELF_PKG) || s.contains("youlong")) return false;
        
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("(?:killall|pkill)\\s+(?:-\\S+\\s+)*([a-z0-9_.\\-]+)")
                .matcher(s);
        if (!m.find()) return false;
        String target = m.group(1);
        return target.endsWith("server") || target.endsWith("daemon") || target.endsWith("service")
                || target.endsWith("_server") || target.contains("-server");
    }

    private boolean isDangerous(String cmd) {        String s = cmd.trim();
        if (s.isEmpty()) return false;
        String lower = s.toLowerCase(Locale.ROOT);

        
        boolean mentionsUs = lower.contains(SELF_PKG) || lower.contains("youlong");
        if (mentionsUs
                && (lower.contains("uninstall") || lower.contains("disable")
                    || lower.contains("suspend") || lower.contains("clear")
                    || lower.contains("force-stop") || lower.contains("kill"))) {
            return true;
        }
        
        if (lower.contains("youlong_guard") || lower.contains("youlong_frozen_list")) {
            return true;
        }
        
        
        if (lower.contains("stellar_guard/virus_db")) {
            return false;
        }
        
        boolean hasRedirection = lower.contains(">") || lower.contains("<") || lower.contains("|")
                || lower.contains("`") || lower.contains("$(");
        if (!hasRedirection && READONLY.matcher(s).find()) return false;
        return DANGEROUS.matcher(s).find();
    }

    private void killAndAudit(int pid, String cmd) {
        String result = "";
        try {
            
            result = StellarUtils.runCommand("kill -9 " + pid + " 2>/dev/null; echo KILLED", 1500);
        } catch (Throwable tr) {
            Log.w(TAG, "kill 失败 pid=" + pid, tr);
        }
        Log.w(TAG, "已阻止 Shizuku 子进程 pid=" + pid + " cmd=" + cmd + " => " + result);
        try {
            RuntimeEventLog.log(context, "SHIZUKU-WD",
                    "已阻止 Shizuku 子进程 pid=" + pid + "，命令: " + cmd);
        } catch (Throwable ignored) {}
        
        
        try {
            String line = "{\"ts\":\"" + System.currentTimeMillis() + "\",\"source\":\"wd\","
                    + "\"pkg\":\"\",\"uid\":\"\",\"kind\":\"process\",\"decision\":\"DENY_WD_KILL\","
                    + "\"argv\":\"" + cmd.replace("\\", "\\\\").replace("\"", "\\\"")
                    + "\",\"pid\":\"" + pid + "\"}";
            String quoted = line.replace("'", "'\\''");
            StellarUtils.runCommand(
                    "mkdir -p /data/local/tmp/stellar_guard; printf '%s\\n' '" + quoted
                            + "' >> /data/local/tmp/stellar_guard/shell_audit.jsonl", 2000);
        } catch (Throwable ignored) {}
    }
}
