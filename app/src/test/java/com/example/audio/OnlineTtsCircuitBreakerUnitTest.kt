package com.example.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnlineTtsCircuitBreakerUnitTest {

    @Test
    fun opensAfterThreshold_staysOpenDuringChapterSwitchInCooldown_andRecoversAfterCooldown() {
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

        // Switching chapters while STILL inside cooldown MUST keep breaker open (prevents per-chapter timeouts!)
        repeat(5) { idx ->
            assertFalse(breaker.onChapterBoundary(nowMs = t0 + 5_000L + idx * 1_000L))
            assertTrue(breaker.shouldBypassOnline(t0 + 5_000L + idx * 1_000L))
        }

        // Still open right before cooldown expires
        assertTrue(breaker.shouldBypassOnline(t0 + 61_999L))

        // Cooldown elapsed -> enters half-open probe state
        assertFalse(breaker.shouldBypassOnline(t0 + 62_000L))
        assertTrue(breaker.isHalfOpen())
        assertEquals(0L, breaker.remainingCooldownSeconds(t0 + 62_000L))

        // Half-open probe failure MUST immediately re-open cooldown (no extra double-timeout)
        assertTrue(breaker.recordOnlineFailure(nowMs = t0 + 63_000L))
        assertFalse(breaker.isHalfOpen())
        assertTrue(breaker.shouldBypassOnline(t0 + 64_000L))

        // Chapter boundary AFTER cooldown expires allows half-open probe
        assertTrue(breaker.onChapterBoundary(nowMs = t0 + 125_000L))
        assertTrue(breaker.isHalfOpen())
        breaker.recordOnlineSuccess()
        assertFalse(breaker.isHalfOpen())
        assertFalse(breaker.shouldBypassOnline(t0 + 126_000L))

        // Immediate break (e.g. whole-chapter Edge stream error) opens at once
        assertTrue(breaker.recordOnlineFailure(isImmediateBreak = true, nowMs = t0 + 130_000L))
        assertTrue(breaker.shouldBypassOnline(t0 + 131_000L))
    }

    @Test
    fun networkRestoration_entersHalfOpenProbe_andClosesCleanlyOnSuccess() {
        val breaker = OnlineTtsCircuitBreaker(failureThreshold = 2, cooldownMs = 180_000L)
        val t0 = 5_000_000L

        assertFalse(breaker.onNetworkAvailable())
        assertFalse(breaker.recordOnlineFailure(nowMs = t0))
        assertTrue(breaker.recordOnlineFailure(nowMs = t0 + 1_000L))
        assertTrue(breaker.shouldBypassOnline(t0 + 2_000L))

        // Network returns -> immediately leaves cooldown into half-open probe
        assertTrue(breaker.onNetworkAvailable())
        assertTrue(breaker.isHalfOpen())
        assertFalse(breaker.shouldBypassOnline(t0 + 3_000L))

        // If network is still flaky, 1 failure immediately re-opens cooldown
        assertTrue(breaker.recordOnlineFailure(nowMs = t0 + 4_000L))
        assertTrue(breaker.shouldBypassOnline(t0 + 5_000L))

        // Network returns again and probe succeeds -> fully closed
        assertTrue(breaker.onNetworkAvailable())
        breaker.recordOnlineSuccess()
        assertFalse(breaker.isHalfOpen())
        assertFalse(breaker.shouldBypassOnline(t0 + 6_000L))
        assertFalse(breaker.onNetworkAvailable())
    }
}
