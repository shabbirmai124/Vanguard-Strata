package io.vanguard.strata.server.routes

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.principal
import io.ktor.server.plugins.callid.callId
import io.ktor.server.request.receive
import io.ktor.server.request.receiveMultipart
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.vanguard.strata.contracts.ApiErrorResponse
import io.vanguard.strata.contracts.ApiRoutes
import io.vanguard.strata.contracts.AuditEventType
import io.vanguard.strata.contracts.ConflictResponse
import io.vanguard.strata.contracts.CreateStructureRequest
import io.vanguard.strata.contracts.DemoSessionRequest
import io.vanguard.strata.contracts.HealthStatusResponse
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.InspectionValidator
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.LoginRequest
import io.vanguard.strata.contracts.LogoutRequest
import io.vanguard.strata.contracts.MediaUploadReceipt
import io.vanguard.strata.contracts.RefreshTokenRequest
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.TelemetryEnvelope
import io.vanguard.strata.contracts.UserRole
import io.vanguard.strata.server.db.DatabaseFactory
import io.vanguard.strata.server.db.StrataRepositories
import io.vanguard.strata.server.media.MediaStorageService
import io.vanguard.strata.server.security.AuthService
import io.vanguard.strata.server.security.StrataPrincipal
import kotlinx.coroutines.flow.filter
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

fun Route.strataRoutes(
    databaseFactory: DatabaseFactory,
    repositories: StrataRepositories,
    authService: AuthService,
    mediaStorageService: MediaStorageService,
    telemetryHub: TelemetryHub,
    clock: StrataClock,
    json: Json
) {
    registerWebConsoleRoutes(databaseFactory, repositories)
    registerHealthRoutes(databaseFactory, clock)
    registerAuthRoutes(authService)

    authenticate("strata-jwt") {
        registerStructureRoutes(repositories, telemetryHub)
        registerMediaRoutes(mediaStorageService, repositories)
        registerLedgerRoutes(repositories, mediaStorageService, telemetryHub, clock)
    }

    webSocket(ApiRoutes.COMMAND_STREAM_WS) {
        val token = call.request.headers["Authorization"]?.removePrefix("Bearer ")?.trim()
            ?: call.request.queryParameters["token"]
        if (token == null || authService.verifyAccessToken(token) == null) {
            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "Unauthorized telemetry stream"))
            return@webSocket
        }
        val filterStructureId = call.request.queryParameters[ApiRoutes.QUERY_STRUCTURE_ID]
        val filterRegion = call.request.queryParameters[ApiRoutes.QUERY_REGION]

        telemetryHub.events
            .filter { event ->
                val matchesStruct = filterStructureId.isNullOrBlank() || event.structureId == filterStructureId
                val matchesRegion = filterRegion.isNullOrBlank() ||
                    event.region.equals(filterRegion, ignoreCase = true)
                matchesStruct && matchesRegion
            }
            .collect { event ->
                send(Frame.Text(json.encodeToString(event.envelope)))
            }
    }
}

private fun Route.registerHealthRoutes(
    databaseFactory: DatabaseFactory,
    clock: StrataClock
) {
    get(ApiRoutes.HEALTH_LIVE) {
        call.respond(
            HttpStatusCode.OK,
            HealthStatusResponse(
                status = "LIVE",
                databaseConnected = true,
                appliedMigrations = databaseFactory.appliedMigrationsCount,
                timestampEpochMillis = clock.nowEpochMillis()
            )
        )
    }

    get(ApiRoutes.HEALTH_READY) {
        val ready = runCatching { databaseFactory.isReady() }.getOrDefault(false)
        val statusCode = if (ready) HttpStatusCode.OK else HttpStatusCode.ServiceUnavailable
        call.respond(
            statusCode,
            HealthStatusResponse(
                status = if (ready) "READY" else "UNAVAILABLE",
                databaseConnected = ready,
                appliedMigrations = databaseFactory.appliedMigrationsCount,
                timestampEpochMillis = clock.nowEpochMillis()
            )
        )
    }
}

