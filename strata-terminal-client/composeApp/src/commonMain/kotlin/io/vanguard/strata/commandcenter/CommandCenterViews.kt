package io.vanguard.strata.commandcenter

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.vanguard.strata.client.designsystem.BlueprintPinCanvas
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataPrimaryButton
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataStatusBadge
import io.vanguard.strata.client.designsystem.StrataTokens
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.model.CachedStructure
import io.vanguard.strata.contracts.ChainAuditReport
import io.vanguard.strata.contracts.ChecklistFieldSchema
import io.vanguard.strata.contracts.InspectionLedgerRecord
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.TelemetryEnvelope
import kotlin.math.roundToInt

private const val COORD_DECIMALS = 6
private const val SHORT_HASH_LEN = 16
private const val SLIDER_MAX_DEFORMATION = 50f
private const val SLIDER_STEP = 0.5f
private const val COMPACT_BREAKPOINT_DP = 800
private const val COMPACT_TICKER_HEIGHT_DP = 164
private const val COMPACT_CERT_HEIGHT_DP = 210

@Composable
fun CommandCenterScreen(
    viewModel: CommandCenterViewModel,
    onReturnToFieldHub: () -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            if (effect == CommandCenterEffect.ReturnToFieldHub) {
                onReturnToFieldHub()
            }
        }
    }

    DisposableEffect(Unit) {
        viewModel.dispatch(CommandCenterIntent.StartStream)
        onDispose { viewModel.dispatch(CommandCenterIntent.StopStream) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
            .onPreviewKeyEvent { keyEvent ->
                handleDesktopTabShortcut(keyEvent, state.activeTab, viewModel::dispatch)
            }
    ) {
        CommandCenterTopHeader(
            activeTab = state.activeTab,
            wsConnected = state.wsConnected,
            onSelectTab = { viewModel.dispatch(CommandCenterIntent.SelectTab(it)) },
            onBack = { viewModel.dispatch(CommandCenterIntent.NavigateBackToFieldHub) }
        )

        state.activeHazardAlert?.let { alert ->
            CriticalHazardBanner(
                alert = alert,
                onJump = { viewModel.dispatch(CommandCenterIntent.JumpToHazardPin) },
                onDismiss = { viewModel.dispatch(CommandCenterIntent.DismissHazardBanner) }
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth().padding(14.dp)) {
            when (state.activeTab) {
                CommandCenterTab.LIVE_OPERATIONS -> LiveOperationsBoard(state, viewModel::dispatch)
                CommandCenterTab.BLUEPRINT_HEATMAP -> BlueprintHeatmapView(state, viewModel::dispatch)
                CommandCenterTab.AUDIT_CONSOLE -> LedgerAuditConsole(state, viewModel::dispatch)
                CommandCenterTab.SCHEMA_BUILDER -> StructureSchemaBuilderView(state, viewModel::dispatch)
            }
        }
    }
}

private fun handleDesktopTabShortcut(
    keyEvent: androidx.compose.ui.input.key.KeyEvent,
    activeTab: CommandCenterTab,
    onDispatch: (CommandCenterIntent) -> Unit
): Boolean {
    if (keyEvent.type != KeyEventType.KeyDown || activeTab == CommandCenterTab.SCHEMA_BUILDER) {
        return false
    }
    val tab = when (keyEvent.key) {
        Key.One -> CommandCenterTab.LIVE_OPERATIONS
        Key.Two -> CommandCenterTab.BLUEPRINT_HEATMAP
        Key.Three -> CommandCenterTab.AUDIT_CONSOLE
        Key.Four -> CommandCenterTab.SCHEMA_BUILDER
        else -> null
    }
    return if (tab != null) {
        onDispatch(CommandCenterIntent.SelectTab(tab))
        true
    } else {
        false
    }
}

@Composable
private fun CommandCenterTopHeader(
    activeTab: CommandCenterTab,
    wsConnected: Boolean,
    onSelectTab: (CommandCenterTab) -> Unit,
    onBack: () -> Unit
) {
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .background(StrataColors.SlateSurface)
            .border(BorderStroke(1.dp, StrataColors.HairlineBorder))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        val compact = maxWidth < COMPACT_BREAKPOINT_DP.dp
        if (compact) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                CommandCenterHeaderBrand(wsConnected = wsConnected, onBack = onBack)
                CommandCenterTabsRow(
                    activeTab = activeTab,
                    onSelectTab = onSelectTab,
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                CommandCenterHeaderBrand(wsConnected = wsConnected, onBack = onBack)
                CommandCenterTabsRow(activeTab = activeTab, onSelectTab = onSelectTab)
            }
        }
    }
}

