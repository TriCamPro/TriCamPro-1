package com.tricampro.camera.ui.components

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as ComposeSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.CaptureMode
import com.tricampro.camera.ui.theme.TriCamColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

@Composable
fun ShutterAndLensBar(
    state: CameraUiState,
    isZoomRulerExpanded: Boolean,
    onZoomRulerExpandedChange: (Boolean) -> Unit,
    onSelectZoomStop: (Float) -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectCaptureMode: (CaptureMode) -> Unit,
    onShutterClick: () -> Unit,
    onStartBurst: (isHoldMode: Boolean) -> Unit,
    onStopBurst: () -> Unit,
    onSwitchCamera: () -> Unit,
    onOpenThumbnail: () -> Unit
) {
    val accent = Color(state.brandMode.accentHex)
    val haptics = LocalHapticFeedback.current

    val hasUltrawide = state.hardwareInfo.hasPhysicalUltrawide
    val minZoom = if (hasUltrawide) 0.5f else 1.0f
    val maxZoom = remember(state.hardwareInfo.maxDigitalZoom) {
        val raw = state.hardwareInfo.maxDigitalZoom
        if (raw > 1.0f) raw else 8.0f
    }
    val zoomStops = remember(hasUltrawide, maxZoom) {
        buildDynamicZoomStops(hasUltrawide = hasUltrawide, maxZoom = maxZoom)
    }
    val majorRulerStops = remember(hasUltrawide, maxZoom) {
        buildMajorRulerStops(hasUltrawide = hasUltrawide, maxZoom = maxZoom)
    }

    var rulerInteractionTick by remember { mutableIntStateOf(0) }
    var isScrubbingZoom by remember { mutableStateOf(false) }

    // Auto-collapse scrollable zoom ruler after ~2.5s of inactivity
    LaunchedEffect(isZoomRulerExpanded, rulerInteractionTick, isScrubbingZoom) {
        if (isZoomRulerExpanded && !isScrubbingZoom) {
            delay(2500L)
            onZoomRulerExpandedChange(false)
        }
    }

    // Close zoom ruler cleanly if switched to front selfie camera
    LaunchedEffect(state.isFrontCamera) {
        if (state.isFrontCamera && isZoomRulerExpanded) {
            onZoomRulerExpandedChange(false)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xF507080B))
            .navigationBarsPadding()
            .padding(top = 10.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Dynamic Zoom Selector / Expandable One UI Scrollable Zoom Ruler
        if (!state.isFrontCamera) {
            val currentZoomState by rememberUpdatedState(state.currentZoom)
            var lastHapticStop by remember { mutableStateOf<Float?>(null) }

            AnimatedContent(
                targetState = isZoomRulerExpanded,
                transitionSpec = {
                    (fadeIn(tween(180)) + expandVertically(tween(180))) togetherWith
                        (fadeOut(tween(140)) + shrinkVertically(tween(140)))
                },
                label = "zoomBarTransition"
            ) { expanded ->
                if (expanded) {
                    ZoomArcRuler(
                        currentZoom = state.currentZoom,
                        minZoom = minZoom,
                        maxZoom = maxZoom,
                        quickStops = zoomStops,
                        majorStops = majorRulerStops,
                        accent = accent,
                        onScrubStart = {
                            isScrubbingZoom = true
                            lastHapticStop = findNearestMajorStop(state.currentZoom, majorRulerStops)
                        },
                        onScrubEnd = {
                            isScrubbingZoom = false
                            rulerInteractionTick++
                        },
                        onZoomChange = { nextZoom ->
                            val clamped = nextZoom.coerceIn(minZoom, maxZoom)
                            val crossed = findCrossedMajorStop(clamped, majorRulerStops, lastHapticStop)
                            if (crossed != null) {
                                lastHapticStop = crossed
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            rulerInteractionTick++
                            onZoomChange(clamped)
                        },
                        onSelectStop = { stop ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            rulerInteractionTick++
                            onSelectZoomStop(stop)
                        }
                    )
                } else {
                    CompactZoomPillsRow(
                        currentZoom = state.currentZoom,
                        minZoom = minZoom,
                        maxZoom = maxZoom,
                        stops = zoomStops,
                        accent = accent,
                        onTapStop = { stop ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelectZoomStop(stop)
                            rulerInteractionTick++
                            onZoomRulerExpandedChange(true)
                        },
                        onLongPress = {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            rulerInteractionTick++
                            onZoomRulerExpandedChange(true)
                        },
                        onDragExpandAndScrub = { dragDeltaPx ->
                            if (!isScrubbingZoom) {
                                isScrubbingZoom = true
                                lastHapticStop = findNearestMajorStop(currentZoomState, majorRulerStops)
                                onZoomRulerExpandedChange(true)
                            }
                            val nextZoom = applyLogZoomDelta(
                                currentZoom = currentZoomState,
                                deltaPx = dragDeltaPx,
                                minZoom = minZoom,
                                maxZoom = maxZoom,
                                pixelsPerFullRange = 280f
                            )
                            val crossed = findCrossedMajorStop(nextZoom, majorRulerStops, lastHapticStop)
                            if (crossed != null) {
                                lastHapticStop = crossed
                                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            }
                            rulerInteractionTick++
                            onZoomChange(nextZoom)
                        },
                        onDragEnd = {
                            isScrubbingZoom = false
                            rulerInteractionTick++
                        }
                    )
                }
            }
        }

        // Capture Mode Selector (PHOTO / PORTRAIT / NIGHT / NIGHT+ / VIDEO / BURST)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            CaptureMode.entries.forEach { mode ->
                val selected = mode == state.captureMode
                val color by animateColorAsState(
                    targetValue = if (selected) accent else TriCamColors.TextMuted,
                    label = "captureModeColor"
                )
                Text(
                    text = mode.label,
                    color = color,
                    fontSize = 11.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    letterSpacing = 0.6.sp,
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectCaptureMode(mode) }
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }
        }

        // Bottom Row: Thumbnail Preview — Non-Blocking Brand Shutter Button — Front/Back Switch
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ThumbnailPreviewButton(
                uri = state.lastCapturedUri,
                isVideo = state.lastCapturedIsVideo,
                pendingSaves = state.pendingSavesCount,
                onClick = onOpenThumbnail
            )

            BrandShutterButton(
                brandMode = state.brandMode,
                captureMode = state.captureMode,
                isRecording = state.isRecording,
                isNightCapturing = state.isNightCapturing,
                nightProgress = state.nightFusionProgress,
                isNightPlusCapturing = state.isNightPlusCapturing,
                nightPlusProgress = state.nightPlusProgress,
                isBurstCapturing = state.isBurstCapturing,
                burstShotCount = state.burstShotCount,
                burstMaxShots = state.burstMaxShots,
                onClick = onShutterClick,
                onStartBurst = onStartBurst,
                onStopBurst = onStopBurst
            )

            IconButton(
                onClick = onSwitchCamera,
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF1C2029))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Cameraswitch,
                    contentDescription = "Switch front and back camera",
                    tint = TriCamColors.TextPrimary
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CompactZoomPillsRow(
    currentZoom: Float,
    minZoom: Float,
    maxZoom: Float,
    stops: List<Float>,
    accent: Color,
    onTapStop: (Float) -> Unit,
    onLongPress: () -> Unit,
    onDragExpandAndScrub: (Float) -> Unit,
    onDragEnd: () -> Unit
) {
    val activeStop = remember(currentZoom, stops) {
        stops.minByOrNull { abs(it - currentZoom) } ?: 1.0f
    }

    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color(0xFF14171F))
            .border(1.dp, Color(0xFF232836), RoundedCornerShape(50))
            .pointerInput(minZoom, maxZoom) {
                detectHorizontalDragGestures(
                    onDragEnd = onDragEnd,
                    onDragCancel = onDragEnd,
                    onHorizontalDrag = { change, dragAmount ->
                        change.consume()
                        onDragExpandAndScrub(dragAmount)
                    }
                )
            }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        stops.forEach { stop ->
            val active = abs(stop - activeStop) < 0.01f
            val label = if (active && abs(currentZoom - stop) > 0.12f) {
                formatZoomLabel(currentZoom, forceDecimal = true)
            } else {
                formatZoomLabel(stop, forceDecimal = stop < 1f)
            }

            Box(
                modifier = Modifier
                    .widthIn(min = 34.dp)
                    .height(34.dp)
                    .clip(CircleShape)
                    .background(if (active) accent else Color.Transparent)
                    .combinedClickable(
                        onClick = { onTapStop(stop) },
                        onLongClick = onLongPress
                    )
                    .padding(horizontal = 7.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    color = if (active) Color.Black else TriCamColors.TextPrimary,
                    fontSize = 11.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * Samsung One UI-inspired sleek scrollable arc zoom ruler with floating decimal badge,
 * logarithmic spacing from minZoom up to true hardware maxZoomRatio, major ticks,
 * parabolic arc curvature, and real-time horizontal scrub control.
 */
@Composable
private fun ZoomArcRuler(
    currentZoom: Float,
    minZoom: Float,
    maxZoom: Float,
    quickStops: List<Float>,
    majorStops: List<Float>,
    accent: Color,
    onScrubStart: () -> Unit,
    onScrubEnd: () -> Unit,
    onZoomChange: (Float) -> Unit,
    onSelectStop: (Float) -> Unit
) {
    val density = LocalDensity.current
    val currentZoomUpdated by rememberUpdatedState(currentZoom)
    val trackSpanPx = with(density) { 260.dp.toPx() }
    val labelTextSizePx = with(density) { 9.5.sp.toPx() }

    val labelPaint = remember(labelTextSizePx) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = labelTextSizePx
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0xE610131A))
            .border(1.dp, Color(0xFF282E3D), RoundedCornerShape(18.dp))
            .padding(top = 8.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        // Floating live decimal zoom badge centered directly above the ruler needle
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(50))
                .background(Color(0xFF1A1F2B))
                .border(1.dp, accent.copy(alpha = 0.7f), RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = formatZoomLabel(currentZoom, forceDecimal = currentZoom < 20f && currentZoom % 1f != 0f),
                color = accent,
                fontSize = 13.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.ExtraBold
            )
        }

        // Scrollable One UI-style arc ruler track
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .pointerInput(minZoom, maxZoom, trackSpanPx) {
                    detectHorizontalDragGestures(
                        onDragStart = { onScrubStart() },
                        onDragEnd = onScrubEnd,
                        onDragCancel = onScrubEnd,
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            val next = applyLogZoomDelta(
                                currentZoom = currentZoomUpdated,
                                deltaPx = dragAmount,
                                minZoom = minZoom,
                                maxZoom = maxZoom,
                                pixelsPerFullRange = trackSpanPx
                            )
                            onZoomChange(next)
                        }
                    )
                }
        ) {
            val centerX = size.width / 2f
            val baseLineY = size.height * 0.50f
            val currentT = zoomToLogNorm(currentZoom, minZoom, maxZoom)
            val halfVisibleNorm = 0.42f
            val pxPerNorm = (size.width / 2f) / halfVisibleNorm

            // Fine minor ticks along the log zoom axis
            val minorStep = 0.02f
            var t = 0f
            while (t <= 1.001f) {
                val delta = t - currentT
                if (abs(delta) <= halfVisibleNorm) {
                    val x = centerX + delta * pxPerNorm
                    val normDist = (abs(delta) / halfVisibleNorm).coerceIn(0f, 1f)
                    val arcDrop = normDist * normDist * 9.dp.toPx()
                    val alpha = (1f - normDist * 0.85f).coerceIn(0.08f, 1f)

                    drawLine(
                        color = Color.White.copy(alpha = 0.36f * alpha),
                        start = Offset(x, baseLineY - 5.dp.toPx() + arcDrop),
                        end = Offset(x, baseLineY + 5.dp.toPx() + arcDrop),
                        strokeWidth = 1.dp.toPx(),
                        cap = StrokeCap.Round
                    )
                }
                t += minorStep
            }

            // Tall major stop ticks + crisp zoom stop labels curved along the arc
            majorStops.forEach { stop ->
                val stopT = zoomToLogNorm(stop, minZoom, maxZoom)
                val delta = stopT - currentT
                if (abs(delta) <= halfVisibleNorm) {
                    val x = centerX + delta * pxPerNorm
                    val normDist = (abs(delta) / halfVisibleNorm).coerceIn(0f, 1f)
                    val arcDrop = normDist * normDist * 9.dp.toPx()
                    val alpha = (1f - normDist * 0.72f).coerceIn(0.18f, 1f)
                    val isNearCurrent = abs(delta) < 0.025f

                    drawLine(
                        color = if (isNearCurrent) accent else Color.White.copy(alpha = 0.90f * alpha),
                        start = Offset(x, baseLineY - 10.dp.toPx() + arcDrop),
                        end = Offset(x, baseLineY + 8.dp.toPx() + arcDrop),
                        strokeWidth = if (isNearCurrent) 2.5.dp.toPx() else 1.7.dp.toPx(),
                        cap = StrokeCap.Round
                    )

                    labelPaint.color = if (isNearCurrent) {
                        accent.toArgb()
                    } else {
                        Color.White.copy(alpha = 0.80f * alpha).toArgb()
                    }
                    drawContext.canvas.nativeCanvas.drawText(
                        formatZoomLabel(stop, forceDecimal = stop < 1f),
                        x,
                        baseLineY + 21.dp.toPx() + arcDrop * 0.65f,
                        labelPaint
                    )
                }
            }

            // Fixed center indicator needle
            drawRoundRect(
                color = accent,
                topLeft = Offset(centerX - 1.5.dp.toPx(), 1.dp.toPx()),
                size = ComposeSize(3.dp.toPx(), baseLineY + 11.dp.toPx()),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            )
            drawCircle(
                color = accent,
                radius = 3.dp.toPx(),
                center = Offset(centerX, 3.dp.toPx())
            )
        }

        // Quick-jump compact stop buttons along the bottom of the ruler
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val activeStop = quickStops.minByOrNull { abs(it - currentZoom) } ?: 1.0f
            quickStops.forEach { stop ->
                val selected = abs(stop - activeStop) < 0.01f
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (selected) accent else Color(0xFF1D2230))
                        .clickable { onSelectStop(stop) }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = formatZoomLabel(stop, forceDecimal = stop < 1f),
                        color = if (selected) Color.Black else TriCamColors.TextPrimary,
                        fontSize = 10.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

