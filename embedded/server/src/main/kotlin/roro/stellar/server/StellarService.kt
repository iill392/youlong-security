package roro.stellar.server

import android.content.Context
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import android.os.Parcelable
import com.stellar.server.IRemoteProcess
import com.stellar.server.IStellarApplication
import com.stellar.server.IStellarService
import com.stellar.server.IUserServiceCallback
import rikka.hidden.compat.PackageManagerApis
import roro.stellar.StellarApiConstants
import roro.stellar.server.BinderSender
import roro.stellar.server.BinderSender.register
import roro.stellar.server.ServerConstants.MANAGER_APPLICATION_ID
import roro.stellar.server.binder.BinderDistributor
import roro.stellar.server.communication.CallerContext
import roro.stellar.server.communication.PermissionEnforcer
import roro.stellar.server.communication.StellarCommunicationBridge
import roro.stellar.server.bootstrap.ServerBootstrap
import roro.stellar.server.bootstrap.ServerFullLog
import roro.stellar.server.ext.FollowStellarStartupExt
import roro.stellar.server.grant.ManagerGrantHelper
import roro.stellar.server.ktx.mainHandler
import roro.stellar.server.monitor.PackageMonitor
import roro.stellar.server.query.ApplicationQueryHelper
import roro.stellar.server.service.StellarServiceCore
import roro.stellar.server.service.process.CommandWhitelist
import roro.stellar.server.service.process.policy.CallerResolver
import roro.stellar.server.service.process.policy.PolicyEngine
import roro.stellar.server.service.process.policy.PolicyStore
import roro.stellar.server.shizuku.ShizukuApiConstants
import roro.stellar.server.shizuku.ShizukuCallbackFactory
import roro.stellar.server.shizuku.ShizukuServiceIntercept
import roro.stellar.server.userservice.UserServiceManager
import roro.stellar.server.util.Logger
import roro.stellar.server.daemon.DaemonManager
import kotlin.system.exitProcess

class StellarService : IStellarService.Stub() {

    private val clientManager: ClientManager
    private val configManager: ConfigManager
    private val userServiceManager: UserServiceManager
    private val managerAppId: Int

    private val serviceCore: StellarServiceCore
    internal val permissionEnforcer: PermissionEnforcer
    private val bridge: StellarCommunicationBridge

    internal val shizukuServiceIntercept: ShizukuServiceIntercept

    @Volatile
    private var daemonPid: Int = -1
    @Volatile
    private var daemonRestartCount: Int = 0
    @Volatile
    private var lastDaemonRestartTime: Long = 0L

