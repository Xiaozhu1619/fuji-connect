package com.fujixfer.app

import android.content.ActivityNotFoundException
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun FrameThemeManager(prefs: SharedPreferences, close: () -> Unit) {
    var themes by remember { mutableStateOf(FrameThemes.all(prefs)) }
    val context = LocalContext.current
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<FrameTheme?>(null) }
    val custom = themes.filter { it.id.startsWith("user:") }
    val active = if (editing == "") FrameTheme("", 0xfff2e8d8.toInt()) else custom.find { it.id == editing }
    val removed = deleting
    when {
        active != null -> ThemeEditor(active, custom, cancel = { editing = null }) { name, color, key, crop ->
            FrameThemes.save(prefs, active.takeIf { it.id.isNotEmpty() }, name, color, key, crop)
            if (active.image != key) AutoFrame.retireBackground(context, active.image)
            themes = FrameThemes.all(prefs)
            editing = null
        }
        removed != null -> AlertDialog(onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.frame_delete_title, removed.name)) },
            text = { Text(stringResource(R.string.frame_delete_note)) },
            dismissButton = { GlassTextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                GlassTextButton({
                    FrameThemes.remove(prefs, removed)
                    AutoFrame.retireBackground(context, removed.image)
                    themes = FrameThemes.all(prefs)
                    deleting = null
                }) { Text(stringResource(R.string.frame_delete)) }
            })
        else -> AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.frame_manage)) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(stringResource(R.string.frame_manage_hint), style = type(14, 20))
                    Spacer(Modifier.height(12.dp))
                    custom.forEach { theme ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).clickable { editing = theme.id }.padding(vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                if (theme.image != null) Icon(painterResource(R.drawable.ic_photos),
                                    stringResource(R.string.frame_image), Modifier.size(28.dp))
                                else Box(Modifier.size(28.dp).background(Color(theme.color), CircleShape)
                                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape))
                                Text(theme.name, Modifier.padding(start = 12.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            IconButton(onClick = { deleting = theme }) {
                                Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.frame_delete))
                            }
                        }
                    }
                }
            },
            dismissButton = { GlassTextButton(close) { Text(stringResource(R.string.back)) } },
            confirmButton = {
                GlassTextButton({ editing = "" }) {
                    Text(stringResource(R.string.frame_add))
                }
            })
    }
}

@Composable
private fun ThemeEditor(theme: FrameTheme, custom: List<FrameTheme>, cancel: () -> Unit, save: (String, Int, String?, FrameCrop) -> Unit) {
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
    AlertDialog(onDismissRequest = { if (!busy) cancel() },
        title = { Text(stringResource(if (theme.id.isEmpty()) R.string.frame_add else R.string.frame_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!useImage, { useImage = false }, { Text(stringResource(R.string.frame_solid)) })
                    FilterChip(useImage, { useImage = true }, { Text(stringResource(R.string.frame_image)) })
                }
                if (useImage) {
                    val loaded = image
                    if (loaded != null) CropPreview(loaded, crop) { crop = it }
                    else if (error == 0 && (source != null || theme.image != null)) LinearProgressIndicator()
                    if (error != 0) Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                    OutlinedButton({
                        try {
                            picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
                        } catch (_: ActivityNotFoundException) {
                            error = R.string.frame_no_picker
                        }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(if (loaded == null) R.string.frame_background_pick else R.string.frame_background_change))
                    }
                } else Box(Modifier.fillMaxWidth().background(Color(color), RoundedCornerShape(14.dp)).padding(18.dp)) {
                    Column {
                        Text(name.ifBlank { stringResource(R.string.frame_title) }, color = Color(preview.ink),
                            maxLines = 1, overflow = TextOverflow.Ellipsis, style = type(18, 24, medium = true))
                        Text("#" + color.toUInt().toString(16).takeLast(6).uppercase(), color = Color(preview.muted),
                            style = type(13, 20))
                    }
                }
                OutlinedTextField(name, { if (it.length <= 24) name = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    label = { Text(stringResource(R.string.frame_theme_name)) }, isError = duplicate)
                if (duplicate) Text(stringResource(R.string.frame_duplicate), color = MaterialTheme.colorScheme.error)
                if (!useImage) {
                    Text(stringResource(R.string.frame_hue))
                    Slider(hue, { hue = it }, valueRange = 0f..360f)
                    Text(stringResource(R.string.frame_saturation))
                    Slider(saturation, { saturation = it })
                    Text(stringResource(R.string.frame_brightness))
                    Slider(brightness, { brightness = it })
                }
            }
        },
        dismissButton = { TextButton(cancel, enabled = !busy) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            TextButton({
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
            }, enabled = !busy && name.isNotBlank() && !duplicate && (!useImage || image != null)) {
                Text(stringResource(R.string.device_save))
            }
        })
}

@Composable
private fun CropPreview(image: Bitmap, crop: FrameCrop, update: (FrameCrop) -> Unit) {
    var portrait by rememberSaveable { mutableStateOf(false) }
    val current by rememberUpdatedState(crop)
    val ratio = if (portrait) 1.5f else 2f / 3f
    val height = PhotoFrame.INSET + (100f - 2 * PhotoFrame.INSET) * ratio + PhotoFrame.FOOTER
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
    Text(stringResource(R.string.frame_crop_hint), style = type(12, 17))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.frame_zoom), style = type(13, 18))
        Slider(crop.zoom, { update(crop.copy(zoom = it)) }, Modifier.weight(1f), valueRange = 1f..5f)
        TextButton({ update(FrameCrop()) }) { Text(stringResource(R.string.frame_reset)) }
    }
    TextButton({ portrait = !portrait }) {
        Text(stringResource(if (portrait) R.string.frame_landscape else R.string.frame_portrait))
    }
}
