// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;

public class VersionRestartPolicyTest {
    @Test
    public void oldServerEchoingSuccessNeverConfirmsNewVersion() {
        assertFalse(ServerRestartPolicy.launchConfirmed(null, 1234568578, "yl_server_ok"));
        assertFalse(ServerRestartPolicy.launchConfirmed("1234568572", 1234568578, "yl_server_ok"));
        assertFalse(ServerRestartPolicy.launchConfirmed("1234568578", 1234568578, null));
        assertFalse(ServerRestartPolicy.launchConfirmed("1234568578", 1234568578, "error"));
        assertTrue(ServerRestartPolicy.launchConfirmed(" 1234568578\n", 1234568578, "yl_server_ok"));
        assertTrue(ServerRestartPolicy.inRepairCooldown(1000L, 2000L));
        assertFalse(ServerRestartPolicy.inRepairCooldown(2000L, 2000L));
    }

    @Test
    public void detachedVersionRestartReallyRequestsNativeRestartAndChecksSentinel() throws Exception {
        String root = read("app/src/main/java/com/youlong/hd/RootProxy.java");
        assertTrue("detached restart must pass --restart, otherwise starter reuses the old process",
                root.contains("--restart >/dev/null 2>&1"));
        String restart = read("app/src/main/java/com/youlong/hd/ServerRestartManager.java");
        assertTrue("fallback launch must also pass --restart, even when PID marker cleanup fails",
                restart.contains("--restart >/dev/null 2>&1"));
        assertTrue("confirmation must include server_version marker",
                restart.contains("ServerRestartPolicy.launchConfirmed(markerAfter, appVersion, probe)"));
        assertTrue("fallback command must not report success on null/failed output",
                restart.contains("return out != null && out.contains(\"SERVER_RESTARTED\");"));
    }

    private static String read(String path) throws Exception {
        File f = new File("../" + path);
        if (!f.isFile()) f = new File(path);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