@Composable
private fun CommandCenterHeaderBrand(
    wsConnected: Boolean,
    onBack: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StrataSecondaryButton(text = "FIELD MODE", onClick = onBack)
        Column {
            Text(
                text = "COMMAND CENTER",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            Text(
                text = if (wsConnected) "LIVE STREAM" else "OFFLINE",
                style = StrataTypography.MonoData.copy(
                    color = if (wsConnected) StrataColors.VerifiedEmerald else StrataColors.ConflictOrange
                )
            )
        }
    }
}

@Composable
private fun CommandCenterTabsRow(
    activeTab: CommandCenterTab,
    onSelectTab: (CommandCenterTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        CommandCenterTab.entries.forEach { tab ->
            val selected = tab == activeTab
            val shortLabel = when (tab) {
                CommandCenterTab.LIVE_OPERATIONS -> "OPS"
                CommandCenterTab.BLUEPRINT_HEATMAP -> "HEATMAP"
                CommandCenterTab.AUDIT_CONSOLE -> "AUDIT"
                CommandCenterTab.SCHEMA_BUILDER -> "SCHEMA"
            }
            StrataSecondaryButton(
                text = shortLabel,
                onClick = { onSelectTab(tab) },
                borderColor = if (selected) StrataColors.SafetyAmber else StrataColors.HairlineBorder,
                contentColor = if (selected) StrataColors.SafetyAmber else StrataColors.TextSecondary
            )
        }
    }
}

@Composable
private fun CriticalHazardBanner(
    alert: TelemetryEnvelope.CriticalHazardAlert,
    onJump: () -> Unit,
    onDismiss: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(StrataColors.TextPrimary)
            .border(BorderStroke(1.dp, StrataColors.TextPrimary))
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "CRITICAL HAZARD [${alert.structureCode}] · ${alert.summary}",
            style = StrataTypography.MonoData.copy(color = StrataColors.SlateSurface, fontWeight = FontWeight.Bold),
            modifier = Modifier.weight(1f)
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StrataPrimaryButton(
                text = "JUMP TO PIN",
                onClick = onJump,
                containerColor = StrataColors.SlateSurface,
                contentColor = StrataColors.TextPrimary
            )
            StrataSecondaryButton(
                text = "DISMISS",
                onClick = onDismiss,
                borderColor = StrataColors.SlateSurface,
                contentColor = StrataColors.SlateSurface,
                containerColor = StrataColors.TextPrimary
            )
        }
    }
}

@Composable
private fun LiveOperationsBoard(
    state: CommandCenterUiState,
    onDispatch: (CommandCenterIntent) -> Unit
) {
    val regions = state.structures.map { it.summary.region }.distinct().sorted()
    val filtered = state.structures.filter {
        state.selectedRegion == null || it.summary.region == state.selectedRegion
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        if (maxWidth < COMPACT_BREAKPOINT_DP.dp) {
            Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    StrataSecondaryButton(
                        text = "ALL (${state.structures.size})",
                        onClick = { onDispatch(CommandCenterIntent.FilterRegion(null)) },
                        borderColor = if (state.selectedRegion == null) {
                            StrataColors.SafetyAmber
                        } else {
                            StrataColors.HairlineBorder
                        }
                    )
                    regions.forEach { region ->
                        StrataSecondaryButton(
                            text = region,
                            onClick = { onDispatch(CommandCenterIntent.FilterRegion(region)) },
                            borderColor = if (state.selectedRegion == region) {
                                StrataColors.SafetyAmber
                            } else {
                                StrataColors.HairlineBorder
                            }
                        )
                    }
                }
                OperationsAssetColumn(
                    structures = filtered,
                    selectedStructureId = state.selectedStructureId,
                    onSelectStructure = { onDispatch(CommandCenterIntent.SelectStructure(it)) },
                    modifier = Modifier.weight(1f).fillMaxWidth()
                )
                TelemetryTickerPanel(
                    liveFeed = state.liveFeed,
                    modifier = Modifier.fillMaxWidth().height(COMPACT_TICKER_HEIGHT_DP.dp)
                )
            }
        } else {
            Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RegionFilterRail(
                    regions = regions,
                    totalCount = state.structures.size,
                    selectedRegion = state.selectedRegion,
                    onSelectRegion = { onDispatch(CommandCenterIntent.FilterRegion(it)) }
                )
                OperationsAssetColumn(
                    structures = filtered,
                    selectedStructureId = state.selectedStructureId,
                    onSelectStructure = { onDispatch(CommandCenterIntent.SelectStructure(it)) },
                    modifier = Modifier.weight(1f).fillMaxHeight()
                )
                TelemetryTickerPanel(
                    liveFeed = state.liveFeed,
                    modifier = Modifier.width(320.dp).fillMaxHeight()
                )
            }
        }
    }
}

