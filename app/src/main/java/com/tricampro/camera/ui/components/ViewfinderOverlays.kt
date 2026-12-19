package com.tricampro.camera.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.CaptureMode
import com.tricampro.camera.model.GridMode
import com.tricampro.camera.ui.theme.TriCamColors
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun ViewfinderOverlays(
    state: CameraUiState,
    panoramaStripThumbs: List<Bitmap> = emptyList(),
    modifier: Modifier = Modifier
) {
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var showFocusRing by remember { mutableStateOf(false) }

    LaunchedEffect(state.focusTriggerId) {
        if (state.focusTriggerId > 0L) {
            showFocusRing = true
            delay(1800)
            showFocusRing = false
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { viewportSize = it }
    ) {
        // 1. Composition Grid (3x3 or Golden Ratio)
        if (state.gridMode != GridMode.OFF) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val stroke = 1.dp.toPx()
                val lineColor = Color.White.copy(alpha = 0.24f)
                val ratios = if (state.gridMode == GridMode.RULE_OF_THIRDS) {
                    listOf(1f / 3f, 2f / 3f)
                } else {
                    listOf(0.382f, 0.618f)
                }
                ratios.forEach { r ->
                    val x = size.width * r
                    val y = size.height * r
                    drawLine(lineColor, Offset(x, 0f), Offset(x, size.height), strokeWidth = stroke)
                    drawLine(lineColor, Offset(0f, y), Offset(size.width, y), strokeWidth = stroke)
                }
            }
        }

        // 2. Hasselblad XPAN 65:24 Panoramic Mask Guides
        if (state.brandMode == BrandMode.OPPO && state.activeFilter.isXpan) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val targetHeight = size.width / (65f / 24f)
                val barHeight = ((size.height - targetHeight) / 2f).coerceAtLeast(0f)
                val maskColor = Color.Black.copy(alpha = 0.72f)
                drawRect(maskColor, topLeft = Offset.Zero, size = androidx.compose.ui.geometry.Size(size.width, barHeight))
                drawRect(maskColor, topLeft = Offset(0f, size.height - barHeight), size = androidx.compose.ui.geometry.Size(size.width, barHeight))
                drawLine(TriCamColors.OppoOrange.copy(alpha = 0.7f), Offset(0f, barHeight), Offset(size.width, barHeight), strokeWidth = 1.5.dp.toPx())
                drawLine(TriCamColors.OppoOrange.copy(alpha = 0.7f), Offset(0f, size.height - barHeight), Offset(size.width, size.height - barHeight), strokeWidth = 1.5.dp.toPx())
            }
        }

        // 3. Galaxy S26 Ultra Video Horizon Lock Level Indicator
        if (state.brandMode == BrandMode.GALAXY &&
            state.captureMode == CaptureMode.VIDEO &&
            state.horizonLockEnabled
        ) {
            val isLevel = abs(state.rollAngleDegrees) < 1.8f
            val levelColor = if (isLevel) TriCamColors.GalaxyCyan else Color.White.copy(alpha = 0.85f)
            Canvas(modifier = Modifier.fillMaxSize()) {
                val center = Offset(size.width / 2f, size.height / 2f)
                val span = 64.dp.toPx()
                val gap = 14.dp.toPx()
                val stroke = 2.dp.toPx()

                // Fixed horizontal reference ticks
                drawLine(Color.White.copy(alpha = 0.35f), Offset(center.x - span - 14.dp.toPx(), center.y), Offset(center.x - span, center.y), strokeWidth = stroke)
                drawLine(Color.White.copy(alpha = 0.35f), Offset(center.x + span, center.y), Offset(center.x + span + 14.dp.toPx(), center.y), strokeWidth = stroke)

                rotate(degrees = -state.rollAngleDegrees, pivot = center) {
                    drawLine(levelColor, Offset(center.x - span, center.y), Offset(center.x - gap, center.y), strokeWidth = stroke)
                    drawLine(levelColor, Offset(center.x + gap, center.y), Offset(center.x + span, center.y), strokeWidth = stroke)
                    drawCircle(levelColor, radius = 3.dp.toPx(), center = center)
                }
            }
        }

        // 4. Tap-to-Focus Reticle
        val focusNorm = state.focusPointNormalized
        if (showFocusRing && focusNorm != null && viewportSize.width > 0) {
            val boxPx = with(LocalDensity.current) { 64.dp.toPx() }
            val px = (focusNorm.first * viewportSize.width - boxPx / 2f).roundToInt()
            val py = (focusNorm.second * viewportSize.height - boxPx / 2f).roundToInt()
            val ringColor = Color(state.brandMode.accentHex)

            Box(
                modifier = Modifier
                    .offset { IntOffset(px, py) }
                    .size(64.dp)
                    .border(1.5.dp, ringColor, RoundedCornerShape(8.dp))
            )
        }

        // 4.5. Samsung-Style Live Horizontal Miniature Panorama Strip (0°..240°)
        if (state.captureMode == CaptureMode.PANORAMA) {
            val accent = Color(state.brandMode.accentHex)
            val isSweeping = state.isPanoramaCapturing
            val sweepProgress = state.panoramaProgress.coerceIn(0f, 1f)
            val yawInt = state.panoramaYawDegrees.roundToInt().coerceIn(0, state.panoramaMaxDegrees.roundToInt())
            val maxYawInt = state.panoramaMaxDegrees.roundToInt()

            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Live Gyro Warning Badge ("Move slower" / "Keep level")
                val warningText = state.panoramaWarning
                if (isSweeping && warningText != null) {
                    Text(
                        text = warningText,
                        color = Color.Black,
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .background(Color(0xFFFFB020))
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }

                // Miniature horizontal panorama preview strip box
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color.Black.copy(alpha = 0.48f))
                        .border(
                            width = if (isSweeping) 1.5.dp else 1.dp,
                            color = if (isSweeping) accent.copy(alpha = 0.90f) else Color.White.copy(alpha = 0.35f),
                            shape = RoundedCornerShape(8.dp)
                        )
                ) {
                    // Growing live strip thumbnails appended continuously as the phone rotates
                    if (panoramaStripThumbs.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(vertical = 2.dp),
                            horizontalArrangement = if (state.panoramaDirectionRight) Arrangement.Start else Arrangement.End
                        ) {
                            val maxVisibleWidth = (viewportSize.width - 48).coerceAtLeast(180)
                            val density = LocalDensity.current
                            val maxStripDp = with(density) { maxVisibleWidth.toDp() }
                            val sliceWidthDp = (maxStripDp / 31f).coerceAtLeast(8.dp)
                            val ordered = if (state.panoramaDirectionRight) {
                                panoramaStripThumbs
                            } else {
                                panoramaStripThumbs.asReversed()
                            }
                            ordered.forEach { slice ->
                                if (!slice.isRecycled) {
                                    Image(
                                        bitmap = slice.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .width(sliceWidthDp)
                                            .fillMaxHeight()
                                    )
                                }
                            }
                        }
                    }

                    // Center horizontal horizon guide line & sweep progress highlight
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val midY = size.height / 2f
                        drawLine(
                            color = Color.White.copy(alpha = 0.50f),
                            start = Offset(0f, midY),
                            end = Offset(size.width, midY),
                            strokeWidth = 1.2.dp.toPx()
                        )
                        if (isSweeping && sweepProgress > 0f) {
                            val startX = if (state.panoramaDirectionRight) 0f else size.width * (1f - sweepProgress)
                            val endX = if (state.panoramaDirectionRight) size.width * sweepProgress else size.width
                            drawLine(
                                color = accent,
                                start = Offset(startX, size.height - 2.dp.toPx()),
                                end = Offset(endX, size.height - 2.dp.toPx()),
                                strokeWidth = 3.dp.toPx()
                            )
                        }
                    }

                    // Directional sweep arrow tracking live progress
                    val density = LocalDensity.current
                    val horizontalMarginPx = with(density) { 36.dp.toPx() }
                    val arrowSizePx = with(density) { 28.dp.toPx() }
                    val sideInsetPx = with(density) { 10.dp.toPx() }
                    val usableTrackPx = (viewportSize.width - horizontalMarginPx - arrowSizePx - sideInsetPx * 2f).coerceAtLeast(100f)
                    val arrowFraction = if (state.panoramaDirectionRight) {
                        if (isSweeping) sweepProgress else 0.06f
                    } else {
                        if (isSweeping) (1f - sweepProgress) else 0.94f
                    }
                    val arrowOffsetPx = (sideInsetPx + usableTrackPx * arrowFraction).roundToInt()

                    Icon(
                        imageVector = if (state.panoramaDirectionRight) {
                            Icons.AutoMirrored.Rounded.ArrowForward
                        } else {
                            Icons.AutoMirrored.Rounded.ArrowBack
                        },
                        contentDescription = "Sweep panorama direction",
                        tint = accent,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .offset { IntOffset(arrowOffsetPx, 0) }
                            .size(28.dp)
                            .background(Color.Black.copy(alpha = 0.72f), RoundedCornerShape(50))
                            .padding(4.dp)
                    )
                }

                // Live readout bar below strip
                Text(
                    text = if (isSweeping) {
                        "$yawInt° / $maxYawInt° · ${state.panoramaFrameCount} frames · TAP STOP TO SAVE"
                    } else {
                        "TAP START & SWEEP LEFT OR RIGHT"
                    },
                    color = Color.White,
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .background(Color.Black.copy(alpha = 0.68f), RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
        }

        // 5. Night Mode / Burst Counter / Portrait / Background Save Queue Status Pill
        AnimatedVisibility(
            visible = state.statusBanner != null ||
                state.isBurstCapturing ||
                (state.captureMode == CaptureMode.NIGHT && state.isNightCapturing) ||
                state.pendingSavesCount > 0 ||
                (state.brandMode == BrandMode.IPHONE && state.captureMode == CaptureMode.PORTRAIT),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp, start = 16.dp, end = 16.dp)
        ) {
            val label = when {
                state.isBurstCapturing ->
                    "BURST ${state.burstShotCount} / ${state.burstMaxShots}"
                state.captureMode == CaptureMode.NIGHT && state.isNightCapturing ->
                    "Night Fusion ${(state.nightFusionProgress * 100).roundToInt()}%"
                state.pendingSavesCount > 1 ->
                    "Saving ${state.pendingSavesCount} photos..."
                state.pendingSavesCount == 1 && state.statusBanner == null ->
                    "Saving photo..."
                state.statusBanner != null ->
                    state.statusBanner
                else ->
                    "PORTRAIT · SUBJECT BOKEH"
            }
            Text(
                text = label,
                color = if (state.isBurstCapturing) Color(state.brandMode.accentHex) else Color.White,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                maxLines = 4,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.80f), RoundedCornerShape(8.dp))
                    .border(
                        1.dp,
                        if (state.isBurstCapturing) Color(state.brandMode.accentHex).copy(alpha = 0.65f) else Color.White.copy(alpha = 0.16f),
                        RoundedCornerShape(8.dp)
                    )
                    .padding(horizontal = 12.dp, vertical = 6.dp)
            )
        }
    }
}
