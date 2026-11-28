package io.vanguard.strata.contracts

import okio.BufferedSource
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString
import okio.HashingSink
import okio.blackholeSink
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Deterministic pure-Kotlin SHA-256 hash-chain engine shared across mobile, desktop, and Ktor server.
 */
object LedgerHasher {
    const val SHA256_HEX_LENGTH = 64
    val GENESIS_HASH: String = "0".repeat(SHA256_HEX_LENGTH)

    private const val COORD_DECIMALS = 6
    private const val NORM_DECIMALS = 4
    private const val METRIC_DECIMALS = 2
    private const val STREAM_BUFFER_BYTES = 8_192L
    private const val DECIMAL_BASE = 10.0

    fun computeHash(
        recordId: String,
        structureId: String,
        inspectorId: String,
        version: Long,
        clientCapturedAtEpochMillis: Long,
        latitude: Double,
        longitude: Double,
        severity: SeverityLevel,
        checklistAnswers: List<ChecklistAnswer>,
        pins: List<DefectPin>,
        previousRecordHash: String
    ): String {
        val canonicalPayload = buildCanonicalPayload(
            recordId = recordId,
            structureId = structureId,
            inspectorId = inspectorId,
            version = version,
            clientCapturedAtEpochMillis = clientCapturedAtEpochMillis,
            latitude = latitude,
            longitude = longitude,
            severity = severity,
            checklistAnswers = checklistAnswers,
            pins = pins,
            previousRecordHash = previousRecordHash
        )
        return canonicalPayload.encodeUtf8().sha256().hex()
    }

    fun buildCanonicalPayload(
        recordId: String,
        structureId: String,
        inspectorId: String,
        version: Long,
        clientCapturedAtEpochMillis: Long,
        latitude: Double,
        longitude: Double,
        severity: SeverityLevel,
        checklistAnswers: List<ChecklistAnswer>,
        pins: List<DefectPin>,
        previousRecordHash: String
    ): String {
        val canonicalAnswers = checklistAnswers
            .sortedBy { it.questionId }
            .joinToString(separator = ";") { answer ->
                "${lengthPrefixed(answer.questionId)}=${answer.canonicalValue()}"
            }

        val canonicalPins = pins
            .sortedBy { it.pinId }
            .joinToString(separator = ";") { pin -> canonicalPinSegment(pin) }

        return listOf(
            lengthPrefixed(recordId),
            lengthPrefixed(structureId),
            lengthPrefixed(inspectorId),
            version.toString(),
            clientCapturedAtEpochMillis.toString(),
            formatFixed(latitude, COORD_DECIMALS),
            formatFixed(longitude, COORD_DECIMALS),
            severity.name,
            lengthPrefixed(canonicalAnswers),
            lengthPrefixed(canonicalPins),
            previousRecordHash.lowercase()
        ).joinToString(separator = "|")
    }

    fun verifyIntegrity(record: InspectionLedgerRecord): Boolean {
        val expected = computeHash(
            recordId = record.recordId,
            structureId = record.structureId,
            inspectorId = record.inspectorId,
            version = record.version,
            clientCapturedAtEpochMillis = record.clientCapturedAtEpochMillis,
            latitude = record.latitude,
            longitude = record.longitude,
            severity = record.severity,
            checklistAnswers = record.checklistAnswers,
            pins = record.pins,
            previousRecordHash = record.previousRecordHash
        )
        return expected == record.recordHash
    }

    fun verifyChain(
        structureId: String,
        orderedRecords: List<InspectionLedgerRecord>
    ): ChainAuditReport {
        var expectedPrevHash = GENESIS_HASH
        val results = orderedRecords.map { record ->
            val recomputed = computeHash(
                recordId = record.recordId,
                structureId = record.structureId,
                inspectorId = record.inspectorId,
                version = record.version,
                clientCapturedAtEpochMillis = record.clientCapturedAtEpochMillis,
                latitude = record.latitude,
                longitude = record.longitude,
                severity = record.severity,
                checklistAnswers = record.checklistAnswers,
                pins = record.pins,
                previousRecordHash = record.previousRecordHash
            )
            val hashMatches = recomputed == record.recordHash
            val linkMatches = record.previousRecordHash == expectedPrevHash
            expectedPrevHash = record.recordHash
            ChainBlockAuditResult(
                recordId = record.recordId,
                version = record.version,
                previousRecordHash = record.previousRecordHash,
                expectedPreviousHash = expectedPrevHashSnapshot(orderedRecords, record),
                recordHash = record.recordHash,
                recomputedHash = recomputed,
                hashValid = hashMatches,
                chainLinkValid = linkMatches
            )
        }
        val verifiedCount = results.count { it.isValid }
        return ChainAuditReport(
            structureId = structureId,
            totalBlocks = results.size,
            verifiedBlocks = verifiedCount,
            allValid = verifiedCount == results.size,
            blockResults = results
        )
    }

