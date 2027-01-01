package com.fujixfer.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import com.fujixfer.core.ObjectInfo
import com.fujixfer.core.FujiWifi
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thumbnail cache shared by the grid (asks) and TransferService (fetches from the camera).
 * Memory LRU + files in cacheDir, keyed by shot (name without extension + date) so they survive reconnects,
 * new handles and the switch from placeholder to real sizes; the JPG and the RAF of one shot share one.
 * The newest requests are served first: they are the cells the user is looking at.
 */
object Thumbs {
    private val mem = object : LruCache<String, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val missing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val checking: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val queued = LinkedHashMap<String, ObjectInfo>() // guarded by lock
    private val inFlight = HashSet<String>() // guarded by lock
    private val lock = Any()
    private val usb = UsbThumbQueue<Bitmap>()
    @Volatile private var usbIdleAt = 0L
    private val resumeUpgrades = Runnable { if (usb.pending()) fetcher?.invoke() }
    private val disk = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val notifyPosted = AtomicBoolean(false)
    @Volatile private var dir: File? = null

    /** Set by TransferService: called (any thread) when there is something to fetch from the camera. */
    @Volatile var fetcher: (() -> Unit)? = null

    /** Set by the UI: called on the main thread, coalesced, when new thumbnails are available. */
    @Volatile var onLoaded: (() -> Unit)? = null

    fun init(context: Context) {
        if (dir == null) dir = File(context.cacheDir, "thumbs").apply { mkdirs() }
    }

    fun key(i: ObjectInfo): String {
        val prefix = if (i.usbSlot == 0) (i.handle and FujiWifi.SLOT_2_FLAG).toString()
            else "usb2|${i.storageId}|${i.usbSlot}|${i.parentHandle}|" + if (Previews.applies(i)) "photo" else i.format.toString()
        return prefix + "|" + i.filename.substringBeforeLast('.') + "|" + i.captureDate
    }

    /**
     * Set by the UI: for a RAF, the JPG/HEIF of the same shot if the camera has one. Its thumbnail is the same
     * picture and costs about half as much to fetch.
     */
    @Volatile var sibling: ((ObjectInfo) -> ObjectInfo?)? = null

    /** The file to ask the camera for when {@code i} needs a thumbnail. */
    private fun source(i: ObjectInfo): ObjectInfo =
        if (i.filename.endsWith(".RAF", ignoreCase = true)) sibling?.invoke(i) ?: i else i

    /** The cell no longer shows {@code i} (scrolled away): drop its request if it has not left yet. */
    fun cancel(i: ObjectInfo) {
        val k = key(i)
        if (i.usbSlot > 0 && !usb.release(k)) return
        synchronized(lock) { queued.remove(k) }
    }

    fun retainUsb(i: ObjectInfo) {
        val k = key(i)
        usb.retain(k, mem.get(k))
        // Wait for scrolling to stop before starting expensive photo reads.
        usbIdleAt = android.os.SystemClock.uptimeMillis() + 500
        if (usb.pending()) scheduleUpgrade()
    }

    private fun scheduleUpgrade() {
        main.removeCallbacks(resumeUpgrades)
        main.postAtTime(resumeUpgrades, usbIdleAt)
    }

    fun get(i: ObjectInfo): Bitmap? {
        val k = key(i)
        return if (i.usbSlot > 0) usb.picture(k) ?: mem.get(k) else mem.get(k)
    }

    fun isMissing(i: ObjectInfo) = key(i) in missing

