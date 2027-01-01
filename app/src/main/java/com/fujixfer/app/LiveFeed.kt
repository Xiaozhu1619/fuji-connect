package com.fujixfer.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fujixfer.core.FujiLiveView
import com.fujixfer.core.FujiRemote
import com.fujixfer.core.Ptp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/** One remote parameter as the live view shows it. */
internal data class LiveParamState(
    val value: Long = -1L,
    val values: List<Long> = emptyList(),
    val pending: Long? = null,
)

/** AF reticle shown on the viewfinder: grid cell 1..13 × 1..9, seq distinguishes successive taps. */
internal data class LiveFocus(val x: Int, val y: Int, val seq: Int)

/** Everything the live controls draw, updated from the command thread. */
internal data class LiveUi(
    val ready: Boolean = false,
    val params: Map<Int, LiveParamState> = emptyMap(),
    val movieMode: Boolean = false,
    val movieBusy: Boolean = false,
    val recordingSince: Long? = null,
    val capturing: Boolean = false,
    val focusing: Boolean = false,
    val focusPoint: LiveFocus? = null,
    val focusSeq: Int = 0,
    val postview: Bitmap? = null,
    val shots: Int = 0,
    val notice: Int? = null,
    val noticeSeq: Int = 0,
)

/**
 * The transfer worker owns the PTP session. Decode only the newest waiting frame.
 * Remote commands (parameters, shutter, focus) run one at a time on their own thread: the
 * session serialises every transaction, and the frame pump is never made to wait for them.
 */
internal class LiveFeed {
    companion object {
        var current by mutableStateOf<LiveFeed?>(null)
        var start: (() -> Unit)? = null
        private const val CAPTURE_WAIT_MS = 10000L
        private const val FOCUS_WAIT_MS = 4000L
        private const val FOCUS_RETAIN_MS = 1100L
        private const val NOTICE_MS = 2600L
    }

    val image = MutableStateFlow<Bitmap?>(null)
    val status = MutableStateFlow(R.string.live_starting)
    val fps = MutableStateFlow(0)
    val ui = MutableStateFlow(LiveUi())
    @Volatile var stopping = false
    @Volatile private var channel: FujiLiveView? = null
    @Volatile var finished = false
    @Volatile private var propsRequested = false
    private val commands = Executors.newSingleThreadExecutor { r -> Thread(r, "fuji-live-cmd").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())

    // User navigation can wait for confirmation. A service shutdown must always stop the stream.
    fun exit() {
        val state = ui.value
        if (state.ready && state.recordingSince != null) {
            movieCommand(MovieAction.StopAndExit)
        } else stop()
    }

    fun stop() {
        stopping = true
        if (finished) {
            if (current === this) current = null
        } else {
            status.value = R.string.live_closing
            channel?.stop()
        }
    }