private fun Route.registerAuthRoutes(authService: AuthService) {
    post(ApiRoutes.AUTH_LOGIN) {
        val req = call.receive<LoginRequest>()
        when (val result = authService.login(req.email, req.password)) {
            is StrataResult.Success -> call.respond(HttpStatusCode.OK, result.data)
            is StrataResult.Failure -> call.respondError(result.error)
        }
    }

    post(ApiRoutes.AUTH_REFRESH) {
        val req = call.receive<RefreshTokenRequest>()
        when (val result = authService.refresh(req.refreshToken)) {
            is StrataResult.Success -> call.respond(HttpStatusCode.OK, result.data)
            is StrataResult.Failure -> call.respondError(result.error)
        }
    }

    post(ApiRoutes.AUTH_DEMO_SESSION) {
        val req = runCatching { call.receive<DemoSessionRequest>() }
            .getOrDefault(DemoSessionRequest(UserRole.INSPECTOR))
        when (val result = authService.provisionDemoSession(req.role)) {
            is StrataResult.Success -> call.respond(HttpStatusCode.OK, result.data)
            is StrataResult.Failure -> call.respondError(result.error)
        }
    }

    post(ApiRoutes.AUTH_LOGOUT) {
        val req = call.receive<LogoutRequest>()
        authService.logout(req.refreshToken)
        call.respond(HttpStatusCode.NoContent)
    }
}

private fun Route.registerStructureRoutes(
    repositories: StrataRepositories,
    telemetryHub: TelemetryHub
) {
    get(ApiRoutes.STRUCTURES) {
        val modifiedSince = call.request.queryParameters[ApiRoutes.QUERY_MODIFIED_SINCE_EPOCH]?.toLongOrNull()
        val region = call.request.queryParameters[ApiRoutes.QUERY_REGION]
        call.respond(HttpStatusCode.OK, repositories.listStructures(modifiedSince, region))
    }

    post(ApiRoutes.STRUCTURES) {
        if (call.principalRole() != UserRole.SUPERVISOR) {
            call.respondError(
                StrataError.Forbidden(
                    requiredRole = UserRole.SUPERVISOR,
                    message = "Supervisor role required to provision new structures."
                )
            )
            return@post
        }
        val req = call.receive<CreateStructureRequest>()
        when (val created = repositories.createStructure(req)) {
            is StrataResult.Success -> {
                repositories.logAuditEvent(
                    actorId = call.principalUserId(),
                    eventType = AuditEventType.STRUCTURE_CREATED,
                    metadata = mapOf(
                        "structureId" to created.data.structureId,
                        "code" to created.data.structureCode
                    )
                )
                telemetryHub.publish(
                    structureId = created.data.structureId,
                    region = created.data.region,
                    envelope = TelemetryEnvelope.StructureCreated(created.data)
                )
                call.respond(HttpStatusCode.Created, created.data)
            }
            is StrataResult.Failure -> call.respondError(created.error)
        }
    }
}

private fun Route.registerMediaRoutes(
    mediaStorageService: MediaStorageService,
    repositories: StrataRepositories
) {
    post(ApiRoutes.MEDIA_UPLOAD) {
        val expectedSha = call.request.headers[ApiRoutes.HEADER_CONTENT_SHA256].orEmpty()
        var uploadResult: StrataResult<MediaUploadReceipt, StrataError>? = null
        val multipart = call.receiveMultipart()
        multipart.forEachPart { part ->
            try {
                if (part is PartData.FileItem && uploadResult == null) {
                    uploadResult = mediaStorageService.ingestStream(part.provider(), expectedSha)
                }
            } finally {
                part.dispose()
            }
        }
        val finalResult = uploadResult ?: StrataResult.Failure(
            StrataError.Validation("file", "Multipart file field is required.")
        )
        when (finalResult) {
            is StrataResult.Success -> call.respond(HttpStatusCode.Created, finalResult.data)
            is StrataResult.Failure -> {
                if (finalResult.error is StrataError.MediaIntegrity) {
                    repositories.logAuditEvent(
                        actorId = call.principalUserId(),
                        eventType = AuditEventType.HASH_TAMPER_BLOCKED,
                        metadata = mapOf("reason" to finalResult.error.message)
                    )
                }
                call.respondError(finalResult.error)
            }
        }
    }

    get(ApiRoutes.MEDIA_DOWNLOAD_TEMPLATE) {
        val filename = call.parameters["filename"].orEmpty()
        val bytes = mediaStorageService.readVerifiedMediaBytes(filename)
        if (bytes == null) {
            call.respondError(StrataError.NotFound("Media", filename))
        } else {
            call.respondBytes(bytes, ContentType.Image.JPEG)
        }
    }
}

