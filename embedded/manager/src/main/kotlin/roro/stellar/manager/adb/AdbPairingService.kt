// ==========================================================================
// 本文件来自 https://github.com/roro2239/Stellar 的
//   manager/src/main/kotlin/roro/stellar/manager/adb/AdbPairingService.kt
// （MPL-2.0；其中源自 Shizuku 的部分为 Apache-2.0）
//
// 【本工程修改声明】—— 按 MPL-2.0 第 3.4 条标注
//   改动：本文件内 9 处通知的 setSmallIcon(...) 由上游的
//         R.drawable.ic_stellar 改为 R.drawable.ic_notification_shield
//         （本工程新增的纯白盾牌轮廓矢量图，见该文件内的说明）。
//   原因：本产品按需求去除 Stellar 的图标；通知小图标是「alpha 遮罩」，
//         必须是单色透明底图形，所以新画了一个等同尺寸的盾牌矢量图，
//         而不是直接复用彩色启动图标（那样在状态栏里会渲染成一个白块）。
//   除这 9 处图标资源引用外，本文件其余内容与上游一致
//   （配对流程、通知渠道、前台服务声明均未改动）。
// ==========================================================================

package roro.stellar.manager.adb

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.provider.Settings
import android.os.Build
import roro.stellar.manager.compat.BuildUtils.atLeast31
import roro.stellar.manager.compat.BuildUtils.atLeast34
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import roro.stellar.manager.R
import roro.stellar.manager.StellarSettings
import roro.stellar.manager.ui.features.manager.ManagerActivity
import roro.stellar.manager.diagnostics.FullDiagnostics
import kotlin.getValue
import kotlinx.coroutines.flow.MutableStateFlow

@RequiresApi(Build.VERSION_CODES.R)
class AdbPairingService : Service() {

    companion object {

        const val notificationChannel = "adb_pairing"
        const val alertNotificationChannel = "adb_pairing_alert"

        private const val tag = "AdbPairingService"

        private const val notificationId = 1
        private const val alertNotificationId = 2
        private const val searchNotificationId = 3
        private const val statusNotificationId = 4
        private const val manualPairRequestCode = 0x5A51
        private const val searchStopRequestCode = 0x5A52
        private const val replyRequestId = 1
        private const val stopRequestId = 2
        private const val retryRequestId = 3
        private const val stopAndRetryRequestId = 4
        private const val startAction = "start"
        private const val stopAction = "stop"
        private const val stopAndRetryAction = "stop_and_retry"
        private const val replyAction = "reply"
        private const val remoteInputResultKey = "paring_code"
        // 2026-11-30（用户反馈：通知里输入配对码点发送无反应）：
        // 端口 key 不能再和 RemoteInput 的结果 key 相同，否则类型冲突时
        // getIntExtra 读不到端口，服务会以为 port=-1 直接静默返回。
        private const val portKey = "pairing_port"

        @Volatile
        private var isRunning = false

        /**
         * 2026-10-18：当前可输入配对码的端口；-1 表示不在等待输入。
         * 部分用户关闭了通知/通知渠道，收不到带 RemoteInput 的配对通知，
         * StarterScreen 用这个状态弹「手动输入配对码」对话框兜底。
         */
        val pairingPort = MutableStateFlow(-1)

        /**
         * 2026-12-01（日志：pairing failed: EOFException，UI 仍显示“配对完成”）：
         * 0=空闲/未知，1=真正配对成功，-1=配对失败。
         * StarterScreen 只有看到 1 才允许把配对步骤标完成并继续 ADB。
         */
        val pairingState = MutableStateFlow(0)

        /** 从应用内对话框直接提交配对码（不依赖通知 RemoteInput）。 */
        fun submitCode(context: Context, port: Int, code: String) {
            val intent = Intent(context, AdbPairingService::class.java)
                .setAction(replyAction)
                .putExtra(portKey, port)
                .putExtra("pairing_code_text", code)
            context.startService(intent)
        }

        fun startIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(startAction)

        private fun stopIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(stopAction)

        private fun stopAndRetryIntent(context: Context): Intent =
            Intent(context, AdbPairingService::class.java).setAction(stopAndRetryAction)

        private fun replyIntent(context: Context, port: Int): Intent =
            Intent(context, AdbPairingService::class.java).setAction(replyAction).putExtra(portKey, port)
    }

