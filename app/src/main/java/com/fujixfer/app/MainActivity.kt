package com.fujixfer.app
import com.fujixfer.app.DisplayNames.galleryModel
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

import android.Manifest
import android.app.Activity
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import android.app.Dialog
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.animation.ValueAnimator
import android.view.animation.OvershootInterpolator
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import com.fujixfer.core.ObjectInfo
import com.fujixfer.core.TransferEngine.DeleteResult
import com.fujixfer.core.FujiWifi
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The screens of the "富士互联 · Material You" design, as plain Android views: connect, connecting,
 * connection error, gallery (day sections, three square cells per row, tonal selection), download and a
 * full-screen preview. Colours come from res/values*: the design's green palette, and the wallpaper colours
 * (Material You) on Android 12 and later.
 */
class MainActivity : ComponentActivity(), TransferState.Listener {
    private companion object {
        const val ACTION_USB_PERMISSION = "com.fujixfer.app.USB_PERMISSION"
    }

    private var oldestFirst = false
    private enum class Filter { ALL, JPG, RAW, VIDEO }

    // screens: one root (AppRoot), the layers shown or hidden from onChanged and the user's actions
    private var homeWhileLinked by mutableStateOf(false)
    private var liveChosen by mutableStateOf(false)
    private var liveAfterConnect = false

    private fun chooseMode(live: Boolean) {
        if (live && TransferState.connected && TransferState.connectionLabel == "USB") {
            android.widget.Toast.makeText(this, R.string.live_wifi, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (live && !TransferState.connected) selectTransport(true)
        if (!live) liveAfterConnect = false
        liveChosen = live
    }
    private var finishingLink by mutableStateOf(false)
    private var appearance by mutableStateOf(Appearance.System)

    private fun backToHome() {
        if (inCache) leaveCache()
        else {
            homeWhileLinked = true
            onChanged()
        }
    }
    private var activeTab by mutableStateOf(AppTab.Camera)
    /** The footprint tab's screen while it is shown, so system back can leave a day/place detail first. */
    private var mapScreen: MapScreen? = null
    private val lensIntro = androidx.compose.animation.core.Animatable(0f)
    private var showConnect by mutableStateOf(true)
    private var showConnecting by mutableStateOf(false)
    private var showError by mutableStateOf(false)
    private var showGallery by mutableStateOf(false)
    private var showDownload by mutableStateOf(false)
    private var dateOpen by mutableStateOf(false)
    private var previewOpen by mutableStateOf(false)
    /** "Download finito" (or the drop card), over the gallery after a batch ends. */
    private var doneOpen by mutableStateOf(false)
    private var doneUi by mutableStateOf(DoneUi())
    /** The last batch already shown or ignored (TransferState.lastBatch.id). */
    private var seenBatchId = 0L
    /** After "Riconnetti e riprendi": the files to fetch once the camera is back (keys name|date), null = none. */
    private var resumeKeys: List<String>? = null
    /** 0 = disconnecting first, 1 = connecting, 2 = connected (waiting for the listing). */
    private var resumeStep = 0
    private var resumePosted = false

    // The listing saved at the last connection, shown as the gallery before the camera is there ("Dalla cache"):
    // from "Apri la galleria salvata" (offline) or "Sfoglia intanto la galleria salvata" (while connecting).
    private var cacheBrowse by mutableStateOf(false)
    private var cache: List<ObjectInfo>? = null
    private var cacheKey: String? = null
    private val cardFilter get() = TransferState.cardFilter
    /** Files chosen in the saved listing (keys name|date): chosen again as the camera's own list brings them. */
    private var pendingSelKeys: Set<String>? = null
    /** The files the gallery is made of: the camera's list, or the saved one while browsing it offline. */
    private var slotSource: List<ObjectInfo>? = null
    private var visibleSlot = 0
    private var slotItems: List<ObjectInfo> = emptyList()
    private val shownList: List<ObjectInfo>
        get() {
            val all = if (inCache) cache.orEmpty() else TransferState.objects
            val slot = if (!inCache && TransferState.cardCount == 2) cardFilter else 0
            if (all !== slotSource || slot != visibleSlot) {
                slotSource = all
                visibleSlot = slot
                slotItems = if (slot == 0) all else all.filter {
                    it.cardSlot() == slot
                }
            }
            return slotItems
        }
    private val inCache: Boolean get() = cacheBrowse && !TransferState.connected && cache != null

    // How long each step of the connection takes ("5,6 s"), and when it ended, for the connecting and error screens
    private var attemptStart = 0L
    private var stepStart = 0L
    private var lastStep = -1
    private val stepTook = arrayOfNulls<Long>(4)
    private val stepEndedAt = arrayOfNulls<Long>(4)
    private var wasConnecting = false
    /** The step the last attempt stopped at (-1 = it did not fail while connecting), and when. */
    private var failedStep = -1
    private var failedAt = 0L
    /** "Annullare il download?" and "Scollegare la X-T5?" sheets. */
    private var cancelInfo by mutableStateOf<CancelInfo?>(null)
    private var disconnectInfo by mutableStateOf<DisconnectInfo?>(null)
    /** When the camera got connected (for "Collegata da 6 min"). */
    private var connectedAtMs = 0L
    private var wasConnected = false
    // "Tieni lo schermo acceso": while a batch runs the screen stays on, and after a while without touches the
    // light goes to the minimum behind an almost black screen (DimScreen)
    private var dimmed by mutableStateOf(false)
    private var awakeArmed = false
    private val dimHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val dimRunnable = Runnable { if (awakeArmed) applyDim(true) }
    /** A confirmation, over everything (null = none). */
    private var appDialog by mutableStateOf<AppDialog?>(null)

    /** The user went back to the gallery: downloads go on, a strip (and the notification) bring them back. */
    private var downloadsHidden = false
    /** Days picked in the date filter ("yyyyMMdd".."yyyyMMdd"), null = all. */
    private var dateRange: Pair<String, String>? = null
    /** The date filter's layer: each opening brings a new session (the layer stays composed while hidden). */
    private var dateSession by mutableStateOf<DateSession?>(null)
    private var dateSessionId = 0
    /** The file whose details sheet is open over the viewer (null = closed). */
    /** The offline preview, null until the first one. */
    private var previewUi by mutableStateOf<PreviewUi?>(null)
    private var dateLabel = ""

    // connect, connecting and error screens (Compose): what they show, rebuilt by updateConnect / updateConnecting / updateError
    private var connectUi by mutableStateOf(ConnectUi())
    private var connectingUi by mutableStateOf(ConnectingUi())
    private var errorUi by mutableStateOf(ErrorUi())
    // text boxes of the manual connection
    private var ssidText by mutableStateOf("FUJIFILM")
    private var passText by mutableStateOf("")

    // gallery
    /** Where each grid cell on screen is (the viewer grows out of the cell and shrinks back into it). */
    private val tileCoords = HashMap<Long, androidx.compose.ui.layout.LayoutCoordinates>()
    /** The viewer closing onto a file whose cell is not drawn asks the grid to bring its row into view. */
    private var gridScrollToken by mutableIntStateOf(0)
    private var gridScrollRow by mutableIntStateOf(-1)
    /** The open viewer's state and actions (a layer over everything), null = closed. */
    private var viewerHost by mutableStateOf<Pair<ViewerState, ViewerActions>?>(null)
    /** Shown over the grid when it has nothing to show (a note on why); empty = hidden. */
    private var emptyText by mutableStateOf("")
    /** The gallery has nothing to show: 1 = every file is on the phone already ("Nessuna foto nuova"), 2 = the
     *  card is empty; 0 = [emptyText] (or nothing) says it. */
    private var emptyKind by mutableStateOf(0)

    /** The battery screen is shown; its two buttons run this afterwards. */
    private var batteryThen by mutableStateOf<(() -> Unit)?>(null)
    private val permissions = PermissionPlan(Build.VERSION.SDK_INT)
    private var permissionAction: String? = null
    private var wifiHandoff by mutableStateOf<WifiHandoff?>(null)
    private val cameraWifiSettings = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { refreshCameraWifi() }

    private fun refreshCameraWifi() {
        TransferState.wifiHandoff?.refresh = true
        permTick++
    }

    private fun openCameraWifi(intent: Intent) {
        if (wifiHandoff == null || wifiHandoff !== TransferState.wifiHandoff) return
        try {
            cameraWifiSettings.launch(intent)
        } catch (_: RuntimeException) {
            android.widget.Toast.makeText(this, R.string.wifi_handoff_unsupported, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    private var permsOpen by mutableStateOf(false)
    /** Bumped after Android's permission dialog, so the permissions screen reads the state again. */
    private var permTick by mutableStateOf(0)
    private var lowStorage by mutableStateOf<LowStorageInfo?>(null)
    // top (bar, banner, chips, work bar) and bottom (download strip, selection bar) of the gallery: Compose
    private var galleryTopUi by mutableStateOf(GalleryTopUi())
    private var galleryBottomUi by mutableStateOf(GalleryBottomUi())
    private var deleteTarget by mutableStateOf<List<ObjectInfo>?>(null)
    private var deleteDone by mutableIntStateOf(0)
    private var deleteTotal by mutableIntStateOf(0)
    private var deleting by mutableStateOf(false)
    private var deleteError by mutableStateOf<DeleteResult?>(null)
    // UI-only click gate: the service may take a moment to publish its next state.
    private var downloadClickLocked = false

    // download screen (Compose): what it shows, rebuilt by updateDownload
    private var downloadUi by mutableStateOf(DownloadUi())

    private var useWifi = true
    private val usbDiscovery = UsbDiscovery()
    private var usbSearch: kotlinx.coroutines.Job? = null
    private var manualOpen = false
    private var filter = Filter.ALL
    private var shownObjects: List<ObjectInfo>? = null
    private var lastBusy = false
    private var files: List<ObjectInfo> = emptyList()
    /** Rows of the gallery grid; [gridTick] changes when what the cells show (selection, downloads, thumbnails) changes. */
    private var rows by mutableStateOf<List<GridRow>>(emptyList())
    private var gridTick by mutableIntStateOf(0)
    /** Indexes of the grid rows on screen. */
    private var visibleRows: List<Int> = emptyList()
    private var done: Set<String> = emptySet()
    private var doneVersion = -1
    private var thumbRefreshPosted = false
    private val selected = HashSet<Long>()
    /** Error text the user closed with "back": not shown again until a different error arrives. */
    private var dismissedError: String? = null

    // speed estimate (exponential moving average)
    private var lastT = 0L
    private var lastBytes = 0L
    private var speed = 0.0

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun color(res: Int) = getColor(res)

    /** Vector icon at a given size and colour, for compound drawables. */
    private fun icon(res: Int, sizeDp: Int, colorRes: Int): Drawable {
        val d = getDrawable(res)!!.mutate()
        d.setTint(color(colorRes))
        d.setBounds(0, 0, dp(sizeDp), dp(sizeDp))
        return d
    }

    // ------------------------------------------------------------------ gallery rows

    // ------------------------------------------------------------------ gallery grid cells

    /** How a cell looks now: selection, downloaded mark, badge, and the thumbnail (requested by the grid when missing). */
    private fun tileUi(i: ObjectInfo): TileUi {
        val sel = i.handle in selected
        val isDone = key(i) in done
        var badge: String? = null
        var badgeIcon: Int? = null
        when (kindOf(i)) {
            Kind.RAW -> badge = "RAW"
            Kind.VIDEO -> {
                badge = getString(R.string.chip_video)
                badgeIcon = R.drawable.ic_play
            }
            Kind.OTHER -> badge = i.filename.substringAfterLast('.', "").uppercase(Locale.ROOT)
            Kind.PHOTO -> Unit
        }
        val bmp = Thumbs.get(i)
        val missing = bmp == null && Thumbs.isMissing(i)
        return TileUi(
            bitmap = bmp,
            selected = sel,
            done = isDone,
            badge = badge,
            badgeIcon = badgeIcon,
            placeholder = if (missing) getString(kindOf(i).label) else "",
            loading = bmp == null && !missing && TransferState.connected,
            want = bmp == null && !missing && inCache, // offline: the thumbnails already on disk
            description = i.filename + (if (sel) getString(R.string.cd_tile_selected) else "") + (if (isDone) getString(R.string.cd_tile_on_phone) else ""),
        )
    }

    // bulk selection by dragging (touch and hold, then drag over other cells)
    private var flatTiles: List<ObjectInfo> = emptyList()
    private var flatIndex: Map<Long, Int> = emptyMap()
    private var dragBase: Set<Long> = emptySet()
    private var dragAnchor = -1
    private var dragAdd = true
    /** The user has selected by dragging once: the hint about it is no longer shown. */
    private val dragUsedInit by lazy { getSharedPreferences("fuji", MODE_PRIVATE).getBoolean("dragUsed", false) }
    private var dragUsedSet: Boolean? = null
    private var dragUsed: Boolean
        get() = dragUsedSet ?: dragUsedInit
        set(v) { dragUsedSet = v }
    private var dragLast = -1

    private fun dragStart(i: ObjectInfo) {
        if (!dragUsed) {
            dragUsed = true
            getSharedPreferences("fuji", MODE_PRIVATE).edit().putBoolean("dragUsed", true).apply()
        }
        dragBase = HashSet(selected)
        dragAnchor = flatIndex[i.handle] ?: -1
        dragAdd = i.handle !in selected // started on a selected cell: the drag removes
        dragLast = -1
        dragApply(dragAnchor)
    }

    private fun dragOver(i: ObjectInfo) {
        dragApply(flatIndex[i.handle] ?: return)
    }

    /** The selection is what it was before the drag, plus (or minus) every cell from where it started to [idx]. */
    private fun dragApply(idx: Int) {
        if (dragAnchor < 0 || idx < 0 || idx == dragLast) return
        dragLast = idx
        selected.clear()
        selected.addAll(dragBase)
        for (k in minOf(dragAnchor, idx)..maxOf(dragAnchor, idx)) {
            val h = flatTiles.getOrNull(k)?.handle ?: continue
            if (dragAdd) selected.add(h) else selected.remove(h)
        }
        refreshVisibleRows(animate = true)
        updateBottom()
        viewer?.paintSelect()
    }

    private fun headerAction(h: GridRow.Header) {
        val allSel = h.items.all { it.handle in selected }
        if (allSel) h.items.forEach { selected.remove(it.handle) } else h.items.forEach { selected.add(it.handle) }
        refreshVisibleRows(animate = true)
        updateBottom()
    }

    /** Days with grey cells on screen: the service reads their files next (like XApp, which reads what you see). */
    private fun updateWantedDays() {
        if (!TransferState.listing || TransferState.dayGroups.isEmpty()) {
            if (TransferState.wantedDays.isNotEmpty()) TransferState.wantedDays = emptySet()
            return
        }
        val days = LinkedHashSet<String>()
        for (p in visibleRows) {
            val r = rows.getOrNull(p)
            if (r is GridRow.Tiles && r.ghosts > 0) days.add(r.day)
        }
        if (days != TransferState.wantedDays) TransferState.wantedDays = days
    }

    /** Draws the cells on screen again (the grid reads selection, downloads and thumbnails when it draws them). */
    @Suppress("UNUSED_PARAMETER")
    private fun refreshVisibleRows(animate: Boolean) {
        gridTick++
    }

    // ------------------------------------------------------------------ download list

    /** Second line of a file on the download screen: size (or bytes so far for the file in progress), RAW tag. */
    private fun rowMeta(info: ObjectInfo, current: Boolean, finished: Boolean): String {
        val st = TransferState
        val size = when {
            !current && !finished && !st.sizesKnown -> getString(R.string.size_at_download) // still the listing's placeholder
            info.sizeOverflow() -> "≥ 4 GB"
            else -> formatSize(info.size)
        }
        return when {
            current && st.progressTotal > 0 -> getString(R.string.x_of_y, formatSize(st.progressDone), formatSize(st.progressTotal))
            kindOf(info) == Kind.RAW -> "$size · RAW"
            else -> size
        }
    }

    // ------------------------------------------------------------------ lifecycle

    private val usbReceiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            if (!usbDiscovery.permission(device?.deviceName, granted)) return
            if (device != null && granted) {
                UsbCamera.log("USB 权限已授予，设备=${UsbCamera.id(device)}")
                startUsb(device)
            } else {
                UsbCamera.log("未获 USB 权限或设备已移除", error = true)
                TransferState.statusIsError = true
                TransferState.status = getString(R.string.usb_denied)
                TransferState.errorDetail = TransferState.status
                TransferState.publish()
            }
        }
    }

    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("homeWhileLinked", homeWhileLinked)
        outState.putBoolean("liveChosen", liveChosen)
        outState.putString("permissionAction", permissionAction)
        outState.putBoolean("liveAfterConnect", liveAfterConnect)
        outState.putString("homeTab", activeTab.name)
        if (doneOpen) outState.putLong("visibleBatch", doneUi.id)
        super.onSaveInstanceState(outState)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bars = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
        homeWhileLinked = savedInstanceState?.getBoolean("homeWhileLinked") == true
        liveChosen = savedInstanceState?.getBoolean("liveChosen") == true
        permissionAction = savedInstanceState?.getString("permissionAction")
        liveAfterConnect = savedInstanceState?.getBoolean("liveAfterConnect") == true
        LegacyPairing.migrate(this)
        DebugLog.init(this)
        // Restore GPS and orientation for the cached gallery.
        if (TransferState.meta.isEmpty()) {
            runCatching { MetaStore(this).use { TransferState.meta.putAll(it.loadMetadata()) } }
        }
        Thumbs.init(this)
        Previews.init(this)
        bindViews()
        val last = TransferState.lastBatch
        seenBatchId = last?.id ?: 0L
        if (last != null && last.frames != null) {
            val visible = savedInstanceState?.getLong("visibleBatch") == last.id
            if (visible || !last.frames.progress.value.finished) {
                onBatchEnded(last, wasVisible = visible, restoring = true)
            }
        }
        activeTab = AppTab.entries.find { it.name == savedInstanceState?.getString("homeTab") } ?: AppTab.Camera
        appearance = Appearance.read(this)
        setContent { FujiTheme(appearance) { AppRoot() } }
        onBackPressedDispatcher.addCallback(this, backCallback)
        val prefs = getSharedPreferences("fuji", MODE_PRIVATE)
        if (!prefs.getBoolean("permsShownV2", false) && !TransferState.connected && !TransferState.busy) {
            permsOpen = permissions.groups.any { pending(it).isNotEmpty() }
        }
        val filter = IntentFilter(ACTION_USB_PERMISSION)
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else registerReceiver(usbReceiver, filter)
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun openDate() {
        val captures = shownList.asSequence().filter(::matchesKind).map { it.captureDate }
        dateSession = DateSession(++dateSessionId, dateRange, PhotoDates(captures.asIterable()))
        dateOpen = true
    }

    private fun closeDate() {
        dateOpen = false
    }

    private fun hideDownloads() {
        downloadsHidden = true
        onChanged()
    }

    private fun showDownloads() {
        downloadsHidden = false
        onChanged()
    }

    private fun batchProgress() = with(TransferState) {
        BatchDisplay.permille(batchIndex, batchCount, progressDone, progressTotal)
    }

    private fun updateStrip() {
        val st = TransferState
        val pct = batchProgress() / 10
        galleryBottomUi = galleryBottomUi.copy(
            stripPercent = pct,
            stripTitle = getString(R.string.download_n_of_m, st.batchIndex, st.batchCount),
            stripSub = st.progressName,
        )
    }

    @Deprecated("Still called with targetSdk 35 when no OnBackInvokedCallback is registered")
    /**
     * Back (button or gesture), through the dispatcher so it also works with Android's gesture navigation: the
     * topmost layer closes first, then each screen goes one step back. The app itself never closes on back: from
     * the connect screen (or while connecting) it only goes to the background, like Home, keeping its state and
     * any connection.
     */
    private val backCallback = object : androidx.activity.OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = goBack()
    }

    private fun cancelLiveWait(): Boolean {
        if (!liveAfterConnect || !TransferState.connected) return false
        liveAfterConnect = false
        liveChosen = false
        homeWhileLinked = false
        onChanged()
        return true
    }

    private fun goBack() {
        LiveFeed.current?.let { it.exit(); return }
        if (cancelLiveWait()) return
        val v = viewer
        if (v != null && v.showing) {
            v.requestClose() // the viewer closes into its grid cell
            return
        }
        if (activeTab == AppTab.Map && mapScreen?.backToOverview() == true) return
        if (lowStorage != null) {
            lowStorage = null
            return
        }
        if (batteryThen != null) {
            batteryLater()
            return
        }
        if (doneOpen) {
            closeDone()
            return
        }
        if (previewOpen) {
            previewOpen = false // the offline preview is over everything
            return
        }
        if (dateOpen) {
            closeDate() // the date filter is over everything: back closes it first
            return
        }
        if (showDownload) {
            hideDownloads() // back from the download screen: to the gallery, downloads go on
            return
        }
        if (showGallery && selected.isNotEmpty()) {
            clearSelection() // like Google Photos: back first drops the selection
            return
        }
        if (permsOpen) {
            moveTaskToBack(true) // the first-start screen stays until "Continua"
            return
        }
        if (cacheBrowse && !TransferState.connected) {
            leaveCache() // the saved gallery: back to the connect (or connecting) screen
            return
        }
        if (showGallery) {
            backToHome()
            return
        }
        if (showError) {
            dismissedError = TransferState.status // as the error screen's arrow: back to the connect screen
            onChanged()
            return
        }
        if (showConnect && activeTab != AppTab.Camera) {
            openTab(AppTab.Camera)
            return
        }
        if (showConnect && manualOpen) {
            manualOpen = false
            onChanged()
            return
        }
        // connect screen, or a connection being made: the app goes to the background, nothing is cancelled
        moveTaskToBack(true)
    }

    @Suppress("DEPRECATION")
    private fun handleIntent(intent: Intent) {
        if (intent.getBooleanExtra(TransferService.EXTRA_SHOW_DOWNLOADS, false)) {
            intent.removeExtra(TransferService.EXTRA_SHOW_DOWNLOADS) // once, not on every onStart
            downloadsHidden = false
        }
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED && !TransferState.connected && !TransferState.busy) {
            intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)?.let {
                if (!usbDiscovery.pending()) beginUsbDiscovery()
                if (usbDiscovery.searching()) requestUsb(it)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        LocationSyncService.resumeIfEnabled(this)
        Thumbs.onLoaded = {
            // many thumbnails arrive in a burst: one refresh per frame, of the visible cells only
            if (!thumbRefreshPosted) {
                thumbRefreshPosted = true
                window.decorView.postOnAnimation {
                    thumbRefreshPosted = false
                    refreshVisibleRows(animate = false)
                    downloadUi = downloadUi.copy(thumbVersion = downloadUi.thumbVersion + 1)
                    viewer?.onThumbs()
                }
            }
        }
        TransferState.add(this)
        refreshCameraWifi() // Also recheck permissions on return from system settings.
        onChanged()
        DebugLog.add("应用进入前台")
    }

    override fun onStop() {
        DebugLog.add("应用进入后台")
        if (!isChangingConfigurations) LiveFeed.current?.stop()
        viewer?.player?.pause() // not on screen: no sound from a video nobody sees
        Thumbs.onLoaded = null
        TransferState.remove(this)
        super.onStop()
    }

    override fun onDestroy() {
        dimHandler.removeCallbacksAndMessages(null)
        viewer?.close() // releases the player
        sideDecoder.shutdownNow()
        unregisterReceiver(usbReceiver)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ UI

    private fun bindViews() {
        ssidText = getSharedPreferences("fuji", MODE_PRIVATE).getString("ssid", "FUJIFILM") ?: "FUJIFILM"
    }

    private val gridActions by lazy {
        GridActions(
            tileUi = this::tileUi,
            allSelected = { items -> items.all { it.handle in selected } },
            onTap = ::openViewer,
            onToggle = ::toggle,
            onDragStart = { dragStart(it) },
            onDragOver = { dragOver(it) },
            onDragEnd = { dragAnchor = -1 },
            onHeader = { headerAction(it) },
            onRequest = { Thumbs.request(it) },
            onCancel = { Thumbs.cancel(it) },
            onVisible = {
                visibleRows = it
                updateWantedDays() // grey cells on screen: read those days next
            },
            onTileCoords = { handle, coords -> if (coords == null) tileCoords.remove(handle) else tileCoords[handle] = coords },
        )
    }

    private fun tileBounds(handle: Long): androidx.compose.ui.geometry.Rect? =
        tileCoords[handle]?.takeIf { it.isAttached }?.boundsInRoot()

    private fun scrollGridTo(info: ObjectInfo) {
        val row = rows.indexOfFirst { it is GridRow.Tiles && it.items.any { i -> i.handle == info.handle } }
        if (row >= 0) {
            gridScrollRow = row
            gridScrollToken++
        }
    }

    private val galleryTopActions by lazy {
        GalleryTopActions(
            onBack = ::backToHome,
            onSelectAll = {
                val all = files.isNotEmpty() && files.all { it.handle in selected }
                if (all) files.forEach { selected.remove(it.handle) } else files.forEach { selected.add(it.handle) }
                refreshVisibleRows(animate = true)
                updateBottom()
            },
            onBanner = { showLog() },
            onDate = { openDate() },
            onClearDate = { clearDate() },
            onSort = {
                oldestFirst = !oldestFirst
                gridScrollRow = 0
                gridScrollToken++
                rebuildRows()
                updateChips()
                updateBottom()
            },
            onFilter = { i ->
                gridScrollRow = 0
                gridScrollToken++
                filter = Filter.values()[i]
                rebuildRows()
                updateBottom()
                updateChips()
            },
            onCard = { card ->
                if (card != cardFilter) {
                    TransferState.cardFilter = card
                    selected.clear()
                    gridScrollRow = 0
                    gridScrollToken++
                    onChanged()
                }
            },
            onLink = {
                // the card over the saved gallery: stop the attempt, or start one
                if (TransferState.busy) sendAction(TransferService.ACTION_DISCONNECT) else connectClicked()
            },
        )
    }

    // ------------------------------------------------------------------ the root: every screen is a layer

    /** Standard Material component motion; no bespoke rise or timing on button navigation. */
    @Composable
    private fun Layer(visible: Boolean, content: @Composable () -> Unit) {
        androidx.compose.animation.AnimatedVisibility(
            visible,
            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(210)),
            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)),
        ) { content() }
    }

