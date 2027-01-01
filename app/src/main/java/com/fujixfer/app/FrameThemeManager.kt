package com.fujixfer.app

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.shadow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FrameThemeActivity : ToolActivity() {
    companion object { const val EXTRA_ID = "themeId" }
    private val prefs by lazy { getSharedPreferences("fuji", MODE_PRIVATE) }

    @Composable override fun Content() {
        val context = LocalContext.current
        var themes by remember { mutableStateOf(FrameThemes.all(prefs)) }
        var deleting by remember { mutableStateOf<FrameTheme?>(null) }
        val editor = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            themes = FrameThemes.all(prefs)
        }
        fun openEditor(id: String?) {
            val intent = Intent(context, FrameThemeEditorActivity::class.java)
            if (id != null) intent.putExtra(EXTRA_ID, id)
            editor.launch(intent)
        }
        val c = MaterialTheme.colorScheme
        FrameThemeManager(
            themes, prefs, { themes = FrameThemes.all(prefs) },
            close = { finish() },
            onAdd = { openEditor(null) },
            onEdit = { openEditor(it.id) },
            onDelete = { deleting = it },
        )
        deleting?.let { removed ->
            FujiDialog(
                onDismiss = { deleting = null },
                title = stringResource(R.string.frame_delete_title, removed.name),
                dismissText = stringResource(R.string.cancel),
                confirmText = stringResource(R.string.frame_delete),
                confirmDanger = true,
                onConfirm = {
                    FrameThemes.remove(prefs, removed)
                    AutoFrame.retireBackground(context, removed.image)
                    themes = FrameThemes.all(prefs)
                    deleting = null
                },
            ) {
                Text(stringResource(R.string.frame_delete_note), color = c.onSurfaceVariant, style = type(13, 20))
            }
        }
    }
}

class FrameThemeEditorActivity : ToolActivity() {
    private val prefs by lazy { getSharedPreferences("fuji", MODE_PRIVATE) }

    @Composable override fun Content() {
        val context = LocalContext.current
        val id = intent.getStringExtra(FrameThemeActivity.EXTRA_ID).orEmpty()
        val all = remember(id) { FrameThemes.all(prefs) }
        val existing = all.find { it.id == id }
        if (id.isNotEmpty() && existing == null) {
            LaunchedEffect(Unit) { finish() }
            return
        }
        val theme = existing ?: FrameTheme("", 0xfff2e8d8.toInt())
        val custom = remember(all) { all.filter { it.id.startsWith("user:") } }
        ThemeEditor(theme, custom, cancel = { finish() }) { name, color, key, crop ->
            FrameThemes.save(prefs, theme.takeIf { it.id.isNotEmpty() }, name, color, key, crop)
            if (theme.image != key) AutoFrame.retireBackground(context, theme.image)
            finish()
        }
    }
}

