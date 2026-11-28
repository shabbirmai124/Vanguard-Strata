package io.vanguard.strata.client.designsystem

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import io.vanguard.strata.contracts.DefectPin
import io.vanguard.strata.contracts.StructureCategory
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

private object CanvasTokens {
    const val GRID_STEP_DP = 40
    const val MIN_GRID_SPACING_PX = 16f
    const val OSCILLOSCOPE_SCALE = 18f
    const val MIN_ZOOM = 0.5f
    const val MAX_ZOOM = 8.0f
    const val PIN_OUTER_RADIUS_DP = 16
    const val PIN_INNER_RADIUS_DP = 6
    const val PIN_HIT_RADIUS_DP = 24
    const val STROKE_HAIRLINE_PX = 1.5f
    const val STROKE_DIAL_PX = 2f
    const val CENTER_ALPHA = 0.4f
    const val HALO_ALPHA = 0.25f
    const val SCHEMATIC_ALPHA = 0.45f
    const val MAX_BUBBLE_TILT_DEG = 15f
    const val LEVEL_TOLERANCE_DEG = 1.0
    const val DIAL_OUTER_RATIO = 0.42f
    const val DIAL_INNER_RATIO = 0.21f
    const val DIAL_TRAVEL_RATIO = 0.36f
    const val PAN_OVERSCROLL_RATIO = 0.25f
    const val BRIDGE_DECK_X = 0.08f
    const val BRIDGE_DECK_Y = 0.32f
    const val BRIDGE_DECK_W = 0.84f
    const val BRIDGE_DECK_H = 0.10f
    const val PIER_LEFT_X = 0.24f
    const val PIER_RIGHT_X = 0.66f
    const val PIER_Y = 0.42f
    const val PIER_W = 0.10f
    const val PIER_H = 0.42f
    const val TUNNEL_CX = 0.5f
    const val TUNNEL_CY = 0.54f
    const val TUNNEL_OUTER_R = 0.34f
    const val TUNNEL_INNER_RATIO = 0.84f
    const val TUNNEL_SEGMENTS = 8
    const val TUNNEL_ANGLE_STEP = PI / 4.0
    const val PYLON_TOP_LEFT_X = 0.35f
    const val PYLON_TOP_RIGHT_X = 0.65f
    const val PYLON_TOP_Y = 0.15f
    const val PYLON_BOT_RIGHT_X = 0.78f
    const val PYLON_BOT_LEFT_X = 0.22f
    const val PYLON_BOT_Y = 0.85f
}

/**
 * Zero-allocation 60 FPS vibration waveform oscilloscope. Reuses a hoisted [Path] across frames
 * and caches static gridlines inside [Modifier.drawWithCache].
 */
