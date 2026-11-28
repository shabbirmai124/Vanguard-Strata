package io.vanguard.strata.field

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataPrimaryButton
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataStatusBadge
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.model.DraftInspectionPayload
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.InspectionValidator
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ChecklistSealerUiState(
    val structureTitle: String = "",
    val schema: List<ChecklistFieldSchema> = emptyList(),
    val draft: DraftInspectionPayload? = null,
    val sealedRecord: InspectionLedgerRecord? = null,
    val validationError: String? = null,
    val isSealing: Boolean = false
)

sealed interface ChecklistIntent {
    data class AnswerChanged(val answer: ChecklistAnswer) : ChecklistIntent
    data class SeverityChanged(val severity: SeverityLevel) : ChecklistIntent
    data object SealAndCommit : ChecklistIntent
    data object OpenOutbox : ChecklistIntent
    data object NavigateBack : ChecklistIntent
}

sealed interface ChecklistEffect {
    data object GoToOutbox : ChecklistEffect
    data object GoBack : ChecklistEffect
}

class ChecklistSealerViewModel(
    private val coordinator: ActiveInspectionCoordinator,
    private val syncEngine: SyncEngine,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(ChecklistSealerUiState())
    val state: StateFlow<ChecklistSealerUiState> = _state.asStateFlow()

    private val _effects = Channel<ChecklistEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        scope.launch {
            combine(coordinator.activeStructure, coordinator.draft) { structure, draft ->
                structure to draft
            }.collect { (structure, draft) ->
                _state.update { current ->
                    val switchedDraft = draft != null && draft.recordId != current.draft?.recordId
                    current.copy(
                        structureTitle = structure?.summary?.title.orEmpty(),
                        schema = structure?.summary?.checklistSchema.orEmpty(),
                        draft = draft,
                        sealedRecord = if (switchedDraft) null else current.sealedRecord,
                        validationError = if (switchedDraft) null else current.validationError
                    )
                }
            }
        }
    }

    fun dispatch(intent: ChecklistIntent) {
        when (intent) {
            is ChecklistIntent.AnswerChanged -> {
                _state.update { it.copy(validationError = null) }
                coordinator.updateChecklistAnswer(intent.answer)
            }
            is ChecklistIntent.SeverityChanged -> {
                _state.update { it.copy(validationError = null) }
                coordinator.updateSeverity(intent.severity)
            }
            ChecklistIntent.SealAndCommit -> sealAndDispatchSync()
            ChecklistIntent.OpenOutbox -> scope.launch { _effects.send(ChecklistEffect.GoToOutbox) }
            ChecklistIntent.NavigateBack -> scope.launch { _effects.send(ChecklistEffect.GoBack) }
        }
    }

    private fun sealAndDispatchSync() {
        val currentDraft = coordinator.draft.value ?: return
        val summary = coordinator.activeStructure.value?.summary
        val schema = summary?.checklistSchema.orEmpty()
        val prevHash = summary?.latestRecordHash ?: LedgerHasher.GENESIS_HASH
        val domainPins = currentDraft.pins.map { pin ->
            DefectPin(
                pinId = pin.pinId,
                pinNumber = pin.pinNumber,
                normalizedX = pin.normalizedX,
                normalizedY = pin.normalizedY,
                crackWidthMm = pin.crackWidthMm,
                tiltAngleDegrees = pin.tiltAngleDegrees,
                peakVibrationHz = pin.peakVibrationHz,
                photoSha256 = pin.photoSha256,
                markupAnnotations = pin.markupAnnotations,
                notes = pin.notes
            )
        }
        val previewHash = LedgerHasher.computeHash(
            recordId = currentDraft.recordId,
            structureId = currentDraft.structureId,
            inspectorId = currentDraft.inspectorId,
            version = currentDraft.version,
            clientCapturedAtEpochMillis = currentDraft.clientCapturedAtEpochMillis,
            latitude = currentDraft.latitude,
            longitude = currentDraft.longitude,
            severity = currentDraft.severity,
            checklistAnswers = currentDraft.checklistAnswers,
            pins = domainPins,
            previousRecordHash = prevHash
        )
        val candidate = InspectionLedgerRecord(
            recordId = currentDraft.recordId,
            structureId = currentDraft.structureId,
            inspectorId = currentDraft.inspectorId,
            inspectorName = currentDraft.inspectorName,
            version = currentDraft.version,
            clientCapturedAtEpochMillis = currentDraft.clientCapturedAtEpochMillis,
            latitude = currentDraft.latitude,
            longitude = currentDraft.longitude,
            severity = currentDraft.severity,
            checklistAnswers = currentDraft.checklistAnswers,
            pins = domainPins,
            previousRecordHash = prevHash,
            recordHash = previewHash
        )
        val validation = InspectionValidator.validateRecord(candidate, schema)
        if (validation is StrataResult.Failure) {
            _state.update { it.copy(validationError = validation.error.message) }
            return
        }

        scope.launch {
            _state.update { it.copy(isSealing = true, validationError = null) }
            when (val sealed = coordinator.sealDraft()) {
                is StrataResult.Success -> {
                    _state.update { it.copy(isSealing = false, sealedRecord = sealed.data) }
                    syncEngine.flushOutbox()
                }
                is StrataResult.Failure -> {
                    _state.update { it.copy(isSealing = false, validationError = sealed.error.message) }
                }
            }
        }
    }
}

