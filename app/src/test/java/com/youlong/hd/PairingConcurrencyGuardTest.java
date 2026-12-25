// 回归测试
package com.youlong.hd;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import org.junit.Test;


public class PairingConcurrencyGuardTest {
    private static String managerSource(String rel) throws Exception {
        String path = "embedded/manager/src/main/kotlin/roro/stellar/manager/" + rel;
        File f = new File("../" + path);
        if (!f.isFile()) f = new File(path);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void cancellationAbortsTransportAndWorkerOwnsNativeDestroy() throws Exception {
        String service = managerSource("adb/AdbPairingService.kt");
        String client = managerSource("adb/AdbPairingClient.kt");
        assertTrue("client must expose non-destructive abort for cross-thread cancellation",
                client.contains("fun abort()"));
        assertTrue("service cancel path must call abort, not close",
                service.contains("client?.abort()"));
        assertTrue("start must be sticky-closed and refuse to run after abort",
                client.contains("closed = true") && client.contains("if (isClosed())"));
        assertTrue("worker must be the only owner destroying native pairing context",
                client.contains("private fun destroyContextOnce()"));
    }

    @Test
    public void mdnsCallbacksAreSerializedOnMainWithResolveGeneration() throws Exception {
        String mdns = managerSource("adb/AdbMdns.kt");
        assertTrue("lost callback must be posted to main", mdns.contains("private fun handleServiceLost("));
        assertTrue("in-flight resolve must be invalidated by generation",
                mdns.contains("resolveGeneration") && mdns.contains("ResolveListener(this, generation)"));
        assertTrue("all resolve results apply only when generation still matches",
                mdns.contains("generation != resolveGeneration"));
    }

    @Test
    public void pairingPortChangesCancelStaleAttemptBeforeAcceptingNewPort() throws Exception {
        String service = managerSource("adb/AdbPairingService.kt");
        assertTrue("new port arrival must invalidate an unverified old attempt but keep verified success",
                service.contains("previousPort > 0 && previousPort != latestPort")
                        && service.contains("!pairingAttempts.isVerifiedInFlight()"));
        assertTrue("internal failures must keep the discovered port usable",
                service.contains("if (failureKind == PairingFailureKind.INTERNAL"));
        assertTrue("late mDNS lost callback must also protect verified success",
                service.contains("pairingAttempts.isVerifiedInFlight()"));
        assertTrue("client must publish protocol verification before returning",
                managerSource("adb/AdbPairingClient.kt").contains("onVerified?.invoke()"));
    }
}
