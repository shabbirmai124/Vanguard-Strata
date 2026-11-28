package io.vanguard.strata.client.network

import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single-flight Mutex gate preventing concurrent HTTP 401 failures from triggering duplicate
 * refresh token rotations (which would trigger server token-family reuse revocation).
 */
class SingleFlightTokenRefresher(
    private val credentialStore: CredentialStore,
    private val refreshCall: suspend (refreshToken: String) -> StrataResult<AuthTokens, StrataError>
) {
    private val mutex = Mutex()
    private val _sessionExpiredEvents = MutableSharedFlow<String>(extraBufferCapacity = EVENT_BUFFER)
    val sessionExpiredEvents: SharedFlow<String> = _sessionExpiredEvents.asSharedFlow()

    suspend fun currentAccessToken(): String? =
        (credentialStore.readTokens() as? StrataResult.Success)?.data?.accessToken

    suspend fun refreshIfNeeded(failedAccessToken: String?): StrataResult<AuthTokens, StrataError> =
        mutex.withLock {
            val currentResult = credentialStore.readTokens()
            val stored = when (currentResult) {
                is StrataResult.Success -> currentResult.data
                is StrataResult.Failure -> return@withLock currentResult
            } ?: return@withLock StrataResult.Failure(
                StrataError.Unauthorized("No stored session tokens available.")
            )

            // Another coroutine already completed token refresh while this caller waited on mutex.
            if (failedAccessToken != null && stored.accessToken != failedAccessToken) {
                return@withLock StrataResult.Success(stored)
            }

            return@withLock when (val refreshed = refreshCall(stored.refreshToken)) {
                is StrataResult.Success -> {
                    credentialStore.saveTokens(refreshed.data)
                    refreshed
                }
                is StrataResult.Failure -> {
                    if (refreshed.error is StrataError.Unauthorized) {
                        credentialStore.clearTokens()
                        _sessionExpiredEvents.tryEmit(refreshed.error.message)
                    }
                    refreshed
                }
            }
        }

    companion object {
        private const val EVENT_BUFFER = 8
    }
}
