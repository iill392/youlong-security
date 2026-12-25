package roro.stellar.manager.startup

/** 启动日志去噪与“已被替换成功的瞬时失败”判定；只影响 UI，不掩盖真实失败。 */
internal object StartupLogPolicy {
    private val ENV_ASSIGNMENT = Regex("^[A-Za-z_][A-Za-z0-9_]*=.*")

    private fun errorMessage(line: String): String? {
        val trimmed = line.trim()
        return when {
            trimmed.startsWith("错误：") -> trimmed.substringAfter("错误：").trim()
            trimmed.startsWith("Error:") -> trimmed.substringAfter("Error:").trim()
            else -> null
        }
    }

    fun isRecoverableLaunchRace(message: String, binderReady: Boolean): Boolean {
        if (binderReady) return true
        val normalized = message.lowercase()
        return (normalized.contains("立即退出") || normalized.contains("immediately"))
                && (normalized.contains("信号 9") || normalized.contains("signal 9"))
    }

    fun filterOutput(raw: String, binderReady: Boolean): String =
        raw.lineSequence()
            .map { it.trim() }
            .filter { line ->
                if (line.isEmpty()) return@filter false
                if (ENV_ASSIGNMENT.matches(line)) return@filter false
                if (line.startsWith("/data/app/") && line.contains("libstellar.so")) return@filter false
                val message = errorMessage(line)
                if (message != null && isRecoverableLaunchRace(message, binderReady)) return@filter false
                true
            }
            .joinToString("\n")
}