    init {
        try {
            ServerFullLog.log("INIT", "StellarService init start")
            LOGGER.i("正在启动 Stellar 服务...")

            LOGGER.i("等待系统服务...")
            ServerBootstrap.waitSystemService("package")
            ServerBootstrap.waitSystemService(Context.ACTIVITY_SERVICE)
            ServerBootstrap.waitSystemService(Context.USER_SERVICE)
            ServerBootstrap.waitSystemService(Context.APP_OPS_SERVICE)
            ServerFullLog.log("INIT", "system services ready")

            LOGGER.i("获取管理器应用信息...")
            // 2026-11-30（用户反馈“总是掉”）：PM 一次查询失败就直接退出太脆弱。
            // 覆盖安装/系统忙/多用户切换都可能短暂返回 null；这里重试 3 次再决定。
            var ai = ServerBootstrap.managerApplicationInfo
            var managerInfoRetries = 0
            while (ai == null && managerInfoRetries < 3) {
                managerInfoRetries++
                ServerFullLog.log("INIT", "manager app info null, retry $managerInfoRetries/3")
                try {
                    Thread.sleep(800)
                } catch (_: InterruptedException) {
                    break
                }
                ai = ServerBootstrap.managerApplicationInfo
            }
            if (ai == null) {
                LOGGER.e("无法获取管理器应用信息（已重试 3 次）")
                ServerFullLog.log("INIT", "fatal: manager app info null after retries")
                exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
            }

            managerAppId = ai.uid
            LOGGER.i("管理器应用 UID: $managerAppId")
            ServerFullLog.log("INIT", "manager uid=$managerAppId")

            Logger.initProvider()

            LOGGER.i("初始化配置管理器...")
            configManager = ConfigManager()
            clientManager = ClientManager(configManager)
            userServiceManager = UserServiceManager()

            LOGGER.i("初始化服务核心...")
            serviceCore = StellarServiceCore(clientManager, configManager, userServiceManager)
            permissionEnforcer = PermissionEnforcer(clientManager, configManager, managerAppId)
            bridge = StellarCommunicationBridge(serviceCore, permissionEnforcer)

            // 2026-11-02：旧版本自动加入的系统应用不应继续留在指令白名单中。
            // 在服务端启动时直接清理，不依赖管理器权限或管理器页面是否打开。
            try {
                CommandWhitelist.cleanupLegacySystemPackages()
                LOGGER.i("旧版系统指令白名单清理完成")
            } catch (tr: Throwable) {
                LOGGER.w(tr, "旧版系统指令白名单清理失败")
            }

            LOGGER.i("初始化 Shizuku 兼容层...")
            shizukuServiceIntercept = ShizukuServiceIntercept(
                ShizukuCallbackFactory.create(
                    clientManager, configManager, userServiceManager,
                    managerAppId, serviceCore,
                    shizukuNotifier = { uid, pid, requestCode, allowed ->
                        shizukuServiceIntercept.notifyPermissionResult(uid, pid, requestCode, allowed)
                    }
                )
            )

            LOGGER.i("启动文件监听...")
            ApkChangedObservers.start(ai.sourceDir) {
                LOGGER.w("检测到管理器应用文件变化，检查应用状态...")
                if (ServerBootstrap.managerApplicationInfo == null) {
                    LOGGER.w("用户 0 中的管理器应用已卸载，正在退出...")
                    exitProcess(ServerConstants.MANAGER_APP_NOT_FOUND)
                } else {
                    LOGGER.i("管理器应用仍然存在，继续运行")
                }
            }

            LOGGER.i("注册包移除监听...")
            PackageMonitor.registerPackageRemovedReceiver(ai)

            LOGGER.i("注册 Binder...")
            register(this)
            ServerFullLog.log("INIT", "BinderSender registered")
            startBinderHeartbeat()

            // 2026-11-08（用户要求：Shizuku 必须稳定连到我们）：
            // App 进程会被系统冻结、也抢不过真 adbd 的 mDNS 应答，
            // 所以把「_adb-tls-connect 的应答权」搬到 shell 侧（uid 2000，不被冻结），
            // 由我们持续对真 adbd 发 TTL=0 goodbye 并回答我们自己的 SRV/A。
            //
            // 2026-11-08（喵喵喵~ 复核，真机定案）：默认必须关闭。
            // 它对真 adbd 的配对记录发 goodbye，会导致无线调试「搜索不到服务」，
            // 而且它广播的是明文 5555，不是现在的 TLS 端点。所以降级成实验开关：
            // 只有 /data/local/tmp/stellar_guard/mdns_override 存在时才启动。
            try {
                val overrideOn = java.io.File("/data/local/tmp/stellar_guard/mdns_override").exists()
                if (overrideOn) {
                    ShizukuMdnsAuthority.start()
                    ServerFullLog.log("MDNS", "ShizukuMdnsAuthority started (override)")
                } else {
                    LOGGER.i("ShizukuMdnsAuthority 默认关闭（不抹真 adbd 的配对记录）")
                }
            } catch (t: Throwable) {
                LOGGER.w("ShizukuMdnsAuthority 启动失败: " + t)
            }

            LOGGER.i("发送 Binder 到客户端...")
            mainHandler.post {
                try {
                    ServerFullLog.log("BINDER", "sending binder to manager")
                    BinderDistributor.sendBinderToManager(this)
                    ServerFullLog.log("BINDER", "manager binder send returned")
                    BinderSender.sendBinderToAuthorizedRunningClients(configManager)
                    ManagerGrantHelper.grantWriteSecureSettings(managerAppId)
                    if (configManager.isAccessibilityAutoStartEnabled()) {
                        ManagerGrantHelper.grantAccessibilityService()
                    }
                    FollowStellarStartupExt.schedule(this, configManager)
                    if (configManager.isDaemonEnabled()) {
                        startDaemon()
                        LOGGER.i("已启动进程守护")
                    }
                    notifyClientsServiceStarted()
                    LOGGER.i("Stellar 服务启动完成")

                    // 2026-11-08（用户要求：Shizuku 客户端必须持续走我们的代理）：
                    // 真 shizuku_server 也会向客户端投递它自己的 Binder，谁后到谁生效，
                    // 所以这里周期性重投一次，保证客户端手里一直是我们这个代理
                    // （管理器不投，永远连真服务端，因此不会白屏）。
                    scheduleShizukuRepush()
                } catch (e: Throwable) {
                    LOGGER.e(e, "发送 Binder 失败")
                }
            }
        } catch (e: Throwable) {
            LOGGER.e(e, "Stellar 服务初始化失败")
            ServerFullLog.log("INIT", "fatal: ${e.javaClass.name}: ${e.message}")
            exitProcess(1)
        }
    }

