package io.vanguard.strata.client.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.db.SqlDriver
import io.vanguard.strata.client.model.CachedStructure
import io.vanguard.strata.client.model.DraftInspectionPayload
import io.vanguard.strata.client.model.LocalInspection
import io.vanguard.strata.client.model.MediaUploadJob
import io.vanguard.strata.client.model.SyncAttemptLog
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.SyncState
import io.vanguard.strata.db.StrataDatabase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Single Source of Truth SQLDelight repository managing structures, drafts,
 * cryptographic sealing, media upload queues, and conflict snapshots.
 */
class LocalLedgerRepository(
    driver: SqlDriver,
    private val clock: StrataClock,
    private val json: Json,
    private val fileSizeProvider: (String) -> Long = { 0L },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val database = StrataDatabase(driver)
    private val queries = database.strataLedgerQueries

    private suspend fun <T> dbOp(operation: String, block: () -> T): StrataResult<T, StrataError> =
        safeDbOperation(operation, ioDispatcher, block)

    fun observeStructures(): Flow<List<CachedStructure>> =
        queries.selectAllStructures()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toCachedStructure(json) } }

    fun observeInspectionsForStructure(structureId: String): Flow<List<LocalInspection>> =
        queries.selectInspectionsByStructure(structureId)
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toLocalInspection(queries, json) } }

    fun observeOutboxRecords(): Flow<List<LocalInspection>> =
        queries.selectAllOutboxRecords()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toLocalInspection(queries, json) } }

    fun observeSyncLogs(): Flow<List<SyncAttemptLog>> =
        queries.selectRecentSyncLogs()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toSyncAttemptLog() } }

    suspend fun upsertStructures(
        structures: List<StructureSummary>,
        localBlueprintPathById: Map<String, String?> = emptyMap()
    ): StrataResult<Unit, StrataError> = dbOp("upsertStructures") {
        database.transaction {
            for (item in structures) {
                val existing = queries.selectStructureById(item.structureId).executeAsOneOrNull()
                val blueprintPath = localBlueprintPathById[item.structureId] ?: existing?.localBlueprintPath
                val schemaJson = json.encodeToString(item.checklistSchema)
                if (existing == null) {
                    queries.insertStructureIgnore(
                        structureId = item.structureId,
                        structureCode = item.structureCode,
                        title = item.title,
                        category = item.category.name,
                        region = item.region,
                        centerLatitude = item.centerLatitude,
                        centerLongitude = item.centerLongitude,
                        blueprintAssetUrl = item.blueprintAssetUrl,
                        localBlueprintPath = blueprintPath,
                        checklistSchemaJson = schemaJson,
                        authoritativeVersion = item.authoritativeVersion,
                        latestRecordHash = item.latestRecordHash,
                        updatedAtEpochMillis = item.updatedAtEpochMillis
                    )
                } else {
                    queries.updateStructure(
                        structureCode = item.structureCode,
                        title = item.title,
                        category = item.category.name,
                        region = item.region,
                        centerLatitude = item.centerLatitude,
                        centerLongitude = item.centerLongitude,
                        blueprintAssetUrl = item.blueprintAssetUrl,
                        localBlueprintPath = blueprintPath,
                        checklistSchemaJson = schemaJson,
                        authoritativeVersion = item.authoritativeVersion,
                        latestRecordHash = item.latestRecordHash,
                        updatedAtEpochMillis = item.updatedAtEpochMillis,
                        structureId = item.structureId
                    )
                }
            }
        }
    }

    suspend fun saveDraftInspection(payload: DraftInspectionPayload): StrataResult<Unit, StrataError> =
        dbOp("saveDraftInspection") {
            val nowMs = clock.nowEpochMillis()
            database.transaction {
                queries.upsertInspectionRow(
                    recordId = payload.recordId,
                    structureId = payload.structureId,
                    inspectorId = payload.inspectorId,
                    inspectorName = payload.inspectorName,
                    version = payload.version,
                    clientCapturedAtEpochMillis = payload.clientCapturedAtEpochMillis,
                    latitude = payload.latitude,
                    longitude = payload.longitude,
                    severity = payload.severity.name,
                    checklistAnswersJson = json.encodeToString(payload.checklistAnswers),
                    previousHash = LedgerHasher.GENESIS_HASH,
                    recordHash = LedgerHasher.GENESIS_HASH,
                    syncState = SyncState.DRAFT.name,
                    serverConflictPayloadJson = null,
                    retryCount = 0L,
                    nextAttemptEpochMillis = 0L,
                    updatedAtEpochMillis = nowMs
                )
                queries.deletePinsForRecord(payload.recordId)
                for (pin in payload.pins) {
                    queries.insertPin(
                        pinId = pin.pinId,
                        recordId = payload.recordId,
                        pinNumber = pin.pinNumber.toLong(),
                        normalizedX = pin.normalizedX.toDouble(),
                        normalizedY = pin.normalizedY.toDouble(),
                        crackWidthMm = pin.crackWidthMm,
                        tiltAngleDegrees = pin.tiltAngleDegrees,
                        peakVibrationHz = pin.peakVibrationHz,
                        localPhotoUri = pin.localPhotoPath,
                        photoSha256 = pin.photoSha256,
                        markupAnnotationsJson = json.encodeToString(pin.markupAnnotations),
                        notes = pin.notes
                    )
                }
            }
        }

    suspend fun loadLatestDraft(structureId: String): StrataResult<LocalInspection?, StrataError> =
        dbOp("loadLatestDraft") {
            queries.selectDraftForStructure(structureId).executeAsOneOrNull()?.toLocalInspection(queries, json)
        }

    suspend fun sealAndQueueInspection(
        payload: DraftInspectionPayload
    ): StrataResult<InspectionLedgerRecord, StrataError> = dbOp("sealAndQueueInspection") {
        val nowMs = clock.nowEpochMillis()
        database.transactionWithResult {
            val structure = queries.selectStructureById(payload.structureId).executeAsOneOrNull()
                ?: error("Structure '${payload.structureId}' missing in local cache.")
            val latestSealed = queries
                .selectInspectionsByStructure(payload.structureId)
                .executeAsList()
                .filter { it.syncState != SyncState.DRAFT.name }
                .maxWithOrNull(
                    compareBy<io.vanguard.strata.db.LocalInspectionEntity> { it.version }
                        .thenBy { it.clientCapturedAtEpochMillis }
                )
            val latestSealedHash = latestSealed?.recordHash
                ?: structure.latestRecordHash.ifBlank { LedgerHasher.GENESIS_HASH }
            val effectiveVersion = maxOf(
                payload.version,
                maxOf(structure.authoritativeVersion, latestSealed?.version ?: 0L) + 1L
            )

            val domainPins = payload.pins.map { it.toDomainPin() }
            val sealedHash = LedgerHasher.computeHash(
                recordId = payload.recordId,
                structureId = payload.structureId,
                inspectorId = payload.inspectorId,
                version = effectiveVersion,
                clientCapturedAtEpochMillis = payload.clientCapturedAtEpochMillis,
                latitude = payload.latitude,
                longitude = payload.longitude,
                severity = payload.severity,
                checklistAnswers = payload.checklistAnswers,
                pins = domainPins,
                previousRecordHash = latestSealedHash
            )
            val hasMedia = payload.pins.any { !it.localPhotoPath.isNullOrBlank() && it.photoSha256.isNotEmpty() }
            val initialSyncState = if (hasMedia) SyncState.UPLOADING_MEDIA else SyncState.QUEUED_FOR_SYNC

            queries.upsertInspectionRow(
                recordId = payload.recordId,
                structureId = payload.structureId,
                inspectorId = payload.inspectorId,
                inspectorName = payload.inspectorName,
                version = effectiveVersion,
                clientCapturedAtEpochMillis = payload.clientCapturedAtEpochMillis,
                latitude = payload.latitude,
                longitude = payload.longitude,
                severity = payload.severity.name,
                checklistAnswersJson = json.encodeToString(payload.checklistAnswers),
                previousHash = latestSealedHash,
                recordHash = sealedHash,
                syncState = initialSyncState.name,
                serverConflictPayloadJson = null,
                retryCount = 0L,
                nextAttemptEpochMillis = 0L,
                updatedAtEpochMillis = nowMs
            )

            queries.deletePinsForRecord(payload.recordId)
            payload.pins.forEach { draftPin ->
                queries.insertPinAndMaybeMedia(payload.recordId, draftPin, nowMs, json, fileSizeProvider)
            }

            InspectionLedgerRecord(
                recordId = payload.recordId,
                structureId = payload.structureId,
                inspectorId = payload.inspectorId,
                inspectorName = payload.inspectorName,
                version = effectiveVersion,
                clientCapturedAtEpochMillis = payload.clientCapturedAtEpochMillis,
                latitude = payload.latitude,
                longitude = payload.longitude,
                severity = payload.severity,
                checklistAnswers = payload.checklistAnswers,
                pins = domainPins,
                previousRecordHash = latestSealedHash,
                recordHash = sealedHash
            )
        }
    }

    suspend fun getReadyOutboxRecords(nowEpochMillis: Long): StrataResult<List<LocalInspection>, StrataError> =
        dbOp("getReadyOutboxRecords") {
            queries.selectReadyOutboxRecords(nowEpochMillis).executeAsList().map { it.toLocalInspection(queries, json) }
        }

    suspend fun getPendingMediaForRecord(recordId: String): StrataResult<List<MediaUploadJob>, StrataError> =
        dbOp("getPendingMediaForRecord") {
            queries.selectPendingMediaForRecord(recordId).executeAsList().map { it.toMediaUploadJob() }
        }

    suspend fun markMediaUploaded(
        mediaId: String,
        serverStorageUrl: String
    ): StrataResult<Unit, StrataError> = dbOp("markMediaUploaded") {
        queries.markMediaUploaded(
            serverStorageUrl = serverStorageUrl,
            updatedAtEpochMillis = clock.nowEpochMillis(),
            mediaId = mediaId
        )
    }

    suspend fun markMediaFailed(mediaId: String): StrataResult<Unit, StrataError> = dbOp("markMediaFailed") {
        queries.markMediaFailed(updatedAtEpochMillis = clock.nowEpochMillis(), mediaId = mediaId)
    }

    suspend fun markReadyForLedgerSync(recordId: String): StrataResult<Unit, StrataError> =
        dbOp("markReadyForLedgerSync") {
            val entity = queries.selectInspectionById(recordId).executeAsOneOrNull() ?: return@dbOp
            queries.updateInspectionSyncState(
                syncState = SyncState.QUEUED_FOR_SYNC.name,
                serverConflictPayloadJson = entity.serverConflictPayloadJson,
                retryCount = entity.retryCount,
                nextAttemptEpochMillis = entity.nextAttemptEpochMillis,
                updatedAtEpochMillis = clock.nowEpochMillis(),
                recordId = recordId
            )
        }

    suspend fun markSyncSuccess(committedRecord: InspectionLedgerRecord): StrataResult<Unit, StrataError> =
        dbOp("markSyncSuccess") {
            val nowMs = clock.nowEpochMillis()
            database.transaction {
                queries.updateInspectionSyncState(
                    syncState = SyncState.SYNCED.name,
                    serverConflictPayloadJson = null,
                    retryCount = 0L,
                    nextAttemptEpochMillis = 0L,
                    updatedAtEpochMillis = nowMs,
                    recordId = committedRecord.recordId
                )
                val structure = queries.selectStructureById(committedRecord.structureId).executeAsOneOrNull()
                if (structure != null) {
                    queries.updateStructure(
                        structureCode = structure.structureCode,
                        title = structure.title,
                        category = structure.category,
                        region = structure.region,
                        centerLatitude = structure.centerLatitude,
                        centerLongitude = structure.centerLongitude,
                        blueprintAssetUrl = structure.blueprintAssetUrl,
                        localBlueprintPath = structure.localBlueprintPath,
                        checklistSchemaJson = structure.checklistSchemaJson,
                        authoritativeVersion = committedRecord.version,
                        latestRecordHash = committedRecord.recordHash,
                        updatedAtEpochMillis = nowMs,
                        structureId = structure.structureId
                    )
                }
                queries.insertSyncAttemptLog(
                    recordId = committedRecord.recordId,
                    attemptedAtEpochMillis = nowMs,
                    httpStatusCode = HTTP_OK,
                    outcome = "SYNCED",
                    detail = "ledger committed version=${committedRecord.version} " +
                        "hash=${committedRecord.recordHash.take(SHORT_HASH_LEN)}"
                )
            }
        }

    suspend fun markConflictDetected(
        recordId: String,
        serverRecord: InspectionLedgerRecord
    ): StrataResult<Unit, StrataError> = dbOp("markConflictDetected") {
        val nowMs = clock.nowEpochMillis()
        database.transaction {
            queries.updateInspectionSyncState(
                syncState = SyncState.CONFLICT_DETECTED.name,
                serverConflictPayloadJson = json.encodeToString(serverRecord),
                retryCount = 0L,
                nextAttemptEpochMillis = 0L,
                updatedAtEpochMillis = nowMs,
                recordId = recordId
            )
            queries.insertSyncAttemptLog(
                recordId = recordId,
                attemptedAtEpochMillis = nowMs,
                httpStatusCode = HTTP_CONFLICT,
                outcome = "CONFLICT_409",
                detail = "version mismatch: server=${serverRecord.version} serverRecordId=${serverRecord.recordId}"
            )
        }
    }

    suspend fun scheduleRetry(
        recordId: String,
        nextRetryCount: Int,
        nextAttemptEpochMillis: Long,
        httpStatusCode: Int?,
        reason: String
    ): StrataResult<Unit, StrataError> = dbOp("scheduleRetry") {
        val nowMs = clock.nowEpochMillis()
        database.transaction {
            val existing = queries.selectInspectionById(recordId).executeAsOneOrNull() ?: return@transaction
            queries.updateInspectionSyncState(
                syncState = existing.syncState,
                serverConflictPayloadJson = existing.serverConflictPayloadJson,
                retryCount = nextRetryCount.toLong(),
                nextAttemptEpochMillis = nextAttemptEpochMillis,
                updatedAtEpochMillis = nowMs,
                recordId = recordId
            )
            queries.insertSyncAttemptLog(
                recordId = recordId,
                attemptedAtEpochMillis = nowMs,
                httpStatusCode = httpStatusCode?.toLong(),
                outcome = "RETRY_SCHEDULED",
                detail = "attempt=$nextRetryCount reason=$reason"
            )
        }
    }

    suspend fun resolveConflictWithMergedRecord(
        mergedRecord: InspectionLedgerRecord,
        serverVersion: Long,
        serverRecordHash: String
    ): StrataResult<InspectionLedgerRecord, StrataError> = dbOp("resolveConflictWithMergedRecord") {
        val nowMs = clock.nowEpochMillis()
        val bumpedVersion = serverVersion + 1L
        val recomputedHash = LedgerHasher.computeHash(
            recordId = mergedRecord.recordId,
            structureId = mergedRecord.structureId,
            inspectorId = mergedRecord.inspectorId,
            version = bumpedVersion,
            clientCapturedAtEpochMillis = mergedRecord.clientCapturedAtEpochMillis,
            latitude = mergedRecord.latitude,
            longitude = mergedRecord.longitude,
            severity = mergedRecord.severity,
            checklistAnswers = mergedRecord.checklistAnswers,
            pins = mergedRecord.pins,
            previousRecordHash = serverRecordHash
        )
        val resolved = mergedRecord.copy(
            version = bumpedVersion,
            previousRecordHash = serverRecordHash,
            recordHash = recomputedHash
        )
        database.transaction {
            queries.upsertInspectionRow(
                recordId = resolved.recordId,
                structureId = resolved.structureId,
                inspectorId = resolved.inspectorId,
                inspectorName = resolved.inspectorName,
                version = resolved.version,
                clientCapturedAtEpochMillis = resolved.clientCapturedAtEpochMillis,
                latitude = resolved.latitude,
                longitude = resolved.longitude,
                severity = resolved.severity.name,
                checklistAnswersJson = json.encodeToString(resolved.checklistAnswers),
                previousHash = resolved.previousRecordHash,
                recordHash = resolved.recordHash,
                syncState = SyncState.QUEUED_FOR_SYNC.name,
                serverConflictPayloadJson = null,
                retryCount = 0L,
                nextAttemptEpochMillis = 0L,
                updatedAtEpochMillis = nowMs
            )
            val existingLocalUriByPinId = queries
                .selectPinsByRecordId(resolved.recordId)
                .executeAsList()
                .associate { it.pinId to it.localPhotoUri }
            queries.deletePinsForRecord(resolved.recordId)
            for (pin in resolved.pins) {
                queries.insertPin(
                    pinId = pin.pinId,
                    recordId = resolved.recordId,
                    pinNumber = pin.pinNumber.toLong(),
                    normalizedX = pin.normalizedX.toDouble(),
                    normalizedY = pin.normalizedY.toDouble(),
                    crackWidthMm = pin.crackWidthMm,
                    tiltAngleDegrees = pin.tiltAngleDegrees,
                    peakVibrationHz = pin.peakVibrationHz,
                    localPhotoUri = existingLocalUriByPinId[pin.pinId],
                    photoSha256 = pin.photoSha256,
                    markupAnnotationsJson = json.encodeToString(pin.markupAnnotations),
                    notes = pin.notes
                )
            }
            queries.insertSyncAttemptLog(
                recordId = resolved.recordId,
                attemptedAtEpochMillis = nowMs,
                httpStatusCode = null,
                outcome = "CONFLICT_MERGED",
                detail = "merged at version=$bumpedVersion hash=${recomputedHash.take(SHORT_HASH_LEN)}"
            )
        }
        resolved
    }

    suspend fun getInspectionById(recordId: String): StrataResult<LocalInspection?, StrataError> =
        dbOp("getInspectionById") {
            queries.selectInspectionById(recordId).executeAsOneOrNull()?.toLocalInspection(queries, json)
        }

    suspend fun resetRetryTimers(): StrataResult<Unit, StrataError> = dbOp("resetRetryTimers") {
        val nowMs = clock.nowEpochMillis()
        database.transaction {
            val allOutbox = queries.selectAllOutboxRecords().executeAsList()
            for (row in allOutbox) {
                val isPending = row.syncState == SyncState.QUEUED_FOR_SYNC.name ||
                    row.syncState == SyncState.UPLOADING_MEDIA.name
                if (isPending) {
                    queries.updateInspectionSyncState(
                        syncState = row.syncState,
                        serverConflictPayloadJson = row.serverConflictPayloadJson,
                        retryCount = 0L,
                        nextAttemptEpochMillis = 0L,
                        updatedAtEpochMillis = nowMs,
                        recordId = row.recordId
                    )
                }
            }
        }
    }

    companion object {
        private const val HTTP_OK = 200L
        private const val HTTP_CONFLICT = 409L
        private const val SHORT_HASH_LEN = 12
    }
}
