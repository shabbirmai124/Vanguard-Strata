package io.vanguard.strata.field

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.vanguard.strata.client.designsystem.StrataColors
import io.vanguard.strata.client.designsystem.StrataPanel
import io.vanguard.strata.client.designsystem.StrataPrimaryButton
import io.vanguard.strata.client.designsystem.StrataSecondaryButton
import io.vanguard.strata.client.designsystem.StrataTokens
import io.vanguard.strata.client.designsystem.StrataTypography
import io.vanguard.strata.client.telemetry.CapturedCrackMedia
import io.vanguard.strata.client.telemetry.MediaCaptureBridge
import io.vanguard.strata.contracts.StrataResult
import io.vanguard.strata.contracts.VectorMarkupAnnotation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

enum class MarkupTool {
    CIRCLE,
    ARROW,
    CALLOUT
}

data class CrackMarkupUiState(
    val activeTool: MarkupTool = MarkupTool.CIRCLE,
    val calloutLabel: String = "0.35mm Flexural Crack",
    val annotations: List<VectorMarkupAnnotation> = emptyList(),
    val redoStack: List<VectorMarkupAnnotation> = emptyList(),
    val isCapturing: Boolean = false,
    val capturedMedia: CapturedCrackMedia? = null,
    val errorMessage: String? = null
)

sealed interface CrackMarkupIntent {
    data class SelectTool(val tool: MarkupTool) : CrackMarkupIntent
    data class CalloutChanged(val text: String) : CrackMarkupIntent
    data class AddAnnotation(val annotation: VectorMarkupAnnotation) : CrackMarkupIntent
    data object Undo : CrackMarkupIntent
    data object Redo : CrackMarkupIntent
    data object CaptureAndSealPhoto : CrackMarkupIntent
    data object NavigateBack : CrackMarkupIntent
}

sealed interface CrackMarkupEffect {
    data object GoBack : CrackMarkupEffect
}

class CrackMarkupViewModel(
    private val mediaCaptureBridge: MediaCaptureBridge,
    private val coordinator: ActiveInspectionCoordinator,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(CrackMarkupUiState())
    val state: StateFlow<CrackMarkupUiState> = _state.asStateFlow()

    private val _effects = Channel<CrackMarkupEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    init {
        scope.launch {
            coordinator.selectedPinId.collect { pinId ->
                val pin = coordinator.draft.value?.pins?.firstOrNull { it.pinId == pinId }
                _state.update { current ->
                    current.copy(
                        annotations = pin?.markupAnnotations.orEmpty(),
                        redoStack = emptyList(),
                        capturedMedia = null,
                        errorMessage = null
                    )
                }
            }
        }
    }

    fun dispatch(intent: CrackMarkupIntent) {
        when (intent) {
            is CrackMarkupIntent.SelectTool -> _state.update { it.copy(activeTool = intent.tool) }
            is CrackMarkupIntent.CalloutChanged -> _state.update { it.copy(calloutLabel = intent.text) }
            is CrackMarkupIntent.AddAnnotation -> _state.update {
                it.copy(annotations = it.annotations + intent.annotation, redoStack = emptyList())
            }
            CrackMarkupIntent.Undo -> _state.update { current ->
                if (current.annotations.isEmpty()) return@update current
                val removed = current.annotations.last()
                current.copy(
                    annotations = current.annotations.dropLast(1),
                    redoStack = current.redoStack + removed
                )
            }
            CrackMarkupIntent.Redo -> _state.update { current ->
                if (current.redoStack.isEmpty()) return@update current
                val restored = current.redoStack.last()
                current.copy(
                    annotations = current.annotations + restored,
                    redoStack = current.redoStack.dropLast(1)
                )
            }
            CrackMarkupIntent.CaptureAndSealPhoto -> captureAndFlatten()
            CrackMarkupIntent.NavigateBack -> scope.launch { _effects.send(CrackMarkupEffect.GoBack) }
        }
    }

    private fun captureAndFlatten() {
        scope.launch {
            val currentAnnotations = _state.value.annotations
            _state.update { it.copy(isCapturing = true, errorMessage = null) }
            when (val res = mediaCaptureBridge.captureOrImportAnnotatedPhoto(null, currentAnnotations)) {
                is StrataResult.Success -> {
                    coordinator.attachPhotoToSelectedPin(
                        localPath = res.data.localFilePath,
                        photoSha256 = res.data.photoSha256,
                        annotations = currentAnnotations
                    )
                    _state.update { it.copy(isCapturing = false, capturedMedia = res.data) }
                }
                is StrataResult.Failure -> {
                    _state.update { it.copy(isCapturing = false, errorMessage = res.error.message) }
                }
            }
        }
    }
}

