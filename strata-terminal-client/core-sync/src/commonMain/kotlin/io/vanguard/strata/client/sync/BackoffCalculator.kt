package io.vanguard.strata.client.sync

import kotlin.math.min
import kotlin.random.Random

/**
 * Computes capped exponential backoff delays with 50%-100% full jitter to prevent thundering herds.
 */
class BackoffCalculator(
    private val random: Random = Random.Default
) {
    fun nextDelayMillis(attemptCount: Int): Long {
        val clampedExponent = attemptCount.coerceIn(0, MAX_EXPONENT)
        val rawDelay = BASE_DELAY_MS * (1L shl clampedExponent)
        val ceiling = min(MAX_CEILING_MS, rawDelay)
        val halfCeiling = ceiling / 2L
        val jitterSpan = (ceiling - halfCeiling).coerceAtLeast(0L)
        val jitter = if (jitterSpan > 0L) random.nextLong(0L, jitterSpan + 1L) else 0L
        return halfCeiling + jitter
    }

    companion object {
        const val BASE_DELAY_MS = 2_000L
        const val MAX_CEILING_MS = 300_000L
        private const val MAX_EXPONENT = 10
    }
}
