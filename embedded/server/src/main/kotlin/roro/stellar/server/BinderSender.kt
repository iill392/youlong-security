package roro.stellar.server

import android.app.ActivityManagerHidden
import android.app.ActivityManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.RemoteException
import android.text.TextUtils
import rikka.hidden.compat.ActivityManagerApis
import rikka.hidden.compat.PackageManagerApis
import rikka.hidden.compat.adapter.ProcessObserverAdapter
import rikka.hidden.compat.adapter.UidObserverAdapter
import roro.stellar.StellarApiConstants.PERMISSION_KEY
import roro.stellar.StellarApiConstants.PERMISSION_STELLAR
import roro.stellar.server.ServerConstants.MANAGER_APPLICATION_ID
import roro.stellar.server.binder.BinderDistributor
import roro.stellar.server.bootstrap.ServerFullLog
import roro.stellar.server.ktx.mainHandler
import roro.stellar.server.shizuku.ShizukuApiConstants
import roro.stellar.server.util.Logger
import roro.stellar.server.util.PackageManagerCompat
import roro.stellar.server.util.ProviderDiscovery
import roro.stellar.server.util.UserHandleCompat.PER_USER_RANGE
import java.io.File
import kotlin.system.exitProcess

object BinderSender {
    private val LOGGER = Logger("BinderSender")
    private var stellarService: StellarService? = null
    private var initialManagerUid: Int = -1

    private const val SHIZUKU_MANAGER_PERMISSION = "moe.shizuku.manager.permission.MANAGER"

