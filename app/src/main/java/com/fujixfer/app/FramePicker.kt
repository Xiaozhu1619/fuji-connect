package com.fujixfer.app

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.navigationBarsPadding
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
            Box(Modifier.fillMaxSize().padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                if (failed) Text(stringResource(R.string.frame_image_error))
                else if (theme.image != null && backdrop == null) LightRing(Modifier.size(28.dp))
                else Canvas(Modifier.aspectRatio(100f / PhotoFrame.height(image, theme)).shadow(6.dp)) {
                    drawIntoCanvas {
                        FrameRenderer.draw(it.nativeCanvas, size.width, image, caption, FrameStyle(theme, info), font, backdrop)
                    }
                }
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val count = themes.size.coerceAtLeast(1)
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
                val visible = minOf(9, count)
                val first = (pager.currentPage - visible / 2).coerceIn(0, count - visible)
                repeat(visible) { i ->
                    val on = first + i == pager.currentPage
                    Box(Modifier.size(width = if (on) 20.dp else 16.dp, height = 2.dp)
                        .background(if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant))
                }
            }
            Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(current.label(context), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = type(15, 22, medium = true), color = MaterialTheme.colorScheme.onSurface)
                Text("${pager.currentPage + 1} / ${themes.size}", Modifier.padding(start = 8.dp),
                    style = type(12, 18), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(stringResource(if (photo == null) R.string.frame_sample else R.string.frame_swipe), Modifier.padding(top = 2.dp),
                style = type(11, 16), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun FrameStyleDialog(style: FrameStyle, close: () -> Unit, select: (FrameStyle) -> Unit) {
    val context = LocalContext.current
    val themes = remember { FrameThemes.visible(context.getSharedPreferences("fuji", Context.MODE_PRIVATE)) }
    val pager = rememberPagerState(initialPage = themes.indexOf(style.theme).coerceAtLeast(0)) { themes.size }
    var info by remember { mutableStateOf(style.info) }
    FujiBottomSheet(onDismiss = close) { dismiss ->
        val c = MaterialTheme.colorScheme
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                .background(c.surfaceContainer)
                .navigationBarsPadding().padding(start = 18.dp, end = 18.dp, bottom = 16.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(46.dp).padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.frame_style), Modifier.weight(1f), color = c.onSurface, style = type(18, 26, medium = true))
                GlassIconButton(onClick = { dismiss(null) }) { Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close), Modifier.size(19.dp), tint = c.onSurface) }
            }
            FramePicker(themes, pager, Modifier.fillMaxWidth().height(300.dp), info)
            FrameInfoControls(info, themes[pager.settledPage]) { info = it }
            if (!themes[pager.settledPage].plain && info.detail == FrameDetail.LOCATION) {
                Text(stringResource(R.string.frame_gps_hint), color = c.onSurfaceVariant, style = type(11, 17), modifier = Modifier.padding(top = 4.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FujiButton(stringResource(R.string.cancel), { dismiss(null) }, Modifier.weight(1f), ButtonKind.Outlined, height = 48.dp)
                FujiButton(stringResource(R.string.device_save), {
                    if (pager.isScrollInProgress) return@FujiButton
                    val picked = FrameStyle(themes[pager.settledPage], info)
                    dismiss {
                        select(picked)
                    }
                }, Modifier.weight(1.3f), ButtonKind.Filled, height = 48.dp)
            }
        }
    }
}

@Composable
internal fun FrameInfoControls(info: FrameInfo, theme: FrameTheme, enabled: Boolean = true, update: (FrameInfo) -> Unit) {
    if (theme.plain) {
        Box(Modifier.fillMaxWidth().height(48.dp), contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.frame_border_only), style = type(12, 17),
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val canEdit = enabled && info.detail != FrameDetail.NONE
    var editing by rememberSaveable { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(
            Modifier.weight(1f).height(40.dp).clip(shape).border(1.dp, c.outlineVariant, shape)
                .clickable(enabled = canEdit, role = Role.Button) { editing = true }.padding(horizontal = 10.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(if (info.detail == FrameDetail.NONE) stringResource(R.string.frame_border_only) else info.text.ifBlank { stringResource(R.string.frame_lens) }, color = if (canEdit) c.onSurface else c.onSurfaceVariant,
                style = type(12, 17, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.weight(1f)) {
            Row(
                Modifier.fillMaxWidth().height(40.dp).clip(shape).border(1.dp, c.outlineVariant, shape)
                    .clickable(enabled = enabled, role = Role.Button) { expanded = true }.padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(info.detail.label), color = if (enabled) c.onSurface else c.onSurfaceVariant,
                    style = type(12, 17, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                Icon(painterResource(R.drawable.ic_chevron_down), null, Modifier.size(15.dp), tint = c.onSurfaceVariant)
            }
            DropdownMenu(expanded, { expanded = false }, shape = shape, containerColor = c.surfaceContainer) {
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
        FujiDialog(
            onDismiss = { editing = false },
            title = stringResource(R.string.frame_lens),
            dismissText = stringResource(R.string.cancel),
            confirmText = stringResource(R.string.device_save),
            onConfirm = { update(info.copy(text = value.trim())); editing = false },
        ) {
            FujiField(
                value = value,
                onValueChange = { if (it.length <= 42) value = it.replace('\n', ' ').replace('\r', ' ') },
                hint = stringResource(R.string.frame_lens),
                enabled = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Text),
            )
            Text(stringResource(R.string.frame_lens_hint), color = c.onSurfaceVariant, style = type(11, 17))
        }
    }
}
