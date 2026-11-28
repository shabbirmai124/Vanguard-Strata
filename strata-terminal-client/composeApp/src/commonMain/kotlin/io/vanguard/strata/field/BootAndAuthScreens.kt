package io.vanguard.strata.field

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.vanguard.strata.client.database.DatabaseIntegrityReport
import io.vanguard.strata.client.database.LocalLedgerRepository
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataPrimaryButton
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataStatusBadge
import io.vanguard.strata.client.designsystem.StrataTokens
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.model.CredentialStore
import io.vanguard.strata.client.network.StrataRemoteApi
import io.vanguard.strata.client.sync.SyncEngine
import io.vanguard.strata.contracts.InspectionValidator
import io.vanguard.strata.contracts.StrataClock
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.UserRole
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class BootUiState(
    val databaseOk: Boolean? = null,
    val keystoreOk: Boolean? = null,
    val detail: String = "Running SQLite PRAGMA quick_check and Keystore AES-GCM probe...",
    val corruptionDetected: Boolean = false,
    val exportedRecoveryMessage: String? = null
)

sealed interface BootIntent {
    data object RunChecks : BootIntent
    data object ExportRecoveryDiagnostics : BootIntent
}

sealed interface BootEffect {
    data object RouteToAuth : BootEffect
    data class RouteToWorkspace(val role: UserRole) : BootEffect
}

class BootIntegrityViewModel(
    private val integrityProbe: suspend () -> DatabaseIntegrityReport,
    private val credentialStore: CredentialStore,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(BootUiState())
    val state: StateFlow<BootUiState> = _state.asStateFlow()

    private val _effects = Channel<BootEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    fun dispatch(intent: BootIntent) {
        when (intent) {
            BootIntent.RunChecks -> executeBootSequence()
            BootIntent.ExportRecoveryDiagnostics -> {
                _state.update {
                    it.copy(
                        exportedRecoveryMessage = "Diagnostic ledger dump prepared for offline export: ${it.detail}"
                    )
                }
            }
        }
    }

    private fun executeBootSequence() {
        scope.launch {
            val dbReport = integrityProbe()
            val keystoreResult = credentialStore.verifyHardwareBackedIntegrity()
            val keystoreOk = (keystoreResult as? StrataResult.Success)?.data ?: false
            val dbHealthy = dbReport.integrityOk && dbReport.foreignKeysValid
            _state.update {
                it.copy(
                    databaseOk = dbHealthy,
                    keystoreOk = keystoreOk,
                    detail = "${dbReport.detail} | keystore=$keystoreOk",
                    corruptionDetected = !dbHealthy
                )
            }
            if (!dbHealthy) {
                return@launch
            }
            delay(BOOT_TRANSITION_DELAY_MS)
            val storedTokens = (credentialStore.readTokens() as? StrataResult.Success)?.data
            if (storedTokens != null) {
                _effects.send(BootEffect.RouteToWorkspace(storedTokens.user.role))
            } else {
                _effects.send(BootEffect.RouteToAuth)
            }
        }
    }

    companion object {
        private const val BOOT_TRANSITION_DELAY_MS = 450L
    }
}

@Composable
fun BootIntegrityScreen(
    viewModel: BootIntegrityViewModel,
    onNavigateToAuth: () -> Unit,
    onNavigateToWorkspace: (UserRole) -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.dispatch(BootIntent.RunChecks)
        viewModel.effects.collect { effect ->
            when (effect) {
                BootEffect.RouteToAuth -> onNavigateToAuth()
                is BootEffect.RouteToWorkspace -> onNavigateToWorkspace(effect.role)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
            .padding(24.dp),
        contentAlignment = Alignment.Center
    ) {
        StrataPanel(modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth()) {
            Text(
                text = "VANGUARD STRATA // SYSTEM BOOT",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = "Cryptographic & Storage Integrity Probe",
                style = StrataTypography.AppTypography.headlineMedium
            )
            Spacer(modifier = Modifier.height(16.dp))
            BootProbeRow("SQLITE PRAGMA INTEGRITY", state.databaseOk)
            Spacer(modifier = Modifier.height(8.dp))
            BootProbeRow("KEYSTORE AES-GCM VAULT", state.keystoreOk)
            Spacer(modifier = Modifier.height(12.dp))
            Text(text = state.detail, style = StrataTypography.MonoData.copy(color = StrataColors.TextMuted))

            if (state.corruptionDetected) {
                Spacer(modifier = Modifier.height(16.dp))
                StrataPrimaryButton(
                    text = "Export Diagnostic Bundle",
                    onClick = { viewModel.dispatch(BootIntent.ExportRecoveryDiagnostics) },
                    containerColor = StrataColors.HazardCrimson,
                    contentColor = StrataColors.TextPrimary,
                    modifier = Modifier.fillMaxWidth()
                )
                state.exportedRecoveryMessage?.let { msg ->
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(text = msg, style = StrataTypography.MonoData.copy(color = StrataColors.SafetyAmber))
                }
            }
        }
    }
}

@Composable
private fun BootProbeRow(label: String, passed: Boolean?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .border(BorderStroke(1.dp, StrataColors.HairlineBorder), StrataTokens.ControlShape)
            .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = StrataTypography.MonoData)
        when (passed) {
            null -> StrataStatusBadge("CHECKING", StrataColors.SyncingCyan)
            true -> StrataStatusBadge("VERIFIED", StrataColors.VerifiedEmerald)
            false -> StrataStatusBadge("CORRUPTED", StrataColors.HazardCrimson)
        }
    }
}

