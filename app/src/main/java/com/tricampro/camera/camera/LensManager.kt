package com.tricampro.camera.camera

import android.content.Context
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Log
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.CameraInfo
import androidx.camera.core.CameraSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.Recorder
import com.tricampro.camera.model.HardwareCapabilitiesInfo
import com.tricampro.camera.model.LensOption
import java.util.Locale

data class RearLensDescriptor(
    val cameraId: String,
    val focalLengthMm: Float,
    val pixelWidth: Int,
    val pixelHeight: Int,
    val totalPixels: Long,
    val intrinsicZoomRatio: Float,
    val isLogicalMultiCam: Boolean,
    val isFixedFocus: Boolean,
    val physicalSubIds: Set<String>,
    val cameraInfo: CameraInfo?
) {
    val resolutionLabel: String
        get() = if (pixelWidth > 0 && pixelHeight > 0) "${pixelWidth}x${pixelHeight}" else "?x?"

    val shortSummary: String
        get() = String.format(Locale.US, "ID%s:%s(%.1fmm)", cameraId, resolutionLabel, focalLengthMm)
}

data class ResolvedLensSelection(
    val selector: CameraSelector,
    val cameraId: String,
    val initialZoomRatio: Float,
    val usingPhysicalUltrawide: Boolean,
    val isFixedFocus: Boolean
)

/**
 * Discovers real physical rear lenses on Samsung Galaxy A30 (Exynos 7904) by scanning
 * CameraManager.cameraIdList AND explicitly probing IDs "0" through "10" (plus "50", "51").
 *
 * Strictly assigns lenses by SENSOR_INFO_PIXEL_ARRAY_SIZE and LENS_INFO_AVAILABLE_FOCAL_LENGTHS:
 * - Main 1.0x (and 2x/5x/8x): Largest pixel count / longest focal length (~16MP 4608x3456, ~3.9mm).
 * - Ultrawide 0.5x: Smaller pixel count / shorter focal length (~5MP 2576x1932, ~1.8mm).
 */
class LensManager(private val context: Context) {

    private companion object {
        const val TAG = "TriCamLensManager"
        val NUMERIC_PROBE_IDS = (0..10).map { it.toString() }
        val SAMSUNG_EXTRA_IDS = listOf("50", "51")
    }

    private fun checkIsFixedFocus(
        chars: CameraCharacteristics?,
        c2Info: Camera2CameraInfo?
    ): Boolean {
        val minFocusDist = chars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
            ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE)
        if (minFocusDist != null && minFocusDist == 0f) return true

        val afModes = chars?.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
            ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
        if (afModes != null && afModes.isNotEmpty()) {
            return afModes.all { it == CameraCharacteristics.CONTROL_AF_MODE_OFF }
        }
        return false
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun discoverRearLenses(provider: ProcessCameraProvider): Pair<List<RearLensDescriptor>, List<String>> {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

        // Map CameraX-exposed CameraInfos by their Camera2 cameraId
        val cameraXInfoById = mutableMapOf<String, CameraInfo>()
        for (info in provider.availableCameraInfos) {
            runCatching {
                val c2 = Camera2CameraInfo.from(info)
                cameraXInfoById[c2.cameraId] = info
            }
        }

        // Scan CameraManager.cameraIdList + IDs "0".."10" + Samsung extra IDs + CameraX IDs
        val probedIds = LinkedHashSet<String>()
        runCatching { cameraManager?.cameraIdList?.let { probedIds.addAll(it) } }
        probedIds.addAll(NUMERIC_PROBE_IDS)
        probedIds.addAll(SAMSUNG_EXTRA_IDS)
        probedIds.addAll(cameraXInfoById.keys)

        val discovered = mutableListOf<RearLensDescriptor>()

        for (id in probedIds) {
            val chars = try {
                cameraManager?.getCameraCharacteristics(id)
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: CameraAccessException) {
                null
            } catch (_: Throwable) {
                null
            }
            val cInfo = cameraXInfoById[id]
            val c2Info = cInfo?.let { runCatching { Camera2CameraInfo.from(it) }.getOrNull() }

            if (chars == null && c2Info == null) continue

            val facing = chars?.get(CameraCharacteristics.LENS_FACING)
                ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                ?: continue
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

            val focalLengths = chars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val firstFocal = focalLengths?.firstOrNull() ?: 0f

            val pixelArray = chars?.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
                ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)
            val pxW = pixelArray?.width ?: 0
            val pxH = pixelArray?.height ?: 0
            val totalPx = pxW.toLong() * pxH.toLong()

            val caps = chars?.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)
                ?: IntArray(0)
            val isLogical = caps.contains(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA
            )
            val physicalIds = runCatching {
                chars?.physicalCameraIds.orEmpty()
            }.getOrDefault(emptySet())

