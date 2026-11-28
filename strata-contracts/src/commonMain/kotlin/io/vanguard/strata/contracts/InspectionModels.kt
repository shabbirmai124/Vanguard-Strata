package io.vanguard.strata.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class UserRole {
    INSPECTOR,
    SUPERVISOR
}

@Serializable
enum class StructureCategory {
    BRIDGE,
    TUNNEL,
    VIADUCT,
    DAM,
    HIGH_RISE
}

@Serializable
enum class SeverityLevel {
    LOW,
    MODERATE,
    CRITICAL_HAZARD
}

@Serializable
enum class SyncState {
    DRAFT,
    QUEUED_FOR_SYNC,
    UPLOADING_MEDIA,
    SYNCED,
    CONFLICT_DETECTED
}

@Serializable
enum class AuditEventType {
    SYNC_ACCEPTED,
    CONFLICT_REJECTED,
    HASH_TAMPER_BLOCKED,
    TOKEN_FAMILY_REVOKED,
    DEMO_SESSION_PROVISIONED,
    STRUCTURE_CREATED
}

@Serializable
sealed interface ChecklistFieldSchema {
    val fieldId: String
    val label: String
    val required: Boolean

    @Serializable
    @SerialName("slider")
    data class SliderField(
        override val fieldId: String,
        override val label: String,
        override val required: Boolean = true,
        val minValue: Float,
        val maxValue: Float,
        val step: Float,
        val unitSuffix: String
    ) : ChecklistFieldSchema

    @Serializable
    @SerialName("segmented")
    data class SegmentedGradeField(
        override val fieldId: String,
        override val label: String,
        override val required: Boolean = true,
        val options: List<String>
    ) : ChecklistFieldSchema

    @Serializable
    @SerialName("toggle")
    data class HazardToggleField(
        override val fieldId: String,
        override val label: String,
        override val required: Boolean = true,
        val requireCommentWhenTrue: Boolean = true
    ) : ChecklistFieldSchema

    @Serializable
    @SerialName("text")
    data class TextNoteField(
        override val fieldId: String,
        override val label: String,
        override val required: Boolean = false,
        val maxLength: Int = DEFAULT_MAX_NOTE_LENGTH,
        val hint: String = ""
    ) : ChecklistFieldSchema

    companion object {
        const val DEFAULT_MAX_NOTE_LENGTH = 500
    }
}

@Serializable
sealed interface ChecklistAnswer {
    val questionId: String

    fun canonicalValue(): String

    @Serializable
    @SerialName("numeric")
    data class NumericAnswer(
        override val questionId: String,
        val value: Double
    ) : ChecklistAnswer {
        override fun canonicalValue(): String = "N:${LedgerHasher.formatFixed(value, DECIMAL_PRECISION)}"

        private companion object {
            const val DECIMAL_PRECISION = 2
        }
    }

    @Serializable
    @SerialName("option")
    data class OptionAnswer(
        override val questionId: String,
        val selectedOption: String
    ) : ChecklistAnswer {
        override fun canonicalValue(): String = "O:${LedgerHasher.lengthPrefixed(selectedOption)}"
    }

    @Serializable
    @SerialName("boolean")
    data class BooleanAnswer(
        override val questionId: String,
        val flagged: Boolean,
        val conditionalComment: String = ""
    ) : ChecklistAnswer {
        override fun canonicalValue(): String =
            "B:$flagged:${LedgerHasher.lengthPrefixed(conditionalComment)}"
    }

    @Serializable
    @SerialName("text")
    data class TextAnswer(
        override val questionId: String,
        val text: String
    ) : ChecklistAnswer {
        override fun canonicalValue(): String = "T:${LedgerHasher.lengthPrefixed(text)}"
    }
}

@Serializable
sealed interface VectorMarkupAnnotation {
    @Serializable
    @SerialName("circle")
    data class CircleHighlight(
        val centerX: Float,
        val centerY: Float,
        val radiusNormalized: Float
    ) : VectorMarkupAnnotation

    @Serializable
    @SerialName("arrow")
    data class DirectionalArrow(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float
    ) : VectorMarkupAnnotation

    @Serializable
    @SerialName("callout")
    data class MillimeterCallout(
        val anchorX: Float,
        val anchorY: Float,
        val labelText: String
    ) : VectorMarkupAnnotation
}