@Composable
fun CrackMarkupStudioScreen(
    viewModel: CrackMarkupViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.state.collectAsState()

    LaunchedEffect(Unit) {
        viewModel.effects.collect { effect ->
            if (effect == CrackMarkupEffect.GoBack) onBack()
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
            StrataSecondaryButton(text = "BACK", onClick = { viewModel.dispatch(CrackMarkupIntent.NavigateBack) })
            Column(modifier = Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(
                    text = "RETICLE & MARKUP",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.SafetyAmber)
                )
                Text(text = "Photo Markup & SHA-256", style = StrataTypography.AppTypography.titleMedium)
            }
        }

        MarkupToolBar(
            activeTool = state.activeTool,
            canUndo = state.annotations.isNotEmpty(),
            canRedo = state.redoStack.isNotEmpty(),
            onSelectTool = { viewModel.dispatch(CrackMarkupIntent.SelectTool(it)) },
            onUndo = { viewModel.dispatch(CrackMarkupIntent.Undo) },
            onRedo = { viewModel.dispatch(CrackMarkupIntent.Redo) }
        )

        CrackReticleMarkupCanvas(
            activeTool = state.activeTool,
            calloutLabel = state.calloutLabel,
            annotations = state.annotations,
            onAnnotationCreated = { viewModel.dispatch(CrackMarkupIntent.AddAnnotation(it)) }
        )

        OutlinedTextField(
            value = state.calloutLabel,
            onValueChange = { viewModel.dispatch(CrackMarkupIntent.CalloutChanged(it)) },
            label = { Text("Callout Label") },
            singleLine = true,
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = StrataColors.SafetyAmber,
                unfocusedBorderColor = StrataColors.HairlineBorder,
                focusedTextColor = StrataColors.TextPrimary,
                unfocusedTextColor = StrataColors.TextPrimary
            ),
            modifier = Modifier.fillMaxWidth()
        )

        StrataPrimaryButton(
            text = if (state.isCapturing) "Sealing Photo..." else "Capture & Seal Photo",
            onClick = { viewModel.dispatch(CrackMarkupIntent.CaptureAndSealPhoto) },
            enabled = !state.isCapturing,
            modifier = Modifier.fillMaxWidth()
        )

        state.errorMessage?.let { err ->
            Text(text = err, style = StrataTypography.MonoData.copy(color = StrataColors.HazardCrimson))
        }

        state.capturedMedia?.let { media ->
            StrataPanel(borderColor = StrataColors.VerifiedEmerald, modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "JPEG SEALED // ${media.widthPx}x${media.heightPx}px // ${media.byteSize} bytes",
                    style = StrataTypography.MonoLabelSmall.copy(color = StrataColors.VerifiedEmerald)
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(text = "SHA-256: ${media.photoSha256}", style = StrataTypography.MonoData)
            }
        }
    }
}

@Composable
private fun MarkupToolBar(
    activeTool: MarkupTool,
    canUndo: Boolean,
    canRedo: Boolean,
    onSelectTool: (MarkupTool) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        MarkupTool.entries.forEach { tool ->
            val selected = tool == activeTool
            StrataSecondaryButton(
                text = tool.name,
                onClick = { onSelectTool(tool) },
                borderColor = if (selected) StrataColors.SafetyAmber else StrataColors.HairlineBorder,
                contentColor = if (selected) StrataColors.SafetyAmber else StrataColors.TextSecondary,
                modifier = Modifier.weight(1f)
            )
        }
        StrataSecondaryButton(text = "UNDO", onClick = onUndo, enabled = canUndo)
        StrataSecondaryButton(text = "REDO", onClick = onRedo, enabled = canRedo)
    }
}

@Composable
private fun CrackReticleMarkupCanvas(
    activeTool: MarkupTool,
    calloutLabel: String,
    annotations: List<VectorMarkupAnnotation>,
    onAnnotationCreated: (VectorMarkupAnnotation) -> Unit
) {
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragCurrent by remember { mutableStateOf<Offset?>(null) }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp)
            .clip(StrataTokens.CardShape)
            .background(StrataColors.SlateSurface)
            .border(1.dp, StrataColors.HairlineBorder, StrataTokens.CardShape)
            .pointerInput(activeTool, calloutLabel) {
                detectTapGestures { offset ->
                    if (activeTool == MarkupTool.CALLOUT) {
                        buildDragAnnotation(
                            start = offset,
                            end = offset,
                            width = size.width.toFloat(),
                            height = size.height.toFloat(),
                            activeTool = activeTool,
                            calloutLabel = calloutLabel
                        )?.let(onAnnotationCreated)
                    }
                }
            }
            .pointerInput(activeTool, calloutLabel) {
                detectDragGestures(
                    onDragStart = { offset ->
                        dragStart = offset
                        dragCurrent = offset
                    },
                    onDrag = { change, _ -> dragCurrent = change.position },
                    onDragEnd = {
                        buildDragAnnotation(
                            start = dragStart,
                            end = dragCurrent,
                            width = size.width.toFloat(),
                            height = size.height.toFloat(),
                            activeTool = activeTool,
                            calloutLabel = calloutLabel
                        )?.let(onAnnotationCreated)
                        dragStart = null
                        dragCurrent = null
                    },
                    onDragCancel = {
                        dragStart = null
                        dragCurrent = null
                    }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawReticleOverlay()
            drawVectorAnnotations(annotations)
            val preview = buildDragAnnotation(
                start = dragStart,
                end = dragCurrent,
                width = size.width,
                height = size.height,
                activeTool = activeTool,
                calloutLabel = calloutLabel
            )
            if (preview != null) {
                drawVectorAnnotations(listOf(preview))
            }
        }
    }
}

