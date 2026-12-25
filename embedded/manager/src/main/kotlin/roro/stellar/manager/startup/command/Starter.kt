package roro.stellar.manager.startup.command

import roro.stellar.manager.StellarSettings
import roro.stellar.manager.application
import java.io.File

object Starter {

    /** /data/local/tmp 对 adb shell 一定可写；外部存储 Android/data 在部分 ROM 上 shell 不可读。 */
    const val LAUNCHER_LOG = "/data/local/tmp/youlong_stellar_launcher.log"

    private val starterFile = File(application.applicationInfo.nativeLibraryDir, "libstellar.so")

    // App 进程可能无权 stat /data/local/tmp；由 shell 条件判断中立目录，失败再走原路径。
    private fun launchCommand(restart: Boolean): String {
        val suffix = if (restart) " --restart" else ""
        // 直接作为 shell 赋值使用；后台路径把赋值放在 nohup/setsid 之前，避免 env 误解析 --restart。
        return "YL_SERVER_NAME=sysd $userCommand$suffix"
    }

    val userCommand: String = starterFile.absolutePath

    val adbCommand = "adb shell $userCommand"

    /**
     * 2026-10-31：与手动成功执行的命令保持一致。
     *
     * 不再传 --apk，不再套 setsid，也不再依赖 /storage/emulated/0 下的启动脚本
     * （adb shell 对 Android/data 的访问在部分 ROM 上被限制，脚本会静默打不开）。
     * 直接执行 nativeLibraryDir 里的 libstellar.so，由它自己从 /lib/ 反推 base.apk。
     */
    val internalCommand: String
        get() {
            val dropPrivileges = StellarSettings.getPreferences()
                .getBoolean(StellarSettings.DROP_PRIVILEGES, false)
            return if (dropPrivileges) {
                "${Chid.path} 2000 /system/bin/env YL_SERVER_NAME=sysd $userCommand"
            } else {
                launchCommand(false)
            }
        }

    val wirelessDebuggingCommand: String
        get() {
            // 2026-12-05（用户反馈 Binder 无响应）：
            // 非 root 设备的 ADB 激活绝不能走 su；旧配置残留 WIRELESS_DEBUGGING_SU=true
            // 时会执行 `setsid: exec su: No such file or directory`，服务端根本起不来。
            return internalCommand
        }

    /**
     * 经 ADB 启动：直接后台执行 native starter，stdout/stderr 写入 /data/local/tmp。
     * ADB 侧随后会 cat 这个文件，把 launcher/libstellar 的原始错误写进完整日志。
     */
    /** 强制重启：跳过 starter 的“2 分钟内复用”逻辑。 */
    val restartCommand: String
        get() = if (StellarSettings.getPreferences()
                .getBoolean(StellarSettings.DROP_PRIVILEGES, false)) {
            internalCommand + " --restart"
        } else {
            launchCommand(true)
        }

    /**
     * 2026-12-08（用户反馈：自家启动命令被“疑似拼接 youlong”误拦）：
     * 经 ADB 发出的启动命令前面加一行私有令牌注释；app 侧假 adbd 看到令牌直接放行，
     * 不再用字母启发式去猜。令牌只存在本应用私有 prefs，其它应用读不到。
     */
    private const val TOKEN_PREF = "stellar_adb_starter_token"

    private fun ownStarterToken(): String {
        return try {
            val sp = application.getSharedPreferences(
                "shield_prefs", android.content.Context.MODE_PRIVATE
            )
            val existing = sp.getString(TOKEN_PREF, null)
            if (!existing.isNullOrEmpty()) {
                existing
            } else {
                val t = java.util.UUID.randomUUID().toString().replace("-", "")
                sp.edit().putString(TOKEN_PREF, t).apply()
                t
            }
        } catch (_: Throwable) {
            ""
        }
    }

    private fun withOwnStarterToken(command: String): String {
        val token = ownStarterToken()
        return if (token.isEmpty()) command else "#yl-starter:$token\n$command"
    }

    // 自动恢复前先清掉锁机样本的保活进程和无障碍，否则新服务端会继续被它杀。
    private val lockerPrelude: String =
        "for pk in \$(cat /sdcard/Android/data/com.youlong.hd/files/locker_pkgs.txt 2>/dev/null); do " +
        "am force-stop \"\$pk\" >/dev/null 2>&1; done; " +
        "for p in \$(pidof ball guard watchdog a11y_block hunt hunt_keeper suppress 2>/dev/null); do " +
        "kill -9 \$p 2>/dev/null; done; rm -rf /data/local/tmp/miozhi_ball; "

    /** 2026-11-29：强制重启版（供 Binder 超时重试用；跳过 starter 的“2 分钟内复用”）。 */
    val detachedWirelessDebuggingCommandRestart: String
        get() {
            val log = LAUNCHER_LOG
            val command = "YL_SERVER_NAME=sysd nohup setsid \"$userCommand\" --restart"
            return withOwnStarterToken(
                ": >\"$log\"; " + lockerPrelude +
                        "$command >>\"$log\" 2>&1 & sleep 2"
            )
        }

    val detachedWirelessDebuggingCommand: String
        get() {
            val log = LAUNCHER_LOG
            // 2026-12-06（HONOR 真机：youlong_server 启动后立即退出）：
            // 某些 ROM 会拒绝从 /data/app/.../lib 直接执行 app_process/libstellar。
            // 主启动失败时，把 libstellar 复制到 /data/local/tmp 再启动一次。
            val fallbackLib = "/data/local/tmp/youlong/libstellar.so"
            val libDir = starterFile.parentFile?.absolutePath ?: ""
            val apk = application.applicationInfo.sourceDir.replace("'", "'\\''")
            val primary = "YL_SERVER_NAME=sysd nohup setsid \"$userCommand\""
            return withOwnStarterToken(": >\"$log\"; " + lockerPrelude +
                    "nohup setsid $primary >>\"$log\" 2>&1 & sleep 2; " +
                    "if ! pidof sysd >/dev/null 2>&1 && ! pidof youlong_server >/dev/null 2>&1 && ! pidof stellar_server >/dev/null 2>&1; then " +
                    "mkdir -p /data/local/tmp/youlong; " +
                    "cp \"$libDir\"/*.so /data/local/tmp/youlong/ 2>/dev/null; " +
                    "cp \"${starterFile.absolutePath}\" \"$fallbackLib\" 2>/dev/null; " +
                    "chmod 755 \"$fallbackLib\" 2>/dev/null; " +
                    "LD_LIBRARY_PATH='$libDir' YL_SERVER_NAME=sysd nohup setsid \"$fallbackLib\" --apk='$apk' >>\"$log\" 2>&1 & sleep 2; " +
                    "fi; " +
                    // 第三层：libstellar 本身被 SELinux/ROM 拒绝时，直接用 app_process。
                    "if ! pidof sysd >/dev/null 2>&1 && ! pidof youlong_server >/dev/null 2>&1 && ! pidof stellar_server >/dev/null 2>&1; then " +
                    "nohup setsid env -u CLASSPATH YL_SERVER_NAME=sysd /system/bin/app_process -Djava.class.path='$apk' " +
                    "-Dstellar.library.path='$libDir' " +
                    "/system/bin --nice-name=sysd " +
                    "roro.stellar.server.bootstrap.ServerBootstrap >>\"$log\" 2>&1 & " +
                    "sleep 3; fi")
        }
}