data class AuthUiState(
    val email: String = "",
    val password: String = "",
    val passwordVisible: Boolean = false,
    val isSubmitting: Boolean = false,
    val emailError: String? = null,
    val passwordError: String? = null,
    val bannerError: String? = null
)

sealed interface AuthIntent {
    data class EmailChanged(val value: String) : AuthIntent
    data class PasswordChanged(val value: String) : AuthIntent
    data object TogglePasswordVisibility : AuthIntent
    data object SubmitLogin : AuthIntent
    data class LaunchRecruiterDemo(val role: UserRole) : AuthIntent
}

sealed interface AuthEffect {
    data class Authenticated(val role: UserRole, val offlineSeeded: Boolean) : AuthEffect
}

class AuthViewModel(
    private val remoteApi: StrataRemoteApi,
    private val credentialStore: CredentialStore,
    private val localRepository: LocalLedgerRepository,
    private val syncEngine: SyncEngine,
    private val clock: StrataClock,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(AuthUiState())
    val state: StateFlow<AuthUiState> = _state.asStateFlow()

    private val _effects = Channel<AuthEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    fun dispatch(intent: AuthIntent) {
        when (intent) {
            is AuthIntent.EmailChanged ->
                _state.update { it.copy(email = intent.value, emailError = null, bannerError = null) }
            is AuthIntent.PasswordChanged ->
                _state.update { it.copy(password = intent.value, passwordError = null, bannerError = null) }
            AuthIntent.TogglePasswordVisibility ->
                _state.update { it.copy(passwordVisible = !it.passwordVisible) }
            AuthIntent.SubmitLogin -> submitCredentials()
            is AuthIntent.LaunchRecruiterDemo -> launchSandboxSession(intent.role)
        }
    }

    private fun submitCredentials() {
        val current = _state.value
        val emailCheck = InspectionValidator.validateEmail(current.email)
        val passCheck = InspectionValidator.validatePassword(current.password)
        if (emailCheck is StrataResult.Failure || passCheck is StrataResult.Failure) {
            _state.update {
                it.copy(
                    emailError = (emailCheck as? StrataResult.Failure)?.error?.message,
                    passwordError = (passCheck as? StrataResult.Failure)?.error?.message
                )
            }
            return
        }

        scope.launch {
            _state.update { it.copy(isSubmitting = true, bannerError = null) }
            when (val result = remoteApi.login(current.email.trim(), current.password)) {
                is StrataResult.Success -> {
                    syncEngine.refreshStructuresFromRemote()
                    _state.update { it.copy(isSubmitting = false) }
                    _effects.send(AuthEffect.Authenticated(result.data.user.role, offlineSeeded = false))
                }
                is StrataResult.Failure -> {
                    _state.update { it.copy(isSubmitting = false, bannerError = result.error.message) }
                }
            }
        }
    }

    private fun launchSandboxSession(role: UserRole) {
        scope.launch {
            _state.update { it.copy(isSubmitting = true, bannerError = null) }
            val remoteResult = remoteApi.launchDemoSession(role)
            if (remoteResult is StrataResult.Success) {
                syncEngine.refreshStructuresFromRemote()
                _state.update { it.copy(isSubmitting = false) }
                _effects.send(AuthEffect.Authenticated(remoteResult.data.user.role, offlineSeeded = false))
                return@launch
            }

            // Fallback to bundled realistic AASHTO/Eurocode seed data when offline.
            val fallbackTokens = if (role == UserRole.SUPERVISOR) {
                OfflineDemoSeed.demoSupervisorTokens()
            } else {
                OfflineDemoSeed.demoInspectorTokens()
            }
            credentialStore.saveTokens(fallbackTokens)
            localRepository.upsertStructures(
                OfflineDemoSeed.defaultStructures().map {
                    it.copy(updatedAtEpochMillis = clock.nowEpochMillis())
                }
            )
            _state.update { it.copy(isSubmitting = false) }
            _effects.send(AuthEffect.Authenticated(role, offlineSeeded = true))
        }
    }
}

