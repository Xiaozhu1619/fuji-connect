package com.fujixfer.app

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fujixfer.core.FujiRemote
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

// Dark camera chrome, same warm inks as the viewer (ViewerChrome) and the dim screen.
private val LiveBackdrop = Color(0xFF080808)
private val LiveTray = Color(0xFF111110)
private val LiveInk = Color(0xFFF2EFE8)
private val LiveRed = Color(0xFFFF4943)
private val LiveSoft = Color(0xFFA6A096)
private val LiveFaint = Color(0xFF777269)
private val LiveHair = Color(0xFF34322E)
private val LiveHairStrong = Color(0xFF4D4A44)
private val LiveNotice = Color(0xD9101010)

private val DialItem = 68.dp

private enum class LiveParam(val code: Int, val label: Int) {
    Shutter(FujiRemote.PROP_SHUTTER, R.string.live_p_shutter),
    Aperture(FujiRemote.PROP_APERTURE, R.string.live_p_aperture),
    Iso(FujiRemote.PROP_ISO, R.string.live_p_iso),
    Bias(FujiRemote.PROP_BIAS, R.string.live_p_bias),
    Film(FujiRemote.PROP_FILM, R.string.live_p_film),
}

/** The four cells of the parameter bar; the film simulation has its own labelled row. */
private val BarParams = listOf(LiveParam.Shutter, LiveParam.Aperture, LiveParam.Iso, LiveParam.Bias)


private fun liveText(ctx: Context, code: Int, raw: Long): String {
    if (raw < 0) return FujiRemote.NONE
    val text = FujiRemote.format(code, raw)
    return when {
        text == FujiRemote.AUTO -> ctx.getString(R.string.live_auto)
        text == FujiRemote.BULB -> ctx.getString(R.string.live_bulb)
        text.startsWith(FujiRemote.AUTO_MAX) ->
            ctx.getString(R.string.live_auto) + "≤" + text.substring(FujiRemote.AUTO_MAX.length)
        code == FujiRemote.PROP_FILM -> FujiRemote.filmName(raw)?.let { Films.label(ctx, it) } ?: text
        else -> text
    }
}

@Composable
internal fun LiveScreen(feed: LiveFeed) {
    val frame by feed.image.collectAsState()
    val fps by feed.fps.collectAsState()
    val status by feed.status.collectAsState()
    val ui by feed.ui.collectAsState()
    val view = LocalView.current
    val haptic = LocalHapticFeedback.current
    var dial by remember { mutableStateOf<LiveParam?>(null) }
    var lastDial by remember { mutableStateOf(LiveParam.Shutter) }

    val open = status == R.string.live_starting
    val ready = ui.ready && open
    val locked = ui.capturing || ui.movieBusy
    val canAdjust = ready && !locked && ui.recordingSince == null

    fun openDial(param: LiveParam) {
        if (param == LiveParam.Aperture) feed.refreshLens()
        dial = param
        lastDial = param
    }

    DisposableEffect(view) {
        val previous = view.keepScreenOn
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = previous }
    }

    // White flash over the viewfinder on every accepted shutter.
    val flash = remember { Animatable(0f) }
    LaunchedEffect(ui.shots) {
        if (ui.shots > 0) {
            flash.snapTo(0.55f)
            flash.animateTo(0f, tween(420))
        }
    }

    Box(Modifier.fillMaxSize().background(LiveBackdrop)) {
        Column(Modifier.fillMaxSize().systemBarsPadding()) {
            LiveTopBar(
                enabled = !feed.stopping && status != R.string.live_closing,
                onBack = feed::exit,
                movieMode = ui.movieMode,
                recordingSince = ui.recordingSince,
                subtitle = if (open && frame != null) "${frame?.width} × ${frame?.height}  ·  $fps fps" else "",
            )
            LiveViewfinder(
                modifier = Modifier.fillMaxWidth().weight(1f),
                frame = frame,
                status = status,
                flash = flash.value,
                notice = ui.notice?.takeIf { open }?.let { stringResource(it) },
                focus = ui.focusPoint,
                focusing = ui.focusing,
                focusable = ready && !locked && !ui.focusing && dial == null,
                onFocusAt = { x, y ->
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    feed.focus(x, y)
                },
            )
            LiveFilmRow(
                film = ui.params[FujiRemote.PROP_FILM],
                enabled = canAdjust,
                onClick = { openDial(LiveParam.Film) },
            )
            Spacer(Modifier.height(8.dp))
            LiveParamBar(
                params = ui.params,
                enabled = canAdjust,
                onPick = ::openDial,
            )
            LiveShutterRow(
                ui = ui,
                ready = ready && !locked && ui.params.values.none { it.pending != null },
                onSwitch = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    feed.switchMode()
                },
                onCapture = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    feed.capture()
                },
            )
        }

        // Tapping anywhere outside the dial closes it without touching the camera.
        if (dial != null) {
            Box(
                Modifier.matchParentSize().clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null, onClick = { dial = null },
                ),
            )
        }
        AnimatedVisibility(
            visible = dial != null,
            enter = slideInVertically(tween(240)) { it / 2 } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(180)) { it / 2 } + fadeOut(tween(140)),
            modifier = Modifier.align(Alignment.BottomCenter).systemBarsPadding(),
        ) {
            val param = lastDial
            key(param) {
                LiveDialPanel(
                    param = param,
                    state = ui.params[param.code],
                    onSelect = { raw -> if (dial == param) feed.adjust(param.code, raw) },
                    onDismiss = { dial = null },
                )
            }
        }

    }
}