@Composable
private fun RegionFilterRail(
    regions: List<String>,
    totalCount: Int,
    selectedRegion: String?,
    onSelectRegion: (String?) -> Unit
) {
    StrataPanel(modifier = Modifier.width(220.dp).fillMaxHeight()) {
        Text(text = "CORRIDORS", style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber))
        Spacer(modifier = Modifier.height(10.dp))
        StrataSecondaryButton(
            text = "ALL REGIONS ($totalCount)",
            onClick = { onSelectRegion(null) },
            borderColor = if (selectedRegion == null) StrataColors.SafetyAmber else StrataColors.HairlineBorder,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(8.dp))
        regions.forEach { region ->
            StrataSecondaryButton(
                text = region,
                onClick = { onSelectRegion(region) },
                borderColor = if (selectedRegion == region) {
                    StrataColors.SafetyAmber
                } else {
                    StrataColors.HairlineBorder
                },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(6.dp))
        }
    }
}

@Composable
private fun OperationsAssetColumn(
    structures: List<CachedStructure>,
    selectedStructureId: String?,
    onSelectStructure: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        items(structures, key = { it.summary.structureId }) { cached ->
            val s = cached.summary
            val isSelected = s.structureId == selectedStructureId
            StrataPanel(
                borderColor = if (isSelected) StrataColors.SafetyAmber else StrataColors.HairlineBorder,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectStructure(s.structureId) }
            ) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(
                        text = "${s.structureCode} // ${s.category.name}",
                        style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                    )
                    StrataStatusBadge("AUTH v${s.authoritativeVersion}", StrataColors.VerifiedEmerald)
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(text = s.title, style = StrataTypography.AppTypography.titleMedium)
                Spacer(modifier = Modifier.height(6.dp))
                val lat = LedgerHasher.formatFixed(s.centerLatitude, COORD_DECIMALS)
                val lon = LedgerHasher.formatFixed(s.centerLongitude, COORD_DECIMALS)
                Text(
                    text = "COORD: $lat, $lon | HASH: ${s.latestRecordHash.take(SHORT_HASH_LEN)}",
                    style = StrataTypography.MonoData.copy(color = StrataColors.TextSecondary)
                )
            }
        }
    }
}

@Composable
private fun TelemetryTickerPanel(
    liveFeed: List<TelemetryEnvelope>,
    modifier: Modifier = Modifier
) {
    StrataPanel(modifier = modifier) {
        Text(
            text = "INCOMING TELEMETRY TICKER",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SyncingCyan)
        )
        Spacer(modifier = Modifier.height(10.dp))
        if (liveFeed.isEmpty()) {
            Text(
                text = "Listening on /ws/v1/command-stream for live field ledger commits...",
                style = StrataTypography.AppTypography.bodyMedium
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(liveFeed) { event ->
                    TelemetryFeedItemCard(event)
                }
            }
        }
    }
}

