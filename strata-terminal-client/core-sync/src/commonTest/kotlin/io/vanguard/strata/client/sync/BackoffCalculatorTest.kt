package io.vanguard.strata.client.sync

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertTrue

class BackoffCalculatorTest {
    @Test
    fun `exponential backoff bounds stay strictly inside 50 to 100 percent of ceiling`() {
        val calc = BackoffCalculator(Random(7))
        for (attempt in 0..8) {
            val ceiling = minOf(
                BackoffCalculator.MAX_CEILING_MS,
                BackoffCalculator.BASE_DELAY_MS * (1L shl attempt)
            )
            val delay = calc.nextDelayMillis(attempt)
            assertTrue(delay in (ceiling / 2L)..ceiling, "attempt=$attempt delay=$delay ceiling=$ceiling")
        }
    }
}
