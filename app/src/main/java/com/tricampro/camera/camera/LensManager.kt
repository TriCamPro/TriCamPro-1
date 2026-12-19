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
    val physicalSubIds: Set<String>,
    val cameraInfo: CameraInfo?
)

data class ResolvedLensSelection(
    val selector: CameraSelector,
    val cameraId: String,
    val initialZoomRatio: Float,
    val usingPhysicalUltrawide: Boolean
)

/**
 * Discovers real physical rear lenses via CameraManager.cameraIdList + CameraCharacteristics
 * and Camera2CameraInfo—including Samsung secondary physical cameras (such as Camera ID "2"
 * on Galaxy A30 or any rear lens with a shorter focal length than the main 1.0x sensor).
 * Zero fake zoom-out or optical warp simulation is ever applied.
 */
class LensManager(private val context: Context) {

    private companion object {
        const val TAG = "TriCamLensManager"
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun discoverRearLenses(provider: ProcessCameraProvider): List<RearLensDescriptor> {
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager

        // Map CameraX-exposed CameraInfos by their Camera2 cameraId
        val cameraXInfoById = mutableMapOf<String, CameraInfo>()
        for (info in provider.availableCameraInfos) {
            runCatching {
                val c2 = Camera2CameraInfo.from(info)
                cameraXInfoById[c2.cameraId] = info
            }
        }

        // Collect all camera IDs reported by CameraManager.cameraIdList
        val allIds = runCatching { cameraManager?.cameraIdList?.toList().orEmpty() }
            .getOrDefault(emptyList())
            .ifEmpty { cameraXInfoById.keys.toList() }

        val discovered = mutableListOf<RearLensDescriptor>()

        for (id in allIds) {
            val chars = runCatching { cameraManager?.getCameraCharacteristics(id) }.getOrNull()
            val cInfo = cameraXInfoById[id]
            val c2Info = cInfo?.let { runCatching { Camera2CameraInfo.from(it) }.getOrNull() }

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

            discovered += RearLensDescriptor(
                cameraId = id,
                focalLengthMm = if (minFocal == Float.MAX_VALUE) 4.0f else minFocal,
                intrinsicZoomRatio = intrinsicZoom,
                isLogicalMultiCam = isLogical,
                physicalSubIds = physicalIds,
                cameraInfo = cInfo
            )
        }

        // Also ensure any rear camera only exposed via CameraX is included
        for ((id, info) in cameraXInfoById) {
            if (discovered.any { it.cameraId == id }) continue
            val c2 = runCatching { Camera2CameraInfo.from(info) }.getOrNull() ?: continue
            val facing = c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
            if (facing != CameraCharacteristics.LENS_FACING_BACK) continue
            val minFocal = c2.getCameraCharacteristic(
                CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
            )?.minOrNull() ?: 4.0f
            val intrinsicZoom = runCatching { info.intrinsicZoomRatio }.getOrDefault(1.0f)
            discovered += RearLensDescriptor(
                cameraId = id,
                focalLengthMm = minFocal,
                intrinsicZoomRatio = intrinsicZoom,
                isLogicalMultiCam = false,
                physicalSubIds = emptySet(),
                cameraInfo = info
            )
        }

        Log.d(
            TAG,
            "Discovered rear lenses: " + discovered.joinToString {
                "id=${it.cameraId}(focal=${it.focalLengthMm}mm, zoom=${it.intrinsicZoomRatio}, cx=${it.cameraInfo != null}, logical=${it.isLogicalMultiCam})"
            }
        )
        return discovered
    }

    /**
     * Picks the physical 1.0x main rear camera (prefers Camera ID "0", otherwise longest non-tele focal length).
     */
    private fun findMainRearLens(lenses: List<RearLensDescriptor>): RearLensDescriptor? {
        val bindable = lenses.filter { it.cameraInfo != null }
        val pool = bindable.ifEmpty { lenses }
        return pool.firstOrNull { it.cameraId == "0" }
            ?: pool.maxByOrNull { it.focalLengthMm }
    }

    /**
     * Finds a real bindable physical ultrawide rear camera (e.g., Samsung Galaxy A30 Camera ID "2"
     * or any rear lens with a significantly shorter focal length than the main 1.0x lens).
     * Returns null when no physical ultrawide lens can be bound directly via CameraX.
     */
    @OptIn(ExperimentalCamera2Interop::class)
    private fun findPhysicalUltrawide(
        provider: ProcessCameraProvider,
        lenses: List<RearLensDescriptor>,
        main: RearLensDescriptor?
    ): Pair<RearLensDescriptor, CameraSelector>? {
        if (main == null) return null

        // 1. Prefer an independent bindable CameraX CameraInfo with shorter focal length or intrinsic zoom < 0.85
        val bindableCandidates = lenses
            .filter { it.cameraInfo != null && it.cameraId != main.cameraId }
            .filter { cand ->
                cand.intrinsicZoomRatio < 0.85f ||
                    cand.focalLengthMm < main.focalLengthMm * 0.82f ||
                    (cand.cameraId == "2" && cand.focalLengthMm <= main.focalLengthMm)
            }
            .sortedBy { it.focalLengthMm }

        for (candidate in bindableCandidates) {
            val selector = CameraSelector.Builder()
                .addCameraFilter { infos ->
                    infos.filter { info ->
                        runCatching {
                            Camera2CameraInfo.from(info).cameraId == candidate.cameraId
                        }.getOrDefault(false)
                    }
                }
                .build()
            if (runCatching { provider.hasCamera(selector) }.getOrDefault(false)) {
                return candidate to selector
            }
        }

        // 2. Check if CameraManager listed a secondary physical rear camera (e.g., ID "2") not filtered yet
        val cmWide = lenses
            .filter { it.cameraId != main.cameraId && it.focalLengthMm < main.focalLengthMm * 0.82f }
            .minByOrNull { it.focalLengthMm }

        if (cmWide != null) {
            val selector = CameraSelector.Builder()
                .addCameraFilter { infos ->
                    infos.filter { info ->
                        runCatching {
                            Camera2CameraInfo.from(info).cameraId == cmWide.cameraId
                        }.getOrDefault(false)
                    }
                }
                .build()
            if (runCatching { provider.hasCamera(selector) }.getOrDefault(false)) {
                return cmWide to selector
            }

            // If the physical ultrawide belongs to a logical multi-camera that exposes minZoomRatio < 0.85
            val logicalOwner = lenses.firstOrNull {
                it.isLogicalMultiCam &&
                    it.cameraInfo != null &&
                    it.physicalSubIds.contains(cmWide.cameraId) &&
                    (it.cameraInfo.zoomState.value?.minZoomRatio ?: 1.0f) < 0.85f
            }
            if (logicalOwner != null) {
                val logicalSelector = CameraSelector.Builder()
                    .addCameraFilter { infos ->
                        infos.filter { info ->
                            runCatching {
                                Camera2CameraInfo.from(info).cameraId == logicalOwner.cameraId
                            }.getOrDefault(false)
                        }
                    }
                    .build()
                return cmWide.copy(cameraInfo = logicalOwner.cameraInfo) to logicalSelector
            }
        }

        // 3. Final check: does the main logical multi-camera natively report hardware zoom < 0.85x?
        val minHwZoom = main.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1.0f
        if (main.isLogicalMultiCam && minHwZoom < 0.85f) {
            val selector = buildSelectorForCameraId(main.cameraId)
            return main to selector
        }

        return null
    }

    @OptIn(ExperimentalCamera2Interop::class)
    private fun buildSelectorForCameraId(targetId: String): CameraSelector {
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
                usingPhysicalUltrawide = false
            )
        }

