// 守护逻辑
package com.youlong.hd;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.Build;
import android.provider.Settings;
import android.util.Log;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityWindowInfo;
import android.view.accessibility.AccessibilityNodeInfo;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import android.view.accessibility.AccessibilityEvent;

import androidx.core.content.ContextCompat;














public class AdSkipService extends AccessibilityService {

    private static final String TAG = "ShieldA11y";

    private static AdSkipService sInstance;

    
    public interface ForegroundChangeListener {
        void onForegroundChanged(String pkg);
    }
    private static ForegroundChangeListener sFgListener = null;

    public static void setForegroundChangeListener(ForegroundChangeListener l) {
        sFgListener = l;
    }

    
    public static AdSkipService getInstance() {
        return sInstance;
    }

    
    public static String getCurrentPackage() {
        AdSkipService inst = sInstance;
        return inst == null ? "" : inst.mCurrentPkg;
    }

    
    public static boolean moveHomeForLocker() {
        final AdSkipService inst = sInstance;
        if (inst == null) return false;
        inst.mHandler.post(() -> {
            try {
                inst.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
            } catch (Throwable tr) {
                Log.w(TAG, "锁机前台回桌面失败", tr);
            }
        });
        return true;
    }

    
    public static boolean startActivityFromA11y(android.content.Intent intent) {
        AdSkipService inst = sInstance;
        if (inst == null || intent == null) return false;
        try {
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            inst.startActivity(intent);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    
    public interface VolumeChangeListener {
        



        void onVolumeChanged(int volumeType, int direction);
    }
    private static VolumeChangeListener sVolListener = null;

    public static void setVolumeChangeListener(VolumeChangeListener l) {
        sVolListener = l;
    }

    
    private static volatile boolean sKeyFilterWanted = false;
    
    private static volatile boolean sKeyEventReceived = false;
    private static volatile long sLastKeyEventAt = 0L;
    
    private long lastDispatchEventTime = -1L;
    private int lastDispatchKeyCode = -1;

    public static void setKeyFilterEnabled(boolean enabled) {
        
        if (enabled && !sKeyFilterWanted) sKeyEventReceived = false;
        if (!enabled) sKeyEventReceived = false;
        sKeyFilterWanted = enabled;
        AdSkipService inst = sInstance;
        if (inst != null) inst.applyKeyFilter(enabled);
    }

    




    public static boolean isKeyFilterReceiving() {
        
        return sInstance != null && sKeyFilterWanted && sKeyEventReceived
                && android.os.SystemClock.elapsedRealtime() - sLastKeyEventAt < 30_000L;
    }

    






    public static boolean isKeyFilterActive() {
        return sInstance != null && sKeyFilterWanted;
    }

    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private volatile String mCurrentPkg = "";
    
    private static final Pattern SIX_DIGITS = Pattern.compile("(?<!\\d)\\d{6}(?!\\d)");
    private long lastLockerCodeScanAt = 0L;
    private String lastLockerCode = "";
    private long lastLockerForegroundAt = 0L;
    private String lastUniversalCode = "";
    private long lastUniversalCodeAt = 0L;
    private final Handler mFgHandler = new Handler(Looper.getMainLooper());
    private volatile String mPendingFgPkg = "";
    private final Runnable mFgDispatch = new Runnable() {
        @Override public void run() {
            String pkg = mPendingFgPkg;
            if (pkg == null || pkg.isEmpty() || pkg.equals(mCurrentPkg)) return;
            mCurrentPkg = pkg;
            if (pkg.equals(PhoenixProbeService.getLockerTargetPkg())) {
                lastLockerForegroundAt = System.currentTimeMillis();
                PhoenixProbeService.noteLockerForeground();
            }
            new Thread(() -> {
                try { VirusAutoScanner.onForegroundPackage(getApplicationContext(), pkg); } catch (Throwable ignored) {}
            }, "yl-fg-locker").start();
            FullActionLog.log(AdSkipService.this, "FG", "前台应用 -> " + pkg);
            ForegroundChangeListener l = sFgListener;
            if (l != null) {
                try { l.onForegroundChanged(pkg); } catch (Throwable ignored) {}
            }
        }
    };

    private void applyKeyFilter(final boolean enabled) {
        mHandler.post(() -> applyKeyFilterNow(enabled));
    }

    private void applyKeyFilterNow(boolean enabled) {
        try {
            AccessibilityServiceInfo info = getServiceInfo();
            if (info == null) return;
            boolean has = (info.flags & AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS) != 0;
            if (enabled == has) return;
            if (enabled) {
                info.flags |= AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            } else {
                info.flags &= ~AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS;
            }
            setServiceInfo(info);
            Log.d(TAG, "按键过滤 → " + (enabled ? "开" : "关"));
            FullActionLog.log(this, "A11Y", "按键过滤 -> " + (enabled ? "开" : "关"));
        } catch (Throwable tr) {
            Log.e(TAG, "设置按键过滤失败", tr);
            FullActionLog.log(this, "A11Y", "设置按键过滤失败", tr);
        }
    }

    
    public static String getForegroundPkg() {
        return sInstance != null ? sInstance.mCurrentPkg : null;
    }

    
    public static WindowManager getOverlayWindowManager(Context fallback) {
        try {
            if (sInstance != null) {
                WindowManager wm = (WindowManager) sInstance.getSystemService(Context.WINDOW_SERVICE);
                if (wm != null) return wm;
            }
        } catch (Throwable ignored) {}
        if (fallback == null) return null;
        return (WindowManager) fallback.getSystemService(Context.WINDOW_SERVICE);
    }

    
    public static int accessibilityOverlayType() {
        return sInstance != null ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY : -1;
    }

    



    public static final class WindowSnapshot {
        public final String focusedPkg;
        public final String overlayPkg;
        public final String reason;
        public final int overlayLayer;
        public final int focusedLayer;
        WindowSnapshot(String focusedPkg, String overlayPkg, String reason,
                       int overlayLayer, int focusedLayer) {
            this.focusedPkg = focusedPkg;
            this.overlayPkg = overlayPkg;
            this.reason = reason;
            this.overlayLayer = overlayLayer;
            this.focusedLayer = focusedLayer;
        }
        public boolean hasOverlay() { return overlayPkg != null && !overlayPkg.isEmpty(); }
        
        public String targetPkg() { return hasOverlay() ? overlayPkg : focusedPkg; }
    }

    



    public static WindowSnapshot captureWindows() {
        AdSkipService inst = sInstance;
        if (inst == null) return null;
        List<AccessibilityWindowInfo> wins;
        try {
            wins = inst.getWindows();
        } catch (Throwable t) {
            Log.w(TAG, "getWindows 失败", t);
            return null;
        }
        if (wins == null || wins.isEmpty()) return null;
        String focusedPkg = null;
        int focusedLayer = Integer.MIN_VALUE;
        String overlayPkg = null;
        int overlayLayer = Integer.MIN_VALUE;
        String reason = "";
        final int screenW = inst.getResources().getDisplayMetrics().widthPixels;
        final int screenH = inst.getResources().getDisplayMetrics().heightPixels;
        for (AccessibilityWindowInfo w : wins) {
            if (w == null) continue;
            int type = w.getType();
            int layer = w.getLayer();
            CharSequence pkgCs = null;
            try {
                if (w.getRoot() != null) pkgCs = w.getRoot().getPackageName();
            } catch (Throwable ignored) {}
            String pkg = pkgCs == null ? null : pkgCs.toString();
            if (pkg == null || pkg.isEmpty() || pkg.equals(inst.getPackageName())) continue;
            try {
                android.content.pm.ApplicationInfo ai = inst.getPackageManager()
                        .getApplicationInfo(pkg, 0);
                if ((ai.flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                        && (ai.flags & android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0) {
                    continue;
                }
            } catch (Throwable ignored) {}
            if (type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                    || type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) {
                continue;
            }
            if (w.isFocused() || (focusedPkg == null && w.isActive())) {
                focusedPkg = pkg;
                focusedLayer = layer;
            }
            
            android.graphics.Rect b = new android.graphics.Rect();
            try { w.getBoundsInScreen(b); } catch (Throwable ignored) {}
            long area = Math.max(0, b.width()) * (long) Math.max(0, b.height());
            long screen = Math.max(1L, (long) screenW * screenH);
            boolean large = area * 100L >= screen * 60L;
            if (!w.isFocused() && large && layer > overlayLayer) {
                overlayPkg = pkg;
                overlayLayer = layer;
                reason = "Activity/焦点不在该窗口，但窗口仍覆盖 "
                        + (area * 100L / screen) + "% 屏幕，层级=" + layer;
            }
        }
        if (focusedPkg == null) focusedPkg = inst.mCurrentPkg;
        if (overlayPkg != null && focusedLayer != Integer.MIN_VALUE
                && overlayLayer <= focusedLayer) {
            overlayPkg = null;
            reason = "";
        }
        return new WindowSnapshot(focusedPkg, overlayPkg, reason, overlayLayer, focusedLayer);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        Log.d(TAG, "无障碍核心服务创建");
        FullActionLog.log(this, "A11Y", "无障碍服务创建");
    }

    @Override
    public void onDestroy() {
        sInstance = null;
        FullActionLog.log(this, "A11Y", "无障碍服务销毁");
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onServiceConnected() {
        super.onServiceConnected();
        boolean volTrigger = false;
        try {
            
            
            SharedPreferences sp = getSharedPreferences("shield_prefs", MODE_PRIVATE);
            volTrigger = sp.getBoolean("protect_on", false)
                    && sp.getBoolean("volume_trigger_on", false);
        } catch (Throwable ignored) {
        }
        
        sKeyEventReceived = false;
        setKeyFilterEnabled(volTrigger);
        ensureGuardAfterBoot();
        Log.d(TAG, "无障碍核心服务已连接 keyFilter=" + volTrigger);
        FullActionLog.log(this, "A11Y", "无障碍服务已连接 keyFilter=" + volTrigger);
    }

    



    private void ensureGuardAfterBoot() {
        try {
            SharedPreferences sp = getSharedPreferences("shield_prefs", MODE_PRIVATE);
            boolean anyOn = sp.getBoolean("protect_on", false)
                    || sp.getBoolean("shake_trigger_on", false)
                    || sp.getBoolean("volume_trigger_on", false)
                    || sp.getBoolean("auto_block_on", true);
            if (!anyOn) return;
            boolean protectOn = sp.getBoolean("protect_on", false);
            try {
                if (protectOn) {
                    ContextCompat.startForegroundService(this,
                            new Intent(this, ProtectService.class));
                } else {
                    startService(new Intent(this, ProtectService.class));
                }
            } catch (Throwable tr) {
                Log.w(TAG, "无障碍兜底拉起 ProtectService 失败", tr);
            }
            if (protectOn) {
                try {
                    ContextCompat.startForegroundService(this,
                            new Intent(this, ForegroundService.class));
                } catch (Throwable tr) {
                    Log.w(TAG, "无障碍兜底拉起 ForegroundService 失败", tr);
                }
            } else {
                try {
                    stopService(new Intent(this, ForegroundService.class));
                } catch (Throwable ignored) {
                }
            }
            try {
                KeepAliveAlarm.schedule(this);
            } catch (Throwable tr) {
                Log.w(TAG, "无障碍兜底排保活闹钟失败", tr);
            }
            Log.i(TAG, "无障碍服务已补拉守护服务/保活闹钟");
        } catch (Throwable tr) {
            Log.w(TAG, "无障碍开机兜底失败", tr);
        }
    }

    






    @Override
    public boolean onKeyEvent(KeyEvent event) {
        if (event != null && event.getAction() == KeyEvent.ACTION_DOWN) {
            int code = event.getKeyCode();
            int dir = 0;
            if (code == KeyEvent.KEYCODE_VOLUME_DOWN) dir = -1;
            else if (code == KeyEvent.KEYCODE_VOLUME_UP) dir = 1;
            if (dir != 0) {
                
                
                long evTime = event.getEventTime();
                if (code == lastDispatchKeyCode && evTime == lastDispatchEventTime) {
                    FullActionLog.log(this, "KEY", "重复按键已吞掉 dir=" + dir
                            + " t=" + evTime);
                    return true;
                }
                lastDispatchKeyCode = code;
                lastDispatchEventTime = evTime;
                sKeyEventReceived = true;
                sLastKeyEventAt = android.os.SystemClock.elapsedRealtime();
                FullActionLog.log(this, "KEY", "音量键 DOWN dir=" + dir);
                
                final int dirFinal = dir;
                mHandler.post(() -> {
                    VolumeChangeListener l = sVolListener;
                    if (l != null) {
                        try {
                            l.onVolumeChanged(-1, dirFinal);
                        } catch (Throwable ignored) {
                        }
                    }
                });
            }
        }
        return super.onKeyEvent(event);
    }

    


    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) return;
        
        if (PhoenixProbeService.isLockerHijackActive()
                || PhoenixProbeService.isUniversalPairingArmed()) {
            int et = event.getEventType();
            if (et == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    || et == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) {
                maybeCaptureLockerPairingCode();
            }
        }
        if (event.getEventType() != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return;
        CharSequence pkgCs = event.getPackageName();
        if (pkgCs == null) return;
        String pkg = pkgCs.toString();
        if (pkg.equals(mCurrentPkg)) return;
        
        mPendingFgPkg = pkg;
        mFgHandler.removeCallbacks(mFgDispatch);
        mFgHandler.postDelayed(mFgDispatch, 150);
    }

    



    private void maybeCaptureLockerPairingCode() {
        long now = System.currentTimeMillis();
        if (now - lastLockerCodeScanAt < 500L) return;
        boolean locker = PhoenixProbeService.isLockerHijackActive()
                && now - lastLockerForegroundAt <= 20000L;
        boolean allGate = PhoenixProbeService.isUniversalPairingArmed();
        if (!locker && !allGate) return;
        lastLockerCodeScanAt = now;
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null) return;
            List<String> texts = new ArrayList<>();
            collectNodeText(root, texts, 0);
            StringBuilder sb = new StringBuilder();
            for (String t : texts) {
                if (t != null) sb.append(t).append(' ');
            }
            String joined = sb.toString();
            if (locker) {
                if (joined.contains("配对") || joined.toLowerCase().contains("pair")) {
                    
                    String compact = joined.replaceAll("(?<=\\d)\\s+(?=\\d)", "");
                    Matcher m = SIX_DIGITS.matcher(compact);
                    if (m.find()) {
                        String code = m.group();
                        if (!code.equals(lastLockerCode)) {
                            lastLockerCode = code;
                            PhoenixProbeService.setLockerPairingCode(code);
                            Log.i(TAG, "捕获锁机样本配对码，已交给独立 fake pairing");
                        }
                    }
                }
            }
            if (allGate) {
                String code = AdbPairingText.extractSystemCode(
                        root.getPackageName(), joined);
                if (code != null && (!code.equals(lastUniversalCode)
                        || now - lastUniversalCodeAt > 10_000L)) {
                    lastUniversalCode = code;
                    lastUniversalCodeAt = now;
                    PhoenixProbeService.setUniversalPairingCode(code);
                    Log.i(TAG, "捕获系统 ADB 配对码，已交给通用 fake pairing");
                }
            }
        } catch (Throwable tr) {
            Log.w(TAG, "捕获配对码失败", tr);
        } finally {
            try { if (root != null) root.recycle(); } catch (Throwable ignored) {}
        }
    }

    private void collectNodeText(AccessibilityNodeInfo node, List<String> out, int depth) {
        if (node == null || depth > 20 || out.size() > 300) return;
        CharSequence t = node.getText();
        if (t != null) out.add(t.toString());
        CharSequence d = node.getContentDescription();
        if (d != null) out.add(d.toString());
        int count = node.getChildCount();
        for (int i = 0; i < count; i++) {
            AccessibilityNodeInfo child = null;
            try {
                child = node.getChild(i);
                collectNodeText(child, out, depth + 1);
            } catch (Throwable ignored) {
            } finally {
                try { if (child != null) child.recycle(); } catch (Throwable ignored) {}
            }
        }
    }
}
