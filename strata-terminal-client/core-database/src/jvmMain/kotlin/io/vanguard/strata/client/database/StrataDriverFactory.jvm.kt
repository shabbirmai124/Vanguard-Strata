package io.vanguard.strata.client.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.vanguard.strata.db.StrataDatabase
import java.util.Properties

actual class StrataDriverFactory(
    private val jdbcUrl: String = JdbcSqliteDriver.IN_MEMORY
) {
    actual fun createDriver(): SqlDriver {
        val properties = Properties().apply {
            put("foreign_keys", "true")
        }
        val driver = JdbcSqliteDriver(jdbcUrl, properties)
        val currentVersion = queryUserVersion(driver)
        if (currentVersion == 0L) {
            StrataDatabase.Schema.create(driver)
            driver.execute(null, "PRAGMA user_version = ${StrataDatabase.Schema.version}", 0)
        } else if (currentVersion < StrataDatabase.Schema.version) {
            StrataDatabase.Schema.migrate(driver, currentVersion, StrataDatabase.Schema.version)
            driver.execute(null, "PRAGMA user_version = ${StrataDatabase.Schema.version}", 0)
        }
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        return driver
    }

    actual fun verifyIntegrity(driver: SqlDriver): DatabaseIntegrityReport {
        val quickCheck = driver.executeQuery(
            identifier = null,
            sql = "PRAGMA quick_check",
            mapper = { cursor ->
                val result = if (cursor.next().value) cursor.getString(0) else "unknown"
                QueryResult.Value(result)
            },
            parameters = 0
        ).value
        val fkViolationCount = driver.executeQuery(
            identifier = null,
            sql = "PRAGMA foreign_key_check",
            mapper = { cursor ->
                var count = 0
                while (cursor.next().value) {
                    count++
                }
                QueryResult.Value(count)
            },
            parameters = 0
        ).value
        return DatabaseIntegrityReport(
            integrityOk = quickCheck.equals("ok", ignoreCase = true),
            foreignKeysValid = fkViolationCount == 0,
            detail = "quick_check=$quickCheck foreign_key_violations=$fkViolationCount"
        )
    }

    private fun queryUserVersion(driver: SqlDriver): Long = driver.executeQuery(
        identifier = null,
        sql = "PRAGMA user_version",
        mapper = { cursor ->
            val v = if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L
            QueryResult.Value(v)
        },
        parameters = 0
    ).value
}