    /**
     * Screens from the "富士互联 · Material You" design. One activity, one root: connect, connecting, error,
     * gallery; over the gallery the download screen, the date filter and the offline preview; over everything the
     * details sheet and the dialogs.
     */
    @Composable
    private fun AppRoot() {
        // The full-screen viewer and dim display keep a black backdrop in both themes.
        val live = LiveFeed.current
        val darkChrome = live != null || androidx.compose.foundation.isSystemInDarkTheme() || viewerHost != null || dimmed
        androidx.compose.runtime.DisposableEffect(darkChrome) {
            val controller = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            controller.isAppearanceLightStatusBars = !darkChrome
            controller.isAppearanceLightNavigationBars = !darkChrome
            onDispose { }
        }
        if (Build.VERSION.SDK_INT >= 37) wifiHandoff?.let { ap ->
            val precise = remember(permTick) { granted(Manifest.permission.ACCESS_FINE_LOCATION) }
            val enabled = remember(permTick) { getSystemService(android.location.LocationManager::class.java).isLocationEnabled }
            WifiHandoffDialog(ap, precise && enabled, enableLocation = {
                if (!precise) askPermissions(permissions.location)
                else openCameraWifi(Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            }, launch = ::openCameraWifi, cancel = {
                if (TransferState.wifiHandoff === ap) sendAction(TransferService.ACTION_DISCONNECT)
            })
        }
        AnimatedContent(
            targetState = live,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = {
                val direction = if (targetState == null) -1 else 1
                (fadeIn(tween(230)) + slideInHorizontally(tween(280, easing = OpticalEnter)) { direction * it / 8 }) togetherWith
                    (fadeOut(tween(200)) + slideOutHorizontally(tween(230, easing = OpticalExit)) { -direction * it / 6 })
            },
            label = "liveTransition",
        ) { feed ->
            if (feed != null) LiveScreen(feed) else MainScreens()
        }
    }

    @Composable
    private fun MainScreens() {
        val c = androidx.compose.material3.MaterialTheme.colorScheme
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().paperSurface()) {
            androidx.compose.animation.AnimatedVisibility(
                visible = showConnect || showConnecting || finishingLink,
                modifier = Modifier.fillMaxSize(),
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(280)) +
                    androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(320, easing = OpticalEnter)) { -it / 6 },
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(220)) +
                    androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(230, easing = OpticalExit)) { -it / 6 },
            ) {
                HomeTabs(activeTab, showConnecting || finishingLink, ::openTab) { tab ->
                    when (tab) {
                        AppTab.Camera -> CameraPage()
                        AppTab.Map -> PhotoMapPage()
                        AppTab.Frame -> PhotoFrameTab()
                        AppTab.Settings -> remember { SettingsTab(this@MainActivity) }.Content(
                            appearance, onAppearance = { appearance = it },
                            onPair = {
                                openTab(AppTab.Camera)
                                if (!TransferState.connected && !TransferState.busy) startPairing()
                            },
                        )
                    }
                }
            }
        androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Layer(showError) {
                ErrorScreen(
                    ui = errorUi,
                    onBack = { dismissedError = TransferState.status; onChanged() },
                    onCopy = { copyLog(DebugLog.text().lines().filter { it.isNotBlank() }.takeLast(300).joinToString("\n")) },
                    onRetry = { dismissedError = TransferState.status; connectClicked() },
                    onRepair = { dismissedError = TransferState.status; startPairing() },
                    onLog = { showLog() },
                )
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = showGallery && !finishingLink,
                enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(280)) +
                    androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(320, easing = OpticalEnter)) { it / 5 },
                exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(220)) +
                    androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(230, easing = OpticalExit)) { it / 5 },
            ) {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().paperSurface()) {
                    GalleryTop(galleryTopUi, galleryTopActions)
                    androidx.compose.foundation.layout.Box(Modifier.weight(1f).fillMaxWidth()) {
                        val frames = doneUi.frames
                        val progress = frames?.progress?.collectAsState()?.value
                        val framing = frames != null && progress?.finished == false && !galleryBottomUi.strip
                        val bottom = if (framing && frames != null && progress != null) {
                            galleryBottomUi.copy(strip = true, stripPercent = progress.processed * 100 / frames.total,
                                stripTitle = getString(R.string.frame_progress, progress.processed, frames.total),
                                stripSub = getString(R.string.frame_wait))
                        } else galleryBottomUi
                        val barVisible = bottom.canDownload || bottom.strip
                        GalleryGrid(rows, gridTick, selected.isNotEmpty(), gridActions, gridScrollToken, gridScrollRow, barVisible)
                        if (emptyKind != 0) {
                            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().paperSurface()) {
                                EmptyGallery(
                                    cardEmpty = emptyKind == 2, count = TransferState.objects.size,
                                    onShowAll = {
                                        filter = Filter.ALL
                                        rebuildRows()
                                        updateBottom()
                                        updateChips()
                                    },
                                    onDisconnect = { confirmDisconnect() },
                                )
                            }
                        } else if (emptyText.isNotEmpty()) {
                            androidx.compose.material3.Text(
                                emptyText, Modifier.align(androidx.compose.ui.Alignment.Center).fillMaxWidth().padding(32.dp),
                                color = c.onSurfaceVariant, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                style = type(14, 20),
                            )
                        }
                        androidx.compose.animation.AnimatedVisibility(
                            visible = barVisible, modifier = Modifier.align(androidx.compose.ui.Alignment.BottomCenter),
                            enter = androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(150)) +
                                androidx.compose.animation.slideInVertically(androidx.compose.animation.core.tween(230, easing = OpticalEnter)) { it / 2 },
                            exit = androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(150)) +
                                androidx.compose.animation.slideOutVertically(androidx.compose.animation.core.tween(170, easing = OpticalExit)) { it / 2 },
                        ) {
                            GalleryBottom(
                                bottom, onStrip = { if (framing) doneOpen = true else showDownloads() },
                                onDownload = ::downloadSelected,
                                onDelete = { deleteTarget = selectedPhotosForDelete() },
                                onClear = { clearSelection() },
                            )
                        }
                    }
                }
            }
            // over the gallery: they take the touches, so the cells under them stay quiet
            Layer(showDownload) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().paperSurface().blockTouches()) {
                    DownloadScreen(
                        ui = downloadUi,
                        rowMeta = this@MainActivity::rowMeta,
                        onBack = { hideDownloads() },
                        onCancel = { confirmCancel() },
                        onBackground = { hideDownloads() },
                        keepAwake = keepAwakeState,
                        onKeepAwake = { setKeepAwake(it) },
                    )
                }
            }
            Layer(doneOpen) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().paperSurface().blockTouches()) {
                    DownloadDoneScreen(doneUi, doneActions)
                }
            }
            Layer(dateOpen) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().paperSurface().blockTouches()) {
                    dateSession?.let { session ->
                        DateScreen(
                            session,
                            onApply = { range, label ->
                                closeDate()
                                dateRange = range
                                dateLabel = label
                                rebuildRows()
                                updateBottom()
                                updateChips()
                            },
                            onClose = { closeDate() },
                        )
                    }
                }
            }
            Layer(previewOpen) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black).blockTouches()) {
                    previewUi?.let { ui ->
                        PreviewScreen(
                            ui,
                            onBack = { previewOpen = false },
                            onSelect = {
                                val info = previewInfo ?: return@PreviewScreen false
                                toggle(info)
                                info.handle in selected
                            },
                            onDownload = {
                                val info = previewInfo ?: return@PreviewScreen
                                if (!claimDownloadClick()) return@PreviewScreen
                                previewOpen = false
                                downloadsHidden = false
                                startServiceForeground(TransferService.ACTION_DOWNLOAD) { it.putExtra(TransferService.EXTRA_HANDLES, longArrayOf(info.handle)) }
                            },
                        )
                    }
                }
            }
            Layer(batteryThen != null) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().paperSurface().blockTouches()) {
                    BatteryScreen(onAllow = { batteryAllow() }, onLater = { batteryLater() })
                }
            }
            Layer(permsOpen) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().paperSurface().blockTouches()) {
                    // read again after Android's answers and when coming back from its settings
                    val missing = remember(permTick) { permissions.groups.associateWith { pending(it) } }
                    PermissionsScreen(
                        near = missing[permissions.nearby]?.isEmpty(),
                        notif = missing[permissions.notifications]?.isEmpty(),
                        location = missing[permissions.location].isNullOrEmpty(),
                        photos = missing[permissions.photos].isNullOrEmpty(),
                        limited = Build.VERSION.SDK_INT >= 34 && !granted(Manifest.permission.READ_MEDIA_IMAGES) &&
                            granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
                        onNear = { askPermissions(permissions.nearby) },
                        onLocation = { askPermissions(permissions.location) },
                        onPhotos = { askPermissions(permissions.photos) },
                        onNotif = { askPermissions(permissions.notifications) },
                        onContinue = { finishPermissionSetup(true) },
                        onSkip = { finishPermissionSetup(false) },
                    )
                }
            }
            lowStorage?.let { info ->
                LowStorageDialog(
                    info,
                    onFirst = {
                        lowStorage = null
                        downloadsHidden = false
                        startServiceForeground(TransferService.ACTION_DOWNLOAD) { it.putExtra(TransferService.EXTRA_HANDLES, info.fitHandles) }
                    },
                    onFree = {
                        lowStorage = null
                        try {
                            startActivity(Intent(android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS))
                        } catch (e: android.content.ActivityNotFoundException) {
                            DebugLog.add("此手机无法打开存储设置")
                        }
                    },
                    onCancel = { lowStorage = null },
                )
            }
        }
        // the full-size viewer: over the whole window, system bars included
        viewerHost?.let { (state, actions) -> ViewerScreen(state, actions) }
        cancelInfo?.let { info ->
            CancelSheet(
                info,
                onKeep = { cancelInfo = null },
                onCancel = { cancelInfo = null; sendAction(TransferService.ACTION_CANCEL) },
                onFinishCurrent = { cancelInfo = null; sendAction(TransferService.ACTION_STOP_AFTER) },
            )
        }
        disconnectInfo?.let { info ->
            DisconnectSheet(
                info,
                onStay = { disconnectInfo = null },
                onDisconnect = { disconnectInfo = null; sendAction(TransferService.ACTION_DISCONNECT) },
            )
        }
        AppDialogs(appDialog) { appDialog = null }
        val target = deleteTarget
        if (target != null || deleting || deleteError != null) {
            CameraDeleteDialog(
                target, target?.singleOrNull()?.let { formatDate(it.captureDate) }.orEmpty(),
                deleting, deleteError, deleteDone, deleteTotal,
                onDismiss = { deleteTarget = null; deleteError = null },
                onConfirm = {
                    deleteTarget = null
                    val request = TransferState.deletePhotos
                    if (target != null && target == selectedPhotosForDelete() && request != null) {
                        request(target)
                        deleting = TransferState.deleting
                        deleteDone = TransferState.deleteDone
                        deleteTotal = TransferState.deleteTotal
                    } else {
                        deleteDone = 0
                        deleteTotal = 0
                        deleteError = DeleteResult.STALE
                    }
                },
            )
        }
        if (dimmed) DimScreen(downloadUi) { wake() }
        }
    }

    private fun clearSelection() {
        selected.clear()
        refreshVisibleRows(animate = true)
        updateBottom()
    }

    private fun confirmDisconnect() {
        val st = TransferState
        val downloading = st.busy && st.progressName.isNotEmpty()
        if (!downloading) {
            val min = ((System.currentTimeMillis() - connectedAtMs) / 60_000).coerceAtLeast(0)
            val usb = st.connectionLabel == "USB"
            disconnectInfo = DisconnectInfo(
                camera = st.cameraName.ifEmpty { getString(R.string.camera_lower) },
                since = (if (connectedAtMs == 0L) getString(R.string.since_connected) else if (min < 1) getString(R.string.since_under_minute)
                else getString(R.string.since_min, min)) + " · " + (if (usb) "USB" else "Wi‑Fi"),
                usb = usb,
            )
            return
        }
        appDialog = AppDialog.Confirm(
            title = getString(if (downloading) R.string.dlg_stop_title else R.string.dlg_disconnect_title),
            message = if (downloading) getString(R.string.dlg_stop_body, (st.batchCount - st.batchIndex + 1).coerceAtLeast(1))
            else getString(R.string.dlg_disconnect_body),
            confirm = getString(if (downloading) R.string.dlg_stop else R.string.disconnect),
            dismiss = getString(if (downloading) R.string.continue_ else R.string.dlg_stay),
            onConfirm = { sendAction(if (downloading) TransferService.ACTION_CANCEL else TransferService.ACTION_DISCONNECT) },
        )
    }

    /** "Annulla" on the download screen: asked first, a long batch is easy to stop by mistake. */
    private fun confirmCancel() {
        val st = TransferState
        if (!(st.busy && st.progressName.isNotEmpty())) return
        val pct = if (st.progressTotal > 0) (st.progressDone * 100 / st.progressTotal).toInt().coerceIn(0, 99) else 0
        cancelInfo = CancelInfo(
            doneFiles = (st.batchIndex - 1).coerceAtLeast(0),
            doneSize = formatSize(st.batchBytesDone),
            current = st.progressName,
            currentPercent = pct,
            currentSize = getString(R.string.x_of_y, formatSize(st.progressDone), formatSize(st.progressTotal)),
            queued = (st.batchCount - st.batchIndex).coerceAtLeast(0),
        )
    }

    private fun connectClicked() {
        if (useWifi && askBatteryExemption { connectClicked() }) return
        liveAfterConnect = liveChosen && useWifi && !inCache
        if (useWifi) startBle(TransferService.ACTION_CONNECT_BLE) else connectUsbClicked()
    }

    /** Pair (again) a camera: keep a chosen 图传 request, so pairing ends in the live view and not the gallery. */
    private fun startPairing() {
        if (TransferState.busy || TransferState.connected) return
        liveAfterConnect = liveChosen && useWifi && !inCache
        startBle(TransferService.ACTION_PAIR_BLE)
    }

    /**
     * Once: with the screen off the camera's Wi-Fi went down twice about 18 s later (3 Nov), and the phone did
     * not bring it back until the screen was on. Excluding the app from battery optimisation may help; whether
     * it does is not known yet, so the text does not promise it. True if the dialog was shown ({@code then}
     * runs after it).
     */
    private fun askBatteryExemption(then: () -> Unit): Boolean {
        val prefs = getSharedPreferences("fuji", MODE_PRIVATE)
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName) || prefs.getBoolean("batteryAsked", false)) return false
        prefs.edit().putBoolean("batteryAsked", true).apply()
        batteryThen = then
        return true
    }

    /** "Consenti" on the battery screen: Android's own confirmation, then whatever was waiting. */
    private fun batteryAllow() {
        val then = batteryThen ?: {}
        batteryThen = null
        try {
            @android.annotation.SuppressLint("BatteryLife")
            val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:$packageName"))
            startActivity(i)
        } catch (e: android.content.ActivityNotFoundException) {
            DebugLog.add("此手机不支持申请忽略电池优化")
        }
        then()
    }

    private fun batteryLater() {
        val then = batteryThen ?: {}
        batteryThen = null
        then()
    }

    override fun onChanged() {
        val st = TransferState
        wifiHandoff = st.wifiHandoff
        if (st.busy || st.connected || st.statusIsError) usbDiscovery.reset()
        if (wasConnected && !st.connected && st.connectionLabel == "USB") {
            viewer?.close()
            previewOpen = false
            previewInfo = null
            previewUi = null
            selected.clear()
            connectUi = connectUi.copy(usbStatus = getString(R.string.usb_none))
        }
        deleting = st.deleting
        deleteDone = st.deleteDone
        deleteTotal = st.deleteTotal
        if (!st.connected || st.busy || st.listing) deleteTarget = null
        st.deleteResult.getAndSet(null)?.let { result ->
            cacheKey = null
            if (result == DeleteResult.DELETED) {
                android.widget.Toast.makeText(this, getString(R.string.camera_delete_done, deleteDone, deleteTotal), android.widget.Toast.LENGTH_SHORT).show()
            } else deleteError = result
        }
        if (activeTab == AppTab.Map && st.connected != wasConnected) activeTab = AppTab.Camera
        viewer?.update()
        if (st.connected && !wasConnected) resetGalleryFilters()

        // new data from the service
        if (st.doneVersion != doneVersion) { // re-read the marks only when a download added one
            doneVersion = st.doneVersion
            done = doneSet()
            viewer?.paintSelect()
        }
        if (cacheBrowse && st.connected) {
            // the camera's own list takes over from the saved one: what was chosen there stays chosen
            val chosen = cache.orEmpty().filter { it.handle in selected }.map { key(it) }
            pendingSelKeys = pendingSelKeys.orEmpty() + chosen
            selected.clear()
            cacheBrowse = false
        }
        pendingSelKeys?.let { keys ->
            val hit = st.objects.filter { key(it) in keys }
            hit.forEach { selected.add(it.handle) }
            pendingSelKeys = (keys - hit.map { key(it) }.toSet()).takeIf { it.isNotEmpty() && (st.listing || st.busy) }
        }
        val list = shownList
        if (list !== shownObjects) {
            // a RAF gets the thumbnail of its JPG/HEIF (same picture, cheaper to fetch)
            val images = HashMap<String, ObjectInfo>()
            for (o in list) if (!o.filename.endsWith(".RAF", ignoreCase = true) && kindOf(o) == Kind.PHOTO) {
                images[Thumbs.key(o)] = o
            }
            Thumbs.sibling = { raf -> images[Thumbs.key(raf)] }
            shownObjects = list
            // the list grows while the camera is still being read: keep what the user already selected
            val present = list.mapTo(HashSet()) { it.handle }
            selected.retainAll(present)
            rebuildRows()
        } else if (lastBusy && !st.busy) {
            // batch finished: files just downloaded are no longer selected
            selected.removeAll(st.objects.filter { key(it) in done }.map { it.handle }.toSet())
            rebuildRows()
        } else {
            refreshVisibleRows(animate = false) // progress ticks: only what is on screen, no full rebind
        }
        val ended = st.lastBatch?.takeIf { it.id != seenBatchId }
        if (ended != null && !st.busy) {
            seenBatchId = ended.id
            onBatchEnded(ended, wasVisible = showDownload)
        }
        lastBusy = st.busy
        if (st.connected && !wasConnected) {
            connectedAtMs = System.currentTimeMillis()
            getSharedPreferences("fuji", MODE_PRIVATE).edit()
                .putLong("lastSessionAt", connectedAtMs).putInt("lastSessionSaved", 0).apply()
        }
        if (!st.connected && wasConnected) cacheKey = null // the list saved at this connection is newer: read it again
        wasConnected = st.connected
        resumeStepCheck()

        // which screen
        if (st.busy) dismissedError = null // a new attempt: its error, if any, must be shown
        val downloading = st.busy && st.progressName.isNotEmpty()
        val preparingLive = liveAfterConnect && st.connected && st.listing
        val connecting = ((st.busy || usbDiscovery.pending()) && !st.connected) || preparingLive
        val failed = !st.connected && !st.busy && st.statusIsError && st.status != dismissedError
        trackSteps(connecting)
        if (failed) cacheBrowse = false // the error screen says why
        val browsing = inCache
        if (!st.connected) {
            homeWhileLinked = false
            finishingLink = false
        } else if (showConnecting && !liveAfterConnect) {
            finishingLink = true
            window.decorView.postDelayed({ finishingLink = false }, 520L)
        }
        if (failed || st.connectionLabel == "USB" && st.connected) {
            liveAfterConnect = false
            if (st.connected) liveChosen = false
        }
        if (liveAfterConnect && st.connected) {
            homeWhileLinked = !preparingLive
            if (!st.busy && !st.listing) {
                liveAfterConnect = false
                LiveFeed.start?.invoke()
            }
        }
        showConnect = homeWhileLinked || (!st.connected && !connecting && !failed && !browsing)
        showConnecting = connecting && !browsing
        if (showConnecting) activeTab = AppTab.Camera
        showError = failed
        showGallery = (st.connected && !homeWhileLinked && !preparingLive) || browsing
        if (!downloading) downloadsHidden = false
        showDownload = downloading && !downloadsHidden
        galleryBottomUi = galleryBottomUi.copy(strip = downloading && downloadsHidden && st.connected)
        if (downloading && downloadsHidden) updateStrip()

        updateConnect()
        if (connecting) updateConnecting()
        if (failed) updateError()
        if (st.connected) updateGalleryHeader() else if (browsing) updateCacheHeader()
        updateChips()
        updateBottom()
        if (downloading) updateDownload() else {
            lastT = 0L
            speed = 0.0
        }
        applyAwake(downloading)
    }

    // ------------------------------------------------------------------ connect screen

    // Mode selection only changes presentation. Leave the current gallery and service state alone.
    private fun selectTransport(wifi: Boolean) {
        if (wifi == useWifi) return
        if (!wifi) {
            liveChosen = false
            liveAfterConnect = false
        }
        useWifi = wifi
        connectUi = connectUi.copy(useWifi = wifi)
        if (!wifi) refreshUsbLabel()
    }

    private var readingUsbLabel = false
    private fun refreshUsbLabel() {
        if (readingUsbLabel) return
        readingUsbLabel = true
        lifecycleScope.launch {
            try {
                val label = withContext(Dispatchers.IO) {
                    val cam = runCatching {
                        getSystemService(UsbManager::class.java)?.let(UsbCamera::findDevice)
                    }.getOrNull()
                    if (cam == null) getString(R.string.usb_none)
                    else getString(R.string.usb_connected, runCatching { cam.productName }.getOrNull() ?: getString(R.string.camera_usb))
                }
                if (!useWifi) connectUi = connectUi.copy(usbStatus = label)
            } finally { readingUsbLabel = false }
        }
    }

    private fun updateConnect() {
        val st = TransferState
        if (!useWifi && showConnect) refreshUsbLabel()
        val usbStatus = connectUi.usbStatus
        val paired = pairing()
        val prefs = getSharedPreferences("fuji", MODE_PRIVATE)
        val lastAt = prefs.getLong("lastSessionAt", 0L)
        val lastSaved = prefs.getInt("lastSessionSaved", 0)
        connectUi = ConnectUi(
            useWifi = useWifi,
            canConnect = !st.connected && !st.busy && !usbDiscovery.pending(),
            cameraName = st.cameraName.takeIf { st.connected && it.isNotBlank() } ?: paired?.name?.ifEmpty { "Fujifilm" } ?: "Fujifilm",
            pairTag = getString(if (paired != null) R.string.paired else R.string.use_xapp_pairing),
            hint = if (paired != null) "" else getString(R.string.pair_hint),
            paired = paired != null,
            // only what the app knows: its own link to the camera's network, not the camera's radio
            wifiTag = when {
                st.connected && st.connectionLabel != "USB" -> getString(R.string.wifi_joined)
                st.busy -> getString(R.string.wifi_starting)
                else -> getString(R.string.wifi_not_joined)
            },
            wifiOn = st.connected && st.connectionLabel != "USB",
            lastWhen = if (lastAt > 0) whenLabel(lastAt) else "",
            lastText = if (lastAt <= 0) "" else (if (lastSaved == 0) getString(R.string.last_none)
            else resources.getQuantityString(R.plurals.last_saved, lastSaved, lastSaved)),
            cachedCount = if (!inCache && paired != null && !st.busy) savedListing()?.size ?: 0 else 0,
            manualOpen = manualOpen,
            usbStatus = usbStatus,
        )
    }

    // ------------------------------------------------------------------ connecting screen

    private fun updateConnecting() {
        val st = TransferState
        val usb = st.connectionLabel == "USB"
        val step = st.connectStep.coerceIn(0, 3)
        val t = typicalTimes()
        val saved = if (usb) null else savedListing()
        connectingUi = ConnectingUi(
            disconnecting = st.disconnecting,
            usb = usb,
            step = step,
            title = when {
                st.disconnecting -> getString(R.string.st_disconnecting)
                liveAfterConnect && st.connected && st.listing ->
                    getString(R.string.live_wait_gallery, st.listDone, st.listTotal)
                liveAfterConnect && st.connected -> getString(R.string.live_starting)
                usb -> getString(R.string.cg_usb)
                step == 0 -> getString(R.string.cg_search)
                step == 1 -> getString(R.string.cg_wifi)
                step == 2 -> st.status.ifBlank { getString(R.string.cg_join) }
                else -> st.status.ifBlank { getString(R.string.st_listing) }
            },
            icon = when {
                usb -> R.drawable.ic_usb
                step == 0 -> R.drawable.ic_bluetooth
                step <= 2 -> R.drawable.ic_wifi
                else -> R.drawable.ic_photos
            },
            startedAt = attemptStart,
            stepStartedAt = stepStart,
            took = stepTook.toList(),
            typical = if (usb) listOf(null, null, null, null) else t.perStep,
            typicalTotal = if (usb) "" else t.label,
            typicalMax = if (usb) 0 else t.max,
            hasCache = !saved.isNullOrEmpty(),
        )
    }

    /** Notes when each step of the attempt in progress starts and ends; a full Bluetooth connection is remembered. */
    private fun trackSteps(connecting: Boolean) {
        val st = TransferState
        val now = System.currentTimeMillis()
        if (connecting && !wasConnecting) {
            attemptStart = now
            stepStart = now
            lastStep = st.connectStep
            stepTook.fill(null)
            stepEndedAt.fill(null)
            failedStep = -1
        }
        if (connecting && st.connectStep != lastStep) {
            // a step skipped (manual Wi-Fi starts at 2) has no time of its own
            if (st.connectStep > lastStep && lastStep >= 0) {
                stepTook[lastStep] = now - stepStart
                stepEndedAt[lastStep] = now
            }
            lastStep = st.connectStep
            stepStart = now
        }
        if (wasConnecting && !connecting) {
            if (st.connected) {
                if (lastStep == 3) {
                    stepTook[3] = now - stepStart
                    stepEndedAt[3] = now
                }
                if (st.connectionLabel != "USB" && stepTook.all { it != null }) saveTimes(stepTook.map { it!! })
                failedStep = -1
            } else {
                failedStep = lastStep
                failedAt = now
            }
        }
        wasConnecting = connecting
    }

    private class Typical(val perStep: List<Long?>, val label: String, val max: Long)

    /** The last five Bluetooth connections, step by step (ms). */
    private fun pastTimes(): List<List<Long>> =
        (getSharedPreferences("fuji", MODE_PRIVATE).getString("connectTimes", "") ?: "").lines()
            .mapNotNull { line -> line.split(',').mapNotNull { it.toLongOrNull() }.takeIf { it.size == 4 } }

    private fun saveTimes(t: List<Long>) {
        val lines = (pastTimes() + listOf(t)).takeLast(5).joinToString("\n") { it.joinToString(",") }
        getSharedPreferences("fuji", MODE_PRIVATE).edit().putString("connectTimes", lines).apply()
    }

    /** What the last connections took: the median of each step, the range of the totals. Nothing before the first. */
    private fun typicalTimes(): Typical {
        val past = pastTimes()
        if (past.isEmpty()) return Typical(listOf(null, null, null, null), "", 0)
        val per = (0 until 4).map { k -> past.map { it[k] }.sorted()[past.size / 2] }
        val totals = past.map { it.sum() / 1000 }
        val lo = totals.min()
        val hi = totals.max()
        val label = when {
            past.size == 1 -> getString(R.string.typ_last, hi)
            lo == hi -> getString(R.string.typ_usually, hi)
            else -> getString(R.string.typ_range, lo, hi)
        }
        return Typical(per, label, hi * 1000)
    }

    // ------------------------------------------------------------------ error screen

    private fun updateError() {
        errorUi = errorUiFor(
            this, TransferState.errorDetail.ifEmpty { TransferState.status },
            DebugLog.text().lines().filter { it.isNotBlank() }.takeLast(6).joinToString("\n")
                .ifEmpty { getString(R.string.log_empty_short) },
        ).copy(events = connectEvents())
    }

    /** "Cosa è successo": the steps this attempt got through, with their time of day, then the one it stopped at. */
    private fun connectEvents(): List<ConnectEvent> {
        val k = failedStep
        if (k < 0 || TransferState.connectionLabel == "USB") return emptyList()
        val fmt = java.text.SimpleDateFormat("HH:mm:ss", resources.configuration.locales[0])
        val name = TransferState.cameraName.takeIf { it.isNotEmpty() && it != getString(R.string.camera_label) } ?: getString(R.string.the_camera)
        val ok = listOf(
            getString(R.string.ev_bluetooth, name),
            getString(R.string.step_camera_wifi_done),
            getString(R.string.ev_joined),
        )
        val failed = listOf(
            getString(R.string.ev_fail_bluetooth),
            getString(R.string.ev_fail_wifi),
            getString(R.string.ev_fail_join),
            getString(R.string.ev_fail_session),
        )
        val out = ArrayList<ConnectEvent>()
        for (i in 0 until k.coerceAtMost(3)) {
            val at = stepEndedAt[i] ?: continue
            out.add(ConnectEvent(true, ok[i], fmt.format(java.util.Date(at))))
        }
        out.add(ConnectEvent(false, failed[k.coerceIn(0, 3)], fmt.format(java.util.Date(failedAt))))
        return out
    }

    // ------------------------------------------------------------------ gallery

    private fun updateGalleryHeader() {
        val st = TransferState
        val count = if (cardFilter == 0 && st.listing && st.listTotal > 0) st.listTotal else shownList.size
        val (label, done, total) = when {
            st.listing && st.listTotal > 0 -> Triple(getString(R.string.work_listing), st.listDone, st.listTotal)
            st.metaScanning && !st.busy && !st.deleting -> Triple(getString(R.string.work_metadata), st.metaDone, st.metaTotal)
            else -> Triple("", 0, 0)
        }
        val transient = !st.statusIsError && !st.statusSteady
        galleryTopUi = galleryTopUi.copy(
            cardCount = st.cardCount,
            cardFilter = cardFilter,
            cached = false,
            link = null,
            title = galleryModel(st.cameraName),
            info = st.connectionLabel + " · " + resources.getQuantityString(R.plurals.n_files, count, formatCount(count)),
            banner = if (st.statusIsError) st.status + "\n\n" + getString(R.string.banner_tap_log) else "",
            working = total > 0,
            workLabel = label,
            workCount = if (total > 0) getString(R.string.x_of_y, formatCount(done), formatCount(total)) else "",
            workProgress = if (total > 0) (done * 1000L / total).toInt().coerceIn(0, 1000) else 0,
            subtitle = if (transient && st.status.isNotBlank()) st.status else "",
        )
    }

    private fun rebuildRows() {
        val all = shownList
        files = all.filter { matches(it) }.let { if (oldestFirst) it.asReversed() else it }
        val out = ArrayList<GridRow>()
        val st = TransferState
        val skeleton = cardFilter == 0 && st.listing && st.dayGroups.isNotEmpty() && dateRange == null && filter == Filter.ALL
        if (skeleton) {
            // every day of the card at once, like XApp: files read so far, grey cells for the others
            val shownByDay = files.groupBy { it.captureDate.take(8) }
            val allByDay = all.groupingBy { it.captureDate.take(8) }.eachCount()
            val known = HashSet<String>()
            for (g in if (oldestFirst) st.dayGroups.asReversed() else st.dayGroups) {
                known.add(g.day)
                val present = shownByDay[g.day].orEmpty()
                val unread = st.unreadByDay
                val ghosts = unread?.get(g.day) ?: (g.count - (allByDay[g.day] ?: 0)).coerceAtLeast(0)
                if (present.isEmpty() && ghosts == 0) continue
                // with handles, the count is what this day really holds (files read with its date + still to read)
                val count = if (unread != null) (allByDay[g.day] ?: 0) + ghosts else g.count
                out.add(GridRow.Header(dayLabel(g.day), photosLabel(count), present))
                var k = 0
                var left = ghosts
                while (k < present.size || left > 0) {
                    val cells = present.subList(k, minOf(k + 3, present.size))
                    val g3 = minOf(3 - cells.size, left)
                    out.add(GridRow.Tiles(cells, g3, g.day))
                    k += cells.size
                    left -= g3
                }
            }
            for ((day, group) in shownByDay) if (day !in known) { // a day 0x9053 did not report (shot just now)
                out.add(GridRow.Header(dayLabel(day), photosLabel(group.size), group))
                for (k in group.indices step 3) out.add(GridRow.Tiles(group.subList(k, minOf(k + 3, group.size))))
            }
        }
        var i = if (skeleton) files.size else 0
        while (i < files.size) {
            val day = files[i].captureDate.take(8)
            var j = i
            while (j < files.size && files[j].captureDate.take(8) == day) j++
            val group = files.subList(i, j)
            val doneCount = group.count { key(it) in done }
            val sub = listOfNotNull(
                photosLabel(group.size),
                if (doneCount > 0) getString(R.string.n_on_phone, doneCount) else null,
            ).joinToString(" · ")
            out.add(GridRow.Header(dayLabel(day), sub, group))
            for (k in group.indices step 3) out.add(GridRow.Tiles(group.subList(k, minOf(k + 3, group.size))))
            i = j
        }
        rows = out
        flatTiles = out.filterIsInstance<GridRow.Tiles>().flatMap { it.items }
        flatIndex = flatTiles.withIndex().associate { it.value.handle to it.index }
        emptyKind = when {
            !(files.isEmpty() && TransferState.connected) -> 0
            all.isEmpty() && !TransferState.listing -> 2
            else -> 0
        }
        emptyText = if (!(files.isEmpty() && TransferState.connected)) "" else when {
            all.isEmpty() -> getString(R.string.empty_none)
            dateRange != null -> getString(R.string.empty_filters)
            else -> getString(R.string.empty_category)
        }
    }

    private fun toggle(i: ObjectInfo) {
        if (!selected.remove(i.handle)) selected.add(i.handle)
        refreshVisibleRows(animate = true)
        updateBottom()
        viewer?.paintSelect()
    }

    private fun matches(o: ObjectInfo): Boolean =
        (dateRange?.let { (a, b) -> o.captureDate.take(8) in a..b } ?: true) && matchesKind(o)

    private fun isJpg(o: ObjectInfo) = o.filename.endsWith(".jpg", true) || o.filename.endsWith(".jpeg", true)

    private fun matchesKind(o: ObjectInfo): Boolean = when (filter) {
        Filter.ALL -> true
        Filter.JPG -> isJpg(o)
        Filter.RAW -> kindOf(o) == Kind.RAW
        Filter.VIDEO -> kindOf(o) == Kind.VIDEO
    }

    private fun clearDate() {
        dateRange = null
        dateLabel = ""
        window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
        rebuildRows()
        updateBottom()
        updateChips()
    }

    private fun resetGalleryFilters() {
        filter = Filter.ALL
        oldestFirst = false
        dateRange = null
        dateLabel = ""
    }

    private var countedItems: List<ObjectInfo>? = null
    private var chipCounts: Map<Filter, Int> = emptyMap()

    private fun updateChips() {
        val all = shownList
        if (all !== countedItems) {
            countedItems = all
            chipCounts = mapOf(
                Filter.ALL to all.size,
                Filter.JPG to all.count(::isJpg),
                Filter.RAW to all.count { kindOf(it) == Kind.RAW },
                Filter.VIDEO to all.count { kindOf(it) == Kind.VIDEO },
            )
        }
        val counts = chipCounts
        val names = mapOf(
            Filter.ALL to getString(R.string.chip_all), Filter.JPG to "JPG",
            Filter.RAW to "RAW", Filter.VIDEO to getString(R.string.chip_video),
        )
        galleryTopUi = galleryTopUi.copy(
            cardFilter = cardFilter,
            dated = dateRange != null,
            dateLabel = dateLabel,
            oldest = oldestFirst,
            chips = Filter.values().map { f -> ChipUi(names.getValue(f), f == filter, formatCount(counts[f] ?: 0)) },
        )
    }

    private fun selectedPhotosForDelete(): List<ObjectInfo>? {
        val st = TransferState
        if (!showGallery || inCache || !st.connected || st.busy || st.listing || st.deleting ||
            downloadClickLocked || selected.isEmpty() || st.deletePhotos == null || st.connectionLabel != "USB") return null
        return files.filter { it.handle in selected }.takeIf { photos ->
            photos.size == selected.size && photos.all { it.usbSlot > 0 && it.isDeletablePhoto }
        }
    }

    private fun updateBottom() {
        val st = TransferState
        val selObjs = shownList.filter { it.handle in selected }
        val later = inCache
        val bytes = selObjs.sumOf { if (it.sizeOverflow()) 0L else it.size }
        // chosen files that the current filters hide are still downloaded: say so
        val shown = files.mapTo(HashSet()) { it.handle }
        val hidden = selObjs.count { it.handle !in shown }
        val hiddenNote = if (hidden > 0) " · " + getString(R.string.hidden_by_filters, hidden) else ""
        galleryBottomUi = galleryBottomUi.copy(
            selTitle = if (selObjs.isEmpty()) getString(R.string.sel_none)
            else resources.getQuantityString(R.plurals.sel_n, selObjs.size, selObjs.size),
            selInfo = when {
                selObjs.isEmpty() -> getString(if (later) R.string.sel_tap_later else R.string.sel_hold)
                later && st.busy -> getString(R.string.sel_when_ready)
                later -> getString(R.string.sel_when_connected)
                !st.sizesKnown -> getString(R.string.sel_sizes_later) + hiddenNote
                else -> formatSize(bytes) + hiddenNote
            },
            canDownload = selObjs.isNotEmpty() && (st.connected || later), // during a batch the new one waits in the queue
            canDelete = selectedPhotosForDelete() != null,
            later = later,
            hint = if (selObjs.isNotEmpty() && selObjs.size < 3 && !dragUsed) getString(R.string.drag_hint) else "",
        )
        galleryTopUi = galleryTopUi.copy(allSelected = files.isNotEmpty() && files.all { it.handle in selected })
    }

    // ------------------------------------------------------------------ download screen

    private fun updateDownload() {
        val st = TransferState
        val (doneBytes, total) = st.batchEstimate() // sizes of queued files estimated in gallery mode
        val now = SystemClock.elapsedRealtime()
        if (lastT == 0L || doneBytes < lastBytes) {
            lastT = now
            lastBytes = doneBytes
            speed = 0.0
        } else if (now - lastT >= 700) {
            val inst = (doneBytes - lastBytes) * 1000.0 / (now - lastT)
            speed = if (speed == 0.0) inst else speed * 0.7 + inst * 0.3
            lastT = now
            lastBytes = doneBytes
        }
        val eta = if (speed > 1.0 && total > doneBytes)
            formatDuration(kotlin.math.ceil((total - doneBytes) / speed).toLong())
        else getString(R.string.sky_calc)
        val finished = (st.batchIndex - 1).coerceAtLeast(0)
        val queued = (st.batchCount - st.batchIndex).coerceAtLeast(0)
        downloadUi = downloadUi.copy(
            batch = st.batch,
            batchIndex = st.batchIndex,
            title = getString(R.string.n_of_m, st.batchIndex, st.batchCount),
            bytes = getString(if (st.sizesKnown) R.string.x_of_y else R.string.x_of_about_y, formatSize(doneBytes), formatSize(total)),
            progress = batchProgress(),
            speed = if (speed > 1.0) formatSize(speed.toLong()) + "/s" else "…",
            eta = eta,
            retryNote = st.retryNote,
            counts = getString(R.string.dl_counts, finished, queued),
            currentDone = st.progressDone,
            currentTotal = st.progressTotal,
        )
    }

    // ------------------------------------------------------------------ preview

    /** The file of the open preview. */
    private var previewInfo: ObjectInfo? = null

    private fun showPreview(info: ObjectInfo) {
        previewInfo = info
        previewUi = PreviewUi(info.filename, formatDate(info.captureDate), Thumbs.get(info), detailsUi(info))
        previewOpen = true
    }

    /** What the details sheet shows for a file. */
    private fun detailsUi(info: ObjectInfo): DetailsUi {
        return DetailsUi(
            title = info.filename,
            format = info.filename.substringAfterLast('.', "").uppercase(Locale.ROOT),
            date = formatDate(info.captureDate).ifEmpty { "—" },
            dims = if (info.width > 0 && info.height > 0) "${info.width} × ${info.height}" else "—",
            size = when {
                !TransferState.sizesKnown -> "—"
                info.sizeOverflow() -> "≥ 4 GB"
                else -> formatSize(info.size)
            },
            done = getString(if (key(info) in done) R.string.already_downloaded else R.string.not_downloaded),
            canDownload = TransferState.connected,
            selected = info.handle in selected,
            megapixels = if (info.width > 0 && info.height > 0) "${(info.width * info.height + 500_000) / 1_000_000} MP" else "",
            kind = info.filename.substringAfterLast('.', "").uppercase(Locale.ROOT),
            slot = getString(R.string.sky_card, info.cardSlot()),
            onPhone = key(info) in done,
        )
    }

    // ------------------------------------------------------------------ viewer (tap on a photo)

    private var viewer: Viewer? = null

    /** Decodes for the side pages, one at a time: the neighbours never compete with the photo on screen. */
    private val sideDecoder = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * Full-screen viewer on the tapped file, swiping through the files of the gallery as shown. Photos
     * open from a quick preview (the camera's size-S copy, or the JPEG inside a RAF), kept on disk so they open
     * at once next time, also offline; "Originale" fetches the full photo. Videos, and files without a preview,
     * are fetched whole as before.
     */
    private fun openViewer(info: ObjectInfo) = openViewer(info, files)

    private fun openViewer(info: ObjectInfo, source: List<ObjectInfo>) {
        var items = source
        var index = items.indexOfFirst { it.handle == info.handle }
        if (index < 0) {
            items = listOf(info)
            index = 0
        }
        if (!TransferState.connected && Previews.get(info) == null) {
            showPreview(info) // nothing to fetch from: show what we have
            return
        }
        viewer?.close()
        viewer = Viewer(items, index).also { it.open() }
    }

    /**
     * Three pages that slide together (ViewerScreen): the open file in the middle, zoomable or playing, its
     * neighbours on the sides already drawn, so a swipe shows the next picture coming in. The strip of thumbnails
     * at the bottom follows and opens a file with a tap; a tap on the picture hides or shows the bars.
     */
    private inner class Viewer(val items: List<ObjectInfo>, var index: Int) {
        /** The viewer is a layer of AppRoot (viewerHost) while this is true. */
        var showing = false
        /** Everything the viewer screen draws (Compose: ViewerScreen); the code below keeps it up to date. */
        val ui = ViewerState()
        var topUi: ViewerTopUi
            get() = ui.top
            set(v) { ui.top = v }
        var loadUi: ViewerLoadUi
            get() = ui.load
            set(v) { ui.load = v }
        var player: androidx.media3.exoplayer.ExoPlayer? = null
        private val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val info: ObjectInfo get() = items[index]
        /** The last video that failed to play ("Prova lo stesso" plays it again with FFmpeg first). */
        var lastVideo: java.io.File? = null

        fun retryVideo() {
            val f = lastVideo ?: return
            loadUi = loadUi.copy(videoWhat = "", videoWhy = "", status = getString(R.string.vw_retry_sw))
            playVideo(f, ffmpegFirst = true)
        }
        /** What the current file shows: 0 nothing, 1 its thumbnail, 2 the quick preview, 3 the original. */
        var level = 0
        /** The original of the current file was asked of the service (ACTION_VIEW). */
        var waitingOriginal = false
        var decoding = false
        /** Bumped when the file changes: a decode that finishes later for the previous one is dropped. */
        var token = 0
        /** Bars shown (a tap on the picture hides them). */
        var chrome: Boolean
            get() = ui.chrome
            set(v) { ui.chrome = v }
        /** Quick previews decoded for the pages, upright, at most 2048 px: neighbours slide in already sharp. */
        val pictures = object : android.util.LruCache<Long, android.graphics.Bitmap>(48 * 1024 * 1024) {
            override fun sizeOf(key: Long, value: android.graphics.Bitmap) = value.byteCount
        }
        val sideLoading = HashSet<Long>()
        /** Which file each side page shows (index into items). */
        var prevFor = -1
        var nextFor = -1
        /** Direction of the last move (+1 forward): the one neighbour prepared ahead is on that side. */
        var lastDir = 1
        private val askLater = Runnable { askPreviewsNow() }

        fun open() {
            ui.items = items
            ui.index = index
            ui.origin = tileBounds(info.handle) // the picture grows out of this grid cell
            val actions = ViewerActions(
                onBack = { requestClose() },
                onHd = { fetchOriginal() },
                onSelect = {
                    window.decorView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    toggle(info)
                    paintSelect()
                },
                onDetailsSelect = {
                    toggle(info)
                    paintSelect()
                    info.handle in selected
                },
                onDownload = {
                    if (claimDownloadClick()) {
                        downloadsHidden = false
                        startServiceForeground(TransferService.ACTION_DOWNLOAD) { it.putExtra(TransferService.EXTRA_HANDLES, longArrayOf(info.handle)) }
                    }
                },
                onPlay = {
                    ui.playVisible = false
                    fetchOriginal()
                },
                onTap = { toggleChrome() },
                onSettled = { settled(it) },
                onJump = { jump(it) },
                // the closing animation is over
                onDismiss = { close() },
                originFor = { i -> items.getOrNull(i)?.let { tileBounds(it.handle) } },
                ensureVisible = { i -> items.getOrNull(i)?.let { scrollGridTo(it) } },
                onVideoRetry = { retryVideo() },
                onVideoDownload = {
                    if (claimDownloadClick()) {
                        loadUi = loadUi.copy(videoCanDownload = false)
                        downloadsHidden = false
                        startServiceForeground(TransferService.ACTION_DOWNLOAD) { it.putExtra(TransferService.EXTRA_HANDLES, longArrayOf(info.handle)) }
                    }
                },
            )
            showing = true
            viewerHost = ui to actions
            showItem(null)
            bindSide(-1)
            bindSide(1)
        }

        /** Back button or arrow: the screen closes with its animation and calls onDismiss. */
        fun requestClose() {
            ui.closeToken++
        }

        /** The pager settled on a neighbour: the pictures move one page over, nothing changes on screen. */
        private fun settled(dir: Int) {
            val shown = ui.cur
            val incoming = if (dir > 0) ui.next else ui.prev
            leave()
            lastDir = dir
            index += dir
            ui.index = index
            showItem(incoming)
            if (shown != null) {
                setSide(-dir, shown) // the file just left, as it was on screen
                if (dir > 0) prevFor = index - 1 else nextFor = index + 1
            } else {
                bindSide(-dir)
            }
            bindSide(dir)
        }

        /** A tap on the strip. */
        private fun jump(i: Int) {
            if (i == index || i !in items.indices) return
            leave()
            lastDir = if (i > index) 1 else -1
            index = i
            ui.index = index
            showItem(null)
            bindSide(-1)
            bindSide(1)
        }

        private fun leave() {
            token++
            decoding = false
            player?.release()
            player = null
            ui.player = null
            if (waitingOriginal) sendAction(TransferService.ACTION_VIEW_CANCEL)
            waitingOriginal = false
            level = 0
            ui.playVisible = false
            ui.controllerShown = false // a video's controls may have hidden the strip
        }

        /** Side page {@code dir} (-1 previous, +1 next): the best picture there is now, a sharper one when ready. */
        private fun bindSide(dir: Int) {
            val idx = index + dir
            if (dir < 0) prevFor = idx else nextFor = idx
            val item = items.getOrNull(idx)
            if (item == null) {
                setSide(dir, null)
                return
            }
            setSide(dir, pictures.get(item.handle) ?: uprightThumb(item))
            loadSharp(item, dir, idx)
        }

        /** The picture of side page [dir] (-1 previous, +1 next). */
        private fun setSide(dir: Int, b: android.graphics.Bitmap?) {
            if (dir < 0) ui.prev = b else ui.next = b
        }

        /** The quick preview of a side file, decoded in the background, if it is on disk and not decoded yet. */
        private fun loadSharp(item: ObjectInfo, dir: Int, idx: Int) {
            if (!Previews.applies(item) || pictures.get(item.handle) != null || item.handle in sideLoading) return
            val f = Previews.get(item) ?: return
            sideLoading.add(item.handle)
            sideDecoder.execute {
                val bmp = decodePicture(f, 2048, item)
                runOnUiThread {
                    sideLoading.remove(item.handle)
                    if (bmp == null || !showing) return@runOnUiThread
                    pictures.put(item.handle, bmp)
                    if ((if (dir < 0) prevFor else nextFor) == idx) setSide(dir, bmp)
                }
            }
        }

        /**
         * The thumbnail, if it can be shown full size: a photo's thumbnail carries no EXIF, so until its
         * orientation is known (preview, background scan) it may be sideways and would turn when the preview
         * lands. Then the page waits for the preview instead; the strip still shows it small.
         */
        private fun uprightThumb(i: ObjectInfo): android.graphics.Bitmap? =
            if (i.usbSlot > 0 || !Previews.applies(i) || Orient.known(i) > 0) Thumbs.get(i) else null

        /** The ring / check of the top bar, for the file on screen. */
        fun paintSelect() {
            ui.selectedHandles = selected.toSet()
            ui.savedKeys = done
            val on = info.handle in selected
            topUi = topUi.copy(selected = on)
            ui.panel = detailsUi(info) // the details sheet (drag up or ⓘ)
        }

        private fun showItem(start: android.graphics.Bitmap?) {
            paintSelect()
            val i = info
            DebugLog.detail("查看器：${i.filename}（${index + 1}/${items.size}）")
            topUi = topUi.copy(name = i.filename)
            topUi = topUi.copy(note = getString(R.string.n_of_m, index + 1, items.size) + " · " + formatDate(i.captureDate))
            ui.videoVisible = false
            ui.imageVisible = true
            topUi = topUi.copy(hd = false, hdLoading = false)
            ui.loadingVisible = false
            val sharp = if (Previews.applies(i)) pictures.get(i.handle) else null
            val pic = sharp ?: start ?: uprightThumb(i)
            ui.cur = pic
            level = when {
                sharp != null -> 2
                pic != null -> 1
                else -> 0
            }
            if (sharp != null) {
                afterQuick()
                askPreviews()
                return
            }
            val connected = TransferState.connected
            if (kindOf(i) == Kind.VIDEO) {
                // fetched only on a tap: 3 Nov, three videos opened and dropped one after the other made the
                // X-M5 stop answering and turn its Wi-Fi off
                if (connected) ui.playVisible = true
                else say(getString(R.string.vw_connect_video), progress = false)
                askPreviews()
                return
            }
            val cached = if (Previews.applies(i)) Previews.get(i) else null
            when {
                cached != null -> showQuick(cached)
                Previews.applies(i) && connected && Previews.key(i) !in TransferState.previewMissing ->
                    say(getString(R.string.vw_preparing), progress = false)
                connected && i.usbSlot > 0 -> offerUsbOriginal()
                connected -> fetchOriginal()
                else -> say(getString(R.string.vw_connect_file), progress = false)
            }
            askPreviews()
        }

        /**
         * Asks the camera for the preview of the file on screen once the user has stopped on it for a moment:
         * flicking through ten photos asks for the last one only, not for ten. 3 Nov: six previews back to back
         * made the X-M5 drop its Wi-Fi (the service also paces them).
         */
        private fun askPreviews() {
            handler.removeCallbacks(askLater)
            handler.postDelayed(askLater, if (info.usbSlot > 0) 120L else 350L)
        }

        /** This file, then the next one in the direction of travel; one per shot (JPG and RAF share it). */
        private fun askPreviewsNow() {
            if (!TransferState.connected || !showing) return
            val wanted = (if (info.usbSlot > 0) listOf(index) else listOf(index, index + lastDir))
                .mapNotNull { items.getOrNull(it) }
                .filter { Previews.applies(it) && Previews.get(it) == null && Previews.key(it) !in TransferState.previewMissing }
                .distinctBy { Previews.key(it) }
            if (wanted.isEmpty()) return
            DebugLog.detail("查看器：请求预览图 " + wanted.joinToString { it.filename })
            startService(Intent(this@MainActivity, TransferService::class.java).setAction(TransferService.ACTION_PREVIEW)
                .putExtra(TransferService.EXTRA_HANDLES, wanted.map { it.handle }.toLongArray()))
        }

        private fun say(text: String, progress: Boolean) {
            ui.loadingVisible = true
            loadUi = loadUi.copy(status = text)
            loadUi = loadUi.copy(progressVisible = progress)
            if (progress) loadUi = loadUi.copy(progress = 0)
            loadUi = loadUi.copy(bytes = "")
        }

        /** The full file from the camera (the service keeps one in its cache). */
        fun fetchOriginal() {
            if (!TransferState.connected || waitingOriginal) return
            DebugLog.detail("查看器：请求原图 ${info.filename}")
            waitingOriginal = true
            topUi = topUi.copy(hdLoading = topUi.hd, hd = false)
            say(getString(if (kindOf(info) == Kind.VIDEO) R.string.vw_fetch_video else R.string.vw_fetch_photo), progress = true)
            startService(Intent(this@MainActivity, TransferService::class.java).setAction(TransferService.ACTION_VIEW)
                .putExtra(TransferService.EXTRA_HANDLE, info.handle))
        }

        /** New thumbnails arrived (strip, pages still without a picture). */
        fun onThumbs() {
            ui.stripTick++
            if (info.usbSlot > 0 && level < 2 && !waitingOriginal && !decoding && Previews.applies(info)) {
                Previews.get(info)?.let { showQuick(it) }
            }
            if (level == 0 && ui.imageVisible) uprightThumb(info)?.let {
                ui.cur = it
                level = 1
            }
            if (ui.prev == null) items.getOrNull(index - 1)?.let { uprightThumb(it) }?.let { ui.prev = it }
            if (ui.next == null) items.getOrNull(index + 1)?.let { uprightThumb(it) }?.let { ui.next = it }
        }

        fun update() {
            val st = TransferState
            val i = info
            detailsUi(i).let { if (it != ui.panel) ui.panel = it }
            if (level < 2 && !waitingOriginal && !decoding && Previews.applies(i)) {
                val f = Previews.get(i)
                if (f != null) {
                    showQuick(f)
                } else if (Previews.key(i) in st.previewMissing && st.connected) {
                    if (i.usbSlot > 0) offerUsbOriginal() else fetchOriginal()
                }
            }
            items.getOrNull(index - 1)?.let { loadSharp(it, -1, index - 1) } // previews of the neighbours landed
            items.getOrNull(index + 1)?.let { loadSharp(it, 1, index + 1) }
            if (!waitingOriginal || st.viewHandle != i.handle) return
            when {
                st.viewError.isNotEmpty() -> {
                    waitingOriginal = false
                    topUi = topUi.copy(hd = topUi.hdLoading && st.connected, hdLoading = false)
                    loadUi = loadUi.copy(status = getString(R.string.vw_original_failed, st.viewError))
                    loadUi = loadUi.copy(progressVisible = false)
                    loadUi = loadUi.copy(bytes = "")
                }
                st.viewFile != null -> {
                    waitingOriginal = false
                    showOriginal(java.io.File(st.viewFile!!))
                }
                else -> {
                    val t = st.viewTotal
                    if (t > 0) {
                        loadUi = loadUi.copy(progress = (st.viewDone * 1000 / t).toInt())
                        loadUi = loadUi.copy(bytes = getString(R.string.x_of_y, formatSize(st.viewDone), formatSize(t)))
                    }
                }
            }
        }

        private fun offerUsbOriginal() {
            ui.loadingVisible = false
            topUi = topUi.copy(hd = true, hdLoading = false)
            if (ui.cur == null) say(getString(R.string.vw_preview_unreadable), progress = false)
        }

        private fun afterQuick() {
            if (!waitingOriginal) ui.loadingVisible = false
            if (Previews.isRaf(info)) {
                topUi = topUi.copy(note = getString(R.string.n_of_m, index + 1, items.size) + " · " + getString(R.string.vw_raf_preview))
            } else {
                // the RAF's JPEG is all a phone shows of a RAF anyway; a photo has more in its original
                topUi = topUi.copy(hd = TransferState.connected && !waitingOriginal)
            }
        }

        private fun showQuick(f: java.io.File) {
            decoding = true
            decodeCenter(f, 2048) { bmp ->
                decoding = false
                if (bmp == null) {
                    level = 2 // tried: update() must not decode it again on every refresh
                    if (TransferState.connected && info.usbSlot > 0) offerUsbOriginal()
                    else if (TransferState.connected) fetchOriginal() else say(getString(R.string.vw_preview_unreadable), progress = false)
                    return@decodeCenter
                }
                pictures.put(info.handle, bmp)
                ui.cur = bmp
                level = 2
                afterQuick()
            }
        }

        private fun showOriginal(f: java.io.File) {
            if (kindOf(info) == Kind.VIDEO) {
                ui.loadingVisible = false
                ui.imageVisible = false
                ui.videoVisible = true
                playVideo(f)
                return
            }
            loadUi = loadUi.copy(status = getString(R.string.vw_opening))
            loadUi = loadUi.copy(progressVisible = false)
            loadUi = loadUi.copy(bytes = "")
            decodeCenter(f, 4096) { bmp ->
                topUi = topUi.copy(hd = topUi.hdLoading && bmp == null && TransferState.connected, hdLoading = false)
                if (bmp == null) {
                    loadUi = loadUi.copy(status = getString(R.string.vw_cannot_show))
                    return@decodeCenter
                }
                ui.cur = bmp
                level = 3
                ui.loadingVisible = false
                topUi = topUi.copy(hd = false)
                if (kindOf(info) == Kind.RAW) topUi = topUi.copy(note = getString(R.string.n_of_m, index + 1, items.size) + " · " + getString(R.string.vw_raf_jpeg))
            }
        }

        /** Decodes off the main thread; {@code done} runs only if the viewer still shows the same file. */
        private fun decodeCenter(f: java.io.File, maxSide: Int, done: (android.graphics.Bitmap?) -> Unit) {
            val t = token
            val i = info
            Thread {
                val bmp = decodePicture(f, maxSide, i)
                runOnUiThread {
                    if (showing && t == token) done(bmp)
                }
            }.start()
        }

        private fun toggleChrome() {
            chrome = !chrome
        }

        /**
         * ExoPlayer with the phone's decoders first and FFmpeg (NextLib) as fallback: X-M5 MOVs in H.265 4:2:2
         * 10-bit are refused by most phone hardware decoders. The log says which decoder was really used.
         */
        @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
        private fun playVideo(f: java.io.File, ffmpegFirst: Boolean = false, startMs: Long = 0) {
            // ON: the phone's decoders first. PREFER: FFmpeg first. setEnableDecoderFallback only moves to another
            // MediaCodec decoder, never to FFmpeg: on 3 Nov c2.mtk.hevc.decoder took an hvc1.4 (4:2:2 10-bit) MOV
            // and then failed, so a decoding failure is retried here with FFmpeg first.
            val mode = if (ffmpegFirst) androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
                else androidx.media3.exoplayer.DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            val factory = io.github.anilbeesetti.nextlib.media3ext.ffdecoder.NextRenderersFactory(this@MainActivity)
                .setExtensionRendererMode(mode)
                .setEnableDecoderFallback(true)
            val p = androidx.media3.exoplayer.ExoPlayer.Builder(this@MainActivity, factory).build()
            player = p
            ui.player = p
            p.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
                override fun onVideoInputFormatChanged(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    format: androidx.media3.common.Format,
                    decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
                ) {
                    DebugLog.add("视频 ${info.filename}：${format.sampleMimeType} 编码 ${format.codecs} " +
                        "${format.width}×${format.height} ${format.frameRate} fps")
                }

                override fun onVideoDecoderInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    DebugLog.add("  视频解码器：$decoderName")
                }

                override fun onAudioDecoderInitialized(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    DebugLog.add("  音频解码器：$decoderName")
                }

                override fun onDroppedVideoFrames(
                    eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                    droppedFrames: Int,
                    elapsedMs: Long,
                ) {
                    DebugLog.add("  ${elapsedMs} ms 内丢弃 $droppedFrames 帧（解码过慢）")
                }
            })
            p.addListener(object : androidx.media3.common.Player.Listener {
                override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                    DebugLog.add("  播放失败：${error.errorCodeName}：${error.cause ?: error.message}")
                    val decoderError = error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FAILED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES
                    if (!ffmpegFirst && decoderError && player === p) {
                        DebugLog.add("  改用 FFmpeg 软件解码重试")
                        val at = p.currentPosition
                        p.release()
                        player = null
                        playVideo(f, ffmpegFirst = true, startMs = at)
                        return
                    }
                    ui.videoVisible = false
                    ui.loadingVisible = true
                    lastVideo = f
                    // what the file is, from the track Media3 read (nothing guessed when it read none)
                    val fmt = p.videoFormat
                    val codec = when {
                        fmt?.sampleMimeType?.contains("hevc") == true -> "H.265"
                        fmt?.sampleMimeType?.contains("avc") == true -> "H.264"
                        else -> fmt?.sampleMimeType?.substringAfter('/')?.uppercase(Locale.ROOT)
                    }
                    val bits = fmt?.colorInfo?.lumaBitdepth?.takeIf { it > 8 }?.let { getString(R.string.vw_bits, it) } ?: ""
                    val size = if (fmt != null && fmt.width > 0 && fmt.height > 0) ", ${fmt.width} × ${fmt.height}" else ""
                    loadUi = loadUi.copy(
                        status = getString(R.string.vw_cannot_play, error.errorCodeName),
                        progressVisible = false,
                        bytes = "",
                        videoWhat = if (codec != null) getString(R.string.vw_what, codec + bits + size) else getString(R.string.vw_player_error, error.errorCodeName),
                        videoWhy = (if (ffmpegFirst) getString(R.string.vw_why_both) else getString(R.string.vw_why_player, error.errorCodeName)) +
                            " " + getString(R.string.vw_why_elsewhere),
                        videoCanDownload = key(info) !in done && TransferState.connected,
                    )
                }
            })
            p.setMediaItem(androidx.media3.common.MediaItem.fromUri(android.net.Uri.fromFile(f)), startMs)
            p.prepare()
            p.playWhenReady = true
        }

        fun close() {
            if (viewer === this) viewer = null
            handler.removeCallbacks(askLater)
            token++
            player?.release()
            player = null
            showing = false
            if (viewerHost?.first === ui) viewerHost = null
            if (waitingOriginal && (info.usbSlot == 0 || TransferState.connected)) sendAction(TransferService.ACTION_VIEW_CANCEL)
            waitingOriginal = false
        }
    }

    /**
     * Upright bitmap of a picture file at most {@code maxSide} px on its long side: a JPEG (preview, original), the
     * JPEG a RAF embeds (offset and length at bytes 84 and 88 of its header), or anything else ImageDecoder reads
     * (HEIF). JPEGs are turned by Orient, from their own EXIF or the one kept for the file. Null if unreadable.
     */
    private fun decodePicture(f: java.io.File, maxSide: Int, i: ObjectInfo): android.graphics.Bitmap? = try {
        val jpeg = if (f.name.endsWith(".raf", ignoreCase = true)) rafJpeg(f) else {
            val head = ByteArray(2)
            val n = f.inputStream().use { it.read(head) }
            val jpg = n == 2 && (head[0].toInt() and 0xFF) == 0xFF && (head[1].toInt() and 0xFF) == 0xD8
            if (jpg) f.readBytes() else null
        }
        if (jpeg != null) {
            Orient.decode(jpeg, maxSide, if (i.usbSlot > 0 && f.parentFile?.name == "usb-preview") 1 else Orient.known(i))
        } else {
            android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(f)) { decoder, imageInfo, _ ->
                val w = imageInfo.size.width
                val h = imageInfo.size.height
                val long = maxOf(w, h)
                if (long > maxSide) {
                    val k = maxSide.toDouble() / long
                    decoder.setTargetSize((w * k).toInt().coerceAtLeast(1), (h * k).toInt().coerceAtLeast(1))
                }
            }
        }
    } catch (e: Exception) {
        null
    } catch (e: OutOfMemoryError) {
        null
    }

    /** The JPEG inside a RAF file, or null. */
    private fun rafJpeg(f: java.io.File): ByteArray? = java.io.RandomAccessFile(f, "r").use { r ->
        val head = ByteArray(92)
        r.readFully(head)
        if (String(head, 0, 15, Charsets.US_ASCII) != "FUJIFILMCCD-RAW") return null
        fun u32(o: Int) = ((head[o].toLong() and 0xFF) shl 24) or ((head[o + 1].toLong() and 0xFF) shl 16) or
            ((head[o + 2].toLong() and 0xFF) shl 8) or (head[o + 3].toLong() and 0xFF)
        val off = u32(84)
        val len = u32(88)
        if (len <= 0 || len > 64L * 1024 * 1024 || off + len > r.length()) return null
        val jpg = ByteArray(len.toInt())
        r.seek(off)
        r.readFully(jpg)
        jpg
    }

    // ------------------------------------------------------------------ helpers

    private enum class Kind(val label: Int) { PHOTO(R.string.kind_photo), RAW(R.string.kind_raw), VIDEO(R.string.kind_video), OTHER(R.string.kind_other) }

    private fun kindOf(o: ObjectInfo): Kind = when (o.filename.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
        "jpg", "jpeg", "heif", "heic", "hif" -> Kind.PHOTO
        "raf", "dng", "nef", "cr2", "cr3", "arw" -> Kind.RAW
        "mov", "mp4" -> Kind.VIDEO
        else -> Kind.OTHER
    }

    private fun photosLabel(n: Int) = resources.getQuantityString(R.plurals.n_files, n, formatCount(n))

    private fun formatCount(n: Int): String = java.text.NumberFormat.getIntegerInstance().format(n)

    private fun formatDuration(sec: Long): String = when {
        sec >= 3600 -> getString(R.string.sky_hours, sec / 3600, (sec % 3600) / 60)
        sec >= 60 -> getString(R.string.sky_minutes, sec / 60, sec % 60)
        else -> getString(R.string.sky_seconds, sec)
    }

    private fun formatDate(raw: String): String {
        if (raw.isBlank()) return ""
        return try {
            val d: Date = SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.ROOT).parse(raw.take(15)) ?: return raw
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, resources.configuration.locales[0]).format(d)
        } catch (e: Exception) {
            raw
        }
    }

    /** "Oggi", "Ieri" or e.g. "Domenica 18 ottobre" (with the year when it is not this year). */
    private fun dayLabel(day: String): String {
        if (day.length < 8) return getString(R.string.date_unknown)
        return try {
            val d = SimpleDateFormat("yyyyMMdd", Locale.ROOT).parse(day) ?: return day
            val c = Calendar.getInstance().apply { time = d }
            val today = Calendar.getInstance()
            fun sameDay(a: Calendar, b: Calendar) = a.get(Calendar.YEAR) == b.get(Calendar.YEAR) &&
                a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
            val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
            when {
                sameDay(c, today) -> getString(R.string.today)
                sameDay(c, yesterday) -> getString(R.string.yesterday)
                else -> {
                    val skeleton = if (c.get(Calendar.YEAR) == today.get(Calendar.YEAR)) "EEEEdMMMM" else "EEEEdMMMMyyyy"
                    val pattern = android.text.format.DateFormat.getBestDateTimePattern(resources.configuration.locales[0], skeleton)
                    SimpleDateFormat(pattern, resources.configuration.locales[0]).format(d).replaceFirstChar { it.titlecase(resources.configuration.locales[0]) }
                }
            }
        } catch (e: Exception) {
            day
        }
    }

    private var pendingWifiAction: String? = null
    private var pendingBleAction: String? = null
    private val wifiPanel = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) {
        val action = pendingWifiAction
        pendingWifiAction = null
        if (action != null && !TransferState.busy && !TransferState.connected) {
            if (applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled == true) {
                if (action == TransferService.ACTION_CONNECT_WIFI) startWifi() else startBle(action)
            } else android.widget.Toast.makeText(this, R.string.ex_wifi_off, android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private val bluetoothEnable = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) {
        val action = pendingBleAction
        pendingBleAction = null
        if (action == null) return@registerForActivityResult
        if (!bluetoothEnabled()) {
            android.widget.Toast.makeText(this, R.string.ex_bluetooth_off, android.widget.Toast.LENGTH_LONG).show()
            return@registerForActivityResult
        }
        if (!TransferState.busy && !TransferState.connected && wifiReady(action)) startBle(action)
    }

    private fun bluetoothEnabled(): Boolean = try {
        getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter?.isEnabled == true
    } catch (_: SecurityException) {
        false
    }

    /** Before joining over Bluetooth: both radios must be on; ask Android to enable whichever is off. */
    private fun radiosReady(action: String): Boolean {
        if (!bluetoothEnabled()) {
            pendingBleAction = action
            try {
                bluetoothEnable.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
            } catch (_: Exception) {
                pendingBleAction = null
                try {
                    startActivity(Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS))
                } catch (_: Exception) {
                    // no Bluetooth settings on this device
                }
                android.widget.Toast.makeText(this, R.string.ex_bluetooth_off, android.widget.Toast.LENGTH_LONG).show()
            }
            return false
        }
        return wifiReady(action)
    }

    private fun wifiReady(action: String): Boolean {
        if (applicationContext.getSystemService(android.net.wifi.WifiManager::class.java)?.isWifiEnabled == true) return true
        pendingWifiAction = action
        try {
            wifiPanel.launch(Intent(android.provider.Settings.Panel.ACTION_WIFI))
        } catch (_: android.content.ActivityNotFoundException) {
            pendingWifiAction = null
            android.widget.Toast.makeText(this, R.string.ex_wifi_off, android.widget.Toast.LENGTH_LONG).show()
        }
        return false
    }

    private fun startBle(action: String) {
        if (TransferState.busy || TransferState.connected) return
        if (!hasBlePermissions()) {
            permissionAction = action
            askPermissions(permissions.connection)
            return
        }
        if (radiosReady(action)) startServiceForeground(action) { it }
    }

    private fun hasBlePermissions(): Boolean {
        return pending(permissions.connection).isEmpty()
    }

    private fun confirmForget() {
        appDialog = forgetCameraDialog { onChanged() }
    }

    // ------------------------------------------------------------------ end of a batch ("Download finito")

    private val doneActions by lazy {
        DoneActions(
            onBack = { closeDone() },
            onReconnect = { resumeAfterDrop() },
            onKeepAwake = { setKeepAwake(it) },
            size = { info -> if (kindOf(info) == Kind.RAW) formatSize(info.size) + " · RAW" else formatSize(info.size) },
        )
    }

    private fun closeDone() {
        doneOpen = false
        onChanged()
    }

    private fun onBatchEnded(b: BatchResult, wasVisible: Boolean, restoring: Boolean = false) {
        if (!restoring && b.saved.isNotEmpty()) {
            // "Ultima sessione" on the connect screen
            val prefs = getSharedPreferences("fuji", MODE_PRIVATE)
            prefs.edit().putLong("lastSessionAt", System.currentTimeMillis())
                .putInt("lastSessionSaved", prefs.getInt("lastSessionSaved", 0) + b.saved.size).apply()
        }
        if (b.cancelled && b.frames == null) return
        val sec = (b.millis / 1000).coerceAtLeast(1)
        val where = SaveFolder.describeFor(this, b.saved.map { it.filename })
        val base = DoneUi(
            frames = b.frames,
            id = b.id, saved = b.saved, batchSize = b.saved.size + b.left.size, failed = b.failed,
            summary = getString(R.string.done_summary, formatSize(b.bytes), formatDuration(sec), where),
            keepAwake = keepAwakeState,
        )
        if (b.cameraWifiOff) {
            doneUi = base.copy(
                dropped = true, droppedScreenOff = b.screenOff, partialName = b.partialName,
                partialPercent = b.partialPercent, left = b.left.size,
            )
            pendingResume = b.left
            doneOpen = !restoring || wasVisible
            return
        }
        if (b.frames != null) {
            doneUi = base
            doneOpen = wasVisible
            return
        }
        if (!wasVisible || b.saved.isEmpty()) {
            if (b.saved.isNotEmpty() && b.failed == 0) {
                android.widget.Toast.makeText(this, getString(R.string.st_done, b.saved.size) + "\n" + getString(R.string.notif_where, SaveFolder.describeFor(this, b.saved.map { it.filename })),
                    android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }
        doneUi = base
        doneOpen = true
    }

    /** The files the drop card would fetch again. */
    private var pendingResume: List<ObjectInfo> = emptyList()

    /**
     * "Riconnetti e riprendi": the link to the camera is dead (its Wi-Fi is off), so it is closed, a new
     * connection is made, and once the camera's list is read the files left are downloaded again; the one cut
     * halfway goes on from where it stopped.
     */
    private fun resumeAfterDrop() {
        resumeKeys = pendingResume.map { key(it) }
        resumeStep = 0
        resumePosted = false
        doneOpen = false
        DebugLog.add("重新连接以续传 ${pendingResume.size} 个文件")
        if (TransferState.connected || TransferState.busy) sendAction(TransferService.ACTION_DISCONNECT)
        onChanged()
    }

    private fun resumeStepCheck() {
        val keys = resumeKeys ?: return
        val st = TransferState
        when (resumeStep) {
            0 -> if (!st.connected && !st.busy && !resumePosted) {
                // the teardown ends with the service stopping itself: give it a moment before starting again
                resumePosted = true
                dimHandler.postDelayed({
                    resumeStep = 1
                    startBle(TransferService.ACTION_CONNECT_BLE)
                }, 1500)
            }
            1 -> when {
                st.connected -> resumeStep = 2
                !st.busy && st.statusIsError -> {
                    resumeKeys = null // the error screen says why
                    DebugLog.add("已取消续传：连接失败")
                }
            }
            2 -> if (st.connected && !st.busy && !st.listing) {
                resumeKeys = null
                val handles = st.objects.filter { key(it) in keys }.map { it.handle }
                if (handles.isEmpty()) {
                    android.widget.Toast.makeText(this, getString(R.string.toast_files_gone), android.widget.Toast.LENGTH_LONG).show()
                } else {
                    downloadsHidden = false
                    startServiceForeground(TransferService.ACTION_DOWNLOAD) { it.putExtra(TransferService.EXTRA_HANDLES, handles.toLongArray()) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ "Tieni lo schermo acceso"

    private var keepAwakeState by mutableStateOf(true)
    private var keepAwakeRead = false

    private fun keepAwakePref(): Boolean {
        if (!keepAwakeRead) {
            keepAwakeRead = true
            keepAwakeState = getSharedPreferences("fuji", MODE_PRIVATE).getBoolean("keepAwake", true)
        }
        return keepAwakeState
    }

    private fun setKeepAwake(on: Boolean) {
        keepAwakeRead = true
        keepAwakeState = on
        getSharedPreferences("fuji", MODE_PRIVATE).edit().putBoolean("keepAwake", on).apply()
        doneUi = doneUi.copy(keepAwake = on)
        DebugLog.add(if (on) "下载时保持亮屏：是" else "下载时保持亮屏：否")
        onChanged()
    }

    /** While a batch runs (and the option is on) the screen stays on; 30 s without touches dims it. */
    private fun applyAwake(downloading: Boolean) {
        val want = downloading && keepAwakePref()
        if (want) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (want && !awakeArmed) {
            awakeArmed = true
            dimHandler.removeCallbacks(dimRunnable)
            dimHandler.postDelayed(dimRunnable, 30_000)
        } else if (!want && awakeArmed) {
            awakeArmed = false
            dimHandler.removeCallbacks(dimRunnable)
            applyDim(false)
        }
    }

    private fun applyDim(on: Boolean) {
        if (dimmed == on) return
        dimmed = on
        val lp = window.attributes
        lp.screenBrightness = if (on) 0.01f else android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun wake() {
        applyDim(false)
        if (awakeArmed) {
            dimHandler.removeCallbacks(dimRunnable)
            dimHandler.postDelayed(dimRunnable, 30_000)
        }
    }

    /** Any touch puts the dimming off again; while dimmed, the first tap only brings the light back. */
    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (dimmed) {
            if (ev.actionMasked == android.view.MotionEvent.ACTION_UP) wake()
            return true
        }
        if (awakeArmed && ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) {
            dimHandler.removeCallbacks(dimRunnable)
            dimHandler.postDelayed(dimRunnable, 30_000)
        }
        return super.dispatchTouchEvent(ev)
    }

    // Old marks were "name|size|date": keep matching them by name + date.
    private fun doneSet(): Set<String> =
        (getSharedPreferences("fuji", MODE_PRIVATE).getStringSet("done", emptySet()) ?: emptySet())
            .mapTo(HashSet()) { k -> k.split('|').let { p -> if (p.size == 3) "${p[0]}|${p[2]}" else k } }

    private fun key(i: ObjectInfo) = i.downloadKey()

    // ------------------------------------------------------------------ space on the phone

    /**
     * Before a download: if the files' real sizes are known and they do not fit in the free space (keeping 50 MB
     * for Android), the low-storage dialog opens instead and this returns true. Unknown sizes: no check.
     */
    private fun checkSpace(files: List<ObjectInfo>): Boolean {
        if (!TransferState.sizesKnown || files.any { it.sizeOverflow() }) return false
        val need = files.sumOf { it.size }
        val free = try {
            android.os.StatFs(android.os.Environment.getExternalStorageDirectory().path).availableBytes
        } catch (e: Exception) {
            return false
        }
        val room = free - 50L * 1024 * 1024
        if (need <= room) return false
        var sum = 0L
        val fit = ArrayList<ObjectInfo>()
        for (f in files) {
            if (sum + f.size > room) break
            sum += f.size
            fit.add(f)
        }
        DebugLog.add("存储空间不足：需要 ${formatSize(need)}，剩余 ${formatSize(free)}")
        lowStorage = LowStorageInfo(formatSize(need), formatSize(free.coerceAtLeast(0)), fit.size, formatSize(sum), fit.map { it.handle }.toLongArray())
        return true
    }

    // ------------------------------------------------------------------ permissions

    private fun granted(name: String) = checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    private fun pending(group: List<String>) = permissions.pending(group, ::granted)

    private val permissionPrefs get() = getSharedPreferences("fuji", MODE_PRIVATE)

    private fun finishPermissionSetup(request: Boolean) {
        val wanted = permissions.groups.map { pending(it) }.filter { group ->
            group.any { !granted(it) && !permissionPrefs.getBoolean("asked.$it", false) }
        }.flatten()
        permsOpen = false
        permissionPrefs.edit().putBoolean("permsShownV2", true).apply()
        if (request && wanted.isNotEmpty()) launchPermissions(wanted)
    }

    private fun launchPermissions(wanted: List<String>) {
        val prefs = permissionPrefs.edit()
        wanted.forEach { prefs.putBoolean("asked.$it", true) }
        prefs.apply()
        runtimePermissions.launch(wanted.toTypedArray())
    }

    private val runtimePermissions = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()
    ) { permissionResult() }

    private val permissionSettings = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { permissionResult() }

    private fun askPermissions(group: List<String>) {
        val wanted = pending(group)
        val missing = wanted.filterNot(::granted)
        if (missing.isEmpty()) return
        if (missing.all { permissionPrefs.getBoolean("asked.$it", false) && !shouldShowRequestPermissionRationale(it) }) {
            try {
                permissionSettings.launch(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    android.net.Uri.parse("package:$packageName")))
            } catch (e: android.content.ActivityNotFoundException) {
                DebugLog.add("无法打开应用设置")
                permissionResult()
            }
        } else launchPermissions(wanted)
    }

    private fun permissionResult() {
        refreshCameraWifi()
        val action = permissionAction ?: return
        permissionAction = null
        if (TransferState.busy || TransferState.connected) return
        if (hasBlePermissions()) startBle(action) else {
            TransferState.statusIsError = true
            TransferState.status = getString(R.string.need_ble_perm)
            TransferState.errorDetail = TransferState.status
            TransferState.publish()
        }
    }

    @Composable
    private fun CameraPage() {
        OrbitHome(
            ui = connectUi,
            ssid = ssidText, onSsid = { ssidText = it },
            pass = passText, onPass = { passText = it },
            a = ConnectActions(
                onWifi = { selectTransport(true) },
                onUsb = { selectTransport(false) },
                onConnect = { connectClicked() },
                onRepair = { startPairing() },
                onForget = { confirmForget() },
                onManualToggle = { manualOpen = !manualOpen; connectUi = connectUi.copy(manualOpen = manualOpen) },
                onManualConnect = { startWifi() },
                onLog = { showLog() },
                onShareLog = { shareLog() },
                onSavedGallery = { openSavedGallery() },
            ),
            stage = connectingUi, linking = showConnecting || finishingLink,
            finishing = finishingLink, connected = homeWhileLinked,
            intro = lensIntro, reveal = !permsOpen,
            live = liveChosen, chooseMode = ::chooseMode,
            onReturn = {
                if (liveChosen && TransferState.listing && !TransferState.busy) {
                    // A partial gallery is already visible while the serial worker is still listing.
                    liveAfterConnect = true
                    onChanged()
                } else if (liveChosen) LiveFeed.start?.invoke()
                else { homeWhileLinked = false; onChanged() }
            },
            onDisconnect = { confirmDisconnect() },
            onCancel = cancel@{
                if (cancelLiveWait()) return@cancel
                liveAfterConnect = false
                if (usbDiscovery.pending() && !usbDiscovery.starting()) {
                    usbSearch?.cancel()
                    usbDiscovery.reset()
                    onChanged()
                } else sendAction(TransferService.ACTION_DISCONNECT)
            },
        )
    }

    private fun openTab(tab: AppTab) {
        if (tab == activeTab) return
        if (tab != AppTab.Camera) liveAfterConnect = false
        val leavingSettings = activeTab == AppTab.Settings
        activeTab = tab
        if (leavingSettings) {
            keepAwakeRead = false
            doneUi = doneUi.copy(keepAwake = keepAwakePref())
            cacheKey = null
            cache = null
            onChanged()
        }
    }

    @Composable
    private fun PhotoMapPage() {
        val online = remember { TransferState.connected }
        var album by remember { mutableStateOf<List<ObjectInfo>>(emptyList(), androidx.compose.runtime.referentialEqualityPolicy()) }
        val screen = remember {
            MapScreen(
                this, { downloadUi.thumbVersion },
                onPhoto = { photo, items ->
                    if (activeTab == AppTab.Map && online == TransferState.connected) openViewer(photo, items)
                },
                onDownload = { items -> mapDownload(items) },
            )
        }
        DisposableEffect(screen) {
            mapScreen = screen
            val listener = object : TransferState.Listener {
                override fun onChanged() {
                    val current = TransferState.objects
                    if (online && TransferState.connected && !TransferState.listing && album !== current) {
                        album = current
                        screen.setAlbum(current.filter(Previews::applies))
                    } else screen.update()
                }
            }
            TransferState.add(listener)
            onDispose {
                if (mapScreen === screen) mapScreen = null
                TransferState.remove(listener)
            }
        }
        screen.Page()
        LaunchedEffect(screen) {
            album = if (online) TransferState.objects else withContext(Dispatchers.IO) {
                PhotoPlaces.lastAlbum(this@MainActivity)
            }
            screen.setAlbum(album.filter(Previews::applies))
            if (!online) {
                val recovered = withContext(Dispatchers.IO) { PhotoPlaces.fromPreviews(album) }
                if (!screen.closed && !TransferState.connected && recovered.isNotEmpty()) {
                    TransferState.meta.putAll(recovered)
                    TransferState.metaVersion++
                    screen.update()
                    withContext(Dispatchers.IO) {
                        runCatching { MetaStore(this@MainActivity).use { it.put(recovered) } }
                            .onFailure { DebugLog.detail("写入 GPS 缓存失败：${it.javaClass.simpleName}") }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ saved gallery ("Dalla cache")

    /** The listing saved at the last connection to the paired camera, newest first; null = none. */
    private fun savedListing(): List<ObjectInfo>? {
        if (inCache) return cache
        val p = pairing() ?: return null
        val k = "ble-" + p.address
        if (k != cacheKey) { // read once per camera and connection: not on every state change
            cacheKey = k
            cache = TransferService.cachedListing(this, k)?.sortedByDescending { it.captureDate }?.takeIf { it.isNotEmpty() }
        }
        return cache
    }

    private fun openSavedGallery() {
        if (savedListing() == null) return
        selected.clear()
        resetGalleryFilters()
        shownObjects = null
        cacheBrowse = true
        onChanged()
    }

    private fun leaveCache() {
        cacheBrowse = false
        resetGalleryFilters()
        selected.clear()
        shownObjects = null
        onChanged()
    }

    private fun updateCacheHeader() {
        val st = TransferState
        val connecting = st.busy && !st.connected
        galleryTopUi = galleryTopUi.copy(
            title = if (cacheKey == null) getString(R.string.sky_saved) else galleryModel(pairing()?.name.orEmpty()),
            cardCount = 1,
            info = getString(R.string.from_cache) + " · " + photosLabel(cache?.size ?: 0),
            cached = true,
            banner = "",
            working = false,
            subtitle = "",
            link = if (connecting) GalleryLink(
                getString(R.string.link_connecting), getString(R.string.link_connecting_sub, st.connectStep.coerceIn(0, 3) + 1, 4),
                attemptStart, getString(R.string.cancel),
            ) else GalleryLink(getString(R.string.link_off), getString(R.string.link_off_sub), 0L, getString(R.string.connect)),
        )
    }

    /** "Oggi, 18:42", "Ieri, 18:42", "3 nov, 18:42". */
    private fun whenLabel(ms: Long): String {
        val day = java.util.Calendar.getInstance().apply { timeInMillis = ms }
        val today = java.util.Calendar.getInstance()
        val time = android.text.format.DateFormat.getTimeFormat(this).format(java.util.Date(ms))
        fun sameDay(a: java.util.Calendar, b: java.util.Calendar) =
            a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) && a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
        if (sameDay(day, today)) return getString(R.string.today_at, time)
        today.add(java.util.Calendar.DAY_OF_YEAR, -1)
        if (sameDay(day, today)) return getString(R.string.yesterday_at, time)
        return java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(resources.configuration.locales[0], "dMMM"), resources.configuration.locales[0])
            .format(java.util.Date(ms)) + ", " + time
    }

    // ------------------------------------------------------------------ actions

    private fun startWifi() {
        if (TransferState.busy || TransferState.connected) return
        if (!wifiReady(TransferService.ACTION_CONNECT_WIFI)) return
        val name = ssidText.trim()
        getSharedPreferences("fuji", MODE_PRIVATE).edit().putString("ssid", name).apply()
        val password = passText
        startServiceForeground(TransferService.ACTION_CONNECT_WIFI) {
            it.putExtra(TransferService.EXTRA_SSID, name).putExtra(TransferService.EXTRA_PASS, password)
        }
    }

    private fun beginUsbDiscovery(): Boolean {
        val st = TransferState
        if (st.connected || st.busy || !usbDiscovery.begin(android.os.SystemClock.elapsedRealtime())) return false
        useWifi = false
        dismissedError = null
        st.connectionLabel = "USB"
        st.connectStep = 3
        st.statusIsError = false
        st.errorDetail = ""
        st.status = getString(R.string.st_not_connected)
        onChanged()
        return true
    }

    private fun connectUsbClicked() {
        if (!beginUsbDiscovery()) return
        val usb = getSystemService(UsbManager::class.java)
        UsbCamera.log("等待 Android 枚举 USB 设备")
        usbSearch = lifecycleScope.launch {
            while (usbDiscovery.searching()) {
                val device = withContext(Dispatchers.IO) { UsbCamera.findDevice(usb) }
                if (!usbDiscovery.searching()) break // attachment intent won the race
                if (device != null) {
                    requestUsb(device)
                    break
                }
                if (usbDiscovery.timeout(android.os.SystemClock.elapsedRealtime())) {
                    UsbCamera.log("等待 ${UsbDiscovery.TIMEOUT_MS} ms 后仍未发现相机", error = true)
                    TransferState.statusIsError = true
                    TransferState.status = getString(R.string.usb_not_found)
                    TransferState.errorDetail = TransferState.status
                    TransferState.publish()
                    break
                }
                kotlinx.coroutines.delay(UsbDiscovery.POLL_MS.toLong())
            }
        }
    }

    private fun requestUsb(device: UsbDevice) {
        val usb = getSystemService(UsbManager::class.java)
        val permitted = usb.hasPermission(device)
        if (!usbDiscovery.found(device.deviceName, permitted)) return
        UsbCamera.log("申请 USB 权限，设备=${UsbCamera.id(device)} 已授权=$permitted")
        if (permitted) {
            startUsb(device)
        } else {
            val pi = PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), PendingIntent.FLAG_MUTABLE,
            )
            usb.requestPermission(device, pi)
        }
    }

    private fun startUsb(device: UsbDevice) {
        if (TransferState.connected || TransferState.busy) return
        startServiceForeground(TransferService.ACTION_CONNECT_USB) { it.putExtra(TransferService.EXTRA_USB_NAME, device.deviceName) }
    }

    /** Reject a second tap while the first one is still travelling to the service. */
    private fun claimDownloadClick(): Boolean {
        if (downloadClickLocked) return false
        downloadClickLocked = true
        galleryBottomUi = galleryBottomUi.copy(canDownload = false)
        window.decorView.postDelayed({
            downloadClickLocked = false
            updateBottom()
        }, 1500L)
        return true
    }

    private fun downloadSelected() {
        if (TransferState.deleting) return
        if (inCache) {
            // chosen in the saved list: fetched once the camera is connected and its list read
            val keys = shownList.filter { it.handle in selected }.map { key(it) }
            if (keys.isEmpty() || !claimDownloadClick()) return
            resumeKeys = keys
            if (TransferState.busy) resumeStep = 1 else {
                resumeStep = 0
                resumePosted = false
            }
            DebugLog.add("缓存相册：连接相机后下载 ${keys.size} 个文件")
            android.widget.Toast.makeText(
                this, resources.getQuantityString(R.plurals.queued_for_camera, keys.size, keys.size),
                android.widget.Toast.LENGTH_LONG,
            ).show()
            onChanged()
            return
        }
        val chosen = TransferState.objects.filter { it.handle in selected }
        val handles = chosen.map { it.handle }
        if (handles.isEmpty() || !claimDownloadClick()) return
        if (checkSpace(chosen)) return
        downloadsHidden = false
        startServiceForeground(TransferService.ACTION_DOWNLOAD) { it.putExtra(TransferService.EXTRA_HANDLES, handles.toLongArray()) }
    }

    /**
     * Download asked from the footprint detail page: straight away when the camera is connected, otherwise the
     * files wait in the same queue as the saved gallery's ("Add to download queue") and the camera is connected
     * for them. True when the action was taken: download started, files queued, or the low-storage dialog opened.
     */
    private fun mapDownload(items: List<ObjectInfo>): Boolean {
        if (items.isEmpty() || !claimDownloadClick()) return false
        val st = TransferState
        if (!st.connected) {
            val keys = items.map { key(it) }
            resumeKeys = keys
            if (st.busy) resumeStep = 1 else {
                resumeStep = 0
                resumePosted = false
            }
            DebugLog.add("足迹页面：连接相机后下载 ${keys.size} 个文件")
            android.widget.Toast.makeText(
                this, resources.getQuantityString(R.plurals.queued_for_camera, keys.size, keys.size),
                android.widget.Toast.LENGTH_LONG,
            ).show()
            onChanged()
            return true
        }
        val handles = items.map { it.handle }.toSet()
        val chosen = st.objects.filter { it.handle in handles }
        if (chosen.isEmpty()) return false
        if (checkSpace(chosen)) return true
        downloadsHidden = false
        startServiceForeground(TransferService.ACTION_DOWNLOAD) {
            it.putExtra(TransferService.EXTRA_HANDLES, chosen.map { photo -> photo.handle }.toLongArray())
        }
        return true
    }

    private fun sendAction(action: String) {
        startService(Intent(this, TransferService::class.java).setAction(action))
    }

    private fun startServiceForeground(action: String, extras: (Intent) -> Intent) {
        val i = extras(Intent(this, TransferService::class.java).setAction(action))
        startForegroundService(i)
    }
}

