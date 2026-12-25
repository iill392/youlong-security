// ==========================================================================
// 说明：本文件是**本工程新增**（不是上游 Stellar 文件），因此不受 MPL-2.0
//       第 3.4 条「被修改文件需带修改声明」的约束；此处仅作来源与合规说明。
//
// 新增内容：命令安全拦截的弹窗投递与用户答复等待（详见文件内注释）。
// 合规相关：它属于「与 MPL 代码并置的独立文件」（MPL-2.0 第 3.3 条 Larger Work），
//           本产品以 Apache-2.0 发布本文件；它调用 MPL 覆盖的 Stellar 服务端代码
//           仅通过既有内部 API，未复制或修改 MPL 代码本身。
// ==========================================================================

// ==========================================================================
// 游龙安全护盾 —— 新增文件（非上游 Stellar 文件）
// --------------------------------------------------------------------------
// 用途：把「命令被拦截 / 需要用户确认」这件事变成用户看得见的一次弹窗，
//       并在需要确认时把用户在弹窗上的选择回传给正在等待的服务端线程。
//
// 通信方式（服务端 <-> 管理器）：
//   服务端（uid 2000 shell）把请求写进 /data/local/tmp/stellar_guard/，
//   再把该文件路径通过 Intent 交给管理器侧的 CommandGuardActivity；
//   管理器读完请求后，把 "ALLOW" / "DENY" / "ACKNOWLEDGED" 写回同目录的
//   同名 .resp 文件；服务端轮询该文件拿到答复。
//
//   为什么不走 Binder：Stellar 的 AIDL 接口是上游定义的，新增一个「回传确认
//   结果」的方法要改 AIDL 与协议（并影响兼容性）；用文件握手完全不触碰上游
//   接口，且 /data/local/tmp 对服务端(shell)始终可写。
//
// ==========================================================================

package roro.stellar.server.service.process

import android.content.Intent
import rikka.hidden.compat.ActivityManagerApis
import roro.stellar.server.ServerConstants
import roro.stellar.server.util.Logger
import java.io.File
import java.util.concurrent.atomic.AtomicLong

object CommandGuard {

    private val LOGGER = Logger("CommandGuard")

    /** 握手目录。shell 身份可读写；管理器侧用自己的 shell 权限写入答复。 */
    private val DIR: File = File("/data/local/tmp/stellar_guard")

    init {
        // 服务端进程第一次用到本对象时做一次历史文件清理（App 身份删不动这个目录）
        runCatching { janitor() }
    }

    /** 用户确认的最长等待时间：超时即视为拒绝（安全默认）。 */
    /**
     * 用户确认的最长等待时间：超时即视为拒绝（安全默认）。
     *
     * 2026-11-08（喵喵喵~）：从 30 秒降到 20 秒，和 Shizuku hook 侧保持一致，
     * 避免两条通道「有时快有时慢」。真正的兜底是下面的可见性校验和心跳检查。
     */
    private const val CONFIRM_TIMEOUT_MS = 20_000L

    /** 拉起确认框后，等「界面真的出现」的最长时间（超时按无法弹窗拒绝）。 */
    private const val UI_SHOWN_TIMEOUT_MS = 2_500L

    /** App 心跳超过这个时长没更新，判定守卫已不在（灭屏冻结/被杀）。 */
    private const val GUARD_STALE_MS = 15_000L

    /** 拦截告警弹窗的最长等待时间：只为确保用户看到说明，命令本身已拒绝。 */
    private const val BLOCK_ACK_TIMEOUT_MS = 8_000L

    /**
     * 2026-11-08（喵喵喵~）：握手目录 janitor。
     *
     * 只会清**超过 1 小时**的 `.resp` / `.shown`；当前请求的文件时间和现在差不到 1 小时，
     * 不会被误删。以前 `cleanup` 只清当次请求，目录里堆了 378 个 0666 的历史文件，
     * 既是噪音也会误导排查。
     */
    fun janitor() {
        try {
            val cutoff = System.currentTimeMillis() - 60L * 60L * 1000L
            DIR.listFiles()?.forEach { f ->
                val n = f.name
                if (!(n.endsWith(".resp") || n.endsWith(".shown"))) return@forEach
                if (f.lastModified() < cutoff) runCatching { f.delete() }
            }
        } catch (_: Throwable) {
            // 清理失败不影响拦截功能
        }
    }

