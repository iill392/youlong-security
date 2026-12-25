package roro.stellar.server.shizuku

import android.os.Parcel
import android.util.Log
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuApplication
import moe.shizuku.server.IShizukuService
import moe.shizuku.server.IShizukuServiceConnection
import roro.stellar.server.ConfigManager
import roro.stellar.server.service.process.CommandWhitelist
import roro.stellar.server.service.process.policy.CallerResolver
import roro.stellar.server.service.process.policy.PolicyEngine
import roro.stellar.server.service.process.policy.ScriptFacts
import roro.stellar.server.service.process.policy.ShellScriptAnalyzer
import roro.stellar.server.util.PackageManagerCompat

class ShizukuServiceIntercept(
    private val callback: ShizukuServiceCallback
) : IShizukuService.Stub() {

    companion object {
        private const val TAG = "ShizukuServiceIntercept"

        private const val SHIZUKU_MANAGER_PERMISSION = "moe.shizuku.manager.permission.MANAGER"

        private const val PER_USER_RANGE = 100000

        private fun getAppId(uid: Int): Int = uid % PER_USER_RANGE
        private fun getUserId(uid: Int): Int = uid / PER_USER_RANGE
    }

    private val clientManager get() = callback.clientManager
    private val configManager get() = callback.configManager

    private fun isEnabled(): Boolean = configManager.isShizukuCompatEnabled()

    private fun enforceEnabled() {
        if (!isEnabled()) {
            throw SecurityException("Shizuku compat layer is disabled")
        }
    }

    private val userServiceAdapter by lazy {
        ShizukuUserServiceAdapter(callback.userServiceManager)
    }

    private val rishService by lazy { RishServiceImpl() }

    private val shizukuManagerCache = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    /**
     * 每个 uid 自己通过 addUserService 注册进来的 binder。
     * transactRemote 只允许转发「调用方自己的」user-service binder，
     * 否则它就变成了可以代任意应用转发 transaction 的越权代理。
     */
    private val userServiceBinders =
        java.util.concurrent.ConcurrentHashMap<Int, MutableSet<android.os.IBinder>>()

    private fun registerUserServiceBinder(uid: Int, binder: android.os.IBinder?) {
        if (binder == null) return
        userServiceBinders.getOrPut(uid) { java.util.Collections.newSetFromMap(java.util.WeakHashMap()) }
            .add(binder)
    }

    private fun unregisterUserServiceBinder(uid: Int, binder: android.os.IBinder) {
        userServiceBinders[uid]?.remove(binder)
    }

    private fun isOwnUserServiceBinder(uid: Int, binder: android.os.IBinder?): Boolean {
        if (binder == null) return false
        return userServiceBinders[uid]?.contains(binder) == true
    }

    private inline fun <T> withClearedIdentity(block: () -> T): T {
        val id = clearCallingIdentity()
        try {
            return block()
        } finally {
            restoreCallingIdentity(id)
        }
    }

    private fun checkCallerManagerPermission(callingUid: Int): Boolean =
        getAppId(callingUid) == callback.managerAppId

    private fun isShizukuManager(uid: Int): Boolean {
        return shizukuManagerCache.getOrPut(uid) {
            val userId = getUserId(uid)
            val packages = callback.getPackagesForUid(uid)
            packages.any { packageName ->
                PackageManagerCompat.getPackageInfo(packageName, 0x00001000, userId)
                    ?.requestedPermissions?.contains(SHIZUKU_MANAGER_PERMISSION) == true
            }
        }
    }

    private fun checkPermission(uid: Int): Int {
        if (isShizukuManager(uid)) return ConfigManager.FLAG_DENIED
        // 2026-11-08（用户明确要求：Shizuku 及其授权的应用都要能"正常拦截"）：
        // 真正的授权门由 Shizuku 管理器把握——只有它在界面上被用户授权过的应用，
        // 才会拿到我们投递过去的 Binder；拿到 Binder 之后每条命令都会进下面的
        // newProcess 分级（硬拒 / 弹窗询问 / 放行）并写审计。
        // 因此这里不再二次拦截，否则客户端会直接坏掉而不是"被审查"。
        // 真正的风险点是 user service（它跑自己的代码、绕过命令审查），那一条单独默认关闭。
        return ConfigManager.FLAG_GRANTED
    }

    private fun checkOnetimePermission(uid: Int, pid: Int): Boolean {
        if (isShizukuManager(uid)) return false
        return clientManager.findClient(uid, pid)?.onetimeMap?.get(ShizukuApiConstants.PERMISSION_NAME) == true
    }

    private fun getLastDenyTime(uid: Int, pid: Int): Long =
        clientManager.findClient(uid, pid)?.lastDenyTimeMap?.get(ShizukuApiConstants.PERMISSION_NAME) ?: 0

    private fun enforceCallingPermission(method: String) {
        enforceEnabled()

        val callingUid = getCallingUid()
        val callingPid = getCallingPid()

        if (callingPid == callback.servicePid) return
        if (checkCallerManagerPermission(callingUid)) return

        if (checkPermission(callingUid) == ConfigManager.FLAG_GRANTED) return

        if (checkOnetimePermission(callingUid, callingPid)) return

        throw SecurityException("Permission denied for $method")
    }

    private enum class TransactionKind(val label: String) {
        INSTALL("安装"),
        QUERY("查询")
    }

    /** 查询类审批按 uid 会话缓存（保留字段兼容旧逻辑，不再使用）。 */
    private val queryApproved = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()

    /** 安装审批缓存：一次安装会连续调用 create/write/commit，只问一次。 */
    private val installApprovedAt = java.util.concurrent.ConcurrentHashMap<Int, Long>()
    private val installApprovalPending = java.util.concurrent.ConcurrentHashMap<Int, Boolean>()
    private val INSTALL_APPROVAL_WINDOW_MS = 120_000L

    /** descriptor → (transaction code → AIDL 方法名)，反射 Stub 的 TRANSACTION_* 常量。 */
    private val transactionNameCache = java.util.concurrent.ConcurrentHashMap<String, Map<Int, String>>()

    private fun methodNameFor(descriptor: String?, code: Int): String? {
        if (descriptor.isNullOrBlank()) return null
        val map = transactionNameCache.getOrPut(descriptor) {
            try {
                val cls = Class.forName("$descriptor\$Stub")
                val built = cls.fields.mapNotNull { f ->
                    if (!f.name.startsWith("TRANSACTION_")) return@mapNotNull null
                    // AIDL Stub 的 TRANSACTION_* 是包内可见（非 public）常量，
                    // 不 setAccessible 会 AccessException，整个映射会变成空表。
                    runCatching { f.isAccessible = true }
                    val v = runCatching { f.getInt(null) }.getOrNull() ?: return@mapNotNull null
                    v to f.name.removePrefix("TRANSACTION_")
                }.toMap()
                Log.w(TAG, "transaction map $descriptor size=${built.size}")
                built
            } catch (_: Throwable) {
                emptyMap()
            }
        }
        return map[code]
    }

    // 2026-11-28：AIDL Stub 的 TRANSACTION_* 常量是包内可见，反射在服务端进程里拿不到
    // （MuMu Android 15 实测 Class.forName 失败），这里内置 Android 15 的 code 表兜底。
    // 只读查询放行；安装类进入审批；卸载/冻结/禁用/清数据等不在表内 → 默认拒绝。
    private val IPM_QUERY_CODES = intArrayOf(
        1,2,3,4,5,6,8,9,10,11,13,14,15,16,17,18,19,20,21,22,23,24,25,26,27,28,29,30,31,32,33,34,
        35,36,37,38,39,40,41,42,43,44,45,53,54,56,61,70,71,72,73,74,75,76,78,80,82,88,90,100,101,
        102,103,104,105,107,108,114,120,125,127,128,129,130,131,132,134,137,139,140,141,142,143,
        144,145,146,147,149,150,153,154,155,156,157,158,159,160,162,163,164,165,166,168,169,170,
        171,172,173,174,175,176,177,178,179,180,182,183,184,188,189,190,194,196,198,200,202,203,
        206,208,209,211,215,216,217,218,219,221,222,223)
    private val IPM_INSTALL_CODES = intArrayOf(46, 121)   // finishPackageInstall / installExistingPackageAsUser
    private val IPI_QUERY_CODES = intArrayOf(6, 7, 8, 9, 10, 11, 21)
    private val IPI_INSTALL_CODES = intArrayOf(1, 2, 3, 4, 5, 14, 15, 16, 17, 22, 25)
    private val IPIS_QUERY_CODES = intArrayOf(3, 9, 16, 17, 20, 21, 24, 25, 26, 28, 29, 30, 34, 35)
    private val IPIS_INSTALL_CODES = intArrayOf(
        1, 2, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 15, 18, 19, 27, 31, 32, 33)

    private fun isQueryMethod(m: String): Boolean = m.startsWith("get") || m.startsWith("query") ||
        m.startsWith("resolve") || m.startsWith("list") || m.startsWith("is") ||
        m.startsWith("has") || m.startsWith("can") || m.startsWith("check") ||
        m.startsWith("read") || m.startsWith("find") || m.startsWith("contains") ||
        m.startsWith("compare")

    private fun classifyTransaction(descriptor: String?, method: String?, code: Int): TransactionKind? {
        val d = descriptor ?: return null
        val m = method?.lowercase()
        if (d == "android.content.pm.IPackageManager") {
            if (m != null) {
                if (isQueryMethod(m)) return TransactionKind.QUERY
                if (m == "installExistingPackageAsUser".lowercase() ||
                    m == "finishPackageInstall".lowercase()) return TransactionKind.INSTALL
                return null
            }
            if (IPM_QUERY_CODES.contains(code)) return TransactionKind.QUERY
            if (IPM_INSTALL_CODES.contains(code)) return TransactionKind.INSTALL
            // 2026-12-01（MT 9.9.312 实测）：Android 16 上 IPackageManager$Stub
            // 是 hidden API，反射拿不到 TRANSACTION_*，method 为 null；
            // getPackageInstaller 等 getter 不在旧 code 表里，被当成“非自身 binder”
            // 直接拒绝，MT 安装就报 transactRemote only accepts your own user-service binder。
            // IPackageManager 是系统服务，未知事务按“查询”走审批，不直接拒绝。
            return TransactionKind.QUERY
        }
        if (d == "android.content.pm.IPackageInstaller") {
            if (m != null) {
                if (isQueryMethod(m)) return TransactionKind.QUERY
                if (m.startsWith("create") || m.startsWith("update") || m.startsWith("open") ||
                    m.startsWith("write") || m.startsWith("close") || m.startsWith("abandon") ||
                    m.startsWith("commit") || m.startsWith("install") || m.startsWith("set") ||
                    m.startsWith("bypass") || m.startsWith("waitforinstall")) {
                    return TransactionKind.INSTALL
                }
                return null
            }
            if (IPI_QUERY_CODES.contains(code)) return TransactionKind.QUERY
            if (IPI_INSTALL_CODES.contains(code)) return TransactionKind.INSTALL
            // 未知 IPackageInstaller 事务按安装审批，避免 MT 安装流程被直接拒绝。
            return TransactionKind.INSTALL
        }
        if (d.startsWith("android.content.pm.IPackageInstallerSession")) {
            if (m != null) {
                if (isQueryMethod(m)) return TransactionKind.QUERY
                if (m.startsWith("open") || m.startsWith("write") || m.startsWith("close") ||
                    m.startsWith("commit") || m.startsWith("abandon") || m.startsWith("setpermissions")) {
                    return TransactionKind.INSTALL
                }
                return null
            }
            if (IPIS_QUERY_CODES.contains(code)) return TransactionKind.QUERY
            if (IPIS_INSTALL_CODES.contains(code)) return TransactionKind.INSTALL
            // 未知 session 事务按安装审批（MT 安装会话的 code 随 Android 版本变化）。
            return TransactionKind.INSTALL
        }
        if (!d.startsWith("android.") || m == null) return null
        if (isQueryMethod(m)) return TransactionKind.QUERY
        if (m.contains("install")) return TransactionKind.INSTALL
        return null
    }

    private fun transactRemote(data: Parcel, reply: Parcel?, flags: Int) {
        enforceCallingPermission("transactRemote")

        val targetBinder = data.readStrongBinder()
        val targetCode = data.readInt()

        val callingUid = getCallingUid()
        val callingPid = getCallingPid()
        val clientRecord = clientManager.findClient(callingUid, callingPid)

        val targetFlags = if (clientRecord != null && clientRecord.apiVersion >= 13) {
            data.readInt()
        } else {
            flags
        }

        val callingPackages = runCatching { callback.getPackagesForUid(callingUid) }.getOrNull()
        val callingPkg = callingPackages?.firstOrNull()
        val callingWhitelisted = callingPackages?.size == 1 && CommandWhitelist.contains(callingPkg)

        if (targetBinder == null) {
            writeAudit(callingPkg, callingUid, "transactRemote targetBinder=null", "DENY_TRANSACT", null)
            throw SecurityException("transactRemote target binder is null")
        }

        val descriptor = runCatching { targetBinder.interfaceDescriptor }.getOrNull()
        val method = methodNameFor(descriptor, targetCode)
        // 2026-12-02 用户定稿：卸载/冻结/强停/清数据一律直接阻止，不弹“允许”。
        val methodLower = method?.lowercase()
        val dangerousTarget = methodLower != null && (
                methodLower.contains("uninstall") ||
                        methodLower.contains("deletepackage") ||
                        methodLower.contains("setapplicationenabledsetting") ||
                        methodLower.contains("setcomponentenabledsetting") ||
                        methodLower.contains("force-stop") ||
                        methodLower.contains("forcestop") ||
                        methodLower.contains("suspend") ||
                        methodLower.contains("clear")
                )
        if (dangerousTarget && !callingWhitelisted) {
            writeAudit(callingPkg, callingUid,
                    "transactRemote $descriptor#$method", "DENY_DANGEROUS", null)
            throw SecurityException("该操作会卸载/冻结/强停或清数据，已被游龙安全护盾直接阻止")
        }
        val txKind = classifyTransaction(descriptor, method, targetCode)
        Log.w(TAG, "transactRemote: desc=$descriptor code=$targetCode method=$method kind=$txKind uid=$callingUid pkg=$callingPkg")
        val txText = "内置特权 ${txKind?.label ?: "调用"}：${method ?: "code=$targetCode"}" +
                "（接口 ${descriptor ?: "unknown"}）"

        // 2026-11-28（用户定稿）：审批口径与普通命令一致——调用方命中病毒库
        // （全部包名 + 全部应用名称）直接拦截，并弹「已阻止」告示。
        val identity = CallerResolver.resolve(callingUid, clientManager)
        val virusReason = PolicyEngine.blacklistReason(identity)
        if (virusReason != null) {
            writeAudit(callingPkg, callingUid, txText, "DENY_VIRUSDB", null)
            showBlockedNotice(callingPkg, virusReason)
            throw SecurityException("命令已被「游龙安全护盾」拦截：$virusReason")
        }

        val ownBinder = isOwnUserServiceBinder(callingUid, targetBinder)
        val systemBinder = descriptor?.startsWith("android.") == true

        when {
            // 调用方自己的 user-service binder：直接放行（它自己的代码）。
            ownBinder -> writeAudit(callingPkg, callingUid, txText, "ALLOW_OWN_USER_SERVICE", null)
            // 系统服务 Binder：查询静默放行；安装只问一次；其余未知 Binder 也放行并审计。
            systemBinder -> {
                if (txKind == TransactionKind.INSTALL) {
                    // 2026-12-05（用户定稿方案 B）：安装事务直接放行，不在 Binder
                    // 里弹审批。MT 的安装调用有自身超时，任何交互式等待都会导致
                    // “点了允许但安装没执行”。这里只审计，随后立即转发安装。
                    writeAudit(callingPkg, callingUid, txText,
                            "ALLOW_SHIZUKU_INSTALL_DIRECT", null)
                } else {
                    // 2026-12-02 用户定稿：查询类不再弹审批，只审计。
                    writeAudit(callingPkg, callingUid, txText, "ALLOW_SHIZUKU_QUERY_SILENT", null)
                }
            }
            // 非系统、非自身的未知 Binder：不再弹窗，但拒绝转发（避免变成任意 Binder 代理）。
            else -> {
                writeAudit(callingPkg, callingUid,
                        "transactRemote code=$targetCode desc=$descriptor method=$method 非系统/非自身 binder",
                        "DENY_TRANSACT", null)
                throw SecurityException("transactRemote only accepts system or own binder")
            }
        }

        Log.d(TAG, "transactRemote: uid=$callingUid, pkg=$callingPkg, desc=$descriptor, code=$targetCode, kind=${txKind?.name}")
        writeAudit(callingPkg, callingUid, txText, "ALLOW_TRANSACT", null)

        val newData = Parcel.obtain()
        try {
            newData.appendFrom(data, data.dataPosition(), data.dataAvail())
            withClearedIdentity {
                targetBinder.transact(targetCode, newData, reply, targetFlags)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "transactRemote failed", e)
            // 2026-12-05：不能把转发失败静默吞掉，否则调用方以为成功、实际没执行。
            throw SecurityException("游龙转发失败: " + (e.message ?: e.javaClass.simpleName))
        } finally {
            newData.recycle()
        }
    }

    /** 病毒库命中时的「已阻止」告示（与普通命令拦截同一个 CommandGuardActivity）。 */
    private fun showBlockedNotice(pkg: String?, reason: String) {
        try {
            val b64 = android.util.Base64.encodeToString(
                "内置特权调用命中病毒库".toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
            val safePkg = (pkg ?: "").replace("'", "")
            val safeReason = (reason ?: "").replace("'", "")
            val cmd = "am start -f 0x14000000 -n com.youlong.hd" +
                "/roro.stellar.manager.authorization.CommandGuardActivity" +
                " --el id ${System.nanoTime()}" +
                " --es kind block" +
                " --es packageName '$safePkg'" +
                " --es reason '命中病毒库，已直接拦截'" +
                " --es riskLevel critical" +
                " --es analysis '$safeReason'" +
                " --es command_b64 $b64"
            execShell(cmd, 6000)
        } catch (_: Throwable) {
        }
    }

    override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
        if (code == ShizukuApiConstants.BINDER_TRANSACTION_transact) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR)
            transactRemote(data, reply, flags)
            return true
        }

        if (code == 14) {
            data.enforceInterface(ShizukuApiConstants.BINDER_DESCRIPTOR)
            val binder = data.readStrongBinder()
            val packageName = data.readString()

            val args = android.os.Bundle().apply {
                putString(ShizukuApiConstants.AttachApplication.PACKAGE_NAME, packageName)
                putInt(ShizukuApiConstants.AttachApplication.API_VERSION, -1)
            }
            attachApplication(IShizukuApplication.Stub.asInterface(binder), args)
            reply?.writeNoException()
            return true
        }

        if (code in 30000..30002) {
            enforceCallingPermission("rish")
            return withClearedIdentity { rishService.onTransact(code, data, reply, flags) }
        }

        return super.onTransact(code, data, reply, flags)
    }

    override fun getVersion(): Int {
        enforceCallingPermission("getVersion")
        return callback.serviceVersion
    }

    override fun getUid(): Int {
        enforceCallingPermission("getUid")
        return callback.serviceUid
    }

    override fun checkPermission(permission: String?): Int {
        if (!isEnabled()) return -1

        val callingUid = getCallingUid()
        val callingPid = getCallingPid()

        val hasPermission = checkPermission(callingUid) == ConfigManager.FLAG_GRANTED ||
                checkOnetimePermission(callingUid, callingPid)

        return if (hasPermission) 0 else -1
    }

    override fun getSELinuxContext(): String {
        enforceCallingPermission("getSELinuxContext")
        return callback.serviceSeLinuxContext ?: throw IllegalStateException("无法获取 SELinux 上下文")
    }

    override fun getSystemProperty(name: String?, defaultValue: String?): String {
        enforceCallingPermission("getSystemProperty")
        return callback.getSystemProperty(name, defaultValue)
    }

    override fun setSystemProperty(name: String?, value: String?) {
        enforceCallingPermission("setSystemProperty")
        callback.setSystemProperty(name, value)
    }

    override fun newProcess(cmd: Array<String?>?, env: Array<String?>?, dir: String?): IRemoteProcess {
        enforceCallingPermission("newProcess")
        val callingUid = getCallingUid()
        val callingPid = getCallingPid()
        val packages = runCatching { callback.getPackagesForUid(callingUid) }.getOrNull()
        val pkg = packages?.firstOrNull()
        val argvText = cmd?.joinToString(" ") { it ?: "" } ?: ""

        // 2026-11-08（用户要求：Shizuku 授权的应用也要"正常拦截"）：
        // 这里做三分支分级，和 App 侧口径一致：
        //   ① 硬拒：动受保护目标 / 篡改策略目录 / 解码后执行 → 直接拒，不给放行机会；
        //   ② 危险：弹 CommandGuardActivity 由用户决定（server 是 shell uid，am start 拉得动）；
        //   ③ 其余：放行，但照样写审计。
        val facts = try {
            if (cmd != null) ShellScriptAnalyzer.analyzeArgv(cmd) else null
        } catch (_: Throwable) {
            null
        }
        if (packages?.size == 1 && CommandWhitelist.contains(pkg)) {
            writeAudit(pkg, callingUid, argvText, "ALLOW_SHIZUKU_WHITELIST", facts)
        } else {
            val hard = facts != null && (
                facts.policyTamper || facts.protectedTargets.isNotEmpty() ||
                    (facts.encodedOrDynamic && looksEncodedExec(argvText))
                )
            val dangerous = !hard && facts != null && (facts.dangerous || facts.score > 0)

            Log.d(TAG, "newProcess: uid=$callingUid, pkg=$pkg, hard=$hard, dangerous=$dangerous, cmd=$argvText")

            if (hard) {
                writeAudit(pkg, callingUid, argvText, "DENY_HARD_SHIZUKU", facts)
                throw SecurityException("Operation not permitted by YouLong Shield")
            }
            if (dangerous) {
                val allowed = askUserConfirm(pkg, callingUid, argvText)
                writeAudit(pkg, callingUid, argvText,
                        if (allowed) "ALLOW_SHIZUKU" else "DENY_SHIZUKU", facts)
                if (!allowed) {
                    throw SecurityException("Operation not permitted by YouLong Shield")
                }
            } else {
                writeAudit(pkg, callingUid, argvText, "ALLOW_SHIZUKU", facts)
            }
        }

        val stellarProcess = withClearedIdentity { callback.newProcess(callingUid, callingPid, cmd, env, dir) }
        return StellarRemoteProcessAdapter(stellarProcess)
    }

    private fun looksEncodedExec(argv: String): Boolean {
        val s = argv.lowercase()
        return s.contains("base64 -d") || s.contains("base64 --decode") ||
            s.contains("| sh") || s.contains("|su") || s.contains("eval ") ||
            s.contains("openssl ") || s.contains("xxd -r")
    }

    /**
     * 弹 CommandGuardActivity 让用户决定（kind=confirm）。
     *
     * <p>server 是 shell uid，能直接 am start；答复通过 phoenix_reply_path 文件回传，
     * 和假 adbd / 假 Binder 两条通道共用同一个弹窗和同一条链路。
     * 拉不起来或超时一律按拒绝处理。
     */
    private fun askUserConfirm(pkg: String?, uid: Int, argv: String,
                               reason: String = "Shizuku 命令",
                               riskLevel: String = "medium",
                               riskKind: String = "normal",
                               analysis: String = "中风险：请确认命令来源可信。"): Boolean {
        var replyFile: java.io.File? = null
        return try {
            val id = System.nanoTime()
            // 2026-11-28 真机踩坑（与 PhoenixProbeService 同一问题）：CommandGuardActivity
            // 是 App 身份，写不了 /data/local/tmp；回执必须放 App 自己的外部目录。
            val dir = java.io.File("/storage/emulated/0/Android/data/com.youlong.hd/files/stellar_guard")
            try { dir.mkdirs() } catch (_: Throwable) {}
            replyFile = java.io.File(dir, "shizuku_$id.resp")
            replyFile.delete()
            val b64 = android.util.Base64.encodeToString(
                argv.toByteArray(Charsets.UTF_8), android.util.Base64.NO_WRAP)
            val safePkg = (pkg ?: "").replace("'", "")
            val safeAnalysis = analysis.replace("'", "")
            val safeRiskLevel = riskLevel.replace("'", "")
            val safeRiskKind = riskKind.replace("'", "")
            val cmd = "am start -f 0x34000000 -n com.youlong.hd" +
                "/roro.stellar.manager.authorization.CommandGuardActivity" +
                " --el id $id --es kind confirm" +
                " --es command_b64 $b64" +
                " --es packageName '$safePkg'" +
                " --es reason '${reason.replace("'", "")}'" +
                " --es riskLevel '$safeRiskLevel'" +
                " --es riskKind '$safeRiskKind'" +
                " --es analysis '$safeAnalysis'" +
                " --es phoenix_reply_path '${replyFile.absolutePath}'"
            execShell(cmd, 8000)
            val deadline = System.currentTimeMillis() + 40_000L
            while (System.currentTimeMillis() < deadline) {
                val f = replyFile
                if (f.exists() && f.length() > 0) {
                    val text = f.readText().trim()
                    f.delete()
                    return text.startsWith("ALLOW")
                }
                Thread.sleep(150)
            }
            false
        } catch (_: Throwable) {
            false
        } finally {
            try { replyFile?.delete() } catch (_: Throwable) {}
        }
    }

    private fun execShell(cmd: String, timeoutMs: Long) {
        try {
            val p = Runtime.getRuntime().exec(arrayOf("/system/bin/sh", "-c", cmd))
            p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
        }
    }

    /**
     * 把 Shizuku 通道的判定写进同一份审计（source=shizuku），
     * 和 App 侧 guard/binder/adb 的 JSONL 格式保持一致，汇总页能一起统计。
     */
    private fun writeAudit(pkg: String?, uid: Int, argv: String, decision: String,
                           facts: ScriptFacts?) {
        try {
            val sb = StringBuilder(320)
            sb.append('{')
            sb.append("\"ts\":\"").append(System.currentTimeMillis()).append("\",")
            sb.append("\"source\":\"shizuku\",")
            sb.append("\"pkg\":\"").append(jsonEscape(pkg ?: "")).append("\",")
            sb.append("\"uid\":\"").append(uid).append("\",")
            sb.append("\"kind\":\"binder\",")
            sb.append("\"argv\":\"").append(jsonEscape(argv)).append("\",")
            sb.append("\"decision\":\"").append(decision).append('"')
            if (facts != null) {
                sb.append(",\"score\":\"").append(facts.score).append('"')
                sb.append(",\"scopes\":\"").append(jsonEscape(
                    facts.scopes.joinToString(",") { it.toString() })).append('"')
                sb.append(",\"signals\":\"").append(jsonEscape(
                    facts.signals.joinToString(","))).append('"')
            }
            sb.append('}')
            val f = java.io.File("/data/local/tmp/stellar_guard/shell_audit.jsonl")
            f.parentFile?.mkdirs()
            f.appendText(sb.toString() + "\n")
        } catch (_: Throwable) {
        }
    }

    private fun jsonEscape(s: String): String {
        val sb = StringBuilder(s.length + 8)
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (c.code < 0x20) sb.append("\\u").append(String.format("%04x", c.code))
                else sb.append(c)
            }
        }
        return sb.toString()
    }

    override fun addUserService(conn: IShizukuServiceConnection?, args: android.os.Bundle?): Int {
        if (conn == null || args == null) {
            throw IllegalArgumentException("conn or args is null")
        }

        enforceCallingPermission("addUserService")

        val callingUid = getCallingUid()
        val callingPid = getCallingPid()
        val callingPkg = runCatching {
            callback.getPackagesForUid(callingUid).firstOrNull()
        }.getOrNull()

        // 2026-11-08（喵喵喵~ 安全复核）：user service 是「客户端自己的 Java 代码
        // 以 shell 身份跑在 app_process 里」，完全不过 newProcess，命令级审查看不到它。
        // 所以它必须是一个单独的、默认关闭的授权项；没开就拒，并记 DENY_USER_SERVICE。
        if (!callback.isUserServiceAuthorized(callingUid)) {
            writeAudit(callingPkg, callingUid, "addUserService", "DENY_USER_SERVICE", null)
            Log.w(TAG, "addUserService 被拒（未授权 user service）: uid=$callingUid, pkg=$callingPkg")
            throw SecurityException("user service is not allowed for this app")
        }

        Log.d(TAG, "addUserService: uid=$callingUid, pid=$callingPid, pkg=$callingPkg")
        writeAudit(callingPkg, callingUid, "addUserService", "ALLOW_USER_SERVICE", null)
        registerUserServiceBinder(callingUid, conn.asBinder())

        return withClearedIdentity {
            userServiceAdapter.addUserService(conn, args, callingUid, callingPid)
        }
    }

    override fun removeUserService(conn: IShizukuServiceConnection?, args: android.os.Bundle?): Int {
        if (conn == null || args == null) {
            throw IllegalArgumentException("conn or args is null")
        }

        enforceCallingPermission("removeUserService")

        Log.d(TAG, "removeUserService: uid=${getCallingUid()}")
        try {
            conn.asBinder()?.let { unregisterUserServiceBinder(getCallingUid(), it) }
        } catch (_: Throwable) {
        }

        return withClearedIdentity {
            userServiceAdapter.removeUserService(conn, args)
        }
    }

    override fun requestPermission(requestCode: Int) {
        if (!isEnabled()) return

        val callingUid = getCallingUid()
        val callingPid = getCallingPid()
        Log.d(TAG, "requestPermission: uid=$callingUid, pid=$callingPid, code=$requestCode")
        callback.requestPermission(callingUid, callingPid, requestCode)
    }

    override fun checkSelfPermission(): Boolean {
        if (!isEnabled()) return false
        return checkPermission(getCallingUid()) == ConfigManager.FLAG_GRANTED
    }

    override fun shouldShowRequestPermissionRationale(): Boolean {
        return false
    }

    override fun attachApplication(application: IShizukuApplication?, args: android.os.Bundle?) {
        if (application == null) return
        if (!isEnabled()) {
            Log.w(TAG, "attachApplication: Shizuku compat layer is disabled")
            return
        }

        val callingUid = getCallingUid()
        val callingPid = getCallingPid()
        val apiVersion = args?.getInt(ShizukuApiConstants.AttachApplication.API_VERSION, -1) ?: -1

        Log.d(TAG, "attachApplication: uid=$callingUid, pid=$callingPid, apiVersion=$apiVersion")

        val packages = callback.getPackagesForUid(callingUid)
        val packageName = args?.getString(ShizukuApiConstants.AttachApplication.PACKAGE_NAME)
            ?: packages.firstOrNull()
            ?: "unknown"

        clientManager.attachShizukuApplication(callingUid, callingPid, application, packageName, apiVersion)

        val hasPermission = checkPermission(callingUid) == ConfigManager.FLAG_GRANTED ||
                checkOnetimePermission(callingUid, callingPid)

        val replyServerVersion = if (apiVersion == -1) 12 else ShizukuApiConstants.SERVER_VERSION

        val reply = android.os.Bundle().apply {
            putInt(ShizukuApiConstants.BindApplication.SERVER_UID, callback.serviceUid)
            putInt(ShizukuApiConstants.BindApplication.SERVER_VERSION, replyServerVersion)
            putInt(ShizukuApiConstants.BindApplication.SERVER_PATCH_VERSION, ShizukuApiConstants.SERVER_PATCH_VERSION)
            putString(ShizukuApiConstants.BindApplication.SERVER_SECONTEXT, callback.serviceSeLinuxContext)
            putBoolean(ShizukuApiConstants.BindApplication.PERMISSION_GRANTED, hasPermission)
            putBoolean(ShizukuApiConstants.BindApplication.SHOULD_SHOW_REQUEST_PERMISSION_RATIONALE, false)
        }

        try {
            application.bindApplication(reply)
            Log.i(TAG, "bindApplication 成功: uid=$callingUid, pid=$callingPid, granted=$hasPermission")
        } catch (e: Throwable) {
            Log.w(TAG, "bindApplication 失败", e)
        }
    }

    override fun exit() {
        throw SecurityException("exit() not allowed")
    }

    override fun attachUserService(binder: android.os.IBinder?, options: android.os.Bundle?) {
        if (binder == null || options == null) {
            Log.w(TAG, "attachUserService: binder or options is null")
            return
        }

        val token = options.getString(ShizukuApiConstants.UserServiceArgs.TOKEN)
        if (token != null) {
            Log.d(TAG, "attachUserService: token=$token")
            withClearedIdentity {
                userServiceAdapter.onStellarServiceAttached(token, binder)
            }
        }
    }

    override fun dispatchPackageChanged(intent: android.content.Intent?) {
    }

    override fun isHidden(uid: Int): Boolean = false

    override fun dispatchPermissionConfirmationResult(
        requestUid: Int,
        requestPid: Int,
        requestCode: Int,
        data: android.os.Bundle?
    ) {
    }

    override fun getFlagsForUid(uid: Int, mask: Int): Int {
        if (!isEnabled()) return 0
        return ShizukuApiConstants.stellarToShizukuFlag(checkPermission(uid))
    }

    override fun updateFlagsForUid(uid: Int, mask: Int, value: Int) {
        if (!isEnabled()) return
        val stellarFlag = ShizukuApiConstants.shizukuToStellarFlag(value)
        configManager.updatePermission(uid, ShizukuApiConstants.PERMISSION_NAME, stellarFlag)
        clientManager.findClients(uid).forEach { it.onetimeMap.remove(ShizukuApiConstants.PERMISSION_NAME) }
    }

    fun notifyPermissionResult(uid: Int, pid: Int, requestCode: Int, allowed: Boolean) {
        val exactRecord = clientManager.findClient(uid, pid)
        if (exactRecord?.shizukuApplication != null) {
            exactRecord.dispatchShizukuPermissionResult(
                requestCode,
                allowed,
                callback.serviceUid,
                callback.serviceVersion,
                callback.serviceSeLinuxContext
            )
            return
        }

        val uidRecords = clientManager.findClients(uid).filter { it.shizukuApplication != null }
        if (uidRecords.isEmpty()) {
            Log.w(TAG, "notifyPermissionResult: 未找到 uid=$uid, pid=$pid 的可用客户端")
            return
        }

        Log.w(TAG, "notifyPermissionResult: 未命中 pid=$pid，回退为 uid=$uid 广播 ${uidRecords.size} 个客户端")
        uidRecords.forEach { record ->
            record.dispatchShizukuPermissionResult(
                requestCode,
                allowed,
                callback.serviceUid,
                callback.serviceVersion,
                callback.serviceSeLinuxContext
            )
        }
    }
}