@Composable
fun VibrationWaveformOscilloscope(
    samples: List<Float>,
    modifier: Modifier = Modifier,
    traceColor: Color = StrataColors.SafetyAmber
) {
    val waveformPath = remember { Path() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(150.dp)
            .clip(StrataTokens.CardShape)
            .background(StrataColors.ObsidianBg)
            .border(1.dp, StrataColors.HairlineBorder, StrataTokens.CardShape)
            .drawWithCache {
                val stepPx = CanvasTokens.GRID_STEP_DP.dp.toPx()
                val midY = size.height / 2f
                onDrawBehind {
                    var x = 0f
                    while (x <= size.width) {
                        drawLine(StrataColors.BlueprintGridLine, Offset(x, 0f), Offset(x, size.height), 1f)
                        x += stepPx
                    }
                    var y = 0f
                    while (y <= size.height) {
                        drawLine(StrataColors.BlueprintGridLine, Offset(0f, y), Offset(size.width, y), 1f)
                        y += stepPx
                    }
                    drawLine(
                        color = StrataColors.TextMuted.copy(alpha = CanvasTokens.CENTER_ALPHA),
                        start = Offset(0f, midY),
                        end = Offset(size.width, midY),
                        strokeWidth = CanvasTokens.STROKE_HAIRLINE_PX
                    )
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            if (samples.size < 2) return@Canvas
            waveformPath.reset()
            val stepX = size.width / (samples.size - 1).coerceAtLeast(1)
            val midY = size.height / 2f
            for (index in samples.indices) {
                val x = index * stepX
                val delta = samples[index] * CanvasTokens.OSCILLOSCOPE_SCALE
                val y = (midY - delta).coerceIn(0f, size.height)
                if (index == 0) waveformPath.moveTo(x, y) else waveformPath.lineTo(x, y)
            }
            drawPath(path = waveformPath, color = traceColor, style = Stroke(width = 2.5.dp.toPx()))
        }
    }
}

@Composable
fun DigitalInclinometerDial(
    pitchDegrees: Double,
    rollDegrees: Double,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(156.dp)
            .clip(StrataTokens.CardShape)
            .background(StrataColors.ObsidianBg)
            .border(1.dp, StrataColors.HairlineBorder, StrataTokens.CardShape)
            .drawWithCache {
                val center = Offset(size.width / 2f, size.height / 2f)
                val outerR = size.minDimension * CanvasTokens.DIAL_OUTER_RATIO
                val innerR = size.minDimension * CanvasTokens.DIAL_INNER_RATIO
                onDrawBehind {
                    drawCircle(
                        color = StrataColors.BlueprintGridLine,
                        radius = outerR,
                        center = center,
                        style = Stroke(CanvasTokens.STROKE_DIAL_PX)
                    )
                    drawCircle(
                        color = StrataColors.BlueprintGridLine,
                        radius = innerR,
                        center = center,
                        style = Stroke(CanvasTokens.STROKE_HAIRLINE_PX)
                    )
                    drawLine(StrataColors.BlueprintGridLine, Offset(center.x, 0f), Offset(center.x, size.height), 1f)
                    drawLine(StrataColors.BlueprintGridLine, Offset(0f, center.y), Offset(size.width, center.y), 1f)
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxTravel = size.minDimension * CanvasTokens.DIAL_TRAVEL_RATIO
            val dx = (rollDegrees.toFloat() / CanvasTokens.MAX_BUBBLE_TILT_DEG).coerceIn(-1f, 1f) * maxTravel
            val dy = (pitchDegrees.toFloat() / CanvasTokens.MAX_BUBBLE_TILT_DEG).coerceIn(-1f, 1f) * maxTravel
            val indicator = Offset(center.x + dx, center.y + dy)
            val isLevel = abs(pitchDegrees) < CanvasTokens.LEVEL_TOLERANCE_DEG &&
                abs(rollDegrees) < CanvasTokens.LEVEL_TOLERANCE_DEG
            val bubbleColor = if (isLevel) StrataColors.VerifiedEmerald else StrataColors.SafetyAmber

            drawCircle(
                color = bubbleColor.copy(alpha = CanvasTokens.HALO_ALPHA),
                radius = CanvasTokens.PIN_OUTER_RADIUS_DP.dp.toPx(),
                center = indicator
            )
            drawCircle(
                color = bubbleColor,
                radius = CanvasTokens.PIN_INNER_RADIUS_DP.dp.toPx(),
                center = indicator
            )
        }
    }
}

@Composable
fun BlueprintPinCanvas(
    category: StructureCategory,
    historicalPins: List<DefectPin>,
    draftPins: List<DefectPin>,
    selectedPinId: String? = null,
    showHistoricalLayer: Boolean = true,
    onBlueprintTapped: ((normalizedX: Float, normalizedY: Float) -> Unit)? = null,
    onPinTapped: ((DefectPin) -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }
    val schematicPath = remember { Path() }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clip(StrataTokens.CardShape)
            .background(StrataColors.ObsidianBg)
            .border(1.dp, StrataColors.HairlineBorder, StrataTokens.CardShape)
            .pointerInput(Unit) {
                detectTransformGestures { centroid, panChange, zoomChange, _ ->
                    val newZoom = (zoom * zoomChange).coerceIn(CanvasTokens.MIN_ZOOM, CanvasTokens.MAX_ZOOM)
                    val scaleRatio = newZoom / zoom
                    val newPan = pan + panChange + (centroid - pan) * (1f - scaleRatio)
                    zoom = newZoom
                    pan = clampPan(newPan, newZoom, size.width.toFloat(), size.height.toFloat())
                }
            }
            .pointerInput(historicalPins, draftPins, showHistoricalLayer, zoom, pan) {
                detectTapGestures { tapOffset ->
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val normX = ((tapOffset.x - pan.x) / (w * zoom)).coerceIn(0f, 1f)
                    val normY = ((tapOffset.y - pan.y) / (h * zoom)).coerceIn(0f, 1f)
                    val visiblePins = if (showHistoricalLayer) historicalPins + draftPins else draftPins
                    val hitRadiusPx = CanvasTokens.PIN_HIT_RADIUS_DP.dp.toPx()
                    val hitPin = visiblePins.firstOrNull { pin ->
                        val px = pin.normalizedX * w * zoom + pan.x
                        val py = pin.normalizedY * h * zoom + pan.y
                        val distSq = (px - tapOffset.x) * (px - tapOffset.x) + (py - tapOffset.y) * (py - tapOffset.y)
                        distSq <= hitRadiusPx * hitRadiusPx
                    }
                    if (hitPin != null && onPinTapped != null) {
                        onPinTapped(hitPin)
                    } else {
                        onBlueprintTapped?.invoke(normX, normY)
                    }
                }
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawEngineeringGrid(zoom, pan)
            drawStructuralSchematic(category, schematicPath, zoom, pan)
            if (showHistoricalLayer) {
                historicalPins.forEach { pin ->
                    drawDefectMarker(
                        pin = pin,
                        zoom = zoom,
                        pan = pan,
                        coreColor = StrataColors.VerifiedEmerald,
                        isSelected = pin.pinId == selectedPinId
                    )
                }
            }
            draftPins.forEach { pin ->
                drawDefectMarker(
                    pin = pin,
                    zoom = zoom,
                    pan = pan,
                    coreColor = StrataColors.SafetyAmber,
                    isSelected = pin.pinId == selectedPinId
                )
            }
        }
    }
}

