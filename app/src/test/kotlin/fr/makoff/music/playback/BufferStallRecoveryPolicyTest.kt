package fr.makoff.music.playback

import org.junit.Assert.*
import org.junit.Test

class BufferStallRecoveryPolicyTest {
    @Test fun recoveryIsAvailableAtOneMinuteAndPreservesRetryBudget() {
        val policy = BufferStallRecoveryPolicy()
        assertTrue(policy.recordAttempt("song", 60_000))
        assertTrue(policy.recordAttempt("song", 60_000))
        assertFalse(policy.canAttempt("song", 60_000))
        assertFalse(policy.canAttempt("song", 59_000))
        assertTrue(policy.canAttempt("song", 75_000))
        assertTrue(policy.recordAttempt("song", 75_000))
        assertTrue(policy.recordAttempt("other", 60_000))
        policy.reset()
        assertTrue(policy.canAttempt("song", 60_000))
    }
}
