package roro.stellar.server.bootstrap

import android.os.Process
import java.io.File

/**
 * 2026-11-28（用户反馈）：定时回收服务端自己的僵尸子进程。
 *
 * <p>为什么需要：
 * 服务端会 fork 出很多短命 shell 子进程；如果某些执行路径没有 wait 掉，
 * 它们会以 Z（defunct）状态一直挂在 /proc 里。僵尸进程本身不占 CPU，
 * 但会占用 PID 槽位、干扰 `ps`/进程检测，部分 ROM 上还会拖慢包管理。
 *
 * <p>安全性：只处理 **PPID == 当前服务端 PID 且状态为 Z** 的进程，
 * 用 waitpid(pid, WNOHANG) 精确回收，不会误伤 Java 正在管理的子进程。
 */
object ZombieReaper {

    private const val INTERVAL_MS = 60_000L

    @Volatile
    private var started = false

    /** libcore.io.Libcore.os.waitpid(pid, WNOHANG) 的反射句柄；隐藏 API，失败则自动降级。 */
    private val waitpidOs: Any? = runCatching {
        Class.forName("libcore.io.Libcore").getField("os").get(null)
    }.getOrNull()

    private val waitpidMethod: java.lang.reflect.Method? = runCatching {
        waitpidOs?.javaClass?.getMethod(
            "waitpid", Integer.TYPE, Integer.TYPE
        )
    }.getOrNull()

    private val waitpidQuiet = java.util.concurrent.atomic.AtomicBoolean(false)

    @Synchronized
    fun start() {
        if (started) return
        started = true
        ServerFullLog.log("BOOT", "僵尸回收线程已启动 interval=${INTERVAL_MS}ms")
        Thread({
            // 启动后先等 5 秒，避开服务端初始化阶段
            try {
                Thread.sleep(5_000)
            } catch (_: InterruptedException) {
            }
            while (true) {
                try {
                    reapOnce()
                } catch (t: Throwable) {
                    ServerFullLog.log("BOOT", "僵尸回收异常: ${t.javaClass.simpleName}: ${t.message}")
                }
                try {
                    Thread.sleep(INTERVAL_MS)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "zombie-reaper").also {
            it.isDaemon = true
            it.start()
        }
    }

    private fun reapOnce() {
        val myPid = Process.myPid()
        val dirs = File("/proc").listFiles() ?: return
        var reaped = 0
        for (dir in dirs) {
            val pid = dir.name.toIntOrNull() ?: continue
            if (pid <= 0) continue
            val stat = runCatching { File(dir, "stat").readText() }.getOrNull() ?: continue
            val close = stat.lastIndexOf(')')
            if (close < 0 || close + 2 >= stat.length) continue
            val fields = stat.substring(close + 1).trim().split(Regex("\\s+"))
            if (fields.size < 2) continue
            if (fields[0] != "Z") continue
            val ppid = fields[1].toIntOrNull() ?: continue
            if (ppid != myPid) continue
            try {
                val m = waitpidMethod
                val os = waitpidOs
                if (m != null && os != null) {
                    m.invoke(os, pid, 1) // WNOHANG = 1
                    reaped++
                } else if (waitpidQuiet.compareAndSet(false, true)) {
                    ServerFullLog.log("BOOT", "当前环境不支持 waitpid 反射，僵尸回收已跳过")
                }
            } catch (_: Throwable) {
                // 进程可能已被系统回收/不是我们的子进程，忽略
            }
        }
        if (reaped > 0) {
            ServerFullLog.log("BOOT", "已定时回收 $reaped 个僵尸子进程")
        }
    }
}
