// ==========================================================================
// 游龙安全护盾 —— 新增文件（2026-10-31，用户需求）
// --------------------------------------------------------------------------
// 指令拦截白名单的「硬危险」规则：
//
//   白名单应用默认不再逐条询问用户，普通命令直接放行；
//   但只要命令/脚本出现以下行为，立即硬拦截（不询问、不可放行）：
//     · 针对游龙自身 com.youlong.hd / 配套工具 com.youlong.tool；
//     · 卸载、停用、冻结、强停、kill 这些应用；
//     · 对系统设置、SystemUI、设置提供者、权限控制器等系统关键组件
//       做卸载、停用、冻结、强停；
//     · 任意包含 youlong 的命令（延续原有保护）。
//
// 本对象不负责弹窗/审计，只返回命中原因；调用方统一走 Block 分支。
// ==========================================================================

package roro.stellar.server.service.process.policy

import java.util.Locale

object HardBlockRules {

    private const val SELF = "(?:com\\.youlong\\.hd|com\\.youlong\\.tool)"

    /**
     * 系统关键组件：AOSP + 主流厂商设置/SystemUI/安全中心/桌面/安装器。
     * 只匹配真正的包名，避免误伤普通字符串。
     */
    private const val SYSTEM =
        "(?:" +
            "com\\.android\\.(?:settings|systemui|packageinstaller|permissioncontroller|shell|phone|providers\\.settings|server\\.telecom|providers\\.telephony)" +
            "|com\\.google\\.android\\.(?:packageinstaller|permissioncontroller)" +
            "|com\\.(?:vivo|bbk|iqoo|miui|xiaomi|huawei|honor|oppo|coloros|oplus|realme|oneplus)\\.[A-Za-z0-9_.]*" +
            "(?:settings|systemui|securitycenter|safecenter|launcher|packageinstaller|home)[A-Za-z0-9_.]*" +
            ")"

    /** 卸载/停用/冻结/强停/杀进程操作。 */
    private const val FREEZE =
        "(?:" +
            "pm\\s+(?:uninstall|disable-user|disable|suspend|hide|clear)" +
            "|cmd\\s+package\\s+(?:uninstall|disable-user|disable|suspend|hide|clear|set-user-restriction)" +
            "|am\\s+(?:force-stop|kill|kill-all)" +
            "|kill(?:all)?" +
            "|pkill" +
            ")"

    private val SELF_OP = Regex(
        "(?is)(?:$FREEZE)[\\s\\S]{0,200}?$SELF|$SELF[\\s\\S]{0,200}?(?:$FREEZE)",
        RegexOption.IGNORE_CASE
    )

    private val SYSTEM_OP = Regex(
        "(?is)(?:$FREEZE)[\\s\\S]{0,200}?$SYSTEM|$SYSTEM[\\s\\S]{0,200}?(?:$FREEZE)",
        RegexOption.IGNORE_CASE
    )

    /**
     * 2026-12-05（用户定稿）：恢复“疑似拼接 youlong”的启发式。
     * 该规则只应在**非白名单**应用上生效；白名单应用只拦真实 youlong 字符串，
     * 由各入口在调用 detect 前先做白名单放行。
     */
    private val YOULONG_CONCAT = Regex(
        "(?is)(?:y[\\s'\"`$(){}+._-]*o[\\s'\"`$(){}+._-]*u[\\s'\"`$(){}+._-]*l" +
                "[\\s'\"`$(){}+._-]*o[\\s'\"`$(){}+._-]*n[\\s'\"`$(){}+._-]*g)" +
                "|(?:you[a-z0-9_$'\"`{}().\\-;=:,\\s]{0,30}?long)",
        RegexOption.IGNORE_CASE
    )

    private val SETTINGS_OP = Regex(
        "(?is)\\bsettings\\s+put\\s+(?:secure|global|system)\\b"
    )
    private val SUSPEND_OP = Regex(
        "(?is)\\bpm\\s+suspend\\b|\\bcmd\\s+package\\s+suspend\\b|\\bam\\s+suspend\\b"
    )
    private val POWER_OP = Regex(
        "(?is)(^|[;&|\\n]\\s*)(reboot|shutdown|poweroff)\\b|\\bsvc\\s+power\\s+(reboot|shutdown)\\b"
    )
    private val ENCODED_OP = Regex(
        "(?is)\\bbase64\\s+(?:-d|--decode)\\b|\\beval\\b|" +
                "\\b(?:openssl|gpg|xxd)\\b[^\\n|]*\\|[^\\n]*(?:sh|bash)\\b"
    )

    private fun looksConcatenatedYoulong(text: String): Boolean {
        // 2026-12-05（用户定稿）：不要求连续、不要求顺序。
        // 只要同时出现 y、o、o、u、l、n、g 这些字母，就视为疑似 youlong。
        val lower = text.lowercase()
        val required = mapOf(
            'y' to 1, 'o' to 2, 'u' to 1, 'l' to 1, 'n' to 1, 'g' to 1
        )
        for ((ch, need) in required) {
            var count = 0
            for (c in lower) if (c == ch) count++
            if (count < need) return false
        }
        return true
    }

    /**
     * 2026-11-28：真实 youlong 字符串最高优先级保护。
     * 2026-12-05：恢复拼接启发式，返回明确的“疑似拼接”原因。
     */
    @JvmStatic
    fun detect(text: String?): String? {
        if (text.isNullOrBlank()) return null

        // 1) 任何 youlong 关键字：延续原有最高优先级保护。
        if (Regex("(?i)youlong").containsMatchIn(text)) {
            return "命令/脚本包含 youlong，可能针对游龙安全护盾或配套工具"
        }

        // 2) 疑似用引号、变量、点号、空格拼接出来的 youlong。
        //    仅非白名单入口会走到这里；白名单在调用前已放行。
        if (looksConcatenatedYoulong(text)) {
            return "命令/脚本疑似拼接 youlong，可能试图绕过关键字检测"
        }

        // 2026-12-06（用户定稿）：挂起其它应用、关机/重启、加密执行直接拒绝。
        if (SETTINGS_OP.containsMatchIn(text)) {
            return "命令试图修改系统安全设置，已直接阻止"
        }
        if (SUSPEND_OP.containsMatchIn(text)) {
            return "命令试图挂起其它应用，已直接阻止"
        }
        if (POWER_OP.containsMatchIn(text)) {
            return "命令试图关机/重启设备，已直接阻止"
        }
        if (ENCODED_OP.containsMatchIn(text)) {
            return "命令疑似加密/编码执行，无法审计真实内容，已直接阻止"
        }

        // 3) 针对游龙自身/配套工具的卸载、停用、冻结、强停、kill。
        if (SELF_OP.containsMatchIn(text)) {
            return "命令/脚本试图卸载、冻结或停止游龙安全护盾/游龙工具"
        }

        // 4) 针对系统设置/SystemUI 等关键组件的卸载、停用、冻结、强停。
        if (SYSTEM_OP.containsMatchIn(text)) {
            return "命令/脚本试图卸载、冻结或停止系统设置/SystemUI 等关键组件"
        }

        return null
    }
}
