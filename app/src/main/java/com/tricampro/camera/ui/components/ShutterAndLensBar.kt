package com.tricampro.camera.ui.components

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.CaptureMode
import com.tricampro.camera.model.LensOption
import com.tricampro.camera.ui.theme.TriCamColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

@Composable
fun ShutterAndLensBar(
    state: CameraUiState,
    onSelectLens: (LensOption) -> Unit,
    onSelectCaptureMode: (CaptureMode) -> Unit,
    onShutterClick: () -> Unit,
    onStartBurst: (isHoldMode: Boolean) -> Unit,
    onStopBurst: () -> Unit,
    onSwitchCamera: () -> Unit,
    onOpenThumbnail: () -> Unit
) {
    val accent = Color(state.brandMode.accentHex)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xF507080B))
            .navigationBarsPadding()
            .padding(top = 10.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Lens & Zoom Selector Row (cleanly hides 0.5x when firmware does not expose a second rear lens)
        if (!state.isFrontCamera) {
            val visibleLenses = remember(state.hardwareInfo.hasPhysicalUltrawide) {
                if (state.hardwareInfo.hasPhysicalUltrawide) {
                    LensOption.entries
                } else {
                    LensOption.entries.filter { it != LensOption.ULTRAWIDE }
                }
            }
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF14171F))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                visibleLenses.forEach { lens ->
                    val active = state.activeLens == lens
                    val label = if (active && state.currentZoom != lens.zoomRatio && lens != LensOption.ULTRAWIDE) {
                        String.format(Locale.US, "%.1fx", state.currentZoom)
                    } else {
                        lens.tag
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(if (active) accent else Color.Transparent)
                            .clickable { onSelectLens(lens) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = label,
                            color = if (active) Color.Black else TriCamColors.TextPrimary,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
        }

        // Capture Mode Selector (PHOTO / PORTRAIT / NIGHT / VIDEO / PANO / BURST)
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
                isPanoramaCapturing = state.isPanoramaCapturing,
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

@Composable
private fun BrandShutterButton(
    brandMode: BrandMode,
    captureMode: CaptureMode,
    isRecording: Boolean,
    isNightCapturing: Boolean,
    nightProgress: Float,
    isPanoramaCapturing: Boolean,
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
            captureMode == CaptureMode.PANORAMA && isPanoramaCapturing -> {
                Box(
                    modifier = Modifier
                        .scale(scale)
                        .size(28.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(ringColor)
                )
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
                    } else if (captureMode == CaptureMode.PANORAMA) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .border(2.dp, Color.Black, RoundedCornerShape(4.dp))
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
