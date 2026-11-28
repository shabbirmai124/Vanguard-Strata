package io.vanguard.strata.field

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataStatusBadge
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.designsystem.SyncTelemetryTopBar
import io.vanguard.strata.client.model.CachedStructure
import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.client.model.SyncBannerStatus
import io.vanguard.strata.client.network.StrataRemoteApi
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.StructureCategory
import io.vanguard.strata.contracts.SyncState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

private const val SHORT_HASH_PREFIX_LENGTH = 10

data class StructureHubUiState(
    val searchQuery: String = "",
    val selectedCategory: StructureCategory? = null,
    val structures: List<CachedStructure> = emptyList(),
    val bannerStatus: SyncBannerStatus = SyncBannerStatus.OnlineVerified,
    val conflictCount: Int = 0,
    val queuedCount: Int = 0,
    val statusNotice: String? = null
)

sealed interface StructureHubIntent {
    data class SearchChanged(val query: String) : StructureHubIntent
    data class CategorySelected(val category: StructureCategory?) : StructureHubIntent
    data class OpenStructure(val structureId: String) : StructureHubIntent
    data object ForceSync : StructureHubIntent
    data object OpenOutbox : StructureHubIntent
    data object OpenCommandCenter : StructureHubIntent
    data object SignOut : StructureHubIntent
}

sealed interface StructureHubEffect {
    data class NavigateToBlueprint(val structureId: String) : StructureHubEffect
    data object NavigateToOutbox : StructureHubEffect
    data object NavigateToCommandCenter : StructureHubEffect
    data object SignedOut : StructureHubEffect
}

class StructureHubViewModel(
    localRepository: LocalLedgerRepository,
    private val syncEngine: SyncEngine,
    private val remoteApi: StrataRemoteApi,
    private val credentialStore: CredentialStore,
    private val coordinator: ActiveInspectionCoordinator,
    private val scope: CoroutineScope
) {
    private val searchQuery = MutableStateFlow("")
    private val selectedCategory = MutableStateFlow<StructureCategory?>(null)

    private val _effects = Channel<StructureHubEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    val state: StateFlow<StructureHubUiState> = combine(
        localRepository.observeStructures(),
        localRepository.observeOutboxRecords(),
        syncEngine.bannerStatus,
        searchQuery,
        selectedCategory
    ) { structures, outbox, banner, query, category ->
        val filtered = structures.filter { item ->
            val matchesQuery = query.isBlank() ||
                item.summary.structureCode.contains(query, ignoreCase = true) ||
                item.summary.title.contains(query, ignoreCase = true) ||
                item.summary.region.contains(query, ignoreCase = true)
            val matchesCategory = category == null || item.summary.category == category
            matchesQuery && matchesCategory
        }
        val conflicts = outbox.count { it.syncState == SyncState.CONFLICT_DETECTED }
        val queued = outbox.count {
            it.syncState == SyncState.QUEUED_FOR_SYNC || it.syncState == SyncState.UPLOADING_MEDIA
        }
        StructureHubUiState(
            searchQuery = query,
            selectedCategory = category,
            structures = filtered,
            bannerStatus = banner,
            conflictCount = conflicts,
            queuedCount = queued
        )
    }.stateIn(
        scope = scope,
        started = SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
        initialValue = StructureHubUiState()
    )

    fun dispatch(intent: StructureHubIntent) {
        when (intent) {
            is StructureHubIntent.SearchChanged -> searchQuery.value = intent.query
            is StructureHubIntent.CategorySelected -> selectedCategory.value = intent.category
            is StructureHubIntent.OpenStructure -> scope.launch {
                _effects.send(StructureHubEffect.NavigateToBlueprint(intent.structureId))
            }
            StructureHubIntent.ForceSync -> scope.launch {
                syncEngine.refreshStructuresFromRemote()
                syncEngine.onConnectivityRestored()
            }
            StructureHubIntent.OpenOutbox -> scope.launch {
                _effects.send(StructureHubEffect.NavigateToOutbox)
            }
            StructureHubIntent.OpenCommandCenter -> scope.launch {
                _effects.send(StructureHubEffect.NavigateToCommandCenter)
            }
            StructureHubIntent.SignOut -> scope.launch {
                val refreshToken = (credentialStore.readTokens() as? StrataResult.Success)?.data?.refreshToken
                if (!refreshToken.isNullOrBlank()) {
                    remoteApi.logout(refreshToken)
                }
                coordinator.clearSession()
                credentialStore.clearTokens()
                _effects.send(StructureHubEffect.SignedOut)
            }
        }
    }

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L
    }
}

