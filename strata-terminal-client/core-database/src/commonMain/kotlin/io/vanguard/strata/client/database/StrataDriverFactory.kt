package io.vanguard.strata.client.database

import app.cash.sqldelight.db.SqlDriver

data class DatabaseIntegrityReport(
    val integrityOk: Boolean,
    val foreignKeysValid: Boolean,
    val detail: String
)

expect class StrataDriverFactory {
    fun createDriver(): SqlDriver
    fun verifyIntegrity(driver: SqlDriver): DatabaseIntegrityReport
}
