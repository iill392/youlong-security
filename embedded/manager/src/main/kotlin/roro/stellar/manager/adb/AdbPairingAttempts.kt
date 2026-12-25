package roro.stellar.manager.adb

import java.io.EOFException
import java.io.IOException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLException

internal fun normalizePairingCode(raw: String?): String? {
    val code = raw?.trim() ?: return null
    return code.takeIf { it.length == 6 && it.all { ch -> ch in '0'..'9' } }
}

internal data class PairingAttempt(val id: Long, val port: Int, val code: String)

/** 配对是单次会话：同一时刻只允许一个请求，取消/重启后旧结果必须失效。 */
internal class PairingAttemptGate {
    private var nextId = 0L
    private var active: PairingAttempt? = null
    private var verifiedId = 0L

    @Synchronized
    fun begin(port: Int, rawCode: String): PairingAttempt? {
        if (active != null || port !in 1..65535) return null
        val code = normalizePairingCode(rawCode) ?: return null
        return PairingAttempt(++nextId, port, code).also { active = it }
    }

    @Synchronized
    fun isActive(attempt: PairingAttempt): Boolean = active?.id == attempt.id

    @Synchronized
    fun markVerified(attempt: PairingAttempt): Boolean {
        if (active?.id != attempt.id) return false
        verifiedId = attempt.id
        return true
    }

    @Synchronized
    fun isVerifiedInFlight(): Boolean = active != null && active?.id == verifiedId

    @Synchronized
    fun finish(attempt: PairingAttempt): Boolean {
        if (active?.id != attempt.id) return false
        active = null
        if (verifiedId == attempt.id) verifiedId = 0L
        return true
    }

    @Synchronized
    fun invalidate() {
        nextId++
        active = null
        verifiedId = 0L
    }
}

internal enum class PairingFailureKind {
    INVALID_CODE,
    TIMEOUT,
    TRANSPORT,
    PROTOCOL,
    INTERNAL
}

internal fun classifyPairingFailure(error: Throwable?): PairingFailureKind = when (error) {
    null -> PairingFailureKind.PROTOCOL
    is AdbInvalidPairingCodeException -> PairingFailureKind.INVALID_CODE
    is SocketTimeoutException -> PairingFailureKind.TIMEOUT
    is EOFException, is SSLException, is IOException -> PairingFailureKind.TRANSPORT
    else -> PairingFailureKind.INTERNAL
}

internal fun pairingFailureText(kind: PairingFailureKind): String = when (kind) {
    PairingFailureKind.INVALID_CODE -> "配对码不正确或已过期，请重新获取系统配对码后重试。"
    PairingFailureKind.TIMEOUT -> "连接配对服务超时，正在刷新配对端口，请重新打开配对码页面后重试。"
    PairingFailureKind.TRANSPORT -> "配对端口或连接已失效，正在刷新配对端口，请重新打开配对码页面后重试。"
    PairingFailureKind.PROTOCOL -> "配对服务响应异常，正在刷新配对端口，请重新打开配对码页面后重试。"
    PairingFailureKind.INTERNAL -> "本机配对组件内部异常，请稍后重试。"
}
