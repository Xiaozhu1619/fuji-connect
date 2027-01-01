package com.fujixfer.app

import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import org.maplibre.android.maps.MapLibreMapOptions
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.location.Geocoder
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.graphics.toArgb
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.fujixfer.core.ObjectInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/** A timeline of cached shooting days and their map markers, independent of the active camera. */
internal class MapScreen(
    private val activity: ComponentActivity,
    private val thumbVersion: () -> Int,
    private val onPhoto: (ObjectInfo, List<ObjectInfo>) -> Unit,
    private val onDownload: (List<ObjectInfo>) -> Boolean,
) {
    private var photos by mutableStateOf<List<ObjectInfo>>(emptyList())
    private var albumKeys: Set<String> = emptySet()
    private var history by mutableStateOf(Footprints(emptyMap(), albumKeys))
    private var areaNames by mutableStateOf<Map<Long, String>>(emptyMap())
    private var resolving by mutableStateOf(false)
    private var connected by mutableStateOf(TransferState.connected)
    private var sizesKnown by mutableStateOf(TransferState.sizesKnown)
    /** Height of the page (the map plus the sheets over it), for the detail sheet's resting heights. */
    private var contentH by mutableIntStateOf(0)
    /** The latest day/place detail shown; kept while its sheet slides away on the way back to the overview. */
    private class Detail(val keys: Set<String>, val title: String, val photos: List<ObjectInfo>)
    private var detail: Detail? = null

    /** At maximum zoom a marker represents one location or a tight group of photos. */
    private class Zone(
        val keys: List<String>, val lat: Double, val lon: Double,
        val splittable: Boolean, val isNew: Boolean,
    ) {
        val id: String = keys.first() + "#" + keys.size
        val cell: String = String.format(Locale.ROOT, "%.3f,%.3f", lat, lon)
    }

    /** The selection sheet: open (everything), compact (summary + button) or hidden (just its handle). */
    private enum class SheetState { OPEN, COMPACT, HIDDEN }

    private var mapLifecycle: LifecycleEventObserver? = null
    private var map: MapLibreMap? = null
    private var styleReady by mutableStateOf(false)

    // what the screen shows
    private var zones by mutableStateOf<List<Zone>>(emptyList())
    /** Screen position (px, in the map) of each zone, by id: follows the map's camera. */
    private var zonePos by mutableStateOf<Map<String, Offset>>(emptyMap())
    private var selected by mutableStateOf<Set<String>>(emptySet())
    /** Title for a selection opened from an area/date card (keeps both labels even when no map zone matches). */
    private var selectedTitle by mutableStateOf<String?>(null)
    private var placeNames by mutableStateOf<Map<String, String>>(emptyMap())
    // the sheet: its height never changes, the three states are only positions
    private var sheetState = SheetState.OPEN
    private var sheetOffset by mutableFloatStateOf(0f)
    private var sheetH by mutableIntStateOf(0)
    private var bodyH by mutableIntStateOf(0)
    private var headerH = 0
    private var sheetDragging = false
    private var sheetJob: Job? = null
    private var sheetScope: CoroutineScope? = null
    private var mapW = 0
    private var mapH = 0

    private var shownVersion by mutableIntStateOf(-1)
    private var framed = false
    var closed = false
        private set

    private val geo = Executors.newSingleThreadExecutor()
    private val requested = HashSet<String>()
    private val density = activity.resources.displayMetrics.density

    fun setAlbum(album: List<ObjectInfo>) {
        photos = album.sortedByDescending { it.captureDate }
        albumKeys = album.mapTo(HashSet()) { MetaStore.key(it) }
        shownVersion = -1
        update()
    }

    @Composable
    fun Page() {
        DisposableEffect(this) {
            update()
            onDispose {
                closed = true
                geo.shutdownNow()
            }
        }
        Content()
    }

    // Keep cached district names usable when the phone is on the camera's Wi-Fi.
    @Suppress("DEPRECATION")
    private suspend fun resolveRegions(online: Boolean) {
        val prefs = activity.getSharedPreferences("footprint-regions", android.content.Context.MODE_PRIVATE)
        val locale = activity.resources.configuration.locales[0]
        val prefix = locale.toLanguageTag() + ":"
        val saved = withContext(Dispatchers.IO) { prefs.all }
        val attempted = hashSetOf<Long>()
        val coder = if (online && Geocoder.isPresent()) Geocoder(activity, locale) else null
        try {
            snapshotFlow { history }.collect { snapshot ->
                val cached = snapshot.cells.keys.mapNotNull { id ->
                    if (id in areaNames) return@mapNotNull null
                    (saved[prefix + id] as? String)?.let { id to it }
                }.toMap()
                if (cached.isNotEmpty()) addRegions(cached)
                if (coder == null) return@collect
                for ((id, point) in snapshot.cells) {
                    if (id in areaNames || !attempted.add(id)) continue
                    resolving = true
                    val name = withContext(Dispatchers.IO) {
                        try {
                            coder.getFromLocation(point.lat, point.lon, 1)?.firstOrNull()?.let {
                                Footprints.district(it.locality, it.subAdminArea, it.subLocality, it.adminArea)
                            }
                        } catch (_: Exception) { null }
                    }
                    if (!name.isNullOrBlank()) {
                        prefs.edit().putString(prefix + id, name).apply()
                        addRegions(mapOf(id to name))
                    }
                    delay(160)
                }
                resolving = false
            }
        } finally {
            resolving = false
        }
    }

    private fun addRegions(names: Map<Long, String>) {
        areaNames = areaNames + names
    }

    /** New positions from the background scan: zones and counts follow. */
    fun update() {
        if (closed) return
        connected = TransferState.connected
        sizesKnown = TransferState.sizesKnown
        if (TransferState.metaVersion == shownVersion) return
        shownVersion = TransferState.metaVersion
        history = Footprints(TransferState.meta, albumKeys)
        if (selected.isNotEmpty()) selected = selected.intersect(history.points.map { it.first }.toSet())
        if (!framed) frameAll()
        rebuildZones()
    }

    /** A day/place detail sheet (the footprint secondary page) is open. */
    fun hasDetail(): Boolean = selected.isNotEmpty()

    /** Back from the day/place detail sheet to the footprint overview; false when already at the overview. */
    fun backToOverview(): Boolean {
        if (selected.isEmpty()) return false
        overview()
        return true
    }

    private fun overview() {
        val fromDetails = selected.isNotEmpty()
        selected = emptySet()
        selectedTitle = null
        snapTo(SheetState.OPEN, animated = false)
        if (fromDetails) framed = false else frameAll()
        rebuildZones()
    }

    private fun nameOf(z: Zone): String = placeNames[z.cell] ?: ""

    // ------------------------------------------------------------------ zones

    /** Cluster the visible points in screen space, independent of the zoom level. */
    private fun rebuildZones() {
        val pts = history.points
        val m = map ?: return
        if (mapW == 0 || mapH == 0 || closed) return
        // "on screen" = in the part of the map the sheet leaves visible
        val visibleBottom = (mapH - covered()).toFloat()
        val radius = 56 * density
        val inside = ArrayList<Pair<String, Meta>>()
        for (p in pts) {
            val sp = m.projection.toScreenLocation(LatLng(p.second.lat, p.second.lon))
            if (sp.x >= 0 && sp.x <= mapW && sp.y >= 0 && sp.y <= visibleBottom) inside.add(p)

        }
        // greedy screen-space grouping
        class Acc(var x: Float, var y: Float) {
            val members = ArrayList<Pair<String, Meta>>()
            var minX = x; var maxX = x; var minY = y; var maxY = y
        }
        val acc = ArrayList<Acc>()
        for (p in inside) {
            val s = m.projection.toScreenLocation(LatLng(p.second.lat, p.second.lon))
            val hit = acc.firstOrNull { Math.hypot((it.x - s.x).toDouble(), (it.y - s.y).toDouble()) < radius }
            if (hit != null) {
                val n = hit.members.size
                hit.x = (hit.x * n + s.x) / (n + 1)
                hit.y = (hit.y * n + s.y) / (n + 1)
                hit.members.add(p)
                hit.minX = minOf(hit.minX, s.x); hit.maxX = maxOf(hit.maxX, s.x)
                hit.minY = minOf(hit.minY, s.y); hit.maxY = maxOf(hit.maxY, s.y)
            } else {
                acc.add(Acc(s.x, s.y).also { it.members.add(p) })
            }
        }
        // how much bigger the spread of a group gets at the deepest zoom: past one circle's reach, it splits
        val grow = Math.pow(2.0, MAX_ZOOM - m.cameraPosition.zoom)
        val before = zones.map { it.keys.toSet() }.toSet()
        val newZones = acc.map { a ->
            val spread = Math.hypot((a.maxX - a.minX).toDouble(), (a.maxY - a.minY).toDouble()) * grow
            val keys = a.members.map { it.first }
            Zone(
                keys, a.members.map { it.second.lat }.average(), a.members.map { it.second.lon }.average(),
                splittable = spread >= radius * 0.75, isNew = keys.toSet() !in before,
            )
        }
        zones = newZones
        for (z in newZones) requestName(z)
        placeZones()
    }

    /** Keeps the circles on their spot while the map moves. */
    private fun placeZones() {
        val m = map ?: return
        zonePos = zones.associate { z ->
            val p = m.projection.toScreenLocation(LatLng(z.lat, z.lon))
            z.id to Offset(p.x, p.y)
        }
    }

    private fun tapZone(z: Zone) {
        selected = z.keys.toSet()
        selectedTitle = null
        sheetJob?.cancel()
        sheetOffset = 0f
        focusSelected()
    }

    private fun tapAreaDay(title: String, keys: Set<String>) {
        if (keys.isEmpty()) return
        selected = keys
        selectedTitle = title
        sheetJob?.cancel()
        sheetOffset = 0f
        focusSelected(keys)
    }

    private fun focusSelected(keys: Set<String> = selected) {
        val m = map ?: return
        val pts = history.points.filter { it.first in keys }
        if (pts.isEmpty() || mapH <= 0 || mapW <= 0) return
        val bounds = LatLngBounds.Builder()
        for ((_, p) in pts) {
            // Non-degenerate bounds also centre a single GPS fix above the details sheet.
            bounds.include(LatLng((p.lat - .00055).coerceAtLeast(-85.0), (p.lon - .00055).coerceAtLeast(-180.0)))
            bounds.include(LatLng((p.lat + .00055).coerceAtMost(85.0), (p.lon + .00055).coerceAtMost(180.0)))
        }
        val bottom = minOf(mapH * 4 / 5, maxOf((mapH + 56 * density).toInt() / 2, covered()))
        val margin = minOf((36 * density).toInt(), mapW / 5, (mapH - bottom) / 5)
        val top = minOf((78 * density).toInt(), (mapH - bottom) / 3)
        m.animateCamera(CameraUpdateFactory.newLatLngBounds(bounds.build(), margin, top, margin, bottom + margin), 440)
    }

    /** Names of the zones and places fully selected, map first. */
    private fun pickedNames(): List<String> =
        zones.filter { it.keys.isNotEmpty() && selected.containsAll(it.keys) }
            .map { nameOf(it).ifEmpty { activity.getString(R.string.map_zone) } }.distinct()

    // ------------------------------------------------------------------ places

    /**
     * Place name for a zone from Android's geocoder (neighbourhood or town), fetched in
     * the background and cached; empty until known. The phone reaches the internet over mobile data even while
     * it is on the camera's Wi-Fi.
     */
    private fun requestName(z: Zone) {
        if (placeNames.containsKey(z.cell) || !requested.add(z.cell)) return
        if (!Geocoder.isPresent()) return
        try {
            geo.execute {
                val name = try {
                    @Suppress("DEPRECATION")
                    val a = Geocoder(activity, Locale.getDefault()).getFromLocation(
                        kotlin.math.round(z.lat * 100) / 100, kotlin.math.round(z.lon * 100) / 100, 1)?.firstOrNull()
                    a?.subLocality ?: a?.locality ?: a?.subAdminArea ?: a?.adminArea
                } catch (e: Exception) {
                    null
                }
                if (name != null) {
                    activity.runOnUiThread {
                        if (!closed) placeNames = placeNames + (z.cell to name)
                    }
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // closed
        }
    }

    private fun searchPlace(q: String) {
        if (q.isBlank()) return
        try {
            geo.execute {
                val a = try {
                    @Suppress("DEPRECATION")
                    Geocoder(activity, Locale.getDefault()).getFromLocationName(q, 1)?.firstOrNull()
                } catch (e: Exception) {
                    null
                }
                activity.runOnUiThread {
                    if (closed) return@runOnUiThread
                    if (a == null) {
                        Toast.makeText(activity, activity.getString(R.string.map_not_found), Toast.LENGTH_SHORT).show()
                    } else {
                        map?.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(a.latitude, a.longitude), 12.0))
                    }
                }
            }
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            // closed
        }
    }

    /** All photos with a position on screen. */
    private fun frameAll() {
        val m = map ?: return
        val pts = history.points
        if (pts.isEmpty() || mapW <= 0 || mapH <= 0) return
        framed = true
        val first = pts[0].second
        if (pts.all { it.second.lat == first.lat && it.second.lon == first.lon }) {
            m.moveCamera(CameraUpdateFactory.newLatLngZoom(LatLng(first.lat, first.lon), 13.0))
            return
        }
        val b = LatLngBounds.Builder()
        for ((_, meta) in pts) b.include(LatLng(meta.lat, meta.lon))
        val pad = minOf((72 * density).toInt(), mapW / 4, (mapH - covered()) / 4)
        if (pad <= 0) return
        m.animateCamera(CameraUpdateFactory.newLatLngBounds(b.build(), pad, pad, pad, pad + covered()))
    }

    // ------------------------------------------------------------------ sheet

    /** Height of the map hidden behind the sheet right now (follows drags and animations). */
    private fun covered(): Int =
        if (sheetH == 0 || mapH == 0) 0 else (sheetH - sheetOffset).coerceIn(0f, mapH.toFloat()).toInt()

    /**
     * Where the sheet sits for a state: it never changes height, only moves down. Open = all of it; compact =
     * the details below the button out of sight; hidden = only the handle strip.
     */
    private fun offsetFor(state: SheetState): Float = when (state) {
        SheetState.OPEN -> 0f
        SheetState.COMPACT -> bodyH.toFloat()
        SheetState.HIDDEN -> (sheetH - 36 * density).coerceAtLeast(0f)
    }

    private fun snapTo(target: SheetState, animated: Boolean = true) {
        sheetState = target
        sheetJob?.cancel()
        val to = offsetFor(target)
        val from = sheetOffset
        if (!animated || abs(to - from) < 1f) {
            sheetOffset = to
            return
        }
        sheetJob = sheetScope?.launch {
            animate(from, to, animationSpec = tween(300, easing = CubicBezierEasing(0.2f, 0f, 0f, 1f))) { v, _ -> sheetOffset = v }
            // what counts as "outside this zone" depends on what the sheet covers
            if (!closed) rebuildZones()
        }
    }

    // ------------------------------------------------------------------ screen

    @Composable
    private fun Content() {
        val c = MaterialTheme.colorScheme
        Box(Modifier.fillMaxSize().background(c.background).onSizeChanged { contentH = it.height }) {
            // map area: from under the top bar to the bottom; the sheet lies over it
            Box(
                Modifier.fillMaxSize().padding(top = 56.dp).onSizeChanged {
                    mapW = it.width
                    mapH = it.height
                    if (!framed) frameAll()
                    rebuildZones()
                },
            ) {
                val dark = androidx.compose.foundation.isSystemInDarkTheme()
                val mapAlpha by animateFloatAsState(if (styleReady) 1f else 0f, tween(200), label = "basemap")
                AndroidView(modifier = Modifier.fillMaxSize().graphicsLayer { alpha = mapAlpha },
                    factory = { createMapView(it, dark, c.background.toArgb()) }, onRelease = { mv ->
                    val lifecycle = activity.lifecycle
                    mapLifecycle?.let(lifecycle::removeObserver)
                    mapLifecycle = null
                    map = null
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mv.onPause()
                    if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mv.onStop()
                    mv.onDestroy()
                })
                // without internet (on the camera's Wi-Fi, no mobile data) the tiles cannot load: a plain grid and a
                // note instead of an empty map; zones and photos come from the app's own data and still work
                val ctx = androidx.compose.ui.platform.LocalContext.current
                var online by remember { mutableStateOf(hasInternet(ctx)) }
                LaunchedEffect(online) { resolveRegions(online) }
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    while (true) {
                        online = hasInternet(ctx)
                        kotlinx.coroutines.delay(3000)
                    }
                }
                if (!online) {
                    val line = c.outlineVariant
                    Box(
                        Modifier.fillMaxSize().background(c.surfaceContainer).drawBehind {
                            val step = 44.dp.toPx()
                            var x = 0f
                            while (x < size.width) { drawLine(line, Offset(x, 0f), Offset(x, size.height), 1f); x += step }
                            var y = 0f
                            while (y < size.height) { drawLine(line, Offset(0f, y), Offset(size.width, y), 1f); y += step }
                        },
                    )
                }
                ZoneLayer()
                SearchBar(Modifier.align(Alignment.TopCenter))
                MapControls(Modifier.align(Alignment.TopEnd))
                if (!online) {
                    Row(
                        Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 66.dp).width(252.dp)
                            .clip(RoundedCornerShape(8.dp)).border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp))
                            .background(c.surfaceContainer).padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_wifi_off), null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
                        Text(
                            stringResource(R.string.map_offline),
                            Modifier.padding(start = 9.dp), color = c.onSurface, style = type(12, 18),
                        )
                    }
                }
                // the attribution stays above the sheet
                Text(
                    "© OpenStreetMap contributors · OpenFreeMap",
                    Modifier.align(Alignment.BottomEnd).padding(bottom = 10.dp).offset { IntOffset(0, -covered()) }
                        .clip(RoundedCornerShape(topStart = 6.dp, bottomStart = 6.dp)).background(Color(0xCCFFFFFF))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                    color = Color(0xFF333333), style = type(10, 14),
                )
            }
            // top app bar
            Row(
                Modifier.fillMaxWidth().height(56.dp).background(c.background).padding(start = 18.dp, end = 10.dp).align(Alignment.TopCenter),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.map_title), Modifier.weight(1f).padding(start = 2.dp), color = c.onSurface, style = type(20, 28, medium = true))
            }
            val inDetail = selected.isNotEmpty()
            val detailPhotos = remember(photos, selected) { photos.filter { MetaStore.key(it) in selected } }
            if (inDetail) {
                val title = selectedTitle ?: pickedNames().firstOrNull() ?: history.points.firstOrNull { it.first in selected }
                    ?.let { areaNames[Footprints.cell(it.second)] } ?: stringResource(R.string.map_zones_picked)
                detail = Detail(selected, title, detailPhotos)
            }
            val shown = detail
            // Overview sheet: slides up again when the detail page comes back to it, slides down when a detail opens.
            AnimatedVisibility(
                visible = !inDetail,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = slideInVertically(tween(320, easing = OpticalEnter)) { it } + fadeIn(tween(220, delayMillis = 40)),
                exit = slideOutVertically(tween(220, easing = OpticalExit)) { it / 4 } + fadeOut(tween(160)),
            ) { SheetLayer(Modifier) }
            // Day/place detail sheet: pulls down to its handle to show the map (never back to the overview); the
            // overview slides in underneath while this one slides away when the user goes back.
            AnimatedVisibility(
                visible = inDetail,
                modifier = Modifier.align(Alignment.BottomCenter),
                enter = EnterTransition.None,
                exit = slideOutVertically(tween(240, easing = OpticalExit)) { it } + fadeOut(tween(200)),
            ) {
                if (shown != null) key(shown.keys) {
                    PlacePhotos(
                        Modifier.fillMaxWidth().onSizeChanged { sheetH = it.height },
                        shown.title, shown.keys.size, shown.photos, thumbVersion, contentH, connected, sizesKnown,
                        close = ::overview,
                        open = { item ->
                            focusSelected(setOf(MetaStore.key(item)))
                            onPhoto(item, shown.photos)
                        },
                        download = onDownload,
                    )
                }
            }
        }
    }

    private fun createMapView(ctx: android.content.Context, dark: Boolean, background: Int): MapView {
        MapLibre.getInstance(ctx)
        // TextureView follows Compose translation and clipping during horizontal tab transitions.
        val mv = MapView(ctx, MapLibreMapOptions.createFromAttributes(ctx).textureMode(true).foregroundLoadColor(background))
        mv.onCreate(null)
        mv.getMapAsync { m ->
            if (closed) return@getMapAsync
            map = m
            frameAll()
            rebuildZones()
            m.uiSettings.isRotateGesturesEnabled = false
            m.uiSettings.isTiltGesturesEnabled = false
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isAttributionEnabled = false // the design's own "© OpenStreetMap" label is shown
            m.setMaxZoomPreference(MAX_ZOOM)
            m.setStyle(Style.Builder().fromUri(STYLE)) { style ->
                if (closed) return@setStyle
                MapLook.apply(dark, style)
                styleReady = true
                frameAll()
                rebuildZones()
            }
            m.addOnCameraMoveListener { placeZones() }
            m.addOnCameraIdleListener { rebuildZones() }
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> mv.onStart()
                Lifecycle.Event.ON_RESUME -> mv.onResume()
                Lifecycle.Event.ON_PAUSE -> mv.onPause()
                Lifecycle.Event.ON_STOP -> mv.onStop()
                else -> Unit
            }
        }
        mapLifecycle = observer
        activity.lifecycle.addObserver(observer)
        return mv
    }

    @Composable
    private fun ZoneLayer() {
        Box(Modifier.fillMaxSize()) {
            for (z in zones) key(z.id) { ZoneCircle(z) }
        }
    }

    @OptIn(ExperimentalFoundationApi::class)
    @Composable
    private fun ZoneCircle(z: Zone) {
        val c = MaterialTheme.colorScheme
        val haptic = LocalHapticFeedback.current
        val n = z.keys.size
        val size = (if (n >= 100) 48 else if (n >= 10) 42 else 36).dp
        val all = selected.containsAll(z.keys)
        val some = !all && z.keys.any { it in selected }
        // the circles that appear after a zoom pop in, the ones already there stay still
        val pop = remember { Animatable(if (z.isNew) 0f else 1f) }
        LaunchedEffect(Unit) {
            if (z.isNew) pop.animateTo(1f, tween(200, easing = OpticalEnter))
        }
        val fill = if (all) c.onSurface else c.surface
        val stroke = if (some) c.error else c.onSurface
        val text = if (all) c.surface else c.onSurface
        val state = stringResource(R.string.map_cd_pick)
        val description = nameOf(z).ifEmpty { stringResource(R.string.map_zone) } + ", " + pluralStringResource(R.plurals.n_photos, n, n) + ", " + state
        Box(
            Modifier.offset {
                val p = zonePos[z.id]
                if (p == null) IntOffset(-100000, -100000)
                else IntOffset((p.x - 56.dp.toPx()).roundToInt(), (p.y - 56.dp.toPx()).roundToInt())
            }.size(112.dp).graphicsLayer {
                scaleX = .8f + .2f * pop.value
                scaleY = scaleX
                alpha = pop.value
            },
            contentAlignment = Alignment.Center,
        ) {
            // selected: a restrained Fuji-red halo around the ink circle
            if (all) Box(Modifier.size(size + 22.dp).background(c.error.copy(alpha = 0.16f), CircleShape).border(1.dp, c.error.copy(alpha = .55f), CircleShape))
            // a group that splits when zoomed: a second hairline ring, like a stack of photos
            if (z.splittable) {
                Box(Modifier.size(size + 9.dp).background(c.surface.copy(alpha = 0.8f), CircleShape).border(1.dp, c.onSurface, CircleShape))
            }
            Box(
                Modifier.size(size).background(fill, CircleShape).border(1.5.dp, stroke, CircleShape).clip(CircleShape)
                    .combinedClickable(
                        onClick = { tapZone(z) },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            tapZone(z)
                        },
                    ).semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (n >= 1000) "${n / 1000}k" else n.toString(), color = text,
                    style = type(if (n >= 100) 13 else 14, 20, medium = true),
                )
            }
        }
    }

    @Composable
    private fun SearchBar(modifier: Modifier) {
        val c = MaterialTheme.colorScheme
        val focus = LocalFocusManager.current
        var query by remember { mutableStateOf("") }
        Row(
            modifier.padding(start = 16.dp, top = 10.dp, end = 16.dp).fillMaxWidth().height(44.dp)
                .clip(RoundedCornerShape(8.dp)).background(c.surfaceContainer)
                .border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp)).padding(start = 12.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_search), null, Modifier.size(17.dp), tint = c.onSurfaceVariant)
            BasicTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.weight(1f).padding(start = 10.dp),
                singleLine = true,
                textStyle = type(13, 20).copy(color = c.onSurface),
                cursorBrush = SolidColor(c.onSurface),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    searchPlace(query)
                    focus.clearFocus()
                }),
                decorationBox = { inner ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) Text(stringResource(R.string.map_search), color = c.onSurfaceVariant, style = type(13, 20), maxLines = 1)
                        inner()
                    }
                },
            )
        }
    }

    @Composable
    private fun MapControls(modifier: Modifier) {
        val c = MaterialTheme.colorScheme
        val shape = RoundedCornerShape(8.dp)
        Column(modifier.padding(top = 64.dp, end = 16.dp).width(42.dp).clip(shape).background(c.surfaceContainer)
            .border(1.dp, c.outlineVariant, shape)) {
            Box(Modifier.fillMaxWidth().height(42.dp).clickable(role = Role.Button) { map?.animateCamera(CameraUpdateFactory.zoomIn()) }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_plus), contentDescription = stringResource(R.string.zoom_in), Modifier.size(18.dp), tint = c.onSurface)
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
            Box(Modifier.fillMaxWidth().height(42.dp).clickable(role = Role.Button) { map?.animateCamera(CameraUpdateFactory.zoomOut()) }, contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_minus), contentDescription = stringResource(R.string.zoom_out), Modifier.size(18.dp), tint = c.onSurface)
            }
        }
        Box(
            modifier.padding(top = 168.dp, end = 16.dp).size(42.dp).clip(shape).background(c.surfaceContainer)
                .border(1.dp, c.outlineVariant, shape)
                .clickable(role = Role.Button) {
                    overview()
                },
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_fit_all), contentDescription = stringResource(R.string.map_fit_all), Modifier.size(18.dp), tint = c.onSurface)
        }
    }

    /**
     * The selection sheet: drag the top part (or tap it) to open it, make it compact or hide it. Its height never
     * changes: the three states are only positions (summary + button on top, details below).
     */
    @Composable
    private fun SheetLayer(modifier: Modifier) {
        val c = MaterialTheme.colorScheme
        val scope = rememberCoroutineScope()
        SideEffect { sheetScope = scope }
        // Re-cluster when the timeline or the place details change the visible bounds.
        LaunchedEffect(sheetH, bodyH) {
            if (bodyH == 0) snapTo(SheetState.OPEN, animated = false)
            else if (!sheetDragging) snapTo(sheetState, animated = false)
            if (!framed && sheetH > 0) frameAll()
            rebuildZones()
        }

        val areas = remember(history, areaNames) { history.areas(areaNames) }
        val days = history.days
        val headline = stringResource(R.string.map_summary, days.size, history.points.size)
        val subline = when {
            connected && !history.hasAlbumLocation && !TransferState.metaScanning -> stringResource(R.string.map_camera_empty)
            !history.hasAlbumLocation && TransferState.metaScanning -> stringResource(R.string.map_reading, TransferState.metaDone, TransferState.metaTotal)
            history.points.isEmpty() -> stringResource(R.string.map_no_gps)
            resolving -> stringResource(R.string.map_resolving)
            days.isEmpty() -> stringResource(R.string.map_unknown_date)
            else -> stringResource(R.string.map_recent)
        }
        val sheetCd = stringResource(R.string.map_cd_sheet)

        // what goes out of sight fades with the sheet, so every position in between looks right
        fun hiddenFraction(): Float {
            val compact = offsetFor(SheetState.COMPACT)
            val hidden = offsetFor(SheetState.HIDDEN)
            return if (hidden <= compact) 0f else ((sheetOffset - compact) / (hidden - compact)).coerceIn(0f, 1f)
        }
        fun bodyAlpha(): Float {
            val compact = offsetFor(SheetState.COMPACT)
            return if (compact <= 0f) 1f else (1f - sheetOffset / compact).coerceIn(0f, 1f)
        }
        val shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)

        Box(
            modifier.fillMaxWidth().onSizeChanged { sheetH = it.height }.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val y0 = down.position.y
                    // only the top part (handle and summary) drags
                    if (bodyH == 0 || y0 < sheetOffset || y0 > sheetOffset + headerH) return@awaitEachGesture
                    sheetJob?.cancel()
                    val startOffset = sheetOffset
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var dragging = false
                    while (true) {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.id == down.id } ?: break
                        tracker.addPosition(ch.uptimeMillis, ch.position)
                        val dy = ch.position.y - y0
                        if (!dragging && abs(dy) > viewConfiguration.touchSlop) {
                            dragging = true
                            sheetDragging = true
                        }
                        if (dragging) {
                            ch.consume()
                            sheetOffset = if (bodyH == 0) 0f else
                                (startOffset + dy).coerceIn(0f, offsetFor(SheetState.HIDDEN))
                        }
                        if (!ch.pressed) {
                            if (!dragging) {
                                snapTo(
                                    when (sheetState) {
                                        SheetState.OPEN -> SheetState.COMPACT
                                        SheetState.COMPACT -> SheetState.OPEN
                                        SheetState.HIDDEN -> SheetState.COMPACT
                                    },
                                )
                            } else {
                                val vy = tracker.calculateVelocity().y
                                val y = sheetOffset
                                val states = SheetState.values().sortedBy { offsetFor(it) }
                                val fling = 400 * density // px/s
                                snapTo(
                                    when {
                                        vy > fling -> states.firstOrNull { offsetFor(it) > y + 1f } ?: SheetState.HIDDEN
                                        vy < -fling -> states.lastOrNull { offsetFor(it) < y - 1f } ?: SheetState.OPEN
                                        else -> states.minByOrNull { abs(offsetFor(it) - y) }!!
                                    },
                                )
                            }
                            break
                        }
                    }
                    sheetDragging = false
                }
            },
        ) {
            Column(
                Modifier.fillMaxWidth().offset { IntOffset(0, if (bodyH == 0) 0 else sheetOffset.coerceAtLeast(0f).roundToInt()) }
                    .background(c.surfaceContainer, shape).padding(start = 18.dp, end = 18.dp, bottom = 22.dp),
            ) {
                // header: handle, headline, summary
                Column(
                    Modifier.fillMaxWidth().onSizeChanged { headerH = it.height }.padding(top = 12.dp, bottom = 2.dp)
                        .semantics { if (bodyH > 0) contentDescription = sheetCd },
                ) {
                    if (bodyH > 0) Box(Modifier.align(Alignment.CenterHorizontally).size(width = 32.dp, height = 4.dp).background(c.outline, RoundedCornerShape(2.dp)))
                    Text(
                        headline,
                        Modifier.fillMaxWidth().padding(start = 2.dp, top = 12.dp, end = 2.dp).graphicsLayer { alpha = 1f - hiddenFraction() },
                        color = c.onSurface, style = type(21, 28, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        subline,
                        Modifier.fillMaxWidth().padding(start = 2.dp, top = 2.dp, end = 2.dp).graphicsLayer { alpha = 1f - hiddenFraction() },
                        color = c.onSurfaceVariant, style = type(13, 20), maxLines = 3, overflow = TextOverflow.Ellipsis,
                    )
                }
                Column(Modifier.onSizeChanged { bodyH = it.height }.graphicsLayer { alpha = bodyAlpha() }) {
                    if (areas.isNotEmpty()) {
                        LazyColumn(Modifier.fillMaxWidth().padding(top = 8.dp).heightIn(max = 216.dp)) {
                            areas.forEach { area ->
                                item(key = "region:${area.name}") {
                                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).semantics { heading() },
                                        verticalAlignment = Alignment.CenterVertically) {
                                        Text(area.name.ifEmpty { stringResource(R.string.map_unknown_region) },
                                            Modifier.weight(1f), color = c.onSurface, style = type(16, 23, medium = true))
                                        Text(pluralStringResource(R.plurals.n_photos, area.count, area.count),
                                            color = c.onSurfaceVariant, style = type(13, 20))
                                    }
                                }
                                item(key = "days:${area.name}") {
                                    LazyRow(Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        val dates = area.days.keys.toList() + if (area.undated > 0) listOf("") else emptyList()
                                        items(dates, key = { it }) { date ->
                                            val n = area.days[date] ?: area.undated
                                            val areaLabel = area.name.ifEmpty { stringResource(R.string.map_unknown_region) }
                                            val dayLabel = if (date.isEmpty()) stringResource(R.string.map_unknown_date) else displayDay(date)
                                            Column(Modifier.clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerHighest)
                                                .clickable(role = Role.Button) {
                                                    // The details sheet header shows the area; the day stays in its date header.
                                                    tapAreaDay(areaLabel, history.areaDayKeys(areaNames, area.name, date))
                                                }.padding(horizontal = 16.dp, vertical = 10.dp)) {
                                                Text(dayLabel,
                                                    color = c.onSurface, style = type(15, 22, medium = true))
                                                Text(pluralStringResource(R.plurals.n_photos, n, n),
                                                    color = c.onSurfaceVariant, style = type(12, 18))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun displayDay(date: String) = "${date.take(4)}.${date.substring(4, 6)}.${date.takeLast(2)}"

    companion object {
        /** OpenFreeMap: OpenStreetMap data, free, no key. */
        const val STYLE = "https://tiles.openfreemap.org/styles/liberty"

        /** Deepest zoom: closer than this, photos at the same spot stay one circle and a tap selects them. */
        const val MAX_ZOOM = 17.0
    }
}

/** The phone's default network reaches the internet (Android validated it). */
private fun hasInternet(ctx: android.content.Context): Boolean {
    val cm = ctx.getSystemService(android.net.ConnectivityManager::class.java) ?: return true
    val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return false
    return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}
