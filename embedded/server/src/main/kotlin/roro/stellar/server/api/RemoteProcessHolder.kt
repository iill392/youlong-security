package roro.stellar.server.api

import android.os.IBinder
import android.os.IBinder.DeathRecipient
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import com.stellar.server.IRemoteProcess
import roro.stellar.server.service.process.policy.ProcessTree
import roro.stellar.server.service.process.policy.ShellSession
import roro.stellar.server.service.process.policy.StdinGateway
import roro.stellar.server.util.Logger
import roro.stellar.server.util.ParcelFileDescriptorUtil
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.min

class RemoteProcessHolder(
    private val process: Process,
    token: IBinder?,
    // 2026-10-24 新增（《游龙 Shizuku 防御方案》）：stdin 代理网关 + 会话审计。
    // 为 null 时保持上游行为（直接透传 stdin）。
    private val session: ShellSession? = null
) : IRemoteProcess.Stub() {
    private var `in`: ParcelFileDescriptor? = null

    private var out: ParcelFileDescriptor? = null

    // 2026-12-12：死亡监听必须能解绑。以前每次 newProcess 都 linkToDeath 且从不
    // unlinkToDeath，客户端的 Binder token 长期存活（本 App/Mio 都是常驻进程），
    // 于是每个 RemoteProcessHolder + DeathRecipient lambda 都被 Binder 强引用，
    // 服务端跑约 5 小时后 JNI 全局引用表溢出（51200），进程崩溃重启：
    //   JNI ERROR (app bug): global reference table overflow
    //   Last entries: RemoteProcessHolder / ...$$ExternalSyntheticLambda0
    private var deathToken: IBinder? = token
    private var deathRecipient: DeathRecipient? = null
    private var deathUnlinked = false

    init {
        val t = token
        if (t != null) {
            try {
                val dr = DeathRecipient {
                    try {
                        if (alive()) {
                            destroy()
                            LOGGER.i("因为所有者已死亡，销毁进程")
                        }
                    } catch (e: Throwable) {
                        LOGGER.w(e, "销毁进程失败")
                    }
                }
                deathRecipient = dr
                t.linkToDeath(dr, 0)
            } catch (e: Throwable) {
                LOGGER.w(e, "linkToDeath 失败")
            }
        }
    }

    /** 进程结束/销毁后解绑死亡监听，释放 Binder 对 holder 的强引用。可重复调用。 */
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

    override fun getOutputStream(): ParcelFileDescriptor? {
        if (out == null) {
            out = try {
                val s = session
                if (s != null) {
                    // 2026-10-24 新增：不再把真实进程 stdin 交给 App。
                    // 交给 App 的是我们自己的管道写端；读端交给网关线程做
                    // 「审计 + 判定 + 按需转发」。
                    val pipe = ParcelFileDescriptor.createPipe()
                    val gateway = StdinGateway(s, pipe[0], process.outputStream)
                    s.gateway = gateway
                    gateway.startGateway()
                    pipe[1]
                } else {
                    ParcelFileDescriptorUtil.pipeTo(process.outputStream)
                }
            } catch (e: IOException) {
                throw IllegalStateException(e)
            }
        }
        return out
    }

    override fun getInputStream(): ParcelFileDescriptor? {
        if (`in` == null) {
            `in` = try {
                ParcelFileDescriptorUtil.pipeFrom(process.inputStream)
            } catch (e: IOException) {
                throw IllegalStateException(e)
            }
        }
        return `in`
    }

    override fun getErrorStream(): ParcelFileDescriptor? = try {
        ParcelFileDescriptorUtil.pipeFrom(process.errorStream)
    } catch (e: IOException) {
        throw IllegalStateException(e)
    }

    // 2026-10-24 新增：会话结束时补一条审计；被策略阻断的会话对调用方统一返回 1。
    override fun waitFor(): Int {
        val code = try {
            process.waitFor()
        } catch (e: InterruptedException) {
            throw IllegalStateException(e)
        }
        unlinkDeath()
        val s = session
        if (s != null) {
            s.finish(code)
            if (s.blocked) return 1
        }
        return code
    }

    override fun exitValue(): Int {
        val code = process.exitValue()
        // 进程已经结束：解除死亡监听，避免 holder 被 Binder 一直持有（默认轮询路径
        // 只调 exitValue/waitForTimeout，不会走 waitFor）。
        unlinkDeath()
        return code
    }

    override fun destroy() {
        try {
            // 2026-10-24 新增：销毁时连同本次会话派生的子进程一起回收（防 nohup 看门狗）。
            val s = session
            if (s != null) {
                ProcessTree.killSession(process)
                s.finish(-1)
            } else {
                process.destroy()
            }
        } finally {
            unlinkDeath()
        }
    }

    override fun alive(): Boolean = try {
        exitValue()
        false
    } catch (e: IllegalThreadStateException) {
        true
    }

    @Throws(RemoteException::class)
    override fun waitForTimeout(timeout: Long, unitName: String?): Boolean {
        val unit = TimeUnit.valueOf(unitName!!)
        val startTime = System.nanoTime()
        var rem = unit.toNanos(timeout)

        do {
            try {
                val code = exitValue()
                session?.finish(code)
                return true
            } catch (ex: IllegalThreadStateException) {
                if (rem > 0) {
                    try {
                        Thread.sleep(
                            min(TimeUnit.NANOSECONDS.toMillis(rem) + 1, 100)
                        )
                    } catch (e: InterruptedException) {
                        throw IllegalStateException()
                    }
                }
            }
            rem = unit.toNanos(timeout) - (System.nanoTime() - startTime)
        } while (rem > 0)
        return false
    }

    companion object {
        private val LOGGER = Logger("RemoteProcessHolder")
    }
}