@Composable
fun AuthScreen(
    viewModel: AuthViewModel,
    onAuthenticated: (UserRole, Boolean) -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is AuthEffect.Authenticated -> onAuthenticated(effect.role, effect.offlineSeeded)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(StrataColors.ObsidianBg)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            AuthCredentialsCard(state = state, onDispatch = viewModel::dispatch)
            RecruiterSandboxCard(isBusy = state.isSubmitting, onLaunch = { role ->
                viewModel.dispatch(AuthIntent.LaunchRecruiterDemo(role))
            })
        }
    }
}

@Composable
private fun AuthCredentialsCard(
    state: AuthUiState,
    onDispatch: (AuthIntent) -> Unit
) {
    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = StrataColors.SafetyAmber,
        unfocusedBorderColor = StrataColors.HairlineBorder,
        focusedTextColor = StrataColors.TextPrimary,
        unfocusedTextColor = StrataColors.TextPrimary
    )

    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "VANGUARD STRATA // FIELD TERMINAL AUTH",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = "Inspector Badge Sign-In", style = StrataTypography.AppTypography.headlineMedium)
        Spacer(modifier = Modifier.height(14.dp))

        OutlinedTextField(
            value = state.email,
            onValueChange = { onDispatch(AuthIntent.EmailChanged(it)) },
            label = { Text("Corporate Badge Email") },
            placeholder = { Text("inspector@vanguard-strata.io") },
            isError = state.emailError != null,
            supportingText = state.emailError?.let { err -> { Text(err) } },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(10.dp))

        OutlinedTextField(
            value = state.password,
            onValueChange = { onDispatch(AuthIntent.PasswordChanged(it)) },
            label = { Text("Passphrase") },
            visualTransformation = if (state.passwordVisible) {
                VisualTransformation.None
            } else {
                PasswordVisualTransformation()
            },
            trailingIcon = {
                TextButton(onClick = { onDispatch(AuthIntent.TogglePasswordVisibility) }) {
                    Text(
                        text = if (state.passwordVisible) "HIDE" else "SHOW",
                        style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                    )
                }
            },
            isError = state.passwordError != null,
            supportingText = state.passwordError?.let { err -> { Text(err) } },
            singleLine = true,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )

        state.bannerError?.let { err ->
            Spacer(modifier = Modifier.height(8.dp))
            Text(text = err, style = StrataTypography.MonoData.copy(color = StrataColors.HazardCrimson))
        }

        Spacer(modifier = Modifier.height(16.dp))
        StrataPrimaryButton(
            text = if (state.isSubmitting) "Authenticating..." else "Sign In To Terminal",
            onClick = { onDispatch(AuthIntent.SubmitLogin) },
            enabled = !state.isSubmitting,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun RecruiterSandboxCard(
    isBusy: Boolean,
    onLaunch: (UserRole) -> Unit
) {
    StrataPanel(
        borderColor = StrataColors.SafetyAmber.copy(alpha = 0.55f),
        backgroundColor = StrataColors.SlateElevated,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "EVALUATION SANDBOX // ZERO-SETUP",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "Provisions realistic civil assets (BR-204 Viaduct, TN-09 Tunnel, BR-118 Span) " +
                "via server or local offline SQLDelight seed.",
            style = StrataTypography.AppTypography.bodyMedium
        )
        Spacer(modifier = Modifier.height(14.dp))
        StrataPrimaryButton(
            text = "Launch Recruiter Demo Session (Inspector)",
            onClick = { onLaunch(UserRole.INSPECTOR) },
            enabled = !isBusy,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(12.dp))
        StrataSecondaryButton(
            text = "Open Supervisor Command Center Demo",
            onClick = { onLaunch(UserRole.SUPERVISOR) },
            enabled = !isBusy,
            borderColor = StrataColors.SyncingCyan,
            contentColor = StrataColors.SyncingCyan,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
