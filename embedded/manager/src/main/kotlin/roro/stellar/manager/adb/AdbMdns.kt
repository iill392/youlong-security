package roro.stellar.manager.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.lifecycle.Observer
import roro.stellar.manager.compat.LocalNetwork
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.Executors

@RequiresApi(Build.VERSION_CODES.R)
class AdbMdns(
    context: Context,
    private val serviceType: String,
    private val observer: Observer<Int>,
    private val onMaxRefresh: (() -> Unit)? = null,
    private val onStatusUpdate: ((String) -> Unit)? = null,
    private val maxRefreshCount: Int = MAX_REFRESH_COUNT,
    private val onPermissionRequired: (() -> Unit)? = null
) {

    private val appContext: Context = context.applicationContext

    @Volatile
    private var registered = false
    @Volatile
    private var running = false
    @Volatile
    private var discoveryGeneration = 0
    @Volatile
    private var resolveGeneration = 0

    // 以下状态只在主线程迁移；NSD/executor 回调先投递回 mainHandler，再检查代际。
    private var pendingRestart = false
    private var startFailedRetryCount = 0
    private var refreshCount = 0
    private var serviceFound = false
    private var resolving = false
    private var resolveStartedAt = 0L
    private var serviceName: String? = null
    private var lastResolvedPort = 0
    private var pendingService: NsdServiceInfo? = null
    private var listener: DiscoveryListener? = null
    private val nsdManager: NsdManager = context.getSystemService(NsdManager::class.java)

    private var executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val resolveTimeoutRunnable = object : Runnable {
        override fun run() {
            if (!running || !resolving) return
            Log.w(TAG, "解析服务超时，作废旧代际并继续")
            resolveGeneration++
            resolving = false
            resolveNext()
        }
    }

    private val refreshRunnable = object : Runnable {
        override fun run() {
            if (!running) return
            if (serviceFound) return

            if (refreshCount >= maxRefreshCount) {
                Log.v(TAG, "搜索次数已达上限，自动停止")
                stop()
                onMaxRefresh?.invoke()
                return
            }

            if (registered && !pendingRestart && !serviceFound && !resolving) {
                refreshCount++
                Log.v(TAG, "刷新服务发现 (第${refreshCount}次刷新)")
                pendingRestart = true
                try {
                    listener?.let { nsdManager.stopServiceDiscovery(it) }
                } catch (e: Exception) {
                    Log.e(TAG, "停止服务发现失败", e)
                    pendingRestart = false
                }
            }

            mainHandler.postDelayed(this, CHECK_INTERVAL_MILLIS)
        }
    }

    fun start() {
        if (!isMainThread()) {
            mainHandler.post { start() }
            return
        }
        if (running) return
        if (!LocalNetwork.hasAccess(appContext)) {
            Log.w(TAG, "缺少 ACCESS_LOCAL_NETWORK 权限，停止服务发现")
            onPermissionRequired?.invoke()
            return
        }

        running = true
        discoveryGeneration++
        resolveGeneration++
        startFailedRetryCount = 0
        refreshCount = 0
        serviceFound = false
        resolving = false
        pendingRestart = false
        pendingService = null
        serviceName = null
        lastResolvedPort = 0
        mainHandler.removeCallbacks(resolveTimeoutRunnable)
        if (executor.isShutdown) {
            executor = Executors.newSingleThreadExecutor()
        }

        onStatusUpdate?.invoke("正在启动服务发现...")
        startDiscoveryInternal()
        mainHandler.postDelayed(refreshRunnable, INITIAL_DELAY_MILLIS)
    }

    private fun startDiscoveryInternal() {
        if (!running || registered) return
        try {
            val current = DiscoveryListener(this, discoveryGeneration)
            listener = current
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, current)
            Log.v(TAG, "启动服务发现: $serviceType")
        } catch (e: Exception) {
            Log.e(TAG, "启动服务发现失败", e)
            scheduleRetryStart()
        }
    }

    private fun scheduleRetryStart() {
        if (!running) return
        if (startFailedRetryCount >= MAX_START_RETRY) {
            Log.e(TAG, "启动服务发现重试次数已达上限")
            stop()
            onMaxRefresh?.invoke()
            return
        }
        startFailedRetryCount++
        Log.v(TAG, "将在 ${RETRY_DELAY_MILLIS}ms 后重试启动 (第 $startFailedRetryCount 次)")
        mainHandler.postDelayed({
            if (running && !registered) startDiscoveryInternal()
        }, RETRY_DELAY_MILLIS)
    }

    fun stop() {
        if (!isMainThread()) {
            mainHandler.post { stop() }
            return
        }
        if (!running) return
        running = false
        discoveryGeneration++
        resolveGeneration++
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.removeCallbacks(resolveTimeoutRunnable)
        if (registered) {
            try {
                listener?.let { nsdManager.stopServiceDiscovery(it) }
            } catch (e: Exception) {
                Log.e(TAG, "停止服务发现失败", e)
            }
        }
        listener = null
        registered = false
        pendingRestart = false
        resolving = false
        pendingService = null
    }

    fun destroy() {
        if (!isMainThread()) {
            mainHandler.post { destroy() }
            return
        }
        stop()
        executor.shutdownNow()
    }

    private fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    private fun onDiscoveryStart(generation: Int) {
        if (!running || generation != discoveryGeneration) return
        registered = true
        startFailedRetryCount = 0
    }

    private fun onDiscoveryStop(generation: Int) {
        if (generation != discoveryGeneration) return
        registered = false
        if (pendingRestart && running) {
            pendingRestart = false
            mainHandler.postDelayed({
                if (running && !registered && generation == discoveryGeneration) {
                    startDiscoveryInternal()
                }
            }, RESTART_DELAY_MILLIS)
        }
    }

    @Suppress("DEPRECATION")
    private fun onServiceFound(info: NsdServiceInfo, generation: Int) {
        mainHandler.post {
            if (!running || generation != discoveryGeneration) return@post
            if (isSelfInstance(info.serviceName)) {
                Log.v(TAG, "跳过自家 mDNS 实例: ${info.serviceName}")
                return@post
            }
            pendingService = info
            resolveNext()
        }
    }

    private fun isSelfInstance(name: String?): Boolean =
        isSelfAdvertisedInstance(name)

    private fun resolveNext() {
        if (!running || resolving) return
        val next = pendingService ?: return
        pendingService = null
        resolving = true
        resolveStartedAt = SystemClock.uptimeMillis()
        mainHandler.removeCallbacks(resolveTimeoutRunnable)
        mainHandler.postDelayed(resolveTimeoutRunnable, RESOLVE_TIMEOUT_MS)
        val generation = resolveGeneration
        try {
            nsdManager.resolveService(next, ResolveListener(this, generation))
        } catch (e: Exception) {
            Log.e(TAG, "发起服务解析失败", e)
            resolving = false
            mainHandler.removeCallbacks(resolveTimeoutRunnable)
            mainHandler.postDelayed({ resolveNext() }, RETRY_DELAY_MILLIS)
        }
    }

    @Suppress("DEPRECATION")
    private fun onServiceResolved(resolvedService: NsdServiceInfo, generation: Int) {
        mainHandler.post {
            if (!running || generation != resolveGeneration) return@post
            try {
                executor.execute {
            try {
                val isLocalService = NetworkInterface.getNetworkInterfaces()
                    .asSequence()
                    .any { networkInterface ->
                        networkInterface.inetAddresses
                            .asSequence()
                            .any { resolvedService.host.hostAddress == it.hostAddress }
                    }
                Log.v(TAG, "isLocalService=$isLocalService, running=$running")
                if (!isLocalService || !running || generation != resolveGeneration) return@execute

                val portAvailable = isPortAvailable(resolvedService.port)
                Log.v(TAG, "portAvailable=$portAvailable, port=${resolvedService.port}")
                mainHandler.post {
                    if (!running || generation != resolveGeneration) return@post
                    mainHandler.removeCallbacks(resolveTimeoutRunnable)
                    resolving = false
                    if (portAvailable) {
                        val newPort = resolvedService.port
                        val changed = !serviceFound || newPort != lastResolvedPort
                                || serviceName != resolvedService.serviceName
                        serviceFound = true
                        lastResolvedPort = newPort
                        serviceName = resolvedService.serviceName
                        if (changed) {
                            Log.i(TAG, "已发现服务端口 $newPort")
                            observer.onChanged(newPort)
                        }
                    } else {
                        Log.w(TAG, "解析出的端口未在监听: ${resolvedService.port}")
                    }
                    resolveNext()
                }
            } catch (e: Exception) {
                Log.e(TAG, "服务验证失败", e)
                mainHandler.post {
                    if (!running || generation != resolveGeneration) return@post
                    mainHandler.removeCallbacks(resolveTimeoutRunnable)
                    resolving = false
                    resolveNext()
                }
            }
                }
            } catch (e: Throwable) {
                Log.e(TAG, "投递服务验证失败", e)
                if (running && generation == resolveGeneration) {
                    mainHandler.removeCallbacks(resolveTimeoutRunnable)
                    resolving = false
                }
            }
        }
    }

    private fun handleServiceLost(lostName: String?, generation: Int) {
        if (!running || generation != discoveryGeneration
            || lostName == null || lostName != serviceName) return
        // NSD 的 lost 与 resolved 来自不同线程；统一在主线程换代，旧解析结果再晚到也不能复活旧端口。
        Log.i(TAG, "当前服务丢失，清空端口并恢复发现: $lostName")
        resolveGeneration++
        serviceFound = false
        serviceName = null
        resolving = false
        pendingService = null
        lastResolvedPort = 0
        mainHandler.removeCallbacks(refreshRunnable)
        mainHandler.removeCallbacks(resolveTimeoutRunnable)
        observer.onChanged(-1)
        if (running) mainHandler.postDelayed(refreshRunnable, CHECK_INTERVAL_MILLIS)
    }

    private fun onResolveFailed(generation: Int) {
        if (!running || generation != resolveGeneration) return
        mainHandler.removeCallbacks(resolveTimeoutRunnable)
        resolving = false
        resolveNext()
    }

    private fun isPortAvailable(port: Int) = try {
        ServerSocket().use {
            it.bind(InetSocketAddress("127.0.0.1", port), 1)
            false
        }
    } catch (_: IOException) {
        true
    }

    internal class DiscoveryListener(
        private val adbMdns: AdbMdns,
        private val generation: Int
    ) : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(serviceType: String) {
            Log.v(TAG, "发现已开始: $serviceType")
            adbMdns.mainHandler.post { adbMdns.onDiscoveryStart(generation) }
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.e(TAG, "开始发现失败: $serviceType, errorCode=$errorCode")
            adbMdns.mainHandler.post {
                if (!adbMdns.running || generation != adbMdns.discoveryGeneration) return@post
                adbMdns.registered = false
                adbMdns.scheduleRetryStart()
            }
        }

        override fun onDiscoveryStopped(serviceType: String) {
            Log.v(TAG, "发现已停止: $serviceType")
            adbMdns.mainHandler.post { adbMdns.onDiscoveryStop(generation) }
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            Log.e(TAG, "停止发现失败: $serviceType, errorCode=$errorCode")
            adbMdns.mainHandler.post {
                if (!adbMdns.running || generation != adbMdns.discoveryGeneration) return@post
                adbMdns.registered = false
                adbMdns.pendingRestart = false
                adbMdns.mainHandler.postDelayed({
                    if (adbMdns.running && !adbMdns.registered) adbMdns.startDiscoveryInternal()
                }, RESTART_DELAY_MILLIS)
            }
        }

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "发现服务: ${serviceInfo.serviceName}")
            adbMdns.onServiceFound(serviceInfo, generation)
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            Log.v(TAG, "服务丢失: ${serviceInfo.serviceName}")
            adbMdns.mainHandler.post { adbMdns.handleServiceLost(serviceInfo.serviceName, generation) }
        }
    }

    internal class ResolveListener(
        private val adbMdns: AdbMdns,
        private val generation: Int
    ) : NsdManager.ResolveListener {
        override fun onResolveFailed(nsdServiceInfo: NsdServiceInfo, i: Int) {
            Log.e(TAG, "解析服务失败: ${nsdServiceInfo.serviceName}, errorCode=$i")
            adbMdns.mainHandler.post { adbMdns.onResolveFailed(generation) }
        }

        override fun onServiceResolved(nsdServiceInfo: NsdServiceInfo) {
            Log.v(TAG, "解析服务成功: ${nsdServiceInfo.serviceName}, host=${nsdServiceInfo.host}, port=${nsdServiceInfo.port}")
            adbMdns.onServiceResolved(nsdServiceInfo, generation)
        }
    }

    companion object {
        const val TLS_CONNECT = "_adb-tls-connect._tcp"
        const val TLS_PAIRING = "_adb-tls-pairing._tcp"

        const val TAG = "AdbMdns"
        const val CHECK_INTERVAL_MILLIS = 500L
        const val INITIAL_DELAY_MILLIS = 2000L
        const val RESTART_DELAY_MILLIS = 100L
        const val RETRY_DELAY_MILLIS = 100L
        const val MAX_START_RETRY = 10
        const val MAX_REFRESH_COUNT = 100
        const val RESOLVE_TIMEOUT_MS = 5000L
    }
}
