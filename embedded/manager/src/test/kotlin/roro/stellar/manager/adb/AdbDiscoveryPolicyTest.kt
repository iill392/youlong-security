package roro.stellar.manager.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbDiscoveryPolicyTest {
    @Test
    fun skipsEverySelfAdvertisedInstanceButNotSystemAdbd() {
        assertTrue(isSelfAdvertisedInstance("adb-a25a8c3e-adbguard-pairing"))
        assertTrue(isSelfAdvertisedInstance("adb-a25a8c3e-adbguard"))
        assertTrue(isSelfAdvertisedInstance("adb-a25a8c3e-adbguard-pairing (2)"))
        assertTrue(isSelfAdvertisedInstance("adb-a25a8c3e-adbguard (1769)"))
        assertTrue(isSelfAdvertisedInstance("adb-0000-youlong-pairing"))
        assertTrue(isSelfAdvertisedInstance("youlong-legacy"))
        assertFalse(isSelfAdvertisedInstance("adb-1546479216000X2-xCa8yS"))
        assertFalse(isSelfAdvertisedInstance("adb-a25a8c3e-adbguard-other"))
        assertFalse(isSelfAdvertisedInstance(null))
    }

    @Test
    fun trackerReplacesStalePortWithLatestResolvedPort() {
        val tracker = PairingPortTracker()

        assertEquals(41729, tracker.accept(41729))
        assertNull("duplicate mDNS callback must not restart pairing UI", tracker.accept(41729))
        assertEquals(46859, tracker.accept(46859))
        assertEquals(46859, tracker.currentPort)
        assertNull(tracker.accept(0))
        assertNull(tracker.accept(65536))
    }

    @Test
    fun lostCurrentServiceInvalidatesPortAndAllowsFreshDiscovery() {
        val tracker = PairingPortTracker()
        assertEquals(41729, tracker.accept(41729))

        assertTrue(tracker.clear())
        assertEquals(-1, tracker.currentPort)
        assertFalse("second lost callback is harmless", tracker.clear())
        assertEquals(46859, tracker.accept(46859))
    }

    @Test
    fun concurrentLostCallbackMayOnlyClearTheExpectedPort() {
        val tracker = PairingPortTracker()
        assertEquals(41729, tracker.accept(41729))
        assertEquals(46859, tracker.accept(46859))

        assertFalse("stale lost for A must not erase newer B", tracker.clearIfCurrent(41729))
        assertEquals(46859, tracker.currentPort)
        assertTrue(tracker.clearIfCurrent(46859))
        assertEquals(-1, tracker.currentPort)
    }
}
