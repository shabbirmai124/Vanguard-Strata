package io.vanguard.strata.server.db

import io.vanguard.strata.contracts.AuditEventType
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.CreateStructureRequest
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.UserProfile
import io.vanguard.strata.contracts.UserRole
import io.vanguard.strata.contracts.VectorMarkupAnnotation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.jetbrains.exposed.exceptions.ExposedSQLException
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.ResultRow
import org.jetbrains.exposed.sql.SortOrder
import org.jetbrains.exposed.sql.SqlExpressionBuilder.eq
import org.jetbrains.exposed.sql.deleteWhere
import org.jetbrains.exposed.sql.insert
import org.jetbrains.exposed.sql.selectAll
import org.jetbrains.exposed.sql.update
import java.sql.Connection
import java.util.UUID

data class UserRecord(
    val profile: UserProfile,
    val passwordHash: String,
    val isActive: Boolean
)

data class StoredRefreshToken(
    val tokenId: String,
    val userId: String,
    val tokenHash: String,
    val familyId: String,
    val generation: Int,
    val expiresAtEpochMillis: Long,
    val consumedAtEpochMillis: Long?,
    val revoked: Boolean
)

class StrataRepositories(
    private val database: Database,
    private val clock: StrataClock,
    private val json: Json
) {
    suspend fun findUserByEmail(email: String): UserRecord? = dbQuery(database) {
        UsersTable
            .selectAll()
            .where { UsersTable.email eq email.trim().lowercase() }
            .singleOrNull()
            ?.toUserRecord()
    }

    suspend fun findUserById(userId: String): UserRecord? = dbQuery(database) {
        UsersTable
            .selectAll()
            .where { UsersTable.userId eq userId }
            .singleOrNull()
            ?.toUserRecord()
    }

    suspend fun createUserIfMissing(
        userId: String,
        email: String,
        passwordHash: String,
        fullName: String,
        role: UserRole
    ): UserProfile = dbQuery(database) {
        val normalizedEmail = email.trim().lowercase()
        val existing = UsersTable
            .selectAll()
            .where { UsersTable.email eq normalizedEmail }
            .singleOrNull()
        if (existing != null) {
            return@dbQuery existing.toUserRecord().profile
        }
        val nowMs = clock.nowEpochMillis()
        UsersTable.insert { row ->
            row[UsersTable.userId] = userId
            row[UsersTable.email] = normalizedEmail
            row[UsersTable.passwordHash] = passwordHash
            row[UsersTable.fullName] = fullName
            row[UsersTable.role] = role.name
            row[UsersTable.isActive] = true
            row[UsersTable.createdAtEpochMillis] = nowMs
        }
        UserProfile(userId = userId, email = normalizedEmail, fullName = fullName, role = role)
    }

    suspend fun insertRefreshToken(token: StoredRefreshToken) = dbQuery(database) {
        RefreshTokensTable.insert { row ->
            row[tokenId] = token.tokenId
            row[userId] = token.userId
            row[tokenHash] = token.tokenHash
            row[familyId] = token.familyId
            row[generation] = token.generation
            row[expiresAtEpochMillis] = token.expiresAtEpochMillis
            row[consumedAtEpochMillis] = token.consumedAtEpochMillis
            row[revoked] = token.revoked
        }
    }

    suspend fun findRefreshTokenByHash(tokenHash: String): StoredRefreshToken? = dbQuery(database) {
        RefreshTokensTable
            .selectAll()
            .where { RefreshTokensTable.tokenHash eq tokenHash }
            .singleOrNull()
            ?.toStoredRefreshToken()
    }

    suspend fun markTokenConsumedAndInsertReplacement(
        consumedTokenId: String,
        replacement: StoredRefreshToken
    ) = dbQuery(database) {
        val nowMs = clock.nowEpochMillis()
        RefreshTokensTable.update({ RefreshTokensTable.tokenId eq consumedTokenId }) {
            it[consumedAtEpochMillis] = nowMs
        }
        RefreshTokensTable.insert { row ->
            row[tokenId] = replacement.tokenId
            row[userId] = replacement.userId
            row[tokenHash] = replacement.tokenHash
            row[familyId] = replacement.familyId
            row[generation] = replacement.generation
            row[expiresAtEpochMillis] = replacement.expiresAtEpochMillis
            row[consumedAtEpochMillis] = null
            row[revoked] = false
        }
    }

    suspend fun revokeTokenFamily(familyId: String) = dbQuery(database) {
        RefreshTokensTable.update({ RefreshTokensTable.familyId eq familyId }) {
            it[revoked] = true
        }
    }

    suspend fun listStructures(
        modifiedSinceEpoch: Long? = null,
        region: String? = null
    ): List<StructureSummary> = dbQuery(database) {
        StructuresTable
            .selectAll()
            .orderBy(StructuresTable.structureCode to SortOrder.ASC)
            .map { it.toStructureSummary(json) }
            .filter { structure ->
                val matchesTime = modifiedSinceEpoch == null || structure.updatedAtEpochMillis > modifiedSinceEpoch
                val matchesRegion = region.isNullOrBlank() || structure.region.equals(region, ignoreCase = true)
                matchesTime && matchesRegion
            }
    }

    suspend fun findStructureById(structureId: String): StructureSummary? = dbQuery(database) {
        StructuresTable
            .selectAll()
            .where { StructuresTable.structureId eq structureId }
            .singleOrNull()
            ?.toStructureSummary(json)
    }

    suspend fun createStructure(request: CreateStructureRequest): StrataResult<StructureSummary, StrataError> =
        try {
            val created = dbQuery(database) {
                val structureId = "struct-${UUID.randomUUID()}"
                val nowMs = clock.nowEpochMillis()
                val schemaJson = json.encodeToString(request.checklistSchema)
                StructuresTable.insert { row ->
                    row[StructuresTable.structureId] = structureId
                    row[structureCode] = request.structureCode.trim()
                    row[title] = request.title.trim()
                    row[category] = request.category.name
                    row[region] = request.region.trim()
                    row[centerLatitude] = request.centerLatitude
                    row[centerLongitude] = request.centerLongitude
                    row[blueprintAssetUrl] = request.blueprintAssetUrl.trim()
                    row[checklistSchemaJson] = schemaJson
                    row[authoritativeVersion] = 0L
                    row[latestRecordHash] = LedgerHasher.GENESIS_HASH
                    row[updatedAtEpochMillis] = nowMs
                }
                StructureSummary(
                    structureId = structureId,
                    structureCode = request.structureCode.trim(),
                    title = request.title.trim(),
                    category = request.category,
                    region = request.region.trim(),
                    centerLatitude = request.centerLatitude,
                    centerLongitude = request.centerLongitude,
                    blueprintAssetUrl = request.blueprintAssetUrl.trim(),
                    checklistSchema = request.checklistSchema,
                    authoritativeVersion = 0L,
                    latestRecordHash = LedgerHasher.GENESIS_HASH,
                    updatedAtEpochMillis = nowMs
                )
            }
            StrataResult.Success(created)
        } catch (ex: ExposedSQLException) {
            StrataResult.Failure(
                StrataError.Validation(
                    field = "structureCode",
                    message = "Structure code already exists: ${ex.message}"
                )
            )
        }

    suspend fun commitLedgerRecord(
        incoming: InspectionLedgerRecord,
        mediaPathResolver: (String) -> String
    ): StrataResult<InspectionLedgerRecord, StrataError> =
        try {
            dbQuery(database, isolation = Connection.TRANSACTION_REPEATABLE_READ) {
                val structureRow = StructuresTable
                    .selectAll()
                    .where { StructuresTable.structureId eq incoming.structureId }
                    .singleOrNull()
                    ?: return@dbQuery StrataResult.Failure(
                        StrataError.NotFound("Structure", incoming.structureId)
                    )

                val currentAuthVersion = structureRow[StructuresTable.authoritativeVersion]
                val currentLatestHash = structureRow[StructuresTable.latestRecordHash]
                val existingById = findRecordInternal(incoming.recordId)
                if (existingById != null && incoming.version <= existingById.version) {
                    return@dbQuery StrataResult.Failure(
                        StrataError.Conflict("Record version conflict detected.", existingById)
                    )
                }
                val hashMismatch = incoming.previousRecordHash != currentLatestHash
                if (incoming.version <= currentAuthVersion || hashMismatch) {
                    val latestServerRecord = findLatestRecordForStructureInternal(incoming.structureId)
                        ?: existingById
                    if (latestServerRecord != null) {
                        return@dbQuery StrataResult.Failure(
                            StrataError.Conflict(
                                "ledger sync rejected: version/hash mismatch local=${incoming.version} " +
                                    "server=$currentAuthVersion structureId=${incoming.structureId}",
                                latestServerRecord
                            )
                        )
                    }
                    if (hashMismatch) {
                        return@dbQuery StrataResult.Failure(
                            StrataError.Validation(
                                field = "previousRecordHash",
                                message = "previousRecordHash does not match structure genesis tip"
                            )
                        )
                    }
                }

                val nowMs = clock.nowEpochMillis()
                persistRecordAndPins(incoming, nowMs, mediaPathResolver)
                StructuresTable.update({ StructuresTable.structureId eq incoming.structureId }) { row ->
                    row[authoritativeVersion] = incoming.version
                    row[latestRecordHash] = incoming.recordHash
                    row[updatedAtEpochMillis] = nowMs
                }
                val committed = incoming.copy(serverReceivedAtEpochMillis = nowMs)
                StrataResult.Success(committed)
            }
        } catch (ex: ExposedSQLException) {
            handleSqlConflict(incoming.structureId, ex)
        }

    suspend fun getChainForStructure(structureId: String): List<InspectionLedgerRecord> = dbQuery(database) {
        InspectionLedgerTable
            .selectAll()
            .where { InspectionLedgerTable.structureId eq structureId }
            .orderBy(InspectionLedgerTable.version to SortOrder.ASC)
            .map { row ->
                val recordId = row[InspectionLedgerTable.recordId]
                val pins = loadPinsInternal(recordId)
                row.toInspectionLedgerRecord(json, pins)
            }
    }

    suspend fun logAuditEvent(
        actorId: String?,
        eventType: AuditEventType,
        metadata: Map<String, String>
    ) = dbQuery(database) {
        val nowMs = clock.nowEpochMillis()
        AuditEventsTable.insert { row ->
            row[AuditEventsTable.actorId] = actorId
            row[AuditEventsTable.eventType] = eventType.name
            row[metadataJson] = json.encodeToString(metadata)
            row[createdAtEpochMillis] = nowMs
        }
    }

    private fun persistRecordAndPins(
        incoming: InspectionLedgerRecord,
        serverReceivedMs: Long,
        mediaPathResolver: (String) -> String
    ) {
        val existingRow = InspectionLedgerTable
            .selectAll()
            .where { InspectionLedgerTable.recordId eq incoming.recordId }
            .singleOrNull()
        if (existingRow != null) {
            InspectionLedgerTable.update({ InspectionLedgerTable.recordId eq incoming.recordId }) { row ->
                row[version] = incoming.version
                row[serverReceivedAtEpochMillis] = serverReceivedMs
                row[latitude] = incoming.latitude
                row[longitude] = incoming.longitude
                row[severity] = incoming.severity.name
                row[checklistAnswersJson] = json.encodeToString(incoming.checklistAnswers)
                row[previousHash] = incoming.previousRecordHash
                row[recordHash] = incoming.recordHash
            }
        } else {
            InspectionLedgerTable.insert { row ->
                row[recordId] = incoming.recordId
                row[structureId] = incoming.structureId
                row[inspectorId] = incoming.inspectorId
                row[inspectorName] = incoming.inspectorName
                row[version] = incoming.version
                row[clientCapturedAtEpochMillis] = incoming.clientCapturedAtEpochMillis
                row[serverReceivedAtEpochMillis] = serverReceivedMs
                row[latitude] = incoming.latitude
                row[longitude] = incoming.longitude
                row[severity] = incoming.severity.name
                row[checklistAnswersJson] = json.encodeToString(incoming.checklistAnswers)
                row[previousHash] = incoming.previousRecordHash
                row[recordHash] = incoming.recordHash
            }
        }

        DefectPinsTable.deleteWhere { DefectPinsTable.recordId eq incoming.recordId }
        for (pin in incoming.pins) {
            DefectPinsTable.insert { row ->
                row[pinId] = pin.pinId
                row[recordId] = incoming.recordId
                row[pinNumber] = pin.pinNumber
                row[normalizedX] = pin.normalizedX
                row[normalizedY] = pin.normalizedY
                row[crackWidthMm] = pin.crackWidthMm
                row[tiltAngleDegrees] = pin.tiltAngleDegrees
                row[peakVibrationHz] = pin.peakVibrationHz
                row[photoAssetPath] = if (pin.photoSha256.isNotEmpty()) mediaPathResolver(pin.photoSha256) else ""
                row[photoSha256] = pin.photoSha256
                row[markupAnnotationsJson] = json.encodeToString(pin.markupAnnotations)
                row[notes] = pin.notes
            }
        }
    }

    private suspend fun handleSqlConflict(
        structureId: String,
        ex: ExposedSQLException
    ): StrataResult<InspectionLedgerRecord, StrataError> {
        val latest = dbQuery(database) { findLatestRecordForStructureInternal(structureId) }
        return if (latest != null && ex.sqlState == SQLSTATE_UNIQUE_VIOLATION) {
            StrataResult.Failure(
                StrataError.Conflict("Concurrent optimistic lock conflict resolved deterministically.", latest)
            )
        } else {
            StrataResult.Failure(
                StrataError.ServerFailure(HTTP_UNPROCESSABLE, "Database constraint failure: ${ex.message}")
            )
        }
    }

    private fun findRecordInternal(recordId: String): InspectionLedgerRecord? =
        InspectionLedgerTable
            .selectAll()
            .where { InspectionLedgerTable.recordId eq recordId }
            .singleOrNull()
            ?.let { row -> row.toInspectionLedgerRecord(json, loadPinsInternal(recordId)) }

    private fun findLatestRecordForStructureInternal(structureId: String): InspectionLedgerRecord? =
        InspectionLedgerTable
            .selectAll()
            .where { InspectionLedgerTable.structureId eq structureId }
            .orderBy(InspectionLedgerTable.version to SortOrder.DESC)
            .limit(1)
            .singleOrNull()
            ?.let { row ->
                val id = row[InspectionLedgerTable.recordId]
                row.toInspectionLedgerRecord(json, loadPinsInternal(id))
            }

    private fun loadPinsInternal(recordId: String): List<DefectPin> =
        DefectPinsTable
            .selectAll()
            .where { DefectPinsTable.recordId eq recordId }
            .orderBy(DefectPinsTable.pinNumber to SortOrder.ASC)
            .map { it.toDefectPin(json) }

    companion object {
        private const val SQLSTATE_UNIQUE_VIOLATION = "23505"
        private const val HTTP_UNPROCESSABLE = 422
    }
}

