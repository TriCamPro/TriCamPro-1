package com.tricampro.camera.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.SegmentationMask
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Offline on-device Portrait bokeh engine powered by ML Kit Selfie Segmentation.
 *
 * Keeps the detected foreground subject razor-sharp and applies a smooth 2-pass separable
 * Gaussian-approximated background blur behind the subject driven by the f/1.48–f/4.0 slider.
 * Falls back cleanly to a gentle center-focus optical falloff when no person is in frame.
 * Never adds dark edge vignettes.
 */
class PortraitBokehProcessor {

    private val segmenter: Segmenter by lazy {
        val options = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .enableRawSizeMask()
            .build()
        Segmentation.getClient(options)
    }

    @Volatile
    private var isClosed = false

    suspend fun applySubjectBokeh(
        sharpBitmap: Bitmap,
        fStop: Float,
        focusNormalized: Pair<Float, Float>
    ): Bitmap {
        val blurStrength = ((4.0f - fStop) / (4.0f - 1.48f)).coerceIn(0f, 1f)
        if (blurStrength < 0.04f || isClosed) return sharpBitmap

        val mask = runSegmentationSafe(sharpBitmap)

        return withContext(Dispatchers.Default) {
            val blurRadius = (3f + blurStrength * 13f).roundToInt().coerceIn(2, 16)

            // Downsample to quarter-scale for creamy, fast O(N) 2-pass Gaussian blur
            val quarterW = (sharpBitmap.width / 4).coerceAtLeast(64)
            val quarterH = (sharpBitmap.height / 4).coerceAtLeast(64)
            val small = Bitmap.createScaledBitmap(sharpBitmap, quarterW, quarterH, true)
            val blurredSmall = gaussianApproxBlur(small, radius = blurRadius, passes = 2)
            small.recycle()

            val blurredFull = Bitmap.createScaledBitmap(
                blurredSmall,
                sharpBitmap.width,
                sharpBitmap.height,
                true
            )
            blurredSmall.recycle()

            val subjectMaskBitmap = mask?.let { buildFeatheredForegroundMask(it) }

            val out = sharpBitmap.copy(Bitmap.Config.ARGB_8888, true)
            val blurLayer = Bitmap.createBitmap(
                sharpBitmap.width,
                sharpBitmap.height,
                Bitmap.Config.ARGB_8888
            )
            val blurCanvas = Canvas(blurLayer)
            blurCanvas.drawBitmap(blurredFull, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG))
            blurredFull.recycle()

            if (subjectMaskBitmap != null) {
                // Punch detected subject cleanly out of the blurred background layer
                val scaledMask = Bitmap.createScaledBitmap(
                    subjectMaskBitmap,
                    sharpBitmap.width,
                    sharpBitmap.height,
                    true
                )
                subjectMaskBitmap.recycle()

                val punchPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                }
                blurCanvas.drawBitmap(scaledMask, 0f, 0f, punchPaint)
                scaledMask.recycle()
            } else {
                // Clean optical center-focus falloff fallback when no person is in frame
                val fx = focusNormalized.first.coerceIn(0.15f, 0.85f) * sharpBitmap.width
                val fy = focusNormalized.second.coerceIn(0.15f, 0.85f) * sharpBitmap.height
                val minDim = min(sharpBitmap.width, sharpBitmap.height).toFloat()
                val maxDim = max(sharpBitmap.width, sharpBitmap.height).toFloat()
                val clearRadius = minDim * (0.28f + (1f - blurStrength) * 0.14f)
                val falloffRadius = maxDim * 0.62f

                val punchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT)
                    shader = RadialGradient(
                        fx,
                        fy,
                        falloffRadius,
                        intArrayOf(
                            Color.BLACK,
                            Color.BLACK,
                            Color.argb(140, 0, 0, 0),
                            Color.TRANSPARENT
                        ),
                        floatArrayOf(
                            0f,
                            (clearRadius / falloffRadius).coerceIn(0.18f, 0.55f),
                            ((clearRadius + falloffRadius * 0.28f) / falloffRadius).coerceIn(0.35f, 0.85f),
                            1f
                        ),
                        Shader.TileMode.CLAMP
                    )
                }
                blurCanvas.drawRect(
                    0f,
                    0f,
                    sharpBitmap.width.toFloat(),
                    sharpBitmap.height.toFloat(),
                    punchPaint
                )
            }

            // Composite blurred background strictly behind the sharp subject
            Canvas(out).drawBitmap(blurLayer, 0f, 0f, null)
            blurLayer.recycle()
            out
        }
    }

    private suspend fun runSegmentationSafe(bitmap: Bitmap): SegmentationMask? {
        if (isClosed) return null
        // Feed a capped-size copy into ML Kit for speed and safe RAM footprint on Galaxy A30
        val maxSegSide = 768
        val maxSide = max(bitmap.width, bitmap.height)
        val segBitmap = if (maxSide > maxSegSide) {
            val scale = maxSegSide.toFloat() / maxSide
            val w = (bitmap.width * scale).roundToInt().coerceAtLeast(64)
            val h = (bitmap.height * scale).roundToInt().coerceAtLeast(64)
            Bitmap.createScaledBitmap(bitmap, w, h, true)
        } else {
            bitmap
        }
        val shouldRecycleSegBitmap = segBitmap !== bitmap

        return try {
            suspendCancellableCoroutine { cont ->
                val inputImage = InputImage.fromBitmap(segBitmap, 0)
                segmenter.process(inputImage)
                    .addOnSuccessListener { mask ->
                        if (cont.isActive) cont.resume(mask)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            }
        } catch (_: Throwable) {
            null
        } finally {
            if (shouldRecycleSegBitmap) {
                segBitmap.recycle()
            }
        }
    }

    /**
     * Converts ML Kit float confidence buffer into a smooth feathered ARGB alpha mask where:
     * - alpha = 255 -> foreground subject (kept 100% sharp)
     * - alpha = 0   -> background (receives full Gaussian bokeh)
     * Returns null when no meaningful foreground subject is detected.
     */
    private fun buildFeatheredForegroundMask(mask: SegmentationMask): Bitmap? {
        val mw = mask.width
        val mh = mask.height
        if (mw <= 0 || mh <= 0) return null

        val byteBuffer = mask.buffer
        byteBuffer.rewind()
        byteBuffer.order(ByteOrder.nativeOrder())

        val total = mw * mh
        if (byteBuffer.remaining() < total * 4) return null

        val pixels = IntArray(total)
        var fgCount = 0

        for (i in 0 until total) {
            val conf = byteBuffer.float.coerceIn(0f, 1f)
            if (conf >= 0.50f) fgCount++

            // Smoothstep feathering between 0.34 and 0.72 avoids harsh cutout halos around hair/shoulders
            val t = ((conf - 0.34f) / (0.72f - 0.34f)).coerceIn(0f, 1f)
            val smooth = t * t * (3f - 2f * t)
            val alpha = (smooth * 255f).roundToInt().coerceIn(0, 255)
            pixels[i] = alpha shl 24
        }

        val fgFraction = fgCount.toFloat() / total.toFloat()
        // Reject empty masks (no person) or nearly full-frame false positives
        if (fgFraction < 0.03f || fgFraction > 0.96f) return null

        return Bitmap.createBitmap(pixels, mw, mh, Bitmap.Config.ARGB_8888)
    }

    fun close() {
        isClosed = true
        runCatching { segmenter.close() }
    }

    companion object {
        /**
         * Fast O(N) multi-pass separable box blur approximating a true smooth Gaussian kernel
         * without RenderScript or native allocations.
         */
        fun gaussianApproxBlur(src: Bitmap, radius: Int, passes: Int = 2): Bitmap {
            val w = src.width
            val h = src.height
            var pixels = IntArray(w * h)
            val temp = IntArray(w * h)
            src.getPixels(pixels, 0, w, 0, 0, w, h)
            val safeRadius = radius.coerceIn(1, 24)
            val div = safeRadius * 2 + 1

            repeat(passes.coerceIn(1, 3)) {
                // Horizontal sliding window pass
                for (y in 0 until h) {
                    val rowOffset = y * w
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (k in -safeRadius..safeRadius) {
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

                        val addPx = pixels[rowOffset + (x + safeRadius + 1).coerceAtMost(w - 1)]
                        val subPx = pixels[rowOffset + (x - safeRadius).coerceAtLeast(0)]
                        rSum += ((addPx shr 16) and 0xFF) - ((subPx shr 16) and 0xFF)
                        gSum += ((addPx shr 8) and 0xFF) - ((subPx shr 8) and 0xFF)
                        bSum += (addPx and 0xFF) - (subPx and 0xFF)
                    }
                }

                // Vertical sliding window pass
                for (x in 0 until w) {
                    var rSum = 0
                    var gSum = 0
                    var bSum = 0
                    for (k in -safeRadius..safeRadius) {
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

                        val addPx = temp[(y + safeRadius + 1).coerceAtMost(h - 1) * w + x]
                        val subPx = temp[(y - safeRadius).coerceAtLeast(0) * w + x]
                        rSum += ((addPx shr 16) and 0xFF) - ((subPx shr 16) and 0xFF)
                        gSum += ((addPx shr 8) and 0xFF) - ((subPx shr 8) and 0xFF)
                        bSum += (addPx and 0xFF) - (subPx and 0xFF)
                    }
                }
            }

            return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        }
    }
}
