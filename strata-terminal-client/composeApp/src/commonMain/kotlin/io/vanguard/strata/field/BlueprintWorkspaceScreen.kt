package io.vanguard.strata.field

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.designsystem.BlueprintPinCanvas
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataPrimaryButton
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataStatusBadge
import io.vanguard.strata.client.designsystem.StrataTokens
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.model.CachedStructure
import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.client.model.DraftInspectionPayload
import io.vanguard.strata.client.model.DraftPinInput
import io.vanguard.strata.client.model.TelemetryBurstSnapshot
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.SyncState
import io.vanguard.strata.contracts.VectorMarkupAnnotation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.random.Random

/**
 * Shared SSOT-backed draft inspection workspace coordinator. Persists every pin, telemetry
 * attachment, markup photo, and checklist keystroke to SQLDelight DRAFT rows debounced by 300ms
 * so Android OS process death loses zero field work.
 */
@OptIn(FlowPreview::class)
class ActiveInspectionCoordinator(
    private val repository: LocalLedgerRepository,
    private val credentialStore: CredentialStore,
    private val clock: StrataClock,
    private val scope: CoroutineScope
) {
    private val _draft = MutableStateFlow<DraftInspectionPayload?>(null)
    val draft: StateFlow<DraftInspectionPayload?> = _draft.asStateFlow()

    private val _activeStructure = MutableStateFlow<CachedStructure?>(null)
    val activeStructure: StateFlow<CachedStructure?> = _activeStructure.asStateFlow()

    private val _selectedPinId = MutableStateFlow<String?>(null)
    val selectedPinId: StateFlow<String?> = _selectedPinId.asStateFlow()

    init {
        scope.launch {
            _draft
                .filterNotNull()
                .debounce(AUTOSAVE_DEBOUNCE_MS)
                .collect { snapshot ->
                    repository.saveDraftInspection(snapshot)
                }
        }
    }

    suspend fun openStructureInspection(structureId: String) {
        val structures = repository.observeStructures().first()
        val cached = structures.firstOrNull { it.summary.structureId == structureId } ?: return
        _activeStructure.value = cached

        val existingDraft = (repository.loadLatestDraft(structureId) as? StrataResult.Success)?.data
        if (existingDraft != null) {
            _draft.value = DraftInspectionPayload(
                recordId = existingDraft.record.recordId,
                structureId = existingDraft.record.structureId,
                inspectorId = existingDraft.record.inspectorId,
                inspectorName = existingDraft.record.inspectorName,
                version = existingDraft.record.version,
                clientCapturedAtEpochMillis = existingDraft.record.clientCapturedAtEpochMillis,
                latitude = existingDraft.record.latitude,
                longitude = existingDraft.record.longitude,
                severity = existingDraft.record.severity,
                checklistAnswers = existingDraft.record.checklistAnswers,
                pins = existingDraft.localPins.map { localPin ->
                    DraftPinInput(
                        pinId = localPin.pin.pinId,
                        pinNumber = localPin.pin.pinNumber,
                        normalizedX = localPin.pin.normalizedX,
                        normalizedY = localPin.pin.normalizedY,
                        crackWidthMm = localPin.pin.crackWidthMm,
                        tiltAngleDegrees = localPin.pin.tiltAngleDegrees,
                        peakVibrationHz = localPin.pin.peakVibrationHz,
                        localPhotoPath = localPin.localPhotoPath,
                        photoSha256 = localPin.pin.photoSha256,
                        markupAnnotations = localPin.pin.markupAnnotations,
                        notes = localPin.pin.notes
                    )
                }
            )
            _selectedPinId.value = existingDraft.localPins.firstOrNull()?.pin?.pinId
            return
        }

        val tokens = (credentialStore.readTokens() as? StrataResult.Success)?.data
        val user = tokens?.user
        val defaultAnswers = cached.summary.checklistSchema.mapNotNull { field ->
            when (field) {
                is ChecklistFieldSchema.SliderField ->
                    ChecklistAnswer.NumericAnswer(field.fieldId, field.minValue.toDouble())
                is ChecklistFieldSchema.HazardToggleField ->
                    ChecklistAnswer.BooleanAnswer(field.fieldId, flagged = false, conditionalComment = "")
                is ChecklistFieldSchema.SegmentedGradeField,
                is ChecklistFieldSchema.TextNoteField -> null
            }
        }
        val freshDraft = DraftInspectionPayload(
            recordId = "rec-${cached.summary.structureCode.lowercase()}-${clock.nowEpochMillis()}",
            structureId = structureId,
            inspectorId = user?.userId ?: "user-inspector-demo",
            inspectorName = user?.fullName ?: "Eng. Tariq Rahman",
            version = cached.summary.authoritativeVersion + 1L,
            clientCapturedAtEpochMillis = clock.nowEpochMillis(),
            latitude = cached.summary.centerLatitude,
            longitude = cached.summary.centerLongitude,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = defaultAnswers,
            pins = emptyList()
        )
        _draft.value = freshDraft
        _selectedPinId.value = null
        repository.saveDraftInspection(freshDraft)
    }

    fun dropPin(normX: Float, normY: Float) {
        val current = _draft.value ?: return
        val nextNum = (current.pins.maxOfOrNull { it.pinNumber } ?: 0) + 1
        val pinId = "pin-${clock.nowEpochMillis()}-${Random.nextInt(PIN_SUFFIX_BOUND)}"
        val newPin = DraftPinInput(
            pinId = pinId,
            pinNumber = nextNum,
            normalizedX = normX,
            normalizedY = normY,
            crackWidthMm = DEFAULT_CRACK_WIDTH_MM,
            tiltAngleDegrees = 0.0,
            peakVibrationHz = 0.0,
            localPhotoPath = null,
            photoSha256 = "",
            notes = "Structural observation #$nextNum"
        )
        _draft.value = current.copy(pins = current.pins + newPin)
        _selectedPinId.value = pinId
    }

    fun selectPin(pinId: String) {
        _selectedPinId.value = pinId
    }

    fun updateSelectedPinDetails(crackWidthMm: Double, notes: String) {
        val pinId = _selectedPinId.value ?: return
        updatePin(pinId) { it.copy(crackWidthMm = crackWidthMm.coerceAtLeast(0.0), notes = notes) }
    }

    fun attachTelemetryToSelectedPin(burst: TelemetryBurstSnapshot) {
        val targetId = _selectedPinId.value ?: _draft.value?.pins?.firstOrNull()?.pinId ?: return
        updatePin(targetId) {
            it.copy(
                tiltAngleDegrees = burst.tiltDegrees,
                peakVibrationHz = burst.peakVibrationHz
            )
        }
    }

    fun attachPhotoToSelectedPin(
        localPath: String,
        photoSha256: String,
        annotations: List<VectorMarkupAnnotation>
    ) {
        val targetId = _selectedPinId.value ?: _draft.value?.pins?.firstOrNull()?.pinId ?: return
        updatePin(targetId) {
            it.copy(
                localPhotoPath = localPath,
                photoSha256 = photoSha256,
                markupAnnotations = annotations
            )
        }
    }

    fun updateChecklistAnswer(answer: ChecklistAnswer) {
        val current = _draft.value ?: return
        val updated = current.checklistAnswers.filterNot { it.questionId == answer.questionId } + answer
        _draft.value = current.copy(checklistAnswers = updated)
    }

    fun updateSeverity(severity: SeverityLevel) {
        val current = _draft.value ?: return
        _draft.value = current.copy(severity = severity)
    }

    suspend fun sealDraft(): StrataResult<io.vanguard.strata.contracts.InspectionLedgerRecord, io.vanguard.strata.contracts.StrataError> {
        val current = _draft.value
            ?: return StrataResult.Failure(
                io.vanguard.strata.contracts.StrataError.Validation("draft", "No active draft.")
            )
        val sealed = repository.sealAndQueueInspection(current)
        if (sealed is StrataResult.Success) {
            _draft.value = null
            _selectedPinId.value = null
        }
        return sealed
    }

    fun clearSession() {
        _draft.value = null
        _activeStructure.value = null
        _selectedPinId.value = null
    }

    private fun updatePin(pinId: String, transform: (DraftPinInput) -> DraftPinInput) {
        val current = _draft.value ?: return
        _draft.value = current.copy(
            pins = current.pins.map { pin -> if (pin.pinId == pinId) transform(pin) else pin }
        )
    }

    companion object {
        private const val AUTOSAVE_DEBOUNCE_MS = 300L
        private const val PIN_SUFFIX_BOUND = 9_999
        private const val DEFAULT_CRACK_WIDTH_MM = 0.35
    }
}

