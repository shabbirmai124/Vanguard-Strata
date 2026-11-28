package io.vanguard.strata.client.telemetry

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class StructuralSignalProcessorTest {
    @Test
    fun `static tilted gravity vector isolates exact 45 degree roll without vibration spike`() = runTest {
        val processor = StructuralSignalProcessor(UnconfinedTestDispatcher(testScheduler))
        val gComponent = 9.81f / kotlin.math.sqrt(2.0f)
        val samples = List(15) { index ->
            RawAccelerationSample(
                x = 0f,
                y = gComponent,
                z = gComponent,
                timestampNanos = (index + 1L) * 20_000_000L
            )
        }

        val frames = processor.processStream(flowOf(*samples.toTypedArray())).take(15).toList()
        val last = frames.last()
        assertTrue(abs(last.rollDegrees - 45.0) < 0.25, "expected ~45deg roll, got ${last.rollDegrees}")
        assertTrue(last.linearMagnitudeMps2 < 0.05, "static tilt should have near-zero linear vibration")
    }

    @Test
    fun `exynos zeroed wakeup timestamp is dropped without emitting NaN`() = runTest {
        val processor = StructuralSignalProcessor(UnconfinedTestDispatcher(testScheduler))
        val samples = listOf(
            RawAccelerationSample(0f, 0f, 9.81f, timestampNanos = 0L),
            RawAccelerationSample(0f, 0f, 9.81f, timestampNanos = 20_000_000L)
        )
        val frames = processor.processStream(flowOf(*samples.toTypedArray())).toList()
        assertEquals(1, frames.size)
        assertFalse(frames.first().tiltDegrees.isNaN())
        assertFalse(frames.first().estimatedFreqHz.isNaN())
    }

    @Test
    fun `ring buffer caps strictly at 120 samples and tare zeroes relative tilt`() = runTest {
        val processor = StructuralSignalProcessor(UnconfinedTestDispatcher(testScheduler))
        val baseline = List(140) { idx ->
            RawAccelerationSample(
                x = 1.70f,
                y = 0f,
                z = 9.66f,
                timestampNanos = (idx + 1L) * 16_000_000L
            )
        }
        val initialFrames = processor.processStream(flowOf(*baseline.toTypedArray())).toList()
        val tail = initialFrames.last()
        assertTrue(tail.samplesWindow.size <= StructuralSignalProcessor.RING_BUFFER_CAPACITY)
        assertTrue(abs(tail.pitchDegrees) > 5.0)

        processor.calibrateZeroSurface()
        val afterTare = processor.processStream(
            flowOf(RawAccelerationSample(1.70f, 0f, 9.66f, 3_000_000_000L))
        ).toList().last()
        assertTrue(abs(afterTare.pitchDegrees) < 0.5, "expected near-zero tared pitch, got ${afterTare.pitchDegrees}")
    }
}
