package io.vanguard.strata.field

import io.vanguard.strata.contracts.AuthTokens
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.StructureSummary
import io.vanguard.strata.contracts.UserProfile
import io.vanguard.strata.contracts.UserRole
import kotlinx.serialization.Serializable

/**
 * Bundled realistic civil infrastructure fallback data used when a recruiter tests the APK
 * offline without running a local or cloud backend instance.
 */
object OfflineDemoSeed {
    private const val DEMO_TOKEN_EXPIRY_MS = 9_999_999_999_000L
    private const val DEFAULT_UPDATED_AT_MS = 1_764_316_000_000L
    private const val COMPETING_SPALLING_MM = 26.5
    private const val COMPETING_TIME_OFFSET_MS = 12_000L

    fun demoInspectorTokens(): AuthTokens = AuthTokens(
        accessToken = "offline-sandbox-jwt",
        refreshToken = "offline-sandbox-refresh",
        accessTokenExpiresAtEpochMillis = DEMO_TOKEN_EXPIRY_MS,
        user = UserProfile(
            userId = "user-inspector-demo",
            email = "inspector@vanguard-strata.io",
            fullName = "Eng. Tariq Rahman (Offline Sandbox)",
            role = UserRole.INSPECTOR
        )
    )

    fun demoSupervisorTokens(): AuthTokens = AuthTokens(
        accessToken = "offline-supervisor-jwt",
        refreshToken = "offline-supervisor-refresh",
        accessTokenExpiresAtEpochMillis = DEMO_TOKEN_EXPIRY_MS,
        user = UserProfile(
            userId = "user-supervisor-demo",
            email = "supervisor@vanguard-strata.io",
            fullName = "Chief Eng. Nadia Karim (Sandbox)",
            role = UserRole.SUPERVISOR
        )
    )

    fun defaultStructures(): List<StructureSummary> = listOf(
        StructureSummary(
            structureId = "struct-br-204",
            structureCode = "BR-204",
            title = "Padma Approach Viaduct — Pier Cap P14",
            category = StructureCategory.VIADUCT,
            region = "SOUTH-CORRIDOR",
            centerLatitude = 23.467500,
            centerLongitude = 90.261800,
            blueprintAssetUrl = "blueprint://br-204-pier-cap-p14",
            checklistSchema = viaductSchema(),
            authoritativeVersion = 1L,
            latestRecordHash = LedgerHasher.GENESIS_HASH,
            updatedAtEpochMillis = DEFAULT_UPDATED_AT_MS
        ),
        StructureSummary(
            structureId = "struct-tn-09",
            structureCode = "TN-09",
            title = "Karnaphuli Bored Tunnel — Liner Ring #412",
            category = StructureCategory.TUNNEL,
            region = "ESTUARY-WEST",
            centerLatitude = 22.238900,
            centerLongitude = 91.812400,
            blueprintAssetUrl = "blueprint://tn-09-liner-ring-412",
            checklistSchema = tunnelSchema(),
            authoritativeVersion = 0L,
            latestRecordHash = LedgerHasher.GENESIS_HASH,
            updatedAtEpochMillis = DEFAULT_UPDATED_AT_MS
        ),
        StructureSummary(
            structureId = "struct-br-118",
            structureCode = "BR-118",
            title = "Jamuna Box-Girder Span — Bearing Seat S07",
            category = StructureCategory.BRIDGE,
            region = "NORTH-SPAN",
            centerLatitude = 24.399700,
            centerLongitude = 89.776400,
            blueprintAssetUrl = "blueprint://br-118-bearing-seat-s07",
            checklistSchema = viaductSchema(),
            authoritativeVersion = 0L,
            latestRecordHash = LedgerHasher.GENESIS_HASH,
            updatedAtEpochMillis = DEFAULT_UPDATED_AT_MS
        )
    )

    fun sampleHistoricalPins(structureId: String): List<DefectPin> = when (structureId) {
        "struct-br-204" -> listOf(
            DefectPin(
                pinId = "hist-br204-01",
                pinNumber = 1,
                normalizedX = 0.29f,
                normalizedY = 0.44f,
                crackWidthMm = 0.35,
                tiltAngleDegrees = 0.42,
                peakVibrationHz = 18.4,
                photoSha256 = "a".repeat(LedgerHasher.SHA256_HEX_LENGTH),
                notes = "Flexural hairline cracking (0.35 mm) with calcium carbonate efflorescence on soffit"
            )
        )
        "struct-tn-09" -> listOf(
            DefectPin(
                pinId = "hist-tn09-01",
                pinNumber = 1,
                normalizedX = 0.56f,
                normalizedY = 0.32f,
                crackWidthMm = 1.15,
                tiltAngleDegrees = 0.18,
                peakVibrationHz = 11.2,
                photoSha256 = "b".repeat(LedgerHasher.SHA256_HEX_LENGTH),
                notes = "Segment joint groundwater seepage (4.2 L/min) at ring #412 crown gasket"
            )
        )
        else -> emptyList()
    }

