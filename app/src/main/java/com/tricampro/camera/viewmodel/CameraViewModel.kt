package com.tricampro.camera.viewmodel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CaptureRequest
import android.location.Location
import android.location.LocationManager
import android.media.MediaActionSound
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.core.content.ContextCompat
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.viewModelScope
import com.tricampro.camera.camera.Camera2ProControls
import com.tricampro.camera.camera.GlCameraEffectProcessor
import com.tricampro.camera.camera.HorizonSensorManager
import com.tricampro.camera.camera.LensManager
import com.tricampro.camera.data.SettingsRepository
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.CaptureMode
import com.tricampro.camera.model.FastShutterOption
import com.tricampro.camera.model.FlashState
import com.tricampro.camera.model.GridMode
import com.tricampro.camera.model.LensOption
import com.tricampro.camera.model.OppoShutterOption
import com.tricampro.camera.processing.PhotoPostProcessor
import com.tricampro.camera.processing.WatermarkMetadata
import com.tricampro.camera.processing.WatermarkRenderer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private sealed class PendingPhotoJob(
    val snapshot: CameraUiState,
    val hwMaxZoom: Float,
    val capturedAtMs: Long,
    val sequence: Long,
    val location: Location?
) {
    class Single(
        val jpegBytes: ByteArray,
        snapshot: CameraUiState,
        hwMaxZoom: Float,
        capturedAtMs: Long,
        sequence: Long,
        location: Location?
    ) : PendingPhotoJob(snapshot, hwMaxZoom, capturedAtMs, sequence, location)

    class NightFusion(
        val bracketFrames: List<ByteArray>,
        snapshot: CameraUiState,
        hwMaxZoom: Float,
        capturedAtMs: Long,
        sequence: Long,
        location: Location?
    ) : PendingPhotoJob(snapshot, hwMaxZoom, capturedAtMs, sequence, location)
}

class CameraViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    private val settingsRepo = SettingsRepository(appContext)
    private val lensManager = LensManager(appContext)
    private val horizonSensor = HorizonSensorManager(appContext)
    private val glProcessor = GlCameraEffectProcessor()

    // Dedicated fast executor solely for CameraX OnImageCapturedCallback byte extraction
    private val captureExecutor = Executors.newSingleThreadExecutor()

    // Dedicated background IO queue for LUT rendering, watermark compositing, EXIF GPS tagging & MediaStore saving
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saveQueue = Channel<PendingPhotoJob>(capacity = Channel.UNLIMITED)
    private val pendingSavesCounter = AtomicInteger(0)
    private val captureSequence = AtomicLong(0L)

    private var shutterSound: MediaActionSound? = runCatching {
        MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) }
    }.getOrNull()

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var recordingTimerJob: Job? = null
    private var statusClearJob: Job? = null
    private var lastSurfaceProvider: Preview.SurfaceProvider? = null
    private var lastLifecycleOwner: LifecycleOwner? = null

    init {
        // Sequential background consumer keeps memory usage safe on Galaxy A30 (3GB RAM) during rapid bursts
        ioScope.launch {
            for (job in saveQueue) {
                processAndSavePhotoJob(job)
            }
        }

        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { prefs ->
                _uiState.update {
                    it.copy(
                        watermarkEnabled = prefs.watermarkEnabled,
                        brandMode = prefs.brandMode,
                        gridMode = prefs.gridMode,
                        shutterSoundEnabled = prefs.shutterSoundEnabled
                    )
                }
                syncGlUniforms()
            }
        }

        viewModelScope.launch {
            horizonSensor.rollDegrees.collect { roll ->
                if (_uiState.value.brandMode == BrandMode.GALAXY && _uiState.value.horizonLockEnabled) {
                    _uiState.update { it.copy(rollAngleDegrees = roll) }
                }
            }
        }
        horizonSensor.start()

        ioScope.launch {
            loadLatestCapturedMedia()
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun bindCamera(lifecycleOwner: LifecycleOwner, surfaceProvider: Preview.SurfaceProvider) {
        lastLifecycleOwner = lifecycleOwner
        lastSurfaceProvider = surfaceProvider

        viewModelScope.launch {
            val provider = cameraProvider ?: ProcessCameraProvider.getInstance(appContext).await().also {
                cameraProvider = it
            }

            val state = _uiState.value
            val resolved = lensManager.resolveLens(
                provider = provider,
                targetLens = state.activeLens,
                isFrontCamera = state.isFrontCamera
            )

            // If user requested 0.5x but device HAL exposes no physical ultrawide, stay cleanly on 1.0x main lens
            if (!state.isFrontCamera && state.activeLens == LensOption.ULTRAWIDE && !resolved.usingPhysicalUltrawide) {
                _uiState.update {
                    it.copy(
                        activeLens = LensOption.MAIN,
                        currentZoom = 1.0f
                    )
                }
            }

            val resolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(
                    AspectRatioStrategy(
                        AspectRatio.RATIO_4_3,
                        AspectRatioStrategy.FALLBACK_RULE_AUTO
                    )
                )
                .build()

            val previewBuilder = Preview.Builder()
                .setResolutionSelector(resolutionSelector)

            if (state.brandMode == BrandMode.IPHONE && state.iphoneVideoStabilization &&
                state.captureMode == CaptureMode.VIDEO && state.hardwareInfo.supportsPreviewStabilization
            ) {
                previewBuilder.setPreviewStabilizationEnabled(true)
            }

            val preview = previewBuilder.build().apply {
                setSurfaceProvider(surfaceProvider)
            }

            val useCaseGroupBuilder = UseCaseGroup.Builder()
                .addUseCase(preview)

            if (state.captureMode == CaptureMode.VIDEO) {
                val qualitySelector = QualitySelector.from(Quality.FHD)
                val recorder = Recorder.Builder()
                    .setQualitySelector(qualitySelector)
                    .build()

                val videoBuilder = VideoCapture.Builder(recorder)
                if (state.brandMode == BrandMode.IPHONE && state.iphoneVideoStabilization &&
                    state.hardwareInfo.supportsVideoStabilization
                ) {
                    videoBuilder.setVideoStabilizationEnabled(true)
                }

                // Target steady 30fps on Exynos 7904 for 1080p video
                val fpsExtender = Camera2Interop.Extender(videoBuilder)
                fpsExtender.setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    android.util.Range(30, 30)
                )

                val vCapture = videoBuilder.build()
                videoCapture = vCapture
                imageCapture = null
                useCaseGroupBuilder.addUseCase(vCapture)
            } else {
                val imgCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(92)
                    .setResolutionSelector(resolutionSelector)
                    .setFlashMode(mapFlashMode(state.flashState))
                    .build()
                imageCapture = imgCapture
                videoCapture = null
                useCaseGroupBuilder.addUseCase(imgCapture)
            }

            // Attach Preview-only OpenGL ES 2.0 processor (zero fake warp; LUTs, vignette & DOF only)
            val glEffect = glProcessor.createCameraEffect()
            val groupWithEffect = UseCaseGroup.Builder().apply {
                addUseCase(preview)
                imageCapture?.let { addUseCase(it) }
                videoCapture?.let { addUseCase(it) }
                addEffect(glEffect)
            }.build()

            val camera = try {
                provider.unbindAll()
                provider.bindToLifecycle(lifecycleOwner, resolved.selector, groupWithEffect)
            } catch (_: Throwable) {
                // Retry without GL effect first (OEM HAL compatibility)
                try {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, resolved.selector, useCaseGroupBuilder.build())
                } catch (_: Throwable) {
                    // If secondary ultrawide Camera2 ID failed to bind, revert cleanly to main 1.0x lens
                    if (state.activeLens == LensOption.ULTRAWIDE && !state.isFrontCamera) {
                        val fallbackResolved = lensManager.resolveLens(provider, LensOption.MAIN, false)
                        _uiState.update {
                            it.copy(
                                activeLens = LensOption.MAIN,
                                currentZoom = 1.0f,
                                statusBanner = "Ultrawide lens unavailable"
                            )
                        }
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, fallbackResolved.selector, useCaseGroupBuilder.build())
                    } else {
                        return@launch
                    }
                }
            }

            boundCamera = camera
            val hwCaps = lensManager.inspectCapabilities(provider, camera.cameraInfo)
            _uiState.update { it.copy(hardwareInfo = hwCaps) }

            applyZoomToCamera(camera, resolved.initialZoomRatio, _uiState.value.currentZoom)
            Camera2ProControls.applyState(camera, _uiState.value)
            syncGlUniforms()
        }
    }

    private fun rebindIfReady() {
        val owner = lastLifecycleOwner ?: return
        val provider = lastSurfaceProvider ?: return
        bindCamera(owner, provider)
    }

    private fun mapFlashMode(flash: FlashState): Int = when (flash) {
        FlashState.OFF -> ImageCapture.FLASH_MODE_OFF
        FlashState.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashState.ON -> ImageCapture.FLASH_MODE_ON
    }

    private fun applyZoomToCamera(camera: Camera, initialRatio: Float, requestedZoom: Float) {
        val zoomState = camera.cameraInfo.zoomState.value
        val minZ = zoomState?.minZoomRatio ?: 1.0f
        val maxZ = zoomState?.maxZoomRatio ?: 8.0f
        val effective = if (_uiState.value.activeLens == LensOption.ULTRAWIDE) {
            initialRatio.coerceIn(minZ, maxZ)
        } else {
            requestedZoom.coerceIn(minZ, maxZ)
        }
        camera.cameraControl.setZoomRatio(effective)
    }

    private fun syncGlUniforms() {
        val s = _uiState.value
        val filter = s.activeFilter
        val blur = if (s.brandMode == BrandMode.IPHONE && s.captureMode != CaptureMode.VIDEO) {
            ((4.0f - s.iphoneApertureFStop) / (4.0f - 1.48f)).coerceIn(0f, 1f)
        } else 0f

        val hwMax = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8.0f
        val hybridScale = if (s.currentZoom > hwMax) (s.currentZoom / hwMax) else 1.0f

        glProcessor.updateRenderParams(
            rowMajor4x5 = filter.colorMatrix,
            vignette = filter.vignetteStrength,
            shadowToe = if (s.brandMode == BrandMode.OPPO && s.captureMode == CaptureMode.NIGHT) {
                (filter.shadowPreserve + 0.14f).coerceAtMost(0.55f)
            } else filter.shadowPreserve,
            dofBlur = blur,
            focusNormalized = s.focusPointNormalized ?: (0.5f to 0.5f),
            digitalZoomCrop = hybridScale
        )
    }

    fun selectBrandMode(mode: BrandMode) {
        _uiState.update { it.copy(brandMode = mode, statusBanner = null) }
        viewModelScope.launch { settingsRepo.setBrandMode(mode) }
        boundCamera?.let { cam ->
            viewModelScope.launch { Camera2ProControls.applyState(cam, _uiState.value) }
        }
        syncGlUniforms()
    }

    fun selectCaptureMode(mode: CaptureMode) {
        if (_uiState.value.isRecording) return
        val prevMode = _uiState.value.captureMode
        _uiState.update { it.copy(captureMode = mode) }
        if ((prevMode == CaptureMode.VIDEO) != (mode == CaptureMode.VIDEO)) {
            rebindIfReady()
        } else {
            boundCamera?.let { cam ->
                viewModelScope.launch { Camera2ProControls.applyState(cam, _uiState.value) }
            }
            syncGlUniforms()
        }
    }

    fun selectLens(lens: LensOption) {
        if (_uiState.value.isRecording) return
        // Refuse 0.5x cleanly when no physical ultrawide exists on the device
        if (lens == LensOption.ULTRAWIDE && !_uiState.value.hardwareInfo.hasPhysicalUltrawide) {
            return
        }

        val prevLens = _uiState.value.activeLens
        _uiState.update {
            it.copy(
                activeLens = lens,
                currentZoom = lens.zoomRatio,
                isFrontCamera = false
            )
        }

        val switchingPhysicalWide = (prevLens == LensOption.ULTRAWIDE) != (lens == LensOption.ULTRAWIDE)
        if (switchingPhysicalWide) {
            // Unbind and rebind Preview + ImageCapture directly to physical ultrawide or main Camera2 ID
            rebindIfReady()
        } else {
            boundCamera?.let { applyZoomToCamera(it, lens.zoomRatio, lens.zoomRatio) }
            syncGlUniforms()
        }
    }

    fun setPinchZoom(newZoom: Float) {
        val minAllowed = if (_uiState.value.hardwareInfo.hasPhysicalUltrawide) 0.5f else 1.0f
        val clamped = newZoom.coerceIn(minAllowed, 8.0f)
        val matchedLens = when {
            clamped < 0.75f && _uiState.value.hardwareInfo.hasPhysicalUltrawide -> LensOption.ULTRAWIDE
            clamped < 1.5f -> LensOption.MAIN
            clamped < 3.5f -> LensOption.TELE_2X
            clamped < 6.5f -> LensOption.TELE_5X
            else -> LensOption.TELE_8X
        }
        val prevWasWide = _uiState.value.activeLens == LensOption.ULTRAWIDE
        val nowIsWide = matchedLens == LensOption.ULTRAWIDE

        _uiState.update { it.copy(currentZoom = clamped, activeLens = matchedLens) }
        if (prevWasWide != nowIsWide) {
            rebindIfReady()
        } else {
            boundCamera?.let { applyZoomToCamera(it, clamped, clamped) }
            syncGlUniforms()
        }
    }

    fun toggleFrontBackCamera() {
        if (_uiState.value.isRecording) return
        _uiState.update {
            it.copy(
                isFrontCamera = !it.isFrontCamera,
                activeLens = LensOption.MAIN,
                currentZoom = 1.0f
            )
        }
        rebindIfReady()
    }

    fun cycleFlash() {
        val next = when (_uiState.value.flashState) {
            FlashState.OFF -> FlashState.AUTO
            FlashState.AUTO -> FlashState.ON
            FlashState.ON -> FlashState.OFF
        }
        _uiState.update { it.copy(flashState = next) }
        imageCapture?.flashMode = mapFlashMode(next)
    }

    fun triggerTapToFocus(meteringPoint: MeteringPoint, normalizedX: Float, normalizedY: Float) {
        _uiState.update {
            it.copy(
                focusPointNormalized = normalizedX.coerceIn(0.05f, 0.95f) to normalizedY.coerceIn(0.05f, 0.95f),
                focusTriggerId = System.currentTimeMillis()
            )
        }
        syncGlUniforms()

        val cam = boundCamera ?: return
        val action = FocusMeteringAction.Builder(
            meteringPoint,
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
        )
            .setAutoCancelDuration(3, TimeUnit.SECONDS)
            .build()
        cam.cameraControl.startFocusAndMetering(action)
    }

    // iPhone controls
    fun setIphoneAperture(fStop: Float) {
        _uiState.update { it.copy(iphoneApertureFStop = fStop.coerceIn(1.48f, 4.0f)) }
        syncGlUniforms()
    }

    fun selectIphoneStyle(styleId: String) {
        _uiState.update { it.copy(iphoneStyleId = styleId) }
        syncGlUniforms()
    }

    fun toggleIphoneVideoStabilization() {
        _uiState.update { it.copy(iphoneVideoStabilization = !it.iphoneVideoStabilization) }
        if (_uiState.value.captureMode == CaptureMode.VIDEO) rebindIfReady()
    }

    // Galaxy controls
    fun selectGalaxyFilter(filterId: String) {
        _uiState.update { it.copy(galaxyFilterId = filterId) }
        syncGlUniforms()
    }

    fun toggleFastShutterLock() {
        _uiState.update { it.copy(fastShutterLockEnabled = !it.fastShutterLockEnabled) }
        boundCamera?.let { cam ->
            viewModelScope.launch { Camera2ProControls.applyState(cam, _uiState.value) }
        }
    }

    fun selectFastShutterOption(option: FastShutterOption) {
        _uiState.update { it.copy(fastShutterOption = option, fastShutterLockEnabled = true) }
        boundCamera?.let { cam ->
            viewModelScope.launch { Camera2ProControls.applyState(cam, _uiState.value) }
        }
    }

    fun toggleHorizonLock() {
        _uiState.update { it.copy(horizonLockEnabled = !it.horizonLockEnabled) }
    }

    // Oppo Hasselblad controls
    fun selectOppoFilter(filterId: String) {
        _uiState.update { it.copy(oppoFilterId = filterId) }
        syncGlUniforms()
    }

    fun setOppoIso(iso: Int) {
        _uiState.update { it.copy(oppoIso = iso) }
        boundCamera?.let { cam ->
            viewModelScope.launch { Camera2ProControls.applyState(cam, _uiState.value) }
        }
    }

    fun setOppoShutter(shutter: OppoShutterOption) {
        _uiState.update { it.copy(oppoShutter = shutter) }
        boundCamera?.let { cam ->
            viewModelScope.launch { Camera2ProControls.applyState(cam, _uiState.value) }
        }
    }

    fun setOppoEvBias(steps: Int) {
        val range = _uiState.value.hardwareInfo.exposureCompRange
        _uiState.update { it.copy(oppoEvBiasSteps = steps.coerceIn(range.first, range.last)) }
        boundCamera?.let { cam ->
            viewModelScope.launch { Camera2ProControls.applyExposureCompensation(cam, _uiState.value) }
        }
    }

    // Persisted settings
    fun setWatermarkEnabled(enabled: Boolean) {
        _uiState.update { it.copy(watermarkEnabled = enabled) }
        viewModelScope.launch { settingsRepo.setWatermarkEnabled(enabled) }
    }

    fun setGridMode(gridMode: GridMode) {
        _uiState.update { it.copy(gridMode = gridMode) }
        viewModelScope.launch { settingsRepo.setGridMode(gridMode) }
    }

    fun setShutterSoundEnabled(enabled: Boolean) {
        _uiState.update { it.copy(shutterSoundEnabled = enabled) }
        viewModelScope.launch { settingsRepo.setShutterSoundEnabled(enabled) }
    }

    /**
     * Zero-latency non-blocking shutter handler.
     * - Photo mode: triggers instant shutter flash + plays click asynchronously, captures JPEG bytes
     *   immediately into memory via OnImageCapturedCallback, and offloads LUT filtering, watermarking,
     *   EXIF GPS tagging, and MediaStore saving to the background IO queue so rapid back-to-back shots never block.
     */
    fun onShutterPressed() {
        val state = _uiState.value
        if (state.captureMode == CaptureMode.VIDEO) {
            toggleVideoRecording()
            return
        }

        val capture = imageCapture ?: return

        // Instant visual feedback on every single tap
        _uiState.update { it.copy(shutterFlashId = System.nanoTime()) }
        if (state.shutterSoundEnabled) {
            ioScope.launch { runCatching { shutterSound?.play(MediaActionSound.SHUTTER_CLICK) } }
        }

        val hwMax = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8.0f
        val capturedAtMs = System.currentTimeMillis()
        val seq = captureSequence.incrementAndGet()

        if (state.captureMode == CaptureMode.NIGHT) {
            if (state.isNightCapturing) return
            _uiState.update { it.copy(isNightCapturing = true, nightFusionProgress = 0f, statusBanner = null) }
            viewModelScope.launch {
                try {
                    val frames = captureNightBracketBytes(capture, state)
                    val location = getLastKnownLocationSafe()
                    enqueueSaveJob(
                        PendingPhotoJob.NightFusion(
                            bracketFrames = frames,
                            snapshot = state,
                            hwMaxZoom = hwMax,
                            capturedAtMs = capturedAtMs,
                            sequence = seq,
                            location = location
                        )
                    )
                } catch (e: Throwable) {
                    showTransientBanner("Night capture failed: ${e.localizedMessage ?: "Busy"}")
                } finally {
                    _uiState.update { it.copy(isNightCapturing = false, nightFusionProgress = 0f) }
                }
            }
            return
        }

        // Standard PHOTO mode: fire immediately into memory without waiting for previous saves
        capture.takePicture(
            captureExecutor,
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(image: ImageProxy) {
                    val bytes = try {
                        val buffer = image.planes[0].buffer
                        ByteArray(buffer.remaining()).also { buffer.get(it) }
                    } catch (_: Throwable) {
                        null
                    } finally {
                        image.close()
                    }
                    if (bytes != null) {
                        val location = getLastKnownLocationSafe()
                        enqueueSaveJob(
                            PendingPhotoJob.Single(
                                jpegBytes = bytes,
                                snapshot = state,
                                hwMaxZoom = hwMax,
                                capturedAtMs = capturedAtMs,
                                sequence = seq,
                                location = location
                            )
                        )
                    } else {
                        showTransientBanner("Capture buffer error")
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    showTransientBanner("Capture failed: ${exception.localizedMessage ?: "Busy"}")
                }
            }
        )
    }

    private fun enqueueSaveJob(job: PendingPhotoJob) {
        val count = pendingSavesCounter.incrementAndGet()
        _uiState.update { it.copy(pendingSavesCount = count) }
        saveQueue.trySend(job)
    }

    private suspend fun processAndSavePhotoJob(job: PendingPhotoJob) {
        try {
            val state = job.snapshot
            val hybridScale = if (state.currentZoom > job.hwMaxZoom) state.currentZoom / job.hwMaxZoom else 1.0f

            val processedBitmap = withContext(Dispatchers.Default) {
                val baseBitmap = when (job) {
                    is PendingPhotoJob.Single -> PhotoPostProcessor.decodeAndOrient(
                        jpegBytes = job.jpegBytes,
                        isFrontCamera = state.isFrontCamera
                    )
                    is PendingPhotoJob.NightFusion -> PhotoPostProcessor.fuseNightFrames(
                        frames = job.bracketFrames,
                        isFrontCamera = state.isFrontCamera,
                        preserveDeepShadows = state.brandMode == BrandMode.OPPO
                    )
                }

                PhotoPostProcessor.processBitmap(
                    source = baseBitmap,
                    filter = state.activeFilter,
                    brandMode = state.brandMode,
                    iphoneApertureFStop = state.iphoneApertureFStop,
                    focusPointNormalized = state.focusPointNormalized,
                    hybridZoomScale = hybridScale
                ).also { if (it !== baseBitmap) baseBitmap.recycle() }
            }

            val finalBitmap = if (state.watermarkEnabled) {
                withContext(Dispatchers.Default) {
                    WatermarkRenderer.applyWatermark(
                        processedBitmap,
                        buildWatermarkMeta(state, job.capturedAtMs)
                    ).also { if (it !== processedBitmap) processedBitmap.recycle() }
                }
            } else {
                processedBitmap
            }

            val savedUri = saveBitmapToMediaStore(
                bitmap = finalBitmap,
                state = state,
                capturedAtMs = job.capturedAtMs,
                sequence = job.sequence,
                location = job.location
            )
            finalBitmap.recycle()

            _uiState.update {
                it.copy(
                    lastCapturedUri = savedUri,
                    lastCapturedIsVideo = false
                )
            }
            if (pendingSavesCounter.get() <= 1) {
                showTransientBanner(
                    if (state.watermarkEnabled) "Saved to DCIM/TriCamPro" else "Saved clean photo"
                )
            }
        } catch (e: Throwable) {
            showTransientBanner("Save failed: ${e.localizedMessage ?: "Storage error"}")
        } finally {
            val remaining = pendingSavesCounter.decrementAndGet().coerceAtLeast(0)
            _uiState.update { it.copy(pendingSavesCount = remaining) }
        }
    }

    private fun showTransientBanner(message: String) {
        statusClearJob?.cancel()
        _uiState.update { it.copy(statusBanner = message) }
        statusClearJob = viewModelScope.launch {
            delay(1800)
            _uiState.update { current ->
                if (current.statusBanner == message) current.copy(statusBanner = null) else current
            }
        }
    }

    private suspend fun captureNightBracketBytes(capture: ImageCapture, state: CameraUiState): List<ByteArray> {
        val cam = boundCamera
        val expState = cam?.cameraInfo?.exposureState
        val originalEv = expState?.exposureCompensationIndex ?: 0
        val range = expState?.exposureCompensationRange

        val brackets = if (cam != null && expState?.isExposureCompensationSupported == true && range != null) {
            listOf(
                (-2).coerceIn(range.lower, range.upper),
                0.coerceIn(range.lower, range.upper),
                (if (state.brandMode == BrandMode.OPPO) 1 else 2).coerceIn(range.lower, range.upper)
            )
        } else {
            listOf(0, 0, 0)
        }

        val frames = mutableListOf<ByteArray>()
        try {
            for ((index, evIdx) in brackets.withIndex()) {
                _uiState.update { it.copy(nightFusionProgress = (index + 0.5f) / brackets.size) }
                if (cam != null && expState?.isExposureCompensationSupported == true) {
                    runCatching { cam.cameraControl.setExposureCompensationIndex(evIdx).await() }
                    delay(120)
                }
                frames += captureJpegBytes(capture)
            }
        } finally {
            if (cam != null && expState?.isExposureCompensationSupported == true) {
                runCatching { cam.cameraControl.setExposureCompensationIndex(originalEv).await() }
            }
        }
        return frames
    }

    private suspend fun captureJpegBytes(capture: ImageCapture): ByteArray =
        suspendCancellableCoroutine { cont ->
            capture.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        try {
                            val buffer = image.planes[0].buffer
                            val bytes = ByteArray(buffer.remaining())
                            buffer.get(bytes)
                            cont.resume(bytes)
                        } catch (t: Throwable) {
                            cont.resumeWithException(t)
                        } finally {
                            image.close()
                        }
                    }

                    override fun onError(exception: ImageCaptureException) {
                        cont.resumeWithException(exception)
                    }
                }
            )
        }

    @SuppressLint("MissingPermission")
    private fun getLastKnownLocationSafe(): Location? {
        val hasFine = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasFine && !hasCoarse) return null

        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = buildList {
            if (hasFine) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        return providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }
    }

    @SuppressLint("MissingPermission")
    private fun toggleVideoRecording() {
        val current = activeRecording
        if (current != null) {
            current.stop()
            activeRecording = null
            recordingTimerJob?.cancel()
            _uiState.update { it.copy(isRecording = false, recordingElapsedSec = 0) }
            return
        }

        val vc = videoCapture ?: return
        val name = "TriCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "DCIM/TriCamPro")
        }

        val outputOptions = MediaStoreOutputOptions.Builder(
            appContext.contentResolver,
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        )
            .setContentValues(contentValues)
            .build()

        val hasAudio = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        val pending = vc.output.prepareRecording(appContext, outputOptions).apply {
            if (hasAudio) withAudioEnabled()
        }

        activeRecording = pending.start(ContextCompat.getMainExecutor(appContext)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    _uiState.update { it.copy(isRecording = true, recordingElapsedSec = 0) }
                    recordingTimerJob?.cancel()
                    recordingTimerJob = viewModelScope.launch {
                        while (true) {
                            delay(1000)
                            _uiState.update { it.copy(recordingElapsedSec = it.recordingElapsedSec + 1) }
                        }
                    }
                }
                is VideoRecordEvent.Finalize -> {
                    recordingTimerJob?.cancel()
                    activeRecording = null
                    val uri = if (!event.hasError()) event.outputResults.outputUri else null
                    _uiState.update {
                        it.copy(
                            isRecording = false,
                            recordingElapsedSec = 0,
                            lastCapturedUri = uri ?: it.lastCapturedUri,
                            lastCapturedIsVideo = uri != null || it.lastCapturedIsVideo
                        )
                    }
                    showTransientBanner(
                        if (uri != null) "Video saved to DCIM/TriCamPro" else "Video recording error"
                    )
                }
            }
        }
    }

    private fun buildWatermarkMeta(state: CameraUiState, timestampMs: Long): WatermarkMetadata {
        val apertureLabel = when (state.brandMode) {
            BrandMode.IPHONE -> String.format(Locale.US, "f/%.2f", state.iphoneApertureFStop)
            BrandMode.GALAXY -> "f/1.7"
            BrandMode.OPPO -> if (state.activeLens == LensOption.ULTRAWIDE) "f/2.2" else "f/1.7"
        }
        val shutterLabel = when {
            state.brandMode == BrandMode.GALAXY && state.fastShutterLockEnabled -> state.fastShutterOption.label
            state.brandMode == BrandMode.OPPO && state.oppoShutter != OppoShutterOption.AUTO -> "${state.oppoShutter.label}s"
            state.captureMode == CaptureMode.NIGHT -> "1/15s"
            else -> "1/120s"
        }
        val iso = when {
            state.brandMode == BrandMode.OPPO && state.oppoIso > 0 -> state.oppoIso
            state.captureMode == CaptureMode.NIGHT -> 800
            state.brandMode == BrandMode.GALAXY && state.fastShutterLockEnabled -> 400
            else -> 100
        }
        return WatermarkMetadata(
            brandMode = state.brandMode,
            focalLengthMm = (state.activeLens.focalLengthMm * (if (state.activeLens == LensOption.ULTRAWIDE) 1f else state.currentZoom / state.activeLens.zoomRatio)).toInt(),
            apertureLabel = apertureLabel,
            shutterLabel = shutterLabel,
            isoValue = iso,
            timestampMs = timestampMs
        )
    }

    private fun saveBitmapToMediaStore(
        bitmap: Bitmap,
        state: CameraUiState,
        capturedAtMs: Long,
        sequence: Long,
        location: Location?
    ): Uri {
        val timestamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(capturedAtMs))
        val prefix = when (state.brandMode) {
            BrandMode.IPHONE -> "iP18"
            BrandMode.GALAXY -> "S26U"
            BrandMode.OPPO -> "FX10"
        }
        val fileName = "${prefix}_${timestamp}_${sequence}.jpg"

        val tempFile = File(appContext.cacheDir, "tmp_$fileName")
        FileOutputStream(tempFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
        }

        // Embed EXIF camera model, orientation & optional GPS geotag off the main thread
        runCatching {
            val exif = ExifInterface(tempFile.absolutePath)
            exif.setAttribute(ExifInterface.TAG_MAKE, "TriCamPro")
            exif.setAttribute(ExifInterface.TAG_MODEL, state.brandMode.displayTitle)
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            if (location != null) {
                exif.setGpsInfo(location)
            }
            exif.saveAttributes()
        }

        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "DCIM/TriCamPro")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

        val resolver = appContext.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: error("MediaStore insert failed")

        resolver.openOutputStream(uri)?.use { out ->
            tempFile.inputStream().use { input -> input.copyTo(out) }
        }
        tempFile.delete()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        }
        return uri
    }

    private fun loadLatestCapturedMedia() {
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.DATE_ADDED
        )
        val selection =
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
            "%TriCamPro%"
        )
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_ADDED} DESC"

        runCatching {
            appContext.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                sortOrder
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val id = cursor.getLong(0)
                    val type = cursor.getInt(1)
                    val isVideo = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val baseUri = if (isVideo) {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    }
                    val uri = ContentUris.withAppendedId(baseUri, id)
                    _uiState.update { it.copy(lastCapturedUri = uri, lastCapturedIsVideo = isVideo) }
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        horizonSensor.stop()
        glProcessor.release()
        shutterSound?.release()
        saveQueue.close()
        ioScope.cancel()
        captureExecutor.shutdown()
    }
}
