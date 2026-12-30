package com.fujixfer.app

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.MediaStore.MediaColumns as Columns
import android.widget.Toast
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One stream per download batch, including the time queued behind earlier exports. */
class FrameRun internal constructor(val total: Int) {
    data class Progress(val processed: Int = 0, val saved: Int = 0, val finished: Boolean = false) {
        val failed get() = processed - saved
    }
    private val current = MutableStateFlow(Progress())
    val progress = current.asStateFlow()

    internal fun record(saved: Boolean) {
        val previous = current.value
        current.value = Progress(previous.processed + 1, previous.saved + if (saved) 1 else 0)
    }

    internal fun finish() { current.value = current.value.copy(finished = true) }
}

internal data class DownloadedPhoto(val uri: Uri, val size: Long)

/** Only the exact MediaStore item returned by this download is eligible for replacement. */
@ConsistentCopyVisibility
internal data class FrameTarget private constructor(
    val original: DownloadedPhoto, val folder: String, val name: String, val modified: Long
) {
    val collection: Uri get() = android.content.ContentUris.removeId(original.uri)
    private val stem get() = name.substringBeforeLast('.')
    val copyName get() = "${stem}_frame.jpg"

    fun replace(resolver: ContentResolver, framed: Uri) {
        val projection = arrayOf(Columns.IS_PENDING, Columns.SIZE, Columns.MIME_TYPE)
        checkNotNull(resolver.query(framed, projection, null, null, null)).use {
            check(it.moveToFirst() && it.getInt(0) == 0 && it.getLong(1) > 0 && it.getString(2) == "image/jpeg")
        }
        check(framed != original.uri && read(resolver, original) == this)
        check(resolver.delete(original.uri, null, null) == 1)
        // The framed JPEG is already visible. Some providers disallow renaming after publication.
        val jpegName = if (name.substringAfterLast('.').lowercase() in setOf("jpg", "jpeg")) name else "$stem.jpg"
        val values = ContentValues().apply { put(Columns.DISPLAY_NAME, jpegName) }
        if (runCatching { resolver.update(framed, values, null, null) }.getOrNull() != 1) {
            DebugLog.add("Frame: kept $copyName")
        }
    }

    companion object {
        fun read(resolver: ContentResolver, photo: DownloadedPhoto): FrameTarget {
            val projection = arrayOf(Columns.RELATIVE_PATH, Columns.DISPLAY_NAME, Columns.DATE_MODIFIED,
                Columns.SIZE, Columns.IS_PENDING, Columns.MIME_TYPE)
            return checkNotNull(resolver.query(photo.uri, projection, null, null, null)).use {
                check(it.moveToFirst() && it.getInt(4) == 0 && it.getString(5).startsWith("image/"))
                check(photo.size > 0 && it.getLong(3) == photo.size)
                FrameTarget(photo, it.getString(0), it.getString(1), it.getLong(2))
            }
        }
    }
}

/** The camera service hands over completed local files only. No work runs on its I/O thread. */
internal object AutoFrame {
    const val ENABLED = "autoFrame"
    const val OVERWRITE = "autoFrameOverwrite"
    private val worker = Executors.newSingleThreadExecutor()

    // Edits and deletions must not remove a background still needed by an enqueued batch.
    fun retireBackground(context: Context, key: String?) {
        val app = context.applicationContext
        if (key != null) worker.execute { FrameBackdrop.remove(app, key) }
    }

    fun style(prefs: SharedPreferences): FrameStyle {
        val selected = FrameThemes.selected(prefs, automatic = true)
        val visible = FrameThemes.visible(prefs)
        val theme = visible.firstOrNull { it.id == selected } ?: visible.first()
        return FrameStyle(theme, FrameInfo.read(prefs, automatic = true))
    }

    fun overwriteAllowed(prefs: SharedPreferences) =
        prefs.getBoolean(ENABLED, false) && prefs.getBoolean(OVERWRITE, false)

    fun submit(context: Context, prefs: SharedPreferences, photos: List<DownloadedPhoto>, overwrite: Boolean): FrameRun? {
        if (photos.isEmpty() || !prefs.getBoolean(ENABLED, false)) return null
        val app = context.applicationContext
        val selected = style(prefs)
        val run = FrameRun(photos.size)
        worker.execute {
            val backdrop = lazy(LazyThreadSafetyMode.NONE) { FrameBackdrop.load(app, selected.theme) }
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                for (photo in photos) {
                    if (!prefs.getBoolean(ENABLED, false)) break
                    val saved = try {
                        PhotoFrame.save(app, photo.uri, selected, photo.takeIf { overwrite && overwriteAllowed(prefs) }, backdrop.value)
                        true
                    } catch (e: Exception) {
                        DebugLog.add("Frame: ${photo.uri.lastPathSegment} · ${e.javaClass.simpleName}")
                        false
                    } catch (_: OutOfMemoryError) {
                        DebugLog.add("Frame: insufficient memory")
                        false
                    }
                    run.record(saved)
                }
            } finally {
                if (backdrop.isInitialized()) backdrop.value?.recycle()
                run.finish()
            }
            val message = AppLanguage.wrap(app).getString(R.string.frame_completed, run.progress.value.saved, photos.size)
            DebugLog.add(message)
            app.mainExecutor.execute { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
        }
        return run
    }
}
