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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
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
            themes,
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
    themes: List<FrameTheme>, close: () -> Unit, onAdd: () -> Unit,
    onEdit: (FrameTheme) -> Unit, onDelete: (FrameTheme) -> Unit,
) {
    val custom = themes.filter { it.id.startsWith("user:") }
    val c = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize().background(c.background)) {
        Column(Modifier.fillMaxSize()) {
            ScreenBar(stringResource(R.string.frame_manage), close)
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)) {
                Text(stringResource(R.string.frame_manage), color = c.onSurfaceVariant, style = type(11, 16, medium = true))
                Text(stringResource(R.string.frame_manage_hint), Modifier.padding(top = 5.dp, bottom = 10.dp),
                    color = c.onSurfaceVariant, style = type(12, 19))
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                custom.forEach { theme ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).clickable { onEdit(theme) }, verticalAlignment = Alignment.CenterVertically) {
                            if (theme.image != null) {
                                Box(Modifier.size(width = 44.dp, height = 54.dp).clip(RoundedCornerShape(2.dp)).background(c.surfaceContainerHigh),
                                    contentAlignment = Alignment.Center) {
                                    Icon(painterResource(R.drawable.ic_photos), stringResource(R.string.frame_image), Modifier.size(20.dp), tint = c.onSurfaceVariant)
                                }
                            } else {
                                Box(Modifier.size(width = 44.dp, height = 54.dp).clip(RoundedCornerShape(2.dp))
                                    .background(Color(theme.color)).border(1.dp, c.outlineVariant, RoundedCornerShape(2.dp)))
                            }
                            Column(Modifier.padding(start = 12.dp)) {
                                Text(theme.name, color = c.onSurface, style = type(14, 20, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    if (theme.image != null) stringResource(R.string.frame_image)
                                    else "纯色 · #" + theme.color.toUInt().toString(16).takeLast(6).uppercase(),
                                    color = c.onSurfaceVariant, style = type(11, 16),
                                )
                            }
                        }
                        GlassIconButton(onClick = { onDelete(theme) }) {
                            Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.frame_delete), Modifier.size(18.dp), tint = c.onSurfaceVariant)
                        }
                        Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(15.dp), tint = c.outlineVariant)
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))
                }
            }
            Box(Modifier.fillMaxWidth().padding(start = 18.dp, top = 8.dp, end = 18.dp, bottom = 16.dp)) {
                FujiButton(stringResource(R.string.frame_add), onAdd, Modifier.fillMaxWidth(),
                    kind = ButtonKind.Filled, height = 50.dp, icon = R.drawable.ic_plus)
            }
        }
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
