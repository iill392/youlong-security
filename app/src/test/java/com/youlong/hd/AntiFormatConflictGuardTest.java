// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class AntiFormatConflictGuardTest {
    private static String read(String relative) throws Exception {
        File f = new File(relative);
        if (!f.isFile()) f = new File("app/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void failedHotUpdateNeverPublishesStagedModuleAndAlreadyStagedVersionIsIdempotent() throws Exception {
        String gate = read("src/main/java/com/youlong/hd/shield/YlgateModule.java");
        int heartbeat = gate.indexOf("waitBrokerHeartbeat(12000L)");
        int publish = gate.indexOf("YL_UPDATE_PUBLISHED");
        assertTrue("new payload must pass heartbeat before modules_update publish",
                heartbeat > 0 && publish > heartbeat);
        assertTrue("already staged target version must prevent repeated broker restarts",
                gate.contains("have == want || staged == want"));
        assertTrue("rollback must remove a newly introduced module_version stamp",
                gate.contains("[ -f $B/module_version ] || rm -f $Y/module_version"));
        int applyCmdStart = gate.indexOf("String cmd = \"set -e; \"");
        int appliedCheck = gate.indexOf("YL_UPDATE_APPLIED", applyCmdStart);
        assertFalse("pre-heartbeat apply command must not publish modules_update",
                gate.substring(applyCmdStart, appliedCheck).contains("/data/adb/modules_update"));
    }

    @Test
    public void periodicStopCleanupFreezesBothGuardsAndNeverLeavesResidualSysd() throws Exception {
        String selfDefense = read("src/main/java/com/youlong/hd/SelfDefense.java");
        assertTrue("freeze A/B before killing so a peer cannot respawn during enumeration",
                selfDefense.contains("kill -STOP"));
        assertTrue("periodic stopped cleanup must exit a residual live sysd after guards are gone",
                selfDefense.contains("周期停止清理：守卫已清除，退出仍存活的 sysd"));
        assertFalse("never restore blind name-based delayed kill", selfDefense.contains("P=$(pidof sysd"));
    }
}
