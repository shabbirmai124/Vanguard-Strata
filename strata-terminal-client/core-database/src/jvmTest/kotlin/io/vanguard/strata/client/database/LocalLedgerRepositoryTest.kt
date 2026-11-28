package io.vanguard.strata.client.database

import app.cash.turbine.test
import io.vanguard.strata.client.model.DraftInspectionPayload
import io.vanguard.strata.client.model.DraftPinInput
import io.vanguard.strata.client.model.MediaUploadStatus
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.SyncState
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class LocalLedgerRepositoryTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun createTestRepo(nowMs: () -> Long = { 1_764_316_800_000L }): Pair<StrataDriverFactory, LocalLedgerRepository> {
        val factory = StrataDriverFactory()
        val driver = factory.createDriver()
        val report = factory.verifyIntegrity(driver)
        assertTrue(report.integrityOk)
        assertTrue(report.foreignKeysValid)
        val repo = LocalLedgerRepository(
            driver = driver,
            clock = StrataClock(nowMs),
            json = json,
            fileSizeProvider = { 4_096L }
        )
        return factory to repo
    }

    private fun sampleStructure() = StructureSummary(
        structureId = "struct-br204",
        structureCode = "BR-204",
        title = "Padma Approach Viaduct — Pier Cap P14",
        category = StructureCategory.VIADUCT,
        region = "SOUTH-CORRIDOR",
        centerLatitude = 23.467500,
        centerLongitude = 90.261800,
        blueprintAssetUrl = "blueprint://br-204",
        checklistSchema = listOf(
            ChecklistFieldSchema.SliderField("spall", "Spalling Depth", true, 0f, 100f, 0.5f, "mm")
        ),
        authoritativeVersion = 0L,
        latestRecordHash = LedgerHasher.GENESIS_HASH,
        updatedAtEpochMillis = 1_764_316_000_000L
    )

    @Test
    fun `draft autosave and sequential seal link cryptographic hash chain and enqueue media`() = runTest {
        var now = 1_764_316_800_000L
        val (_, repo) = createTestRepo { now }
        repo.upsertStructures(listOf(sampleStructure()))

        val photoHash = "d".repeat(LedgerHasher.SHA256_HEX_LENGTH)
        val draft1 = DraftInspectionPayload(
            recordId = "rec-1",
            structureId = "struct-br204",
            inspectorId = "insp-1",
            inspectorName = "Eng. Tariq Rahman",
            version = 1L,
            clientCapturedAtEpochMillis = now,
            latitude = 23.467500,
            longitude = 90.261800,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("spall", 12.5)),
            pins = listOf(
                DraftPinInput(
                    pinId = "pin-1",
                    pinNumber = 1,
                    normalizedX = 0.25f,
                    normalizedY = 0.55f,
                    crackWidthMm = 0.35,
                    tiltAngleDegrees = 0.75,
                    peakVibrationHz = 19.4,
                    localPhotoPath = "/data/local/crack1.jpg",
                    photoSha256 = photoHash,
                    notes = "Flexural hairline cracking (0.35 mm) — efflorescence on soffit"
                )
            )
        )

        assertIs<StrataResult.Success<Unit>>(repo.saveDraftInspection(draft1))
        val loadedDraft = assertIs<StrataResult.Success<*>>(repo.loadLatestDraft("struct-br204")).data
        assertNotNull(loadedDraft)

        val seal1 = assertIs<StrataResult.Success<io.vanguard.strata.contracts.InspectionLedgerRecord>>(
            repo.sealAndQueueInspection(draft1)
        ).data
        assertEquals(LedgerHasher.GENESIS_HASH, seal1.previousRecordHash)
        assertTrue(LedgerHasher.verifyIntegrity(seal1))

        val pendingMedia = assertIs<StrataResult.Success<List<io.vanguard.strata.client.model.MediaUploadJob>>>(
            repo.getPendingMediaForRecord("rec-1")
        ).data
        assertEquals(1, pendingMedia.size)
        assertEquals(MediaUploadStatus.PENDING, pendingMedia.first().status)

        now += 5_000L
        val draft2 = draft1.copy(
            recordId = "rec-2",
            version = 2L,
            clientCapturedAtEpochMillis = now,
            pins = emptyList()
        )
        val seal2 = assertIs<StrataResult.Success<io.vanguard.strata.contracts.InspectionLedgerRecord>>(
            repo.sealAndQueueInspection(draft2)
        ).data
        assertEquals(seal1.recordHash, seal2.previousRecordHash)
        assertTrue(LedgerHasher.verifyChain("struct-br204", listOf(seal1, seal2)).allValid)
    }

    @Test
    fun `outbox flow emits reactive conflict and three-way merge recomputes hash`() = runTest {
        val (_, repo) = createTestRepo()
        repo.upsertStructures(listOf(sampleStructure()))

        val payload = DraftInspectionPayload(
            recordId = "rec-local",
            structureId = "struct-br204",
            inspectorId = "insp-1",
            inspectorName = "Eng. Tariq Rahman",
            version = 1L,
            clientCapturedAtEpochMillis = 1_764_316_800_000L,
            latitude = 23.467500,
            longitude = 90.261800,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("spall", 10.0)),
            pins = emptyList()
        )
        val localRecord = assertIs<StrataResult.Success<io.vanguard.strata.contracts.InspectionLedgerRecord>>(
            repo.sealAndQueueInspection(payload)
        ).data

        repo.observeOutboxRecords().test {
            val initial = awaitItem()
            assertEquals(1, initial.size)
            assertEquals(SyncState.QUEUED_FOR_SYNC, initial.first().syncState)

            val serverHash = LedgerHasher.computeHash(
                recordId = "rec-server",
                structureId = "struct-br204",
                inspectorId = "insp-2",
                version = 3L,
                clientCapturedAtEpochMillis = 1_764_316_810_000L,
                latitude = 23.467500,
                longitude = 90.261800,
                severity = SeverityLevel.CRITICAL_HAZARD,
                checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("spall", 24.0)),
                pins = emptyList(),
                previousRecordHash = LedgerHasher.GENESIS_HASH
            )
            val serverSnapshot = localRecord.copy(
                recordId = "rec-server",
                inspectorId = "insp-2",
                version = 3L,
                severity = SeverityLevel.CRITICAL_HAZARD,
                recordHash = serverHash
            )

            repo.markConflictDetected("rec-local", serverSnapshot)
            val conflicted = awaitItem()
            assertEquals(SyncState.CONFLICT_DETECTED, conflicted.first().syncState)
            assertEquals(3L, conflicted.first().serverConflictSnapshot?.version)

            val merged = assertIs<StrataResult.Success<io.vanguard.strata.contracts.InspectionLedgerRecord>>(
                repo.resolveConflictWithMergedRecord(localRecord, serverVersion = 3L, serverRecordHash = serverHash)
            ).data
            assertEquals(4L, merged.version)
            assertEquals(serverHash, merged.previousRecordHash)
            assertTrue(LedgerHasher.verifyIntegrity(merged))

            val reQueued = awaitItem()
            assertEquals(SyncState.QUEUED_FOR_SYNC, reQueued.first().syncState)
            cancelAndIgnoreRemainingEvents()
        }
    }
}
