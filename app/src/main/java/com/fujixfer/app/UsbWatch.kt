package com.fujixfer.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Tied to a single camera session. Does not depend on a pending camera command or an open activity. */
internal class UsbWatch(
    private val context: Context,
    private val camera: UsbDevice,
    private val disconnected: (UsbWatch, String) -> Unit,
) : AutoCloseable {
    private val active = AtomicBoolean(true)
    private val monitor = Executors.newSingleThreadScheduledExecutor()
    private val usb = context.getSystemService(UsbManager::class.java)
    private fun matches(d: UsbDevice?) = d != null && d.deviceName == camera.deviceName &&
        d.deviceId == camera.deviceId && d.vendorId == camera.vendorId && d.productId == camera.productId

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != UsbManager.ACTION_USB_DEVICE_DETACHED || !active.get()) return
            if (matches(intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE))) {
                disconnected(this@UsbWatch, "ACTION_USB_DEVICE_DETACHED")
            }
        }
    }

    fun start() {
        val filter = IntentFilter(UsbManager.ACTION_USB_DEVICE_DETACHED)
        if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else context.registerReceiver(receiver, filter)
        // Some phones delay or omit the broadcast. Inspect Android's device table, never poll PTP.
        monitor.scheduleWithFixedDelay({
            if (active.get()) {
                val present = try {
                    matches(usb.deviceList[camera.deviceName])
                } catch (e: RuntimeException) {
                    DebugLog.detail("USB presence check: $e")
                    true
                }
                if (!present && active.get()) disconnected(this, "device missing")
            }
        }, 1, 1, TimeUnit.SECONDS)
    }

    override fun close() {
        if (!active.getAndSet(false)) return
        monitor.shutdown()
        try {
            context.unregisterReceiver(receiver)
        } catch (_: IllegalArgumentException) {
            // Registration did not finish.
        }
    }
}
