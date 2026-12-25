// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class AdbTransportGuardTest {
    @Test
    public void adbOperationsKeepBoundedReadTimeoutAfterHandshake() throws Exception {
        File f = new File("../embedded/manager/src/main/kotlin/roro/stellar/manager/adb/AdbClient.kt");
        if (!f.isFile()) {
            f = new File("embedded/manager/src/main/kotlin/roro/stellar/manager/adb/AdbClient.kt");
        }
        String source = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        assertTrue("ADB stream I/O must have a finite timeout",
                source.contains("IO_TIMEOUT_MILLIS = 20_000"));
        assertFalse("infinite socket timeout lets a silent peer hang launch forever",
                source.contains("soTimeout = 0"));
        assertTrue(source.contains("socket.soTimeout = IO_TIMEOUT_MILLIS"));
        assertTrue(source.contains("tlsSocket.soTimeout = IO_TIMEOUT_MILLIS"));
    }
}
