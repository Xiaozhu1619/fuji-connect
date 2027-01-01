package com.fujixfer.app

import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.MacAddress
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiInfo
import android.net.wifi.WifiNetworkSuggestion
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/** Only alive while BLE is advertising this AP. Never persist credentials in app state or log them. */
internal class WifiHandoff(val ssid: String, val address: String, val password: String) {
    @Volatile var refresh = false
    @Volatile var useSpecifier = false

    @RequiresApi(30)
    fun saveIntent(): Intent {
        val ap = WifiNetworkSuggestion.Builder().setSsid(ssid).setBssid(MacAddress.fromString(address))
        if (password.isNotEmpty()) ap.setWpa2Passphrase(password)
        return Intent(Settings.ACTION_WIFI_ADD_NETWORKS)
            .putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(ap.build()))
    }

    // NetworkRequestDialog can repeatedly abort scans on Android 17. Observe actual joins instead.
    // Settings returning RESULT_OK alone does not establish a connection.
    @RequiresApi(31)
    fun await(cm: ConnectivityManager, ready: CompletableFuture<Network>, excluded: Network?,
              hasIp: (LinkProperties) -> Boolean): Network? {
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        val generation = AtomicInteger()
        fun observer() = object : ConnectivityManager.NetworkCallback(FLAG_INCLUDE_LOCATION_INFO) {
            private val id = generation.incrementAndGet()
            // ConnectivityManager delivers callbacks serially. Never combine properties from different networks.
            private val candidates = WifiCandidates<Network>()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val info = caps.transportInfo as? WifiInfo
                val verified = network != excluded && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                    info != null && CameraNetwork.matches(ssid, address, info.ssid, info.bssid)
                if (candidates.identity(network, verified) && id == generation.get()) ready.complete(network)
            }
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                if (candidates.ip(network, hasIp(lp)) && id == generation.get()) ready.complete(network)
            }
            override fun onLost(network: Network) = candidates.lost(network)
        }
        var callback = observer()
        val start = android.os.SystemClock.elapsedRealtime()
        cm.registerNetworkCallback(request, callback)
        try {
            while (!useSpecifier) {
                if (refresh) {
                    // Settings can put the app in the background and temporarily redact WifiInfo.
                    refresh = false
                    val previous = callback
                    callback = observer()
                    cm.unregisterNetworkCallback(previous)
                    cm.registerNetworkCallback(request, callback)
                }
                try {
                    return ready.get(300, TimeUnit.MILLISECONDS)
                } catch (e: TimeoutException) {
                    if (android.os.SystemClock.elapsedRealtime() - start >= 60_000) throw e
                    if (TransferState.wifiHandoff !== this) {
                        TransferState.wifiHandoff = this
                        TransferState.publish()
                    }
                }
            }
            return null
        } finally {
            if (TransferState.wifiHandoff === this) {
                TransferState.wifiHandoff = null
                TransferState.publish()
            }
            runCatching { cm.unregisterNetworkCallback(callback) }
        }
    }
}

@RequiresApi(31)
@Composable
internal fun WifiHandoffDialog(
    ap: WifiHandoff, locationReady: Boolean, enableLocation: () -> Unit,
    launch: (Intent) -> Unit, cancel: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.wifi_handoff_title)) },
        text = {
            Column {
                if (locationReady) {
                    Text(stringResource(R.string.wifi_handoff_body, ap.ssid))
                    if (ap.password.isNotEmpty()) Text(stringResource(R.string.wifi_handoff_key, ap.password))
                    TextButton(onClick = {
                        val intent = runCatching { ap.saveIntent() }.getOrElse { Intent(Settings.ACTION_WIFI_SETTINGS) }
                        launch(intent)
                    }) {
                        Text(stringResource(R.string.wifi_handoff_save))
                    }
                } else Text(stringResource(R.string.wifi_handoff_location))
                TextButton(onClick = { ap.useSpecifier = true }) {
                    Text(stringResource(R.string.wifi_handoff_search))
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (locationReady) launch(Intent(Settings.ACTION_WIFI_SETTINGS)) else enableLocation()
            }) {
                Text(stringResource(if (locationReady) R.string.wifi_handoff_settings else R.string.perm_location))
            }
        },
        dismissButton = { TextButton(onClick = cancel) { Text(stringResource(R.string.cancel)) } },
    )
}
