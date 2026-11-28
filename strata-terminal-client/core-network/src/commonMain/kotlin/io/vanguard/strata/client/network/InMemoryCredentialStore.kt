package io.vanguard.strata.client.network

import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thread-safe in-memory credential store suitable for deterministic testing and ephemeral sessions.
 */
class InMemoryCredentialStore(
    initialTokens: AuthTokens? = null
) : CredentialStore {
    private val mutex = Mutex()
    private var stored: AuthTokens? = initialTokens

    override suspend fun readTokens(): StrataResult<AuthTokens?, StrataError> =
        mutex.withLock { StrataResult.Success(stored) }

    override suspend fun saveTokens(tokens: AuthTokens): StrataResult<Unit, StrataError> =
        mutex.withLock {
            stored = tokens
            StrataResult.Success(Unit)
        }

    override suspend fun clearTokens(): StrataResult<Unit, StrataError> =
        mutex.withLock {
            stored = null
            StrataResult.Success(Unit)
        }

    override suspend fun verifyHardwareBackedIntegrity(): StrataResult<Boolean, StrataError> =
        StrataResult.Success(true)
}