@Composable
private fun LiveTopBar(
    enabled: Boolean, onBack: () -> Unit, subtitle: String,
    movieMode: Boolean, recordingSince: Long?,
) {
    Row(
        Modifier.fillMaxWidth().height(52.dp).padding(start = 6.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                .clickable(enabled = enabled, interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onBack),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_back), stringResource(R.string.live_home), Modifier.size(22.dp),
                tint = if (enabled) LiveInk else LiveFaint)
        }
        Column(Modifier.weight(1f).padding(start = 2.dp)) {
            Text(stringResource(R.string.live_title), color = LiveInk, style = type(17, 23, medium = true), maxLines = 1)
            if (subtitle.isNotEmpty()) {
                Text(subtitle, color = LiveSoft, style = type(11, 15), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (recordingSince != null) {
            LiveRecordTime(recordingSince)
        } else if (movieMode) {
            Text(stringResource(R.string.live_video), color = LiveInk, style = type(13, 18, medium = true))
        }
    }
}

@Composable
private fun LiveRecordTime(since: Long) {
    var seconds by remember(since) { mutableStateOf(0L) }
    LaunchedEffect(since) {
        while (true) {
            val elapsed = (android.os.SystemClock.elapsedRealtime() - since).coerceAtLeast(0)
            seconds = elapsed / 1000
            kotlinx.coroutines.delay(1000 - elapsed % 1000)
        }
    }
    Box(Modifier.size(8.dp).background(LiveRed, CircleShape))
    Spacer(Modifier.width(6.dp))
    Text(java.lang.String.format(java.util.Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60),
        color = LiveInk, style = type(14, 18, medium = true))
}

/** Displayed image rectangle inside a box of [boxW] × [boxH] for ContentScale.Fit; null when empty. */
private fun fitRect(boxW: Float, boxH: Float, imgW: Int, imgH: Int): FloatArray? {
    if (boxW <= 0f || boxH <= 0f || imgW <= 0 || imgH <= 0) return null
    val scale = min(boxW / imgW, boxH / imgH)
    val dw = imgW * scale
    val dh = imgH * scale
    return floatArrayOf((boxW - dw) / 2f, (boxH - dh) / 2f, dw, dh)
}

@Composable
private fun LiveViewfinder(
    modifier: Modifier,
    frame: Bitmap?,
    status: Int,
    flash: Float,
    notice: String?,
    focus: LiveFocus?,
    focusing: Boolean,
    focusable: Boolean,
    onFocusAt: (Int, Int) -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val frameRef = rememberUpdatedState(frame)
    val focusableRef = rememberUpdatedState(focusable)
    val onFocusRef = rememberUpdatedState(onFocusAt)
    // Only the picture shape restarts the gesture detector; frames arrive many times a second.
    val aspect = frame?.let { (it.width.toLong() shl 32) or (it.height.toLong() and 0xFFFFFFFFL) } ?: 0L

    Box(modifier.padding(horizontal = 14.dp).padding(top = 2.dp, bottom = 10.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier.fillMaxSize().clip(shape).background(Color.Black).border(1.dp, LiveHair, shape),
            contentAlignment = Alignment.Center,
        ) {
            when {
                frame != null -> Image(frame.asImageBitmap(), stringResource(R.string.live_title), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                status == R.string.live_starting -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    LightRing(Modifier.size(30.dp), tint = LiveInk)
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(status), color = LiveSoft, style = type(13, 19), textAlign = TextAlign.Center)
                }
                else -> Text(stringResource(status), Modifier.padding(horizontal = 24.dp), color = LiveSoft, style = type(13, 19), textAlign = TextAlign.Center)
            }
            if (frame != null && aspect != 0L) {
                // Tap on the picture: map the touch to the camera's 13 × 9 AF grid (1-based).
                Box(
                    Modifier.matchParentSize().pointerInput(aspect) {
                        detectTapGestures { pos ->
                            val f = frameRef.value ?: return@detectTapGestures
                            if (!focusableRef.value) return@detectTapGestures
                            val r = fitRect(size.width.toFloat(), size.height.toFloat(), f.width, f.height) ?: return@detectTapGestures
                            if (pos.x < r[0] || pos.x >= r[0] + r[2] || pos.y < r[1] || pos.y >= r[1] + r[3]) return@detectTapGestures
                            val fx = ((pos.x - r[0]) / r[2]).coerceIn(0f, 0.99999f)
                            val fy = ((pos.y - r[1]) / r[3]).coerceIn(0f, 0.99999f)
                            val gx = min((fx * FujiRemote.AF_COLS).toInt(), FujiRemote.AF_COLS - 1) + 1
                            val gy = min((fy * FujiRemote.AF_ROWS).toInt(), FujiRemote.AF_ROWS - 1) + 1
                            onFocusRef.value(gx, gy)
                        }
                    },
                )
                val f = focus
                if (f != null) LiveFocusRect(f, frame, focusing, Modifier.matchParentSize())
            }
            AnimatedVisibility(
                visible = frame != null && status == R.string.live_closing,
                enter = fadeIn(tween(160)), exit = fadeOut(tween(120)),
            ) {
                Column(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    LightRing(Modifier.size(26.dp), tint = LiveInk)
                    Spacer(Modifier.height(12.dp))
                    Text(stringResource(R.string.live_closing), color = LiveInk, style = type(13, 19))
                }
            }
            if (flash > 0.001f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = flash)))
            var lastNotice by remember { mutableStateOf("") }
            if (notice != null) lastNotice = notice
            AnimatedVisibility(
                visible = notice != null,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(260)),
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
            ) {
                Box(
                    Modifier.clip(RoundedCornerShape(8.dp)).background(LiveNotice)
                        .border(1.dp, LiveHairStrong, RoundedCornerShape(8.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(lastNotice, color = LiveInk, style = type(13, 18))
                }
            }
        }
    }
}

