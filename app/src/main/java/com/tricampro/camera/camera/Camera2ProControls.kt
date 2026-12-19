package com.tricampro.camera.camera

import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraControl
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.CaptureRequestOptions
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.CameraUiState
import com.tricampro.camera.model.OppoShutterOption
import kotlinx.coroutines.guava.await

/**
 * Safely bridges TriCam Pro's manual shutter speed, ISO, Fast Shutter Lock, and EV
 * controls to Samsung's Exynos 7904 Camera2 API via CameraX Interop with graceful
 * fallback when the device HAL operates at LIMITED level without full MANUAL_SENSOR.
 */
object Camera2ProControls {

    @OptIn(ExperimentalCamera2Interop::class)
    fun selectBestFpsRange(cameraInfo: androidx.camera.core.CameraInfo, preferHighFloor: Boolean): Range<Int> {
        val c2 = runCatching { Camera2CameraInfo.from(cameraInfo) }.getOrNull()
        val ranges = c2?.getCameraCharacteristic(
            android.hardware.camera2.CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
        )
        if (ranges.isNullOrEmpty()) return Range(15, 30)

        return if (preferHighFloor) {
            ranges.firstOrNull { it.lower == 30 && it.upper == 30 }
                ?: ranges.filter { it.upper >= 30 }.maxByOrNull { it.lower }
                ?: Range(15, 30)
        } else {
            ranges.firstOrNull { it.lower == 15 && it.upper == 30 }
                ?: ranges.firstOrNull { it.upper == 30 }
                ?: ranges.first()
        }
    }

    @OptIn(ExperimentalCamera2Interop::class)
    suspend fun applyState(camera: Camera, state: CameraUiState) {
        val hw = state.hardwareInfo
        val c2Control = Camera2CameraControl.from(camera.cameraControl)
        val isNightMode = state.captureMode == com.tricampro.camera.model.CaptureMode.NIGHT ||
            state.captureMode == com.tricampro.camera.model.CaptureMode.NIGHT_PLUS

        // Night & Night+ MUST use standard auto-exposure on Samsung Exynos 7904 (no manual AE_OFF / EV overrides)
        if (isNightMode) {
            try {
                val fpsRange = selectBestFpsRange(camera.cameraInfo, preferHighFloor = false)
                val aeOptions = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(
                        CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_ON
                    )
                    .setCaptureRequestOption(
                        CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                        fpsRange
                    )
                    .build()
                c2Control.setCaptureRequestOptions(aeOptions).await()
            } catch (_: Throwable) {
                // Ignore unsupported vendor options
            }
            return
        }

        val wantsFastShutter = state.brandMode == BrandMode.GALAXY && state.fastShutterLockEnabled
        val wantsOppoManual = state.brandMode == BrandMode.OPPO &&
            (state.oppoShutter != OppoShutterOption.AUTO || state.oppoIso > 0)

        val requestedShutterNs: Long? = when {
            wantsFastShutter -> state.fastShutterOption.exposureTimeNs
            wantsOppoManual && state.oppoShutter != OppoShutterOption.AUTO -> state.oppoShutter.exposureTimeNs
            else -> null
        }

        val requestedIso: Int? = when {
            wantsOppoManual && state.oppoIso > 0 -> state.oppoIso
            wantsFastShutter -> 400
            else -> null
        }

        if ((requestedShutterNs != null || requestedIso != null) && hw.supportsManualSensor) {
            try {
                val clampedShutter = (requestedShutterNs ?: 8_000_000L)
                    .coerceIn(hw.exposureTimeRangeNs.first, hw.exposureTimeRangeNs.last)
                val clampedIso = (requestedIso ?: 200)
                    .coerceIn(hw.isoRange.first, hw.isoRange.last)

                val options = CaptureRequestOptions.Builder()
                    .setCaptureRequestOption(
                        CaptureRequest.CONTROL_AE_MODE,
                        CaptureRequest.CONTROL_AE_MODE_OFF
                    )
                    .setCaptureRequestOption(
                        CaptureRequest.SENSOR_EXPOSURE_TIME,
                        clampedShutter
                    )
                    .setCaptureRequestOption(
                        CaptureRequest.SENSOR_SENSITIVITY,
                        clampedIso
                    )
                    .build()

                c2Control.setCaptureRequestOptions(options).await()
                return
            } catch (_: Throwable) {
                // Fall through cleanly to AE-assisted fallback on Samsung Exynos HAL
            }
        }

        // Graceful Exynos 7904 LIMITED HAL fallback:
        // Keep AE active, lock FPS floor to 30fps when Fast Shutter Lock is active to shorten shutter integration,
        // and apply EV compensation safely within device bounds.
        try {
            val fpsRange = selectBestFpsRange(camera.cameraInfo, preferHighFloor = wantsFastShutter)
            val aeOptions = CaptureRequestOptions.Builder()
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_MODE,
                    CaptureRequest.CONTROL_AE_MODE_ON
                )
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    fpsRange
                )
                .build()
            c2Control.setCaptureRequestOptions(aeOptions).await()
        } catch (_: Throwable) {
            // Ignore unsupported vendor options
        }

        applyExposureCompensation(camera, state)
    }

    suspend fun applyExposureCompensation(camera: Camera, state: CameraUiState) {
        if (state.captureMode == com.tricampro.camera.model.CaptureMode.NIGHT ||
            state.captureMode == com.tricampro.camera.model.CaptureMode.NIGHT_PLUS
        ) {
            // Never force EV compensation changes in Night/Night+ on Exynos 7904
            return
        }
        val expState = camera.cameraInfo.exposureState
        if (!expState.isExposureCompensationSupported) return

        val range = expState.exposureCompensationRange
        val targetIndex = when (state.brandMode) {
            BrandMode.OPPO -> {
                val isoBias = if (!state.hardwareInfo.supportsManualSensor && state.oppoIso > 0) {
                    when {
                        state.oppoIso <= 200 -> -1
                        state.oppoIso >= 1600 -> 1
                        else -> 0
                    }
                } else 0
                (state.oppoEvBiasSteps + isoBias).coerceIn(range.lower, range.upper)
            }
            BrandMode.GALAXY -> {
                if (state.fastShutterLockEnabled && !state.hardwareInfo.supportsManualSensor) {
                    (-1).coerceIn(range.lower, range.upper)
                } else {
                    0.coerceIn(range.lower, range.upper)
                }
            }
            BrandMode.IPHONE -> 0.coerceIn(range.lower, range.upper)
        }

        runCatching {
            camera.cameraControl.setExposureCompensationIndex(targetIndex).await()
        }
    }
}
