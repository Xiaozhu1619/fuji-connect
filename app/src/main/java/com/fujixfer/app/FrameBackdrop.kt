package com.fujixfer.app

import android.content.Context
import android.graphics.*
import android.net.Uri
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** x and y are fractions of the available pan range, independent of output resolution. */
internal data class FrameCrop(val zoom: Float = 1f, val x: Float = .5f, val y: Float = .5f) {
    fun bounds(w: Float, h: Float, iw: Int, ih: Int): RectF {
        val scale = max(w / iw, h / ih) * zoom
        val left = (w - iw * scale) * x
        val top = (h - ih * scale) * y
        return RectF(left, top, left + iw * scale, top + ih * scale)
    }

    fun transform(w: Float, h: Float, image: Bitmap, cx: Float, cy: Float, dx: Float, dy: Float, factor: Float): FrameCrop {
        val next = (zoom * factor).coerceIn(1f, 5f)
        val rect = bounds(w, h, image.width, image.height)
        fun axis(offset: Float, length: Float, size: Float, pivot: Float, delta: Float): Float {
            val range = length * next / zoom - size
            if (range <= .001f) return .5f
            return (((pivot - offset) * next / zoom - pivot - delta) / range).coerceIn(0f, 1f)
        }
        return FrameCrop(next, axis(rect.left, rect.width(), w, cx, dx), axis(rect.top, rect.height(), h, cy, dy))
    }
}

internal object FrameBackdrop {
    private fun file(context: Context, key: String) =
        File(context.getDir("frame-images", Context.MODE_PRIVATE), UUID.fromString(key).toString() + ".jpg")

    fun load(context: Context, theme: FrameTheme, sample: Int = 1): Bitmap? = when {
        theme.image != null -> checkNotNull(BitmapFactory.decodeFile(file(context, theme.image).path, BitmapFactory.Options().apply { inSampleSize = sample }))
        else -> null
    }

    fun open(context: Context, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            val scale = 2048.0 / max(info.size.width, info.size.height)
            if (scale < 1) decoder.setTargetSize(max(1, (info.size.width * scale).roundToInt()),
                max(1, (info.size.height * scale).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }

    fun store(context: Context, bitmap: Bitmap): String {
        val key = UUID.randomUUID().toString()
        val output = file(context, key)
        try {
            output.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } catch (error: Throwable) {
            output.delete()
            throw error
        }
        return key
    }

    fun remove(context: Context, key: String?) {
        if (key != null) file(context, key).delete()
    }

    fun draw(canvas: Canvas, width: Float, height: Float, bottom: Float, image: Bitmap, theme: FrameTheme) {
        val rect = theme.crop.bounds(width, height, image.width, image.height)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        canvas.save()
        canvas.clipRect(0f, 0f, width, height)
        canvas.drawBitmap(image, null, rect, paint)
        // A dark wash protects the light captions on bright or busy backgrounds.
        paint.color = 0xa6000000.toInt()
        canvas.drawRect(0f, bottom, width, height, paint)
        canvas.restore()
    }
}
