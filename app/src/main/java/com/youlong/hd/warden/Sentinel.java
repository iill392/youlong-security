// 守护逻辑
package com.youlong.hd.warden;

import android.content.Context;

import com.youlong.hd.ChannelState;
import com.youlong.hd.RootProxy;
import com.youlong.hd.RuntimeEventLog;
import com.youlong.hd.StellarUtils;
import com.youlong.hd.shield.ShieldAudit;

import java.util.HashSet;
import java.util.Set;




















public final class Sentinel {

    private static final long TICK_MS = 60_000L;
    private static final String PREFS = "shield_prefs";
    private static final String KEY_FREEZE = "sentinel_freeze";

    private static volatile boolean running = false;
    private static Thread thread;
    private static String baselineEnforce = null;
    private static String baselineModules = null;
    private static long baselineDbMtime = -1L;
    private static volatile boolean brokerDownReported = false;
    private static final Set<String> SEEN_ROOT_PIDS = new HashSet<>();

    private Sentinel() {
    }

    public static synchronized void start(Context context) {
        if (running) return;
        final Context app = context == null ? null
                : (context.getApplicationContext() == null ? context
                : context.getApplicationContext());
        if (app == null) return;
        running = true;
        thread = new Thread(() -> {
            tick(app);            
            while (running) {
                try {
                    Thread.sleep(TICK_MS);
                } catch (InterruptedException e) {
                    break;
                }
                if (!running) break;
                try {
                    tick(app);
                } catch (Throwable ignored) {
                }
            }
        }, "yl-sentinel");
        thread.setDaemon(true);
        thread.start();
    }

    public static synchronized void stop() {
        running = false;
        if (thread != null) {
            thread.interrupt();
            thread = null;
        }
        baselineEnforce = null;
        baselineModules = null;
        baselineDbMtime = -1L;
        brokerDownReported = false;
        synchronized (SEEN_ROOT_PIDS) {
            SEEN_ROOT_PIDS.clear();
        }
    }

    public static boolean isRunning() {
        return running;
    }

    private static void tick(Context c) {
        if (c == null) return;
        boolean enabled;
        try {
            enabled = RootProxy.isEnabled(c);
        } catch (Throwable t) {
            enabled = false;
        }
        if (!enabled) return;

        
        try {
            String enf = trim(StellarUtils.runCommand("getenforce 2>/dev/null", 3000));
            
            
            
            if (!enf.isEmpty() && !enf.startsWith("ERROR")) {
                if (baselineEnforce == null) {
                    baselineEnforce = enf;
                } else if (!enf.equalsIgnoreCase(baselineEnforce)) {
                    alert(c, "selinux_change", "SELinux 状态变化："
                            + baselineEnforce + " → " + enf);
                    baselineEnforce = enf;
                }
            }
        } catch (Throwable ignored) {
        }

        
        
        
        try {
            String mods = trim(StellarUtils.runCommand(
                    "awk '{print $1}' /proc/modules 2>/dev/null | md5sum | cut -d' ' -f1",
                    4000));
            if (!mods.isEmpty()) {
                if (baselineModules == null) {
                    baselineModules = mods;
                } else if (!mods.equals(baselineModules)) {
                    alert(c, "modules_change", "内核模块列表变化（/proc/modules）");
                    baselineModules = mods;
                }
            }
        } catch (Throwable ignored) {
        }

        
        try {
            String mt = trim(StellarUtils.runCommand(
                    "stat -c %Y /data/adb/magisk.db 2>/dev/null || echo 0", 3000));
            long v = parseLong(mt);
            if (v > 0) {
                if (baselineDbMtime < 0) {
                    baselineDbMtime = v;
                } else if (v != baselineDbMtime) {
                    alert(c, "manager_db_change", "管理器授权库被改动（magisk.db）");
                    baselineDbMtime = v;
                }
            }
        } catch (Throwable ignored) {
        }

        
        try {
            
            
            
            String st = "";
            try {
                st = RootProxy.readStatus();
            } catch (Throwable ignored) {
            }
            boolean claimed = "active".equals(st) || "active-temp".equals(st);
            boolean alive = ChannelState.rootBrokerAlive();
            if (claimed && !alive && !brokerDownReported) {
                brokerDownReported = true;
                alert(c, "broker_down", "root broker 心跳消失：审查链路可能已离线");
                
                
                try {
                    RootProxy.watchdogTick(c);
                } catch (Throwable ignored) {
                }
            } else if (alive) {
                brokerDownReported = false;
            }
        } catch (Throwable ignored) {
        }

        
        try {
            scanRootProcesses(c);
        } catch (Throwable ignored) {
        }
    }

