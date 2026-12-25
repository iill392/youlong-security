package roro.stellar.manager.adb

import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException
import javax.net.ssl.SSLHandshakeException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbPairingAttemptsTest {
    @Test
    fun acceptsOnlyAsciiSixDigitCodes() {
        assertEquals("123456", normalizePairingCode(" 123456 "))
        assertNull(normalizePairingCode("12345"))
        assertNull(normalizePairingCode("12345a"))
        assertNull(normalizePairingCode("12 3456"))
        assertNull(normalizePairingCode("١٢٣٤٥٦"))
        assertNull(normalizePairingCode(null))
    }

    @Test
    fun onlyOnePairingAttemptMayRunAtATime() {
        val gate = PairingAttemptGate()
        assertNull("invalid port must not acquire the gate", gate.begin(0, "123456"))
        assertNull("invalid code must not acquire the gate", gate.begin(41729, "abcdef"))

        val first = gate.begin(41729, " 123456 ")
        assertNotNull(first)
        assertEquals("123456", first!!.code)
        assertTrue(gate.isActive(first))
        assertNull("double submit while active must be ignored", gate.begin(41729, "654321"))
        assertNull(gate.begin(46859, "654321"))

        assertTrue(gate.finish(first))
        assertFalse("finishing twice is ignored", gate.finish(first))
        val second = gate.begin(46859, "654321")
        assertNotNull(second)
        assertNotEquals(first.id, second!!.id)
    }

    @Test
    fun invalidatedAttemptCanNeverOverwriteNewerState() {
        val gate = PairingAttemptGate()
        val old = gate.begin(41729, "123456")!!

        gate.invalidate()
        assertFalse(gate.isActive(old))
        assertFalse(gate.finish(old))
        val fresh = gate.begin(46859, "654321")!!
        assertFalse(gate.finish(old))
        assertTrue(gate.isActive(fresh))
        assertTrue(gate.finish(fresh))
    }

    @Test
    fun verifiedSuccessIsProtectedFromLateMdnsCancellation() {
        val gate = PairingAttemptGate()
        val attempt = gate.begin(41729, "123456")!!

        assertFalse(gate.isVerifiedInFlight())
        assertTrue(gate.markVerified(attempt))
        assertTrue(gate.isVerifiedInFlight())
        assertTrue("a verified attempt must survive lost/new-port until worker finishes", gate.isActive(attempt))
        assertTrue(gate.finish(attempt))
        assertFalse(gate.isVerifiedInFlight())

        val failed = gate.begin(46859, "654321")!!
        assertFalse("failure path must remain cancellable", gate.isVerifiedInFlight())
        gate.invalidate()
        assertFalse(gate.markVerified(failed))
        assertFalse(gate.finish(failed))
    }

    @Test
    fun classifiesTransportProblemsWithoutClaimingTheCodeExpired() {
        assertEquals(
            PairingFailureKind.INVALID_CODE,
            classifyPairingFailure(AdbInvalidPairingCodeException())
        )
        assertEquals(
            PairingFailureKind.TIMEOUT,
            classifyPairingFailure(SocketTimeoutException("read timed out"))
        )
        assertEquals(
            PairingFailureKind.TRANSPORT,
            classifyPairingFailure(ConnectException("Connection refused"))
        )
        assertEquals(PairingFailureKind.TRANSPORT, classifyPairingFailure(EOFException()))
        assertEquals(
            PairingFailureKind.TRANSPORT,
            classifyPairingFailure(SSLHandshakeException("handshake failed"))
        )
        assertEquals(PairingFailureKind.PROTOCOL, classifyPairingFailure(null))
        assertEquals(
            PairingFailureKind.INTERNAL,
            classifyPairingFailure(IllegalStateException("bad key"))
        )
        assertTrue(pairingFailureText(PairingFailureKind.TRANSPORT).contains("端口"))
        assertFalse(pairingFailureText(PairingFailureKind.TRANSPORT).contains("配对码可能已过期"))
        assertFalse(
            "internal failures must not be mislabeled as a key initialization error",
            pairingFailureText(PairingFailureKind.INTERNAL).contains("密钥")
        )
    }
}
