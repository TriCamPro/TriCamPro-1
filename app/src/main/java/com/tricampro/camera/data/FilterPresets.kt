package com.tricampro.camera.data

import androidx.compose.ui.graphics.Color
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.FilterPreset

/**
 * Deterministic 4x5 row-major Android ColorMatrix builder shared identically
 * between the OpenGL ES 2.0 preview shader and the JPEG post-processor.
 */
object FilterPresets {

    private fun buildColorMatrix(
        saturation: Float = 1.0f,
        contrast: Float = 1.0f,
        brightness: Float = 0.0f,
        rGain: Float = 1.0f,
        gGain: Float = 1.0f,
        bGain: Float = 1.0f,
        rOffset: Float = 0.0f,
        gOffset: Float = 0.0f,
        bOffset: Float = 0.0f,
        monochrome: Boolean = false,
        sepia: Float = 0.0f
    ): FloatArray {
        val m = FloatArray(20)
        // Base luminance weights (Rec.709)
        val rw = 0.2126f
        val gw = 0.7152f
        val bw = 0.0722f

        val sat = if (monochrome) 0f else saturation
        val invSat = 1f - sat

        var r0 = invSat * rw + sat
        var r1 = invSat * gw
        var r2 = invSat * bw
        var g0 = invSat * rw
        var g1 = invSat * gw + sat
        var g2 = invSat * bw
        var b0 = invSat * rw
        var b1 = invSat * gw
        var b2 = invSat * bw + sat

        if (sepia > 0f) {
            val s = sepia.coerceIn(0f, 1f)
            val inv = 1f - s
            val sr0 = 0.393f; val sr1 = 0.769f; val sr2 = 0.189f
            val sg0 = 0.349f; val sg1 = 0.686f; val sg2 = 0.168f
            val sb0 = 0.272f; val sb1 = 0.534f; val sb2 = 0.131f
            r0 = r0 * inv + sr0 * s; r1 = r1 * inv + sr1 * s; r2 = r2 * inv + sr2 * s
            g0 = g0 * inv + sg0 * s; g1 = g1 * inv + sg1 * s; g2 = g2 * inv + sg2 * s
            b0 = b0 * inv + sb0 * s; b1 = b1 * inv + sb1 * s; b2 = b2 * inv + sb2 * s
        }

        val c = contrast
        val translate = (-0.5f * c + 0.5f) * 255f + brightness

        m[0] = r0 * c * rGain; m[1] = r1 * c * rGain; m[2] = r2 * c * rGain; m[3] = 0f; m[4] = translate + rOffset
        m[5] = g0 * c * gGain; m[6] = g1 * c * gGain; m[7] = g2 * c * gGain; m[8] = 0f; m[9] = translate + gOffset
        m[10] = b0 * c * bGain; m[11] = b1 * c * bGain; m[12] = b2 * c * bGain; m[13] = 0f; m[14] = translate + bOffset
        m[15] = 0f; m[16] = 0f; m[17] = 0f; m[18] = 1f; m[19] = 0f
        return m
    }

