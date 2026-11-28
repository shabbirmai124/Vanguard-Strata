package io.vanguard.strata.contracts

/**
 * Centralized API endpoint paths and protocol headers shared between Ktor client and server.
 */
object ApiRoutes {
    const val AUTH_LOGIN = "/api/v1/auth/login"
    const val AUTH_REFRESH = "/api/v1/auth/refresh"
    const val AUTH_DEMO_SESSION = "/api/v1/auth/demo-session"
    const val AUTH_LOGOUT = "/api/v1/auth/logout"

    const val STRUCTURES = "/api/v1/structures"
    const val MEDIA_UPLOAD = "/api/v1/media/upload"
    const val MEDIA_DOWNLOAD_TEMPLATE = "/api/v1/media/{filename}"
    const val LEDGER_SYNC = "/api/v1/ledger/sync"
    const val LEDGER_CHAIN_TEMPLATE = "/api/v1/ledger/{structureId}/chain"
    const val COMMAND_STREAM_WS = "/ws/v1/command-stream"

    const val HEALTH_LIVE = "/health/live"
    const val HEALTH_READY = "/health/ready"

    const val HEADER_CONTENT_SHA256 = "X-Content-SHA256"
    const val HEADER_REQUEST_ID = "X-Request-Id"
    const val QUERY_MODIFIED_SINCE_EPOCH = "modifiedSinceEpoch"
    const val QUERY_REGION = "region"
    const val QUERY_STRUCTURE_ID = "structureId"

    fun ledgerChain(structureId: String): String = "/api/v1/ledger/$structureId/chain"
    fun mediaDownload(filename: String): String = "/api/v1/media/$filename"
}
