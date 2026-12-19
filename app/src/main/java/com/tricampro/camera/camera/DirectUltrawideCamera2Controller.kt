package com.tricampro.camera.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowManager
import com.tricampro.camera.model.FlashState
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

/**
 * Direct android.hardware.camera2 fallback controller for Samsung Galaxy A30 (Exynos 7904).
 *
 * When CameraX does not expose the secondary physical rear ultrawide camera, TriCam Pro unbinds
 * ProcessCameraProvider and opens the hidden sensor directly via CameraManager.openCamera(id, ...),
 * probing Camera ID "2" first and falling back to "50" then "51".
 *
 * - Renders preview directly onto a TextureView with aspect-fill matrix + lightweight hardware ColorMatrix tint.
 * - Captures full-resolution JPEG frames via ImageReader with CONTROL_AF_MODE_OFF (fixed-focus 5MP lens).
 * - Hands raw JPEG bytes directly back to CameraViewModel's unified filter/watermark/EXIF/MediaStore pipeline.
 */
class DirectUltrawideCamera2Controller(
    private val context: Context,
    private val onStateChanged: (activeCameraId: String?, isFixedFocus: Boolean, errorMessage: String?) -> Unit
) {
    companion object {
        private const val TAG = "DirectUltrawideCam2"
        val PROBE_CAMERA_IDS = listOf("2", "50", "51")
    }

    private var cameraThread: HandlerThread? = null
    private var cameraHandler: Handler? = null

    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var imageReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var previewRequestBuilder: CaptureRequest.Builder? = null

    private var boundTextureView: TextureView? = null
    private var previewSize: Size = Size(1280, 960)
    private var jpegSize: Size = Size(2560, 1920)
    private var sensorOrientation: Int = 90
    private var isFixedFocusSensor: Boolean = true
    private var activeCameraId: String? = null
    private var currentFlashState: FlashState = FlashState.OFF

    private val isActive = AtomicBoolean(false)
    private val openGeneration = AtomicInteger(0)

    @Volatile
    private var pendingCaptureCallback: ((Result<ByteArray>) -> Unit)? = null

    @Volatile
    private var activeColorMatrix: FloatArray? = null

    fun isRunning(): Boolean = isActive.get()

    fun getActiveCameraId(): String? = activeCameraId

    fun isFixedFocus(): Boolean = isFixedFocusSensor

    private fun ensureThread() {
        if (cameraThread == null || cameraThread?.isAlive != true) {
            val thread = HandlerThread("TriCam-DirectCam2-UW").apply { start() }
            cameraThread = thread
            cameraHandler = Handler(thread.looper)
        }
    }

    fun updateFilterColorMatrix(matrix4x5: FloatArray?) {
        activeColorMatrix = matrix4x5
        val tv = boundTextureView ?: return
        tv.post {
            applyHardwareColorFilter(tv, matrix4x5)
        }
    }

    private fun applyHardwareColorFilter(textureView: TextureView, matrix4x5: FloatArray?) {
        if (matrix4x5 != null && matrix4x5.size == 20) {
            val paint = Paint().apply {
                colorFilter = ColorMatrixColorFilter(ColorMatrix(matrix4x5))
            }
            textureView.setLayerType(View.LAYER_TYPE_HARDWARE, paint)
        } else {
            textureView.setLayerType(View.LAYER_TYPE_NONE, null)
        }
    }

    fun updateFlashState(flashState: FlashState) {
        currentFlashState = flashState
    }

    fun start(
        textureView: TextureView,
        preferredCameraId: String? = null
    ) {
        val gen = openGeneration.incrementAndGet()
        closeResourcesOnly()
        isActive.set(true)
        boundTextureView = textureView
        applyHardwareColorFilter(textureView, activeColorMatrix)
        ensureThread()

        // Build ordered probe list: preferred ID first (if in known list or non-null), then "2", "50", "51"
        val orderedIds = LinkedHashSet<String>().apply {
            if (!preferredCameraId.isNullOrBlank()) add(preferredCameraId)
            addAll(PROBE_CAMERA_IDS)
        }.toList()

        textureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                if (gen != openGeneration.get() || !isActive.get()) return
                configureTransform(textureView, width, height)
                openCameraWithFallback(orderedIds, 0, textureView, surface, gen)
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                configureTransform(textureView, width, height)
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }

        if (textureView.isAvailable) {
            val st = textureView.surfaceTexture
            if (st != null) {
                configureTransform(textureView, textureView.width, textureView.height)
                openCameraWithFallback(orderedIds, 0, textureView, st, gen)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openCameraWithFallback(
        probeIds: List<String>,
        index: Int,
        textureView: TextureView,
        surfaceTexture: SurfaceTexture,
        gen: Int
    ) {
        if (gen != openGeneration.get() || !isActive.get()) return

        if (index >= probeIds.size) {
            Log.w(TAG, "All ultrawide Camera2 probe IDs failed: $probeIds")
            isActive.set(false)
            activeCameraId = null
            onStateChanged(null, true, "Ultrawide IDs (2, 50, 51) could not be opened")
            return
        }

        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (cameraManager == null) {
            isActive.set(false)
            onStateChanged(null, true, "CameraManager unavailable")
            return
        }

        val candidateId = probeIds[index]
        val handler = cameraHandler ?: return

        // Inspect characteristics before attempting open; skip non-rear IDs if readable
        val chars = try {
            cameraManager.getCameraCharacteristics(candidateId)
        } catch (e: CameraAccessException) {
            Log.w(TAG, "getCameraCharacteristics($candidateId) failed: ${e.message}")
            openCameraWithFallback(probeIds, index + 1, textureView, surfaceTexture, gen)
            return
        } catch (t: Throwable) {
            Log.w(TAG, "getCameraCharacteristics($candidateId) error: ${t.message}")
            openCameraWithFallback(probeIds, index + 1, textureView, surfaceTexture, gen)
            return
        }

        val facing = chars.get(CameraCharacteristics.LENS_FACING)
        if (facing == CameraCharacteristics.LENS_FACING_FRONT) {
            openCameraWithFallback(probeIds, index + 1, textureView, surfaceTexture, gen)
            return
        }

        val minFocusDist = chars.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
        val afModes = chars.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        val fixedFocus = (minFocusDist != null && minFocusDist == 0f) ||
            (afModes != null && afModes.isNotEmpty() && afModes.all { it == CameraCharacteristics.CONTROL_AF_MODE_OFF })
        val sOrientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val streamMap = chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val jpegSizes = streamMap?.getOutputSizes(ImageFormat.JPEG)?.filterNotNull().orEmpty()
        val chosenJpeg = jpegSizes.maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: Size(2560, 1920)

        val previewSizes = streamMap?.getOutputSizes(SurfaceTexture::class.java)?.filterNotNull()?.toTypedArray()
            ?: emptyArray()
        val chosenPreview = chooseOptimalPreviewSize(
            previewSizes,
            textureView.width.coerceAtLeast(1080),
            textureView.height.coerceAtLeast(1440)
        )

        Log.d(
            TAG,
            "Probing Camera2 ID=$candidateId (jpeg=${chosenJpeg.width}x${chosenJpeg.height}, preview=${chosenPreview.width}x${chosenPreview.height}, fixedFocus=$fixedFocus)"
        )

        try {
            cameraManager.openCamera(
                candidateId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (gen != openGeneration.get() || !isActive.get()) {
                            runCatching { camera.close() }
                            return
                        }
                        cameraDevice = camera
                        activeCameraId = candidateId
                        sensorOrientation = sOrientation
                        isFixedFocusSensor = fixedFocus
                        previewSize = chosenPreview
                        jpegSize = chosenJpeg

                        textureView.post {
                            if (gen == openGeneration.get() && isActive.get()) {
                                configureTransform(textureView, textureView.width, textureView.height)
                            }
                        }
                        createCaptureSession(camera, surfaceTexture, chosenPreview, chosenJpeg, gen)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        runCatching { camera.close() }
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                        if (gen == openGeneration.get() && isActive.get()) {
                            activeCameraId = null
                            onStateChanged(null, true, "Ultrawide camera disconnected")
                        }
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        runCatching { camera.close() }
                        if (cameraDevice === camera) {
                            cameraDevice = null
                        }
                        Log.w(TAG, "Camera2 ID=$candidateId onError=$error — trying fallback")
                        if (gen == openGeneration.get() && isActive.get()) {
                            openCameraWithFallback(probeIds, index + 1, textureView, surfaceTexture, gen)
                        }
                    }
                },
                handler
            )
        } catch (e: CameraAccessException) {
            Log.w(TAG, "openCamera($candidateId) threw CameraAccessException: ${e.message}")
            openCameraWithFallback(probeIds, index + 1, textureView, surfaceTexture, gen)
        } catch (e: SecurityException) {
            Log.w(TAG, "openCamera($candidateId) threw SecurityException: ${e.message}")
            isActive.set(false)
            activeCameraId = null
            onStateChanged(null, true, "Camera permission required")
        } catch (t: Throwable) {
            Log.w(TAG, "openCamera($candidateId) threw ${t.javaClass.simpleName}: ${t.message}")
            openCameraWithFallback(probeIds, index + 1, textureView, surfaceTexture, gen)
        }
    }

    @Suppress("DEPRECATION")
    private fun createCaptureSession(
        camera: CameraDevice,
        surfaceTexture: SurfaceTexture,
        chosenPreview: Size,
        chosenJpeg: Size,
        gen: Int
    ) {
        val handler = cameraHandler ?: return
        try {
            surfaceTexture.setDefaultBufferSize(chosenPreview.width, chosenPreview.height)
            val prevSurface = Surface(surfaceTexture)
            previewSurface = prevSurface

            val reader = ImageReader.newInstance(
                chosenJpeg.width,
                chosenJpeg.height,
                ImageFormat.JPEG,
                2
            ).apply {
                setOnImageAvailableListener({ ir ->
                    val image = runCatching { ir.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
                    val callback = pendingCaptureCallback
                    pendingCaptureCallback = null
                    try {
                        val buffer = image.planes[0].buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        callback?.invoke(Result.success(bytes))
                    } catch (t: Throwable) {
                        callback?.invoke(Result.failure(t))
                    } finally {
                        image.close()
                    }
                }, handler)
            }
            imageReader = reader

            val reqBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(prevSurface)
                set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                // Always skip AF on Galaxy A30's fixed-focus 5MP ultrawide lens
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
            }
            previewRequestBuilder = reqBuilder

            camera.createCaptureSession(
                listOf(prevSurface, reader.surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        if (gen != openGeneration.get() || !isActive.get() || cameraDevice == null) {
                            runCatching { session.close() }
                            return
                        }
                        captureSession = session
                        runCatching {
                            session.setRepeatingRequest(reqBuilder.build(), null, handler)
                        }
                        onStateChanged(activeCameraId, isFixedFocusSensor, null)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        runCatching { session.close() }
                        if (gen == openGeneration.get() && isActive.get()) {
                            onStateChanged(null, isFixedFocusSensor, "Ultrawide preview session failed")
                        }
                    }
                },
                handler
            )
        } catch (t: Throwable) {
            Log.w(TAG, "createCaptureSession failed: ${t.message}")
            if (gen == openGeneration.get() && isActive.get()) {
                onStateChanged(null, isFixedFocusSensor, "Ultrawide session error: ${t.localizedMessage ?: "HAL"}")
            }
        }
    }

    /**
     * Captures a full-resolution JPEG frame directly via ImageReader, skipping AF triggers
     * so fixed-focus ultrawide lenses fire with zero focus stall.
     */
    fun captureJpeg(
        exposureCompensationSteps: Int = 0,
        onResult: (Result<ByteArray>) -> Unit
    ) {
        val device = cameraDevice
        val session = captureSession
        val reader = imageReader
        val handler = cameraHandler

        if (!isActive.get() || device == null || session == null || reader == null || handler == null) {
            onResult(Result.failure(IllegalStateException("Ultrawide Camera2 session not ready")))
            return
        }

        if (pendingCaptureCallback != null) {
            onResult(Result.failure(IllegalStateException("Ultrawide shutter busy")))
            return
        }

        pendingCaptureCallback = onResult

        handler.post {
            try {
                val stillBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).apply {
                    addTarget(reader.surface)
                    set(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_AUTO)
                    set(CaptureRequest.CONTROL_AE_MODE, mapAeFlashMode(currentFlashState))
                    // Fixed-focus 5MP ultrawide: never request AF trigger
                    set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_OFF)
                    if (exposureCompensationSteps != 0) {
                        set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, exposureCompensationSteps)
                    }
                    set(CaptureRequest.JPEG_QUALITY, 92.toByte())
                    set(CaptureRequest.JPEG_ORIENTATION, computeJpegOrientation())
                }

                session.capture(
                    stillBuilder.build(),
                    object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            result: TotalCaptureResult
                        ) {
                            // ImageReader listener delivers JPEG bytes asynchronously
                        }

                        override fun onCaptureFailed(
                            session: CameraCaptureSession,
                            request: CaptureRequest,
                            failure: android.hardware.camera2.CaptureFailure
                        ) {
                            val cb = pendingCaptureCallback
                            pendingCaptureCallback = null
                            cb?.invoke(Result.failure(IllegalStateException("Capture failed (reason=${failure.reason})")))
                        }
                    },
                    handler
                )
            } catch (t: Throwable) {
                val cb = pendingCaptureCallback
                pendingCaptureCallback = null
                cb?.invoke(Result.failure(t))
            }
        }
    }

    private fun mapAeFlashMode(flash: FlashState): Int = when (flash) {
        FlashState.OFF -> CaptureRequest.CONTROL_AE_MODE_ON
        FlashState.AUTO -> CaptureRequest.CONTROL_AE_MODE_ON_AUTO_FLASH
        FlashState.ON -> CaptureRequest.CONTROL_AE_MODE_ON_ALWAYS_FLASH
    }

    @Suppress("DEPRECATION")
    private fun computeJpegOrientation(): Int {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val displayRotation = wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val deviceDegrees = when (displayRotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return (sensorOrientation - deviceDegrees + 360) % 360
    }

    @Suppress("DEPRECATION")
    private fun configureTransform(textureView: TextureView, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0) return
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val rotation = wm?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        val isLandscape = rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270

        val bufW = (if (isLandscape) previewSize.width else previewSize.height).toFloat()
        val bufH = (if (isLandscape) previewSize.height else previewSize.width).toFloat()
        val viewRatio = viewWidth.toFloat() / viewHeight.toFloat()
        val bufRatio = bufW / bufH.coerceAtLeast(1f)

        val scaleX: Float
        val scaleY: Float
        if (bufRatio > viewRatio) {
            scaleX = bufRatio / viewRatio
            scaleY = 1f
        } else {
            scaleX = 1f
            scaleY = viewRatio / bufRatio
        }

        val matrix = Matrix().apply {
            setScale(scaleX, scaleY, viewWidth / 2f, viewHeight / 2f)
            if (rotation == Surface.ROTATION_180) {
                postRotate(180f, viewWidth / 2f, viewHeight / 2f)
            }
        }
        textureView.setTransform(matrix)
    }

    private fun chooseOptimalPreviewSize(sizes: Array<out Size>, targetW: Int, targetH: Int): Size {
        if (sizes.isEmpty()) return Size(1280, 960)
        val fourByThree = sizes.filter {
            val ratio = it.width.toFloat() / it.height.coerceAtLeast(1).toFloat()
            abs(ratio - (4f / 3f)) < 0.08f && it.width <= 1920 && it.height <= 1440
        }
        val pool = fourByThree.ifEmpty { sizes.filter { it.width <= 1920 && it.height <= 1440 } }
            .ifEmpty { sizes.toList() }

        val targetArea = targetW.toLong() * targetH.toLong()
        return pool.minByOrNull { abs(it.width.toLong() * it.height.toLong() - targetArea) }
            ?: pool.first()
    }

    private fun closeResourcesOnly() {
        val pending = pendingCaptureCallback
        pendingCaptureCallback = null
        pending?.invoke(Result.failure(InterruptedException("Ultrawide session closed")))

        runCatching { captureSession?.stopRepeating() }
        runCatching { captureSession?.close() }
        captureSession = null

        runCatching { cameraDevice?.close() }
        cameraDevice = null

        runCatching { imageReader?.close() }
        imageReader = null

        runCatching { previewSurface?.release() }
        previewSurface = null

        previewRequestBuilder = null
        activeCameraId = null
    }

    fun stop() {
        openGeneration.incrementAndGet()
        isActive.set(false)
        closeResourcesOnly()
        boundTextureView?.surfaceTextureListener = null
        boundTextureView?.setLayerType(View.LAYER_TYPE_NONE, null)
        boundTextureView = null
    }

    fun release() {
        stop()
        cameraThread?.quitSafely()
        cameraThread = null
        cameraHandler = null
    }
}
