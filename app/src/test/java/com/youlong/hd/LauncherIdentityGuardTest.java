// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class LauncherIdentityGuardTest {
    private static String source(String path) throws Exception {
        File f = new File("../" + path);
        if (!f.isFile()) f = new File(path);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void everyFallbackLaunchesAsCurrentNeutralName() throws Exception {
        String starter = source("embedded/manager/src/main/kotlin/roro/stellar/manager/startup/command/Starter.kt");
        assertTrue("native-lib fallback must inherit YL_SERVER_NAME=sysd",
                starter.contains("YL_SERVER_NAME=sysd nohup setsid \\\"$fallbackLib\\\""));
        assertTrue("app_process fallback must use the same neutral process name",
                starter.contains("/system/bin --nice-name=sysd "));
        assertFalse("old process name creates a second unmanaged server",
                starter.contains("--nice-name=youlong_server"));
        assertTrue("drop-privileges branch must also launch with the neutral server name",
                starter.contains("2000 /system/bin/env YL_SERVER_NAME=sysd"));
    }

    @Test
    public void nativeStarterRecognizesOldOwnNameDuringDeduplication() throws Exception {
        String nativeStarter = source("app/src/main/cpp/stellar/starter.cpp");
        assertTrue(nativeStarter.contains("#define OLD_OWN_SERVER_NAME \"youlong_server\""));
        assertTrue("old youlong_server must be collected as our legacy server",
                nativeStarter.contains("strcmp(name, OLD_OWN_SERVER_NAME) == 0"));
        assertTrue("waiting for child must recognize old own name too",
                nativeStarter.contains("strstr(cmd, OLD_OWN_SERVER_NAME)"));
    }
}
