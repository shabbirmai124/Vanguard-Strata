package io.vanguard.strata.client.telemetry

import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.VectorMarkupAnnotation
import kotlinx.coroutines.flow.Flow

data class RawAccelerationSample(
    val x: Float,
    val y: Float,
    val z: Float,
    val timestampNanos: Long
)

data class TelemetryFrame(
    val pitchDegrees: Double,
    val rollDegrees: Double,
    val tiltDegrees: Double,
    val linearMagnitudeMps2: Double,
    val estimatedFreqHz: Double,
    val peakAmplitudeMps2: Double,
    val peakFreqHz: Double,
    val samplesWindow: List<Float>,
    val timestampNanos: Long
)

data class CapturedCrackMedia(
    val localFilePath: String,
    val photoSha256: String,
    val byteSize: Long,
    val widthPx: Int,
    val heightPx: Int
)

interface StructuralTelemetrySource {
    fun observeRawSamples(): Flow<RawAccelerationSample>
}

interface MediaCaptureBridge {
    fun hasCameraPermission(): Boolean
    suspend fun captureOrImportAnnotatedPhoto(
        sourceUriOrNull: String?,
        annotations: List<VectorMarkupAnnotation>
    ): StrataResult<CapturedCrackMedia, StrataError>
}
