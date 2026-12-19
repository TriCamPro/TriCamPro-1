package com.tricampro.camera.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.exifinterface.media.ExifInterface
import org.opencv.android.OpenCVLoader
import org.opencv.android.Utils
import org.opencv.core.Mat
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Seamless horizontal panorama stitcher optimized for continuous ImageAnalysis sweeps (0°..240°):
 * 1. Primary path: Initializes OpenCV 4.9.0 (OpenCVLoader.initLocal()) and invokes
 *    org.opencv.stitching.Stitcher(PANORAMA) safely when available.
 * 2. Automatic fallback: Pixel-aligned horizontal SAD strip matching with smooth linear
 *    cross-fade feather blending across overlap seams (handles up to 31 frames safely on Galaxy A30).
 * 3. Always auto-crops dark/black wedge edges cleanly before returning the final panorama.
 */
object PanoramaStitcher {

    private const val MAX_FRAME_HEIGHT = 760
    private const val MAX_CANVAS_WIDTH = 5600

    @Volatile
    private var openCvInitialized: Boolean? = null

    private data class AlignmentShift(val dx: Int, val dy: Int)

    private fun ensureOpenCvLoaded(): Boolean {
        openCvInitialized?.let { return it }
        val loaded = runCatching { OpenCVLoader.initLocal() }.getOrDefault(false)
        openCvInitialized = loaded
        return loaded
    }

    /**
     * Stitches continuous ImageAnalysis frames collected every ~8° of yaw sweep.
     * Reverses frame order when sweeping right-to-left so left-to-right geometry stays exact.
     */
    fun stitchSweepFrames(
        frames: List<Bitmap>,
        sweepLeftToRight: Boolean
    ): Bitmap {
        if (frames.isEmpty()) error("No panorama frames captured")
        val normalized = normalizeFrameHeights(
            rawFrames = if (sweepLeftToRight) frames else frames.asReversed(),
            maxHeight = MAX_FRAME_HEIGHT
        )
        if (normalized.size == 1) return normalized.first()

        val stitched = tryOpenCvStitcher(normalized)
            ?: stitchBitmapsWithFeatherFallback(normalized)

        val cropped = cropBlackEdges(stitched)
        if (cropped !== stitched) stitched.recycle()
        normalized.forEach { if (!it.isRecycled && it !== cropped) it.recycle() }
        return cropped
    }

    fun stitchHorizontal(
        rawFrames: List<ByteArray>,
        isFrontCamera: Boolean
    ): Bitmap {
        if (rawFrames.isEmpty()) error("No panorama frames captured")
        val decoded = rawFrames.map { decodeScaled(it, isFrontCamera) }
        return try {
            stitchSweepFrames(decoded, sweepLeftToRight = true)
        } finally {
            decoded.forEach { if (!it.isRecycled) it.recycle() }
        }
    }

