package io.vanguard.strata.client.network

import io.ktor.client.HttpClient
import io.ktor.client.call.body
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpSend
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.ResponseException
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.plugin
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.forms.InputProvider
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.encodedPath
import io.ktor.serialization.kotlinx.json.json
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.contracts.ApiErrorResponse
import io.vanguard.strata.contracts.ApiRoutes
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.ConflictResponse
import io.vanguard.strata.contracts.CreateStructureRequest
import io.vanguard.strata.contracts.DemoSessionRequest
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LoginRequest
import io.vanguard.strata.contracts.LogoutRequest
import io.vanguard.strata.contracts.MediaUploadReceipt
import io.vanguard.strata.contracts.RefreshTokenRequest
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.TelemetryEnvelope
import io.vanguard.strata.contracts.UserRole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import okio.IOException

interface StrataRemoteApi {
    suspend fun login(email: String, password: String): StrataResult<AuthTokens, StrataError>
    suspend fun launchDemoSession(role: UserRole): StrataResult<AuthTokens, StrataError>
    suspend fun logout(refreshToken: String): StrataResult<Unit, StrataError>
    suspend fun fetchStructures(
        modifiedSinceEpoch: Long? = null,
        region: String? = null
    ): StrataResult<List<StructureSummary>, StrataError>
    suspend fun createStructure(request: CreateStructureRequest): StrataResult<StructureSummary, StrataError>
    suspend fun uploadMediaFile(
        localFilePath: String,
        expectedSha256: String
    ): StrataResult<MediaUploadReceipt, StrataError>
    suspend fun syncLedgerRecord(
        record: InspectionLedgerRecord
    ): StrataResult<InspectionLedgerRecord, StrataError>
    suspend fun fetchChainForStructure(
        structureId: String
    ): StrataResult<List<InspectionLedgerRecord>, StrataError>
    fun observeCommandStream(
        structureIdFilter: String? = null,
        regionFilter: String? = null
    ): Flow<TelemetryEnvelope>
}