    // 1. iPhone 18 Pro Max Photographic Styles (6 presets)
    val iphonePresets: List<FilterPreset> = listOf(
        FilterPreset(
            id = "iphone_standard",
            name = "Standard",
            shortName = "Standard",
            brandMode = BrandMode.IPHONE,
            colorMatrix = buildColorMatrix(
                saturation = 1.03f, contrast = 1.02f, brightness = 2f,
                rGain = 1.02f, gGain = 1.01f, bGain = 0.98f
            ),
            swatchPrimary = Color(0xFFF3EFE8),
            swatchSecondary = Color(0xFFD9C7B0)
        ),
        FilterPreset(
            id = "iphone_rich_contrast",
            name = "Rich Contrast",
            shortName = "Rich",
            brandMode = BrandMode.IPHONE,
            colorMatrix = buildColorMatrix(
                saturation = 1.06f, contrast = 1.18f, brightness = -6f,
                rGain = 1.02f, gGain = 1.0f, bGain = 0.99f
            ),
            vignetteStrength = 0.14f,
            swatchPrimary = Color(0xFF2B2B2F),
            swatchSecondary = Color(0xFFD97736)
        ),
        FilterPreset(
            id = "iphone_vibrant",
            name = "Vibrant",
            shortName = "Vibrant",
            brandMode = BrandMode.IPHONE,
            colorMatrix = buildColorMatrix(
                saturation = 1.24f, contrast = 1.06f, brightness = 4f,
                rGain = 1.03f, gGain = 1.02f, bGain = 1.02f
            ),
            swatchPrimary = Color(0xFF34D399),
            swatchSecondary = Color(0xFF3B82F6)
        ),
        FilterPreset(
            id = "iphone_warm",
            name = "Warm",
            shortName = "Warm",
            brandMode = BrandMode.IPHONE,
            colorMatrix = buildColorMatrix(
                saturation = 1.08f, contrast = 1.03f, brightness = 3f,
                rGain = 1.09f, gGain = 1.03f, bGain = 0.89f, rOffset = 5f
            ),
            swatchPrimary = Color(0xFFFBBF24),
            swatchSecondary = Color(0xFFEA580C)
        ),
        FilterPreset(
            id = "iphone_cool",
            name = "Cool",
            shortName = "Cool",
            brandMode = BrandMode.IPHONE,
            colorMatrix = buildColorMatrix(
                saturation = 0.98f, contrast = 1.04f, brightness = 0f,
                rGain = 0.92f, gGain = 0.99f, bGain = 1.10f, bOffset = 6f
            ),
            swatchPrimary = Color(0xFF60A5FA),
            swatchSecondary = Color(0xFF1D4ED8)
        ),
        FilterPreset(
            id = "iphone_stark_bw",
            name = "Stark B&W",
            shortName = "Stark B&W",
            brandMode = BrandMode.IPHONE,
            colorMatrix = buildColorMatrix(
                contrast = 1.28f, brightness = -8f, monochrome = true
            ),
            vignetteStrength = 0.22f,
            swatchPrimary = Color(0xFF18181B),
            swatchSecondary = Color(0xFFF4F4F5)
        )
    )

    // 2. Galaxy S26 Ultra Filters (4 presets)
    val galaxyPresets: List<FilterPreset> = listOf(
        FilterPreset(
            id = "galaxy_vivid",
            name = "Galaxy Vivid",
            shortName = "Vivid HDR",
            brandMode = BrandMode.GALAXY,
            colorMatrix = buildColorMatrix(
                saturation = 1.32f, contrast = 1.14f, brightness = 4f,
                rGain = 1.04f, gGain = 1.03f, bGain = 1.06f
            ),
            shadowPreserve = 0.08f,
            swatchPrimary = Color(0xFF38BDF8),
            swatchSecondary = Color(0xFFF59E0B)
        ),
        FilterPreset(
            id = "galaxy_night_neon",
            name = "Night Neon",
            shortName = "Night Neon",
            brandMode = BrandMode.GALAXY,
            colorMatrix = buildColorMatrix(
                saturation = 1.36f, contrast = 1.20f, brightness = -2f,
                rGain = 1.08f, gGain = 0.96f, bGain = 1.16f, rOffset = 4f, bOffset = 8f
            ),
            vignetteStrength = 0.25f,
            shadowPreserve = 0.12f,
            swatchPrimary = Color(0xFFC026D3),
            swatchSecondary = Color(0xFF22D3EE)
        ),
        FilterPreset(
            id = "galaxy_crisp_daylight",
            name = "Crisp Daylight",
            shortName = "Daylight",
            brandMode = BrandMode.GALAXY,
            colorMatrix = buildColorMatrix(
                saturation = 1.14f, contrast = 1.10f, brightness = 6f,
                rGain = 1.0f, gGain = 1.02f, bGain = 1.03f
            ),
            swatchPrimary = Color(0xFF93C5FD),
            swatchSecondary = Color(0xFFFDE047)
        ),
        FilterPreset(
            id = "galaxy_soft_portrait",
            name = "Soft Portrait",
            shortName = "Soft Face",
            brandMode = BrandMode.GALAXY,
            colorMatrix = buildColorMatrix(
                saturation = 0.96f, contrast = 0.95f, brightness = 8f,
                rGain = 1.05f, gGain = 1.01f, bGain = 0.96f, rOffset = 4f
            ),
            swatchPrimary = Color(0xFFFDA4AF),
            swatchSecondary = Color(0xFFFDE68A)
        )
    )