private fun ResultRow.toUserRecord(): UserRecord = UserRecord(
    profile = UserProfile(
        userId = this[UsersTable.userId],
        email = this[UsersTable.email],
        fullName = this[UsersTable.fullName],
        role = UserRole.valueOf(this[UsersTable.role])
    ),
    passwordHash = this[UsersTable.passwordHash],
    isActive = this[UsersTable.isActive]
)

private fun ResultRow.toStoredRefreshToken(): StoredRefreshToken = StoredRefreshToken(
    tokenId = this[RefreshTokensTable.tokenId],
    userId = this[RefreshTokensTable.userId],
    tokenHash = this[RefreshTokensTable.tokenHash],
    familyId = this[RefreshTokensTable.familyId],
    generation = this[RefreshTokensTable.generation],
    expiresAtEpochMillis = this[RefreshTokensTable.expiresAtEpochMillis],
    consumedAtEpochMillis = this[RefreshTokensTable.consumedAtEpochMillis],
    revoked = this[RefreshTokensTable.revoked]
)

private fun ResultRow.toStructureSummary(json: Json): StructureSummary = StructureSummary(
    structureId = this[StructuresTable.structureId],
    structureCode = this[StructuresTable.structureCode],
    title = this[StructuresTable.title],
    category = StructureCategory.valueOf(this[StructuresTable.category]),
    region = this[StructuresTable.region],
    centerLatitude = this[StructuresTable.centerLatitude],
    centerLongitude = this[StructuresTable.centerLongitude],
    blueprintAssetUrl = this[StructuresTable.blueprintAssetUrl],
    checklistSchema = json.decodeFromString<List<ChecklistFieldSchema>>(this[StructuresTable.checklistSchemaJson]),
    authoritativeVersion = this[StructuresTable.authoritativeVersion],
    latestRecordHash = this[StructuresTable.latestRecordHash],
    updatedAtEpochMillis = this[StructuresTable.updatedAtEpochMillis]
)

