package com.fujixfer.app

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fujixfer.app.DisplayNames.galleryModel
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
internal fun NightSky(amount: Float, moving: Boolean = true) {
    val light = !isSystemInDarkTheme()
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
    GlassIconButton(onClick, active) {
        Icon(painterResource(icon), description, Modifier.size(21.dp), tint = if (active) c.onPrimary else c.onSurface)
    }
}

private val stages = listOf(R.drawable.sky_bt, R.drawable.sky_hotspot, R.drawable.sky_wifi, R.drawable.sky_album)

@Composable
private fun Lens(stage: ConnectingUi, morph: Float, linking: Boolean, finishing: Boolean, launch: Int, reveal: Boolean, modifier: Modifier) {
    val c = MaterialTheme.colorScheme
    val light = !isSystemInDarkTheme()
    val intro = remember(launch) { Animatable(if (linking) 1f else 0f) }
    LaunchedEffect(launch, reveal, linking) {
        if (linking) intro.animateTo(1f, tween(220, easing = LinearOutSlowInEasing))
        else if (reveal && intro.value < 1f) intro.animateTo(1f, tween(1500, easing = LinearOutSlowInEasing))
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
            val r = size.minDimension * (.47f - .017f * morph)
            val track = (.8f + 9.2f * morph).dp.toPx()
            if (morph > 0f) {
                drawCircle(c.primary, r, alpha = morph * .135f, style = Stroke(track))
                val sweep = progress.value * 360f
                val ring = if (light) dayRing else Brush.sweepGradient(listOf(Color(0xFFA7DFFF), Color(0xFF9996FE), Color(0xFF9CB9F2), Color(0xFFA7DFFF)))
                val bounds = androidx.compose.ui.geometry.Size(2*r, 2*r)
                val corner = center - Offset(r, r)
                drawCircle(Color(0xFFBCD7FF), r - track/2, alpha = .25f*morph, style = Stroke(.65.dp.toPx()))
                drawCircle(Color(0xFFBCD7FF), r + track/2, alpha = .26f*morph, style = Stroke(.65.dp.toPx()))
                if (sweep > 0f) {
                    drawArc(ring, -90f, sweep, false, corner, bounds, alpha = .10f * morph,
                        style = Stroke(track * 1.65f, cap = StrokeCap.Round))
                    drawArc(ring, -90f, sweep, false, corner, bounds, alpha = morph,
                        style = Stroke(track * .70f, cap = StrokeCap.Round))
                    val angle = (sweep - 90) * PI.toFloat() / 180
                    val tip = center + Offset(cos(angle), sin(angle)) * r
                    drawCircle(Color(0xFFE3FCFF), track * .24f, tip, alpha = morph)
                }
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
                Crossfade(if (finishing) R.drawable.ic_check else if (stage.usb) R.drawable.ic_usb else stages[stage.step],
                    animationSpec = tween(360), label = "symbol") { id ->
                    Icon(painterResource(id), null, Modifier.size(54.dp), tint = c.primary)
                }
                val percent by remember { derivedStateOf { (progress.value * 100).toInt() } }
                Text("$percent%", Modifier.padding(top = 10.dp), color = c.onSurface, style = type(25, 30, medium = true))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OrbitHome(
    ui: ConnectUi, ssid: String, onSsid: (String) -> Unit, pass: String, onPass: (String) -> Unit,
    a: ConnectActions, stage: ConnectingUi, linking: Boolean, finishing: Boolean, connected: Boolean,
    launch: Int, reveal: Boolean, onReturn: () -> Unit, onDisconnect: () -> Unit, onCancel: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var options by remember(linking, connected) { mutableStateOf(false) }
    val morph by animateFloatAsState(
        if (linking) 1f else 0f,
        animationSpec = tween(if (linking) 860 else 380, easing = CubicBezierEasing(.36f, .04f, .22f, 1f)),
        label = "orbit",
    )
    NightSky(morph, moving = !options && (reveal || linking))
    BoxWithConstraints(Modifier.fillMaxSize().systemBarsPadding()) {
        val compact = maxHeight < 620.dp
        val side = minOf(maxWidth * .81f, maxHeight * .42f, 328.dp).coerceAtLeast(184.dp)
        val height = maxHeight
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).heightIn(min = height)
            .padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(if (linking) R.string.connection_title else R.string.sky_name),
                    Modifier.weight(1f), color = c.onSurface, style = type(22, 30, medium = true).copy(letterSpacing = 1.sp))
                if (!linking) {
                    SkyButton(R.drawable.ic_frame, stringResource(R.string.frame_title), onClick = a.onFrame)
                    SkyButton(R.drawable.ic_log, stringResource(R.string.cd_log), onClick = a.onLog)
                    SkyButton(R.drawable.ic_settings, stringResource(R.string.cd_settings), onClick = a.onSettings)
                }
            }
            // Keep the optical centre fixed when the text and controls below change height.
            Spacer(Modifier.height((height * .38f - side / 2 - 64.dp).coerceIn(4.dp, 160.dp)))
            Lens(stage, morph, linking, finishing, launch, reveal, Modifier.size(side).graphicsLayer {
                translationY = -side.toPx() * .13f * morph
                scaleX = 1f - .18f * morph
                scaleY = scaleX
            })
            if (linking) {
                Text(stringResource(R.string.step_of, if (finishing) 4 else stage.step + 1, 4),
                    color = c.primary, style = type(13, 18, medium = true))
                val title = when {
                    finishing -> stringResource(R.string.sky_ready)
                    !stage.usb && stage.step == 1 -> stringResource(R.string.sky_hotspot_start)
                    else -> stage.title
                }
                Crossfade(title, label = "stage") {
                    Text(it, Modifier.fillMaxWidth().padding(top = 10.dp), color = c.onSurface, style = type(24, 32, medium = true),
                        textAlign = TextAlign.Center)
                }
                if (!stage.usb) {
                    Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        stages.forEachIndexed { i, image ->
                            Icon(painterResource(image), null, Modifier.size(24.dp),
                                tint = if (finishing || i <= stage.step) c.primary else c.outlineVariant)
                        }
                    }
                    val hint = if (stage.step == 2) stringResource(R.string.android_prompt_before) +
                        stringResource(R.string.android_prompt_button) + stringResource(R.string.android_prompt_after)
                        else stepSub(stage.step, stage.step, stage.hasCache)
                    Text(if (finishing) "" else hint, Modifier.padding(top = 14.dp).heightIn(min = 44.dp),
                        color = c.onSurfaceVariant, style = type(14, 21), textAlign = TextAlign.Center)
                }
            } else {
                val model = remember(ui.cameraName) { galleryModel(ui.cameraName) }
                Text(model, Modifier.padding(top = if (compact) 4.dp else 16.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = type(26, 34, medium = true).copy(letterSpacing = 1.sp), color = c.onSurface)
                if (connected) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(7.dp).background(c.primary, CircleShape))
                        Text(stringResource(R.string.sky_camera), Modifier.padding(horizontal = 8.dp), color = c.onSurfaceVariant, style = type(14, 20))
                        GlassTextButton(onClick = onDisconnect) { Text(stringResource(R.string.disconnect)) }
                    }
                } else Text(if (ui.useWifi) ui.pairTag else ui.usbStatus, Modifier.padding(top = 6.dp),
                    color = c.onSurfaceVariant, textAlign = TextAlign.Center, style = type(14, 21))
            }
            Spacer(Modifier.height(18.dp))
            Spacer(Modifier.weight(1f))
            Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (linking) {
                    FujiButton(stringResource(R.string.cancel), onCancel, Modifier.fillMaxWidth(), ButtonKind.Outlined, enabled = !finishing)
                } else {
                    val label = when { connected -> R.string.sky_gallery; ui.useWifi -> R.string.connect; else -> R.string.connect_usb }
                    val icon = when { connected -> R.drawable.sky_album; ui.useWifi -> R.drawable.sky_bt; else -> R.drawable.ic_usb }
                    FujiButton(stringResource(label), if (connected) onReturn else a.onConnect,
                        Modifier.fillMaxWidth(), ButtonKind.Filled, enabled = connected || ui.canConnect, height = 58.dp, icon = icon)
                    if (!connected) {
                        Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.Center) {
                            GlassTextButton(onClick = { options = true }) { Text(stringResource(R.string.sky_more)) }
                            if (ui.cachedCount > 0)
                                GlassTextButton(onClick = a.onSavedGallery) { Text(stringResource(R.string.sky_saved)) }
                        }
                    } else Spacer(Modifier.height(32.dp))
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
        ModalBottomSheet(onDismissRequest = { options = false },
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp),
            containerColor = c.background, contentColor = c.onSurface,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            Box(Modifier.fillMaxWidth().height(panelHeight).paperSurface()) {
                ConnectionOptions(ui, ssid, onSsid, pass, onPass, ConnectActions(
                    a.onWifi, a.onUsb, { options = false; a.onConnect() }, { options = false; a.onRepair() },
                    { options = false; a.onForget() }, a.onManualToggle, { options = false; a.onManualConnect() },
                    a.onLog, a.onShareLog, onSettings = a.onSettings
                ))
            }
        }
    }
}