private fun buildDragAnnotation(
    start: Offset?,
    end: Offset?,
    width: Float,
    height: Float,
    activeTool: MarkupTool,
    calloutLabel: String
): VectorMarkupAnnotation? {
    if (start == null || end == null) {
        return null
    }
    val w = width.coerceAtLeast(1f)
    val h = height.coerceAtLeast(1f)
    val sx = (start.x / w).coerceIn(0f, 1f)
    val sy = (start.y / h).coerceIn(0f, 1f)
    val ex = (end.x / w).coerceIn(0f, 1f)
    val ey = (end.y / h).coerceIn(0f, 1f)
    return when (activeTool) {
        MarkupTool.CIRCLE -> VectorMarkupAnnotation.CircleHighlight(
            centerX = sx,
            centerY = sy,
            radiusNormalized = hypot(ex - sx, ey - sy).coerceIn(MIN_RADIUS, MAX_RADIUS)
        )
        MarkupTool.ARROW -> VectorMarkupAnnotation.DirectionalArrow(sx, sy, ex, ey)
        MarkupTool.CALLOUT -> VectorMarkupAnnotation.MillimeterCallout(sx, sy, calloutLabel)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawReticleOverlay() {
    val midX = size.width / 2f
    val midY = size.height / 2f
    drawLine(StrataColors.SafetyAmber.copy(alpha = RETICLE_ALPHA), Offset(midX, 0f), Offset(midX, size.height), 1f)
    drawLine(StrataColors.SafetyAmber.copy(alpha = RETICLE_ALPHA), Offset(0f, midY), Offset(size.width, midY), 1f)
    for (tick in -TICK_COUNT..TICK_COUNT) {
        val tx = midX + tick * TICK_STEP_DP.dp.toPx()
        drawLine(StrataColors.SafetyAmber, Offset(tx, midY - TICK_HALF_PX), Offset(tx, midY + TICK_HALF_PX), 2f)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawVectorAnnotations(
    annotations: List<VectorMarkupAnnotation>
) {
    val strokePx = MARKUP_STROKE_DP.dp.toPx()
    val headLen = ARROW_HEAD_DP.dp.toPx()
    for (item in annotations) {
        when (item) {
            is VectorMarkupAnnotation.CircleHighlight -> {
                val radius = item.radiusNormalized * maxOf(size.width, size.height)
                drawCircle(
                    color = StrataColors.HazardCrimson,
                    radius = radius,
                    center = Offset(item.centerX * size.width, item.centerY * size.height),
                    style = Stroke(strokePx)
                )
            }
            is VectorMarkupAnnotation.DirectionalArrow -> {
                val start = Offset(item.startX * size.width, item.startY * size.height)
                val end = Offset(item.endX * size.width, item.endY * size.height)
                drawLine(StrataColors.HazardCrimson, start, end, strokeWidth = strokePx)
                val angle = atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
                val wingA = Offset(
                    x = end.x - (headLen * cos(angle - ARROW_WING_RAD)).toFloat(),
                    y = end.y - (headLen * sin(angle - ARROW_WING_RAD)).toFloat()
                )
                val wingB = Offset(
                    x = end.x - (headLen * cos(angle + ARROW_WING_RAD)).toFloat(),
                    y = end.y - (headLen * sin(angle + ARROW_WING_RAD)).toFloat()
                )
                drawLine(StrataColors.HazardCrimson, end, wingA, strokeWidth = strokePx)
                drawLine(StrataColors.HazardCrimson, end, wingB, strokeWidth = strokePx)
            }
            is VectorMarkupAnnotation.MillimeterCallout -> {
                val center = Offset(item.anchorX * size.width, item.anchorY * size.height)
                drawCircle(
                    color = StrataColors.SafetyAmber,
                    radius = CALLOUT_OUTER_DP.dp.toPx(),
                    center = center,
                    style = Stroke(CALLOUT_RING_DP.dp.toPx())
                )
                drawCircle(
                    color = StrataColors.SafetyAmber,
                    radius = CALLOUT_CORE_DP.dp.toPx(),
                    center = center
                )
            }
        }
    }
}

private const val MIN_RADIUS = 0.04f
private const val MAX_RADIUS = 0.35f
private const val RETICLE_ALPHA = 0.45f
private const val TICK_COUNT = 5
private const val TICK_STEP_DP = 16
private const val TICK_HALF_PX = 8f
private const val MARKUP_STROKE_DP = 3
private const val ARROW_HEAD_DP = 14
private const val ARROW_WING_RAD = PI / 6.0
private const val CALLOUT_OUTER_DP = 10
private const val CALLOUT_RING_DP = 2
private const val CALLOUT_CORE_DP = 4
