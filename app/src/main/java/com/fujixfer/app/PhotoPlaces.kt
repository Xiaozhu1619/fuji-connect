package com.fujixfer.app

import android.content.Context
import android.util.AtomicFile
import com.fujixfer.core.Exif
import com.fujixfer.core.ObjectInfo
import com.fujixfer.core.TransferEngine
import java.io.DataInputStream
import java.io.File

/** Latest complete gallery, including USB slot and directory for offline thumbnail lookup. */
internal object PhotoPlaces {
    private fun album(context: Context) = AtomicFile(File(context.filesDir, "listing-map.tsv"))

    fun save(context: Context, photos: List<ObjectInfo>) {
        runCatching {
            val file = album(context)
            val out = file.startWrite()
            try {
                val writer = out.bufferedWriter()
                photos.forEach { writer.appendLine(it.toAlbumLine()) }
                writer.flush()
                file.finishWrite(out)
            } catch (e: Exception) {
                file.failWrite(out)
                throw e
            }
        }.onFailure { DebugLog.detail("相册索引不可用：${it.javaClass.simpleName}") }
    }

    fun lastAlbum(context: Context): List<ObjectInfo> = runCatching {
        val index = album(context)
        val photos = if (index.baseFile.exists()) {
            index.openRead().bufferedReader().useLines { lines -> lines.mapNotNull(ObjectInfo::fromAlbumLine).toList() }
        } else {
            // Existing installations have per-camera Wi-Fi listings.
            context.filesDir.listFiles()?.filter { it.name.startsWith("listing-") && it.extension == "tsv" }
                ?.maxByOrNull { it.lastModified() }?.readLines()?.mapNotNull(ObjectInfo::fromLine).orEmpty()
        }
        photos.sortedByDescending { it.captureDate }
    }.getOrDefault(emptyList())

    // Also handle full local HEIFs and cameras without partial-object support.
    fun downloaded(context: Context, uri: android.net.Uri): Meta? = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { file ->
            val exif = androidx.exifinterface.media.ExifInterface(file.fileDescriptor)
            val gps = exif.latLong ?: return@use null
            Meta(gps[0], gps[1], null, exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 0))
                .takeIf { it.hasPosition }
        }
    }.getOrNull()

    fun fromPreviews(album: List<ObjectInfo>): Map<String, Meta> = buildMap {
        for (item in album) {
            if (!Previews.applies(item) || TransferState.meta[MetaStore.key(item)]?.hasPosition == true) continue
            val file = Previews.get(item) ?: continue
            val info = runCatching {
                val bytes = ByteArray(minOf(file.length(), TransferEngine.EXIF_HEAD.toLong()).toInt())
                DataInputStream(file.inputStream()).use { it.readFully(bytes) }
                Exif.parse(bytes)
            }.getOrNull() ?: continue
            val entry = Meta(info.lat, info.lon, null, info.orientation)
            if (entry.hasPosition) put(MetaStore.key(item), entry)
        }
    }
}
