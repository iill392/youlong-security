package roro.stellar.manager.adb

/**
 * 本应用的 fake adbd 会广播成系统实例的形态；旧后缀与新后缀都必须过滤，
 * 否则管理器会把自己的配对端点当成系统 adbd。
 */
internal fun isSelfAdvertisedInstance(name: String?): Boolean {
    if (name == null) return false
    // NsdManager 遇到同名实例会追加 " (2)" / " (1769)"；先剥掉冲突后缀再判断。
    val base = name.trim().replace(Regex("\\s*\\(\\d+\\)$"), "")
    return base.startsWith("youlong")
            || base.contains("-youlong")
            || base.endsWith("-adbguard")
            || base.endsWith("-adbguard-pairing")
}

/** mDNS 只保留最新解析端口；同端口重复回调不触发界面，显式清除后允许新会话复用端口。 */
internal class PairingPortTracker {
    @Volatile
    var currentPort: Int = -1
        private set

    @Synchronized
    fun accept(candidate: Int): Int? {
        if (candidate !in 1..65535 || candidate == currentPort) return null
        currentPort = candidate
        return candidate
    }

    @Synchronized
    fun clear(): Boolean {
        val hadPort = currentPort > 0
        currentPort = -1
        return hadPort
    }

    @Synchronized
    fun clearIfCurrent(expectedPort: Int): Boolean {
        if (currentPort <= 0 || currentPort != expectedPort) return false
        currentPort = -1
        return true
    }
}
