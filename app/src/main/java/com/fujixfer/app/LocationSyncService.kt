package com.fujixfer.app

import android.Manifest.permission.*
import android.annotation.SuppressLint
import android.app.*
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import com.fujixfer.core.FujiBle
import com.fujixfer.core.FujiLocation
import java.util.concurrent.TimeUnit

/** One foreground session per opted-in pairing. Never starts a transfer or asks for a camera AP. */
class LocationSyncService : Service() {
    companion object {
        private const val CHANNEL = "camera_location"
        private const val ID = 4712
        private const val STOP = "stop-location"
        private const val TARGET = "locationSyncCamera"
        private const val LAST_AT = "locationSyncLastAt"
        private const val REFRESH_MS = 15_000L
        const val INTERVAL = "locationSyncSeconds"
        val intervals = listOf(15, 30, 60, 180, 300)
        private val radio = Any()
        @Volatile private var transfer = false
        @Volatile private var active: LocationSyncService? = null
        var status by mutableIntStateOf(0)
            private set

        private fun prefs(c: Context) = c.getSharedPreferences("fuji", MODE_PRIVATE)
        fun enabled(c: Context) = prefs(c).contains(TARGET)
        fun seconds(c: Context) = prefs(c).getInt(INTERVAL, 60).takeIf { it in intervals } ?: 60
        fun permissions() = buildList {
            add(ACCESS_COARSE_LOCATION)
            add(ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= 31) add(BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT >= 33) add(POST_NOTIFICATIONS)
        }.toTypedArray()

        fun granted(c: Context) = permissions().all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

        fun enable(c: Activity) {
            val pairing = c.pairing() ?: return
            prefs(c).edit().putString(TARGET, pairing.address).apply()
            resumeIfEnabled(c)
        }

        fun disable(c: Context) {
            if (!enabled(c) && active == null) return
            prefs(c).edit().remove(TARGET).apply()
            active?.worker?.interrupt()
            c.stopService(Intent(c, LocationSyncService::class.java))
            status = 0
        }

        // Called only from a visible activity. No boot receiver or background location permission.
        fun resumeIfEnabled(c: Activity) {
            if (!enabled(c)) return
            if (prefs(c).getString(TARGET, null) != c.pairing()?.address) {
                disable(c)
                return
            }
            if (!granted(c)) {
                c.stopService(Intent(c, LocationSyncService::class.java))
                status = R.string.geo_permission
                return
            }
            if (active != null) return
            if (!c.getSystemService(LocationManager::class.java).isLocationEnabled) {
                status = R.string.geo_gps_off
                return
            }
            try {
                c.startForegroundService(Intent(c, LocationSyncService::class.java))
            } catch (_: RuntimeException) {
                status = R.string.geo_failed
            }
        }

        fun pauseForTransfer() {
            transfer = true
            active?.worker?.interrupt()
        }

        // Only called from transfer IO. Wait for the BLE session's finally block to close its GATT.
        fun awaitRelease() { synchronized(radio) { } }
        fun transferFinished() { transfer = false }
    }