private fun clampPan(pan: Offset, zoom: Float, width: Float, height: Float): Offset {
    val maxOffsetX = width * (zoom - 1f).coerceAtLeast(0f) + width * CanvasTokens.PAN_OVERSCROLL_RATIO
    val maxOffsetY = height * (zoom - 1f).coerceAtLeast(0f) + height * CanvasTokens.PAN_OVERSCROLL_RATIO
    return Offset(
        x = pan.x.coerceIn(-maxOffsetX, width * CanvasTokens.PAN_OVERSCROLL_RATIO),
        y = pan.y.coerceIn(-maxOffsetY, height * CanvasTokens.PAN_OVERSCROLL_RATIO)
    )
}

private fun DrawScope.drawEngineeringGrid(zoom: Float, pan: Offset) {
    val spacing = (CanvasTokens.GRID_STEP_DP.dp.toPx() * zoom).coerceAtLeast(CanvasTokens.MIN_GRID_SPACING_PX)
    var x = pan.x % spacing
    while (x <= size.width) {
        drawLine(StrataColors.BlueprintGridLine, Offset(x, 0f), Offset(x, size.height), 1f)
        x += spacing
    }
    var y = pan.y % spacing
    while (y <= size.height) {
        drawLine(StrataColors.BlueprintGridLine, Offset(0f, y), Offset(size.width, y), 1f)
        y += spacing
    }
}

