package roro.stellar.server.shizuku

import roro.stellar.server.ClientManager
import roro.stellar.server.ConfigManager
import roro.stellar.server.userservice.UserServiceManager

interface ShizukuServiceCallback {
    val serviceUid: Int
    val serviceVersion: Int
    val serviceSeLinuxContext: String?

    val clientManager: ClientManager
    val configManager: ConfigManager
    val userServiceManager: UserServiceManager
    val managerAppId: Int
    val servicePid: Int

    fun getPackagesForUid(uid: Int): List<String>

    fun requestPermission(uid: Int, pid: Int, requestCode: Int)

    fun getSystemProperty(name: String?, defaultValue: String?): String

    fun setSystemProperty(name: String?, value: String?)

    fun newProcess(uid: Int, pid: Int, cmd: Array<String?>?, env: Array<String?>?, dir: String?): com.stellar.server.IRemoteProcess

    /**
     * 2026-11-08（喵喵喵~ 安全复核）：这个 uid 对应的应用是否被用户显式授权。
     *
     * <p>默认 **false（全拒）**：没有授权表就谁都不放行，宁可不兼容也不能白送 shell。
     * 实现方按包名查授权表。
     */
    fun isClientAuthorized(uid: Int): Boolean = false


    /**
     * 该应用是否被允许使用 addUserService（它自己的 Java 代码以 shell 身份运行）。
     * 这条路绕开所有命令级审查，必须单独开关，默认 **false**。
     */
    fun isUserServiceAuthorized(uid: Int): Boolean = false
}
