package com.fujixfer.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fujixfer.app.DisplayNames.galleryModel
import kotlinx.coroutines.launch
import kotlin.math.*
import kotlin.random.Random

// Position stars in a volume. Near points travel faster and leave a short exposure trail.
private class Star(random: Random) {
    val x = random.nextFloat() * 2f - 1f
    val y = random.nextFloat() * 2f - 1f
    val depth = random.nextFloat()
    val light = random.nextFloat().pow(4)
    val tint = when (random.nextInt(10)) {
        0 -> Color(0xFFFFDFBA)
        1, 2 -> Color(0xFF9BBEFF)
        else -> Color(0xFFE7F0FF)
    }
}

// A distant tilted band of dust, built once off the main thread at six spatial scales.
private val deepField by lazy {
    val w = 320
    val h = 576
    val random = Random(493)
    val field = FloatArray(w * h)
    var strength = 1f
    for (cell in listOf(64, 32, 16, 8, 4, 2)) {
        val stride = w / cell + 2
        val noise = FloatArray(stride * (h / cell + 2)) { random.nextFloat() - .5f }
        val blend = FloatArray(cell) { i -> val f = i.toFloat() / cell; f*f*(3f-2f*f) }
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y / cell) * stride + x / cell
            val u = blend[x % cell]
            val v = blend[y % cell]
            val a = noise[i] * (1-u) + noise[i+1] * u
            val b = noise[i+stride] * (1-u) + noise[i+stride+1] * u
            field[y*w+x] += (a * (1-v) + b * v) * strength
        }
        strength *= .68f
    }
    val pixels = IntArray(w*h) { i ->
        val x = (i % w).toFloat() / w
        val y = (i / w).toFloat() / h
        val n = field[i]
        val distance = y - .72f + x * .59f + n * .09f
        val opacity = exp(-55f * distance * distance) * (.65f + n).coerceIn(0f, 1.4f)
        val grain = if (random.nextFloat() < .028f) 48f else 0f
        val a = ((38f + grain) * opacity).toInt()
        android.graphics.Color.argb(a, (75 + 48*x).toInt(), 119, 190)
    }
    android.graphics.Bitmap.createBitmap(pixels, w, h, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
internal fun NightSky(amount: Float, moving: Boolean = true, forceDark: Boolean = false) {
    val light = !forceDark && !isSystemInDarkTheme()
    if (light && amount > 0f) {
        Box(Modifier.fillMaxSize().paperSurface())
        return
    }
    val dust by produceState<ImageBitmap?>(null, light) {
        if (light) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { deepField }
    }
    val stars = remember { val rng = Random(38); List(1150) { Star(rng) } }
    val phase = if (moving) rememberInfiniteTransition(label = "sky").animateFloat(
        0f, 6.283185f, infiniteRepeatable(tween(38000, easing = LinearEasing)), label = "drift"
    ) else null
    Canvas(Modifier.fillMaxSize().paperSurface()) {
        val t = phase?.value ?: 1.6f
        val w = size.width
        val h = size.height
        val span = min(w, h)
        if (!light) drawRect(Color(0xFF01040D), alpha = amount)
        fun haze(x: Float, y: Float, radius: Float, tint: Color, opacity: Float) {
            val p = Offset(w * x, h * y)
            drawCircle(Brush.radialGradient(listOf(tint.copy(alpha = opacity * if (light) .35f else 1f), tint.copy(alpha = 0f)), p, radius * span),
                radius * span, p)
        }
        haze(.14f + .34f * sin(t), .26f + .12f * cos(t), .95f, if (light) Color(0xFF5373BD) else Color(0xFF538BAF), .27f * (1f - amount))
        haze(.8f + .28f * cos(t), .46f + .23f * sin(t), .88f, if (light) Color(0xFFCE9A51) else Color(0xFF8274CF), .25f * (1f - amount))
        haze(.45f + .35f * cos(t), .92f, .72f, Color(0xFF456B99), .18f * (1f - amount))
        haze(.5f, .35f, .48f, Color(0xFF718CFF), .16f - .10f * amount)
        if (amount <= 0f) return@Canvas
        val focus = Offset(w * (.5f + .028f * sin(t)), h * (.33f + .012f * cos(t)))
        haze(.04f + .09f * sin(t), .56f, .76f, Color(0xFF2F4E97), .22f * amount)
        haze(.96f, .16f + .07f * cos(t), .70f, Color(0xFF534485), .18f * amount)
        haze(.27f, .45f, .35f, Color(0xFF39577A), .12f * amount)
        dust?.let { image ->
            drawImage(image, dstOffset = androidx.compose.ui.unit.IntOffset(
                (-w * (.045f + .032f * sin(t))).toInt(), (-h * (.04f + .025f * cos(t))).toInt()),
                dstSize = androidx.compose.ui.unit.IntSize((w * 1.1f).toInt(), (h * 1.1f).toInt()),
                alpha = amount * .82f)
        }
        val travel = t * (3f / 6.283185f)
        stars.forEach { star ->
            // Wrap beyond the viewer, fading in at the far plane.
            val z = 1f - (star.depth + travel) % 1f
            if (z < .04f) return@forEach
            val x = star.x * .56f * w / z
            val y = star.y * .72f * h / z
            val p = focus + Offset(x, y)
            if (p.x !in -8f..w+8f || p.y !in -8f..h+8f) return@forEach
            val brightness = min(1f, (1f-z)*6f) * min(1f, (z-.04f)*24f)
            val alpha = amount * brightness * (.24f + .74f * star.light) * (1f - .55f * z)
            val radius = (.20f + .16f * star.light + .14f / z).coerceAtMost(1.45f) * density
            val ink = star.tint
            if (z < .4f) {
                val tail = (.0024f / z) * amount
                drawLine(ink, p - Offset(x * tail, y * tail), p,
                    strokeWidth = radius * 1.45f, cap = StrokeCap.Round, alpha = alpha * .56f)
            }
            if (star.light > .76f) drawCircle(ink, radius * 3.4f, p, alpha = alpha * .09f)
            drawCircle(ink, radius, p, alpha = alpha)
        }
    }
}

@Composable
internal fun SkyButton(icon: Int, description: String, active: Boolean = false, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(contentAlignment = Alignment.Center) {
        GlassIconButton(onClick = onClick) {
            Icon(painterResource(icon), description, Modifier.size(21.dp),
                tint = if (active) c.onSurface else c.onSurface.copy(alpha = .78f))
        }
        // 激活态用底部短下划线，替代红点提示。
        if (active) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp).width(14.dp).height(2.dp)
                .clip(RoundedCornerShape(1.dp)).background(c.onSurface))
        }
    }
}