data class BlueprintWorkspaceUiState(
    val structure: CachedStructure? = null,
    val historicalPins: List<DefectPin> = emptyList(),
    val draftPins: List<DraftPinInput> = emptyList(),
    val selectedPinId: String? = null,
    val showHistoricalLayer: Boolean = true
)

sealed interface BlueprintIntent {
    data class OpenStructure(val structureId: String) : BlueprintIntent
    data class DropPin(val normX: Float, val normY: Float) : BlueprintIntent
    data class SelectPin(val pinId: String) : BlueprintIntent
    data class UpdateSelectedPin(val crackWidthMm: Double, val notes: String) : BlueprintIntent
    data object ToggleHistoricalLayer : BlueprintIntent
    data object NavigateDiagnostics : BlueprintIntent
    data object NavigateCameraMarkup : BlueprintIntent
    data object NavigateChecklist : BlueprintIntent
    data object NavigateBack : BlueprintIntent
}

sealed interface BlueprintEffect {
    data object OpenDiagnostics : BlueprintEffect
    data object OpenCameraMarkup : BlueprintEffect
    data object OpenChecklist : BlueprintEffect
    data object GoBack : BlueprintEffect
}

@OptIn(ExperimentalCoroutinesApi::class)
class BlueprintWorkspaceViewModel(
    private val coordinator: ActiveInspectionCoordinator,
    private val repository: LocalLedgerRepository,
    private val scope: CoroutineScope
) {
    private val showHistorical = MutableStateFlow(true)
    private val _effects = Channel<BlueprintEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private val _state = MutableStateFlow(BlueprintWorkspaceUiState())
    val state: StateFlow<BlueprintWorkspaceUiState> = _state.asStateFlow()

    init {
        val persistedHistoricalPins = coordinator.activeStructure.flatMapLatest { structure ->
            val structId = structure?.summary?.structureId
            if (structId == null) {
                flowOf(emptyList())
            } else {
                repository.observeInspectionsForStructure(structId).map { inspections ->
                    val sealedPins = inspections
                        .filter { it.syncState != SyncState.DRAFT }
                        .flatMap { it.record.pins }
                    sealedPins.ifEmpty { OfflineDemoSeed.sampleHistoricalPins(structId) }
                }
            }
        }
        scope.launch {
            combine(
                coordinator.activeStructure,
                coordinator.draft,
                coordinator.selectedPinId,
                showHistorical,
                persistedHistoricalPins
            ) { structure, draft, selectedId, showHist, historicalPins ->
                BlueprintWorkspaceUiState(
                    structure = structure,
                    historicalPins = historicalPins,
                    draftPins = draft?.pins.orEmpty(),
                    selectedPinId = selectedId,
                    showHistoricalLayer = showHist
                )
            }.collect { updated ->
                _state.value = updated
            }
        }
    }

    fun dispatch(intent: BlueprintIntent) {
        when (intent) {
            is BlueprintIntent.OpenStructure -> scope.launch {
                coordinator.openStructureInspection(intent.structureId)
            }
            is BlueprintIntent.DropPin -> coordinator.dropPin(intent.normX, intent.normY)
            is BlueprintIntent.SelectPin -> coordinator.selectPin(intent.pinId)
            is BlueprintIntent.UpdateSelectedPin ->
                coordinator.updateSelectedPinDetails(intent.crackWidthMm, intent.notes)
            BlueprintIntent.ToggleHistoricalLayer -> showHistorical.update { !it }
            BlueprintIntent.NavigateDiagnostics -> scope.launch { _effects.send(BlueprintEffect.OpenDiagnostics) }
            BlueprintIntent.NavigateCameraMarkup -> scope.launch { _effects.send(BlueprintEffect.OpenCameraMarkup) }
            BlueprintIntent.NavigateChecklist -> scope.launch { _effects.send(BlueprintEffect.OpenChecklist) }
            BlueprintIntent.NavigateBack -> scope.launch { _effects.send(BlueprintEffect.GoBack) }
        }
    }
}

