package io.vanguard.strata.client.telemetry

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Isolates Earth's gravity vector (low-pass alpha = 0.85) from linear structural vibration,
 * tracking a 120-sample circular buffer and rolling 3-second peak windows off the main thread.
 */
class StructuralSignalProcessor(
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private var tarePitchOffsetDeg: Double = 0.0
    private var tareRollOffsetDeg: Double = 0.0
    private var latestRawPitchDeg: Double = 0.0
    private var latestRawRollDeg: Double = 0.0

    fun calibrateZeroSurface() {
        tarePitchOffsetDeg = latestRawPitchDeg
        tareRollOffsetDeg = latestRawRollDeg
    }

    fun resetTare() {
        tarePitchOffsetDeg = 0.0
        tareRollOffsetDeg = 0.0
    }

    fun processStream(rawSamples: Flow<RawAccelerationSample>): Flow<TelemetryFrame> = flow {
        val state = FilterState()
        rawSamples.collect { sample ->
            // Drop first sample if HAL emits timestampNanos == 0 post-wake to avoid dt spike.
            if (sample.timestampNanos <= 0L) {
                return@collect
            }
            val frame = processSingleSample(sample, state)
            emit(frame)
        }
    }
        .flowOn(defaultDispatcher)
        .conflate()

    private fun processSingleSample(
        sample: RawAccelerationSample,
        state: FilterState
    ): TelemetryFrame {
        if (!state.initialized) {
            state.gravityX = sample.x
            state.gravityY = sample.y
            state.gravityZ = sample.z
            state.initialized = true
        } else {
            state.gravityX = ALPHA * state.gravityX + ONE_MINUS_ALPHA * sample.x
            state.gravityY = ALPHA * state.gravityY + ONE_MINUS_ALPHA * sample.y
            state.gravityZ = ALPHA * state.gravityZ + ONE_MINUS_ALPHA * sample.z
        }

        val linX = sample.x - state.gravityX
        val linY = sample.y - state.gravityY
        val linZ = sample.z - state.gravityZ
        val linearMagnitude = sqrt((linX * linX + linY * linY + linZ * linZ).toDouble())

        val pitchRad = atan2(
            -state.gravityX.toDouble(),
            sqrt((state.gravityY * state.gravityY + state.gravityZ * state.gravityZ).toDouble())
        )
        val rollRad = atan2(state.gravityY.toDouble(), state.gravityZ.toDouble())
        val rawPitchDeg = pitchRad * RAD_TO_DEG
        val rawRollDeg = rollRad * RAD_TO_DEG
        latestRawPitchDeg = rawPitchDeg
        latestRawRollDeg = rawRollDeg

        val tiltRad = atan2(
            sqrt((state.gravityX * state.gravityX + state.gravityY * state.gravityY).toDouble()),
            state.gravityZ.toDouble()
        )
        val tiltDeg = tiltRad * RAD_TO_DEG

        val dominantAxis = linZ
        val freqHz = updateFrequencyEstimator(dominantAxis, sample.timestampNanos, state)
        state.pushSample(linearMagnitude.toFloat(), sample.timestampNanos, freqHz)

        return TelemetryFrame(
            pitchDegrees = rawPitchDeg - tarePitchOffsetDeg,
            rollDegrees = rawRollDeg - tareRollOffsetDeg,
            tiltDegrees = tiltDeg,
            linearMagnitudeMps2 = linearMagnitude,
            estimatedFreqHz = freqHz,
            peakAmplitudeMps2 = state.peakAmplitudeInWindow(sample.timestampNanos),
            peakFreqHz = state.peakFreqInWindow(sample.timestampNanos),
            samplesWindow = state.snapshotOrderedSamples(),
            timestampNanos = sample.timestampNanos
        )
    }

    private fun updateFrequencyEstimator(
        axisValue: Float,
        timestampNanos: Long,
        state: FilterState
    ): Double {
        val crossedPositive = state.prevAxisValue <= 0f && axisValue > ZERO_CROSS_HYSTERESIS
        state.prevAxisValue = axisValue
        if (crossedPositive) {
            val prevCross = state.lastCrossingNanos
            state.lastCrossingNanos = timestampNanos
            if (prevCross > 0L && timestampNanos > prevCross) {
                val periodSec = (timestampNanos - prevCross) / NANOS_PER_SECOND
                val instantHz = if (periodSec > MIN_PERIOD_SECONDS) 1.0 / periodSec else 0.0
                state.smoothedFreqHz = (FREQ_EMA * state.smoothedFreqHz + (1.0 - FREQ_EMA) * instantHz)
                    .coerceIn(0.0, MAX_OBSERVABLE_HZ)
            }
        }
        return state.smoothedFreqHz
    }

    private class FilterState {
        var initialized: Boolean = false
        var gravityX: Float = 0f
        var gravityY: Float = 0f
        var gravityZ: Float = EARTH_GRAVITY
        var prevAxisValue: Float = 0f
        var lastCrossingNanos: Long = 0L
        var smoothedFreqHz: Double = 0.0

        private val ringMagnitudes = FloatArray(RING_BUFFER_CAPACITY)
        private val ringTimestamps = LongArray(RING_BUFFER_CAPACITY)
        private val ringFreqs = DoubleArray(RING_BUFFER_CAPACITY)
        private var writeIndex: Int = 0
        private var count: Int = 0

        fun pushSample(magnitude: Float, timestampNanos: Long, freqHz: Double) {
            ringMagnitudes[writeIndex] = magnitude
            ringTimestamps[writeIndex] = timestampNanos
            ringFreqs[writeIndex] = freqHz
            writeIndex = (writeIndex + 1) % RING_BUFFER_CAPACITY
            if (count < RING_BUFFER_CAPACITY) {
                count++
            }
        }

        fun peakAmplitudeInWindow(nowNanos: Long): Double {
            val cutoff = nowNanos - PEAK_WINDOW_NANOS
            var peak = 0.0
            for (i in 0 until count) {
                if (ringTimestamps[i] >= cutoff) {
                    peak = max(peak, ringMagnitudes[i].toDouble())
                }
            }
            return peak
        }

        fun peakFreqInWindow(nowNanos: Long): Double {
            val cutoff = nowNanos - PEAK_WINDOW_NANOS
            var peak = 0.0
            for (i in 0 until count) {
                if (ringTimestamps[i] >= cutoff) {
                    peak = max(peak, ringFreqs[i])
                }
            }
            return peak
        }

        fun snapshotOrderedSamples(): List<Float> {
            val result = ArrayList<Float>(count)
            val start = if (count < RING_BUFFER_CAPACITY) 0 else writeIndex
            for (offset in 0 until count) {
                val idx = (start + offset) % RING_BUFFER_CAPACITY
                result.add(ringMagnitudes[idx])
            }
            return result
        }
    }

    companion object {
        const val ALPHA = 0.85f
        const val ONE_MINUS_ALPHA = 1.0f - ALPHA
        const val RING_BUFFER_CAPACITY = 120
        private const val EARTH_GRAVITY = 9.81f
        private const val RAD_TO_DEG = 180.0 / PI
        private const val NANOS_PER_SECOND = 1_000_000_000.0
        private const val PEAK_WINDOW_NANOS = 3_000_000_000L
        private const val ZERO_CROSS_HYSTERESIS = 0.02f
        private const val MIN_PERIOD_SECONDS = 0.005
        private const val MAX_OBSERVABLE_HZ = 120.0
        private const val FREQ_EMA = 0.7
    }
}
