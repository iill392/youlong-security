// 业务逻辑
package com.youlong.hd;

import android.app.Application;
import android.content.Context;
import android.os.Process;





public class YouLongApp extends Application {

    
























    @Override
    protected void attachBaseContext(Context base) {
        super.attachBaseContext(base);
        
        
    }

    @Override
    public void onCreate() {
        super.onCreate();

        
        
        
        
        
        CrashLogger.install(this);
        
        StellarHealth.attach(this);
        CrashLogger.event("YouLongApp.onCreate 开始");
        
        new Thread(() -> {
            try { RootProxy.retireFakeMode(this); } catch (Throwable ignored) {}
        }, "yl-retire-fake-root").start();

        
        
        if (!SignatureVerifier.verify(this)) {
            
            CrashLogger.event("签名校验失败，主动终止进程");
            Process.killProcess(Process.myPid());
            System.exit(0);
            return;
        }
        CrashLogger.event("签名校验通过");

        
        
        
        
        try {
            byte[] fp = SignatureVerifier.getCertSha256Fingerprint(this);
            if (fp != null) {
                AssetsEncryptor.setSignatureFingerprint(fp);
            }
            CrashLogger.event("证书指纹已注入（"
                    + (fp == null ? "空" : fp.length + " 字节") + "）");
        } catch (Throwable tr) {
            CrashLogger.event("注入证书指纹失败", tr);
        }

        
        
        try {
            MainActivity.setAppContext(this);
        } catch (Throwable ignored) {
        }

        
        
        
        
        
        
        
        
        
        
        try {
            CrashLogger.event("StellarApplication 初始化开始");
            roro.stellar.manager.StellarApplication.Companion.attachApplication(this);
            roro.stellar.manager.StellarApplication.Companion.init(this);
            roro.stellar.manager.startup.notification.BootStartNotifications.INSTANCE.createChannel(this);
            CrashLogger.event("StellarApplication 初始化完成");
        } catch (Throwable tr) {
            android.util.Log.w("YouLongApp", "StellarApplication init failed", tr);
            CrashLogger.event("StellarApplication 初始化失败", tr);
        }

        
        
        
        try {
            if (isMainProcess()) {
                WhitelistMigration.cleanupAsync(this);
            }
        } catch (Throwable tr) {
            CrashLogger.event("启动旧版系统白名单清理失败", tr);
        }

        
        
        
        
        
        try {
            if (isMainProcess()) {
                VirusContentDb.startPeriodicRefresh(this);
                CrashLogger.event("病毒特征库定时拉取已启动（每 3 分钟）");
            }
        } catch (Throwable tr) {
            CrashLogger.event("启动病毒特征库定时拉取失败", tr);
        }

        
        
        
        try {
            roro.stellar.manager.virusdb.VirusDbAccess.setProvider(
                    new roro.stellar.manager.virusdb.VirusDbAccess.StatusProvider() {
                        @Override
                        public roro.stellar.manager.virusdb.VirusDbSyncStatus status() {
                            return VirusContentDb.syncStatus(YouLongApp.this);
                        }
                    },
                    new roro.stellar.manager.virusdb.VirusDbAccess.SyncTrigger() {
                        @Override
                        public boolean sync(boolean force) {
                            return VirusContentDb.requestSync(YouLongApp.this, force);
                        }
                    }
            );
            CrashLogger.event("病毒库同步桥已注册（内置特权页面可用）");
        } catch (Throwable tr) {
            CrashLogger.event("注册病毒库同步桥失败", tr);
        }

        
        try {
            getSharedPreferences("shield_prefs", MODE_PRIVATE)
                    .edit().putBoolean("auto_block_on", true).apply();
        } catch (Throwable ignored) {
        }

        
        try {
            if (isMainProcess()) {
                UpgradeCacheCleaner.maybeClean(this);
            }
        } catch (Throwable tr) {
            CrashLogger.event("升级缓存清理失败", tr);
        }

        
        try {
            ServerRestartManager.checkAsync(this);
        } catch (Throwable tr) {
            CrashLogger.event("启动服务端版本检查失败", tr);
        }

        try {
            RuntimeEventLog.log(this, "APP",
                    "Application 启动，进程=" + (isMainProcess() ? "main" : "other"));
        } catch (Throwable ignored) {
        }

        
        
        try {
            if (isMainProcess()) {
                StellarHealth.onAppStart(this);
            }
        } catch (Throwable tr) {
            CrashLogger.event("启动内置特权健康恢复失败", tr);
        }

        CrashLogger.event("YouLongApp.onCreate 结束");
    }

    






    private boolean isMainProcess() {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream("/proc/self/cmdline");
            byte[] buf = new byte[256];
            int n = in.read(buf);
            if (n <= 0) return true;
            int end = 0;
            while (end < n && buf[end] != 0) end++;
            String name = new String(buf, 0, end, "UTF-8").trim();
            return getPackageName().equals(name);
        } catch (Throwable tr) {
            return true;
        } finally {
            if (in != null) {
                try { in.close(); } catch (Throwable ignored) {}
            }
        }
    }
}