private fun ResultRow.toInspectionLedgerRecord(
    json: Json,
    pins: List<DefectPin>
): InspectionLedgerRecord = InspectionLedgerRecord(
    recordId = this[InspectionLedgerTable.recordId],
    structureId = this[InspectionLedgerTable.structureId],
    inspectorId = this[InspectionLedgerTable.inspectorId],
    inspectorName = this[InspectionLedgerTable.inspectorName],
    version = this[InspectionLedgerTable.version],
    clientCapturedAtEpochMillis = this[InspectionLedgerTable.clientCapturedAtEpochMillis],
    serverReceivedAtEpochMillis = this[InspectionLedgerTable.serverReceivedAtEpochMillis],
    latitude = this[InspectionLedgerTable.latitude],
    longitude = this[InspectionLedgerTable.longitude],
    severity = SeverityLevel.valueOf(this[InspectionLedgerTable.severity]),
    checklistAnswers = json.decodeFromString<List<ChecklistAnswer>>(this[InspectionLedgerTable.checklistAnswersJson]),
    pins = pins,
    previousRecordHash = this[InspectionLedgerTable.previousHash],
    recordHash = this[InspectionLedgerTable.recordHash]
)

private fun ResultRow.toDefectPin(json: Json): DefectPin = DefectPin(
    pinId = this[DefectPinsTable.pinId],
    pinNumber = this[DefectPinsTable.pinNumber],
    normalizedX = this[DefectPinsTable.normalizedX],
    normalizedY = this[DefectPinsTable.normalizedY],
    crackWidthMm = this[DefectPinsTable.crackWidthMm],
    tiltAngleDegrees = this[DefectPinsTable.tiltAngleDegrees],
    peakVibrationHz = this[DefectPinsTable.peakVibrationHz],
    photoSha256 = this[DefectPinsTable.photoSha256],
    markupAnnotations = json.decodeFromString<List<VectorMarkupAnnotation>>(this[DefectPinsTable.markupAnnotationsJson]),
    notes = this[DefectPinsTable.notes]
)
