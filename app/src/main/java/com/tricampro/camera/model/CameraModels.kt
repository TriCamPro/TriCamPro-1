package com.tricampro.camera.model

import android.net.Uri
import androidx.compose.ui.graphics.Color

enum class BrandMode(
    val shortLabel: String,
    val displayTitle: String,
    val subtitle: String,
    val accentHex: Long
) {
    IPHONE(
        shortLabel = "iPhone 18",
        displayTitle = "iPhone 18 Pro Max",
        subtitle = "Photographic Styles · Natural Warmth",
        accentHex = 0xFFFFD60A
    ),
    GALAXY(
        shortLabel = "S26 Ultra",
        displayTitle = "Galaxy S26 Ultra",
        subtitle = "One UI Pro · High-Contrast HDR",
        accentHex = 0xFF38BDF8
    ),
    OPPO(
        shortLabel = "Find X10",
        displayTitle = "OPPO Find X10 Pro Max",
        subtitle = "Hasselblad Natural Color Solution",
        accentHex = 0xFFFF6B00
    )
}

enum class CaptureMode(val label: String) {
    PHOTO("PHOTO"),
    PORTRAIT("PORTRAIT"),
    NIGHT("NIGHT"),
    NIGHT_PLUS("NIGHT+"),
    VIDEO("VIDEO"),
    BURST("BURST")
}

enum class SaveFolderPreset(val label: String, val relativePath: String) {
    DCIM_TRICAM("DCIM/TriCamPro", "DCIM/TriCamPro"),
    DCIM_CAMERA("DCIM/Camera", "DCIM/Camera"),
    PICTURES_TRICAM("Pictures/TriCamPro", "Pictures/TriCamPro")
}

data class GalleryMediaItem(
    val uri: Uri,
    val displayName: String,
    val isVideo: Boolean,
    val dateAddedSec: Long,
    val relativePath: String = "",
    val sizeBytes: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val mimeType: String = if (isVideo) "video/mp4" else "image/jpeg",
    val isSafDocument: Boolean = false
)

enum class LensOption(val tag: String, val zoomRatio: Float, val focalLengthMm: Int) {
    ULTRAWIDE("0.5x", 0.5f, 13),
    MAIN("1x", 1.0f, 26),
    TELE_2X("2x", 2.0f, 52),
    TELE_5X("5x", 5.0f, 130),
    TELE_8X("8x", 8.0f, 208)
}

enum class GridMode(val label: String) {
    OFF("Off"),
    RULE_OF_THIRDS("3×3 Grid"),
    GOLDEN_RATIO("Golden Ratio")
}

enum class FlashState(val label: String) {
    OFF("Off"),
    AUTO("Auto"),
    ON("On")
}

enum class FrontFlashColor(val label: String, val hexLabel: String, val argbHex: Long) {
    PURE_WHITE("Pure White", "#FFFFFF", 0xFFFFFFFFL),
    WARM_IVORY("Warm Ivory", "#FFF8E7", 0xFFFFF8E7L)
}

enum class FastShutterOption(val label: String, val exposureTimeNs: Long) {
    SHUTTER_1_250("1/250s", 4_000_000L),
    SHUTTER_1_500("1/500s", 2_000_000L),
    SHUTTER_1_1000("1/1000s", 1_000_000L)
}

enum class OppoShutterOption(val label: String, val exposureTimeNs: Long) {
    AUTO("AUTO", -1L),
    S_1_4000("1/4000", 250_000L),
    S_1_1000("1/1000", 1_000_000L),
    S_1_500("1/500", 2_000_000L),
    S_1_250("1/250", 4_000_000L),
    S_1_125("1/125", 8_000_000L),
    S_1_60("1/60", 16_666_666L),
    S_1_30("1/30", 33_333_333L),
    S_1_15("1/15", 66_666_666L),
    S_1_4("1/4", 250_000_000L)
}

data class FilterPreset(
    val id: String,
    val name: String,
    val shortName: String,
    val brandMode: BrandMode,
    val colorMatrix: FloatArray,
    val vignetteStrength: Float = 0.0f,
    val shadowPreserve: Float = 0.0f,
    val isXpan: Boolean = false,
    val swatchPrimary: Color,
    val swatchSecondary: Color
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is FilterPreset) return false
        return id == other.id
    }

    override fun hashCode(): Int = id.hashCode()
}

