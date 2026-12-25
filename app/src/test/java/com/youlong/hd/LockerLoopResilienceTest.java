// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class LockerLoopResilienceTest {
    private static String read(String relative) throws Exception {
        File f = new File("src/main/java/com/youlong/hd/" + relative);
        if (!f.isFile()) f = new File("src/main/kotlin/com/youlong/hd/" + relative);
        if (!f.isFile()) f = new File("app/src/main/java/com/youlong/hd/" + relative);
        if (!f.isFile()) f = new File("app/src/main/kotlin/com/youlong/hd/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    public void sweepRunsEveryFiveSecondsAndAlertIndependentlyEveryTenSeconds() throws Exception {
        String probe = read("PhoenixProbeService.java");
        assertFalse("alert must not be shared tick with blocking sweep", probe.contains("tick % 2 == 0"));
        assertTrue(probe.contains("LOCKER_SWEEP_INTERVAL_MS = 5000L"));
        assertTrue(probe.contains("LOCKER_ALERT_INTERVAL_MS = 10000L"));
        assertTrue(probe.contains("\"yl-locker-sweep\""));
        assertTrue(probe.contains("\"yl-locker-alert\""));
        String db = read("VirusContentDb.java");
        assertTrue("persisted hit list must recover after process/version restart",
                db.contains("new java.io.File(ext, \"locker_pkgs.txt\")")
                        && db.contains("getApplicationInfo(p, 0)"));
    }

    @Test
    public void forceStopAlwaysUsesLocalFallbackBeforePrivilegeCheck() throws Exception {
        String s = read("VirusAutoScanner.java");
        int start = s.indexOf("public static void neutralizeLockerPackage(");
        int end = s.indexOf("public static void sweepMatchedLockers(", start);
        assertTrue(start > 0 && end > start);
        String body = s.substring(start, end);
        int local = body.indexOf("killBackgroundProcesses(safePkg)");
        int stellar = body.indexOf("StellarUtils.isStellarAvailable()");
        assertTrue("local killBackgroundProcesses fallback missing", local > 0);
        assertTrue("privilege check must not skip local stop fallback", stellar > local);
        assertTrue("foreground locker should be sent home before background kill",
                body.contains("AdSkipService.moveHomeForLocker()"));
        assertTrue("periodic stop attempts must be logged to runtime event log",
                body.contains("RuntimeEventLog.log(ctx, \"LOCKER\""));
    }

    @Test
    public void existingNonLockerOverlayCannotSuppressLockerAlert() throws Exception {
        String s = read("PhoenixCommandGuardOverlay.kt");
        assertFalse("ALL overlays must not block locker alert", s.contains("if (ALL.isNotEmpty()) {"));
        assertTrue("only an existing locker alert may suppress another locker alert",
                s.contains("if (LOCKER_PKGS.isNotEmpty()) {"));
    }

    @Test
    public void accessibilityCanMoveForegroundLockerToHome() throws Exception {
        String s = read("AdSkipService.java");
        assertTrue(s.contains("public static boolean moveHomeForLocker()"));
        assertTrue(s.contains("GLOBAL_ACTION_HOME"));
    }
}
