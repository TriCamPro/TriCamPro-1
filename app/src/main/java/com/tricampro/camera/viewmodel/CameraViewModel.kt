package com.tricampro.camera.viewmodel

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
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
import androidx.camera.core.ZoomState
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.lifecycle.Observer
import androidx.camera.extensions.ExtensionMode
import androidx.camera.extensions.ExtensionsManager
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
import com.tricampro.camera.model.FrontFlashColor
import com.tricampro.camera.model.GalleryMediaItem
import com.tricampro.camera.model.GridMode
import com.tricampro.camera.model.LensOption
import com.tricampro.camera.model.OppoShutterOption
import com.tricampro.camera.model.SaveFolderPreset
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

    class NightEnhance(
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

    class NightPlusStack(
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
    private val sensorManager = appContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val ambientLightSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LIGHT)
    @Volatile
    private var lastAmbientLux: Float? = null
    private val ambientLightListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent?) {
            event?.values?.firstOrNull()?.let { lastAmbientLux = it }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    var previewDarknessProbe: (() -> Boolean?)? = null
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
    private var extensionsManager: ExtensionsManager? = null
    @Volatile
    private var isHardwareNightExtensionActive: Boolean = false
    private val nightExtensionSupportCache = mutableMapOf<String, Boolean>()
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
    private var videoCapture: VideoCapture<Recorder>? = null
    private var activeRecording: Recording? = null
    private var activeVideoPfd: ParcelFileDescriptor? = null
    private var recordingTimerJob: Job? = null
    private var statusClearJob: Job? = null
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
                        keepScreenOn = prefs.keepScreenOn,
                        frontScreenFlashEnabled = prefs.frontScreenFlashEnabled,
                        frontFlashColor = prefs.frontFlashColor,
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
        ambientLightSensor?.let { sensor ->
            runCatching {
                sensorManager?.registerListener(ambientLightListener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
            }
        }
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
                useCaseGroupBuilder.addUseCase(vCapture)
            } else {
                val imgCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .setJpegQuality(92)
                    .setResolutionSelector(resolutionSelector)
                    .setFlashMode(effectiveImageCaptureFlashMode(state))
                    .build()
                imageCapture = imgCapture
                videoCapture = null
                useCaseGroupBuilder.addUseCase(imgCapture)
            }

            // Attach Preview-only OpenGL ES 2.0 processor (zero fake warp; LUTs, Portrait-only bokeh, non-iPhone vignette)
            val glEffect = glProcessor.createCameraEffect()
            val groupWithEffect = UseCaseGroup.Builder().apply {
                addUseCase(preview)
                imageCapture?.let { addUseCase(it) }
                videoCapture?.let { addUseCase(it) }
                addEffect(glEffect)
            }.build()

            // Detect factory hardware Night Mode (ExtensionMode.NIGHT) on newer devices (Pixel, Galaxy S, Xiaomi)
            val isNightCaptureMode = state.captureMode == CaptureMode.NIGHT || state.captureMode == CaptureMode.NIGHT_PLUS
            val extCacheKey = "${state.isFrontCamera}_${state.activeLens.name}"
            val hardwareNightSelector = if (isNightCaptureMode) {
                val extMgr = extensionsManager ?: runCatching {
                    ExtensionsManager.getInstanceAsync(appContext, provider).await()
                }.getOrNull()?.also { extensionsManager = it }

                val available = extMgr != null && runCatching {
                    extMgr.isExtensionAvailable(resolved.selector, ExtensionMode.NIGHT)
                }.getOrDefault(false)
                nightExtensionSupportCache[extCacheKey] = available

                if (available && extMgr != null) {
                    runCatching {
                        extMgr.getExtensionEnabledCameraSelector(resolved.selector, ExtensionMode.NIGHT)
                    }.getOrNull()
                } else {
                    null
                }
            } else {
                null
            }

            var usedHardwareNight = false
            val camera = try {
                setRearTorchEnabled(false)
                provider.unbindAll()
                if (hardwareNightSelector != null) {
                    val boundExt = try {
                        provider.bindToLifecycle(lifecycleOwner, hardwareNightSelector, groupWithEffect)
                    } catch (_: Throwable) {
                        // Many OEM Night Sight extensions disallow CameraEffect; retry cleanly without GL effect
                        provider.unbindAll()
                        provider.bindToLifecycle(lifecycleOwner, hardwareNightSelector, useCaseGroupBuilder.build())
                    }
                    usedHardwareNight = true
                    boundExt
                } else {
                    provider.bindToLifecycle(lifecycleOwner, resolved.selector, groupWithEffect)
                }
            } catch (_: Throwable) {
                // Retry standard selector without GL effect first (OEM HAL compatibility)
                usedHardwareNight = false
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
            isHardwareNightExtensionActive = usedHardwareNight
            detachZoomStateObserver()
            boundCamera = camera
            val hwCaps = lensManager.inspectCapabilities(provider, camera.cameraInfo)
            _uiState.update { it.copy(hardwareInfo = hwCaps) }

            observedZoomCamera = camera
            camera.cameraInfo.zoomState.observeForever(zoomStateObserver)

            applyZoomToCamera(camera, resolved.initialZoomRatio, _uiState.value.currentZoom)
            // Keep torch off on bind; torch activates only while actively recording rear video with Flash ON
            setRearTorchEnabled(false)
            if (!usedHardwareNight) {
                Camera2ProControls.applyState(camera, _uiState.value)
            }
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

    private fun effectiveImageCaptureFlashMode(state: CameraUiState): Int =
        if (state.isFrontCamera) {
            // Front camera strictly uses the controlled white screen-flash overlay, never hardware flash
            ImageCapture.FLASH_MODE_OFF
        } else {
            mapFlashMode(state.flashState)
        }

    private fun setRearTorchEnabled(enabled: Boolean) {
        val cam = boundCamera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) return
        runCatching { cam.cameraControl.enableTorch(enabled) }
    }

    private fun isCurrentSceneDark(): Boolean {
        val lux = lastAmbientLux
        if (lux != null) {
            return lux < 25f
        }
        return previewDarknessProbe?.invoke() ?: false
    }

    private fun shouldTriggerFrontScreenFlash(state: CameraUiState): Boolean {
        if (!state.isFrontCamera) return false
        if (!state.frontScreenFlashEnabled) return false
        return when (state.flashState) {
            FlashState.ON -> true
            FlashState.AUTO -> isCurrentSceneDark()
            FlashState.OFF -> false
        }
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
            shadowToe = if (s.brandMode == BrandMode.OPPO && (s.captureMode == CaptureMode.NIGHT || s.captureMode == CaptureMode.NIGHT_PLUS)) {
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
        val prevMode = _uiState.value.captureMode
        if (mode == CaptureMode.VIDEO && _uiState.value.isUsingDirectCamera2Ultrawide) {
            _uiState.update {
                it.copy(
                    captureMode = mode,
                    activeLens = LensOption.MAIN,
                    currentZoom = 1.0f,
                    statusBanner = "Video uses main 1.0x lens"
                )
            }
            rebindIfReady()
            return
        }
        _uiState.update { it.copy(captureMode = mode) }
        val wasNight = prevMode == CaptureMode.NIGHT || prevMode == CaptureMode.NIGHT_PLUS
        val nowNight = mode == CaptureMode.NIGHT || mode == CaptureMode.NIGHT_PLUS
        val extCacheKey = "${_uiState.value.isFrontCamera}_${_uiState.value.activeLens.name}"
        val needsNightExtensionRebind = (wasNight != nowNight) &&
            (isHardwareNightExtensionActive || nightExtensionSupportCache[extCacheKey] != false)
        val needsRebind = (prevMode == CaptureMode.VIDEO) != (mode == CaptureMode.VIDEO) || needsNightExtensionRebind
        if (needsRebind) {
            rebindIfReady()
        } else {
            if (!isHardwareNightExtensionActive) {
                boundCamera?.let { cam ->
                    viewModelScope.launch { Camera2ProControls.applyState(cam, _uiState.value) }
                }
            }
            syncGlUniforms()
        }
    }

    fun selectLens(lens: LensOption) {
        if (_uiState.value.isRecording) return
        if (lens == LensOption.ULTRAWIDE && !_uiState.value.hardwareInfo.hasPhysicalUltrawide) return
        stopBurstCapture()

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
        val updated = _uiState.value
        imageCapture?.flashMode = effectiveImageCaptureFlashMode(updated)
        directUltrawide.updateFlashState(next)
        if (updated.isRecording && !updated.isFrontCamera && updated.captureMode == CaptureMode.VIDEO) {
            setRearTorchEnabled(next == FlashState.ON)
        } else if (!updated.isRecording) {
            setRearTorchEnabled(false)
        }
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

    fun setKeepScreenOn(enabled: Boolean) {
        _uiState.update { it.copy(keepScreenOn = enabled) }
        viewModelScope.launch { settingsRepo.setKeepScreenOn(enabled) }
    }

    fun setFrontScreenFlashEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                frontScreenFlashEnabled = enabled,
                isFrontScreenFlashActive = if (enabled) it.isFrontScreenFlashActive else false
            )
        }
        viewModelScope.launch { settingsRepo.setFrontScreenFlashEnabled(enabled) }
    }

    fun setFrontFlashColor(color: FrontFlashColor) {
        _uiState.update { it.copy(frontFlashColor = color) }
        viewModelScope.launch { settingsRepo.setFrontFlashColor(color) }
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
        if (state.captureMode == CaptureMode.BURST) {
            if (state.isBurstCapturing) stopBurstCapture() else startBurstCapture(isHoldMode = false)
            return
        }

        // Direct Camera2 ultrawide capture (rear camera — never trigger white screen flash)
        if (state.isUsingDirectCamera2Ultrawide) {
            playActionSound(MediaActionSound.SHUTTER_CLICK)
            val capturedAtMs = System.currentTimeMillis()
            val seq = captureSequence.incrementAndGet()

            if (state.captureMode == CaptureMode.NIGHT) {
                directUltrawide.captureJpeg(exposureCompensationSteps = 0) { result ->
                    result.onSuccess { bytes ->
                        val location = getLastKnownLocationSafe()
                        enqueueSaveJob(
                            PendingPhotoJob.NightEnhance(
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
                            showTransientBanner("Ultrawide night failed: ${err.localizedMessage ?: "Busy"}")
                        }
                    }
                }
                return
            }

            if (state.captureMode == CaptureMode.NIGHT_PLUS) {
                if (state.isNightPlusCapturing) return
                _uiState.update { it.copy(isNightPlusCapturing = true, nightPlusProgress = 0.04f, statusBanner = null) }
                viewModelScope.launch {
                    val progressJob = launch {
                        val startedAt = System.currentTimeMillis()
                        while (_uiState.value.isNightPlusCapturing) {
                            val elapsed = (System.currentTimeMillis() - startedAt).toFloat()
                            val smooth = (elapsed / 1550f).coerceIn(0.04f, 0.94f)
                            _uiState.update { cur ->
                                if (smooth > cur.nightPlusProgress) cur.copy(nightPlusProgress = smooth) else cur
                            }
                            delay(35L)
                        }
                    }
                    try {
                        // Standard auto-exposure 4-frame capture with zero EV compensation changes
                        val frames = mutableListOf<ByteArray>()
                        for (idx in 0 until 4) {
                            frames += captureDirectUltrawideBytes(0)
                            val checkpoint = (idx + 1f) / 4f
                            _uiState.update { cur ->
                                cur.copy(nightPlusProgress = maxOf(cur.nightPlusProgress, checkpoint))
                            }
                        }
                        progressJob.cancel()
                        _uiState.update { it.copy(isNightPlusCapturing = false, nightPlusProgress = 0f) }
                        val location = getLastKnownLocationSafe()
                        enqueueSaveJob(
                            PendingPhotoJob.NightPlusStack(
                                bracketFrames = frames,
                                snapshot = state,
                                hwMaxZoom = 1.0f,
                                capturedAtMs = capturedAtMs,
                                sequence = seq,
                                location = location
                            )
                        )
                        showTransientBanner("Night+ stacking in background...")
                    } catch (e: Throwable) {
                        progressJob.cancel()
                        _uiState.update { it.copy(isNightPlusCapturing = false, nightPlusProgress = 0f) }
                        showTransientBanner("Ultrawide Night+ failed: ${e.localizedMessage ?: "Busy"}")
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
        // Ensure ImageCapture flashMode strictly matches rear hardware LED flash vs front OFF
        capture.flashMode = effectiveImageCaptureFlashMode(state)

        val useFrontScreenFlash = shouldTriggerFrontScreenFlash(state)
        val hwMax = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8.0f
        val capturedAtMs = System.currentTimeMillis()
        val seq = captureSequence.incrementAndGet()

        if (state.captureMode == CaptureMode.NIGHT) {
            val useHardwareNight = isHardwareNightExtensionActive
            val runNightCapture = {
                playActionSound(MediaActionSound.SHUTTER_CLICK)
                capture.takePicture(
                    captureExecutor,
                    object : ImageCapture.OnImageCapturedCallback() {
                        override fun onCaptureSuccess(image: ImageProxy) {
                            if (useFrontScreenFlash) {
                                _uiState.update { it.copy(isFrontScreenFlashActive = false) }
                            }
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
                                val job = if (useHardwareNight) {
                                    PendingPhotoJob.Single(
                                        jpegBytes = bytes,
                                        snapshot = state,
                                        hwMaxZoom = hwMax,
                                        capturedAtMs = capturedAtMs,
                                        sequence = seq,
                                        location = location
                                    )
                                } else {
                                    PendingPhotoJob.NightEnhance(
                                        jpegBytes = bytes,
                                        snapshot = state,
                                        hwMaxZoom = hwMax,
                                        capturedAtMs = capturedAtMs,
                                        sequence = seq,
                                        location = location
                                    )
                                }
                                enqueueSaveJob(job)
                            } else {
                                showTransientBanner("Night capture buffer error")
                            }
                        }

                        override fun onError(exception: ImageCaptureException) {
                            if (useFrontScreenFlash) {
                                _uiState.update { it.copy(isFrontScreenFlashActive = false) }
                            }
                            showTransientBanner("Night capture failed: ${exception.localizedMessage ?: "Busy"}")
                        }
                    }
                )
            }
            if (useFrontScreenFlash) {
                viewModelScope.launch {
                    _uiState.update { it.copy(isFrontScreenFlashActive = true) }
                    delay(280L)
                    runNightCapture()
                }
            } else {
                runNightCapture()
            }
            return
        }

        if (state.captureMode == CaptureMode.NIGHT_PLUS) {
            if (state.isNightPlusCapturing) return
            if (isHardwareNightExtensionActive) {
                // Delegate directly to the device's factory hardware Night Sight pipeline
                _uiState.update {
                    it.copy(
                        isNightPlusCapturing = true,
                        nightPlusProgress = 0.12f,
                        isFrontScreenFlashActive = useFrontScreenFlash,
                        statusBanner = null
                    )
                }
                viewModelScope.launch {
                    val progressJob = launch {
                        val startedAt = System.currentTimeMillis()
                        while (_uiState.value.isNightPlusCapturing) {
                            val elapsed = (System.currentTimeMillis() - startedAt).toFloat()
                            val smooth = (0.12f + elapsed / 2200f).coerceIn(0.12f, 0.92f)
                            _uiState.update { cur ->
                                if (smooth > cur.nightPlusProgress) cur.copy(nightPlusProgress = smooth) else cur
                            }
                            delay(35L)
                        }
                    }
                    try {
                        if (useFrontScreenFlash) delay(280L)
                        playActionSound(MediaActionSound.SHUTTER_CLICK)
                        val bytes = captureJpegBytes(capture)
                        progressJob.cancel()
                        _uiState.update {
                            it.copy(
                                isNightPlusCapturing = false,
                                nightPlusProgress = 0f,
                                isFrontScreenFlashActive = false
                            )
                        }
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
                    } catch (e: Throwable) {
                        progressJob.cancel()
                        _uiState.update {
                            it.copy(
                                isNightPlusCapturing = false,
                                nightPlusProgress = 0f,
                                isFrontScreenFlashActive = false
                            )
                        }
                        showTransientBanner("Night+ capture failed: ${e.localizedMessage ?: "Busy"}")
                    }
                }
                return
            }
            _uiState.update {
                it.copy(
                    isNightPlusCapturing = true,
                    nightPlusProgress = 0.04f,
                    isFrontScreenFlashActive = useFrontScreenFlash,
                    statusBanner = null
                )
            }
            viewModelScope.launch {
                val progressJob = launch {
                    val startedAt = System.currentTimeMillis()
                    while (_uiState.value.isNightPlusCapturing) {
                        val elapsed = (System.currentTimeMillis() - startedAt).toFloat()
                        val smooth = (elapsed / 1550f).coerceIn(0.04f, 0.94f)
                        _uiState.update { cur ->
                            if (smooth > cur.nightPlusProgress) cur.copy(nightPlusProgress = smooth) else cur
                        }
                        delay(35L)
                    }
                }
                try {
                    if (useFrontScreenFlash) delay(280L)
                    playActionSound(MediaActionSound.SHUTTER_CLICK)
                    val frames = captureNightPlusBracketBytes(capture)
                    progressJob.cancel()
                    // Immediate shutter unlock right after 4th frame finishes capturing
                    _uiState.update {
                        it.copy(
                            isNightPlusCapturing = false,
                            nightPlusProgress = 0f,
                            isFrontScreenFlashActive = false
                        )
                    }
                    val location = getLastKnownLocationSafe()
                    enqueueSaveJob(
                        PendingPhotoJob.NightPlusStack(
                            bracketFrames = frames,
                            snapshot = state,
                            hwMaxZoom = hwMax,
                            capturedAtMs = capturedAtMs,
                            sequence = seq,
                            location = location
                        )
                    )
                    showTransientBanner("Night+ stacking in background...")
                } catch (e: Throwable) {
                    progressJob.cancel()
                    _uiState.update {
                        it.copy(
                            isNightPlusCapturing = false,
                            nightPlusProgress = 0f,
                            isFrontScreenFlashActive = false
                        )
                    }
                    showTransientBanner("Night+ capture failed: ${e.localizedMessage ?: "Busy"}")
                }
            }
            return
        }

        val runStandardCapture = {
            playActionSound(MediaActionSound.SHUTTER_CLICK)
            capture.takePicture(
                captureExecutor,
                object : ImageCapture.OnImageCapturedCallback() {
                    override fun onCaptureSuccess(image: ImageProxy) {
                        if (useFrontScreenFlash) {
                            _uiState.update { it.copy(isFrontScreenFlashActive = false) }
                        }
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
                        if (useFrontScreenFlash) {
                            _uiState.update { it.copy(isFrontScreenFlashActive = false) }
                        }
                        showTransientBanner("Capture failed: ${exception.localizedMessage ?: "Busy"}")
                    }
                }
            )
        }
        if (useFrontScreenFlash) {
            viewModelScope.launch {
                _uiState.update { it.copy(isFrontScreenFlashActive = true) }
                delay(280L)
                runStandardCapture()
            }
        } else {
            runStandardCapture()
        }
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

    @Suppress("UNUSED_PARAMETER")
    fun startBurstCapture(isHoldMode: Boolean) {
        val state = _uiState.value
        if (state.isBurstCapturing || state.captureMode != CaptureMode.BURST) return
        if (!state.isUsingDirectCamera2Ultrawide && imageCapture == null) return

        burstStopRequested = false
        val maxShots = state.burstMaxShots
        val hwMax = boundCamera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 8.0f

        val useFrontScreenFlash = shouldTriggerFrontScreenFlash(state)
        _uiState.update {
            it.copy(
                isBurstCapturing = true,
                burstShotCount = 0,
                isFrontScreenFlashActive = useFrontScreenFlash,
                statusBanner = null
            )
        }

        burstJob?.cancel()
        burstJob = viewModelScope.launch {
            var count = 0
            try {
                if (useFrontScreenFlash) delay(240L)
                while (!burstStopRequested && count < maxShots) {
                    val shotState = _uiState.value
                    val bytes = captureSingleRawBytes(shotState) ?: break
                    count++
                    _uiState.update {
                        it.copy(burstShotCount = count)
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
                        burstShotCount = 0,
                        isFrontScreenFlashActive = false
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
            val enableSubjectPortraitBokeh =
                state.brandMode == BrandMode.IPHONE &&
                    state.captureMode == CaptureMode.PORTRAIT

            val gradedBitmap = withContext(Dispatchers.Default) {
                val baseBitmap = when (job) {
                    is PendingPhotoJob.Single -> PhotoPostProcessor.decodeAndOrient(
                        jpegBytes = job.jpegBytes,
                        isFrontCamera = state.isFrontCamera
                    )
                    is PendingPhotoJob.NightEnhance -> PhotoPostProcessor.enhanceSingleNightFrame(
                        jpegBytes = job.jpegBytes,
                        isFrontCamera = state.isFrontCamera,
                        brandMode = state.brandMode
                    )
                    is PendingPhotoJob.NightFusion -> PhotoPostProcessor.fuseNightFrames(
                        frames = job.bracketFrames,
                        isFrontCamera = state.isFrontCamera,
                        preserveDeepShadows = state.brandMode == BrandMode.OPPO
                    )
                    is PendingPhotoJob.NightPlusStack -> PhotoPostProcessor.fuseNightPlusFrames(
                        frames = job.bracketFrames,
                        isFrontCamera = state.isFrontCamera,
                        brandMode = state.brandMode
                    )
                }

                // Disable legacy radial edge blur so ML Kit PortraitBokehProcessor handles Portrait mode
                PhotoPostProcessor.processBitmap(
                    source = baseBitmap,
                    filter = state.activeFilter,
                    brandMode = state.brandMode,
                    iphoneApertureFStop = state.iphoneApertureFStop,
                    focusPointNormalized = state.focusPointNormalized,
                    hybridZoomScale = hybridScale,
                    enablePortraitBokeh = false,
                    enableVignette = state.brandMode != BrandMode.IPHONE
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

    /**
     * Night+ 4-frame standard auto-exposure capture (zero exposure-index overrides)
     * so Samsung Exynos 7904 always returns bright, properly exposed frames for Long stacking.
     */
    private suspend fun captureNightPlusBracketBytes(capture: ImageCapture): List<ByteArray> {
        val totalFrames = 4
        val frames = mutableListOf<ByteArray>()
        for (index in 0 until totalFrames) {
            frames += captureJpegBytes(capture)
            val checkpoint = (index + 1f) / totalFrames
            _uiState.update { cur ->
                cur.copy(nightPlusProgress = maxOf(cur.nightPlusProgress, checkpoint))
            }
            if (index < totalFrames - 1) {
                delay(40L)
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
            setRearTorchEnabled(false)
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
                    val liveState = _uiState.value
                    setRearTorchEnabled(!liveState.isFrontCamera && liveState.flashState == FlashState.ON)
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
                    setRearTorchEnabled(false)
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
            state.captureMode == CaptureMode.NIGHT_PLUS -> "1/8s"
            state.captureMode == CaptureMode.NIGHT -> "1/15s"
            else -> "1/120s"
        }
        val iso = when {
            state.brandMode == BrandMode.OPPO && state.oppoIso > 0 -> state.oppoIso
            state.captureMode == CaptureMode.NIGHT_PLUS -> 1000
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
        portraitBokehProcessor.close()
        directUltrawide.release()
        runCatching { activeVideoPfd?.close() }
        setRearTorchEnabled(false)
        runCatching { sensorManager?.unregisterListener(ambientLightListener) }
        previewDarknessProbe = null
        horizonSensor.stop()
        glProcessor.release()
        cameraSound?.release()
        runCatching { timerToneGenerator?.release() }
        saveQueue.close()
        ioScope.cancel()
        captureExecutor.shutdown()
    }
}