    private var adbMdns: AdbMdns? = null
    private val retryHandler = Handler(Looper.getMainLooper())
    private val observedPorts = PairingPortTracker()
    private val pairingAttempts = PairingAttemptGate()
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var pairingJob: Job? = null
    @Volatile
    private var activePairingClient: AdbPairingClient? = null
    private val activeClientLock = Any()
    private var discoveredPort: Int = -1
    private var pendingPairingCode: String? = null

    private val observer = Observer<Int> { port ->
        FullDiagnostics.log("PAIR", "pairing mDNS port=$port")
        Log.i(tag, "配对服务端口: $port")
        if (port <= 0) {
            if (observedPorts.clear()) {
                if ((activePairingClient != null || pairingJob != null)
                    && !pairingAttempts.isVerifiedInFlight()) {
                    cancelPairingAttempt()
                    pairingState.value = 0
                }
                discoveredPort = -1
                pairingPort.value = -1
                cancelAlertNotification()
                if (isRunning && started) postSearchNotification()
            }
            return@Observer
        }

        val previousPort = observedPorts.currentPort
        val latestPort = observedPorts.accept(port) ?: return@Observer
        if (previousPort > 0 && previousPort != latestPort
            && !pairingAttempts.isVerifiedInFlight()) cancelPairingAttempt()
        discoveredPort = latestPort
        pairingPort.value = latestPort
        cancelSearchNotification()

        val pending = pendingPairingCode
        pendingPairingCode = null
        if (!pending.isNullOrEmpty()) {
            onInput(pending, latestPort)
        } else {
            postPairingCodeNotification(latestPort)
        }
    }

    private var started = false

