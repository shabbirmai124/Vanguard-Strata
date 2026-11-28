package io.vanguard.strata.client.database

import io.vanguard.strata.client.model.CachedStructure
import io.vanguard.strata.client.model.DraftPinInput
import io.vanguard.strata.client.model.LocalDefectPin
import io.vanguard.strata.client.model.LocalInspection
import io.vanguard.strata.client.model.MediaUploadJob
import io.vanguard.strata.client.model.MediaUploadStatus
import io.vanguard.strata.client.model.SyncAttemptLog
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.SyncState
import io.vanguard.strata.contracts.VectorMarkupAnnotation
import io.vanguard.strata.db.CachedStructureEntity
import io.vanguard.strata.db.LocalDefectPinEntity
import io.vanguard.strata.db.LocalInspectionEntity
import io.vanguard.strata.db.MediaUploadQueueEntity
import io.vanguard.strata.db.StrataLedgerQueries
import io.vanguard.strata.db.SyncAttemptLogEntity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.coroutines.cancellation.CancellationException

internal suspend fun <T> safeDbOperation(
    operation: String,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    block: () -> T
): StrataResult<T, StrataError> =
    withContext(ioDispatcher) {
        try {
            StrataResult.Success(block())
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: IllegalStateException) {
            StrataResult.Failure(StrataError.StorageFailure(operation, ex.message ?: "database state error"))
        } catch (ex: IllegalArgumentException) {
            StrataResult.Failure(StrataError.StorageFailure(operation, ex.message ?: "database argument error"))
        }
    }

internal fun StrataLedgerQueries.insertPinAndMaybeMedia(
    recordId: String,
    draftPin: DraftPinInput,
    nowMs: Long,
    json: Json,
    fileSizeProvider: (String) -> Long
) {
    insertPin(
        pinId = draftPin.pinId,
        recordId = recordId,
        pinNumber = draftPin.pinNumber.toLong(),
        normalizedX = draftPin.normalizedX.toDouble(),
        normalizedY = draftPin.normalizedY.toDouble(),
        crackWidthMm = draftPin.crackWidthMm,
        tiltAngleDegrees = draftPin.tiltAngleDegrees,
        peakVibrationHz = draftPin.peakVibrationHz,
        localPhotoUri = draftPin.localPhotoPath,
        photoSha256 = draftPin.photoSha256,
        markupAnnotationsJson = json.encodeToString(draftPin.markupAnnotations),
        notes = draftPin.notes
    )
    val photoPath = draftPin.localPhotoPath
    if (!photoPath.isNullOrBlank() && draftPin.photoSha256.isNotEmpty()) {
        val mediaId = "$recordId-${draftPin.pinId}"
        val size = fileSizeProvider(photoPath)
        insertMediaQueueIgnore(
            mediaId = mediaId,
            recordId = recordId,
            pinId = draftPin.pinId,
            localFilePath = photoPath,
            photoSha256 = draftPin.photoSha256,
            byteSize = size,
            uploadedBytes = 0L,
            uploadStatus = MediaUploadStatus.PENDING.name,
            retryCount = 0L,
            serverStorageUrl = null,
            updatedAtEpochMillis = nowMs
        )
    }
}

internal fun StrataLedgerQueries.upsertInspectionRow(
    recordId: String,
    structureId: String,
    inspectorId: String,
    inspectorName: String,
    version: Long,
    clientCapturedAtEpochMillis: Long,
    latitude: Double,
    longitude: Double,
    severity: String,
    checklistAnswersJson: String,
    previousHash: String,
    recordHash: String,
    syncState: String,
    serverConflictPayloadJson: String?,
    retryCount: Long,
    nextAttemptEpochMillis: Long,
    updatedAtEpochMillis: Long
) {
    val existing = selectInspectionById(recordId).executeAsOneOrNull()
    if (existing == null) {
        insertInspectionIgnore(
            recordId = recordId,
            structureId = structureId,
            inspectorId = inspectorId,
            inspectorName = inspectorName,
            version = version,
            clientCapturedAtEpochMillis = clientCapturedAtEpochMillis,
            latitude = latitude,
            longitude = longitude,
            severity = severity,
            checklistAnswersJson = checklistAnswersJson,
            previousHash = previousHash,
            recordHash = recordHash,
            syncState = syncState,
            serverConflictPayloadJson = serverConflictPayloadJson,
            retryCount = retryCount,
            nextAttemptEpochMillis = nextAttemptEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis
        )
    } else {
        updateInspectionFull(
            structureId = structureId,
            inspectorId = inspectorId,
            inspectorName = inspectorName,
            version = version,
            clientCapturedAtEpochMillis = clientCapturedAtEpochMillis,
            latitude = latitude,
            longitude = longitude,
            severity = severity,
            checklistAnswersJson = checklistAnswersJson,
            previousHash = previousHash,
            recordHash = recordHash,
            syncState = syncState,
            serverConflictPayloadJson = serverConflictPayloadJson,
            retryCount = retryCount,
            nextAttemptEpochMillis = nextAttemptEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
            recordId = recordId
        )
    }
}

