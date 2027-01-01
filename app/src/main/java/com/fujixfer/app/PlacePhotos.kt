package com.fujixfer.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.fujixfer.core.ObjectInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

/** The three resting heights of the day/place detail sheet: expanded, half, and the handle strip that shows the map. */
private enum class DetailSheetState { FULL, HALF, COLLAPSED }

/** Last wording of the detail download bar, kept while it slides away after the selection is cleared. */
private class DetailBarState { var count = 0; var info = "" }

/**
 * Heights the day/place detail sheet moves between. The sheet never jumps back to the footprint overview when
 * pulled down: like the overview sheet it folds down to its handle so the big map is shown, and only the back
 * button (or system back) returns to the overview.
 */
@Stable
private class DetailSheet(density: Density, initialMaxHeightPx: Int) {
    var visibleH by mutableFloatStateOf(if (initialMaxHeightPx > 0) initialMaxHeightPx * .22f else 0f)
        private set
    var state by mutableStateOf(DetailSheetState.HALF)
        private set
    var maxHeightPx = if (initialMaxHeightPx > 0) initialMaxHeightPx else 0
        private set
    var halfH = initialMaxHeightPx * .5f
        private set
    var fullH = initialMaxHeightPx * .75f
        private set
    val collapsedH = with(density) { 36.dp.toPx() }
    val fling = with(density) { 350.dp.toPx() }
    private var started = false
    private var job: Job? = null

    /** No snap animation in flight: a scroll fling only moves the sheet one resting height at a time. */
    val settled: Boolean get() = job?.isActive != true

    fun heightOf(s: DetailSheetState): Float = when (s) {
        DetailSheetState.FULL -> fullH
        DetailSheetState.HALF -> halfH
        DetailSheetState.COLLAPSED -> collapsedH
    }

    /** First layout grows the sheet from 22 % to half, as before; a later parent resize re-seats it without motion. */
    fun setHeight(maxHeightPx: Int, scope: CoroutineScope) {
        if (maxHeightPx <= 0) return
        val changed = this.maxHeightPx != maxHeightPx
        this.maxHeightPx = maxHeightPx
        halfH = maxHeightPx * .5f
        fullH = maxHeightPx * .75f
        if (!started) {
            started = true
            visibleH = maxHeightPx * .22f
            snapTo(DetailSheetState.HALF, scope)
        } else if (changed && job?.isActive != true) {
            snapTo(state, scope, animated = false)
        }
    }

