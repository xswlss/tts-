package com.example.audio

/**
 * Thread-safe circuit breaker for online TTS engines.
 *
 * Prevents repeated timeouts and jarring voice flip-flopping on unstable networks by
 * temporarily bypassing the online engine in favor of System TTS until either the
 * cooldown window expires or the listener advances to a new chapter.
 */
class OnlineTtsCircuitBreaker(
    private val failureThreshold: Int = 2,
    private val cooldownMs: Long = 180_000L
) {
    private var consecutiveFailures: Int = 0
    private var openUntilMs: Long = 0L

    @Synchronized
    fun shouldBypassOnline(nowMs: Long = System.currentTimeMillis()): Boolean {
        if (openUntilMs <= 0L) return false
        if (nowMs < openUntilMs) return true
        // Cooldown elapsed: allow a half-open probe
        openUntilMs = 0L
        consecutiveFailures = 0
        return false
    }

    @Synchronized
    fun recordOnlineSuccess() {
        consecutiveFailures = 0
        openUntilMs = 0L
    }

    @Synchronized
    fun recordOnlineFailure(
        isImmediateBreak: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        consecutiveFailures++
        return if (isImmediateBreak || consecutiveFailures >= failureThreshold) {
            openUntilMs = nowMs + cooldownMs
            true
        } else {
            false
        }
    }

    @Synchronized
    fun onChapterBoundary() {
        consecutiveFailures = 0
        openUntilMs = 0L
    }

    /**
     * Called when device network connectivity returns.
     * Clears any open cooldown immediately so the next paragraph/session can resume online TTS.
     * Returns true if the breaker was previously open or tracking failures.
     */
    @Synchronized
    fun onNetworkAvailable(): Boolean {
        val hadState = openUntilMs > 0L || consecutiveFailures > 0
        consecutiveFailures = 0
        openUntilMs = 0L
        return hadState
    }

    @Synchronized
    fun reset() {
        consecutiveFailures = 0
        openUntilMs = 0L
    }

    @Synchronized
    fun remainingCooldownSeconds(nowMs: Long = System.currentTimeMillis()): Long {
        if (openUntilMs <= nowMs) return 0L
        return ((openUntilMs - nowMs) + 999L) / 1000L
    }
}
