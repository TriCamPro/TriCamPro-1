package com.tricampro.camera.processing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import androidx.exifinterface.media.ExifInterface
import java.io.ByteArrayInputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Lightweight horizontal panorama stitcher designed for Samsung Galaxy A30 (3GB RAM).
 * - Decodes sequential JPEG frames safely capped at <= 960px working height
 * - Aligns consecutive frames via fast middle-band grayscale SAD strip matching
 * - Blends overlapping seams smoothly with linear alpha feathering and trims vertical drift edges
 */
object PanoramaStitcher {

    private const val MAX_FRAME_HEIGHT = 960
    private const val MAX_CANVAS_WIDTH = 4800

    private data class AlignmentShift(val dx: Int, val dy: Int)

    fun stitchHorizontal(
        rawFrames: List<ByteArray>,
        isFrontCamera: Boolean
    ): Bitmap {
        if (rawFrames.isEmpty()) error("No panorama frames captured")
        if (rawFrames.size == 1) {
            return decodeScaled(rawFrames.first(), isFrontCamera)
        }

        val decoded = rawFrames.map { decodeScaled(it, isFrontCamera) }
        val targetH = decoded.minOf { it.height }.coerceAtMost(MAX_FRAME_HEIGHT)
        val frames = decoded.map { bmp ->
            if (bmp.height == targetH) {
                bmp
            } else {
                val scale = targetH.toFloat() / bmp.height.toFloat()
                val nw = (bmp.width * scale).roundToInt().coerceAtLeast(64)
                Bitmap.createScaledBitmap(bmp, nw, targetH, true).also {
                    if (it !== bmp) bmp.recycle()
                }
            }
        }

        if (frames.size == 1) return frames.first()

        // Estimate pairwise (dx, dy) between consecutive left-to-right frames
        val offsetsX = IntArray(frames.size)
        val offsetsY = IntArray(frames.size)
        for (i in 1 until frames.size) {
            val shift = estimateHorizontalShift(frames[i - 1], frames[i])
            offsetsX[i] = offsetsX[i - 1] + shift.dx
            offsetsY[i] = offsetsY[i - 1] + shift.dy
        }

        // Compute horizontal bounds and safe common vertical crop band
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

        // Draw first frame as base layer
        val firstY = offsetsY[0] - maxYOffset
        canvas.drawBitmap(frames[0], offsetsX[0].toFloat(), firstY.toFloat(), paint)

        // Composite each subsequent frame with smooth linear alpha feather across the overlap seam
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

        frames.forEach { it.recycle() }
        return output
    }

    /**
     * Applies a smooth transparent-to-opaque horizontal gradient along the left overlap edge
     * so adjacent panorama frames blend seamlessly without visible hard seam lines.
     */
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
     * Estimates horizontal translation (dx) and small vertical shake (dy) between two frames
     * using fast subsampled grayscale SAD matching across a central vertical strip.
     */
    private fun estimateHorizontalShift(prev: Bitmap, curr: Bitmap): AlignmentShift {
        val w = min(prev.width, curr.width)
        val h = min(prev.height, curr.height)

        // Subsample for very fast matching on Exynos 7904 CPU
        val sampleW = 160
        val scale = sampleW.toFloat() / w.toFloat()
        val sampleH = (h * scale).roundToInt().coerceAtLeast(64)

        val prevSmall = Bitmap.createScaledBitmap(prev, sampleW, sampleH, true)
        val currSmall = Bitmap.createScaledBitmap(curr, sampleW, sampleH, true)

        val prevLuma = toGrayscale(prevSmall)
        val currLuma = toGrayscale(currSmall)
        prevSmall.recycle()
        currSmall.recycle()

        // Match a narrow vertical patch from the left side of curr against the right side of prev
        val patchW = (sampleW * 0.20f).roundToInt().coerceIn(18, 36)
        val currStartX = (sampleW * 0.06f).roundToInt()
        val yMargin = (sampleH * 0.16f).roundToInt()
        val maxDy = 4

        val minDx = (sampleW * 0.18f).roundToInt()
        val maxDx = (sampleW * 0.72f).roundToInt()

        var bestDx = (sampleW * 0.35f).roundToInt()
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
                        val diff = abs(prevLuma[prevRow + prevStartX + x] - currLuma[currRow + currStartX + x])
                        sad += diff
                        count++
                    }
                }
                if (count > 0) {
                    val avg = sad * 100L / count
                    // Slight preference for smaller vertical drift
                    val penalized = avg + abs(dy) * 4L
                    if (penalized < bestScore) {
                        bestScore = penalized
                        bestDx = dx
                        bestDy = dy
                    }
                }
            }
        }

        val fullDx = (bestDx / scale).roundToInt().coerceIn((w * 0.16f).roundToInt(), (w * 0.78f).roundToInt())
        val fullDy = (bestDy / scale).roundToInt().coerceIn(-18, 18)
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