@Composable
private fun FrameThemeManager(
    themes: List<FrameTheme>, prefs: SharedPreferences, reload: () -> Unit, close: () -> Unit, onAdd: () -> Unit,
    onEdit: (FrameTheme) -> Unit, onDelete: (FrameTheme) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var cloud by remember { mutableStateOf(false) }
    var catalog by remember { mutableStateOf<ThemeCatalog.Result?>(null) }
    var hidden by remember(themes) { mutableStateOf(FrameThemes.hidden(prefs)) }
    val sample = remember { android.graphics.BitmapFactory.decodeResource(context.resources, R.drawable.frame_sample, android.graphics.BitmapFactory.Options().apply { inSampleSize = 2 }) }
    val localGrid = rememberLazyGridState()
    val cloudGrid = rememberLazyGridState()
    val grid = if (cloud) cloudGrid else localGrid
    var drag by remember { mutableStateOf<String?>(null) }
    var center by remember { mutableStateOf(Offset.Zero) }
    var fingerY by remember { mutableFloatStateOf(0f) }
    val current by rememberUpdatedState(themes)
    val latestHidden by rememberUpdatedState(hidden)
    fun move(from: Int, to: Int) {
        if (from !in current.indices || to !in current.indices || from == to) return
        val order = current.toMutableList()
        order.add(to, order.removeAt(from))
        FrameThemes.arrange(prefs, order, latestHidden)
        reload()
    }
    val edge = with(LocalDensity.current) { 64.dp.toPx() }
    fun reorder(id: String) {
        val layout = localGrid.layoutInfo
        val y = center.y.coerceIn(layout.viewportStartOffset.toFloat(), layout.viewportEndOffset.toFloat())
        val target = layout.visibleItemsInfo.minByOrNull {
            val dx = center.x - (it.offset.x + it.size.width / 2f)
            val dy = y - (it.offset.y + it.size.height / 2f)
            dx * dx + dy * dy
        } ?: return
        move(current.indexOfFirst { it.id == id }, target.index)
    }
    LaunchedEffect(drag, cloud) {
        val id = drag ?: return@LaunchedEffect
        if (cloud) return@LaunchedEffect
        var previous = withFrameNanos { it }
        while (drag == id) {
            val frame = withFrameNanos { it }
            val dt = ((frame - previous) / 1e9f).coerceAtMost(.05f)
            previous = frame
            val layout = localGrid.layoutInfo
            val speed = when {
                fingerY < layout.viewportStartOffset + edge -> (fingerY - layout.viewportStartOffset - edge) / edge
                fingerY > layout.viewportEndOffset - edge -> (fingerY - layout.viewportEndOffset + edge) / edge
                else -> 0f
            }.coerceIn(-1f, 1f)
            if (speed != 0f && localGrid.scrollBy(speed * edge * 10f * dt) != 0f && drag == id) reorder(id)
        }
    }
    var fetchJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    fun fetch() {
        fetchJob?.cancel()
        catalog = null
        fetchJob = scope.launch { catalog = withContext(Dispatchers.IO) { ThemeCatalog.fetch() } }
    }
    BackHandler(cloud) { cloud = false }
    Column(Modifier.fillMaxSize().background(c.background)) {
        ScreenBar(stringResource(if (cloud) R.string.catalog_title else R.string.frame_manage)) {
            if (cloud) cloud = false else close()
        }
        val source = catalog
        val list = if (cloud) source?.entries.orEmpty().map { it.theme } else themes
        if (cloud && source?.online == false) {
            Column(Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(painterResource(R.drawable.ic_wifi_off), null, Modifier.size(48.dp), tint = c.error)
                Text(stringResource(R.string.catalog_fallback), Modifier.padding(top = 18.dp),
                    style = type(19, 26, medium = true), color = c.onSurface)
                Text(stringResource(R.string.catalog_help), Modifier.padding(top = 8.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center, style = type(13, 20), color = c.onSurfaceVariant)
            }
        } else {
        Text(stringResource(when {
            !cloud -> R.string.frame_manage_hint
            source == null -> R.string.catalog_loading
            source.online -> R.string.catalog_online
            else -> R.string.catalog_fallback
        }), Modifier.padding(horizontal = 18.dp, vertical = 10.dp), style = type(12, 18), color = c.onSurfaceVariant)
        LazyVerticalGrid(GridCells.Fixed(2), state = grid, modifier = Modifier.weight(1f),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            itemsIndexed(list, key = { _, theme -> theme.id }) { index, theme ->
                val off = theme.id in hidden
                var menu by remember { mutableStateOf(false) }
                val dragging = drag == theme.id
                fun position() = grid.layoutInfo.visibleItemsInfo.firstOrNull { it.key == theme.id }
                fun middle() = position()?.let { Offset(it.offset.x + it.size.width / 2f, it.offset.y + it.size.height / 2f) } ?: Offset.Zero
                val scale by animateFloatAsState(if (dragging) 1.035f else 1f,
                    tween(160, easing = OpticalEnter), label = "lift theme")
                val settle = remember { Animatable(Offset.Zero, Offset.VectorConverter) }
                val dropScope = rememberCoroutineScope()
                fun release() {
                    if (drag != theme.id) return
                    val offset = center - middle()
                    drag = null
                    dropScope.launch {
                        settle.snapTo(offset)
                        settle.animateTo(Offset.Zero, tween(210, easing = OpticalEnter))
                    }
                }
                val placement = if (dragging || cloud) Modifier else Modifier.animateItem(
                    fadeInSpec = null, placementSpec = tween(230, easing = OpticalEnter), fadeOutSpec = null)
                Column(placement.zIndex(if (dragging || settle.isRunning) 2f else 0f).graphicsLayer {
                    val delta = if (dragging) center - middle() else settle.value
                    translationX = delta.x
                    translationY = delta.y
                    scaleX = scale
                    scaleY = scale
                }.clip(RoundedCornerShape(16.dp)).background(c.surfaceContainer)) {
                    val gesture = if (cloud) Modifier else Modifier.pointerInput(theme.id, hidden) {
                        detectDragGesturesAfterLongPress(onDragStart = {
                            center = middle()
                            fingerY = (position()?.offset?.y ?: 0) + it.y
                            drag = theme.id
                        }, onDragEnd = ::release, onDragCancel = ::release) { change, amount ->
                            change.consume()
                            center += amount
                            fingerY += amount.y
                            reorder(theme.id)
                        }
                    }
                    Box(Modifier.fillMaxWidth().aspectRatio(1.03f).then(gesture), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxSize().padding(start = 16.dp, end = 16.dp, top = 32.dp, bottom = 5.dp)
                            .graphicsLayer { alpha = if (!cloud && off) .46f else 1f },
                            contentAlignment = Alignment.Center) {
                            ThemeMiniature(theme, sample)
                        }
                        Text((index + 1).toString().padStart(2, '0'),
                            Modifier.align(Alignment.TopStart).padding(start = 12.dp, top = 8.dp),
                            color = if (androidx.compose.foundation.isSystemInDarkTheme()) Color.White else Color.Black,
                            style = type(12, 16).copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontFeatureSettings = "tnum"),
                            maxLines = 1)
                    }
                    Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(theme.label(context), Modifier.weight(1f), style = type(13, 19, medium = true),
                            color = c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (cloud) {
                            val installed = themes.find { it.id == theme.id }
                            val ready = (installed?.revision ?: 0) >= theme.revision
                            GlassTextButton({
                                if (!ready) {
                                    prefs.edit().putString(theme.id, source!!.entries[index].json).apply()
                                    reload()
                                }
                            }) {
                                Text(stringResource(when {
                                    ready -> R.string.catalog_added
                                    installed != null -> R.string.catalog_update
                                    else -> R.string.catalog_add
                                }), style = type(12, 17), color = if (ready) c.onSurfaceVariant else c.primary)
                            }
                        } else {
                            val last = !off && themes.count { it.id !in hidden } == 1
                            Box(Modifier.size(36.dp).clickable {
                                if (last) android.widget.Toast.makeText(context, R.string.frame_keep_one, android.widget.Toast.LENGTH_SHORT).show()
                                else {
                                    hidden = if (off) hidden - theme.id else hidden + theme.id
                                    FrameThemes.arrange(prefs, themes, hidden)
                                }
                            }, contentAlignment = Alignment.Center) {
                                Icon(painterResource(if (off) R.drawable.ic_eye_off else R.drawable.ic_eye),
                                    stringResource(if (off) R.string.frame_show else R.string.frame_hide),
                                    Modifier.size(18.dp), tint = if (off) c.onSurfaceVariant else c.onSurface)
                            }
                            Box {
                                Box(Modifier.size(34.dp).clickable { menu = true }, contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.ic_more), stringResource(R.string.sky_more), Modifier.size(18.dp))
                                }
                                DropdownMenu(menu, { menu = false }) {
                                    if (index > 0) DropdownMenuItem({ Text(stringResource(R.string.frame_first)) }, { menu = false; move(index, 0) })
                                    if (index > 0) DropdownMenuItem({ Text(stringResource(R.string.frame_prev)) }, { menu = false; move(index, index - 1) })
                                    if (index < list.lastIndex) DropdownMenuItem({ Text(stringResource(R.string.frame_next)) }, { menu = false; move(index, index + 1) })
                                    if (theme.id.startsWith("user:")) DropdownMenuItem({ Text(stringResource(R.string.frame_edit)) }, { menu = false; onEdit(theme) })
                                    if (theme.id.startsWith("user:") || theme.id.startsWith("cloud:"))
                                        DropdownMenuItem({ Text(stringResource(R.string.frame_delete), color = c.error) }, { menu = false; onDelete(theme) })
                                }
                            }
                        }
                    }
                }
            }
        }
        }
        Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (cloud) {
                FujiButton(stringResource(R.string.catalog_retry), { fetch() }, Modifier.weight(1f), ButtonKind.Outlined, enabled = source != null)
                FujiButton(stringResource(R.string.frame_manage), { cloud = false }, Modifier.weight(1f), ButtonKind.Filled, height = 46.dp)
            } else {
                FujiButton(stringResource(R.string.catalog_title), { cloud = true; fetch() }, Modifier.weight(1f), ButtonKind.Outlined)
                FujiButton(stringResource(R.string.frame_add), onAdd, Modifier.weight(1f), ButtonKind.Filled, height = 46.dp, icon = R.drawable.ic_plus)
            }
        }
    }
}

