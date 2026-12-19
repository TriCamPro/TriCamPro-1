package com.tricampro.camera.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import androidx.exifinterface.media.ExifInterface
import com.tricampro.camera.model.BrandMode
import com.tricampro.camera.model.FilterPreset
import java.io.ByteArrayInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * Memory-conscious JPEG post-processor tailored for Samsung Galaxy A30 (3GB/4GB RAM):
 * - Caps decoded working bitmap to <= 4608px (native 16MP) with inSampleSize safeguard
 * - Performs 3-frame EV bracketing Night Mode exposure fusion (Mertens-inspired luminance weights)
 * - Applies ColorMatrix LUTs, XPAN 65:24 panoramic crop, and quarter-scale O(N) box-blur bokeh
 */
object PhotoPostProcessor {

    private const val MAX_OUTPUT_DIMENSION = 4608

    fun decodeAndOrient(jpegBytes: ByteArray, isFrontCamera: Boolean): Bitmap {
        val exif = ByteArrayInputStream(jpegBytes).use { ExifInterface(it) }
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, boundsOpts)

        var sampleSize = 1
        val maxSide = max(boundsOpts.outWidth, boundsOpts.outHeight)
        while (maxSide / sampleSize > MAX_OUTPUT_DIMENSION) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, decodeOpts)
            ?: error("Unable to decode captured JPEG")

        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.preScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.preScale(-1f, 1f)
            }
        }
        if (isFrontCamera) {
            matrix.postScale(-1f, 1f, raw.width / 2f, raw.height / 2f)
        }

        if (matrix.isIdentity) return raw
        val oriented = Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true)
        if (oriented !== raw) raw.recycle()
        return oriented
    }

    /**
     * Multi-frame exposure fusion for Night Mode tailored to Galaxy A30's f/1.7 sensor.
     * Merges under-exposed (-EV, highlights), mid-exposed (0 EV), and over-exposed (+EV, shadows)
     * in memory-safe horizontal strips while preserving deep shadows in Oppo mode.
     */
    fun fuseNightFrames(
        frames: List<ByteArray>,
        isFrontCamera: Boolean,
        preserveDeepShadows: Boolean
    ): Bitmap {
        if (frames.isEmpty()) error("No frames captured")
        if (frames.size == 1) return decodeAndOrient(frames.first(), isFrontCamera)

        val bitmaps = frames.map { decodeAndOrient(it, isFrontCamera) }
        val w = bitmaps.minOf { it.width }
        val h = bitmaps.minOf { it.height }

        val aligned = bitmaps.map { bmp ->
            if (bmp.width == w && bmp.height == h) bmp
            else Bitmap.createScaledBitmap(bmp, w, h, true).also { if (it !== bmp) bmp.recycle() }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val stripRows = 128
        val rowBuffers = Array(aligned.size) { IntArray(w * stripRows) }
        val outRow = IntArray(w * stripRows)

        val b0 = aligned[0] // under-exposed (highlight detail)
        val b1 = aligned[1] // normal 0 EV
        val b2 = aligned.getOrElse(2) { b1 } // over-exposed (shadow lift)

        var y = 0
        while (y < h) {
            val count = min(stripRows, h - y)
            b0.getPixels(rowBuffers[0], 0, w, 0, y, w, count)
            b1.getPixels(rowBuffers[1], 0, w, 0, y, w, count)
            b2.getPixels(rowBuffers[2], 0, w, 0, y, w, count)

            val total = w * count
            for (i in 0 until total) {
                val p0 = rowBuffers[0][i]
                val p1 = rowBuffers[1][i]
                val p2 = rowBuffers[2][i]

                val r1 = (p1 shr 16) and 0xFF
                val g1 = (p1 shr 8) and 0xFF
                val bl1 = p1 and 0xFF
                val luma1 = (0.2126f * r1 + 0.7152f * g1 + 0.0722f * bl1) / 255f

                // Weight highlight frame when base frame approaches clipping, shadow frame when dark
                val wHigh = ((luma1 - 0.58f) / 0.42f).coerceIn(0f, 0.55f)
                val maxShadowLift = if (preserveDeepShadows) 0.34f else 0.62f
                val wShadow = ((0.35f - luma1) / 0.35f).coerceIn(0f, maxShadowLift)
                val wMid = (1.0f - wHigh - wShadow).coerceAtLeast(0.25f)
                val invSum = 1f / (wHigh + wMid + wShadow)

                val r0 = (p0 shr 16) and 0xFF; val g0 = (p0 shr 8) and 0xFF; val bl0 = p0 and 0xFF
                val r2 = (p2 shr 16) and 0xFF; val g2 = (p2 shr 8) and 0xFF; val bl2 = p2 and 0xFF

                var r = ((r0 * wHigh + r1 * wMid + r2 * wShadow) * invSum).roundToInt()
                var g = ((g0 * wHigh + g1 * wMid + g2 * wShadow) * invSum).roundToInt()
                var bl = ((bl0 * wHigh + bl1 * wMid + bl2 * wShadow) * invSum).roundToInt()

                if (preserveDeepShadows && luma1 < 0.14f) {
                    // Preserve atmospheric deep shadows rather than lifting blacks to gray
                    r = (r * 0.88f).roundToInt()
                    g = (g * 0.88f).roundToInt()
                    bl = (bl * 0.88f).roundToInt()
                }

                outRow[i] = (0xFF shl 24) or
                    (r.coerceIn(0, 255) shl 16) or
                    (g.coerceIn(0, 255) shl 8) or
                    bl.coerceIn(0, 255)
            }

            out.setPixels(outRow, 0, w, 0, y, w, count)
            y += count
        }

        aligned.forEach { it.recycle() }
        return out
    }

    /**
     * Night+ 4-frame bracketed exposure stacking (-2 EV, 0 EV, +2 EV, +2 EV) tailored for
     * Galaxy A30 memory limits (96-row horizontal strip processing):
     * - Weighted highlight protection from the -2 EV frame keeps streetlights/signs from clipping
     * - Averages both +2 EV frames to cut high-ISO shadow noise
     * - Applies brand-tuned shadow-lifting tone mapping (iPhone warm night, Galaxy vivid contrast,
     *   Oppo Hasselblad deep-shadow atmospheric look)
     */
    fun fuseNightPlusFrames(
        frames: List<ByteArray>,
        isFrontCamera: Boolean,
        brandMode: BrandMode
    ): Bitmap {
        if (frames.isEmpty()) error("No frames captured")
        if (frames.size == 1) return decodeAndOrient(frames.first(), isFrontCamera)

        val bitmaps = frames.map { decodeAndOrient(it, isFrontCamera) }
        val w = bitmaps.minOf { it.width }
        val h = bitmaps.minOf { it.height }

        val aligned = bitmaps.map { bmp ->
            if (bmp.width == w && bmp.height == h) bmp
            else Bitmap.createScaledBitmap(bmp, w, h, true).also { if (it !== bmp) bmp.recycle() }
        }

        val bDark = aligned[0] // -2 EV (highlight recovery)
        val bMid = aligned.getOrElse(1) { bDark } // 0 EV (anchor exposure)
        val bBrightA = aligned.getOrElse(2) { bMid } // +2 EV frame A (shadow lift + noise avg)
        val bBrightB = aligned.getOrElse(3) { bBrightA } // +2 EV frame B (shadow lift + noise avg)

        // Precompute brand-specific tone-mapping LUT (256 entries) for fast, smooth shadow lift & contrast
        val gamma = when (brandMode) {
            BrandMode.IPHONE -> 0.86f
            BrandMode.GALAXY -> 0.82f
            BrandMode.OPPO -> 0.94f
        }
        val contrastSlope = when (brandMode) {
            BrandMode.IPHONE -> 1.06f
            BrandMode.GALAXY -> 1.15f
            BrandMode.OPPO -> 1.08f
        }
        val warmR = when (brandMode) {
            BrandMode.IPHONE -> 1.045f
            BrandMode.GALAXY -> 1.00f
            BrandMode.OPPO -> 1.015f
        }
        val warmG = when (brandMode) {
            BrandMode.IPHONE -> 1.012f
            BrandMode.GALAXY -> 1.01f
            BrandMode.OPPO -> 1.00f
        }
        val warmB = when (brandMode) {
            BrandMode.IPHONE -> 0.955f
            BrandMode.GALAXY -> 1.035f
            BrandMode.OPPO -> 0.99f
        }
        val satBoost = when (brandMode) {
            BrandMode.IPHONE -> 1.04f
            BrandMode.GALAXY -> 1.14f
            BrandMode.OPPO -> 1.03f
        }

        val toneLut = FloatArray(256) { idx ->
            val x = idx / 255f
            var lifted = x.pow(gamma)
            // Gentle midtone S-curve around 0.45 for crisp night contrast
            val centered = lifted - 0.45f
            lifted = (0.45f + centered * contrastSlope).coerceIn(0f, 1f)
            // Soft highlight shoulder roll-off above 0.82 to prevent harsh clipping
            if (lifted > 0.82f) {
                val excess = (lifted - 0.82f) / 0.18f
                lifted = 0.82f + 0.18f * (excess / (1f + 0.35f * excess))
            }
            if (brandMode == BrandMode.OPPO && x < 0.15f) {
                // Keep Hasselblad deep-shadow blacks rich rather than milky gray
                lifted *= 0.84f + 0.16f * (x / 0.15f)
            }
            (lifted * 255f).coerceIn(0f, 255f)
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val stripRows = 96
        val bufDark = IntArray(w * stripRows)
        val bufMid = IntArray(w * stripRows)
        val bufBrightA = IntArray(w * stripRows)
        val bufBrightB = IntArray(w * stripRows)
        val outRow = IntArray(w * stripRows)

        val maxShadowWeight = when (brandMode) {
            BrandMode.IPHONE -> 0.56f
            BrandMode.GALAXY -> 0.62f
            BrandMode.OPPO -> 0.36f
        }

        var y = 0
        while (y < h) {
            val count = min(stripRows, h - y)
            bDark.getPixels(bufDark, 0, w, 0, y, w, count)
            bMid.getPixels(bufMid, 0, w, 0, y, w, count)
            bBrightA.getPixels(bufBrightA, 0, w, 0, y, w, count)
            bBrightB.getPixels(bufBrightB, 0, w, 0, y, w, count)

            val total = w * count
            for (i in 0 until total) {
                val pD = bufDark[i]
                val pM = bufMid[i]
                val pA = bufBrightA[i]
                val pB = bufBrightB[i]

                val rM = (pM shr 16) and 0xFF
                val gM = (pM shr 8) and 0xFF
                val bM = pM and 0xFF
                val lumaM = (0.2126f * rM + 0.7152f * gM + 0.0722f * bM) / 255f

                // Noise-reduced average of the two +2 EV frames
                val rS = (((pA shr 16) and 0xFF) + ((pB shr 16) and 0xFF)) * 0.5f
                val gS = (((pA shr 8) and 0xFF) + ((pB shr 8) and 0xFF)) * 0.5f
                val bS = ((pA and 0xFF) + (pB and 0xFF)) * 0.5f
                val lumaS = (0.2126f * rS + 0.7152f * gS + 0.0722f * bS) / 255f

                // Highlight protection triggered when either anchor or bright frame nears clipping
                val highRef = max(lumaM, lumaS * 0.85f)
                val wDark = ((highRef - 0.54f) / 0.42f).coerceIn(0f, 0.72f)
                val wShadow = ((0.42f - lumaM) / 0.42f).coerceIn(0f, maxShadowWeight)
                val wMid = (1.0f - wDark * 0.75f - wShadow * 0.65f).coerceAtLeast(0.24f)
                val invSum = 1f / (wDark + wMid + wShadow)

                val rD = (pD shr 16) and 0xFF
                val gD = (pD shr 8) and 0xFF
                val bD = pD and 0xFF

                var r = (rD * wDark + rM * wMid + rS * wShadow) * invSum
                var g = (gD * wDark + gM * wMid + gS * wShadow) * invSum
                var bl = (bD * wDark + bM * wMid + bS * wShadow) * invSum

                // Apply tone-mapping LUT
                r = toneLut[r.roundToInt().coerceIn(0, 255)]
                g = toneLut[g.roundToInt().coerceIn(0, 255)]
                bl = toneLut[bl.roundToInt().coerceIn(0, 255)]

                // Apply subtle flagship color tuning (warm iPhone / vivid Galaxy / natural deep-shadow Oppo)
                val lumaOut = 0.2126f * r + 0.7152f * g + 0.0722f * bl
                r = (lumaOut + (r - lumaOut) * satBoost) * warmR
                g = (lumaOut + (g - lumaOut) * satBoost) * warmG
                bl = (lumaOut + (bl - lumaOut) * satBoost) * warmB

                outRow[i] = (0xFF shl 24) or
                    (r.roundToInt().coerceIn(0, 255) shl 16) or
                    (g.roundToInt().coerceIn(0, 255) shl 8) or
                    bl.roundToInt().coerceIn(0, 255)
            }

            out.setPixels(outRow, 0, w, 0, y, w, count)
            y += count
        }

        aligned.forEach { it.recycle() }
        return out
    }

    fun processBitmap(
        source: Bitmap,
        filter: FilterPreset,
        brandMode: BrandMode,
        iphoneApertureFStop: Float,
        focusPointNormalized: Pair<Float, Float>?,
        hybridZoomScale: Float,
        enablePortraitBokeh: Boolean = false,
        enableVignette: Boolean = brandMode != BrandMode.IPHONE
    ): Bitmap {
        var working = source

        // 1. Apply digital hybrid crop if zoom > 1.0x and hardware didn't fully cover it
        if (hybridZoomScale > 1.02f) {
            val cropW = (working.width / hybridZoomScale).roundToInt().coerceAtLeast(160)
            val cropH = (working.height / hybridZoomScale).roundToInt().coerceAtLeast(160)
            val left = ((working.width - cropW) / 2).coerceAtLeast(0)
            val top = ((working.height - cropH) / 2).coerceAtLeast(0)
            val cropped = Bitmap.createBitmap(working, left, top, cropW, cropH)
            val scaled = Bitmap.createScaledBitmap(cropped, working.width, working.height, true)
            if (cropped !== scaled) cropped.recycle()
            if (working !== source) working.recycle()
            working = scaled
        }

        // 2. Apply Hasselblad XPAN 65:24 panoramic aspect crop if selected
        if (filter.isXpan) {
            val targetAspect = 65f / 24f
            val currentAspect = working.width.toFloat() / working.height.toFloat()
            val xpanBitmap = if (currentAspect < targetAspect) {
                val newH = (working.width / targetAspect).roundToInt().coerceAtLeast(120)
                val top = ((working.height - newH) / 2).coerceAtLeast(0)
                Bitmap.createBitmap(working, 0, top, working.width, newH)
            } else {
                val newW = (working.height * targetAspect).roundToInt().coerceAtLeast(120)
                val left = ((working.width - newW) / 2).coerceAtLeast(0)
                Bitmap.createBitmap(working, left, 0, newW, working.height)
            }
            if (working !== source) working.recycle()
            working = xpanBitmap
        }

        // 3. Apply ColorMatrix filter pass
        val graded = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(graded)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix(filter.colorMatrix))
        }
        canvas.drawBitmap(working, 0f, 0f, paint)
        if (working !== source) working.recycle()

        // 4. Apply simulated variable-aperture DOF blur ONLY when user explicitly selects Portrait Mode
        val finalBitmap = if (enablePortraitBokeh && brandMode == BrandMode.IPHONE && iphoneApertureFStop < 3.6f) {
            applySimulatedApertureBokeh(
                sharpBitmap = graded,
                fStop = iphoneApertureFStop,
                focusNormalized = focusPointNormalized ?: (0.5f to 0.5f)
            ).also { graded.recycle() }
        } else {
            graded
        }

        // 5. Apply optical vignette only when enabled (disabled in iPhone mode for sharp edge-to-edge frames)
        if (enableVignette && brandMode != BrandMode.IPHONE && filter.vignetteStrength > 0.01f) {
            val vigCanvas = Canvas(finalBitmap)
            val cx = finalBitmap.width / 2f
            val cy = finalBitmap.height / 2f
            val radius = max(cx, cy) * 1.28f
            val edgeAlpha = (filter.vignetteStrength * 210f).roundToInt().coerceIn(0, 190)
            val vigPaint = Paint().apply {
                shader = RadialGradient(
                    cx, cy, radius,
                    intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(edgeAlpha, 0, 0, 0)),
                    floatArrayOf(0f, 0.52f, 1f),
                    Shader.TileMode.CLAMP
                )
            }
            vigCanvas.drawRect(0f, 0f, finalBitmap.width.toFloat(), finalBitmap.height.toFloat(), vigPaint)
        }

        return finalBitmap
    }

    private fun applySimulatedApertureBokeh(
        sharpBitmap: Bitmap,
        fStop: Float,
        focusNormalized: Pair<Float, Float>
    ): Bitmap {
        val blurStrength = ((4.0f - fStop) / (4.0f - 1.48f)).coerceIn(0f, 1f)
        val radius = (blurStrength * 14f).roundToInt().coerceIn(2, 14)

        val quarterW = (sharpBitmap.width / 4).coerceAtLeast(64)
        val quarterH = (sharpBitmap.height / 4).coerceAtLeast(64)
        val small = Bitmap.createScaledBitmap(sharpBitmap, quarterW, quarterH, true)
        val blurredSmall = boxBlur(small, radius)
        small.recycle()

        val blurredFull = Bitmap.createScaledBitmap(blurredSmall, sharpBitmap.width, sharpBitmap.height, true)
        blurredSmall.recycle()

        // Create radial alpha mask: center around focus point stays 100% sharp, outer field blends smooth bokeh
        val out = sharpBitmap.copy(Bitmap.Config.ARGB_8888, true)
        val maskOverlay = Bitmap.createBitmap(sharpBitmap.width, sharpBitmap.height, Bitmap.Config.ARGB_8888)
        val maskCanvas = Canvas(maskOverlay)

        val fx = focusNormalized.first.coerceIn(0.1f, 0.9f) * sharpBitmap.width
        val fy = focusNormalized.second.coerceIn(0.1f, 0.9f) * sharpBitmap.height
        val clearRadius = min(sharpBitmap.width, sharpBitmap.height) * (0.24f + (1f - blurStrength) * 0.16f)
        val outerRadius = max(sharpBitmap.width, sharpBitmap.height) * 0.65f

        val blurPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        maskCanvas.drawBitmap(blurredFull, 0f, 0f, blurPaint)
        blurredFull.recycle()

        val punchOutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
            shader = RadialGradient(
                fx, fy, outerRadius,
                intArrayOf(Color.BLACK, Color.BLACK, Color.TRANSPARENT),
                floatArrayOf(0f, (clearRadius / outerRadius).coerceIn(0.15f, 0.65f), 1f),
                Shader.TileMode.CLAMP
            )
        }
        maskCanvas.drawRect(0f, 0f, sharpBitmap.width.toFloat(), sharpBitmap.height.toFloat(), punchOutPaint)

        val composeCanvas = Canvas(out)
        composeCanvas.drawBitmap(maskOverlay, 0f, 0f, null)
        maskOverlay.recycle()
        return out
    }

    /**
     * Fast O(N) sliding-window separable box blur in pure Kotlin (no RenderScript dependency).
     */
    private fun boxBlur(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        val temp = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        val div = radius * 2 + 1

        // Horizontal pass
        for (y in 0 until h) {
            val rowOffset = y * w
            var rSum = 0; var gSum = 0; var bSum = 0
            for (k in -radius..radius) {
                val px = pixels[rowOffset + k.coerceIn(0, w - 1)]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (x in 0 until w) {
                temp[rowOffset + x] = (0xFF shl 24) or
                    ((rSum / div) shl 16) or
                    ((gSum / div) shl 8) or
                    (bSum / div)

                val addPx = pixels[rowOffset + (x + radius + 1).coerceAtMost(w - 1)]
                val subPx = pixels[rowOffset + (x - radius).coerceAtLeast(0)]
                rSum += ((addPx shr 16) and 0xFF) - ((subPx shr 16) and 0xFF)
                gSum += ((addPx shr 8) and 0xFF) - ((subPx shr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (subPx and 0xFF)
            }
        }

        // Vertical pass
        for (x in 0 until w) {
            var rSum = 0; var gSum = 0; var bSum = 0
            for (k in -radius..radius) {
                val px = temp[k.coerceIn(0, h - 1) * w + x]
                rSum += (px shr 16) and 0xFF
                gSum += (px shr 8) and 0xFF
                bSum += px and 0xFF
            }
            for (y in 0 until h) {
                pixels[y * w + x] = (0xFF shl 24) or
                    ((rSum / div) shl 16) or
                    ((gSum / div) shl 8) or
                    (bSum / div)

                val addPx = temp[(y + radius + 1).coerceAtMost(h - 1) * w + x]
                val subPx = temp[(y - radius).coerceAtLeast(0) * w + x]
                rSum += ((addPx shr 16) and 0xFF) - ((subPx shr 16) and 0xFF)
                gSum += ((addPx shr 8) and 0xFF) - ((subPx shr 8) and 0xFF)
                bSum += (addPx and 0xFF) - (subPx and 0xFF)
            }
        }

        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }
}
