package com.fujixfer.app

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.bluetooth.BluetoothDevice
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.LocationManager
import android.hardware.usb.UsbManager
import android.net.ConnectivityManager
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.graphics.drawable.Icon
import android.os.Build
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.PatternMatcher
import android.os.PowerManager
import android.provider.MediaStore
import com.fujixfer.core.FujiBle
import com.fujixfer.core.FujiTcpLink
import com.fujixfer.core.FujiWifi
import com.fujixfer.core.ObjectInfo
import com.fujixfer.core.PtpResponseException
import com.fujixfer.core.TransferEngine
import com.fujixfer.core.TransferEngine.DeleteResult
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns the camera connection. Runs in the foreground so Android does not kill the transfer when the
 * screen turns off, holds Wi-Fi/CPU locks, and keeps the camera's Wi-Fi bound to our sockets only.
 */
class TransferService : Service() {
    companion object {
        const val ACTION_CONNECT_WIFI = "com.fujixfer.app.CONNECT_WIFI"
        const val ACTION_CONNECT_USB = "com.fujixfer.app.CONNECT_USB"
        const val ACTION_PAIR_BLE = "com.fujixfer.app.PAIR_BLE"
        const val ACTION_CONNECT_BLE = "com.fujixfer.app.CONNECT_BLE"
        const val PREF_PAIRING = "ble_pairing"

        private val connections = ConnectionGate()
        @Volatile private var releasedNetwork: Network? = null
        /** Deadline for outstanding work and CloseSession together. */
        private const val CLOSE_SESSION_WAIT_MS = 6000L
        /** Automatic Wi-Fi recoveries allowed for one connection attempt before failing clearly. */
        private const val MAX_WIFI_REJOINS = 3
        /** The camera turns its AP off about 3 s after the phone leaves; wait before rejoining. */
        private const val WIFI_SETTLE_MS = 3500L
        /**
         * A phone that already knows the camera SSID joins it almost at once after the camera reports the AP on;
         * some bodies (X-T5 on Xiaomi/Android 14) then abort the PTP connection about 1 s later and shut the AP off.
         * First connections, where Android has to scan for the SSID, join 4+ s after that notification and work.
         * Leave the freshly started hotspot this long to settle before asking Android to join it.
         */
        private const val WIFI_JOIN_SETTLE_MS = 3000L

        /** The listing saved at the last connection to [key] ("ble-" + Bluetooth address, …). */
        fun listingFile(c: Context, key: String) =
            File(c.filesDir, "listing-" + key.replace(Regex("[^A-Za-z0-9]"), "_") + ".tsv")

        /** The files of the last listing of [key], null if there is none: the gallery can show them offline. */
        fun cachedListing(c: Context, key: String): List<ObjectInfo>? = try {
            listingFile(c, key).takeIf { it.exists() }?.readLines()?.mapNotNull { ObjectInfo.fromLine(it) }
        } catch (e: IOException) {
            null
        }
        /** + listing key: the camera answers only the last of several queued requests (see TransferEngine.Options). */
        private const val PREF_NO_QUEUE_PREFIX = "no_queue_"
        const val ACTION_DOWNLOAD = "com.fujixfer.app.DOWNLOAD"
        const val ACTION_CANCEL = "com.fujixfer.app.CANCEL"
        /** "Finisci il file, poi fermati": the batch stops after the file in progress. */
        const val ACTION_STOP_AFTER = "com.fujixfer.app.STOP_AFTER"
        /** Fetch one original into the app cache to show it full size (long press on a photo). */
        const val ACTION_VIEW = "com.fujixfer.app.VIEW"
        const val ACTION_VIEW_CANCEL = "com.fujixfer.app.VIEW_CANCEL"
        /** Quick previews for the viewer (EXTRA_HANDLES, the photo on screen first, then its neighbours). */
        const val ACTION_PREVIEW = "com.fujixfer.app.PREVIEW"
        private const val PREF_PENDING_ITEMS = "pending_items"
        const val EXTRA_HANDLE = "handle"
        const val THUMBS_DURING_LISTING = true
        const val ACTION_DISCONNECT = "com.fujixfer.app.DISCONNECT"
        const val EXTRA_SSID = "ssid"
        const val EXTRA_PASS = "pass"
        const val EXTRA_USB_NAME = "usbName"
        const val EXTRA_HANDLES = "handles"
        /** On the notification's intent while downloading: open the download screen. */
        const val EXTRA_SHOW_DOWNLOADS = "showDownloads"
        private const val CHANNEL = "transfer"
        private const val NOTIF_ID = 1
        private const val CAMERA_HOST = FujiTcpLink.DEFAULT_HOST
    }