@Composable
fun ChecklistSealerScreen(
    viewModel: ChecklistSealerViewModel,
    onOpenOutbox: () -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            when (effect) {
                ChecklistEffect.GoToOutbox -> onOpenOutbox()
                ChecklistEffect.GoBack -> onBack()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StrataSecondaryButton(text = "BACK", onClick = { viewModel.dispatch(ChecklistIntent.NavigateBack) })
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = "CHECKLIST & SEALER",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                )
                Text(text = state.structureTitle, style = StrataTypography.AppTypography.titleMedium)
            }
        }

        SeveritySelectorRow(
            selected = state.draft?.severity ?: SeverityLevel.MODERATE,
            onSelect = { viewModel.dispatch(ChecklistIntent.SeverityChanged(it)) }
        )

        val answersById = state.draft?.checklistAnswers?.associateBy { it.questionId }.orEmpty()
        state.schema.forEach { field ->
            PolymorphicChecklistFieldCard(
                field = field,
                currentAnswer = answersById[field.fieldId],
                onAnswer = { viewModel.dispatch(ChecklistIntent.AnswerChanged(it)) }
            )
        }

        state.validationError?.let { err ->
            Text(text = err, style = StrataTypography.MonoData.copy(color = StrataColors.HazardCrimson))
        }

        if (state.sealedRecord == null) {
            StrataPrimaryButton(
                text = if (state.isSealing) "Sealing..." else "Seal & Commit",
                onClick = { viewModel.dispatch(ChecklistIntent.SealAndCommit) },
                enabled = !state.isSealing && state.draft != null,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            val sealed = checkNotNull(state.sealedRecord)
            SealedReceiptCard(record = sealed, onOpenOutbox = { viewModel.dispatch(ChecklistIntent.OpenOutbox) })
        }
    }
}

