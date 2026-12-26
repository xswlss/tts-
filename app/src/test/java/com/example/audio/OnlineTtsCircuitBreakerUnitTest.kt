package com.example.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineTtsCircuitBreakerUnitTest {

    @Test
    fun opensAfterThreshold_recoversAfterCooldown_andResetsOnChapterOrSuccess() {
        val breaker = OnlineTtsCircuitBreaker(failureThreshold = 2, cooldownMs = 60_000L)
        val t0 = 1_000_000L

        assertFalse(breaker.shouldBypassOnline(t0))

        // First failure keeps breaker closed
        assertFalse(breaker.recordOnlineFailure(nowMs = t0))
        assertFalse(breaker.shouldBypassOnline(t0 + 1_000L))

        // Second failure opens breaker for cooldown window
        assertTrue(breaker.recordOnlineFailure(nowMs = t0 + 2_000L))
        assertTrue(breaker.shouldBypassOnline(t0 + 3_000L))
        assertEquals(59L, breaker.remainingCooldownSeconds(t0 + 3_000L))

        // Still open before cooldown expires
        assertTrue(breaker.shouldBypassOnline(t0 + 61_999L))

        // Auto-recovers to half-open once cooldown elapses
        assertFalse(breaker.shouldBypassOnline(t0 + 62_000L))
        assertEquals(0L, breaker.remainingCooldownSeconds(t0 + 62_000L))

        // Immediate break (e.g. whole-chapter Edge stream error) opens at once
        assertTrue(breaker.recordOnlineFailure(isImmediateBreak = true, nowMs = t0 + 70_000L))
        assertTrue(breaker.shouldBypassOnline(t0 + 71_000L))

        // Chapter boundary resets breaker so next chapter retries preferred online voice
        breaker.onChapterBoundary()
        assertFalse(breaker.shouldBypassOnline(t0 + 71_000L))

        // Success clears failure count
        assertFalse(breaker.recordOnlineFailure(nowMs = t0 + 80_000L))
        breaker.recordOnlineSuccess()
        assertFalse(breaker.recordOnlineFailure(nowMs = t0 + 81_000L))
    }

    @Test
    fun networkRestoration_immediatelyRecoversOnlineEngine() {
        val breaker = OnlineTtsCircuitBreaker(failureThreshold = 2, cooldownMs = 180_000L)
        val t0 = 5_000_000L

        assertFalse(breaker.onNetworkAvailable())
        assertFalse(breaker.recordOnlineFailure(nowMs = t0))
        assertTrue(breaker.recordOnlineFailure(nowMs = t0 + 1_000L))
        assertTrue(breaker.shouldBypassOnline(t0 + 2_000L))

        // Restoring connectivity clears the open breaker immediately
        assertTrue(breaker.onNetworkAvailable())
        assertFalse(breaker.shouldBypassOnline(t0 + 3_000L))
        assertEquals(0L, breaker.remainingCooldownSeconds(t0 + 3_000L))
        assertFalse(breaker.onNetworkAvailable())
    }
}