    private fun expectedPrevHashSnapshot(
        orderedRecords: List<InspectionLedgerRecord>,
        current: InspectionLedgerRecord
    ): String {
        val index = orderedRecords.indexOf(current)
        return if (index <= 0) GENESIS_HASH else orderedRecords[index - 1].recordHash
    }

    fun computeBytesSha256(bytes: ByteArray): String =
        bytes.toByteString(0, bytes.size).sha256().hex()

    fun computeSourceSha256(source: BufferedSource): String {
        val hashingSink = HashingSink.sha256(blackholeSink())
        source.use { buffered ->
            val buffer = okio.Buffer()
            while (buffered.read(buffer, STREAM_BUFFER_BYTES) != -1L) {
                hashingSink.write(buffer, buffer.size)
            }
        }
        hashingSink.close()
        return hashingSink.hash.hex()
    }

    internal fun lengthPrefixed(value: String): String {
        val byteLen = value.encodeUtf8().size
        return "[$byteLen:$value]"
    }

    fun formatFixed(value: Double, decimals: Int): String {
        val factor = DECIMAL_BASE.pow(decimals)
        val scaled = (value * factor).roundToLong()
        if (scaled == 0L) {
            return "0.${"0".repeat(decimals)}"
        }
        val sign = if (scaled < 0L) "-" else ""
        val absScaled = abs(scaled)
        val divisor = factor.roundToLong()
        val wholePart = absScaled / divisor
        val fracPart = (absScaled % divisor).toString().padStart(decimals, '0')
        return "$sign$wholePart.$fracPart"
    }

    private fun canonicalPinSegment(pin: DefectPin): String {
        val canonicalMarkups = pin.markupAnnotations.joinToString(",") { annotation ->
            when (annotation) {
                is VectorMarkupAnnotation.CircleHighlight ->
                    "C:${formatFixed(annotation.centerX.toDouble(), NORM_DECIMALS)}:" +
                        "${formatFixed(annotation.centerY.toDouble(), NORM_DECIMALS)}:" +
                        formatFixed(annotation.radiusNormalized.toDouble(), NORM_DECIMALS)

                is VectorMarkupAnnotation.DirectionalArrow ->
                    "A:${formatFixed(annotation.startX.toDouble(), NORM_DECIMALS)}:" +
                        "${formatFixed(annotation.startY.toDouble(), NORM_DECIMALS)}:" +
                        "${formatFixed(annotation.endX.toDouble(), NORM_DECIMALS)}:" +
                        formatFixed(annotation.endY.toDouble(), NORM_DECIMALS)

                is VectorMarkupAnnotation.MillimeterCallout ->
                    "M:${formatFixed(annotation.anchorX.toDouble(), NORM_DECIMALS)}:" +
                        "${formatFixed(annotation.anchorY.toDouble(), NORM_DECIMALS)}:" +
                        lengthPrefixed(annotation.labelText)
            }
        }
        return listOf(
            lengthPrefixed(pin.pinId),
            pin.pinNumber.toString(),
            formatFixed(pin.normalizedX.toDouble(), NORM_DECIMALS),
            formatFixed(pin.normalizedY.toDouble(), NORM_DECIMALS),
            formatFixed(pin.crackWidthMm, METRIC_DECIMALS),
            formatFixed(pin.tiltAngleDegrees, METRIC_DECIMALS),
            formatFixed(pin.peakVibrationHz, METRIC_DECIMALS),
            pin.photoSha256.lowercase(),
            lengthPrefixed(canonicalMarkups),
            lengthPrefixed(pin.notes)
        ).joinToString(":")
    }
}
