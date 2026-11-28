package io.vanguard.strata.server.db

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.server.config.ServerConfig
import kotlinx.coroutines.Dispatchers
import org.jetbrains.exposed.sql.Database
import org.jetbrains.exposed.sql.transactions.experimental.newSuspendedTransaction
import java.io.Closeable

/**
 * Manages HikariCP JDBC pooling, JetBrains Exposed binding, and startup pure-Kotlin migrations.
 */
class DatabaseFactory(
    config: ServerConfig,
    private val clock: StrataClock
) : Closeable {
    val dataSource: HikariDataSource
    val database: Database

    init {
        val hikariConfig = HikariConfig().apply {
            jdbcUrl = config.jdbcUrl
            username = config.dbUser
            password = config.dbPassword
            driverClassName = config.dbDriver
            maximumPoolSize = MAX_POOL_SIZE
            minimumIdle = MIN_IDLE
            isAutoCommit = false
            transactionIsolation = "TRANSACTION_REPEATABLE_READ"
            validate()
        }
        dataSource = HikariDataSource(hikariConfig)
        database = Database.connect(dataSource)
    }

    var appliedMigrationsCount: Int = 0
        private set

    fun migrateSchema() {
        appliedMigrationsCount = SchemaMigrationRunner(database, clock).migrate()
    }

    suspend fun isReady(): Boolean = newSuspendedTransaction(Dispatchers.IO, db = database) {
        var healthy = false
        exec("SELECT 1") { rs ->
            healthy = rs.next()
        }
        healthy
    }

    override fun close() {
        if (!dataSource.isClosed) {
            dataSource.close()
        }
    }

    companion object {
        private const val MAX_POOL_SIZE = 10
        private const val MIN_IDLE = 2
    }
}

internal suspend fun <T> dbQuery(
    database: Database,
    isolation: Int? = null,
    block: () -> T
): T = if (isolation == null) {
    newSuspendedTransaction(Dispatchers.IO, db = database) { block() }
} else {
    newSuspendedTransaction(Dispatchers.IO, db = database, transactionIsolation = isolation) { block() }
}
