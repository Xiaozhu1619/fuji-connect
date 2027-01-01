package com.fujixfer.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fujixfer.core.FujiLiveView
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/** The transfer worker owns the PTP session. Decode only the newest waiting frame. */
internal class LiveFeed {
    companion object {
        var current by mutableStateOf<LiveFeed?>(null)
        var start: (() -> Unit)? = null
    }

    val image = MutableStateFlow<Bitmap?>(null)
    val status = MutableStateFlow(R.string.live_starting)
    val fps = MutableStateFlow(0)
    @Volatile var stopping = false
    @Volatile private var channel: FujiLiveView? = null
    @Volatile var finished = false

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
                if (!latest.offer(bytes)) {
                    latest.poll()
                    latest.offer(bytes)
                }
            }
        } finally {
            decoder.interrupt()
            decoder.join(500)
            channel = null
        }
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

@Composable
internal fun LiveScreen(feed: LiveFeed) {
    val frame by feed.image.collectAsState()
    val fps by feed.fps.collectAsState()
    val status by feed.status.collectAsState()
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }
    Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().height(54.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.live_title), Modifier.weight(1f), color = Color.White, style = type(18, 24, medium = true))
            if (frame != null) Text("${frame!!.width} × ${frame!!.height}  ·  $fps fps",
                color = Color.LightGray, style = type(12, 18))
        }
        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
            val bitmap = frame
            if (bitmap != null && status == R.string.live_starting)
                Image(bitmap.asImageBitmap(), stringResource(R.string.live_title), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else Text(stringResource(status), color = Color.White, style = type(15, 24),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        Box(Modifier.align(Alignment.CenterHorizontally).padding(vertical = 10.dp)) {
            GlassTextButton(onClick = feed::stop, enabled = status != R.string.live_closing) {
                Text(stringResource(R.string.live_home), color = Color.White)
            }
        }
    }
}
