package com.fujixfer.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FramePicker(
    themes: List<FrameTheme>, pager: PagerState, modifier: Modifier, info: FrameInfo, photo: FramePhoto? = null,
    enabled: Boolean = true,
) {
    val resources = LocalResources.current
    val font = remember(resources) { appTypeface(resources) }
    val image = photo?.preview ?: remember { BitmapFactory.decodeResource(resources, R.drawable.frame_sample) }
    val caption = photo?.caption ?: remember {
        FrameCaption("FUJIFILM", "X-T5", "XF35mmF1.4 R", 35.0, 5.6, 1.0 / 250, 125, "2026:10:08 06:32:00", doubleArrayOf(31.2304, 121.4737))
    }
    val context = LocalContext.current
    val current = themes[pager.currentPage]
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(state = pager, modifier = Modifier.fillMaxWidth().weight(1f),
            pageSpacing = 14.dp, contentPadding = PaddingValues(horizontal = 28.dp),
            userScrollEnabled = enabled) { index ->
            val theme = themes[index]
            var failed by remember(theme) { mutableStateOf(false) }
            val backdrop by produceState<Bitmap?>(null, theme) {
                value = null
                if (theme.image == null) return@produceState
                try {
                    value = withContext(Dispatchers.IO) { FrameBackdrop.load(context, theme) }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    failed = true
                } catch (_: OutOfMemoryError) {
                    failed = true
                }
            }
            Box(Modifier.fillMaxSize().padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                if (failed) Text(stringResource(R.string.frame_image_error))
                else if (theme.image != null && backdrop == null) CircularProgressIndicator()
                else Canvas(Modifier.aspectRatio(100f / PhotoFrame.height(image)).shadow(6.dp)) {
                    drawIntoCanvas {
                        FrameRenderer.draw(it.nativeCanvas, size.width, image, caption, FrameStyle(theme, info), font, backdrop)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).heightIn(min = 40.dp),
            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            Text(current.label(context),
                modifier = Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = type(16, 22, medium = true), color = MaterialTheme.colorScheme.onSurface)
            Text("${pager.currentPage + 1} / ${themes.size}", Modifier.padding(start = 10.dp),
                style = type(13, 19, medium = true), color = MaterialTheme.colorScheme.onSurface)
        }
        Text(stringResource(if (photo == null) R.string.frame_sample else R.string.frame_swipe),
            style = type(12, 17), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun FrameStyleDialog(style: FrameStyle, close: () -> Unit, select: (FrameStyle) -> Unit) {
    val context = LocalContext.current
    val themes = remember { FrameThemes.all(context.getSharedPreferences("fuji", Context.MODE_PRIVATE)) }
    val pager = rememberPagerState(initialPage = themes.indexOf(style.theme).coerceAtLeast(0)) { themes.size }
    var info by remember { mutableStateOf(style.info) }
    AlertDialog(onDismissRequest = close,
        title = { Text(stringResource(R.string.frame_style)) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 416.dp)) {
                FramePicker(themes, pager, Modifier.fillMaxWidth().weight(1f), info)
                FrameInfoControls(info) { info = it }
                if (info.detail == FrameDetail.LOCATION) Text(stringResource(R.string.frame_gps_hint), style = type(12, 17))
            }
        },
        confirmButton = {
            TextButton(enabled = !pager.isScrollInProgress, onClick = { select(FrameStyle(themes[pager.currentPage], info)) }) {
                Text(stringResource(R.string.device_save))
            }
        },
        dismissButton = { GlassTextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}

@Composable
internal fun FrameInfoControls(info: FrameInfo, enabled: Boolean = true, update: (FrameInfo) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton({ editing = true }, enabled = enabled, modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(horizontal = 8.dp)) {
            Text(info.text.ifBlank { stringResource(R.string.frame_lens) }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.weight(1f)) {
            OutlinedButton({ expanded = true }, enabled = enabled, modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 8.dp)) {
                Text(stringResource(info.detail.label), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false))
                Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(18.dp))
            }
            DropdownMenu(expanded, { expanded = false }) {
                FrameDetail.entries.forEach { item ->
                    DropdownMenuItem(text = { Text(stringResource(item.label)) }, onClick = {
                        expanded = false
                        update(info.copy(detail = item))
                    })
                }
            }
        }
    }
    if (editing) {
        var value by rememberSaveable { mutableStateOf(info.text) }
        AlertDialog(onDismissRequest = { editing = false }, title = { Text(stringResource(R.string.frame_lens)) },
            text = {
                OutlinedTextField(value, { if (it.length <= 42) value = it.replace('\n', ' ').replace('\r', ' ') },
                    singleLine = true, supportingText = { Text(stringResource(R.string.frame_lens_hint)) })
            },
            dismissButton = { TextButton({ editing = false }) { Text(stringResource(R.string.cancel)) } },
            confirmButton = {
                TextButton({ update(info.copy(text = value.trim())); editing = false }) {
                    Text(stringResource(R.string.device_save))
                }
            })
    }
}