private const val NORM_COORD_PRECISION = 3

@Composable
fun BlueprintWorkspaceScreen(
    structureId: String,
    viewModel: BlueprintWorkspaceViewModel,
    onOpenDiagnostics: () -> Unit,
    onOpenCameraMarkup: () -> Unit,
    onOpenChecklist: () -> Unit,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(structureId) {
        viewModel.dispatch(BlueprintIntent.OpenStructure(structureId))
        viewModel.effects.collect { effect ->
            when (effect) {
                BlueprintEffect.OpenDiagnostics -> onOpenDiagnostics()
                BlueprintEffect.OpenCameraMarkup -> onOpenCameraMarkup()
                BlueprintEffect.OpenChecklist -> onOpenChecklist()
                BlueprintEffect.GoBack -> onBack()
            }
        }
    }

    val summary = state.structure?.summary
    val draftDomainPins = state.draftPins.map { it.toDomainDefectPin() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        BlueprintTopHeader(
            structureCode = summary?.structureCode ?: "BLUEPRINT",
            structureTitle = summary?.title ?: "Loading blueprint...",
            showHistoricalLayer = state.showHistoricalLayer,
            onToggleHistorical = { viewModel.dispatch(BlueprintIntent.ToggleHistoricalLayer) },
            onBack = { viewModel.dispatch(BlueprintIntent.NavigateBack) }
        )

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (summary != null) {
                BlueprintPinCanvas(
                    category = summary.category,
                    historicalPins = state.historicalPins,
                    draftPins = draftDomainPins,
                    selectedPinId = state.selectedPinId,
                    showHistoricalLayer = state.showHistoricalLayer,
                    onBlueprintTapped = { nx, ny -> viewModel.dispatch(BlueprintIntent.DropPin(nx, ny)) },
                    onPinTapped = { pin -> viewModel.dispatch(BlueprintIntent.SelectPin(pin.pinId)) }
                )
            }
        }

        BlueprintPinInspectorPanel(
            draftPins = state.draftPins,
            selectedPinId = state.selectedPinId,
            onSelectPin = { viewModel.dispatch(BlueprintIntent.SelectPin(it)) },
            onUpdatePin = { width, notes -> viewModel.dispatch(BlueprintIntent.UpdateSelectedPin(width, notes)) },
            onOpenDiagnostics = { viewModel.dispatch(BlueprintIntent.NavigateDiagnostics) },
            onOpenCameraMarkup = { viewModel.dispatch(BlueprintIntent.NavigateCameraMarkup) },
            onOpenChecklist = { viewModel.dispatch(BlueprintIntent.NavigateChecklist) }
        )
    }
}