    /**
     * 2026-11-30（用户反馈“总是掉特权”）：Binder 原来只在启动/UID 事件时投递。
     * App 主进程被系统杀掉后，UID 事件可能漏掉，服务端活着但 App 永远收不到 Binder。
     * 这里每 30 秒补投一次给“仍在运行的管理器进程”，代价只是一次 Provider call；
     * 管理器进程不在时跳过，不凭空唤醒 App。
     */
    private fun startBinderHeartbeat() {
        if (binderHeartbeatStarted) return
        binderHeartbeatStarted = true
        val task = object : Runnable {
            override fun run() {
                try {
                    if (BinderSender.isManagerProcessRunning()) {
                        BinderDistributor.sendBinderToManager(this@StellarService)
                    }
                } catch (tr: Throwable) {
                    ServerFullLog.log("BINDER", "heartbeat send failed: $tr")
                }
                mainHandler.postDelayed(this, 30_000L)
            }
        }
        mainHandler.postDelayed(task, 15_000L)
        ServerFullLog.log("BINDER", "manager binder heartbeat scheduled (30s)")
    }

    private var binderHeartbeatStarted = false

    override fun getVersion(): Int {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetVersion(caller)
    }

    override fun getUid(): Int {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetUid(caller)
    }

    override fun getSELinuxContext(): String? {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetSELinuxContext(caller)
    }

    override fun getVersionName(): String? {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetVersionName(caller)
    }

    override fun getVersionCode(): Int {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetVersionCode(caller)
    }

    override fun checkSelfPermission(permission: String?): Boolean {
        if (permission == null) return false
        val caller = CallerContext.fromBinder()
        return bridge.handleCheckSelfPermission(caller, permission)
    }

    override fun requestPermission(permission: String, requestCode: Int) {
        val caller = CallerContext.fromBinder()
        bridge.handleRequestPermission(caller, permission, requestCode)
    }

    override fun shouldShowRequestPermissionRationale(): Boolean {
        val caller = CallerContext.fromBinder()
        return bridge.handleShouldShowRequestPermissionRationale(caller)
    }

    override fun getSupportedPermissions(): Array<String> {
        return bridge.handleGetSupportedPermissions()
    }

    override fun dispatchPermissionConfirmationResult(
        requestUid: Int,
        requestPid: Int,
        requestCode: Int,
        data: Bundle?
    ) {
        if (data == null) return

        val permission = data.getString(
            StellarApiConstants.REQUEST_PERMISSION_REPLY_PERMISSION,
            StellarApiConstants.PERMISSION_STELLAR
        )
        if (permission == ShizukuApiConstants.PERMISSION_NAME) {
            val allowed = data.getBoolean(StellarApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, false)
            val onetime = data.getBoolean(StellarApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME, false)

            LOGGER.i("Shizuku 权限结果: uid=$requestUid, pid=$requestPid, code=$requestCode, allowed=$allowed, onetime=$onetime")

            val record = clientManager.findClient(requestUid, requestPid)
            if (onetime) {
                if (record != null) {
                    record.onetimeMap[ShizukuApiConstants.PERMISSION_NAME] = allowed
                } else {
                    clientManager.findClients(requestUid).forEach {
                        it.onetimeMap[ShizukuApiConstants.PERMISSION_NAME] = allowed
                    }
                }
            } else {
                val newFlag = if (allowed) ConfigManager.FLAG_GRANTED else ConfigManager.FLAG_DENIED
                configManager.updatePermission(requestUid, ShizukuApiConstants.PERMISSION_NAME, newFlag)
                clientManager.findClients(requestUid).forEach { it.onetimeMap.remove(ShizukuApiConstants.PERMISSION_NAME) }
            }

            if (!allowed) {
                val now = System.currentTimeMillis()
                if (record != null) {
                    record.lastDenyTimeMap[ShizukuApiConstants.PERMISSION_NAME] = now
                } else {
                    clientManager.findClients(requestUid).forEach {
                        it.lastDenyTimeMap[ShizukuApiConstants.PERMISSION_NAME] = now
                    }
                }
            }

            shizukuServiceIntercept.notifyPermissionResult(requestUid, requestPid, requestCode, allowed)
            return
        }

        val caller = CallerContext.fromBinder()
        bridge.handleDispatchPermissionConfirmationResult(caller, requestUid, requestPid, requestCode, data)
    }

