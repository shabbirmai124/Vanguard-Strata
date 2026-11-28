package io.vanguard.strata.contracts

import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class LedgerHasherTest {
    private val samplePhotoHash = "a".repeat(LedgerHasher.SHA256_HEX_LENGTH)
    private val samplePinA = DefectPin(
        pinId = "pin-alpha",
        pinNumber = 1,
        normalizedX = 0.2500f,
        normalizedY = 0.7500f,
        crackWidthMm = 2.40,
        tiltAngleDegrees = 1.85,
        peakVibrationHz = 41.20,
        photoSha256 = samplePhotoHash,
        markupAnnotations = listOf(
            VectorMarkupAnnotation.CircleHighlight(0.25f, 0.75f, 0.08f)
        ),
        notes = "Hairline shear crack at abutment pier"
    )
    private val samplePinB = DefectPin(
        pinId = "pin-beta",
        pinNumber = 2,
        normalizedX = 0.6250f,
        normalizedY = 0.3125f,
        crackWidthMm = 0.85,
        tiltAngleDegrees = 0.40,
        peakVibrationHz = 12.10,
        photoSha256 = "b".repeat(LedgerHasher.SHA256_HEX_LENGTH),
        notes = "Spalling along expansion joint"
    )

    private fun buildRecord(
        recordId: String = "rec-001",
        version: Long = 1L,
        latitude: Double = 37.774929,
        longitude: Double = -122.419416,
        pins: List<DefectPin> = listOf(samplePinA, samplePinB),
        previousHash: String = LedgerHasher.GENESIS_HASH
    ): InspectionLedgerRecord {
        val answers = listOf(
            ChecklistAnswer.NumericAnswer("q_spall_depth", 14.5),
            ChecklistAnswer.BooleanAnswer("q_evacuate", flagged = false)
        )
        val hash = LedgerHasher.computeHash(
            recordId = recordId,
            structureId = "struct-bridge-04",
            inspectorId = "insp-101",
            version = version,
            clientCapturedAtEpochMillis = 1_764_316_800_000L,
            latitude = latitude,
            longitude = longitude,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = answers,
            pins = pins,
            previousRecordHash = previousHash
        )
        return InspectionLedgerRecord(
            recordId = recordId,
            structureId = "struct-bridge-04",
            inspectorId = "insp-101",
            inspectorName = "Eng. Maya Lin",
            version = version,
            clientCapturedAtEpochMillis = 1_764_316_800_000L,
            latitude = latitude,
            longitude = longitude,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = answers,
            pins = pins,
            previousRecordHash = previousHash,
            recordHash = hash
        )
    }

    @Test
    fun `genesis record produces 64-char sha256 and passes integrity check`() {
        val record = buildRecord()
        assertEquals(LedgerHasher.SHA256_HEX_LENGTH, record.recordHash.length)
        assertEquals(LedgerHasher.GENESIS_HASH, record.previousRecordHash)
        assertTrue(LedgerHasher.verifyIntegrity(record))
    }

    @Test
    fun `swapping defect pin order yields identical hash`() {
        val forward = buildRecord(pins = listOf(samplePinA, samplePinB))
        val reversed = buildRecord(pins = listOf(samplePinB, samplePinA))
        assertEquals(forward.recordHash, reversed.recordHash)
        assertTrue(LedgerHasher.verifyIntegrity(reversed))
    }

    @Test
    fun `single character note alteration invalidates signature`() {
        val valid = buildRecord()
        val tamperedPin = samplePinA.copy(notes = "Hairline shear crack at abutment pieX")
        val tampered = valid.copy(pins = listOf(tamperedPin, samplePinB))
        assertFalse(LedgerHasher.verifyIntegrity(tampered))
    }

    @Test
    fun `0_000001 coordinate shift invalidates signature`() {
        val valid = buildRecord(latitude = 37.774929)
        val shifted = valid.copy(latitude = 37.774930)
        assertFalse(LedgerHasher.verifyIntegrity(shifted))
    }

    @Test
    fun `delimiter injection inside notes cannot collide`() {
        val recA = buildRecord(
            pins = listOf(samplePinA.copy(notes = "A|B"), samplePinB.copy(notes = "C"))
        )
        val recB = buildRecord(
            pins = listOf(samplePinA.copy(notes = "A"), samplePinB.copy(notes = "B|C"))
        )
        assertNotEquals(recA.recordHash, recB.recordHash)
    }

    @Test
    fun `verifyChain detects broken link or middle block tampering`() {
        val block1 = buildRecord(recordId = "rec-1", version = 1L, previousHash = LedgerHasher.GENESIS_HASH)
        val block2 = buildRecord(recordId = "rec-2", version = 2L, previousHash = block1.recordHash)
        val block3 = buildRecord(recordId = "rec-3", version = 3L, previousHash = block2.recordHash)

        val validReport = LedgerHasher.verifyChain("struct-bridge-04", listOf(block1, block2, block3))
        assertTrue(validReport.allValid)
        assertEquals(3, validReport.verifiedBlocks)

        val tamperedBlock2 = block2.copy(severity = SeverityLevel.CRITICAL_HAZARD)
        val brokenReport = LedgerHasher.verifyChain(
            "struct-bridge-04",
            listOf(block1, tamperedBlock2, block3)
        )
        assertFalse(brokenReport.allValid)
        assertFalse(brokenReport.blockResults[1].hashValid)
    }

    @Test
    fun `negative zero coordinate normalizes identically to positive zero`() {
        assertEquals("0.000000", LedgerHasher.formatFixed(-0.0000001, 6))
        assertEquals("-122.419416", LedgerHasher.formatFixed(-122.419416, 6))
    }

    @Test
    fun `streaming source sha256 matches byte array sha256`() {
        val payload = ByteArray(20_000) { index -> (index % 251).toByte() }
        val buffer = Buffer().write(payload)
        assertEquals(
            LedgerHasher.computeBytesSha256(payload),
            LedgerHasher.computeSourceSha256(buffer)
        )
    }
}
