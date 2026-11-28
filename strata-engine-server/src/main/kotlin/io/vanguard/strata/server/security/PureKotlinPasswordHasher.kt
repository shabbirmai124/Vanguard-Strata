package io.vanguard.strata.server.security

import okio.ByteString
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import java.security.SecureRandom

private data class ParsedPasswordHash(
    val iterations: Int,
    val salt: ByteString,
    val digest: ByteString
)

/**
 * Pure Kotlin PBKDF2-HMAC-SHA256 password hashing engine powered by Okio HMAC-SHA256.
 */
class PureKotlinPasswordHasher(
    private val iterations: Int = DEFAULT_ITERATIONS
) {
    private val secureRandom = SecureRandom()

    fun hashPassword(rawPassword: String): String {
        val salt = ByteArray(SALT_BYTES)
        secureRandom.nextBytes(salt)
        val saltByteString = salt.toByteString(0, salt.size)
        val derived = derivePbkdf2HmacSha256(
            password = rawPassword.encodeUtf8(),
            salt = saltByteString,
            iterations = iterations
        )
        return "$SCHEME$$iterations$${saltByteString.hex()}$${derived.hex()}"
    }

    fun verifyPassword(rawPassword: String, encodedHash: String): Boolean {
        val parsed = parseEncodedHash(encodedHash) ?: return false
        val actualDerived = derivePbkdf2HmacSha256(
            password = rawPassword.encodeUtf8(),
            salt = parsed.salt,
            iterations = parsed.iterations
        )
        return constantTimeEquals(parsed.digest.toByteArray(), actualDerived.toByteArray())
    }

    private fun parseEncodedHash(encodedHash: String): ParsedPasswordHash? {
        val parts = encodedHash.split('$')
        if (parts.size != EXPECTED_PARTS || parts[SCHEME_INDEX] != SCHEME) {
            return null
        }
        val parsedIterations = parts[ITERATIONS_INDEX].toIntOrNull()
        val salt = runCatching { parts[SALT_INDEX].decodeHex() }.getOrNull()
        val digest = runCatching { parts[DIGEST_INDEX].decodeHex() }.getOrNull()
        return if (parsedIterations != null && salt != null && digest != null) {
            ParsedPasswordHash(parsedIterations, salt, digest)
        } else {
            null
        }
    }

    private fun derivePbkdf2HmacSha256(
        password: ByteString,
        salt: ByteString,
        iterations: Int
    ): ByteString {
        val blockIndex = ByteArray(INT_BYTES).apply { this[INT_BYTES - 1] = 1 }
        val initialInput = ByteArray(salt.size + INT_BYTES).apply {
            salt.toByteArray().copyInto(this, destinationOffset = 0)
            blockIndex.copyInto(this, destinationOffset = salt.size)
        }
        var u = initialInput.toByteString(0, initialInput.size).hmacSha256(password)
        val acc = u.toByteArray()
        for (round in 2..iterations) {
            u = u.hmacSha256(password)
            val uBytes = u.toByteArray()
            for (idx in acc.indices) {
                acc[idx] = (acc[idx].toInt() xor uBytes[idx].toInt()).toByte()
            }
        }
        return acc.toByteString(0, acc.size)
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
        private const val SCHEME = "pbkdf2-sha256"
        private const val DEFAULT_ITERATIONS = 10_000
        private const val SALT_BYTES = 16
        private const val INT_BYTES = 4
        private const val EXPECTED_PARTS = 4
        private const val SCHEME_INDEX = 0
        private const val ITERATIONS_INDEX = 1
        private const val SALT_INDEX = 2
        private const val DIGEST_INDEX = 3
    }
}