@Composable
private fun TelemetryFeedItemCard(event: TelemetryEnvelope) {
    val (badge, accent, detail) = when (event) {
        is TelemetryEnvelope.NewInspection ->
            Triple("SYNC ACCEPTED", StrataColors.VerifiedEmerald, "${event.structureCode} v${event.record.version}")
        is TelemetryEnvelope.CriticalHazardAlert ->
            Triple("CRITICAL HAZARD", StrataColors.HazardCrimson, event.summary)
        is TelemetryEnvelope.TamperAttemptBlocked ->
            Triple("TAMPER BLOCKED", StrataColors.HazardCrimson, "struct=${event.structureId}")
        is TelemetryEnvelope.StructureCreated ->
            Triple("NEW ASSET", StrataColors.SyncingCyan, event.structure.structureCode)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, accent.copy(alpha = 0.5f)), StrataTokens.ControlShape)
            .padding(8.dp)
    ) {
        StrataStatusBadge(badge, accent)
        Spacer(modifier = Modifier.height(4.dp))
        Text(text = detail, style = StrataTypography.MonoData)
    }
}

@Composable
private fun BlueprintHeatmapView(
    state: CommandCenterUiState,
    onDispatch: (CommandCenterIntent) -> Unit
) {
    val structure = state.structures.firstOrNull { it.summary.structureId == state.selectedStructureId }?.summary
    val slices = state.timelineRecords
    val visibleCount = if (slices.isEmpty()) {
        0
    } else {
        (slices.size * state.timelineProgress).roundToInt().coerceIn(1, slices.size)
    }
    val visiblePins = slices.take(visibleCount).flatMap { it.pins }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = "BLUEPRINT DEFECT HEATMAP // ${structure?.structureCode ?: "NONE"}",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            Text(
                text = "TIMELINE BLOCKS: $visibleCount / ${slices.size} | PINS: ${visiblePins.size}",
                style = StrataTypography.MonoData.copy(color = StrataColors.SyncingCyan)
            )
        }
        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (structure != null) {
                BlueprintPinCanvas(
                    category = structure.category,
                    historicalPins = visiblePins,
                    draftPins = emptyList(),
                    showHistoricalLayer = true
                )
            }
        }
        StrataPanel(modifier = Modifier.fillMaxWidth()) {
            Text(text = "CHRONOLOGICAL TIMELINE SCRUBBER", style = StrataTypography.MonoLabelSmall)
            Slider(
                value = state.timelineProgress,
                onValueChange = { onDispatch(CommandCenterIntent.ScrubTimeline(it)) },
                colors = SliderDefaults.colors(
                    thumbColor = StrataColors.SafetyAmber,
                    activeTrackColor = StrataColors.SafetyAmber
                )
            )
        }
    }
}

@Composable
private fun LedgerAuditConsole(
    state: CommandCenterUiState,
    onDispatch: (CommandCenterIntent) -> Unit
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "AUDIT CHAIN",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                )
                Text(
                    text = "SHA-256 Chain (${state.chainRecords.size} blocks)",
                    style = StrataTypography.AppTypography.titleMedium
                )
            }
            StrataPrimaryButton(
                text = "Verify Chain",
                onClick = { onDispatch(CommandCenterIntent.VerifyCompleteChain) }
            )
        }

        state.auditReport?.let { report -> AuditSummaryBanner(report) }

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            if (maxWidth < COMPACT_BREAKPOINT_DP.dp) {
                Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AuditBlocksColumn(
                        chainRecords = state.chainRecords,
                        auditReport = state.auditReport,
                        modifier = Modifier.weight(1f).fillMaxWidth()
                    )
                    AuditCertificatePanel(
                        certificate = state.exportedCertificate,
                        modifier = Modifier.fillMaxWidth().height(COMPACT_CERT_HEIGHT_DP.dp)
                    )
                }
            } else {
                Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AuditBlocksColumn(
                        chainRecords = state.chainRecords,
                        auditReport = state.auditReport,
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                    AuditCertificatePanel(
                        certificate = state.exportedCertificate,
                        modifier = Modifier.weight(1f).fillMaxHeight()
                    )
                }
            }
        }
    }
}

@Composable
private fun AuditSummaryBanner(report: ChainAuditReport) {
    val accent = if (report.allValid) StrataColors.VerifiedEmerald else StrataColors.HazardCrimson
    StrataPanel(borderColor = accent, modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val statusText = if (report.allValid) "SHA-256 CHAIN VERIFIED" else "TAMPER DETECTED"
            Text(
                text = "$statusText (${report.verifiedBlocks}/${report.totalBlocks})",
                style = StrataTypography.MonoData.copy(color = accent, fontWeight = FontWeight.Bold)
            )
            StrataStatusBadge(
                label = if (report.allValid) "VERIFIED" else "BROKEN",
                accentColor = accent
            )
        }
    }
}