            val intrinsicZoom = cInfo?.let {
                runCatching { it.intrinsicZoomRatio }.getOrDefault(1.0f)
            } ?: 1.0f

            val fixedFocus = checkIsFixedFocus(chars, c2Info)

            discovered += RearLensDescriptor(
                cameraId = id,
                focalLengthMm = firstFocal,
                pixelWidth = pxW,
                pixelHeight = pxH,
                totalPixels = totalPx,
                intrinsicZoomRatio = intrinsicZoom,
                isLogicalMultiCam = isLogical,
                isFixedFocus = fixedFocus,
                physicalSubIds = physicalIds,
                cameraInfo = cInfo
            )
        }

        Log.d(
            TAG,
            "Rear lenses (${discovered.size}): " + discovered.joinToString(" | ") {
                "${it.shortSummary}, px=${it.totalPixels}, ff=${it.isFixedFocus}, cx=${it.cameraInfo != null}, logical=${it.isLogicalMultiCam}"
            }
        )
        return discovered to probedIds.toList()
    }

    /**
     * Picks the Main 1.0x rear camera strictly by largest pixel count, then longest focal length
     * (Galaxy A30: 16MP ~4608x3456, ~3.9mm). Never blindly assumes ID "0".
     */
    private fun findMainRearLens(lenses: List<RearLensDescriptor>): RearLensDescriptor? {
        val bindable = lenses.filter { it.cameraInfo != null }
        val pool = bindable.ifEmpty { lenses }
        return pool.maxWithOrNull(
            compareBy<RearLensDescriptor> { it.totalPixels }
                .thenBy { it.focalLengthMm }
        )
    }

    /**
     * Picks the Ultrawide 0.5x rear camera strictly by smaller pixel count / shorter focal length
     * than the Main 1.0x camera (Galaxy A30: 5MP ~2576x1932, ~1.8mm).
     */
    private fun findUltrawideRearLens(
        lenses: List<RearLensDescriptor>,
        main: RearLensDescriptor?
    ): RearLensDescriptor? {
        if (main == null) return null
        val others = lenses.filter { it.cameraId != main.cameraId }
        if (others.isEmpty()) return null

        // Prefer clearly smaller resolution or shorter focal length than main
        val trueWide = others.filter { cand ->
            val smallerSensor = main.totalPixels > 0L && cand.totalPixels in 1L until main.totalPixels
            val shorterFocal = main.focalLengthMm > 0f && cand.focalLengthMm > 0f &&
                cand.focalLengthMm < main.focalLengthMm * 0.85f
            val wideFocalRange = cand.focalLengthMm in 1.0f..2.6f
            smallerSensor || shorterFocal || wideFocalRange
        }

        val candidates = trueWide.ifEmpty { others }
        return candidates.minWithOrNull(
            compareBy<RearLensDescriptor> { if (it.totalPixels > 0L) it.totalPixels else Long.MAX_VALUE }
                .thenBy { if (it.focalLengthMm > 0f) it.focalLengthMm else Float.MAX_VALUE }
        )
    }

    fun formatRearSummary(lenses: List<RearLensDescriptor>): String {
        if (lenses.isEmpty()) return "None"
        return lenses.sortedByDescending { it.totalPixels }.joinToString(", ") { it.shortSummary }
    }

    /**
     * Returns an ordered list of Camera2 IDs to probe for direct 0.5x ultrawide opening,
     * sorted smallest-pixel-count / shortest-focal-length first, strictly excluding the Main 1.0x ID.
     */
    fun getUltrawideProbeOrder(provider: ProcessCameraProvider): Pair<List<String>, String> {
        val (rearLenses, _) = discoverRearLenses(provider)
        val main = findMainRearLens(rearLenses)
        val mainId = main?.cameraId
        val summary = formatRearSummary(rearLenses)

        val orderedIds = LinkedHashSet<String>()

        // 1. Discovered secondary rear cameras sorted by smallest sensor / shortest focal length first
        val secondarySorted = rearLenses
            .filter { it.cameraId != mainId }
            .sortedWith(
                compareBy<RearLensDescriptor> { if (it.totalPixels > 0L) it.totalPixels else Long.MAX_VALUE }
                    .thenBy { if (it.focalLengthMm > 0f) it.focalLengthMm else Float.MAX_VALUE }
            )
        for (cand in secondarySorted) {
            orderedIds.add(cand.cameraId)
        }

        // 2. Explicitly append known Samsung Exynos secondary IDs (excluding mainId)
        for (fallbackId in listOf("2", "3", "4", "50", "51")) {
            if (fallbackId != mainId) {
                orderedIds.add(fallbackId)
            }
        }

        return orderedIds.toList() to summary
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun buildExactSelectorForCameraId(targetId: String): CameraSelector {
        return CameraSelector.Builder()
            .addCameraFilter { infos ->
                infos.filter { info ->
                    runCatching {
                        Camera2CameraInfo.from(info).cameraId == targetId
                    }.getOrDefault(false)
                }
            }
            .build()
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun buildMainSelector(targetId: String): CameraSelector {
        return CameraSelector.Builder()
            .addCameraFilter { infos ->
                infos.filter { info ->
                    runCatching {
                        Camera2CameraInfo.from(info).cameraId == targetId
                    }.getOrDefault(false)
                }.ifEmpty { infos }
            }
            .build()
    }

    /**
     * Returns a ResolvedLensSelection ONLY if CameraX itself exposes and can bind the identified
     * smaller/shorter-focal ultrawide rear camera (or a logical multi-cam with minZoom < 0.85x).
     * Never returns the Main 1.0x single-sensor lens.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun findCameraXExposedUltrawide(provider: ProcessCameraProvider): ResolvedLensSelection? {
        val (rearLenses, _) = discoverRearLenses(provider)
        val main = findMainRearLens(rearLenses) ?: return null
        val wide = findUltrawideRearLens(rearLenses, main)

        if (wide != null && wide.cameraInfo != null) {
            val strictSelector = buildExactSelectorForCameraId(wide.cameraId)
            if (runCatching { provider.hasCamera(strictSelector) }.getOrDefault(false)) {
                return ResolvedLensSelection(
                    selector = strictSelector,
                    cameraId = wide.cameraId,
                    initialZoomRatio = 1.0f,
                    usingPhysicalUltrawide = true,
                    isFixedFocus = wide.isFixedFocus
                )
            }
        }

        // Check logical multi-camera with hardware minZoom < 0.85x
        val logicalWide = rearLenses.firstOrNull {
            it.isLogicalMultiCam &&
                it.cameraInfo != null &&
                (it.cameraInfo.zoomState.value?.minZoomRatio ?: 1.0f) < 0.85f
        }
        if (logicalWide != null) {
            val minHw = (logicalWide.cameraInfo?.zoomState?.value?.minZoomRatio ?: 0.5f).coerceAtMost(1.0f)
            return ResolvedLensSelection(
                selector = buildExactSelectorForCameraId(logicalWide.cameraId),
                cameraId = logicalWide.cameraId,
                initialZoomRatio = minHw,
                usingPhysicalUltrawide = true,
                isFixedFocus = logicalWide.isFixedFocus
            )
        }

        return null
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun resolveLens(
        provider: ProcessCameraProvider,
        targetLens: LensOption,
        isFrontCamera: Boolean
    ): ResolvedLensSelection {
        if (isFrontCamera) {
            return ResolvedLensSelection(
                selector = CameraSelector.DEFAULT_FRONT_CAMERA,
                cameraId = "1",
                initialZoomRatio = 1.0f,
                usingPhysicalUltrawide = false,
                isFixedFocus = false
            )
        }

        val (rearLenses, _) = discoverRearLenses(provider)
        val main = findMainRearLens(rearLenses)

        if (targetLens == LensOption.ULTRAWIDE) {
            val cxWide = findCameraXExposedUltrawide(provider)
            if (cxWide != null) return cxWide
        }

        // Strictly bind 1.0x, 2x, 5x, and 8x to the highest-resolution / longest-focal rear lens
        val mainSelector = if (main != null) {
            buildMainSelector(main.cameraId)
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        return ResolvedLensSelection(
            selector = mainSelector,
            cameraId = main?.cameraId ?: "0",
            initialZoomRatio = if (targetLens == LensOption.ULTRAWIDE) 1.0f else targetLens.zoomRatio.coerceAtLeast(1.0f),
            usingPhysicalUltrawide = false,
            isFixedFocus = main?.isFixedFocus ?: false
        )
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun inspectCapabilities(
        provider: ProcessCameraProvider,
        activeCameraInfo: CameraInfo
    ): HardwareCapabilitiesInfo {
        val (rearLenses, probedIds) = discoverRearLenses(provider)
        val main = findMainRearLens(rearLenses)
        val ultra = findUltrawideRearLens(rearLenses, main)
        val summary = formatRearSummary(rearLenses)

        val c2Info = runCatching { Camera2CameraInfo.from(activeCameraInfo) }.getOrNull()
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val activeChars = c2Info?.cameraId?.let { id ->
            runCatching { cameraManager?.getCameraCharacteristics(id) }.getOrNull()
        }
        val activeFixedFocus = checkIsFixedFocus(activeChars, c2Info)

        val hwLevel = c2Info?.getCameraCharacteristic(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)
        val levelLabel = when (hwLevel) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED (Exynos HAL)"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            else -> "LIMITED"
        }

        val caps = c2Info?.getCameraCharacteristic(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
        ) ?: IntArray(0)
        val supportsManualSensor = caps.contains(
            CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
        )

        val expTimeRange: Range<Long>? = c2Info?.getCameraCharacteristic(
            CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE
        )
        val isoRange: Range<Int>? = c2Info?.getCameraCharacteristic(
            CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE
        )

        val expState = activeCameraInfo.exposureState
        val evRange = expState.exposureCompensationRange
        val evStep = expState.exposureCompensationStep.toFloat()

        val videoCaps = Recorder.getVideoCapabilities(activeCameraInfo)
        val supportsVideoStab = videoCaps.isStabilizationSupported
        val supportsPreviewStab = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val modes = c2Info?.getCameraCharacteristic(
                CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
            )
            modes?.contains(CameraCharacteristics.CONTROL_VIDEO_STABILIZATION_MODE_PREVIEW_STABILIZATION) == true
        } else {
            false
        }

        val rawMaxZoom = activeCameraInfo.zoomState.value?.maxZoomRatio
        val maxZoom = if (rawMaxZoom != null && rawMaxZoom > 1.0f) rawMaxZoom else 8.0f

        return HardwareCapabilitiesInfo(
            hardwareLevelLabel = levelLabel,
            hasPhysicalUltrawide = ultra != null,
            ultrawideCameraId = ultra?.cameraId,
            ultrawideFocalMm = ultra?.focalLengthMm,
            ultrawidePixelSize = ultra?.resolutionLabel,
            ultrawideIsFixedFocus = ultra?.isFixedFocus ?: true,
            activeCameraIsFixedFocus = activeFixedFocus,
            mainCameraId = main?.cameraId ?: c2Info?.cameraId ?: "0",
            mainFocalMm = main?.focalLengthMm,
            mainPixelSize = main?.resolutionLabel,
            detectedRearCameraIds = rearLenses.map { it.cameraId },
            probedCameraIds = probedIds,
            rearCameraSummary = summary,
            supportsManualSensor = supportsManualSensor && expTimeRange != null && isoRange != null,
            exposureTimeRangeNs = (expTimeRange?.lower ?: 100_000L)..(expTimeRange?.upper ?: 1_000_000_000L),
            isoRange = (isoRange?.lower ?: 100)..(isoRange?.upper ?: 3200),
            exposureCompRange = evRange.lower..evRange.upper,
            exposureCompStep = if (evStep > 0f) evStep else 0.5f,
            supportsVideoStabilization = supportsVideoStab,
            supportsPreviewStabilization = supportsPreviewStab,
            maxDigitalZoom = maxZoom
        )
    }
}
