// 守护逻辑
package com.youlong.hd;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.AppOpsManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.app.usage.UsageStats;
import android.app.usage.UsageStatsManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.PixelFormat;
import android.graphics.Color;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.util.Log;
import android.util.SparseIntArray;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;

import com.youlong.hd.shake.ShakeDetector;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import roro.stellar.Stellar;











public class ProtectService extends Service implements SensorEventListener {

    private static final String TAG = "ProtectService";
    private static final String CHANNEL_ID = "shield_channel";
    private static final String WARN_CHANNEL_ID = "shield_warn_channel";
    private static final int NOTIFY_ID = 1001;

    private long startTime;
    private Handler h;
    private Runnable tick;
    private Runnable virusScanTick;
    private Runnable notifyUpdater;
    
    private HandlerThread volumeThread;
    private Handler volumeHandler;
    
    private HandlerThread workThread;
    private Handler workHandler;
    private final java.util.concurrent.atomic.AtomicBoolean scanRunning =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    private final java.util.concurrent.atomic.AtomicBoolean stellarFgCheckRunning =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    
    private boolean shakeSensorRegistered = false;
    
    private boolean volPollActive = false;

    
    

    
    public static final String ACTION_REFRESH = "com.youlong.hd.REFRESH_GUARD";
    private PowerManager.WakeLock wakeLock;
    private int selfDefenseTick = 0;
    
    
    private final Set<String> whitelistCache = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private final Set<String> blacklistCache = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private BroadcastReceiver volRcvr;
    private BroadcastReceiver pkgRcvr;
    
    
    private final SparseIntArray pressBaseVolumes = new SparseIntArray();
    
    
    
    
    private static final long VOL_PRESS_DEDUP_MS = 500L;
    private static final long VOL_PRESS_WINDOW_BASE_MS = 2500L;
    private final java.util.List<VolPress> volPresses = new java.util.ArrayList<>();

    private static final class VolPress {
        final long ts;
        int dir;

        VolPress(long ts, int dir) {
            this.ts = ts;
            this.dir = dir;
        }
    }

    
    
    private static final long VOL_FALLBACK_DEDUP_MS = 350L;
    private long volFallbackLastTs = 0L;
    private String lastWarnPkg = "";
    private long lastWarnTime = 0;
    
    private String lastNotifiedPkg = "";
    private long lastNotifiedAt = 0;
    private AudioManager audioManager;
    private Runnable volPollRunnable;
    
    
    private Runnable rescueNotifLoop;
    private int rescueNotifId = -1;

    



