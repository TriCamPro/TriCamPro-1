package com.tricampro.camera.camera

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.os.Build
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

data class ResolvedLensSelection(
    val selector: CameraSelector,
    val initialZoomRatio: Float,
    val usingPhysicalUltrawide: Boolean,
    val wideWarpFallback: Float
)

class LensManager(private val context: Context) {

    private data class CameraCandidate(
        val cameraInfo: CameraInfo,
        val cameraId: String,
        val lensFacing: Int,
        val focalLengthMm: Float,
        val intrinsicZoomRatio: Float,
        val isLogicalMultiCam: Boolean
    )

    @OptIn(ExperimentalCamera2Interop::class)
    fun resolveLens(
        provider: ProcessCameraProvider,
        targetLens: LensOption,
        isFrontCamera: Boolean
    ): ResolvedLensSelection {
        if (isFrontCamera) {
            return ResolvedLensSelection(
                selector = CameraSelector.DEFAULT_FRONT_CAMERA,
                initialZoomRatio = 1.0f,
                usingPhysicalUltrawide = false,
                wideWarpFallback = 0f
            )
        }

        val candidates = provider.availableCameraInfos.mapNotNull { info ->
            try {
                val c2 = Camera2CameraInfo.from(info)
                val facing = c2.getCameraCharacteristic(CameraCharacteristics.LENS_FACING)
                    ?: return@mapNotNull null
                if (facing != CameraCharacteristics.LENS_FACING_BACK) return@mapNotNull null

                val focalLengths = c2.getCameraCharacteristic(
                    CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS
                )
                val minFocal = focalLengths?.minOrNull() ?: 4.0f
                val caps = c2.getCameraCharacteristic(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
                ) ?: IntArray(0)
                val isLogical = caps.contains(
                    CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA
                )
                CameraCandidate(
                    cameraInfo = info,
                    cameraId = c2.cameraId,
                    lensFacing = facing,
                    focalLengthMm = minFocal,
                    intrinsicZoomRatio = info.intrinsicZoomRatio,
                    isLogicalMultiCam = isLogical
                )
            } catch (_: Throwable) {
                null
            }
        }

        val mainCandidate = candidates.firstOrNull { it.cameraId == "0" }
            ?: candidates.maxByOrNull { it.focalLengthMm }

        // Probe for physical 5MP ultrawide lens on Samsung Galaxy A30 (typically ~1.6mm–2.3mm focal length or zoom < 0.75)
        val ultrawideCandidate = candidates.firstOrNull { candidate ->
            candidate.cameraId != mainCandidate?.cameraId &&
                (candidate.intrinsicZoomRatio < 0.75f ||
                    (mainCandidate != null && candidate.focalLengthMm < mainCandidate.focalLengthMm * 0.72f))
        }

        if (targetLens == LensOption.ULTRAWIDE) {
            if (ultrawideCandidate != null) {
                val selector = CameraSelector.Builder()
                    .addCameraFilter { infos ->
                        infos.filter { info ->
                            runCatching {
                                Camera2CameraInfo.from(info).cameraId == ultrawideCandidate.cameraId
                            }.getOrDefault(false)
                        }
                    }
                    .build()
                return ResolvedLensSelection(
                    selector = selector,
                    initialZoomRatio = 1.0f,
                    usingPhysicalUltrawide = true,
                    wideWarpFallback = 0f
                )
            }

            // Exynos 7904 HAL fallback: if Samsung hides the 5MP ultrawide from third-party Camera2 IDs,
            // clamp to minimum hardware zoomRatio (e.g. 0.5x–1.0x) and apply gentle GL wide-angle optical projection.
            val minHardwareZoom = mainCandidate?.cameraInfo?.zoomState?.value?.minZoomRatio ?: 1.0f
            val supportsHardwareWideZoom = minHardwareZoom <= 0.75f
            return ResolvedLensSelection(
                selector = CameraSelector.DEFAULT_BACK_CAMERA,
                initialZoomRatio = if (supportsHardwareWideZoom) minHardwareZoom else 1.0f,
                usingPhysicalUltrawide = supportsHardwareWideZoom,
                wideWarpFallback = if (supportsHardwareWideZoom) 0f else 0.16f
            )
        }

        val selector = if (mainCandidate != null) {
            CameraSelector.Builder()
                .addCameraFilter { infos ->
                    infos.filter { info ->
                        runCatching {
                            Camera2CameraInfo.from(info).cameraId == mainCandidate.cameraId
                        }.getOrDefault(false)
                    }.ifEmpty { infos }
                }
                .build()
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }

        return ResolvedLensSelection(
            selector = selector,
            initialZoomRatio = targetLens.zoomRatio.coerceAtLeast(1.0f),
            usingPhysicalUltrawide = false,
            wideWarpFallback = 0f
        )
    }

    @OptIn(ExperimentalCamera2Interop::class)
    fun inspectCapabilities(
        provider: ProcessCameraProvider,
        activeCameraInfo: CameraInfo
    ): HardwareCapabilitiesInfo {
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

        // Discover whether physical ultrawide ID is exposed by CameraManager / CameraX
        val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        val allIds = runCatching { cameraManager?.cameraIdList?.toList().orEmpty() }.getOrDefault(emptyList())
        val hasSeparateWide = provider.availableCameraInfos.count { info ->
            runCatching {
                Camera2CameraInfo.from(info).getCameraCharacteristic(CameraCharacteristics.LENS_FACING) ==
                    CameraCharacteristics.LENS_FACING_BACK
            }.getOrDefault(false)
        } > 1 || allIds.size > 2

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
            hasPhysicalUltrawide = hasSeparateWide,
            ultrawideCameraId = if (hasSeparateWide) "2" else null,
            mainCameraId = c2Info?.cameraId ?: "0",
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
