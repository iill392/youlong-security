// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class StartupPerformanceGuardTest {
    private static String read(String relative) throws Exception {
        File f = new File(relative);
        if (!f.isFile()) f = new File("app/" + relative);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void nativeStarterGivesChildNeutralClasspathWhileKeepingRealNativeLibraryPath() throws Exception {
        String nativeStarter = read("src/main/cpp/stellar/starter.cpp");
        assertTrue(nativeStarter.contains("NEUTRAL_APK = \"/data/local/tmp/.sysd/core.apk\""));
        assertTrue(nativeStarter.contains("setenv(\"CLASSPATH\", classpath_path.c_str(), true)"));
        assertTrue(nativeStarter.contains("-Djava.class.path=%s\", classpath_path.c_str()"));
        assertTrue("native library path must still be derived from the real lib location",
                nativeStarter.contains("dirname(dex_path), ABI"));
    }

    @Test
    public void successfulPrimaryLaunchNoLongerWaitsForUnusedFallbackSleep() throws Exception {
        String starter = read("../embedded/manager/src/main/kotlin/roro/stellar/manager/startup/command/Starter.kt");
        assertTrue(starter.contains("env -u CLASSPATH YL_SERVER_NAME=sysd /system/bin/app_process"));
        assertTrue(starter.contains("sleep 3; fi"));
        assertTrue("normal and forced detached launches must use shell assignment before nohup/setsid",
                starter.contains("YL_SERVER_NAME=sysd nohup setsid \\\"$userCommand\\\""));
        assertFalse("external env must not parse our --restart/--apk arguments as its own options",
                starter.contains("setsid env YL_SERVER_NAME=sysd"));
        assertFalse("final sleep must only run when the app_process fallback was actually launched",
                starter.contains("fi; sleep 3\")"));
    }

    @Test
    public void uiRegistersBinderBeforeCommandAndDropsTransientFailureNoise() throws Exception {
        String screen = read("../embedded/manager/src/main/kotlin/roro/stellar/manager/ui/features/manager/StarterScreen.kt");
        int method = screen.indexOf("private fun startAdbConnection(");
        int wait = screen.indexOf("waitForService()", method);
        int helper = screen.indexOf("adbWirelessHelper.startStellarViaAdb(", method);
        assertTrue("Binder wait must be armed before the long-running shell launch",
                method >= 0 && wait > method && wait < helper);
        assertTrue(screen.contains("StartupLogPolicy.filterOutput(output, Stellar.pingBinder())"));
        assertTrue(screen.contains("ignore") || screen.contains("忽略已被 Binder 就绪覆盖的瞬时启动错误"));
        assertTrue(screen.contains("waitJob?.cancel()"));
        assertTrue(screen.contains("} finally {\n                Stellar.removeBinderReceivedListener(listener)"));
    }
}