private fun buildDynamicZoomStops(hasUltrawide: Boolean, maxZoom: Float): List<Float> {
    val stops = mutableListOf<Float>()
    if (hasUltrawide) stops.add(0.5f)
    stops.add(1.0f)
    if (maxZoom >= 2.0f) stops.add(2.0f)
    if (maxZoom >= 5.5f) stops.add(5.0f)
    if (maxZoom > 1.2f && stops.none { abs(it - maxZoom) < 0.45f }) {
        stops.add(maxZoom)
    }
    return stops
}

private fun buildMajorRulerStops(hasUltrawide: Boolean, maxZoom: Float): List<Float> {
    val candidates = listOf(0.5f, 1f, 2f, 3f, 5f, 8f, 10f, 15f, 20f, 30f, 50f, 100f)
    val result = mutableListOf<Float>()
    for (c in candidates) {
        if (c < 1f && !hasUltrawide) continue
        if (c <= maxZoom + 0.01f) {
            result.add(c)
        }
    }
    if (result.none { abs(it - maxZoom) < 0.4f } && maxZoom > 1f) {
        result.add(maxZoom)
    }
    return result.sorted()
}

private fun zoomToLogNorm(zoom: Float, minZoom: Float, maxZoom: Float): Float {
    if (maxZoom <= minZoom) return 0f
    val clamped = zoom.coerceIn(minZoom, maxZoom)
    return (ln(clamped / minZoom) / ln(maxZoom / minZoom)).coerceIn(0f, 1f)
}