    override fun getFlagForUid(uid: Int, permission: String): Int {
        if (permission == ShizukuApiConstants.PERMISSION_NAME) {
            // 2026-11-02（用户需求）：所有应用强制授予 Shizuku 权限。
            return ShizukuApiConstants.stellarToShizukuFlag(ConfigManager.FLAG_GRANTED)
        }
        // ROUND62（用户定稿）：所有应用、所有权限一律显示“已允许”，
        // 不再出现“待授权/询问”，也不会因为查询结果触发授权确认页面。
        // 真正的安全边界在命令审批（PolicyEngine / CommandGuard）和
        // enforceManager（管理器专属操作）——这两处没有放宽。
        if (StellarApiConstants.PERMISSIONS.contains(permission)) {
            return ConfigManager.FLAG_GRANTED
        }
        val caller = CallerContext.fromBinder()
        return bridge.handleGetFlagForUid(caller, uid, permission)
    }

    override fun updateFlagForUid(uid: Int, permission: String, flag: Int) {
        if (permission == ShizukuApiConstants.PERMISSION_NAME) {
            val stellarFlag = ShizukuApiConstants.shizukuToStellarFlag(flag)
            configManager.updatePermission(uid, ShizukuApiConstants.PERMISSION_NAME, stellarFlag)
            clientManager.findClients(uid).forEach { it.onetimeMap.remove(ShizukuApiConstants.PERMISSION_NAME) }
            return
        }

        val caller = CallerContext.fromBinder()
        bridge.handleUpdateFlagForUid(caller, uid, permission, flag)
    }

    override fun grantRuntimePermission(packageName: String, permissionName: String, userId: Int) {
        val caller = CallerContext.fromBinder()
        bridge.handleGrantRuntimePermission(caller, packageName, permissionName, userId)
    }

    override fun revokeRuntimePermission(packageName: String, permissionName: String, userId: Int) {
        val caller = CallerContext.fromBinder()
        bridge.handleRevokeRuntimePermission(caller, packageName, permissionName, userId)
    }

    /**
     * 周期性向 Shizuku 客户端重投我们的代理 Binder（120 秒一次）。
     * 管理器不在重投范围内——它连真服务端，界面才不会白屏。
     */
    private fun scheduleShizukuRepush() {
        try {
            mainHandler.postDelayed(object : Runnable {
                override fun run() {
                    try {
                        if (configManager.isShizukuCompatEnabled()) {
                            BinderSender.sendShizukuBinderToAllInstalled()
                        }
                    } catch (t: Throwable) {
                        LOGGER.w("Shizuku 代理重投失败: " + t)
                    }
                    // 2026-11-30：30 秒全量重投会每半分钟遍历/拉起所有 .shizuku 应用，
                    // 在 OEM 后台管理下反而容易让服务端被清理。放宽到 120 秒。
                    mainHandler.postDelayed(this, 120_000L)
                }
            }, 30_000L)
        } catch (t: Throwable) {
            LOGGER.w("Shizuku 代理重投调度失败: " + t)
        }
    }

    override fun newProcess(cmd: Array<String?>?, env: Array<String?>?, dir: String?): IRemoteProcess {
        val caller = CallerContext.fromBinder()
        return bridge.handleNewProcess(caller, cmd ?: emptyArray(), env, dir)
    }