    @Throws(RemoteException::class)
    private fun sendBinder(uid: Int, pid: Int) {
        val packages = PackageManagerApis.getPackagesForUidNoThrow(uid)
        if (packages.isEmpty()) {
            LOGGER.w("sendBinder：uid=%d 没有关联包名", uid)
            return
        }

        LOGGER.i("sendBinder：准备向 uid=%d, pid=%d 发送 Binder，packages=%s", uid, pid, TextUtils.join(", ", packages))

        val userId = uid / PER_USER_RANGE
        for (packageName in packages) {
            try {
                val pi = PackageManagerCompat.getPackageInfo(
                    packageName,
                    (PackageManager.GET_META_DATA or PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS).toLong(),
                    userId
                )

                if (pi == null) {
                    LOGGER.w("sendBinder：无法获取包信息：%s", packageName)
                    continue
                }

                if (pi.applicationInfo == null) {
                    LOGGER.w("sendBinder：applicationInfo 为 null：%s", packageName)
                    continue
                }

                if (pi.packageName == MANAGER_APPLICATION_ID) {
                    LOGGER.i("sendBinder：向管理器发送 Binder：%s", packageName)
                    ServerFullLog.log("BINDER", "sendBinderToManager package=$packageName uid=$uid pid=$pid")
                    BinderDistributor.sendBinderToManager(stellarService, userId)
                    ServerFullLog.log("BINDER", "sendBinderToManager returned package=$packageName")
                    return
                }

                val hasStellarProvider = ProviderDiscovery.hasStellarProvider(pi)
                val hasShizukuProvider = ProviderDiscovery.hasShizukuProvider(pi)
                val metaData = pi.applicationInfo!!.metaData
                if (metaData != null) {
                    val permissions = metaData.getString(PERMISSION_KEY, "")
                    val declaredPermissions = permissions.split(",").map { it.trim() }
                    if (declaredPermissions.contains(PERMISSION_STELLAR) || hasStellarProvider) {
                        LOGGER.i("sendBinder：向用户应用发送 Stellar Binder：%s", packageName)
                        val sent = BinderDistributor.sendBinderToUserApp(stellarService, packageName, userId)
                        if (sent) return
                        LOGGER.w("sendBinder：向 %s 发送 Stellar Binder 失败，继续尝试同 UID 的其他包", packageName)
                        continue
                    }

                    val shizukuSupport =
                        metaData.getBoolean(ShizukuApiConstants.META_DATA_KEY, false) ||
                            metaData.getString(ShizukuApiConstants.META_DATA_KEY)
                                ?.equals("true", ignoreCase = true) == true ||
                            hasShizukuProvider

                    if (shizukuSupport) {
                        // 2026-11-08（回滚）：把兼容 Binder 推给 Shizuku 管理器会让它白屏
                        // （管理器拿到我们的 Stub 后调不通若干接口，Compose 界面直接空掉）。
                        // 在兼容层补齐之前，管理器这一跳不推，恢复原来的行为。
                        if (pi.requestedPermissions?.contains(SHIZUKU_MANAGER_PERMISSION) == true) {
                            LOGGER.i("sendBinder：跳过 Shizuku 管理器（避免其界面异常）：%s", packageName)
                            continue
                        }

                        LOGGER.i("sendBinder：向应用发送 Shizuku Binder：%s", packageName)
                        val sent = BinderDistributor.sendShizukuBinderToUserApp(
                            stellarService?.shizukuServiceIntercept,
                            packageName,
                            userId
                        )
                        if (sent) return
                        LOGGER.w("sendBinder：向 %s 发送 Shizuku Binder 失败，继续尝试同 UID 的其他包", packageName)
                        continue
                    }

                    LOGGER.d("sendBinder：包 %s 的 meta-data 未声明 Stellar/Shizuku 支持", packageName)
                } else {
                    if (hasStellarProvider) {
                        LOGGER.i("sendBinder：通过 Provider 向用户应用发送 Stellar Binder：%s", packageName)
                        val sent = BinderDistributor.sendBinderToUserApp(stellarService, packageName, userId)
                        if (sent) return
                        LOGGER.w("sendBinder：向 %s 发送 Stellar Binder 失败，继续尝试同 UID 的其他包", packageName)
                        continue
                    }

                    if (hasShizukuProvider) {
                        if (pi.requestedPermissions?.contains(SHIZUKU_MANAGER_PERMISSION) == true) {
                            LOGGER.i("sendBinder：跳过 Shizuku 管理器：%s", packageName)
                            continue
                        }

                        LOGGER.i("sendBinder：通过 Provider 向应用发送 Shizuku Binder：%s", packageName)
                        val sent = BinderDistributor.sendShizukuBinderToUserApp(
                            stellarService?.shizukuServiceIntercept,
                            packageName,
                            userId
                        )
                        if (sent) return
                        LOGGER.w("sendBinder：向 %s 发送 Shizuku Binder 失败，继续尝试同 UID 的其他包", packageName)
                        continue
                    }

                    LOGGER.d("sendBinder：包 %s 没有 meta-data，也未发现兼容 Provider，跳过", packageName)
                }
            } catch (t: Throwable) {
                LOGGER.e(t, "sendBinder：处理包 %s 时异常，继续下一个包", packageName)
            }
        }

        LOGGER.w("sendBinder：uid=%d 的所有包都不满足条件，未发送 Binder", uid)
    }

    private fun isManagerUid(uid: Int): Boolean =
        initialManagerUid != -1 && initialManagerUid == uid