    fun syntheticServerCompetingRecord(local: InspectionLedgerRecord): InspectionLedgerRecord {
        val bumpedVersion = local.version + 1L
        val colleaguePin = DefectPin(
            pinId = "pin-colleague-99",
            pinNumber = 99,
            normalizedX = 0.72f,
            normalizedY = 0.36f,
            crackWidthMm = 2.85,
            tiltAngleDegrees = 1.95,
            peakVibrationHz = 44.10,
            photoSha256 = "e".repeat(LedgerHasher.SHA256_HEX_LENGTH),
            notes = "Diagonal shear delamination at abutment rocker bearing seat (logged by Eng. Arif)"
        )
        val mergedAnswers = local.checklistAnswers.ifEmpty {
            listOf(
                ChecklistAnswer.NumericAnswer("spalling_depth_mm", COMPETING_SPALLING_MM),
                ChecklistAnswer.OptionAnswer("corrosion_grade", "CS3-Poor")
            )
        }
        val competingCapturedAt = local.clientCapturedAtEpochMillis + COMPETING_TIME_OFFSET_MS
        val hash = LedgerHasher.computeHash(
            recordId = "rec-remote-conflict-${local.structureId}",
            structureId = local.structureId,
            inspectorId = "insp-colleague-02",
            version = bumpedVersion,
            clientCapturedAtEpochMillis = competingCapturedAt,
            latitude = local.latitude,
            longitude = local.longitude,
            severity = SeverityLevel.CRITICAL_HAZARD,
            checklistAnswers = mergedAnswers,
            pins = listOf(colleaguePin),
            previousRecordHash = local.previousRecordHash
        )
        return local.copy(
            recordId = "rec-remote-conflict-${local.structureId}",
            inspectorId = "insp-colleague-02",
            inspectorName = "Eng. Arif Chowdhury",
            version = bumpedVersion,
            clientCapturedAtEpochMillis = competingCapturedAt,
            severity = SeverityLevel.CRITICAL_HAZARD,
            checklistAnswers = mergedAnswers,
            pins = listOf(colleaguePin),
            recordHash = hash
        )
    }

    private fun viaductSchema(): List<ChecklistFieldSchema> = listOf(
        ChecklistFieldSchema.SliderField(
            fieldId = "spalling_depth_mm",
            label = "Soffit Cover Spalling Depth",
            required = true,
            minValue = 0f,
            maxValue = 100f,
            step = 0.5f,
            unitSuffix = "mm"
        ),
        ChecklistFieldSchema.SegmentedGradeField(
            fieldId = "corrosion_grade",
            label = "AASHTO Reinforcement Corrosion Grade",
            required = true,
            options = listOf("CS1-Good", "CS2-Fair", "CS3-Poor", "CS4-Severe")
        ),
        ChecklistFieldSchema.HazardToggleField(
            fieldId = "evacuation_hazard",
            label = "Immediate Live-Load Restriction",
            required = true,
            requireCommentWhenTrue = true
        ),
        ChecklistFieldSchema.TextNoteField(
            fieldId = "field_observations",
            label = "Structural Soffit & Bearing Notes",
            required = false,
            hint = "Note flexural hairline cracking, efflorescence, or bearing bulge"
        )
    )

    private fun tunnelSchema(): List<ChecklistFieldSchema> = listOf(
        ChecklistFieldSchema.SliderField(
            fieldId = "lining_seepage_lpm",
            label = "Segment Joint Groundwater Seepage",
            required = true,
            minValue = 0f,
            maxValue = 50f,
            step = 0.5f,
            unitSuffix = "L/min"
        ),
        ChecklistFieldSchema.SegmentedGradeField(
            fieldId = "lining_condition",
            label = "Precast Segment Ring Condition",
            required = true,
            options = listOf("CS1-Intact", "CS2-Hairline", "CS3-Leakage", "CS4-Spalled")
        ),
        ChecklistFieldSchema.HazardToggleField(
            fieldId = "evacuation_hazard",
            label = "Immediate Track Closure Required",
            required = true,
            requireCommentWhenTrue = true
        ),
        ChecklistFieldSchema.TextNoteField(
            fieldId = "field_observations",
            label = "Crown Convergence & Gasket Notes",
            required = false,
            hint = "Log segment lipping offset or EPDM gasket extrusion"
        )
    )
}

@Serializable
data class RecoveryDiagnosticsBundle(
    val generatedAtEpochMillis: Long,
    val detail: String
)