/** Thin AF brackets at the grid cell the camera is focusing on, pulsing while AF runs. */
@Composable
private fun LiveFocusRect(focus: LiveFocus, frame: Bitmap, focusing: Boolean, modifier: Modifier) {
    val appear = remember(focus.seq) { Animatable(0f) }
    LaunchedEffect(focus.seq) { appear.animateTo(1f, tween(170)) }
    val pulse by rememberInfiniteTransition(label = "afPulse").animateFloat(
        0.55f, 1f, infiniteRepeatable(tween(560), RepeatMode.Reverse), label = "afPulseValue",
    )
    Canvas(modifier) {
        val r = fitRect(size.width, size.height, frame.width, frame.height) ?: return@Canvas
        val left = r[0]
        val top = r[1]
        val dw = r[2]
        val dh = r[3]
        val fx = (focus.x - 0.5f) / FujiRemote.AF_COLS
        val fy = (focus.y - 0.5f) / FujiRemote.AF_ROWS
        val side = 62.dp.toPx() * (0.84f + 0.16f * appear.value)
        val half = side / 2f
        var cx = left + fx * dw
        var cy = top + fy * dh
        cx = if (dw < side) left + dw / 2f else cx.coerceIn(left + half, left + dw - half)
        cy = if (dh < side) top + dh / 2f else cy.coerceIn(top + half, top + dh - half)
        val alpha = appear.value * (if (focusing) pulse else 1f)
        val corner = CornerRadius(7.dp.toPx())
        val tl = Offset(cx - half, cy - half)
        val sz = Size(side, side)
        drawRoundRect(Color.Black.copy(alpha = 0.38f * alpha), tl, sz, corner, style = Stroke(3.2.dp.toPx()))
        drawRoundRect(LiveInk.copy(alpha = alpha), tl, sz, corner, style = Stroke(1.5.dp.toPx()))
        drawCircle(LiveInk.copy(alpha = alpha), radius = 1.6.dp.toPx(), center = Offset(cx, cy))
    }
}

