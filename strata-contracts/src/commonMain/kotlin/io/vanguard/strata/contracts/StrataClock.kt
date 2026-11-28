package io.vanguard.strata.contracts

import kotlin.math.max
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.TimeSource

/**
 * Injectable multiplatform wall-clock abstraction for deterministic testing.
 */
fun interface StrataClock {
    fun nowEpochMillis(): Long
}

/**
 * Injectable monotonic uptime abstraction immune to manual device clock rollbacks.
 */
fun interface MonotonicClock {
    fun elapsedMillis(): Long
}

/**
 * Production wall clock backed by Kotlin's standard library [Clock.System].
 */
@OptIn(ExperimentalTime::class)
class SystemStrataClock : StrataClock {
    override fun nowEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()
}

/**
 * Production monotonic clock backed by Kotlin's [TimeSource.Monotonic].
 */
class SystemMonotonicClock : MonotonicClock {
    private val origin = TimeSource.Monotonic.markNow()

    override fun elapsedMillis(): Long = origin.elapsedNow().inWholeMilliseconds
}

/**
 * Combines an anchor server/login epoch with monotonic elapsed uptime ticks so inspection
 * timestamps never move backward even if a user manipulates their device clock offline.
 */
class MonotonicEpochTracker(
    private val anchorEpochMillis: Long,
    private val anchorElapsedMillis: Long,
    private val monotonicClock: MonotonicClock
) : StrataClock {
    private var lastIssuedEpochMillis: Long = anchorEpochMillis

    override fun nowEpochMillis(): Long {
        val elapsedDelta = max(0L, monotonicClock.elapsedMillis() - anchorElapsedMillis)
        val candidate = anchorEpochMillis + elapsedDelta
        val monotonic = max(candidate, lastIssuedEpochMillis)
        lastIssuedEpochMillis = monotonic
        return monotonic
    }
}