    /** 轮询间隔。 */
    private const val POLL_INTERVAL_MS = 150L

    /** 请求文件里「命令」字段的长度上限，避免超长脚本把文件撑爆。 */
    private const val MAX_CMD_LEN = 4000

    private val SEQ = AtomicLong(0)

    const val KIND_ALERT = "block"
    const val KIND_CONFIRM = "confirm"

    const val REPLY_ALLOW = "ALLOW"
    const val REPLY_DENY = "DENY"
    const val REPLY_ACK = "ACKNOWLEDGED"

    /**
     * 2026-10-23（用户需求）：「始终允许」。
     * 管理器弹窗的第三个按钮；服务端收到后除了放行这次，还会把
     * 「调用方包名 + 这条指令」记进 CommandAlwaysAllow，下次同一应用执行
     * 同一条指令不再询问（换指令仍询问）。
     *
     * 注意：前缀必须与 REPLY_ALLOW 区分开 —— "ALWAYS_ALLOW" 不以 "ALLOW"
     * 开头，所以不会误走「允许一次」分支。
     */
    const val REPLY_ALWAYS = "ALWAYS_ALLOW"

    // 2026-10-24 新增（《游龙 Shizuku 防御方案》）：脚本级审批。
    const val KIND_POLICY = "policy"

    /** 脚本级审批的「始终允许该能力」。 */
    const val REPLY_ALLOW_ALWAYS = "ALLOW_ALWAYS"

    /** 脚本级审批结果。 */
    data class PolicyReply(val allowed: Boolean, val always: Boolean)

