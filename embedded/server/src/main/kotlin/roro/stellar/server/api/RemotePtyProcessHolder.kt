package roro.stellar.server.api

import android.os.IBinder
import android.os.IBinder.DeathRecipient
import android.os.ParcelFileDescriptor
import com.stellar.server.IRemotePtyProcess
import rikka.rish.RishHost
import roro.stellar.server.service.process.policy.ShellSession

class RemotePtyProcessHolder(
    private val host: RishHost,
    token: IBinder?,
    // 2026-10-24 新增：PTY 会话审计（交互内容无法逐条拦截，只能记录会话元数据）。
    private val session: ShellSession? = null
) : IRemotePtyProcess.Stub() {

    private val ptmxFd = ParcelFileDescriptor.fromFd(host.ptmx)

    // 2026-12-12：同 RemoteProcessHolder，死亡监听要能解绑，否则每次 PTY 会话都
    // 被 Binder 强引用，长跑后 JNI 全局引用表溢出。
    private var deathToken: IBinder? = token
    private var deathRecipient: DeathRecipient? = null
    private var deathUnlinked = false

    init {
        val t = token
        if (t != null) {
            try {
                val dr = DeathRecipient { destroy() }
                deathRecipient = dr
                t.linkToDeath(dr, 0)
            } catch (_: Throwable) {
            }
        }
    }

    private fun unlinkDeath() {
        if (deathUnlinked) return
        deathUnlinked = true
        val t = deathToken
        val dr = deathRecipient
        deathToken = null
        deathRecipient = null
        if (t != null && dr != null) {
            runCatching { t.unlinkToDeath(dr, 0) }
        }
    }

    override fun getPtyFd(): ParcelFileDescriptor = ptmxFd

    override fun resize(size: Long) = host.setWindowSize(size)

    override fun waitFor(): Int {
        while (host.exitCode == Int.MAX_VALUE) Thread.sleep(50)
        session?.finish(host.exitCode)
        unlinkDeath()
        return host.exitCode
    }

    override fun destroy() {
        try {
            runCatching { ptmxFd.close() }
            session?.finish(-1)
        } finally {
            unlinkDeath()
        }
    }
}