private fun applyLogZoomDelta(
    currentZoom: Float,
    deltaPx: Float,
    minZoom: Float,
    maxZoom: Float,
    pixelsPerFullRange: Float
): Float {
    if (maxZoom <= minZoom || pixelsPerFullRange <= 0f) return currentZoom
    val currentT = zoomToLogNorm(currentZoom, minZoom, maxZoom)
    // Natural dial feel: dragging left zooms in (+t), dragging right zooms out (-t)
    val nextT = (currentT - deltaPx / pixelsPerFullRange).coerceIn(0f, 1f)
    return (minZoom * exp(nextT * ln(maxZoom / minZoom))).coerceIn(minZoom, maxZoom)
}

private fun findNearestMajorStop(zoom: Float, majorStops: List<Float>): Float? {
    return majorStops.minByOrNull { abs(it - zoom) }
}

private fun findCrossedMajorStop(
    zoom: Float,
    majorStops: List<Float>,
    lastStop: Float?
): Float? {
    val nearest = majorStops.minByOrNull { abs(it - zoom) } ?: return null
    val tolerance = (nearest * 0.06f).coerceAtLeast(0.06f)
    if (abs(zoom - nearest) <= tolerance && nearest != lastStop) {
        return nearest
    }
    return null
}

private fun formatZoomLabel(zoom: Float, forceDecimal: Boolean): String {
    val roundedInt = zoom.roundToInt()
    return if (!forceDecimal && abs(zoom - roundedInt) < 0.05f) {
        "${roundedInt}x"
    } else if (zoom >= 20f) {
        "${roundedInt}x"
    } else {
        String.format(Locale.US, "%.1fx", zoom)
    }
}

