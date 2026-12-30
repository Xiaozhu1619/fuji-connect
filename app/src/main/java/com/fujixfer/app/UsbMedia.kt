package com.fujixfer.app

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import com.fujixfer.core.ObjectInfo
import com.fujixfer.core.Ptp
import com.fujixfer.core.PtpResponseException
import com.fujixfer.core.TransferEngine
import com.fujixfer.core.UsbVideoReader
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Only called by the USB gallery's serial I/O worker. Generated JPEGs have upright pixels. */
internal class UsbMedia(private val cache: File, private val engine: TransferEngine, files: List<ObjectInfo>) {
    private val raw = files.filter(Previews::isRaf).associateBy(Thumbs::key)
    private val photos = files.filter { Previews.applies(it) && !Previews.isRaf(it) }.associateBy(Thumbs::key)
    private val extension by lazy { engine.session().supports(Ptp.OC_FUJI_GET_EXT_THUMB, false) }

    companion object {
        // Prevent two cards with identical filenames from sharing an original or a partial download.
        fun viewDirectory(cache: File, item: ObjectInfo): File {
            val root = File(cache, "usb-view")
            val identity = "${item.downloadKey()}|${item.parentHandle}|${item.size}"
            val current = File(root, java.util.UUID.nameUUIDFromBytes(identity.toByteArray()).toString())
            current.mkdirs()
            var kept = 0L
            root.listFiles()?.filter { it != current && it.isDirectory }
                ?.sortedByDescending { it.lastModified() }?.forEachIndexed { index, dir ->
                    val files = dir.listFiles().orEmpty()
                    kept += files.sumOf { it.length() }
                    if (index >= 3 || kept > 192L * 1024 * 1024) {
                        files.filter { it.isFile }.forEach { it.delete() }
                        dir.delete()
                    }
                }
            current.setLastModified(System.currentTimeMillis())
            return current
        }
    }

    private fun scaled(source: ImageDecoder.Source, limit: Int): ByteArray? {
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val side = maxOf(w, h)
            if (side > limit) decoder.setTargetSize((w * limit / side).coerceAtLeast(1), (h * limit / side).coerceAtLeast(1))
        }
        return encode(bitmap)
    }

    private fun encode(bitmap: Bitmap): ByteArray? = try {
        val out = ByteArrayOutputStream()
        if (bitmap.compress(Bitmap.CompressFormat.JPEG, 91, out)) out.toByteArray() else null
    } finally {
        bitmap.recycle()
    }

    private fun previewBytes(item: ObjectInfo, grid: Boolean): ByteArray? {
        val key = Thumbs.key(item)
        // Paired JPG and RAF share a preview, but only within the same card and directory.
        raw[key]?.let { raf ->
            engine.rafPreview(raf, null)?.let { jpeg ->
                UsbCamera.log("preview handle=${item.handle} RAF bytes=${jpeg.size}")
                return scaled(ImageDecoder.createSource(ByteBuffer.wrap(jpeg)), 2048)
            }
        }
        val photo = photos[key] ?: return null
        if (TransferState.deleting) return null
        // USB card-reader mode has no XApp size-S copy. Keep only the scaled image.
        val tmp = File.createTempFile("usb-photo-", ".tmp", cache)
        try {
            tmp.outputStream().buffered().use { out ->
                val complete = engine.readUsbPreview(photo, out) {
                    !TransferState.connected || TransferState.deleting || (grid && !Thumbs.usbVisible(key))
                }
                if (!complete) return null
            }
            if (tmp.length() != photo.size) throw IOException("Short USB photo ${tmp.length()}/${photo.size}")
            UsbCamera.log("preview handle=${item.handle} scaled from ${tmp.length()} bytes")
            return scaled(ImageDecoder.createSource(tmp), 2048)
        } finally {
            tmp.delete()
        }
    }

    fun preview(item: ObjectInfo, grid: Boolean = false): File? {
        Previews.get(item)?.let { return it }
        return try {
            val jpeg = previewBytes(item, grid) ?: return null
            Previews.put(item, jpeg)
        } catch (e: Exception) {
            UsbCamera.log("preview handle=${item.handle} unavailable: $e")
            null
        }
    }

    // Never request the original in the first pass, even when a paired RAF is available.
    fun quick(item: ObjectInfo): ByteArray? {
        val cached = if (Previews.applies(item)) Previews.get(item) else null
        if (cached != null) {
            try {
                scaled(ImageDecoder.createSource(cached), 672)?.let { return it }
            } catch (e: IOException) {
                cached.delete()
            }
        }
        return try {
            engine.thumbnail(item, extension, false)
        } catch (e: PtpResponseException) {
            UsbCamera.log("GetThumb handle=${item.handle}: $e")
            null
        }
    }

    fun detail(item: ObjectInfo): ByteArray? = try {
        when {
            Previews.applies(item) -> preview(item, grid = true)?.let { scaled(ImageDecoder.createSource(it), 672) }
            item.filename.substringAfterLast('.').lowercase() in setOf("mov", "mp4") -> poster(item)
            else -> null
        }
    } catch (e: Exception) {
        UsbCamera.log("thumbnail handle=${item.handle} fallback: $e")
        null
    }

    /** A missing GetThumb is common for MOV. Read the index and a keyframe, never download the movie here. */
    private fun poster(item: ObjectInfo): ByteArray? {
        val current = engine.usbMediaInfo(item)
        val reader = UsbVideoReader.open(engine.session(), current)
        val source = object : MediaDataSource() {
            override fun getSize() = reader.size
            override fun close() = Unit
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (TransferState.deleting || !TransferState.connected) return -1
                return reader.readAt(position, buffer, offset, size)
            }
        }
        val decoder = MediaMetadataRetriever()
        try {
            decoder.setDataSource(source)
            return decoder.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 768, 768)?.let(::encode)
                .also { UsbCamera.log("video handle=${item.handle} poster=${it?.size} read=${reader.bytesRequested()}") }
        } finally {
            decoder.release()
            source.close()
        }
    }
}