    private val io = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var engine: TransferEngine? = null
    private var usbMedia: UsbMedia? = null
    @Volatile private var usbWatch: UsbWatch? = null
    @Volatile private var ble: BleGattLink? = null
    private val thumbScheduled = AtomicBoolean(false)
    private val deadlines = Executors.newSingleThreadScheduledExecutor()
    @Volatile private var owner = 0L
    private var latestStartId = 0
    private var destroyed = false
    private var setupThread: Thread? = null
    @Volatile private var cancelDownload = false
    /** True while the camera's list is being read: thumbnails and downloads then run between listing groups. */
    @Volatile private var listing = false
    private val pendingDownloads = java.util.concurrent.ConcurrentLinkedQueue<LongArray>()
    /** Original requested for the viewer (-1 = none); only the latest request counts. */
    private val pendingView = java.util.concurrent.atomic.AtomicLong(-1)
    /** Previews asked by the viewer; only the latest request counts (the user swiped on). */
    private val pendingPreviews = java.util.concurrent.atomic.AtomicReference<LongArray?>(null)
    /** Screen off: the listing, thumbnails and background scan wait (see holdWhileScreenOff). */
    @Volatile private var screenOff = false
    /** When the viewer last gave up an original half way (it moved to another file). */
    @Volatile private var viewCancelledAt = 0L
    /** End of the last preview read from the camera, and how many came close together (see pacePreview). */
    private var previewEndedAt = 0L
    private var previewBurst = 0
    @Volatile private var viewCancel = false
    @Volatile private var blePairing: FujiBle.Pairing? = null
    private val bleLog = object : FujiBle.Log {
        override fun log(message: String) = setStatus(message)

        override fun trace(message: String) = DebugLog.add("  $message")
    }
    /** Bluetooth activity during a silent Wi-Fi recovery: log only, never change the visible connection step. */
    private val bleQuietLog = object : FujiBle.Log {
        override fun log(message: String) = DebugLog.add("  $message")

        override fun trace(message: String) = DebugLog.add("  $message")
    }
    private var requestedNetwork = false
    @Volatile private var netCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var wifiNetwork: Network? = null
    /** When Android reported the camera network lost; 0 if it is up. */
    @Volatile private var wifiLostAt = 0L
    private var hotspotAt = 0L
    /** Shared by listing, downloads, previews, live view and recovery of the access point. */
    @Volatile private var wifiRejoins = 0
    @Volatile private var cancelRequested = false
    @Volatile private var joining: CompletableFuture<Network>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotification = 0L
    private lateinit var nm: NotificationManager
    private lateinit var prefs: SharedPreferences
    private lateinit var metaStore: MetaStore

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LegacyPairing.migrate(this)
        DebugLog.init(this)
        // every command to the camera, its answer, time and bytes: into the log file (shared with "Condividi")
        com.fujixfer.core.PtpSession.wire = java.util.function.Consumer<String> { DebugLog.detail("ptp $it") }
        nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.notif_channel), NotificationManager.IMPORTANCE_LOW))
        prefs = getSharedPreferences("fuji", Context.MODE_PRIVATE)
        metaStore = MetaStore(this)
        // in the log, to tell a drop caused by the phone (screen off, app in background) from one by the camera
        try {
            getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(defaultNetLog)
        } catch (e: Exception) {
            // logging only
        }
        screenOff = !getSystemService(PowerManager::class.java).isInteractive
        registerReceiver(screenLog, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        })
        try {
            @Suppress("DEPRECATION")
            registerReceiver(wifiLog, android.content.IntentFilter().apply {
                addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION)
                addAction(WifiManager.SUPPLICANT_STATE_CHANGED_ACTION)
                addAction(WifiManager.WIFI_STATE_CHANGED_ACTION)
            })
        } catch (e: Exception) {
            DebugLog.detail("无法获取 Android Wi-Fi 事件：${e.message}")
        }
        if (TransferState.meta.isEmpty()) {
            try {
                TransferState.meta.putAll(metaStore.loadMetadata())
            } catch (e: Exception) {
                DebugLog.add("  读取元数据数据库失败：${e.message}")
            }
        }
        Thumbs.init(this)
        Previews.init(this)
        Thumbs.fetcher = { scheduleThumbs() }
        TransferState.deletePhotos = ::requestDelete
        LiveFeed.start = startLiveAction
    }

    private val startLiveAction: () -> Unit = ::startLive

    // Set on the main thread before enqueuing live view so background batches yield at a file boundary.
    @Volatile private var livePending = false

    private fun startLive() {
        val eng = engine ?: return
        val st = TransferState
        if (LiveFeed.current != null || !st.connected || st.connectionLabel == "USB") return
        if (st.busy || st.listing || st.deleting || pendingDownloads.isNotEmpty()) {
            android.widget.Toast.makeText(this, R.string.live_busy, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        livePending = true
        val feed = LiveFeed()
        LiveFeed.current = feed
        io.execute {
            var error = R.string.live_failed
            try {
                if (feed.stopping || engine !== eng || !st.connected) return@execute
                val camera = eng.session().fujiWifi()
                if (camera == null || !camera.isXApp) {
                    error = R.string.live_wifi
                    return@execute
                }
                updateNotification(getString(R.string.live_title), 0, 0, force = true)
                DebugLog.add("开始实时图传，暂停相册读取")
                feed.receive(eng.liveView())
            } catch (e: com.fujixfer.core.FujiLiveView.RestoreFailed) {
                DebugLog.add("图传恢复失败：${e.cause}")
                if (engine !== eng || cancelRequested || !st.connected) return@execute
                try {
                    // CloseSession must travel over the still-bound camera network.
                    eng.close()
                    if (engine !== eng || cancelRequested || !st.connected) return@execute
                    DebugLog.add("图传退出后重新建立相册会话")
                    eng.session()
                    if (engine === eng && st.connected && !cancelRequested)
                        setStatus(getString(R.string.st_connected_n, st.objects.size), steady = true)
                } catch (failure: Exception) {
                    if (engine !== eng || cancelRequested || !st.connected) return@execute
                    DebugLog.add("相册会话重建失败：$failure")
                    loseGallery(eng, e.message.orEmpty())
                }
            } catch (e: Exception) {
                DebugLog.add("实时图传失败：$e")
            } finally {
                livePending = false
                if (engine === eng && st.connected && !cancelRequested) {
                    DebugLog.add("实时图传已结束，恢复相册读取")
                    if (pendingView.get() >= 0 || pendingPreviews.get() != null) io.execute {
                        if (engine === eng && st.connected && !cancelRequested) {
                            runPendingView()
                            runPendingPreviews()
                        }
                    }
                    if (Thumbs.hasRequests()) scheduleThumbs()
                    updateNotification(getString(R.string.notif_connected_n, st.objects.size), 0, 0, force = true)
                }
                android.os.Handler(mainLooper).post {
                    feed.finished = true
                    if (feed.stopping || !st.connected || engine !== eng) {
                        if (LiveFeed.current === feed) LiveFeed.current = null
                    } else {
                        feed.image.value = null
                        feed.status.value = error
                    }
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val cmd = intent ?: return START_NOT_STICKY
        latestStartId = startId
        when (cmd.action) {
            ACTION_PAIR_BLE, ACTION_CONNECT_BLE, ACTION_CONNECT_WIFI, ACTION_CONNECT_USB -> {
                val id = connections.acquire()
                if (id == 0L) {
                    DebugLog.add("连接或断开尚未结束，忽略重复请求")
                    if (owner == 0L) stopSelf(startId)
                    return START_NOT_STICKY
                }
                owner = id
                cancelRequested = false
                TransferState.busy = true
                TransferState.disconnecting = false
                LocationSyncService.pauseForTransfer()
                DebugLog.detail("连接 #$id 开始")
            }
            else -> if (owner == 0L || cancelRequested) {
                if (owner == 0L) stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        when (cmd.action) {
            ACTION_CANCEL -> {
                cancelDownload = true
                pendingDownloads.clear()
            }
            ACTION_STOP_AFTER -> {
                TransferState.stopAfterCurrent = true
                DebugLog.add("» 将在当前文件完成后停止批量传输")
                TransferState.publish()
            }
            ACTION_DISCONNECT -> endConnection(user = true)
            ACTION_CONNECT_WIFI -> {
                foreground("正在连接相机…")
                val ssid = cmd.getStringExtra(EXTRA_SSID).orEmpty()
                val pass = cmd.getStringExtra(EXTRA_PASS).orEmpty()
                io.execute { connect("Wi-Fi") { connectWifiManual(ssid, pass) } }
            }
            ACTION_PAIR_BLE, ACTION_CONNECT_BLE -> {
                foreground("正在通过蓝牙连接相机…")
                val pairNew = cmd.action == ACTION_PAIR_BLE
                io.execute { connect("Wi-Fi") { connectBle(pairNew) } }
            }
            ACTION_CONNECT_USB -> {
                foreground("正在连接 USB…")
                val name = cmd.getStringExtra(EXTRA_USB_NAME).orEmpty()
                io.execute { connect("USB") { connectUsb(name) } }
            }
            ACTION_VIEW -> {
                val h = cmd.getLongExtra(EXTRA_HANDLE, -1)
                if (h >= 0) {
                    viewCancel = false
                    TransferState.viewHandle = h
                    TransferState.viewFile = null
                    TransferState.viewError = ""
                    TransferState.viewDone = 0
                    TransferState.viewTotal = 0
                    TransferState.publish()
                    pendingView.set(h)
                    io.execute { runPendingView() } // during the listing it is served between two groups
                }
            }
            ACTION_PREVIEW -> {
                val hs = cmd.getLongArrayExtra(EXTRA_HANDLES)
                if (hs != null && hs.isNotEmpty()) {
                    pendingPreviews.set(hs)
                    io.execute { runPendingPreviews() } // during the listing it is served between two groups
                }
            }
            ACTION_VIEW_CANCEL -> {
                viewCancel = true
                pendingView.set(-1)
                TransferState.viewHandle = -1
                TransferState.publish()
            }
            ACTION_DOWNLOAD -> {
                foreground("正在下载…")
                val handles = cmd.getLongArrayExtra(EXTRA_HANDLES) ?: LongArray(0)
                pendingDownloads.add(handles)
                // while the list is being read, the listing runs it between two groups (see onIdle)
                if (listing) setStatus(getString(R.string.st_download_requested))
                io.execute { runPendingDownloads() }
            }
        }
        return START_NOT_STICKY
    }

    private val screenLog = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == Intent.ACTION_SCREEN_OFF) {
                screenOff = true
                DebugLog.add("屏幕已关闭")
                DebugLog.add("  " + energyState())
            } else {
                screenOff = false
                DebugLog.add("屏幕已点亮")
            }
        }
    }

    // One request only. The broadcast receiver runs on main, onUnavailable on a connectivity thread.
    private class AssociationProgress {
        @Volatile var attempts = 0
        @Volatile var linked = false
    }

    @Volatile private var association: AssociationProgress? = null
    private val wifiLog = object : android.content.BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            val what = when (i.action) {
                WifiManager.NETWORK_STATE_CHANGED_ACTION -> {
                    val ni = i.getParcelableExtra<android.net.NetworkInfo>(WifiManager.EXTRA_NETWORK_INFO)
                    "网络状态 ${ni?.detailedState} (${ni?.extraInfo ?: ""})"
                }
                WifiManager.SUPPLICANT_STATE_CHANGED_ACTION -> {
                    val st = i.getParcelableExtra<android.net.wifi.SupplicantState>(WifiManager.EXTRA_NEW_STATE)
                    association?.let { progress ->
                        when (st) {
                            android.net.wifi.SupplicantState.ASSOCIATING -> progress.attempts++
                            android.net.wifi.SupplicantState.ASSOCIATED,
                            android.net.wifi.SupplicantState.COMPLETED -> progress.linked = progress.attempts > 0
                            else -> Unit
                        }
                    }
                    val err = i.getIntExtra(WifiManager.EXTRA_SUPPLICANT_ERROR, -1)
                    "supplicant $st" + (if (err >= 0) "，错误 $err" else "")
                }
                WifiManager.WIFI_STATE_CHANGED_ACTION -> "手机 Wi-Fi 状态：${i.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1)}"
                else -> i.action
            }
            DebugLog.detail("Android Wi-Fi: $what")
        }
    }

    override fun onDestroy() {
        destroyed = true
        endConnection()
        try {
            getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(defaultNetLog)
        } catch (e: Exception) {
            // not registered
        }
        try {
            unregisterReceiver(screenLog)
        } catch (e: IllegalArgumentException) {
            // not registered
        }
        try {
            unregisterReceiver(wifiLog)
        } catch (e: IllegalArgumentException) {
            // not registered
        }
        Thumbs.fetcher = null
        TransferState.deletePhotos = null
        if (LiveFeed.start === startLiveAction) {
            LiveFeed.start = null
            LiveFeed.current?.stop()
            LiveFeed.current = null
        }
        io.execute {
            deadlines.shutdown()
            metaStore.close()
        }
        io.shutdown()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ connect

    /** Moments of the connection being made, for one summary line when the first files show; null after it. */
    @Volatile private var phases: MutableList<Pair<String, Long>>? = null

    private fun phase(name: String) {
        phases?.add(name to System.currentTimeMillis())
    }

    /** "tempi della connessione: Bluetooth e abbinamento 1.2 s · … · totale 8.4 s", once per connection. */
    private fun logPhases(last: String) {
        val p = phases ?: return
        phases = null
        p.add(last to System.currentTimeMillis())
        val parts = (1 until p.size).joinToString(" · ") { i ->
            String.format(Locale.ROOT, "%s %.1f s", p[i].first, (p[i].second - p[i - 1].second) / 1000.0)
        }
        DebugLog.add(String.format(Locale.ROOT, "  连接耗时：%s · 总计 %.1f s",
            parts, (p.last().second - p.first().second) / 1000.0))
    }

    private fun connect(label: String, makeConnector: () -> TransferEngine.Connector) {
        stopUsbWatch()
        TransferState.metaScanning = false
        phases = mutableListOf("开始" to System.currentTimeMillis())
        if (cancelRequested) return
        usbMedia = null
        TransferState.busy = true
        TransferState.connected = false
        TransferState.objects = emptyList()
        TransferState.cardCount = 1
        TransferState.cardFilter = 0
        cameraWifiOff = false
        wifiLostAt = 0L
        netUpAt = 0L
        hotspotAt = 0L
        wifiRejoins = 0
        TransferState.connectionLabel = label
        TransferState.cameraName = getString(if (label == "USB") R.string.camera_usb else R.string.camera_label)
        TransferState.connectStep = 0
        TransferState.retryNote = ""
        Thumbs.reset()
        TransferState.previewMissing = emptySet() // another body or mode may have the copies
        setStatus(getString(R.string.st_connecting))
        try {
            acquireLocks()
            listingKey = null
            val connector = duringSetup(makeConnector)
            val key = listingKey
            // a camera already seen answering only the last of several queued requests (X-M5): one at a time at once
            val oneAtATime = key != null && prefs.getBoolean(PREF_NO_QUEUE_PREFIX + key, false)
            if (oneAtATime) DebugLog.add("  逐个请求文件列表：此前连接时检测到相机不支持命令排队")
            val eng = TransferEngine(connector, TransferEngine.Options().apply { listOneAtATime = oneAtATime })
            synchronized(this) {
                if (cancelRequested) throw TransferEngine.CancelledException()
                engine = eng
            }
            if (label == "USB") usbWatch?.start()
            val previous = key?.let { loadListing(it) }
            if (!previous.isNullOrEmpty()) DebugLog.add("  上次列表共 ${previous.size} 个文件，正在检查有效性")
            val started = System.currentTimeMillis()
            var lastSaved = previous?.size ?: 0
            var groupsTried = false
            val days = DayPlan()
            TransferState.dayGroups = emptyList()
            TransferState.wantedDays = emptySet()
            TransferState.unreadByDay = null
            listing = true
            val list = try {
                eng.listObjects(listener(), previous, object : TransferEngine.ListingListener {
                    override fun onPartial(soFar: List<ObjectInfo>, done: Int, total: Int) {
                        if (cancelRequested) throw TransferEngine.CancelledException()
                        TransferState.cardCount = eng.session().fujiWifi()?.cardCount() ?: 1
                        logPhases("首次读取列表")
                        if (!groupsTried) {
                            groupsTried = true
                            days.load(eng, total)
                        }
                        days.check(soFar)
                        TransferState.unreadByDay = days.unread()
                        // keep what was read so far: a connection that drops at 300 of 445 resumes from there
                        if (key != null && done - lastSaved >= 50 && done < total) {
                            saveListing(key, soFar)
                            lastSaved = done
                        }
                        // newest first: show the grid, usable, while the rest of the card is still being read
                        TransferState.objects = soFar.sortedWith(newestFirst)
                        TransferState.sizesKnown = eng.listedWithRealSizes()
                        // Even the last partial callback precedes gallery finalisation. A cached
                        // list may arrive in one callback and immediately trigger direct live view.
                        TransferState.listing = true
                        TransferState.listDone = done
                        TransferState.listTotal = total
                        synchronized(this@TransferService) {
                            if (cancelRequested) throw TransferEngine.CancelledException()
                            TransferState.connected = true
                            TransferState.busy = false
                        }
                        setStatus(getString(R.string.st_listing_n, done, total), steady = true)
                    }

                    override fun priority(): List<Long>? = days.wanted(TransferState.wantedDays)

                    override fun onIdle(): Boolean {
                        if (cancelRequested) throw TransferEngine.CancelledException() // "Disconnetti" during the listing
                        val view = runPendingView()
                        val previews = runPendingPreviews()
                        val downloads = runPendingDownloads()
                        holdWhileScreenOff(eng) // an IOException here is a listing error: reconnect and go on
                        // Thumbnails between two groups (the drops of 2 Nov came with no thumbnail in flight).
                        val thumbs = if (THUMBS_DURING_LISTING) drainThumbsNow() else false
                        return view || previews || downloads || thumbs
                    }
                }).sortedWith(newestFirst)
            } finally {
                listing = false
                TransferState.dayGroups = emptyList()
                TransferState.unreadByDay = null
            }
            DebugLog.add("  列表：${list.size} 个文件，耗时 ${(System.currentTimeMillis() - started) / 1000} 秒")
            if (key != null && eng.listingRefusedQueue()) {
                prefs.edit().putBoolean(PREF_NO_QUEUE_PREFIX + key, true).apply()
                DebugLog.add("  已记录相机不支持命令排队，下次将逐个请求")
            }
            if (key != null) saveListing(key, list)
            if (label == "USB") {
                TransferState.cardCount = eng.session().usbCards()
                usbMedia = UsbMedia(cacheDir, eng, list)
                UsbCamera.log("列表读取完成，文件数=${list.size} 卡槽数=${TransferState.cardCount} " +
                    "各卡槽数量=${list.groupingBy { it.usbSlot }.eachCount()}")
            }
            synchronized(this) {
                if (cancelRequested || engine !== eng || (label == "USB" && usbWatch == null))
                    throw TransferEngine.CancelledException()
                TransferState.objects = list
                TransferState.sizesKnown = eng.listedWithRealSizes()
                TransferState.connected = true
            }
            scheduleThumbs() // requests made during the listing that it did not get to
            PhotoPlaces.save(this, list)
            startPositionScan(eng, list)
            setStatus(getString(R.string.st_connected_n, list.size), steady = true)
            updateNotification(getString(R.string.notif_connected_n, list.size), 0, 0, force = true)
        } catch (e: Exception) {
            if (cancelRequested) return
            if (e is TransferEngine.CancelledException) {
                endConnection()
                return
            }
            logPhases("错误")
            DebugLog.add("异常：$e")
            val detail = e.message ?: e.toString()
            endConnection(message = getString(R.string.st_connect_failed, detail), detail = detail)
        } finally {
            synchronized(this) {
                if (!cancelRequested) {
                    TransferState.listing = false
                    TransferState.busy = false
                    if (label == "Wi-Fi" && (wifiNetwork == null || cameraWifiOff))
                        galleryNetworkLost(getString(R.string.ex_wifi_lost))
                }
                TransferState.publish()
            }
        }
    }

    /** Only interrupt scans, AP waits and setup, never interrupt a file write or graceful exit. */
    private fun <T> duringSetup(block: () -> T): T {
        synchronized(this) {
            if (cancelRequested) throw TransferEngine.CancelledException()
            setupThread = Thread.currentThread()
        }
        try {
            return block()
        } catch (e: InterruptedException) {
            throw TransferEngine.CancelledException()
        } catch (e: SecurityException) {
            throw IOException(getString(R.string.ex_nearby), e)
        } finally {
            synchronized(this) {
                setupThread = null
                if (cancelRequested) Thread.interrupted()
            }
        }
    }

    private val newestFirst = compareByDescending<ObjectInfo> { it.captureDate }.thenByDescending { it.filename }

    /**
     * Days of the card as XApp builds its gallery: 0xD621 gives the handles in gallery order (newest day first)
     * and the 0x9053 counts split that list into days, in order. The days show at once with grey cells for the
     * files not read yet, and the days on screen are read first. Every file read is checked against its
     * expected day: one miss and the priority is dropped (the days still show, files come newest first).
     */
    private inner class DayPlan {
        private var dayOf: Map<Long, String> = emptyMap()
        private var handlesOf: Map<String, List<Long>> = emptyMap()
        private var trusted = false

        fun load(eng: TransferEngine, total: Int) {
            val fuji = try {
                eng.session().fujiWifi()
            } catch (e: IOException) {
                null
            } ?: return
            val groups = fuji.dateGroups()
            if (groups.isEmpty()) return
            val parsed = groups.map { DayGroup(it.date.filter { c -> c.isDigit() }.take(8), it.count) }
            val sum = parsed.sumOf { it.count }
            if (sum != total || parsed.any { it.day.length < 8 }) {
                DebugLog.add("  已忽略相机日期分组：合计 $sum，预期 $total，或日期无法解析")
                return
            }
            TransferState.dayGroups = parsed.groupBy { it.day }.map { (d, g) -> DayGroup(d, g.sumOf { it.count }) }
                .sortedByDescending { it.day }
            val handles = fuji.importHandles()
            if (handles.size != total) {
                DebugLog.add("  相册已按日期分组，共 ${parsed.size} 天（缺少 0xD621，无法优先读取）")
                return
            }
            val d = HashMap<Long, String>()
            val h = HashMap<String, MutableList<Long>>()
            var i = 0
            for (g in parsed) { // same order as the camera sends both lists
                for (k in 0 until g.count) {
                    val handle = handles[i++]
                    d[handle] = g.day
                    h.getOrPut(g.day) { ArrayList() }.add(handle)
                }
            }
            dayOf = d
            handlesOf = h
            trusted = true
            DebugLog.add("  相册已按日期分组，共 ${parsed.size} 天，文件按 XApp 方式匹配日期")
        }

        private val read = HashSet<Long>()
        private var misses = 0
        private var edge = 0

        private fun nextDays(a: String, b: String): Boolean = try {
            val f = java.time.format.DateTimeFormatter.BASIC_ISO_DATE
            Math.abs(java.time.LocalDate.parse(a, f).toEpochDay() - java.time.LocalDate.parse(b, f).toEpochDay()) == 1L
        } catch (e: java.time.format.DateTimeParseException) {
            false
        }

        /**
         * Files read should be on the day 0x9053/0xD621 put them on. A wrong guess only changes which files are
         * read first, so a few misses are tolerated; past 5% of what was read the priority is dropped.
         */
        fun check(soFar: List<ObjectInfo>) {
            for (o in soFar) {
                if (!read.add(o.handle) || !trusted) continue
                val day = dayOf[o.handle]
                val actual = o.captureDate.take(8)
                if (day == actual) continue
                // on 3 Nov two shots of 31 Oct sat at the start of 1 Nov: a neighbour day only changes which
                // files come first, it does not make the mapping wrong
                if (day != null && nextDays(actual, day)) {
                    if (edge++ == 0) DebugLog.add("  ${o.filename} 拍摄于 $actual，相册归入相邻日期 $day（允许）")
                    continue
                }
                misses++
                if (misses <= 3) DebugLog.add("  ${o.filename}（句柄 ${o.handle}）拍摄于 $actual，相册归入 $day")
                if (misses > 2 && misses * 20 > read.size) {
                    trusted = false
                    DebugLog.add("  相册日期：共 ${read.size} 个文件，$misses 个日期不符，已停用优先读取")
                }
            }
        }

        /**
         * Files still to read per gallery day. A shot of 31 Oct that the gallery puts in 1 Nov shows on 31 Oct
         * once read, but it was one of 1 Nov's cells: counting by handle, 1 Nov's grey cells go away when all its
         * handles are read, instead of waiting for files dated 1 Nov that will never come.
         */
        fun unread(): Map<String, Int>? {
            if (handlesOf.isEmpty()) return null
            return handlesOf.mapValues { (_, hs) -> hs.count { it !in read } }
        }

        /** Not-yet-read handles of the days on screen (at most 60 at a time). */
        fun wanted(days: Set<String>): List<Long>? {
            if (!trusted || days.isEmpty()) return null
            val out = ArrayList<Long>()
            for (d in days) {
                for (h in handlesOf[d].orEmpty()) {
                    if (h in read) continue
                    out.add(h)
                    if (out.size >= 60) return out
                }
            }
            return out
        }
    }

    /** Identifies the camera for the listing cache; set by the connector before the session opens. */
    @Volatile private var listingKey: String? = null

    private fun listingFile(key: String) = listingFile(this, key)

    private fun loadListing(key: String): List<ObjectInfo>? = cachedListing(this, key)

    private fun saveListing(key: String, list: List<ObjectInfo>) {
        try {
            listingFile(key).writeText(list.joinToString("\n") { it.toLine() })
        } catch (e: IOException) {
            DebugLog.add("  保存列表失败：${e.message}")
        }
    }

    // ------------------------------------------------------------------ Bluetooth + Wi-Fi

    /**
     * Same sequence as XApp: find the body over Bluetooth, pair or re-authenticate, ask it to start its
     * access point (InCameraViewing), read SSID/password/BSSID and join that network.
     */
    private fun connectBle(pairNew: Boolean): TransferEngine.Connector {
        LocationSyncService.awaitRelease()
        checkBlePermissions()
        checkWifiEnabled()
        DebugLog.add("手机 ${Build.MANUFACTURER} ${Build.MODEL}，Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        DebugLog.add("  " + energyState())
        val stored = FujiBle.Pairing.parse(prefs.getString(PREF_PAIRING, null))
        DebugLog.add("已保存的配对： " + (stored?.let { "${if (it.red) "RED" else "legacy"} ${it.name} ${it.address}" } ?: "无"))
        val phone = phoneName()
        val (link, pairing) = if (pairNew) pairNewCamera(phone) else connectKnownCamera(stored, phone)
        phase("蓝牙连接与配对")
        if (cancelRequested) throw TransferEngine.CancelledException()
        blePairing = pairing
        TransferState.cameraName = pairing.name.ifEmpty { "Camera" }
        TransferState.connectStep = 1
        TransferState.publish()
        listingKey = "ble-" + pairing.address
        if (stored?.address != pairing.address) LocationSyncService.disable(this)
        prefs.edit().putString(PREF_PAIRING, pairing.serialize()).apply()
        TransferState.publish()
        launchAndJoin(link, pairing.red)
        phase("已连接相机网络")
        return wifiConnector(bluetoothHandoff = true, name = phone)
    }

    /** Registration from scratch: the camera must be showing "pairing" in its Bluetooth settings. */
    private fun pairNewCamera(phone: String): Pair<BleGattLink, FujiBle.Pairing> {
        setStatus(getString(R.string.st_pair_search))
        val found = BleScanner.find(this, 60_000) { it.pairingMode } ?: throw IOException(getString(R.string.ex_no_pairing_camera))
        setStatus(getString(R.string.st_found_linking))
        val link = openBle(found.device, 3, 15_000)
        return link to FujiBle.pair(link, found.advert, phone, bleLog)
    }

    /**
     * Camera already paired with this phone, by this app or by XApp. Tries the devices the phone already
     * knows first (XApp may hold the link, and then the camera does not advertise), then scans.
     */
    private fun connectKnownCamera(stored: FujiBle.Pairing?, phone: String): Pair<BleGattLink, FujiBle.Pairing> {
        setStatus(getString(R.string.st_known_search))
        var lastError: IOException? = null
        for (dev in BleScanner.knownCandidates(this, stored?.address)) {
            if (cancelRequested) throw TransferEngine.CancelledException()
            val already = BleScanner.isConnected(this, dev)
            val name = try { dev.name } catch (e: SecurityException) {
                throw IOException(getString(R.string.ex_nearby), e)
            }
            setStatus(getString(if (already) R.string.st_trying_linked else R.string.st_trying, name ?: dev.address))
            val link = try {
                openBle(dev, 1, if (already) 10_000 else 8_000)
            } catch (e: IOException) {
                DebugLog.add("候选设备 ${dev.address} 无法连接：${e.message}")
                lastError = e
                continue
            }
            try {
                return link to handshake(link, stored, dev.address, name ?: "", phone)
            } catch (e: IOException) {
                DebugLog.add("已跳过候选设备 ${dev.address}：${e.message}")
                lastError = e
                closeBle()
            }
        }
        if (cancelRequested) throw TransferEngine.CancelledException()
        setStatus(getString(R.string.st_ble_search))
        val found = BleScanner.find(this, 30_000) { adv ->
            stored == null || stored.matches(adv) || stored.address.equals(adv.address, ignoreCase = true)
        } ?: throw lastError ?: IOException(getString(R.string.ex_ble_not_found))
        setStatus(getString(R.string.st_found_linking))
        val link = openBle(found.device, 3, 15_000)
        // A legacy body in pairing mode advertises the key for this registration. The saved key
        // can be stale after the camera has been paired again, even when its address is unchanged.
        // Re-register from the live advert instead of authenticating with that old key.
        if (found.advert.pairingMode && found.advert.red && stored == null) {
            return link to FujiBle.pair(link, found.advert, phone, bleLog)
        }
        if (found.advert.pairingMode && !found.advert.red && found.advert.pairingKey != null) {
            DebugLog.add("相机处于配对模式，正在更新传统配对记录")
            return link to FujiBle.pair(link, found.advert, phone, bleLog)
        }
        return link to handshake(link, stored, found.device.address, found.advert.name, phone)
    }

    /** True from the camera's "access point off" notification until it reports it on again. */
    @Volatile private var cameraWifiOff = false

    /**
     * The camera keeps notifying its access-point state over Bluetooth while the photos move over Wi-Fi: when it
     * turns the access point off, say so (it is the camera ending the link, not the phone) and skip the dead
     * network on the next connection.
     */
    private fun watchBle(uuid: String, value: ByteArray) {
        if (uuid != FujiBle.CH_AP_STATE.uppercase(Locale.ROOT) || value.size < 2) return
        val state = (value[0].toInt() and 0xFF) or ((value[1].toInt() and 0xFF) shl 8)
        val up = state == FujiBle.AP_LAUNCHED || state == FujiBle.AP_LAUNCHED_RESERVED_TRANSFER
        if (state == FujiBle.AP_NOT_LAUNCHED && !cameraWifiOff && TransferState.connected) {
            DebugLog.add("» 相机已关闭 Wi-Fi（蓝牙通知 0x${Integer.toHexString(state)}）")
        }
        cameraWifiOff = !up
        if (state == FujiBle.AP_NOT_LAUNCHED) {
            joining?.completeExceptionally(IOException(getString(R.string.ex_wifi_lost)))
            galleryNetworkLost("相机热点已关闭")
        }
    }

    private fun handshake(link: BleGattLink, stored: FujiBle.Pairing?, address: String, name: String, phone: String) =
        if (stored != null && stored.address.equals(address, ignoreCase = true)) {
            FujiBle.reconnect(link, stored, phone, bleLog)
        } else {
            FujiBle.adopt(link, address, name, phone, bleLog) // pairing made by XApp: reuse it
        }

    private fun openBle(device: BluetoothDevice, attempts: Int, timeoutMs: Long): BleGattLink {
        closeBle()
        var last: IOException? = null
        for (attempt in 1..attempts) {
            if (cancelRequested) throw TransferEngine.CancelledException()
            val l = BleGattLink(this, device)
            ble = l
            l.onNotify = { uuid, value ->
                synchronized(this) {
                    if (ble === l && !cancelRequested) watchBle(uuid, value)
                }
            }
            try {
                l.connect(timeoutMs)
                if (cancelRequested) throw TransferEngine.CancelledException()
                return l
            } catch (e: IOException) {
                DebugLog.add("BLE 连接失败（第 $attempt 次）：${e.message}")
                closeBle()
                if (cancelRequested) throw TransferEngine.CancelledException()
                last = e
                if (attempt < attempts) Thread.sleep(800)
            }
        }
        throw last ?: IOException(getString(R.string.ex_ble_link))
    }

    private fun closeBle() {
        val link = synchronized(this) { ble.also { ble = null } }
        link?.close()
    }

    private class WifiRequestEnded(message: String) : IOException(message)

    private fun checkWifiEnabled() {
        if (applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled != true)
            throw IOException(getString(R.string.ex_wifi_off))
    }

    private fun launchAndJoin(link: BleGattLink, red: Boolean) {
        for (attempt in 1..3) {
            if (cancelRequested) throw TransferEngine.CancelledException()
            checkWifiEnabled()
            // Query the AP state again on every retry. It can expire while Android is still
            // searching. launchWifi also refreshes the credentials after a restart.
            TransferState.connectStep = 1
            setStatus(getString(if (attempt > 1 && cameraWifiOff) R.string.st_wifi_relaunch else R.string.cg_wifi))
            val c = FujiBle.launchWifi(link, red, 25_000, bleLog)
            cameraWifiOff = false
            if (attempt == 1) phase("相机已开启 Wi-Fi")
            waitForCameraHotspot(refreshScan = c.passphrase.isEmpty() || attempt > 1)
            if (cancelRequested) throw TransferEngine.CancelledException()
            TransferState.connectStep = 2
            setStatus(getString(if (attempt == 1) R.string.st_joining else R.string.st_wifi_retry, c.ssid))
            val secure = c.passphrase.isNotEmpty()
            try {
                joinCameraWifi(c.ssid, PatternMatcher.PATTERN_LITERAL, c.passphrase, c.bssid, attempt)
                return
            } catch (e: IOException) {
                if (cancelRequested || e is TransferEngine.CancelledException) throw TransferEngine.CancelledException()
                if (e is WifiRequestEnded || e.cause is SecurityException || attempt == 3 || !link.isConnected) throw e
                checkWifiEnabled()
                DebugLog.add("Wi-Fi 第 $attempt 次连接失败（${e.message}），重新检查相机热点")
                try {
                    Thread.sleep(if (secure) 800 else 3000)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw TransferEngine.CancelledException()
                }
            }
        }
    }

    /**
     * Do not let Android join a just-started camera AP through a lingering request or its saved open network
     * before the camera's wireless service is ready. Cancels the old network request, waits, then lets the
     * caller request the network fresh.
     */
    private fun waitForCameraHotspot(refreshScan: Boolean) {
        unregisterNetwork()
        hotspotAt = android.os.SystemClock.elapsedRealtime()
        // On a repeat join Android may reuse a scan from the previous AP lifetime.
        // Refresh during the normal settle window. No scan results or new permissions are needed.
        if (refreshScan && checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            @Suppress("DEPRECATION")
            val started = runCatching { applicationContext.getSystemService(WifiManager::class.java)?.startScan() }.getOrNull()
            DebugLog.detail("相机热点已开启，系统接受 Wi-Fi 扫描请求=${started == true}")
        }
        DebugLog.add("等待相机热点稳定后再加入（${WIFI_JOIN_SETTLE_MS} ms）")
        try {
            Thread.sleep(WIFI_JOIN_SETTLE_MS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw TransferEngine.CancelledException()
        }
        if (cancelRequested) throw TransferEngine.CancelledException()
    }

    private fun checkBlePermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            val missing = listOf(android.Manifest.permission.BLUETOOTH_SCAN, android.Manifest.permission.BLUETOOTH_CONNECT)
                .any { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (missing) throw IOException(getString(R.string.ex_nearby))
        } else {
            if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                throw IOException(getString(R.string.ex_location_perm))
            }
            val lm = getSystemService(LocationManager::class.java)
            if (lm != null && !lm.isLocationEnabled) {
                throw IOException(getString(R.string.ex_location_on))
            }
        }
    }

    private fun phoneName() = cameraDeviceName(this)

    // ------------------------------------------------------------------ Wi-Fi

    /** Manual mode: the camera's Wi-Fi was started from its own menu. */
    private fun connectWifiManual(ssidPrefix: String, passphrase: String): TransferEngine.Connector {
        checkWifiEnabled()
        listingKey = "wifi-" + ssidPrefix.ifBlank { "rete-attuale" }
        TransferState.connectStep = 2
        if (ssidPrefix.isBlank()) {
            // The user already joined the camera in system settings: use that Wi-Fi network.
            val cm = getSystemService(ConnectivityManager::class.java)
            @Suppress("DEPRECATION")
            val existing = cm.allNetworks.firstOrNull {
                cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true &&
                    cameraIpv4(cm.getLinkProperties(it))
            } ?: throw IOException(getString(R.string.ex_no_wifi))
            wifiNetwork = existing
        } else {
            TransferState.connectStep = 2
            setStatus(getString(R.string.cg_join))
            joinCameraWifi(ssidPrefix, PatternMatcher.PATTERN_PREFIX, passphrase, "")
        }
        return wifiConnector(bluetoothHandoff = false)
    }

    /** Requests the camera's Wi-Fi as a private network: Android keeps it up even without Internet. */
    private fun joinCameraWifi(ssid: String, pattern: Int, passphrase: String, address: String, attempt: Int = 1) {
        val cm = getSystemService(ConnectivityManager::class.java)
        unregisterNetwork()
        val secure = passphrase.isNotEmpty()
        val bssid = CameraNetwork.requestedBssid(address, secure, attempt)
        val timeout = CameraNetwork.timeoutMs(secure, address, attempt)
        val ready = CompletableFuture<Network>()
        if (cancelRequested) throw TransferEngine.CancelledException()
        // Some phones already joined the AP via system settings. Only reuse a network
        // whose own WifiInfo exposes both identifiers. Redacted details cannot match.
        @Suppress("DEPRECATION")
        val existing = if (address.isEmpty() || attempt > 1) null else cm.allNetworks.firstOrNull { network ->
            if (network == releasedNetwork) return@firstOrNull false
            val nc = cm.getNetworkCapabilities(network) ?: return@firstOrNull false
            val info = nc.transportInfo as? android.net.wifi.WifiInfo ?: return@firstOrNull false
            nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !nc.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                CameraNetwork.matches(ssid, address, info.ssid, info.bssid) && cameraIpv4(cm.getLinkProperties(network))
        }
        // BLE already supplies a complete SSID. A pattern forces fresh approval even for a known AP.
        DebugLog.detail("相机设备网络请求：匹配方式=$pattern，指定热点=${bssid.isNotEmpty()}，WPA2=${passphrase.isNotEmpty()}")
        val builder = WifiNetworkSpecifier.Builder()
        if (pattern == PatternMatcher.PATTERN_LITERAL) builder.setSsid(ssid)
        else builder.setSsidPattern(PatternMatcher(ssid, pattern))
        if (bssid.isNotEmpty()) builder.setBssid(MacAddress.fromString(bssid))
        if (passphrase.isNotEmpty()) builder.setWpa2Passphrase(passphrase)
        val specifier = builder.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val requestAt = android.os.SystemClock.elapsedRealtime()
        val progress = AssociationProgress()
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var candidate: Network? = null
            private var lost = false

            override fun onAvailable(network: Network) {
                synchronized(this@TransferService) {
                    if (netCallback !== this || cancelRequested || lost || ready.isDone ||
                        (existing != null && network != existing)) return
                    candidate = network
                    DebugLog.detail("Android 已选择相机网络 $network，等待 IPv4")
                    if (!TransferState.connected) setStatus(getString(R.string.st_camera_ip))
                    deadlines.schedule({
                        if (netCallback === this && candidate == network)
                            ready.completeExceptionally(IOException(getString(R.string.ex_camera_ip)))
                    }, 5, TimeUnit.SECONDS)
                }
            }

            override fun onLost(network: Network) {
                synchronized(this@TransferService) {
                    if (netCallback !== this || candidate != network || cancelRequested) return
                    lost = true
                    DebugLog.add("  手机已断开相机网络 (onLost)")
                    wifiNetwork = null
                    wifiLostAt = System.currentTimeMillis()
                    ready.completeExceptionally(IOException(getString(R.string.ex_wifi_lost)))
                    galleryNetworkLost("Android onLost")
                }
            }

            // What the phone does with the camera network, to tell a drop on the phone side from one on the camera
            // side: the drops of 3 Nov came 18.1 s after onAvailable, both times, with the network still up.
            private var lastAddr = ""
            private var lastRssiLog = 0L

            private var dhcpLogged = false

            override fun onLinkPropertiesChanged(network: Network, lp: android.net.LinkProperties) {
                synchronized(this@TransferService) {
                    if (netCallback !== this || candidate != network || lost || cancelRequested) return
                    if (!ready.isDone && cameraIpv4(lp)) {
                        wifiNetwork = network
                        wifiLostAt = 0L
                        netUpAt = System.currentTimeMillis()
                        DebugLog.wifiJoinedAt = netUpAt
                        DebugLog.detail("相机网络 IPv4 就绪：$network")
                        ready.complete(network)
                    }
                }
                DebugLog.detail("相机网络属性：$lp")
                val addr = lp.linkAddresses.joinToString { it.toString() }
                if (addr != lastAddr) {
                    // the "type A" drop (18.1 s after joining): the phone removed the address and got it back
                    // 40 ms later (3 Nov, 16:41 and 16:53), so the age says whether it is the same event
                    val age = if (netUpAt > 0) "，连接后 ${(System.currentTimeMillis() - netUpAt) / 100 / 10.0} 秒" else ""
                    DebugLog.add("  相机网络地址： ${addr.ifEmpty { "无" }} (${lp.interfaceName})$age")
                }
                lastAddr = addr
                if (!dhcpLogged && addr.isNotEmpty()) {
                    dhcpLogged = true
                    logDhcp(lp)
                }
            }

            private var lastCaps = ""
            private var lastCapsLog = 0L

            override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) {
                val now = System.currentTimeMillis()
                // in the file: every change (at most one a second while only the signal moves)
                val w = nc.transportInfo as? android.net.wifi.WifiInfo
                synchronized(this@TransferService) {
                    if (netCallback !== this || candidate != network || lost || cancelRequested) return
                    if (w != null) lastWifi = w
                }
                val caps = nc.toString().replace(Regex("SignalStrength: -?\\d+"), "")
                if (caps != lastCaps || now - lastCapsLog >= 1000) {
                    DebugLog.detail("相机网络：信号 ${w?.rssi} dBm，速率 ${w?.linkSpeed} Mbit/s " +
                        "（接收 ${w?.rxLinkSpeedMbps}，发送 ${w?.txLinkSpeedMbps}），" +
                        "${w?.frequency} MHz" + (if (caps != lastCaps) " · $nc" else ""))
                    lastCaps = caps
                    lastCapsLog = now
                }
                if (now - lastRssiLog < 5000) return
                lastRssiLog = now
                val rssi = (nc.transportInfo as? android.net.wifi.WifiInfo)?.rssi
                DebugLog.add("  相机网络信号： ${rssi ?: "?"} dBm, ${nc.linkDownstreamBandwidthKbps / 1000} Mbit/s")
            }

            override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
                if (netCallback !== this || wifiNetwork != network) return
                DebugLog.add("  相机网络：" + (if (blocked) "系统已阻止应用访问（可能因省电或后台限制）" else "系统已恢复应用访问"))
            }

            override fun onLosing(network: Network, maxMsToLive: Int) {
                if (netCallback !== this || wifiNetwork != network) return
                DebugLog.add("  手机将在 $maxMsToLive ms 后离开相机网络")
            }

            override fun onUnavailable() {
                if (netCallback !== this || ready.isDone) return
                val elapsed = android.os.SystemClock.elapsedRealtime() - requestAt
                DebugLog.add("系统未提供相机网络 (onUnavailable)，等待 $elapsed ms，关联 ${progress.attempts} 次")
                val failure = if (elapsed + 500 >= timeout) {
                    // Preserve the exact-SSID fallback for protected APs with a stale BSSID.
                    val msg = getString(R.string.ex_wifi_timeout)
                    if (secure && attempt == 1 && bssid.isNotEmpty()) IOException(msg) else WifiRequestEnded(msg)
                } else if (pattern == PatternMatcher.PATTERN_LITERAL &&
                    CameraNetwork.retryAssociation(attempt, progress.attempts, progress.linked)) {
                    // launchAndJoin will release this request, re-check the BLE hotspot and scan
                    // again. An explicit USER_REJECT below still takes precedence.
                    IOException(getString(R.string.ex_wifi_lost))
                } else WifiRequestEnded(getString(R.string.ex_net_refused))
                ready.completeExceptionally(failure)
            }
        }
        joining = ready
        requestedNetwork = existing == null
        netCallback = cb
        val failure = CompletableFuture<Int>()
        val stopWatching = if (existing == null) watchLocalOnlyFailures(specifier) { reason ->
            if (reason == WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_USER_REJECT) {
                failure.obtrudeValue(reason)
                ready.completeExceptionally(WifiRequestEnded(getString(R.string.ex_wifi_rejected)))
            } else failure.complete(reason)
        } else null
        try {
            if (cancelRequested) throw TransferEngine.CancelledException()
            if (pattern == PatternMatcher.PATTERN_LITERAL && cameraWifiOff) throw IOException(getString(R.string.ex_wifi_lost))
            if (existing != null) {
                DebugLog.add("已连接相机热点，复用匹配的 Wi-Fi 网络")
                cm.registerNetworkCallback(NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
                ready.get(6, TimeUnit.SECONDS)
            } else {
                association = progress
                cm.requestNetwork(request, cb, timeout)
                ready.get(timeout + 5000L, TimeUnit.MILLISECONDS)
            }
        } catch (e: Exception) {
            unregisterNetwork()
            if (cancelRequested || e is InterruptedException || e.cause is TransferEngine.CancelledException)
                throw TransferEngine.CancelledException()
            // Android can deliver onUnavailable just before the detailed failure callback.
            if (stopWatching != null && e is java.util.concurrent.ExecutionException) {
                try {
                    val reason = failure.get(250, TimeUnit.MILLISECONDS)
                    if (reason == WifiManager.STATUS_LOCAL_ONLY_CONNECTION_FAILURE_USER_REJECT)
                        throw WifiRequestEnded(getString(R.string.ex_wifi_rejected))
                    if (reason in 1..5) throw IOException(resources.getStringArray(R.array.wifi_failures)[reason - 1], e)
                } catch (_: java.util.concurrent.TimeoutException) {
                    // No explicit rejection. The AP may still be starting.
                }
            }
            if (e.cause is WifiRequestEnded) throw e.cause as WifiRequestEnded
            if (e is java.util.concurrent.TimeoutException) {
                if (existing != null) throw IOException(getString(R.string.ex_wifi_lost))
                throw WifiRequestEnded(getString(R.string.ex_wifi_timeout))
            }
            if (e is IOException) throw e
            if (e is SecurityException) throw IOException(getString(R.string.ex_nearby), e)
            throw IOException(e.cause?.message ?: getString(R.string.ex_wifi_timeout), e)
        } finally {
            if (association === progress) association = null
            stopWatching?.invoke()
            joining = null
        }
    }

    /** Last Wi-Fi details Android gave for the camera network (from onCapabilitiesChanged). */
    @Volatile private var lastWifi: android.net.wifi.WifiInfo? = null

    /**
     * The camera link as Android describes it: band, standard, speeds in both directions, signal. Android reports
     * the speeds it negotiated, not what goes through; values it does not know come as -1.
     */
    private fun wifiLinkSummary(): String {
        val w = lastWifi ?: return "无法获取 Wi-Fi 连接信息"
        val std = if (Build.VERSION.SDK_INT >= 30) when (w.wifiStandard) {
            android.net.wifi.ScanResult.WIFI_STANDARD_LEGACY -> "802.11a/b/g"
            android.net.wifi.ScanResult.WIFI_STANDARD_11N -> "802.11n"
            android.net.wifi.ScanResult.WIFI_STANDARD_11AC -> "802.11ac"
            android.net.wifi.ScanResult.WIFI_STANDARD_11AX -> "802.11ax"
            else -> "标准 ${w.wifiStandard}"
        } else "标准未知"
        return "相机 Wi-Fi：${w.frequency} MHz，$std，接收 ${w.rxLinkSpeedMbps} Mbit/s，" +
            "发送 ${w.txLinkSpeedMbps} Mbit/s，信号 ${w.rssi} dBm"
    }
    @Volatile private var netUpAt = 0L

    /**
     * The camera's DHCP terms, once per Wi-Fi join. Hypothesis for the 18.1 s drop (not verified): a DHCP lease of
     * about 36 s, renewed by the phone at half of it, and the renewal going wrong. WifiManager.dhcpInfo is
     * deprecated and may describe another network; the log says what it reports, nothing more.
     */
    private fun logDhcp(lp: android.net.LinkProperties) {
        try {
            fun ip(v: Int) = "${v and 0xFF}.${(v shr 8) and 0xFF}.${(v shr 16) and 0xFF}.${(v shr 24) and 0xFF}"
            val server = if (Build.VERSION.SDK_INT >= 30) lp.dhcpServerAddress?.hostAddress ?: "?" else "?"
            @Suppress("DEPRECATION")
            val d = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).dhcpInfo
            val lease = if (d != null && d.leaseDuration > 0) "${d.leaseDuration} s" else "未提供"
            DebugLog.add("  相机 DHCP：服务器 $server，WifiManager 租期 $lease，" +
                "地址 ${d?.let { ip(it.ipAddress) } ?: "?"}, 服务器 ${d?.let { ip(it.serverAddress) } ?: "?"}")
        } catch (e: Exception) {
            DebugLog.add("  相机 DHCP：读取失败（${e.message}）")
        }
    }

    private fun netAge() = if (netUpAt > 0) "（相机网络已连接 ${(System.currentTimeMillis() - netUpAt) / 100 / 10.0} 秒）" else ""

    /** The phone's own default network (home Wi-Fi, mobile data): a change there at the moment of a drop is a clue. */
    private val defaultNetLog = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, nc: NetworkCapabilities) {
            val kind = when {
                nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "移动数据"
                else -> "其他"
            }
            val key = "$network/$kind"
            if (key != lastDefault) DebugLog.add("  手机默认网络：$kind")
            lastDefault = key
        }

        override fun onLost(network: Network) {
            DebugLog.add("  手机默认网络已断开")
            lastDefault = ""
        }
    }
    private var lastDefault = ""

    /** Android 14+: the reason the system gives when a local-only Wi-Fi connection fails. */
    private fun watchLocalOnlyFailures(expected: WifiNetworkSpecifier, onFailure: (Int) -> Unit): (() -> Unit)? {
        if (Build.VERSION.SDK_INT < 34) return null
        val wm = applicationContext.getSystemService(WifiManager::class.java) ?: return null
        val l = WifiManager.LocalOnlyConnectionFailureListener { spec, reason ->
            if (spec == expected) {
                DebugLog.add("  Android：相机本地网络连接失败，原因 $reason")
                onFailure(reason)
            }
        }
        try {
            wm.addLocalOnlyConnectionFailureListener(mainExecutor, l)
            return { runCatching { wm.removeLocalOnlyConnectionFailureListener(l) } }
        } catch (e: Exception) {
            return null
        }
    }

    private fun cameraIpv4(lp: android.net.LinkProperties?): Boolean {
        val host = android.net.InetAddresses.parseNumericAddress(CAMERA_HOST)
        return lp?.linkAddresses?.any {
            it.address is java.net.Inet4Address && it.prefixLength > 0 &&
                android.net.IpPrefix(it.address, it.prefixLength).contains(host)
        } == true
    }

    private fun unregisterNetwork() {
        val registered = synchronized(this) {
            if (requestedNetwork) wifiNetwork?.let { releasedNetwork = it }
            requestedNetwork = false
            wifiNetwork = null
            lastWifi = null
            netCallback.also { netCallback = null }
        }
        registered?.let {
            try {
                getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it)
            } catch (e: Exception) {
                // already unregistered
            }
        }
    }

    /**
     * PTP/IP session on the camera network, set up the way XApp and fudge do it (see FujiWifi): handshake,
     * OpenSession, wait for access, then pick the function (ClientState). If the access point went away,
     * ask for it again over Bluetooth.
     *
     * @param bluetoothHandoff true when the Wi-Fi was started over Bluetooth (XApp mode on recent bodies)
     */
    private fun wifiConnector(bluetoothHandoff: Boolean, name: String = phoneName()): TransferEngine.Connector {
        val guid = FujiTcpLink.FUJI_CLIENT_GUID.clone() // the camera requires exactly this GUID (see FujiTcpLink)
        val options = FujiTcpLink.Options().apply {
            onWaitingForCamera = Runnable {
                setStatus(getString(R.string.st_cam_waiting))
            }
            onTrace = java.util.function.Consumer { DebugLog.add("  $it") }
        }
        val fujiOptions = FujiWifi.Options().apply { this.bluetoothHandoff = bluetoothHandoff }
        val progress = object : FujiWifi.Progress {
            override fun trace(message: String) = DebugLog.add("  $message")

            override fun waitingForAccess() =
                setStatus(getString(R.string.st_cam_access))

            override fun slowModeChange() =
                setStatus(getString(R.string.st_cam_switching))

            override fun cardSwitchFailed(cause: IOException) {
                engine?.let { loseGallery(it, "切换卡槽：${cause.message}") }
            }
        }
        return object : TransferEngine.Connector {
            private var first = true

            override fun cancelOpening() = options.cancelOpening()

            override fun connect() = duringSetup {
                if (!first) {
                    if (wifiRejoins >= MAX_WIFI_REJOINS) {
                        val reason = getString(R.string.ex_wifi_loop)
                        endConnection(message = reason, detail = reason)
                        throw TransferEngine.FatalConnectionException(reason)
                    }
                    wifiRejoins++
                    DebugLog.add("本次连接自动恢复 $wifiRejoins / $MAX_WIFI_REJOINS")
                }
                first = false
                val cm = getSystemService(ConnectivityManager::class.java)
                fun usable(n: Network) = wifiNetwork == n && !cameraWifiOff &&
                    cm.getNetworkCapabilities(n) != null && cameraIpv4(cm.getLinkProperties(n))
                val net = wifiNetwork?.takeIf(::usable) ?: rejoinViaBle()
                options.networkValid = java.util.function.BooleanSupplier { usable(net) }
                TransferState.connectStep = 3
                setStatus(getString(R.string.st_session_opening))
                if (bluetoothHandoff && hotspotAt != 0L) {
                    val wait = CameraNetwork.remainingSettleMs(android.os.SystemClock.elapsedRealtime() - hotspotAt)
                    if (wait > 0) {
                        DebugLog.add("快速入网，等待相机服务稳定 $wait ms")
                        Thread.sleep(wait)
                    }
                }
                val session = try {
                    FujiTcpLink.openSession(
                        net.socketFactory, CAMERA_HOST, FujiTcpLink.DEFAULT_PORT, guid, name, options, fujiOptions, progress,
                    )
                } catch (e: IOException) {
                    if (cancelRequested) throw TransferEngine.CancelledException()
                    // An aborted mode switch can precede Android onLost by several seconds.
                    if (bluetoothHandoff && (e is java.net.SocketException || !usable(net))) {
                        unregisterNetwork()
                        if (wifiLostAt == 0L) wifiLostAt = System.currentTimeMillis()
                    }
                    throw e
                }
                phase("PTP 会话与相册")
                val f = session.fujiWifi()
                val mode = if (f?.isXapp == true) "XApp (ClientState 20)" else "传统模式 (ClientState ${f?.clientMode()})"
                DebugLog.add("  富士会话就绪：模式 $mode，相机状态 ${f?.cameraState()}，对象数 ${f?.objectCount()}")
                setStatus(getString(R.string.st_session_open), steady = true)
                session
            }
        }
    }

    private fun rejoinViaBle(): Network {
        val link = ble?.takeIf { it.isConnected } ?: throw IOException(getString(R.string.ex_wifi_lost))
        checkWifiEnabled()
        // Drop the old callback first: while it is registered Android keeps retrying the camera SSID as soon
        // as its beacon appears, joining the AP before the camera is ready and feeding the reconnect loop.
        unregisterNetwork()
        // The camera shuts its AP off ~3.2-3.4 s after the phone leaves. Joining just before that
        // made the join fail, which made the app ask for the AP again in a loop.
        val lost = wifiLostAt
        if (!cameraWifiOff && lost > 0) {
            val wait = WIFI_SETTLE_MS - (System.currentTimeMillis() - lost)
            if (wait > 0) {
                DebugLog.add("等待 ${wait} ms 让相机热点稳定后再恢复（第 $wifiRejoins 次）")
                try {
                    Thread.sleep(wait)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw TransferEngine.CancelledException()
                }
                if (cancelRequested) throw TransferEngine.CancelledException()
            }
        }
        // Stay on the current screen/step: a recovery is not a new connection attempt.
        DebugLog.add("正在恢复相机 Wi-Fi 连接（第 $wifiRejoins 次，不重置连接步骤）")
        try {
            // launchWifi reads the real AP state first and asks the camera to turn it on only if needed.
            val c = FujiBle.launchWifi(link, blePairing?.red ?: false, 25_000, bleQuietLog)
            cameraWifiOff = false
            waitForCameraHotspot(refreshScan = true)
            joinCameraWifi(c.ssid, PatternMatcher.PATTERN_LITERAL, c.passphrase, c.bssid, wifiRejoins)
            return wifiNetwork ?: throw IOException(getString(R.string.ex_wifi_lost))
        } catch (e: WifiRequestEnded) {
            val reason = e.message ?: getString(R.string.ex_wifi_rejected)
            endConnection(message = reason, detail = reason)
            throw TransferEngine.FatalConnectionException(reason)
        }
    }

    // ------------------------------------------------------------------ USB

    private fun connectUsb(deviceName: String): TransferEngine.Connector {
        TransferState.connectStep = 3
        val usb = getSystemService(UsbManager::class.java)
        val device = usb.deviceList.values.firstOrNull { it.deviceName == deviceName }
            ?: throw IOException(getString(R.string.ex_usb_missing))
        val compatibility = prefs.getBoolean(UsbCamera.PREF_COMPAT, true)
        UsbCamera.log("连接设备=${UsbCamera.id(device)} 兼容模式=$compatibility 接口数=${device.interfaceCount}")
        // A Fuji "USB CARD READER" can expose PTP. Reject only a mass-storage-only descriptor.
        if (UsbCamera.hasMassStorageOnly(device)) throw IOException(getString(R.string.ex_usb_mass_storage))
        if (!usb.hasPermission(device)) throw IOException(getString(R.string.usb_denied))
        usbWatch = UsbWatch(this, device, ::usbDetached)
        var attempts = 0
        return TransferEngine.Connector {
            // Give an auto-launched camera time to finish enumerating before the first command.
            if (compatibility && attempts == 0) Thread.sleep(400)
            if (cancelRequested) throw TransferEngine.CancelledException()
            val current = usb.deviceList[deviceName]
            if (current == null || current.deviceId != device.deviceId || current.vendorId != device.vendorId ||
                current.productId != device.productId) throw IOException(getString(R.string.ex_usb_missing))
            if (!usb.hasPermission(current)) throw IOException(getString(R.string.usb_denied))
            UsbCamera.openSession(usb, current, compatibility, attempts++).also { session ->
                val model = sequenceOf(session.usbModel(), current.productName.orEmpty())
                    .map { DisplayNames.galleryModel(it) }.firstOrNull { it != "FUJIFILM" }
                    ?: if (UsbCamera.id(current) == "04CB:02FC") "X-T5" else session.usbModel().ifBlank { "FUJIFILM" }
                TransferState.cameraName = model
                UsbCamera.log("model=$model partial=${session.supports(com.fujixfer.core.Ptp.OC_GET_PARTIAL_OBJECT, true)} " +
                    "extendedThumb=${session.supports(com.fujixfer.core.Ptp.OC_FUJI_GET_EXT_THUMB, false)} " +
                    "partial64=${session.supports(com.fujixfer.core.Ptp.OC_FUJI_GET_EXT_PARTIAL_OBJECT, false)}")
            }
        }
    }

    @Synchronized private fun stopUsbWatch() {
        usbWatch?.close()
        usbWatch = null
    }

    @Synchronized private fun usbDetached(watch: UsbWatch, reason: String) {
        val st = TransferState
        if (watch !== usbWatch || st.connectionLabel != "USB") return
        UsbCamera.log("相机已拔出 ($reason) 读取列表=$listing 忙碌=${st.busy} 删除中=${st.deleting}")
        endConnection(abort = true)
    }

    // USB only. A confirmation belongs to this exact listing and engine.
    private fun requestDelete(targets: List<ObjectInfo>) {
        val st = TransferState
        if (st.deleting) return
        val eng = engine
        val source = st.objects
        fun active() = engine === eng && st.connected && st.connectionLabel == "USB" &&
            source === st.objects && !listing && !st.listing && !st.busy &&
            pendingDownloads.isEmpty() && !cancelRequested
        val byHandle = source.associateBy { it.handle }
        st.deleteDone = 0
        st.deleteTotal = targets.size
        st.deleteStop = false
        if (eng == null || !active() || byHandle.size != source.size ||
            targets.any { byHandle[it.handle] !== it }) {
            st.deleteResult.set(DeleteResult.STALE)
            st.publish()
            return
        }
        st.deleting = true
        st.publish()
        io.execute {
            val removed = mutableSetOf<Long>()
            var lastProgress = 0L
            val result = try {
                eng.deleteUsbPhotos(targets, { !active() || st.deleteStop }) { item ->
                    removed.add(item.handle)
                    st.deleteDone = removed.size
                    UsbCamera.log("DeleteObject 卡槽=${item.usbSlot} 句柄=${item.handle} 已确认 ${removed.size}/${targets.size}")
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastProgress >= 100) {
                        lastProgress = now
                        st.publish()
                    }
                }
            } catch (e: Exception) {
                UsbCamera.log("DeleteObject: $e")
                DeleteResult.UNKNOWN
            }
            try {
                UsbCamera.log("DeleteObject 批量删除 $result ${removed.size}/${targets.size}")
                if (result == DeleteResult.UNKNOWN && engine === eng) {
                    loseGallery(eng, getString(R.string.camera_delete_unknown))
                } else if (removed.isNotEmpty() && engine === eng && st.connected && source === st.objects) {
                    val updated = source.filterNot { it.handle in removed }
                    usbMedia = UsbMedia(cacheDir, eng, updated)
                    st.objects = updated
                    PhotoPlaces.save(this, updated)
                    startPositionScan(eng, updated)
                    st.listDone = updated.size
                    st.listTotal = updated.size
                    setStatus(getString(R.string.st_connected_n, updated.size), steady = true)
                    updateNotification(getString(R.string.notif_connected_n, updated.size), 0, 0, force = true)
                }
            } finally {
                st.deleteResult.set(result)
                st.deleting = false
                st.publish()
                if (Thumbs.hasRequests()) scheduleThumbs()
            }
        }
    }

    // ------------------------------------------------------------------ download

    private fun download(handles: LongArray) {
        val eng = synchronized(this) {
            val active = engine
            if (cancelRequested) return
            if (active == null || !TransferState.connected) {
                setStatus(getString(R.string.st_not_connected))
                return
            }
            cancelDownload = false
            TransferState.stopAfterCurrent = false
            TransferState.busy = true
            active
        }
        // .part files of the old two-step save (download here, then copy): no longer used
        File(getExternalFilesDir(null), "incoming").takeIf { it.exists() }?.deleteRecursively()
        val byHandle = TransferState.objects.associateBy { it.handle }
        // The listing may hold placeholder sizes (XApp gallery mode): each file gets its real size when its turn
        // comes, with the one GetObjectInfo the download needs anyway, not with a round of requests first.
        val wanted = handles.toList().mapNotNull { byHandle[it] }
        TransferState.batchCount = wanted.size
        TransferState.batch = wanted
        TransferState.retryNote = ""
        TransferState.batchBytesTotal = wanted.sumOf { if (it.sizeOverflow()) 0L else it.size }
        TransferState.batchBytesDone = 0
        var ok = 0
        var failed = 0
        val saved = ArrayList<ObjectInfo>()
        val localPhotos = ArrayList<DownloadedPhoto>()
        val allowReplacement = AutoFrame.overwriteAllowed(prefs)
        var stoppedAfter = false
        // the camera ended the link (access point off over Bluetooth) while a file was on its way
        var droppedByCamera = false
        var droppedScreenOff = false
        var partialName = ""
        var partialPercent = 0
        if (wifiNetwork != null) DebugLog.add("  " + wifiLinkSummary())
        val batchStart = System.nanoTime()
        var batchBytes = 0L
        var batchTransfer = 0L
        // Test (4 Nov): long Bluetooth interval while the batch runs; compare the MB/s per file with the earlier logs.
        val bleDuringDownload = ble?.takeIf { it.isConnected }
        if (bleDuringDownload != null && wifiNetwork != null) {
            bleDuringDownload.lowPower()
            DebugLog.add("  下载期间使用较长的蓝牙连接间隔")
        }
        try {
            for ((i, listed) in wanted.withIndex()) {
                if (cancelRequested || cancelDownload) break
                if (TransferState.stopAfterCurrent && i > 0) {
                    stoppedAfter = true
                    DebugLog.add("  按要求在 ${wanted[i - 1].filename} 完成后停止")
                    break
                }
                runPendingPreviews() // the viewer open during a batch: its previews between two files
                val fileStart = System.nanoTime()
                TransferState.batchIndex = i + 1
                TransferState.progressName = listed.filename
                TransferState.progressDone = 0
                TransferState.progressTotal = listed.size
                setStatus(getString(R.string.st_downloading, i + 1, wanted.size, listed.filename))
                try {
                    val info = eng.sizeForDownload(listed) // size, handle and original files in one request
                    if (info.size != listed.size || info.handle != listed.handle) {
                        TransferState.batchBytesTotal += info.size - (if (listed.sizeOverflow()) 0L else listed.size)
                        TransferState.batch = TransferState.batch.toMutableList().also { it[i] = info }
                    }
                    TransferState.progressTotal = info.size
                    val localUri = saveToMediaStore(eng, info)
                    markDone(info)
                    saved.add(info)
                    if (SaveFolder.kindOf(info.filename) == SaveFolder.Kind.PHOTO) {
                        localPhotos.add(DownloadedPhoto(localUri, info.size))
                        val photoKey = MetaStore.key(info)
                        if (TransferState.meta[photoKey]?.hasPosition != true) {
                            PhotoPlaces.downloaded(this, localUri)?.let { position ->
                                runCatching { metaStore.put(mapOf(photoKey to position)) }
                                TransferState.meta[photoKey] = position
                                TransferState.metaVersion++
                            }
                        }
                    }
                    TransferState.batchBytesDone += info.size
                    ok++
                    val st = eng.lastStats()
                    batchBytes += st.bytes
                    batchTransfer += st.nanos
                    logFileStats(info, st, System.nanoTime() - fileStart)
                } catch (e: TransferEngine.CancelledException) {
                    break
                } catch (e: IOException) {
                    failed++
                    setStatus("${listed.filename}: ${e.message}", error = true)
                    if (cameraWifiOff || (TransferState.connectionLabel == "Wi-Fi" && wifiNetwork == null)) {
                        // the camera switched its Wi-Fi off: the next files cannot come either
                        droppedByCamera = true
                        droppedScreenOff = screenOff
                        val total = TransferState.progressTotal
                        if (TransferState.progressDone > 0 && total > 0) {
                            partialName = listed.filename
                            partialPercent = (TransferState.progressDone * 100 / total).toInt().coerceIn(0, 99)
                        }
                        DebugLog.add("  批量传输已停止：相机关闭了 Wi-Fi" + if (screenOff) "（手机已熄屏）" else "")
                        break
                    }
                }
            }
        } finally {
            eng.galleryMode() // as XApp after an import: the listing and thumbnails go on in gallery mode
            bleDuringDownload?.relaxPriority()
            val total = System.nanoTime() - batchStart
            if (ok > 0 && total > 0) {
                DebugLog.add(String.format(Locale.ROOT,
                    "  批量传输：%d 个文件，%.1f MB，耗时 %.1f s (%.2f MB/s)；传输 %.1f s，其他操作（大小、保存、预览）%.1f s",
                    ok, batchBytes / 1e6, total / 1e9, batchBytes / 1e6 / (total / 1e9), batchTransfer / 1e9,
                    (total - batchTransfer) / 1e9))
            }
            val savedHandles = saved.mapTo(HashSet()) { it.handle }
            TransferState.lastBatch = BatchResult(
                id = System.nanoTime(),
                saved = saved.toList(),
                left = TransferState.batch.filter { it.handle !in savedHandles },
                failed = failed,
                cancelled = cancelRequested || cancelDownload,
                stoppedAfterFile = stoppedAfter,
                bytes = saved.sumOf { it.size },
                millis = total / 1_000_000,
                cameraWifiOff = droppedByCamera,
                screenOff = droppedScreenOff,
                partialName = partialName,
                partialPercent = partialPercent,
                frames = AutoFrame.submit(this, prefs, localPhotos, allowReplacement),
            )
            TransferState.stopAfterCurrent = false
            synchronized(this) { TransferState.busy = cancelRequested }
            TransferState.progressName = ""
            val msg = when {
                cancelRequested || cancelDownload -> getString(R.string.st_cancelled, ok)
                stoppedAfter -> getString(R.string.st_stopped, ok)
                droppedByCamera -> getString(R.string.st_dropped, ok)
                failed > 0 -> getString(R.string.st_done_errors, ok, failed)
                else -> getString(R.string.st_done, ok)
            }
            setStatus(msg, error = failed > 0, steady = !cancelRequested && !cancelDownload && !droppedByCamera && failed == 0)
            // the notification says what is left to do, in the app's words
            val onPhone = resources.getQuantityString(R.plurals.notif_on_phone, ok, ok)
            val doneTitle = resources.getQuantityString(R.plurals.notif_done_title, ok, ok)
            val (title, text) = when {
                cancelRequested || cancelDownload -> getString(R.string.notif_cancelled) to onPhone
                droppedByCamera -> getString(R.string.drop_title) to
                    (onPhone + (if (partialName.isNotEmpty()) " " + getString(R.string.notif_partial, partialName, partialPercent) else "") +
                        " " + getString(R.string.notif_tap_resume))
                failed > 0 -> doneTitle to resources.getQuantityString(R.plurals.notif_failed, failed, failed)
                else -> doneTitle to getString(R.string.notif_where, SaveFolder.describe(this))
            }
            updateNotification(text, 0, 0, force = true, title = title)
            if (!listing && TransferState.connectionLabel == "Wi-Fi" && (cameraWifiOff || wifiNetwork == null)) {
                loseGallery(eng, getString(R.string.ex_wifi_lost))
            }
        }
    }

    /**
     * One line per downloaded file: speed of the transfer itself, how long the camera waited before each piece,
     * time spent writing, and what the file cost outside the transfer (size request, media store).
     */
    private fun logFileStats(info: ObjectInfo, st: TransferEngine.Stats, wallNanos: Long) {
        if (st.nanos <= 0 || st.bytes <= 0) return
        val sec = st.nanos / 1e9
        DebugLog.add(String.format(Locale.ROOT,
            "  %s：%.1f MB，耗时 %.1f s (%.2f MB/s)；共 %d 个分块，等待相机返回数据 %.2f s（平均 %.0f ms/块），" +
                "写入 %.2f s；其他耗时 %.2f s%s",
            info.filename, st.bytes / 1e6, sec, st.bytes / 1e6 / sec, st.chunks, st.waitNanos / 1e9,
            if (st.chunks > 0) st.waitNanos / 1e6 / st.chunks else 0.0, st.writeNanos / 1e9,
            (wallNanos - st.nanos) / 1e9, if (st.retries > 0) "，中断后续传 ${st.retries} 次" else ""))
    }

    private fun listener(download: Boolean = false) = object : TransferEngine.Listener {
        override fun onProgress(info: ObjectInfo?, done: Long, total: Long) {
            TransferState.progressDone = done
            TransferState.progressTotal = total
            val now = System.currentTimeMillis()
            if (now - lastNotification > 400) {
                TransferState.publish()
                // the bar follows the whole batch, like the download screen
                val (doneAll, all) = TransferState.batchEstimate()
                val p = if (all > 0) (doneAll * 1000 / all).toInt().coerceIn(0, 1000) else 0
                // "Download 7 di 12" / "DSCF4827.MOV · 62%", as in the design's notifications
                val filePct = if (total > 0) (done * 100 / total).toInt().coerceIn(0, 100) else 0
                updateNotification(
                    "${info?.filename.orEmpty()} · $filePct%",
                    p, 1000, force = false,
                    title = getString(R.string.download_n_of_m, TransferState.batchIndex, TransferState.batchCount),
                )
            }
        }

        override fun onRetry(info: ObjectInfo?, attempt: Int, cause: Exception?) {
            if (cancelRequested || cause is TransferEngine.CancelledException) return
            if (info != null && TransferState.progressName.isNotEmpty()) {
                val t = TransferState.progressTotal
                val pct = if (t > 0) (TransferState.progressDone * 100 / t).toInt() else 0
                TransferState.retryNote = getString(R.string.retry_note, pct)
            }
            DebugLog.add("  连接中断：${cause?.javaClass?.simpleName}${netAge()}")
            setStatus(getString(R.string.st_unstable, attempt, cause?.message.orEmpty()))
        }

        override fun isCancelled() = cancelRequested || (download && cancelDownload)
    }

    // ------------------------------------------------------------------ thumbnails

    /**
     * The original for the viewer, into cache/view (one file kept: the previous one is deleted). RAF and HEIF are
     * shown through what the viewer can decode; the file itself is the camera's, untouched.
     */
    private fun runPendingView(): Boolean {
        if (livePending) return false
        val h = pendingView.getAndSet(-1)
        if (h < 0) return false
        val eng = engine ?: return false
        val listed = TransferState.objects.firstOrNull { it.handle == h } ?: return false
        val dir = if (listed.usbSlot > 0) UsbMedia.viewDirectory(cacheDir, listed) else File(cacheDir, "view").apply { mkdirs() }
        try {
            // 3 Nov: three videos opened and dropped within 10 s, and the X-M5 stopped answering the next one.
            // After a transfer left half way, give the camera a moment before reading another big file.
            val since = System.currentTimeMillis() - viewCancelledAt
            if (listed.usbSlot == 0 && since < 1500) {
                try {
                    Thread.sleep(1500 - since)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return true
                }
                if (TransferState.viewHandle != h || viewCancel) return true // the viewer moved on meanwhile
            }
            val info = eng.sizeForDownload(listed) // download() below reuses this request
            dir.listFiles()?.forEach { if (!it.name.startsWith(info.filename)) it.delete() }
            TransferState.viewTotal = info.size
            TransferState.publish()
            var last = 0L
            val t0 = System.currentTimeMillis()
            DebugLog.add("  原图 ${info.filename}: 正在下载 ${"%.1f".format(Locale.ROOT, info.size / 1e6)} MB")
            val file = eng.download(info, dir, object : TransferEngine.Listener {
                override fun onProgress(i: ObjectInfo?, done: Long, total: Long) {
                    TransferState.viewDone = done
                    TransferState.viewTotal = total
                    val now = System.currentTimeMillis()
                    if (now - last > 200) {
                        last = now
                        TransferState.publish()
                    }
                }

                override fun onRetry(i: ObjectInfo?, attempt: Int, cause: Exception?) {
                    DebugLog.add("  原图 ${info.filename}：重试 ($attempt) ${cause?.message.orEmpty()}")
                }

                override fun isCancelled() = viewCancel || cancelRequested || TransferState.viewHandle != h
            })
            val ms = (System.currentTimeMillis() - t0).coerceAtLeast(1)
            DebugLog.add(String.format(Locale.ROOT, "  原图 %s：%.1f MB，耗时 %.1f s (%.1f MB/s, %.0f Mbit/s)",
                info.filename, file.length() / 1e6, ms / 1000.0, file.length() / 1e3 / ms, file.length() * 8 / 1e3 / ms))
            if (TransferState.viewHandle == h) {
                TransferState.viewDone = TransferState.viewTotal
                TransferState.viewFile = file.absolutePath
            }
        } catch (e: TransferEngine.CancelledException) {
            // closed by the user, or another file was asked for
            viewCancelledAt = System.currentTimeMillis()
            DebugLog.add("  原图 ${listed.filename}：已中止（查看器已切换照片）")
        } catch (e: IOException) {
            DebugLog.add("  原图 ${listed.filename} 下载失败：${e.message}")
            if (TransferState.viewHandle == h) TransferState.viewError = e.message ?: getString(R.string.download_failed)
        } finally {
            eng.galleryMode() // the listing goes on: not in the heavier original-file mode
        }
        TransferState.publish()
        return true
    }

    /**
     * Quick previews for the viewer, on the io thread between other work: the camera's size-S copy of a photo
     * (as XApp's zoom view), the JPEG inside a RAF. The photo on screen first, then its neighbours; a newer request
     * (the user swiped on) is served before the rest of the old one. A file without one is marked missing and
     * the viewer fetches its original. Stops at the first connection trouble.
     */
    private fun runPendingPreviews(): Boolean {
        var any = false
        while (true) {
            if (livePending) return any
            val hs = pendingPreviews.getAndSet(null) ?: return any
            val eng = engine ?: return any
            if (!TransferState.connected) return any
            val byHandle = TransferState.objects.associateBy { it.handle }
            for ((index, h) in hs.withIndex()) {
                if (livePending) {
                    pendingPreviews.compareAndSet(null, hs.copyOfRange(index, hs.size))
                    return any
                }
                if (pendingPreviews.get() != null) break // newer request: serve it first
                val info = byHandle[h] ?: continue
                if (!Previews.applies(info)) continue
                val cached = Previews.get(info)
                if (cached != null) {
                    // A grid request may have produced the image while the viewer request was queued.
                    if (info.usbSlot > 0) {
                        TransferState.previewVersion++
                        TransferState.publish()
                        continue
                    }
                    // kept from an earlier connection: its EXIF still tells how to turn the thumbnail
                    if (Orient.known(info) == 0 && learnOrientation(info, headOf(cached))) TransferState.publish()
                    continue
                }
                val k = Previews.key(info)
                if (k in TransferState.previewMissing) continue
                if (info.usbSlot > 0) {
                    if (TransferState.deleting) return any
                    any = true
                    val file = usbMedia?.preview(info)
                    if (file != null) TransferState.previewVersion++
                    else TransferState.previewMissing = TransferState.previewMissing + k
                    TransferState.publish()
                    continue
                }
                if (!pacePreview()) return any
                if (pendingPreviews.get() != null) break // the user moved on while we waited
                any = true
                val raf = Previews.isRaf(info)
                // a RAF with its JPG/HEIF: the S copy of that file is the same picture, ~1.3 MB instead of ~4
                val sibling = if (raf) byHandle.values.firstOrNull { it !== info && Thumbs.key(it) == k && Previews.applies(it) && !Previews.isRaf(it) } else null
                val t0 = System.currentTimeMillis()
                var how = if (raf && sibling == null) "RAF 内嵌 JPEG" else "相机小尺寸副本"
                val data = try {
                    when {
                        !raf -> eng.smallCopy(info, null)
                        sibling != null -> eng.smallCopy(sibling, null) ?: eng.rafPreview(info, null).also { how = "RAF 内嵌 JPEG" }
                        else -> eng.rafPreview(info, null)
                    }
                } catch (e: IOException) {
                    DebugLog.add("  预览图 ${info.filename} 读取中断：${e.message}")
                    return any
                } finally {
                    previewEndedAt = System.currentTimeMillis()
                }
                val ms = System.currentTimeMillis() - t0
                if (data != null && Previews.put(info, data) != null) {
                    DebugLog.add("  预览图 ${info.filename}：${data.size / 1024} kB，耗时 $ms ms ($how" +
                        (if (sibling != null && how.startsWith("相机小尺寸副本")) "，来源 ${sibling.filename})" else ")"))
                    learnOrientation(info, data)
                    TransferState.previewVersion++
                } else {
                    DebugLog.add("  预览图 ${info.filename} 不可用，查看器将下载原图")
                    TransferState.previewMissing = TransferState.previewMissing + k
                }
                TransferState.publish()
            }
        }
    }

    /** Runs on the io thread between other work: a few thumbnails at a time, newest requests first. */
    private fun runPendingDownloads(): Boolean {
        var any = false
        while (true) {
            val h = pendingDownloads.poll() ?: return any
            any = true
            download(h)
        }
    }

    /** Run on the same serial worker as PTP. Each small group yields to all interactive work. */
    private fun startPositionScan(eng: TransferEngine, album: List<ObjectInfo>) {
        val st = TransferState
        val photos = album.filter { Previews.applies(it) && it.captureDate.isNotBlank() }
        // One queue per card, each newest-first like the album. The card selected now is read first; the other
        // card waits for its turn. Background reading therefore does not switch card back and forth with the
        // user's thumbnails/previews (a switch reconfigures the gallery and costs about half a second).
        val pending = LinkedHashMap<Int, MutableList<ObjectInfo>>()
        for (p in photos) {
            if (!st.meta.containsKey(MetaStore.key(p))) pending.getOrPut(p.cardSlot()) { ArrayList() }.add(p)
        }
        var remaining = pending.values.sumOf { it.size }
        fun clock() = android.os.SystemClock.elapsedRealtime()
        val started = clock()
        var cameraMs = 0L
        var storeMs = 0L
        var logged = 0
        var read = 0
        var stored = 0
        var lastPublish = 0L
        st.metaTotal = photos.size
        st.metaDone = photos.size - remaining
        st.metaScanning = remaining > 0
        st.metaVersion++
        if (!st.metaScanning) return
        fun foregroundWork(): Boolean {
            return livePending || screenOff || st.deleting || st.busy || listing || Thumbs.hasRequests() ||
                pendingView.get() >= 0 || pendingPreviews.get() != null || pendingDownloads.isNotEmpty()
        }
        fun schedule(wait: Long) {
            if (io.isShutdown || eng !== engine || st.objects !== album) return
            try {
                io.schedule({
                    if (!st.connected || engine !== eng || st.objects !== album || cancelRequested) return@schedule
                    if (foregroundWork()) {
                        schedule(if (screenOff || st.busy) 550 else 160)
                        return@schedule
                    }
                    try {
                        if (!eng.session().supports(com.fujixfer.core.Ptp.OC_GET_PARTIAL_OBJECT, true)) {
                            st.metaScanning = false
                        } else {
                            // Downloads and preview recovery may have populated the cache since listing.
                            for (list in pending.values) {
                                while (list.isNotEmpty() && st.meta.containsKey(MetaStore.key(list[0]))) {
                                    list.removeAt(0)
                                    remaining--
                                }
                            }
                            val active = eng.activeCard()
                            val slot = if (pending[active]?.isNotEmpty() == true) active else {
                                pending.entries.firstOrNull { it.value.isNotEmpty() }?.key ?: 0
                            }
                            val list = pending[slot]
                            val group = if (list == null) emptyList() else list.subList(0, minOf(10, list.size)).toList()
                            if (group.isEmpty()) {
                                st.metaDone = photos.size - remaining
                                st.metaScanning = remaining > 0
                            } else {
                                val before = clock()
                                val values = eng.readPhotoMetadata(group) {
                                    cancelRequested || eng !== engine || st.objects !== album ||
                                        foregroundWork() || clock() - before >= 400L
                                }
                                val after = clock()
                                cameraMs += after - before
                                read += values.size
                                val processed = group.take(values.size)
                                if (eng !== engine || !st.connected || st.objects !== album) return@schedule
                                val entries = mutableMapOf<String, Meta>()
                                processed.forEachIndexed { index, item ->
                                    val info = values.getOrNull(index) ?: return@forEachIndexed
                                    if (st.meta[MetaStore.key(item)]?.hasPosition == true) return@forEachIndexed
                                    val meta = Meta(info.lat, info.lon, null, info.orientation)
                                    if (meta.hasPosition || info.directoryComplete) entries[MetaStore.key(item)] = meta
                                }
                                if (entries.isNotEmpty()) {
                                    metaStore.put(entries)
                                    st.meta.putAll(entries)
                                    processed.filter { (entries[MetaStore.key(it)]?.orient ?: 0) > 1 }.forEach(Thumbs::forget)
                                }
                                stored += entries.size
                                storeMs += clock() - after
                                if (processed.isNotEmpty() && list != null) {
                                    list.subList(0, processed.size).clear()
                                    remaining -= processed.size
                                }
                                st.metaDone = photos.size - remaining
                                st.metaScanning = remaining > 0
                            }
                        }
                    } catch (e: Exception) {
                        if (eng !== engine || !st.connected) return@schedule
                        DebugLog.detail("照片元数据读取暂停：${e.javaClass.simpleName}")
                        st.metaScanning = false
                    }
                    val now = android.os.SystemClock.elapsedRealtime()
                    val scanned = photos.size - remaining
                    if (!st.metaScanning || scanned - logged >= 100) {
                        DebugLog.add("照片信息：进度 ${st.metaDone}/${st.metaTotal}，读取 $read，缓存 $stored，" +
                            "相机读取 ${cameraMs}ms，写入 ${storeMs}ms，等待及让行 ${now - started - cameraMs - storeMs}ms")
                        logged = scanned
                    }
                    if (!st.metaScanning || now - lastPublish > 850) {
                        st.metaVersion++
                        st.publish()
                        lastPublish = now
                    }
                    if (st.metaScanning) schedule(20)
                }, wait, TimeUnit.MILLISECONDS)
            } catch (_: RejectedExecutionException) { /* service stopped */ }
        }
        schedule(1200)
    }

    private fun scheduleThumbs() {
        if (livePending || cancelRequested || listing || TransferState.deleting || !TransferState.connected) return
        if (engine == null || !thumbScheduled.compareAndSet(false, true)) return
        try {
            val id = owner
            io.execute {
                thumbScheduled.set(false)
                if (id == owner && !cancelRequested) drainThumbs()
            }
        } catch (e: RejectedExecutionException) {
            thumbScheduled.set(false)
        }
    }

    private fun drainThumbs() {
        drainThumbsNow()
        // after a failure, wait for the next request or download instead of retrying in a tight loop
        if (Thumbs.hasRequests() && System.currentTimeMillis() - thumbFailedAt > 2000) scheduleThumbs()
    }

    @Volatile private var thumbFailedAt = 0L

    /** Fetches up to 8 requested thumbnails on the calling thread; true if it asked the camera for any. */
    private fun drainThumbsNow(): Boolean {
        val eng = engine ?: return false
        if (!TransferState.connected) return false
        var any = false
        val preferFuji = TransferState.connectionLabel != "USB" // XApp uses 0x9055 over Wi-Fi, GetThumb over USB
        for (n in 0 until 8) {
            if (livePending || !TransferState.connected || engine !== eng || TransferState.deleting) return any
            val active = if (TransferState.cardCount == 2) eng.activeCard() else 0
            val quick = Thumbs.next(active, onlyPreferred = listing && TransferState.cardCount == 2)
            val info = quick ?: (if (!preferFuji) Thumbs.nextUpgrade() else null) ?: return any
            any = true
            val t0 = System.currentTimeMillis()
            try {
                if (!preferFuji && info.usbSlot > 0) {
                    val media = usbMedia ?: return any
                    val bytes = if (quick != null) media.quick(info) else media.detail(info)
                    if (!TransferState.connected || engine !== eng) return any
                    if (quick != null) Thumbs.usbQuick(info, bytes) else Thumbs.deliver(info, bytes)
                    DebugLog.detail("USB 缩略图 ${if (quick != null) "快速" else "高清"} handle=${info.handle} " +
                        "bytes=${bytes?.size ?: 0} ms=${System.currentTimeMillis() - t0}")
                    if (quick == null || pendingPreviews.get() != null || pendingView.get() >= 0 ||
                        pendingDownloads.isNotEmpty()) return true
                    continue
                }
                Thumbs.deliver(info, eng.thumbnail(info, preferFuji, listing))
                if (listing) DebugLog.add("  缩略图 ${info.filename}：${System.currentTimeMillis() - t0} ms")
            } catch (e: IOException) {
                DebugLog.add("  缩略图 ${info.filename} 读取失败，耗时 ${System.currentTimeMillis() - t0} ms：${e.message}")
                Thumbs.failed(info)
                thumbFailedAt = System.currentTimeMillis()
                if (!listing && e !is PtpResponseException && e !is TransferEngine.CancelledException) {
                    loseGallery(eng, "缩略图：${e.message}")
                }
                return any // connection trouble: the next download or scroll will retry
            }
        }
        return any
    }

    // Name + date: the listing may carry placeholder sizes (XApp gallery mode), so the size is left out.
    private fun doneKey(i: ObjectInfo) = i.downloadKey()

    private fun markDone(i: ObjectInfo) {
        val set = prefs.getStringSet("done", emptySet())!!.toMutableSet()
        set.add(doneKey(i))
        prefs.edit().putStringSet("done", set).apply()
        TransferState.doneVersion++
    }

    /**
     * With the screen off the listing, thumbnails and background scan wait, on the io thread between two groups.
     * 3 Nov, 16:41 and 16:42: listing with the screen off, the camera slowed from 110 to 400+ ms a file and once
     * turned its Wi-Fi off 16 s after the screen went off (Android's low-latency Wi-Fi lock works only in the
     * foreground). Downloads asked by the user still run. Every 4 s the camera's event list is read, so the
     * session is never silent for long; an IOException from that is thrown to the caller (connection lost).
     */
    private fun holdWhileScreenOff(eng: TransferEngine) {
        if (!screenOff || cancelRequested || engine !== eng) return
        val fuji = eng.session().fujiWifi() ?: return // USB: nothing to protect
        val started = System.currentTimeMillis()
        DebugLog.add("  屏幕已关闭，暂停读取列表（继续处理下载请求并每 4 秒向相机发送心跳）")
        setStatus(getString(R.string.st_paused_screen_off))
        var lastPoll = started
        var polls = 0
        while (screenOff && !cancelRequested && engine === eng) {
            if (runPendingDownloads()) lastPoll = System.currentTimeMillis() // the download kept the session busy
            try {
                Thread.sleep(250)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
            if (System.currentTimeMillis() - lastPoll >= 4000) {
                lastPoll = System.currentTimeMillis()
                fuji.pollEvents()
                polls++
            }
        }
        DebugLog.add("  熄屏 ${(System.currentTimeMillis() - started) / 1000} 秒后恢复读取列表，" +
            "已向相机发送 $polls 次心跳")
        if (!cancelRequested) setStatus(getString(if (listing) R.string.st_listing else R.string.st_connected), steady = true)
    }

    /**
     * Keeps the camera relaxed between previews. 3 Nov, 16:41: six previews back to back (8.5 s, ~17 MB, the
     * camera's mode switched at each) and the X-M5 dropped its Wi-Fi. So: 0.7 s between two previews, and 2.5 s
     * after three close together (like the background scan's pauses). False if interrupted.
     */
    private fun pacePreview(): Boolean {
        val since = System.currentTimeMillis() - previewEndedAt
        if (since > 4000) previewBurst = 0
        val need = if (previewBurst >= 3) 2500L else 700L
        if (since < need) {
            DebugLog.detail("预览图：等待 ${need - since} ms 以适配相机响应速度")
            try {
                Thread.sleep(need - since)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        previewBurst = if (previewBurst >= 3) 1 else previewBurst + 1
        return engine != null && TransferState.connected
    }

    /**
     * The orientation in a preview's EXIF, for a shot the background scan has not read yet: the thumbnails of
     * the shot (grid, viewer strip) are decoded again, upright. True if it was new.
     */
    private fun learnOrientation(info: ObjectInfo, jpeg: ByteArray): Boolean {
        if (!Orient.learn(info, jpeg)) return false
        if (Orient.known(info) != 1) {
            Thumbs.forget(info)
            Thumbs.onLoaded?.let { cb -> android.os.Handler(mainLooper).post { cb() } } // cells and strip ask again
        }
        return true
    }

    /** First 64 KiB of a file: where a JPEG keeps its EXIF. */
    private fun headOf(f: File): ByteArray = try {
        f.inputStream().use { input ->
            val b = ByteArray(64 * 1024)
            var n = 0
            while (n < b.size) {
                val r = input.read(b, n, b.size - n)
                if (r < 0) break
                n += r
            }
            b.copyOf(n)
        }
    } catch (e: IOException) {
        ByteArray(0)
    }

    /**
     * A new pending item for [info] in the folder chosen in the settings. A folder the media store refuses for
     * this kind of file (a video in Pictures on Android 10, say) falls back to the folder for its type.
     */
    private fun insertItem(info: ObjectInfo): android.net.Uri {
        for (t in SaveFolder.targets(this, info.filename)) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, info.filename)
                put(MediaStore.MediaColumns.MIME_TYPE, t.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, t.folder)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                parseDate(info.captureDate)?.let { put(MediaStore.MediaColumns.DATE_MODIFIED, it / 1000) }
            }
            val uri = try {
                contentResolver.insert(t.collection, values)
            } catch (e: IllegalArgumentException) {
                DebugLog.add("  ${info.filename}：${t.folder} 不接受该文件（${e.message}），改用文件类型对应的目录")
                null
            }
            if (uri != null) {
                SaveFolder.used(this, t.folder)
                return uri
            }
        }
        throw IOException(getString(R.string.ex_mediastore, info.filename))
    }

    /**
     * Downloads {@code info} straight into a pending item of the media store: written once, no copy in the app's
     * folder first. An interrupted download keeps its item (pending, invisible to other apps; Android removes
     * those left over after about a week) and the next attempt resumes into it from where it stopped.
     */
    private fun saveToMediaStore(eng: TransferEngine, info: ObjectInfo): android.net.Uri {
        val resolver = contentResolver
        val key = "${info.downloadKey()}|${info.size}"
        var uri = pendingItem(key)?.takeIf { usable(it) }
        if (uri != null) {
            DebugLog.add("  ${info.filename}：继续写入之前未完成的文件")
        } else {
            uri = insertItem(info)
            rememberPending(key, uri)
        }
        try {
            val pfd = resolver.openFileDescriptor(uri, "rw") ?: throw IOException(getString(R.string.ex_cannot_open))
            // AutoCloseOutputStream owns the descriptor: closing the stream closes it, once
            ParcelFileDescriptor.AutoCloseOutputStream(pfd).use { out -> eng.download(info, out.channel, listener(download = true)) }
        } catch (e: IOException) {
            throw e // camera or connection: the item stays for the next attempt
        } catch (e: Exception) {
            forgetPending(key)
            resolver.delete(uri, null, null)
            throw IOException(getString(R.string.ex_save_failed, e.message.orEmpty()))
        }
        try {
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
        } catch (e: Exception) {
            throw IOException(getString(R.string.ex_save_failed, e.message.orEmpty()))
        }
        forgetPending(key)
        return uri
    }

    /** Media store items started and not finished, "name|date|size" -> uri. */
    private fun pendingItem(key: String): android.net.Uri? =
        prefs.getStringSet(PREF_PENDING_ITEMS, emptySet())!!
            .firstOrNull { it.substringBefore('\t') == key }
            ?.substringAfter('\t')?.let { android.net.Uri.parse(it) }

    private fun rememberPending(key: String, uri: android.net.Uri) {
        val set = prefs.getStringSet(PREF_PENDING_ITEMS, emptySet())!!.filterTo(HashSet()) { it.substringBefore('\t') != key }
        set.add(key + "\t" + uri)
        prefs.edit().putStringSet(PREF_PENDING_ITEMS, set).apply()
    }

    private fun forgetPending(key: String) {
        val set = prefs.getStringSet(PREF_PENDING_ITEMS, emptySet())!!.filterTo(HashSet()) { it.substringBefore('\t') != key }
        prefs.edit().putStringSet(PREF_PENDING_ITEMS, set).apply()
    }

    /** The item still exists and is ours (Android may have removed an old pending item). */
    private fun usable(uri: android.net.Uri): Boolean = try {
        contentResolver.openFileDescriptor(uri, "rw")?.close() != null
    } catch (e: Exception) {
        false
    }

    private fun parseDate(s: String): Long? = try {
        SimpleDateFormat("yyyyMMdd'T'HHmmss", Locale.US).parse(s.take(15))?.time
    } catch (e: Exception) {
        null
    }

    // ------------------------------------------------------------------ lifecycle helpers

    @Synchronized private fun galleryNetworkLost(reason: String) {
        // Listing and active transfers own their retry/resume logic. An idle gallery
        // otherwise has no request in flight to notice that the hotspot disappeared.
        if (listing || TransferState.busy || setupThread != null || TransferState.connectionLabel != "Wi-Fi") return
        engine?.let { loseGallery(it, reason) }
    }

    @Synchronized private fun loseGallery(eng: TransferEngine, reason: String) {
        if (engine !== eng || !TransferState.connected || cancelRequested) return
        DebugLog.add("相册会话已结束：$reason")
        endConnection(message = getString(R.string.gallery_disconnected), detail = reason, abort = true)
    }

    // All exit paths claim the same generation. Only the serial IO worker releases its resources.
    @Synchronized private fun endConnection(
        user: Boolean = false,
        message: String? = null,
        detail: String = "",
        abort: Boolean = false,
    ) {
        val id = owner
        if (!connections.beginClose(id)) return
        cancelRequested = true
        TransferState.disconnecting = true
        TransferState.busy = true
        TransferState.connected = false
        TransferState.deleteStop = true
        TransferState.publish()
        LiveFeed.current?.stop()
        viewCancel = true
        pendingView.set(-1)
        pendingPreviews.set(null)
        pendingDownloads.clear()
        joining?.completeExceptionally(TransferEngine.CancelledException())
        setupThread?.takeUnless { it === Thread.currentThread() }?.interrupt()
        val eng = engine
        eng?.stopReads()
        // The deadline only touches captured resources, never the next connection or its state.
        val deadline = deadlines.schedule({
            if (!abort) DebugLog.add("连接 #$id 等待会话结束超时，关闭在途连接")
            eng?.abort()
        }, if (abort) 0L else CLOSE_SESSION_WAIT_MS, TimeUnit.MILLISECONDS)
        io.execute {
            Thread.interrupted()
            try {
                stopUsbWatch()
                if (eng != null) {
                    if (user) {
                        val confirmed = eng.disconnect()
                        DebugLog.add("连接 #$id CloseSession 确认=$confirmed")
                    } else {
                        if (abort) deadline.get()
                        eng.close()
                    }
                }
                deadline.cancel(false)
                val link = ble
                val pairing = blePairing
                if (user && link != null && link.isConnected && pairing != null) {
                    val timeout = deadlines.schedule({ link.close() }, 3, TimeUnit.SECONDS)
                    try {
                        val sent = FujiBle.notifyUserStop(link, pairing.red, bleQuietLog)
                        DebugLog.add("连接 #$id 蓝牙停止通知写入完成=$sent")
                    } finally {
                        timeout.cancel(false)
                    }
                }
            } catch (e: Exception) {
                DebugLog.add("连接 #$id 退出异常：$e")
                eng?.abort()
            } finally {
                deadline.cancel(false)
                unregisterNetwork()
                closeBle()
                engine = null
                blePairing = null
                usbMedia = null
                DebugLog.wifiJoinedAt = 0L
                runCatching { releaseLocks() }.onFailure { DebugLog.detail("释放连接锁失败：$it") }
                mainExecutor.execute finish@{
                    if (owner != id || !connections.release(id)) return@finish
                    owner = 0
                    LocationSyncService.transferFinished()
                    TransferState.metaScanning = false
                    TransferState.metaVersion++
                    TransferState.objects = emptyList()
                    TransferState.viewHandle = -1
                    TransferState.viewFile = null
                    TransferState.cardCount = 1
                    TransferState.cardFilter = 0
                    TransferState.retryNote = ""
                    TransferState.connected = false
                    TransferState.listing = false
                    TransferState.disconnecting = false
                    TransferState.busy = false
                    TransferState.errorDetail = detail
                    Thumbs.reset()
                    DebugLog.detail("连接 #$id 清理完成")
                    setStatus(message ?: getString(R.string.st_not_connected), error = message != null)
                    if (!destroyed) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(latestStartId)
                    }
                }
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireLocks() {
        if (wakeLock == null) {
            wakeLock = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "fujixfer:transfer").apply { acquire() }
        }
        // No WifiLock of any mode here. On this Qualcomm phone / Android 17 ROM both
        // WIFI_MODE_FULL_HIGH_PERF and WIFI_MODE_FULL_LOW_LATENCY make the firmware refuse host
        // scans with error -7 "Scan aborted" while the app is in the foreground, which breaks the
        // system "device search" dialog and the Wi-Fi settings list. The partial wake lock and the
        // foreground service keep the transfer alive; a Wi-Fi lock is not required for that.
    }

    /**
     * What Android says about this app and energy, as reported by the system (it does not cover vendor
     * features such as ColorOS's own background rules, which have no public API).
     */
    private fun energyState(): String {
        val pm = getSystemService(PowerManager::class.java)
        val am = getSystemService(android.app.ActivityManager::class.java)
        val cm = getSystemService(ConnectivityManager::class.java)
        val battery = if (pm.isIgnoringBatteryOptimizations(packageName)) "已豁免" else "已启用"
        val saver = if (pm.isPowerSaveMode) "开启" else "关闭"
        val restricted = if (am.isBackgroundRestricted) "是" else "否"
        val data = when (cm.restrictBackgroundStatus) {
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED -> "开启"
            ConnectivityManager.RESTRICT_BACKGROUND_STATUS_WHITELISTED -> "开启，应用已豁免"
            else -> "关闭"
        }
        return "电源：电池优化 $battery，省电模式 $saver，" +
            "限制应用后台活动 $restricted，流量节省 $data"
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
    }

    /** [steady]: a state the gallery shows quietly ("Connesso", "Finito"), not as a passing line under the bar. */
    private fun setStatus(s: String, error: Boolean = false, steady: Boolean = false) {
        if (cancelRequested && owner != 0L) return
        TransferState.statusSteady = steady
        DebugLog.add((if (error) "错误" else "» ") + s)
        TransferState.statusIsError = error
        TransferState.status = s
        TransferState.publish()
    }

    private fun foreground(text: String) {
        val n = buildNotification(text, 0, 0)
        startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    }

    private fun buildNotification(text: String, progress: Int, max: Int, title: String = getString(R.string.app_name)): Notification {
        val downloading = TransferState.busy && TransferState.progressName.isNotEmpty()
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_SHOW_DOWNLOADS, downloading)
        val open = PendingIntent.getActivity(
            this, 0, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val cancel = PendingIntent.getService(
            this, 1, Intent(this, TransferService::class.java).setAction(ACTION_CANCEL), PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(
                    Icon.createWithResource(this, android.R.drawable.ic_menu_close_clear_cancel), getString(R.string.cancel), cancel,
                ).build())
            .apply { if (max > 0) setProgress(max, progress, false) }
            .build()
    }

    private fun updateNotification(text: String, progress: Int, max: Int, force: Boolean, title: String = getString(R.string.app_name)) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotification < 400) return
        lastNotification = now
        nm.notify(NOTIF_ID, buildNotification(text, progress, max, title))
    }
}

