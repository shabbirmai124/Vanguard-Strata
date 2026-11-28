package io.vanguard.strata.server.media

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.MediaUploadReceipt
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataError
import io.vanguard.strata.contracts.StrataResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.HashingSink
import okio.Path
import okio.Path.Companion.toPath
import okio.buffer
import java.util.UUID

/**
 * Streams defect photography in bounded 8 KB chunks via Okio while computing SHA-256 digests
 * incrementally and discarding corrupted or incomplete payloads inside finally cleanup blocks.
 */
class MediaStorageService(
    rootDirectory: String,
    private val clock: StrataClock,
    private val fileSystem: FileSystem = FileSystem.SYSTEM
) {
    private val rootPath: Path = rootDirectory.toPath()

    init {
        fileSystem.createDirectories(rootPath)
    }

    suspend fun ingestStream(
        channel: ByteReadChannel,
        expectedSha256: String
    ): StrataResult<MediaUploadReceipt, StrataError> = withContext(Dispatchers.IO) {
        val normalizedExpected = expectedSha256.trim().lowercase()
        if (!HEX_64_REGEX.matches(normalizedExpected)) {
            return@withContext StrataResult.Failure(
                StrataError.MediaIntegrity(
                    photoSha256 = expectedSha256,
                    message = "Missing or malformed X-Content-SHA256 header."
                )
            )
        }

        val tempPath = rootPath / "upload-${UUID.randomUUID()}.tmp"
        val finalPath = assetPathFor(normalizedExpected)
        var committed = false
        try {
            val (actualHash, byteCount) = streamAndHashToDisk(channel, tempPath)
            if (actualHash != normalizedExpected) {
                return@withContext StrataResult.Failure(
                    StrataError.MediaIntegrity(
                        photoSha256 = normalizedExpected,
                        message = "Uploaded media SHA-256 ($actualHash) mismatches expected $normalizedExpected."
                    )
                )
            }
            if (!fileSystem.exists(finalPath)) {
                fileSystem.atomicMove(tempPath, finalPath)
            } else {
                fileSystem.delete(tempPath, mustExist = false)
            }
            committed = true
            StrataResult.Success(
                MediaUploadReceipt(
                    mediaId = normalizedExpected,
                    photoSha256 = normalizedExpected,
                    byteSize = byteCount,
                    storageUrl = "/api/v1/media/$normalizedExpected.jpg",
                    uploadedAtEpochMillis = clock.nowEpochMillis()
                )
            )
        } finally {
            if (!committed) {
                fileSystem.delete(tempPath, mustExist = false)
            }
        }
    }

    suspend fun verifyStoredMedia(photoSha256: String): Boolean = withContext(Dispatchers.IO) {
        val normalized = photoSha256.trim().lowercase()
        if (!HEX_64_REGEX.matches(normalized)) {
            return@withContext false
        }
        val target = assetPathFor(normalized)
        if (!fileSystem.exists(target)) {
            return@withContext false
        }
        val computed = fileSystem.source(target).buffer().use { buffered ->
            LedgerHasher.computeSourceSha256(buffered)
        }
        computed == normalized
    }

    suspend fun readVerifiedMediaBytes(photoSha256: String): ByteArray? = withContext(Dispatchers.IO) {
        val normalized = photoSha256.trim().lowercase().removeSuffix(".jpg")
        if (!HEX_64_REGEX.matches(normalized)) {
            return@withContext null
        }
        val target = assetPathFor(normalized)
        if (!fileSystem.exists(target)) {
            return@withContext null
        }
        val bytes = fileSystem.source(target).buffer().use { it.readByteArray() }
        if (LedgerHasher.computeBytesSha256(bytes) == normalized) bytes else null
    }

    fun assetPathString(photoSha256: String): String = assetPathFor(photoSha256.lowercase()).toString()

    private fun assetPathFor(sha256: String): Path = rootPath / "$sha256.jpg"

    private suspend fun streamAndHashToDisk(
        channel: ByteReadChannel,
        destination: Path
    ): Pair<String, Long> {
        val fileSink = fileSystem.sink(destination)
        val hashingSink = HashingSink.sha256(fileSink)
        val bufferedSink = hashingSink.buffer()
        val ioBuffer = ByteArray(CHUNK_SIZE_BYTES)
        var totalBytes = 0L
        bufferedSink.use { sink ->
            val okioBuffer = Buffer()
            while (true) {
                val bytesRead = channel.readAvailable(ioBuffer, 0, ioBuffer.size)
                if (bytesRead <= 0) {
                    break
                }
                okioBuffer.write(ioBuffer, 0, bytesRead)
                sink.write(okioBuffer, bytesRead.toLong())
                totalBytes += bytesRead
            }
            sink.flush()
        }
        return hashingSink.hash.hex() to totalBytes
    }

    companion object {
        private const val CHUNK_SIZE_BYTES = 8_192
        private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")
    }
}
