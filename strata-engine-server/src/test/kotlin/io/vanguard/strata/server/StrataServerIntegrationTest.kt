package io.vanguard.strata.server

import io.ktor.client.call.body
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.testing.testApplication
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.vanguard.strata.contracts.ApiErrorResponse
import io.vanguard.strata.contracts.ApiRoutes
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.ConflictResponse
import io.vanguard.strata.contracts.CreateStructureRequest
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.DemoSessionRequest
import io.vanguard.strata.contracts.HealthStatusResponse
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.LoginRequest
import io.vanguard.strata.contracts.MediaUploadReceipt
import io.vanguard.strata.contracts.RefreshTokenRequest
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.TelemetryEnvelope
import io.vanguard.strata.contracts.UserRole
import io.vanguard.strata.server.config.ServerConfig
import io.vanguard.strata.server.db.DataSeeder
import io.vanguard.strata.server.security.AuthService
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID

class StrataServerIntegrationTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @TempDir
    lateinit var tempDir: Path

    private fun testConfig(dbName: String = "test_${UUID.randomUUID()}"): ServerConfig = ServerConfig(
        port = 8080,
        jdbcUrl = "jdbc:h2:mem:$dbName;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
        dbUser = "sa",
        dbPassword = "",
        dbDriver = "org.h2.Driver",
        jwtSecret = "integration-test-hmac-secret-256-bits-long",
        jwtIssuer = "io.vanguard.strata.test",
        jwtAudience = "io.vanguard.strata.test.terminals",
        mediaStorageDir = tempDir.resolve("media-$dbName").toString()
    )

    @Test
    fun `health checks report live and ready after pure-kotlin migrations`() = testApplication {
        val clock = StrataClock { 1_764_316_800_000L }
        application { configureStrataServer(testConfig(), clock) }
        val client = createClient { install(ContentNegotiation) { json(json) } }

        val live = client.get(ApiRoutes.HEALTH_LIVE)
        assertEquals(HttpStatusCode.OK, live.status)

        val ready = client.get(ApiRoutes.HEALTH_READY)
        assertEquals(HttpStatusCode.OK, ready.status)
        val body = ready.body<HealthStatusResponse>()
        assertTrue(body.databaseConnected)
        assertEquals(2, body.appliedMigrations)
    }

    @Test
    fun `rbac blocks inspector from creating structures while allowing supervisor`() = testApplication {
        val clock = StrataClock { 1_764_316_800_000L }
        application { configureStrataServer(testConfig(), clock) }
        val client = createClient { install(ContentNegotiation) { json(json) } }

        val inspectorAuth = client.post(ApiRoutes.AUTH_LOGIN) {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(AuthService.DEMO_INSPECTOR_EMAIL, AuthService.DEMO_DEFAULT_PASSWORD))
        }.body<AuthTokens>()

        val supervisorAuth = client.post(ApiRoutes.AUTH_LOGIN) {
            contentType(ContentType.Application.Json)
            setBody(LoginRequest(AuthService.DEMO_SUPERVISOR_EMAIL, DataSeeder.SUPERVISOR_DEMO_PASSWORD))
        }.body<AuthTokens>()

        val createRequest = CreateStructureRequest(
            structureCode = "DM-03",
            title = "Kaptai Spillway Buttress Wall B3",
            category = StructureCategory.DAM,
            region = "CHITTAGONG-HILL",
            centerLatitude = 22.495600,
            centerLongitude = 92.226100,
            blueprintAssetUrl = "blueprint://dm-03-buttress-b3",
            checklistSchema = listOf(
                ChecklistFieldSchema.TextNoteField("notes", "Observation", required = false)
            )
        )

        val forbidden = client.post(ApiRoutes.STRUCTURES) {
            header(HttpHeaders.Authorization, "Bearer ${inspectorAuth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(createRequest)
        }
        assertEquals(HttpStatusCode.Forbidden, forbidden.status)

        val created = client.post(ApiRoutes.STRUCTURES) {
            header(HttpHeaders.Authorization, "Bearer ${supervisorAuth.accessToken}")
            contentType(ContentType.Application.Json)
            setBody(createRequest)
        }
        assertEquals(HttpStatusCode.Created, created.status)
        val structure = created.body<StructureSummary>()
        assertEquals("DM-03", structure.structureCode)
    }

    @Test
    fun `refresh token replay triggers token family theft revocation`() = testApplication {
        var nowMs = 1_764_316_800_000L
        application { configureStrataServer(testConfig(), StrataClock { nowMs }) }
        val client = createClient { install(ContentNegotiation) { json(json) } }

        val initial = client.post(ApiRoutes.AUTH_DEMO_SESSION) {
            contentType(ContentType.Application.Json)
            setBody(DemoSessionRequest(UserRole.INSPECTOR))
        }.body<AuthTokens>()

        nowMs += 60_000L
        val rotated = client.post(ApiRoutes.AUTH_REFRESH) {
            contentType(ContentType.Application.Json)
            setBody(RefreshTokenRequest(initial.refreshToken))
        }
        assertEquals(HttpStatusCode.OK, rotated.status)
        val rotatedTokens = rotated.body<AuthTokens>()

        val replayAttempt = client.post(ApiRoutes.AUTH_REFRESH) {
            contentType(ContentType.Application.Json)
            setBody(RefreshTokenRequest(initial.refreshToken))
        }
        assertEquals(HttpStatusCode.Unauthorized, replayAttempt.status)
        val errorBody = replayAttempt.body<ApiErrorResponse>()
        assertEquals("TOKEN_FAMILY_REVOKED", errorBody.code)

        val victimAfterTheft = client.post(ApiRoutes.AUTH_REFRESH) {
            contentType(ContentType.Application.Json)
            setBody(RefreshTokenRequest(rotatedTokens.refreshToken))
        }
        assertEquals(HttpStatusCode.Unauthorized, victimAfterTheft.status)
    }

    @Test
    fun `media upload enforces checksum and ledger sync rejects 422 tamper, returns 409 conflict, and broadcasts ws`() =
        testApplication {
            var nowMs = 1_764_316_800_000L
            application { configureStrataServer(testConfig(), StrataClock { nowMs }) }
            val client = createClient {
                install(ContentNegotiation) { json(json) }
                install(WebSockets)
            }

            val inspector = client.post(ApiRoutes.AUTH_LOGIN) {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest(AuthService.DEMO_INSPECTOR_EMAIL, AuthService.DEMO_DEFAULT_PASSWORD))
            }.body<AuthTokens>()

            val supervisor = client.post(ApiRoutes.AUTH_LOGIN) {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest(AuthService.DEMO_SUPERVISOR_EMAIL, DataSeeder.SUPERVISOR_DEMO_PASSWORD))
            }.body<AuthTokens>()

            val structures = client.get(ApiRoutes.STRUCTURES) {
                header(HttpHeaders.Authorization, "Bearer ${inspector.accessToken}")
            }.body<List<StructureSummary>>()
            val bridge = structures.first { it.structureCode == "BR-204" }

            val photoBytes = "RAW_JPEG_PAYLOAD_BR204_PIER_P14".encodeToByteArray()
            val photoSha = LedgerHasher.computeBytesSha256(photoBytes)
            val wrongSha = "f".repeat(LedgerHasher.SHA256_HEX_LENGTH)

            val badUpload = client.submitFormWithBinaryData(
                url = ApiRoutes.MEDIA_UPLOAD,
                formData = formData {
                    append(
                        "file",
                        photoBytes,
                        Headers.build { append(HttpHeaders.ContentDisposition, "filename=\"crack.jpg\"") }
                    )
                }
            ) {
                header(HttpHeaders.Authorization, "Bearer ${inspector.accessToken}")
                header(ApiRoutes.HEADER_CONTENT_SHA256, wrongSha)
            }
            assertEquals(HttpStatusCode.UnprocessableEntity, badUpload.status)

            val goodUpload = client.submitFormWithBinaryData(
                url = ApiRoutes.MEDIA_UPLOAD,
                formData = formData {
                    append(
                        "file",
                        photoBytes,
                        Headers.build { append(HttpHeaders.ContentDisposition, "filename=\"crack.jpg\"") }
                    )
                }
            ) {
                header(HttpHeaders.Authorization, "Bearer ${inspector.accessToken}")
                header(ApiRoutes.HEADER_CONTENT_SHA256, photoSha)
            }
            assertEquals(HttpStatusCode.Created, goodUpload.status)
            assertEquals(photoSha, goodUpload.body<MediaUploadReceipt>().photoSha256)

            val answers = listOf(
                ChecklistAnswer.NumericAnswer("spalling_depth_mm", 18.5),
                ChecklistAnswer.OptionAnswer("corrosion_grade", "CS3-Poor"),
                ChecklistAnswer.BooleanAnswer("evacuation_hazard", flagged = true, conditionalComment = "Pier cap shear crack > 2mm"),
                ChecklistAnswer.TextAnswer("field_observations", "Flexural hairline cracking (0.35 mm) — efflorescence on soffit")
            )
            val pin = DefectPin(
                pinId = "pin-p14-01",
                pinNumber = 1,
                normalizedX = 0.4125f,
                normalizedY = 0.6250f,
                crackWidthMm = 2.15,
                tiltAngleDegrees = 1.42,
                peakVibrationHz = 38.60,
                photoSha256 = photoSha,
                notes = "Flexural hairline cracking (0.35 mm) — efflorescence observed on soffit"
            )

            nowMs += 1_000L
            val validHash = LedgerHasher.computeHash(
                recordId = "rec-br204-v1",
                structureId = bridge.structureId,
                inspectorId = inspector.user.userId,
                version = 1L,
                clientCapturedAtEpochMillis = nowMs,
                latitude = 23.467500,
                longitude = 90.261800,
                severity = SeverityLevel.CRITICAL_HAZARD,
                checklistAnswers = answers,
                pins = listOf(pin),
                previousRecordHash = LedgerHasher.GENESIS_HASH
            )
            val validRecord = InspectionLedgerRecord(
                recordId = "rec-br204-v1",
                structureId = bridge.structureId,
                inspectorId = inspector.user.userId,
                inspectorName = inspector.user.fullName,
                version = 1L,
                clientCapturedAtEpochMillis = nowMs,
                latitude = 23.467500,
                longitude = 90.261800,
                severity = SeverityLevel.CRITICAL_HAZARD,
                checklistAnswers = answers,
                pins = listOf(pin),
                previousRecordHash = LedgerHasher.GENESIS_HASH,
                recordHash = validHash
            )

            val tampered = validRecord.copy(latitude = 23.467501)
            val tamperedResp = client.post(ApiRoutes.LEDGER_SYNC) {
                header(HttpHeaders.Authorization, "Bearer ${inspector.accessToken}")
                contentType(ContentType.Application.Json)
                setBody(tampered)
            }
            assertEquals(HttpStatusCode.UnprocessableEntity, tamperedResp.status)

            val envelopes = coroutineScope {
                val wsConnected = CompletableDeferred<Unit>()
                val wsReceived = CompletableDeferred<List<TelemetryEnvelope>>()
                val wsJob = launch {
                    client.webSocket("${ApiRoutes.COMMAND_STREAM_WS}?token=${supervisor.accessToken}") {
                        wsConnected.complete(Unit)
                        val first = json.decodeFromString<TelemetryEnvelope>((incoming.receive() as Frame.Text).readText())
                        val second = json.decodeFromString<TelemetryEnvelope>((incoming.receive() as Frame.Text).readText())
                        wsReceived.complete(listOf(first, second))
                    }
                }
                wsConnected.await()

                val syncOk = client.post(ApiRoutes.LEDGER_SYNC) {
                    header(HttpHeaders.Authorization, "Bearer ${inspector.accessToken}")
                    contentType(ContentType.Application.Json)
                    setBody(validRecord)
                }
                assertEquals(HttpStatusCode.OK, syncOk.status)

                wsReceived.await().also { wsJob.cancel() }
            }
            assertTrue(envelopes.any { it is TelemetryEnvelope.NewInspection })
            assertTrue(envelopes.any { it is TelemetryEnvelope.CriticalHazardAlert })

            val staleRecordId = "rec-br204-offline-stale"
            val staleHash = LedgerHasher.computeHash(
                recordId = staleRecordId,
                structureId = bridge.structureId,
                inspectorId = inspector.user.userId,
                version = 1L,
                clientCapturedAtEpochMillis = nowMs,
                latitude = 23.467500,
                longitude = 90.261800,
                severity = SeverityLevel.MODERATE,
                checklistAnswers = answers,
                pins = listOf(pin),
                previousRecordHash = LedgerHasher.GENESIS_HASH
            )
            val staleRecord = validRecord.copy(
                recordId = staleRecordId,
                version = 1L,
                severity = SeverityLevel.MODERATE,
                recordHash = staleHash
            )
            val conflictResp = client.post(ApiRoutes.LEDGER_SYNC) {
                header(HttpHeaders.Authorization, "Bearer ${inspector.accessToken}")
                contentType(ContentType.Application.Json)
                setBody(staleRecord)
            }
            assertEquals(HttpStatusCode.Conflict, conflictResp.status)
            val conflict = conflictResp.body<ConflictResponse>()
            assertEquals(1L, conflict.serverRecord.version)
            assertEquals("rec-br204-v1", conflict.serverRecord.recordId)

            val chain = client.get(ApiRoutes.ledgerChain(bridge.structureId)) {
                header(HttpHeaders.Authorization, "Bearer ${supervisor.accessToken}")
            }.body<List<InspectionLedgerRecord>>()
            assertEquals(1, chain.size)
            assertTrue(LedgerHasher.verifyChain(bridge.structureId, chain).allValid)
            assertFalse(LedgerHasher.verifyIntegrity(tampered))
        }
}