internal fun LocalInspectionEntity.toLocalInspection(
    queries: StrataLedgerQueries,
    json: Json
): LocalInspection {
    val pinEntities = queries.selectPinsByRecordId(recordId).executeAsList()
    val mediaByPinId = queries.selectMediaForRecord(recordId)
        .executeAsList()
        .associateBy { it.pinId }

    val localPins = pinEntities.map { pinRow ->
        val domainPin = pinRow.toDefectPin(json)
        val mediaStatus = mediaByPinId[pinRow.pinId]?.uploadStatus?.let { MediaUploadStatus.valueOf(it) }
            ?: MediaUploadStatus.UPLOADED
        LocalDefectPin(
            pin = domainPin,
            localPhotoPath = pinRow.localPhotoUri,
            mediaUploadStatus = mediaStatus
        )
    }

    val record = InspectionLedgerRecord(
        recordId = recordId,
        structureId = structureId,
        inspectorId = inspectorId,
        inspectorName = inspectorName,
        version = version,
        clientCapturedAtEpochMillis = clientCapturedAtEpochMillis,
        latitude = latitude,
        longitude = longitude,
        severity = SeverityLevel.valueOf(severity),
        checklistAnswers = json.decodeFromString<List<ChecklistAnswer>>(checklistAnswersJson),
        pins = localPins.map { it.pin },
        previousRecordHash = previousHash,
        recordHash = recordHash
    )
    val serverSnapshot = serverConflictPayloadJson?.let { raw ->
        runCatching { json.decodeFromString<InspectionLedgerRecord>(raw) }.getOrNull()
    }

    return LocalInspection(
        record = record,
        syncState = SyncState.valueOf(syncState),
        serverConflictSnapshot = serverSnapshot,
        retryCount = retryCount.toInt(),
        nextAttemptEpochMillis = nextAttemptEpochMillis,
        updatedAtEpochMillis = updatedAtEpochMillis,
        localPins = localPins
    )
}

internal fun DraftPinInput.toDomainPin(): DefectPin = DefectPin(
    pinId = pinId,
    pinNumber = pinNumber,
    normalizedX = normalizedX,
    normalizedY = normalizedY,
    crackWidthMm = crackWidthMm,
    tiltAngleDegrees = tiltAngleDegrees,
    peakVibrationHz = peakVibrationHz,
    photoSha256 = photoSha256,
    markupAnnotations = markupAnnotations,
    notes = notes
)

internal fun CachedStructureEntity.toCachedStructure(json: Json): CachedStructure = CachedStructure(
    summary = StructureSummary(
        structureId = structureId,
        structureCode = structureCode,
        title = title,
        category = StructureCategory.valueOf(category),
        region = region,
        centerLatitude = centerLatitude,
        centerLongitude = centerLongitude,
        blueprintAssetUrl = blueprintAssetUrl,
        checklistSchema = json.decodeFromString<List<ChecklistFieldSchema>>(checklistSchemaJson),
        authoritativeVersion = authoritativeVersion,
        latestRecordHash = latestRecordHash,
        updatedAtEpochMillis = updatedAtEpochMillis
    ),
    localBlueprintPath = localBlueprintPath,
    isBlueprintCachedOffline = !localBlueprintPath.isNullOrBlank()
)

internal fun LocalDefectPinEntity.toDefectPin(json: Json): DefectPin = DefectPin(
    pinId = pinId,
    pinNumber = pinNumber.toInt(),
    normalizedX = normalizedX.toFloat(),
    normalizedY = normalizedY.toFloat(),
    crackWidthMm = crackWidthMm,
    tiltAngleDegrees = tiltAngleDegrees,
    peakVibrationHz = peakVibrationHz,
    photoSha256 = photoSha256,
    markupAnnotations = json.decodeFromString<List<VectorMarkupAnnotation>>(markupAnnotationsJson),
    notes = notes
)

internal fun MediaUploadQueueEntity.toMediaUploadJob(): MediaUploadJob = MediaUploadJob(
    mediaId = mediaId,
    recordId = recordId,
    pinId = pinId,
    localFilePath = localFilePath,
    photoSha256 = photoSha256,
    byteSize = byteSize,
    uploadedBytes = uploadedBytes,
    status = MediaUploadStatus.valueOf(uploadStatus),
    retryCount = retryCount.toInt(),
    serverStorageUrl = serverStorageUrl
)

internal fun SyncAttemptLogEntity.toSyncAttemptLog(): SyncAttemptLog = SyncAttemptLog(
    logId = logId,
    recordId = recordId,
    attemptedAtEpochMillis = attemptedAtEpochMillis,
    httpStatusCode = httpStatusCode?.toInt(),
    outcome = outcome,
    detail = detail
)