@Serializable
data class DefectPin(
    val pinId: String,
    val pinNumber: Int,
    val normalizedX: Float,
    val normalizedY: Float,
    val crackWidthMm: Double,
    val tiltAngleDegrees: Double,
    val peakVibrationHz: Double,
    val photoSha256: String,
    val markupAnnotations: List<VectorMarkupAnnotation> = emptyList(),
    val notes: String
)

@Serializable
data class InspectionLedgerRecord(
    val recordId: String,
    val structureId: String,
    val inspectorId: String,
    val inspectorName: String,
    val version: Long,
    val clientCapturedAtEpochMillis: Long,
    val serverReceivedAtEpochMillis: Long? = null,
    val latitude: Double,
    val longitude: Double,
    val severity: SeverityLevel,
    val checklistAnswers: List<ChecklistAnswer>,
    val pins: List<DefectPin>,
    val previousRecordHash: String,
    val recordHash: String
)

@Serializable
data class StructureSummary(
    val structureId: String,
    val structureCode: String,
    val title: String,
    val category: StructureCategory,
    val region: String,
    val centerLatitude: Double,
    val centerLongitude: Double,
    val blueprintAssetUrl: String,
    val checklistSchema: List<ChecklistFieldSchema>,
    val authoritativeVersion: Long,
    val latestRecordHash: String = LedgerHasher.GENESIS_HASH,
    val updatedAtEpochMillis: Long
)

@Serializable
data class CreateStructureRequest(
    val structureCode: String,
    val title: String,
    val category: StructureCategory,
    val region: String,
    val centerLatitude: Double,
    val centerLongitude: Double,
    val blueprintAssetUrl: String,
    val checklistSchema: List<ChecklistFieldSchema>
)

@Serializable
data class UserProfile(
    val userId: String,
    val email: String,
    val fullName: String,
    val role: UserRole
)

@Serializable
data class AuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val accessTokenExpiresAtEpochMillis: Long,
    val user: UserProfile
)

@Serializable
data class LoginRequest(
    val email: String,
    val password: String
)

@Serializable
data class RefreshTokenRequest(
    val refreshToken: String
)

@Serializable
data class DemoSessionRequest(
    val role: UserRole = UserRole.INSPECTOR
)

@Serializable
data class LogoutRequest(
    val refreshToken: String
)

@Serializable
data class MediaUploadReceipt(
    val mediaId: String,
    val photoSha256: String,
    val byteSize: Long,
    val storageUrl: String,
    val uploadedAtEpochMillis: Long
)

@Serializable
data class ConflictResponse(
    val message: String,
    val serverRecord: InspectionLedgerRecord
)

@Serializable
data class ApiErrorResponse(
    val code: String,
    val message: String,
    val requestId: String? = null
)

@Serializable
data class HealthStatusResponse(
    val status: String,
    val databaseConnected: Boolean,
    val appliedMigrations: Int,
    val timestampEpochMillis: Long
)

@Serializable
sealed interface TelemetryEnvelope {
    @Serializable
    @SerialName("new_inspection")
    data class NewInspection(
        val record: InspectionLedgerRecord,
        val structureCode: String
    ) : TelemetryEnvelope

    @Serializable
    @SerialName("critical_hazard")
    data class CriticalHazardAlert(
        val record: InspectionLedgerRecord,
        val structureCode: String,
        val summary: String
    ) : TelemetryEnvelope

    @Serializable
    @SerialName("tamper_blocked")
    data class TamperAttemptBlocked(
        val structureId: String,
        val inspectorId: String,
        val expectedHash: String,
        val actualHash: String,
        val detectedAtEpochMillis: Long
    ) : TelemetryEnvelope

    @Serializable
    @SerialName("structure_created")
    data class StructureCreated(
        val structure: StructureSummary
    ) : TelemetryEnvelope
}

@Serializable
data class ChainBlockAuditResult(
    val recordId: String,
    val version: Long,
    val previousRecordHash: String,
    val expectedPreviousHash: String,
    val recordHash: String,
    val recomputedHash: String,
    val hashValid: Boolean,
    val chainLinkValid: Boolean
) {
    val isValid: Boolean get() = hashValid && chainLinkValid
}

@Serializable
data class ChainAuditReport(
    val structureId: String,
    val totalBlocks: Int,
    val verifiedBlocks: Int,
    val allValid: Boolean,
    val blockResults: List<ChainBlockAuditResult>
)