class KtorStrataRemoteApi(
    private val baseUrl: String,
    private val credentialStore: CredentialStore,
    private val fileStreamer: LocalFileStreamer,
    private val json: Json,
    engineFactory: () -> HttpClientEngine = ::createPlatformHttpEngine
) : StrataRemoteApi {
    private val normalizedBaseUrl = baseUrl.trimEnd('/')

    private val authClient: HttpClient = HttpClient(engineFactory()) {
        install(ContentNegotiation) { json(json) }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = SOCKET_TIMEOUT_MS
        }
    }

    val tokenRefresher: SingleFlightTokenRefresher = SingleFlightTokenRefresher(credentialStore) { refreshToken ->
        performTokenRefresh(refreshToken)
    }

    private val apiClient: HttpClient = HttpClient(engineFactory()) {
        install(ContentNegotiation) { json(json) }
        install(WebSockets) {
            pingIntervalMillis = WS_PING_INTERVAL_MS
        }
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MS
            requestTimeoutMillis = REQUEST_TIMEOUT_MS
            socketTimeoutMillis = SOCKET_TIMEOUT_MS
        }
        install(Logging) {
            level = LogLevel.INFO
            logger = object : Logger {
                override fun log(message: String) = Unit
            }
        }
    }.apply {
        plugin(HttpSend).intercept { request ->
            val path = request.url.encodedPath
            if (isUnauthenticatedPath(path)) {
                return@intercept execute(request)
            }
            val initialToken = tokenRefresher.currentAccessToken()
            if (!initialToken.isNullOrBlank()) {
                request.headers.remove(HttpHeaders.Authorization)
                request.headers.append(HttpHeaders.Authorization, "Bearer $initialToken")
            }
            val firstCall = execute(request)
            if (firstCall.response.status != HttpStatusCode.Unauthorized) {
                return@intercept firstCall
            }
            when (val refreshed = tokenRefresher.refreshIfNeeded(initialToken)) {
                is StrataResult.Success -> {
                    val retryBuilder = HttpRequestBuilder().takeFrom(request)
                    retryBuilder.headers.remove(HttpHeaders.Authorization)
                    retryBuilder.headers.append(HttpHeaders.Authorization, "Bearer ${refreshed.data.accessToken}")
                    execute(retryBuilder)
                }
                is StrataResult.Failure -> firstCall
            }
        }
    }

    override suspend fun login(email: String, password: String): StrataResult<AuthTokens, StrataError> =
        safeHttpCall {
            val response = authClient.post("$normalizedBaseUrl${ApiRoutes.AUTH_LOGIN}") {
                contentType(ContentType.Application.Json)
                setBody(LoginRequest(email, password))
            }
            decodeSuccessOrError<AuthTokens>(response).also { result ->
                if (result is StrataResult.Success) {
                    credentialStore.saveTokens(result.data)
                }
            }
        }

    override suspend fun launchDemoSession(role: UserRole): StrataResult<AuthTokens, StrataError> =
        safeHttpCall {
            val response = authClient.post("$normalizedBaseUrl${ApiRoutes.AUTH_DEMO_SESSION}") {
                contentType(ContentType.Application.Json)
                setBody(DemoSessionRequest(role))
            }
            decodeSuccessOrError<AuthTokens>(response).also { result ->
                if (result is StrataResult.Success) {
                    credentialStore.saveTokens(result.data)
                }
            }
        }

    override suspend fun logout(refreshToken: String): StrataResult<Unit, StrataError> =
        safeHttpCall {
            val response = authClient.post("$normalizedBaseUrl${ApiRoutes.AUTH_LOGOUT}") {
                contentType(ContentType.Application.Json)
                setBody(LogoutRequest(refreshToken))
            }
            if (response.status.value in HTTP_SUCCESS_MIN..HTTP_SUCCESS_MAX) {
                StrataResult.Success(Unit)
            } else {
                StrataResult.Failure(StrataError.ServerFailure(response.status.value, "HTTP ${response.status.value}"))
            }
        }

    override suspend fun fetchStructures(
        modifiedSinceEpoch: Long?,
        region: String?
    ): StrataResult<List<StructureSummary>, StrataError> = safeHttpCall {
        val response = apiClient.get("$normalizedBaseUrl${ApiRoutes.STRUCTURES}") {
            if (modifiedSinceEpoch != null) {
                parameter(ApiRoutes.QUERY_MODIFIED_SINCE_EPOCH, modifiedSinceEpoch)
            }
            if (!region.isNullOrBlank()) {
                parameter(ApiRoutes.QUERY_REGION, region)
            }
        }
        decodeSuccessOrError(response)
    }

    override suspend fun createStructure(
        request: CreateStructureRequest
    ): StrataResult<StructureSummary, StrataError> = safeHttpCall {
        val response = apiClient.post("$normalizedBaseUrl${ApiRoutes.STRUCTURES}") {
            contentType(ContentType.Application.Json)
            setBody(request)
        }
        decodeSuccessOrError(response)
    }

    override suspend fun uploadMediaFile(
        localFilePath: String,
        expectedSha256: String
    ): StrataResult<MediaUploadReceipt, StrataError> = safeHttpCall {
        val byteSize = fileStreamer.fileSize(localFilePath)
        val response = apiClient.submitFormWithBinaryData(
            url = "$normalizedBaseUrl${ApiRoutes.MEDIA_UPLOAD}",
            formData = formData {
                append(
                    key = "file",
                    value = InputProvider(size = byteSize.takeIf { it > 0L }) {
                        fileStreamer.openInput(localFilePath)
                    },
                    headers = Headers.build {
                        append(
                            HttpHeaders.ContentDisposition,
                            "filename=\"${expectedSha256.take(SHORT_SHA_PREFIX_LEN)}.jpg\""
                        )
                        append(HttpHeaders.ContentType, ContentType.Image.JPEG.toString())
                    }
                )
            }
        ) {
            header(ApiRoutes.HEADER_CONTENT_SHA256, expectedSha256)
        }
        decodeSuccessOrError(response)
    }

    override suspend fun syncLedgerRecord(
        record: InspectionLedgerRecord
    ): StrataResult<InspectionLedgerRecord, StrataError> = safeHttpCall {
        val response = apiClient.post("$normalizedBaseUrl${ApiRoutes.LEDGER_SYNC}") {
            contentType(ContentType.Application.Json)
            setBody(record)
        }
        decodeSuccessOrError(response)
    }

    override suspend fun fetchChainForStructure(
        structureId: String
    ): StrataResult<List<InspectionLedgerRecord>, StrataError> = safeHttpCall {
        val response = apiClient.get("$normalizedBaseUrl${ApiRoutes.ledgerChain(structureId)}")
        decodeSuccessOrError(response)
    }

    override fun observeCommandStream(
        structureIdFilter: String?,
        regionFilter: String?
    ): Flow<TelemetryEnvelope> = flow {
        val wsBase = normalizedBaseUrl
            .replaceFirst("https://", "wss://")
            .replaceFirst("http://", "ws://")

        while (true) {
            val token = tokenRefresher.currentAccessToken()
            if (token.isNullOrBlank()) {
                delay(WS_RECONNECT_DELAY_MS)
                continue
            }
            runWebSocketAttempt(wsBase, token, structureIdFilter, regionFilter)
            delay(WS_RECONNECT_DELAY_MS)
        }
    }

    private suspend fun FlowCollector<TelemetryEnvelope>.runWebSocketAttempt(
        wsBase: String,
        token: String,
        structureIdFilter: String?,
        regionFilter: String?
    ) {
        try {
            streamWebSocketSession(wsBase, token, structureIdFilter, regionFilter)
        } catch (ex: CancellationException) {
            throw ex
        } catch (ex: IOException) {
            println("telemetry ws disconnected: ${ex.message ?: "io error"}")
        } catch (ex: HttpRequestTimeoutException) {
            println("telemetry ws timeout: ${ex.message ?: "request timeout"}")
        } catch (ex: ConnectTimeoutException) {
            println("telemetry ws connect timeout: ${ex.message ?: "connect timeout"}")
        } catch (ex: SocketTimeoutException) {
            println("telemetry ws socket timeout: ${ex.message ?: "socket timeout"}")
        } catch (ex: ResponseException) {
            println("telemetry ws handshake rejected: ${ex.response.status}")
        } catch (ex: IllegalStateException) {
            println("telemetry ws unavailable: ${ex.message ?: "illegal state"}")
        }
    }

    private suspend fun FlowCollector<TelemetryEnvelope>.streamWebSocketSession(
        wsBase: String,
        token: String,
        structureIdFilter: String?,
        regionFilter: String?
    ) {
        apiClient.webSocket(
            urlString = "$wsBase${ApiRoutes.COMMAND_STREAM_WS}",
            request = {
                header(HttpHeaders.Authorization, "Bearer $token")
                if (!structureIdFilter.isNullOrBlank()) {
                    parameter(ApiRoutes.QUERY_STRUCTURE_ID, structureIdFilter)
                }
                if (!regionFilter.isNullOrBlank()) {
                    parameter(ApiRoutes.QUERY_REGION, regionFilter)
                }
            }
        ) {
            for (frame in incoming) {
                if (frame is Frame.Text) {
                    val envelope = runCatching {
                        json.decodeFromString<TelemetryEnvelope>(frame.readText())
                    }.getOrNull()
                    if (envelope != null) {
                        emit(envelope)
                    }
                }
            }
        }
    }

    private suspend fun performTokenRefresh(refreshToken: String): StrataResult<AuthTokens, StrataError> =
        safeHttpCall {
            val response = authClient.post("$normalizedBaseUrl${ApiRoutes.AUTH_REFRESH}") {
                contentType(ContentType.Application.Json)
                setBody(RefreshTokenRequest(refreshToken))
            }
            decodeSuccessOrError(response)
        }

    private suspend inline fun <reified T> decodeSuccessOrError(
        response: HttpResponse
    ): StrataResult<T, StrataError> {
        val status = response.status
        return when {
            status.value in HTTP_SUCCESS_MIN..HTTP_SUCCESS_MAX -> StrataResult.Success(response.body<T>())
            status == HttpStatusCode.Conflict -> {
                val conflict = response.body<ConflictResponse>()
                StrataResult.Failure(StrataError.Conflict(conflict.message, conflict.serverRecord))
            }
            status == HttpStatusCode.Unauthorized -> {
                val err = runCatching { response.body<ApiErrorResponse>() }.getOrNull()
                StrataResult.Failure(
                    StrataError.Unauthorized(
                        message = err?.message ?: "Unauthorized",
                        familyRevoked = err?.code == "TOKEN_FAMILY_REVOKED"
                    )
                )
            }
            status == HttpStatusCode.Forbidden -> {
                val err = runCatching { response.body<ApiErrorResponse>() }.getOrNull()
                StrataResult.Failure(
                    StrataError.Forbidden(UserRole.SUPERVISOR, err?.message ?: "Forbidden")
                )
            }
            status == HttpStatusCode.UnprocessableEntity -> {
                val err = runCatching { response.body<ApiErrorResponse>() }.getOrNull()
                StrataResult.Failure(
                    StrataError.Validation(err?.code ?: "payload", err?.message ?: "Rejected payload")
                )
            }
            else -> {
                val err = runCatching { response.body<ApiErrorResponse>() }.getOrNull()
                StrataResult.Failure(
                    StrataError.ServerFailure(status.value, err?.message ?: "HTTP ${status.value}")
                )
            }
        }
    }

    private suspend fun <T> safeHttpCall(
        block: suspend () -> StrataResult<T, StrataError>
    ): StrataResult<T, StrataError> = try {
        block()
    } catch (ex: CancellationException) {
        throw ex
    } catch (ex: HttpRequestTimeoutException) {
        StrataResult.Failure(StrataError.NetworkUnavailable(ex.message ?: "request timeout"))
    } catch (ex: ConnectTimeoutException) {
        StrataResult.Failure(StrataError.NetworkUnavailable(ex.message ?: "connect timeout"))
    } catch (ex: SocketTimeoutException) {
        StrataResult.Failure(StrataError.NetworkUnavailable(ex.message ?: "socket timeout"))
    } catch (ex: IOException) {
        StrataResult.Failure(StrataError.NetworkUnavailable(ex.message ?: "network unreachable"))
    } catch (ex: SerializationException) {
        StrataResult.Failure(StrataError.Validation("json", ex.message ?: "malformed json"))
    }

    private fun isUnauthenticatedPath(path: String): Boolean =
        path.endsWith(ApiRoutes.AUTH_LOGIN) ||
            path.endsWith(ApiRoutes.AUTH_REFRESH) ||
            path.endsWith(ApiRoutes.AUTH_DEMO_SESSION) ||
            path.endsWith(ApiRoutes.AUTH_LOGOUT)

    companion object {
        private const val CONNECT_TIMEOUT_MS = 10_000L
        private const val REQUEST_TIMEOUT_MS = 30_000L
        private const val SOCKET_TIMEOUT_MS = 30_000L
        private const val WS_PING_INTERVAL_MS = 15_000L
        private const val WS_RECONNECT_DELAY_MS = 3_000L
        private const val HTTP_SUCCESS_MIN = 200
        private const val HTTP_SUCCESS_MAX = 299
        private const val SHORT_SHA_PREFIX_LEN = 12
    }
}
