package com.tricampro.camera.camera

import android.content.Context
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

data class RearLensDescriptor(
    val cameraId: String,
    val focalLengthMm: Float,
    val intrinsicZoomRatio: Float,
    val isLogicalMultiCam: Boolean,
    val isFixedFocus: Boolean,
    val physicalSubIds: Set<String>,
    val cameraInfo: CameraInfo?
)

data class ResolvedLensSelection(
    val selector: CameraSelector,
    val cameraId: String,
    val initialZoomRatio: Float,
    val usingPhysicalUltrawide: Boolean,
    val isFixedFocus: Boolean
)

/**
 * Discovers real physical rear lenses via direct CameraManager.cameraIdList scanning AND explicit
 * probing of known Samsung Exynos 7904 secondary rear ultrawide Camera2 IDs ("2", "50", "51"),
 * because Samsung firmware hides secondary physical rear sensors from ProcessCameraProvider.availableCameraInfos.
 * Also detects fixed-focus sensors (such as Galaxy A30's 5MP f/2.2 12mm ultrawide) so tap-to-focus
 * metering is safely skipped.
 */
class LensManager(private val context: Context) {

    private companion object {
        const val TAG = "TriCamLensManager"
        val SAMSUNG_ULTRAWIDE_PROBE_IDS = listOf("2", "50", "51")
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

        // Explicitly combine CameraManager.cameraIdList + Samsung known hidden ultrawide IDs + CameraX IDs
        val probedIds = LinkedHashSet<String>()
        runCatching { cameraManager?.cameraIdList?.let { probedIds.addAll(it) } }
        probedIds.addAll(SAMSUNG_ULTRAWIDE_PROBE_IDS)
        probedIds.addAll(cameraXInfoById.keys)

        val discovered = mutableListOf<RearLensDescriptor>()

        for (id in probedIds) {
            val chars = runCatching { cameraManager?.getCameraCharacteristics(id) }.getOrNull()
            val cInfo = cameraXInfoById[id]
            val c2Info = cInfo?.let { runCatching { Camera2CameraInfo.from(it) }.getOrNull() }

            // Skip IDs that neither respond to CameraManager nor appear in CameraX
            if (chars == null && c2Info == null) continue

            val facing = chars?.get(CameraCharacteristics.LENS_FACING)
                ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                ?: continue
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue

            val focalLengths = chars?.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
                ?: c2Info?.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)
            val minFocal = focalLengths?.minOrNull() ?: Float.MAX_VALUE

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
                focalLengthMm = if (minFocal == Float.MAX_VALUE) 4.0f else minFocal,
                intrinsicZoomRatio = intrinsicZoom,
                isLogicalMultiCam = isLogical,
                isFixedFocus = fixedFocus,
                physicalSubIds = physicalIds,
                cameraInfo = cInfo
            )
        }

        Log.d(
            TAG,
            "Probed IDs=${probedIds.toList()} | Rear lenses=" + discovered.joinToString {
                "id=${it.cameraId}(focal=${it.focalLengthMm}mm, zoom=${it.intrinsicZoomRatio}, ff=${it.isFixedFocus}, cx=${it.cameraInfo != null}, logical=${it.isLogicalMultiCam})"
            }
        )
        return discovered to probedIds.toList()
    }

    /**
     * Picks the physical 1.0x main rear camera (prefers Camera ID "0", otherwise longest focal length).
     */
    private fun findMainRearLens(lenses: List<RearLensDescriptor>): RearLensDescriptor? {
        val bindable = lenses.filter { it.cameraInfo != null }
        val pool = bindable.ifEmpty { lenses }
        return pool.firstOrNull { it.cameraId == "0" }
            ?: pool.maxByOrNull { it.focalLengthMm }
    }

    /**
     * Finds any real secondary rear ultrawide camera (e.g., Galaxy A30 Camera ID "2", "50", or "51"
     * with ~1.7mm–2.2mm focal length / 12mm–13mm 35mm-equiv vs ~3.9mm / 26mm main lens).
     * Even if CameraX's availableCameraInfos omits the Samsung hidden ID, we still return it
     * with an exact Camera2-ID filter so 0.5x stays unlocked and attempts direct binding.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun findPhysicalUltrawide(
        provider: ProcessCameraProvider,
        lenses: List<RearLensDescriptor>,
        main: RearLensDescriptor?
    ): Pair<RearLensDescriptor, CameraSelector>? {
        if (main == null) return null

        val secondaryRearCandidates = lenses
            .filter { it.cameraId != main.cameraId }
            .filter { cand ->
                val shorterThanMain = cand.focalLengthMm < main.focalLengthMm * 0.82f
                val ultrawideFocalRange = cand.focalLengthMm in 1.0f..2.6f
                val lowIntrinsicZoom = cand.intrinsicZoomRatio < 0.85f
                val knownSamsungWide = cand.cameraId in SAMSUNG_ULTRAWIDE_PROBE_IDS &&
                    cand.focalLengthMm <= main.focalLengthMm
                shorterThanMain || ultrawideFocalRange || lowIntrinsicZoom || knownSamsungWide
            }
            .sortedWith(
                compareBy<RearLensDescriptor> { it.cameraInfo == null }
                    .thenBy { it.focalLengthMm }
            )

        // 1. Prefer a candidate directly confirmed by CameraX hasCamera()
        for (candidate in secondaryRearCandidates) {
            val strictSelector = buildExactSelectorForCameraId(candidate.cameraId)
            if (runCatching { provider.hasCamera(strictSelector) }.getOrDefault(false)) {
                return candidate to strictSelector
            }
        }

        // 2. Next, check if a logical multi-camera exposes the physical ultrawide sub-ID with minZoom < 0.85x
        val firstCmCandidate = secondaryRearCandidates.firstOrNull()
        if (firstCmCandidate != null) {
            val logicalOwner = lenses.firstOrNull {
                it.isLogicalMultiCam &&
                    it.cameraInfo != null &&
                    it.physicalSubIds.contains(firstCmCandidate.cameraId) &&
                    (it.cameraInfo.zoomState.value?.minZoomRatio ?: 1.0f) < 0.85f
            }
            if (logicalOwner != null) {
                return firstCmCandidate.copy(cameraInfo = logicalOwner.cameraInfo) to
                    buildExactSelectorForCameraId(logicalOwner.cameraId)
            }

            // 3. Direct bind attempt for hidden Samsung Camera2 ID ("2", "50", "51") discovered via CameraManager
            return firstCmCandidate to buildExactSelectorForCameraId(firstCmCandidate.cameraId)
        }

        // 4. Final fallback: logical main camera natively exposing hardware minZoomRatio < 0.85x
        val minHwZoom = main.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1.0f
        if (main.isLogicalMultiCam && minHwZoom < 0.85f) {
            return main to buildExactSelectorForCameraId(main.cameraId)
        }

        return null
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
     * Returns a ResolvedLensSelection ONLY if CameraX itself exposes and can bind a secondary
     * rear ultrawide lens (or logical multi-cam with minZoom < 0.85x). Returns null on devices
     * like Samsung Galaxy A30 where firmware hides Camera ID "2" from CameraX so the caller can
     * immediately switch to DirectUltrawideCamera2Controller.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    fun findCameraXExposedUltrawide(provider: ProcessCameraProvider): ResolvedLensSelection? {
        val (rearLenses, _) = discoverRearLenses(provider)
        val main = findMainRearLens(rearLenses) ?: return null

        val secondaryCandidates = rearLenses
            .filter { it.cameraId != main.cameraId }
            .filter { cand ->
                val shorterThanMain = cand.focalLengthMm < main.focalLengthMm * 0.82f
                val ultrawideFocalRange = cand.focalLengthMm in 1.0f..2.6f
                val lowIntrinsicZoom = cand.intrinsicZoomRatio < 0.85f
                val knownSamsungWide = cand.cameraId in SAMSUNG_ULTRAWIDE_PROBE_IDS &&
                    cand.focalLengthMm <= main.focalLengthMm
                shorterThanMain || ultrawideFocalRange || lowIntrinsicZoom || knownSamsungWide
            }
            .sortedWith(compareBy<RearLensDescriptor> { it.cameraInfo == null }.thenBy { it.focalLengthMm })

        for (candidate in secondaryCandidates) {
            val strictSelector = buildExactSelectorForCameraId(candidate.cameraId)
            if (runCatching { provider.hasCamera(strictSelector) }.getOrDefault(false)) {
                return ResolvedLensSelection(
                    selector = strictSelector,
                    cameraId = candidate.cameraId,
                    initialZoomRatio = 1.0f,
                    usingPhysicalUltrawide = true,
                    isFixedFocus = candidate.isFixedFocus
                )
            }
        }

        // Check logical multi-camera wrapping an ultrawide sub-sensor with hardware minZoom < 0.85x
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
            val ultra = findPhysicalUltrawide(provider, rearLenses, main)
            if (ultra != null) {
                val (desc, selector) = ultra
                val isDedicatedPhysical = desc.cameraId != main?.cameraId
                val zoomRatio = if (isDedicatedPhysical) {
                    1.0f
                } else {
                    (desc.cameraInfo?.zoomState?.value?.minZoomRatio ?: 0.5f).coerceAtMost(1.0f)
                }
                return ResolvedLensSelection(
                    selector = selector,
                    cameraId = desc.cameraId,
                    initialZoomRatio = zoomRatio,
                    usingPhysicalUltrawide = true,
                    isFixedFocus = desc.isFixedFocus
                )
            }
        }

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
        val ultra = findPhysicalUltrawide(provider, rearLenses, main)?.first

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

        val maxZoom = (activeCameraInfo.zoomState.value?.maxZoomRatio ?: 8.0f).coerceAtLeast(8.0f)

        return HardwareCapabilitiesInfo(
            hardwareLevelLabel = levelLabel,
            hasPhysicalUltrawide = ultra != null,
            ultrawideCameraId = ultra?.cameraId,
            ultrawideFocalMm = ultra?.focalLengthMm,
            ultrawideIsFixedFocus = ultra?.isFixedFocus ?: true,
            activeCameraIsFixedFocus = activeFixedFocus,
            mainCameraId = main?.cameraId ?: c2Info?.cameraId ?: "0",
            mainFocalMm = main?.focalLengthMm,
            detectedRearCameraIds = rearLenses.map { it.cameraId },
            probedCameraIds = probedIds,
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