    fun snapTo(target: DetailSheetState, scope: CoroutineScope, animated: Boolean = true) {
        state = target
        job?.cancel()
        val to = heightOf(target)
        val from = visibleH
        if (!animated || maxHeightPx <= 0 || abs(to - from) < 1f) {
            visibleH = to
            return
        }
        job = scope.launch {
            animate(from, to, animationSpec = tween(300, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))) { v, _ -> visibleH = v }
        }
    }

    fun stop() {
        job?.cancel()
    }

    fun dragTo(startH: Float, dy: Float) {
        visibleH = (startH - dy).coerceIn(collapsedH, maxOf(fullH, collapsedH))
    }

    /** After a drag: fling to the next resting height, otherwise the closest one. Never leaves the detail page. */
    fun release(velocityY: Float, scope: CoroutineScope) {
        val y = visibleH
        val states = listOf(DetailSheetState.COLLAPSED, DetailSheetState.HALF, DetailSheetState.FULL)
        val target = when {
            velocityY > fling -> states.lastOrNull { heightOf(it) < y - 1f } ?: DetailSheetState.COLLAPSED
            velocityY < -fling -> states.firstOrNull { heightOf(it) > y + 1f } ?: DetailSheetState.FULL
            else -> states.minByOrNull { abs(heightOf(it) - y) } ?: DetailSheetState.HALF
        }
        snapTo(target, scope)
    }

    fun tap(scope: CoroutineScope) {
        when (state) {
            DetailSheetState.FULL -> snapTo(DetailSheetState.HALF, scope)
            DetailSheetState.HALF -> snapTo(DetailSheetState.FULL, scope)
            DetailSheetState.COLLAPSED -> snapTo(DetailSheetState.HALF, scope)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PlacePhotos(
    modifier: Modifier,
    title: String,
    total: Int,
    photos: List<ObjectInfo>,
    version: () -> Int,
    maxHeightPx: Int,
    connected: Boolean,
    sizesKnown: Boolean,
    close: () -> Unit,
    open: (ObjectInfo) -> Unit,
    download: (List<ObjectInfo>) -> Boolean,
) {
    val c = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val ctx = LocalContext.current
    val sheet = remember { DetailSheet(density, maxHeightPx) }
    LaunchedEffect(maxHeightPx) { sheet.setHeight(maxHeightPx, scope) }

    // The photos picked for download, by name + date (the same identity the footprint history uses).
    var picked by remember { mutableStateOf(emptySet<String>()) }
    val chosen = remember(photos, picked) { photos.filter { MetaStore.key(it) in picked } }
    val pickedKeys = remember(chosen) { chosen.mapTo(HashSet()) { MetaStore.key(it) } }
    val selectionMode = chosen.isNotEmpty()
    // The bar keeps its last wording while it slides away after the selection is cleared.
    val bar = remember { DetailBarState() }
    if (selectionMode) {
        bar.count = chosen.size
        bar.info = when {
            !connected -> stringResource(R.string.sel_when_connected)
            !sizesKnown -> stringResource(R.string.sel_sizes_later)
            else -> (ctx as? android.app.Activity)
                ?.formatSize(chosen.sumOf { if (it.sizeOverflow()) 0L else it.size }).orEmpty()
        }
    }

    val grid = rememberLazyGridState()
    val scroll = object : NestedScrollConnection {
        override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
            // Pulling the grid up first opens the sheet fully, then the grid scrolls.
            if (available.y < 0 && sheet.visibleH < sheet.fullH - 1f) {
                if (sheet.state != DetailSheetState.FULL) sheet.snapTo(DetailSheetState.FULL, scope)
                return Offset(0f, available.y)
            }
            return Offset.Zero
        }

        override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
            // At the top the list keeps going down: fold the sheet step by step to the handle, showing the map.
            if (available.y > 0 && !grid.canScrollBackward && sheet.settled) {
                when (sheet.state) {
                    DetailSheetState.FULL -> sheet.snapTo(DetailSheetState.HALF, scope)
                    DetailSheetState.HALF -> sheet.snapTo(DetailSheetState.COLLAPSED, scope)
                    DetailSheetState.COLLAPSED -> Unit
                }
            }
            return Offset.Zero
        }
    }

    // The title row fits down to about 84 dp; it fades away over the last 48 dp above the folded handle.
    val collapse = ((sheet.visibleH - sheet.collapsedH) / with(density) { 48.dp.toPx() }).coerceIn(0f, 1f)
    val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)

    // One remembered handler so a height animation never restarts (and drops) a drag in progress.
    val dragBlock: suspend PointerInputScope.() -> Unit = remember {
        {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                if (down.isConsumed) return@awaitEachGesture // the back button
                sheet.stop()
                val y0 = down.position.y
                val startH = sheet.visibleH
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var dragging = false
                while (true) {
                    val ev = awaitPointerEvent()
                    val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                    tracker.addPosition(ch.uptimeMillis, ch.position)
                    val dy = ch.position.y - y0
                    if (!dragging && abs(dy) > viewConfiguration.touchSlop) dragging = true
                    if (dragging) {
                        ch.consume()
                        sheet.dragTo(startH, dy)
                    }
                    if (!ch.pressed) {
                        if (!dragging) sheet.tap(scope) else sheet.release(tracker.calculateVelocity().y, scope)
                        break
                    }
                }
            }
        }
    }

    Column(
        modifier.height(with(density) { sheet.visibleH.coerceAtLeast(0f).toDp() }).clip(shape).background(c.surfaceContainer),
    ) {
        // Handle and title: drag (or tap) here; the grid keeps its own scrolling. The touch area keeps the full
        // 36 dp handle strip even when the title row is folded away.
        Column(
            Modifier.fillMaxWidth().heightIn(min = 36.dp).pointerInput(Unit, block = dragBlock).padding(vertical = 12.dp),
        ) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(32.dp, 4.dp).background(c.outline, RoundedCornerShape(2.dp)))
            if (collapse > .01f) {
                Row(
                    Modifier.fillMaxWidth().padding(top = 12.dp, start = 6.dp, end = 18.dp).graphicsLayer { alpha = collapse },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlassIconButton(onClick = close) {
                        Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back),
                            Modifier.size(22.dp), tint = c.onSurface)
                    }
                    Text(title, Modifier.weight(1f).padding(start = 2.dp), color = c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = type(20, 28, medium = true))
                    Text(pluralStringResource(R.plurals.n_photos, total, total), color = c.onSurfaceVariant, style = type(13, 19))
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            val groups = remember(photos) { photos.groupBy { it.captureDate.take(8) } }
            LazyVerticalGrid(GridCells.Fixed(3), state = grid, modifier = Modifier.fillMaxSize().nestedScroll(scroll),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(bottom = if (selectionMode) 84.dp else 16.dp)) {
                groups.forEach { (day, group) ->
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(if (day.length == 8) "${day.take(4)}.${day.substring(4, 6)}.${day.takeLast(2)}"
                            else stringResource(R.string.map_unknown_date), Modifier.padding(horizontal = 18.dp, vertical = 7.dp),
                            style = type(16, 22), color = c.onSurfaceVariant)
                    }
                    items(group, key = { it.handle }) { photo ->
                        PhotoCell(
                            photo, version, selectionMode, MetaStore.key(photo) in pickedKeys,
                            onOpen = { open(photo) },
                            onToggle = {
                                val k = MetaStore.key(photo)
                                picked = if (k in picked) picked - k else picked + k
                            },
                            onLongPress = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                val k = MetaStore.key(photo)
                                if (k !in picked) picked = picked + k
                            },
                        )
                    }
                }
                if (photos.size < total) item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(R.string.map_unavailable, total - photos.size), Modifier.padding(18.dp),
                        color = c.onSurfaceVariant, style = type(13, 19))
                }
            }
            // Floating download tab, styled like the gallery's selection bar (download straight away when the camera
            // is connected; queue for the next connection when it is not).
            DetailDownloadOverlay(
                Modifier.align(Alignment.BottomCenter),
                visible = selectionMode,
                count = bar.count,
                info = bar.info,
                connected = connected,
                onClear = { picked = emptySet() },
                onDownload = { if (download(chosen)) picked = emptySet() },
            )
        }
    }
}