@Composable
private fun ThemeMiniature(theme: FrameTheme, image: Bitmap) {
    val context = LocalContext.current
    val font = remember { appTypeface(context.resources) }

    val caption = remember { FrameCaption("FUJIFILM", "X-T5", "XF35mmF1.4 R", 35.0, 5.6, .004, 125, "2026:10:08 06:32:00") }
    val backdrop by androidx.compose.runtime.produceState<Bitmap?>(null, theme) {
        value = withContext(Dispatchers.IO) { runCatching { FrameBackdrop.load(context, theme, 4) }.getOrNull() }
    }
    Canvas(Modifier.aspectRatio(100f / PhotoFrame.height(image, theme)).shadow(4.dp)) {
        drawIntoCanvas { FrameRenderer.draw(it.nativeCanvas, size.width, image, caption, FrameStyle(theme, FrameInfo()), font, backdrop) }
    }
}

@Composable
private fun ThemeEditor(theme: FrameTheme, custom: List<FrameTheme>, cancel: () -> Unit, save: (String, Int, String?, FrameCrop) -> Unit) {
    val c = MaterialTheme.colorScheme
    var name by rememberSaveable { mutableStateOf(theme.name) }
    val initial = remember { FloatArray(3).also { android.graphics.Color.colorToHSV(theme.color, it) } }
    var hue by rememberSaveable { mutableFloatStateOf(initial[0]) }
    var saturation by rememberSaveable { mutableFloatStateOf(initial[1]) }
    var brightness by rememberSaveable { mutableFloatStateOf(initial[2]) }
    val color = android.graphics.Color.HSVToColor(floatArrayOf(hue, saturation, brightness))
    val preview = remember(color) { FrameTheme("", color) }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var useImage by rememberSaveable { mutableStateOf(theme.image != null) }
    var source by rememberSaveable { mutableStateOf<Uri?>(null) }
    var crop by rememberSaveable(stateSaver = listSaver<FrameCrop, Float>(
        save = { listOf(it.zoom, it.x, it.y) }, restore = { FrameCrop(it[0], it[1], it[2]) }
    )) { mutableStateOf(theme.crop) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableIntStateOf(0) }
    val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
        if (uri != null) {
            if (uri != source || error != 0) image = null
            source = uri
            crop = FrameCrop()
            error = 0
        }
    }
    LaunchedEffect(source, error == 0) {
        val uri = source
        if (error != 0 || image != null || (uri == null && theme.image == null)) return@LaunchedEffect
        try {
            image = withContext(Dispatchers.IO) {
                if (uri != null) FrameBackdrop.open(context, uri) else FrameBackdrop.load(context, theme)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = R.string.frame_image_error
        } catch (_: OutOfMemoryError) {
            error = R.string.frame_image_error
        }
    }
    val duplicate = custom.any { it.id != theme.id && it.name.equals(name.trim(), ignoreCase = true) } ||
        FrameThemes.defaults.any { name.trim().equals(it.label(context), true) }
    val canSave = !busy && name.isNotBlank() && !duplicate && (!useImage || image != null)
    BackHandler(enabled = !busy) { cancel() }
    Column(Modifier.fillMaxSize().background(c.background)) {
        ScreenBar(stringResource(if (theme.id.isEmpty()) R.string.frame_add else R.string.frame_edit), cancel)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 12.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KindChip(stringResource(R.string.frame_solid), !useImage) { useImage = false }
                KindChip(stringResource(R.string.frame_image), useImage) { useImage = true }
            }
            if (useImage) {
                val loaded = image
                if (loaded != null) {
                    Box(Modifier.padding(top = 12.dp)) { CropPreview(loaded, crop) { crop = it } }
                } else if (error == 0 && (source != null || theme.image != null)) {
                    Box(Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) { LightRing(Modifier.size(26.dp)) }
                }
                if (error != 0) Text(stringResource(error), color = c.error, style = type(12, 18), modifier = Modifier.padding(top = 10.dp))
                FujiButton(
                    stringResource(if (loaded == null) R.string.frame_background_pick else R.string.frame_background_change),
                    {
                        try {
                            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        } catch (_: ActivityNotFoundException) {
                            error = R.string.frame_no_picker
                        }
                    },
                    Modifier.fillMaxWidth().padding(top = 12.dp), ButtonKind.Outlined, enabled = !busy,
                )
            } else {
                Box(
                    Modifier.fillMaxWidth().padding(top = 12.dp).clip(RoundedCornerShape(8.dp))
                        .background(Color(color)).padding(18.dp),
                ) {
                    Column {
                        Text(name.ifBlank { stringResource(R.string.frame_title) }, color = Color(preview.ink),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = type(18, 24, medium = true))
                        Text("#" + color.toUInt().toString(16).takeLast(6).uppercase(), color = Color(preview.muted),
                            style = type(13, 20))
                    }
                }
                EditorSlider(stringResource(R.string.frame_hue), "${hue.toInt()}°", hue, 0f..360f) { hue = it }
                EditorSlider(stringResource(R.string.frame_saturation), "${(saturation * 100).toInt()}%", saturation, 0f..1f) { saturation = it }
                EditorSlider(stringResource(R.string.frame_brightness), "${(brightness * 100).toInt()}%", brightness, 0f..1f) { brightness = it }
            }
            Text(
                stringResource(R.string.frame_theme_name), Modifier.padding(start = 2.dp, top = 14.dp, bottom = 6.dp),
                color = c.onSurfaceVariant, style = type(11, 16, medium = true),
            )
            FujiField(name, { if (it.length <= 24) name = it }, stringResource(R.string.frame_theme_name), enabled = !busy,
                modifier = Modifier.fillMaxWidth())
            if (duplicate) {
                Text(stringResource(R.string.frame_duplicate), Modifier.padding(start = 2.dp, top = 6.dp),
                    color = c.error, style = type(11, 17))
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, top = 8.dp, end = 18.dp, bottom = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FujiButton(stringResource(R.string.cancel), { if (!busy) cancel() }, Modifier.weight(1f), ButtonKind.Outlined,
                enabled = !busy, height = 50.dp)
            FujiButton(stringResource(R.string.device_save), {
                val bitmap = image
                if (!useImage) save(name.trim(), color, null, FrameCrop())
                else if (bitmap != null) {
                    busy = true
                    val label = name.trim()
                    val selection = crop
                    scope.launch {
                        try {
                            val key = if (source == null) checkNotNull(theme.image)
                                else withContext(Dispatchers.IO) { FrameBackdrop.store(context, bitmap) }
                            save(label, 0xff171717.toInt(), key, selection)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            error = R.string.frame_image_error
                        } finally {
                            busy = false
                        }
                    }
                }
            }, Modifier.weight(1.25f), ButtonKind.Filled, enabled = canSave, height = 50.dp)
        }
    }
}