    private val main = Handler(Looper.getMainLooper())
    private val manager by lazy { getSystemService(LocationManager::class.java) }
    private val notices by lazy { getSystemService(NotificationManager::class.java) }
    private val worker = Thread({ runSync() }, "fuji-location")
    @Volatile private var label = ""
    @Volatile private var messageId = R.string.geo_connecting
    @Volatile private var lastSyncAt = 0L
    private val ticker = object : Runnable {
        override fun run() {
            if (active !== this@LocationSyncService || !enabled(this@LocationSyncService)) return
            refreshNotification()
            main.postDelayed(this, REFRESH_MS)
        }
    }
    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP || !enabled(this)) {
            disable(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (active === this) return START_NOT_STICKY
        try {
            notices.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.geo_title),
                NotificationManager.IMPORTANCE_LOW))
            status = R.string.geo_connecting
            messageId = status
            lastSyncAt = prefs(this).getLong(LAST_AT, 0L)
            startForeground(ID, notification(status), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            active = this
            worker.start()
            main.postDelayed(ticker, REFRESH_MS)
        } catch (_: RuntimeException) {
            status = R.string.geo_failed
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun notification(message: Int): Notification {
        val open = PendingIntent.getActivity(this, ID, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, ID, Intent(this, LocationSyncService::class.java)
            .setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_map).setOngoing(true).setOnlyAlertOnce(true)
            .setContentTitle(getString(R.string.geo_title) + " · " + getString(R.string.geo_seconds, seconds(this)))
            .setContentText(getString(message) + " · " + lastSyncText()).setContentIntent(open)
            .addAction(Notification.Action.Builder(null, getString(R.string.geo_stop), stop).build())
            .build()
    }

    /** "上次同步：3 分钟前", or "尚未同步" before the first successful send. */
    private fun lastSyncText(): String {
        val at = lastSyncAt
        if (at <= 0L) return getString(R.string.geo_last_none)
        val seconds = ((System.currentTimeMillis() - at).coerceAtLeast(0L)) / 1000L
        return when {
            seconds < 5 -> getString(R.string.geo_last_now)
            seconds < 60 -> getString(R.string.geo_last_seconds, seconds)
            seconds < 3600 -> getString(R.string.geo_last_minutes, seconds / 60)
            seconds < 86400 -> getString(R.string.geo_last_hours, seconds / 3600, (seconds % 3600) / 60)
            else -> getString(R.string.geo_last_days, seconds / 86400)
        }
    }

    private fun refreshNotification() {
        if (active !== this || !enabled(this)) return
        runCatching { notices.notify(ID, notification(messageId)) }
    }

    private fun report(message: Int) {
        val key = "$message/${seconds(this)}"
        if (key == label) return
        label = key
        main.post {
            if (active === this && enabled(this)) {
                messageId = message
                status = message
                runCatching { notices.notify(ID, notification(message)) }
                DebugLog.add("蓝牙位置同步：${getString(message)}")
            }
        }
    }

    private fun running() = active === this && enabled(this)
    private fun available() = running() && !transfer && !worker.isInterrupted && granted(this)

    @SuppressLint("MissingPermission")
    private fun runSync() {
        val adapter = getSystemService(BluetoothManager::class.java).adapter
        var retry = 5L
        while (running()) {
            try {
                Thread.interrupted()
                val pair = FujiBle.Pairing.parse(prefs(this).getString(TransferService.PREF_PAIRING, null))
                if (pair == null || pair.address != prefs(this).getString(TARGET, null)) {
                    main.post { if (active === this) disable(this) }
                    return
                }
                when {
                    transfer -> report(R.string.geo_paused)
                    !granted(this) -> report(R.string.geo_permission)
                    adapter?.isEnabled != true -> report(R.string.geo_bluetooth)
                    !manager.isLocationEnabled -> report(R.string.geo_gps_off)
                    else -> {
                        synchronized(radio) {
                            if (available()) {
                                report(R.string.geo_connecting)
                                val link = BleGattLink(this, adapter.getRemoteDevice(pair.address))
                                try {
                                    link.connect(12_000, minimumMtu = 26)
                                    if (available()) {
                                        val peer = FujiBle.reconnect(link, pair, cameraDeviceName(this)) { }
                                        if (pair.shortSerial.isNotBlank() && peer.shortSerial.isNotBlank() &&
                                            pair.shortSerial != peer.shortSerial) {
                                            main.post { if (active === this) disable(this) }
                                            return
                                        }
                                        if (available()) sync(link)
                                        retry = 5L
                                    }
                                } finally {
                                    link.close()
                                }
                            }
                        }
                    }
                }
                Thread.sleep(1500)
            } catch (_: InterruptedException) {
                // Re-evaluate ownership immediately.
            } catch (e: Exception) {
                if (!available()) continue
                DebugLog.detail("位置同步重试：${e.javaClass.simpleName}")
                report(R.string.geo_retry)
                try { Thread.sleep(retry * 1000) } catch (_: InterruptedException) { }
                retry = (retry * 2).coerceAtMost(60)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun sync(link: BleGattLink) {
        link.relaxPriority()
        if (!FujiLocation.supported(link)) {
            report(R.string.geo_unsupported)
            while (available() && link.isConnected) Thread.sleep(2000)
            return
        }
        if (link.has(FujiBle.SVC_CAMERA_STATE, FujiBle.CH_LOCATION_SYNC_STATE)) {
            try {
                link.enableNotifications(FujiBle.SVC_CAMERA_STATE, FujiBle.CH_LOCATION_SYNC_STATE)
            } catch (_: com.fujixfer.core.GattLink.GattException) {
                DebugLog.detail("位置请求通知不可用，继续定时同步")
            }
        }
        var lastSent = 0L
        var lastFix = 0L
        val fixes = Fixes()
        var requested = 0
        try {
            while (available() && link.isConnected && manager.isLocationEnabled) {
                val period = seconds(this)
                if (period != requested) {
                    manager.removeUpdates(fixes)
                    requested = 0
                    if (!FujiLocation.enabled(link)) {
                        report(R.string.geo_camera_off)
                        Thread.sleep(5000)
                        continue
                    }
                    for (provider in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
                        if (manager.isProviderEnabled(provider))
                            manager.requestLocationUpdates(provider, period * 1000L, 0f, fixes, Looper.getMainLooper())
                    }
                    requested = period
                }
                val now = SystemClock.elapsedRealtime()
                if (lastSent == 0L || now - lastSent >= period * 1000L) {
                    val fix = fixes.latest
                    if (fix == null || fix.elapsedRealtimeNanos <= lastFix || !valid(fix)) {
                        if (lastSent == 0L || now - lastSent >= period * 1000L + 5000)
                            report(R.string.geo_wait_fix)
                    } else if (!FujiLocation.enabled(link)) {
                        requested = 0
                    } else if (available()) {
                        FujiLocation.send(link, fix.latitude, fix.longitude, if (fix.hasAltitude()) fix.altitude else 0.0,
                            if (fix.hasSpeed()) fix.speed else 0f, fix.time)
                        lastSent = SystemClock.elapsedRealtime()
                        lastFix = fix.elapsedRealtimeNanos
                        lastSyncAt = System.currentTimeMillis()
                        prefs(this).edit().putLong(LAST_AT, lastSyncAt).apply()
                        main.post { messageId = R.string.geo_sent; refreshNotification() }
                        report(R.string.geo_sent)
                    }
                } else report(R.string.geo_sent)
                link.awaitNotification(FujiBle.CH_LOCATION_SYNC_STATE, 1500)
            }
            if (!link.isConnected && available()) report(R.string.geo_retry)
        } finally {
            manager.removeUpdates(fixes)
        }
    }

    private fun valid(fix: Location) = FujiLocation.usable(fix.latitude, fix.longitude, fix.accuracy,
        TimeUnit.NANOSECONDS.toMillis(SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos))

    private inner class Fixes : LocationListener {
        @Volatile var latest: Location? = null
        override fun onLocationChanged(location: Location) {
            val old = latest
            if (!valid(location)) return
            // Prefer GPS to a coarser network fix delivered at almost the same instant.
            if (old == null || location.elapsedRealtimeNanos > old.elapsedRealtimeNanos &&
                (location.accuracy <= old.accuracy || location.elapsedRealtimeNanos - old.elapsedRealtimeNanos > 5_000_000_000L))
                latest = location
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Legacy location callback")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    override fun onDestroy() {
        if (active === this) {
            active = null
            worker.interrupt()
            main.removeCallbacksAndMessages(null)
            if (status != R.string.geo_permission) status = 0
        }
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
