package com.tricampro.camera.viewmodel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CaptureRequest
import android.location.Location
import android.location.LocationManager
import android.media.AudioManager
import android.media.MediaActionSound
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.MeteringPoint
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.lifecycle.Observer
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FileDescriptorOutputOptions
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
import com.tricampro.camera.camera.DirectUltrawideCamera2Controller
import com.tricampro.camera.camera.GlCameraEffectProcessor
import com.tricampro.camera.camera.HorizonSensorManager
import com.tricampro.camera.camera.LensManager
import com.tricampro.camera.data.SettingsRepository
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.CaptureMode
import com.tricampro.camera.model.FastShutterOption
import com.tricampro.camera.model.FlashState
import com.tricampro.camera.model.GalleryMediaItem
import com.tricampro.camera.model.GridMode
import com.tricampro.camera.model.LensOption
import com.tricampro.camera.model.OppoShutterOption
import com.tricampro.camera.model.SaveFolderPreset
import com.tricampro.camera.processing.PanoramaStitcher
import com.tricampro.camera.processing.PhotoPostProcessor
import com.tricampro.camera.processing.PortraitBokehProcessor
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
import java.io.ByteArrayOutputStream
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

    class Panorama(
        val rawFrames: List<ByteArray>,
        snapshot: CameraUiState,
        hwMaxZoom: Float,
        capturedAtMs: Long,
        sequence: Long,
        location: Location?
    ) : PendingPhotoJob(snapshot, hwMaxZoom, capturedAtMs, sequence, location)

    class PanoramaBitmaps(
        val frames: List<Bitmap>,
        val sweepLeftToRight: Boolean,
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
    private val portraitBokehProcessor = PortraitBokehProcessor()

    // Dedicated fast executor solely for CameraX OnImageCapturedCallback byte extraction
    private val captureExecutor = Executors.newSingleThreadExecutor()

    // Dedicated background IO queue for LUT rendering, watermark compositing, EXIF GPS tagging & storage saving
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val saveQueue = Channel<PendingPhotoJob>(capacity = Channel.UNLIMITED)
    private val pendingSavesCounter = AtomicInteger(0)
    private val captureSequence = AtomicLong(0L)

    private var cameraSound: MediaActionSound? = runCatching {
        MediaActionSound().apply {
            load(MediaActionSound.SHUTTER_CLICK)
            load(MediaActionSound.START_VIDEO_RECORDING)
            load(MediaActionSound.STOP_VIDEO_RECORDING)
        }
    }.getOrNull()

    private var timerToneGenerator: ToneGenerator? = runCatching {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
    }.getOrNull()

    private val _uiState = MutableStateFlow(CameraUiState())
    val uiState: StateFlow<CameraUiState> = _uiState.asStateFlow()

    private val _panoramaStripThumbs = MutableStateFlow<List<Bitmap>>(emptyList())
    val panoramaStripThumbs: StateFlow<List<Bitmap>> = _panoramaStripThumbs.asStateFlow()

    private val directUltrawide = DirectUltrawideCamera2Controller(appContext) { activeId, isFixedFocus, err ->
        viewModelScope.launch {
            if (activeId != null) {
                _uiState.update {
                    it.copy(
                        isUsingDirectCamera2Ultrawide = true,
                        directUltrawideCameraId = activeId,
                        hardwareInfo = it.hardwareInfo.copy(
                            hasPhysicalUltrawide = true,
                            ultrawideCameraId = activeId,
                            ultrawideIsFixedFocus = isFixedFocus,
                            activeCameraIsFixedFocus = isFixedFocus
                        )
                    )
                }
                showTransientBanner("0.5x Ultrawide · Camera2 ID $activeId")
            } else if (err != null) {
                // Firmware blocked secondary rear camera: silently revert to 1.0x and hide 0.5x pill with zero error toast
                _uiState.update {
                    it.copy(
                        isUsingDirectCamera2Ultrawide = false,
                        directUltrawideCameraId = null,
                        activeLens = LensOption.MAIN,
                        currentZoom = 1.0f,
                        hardwareInfo = it.hardwareInfo.copy(
                            hasPhysicalUltrawide = false,
                            ultrawideCameraId = null
                        )
                    )
                }
                rebindIfReady()
            }
        }
    }

    private var cameraProvider: ProcessCameraProvider? = null
    private var boundCamera: Camera? = null
    private var observedZoomCamera: Camera? = null
    private val zoomStateObserver = Observer<ZoomState> { zs ->
        val hwMax = zs.maxZoomRatio
        if (hwMax > 1.0f) {
            _uiState.update { current ->
                if (current.hardwareInfo.maxDigitalZoom != hwMax) {
                    current.copy(
                        hardwareInfo = current.hardwareInfo.copy(maxDigitalZoom = hwMax),
                        currentZoom = current.currentZoom.coerceAtMost(hwMax)
                    )
                } else {
                    current
                }
            }
        }
    }
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var activeVideoPfd: ParcelFileDescriptor? = null
    private var recordingTimerJob: Job? = null
    private var statusClearJob: Job? = null
    private var panoramaJob: Job? = null
    private val panoramaBitmaps = mutableListOf<Bitmap>()
    private val panoramaFrameLock = Any()
    @Volatile
    private var panoramaGrabNextFrame = false
    @Volatile
    private var panoramaSweepDirectionRight = true
    @Volatile
    private var panoramaCaptureInFlight = false
    private val panoramaAnalysisExecutor = Executors.newSingleThreadExecutor()
    private var burstJob: Job? = null
    @Volatile
    private var burstStopRequested = false
    private var lastSurfaceProvider: Preview.SurfaceProvider? = null
    private var lastLifecycleOwner: LifecycleOwner? = null
    private var directTextureViewRef: TextureView? = null
    private var pendingProbeIds: List<String> = DirectUltrawideCamera2Controller.PROBE_CAMERA_IDS
    private var pendingRearSummary: String = ""
    private val bindGeneration = AtomicLong(0L)
    private var initializedGallery = false

    init {
        // Sequential background consumer keeps memory usage safe on Galaxy A30 (3GB RAM) during rapid bursts
        ioScope.launch {
            for (job in saveQueue) {
                processAndSavePhotoJob(job)
            }
        }

        viewModelScope.launch {
            settingsRepo.settingsFlow.collect { prefs ->
                val prev = _uiState.value
                val folderChanged = !initializedGallery ||
                    prev.saveFolderPath != prefs.saveFolderPath ||
                    prev.customTreeUri != prefs.customTreeUri
                initializedGallery = true

                _uiState.update {
                    it.copy(
                        watermarkEnabled = prefs.watermarkEnabled,
                        customWatermarkText = prefs.customWatermarkText,
                        brandMode = prefs.brandMode,
                        gridMode = prefs.gridMode,
                        shutterSoundEnabled = prefs.shutterSoundEnabled,
                        saveFolderPath = prefs.saveFolderPath,
                        customTreeUri = prefs.customTreeUri,
                        customFolderLabel = prefs.customFolderLabel
                    )
                }
                syncGlUniforms()
                if (folderChanged) {
                    refreshGallery()
                }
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
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun bindCamera(lifecycleOwner: LifecycleOwner, surfaceProvider: Preview.SurfaceProvider) {
        lastLifecycleOwner = lifecycleOwner
        lastSurfaceProvider = surfaceProvider

        val myBindGen = bindGeneration.incrementAndGet()

        viewModelScope.launch {
            val provider = cameraProvider ?: ProcessCameraProvider.getInstance(appContext).await().also {
                cameraProvider = it
            }
            if (myBindGen != bindGeneration.get()) return@launch

            val state = _uiState.value

            // Handle 0.5x Ultrawide: try CameraX first, else unbind CameraX and wait briefly before opening direct Camera2
            if (!state.isFrontCamera && state.activeLens == LensOption.ULTRAWIDE && state.captureMode != CaptureMode.VIDEO) {
                val cameraXWide = lensManager.findCameraXExposedUltrawide(provider)
                if (cameraXWide == null) {
                    val (probeIds, rearSummary) = lensManager.getUltrawideProbeOrder(provider)
                    pendingProbeIds = probeIds
                    pendingRearSummary = rearSummary

                    provider.unbindAll()
                    boundCamera = null
                    imageCapture = null
                    videoCapture = null

                    // Brief release window so Exynos 7904 HAL finishes closing CameraX device (avoids CAMERA_IN_USE)
                    delay(220L)
                    if (myBindGen != bindGeneration.get()) return@launch

                    directUltrawide.updateFilterColorMatrix(state.activeFilter.colorMatrix)
                    directUltrawide.updateFlashState(state.flashState)
                    _uiState.update {
                        it.copy(
                            isUsingDirectCamera2Ultrawide = true,
                            directUltrawideCameraId = probeIds.firstOrNull(),
                            hardwareInfo = it.hardwareInfo.copy(rearCameraSummary = rearSummary)
                        )
                    }
                    directTextureViewRef?.let { tv ->
                        directUltrawide.start(
                            textureView = tv,
                            probeCameraIds = probeIds,
                            rearSummary = rearSummary
                        )
                    }
                    return@launch
                }
            }

            // Switching to 1.0x/tele/front or CameraX-exposed ultrawide: fully close direct Camera2 before rebinding CameraX
            if (directUltrawide.isRunning() || state.isUsingDirectCamera2Ultrawide) {
                withContext(Dispatchers.IO) {
                    directUltrawide.stopAndAwaitClose(timeoutMs = 350L)
                }
                delay(80L)
                if (myBindGen != bindGeneration.get()) return@launch
                _uiState.update {
                    it.copy(
                        isUsingDirectCamera2Ultrawide = false,
                        directUltrawideCameraId = null
                    )
                }
            }

            val resolved = lensManager.resolveLens(
                provider = provider,
                targetLens = state.activeLens,
                isFrontCamera = state.isFrontCamera
            )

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
                imageAnalysis = null
                useCaseGroupBuilder.addUseCase(vCapture)
            } else if (state.captureMode == CaptureMode.PANORAMA) {
                // True continuous gyro-sweep panorama: NO ImageCapture.takePicture()!
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(resolutionSelector)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                analysis.setAnalyzer(panoramaAnalysisExecutor) { imageProxy ->
                    handlePanoramaAnalysisFrame(imageProxy)
                }
                imageAnalysis = analysis
                imageCapture = null
                videoCapture = null
                useCaseGroupBuilder.addUseCase(analysis)
            } else {
                val imgCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(92)
                    .setResolutionSelector(resolutionSelector)
                    .setFlashMode(mapFlashMode(state.flashState))
                    .build()
                imageCapture = imgCapture
                imageAnalysis = null
                videoCapture = null
                useCaseGroupBuilder.addUseCase(imgCapture)
            }

            // Attach Preview-only OpenGL ES 2.0 processor (zero fake warp; LUTs, Portrait-only bokeh, non-iPhone vignette)
            val glEffect = glProcessor.createCameraEffect()
            val groupWithEffect = UseCaseGroup.Builder().apply {
                addUseCase(preview)
                imageCapture?.let { addUseCase(it) }
                imageAnalysis?.let { addUseCase(it) }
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
                    // If CameraX ultrawide bind failed, fall back directly to Camera2 ordered probe IDs
                    if (state.activeLens == LensOption.ULTRAWIDE && !state.isFrontCamera && state.captureMode != CaptureMode.VIDEO) {
                        val (probeIds, rearSummary) = lensManager.getUltrawideProbeOrder(provider)
                        pendingProbeIds = probeIds
                        pendingRearSummary = rearSummary

                        provider.unbindAll()
                        boundCamera = null
                        imageCapture = null
                        videoCapture = null
                        delay(220L)
                        if (myBindGen != bindGeneration.get()) return@launch

                        directUltrawide.updateFilterColorMatrix(state.activeFilter.colorMatrix)
                        directUltrawide.updateFlashState(state.flashState)
                        _uiState.update {
                            it.copy(
                                isUsingDirectCamera2Ultrawide = true,
                                directUltrawideCameraId = probeIds.firstOrNull(),
                                hardwareInfo = it.hardwareInfo.copy(rearCameraSummary = rearSummary)
                            )
                        }
                        directTextureViewRef?.let { tv ->
                            directUltrawide.start(
                                textureView = tv,
                                probeCameraIds = probeIds,
                                rearSummary = rearSummary
                            )
                        }
                        return@launch
                    } else {
                        return@launch
                    }
                }
            }

            if (myBindGen != bindGeneration.get()) return@launch
            detachZoomStateObserver()
            boundCamera = camera
            val hwCaps = lensManager.inspectCapabilities(provider, camera.cameraInfo)
            _uiState.update { it.copy(hardwareInfo = hwCaps) }

            observedZoomCamera = camera
            camera.cameraInfo.zoomState.observeForever(zoomStateObserver)

            applyZoomToCamera(camera, resolved.initialZoomRatio, _uiState.value.currentZoom)
            Camera2ProControls.applyState(camera, _uiState.value)
            syncGlUniforms()
        }
    }

    private fun detachZoomStateObserver() {
        runCatching {
            observedZoomCamera?.cameraInfo?.zoomState?.removeObserver(zoomStateObserver)
        }
        observedZoomCamera = null
    }

    private fun rebindIfReady() {
        val owner = lastLifecycleOwner ?: return
        val provider = lastSurfaceProvider ?: return
        bindCamera(owner, provider)
    }

    fun attachUltrawideTextureView(textureView: TextureView) {
        directTextureViewRef = textureView
        val s = _uiState.value
        if (s.isUsingDirectCamera2Ultrawide && !s.isFrontCamera && s.activeLens == LensOption.ULTRAWIDE) {
            directUltrawide.updateFilterColorMatrix(s.activeFilter.colorMatrix)
            directUltrawide.updateFlashState(s.flashState)
            directUltrawide.start(
                textureView = textureView,
                probeCameraIds = pendingProbeIds,
                rearSummary = pendingRearSummary.ifBlank { s.hardwareInfo.rearCameraSummary }
            )
        }
    }

    fun detachUltrawideTextureView() {
        directTextureViewRef = null
        directUltrawide.stop()
    }

    fun pauseDirectCameraIfActive() {
        if (directUltrawide.isRunning()) {
            directUltrawide.stop()
        }
    }

    fun resumeDirectCameraIfActive() {
        val s = _uiState.value
        val tv = directTextureViewRef
        if (s.isUsingDirectCamera2Ultrawide && !s.isFrontCamera && s.activeLens == LensOption.ULTRAWIDE && tv != null && !directUltrawide.isRunning()) {
            directUltrawide.updateFilterColorMatrix(s.activeFilter.colorMatrix)
            directUltrawide.updateFlashState(s.flashState)
            directUltrawide.start(
                textureView = tv,
                probeCameraIds = pendingProbeIds,
                rearSummary = pendingRearSummary.ifBlank { s.hardwareInfo.rearCameraSummary }
            )
        }
    }

    private fun mapFlashMode(flash: FlashState): Int = when (flash) {
        FlashState.OFF -> ImageCapture.FLASH_MODE_OFF
        FlashState.AUTO -> ImageCapture.FLASH_MODE_AUTO
        FlashState.ON -> ImageCapture.FLASH_MODE_ON
    }

    private fun getEffectiveMaxZoom(): Float {
        val liveMax = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio
        if (liveMax != null && liveMax > 1.0f) return liveMax
        val capMax = _uiState.value.hardwareInfo.maxDigitalZoom
        return if (capMax > 1.0f) capMax else 8.0f
    }

    private fun applyZoomToCamera(camera: Camera, initialRatio: Float, requestedZoom: Float) {
        val zoomState = camera.cameraInfo.zoomState.value
        val minZ = zoomState?.minZoomRatio ?: 1.0f
        val maxZ = zoomState?.maxZoomRatio?.takeIf { it > 1.0f } ?: getEffectiveMaxZoom()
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
        // Real subject-aware ML Kit Gaussian bokeh runs on capture in Portrait Mode;
        // never apply a fake radial edge/border blur vignette to the live viewfinder.
        val blur = 0f

        // Never apply dark vignette border in iPhone 18 Pro Max mode
        val vignette = if (s.brandMode == BrandMode.IPHONE) 0f else filter.vignetteStrength

        val hwMax = getEffectiveMaxZoom()
        val hybridScale = if (s.currentZoom > hwMax) (s.currentZoom / hwMax) else 1.0f

        glProcessor.updateRenderParams(
            rowMajor4x5 = filter.colorMatrix,
            vignette = vignette,
            shadowToe = if (s.brandMode == BrandMode.OPPO && s.captureMode == CaptureMode.NIGHT) {
                (filter.shadowPreserve + 0.14f).coerceAtMost(0.55f)
            } else filter.shadowPreserve,
            dofBlur = blur,
            focusNormalized = s.focusPointNormalized ?: (0.5f to 0.5f),
            digitalZoomCrop = hybridScale
        )
        if (s.isUsingDirectCamera2Ultrawide) {
            directUltrawide.updateFilterColorMatrix(filter.colorMatrix)
        }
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
        stopBurstCapture()
        if (_uiState.value.isPanoramaCapturing) {
            val hasFrames = synchronized(panoramaFrameLock) { panoramaBitmaps.size >= 2 }
            stopPanoramaCapture(shouldSave = hasFrames)
        }
        val prevMode = _uiState.value.captureMode
        if ((mode == CaptureMode.VIDEO || mode == CaptureMode.PANORAMA) && _uiState.value.isUsingDirectCamera2Ultrawide) {
            _uiState.update {
                it.copy(
                    captureMode = mode,
                    activeLens = LensOption.MAIN,
                    currentZoom = 1.0f,
                    statusBanner = if (mode == CaptureMode.VIDEO) "Video uses main 1.0x lens" else "Panorama uses main 1.0x lens"
                )
            }
            rebindIfReady()
            return
        }
        _uiState.update { it.copy(captureMode = mode) }
        val needsRebind = (prevMode == CaptureMode.VIDEO) != (mode == CaptureMode.VIDEO) ||
            (prevMode == CaptureMode.PANORAMA) != (mode == CaptureMode.PANORAMA)
        if (needsRebind) {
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
        if (lens == LensOption.ULTRAWIDE && !_uiState.value.hardwareInfo.hasPhysicalUltrawide) return
        stopBurstCapture()
        if (_uiState.value.isPanoramaCapturing) {
            stopPanoramaCapture(shouldSave = false)
        }

        val prevLens = _uiState.value.activeLens
        val wasDirect = _uiState.value.isUsingDirectCamera2Ultrawide
        _uiState.update {
            it.copy(
                activeLens = lens,
                currentZoom = lens.zoomRatio,
                isFrontCamera = false
            )
        }

        val switchingPhysicalWide = (prevLens == LensOption.ULTRAWIDE) != (lens == LensOption.ULTRAWIDE)
        if (switchingPhysicalWide || (wasDirect && lens != LensOption.ULTRAWIDE)) {
            // bindCamera() will await directUltrawide.stopAndAwaitClose() before rebinding CameraX
            rebindIfReady()
        } else if (!wasDirect) {
            boundCamera?.let { applyZoomToCamera(it, lens.zoomRatio, lens.zoomRatio) }
            syncGlUniforms()
        }
    }

    fun selectZoomStop(targetZoom: Float) {
        if (_uiState.value.isRecording) return
        val hasWide = _uiState.value.hardwareInfo.hasPhysicalUltrawide
        if (targetZoom < 0.75f && !hasWide) return
        stopBurstCapture()
        if (_uiState.value.isPanoramaCapturing) {
            stopPanoramaCapture(shouldSave = false)
        }

        val maxZ = getEffectiveMaxZoom()
        val clamped = if (targetZoom < 0.75f) 0.5f else targetZoom.coerceIn(1.0f, maxZ)
        val matchedLens = matchLensForZoom(clamped, hasWide)
        val prevLens = _uiState.value.activeLens
        val wasDirect = _uiState.value.isUsingDirectCamera2Ultrawide

        _uiState.update {
            it.copy(
                activeLens = matchedLens,
                currentZoom = clamped,
                isFrontCamera = false
            )
        }

        val switchingPhysicalWide = (prevLens == LensOption.ULTRAWIDE) != (matchedLens == LensOption.ULTRAWIDE)
        if (switchingPhysicalWide || (wasDirect && matchedLens != LensOption.ULTRAWIDE)) {
            rebindIfReady()
        } else if (!wasDirect) {
            boundCamera?.let { applyZoomToCamera(it, clamped, clamped) }
            syncGlUniforms()
        }
    }

    fun setZoomRatio(newZoom: Float) {
        val hasWide = _uiState.value.hardwareInfo.hasPhysicalUltrawide
        val minAllowed = if (hasWide) 0.5f else 1.0f
        val maxAllowed = getEffectiveMaxZoom()
        val clamped = newZoom.coerceIn(minAllowed, maxAllowed)
        val matchedLens = matchLensForZoom(clamped, hasWide)
        val prevWasWide = _uiState.value.activeLens == LensOption.ULTRAWIDE
        val nowIsWide = matchedLens == LensOption.ULTRAWIDE

        _uiState.update { it.copy(currentZoom = clamped, activeLens = matchedLens) }
        if (prevWasWide != nowIsWide) {
            rebindIfReady()
        } else if (!_uiState.value.isUsingDirectCamera2Ultrawide) {
            boundCamera?.let { applyZoomToCamera(it, clamped, clamped) }
            syncGlUniforms()
        }
    }

    fun setPinchZoom(newZoom: Float) {
        setZoomRatio(newZoom)
    }

    private fun matchLensForZoom(zoom: Float, hasWide: Boolean): LensOption = when {
        zoom < 0.75f && hasWide -> LensOption.ULTRAWIDE
        zoom < 1.5f -> LensOption.MAIN
        zoom < 3.5f -> LensOption.TELE_2X
        zoom < 6.5f -> LensOption.TELE_5X
        else -> LensOption.TELE_8X
    }

    fun toggleFrontBackCamera() {
        if (_uiState.value.isRecording) return
        stopBurstCapture()
        if (_uiState.value.isPanoramaCapturing) {
            stopPanoramaCapture(shouldSave = false)
        }
        _uiState.update {
            it.copy(
                isFrontCamera = !it.isFrontCamera,
                activeLens = LensOption.MAIN,
                currentZoom = 1.0f
            )
        }
        // bindCamera() will await directUltrawide.stopAndAwaitClose() before rebinding CameraX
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
        directUltrawide.updateFlashState(next)
    }

    fun triggerTapToFocus(meteringPoint: MeteringPoint?, normalizedX: Float, normalizedY: Float) {
        val s = _uiState.value
        val onFixedFocusUltrawide = s.isUsingDirectCamera2Ultrawide ||
            (!s.isFrontCamera &&
                s.activeLens == LensOption.ULTRAWIDE &&
                s.hardwareInfo.ultrawideIsFixedFocus)
        val isFixedFocusSensor = onFixedFocusUltrawide || s.hardwareInfo.activeCameraIsFixedFocus

        if (isFixedFocusSensor || meteringPoint == null) {
            // Skip CameraX AF/AE focus-metering on fixed-focus 5MP ultrawide sensors (Galaxy A30)
            if (s.captureMode == CaptureMode.PORTRAIT) {
                _uiState.update {
                    it.copy(
                        focusPointNormalized = normalizedX.coerceIn(0.05f, 0.95f) to normalizedY.coerceIn(0.05f, 0.95f)
                    )
                }
                syncGlUniforms()
            } else {
                showTransientBanner("Fixed-focus ultrawide lens")
            }
            return
        }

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
        runCatching { cam.cameraControl.startFocusAndMetering(action) }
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

    fun setCustomWatermarkText(text: String) {
        val cleaned = text.take(48)
        _uiState.update { it.copy(customWatermarkText = cleaned) }
        viewModelScope.launch { settingsRepo.setCustomWatermarkText(cleaned) }
    }

    fun setGridMode(gridMode: GridMode) {
        _uiState.update { it.copy(gridMode = gridMode) }
        viewModelScope.launch { settingsRepo.setGridMode(gridMode) }
    }

    fun setShutterSoundEnabled(enabled: Boolean) {
        _uiState.update { it.copy(shutterSoundEnabled = enabled) }
        viewModelScope.launch { settingsRepo.setShutterSoundEnabled(enabled) }
    }

    fun selectPresetSaveFolder(preset: SaveFolderPreset) {
        _uiState.update {
            it.copy(
                saveFolderPath = preset.relativePath,
                customTreeUri = null,
                customFolderLabel = null
            )
        }
        viewModelScope.launch { settingsRepo.setPresetSaveFolder(preset.relativePath) }
        refreshGallery()
        showTransientBanner("Saving to ${preset.label}")
    }

    fun selectCustomSaveFolder(treeUriString: String, displayLabel: String) {
        _uiState.update {
            it.copy(
                customTreeUri = treeUriString,
                customFolderLabel = displayLabel
            )
        }
        viewModelScope.launch { settingsRepo.setCustomSaveFolder(treeUriString, displayLabel) }
        refreshGallery()
        showTransientBanner("Saving to $displayLabel")
    }

    /**
     * Zero-latency non-blocking shutter handler.
     */
    fun onShutterPressed() {
        val state = _uiState.value
        if (state.captureMode == CaptureMode.VIDEO) {
            toggleVideoRecording()
            return
        }
        if (state.captureMode == CaptureMode.PANORAMA) {
            togglePanoramaCapture()
            return
        }
        if (state.captureMode == CaptureMode.BURST) {
            if (state.isBurstCapturing) stopBurstCapture() else startBurstCapture(isHoldMode = false)
            return
        }

        // Direct Camera2 ultrawide capture (ImageReader, fixed-focus, feeds exact same save pipeline!)
        if (state.isUsingDirectCamera2Ultrawide) {
            _uiState.update { it.copy(shutterFlashId = System.nanoTime()) }
            playActionSound(MediaActionSound.SHUTTER_CLICK)
            val capturedAtMs = System.currentTimeMillis()
            val seq = captureSequence.incrementAndGet()

            if (state.captureMode == CaptureMode.NIGHT) {
                if (state.isNightCapturing) return
                _uiState.update { it.copy(isNightCapturing = true, nightFusionProgress = 0f, statusBanner = null) }
                viewModelScope.launch {
                    try {
                        val evs = listOf(-2, 0, if (state.brandMode == BrandMode.OPPO) 1 else 2)
                        val frames = mutableListOf<ByteArray>()
                        for ((idx, ev) in evs.withIndex()) {
                            _uiState.update { it.copy(nightFusionProgress = (idx + 0.5f) / evs.size) }
                            frames += captureDirectUltrawideBytes(ev)
                        }
                        val location = getLastKnownLocationSafe()
                        enqueueSaveJob(
                            PendingPhotoJob.NightFusion(
                                bracketFrames = frames,
                                snapshot = state,
                                hwMaxZoom = 1.0f,
                                capturedAtMs = capturedAtMs,
                                sequence = seq,
                                location = location
                            )
                        )
                    } catch (e: Throwable) {
                        showTransientBanner("Ultrawide night capture failed: ${e.localizedMessage ?: "Busy"}")
                    } finally {
                        _uiState.update { it.copy(isNightCapturing = false, nightFusionProgress = 0f) }
                    }
                }
                return
            }

            directUltrawide.captureJpeg(exposureCompensationSteps = 0) { result ->
                result.onSuccess { bytes ->
                    val location = getLastKnownLocationSafe()
                    enqueueSaveJob(
                        PendingPhotoJob.Single(
                            jpegBytes = bytes,
                            snapshot = state,
                            hwMaxZoom = 1.0f,
                            capturedAtMs = capturedAtMs,
                            sequence = seq,
                            location = location
                        )
                    )
                }.onFailure { err ->
                    viewModelScope.launch {
                        showTransientBanner("Ultrawide capture failed: ${err.localizedMessage ?: "Busy"}")
                    }
                }
            }
            return
        }

        val capture = imageCapture ?: return

        _uiState.update { it.copy(shutterFlashId = System.nanoTime()) }
        playActionSound(MediaActionSound.SHUTTER_CLICK)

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

    private fun playActionSound(soundType: Int) {
        if (!_uiState.value.shutterSoundEnabled) return
        ioScope.launch {
            runCatching { cameraSound?.play(soundType) }
        }
    }

    /**
     * Plays crisp native self-timer countdown tick when Camera Sound is ON; 100% silent when OFF.
     */
    fun playTimerBeep(isFinal: Boolean = false) {
        if (!_uiState.value.shutterSoundEnabled) return
        ioScope.launch {
            runCatching {
                val tone = if (isFinal) ToneGenerator.TONE_PROP_BEEP2 else ToneGenerator.TONE_PROP_BEEP
                val durationMs = if (isFinal) 180 else 80
                timerToneGenerator?.startTone(tone, durationMs)
            }
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun setPanoramaAeAwbLock(locked: Boolean) {
        val cam = boundCamera ?: return
        runCatching {
            val opts = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, locked)
                .setCaptureRequestOption(CaptureRequest.CONTROL_AWB_LOCK, locked)
                .build()
            Camera2CameraControl.from(cam.cameraControl).addCaptureRequestOptions(opts)
        }
    }

    /**
     * Continuous ImageAnalysis frame consumer for smooth zero-click Panorama sweeping.
     * Grabs a crisp Bitmap ONLY when the yaw tracker flags an 8° rotation step.
     */
    private fun handlePanoramaAnalysisFrame(imageProxy: ImageProxy) {
        try {
            if (!panoramaCaptureInFlight || !panoramaGrabNextFrame) return
            panoramaGrabNextFrame = false

            val bmp = yuvImageProxyToBitmap(
                imageProxy = imageProxy,
                isFrontCamera = _uiState.value.isFrontCamera,
                maxHeight = 760
            ) ?: return

            val sliceThumb = createPanoramaStripSlice(bmp, targetHeight = 96)
            val newCount = synchronized(panoramaFrameLock) {
                panoramaBitmaps.add(bmp)
                panoramaBitmaps.size
            }

            if (sliceThumb != null) {
                _panoramaStripThumbs.update { current -> current + sliceThumb }
            }
            _uiState.update { it.copy(panoramaFrameCount = newCount) }
        } catch (_: Throwable) {
            // Keep preview running smoothly on any transient frame conversion hiccup
        } finally {
            imageProxy.close()
        }
    }

    private fun togglePanoramaCapture() {
        if (_uiState.value.isPanoramaCapturing) {
            val hasFrames = synchronized(panoramaFrameLock) { panoramaBitmaps.size >= 2 }
            stopPanoramaCapture(shouldSave = hasFrames)
        } else {
            startPanoramaCapture()
        }
    }

    private fun startPanoramaCapture() {
        val state = _uiState.value
        if (state.isPanoramaCapturing) return
        if (imageAnalysis == null) {
            showTransientBanner("Preparing panorama stream...")
            rebindIfReady()
            return
        }

        clearPanoramaBuffers()
        val snapshotState = state
        val hwMax = getEffectiveMaxZoom()
        val maxYawDegrees = 240f
        val stepYawDegrees = 8f
        val maxFrames = 31

        panoramaSweepDirectionRight = true
        panoramaCaptureInFlight = true
        panoramaGrabNextFrame = true // Grab starting 0° anchor frame immediately without shutter click!
        setPanoramaAeAwbLock(true)
        horizonSensor.startPanoramaTracking()
        val hasSensor = horizonSensor.hasPanoramaSensor

        _uiState.update {
            it.copy(
                isPanoramaCapturing = true,
                panoramaProgress = 0.02f,
                panoramaFrameCount = 0,
                panoramaYawDegrees = 0f,
                panoramaMaxDegrees = maxYawDegrees,
                panoramaWarning = null,
                panoramaDirectionRight = true,
                statusBanner = null
            )
        }

        panoramaJob?.cancel()
        panoramaJob = viewModelScope.launch {
            var nextTargetYaw = stepYawDegrees
            var elapsedNoSensorMs = 0L

            try {
                while (_uiState.value.isPanoramaCapturing) {
                    delay(45L)
                    val yawNow = horizonSensor.panDegrees.value
                    val dirRight = horizonSensor.panoramaDirectionRight.value
                    val warning = horizonSensor.panoramaWarning.value
                    panoramaSweepDirectionRight = dirRight

                    val currentCount = synchronized(panoramaFrameLock) { panoramaBitmaps.size }
                    val effectiveYaw = if (hasSensor) {
                        yawNow.coerceIn(0f, maxYawDegrees)
                    } else {
                        ((currentCount * stepYawDegrees)).coerceIn(0f, maxYawDegrees)
                    }

                    _uiState.update {
                        it.copy(
                            panoramaYawDegrees = effectiveYaw,
                            panoramaProgress = (effectiveYaw / maxYawDegrees).coerceIn(0f, 1f),
                            panoramaWarning = warning,
                            panoramaDirectionRight = dirRight
                        )
                    }

                    val triggerBySensor = hasSensor && yawNow >= nextTargetYaw && currentCount < maxFrames
                    val triggerByFallback = !hasSensor && run {
                        elapsedNoSensorMs += 45L
                        elapsedNoSensorMs >= 260L && currentCount < maxFrames
                    }

                    if (triggerBySensor) {
                        panoramaGrabNextFrame = true
                        nextTargetYaw += stepYawDegrees
                    } else if (triggerByFallback) {
                        elapsedNoSensorMs = 0L
                        panoramaGrabNextFrame = true
                    }

                    if (effectiveYaw >= maxYawDegrees - 0.5f || currentCount >= maxFrames) {
                        delay(110L)
                        break
                    }
                }

                finishPanoramaAndEnqueue(snapshotState, hwMax, shouldSave = true)
            } catch (e: Throwable) {
                clearPanoramaBuffers()
                showTransientBanner("Panorama stopped: ${e.localizedMessage ?: "Retry"}")
                resetPanoramaState()
            }
        }
    }

    private fun stopPanoramaCapture(shouldSave: Boolean) {
        if (!_uiState.value.isPanoramaCapturing && !panoramaCaptureInFlight) return
        val snapshotState = _uiState.value
        val hwMax = getEffectiveMaxZoom()
        panoramaJob?.cancel()
        panoramaJob = null
        finishPanoramaAndEnqueue(snapshotState, hwMax, shouldSave = shouldSave)
    }

    private fun finishPanoramaAndEnqueue(
        snapshotState: CameraUiState,
        hwMax: Float,
        shouldSave: Boolean
    ) {
        panoramaCaptureInFlight = false
        panoramaGrabNextFrame = false
        setPanoramaAeAwbLock(false)
        horizonSensor.stopPanoramaTracking()

        val collected = synchronized(panoramaFrameLock) {
            val copy = panoramaBitmaps.toList()
            panoramaBitmaps.clear()
            copy
        }
        val sweepRight = panoramaSweepDirectionRight
        clearStripThumbs()
        resetPanoramaState()

        if (!shouldSave || collected.isEmpty()) {
            collected.forEach { if (!it.isRecycled) it.recycle() }
            return
        }

        val location = getLastKnownLocationSafe()
        enqueueSaveJob(
            PendingPhotoJob.PanoramaBitmaps(
                frames = collected,
                sweepLeftToRight = sweepRight,
                snapshot = snapshotState,
                hwMaxZoom = hwMax,
                capturedAtMs = System.currentTimeMillis(),
                sequence = captureSequence.incrementAndGet(),
                location = location
            )
        )
        showTransientBanner("Stitching ${collected.size}-frame panorama...")
    }

    private fun resetPanoramaState() {
        _uiState.update {
            it.copy(
                isPanoramaCapturing = false,
                panoramaProgress = 0f,
                panoramaFrameCount = 0,
                panoramaYawDegrees = 0f,
                panoramaWarning = null
            )
        }
    }

    private fun clearPanoramaBuffers() {
        synchronized(panoramaFrameLock) {
            panoramaBitmaps.forEach { if (!it.isRecycled) it.recycle() }
            panoramaBitmaps.clear()
        }
        clearStripThumbs()
    }

    private fun clearStripThumbs() {
        // Release references without synchronous recycle so Compose cannot draw a recycled bitmap mid-frame
        _panoramaStripThumbs.value = emptyList()
    }

    private fun yuvImageProxyToBitmap(
        imageProxy: ImageProxy,
        isFrontCamera: Boolean,
        maxHeight: Int
    ): Bitmap? {
        return runCatching {
            val width = imageProxy.width
            val height = imageProxy.height
            val nv21 = yuv420888ToNv21(imageProxy)
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            val out = ByteArrayOutputStream()
            yuvImage.compressToJpeg(Rect(0, 0, width, height), 88, out)
            val jpegBytes = out.toByteArray()
            val raw = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size) ?: return null

            val rotationDeg = imageProxy.imageInfo.rotationDegrees.toFloat()
            val matrix = Matrix()
            if (rotationDeg != 0f) {
                matrix.postRotate(rotationDeg)
            }
            if (isFrontCamera) {
                matrix.postScale(-1f, 1f, raw.width / 2f, raw.height / 2f)
            }
            val rotated = if (matrix.isIdentity) {
                raw
            } else {
                Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
                    if (it !== raw) raw.recycle()
                }
            }

            if (rotated.height <= maxHeight) {
                rotated
            } else {
                val scale = maxHeight.toFloat() / rotated.height.toFloat()
                val targetW = (rotated.width * scale).toInt().coerceAtLeast(64)
                Bitmap.createScaledBitmap(rotated, targetW, maxHeight, true).also {
                    if (it !== rotated) rotated.recycle()
                }
            }
        }.getOrNull()
    }

    private fun yuv420888ToNv21(image: ImageProxy): ByteArray {
        require(image.planes.size >= 3) { "Expected 3 YUV planes" }
        val width = image.width
        val height = image.height
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val yBuffer = yPlane.buffer.apply { rewind() }
        val uBuffer = uPlane.buffer.apply { rewind() }
        val vBuffer = vPlane.buffer.apply { rewind() }

        val nv21 = ByteArray(width * height + 2 * (width / 2) * (height / 2))
        var pos = 0

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        val yLimit = yBuffer.limit()
        for (row in 0 until height) {
            val rowStart = row * yRowStride
            if (yPixelStride == 1 && rowStart + width <= yLimit) {
                yBuffer.position(rowStart)
                yBuffer.get(nv21, pos, width)
                pos += width
            } else {
                for (col in 0 until width) {
                    val idx = rowStart + col * yPixelStride
                    nv21[pos++] = if (idx < yLimit) yBuffer.get(idx) else 0
                }
            }
        }

        val chromaH = height / 2
        val chromaW = width / 2
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride
        val uLimit = uBuffer.limit()
        val vLimit = vBuffer.limit()

        for (row in 0 until chromaH) {
            val uRowStart = row * uRowStride
            val vRowStart = row * vRowStride
            for (col in 0 until chromaW) {
                val vIdx = vRowStart + col * vPixelStride
                val uIdx = uRowStart + col * uPixelStride
                nv21[pos++] = if (vIdx < vLimit) vBuffer.get(vIdx) else 128.toByte()
                nv21[pos++] = if (uIdx < uLimit) uBuffer.get(uIdx) else 128.toByte()
            }
        }
        return nv21
    }

    private fun createPanoramaStripSlice(frame: Bitmap, targetHeight: Int): Bitmap? {
        return runCatching {
            val sliceW = (frame.width * 0.24f).toInt().coerceAtLeast(16)
            val startX = ((frame.width - sliceW) / 2).coerceAtLeast(0)
            val cropped = Bitmap.createBitmap(frame, startX, 0, sliceW, frame.height)
            val aspect = cropped.width.toFloat() / cropped.height.toFloat()
            val outW = (targetHeight * aspect).toInt().coerceAtLeast(12)
            Bitmap.createScaledBitmap(cropped, outW, targetHeight, true).also {
                if (it !== cropped) cropped.recycle()
            }
        }.getOrNull()
    }

    @Suppress("UNUSED_PARAMETER")
    fun startBurstCapture(isHoldMode: Boolean) {
        val state = _uiState.value
        if (state.isBurstCapturing || state.captureMode != CaptureMode.BURST) return
        if (!state.isUsingDirectCamera2Ultrawide && imageCapture == null) return

        burstStopRequested = false
        val maxShots = state.burstMaxShots
        val hwMax = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8.0f

        _uiState.update {
            it.copy(
                isBurstCapturing = true,
                burstShotCount = 0,
                statusBanner = null
            )
        }

        burstJob?.cancel()
        burstJob = viewModelScope.launch {
            var count = 0
            try {
                while (!burstStopRequested && count < maxShots) {
                    val shotState = _uiState.value
                    val bytes = captureSingleRawBytes(shotState) ?: break
                    count++
                    _uiState.update {
                        it.copy(
                            burstShotCount = count,
                            shutterFlashId = System.nanoTime()
                        )
                    }
                    playActionSound(MediaActionSound.SHUTTER_CLICK)
                    val location = getLastKnownLocationSafe()
                    enqueueSaveJob(
                        PendingPhotoJob.Single(
                            jpegBytes = bytes,
                            snapshot = shotState,
                            hwMaxZoom = hwMax,
                            capturedAtMs = System.currentTimeMillis(),
                            sequence = captureSequence.incrementAndGet(),
                            location = location
                        )
                    )
                    // ~6.5–7 fps rapid burst pacing safe for Galaxy A30 Exynos 7904
                    if (count < maxShots && !burstStopRequested) {
                        delay(145L)
                    }
                }
            } finally {
                _uiState.update {
                    it.copy(
                        isBurstCapturing = false,
                        burstShotCount = 0
                    )
                }
                if (count > 0) {
                    showTransientBanner("Burst saved $count shot${if (count == 1) "" else "s"}")
                }
            }
        }
    }

    fun stopBurstCapture() {
        burstStopRequested = true
    }

    private suspend fun captureSingleRawBytes(state: CameraUiState): ByteArray? {
        return try {
            if (state.isUsingDirectCamera2Ultrawide) {
                captureDirectUltrawideBytes(0)
            } else {
                val cap = imageCapture ?: return null
                captureJpegBytes(cap)
            }
        } catch (_: Throwable) {
            null
        }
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
            val isPanoramaJob = job is PendingPhotoJob.Panorama || job is PendingPhotoJob.PanoramaBitmaps
            val enableSubjectPortraitBokeh =
                !isPanoramaJob &&
                    state.brandMode == BrandMode.IPHONE &&
                    state.captureMode == CaptureMode.PORTRAIT

            val gradedBitmap = withContext(Dispatchers.Default) {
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
                    is PendingPhotoJob.Panorama -> PanoramaStitcher.stitchHorizontal(
                        rawFrames = job.rawFrames,
                        isFrontCamera = state.isFrontCamera
                    )
                    is PendingPhotoJob.PanoramaBitmaps -> PanoramaStitcher.stitchSweepFrames(
                        frames = job.frames,
                        sweepLeftToRight = job.sweepLeftToRight
                    ).also {
                        job.frames.forEach { f -> if (!f.isRecycled && f !== it) f.recycle() }
                    }
                }

                // Disable legacy radial edge blur so ML Kit PortraitBokehProcessor handles Portrait mode
                PhotoPostProcessor.processBitmap(
                    source = baseBitmap,
                    filter = state.activeFilter,
                    brandMode = state.brandMode,
                    iphoneApertureFStop = state.iphoneApertureFStop,
                    focusPointNormalized = state.focusPointNormalized,
                    hybridZoomScale = if (isPanoramaJob) 1.0f else hybridScale,
                    enablePortraitBokeh = false,
                    enableVignette = state.brandMode != BrandMode.IPHONE && !isPanoramaJob
                ).also { if (it !== baseBitmap) baseBitmap.recycle() }
            }

            // Apply real offline ML Kit Selfie Segmentation subject-aware Gaussian background bokeh
            val processedBitmap = if (enableSubjectPortraitBokeh) {
                portraitBokehProcessor.applySubjectBokeh(
                    sharpBitmap = gradedBitmap,
                    fStop = state.iphoneApertureFStop,
                    focusNormalized = state.focusPointNormalized ?: (0.5f to 0.5f)
                ).also { if (it !== gradedBitmap) gradedBitmap.recycle() }
            } else {
                gradedBitmap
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

            val (savedUri, usedFolderLabel) = saveBitmapToStorage(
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
            loadAllCapturedMedia()

            if (pendingSavesCounter.get() <= 1) {
                showTransientBanner(
                    if (state.watermarkEnabled) "Saved to $usedFolderLabel" else "Saved clean photo"
                )
            }
        } catch (e: Throwable) {
            showTransientBanner("Save failed: ${e.localizedMessage ?: "Storage error"}")
        } finally {
            val remaining = pendingSavesCounter.decrementAndGet().coerceAtLeast(0)
            _uiState.update { it.copy(pendingSavesCount = remaining) }
        }
    }

    private fun showTransientBanner(message: String, durationMs: Long = 1800L) {
        statusClearJob?.cancel()
        _uiState.update { it.copy(statusBanner = message) }
        statusClearJob = viewModelScope.launch {
            delay(durationMs)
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

    private suspend fun captureDirectUltrawideBytes(evSteps: Int): ByteArray =
        suspendCancellableCoroutine { cont ->
            directUltrawide.captureJpeg(exposureCompensationSteps = evSteps) { result ->
                result.onSuccess { cont.resume(it) }
                    .onFailure { cont.resumeWithException(it) }
            }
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
        val state = _uiState.value
        val name = "TriCam_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.mp4"
        val hasAudio = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

        var safDescriptor: ParcelFileDescriptor? = null
        val customTree = state.customTreeUri
        val pending = if (customTree != null) {
            val safPfd = runCatching {
                val treeUri = Uri.parse(customTree)
                val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri)
                )
                val docUri = DocumentsContract.createDocument(
                    appContext.contentResolver,
                    parentDocUri,
                    "video/mp4",
                    name
                ) ?: error("Unable to create video document")
                appContext.contentResolver.openFileDescriptor(docUri, "rw")
            }.getOrNull()

            if (safPfd != null) {
                safDescriptor = safPfd
                val fdOptions = FileDescriptorOutputOptions.Builder(safPfd).build()
                vc.output.prepareRecording(appContext, fdOptions)
            } else {
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                    put(MediaStore.Video.Media.RELATIVE_PATH, state.saveFolderPath)
                }
                val msOptions = MediaStoreOutputOptions.Builder(
                    appContext.contentResolver,
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                ).setContentValues(contentValues).build()
                vc.output.prepareRecording(appContext, msOptions)
            }
        } else {
            val contentValues = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, state.saveFolderPath)
            }
            val msOptions = MediaStoreOutputOptions.Builder(
                appContext.contentResolver,
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI
            ).setContentValues(contentValues).build()
            vc.output.prepareRecording(appContext, msOptions)
        }.apply {
            if (hasAudio) withAudioEnabled()
        }

        activeVideoPfd = safDescriptor

        activeRecording = pending.start(ContextCompat.getMainExecutor(appContext)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    playActionSound(MediaActionSound.START_VIDEO_RECORDING)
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
                    playActionSound(MediaActionSound.STOP_VIDEO_RECORDING)
                    recordingTimerJob?.cancel()
                    activeRecording = null
                    runCatching { activeVideoPfd?.close() }
                    activeVideoPfd = null

                    val uri = if (!event.hasError()) event.outputResults.outputUri else null
                    _uiState.update {
                        it.copy(
                            isRecording = false,
                            recordingElapsedSec = 0,
                            lastCapturedUri = uri ?: it.lastCapturedUri,
                            lastCapturedIsVideo = uri != null || it.lastCapturedIsVideo
                        )
                    }
                    refreshGallery()
                    showTransientBanner(
                        if (!event.hasError()) "Video saved to ${state.activeSaveFolderDisplay}" else "Video recording error"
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
            timestampMs = timestampMs,
            customText = state.customWatermarkText.trim()
        )
    }

    /**
     * Writes EXIF-tagged JPEG either to the user's chosen SAF folder (internal storage / SD card)
     * or to the active MediaStore public folder preset (DCIM/TriCamPro, DCIM/Camera, Pictures/TriCamPro).
     */
    private fun saveBitmapToStorage(
        bitmap: Bitmap,
        state: CameraUiState,
        capturedAtMs: Long,
        sequence: Long,
        location: Location?
    ): Pair<Uri, String> {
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

        // Embed EXIF camera model, orientation, date & optional GPS geotag off the main thread
        runCatching {
            val exif = ExifInterface(tempFile.absolutePath)
            exif.setAttribute(ExifInterface.TAG_MAKE, "TriCamPro")
            exif.setAttribute(ExifInterface.TAG_MODEL, state.brandMode.displayTitle)
            exif.setAttribute(
                ExifInterface.TAG_DATETIME,
                SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(capturedAtMs))
            )
            exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            if (location != null) {
                exif.setGpsInfo(location)
            }
            exif.saveAttributes()
        }

        val resolver = appContext.contentResolver
        val customTree = state.customTreeUri
        if (customTree != null) {
            val safUri = runCatching {
                val treeUri = Uri.parse(customTree)
                val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(
                    treeUri,
                    DocumentsContract.getTreeDocumentId(treeUri)
                )
                val docUri = DocumentsContract.createDocument(resolver, parentDocUri, "image/jpeg", fileName)
                    ?: error("SAF createDocument returned null")
                resolver.openOutputStream(docUri)?.use { out ->
                    tempFile.inputStream().use { input -> input.copyTo(out) }
                } ?: error("Unable to open SAF output stream")
                docUri
            }.getOrNull()

            if (safUri != null) {
                tempFile.delete()
                return safUri to state.activeSaveFolderDisplay
            }
        }

        // Preset MediaStore path (also acts as clean fallback if SAF permission was revoked)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, state.saveFolderPath)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }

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
        return uri to state.saveFolderPath
    }

    fun refreshGallery() {
        ioScope.launch {
            loadAllCapturedMedia()
        }
    }

    private fun loadAllCapturedMedia() {
        val state = _uiState.value
        _uiState.update { it.copy(isLoadingGallery = true) }

        val customTree = state.customTreeUri
        val items = if (customTree != null) {
            querySafFolderMedia(customTree, state.activeSaveFolderDisplay)
        } else {
            queryMediaStoreFolderMedia(state.saveFolderPath)
        }

        val latest = items.firstOrNull()
        _uiState.update {
            it.copy(
                galleryItems = items,
                lastCapturedUri = latest?.uri,
                lastCapturedIsVideo = latest?.isVideo ?: false,
                isLoadingGallery = false
            )
        }
    }

    private fun queryMediaStoreFolderMedia(relativeFolder: String): List<GalleryMediaItem> {
        val result = mutableListOf<GalleryMediaItem>()
        val cleanFolder = relativeFolder.trim('/')
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.DATE_ADDED,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.MIME_TYPE
        )
        val selection =
            "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val args = arrayOf(
            MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
            MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(),
            "$cleanFolder%"
        )
        val sortOrder = "${MediaStore.Files.FileColumns.DATE_ADDED} DESC, ${MediaStore.Files.FileColumns._ID} DESC"

        runCatching {
            appContext.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                projection,
                selection,
                args,
                sortOrder
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                val typeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MEDIA_TYPE)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_ADDED)
                val pathCol = cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
                val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val widthCol = cursor.getColumnIndex(MediaStore.MediaColumns.WIDTH)
                val heightCol = cursor.getColumnIndex(MediaStore.MediaColumns.HEIGHT)
                val mimeCol = cursor.getColumnIndex(MediaStore.MediaColumns.MIME_TYPE)

                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val type = cursor.getInt(typeCol)
                    val isVideo = type == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val baseUri = if (isVideo) {
                        MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    } else {
                        MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    }
                    val uri = ContentUris.withAppendedId(baseUri, id)
                    val displayName = cursor.getString(nameCol) ?: if (isVideo) "video.mp4" else "photo.jpg"
                    val dateSec = cursor.getLong(dateCol)
                    val relPath = if (pathCol >= 0) cursor.getString(pathCol).orEmpty().trimEnd('/') else cleanFolder
                    val size = if (sizeCol >= 0) cursor.getLong(sizeCol) else 0L
                    val width = if (widthCol >= 0) cursor.getInt(widthCol) else 0
                    val height = if (heightCol >= 0) cursor.getInt(heightCol) else 0
                    val mime = if (mimeCol >= 0) {
                        cursor.getString(mimeCol) ?: if (isVideo) "video/mp4" else "image/jpeg"
                    } else {
                        if (isVideo) "video/mp4" else "image/jpeg"
                    }

                    result += GalleryMediaItem(
                        uri = uri,
                        displayName = displayName,
                        isVideo = isVideo,
                        dateAddedSec = dateSec,
                        relativePath = relPath,
                        sizeBytes = size,
                        width = width,
                        height = height,
                        mimeType = mime,
                        isSafDocument = false
                    )
                }
            }
        }
        return result
    }

    private fun querySafFolderMedia(treeUriString: String, folderLabel: String): List<GalleryMediaItem> {
        val result = mutableListOf<GalleryMediaItem>()
        runCatching {
            val treeUri = Uri.parse(treeUriString)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
                treeUri,
                DocumentsContract.getTreeDocumentId(treeUri)
            )
            val projection = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE
            )
            appContext.contentResolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_MIME_TYPE)
                val modCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                val sizeCol = cursor.getColumnIndexOrThrow(DocumentsContract.Document.COLUMN_SIZE)

                while (cursor.moveToNext()) {
                    val mime = cursor.getString(mimeCol).orEmpty()
                    val isImage = mime.startsWith("image/")
                    val isVideo = mime.startsWith("video/")
                    if (!isImage && !isVideo) continue

                    val docId = cursor.getString(idCol)
                    val docUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
                    val name = cursor.getString(nameCol) ?: if (isVideo) "video.mp4" else "photo.jpg"
                    val lastModMs = cursor.getLong(modCol)
                    val size = cursor.getLong(sizeCol)

                    result += GalleryMediaItem(
                        uri = docUri,
                        displayName = name,
                        isVideo = isVideo,
                        dateAddedSec = lastModMs / 1000L,
                        relativePath = folderLabel,
                        sizeBytes = size,
                        mimeType = mime,
                        isSafDocument = true
                    )
                }
            }
        }
        return result.sortedByDescending { it.dateAddedSec }
    }

    fun deleteMediaItem(item: GalleryMediaItem) {
        deleteMediaItems(listOf(item))
    }

    fun deleteMediaItems(items: List<GalleryMediaItem>) {
        if (items.isEmpty()) return
        ioScope.launch {
            val deletedUris = mutableSetOf<String>()
            for (item in items) {
                val ok = runCatching {
                    if (item.isSafDocument) {
                        DocumentsContract.deleteDocument(appContext.contentResolver, item.uri)
                    } else {
                        appContext.contentResolver.delete(item.uri, null, null) > 0
                    }
                }.getOrDefault(false)
                if (ok) {
                    deletedUris += item.uri.toString()
                }
            }

            if (deletedUris.isNotEmpty()) {
                _uiState.update { current ->
                    val updated = current.galleryItems.filterNot { it.uri.toString() in deletedUris }
                    val latest = updated.firstOrNull()
                    current.copy(
                        galleryItems = updated,
                        lastCapturedUri = latest?.uri,
                        lastCapturedIsVideo = latest?.isVideo ?: false
                    )
                }
                showTransientBanner(
                    if (deletedUris.size == 1) "Deleted 1 item" else "Deleted ${deletedUris.size} items"
                )
            } else {
                showTransientBanner("Could not delete selected items")
            }
            loadAllCapturedMedia()
        }
    }

    fun onBatchDeleteConfirmed(count: Int) {
        showTransientBanner(if (count == 1) "Deleted 1 item" else "Deleted $count items")
        refreshGallery()
    }

    override fun onCleared() {
        super.onCleared()
        detachZoomStateObserver()
        burstStopRequested = true
        burstJob?.cancel()
        panoramaJob?.cancel()
        panoramaCaptureInFlight = false
        setPanoramaAeAwbLock(false)
        clearPanoramaBuffers()
        portraitBokehProcessor.close()
        directUltrawide.release()
        runCatching { activeVideoPfd?.close() }
        horizonSensor.stop()
        glProcessor.release()
        cameraSound?.release()
        runCatching { timerToneGenerator?.release() }
        saveQueue.close()
        ioScope.cancel()
        captureExecutor.shutdown()
        panoramaAnalysisExecutor.shutdown()
    }
}