private fun DraftPinInput.toDomainDefectPin(): DefectPin = DefectPin(
    pinId = pinId,
    pinNumber = pinNumber,
    normalizedX = normalizedX,
    normalizedY = normalizedY,
    crackWidthMm = crackWidthMm,
    tiltAngleDegrees = tiltAngleDegrees,
    peakVibrationHz = peakVibrationHz,
    photoSha256 = photoSha256,
    markupAnnotations = markupAnnotations,
    notes = notes
)

@Composable
private fun BlueprintTopHeader(
    structureCode: String,
    structureTitle: String,
    showHistoricalLayer: Boolean,
    onToggleHistorical: () -> Unit,
    onBack: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        StrataSecondaryButton(text = "BACK", onClick = onBack)
        Column(modifier = Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(
                text = structureCode,
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            Text(text = structureTitle, style = StrataTypography.AppTypography.titleMedium)
        }
        StrataSecondaryButton(
            text = if (showHistoricalLayer) "HIST: ON" else "HIST: OFF",
            onClick = onToggleHistorical,
            borderColor = if (showHistoricalLayer) StrataColors.VerifiedEmerald else StrataColors.HairlineBorder
        )
    }
}

@Composable
private fun BlueprintPinInspectorPanel(
    draftPins: List<DraftPinInput>,
    selectedPinId: String?,
    onSelectPin: (String) -> Unit,
    onUpdatePin: (Double, String) -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenCameraMarkup: () -> Unit,
    onOpenChecklist: () -> Unit
) {
    val selectedPin = draftPins.firstOrNull { it.pinId == selectedPinId }
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "DRAFT PINS (${draftPins.size})",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
        )
        Spacer(modifier = Modifier.height(8.dp))

        if (draftPins.isEmpty()) {
            Text(
                text = "Tap blueprint to drop pin #01. Pinch to zoom.",
                style = StrataTypography.AppTypography.bodyMedium
            )
        } else {
            LazyColumn(modifier = Modifier.height(104.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(draftPins, key = { it.pinId }) { pin ->
                    DraftPinRow(pin = pin, isSelected = pin.pinId == selectedPinId, onSelect = { onSelectPin(pin.pinId) })
                }
            }
        }

        if (selectedPin != null) {
            Spacer(modifier = Modifier.height(8.dp))
            SelectedPinEditorRow(pin = selectedPin, onUpdatePin = onUpdatePin)
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StrataSecondaryButton(
                text = "SENSORS",
                onClick = onOpenDiagnostics,
                enabled = selectedPin != null,
                modifier = Modifier.weight(1f)
            )
            StrataSecondaryButton(
                text = "MARKUP",
                onClick = onOpenCameraMarkup,
                enabled = selectedPin != null,
                modifier = Modifier.weight(1f)
            )
            StrataPrimaryButton(
                text = "SEAL FORM",
                onClick = onOpenChecklist,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SelectedPinEditorRow(
    pin: DraftPinInput,
    onUpdatePin: (Double, String) -> Unit
) {
    var widthText by remember(pin.pinId) { mutableStateOf(pin.crackWidthMm.toString()) }
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = StrataColors.SafetyAmber,
        unfocusedBorderColor = StrataColors.HairlineBorder,
        focusedTextColor = StrataColors.TextPrimary,
        unfocusedTextColor = StrataColors.TextPrimary
    )
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = widthText,
            onValueChange = { raw ->
                widthText = raw
                raw.toDoubleOrNull()?.let { parsed -> onUpdatePin(parsed, pin.notes) }
            },
            label = { Text("Width (mm)") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            colors = fieldColors,
            modifier = Modifier.width(116.dp)
        )
        OutlinedTextField(
            value = pin.notes,
            onValueChange = { onUpdatePin(pin.crackWidthMm, it) },
            label = { Text("Pin #${pin.pinNumber} Note") },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun DraftPinRow(
    pin: DraftPinInput,
    isSelected: Boolean,
    onSelect: () -> Unit
) {
    val normCoord = "(${LedgerHasher.formatFixed(pin.normalizedX.toDouble(), NORM_COORD_PRECISION)}, " +
        "${LedgerHasher.formatFixed(pin.normalizedY.toDouble(), NORM_COORD_PRECISION)})"
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(
                BorderStroke(1.dp, if (isSelected) StrataColors.SafetyAmber else StrataColors.HairlineBorder),
                StrataTokens.ControlShape
            )
            .clickable(onClick = onSelect)
            .padding(8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "#${pin.pinNumber.toString().padStart(2, '0')} $normCoord | ${pin.crackWidthMm}mm",
            style = StrataTypography.MonoData
        )
        StrataStatusBadge(
            label = if (pin.photoSha256.isNotEmpty()) "PHOTO SEALED" else "NO PHOTO",
            accentColor = if (pin.photoSha256.isNotEmpty()) StrataColors.VerifiedEmerald else StrataColors.TextMuted
        )
    }
}
