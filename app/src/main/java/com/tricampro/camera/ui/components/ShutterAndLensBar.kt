package com.tricampro.camera.ui.components

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.net.Uri
import android.os.Build
import android.util.Size
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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
    onSwitchCamera: () -> Unit,
    onOpenThumbnail: () -> Unit
) {
    val accent = Color(state.brandMode.accentHex)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.84f))
            .navigationBarsPadding()
            .padding(top = 10.dp, bottom = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Lens & Zoom Selector Row (0.5x Ultrawide, 1x Main 16MP, 2x, 5x, 8x)
        if (!state.isFrontCamera) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF14171F))
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LensOption.entries.forEach { lens ->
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

        // Capture Mode Selector (PHOTO / NIGHT / VIDEO)
        Row(
            horizontalArrangement = Arrangement.spacedBy(24.dp),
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
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    letterSpacing = 0.8.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { onSelectCaptureMode(mode) }
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
        }

        // Bottom Row: Thumbnail Preview — Brand-Styled Shutter Button — Front/Back Switch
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
                onClick = onOpenThumbnail
            )

            BrandShutterButton(
                brandMode = state.brandMode,
                captureMode = state.captureMode,
                isRecording = state.isRecording,
                isCapturing = state.isCapturing,
                nightProgress = state.nightFusionProgress,
                onClick = onShutterClick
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
    isCapturing: Boolean,
    nightProgress: Float,
    onClick: () -> Unit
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

    Box(
        modifier = Modifier
            .size(74.dp)
            .clip(CircleShape)
            .border(3.dp, ringColor, CircleShape)
            .clickable(enabled = !isCapturing, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        if (isCapturing) {
            CircularProgressIndicator(
                progress = { if (nightProgress > 0f) nightProgress else 0.7f },
                color = ringColor,
                strokeWidth = 3.dp,
                modifier = Modifier.size(54.dp)
            )
        } else if (isRecording) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(TriCamColors.RecordRed)
            )
        } else {
            Box(
                modifier = Modifier
                    .size(58.dp)
                    .clip(CircleShape)
                    .background(innerColor)
            )
        }
    }
}

@Composable
private fun ThumbnailPreviewButton(
    uri: Uri?,
    isVideo: Boolean,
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
            .clickable(enabled = uri != null, onClick = onClick),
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