    public static void cancelRescueNotifications(Context ctx) {
        try {
            NotificationManager nm = (NotificationManager) ctx.getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) {
                for (int id = 2000; id < 3000; id++) {
                    nm.cancel(id);
                }
            }
        } catch (Exception ignored) {}
    }

    
    private volatile boolean privilegeWasAlive = false;

    



    private void downgradeModeOnPrivilegeLoss(String reason) {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("shield_prefs", MODE_PRIVATE);
            String mode = sp.getString("shield_mode", "basic");
            if ("basic".equals(mode)) return;
            sp.edit().putString("mode_before_privilege_loss", mode)
                    .putString("shield_mode", "basic").apply();
            dailyForceStopLoop = false;
            finalForceStopLoop = false;
            Log.w(TAG, "内置特权不可用（" + reason + "），模式 " + mode + " 自动降级基础模式");
            RuntimeEventLog.log(this, "AUTO",
                    "内置特权不可用（" + reason + "），模式 " + mode + " 自动降级基础模式");
        } catch (Throwable ignored) {
        }
    }

    
    private void restoreModeAfterPrivilege() {
        try {
            android.content.SharedPreferences sp =
                    getSharedPreferences("shield_prefs", MODE_PRIVATE);
            String saved = sp.getString("mode_before_privilege_loss", "");
            String current = sp.getString("shield_mode", "basic");
            if (!saved.isEmpty() && "basic".equals(current)) {
                sp.edit().putString("shield_mode", saved)
                        .remove("mode_before_privilege_loss").apply();
                Log.i(TAG, "内置特权恢复，还原模式: " + saved);
                RuntimeEventLog.log(this, "AUTO", "内置特权恢复，还原模式 " + saved);
                h.post(() -> Toast.makeText(ProtectService.this,
                        "内置特权已恢复，已还原之前的拦截模式", Toast.LENGTH_LONG).show());
            }
        } catch (Throwable ignored) {
        }
    }

    







    private void reconcileModeWithPrivilege() {
        boolean ready;
        try {
            ready = StellarUtils.isStellarAvailable()
                    && StellarUtils.hasStellarPermission();
        } catch (Throwable t) {
            ready = false;
        }
        if (ready) {
            privilegeWasAlive = true;
            restoreModeAfterPrivilege();
        } else {
            privilegeWasAlive = false;
            
            if (StellarHealth.isRecoveryInProgress()) return;
            downgradeModeOnPrivilegeLoss("巡检/启动");
        }
    }

    private final Stellar.OnBinderDeadListener shizukuDeadListener = () -> {
        privilegeWasAlive = false;
        Log.w(TAG, "内置特权 Binder 断开，启动自动恢复看门狗");
        RuntimeEventLog.log(this, "AUTO", "内置特权 Binder 断开，开始自动恢复");
        StellarHealth.onBinderDead(this);
    };

    private final Stellar.OnBinderReceivedListener stellarBinderReceivedListener = () -> {
        privilegeWasAlive = true;
        StellarHealth.onBinderRestored(this);
        
        try {
            WhitelistActivity.syncToStellarAsync(this);
        } catch (Throwable ignored) {
        }
        
        restoreModeAfterPrivilege();
    };

    
    private SensorManager sensorManager;
    private Vibrator vibrator;
    
    private Sensor shakeSensor;
    private int shakeRecheckTick = 0;
    
    private final ShakeDetector shakeDetector = new ShakeDetector();
    private long lastShakeRescueTime = 0;
    
    
    
    
    
    
    
    
    
    private static final float[] SHAKE_THRESHOLDS = { 10f, 13.5f, 18f };
    private static final int[] SHAKE_HITS_TABLE = { 3, 4, 5 };
    public static final int SHAKE_LEVEL_MIN = 2;
    public static final int SHAKE_LEVEL_MAX = 5;
    public static final int SHAKE_LEVEL_DEFAULT = 4;   
    public static final float SHAKE_CUSTOM_DEFAULT = 18f;
    public static final float SHAKE_CUSTOM_MIN = 5f;
    public static final float SHAKE_CUSTOM_MAX = 41f;
    private static final long SHAKE_RESCUE_COOLDOWN_MS = 6000;

    
    static int readShakeLevel(SharedPreferences prefs) {
        int lv = prefs.getInt("shake_sensitivity", SHAKE_LEVEL_DEFAULT);
        if (lv < SHAKE_LEVEL_MIN) return SHAKE_LEVEL_MIN;
        if (lv > SHAKE_LEVEL_MAX) return SHAKE_LEVEL_MAX;
        return lv;
    }

    
    static float readShakeCustomThreshold(SharedPreferences prefs) {
        float v = prefs.getFloat("shake_custom_threshold", SHAKE_CUSTOM_DEFAULT);
        if (Float.isNaN(v) || Float.isInfinite(v)) return SHAKE_CUSTOM_DEFAULT;
        if (v < SHAKE_CUSTOM_MIN) return SHAKE_CUSTOM_MIN;
        if (v > SHAKE_CUSTOM_MAX) return SHAKE_CUSTOM_MAX;
        return v;
    }

    
    static float readShakeThreshold(SharedPreferences prefs, int level) {
        if (level >= SHAKE_LEVEL_MAX) return readShakeCustomThreshold(prefs);
        return SHAKE_THRESHOLDS[level - SHAKE_LEVEL_MIN];
    }

    
    static int readShakeHits(int level) {
        if (level >= SHAKE_LEVEL_MAX) return 5;
        return SHAKE_HITS_TABLE[level - SHAKE_LEVEL_MIN];
    }
    
    private volatile boolean finalForceStopLoop = false;
    
    
    
    private volatile java.util.List<String> finalForceStopPkgs = null;

    
    
    
    private volatile boolean dailyForceStopLoop = false;
    
    private volatile java.util.List<String> dailyForceStopPkgs = null;

    
    
    
    private Boolean lastA11yAvailable = null;
    
    
    private Boolean lastOverlayAvailable = null;
    
    
    
    
    private volatile java.io.File uninstallForceStopFlag = null;
    
    private volatile boolean dailyOverlayShowing = false;
    
    private volatile boolean dailyAborted = false;
    
    
    private WindowManager.LayoutParams dailyOverlayLp;
    
    
    private volatile View dailyOverlayRoot;
    
    
    
    
    private volatile long dailyOverlayLastShownAt = 0L;
    private static final long DAILY_OVERLAY_REOPEN_DEBOUNCE_MS = 1500L;

    
    
    private static final int VIRUS_RECHECK_EVERY = 50;
    
    
    private static final long VIRUS_SCAN_INTERVAL_MS = 20000L;
    
    private static final long VIRUS_SCAN_IDLE_INTERVAL_MS = 120000L;
    
    private static final long TICK_SCREEN_ON_MS = 10000L;
    private static final long TICK_SCREEN_OFF_MS = 30000L;
    private int virusCheckCount = 0;
    private int virusAppCacheTick = 0;
    
    private volatile java.util.List<String[]> virusAppCache = null;
    
    private volatile boolean virusAppBuilding = false;
    
    
    private final Set<String> virusAutoPending = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    private final Set<String> virusHandledPkgs =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    
    private volatile boolean virusPopupShowing = false;
    
    private final Set<String> virusPopupPkgs = java.util.Collections.newSetFromMap(
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>());
    
    private volatile boolean virusUninstallRunning = false;
    private View virusOverlayView = null;
    private WindowManager virusOverlayWm = null;

    @Override
    public void onCreate() {
        super.onCreate();
        FullActionLog.log(this, "SVC", "ProtectService.onCreate pid="
                + android.os.Process.myPid());

        
        try {
            SelfDefense.prepareScript(this);
        } catch (Throwable tr) {
            Log.w(TAG, "预刷新自保脚本失败", tr);
        }

        
        
        
        
        SharedPreferences bootPrefs = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        
        try {
            if (checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                    == PackageManager.PERMISSION_GRANTED
                    
                    && !bootPrefs.contains("a11y_keep_alive")) {
                A11yKeepAlive.setEnabled(this, true);
                FullActionLog.log(this, "A11Y", "已授予修改系统设置，自动开启权限管理引擎");
            }
        } catch (Throwable ignored) {}

        
        bootPrefs.edit().putBoolean("auto_block_on", true).apply();
        
        
        if ("super".equals(bootPrefs.getString("shield_mode", "basic"))) {
            bootPrefs.edit().putString("shield_mode", "basic").apply();
            Log.i(TAG, "检测到已删除的超级拦截模式，自动回落基础模式");
        }
        boolean protectOn = bootPrefs.getBoolean("protect_on", false);
        boolean shakeOn = bootPrefs.getBoolean("shake_trigger_on", false);
        boolean volOn = bootPrefs.getBoolean("volume_trigger_on", false);
        boolean autoBlockOn = bootPrefs.getBoolean("auto_block_on", true);
        if (!protectOn && !shakeOn && !volOn && !autoBlockOn) {
            Log.w(TAG, "守护/摇动/音量触发/自动拦截均未开启，停止服务");
            stopSelf();
            return;
        }
        Log.i(TAG, "服务启动: protect=" + protectOn + " shake=" + shakeOn
                + " volume=" + volOn + " autoBlock=" + autoBlockOn);
        StellarHealth.setRecoveryListener((ctx, count) -> {
            downgradeModeOnPrivilegeLoss("自动恢复 " + count + " 次失败");
            Toast.makeText(ProtectService.this,
                    "内置特权恢复失败，已回退到基础模式", Toast.LENGTH_LONG).show();
        });

        
        
        
        try {
            if (RootProxy.isEnabled(this)) RootProxy.startBroker(this);
        } catch (Throwable t) {
            Log.w(TAG, "启动 root 反代理服务失败", t);
        }

        
        
        
        SharedPreferences spTime = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        startTime = spTime.getLong("protect_start_time", 0L);
        if (startTime <= 0L) {
            startTime = System.currentTimeMillis();
            spTime.edit().putLong("protect_start_time", startTime).apply();
        }
        h = new Handler(Looper.getMainLooper());
        
        
        
        try { AdSkipService.setKeyFilterEnabled(volOn); } catch (Throwable ignored) {}
        
        volumeThread = new HandlerThread("Shield-VolumePoll");
        volumeThread.start();
        volumeHandler = new Handler(volumeThread.getLooper());
        
        
        workThread = new HandlerThread("Shield-Work");
        workThread.start();
        workHandler = new Handler(workThread.getLooper());
        audioManager = (AudioManager) getSystemService(AUDIO_SERVICE);
        
        if (audioManager != null) {
            StringBuilder sb = new StringBuilder("音量基线: ");
            for (int stream : VOLUME_STREAMS) {
                int v = audioManager.getStreamVolume(stream);
                lastVolumes.put(stream, v);
                pressBaseVolumes.put(stream, v);
                sb.append(streamName(stream)).append("=").append(v).append(" ");
            }
            Log.i(TAG, sb.toString());
        }

        loadWhitelist();
        loadBlacklist();

        
        VirusDb.loadFromCache(this);
        VirusDb.refreshAsync(this);

        createChannels();
        
        
        if (protectOn) {
            startForeground(NOTIFY_ID, buildNotify(null));
        }
        

        
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        if (pm != null) {
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG + ":WakeLock");
            if (wakeLock != null) wakeLock.acquire();
        }

        
        setupKeepAliveAlarm();

        
        
        
        notifyUpdater = () -> {
            updateNotify(null);
            h.postDelayed(notifyUpdater, 60000);
        };
        
        if (protectOn) {
            h.postDelayed(notifyUpdater, 8000);
        }

        
        
        
        

        
        AdSkipService.setVolumeChangeListener(new AdSkipService.VolumeChangeListener() {
            @Override
            public void onVolumeChanged(int volumeType, int direction) {
                Log.v(TAG, "无障碍音量回调 type=" + volumeType + " dir=" + direction);
                countVolumePress(direction);
            }
        });

        
        
        
        volRcvr = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                int dir = 0;
                int sStream = -1, sCur = -1, sPrev = -1;
                try {
                    if (i != null) {
                        sCur = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                        sPrev = i.getIntExtra("android.media.EXTRA_PREV_VOLUME_STREAM_VALUE", -1);
                        sStream = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                        if (sCur >= 0 && sPrev >= 0) dir = sCur > sPrev ? 1 : (sCur < sPrev ? -1 : 0);
                    }
                } catch (Exception ignored) {}
                Log.v(TAG, "收到 VOLUME_CHANGED_ACTION 广播 dir=" + dir);
                countFallbackVolumePress(dir);
            }
        };
        registerReceiver(volRcvr, new IntentFilter("android.media.VOLUME_CHANGED_ACTION"));

        
        
        
        
        
        volPollRunnable = new Runnable() {
            @Override
            public void run() {
                
                
                
                
                boolean needPoll = false;
                try {
                    SharedPreferences spPoll = getSharedPreferences("shield_prefs", MODE_PRIVATE);
                    needPoll = spPoll.getBoolean("protect_on", false)
                            && spPoll.getBoolean("volume_trigger_on", false)
                            && !AdSkipService.isKeyFilterReceiving();
                } catch (Throwable ignored) {}
                if (needPoll) {
                    
                    
                    if (!volPollActive) {
                        refreshVolumeBaseline();
                        volPollActive = true;
                    }
                    try {
                        checkVolumeStreams();
                    } catch (Exception e) {
                        Log.e(TAG, "轮询异常", e);
                    }
                } else {
                    volPollActive = false;
                }
                if (volumeHandler != null) {
                    
                    
                    
                    long next = needPoll
                            ? (ScreenState.isScreenOn(ProtectService.this) ? 200L : 1000L)
                            : 1000L;
                    volumeHandler.postDelayed(this, next);
                }
            }
        };
        if (volumeHandler != null) volumeHandler.postDelayed(volPollRunnable, 200);
        Log.i(TAG, "音量轮询已启动 (后台线程, 200ms间隔)");

        
        AdSkipService.setForegroundChangeListener(fgPkg -> {
            
            
            if (!getSharedPreferences("shield_prefs", MODE_PRIVATE)
                    .getBoolean("protect_on", false)) return;
            if (fgPkg == null || fgPkg.equals(getPackageName())) return;
            Log.d(TAG, "无障碍检测到前台变化: " + fgPkg);
            if (isSys(fgPkg)) return;
            if (VirusAutoScanner.isWhitelisted(this, fgPkg)) return;
            if (blacklistCache.contains(fgPkg)) {
                if (fgPkg.equals(lastWarnPkg) &&
                        System.currentTimeMillis() - lastWarnTime < 60000) return;
                Log.w(TAG, "无障碍检测到黑名单应用: " + fgPkg);
                warnPopup(fgPkg, 1, "检测到黑名单应用（" + fgPkg + "）", false);
            }
        });

        
        pkgRcvr = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                String d = i.getDataString();
                if (d != null && d.startsWith("package:")) {
                    final String p = d.substring(8);
                    h.postDelayed(() -> {
                        if (p.equals(getPackageName())) return;
                        if (VirusAutoScanner.isWhitelisted(ProtectService.this, p)) return;
                        loadBlacklist();
                        
                        virusAppCache = null;
                        virusHandledPkgs.remove(p);
                        
                        
                        
                        try {
                            final Context appCtx = getApplicationContext();
                            new Thread(() -> VirusAutoScanner.scanPackage(appCtx, p),
                                    "VirusInstallScan").start();
                        } catch (Throwable ignored) {
                        }
                        
                        if (getSharedPreferences("shield_prefs", MODE_PRIVATE)
                                        .getBoolean("protect_on", false)
                                && !isSys(p) && blacklistCache.contains(p)) {
                            warnPopup(p, 1, "检测到黑名单应用已安装", false);
                        }
                    }, 3000);
                }
            }
        };
        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REPLACED);
        pf.addDataScheme("package");
        registerReceiver(pkgRcvr, pf);

        
        
        
        
        
        
        
        tick = new Runnable() {
            @Override
            public void run() {
                loadWhitelist();
                try { dismissWhitelistedVirusPopupIfNeeded(); } catch (Throwable ignored) {}
                loadBlacklist();
                scheduleBlacklistedScan();
                
                try {
                    A11yKeepAlive.ensure(ProtectService.this);
                } catch (Throwable ignored) {
                }

                
                
                try {
                    reconcileModeWithPrivilege();
                } catch (Throwable ignored) {
                }
                
                
                
                if (selfDefenseTick++ >= 0) {
                    try {
                        SelfDefense.ensureRunning(ProtectService.this);
                    } catch (Throwable tr) {
                        Log.w(TAG, "自保 watchdog 兜底启动失败", tr);
                    }
                    
                    
                }

                
                
                if (getSharedPreferences("shield_prefs", MODE_PRIVATE)
                                .getBoolean("protect_on", false)
                        && !isAccessibilityServiceEnabled()
                        && StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    scheduleStellarFgCheck();
                }

                
                
                
                
                
                if (isRealTimeGuardOn(ProtectService.this)) {
                    if (!isServiceRunning(ForegroundService.class)) {
                        Log.w(TAG, "哨兵进程 ForegroundService 已停止，主进程拉起...");
                        try {
                            ContextCompat.startForegroundService(ProtectService.this,
                                    new Intent(ProtectService.this, ForegroundService.class));
                        } catch (Exception ignored) {}
                    }
                    
                    try {
                        File gd = new File(getFilesDir(), "sentinel_guard_dead");
                        if (gd.exists() && isServiceRunning(ForegroundService.class)) {
                            gd.delete();
                        }
                    } catch (Exception ignored) {}
                } else {
                    
                    try {
                        stopService(new Intent(ProtectService.this, ForegroundService.class));
                    } catch (Exception ignored) {}
                }

                
                
                
                try {
                    monitorPermissionDegrade();
                } catch (Exception e) {
                    Log.e(TAG, "权限降级巡检异常", e);
                }

                
                
                if (++shakeRecheckTick >= 15) {
                    shakeRecheckTick = 0;
                    try {
                        applyShakeSensorState();
                    } catch (Throwable ignored) {
                    }
                }

                
                
                try {
                    ServerRestartManager.checkAsync(ProtectService.this);
                } catch (Throwable ignored) {
                }
                
                
                try {
                    KeepAliveReceiver.ensureProbe(ProtectService.this);
                } catch (Throwable ignored) {
                }

                
                Handler self = workHandler != null ? workHandler : h;
                self.postDelayed(this, ScreenState.isScreenOn(ProtectService.this)
                        ? TICK_SCREEN_ON_MS : TICK_SCREEN_OFF_MS);
            }
        };
        if (workHandler != null) {
            workHandler.postDelayed(tick, 2000);
        } else {
            h.postDelayed(tick, 2000);
        }

        
        
        
        virusScanTick = new Runnable() {
            @Override
            public void run() {
                if (anyTriggerOn()) {
                    try {
                        virusScanOnce();
                    } catch (Exception e) {
                        Log.e(TAG, "病毒库检测异常", e);
                    }
                }
                Handler self = workHandler != null ? workHandler : h;
                self.postDelayed(this, ScreenState.isScreenOn(ProtectService.this)
                        ? VIRUS_SCAN_INTERVAL_MS : VIRUS_SCAN_IDLE_INTERVAL_MS);
            }
        };
        if (workHandler != null) {
            workHandler.postDelayed(virusScanTick, VIRUS_SCAN_INTERVAL_MS);
        } else {
            h.postDelayed(virusScanTick, VIRUS_SCAN_INTERVAL_MS);
        }

        
        setupShakeSensor();

        
        Stellar.INSTANCE.addBinderDeadListener(shizukuDeadListener, null);
        
        
        Stellar.INSTANCE.addBinderReceivedListenerSticky(stellarBinderReceivedListener, null);
        Log.d(TAG, "Shizuku断连监听已注册");
        try {
            reconcileModeWithPrivilege();
        } catch (Throwable ignored) {
        }

        
        h.postDelayed(() -> {
            if (!isAccessibilityServiceEnabled()) {
                Log.w(TAG, "检测到无障碍权限已丢失，若 Shizuku 已连接仍可正常守护");
                RuntimeEventLog.log(this, "AUTO", "防护服务已自动重启（静默）");
                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    Log.i(TAG, "无障碍丢失，但内置特权仍可用");
                } else {
                    Log.w(TAG, "无障碍丢失，未连接内置特权");
                }
            }
        }, 1500);

        Log.d(TAG, "ProtectService started");
    }

    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    private void monitorPermissionDegrade() {
        final boolean a11yOk = isAccessibilityServiceEnabled();
        final boolean overlayOk = canDrawOverlays();
        final SharedPreferences sp = getSharedPreferences("shield_prefs", MODE_PRIVATE);

        boolean overlayChanged = (lastOverlayAvailable != null && lastOverlayAvailable != overlayOk);
        lastOverlayAvailable = overlayOk;

        boolean a11yChanged = (lastA11yAvailable != null && lastA11yAvailable != a11yOk);

        if (a11yChanged) {
            if (!a11yOk) {
                
                Log.w(TAG, "权限降级：无障碍已丢失，触发方式自动切换为摇一摇");
                sp.edit().putBoolean("shake_trigger_on", true).apply();
                if (sp.getBoolean("volume_trigger_on", false)) {
                    
                    sp.edit().putBoolean("vol_trigger_suspended_for_a11y", true)
                            .putBoolean("volume_trigger_on", false).commit();
                    Log.w(TAG, "权限降级：音量键触发依赖无障碍按键事件，已临时关闭");
                }
                final boolean suspended = sp.getBoolean("vol_trigger_suspended_for_a11y", false);
                final String msg = suspended
                        ? "无障碍权限已丢失，已自动切换为摇一摇触发（摇动手机即可），音量键触发暂时不可用"
                        : "无障碍权限已丢失，已自动切换为摇一摇触发（摇动手机即可）";
                h.post(() -> Toast.makeText(ProtectService.this, msg, Toast.LENGTH_LONG).show());
            } else {
                
                Log.i(TAG, "权限恢复：无障碍已重新开启");
                if (sp.getBoolean("vol_trigger_suspended_for_a11y", false)) {
                    
                    sp.edit().putBoolean("volume_trigger_on", true)
                            .putBoolean("vol_trigger_suspended_for_a11y", false).commit();
                    Log.i(TAG, "权限恢复：音量键触发已还原");
                }
                h.post(() -> Toast.makeText(ProtectService.this,
                        "无障碍权限已恢复，防护功能回到正常状态", Toast.LENGTH_LONG).show());
            }
        }

        if (overlayChanged) {
            if (!overlayOk) {
                Log.w(TAG, "权限降级：悬浮窗已丢失，覆盖层无法显示（触发时改为直接跳转本应用）");
                h.post(() -> Toast.makeText(ProtectService.this,
                        "悬浮窗权限已丢失：拦截弹窗将无法显示，触发时会直接跳转到游龙安全护盾",
                        Toast.LENGTH_LONG).show());
            } else {
                Log.i(TAG, "权限恢复：悬浮窗已重新开启");
                h.post(() -> Toast.makeText(ProtectService.this,
                        "悬浮窗权限已恢复，拦截弹窗可正常显示", Toast.LENGTH_LONG).show());
            }
        }

        
        if (a11yChanged && overlayChanged && !a11yOk && !overlayOk) {
            h.post(() -> Toast.makeText(ProtectService.this,
                    "无障碍与悬浮窗权限都已丢失：请摇动手机触发，触发后会直接跳转到游龙安全护盾",
                    Toast.LENGTH_LONG).show());
        }

        lastA11yAvailable = a11yOk;
    }

    
    private boolean canDrawOverlays() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                return android.provider.Settings.canDrawOverlays(this);
            }
            return true;   
        } catch (Throwable tr) {
            return false;
        }
    }

    













    private void launchAppForRescue(String reason) {
        Log.w(TAG, "悬浮窗不可用，改为直接跳转到本应用：reason=" + reason);

        
        try {
            Intent it = new Intent(ProtectService.this, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            it.putExtra("rescue_from_service", true);
            it.putExtra("rescue_reason", reason);
            startActivity(it);
            Log.i(TAG, "已直接拉起 MainActivity 继续救援流程");
            return;
        } catch (Throwable tr) {
            Log.w(TAG, "直接 startActivity 被系统拦截（后台启动限制），改用全屏通知", tr);
        }

        
        try {
            launchAppForRescueByNotification(reason);
        } catch (Throwable tr) {
            Log.e(TAG, "全屏通知兜底也失败", tr);
        }
    }

    
    private void launchAppForRescueByNotification(String reason) {
        final String CH = "rescue_channel";
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CH, "紧急拦截救援", NotificationManager.IMPORTANCE_HIGH);
            ch.setDescription("悬浮窗不可用时，点击进入应用继续拦截流程");
            nm.createNotificationChannel(ch);
        }

        Intent full = new Intent(ProtectService.this, MainActivity.class);
        full.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        full.putExtra("rescue_from_service", true);
        full.putExtra("rescue_reason", reason);

        int piFlags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            piFlags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(
                ProtectService.this, 0x5E5C, full, piFlags);

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CH)
                .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                .setContentTitle("检测到威胁，需要你确认")
                .setContentText("悬浮窗不可用，点此进入游龙安全护盾继续拦截")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("悬浮窗权限不可用，无法直接弹出拦截窗口。\n"
                                + "点击本通知进入「游龙安全护盾」继续处理。"))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setAutoCancel(true)
                .setContentIntent(pi);

        try {
            b.setFullScreenIntent(pi, true);
        } catch (Throwable ignored) {}

        try {
            nm.notify(0x5E5C, b.build());
            Log.i(TAG, "已发全屏通知，引导用户进入应用继续救援");
        } catch (Throwable tr) {
            Log.e(TAG, "发通知失败", tr);
        }
    }

    
    private boolean isAccessibilityServiceEnabled() {
        try {
            int enabled = android.provider.Settings.Secure.getInt(
                    getContentResolver(), android.provider.Settings.Secure.ACCESSIBILITY_ENABLED);
            if (enabled != 1) return false;
            String services = android.provider.Settings.Secure.getString(
                    getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return services != null && services.contains(getPackageName() + "/");
        } catch (Exception e) {
            return false;
        }
    }

    
    
    private void scheduleBlacklistedScan() {
        if (workHandler == null) return;
        if (!scanRunning.compareAndSet(false, true)) return;
        workHandler.post(() -> {
            try {
                scanBlacklistedApps();
            } catch (Throwable tr) {
                Log.w(TAG, "后台扫描黑名单失败", tr);
            } finally {
                scanRunning.set(false);
            }
        });
    }

    
    private void scheduleStellarFgCheck() {
        if (workHandler == null) return;
        if (!stellarFgCheckRunning.compareAndSet(false, true)) return;
        workHandler.post(() -> {
            try {
                final Set<String> blacklist = new HashSet<>(blacklistCache);
                final Set<String> whitelist = new HashSet<>(whitelistCache);
                final String fg = getFgViaStellar();
                if (fg != null && !fg.equals(getPackageName()) && !isSys(fg)
                        && !whitelist.contains(fg) && blacklist.contains(fg)) {
                    h.post(() -> warnIfNotRecent(fg, "Shizuku检测到黑名单应用（" + fg + "）"));
                }
            } catch (Throwable tr) {
                Log.w(TAG, "后台 Shizuku 前台检测失败", tr);
            } finally {
                stellarFgCheckRunning.set(false);
            }
        });
    }

    private void scanBlacklistedApps() {
        
        
        
        
        
        
        
        final Set<String> blacklist = new HashSet<>(blacklistCache);
        final Set<String> whitelist = new HashSet<>(whitelistCache);
        if (blacklist.isEmpty()) return;
        
        if (!getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getBoolean("protect_on", false)) return;
        try {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);

            for (ApplicationInfo app : apps) {
                if (app == null) continue;
                String pkg = app.packageName;
                if (pkg == null || pkg.equals(getPackageName())) continue;
                
                if (!blacklist.contains(pkg)) continue;
                if (whitelist.contains(pkg)) continue;
                
                if ((app.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                if ((app.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) continue;
                if (app.sourceDir != null && app.sourceDir.startsWith("/system/")) continue;

                final String hit = pkg;
                h.post(() -> warnIfNotRecent(hit, "检测到黑名单应用（" + hit + "）"));
                return;
            }
        } catch (Exception e) {
            Log.e(TAG, "scanBlacklistedApps err", e);
        }
    }

    
    private void warnIfNotRecent(String pkg, String reason) {
        if (pkg != null && VirusAutoScanner.isWhitelisted(this, pkg)) return;
        if (pkg.equals(lastWarnPkg) && System.currentTimeMillis() - lastWarnTime < 60000) return;
        Log.w(TAG, reason);
        warnPopup(pkg, 1, reason, false);
    }

    
    private void loadWhitelist() {
        whitelistCache.clear();
        
        whitelistCache.addAll(WhitelistActivity.DEFAULT_TRUSTED_PKGS);
        
        SharedPreferences prefs = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        String raw = prefs.getString("whitelist_pkgs", "");
        if (!raw.isEmpty()) {
            for (String p : raw.split(",")) {
                String t = p.trim();
                if (!t.isEmpty()) whitelistCache.add(t);
            }
        }
    }

    
    private void loadBlacklist() {
        blacklistCache.clear();
        SharedPreferences prefs = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        String raw = prefs.getString("blacklist_pkgs", "");
        if (!raw.isEmpty()) {
            for (String p : raw.split(",")) {
                String t = p.trim();
                if (!t.isEmpty()) blacklistCache.add(t);
            }
        }
    }

    
    private String getFgSimple() {
        
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c",
                    "dumpsys window windows 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp'"});
            BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                int u0idx = line.indexOf("u0 ");
                if (u0idx < 0) continue;
                String afterU0 = line.substring(u0idx + 3);
                int slash = afterU0.indexOf('/');
                if (slash > 0) {
                    String pkg = afterU0.substring(0, slash).trim();
                    if (pkg.contains(".")) { r.close(); return pkg; }
                }
            }
            r.close();
        } catch (Exception e) {
            Log.v(TAG, "getFgSimple dumpsys方法失败", e);
        }

        
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am != null) {
                List<ActivityManager.RunningAppProcessInfo> procs = am.getRunningAppProcesses();
                if (procs != null) {
                    for (ActivityManager.RunningAppProcessInfo p : procs) {
                        if (p.processName.equals(getPackageName())) continue;
                        if (p.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
                                && p.pkgList != null && p.pkgList.length > 0) {
                            return p.pkgList[0];
                        }
                    }
                }
            }
        } catch (Exception e) {
            Log.v(TAG, "getFgSimple RunningAppProcessInfo方法失败", e);
        }
        return null;
    }

    
    
    
    private String getFgViaStellar() {
        try {
            if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                return null;
            }
            String out = StellarUtils.runCommand(
                    "dumpsys window windows 2>/dev/null | grep -E 'mCurrentFocus|mFocusedApp'", 8000);
            if (out == null || out.startsWith("ERROR:")) return null;

            BufferedReader r = new BufferedReader(new StringReader(out));
            String line;
            while ((line = r.readLine()) != null) {
                line = line.trim();
                int u0idx = line.indexOf("u0 ");
                if (u0idx < 0) continue;
                String afterU0 = line.substring(u0idx + 3);
                int slash = afterU0.indexOf('/');
                if (slash > 0) {
                    String pkg = afterU0.substring(0, slash).trim();
                    if (pkg.contains(".")) {
                        Log.d(TAG, "Shizuku检测前台: " + pkg);
                        return pkg;
                    }
                }
            }
        } catch (Exception e) {
            Log.v(TAG, "getFgViaStellar 失败", e);
        }
        return null;
    }

    
    
    private final int[] VOLUME_STREAMS = {
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_NOTIFICATION,
            AudioManager.STREAM_ALARM,
            AudioManager.STREAM_SYSTEM
    };
    private final SparseIntArray lastVolumes = new SparseIntArray();

    
    private String streamName(int stream) {
        switch (stream) {
            case AudioManager.STREAM_MUSIC: return "媒体";
            case AudioManager.STREAM_RING: return "铃声";
            case AudioManager.STREAM_NOTIFICATION: return "通知";
            case AudioManager.STREAM_ALARM: return "闹钟";
            case AudioManager.STREAM_SYSTEM: return "系统";
            case AudioManager.STREAM_VOICE_CALL: return "通话";
            case AudioManager.STREAM_DTMF: return "DTMF";
            default: return "流" + stream;
        }
    }

    
    private void refreshVolumeBaseline() {
        if (audioManager == null) return;
        try {
            for (int stream : VOLUME_STREAMS) {
                lastVolumes.put(stream, audioManager.getStreamVolume(stream));
            }
        } catch (Throwable ignored) {}
    }

    
    private void checkVolumeStreams() {
        if (audioManager == null) return;

        int changedDir = 0;   
        for (int stream : VOLUME_STREAMS) {
            int cur = audioManager.getStreamVolume(stream);
            int last = lastVolumes.get(stream, -1);
            if (last >= 0 && cur != last) {
                if (changedDir == 0) changedDir = cur > last ? 1 : -1;
                Log.v(TAG, "音量变化: " + streamName(stream) + "(" + stream + ") "
                        + last + "→" + cur);
            }
            lastVolumes.put(stream, cur);
        }

        if (changedDir != 0) {
            
            
            
            final int dir = changedDir;
            if (h != null) {
                h.post(() -> {
                    try { countFallbackVolumePress(dir); } catch (Throwable ignored) {}
                });
            }
        }
    }

    











    private synchronized void countVolumePress(int dir) {
        if (!guardTriggerOn()) {
            resetVolumePressCount();
            return;
        }
        if (!getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getBoolean("volume_trigger_on", false)) {
            resetVolumePressCount();
            return;
        }

        long now = System.currentTimeMillis();
        
        
        if (!volPresses.isEmpty()) {
            VolPress last = volPresses.get(volPresses.size() - 1);
            if (now - last.ts < VOL_PRESS_DEDUP_MS) {
                if (dir != 0 && last.dir == 0) {
                    last.dir = dir;
                    Log.v(TAG, "音量按键去重：补全方向=" + dir);
                }
                Log.v(TAG, "音量按键去重忽略（" + VOL_PRESS_DEDUP_MS + "ms 内已有记录）");
                return;
            }
        }

        volPresses.add(new VolPress(now, dir));

        
        final long window = volumePressWindowMs();
        for (int i = volPresses.size() - 1; i >= 0; i--) {
            if (now - volPresses.get(i).ts > window) {
                volPresses.remove(i);
            }
        }

        
        
        final int wantDir = isVolumeUpTrigger() ? 1 : -1;
        int matched = 0;
        for (VolPress p : volPresses) {
            if (p.dir == wantDir || p.dir == 0) {
                matched++;
            }
        }
        final int need = getVolumeTriggerCount();
        Log.d(TAG, "音量按键计数=" + matched + "/" + need
                + " 目标=" + (wantDir > 0 ? "音量+" : "音量-")
                + " 窗口=" + window + "ms dir=" + dir);

        if (matched >= need) {
            resetVolumePressCount();
            vibrateTrigger();
            FullActionLog.log(this, "TRIGGER",
                    "音量键连击触发救援 count=" + need + " dir=" + dir);
            
            if (h != null) h.post(this::triggerVolumeRescue);
            else triggerVolumeRescue();
        }
    }

    
    private void resetVolumePressCount() {
        volPresses.clear();
    }

    



    private long volumePressWindowMs() {
        return Math.max(VOL_PRESS_WINDOW_BASE_MS, getVolumeTriggerCount() * 700L);
    }

    




    private void countFallbackVolumePress(int dir) {
        if (AdSkipService.isKeyFilterReceiving()) return;
        long now = System.currentTimeMillis();
        if (volFallbackLastTs > 0 && now - volFallbackLastTs < VOL_FALLBACK_DEDUP_MS) return;
        
        countVolumePress(dir);
        volFallbackLastTs = now;
    }

    
    private static final String KEY_VOL_TRIGGER_KEY = "volume_trigger_key";
    private static final String KEY_VOL_TRIGGER_COUNT = "volume_trigger_count";
    private static final int VOL_TRIGGER_COUNT_MIN = 2;
    private static final int VOL_TRIGGER_COUNT_MAX = 10;
    private static final int VOL_TRIGGER_COUNT_DEFAULT = 3;

    
    private int getVolumeTriggerCount() {
        int n = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getInt(KEY_VOL_TRIGGER_COUNT, VOL_TRIGGER_COUNT_DEFAULT);
        if (n < VOL_TRIGGER_COUNT_MIN) n = VOL_TRIGGER_COUNT_MIN;
        if (n > VOL_TRIGGER_COUNT_MAX) n = VOL_TRIGGER_COUNT_MAX;
        return n;
    }

    
    private boolean isVolumeUpTrigger() {
        return "up".equals(getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getString(KEY_VOL_TRIGGER_KEY, "down"));
    }

    
    private void triggerVolumeRescue() {
        triggerRescue("volume");
    }

    
    private void vibrateTrigger() {
        try {
            if (vibrator == null || !vibrator.hasVibrator()) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator.vibrate(VibrationEffect.createOneShot(100, VibrationEffect.DEFAULT_AMPLITUDE));
            } else {
                vibrator.vibrate(100);
            }
        } catch (Throwable ignored) {
        }
    }

    private void triggerRescue(String why) {
        
        if (!guardTriggerOn()) {
            Log.i(TAG, "未开启安全守护，忽略紧急逃生触发");
            return;
        }
        Log.w(TAG, "逃生触发！启动救援");
        
        
        try { loadWhitelist(); } catch (Throwable ignored) {}
        
        
        

        
        SharedPreferences prefs = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        final boolean isExtreme = "extreme".equals(prefs.getString("shield_mode", "basic"));
        final boolean isFinalMode = "final".equals(prefs.getString("shield_mode", "basic"));
        final boolean isDailyMode = "daily".equals(prefs.getString("shield_mode", "basic"))
                || "daily30".equals(prefs.getString("shield_mode", "basic"));
        final boolean isStrictMode = isExtreme || isFinalMode || isDailyMode;

        
        
        
        boolean useA11yWindowScan = !isDailyMode && !isFinalMode && !"super".equals(
                prefs.getString("shield_mode", "basic"));
        String fgPkg = null;
        if (useA11yWindowScan) {
            try {
                AdSkipService.WindowSnapshot snap = AdSkipService.captureWindows();
                if (snap != null) {
                    if (snap.hasOverlay()) {
                        fgPkg = snap.overlayPkg;
                        Log.i(TAG, "无障碍窗口扫描：疑似悬浮窗归属=" + fgPkg
                                + " 焦点=" + snap.focusedPkg + " 原因=" + snap.reason);
                        FullActionLog.log(this, "SCAN",
                                "纯无障碍窗口：悬浮窗=" + fgPkg + " 焦点=" + snap.focusedPkg
                                        + " " + snap.reason);
                    } else if (snap.focusedPkg != null && !snap.focusedPkg.isEmpty()) {
                        fgPkg = snap.focusedPkg;
                        Log.i(TAG, "无障碍窗口扫描：焦点=" + fgPkg);
                    }
                }
            } catch (Throwable tr) {
                Log.w(TAG, "无障碍窗口扫描失败，回退旧链路", tr);
            }
        }
        if (fgPkg == null || fgPkg.isEmpty()) {
            
            fgPkg = AdSkipService.getForegroundPkg();
        }
        if (fgPkg == null || fgPkg.isEmpty()) {
            
            fgPkg = getFgViaUsageStats();
        }
        if (fgPkg == null || fgPkg.isEmpty()) {
            
            fgPkg = getFgViaStellar();
        }
        if (fgPkg == null || fgPkg.isEmpty()) {
            
            fgPkg = getFgSimple();
        }

        Log.i(TAG, "救援前台检测结果: " + (fgPkg != null ? fgPkg : "(null)"));

        
        
        
        if (fgPkg != null && !fgPkg.isEmpty() && isWhitelisted(fgPkg)) {
            Log.i(TAG, "前台应用在白名单中，跳过触发拦截: " + fgPkg);
            final String wp = fgPkg;
            h.post(() -> Toast.makeText(this,
                    "当前应用 " + wp + " 在白名单中，不进行拦截",
                    Toast.LENGTH_SHORT).show());
            return;
        }

        
        
        
        
        if (isDailyMode) {
            String safePkg = (fgPkg == null || fgPkg.isEmpty()) ? "(无法识别的界面)" : fgPkg;
            Log.i(TAG, "日常/基础模式：不受前台/系统应用限制，直接弹出覆盖层（前台=" + safePkg + "）");
            warnPopup(safePkg, 2, "逃生触发", true);
            return;
        }

        
        if ("com.youlong.hd".equals(fgPkg)) {
            Log.i(TAG, "前台是游龙安全护盾自身，跳过");
            return;
        }
        
        if (!isStrictMode && fgPkg != null && isProtectedFinalPkg(fgPkg)) {
            Log.i(TAG, "基础模式：前台为受保护应用，跳过: " + fgPkg);
            return;
        }

        
        
        
        
        
        
        if (fgPkg != null && !fgPkg.isEmpty() && isSys(fgPkg)) {
            if (isStrictMode) {
                Log.i(TAG, "极强/终结拦截模式：系统应用界面也触发拦截: " + fgPkg);
            } else {
                Log.i(TAG, "基础模式：系统应用界面照常弹逃生窗（仅提供跳应用管理）: " + fgPkg);
            }
        }

        
        warnPopup(fgPkg, 2, "逃生触发", true);
    }

    
    private String getFgViaUsageStats() {
        try {
            UsageStatsManager usm = (UsageStatsManager) getSystemService(USAGE_STATS_SERVICE);
            if (usm == null) return null;

            long now = System.currentTimeMillis();
            
            List<UsageStats> stats = usm.queryUsageStats(
                    UsageStatsManager.INTERVAL_DAILY,
                    now - 10000, now);
            if (stats == null || stats.isEmpty()) return null;

            
            UsageStats top = null;
            for (UsageStats s : stats) {
                if (s.getLastTimeUsed() <= 0) continue;
                if (top == null || s.getLastTimeUsed() > top.getLastTimeUsed()) {
                    top = s;
                }
            }

            if (top != null) {
                Log.d(TAG, "UsageStats检测前台: " + top.getPackageName()
                        + " lastUsed=" + (now - top.getLastTimeUsed()) + "ms ago");
                return top.getPackageName();
            }
        } catch (Exception e) {
            Log.e(TAG, "UsageStats前台检测失败", e);
        }
        return null;
    }

    
    
    
    
    private void startWarnActivityFallback(String pkg, String reason,
                                           boolean isVolumeRescue, String shieldMode) {
        try {
            Intent wi = new Intent(this, ShieldWarnActivity.class);
            wi.putExtra("suspect_package", pkg);
            wi.putExtra("reason", reason);
            wi.putExtra("warn_count", 2);
            wi.putExtra("is_volume_rescue", isVolumeRescue);
            wi.putExtra("shield_mode", shieldMode);
            wi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    | 0x00000004);
            startActivity(wi);
            Log.i(TAG, "覆盖层不可用，已拉起 ShieldWarnActivity pkg=" + pkg);
        } catch (Throwable t) {
            Log.e(TAG, "覆盖层不可用且 ShieldWarnActivity 拉起失败", t);
        }
    }

    private void showWarnOverlay(String pkg, String reason, boolean isVolumeRescue, final String shieldMode) {        try {
            
            
            
            boolean canOverlay = canDrawOverlays();
            WindowManager wm;
            int forcedType = 0;
            if (canOverlay && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                wm = (WindowManager) getSystemService(WINDOW_SERVICE);
                forcedType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else {
                wm = AdSkipService.getOverlayWindowManager(this);
            }
            if (wm == null) {
                
                startWarnActivityFallback(pkg, reason, isVolumeRescue, shieldMode);
                return;
            }

            final boolean isSuper = "super".equals(shieldMode);
            final boolean isExtreme = "extreme".equals(shieldMode);
            final boolean isFinal = "final".equals(shieldMode);
            final boolean isDaily = "daily".equals(shieldMode) || "daily30".equals(shieldMode);
            final boolean isShizukuMode = isSuper || isExtreme || isFinal || isDaily;

            
            if (isFinal) {
                showFinalOverlay(wm, pkg, reason, isVolumeRescue);
                return;
            }

            
            if (isDaily) {
                showDailyOverlay(wm, pkg, reason, isVolumeRescue);
                return;
            }

            
            
            int type;
            int a11yType = AdSkipService.accessibilityOverlayType();
            if (forcedType != 0) {
                type = forcedType;
            } else if (a11yType != -1) {
                type = a11yType;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else {
                type = WindowManager.LayoutParams.TYPE_SYSTEM_ERROR;
            }

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    (type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE : 0)
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_OVERSCAN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN
                            | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.OPAQUE);
            lp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }

            final boolean pkgUnknown = (pkg == null || pkg.isEmpty());
            final String pkgF = pkg;

            
            final LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setBackgroundColor(isShizukuMode ? 0xDD0D1B3D : 0xDD1B0000);
            root.setPadding(40, 60, 40, 60);

            
            root.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_IMMERSIVE
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            );
            root.setFitsSystemWindows(false);

            
            TextView icon = new TextView(this);
            icon.setText(isShizukuMode ? "\uD83D\uDEE1\uFE0F" : "\u26A0\uFE0F");
            icon.setTextSize(56);
            icon.setGravity(Gravity.CENTER);
            icon.setPadding(0, 0, 0, 8);
            root.addView(icon);

            
            TextView title = new TextView(this);
            if (isSuper) {
                title.setText("超级拦截 · 强制停止");
            } else if (isExtreme) {
                title.setText("极强拦截 · 全面停止");
            } else if (isVolumeRescue) {
                
                title.setText("检测到触发紧急逃生");
            } else {
                title.setText("\u2757 检测到危险应用");
            }
            title.setTextColor(Color.WHITE);
            title.setTextSize(22);
            title.setGravity(Gravity.CENTER);
            title.setPadding(0, 0, 0, 10);
            root.addView(title);

            
            final TextView pkgTv = new TextView(this);
            pkgTv.setText(pkgUnknown ? "⚠ 无法识别前台应用" : pkg);
            pkgTv.setTextColor(pkgUnknown ? 0xFFFF8888 : 0xFFFFCC00);
            pkgTv.setTextSize(16);
            pkgTv.setGravity(Gravity.CENTER);
            pkgTv.setPadding(0, 0, 0, 6);
            root.addView(pkgTv);

            
            final TextView reasonTv = new TextView(this);
            if (isSuper) {
                reasonTv.setText("通过 Shizuku 执行 am force-stop 强制停止应用\n如不操作将在10秒后自动执行");
            } else if (isExtreme) {
                reasonTv.setText("通过 Shizuku 获取全部第三方应用并逐个强制停止\n如不操作将在5秒后自动执行（自动跳过游龙安全护盾）");
            } else if (isVolumeRescue) {
                
                reasonTv.setText("检测到触发紧急逃生，请选择要处理的应用");
            } else {
                
                reasonTv.setText(pkgUnknown
                        ? "检测到危险应用 — 请手动选择要卸载的应用"
                        : appLabelOf(pkg) + " 是危险应用");
            }
            reasonTv.setTextColor(isShizukuMode ? 0xFFFFCCCC : 0xFFFF8888);
            reasonTv.setTextSize(14);
            reasonTv.setGravity(Gravity.CENTER);
            reasonTv.setPadding(0, 0, 0, 24);
            root.addView(reasonTv);

            
            final TextView countdownTv = new TextView(this);
            countdownTv.setGravity(Gravity.CENTER);
            countdownTv.setPadding(0, 0, 0, 16);
            root.addView(countdownTv);

            
            final LinearLayout btnContainer = new LinearLayout(this);
            btnContainer.setOrientation(LinearLayout.VERTICAL);
            btnContainer.setGravity(Gravity.CENTER);
            root.addView(btnContainer);

            
            final Button btnMain = new Button(this);
            btnMain.setTextColor(Color.WHITE);
            btnMain.setTextSize(18);
            btnMain.setBackgroundColor(0xFFD32F2F);
            btnMain.setPadding(40, 24, 40, 24);
            LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            mp.bottomMargin = 12;
            btnMain.setLayoutParams(mp);
            btnContainer.addView(btnMain);

            
            final Button btnClose = new Button(this);
            btnClose.setText("关闭");
            btnClose.setTextColor(0xFFAAAAAA);
            btnClose.setTextSize(15);
            btnClose.setBackgroundColor(0xFF444444);
            btnClose.setPadding(30, 18, 30, 18);
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            btnClose.setLayoutParams(cp);
            btnContainer.addView(btnClose);

            
            if (isExtreme) {
                final boolean[] stageDone = {false};

                
                countdownTv.setText("5 秒后将自动全面拦截");
                countdownTv.setTextColor(0xFFFFCC00);
                countdownTv.setTextSize(16);
                btnMain.setText("立即全面拦截");

                final Runnable[] countdownTask = new Runnable[1];
                final java.util.concurrent.atomic.AtomicInteger countdown =
                        new java.util.concurrent.atomic.AtomicInteger(5);

                
                final Runnable doExtremeStop = new Runnable() {
                    @Override
                    public void run() {
                        if (countdownTask[0] != null) h.removeCallbacks(countdownTask[0]);
                        stageDone[0] = true;
                        countdownTv.setText("正在获取全部第三方应用...");
                        countdownTv.setTextColor(0xFFFFCC00);
                        btnMain.setEnabled(false);
                        btnClose.setEnabled(false);

                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                
                                ThirdPartyAppScanner.Result scan =
                                        ThirdPartyAppScanner.scan(ProtectService.this);
                                final java.util.List<String> pkgs = new ArrayList<>();
                                for (String name : scan.packages) {
                                    if (name == null || name.isEmpty()) continue;
                                    if (isProtectedFinalPkg(name)) continue;
                                    pkgs.add(name);
                                }
                                Log.w(TAG, "极强拦截扫描结果: " + scan.summary());

                                
                                String result = "OK";
                                if (!pkgs.isEmpty()) {
                                    StringBuilder batch = new StringBuilder();
                                    int batchSize = 0;
                                    for (int i = 0; i < pkgs.size(); i++) {
                                        if (batchSize > 0) batch.append("; ");
                                        batch.append("am force-stop ").append(pkgs.get(i));
                                        batchSize++;
                                        if (batchSize >= 20 || i == pkgs.size() - 1) {
                                            String cmd = batch.toString();
                                            
                                            if (cmd.contains("com.youlong.hd") || cmd.contains("com.youlong.zoo")
                                                    || cmd.contains("com.youlong.tool")
                                                    || cmd.contains(getPackageName())) {
                                                Log.w(TAG, "极强拦截 force-stop 命令包含保护包名，已拦截丢弃!");
                                            } else {
                                                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                                                    result = StellarUtils.runCommand(cmd, 60000);
                                                } else {
                                                    result = execShell(cmd);
                                                }
                                            }
                                            batch.setLength(0);
                                            batchSize = 0;
                                        }
                                    }
                                }
                                Log.w(TAG, "极强拦截全面 force-stop 结果: " + result + " (共" + pkgs.size() + "个应用)");

                                final int stopCount = pkgs.size();
                                
                                
                                final boolean fgIsSystem = !pkgUnknown && isSys(pkgF);
                                h.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        
                                        if (stopCount == 0) {
                                            countdownTv.setText("已全面停止（未发现第三方应用）");
                                        } else {
                                            countdownTv.setText("已强制停止 " + stopCount + " 个第三方应用");
                                        }
                                        countdownTv.setTextColor(0xFF4CAF50);
                                        countdownTv.setTextSize(16);

                                        
                                        if (!pkgUnknown && isProtectedFinalPkg(pkgF)) {
                                            
                                            pkgTv.setText("已全面停止：" + pkgF);
                                            pkgTv.setTextColor(0xFF4CAF50);
                                            reasonTv.setText("前台应用为受保护应用，已自动跳过（绝不卸载/冻结）");
                                            reasonTv.setTextColor(0xFF4CAF50);
                                            countdownTv.setText("受保护应用已保护");
                                            countdownTv.setTextColor(0xFF4CAF50);
                                            btnMain.setText("关闭");
                                            btnMain.setEnabled(true);
                                            btnMain.setOnClickListener(new View.OnClickListener() {
                                                @Override
                                                public void onClick(View v) {
                                                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                                                    try { wm.removeView(root); } catch (Exception ignored) {}
                                                }
                                            });
                                            btnClose.setVisibility(View.GONE);
                                        } else if (fgIsSystem) {
                                            
                                            
                                            pkgTv.setText("已全面停止：" + pkgF);
                                            pkgTv.setTextColor(0xFF4CAF50);
                                            reasonTv.setText("前台是系统应用，已跳过卸载/冻结"
                                                    + "（第三方应用已全部停止）");
                                            reasonTv.setTextColor(0xFF4CAF50);
                                            countdownTv.setText("系统应用不执行卸载/冻结");
                                            countdownTv.setTextColor(0xFF4CAF50);
                                            btnMain.setText("关闭");
                                            btnMain.setEnabled(true);
                                            btnMain.setOnClickListener(new View.OnClickListener() {
                                                @Override
                                                public void onClick(View v) {
                                                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                                                    try { wm.removeView(root); } catch (Exception ignored) {}
                                                }
                                            });
                                            btnClose.setVisibility(View.GONE);
                                            
                                            final java.util.concurrent.atomic.AtomicInteger sysCd =
                                                    new java.util.concurrent.atomic.AtomicInteger(3);
                                            final Runnable[] sysTask = new Runnable[1];
                                            sysTask[0] = new Runnable() {
                                                @Override
                                                public void run() {
                                                    int n = sysCd.getAndDecrement();
                                                    if (n <= 0) {
                                                        lastShakeRescueTime = SystemClock.elapsedRealtime();
                                                        try { wm.removeView(root); } catch (Exception ignored) {}
                                                        return;
                                                    }
                                                    countdownTv.setText("系统应用不执行卸载/冻结，" + n + " 秒后自动关闭");
                                                    h.postDelayed(sysTask[0], 1000L);
                                                }
                                            };
                                            h.post(sysTask[0]);
                                        } else if (!pkgUnknown) {
                                            
                                            pkgTv.setText("已全面停止：" + pkgF);
                                            pkgTv.setTextColor(0xFF4CAF50);
                                            
                                            reasonTv.setText("已全面停止，是否卸载前台应用 " + pkgF + " ？");
                                            reasonTv.setTextColor(0xFFFFCC00);

                                            
                                            btnMain.setText("立即卸载");
                                            btnMain.setEnabled(true);
                                            btnClose.setText("不卸载，关闭");
                                            btnClose.setTextColor(0xFFFFFFFF);
                                            btnClose.setBackgroundColor(0xFF2E7D32);
                                            btnClose.setEnabled(true);
                                            btnClose.setVisibility(View.VISIBLE);

                                            
                                            final java.util.concurrent.atomic.AtomicInteger cd2 =
                                                    new java.util.concurrent.atomic.AtomicInteger(5);
                                            final Runnable[] cd2Task = new Runnable[1];
                                            cd2Task[0] = new Runnable() {
                                                @Override
                                                public void run() {
                                                    int sec = cd2.decrementAndGet();
                                                    if (sec > 0) {
                                                        countdownTv.setText(sec + " 秒后将自动卸载");
                                                        if (sec <= 2) countdownTv.setTextColor(0xFFFF4444);
                                                        h.postDelayed(this, 1000);
                                                    } else {
                                                        countdownTv.setText("正在卸载...");
                                                        executeUninstallOverlay(pkgF, root, wm, countdownTv, btnMain, btnClose);
                                                    }
                                                }
                                            };
                                            countdownTask[0] = cd2Task[0];
                                            h.postDelayed(cd2Task[0], 1000);

                                            
                                            btnMain.setOnClickListener(new View.OnClickListener() {
                                                @Override
                                                public void onClick(View v) {
                                                    if (cd2Task[0] != null) h.removeCallbacks(cd2Task[0]);
                                                    countdownTv.setText("正在卸载...");
                                                    executeUninstallOverlay(pkgF, root, wm, countdownTv, btnMain, btnClose);
                                                }
                                            });

                                            
                                            
                                            btnClose.setOnClickListener(new View.OnClickListener() {
                                                @Override
                                                public void onClick(View v) {
                                                    if (cd2Task[0] != null) h.removeCallbacks(cd2Task[0]);
                                                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                                                    try { wm.removeView(root); } catch (Exception ignored) {}
                                                }
                                            });
                                        } else {
                                            
                                            btnMain.setText("关闭");
                                            btnMain.setEnabled(true);
                                            btnMain.setOnClickListener(new View.OnClickListener() {
                                                @Override
                                                public void onClick(View v) {
                                                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                                                    try { wm.removeView(root); } catch (Exception ignored) {}
                                                }
                                            });
                                            btnClose.setVisibility(View.GONE);
                                        }
                                    }
                                });
                            }
                        }).start();
                    }
                };

                
                btnMain.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (stageDone[0]) return;
                        doExtremeStop.run();
                    }
                });

                
                btnClose.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (countdownTask[0] != null) h.removeCallbacks(countdownTask[0]);
                        lastShakeRescueTime = SystemClock.elapsedRealtime();
                        try { wm.removeView(root); } catch (Exception ignored) {}
                    }
                });

                
                countdownTask[0] = new Runnable() {
                    @Override
                    public void run() {
                        int sec = countdown.decrementAndGet();
                        if (sec > 0) {
                            countdownTv.setText(sec + " 秒后将自动全面拦截");
                            if (sec <= 3) countdownTv.setTextColor(0xFFFF4444);
                            h.postDelayed(this, 1000);
                        } else {
                            doExtremeStop.run();
                        }
                    }
                };
                h.postDelayed(countdownTask[0], 1000);

                wm.addView(root, lp);
                Log.i(TAG, "极强拦截覆盖层已显示: " + pkg);
                return;
            }

            
            if (isSuper) {
                final boolean[] stageDone = {false}; 

                
                countdownTv.setText("5 秒后将自动强制停止");
                countdownTv.setTextColor(0xFFFFCC00);
                countdownTv.setTextSize(16);
                btnMain.setText("立即强制停止");

                final Runnable[] countdownTask = new Runnable[1];
                final java.util.concurrent.atomic.AtomicInteger countdown =
                        new java.util.concurrent.atomic.AtomicInteger(5);

                
                final Runnable doForceStop = new Runnable() {
                    @Override
                    public void run() {
                        if (countdownTask[0] != null) h.removeCallbacks(countdownTask[0]);
                        stageDone[0] = true;
                        countdownTv.setText("正在通过 Shizuku 强制停止...");
                        countdownTv.setTextColor(0xFFFFCC00);
                        btnMain.setEnabled(false);
                        btnClose.setEnabled(false);

                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                String result;
                                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                                    result = StellarUtils.runCommand("am force-stop " + pkgF, 10000);
                                } else {
                                    try {
                                        Runtime.getRuntime().exec(new String[]{"sh", "-c", "am force-stop " + pkgF}).waitFor();
                                        result = "OK(fallback)";
                                    } catch (Exception e) {
                                        result = "ERROR:" + e.getMessage();
                                    }
                                }
                                Log.w(TAG, "超级拦截 force-stop 结果: " + result);

                                
                                h.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        
                                        pkgTv.setText("已强制停止：" + pkgF);
                                        pkgTv.setTextColor(0xFF4CAF50);
                                        
                                        reasonTv.setText("am force-stop 已执行，是否继续卸载此应用？");
                                        reasonTv.setTextColor(0xFFFFCC00);
                                        
                                        countdownTv.setText("5 秒后将自动卸载");
                                        countdownTv.setTextColor(0xFFFF4444);
                                        countdownTv.setTextSize(18);
                                        
                                        btnMain.setText("立即卸载");
                                        btnMain.setEnabled(true);
                                        btnClose.setText("不卸载，关闭");
                                        btnClose.setTextColor(0xFFFFFFFF);
                                        btnClose.setBackgroundColor(0xFF2E7D32);
                                        btnClose.setEnabled(true);

                                        
                                        final java.util.concurrent.atomic.AtomicInteger cd2 =
                                                new java.util.concurrent.atomic.AtomicInteger(5);
                                        final Runnable[] cd2Task = new Runnable[1];
                                        cd2Task[0] = new Runnable() {
                                            @Override
                                            public void run() {
                                                int sec = cd2.decrementAndGet();
                                                if (sec > 0) {
                                                    countdownTv.setText(sec + " 秒后将自动卸载");
                                                    if (sec <= 2) countdownTv.setTextColor(0xFFFF4444);
                                                    h.postDelayed(this, 1000);
                                                } else {
                                                    countdownTv.setText("正在卸载...");
                                                    executeUninstallOverlay(pkgF, root, wm, countdownTv, btnMain, btnClose);
                                                }
                                            }
                                        };
                                        countdownTask[0] = cd2Task[0];
                                        h.postDelayed(cd2Task[0], 1000);

                                        
                                        btnMain.setOnClickListener(new View.OnClickListener() {
                                            @Override
                                            public void onClick(View v) {
                                                if (cd2Task[0] != null) h.removeCallbacks(cd2Task[0]);
                                                countdownTv.setText("正在卸载...");
                                                executeUninstallOverlay(pkgF, root, wm, countdownTv, btnMain, btnClose);
                                            }
                                        });

                                        
                                        btnClose.setOnClickListener(new View.OnClickListener() {
                                            @Override
                                            public void onClick(View v) {
                                                if (cd2Task[0] != null) h.removeCallbacks(cd2Task[0]);
                                                lastShakeRescueTime = SystemClock.elapsedRealtime();
                                                try { wm.removeView(root); } catch (Exception ignored) {}
                                            }
                                        });
                                    }
                                });
                            }
                        }).start();
                    }
                };

                
                btnMain.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (stageDone[0]) return;
                        doForceStop.run();
                    }
                });

                
                btnClose.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        if (countdownTask[0] != null) h.removeCallbacks(countdownTask[0]);
                        lastShakeRescueTime = SystemClock.elapsedRealtime();
                        try { wm.removeView(root); } catch (Exception ignored) {}
                    }
                });

                
                countdownTask[0] = new Runnable() {
                    @Override
                    public void run() {
                        int sec = countdown.decrementAndGet();
                        if (sec > 0) {
                            countdownTv.setText(sec + " 秒后将自动强制停止");
                            if (sec <= 3) countdownTv.setTextColor(0xFFFF4444);
                            h.postDelayed(this, 1000);
                        } else {
                            doForceStop.run();
                        }
                    }
                };
                h.postDelayed(countdownTask[0], 1000);

                wm.addView(root, lp);
                Log.i(TAG, "超级拦截覆盖层已显示: " + pkg);
                return;
            }

            
            final boolean fgSystem = !pkgUnknown && isSys(pkgF);
            final Runnable[] countdownTask = new Runnable[1];
            if (isVolumeRescue) {
                countdownTv.setText(fgSystem
                        ? "5 秒后自动跳转到应用管理"
                        : "5 秒后自动跳转到应用设置");
                countdownTv.setTextColor(0xFFFFFF00);
                countdownTv.setTextSize(16);

                final java.util.concurrent.atomic.AtomicInteger countdown =
                        new java.util.concurrent.atomic.AtomicInteger(5);
                countdownTask[0] = new Runnable() {
                    @Override
                    public void run() {
                        int sec = countdown.decrementAndGet();
                        if (sec > 0) {
                            countdownTv.setText(fgSystem
                                    ? (sec + " 秒后自动跳转到应用管理")
                                    : (sec + " 秒后自动跳转到应用设置"));
                            h.postDelayed(this, 1000);
                        } else {
                            countdownTv.setText("正在跳转...");
                            lastShakeRescueTime = SystemClock.elapsedRealtime();
                            try { wm.removeView(root); } catch (Exception ignored) {}
                            if (fgSystem) openAppManagement(); else jumpToAppSettings(pkgF, pkgUnknown);
                        }
                    }
                };
                h.postDelayed(countdownTask[0], 1000);
            } else {
                countdownTv.setVisibility(View.GONE);
            }

            btnMain.setText(fgSystem ? "立即拦截"
                    : (pkgUnknown ? "打开全部应用列表" : "卸载此应用"));
            btnMain.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (countdownTask[0] != null) {
                        h.removeCallbacks(countdownTask[0]);
                    }
                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                    try { wm.removeView(root); } catch (Exception ignored) {}
                    if (fgSystem) openAppManagement(); else jumpToAppSettings(pkgF, pkgUnknown);
                }
            });

            btnClose.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (countdownTask[0] != null) {
                        h.removeCallbacks(countdownTask[0]);
                    }
                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                    try { wm.removeView(root); } catch (Exception ignored) {}
                }
            });

            wm.addView(root, lp);
            Log.i(TAG, "直接覆盖层弹窗已显示: " + pkg);
        } catch (SecurityException e) {
            
            
            
            Log.w(TAG, "覆盖层权限不足(SYSTEM_ALERT_WINDOW)，改为跳转本应用: " + pkg, e);
            launchAppForRescue(reason != null && !reason.isEmpty() ? reason : "检测到威胁");
        } catch (Exception e) {
            Log.e(TAG, "showWarnOverlay 失败，改为跳转本应用", e);
            launchAppForRescue(reason != null && !reason.isEmpty() ? reason : "检测到威胁");
        }
    }

    
    
    
    
    
    
    private void showFinalOverlay(final WindowManager wm, final String pkg,
                                  final String reason, final boolean isVolumeRescue) {
        try {
            int type;
            int a11yType = AdSkipService.accessibilityOverlayType();
            
            if (canDrawOverlays() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else if (a11yType != -1) {
                type = a11yType;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else {
                type = WindowManager.LayoutParams.TYPE_SYSTEM_ERROR;
            }

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    (type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE : 0)
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_OVERSCAN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN
                            | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.OPAQUE);
            lp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }

            
            final LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setBackgroundColor(0xDD0D1B3D);
            root.setPadding(40, 60, 40, 60);
            root.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            );
            root.setFitsSystemWindows(false);

            
            final LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setGravity(Gravity.CENTER);
            root.addView(content, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT));

            wm.addView(root, lp);
            Log.i(TAG, "终结模式覆盖层已显示: " + pkg);

            
            showFinalStage1(wm, root, content, pkg, reason, isVolumeRescue);
        } catch (SecurityException e) {
            Log.w(TAG, "终结模式覆盖层权限不足(SYSTEM_ALERT_WINDOW)", e);
        } catch (Exception e) {
            Log.e(TAG, "showFinalOverlay 失败", e);
        }
    }

    
    private void showFinalStage1(final WindowManager wm, final LinearLayout root,
                                 final LinearLayout content, final String pkg,
                                 final String reason, final boolean isVolumeRescue) {
        content.removeAllViews();

        TextView icon = new TextView(this);
        icon.setText("\uD83D\uDEE1\uFE0F");
        icon.setTextSize(48);
        icon.setGravity(Gravity.CENTER);
        icon.setPadding(0, 0, 0, 6);
        content.addView(icon);

        TextView title = new TextView(this);
        title.setText("终结模式 · 强力清除");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, 10);
        content.addView(title);

        
        final ProgressBar spinner = new ProgressBar(this);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(
                dp(72), dp(72));
        sp.gravity = Gravity.CENTER;
        sp.topMargin = 6;
        sp.bottomMargin = 10;
        spinner.setLayoutParams(sp);
        spinner.setIndeterminate(true);
        content.addView(spinner);

        
        final TextView percentTv = new TextView(this);
        percentTv.setText("正在终止所有系统应用  0%");
        percentTv.setTextColor(0xFF7CFF8A);
        percentTv.setTextSize(20);
        percentTv.setGravity(Gravity.CENTER);
        percentTv.setPadding(0, 0, 0, 8);
        content.addView(percentTv);

        final TextView statusTv = new TextView(this);
        statusTv.setText("正在获取全部应用并强制停止...");
        statusTv.setTextColor(0xFFFFCC00);
        statusTv.setTextSize(15);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, 0, 0, 10);
        content.addView(statusTv);

        final TextView tipTv = new TextView(this);
        tipTv.setText("正在终止所有系统应用\n（已自动保护游龙安全护盾）");
        tipTv.setTextColor(0xFFFFCCCC);
        tipTv.setTextSize(14);
        tipTv.setGravity(Gravity.CENTER);
        tipTv.setPadding(0, 0, 0, 10);
        content.addView(tipTv);

        
        final java.util.concurrent.atomic.AtomicBoolean alive = new java.util.concurrent.atomic.AtomicBoolean(true);
        
        final java.util.concurrent.atomic.AtomicInteger percent = new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicInteger firstCount = new java.util.concurrent.atomic.AtomicInteger(0);
        final java.util.concurrent.atomic.AtomicBoolean firstDone = new java.util.concurrent.atomic.AtomicBoolean(false);

        
        final LinearLayout stage1Btn = new LinearLayout(this);
        stage1Btn.setOrientation(LinearLayout.VERTICAL);
        stage1Btn.setGravity(Gravity.CENTER);
        stage1Btn.setPadding(0, 8, 0, 0);
        content.addView(stage1Btn);

        Button btnStage1Close = new Button(this);
        btnStage1Close.setText("关闭（停止并退出）");
        btnStage1Close.setTextColor(Color.WHITE);
        btnStage1Close.setTextSize(15);
        btnStage1Close.setBackgroundColor(0xFF555555);
        btnStage1Close.setPadding(30, 16, 30, 16);
        LinearLayout.LayoutParams s1p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        btnStage1Close.setLayoutParams(s1p);
        stage1Btn.addView(btnStage1Close);
        btnStage1Close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finalForceStopLoop = false; 
                alive.set(false);           
                try { wm.removeView(root); } catch (Exception ignored) {}
            }
        });

        
        
        final Runnable[] percentTicker = new Runnable[1];
        percentTicker[0] = new Runnable() {
            @Override
            public void run() {
                if (!alive.get()) return;
                if (percent.get() < 99) {
                    percent.incrementAndGet();
                    percentTv.setText("正在终止所有系统应用  " + percent.get() + "%");
                }
                h.postDelayed(percentTicker[0], 350);
            }
        };

        
        final Runnable[] switchCheck = new Runnable[1];
        switchCheck[0] = new Runnable() {
            @Override
            public void run() {
                if (!alive.get()) {
                    finalForceStopLoop = false;
                    return;
                }
                if (firstDone.get() && percent.get() >= 92) {
                    percentTv.setText("正在终止所有系统应用  99%");
                    showFinalSelectStage(wm, root, content, firstCount.get());
                    return; 
                }
                h.postDelayed(switchCheck[0], 400);
            }
        };

        
        new Thread(new Runnable() {
            @Override
            public void run() {
                
                if (!StellarUtils.isStellarAvailable() || !StellarUtils.hasStellarPermission()) {
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            spinner.setVisibility(View.GONE);
                            percentTv.setVisibility(View.GONE);
                            statusTv.setText("⚠ 需要 Shizuku 权限");
                            statusTv.setTextColor(0xFFFF6B6B);
                            tipTv.setText("请先在 Shizuku 应用中授权本应用\n授权后重新触发终结模式");
                            tipTv.setTextColor(0xFFFF6B6B);
                        }
                    });
                    return;
                }

                finalForceStopLoop = true;
                finalForceStopPkgs = null; 

                
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!alive.get()) {
                            finalForceStopLoop = false;
                            return;
                        }
                        h.postDelayed(percentTicker[0], 120);
                        h.postDelayed(switchCheck[0], 500);
                    }
                });

                
                int stopCount = doFinalForceStopOnce();
                firstCount.set(stopCount);
                firstDone.set(true);

                if (!alive.get()) {
                    finalForceStopLoop = false;
                    return;
                }

                
                percent.set(Math.max(percent.get(), Math.min(60, Math.max(15, firstCount.get() / 10))));
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!alive.get()) {
                            finalForceStopLoop = false;
                            return;
                        }
                        percentTv.setText("正在终止所有系统应用  " + percent.get() + "%");
                        statusTv.setText("已终结 " + firstCount.get() + " 个应用");
                    }
                });

                
                
                
                while (finalForceStopLoop && alive.get()) {
                    try { Thread.sleep(1500); } catch (InterruptedException e) { break; }
                    if (!finalForceStopLoop || !alive.get()) break;
                    doFinalForceStopOnce();
                }
            }
        }).start();
    }

    
    
    
    
    private int doFinalForceStopOnce() {
        try {
            if (!finalForceStopLoop) return 0;

            
            if (finalForceStopPkgs == null) {
                ThirdPartyAppScanner.Result scan = ThirdPartyAppScanner.scan(this);
                final java.util.List<String> pkgs = new ArrayList<>();
                for (String p : scan.packages) {
                    if (p == null || p.isEmpty()) continue;
                    if (isProtectedFinalPkg(p)) continue;
                    if (isFinalSystemCriticalPkg(p)) continue;
                    if (isWhitelisted(p)) continue;
                    pkgs.add(p);
                }
                Log.w(TAG, "终结模式首轮解析出 " + pkgs.size() + " 个应用待 force-stop（"
                        + scan.summary() + "）");
                finalForceStopPkgs = pkgs;
                forceStopPkgRange(pkgs, 0, pkgs.size());
                return pkgs.size();
            }

            
            forceStopPkgRange(finalForceStopPkgs, 0, finalForceStopPkgs.size());
            Log.i(TAG, "终结模式循环中：复用首轮列表，force-stop "
                    + finalForceStopPkgs.size() + " 个第三方应用");
            return finalForceStopPkgs.size();
        } catch (Exception e) {
            Log.e(TAG, "终结模式 force-stop 失败", e);
            return 0;
        }
    }

    
    private void forceStopPkgRange(java.util.List<String> pkgs, int start, int end) {
        StringBuilder batch = new StringBuilder();
        int cnt = 0;
        for (int i = start; i < end && i < pkgs.size(); i++) {
            String p = pkgs.get(i);
            if (isProtectedFinalPkg(p)) continue;      
            if (isFinalSystemCriticalPkg(p)) continue; 
            if (cnt > 0) batch.append("; ");
            batch.append("am force-stop ").append(p);
            cnt++;
            if (cnt >= 10) {
                runFinalCommand(batch.toString());
                batch.setLength(0);
                cnt = 0;
            }
        }
        if (cnt > 0) runFinalCommand(batch.toString());
    }

    
    private String runFinalCommand(String cmd) {
        
        if (cmd != null && (cmd.contains("com.youlong.hd") || cmd.contains("com.youlong.zoo")
                || cmd.contains("com.youlong.tool") || cmd.contains(getPackageName()))) {
            Log.w(TAG, "终结模式命令包含保护包名，已拦截丢弃: " + cmd);
            return "BLOCKED(protected)";
        }
        if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
            return StellarUtils.runCommand(cmd, 60000);
        }
        return execShell(cmd);
    }

    
    private boolean isProtectedFinalPkg(String name) {
        if (name == null || name.isEmpty()) return true;
        if (name.equals(getPackageName())) return true;   
        if (name.equals("com.youlong.hd")) return true;  
        if (name.equals("com.youlong.zoo")) return true; 
        if (name.equals("com.youlong.tool")) return true; 
        
        if (isWhitelisted(name) || VirusAutoScanner.isWhitelisted(this, name)) return true;
        return false;
    }

    
    
    
    
    private boolean isFinalSystemCriticalPkg(String name) {
        if (name == null || name.isEmpty()) return false;
        
        if (name.equals("com.android.systemui")) return true;
        if (name.startsWith("com.android.internal.systemui.")) return true;
        if (name.startsWith("com.android.systemui.")) return true;
        
        if (name.contains("systemuiplugin") || name.contains("SystemUI")) return true;
        if (name.equals("com.vivo.minscreen")) return true; 
        
        if (name.startsWith("com.android.providers.")) return true;
        
        if (name.equals("com.android.shell")) return true;
        if (name.equals("com.android.incallui")) return true;
        if (name.equals("com.android.emergency")) return true;
        if (name.equals("com.android.mtp")) return true;
        
        if (name.startsWith("com.android.inputmethod")) return true;
        
        if (name.equals("com.google.android.webview")) return true;
        return false;
    }

    
    private int dp(int value) {
        return Math.round(getResources().getDisplayMetrics().density * value);
    }

    
    private String cleanPkgName(String raw) {
        if (raw == null) return "";
        String s = raw.replace("\uFEFF", "").replace("\r", "").trim();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_') {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    
    private void showFinalSelectStage(final WindowManager wm, final LinearLayout root,
                                      final LinearLayout content, final int stopCount) {
        content.removeAllViews();

        
        TextView icon = new TextView(this);
        icon.setText("\uD83D\uDD28");
        icon.setTextSize(52);
        icon.setGravity(Gravity.CENTER);
        icon.setPadding(0, 0, 0, 8);
        content.addView(icon);

        
        TextView title = new TextView(this);
        title.setText("请选择可疑应用，我们将强力清除他");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, 8);
        content.addView(title);

        TextView sub = new TextView(this);
        sub.setText("已终结 " + stopCount + " 个应用（已排除游龙安全护盾，仍在循环终结中）\n请勾选可疑应用，高敏感权限应用优先");
        sub.setTextColor(0xFFFFCC00);
        sub.setTextSize(14);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, 0, 0, 12);
        content.addView(sub);

        
        final TextView hintTv = new TextView(this);
        hintTv.setText("");
        hintTv.setTextColor(0xFFFF6B6B);
        hintTv.setTextSize(14);
        hintTv.setGravity(Gravity.CENTER);
        hintTv.setPadding(0, 0, 0, 8);
        content.addView(hintTv);

        
        final ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.bottomMargin = 12;
        scroll.setLayoutParams(slp);

        final LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        listContainer.setGravity(Gravity.CENTER);
        scroll.addView(listContainer);

        TextView loadingTv = new TextView(this);
        loadingTv.setText("正在加载应用列表...");
        loadingTv.setTextColor(0xFFAAAAAA);
        loadingTv.setTextSize(15);
        loadingTv.setGravity(Gravity.CENTER);
        loadingTv.setPadding(0, 20, 0, 20);
        listContainer.addView(loadingTv);
        content.addView(scroll);

        
        final LinearLayout btnContainer = new LinearLayout(this);
        btnContainer.setOrientation(LinearLayout.VERTICAL);
        btnContainer.setGravity(Gravity.CENTER);
        content.addView(btnContainer);

        
        
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.util.List<String[]> apps = getFinalThirdPartyApps();
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        
                        if (root.getParent() == null) return;
                        buildFinalSelectList(wm, root, content, stopCount, listContainer,
                                btnContainer, hintTv, apps);
                    }
                });
            }
        }).start();
    }

    
    private void buildFinalSelectList(final WindowManager wm, final LinearLayout root,
                                      final LinearLayout content, final int stopCount,
                                      final LinearLayout listContainer,
                                      final LinearLayout btnContainer,
                                      final TextView hintTv,
                                      final java.util.List<String[]> apps) {
        listContainer.removeAllViews();
        btnContainer.removeAllViews();
        hintTv.setText("");

        final java.util.List<CheckBox> boxes = new ArrayList<>();
        if (apps.isEmpty()) {
            TextView emptyTv = new TextView(this);
            emptyTv.setText("未发现第三方应用");
            emptyTv.setTextColor(0xFFAAAAAA);
            emptyTv.setTextSize(15);
            emptyTv.setGravity(Gravity.CENTER);
            emptyTv.setPadding(0, 20, 0, 20);
            listContainer.addView(emptyTv);
        } else {
            for (final String[] app : apps) {
                final CheckBox cb = new CheckBox(this);
                String label = app[0];
                String apkg = app[1];
                boolean highRisk = app.length > 2 && "1".equals(app[2]);
                cb.setText((highRisk ? "⚠ " : "") + label + "\n" + apkg);
                cb.setTextColor(highRisk ? 0xFFFF6B6B : Color.WHITE);
                cb.setTextSize(14);
                cb.setPadding(12, 8, 12, 8);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                clp.setMargins(0, 6, 0, 6);
                cb.setLayoutParams(clp);
                listContainer.addView(cb);
                boxes.add(cb);
            }
        }

        
        final Button btnConfirm = new Button(this);
        btnConfirm.setText("确定");
        btnConfirm.setTextColor(Color.WHITE);
        btnConfirm.setTextSize(18);
        btnConfirm.setBackgroundColor(0xFFD32F2F);
        btnConfirm.setPadding(40, 24, 40, 24);
        LinearLayout.LayoutParams cbp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        cbp.bottomMargin = 12;
        btnConfirm.setLayoutParams(cbp);
        btnContainer.addView(btnConfirm);

        
        btnConfirm.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnConfirm.setEnabled(false);
                final java.util.List<String> selected = new ArrayList<>();
                for (int i = 0; i < boxes.size(); i++) {
                    if (boxes.get(i).isChecked()) {
                        selected.add(apps.get(i)[1]);
                    }
                }
                if (selected.isEmpty()) {
                    hintTv.setText("请先勾选可疑应用");
                    btnConfirm.setEnabled(true);
                    return;
                }
                
                
                showFinalClearingStage(wm, root, content, selected, "正在卸载所选应用...", true);
            }
        });

        
        final Button btnRecover = new Button(this);
        btnRecover.setText("我不小心误触了，立即重启恢复");
        btnRecover.setTextColor(0xFFDDDDDD);
        btnRecover.setTextSize(14);
        btnRecover.setBackgroundColor(0xFF555555);
        btnRecover.setPadding(30, 16, 30, 16);
        LinearLayout.LayoutParams rcp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rcp.topMargin = 16;
        btnRecover.setLayoutParams(rcp);
        btnContainer.addView(btnRecover);

        
        btnRecover.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnRecover.setEnabled(false);
                btnRecover.setText("正在重启...");
                btnConfirm.setEnabled(false);
                finalForceStopLoop = false; 
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r;
                        if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                            r = StellarUtils.runCommand("reboot", 10000);
                        } else {
                            r = execShell("reboot");
                        }
                        Log.w(TAG, "终结模式误触恢复 reboot 结果: " + r);
                    }
                }).start();
            }
        });

        
        final Button btnFinalClose = new Button(this);
        btnFinalClose.setText("关闭（退出，不执行任何操作）");
        btnFinalClose.setTextColor(0xFFAAAAAA);
        btnFinalClose.setTextSize(14);
        btnFinalClose.setBackgroundColor(0xFF3A3A3A);
        btnFinalClose.setPadding(30, 16, 30, 16);
        LinearLayout.LayoutParams fcp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        fcp.topMargin = 10;
        btnFinalClose.setLayoutParams(fcp);
        btnContainer.addView(btnFinalClose);
        btnFinalClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                finalForceStopLoop = false; 
                try { wm.removeView(root); } catch (Exception ignored) {}
            }
        });
    }

    
    
    private void freezeSuspectApp(String pkg) {
        if (pkg == null || pkg.isEmpty() || isProtectedFinalPkg(pkg)) return;
        try {
            String cmd = "pm suspend --user 0 " + pkg + " >/dev/null 2>&1; "
                    + "pm disable-user --user 0 " + pkg + " >/dev/null 2>&1; "
                    + "echo " + pkg + " >> /data/local/tmp/youlong_frozen_list.txt; echo OK";
            String out = null;
            
            try {
                if (RootProxy.isRootAvailable()) {
                    out = RootProxy.runAsRoot(cmd, 8000);
                }
            } catch (Throwable ignored) {}
            if (out == null || out.startsWith("ERROR")) {
                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    out = StellarUtils.runCommand(cmd, 10000);
                } else {
                    out = execShell(cmd);
                }
            }
            Log.w(TAG, "冻结可疑应用 " + pkg + " => " + out);
        } catch (Throwable tr) {
            Log.w(TAG, "冻结可疑应用失败: " + pkg, tr);
        }
    }

    









    private void disableAllDeviceAdminsForUninstall() {
        try {
            String cmd = "for c in $(dumpsys device_policy 2>/dev/null "
                    + "| sed -n 's/.*admin=ComponentInfo{\\([^}]*\\)}.*/\\1/p' | sort -u); do "
                    + "p=${c%%/*}; "
                    + "case \"$p\" in " + getPackageName() + ") continue;; esac; "
                    + "pm disable-user --user 0 $p >/dev/null 2>&1; "
                    + "dpm remove-active-admin $c >/dev/null 2>&1; "
                    + "done; echo OK";
            
            
            
            String out = null;
            try {
                if (RootProxy.isRootAvailable()) {
                    out = RootProxy.runAsRoot(cmd, 120000);
                }
            } catch (Throwable ignored) {
            }
            if (out == null || out.startsWith("ERROR")) {
                out = runPrivileged(cmd);
            }
            Log.w(TAG, "停用所有设备管理者结果: " + out);
        } catch (Throwable tr) {
            Log.w(TAG, "停用设备管理者失败", tr);
        }
    }

    private java.util.List<String[]> frozenEntries() {
        java.util.List<String[]> result = new ArrayList<>();
        try {
            String cmd = "cat /data/local/tmp/youlong_frozen_list.txt 2>/dev/null; "
                    + "pm list packages -d 2>/dev/null";
            String out;
            if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                out = StellarUtils.runCommand(cmd, 10000);
            } else {
                out = execShell(cmd);
            }
            java.util.LinkedHashSet<String> pkgs = new java.util.LinkedHashSet<>();
            if (out != null) {
                for (String line : out.split("\\r?\\n")) {
                    String t = line == null ? "" : line.trim();
                    if (t.startsWith("package:")) t = t.substring("package:".length()).trim();
                    if (t.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+")) pkgs.add(t);
                }
            }
            for (String p : pkgs) {
                try {
                    android.content.pm.ApplicationInfo ai = getPackageManager()
                            .getApplicationInfo(p, android.content.pm.PackageManager.MATCH_DISABLED_COMPONENTS);
                    if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                            && (ai.flags & android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) {
                        continue;
                    }
                    CharSequence cs = getPackageManager().getApplicationLabel(ai);
                    result.add(new String[]{cs == null ? p : cs.toString(), p});
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "读取冻结列表失败", tr);
        }
        return result;
    }

    
    private void showFinalClearingStage(final WindowManager wm, final LinearLayout root,
                                        final LinearLayout content,
                                        final java.util.List<String> targets,
                                        final String statusText,
                                        final boolean uninstall) {
        
        finalForceStopLoop = false;

        content.removeAllViews();

        TextView icon = new TextView(this);
        icon.setText("\uD83D\uDD25");
        icon.setTextSize(52);
        icon.setGravity(Gravity.CENTER);
        icon.setPadding(0, 0, 0, 8);
        content.addView(icon);

        final TextView statusTv = new TextView(this);
        statusTv.setText(statusText);
        statusTv.setTextColor(0xFFFFCC00);
        statusTv.setTextSize(16);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, 0, 0, 16);
        content.addView(statusTv);

        
        final Button btnClearingClose = new Button(this);
        btnClearingClose.setText("关闭（退出，不执行任何操作）");
        btnClearingClose.setTextColor(0xFFAAAAAA);
        btnClearingClose.setTextSize(14);
        btnClearingClose.setBackgroundColor(0xFF3A3A3A);
        btnClearingClose.setPadding(30, 16, 30, 16);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        btnClearingClose.setLayoutParams(clp);
        content.addView(btnClearingClose);
        btnClearingClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try { wm.removeView(root); } catch (Exception ignored) {}
            }
        });

        
        new Thread(new Runnable() {
            @Override
            public void run() {
                
                
                
                long waitUntil = System.currentTimeMillis() + 2000;
                while (finalForceStopLoop && System.currentTimeMillis() < waitUntil) {
                    try { Thread.sleep(200); } catch (InterruptedException e) { break; }
                }

                
                
                
                java.util.List<String> safeTargets = new ArrayList<>();
                for (String t : targets) {
                    if (isProtectedFinalPkg(t)) continue; 
                    safeTargets.add(t);
                }
                if (uninstall) {
                    
                    runPreUninstallAdminRevoke(safeTargets);
                    StringBuilder uninstallCmd = new StringBuilder();
                    for (int i = 0; i < safeTargets.size(); i++) {
                        if (i > 0) uninstallCmd.append("; ");
                        uninstallCmd.append("pm uninstall --user 0 ").append(safeTargets.get(i));
                    }
                    String one = safeTargets.isEmpty() ? "" : runFinalCommand(uninstallCmd.toString());
                    java.util.List<String> failed = new ArrayList<>();
                    for (String t : safeTargets) {
                        if (isAppInstalled(t)) {
                            Log.w(TAG, "卸载失败，改为冻结: " + t + " out=" + one);
                            freezeSuspectApp(t);
                            failed.add(t);
                        }
                    }
                    Log.w(TAG, "终结模式卸载完成 " + safeTargets.size() + " 个，失败转冻结 " + failed.size() + " 个");
                } else {
                    StringBuilder cmdSb = new StringBuilder();
                    boolean first = true;
                    for (String t : safeTargets) {
                        if (!first) cmdSb.append("; ");
                        cmdSb.append("pm disable-user --user 0 ").append(t);
                        first = false;
                    }
                    String finalResult = runFinalCommand(cmdSb.toString());
                    Log.w(TAG, "终结模式 disable-user 结果: " + finalResult + " (共" + safeTargets.size() + "个)");
                }

                h.post(new Runnable() {
                    @Override
                    public void run() {
                        
                        if (root.getParent() == null) return;
                        
                        showFinalRebootStage(wm, root, content, targets.size(), uninstall);
                    }
                });
            }
        }).start();
    }

    
    private void showFinalRebootStage(final WindowManager wm, final LinearLayout root,
                                      final LinearLayout content, final int clearedCount,
                                      final boolean uninstall) {
        content.removeAllViews();

        TextView icon = new TextView(this);
        icon.setText("\uD83D\uDD04");
        icon.setTextSize(56);
        icon.setGravity(Gravity.CENTER);
        icon.setPadding(0, 0, 0, 8);
        content.addView(icon);

        TextView title = new TextView(this);
        title.setText("清除完成，需要重启手机");
        title.setTextColor(Color.WHITE);
        title.setTextSize(22);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, 10);
        content.addView(title);

        TextView desc = new TextView(this);
        if (uninstall) {
            
            desc.setText("已卸载 " + clearedCount + " 个可疑应用\n重启后生效，卸载状态持久保持");
        } else {
            
            desc.setText("已冻结 " + clearedCount + " 个可疑应用\n重启后生效，冻结状态持久保持");
        }
        desc.setTextColor(0xFFFFCC00);
        desc.setTextSize(15);
        desc.setGravity(Gravity.CENTER);
        desc.setPadding(0, 0, 0, 24);
        content.addView(desc);

        
        final LinearLayout btnContainer = new LinearLayout(this);
        btnContainer.setOrientation(LinearLayout.VERTICAL);
        btnContainer.setGravity(Gravity.CENTER);
        content.addView(btnContainer);

        
        final Button btnReboot = new Button(this);
        btnReboot.setText("立即重启");
        btnReboot.setTextColor(Color.WHITE);
        btnReboot.setTextSize(18);
        btnReboot.setBackgroundColor(0xFFD32F2F);
        btnReboot.setPadding(40, 24, 40, 24);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        rp.bottomMargin = 12;
        btnReboot.setLayoutParams(rp);
        btnContainer.addView(btnReboot);

        
        final Button btnLater = new Button(this);
        btnLater.setText("稍后重启");
        btnLater.setTextColor(0xFFAAAAAA);
        btnLater.setTextSize(15);
        btnLater.setBackgroundColor(0xFF444444);
        btnLater.setPadding(30, 18, 30, 18);
        LinearLayout.LayoutParams lap = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        btnLater.setLayoutParams(lap);
        btnContainer.addView(btnLater);

        btnReboot.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                btnReboot.setEnabled(false);
                btnReboot.setText("正在重启...");
                new Thread(new Runnable() {
                    @Override
                    public void run() {
                        String r;
                        if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                            r = StellarUtils.runCommand("reboot", 10000);
                        } else {
                            r = execShell("reboot");
                        }
                        Log.w(TAG, "终结模式 reboot 结果: " + r);
                    }
                }).start();
            }
        });

        btnLater.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                lastShakeRescueTime = SystemClock.elapsedRealtime();
                try { wm.removeView(root); } catch (Exception ignored) {}
            }
        });
    }

    
    
    
    
    
    
    
    
    
    
    private void showDailyOverlay(final WindowManager wm, final String pkg,
                                  final String reason, final boolean isVolumeRescue) {
        if (dailyOverlayShowing) {
            
            
            View r = dailyOverlayRoot;
            if (r == null || r.getParent() == null) {
                Log.w(TAG, "日常模式：旧覆盖层已脱离窗口，重置标记后重新弹出");
                dailyOverlayShowing = false;
                dailyOverlayRoot = null;
                dailyOverlayLastShownAt = 0L;
            } else if (System.currentTimeMillis() - dailyOverlayLastShownAt
                    < DAILY_OVERLAY_REOPEN_DEBOUNCE_MS) {
                
                Log.w(TAG, "日常模式覆盖层刚弹出，忽略重复触发");
                return;
            } else {
                
                
                
                Log.w(TAG, "日常模式覆盖层已存在较久，重新触发：关闭旧覆盖层后重开");
                if (r instanceof LinearLayout) {
                    closeDailyOverlay(wm, (LinearLayout) r);
                } else {
                    try { wm.removeView(r); } catch (Exception ignored) {}
                    dailyOverlayShowing = false;
                    dailyOverlayRoot = null;
                    dailyAborted = true;
                    dailyOverlayLastShownAt = 0L;
                }
            }
        }
        try {
            int type;
            int a11yType = AdSkipService.accessibilityOverlayType();
            
            if (canDrawOverlays() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else if (a11yType != -1) {
                type = a11yType;
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
            } else {
                type = WindowManager.LayoutParams.TYPE_SYSTEM_ERROR;
            }

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    WindowManager.LayoutParams.MATCH_PARENT,
                    WindowManager.LayoutParams.MATCH_PARENT,
                    type,
                    (type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                            ? WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE : 0)
                            | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_OVERSCAN
                            | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                            | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                            | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                            | WindowManager.LayoutParams.FLAG_FULLSCREEN
                            | WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.OPAQUE);
            lp.gravity = Gravity.TOP | Gravity.START;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lp.layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
            }
            dailyOverlayLp = lp;

            
            final LinearLayout root = new LinearLayout(this);
            root.setOrientation(LinearLayout.VERTICAL);
            root.setGravity(Gravity.CENTER);
            root.setBackgroundColor(0xDD0D1B3D);
            root.setPadding(40, 60, 40, 60);
            root.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_IMMERSIVE
                            | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            );
            root.setFitsSystemWindows(false);

            
            final LinearLayout content = new LinearLayout(this);
            content.setOrientation(LinearLayout.VERTICAL);
            content.setGravity(Gravity.CENTER);
            root.addView(content, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.MATCH_PARENT));

            wm.addView(root, lp);
            dailyOverlayShowing = true;
            dailyOverlayRoot = root;
            dailyAborted = false;
            dailyOverlayLastShownAt = System.currentTimeMillis();
            Log.i(TAG, "日常模式覆盖层已显示: " + pkg + " / " + reason);

            
            showDailyThreatStage(wm, root, content);
        } catch (SecurityException e) {
            Log.w(TAG, "日常模式覆盖层权限不足(SYSTEM_ALERT_WINDOW)", e);
        } catch (Exception e) {
            Log.e(TAG, "showDailyOverlay 失败", e);
        }
    }

    
    private void closeDailyOverlay(final WindowManager wm, final LinearLayout root) {
        dailyAborted = true;
        
        
        
        stopUninstallForceStopLoop();
        dailyOverlayShowing = false;
        dailyOverlayRoot = null;
        dailyOverlayLastShownAt = 0L;
        lastShakeRescueTime = SystemClock.elapsedRealtime(); 
        try { wm.removeView(root); } catch (Exception ignored) {}
    }

    
    private void showDailyThreatStage(final WindowManager wm, final LinearLayout root,
                                      final LinearLayout content) {
        content.removeAllViews();

        TextView icon = new TextView(this);
        icon.setText("\uD83E\uDDA0");
        icon.setTextSize(52);
        icon.setGravity(Gravity.CENTER);
        icon.setPadding(0, 0, 0, 8);
        content.addView(icon);

        TextView title = new TextView(this);
        title.setText("你是否遭遇病毒威胁");
        title.setTextColor(Color.WHITE);
        title.setTextSize(24);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, 14);
        content.addView(title);

        final TextView statusTv = new TextView(this);
        statusTv.setText("正在终止全部第三方应用...");
        statusTv.setTextColor(0xFFFFCC00);
        statusTv.setTextSize(14);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, 0, 0, 8);
        content.addView(statusTv);

        final TextView countdownTv = new TextView(this);
        countdownTv.setText("10 秒后自动选择「是」");
        countdownTv.setTextColor(0xFF7CFF8A);
        countdownTv.setTextSize(15);
        countdownTv.setGravity(Gravity.CENTER);
        countdownTv.setPadding(0, 0, 0, 22);
        content.addView(countdownTv);

        
        final LinearLayout btnContainer = new LinearLayout(this);
        btnContainer.setOrientation(LinearLayout.VERTICAL);
        btnContainer.setGravity(Gravity.CENTER);
        content.addView(btnContainer);

        final Button btnYes = new Button(this);
        btnYes.setText("是");
        btnYes.setTextColor(Color.WHITE);
        btnYes.setTextSize(20);
        btnYes.setBackgroundColor(0xFFD32F2F);
        btnYes.setPadding(40, 24, 40, 24);
        LinearLayout.LayoutParams yp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        yp.bottomMargin = 12;
        btnYes.setLayoutParams(yp);
        btnContainer.addView(btnYes);

        final Button btnNo = new Button(this);
        btnNo.setText("否，误触了");
        btnNo.setTextColor(0xFFDDDDDD);
        btnNo.setTextSize(16);
        btnNo.setBackgroundColor(0xFF555555);
        btnNo.setPadding(30, 18, 30, 18);
        btnNo.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        btnContainer.addView(btnNo);

        final java.util.concurrent.atomic.AtomicBoolean answered =
                new java.util.concurrent.atomic.AtomicBoolean(false);

        
        final Runnable[] goSelect = new Runnable[1];
        goSelect[0] = new Runnable() {
            @Override
            public void run() {
                if (!answered.compareAndSet(false, true)) return;
                if (!dailyOverlayShowing || dailyAborted) return;
                showDailySelectStage(wm, root, content);
            }
        };

        btnYes.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                goSelect[0].run();
            }
        });
        btnNo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                answered.set(true);
                closeDailyOverlay(wm, root);
            }
        });

        
        final java.util.concurrent.atomic.AtomicInteger cd =
                new java.util.concurrent.atomic.AtomicInteger(10);
        final Runnable[] cdTask = new Runnable[1];
        cdTask[0] = new Runnable() {
            @Override
            public void run() {
                if (!dailyOverlayShowing || dailyAborted || answered.get()) return;
                int left = cd.decrementAndGet();
                if (left <= 0) {
                    countdownTv.setText("未响应，已自动选择「是」");
                    goSelect[0].run();
                    return;
                }
                countdownTv.setText(left + " 秒后自动选择「是」");
                h.postDelayed(cdTask[0], 1000);
            }
        };
        h.postDelayed(cdTask[0], 1000);

        
        final boolean shizukuOk =
                StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission();
        if (!shizukuOk) {
            statusTv.setText("Shizuku 未连接，无法自动终止应用（卸载功能不受影响）");
            statusTv.setTextColor(0xFFFF9500);
        }
        dailyForceStopLoop = true;
        dailyForceStopPkgs = null; 
        
        
        
        new Thread(new Runnable() {
            @Override
            public void run() {
                runDailyAccessibilityHarden();
            }
        }, "daily-a11y-harden").start();
        new Thread(new Runnable() {
            @Override
            public void run() {
                while (dailyForceStopLoop && dailyOverlayShowing && !dailyAborted) {
                    
                    
                    
                    
                    
                    
                    
                    
                    runDailyAccessibilityHarden();
                    final int n = doDailyForceStopOnce();
                    if (n > 0) {
                        h.post(new Runnable() {
                            @Override
                            public void run() {
                                if (!dailyOverlayShowing || dailyAborted) return;
                                statusTv.setText("已终止 " + n + " 个第三方应用（持续循环中）");
                                statusTv.setTextColor(0xFFFFCC00);
                            }
                        });
                    }
                    try { Thread.sleep(1500); } catch (InterruptedException e) { break; }
                }
            }
        }).start();
    }

    
    
    
    
    
    
    private volatile long lastA11yLockdownTs = 0L;
    private static final long A11Y_LOCKDOWN_COOLDOWN_MS = 3000L;

    private void hardenAccessibilityForEscape(String why) {
        long now = System.currentTimeMillis();
        if (now - lastA11yLockdownTs < A11Y_LOCKDOWN_COOLDOWN_MS) return;
        lastA11yLockdownTs = now;
        try {
            if (checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
                    != PackageManager.PERMISSION_GRANTED) {
                Log.w(TAG, "未授予修改系统设置，跳过关闭其他应用无障碍");
                FullActionLog.log(this, "LOCKDOWN", "跳过：未授予 WRITE_SECURE_SETTINGS");
                h.post(() -> {
                    try {
                        Toast.makeText(this,
                                "未授予「修改系统设置」，无法自动关闭其他应用无障碍",
                                Toast.LENGTH_SHORT).show();
                    } catch (Throwable ignored) {}
                });
                return;
            }
            loadWhitelist();
            final String self = getPackageName();
            final String selfComponent = self + "/" + AdSkipService.class.getName();
            android.content.ContentResolver cr = getContentResolver();
            String cur = Settings.Secure.getString(cr,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            StringBuilder keep = new StringBuilder();
            boolean hasSelf = false;
            if (cur != null) {
                for (String raw : cur.trim().split(":")) {
                    String e = raw == null ? "" : raw.trim();
                    if (e.isEmpty()) continue;
                    int slash = e.indexOf('/');
                    String p = slash > 0 ? e.substring(0, slash) : e;
                    if (p.equals(self)) {
                        hasSelf = true;
                        if (keep.indexOf(e) < 0) {
                            if (keep.length() > 0) keep.append(':');
                            keep.append(e);
                        }
                    }
                }
            }
            if (!hasSelf) {
                if (keep.length() > 0) keep.append(':');
                keep.append(selfComponent);
            }
            String next = keep.toString();
            String old = cur == null ? "" : cur;
            if (!next.equals(old)) {
                Settings.Secure.putString(cr,
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, next);
            }
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            Log.i(TAG, "逃生无障碍处理 why=" + why + " 保留=" + next);
            FullActionLog.log(this, "LOCKDOWN", "逃生无障碍处理 why=" + why + " 保留=" + next);
        } catch (Throwable tr) {
            Log.w(TAG, "逃生无障碍处理失败", tr);
            FullActionLog.log(this, "LOCKDOWN", "失败 why=" + why, tr);
        }
    }

    
    private String runPrivileged(String script) {
        return runPrivileged(script, 25000);
    }

    
    private String runPrivileged(String script, long timeoutMs) {
        try {
            if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                String o = StellarUtils.runCommand(script, timeoutMs);
                if (o != null && !o.startsWith("ERROR")) return o;
            }
        } catch (Throwable ignored) {
        }
        try {
            String o = RootProxy.runAsRoot(script, timeoutMs);
            if (o != null && !o.startsWith("ERROR")) return o;
        } catch (Throwable ignored) {
        }
        return execShell(script);
    }

    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    
    private void runDailyAccessibilityHarden() {
        try {
            final String self = getPackageName();
            if (self == null || self.isEmpty()) return;

            StringBuilder sb = new StringBuilder();
            sb.append("T=").append(self).append("; ");
            sb.append("C=$(settings get secure enabled_accessibility_services 2>/dev/null); ");
            sb.append("N=$(echo \"$C\" | tr ':' '\\n' | grep \"^$T/\" | tr '\\n' ':' | sed 's/:$//'); ");
            
            
            sb.append("if [ -n \"$N\" ] && [ \"$N\" != \"$C\" ]; then ");
            sb.append("timeout 5 settings put secure enabled_accessibility_services \"$N\" 2>/dev/null; fi; ");
            sb.append("if [ \"$(settings get secure accessibility_enabled 2>/dev/null)\" != \"1\" ]; then ");
            sb.append("timeout 5 settings put secure accessibility_enabled 1 2>/dev/null; fi; ");
            sb.append("echo \"当前启用：$(settings get secure enabled_accessibility_services 2>/dev/null)\"");

            final String script = sb.toString();
            final String out;
            if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                
                out = StellarUtils.runCommand(script, 12000);
            } else {
                out = execShell(script);
            }
            Log.i(TAG, "日常模式：无障碍服务已收窄到仅保留自身 —— "
                    + (out == null ? "null" : out.trim().replace('\n', ' ')));
            FullActionLog.log(this, "DAILY", "无障碍收窄（仅保留自身） out="
                    + (out == null ? "null" : out.trim().replace('\n', ' ')));
        } catch (Throwable tr) {
            
            
            Log.w(TAG, "日常模式：清理无障碍服务失败（已忽略）", tr);
        }
    }

    
    
    
    private int doDailyForceStopOnce() {
        try {
            if (!dailyForceStopLoop) return 0;
            java.util.List<String> pkgs = dailyForceStopPkgs;
            if (pkgs == null) {
                ThirdPartyAppScanner.Result scan = ThirdPartyAppScanner.scan(this);
                java.util.List<String> built = new ArrayList<>();
                for (String p : scan.packages) {
                    if (p == null || p.isEmpty()) continue;
                    if (isProtectedFinalPkg(p)) continue;
                    if (isFinalSystemCriticalPkg(p)) continue;
                    if (isWhitelisted(p)) continue;
                    built.add(p);
                }
                pkgs = built;
                dailyForceStopPkgs = pkgs;
                Log.w(TAG, "日常模式首轮扫描 " + pkgs.size() + " 个第三方应用（"
                        + scan.summary() + "）");
            }
            if (pkgs.isEmpty()) return 0;

            
            forceStopPkgRange(pkgs, 0, pkgs.size());
            Log.i(TAG, "日常模式：本轮已 force-stop " + pkgs.size() + " 个第三方应用（复用扫描列表）");
            FullActionLog.log(this, "DAILY", "本轮 force-stop 第三方应用 "
                    + pkgs.size() + " 个（复用列表）");
            return pkgs.size();
        } catch (Exception e) {
            Log.e(TAG, "日常模式 force-stop 失败", e);
            return 0;
        }
    }

    
    private void showDailySelectStage(final WindowManager wm, final LinearLayout root,
                                      final LinearLayout content) {
        content.removeAllViews();

        TextView icon = new TextView(this);
        icon.setText("\uD83D\uDCF1");
        icon.setTextSize(46);
        icon.setGravity(Gravity.CENTER);
        icon.setPadding(0, 0, 0, 6);
        content.addView(icon);

        TextView title = new TextView(this);
        title.setText("请选择要卸载的应用");
        title.setTextColor(Color.WHITE);
        title.setTextSize(20);
        title.setGravity(Gravity.CENTER);
        title.setPadding(0, 0, 0, 8);
        content.addView(title);

        TextView sub = new TextView(this);
        sub.setText("带无障碍 / 悬浮窗的应用已排在前面（可多选）");
        sub.setTextColor(0xFFFFCC00);
        sub.setTextSize(14);
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, 0, 0, 10);
        content.addView(sub);

        final TextView hintTv = new TextView(this);
        hintTv.setText("");
        hintTv.setTextColor(0xFFFF6B6B);
        hintTv.setTextSize(14);
        hintTv.setGravity(Gravity.CENTER);
        hintTv.setPadding(0, 0, 0, 8);
        content.addView(hintTv);

        final ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        slp.bottomMargin = 12;
        scroll.setLayoutParams(slp);

        final LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);

        TextView loadingTv = new TextView(this);
        loadingTv.setText("正在读取全部第三方应用...");
        loadingTv.setTextColor(0xFFAAAAAA);
        loadingTv.setTextSize(15);
        loadingTv.setGravity(Gravity.CENTER);
        loadingTv.setPadding(0, 20, 0, 20);
        listContainer.addView(loadingTv);
        content.addView(scroll);

        final LinearLayout btnContainer = new LinearLayout(this);
        btnContainer.setOrientation(LinearLayout.VERTICAL);
        btnContainer.setGravity(Gravity.CENTER);
        content.addView(btnContainer);

        
        new Thread(new Runnable() {
            @Override
            public void run() {
                final java.util.List<String[]> apps = getDailyThirdPartyApps();
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!dailyOverlayShowing || dailyAborted) return;
                        buildDailySelectList(wm, root, content, listContainer, btnContainer, hintTv, apps);
                    }
                });
            }
        }).start();
    }

    
    private void buildDailySelectList(final WindowManager wm, final LinearLayout root,
                                      final LinearLayout content,
                                      final LinearLayout listContainer,
                                      final LinearLayout btnContainer,
                                      final TextView hintTv,
                                      final java.util.List<String[]> apps) {
        listContainer.removeAllViews();
        btnContainer.removeAllViews();
        hintTv.setText("");

        final java.util.List<CheckBox> boxes = new ArrayList<>();
        if (apps.isEmpty()) {
            TextView emptyTv = new TextView(this);
            emptyTv.setText("未发现第三方应用");
            emptyTv.setTextColor(0xFFAAAAAA);
            emptyTv.setTextSize(15);
            emptyTv.setGravity(Gravity.CENTER);
            emptyTv.setPadding(0, 20, 0, 20);
            listContainer.addView(emptyTv);
        } else {
            for (String[] app : apps) {
                final CheckBox cb = new CheckBox(this);
                String label = app[0];
                String apkg = app[1];
                String mark = app.length > 2 && app[2] != null ? app[2] : "";
                boolean marked = !mark.isEmpty();
                cb.setText((marked ? "⚠ " : "") + label
                        + (marked ? "（" + mark + "）" : "") + "\n" + apkg);
                cb.setTextColor(marked ? 0xFFFF6B6B : Color.WHITE);
                cb.setTextSize(14);
                cb.setPadding(12, 8, 12, 8);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
                clp.setMargins(0, 6, 0, 6);
                cb.setLayoutParams(clp);
                listContainer.addView(cb);
                boxes.add(cb);
            }
        }

        
        final Button btnUninstall = new Button(this);
        btnUninstall.setText("我已选择完成，立刻卸载");
        btnUninstall.setTextColor(Color.WHITE);
        btnUninstall.setTextSize(18);
        btnUninstall.setBackgroundColor(0xFFD32F2F);
        btnUninstall.setPadding(40, 24, 40, 24);
        LinearLayout.LayoutParams up = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        up.bottomMargin = 12;
        btnUninstall.setLayoutParams(up);
        btnContainer.addView(btnUninstall);

        
        final Button btnClose = new Button(this);
        btnClose.setText("我误触了，关闭");
        btnClose.setTextColor(0xFFDDDDDD);
        btnClose.setTextSize(15);
        btnClose.setBackgroundColor(0xFF555555);
        btnClose.setPadding(30, 16, 30, 16);
        btnClose.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        btnContainer.addView(btnClose);

        btnUninstall.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                final java.util.List<String> selected = new ArrayList<>();
                for (int i = 0; i < boxes.size() && i < apps.size(); i++) {
                    if (boxes.get(i).isChecked()) selected.add(apps.get(i)[1]);
                }
                if (selected.isEmpty()) {
                    hintTv.setText("请先选择要卸载的应用");
                    return;
                }
                btnUninstall.setEnabled(false);
                btnClose.setEnabled(false);
                showDailyUninstallStage(wm, root, content, selected);
            }
        });

        btnClose.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeDailyOverlay(wm, root);
            }
        });
    }

    
    private void showDailyUninstallStage(final WindowManager wm, final LinearLayout root,
                                         final LinearLayout content,
                                         final java.util.List<String> targets) {
        dailyForceStopLoop = false; 

        content.removeAllViews();

        TextView icon = new TextView(this);
        icon.setText("\uD83D\uDD25");
        icon.setTextSize(52);
        icon.setGravity(Gravity.CENTER);
        icon.setPadding(0, 0, 0, 8);
        content.addView(icon);

        final TextView statusTv = new TextView(this);
        statusTv.setText("正在卸载所选应用...");
        statusTv.setTextColor(0xFFFFCC00);
        statusTv.setTextSize(16);
        statusTv.setGravity(Gravity.CENTER);
        statusTv.setPadding(0, 0, 0, 12);
        content.addView(statusTv);

        TextView tipTv = new TextView(this);
        tipTv.setText("请勿关闭屏幕，卸载完成后会自动关闭覆盖层");
        tipTv.setTextColor(0xFFAAAAAA);
        tipTv.setTextSize(13);
        tipTv.setGravity(Gravity.CENTER);
        tipTv.setPadding(0, 0, 0, 18);
        content.addView(tipTv);

        
        
        
        final TextView adminLogTv = new TextView(this);
        adminLogTv.setTextColor(0xFF9BE29B);
        adminLogTv.setTextSize(11);
        adminLogTv.setTypeface(android.graphics.Typeface.MONOSPACE);
        adminLogTv.setGravity(Gravity.START);
        adminLogTv.setPadding(8, 8, 8, 8);
        adminLogTv.setTextIsSelectable(true); 
        android.widget.ScrollView adminScroll = new android.widget.ScrollView(this);
        adminScroll.setBackgroundColor(0xFF141414);
        adminScroll.setPadding(6, 6, 6, 6);
        adminScroll.addView(adminLogTv);
        LinearLayout.LayoutParams adminLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f);
        adminLp.bottomMargin = 12;
        adminScroll.setLayoutParams(adminLp);
        adminScroll.setVisibility(View.GONE); 
        content.addView(adminScroll);

        
        final Button btnExit = new Button(this);
        btnExit.setText("关闭（退出，不执行后续操作）");
        btnExit.setTextColor(0xFFAAAAAA);
        btnExit.setTextSize(14);
        btnExit.setBackgroundColor(0xFF3A3A3A);
        btnExit.setPadding(30, 16, 30, 16);
        btnExit.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        content.addView(btnExit);
        btnExit.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                closeDailyOverlay(wm, root);
            }
        });

        new Thread(new Runnable() {
            @Override
            public void run() {
                
                
                long waitUntil = System.currentTimeMillis() + 2000;
                while (dailyForceStopLoop && System.currentTimeMillis() < waitUntil) {
                    try { Thread.sleep(200); } catch (InterruptedException e) { break; }
                }

                final java.util.List<String> safe = new ArrayList<>();
                for (String t : targets) {
                    if (isProtectedFinalPkg(t)) continue; 
                    safe.add(t);
                }
                if (safe.isEmpty()) {
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            if (dailyOverlayShowing && !dailyAborted) {
                                Toast.makeText(ProtectService.this,
                                        "没有需要卸载的应用", Toast.LENGTH_SHORT).show();
                                closeDailyOverlay(wm, root);
                            }
                        }
                    });
                    return;
                }

                
                
                
                
                
                
                
                
                
                
                
                
                
                
                
                
                
                

                
                
                
                
                startUninstallForceStopLoop(safe);

                String result = runPreUninstallAdminRevoke(safe);
                Log.i(TAG, "日常模式：预卸载解除设备管理员 -> " + result);
                final String adminResult = result;

                
                final boolean adminFailed = adminResult == null
                        || adminResult.startsWith("ERROR")
                        || adminResult.contains("✗ 移除失败")
                        || adminResult.contains("Permission denied")
                        || adminResult.contains("未授权");
                h.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            if (adminResult != null && adminResult.trim().length() > 0) {
                                adminLogTv.setText(adminResult.trim());
                                adminScroll.setVisibility(View.VISIBLE);
                            }
                            if (adminFailed) {
                                statusTv.setTextColor(0xFFFF6B6B);
                                statusTv.setText("解除设备管理员未完全成功，仍会尝试卸载（失败的应用会保留）...");
                            } else {
                                statusTv.setText("已解除设备管理员限制，开始卸载所选应用（后台持续强制停止中）...");
                            }
                        } catch (Exception ignored) {}
                    }
                });

                boolean shizukuOk =
                        (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission())
                                || RootProxy.isRootAvailable();
                final int[] frozenFallbackCount = {0};
                if (shizukuOk) {
                    
                    StringBuilder sb = new StringBuilder();
                    for (int i = 0; i < safe.size(); i++) {
                        if (i > 0) sb.append("; ");
                        sb.append("pm uninstall ").append(safe.get(i));
                    }
                    
                    
                    String uninstallOut = null;
                    try {
                        if (RootProxy.isRootAvailable()) {
                            uninstallOut = RootProxy.runAsRoot(sb.toString(), 180000);
                        }
                    } catch (Throwable ignored) {
                    }
                    if (uninstallOut == null || uninstallOut.startsWith("ERROR")) {
                        uninstallOut = runPrivileged(sb.toString(), 180000);
                    }
                    Log.w(TAG, "日常模式 卸载结果: " + uninstallOut + " (共" + safe.size() + "个)");
                    if (uninstallOut == null || uninstallOut.startsWith("ERROR")
                            || uninstallOut.contains("Permission denied")) {
                        shizukuOk = false;
                    }
                    
                    if (shizukuOk) {
                        final java.util.List<String> freezeFallback = new ArrayList<>();
                        for (String t : safe) {
                            try {
                                if (!isAppInstalled(t)) continue;
                                android.content.pm.ApplicationInfo ai = getPackageManager()
                                        .getApplicationInfo(t, 0);
                                if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                                        && (ai.flags & android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) {
                                    continue;
                                }
                                freezeFallback.add(t);
                            } catch (Throwable ignored) {
                            }
                        }
                        if (!freezeFallback.isEmpty()) {
                            Log.w(TAG, "日常模式卸载失败，改为冻结: " + freezeFallback);
                            for (String t : freezeFallback) freezeSuspectApp(t);
                            frozenFallbackCount[0] = freezeFallback.size();
                            h.post(new Runnable() {
                                @Override
                                public void run() {
                                    try {
                                        statusTv.setText("部分应用无法卸载，已自动冻结: "
                                                + freezeFallback.size() + " 个");
                                        statusTv.setTextColor(0xFFFFCC00);
                                    } catch (Exception ignored) {}
                                }
                            });
                        }
                    }
                }

                if (!shizukuOk) {
                    
                    
                    
                    stopUninstallForceStopLoop();
                    uninstallDailyViaSystemApi(wm, root, content, statusTv, safe);
                    return;
                }

                
                stopUninstallForceStopLoop();
                Log.i(TAG, "日常模式：批量卸载完成，已停止后台 force-stop 循环");

                h.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!dailyOverlayShowing || dailyAborted) return;
                        Toast.makeText(ProtectService.this,
                                frozenFallbackCount[0] > 0
                                        ? ("卸载失败 " + frozenFallbackCount[0] + " 个，已自动冻结")
                                        : "所选应用已卸载完成",
                                Toast.LENGTH_SHORT).show();
                        
                        closeDailyOverlay(wm, root);
                    }
                });
            }
        }).start();
    }

    



























    private void startUninstallForceStopLoop(final java.util.List<String> targets) {
        dailyForceStopLoop = true;

        
        final java.io.File flag = new java.io.File(getFilesDir(), "uninstall_fs_loop.flag");
        try {
            flag.getParentFile().mkdirs();
            flag.createNewFile();
        } catch (Throwable tr) {
            Log.w(TAG, "创建 force-stop 哨兵文件失败，循环将持续到超时", tr);
        }
        uninstallForceStopFlag = flag;

        
        StringBuilder quoted = new StringBuilder();
        if (targets != null) {
            for (String p : targets) {
                if (p == null || p.isEmpty()) continue;
                if (!p.matches("[A-Za-z0-9_.]+")) continue; 
                if (isProtectedFinalPkg(p)) continue;
                quoted.append(p).append(' ');
            }
        }
        final String targetList = quoted.toString().trim();

        StringBuilder sb = new StringBuilder();
        sb.append("TARGETS=\"").append(targetList).append("\"\n");
        sb.append("FLAG=\"").append(flag.getAbsolutePath()).append("\"\n");
        sb.append("i=0\n");
        
        sb.append("while [ $i -lt 600 ]; do\n");
        
        sb.append("  [ -f \"$FLAG\" ] || break\n");
        
        sb.append("  for p in $TARGETS; do\n");
        sb.append("    grep -Fxq \"$p\" /data/local/tmp/stellar_guard/command_whitelist.txt 2>/dev/null && continue\n");
        sb.append("    am force-stop $p 2>/dev/null\n");
        sb.append("  done\n");
        sb.append("  i=$((i+1))\n");
        sb.append("  sleep 0.5\n");
        sb.append("done\n");
        sb.append("rm -f \"$FLAG\"\n");
        sb.append("echo 'force-stop 循环结束'\n");

        
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    
                    String out = runPrivileged(sb.toString(), 300000);
                    Log.i(TAG, "后台 force-stop 循环退出: "
                            + (out == null ? "null" : out.substring(0, Math.min(80, out.length()))));
                } catch (Throwable tr) {
                    Log.w(TAG, "后台 force-stop 循环异常退出", tr);
                }
            }
        }, "daily-force-stop-loop");
        t.setDaemon(true);
        t.start();
        Log.i(TAG, "日常模式：已启动后台 force-stop 循环（目标 " + targetList + "）");
    }

    



    private void stopUninstallForceStopLoop() {
        dailyForceStopLoop = false;
        try {
            if (uninstallForceStopFlag != null && uninstallForceStopFlag.exists()) {
                uninstallForceStopFlag.delete();
            }
        } catch (Throwable ignored) {}
    }

    



































    private String runPreUninstallAdminRevoke(final java.util.List<String> targets) {
        
        StringBuilder quoted = new StringBuilder();
        if (targets != null) {
            for (String p : targets) {
                if (p == null || p.isEmpty()) continue;
                if (!p.matches("[A-Za-z0-9_.]+")) continue;  
                quoted.append(p).append(' ');
            }
        }
        final String targetList = quoted.toString().trim();

        
        
        
        
        java.io.File scriptFile = new java.io.File(getFilesDir(), "uninstall_helpers.sh");
        try {
            java.io.InputStream in = getAssets().open("uninstall_helpers.sh");
            java.io.FileOutputStream out = new java.io.FileOutputStream(scriptFile);
            byte[] raw = null;
            byte[] plain = null;
            try {
                
                
                
                
                raw = AssetsEncryptor.readAllBytes(in);
                plain = AssetsEncryptor.decrypt(raw);
                if (plain == null || plain.length == 0) {
                    throw new IllegalStateException("脚本解密结果为空");
                }
                out.write(plain);
                out.flush();
            } finally {
                if (plain != null) java.util.Arrays.fill(plain, (byte) 0);
                if (raw != null) java.util.Arrays.fill(raw, (byte) 0);
                try { out.close(); } catch (Exception ignored) {}
                try { in.close(); } catch (Exception ignored) {}
            }
        } catch (Throwable tr) {
            Log.e(TAG, "写出/解密 uninstall_helpers.sh 失败", tr);
            return "ERROR:无法解密脚本: " + tr;
        }
        
        try { scriptFile.setReadable(true, false); scriptFile.setExecutable(true, false); } catch (Throwable ignored) {}

        
        
        String cmd = "sh " + scriptFile.getAbsolutePath()
                + (targetList.isEmpty() ? "" : " " + targetList);
        Log.i(TAG, "执行预卸载脚本: " + cmd);

        
        
        
        
        
        
        String out = null;
        boolean usedRoot = false;
        try {
            if (RootProxy.isRootAvailable()) {
                out = RootProxy.runAsRoot(cmd, 180000);
                usedRoot = true;
                Log.i(TAG, "解除管理员：使用 root 执行，结果=" + (out == null ? "null" : out.length() + " 字符"));
            }
        } catch (Throwable tr) {
            Log.w(TAG, "解除管理员：root 执行失败，转 Stellar", tr);
        }
        if (out == null || out.startsWith("ERROR")) {
            try {
                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    out = StellarUtils.runCommand(cmd, 180000);
                    Log.i(TAG, "解除管理员：使用 Stellar 执行，结果=" + (out == null ? "null" : out.length() + " 字符"));
                }
            } catch (Throwable tr) {
                Log.w(TAG, "解除管理员：Stellar 执行失败", tr);
            }
        }
        if (out == null || out.startsWith("ERROR")) {
            try {
                out = execShell(cmd);
                Log.i(TAG, "解除管理员：使用本进程 sh 兜底，usedRoot=" + usedRoot);
            } catch (Throwable tr) {
                Log.w(TAG, "解除管理员：本进程 sh 兜底失败", tr);
            }
        }
        
        if (out != null && out.length() > 4000) {
            out = "…（前部已省略）…\n" + out.substring(out.length() - 4000);
        }
        return out;
    }

    
    
    
    
    private void uninstallDailyViaSystemApi(final WindowManager wm, final LinearLayout root,
                                            final LinearLayout content, final TextView statusTv,
                                            final java.util.List<String> pkgs) {
        h.post(new Runnable() {
            @Override
            public void run() {
                try {
                    statusTv.setText("Shizuku服务丢失，现在将调用系统API进行卸载");
                    statusTv.setTextColor(0xFFFF6B6B);
                } catch (Exception ignored) {}
            }
        });

        
        try { Thread.sleep(2500); } catch (InterruptedException ignored) {}

        
        h.post(new Runnable() {
            @Override
            public void run() {
                try { wm.removeView(root); } catch (Exception ignored) {}
            }
        });
        try { Thread.sleep(800); } catch (InterruptedException ignored) {}

        for (String p : pkgs) {
            if (dailyAborted) break;
            try {
                Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + p));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
                Log.w(TAG, "日常模式系统API卸载: " + p);
            } catch (Exception e) {
                Log.e(TAG, "日常模式系统API卸载失败: " + p, e);
            }
            
            try { Thread.sleep(3500); } catch (InterruptedException e) { break; }
        }

        try { Thread.sleep(1500); } catch (InterruptedException ignored) {}

        
        
        h.post(new Runnable() {
            @Override
            public void run() {
                if (dailyAborted) return;
                Toast.makeText(ProtectService.this,
                        "卸载流程已完成", Toast.LENGTH_SHORT).show();
                closeDailyOverlay(wm, root);
            }
        });
    }

    
    
    private java.util.List<String[]> getDailyThirdPartyApps() {
        java.util.List<String[]> highRiskList = new ArrayList<>();
        java.util.List<String[]> normalList = new ArrayList<>();
        PackageManager pm = getPackageManager();

        
        java.util.Set<String> accessibilityPkgs = new java.util.HashSet<>();
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                for (String s : enabled.split(":")) {
                    if (s.contains("/")) accessibilityPkgs.add(s.substring(0, s.indexOf('/')));
                }
            }
        } catch (Exception ignored) {}

        
        java.util.Set<String> declaredA11yPkgs = new java.util.HashSet<>();
        try {
            Intent a11yIntent = new Intent(
                    android.accessibilityservice.AccessibilityService.SERVICE_INTERFACE);
            java.util.List<android.content.pm.ResolveInfo> ris = pm.queryIntentServices(a11yIntent, 0);
            if (ris != null) {
                for (android.content.pm.ResolveInfo ri : ris) {
                    if (ri != null && ri.serviceInfo != null && ri.serviceInfo.packageName != null) {
                        declaredA11yPkgs.add(ri.serviceInfo.packageName);
                    }
                }
            }
        } catch (Exception ignored) {}

        AppOpsManager appOps = (AppOpsManager) getSystemService(APP_OPS_SERVICE);

        
        
        
        
        java.util.List<String> pkgNames = getThirdPartyPackageNamesFromShell();
        if (pkgNames.isEmpty()) {
            try {
                java.util.List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
                if (apps != null) {
                    for (ApplicationInfo ai : apps) {
                        if (ai == null || ai.packageName == null) continue;
                        if ((ai.flags & (ApplicationInfo.FLAG_SYSTEM
                                | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) continue;
                        pkgNames.add(ai.packageName);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "日常模式 getInstalledApplications 兜底失败", e);
            }
        }

        for (String pkg : pkgNames) {
            try {
                if (pkg == null || pkg.isEmpty()) continue;
                if (isProtectedFinalPkg(pkg)) continue; 

                ApplicationInfo ai = null;
                try {
                    ai = pm.getApplicationInfo(pkg, 0);
                } catch (Exception ignored) {
                }
                if (ai != null && (ai.flags & (ApplicationInfo.FLAG_SYSTEM
                        | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) continue;

                String label = pkg;
                try {
                    if (ai != null) {
                        CharSequence cs = ai.loadLabel(pm);
                        if (cs != null && cs.length() > 0) label = cs.toString();
                    }
                } catch (Exception ignored) {
                }

                
                String mark = "";
                if (accessibilityPkgs.contains(pkg)) {
                    mark = "无障碍";
                } else if (ai != null && isDailyOverlayGranted(appOps, ai)) {
                    mark = "悬浮窗";
                } else if (declaredA11yPkgs.contains(pkg)) {
                    mark = "无障碍(未启用)";
                }

                if (mark.isEmpty()) {
                    normalList.add(new String[]{label, pkg, ""});
                } else {
                    highRiskList.add(new String[]{label, pkg, mark});
                }
            } catch (Exception ignored) {
            }
        }

        
        java.util.List<String[]> all = new ArrayList<>(highRiskList);
        all.addAll(normalList);
        Log.i(TAG, "日常模式第三方应用列表：带无障碍/悬浮窗 " + highRiskList.size()
                + " 个，普通 " + normalList.size() + " 个");
        return all;
    }

    
    private boolean isDailyOverlayGranted(AppOpsManager appOps, ApplicationInfo ai) {
        try {
            if (appOps == null || ai == null) return false;
            int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    ai.uid, ai.packageName);
            return mode == AppOpsManager.MODE_ALLOWED;
        } catch (Exception e) {
            return false;
        }
    }

    
    
    
    
    
    
    
    
    
    
    
    
    
    

    
    private void virusScanOnce() {
        
        
        
        
        
        if (!getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getBoolean("auto_block_on", true)) {
            return;
        }
        
        final String autoBlockMode = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getString("auto_block_mode", "direct");

        final VirusDb.Data db = VirusDb.get(this);
        if (db.isEmpty()) return;

        
        virusCheckCount++;
        if (virusCheckCount >= VIRUS_RECHECK_EVERY) {
            virusCheckCount = 0;
            Log.i(TAG, "病毒库：已检测 " + VIRUS_RECHECK_EVERY + " 次，重新拉取服务器最新数据");
            VirusDb.refreshAsync(this);
        }

        
        if (virusPopupShowing || virusUninstallRunning) return;
        if (dailyOverlayShowing || finalForceStopLoop) return;

        
        
        
        java.util.List<String[]> apps = virusAppCache;
        if (apps == null) {
            requestVirusAppListRebuild();
            return;   
        }
        if (virusAppCacheTick >= 30) {
            requestVirusAppListRebuild();   
            virusAppCacheTick = 0;
        }
        virusAppCacheTick++;

        
        for (java.util.Iterator<String> it = virusHandledPkgs.iterator(); it.hasNext(); ) {
            String p = it.next();
            if (!isAppInstalled(p)) it.remove();
        }

        final List<String> certain = new ArrayList<>();       
        final List<String[]> suspect = new ArrayList<>();     
        for (String[] a : apps) {
            if (a == null || a.length < 2) continue;
            String pkg = a[0];
            String label = a[1];
            if (pkg == null || pkg.isEmpty()) continue;
            
            if (VirusAutoScanner.isWhitelisted(this, pkg)) {
                virusAutoPending.remove(pkg);
                virusHandledPkgs.remove(pkg);
                continue;
            }
            if (isProtectedFinalPkg(pkg)) continue;           
            if (virusHandledPkgs.contains(pkg)) continue;
            if (virusAutoPending.contains(pkg)) continue;

            if (db.isCertain(pkg, label)) {
                certain.add(pkg);
            } else {
                String why = db.matchSuspect(pkg, label);
                if (why != null) suspect.add(new String[]{pkg, label, why});
            }
        }

        if (!certain.isEmpty()) {
            Log.w(TAG, "病毒库：发现 " + certain.size() + " 个 100% 病毒应用, mode=" + autoBlockMode);
            for (String p : certain) Log.w(TAG, "病毒库命中(100%): " + p);
            if ("confirm".equals(autoBlockMode)) {
                
                h.post(() -> showVirusCertainConfirm(certain));
            } else {
                
                
                for (String p : certain) virusAutoPending.add(p);
                Log.w(TAG, "病毒库：10 秒倒计时后自动卸载 " + certain.size() + " 个 100% 病毒");
                h.post(() -> showVirusCertainConfirm(certain, true, 10));
            }
            return;
        }
        if (!suspect.isEmpty()) {
            Log.w(TAG, "病毒库：发现 " + suspect.size() + " 个可疑应用，询问用户是否卸载");
            for (String[] s : suspect) Log.w(TAG, "病毒库命中(可疑): " + s[0] + " / " + s[1] + " / " + s[2]);
            h.post(() -> showVirusAskOverlay(suspect));
        }
    }

    
    private java.util.List<String[]> buildVirusScanAppList() {
        java.util.List<String[]> out = new ArrayList<>();
        try {
            PackageManager pm = getPackageManager();
            List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
            for (ApplicationInfo ai : apps) {
                if (ai == null || ai.packageName == null) continue;
                if (VirusAutoScanner.isWhitelisted(this, ai.packageName)) continue;
                
                if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) continue;
                String label = "";
                try {
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null) label = cs.toString().trim();
                } catch (Exception ignored) {}
                out.add(new String[]{ai.packageName, label});
            }
        } catch (Exception e) {
            Log.e(TAG, "构建病毒检测清单失败", e);
        }
        return out;
    }

    
    private void requestVirusAppListRebuild() {
        if (virusAppBuilding) return;
        virusAppBuilding = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    java.util.List<String[]> built = buildVirusScanAppList();
                    virusAppCache = built;
                    virusAppCacheTick = 0;
                    Log.d(TAG, "病毒检测应用清单已后台重建: " + built.size() + " 个");
                } catch (Throwable tr) {
                    Log.e(TAG, "后台重建病毒检测清单失败", tr);
                } finally {
                    virusAppBuilding = false;
                }
            }
        }, "VirusAppList-Build").start();
    }

    
    
    
    private void startVirusUninstall(final List<String> pkgs, final boolean certain) {
        if (virusUninstallRunning) return;
        if (pkgs == null || pkgs.isEmpty()) return;
        virusUninstallRunning = true;

        final List<String> targets = new ArrayList<>();
        for (String p : pkgs) {
            if (p == null || p.isEmpty()) continue;
            if (isProtectedFinalPkg(p)) continue;   
            if (VirusAutoScanner.isWhitelisted(this, p)) {
                virusAutoPending.remove(p);
                virusHandledPkgs.remove(p);
                continue;                            
            }
            virusHandledPkgs.add(p);                
            targets.add(p);
        }
        if (targets.isEmpty()) {
            virusUninstallRunning = false;
            return;
        }

        
        h.post(new Runnable() {
            @Override
            public void run() {
                removeVirusOverlayIfAny();
            }
        });

        final boolean shizukuOk =
                StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission();

        if (shizukuOk) {
            
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        StringBuilder sb = new StringBuilder();
                        int cnt = 0;
                        for (String p : targets) {
                            if (cnt > 0) sb.append("; ");
                            sb.append("pm uninstall ").append(p);
                            cnt++;
                            if (cnt >= 10) {
                                runFinalCommand(sb.toString());
                                sb.setLength(0);
                                cnt = 0;
                            }
                        }
                        if (cnt > 0) runFinalCommand(sb.toString());
                        Log.w(TAG, "病毒库：Shizuku 批量卸载完成 " + targets.size() + " 个应用");
                    } catch (Exception e) {
                        Log.e(TAG, "病毒库 Shizuku 卸载异常", e);
                    }
                    finishVirusUninstall(targets);
                }
            }).start();
        } else {
            
            Log.w(TAG, "病毒库：Shizuku 未连接，先弹窗确认再系统卸载 " + targets.size() + " 个应用");
            h.post(new Runnable() {
                @Override
                public void run() {
                    showVirusNoShizukuConfirm(targets);
                }
            });
        }
    }

    
    private List<String> filterVirusAllowedTargets(List<String> pkgs) {
        List<String> out = new ArrayList<>();
        if (pkgs == null) return out;
        for (String p : pkgs) {
            if (p == null || p.isEmpty()) continue;
            if (VirusAutoScanner.isWhitelisted(this, p)) {
                virusAutoPending.remove(p);
                virusHandledPkgs.remove(p);
                continue;
            }
            out.add(p);
        }
        return out;
    }

    
    
    private void showVirusNoShizukuConfirm(final List<String> targets) {
        List<String> allowed = filterVirusAllowedTargets(targets);
        if (allowed.isEmpty()) {
            virusUninstallRunning = false;
            return;
        }
        if (allowed.size() != targets.size()) {
            showVirusNoShizukuConfirm(allowed);
            return;
        }
        
        if (!canDrawOverlays() && AdSkipService.accessibilityOverlayType() == -1) {
            showVirusNoShizukuFallback(targets);
            return;
        }
        try {
            final WindowManager wm = AdSkipService.getOverlayWindowManager(this);
            if (wm == null) { virusUninstallRunning = false; return; }
            removeVirusOverlayIfAny();

            final LinearLayout card = buildVirusCard();

            TextView icon = new TextView(this);
            icon.setText("\uD83D\uDEE1\uFE0F");
            icon.setTextSize(42);
            icon.setGravity(Gravity.CENTER);
            card.addView(icon);

            TextView title = new TextView(this);
            title.setText("未连接 Shizuku");
            title.setTextColor(0xFFFFCC00);
            title.setTextSize(20);
            title.setGravity(Gravity.CENTER);
            card.addView(title);

            TextView sub = new TextView(this);
            sub.setText("检测到 " + targets.size() + " 个病毒应用。\n"
                    + "未连接 Shizuku 时无法静默卸载，\n"
                    + "需要你在系统卸载框中逐个点击「确定」。\n\n是否继续卸载？");
            sub.setTextColor(0xFFFFDDDD);
            sub.setTextSize(14);
            sub.setLineSpacing(dp(4), 1f);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(10), 0, dp(10));
            card.addView(sub);

            ScrollView sv = new ScrollView(this);
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            for (String p : targets) {
                TextView item = new TextView(this);
                item.setText("• " + appLabelOf(p) + "\n    " + p);
                item.setTextColor(0xFFFFDDDD);
                item.setTextSize(13);
                item.setPadding(0, dp(4), 0, dp(4));
                list.addView(item);
            }
            sv.addView(list);
            int screenH = getResources().getDisplayMetrics().heightPixels;
            int listH = Math.min((int) (screenH * 0.32f), dp(30) + targets.size() * dp(46));
            if (listH < dp(60)) listH = dp(60);
            sv.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, listH));
            card.addView(sv);

            final Button btnGo = new Button(this);
            btnGo.setText("继续卸载");
            btnGo.setTextColor(Color.WHITE);
            btnGo.setTextSize(17);
            btnGo.setBackgroundColor(0xFFD32F2F);
            LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp1.topMargin = dp(14);
            btnGo.setLayoutParams(bp1);
            card.addView(btnGo);

            final Button btnLater = new Button(this);
            btnLater.setText("稍后处理");
            btnLater.setTextColor(0xFFDDDDDD);
            btnLater.setTextSize(15);
            btnLater.setBackgroundColor(0xFF555555);
            LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp2.topMargin = dp(8);
            btnLater.setLayoutParams(bp2);
            card.addView(btnLater);

            
            final Runnable[] timeout = new Runnable[1];

            btnGo.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (timeout[0] != null) h.removeCallbacks(timeout[0]);
                    removeVirusOverlayIfAny();
                    List<String> stillAllowed = filterVirusAllowedTargets(targets);
                    if (stillAllowed.isEmpty()) {
                        virusUninstallRunning = false;
                        return;
                    }
                    runSystemUninstall(stillAllowed);
                }
            });
            btnLater.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (timeout[0] != null) h.removeCallbacks(timeout[0]);
                    removeVirusOverlayIfAny();
                    
                    virusUninstallRunning = false;
                    Log.w(TAG, "病毒库：用户在「未连接 Shizuku」弹窗中选择稍后处理");
                }
            });

            virusPopupPkgs.clear();
            virusPopupPkgs.addAll(targets);
            addVirusOverlay(wm, card);

            timeout[0] = new Runnable() {
                @Override
                public void run() {
                    if (!virusPopupShowing || virusOverlayView != card) return;
                    Log.w(TAG, "病毒库：未连接 Shizuku 弹窗超时未响应，按稍后处理");
                    removeVirusOverlayIfAny();
                    virusUninstallRunning = false;
                }
            };
            h.postDelayed(timeout[0], 120000);
            Log.i(TAG, "病毒库：已弹出「未连接 Shizuku」确认弹窗，共 " + targets.size() + " 个应用");
        } catch (SecurityException e) {
            
            Log.w(TAG, "病毒库：无悬浮窗权限，转 Activity 询问", e);
            showVirusNoShizukuFallback(targets);
        } catch (Exception e) {
            Log.e(TAG, "showVirusNoShizukuConfirm 失败，转 Activity 询问", e);
            showVirusNoShizukuFallback(targets);
        }
    }

    
    private void showVirusNoShizukuFallback(final List<String> targets) {
        List<String> allowed = filterVirusAllowedTargets(targets);
        if (allowed.isEmpty()) {
            virusUninstallRunning = false;
            return;
        }
        if (allowed.size() != targets.size()) {
            showVirusNoShizukuFallback(allowed);
            return;
        }
        try {
            virusUninstallRunning = false;
            List<String[]> list = new ArrayList<>();
            for (String p : targets) {
                if (p == null || p.isEmpty()) continue;
                list.add(new String[]{p, appLabelOf(p),
                        "未连接内置特权，需要系统卸载确认"});
            }
            if (!list.isEmpty()) showVirusAskFallback(list);
        } catch (Throwable tr) {
            Log.e(TAG, "病毒库无 Shizuku Activity 兜底失败，退回系统卸载", tr);
            runSystemUninstall(targets);
        }
    }

    
    private void runSystemUninstall(final List<String> targets) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < targets.size(); i++) {
                    final String p = targets.get(i);
                    if (p == null || p.isEmpty() || VirusAutoScanner.isWhitelisted(ProtectService.this, p)) {
                        if (p != null) {
                            virusAutoPending.remove(p);
                            virusHandledPkgs.remove(p);
                        }
                        continue;
                    }
                    h.post(new Runnable() {
                        @Override
                        public void run() {
                            try {
                                Intent del = new Intent(Intent.ACTION_DELETE,
                                        Uri.parse("package:" + p));
                                del.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                                        | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                                        | 0x00000004);
                                startActivity(del);
                                Log.i(TAG, "病毒库：已发起系统卸载 " + p);
                            } catch (Exception e) {
                                Log.e(TAG, "病毒库系统卸载失败: " + p, e);
                            }
                        }
                    });
                    if (i < targets.size() - 1) {
                        try { Thread.sleep(3500); } catch (InterruptedException e) { break; }
                    }
                }
                finishVirusUninstall(targets);
            }
        }).start();
    }

    
    private String appLabelOf(String pkg) {
        try {
            PackageManager pm = getPackageManager();
            CharSequence cs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
            return cs == null ? pkg : cs.toString();
        } catch (Exception e) {
            return pkg;
        }
    }

    
    private void finishVirusUninstall(final List<String> targets) {
        try { Thread.sleep(2500); } catch (InterruptedException ignored) {}
        final List<String> effective = filterVirusAllowedTargets(targets);
        if (effective.isEmpty()) {
            h.post(() -> virusUninstallRunning = false);
            return;
        }
        for (String p : effective) {
            if (isAppInstalled(p)) {
                virusHandledPkgs.remove(p);   
                Log.w(TAG, "病毒库：应用仍未卸载，稍后继续尝试: " + p);
            }
        }
        virusAppCache = null;
        final List<String> ok = new ArrayList<>();
        final List<String> failed = new ArrayList<>();
        for (String p : effective) {
            if (isAppInstalled(p)) failed.add(p); else ok.add(p);
        }
        h.post(new Runnable() {
            @Override
            public void run() {
                
                virusUninstallRunning = false;
                showVirusDoneOverlay(ok, failed);
            }
        });
    }

    
    private void showVirusDoneOverlay(final List<String> ok, final List<String> failed) {
        List<String> okAllowed = filterVirusAllowedTargets(ok);
        List<String> failedAllowed = filterVirusAllowedTargets(failed);
        if (okAllowed.isEmpty() && failedAllowed.isEmpty()) return;
        if (okAllowed.size() != (ok == null ? 0 : ok.size())
                || failedAllowed.size() != (failed == null ? 0 : failed.size())) {
            showVirusDoneOverlay(okAllowed, failedAllowed);
            return;
        }
        
        if (!canDrawOverlays() && AdSkipService.accessibilityOverlayType() == -1) {
            showVirusDoneFallback(ok, failed);
            return;
        }
        try {
            final WindowManager wm = AdSkipService.getOverlayWindowManager(this);
            if (wm == null) return;
            removeVirusOverlayIfAny();

            final LinearLayout card = buildVirusCard();

            TextView icon = new TextView(this);
            icon.setText("\uD83D\uDEE1");
            icon.setTextSize(44);
            icon.setGravity(Gravity.CENTER);
            card.addView(icon);

            TextView title = new TextView(this);
            title.setText("我们发现了威胁病毒，已强制卸载成功");
            title.setTextColor(Color.WHITE);
            title.setTextSize(19);
            title.setGravity(Gravity.CENTER);
            title.setPadding(0, dp(8), 0, dp(10));
            card.addView(title);

            if (!ok.isEmpty()) {
                TextView tv = new TextView(this);
                tv.setText("已卸载：" + joinPkgList(ok, 6));
                tv.setTextColor(0xFF7CFF8A);
                tv.setTextSize(13);
                tv.setGravity(Gravity.CENTER);
                card.addView(tv);
            }
            if (!failed.isEmpty()) {
                TextView tv2 = new TextView(this);
                tv2.setText("未能卸载（可手动处理）：" + joinPkgList(failed, 6));
                tv2.setTextColor(0xFFFF9500);
                tv2.setTextSize(13);
                tv2.setGravity(Gravity.CENTER);
                tv2.setPadding(0, dp(6), 0, 0);
                card.addView(tv2);
            }

            final Button okBtn = new Button(this);
            okBtn.setText("好的");
            okBtn.setTextColor(Color.WHITE);
            okBtn.setTextSize(17);
            okBtn.setBackgroundColor(0xFFD32F2F);
            LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp.topMargin = dp(16);
            okBtn.setLayoutParams(bp);
            okBtn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                    removeVirusOverlayIfAny();
                }
            });
            card.addView(okBtn);

            virusPopupPkgs.clear();
            virusPopupPkgs.addAll(ok);
            virusPopupPkgs.addAll(failed);
            addVirusOverlay(wm, card);
            Log.i(TAG, "病毒库：已弹出卸载完成告知弹窗");
        } catch (SecurityException e) {
            Log.w(TAG, "病毒库弹窗权限不足(SYSTEM_ALERT_WINDOW)，转 Activity 告知", e);
            showVirusDoneFallback(ok, failed);
        } catch (Exception e) {
            Log.e(TAG, "showVirusDoneOverlay 失败，转 Activity 告知", e);
            showVirusDoneFallback(ok, failed);
        }
    }

    



    private void showVirusDoneFallback(final List<String> ok, final List<String> failed) {
        List<String> okAllowed = filterVirusAllowedTargets(ok);
        List<String> failedAllowed = filterVirusAllowedTargets(failed);
        if (okAllowed.isEmpty() && failedAllowed.isEmpty()) return;
        if (okAllowed.size() != (ok == null ? 0 : ok.size())
                || failedAllowed.size() != (failed == null ? 0 : failed.size())) {
            showVirusDoneFallback(okAllowed, failedAllowed);
            return;
        }
        try {
            String pkg = "";
            if (ok != null && !ok.isEmpty()) pkg = ok.get(0);
            else if (failed != null && !failed.isEmpty()) pkg = failed.get(0);
            String label = (pkg == null || pkg.isEmpty()) ? "威胁应用" : pkg;
            String summary = "已卸载 " + (ok == null ? 0 : ok.size()) + " 个危险应用";
            if (failed != null && !failed.isEmpty()) {
                summary += "；" + failed.size() + " 个未能卸载，请手动处理：" + joinPkgList(failed, 4);
            }
            Log.w(TAG, "病毒库：悬浮窗不可用，改用通知提示（不再拉独立弹窗）");
            VirusAutoScanner.showNotificationOnly(this, "危险应用已卸载", summary);
        } catch (Throwable tr) {
            Log.e(TAG, "病毒库 Activity 完成告知兜底失败", tr);
        }
    }

    
    private void showVirusCertainConfirm(final List<String> certain) {
        showVirusCertainConfirm(certain, false, 0);
    }

    private void showVirusCertainConfirm(final List<String> certain,
                                         final boolean autoUninstall,
                                         final int autoSeconds) {
        List<String> allowed = new ArrayList<>();
        for (String p : certain) {
            if (p != null && VirusAutoScanner.isWhitelisted(this, p)) {
                virusAutoPending.remove(p);
                virusHandledPkgs.remove(p);
            } else if (p != null) {
                allowed.add(p);
            }
        }
        if (allowed.isEmpty()) return;
        if (allowed.size() != certain.size()) {
            showVirusCertainConfirm(allowed, autoUninstall, autoSeconds);
            return;
        }
        if (virusPopupShowing || virusUninstallRunning) {
            
            for (String p : certain) virusAutoPending.remove(p);
            return;
        }
        
        if (!canDrawOverlays() && AdSkipService.accessibilityOverlayType() == -1) {
            Log.w(TAG, "病毒库：无悬浮窗权限，询问模式改为通知/兜底询问，不自动卸载");
            java.util.List<String[]> ask = new ArrayList<>();
            for (String p : certain) ask.add(new String[]{appLabelOf(p), p, "100% 病毒"});
            for (String p : certain) virusAutoPending.remove(p);
            showVirusAskFallback(ask);
            return;
        }
        try {
            final WindowManager wm = AdSkipService.getOverlayWindowManager(this);
            if (wm == null) {
                java.util.List<String[]> ask = new ArrayList<>();
                for (String p : certain) ask.add(new String[]{appLabelOf(p), p, "100% 病毒"});
                for (String p : certain) virusAutoPending.remove(p);
                showVirusAskFallback(ask);
                return;
            }
            removeVirusOverlayIfAny();

            final LinearLayout card = buildVirusCard();

            TextView icon = new TextView(this);
            icon.setText("\u26A0\uFE0F");
            icon.setTextSize(42);
            icon.setGravity(Gravity.CENTER);
            card.addView(icon);

            TextView title = new TextView(this);
            title.setText("发现威胁应用");
            title.setTextColor(0xFFFF6B6B);
            title.setTextSize(20);
            title.setGravity(Gravity.CENTER);
            card.addView(title);

            TextView sub = new TextView(this);
            sub.setText("以下应用存在威胁，是否立即卸载？\n必须由你确认后才会卸载");
            sub.setTextColor(0xFFFFCC00);
            sub.setTextSize(14);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(8), 0, dp(8));
            card.addView(sub);

            ScrollView sv = new ScrollView(this);
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            for (String p : certain) {
                TextView item = new TextView(this);
                item.setText("• " + appLabelOf(p) + "\n    " + p);
                item.setTextColor(0xFFFFDDDD);
                item.setTextSize(13);
                item.setPadding(0, dp(4), 0, dp(4));
                list.addView(item);
            }
            sv.addView(list);
            int screenH = getResources().getDisplayMetrics().heightPixels;
            int listH = Math.min((int) (screenH * 0.30f), dp(30) + certain.size() * dp(46));
            if (listH < dp(60)) listH = dp(60);
            sv.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, listH));
            card.addView(sv);

            final Button btnUninstall = new Button(this);
            btnUninstall.setText("立即卸载");
            btnUninstall.setTextColor(Color.WHITE);
            btnUninstall.setTextSize(17);
            btnUninstall.setBackgroundColor(0xFFD32F2F);
            LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp1.topMargin = dp(14);
            btnUninstall.setLayoutParams(bp1);
            card.addView(btnUninstall);

            final Button btnCancel = new Button(this);
            btnCancel.setText("取消");
            btnCancel.setTextColor(0xFFDDDDDD);
            btnCancel.setTextSize(15);
            btnCancel.setBackgroundColor(0xFF555555);
            LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp2.topMargin = dp(8);
            btnCancel.setLayoutParams(bp2);
            card.addView(btnCancel);

            final TextView autoCdTv = new TextView(this);
            autoCdTv.setTextColor(0xFFFFCC00);
            autoCdTv.setTextSize(16);
            autoCdTv.setGravity(Gravity.CENTER);
            autoCdTv.setPadding(0, dp(8), 0, 0);
            if (autoUninstall) {
                autoCdTv.setText(autoSeconds + " 秒后自动卸载");
                card.addView(autoCdTv);
            }

            final boolean[] decided = {false};

            btnUninstall.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (decided[0]) return;
                    decided[0] = true;
                    removeVirusOverlayIfAny();
                    
                    for (String p : certain) virusAutoPending.remove(p);
                    startVirusUninstall(certain, true);
                }
            });
            btnCancel.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (decided[0]) return;
                    decided[0] = true;
                    for (String p : certain) {
                        virusHandledPkgs.add(p);
                        virusAutoPending.remove(p);
                    }
                    removeVirusOverlayIfAny();
                    Log.w(TAG, "病毒库：用户选择取消卸载");
                }
            });

            virusPopupPkgs.clear();
            virusPopupPkgs.addAll(certain);
            addVirusOverlay(wm, card);

            if (autoUninstall && autoSeconds > 0) {
                final java.util.concurrent.atomic.AtomicInteger cd =
                        new java.util.concurrent.atomic.AtomicInteger(autoSeconds);
                final Runnable[] task = new Runnable[1];
                task[0] = new Runnable() {
                    @Override
                    public void run() {
                        if (decided[0]) return;
                        int n = cd.getAndDecrement();
                        if (n <= 0) {
                            decided[0] = true;
                            removeVirusOverlayIfAny();
                            for (String p : certain) virusAutoPending.remove(p);
                            startVirusUninstall(certain, true);
                            return;
                        }
                        autoCdTv.setText(n + " 秒后自动卸载");
                        h.postDelayed(task[0], 1000L);
                    }
                };
                h.postDelayed(task[0], 1000L);
            }

            Log.i(TAG, "病毒库：已弹出 100% 病毒询问窗（必须用户确认才卸载）");
        } catch (SecurityException e) {
            Log.w(TAG, "病毒库询问弹窗权限不足，改为兜底询问，不自动卸载", e);
            java.util.List<String[]> ask = new ArrayList<>();
            for (String p : certain) ask.add(new String[]{appLabelOf(p), p, "100% 病毒"});
            showVirusAskFallback(ask);
        } catch (Exception e) {
            Log.e(TAG, "showVirusCertainConfirm 失败，改为兜底询问，不自动卸载", e);
            java.util.List<String[]> ask = new ArrayList<>();
            for (String p : certain) ask.add(new String[]{appLabelOf(p), p, "100% 病毒"});
            showVirusAskFallback(ask);
        }
    }

    
    private void showVirusAskOverlay(final java.util.List<String[]> suspect) {
        if (suspect == null || suspect.isEmpty()) return;
        java.util.List<String[]> allowed = new ArrayList<>();
        for (String[] s : suspect) {
            if (s == null || s.length == 0 || s[0] == null) continue;
            if (VirusAutoScanner.isWhitelisted(this, s[0])) {
                virusHandledPkgs.remove(s[0]);
            } else {
                allowed.add(s);
            }
        }
        if (allowed.isEmpty()) return;
        if (allowed.size() != suspect.size()) {
            showVirusAskOverlay(allowed);
            return;
        }
        
        if (!canDrawOverlays() && AdSkipService.accessibilityOverlayType() == -1) {
            showVirusAskFallback(suspect);
            return;
        }
        try {
            final WindowManager wm = AdSkipService.getOverlayWindowManager(this);
            if (wm == null) return;
            if (virusPopupShowing) return;
            removeVirusOverlayIfAny();

            final LinearLayout card = buildVirusCard();

            TextView icon = new TextView(this);
            icon.setText("\u26A0\uFE0F");
            icon.setTextSize(42);
            icon.setGravity(Gravity.CENTER);
            card.addView(icon);

            TextView title = new TextView(this);
            title.setText("发现威胁应用");
            title.setTextColor(0xFFFF6B6B);
            title.setTextSize(20);
            title.setGravity(Gravity.CENTER);
            card.addView(title);

            TextView sub = new TextView(this);
            sub.setText("以下应用存在威胁，是否卸载？");
            sub.setTextColor(0xFFFFCC00);
            sub.setTextSize(14);
            sub.setGravity(Gravity.CENTER);
            sub.setPadding(0, dp(8), 0, dp(8));
            card.addView(sub);

            ScrollView sv = new ScrollView(this);
            LinearLayout list = new LinearLayout(this);
            list.setOrientation(LinearLayout.VERTICAL);
            for (String[] s : suspect) {
                TextView item = new TextView(this);
                
                item.setText("• " + (s[1] == null || s[1].isEmpty() ? s[0] : s[1])
                        + "\n    " + s[0]);
                item.setTextColor(0xFFFFDDDD);
                item.setTextSize(13);
                item.setPadding(0, dp(4), 0, dp(4));
                list.addView(item);
            }
            sv.addView(list);
            
            int screenH = getResources().getDisplayMetrics().heightPixels;
            int listH = Math.min((int) (screenH * 0.40f), dp(30) + suspect.size() * dp(46));
            if (listH < dp(70)) listH = dp(70);
            sv.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, listH));
            card.addView(sv);

            final Button btnUninstall = new Button(this);
            btnUninstall.setText("卸载");
            btnUninstall.setTextColor(Color.WHITE);
            btnUninstall.setTextSize(17);
            btnUninstall.setBackgroundColor(0xFFD32F2F);
            LinearLayout.LayoutParams bp1 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp1.topMargin = dp(14);
            btnUninstall.setLayoutParams(bp1);
            card.addView(btnUninstall);

            final Button btnSkip = new Button(this);
            btnSkip.setText("不卸载");
            btnSkip.setTextColor(0xFFDDDDDD);
            btnSkip.setTextSize(15);
            btnSkip.setBackgroundColor(0xFF555555);
            LinearLayout.LayoutParams bp2 = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT);
            bp2.topMargin = dp(8);
            btnSkip.setLayoutParams(bp2);
            card.addView(btnSkip);

            
            final Runnable[] timeout = new Runnable[1];

            btnUninstall.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (timeout[0] != null) h.removeCallbacks(timeout[0]);
                    final List<String> pkgs = new ArrayList<>();
                    for (String[] s : suspect) pkgs.add(s[0]);
                    removeVirusOverlayIfAny();
                    
                    startVirusUninstall(pkgs, false);
                }
            });
            btnSkip.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (timeout[0] != null) h.removeCallbacks(timeout[0]);
                    for (String[] s : suspect) virusHandledPkgs.add(s[0]);  
                    lastShakeRescueTime = SystemClock.elapsedRealtime();
                    removeVirusOverlayIfAny();
                }
            });

            virusPopupPkgs.clear();
            for (String[] s : suspect) if (s != null && s.length > 0 && s[0] != null) virusPopupPkgs.add(s[0]);
            addVirusOverlay(wm, card);

            timeout[0] = new Runnable() {
                @Override
                public void run() {
                    if (!virusPopupShowing || virusOverlayView != card) return;
                    Log.w(TAG, "病毒库：可疑应用询问超时未响应，按不卸载处理");
                    for (String[] s : suspect) virusHandledPkgs.add(s[0]);
                    removeVirusOverlayIfAny();
                }
            };
            h.postDelayed(timeout[0], 120000);
            Log.i(TAG, "病毒库：已弹出可疑应用询问弹窗，共 " + suspect.size() + " 个");
        } catch (SecurityException e) {
            Log.w(TAG, "病毒库弹窗权限不足(SYSTEM_ALERT_WINDOW)，转 Activity 兜底", e);
            showVirusAskFallback(suspect);
        } catch (Exception e) {
            Log.e(TAG, "showVirusAskOverlay 失败，转 Activity 兜底", e);
            showVirusAskFallback(suspect);
        }
    }

    




    private void showVirusAskFallback(final java.util.List<String[]> suspect) {
        if (suspect == null || suspect.isEmpty()) return;
        java.util.List<String[]> allowed = new ArrayList<>();
        for (String[] s : suspect) {
            if (s == null || s.length == 0 || s[0] == null) continue;
            if (VirusAutoScanner.isWhitelisted(this, s[0])) {
                virusHandledPkgs.remove(s[0]);
            } else {
                allowed.add(s);
            }
        }
        if (allowed.isEmpty()) return;
        if (allowed.size() != suspect.size()) {
            showVirusAskFallback(allowed);
            return;
        }
        try {
            for (String[] s : suspect) {
                if (s != null && s.length > 0 && s[0] != null) {
                    virusHandledPkgs.add(s[0]);
                }
            }
            String[] first = suspect.get(0);
            String label = (first[1] == null || first[1].isEmpty()) ? first[0] : first[1];
            
            String reason = "检测到 " + suspect.size() + " 个危险应用：" + label;
            Log.w(TAG, "病毒库：悬浮窗不可用，改用通知提示（不再拉独立弹窗）");
            VirusAutoScanner.showNotificationOnly(this, "检测到危险应用", reason);
        } catch (Throwable tr) {
            Log.e(TAG, "病毒库 Activity 询问兜底失败", tr);
        }
    }

    
    private LinearLayout buildVirusCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(22), dp(20), dp(22), dp(18));
        android.graphics.drawable.GradientDrawable bg =
                new android.graphics.drawable.GradientDrawable();
        bg.setColor(0xFF15182B);
        bg.setCornerRadius(dp(18));
        bg.setStroke(dp(2), 0xFFD32F2F);
        card.setBackground(bg);
        return card;
    }

    
    private void addVirusOverlay(final WindowManager wm, final LinearLayout card) {
        int type;
        int a11yType = AdSkipService.accessibilityOverlayType();
        if (a11yType != -1) {
            type = a11yType;
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            type = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        } else {
            type = WindowManager.LayoutParams.TYPE_SYSTEM_ERROR;
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                (int) (getResources().getDisplayMetrics().widthPixels * 0.86),
                WindowManager.LayoutParams.WRAP_CONTENT,
                type,
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
                        | WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.CENTER;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lp.layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        }
        wm.addView(card, lp);
        virusOverlayWm = wm;
        virusOverlayView = card;
        virusPopupShowing = true;
    }

    
    private void removeVirusOverlayIfAny() {
        virusPopupShowing = false;
        virusPopupPkgs.clear();
        try {
            if (virusOverlayWm != null && virusOverlayView != null) {
                virusOverlayWm.removeView(virusOverlayView);
            }
        } catch (Exception ignored) {}
        virusOverlayView = null;
        virusOverlayWm = null;
    }

    
    private void dismissWhitelistedVirusPopupIfNeeded() {
        if (!virusPopupShowing || virusPopupPkgs.isEmpty()) return;
        final List<String> shown = new ArrayList<>(virusPopupPkgs);
        boolean hit = false;
        for (String p : shown) {
            if (VirusAutoScanner.isWhitelisted(this, p)) { hit = true; break; }
        }
        if (!hit) return;
        h.post(new Runnable() {
            @Override
            public void run() {
                if (!virusPopupShowing) return;
                for (String p : shown) {
                    if (VirusAutoScanner.isWhitelisted(ProtectService.this, p)) {
                        virusAutoPending.remove(p);
                        virusHandledPkgs.remove(p);
                    }
                }
                removeVirusOverlayIfAny();
                virusUninstallRunning = false;
                Log.i(TAG, "病毒库弹窗内应用已加入白名单，撤销弹窗并停止卸载流程");
            }
        });
    }

    
    private String joinPkgList(java.util.List<String> list, int limit) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(list.size(), limit);
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append("、");
            sb.append(list.get(i));
        }
        if (list.size() > limit) sb.append(" 等 ").append(list.size()).append(" 个");
        return sb.toString();
    }

    
    
    
    private java.util.List<String[]> getFinalThirdPartyApps() {
        java.util.List<String[]> highRiskList = new ArrayList<>();
        java.util.List<String[]> normalList = new ArrayList<>();
        PackageManager pm = getPackageManager();

        
        java.util.Set<String> accessibilityPkgs = new java.util.HashSet<>();
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (enabled != null) {
                for (String s : enabled.split(":")) {
                    if (s.contains("/")) accessibilityPkgs.add(s.substring(0, s.indexOf('/')));
                }
            }
        } catch (Exception ignored) {}

        
        java.util.Set<String> notifListenerPkgs = new java.util.HashSet<>();
        try {
            String enabled = Settings.Secure.getString(getContentResolver(),
                    "enabled_notification_listeners");
            if (enabled != null) {
                for (String s : enabled.split(":")) {
                    if (s.contains("/")) notifListenerPkgs.add(s.substring(0, s.indexOf('/')));
                }
            }
        } catch (Exception ignored) {}

        AppOpsManager appOps = (AppOpsManager) getSystemService(APP_OPS_SERVICE);

        
        java.util.List<String> pkgNames = getThirdPartyPackageNamesFromShell();

        
        if (pkgNames.isEmpty()) {
            try {
                java.util.List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
                if (apps != null) {
                    for (ApplicationInfo ai : apps) {
                        if ((ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) continue;
                        pkgNames.add(ai.packageName);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "getInstalledApplications 兜底失败", e);
            }
        }

        for (String pkg : pkgNames) {
            try {
                if (isProtectedFinalPkg(pkg)) continue; 
                if (pkg.startsWith("com.android.") || pkg.startsWith("com.google.")) continue;

                
                ApplicationInfo ai = null;
                String label = pkg;
                String[] perms = null;
                try {
                    ai = pm.getApplicationInfo(pkg, 0);
                    if (ai != null) label = ai.loadLabel(pm).toString();
                } catch (Exception ignored) {}
                try {
                    perms = pm.getPackageInfo(pkg, PackageManager.GET_PERMISSIONS).requestedPermissions;
                } catch (Exception ignored) {}

                boolean highRisk = isFinalHighRiskApp(pkg, ai, perms, accessibilityPkgs,
                        notifListenerPkgs, appOps);
                if (highRisk) {
                    highRiskList.add(new String[]{label, pkg, "1"});
                } else {
                    normalList.add(new String[]{label, pkg, "0"});
                }
            } catch (Exception ignored) {}
        }

        
        java.util.List<String[]> all = new ArrayList<>(highRiskList);
        all.addAll(normalList);
        return all;
    }

    
    
    
    private java.util.List<String> getThirdPartyPackageNamesFromShell() {
        
        return new ArrayList<>(ThirdPartyAppScanner.scan(this).packages);
    }

    
    private boolean isFinalHighRiskApp(String pkg, ApplicationInfo app, String[] perms,
                                       java.util.Set<String> accessibilityPkgs,
                                       java.util.Set<String> notifListenerPkgs,
                                       AppOpsManager appOps) {
        try {
            
            if (accessibilityPkgs.contains(pkg)) return true;
            
            if (notifListenerPkgs.contains(pkg)) return true;
            
            if (appOps != null && app != null) {
                try {
                    int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                            app.uid, pkg);
                    if (mode == AppOpsManager.MODE_ALLOWED) return true;
                } catch (Exception ignored) {}
            }
            
            if (perms != null) {
                for (String p : perms) {
                    if (p == null) continue;
                    if (p.equals("android.permission.SYSTEM_ALERT_WINDOW")
                            || p.equals("android.permission.BIND_ACCESSIBILITY_SERVICE")
                            || p.equals("android.permission.BIND_NOTIFICATION_LISTENER_SERVICE")
                            || p.equals("android.permission.BIND_DEVICE_ADMIN")
                            || p.equals("android.permission.RECEIVE_BOOT_COMPLETED")) {
                        return true;
                    }
                }
            }
        } catch (Exception e) {
            Log.e(TAG, "isFinalHighRiskApp 失败: " + pkg, e);
        }
        return false;
    }

    
    private java.util.List<String> detectFinalHighRiskApps() {
        java.util.List<String> risky = new ArrayList<>();
        try {
            PackageManager pm = getPackageManager();

            
            java.util.Set<String> accessibilityPkgs = new java.util.HashSet<>();
            try {
                String enabled = Settings.Secure.getString(getContentResolver(),
                        Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                if (enabled != null) {
                    for (String s : enabled.split(":")) {
                        if (s.contains("/")) accessibilityPkgs.add(s.substring(0, s.indexOf('/')));
                    }
                }
            } catch (Exception ignored) {}

            
            java.util.Set<String> notifListenerPkgs = new java.util.HashSet<>();
            try {
                String enabled = Settings.Secure.getString(getContentResolver(),
                        "enabled_notification_listeners");
                if (enabled != null) {
                    for (String s : enabled.split(":")) {
                        if (s.contains("/")) notifListenerPkgs.add(s.substring(0, s.indexOf('/')));
                    }
                }
            } catch (Exception ignored) {}

            
            java.util.List<String> pkgNames = getThirdPartyPackageNamesFromShell();
            if (pkgNames.isEmpty()) {
                try {
                    java.util.List<ApplicationInfo> apps = pm.getInstalledApplications(PackageManager.GET_META_DATA);
                    if (apps != null) {
                        for (ApplicationInfo ai : apps) {
                            if ((ai.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) continue;
                            pkgNames.add(ai.packageName);
                        }
                    }
                } catch (Exception e) {
                    Log.e(TAG, "detectFinalHighRiskApps getInstalledApplications 兜底失败", e);
                }
            }

            
            java.util.Map<String, String[]> permsMap = new java.util.HashMap<>();
            try {
                java.util.List<PackageInfo> pkgs = pm.getInstalledPackages(PackageManager.GET_PERMISSIONS);
                if (pkgs != null) {
                    for (PackageInfo pi : pkgs) {
                        permsMap.put(pi.packageName, pi.requestedPermissions);
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "detectFinalHighRiskApps getInstalledPackages 失败", e);
            }

            
            AppOpsManager appOps = (AppOpsManager) getSystemService(APP_OPS_SERVICE);
            java.util.Set<String> overlayPkgs = new java.util.HashSet<>();
            if (appOps != null) {
                for (String pkg : pkgNames) {
                    try {
                        ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                        int mode = appOps.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                                ai.uid, pkg);
                        if (mode == AppOpsManager.MODE_ALLOWED) overlayPkgs.add(pkg);
                    } catch (Exception ignored) {}
                }
            }

            for (String pkg : pkgNames) {
                try {
                    
                    if (isProtectedFinalPkg(pkg)) continue; 
                    if (pkg.startsWith("com.android.") || pkg.startsWith("com.google.")) continue;

                    boolean hasDanger = accessibilityPkgs.contains(pkg)
                            || notifListenerPkgs.contains(pkg)
                            || overlayPkgs.contains(pkg);

                    
                    if (!hasDanger) {
                        String[] reqPerms = permsMap.get(pkg);
                        if (reqPerms != null) {
                            for (String perm : reqPerms) {
                                if (perm == null) continue;
                                if (perm.contains("BIND_DEVICE_ADMIN")
                                        || perm.contains("SYSTEM_ALERT_WINDOW")
                                        || perm.contains("BIND_ACCESSIBILITY_SERVICE")
                                        || perm.contains("BIND_NOTIFICATION_LISTENER_SERVICE")) {
                                    hasDanger = true;
                                    break;
                                }
                            }
                        }
                    }
                    if (hasDanger) risky.add(pkg);
                } catch (Exception ignored) {}
            }
        } catch (Exception e) {
            Log.e(TAG, "detectFinalHighRiskApps 失败", e);
        }
        return risky;
    }

    
    private void executeUninstallOverlay(final String pkg, final LinearLayout root,
                                          final WindowManager wm, final TextView countdownTv,
                                          final Button btnMain, final Button btnClose) {
        
        if (isProtectedFinalPkg(pkg)) {
            Log.w(TAG, "受保护应用，禁止卸载: " + pkg);
            h.post(new Runnable() {
                @Override
                public void run() {
                    countdownTv.setText("⚠ 受保护应用，禁止卸载: " + pkg);
                    countdownTv.setTextColor(0xFFFF4444);
                    btnMain.setText("关闭");
                    btnMain.setEnabled(true);
                    btnClose.setVisibility(View.GONE);
                    btnMain.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            lastShakeRescueTime = SystemClock.elapsedRealtime();
                            try { wm.removeView(root); } catch (Exception ignored) {}
                        }
                    });
                }
            });
            return;
        }
        
        
        if (isSys(pkg)) {
            Log.w(TAG, "系统应用，禁止卸载/冻结: " + pkg);
            h.post(new Runnable() {
                @Override
                public void run() {
                    countdownTv.setText("系统应用不做卸载/冻结: " + pkg);
                    countdownTv.setTextColor(0xFF4CAF50);
                    btnMain.setText("关闭");
                    btnMain.setEnabled(true);
                    btnClose.setVisibility(View.GONE);
                    btnMain.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            lastShakeRescueTime = SystemClock.elapsedRealtime();
                            try { wm.removeView(root); } catch (Exception ignored) {}
                        }
                    });
                }
            });
            return;
        }
        btnMain.setEnabled(false);
        btnClose.setEnabled(false);
        countdownTv.setTextColor(0xFFFFCC00);

        new Thread(new Runnable() {
            @Override
            public void run() {
                
                runPreUninstallAdminRevoke(java.util.Collections.singletonList(pkg));
                final String[] result = new String[1];
                if (StellarUtils.isStellarAvailable() && StellarUtils.hasStellarPermission()) {
                    result[0] = StellarUtils.runCommand("pm uninstall --user 0 " + pkg, 15000);
                } else {
                    try {
                        Runtime.getRuntime().exec(new String[]{"sh", "-c",
                                "pm uninstall --user 0 " + pkg}).waitFor();
                        result[0] = "OK(fallback)";
                    } catch (Exception e) {
                        result[0] = "ERROR:" + e.getMessage();
                    }
                }
                Log.w(TAG, "极强/超级拦截 pm uninstall 结果: " + result[0]);

                h.post(new Runnable() {
                    @Override
                    public void run() {
                        boolean stillInstalled = isAppInstalled(pkg);
                        if (!stillInstalled || result[0].contains("Success")) {
                            countdownTv.setText("✅ 已成功卸载");
                            countdownTv.setTextColor(0xFF4CAF50);
                        } else {
                            
                            freezeSuspectApp(pkg);
                            countdownTv.setText("⚠ 卸载失败，已冻结该应用\n后续可在「冻结管理」中进行卸载/恢复");
                            countdownTv.setTextColor(0xFFFFCC00);
                        }
                        btnMain.setText("关闭");
                        btnMain.setEnabled(true);
                        btnMain.setOnClickListener(new View.OnClickListener() {
                            @Override
                            public void onClick(View v) {
                                lastShakeRescueTime = SystemClock.elapsedRealtime();
                                try { wm.removeView(root); } catch (Exception ignored) {}
                            }
                        });
                        btnClose.setVisibility(View.GONE);
                    }
                });
            }
        }).start();
    }

    
    
    private void openAppManagement() {
        try {
            Intent am = new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS);
            am.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(am);
        } catch (Throwable tr) {
            try {
                Intent am = new Intent(Settings.ACTION_SETTINGS);
                am.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(am);
            } catch (Throwable ignored) {}
        }
    }

    private void jumpToAppSettings(final String pkgF, boolean pkgUnknown) {
        int bgFlags = Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                | 0x00000004;

        if (pkgUnknown) {
            
            try {
                Intent s = new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS);
                s.addFlags(bgFlags);
                startActivity(s);
                Log.i(TAG, "未知包名，打开全部应用列表");
            } catch (Exception e) {
                Log.e(TAG, "打开全部应用列表失败", e);
            }
        } else {
            
            boolean opened = false;
            try {
                Intent s = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                s.setData(Uri.parse("package:" + pkgF));
                s.addFlags(bgFlags);
                startActivity(s);
                Log.i(TAG, "已打开应用设置页: " + pkgF);
                opened = true;
            } catch (Exception e) {
                Log.e(TAG, "打开应用设置页失败: " + pkgF, e);
            }
            
            if (!opened) {
                try {
                    Intent s = new Intent(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS);
                    s.addFlags(bgFlags);
                    startActivity(s);
                    Log.i(TAG, "打开全部应用列表(备胎)");
                } catch (Exception e2) {
                    Log.e(TAG, "全部应用列表也失败", e2);
                }
            }

            
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        
                        getPackageManager().getPackageInfo(pkgF, 0);
                        
                        Log.w(TAG, "5秒后应用仍未卸载，调用原生卸载: " + pkgF);
                        Intent uninstall = new Intent(Intent.ACTION_UNINSTALL_PACKAGE);
                        uninstall.setData(Uri.parse("package:" + pkgF));
                        uninstall.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(uninstall);
                    } catch (PackageManager.NameNotFoundException e) {
                        Log.i(TAG, "应用已卸载，无需原生卸载: " + pkgF);
                    } catch (Exception e) {
                        Log.e(TAG, "原生卸载失败: " + pkgF, e);
                        
                        try {
                            Intent del = new Intent(Intent.ACTION_DELETE);
                            del.setData(Uri.parse("package:" + pkgF));
                            del.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            startActivity(del);
                        } catch (Exception e2) {
                            Log.e(TAG, "ACTION_DELETE 也失败", e2);
                        }
                    }
                }
            }, 5000);
        }
    }

    
    
    
    private String execShell(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"sh", "-c", cmd});
            final StringBuilder out = new StringBuilder();
            final StringBuilder err = new StringBuilder();
            Thread t1 = new Thread(() -> {
                try {
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                    String l;
                    while ((l = br.readLine()) != null) out.append(l).append("\n");
                } catch (Exception ignored) {}
            });
            Thread t2 = new Thread(() -> {
                try {
                    BufferedReader br = new BufferedReader(new InputStreamReader(p.getErrorStream()));
                    String l;
                    while ((l = br.readLine()) != null) err.append(l).append("\n");
                } catch (Exception ignored) {}
            });
            t1.start();
            t2.start();
            boolean done;
            try {
                done = p.waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                done = false;
            }
            if (!done) {
                p.destroyForcibly();
                try { t1.join(500); } catch (Exception ignored) {}
                try { t2.join(500); } catch (Exception ignored) {}
                return "ERROR:执行超时(30s): " + cmd;
            }
            try { t1.join(1000); } catch (Exception ignored) {}
            try { t2.join(1000); } catch (Exception ignored) {}
            String o = out.toString().trim();
            String e = err.toString().trim();
            if (!o.isEmpty()) return o;
            if (!e.isEmpty()) return "ERROR:" + e;
            return "OK";
        } catch (Exception e) {
            Log.e(TAG, "execShell 失败: " + cmd, e);
            return "ERROR:" + e.getMessage();
        }
    }

    
    private void warnPopup(String pkg, int warnCount, String warnReason, boolean isVolumeRescue) {
        
        
        if (pkg != null && pkg.equals(getPackageName())) {
            Log.i(TAG, "跳过拦截自身: " + pkg + " reason=" + warnReason);
            FullActionLog.log(this, "BLOCK", "跳过拦截自身 pkg=" + pkg);
            return;
        }
        if (pkg != null && !pkg.isEmpty() && VirusAutoScanner.isWhitelisted(this, pkg)) {
            Log.i(TAG, "白名单应用跳过拦截弹窗: " + pkg + " reason=" + warnReason);
            FullActionLog.log(this, "BLOCK", "白名单应用跳过拦截 pkg=" + pkg);
            return;
        }
        lastWarnPkg = pkg;
        lastWarnTime = System.currentTimeMillis();
        FullActionLog.log(this, "BLOCK", "弹拦截窗 pkg=" + pkg
                + " reason=" + warnReason + " volumeRescue=" + isVolumeRescue);

        
        h.post(() -> Toast.makeText(ProtectService.this, "游龙护盾正在拦截中", Toast.LENGTH_SHORT).show());

        
        SharedPreferences prefs = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        String shieldMode = prefs.getString("shield_mode", "basic");
        final boolean isSuper = "super".equals(shieldMode);
        final boolean isExtreme = "extreme".equals(shieldMode);
        final boolean isFinal = "final".equals(shieldMode);
        final boolean isDaily = "daily".equals(shieldMode) || "daily30".equals(shieldMode);
        final boolean isShizukuMode = isSuper || isExtreme || isFinal || isDaily;

        
        

        
        
        showWarnOverlay(pkg, warnReason, isVolumeRescue, shieldMode);

        
        String time = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
                .format(new Date());
        try {
            org.json.JSONArray arr = new org.json.JSONArray(
                    prefs.getString("block_history", "[]"));
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("description", "拦截: " + pkg);
            o.put("packageName", pkg);
            o.put("time", time);
            o.put("type", warnReason.contains("黑名单") ? "blacklist_block" : "manual_block");
            arr.put(o);
            if (arr.length() > 50) {
                org.json.JSONArray n = new org.json.JSONArray();
                for (int i = arr.length() - 50; i < arr.length(); i++) n.put(arr.get(i));
                arr = n;
            }
            prefs.edit().putString("block_history", arr.toString()).apply();
        } catch (Exception e) {
            Log.e(TAG, "记录拦截历史失败", e);
        }

        
        if (isShizukuMode) {
            Log.i(TAG, "超级/极强拦截模式，覆盖层已处理，跳过ShieldWarnActivity");
            return;
        }

        
        
        
        
        
        if (pkg != null && !pkg.isEmpty() && isSys(pkg)) {
            Log.i(TAG, "系统应用前台：仅显示逃生覆盖层，不卸载/不冻结/不跳转: " + pkg);
            return;
        }

        final String pkgLabel = (pkg == null || pkg.isEmpty()) ? "未知应用" : pkg;

        try {
            Intent wi = new Intent(this, ShieldWarnActivity.class);
            wi.putExtra("suspect_package", pkg);
            wi.putExtra("reason", warnReason);
            wi.putExtra("warn_count", warnCount);
            wi.putExtra("is_volume_rescue", isVolumeRescue);
            
            wi.putExtra("shield_mode", shieldMode);
            
            wi.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                    | 0x00000004);

            PendingIntent fullScreenPi;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                fullScreenPi = PendingIntent.getActivity(this,
                        (int) System.currentTimeMillis() % 100000,
                        wi,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            } else {
                fullScreenPi = PendingIntent.getActivity(this,
                        (int) System.currentTimeMillis() % 100000,
                        wi,
                        PendingIntent.FLAG_UPDATE_CURRENT);
            }

            
            PendingIntent openShieldPi;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                openShieldPi = PendingIntent.getActivity(this,
                        (int) (System.currentTimeMillis() % 100000) + 1,
                        wi,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            } else {
                openShieldPi = PendingIntent.getActivity(this,
                        (int) (System.currentTimeMillis() % 100000) + 1,
                        wi,
                        PendingIntent.FLAG_UPDATE_CURRENT);
            }

            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);

            
            Intent uninstallIntent = new Intent(this, NotifyUninstallReceiver.class);
            uninstallIntent.putExtra("target_pkg", pkg);
            PendingIntent uninstallPi;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                uninstallPi = PendingIntent.getBroadcast(this,
                        (int) (System.currentTimeMillis() % 100000) + 1000,
                        uninstallIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            } else {
                uninstallPi = PendingIntent.getBroadcast(this,
                        (int) (System.currentTimeMillis() % 100000) + 1000,
                        uninstallIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT);
            }

            final boolean isVolumeRescueLocal = isVolumeRescue;

            Notification nf;
            if (isVolumeRescueLocal) {
                
                nf = new NotificationCompat.Builder(this, WARN_CHANNEL_ID)
                        .setContentTitle("⚠️ 紧急救援 — 请尽快卸载")
                        .setContentText("点击「卸载软件」按钮 → 系统卸载 → 自动跳转设置页")
                        .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setCategory(NotificationCompat.CATEGORY_ALARM)
                        .setFullScreenIntent(fullScreenPi, true)
                        .setContentIntent(openShieldPi)
                        .addAction(android.R.drawable.ic_menu_delete, "卸载软件", uninstallPi)
                        .addAction(android.R.drawable.ic_menu_info_details, "打开拦截面板", openShieldPi)
                        .setAutoCancel(false)
                        .setOngoing(true)
                        .build();
            } else {
                nf = new NotificationCompat.Builder(this, WARN_CHANNEL_ID)
                        .setContentTitle("检测到危险应用")
                        .setContentText(pkgLabel + " 是危险应用")
                        .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                        .setPriority(NotificationCompat.PRIORITY_HIGH)
                        .setCategory(NotificationCompat.CATEGORY_ALARM)
                        .setFullScreenIntent(fullScreenPi, true)
                        .setContentIntent(openShieldPi)
                        .addAction(android.R.drawable.ic_menu_delete, "卸载软件", uninstallPi)
                        .addAction(android.R.drawable.ic_menu_info_details, "打开拦截面板", openShieldPi)
                        .setAutoCancel(true)
                        .setOngoing(false)
                        .setTimeoutAfter(15000)
                        .build();
            }

            
            
            
            final int notifId = 2000 + Math.abs((pkg == null ? 0 : pkg.hashCode()) % 1000);
            
            
            boolean shouldNotify = !java.util.Objects.equals(pkg, lastNotifiedPkg);
            if (nm != null && shouldNotify) {
                lastNotifiedPkg = pkg;
                lastNotifiedAt = System.currentTimeMillis();
                nm.notify(notifId, nf);
            }

            
            try {
                startActivity(wi);
                Log.i(TAG, "直接启动ShieldWarnActivity成功: " + pkg);
            } catch (Exception e) {
                Log.w(TAG, "直接启动ShieldWarnActivity失败(预期内，后台限制): " + pkg, e);
            }

            
            h.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        startActivity(wi);
                        Log.i(TAG, "延迟启动ShieldWarnActivity成功: " + pkg);
                    } catch (Exception e) {
                        Log.w(TAG, "延迟启动ShieldWarnActivity失败(预期内，后台限制): " + pkg, e);
                    }
                }
            }, 500);
        } catch (Exception e) {
            Log.e(TAG, "warnPopup ShieldWarnActivity 启动阶段异常", e);
        }
    }

    
    
    private boolean isDailyMode() {
        String mode = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getString("shield_mode", "basic");
        return "daily".equals(mode) || "daily30".equals(mode);
    }

    private boolean isSys(String pkg) {
        if (pkg == null) return true;
        if (pkg.equals(getPackageName())) return true;
        try {
            PackageManager pm = getPackageManager();
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) return true;
            if ((ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) return true;
            if (ai.sourceDir != null && ai.sourceDir.startsWith("/system/")) return true;
        } catch (Exception ignored) { return true; }
        return false;
    }

    private boolean isWhitelisted(String pkg) {
        return pkg != null && whitelistCache.contains(pkg);
    }

    private boolean isAppInstalled(String pkg) {
        try {
            getPackageManager().getPackageInfo(pkg, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    
    private void createChannels() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "游龙安全护盾", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("游龙安全护盾正在后台守护中");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);

            NotificationChannel warnCh = new NotificationChannel(
                    WARN_CHANNEL_ID, "安全警告", NotificationManager.IMPORTANCE_HIGH);
            warnCh.setDescription("黑名单应用拦截弹窗");
            warnCh.setBypassDnd(true);
            nm.createNotificationChannel(warnCh);
        }
    }

    
    
    private Notification buildNotify(String extra) {
        long elapsed = startTime > 0 ? System.currentTimeMillis() - startTime : 0L;
        String duration = formatDuration(elapsed);
        String modeName = currentModeName();
        int blocked = getBlockCount();
        
        boolean protectOn = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getBoolean("protect_on", false);

        String content;
        StringBuilder big = new StringBuilder();
        boolean guardOn = guardTriggerOn();
        String title;
        if (guardOn) {
            title = "游龙安全护盾 · 守护中";
            content = "已开启 " + duration + " · " + modeName;
            big.append("已开启守护：").append(duration)
                    .append("\n拦截模式：").append(modeName)
                    .append("\n拦截次数：").append(blocked).append(" 次");
        } else {
            
            title = "游龙安全正在守护中";
            content = "我们将全力保护您的手机！";
            big.setLength(0);
            big.append(content);
        }
        if (guardOn && extra != null && !extra.isEmpty()) big.append("\n").append(extra);

        PendingIntent pi = null;
        try {
            Intent open = new Intent(this, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            pi = PendingIntent.getActivity(this, 0x5A2, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        } catch (Exception ignored) {}

        NotificationCompat.Builder b = new NotificationCompat.Builder(this, CHANNEL_ID)
                .setContentTitle(title)
                .setContentText(content)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(big.toString()))
                .setSmallIcon(com.youlong.hd.R.mipmap.ic_launcher)
                .setOngoing(true)
                .setOnlyAlertOnce(true)   
                .setShowWhen(false)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);
        if (pi != null) b.setContentIntent(pi);
        return b.build();
    }

    
    private String formatDuration(long ms) {
        if (ms < 0) ms = 0;
        long totalMin = ms / 60000L;
        if (totalMin <= 0) return "不到 1 分钟";
        long days = totalMin / 1440L;
        long hours = (totalMin % 1440L) / 60L;
        long mins = totalMin % 60L;
        if (days > 0) return days + "天" + hours + "小时" + mins + "分钟";
        if (hours > 0) return hours + "小时" + mins + "分钟";
        return mins + "分钟";
    }

    
    private String currentModeName() {
        String m = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                .getString("shield_mode", "basic");
        if ("super".equals(m)) return "超级拦截";
        if ("extreme".equals(m)) return "极强拦截";
        if ("final".equals(m)) return "终结模式";
        if ("daily30".equals(m)) return "日常模式3.0";
        if ("daily".equals(m)) return "Super Shield 模式";
        return "基础拦截";
    }

    
    private int getBlockCount() {
        try {
            String raw = getSharedPreferences("shield_prefs", MODE_PRIVATE)
                    .getString("block_history", "[]");
            return new org.json.JSONArray(raw).length();
        } catch (Exception e) {
            return 0;
        }
    }

    








    private void syncNotificationState(boolean needForeground) {
        if (!needForeground) {
            try {
                stopForeground(true);
            } catch (Exception ignored) {}
            return;
        }
        try {
            createChannels();
            startForeground(NOTIFY_ID, buildNotify(null));
            if (notifyUpdater != null) {
                h.removeCallbacks(notifyUpdater);
                h.postDelayed(notifyUpdater, 60000);
            }
        } catch (Exception e) {
            Log.w(TAG, "同步前台通知失败", e);
        }
    }

    private void updateNotify(String txt) {
        
        
        
        if (!isRealTimeGuardOn(this)) {
            try {
                stopForeground(true);
            } catch (Exception ignored) {}
            return;
        }
        try {
            startForeground(NOTIFY_ID, buildNotify(txt));
        } catch (Exception e) {
            Log.w(TAG, "刷新前台通知失败", e);
        }
    }

    




    private boolean guardTriggerOn() {
        return isRealTimeGuardOn(this);
    }

    public static boolean isRealTimeGuardOn(Context context) {
        if (context == null) return false;
        try {
            return context.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE)
                    .getBoolean("protect_on", false);
        } catch (Throwable tr) {
            return false;
        }
    }

    






    public static void startCompat(Context context) {
        startCompat(context, new Intent(context, ProtectService.class));
    }

    public static void startCompat(Context context, Intent intent) {
        if (context == null || intent == null) return;
        if (isRealTimeGuardOn(context)) {
            ContextCompat.startForegroundService(context, intent);
        } else {
            context.startService(intent);
        }
    }

    
    private boolean anyTriggerOn() {
        SharedPreferences sp = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        return sp.getBoolean("protect_on", false)
                || sp.getBoolean("shake_trigger_on", false)
                || sp.getBoolean("volume_trigger_on", false)
                || sp.getBoolean("auto_block_on", true);
    }

    
    private boolean isServiceRunning(Class<?> cls) {
        try {
            ActivityManager am = (ActivityManager) getSystemService(ACTIVITY_SERVICE);
            if (am == null) return false;
            for (ActivityManager.RunningServiceInfo s : am.getRunningServices(Integer.MAX_VALUE)) {
                if (cls.getName().equals(s.service.getClassName())) return true;
            }
        } catch (Exception ignored) {}
        return false;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        
        
        
        
        SharedPreferences sp = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        boolean pOn = sp.getBoolean("protect_on", false);
        boolean sOn = sp.getBoolean("shake_trigger_on", false);
        boolean vOn = sp.getBoolean("volume_trigger_on", false);
        boolean aOn = sp.getBoolean("auto_block_on", true);
        if (!pOn && !sOn && !vOn && !aOn) {
            Log.i(TAG, "护盾已关闭（所有开关全关），兜底停止服务并移除通知");
            try { stopForeground(true); } catch (Exception ignored) {}
            stopSelf();
            return START_NOT_STICKY;
        }

        
        
        
        
        
        syncNotificationState(isRealTimeGuardOn(this));

        
        
        
        if (intent != null && ACTION_REFRESH.equals(intent.getAction())) {
            applyShakeSensorState();
            AdSkipService.setKeyFilterEnabled(
                    guardTriggerOn() && sp.getBoolean("volume_trigger_on", false));
            updateNotify(null);
        }

        
        if (intent != null && "com.youlong.hd.SHAKE_TRIGGER".equals(intent.getAction())) {
            if (guardTriggerOn() && sp.getBoolean("shake_trigger_on", false)) {
                
                h.postDelayed(() -> {
                    
                    try { loadWhitelist(); } catch (Throwable ignored) {}
                    
                    new Thread(() -> hardenAccessibilityForEscape("shake"),
                            "shield-a11y-lockdown").start();
                    String fg = null;
                    String scanMode = sp.getString("shield_mode", "basic");
                    boolean scanBasicOrExtreme = !"daily".equals(scanMode)
                            && !"daily30".equals(scanMode) && !"final".equals(scanMode)
                            && !"super".equals(scanMode);
                    if (scanBasicOrExtreme) {
                        try {
                            AdSkipService.WindowSnapshot snap = AdSkipService.captureWindows();
                            if (snap != null) {
                                if (snap.hasOverlay()) {
                                    fg = snap.overlayPkg;
                                    Log.i(TAG, "摇动触发：无障碍窗口悬浮窗归属=" + fg
                                            + " 焦点=" + snap.focusedPkg);
                                } else if (snap.focusedPkg != null) {
                                    fg = snap.focusedPkg;
                                }
                            }
                        } catch (Throwable tr) {
                            Log.w(TAG, "摇动触发：窗口扫描失败", tr);
                        }
                    }
                    if (fg == null) fg = AdSkipService.getForegroundPkg();
                    if (fg == null) fg = getFgViaUsageStats();
                    if (fg == null) fg = getFgViaStellar();
                    if (fg == null) fg = getFgSimple();

                    

                    
                    if (isDailyMode()) {
                        String safePkg = (fg == null || fg.isEmpty())
                                ? "(无法识别的界面)" : fg;
                        Log.i(TAG, "摇动触发（日常/基础模式）：不受前台限制，前台=" + safePkg);
                        warnPopup(safePkg, 1, "检测到猛烈摇动", true);
                        return;
                    }

                    if (fg != null && !fg.equals(getPackageName())) {
                        
                        Log.i(TAG, "摇动触发：前台=" + fg);
                        warnPopup(fg, 1, "检测到猛烈摇动", true);
                    }
                }, 200);
            }
        }
        return START_STICKY;
    }

    




    @Override
    public void onTaskRemoved(Intent rootIntent) {
        super.onTaskRemoved(rootIntent);
        Log.w(TAG, "检测到应用被从最近任务划掉");
        try {
            MainActivity.restartAfterTaskRemoved(this);
        } catch (Exception e) {
            Log.e(TAG, "防终结自启失败", e);
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        StellarHealth.setRecoveryListener(null);
        FullActionLog.log(this, "SVC", "ProtectService.onDestroy");
        
        if (wakeLock != null && wakeLock.isHeld()) {
            try { wakeLock.release(); } catch (Exception ignored) {}
        }
        
        cancelKeepAliveAlarm();
        
        try { MainActivity.cancelRestartAlarm(this); } catch (Exception ignored) {}
        if (notifyUpdater != null) h.removeCallbacks(notifyUpdater);
        if (tick != null) h.removeCallbacks(tick);
        if (virusScanTick != null) h.removeCallbacks(virusScanTick);
        if (volPollRunnable != null) h.removeCallbacks(volPollRunnable);
        
        try {
            if (volumeHandler != null) volumeHandler.removeCallbacksAndMessages(null);
            if (volumeThread != null) volumeThread.quitSafely();
        } catch (Throwable ignored) {}
        
        try {
            if (workHandler != null) workHandler.removeCallbacksAndMessages(null);
            if (workThread != null) workThread.quitSafely();
        } catch (Throwable ignored) {}
        
        virusUninstallRunning = false;
        virusHandledPkgs.clear();
        removeVirusOverlayIfAny();
        
        if (rescueNotifLoop != null) h.removeCallbacks(rescueNotifLoop);
        if (rescueNotifId >= 0) {
            try {
                NotificationManager nmD = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
                if (nmD != null) nmD.cancel(rescueNotifId);
            } catch (Exception ignored) {}
        }
        try { unregisterReceiver(volRcvr); } catch (Exception ignored) {}
        try { unregisterReceiver(pkgRcvr); } catch (Exception ignored) {}
        AdSkipService.setVolumeChangeListener(null);
        
        AdSkipService.setKeyFilterEnabled(false);
        
        
        AdSkipService.setForegroundChangeListener(null);
        
        if (sensorManager != null) {
            sensorManager.unregisterListener(this);
        }
        shakeSensorRegistered = false;
        shakeDetector.reset();
        
        try { Stellar.INSTANCE.removeBinderDeadListener(shizukuDeadListener); } catch (Exception ignored) {}
        try { Stellar.INSTANCE.removeBinderReceivedListener(stellarBinderReceivedListener); } catch (Exception ignored) {}
        stopForeground(true);

        
        SharedPreferences spE = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        boolean pE = spE.getBoolean("protect_on", false);
        boolean sE = spE.getBoolean("shake_trigger_on", false);
        boolean vE = spE.getBoolean("volume_trigger_on", false);
        boolean aE = spE.getBoolean("auto_block_on", true);
        if (!pE && !sE && !vE && !aE) {
            try {
                stopService(new Intent(this, ForegroundService.class));
            } catch (Exception ignored) {}
        } else if (!pE) {
            
            try {
                stopService(new Intent(this, ForegroundService.class));
            } catch (Exception ignored) {}
        }

        
        
        SharedPreferences spD = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        boolean pD = spD.getBoolean("protect_on", false);
        boolean sD = spD.getBoolean("shake_trigger_on", false);
        boolean vD = spD.getBoolean("volume_trigger_on", false);
        boolean aD = spD.getBoolean("auto_block_on", true);
        if (pD || sD || vD || aD) {
            Log.w(TAG, "服务被终结/回收，2秒后自动重启（防终结自愈）");
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    
                    startCompat(ProtectService.this);
                } catch (Exception ignored) {}
            }, 2000);
        }
    }

    
    private void setupShakeSensor() {
        sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        vibrator = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        applyShakeSensorState();
    }

    







    private synchronized void applyShakeSensorState() {
        if (sensorManager == null) {
            sensorManager = (SensorManager) getSystemService(SENSOR_SERVICE);
        }
        if (sensorManager == null) {
            Log.w(TAG, "无法获取 SensorManager，摇一摇不可用");
            return;
        }
        boolean on = guardTriggerOn()
                && getSharedPreferences("shield_prefs", MODE_PRIVATE)
                        .getBoolean("shake_trigger_on", false);
        try {
            if (on && !shakeSensorRegistered) {
                Sensor accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
                if (accel == null) {
                    
                    
                    accel = sensorManager.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION);
                }
                if (accel == null) {
                    accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER_UNCALIBRATED);
                }
                if (accel != null) {
                    shakeDetector.reset();
                    boolean ok = sensorManager.registerListener(
                            this, accel, SensorManager.SENSOR_DELAY_GAME);
                    shakeSensorRegistered = ok;
                    shakeSensor = ok ? accel : null;
                    Log.i(TAG, "摇动传感器注册" + (ok ? "成功" : "失败")
                            + " name=" + accel.getName()
                            + " type=" + accel.getType()
                            + " 最大量程=" + accel.getMaximumRange()
                            + " 最小延迟(us)=" + accel.getMinDelay());
                } else {
                    Log.w(TAG, "设备没有可用的加速度传感器，摇一摇不可用");
                }
            } else if (on && shakeSensorRegistered) {
                
                
                
                Sensor s = shakeSensor;
                if (s == null) {
                    shakeSensorRegistered = false;
                } else {
                    boolean ok = sensorManager.registerListener(
                            this, s, SensorManager.SENSOR_DELAY_GAME);
                    if (!ok) {
                        shakeSensorRegistered = false;
                        shakeSensor = null;
                    }
                }
            } else if (!on && shakeSensorRegistered) {
                sensorManager.unregisterListener(this);
                shakeSensorRegistered = false;
                shakeSensor = null;
                shakeDetector.reset();
                Log.i(TAG, "摇动传感器已注销（摇一摇触发关闭）");
            }
        } catch (Throwable tr) {
            Log.w(TAG, "更新摇动传感器状态失败", tr);
        }
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        if (event.sensor == null) return;
        int type = event.sensor.getType();
        if (type != Sensor.TYPE_ACCELEROMETER
                && type != Sensor.TYPE_LINEAR_ACCELERATION
                && type != Sensor.TYPE_ACCELEROMETER_UNCALIBRATED) {
            return;
        }
        
        if (!guardTriggerOn()) return;
        SharedPreferences spShake = getSharedPreferences("shield_prefs", MODE_PRIVATE);
        if (!spShake.getBoolean("shake_trigger_on", false)) return;

        
        int shakeLevel = readShakeLevel(spShake);
        float shakeThreshold = readShakeThreshold(spShake, shakeLevel);
        int shakeHitsNeeded = readShakeHits(shakeLevel);

        
        
        boolean fired = shakeDetector.update(event.timestamp,
                event.values[0], event.values[1], event.values[2],
                shakeThreshold, shakeHitsNeeded);
        if (!fired) return;

        
        
        
        long now = SystemClock.elapsedRealtime();
        if (now - lastShakeRescueTime < SHAKE_RESCUE_COOLDOWN_MS) {
            Log.v(TAG, "摇动触发冷却中，跳过 (" + (now - lastShakeRescueTime) + "ms)");
            return;
        }
        lastShakeRescueTime = now;
        Log.w(TAG, "检测到猛烈摇动！触发逃生弹窗（力度档位 " + shakeLevel
                + "，阈值 " + shakeThreshold + "，需 " + shakeHitsNeeded + " 次尖峰"
                + "，实测=" + shakeDetector.getLastMagnitude() + "）");
        FullActionLog.log(this, "TRIGGER", "摇一摇触发救援 档位=" + shakeLevel
                + " 阈值=" + shakeThreshold + " 尖峰=" + shakeHitsNeeded
                + " 实测=" + shakeDetector.getLastMagnitude());
        
        vibrateTrigger();
        
        h.post(() -> triggerRescue("shake"));
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {}

    
    
    
    
    private void setupKeepAliveAlarm() {
        KeepAliveAlarm.schedule(this);
        Log.i(TAG, "保活闹钟已交由 KeepAliveAlarm 排定（精确 + 链式续期）");
    }

    private void cancelKeepAliveAlarm() {
        KeepAliveAlarm.cancel(this);
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