@Composable
private fun LiveFilmRow(film: LiveParamState?, enabled: Boolean, onClick: () -> Unit) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    val name = film?.value?.takeIf { it >= 0 }?.let { FujiRemote.filmName(it) }
    val text = if (film == null || film.value < 0) FujiRemote.NONE else liveText(ctx, FujiRemote.PROP_FILM, film.value)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(46.dp).clip(shape).border(1.dp, LiveHair, shape)
            .clickable(enabled = enabled, interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(name?.let { Films.icon(it) } ?: R.drawable.ic_film), null, Modifier.size(17.dp),
            tint = if (enabled) LiveSoft else LiveFaint)
        Text(stringResource(R.string.live_p_film), Modifier.padding(start = 9.dp), color = LiveSoft, style = type(12, 16))
        Text(
            text,
            Modifier.weight(1f).padding(start = 12.dp),
            color = if (enabled) LiveInk else LiveSoft,
            style = type(14, 20, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
        )
        Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.padding(start = 3.dp).size(15.dp),
            tint = if (enabled) LiveFaint else LiveHair)
    }
}

@Composable
private fun LiveParamBar(params: Map<Int, LiveParamState>, enabled: Boolean, onPick: (LiveParam) -> Unit) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp).height(58.dp).clip(shape).border(1.dp, LiveHair, shape),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BarParams.forEachIndexed { index, param ->
            if (index > 0) Box(Modifier.width(1.dp).fillMaxHeight().background(LiveHair))
            val p = params[param.code]
            val can = enabled && p != null
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .clickable(enabled = can, interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button) { onPick(param) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(stringResource(param.label),
                    color = LiveSoft, style = type(11, 15), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(2.dp))
                Text(
                    when {
                        p == null || p.value < 0 -> FujiRemote.NONE
                        param == LiveParam.Iso && FujiRemote.autoIso(p.value) -> stringResource(R.string.live_auto)
                        else -> liveText(ctx, param.code, p.value)
                    },
                    color = if (p != null) LiveInk else LiveFaint,
                    style = type(15, 20, medium = true), maxLines = 1,
                )
            }
        }
    }
}

/** Shared tray for manual exposure settings and film simulation. */
@Composable
private fun LiveDialPanel(
    param: LiveParam, state: LiveParamState?,
    onSelect: (Long) -> Unit, onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val shape = RoundedCornerShape(20.dp)
    val values = state?.values.orEmpty()
    val current = state?.value ?: -1L
    // Nearest notch on the dial to the value the body really holds (XApp h.t): works even when the
    // camera reports a value that is not literally one of the table entries.
    val initial = remember(values, current, state?.pending) {
        if (values.isEmpty()) 0 else FujiRemote.dialIndexOf(param.code, state?.pending ?: current, values.toLongArray())
    }
    Column(
        Modifier.padding(horizontal = 14.dp).padding(bottom = 14.dp).fillMaxWidth()
            .clip(shape).background(LiveTray).border(1.dp, LiveHair, shape)
            .padding(top = 8.dp, bottom = 12.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().height(40.dp).padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(param.label), color = LiveSoft, style = type(12, 16), modifier = Modifier.weight(1f))

            Box(
                Modifier.size(width = 56.dp, height = 36.dp).clip(RoundedCornerShape(10.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onDismiss),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.live_done), color = LiveInk, style = type(13, 18, medium = true))
            }
        }
        if (values.isEmpty()) {
            Text(
                liveText(ctx, param.code, current),
                Modifier.fillMaxWidth().padding(top = 8.dp),
                color = LiveInk, style = type(24, 30, medium = true), textAlign = TextAlign.Center,
            )
            Text(
                stringResource(R.string.live_no_values),
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 6.dp),
                color = LiveSoft, style = type(13, 18), textAlign = TextAlign.Center,
            )
        } else {
            key(values) {
                LiveDial(
                    values = values,
                    initialIndex = initial,
                    film = param == LiveParam.Film,
                    text = { index -> liveText(ctx, param.code, values[index]) },
                    onIndex = { index -> onSelect(values[index]) },
                )
            }
        }
    }
}

