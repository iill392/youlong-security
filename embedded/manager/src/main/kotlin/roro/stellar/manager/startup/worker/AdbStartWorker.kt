package roro.stellar.manager.startup.worker

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.os.Build
import roro.stellar.manager.compat.BuildUtils.atLeast29
import roro.stellar.manager.compat.BuildUtils.atLeast31
import roro.stellar.manager.compat.BuildUtils.atLeast34
import android.provider.Settings
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import roro.stellar.Stellar
import roro.stellar.manager.AppConstants
import roro.stellar.manager.R
import roro.stellar.manager.StellarSettings
import roro.stellar.manager.adb.AdbMdns
import roro.stellar.manager.diagnostics.FullDiagnostics
import roro.stellar.manager.startup.notification.BootStartNotifications
import roro.stellar.manager.util.EnvironmentUtils
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.milliseconds

class AdbStartWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    companion object {
        private const val TAG = AppConstants.TAG
        private const val KEY_MODE = "mode"
        private const val MODE_START_STELLAR = "start_stellar"
        private const val MODE_RESTART_STELLAR = "restart_stellar"
        private const val MODE_PREPARE_TCPIP = "prepare_tcpip"
        // 2026-12-07（用户反馈：重启后 Binder 一直超时、只能手动断开无线调试再配对）：
        // 后台自动拉起原来是无上限 Result.retry()，会一直“服务启动超时，重试中…”。
        // 现在限制次数，并在重试过程中自动“关-开无线调试”（等价用户手动操作），
        // 用完后发一条可点击的通知，引导用户重新配对。
        private const val PREFS_BOOT = "stellar_boot_start"
        private const val KEY_ATTEMPTS = "adb_boot_attempts"
        private const val MAX_AUTO_ATTEMPTS = 5

        fun enqueue(context: Context) {
            enqueue(context, MODE_START_STELLAR)
        }

        /** 2026-11-30：看门狗专用，强制 --restart，处理“进程在但 Binder 死”的僵尸服务端。 */
        fun enqueueRestart(context: Context) {
            enqueue(context, MODE_RESTART_STELLAR)
        }

        fun enqueuePrepareTcpip(context: Context) {
            enqueue(context, MODE_PREPARE_TCPIP)
        }

