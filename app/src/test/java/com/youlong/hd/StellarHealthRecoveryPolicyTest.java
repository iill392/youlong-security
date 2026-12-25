// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class StellarHealthRecoveryPolicyTest {
    private static String source(String rel) throws Exception {
        File f = new File(rel);
        if (!f.isFile()) f = new File("app/" + rel);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void retriesFiveTimesSilentlyThenFailsOnce() throws Exception {
        String health = source("src/main/java/com/youlong/hd/StellarHealth.java");
        String svc = source("src/main/java/com/youlong/hd/ProtectService.java");
        assertTrue(health.contains("MAX_ATTEMPTS = 5"));
        assertFalse("old 3-attempt cycling must stay gone", health.contains("attempts >= 3"));
        assertFalse("no intermediate repair notification during retries", health.contains("showRepairNotification(ctx);"));
        assertTrue(health.contains("onRecoveryFailed"));
        assertTrue(health.contains("isRecoveryInProgress"));
        assertTrue(svc.contains("StellarHealth.isRecoveryInProgress()"));
        assertTrue(svc.contains("内置特权恢复失败，已回退到基础模式"));
        assertFalse("must not toast immediately on binder death",
                svc.contains("内置特权已断开，已自动降级为基础模式"));
        assertFalse("must not toast on every disconnect",
                svc.contains("内置特权连接中断，正在自动恢复"));
        String main = source("src/main/java/com/youlong/hd/MainActivity.java");
        assertFalse("manager UI must not toast mid-recovery",
                main.contains("内置特权连接中断，正在自动恢复"));
        assertFalse("manager UI must not toast on every binder restore",
                main.contains("特权服务已连接"));
        String restart = source("src/main/java/com/youlong/hd/ServerRestartManager.java");
        assertFalse("version-restart path must not send extra repair notifications",
                restart.contains("showRepairNotification(context)"));
        assertTrue("manager prefs temporarily unavailable must reschedule, not stall",
                health.contains("schedule(RETRY_INTERVAL_MS)"));
    }
}