@Composable
private fun AuditBlocksColumn(
    chainRecords: List<InspectionLedgerRecord>,
    auditReport: ChainAuditReport?,
    modifier: Modifier = Modifier
) {
    LazyColumn(modifier = modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(chainRecords, key = { it.recordId }) { rec ->
            val blockAudit = auditReport?.blockResults?.firstOrNull { it.recordId == rec.recordId }
            val accent = when (blockAudit?.isValid) {
                true -> StrataColors.VerifiedEmerald
                false -> StrataColors.HazardCrimson
                null -> StrataColors.HairlineBorder
            }
            StrataPanel(borderColor = accent, modifier = Modifier.fillMaxWidth()) {
                Text(text = "BLOCK v${rec.version} // ${rec.recordId}", style = StrataTypography.MonoData)
                Text(text = "INSPECTOR: ${rec.inspectorName}", style = StrataTypography.MonoData)
                Text(text = "PREV: ${rec.previousRecordHash}", style = StrataTypography.MonoData)
                Text(
                    text = "HASH: ${rec.recordHash}",
                    style = StrataTypography.MonoData.copy(color = StrataColors.SafetyAmber)
                )
            }
        }
    }
}

@Composable
private fun AuditCertificatePanel(
    certificate: String?,
    modifier: Modifier = Modifier
) {
    StrataPanel(modifier = modifier) {
        Text(
            text = "COMPLIANCE AUDIT CERTIFICATE (MARKDOWN)",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SyncingCyan)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = certificate ?: "Run chain verification to generate a deterministic compliance audit certificate.",
            style = StrataTypography.MonoData,
            modifier = Modifier.verticalScroll(rememberScrollState())
        )
    }
}

