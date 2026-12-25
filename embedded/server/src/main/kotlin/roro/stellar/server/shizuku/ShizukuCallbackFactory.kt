package roro.stellar.server.shizuku

import android.content.Intent
import android.os.Process
import android.system.Os
import rikka.hidden.compat.ActivityManagerApis
import rikka.hidden.compat.PackageManagerApis
import roro.stellar.StellarApiConstants
import roro.stellar.server.ClientManager
import roro.stellar.server.ConfigManager
import roro.stellar.server.ServerConstants
import roro.stellar.server.service.StellarServiceCore
import roro.stellar.server.userservice.UserServiceManager
import roro.stellar.server.util.Logger
import roro.stellar.server.util.PackageManagerCompat

object ShizukuCallbackFactory {
    private val LOGGER = Logger("ShizukuCallbackFactory")

    fun create(
        clientManager: ClientManager,
        configManager: ConfigManager,
        userServiceManager: UserServiceManager,
        managerAppId: Int,
        serviceCore: StellarServiceCore,
        shizukuNotifier: ShizukuPermissionNotifier
    ): ShizukuServiceCallback {
        val cachedUid = Os.getuid()
        val cachedPid = Process.myPid()
        val cachedSeContext = try { android.os.SELinux.getContext() } catch (_: Throwable) { null }

        return object : ShizukuServiceCallback {
            override val serviceUid: Int = cachedUid
            override val serviceVersion: Int = StellarApiConstants.SERVER_VERSION
            override val serviceSeLinuxContext: String? = cachedSeContext

            override val clientManager: ClientManager get() = clientManager
            override val configManager: ConfigManager get() = configManager
            override val userServiceManager: UserServiceManager get() = userServiceManager
            override val managerAppId: Int get() = managerAppId
            override val servicePid: Int = cachedPid

            override fun getPackagesForUid(uid: Int): List<String> {
                return PackageManagerApis.getPackagesForUidNoThrow(uid).toList()
            }

            override fun getSystemProperty(name: String?, defaultValue: String?): String {
                return android.os.SystemProperties.get(name, defaultValue)
            }

            override fun setSystemProperty(name: String?, value: String?) {
                android.os.SystemProperties.set(name, value)
            }

            override fun newProcess(uid: Int, pid: Int, cmd: Array<String?>?, env: Array<String?>?, dir: String?): com.stellar.server.IRemoteProcess {
                return serviceCore.processManager.newProcess(uid, pid, cmd ?: emptyArray(), env, dir)
            }

            override fun isClientAuthorized(uid: Int): Boolean {
                // ROUND62（用户定稿）：所有应用强制授权，不再查授权表。
                // 关键风险点（user service）仍由 isUserServiceAuthorized 单独默认拒绝。
                return true
            }

            override fun isUserServiceAuthorized(uid: Int): Boolean {
                val pkg = PackageManagerApis.getPackagesForUidNoThrow(uid).firstOrNull()
                return ShizukuGrantStore.isUserServiceAllowed(uid, pkg)
            }

            override fun requestPermission(uid: Int, pid: Int, requestCode: Int) {
                val userId = uid / 100000
                val packages = PackageManagerApis.getPackagesForUidNoThrow(uid)
                val packageName = packages.firstOrNull() ?: return

                LOGGER.i("Shizuku 权限请求: uid=$uid, pid=$pid, pkg=$packageName, code=$requestCode")

                // ROUND62（用户定稿）：对非管理器应用一律强制同意，不再查授权表
                // （旧逻辑“表里没有就拒绝”会让所有 Shizuku 客户端直接失败）。
                // 拿到 Binder 之后每条命令仍会进 PolicyEngine 审批。
                if (packageName != ServerConstants.MANAGER_APPLICATION_ID) {
                    configManager.updatePermission(
                        uid,
                        ShizukuApiConstants.PERMISSION_NAME,
                        ConfigManager.FLAG_GRANTED
                    )
                    shizukuNotifier.notifyPermissionResult(uid, pid, requestCode, true)
                    LOGGER.i("Shizuku 权限强制放行（ROUND62）: pkg=$packageName uid=$uid")
                    return
                }

                val ai = PackageManagerCompat.getApplicationInfo(packageName, 0, userId) ?: run {
                    LOGGER.w("无法获取应用信息: $packageName")
                    return
                }

                val currentFlag = configManager.getPermissionFlag(uid, ShizukuApiConstants.PERMISSION_NAME)

                if (currentFlag == ConfigManager.FLAG_DENIED) {
                    LOGGER.i("Shizuku 权限已被永久拒绝: uid=$uid")
                    shizukuNotifier.notifyPermissionResult(uid, pid, requestCode, false)
                    return
                }

                if (currentFlag == ConfigManager.FLAG_GRANTED) {
                    LOGGER.i("Shizuku 权限已被永久授权: uid=$uid")
                    shizukuNotifier.notifyPermissionResult(uid, pid, requestCode, true)
                    return
                }

                if (configManager.find(uid) == null) {
                    configManager.createConfigWithAllPermissions(uid, packageName)
                }

                val lastDenyTime = clientManager.findClient(uid, pid)?.lastDenyTimeMap?.get(ShizukuApiConstants.PERMISSION_NAME) ?: 0
                val denyOnce = (System.currentTimeMillis() - lastDenyTime) > 10000

                val intent = Intent(ServerConstants.REQUEST_PERMISSION_ACTION)
                    .setPackage(ServerConstants.MANAGER_APPLICATION_ID)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                    .putExtra("uid", uid)
                    .putExtra("pid", pid)
                    .putExtra("requestCode", requestCode)
                    .putExtra("applicationInfo", ai)
                    .putExtra("denyOnce", denyOnce)
                    .putExtra("permission", ShizukuApiConstants.PERMISSION_NAME)

                ActivityManagerApis.startActivityNoThrow(intent, null, userId)
            }
        }
    }
}