@Composable
private fun SeveritySelectorRow(
    selected: SeverityLevel,
    onSelect: (SeverityLevel) -> Unit
) {
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "SEVERITY",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SeverityLevel.entries.forEach { level ->
                val isSelected = level == selected
                val color = when (level) {
                    SeverityLevel.LOW -> StrataColors.VerifiedEmerald
                    SeverityLevel.MODERATE -> StrataColors.SafetyAmber
                    SeverityLevel.CRITICAL_HAZARD -> StrataColors.HazardCrimson
                }
                StrataSecondaryButton(
                    text = level.name.replace('_', ' '),
                    onClick = { onSelect(level) },
                    borderColor = if (isSelected) color else StrataColors.HairlineBorder,
                    contentColor = if (isSelected) color else StrataColors.TextSecondary,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun PolymorphicChecklistFieldCard(
    field: ChecklistFieldSchema,
    currentAnswer: ChecklistAnswer?,
    onAnswer: (ChecklistAnswer) -> Unit
) {
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = if (field.required) "${field.label} *" else field.label,
            style = StrataTypography.AppTypography.titleMedium
        )
        Spacer(modifier = Modifier.height(8.dp))
        when (field) {
            is ChecklistFieldSchema.SliderField -> SliderChecklistField(field, currentAnswer, onAnswer)
            is ChecklistFieldSchema.SegmentedGradeField -> SegmentedChecklistField(field, currentAnswer, onAnswer)
            is ChecklistFieldSchema.HazardToggleField -> HazardToggleChecklistField(field, currentAnswer, onAnswer)
            is ChecklistFieldSchema.TextNoteField -> TextNoteChecklistField(field, currentAnswer, onAnswer)
        }
    }
}

@Composable
private fun SliderChecklistField(
    field: ChecklistFieldSchema.SliderField,
    currentAnswer: ChecklistAnswer?,
    onAnswer: (ChecklistAnswer) -> Unit
) {
    val value = (currentAnswer as? ChecklistAnswer.NumericAnswer)?.value?.toFloat() ?: field.minValue
    Text(
        text = "${LedgerHasher.formatFixed(value.toDouble(), 1)} ${field.unitSuffix}",
        style = StrataTypography.MonoData.copy(color = StrataColors.SafetyAmber)
    )
    Slider(
        value = value,
        onValueChange = { onAnswer(ChecklistAnswer.NumericAnswer(field.fieldId, it.toDouble())) },
        valueRange = field.minValue..field.maxValue,
        colors = SliderDefaults.colors(
            thumbColor = StrataColors.SafetyAmber,
            activeTrackColor = StrataColors.SafetyAmber
        )
    )
}

@Composable
private fun SegmentedChecklistField(
    field: ChecklistFieldSchema.SegmentedGradeField,
    currentAnswer: ChecklistAnswer?,
    onAnswer: (ChecklistAnswer) -> Unit
) {
    val selected = (currentAnswer as? ChecklistAnswer.OptionAnswer)?.selectedOption
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        field.options.chunked(2).forEach { pair ->
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { option ->
                    val isSel = option == selected
                    StrataSecondaryButton(
                        text = option,
                        onClick = { onAnswer(ChecklistAnswer.OptionAnswer(field.fieldId, option)) },
                        borderColor = if (isSel) StrataColors.SafetyAmber else StrataColors.HairlineBorder,
                        contentColor = if (isSel) StrataColors.SafetyAmber else StrataColors.TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun HazardToggleChecklistField(
    field: ChecklistFieldSchema.HazardToggleField,
    currentAnswer: ChecklistAnswer?,
    onAnswer: (ChecklistAnswer) -> Unit
) {
    val boolAnswer = currentAnswer as? ChecklistAnswer.BooleanAnswer
    val flagged = boolAnswer?.flagged ?: false
    val comment = boolAnswer?.conditionalComment.orEmpty()
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = if (flagged) "HAZARD FLAGGED" else "NOMINAL",
            style = StrataTypography.MonoData.copy(
                color = if (flagged) StrataColors.HazardCrimson else StrataColors.VerifiedEmerald
            )
        )
        Switch(
            checked = flagged,
            onCheckedChange = { onAnswer(ChecklistAnswer.BooleanAnswer(field.fieldId, it, comment)) },
            colors = SwitchDefaults.colors(
                checkedThumbColor = StrataColors.SlateSurface,
                checkedTrackColor = StrataColors.TextPrimary,
                uncheckedThumbColor = StrataColors.TextSecondary,
                uncheckedTrackColor = StrataColors.SlateElevated
            )
        )
    }
    if (flagged) {
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedTextField(
            value = comment,
            onValueChange = { onAnswer(ChecklistAnswer.BooleanAnswer(field.fieldId, true, it)) },
            label = { Text("Mandatory Hazard Justification") },
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = StrataColors.HazardCrimson,
                unfocusedBorderColor = StrataColors.HairlineBorder,
                focusedTextColor = StrataColors.TextPrimary,
                unfocusedTextColor = StrataColors.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun TextNoteChecklistField(
    field: ChecklistFieldSchema.TextNoteField,
    currentAnswer: ChecklistAnswer?,
    onAnswer: (ChecklistAnswer) -> Unit
) {
    val text = (currentAnswer as? ChecklistAnswer.TextAnswer)?.text.orEmpty()
    OutlinedTextField(
        value = text,
        onValueChange = { onAnswer(ChecklistAnswer.TextAnswer(field.fieldId, it.take(field.maxLength))) },
        placeholder = { Text(field.hint) },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = StrataColors.SafetyAmber,
            unfocusedBorderColor = StrataColors.HairlineBorder,
            focusedTextColor = StrataColors.TextPrimary,
            unfocusedTextColor = StrataColors.TextPrimary
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun SealedReceiptCard(
    record: InspectionLedgerRecord,
    onOpenOutbox: () -> Unit
) {
    StrataPanel(borderColor = StrataColors.VerifiedEmerald, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = "CRYPTOGRAPHIC LEDGER SEALED",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.VerifiedEmerald)
            )
            StrataStatusBadge("IMMUTABLE v${record.version}", StrataColors.VerifiedEmerald)
        }
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = "PREV HASH: ${record.previousRecordHash}", style = StrataTypography.MonoData)
        Text(
            text = "SEAL HASH: ${record.recordHash}",
            style = StrataTypography.MonoData.copy(color = StrataColors.SafetyAmber)
        )
        Spacer(modifier = Modifier.height(12.dp))
        StrataPrimaryButton(
            text = "Inspect Outbox Queue",
            onClick = onOpenOutbox,
            containerColor = StrataColors.VerifiedEmerald,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