    /**
     * 2026-11-30：管理器进程是否还在运行（按 uid 扫 /proc，不依赖 AMS 可见性）。
     * 只用于周期补投：进程不在时不主动拉起 App，避免凭空唤醒。
     */
    fun isManagerProcessRunning(): Boolean {
        val managerUid = try {
            if (initialManagerUid != -1) initialManagerUid else {
                PackageManagerCompat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0)?.uid ?: -1
            }
        } catch (_: Throwable) {
            -1
        }
        if (managerUid < 0) return false
        val proc = File("/proc")
        val entries = proc.listFiles() ?: return false
        for (entry in entries) {
            if (!entry.name.all { it.isDigit() }) continue
            try {
                val status = File(entry, "status")
                if (!status.isFile) continue
                status.useLines { lines ->
                    for (line in lines) {
                        if (!line.startsWith("Uid:")) continue
                        val uids = line.substringAfter("Uid:").trim().split(Regex("\\s+"))
                        return uids.any { it.toIntOrNull() == managerUid }
                    }
                }
            } catch (_: Throwable) {
            }
        }
        return false
    }

    fun register(stellarService: StellarService?) {        BinderSender.stellarService = stellarService

        val ai = PackageManagerCompat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0)
        if (ai != null) {
            initialManagerUid = ai.uid
            LOGGER.i("初始管理器 UID：%d", initialManagerUid)
        }

        try {
            ActivityManagerApis.registerProcessObserver(ProcessObserver())
        } catch (tr: Throwable) {
            LOGGER.e(tr, "注册进程观察者失败")
        }

        if (Build.VERSION.SDK_INT >= 26) {
            var flags =
                ActivityManagerHidden.UID_OBSERVER_GONE or ActivityManagerHidden.UID_OBSERVER_IDLE or ActivityManagerHidden.UID_OBSERVER_ACTIVE
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                flags = flags or ActivityManagerHidden.UID_OBSERVER_CACHED
            }
            try {
                ActivityManagerApis.registerUidObserver(
                    UidObserver(),
                    flags,
                    ActivityManagerHidden.PROCESS_STATE_UNKNOWN,
                    null
                )
            } catch (tr: Throwable) {
                LOGGER.e(tr, "注册 UID 观察者失败")
            }
        }
    }

    fun sendBinderToAuthorizedRunningClients(configManager: ConfigManager) {
        val runningProcesses = getRunningAppProcesses()
        if (runningProcesses.isEmpty()) {
            LOGGER.w("启动补发 Binder：未获取到正在运行的进程")
            return
        }

        val handledUids = HashSet<Int>()
        for (process in runningProcesses) {
            val uid = process.uid
            if (!handledUids.add(uid)) continue

            val entry = configManager.find(uid) ?: continue
            if (entry.permissions.none { it.value == ConfigManager.FLAG_GRANTED }) {
                LOGGER.v("启动补发 Binder：跳过未授权 uid=%d，process=%s", uid, process.processName)
                continue
            }

            try {
                LOGGER.i(
                    "启动补发 Binder：向已运行且已授权的 uid=%d 发送 Binder，process=%s",
                    uid,
                    process.processName
                )
                sendBinder(uid, process.pid)
            } catch (tr: Throwable) {
                LOGGER.w(tr, "启动补发 Binder：uid=%d 发送失败", uid)
            }
        }
    }

    /**
     * 2026-10-30（用户需求）：接管 Shizuku 兼容层。
     *
     * Shizuku 客户端在进程启动后，由 shell/root 服务端通过其 `${packageName}.shizuku`
     * Provider 投递 Binder。只要原 Shizuku 服务还活着，客户端 ShizukuProvider 会
     * 以 `Shizuku.pingBinder()` 为真而忽略我们的投递；因此我们的服务启动并结束
     * shizuku_server 后，必须主动给所有声明了 `.shizuku` Provider 的应用补投一次
     * 自己的兼容 Binder，让这些应用改走本产品。
     */
    fun sendShizukuBinderToAllInstalled() {
        val service = stellarService?.shizukuServiceIntercept ?: run {
            LOGGER.w("Shizuku 接管：Shizuku 兼容服务尚未就绪，跳过补投")
            return
        }
        // 2026-11-08（白屏根因，已回滚这一段）：绝对不能把我们的兼容 Binder 投给
        // Shizuku 管理器——它一打开就要调 getApplications / getManagers /
        // getLatestConfig 这些管理接口，我们这份 Stub 没实现，界面直接白屏。
        // 设计定稿：**管理器只连真 shizuku_server，我们的 proxy 只给第三方客户端**。
        LOGGER.i("Shizuku 补投：管理器保持真服务端，只向客户端投递兼容 Binder")
        val flags = (PackageManager.GET_PROVIDERS or PackageManager.GET_PERMISSIONS).toLong()
        val packages = PackageManagerCompat.getInstalledPackagesNoThrow(flags, 0)
        var total = 0
        var sent = 0
        for (pi in packages) {
            if (pi == null) continue
            val packageName = pi.packageName ?: continue
            if (packageName == MANAGER_APPLICATION_ID) continue
            if (pi.requestedPermissions?.contains(SHIZUKU_MANAGER_PERMISSION) == true) {
                // Shizuku 管理器自身不能接管
                continue
            }
            if (!ProviderDiscovery.hasShizukuProvider(pi)) continue
            total++
            try {
                if (BinderDistributor.sendShizukuBinderToUserApp(service, packageName, 0)) {
                    sent++
                }
            } catch (tr: Throwable) {
                LOGGER.w(tr, "Shizuku 接管：向 %s 补投失败", packageName)
            }
        }
        LOGGER.i("Shizuku 接管：补投完成，目标=%d，成功=%d", total, sent)
    }

    @Suppress("UNCHECKED_CAST")
    private fun getRunningAppProcesses(): List<ActivityManager.RunningAppProcessInfo> {
        return try {
            val service = ActivityManager::class.java
                .getDeclaredMethod("getService")
                .invoke(null)
            val method = service.javaClass.methods.firstOrNull {
                it.name == "getRunningAppProcesses" && it.parameterTypes.isEmpty()
            } ?: return emptyList()
            method.invoke(service) as? List<ActivityManager.RunningAppProcessInfo> ?: emptyList()
        } catch (tr: Throwable) {
            LOGGER.w(tr, "启动补发 Binder：获取正在运行的进程失败")
            emptyList()
        }
    }

    private class ProcessObserver : ProcessObserverAdapter() {
        @Throws(RemoteException::class)
        override fun onForegroundActivitiesChanged(
            pid: Int,
            uid: Int,
            foregroundActivities: Boolean
        ) {
            LOGGER.d(
                "前台 Activity 状态变化：pid=%d，uid=%d，foregroundActivities=%s",
                pid,
                uid,
                foregroundActivities.toString()
            )

            synchronized(PID_LIST) {
                if (PID_LIST.contains(pid) || !foregroundActivities) {
                    return
                }
                PID_LIST.add(pid)
            }

            sendBinder(uid, pid)
        }

        override fun onProcessDied(pid: Int, uid: Int) {
            LOGGER.d("进程死亡：pid=%d，uid=%d", pid, uid)

            synchronized(PID_LIST) {
                PID_LIST.remove(pid)
            }
        }

        @Throws(RemoteException::class)
        override fun onProcessStateChanged(pid: Int, uid: Int, procState: Int) {
            LOGGER.d("进程状态变化：pid=%d，uid=%d，procState=%d", pid, uid, procState)

            synchronized(PID_LIST) {
                if (PID_LIST.contains(pid)) {
                    return
                }
                PID_LIST.add(pid)
            }

            sendBinder(uid, pid)
        }

        companion object {
            private val PID_LIST: MutableList<Int> = ArrayList()
        }
    }

    private class UidObserver : UidObserverAdapter() {
        @Throws(RemoteException::class)
        override fun onUidActive(uid: Int) {
            LOGGER.i("UID 变为 active：uid=%d", uid)

            if (stellarService?.permissionEnforcer?.isManager(
                    roro.stellar.server.communication.CallerContext(uid, 0)
                ) == true
            ) {
                LOGGER.i("检测到管理器 UID active，延迟 500ms 后发送 Binder")
                mainHandler.postDelayed({
                    uidStarts(uid)
                }, 500)
            } else {
                uidStarts(uid)
            }
        }

        @Throws(RemoteException::class)
        override fun onUidCachedChanged(uid: Int, cached: Boolean) {
            LOGGER.i("UID cached 状态变化：uid=%d，cached=%s", uid, cached.toString())

            if (!cached) {
                uidStarts(uid)
            }
        }

        @Throws(RemoteException::class)
        override fun onUidIdle(uid: Int, disabled: Boolean) {
            LOGGER.i("UID idle：uid=%d，disabled=%s", uid, disabled.toString())

            uidStarts(uid)
        }

        @Throws(RemoteException::class)
        override fun onUidGone(uid: Int, disabled: Boolean) {
            LOGGER.i("UID gone：uid=%d，disabled=%s，应用可能已停止或卸载", uid, disabled.toString())

            uidGone(uid)

            if (stellarService?.permissionEnforcer?.isManager(
                    roro.stellar.server.communication.CallerContext(uid, 0)
                ) == true
            ) {
                LOGGER.w("检测到管理器 UID gone，检查管理器是否仍然安装")
                mainHandler.postDelayed({
                    // 2026-11-30：PM 一次返回 null 不代表已卸载（更新/系统忙都会）。
                    // 连续确认 3 次都查不到才退出。
                    var ai = PackageManagerCompat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0)
                    var retries = 0
                    // 2026-12-06：MIUI/系统繁忙时 PM 可能连续返回 null，不能 3 次就判卸载。
                    while (ai == null && retries < 10) {
                        retries++
                        try {
                            Thread.sleep(1000)
                        } catch (_: InterruptedException) {
                            break
                        }
                        ai = PackageManagerCompat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0)
                    }
                    if (ai == null) {
                        LOGGER.w("管理器应用已卸载（确认 10 次），退出服务")
                        ServerFullLog.log("BINDER", "manager app confirmed uninstalled, exit")
                        exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
                    } else {
                        LOGGER.i("管理器应用仍然存在，可能只是进程终止")
                    }
                }, 2000)
            }
        }

        @Throws(RemoteException::class)
        fun uidStarts(uid: Int) {
            // 2026-12-12：UidObserver 的 active/cached/idle 回环会把这里刷爆——
            // sendBinder 调 Provider 又触发 UID 状态变化，真机上 2ms 一次、日志被
            // “Single process limit 50/s”截断，还会挤占 Binder 线程，导致 App 的
            // newProcess 迟迟排不上队（更新后探针心跳卡死就是这个窗口）。
            // 每 uid 最多 1 秒投一次；管理器进程不在时直接跳过，等 active 再投。
            val now = System.currentTimeMillis()
            synchronized(UID_SEND_LOCK) {
                val last = UID_LAST_SEND[uid] ?: 0L
                if (now - last < 1000L) return
                UID_LAST_SEND[uid] = now
            }
            if (BinderSender.isManagerUid(uid) && !BinderSender.isManagerProcessRunning()) {
                return
            }

            // 2026-11-30（用户反馈“总是掉特权”）：原来 UID 已在列表里就直接 return。
            // App 有独立 :guard 进程，主进程被杀时 UID 不一定会 gone；主进程重启后
            // 这里的去重会让服务端不再投 Binder，表现为服务端活着但 App 永远连不上。
            // 现在每次 active/cached/idle 事件都真正尝试投递一次（sendBinder 本身按包去重）。
            synchronized(UID_LIST) {
                if (!UID_LIST.contains(uid)) {
                    UID_LIST.add(uid)
                    LOGGER.v("UID %d 启动", uid)
                } else {
                    LOGGER.v("UID %d 已记录，重新补投一次 Binder", uid)
                }
            }

            if (initialManagerUid != -1) {
                val ai = PackageManagerCompat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0)
                if (ai != null && ai.uid != initialManagerUid) {
                    LOGGER.w("检测到管理器 UID 变化：%d -> %d，退出服务", initialManagerUid, ai.uid)
                    exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
                }
            }

            sendBinder(uid, -1)
        }

        fun uidGone(uid: Int) {
            synchronized(UID_LIST) {
                if (UID_LIST.remove(uid)) {
                    LOGGER.v("UID 已移除启动记录：uid=%d", uid)
                }
            }
            synchronized(UID_SEND_LOCK) {
                UID_LAST_SEND.remove(uid)
            }
        }

        companion object {
            private val UID_LIST: MutableList<Int> = ArrayList()
            private val UID_SEND_LOCK = Any()
            private val UID_LAST_SEND = HashMap<Int, Long>()
        }
    }
}
