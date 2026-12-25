// ==========================================================================
// 本文件来自 https://github.com/roro2239/Stellar 的
//   manager/src/main/kotlin/roro/stellar/manager/startup/notification/BootStartNotifications.kt
// （MPL-2.0；其中源自 Shizuku 的部分为 Apache-2.0）
//
// 【本工程修改声明】—— 按 MPL-2.0 第 3.4 条标注
//   改动：开机启动通知的 setSmallIcon(...) 由上游的 R.drawable.ic_stellar
//         改为 R.drawable.ic_notification_shield。
//   原因：本产品按需求去除 Stellar 的图标；通知小图标是「alpha 遮罩」，
//         需要单色透明底图形，故另画了等同尺寸的盾牌矢量图。
//   除这一处图标资源引用外，本文件其余内容与上游一致。
// ==========================================================================

package roro.stellar.manager.startup.notification

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import roro.stellar.manager.compat.BuildUtils.atLeast26
import androidx.core.app.NotificationCompat
import roro.stellar.manager.R

object BootStartNotifications {

    const val CHANNEL_ID = "boot_start"
    const val NOTIFICATION_ID = 1447

    fun createChannel(context: Context) {
        if (!atLeast26) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.boot_start_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = context.getString(R.string.boot_start_channel_description)
            setShowBadge(false)
        }
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    fun buildStartingNotification(context: Context, message: String? = null): Notification {
        val retryIntent = Intent(context, BootStartActionReceiver::class.java).apply {
            action = BootStartActionReceiver.ACTION_RETRY
        }
        val retryPendingIntent = PendingIntent.getBroadcast(
            context, 0, retryIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val cancelIntent = Intent(context, BootStartActionReceiver::class.java).apply {
            action = BootStartActionReceiver.ACTION_CANCEL
        }
        val cancelPendingIntent = PendingIntent.getBroadcast(
            context, 1, cancelIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_shield)
            .setContentTitle(context.getString(R.string.boot_start_notification_title))
            .setContentText(message ?: context.getString(R.string.boot_start_enabling_wireless_adb))
            .setOngoing(true)
            .addAction(
                0,
                context.getString(R.string.boot_start_retry),
                retryPendingIntent
            )
            .addAction(
                0,
                context.getString(R.string.cancel),
                cancelPendingIntent
            )
            .build()
    }

    fun showNotification(context: Context, message: String) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildStartingNotification(context, message))
    }

    /**
     * 2026-12-07：后台自动拉起多次失败后，给用户一条可点击的通知。
     * 不再无限弹“服务启动超时，重试中…”，而是明确告诉用户：需要重新配对无线调试。
     */
    fun showRepairNotification(context: Context) {
        try {
            createChannel(context)
            val openIntent = Intent(context, roro.stellar.manager.MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openPendingIntent = PendingIntent.getActivity(
                context, 2, openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val text = context.getString(R.string.boot_start_repair_needed)
            val notification = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification_shield)
                .setContentTitle(context.getString(R.string.boot_start_notification_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setOngoing(false)
                .setContentIntent(openPendingIntent)
                .addAction(0, context.getString(R.string.boot_start_repair_action), openPendingIntent)
                .build()
            val nm = context.getSystemService(NotificationManager::class.java)
            nm.notify(NOTIFICATION_ID, notification)
        } catch (t: Throwable) {
            android.util.Log.w("BootStartNotifications", "显示重新配对通知失败", t)
        }
    }

    fun dismiss(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.cancel(NOTIFICATION_ID)
    }
}
