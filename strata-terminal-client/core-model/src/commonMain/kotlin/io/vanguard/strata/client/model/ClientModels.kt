package io.vanguard.strata.client.model

import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.SyncState

enum class MediaUploadStatus {
    PENDING,
    UPLOADING,
    UPLOADED,
    FAILED
}

data class CachedStructure(
    val summary: StructureSummary,
    val localBlueprintPath: String?,
    val isBlueprintCachedOffline: Boolean
)

data class LocalDefectPin(
    val pin: DefectPin,
    val localPhotoPath: String?,
    val mediaUploadStatus: MediaUploadStatus
)

data class LocalInspection(
    val record: InspectionLedgerRecord,
    val syncState: SyncState,
    val serverConflictSnapshot: InspectionLedgerRecord?,
    val retryCount: Int,
    val nextAttemptEpochMillis: Long,
    val updatedAtEpochMillis: Long,
    val localPins: List<LocalDefectPin>
)

data class MediaUploadJob(
    val mediaId: String,
    val recordId: String,
    val pinId: String,
    val localFilePath: String,
    val photoSha256: String,
    val byteSize: Long,
    val uploadedBytes: Long,
    val status: MediaUploadStatus,
    val retryCount: Int,
    val serverStorageUrl: String?
)

data class SyncAttemptLog(
    val logId: Long,
    val recordId: String,
    val attemptedAtEpochMillis: Long,
    val httpStatusCode: Int?,
    val outcome: String,
    val detail: String
)

sealed interface SyncBannerStatus {
    data object OnlineVerified : SyncBannerStatus
    data class OfflineQueued(val queuedBlocks: Int) : SyncBannerStatus
    data class SyncingDelta(val activeCount: Int, val uploadedBytes: Long, val totalBytes: Long) : SyncBannerStatus
    data class ConflictRequired(val conflictCount: Int) : SyncBannerStatus
}

data class TelemetryBurstSnapshot(
    val pitchDegrees: Double,
    val rollDegrees: Double,
    val tiltDegrees: Double,
    val peakVibrationHz: Double,
    val peakAccelerationMps2: Double,
    val capturedAtEpochMillis: Long
)

data class DraftPinInput(
    val pinId: String,
    val pinNumber: Int,
    val normalizedX: Float,
    val normalizedY: Float,
    val crackWidthMm: Double,
    val tiltAngleDegrees: Double,
    val peakVibrationHz: Double,
    val localPhotoPath: String?,
    val photoSha256: String,
    val markupAnnotations: List<io.vanguard.strata.contracts.VectorMarkupAnnotation> = emptyList(),
    val notes: String
)

data class DraftInspectionPayload(
    val recordId: String,
    val structureId: String,
    val inspectorId: String,
    val inspectorName: String,
    val version: Long,
    val clientCapturedAtEpochMillis: Long,
    val latitude: Double,
    val longitude: Double,
    val severity: SeverityLevel,
    val checklistAnswers: List<ChecklistAnswer>,
    val pins: List<DraftPinInput>
)

/**
 * Multiplatform encrypted credential vault abstraction backed by Android Keystore or Desktop AES-GCM.
 */
interface CredentialStore {
    suspend fun readTokens(): StrataResult<AuthTokens?, StrataError>
    suspend fun saveTokens(tokens: AuthTokens): StrataResult<Unit, StrataError>
    suspend fun clearTokens(): StrataResult<Unit, StrataError>
    suspend fun verifyHardwareBackedIntegrity(): StrataResult<Boolean, StrataError>
}
