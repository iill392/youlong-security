package roro.stellar.server.service.process.policy

/**
 * 危险等级的**唯一判定点**（喵喵喵~ 2026-11-08 要求）。
 *
 * <p>背景：原来「卸载类必须显示最高」这条口径要在 PolicyEngine、CommandInterceptor、
 * ProcessManager、StdinGateway 好几处各写一遍，结果 `pm uninstall` 在包管理确认框里
 * 显示成了 `80/100 · 高`（80 是 high 的显示下限，说明判定本身给了 high）。
 *
 * <p>现在所有"这次该显示什么等级"的判断都走这里：调用方只负责给出命令原文和
 * 分析结果，等级映射只此一处。以后加规则只改这个文件。
 */
object RiskLevel {

    /**
     * 命中即 **critical（最高）**：卸载/停用/挂起/清数据、改系统设置、appops、
     * 重启，以及任何针对本产品自己的操作。
     */
    private val CRITICAL_WORDS = arrayOf(
        "pm uninstall", "pm disable", "pm disable-user", "pm suspend", "pm unsuspend",
        "pm hide", "pm clear", "pm set-user-restriction",
        "appops set", "settings put", "reboot", "svc ",
        "com.youlong.hd", "youlong", "stellar_guard", "shizuku_server", "stellar_server"
    )

    /** 命中即 **high（高）**：安装、强停、权限授予/回收、文件/属性改动。 */
    private val HIGH_WORDS = arrayOf(
        "pm install", "am force-stop", "am kill", "pm grant", "pm revoke",
        "chmod", "chown", "mount", "setprop", "rm -", "mv ", "cp "
    )

    /**
     * 返回 "critical" / "high" / "medium"。
     *
     * <p>硬规则优先，且不会被分数覆盖：命中病毒库信号、受保护目标、系统关键组件、
     * 策略篡改，一律 critical。
     */
    fun forFacts(facts: ScriptFacts?, text: String): String {
        if (facts != null) {
            if (facts.protectedTargets.isNotEmpty() ||
                facts.systemTargets.isNotEmpty() ||
                facts.policyTamper ||
                facts.signals.any { it.contains("病毒") || it.contains("恶意") }
            ) {
                return "critical"
            }
        }
        val t = text.lowercase()
        for (w in CRITICAL_WORDS) {
            if (t.contains(w)) return "critical"
        }
        for (w in HIGH_WORDS) {
            if (t.contains(w)) return "high"
        }
        return "medium"
    }
}
