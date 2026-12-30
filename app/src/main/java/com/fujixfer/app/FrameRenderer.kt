package com.fujixfer.app

import android.graphics.*
import android.text.TextPaint
import android.text.TextUtils
import kotlin.math.min

/** Layout in output pixels. Each text run is measured with the exact font used to draw it. */
internal object FrameRenderer {
    fun background(style: FrameStyle) = style.theme.color

    fun draw(canvas: Canvas, width: Float, photo: Bitmap, caption: FrameCaption, style: FrameStyle, font: Typeface,
             backdrop: Bitmap? = null) {
        val unit = width / 100f
        val bottom = unit * (PhotoFrame.height(photo) - PhotoFrame.FOOTER)
        val inset = unit * PhotoFrame.INSET
        val middle = PhotoFrame.FOOTER / 2
        val topRow = middle - 1.55f
        val lowerRow = middle + 1.55f
        val ink = style.theme.ink
        val muted = style.theme.muted
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.color = background(style)
        canvas.drawRect(0f, 0f, width, bottom + unit * PhotoFrame.FOOTER, paint)
        if (style.theme.id == FrameThemes.NEW_YEAR) NewYearFrame.draw(canvas, width, bottom, bottom + unit * PhotoFrame.FOOTER)
        if (backdrop != null) FrameBackdrop.draw(canvas, width, bottom + unit * PhotoFrame.FOOTER, bottom, backdrop, style.theme)
        canvas.drawBitmap(photo, null, RectF(inset, inset, width - inset, bottom), paint)

        val detail = when (style.info.detail) {
            FrameDetail.TIME -> caption.time
            FrameDetail.LOCATION -> caption.location
            FrameDetail.HIDDEN -> ""
        }
        val right = caption.exposure.isNotEmpty() || detail.isNotEmpty()
        val leftEnd = if (right) 52f else 96.5f
        val title = if (caption.fuji) caption.modelName else caption.camera.ifEmpty {
            if (style.info.text.isNotBlank()) "Fuji Connect" else caption.lens.ifEmpty { "Fuji Connect" }
        }
        val lens = style.info.text.ifBlank { if (caption.camera.isEmpty()) "" else caption.lens }
        val titleY = if (lens.isEmpty()) middle else topRow

        // A fixed gap separates the rows even for fonts with large ascenders or descenders.
        fun line(text: String, start: Float, end: Float, center: Float, size: Float,
                 secondary: Boolean = false, alignEnd: Boolean = false) {
            if (text.isEmpty()) return
            val box = RectF(unit * start, bottom + (center - 1.4f) * unit,
                unit * end, bottom + (center + 1.4f) * unit)
            paint.typeface = if (secondary) font else Typeface.create(font, 700, false)
            paint.color = if (secondary) muted else ink
            paint.textSize = size * unit
            val bounds = Rect()
            paint.getTextBounds(text, 0, text.length, bounds)
            val available = box.width() - unit * .3f
            val scale = min(available / paint.measureText(text).coerceAtLeast(1f),
                (box.height() - .3f * unit) / bounds.height().coerceAtLeast(1))
            paint.textSize *= scale.coerceIn(.68f, 1f)
            val value = TextUtils.ellipsize(text, paint, available, TextUtils.TruncateAt.END).toString()
            paint.getTextBounds(value, 0, value.length, bounds)
            val x = if (alignEnd) box.right - bounds.right else box.left - bounds.left
            canvas.save()
            canvas.clipRect(box)
            canvas.drawText(value, x, box.centerY() - bounds.exactCenterY(), paint)
            canvas.restore()
        }

        if (caption.fuji) {
            FujiWordmark.draw(canvas, 3.5f * unit, bottom + titleY * unit, 12.5f * unit, ink)
        }
        line(title, if (caption.fuji) 17.1f else 3.5f, leftEnd, titleY, 2.55f)
        line(lens, 3.5f, leftEnd, lowerRow, 1.7f, secondary = true)
        if (right) {
            paint.color = style.theme.divider
            canvas.drawRect(55f * unit, bottom + 2.35f * unit, 55.12f * unit, bottom + 7.05f * unit, paint)
            val both = detail.isNotEmpty() && caption.exposure.isNotEmpty()
            line(caption.exposure, 58f, 96.5f, if (both) topRow else middle, 2.15f, alignEnd = true)
            line(detail, 58f, 96.5f, if (both) lowerRow else middle, 1.7f, secondary = true, alignEnd = true)
        }
    }
}
