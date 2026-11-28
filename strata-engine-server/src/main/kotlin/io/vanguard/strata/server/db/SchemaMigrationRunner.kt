package io.vanguard.strata.server.db

import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StrataClock
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.Table
import org.jetbrains.exposed.sql.transactions.TransactionManager
import org.jetbrains.exposed.sql.transactions.transaction
import java.sql.Connection

/**
 * Metadata table tracking applied pure-Kotlin SQL migrations.
 */
object SchemaMigrationsTable : Table("schema_migrations") {
    private const val NAME_LEN = 128
    private const val HASH_LEN = 64

    val version = integer("version")
    val name = varchar("name", NAME_LEN)
    val checksum = varchar("checksum", HASH_LEN)
    val appliedAtEpochMillis = long("applied_at_ms")

    override val primaryKey = PrimaryKey(version)
}

/**
 * Pure Kotlin versioned SQL migration script executed inside an atomic transaction on startup.
 */
data class SqlMigration(
    val version: Int,
    val name: String,
    val statements: List<String>
) {
    val checksum: String = LedgerHasher.computeBytesSha256(
        statements.joinToString(separator = ";\n").encodeToByteArray()
    )
}

/**
 * Executes versioned SQL schema migrations strictly in Kotlin without Java migration frameworks.
 */