        val rearLenses = discoverRearLenses(provider)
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
                    usingPhysicalUltrawide = true
                )
            }
            // No physical ultrawide exposed by HAL: stay strictly on real main lens (no fake zoom-out!)
        }

        val mainSelector = if (main != null) {
            buildSelectorForCameraId(main.cameraId)
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        return ResolvedLensSelection(
            selector = mainSelector,
            cameraId = main?.cameraId ?: "0",
            initialZoomRatio = if (targetLens == LensOption.ULTRAWIDE) 1.0f else targetLens.zoomRatio.coerceAtLeast(1.0f),
            usingPhysicalUltrawide = false
        )
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun inspectCapabilities(
        provider: ProcessCameraProvider,
        activeCameraInfo: CameraInfo
    ): HardwareCapabilitiesInfo {
        val rearLenses = discoverRearLenses(provider)
        val main = findMainRearLens(rearLenses)
        val ultra = findPhysicalUltrawide(provider, rearLenses, main)?.first

        val c2Info = runCatching { Camera2CameraInfo.from(activeCameraInfo) }.getOrNull()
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
            mainCameraId = main?.cameraId ?: c2Info?.cameraId ?: "0",
            mainFocalMm = main?.focalLengthMm,
            detectedRearCameraIds = rearLenses.map { it.cameraId },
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