    /**
     * Invokes org.opencv.stitching.Stitcher via reflection so builds succeed cleanly
     * against both the standard Maven Central org.opencv:opencv:4.9.0 AAR and custom
     * OpenCV SDK builds that include Java stitching wrappers.
     */
    private fun tryOpenCvStitcher(frames: List<Bitmap>): Bitmap? {
        if (!ensureOpenCvLoaded()) return null
        if (frames.size < 2) return null

        val mats = ArrayList<Mat>(frames.size)
        var resultMat: Mat? = null
        return try {
            val stitcherClass = Class.forName("org.opencv.stitching.Stitcher")
            val panoramaMode = runCatching {
                stitcherClass.getField("PANORAMA").getInt(null)
            }.getOrDefault(0)
            val okStatus = runCatching {
                stitcherClass.getField("OK").getInt(null)
            }.getOrDefault(0)

            val createMethod = stitcherClass.getMethod("create", Int::class.javaPrimitiveType)
            val stitcher = createMethod.invoke(null, panoramaMode) ?: return null

            // Cap OpenCV input frame count slightly on 3GB RAM devices to avoid native OOM
            val sampleStep = if (frames.size > 18) 2 else 1
            val openCvFrames = if (sampleStep > 1) {
                frames.filterIndexed { idx, _ -> idx % sampleStep == 0 || idx == frames.lastIndex }
            } else {
                frames
            }

            for (bmp in openCvFrames) {
                val m = Mat()
                Utils.bitmapToMat(bmp, m)
                mats.add(m)
            }

            resultMat = Mat()
            val stitchMethod = stitcherClass.getMethod("stitch", List::class.java, Mat::class.java)
            val status = (stitchMethod.invoke(stitcher, mats, resultMat) as? Int) ?: -1

            if (status == okStatus && !resultMat.empty() && resultMat.cols() > 64 && resultMat.rows() > 64) {
                val outBmp = Bitmap.createBitmap(
                    resultMat.cols(),
                    resultMat.rows(),
                    Bitmap.Config.ARGB_8888
                )
                Utils.matToBitmap(resultMat, outBmp)
                outBmp
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            mats.forEach { runCatching { it.release() } }
            runCatching { resultMat?.release() }
        }
    }

    /**
     * Memory-safe pixel-aligned horizontal fallback stitcher with smooth linear cross-fade
     * feather blending across overlap seams.
     */
    private fun stitchBitmapsWithFeatherFallback(frames: List<Bitmap>): Bitmap {
        val targetH = frames.minOf { it.height }.coerceAtMost(MAX_FRAME_HEIGHT)
        val offsetsX = IntArray(frames.size)
        val offsetsY = IntArray(frames.size)

        for (i in 1 until frames.size) {
            val shift = estimateHorizontalShift(frames[i - 1], frames[i])
            offsetsX[i] = offsetsX[i - 1] + shift.dx
            offsetsY[i] = offsetsY[i - 1] + shift.dy
        }

        val minYOffset = offsetsY.minOrNull() ?: 0
        val maxYOffset = offsetsY.maxOrNull() ?: 0
        val cropTop = max(0, maxYOffset - minYOffset)
        val finalH = (targetH - cropTop).coerceAtLeast((targetH * 0.65f).roundToInt().coerceAtLeast(160))

        val lastFrame = frames.last()
        val rawTotalW = (offsetsX.last() + lastFrame.width).coerceAtLeast(frames.first().width)

        val scaleDown = if (rawTotalW > MAX_CANVAS_WIDTH) {
            MAX_CANVAS_WIDTH.toFloat() / rawTotalW.toFloat()
        } else {
            1f
        }

        val outW = (rawTotalW * scaleDown).roundToInt().coerceAtLeast(160)
        val outH = (finalH * scaleDown).roundToInt().coerceAtLeast(120)

        val output = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        canvas.scale(scaleDown, scaleDown)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val firstY = offsetsY[0] - maxYOffset
        canvas.drawBitmap(frames[0], offsetsX[0].toFloat(), firstY.toFloat(), paint)

        for (i in 1 until frames.size) {
            val prev = frames[i - 1]
            val curr = frames[i]
            val dx = offsetsX[i] - offsetsX[i - 1]
            val overlapW = (prev.width - dx).coerceIn(16, min(prev.width, curr.width))
            val drawX = offsetsX[i].toFloat()
            val drawY = (offsetsY[i] - maxYOffset).toFloat()

            val feathered = createFeatheredFrame(curr, overlapW)
            canvas.drawBitmap(feathered, drawX, drawY, paint)
            feathered.recycle()
        }

        return output
    }

    /**
     * Cleanly trims black/transparent outer edges left by perspective warping or slight tilt drift.
     */
    private fun cropBlackEdges(bitmap: Bitmap): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 64 || h < 64) return bitmap

        val threshold = 10
        val stepX = max(1, w / 240)
        val stepY = max(1, h / 160)

        fun isContentPixel(px: Int): Boolean {
            val a = Color.alpha(px)
            if (a < 200) return false
            val r = Color.red(px)
            val g = Color.green(px)
            val b = Color.blue(px)
            return r > threshold || g > threshold || b > threshold
        }

        var top = 0
        var bottom = h - 1
        var left = 0
        var right = w - 1

        // Find tightest vertical bounds where >= 92% of sampled pixels contain real image data
        val rowSamples = (w + stepX - 1) / stepX
        val minRowContent = (rowSamples * 0.92f).roundToInt().coerceAtLeast(1)
        while (top < h / 3) {
            var content = 0
            var x = 0
            while (x < w) {
                if (isContentPixel(bitmap.getPixel(x, top))) content++
                x += stepX
            }
            if (content >= minRowContent) break
            top += 2
        }
        while (bottom > h * 2 / 3) {
            var content = 0
            var x = 0
            while (x < w) {
                if (isContentPixel(bitmap.getPixel(x, bottom))) content++
                x += stepX
            }
            if (content >= minRowContent) break
            bottom -= 2
        }

        val colSamples = ((bottom - top).coerceAtLeast(1) + stepY - 1) / stepY
        val minColContent = (colSamples * 0.90f).roundToInt().coerceAtLeast(1)
        while (left < w / 4) {
            var content = 0
            var y = top
            while (y <= bottom) {
                if (isContentPixel(bitmap.getPixel(left, y))) content++
                y += stepY
            }
            if (content >= minColContent) break
            left += 2
        }
        while (right > w * 3 / 4) {
            var content = 0
            var y = top
            while (y <= bottom) {
                if (isContentPixel(bitmap.getPixel(right, y))) content++
                y += stepY
            }
            if (content >= minColContent) break
            right -= 2
        }