private fun DrawScope.drawStructuralSchematic(
    category: StructureCategory,
    path: Path,
    zoom: Float,
    pan: Offset
) {
    path.reset()
    val strokeColor = StrataColors.SyncingCyan.copy(alpha = CanvasTokens.SCHEMATIC_ALPHA)
    val w = size.width * zoom
    val h = size.height * zoom
    fun tx(nx: Float) = pan.x + nx * w
    fun ty(ny: Float) = pan.y + ny * h

    when (category) {
        StructureCategory.BRIDGE,
        StructureCategory.VIADUCT -> {
            drawRect(
                color = strokeColor,
                topLeft = Offset(tx(CanvasTokens.BRIDGE_DECK_X), ty(CanvasTokens.BRIDGE_DECK_Y)),
                size = Size(w * CanvasTokens.BRIDGE_DECK_W, h * CanvasTokens.BRIDGE_DECK_H),
                style = Stroke(2.dp.toPx())
            )
            drawRect(
                color = strokeColor,
                topLeft = Offset(tx(CanvasTokens.PIER_LEFT_X), ty(CanvasTokens.PIER_Y)),
                size = Size(w * CanvasTokens.PIER_W, h * CanvasTokens.PIER_H),
                style = Stroke(2.dp.toPx())
            )
            drawRect(
                color = strokeColor,
                topLeft = Offset(tx(CanvasTokens.PIER_RIGHT_X), ty(CanvasTokens.PIER_Y)),
                size = Size(w * CanvasTokens.PIER_W, h * CanvasTokens.PIER_H),
                style = Stroke(2.dp.toPx())
            )
        }
        StructureCategory.TUNNEL -> {
            val center = Offset(tx(CanvasTokens.TUNNEL_CX), ty(CanvasTokens.TUNNEL_CY))
            val radius = minOf(w, h) * CanvasTokens.TUNNEL_OUTER_R
            val innerRadius = radius * CanvasTokens.TUNNEL_INNER_RATIO
            drawCircle(color = strokeColor, radius = radius, center = center, style = Stroke(2.dp.toPx()))
            drawCircle(color = strokeColor, radius = innerRadius, center = center, style = Stroke(1.5.dp.toPx()))
            for (seg in 0 until CanvasTokens.TUNNEL_SEGMENTS) {
                val angle = seg * CanvasTokens.TUNNEL_ANGLE_STEP
                val inner = Offset(
                    center.x + (innerRadius * cos(angle)).toFloat(),
                    center.y + (innerRadius * sin(angle)).toFloat()
                )
                val outer = Offset(
                    center.x + (radius * cos(angle)).toFloat(),
                    center.y + (radius * sin(angle)).toFloat()
                )
                drawLine(strokeColor, inner, outer, 1.5.dp.toPx())
            }
        }
        StructureCategory.DAM,
        StructureCategory.HIGH_RISE -> {
            path.moveTo(tx(CanvasTokens.PYLON_TOP_LEFT_X), ty(CanvasTokens.PYLON_TOP_Y))
            path.lineTo(tx(CanvasTokens.PYLON_TOP_RIGHT_X), ty(CanvasTokens.PYLON_TOP_Y))
            path.lineTo(tx(CanvasTokens.PYLON_BOT_RIGHT_X), ty(CanvasTokens.PYLON_BOT_Y))
            path.lineTo(tx(CanvasTokens.PYLON_BOT_LEFT_X), ty(CanvasTokens.PYLON_BOT_Y))
            path.close()
            drawPath(path = path, color = strokeColor, style = Stroke(2.dp.toPx()))
        }
    }
}

private fun DrawScope.drawDefectMarker(
    pin: DefectPin,
    zoom: Float,
    pan: Offset,
    coreColor: Color,
    isSelected: Boolean
) {
    val center = Offset(
        x = pan.x + pin.normalizedX * size.width * zoom,
        y = pan.y + pin.normalizedY * size.height * zoom
    )
    val haloColor = if (isSelected) StrataColors.HazardCrimson else coreColor
    drawCircle(
        color = haloColor.copy(alpha = CanvasTokens.HALO_ALPHA),
        radius = CanvasTokens.PIN_OUTER_RADIUS_DP.dp.toPx(),
        center = center
    )
    drawCircle(
        color = coreColor,
        radius = CanvasTokens.PIN_INNER_RADIUS_DP.dp.toPx(),
        center = center
    )
    if (isSelected) {
        drawCircle(
            StrataColors.TextPrimary,
            radius = CanvasTokens.PIN_OUTER_RADIUS_DP.dp.toPx(),
            center = center,
            style = Stroke(2.dp.toPx())
        )
    }
}
