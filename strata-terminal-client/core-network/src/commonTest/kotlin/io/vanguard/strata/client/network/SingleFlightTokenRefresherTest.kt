package io.vanguard.strata.client.network

import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.vanguard.strata.contracts.ApiRoutes
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.UserProfile
import io.vanguard.strata.contracts.UserRole
import io.ktor.utils.io.core.Input
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class SingleFlightTokenRefresherTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `four parallel 401 requests execute exactly one token refresh`() = runTest {
        val initialTokens = AuthTokens(
            accessToken = "expired-access-1",
            refreshToken = "refresh-1",
            accessTokenExpiresAtEpochMillis = 1_000L,
            user = UserProfile("u1", "inspector@vanguard-strata.io", "Eng. Tariq Rahman", UserRole.INSPECTOR)
        )
        val refreshedTokens = initialTokens.copy(
            accessToken = "fresh-access-2",
            refreshToken = "refresh-2",
            accessTokenExpiresAtEpochMillis = 99_000L
        )
        val store = InMemoryCredentialStore(initialTokens)

        var refreshCalls = 0
        val mockEngine = MockEngine { request ->
            val path = request.url.encodedPath
            when (path) {
                ApiRoutes.AUTH_REFRESH -> {
                    refreshCalls++
                    respond(
                        content = json.encodeToString(refreshedTokens),
                        status = HttpStatusCode.OK,
                        headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                    )
                }
                ApiRoutes.STRUCTURES -> {
                    val auth = request.headers[HttpHeaders.Authorization]
                    if (auth == "Bearer fresh-access-2") {
                        respond(
                            content = "[]",
                            status = HttpStatusCode.OK,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                        )
                    } else {
                        respond(
                            content = """{"code":"UNAUTHORIZED","message":"expired"}""",
                            status = HttpStatusCode.Unauthorized,
                            headers = headersOf(HttpHeaders.ContentType, ContentType.Application.Json.toString())
                        )
                    }
                }
                else -> respond("", HttpStatusCode.NotFound)
            }
        }

        val dummyStreamer = object : LocalFileStreamer {
            override fun openInput(path: String): Input = kotlinx.io.Buffer()
            override fun fileSize(path: String): Long = 0L
        }
        val api = KtorStrataRemoteApi(
            baseUrl = "http://localhost:8080",
            credentialStore = store,
            fileStreamer = dummyStreamer,
            json = json,
            engineFactory = { mockEngine }
        )

        val results = listOf(
            async { api.fetchStructures() },
            async { api.fetchStructures() },
            async { api.fetchStructures() },
            async { api.fetchStructures() }
        ).awaitAll()

        assertEquals(1, refreshCalls)
        results.forEach { assertIs<StrataResult.Success<*>>(it) }
        val latestStored = (store.readTokens() as StrataResult.Success).data
        assertEquals("fresh-access-2", latestStored?.accessToken)
    }

    @Test
    fun `token family revocation clears credential vault cleanly`() = runTest {
        val initialTokens = AuthTokens(
            accessToken = "expired",
            refreshToken = "stolen",
            accessTokenExpiresAtEpochMillis = 1_000L,
            user = UserProfile("u1", "inspector@vanguard-strata.io", "Eng. Tariq Rahman", UserRole.INSPECTOR)
        )
        val store = InMemoryCredentialStore(initialTokens)
        val refresher = SingleFlightTokenRefresher(store) {
            StrataResult.Failure(
                io.vanguard.strata.contracts.StrataError.Unauthorized("family revoked", familyRevoked = true)
            )
        }
        val result = refresher.refreshIfNeeded("expired")
        assertIs<StrataResult.Failure<*>>(result)
        assertNull((store.readTokens() as StrataResult.Success).data)
    }
}