        val cropW = right - left + 1
        val cropH = bottom - top + 1
        if (cropW < w * 0.5f || cropH < h * 0.5f || (top == 0 && left == 0 && cropW == w && cropH == h)) {
            return bitmap
        }
        return Bitmap.createBitmap(bitmap, left, top, cropW, cropH)
    }

    private fun normalizeFrameHeights(rawFrames: List<Bitmap>, maxHeight: Int): List<Bitmap> {
        val targetH = rawFrames.minOf { it.height }.coerceAtMost(maxHeight)
        return rawFrames.map { bmp ->
            if (bmp.height == targetH) {
                bmp.copy(Bitmap.Config.ARGB_8888, false)
            } else {
                val scale = targetH.toFloat() / bmp.height.toFloat()
                val nw = (bmp.width * scale).roundToInt().coerceAtLeast(64)
                Bitmap.createScaledBitmap(bmp, nw, targetH, true)
            }
        }
    }

    private fun createFeatheredFrame(frame: Bitmap, overlapWidth: Int): Bitmap {
        val copy = Bitmap.createBitmap(frame.width, frame.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(copy)
        canvas.drawBitmap(frame, 0f, 0f, null)

        val feather = overlapWidth.coerceIn(12, frame.width / 2).toFloat()
        val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = LinearGradient(
                0f, 0f, feather, 0f,
                intArrayOf(0x00000000, 0xFF000000.toInt()),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, feather, frame.height.toFloat(), maskPaint)
        return copy
    }

    /**
     * Fast subsampled grayscale SAD strip matching tuned for ~8° yaw sweep intervals.
     */
    private fun estimateHorizontalShift(prev: Bitmap, curr: Bitmap): AlignmentShift {
        val w = min(prev.width, curr.width)
        val h = min(prev.height, curr.height)

        val sampleW = 160
        val scale = sampleW.toFloat() / w.toFloat()
        val sampleH = (h * scale).roundToInt().coerceAtLeast(64)

        val prevSmall = Bitmap.createScaledBitmap(prev, sampleW, sampleH, true)
        val currSmall = Bitmap.createScaledBitmap(curr, sampleW, sampleH, true)

        val prevLuma = toGrayscale(prevSmall)
        val currLuma = toGrayscale(currSmall)
        prevSmall.recycle()
        currSmall.recycle()

        val patchW = (sampleW * 0.22f).roundToInt().coerceIn(20, 38)
        val currStartX = (sampleW * 0.05f).roundToInt()
        val yMargin = (sampleH * 0.16f).roundToInt()
        val maxDy = 4

        // Continuous ~8° video sweep frames have higher overlap (smaller dx) than discrete snaps
        val minDx = (sampleW * 0.08f).roundToInt()
        val maxDx = (sampleW * 0.58f).roundToInt()

        var bestDx = (sampleW * 0.18f).roundToInt()
        var bestDy = 0
        var bestScore = Long.MAX_VALUE

        for (dx in minDx..maxDx step 2) {
            val prevStartX = currStartX + dx
            if (prevStartX + patchW >= sampleW) break

            for (dy in -maxDy..maxDy) {
                var sad = 0L
                var count = 0
                for (y in yMargin until (sampleH - yMargin) step 2) {
                    val py = y + dy
                    if (py !in 0 until sampleH) continue
                    val currRow = y * sampleW
                    val prevRow = py * sampleW
                    for (x in 0 until patchW step 2) {
                        sad += abs(prevLuma[prevRow + prevStartX + x] - currLuma[currRow + currStartX + x])
                        count++
                    }
                }
                if (count > 0) {
                    val avg = sad * 100L / count
                    val penalized = avg + abs(dy) * 5L
                    if (penalized < bestScore) {
                        bestScore = penalized
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
        }

        val fullDx = (bestDx / scale).roundToInt().coerceIn((w * 0.08f).roundToInt(), (w * 0.65f).roundToInt())
        val fullDy = (bestDy / scale).roundToInt().coerceIn(-16, 16)
        return AlignmentShift(dx = fullDx, dy = fullDy)
    }

    private fun toGrayscale(bmp: Bitmap): IntArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val out = IntArray(w * h)
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            out[i] = (r * 30 + g * 59 + b * 11) / 100
        }
        return out
    }

    private fun decodeScaled(jpegBytes: ByteArray, isFrontCamera: Boolean): Bitmap {
        val exif = ByteArrayInputStream(jpegBytes).use { ExifInterface(it) }
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, bounds)

        var sample = 1
        val minSide = min(bounds.outWidth, bounds.outHeight)
        while (minSide / sample > MAX_FRAME_HEIGHT * 2) {
            sample *= 2
        }

        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
            ?: error("Unable to decode panorama frame")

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

        val oriented = if (matrix.isIdentity) {
            raw
        } else {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, matrix, true).also {
                if (it !== raw) raw.recycle()
            }
        }

        if (oriented.height <= MAX_FRAME_HEIGHT) return oriented
        val scale = MAX_FRAME_HEIGHT.toFloat() / oriented.height.toFloat()
        val targetW = (oriented.width * scale).roundToInt().coerceAtLeast(64)
        return Bitmap.createScaledBitmap(oriented, targetW, MAX_FRAME_HEIGHT, true).also {
            if (it !== oriented) oriented.recycle()
        }
    }
}