    fun receive(view: FujiLiveView) {
        channel = view
        if (stopping) return
        val latest = ArrayBlockingQueue<ByteArray>(1)
        val decoder = Thread({
            var since = SystemClock.elapsedRealtime()
            var count = 0
            var invalid = 0
            try {
                while (!stopping && !Thread.currentThread().isInterrupted) {
                    val bytes = latest.poll(1, TimeUnit.SECONDS) ?: continue
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                    val frame = if (bounds.outWidth in 1..4096 && bounds.outHeight in 1..3072)
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size) else null
                    if (frame == null) {
                        if (++invalid >= 10) { view.stop(); break }
                        continue
                    }
                    invalid = 0
                    if (!stopping) image.value = frame
                    count++
                    val now = SystemClock.elapsedRealtime()
                    if (now - since >= 1000) {
                        fps.value = (count * 1000L / (now - since)).toInt()
                        since = now
                        count = 0
                    }
                }
            } catch (_: InterruptedException) { /* leaving live view */ }
        }, "fuji-live-decode")
        decoder.start()
        try {
            view.run { bytes ->
                if (!propsRequested && !stopping) {
                    propsRequested = true
                    ui.update { it.copy(ready = true, movieMode = view.isMovieMode) }
                    submit { loadProps(view) }
                }
                // The camera can end a clip itself (time limit, card full).
                if (ui.value.recordingSince != null && !view.isRecording) {
                    ui.update { if (it.movieBusy) it else it.copy(recordingSince = null) }
                }
                if (!latest.offer(bytes)) {
                    latest.poll()
                    latest.offer(bytes)
                }
            }
        } finally {
            propsRequested = false
            decoder.interrupt()
            decoder.join(500)
            channel = null
            main.removeCallbacksAndMessages(null)
            commands.shutdownNow()
            // Keep the last readouts with the last frame until the exit transition is disposed.
            ui.update { it.copy(ready = false, capturing = false, focusing = false, movieBusy = false, recordingSince = null) }
        }
    }

    private fun submit(task: () -> Unit) {
        try { commands.execute(task) } catch (_: RejectedExecutionException) { /* live view already closed */ }
    }

    private fun loadProps(view: FujiLiveView) {
        try { view.loadProps() } catch (_: IOException) { return }
        publish(view)
    }

    // A pending target belongs to the gesture. Only a readback may change the confirmed value.
    private fun publish(view: FujiLiveView, finishedCode: Int? = null) {
        val params = view.properties().mapValues { (code, p) ->
            LiveParamState(p.current, view.dialValues(code).filter {
                code != FujiRemote.PROP_ISO || !FujiRemote.autoIso(it)
            })
        }
        ui.update { s ->
            if (!s.ready) s else s.copy(
                movieMode = view.isMovieMode,
                params = params.mapValues { (code, p) ->
                    if (code == finishedCode) p else p.copy(pending = s.params[code]?.pending)
                },
            )
        }
    }

    fun refreshLens() {
        val view = channel ?: return
        submit {
            if (!stopping && ui.value.params[FujiRemote.PROP_APERTURE]?.pending == null) {
                try {
                    view.refreshLens()
                    publish(view)
                } catch (_: IOException) { /* keep last confirmed scale */ }
            }
        }
    }

    private enum class MovieAction { Switch, Start, Stop, StopAndExit }

    fun switchMode() = movieCommand(MovieAction.Switch)

    private fun movieCommand(action: MovieAction) {
        val view = channel ?: return
        val state = ui.value
        if (stopping || !state.ready || state.movieBusy || state.capturing ||
            state.params.values.any { it.pending != null }) return
        val recording = state.recordingSince != null
        if ((action == MovieAction.Switch && recording) || (!recording && state.focusing)) return
        ui.update { it.copy(movieBusy = true, focusPoint = null) }
        submit {
            if (stopping || !view.isLive) return@submit
            try {
                when (action) {
                    MovieAction.Switch -> view.setMovieMode(!state.movieMode)
                    MovieAction.Start -> view.startMovie()
                    MovieAction.Stop, MovieAction.StopAndExit -> view.stopMovie()
                }
                if (action == MovieAction.StopAndExit) main.post { stop() }
            } catch (e: IOException) {
                DebugLog.detail("图传拍摄操作 $action 失败：${e.message}")
                if (!stopping) notice(when (action) {
                    MovieAction.Switch -> R.string.live_mode_failed
                    MovieAction.Start -> R.string.live_record_failed
                    else -> R.string.live_stop_failed
                })
            } finally {
                if (!stopping) {
                    publish(view)
                    ui.update { it.copy(
                        movieBusy = false,
                        recordingSince = if (view.isRecording) it.recordingSince ?: SystemClock.elapsedRealtime() else null,
                    ) }
                }
            }
        }
    }

    // Each dial has one worker and one replaceable target. Changing dials never loses a final value.
    private val adjustLock = Any()

    fun adjust(code: Int, raw: Long) {
        val view = channel ?: return
        if (stopping || !ui.value.ready || ui.value.movieBusy || ui.value.recordingSince != null) return
        synchronized(adjustLock) {
            val p = ui.value.params[code] ?: return
            if (raw !in p.values || p.pending == raw) return
            updateParam(code) { it.copy(pending = raw) }
            if (p.pending == null) submit { drainAdjust(view, code) }
        }
    }

    private fun drainAdjust(view: FujiLiveView, code: Int) {
        while (!stopping && view.isLive) {
            val raw = ui.value.params[code]?.pending ?: return
            fun superseded() = stopping || ui.value.params[code]?.pending != raw
            try {
                if (FujiRemote.stepOpcode(code) != 0) {
                    view.stepTo(code, raw, ::superseded)
                } else view.setProp(code, raw)
            } catch (_: IOException) {
                if (!superseded()) notice(R.string.live_param_failed)
            }
            if (superseded()) continue
            try { view.refreshValues() } catch (_: IOException) { /* use last readback */ }
            synchronized(adjustLock) {
                if (!superseded()) {
                    publish(view, finishedCode = code)
                    return
                }
            }
        }
    }

    /** Shutter: InitiateCapture, wait for the camera's postview announcement, then pick it up. */
    fun capture() {
        val view = channel ?: return
        val state = ui.value
        if (stopping || state.capturing || state.movieBusy || !state.ready) return
        if (state.movieMode) return movieCommand(if (state.recordingSince == null) MovieAction.Start else MovieAction.Stop)
        ui.update { it.copy(capturing = true) }
        submit {
            try {
                view.resetCaptureSignal()
                val rc = view.capture()
                if (rc != Ptp.RC_OK) throw IOException("InitiateCapture " + rc)
                view.awaitCaptureReady(CAPTURE_WAIT_MS)
                var jpeg: ByteArray? = null
                for (i in 0 until 4) {
                    jpeg = view.postview()
                    if (jpeg != null) break
                    try { Thread.sleep(160) } catch (_: InterruptedException) { return@submit }
                }
                if (jpeg == null) throw IOException("没有回看图像")
                val shot = decodePreview(jpeg)
                ui.update { it.copy(capturing = false, shots = it.shots + 1) }
                if (shot != null) ui.update { it.copy(postview = shot) }
            } catch (_: IOException) {
                ui.update { it.copy(capturing = false) }
                if (!stopping) notice(R.string.live_shutter_failed)
            }
        }
    }

    /** Tap-to-focus on the AF grid cell (x 1..13, y 1..9). */
    fun focus(x: Int, y: Int) {
        val view = channel ?: return
        val state = ui.value
        if (stopping || state.focusing || state.capturing || state.movieBusy || !state.ready) return
        val seq = state.focusSeq + 1
        ui.update { it.copy(focusing = true, focusSeq = seq, focusPoint = LiveFocus(x, y, seq)) }
        submit {
            var ok = false
            try {
                ok = view.focusAt(x, y, FOCUS_WAIT_MS)
            } catch (_: IOException) { /* reported below */ }
            if (stopping) return@submit
            if (!ok) notice(R.string.live_focus_failed)
            ui.update { if (it.focusSeq == seq) it.copy(focusing = false) else it }
            if (!ok) clearFocus(seq)
            main.postDelayed({
                ui.update { if (it.focusPoint?.seq == seq && !it.focusing) it.copy(focusPoint = null) else it }
            }, FOCUS_RETAIN_MS)
        }
    }

    private fun clearFocus(seq: Int) {
        ui.update { if (it.focusPoint?.seq == seq) it.copy(focusPoint = null) else it }
    }

    private fun updateParam(code: Int, change: (LiveParamState) -> LiveParamState) {
        ui.update { s ->
            val p = s.params[code] ?: LiveParamState()
            s.copy(params = s.params + (code to change(p)))
        }
    }

    private fun notice(res: Int) {
        val seq = ui.value.noticeSeq + 1
        ui.update { it.copy(notice = res, noticeSeq = seq) }
        main.postDelayed({ ui.update { if (it.noticeSeq == seq) it.copy(notice = null) else it } }, NOTICE_MS)
    }

    /** The postview can be several megapixels; the thumbnail only needs a small copy. */
    private fun decodePreview(bytes: ByteArray): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > 720 || bounds.outHeight / sample > 720) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }
}

@Composable
internal fun CameraModes(live: Boolean, choose: (Boolean) -> Unit) {
    val c = MaterialTheme.colorScheme
    val pill = RoundedCornerShape(24.dp)
    val slide by animateDpAsState(if (live) 98.dp else 0.dp, tween(260), label = "modeSlide")
    Box(Modifier.width(202.dp).height(40.dp).clip(pill).background(c.surfaceContainerHighest).padding(3.dp)) {
        Box(Modifier.offset(x = slide).fillMaxWidth(.5f).fillMaxHeight().background(c.onSurface, pill))
        Row(Modifier.fillMaxSize()) {
            for (mode in listOf(false, true)) {
                val active = live == mode
                val ink by animateColorAsState(if (active) c.surface else c.onSurfaceVariant,
                    tween(220), label = "modeText")
                Box(Modifier.weight(1f).fillMaxHeight().clip(pill)
                    .selectable(active, role = Role.Tab) { choose(mode) }, contentAlignment = Alignment.Center) {
                    Text(stringResource(if (mode) R.string.live_mode else R.string.sky_album),
                        style = type(14, 20, medium = true), color = ink)
                }
            }
        }
    }
}
