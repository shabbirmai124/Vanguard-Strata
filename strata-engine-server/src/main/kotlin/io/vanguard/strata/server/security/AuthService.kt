package io.vanguard.strata.server.security

import io.vanguard.strata.contracts.AuditEventType
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.UserProfile
import io.vanguard.strata.contracts.UserRole
import io.vanguard.strata.server.config.ServerConfig
import io.vanguard.strata.server.db.StoredRefreshToken
import io.vanguard.strata.server.db.StrataRepositories
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.ByteString.Companion.encodeUtf8
import java.security.SecureRandom
import java.util.UUID
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

@Serializable
data class JwtHeader(
    val alg: String = "HS256",
    val typ: String = "JWT"
)

@Serializable
data class JwtClaims(
    val iss: String,
    val aud: String,
    val sub: String,
    val email: String,
    val fullName: String,
    val role: UserRole,
    val iat: Long,
    val exp: Long
)

data class StrataPrincipal(
    val userId: String,
    val email: String,
    val fullName: String,
    val role: UserRole
)

/**
 * Pure Kotlin HS256 JWT + opaque refresh token service with token-family reuse theft revocation.
 */
@OptIn(ExperimentalEncodingApi::class)
class AuthService(
    private val config: ServerConfig,
    private val repositories: StrataRepositories,
    private val passwordHasher: PureKotlinPasswordHasher,
    private val clock: StrataClock,
    private val json: Json
) {
    private val signingKey = config.jwtSecret.encodeUtf8()
    private val secureRandom = SecureRandom()
    private val urlEncoder = Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT)

    suspend fun login(email: String, rawPassword: String): StrataResult<AuthTokens, StrataError> {
        val user = repositories.findUserByEmail(email)
            ?: return StrataResult.Failure(StrataError.Unauthorized("Invalid credentials."))
        if (!user.isActive || !passwordHasher.verifyPassword(rawPassword, user.passwordHash)) {
            return StrataResult.Failure(StrataError.Unauthorized("Invalid credentials."))
        }
        val familyId = "fam-${UUID.randomUUID()}"
        val tokens = issueTokenPair(user.profile, familyId = familyId, generation = 1, previousTokenId = null)
        return StrataResult.Success(tokens)
    }

    suspend fun provisionDemoSession(role: UserRole): StrataResult<AuthTokens, StrataError> {
        val email = when (role) {
            UserRole.INSPECTOR -> DEMO_INSPECTOR_EMAIL
            UserRole.SUPERVISOR -> DEMO_SUPERVISOR_EMAIL
        }
        val userId = when (role) {
            UserRole.INSPECTOR -> DEMO_INSPECTOR_ID
            UserRole.SUPERVISOR -> DEMO_SUPERVISOR_ID
        }
        val fullName = when (role) {
            UserRole.INSPECTOR -> "Eng. Tariq Rahman (Sandbox)"
            UserRole.SUPERVISOR -> "Chief Eng. Nadia Karim (Sandbox)"
        }
        val profile = repositories.createUserIfMissing(
            userId = userId,
            email = email,
            passwordHash = passwordHasher.hashPassword(DEMO_DEFAULT_PASSWORD),
            fullName = fullName,
            role = role
        )
        repositories.logAuditEvent(
            actorId = profile.userId,
            eventType = AuditEventType.DEMO_SESSION_PROVISIONED,
            metadata = mapOf("role" to role.name, "email" to profile.email)
        )
        val familyId = "fam-demo-${UUID.randomUUID()}"
        return StrataResult.Success(
            issueTokenPair(profile, familyId = familyId, generation = 1, previousTokenId = null)
        )
    }

    suspend fun refresh(rawRefreshToken: String): StrataResult<AuthTokens, StrataError> {
        val tokenHash = LedgerHasher.computeBytesSha256(rawRefreshToken.encodeToByteArray())
        val stored = repositories.findRefreshTokenByHash(tokenHash)
        val validationError = validateStoredTokenForRefresh(stored)
        if (validationError != null) {
            return StrataResult.Failure(validationError)
        }
        val validStored = checkNotNull(stored)
        val user = repositories.findUserById(validStored.userId)
        val accountInvalid = user == null || !user.isActive
        return if (accountInvalid) {
            StrataResult.Failure(StrataError.Unauthorized("Account unavailable or disabled."))
        } else {
            val rotated = issueTokenPair(
                user = user.profile,
                familyId = validStored.familyId,
                generation = validStored.generation + 1,
                previousTokenId = validStored.tokenId
            )
            StrataResult.Success(rotated)
        }
    }

    private suspend fun validateStoredTokenForRefresh(stored: StoredRefreshToken?): StrataError.Unauthorized? {
        if (stored == null) {
            return StrataError.Unauthorized("Refresh token not recognized.")
        }
        if (stored.revoked) {
            return StrataError.Unauthorized("Session family has been revoked.", familyRevoked = true)
        }
        if (stored.consumedAtEpochMillis != null) {
            repositories.revokeTokenFamily(stored.familyId)
            repositories.logAuditEvent(
                actorId = stored.userId,
                eventType = AuditEventType.TOKEN_FAMILY_REVOKED,
                metadata = mapOf("familyId" to stored.familyId, "reusedTokenId" to stored.tokenId)
            )
            return StrataError.Unauthorized(
                "Refresh token reuse detected. Entire session family revoked.",
                familyRevoked = true
            )
        }
        return if (clock.nowEpochMillis() > stored.expiresAtEpochMillis) {
            StrataError.Unauthorized("Refresh token expired.")
        } else {
            null
        }
    }

    suspend fun logout(rawRefreshToken: String) {
        val tokenHash = LedgerHasher.computeBytesSha256(rawRefreshToken.encodeToByteArray())
        val stored = repositories.findRefreshTokenByHash(tokenHash) ?: return
        repositories.revokeTokenFamily(stored.familyId)
    }

    fun verifyAccessToken(token: String): StrataPrincipal? {
        val segments = token.split('.')
        val signatureValid = segments.size == JWT_PARTS && verifyHmacSignature(segments[0], segments[1], segments[2])
        if (!signatureValid) {
            return null
        }
        val claims = decodeJwtClaims(segments[1]) ?: return null
        val nowSeconds = clock.nowEpochMillis() / MILLIS_PER_SECOND
        val claimsValid = claims.iss == config.jwtIssuer &&
            claims.aud == config.jwtAudience &&
            nowSeconds < claims.exp
        return if (claimsValid) {
            StrataPrincipal(
                userId = claims.sub,
                email = claims.email,
                fullName = claims.fullName,
                role = claims.role
            )
        } else {
            null
        }
    }

    private fun verifyHmacSignature(header: String, payload: String, signature: String): Boolean {
        val signingInput = "$header.$payload"
        val expectedSig = urlEncoder.encode(signingInput.encodeUtf8().hmacSha256(signingKey).toByteArray())
        return constantTimeEquals(expectedSig.encodeToByteArray(), signature.encodeToByteArray())
    }

    private fun decodeJwtClaims(payloadSegment: String): JwtClaims? =
        runCatching {
            val claimsJson = urlEncoder.decode(payloadSegment).decodeToString()
            json.decodeFromString<JwtClaims>(claimsJson)
        }.getOrNull()

    private suspend fun issueTokenPair(
        user: UserProfile,
        familyId: String,
        generation: Int,
        previousTokenId: String?
    ): AuthTokens {
        val nowMs = clock.nowEpochMillis()
        val accessExpiresMs = nowMs + config.accessTokenTtlMillis
        val claims = JwtClaims(
            iss = config.jwtIssuer,
            aud = config.jwtAudience,
            sub = user.userId,
            email = user.email,
            fullName = user.fullName,
            role = user.role,
            iat = nowMs / MILLIS_PER_SECOND,
            exp = accessExpiresMs / MILLIS_PER_SECOND
        )
        val headerSegment = urlEncoder.encode(json.encodeToString(JwtHeader()).encodeToByteArray())
        val payloadSegment = urlEncoder.encode(json.encodeToString(claims).encodeToByteArray())
        val signingInput = "$headerSegment.$payloadSegment"
        val signature = urlEncoder.encode(signingInput.encodeUtf8().hmacSha256(signingKey).toByteArray())
        val accessToken = "$signingInput.$signature"

        val rawRefresh = generateOpaqueToken()
        val refreshRecord = StoredRefreshToken(
            tokenId = "rt-${UUID.randomUUID()}",
            userId = user.userId,
            tokenHash = LedgerHasher.computeBytesSha256(rawRefresh.encodeToByteArray()),
            familyId = familyId,
            generation = generation,
            expiresAtEpochMillis = nowMs + config.refreshTokenTtlMillis,
            consumedAtEpochMillis = null,
            revoked = false
        )
        if (previousTokenId == null) {
            repositories.insertRefreshToken(refreshRecord)
        } else {
            repositories.markTokenConsumedAndInsertReplacement(previousTokenId, refreshRecord)
        }

        return AuthTokens(
            accessToken = accessToken,
            refreshToken = rawRefresh,
            accessTokenExpiresAtEpochMillis = accessExpiresMs,
            user = user
        )
    }

    private fun generateOpaqueToken(): String {
        val bytes = ByteArray(OPAQUE_TOKEN_BYTES)
        secureRandom.nextBytes(bytes)
        return urlEncoder.encode(bytes)
    }

    private fun constantTimeEquals(left: ByteArray, right: ByteArray): Boolean {
        if (left.size != right.size) {
            return false
        }
        var diff = 0
        for (i in left.indices) {
            diff = diff or (left[i].toInt() xor right[i].toInt())
        }
        return diff == 0
    }

    companion object {
        const val DEMO_INSPECTOR_ID = "user-inspector-demo"
        const val DEMO_SUPERVISOR_ID = "user-supervisor-demo"
        const val DEMO_INSPECTOR_EMAIL = "inspector@vanguard-strata.io"
        const val DEMO_SUPERVISOR_EMAIL = "supervisor@vanguard-strata.io"
        const val DEMO_DEFAULT_PASSWORD = "StrataField#2026"
        private const val OPAQUE_TOKEN_BYTES = 48
        private const val JWT_PARTS = 3
        private const val MILLIS_PER_SECOND = 1_000L
    }
}
