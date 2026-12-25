// 守护逻辑
package com.youlong.hd;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;






















public class RootProxyService extends Service {

    private static final String CHANNEL = "root_proxy";
    private static final int NOTIFY_ID = 0x5D27;

    
    private volatile boolean watchdogRunning = false;
    
    private volatile boolean dbWatchRunning = false;
    private Thread dbWatchThread;
    private Thread watchdogThread;

    
    private static final String PROTECT_STATE = "/data/local/tmp/youlong/protect_state";
    private volatile String lastProtectState = "";

    @Override
    public void onCreate() {
        super.onCreate();
        createChannel();
        try {
            Notification n = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                    .setContentTitle("防格机运行中")
                    .setContentText("所有应用的 root 请求都要先经本应用审查")
                    .setOngoing(true)
                    .build();
            startForeground(NOTIFY_ID, n);
        } catch (Throwable tr) {
            android.util.Log.w("RootProxyService", "startForeground 失败", tr);
        }
        refreshProtectState();
        try {
            RootProxy.startBroker(this);
        } catch (Throwable tr) {
            android.util.Log.w("RootProxyService", "启动 broker 失败", tr);
        }
        
        try {
            com.youlong.hd.shield.YlgateModule.refreshGateBinary(this);
        } catch (Throwable ignored) {
        }
        
        try {
            com.youlong.hd.shield.YlgateModule.refreshModuleProp(this);
        } catch (Throwable ignored) {
        }
        
        try {
            new Thread(() -> {
                try {
                    String r = com.youlong.hd.shield.YlgateModule.checkForUpdate(this);
                    RuntimeEventLog.log(this, "ROOT", "module_update " + r);
                } catch (Throwable t) {
                    RuntimeEventLog.log(this, "ROOT", "module_update_ex " + t);
                }
            }, "yl-module-update").start();
        } catch (Throwable ignored) {
        }
        
        
        try {
            ScriptGuard.ensureRunning(this);
        } catch (Throwable ignored) {
        }
        
        
        try {
            RootBrokerNotice.ensureRunning(this);
        } catch (Throwable ignored) {
        }
        try {
            com.youlong.hd.shield.ShieldCore.ensureInitialized(this);
        } catch (Throwable ignored) {
        }
        
        try {
            com.youlong.hd.warden.Sentinel.start(this);
        } catch (Throwable ignored) {
        }
        try {
            RuntimeEventLog.log(this, "ROOT",
                    "RootProxyService 启动 pid=" + android.os.Process.myPid());
        } catch (Throwable ignored) {
        }
        startWatchdog();
        startDbWatch();
    }

    









    






