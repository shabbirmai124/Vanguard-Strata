package io.vanguard.strata.client.telemetry

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.math.PI
import kotlin.math.sin

/**
 * Deterministic multi-harmonic bridge deck vibration simulator used on Desktop terminals
 * or headless verification builds lacking physical MEMS accelerometer hardware.
 */
class SyntheticTelemetrySource(
    private val intervalMillis: Long = DEFAULT_INTERVAL_MS
) : StructuralTelemetrySource {
    override fun observeRawSamples(): Flow<RawAccelerationSample> = flow {
        var step = 0L
        while (true) {
            val tSec = step * (intervalMillis / MILLIS_PER_SECOND)
            val primaryModal = MODAL_AMPLITUDE * sin(2.0 * PI * PRIMARY_FREQ_HZ * tSec).toFloat()
            val harmonicRipple = HARMONIC_AMPLITUDE * sin(2.0 * PI * HARMONIC_FREQ_HZ * tSec).toFloat()
            val microTilt = TILT_SWAY_AMPLITUDE * sin(2.0 * PI * SWAY_FREQ_HZ * tSec).toFloat()

            emit(
                RawAccelerationSample(
                    x = BASE_TILT_X + microTilt,
                    y = BASE_TILT_Y,
                    z = GRAVITY_Z + primaryModal + harmonicRipple,
                    timestampNanos = (step + 1L) * intervalMillis * NANOS_PER_MILLI
                )
            )
            step++
            delay(intervalMillis)
        }
    }

    companion object {
        private const val DEFAULT_INTERVAL_MS = 20L
        private const val MILLIS_PER_SECOND = 1_000.0
        private const val NANOS_PER_MILLI = 1_000_000L
        private const val GRAVITY_Z = 9.79f
        private const val BASE_TILT_X = 0.34f
        private const val BASE_TILT_Y = 0.18f
        private const val MODAL_AMPLITUDE = 0.65f
        private const val HARMONIC_AMPLITUDE = 0.22f
        private const val TILT_SWAY_AMPLITUDE = 0.08f
        private const val PRIMARY_FREQ_HZ = 14.5
        private const val HARMONIC_FREQ_HZ = 29.0
        private const val SWAY_FREQ_HZ = 0.4
    }
}
