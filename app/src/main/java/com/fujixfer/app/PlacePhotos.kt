package com.fujixfer.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.res.painterResource
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fujixfer.core.ObjectInfo

@Composable
internal fun PlacePhotos(modifier: Modifier, title: String, total: Int, photos: List<ObjectInfo>,
                         version: () -> Int, close: () -> Unit, open: (ObjectInfo) -> Unit) {
    val c = MaterialTheme.colorScheme
    var target by remember { mutableFloatStateOf(.22f) }
    LaunchedEffect(Unit) { target = .5f }
    val fraction by animateFloatAsState(target, tween(260, easing = OpticalEnter), label = "place details")
    val density = androidx.compose.ui.platform.LocalDensity.current
    val distance = with(density) { 12.dp.toPx() }
    val fling = with(density) { 350.dp.toPx() }
    val grid = rememberLazyGridState()
    val scroll = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0 && target < .75f) target = .75f
                return if (available.y < 0 && fraction < .749f) Offset(0f, available.y) else Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0 && !grid.canScrollBackward && target > .5f) target = .5f
                return Offset.Zero
            }
        }
    }
    var drag by remember { mutableFloatStateOf(0f) }
    Column(modifier.fillMaxWidth().fillMaxHeight(fraction)
        .background(c.surfaceContainer, RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))) {
        Column(Modifier.fillMaxWidth().draggable(rememberDraggableState { drag += it }, Orientation.Vertical,
            onDragStarted = { drag = 0f }, onDragStopped = { velocity ->
                when {
                    drag < -distance || velocity < -fling -> target = .75f
                    drag > distance || velocity > fling -> if (target > .5f) target = .5f else close()
                }
            }).padding(vertical = 12.dp)) {
            Box(Modifier.align(Alignment.CenterHorizontally).size(32.dp, 4.dp).background(c.outline, RoundedCornerShape(2.dp)))
            Row(Modifier.fillMaxWidth().padding(top = 12.dp, start = 6.dp, end = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(onClick = close) {
                    Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back),
                        Modifier.size(22.dp), tint = c.onSurface)
                }
                Text(title, Modifier.weight(1f).padding(start = 2.dp), color = c.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = type(20, 28, medium = true))
                Text(pluralStringResource(R.plurals.n_photos, total, total), color = c.onSurfaceVariant, style = type(13, 19))
            }
        }
        val groups = remember(photos) { photos.groupBy { it.captureDate.take(8) } }
        LazyVerticalGrid(GridCells.Fixed(3), state = grid, modifier = Modifier.weight(1f).nestedScroll(scroll),
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            contentPadding = PaddingValues(bottom = 16.dp)) {
            groups.forEach { (day, group) ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Text(if (day.length == 8) "${day.take(4)}.${day.substring(4,6)}.${day.takeLast(2)}"
                        else stringResource(R.string.map_unknown_date), Modifier.padding(horizontal = 18.dp, vertical = 7.dp),
                        style = type(16, 22), color = c.onSurfaceVariant)
                }
                items(group, key = { it.handle }) { photo ->
                    DisposableEffect(photo) {
                        if (photo.usbSlot > 0) Thumbs.retainUsb(photo)
                        Thumbs.request(photo)
                        onDispose { Thumbs.cancel(photo) }
                    }
                    val bitmap = remember(photo, version()) { Thumbs.get(photo) }
                    Box(Modifier.aspectRatio(1f).background(c.surfaceContainerHighest).clickable { open(photo) },
                        contentAlignment = Alignment.Center) {
                        if (bitmap != null) Image(remember(bitmap) { bitmap.thumbnailPainter() }, photo.filename,
                            Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else if (!TransferState.connected || Thumbs.isMissing(photo))
                            Text(photo.filename, color = c.onSurfaceVariant, style = type(11, 15))
                        else PhotoProgress(Modifier.size(16.dp))
                    }
                }
            }
            if (photos.size < total) item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.map_unavailable, total - photos.size), Modifier.padding(18.dp),
                    color = c.onSurfaceVariant, style = type(13, 19))
            }
        }
    }
}
