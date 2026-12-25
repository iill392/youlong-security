package roro.stellar.manager.startup.worker

/** ping 只表示 Binder 对象还活着；明确要求强制重启时不能拿它取消恢复。 */
internal object LaunchRecoveryPolicy {
    fun shouldSkipWorker(restartMode: Boolean, ping: Boolean): Boolean =
        !restartMode && ping

    fun shouldForceRestart(forceRestart: Boolean, ping: Boolean): Boolean =
        forceRestart

    fun workName(restartMode: Boolean): String =
        if (restartMode) "stellar_adb_boot_restart" else "stellar_adb_boot_start"

    fun shouldCancelOtherQueue(restartMode: Boolean): Boolean =
        restartMode
}
