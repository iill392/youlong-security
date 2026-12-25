// ==========================================================================
// 游龙安全护盾 —— 新增文件（非上游 Stellar 文件）
// --------------------------------------------------------------------------
// 命令分类（2026-12-02 用户定稿）：
//   · BLOCK：针对本产品、批量冻结/卸载、无障碍写入、持久化、编码/动态执行、
//            删除系统/数据、重启/格式化、写块设备、重挂载、设备管理员等；
//   · ASK  ：安装/卸载/冻结普通应用、改普通设置等中等风险动作；
//   · 其余  ：默认放行，不再为“未知命令/查询”弹审批。
//
// 与 MPL-2.0 的关系：本文件是本工程新增，不是上游派生文件。
// ==========================================================================

package roro.stellar.server.service.process.policy

object DangerousScriptDetector {

    enum class Action { BLOCK, ASK }

    data class Detection(val action: Action, val label: String)

    private class Rule(val action: Action, val label: String, val regex: Regex)

    private val RULES: List<Rule> = listOf(
        // 针对本产品：一律 BLOCK
        Rule(Action.BLOCK, "含 youlong 关键字", Regex("(?i)youlong")),
        Rule(
            Action.BLOCK,
            "卸载/冻结游龙安全护盾",
            Regex(
                "(?i)\\b(?:pm\\s+(?:uninstall|disable-user|disable|suspend|hide|clear)|" +
                        "cmd\\s+package\\s+(?:uninstall|disable-user|disable|suspend|hide)|" +
                        "am\\s+force-stop)[^\\n]*(?:com\\.youlong\\.hd|youlong|stellar_guard)"
            )
        ),

        // 批量冻结 / 卸载：BLOCK
        Rule(
            Action.BLOCK,
            "批量冻结应用",
            Regex("(?i)(?:pm\\s+disable-user|cmd\\s+package\\s+disable-user)[^\\n]*(\\s-a\\b|--all\\b)")
        ),
        Rule(
            Action.BLOCK,
            "批量卸载应用",
            Regex("(?i)(?:pm\\s+uninstall|cmd\\s+package\\s+uninstall)[^\\n]*(\\s-a\\b|--all\\b)")
        ),
        Rule(
            Action.BLOCK,
            "枚举应用后批量处置",
            Regex(
                "(?is)(?:pm|cmd\\s+package)\\s+list\\s+packages[\\s\\S]{0,3000}?" +
                        "(?:pm\\s+(disable-user|disable|uninstall|suspend|hide)|" +
                        "cmd\\s+package\\s+(disable-user|disable|uninstall|suspend|hide))"
            )
        ),
        Rule(Action.BLOCK, "批量停止进程", Regex("(?i)\\b(killall|pkill)\\b")),
        Rule(Action.BLOCK, "强制停止全部应用", Regex("(?i)am\\s+(kill-all|force-stop\\s+[\"']?\\*)")),
        Rule(Action.BLOCK, "前台应用杀手", Regex("(?is)dumpsys\\s+window[\\s\\S]{0,400}?am\\s+force-stop")),

        // 系统破坏：BLOCK
        Rule(
            Action.BLOCK,
            "删除系统/数据目录",
            Regex(
                "(?i)\\brm\\s+(-[a-z]*[rf][a-z]*\\s+)+" +
                        "(/|/system|/sdcard|/data|/data/app|/data/data|/data/system)(\\s|/|$)"
            )
        ),
        Rule(Action.BLOCK, "重启/关机", Regex("(?i)\\b(reboot|shutdown|poweroff)\\b")),
        Rule(Action.BLOCK, "格式化/擦除分区", Regex("(?i)\\b(mkfs(\\.\\w+)?|wipe\\s+(data|system|cache))\\b")),
        Rule(Action.BLOCK, "直接写块设备", Regex("(?i)\\bdd\\s+[^\\n]*of=/dev/block")),
        Rule(Action.BLOCK, "重新挂载系统分区", Regex("(?i)\\bmount\\s+[^\\n]*remount\\b")),

        // 无障碍 / 持久化 / 编码执行：BLOCK
        Rule(
            Action.BLOCK,
            "静默修改无障碍服务",
            Regex("(?i)settings\\s+put\\s+secure\\s+(enabled_accessibility_services|accessibility_enabled)")
        ),
        Rule(Action.BLOCK, "持久化看门狗（nohup）", Regex("(?i)\\bnohup\\b")),
        Rule(
            Action.BLOCK,
            "编码/解密后执行",
            Regex(
                "(?i)(base64\\s+(-d|--decode)|openssl\\s+(enc|aes|des|rsautl|pkeyutl)|" +
                        "gpg\\s+(--decrypt|-d)|xxd\\s+-r|\\beval\\b)"
            )
        ),

        // 安装：ASK（不再直接 BLOCK）
        Rule(
            Action.ASK,
            "通过 shell 安装应用",
            Regex("(?i)\\b(?:pm\\s+install(?:-existing)?|cmd\\s+package\\s+install(?:-existing)?)\\b")
        ),
        // 普通应用的卸载/冻结/强停：ASK；针对游龙/保护目标由上面的规则先 BLOCK。
        Rule(
            Action.ASK,
            "卸载/冻结/强停应用",
            Regex("(?i)\\b(?:pm\\s+(?:uninstall|disable-user|disable|suspend|hide|clear)|" +
                    "cmd\\s+package\\s+(?:uninstall|disable-user|disable|suspend|hide)|" +
                    "am\\s+(?:force-stop|kill))\\b")
        ),
        // 普通设置/权限：ASK（无障碍已在上面 BLOCK）
        Rule(
            Action.ASK,
            "修改系统设置/权限",
            Regex("(?i)\\b(?:settings\\s+put|appops\\s+set|pm\\s+(?:grant|revoke))\\b")
        ),

        // 中文脚本/提示文案里直接写明的批量操作
        Rule(
            Action.BLOCK,
            "中文批量操作描述",
            Regex("冻结所有应用|卸载所有应用|禁用所有应用|清除所有应用|删除所有应用")
        )
    )

    /**
     * @return 命中的规则；未命中返回 null（默认放行）
     */
    fun detect(script: String?): Detection? {
        if (script.isNullOrBlank()) return null
        // 2026-12-03：八进制/编码生成器直接喂 shell，统一按加密/动态载荷硬拦截。
        if (looksEncodedShellPayload(script)) {
            return Detection(Action.BLOCK, "编码/动态 shell 载荷")
        }
        // 2026-12-02：先还原 printf/echo | sh 的静态载荷，避免只看到 printf 就误判低风险。
        val payload = ShellPayloadResolver.resolve(script)
        if (payload.dynamic) return Detection(Action.BLOCK, "动态 shell 管道载荷无法审计")
        for (r in RULES) {
            if (r.regex.containsMatchIn(payload.resolvedText)) return Detection(r.action, r.label)
        }
        return null
    }

    private fun looksEncodedShellPayload(text: String): Boolean {
        val t = text.lowercase()
        val shellPipe = t.contains("| sh") || t.contains("|sh")
                || t.contains("| bash") || t.contains("|bash")
        if (!shellPipe) return false
        return t.contains("printf") || t.contains("echo")
                || t.contains("base64") || t.contains("xxd") || t.contains("openssl")
                || t.contains("gpg") || t.contains("eval")
    }
}
