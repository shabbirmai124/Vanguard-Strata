package io.vanguard.strata.field

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Checkbox
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataPrimaryButton
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataStatusBadge
import io.vanguard.strata.client.designsystem.StrataTokens
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.model.LocalInspection
import io.vanguard.strata.client.model.SyncAttemptLog
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.contracts.ChecklistAnswer
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.SyncState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val SHORT_HASH_LENGTH = 24

data class ConflictMergeDraft(
    val localInspection: LocalInspection,
    val serverRecord: InspectionLedgerRecord,
    val useServerSeverity: Boolean = true,
    val selectedFieldOrigin: Map<String, Boolean> = emptyMap(),
    val includedPinIds: Set<String> = emptySet()
)

data class OutboxUiState(
    val records: List<LocalInspection> = emptyList(),
    val logs: List<SyncAttemptLog> = emptyList(),
    val activeMerge: ConflictMergeDraft? = null,
    val statusNote: String? = null
)

sealed interface OutboxIntent {
    data object ForceSyncNow : OutboxIntent
    data class OpenConflictResolver(val recordId: String) : OutboxIntent
    data class SimulateDemoConflict(val recordId: String) : OutboxIntent
    data class ToggleSeverityChoice(val useServer: Boolean) : OutboxIntent
    data class ToggleFieldChoice(val questionId: String, val useServer: Boolean) : OutboxIntent
    data class TogglePinInclusion(val pinId: String) : OutboxIntent
    data object ConfirmThreeWayMerge : OutboxIntent
    data object DismissResolver : OutboxIntent
    data object NavigateBack : OutboxIntent
}

sealed interface OutboxEffect {
    data object GoBack : OutboxEffect
}

class OutboxConflictViewModel(
    private val repository: LocalLedgerRepository,
    private val syncEngine: SyncEngine,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(OutboxUiState())
    val state: StateFlow<OutboxUiState> = _state.asStateFlow()

    private val _effects = Channel<OutboxEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        scope.launch {
            combine(
                repository.observeOutboxRecords(),
                repository.observeSyncLogs()
            ) { records, logs ->
                records to logs
            }.collect { (records, logs) ->
                _state.update { it.copy(records = records, logs = logs) }
            }
        }
    }

    fun dispatch(intent: OutboxIntent) {
        when (intent) {
            OutboxIntent.ForceSyncNow -> scope.launch {
                val res = syncEngine.onConnectivityRestored()
                _state.update {
                    it.copy(statusNote = "Sync cycle completed: $res")
                }
            }
            is OutboxIntent.OpenConflictResolver -> openResolver(intent.recordId)
            is OutboxIntent.SimulateDemoConflict -> simulateConflict(intent.recordId)
            is OutboxIntent.ToggleSeverityChoice -> _state.update { state ->
                state.copy(activeMerge = state.activeMerge?.copy(useServerSeverity = intent.useServer))
            }
            is OutboxIntent.ToggleFieldChoice -> _state.update { state ->
                val merge = state.activeMerge ?: return@update state
                val updated = merge.selectedFieldOrigin + (intent.questionId to intent.useServer)
                state.copy(activeMerge = merge.copy(selectedFieldOrigin = updated))
            }
            is OutboxIntent.TogglePinInclusion -> _state.update { state ->
                val merge = state.activeMerge ?: return@update state
                val updated = if (intent.pinId in merge.includedPinIds) {
                    merge.includedPinIds - intent.pinId
                } else {
                    merge.includedPinIds + intent.pinId
                }
                state.copy(activeMerge = merge.copy(includedPinIds = updated))
            }
            OutboxIntent.ConfirmThreeWayMerge -> commitThreeWayMerge()
            OutboxIntent.DismissResolver -> _state.update { it.copy(activeMerge = null) }
            OutboxIntent.NavigateBack -> scope.launch { _effects.send(OutboxEffect.GoBack) }
        }
    }

    private fun openResolver(recordId: String) {
        val local = _state.value.records.firstOrNull { it.record.recordId == recordId } ?: return
        val server = local.serverConflictSnapshot ?: return
        openConflictDraft(local, server)
    }

    private fun openConflictDraft(local: LocalInspection, server: InspectionLedgerRecord) {
        val allPinIds = (local.record.pins + server.pins).map { it.pinId }.toSet()
        _state.update {
            it.copy(
                activeMerge = ConflictMergeDraft(
                    localInspection = local,
                    serverRecord = server,
                    useServerSeverity = server.severity.ordinal >= local.record.severity.ordinal,
                    includedPinIds = allPinIds
                )
            )
        }
    }

    private fun simulateConflict(recordId: String) {
        val local = _state.value.records.firstOrNull { it.record.recordId == recordId } ?: return
        val competing = OfflineDemoSeed.syntheticServerCompetingRecord(local.record)
        scope.launch {
            repository.markConflictDetected(local.record.recordId, competing)
            val updatedLocal = local.copy(
                syncState = SyncState.CONFLICT_DETECTED,
                serverConflictSnapshot = competing
            )
            openConflictDraft(updatedLocal, competing)
        }
    }

    private fun commitThreeWayMerge() {
        val merge = _state.value.activeMerge ?: return
        val localRec = merge.localInspection.record
        val serverRec = merge.serverRecord

        val localAnswers = localRec.checklistAnswers.associateBy { it.questionId }
        val serverAnswers = serverRec.checklistAnswers.associateBy { it.questionId }
        val allQuestionIds = (localAnswers.keys + serverAnswers.keys).sorted()
        val mergedAnswers = allQuestionIds.mapNotNull { qid ->
            val useServer = merge.selectedFieldOrigin[qid] ?: false
            if (useServer) serverAnswers[qid] ?: localAnswers[qid] else localAnswers[qid] ?: serverAnswers[qid]
        }

        // Default additive union preserves safety defects logged by colleagues.
        val combinedPins = (localRec.pins + serverRec.pins)
            .distinctBy { it.pinId }
            .filter { it.pinId in merge.includedPinIds }
            .mapIndexed { idx, pin -> pin.copy(pinNumber = idx + 1) }

        val mergedSeverity = if (merge.useServerSeverity) serverRec.severity else localRec.severity
        val mergedRecord = localRec.copy(
            severity = mergedSeverity,
            checklistAnswers = mergedAnswers,
            pins = combinedPins
        )

        scope.launch {
            syncEngine.resolveConflictAndSync(
                mergedRecord = mergedRecord,
                serverVersion = serverRec.version,
                serverRecordHash = serverRec.recordHash
            )
            _state.update { it.copy(activeMerge = null, statusNote = "Merged revision sealed and re-queued") }
        }
    }
}