private fun Route.registerLedgerRoutes(
    repositories: StrataRepositories,
    mediaStorageService: MediaStorageService,
    telemetryHub: TelemetryHub,
    clock: StrataClock
) {
    post(ApiRoutes.LEDGER_SYNC) {
        val incoming = call.receive<InspectionLedgerRecord>()
        val structure = repositories.findStructureById(incoming.structureId)
        if (structure == null) {
            call.respondError(StrataError.NotFound("Structure", incoming.structureId))
            return@post
        }

        val gateError = verifyIncomingLedgerPayload(
            incoming = incoming,
            structure = structure,
            actorId = call.principalUserId(),
            repositories = repositories,
            mediaStorageService = mediaStorageService,
            telemetryHub = telemetryHub,
            clock = clock
        )
        if (gateError != null) {
            call.respondError(gateError)
            return@post
        }

        commitAndBroadcastSync(call, incoming, structure, repositories, mediaStorageService, telemetryHub)
    }

    get(ApiRoutes.LEDGER_CHAIN_TEMPLATE) {
        val structureId = call.parameters["structureId"].orEmpty()
        call.respond(HttpStatusCode.OK, repositories.getChainForStructure(structureId))
    }
}

private suspend fun verifyIncomingLedgerPayload(
    incoming: InspectionLedgerRecord,
    structure: StructureSummary,
    actorId: String?,
    repositories: StrataRepositories,
    mediaStorageService: MediaStorageService,
    telemetryHub: TelemetryHub,
    clock: StrataClock
): StrataError? {
    val validation = InspectionValidator.validateRecord(incoming, structure.checklistSchema)
    if (validation is StrataResult.Failure) {
        return validation.error
    }

    val missingMedia = incoming.pins
        .map { it.photoSha256 }
        .filter { it.isNotEmpty() }
        .firstOrNull { sha -> !mediaStorageService.verifyStoredMedia(sha) }
    if (missingMedia != null) {
        repositories.logAuditEvent(
            actorId = actorId,
            eventType = AuditEventType.HASH_TAMPER_BLOCKED,
            metadata = mapOf("structureId" to incoming.structureId, "missingMediaSha256" to missingMedia)
        )
        return StrataError.MediaIntegrity(
            photoSha256 = missingMedia,
            message = "media verification failed: missing or corrupt asset sha256=$missingMedia"
        )
    }

    if (!LedgerHasher.verifyIntegrity(incoming)) {
        val expected = LedgerHasher.computeHash(
            recordId = incoming.recordId,
            structureId = incoming.structureId,
            inspectorId = incoming.inspectorId,
            version = incoming.version,
            clientCapturedAtEpochMillis = incoming.clientCapturedAtEpochMillis,
            latitude = incoming.latitude,
            longitude = incoming.longitude,
            severity = incoming.severity,
            checklistAnswers = incoming.checklistAnswers,
            pins = incoming.pins,
            previousRecordHash = incoming.previousRecordHash
        )
        repositories.logAuditEvent(
            actorId = actorId,
            eventType = AuditEventType.HASH_TAMPER_BLOCKED,
            metadata = mapOf("recordId" to incoming.recordId, "expected" to expected, "actual" to incoming.recordHash)
        )
        telemetryHub.publish(
            structureId = structure.structureId,
            region = structure.region,
            envelope = TelemetryEnvelope.TamperAttemptBlocked(
                structureId = structure.structureId,
                inspectorId = incoming.inspectorId,
                expectedHash = expected,
                actualHash = incoming.recordHash,
                detectedAtEpochMillis = clock.nowEpochMillis()
            )
        )
        return StrataError.CryptographicTamper(
            expectedHash = expected,
            actualHash = incoming.recordHash,
            message = "hash mismatch: expected=$expected actual=${incoming.recordHash}"
        )
    }

    return null
}

