package io.vanguard.strata.client.sync

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.core.Input
import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.database.StrataDriverFactory
import io.vanguard.strata.client.model.DraftInspectionPayload
import io.vanguard.strata.client.model.DraftPinInput
import io.vanguard.strata.client.model.MediaUploadStatus
import io.vanguard.strata.client.network.InMemoryCredentialStore
import io.vanguard.strata.client.network.KtorStrataRemoteApi
import io.vanguard.strata.client.network.LocalFileStreamer
import io.vanguard.strata.contracts.ApiRoutes
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.ConflictResponse
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.MediaUploadReceipt
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.SyncState
import io.vanguard.strata.contracts.UserProfile
import io.vanguard.strata.contracts.UserRole
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.io.write
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class SyncEngineTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun testTokens() = AuthTokens(
        accessToken = "valid-access",
        refreshToken = "valid-refresh",
        accessTokenExpiresAtEpochMillis = 9_999_999_999_000L,
        user = UserProfile("insp-1", "inspector@vanguard-strata.io", "Eng. Tariq Rahman", UserRole.INSPECTOR)
    )

    private fun testStructure() = StructureSummary(
        structureId = "struct-tn09",
        structureCode = "TN-09",
        title = "Karnaphuli Bored Tunnel — Liner Ring #412",
        category = StructureCategory.TUNNEL,
        region = "ESTUARY-WEST",
        centerLatitude = 22.238900,
        centerLongitude = 91.812400,
        blueprintAssetUrl = "blueprint://tn-09",
        checklistSchema = listOf(
            ChecklistFieldSchema.SliderField("seep", "Seepage", true, 0f, 50f, 0.5f, "L/min")
        ),
        authoritativeVersion = 0L,
        latestRecordHash = LedgerHasher.GENESIS_HASH,
        updatedAtEpochMillis = 1_764_316_000_000L
    )

    @Test
    fun `mid-upload tunnel blackout skips already uploaded photos on resume`() = runTest {
        var nowMs = 1_764_316_800_000L
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, StrataClock { nowMs }, json, fileSizeProvider = { 512L })
        repo.upsertStructures(listOf(testStructure()))

        val photo1Bytes = "PHOTO_1_RING_412".encodeToByteArray()
        val photo2Bytes = "PHOTO_2_RING_412".encodeToByteArray()
        val sha1 = LedgerHasher.computeBytesSha256(photo1Bytes)
        val sha2 = LedgerHasher.computeBytesSha256(photo2Bytes)

        val draft = DraftInspectionPayload(
            recordId = "rec-tn09-1",
            structureId = "struct-tn09",
            inspectorId = "insp-1",
            inspectorName = "Eng. Tariq Rahman",
            version = 1L,
            clientCapturedAtEpochMillis = nowMs,
            latitude = 22.238900,
            longitude = 91.812400,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("seep", 4.2)),
            pins = listOf(
                DraftPinInput("pin-a", 1, 0.2f, 0.3f, 0.35, 0.5, 11.2, "/tmp/p1.jpg", sha1, notes = "Seepage A"),
                DraftPinInput("pin-b", 2, 0.7f, 0.6f, 0.80, 1.1, 18.4, "/tmp/p2.jpg", sha2, notes = "Seepage B")
            )
        )
        repo.sealAndQueueInspection(draft)

        var mediaUploadAttempts = 0
        var failSecondMedia = true
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                ApiRoutes.MEDIA_UPLOAD -> {
                    mediaUploadAttempts++
                    val headerSha = request.headers[ApiRoutes.HEADER_CONTENT_SHA256].orEmpty()
                    if (headerSha == sha2 && failSecondMedia) {
                        respond("gateway timeout", HttpStatusCode.ServiceUnavailable)
                    } else {
                        val receipt = MediaUploadReceipt(
                            mediaId = headerSha,
                            photoSha256 = headerSha,
                            byteSize = 512L,
                            storageUrl = "/api/v1/media/$headerSha.jpg",
                            uploadedAtEpochMillis = nowMs
                        )
                        respond(
                            json.encodeToString(receipt),
                            HttpStatusCode.Created,
                            headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                        )
                    }
                }
                ApiRoutes.LEDGER_SYNC -> {
                    val bodyText = (request.body as io.ktor.http.content.TextContent).text
                    val record = json.decodeFromString<InspectionLedgerRecord>(bodyText)
                    respond(
                        json.encodeToString(record.copy(serverReceivedAtEpochMillis = nowMs)),
                        HttpStatusCode.OK,
                        headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }

        val streamer = object : LocalFileStreamer {
            override fun openInput(path: String): Input {
                val bytes = if (path.contains("p1")) photo1Bytes else photo2Bytes
                return kotlinx.io.Buffer().apply { write(bytes) }
            }
            override fun fileSize(path: String): Long = 16L
        }
        val api = KtorStrataRemoteApi("http://localhost:8080", InMemoryCredentialStore(testTokens()), streamer, json) { engine }
        val syncEngine = SyncEngine(repo, api, StrataClock { nowMs }, BackoffCalculator(Random(42)))

        val firstPass = assertIs<StrataResult.Success<SyncFlushSummary>>(syncEngine.flushOutbox()).data
        assertEquals(0, firstPass.syncedCount)
        assertEquals(1, firstPass.deferredRetryCount)
        assertEquals(2, mediaUploadAttempts)

        val remainingMedia = (repo.getPendingMediaForRecord("rec-tn09-1") as StrataResult.Success).data
        assertEquals(1, remainingMedia.size)
        assertEquals("pin-b", remainingMedia.first().pinId)
        assertEquals(MediaUploadStatus.FAILED, remainingMedia.first().status)

        failSecondMedia = false
        nowMs += 10_000L
        val resumedPass = assertIs<StrataResult.Success<SyncFlushSummary>>(syncEngine.onConnectivityRestored()).data
        assertEquals(1, resumedPass.syncedCount)
        assertEquals(3, mediaUploadAttempts)

        val finalState = (repo.getInspectionById("rec-tn09-1") as StrataResult.Success).data
        assertEquals(SyncState.SYNCED, finalState?.syncState)
    }

    @Test
    fun `http 409 conflict persists authoritative snapshot and merge syncs bumped version`() = runTest {
        val nowMs = 1_764_316_800_000L
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, StrataClock { nowMs }, json)
        repo.upsertStructures(listOf(testStructure()))

        val draft = DraftInspectionPayload(
            recordId = "rec-conflict-1",
            structureId = "struct-tn09",
            inspectorId = "insp-1",
            inspectorName = "Eng. Tariq Rahman",
            version = 1L,
            clientCapturedAtEpochMillis = nowMs,
            latitude = 22.238900,
            longitude = 91.812400,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("seep", 3.0)),
            pins = emptyList()
        )
        val localRecord = (repo.sealAndQueueInspection(draft) as StrataResult.Success).data

        val serverHash = LedgerHasher.computeHash(
            recordId = "rec-server-2",
            structureId = "struct-tn09",
            inspectorId = "insp-2",
            version = 2L,
            clientCapturedAtEpochMillis = nowMs + 100L,
            latitude = 22.238900,
            longitude = 91.812400,
            severity = SeverityLevel.CRITICAL_HAZARD,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("seep", 18.0)),
            pins = emptyList(),
            previousRecordHash = LedgerHasher.GENESIS_HASH
        )
        val serverRecord = localRecord.copy(
            recordId = "rec-server-2",
            version = 2L,
            severity = SeverityLevel.CRITICAL_HAZARD,
            recordHash = serverHash
        )

        val engine = MockEngine { request ->
            val bodyText = (request.body as io.ktor.http.content.TextContent).text
            val incoming = json.decodeFromString<InspectionLedgerRecord>(bodyText)
            if (incoming.version <= 2L) {
                respond(
                    json.encodeToString(ConflictResponse("version conflict", serverRecord)),
                    HttpStatusCode.Conflict,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
            } else {
                respond(
                    json.encodeToString(incoming.copy(serverReceivedAtEpochMillis = nowMs + 500L)),
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                )
            }
        }
        val streamer = object : LocalFileStreamer {
            override fun openInput(path: String): Input = kotlinx.io.Buffer()
            override fun fileSize(path: String): Long = 0L
        }
        val api = KtorStrataRemoteApi("http://localhost:8080", InMemoryCredentialStore(testTokens()), streamer, json) { engine }
        val syncEngine = SyncEngine(repo, api, StrataClock { nowMs })

        val conflictPass = (syncEngine.flushOutbox() as StrataResult.Success).data
        assertEquals(1, conflictPass.conflictCount)

        val storedConflict = (repo.getInspectionById("rec-conflict-1") as StrataResult.Success).data
        assertEquals(SyncState.CONFLICT_DETECTED, storedConflict?.syncState)
        assertEquals(2L, storedConflict?.serverConflictSnapshot?.version)

        val mergedPass = assertIs<StrataResult.Success<SyncFlushSummary>>(
            syncEngine.resolveConflictAndSync(
                mergedRecord = localRecord.copy(severity = SeverityLevel.CRITICAL_HAZARD),
                serverVersion = 2L,
                serverRecordHash = serverHash
            )
        ).data
        assertEquals(1, mergedPass.syncedCount)

        val finalSynced = (repo.getInspectionById("rec-conflict-1") as StrataResult.Success).data
        assertEquals(SyncState.SYNCED, finalSynced?.syncState)
        assertEquals(3L, finalSynced?.record?.version)
    }

    @Test
    fun `mutex prevents duplicate ledger posts under concurrent flush triggers`() = runTest {
        val nowMs = 1_764_316_800_000L
        val driver = StrataDriverFactory().createDriver()
        val repo = LocalLedgerRepository(driver, StrataClock { nowMs }, json)
        repo.upsertStructures(listOf(testStructure()))

        val draft = DraftInspectionPayload(
            recordId = "rec-mutex-1",
            structureId = "struct-tn09",
            inspectorId = "insp-1",
            inspectorName = "Eng. Tariq Rahman",
            version = 1L,
            clientCapturedAtEpochMillis = nowMs,
            latitude = 22.238900,
            longitude = 91.812400,
            severity = SeverityLevel.LOW,
            checklistAnswers = listOf(ChecklistAnswer.NumericAnswer("seep", 1.0)),
            pins = emptyList()
        )
        repo.sealAndQueueInspection(draft)

        var syncCalls = 0
        val engine = MockEngine { request ->
            syncCalls++
            val incoming = json.decodeFromString<InspectionLedgerRecord>(
                (request.body as io.ktor.http.content.TextContent).text
            )
            respond(
                json.encodeToString(incoming.copy(serverReceivedAtEpochMillis = nowMs + 10L)),
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
            )
        }
        val streamer = object : LocalFileStreamer {
            override fun openInput(path: String): Input = kotlinx.io.Buffer()
            override fun fileSize(path: String): Long = 0L
        }
        val api = KtorStrataRemoteApi("http://localhost:8080", InMemoryCredentialStore(testTokens()), streamer, json) { engine }
        val syncEngine = SyncEngine(repo, api, StrataClock { nowMs })

        listOf(
            async { syncEngine.flushOutbox() },
            async { syncEngine.flushOutbox() },
            async { syncEngine.flushOutbox() }
        ).awaitAll()

        assertEquals(1, syncCalls)
    }
}
