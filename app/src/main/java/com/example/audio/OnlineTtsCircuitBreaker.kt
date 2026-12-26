package com.example.audio

/**
 * Thread-safe circuit breaker for online TTS engines.
 *
 * Prevents repeated timeouts and jarring voice flip-flopping on unstable networks by
 * temporarily bypassing the online engine in favor of System TTS until either the
 * cooldown window expires (entering half-open probe state) or device connectivity returns.
 */
class OnlineTtsCircuitBreaker(
    private val failureThreshold: Int = 2,
    private val cooldownMs: Long = 180_000L
) {
    private var consecutiveFailures: Int = 0
    private var openUntilMs: Long = 0L
    private var halfOpen: Boolean = false

    @Synchronized
    fun shouldBypassOnline(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (openUntilMs <= 0L) return false
        if (nowMs < openUntilMs) return true
        // Cooldown elapsed: enter half-open state to allow a single probe request
        openUntilMs = 0L
        halfOpen = true
        consecutiveFailures = 0
        return false
    }

    @Synchronized
    fun recordOnlineSuccess() {
        consecutiveFailures = 0
        openUntilMs = 0L
        halfOpen = false
    }

    @Synchronized
    fun recordOnlineFailure(
        isImmediateBreak: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        consecutiveFailures++
        return if (isImmediateBreak || halfOpen || consecutiveFailures >= failureThreshold) {
            openUntilMs = nowMs + cooldownMs
            halfOpen = false
            true
        } else {
            false
        }
    }

    /**
     * Called when switching chapters.
     *
     * Crucially keeps the breaker OPEN while inside the active cooldown window so continuous
     * weak-network playback never suffers repeated per-chapter timeouts. Only clears prior
     * transient failure counts once cooldown has already expired.
     * Returns true if the breaker is closed / ready to attempt online playback.
     */
    @Synchronized
    fun onChapterBoundary(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (openUntilMs > nowMs) {
            return false
        }
        if (openUntilMs > 0L) {
            // Cooldown expired: allow a half-open probe at the chapter boundary
            openUntilMs = 0L
            halfOpen = true
        }
        consecutiveFailures = 0
        return true
    }

    /**
     * Called when device network connectivity returns.
     * Leaves cooldown immediately in half-open probe mode so a single success restores online
     * playback, while a still-broken upstream immediately re-opens cooldown without double timeout.
     * Returns true if the breaker was previously open or tracking failures.
     */
    @Synchronized
    fun onNetworkAvailable(): Boolean {
        val hadState = openUntilMs > 0L || consecutiveFailures > 0 || halfOpen
        if (openUntilMs > 0L) {
            openUntilMs = 0L
            halfOpen = true
        }
        consecutiveFailures = 0
        return hadState
    }

    @Synchronized
    fun reset() {
        consecutiveFailures = 0
        openUntilMs = 0L
        halfOpen = false
    }

    @Synchronized
    fun isHalfOpen(): Boolean = halfOpen

    @Synchronized
    fun remainingCooldownSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        if (openUntilMs <= nowMs) return 0L
        return ((openUntilMs - nowMs) + 999L) / 1000L
    }
}
