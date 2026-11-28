package io.vanguard.strata.contracts

/**
 * Pure multiplatform domain validation engine enforcing field bounds and ledger invariants.
 */
object InspectionValidator {
    private const val MIN_LAT = -90.0
    private const val MAX_LAT = 90.0
    private const val MIN_LON = -180.0
    private const val MAX_LON = 180.0
    private const val MIN_PASSWORD_LENGTH = 8
    private const val MAX_TILT_DEGREES = 180.0
    private val HEX_64_REGEX = Regex("^[0-9a-f]{64}$")
    private val EMAIL_REGEX = Regex("^[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")

    fun validateEmail(email: String): StrataResult<String, StrataError.Validation> {
        val normalized = email.trim()
        return if (EMAIL_REGEX.matches(normalized)) {
            StrataResult.Success(normalized)
        } else {
            StrataResult.Failure(
                StrataError.Validation("email", "Enter a valid corporate email address.")
            )
        }
    }

    fun validatePassword(password: String): StrataResult<String, StrataError.Validation> =
        if (password.length >= MIN_PASSWORD_LENGTH) {
            StrataResult.Success(password)
        } else {
            StrataResult.Failure(
                StrataError.Validation(
                    "password",
                    "Password must be at least $MIN_PASSWORD_LENGTH characters."
                )
            )
        }

    fun validateSha256Hex(field: String, value: String): StrataResult<String, StrataError.Validation> {
        val normalized = value.lowercase()
        return if (HEX_64_REGEX.matches(normalized)) {
            StrataResult.Success(normalized)
        } else {
            StrataResult.Failure(
                StrataError.Validation(field, "$field must be a 64-character lowercase SHA-256 hex digest.")
            )
        }
    }

    fun validatePin(pin: DefectPin): StrataResult<DefectPin, StrataError.Validation> {
        val error = when {
            pin.pinId.isBlank() -> StrataError.Validation("pinId", "Pin ID cannot be blank.")
            pin.pinNumber <= 0 -> StrataError.Validation("pinNumber", "Pin number must be positive.")
            pin.normalizedX !in 0f..1f || pin.normalizedY !in 0f..1f ->
                StrataError.Validation("coordinates", "Normalized blueprint coordinates must be in [0.0, 1.0].")
            pin.crackWidthMm < 0.0 ->
                StrataError.Validation("crackWidthMm", "Crack width cannot be negative.")
            pin.tiltAngleDegrees !in -MAX_TILT_DEGREES..MAX_TILT_DEGREES ->
                StrataError.Validation("tiltAngleDegrees", "Tilt angle out of physical range.")
            pin.peakVibrationHz < 0.0 ->
                StrataError.Validation("peakVibrationHz", "Vibration frequency cannot be negative.")
            pin.photoSha256.isNotEmpty() && !HEX_64_REGEX.matches(pin.photoSha256.lowercase()) ->
                StrataError.Validation("photoSha256", "Photo SHA-256 digest must be 64 hex characters.")
            else -> null
        }
        return if (error == null) StrataResult.Success(pin) else StrataResult.Failure(error)
    }

    fun validateRecord(
        record: InspectionLedgerRecord,
        schema: List<ChecklistFieldSchema> = emptyList()
    ): StrataResult<InspectionLedgerRecord, StrataError.Validation> {
        val structuralError = validateRecordHeader(record) ?: validatePins(record.pins) ?: validateChecklist(
            answers = record.checklistAnswers,
            schema = schema
        )
        return if (structuralError == null) {
            StrataResult.Success(record)
        } else {
            StrataResult.Failure(structuralError)
        }
    }

    private fun validateRecordHeader(record: InspectionLedgerRecord): StrataError.Validation? = when {
        record.recordId.isBlank() -> StrataError.Validation("recordId", "Record ID is required.")
        record.structureId.isBlank() -> StrataError.Validation("structureId", "Structure ID is required.")
        record.inspectorId.isBlank() -> StrataError.Validation("inspectorId", "Inspector ID is required.")
        record.version <= 0L -> StrataError.Validation("version", "Record version must be >= 1.")
        record.latitude !in MIN_LAT..MAX_LAT || record.longitude !in MIN_LON..MAX_LON ->
            StrataError.Validation("gps", "GPS coordinates out of WGS-84 range.")
        !HEX_64_REGEX.matches(record.previousRecordHash.lowercase()) ->
            StrataError.Validation("previousRecordHash", "Previous record hash must be a 64-char SHA-256 hex.")
        !HEX_64_REGEX.matches(record.recordHash.lowercase()) ->
            StrataError.Validation("recordHash", "Record hash must be a 64-char SHA-256 hex.")
        else -> null
    }

    private fun validatePins(pins: List<DefectPin>): StrataError.Validation? {
        for (pin in pins) {
            val result = validatePin(pin)
            if (result is StrataResult.Failure) {
                return result.error
            }
        }
        return null
    }

    private fun validateChecklist(
        answers: List<ChecklistAnswer>,
        schema: List<ChecklistFieldSchema>
    ): StrataError.Validation? {
        val byId = answers.associateBy { it.questionId }
        for (field in schema) {
            val answer = byId[field.fieldId]
            if (field.required && answer == null) {
                return StrataError.Validation(field.fieldId, "Required field '${field.label}' is missing.")
            }
            if (isMissingHazardComment(field, answer)) {
                return StrataError.Validation(
                    field.fieldId,
                    "Hazard flag '${field.label}' requires a field justification comment."
                )
            }
        }
        return null
    }

    private fun isMissingHazardComment(
        field: ChecklistFieldSchema,
        answer: ChecklistAnswer?
    ): Boolean = field is ChecklistFieldSchema.HazardToggleField &&
        field.requireCommentWhenTrue &&
        answer is ChecklistAnswer.BooleanAnswer &&
        answer.flagged &&
        answer.conditionalComment.isBlank()
}