    private void startDbWatch() {
        if (dbWatchRunning) return;
        dbWatchRunning = true;
        dbWatchThread = new Thread(() -> {
            long lastMtime = 0L;
            long lastPeriodicKill = 0L;
            while (dbWatchRunning) {
                boolean dbChanged = false;
                try {
                    String m = com.youlong.hd.StellarUtils.runCommand(
                            "stat -c %Y /data/adb/magisk.db 2>/dev/null", 2500).trim();
                    long v = 0L;
                    try {
                        v = Long.parseLong(m);
                    } catch (Throwable ignored) {
                    }
                    if (v > 0 && v != lastMtime) {
                        dbChanged = lastMtime != 0L;
                        if (dbChanged) {
                            try {
                                com.youlong.hd.shield.ShieldCore.reinforceNow(this);
                            } catch (Throwable ignored) {
                            }
                        }
                        lastMtime = v;
                        
                        if (dbChanged) {
                            try {
                                String m2 = com.youlong.hd.StellarUtils.runCommand(
                                        "stat -c %Y /data/adb/magisk.db 2>/dev/null", 2500).trim();
                                lastMtime = Long.parseLong(m2);
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    long now = System.currentTimeMillis();
                    boolean screenOn = true;
                    try {
                        android.os.PowerManager pm = (android.os.PowerManager)
                                getSystemService(POWER_SERVICE);
                        if (pm != null) screenOn = pm.isInteractive();
                    } catch (Throwable ignored) {
                    }
                    
                    boolean shouldKill = dbChanged
                            || (screenOn && now - lastPeriodicKill >= 30_000L);
                    if (shouldKill) {
                        try {
                            RootProxy.killUnauthorizedRootProcesses(this);
                        } catch (Throwable ignored) {
                        }
                        lastPeriodicKill = now;
                    }
                } catch (Throwable ignored) {
                }
                try {
                    Thread.sleep(5000L);
                } catch (InterruptedException e) {
                    break;
                }
            }
        }, "rootproxy-dbwatch");
        dbWatchThread.start();
    }

    private void startWatchdog() {
        if (watchdogRunning) return;
        watchdogRunning = true;
        watchdogThread = new Thread(() -> {
            int tick = 0;
            while (watchdogRunning) {
                try {
                    Thread.sleep(20_000L);
                } catch (InterruptedException e) {
                    break;
                }
                if (!watchdogRunning) break;
                tick++;
                
                refreshProtectState();
                try {
                    RootProxy.autoTakeoverTick(this);
                } catch (Throwable ignored) {
                }
                try {
                    
                    FakeRootBroker.ensureRunning(this);
                } catch (Throwable ignored) {
                }
                try {
                    
                    
                    RootBrokerNotice.ensureRunning(this);
                } catch (Throwable ignored) {
                }
                try {
                    
                    ScriptGuard.ensureRunning(this);
                } catch (Throwable ignored) {
                }
                if (tick % 6 == 0) {
                    try {
                        RootProxy.watchdogTick(this);
                    } catch (Throwable ignored) {
                    }
                    try {
                        
                        
                        com.youlong.hd.shield.ShieldCore.ensureInitialized(this);
                    } catch (Throwable ignored) {
                    }
                    try {
                        
                        com.youlong.hd.shield.YlgateModule.ensureKeeper(this);
                    } catch (Throwable ignored) {
                    }
                }
                
                
                try {
                    
                    com.youlong.hd.shield.ShieldCore.reinforce(this);
                } catch (Throwable ignored) {
                }
            }
        }, "rootproxy-wd");
        watchdogThread.setDaemon(true);
        watchdogThread.start();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        watchdogRunning = false;
        dbWatchRunning = false;
        if (dbWatchThread != null) {
            try {
                dbWatchThread.interrupt();
            } catch (Throwable ignored) {
            }
        }
        if (watchdogThread != null) {
            try {
                watchdogThread.interrupt();
            } catch (Throwable ignored) {
            }
        }
        try {
            stopForeground(true);
        } catch (Throwable ignored) {
        }
        try {
            RuntimeEventLog.log(this, "ROOT", "RootProxyService 停止");
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void createChannel() {
        try {
            if (Build.VERSION.SDK_INT < 26) return;
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL,
                    "防格机", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("接管系统 su，root 请求先审批再执行");
            nm.createNotificationChannel(ch);
        } catch (Throwable ignored) {
        }
    }

    
    public static void ensureStarted(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            Intent i = new Intent(app, RootProxyService.class);
            if (Build.VERSION.SDK_INT >= 26) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable ignored) {
        }
    }

    
    public static void stop(Context context) {
        if (context == null) return;
        try {
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            app.stopService(new Intent(app, RootProxyService.class));
        } catch (Throwable ignored) {
        }
    }

    





    private void refreshProtectState() {
        try {
            String s = readSmall(PROTECT_STATE);
            s = s == null ? "" : s.trim();
            boolean enabled = false;
            try {
                enabled = RootProxy.isEnabled(this);
            } catch (Throwable ignored) {
            }
            
            
            String desired;
            if (enabled && !hbFresh()) {
                desired = "hb-miss";
            } else if (!s.isEmpty()) {
                desired = s;
            } else {
                desired = "healthy";
            }
            if (desired.equals(lastProtectState)) return;
            lastProtectState = desired;
            String text;
            if ("hb-miss".equals(desired)) {
                text = "防护异常：root 代理未响应（正在自动恢复，请稍后重试）";
            } else if (desired.startsWith("restarting")) {
                text = "防护正在自愈：" + desired + "（root 请求会排队，稍后再弹审批）";
            } else if ("healthy".equals(desired)) {
                text = "所有应用的 root 请求都要先经本应用审查";
            } else {
                text = desired;
            }
            NotificationManager nm = (NotificationManager)
                    getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            Notification n = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                    .setContentTitle("防格机")
                    .setContentText(text)
                    .setOngoing(true)
                    .build();
            nm.notify(NOTIFY_ID, n);
        } catch (Throwable ignored) {
        }
    }

    
    private boolean hbFresh() {
        try {
            java.io.File f = new java.io.File("/data/local/tmp/youlong/q/.root_hb");
            if (!f.exists()) return false;
            return System.currentTimeMillis() - f.lastModified() <= 30_000L;
        } catch (Throwable t) {
            return false;
        }
    }

    private static String readSmall(String path) {
        java.io.FileInputStream in = null;
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists()) return null;
            in = new java.io.FileInputStream(f);
            byte[] b = new byte[512];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, "UTF-8");
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                if (in != null) in.close();
            } catch (Throwable ignored) {
            }
        }
    }
}
