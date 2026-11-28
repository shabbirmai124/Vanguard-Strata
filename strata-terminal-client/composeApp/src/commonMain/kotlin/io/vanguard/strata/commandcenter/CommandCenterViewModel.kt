package io.vanguard.strata.commandcenter

import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.model.CachedStructure
import io.vanguard.strata.client.network.StrataRemoteApi
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.contracts.ChainAuditReport
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.CreateStructureRequest
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.SeverityLevel
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.SyncState
import io.vanguard.strata.contracts.TelemetryEnvelope
import io.vanguard.strata.field.OfflineDemoSeed
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class CommandCenterTab {
    LIVE_OPERATIONS,
    BLUEPRINT_HEATMAP,
    AUDIT_CONSOLE,
    SCHEMA_BUILDER
}

data class TimelineInspectionSlice(
    val recordId: String,
    val version: Long,
    val capturedAtEpochMillis: Long,
    val inspectorName: String,
    val pins: List<DefectPin>
)

data class SchemaBuilderDraft(
    val structureCode: String = "DM-03",
    val title: String = "Kaptai Spillway Gate Bay #04",
    val category: StructureCategory = StructureCategory.DAM,
    val region: String = "CHITTAGONG-HILL",
    val centerLatitude: String = "22.495600",
    val centerLongitude: String = "92.226100",
    val fields: List<ChecklistFieldSchema> = listOf(
        ChecklistFieldSchema.SliderField(
            fieldId = "uplift_pressure_kpa",
            label = "Piezometric Uplift Pressure",
            required = true,
            minValue = 0f,
            maxValue = 250f,
            step = 1f,
            unitSuffix = "kPa"
        ),
        ChecklistFieldSchema.SegmentedGradeField(
            fieldId = "gate_seal_grade",
            label = "Radial Gate Elastomer Seal",
            required = true,
            options = listOf("CS1-Intact", "CS2-Weeping", "CS3-Torn", "CS4-Critical")
        ),
        ChecklistFieldSchema.HazardToggleField(
            fieldId = "spillway_lockout",
            label = "Immediate Gate Lockout Required",
            required = true,
            requireCommentWhenTrue = true
        )
    )
)

data class CommandCenterUiState(
    val activeTab: CommandCenterTab = CommandCenterTab.LIVE_OPERATIONS,
    val structures: List<CachedStructure> = emptyList(),
    val selectedRegion: String? = null,
    val selectedStructureId: String? = null,
    val wsConnected: Boolean = false,
    val liveFeed: List<TelemetryEnvelope> = emptyList(),
    val activeHazardAlert: TelemetryEnvelope.CriticalHazardAlert? = null,
    val timelineRecords: List<TimelineInspectionSlice> = emptyList(),
    val timelineProgress: Float = 1f,
    val chainRecords: List<InspectionLedgerRecord> = emptyList(),
    val auditReport: ChainAuditReport? = null,
    val exportedCertificate: String? = null,
    val builderDraft: SchemaBuilderDraft = SchemaBuilderDraft(),
    val statusBanner: String? = null
)

sealed interface CommandCenterIntent {
    data class SelectTab(val tab: CommandCenterTab) : CommandCenterIntent
    data class FilterRegion(val region: String?) : CommandCenterIntent
    data class SelectStructure(val structureId: String) : CommandCenterIntent
    data class ScrubTimeline(val progress: Float) : CommandCenterIntent
    data object VerifyCompleteChain : CommandCenterIntent
    data object JumpToHazardPin : CommandCenterIntent
    data object DismissHazardBanner : CommandCenterIntent
    data class UpdateBuilderCode(val code: String) : CommandCenterIntent
    data class UpdateBuilderTitle(val title: String) : CommandCenterIntent
    data class UpdateBuilderCategory(val category: StructureCategory) : CommandCenterIntent
    data class UpdateBuilderRegion(val region: String) : CommandCenterIntent
    data class AddBuilderField(val field: ChecklistFieldSchema) : CommandCenterIntent
    data class RemoveBuilderField(val fieldId: String) : CommandCenterIntent
    data object PublishNewStructure : CommandCenterIntent
    data object StartStream : CommandCenterIntent
    data object StopStream : CommandCenterIntent
    data object NavigateBackToFieldHub : CommandCenterIntent
}

sealed interface CommandCenterEffect {
    data object ReturnToFieldHub : CommandCenterEffect
}