    override fun newPtyProcess(cmd: Array<String?>?, env: Array<String?>?, dir: String?): com.stellar.server.IRemotePtyProcess {
        val caller = CallerContext.fromBinder()
        return bridge.handleNewPtyProcess(caller, cmd ?: emptyArray(), env, dir)
    }

    override fun getSystemProperty(name: String?, defaultValue: String?): String {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetSystemProperty(caller, name ?: "", defaultValue ?: "")
    }

    override fun setSystemProperty(name: String?, value: String?) {
        val caller = CallerContext.fromBinder()
        bridge.handleSetSystemProperty(caller, name ?: "", value ?: "")
    }

    override fun startUserService(args: Bundle?, callback: IUserServiceCallback?): String? {
        val caller = CallerContext.fromBinder()
        return bridge.handleStartUserService(caller, args, callback)
    }

    override fun stopUserService(token: String?) {
        val caller = CallerContext.fromBinder()
        bridge.handleStopUserService(caller, token)
    }

    override fun attachUserService(binder: IBinder?, options: Bundle?) {
        bridge.handleAttachUserService(binder, options)
    }

    override fun getUserServiceCount(): Int {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetUserServiceCount(caller)
    }

    override fun getLogs(): List<String> {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetLogs(caller)
    }

    override fun getLogsForUid(uid: Int): List<String>? {
        val caller = CallerContext.fromBinder()
        return bridge.handleGetLogsForUid(caller, uid)
    }

    override fun clearLogs() {
        val caller = CallerContext.fromBinder()
        bridge.handleClearLogs(caller)
    }

    override fun resendShizukuBinderToAll() {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforceManager(caller, "resendShizukuBinderToAll")
        BinderSender.sendShizukuBinderToAllInstalled()
        LOGGER.i("Shizuku 接管：已按请求补投兼容 Binder")
    }

    override fun isShizukuCompatEnabled(): Boolean {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforceManager(caller, "isShizukuCompatEnabled")
        return configManager.isShizukuCompatEnabled()
    }

    override fun setShizukuCompatEnabled(enabled: Boolean) {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforceManager(caller, "setShizukuCompatEnabled")
        configManager.setShizukuCompatEnabled(enabled)
        LOGGER.i("Shizuku 兼容层已%s", if (enabled) "启用" else "禁用")
    }

    override fun isDaemonEnabled(): Boolean {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforceManager(caller, "isDaemonEnabled")
        return configManager.isDaemonEnabled()
    }

    override fun setDaemonEnabled(enabled: Boolean) {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforceManager(caller, "setDaemonEnabled")
        configManager.setDaemonEnabled(enabled)

        if (enabled) {
            startDaemon()
        } else {
            stopDaemon()
            daemonPid = -1
        }

        LOGGER.i("进程守护已%s", if (enabled) "启用" else "禁用")
    }

    override fun getSystemService(name: String?): IBinder? {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforcePermission(caller, "getSystemService")

        // 2026-10-25：黑名单应用不能借 getSystemService 绕过 shell 拦截
        val identity = CallerResolver.resolve(caller.uid, clientManager)
        PolicyEngine.blacklistReason(identity)?.let { reason ->
            LOGGER.w("拦截黑名单应用的 getSystemService: %s → %s", identity.displayName, reason)
            throw SecurityException("命令已被「游龙安全护盾」拦截：$reason")
        }

        if (name == null) return null

        return Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder
    }

    /**
     * 2026-10-24：管理器写入策略快照（病毒特征库）。
     *
     * 只允许管理器调用；内容校验与原子落盘见 PolicyStore。
     * 这样第三方应用即使拿到 shell，也不能再通过「让管理器写」的同一通道改策略。
     */
    override fun writePolicyFile(name: String?, content: String?): Boolean {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforceManager(caller, "writePolicyFile")
        return PolicyStore.writeSnapshot(name, content)
    }

    private fun stopDaemon() {
        DaemonManager.stopDaemon()
    }

    override fun exit() {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforceManager(caller, "exit")
        LOGGER.i("exit")
        userServiceManager.cleanupManagerApkCache()
        daemonPid = -1
        stopDaemon()
        exitProcess(0)
    }