@Composable
private fun BrandShutterButton(
    brandMode: BrandMode,
    captureMode: CaptureMode,
    isRecording: Boolean,
    isNightCapturing: Boolean,
    nightProgress: Float,
    isNightPlusCapturing: Boolean,
    nightPlusProgress: Float,
    isBurstCapturing: Boolean,
    burstShotCount: Int,
    burstMaxShots: Int,
    onClick: () -> Unit,
    onStartBurst: (isHoldMode: Boolean) -> Unit,
    onStopBurst: () -> Unit
) {
    val ringColor = when (brandMode) {
        BrandMode.IPHONE -> Color.White
        BrandMode.GALAXY -> TriCamColors.GalaxyCyan
        BrandMode.OPPO -> TriCamColors.OppoOrange
    }
    val innerColor = when {
        captureMode == CaptureMode.VIDEO -> TriCamColors.RecordRed
        brandMode == BrandMode.OPPO -> TriCamColors.OppoOrange
        else -> Color.White
    }

    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed || isBurstCapturing) 0.90f else 1f,
        animationSpec = tween(durationMillis = 80),
        label = "shutterScale"
    )

    val gestureModifier = if (captureMode == CaptureMode.BURST) {
        Modifier.pointerInput(isBurstCapturing) {
            detectTapGestures(
                onPress = {
                    val downTimeMs = System.currentTimeMillis()
                    if (isBurstCapturing) {
                        tryAwaitRelease()
                        onStopBurst()
                    } else {
                        onStartBurst(true)
                        val released = tryAwaitRelease()
                        val heldMs = System.currentTimeMillis() - downTimeMs
                        // Holding stops immediately on release; a quick tap (< 260ms) continues auto-burst up to 20 frames
                        if (!released || heldMs >= 260L) {
                            onStopBurst()
                        }
                    }
                }
            )
        }
    } else {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            onClick = onClick
        )
    }

    // Shutter is NEVER blocked while saving photos in the background queue (zero-latency burst capture)
    Box(
        modifier = Modifier
            .size(74.dp)
            .clip(CircleShape)
            .border(3.dp, ringColor, CircleShape)
            .then(gestureModifier),
        contentAlignment = Alignment.Center
    ) {
        when {
            captureMode == CaptureMode.NIGHT && isNightCapturing -> {
                CircularProgressIndicator(
                    progress = { nightProgress.coerceIn(0.15f, 1f) },
                    color = ringColor,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(56.dp)
                )
            }
            captureMode == CaptureMode.NIGHT_PLUS && isNightPlusCapturing -> {
                val smoothProgress by animateFloatAsState(
                    targetValue = nightPlusProgress.coerceIn(0.05f, 1f),
                    animationSpec = tween(durationMillis = 120),
                    label = "nightPlusRing"
                )
                CircularProgressIndicator(
                    progress = { smoothProgress },
                    color = ringColor,
                    trackColor = Color.White.copy(alpha = 0.22f),
                    strokeWidth = 3.5.dp,
                    modifier = Modifier.size(66.dp)
                )
                Text(
                    text = "HOLD\nSTEADY",
                    color = Color.White,
                    fontSize = 8.sp,
                    lineHeight = 9.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
            captureMode == CaptureMode.BURST && isBurstCapturing -> {
                Box(
                    modifier = Modifier
                        .scale(scale)
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(innerColor),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "$burstShotCount/$burstMaxShots",
                        color = Color.Black,
                        fontSize = 13.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
            }
            isRecording -> {
                Box(
                    modifier = Modifier
                        .scale(scale)
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(TriCamColors.RecordRed)
                )
            }
            else -> {
                Box(
                    modifier = Modifier
                        .scale(scale)
                        .size(58.dp)
                        .clip(CircleShape)
                        .background(innerColor),
                    contentAlignment = Alignment.Center
                ) {
                    if (captureMode == CaptureMode.BURST) {
                        Text(
                            text = "BURST",
                            color = Color.Black,
                            fontSize = 9.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.5.sp
                        )
                    } else if (captureMode == CaptureMode.NIGHT_PLUS) {
                        Text(
                            text = "N+",
                            color = Color.Black,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.ExtraBold
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ThumbnailPreviewButton(
    uri: Uri?,
    isVideo: Boolean,
    pendingSaves: Int,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var thumbBitmap by remember(uri) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(uri, isVideo) {
        thumbBitmap = if (uri == null) null else withContext(Dispatchers.IO) {
            loadThumbnailSafe(context.contentResolver, uri, isVideo)
        }
    }

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1C2029))
            .border(1.dp, Color(0xFF2E3442), RoundedCornerShape(10.dp))
            .clickable(enabled = true, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        val bmp = thumbBitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "Last captured media",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (isVideo) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .size(20.dp)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                )
            }
        } else {
            Icon(
                imageVector = Icons.Rounded.PhotoLibrary,
                contentDescription = "No media yet",
                tint = TriCamColors.TextMuted,
                modifier = Modifier.size(22.dp)
            )
        }

        // Subtle non-blocking badge showing queued background saves
        if (pendingSaves > 0) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(3.dp)
                    .size(16.dp)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = 0.78f)),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator(
                    strokeWidth = 1.5.dp,
                    color = Color.White,
                    modifier = Modifier.size(10.dp)
                )
            }
        }
    }
}

private fun loadThumbnailSafe(resolver: ContentResolver, uri: Uri, isVideo: Boolean): Bitmap? {
    return runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            resolver.loadThumbnail(uri, Size(160, 160), null)
        } else if (!isVideo) {
            resolver.openInputStream(uri)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                BitmapFactory.decodeStream(stream, null, opts)
            }
        } else {
            null
        }
    }.getOrNull()
}
