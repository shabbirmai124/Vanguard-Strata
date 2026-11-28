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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.vanguard.strata.client.designsystem.DigitalInclinometerDial
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataPrimaryButton
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataStatusBadge
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.designsystem.VibrationWaveformOscilloscope
import io.vanguard.strata.client.model.TelemetryBurstSnapshot
import io.vanguard.strata.client.telemetry.StructuralSignalProcessor
import io.vanguard.strata.client.telemetry.StructuralTelemetrySource
import io.vanguard.strata.client.telemetry.TelemetryFrame
import io.vanguard.strata.contracts.LedgerHasher
import io.vanguard.strata.contracts.StrataClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class DiagnosticsUiState(
    val latestFrame: TelemetryFrame? = null,
    val isSensorActive: Boolean = false,
    val isCapturingBurst: Boolean = false,
    val lastAttachedBurst: TelemetryBurstSnapshot? = null,
    val statusText: String = "Sensor idle"
)

sealed interface DiagnosticsIntent {
    data object StartSampling : DiagnosticsIntent
    data object StopSampling : DiagnosticsIntent
    data object CalibrateZeroSurface : DiagnosticsIntent
    data object ResetTare : DiagnosticsIntent
    data object CaptureThreeSecondBurst : DiagnosticsIntent
    data object NavigateBack : DiagnosticsIntent
}

sealed interface DiagnosticsEffect {
    data object GoBack : DiagnosticsEffect
}

class DiagnosticsViewModel(
    private val telemetrySource: StructuralTelemetrySource,
    private val signalProcessor: StructuralSignalProcessor,
    private val coordinator: ActiveInspectionCoordinator,
    private val clock: StrataClock,
    private val scope: CoroutineScope,
    private val burstWindowMs: Long = DEFAULT_BURST_WINDOW_MS
) {
    private val _state = MutableStateFlow(DiagnosticsUiState())
    val state: StateFlow<DiagnosticsUiState> = _state.asStateFlow()

    private val _effects = Channel<DiagnosticsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private var samplingJob: Job? = null

    fun dispatch(intent: DiagnosticsIntent) {
        when (intent) {
            DiagnosticsIntent.StartSampling -> startTelemetryStream()
            DiagnosticsIntent.StopSampling -> stopTelemetryStream()
            DiagnosticsIntent.CalibrateZeroSurface -> {
                signalProcessor.calibrateZeroSurface()
                _state.update { it.copy(statusText = "Zero-surface tare calibrated") }
            }
            DiagnosticsIntent.ResetTare -> {
                signalProcessor.resetTare()
                _state.update { it.copy(statusText = "Gravity tare reset to true vertical") }
            }
            DiagnosticsIntent.CaptureThreeSecondBurst -> captureBurstAndAttach()
            DiagnosticsIntent.NavigateBack -> {
                stopTelemetryStream()
                scope.launch { _effects.send(DiagnosticsEffect.GoBack) }
            }
        }
    }

    private fun startTelemetryStream() {
        if (samplingJob?.isActive == true) {
            return
        }
        samplingJob = scope.launch {
            _state.update { it.copy(isSensorActive = true, statusText = "Live 60Hz sampling active") }
            signalProcessor.processStream(telemetrySource.observeRawSamples()).collect { frame ->
                _state.update { it.copy(latestFrame = frame) }
            }
        }
    }

    private fun stopTelemetryStream() {
        samplingJob?.cancel()
        samplingJob = null
        _state.update { it.copy(isSensorActive = false, statusText = "Hardware listener unregistered") }
    }

    private fun captureBurstAndAttach() {
        if (_state.value.isCapturingBurst) {
            return
        }
        scope.launch {
            _state.update { it.copy(isCapturingBurst = true, statusText = "Capturing 3-second resonance window...") }
            delay(burstWindowMs)
            val frame = _state.value.latestFrame
            if (frame != null) {
                val burst = TelemetryBurstSnapshot(
                    pitchDegrees = frame.pitchDegrees,
                    rollDegrees = frame.rollDegrees,
                    tiltDegrees = frame.tiltDegrees,
                    peakVibrationHz = frame.peakFreqHz,
                    peakAccelerationMps2 = frame.peakAmplitudeMps2,
                    capturedAtEpochMillis = clock.nowEpochMillis()
                )
                coordinator.attachTelemetryToSelectedPin(burst)
                _state.update {
                    it.copy(
                        isCapturingBurst = false,
                        lastAttachedBurst = burst,
                        statusText = "Telemetry burst locked onto active defect pin"
                    )
                }
            } else {
                _state.update { it.copy(isCapturingBurst = false, statusText = "No telemetry frames received") }
            }
        }
    }

    companion object {
        private const val DEFAULT_BURST_WINDOW_MS = 3_000L
    }
}