    /** Non-blocking: shows it later through onLoaded if it can be found on disk or on the camera. */
    fun request(i: ObjectInfo) {
        val k = key(i)
        if (i.usbSlot > 0 && (!usb.visible(k) || usb.picture(k) != null)) return
        if (mem.get(k) != null || k in missing) return
        val alreadyQueued = synchronized(lock) {
            if (k in inFlight) return
            if (queued.containsKey(k)) {
                val q = queued.remove(k)!!
                queued[k] = q // move to the newest end
                true
            } else {
                false
            }
        }
        if (alreadyQueued) {
            fetcher?.invoke() // an earlier fetch may have stopped on a connection error
            return
        }
        if (!checking.add(k)) return
        disk.execute {
            try {
                val f = fileFor(k)
                val bmp = if (f != null && f.exists()) decode(f.readBytes(), i, normalized = i.usbSlot > 0) else null
                if (bmp != null) {
                    if (i.usbSlot > 0) usb.show(k, bmp)
                    mem.put(k, bmp)
                    notifyUi()
                } else {
                    synchronized(lock) {
                        if (i.usbSlot > 0 && !usb.visible(k)) return@execute
                        queued.remove(k)
                        queued[k] = source(i)
                        while (queued.size > 400) queued.remove(queued.keys.first())
                    }
                    fetcher?.invoke()
                }
            } catch (e: Exception) {
                // unreadable cache file: the camera will be asked again next time
            } finally {
                checking.remove(k)
            }
        }
    }

    fun usbVisible(key: String) = usb.visible(key)

    private fun canUpgrade() = usb.pending() && android.os.SystemClock.uptimeMillis() >= usbIdleAt

    fun hasRequests(): Boolean = synchronized(lock) { queued.isNotEmpty() || canUpgrade() }

    fun nextUpgrade(): ObjectInfo? = synchronized(lock) {
        if (queued.isNotEmpty() || !canUpgrade()) return null
        usb.next()?.also { inFlight.add(key(it)) }
    }

