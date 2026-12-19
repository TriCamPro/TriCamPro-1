package com.tricampro.camera.ui

import androidx.camera.view.PreviewView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.zIndex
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

    // Non-blocking shutter flash animation triggered instantly on every tap
    val flashAlpha = remember { Animatable(0f) }
    LaunchedEffect(state.shutterFlashId) {
        if (state.shutterFlashId > 0L) {
            flashAlpha.snapTo(0.65f)
            flashAlpha.animateTo(0f, animationSpec = tween(durationMillis = 120))
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TriCamColors.ObsidianBg)
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // 1. Prominent Top Toggle Bar (iPhone 18 Pro Max / Galaxy S26 Ultra / Oppo Find X10 Pro Max) + Settings Gear
            //    Explicit zIndex(10f) + statusBars & displayCutout inset padding keep it always visible and clickable.
            TopModeSwitcherBar(
                activeMode = state.brandMode,
                flashState = state.flashState,
                isRecording = state.isRecording,
                recordingElapsedSec = state.recordingElapsedSec,
                watermarkEnabled = state.watermarkEnabled,
                onSelectMode = viewModel::selectBrandMode,
                onCycleFlash = viewModel::cycleFlash,
                onOpenSettings = { showSettings = true },
                modifier = Modifier.zIndex(10f)
            )

            // 2. Live Hardware-Accelerated CameraX Viewfinder (clipped & strictly behind top/bottom chrome)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .zIndex(0f)
                    .clipToBounds()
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
                    .pointerInput(state.currentZoom, state.hardwareInfo.hasPhysicalUltrawide) {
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

                // Instant non-blocking shutter flash overlay
                if (flashAlpha.value > 0.01f) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color.White.copy(alpha = flashAlpha.value))
                    )
                }
            }

            // 3. Brand-Specific Pro Controls (Styles/Aperture, Fast Shutter/Horizon, 18 Hasselblad LUTs + ISO/Shutter)
            Box(modifier = Modifier.zIndex(8f)) {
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
            }

            // 4. Real Lens Switcher (0.5x physical only), Capture Mode Tabs, Gallery Thumbnail & Non-Blocking Shutter
            Box(modifier = Modifier.zIndex(9f)) {
                ShutterAndLensBar(
                    state = state,
                    onSelectLens = viewModel::selectLens,
                    onSelectCaptureMode = viewModel::selectCaptureMode,
                    onShutterClick = viewModel::onShutterPressed,
                    onSwitchCamera = viewModel::toggleFrontBackCamera,
                    onOpenThumbnail = {
                        viewModel.refreshGallery()
                        showMediaPreview = true
                    }
                )
            }
        }
    }

    if (showSettings) {
        SettingsBottomSheet(
            state = state,
            onDismiss = { showSettings = false },
            onToggleWatermark = viewModel::setWatermarkEnabled,
            onSelectGridMode = viewModel::setGridMode,
            onToggleShutterSound = viewModel::setShutterSoundEnabled,
            onSelectPresetFolder = viewModel::selectPresetSaveFolder,
            onSelectCustomFolder = viewModel::selectCustomSaveFolder
        )
    }

    if (showMediaPreview) {
        QuickMediaPreviewDialog(
            items = state.galleryItems,
            isLoading = state.isLoadingGallery,
            activeFolderDisplay = state.activeSaveFolderDisplay,
            accentColor = Color(state.brandMode.accentHex),
            onDeleteItem = viewModel::deleteMediaItem,
            onDismiss = { showMediaPreview = false }
        )
    }
}
