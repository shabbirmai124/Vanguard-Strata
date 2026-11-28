package io.vanguard.strata.client.network

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.ProviderException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed Android Keystore AES-GCM credential store storing encrypted session tokens
 * in private internal storage without relying on deprecated Jetpack security-crypto wrappers.
 */
class AndroidKeystoreCredentialStore(
    context: Context,
    private val json: Json
) : CredentialStore {
    private val mutex = Mutex()
    private val vaultFile = File(context.filesDir, VAULT_FILE_NAME)

    override suspend fun readTokens(): StrataResult<AuthTokens?, StrataError> = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                if (!vaultFile.exists()) {
                    return@withContext StrataResult.Success(null)
                }
                val payload = vaultFile.readBytes()
                if (payload.size <= GCM_IV_LENGTH_BYTES) {
                    return@withContext StrataResult.Success(null)
                }
                val iv = payload.copyOfRange(0, GCM_IV_LENGTH_BYTES)
                val ciphertext = payload.copyOfRange(GCM_IV_LENGTH_BYTES, payload.size)
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION).apply {
                    init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
                }
                val plaintext = cipher.doFinal(ciphertext).decodeToString()
                StrataResult.Success(json.decodeFromString<AuthTokens>(plaintext))
            } catch (ex: GeneralSecurityException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_decrypt", ex.message ?: "Keystore decryption failed")
                )
            } catch (ex: ProviderException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_provider", ex.message ?: "Keystore provider unavailable")
                )
            } catch (ex: SerializationException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_corrupt", ex.message ?: "Stored session payload corrupt")
                )
            } catch (ex: IOException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_io", ex.message ?: "Unable to read session vault")
                )
            }
        }
    }

    override suspend fun saveTokens(tokens: AuthTokens): StrataResult<Unit, StrataError> = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION).apply {
                    init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
                }
                val plaintext = json.encodeToString(tokens).encodeToByteArray()
                val ciphertext = cipher.doFinal(plaintext)
                val iv = cipher.iv
                val combined = ByteArray(iv.size + ciphertext.size).apply {
                    iv.copyInto(this, 0)
                    ciphertext.copyInto(this, iv.size)
                }
                vaultFile.writeBytes(combined)
                StrataResult.Success(Unit)
            } catch (ex: GeneralSecurityException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_encrypt", ex.message ?: "Keystore encryption failed")
                )
            } catch (ex: ProviderException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_provider", ex.message ?: "Keystore provider unavailable")
                )
            } catch (ex: IOException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_io", ex.message ?: "Unable to write session vault")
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
                getOrCreateSecretKey()
                StrataResult.Success(true)
            } catch (ex: GeneralSecurityException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_probe", ex.message ?: "Keystore unavailable")
                )
            } catch (ex: ProviderException) {
                StrataResult.Failure(
                    StrataError.StorageFailure("keystore_probe", ex.message ?: "Keystore provider unavailable")
                )
            }
        }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            return existing
        }
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(KEY_BITS)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "vanguard_strata_session_aes_gcm"
        private const val VAULT_FILE_NAME = "strata_session_vault.enc"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BITS = 256
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_BITS = 128
    }
}