@Composable
fun StructureHubScreen(
    viewModel: StructureHubViewModel,
    onOpenBlueprint: (String) -> Unit,
    onOpenOutbox: () -> Unit,
    onOpenCommandCenter: () -> Unit,
    onSignedOut: () -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is StructureHubEffect.NavigateToBlueprint -> onOpenBlueprint(effect.structureId)
                StructureHubEffect.NavigateToOutbox -> onOpenOutbox()
                StructureHubEffect.NavigateToCommandCenter -> onOpenCommandCenter()
                StructureHubEffect.SignedOut -> onSignedOut()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
    ) {
        SyncTelemetryTopBar(
            bannerStatus = state.bannerStatus,
            conflictCount = state.conflictCount,
            onSyncClicked = { viewModel.dispatch(StructureHubIntent.ForceSync) },
            onConflictClicked = { viewModel.dispatch(StructureHubIntent.OpenOutbox) }
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            HubHeaderActions(
                queuedCount = state.queuedCount,
                conflictCount = state.conflictCount,
                onOpenOutbox = { viewModel.dispatch(StructureHubIntent.OpenOutbox) },
                onOpenCommandCenter = { viewModel.dispatch(StructureHubIntent.OpenCommandCenter) },
                onSignOut = { viewModel.dispatch(StructureHubIntent.SignOut) }
            )

            OutlinedTextField(
                value = state.searchQuery,
                onValueChange = { viewModel.dispatch(StructureHubIntent.SearchChanged(it)) },
                label = { Text("Search assets") },
                singleLine = true,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = StrataColors.SafetyAmber,
                    unfocusedBorderColor = StrataColors.HairlineBorder,
                    focusedTextColor = StrataColors.TextPrimary,
                    unfocusedTextColor = StrataColors.TextPrimary
                ),
                modifier = Modifier.fillMaxWidth()
            )

            CategoryFilterStrip(
                selected = state.selectedCategory,
                onSelected = { viewModel.dispatch(StructureHubIntent.CategorySelected(it)) }
            )

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(state.structures, key = { it.summary.structureId }) { item ->
                    StructureAssetCard(
                        item = item,
                        onClick = { viewModel.dispatch(StructureHubIntent.OpenStructure(item.summary.structureId)) }
                    )
                }
            }
        }
    }
}

@Composable
private fun HubHeaderActions(
    queuedCount: Int,
    conflictCount: Int,
    onOpenOutbox: () -> Unit,
    onOpenCommandCenter: () -> Unit,
    onSignOut: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "STRUCTURE HUB",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            Text(
                text = "Assigned Assets",
                style = StrataTypography.AppTypography.titleMedium
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StrataSecondaryButton(
                text = if (conflictCount > 0) "OUTBOX ($conflictCount!)" else "OUTBOX ($queuedCount)",
                onClick = onOpenOutbox,
                borderColor = if (conflictCount > 0) StrataColors.ConflictOrange else StrataColors.HairlineBorder
            )
            StrataSecondaryButton(
                text = "CMD",
                onClick = onOpenCommandCenter,
                borderColor = StrataColors.SyncingCyan,
                contentColor = StrataColors.SyncingCyan
            )
            StrataSecondaryButton(text = "EXIT", onClick = onSignOut)
        }
    }
}

@Composable
private fun CategoryFilterStrip(
    selected: StructureCategory?,
    onSelected: (StructureCategory?) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        StrataSecondaryButton(
            text = "ALL",
            onClick = { onSelected(null) },
            borderColor = if (selected == null) StrataColors.SafetyAmber else StrataColors.HairlineBorder,
            contentColor = if (selected == null) StrataColors.SafetyAmber else StrataColors.TextSecondary
        )
        StructureCategory.entries.forEach { category ->
            val isSelected = selected == category
            StrataSecondaryButton(
                text = category.name,
                onClick = { onSelected(category) },
                borderColor = if (isSelected) StrataColors.SafetyAmber else StrataColors.HairlineBorder,
                contentColor = if (isSelected) StrataColors.SafetyAmber else StrataColors.TextSecondary
            )
        }
    }
}

@Composable
private fun StructureAssetCard(
    item: CachedStructure,
    onClick: () -> Unit
) {
    val summary = item.summary
    val isGenesis = summary.latestRecordHash == LedgerHasher.GENESIS_HASH
    StrataPanel(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "${summary.structureCode} // ${summary.category.name}",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            StrataStatusBadge(
                label = if (item.isBlueprintCachedOffline) "BLUEPRINT CACHED" else "VECTOR READY",
                accentColor = StrataColors.VerifiedEmerald
            )
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = summary.title,
            style = StrataTypography.AppTypography.titleMedium.copy(fontWeight = FontWeight.Bold),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "REG: ${summary.region} | VER: v${summary.authoritativeVersion}",
                style = StrataTypography.MonoData.copy(color = StrataColors.TextSecondary)
            )
            Text(
                text = if (isGenesis) {
                    "CHAIN: GENESIS"
                } else {
                    "HASH: ${summary.latestRecordHash.take(SHORT_HASH_PREFIX_LENGTH)}"
                },
                style = StrataTypography.MonoData.copy(color = StrataColors.SyncingCyan)
            )
        }
    }
}
