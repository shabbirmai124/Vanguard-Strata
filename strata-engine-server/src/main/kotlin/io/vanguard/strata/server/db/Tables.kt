package io.vanguard.strata.server.db

import org.jetbrains.exposed.sql.ReferenceOption
import org.jetbrains.exposed.sql.Table

private const val ID_LEN = 64
private const val EMAIL_LEN = 160
private const val HASH_TEXT_LEN = 256
private const val NAME_LEN = 120
private const val SHORT_ENUM_LEN = 32
private const val CODE_LEN = 48
private const val TITLE_LEN = 180
private const val URL_LEN = 256
private const val SHA256_LEN = 64

object UsersTable : Table("users") {
    val userId = varchar("user_id", ID_LEN)
    val email = varchar("email", EMAIL_LEN).uniqueIndex()
    val passwordHash = varchar("password_hash", HASH_TEXT_LEN)
    val fullName = varchar("full_name", NAME_LEN)
    val role = varchar("role", SHORT_ENUM_LEN)
    val isActive = bool("is_active").default(true)
    val createdAtEpochMillis = long("created_at_ms")

    override val primaryKey = PrimaryKey(userId)
}

object RefreshTokensTable : Table("refresh_tokens") {
    val tokenId = varchar("token_id", ID_LEN)
    val userId = varchar("user_id", ID_LEN).references(UsersTable.userId, onDelete = ReferenceOption.CASCADE)
    val tokenHash = varchar("token_hash", SHA256_LEN).uniqueIndex()
    val familyId = varchar("family_id", ID_LEN).index()
    val generation = integer("generation")
    val expiresAtEpochMillis = long("expires_at_ms")
    val consumedAtEpochMillis = long("consumed_at_ms").nullable()
    val revoked = bool("revoked").default(false)

    override val primaryKey = PrimaryKey(tokenId)
}

object StructuresTable : Table("structures") {
    val structureId = varchar("structure_id", ID_LEN)
    val structureCode = varchar("structure_code", CODE_LEN).uniqueIndex()
    val title = varchar("title", TITLE_LEN)
    val category = varchar("category", SHORT_ENUM_LEN)
    val region = varchar("region", ID_LEN)
    val centerLatitude = double("center_lat")
    val centerLongitude = double("center_lon")
    val blueprintAssetUrl = varchar("blueprint_asset_url", URL_LEN)
    val checklistSchemaJson = text("checklist_schema_json")
    val authoritativeVersion = long("authoritative_version").default(0L)
    val latestRecordHash = varchar("latest_record_hash", SHA256_LEN)
    val updatedAtEpochMillis = long("updated_at_ms")

    override val primaryKey = PrimaryKey(structureId)
}

object InspectionLedgerTable : Table("inspection_ledger") {
    val recordId = varchar("record_id", ID_LEN)
    val structureId = varchar("structure_id", ID_LEN).references(StructuresTable.structureId)
    val inspectorId = varchar("inspector_id", ID_LEN).references(UsersTable.userId)
    val inspectorName = varchar("inspector_name", NAME_LEN)
    val version = long("version")
    val clientCapturedAtEpochMillis = long("client_captured_at_ms")
    val serverReceivedAtEpochMillis = long("server_received_at_ms")
    val latitude = double("latitude")
    val longitude = double("longitude")
    val severity = varchar("severity", SHORT_ENUM_LEN)
    val checklistAnswersJson = text("checklist_answers_json")
    val previousHash = varchar("previous_hash", SHA256_LEN)
    val recordHash = varchar("record_hash", SHA256_LEN).uniqueIndex()

    override val primaryKey = PrimaryKey(recordId)
}

object DefectPinsTable : Table("defect_pins") {
    val pinId = varchar("pin_id", ID_LEN)
    val recordId = varchar("record_id", ID_LEN).references(
        InspectionLedgerTable.recordId,
        onDelete = ReferenceOption.CASCADE
    )
    val pinNumber = integer("pin_number")
    val normalizedX = float("normalized_x")
    val normalizedY = float("normalized_y")
    val crackWidthMm = double("crack_width_mm")
    val tiltAngleDegrees = double("tilt_angle_degrees")
    val peakVibrationHz = double("peak_vibration_hz")
    val photoAssetPath = varchar("photo_asset_path", URL_LEN)
    val photoSha256 = varchar("photo_sha256", SHA256_LEN)
    val markupAnnotationsJson = text("markup_annotations_json")
    val notes = text("notes")

    override val primaryKey = PrimaryKey(pinId)
}

object AuditEventsTable : Table("audit_events") {
    val eventId = long("event_id").autoIncrement()
    val actorId = varchar("actor_id", ID_LEN).nullable()
    val eventType = varchar("event_type", CODE_LEN)
    val metadataJson = text("metadata_json")
    val createdAtEpochMillis = long("created_at_ms")

    override val primaryKey = PrimaryKey(eventId)
}
