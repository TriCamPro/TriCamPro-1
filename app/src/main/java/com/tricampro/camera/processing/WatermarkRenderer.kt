package com.tricampro.camera.processing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import com.tricampro.camera.model.BrandMode
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class WatermarkMetadata(
    val brandMode: BrandMode,
    val focalLengthMm: Int,
    val apertureLabel: String,
    val shutterLabel: String,
    val isoValue: Int,
    val timestampMs: Long = System.currentTimeMillis(),
    val customText: String = ""
)

object WatermarkRenderer {

    private val dateFormatter = SimpleDateFormat("yyyy.MM.dd  HH:mm", Locale.US)

    fun applyWatermark(source: Bitmap, meta: WatermarkMetadata): Bitmap {
        val w = source.width
        val h = source.height
        val footerHeight = max(140, (minOf(w, h) * 0.115f).roundToInt())

        val result = Bitmap.createBitmap(w, h + footerHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(result)
        canvas.drawBitmap(source, 0f, 0f, null)

        val dateString = dateFormatter.format(Date(meta.timestampMs))
        val topY = h.toFloat()

        when (meta.brandMode) {
            BrandMode.IPHONE -> drawIphoneWatermark(canvas, w.toFloat(), topY, footerHeight.toFloat(), meta, dateString)
            BrandMode.GALAXY -> drawGalaxyWatermark(canvas, w.toFloat(), topY, footerHeight.toFloat(), meta, dateString)
            BrandMode.OPPO -> drawOppoWatermark(canvas, w.toFloat(), topY, footerHeight.toFloat(), meta, dateString)
        }

        return result
    }

    private fun drawIphoneWatermark(
        canvas: Canvas,
        width: Float,
        topY: Float,
        footerH: Float,
        meta: WatermarkMetadata,
        dateString: String
    ) {
        val bgPaint = Paint().apply { color = Color.parseColor("#FAFAFA") }
        canvas.drawRect(0f, topY, width, topY + footerH, bgPaint)

        val dividerPaint = Paint().apply {
            color = Color.parseColor("#E5E5EA")
            strokeWidth = max(2f, footerH * 0.015f)
        }
        canvas.drawLine(0f, topY, width, topY, dividerPaint)

        val padX = footerH * 0.42f
        val centerY = topY + footerH * 0.5f

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111111")
            textSize = footerH * 0.23f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6E6E73")
            textSize = footerH * 0.165f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        val custom = meta.customText.trim()
        val iphoneTitle = if (custom.isNotEmpty()) custom else "Shot on iPhone 18 Pro Max"
        val iphoneSub = if (custom.isNotEmpty()) "Shot on iPhone 18 Pro Max · Triple-Camera" else "Triple-Camera System"

        canvas.drawText(
            iphoneTitle,
            padX,
            centerY - footerH * 0.05f,
            titlePaint
        )
        canvas.drawText(
            iphoneSub,
            padX,
            centerY + footerH * 0.22f,
            subPaint
        )

        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1C1C1E")
            textSize = footerH * 0.18f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8E8E93")
            textSize = footerH * 0.15f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        val rightX = width - padX
        canvas.drawText(
            "${meta.focalLengthMm}mm  ${meta.apertureLabel}  ${meta.shutterLabel}",
            rightX,
            centerY - footerH * 0.05f,
            specPaint
        )
        canvas.drawText(dateString, rightX, centerY + footerH * 0.22f, datePaint)
    }

    private fun drawGalaxyWatermark(
        canvas: Canvas,
        width: Float,
        topY: Float,
        footerH: Float,
        meta: WatermarkMetadata,
        dateString: String
    ) {
        val bgPaint = Paint().apply { color = Color.parseColor("#0E1117") }
        canvas.drawRect(0f, topY, width, topY + footerH, bgPaint)

        val accentPaint = Paint().apply { color = Color.parseColor("#38BDF8") }
        val padX = footerH * 0.40f
        val barWidth = max(6f, footerH * 0.045f)
        canvas.drawRect(padX, topY + footerH * 0.24f, padX + barWidth, topY + footerH * 0.76f, accentPaint)

        val centerY = topY + footerH * 0.5f
        val textX = padX + barWidth + footerH * 0.18f

        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = footerH * 0.22f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#94A3B8")
            textSize = footerH * 0.16f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        val custom = meta.customText.trim()
        val galaxyTitle = if (custom.isNotEmpty()) custom else "Samsung Galaxy S26 Ultra"
        val galaxySub = if (custom.isNotEmpty()) "Galaxy S26 Ultra · 200MP Pro Grade" else "200MP Pro Grade Camera"

        canvas.drawText(galaxyTitle, textX, centerY - footerH * 0.05f, titlePaint)
        canvas.drawText(galaxySub, textX, centerY + footerH * 0.22f, subPaint)

        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#E2E8F0")
            textSize = footerH * 0.175f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#64748B")
            textSize = footerH * 0.145f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        val rightX = width - padX
        canvas.drawText(
            "${meta.focalLengthMm}mm  ${meta.shutterLabel}  ISO ${meta.isoValue}",
            rightX,
            centerY - footerH * 0.05f,
            specPaint
        )
        canvas.drawText(dateString, rightX, centerY + footerH * 0.22f, datePaint)
    }

    private fun drawOppoWatermark(
        canvas: Canvas,
        width: Float,
        topY: Float,
        footerH: Float,
        meta: WatermarkMetadata,
        dateString: String
    ) {
        val bgPaint = Paint().apply { color = Color.WHITE }
        canvas.drawRect(0f, topY, width, topY + footerH, bgPaint)

        val padX = footerH * 0.42f
        val centerY = topY + footerH * 0.5f

        // Hasselblad signature orange square "H" badge
        val badgeSize = footerH * 0.44f
        val badgeTop = centerY - badgeSize / 2f
        val badgeRect = RectF(padX, badgeTop, padX + badgeSize, badgeTop + badgeSize)
        val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF6B00")
        }
        canvas.drawRoundRect(badgeRect, badgeSize * 0.18f, badgeSize * 0.18f, badgePaint)

        val hLetterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = badgeSize * 0.66f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val fm = hLetterPaint.fontMetrics
        val hBaseline = badgeRect.centerY() - (fm.ascent + fm.descent) / 2f
        canvas.drawText("H", badgeRect.centerX(), hBaseline, hLetterPaint)

        val textX = padX + badgeSize + footerH * 0.22f
        val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#111827")
            textSize = footerH * 0.21f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
        val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FF6B00")
            textSize = footerH * 0.155f
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }

        val custom = meta.customText.trim()
        val oppoTitle = if (custom.isNotEmpty()) custom else "OPPO Find X10 Pro Max"
        val oppoSub = if (custom.isNotEmpty()) "OPPO Find X10 Pro Max | Hasselblad" else "Co-Engineered with Hasselblad"

        canvas.drawText(oppoTitle, textX, centerY - footerH * 0.05f, titlePaint)
        canvas.drawText(oppoSub, textX, centerY + footerH * 0.22f, subPaint)

        val specPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#1F2937")
            textSize = footerH * 0.175f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        val datePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#6B7280")
            textSize = footerH * 0.145f
            textAlign = Paint.Align.RIGHT
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }

        val rightX = width - padX
        canvas.drawText(
            "${meta.focalLengthMm}mm  ${meta.apertureLabel}  ${meta.shutterLabel}  ISO ${meta.isoValue}",
            rightX,
            centerY - footerH * 0.05f,
            specPaint
        )
        canvas.drawText(dateString, rightX, centerY + footerH * 0.22f, datePaint)
    }
}
