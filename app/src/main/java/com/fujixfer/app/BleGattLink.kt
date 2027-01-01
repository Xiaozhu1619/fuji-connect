package com.fujixfer.app

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.os.Build
import com.fujixfer.core.FujiBle
import com.fujixfer.core.GattLink
import java.io.IOException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Blocking wrapper around BluetoothGatt: one operation at a time, each waiting for its callback.
 * Must not be used from the main thread.
 */
@SuppressLint("MissingPermission")
class BleGattLink(private val context: Context, private val device: BluetoothDevice) : GattLink {
    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val OP_TIMEOUT_MS = 10_000L
    }

    private class Result(val status: Int, val value: ByteArray?)

    // Never hold state while waiting. close() must be able to wake a pending request.
    private val state = Any()
    private val operation = Any()
    private var closed = false
    private val end = ByteArray(0)
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var pending: CompletableFuture<Result>? = null
    private val connected = CompletableFuture<Unit>()
    private val discovered = CompletableFuture<Int>()
    private val mtu = CompletableFuture<Int>()
    private val chars = ConcurrentHashMap<String, BluetoothGattCharacteristic>()
    private val notifications = ConcurrentHashMap<String, LinkedBlockingQueue<ByteArray>>()

    @Volatile var isConnected = false
        private set

    val address: String get() = device.address

    private fun failWaiters(e: IOException) {
        isConnected = false
        connected.completeExceptionally(e)
        discovered.completeExceptionally(e)
        mtu.complete(0)
        pending?.completeExceptionally(e)
        notifications.values.forEach { it.clear(); it.offer(end) }
    }

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
            synchronized(state) {
                if (closed || g !== gatt) return
                DebugLog.add("BLE 连接状态：status=$status newState=$newState")
                if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                    isConnected = true
                    connected.complete(Unit)
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                    closed = true
                    failWaiters(IOException("相机蓝牙连接已断开（代码 $status）"))
                }
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, value: Int, status: Int) {
            if (g !== gatt || !isConnected) return
            DebugLog.add("BLE MTU=$value status=$status")
            mtu.complete(if (status == BluetoothGatt.GATT_SUCCESS) value else 23)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            if (g === gatt && isConnected) discovered.complete(status)
        }

        @Deprecated("Android < 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            if (Build.VERSION.SDK_INT < 33) finish(g, status, ch.value)
        }

        override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
            finish(g, status, value)
        }

        override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
            finish(g, status, null)
        }

        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
            finish(g, status, null)
        }

        @Deprecated("Android < 13")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) deliver(g, ch.uuid, ch.value ?: ByteArray(0))
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
            deliver(g, ch.uuid, value)
        }
    }

    private fun finish(g: BluetoothGatt, status: Int, value: ByteArray?) {
        if (g === gatt && isConnected) pending?.complete(Result(status, value))
    }

    /** Called for every notification (on the Bluetooth thread), with the upper-case characteristic UUID. */
    @Volatile var onNotify: ((String, ByteArray) -> Unit)? = null

    private fun deliver(g: BluetoothGatt, uuid: UUID, value: ByteArray) {
        if (g !== gatt || !isConnected) return
        DebugLog.add("BLE 通知 ${DebugLog.short(uuid.toString())} = ${DebugLog.hex(value)}")
        val queue = queueFor(key(uuid))
        val copy = value.clone()
        if (!queue.offer(copy)) {
            queue.poll()
            queue.offer(copy)
        }
        onNotify?.invoke(key(uuid), value)
    }

    private fun queueFor(k: String) = notifications.computeIfAbsent(k) { LinkedBlockingQueue(64) }

    private fun key(uuid: UUID) = uuid.toString().uppercase(Locale.ROOT)

    /** Connects, raises the MTU like XApp (185) where Android does not do it on its own, and discovers the services. */
    fun connect(timeoutMs: Long = 15_000, minimumMtu: Int = 0) {
        DebugLog.add("BLE 正在连接 ${device.name} ${device.address}（绑定状态=${device.bondState}，类型=${device.type}）")
        val g = synchronized(state) {
            if (closed || gatt != null) throw IOException("蓝牙连接已关闭或已使用")
            device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)?.also { gatt = it }
                ?: throw IOException("无法打开蓝牙连接")
        }
        await(connected, timeoutMs, "蓝牙无法连接到相机")
        // XApp's order: MTU, then services, no connection priority. The MTU answer came ~4.5 s after the link on
        // every X-M5 connection, with CONNECTION_PRIORITY_HIGH (4 to 13 Nov) and without it (13 Nov, 20:50). From
        // Android 14 the system exchanges the MTU by itself right after the link (517 asked, 255 here) and ignores
        // the value an app asks: on those phones the request is skipped and discovery starts at once.
        val t0 = System.currentTimeMillis()
        // The position report needs 23 bytes plus the ATT header, even on a fresh Android 14 link.
        if ((minimumMtu > 23 || Build.VERSION.SDK_INT < 34) && g.requestMtu(FujiBle.MTU)) {
            try {
                mtu.get(5, TimeUnit.SECONDS)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("蓝牙协商已取消", e)
            } catch (e: Exception) {
                // keep the default MTU
            }
        }
        if (minimumMtu > 23) {
            // A shared Android GATT may already have negotiated its MTU without a callback for this client.
            val negotiated = mtu.getNow(0)
            DebugLog.detail("位置同步 MTU：$negotiated，最小值 $minimumMtu")
            if (negotiated in 1 until minimumMtu) throw IOException("蓝牙 MTU 不足，无法发送位置")
        }
        if (!g.discoverServices()) throw IOException("蓝牙服务搜索未启动")
        val status = await(discovered, 15_000, "相机未返回蓝牙服务列表")
        DebugLog.add("BLE 连接后 MTU 协商和服务发现耗时 ${System.currentTimeMillis() - t0} ms")
        if (status != BluetoothGatt.GATT_SUCCESS) throw GattLink.GattException("蓝牙服务", status)
        for (s in g.services) {
            DebugLog.add("BLE 服务 ${key(s.uuid)}：" + s.characteristics.joinToString(" ") {
                DebugLog.short(it.uuid.toString()) + "/" + it.properties.toString(16)
            })
            for (c in s.characteristics) chars.putIfAbsent(key(c.uuid), c)
        }
    }

    private fun <T> await(f: CompletableFuture<T>, ms: Long, timeoutMessage: String): T {
        try {
            return f.get(ms, TimeUnit.MILLISECONDS)
        } catch (e: TimeoutException) {
            throw IOException(timeoutMessage)
        } catch (e: ExecutionException) {
            throw (e.cause as? IOException) ?: IOException(e.cause?.message ?: timeoutMessage)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("已中断")
        }
    }

    /**
     * The characteristic inside the given service. The same UUID can exist in two services on one body
     * (legacy and RED): only when the service is missing altogether do we fall back to any instance.
     */
    private fun find(service: String, uuid: String): BluetoothGattCharacteristic? {
        val g = gatt ?: return null
        val svc = g.getService(UUID.fromString(service))
        if (svc != null) return svc.getCharacteristic(UUID.fromString(uuid))
        return chars[uuid.uppercase(Locale.ROOT)]
    }

    private fun characteristic(service: String, uuid: String): BluetoothGattCharacteristic =
        find(service, uuid) ?: throw IOException("缺少蓝牙特征：${DebugLog.short(uuid)}")

    /** Runs one GATT request and waits for its callback; retries a few times if the stack is busy. */
    private fun gattOp(what: String, start: (BluetoothGatt) -> Boolean): ByteArray? = synchronized(operation) {
        for (attempt in 1..5) {
            val f = CompletableFuture<Result>()
            try {
                val started = synchronized(state) {
                    val g = gatt ?: throw IOException("蓝牙未连接")
                    if (closed || !isConnected) throw IOException("相机蓝牙已断开")
                    pending = f
                    start(g)
                }
                if (started) {
                    // No request id in Android callbacks. A timed-out GATT cannot safely be reused.
                    val r = try {
                        await(f, OP_TIMEOUT_MS, "$what：相机未响应蓝牙请求")
                    } catch (e: IOException) {
                        close()
                        throw e
                    }
                    if (r.status != BluetoothGatt.GATT_SUCCESS) {
                        DebugLog.add("BLE $what → GATT 状态 ${r.status}")
                        throw GattLink.GattException(what, r.status)
                    }
                    return@synchronized r.value
                }
            } finally {
                pending = null
            }
            sleep(150)
        }
        throw IOException("$what：手机拒绝蓝牙请求")
    }

    override fun has(service: String, characteristic: String): Boolean = find(service, characteristic) != null

    override fun read(service: String, characteristic: String): ByteArray {
        val c = characteristic(service, characteristic)
        return gattOp("读取 ${DebugLog.short(characteristic)}") { it.readCharacteristic(c) } ?: ByteArray(0)
    }

    @Suppress("DEPRECATION")
    override fun write(service: String, characteristic: String, value: ByteArray) {
        val c = characteristic(service, characteristic)
        gattOp("写入 ${DebugLog.short(characteristic)}，服务 ${DebugLog.short(service)}") { g ->
            if (Build.VERSION.SDK_INT >= 33) {
                g.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                c.setValue(value)
                g.writeCharacteristic(c)
            }
        }
    }

    @Suppress("DEPRECATION")
    override fun enableNotifications(service: String, characteristic: String) {
        val c = characteristic(service, characteristic)
        val g = gatt ?: throw IOException("蓝牙未连接")
        queueFor(characteristic.uppercase(Locale.ROOT)).clear()
        if (!g.setCharacteristicNotification(c, true)) throw IOException("无法启用蓝牙通知")
        val d = c.getDescriptor(CCCD) ?: return
        val v = if (c.properties and BluetoothGattCharacteristic.PROPERTY_INDICATE != 0) {
            BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
        } else {
            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        }
        gattOp("蓝牙通知") { gg ->
            if (Build.VERSION.SDK_INT >= 33) {
                gg.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS
            } else {
                d.setValue(v)
                gg.writeDescriptor(d)
            }
        }
    }

    override fun awaitNotification(characteristic: String, timeoutMs: Long): ByteArray? {
        val queue = queueFor(characteristic.uppercase(Locale.ROOT))
        if (!isConnected) throw IOException("相机蓝牙已断开")
        return try {
            val value = queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
            if (value === end || !isConnected) throw IOException("相机蓝牙已断开")
            value
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("已中断")
        }
    }

    override fun isBonded(): Boolean = device.bondState == BluetoothDevice.BOND_BONDED

    override fun requestBond() {
        DebugLog.add("BLE 请求绑定（当前状态 ${device.bondState}）")
        if (device.bondState == BluetoothDevice.BOND_NONE) device.createBond()
    }

    override fun sleep(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("已中断")
        }
    }

    /** Back to the balanced connection interval (the default) after lowPower(), e.g. after a download. */
    fun relaxPriority() = setPriority(BluetoothGatt.CONNECTION_PRIORITY_BALANCED)

    /**
     * Longest connection interval (about 100-125 ms): while photos go over Wi-Fi this link only carries the camera's
     * state notifications. Bluetooth and Wi-Fi share the 2.4 GHz band, on the phone and on the camera.
     */
    fun lowPower() = setPriority(BluetoothGatt.CONNECTION_PRIORITY_LOW_POWER)

    private fun setPriority(priority: Int) {
        val g = gatt ?: return
        if (!isConnected) return
        try {
            g.requestConnectionPriority(priority)
        } catch (e: SecurityException) {
            // permission withdrawn meanwhile: the link stays as it is
        }
    }

    fun close() {
        val g = synchronized(state) {
            closed = true
            onNotify = null
            failWaiters(IOException("蓝牙连接已关闭"))
            val current = gatt ?: return
            gatt = null
            current
        }
        DebugLog.add("BLE 正在断开与 ${device.address} 的连接")
        try {
            g.disconnect()
        } catch (e: Exception) {
            // already gone
        }
        runCatching { g.close() }
    }
}
