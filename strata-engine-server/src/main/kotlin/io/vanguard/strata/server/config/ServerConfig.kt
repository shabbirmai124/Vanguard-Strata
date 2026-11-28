package io.vanguard.strata.server.config

/**
 * Runtime configuration for the Vanguard Strata Ktor server, loaded from environment variables
 * with zero-config embedded PostgreSQL-mode defaults for instant local development.
 */
data class ServerConfig(
    val port: Int,
    val jdbcUrl: String,
    val dbUser: String,
    val dbPassword: String,
    val dbDriver: String,
    val jwtSecret: String,
    val jwtIssuer: String,
    val jwtAudience: String,
    val mediaStorageDir: String,
    val accessTokenTtlMillis: Long = DEFAULT_ACCESS_TTL_MS,
    val refreshTokenTtlMillis: Long = DEFAULT_REFRESH_TTL_MS
) {
    companion object {
        private const val DEFAULT_PORT = 8080
        private const val DEFAULT_ACCESS_TTL_MS = 15L * 60L * 1000L
        private const val DEFAULT_REFRESH_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        private const val DEFAULT_H2_URL =
            "jdbc:h2:file:./strata-local-db;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH"

        fun fromEnvironment(env: Map<String, String> = System.getenv()): ServerConfig {
            val port = env["STRATA_PORT"]?.toIntOrNull()
                ?: env["DEFAULT_APP_PORT"]?.toIntOrNull()
                ?: env["PORT"]?.toIntOrNull()
                ?: DEFAULT_PORT
            val jdbcUrl = env["STRATA_DB_URL"]?.takeIf { it.isNotBlank() } ?: DEFAULT_H2_URL
            val isPostgres = jdbcUrl.startsWith("jdbc:postgresql:")
            val defaultUser = if (isPostgres) "strata" else "sa"
            val defaultPassword = if (isPostgres) "strata" else ""
            val driver = if (isPostgres) "org.postgresql.Driver" else "org.h2.Driver"

            return ServerConfig(
                port = port,
                jdbcUrl = jdbcUrl,
                dbUser = env["STRATA_DB_USER"] ?: defaultUser,
                dbPassword = env["STRATA_DB_PASSWORD"] ?: defaultPassword,
                dbDriver = driver,
                jwtSecret = env["STRATA_JWT_SECRET"]
                    ?: "vanguard-strata-dev-hmac-secret-2026-change-in-prod",
                jwtIssuer = env["STRATA_JWT_ISSUER"] ?: "io.vanguard.strata.server",
                jwtAudience = env["STRATA_JWT_AUDIENCE"] ?: "io.vanguard.strata.terminals",
                mediaStorageDir = env["STRATA_MEDIA_DIR"] ?: "./strata-media"
            )
        }
    }
}