private suspend fun commitAndBroadcastSync(
    call: ApplicationCall,
    incoming: InspectionLedgerRecord,
    structure: StructureSummary,
    repositories: StrataRepositories,
    mediaStorageService: MediaStorageService,
    telemetryHub: TelemetryHub
) {
    when (val committed = repositories.commitLedgerRecord(incoming, mediaStorageService::assetPathString)) {
        is StrataResult.Success -> {
            repositories.logAuditEvent(
                actorId = call.principalUserId(),
                eventType = AuditEventType.SYNC_ACCEPTED,
                metadata = mapOf(
                    "recordId" to committed.data.recordId,
                    "version" to committed.data.version.toString()
                )
            )
            telemetryHub.publish(
                structureId = structure.structureId,
                region = structure.region,
                envelope = TelemetryEnvelope.NewInspection(committed.data, structure.structureCode)
            )
            if (committed.data.severity == SeverityLevel.CRITICAL_HAZARD) {
                telemetryHub.publish(
                    structureId = structure.structureId,
                    region = structure.region,
                    envelope = TelemetryEnvelope.CriticalHazardAlert(
                        record = committed.data,
                        structureCode = structure.structureCode,
                        summary = "${structure.title}: critical hazard logged by ${committed.data.inspectorName}"
                    )
                )
            }
            call.respond(HttpStatusCode.OK, committed.data)
        }
        is StrataResult.Failure -> {
            if (committed.error is StrataError.Conflict) {
                repositories.logAuditEvent(
                    actorId = call.principalUserId(),
                    eventType = AuditEventType.CONFLICT_REJECTED,
                    metadata = mapOf(
                        "recordId" to incoming.recordId,
                        "incomingVersion" to incoming.version.toString()
                    )
                )
            }
            call.respondError(committed.error)
        }
    }
}

private fun ApplicationCall.principalUserId(): String? =
    principal<StrataPrincipal>()?.userId

private fun ApplicationCall.principalRole(): UserRole? =
    principal<StrataPrincipal>()?.role

private suspend fun ApplicationCall.respondError(error: StrataError) {
    val reqId = callId
    when (error) {
        is StrataError.Conflict -> respond(
            HttpStatusCode.Conflict,
            ConflictResponse(error.message, error.serverRecord)
        )
        is StrataError.CryptographicTamper -> respond(
            HttpStatusCode.UnprocessableEntity,
            ApiErrorResponse("HASH_MISMATCH", error.message, reqId)
        )
        is StrataError.MediaIntegrity -> respond(
            HttpStatusCode.UnprocessableEntity,
            ApiErrorResponse("MEDIA_CHECKSUM_MISMATCH", error.message, reqId)
        )
        is StrataError.Validation -> respond(
            HttpStatusCode.UnprocessableEntity,
            ApiErrorResponse("VALIDATION_ERROR", error.message, reqId)
        )
        is StrataError.Unauthorized -> respond(
            HttpStatusCode.Unauthorized,
            ApiErrorResponse(
                code = if (error.familyRevoked) "TOKEN_FAMILY_REVOKED" else "UNAUTHORIZED",
                message = error.message,
                requestId = reqId
            )
        )
        is StrataError.Forbidden -> respond(
            HttpStatusCode.Forbidden,
            ApiErrorResponse("FORBIDDEN", error.message, reqId)
        )
        is StrataError.NotFound -> respond(
            HttpStatusCode.NotFound,
            ApiErrorResponse("NOT_FOUND", error.message, reqId)
        )
        is StrataError.ServerFailure -> respond(
            HttpStatusCode.fromValue(error.statusCode),
            ApiErrorResponse("SERVER_ERROR", error.message, reqId)
        )
        is StrataError.NetworkUnavailable,
        is StrataError.StorageFailure -> respond(
            HttpStatusCode.InternalServerError,
            ApiErrorResponse("INTERNAL_ERROR", error.message, reqId)
        )
    }
}
