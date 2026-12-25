package roro.stellar.manager.startup.worker

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LaunchRecoveryPolicyTest {
    @Test
    fun forcedRestartIsNeverShortCircuitedByPing() {
        assertFalse(LaunchRecoveryPolicy.shouldSkipWorker(restartMode = true, ping = true))
        assertTrue(LaunchRecoveryPolicy.shouldSkipWorker(restartMode = false, ping = true))
        assertFalse(LaunchRecoveryPolicy.shouldSkipWorker(restartMode = false, ping = false))
    }

    @Test
    fun forcedRestartHonorsExplicitFlagEvenWhenBinderStillPings() {
        assertTrue(LaunchRecoveryPolicy.shouldForceRestart(forceRestart = true, ping = true))
        assertFalse(LaunchRecoveryPolicy.shouldForceRestart(forceRestart = false, ping = true))
        assertFalse("ordinary first activation must never kill a healthy existing server",
                LaunchRecoveryPolicy.shouldForceRestart(forceRestart = false, ping = false))
        assertTrue(LaunchRecoveryPolicy.shouldForceRestart(forceRestart = true, ping = false))
    }

    @Test
    fun forcedRecoveryUsesSeparateQueueAndCancelsQueuedOrdinaryStart() {
        assertTrue(LaunchRecoveryPolicy.workName(restartMode = true) !=
                LaunchRecoveryPolicy.workName(restartMode = false))
        assertTrue(LaunchRecoveryPolicy.shouldCancelOtherQueue(restartMode = true))
        assertFalse(LaunchRecoveryPolicy.shouldCancelOtherQueue(restartMode = false))
    }
}
