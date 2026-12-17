package com.tricampro.camera.ui

import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tricampro.camera.ui.components.ModeControlsOverlay
import com.tricampro.camera.ui.components.QuickMediaPreviewDialog
import com.tricampro.camera.ui.components.SettingsBottomSheet
import com.tricampro.camera.ui.components.ShutterAndLensBar
import com.tricampro.camera.ui.components.TopModeSwitcherBar
import com.tricampro.camera.ui.components.ViewfinderOverlays
import com.tricampro.camera.ui.theme.TriCamColors
import com.tricampro.camera.viewmodel.CameraViewModel

@Composable
fun CameraScreen(viewModel: CameraViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current

    var showSettings by remember { mutableStateOf(false) }
    var showMediaPreview by remember { mutableStateOf(false) }
    var viewfinderSize by remember { mutableStateOf(IntSize(1, 1)) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TriCamColors.ObsidianBg)
    ) {
        // 1. Prominent Top Toggle Bar (iPhone 18 Pro Max / Galaxy S26 Ultra / Oppo Find X10 Pro Max) + Settings Gear
        TopModeSwitcherBar(
            activeMode = state.brandMode,
            flashState = state.flashState,
            isRecording = state.isRecording,
            recordingElapsedSec = state.recordingElapsedSec,
            watermarkEnabled = state.watermarkEnabled,
            onSelectMode = viewModel::selectBrandMode,
            onCycleFlash = viewModel::cycleFlash,
            onOpenSettings = { showSettings = true }
        )

        // 2. Live Hardware-Accelerated CameraX Viewfinder + GLSL LUT + Tap-to-Focus + Pinch-to-Zoom
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(Color.Black)
                .onSizeChanged { viewfinderSize = it }
                .pointerInput(Unit) {
                    detectTapGestures { offset ->
                        val pv = previewViewRef ?: return@detectTapGestures
                        val point = pv.meteringPointFactory.createPoint(offset.x, offset.y)
                        val nx = offset.x / viewfinderSize.width.coerceAtLeast(1).toFloat()
                        val ny = offset.y / viewfinderSize.height.coerceAtLeast(1).toFloat()
                        viewModel.triggerTapToFocus(point, nx, ny)
                    }
                }
                .pointerInput(state.currentZoom) {
                    detectTransformGestures { _, _, zoomChange, _ ->
                        if (zoomChange != 1f) {
                            viewModel.setPinchZoom(state.currentZoom * zoomChange)
                        }
                    }
                }
        ) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).apply {
                        implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                        previewViewRef = this
                        viewModel.bindCamera(lifecycleOwner, surfaceProvider)
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            ViewfinderOverlays(state = state)
        }

        // 3. Brand-Specific Pro Controls (Styles/Aperture, Fast Shutter/Horizon, 18 Hasselblad LUTs + ISO/Shutter)
        ModeControlsOverlay(
            state = state,
            onSelectIphoneStyle = viewModel::selectIphoneStyle,
            onIphoneApertureChange = viewModel::setIphoneAperture,
            onToggleIphoneVideoStab = viewModel::toggleIphoneVideoStabilization,
            onSelectGalaxyFilter = viewModel::selectGalaxyFilter,
            onToggleFastShutter = viewModel::toggleFastShutterLock,
            onSelectFastShutterOption = viewModel::selectFastShutterOption,
            onToggleHorizonLock = viewModel::toggleHorizonLock,
            onSelectOppoFilter = viewModel::selectOppoFilter,
            onSelectOppoIso = viewModel::setOppoIso,
            onSelectOppoShutter = viewModel::setOppoShutter,
            onSelectOppoEvBias = viewModel::setOppoEvBias
        )

        // 4. Lens Switcher (0.5x–8x), Capture Mode Tabs, Thumbnail & Brand Shutter Button
        ShutterAndLensBar(
            state = state,
            onSelectLens = viewModel::selectLens,
            onSelectCaptureMode = viewModel::selectCaptureMode,
            onShutterClick = viewModel::onShutterPressed,
            onSwitchCamera = viewModel::toggleFrontBackCamera,
            onOpenThumbnail = {
                if (state.lastCapturedUri != null) showMediaPreview = true
            }
        )
    }

    if (showSettings) {
        SettingsBottomSheet(
            state = state,
            onDismiss = { showSettings = false },
            onToggleWatermark = viewModel::setWatermarkEnabled,
            onSelectGridMode = viewModel::setGridMode,
            onToggleShutterSound = viewModel::setShutterSoundEnabled
        )
    }

    val mediaUri = state.lastCapturedUri
    if (showMediaPreview && mediaUri != null) {
        QuickMediaPreviewDialog(
            uri = mediaUri,
            isVideo = state.lastCapturedIsVideo,
            accentColor = Color(state.brandMode.accentHex),
            onDismiss = { showMediaPreview = false }
        )
    }
}