@Composable
private fun LiveDial(
    values: List<Long>,
    initialIndex: Int,
    film: Boolean,
    text: (Int) -> String,
    onIndex: (Int) -> Unit,
) {
    val itemPx = with(LocalDensity.current) { DialItem.toPx() }
    val limit = values.lastIndex.toFloat()
    var position by remember { mutableFloatStateOf(initialIndex.toFloat()) }
    val index by remember { derivedStateOf { position.roundToInt() } }
    val scope = rememberCoroutineScope()
    var motion by remember { mutableStateOf<Job?>(null) }
    var dragging by remember { mutableStateOf(false) }
    val select by rememberUpdatedState(onIndex)

    fun move(to: Float) {
        val before = position.roundToInt()
        position = to.coerceIn(0f, limit)
        val after = position.roundToInt()
        if (before != after) select(after)
    }

    // Interruptible momentum in stops. Slow releases settle to the nearest stop, fast ones
    // coast for about 100 ms of travel with a cap so a short flick cannot cross the whole scale.
    fun settle(target: Float) {
        motion?.cancel()
        val end = target.coerceIn(0f, limit).roundToInt().toFloat()
        val distance = abs(end - position)
        if (distance == 0f) {
            motion = null
            return
        }
        motion = scope.launch {
            animate(position, end, animationSpec = tween(
                durationMillis = (125 + 36 * distance).roundToInt().coerceAtMost(420),
                easing = androidx.compose.animation.core.CubicBezierEasing(0.25f, 0.68f, 0.38f, 1f),
            )) { value, _ -> move(value) }
            motion = null
        }
    }

    // A camera correction must never issue a second write, or fight an active finger.
    LaunchedEffect(initialIndex, dragging, motion) {
        if (!dragging && motion == null && position != initialIndex.toFloat()) {
            animate(position, initialIndex.toFloat(), animationSpec = tween(150)) { value, _ -> position = value }
        }
    }

    val drag = rememberDraggableState { delta ->
        move(LiveDialMotion.drag(position, delta, itemPx, values.lastIndex))
    }
    Column(
        Modifier.fillMaxWidth().draggable(
            state = drag, orientation = Orientation.Horizontal,
            startDragImmediately = motion != null,
            onDragStarted = {
                dragging = true
                motion?.cancel()
                motion = null
            },
            onDragStopped = { velocity ->
                settle(LiveDialMotion.target(position, velocity, itemPx, values.lastIndex).toFloat())
                dragging = false
            },
        ),
    ) {
        Text(
            text(index),
            Modifier.fillMaxWidth().padding(top = 2.dp),
            color = LiveInk, style = type(if (film) 19 else 25, 31, medium = true),
            textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(top = 6.dp).height(54.dp).clipToBounds(),
            contentAlignment = Alignment.Center,
        ) {
            // Each visible label is independently centred in the viewport. No oversized row
            // (Compose would centre that row too), no accumulated dp rounding over long scales.
            val radius = (maxWidth / DialItem / 2f).roundToInt() + 1
            val first = (index - radius).coerceAtLeast(0)
            val last = (index + radius).coerceAtMost(values.lastIndex)
            for (i in first..last) key(i) {
                val selected = i == index
                Column(
                    Modifier.width(DialItem).fillMaxHeight().graphicsLayer {
                        val distance = i - position
                        translationX = LiveDialMotion.offset(i, position, itemPx)
                        val weight = (1f - abs(distance)).coerceIn(0f, 1f)
                        alpha = 0.62f + 0.38f * weight
                        scaleX = 0.90f + 0.10f * weight
                        scaleY = scaleX
                    }.clickable(
                        interactionSource = remember { MutableInteractionSource() }, indication = null,
                        role = Role.Button,
                    ) { settle(i.toFloat()) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    val label = text(i)
                    val ink = if (selected) LiveInk else LiveSoft
                    val icon = if (film) FujiRemote.filmName(values[i])?.let { Films.icon(it) } else null
                    if (icon != null) {
                        Icon(painterResource(icon), label, Modifier.size(26.dp), tint = ink)
                    } else {
                        val notch = if (label.contains('≤')) "≤" + label.substringAfter('≤') else label
                        Text(notch, color = ink, style = type(if (notch.length > 7) 10 else 13, 19, medium = selected),
                            maxLines = 1, softWrap = false)
                    }
                    Spacer(Modifier.height(5.dp))
                    Box(Modifier.size(4.dp).clip(CircleShape).background(if (selected) LiveInk else LiveFaint))
                }
            }
            Box(Modifier.align(Alignment.TopCenter).padding(top = 2.dp).width(12.dp).height(2.dp)
                .clip(CircleShape).background(LiveInk))
        }
    }
}
@Composable
private fun LiveShutterRow(ui: LiveUi, ready: Boolean, onSwitch: () -> Unit, onCapture: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 30.dp).padding(top = 12.dp, bottom = 16.dp).height(84.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        val recording = ui.recordingSince != null
        val canSwitch = ready && !recording && !ui.focusing
        Box(
            Modifier.size(52.dp).clip(CircleShape)
                .border(1.dp, if (canSwitch) LiveHairStrong else LiveHair, CircleShape)
                .clickable(enabled = canSwitch, role = Role.Button, onClick = onSwitch),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (ui.movieMode) R.drawable.ic_camera else R.drawable.ic_live_video),
                stringResource(if (ui.movieMode) R.string.live_to_photo else R.string.live_to_video),
                Modifier.size(22.dp), tint = if (canSwitch) LiveInk else LiveFaint,
            )
        }
        LiveShutterButton(
            capturing = ui.capturing || ui.movieBusy,
            movie = ui.movieMode,
            recording = recording,
            enabled = ready && (!ui.focusing || recording),
            description = stringResource(when {
                recording -> R.string.live_stop_record
                ui.movieMode -> R.string.live_start_record
                else -> R.string.live_shutter
            }),
            onClick = onCapture,
        )
        LiveLastShot(shot = ui.postview, shots = ui.shots)
    }
}