@Composable
fun DiagnosticsSuiteScreen(
    viewModel: DiagnosticsViewModel,
    isHostStarted: Boolean,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            if (effect == DiagnosticsEffect.GoBack) onBack()
        }
    }

    DisposableEffect(isHostStarted) {
        if (isHostStarted) {
            viewModel.dispatch(DiagnosticsIntent.StartSampling)
        } else {
            viewModel.dispatch(DiagnosticsIntent.StopSampling)
        }
        onDispose { viewModel.dispatch(DiagnosticsIntent.StopSampling) }
    }

    val frame = state.latestFrame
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
            StrataSecondaryButton(text = "BACK", onClick = { viewModel.dispatch(DiagnosticsIntent.NavigateBack) })
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = "HARDWARE TELEMETRY // ALPHA=0.85",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                )
                Text(text = "Inclinometer & Vibration Analyzer", style = StrataTypography.AppTypography.titleMedium)
            }
            StrataStatusBadge(
                label = if (state.isSensorActive) "STREAMING" else "PAUSED",
                accentColor = if (state.isSensorActive) StrataColors.VerifiedEmerald else StrataColors.TextMuted
            )
        }

        InclinometerPanel(
            pitch = frame?.pitchDegrees ?: 0.0,
            roll = frame?.rollDegrees ?: 0.0,
            tilt = frame?.tiltDegrees ?: 0.0,
            onTare = { viewModel.dispatch(DiagnosticsIntent.CalibrateZeroSurface) },
            onReset = { viewModel.dispatch(DiagnosticsIntent.ResetTare) }
        )

        OscilloscopePanel(
            samples = frame?.samplesWindow.orEmpty(),
            freqHz = frame?.estimatedFreqHz ?: 0.0,
            peakAmp = frame?.peakAmplitudeMps2 ?: 0.0
        )

        StrataPrimaryButton(
            text = if (state.isCapturingBurst) "Locking Peak Window..." else "Capture 3-Second Telemetry Burst",
            onClick = { viewModel.dispatch(DiagnosticsIntent.CaptureThreeSecondBurst) },
            enabled = !state.isCapturingBurst && frame != null,
            modifier = Modifier.fillMaxWidth()
        )

        Text(text = state.statusText, style = StrataTypography.MonoData.copy(color = StrataColors.SyncingCyan))
        state.lastAttachedBurst?.let { burst ->
            StrataPanel(borderColor = StrataColors.VerifiedEmerald, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "ATTACHED SNAPSHOT // TILT=${LedgerHasher.formatFixed(burst.tiltDegrees, 2)} DEG " +
                        "PEAK=${LedgerHasher.formatFixed(burst.peakVibrationHz, 2)} HZ",
                    style = StrataTypography.MonoData.copy(color = StrataColors.VerifiedEmerald)
                )
            }
        }
    }
}

@Composable
private fun InclinometerPanel(
    pitch: Double,
    roll: Double,
    tilt: Double,
    onTare: () -> Unit,
    onReset: () -> Unit
) {
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "DIGITAL INCLINOMETER (0.01 DEG TABULAR)",
            style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
        )
        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DigitalInclinometerDial(pitchDegrees = pitch, rollDegrees = roll)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "PITCH  ${LedgerHasher.formatFixed(pitch, 2)}°",
                    style = StrataTypography.MonoReadoutLarge.copy(color = StrataColors.SafetyAmber)
                )
                Text(
                    text = "ROLL   ${LedgerHasher.formatFixed(roll, 2)}°",
                    style = StrataTypography.MonoReadoutLarge
                )
                Text(
                    text = "TILT   ${LedgerHasher.formatFixed(tilt, 2)}°",
                    style = StrataTypography.MonoData.copy(color = StrataColors.SyncingCyan)
                )
            }
        }
        Spacer(modifier = Modifier.height(12.dp))
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            StrataSecondaryButton(text = "Calibrate Zero Surface", onClick = onTare, modifier = Modifier.weight(1f))
            StrataSecondaryButton(text = "Reset Tare", onClick = onReset, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun OscilloscopePanel(
    samples: List<Float>,
    freqHz: Double,
    peakAmp: Double
) {
    StrataPanel(modifier = Modifier.fillMaxWidth()) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(
                text = "60 FPS VIBRATION OSCILLOSCOPE",
                style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
            )
            Text(
                text = "${LedgerHasher.formatFixed(freqHz, 2)} Hz | ${LedgerHasher.formatFixed(peakAmp, 2)} m/s²",
                style = StrataTypography.MonoData.copy(color = StrataColors.SyncingCyan)
            )
        }
        Spacer(modifier = Modifier.height(10.dp))
        VibrationWaveformOscilloscope(samples = samples)
    }
}