class SchemaMigrationRunner(
    private val database: Database,
    private val clock: StrataClock,
    private val migrations: List<SqlMigration> = defaultMigrations()
) {
    fun migrate(): Int {
        var appliedCount = 0
        transaction(db = database) {
            exec(
                """
                CREATE TABLE IF NOT EXISTS schema_migrations (
                    version INT PRIMARY KEY,
                    name VARCHAR(128) NOT NULL,
                    checksum VARCHAR(64) NOT NULL,
                    applied_at_ms BIGINT NOT NULL
                )
                """.trimIndent()
            )
        }

        val existing = fetchAppliedChecksums()
        for (migration in migrations.sortedBy { it.version }) {
            val recordedChecksum = existing[migration.version]
            if (recordedChecksum != null) {
                require(recordedChecksum == migration.checksum) {
                    "Migration checksum mismatch for V${migration.version}_${migration.name}"
                }
                continue
            }
            applySingleMigration(migration)
            appliedCount++
        }
        return existing.size + appliedCount
    }

    private fun fetchAppliedChecksums(): Map<Int, String> = transaction(db = database) {
        val map = mutableMapOf<Int, String>()
        exec("SELECT version, checksum FROM schema_migrations") { rs ->
            while (rs.next()) {
                map[rs.getInt(1)] = rs.getString(2)
            }
        }
        map
    }

    private fun applySingleMigration(migration: SqlMigration) {
        transaction(
            db = database,
            transactionIsolation = Connection.TRANSACTION_SERIALIZABLE,
            readOnly = false
        ) {
            val jdbcConn = TransactionManager.current().connection.connection as Connection
            jdbcConn.createStatement().use { stmt ->
                for (sql in migration.statements) {
                    stmt.execute(sql)
                }
            }
            val nowMs = clock.nowEpochMillis()
            val safeName = migration.name.replace("'", "''")
            exec(
                "INSERT INTO schema_migrations (version, name, checksum, applied_at_ms) " +
                    "VALUES (${migration.version}, '$safeName', '${migration.checksum}', $nowMs)"
            )
        }
    }

    companion object {
        fun defaultMigrations(): List<SqlMigration> = listOf(
            v1InitCoreLedgerMigration(),
            v2RefreshTokensAndAuditMigration()
        )

        private fun v1InitCoreLedgerMigration(): SqlMigration = SqlMigration(
            version = 1,
            name = "init_core_ledger",
            statements = listOf(
                """
                CREATE TABLE IF NOT EXISTS users (
                    user_id VARCHAR(64) PRIMARY KEY,
                    email VARCHAR(160) NOT NULL UNIQUE,
                    password_hash VARCHAR(256) NOT NULL,
                    full_name VARCHAR(120) NOT NULL,
                    role VARCHAR(32) NOT NULL,
                    is_active BOOLEAN NOT NULL DEFAULT TRUE,
                    created_at_ms BIGINT NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TABLE IF NOT EXISTS structures (
                    structure_id VARCHAR(64) PRIMARY KEY,
                    structure_code VARCHAR(48) NOT NULL UNIQUE,
                    title VARCHAR(180) NOT NULL,
                    category VARCHAR(32) NOT NULL,
                    region VARCHAR(64) NOT NULL,
                    center_lat DOUBLE PRECISION NOT NULL,
                    center_lon DOUBLE PRECISION NOT NULL,
                    blueprint_asset_url VARCHAR(256) NOT NULL,
                    checklist_schema_json TEXT NOT NULL,
                    authoritative_version BIGINT NOT NULL DEFAULT 0,
                    latest_record_hash VARCHAR(64) NOT NULL,
                    updated_at_ms BIGINT NOT NULL
                )
                """.trimIndent(),
                """
                CREATE TABLE IF NOT EXISTS inspection_ledger (
                    record_id VARCHAR(64) PRIMARY KEY,
                    structure_id VARCHAR(64) NOT NULL REFERENCES structures(structure_id),
                    inspector_id VARCHAR(64) NOT NULL REFERENCES users(user_id),
                    inspector_name VARCHAR(120) NOT NULL,
                    version BIGINT NOT NULL,
                    client_captured_at_ms BIGINT NOT NULL,
                    server_received_at_ms BIGINT NOT NULL,
                    latitude DOUBLE PRECISION NOT NULL,
                    longitude DOUBLE PRECISION NOT NULL,
                    severity VARCHAR(32) NOT NULL,
                    checklist_answers_json TEXT NOT NULL,
                    previous_hash VARCHAR(64) NOT NULL,
                    record_hash VARCHAR(64) NOT NULL UNIQUE,
                    CONSTRAINT uq_structure_version UNIQUE (structure_id, version)
                )
                """.trimIndent(),
                "CREATE INDEX IF NOT EXISTS idx_ledger_structure_time ON inspection_ledger (structure_id, server_received_at_ms)",
                """
                CREATE TABLE IF NOT EXISTS defect_pins (
                    pin_id VARCHAR(64) PRIMARY KEY,
                    record_id VARCHAR(64) NOT NULL REFERENCES inspection_ledger(record_id) ON DELETE CASCADE,
                    pin_number INT NOT NULL,
                    normalized_x REAL NOT NULL,
                    normalized_y REAL NOT NULL,
                    crack_width_mm DOUBLE PRECISION NOT NULL,
                    tilt_angle_degrees DOUBLE PRECISION NOT NULL,
                    peak_vibration_hz DOUBLE PRECISION NOT NULL,
                    photo_asset_path VARCHAR(256) NOT NULL,
                    photo_sha256 VARCHAR(64) NOT NULL,
                    markup_annotations_json TEXT NOT NULL,
                    notes TEXT NOT NULL
                )
                """.trimIndent(),
                "CREATE INDEX IF NOT EXISTS idx_defect_pins_record ON defect_pins (record_id)"
            )
        )

        private fun v2RefreshTokensAndAuditMigration(): SqlMigration = SqlMigration(
            version = 2,
            name = "refresh_tokens_and_audit_events",
            statements = listOf(
                """
                CREATE TABLE IF NOT EXISTS refresh_tokens (
                    token_id VARCHAR(64) PRIMARY KEY,
                    user_id VARCHAR(64) NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
                    token_hash VARCHAR(64) NOT NULL UNIQUE,
                    family_id VARCHAR(64) NOT NULL,
                    generation INT NOT NULL,
                    expires_at_ms BIGINT NOT NULL,
                    consumed_at_ms BIGINT NULL,
                    revoked BOOLEAN NOT NULL DEFAULT FALSE
                )
                """.trimIndent(),
                "CREATE INDEX IF NOT EXISTS idx_refresh_family ON refresh_tokens (family_id)",
                """
                CREATE TABLE IF NOT EXISTS audit_events (
                    event_id BIGINT GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY,
                    actor_id VARCHAR(64) NULL,
                    event_type VARCHAR(48) NOT NULL,
                    metadata_json TEXT NOT NULL,
                    created_at_ms BIGINT NOT NULL
                )
                """.trimIndent(),
                "CREATE INDEX IF NOT EXISTS idx_audit_events_type_time ON audit_events (event_type, created_at_ms)"
            )
        )
    }
}
