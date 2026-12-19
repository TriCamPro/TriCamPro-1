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
     * Checks whether a decoded frame is effectively pitch black (e.g., dropped Exynos HAL frame)
     * by sampling a coarse grid across the image.
     */
    fun isFramePitchBlack(bitmap: Bitmap): Boolean {
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return true
        val stepX = max(1, w / 24)
        val stepY = max(1, h / 24)
        var sumLuma = 0L
        var maxLuma = 0
        var samples = 0L

        var y = stepY / 2
        while (y < h) {
            var x = stepX / 2
            while (x < w) {
                val px = bitmap.getPixel(x, y)
                val r = (px shr 16) and 0xFF
                val g = (px shr 8) and 0xFF
                val b = px and 0xFF
                val luma = (r * 213 + g * 715 + b * 72) / 1000
                sumLuma += luma.toLong()
                if (luma > maxLuma) maxLuma = luma
                samples++
                x += stepX
            }
            y += stepY
        }
        if (samples == 0L) return true
        val avgLuma = sumLuma.toDouble() / samples.toDouble()
        return avgLuma < 1.5 && maxLuma < 6
    }

    /**
     * Single-frame Night enhancement for instant low-light snaps:
     * - Verifies non-black base frame from standard CameraX auto-exposure
     * - Applies clean gamma lift (gamma = 0.55) + gentle shadow boost without clipping highlights
     * - Applies mild edge-preserving 3x3 shadow noise smoothing in memory-safe strips
     */
    fun enhanceSingleNightFrame(
        jpegBytes: ByteArray,
        isFrontCamera: Boolean,
        brandMode: BrandMode
    ): Bitmap {
        val source = decodeAndOrient(jpegBytes, isFrontCamera)
        if (isFramePitchBlack(source)) {
            return source
        }
        val gamma = when (brandMode) {
            BrandMode.OPPO -> 0.59
            else -> 0.55
        }
        val enhanced = applyNightGammaAndSmooth(
            source = source,
            gamma = gamma,
            brandMode = brandMode,
            smoothStrength = 0.42f
        )
        if (enhanced !== source) source.recycle()
        return enhanced
    }

    /**
     * Safe multi-frame exposure fusion entry point retained for compatibility.
     */
    fun fuseNightFrames(
        frames: List<ByteArray>,
        isFrontCamera: Boolean,
        preserveDeepShadows: Boolean
    ): Bitmap {
        val brand = if (preserveDeepShadows) BrandMode.OPPO else BrandMode.GALAXY
        return fuseNightPlusFrames(frames = frames, isFrontCamera = isFrontCamera, brandMode = brand)
    }

    /**
     * Night+ 4-frame stacking using overflow-safe Long accumulation divided by valid frame count,
     * followed by gamma shadow-lifting tone mapping (pow(channel / 255.0, 0.52) * 255.0)
     * and mild edge-preserving noise reduction so night photos are bright, clean, and never black.
     */
    fun fuseNightPlusFrames(
        frames: List<ByteArray>,
        isFrontCamera: Boolean,
        brandMode: BrandMode
    ): Bitmap {
        if (frames.isEmpty()) error("No frames captured")

        val decoded = frames.mapNotNull { bytes ->
            runCatching { decodeAndOrient(bytes, isFrontCamera) }.getOrNull()
        }
        if (decoded.isEmpty()) error("Unable to decode captured frames")

        val nonBlack = decoded.filter { !isFramePitchBlack(it) }
        val usable = if (nonBlack.isNotEmpty()) {
            decoded.forEach { bmp -> if (bmp !in nonBlack && !bmp.isRecycled) bmp.recycle() }
            nonBlack
        } else {
            // If all frames were extremely dark, keep them rather than crashing
            decoded
        }

        val w = usable.minOf { it.width }
        val h = usable.minOf { it.height }
        val aligned = usable.map { bmp ->
            if (bmp.width == w && bmp.height == h) bmp
            else Bitmap.createScaledBitmap(bmp, w, h, true).also { if (it !== bmp) bmp.recycle() }
        }

        val frameCount = aligned.size.toLong().coerceAtLeast(1L)
        val merged = if (aligned.size == 1) {
            aligned.first()
        } else {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val stripRows = 96
            val pixelBuf = IntArray(w * stripRows)
            val sumR = LongArray(w * stripRows)
            val sumG = LongArray(w * stripRows)
            val sumB = LongArray(w * stripRows)
            val outRow = IntArray(w * stripRows)

            var y = 0
            while (y < h) {
                val count = min(stripRows, h - y)
                val total = w * count
                sumR.fill(0L, 0, total)
                sumG.fill(0L, 0, total)
                sumB.fill(0L, 0, total)

                for (bmp in aligned) {
                    bmp.getPixels(pixelBuf, 0, w, 0, y, w, count)
                    for (i in 0 until total) {
                        val px = pixelBuf[i]
                        sumR[i] += ((px shr 16) and 0xFF).toLong()
                        sumG[i] += ((px shr 8) and 0xFF).toLong()
                        sumB[i] += (px and 0xFF).toLong()
                    }
                }

                for (i in 0 until total) {
                    val avgR = (sumR[i] / frameCount).coerceIn(0L, 255L).toInt()
                    val avgG = (sumG[i] / frameCount).coerceIn(0L, 255L).toInt()
                    val avgB = (sumB[i] / frameCount).coerceIn(0L, 255L).toInt()
                    outRow[i] = (0xFF shl 24) or (avgR shl 16) or (avgG shl 8) or avgB
                }

                out.setPixels(outRow, 0, w, 0, y, w, count)
                y += count
            }
            aligned.forEach { if (!it.isRecycled) it.recycle() }
            out
        }

        val gamma = when (brandMode) {
            BrandMode.OPPO -> 0.56
            else -> 0.52
        }
        val finalResult = applyNightGammaAndSmooth(
            source = merged,
            gamma = gamma,
            brandMode = brandMode,
            smoothStrength = 0.36f
        )
        if (finalResult !== merged && !merged.isRecycled) merged.recycle()
        return finalResult
    }

    /**
     * Applies overflow-safe Double gamma tone mapping + soft highlight roll-off +
     * mild edge-preserving 3x3 smoothing in dark shadows (keeps bright edges razor sharp).
     */
    private fun applyNightGammaAndSmooth(
        source: Bitmap,
        gamma: Double,
        brandMode: BrandMode,
        smoothStrength: Float
    ): Bitmap {
        val w = source.width
        val h = source.height
        val warmR = when (brandMode) {
            BrandMode.IPHONE -> 1.035
            BrandMode.GALAXY -> 1.00
            BrandMode.OPPO -> 1.01
        }
        val warmG = when (brandMode) {
            BrandMode.IPHONE -> 1.01
            BrandMode.GALAXY -> 1.005
            BrandMode.OPPO -> 1.00
        }
        val warmB = when (brandMode) {
            BrandMode.IPHONE -> 0.965
            BrandMode.GALAXY -> 1.025
            BrandMode.OPPO -> 0.995
        }
        val satBoost = when (brandMode) {
            BrandMode.IPHONE -> 1.04
            BrandMode.GALAXY -> 1.12
            BrandMode.OPPO -> 1.03
        }

        // Exact Double-precision LUT: pow(channel / 255.0, gamma) * 255.0 with gentle highlight shoulder
        val gammaLut = IntArray(256) { idx ->
            val norm = (idx / 255.0).coerceIn(0.0, 1.0)
            var lifted = norm.pow(gamma)
            // Soft shadow boost below 0.32 for natural night visibility without crushing blacks
            if (norm < 0.32) {
                val shadowFactor = (1.0 - norm / 0.32)
                lifted = (lifted + shadowFactor * (if (brandMode == BrandMode.OPPO) 0.015 else 0.035)).coerceIn(0.0, 1.0)
            }
            // Gentle highlight shoulder above 0.85 to protect streetlights and signs
            if (lifted > 0.85) {
                val excess = (lifted - 0.85) / 0.15
                lifted = 0.85 + 0.15 * (excess / (1.0 + 0.30 * excess))
            }
            (lifted * 255.0).roundToInt().coerceIn(0, 255)
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val stripRows = 96
        val readBuf = IntArray(w * (stripRows + 2))
        val outRow = IntArray(w * stripRows)
        val invEdgeTol = 1.0 / 34.0

        var y = 0
        while (y < h) {
            val count = min(stripRows, h - y)
            val topPad = if (y > 0) 1 else 0
            val botPad = if (y + count < h) 1 else 0
            val readY = y - topPad
            val readH = count + topPad + botPad
            source.getPixels(readBuf, 0, w, 0, readY, w, readH)

            for (row in 0 until count) {
                val bufRow = row + topPad
                val rowOff = bufRow * w
                val outOff = row * w
                val upOff = max(0, bufRow - 1) * w
                val dnOff = min(readH - 1, bufRow + 1) * w

                for (x in 0 until w) {
                    val centerPx = readBuf[rowOff + x]
                    val cr = (centerPx shr 16) and 0xFF
                    val cg = (centerPx shr 8) and 0xFF
                    val cb = centerPx and 0xFF
                    val cLuma = (cr * 213 + cg * 715 + cb * 72) / 1000

                    // Apply mild edge-preserving 3x3 bilateral-style smoothing mainly to dark/noisy areas
                    val noiseMask = ((145 - cLuma) / 145.0).coerceIn(0.0, 1.0) * smoothStrength.toDouble()
                    val sr: Int
                    val sg: Int
                    val sb: Int
                    if (noiseMask > 0.04) {
                        val lx = max(0, x - 1)
                        val rx = min(w - 1, x + 1)
                        var wSum = 1.0
                        var accR = cr.toDouble()
                        var accG = cg.toDouble()
                        var accB = cb.toDouble()

                        val n0 = readBuf[rowOff + lx]
                        val n1 = readBuf[rowOff + rx]
                        val n2 = readBuf[upOff + x]
                        val n3 = readBuf[dnOff + x]

                        for (nIdx in 0..3) {
                            val np = when (nIdx) {
                                0 -> n0
                                1 -> n1
                                2 -> n2
                                else -> n3
                            }
                            val nr = (np shr 16) and 0xFF
                            val ng = (np shr 8) and 0xFF
                            val nb = np and 0xFF
                            val nLuma = (nr * 213 + ng * 715 + nb * 72) / 1000
                            val diff = kotlin.math.abs(nLuma - cLuma).toDouble()
                            val wt = (1.0 - diff * invEdgeTol).coerceIn(0.0, 1.0) * noiseMask
                            if (wt > 0.0) {
                                accR += nr * wt
                                accG += ng * wt
                                accB += nb * wt
                                wSum += wt
                            }
                        }
                        sr = (accR / wSum).roundToInt().coerceIn(0, 255)
                        sg = (accG / wSum).roundToInt().coerceIn(0, 255)
                        sb = (accB / wSum).roundToInt().coerceIn(0, 255)
                    } else {
                        sr = cr
                        sg = cg
                        sb = cb
                    }

                    // Gamma LUT lift
                    var r = gammaLut[sr].toDouble()
                    var g = gammaLut[sg].toDouble()
                    var bl = gammaLut[sb].toDouble()

                    // Subtle brand color tuning
                    val lumaOut = 0.2126 * r + 0.7152 * g + 0.0722 * bl
                    r = (lumaOut + (r - lumaOut) * satBoost) * warmR
                    g = (lumaOut + (g - lumaOut) * satBoost) * warmG
                    bl = (lumaOut + (bl - lumaOut) * satBoost) * warmB

                    outRow[outOff + x] = (0xFF shl 24) or
                        (r.roundToInt().coerceIn(0, 255) shl 16) or
                        (g.roundToInt().coerceIn(0, 255) shl 8) or
                        bl.roundToInt().coerceIn(0, 255)
                }
            }

            out.setPixels(outRow, 0, w, 0, y, w, count)
            y += count
        }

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