    /** Show even a small GetThumb response immediately. Only the final image goes to disk. */
    fun usbQuick(i: ObjectInfo, data: ByteArray?) {
        val k = key(i)
        // Cached USB previews have already passed through ImageDecoder.
        val cached = Previews.applies(i) && Previews.get(i) != null
        val bmp = data?.let { decode(it, i, normalized = cached) }
        if (bmp != null && minOf(bmp.width, bmp.height) >= 420) {
            if (cached || !Previews.applies(i)) {
                store(i, data, bmp)
                return
            }
            // Keep disk USB tiles upright even after the preview is evicted.
            val tag = Orient.of(data, 0)
            if (tag > 0 || Orient.known(i) > 0 || bmp.height > bmp.width) {
                if (maxOf(bmp.width, bmp.height) >= 1200 && (tag > 1 || Orient.known(i) <= 1))
                    Previews.put(i, data)
                val upright = if (tag <= 1 && Orient.known(i) <= 1 && i.height <= i.width) data else java.io.ByteArrayOutputStream().use { out ->
                    if (bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)) out.toByteArray() else null
                }
                store(i, upright, bmp)
                return
            }
            // No EXIF on a landscape GetThumb: let the idle detail pass check the real image.
        }
        usb.show(k, bmp)
        synchronized(lock) { inFlight.remove(k) }
        if (usb.defer(k, i) && !canUpgrade()) scheduleUpgrade()
        if (bmp != null) notifyUi()
    }

    /**
     * Newest request first, but on a two-card camera prefer the card that is selected now: fetching a thumbnail
     * from the other card switches the camera's card slot and reconfigures its gallery (~0.5 s), so all pending
     * requests for the current card are served before paying for one switch.
     * @param preferredCard card the camera has selected (0 = unknown); ignored on single-card connections
     * @param onlyPreferred true during the listing: do not switch card for a thumbnail, wait for the listing
     */
    fun next(preferredCard: Int = 0, onlyPreferred: Boolean = false): ObjectInfo? = synchronized(lock) {
        val filter = TransferState.cardFilter
        val twoCards = TransferState.cardCount == 2
        if (filter != 0 && twoCards) {
            queued.entries.removeAll { it.value.cardSlot() != filter }
        }
        if (queued.isEmpty()) return null
        var k: String = queued.keys.last()
        if (twoCards && preferredCard in 1..2) {
            val same = queued.entries.lastOrNull { it.value.cardSlot() == preferredCard }?.key
            if (same != null) k = same
            else if (onlyPreferred) return null
        }
        val info = queued.remove(k)!!
        inFlight.add(k)
        info
    }

    /** Result from the camera; null data means "this file has no thumbnail". */
    fun deliver(i: ObjectInfo, data: ByteArray?) {
        store(i, data, data?.let { decode(it, i, normalized = i.usbSlot > 0) })
    }

    private fun store(i: ObjectInfo, data: ByteArray?, bmp: Bitmap?) {
        val k = key(i)
        if (bmp == null) {
            if (i.usbSlot == 0 || (usb.visible(k) && usb.picture(k) == null)) missing.add(k)
        } else {
            if (i.usbSlot > 0) usb.show(k, bmp)
            mem.put(k, bmp)
            try {
                data?.let { fileFor(k)?.writeBytes(it) }
            } catch (e: Exception) {
                // cache is best effort
            }
        }
        synchronized(lock) { inFlight.remove(k) }
        notifyUi()
    }

    /**
     * Could not fetch now (connection trouble): back in the queue at the oldest end, so it is fetched again on
     * the next round. Before, it was only dropped, and its cell kept pulsing until scrolled away and back.
     */
    fun failed(i: ObjectInfo) {
        val k = key(i)
        synchronized(lock) {
            inFlight.remove(k)
            if (!queued.containsKey(k)) {
                val rest = LinkedHashMap(queued)
                queued.clear()
                queued[k] = i
                queued.putAll(rest)
            }
        }
    }

    /**
     * Drops the decoded picture of {@code i}'s shot (its orientation became known after it was decoded): the next
     * request decodes it again from the disk cache, upright this time.
     */
    fun forget(i: ObjectInfo) {
        mem.remove(key(i))
    }

    // Keep non-neutral preview tags with their shot even after the preview LRU evicts the JPEG.
    fun rememberOrientation(i: ObjectInfo, tag: Int) {
        val k = key(i)
        disk.execute {
            runCatching { fileFor(k)?.let { File(it.path + ".orientation").writeBytes(byteArrayOf(tag.toByte())) } }
        }
    }

    /** New connection: forget pending work and earlier "no thumbnail" answers. */
    fun reset() {
        main.removeCallbacks(resumeUpgrades)
        usb.clear()
        synchronized(lock) {
            queued.clear()
            inFlight.clear()
        }
        missing.clear()
    }

    private fun notifyUi() {
        if (notifyPosted.compareAndSet(false, true)) {
            main.postDelayed({
                notifyPosted.set(false)
                onLoaded?.invoke()
            }, 120)
        }
    }

    private fun fileFor(k: String): File? {
        val d = dir ?: return null
        val h = MessageDigest.getInstance("SHA-1").digest(k.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(d, if (k.startsWith("usb2|")) "$h.upright.jpg" else "$h.jpg")
    }

    /** Upright (orientation from the thumbnail's own EXIF, else from the file's, see Orient), about 480 px. */
    private fun decode(data: ByteArray, i: ObjectInfo, normalized: Boolean): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= 480 && bounds.outHeight / (sample * 2) >= 480) sample *= 2
        val b = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return null
        if (normalized || !Previews.applies(i)) return b
        val embedded = Orient.of(data, 0)
        if (embedded <= 1 && i.usbSlot == 0 && Orient.known(i) == 0) {
            // Recover EXIF after a restart without another camera request.
            Previews.get(i)?.let { file ->
                runCatching {
                    val head = ByteArray(minOf(file.length(), 65536L).toInt())
                    java.io.DataInputStream(file.inputStream()).use { it.readFully(head) }
                    Orient.learn(i, head)
                }
            }
        }
        var shot = Orient.known(i)
        if (shot == 0 && embedded <= 1) {
            val sidecar = fileFor(key(i))?.let { File(it.path + ".orientation") }
            if (sidecar != null && sidecar.length() == 1L)
                shot = runCatching { sidecar.inputStream().use { it.read() } }.getOrDefault(0)
        }
        return Orient.apply(b, ThumbnailOrientation.resolve(embedded, shot, i.width, i.height,
            b.width, b.height, normalized))
    }
}