private val stages = listOf(R.drawable.sky_bt, R.drawable.sky_hotspot, R.drawable.sky_wifi, R.drawable.sky_album)

@Composable
private fun Lens(stage: ConnectingUi, live: Boolean, morph: Float, linking: Boolean, finishing: Boolean, intro: Animatable<Float, AnimationVector1D>, reveal: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val lightTheme = !isSystemInDarkTheme()
    val markBase = if (lightTheme) Color(0xFF716D64) else Color(0xFFF2EFE8)
    val ink = c.onSurface
    // Keep the reveal across tab switches and returns from the Android photo picker.
    LaunchedEffect(reveal, linking) {
        if (linking) intro.snapTo(1f)
        else if (reveal && intro.value < 1f) intro.animateTo(1f, tween(960, easing = LinearOutSlowInEasing))
    }
    val progress = remember { Animatable(0f) }
    LaunchedEffect(linking, stage.step, stage.startedAt, finishing) {
        when {
            !linking -> progress.snapTo(0f)
            finishing -> progress.animateTo(1f, tween(335))
            else -> {
                // Only an actual step change crosses a quarter boundary.
                val base = stage.step * .25f
                progress.animateTo(base, tween(320))
                val typical = (stage.typical.getOrNull(stage.step) ?: 7500L).coerceIn(1200L, 60000L)
                progress.animateTo(base + .23f, tween(typical.toInt(), easing = LinearOutSlowInEasing))
            }
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            // quiet corner registration marks around the lens on the home screen
            if (morph < .6f) {
                val mark = markBase.copy(alpha = .42f * (1f - morph / .6f))
                val inset = size.minDimension * .015f
                val len = size.minDimension * .075f
                val sw = 1.2.dp.toPx()
                val l = inset; val t = inset; val rr = size.width - inset; val b = size.height - inset
                drawLine(mark, Offset(l, t + len), Offset(l, t), sw, StrokeCap.Round)
                drawLine(mark, Offset(l, t), Offset(l + len, t), sw, StrokeCap.Round)
                drawLine(mark, Offset(rr - len, t), Offset(rr, t), sw, StrokeCap.Round)
                drawLine(mark, Offset(rr, t), Offset(rr, t + len), sw, StrokeCap.Round)
                drawLine(mark, Offset(rr, b - len), Offset(rr, b), sw, StrokeCap.Round)
                drawLine(mark, Offset(rr, b), Offset(rr - len, b), sw, StrokeCap.Round)
                drawLine(mark, Offset(l + len, b), Offset(l, b), sw, StrokeCap.Round)
                drawLine(mark, Offset(l, b), Offset(l, b - len), sw, StrokeCap.Round)
            }
            if (morph > 0f) {
                // 与下载页一致的锥形渐变进度环：单色、透明尾端、实色头部，无光晕/轨道，颜色随深浅主题反色。
                val stroke = (size.minDimension * .10f).coerceIn(1.4.dp.toPx(), 6.5.dp.toPx())
                val ringRadius = (size.minDimension - stroke) / 2f
                drawOpticalRing(ink, progress.value, 0f, stroke, ringRadius, alpha = morph)
            }
        }
        if (morph < 1f) {
            Box(Modifier.fillMaxSize(.855f).graphicsLayer {
                alpha = intro.value * (1f - morph)
                scaleX = .88f + intro.value * .12f - .25f * morph
                scaleY = scaleX
                rotationZ = (intro.value - 1f) * 9f + 22f * morph
            }) {
                Image(painterResource(R.drawable.orbit_lens), null, Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize().clip(CircleShape)) {
                    val x = size.width * (intro.value * 2.1f - .55f)
                    val d = size.width * .28f
                    drawRect(Brush.linearGradient(listOf(Color.Transparent, Color(0x49C3EAFF), Color.Transparent),
                        Offset(x - d, 0f), Offset(x + d, .8f*d)))
                }
            }
        }
        if (morph > 0f) {
            Column(Modifier.graphicsLayer { alpha = morph * morph; scaleX = morph; scaleY = morph },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Crossfade(if (finishing) R.drawable.ic_check else if (stage.usb) R.drawable.ic_usb
                    else if (live && stage.step == 3) R.drawable.ic_play else stages[stage.step],
                    animationSpec = tween(220), label = "symbol") { id ->
                    Icon(painterResource(id), null, Modifier.size(54.dp), tint = ink)
                }
                val percent by remember { derivedStateOf { (progress.value * 100).toInt() } }
                Text("$percent%", Modifier.padding(top = 10.dp), color = ink, style = type(25, 30, medium = true))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrbitHome(
    ui: ConnectUi, ssid: String, onSsid: (String) -> Unit, pass: String, onPass: (String) -> Unit,
    a: ConnectActions, stage: ConnectingUi, linking: Boolean, finishing: Boolean, connected: Boolean,
    live: Boolean, chooseMode: (Boolean) -> Unit,
    intro: Animatable<Float, AnimationVector1D>, reveal: Boolean, onReturn: () -> Unit, onDisconnect: () -> Unit, onCancel: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    var options by remember(linking, connected) { mutableStateOf(false) }
    val morph by animateFloatAsState(
        if (linking) 1f else 0f,
        animationSpec = tween(if (linking) 860 else 380, easing = CubicBezierEasing(.36f, .04f, .22f, 1f)),
        label = "orbit",
    )
    NightSky(morph, moving = !options && (reveal || linking))
    BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
        val bar = if (linking) 0.dp else TabHeight
        val compact = maxHeight - bar < 620.dp
        val side = minOf(maxWidth * .81f, maxHeight * (if (compact) .36f else .42f), 328.dp).coerceAtLeast(148.dp)
        val height = maxHeight - bar
        Column(Modifier.fillMaxSize().padding(bottom = bar).verticalScroll(rememberScrollState()).heightIn(min = height)
            .padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (linking) {
                Spacer(Modifier.height(52.dp))
            } else {
                Row(Modifier.fillMaxWidth().height(52.dp), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.connection_title), Modifier.weight(1f), color = c.onSurface,
                        style = type(22, 30, medium = true).copy(letterSpacing = .4.sp))
                }
            }
            val gap = height * .38f - side / 2 - 64.dp
            if (!linking) {
                Spacer(Modifier.height((gap - 50.dp).coerceIn(0.dp, 105.dp)))
                CameraModes(live, chooseMode)
                Spacer(Modifier.height(if (compact) 6.dp else 14.dp))
            } else Spacer(Modifier.height(gap.coerceIn(4.dp, 160.dp)))
            Lens(stage, live, morph, linking, finishing, intro, reveal, Modifier.size(side).graphicsLayer {
                translationY = -side.toPx() * .13f * morph
                scaleX = 1f - .18f * morph
                scaleY = scaleX
            })
            if (linking) {
                val title = when {
                    stage.disconnecting -> stage.title
                    finishing -> stringResource(R.string.sky_ready)
                    !stage.usb && stage.step == 1 -> stringResource(R.string.sky_hotspot_start)
                    else -> stage.title
                }
                StageText(title)
            } else {
                val model = remember(ui.cameraName) { galleryModel(ui.cameraName) }
                Text(model, Modifier.padding(top = if (compact) 4.dp else 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = type(26, 34, medium = true).copy(letterSpacing = .4.sp), color = c.onSurface)
                if (connected) {
                    Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF6FC58B)))
                        Text(stringResource(R.string.sky_camera), Modifier.padding(start = 7.dp), color = c.onSurface, style = type(13, 20, medium = true))
                        Box(Modifier.padding(start = 4.dp)) {
                            GlassTextButton(onClick = onDisconnect) { Text(stringResource(R.string.disconnect), color = c.onSurfaceVariant) }
                        }
                    }
                } else {
                    val sync = LocationSyncService.status
                    val statusLine = if (sync == 0) ui.pairTag else stringResource(sync)
                    Row(
                        Modifier.padding(top = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(5.dp).clip(CircleShape).background(when {
                            sync == R.string.geo_sent -> Color(0xFF52A871)
                            sync != 0 && sync != R.string.geo_wait_fix -> c.outline
                            ui.paired -> Color(0xFF2E7CF6)
                            else -> c.onSurface
                        }))
                        Text(statusLine.ifBlank { ui.pairTag }, Modifier.padding(start = 6.dp), color = c.onSurface,
                            style = type(12, 18, medium = true), maxLines = 1)
                    }
                }
            }
            Spacer(Modifier.height(18.dp))
            Spacer(Modifier.weight(1f))
            Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (linking) {
                    FujiButton(stringResource(R.string.cancel), onCancel, Modifier.fillMaxWidth(), ButtonKind.Outlined,
                        enabled = !finishing && !stage.disconnecting, height = 48.dp, contentColor = c.onSurface)
                } else {
                    if (!connected) {
                        Row(Modifier.padding(bottom = 10.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            GlassTextButton(onClick = { options = true }) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(stringResource(R.string.sky_more), color = c.onSurface)
                                    Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.padding(start = 2.dp).size(14.dp), tint = c.onSurfaceVariant)
                                }
                            }
                            if (ui.cachedCount > 0) {
                                GlassTextButton(onClick = a.onSavedGallery) {
                                    Text("${stringResource(R.string.sky_saved)} · ${ui.cachedCount}", color = c.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    val label = when { live -> R.string.live_enter; connected -> R.string.sky_gallery; ui.useWifi -> R.string.connect; else -> R.string.connect_usb }
                    val icon = when { live -> R.drawable.ic_play; connected -> R.drawable.sky_album; ui.useWifi -> R.drawable.sky_bt; else -> R.drawable.ic_usb }
                    FujiButton(stringResource(label), if (connected) onReturn else a.onConnect,
                        Modifier.fillMaxWidth(), ButtonKind.Filled, enabled = connected || ui.canConnect, height = 56.dp, icon = icon)
                    if (connected) Spacer(Modifier.height(12.dp)) else Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
    if (options) {
        val configuration = androidx.compose.ui.platform.LocalConfiguration.current
        val shortWindow = configuration.screenHeightDp < 560
        // Measure the content, not the modal container. Expanded then anchors at
        // fullHeight-sheetHeight, leaving a real gap below the status bar.
        val panelHeight = (configuration.screenHeightDp * if (shortWindow) .78f else .72f).dp
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        fun hideSheet(after: (() -> Unit)? = null) {
            scope.launch {
                try {
                    sheetState.hide()
                } finally {
                    options = false
                    after?.invoke()
                }
            }
        }
        ModalBottomSheet(onDismissRequest = {
            if (ui.manualOpen) a.onManualToggle()
            options = false
        },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            containerColor = c.surfaceContainer, contentColor = c.onSurface,
            scrimColor = Color.Black.copy(alpha = .32f),
            dragHandle = null,
            sheetState = sheetState) {
            Box(Modifier.fillMaxWidth().height(panelHeight)) {
                ConnectionOptions(ui, ssid, onSsid, pass, onPass, ConnectActions(
                    a.onWifi, a.onUsb, { options = false; a.onConnect() }, { options = false; a.onRepair() },
                    { options = false; a.onForget() }, a.onManualToggle, { options = false; a.onManualConnect() },
                    a.onLog, a.onShareLog
                ), onClose = {
                    if (ui.manualOpen) a.onManualToggle()
                    hideSheet()
                })
            }
        }
    }
}

/** Stage copy transition: old line slides out to the right, a sheen sweeps through the glyphs, new line settles from the left. */
@Composable
private fun StageText(text: String) {
    val phase by rememberInfiniteTransition(label = "search").animateFloat(
        0f, 1f, infiniteRepeatable(tween(1150, delayMillis = 520, easing = LinearEasing)), label = "highlight"
    )
    AnimatedContent(
        targetState = text,
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 46.dp),
        transitionSpec = {
            (slideInHorizontally(tween(290, easing = OpticalEnter)) { -it / 7 } + fadeIn(tween(180, delayMillis = 100))) togetherWith
                (slideOutHorizontally(tween(160, easing = OpticalExit)) { it / 7 } + fadeOut(tween(110)))
        },
        contentAlignment = Alignment.Center,
        label = "stageText",
    ) { value ->
        val dark = isSystemInDarkTheme()
        val base = MaterialTheme.colorScheme.onSurface
        var textWidth by remember(value) { mutableIntStateOf(0) }
        val w = textWidth.coerceAtLeast(1).toFloat()
        // A short bright leading edge and a longer trailing fade, then a pause.
        val band = w * .58f
        val start = (w + band) * phase - band
        val resting = if (dark) base.copy(alpha = .46f) else Color.Black
        val tail = if (dark) base.copy(alpha = .58f) else Color(0xFF353535)
        val peak = if (dark) base else Color(0xFFAEAEAE)
        val sheen = Brush.horizontalGradient(
            0f to resting, .36f to tail,
            .65f to peak, .81f to peak, 1f to resting,
            startX = start, endX = start + band,
        )
        Text(
            value, textAlign = TextAlign.Center,
            style = type(19, 28, medium = true).copy(brush = sheen),
            onTextLayout = { textWidth = it.size.width },
        )
    }
}