@Composable
fun OutboxConflictScreen(
    viewModel: OutboxConflictViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            if (effect == OutboxEffect.GoBack) onBack()
        }
    }

    val activeMerge = state.activeMerge
    if (activeMerge != null) {
        ThreeWayConflictResolverView(
            merge = activeMerge,
            onDispatch = viewModel::dispatch
        )
        return
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            StrataSecondaryButton(text = "BACK", onClick = { viewModel.dispatch(OutboxIntent.NavigateBack) })
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = "OUTBOX QUEUE",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                )
                Text(text = "Sync & Conflicts", style = StrataTypography.AppTypography.titleMedium)
            }
            StrataPrimaryButton(
                text = "SYNC",
                onClick = { viewModel.dispatch(OutboxIntent.ForceSyncNow) }
            )
        }

        state.statusNote?.let { note ->
            Text(text = note, style = StrataTypography.MonoData.copy(color = StrataColors.SyncingCyan))
        }

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            items(state.records, key = { it.record.recordId }) { item ->
                OutboxItemCard(
                    item = item,
                    onResolve = { viewModel.dispatch(OutboxIntent.OpenConflictResolver(item.record.recordId)) },
                    onSimulate409 = { viewModel.dispatch(OutboxIntent.SimulateDemoConflict(item.record.recordId)) }
                )
            }
            item {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "DIAGNOSTIC SYNC LOGS (${state.logs.size})",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.TextMuted)
                )
            }
            items(state.logs, key = { it.logId }) { log ->
                Text(
                    text = "[${log.outcome}] ${log.recordId} :: ${log.detail}",
                    style = StrataTypography.MonoData.copy(color = StrataColors.TextSecondary)
                )
            }
        }
    }
}