    // 3. Oppo Find X10 Pro Max — 18 Hasselblad-Inspired Film Simulations & LUTs
    val oppoPresets: List<FilterPreset> = listOf(
        FilterPreset(
            id = "oppo_master_natural",
            name = "Hasselblad HNCS Natural",
            shortName = "HNCS",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.02f, contrast = 1.06f, brightness = 0f,
                rGain = 1.01f, gGain = 1.0f, bGain = 0.99f
            ),
            shadowPreserve = 0.25f,
            swatchPrimary = Color(0xFFFF6B00),
            swatchSecondary = Color(0xFF1F2937)
        ),
        FilterPreset(
            id = "oppo_xpan",
            name = "XPAN Panoramic Film",
            shortName = "XPAN 65:24",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 0.90f, contrast = 1.18f, brightness = -4f,
                rGain = 1.03f, gGain = 1.0f, bGain = 0.96f
            ),
            vignetteStrength = 0.30f,
            shadowPreserve = 0.30f,
            isXpan = true,
            swatchPrimary = Color(0xFFF97316),
            swatchSecondary = Color(0xFF111827)
        ),
        FilterPreset(
            id = "oppo_emerald_forest",
            name = "Emerald Forest",
            shortName = "Emerald",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.12f, contrast = 1.08f, brightness = -2f,
                rGain = 0.91f, gGain = 1.10f, bGain = 0.99f, gOffset = 4f
            ),
            vignetteStrength = 0.16f,
            shadowPreserve = 0.24f,
            swatchPrimary = Color(0xFF059669),
            swatchSecondary = Color(0xFF064E3B)
        ),
        FilterPreset(
            id = "oppo_radiance_gold",
            name = "Radiance Gold",
            shortName = "Radiance",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.15f, contrast = 1.05f, brightness = 4f,
                rGain = 1.12f, gGain = 1.05f, bGain = 0.85f, rOffset = 6f, gOffset = 3f
            ),
            vignetteStrength = 0.14f,
            shadowPreserve = 0.20f,
            swatchPrimary = Color(0xFFF59E0B),
            swatchSecondary = Color(0xFF92400E)
        ),
        FilterPreset(
            id = "oppo_serenity_blue",
            name = "Serenity Blue",
            shortName = "Serenity",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 0.95f, contrast = 1.08f, brightness = 0f,
                rGain = 0.88f, gGain = 0.98f, bGain = 1.14f, bOffset = 6f
            ),
            vignetteStrength = 0.18f,
            shadowPreserve = 0.22f,
            swatchPrimary = Color(0xFF0284C7),
            swatchSecondary = Color(0xFF1E3A8A)
        ),
        FilterPreset(
            id = "oppo_classic_mono",
            name = "Classic Monochrome",
            shortName = "Mono",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                contrast = 1.24f, brightness = -4f, monochrome = true
            ),
            vignetteStrength = 0.28f,
            shadowPreserve = 0.34f,
            swatchPrimary = Color(0xFFE5E7EB),
            swatchSecondary = Color(0xFF111827)
        ),
        FilterPreset(
            id = "oppo_vintage_film",
            name = "Vintage Film",
            shortName = "Vintage",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 0.82f, contrast = 0.96f, brightness = 6f,
                rGain = 1.08f, gGain = 1.02f, bGain = 0.88f, rOffset = 8f, gOffset = 4f
            ),
            vignetteStrength = 0.26f,
            shadowPreserve = 0.15f,
            swatchPrimary = Color(0xFFD97706),
            swatchSecondary = Color(0xFF78350F)
        ),
        FilterPreset(
            id = "oppo_hasselblad_vivid",
            name = "Hasselblad Vivid",
            shortName = "H-Vivid",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.28f, contrast = 1.12f, brightness = 2f,
                rGain = 1.04f, gGain = 1.02f, bGain = 1.03f
            ),
            shadowPreserve = 0.22f,
            swatchPrimary = Color(0xFFFF5722),
            swatchSecondary = Color(0xFF2563EB)
        ),
        FilterPreset(
            id = "oppo_cinereal_teal",
            name = "CineTeal 800T",
            shortName = "CineTeal",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.05f, contrast = 1.16f, brightness = -4f,
                rGain = 0.90f, gGain = 1.04f, bGain = 1.12f, gOffset = 4f, bOffset = 6f
            ),
            vignetteStrength = 0.28f,
            shadowPreserve = 0.28f,
            swatchPrimary = Color(0xFF0D9488),
            swatchSecondary = Color(0xFFF97316)
        ),
        FilterPreset(
            id = "oppo_warm_kodak",
            name = "Portra Warm 400",
            shortName = "Portra",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.04f, contrast = 0.98f, brightness = 5f,
                rGain = 1.07f, gGain = 1.03f, bGain = 0.91f, rOffset = 5f
            ),
            vignetteStrength = 0.12f,
            shadowPreserve = 0.16f,
            swatchPrimary = Color(0xFFFBBF24),
            swatchSecondary = Color(0xFFB45309)
        ),
        FilterPreset(
            id = "oppo_slide_velvia",
            name = "Slide Velvia Pop",
            shortName = "Velvia",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.38f, contrast = 1.20f, brightness = -2f,
                rGain = 1.05f, gGain = 1.02f, bGain = 1.06f
            ),
            vignetteStrength = 0.20f,
            shadowPreserve = 0.26f,
            swatchPrimary = Color(0xFFDB2777),
            swatchSecondary = Color(0xFF16A34A)
        ),
        FilterPreset(
            id = "oppo_agfa_matte",
            name = "Agfa Matte Fade",
            shortName = "Matte",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 0.78f, contrast = 0.88f, brightness = 10f,
                rGain = 1.01f, gGain = 1.0f, bGain = 0.97f, rOffset = 6f, gOffset = 6f, bOffset = 8f
            ),
            vignetteStrength = 0.18f,
            swatchPrimary = Color(0xFF9CA3AF),
            swatchSecondary = Color(0xFF4B5563)
        ),
        FilterPreset(
            id = "oppo_nordic_ice",
            name = "Nordic Ice",
            shortName = "Nordic",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 0.85f, contrast = 1.12f, brightness = 4f,
                rGain = 0.90f, gGain = 0.99f, bGain = 1.12f, bOffset = 6f
            ),
            vignetteStrength = 0.15f,
            shadowPreserve = 0.20f,
            swatchPrimary = Color(0xFFBAE6FD),
            swatchSecondary = Color(0xFF0369A1)
        ),
        FilterPreset(
            id = "oppo_sunset_amber",
            name = "Sunset Amber",
            shortName = "Amber",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 1.18f, contrast = 1.08f, brightness = 2f,
                rGain = 1.15f, gGain = 0.98f, bGain = 0.80f, rOffset = 8f
            ),
            vignetteStrength = 0.22f,
            shadowPreserve = 0.22f,
            swatchPrimary = Color(0xFFEA580C),
            swatchSecondary = Color(0xFF7C2D12)
        ),
        FilterPreset(
            id = "oppo_urban_noir",
            name = "Urban Noir High-Con",
            shortName = "Noir",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                contrast = 1.42f, brightness = -10f, monochrome = true
            ),
            vignetteStrength = 0.42f,
            shadowPreserve = 0.36f,
            swatchPrimary = Color(0xFF374151),
            swatchSecondary = Color(0xFF030712)
        ),
        FilterPreset(
            id = "oppo_sepia_archival",
            name = "Sepia Archival",
            shortName = "Sepia",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                contrast = 1.08f, brightness = 2f, monochrome = true, sepia = 0.85f
            ),
            vignetteStrength = 0.30f,
            swatchPrimary = Color(0xFFA16207),
            swatchSecondary = Color(0xFF422006)
        ),
        FilterPreset(
            id = "oppo_velvet_portrait",
            name = "Velvet Portrait",
            shortName = "Velvet",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 0.94f, contrast = 0.96f, brightness = 6f,
                rGain = 1.06f, gGain = 1.01f, bGain = 0.95f, rOffset = 4f
            ),
            vignetteStrength = 0.14f,
            shadowPreserve = 0.18f,
            swatchPrimary = Color(0xFFF472B6),
            swatchSecondary = Color(0xFF831843)
        ),
        FilterPreset(
            id = "oppo_bleach_bypass",
            name = "Bleach Bypass Cinema",
            shortName = "Bleach",
            brandMode = BrandMode.OPPO,
            colorMatrix = buildColorMatrix(
                saturation = 0.56f, contrast = 1.32f, brightness = -6f,
                rGain = 0.98f, gGain = 1.0f, bGain = 1.04f
            ),
            vignetteStrength = 0.34f,
            shadowPreserve = 0.32f,
            swatchPrimary = Color(0xFF64748B),
            swatchSecondary = Color(0xFF0F172A)
        )
    )

    val allPresets: List<FilterPreset> = iphonePresets + galaxyPresets + oppoPresets

    fun presetsForMode(mode: BrandMode): List<FilterPreset> = when (mode) {
        BrandMode.IPHONE -> iphonePresets
        BrandMode.GALAXY -> galaxyPresets
        BrandMode.OPPO -> oppoPresets
    }

    fun findById(id: String): FilterPreset =
        allPresets.firstOrNull { it.id == id } ?: iphonePresets.first()
}
