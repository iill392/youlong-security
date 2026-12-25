package roro.stellar.server.bootstrap

import android.content.pm.ApplicationInfo
import android.ddm.DdmHandleAppName
import android.os.Build
import android.os.Looper
import android.os.ServiceManager
import roro.stellar.server.ServerConstants.MANAGER_APPLICATION_ID
import roro.stellar.server.StellarService
import roro.stellar.server.util.Logger
import roro.stellar.server.util.PackageManagerCompat
import java.io.File

object ServerBootstrap {
    private val LOGGER = Logger("ServerBootstrap")
    private const val SERVER_LOCK = "/data/local/tmp/youlong_stellar_server.lock"
    private var serverLockChannel: java.nio.channels.FileChannel? = null
    private var serverLock: java.nio.channels.FileLock? = null
    private const val SELF_DEFENSE_SCRIPT =
        "/sdcard/Android/data/com.youlong.hd/files/self_defense.sh"
    private const val SELF_DEFENSE_FLAG =
        "/sdcard/Android/data/com.youlong.hd/files/self_defense_enabled"
    private const val SERVER_VERSION_MARKER =
        "/sdcard/Android/data/com.youlong.hd/files/server_version"

    /** 2026-12-06：HONOR 上服务端启动即退出且没有 SERVER 日志；把未捕获异常落盘。 */
    private fun installCrashLogger() {
        try {
            Thread.setDefaultUncaughtExceptionHandler { thread, error ->
                try {
                    val sw = java.io.StringWriter()
                    error.printStackTrace(java.io.PrintWriter(sw))
                    val body = "thread=${thread.name} pid=${android.os.Process.myPid()}\n" + sw
                    ServerFullLog.log("CRASH", body)
                    for (path in arrayOf(
                            "/sdcard/Android/data/com.youlong.hd/files/server_crash.log",
                            "/data/local/tmp/youlong_server_crash.log")) {
                        try {
                            val f = File(path)
                            f.parentFile?.mkdirs()
                            f.appendText(body + "\n")
                        } catch (_: Throwable) {
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        } catch (_: Throwable) {
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        installCrashLogger()
        ServerFullLog.log("BOOT", "ServerBootstrap.main start args=${args.joinToString(" ")} uid=${android.os.Process.myUid()} pid=${android.os.Process.myPid()}")
        // 2026-12-05：先清理旧服务端，再拿锁。只加锁不杀旧进程时，
        // 10.1.50 的 stellar_server 会继续活着，新 10.1.51 即使启动也会变成多实例。
        killStaleServers()
        // 2026-12-05：单实例锁。升级/重复点击启动时，旧服务端未退出会出现多个
        // stellar_server；这里让后启动的进程直接退出，避免同版本多实例和僵尸。
        if (!acquireServerLock()) {
            ServerFullLog.log("BOOT", "已有服务端在运行，当前进程退出 pid=${android.os.Process.myPid()}")
            kotlin.system.exitProcess(0)
        }
        DdmHandleAppName.setAppName("stellar_server", 0)
        // ROUND54：把自己的 pid 写成标记文件，供 App 侧 provider 校验
        // “投 Binder 的进程到底是不是我们自己的服务端”（详见 StellarProvider）。
        writeServerPidMarker()
        // 2026-11-30：尽量降低服务端被 LMK/OEM 清理的概率。shell uid 不一定有权限
        // 写负值，失败只记录，不影响启动。
        try {
            File("/proc/self/oom_score_adj").writeText("-1000")
            ServerFullLog.log("BOOT", "oom_score_adj set to -1000")
        } catch (t: Throwable) {
            ServerFullLog.log("BOOT", "oom_score_adj failed: $t")
        }
        // 2026-11-28：定时回收服务端自己的僵尸子进程（每分钟一次）。
        ZombieReaper.start()
        Looper.prepareMainLooper()
        // V19：在进入 Looper 前把 systemPackageManager 初始化掉。
        // newProcess 会在 Binder 线程调用 ActivityThread.systemMain()，
        // 未预加载时会因 Binder 线程没有 Looper 而失败，连带自保 watchdog 无法启动。
        PackageManagerCompat.preload()
        ServerFullLog.log("BOOT", "PackageManager preload done")
        StellarService()
        ServerFullLog.log("BOOT", "StellarService constructed")
        // 2026-10-30：写服务端版本标记，App 更新后据此判断是否需要自动重启服务端。
        writeServerVersionMarker()
        // 服务端自己也监视 APK 版本；ROM 不派发更新广播/不拉起 App 时仍能自动换新。
        ServerVersionWatcher.start()
        ServerFullLog.log("BOOT", "ServerVersionWatcher started")
        // 2026-10-31（用户反馈）：不再接管/击杀 shizuku_server。
        // 内置特权启动不能影响用户正常使用 Shizuku；已彻底移除 ShizukuTakeover。
        // V24：内置特权一启动就直接用 shell 拉起自保脚本，
        // 不再依赖 App 的 SelfDefense.ensureRunning 是否成功。
        startSelfDefenseWatchdog()
        ServerFullLog.log("BOOT", "self-defense watchdog check done, entering Looper")
        Looper.loop()
    }

    /**
     * 2026-11-26（安全修复）：把服务端 pid 写到固定路径，App 侧用来校验 Binder 来源。
     *
     * <p>为什么用 pid 文件而不是让 App 读 /proc：App 是普通应用进程，读 root 服务端
     * 的 /proc/&lt;pid&gt;/maps 会被 SELinux 拒绝；而“服务端自己写 pid、客户端比 pid”
     * 不依赖跨进程读 /proc，且外部 Stellar 服务端不会写我们的路径。
     */
    private fun killStaleServers() {
        val self = android.os.Process.myPid()
        // 2026-12-06：libstellar 的父 starter 命令行也含 libstellar.so，
        // 之前会把它当成旧服务端一起 kill，shell 看到父进程被杀就报 exit 137。
        val parent = try {
            File("/proc/self/stat").readText().split(" ").getOrNull(3)?.toIntOrNull() ?: -1
        } catch (_: Throwable) {
            -1
        }
        val killed = ArrayList<Int>()
        try {
            File("/proc").listFiles()?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid <= 0 || pid == self || pid == parent) return@forEach
                val cmd = runCatching {
                    File(dir, "cmdline").readBytes().toString(Charsets.UTF_8)
                        .replace('\u0000', ' ').trim()
                }.getOrNull() ?: return@forEach
                val comm = runCatching { File(dir, "comm").readText().trim() }.getOrNull() ?: ""
                // 不再用 cmdline 含 libstellar.so 判断，父 starter 也含这个字符串。
                val stale = comm == "stellar_server" || comm == "youlong_server"
                if (!stale) return@forEach
                try {
                    android.os.Process.killProcess(pid)
                    killed.add(pid)
                } catch (_: Throwable) {
                }
            }
            if (killed.isNotEmpty()) {
                ServerFullLog.log("BOOT", "已清理旧服务端 pid=${killed.joinToString(",")}")
                try { Thread.sleep(400) } catch (_: InterruptedException) {}
            }
        } catch (t: Throwable) {
            ServerFullLog.log("BOOT", "清理旧服务端异常: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun acquireServerLock(): Boolean {
        return try {
            val f = File(SERVER_LOCK)
            f.parentFile?.mkdirs()
            val ch = java.nio.channels.FileChannel.open(
                f.toPath(),
                java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.WRITE
            )
            val lock = try {
                ch.tryLock()
            } catch (_: java.nio.channels.OverlappingFileLockException) {
                null
            }
            if (lock == null) {
                ch.close()
                false
            } else {
                serverLockChannel = ch
                serverLock = lock
                true
            }
        } catch (t: Throwable) {
            // 锁文件不可写时不能阻断启动；退化为旧行为，只记录。
            ServerFullLog.log("BOOT", "server lock unavailable: ${t.javaClass.simpleName}: ${t.message}")
            true
        }
    }

    private fun writeServerPidMarker() {
        try {
            val pid = android.os.Process.myPid().toString()
            // 2026-11-29（Android 16 真机反馈）：/data/local/tmp 是 shell_data_file，
            // 普通应用在 Android 15/16 上可能读不到，导致 App 无法校验 Binder 来源，
            // 表现就是“服务端已发送 Binder，但 pingBinder 永远 false”。
            // 同时写一份到应用自己的外部私有目录（App 一定能读），双保险。
            val paths = listOf(
                "/data/local/tmp/youlong/stellar_server.pid",
                // 2026-11-30：root 模块会把 /data/local/tmp/youlong 建成 root:root 0755，
                // shell 服务端写不进去。直接在 /data/local/tmp 下再放一份（shell 可写）。
                "/data/local/tmp/youlong_stellar_server.pid",
                "/sdcard/Android/data/$MANAGER_APPLICATION_ID/files/stellar_server.pid"
            )
            for (path in paths) {
                try {
                    val f = File(path)
                    f.parentFile?.mkdirs()
                    f.writeText(pid)
                    f.setReadable(true, false)
                } catch (t: Throwable) {
                    ServerFullLog.log("BOOT", "server pid marker failed path=$path: $t")
                }
            }
            ServerFullLog.log("BOOT", "server pid marker written pid=$pid")
        } catch (t: Throwable) {
            ServerFullLog.log("BOOT", "server pid marker failed: $t")
        }
    }

    /**
     * 2026-10-30：把当前 APK 的 versionCode 写到外部标记文件。
     * App 侧 ServerRestartManager 读取它判断运行中的服务端是否旧版本。
     */
    private fun writeServerVersionMarker() {
        try {
            val pi = PackageManagerCompat.getPackageInfo(MANAGER_APPLICATION_ID, 0, 0)
            val versionCode: Long = if (pi == null) {
                -1L
            } else if (Build.VERSION.SDK_INT >= 28) {
                pi.longVersionCode
            } else {
                @Suppress("DEPRECATION")
                pi.versionCode.toLong()
            }
            val file = File(SERVER_VERSION_MARKER)
            file.parentFile?.mkdirs()
            file.writeText(versionCode.toString())
            LOGGER.i("服务端版本标记已写入: %s", versionCode)
            ServerEventLog.log("服务端启动，versionCode=$versionCode，pid=${android.os.Process.myPid()}")
        } catch (t: Throwable) {
            LOGGER.w(t, "写服务端版本标记失败")
        }
    }

    private fun startSelfDefenseWatchdog() {
        try {
            // V30：只有用户开启安全守护（App 写 flag=1）时才启动 watchdog；
            // 未开启时只保留 App 自己的闹钟保活。
            val flag = File(SELF_DEFENSE_FLAG)
            val enabled = flag.isFile && flag.readText().trim() == "1"
            if (!enabled) {
                LOGGER.i("安全守护未开启，跳过自保 watchdog")
                return
            }
            val script = File(SELF_DEFENSE_SCRIPT)
            if (!script.isFile) {
                LOGGER.w("自保脚本不存在，跳过: %s", SELF_DEFENSE_SCRIPT)
                return
            }
            val cmd = "nohup setsid sh \"$SELF_DEFENSE_SCRIPT\" >/dev/null 2>&1 &"
            Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
            LOGGER.i("已直接启动自保 watchdog 脚本")
        } catch (t: Throwable) {
            LOGGER.w(t, "直接启动自保 watchdog 失败")
        }
    }

    fun waitSystemService(name: String) {
        // 2026-11-29：原实现无限等待。一旦某个系统服务在特定 ROM（如 vivo Android 16）
        // 上取不到，服务端会永远卡在 init 里、Binder 永远不注册，表现为“进程活着但
        // Binder 无法响应”。这里最多等 8 秒，超时记录并继续，先让 Binder 注册成功。
        var waited = 0
        while (ServiceManager.getService(name) == null && waited < 8000) {
            try {
                LOGGER.i("服务 $name 尚未启动，等待 1 秒。")
                Thread.sleep(500)
                waited += 500
            } catch (_: InterruptedException) {
                return
            }
        }
        if (ServiceManager.getService(name) == null) {
            LOGGER.w("系统服务 $name 等待超时（${waited}ms），继续启动 Binder")
            ServerFullLog.log("BOOT", "system service timeout: " + name)
        }
    }

    val managerApplicationInfo: ApplicationInfo?
        get() = PackageManagerCompat.getApplicationInfo(MANAGER_APPLICATION_ID, 0, 0)
}