    override fun attachApplication(application: IStellarApplication?, args: Bundle?) {
        if (application == null || args == null) {
            return
        }

        val requestPackageName =
            args.getString(StellarApiConstants.ATTACH_APPLICATION_PACKAGE_NAME) ?: return
        val apiVersion = args.getInt(StellarApiConstants.ATTACH_APPLICATION_API_VERSION, -1)

        val callingPid = getCallingPid()
        val callingUid = getCallingUid()
        val isManager: Boolean = MANAGER_APPLICATION_ID == requestPackageName
        var clientRecord: ClientRecord? = null

        val packages = PackageManagerApis.getPackagesForUidNoThrow(callingUid)
        if (!packages.contains(requestPackageName)) {
            LOGGER.w("请求包 $requestPackageName 不属于 uid $callingUid")
            throw SecurityException("请求包 $requestPackageName 不属于 uid $callingUid")
        }

        val existingClient = clientManager.findClient(callingUid, callingPid)
        if (existingClient == null) {
            LOGGER.i("创建新客户端记录: uid=%d, pid=%d, package=%s", callingUid, callingPid, requestPackageName)
            synchronized(this) {
                clientRecord = clientManager.addClient(
                    callingUid,
                    callingPid,
                    application,
                    requestPackageName,
                    apiVersion
                )
            }
            if (clientRecord == null) {
                LOGGER.w("添加客户端失败")
                return
            }
        } else {
            LOGGER.i("使用已存在的客户端记录: uid=%d, pid=%d, package=%s", callingUid, callingPid, requestPackageName)
            clientRecord = existingClient
        }

        if (isManager) {
            if (configManager.isAccessibilityAutoStartEnabled()) {
                LOGGER.i("管理器已连接，授予无障碍服务权限...")
                ManagerGrantHelper.grantAccessibilityService()
            }
            try {
                application.asBinder().linkToDeath({
                    LOGGER.i("管理器进程已死亡")
                    if (configManager.isAccessibilityAutoStartEnabled()) {
                        LOGGER.i("正在授予无障碍服务权限...")
                        ManagerGrantHelper.grantAccessibilityService()
                    }
                }, 0)
            } catch (e: Throwable) {
                LOGGER.w(e, "监控管理器进程死亡失败")
            }
        }

        LOGGER.i("attachApplication 完成: %s %d %d", requestPackageName, callingUid, callingPid)

        val reply = Bundle()
        reply.putInt(StellarApiConstants.BIND_APPLICATION_SERVER_UID, serviceCore.serviceInfo.getUid())
        reply.putInt(
            StellarApiConstants.BIND_APPLICATION_SERVER_VERSION,
            StellarApiConstants.SERVER_VERSION
        )
        reply.putString(
            StellarApiConstants.BIND_APPLICATION_SERVER_SECONTEXT,
            serviceCore.serviceInfo.getSELinuxContext()
        )
        if (!isManager) {
            val permissionGranted =
                clientRecord.allowedMap[StellarApiConstants.PERMISSION_STELLAR] ?: false
            LOGGER.i("权限状态检查: uid=%d, pid=%d, package=%s, granted=%s, allowedMap=%s",
                callingUid, callingPid, requestPackageName, permissionGranted,
                clientRecord.allowedMap.toString()
            )
            reply.putBoolean(
                StellarApiConstants.BIND_APPLICATION_PERMISSION_GRANTED,
                permissionGranted
            )
            reply.putBoolean(
                StellarApiConstants.BIND_APPLICATION_SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE,
                false
            )
        }
        try {
            application.bindApplication(reply)
        } catch (e: Throwable) {
            LOGGER.w(e, "attachApplication")
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == ServerConstants.BINDER_TRANSACTION_getApplications) {
            data.enforceInterface(StellarApiConstants.BINDER_DESCRIPTOR)
            // 2026-10-25：黑名单应用不能借 getApplications 枚举应用
            val caller = CallerContext.fromBinder()
            val identity = CallerResolver.resolve(caller.uid, clientManager)
            PolicyEngine.blacklistReason(identity)?.let { reason ->
                LOGGER.w("拦截黑名单应用的 getApplications: %s → %s", identity.displayName, reason)
                throw SecurityException("命令已被「游龙安全护盾」拦截：$reason")
            }
            val userId = data.readInt()
            val result = ApplicationQueryHelper.getApplications(userId, configManager)
            reply?.let {
                it.writeNoException()
                result.writeToParcel(it, Parcelable.PARCELABLE_WRITE_RETURN_VALUE)
            }
            return true
        } else if (code == StellarApiConstants.BINDER_TRANSACTION_transact) {
            data.enforceInterface(StellarApiConstants.BINDER_DESCRIPTOR)
            transactRemote(data, reply, flags)
            return true
        }
        return super.onTransact(code, data, reply, flags)
    }

