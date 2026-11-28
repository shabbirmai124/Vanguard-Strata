package io.vanguard.strata.contracts

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class InspectionValidatorTest {
    private val validHash = "c".repeat(LedgerHasher.SHA256_HEX_LENGTH)

    @Test
    fun `valid email and password pass domain checks`() {
        assertIs<StrataResult.Success<String>>(InspectionValidator.validateEmail("inspector@vanguard-strata.io"))
        assertIs<StrataResult.Success<String>>(InspectionValidator.validatePassword("StrataField#2026"))
    }

    @Test
    fun `invalid email and short password fail cleanly`() {
        assertIs<StrataResult.Failure<StrataError.Validation>>(InspectionValidator.validateEmail("bad-email"))
        assertIs<StrataResult.Failure<StrataError.Validation>>(InspectionValidator.validatePassword("short"))
    }

    @Test
    fun `pin outside normalized bounds fails validation`() {
        val outOfBoundsPin = DefectPin(
            pinId = "p1",
            pinNumber = 1,
            normalizedX = 1.05f,
            normalizedY = 0.5f,
            crackWidthMm = 1.2,
            tiltAngleDegrees = 0.5,
            peakVibrationHz = 5.0,
            photoSha256 = validHash,
            notes = "Edge overflow"
        )
        val result = InspectionValidator.validatePin(outOfBoundsPin)
        assertIs<StrataResult.Failure<StrataError.Validation>>(result)
        assertEquals("coordinates", result.error.field)
    }

    @Test
    fun `hazard toggle without mandatory comment fails checklist validation`() {
        val schema = listOf(
            ChecklistFieldSchema.HazardToggleField(
                fieldId = "evac",
                label = "Immediate Closure Required",
                required = true,
                requireCommentWhenTrue = true
            )
        )
        val answers = listOf(ChecklistAnswer.BooleanAnswer("evac", flagged = true, conditionalComment = "  "))
        val hash = LedgerHasher.computeHash(
            recordId = "r1",
            structureId = "s1",
            inspectorId = "i1",
            version = 1L,
            clientCapturedAtEpochMillis = 1_000L,
            latitude = 10.0,
            longitude = 20.0,
            severity = SeverityLevel.CRITICAL_HAZARD,
            checklistAnswers = answers,
            pins = emptyList(),
            previousRecordHash = LedgerHasher.GENESIS_HASH
        )
        val record = InspectionLedgerRecord(
            recordId = "r1",
            structureId = "s1",
            inspectorId = "i1",
            inspectorName = "Tester",
            version = 1L,
            clientCapturedAtEpochMillis = 1_000L,
            latitude = 10.0,
            longitude = 20.0,
            severity = SeverityLevel.CRITICAL_HAZARD,
            checklistAnswers = answers,
            pins = emptyList(),
            previousRecordHash = LedgerHasher.GENESIS_HASH,
            recordHash = hash
        )
        val validation = InspectionValidator.validateRecord(record, schema)
        assertIs<StrataResult.Failure<StrataError.Validation>>(validation)
        assertEquals("evac", validation.error.field)
    }

    @Test
    fun `monotonic clock prevents backward time travel on wall clock skew`() {
        var fakeElapsed = 100L
        val tracker = MonotonicEpochTracker(
            anchorEpochMillis = 1_764_316_800_000L,
            anchorElapsedMillis = 100L,
            monotonicClock = MonotonicClock { fakeElapsed }
        )
        assertEquals(1_764_316_800_000L, tracker.nowEpochMillis())
        fakeElapsed = 500L
        assertEquals(1_764_316_800_400L, tracker.nowEpochMillis())
        fakeElapsed = 200L
        assertEquals(1_764_316_800_400L, tracker.nowEpochMillis())
    }

    @Test
    fun `result combinators transform and propagate errors cleanly`() {
        val ok: StrataResult<Int, StrataError.Validation> = StrataResult.Success(21)
        val doubled = ok.map { it * 2 }
        assertEquals(42, doubled.getOrNull())

        val err: StrataResult<Int, StrataError.Validation> =
            StrataResult.Failure(StrataError.Validation("id", "missing"))
        assertNull(err.map { it * 2 }.getOrNull())
    }
}
