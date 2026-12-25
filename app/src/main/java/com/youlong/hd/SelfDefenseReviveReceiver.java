// 守护逻辑
package com.youlong.hd;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import androidx.core.app.NotificationCompat;






















public class SelfDefenseReviveReceiver extends BroadcastReceiver {

    private static final String TAG = "SelfDefenseRevive";

    
    public static final String ACTION_REVIVE = "com.youlong.hd.SELF_DEFENSE_REVIVE";
    
    public static final String ACTION_ALERT = "com.youlong.hd.SELF_DEFENSE_ALERT";

    private static final String CHANNEL_ID = "self_defense_channel";
    private static final int NOTIFY_ID = 0x5DF0;

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        boolean alert = ACTION_ALERT.equals(action)
                || (intent != null && intent.getBooleanExtra("self_defense_alert", false));
        Log.i(TAG, "自保静默恢复: action=" + action + " alert=" + alert);
        try {
            FullActionLog.log(context, "SELF", "自保静默恢复（不拉界面） action=" + action);
        } catch (Throwable ignored) {
        }
        try {
            
            KeepAliveReceiver.startGuard(context);
        } catch (Throwable tr) {
            Log.w(TAG, "拉起守护服务失败", tr);
        }
        if (alert) {
            try {
                notifyRecovered(context);
            } catch (Throwable tr) {
                Log.w(TAG, "自保通知发送失败", tr);
            }
        }
    }

    
    private void notifyRecovered(Context context) {
        NotificationManager nm =
                (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_ID, "自保恢复", NotificationManager.IMPORTANCE_DEFAULT);
            ch.setDescription("自保模式检测到应用被停止后静默恢复的提示");
            nm.createNotificationChannel(ch);
        }
        Intent open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            flags |= PendingIntent.FLAG_IMMUTABLE;
        }
        PendingIntent pi = PendingIntent.getActivity(context, 0x5DF1, open, flags);

        NotificationCompat.Builder b = new NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("游龙安全护盾")
                .setContentText("检测到护盾被停止/冻结，已静默恢复（未弹出界面）")
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText("检测到护盾被停止/冻结，已自动恢复进程与守护服务。\n"
                                + "按需求不再自动弹出界面；点本通知可打开应用查看记录。"))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setContentIntent(pi)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT);
        nm.notify(NOTIFY_ID, b.build());
    }
}