        private fun enqueue(context: Context, mode: String) {
            // 全新的启动（开机/用户点重试）重置计数；看门狗的重启请求沿用累计次数，
            // 避免 3 次看门狗重启 × 无限 WorkManager 重试造成永久循环。
            if (mode != MODE_RESTART_STELLAR) {
                context.getSharedPreferences(PREFS_BOOT, Context.MODE_PRIVATE)
                    .edit().remove(KEY_ATTEMPTS).apply()
            }
            val constraintsBuilder = Constraints.Builder()
            if (EnvironmentUtils.getAdbTcpPort() <= 0) {
                constraintsBuilder.setRequiredNetworkType(NetworkType.UNMETERED)
            }
            val constraints = constraintsBuilder.build()

            val restartMode = mode == MODE_RESTART_STELLAR
            if (LaunchRecoveryPolicy.shouldCancelOtherQueue(restartMode)) {
                // 强制恢复必须能抢占仍在等网络/退避的普通任务。
                WorkManager.getInstance(context).cancelUniqueWork(
                    LaunchRecoveryPolicy.workName(restartMode = false)
                )
            }
            val request = OneTimeWorkRequestBuilder<AdbStartWorker>()
                .setConstraints(constraints)
                .setInputData(workDataOf(KEY_MODE to mode))
                .build()

            WorkManager.getInstance(context).enqueueUniqueWork(
                LaunchRecoveryPolicy.workName(restartMode),
                ExistingWorkPolicy.KEEP,
                request
            )

            BootStartNotifications.showNotification(
                context,
                context.getString(R.string.boot_start_waiting_wifi)
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(LaunchRecoveryPolicy.workName(false))
            WorkManager.getInstance(context).cancelUniqueWork(LaunchRecoveryPolicy.workName(true))
            BootStartNotifications.dismiss(context)
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    override suspend fun doWork(): Result {
        try {
            val mode = inputData.getString(KEY_MODE) ?: MODE_START_STELLAR
            // 自动恢复/开机拉起没有用户意图，不能覆盖用户主动停止。
            if (StellarSettings.isUserStopped(applicationContext)) {
                Log.i(TAG, "用户已主动停止内置特权，跳过后台自动启动")
                BootStartNotifications.dismiss(applicationContext)
                return Result.failure()
            }
            setForeground(createForegroundInfo(
                applicationContext.getString(
                    if (mode == MODE_PREPARE_TCPIP) {
                        R.string.boot_start_preparing_tcpip
                    } else {
                        R.string.boot_start_enabling_wireless_adb
                    }
                )
            ))

            val restartMode = mode == MODE_RESTART_STELLAR
            if (LaunchRecoveryPolicy.shouldSkipWorker(restartMode, Stellar.pingBinder())) {
                Log.i(TAG, "Stellar 已在运行，无需重启")
                clearAttempts()
                BootStartNotifications.dismiss(applicationContext)
                return Result.success()
            }

            val cr = applicationContext.contentResolver
            Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
            Settings.Global.putLong(cr, "adb_allowed_connection_time", 0L)

            val port = EnvironmentUtils.getAdbTcpPort().takeIf { it > 0 } ?: waitForAdbPort(cr)

            if (StellarSettings.isUserStopped(applicationContext)) {
                Log.i(TAG, "等待端口期间用户已停止内置特权，取消本次自动启动")
                BootStartNotifications.dismiss(applicationContext)
                return Result.failure()
            }
            setForeground(createForegroundInfo(
                applicationContext.getString(
                    if (mode == MODE_PREPARE_TCPIP) {
                        R.string.boot_start_preparing_tcpip
                    } else {
                        R.string.boot_start_connecting
                    }
                )
            ))

            if (mode == MODE_PREPARE_TCPIP) {
                val targetPort = StellarSettings.getPreferences()
                    .getString(StellarSettings.TCPIP_PORT, "")
                    ?.toIntOrNull()
                    ?.takeIf { it in 1..65535 }

                if (targetPort == null) {
                    return retryWithNotification(
                        applicationContext.getString(R.string.tcpip_port_not_configured)
                    )
                }

                val prepared = AdbStarter.prepareTcpip("127.0.0.1", port, targetPort)
                if (!prepared) {
                    Log.w(TAG, "ADB TCP/IP prepare failed")
                    return retryWithNotification(
                        applicationContext.getString(R.string.boot_start_prepare_tcpip_failed)
                    )
                }

                // 2026-11-28：不再把系统无线调试开关写成 0（会破坏其它 ADB 工具的端口检测）。
                clearAttempts()
                BootStartNotifications.dismiss(applicationContext)
                return Result.success()
            }

            if (StellarSettings.isUserStopped(applicationContext)) {
                Log.i(TAG, "即将执行ADB启动前用户已停止内置特权，取消自动恢复")
                BootStartNotifications.dismiss(applicationContext)
                return Result.failure()
            }
            val started = AdbStarter.startAdb("127.0.0.1", port, forceRestart = restartMode)
            if (!started) {
                Log.w(TAG, "ADB 连接失败")
                return retryWithNotification(
                    applicationContext.getString(R.string.boot_start_connect_failed)
                )
            }

            if (AdbStarter.waitForBinder()) {
                Log.i(TAG, "Stellar 服务已通过 ADB 在开机时成功启动")
                StellarSettings.setLastLaunchMethod(StellarSettings.LaunchMethod.ADB)
                // 2026-11-28：不再关闭无线调试开关。
                clearAttempts()
                BootStartNotifications.dismiss(applicationContext)
                return Result.success()
            }

            Log.w(TAG, "等待 Binder 超时")
            return retryWithNotification(
                applicationContext.getString(R.string.boot_start_binder_timeout)
            )
        } catch (e: CancellationException) {
            when {
                !atLeast31 -> {
                    BootStartNotifications.showNotification(
                        applicationContext,
                        applicationContext.getString(R.string.boot_start_connect_failed)
                    )
                }
                stopReason == WorkInfo.STOP_REASON_CONSTRAINT_CONNECTIVITY -> {
                    BootStartNotifications.showNotification(
                        applicationContext,
                        applicationContext.getString(R.string.boot_start_waiting_wifi)
                    )
                }
                stopReason == WorkInfo.STOP_REASON_CANCELLED_BY_APP -> {
                    BootStartNotifications.dismiss(applicationContext)
                }
                else -> {
                    BootStartNotifications.showNotification(
                        applicationContext,
                        applicationContext.getString(R.string.boot_start_connect_failed)
                    )
                }
            }
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AdbStartWorker 异常", e)
            if (Stellar.pingBinder()) {
                BootStartNotifications.dismiss(applicationContext)
                return Result.success()
            }
            return when (e) {
                is TimeoutException -> retryWithNotification(
                    applicationContext.getString(R.string.boot_start_port_not_found)
                )
                is SecurityException -> retryWithNotification(
                    applicationContext.getString(R.string.boot_start_connect_failed)
                )
                else -> retryWithNotification(
                    applicationContext.getString(R.string.boot_start_connect_failed)
                )
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private suspend fun waitForAdbPort(cr: ContentResolver): Int = callbackFlow {
        setForegroundAsync(createForegroundInfo(
            applicationContext.getString(R.string.boot_start_discovering_port)
        ))

        val observer = Observer<Int> { port ->
            if (port > 0) {
                trySend(port)
            }
        }
        val adbMdns = AdbMdns(
            context = applicationContext,
            serviceType = AdbMdns.TLS_CONNECT,
            observer = observer
        )

        var awaitingAuth = false
        var timeoutJob: Job? = null
        var unlockReceiver: BroadcastReceiver? = null

        fun startDiscoveryWithTimeout() {
            adbMdns.start()
            timeoutJob?.cancel()
            timeoutJob = launch {
                delay(30_000L.milliseconds)
                close(TimeoutException("mDNS 发现超时"))
            }
        }

        fun handleAuth() {
            val km = applicationContext.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            if (km.isKeyguardLocked) {
                setForegroundAsync(createForegroundInfo(
                    applicationContext.getString(R.string.boot_start_waiting_unlock)
                ))
                val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
                unlockReceiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        if (intent.action == Intent.ACTION_USER_PRESENT) {
                            context.unregisterReceiver(this)
                            unlockReceiver = null
                            try { Settings.Global.putInt(cr, "adb_wifi_enabled", 1) } catch (_: Throwable) {}
                            // 2026-11-28：不能只依赖 settings 值变化触发 observer（值本来就是 1 时不会回调），
                            // 解锁后直接重新开始发现并重新计时，避免永久挂死。
                            startDiscoveryWithTimeout()
                        }
                    }
                }
                applicationContext.registerReceiver(unlockReceiver, filter)
            } else {
                awaitingAuth = true
            }
            // 2026-11-28：等待授权/解锁也必须有兜底超时，否则 callbackFlow 永不结束。
            timeoutJob?.cancel()
            timeoutJob = launch {
                delay(60_000L.milliseconds)
                close(TimeoutException("等待无线调试授权超时"))
            }
            adbMdns.stop()
        }

        val adbWifiObserver = object : ContentObserver(null) {
            override fun onChange(selfChange: Boolean) {
                when (Settings.Global.getInt(cr, "adb_wifi_enabled", 0)) {
                    0 -> {
                        if (awaitingAuth) {
                            close(SecurityException("无线调试网络未授权"))
                        } else {
                            handleAuth()
                        }
                    }
                    1 -> startDiscoveryWithTimeout()
                }
            }
        }

        Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
        cr.registerContentObserver(Settings.Global.getUriFor("adb_wifi_enabled"), false, adbWifiObserver)
        startDiscoveryWithTimeout()

        awaitClose {
            adbMdns.stop()
            timeoutJob?.cancel()
            cr.unregisterContentObserver(adbWifiObserver)
            unlockReceiver?.let { applicationContext.unregisterReceiver(it) }
        }
    }.first()

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return createForegroundInfo(
            applicationContext.getString(R.string.boot_start_enabling_wireless_adb)
        )
    }

    /**
     * 失败重试：限制次数 + 自动“关-开无线调试”（等价用户手动断开再配对），
     * 用完后不再无限重试，改为发一条可点击的“请重新配对”通知。
     */
    private suspend fun retryWithNotification(message: String): Result {
        val prefs = applicationContext.getSharedPreferences(PREFS_BOOT, Context.MODE_PRIVATE)
        val attempts = prefs.getInt(KEY_ATTEMPTS, 0) + 1
        prefs.edit().putInt(KEY_ATTEMPTS, attempts).apply()
        BootStartNotifications.showNotification(applicationContext, message)

        if (attempts >= MAX_AUTO_ATTEMPTS) {
            Log.w(TAG, "后台自动拉起已尝试 $attempts 次仍未成功，停止重试并提示重新配对")
            prefs.edit().remove(KEY_ATTEMPTS).apply()
            BootStartNotifications.showRepairNotification(applicationContext)
            FullDiagnostics.log("BOOT",
                "内置特权自动拉起 $attempts 次失败，已提示用户重新配对无线调试")
            return Result.failure()
        }

        // 第 2 次起自动关-开无线调试：与用户手动“断开无线调试再重新配对”等价，
        // 可刷新端口与 mDNS 广播，解决重启后端口/授权失效导致的 Binder 超时。
        if (attempts >= 2) {
            try {
                val cr = applicationContext.contentResolver
                Settings.Global.putInt(cr, "adb_wifi_enabled", 0)
                delay(1200.milliseconds)
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
                delay(1500.milliseconds)
                Log.i(TAG, "已自动重启无线调试（attempt=$attempts）")
            } catch (t: Throwable) {
                Log.w(TAG, "自动重启无线调试失败", t)
            }
        }
        return Result.retry()
    }

    private fun clearAttempts() {
        applicationContext.getSharedPreferences(PREFS_BOOT, Context.MODE_PRIVATE)
            .edit().remove(KEY_ATTEMPTS).apply()
    }

    private fun createForegroundInfo(message: String): ForegroundInfo {
        val notification = BootStartNotifications.buildStartingNotification(applicationContext, message)
        return if (atLeast34) {
            ForegroundInfo(
                BootStartNotifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else if (atLeast29) {
            ForegroundInfo(
                BootStartNotifications.NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            ForegroundInfo(
                BootStartNotifications.NOTIFICATION_ID,
                notification
            )
        }
    }
}