@Composable
private fun LiveShutterButton(
    capturing: Boolean, movie: Boolean, recording: Boolean,
    enabled: Boolean, description: String, onClick: () -> Unit,
) {
    val disc by animateFloatAsState(when {
        recording -> 0.56f
        capturing -> 0.8f
        else -> 1f
    }, tween(180), label = "shutterDisc")
    val ink = if (enabled || capturing) LiveInk else LiveFaint
    Box(
        Modifier.size(76.dp).clip(CircleShape)
            .clickable(enabled = enabled, interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.fillMaxSize().border(1.5.dp, ink, CircleShape))
        if (capturing) {
            val spin by rememberInfiniteTransition(label = "shutterSpin").animateFloat(
                0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "shutterSpinValue",
            )
            Canvas(Modifier.size(76.dp)) {
                val stroke = 2.dp.toPx()
                val r = (size.minDimension - stroke) / 2f
                drawArc(
                    color = LiveInk, startAngle = spin - 90f, sweepAngle = 90f, useCenter = false,
                    topLeft = Offset(center.x - r, center.y - r), size = Size(r * 2, r * 2),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
            }
        }
        Box(Modifier.size(56.dp).graphicsLayer { scaleX = disc; scaleY = disc }
            .background(if (movie) LiveRed else ink, if (recording) RoundedCornerShape(10.dp) else CircleShape))
    }
}

@Composable
private fun LiveLastShot(shot: Bitmap?, shots: Int) {
    val shape = CircleShape
    val appear = remember { Animatable(1f) }
    LaunchedEffect(shots) {
        if (shots > 0 && shot != null) {
            appear.snapTo(0.6f)
            appear.animateTo(1f, tween(320))
        }
    }
    Box(
        Modifier.size(52.dp).clip(shape).border(1.dp, if (shot != null) LiveHairStrong else LiveHair, shape),
        contentAlignment = Alignment.Center,
    ) {
        if (shot != null) {
            Image(
                shot.asImageBitmap(), stringResource(R.string.live_last_shot),
                Modifier.fillMaxSize().graphicsLayer {
                    val s = 0.82f + 0.18f * appear.value
                    alpha = appear.value
                    scaleX = s
                    scaleY = s
                },
                contentScale = ContentScale.Crop,
            )
        } else {
            Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(18.dp), tint = LiveFaint)
        }
    }
}
