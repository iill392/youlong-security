package roro.stellar.manager.startup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupLogPolicyTest {
    private val noisyOutput = listOf(
        "Connecting to 127.0.0.1:33245...",
        "_=/system/bin/nohup",
        "BOOTCLASSPATH=/apex/com.android.art/javalib/core-oj.jar:/system/framework/framework.jar",
        "YL_SERVER_NAME=sysd",
        "/data/app/~~abc==/com.youlong.hd-xyz==/lib/arm64/libstellar.so",
        "检查权限: ADB (uid=2000)",
        "检查现有服务",
        "未发现现有服务",
        "启动服务进程",
        "youlong_server 进程号为 21110",
        "错误：服务进程启动后立即退出（信号 9），子进程日志: /data/local/tmp/youlong_server_boot.log",
        "stellar_starter 正常退出（退出码 0）"
    ).joinToString("\n")

    @Test
    fun environmentDumpAndCoveredSignalNineErrorAreNotShownAsFailure() {
        val visible = StartupLogPolicy.filterOutput(noisyOutput, binderReady = false)
        val lines = visible.lines()

        assertFalse(lines.any { it.startsWith("BOOTCLASSPATH=") || it.startsWith("YL_SERVER_NAME=") })
        assertFalse(lines.any { it.startsWith("/data/app/") })
        assertFalse(lines.any { it.contains("立即退出（信号 9）") })
        assertTrue(lines.any { it.contains("Connecting to") })
        assertTrue(lines.any { it.contains("启动服务进程") })
        assertTrue(lines.any { it.contains("正常退出") })
    }

    @Test
    fun realFailuresStayVisibleAndStopTheErrorFlash() {
        assertFalse(StartupLogPolicy.isRecoverableLaunchRace(
            "服务进程启动后立即退出（退出码 5）", binderReady = false))
        assertTrue(StartupLogPolicy.isRecoverableLaunchRace(
            "服务进程启动后立即退出（信号 9）", binderReady = false))
        assertTrue("any late error after Binder is ready is stale startup noise",
            StartupLogPolicy.isRecoverableLaunchRace("等待ADB端口超时", binderReady = true))

        val real = StartupLogPolicy.filterOutput(
            "错误：服务进程启动后立即退出（退出码 5）", binderReady = false)
        assertEquals("错误：服务进程启动后立即退出（退出码 5）", real)
        val late = StartupLogPolicy.filterOutput("错误：等待ADB端口超时", binderReady = true)
        assertEquals("", late)
    }
}
