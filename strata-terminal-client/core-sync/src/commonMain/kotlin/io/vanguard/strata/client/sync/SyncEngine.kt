package io.vanguard.strata.client.sync

import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.model.LocalInspection
import io.vanguard.strata.client.model.MediaUploadJob
import io.vanguard.strata.client.model.SyncBannerStatus
import io.vanguard.strata.client.network.StrataRemoteApi
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.SyncState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

data class SyncFlushSummary(
    val syncedCount: Int,
    val conflictCount: Int,
    val deferredRetryCount: Int
)

/**
 * Mutex-serialized offline outbox processor coordinating resumable photo uploads,
 * exponential backoff scheduling, and non-destructive HTTP 409 conflict persistence.
 */
class SyncEngine(
    private val repository: LocalLedgerRepository,
    private val remoteApi: StrataRemoteApi,
    private val clock: StrataClock,
    private val backoffCalculator: BackoffCalculator = BackoffCalculator()
) {
    private val syncMutex = Mutex()
    private val _bannerStatus = MutableStateFlow<SyncBannerStatus>(SyncBannerStatus.OnlineVerified)
    val bannerStatus: StateFlow<SyncBannerStatus> = _bannerStatus.asStateFlow()

    suspend fun refreshStructuresFromRemote(region: String? = null): StrataResult<Int, StrataError> {
        return when (val fetched = remoteApi.fetchStructures(region = region)) {
            is StrataResult.Success -> {
                repository.upsertStructures(fetched.data)
                StrataResult.Success(fetched.data.size)
            }
            is StrataResult.Failure -> fetched
        }
    }

    suspend fun onConnectivityRestored(): StrataResult<SyncFlushSummary, StrataError> {
        repository.resetRetryTimers()
        return flushOutbox()
    }

    suspend fun resolveConflictAndSync(
        mergedRecord: InspectionLedgerRecord,
        serverVersion: Long,
        serverRecordHash: String
    ): StrataResult<SyncFlushSummary, StrataError> {
        val mergedResult = repository.resolveConflictWithMergedRecord(
            mergedRecord = mergedRecord,
            serverVersion = serverVersion,
            serverRecordHash = serverRecordHash
        )
        return when (mergedResult) {
            is StrataResult.Success -> flushOutbox()
            is StrataResult.Failure -> mergedResult
        }
    }

    suspend fun flushOutbox(): StrataResult<SyncFlushSummary, StrataError> = syncMutex.withLock {
        val nowMs = clock.nowEpochMillis()
        val ready = when (val result = repository.getReadyOutboxRecords(nowMs)) {
            is StrataResult.Success -> result.data
            is StrataResult.Failure -> return@withLock result
        }

        if (ready.isEmpty()) {
            updateIdleBannerStatus()
            return@withLock StrataResult.Success(SyncFlushSummary(0, 0, 0))
        }

        var synced = 0
        var conflicts = 0
        var deferred = 0

        val totalMediaBytes = ready.sumOf { item ->
            item.localPins.count { !it.localPhotoPath.isNullOrBlank() } * ESTIMATED_BYTES_PLACEHOLDER
        }
        _bannerStatus.value = SyncBannerStatus.SyncingDelta(ready.size, 0L, totalMediaBytes)

        for (inspection in ready) {
            val outcome = processSingleOutboxItem(inspection)
            when (outcome) {
                ItemOutcome.SYNCED -> synced++
                ItemOutcome.CONFLICT -> conflicts++
                ItemOutcome.DEFERRED -> deferred++
            }
        }

        updateIdleBannerStatus()
        StrataResult.Success(SyncFlushSummary(synced, conflicts, deferred))
    }

    private suspend fun processSingleOutboxItem(inspection: LocalInspection): ItemOutcome {
        val recordId = inspection.record.recordId
        val mediaResult = repository.getPendingMediaForRecord(recordId)
        val pendingMedia = (mediaResult as? StrataResult.Success)?.data ?: emptyList()

        if (pendingMedia.isNotEmpty()) {
            val mediaFailure = uploadPendingMediaBatch(pendingMedia)
            if (mediaFailure != null) {
                scheduleBackoffRetry(inspection, mediaFailure)
                return ItemOutcome.DEFERRED
            }
            repository.markReadyForLedgerSync(recordId)
        }

        return when (val syncResult = remoteApi.syncLedgerRecord(inspection.record)) {
            is StrataResult.Success -> {
                repository.markSyncSuccess(syncResult.data)
                ItemOutcome.SYNCED
            }
            is StrataResult.Failure -> handleSyncFailure(inspection, syncResult.error)
        }
    }

    private suspend fun uploadPendingMediaBatch(jobs: List<MediaUploadJob>): StrataError? {
        for (job in jobs) {
            when (val uploadResult = remoteApi.uploadMediaFile(job.localFilePath, job.photoSha256)) {
                is StrataResult.Success -> repository.markMediaUploaded(job.mediaId, uploadResult.data.storageUrl)
                is StrataResult.Failure -> {
                    repository.markMediaFailed(job.mediaId)
                    return uploadResult.error
                }
            }
        }
        return null
    }

    private suspend fun handleSyncFailure(
        inspection: LocalInspection,
        error: StrataError
    ): ItemOutcome = when (error) {
        is StrataError.Conflict -> {
            repository.markConflictDetected(inspection.record.recordId, error.serverRecord)
            ItemOutcome.CONFLICT
        }
        is StrataError.NetworkUnavailable,
        is StrataError.ServerFailure -> {
            scheduleBackoffRetry(inspection, error)
            ItemOutcome.DEFERRED
        }
        else -> {
            scheduleBackoffRetry(inspection, error)
            ItemOutcome.DEFERRED
        }
    }

    private suspend fun scheduleBackoffRetry(inspection: LocalInspection, error: StrataError) {
        val nextRetryCount = inspection.retryCount + 1
        val delayMs = backoffCalculator.nextDelayMillis(inspection.retryCount)
        val nextAttemptMs = clock.nowEpochMillis() + delayMs
        val statusCode = (error as? StrataError.ServerFailure)?.statusCode
        repository.scheduleRetry(
            recordId = inspection.record.recordId,
            nextRetryCount = nextRetryCount,
            nextAttemptEpochMillis = nextAttemptMs,
            httpStatusCode = statusCode,
            reason = error.message
        )
    }

    private suspend fun updateIdleBannerStatus() {
        val remaining = (repository.getReadyOutboxRecords(Long.MAX_VALUE) as? StrataResult.Success)?.data
            ?: emptyList()
        val queuedCount = remaining.count {
            it.syncState == SyncState.QUEUED_FOR_SYNC || it.syncState == SyncState.UPLOADING_MEDIA
        }
        _bannerStatus.value = if (queuedCount > 0) {
            SyncBannerStatus.OfflineQueued(queuedCount)
        } else {
            SyncBannerStatus.OnlineVerified
        }
    }

    private enum class ItemOutcome {
        SYNCED,
        CONFLICT,
        DEFERRED
    }

    companion object {
        private const val ESTIMATED_BYTES_PLACEHOLDER = 1_024L
    }
}
