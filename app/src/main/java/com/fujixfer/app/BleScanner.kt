package com.fujixfer.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.os.ParcelUuid
import com.fujixfer.core.FujiBle
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Finds a Fuji body: first among devices the phone already knows (a camera held open by XApp stops
 * advertising, but its connection can be shared), then by advertisement like XApp (Fuji services or
 * company id 0x04D8), with a second unfiltered pass for phones whose hardware filters drop the adverts.
 */
@SuppressLint("MissingPermission")
object BleScanner {
    class Found(val device: BluetoothDevice, val advert: FujiBle.Advert)

    fun looksLikeFuji(name: String?) = CameraNetwork.looksLikeFuji(name)

    private fun adapter(context: Context) = (context.getSystemService(BluetoothManager::class.java)?.adapter
        ?: throw IOException(context.getString(R.string.ex_no_bluetooth))).also {
        if (!it.isEnabled) throw IOException(context.getString(R.string.ex_bluetooth_off))
    }

    /**
     * Devices already connected (GATT) or bonded that could be the camera: the stored address first,
     * then connected ones, then bonded ones whose name looks like a Fuji body.
     */
    fun knownCandidates(context: Context, storedAddress: String?): List<BluetoothDevice> {
        val adapter = adapter(context)
        val bm = context.getSystemService(BluetoothManager::class.java)
        val connected = try {
            bm?.getConnectedDevices(BluetoothProfile.GATT) ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        val bonded = try {
            adapter.bondedDevices?.toList() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        DebugLog.add("BLE 已连接：" + connected.joinToString { "${it.name} ${it.address}" }.ifEmpty { "无" })
        DebugLog.add("BLE 已配对：" + bonded.joinToString { "${it.name} ${it.address} t${it.type}" }.ifEmpty { "无" })
        val connectedAddrs = connected.map { it.address }.toSet()
        return (connected + bonded)
            .distinctBy { it.address }
            .filter { it.address.equals(storedAddress, ignoreCase = true) || looksLikeFuji(it.name) }
            .filter { it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC }
            .sortedBy {
                when {
                    it.address.equals(storedAddress, ignoreCase = true) -> 0
                    it.address in connectedAddrs -> 1
                    else -> 2
                }
            }
    }

    fun isConnected(context: Context, device: BluetoothDevice): Boolean = try {
        context.getSystemService(BluetoothManager::class.java)
            ?.getConnectionState(device, BluetoothProfile.GATT) == BluetoothProfile.STATE_CONNECTED
    } catch (e: Exception) {
        false
    }

    fun find(context: Context, timeoutMs: Long, accept: (FujiBle.Advert) -> Boolean): Found? {
        val adapter = adapter(context)
        val scanner = adapter.bluetoothLeScanner ?: throw IOException("蓝牙扫描不可用")
        val filtered = FujiBle.SCAN_SERVICES.map { ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(it)).build() } +
            ScanFilter.Builder().setManufacturerData(FujiBle.MANUFACTURER_ID, ByteArray(0)).build()
        val first = minOf(timeoutMs, 10_000L)
        try {
            scanOnce(scanner, filtered, first, "启用过滤", accept)?.let { return it }
        } catch (e: IOException) {
            if (timeoutMs <= first) throw e
            DebugLog.add("过滤扫描失败，改为完整扫描：${e.message}")
        }
        if (timeoutMs <= first) return null
        val extended = adapter.isLeExtendedAdvertisingSupported
        return try {
            scanOnce(scanner, null, timeoutMs - first, "未启用过滤", accept, extended)
        } catch (e: IOException) {
            if (!extended) throw e
            DebugLog.add("扩展扫描不可用，改用传统广播：${e.message}")
            scanOnce(scanner, null, timeoutMs - first, "未启用过滤", accept)
        }
    }

    private fun scanOnce(
        scanner: BluetoothLeScanner,
        filters: List<ScanFilter>?,
        timeoutMs: Long,
        label: String,
        accept: (FujiBle.Advert) -> Boolean,
        extended: Boolean = false,
    ): Found? {
        val result = CompletableFuture<Found>()
        val seen = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val reports = java.util.concurrent.atomic.AtomicInteger()

        fun process(r: ScanResult) {
            reports.incrementAndGet()
            val rec = r.scanRecord ?: return
            val name = rec.deviceName ?: r.device.name
            val md = rec.getManufacturerSpecificData(FujiBle.MANUFACTURER_ID)
            val uuids = (rec.serviceUuids.orEmpty() + rec.serviceData?.keys.orEmpty()).distinct().map { it.uuid.toString() }
            val adv = FujiBle.Advert.parse(name, r.device.address, md, uuids)
            val interesting = adv != null || md != null || looksLikeFuji(name)
            val matched = adv != null && accept(adv)
            if (interesting && (seen.add(r.device.address) || matched)) {
                DebugLog.add(
                    "BLE 发现 $name ${r.device.address} rssi=${r.rssi} 厂商数据长度=${md?.size ?: 0} 服务=" +
                        uuids.joinToString(",") { DebugLog.short(it) } +
                        (if (adv == null) " -> 忽略" else " -> ${if (adv.red) "RED" else "legacy"}" +
                            (if (adv.pairingMode) " 正在配对" else "")),
                )
            }
            if (adv != null && matched) result.complete(Found(r.device, adv))
        }

        fun handle(r: ScanResult) {
            if (result.isDone) return
            try {
                process(r)
            } catch (e: SecurityException) {
                result.completeExceptionally(IOException("蓝牙权限已撤销", e))
            }
        }

        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, r: ScanResult) = handle(r)

            override fun onBatchScanResults(results: MutableList<ScanResult>) = results.forEach { handle(it) }

            override fun onScanFailed(errorCode: Int) {
                result.completeExceptionally(IOException("蓝牙扫描失败（代码 $errorCode）"))
            }
        }
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .setLegacy(!extended).build()
        DebugLog.add("BLE 扫描 $label（${timeoutMs / 1000} 秒）")
        scanner.startScan(filters, settings, cb)
        try {
            return result.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            DebugLog.add("BLE 扫描 $label 结束：扩展广播=$extended，收到 $reports 条广播，富士候选 ${seen.size} 台，无匹配项")
            return null
        } catch (e: ExecutionException) {
            throw (e.cause as? IOException) ?: IOException(e.cause?.message ?: "蓝牙扫描失败")
        } finally {
            result.cancel(false)
            try {
                scanner.stopScan(cb)
            } catch (e: Exception) {
                // adapter turned off meanwhile
            }
        }
    }
}
