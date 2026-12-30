package com.fujixfer.app

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import com.fujixfer.core.PacketLink
import com.fujixfer.core.Ptp
import com.fujixfer.core.PtpResponseException
import com.fujixfer.core.PtpSession
import com.fujixfer.core.UsbProfile
import java.io.IOException

/** PTP over USB bulk, fed into the same PtpSession/TransferEngine used for Wi-Fi. */
object UsbCamera {
    const val FUJI_VENDOR_ID = 0x04CB

    const val PREF_COMPAT = "usbCompatibility"
    private const val BULK_CHUNK = 16 * 1024
    private const val TIMEOUT_MS = 10_000

    internal fun log(message: String, error: Boolean = false) =
        DebugLog.add("USB $message", LogKind.CAMERA, error)

    internal fun id(device: UsbDevice) = "%04X:%04X".format(device.vendorId, device.productId)

    fun findDevice(usb: UsbManager): UsbDevice? =
        usb.deviceList.values.firstOrNull { it.vendorId == FUJI_VENDOR_ID }
            ?: usb.deviceList.values.firstOrNull { d -> (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE } }

    fun findPtpInterface(device: UsbDevice): UsbInterface? =
        (0 until device.interfaceCount).map { device.getInterface(it) }
            .firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }

    fun hasMassStorageOnly(device: UsbDevice): Boolean =
        findPtpInterface(device) == null &&
            (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }

    fun openSession(usb: UsbManager, device: UsbDevice, compatibility: Boolean, attempt: Int): PtpSession {
        val profile = UsbProfile.forAttempt(compatibility, attempt)
        log("attempt=${attempt + 1} device=${id(device)} permission=${usb.hasPermission(device)} " +
            "profile=$profile read=${profile.readBytes} openTid=${profile.openTid}")
        val iface = findPtpInterface(device) ?: throw IOException("USB: no PTP interface")
        var inEp: UsbEndpoint? = null
        var outEp: UsbEndpoint? = null
        for (i in 0 until iface.endpointCount) {
            val e = iface.getEndpoint(i)
            if (e.type != UsbConstants.USB_ENDPOINT_XFER_BULK) continue
            if (e.direction == UsbConstants.USB_DIR_IN) inEp = e else outEp = e
        }
        if (inEp == null || outEp == null) throw IOException("USB: missing PTP bulk endpoints")
        log("interface=${iface.id} class=${iface.interfaceClass}/${iface.interfaceSubclass}/${iface.interfaceProtocol} " +
            "IN=0x${inEp.address.toString(16)}/${inEp.maxPacketSize} OUT=0x${outEp.address.toString(16)}/${outEp.maxPacketSize}")
        val conn = usb.openDevice(device) ?: throw IOException("USB openDevice failed")
        var claimed = false
        try {
            claimed = conn.claimInterface(iface, true)
            if (!claimed) throw IOException("USB claimInterface failed")
            if (compatibility && attempt > 0) {
                clearIfHalted(conn, inEp)
                clearIfHalted(conn, outEp)
            }
            // Only reset after trying all three handshakes. Legacy mode retains the old reset policy.
            val resetNeeded = if (compatibility) attempt == 3 else attempt > 0
            if (resetNeeded) {
                val reset = conn.controlTransfer(0x21, 0x66, 0, iface.id, null, 0, 1000)
                log("PTP DeviceReset rc=$reset")
                if (compatibility) Thread.sleep(300)
            }
            val bulk = UsbBulk(conn, iface, inEp, outEp)
            val session = PtpSession(PacketLink(bulk, profile.readBytes, TIMEOUT_MS, TIMEOUT_MS))
            session.openUsbSession(profile, bulk::trace)
            log("session ready profile=$profile nextTid=${session.nextTransactionId()}")
            return session
        } catch (e: Exception) {
            if (claimed) runCatching { conn.releaseInterface(iface) }
            conn.close()
            // The shared lister stops on DeviceBusy. During USB setup a camera may still be starting.
            if (compatibility && e is PtpResponseException && e.responseCode == Ptp.RC_DEVICE_BUSY) {
                throw IOException("USB DeviceBusy during handshake", e)
            }
            throw e
        }
    }

    /** GET_STATUS on the bulk endpoint. Clear only a reported HALT, never repeat an in-flight PTP operation. */
    private fun clearIfHalted(conn: UsbDeviceConnection, ep: UsbEndpoint) {
        val status = ByteArray(2)
        val n = conn.controlTransfer(0x82, 0, 0, ep.address, status, 2, 500)
        val halted = n == 2 && (status[0].toInt() and 1) != 0
        val clear = if (halted) conn.controlTransfer(0x02, 1, 0, ep.address, null, 0, 500) else null
        val state = if (n == 2) Ptp.u16(status, 0).toString() else "unavailable($n)"
        log("endpoint=0x${ep.address.toString(16)} status=$state" + if (clear != null) " clearHalt=$clear" else "")
    }

    private class UsbBulk(
        private val conn: UsbDeviceConnection,
        private val iface: UsbInterface,
        private val inEp: UsbEndpoint,
        private val outEp: UsbEndpoint,
    ) : PacketLink.Bulk {
        private var command = "none"
        private var commands = 0
        private var bytesIn = 0L
        private val closed = java.util.concurrent.atomic.AtomicBoolean()

        // Full trace in the export. Sample repetitive successes on large cards for the UI and logcat.
        fun trace(line: String) {
            if (line.startsWith("folder ")) {
                log(line)
                return
            }
            val failed = " -> OK " !in line
            if (commands <= 8 || commands % 250 == 0 || failed) log("PTP $line", failed)
            else DebugLog.detail("USB PTP $line")
        }

        private fun failure(direction: String, n: Int, requested: Int, start: Long, limit: Int): Nothing {
            val ms = SystemClock.elapsedRealtime() - start
            val reason = if (ms >= limit) "deadline" else "transfer error"
            val detail = "USB bulk-$direction $reason op=$command rc=$n requested=$requested " +
                "received=$bytesIn elapsed=${ms}ms limit=${limit}ms"
            DebugLog.add(detail, LogKind.CAMERA, error = true)
            throw IOException(detail)
        }

        override fun read(buf: ByteArray, maxLen: Int, timeoutMs: Int): Int {
            val start = SystemClock.elapsedRealtime()
            val n = conn.bulkTransfer(inEp, buf, maxLen, timeoutMs)
            if (n < 0) failure("in", n, maxLen, start, timeoutMs)
            if (commands <= 4) log("IN op=$command requested=$maxLen bytes=$n elapsed=${SystemClock.elapsedRealtime() - start}ms")
            bytesIn += n
            return n
        }

        override fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) {
            if (len >= Ptp.HEADER_SIZE && Ptp.u16(buf, off + 4) == Ptp.TYPE_COMMAND) {
                command = "0x${Ptp.u16(buf, off + 6).toString(16)} tid=${Ptp.u32(buf, off + 8)}"
                commands++
                bytesIn = 0
                if (commands <= 4) log("OUT op=$command bytes=$len")
            }
            var pos = off
            var left = len
            while (left > 0) {
                val size = minOf(left, BULK_CHUNK)
                val start = SystemClock.elapsedRealtime()
                val n = conn.bulkTransfer(outEp, buf, pos, size, timeoutMs)
                if (n <= 0) failure("out", n, size, start, timeoutMs)
                pos += n
                left -= n
            }
        }

        override fun close() {
            if (!closed.compareAndSet(false, true)) return
            try {
                conn.releaseInterface(iface)
            } catch (e: RuntimeException) {
                log("release during detach: $e")
            } finally {
                conn.close()
            }
        }
    }
}
