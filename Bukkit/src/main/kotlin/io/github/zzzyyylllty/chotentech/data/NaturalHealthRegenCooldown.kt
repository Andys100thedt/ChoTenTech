package io.github.zzzyyylllty.chotentech.data

/** Pure, monotonic-time cooldown for natural health regeneration after a real health loss. */
class NaturalHealthRegenCooldown(private val pauseMillis: Long = DEFAULT_PAUSE_MILLIS) {
    private var lastLossAtNanos: Long? = null

    fun recordHealthLoss(nowNanos: Long) {
        lastLossAtNanos = nowNanos
    }

    fun isPaused(nowNanos: Long): Boolean {
        val last = lastLossAtNanos ?: return false
        val elapsed = nowNanos - last
        // A negative elapsed value indicates a non-monotonic or synthetic test clock reset.
        return elapsed >= 0 && elapsed < pauseMillis * NANOS_PER_MILLI
    }

    companion object {
        const val DEFAULT_PAUSE_MILLIS = 10_000L
        private const val NANOS_PER_MILLI = 1_000_000L
    }
}