class CommandCenterViewModel(
    private val localRepository: LocalLedgerRepository,
    private val remoteApi: StrataRemoteApi,
    private val syncEngine: SyncEngine,
    private val clock: StrataClock,
    private val scope: CoroutineScope,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    private val _state = MutableStateFlow(CommandCenterUiState())
    val state: StateFlow<CommandCenterUiState> = _state.asStateFlow()

    private val _effects = Channel<CommandCenterEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var streamJob: Job? = null
    private var loadChainJob: Job? = null

    init {
        scope.launch {
            localRepository.observeStructures().collect { list ->
                _state.update { current ->
                    val resolvedSelection = current.selectedStructureId ?: list.firstOrNull()?.summary?.structureId
                    current.copy(structures = list, selectedStructureId = resolvedSelection)
                }
            }
        }
    }

    fun dispatch(intent: CommandCenterIntent) {
        when (intent) {
            is CommandCenterIntent.SelectTab,
            is CommandCenterIntent.FilterRegion,
            is CommandCenterIntent.SelectStructure,
            is CommandCenterIntent.ScrubTimeline,
            CommandCenterIntent.JumpToHazardPin,
            CommandCenterIntent.DismissHazardBanner,
            CommandCenterIntent.NavigateBackToFieldHub -> dispatchNavigationAndSelection(intent)

            is CommandCenterIntent.UpdateBuilderCode,
            is CommandCenterIntent.UpdateBuilderTitle,
            is CommandCenterIntent.UpdateBuilderCategory,
            is CommandCenterIntent.UpdateBuilderRegion,
            is CommandCenterIntent.AddBuilderField,
            is CommandCenterIntent.RemoveBuilderField,
            CommandCenterIntent.PublishNewStructure -> dispatchBuilderIntent(intent)

            CommandCenterIntent.VerifyCompleteChain,
            CommandCenterIntent.StartStream,
            CommandCenterIntent.StopStream -> dispatchAuditAndStreamIntent(intent)
        }
    }

    private fun dispatchNavigationAndSelection(intent: CommandCenterIntent) {
        when (intent) {
            is CommandCenterIntent.SelectTab -> {
                _state.update { it.copy(activeTab = intent.tab) }
                if (intent.tab == CommandCenterTab.BLUEPRINT_HEATMAP ||
                    intent.tab == CommandCenterTab.AUDIT_CONSOLE
                ) {
                    loadChainForSelectedStructure()
                }
            }
            is CommandCenterIntent.FilterRegion -> _state.update { it.copy(selectedRegion = intent.region) }
            is CommandCenterIntent.SelectStructure -> {
                _state.update {
                    it.copy(
                        selectedStructureId = intent.structureId,
                        auditReport = null,
                        exportedCertificate = null
                    )
                }
                loadChainForSelectedStructure()
            }
            is CommandCenterIntent.ScrubTimeline -> _state.update {
                it.copy(timelineProgress = intent.progress.coerceIn(0f, 1f))
            }
            CommandCenterIntent.JumpToHazardPin -> {
                val hazard = _state.value.activeHazardAlert ?: return
                _state.update {
                    it.copy(
                        selectedStructureId = hazard.record.structureId,
                        activeTab = CommandCenterTab.BLUEPRINT_HEATMAP
                    )
                }
                loadChainForSelectedStructure()
            }
            CommandCenterIntent.DismissHazardBanner -> _state.update { it.copy(activeHazardAlert = null) }
            CommandCenterIntent.NavigateBackToFieldHub -> scope.launch {
                _effects.send(CommandCenterEffect.ReturnToFieldHub)
            }
            else -> Unit
        }
    }

    private fun dispatchBuilderIntent(intent: CommandCenterIntent) {
        when (intent) {
            is CommandCenterIntent.UpdateBuilderCode -> updateBuilder { copy(structureCode = intent.code) }
            is CommandCenterIntent.UpdateBuilderTitle -> updateBuilder { copy(title = intent.title) }
            is CommandCenterIntent.UpdateBuilderCategory -> updateBuilder { copy(category = intent.category) }
            is CommandCenterIntent.UpdateBuilderRegion -> updateBuilder { copy(region = intent.region) }
            is CommandCenterIntent.AddBuilderField -> updateBuilder { copy(fields = fields + intent.field) }
            is CommandCenterIntent.RemoveBuilderField -> updateBuilder {
                copy(fields = fields.filterNot { it.fieldId == intent.fieldId })
            }
            CommandCenterIntent.PublishNewStructure -> publishStructure()
            else -> Unit
        }
    }

    private fun dispatchAuditAndStreamIntent(intent: CommandCenterIntent) {
        when (intent) {
            CommandCenterIntent.VerifyCompleteChain -> runFullChainAudit()
            CommandCenterIntent.StartStream -> startWebSocketMonitor()
            CommandCenterIntent.StopStream -> {
                streamJob?.cancel()
                streamJob = null
                _state.update { it.copy(wsConnected = false) }
            }
            else -> Unit
        }
    }

    private fun updateBuilder(transform: SchemaBuilderDraft.() -> SchemaBuilderDraft) {
        _state.update { it.copy(builderDraft = it.builderDraft.transform()) }
    }

    private fun startWebSocketMonitor() {
        if (streamJob?.isActive == true) {
            return
        }
        streamJob = scope.launch {
            val refreshResult = syncEngine.refreshStructuresFromRemote()
            _state.update { it.copy(wsConnected = refreshResult is StrataResult.Success) }
            remoteApi.observeCommandStream().collect { envelope ->
                _state.update { current ->
                    val nextFeed = (listOf(envelope) + current.liveFeed).take(MAX_FEED_ITEMS)
                    val hazard = if (envelope is TelemetryEnvelope.CriticalHazardAlert) {
                        envelope
                    } else {
                        current.activeHazardAlert
                    }
                    current.copy(wsConnected = true, liveFeed = nextFeed, activeHazardAlert = hazard)
                }
                if (envelope is TelemetryEnvelope.NewInspection || envelope is TelemetryEnvelope.StructureCreated) {
                    syncEngine.refreshStructuresFromRemote()
                }
            }
            _state.update { it.copy(wsConnected = false) }
        }
    }

    private fun loadChainForSelectedStructure() {
        val structId = _state.value.selectedStructureId ?: return
        loadChainJob?.cancel()
        loadChainJob = scope.launch {
            val remoteChain = remoteApi.fetchChainForStructure(structId)
            val remoteRecords = (remoteChain as? StrataResult.Success)?.data.orEmpty()
            val effectiveRecords = if (remoteRecords.isNotEmpty()) {
                remoteRecords
            } else {
                val localSealed = localRepository.observeInspectionsForStructure(structId)
                    .first()
                    .filter { it.syncState != SyncState.DRAFT }
                    .map { it.record }
                localSealed.ifEmpty { buildOfflineSeedChain(structId) }
            }

            val slices = effectiveRecords.map { rec ->
                TimelineInspectionSlice(
                    recordId = rec.recordId,
                    version = rec.version,
                    capturedAtEpochMillis = rec.clientCapturedAtEpochMillis,
                    inspectorName = rec.inspectorName,
                    pins = rec.pins
                )
            }
            _state.update { it.copy(chainRecords = effectiveRecords, timelineRecords = slices) }
        }
    }

    private fun buildOfflineSeedChain(structId: String): List<InspectionLedgerRecord> {
        val localPins = OfflineDemoSeed.sampleHistoricalPins(structId)
        if (localPins.isEmpty()) {
            return emptyList()
        }
        val hash = LedgerHasher.computeHash(
            recordId = "seed-$structId-v1",
            structureId = structId,
            inspectorId = "user-inspector-demo",
            version = 1L,
            clientCapturedAtEpochMillis = SEED_TIMESTAMP_MS,
            latitude = DEFAULT_LAT,
            longitude = DEFAULT_LON,
            severity = SeverityLevel.MODERATE,
            checklistAnswers = emptyList(),
            pins = localPins,
            previousRecordHash = LedgerHasher.GENESIS_HASH
        )
        return listOf(
            InspectionLedgerRecord(
                recordId = "seed-$structId-v1",
                structureId = structId,
                inspectorId = "user-inspector-demo",
                inspectorName = "Eng. Tariq Rahman",
                version = 1L,
                clientCapturedAtEpochMillis = SEED_TIMESTAMP_MS,
                latitude = DEFAULT_LAT,
                longitude = DEFAULT_LON,
                severity = SeverityLevel.MODERATE,
                checklistAnswers = emptyList(),
                pins = localPins,
                previousRecordHash = LedgerHasher.GENESIS_HASH,
                recordHash = hash
            )
        )
    }

    private fun runFullChainAudit() {
        val structId = _state.value.selectedStructureId ?: return
        scope.launch {
            loadChainJob?.join()
            val records = _state.value.chainRecords
            val report = withContext(defaultDispatcher) {
                LedgerHasher.verifyChain(structId, records)
            }
            val cert = buildAuditCertificate(structId, report, clock.nowEpochMillis())
            _state.update { it.copy(auditReport = report, exportedCertificate = cert) }
        }
    }

    private fun publishStructure() {
        val draft = _state.value.builderDraft
        val lat = draft.centerLatitude.toDoubleOrNull() ?: DEFAULT_LAT
        val lon = draft.centerLongitude.toDoubleOrNull() ?: DEFAULT_LON
        val trimmedCode = draft.structureCode.trim()
        val trimmedTitle = draft.title.trim()
        val trimmedRegion = draft.region.trim()
        if (trimmedCode.isBlank() || trimmedTitle.isBlank()) {
            _state.update { it.copy(statusBanner = "Asset code and title are required") }
            return
        }
        scope.launch {
            val req = CreateStructureRequest(
                structureCode = trimmedCode,
                title = trimmedTitle,
                category = draft.category,
                region = trimmedRegion.ifBlank { "FIELD-SECTOR" },
                centerLatitude = lat,
                centerLongitude = lon,
                blueprintAssetUrl = "blueprint://${trimmedCode.lowercase()}",
                checklistSchema = draft.fields
            )
            when (val created = remoteApi.createStructure(req)) {
                is StrataResult.Success -> {
                    localRepository.upsertStructures(listOf(created.data))
                    _state.update {
                        it.copy(
                            selectedStructureId = created.data.structureId,
                            statusBanner = "Provisioned ${created.data.structureCode} to server and SQLDelight"
                        )
                    }
                }
                is StrataResult.Failure -> {
                    val failureError = created.error
                    val offlineFallback = failureError is io.vanguard.strata.contracts.StrataError.NetworkUnavailable ||
                        (failureError is io.vanguard.strata.contracts.StrataError.ServerFailure &&
                            failureError.statusCode >= HTTP_SERVER_ERROR_MIN)
                    if (offlineFallback) {
                        val offlineSummary = io.vanguard.strata.contracts.StructureSummary(
                            structureId = "struct-${trimmedCode.lowercase()}-${clock.nowEpochMillis()}",
                            structureCode = trimmedCode,
                            title = trimmedTitle,
                            category = draft.category,
                            region = req.region,
                            centerLatitude = lat,
                            centerLongitude = lon,
                            blueprintAssetUrl = req.blueprintAssetUrl,
                            checklistSchema = draft.fields,
                            authoritativeVersion = 0L,
                            latestRecordHash = LedgerHasher.GENESIS_HASH,
                            updatedAtEpochMillis = clock.nowEpochMillis()
                        )
                        localRepository.upsertStructures(listOf(offlineSummary))
                        _state.update {
                            it.copy(
                                selectedStructureId = offlineSummary.structureId,
                                statusBanner = "Provisioned ${offlineSummary.structureCode} offline to SQLDelight"
                            )
                        }
                    } else {
                        _state.update { it.copy(statusBanner = "Publish failed: ${created.error.message}") }
                    }
                }
            }
        }
    }

    private fun buildAuditCertificate(
        structureId: String,
        report: ChainAuditReport,
        generatedAtMs: Long
    ): String = buildString {
        appendLine("# VANGUARD STRATA // CRYPTOGRAPHIC COMPLIANCE AUDIT CERTIFICATE")
        appendLine("Structure ID : $structureId")
        appendLine("Generated At : $generatedAtMs (epoch ms)")
        appendLine("Chain Status : ${if (report.allValid) "VERIFIED" else "TAMPER DETECTED"}")
        appendLine("Blocks       : ${report.verifiedBlocks} / ${report.totalBlocks} valid")
        appendLine()
        report.blockResults.forEach { block ->
            val stateLabel = if (block.isValid) "VERIFIED" else "TAMPER DETECTED"
            appendLine("- v${block.version} [${block.recordId}] -> $stateLabel | hash=${block.recordHash}")
        }
    }

    companion object {
        private const val MAX_FEED_ITEMS = 60
        private const val DEFAULT_LAT = 23.4675
        private const val DEFAULT_LON = 90.2618
        private const val SEED_TIMESTAMP_MS = 1_764_316_000_000L
        private const val HTTP_SERVER_ERROR_MIN = 500
    }
}
