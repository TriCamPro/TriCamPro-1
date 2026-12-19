package com.tricampro.camera.ui

import android.view.TextureView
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
import androidx.compose.runtime.DisposableEffect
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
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
fun CameraScreen(
    viewModel: CameraViewModel,
    onViewfinderActiveChange: (Boolean) -> Unit = {}
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    val hostView = androidx.compose.ui.platform.LocalView.current

    var showSettings by remember { mutableStateOf(false) }
    var showMediaPreview by remember { mutableStateOf(false) }
    var isZoomRulerExpanded by remember { mutableStateOf(false) }
    var viewfinderSize by remember { mutableStateOf(IntSize(1, 1)) }
    var previewViewRef by remember { mutableStateOf<PreviewView?>(null) }

    // Apply persisted "Keep Screen Awake" setting dynamically while on the camera screen
    DisposableEffect(hostView, state.keepScreenOn) {
        hostView.keepScreenOn = state.keepScreenOn
        val window = (hostView.context as? android.app.Activity)?.window
        if (state.keepScreenOn) {
            window?.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            hostView.keepScreenOn = false
            window?.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // Track whether the live camera viewfinder is active (no Settings or Gallery modal open) for hardware volume shutter
    val isLiveViewfinderActive = !showSettings && !showMediaPreview
    DisposableEffect(isLiveViewfinderActive) {
        onViewfinderActiveChange(isLiveViewfinderActive)
        onDispose {
            onViewfinderActiveChange(false)
        }
    }

    // Ensure direct Camera2 ultrawide session is cleanly paused/resumed with app lifecycle
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> viewModel.pauseDirectCameraIfActive()
                Lifecycle.Event.ON_RESUME -> viewModel.resumeDirectCameraIfActive()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.pauseDirectCameraIfActive()
        }
    }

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

            // 2. Live Viewfinder (CameraX PreviewView + Direct Camera2 TextureView fallback for Galaxy A30 0.5x)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .zIndex(0f)
                    .clipToBounds()
                    .background(Color.Black)
                    .onSizeChanged { viewfinderSize = it }
                    .pointerInput(state.isUsingDirectCamera2Ultrawide) {
                        detectTapGestures { offset ->
                            if (isZoomRulerExpanded) {
                                isZoomRulerExpanded = false
                            }
                            val point = if (state.isUsingDirectCamera2Ultrawide) {
                                null
                            } else {
                                previewViewRef?.meteringPointFactory?.createPoint(offset.x, offset.y)
                            }
                            val nx = offset.x / viewfinderSize.width.coerceAtLeast(1).toFloat()
                            val ny = offset.y / viewfinderSize.height.coerceAtLeast(1).toFloat()
                            viewModel.triggerTapToFocus(point, nx, ny)
                        }
                    }
                    .pointerInput(
                        state.currentZoom,
                        state.hardwareInfo.hasPhysicalUltrawide,
                        state.hardwareInfo.maxDigitalZoom
                    ) {
                        detectTransformGestures { _, _, zoomChange, _ ->
                            if (zoomChange != 1f) {
                                viewModel.setPinchZoom(state.currentZoom * zoomChange)
                            }
                        }
                    }
            ) {
                // Keep CameraX PreviewView mounted so switching back from direct 0.5x Camera2 to 1.0x/front is instant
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

                // Direct Camera2 TextureView rendered cleanly above PreviewView when 0.5x uses hidden ID "2"/"50"/"51"
                if (state.isUsingDirectCamera2Ultrawide) {
                    AndroidView(
                        factory = { ctx ->
                            TextureView(ctx).apply {
                                isOpaque = true
                                viewModel.attachUltrawideTextureView(this)
                            }
                        },
                        onRelease = {
                            viewModel.detachUltrawideTextureView()
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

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

            // 4. Adaptive Dynamic Zoom Pills & Scrollable One UI Zoom Ruler, 6 Mode Tabs, Gallery & Non-Blocking Shutter
            Box(modifier = Modifier.zIndex(9f)) {
                ShutterAndLensBar(
                    state = state,
                    isZoomRulerExpanded = isZoomRulerExpanded,
                    onZoomRulerExpandedChange = { isZoomRulerExpanded = it },
                    onSelectZoomStop = viewModel::selectZoomStop,
                    onZoomChange = viewModel::setZoomRatio,
                    onSelectCaptureMode = viewModel::selectCaptureMode,
                    onShutterClick = viewModel::onShutterPressed,
                    onStartBurst = viewModel::startBurstCapture,
                    onStopBurst = viewModel::stopBurstCapture,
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
            onCustomWatermarkTextChange = viewModel::setCustomWatermarkText,
            onSelectGridMode = viewModel::setGridMode,
            onToggleShutterSound = viewModel::setShutterSoundEnabled,
            onToggleKeepScreenOn = viewModel::setKeepScreenOn,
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
            onDeleteItems = viewModel::deleteMediaItems,
            onBatchDeleteConfirmed = viewModel::onBatchDeleteConfirmed,
            onDismiss = { showMediaPreview = false }
        )
    }
}
