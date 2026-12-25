// 业务逻辑
package com.youlong.hd;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.core.content.ContextCompat;
















public class BootReceiver extends BroadcastReceiver {

    private static final String TAG = "BootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;

        String action = intent.getAction();
        boolean boot = Intent.ACTION_BOOT_COMPLETED.equals(action);
        boolean updated = Intent.ACTION_MY_PACKAGE_REPLACED.equals(action);
        
        boolean quickBoot = "android.intent.action.QUICKBOOT_POWERON".equals(action)
                || "com.htc.intent.action.QUICKBOOT_POWERON".equals(action);
        if (!boot && !updated && !quickBoot) return;

        SharedPreferences prefs = context.getSharedPreferences("shield_prefs", Context.MODE_PRIVATE);
        
        
        try {
            RootProxy.onBoot(context);
        } catch (Throwable ignored) {
        }
        
        prefs.edit().putBoolean("auto_block_on", true).apply();
        boolean protectOn = prefs.getBoolean("protect_on", false);
        boolean shakeOn = prefs.getBoolean("shake_trigger_on", false);
        boolean volumeOn = prefs.getBoolean("volume_trigger_on", false);
        
        boolean autoBlockOn = prefs.getBoolean("auto_block_on", true);
        boolean anyOn = protectOn || shakeOn || volumeOn || autoBlockOn;

        if (anyOn) {
            
            
            try {
                if (protectOn) {
                    ContextCompat.startForegroundService(context,
                            new Intent(context, ProtectService.class));
                } else {
                    context.startService(new Intent(context, ProtectService.class));
                }
            } catch (Throwable tr) {
                Log.w(TAG, "开机拉起 ProtectService 失败", tr);
            }
            if (protectOn) {
                try {
                    ContextCompat.startForegroundService(context,
                            new Intent(context, ForegroundService.class));
                } catch (Throwable tr) {
                    Log.w(TAG, "开机拉起 ForegroundService 失败", tr);
                }
            } else {
                try {
                    context.stopService(new Intent(context, ForegroundService.class));
                } catch (Throwable ignored) {}
            }
            
            KeepAliveAlarm.schedule(context);
            Log.i(TAG, "已处理 " + action + "：守护服务已拉起，保活闹钟已排定");
        } else {
            KeepAliveAlarm.cancel(context);
            Log.i(TAG, "已处理 " + action + "：守护未开启，保活闹钟已取消");
        }

        
        if (updated) {
            try {
                if (RootProxy.isEnabled(context)) {
                    RootProxyService.ensureStarted(context);
                }
            } catch (Throwable ignored) {
            }
        }

        
        try { PhoenixProxyController.ensureStarted(context); } catch (Throwable ignored) {}

        
        try {
            ServerRestartManager.checkAsync(context);
        } catch (Throwable tr) {
            Log.w(TAG, "自动重启内置特权检查失败", tr);
        }

        
        
        
        
        
        
        try {
            KeepAliveReceiver.startGuard(context, true);
        } catch (Throwable tr) {
            Log.w(TAG, "更新/开机后拉起探针失败", tr);
        }
    }
}
