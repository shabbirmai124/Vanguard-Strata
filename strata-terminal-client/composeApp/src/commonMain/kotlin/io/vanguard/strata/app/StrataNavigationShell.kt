package io.vanguard.strata.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.VanguardStrataTheme
import io.vanguard.strata.commandcenter.CommandCenterScreen
import io.vanguard.strata.commandcenter.CommandCenterViewModel
import io.vanguard.strata.contracts.UserRole
import io.vanguard.strata.field.AuthScreen
import io.vanguard.strata.field.AuthViewModel
import io.vanguard.strata.field.BlueprintWorkspaceScreen
import io.vanguard.strata.field.BlueprintWorkspaceViewModel
import io.vanguard.strata.field.BootIntegrityScreen
import io.vanguard.strata.field.BootIntegrityViewModel
import io.vanguard.strata.field.ChecklistSealerScreen
import io.vanguard.strata.field.ChecklistSealerViewModel
import io.vanguard.strata.field.CrackMarkupStudioScreen
import io.vanguard.strata.field.CrackMarkupViewModel
import io.vanguard.strata.field.DiagnosticsSuiteScreen
import io.vanguard.strata.field.DiagnosticsViewModel
import io.vanguard.strata.field.OutboxConflictScreen
import io.vanguard.strata.field.OutboxConflictViewModel
import io.vanguard.strata.field.StructureHubScreen
import io.vanguard.strata.field.StructureHubViewModel

sealed interface StrataRoute {
    data object Boot : StrataRoute
    data object Auth : StrataRoute
    data object StructureHub : StrataRoute
    data class BlueprintWorkspace(val structureId: String) : StrataRoute
    data class Diagnostics(val structureId: String) : StrataRoute
    data class CrackMarkup(val structureId: String) : StrataRoute
    data class ChecklistSealer(val structureId: String) : StrataRoute
    data object OutboxConflict : StrataRoute
    data object CommandCenter : StrataRoute
}

data class StrataAppDependencies(
    val bootViewModel: BootIntegrityViewModel,
    val authViewModel: AuthViewModel,
    val structureHubViewModel: StructureHubViewModel,
    val blueprintViewModel: BlueprintWorkspaceViewModel,
    val diagnosticsViewModel: DiagnosticsViewModel,
    val crackMarkupViewModel: CrackMarkupViewModel,
    val checklistSealerViewModel: ChecklistSealerViewModel,
    val outboxConflictViewModel: OutboxConflictViewModel,
    val commandCenterViewModel: CommandCenterViewModel
)

fun previousRouteFor(route: StrataRoute): StrataRoute? = when (route) {
    is StrataRoute.BlueprintWorkspace -> StrataRoute.StructureHub
    is StrataRoute.Diagnostics -> StrataRoute.BlueprintWorkspace(route.structureId)
    is StrataRoute.CrackMarkup -> StrataRoute.BlueprintWorkspace(route.structureId)
    is StrataRoute.ChecklistSealer -> StrataRoute.BlueprintWorkspace(route.structureId)
    StrataRoute.OutboxConflict -> StrataRoute.StructureHub
    StrataRoute.CommandCenter -> StrataRoute.StructureHub
    StrataRoute.Boot, StrataRoute.Auth, StrataRoute.StructureHub -> null
}

@Composable
fun VanguardStrataRoot(
    deps: StrataAppDependencies,
    isHostStarted: Boolean = true,
    preferCommandCenterForSupervisor: Boolean = false,
    onBackActionChanged: ((() -> Unit)?) -> Unit = {}
) {
    var route by remember { mutableStateOf<StrataRoute>(StrataRoute.Boot) }

    androidx.compose.runtime.LaunchedEffect(route) {
        val parent = previousRouteFor(route)
        onBackActionChanged(parent?.let { target -> { route = target } })
    }

    VanguardStrataTheme {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(StrataColors.ObsidianBg)
                .safeDrawingPadding()
        ) {
            when (val current = route) {
                StrataRoute.Boot -> BootIntegrityScreen(
                    viewModel = deps.bootViewModel,
                    onNavigateToAuth = { route = StrataRoute.Auth },
                    onNavigateToWorkspace = { role ->
                        route = if (preferCommandCenterForSupervisor && role == UserRole.SUPERVISOR) {
                            StrataRoute.CommandCenter
                        } else {
                            StrataRoute.StructureHub
                        }
                    }
                )
                StrataRoute.Auth -> AuthScreen(
                    viewModel = deps.authViewModel,
                    onAuthenticated = { role, _ ->
                        route = if (role == UserRole.SUPERVISOR) {
                            StrataRoute.CommandCenter
                        } else {
                            StrataRoute.StructureHub
                        }
                    }
                )
                StrataRoute.StructureHub -> StructureHubScreen(
                    viewModel = deps.structureHubViewModel,
                    onOpenBlueprint = { id -> route = StrataRoute.BlueprintWorkspace(id) },
                    onOpenOutbox = { route = StrataRoute.OutboxConflict },
                    onOpenCommandCenter = { route = StrataRoute.CommandCenter },
                    onSignedOut = { route = StrataRoute.Auth }
                )
                is StrataRoute.BlueprintWorkspace -> BlueprintWorkspaceScreen(
                    structureId = current.structureId,
                    viewModel = deps.blueprintViewModel,
                    onOpenDiagnostics = { route = StrataRoute.Diagnostics(current.structureId) },
                    onOpenCameraMarkup = { route = StrataRoute.CrackMarkup(current.structureId) },
                    onOpenChecklist = { route = StrataRoute.ChecklistSealer(current.structureId) },
                    onBack = { route = StrataRoute.StructureHub }
                )
                is StrataRoute.Diagnostics -> DiagnosticsSuiteScreen(
                    viewModel = deps.diagnosticsViewModel,
                    isHostStarted = isHostStarted,
                    onBack = { route = StrataRoute.BlueprintWorkspace(current.structureId) }
                )
                is StrataRoute.CrackMarkup -> CrackMarkupStudioScreen(
                    viewModel = deps.crackMarkupViewModel,
                    onBack = { route = StrataRoute.BlueprintWorkspace(current.structureId) }
                )
                is StrataRoute.ChecklistSealer -> ChecklistSealerScreen(
                    viewModel = deps.checklistSealerViewModel,
                    onOpenOutbox = { route = StrataRoute.OutboxConflict },
                    onBack = { route = StrataRoute.BlueprintWorkspace(current.structureId) }
                )
                StrataRoute.OutboxConflict -> OutboxConflictScreen(
                    viewModel = deps.outboxConflictViewModel,
                    onBack = { route = StrataRoute.StructureHub }
                )
                StrataRoute.CommandCenter -> CommandCenterScreen(
                    viewModel = deps.commandCenterViewModel,
                    onReturnToFieldHub = { route = StrataRoute.StructureHub }
                )
            }
        }
    }
}