@Composable
private fun StructureSchemaBuilderView(
    state: CommandCenterUiState,
    onDispatch: (CommandCenterIntent) -> Unit
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        if (maxWidth < COMPACT_BREAKPOINT_DP.dp) {
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                BuilderFormColumn(
                    draft = state.builderDraft,
                    statusBanner = state.statusBanner,
                    onDispatch = onDispatch,
                    scrollable = false,
                    modifier = Modifier.fillMaxWidth()
                )
                MobileChecklistPreviewPane(
                    draft = state.builderDraft,
                    onRemoveField = { fieldId -> onDispatch(CommandCenterIntent.RemoveBuilderField(fieldId)) },
                    scrollable = false,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else {
            Row(modifier = Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                BuilderFormColumn(
                    draft = state.builderDraft,
                    statusBanner = state.statusBanner,
                    onDispatch = onDispatch,
                    scrollable = true,
                    modifier = Modifier.weight(1f)
                )
                MobileChecklistPreviewPane(
                    draft = state.builderDraft,
                    onRemoveField = { fieldId -> onDispatch(CommandCenterIntent.RemoveBuilderField(fieldId)) },
                    scrollable = true,
                    modifier = Modifier.width(360.dp).fillMaxHeight()
                )
            }
        }
    }
}

@Composable
private fun BuilderFormColumn(
    draft: SchemaBuilderDraft,
    statusBanner: String?,
    onDispatch: (CommandCenterIntent) -> Unit,
    scrollable: Boolean = true,
    modifier: Modifier = Modifier
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = StrataColors.SafetyAmber,
        unfocusedBorderColor = StrataColors.HairlineBorder,
        focusedTextColor = StrataColors.TextPrimary,
        unfocusedTextColor = StrataColors.TextPrimary
    )
    Column(
        modifier = if (scrollable) modifier.verticalScroll(rememberScrollState()) else modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        StrataPanel(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "ASSET PROVISIONING & CHECKLIST DESIGNER",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = draft.structureCode,
                onValueChange = { onDispatch(CommandCenterIntent.UpdateBuilderCode(it)) },
                label = { Text("Asset Code (e.g. DM-03)") },
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = draft.title,
                onValueChange = { onDispatch(CommandCenterIntent.UpdateBuilderTitle(it)) },
                label = { Text("Infrastructure Element Title") },
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(8.dp))
            OutlinedTextField(
                value = draft.region,
                onValueChange = { onDispatch(CommandCenterIntent.UpdateBuilderRegion(it)) },
                label = { Text("Regional Corridor") },
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(10.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                StructureCategory.entries.forEach { cat ->
                    StrataSecondaryButton(
                        text = cat.name,
                        onClick = { onDispatch(CommandCenterIntent.UpdateBuilderCategory(cat)) },
                        borderColor = if (draft.category == cat) {
                            StrataColors.SafetyAmber
                        } else {
                            StrataColors.HairlineBorder
                        },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        BuilderActionButtons(draftSize = draft.fields.size, onDispatch = onDispatch)
        statusBanner?.let { banner ->
            Text(text = banner, style = StrataTypography.MonoData.copy(color = StrataColors.VerifiedEmerald))
        }
    }
}

@Composable
private fun BuilderActionButtons(
    draftSize: Int,
    onDispatch: (CommandCenterIntent) -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StrataSecondaryButton(
            text = "+ SLIDER",
            onClick = {
                onDispatch(
                    CommandCenterIntent.AddBuilderField(
                        ChecklistFieldSchema.SliderField(
                            fieldId = "field_${draftSize + 1}",
                            label = "Measured Deformation (mm)",
                            minValue = 0f,
                            maxValue = SLIDER_MAX_DEFORMATION,
                            step = SLIDER_STEP,
                            unitSuffix = "mm"
                        )
                    )
                )
            },
            modifier = Modifier.weight(1f)
        )
        StrataSecondaryButton(
            text = "+ GRADE",
            onClick = {
                onDispatch(
                    CommandCenterIntent.AddBuilderField(
                        ChecklistFieldSchema.SegmentedGradeField(
                            fieldId = "grade_${draftSize + 1}",
                            label = "Condition Grade",
                            options = listOf("CS1-Good", "CS2-Fair", "CS3-Poor", "CS4-Severe")
                        )
                    )
                )
            },
            modifier = Modifier.weight(1f)
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        StrataSecondaryButton(
            text = "+ HAZARD",
            onClick = {
                onDispatch(
                    CommandCenterIntent.AddBuilderField(
                        ChecklistFieldSchema.HazardToggleField(
                            fieldId = "hazard_${draftSize + 1}",
                            label = "Immediate Safety Restriction",
                            requireCommentWhenTrue = true
                        )
                    )
                )
            },
            modifier = Modifier.weight(1f)
        )
        StrataSecondaryButton(
            text = "+ NOTE",
            onClick = {
                onDispatch(
                    CommandCenterIntent.AddBuilderField(
                        ChecklistFieldSchema.TextNoteField(
                            fieldId = "note_${draftSize + 1}",
                            label = "Inspection Observation"
                        )
                    )
                )
            },
            modifier = Modifier.weight(1f)
        )
    }
    StrataPrimaryButton(
        text = "Publish Asset & Schema",
        onClick = { onDispatch(CommandCenterIntent.PublishNewStructure) },
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun MobileChecklistPreviewPane(
    draft: SchemaBuilderDraft,
    onRemoveField: (String) -> Unit,
    scrollable: Boolean = true,
    modifier: Modifier = Modifier
) {
    StrataPanel(
        borderColor = StrataColors.SyncingCyan,
        modifier = modifier
    ) {
        Text(
            text = "ANDROID MOBILE FORM PREVIEW",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SyncingCyan)
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(text = "${draft.structureCode} // ${draft.title}", style = StrataTypography.AppTypography.titleMedium)
        Spacer(modifier = Modifier.height(10.dp))
        if (scrollable) {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(draft.fields, key = { it.fieldId }) { field ->
                    PreviewFieldCard(field = field, onRemoveField = onRemoveField)
                }
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                draft.fields.forEach { field ->
                    PreviewFieldCard(field = field, onRemoveField = onRemoveField)
                }
            }
        }
    }
}

@Composable
private fun PreviewFieldCard(
    field: ChecklistFieldSchema,
    onRemoveField: (String) -> Unit
) {
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(text = field.label, style = StrataTypography.AppTypography.bodyMedium)
            Text(
                text = "RM",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.HazardCrimson),
                modifier = Modifier.clickable { onRemoveField(field.fieldId) }
            )
        }
        Text(
            text = field::class.simpleName ?: "Field",
            style = StrataTypography.MonoData.copy(color = StrataColors.TextMuted)
        )
    }
}