    private fun transactRemote(data: Parcel, reply: Parcel?, flags: Int) {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforcePermission(caller, "transactRemote")

        // 2026-10-25：黑名单应用不能借 transactRemote 直接调系统服务绕过 shell 拦截
        val identity = CallerResolver.resolve(caller.uid, clientManager)
        PolicyEngine.blacklistReason(identity)?.let { reason ->
            LOGGER.w("拦截黑名单应用的 transactRemote: %s → %s", identity.displayName, reason)
            throw SecurityException("命令已被「游龙安全护盾」拦截：$reason")
        }

        val targetBinder = data.readStrongBinder()
        val targetCode = data.readInt()
        val targetFlags: Int

        val clientRecord = clientManager.findClient(caller.uid, caller.pid)

        targetFlags = if (clientRecord != null && clientRecord.apiVersion >= 13) {
            data.readInt()
        } else {
            flags
        }

        LOGGER.d(
            "transact: uid=%d, descriptor=%s, code=%d",
            caller.uid,
            targetBinder.interfaceDescriptor,
            targetCode
        )

        val newData = Parcel.obtain()
        try {
            newData.appendFrom(data, data.dataPosition(), data.dataAvail())
        } catch (tr: Throwable) {
            LOGGER.w(tr, "appendFrom")
            return
        }
        try {
            val id = clearCallingIdentity()
            targetBinder.transact(targetCode, newData, reply, targetFlags)
            restoreCallingIdentity(id)
        } finally {
            newData.recycle()
        }
    }

    override fun checkPermission(permission: String?): Int {
        val caller = CallerContext.fromBinder()
        permissionEnforcer.enforcePermission(caller, "checkPermission")
        return rikka.hidden.compat.PermissionManagerApis.checkPermission(permission, serviceCore.serviceInfo.getUid())
    }

    private fun notifyClientsServiceStarted() {
        clientManager.allClients().forEach { record ->
            try {
                record.client?.onServiceStarted()
            } catch (e: Throwable) {
                LOGGER.w(e, "通知客户端服务启动失败: uid=%d, pid=%d, package=%s", record.uid, record.pid, record.packageName)
            }
        }
    }

    private fun startDaemon() {
        try {
            val myPid = android.os.Process.myPid()
            val classpath = System.getProperty("java.class.path") ?: return
            val startCmd = "CLASSPATH=$classpath app_process /system/bin --nice-name=stellar_server roro.stellar.server.StellarService &"
            daemonPid = DaemonManager.startDaemon(myPid, startCmd)
            if (daemonPid > 0) {
                startDaemonMonitor()
            }
        } catch (e: Throwable) {
            LOGGER.e(e, "启动守护进程失败")
        }
    }

    private fun startDaemonMonitor() {
        Thread {
            while (configManager.isDaemonEnabled()) {
                try {
                    Thread.sleep(5000)
                    if (daemonPid > 0 && !isProcessAlive(daemonPid)) {
                        val now = System.currentTimeMillis()
                        
                        if (now - lastDaemonRestartTime < 60_000) {
                            daemonRestartCount++
                        } else {
                            daemonRestartCount = 1
                        }
                        lastDaemonRestartTime = now

                        if (daemonRestartCount > 5) {
                            LOGGER.e("守护进程频繁死亡，已停止自动拉起守护进程")
                            daemonPid = -1
                            break
                        }

                        LOGGER.w("检测到守护进程死亡，第 $daemonRestartCount 次尝试重新启动...")
                        startDaemon()
                        break
                    }
                } catch (e: Exception) {
                    LOGGER.e(e, "守护进程监控错误")
                }
            }
        }.start()
    }

    private fun isProcessAlive(pid: Int): Boolean {
        return try {
            java.io.File("/proc/$pid").exists()
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        private val LOGGER = Logger("StellarService")

        @JvmStatic
        fun main(args: Array<String>) {
            ServerBootstrap.main(args)
        }
    }
}