@Composable
private fun EditorSlider(label: String, valueText: String, value: Float, range: ClosedFloatingPointRange<Float>, update: (Float) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = c.onSurface, style = type(13, 18, medium = true))
            Text(valueText, color = c.onSurfaceVariant, style = type(11, 16))
        }
        FujiSlider(value, update, range, Modifier.fillMaxWidth().padding(top = 2.dp))
    }
}

@Composable
private fun CropPreview(image: Bitmap, crop: FrameCrop, update: (FrameCrop) -> Unit) {
    var portrait by rememberSaveable { mutableStateOf(false) }
    val current by rememberUpdatedState(crop)
    val ratio = if (portrait) 1.5f else 2f / 3f
    val height = PhotoFrame.INSET + (100f - 2 * PhotoFrame.INSET) * ratio + PhotoFrame.FOOTER
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        Box(Modifier.fillMaxWidth().heightIn(max = 228.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.aspectRatio(100f / height).pointerInput(image, portrait) {
                detectTransformGestures { center, pan, zoom, _ ->
                    update(current.transform(size.width.toFloat(), size.height.toFloat(), image,
                        center.x, center.y, pan.x, pan.y, zoom))
                }
            }) {
                drawIntoCanvas {
                    val theme = FrameTheme("", 0xff171717.toInt(), crop = crop)
                    FrameBackdrop.draw(it.nativeCanvas, size.width, size.height, size.height - PhotoFrame.FOOTER * size.width / 100f,
                        image, theme)
                }
                val inset = size.width * PhotoFrame.INSET / 100f
                val photoSize = Size(size.width - 2 * inset, size.height - inset - size.width * PhotoFrame.FOOTER / 100f)
                drawRect(Color.Black.copy(alpha = .38f), Offset(inset, inset), photoSize)
                drawRect(Color.White, Offset(inset, inset), photoSize,
                    style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 7f))))
            }
        }
        Text(stringResource(R.string.frame_crop_hint), Modifier.padding(start = 2.dp, top = 8.dp),
            color = c.onSurfaceVariant, style = type(11, 17))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.frame_zoom), color = c.onSurface, style = type(13, 18, medium = true))
            FujiSlider(crop.zoom, { update(crop.copy(zoom = it)) }, 1f..5f, Modifier.weight(1f).padding(horizontal = 8.dp))
            GlassTextButton({ update(FrameCrop()) }) { Text(stringResource(R.string.frame_reset)) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            KindChip(stringResource(R.string.frame_portrait), portrait) { portrait = true }
            KindChip(stringResource(R.string.frame_landscape), !portrait) { portrait = false }
        }
    }
}
