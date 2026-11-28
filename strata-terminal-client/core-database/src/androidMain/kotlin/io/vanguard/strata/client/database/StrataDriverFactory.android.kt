package io.vanguard.strata.client.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.vanguard.strata.db.StrataDatabase

actual class StrataDriverFactory(
    private val context: Context,
    private val dbName: String = "vanguard_strata.db"
) {
    actual fun createDriver(): SqlDriver = AndroidSqliteDriver(
        schema = StrataDatabase.Schema,
        context = context,
        name = dbName,
        callback = object : AndroidSqliteDriver.Callback(StrataDatabase.Schema) {
            override fun onOpen(db: SupportSQLiteDatabase) {
                db.setForeignKeyConstraintsEnabled(true)
            }
        }
    )

    actual fun verifyIntegrity(driver: SqlDriver): DatabaseIntegrityReport {
        val quickCheck = driver.executeQuery(
            identifier = null,
            sql = "PRAGMA quick_check",
            mapper = { cursor ->
                val result = if (cursor.next().value) cursor.getString(0) else "unknown"
                app.cash.sqldelight.db.QueryResult.Value(result)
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
                app.cash.sqldelight.db.QueryResult.Value(count)
            },
            parameters = 0
        ).value
        val ok = quickCheck.equals("ok", ignoreCase = true) && fkViolationCount == 0
        return DatabaseIntegrityReport(
            integrityOk = quickCheck.equals("ok", ignoreCase = true),
            foreignKeysValid = fkViolationCount == 0,
            detail = "quick_check=$quickCheck foreign_key_violations=$fkViolationCount"
        )
    }
}