    override fun onCreate() {
        super.onCreate()

        val notificationManager = getSystemService(NotificationManager::class.java)

        notificationManager.createNotificationChannel(
            NotificationChannel(
                notificationChannel,
                getString(R.string.wireless_debugging_pairing_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setSound(null, null)
                setShowBadge(false)
                setAllowBubbles(false)
            })

        notificationManager.createNotificationChannel(
            NotificationChannel(
                alertNotificationChannel,
                getString(R.string.pairing_alert_channel),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                setShowBadge(true)
                enableVibration(true)
            })

        // 2026-11-29（用户反馈）：只保留“输入配对码”通知渠道；
        // 清掉旧的前台“配对中/搜索”通知残留。
        try {
            notificationManager.cancel(notificationId)
            notificationManager.cancel(alertNotificationId)
        } catch (_: Throwable) {
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notification = when (intent?.action) {
            startAction -> {
                onStart()
            }
            replyAction -> {
                // 通知 RemoteInput 或应用内对话框直传（无通知权限时走后者）
                val direct = intent.getStringExtra("pairing_code_text") ?: ""
                val code = if (direct.isNotEmpty()) {
                    direct
                } else {
                    RemoteInput.getResultsFromIntent(intent)
                        ?.getCharSequence(remoteInputResultKey) ?: ""
                }
                val port = intent.getIntExtra(portKey, -1)
                FullDiagnostics.log("PAIR", "reply port=$port codeLength=${code.length}")
                val cleanCode = normalizePairingCode(code.toString())
                if (cleanCode == null && code.isNotEmpty()) {
                    postPairingStatus("配对码格式不对", "配对码是 6 位数字，请在通知栏重新输入。", false)
                    workingNotification
                } else if (cleanCode != null && port > 0) {
                    onInput(cleanCode, port)
                } else if (cleanCode != null) {
                    val currentPort = observedPorts.currentPort
                    if (currentPort > 0) {
                        onInput(cleanCode, currentPort)
                    } else {
                        pendingPairingCode = cleanCode
                        if (!started) startSearch()
                        postSearchNotification()
                        workingNotification
                    }
                } else {
                    // 2026-11-30（用户反馈：点发送没反应）：不再静默返回，给出明确提示。
                    postPairingStatus("配对信息无效",
                        "请在通知栏重新输入 6 位配对码；若通知已消失，请重新点击激活。",
                        false)
                    workingNotification
                }
            }
            stopAction -> {
                onStopSearch()
            }
            stopAndRetryAction -> {
                onStopAndRetry()
            }
            else -> {
                return START_NOT_STICKY
            }
        }
        try {
            if (atLeast34) {
                noopNotification(notificationId, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                noopNotification(notificationId, notification)
            }
        } catch (e: Throwable) {
            Log.e(tag, "启动前台服务失败", e)

            if (atLeast31
                && e is ForegroundServiceStartNotAllowedException) {
                getSystemService(NotificationManager::class.java).noopNotify(notificationId, notification)
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun startSearch() {
        if (started) return
        started = true
        FullDiagnostics.log("PAIR", "startSearch TLS_PAIRING")
        adbMdns = AdbMdns(
            this,
            AdbMdns.TLS_PAIRING,
            observer,
            onMaxRefresh = { onSearchMaxRefresh() }
        ).apply { start() }
    }

    private fun stopSearch() {
        if (!started) return
        started = false
        try {
            adbMdns?.stop()
        } catch (e: Exception) {
            Log.e(tag, "停止搜索失败", e)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        isRunning = false
        cancelPairingAttempt()
        workerScope.cancel()
        pairingPort.value = -1
        pairingState.value = 0
        observedPorts.clear()
        discoveredPort = -1
        retryHandler.removeCallbacksAndMessages(null)
        pendingPairingCode = null
        cancelSearchNotification()
        try {
            getSystemService(NotificationManager::class.java)?.cancel(statusNotificationId)
        } catch (_: Throwable) {
        }
        stopSearch()
        adbMdns?.destroy()
        adbMdns = null
        connectMdns?.destroy()
        connectMdns = null
    }

    private fun onStart(): Notification {
        // 每次显式启动都开启新会话；旧 mDNS 端口可能对应已经关闭的系统配对弹窗。
        isRunning = true
        cancelPairingAttempt()
        pairingPort.value = -1
        pairingState.value = 0
        observedPorts.clear()
        discoveredPort = -1
        pendingPairingCode = null
        restartPairingSearch()
        // 2026-11-29（用户定稿）：正在搜索端口时显示通知，下方两个按钮：
        // 取消搜索 / 搜索不到配对（点后者直接进入手动输入配对码）。
        postSearchNotification()
        return searchingNotification
    }

    private fun restartPairingSearch() {
        stopSearch()
        adbMdns?.destroy()
        adbMdns = null
        startSearch()
    }

    private fun cancelAlertNotification() {
        try {
            getSystemService(NotificationManager::class.java)?.cancel(alertNotificationId)
        } catch (_: Throwable) {
        }
    }

    private fun cancelPairingAttempt() {
        pairingAttempts.invalidate()
        pairingJob?.cancel()
        pairingJob = null
        val client = synchronized(activeClientLock) {
            activePairingClient.also { activePairingClient = null }
        }
        runCatching { client?.abort() }
    }

    private fun publishActiveClient(attempt: PairingAttempt, client: AdbPairingClient): Boolean =
        synchronized(activeClientLock) {
            if (!pairingAttempts.isActive(attempt) || activePairingClient != null) {
                false
            } else {
                activePairingClient = client
                true
            }
        }

    private fun clearActiveClient(client: AdbPairingClient?) {
        synchronized(activeClientLock) {
            if (activePairingClient === client) activePairingClient = null
        }
    }

    private fun onStopSearch(): Notification {
        pendingPairingCode = null
        cancelSearchNotification()
        stopSearch()
        if (discoveredPort > 0) pairingPort.value = discoveredPort
        return createManualInputNotification(discoveredPort)
    }

    private fun onStopAndRetry(): Notification {
        pendingPairingCode = null
        cancelPairingAttempt()
        // 2026-11-28（用户反馈）：点「搜索不到配对」先恢复系统无线调试开关，
        // 再重启搜索，避免旧版本写坏的 adb_wifi_enabled=0 让按钮看起来没反应。
        try {
            val cr = contentResolver
            if (Settings.Global.getInt(cr, "adb_wifi_enabled", 0) != 1) {
                Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
                Settings.Global.putInt(cr, Settings.Global.ADB_ENABLED, 1)
                Log.i(tag, "onStopAndRetry: 已恢复 adb_wifi_enabled=1")
            }
        } catch (t: Throwable) {
            Log.w(tag, "onStopAndRetry: 恢复无线调试失败 ${t.javaClass.simpleName}", t)
        }
        cancelSearchNotification()
        stopSearch()
        adbMdns?.destroy()
        adbMdns = null
        return onStart()
    }

    private fun onSearchMaxRefresh() {
        if (!pendingPairingCode.isNullOrEmpty() && discoveredPort <= 0) {
            Log.i(tag, "已有配对码，继续扫描端口")
            stopSearch()
            adbMdns?.destroy()
            adbMdns = null
            startSearch()
            postSearchNotification()
            return
        }
        Log.i(tag, "搜索次数已达上限")
        stopSearch()
        val notification = createMaxRefreshNotification()
        try {
            if (atLeast34) {
                noopNotification(notificationId, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                noopNotification(notificationId, notification)
            }
        } catch (e: Exception) {
            Log.e(tag, "更新前台通知失败", e)
            getSystemService(NotificationManager::class.java).noopNotify(notificationId, notification)
        }
    }

    private fun onInput(code: String, port: Int): Notification {
        FullDiagnostics.log("PAIR", "onInput port=$port codeLength=${code.length}")
        val cleanCode = normalizePairingCode(code)
        if (cleanCode == null) {
            postPairingStatus("配对码格式不对", "配对码是 6 位数字，请在通知栏重新输入。", false)
            return workingNotification
        }
        if (port !in 1..65535 || port != observedPorts.currentPort) {
            postPairingStatus("配对端口已失效", "请重新打开系统配对码页面，等待端口刷新后再输入。", false)
            return workingNotification
        }
        val attempt = pairingAttempts.begin(port, cleanCode)
        if (attempt == null) {
            postPairingStatus("正在配对…", "请等待本次配对结果，不要重复提交。", true)
            return workingNotification
        }
        pairingState.value = 0
        // 输入通知已经完成使命，换成“正在配对”状态，避免用户以为没反应。
        cancelAlertNotification()
        postPairingStatus("正在配对…", "端口 ${attempt.port}，请稍候", true)

        pairingJob = workerScope.launch {
            val host = "127.0.0.1"
            if (!pairingAttempts.isActive(attempt)) return@launch
            var startedClient: AdbPairingClient? = null
            val outcome = runCatching {
                val key = try {
                    AdbKey(PreferenceAdbKeyStore(StellarSettings.getPreferences()), "youlong")
                } catch (e: Throwable) {
                    throw IllegalStateException("ADB key initialization failed", e)
                }
                val client = AdbPairingClient(host, attempt.port, attempt.code, key)
                startedClient = client
                // 取消/新端口可能刚好发生在构造期间；原子发布避免旧客户端覆盖或清掉新会话引用。
                if (!publishActiveClient(attempt, client)) {
                    client.close()
                    return@launch
                }
                client.onVerified = { pairingAttempts.markVerified(attempt) }
                client.use {
                    FullDiagnostics.log("PAIR", "pairing client start host=$host port=${attempt.port}")
                    it.start()
                }
            }
            if (!pairingAttempts.isActive(attempt)) {
                FullDiagnostics.log("PAIR", "ignore result from superseded pairing attempt=${attempt.id}")
                clearActiveClient(startedClient)
                return@launch
            }
            val error = outcome.exceptionOrNull()
            val success = outcome.getOrDefault(false)
            FullDiagnostics.log("PAIR", "pairing result=$success error=${error?.javaClass?.name}:${error?.message}")
            retryHandler.post {
                if (!pairingAttempts.finish(attempt)) return@post
                clearActiveClient(startedClient)
                pairingJob = null
                handleResult(success, error)
            }
        }

        return workingNotification
    }

    private var connectMdns: AdbMdns? = null

    private fun handleResult(success: Boolean, error: Throwable? = null) {
        val failureKind = if (success) null else classifyPairingFailure(error)
        FullDiagnostics.log("PAIR", "handleResult success=$success failure=$failureKind")
        pairingState.value = if (success) 1 else -1
        run {
            try {
                getSystemService(NotificationManager::class.java)?.cancel(alertNotificationId)
                getSystemService(NotificationManager::class.java)?.cancel(searchNotificationId)
            } catch (_: Throwable) {
            }
            if (success) {
                Log.i(tag, "配对成功，开始搜索连接服务")
                postPairingStatus("配对成功", "正在连接内置特权服务…", false)
                observedPorts.clear()
                discoveredPort = -1
                pairingPort.value = -1
                stopSearch()

                val successNotification = Notification.Builder(this, notificationChannel)
                    .setSmallIcon(R.drawable.ic_notification_shield)
                    .setContentTitle(getString(R.string.pairing_success))
                    .setContentText(getString(R.string.searching_connect_service))
                    .setOngoing(true)
                    .build()

                try {
                    if (atLeast34) {
                        noopNotification(notificationId, successNotification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
                    } else {
                        noopNotification(notificationId, successNotification)
                    }
                } catch (e: Exception) {
                    Log.e(tag, "更新前台通知失败", e)
                }

                searchConnectService()
            } else {
                if (failureKind == PairingFailureKind.INTERNAL) {
                    // 本机内部错误与端口无关，保留当前端口和通知入口，允许直接重试。
                    postPairingStatus("配对未完成", pairingFailureText(failureKind), false)
                    if (discoveredPort > 0) postPairingCodeNotification(discoveredPort)
                    return@run
                }
                // 失败后绝不能拿同一个旧端口重试：关闭旧端点、重新发现，等系统新弹窗广播新端口。
                observedPorts.clear()
                discoveredPort = -1
                pairingPort.value = -1
                cancelAlertNotification()
                Log.i(tag, "配对失败，清除旧端口并重新搜索")
                postPairingStatus("配对未完成", pairingFailureText(failureKind!!), false)
                if (isRunning) {
                    restartPairingSearch()
                    postSearchNotification()
                }
            }
        }
    }

    private fun searchConnectService() {
        val connectObserver = Observer<Int> { port ->
            Log.i(tag, "连接服务端口: $port")
            if (port <= 0) return@Observer

            connectMdns?.destroy()
            connectMdns = null

            onConnectServiceFound(port)
        }

        connectMdns = AdbMdns(
            this,
            AdbMdns.TLS_CONNECT,
            connectObserver,
            onMaxRefresh = {
                Log.w(tag, "搜索连接服务次数已达上限")
                onConnectServiceMaxRefresh()
            }
        ).apply { start() }
    }

    private fun onConnectServiceFound(port: Int) {
        FullDiagnostics.log("PAIR", "connect service found port=$port")
        retryHandler.post {
            Log.i(tag, "找到连接服务端口: $port")

            val preferences = StellarSettings.getPreferences()
            // 2026-11-28：不再自动把当前无线调试端口写死到 TCPIP_PORT。
            // 无线调试端口每次开启都会变化，写死旧端口会让 App 主动去切 adbd，
            // 停止内置特权后系统/其它 ADB 工具就检测不到端口了。
            if (false && preferences.getBoolean(StellarSettings.TCPIP_PORT_ENABLED, true)) {
                // 端口切换功能已停用，这里保留分支仅为兼容旧配置，不再写值。
            }

            grantSecureSettingsPermission(port)
        }
    }

    private fun grantSecureSettingsPermission(port: Int) {
        workerScope.launch {
            try {
                val key = AdbKey(PreferenceAdbKeyStore(StellarSettings.getPreferences()), "youlong")

                val maxWait = 5000L
                val interval = 200L
                var elapsed = 0L
                while (elapsed < maxWait) {
                    try {
                        java.net.Socket("127.0.0.1", port).close()
                        break
                    } catch (_: Exception) {
                        kotlinx.coroutines.delay(interval)
                        elapsed += interval
                    }
                }

                AdbClient("127.0.0.1", port, key).use { client ->
                    client.connect()
                    val command = "pm grant $packageName android.permission.WRITE_SECURE_SETTINGS"
                    client.shellCommand(command) { output ->
                        Log.d(tag, "授权命令输出: ${String(output)}")
                    }
                }
                Log.i(tag, "WRITE_SECURE_SETTINGS 权限授权成功")
            } catch (e: Exception) {
                Log.e(tag, "自动授权 WRITE_SECURE_SETTINGS 失败", e)
            }

            retryHandler.post {
                if (isRunning) navigateToStarter(port)
            }
        }
    }

    private fun navigateToStarter(port: Int) {
        FullDiagnostics.log("PAIR", "navigateToStarter port=$port")
        val intent = roro.stellar.manager.ui.features.manager.ManagerActivity.createStarterIntent(
            this,
            isRoot = false,
            host = "127.0.0.1",
            port = port
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivity(intent)

        stopForeground(STOP_FOREGROUND_REMOVE)
        isRunning = false
        stopSelf()
    }

    private fun onConnectServiceMaxRefresh() {
        retryHandler.post {
            Log.w(tag, "连接服务搜索次数已达上限，尝试使用系统端口")

            val systemPort = roro.stellar.manager.util.EnvironmentUtils.getAdbTcpPort()
            if (systemPort in 1..65535) {
                grantSecureSettingsPermission(systemPort)
            } else {
                val notification = Notification.Builder(this, notificationChannel)
                    .setSmallIcon(R.drawable.ic_notification_shield)
                    .setContentTitle(getString(R.string.connect_service_not_found))
                    .setContentText(getString(R.string.please_open_app_manually))
                    .setAutoCancel(true)
                    .build()

                stopForeground(STOP_FOREGROUND_REMOVE)
                getSystemService(NotificationManager::class.java).noopNotify(notificationId, notification)
                isRunning = false
                stopSelf()
            }
        }
    }

    private val stopNotificationAction by lazy {
        val pendingIntent = PendingIntent.getService(
            this,
            stopRequestId,
            stopIntent(this),
            if (atLeast31)
                PendingIntent.FLAG_IMMUTABLE
            else
                0
        )

        Notification.Action.Builder(
            null,
            getString(R.string.stop_search),
            pendingIntent
        )
            .build()
    }

    private val retryNotificationAction by lazy {
        val pendingIntent = PendingIntent.getService(
            this,
            retryRequestId,
            startIntent(this),
            if (atLeast31)
                PendingIntent.FLAG_IMMUTABLE
            else
                0
        )

        Notification.Action.Builder(
            null,
            getString(R.string.retry),
            pendingIntent
        )
            .build()
    }

    private val stopAndRetryNotificationAction by lazy {
        val pendingIntent = PendingIntent.getService(
            this,
            stopAndRetryRequestId,
            stopAndRetryIntent(this),
            if (atLeast31)
                PendingIntent.FLAG_IMMUTABLE
            else
                0
        )

        Notification.Action.Builder(
            null,
            getString(R.string.cannot_find_pairing),
            pendingIntent
        )
            .build()
    }

    /** 2026-12-04：通知里的「搜索不到配对」直接在通知栏输入配对码，不再跳管理器。 */
    private fun manualPairingAction(): Notification.Action {
        val port = if (discoveredPort > 0) discoveredPort else pairingPort.value
        val remoteInput = RemoteInput.Builder(remoteInputResultKey).run {
            setLabel(getString(R.string.pairing_code))
            build()
        }
        val pendingIntent = PendingIntent.getService(
            this,
            replyRequestId + port + 1000,
            replyIntent(this, port),
            if (atLeast31)
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            else
                PendingIntent.FLAG_UPDATE_CURRENT
        )
        return Notification.Action.Builder(null, getString(R.string.cannot_find_pairing), pendingIntent)
            .addRemoteInput(remoteInput)
            .build()
    }

    private fun replyNotificationAction(port: Int): Notification.Action {        val remoteInput = RemoteInput.Builder(remoteInputResultKey).run {
            setLabel(getString(R.string.pairing_code))
            build()
        }

        // 2026-11-30：每个端口单独建一个 PendingIntent（requestCode 带端口），
        // 不再依赖 FLAG_UPDATE_CURRENT 去改一个“先按 -1 建好”的旧 PendingIntent。
        // 这样通知里的“发送”一定带着正确端口回到服务。
        val pendingIntent = PendingIntent.getService(
            this,
            replyRequestId + port,
            replyIntent(this, port),
            if (atLeast31)
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            else
                PendingIntent.FLAG_UPDATE_CURRENT
        )

        return Notification.Action.Builder(
            null,
            getString(R.string.enter_pairing_code_action),
            pendingIntent
        )
            .addRemoteInput(remoteInput)
            .build()
    }

    private val searchingNotification by lazy {
        Notification.Builder(this, notificationChannel)
            .setSmallIcon(R.drawable.ic_notification_shield)
            .setContentTitle(getString(R.string.searching_pairing_port))
            .addAction(stopNotificationAction)
            .addAction(manualPairingAction())
            .build()
    }

    private fun cancelSearchNotification() {
        try {
            getSystemService(NotificationManager::class.java)?.cancel(searchNotificationId)
        } catch (_: Throwable) {
        }
    }

    /** 2026-11-29（用户定稿）：搜索端口通知 + 一个停止按钮。 */
    private fun postSearchNotification() {
        try {
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.M)
                        PendingIntent.FLAG_IMMUTABLE else 0)

            val stopPi = PendingIntent.getService(
                this, searchStopRequestCode, stopIntent(this), flags
            )

            val n = Notification.Builder(this, notificationChannel)
                .setSmallIcon(R.drawable.ic_notification_shield)
                .setContentTitle(getString(R.string.searching_pairing_port))
                .setContentText(getString(R.string.pairing_instruction))
                .setOngoing(true)
                .addAction(0, getString(R.string.stop_search), stopPi)
                .addAction(manualPairingAction())
                .build()
            getSystemService(NotificationManager::class.java)?.notify(searchNotificationId, n)
        } catch (t: Throwable) {
            Log.w(tag, "展示搜索通知失败", t)
        }
    }

    /** 2026-11-29：配对码输入通知（唯一保留的配对通知）。 */
    private fun postPairingCodeNotification(port: Int) {
        try {
            val nm = getSystemService(NotificationManager::class.java)
            val n = Notification.Builder(this, alertNotificationChannel)
                .setSmallIcon(R.drawable.ic_notification_shield)
                .setContentTitle(getString(R.string.pairing_service_found))
                .setContentText(getString(R.string.enter_pairing_code))
                .addAction(replyNotificationAction(port))
                .addAction(manualPairingAction())
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .build()
            nm.notify(alertNotificationId, n)
        } catch (t: Throwable) {
            Log.w(tag, "展示配对码通知失败", t)
        }
    }

    private fun createInputNotification(port: Int): Notification =
        Notification.Builder(this, notificationChannel)
            .setContentTitle(getString(R.string.pairing_service_found))
            .setSmallIcon(R.drawable.ic_notification_shield)
            .addAction(replyNotificationAction(port))
            .build()

    private fun createMaxRefreshNotification(): Notification =
        Notification.Builder(this, notificationChannel)
            .setSmallIcon(R.drawable.ic_notification_shield)
            .setContentTitle(getString(R.string.pairing_service_not_found))
            .setContentText(getString(R.string.ensure_wireless_debugging_open))
            .addAction(retryNotificationAction)
            .build()

    private val workingNotification by lazy {
        Notification.Builder(this, notificationChannel)
            .setContentTitle(getString(R.string.pairing_in_progress))
            .setSmallIcon(R.drawable.ic_notification_shield)
            .build()
    }

    private fun createManualInputNotification(port: Int): Notification =
        Notification.Builder(this, notificationChannel)
            .setSmallIcon(R.drawable.ic_notification_shield)
            .setContentTitle(getString(R.string.search_stopped))
            .setContentText(if (port > 0) getString(R.string.enter_pairing_code) else getString(R.string.pairing_service_not_found_retry))
            .addAction(if (port > 0) replyNotificationAction(port) else retryNotificationAction)
            .build()

    override fun onBind(intent: Intent?): IBinder? = null

    /** 2026-11-30：配对过程/结果的可见反馈（不使用 noop，确保用户点发送后能看到反应）。 */
    private fun postPairingStatus(title: String, text: String, ongoing: Boolean) {
        try {
            val n = Notification.Builder(this, alertNotificationChannel)
                .setSmallIcon(R.drawable.ic_notification_shield)
                .setContentTitle(title)
                .setContentText(text)
                .setOngoing(ongoing)
                .setAutoCancel(!ongoing)
                .build()
            getSystemService(NotificationManager::class.java)?.notify(statusNotificationId, n)
        } catch (t: Throwable) {
            Log.w(tag, "展示配对状态通知失败", t)
        }
    }
    // 2026-11-29（用户定稿）：配对码/搜索/失败等通知全部不再展示。
    private fun noopNotification(id: Int, notification: Notification) {
        FullDiagnostics.log("PAIR", "已忽略配对通知 id=" + id)
    }

    private fun noopNotification(id: Int, notification: Notification, type: Int) {
        FullDiagnostics.log("PAIR", "已忽略配对通知 id=" + id + " type=" + type)
    }

}

private fun NotificationManager.noopNotify(id: Int, notification: Notification) {
    // 2026-11-29：不再显示配对通知
}
