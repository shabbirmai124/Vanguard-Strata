package io.vanguard.strata.client.network

import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Desktop JVM AES-256-GCM encrypted credential store scoped to the local user's home directory.
 */
class DesktopEncryptedCredentialStore(
    private val json: Json,
    private val storageDir: File = File(System.getProperty("user.home"), ".vanguard-strata")
) : CredentialStore {
    private val mutex = Mutex()
    private val keyFile = File(storageDir, "vault.key")
    private val vaultFile = File(storageDir, "session_vault.enc")
    private val secureRandom = SecureRandom()

    override suspend fun readTokens(): StrataResult<AuthTokens?, StrataError> = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                if (!vaultFile.exists()) {
                    return@withContext StrataResult.Success(null)
                }
                val payload = vaultFile.readBytes()
                if (payload.size <= GCM_IV_BYTES) {
                    return@withContext StrataResult.Success(null)
                }
                val iv = payload.copyOfRange(0, GCM_IV_BYTES)
                val ciphertext = payload.copyOfRange(GCM_IV_BYTES, payload.size)
                val cipher = Cipher.getInstance(CIPHER_TRANSFORM).apply {
                    init(Cipher.DECRYPT_MODE, loadOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
                }
                val plaintext = cipher.doFinal(ciphertext).decodeToString()
                StrataResult.Success(json.decodeFromString<AuthTokens>(plaintext))
            } catch (ex: GeneralSecurityException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("desktop_vault_decrypt", ex.message ?: "Vault decryption failed")
                )
            }
        }
    }

    override suspend fun saveTokens(tokens: AuthTokens): StrataResult<Unit, StrataError> = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                storageDir.mkdirs()
                val iv = ByteArray(GCM_IV_BYTES).also(secureRandom::nextBytes)
                val cipher = Cipher.getInstance(CIPHER_TRANSFORM).apply {
                    init(Cipher.ENCRYPT_MODE, loadOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
                }
                val encrypted = cipher.doFinal(json.encodeToString(tokens).encodeToByteArray())
                val combined = ByteArray(iv.size + encrypted.size).apply {
                    iv.copyInto(this, 0)
                    encrypted.copyInto(this, iv.size)
                }
                vaultFile.writeBytes(combined)
                restrictFilePermissions(vaultFile)
                StrataResult.Success(Unit)
            } catch (ex: GeneralSecurityException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("desktop_vault_encrypt", ex.message ?: "Vault encryption failed")
                )
            }
        }
    }

    override suspend fun clearTokens(): StrataResult<Unit, StrataError> = mutex.withLock {
        withContext(Dispatchers.IO) {
            if (vaultFile.exists()) {
                vaultFile.delete()
            }
            StrataResult.Success(Unit)
        }
    }

    override suspend fun verifyHardwareBackedIntegrity(): StrataResult<Boolean, StrataError> =
        withContext(Dispatchers.IO) {
            try {
                storageDir.mkdirs()
                loadOrCreateKey()
                StrataResult.Success(true)
            } catch (ex: GeneralSecurityException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("desktop_vault_probe", ex.message ?: "Vault initialization failed")
                )
            }
        }

    private fun loadOrCreateKey(): SecretKey {
        if (keyFile.exists()) {
            val raw = keyFile.readBytes()
            if (raw.size == AES_KEY_BYTES) {
                return SecretKeySpec(raw, ALGORITHM_AES)
            }
        }
        storageDir.mkdirs()
        val key = KeyGenerator.getInstance(ALGORITHM_AES).run {
            init(KEY_BITS, secureRandom)
            generateKey()
        }
        keyFile.writeBytes(key.encoded)
        restrictFilePermissions(keyFile)
        return key
    }

    private fun restrictFilePermissions(file: File) {
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
    }

    companion object {
        private const val ALGORITHM_AES = "AES"
        private const val CIPHER_TRANSFORM = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val AES_KEY_BYTES = 32
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