@Composable
private fun OutboxItemCard(
    item: LocalInspection,
    onResolve: () -> Unit,
    onSimulate409: () -> Unit
) {
    val color = when (item.syncState) {
        SyncState.SYNCED -> StrataColors.VerifiedEmerald
        SyncState.CONFLICT_DETECTED -> StrataColors.ConflictOrange
        SyncState.UPLOADING_MEDIA -> StrataColors.SyncingCyan
        SyncState.QUEUED_FOR_SYNC -> StrataColors.SafetyAmber
        SyncState.DRAFT -> StrataColors.TextMuted
    }
    StrataPanel(borderColor = color.copy(alpha = 0.6f), modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = "${item.record.recordId} (v${item.record.version})", style = StrataTypography.MonoData)
            StrataStatusBadge(item.syncState.name, color)
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "HASH: ${item.record.recordHash.take(SHORT_HASH_LENGTH)}... | " +
                "PINS: ${item.record.pins.size} | RETRIES: ${item.retryCount}",
            style = StrataTypography.MonoData.copy(color = StrataColors.TextSecondary)
        )
        Spacer(modifier = Modifier.height(10.dp))
        if (item.syncState == SyncState.CONFLICT_DETECTED) {
            StrataPrimaryButton(
                text = "Resolve HTTP 409 Conflict",
                onClick = onResolve,
                containerColor = StrataColors.ConflictOrange,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            StrataSecondaryButton(
                text = "Simulate HTTP 409 Conflict",
                onClick = onSimulate409,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
private fun ThreeWayConflictResolverView(
    merge: ConflictMergeDraft,
    onDispatch: (OutboxIntent) -> Unit
) {
    val local = merge.localInspection.record
    val server = merge.serverRecord
    val allPins = (local.pins + server.pins).distinctBy { it.pinId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            StrataSecondaryButton(text = "CANCEL", onClick = { onDispatch(OutboxIntent.DismissResolver) })
            Text(
                text = "HTTP 409 // THREE-WAY MERGE MATRIX",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.ConflictOrange),
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }

        LazyColumn(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                SeverityDiffCard(
                    localSeverity = local.severity,
                    serverSeverity = server.severity,
                    useServer = merge.useServerSeverity,
                    onSelect = { onDispatch(OutboxIntent.ToggleSeverityChoice(it)) }
                )
            }
            val localAns = local.checklistAnswers.associateBy { it.questionId }
            val serverAns = server.checklistAnswers.associateBy { it.questionId }
            val questionIds = (localAns.keys + serverAns.keys).sorted()
            items(questionIds, key = { it }) { qid ->
                AnswerDiffCard(
                    questionId = qid,
                    localAnswer = localAns[qid],
                    serverAnswer = serverAns[qid],
                    useServer = merge.selectedFieldOrigin[qid] ?: false,
                    onSelect = { useSrv -> onDispatch(OutboxIntent.ToggleFieldChoice(qid, useSrv)) }
                )
            }
            item {
                Text(
                    text = "DEFECT PINS ADDITIVE UNION MERGE (${allPins.size} TOTAL)",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                )
            }
            items(allPins, key = { it.pinId }) { pin ->
                PinMergeRow(
                    pin = pin,
                    fromServer = server.pins.any { it.pinId == pin.pinId },
                    included = pin.pinId in merge.includedPinIds,
                    onToggle = { onDispatch(OutboxIntent.TogglePinInclusion(pin.pinId)) }
                )
            }
        }

        StrataPrimaryButton(
            text = "Seal Merged v${server.version + 1} & Re-Queue",
            onClick = { onDispatch(OutboxIntent.ConfirmThreeWayMerge) },
            containerColor = StrataColors.VerifiedEmerald,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun SeverityDiffCard(
    localSeverity: SeverityLevel,
    serverSeverity: SeverityLevel,
    useServer: Boolean,
    onSelect: (Boolean) -> Unit
) {
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Text(text = "SEVERITY CLASSIFICATION", style = StrataTypography.MonoLabelSmall)
        Spacer(modifier = Modifier.height(6.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.weight(1f).clickable { onSelect(false) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = !useServer, onClick = { onSelect(false) })
                Text(text = "LOCAL: ${localSeverity.name}", style = StrataTypography.MonoData)
            }
            Row(
                modifier = Modifier.weight(1f).clickable { onSelect(true) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                RadioButton(selected = useServer, onClick = { onSelect(true) })
                Text(text = "SERVER: ${serverSeverity.name}", style = StrataTypography.MonoData)
            }
        }
    }
}

@Composable
private fun AnswerDiffCard(
    questionId: String,
    localAnswer: ChecklistAnswer?,
    serverAnswer: ChecklistAnswer?,
    useServer: Boolean,
    onSelect: (Boolean) -> Unit
) {
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Text(text = "FIELD: $questionId", style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber))
        Spacer(modifier = Modifier.height(4.dp))
        Row(modifier = Modifier.fillMaxWidth().clickable { onSelect(false) }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = !useServer, onClick = { onSelect(false) })
            Text(text = "YOUR LOG: ${localAnswer?.canonicalValue() ?: "(unset)"}", style = StrataTypography.MonoData)
        }
        Row(modifier = Modifier.fillMaxWidth().clickable { onSelect(true) }, verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = useServer, onClick = { onSelect(true) })
            Text(text = "SERVER:   ${serverAnswer?.canonicalValue() ?: "(unset)"}", style = StrataTypography.MonoData)
        }
    }
}

@Composable
private fun PinMergeRow(
    pin: DefectPin,
    fromServer: Boolean,
    included: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, StrataColors.HairlineBorder), StrataTokens.ControlShape)
            .clickable(onClick = onToggle)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Checkbox(checked = included, onCheckedChange = { onToggle() })
            Column {
                Text(text = "${pin.pinId} // ${pin.crackWidthMm}mm", style = StrataTypography.MonoData)
                Text(text = pin.notes, style = StrataTypography.AppTypography.bodyMedium)
            }
        }
        StrataStatusBadge(
            label = if (fromServer) "SERVER PIN" else "LOCAL PIN",
            accentColor = if (fromServer) StrataColors.ConflictOrange else StrataColors.SafetyAmber
        )
    }
}