@Composable
private fun DetailDownloadOverlay(
    modifier: Modifier, visible: Boolean, count: Int, info: String, connected: Boolean,
    onClear: () -> Unit, onDownload: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(tween(150)) + slideInVertically(tween(230, easing = OpticalEnter)) { it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(170, easing = OpticalExit)) { it / 2 },
    ) {
        DetailDownloadBar(count, info, connected, onClear, onDownload)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PhotoCell(
    photo: ObjectInfo, version: () -> Int, selectionMode: Boolean, picked: Boolean,
    onOpen: () -> Unit, onToggle: () -> Unit, onLongPress: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    DisposableEffect(photo) {
        if (photo.usbSlot > 0) Thumbs.retainUsb(photo)
        Thumbs.request(photo)
        onDispose { Thumbs.cancel(photo) }
    }
    val bitmap = remember(photo, version()) { Thumbs.get(photo) }
    val overlay by animateFloatAsState(if (picked) 1f else 0f,
        tween(130, easing = LinearOutSlowInEasing), label = "selection overlay")
    val cd = when {
        picked -> stringResource(R.string.cd_selected_tap)
        selectionMode -> stringResource(R.string.cd_select_download)
        else -> photo.filename
    }
    Box(
        Modifier.aspectRatio(1f).background(c.surfaceContainerHighest)
            .combinedClickable(
                onClick = { if (selectionMode) onToggle() else onOpen() },
                onLongClick = onLongPress,
            ).semantics { contentDescription = cd },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                drawContent()
                val amount = overlay
                if (amount > 0f) {
                    drawRect(Color.Black, alpha = .10f * amount)
                    val sw = 2.dp.toPx()
                    drawRect(c.onSurface, topLeft = Offset(sw / 2f, sw / 2f), size = Size(size.width - sw, size.height - sw),
                        style = Stroke(sw), alpha = amount)
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            if (bitmap != null) Image(remember(bitmap) { bitmap.thumbnailPainter() }, null,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else if (!TransferState.connected || Thumbs.isMissing(photo))
                Text(photo.filename, color = c.onSurfaceVariant, style = type(11, 15))
            else PhotoProgress(Modifier.size(16.dp))
        }
        if (picked || selectionMode) {
            val markShape = RoundedCornerShape(2.dp)
            Box(
                Modifier.align(Alignment.TopStart).padding(7.dp).size(20.dp).clip(markShape)
                    .background(if (picked) c.onSurface else Color(0x26000000))
                    .then(if (picked) Modifier else Modifier.border(1.5.dp, Color.White, markShape)),
                contentAlignment = Alignment.Center,
            ) {
                if (picked) Icon(painterResource(R.drawable.ic_check), null, Modifier.size(14.dp), tint = c.surface)
            }
        }
    }
}

/** The floating download bar of the detail page: clear, how many and how big, and the download (or queue) action. */
@Composable
private fun DetailDownloadBar(
    count: Int, info: String, connected: Boolean, onClear: () -> Unit, onDownload: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().background(c.surfaceContainer)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
        Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 12.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(onClick = onClear) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.clear_selection),
                    Modifier.size(20.dp), tint = c.onSurface)
            }
            Column(Modifier.weight(1f).padding(start = 2.dp, end = 8.dp)) {
                Text(pluralStringResource(R.plurals.sel_n, count, count), color = c.onSurface,
                    style = type(14, 20, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(info, color = c.onSurfaceVariant, style = type(11, 17), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            FujiButton(
                stringResource(if (connected) R.string.download_title else R.string.download_queue_add), onDownload,
                modifier = Modifier.padding(start = 4.dp), kind = ButtonKind.Filled,
                height = 42.dp, shape = RoundedCornerShape(6.dp), compact = true,
                icon = if (connected) R.drawable.ic_download else R.drawable.ic_clock,
            )
        }
    }
}