data class HardwareCapabilitiesInfo(
    val hardwareLevelLabel: String = "LIMITED (Exynos 7904)",
    val hasPhysicalUltrawide: Boolean = false,
    val ultrawideCameraId: String? = null,
    val ultrawideFocalMm: Float? = null,
    val ultrawideIsFixedFocus: Boolean = true,
    val activeCameraIsFixedFocus: Boolean = false,
    val mainCameraId: String = "0",
    val mainFocalMm: Float? = null,
    val mainPixelSize: String? = null,
    val ultrawidePixelSize: String? = null,
    val detectedRearCameraIds: List<String> = emptyList(),
    val probedCameraIds: List<String> = emptyList(),
    val rearCameraSummary: String = "",
    val supportsManualSensor: Boolean = false,
    val exposureTimeRangeNs: LongRange = 100_000L..1_000_000_000L,
    val isoRange: IntRange = 100..3200,
    val exposureCompRange: IntRange = -4..4,
    val exposureCompStep: Float = 0.5f,
    val supportsVideoStabilization: Boolean = false,
    val supportsPreviewStabilization: Boolean = false,
    val maxDigitalZoom: Float = 8.0f
)

data class CameraUiState(
    val brandMode: BrandMode = BrandMode.IPHONE,
    val captureMode: CaptureMode = CaptureMode.PHOTO,
    val activeLens: LensOption = LensOption.MAIN,
    val currentZoom: Float = 1.0f,
    val isFrontCamera: Boolean = false,
    val isUsingDirectCamera2Ultrawide: Boolean = false,
    val directUltrawideCameraId: String? = null,
    val flashState: FlashState = FlashState.OFF,
    val isRecording: Boolean = false,
    val recordingElapsedSec: Int = 0,
    val isNightCapturing: Boolean = false,
    val nightFusionProgress: Float = 0f,
    val isNightPlusCapturing: Boolean = false,
    val nightPlusProgress: Float = 0f,
    val isBurstCapturing: Boolean = false,
    val burstShotCount: Int = 0,
    val burstMaxShots: Int = 20,
    val pendingSavesCount: Int = 0,
    val shutterFlashId: Long = 0L,
    val isFrontScreenFlashActive: Boolean = false,
    val statusBanner: String? = null,

    // Persisted settings
    val watermarkEnabled: Boolean = true,
    val customWatermarkText: String = "",
    val gridMode: GridMode = GridMode.RULE_OF_THIRDS,
    val shutterSoundEnabled: Boolean = true,
    val keepScreenOn: Boolean = true,
    val frontScreenFlashEnabled: Boolean = true,
    val frontFlashColor: FrontFlashColor = FrontFlashColor.WARM_IVORY,
    val saveFolderPath: String = SaveFolderPreset.DCIM_TRICAM.relativePath,
    val customTreeUri: String? = null,
    val customFolderLabel: String? = null,

    // iPhone 18 Pro Max controls
    val iphoneApertureFStop: Float = 1.48f, // f/1.48 to f/4.0
    val iphoneStyleId: String = "iphone_standard",
    val iphoneVideoStabilization: Boolean = true,

    // Galaxy S26 Ultra controls
    val galaxyFilterId: String = "galaxy_vivid",
    val fastShutterLockEnabled: Boolean = false,
    val fastShutterOption: FastShutterOption = FastShutterOption.SHUTTER_1_500,
    val horizonLockEnabled: Boolean = true,
    val rollAngleDegrees: Float = 0f,

    // Oppo Find X10 Pro Max (Hasselblad) controls
    val oppoFilterId: String = "oppo_master_natural",
    val oppoIso: Int = 0, // 0 = AUTO
    val oppoShutter: OppoShutterOption = OppoShutterOption.AUTO,
    val oppoEvBiasSteps: Int = 0,

    // Focus reticle
    val focusPointNormalized: Pair<Float, Float>? = null,
    val focusTriggerId: Long = 0L,

    // Media & gallery
    val lastCapturedUri: Uri? = null,
    val lastCapturedIsVideo: Boolean = false,
    val galleryItems: List<GalleryMediaItem> = emptyList(),
    val isLoadingGallery: Boolean = false,
    val hardwareInfo: HardwareCapabilitiesInfo = HardwareCapabilitiesInfo()
) {
    val activeSaveFolderDisplay: String
        get() = customFolderLabel ?: saveFolderPath

    val activeFilter: FilterPreset
        get() = when (brandMode) {
            BrandMode.IPHONE -> com.tricampro.camera.data.FilterPresets.findById(iphoneStyleId)
            BrandMode.GALAXY -> com.tricampro.camera.data.FilterPresets.findById(galaxyFilterId)
            BrandMode.OPPO -> com.tricampro.camera.data.FilterPresets.findById(oppoFilterId)
        }
}