    /**
     * 弹一个「已被拦截」告警框。不等待用户操作（命令已经被拒绝了，
     * 用户点不点「好的」都不影响结果）。
     */
    fun showBlockedAlert(
        packageName: String?,
        command: String,
        reason: String,
        userId: Int,
        // 2026-10 新增：命令分析得出的风险类型（system / bulk / admin / normal）
        riskKind: String = "normal",
        // 2026-10 第 19 轮：危险程度与给用户看的分析
        riskLevel: String = "critical",
        analysis: String = "极高风险：该命令已被安全策略直接阻止。"
    ) {
        val id = nextId()
        val request = writeRequest(
            id, KIND_ALERT, packageName, command, reason, riskKind, riskLevel, analysis
        )
        if (request == null) {
            LOGGER.w("告警框请求文件写入失败，跳过弹窗")
            return
        }
        if (!launch(
                id, KIND_ALERT, packageName, command, reason, request, userId,
                riskKind, riskLevel, analysis
            )
        ) {
            LOGGER.w("告警框拉起失败")
            cleanup(id)
            return
        }

        // 2026-10 第 19 轮（用户需求）：拦截必须有弹窗。
        // 这里短暂等待用户点一下「好的」，既保证弹窗真的展示出来，也让调用方
        // 的 SecurityException 在用户看到说明之后才返回。
        val deadline = System.currentTimeMillis() + BLOCK_ACK_TIMEOUT_MS
        val response = File(DIR, "$id.resp")
        while (System.currentTimeMillis() < deadline) {
            try {
                if (response.isFile && response.length() > 0) {
                    LOGGER.i("用户已看到拦截弹窗: %s", packageName)
                    cleanup(id)
                    return
                }
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        LOGGER.w("拦截弹窗等待确认超时（%d ms），命令仍保持阻止", BLOCK_ACK_TIMEOUT_MS)
        cleanup(id)
    }

    /**
     * 弹一个「是否允许」确认框，并阻塞等待用户选择。
     *
     * <p>调用方是 binder 线程；等待期间该线程被占用，这是有意为之——
     * 命令必须等用户答复后才能决定是否执行。
     *
     * @return true 表示用户允许；超时、异常、管理器未响应一律返回 false。
     */
    fun askForConfirmation(
        packageName: String?,
        command: String,
        reason: String,
        userId: Int,
        // 2026-10 新增：命令分析得出的风险类型（system / bulk / admin / normal）
        riskKind: String = "normal",
        // 2026-10 第 19 轮：危险程度与给用户看的分析
        riskLevel: String = "medium",
        analysis: String = "中风险：请确认命令来源可信。",
        // 2026-10-18：调用方是否在指令拦截白名单中
        whitelisted: Boolean = false
    ): Boolean {
        val id = nextId()
        val request = writeRequest(
            id, KIND_CONFIRM, packageName, command, reason, riskKind, riskLevel, analysis, whitelisted
        )
        if (request == null) {
            LOGGER.w("确认框请求文件写入失败，按拒绝处理")
            return false
        }
        if (!launch(
                id, KIND_CONFIRM, packageName, command, reason, request, userId,
                riskKind, riskLevel, analysis, whitelisted
            )
        ) {
            LOGGER.w("确认框拉起失败，按拒绝处理")
            cleanup(id)
            return false
        }

        // 拉起成功 != 用户看得见：后台启动 Activity 时 am start 也返回 0，
        // 但界面不会出现，客户端会白等满 20 秒。这里要求界面在 2.5 秒内给出就绪标记。
        if (!waitUiShown(id)) {
            LOGGER.w("确认框没有出现在屏幕上，按拒绝处理（DENY_NO_UI）")
            audit("DENY_NO_UI", packageName, command, riskLevel)
            cleanup(id)
            return false
        }

        val deadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS
        val response = File(DIR, "$id.resp")
        var lastBeatCheck = 0L
        while (System.currentTimeMillis() < deadline) {
            try {
                // 守卫还活着吗？灭屏冻结/被杀时弹窗不可能被点，别让客户端白等。
                val now = System.currentTimeMillis()
                if (now - lastBeatCheck > 1000L) {
                    lastBeatCheck = now
                    if (!guardAlive()) {
                        LOGGER.w("守卫心跳过期，按拒绝处理（DENY_NO_GUARD）")
                        audit("DENY_NO_GUARD", packageName, command, riskLevel)
                        cleanup(id)
                        return false
                    }
                }
                if (response.isFile && response.length() > 0) {
                    val text = verifiedReply(id, runCatching { response.readText() }.getOrDefault(""))
                    if (text.isEmpty()) {      // token 对不上：当成没有回执，继续等
                        Thread.sleep(POLL_INTERVAL_MS)
                        continue
                    }
                    val reply = text.uppercase()
                    // 2026-10-23（用户需求）：用户选择「始终允许」。
                    // 先记住「调用方包名 + 这条指令」，本次直接放行。
                    // 是否命中、是否还允许，最终仍由 CommandInterceptor 的规则 1
                    // 把关：含 youlong 的命令在上一步就已经被 Block，进不到这里。
                    if (reply.startsWith(REPLY_ALWAYS)) {
                        // 2026-12-06（用户定稿）：不再保留“始终允许”，只按允许一次处理。
                        LOGGER.i("旧客户端返回始终允许，降级为允许一次: pkg=%s", packageName)
                        cleanup(id)
                        return true
                    }
                    val allow = reply.startsWith(REPLY_ALLOW)
                    LOGGER.i("用户%s了对 %s 的命令", if (allow) "允许" else "拒绝", packageName)
                    // 答复已读取，请求/答复文件不再需要，顺手清掉，
                    // 避免 /data/local/tmp/stellar_guard 里越积越多。
                    cleanup(id)
                    return allow
                }
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                LOGGER.w("等待用户确认被中断，按拒绝处理")
                cleanup(id)
                return false
            }
        }
        LOGGER.w("等待用户确认超时（%d ms），按拒绝处理", CONFIRM_TIMEOUT_MS)
        cleanup(id)
        return false
    }

    // ------------------------------------------------------------------
    // 2026-10-24 新增（《游龙 Shizuku 防御方案》）：脚本级审批
    // ------------------------------------------------------------------

    /**
     * 弹一个「脚本级」审批框并阻塞等待用户选择。
     *
     * 与管理器 `CommandGuardActivity` 的协议（kind=policy）：
     *   · 请求文件 / Intent 里带 scopeId / scopeLabel / score / command / script；
     *   · 答复 token：DENY（默认拒绝）/ ALLOW（允许一次）/ ALLOW_ALWAYS（始终允许该能力）。
     *
     * 超时、异常、管理器未响应一律按拒绝处理（安全默认）。
     */
    fun askPolicyConfirmation(
        packageName: String?,
        scopeId: String,
        scopeLabel: String,
        reason: String,
        analysis: String,
        riskLevel: String,
        score: Int,
        command: String,
        script: String,
        userId: Int
    ): PolicyReply {
        val id = nextId()
        val request = writePolicyRequest(
            id, packageName, scopeId, scopeLabel, reason, analysis, riskLevel, score, command, script
        )
        if (request == null) {
            LOGGER.w("脚本审批请求写入失败，按拒绝处理")
            return PolicyReply(false, false)
        }
        if (!launchPolicy(
                id, packageName, scopeId, scopeLabel, reason, analysis, riskLevel, score,
                command, script, request, userId
            )
        ) {
            LOGGER.w("脚本审批框拉起失败，按拒绝处理")
            cleanup(id)
            return PolicyReply(false, false)
        }

        if (!waitUiShown(id)) {
            LOGGER.w("脚本审批框没有出现在屏幕上，按拒绝处理（DENY_NO_UI）")
            audit("DENY_NO_UI", packageName, command, riskLevel)
            cleanup(id)
            return PolicyReply(false, false)
        }

        val deadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS
        val response = File(DIR, "$id.resp")
        var lastBeatCheck = 0L
        while (System.currentTimeMillis() < deadline) {
            try {
                val now = System.currentTimeMillis()
                if (now - lastBeatCheck > 1000L) {
                    lastBeatCheck = now
                    if (!guardAlive()) {
                        LOGGER.w("守卫心跳过期，按拒绝处理（DENY_NO_GUARD）")
                        audit("DENY_NO_GUARD", packageName, command, riskLevel)
                        cleanup(id)
                        return PolicyReply(false, false)
                    }
                }
                if (response.isFile && response.length() > 0) {
                    val verified = verifiedReply(
                        id,
                        runCatching { response.readText() }.getOrDefault("")
                    )
                    if (verified.isEmpty()) {   // token 对不上：当成没有回执，继续等
                        Thread.sleep(POLL_INTERVAL_MS)
                        continue
                    }
                    val reply = verified.uppercase()
                    val always = false
                    val allowed = reply.startsWith(REPLY_ALLOW_ALWAYS) ||
                            reply.startsWith(REPLY_ALLOW)
                    LOGGER.i(
                        "脚本审批：pkg=%s, allowed=%s, always=%s",
                        packageName, allowed, always
                    )
                    cleanup(id)
                    return PolicyReply(allowed, always)
                }
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                cleanup(id)
                return PolicyReply(false, false)
            }
        }
        LOGGER.w("脚本审批等待超时（%d ms），按拒绝处理", CONFIRM_TIMEOUT_MS)
        cleanup(id)
        return PolicyReply(false, false)
    }

    // ------------------------------------------------------------------
    // 内部实现
    // ------------------------------------------------------------------

    /**
     * 等「界面真的出现在屏幕上」的就绪标记（`<id>.shown`）。
     *
     * 管理器侧 CommandGuardActivity 在 onCreate 里写这个标记；如果 Activity
     * 因为后台限制根本没被创建，标记永远不会出现——这正是"客户端白等"的场景。
     */
    private fun waitUiShown(id: Long): Boolean {
        val shown = File(DIR, "$id.shown")
        val deadline = System.currentTimeMillis() + UI_SHOWN_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (shown.isFile && shown.length() > 0) return true
            try {
                Thread.sleep(POLL_INTERVAL_MS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    /**
     * 校验答复里的 token，返回去掉 token 的正文（如 "ALLOW"）。
     * 对不上返回空串 —— 调用方继续等待，绝不把可疑答复当作用户选择。
     */
    private fun verifiedReply(id: Long, raw: String): String {
        val text = raw.trim()
        if (text.isEmpty()) return ""
        val suffix = ":" + tokenOf(id)
        if (!text.endsWith(suffix)) return ""
        return text.substring(0, text.length - suffix.length).trim()
    }

    /** App 每轮轮询都会写心跳；超过 15 秒没更新说明它被冻结或已退出。 */
    private fun guardAlive(): Boolean {
        val beat = File(DIR, "guard_heartbeat")
        if (!beat.isFile) return false
        return System.currentTimeMillis() - beat.lastModified() < GUARD_STALE_MS
    }

    /** 弹窗不可用类拒绝要留下审计，否则用户只看到"命令失败"，不知道是被谁拦的。 */
    private fun audit(decision: String, packageName: String?, command: String, riskLevel: String) {
        try {
            val line = """{"ts":"${System.currentTimeMillis()}","source":"guard","pkg":"${packageName ?: ""}",""" +
                """"uid":"","kind":"guard","riskLevel":"$riskLevel","decision":"$decision",""" +
                """"argv":"${command.take(200).replace("\\", "\\\\").replace("\"", "\\\"")}"}"""
            File(DIR, "shell_audit.jsonl").appendText(line + "\n")
        } catch (t: Throwable) {
            LOGGER.w(t, "写拦截审计失败")
        }
    }

    private fun nextId(): Long {
        // 2026-11-08（喵喵喵~）：文件名不能可猜。和 hook 侧一致：
        // 毫秒左移 20 位异或 20 位随机数，避免别人提前抢写 $id.resp。
        val beat = System.currentTimeMillis() shl 20
        val rnd = java.security.SecureRandom().nextInt(1 shl 20).toLong()
        return beat xor rnd xor (SEQ.incrementAndGet() and 0x3F)
    }

    /** 每次进程启动生成一个机密，用来派生每个请求的回执 token。 */
    private val SUBMIT_SECRET: Long =
        java.security.SecureRandom().nextLong() or 1L

    /**
     * 回执 token：只把 id 传给管理器（经 Intent extra），答复必须以
     * `<VERB>:<token>` 的形式回来，服务端校验一致才认。
     *
     * 为什么需要：`.resp` 是 shell 预创建、chmod 0666 的握手文件，
     * 任何能写它的身份都可能抢着写一个 `ALLOW` 进去。token 让"写进去"
     * 不等于"被接受"——猜不到 token，抢写的答复会被忽略。
     */
    private fun tokenOf(id: Long): String =
        java.lang.Long.toHexString((id xor SUBMIT_SECRET) * -7046029254386353131L)

    /**
     * 把请求写成 key=value 文本文件。命令原文可能含换行，统一把换行替换成
     * " ⏎ " 以便单行存放（只影响展示，不影响判定——判定早已完成）。
     */
    private fun writeRequest(
        id: Long,
        kind: String,
        packageName: String?,
        command: String,
        reason: String,
        // 2026-10 新增：风险类型，写进请求文件供弹窗使用
        riskKind: String = "normal",
        // 2026-10 第 19 轮：危险程度 + 给用户看的分析
        riskLevel: String = "medium",
        analysis: String = "中风险：请确认命令来源可信。",
        // 2026-10-18：指令拦截白名单标记
        whitelisted: Boolean = false
    ): String? {
        return try {
            if (!DIR.exists() && !DIR.mkdirs()) {
                LOGGER.w("无法创建握手目录 %s", DIR.absolutePath)
                return null
            }
            // 收紧目录权限：0711 = 属主(shell)可读写、其它身份只能穿过不能列目录。
            // /data/local/tmp 本身也是 0711，普通应用连目录项都看不到，
            // 因此第三方应用无法读取请求内容或伪造答复文件。
            runCatching {
                Runtime.getRuntime().exec(arrayOf("chmod", "0711", DIR.absolutePath)).waitFor()
            }.onFailure { LOGGER.w(it, "设置握手目录权限失败（不影响功能）") }
            val req = File(DIR, "$id.req")
            val body = buildString {
                append("id=").append(id).append('\n')
                append("kind=").append(kind).append('\n')
                append("package=").append(packageName ?: "").append('\n')
                append("reason=").append(reason.replace('\n', ' ')).append('\n')
                // 2026-10 新增：命令分析得出的风险类型，供弹窗给出针对性说明
                append("riskKind=").append(riskKind).append('\n')
                // 2026-10 第 19 轮：危险程度与分析
                append("riskLevel=").append(riskLevel).append('\n')
                append("analysis=").append(analysis.replace('\n', ' ')).append('\n')
                append("whitelisted=").append(whitelisted).append('\n')
                // 2026-11-08（喵喵喵~）：回执 token，答复必须带回同一个值
                append("token=").append(tokenOf(id)).append('\n')
                append("command=")
                    .append(
                        command.take(MAX_CMD_LEN).replace('\n', ' ').replace('\r', ' ')
                    )
                    .append('\n')
            }
            req.writeText(body)
            // 2026-10 第 19 轮修复：预先创建答复文件并放开写权限。
            // 握手目录是 0711（app 只能穿过、不能创建文件），如果等 app 自己
            // 创建 .resp 会 EACCES，用户点「允许」也永远传不回服务端。
            // 这里由 shell 先创建同名空文件并 chmod 0666，app 只能写这一个
            // 已存在的文件，仍然不能列目录或伪造其它请求的答复。
            // 2026-11-08（喵喵喵~）：确认框"就绪标记"。拉起成功不等于用户看得见——
            // 后台启动 Activity 时 am start 照样返回 0，但界面不会出现。管理器在
            // 界面真正创建时往这里写 1，服务端据此判断"框到底出来了没有"。
            val shown = File(DIR, "$id.shown")
            shown.delete()
            shown.writeText("")
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("chmod", "0666", shown.absolutePath))
                    .waitFor()
            }
            val resp = File(DIR, "$id.resp")
            resp.delete()
            resp.writeText("")
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("chmod", "0666", resp.absolutePath))
                    .waitFor()
            }.onFailure { LOGGER.w(it, "设置答复文件权限失败（app 可能无法回写）") }
            req.absolutePath
        } catch (t: Throwable) {
            LOGGER.w(t, "写请求文件失败")
            null
        }
    }

    private fun launch(
        id: Long,
        kind: String,
        packageName: String?,
        command: String,
        reason: String,
        requestPath: String,
        userId: Int,
        // 2026-10 新增：风险类型，放进 Intent 给弹窗
        riskKind: String = "normal",
        riskLevel: String = "medium",
        analysis: String = "中风险：请确认命令来源可信。",
        whitelisted: Boolean = false
    ): Boolean {
        return try {
            val intent = Intent(ServerConstants.COMMAND_GUARD_ACTION)
                .setPackage(ServerConstants.MANAGER_APPLICATION_ID)
                // 2026-10-18 修复：弹窗必须独立任务，不能复用安全护盾主界面所在的
                // 任务栈。否则弹窗关闭后会露出安全护盾主页，而不是回到调用方应用。
                // 配合 manifest 的独立 taskAffinity + 弹窗自己的 finishAndRemoveTask。
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra("id", id)
                .putExtra("kind", kind)
                .putExtra("packageName", packageName)
                .putExtra("command", command.take(MAX_CMD_LEN))
                .putExtra("reason", reason)
                .putExtra("requestPath", requestPath)
                // 2026-10 新增：风险类型，弹窗据此给出针对性说明
                .putExtra("riskKind", riskKind)
                // 2026-10 第 19 轮：危险程度 + 分析
                .putExtra("riskLevel", riskLevel)
                .putExtra("analysis", analysis)
                .putExtra("whitelisted", whitelisted)
                // 回执 token：管理器要把同一个值拼在答复后面
                .putExtra("reply_token", tokenOf(id))
            ActivityManagerApis.startActivityNoThrow(intent, null, userId)
            true
        } catch (t: Throwable) {
            LOGGER.w(t, "拉起命令拦截对话框失败")
            false
        }
    }

    /** 2026-10-24 新增：脚本预览长度上限（只影响展示；审计另有 16KB 上限）。 */
    private const val MAX_SCRIPT_LEN = 4000

    /** 2026-10-24 新增：写脚本级审批的请求文件（格式与 confirm 一致，额外带能力/评分/脚本）。 */
    private fun writePolicyRequest(
        id: Long,
        packageName: String?,
        scopeId: String,
        scopeLabel: String,
        reason: String,
        analysis: String,
        riskLevel: String,
        score: Int,
        command: String,
        script: String
    ): String? {
        return try {
            if (!DIR.exists() && !DIR.mkdirs()) {
                LOGGER.w("无法创建握手目录 %s", DIR.absolutePath)
                return null
            }
            runCatching {
                Runtime.getRuntime().exec(arrayOf("chmod", "0711", DIR.absolutePath)).waitFor()
            }.onFailure { LOGGER.w(it, "设置握手目录权限失败（不影响功能）") }

            val req = File(DIR, "$id.req")
            val body = buildString {
                append("id=").append(id).append('\n')
                append("kind=").append(KIND_POLICY).append('\n')
                append("package=").append(packageName ?: "").append('\n')
                append("scope=").append(scopeId).append('\n')
                append("scopeLabel=").append(scopeLabel.replace('\n', ' ')).append('\n')
                append("score=").append(score).append('\n')
                append("reason=").append(reason.replace('\n', ' ')).append('\n')
                append("riskLevel=").append(riskLevel).append('\n')
                append("analysis=").append(analysis.replace('\n', ' ')).append('\n')
                append("command=")
                    .append(command.take(MAX_CMD_LEN).replace('\n', ' ').replace('\r', ' '))
                    .append('\n')
                append("script=")
                    .append(script.take(MAX_SCRIPT_LEN).replace('\r', ' ').replace('\n', ' '))
                    .append('\n')
                append("token=").append(tokenOf(id)).append('\n')
            }
            req.writeText(body)

            // 2026-11-08（喵喵喵~）：脚本审批同样需要"界面就绪标记"，
            // 否则 waitUiShown 永远等不到，会误判成"弹不出来"直接拒绝。
            val shown = File(DIR, "$id.shown")
            shown.delete()
            shown.writeText("")
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("chmod", "0666", shown.absolutePath))
                    .waitFor()
            }
            val resp = File(DIR, "$id.resp")
            resp.delete()
            resp.writeText("")
            runCatching {
                Runtime.getRuntime()
                    .exec(arrayOf("chmod", "0666", resp.absolutePath))
                    .waitFor()
            }.onFailure { LOGGER.w(it, "设置答复文件权限失败（app 可能无法回写）") }
            req.absolutePath
        } catch (t: Throwable) {
            LOGGER.w(t, "写脚本审批请求文件失败")
            null
        }
    }

    /** 2026-10-24 新增：拉起脚本级审批弹窗（kind=policy）。 */
    private fun launchPolicy(
        id: Long,
        packageName: String?,
        scopeId: String,
        scopeLabel: String,
        reason: String,
        analysis: String,
        riskLevel: String,
        score: Int,
        command: String,
        script: String,
        requestPath: String,
        userId: Int
    ): Boolean {
        return try {
            val intent = Intent(ServerConstants.COMMAND_GUARD_ACTION)
                .setPackage(ServerConstants.MANAGER_APPLICATION_ID)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)
                .putExtra("id", id)
                .putExtra("kind", KIND_POLICY)
                .putExtra("packageName", packageName)
                .putExtra("command", command.take(MAX_CMD_LEN))
                .putExtra("reason", reason)
                .putExtra("requestPath", requestPath)
                .putExtra("riskKind", "script")
                .putExtra("riskLevel", riskLevel)
                .putExtra("analysis", analysis)
                .putExtra("scope", scopeId)
                .putExtra("scopeLabel", scopeLabel)
                .putExtra("score", score)
                .putExtra("script", script.take(MAX_SCRIPT_LEN))
            ActivityManagerApis.startActivityNoThrow(intent, null, userId)
            true
        } catch (t: Throwable) {
            LOGGER.w(t, "拉起脚本审批对话框失败")
            false
        }
    }

    private fun cleanup(id: Long) {
        runCatching { File(DIR, "$id.req").delete() }
        runCatching { File(DIR, "$id.shown").delete() }
        // 2026-11-08（喵喵喵~）：答复文件用完先收回权限再删，别长期留 0666 空壳
        runCatching { File(DIR, "$id.resp").setReadOnly() }
        runCatching { File(DIR, "$id.resp").delete() }
    }

    /**
     * 管理器侧写答复用的目录路径（供管理器代码引用，保证两端一致）。
     */
    fun handshakeDirPath(): String = DIR.absolutePath
}