    private static void scanRootProcesses(Context c) {
        String out = StellarUtils.runCommand(
                "for d in /proc/[0-9]*; do "
                        + "[ -r \"$d/status\" ] || continue; "
                        + "ruid=$(awk '/^Uid:/{print $2; exit}' \"$d/status\" 2>/dev/null); "
                        + "euid=$(awk '/^Uid:/{print $3; exit}' \"$d/status\" 2>/dev/null); "
                        + "[ \"$euid\" = \"0\" ] || continue; "
                        + "case \"$ruid\" in ''|*[!0-9]*) continue ;; esac; "
                        + "[ \"$ruid\" -ge 10000 ] || continue; "
                        + "cmd=$(tr -d '\\000' < \"$d/cmdline\" 2>/dev/null | head -c 120); "
                        + "echo \"${d#/proc/}|$ruid|$cmd\"; "
                        + "done", 15000);
        if (out == null) return;
        boolean freeze = prefs(c).getBoolean(KEY_FREEZE, false);
        for (String line : out.split("\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] p = t.split("\\|", 3);
            if (p.length < 2) continue;
            String pid = p[0].trim();
            String ruid = p[1].trim();
            String cmdline = p.length > 2 ? p[2] : "";
            if (pid.isEmpty() || !pid.matches("\\d+")) continue;
            
            String low = cmdline.toLowerCase(java.util.Locale.ROOT);
            if (low.contains("com.youlong.hd") || low.contains("youlong")
                    || low.contains("broker.sh") || low.contains("stellar")) {
                continue;
            }
            String key = pid + ":" + ruid;
            boolean fresh;
            synchronized (SEEN_ROOT_PIDS) {
                fresh = SEEN_ROOT_PIDS.add(key);
                if (SEEN_ROOT_PIDS.size() > 200) SEEN_ROOT_PIDS.clear();
            }
            if (!fresh) continue;
            String detail = "pid=" + pid + " uid=" + ruid + " cmd=" + cmdline;
            if (freeze) {
                String f = tryFreeze(pid);
                alert(c, "root_process_frozen", "普通应用进程获得 root（已尝试冻结）："
                        + detail + " result=" + f);
            } else {
                alert(c, "root_process", "普通应用进程获得 root：" + detail);
            }
        }
    }

    



    private static String tryFreeze(String pid) {
        try {
            String out = StellarUtils.runCommand(
                    "ok=0; for c in /sys/fs/cgroup/uid_*/pid_" + pid
                            + " /sys/fs/cgroup/pid_" + pid + "; do "
                            + "[ -d \"$c\" ] || continue; "
                            + "if echo 1 > \"$c/cgroup.freeze\" 2>/dev/null; then ok=1; fi; "
                            + "done; [ \"$ok\" = \"1\" ] && echo FROZEN || echo NO_CGROUP",
                    8000);
            return out == null ? "NO_OUTPUT" : out.trim();
        } catch (Throwable t) {
            return "EX:" + t.getClass().getSimpleName();
        }
    }

    private static void alert(Context c, String code, String detail) {
        try {
            RuntimeEventLog.log(c, "SENTINEL", code + " " + detail);
        } catch (Throwable ignored) {
        }
        try {
            ShieldAudit.record(c, "sentinel", -1, "", code, "", "ALERT", detail);
        } catch (Throwable ignored) {
        }
    }

    private static android.content.SharedPreferences prefs(Context c) {
        return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static long parseLong(String s) {
        try {
            String t = s == null ? "" : s.trim();
            int i = t.indexOf('\n');
            if (i > 0) t = t.substring(0, i);
            return Long.parseLong(t);
        } catch (Throwable t) {
            return -1L;
        }
    }
}
