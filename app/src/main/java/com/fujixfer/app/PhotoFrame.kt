package com.fujixfer.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlin.math.*

internal data class FramePhoto(val uri: Uri, val preview: Bitmap, val caption: FrameCaption)

/** Decode only the selected local file. Export and post-processing share a memory budget. */
internal object PhotoFrame {
    const val INSET = 1.8f
    const val FOOTER = 9.4f
    private const val IMAGE_FRACTION = 1f - 2f * INSET / 100f
    const val FOLDER = "Pictures/Fuji-Connect/Frames"

    fun open(resolver: ContentResolver, uri: Uri, location: Boolean) =
        FramePhoto(uri, decode(resolver, uri, true), caption(resolver, uri, location))

    fun caption(resolver: ContentResolver, uri: Uri, location: Boolean): FrameCaption {
        fun read(source: Uri) = try {
            resolver.openInputStream(source)?.use { ExifInterface(it) }
        } catch (_: Exception) { null }
        val original = if (location && uri.authority == MediaStore.AUTHORITY)
            read(MediaStore.setRequireOriginal(uri)) else null
        val exif = original ?: read(uri)
        fun tag(key: String) = exif?.getAttribute(key)
        fun number(key: String) = exif?.getAttributeDouble(key, 0.0) ?: 0.0
        return FrameCaption(tag(ExifInterface.TAG_MAKE), tag(ExifInterface.TAG_MODEL),
            tag(ExifInterface.TAG_LENS_MODEL), number(ExifInterface.TAG_FOCAL_LENGTH),
            number(ExifInterface.TAG_F_NUMBER), number(ExifInterface.TAG_EXPOSURE_TIME),
            exif?.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0) ?: 0,
            tag(ExifInterface.TAG_DATETIME_ORIGINAL),
            if (location) runCatching { exif?.latLong }.getOrNull() else null)
    }

    // ImageDecoder applies EXIF rotation and mirroring. Reserve space for source plus framed copy.
    private fun decode(resolver: ContentResolver, uri: Uri, preview: Boolean): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
            val w = info.size.width
            val h = info.size.height
            val heap = Runtime.getRuntime()
            val free = heap.maxMemory() - (heap.totalMemory() - heap.freeMemory())
            val outputWidth = w.toDouble() / IMAGE_FRACTION
            val outputPixels = outputWidth * (h + outputWidth * (INSET + FOOTER) / 100)
            val bytes = 4.0 * (w.toDouble() * h + outputPixels)
            val scale = if (preview) 1440.0 / max(w, h)
                else min(10000.0 / max(w, h), sqrt(free.coerceAtLeast(0) * .62 / bytes))
            require(scale > 0)
            if (scale < 1) decoder.setTargetSize(max(1, (w * scale).roundToInt()), max(1, (h * scale).roundToInt()))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
        }

    fun height(photo: Bitmap) = INSET + (100f - 2 * INSET) * photo.height / photo.width + FOOTER

    @Synchronized
    fun save(context: Context, input: Uri, style: FrameStyle, original: DownloadedPhoto? = null,
             batchBackdrop: Bitmap? = null): Uri {
        val resolver = context.contentResolver
        val target = original?.let {
            check(input == it.uri)
            FrameTarget.read(resolver, it)
        }
        val caption = caption(resolver, input, style.info.detail == FrameDetail.LOCATION)
        val font = appTypeface(context.resources)
        val backdrop = batchBackdrop ?: FrameBackdrop.load(context, style.theme)
        val source = decode(resolver, input, false)
        val result = try {
            val width = (source.width / IMAGE_FRACTION).roundToInt()
            val height = ceil(width * height(source) / 100f).toInt()
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also {
                // The rounded output height can leave a fractional row outside the layout.
                it.eraseColor(FrameRenderer.background(style))
                FrameRenderer.draw(Canvas(it), width.toFloat(), source, caption, style, font, backdrop)
            }
        } finally {
            if (batchBackdrop == null) backdrop?.recycle()
            source.recycle()
        }
        try {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, target?.copyName ?: "FC_${System.currentTimeMillis()}.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, target?.folder ?: FOLDER)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = checkNotNull(resolver.insert(target?.collection ?: MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values))
            try {
                val written = java.util.zip.CRC32()
                java.util.zip.CheckedOutputStream(checkNotNull(resolver.openOutputStream(uri)), written).use {
                    check(result.compress(Bitmap.CompressFormat.JPEG, 96, it))
                }
                if (target != null) {
                    val stored = java.util.zip.CRC32()
                    checkNotNull(resolver.openInputStream(uri)).use { stream ->
                        val buffer = ByteArray(65536)
                        while (true) {
                            val n = stream.read(buffer)
                            if (n < 0) break
                            stored.update(buffer, 0, n)
                        }
                    }
                    check(stored.value == written.value)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    checkNotNull(resolver.openInputStream(uri)).use { BitmapFactory.decodeStream(it, null, bounds) }
                    check(bounds.outWidth == result.width && bounds.outHeight == result.height)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                check(resolver.update(uri, values, null, null) == 1)
            } catch (failure: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw failure
            }
            // Published copy must survive any error during replacement.
            if (target != null && AutoFrame.overwriteAllowed(context.getSharedPreferences("fuji", Context.MODE_PRIVATE))) {
                target.replace(resolver, uri)
            }
            return uri
        } finally {
            result.recycle()
        }
    }
}
