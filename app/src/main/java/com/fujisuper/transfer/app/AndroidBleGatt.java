package com.fujisuper.transfer.app;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.bluetooth.BluetoothGattService;
import android.bluetooth.BluetoothProfile;
import android.content.Context;
import android.os.Looper;
import android.util.Log;

import com.fujisuper.transfer.core.BleGatt;
import com.fujisuper.transfer.core.FujiBleProtocol;

import java.io.Closeable;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * BluetoothGatt-backed {@link BleGatt}. One blocking GATT operation at a time, notifications queued per
 * characteristic. Characteristics are located by UUID across all services (matching the reference client).
 * Uses WRITE_TYPE_DEFAULT and skips MTU negotiation (verified reliable on X-H2 firmware 05.20).
 */
public final class AndroidBleGatt implements BleGatt, Closeable {
    private static final String TAG = "FujiBle";
    private static final UUID CCCD = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb");

    private final Context ctx;
    private final BluetoothDevice device;
    private BluetoothGatt gatt;
    private final Object lock = new Object();
    private final Object opLock = new Object();
    private final CompletableFuture<Void> connected = new CompletableFuture<>();
    private final CompletableFuture<Void> disconnected = new CompletableFuture<>();
    private volatile CompletableFuture<Integer> servicesFuture;
    private volatile CompletableFuture<Integer> mtuFuture;
    private CompletableFuture<byte[]> readFuture;
    private String readCharUuid;
    private CompletableFuture<Integer> writeFuture;
    private String writeCharUuid;
    private CompletableFuture<Integer> descFuture;
    private final Map<String, LinkedBlockingQueue<byte[]>> notificationQueues = new ConcurrentHashMap<>();
    private volatile boolean closed;
    private volatile boolean disconnectedFlag;

    private android.content.BroadcastReceiver bondReceiver;
    private volatile boolean receiverRegistered;

    private AndroidBleGatt(Context ctx, BluetoothDevice device) {
        this.ctx = ctx.getApplicationContext();
        this.device = device;
        registerBondReceiver();
    }

    private void registerBondReceiver() {
        try {
            bondReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context context, android.content.Intent intent) {
                    try {
                        String act = intent.getAction();
                        BluetoothDevice dev = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                        if (dev != null && !dev.getAddress().equalsIgnoreCase(device.getAddress())) return;
                        if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(act)) {
                            int oldS = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, -1);
                            int newS = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1);
                            int reason = intent.getIntExtra("android.bluetooth.device.extra.REASON", -99);
                            Log.w(TAG, "BOND STATE CHANGED: " + oldS + " -> " + newS + " reason=" + reason);
                            DiagLog.add("BOND", "BOND STATE CHANGED " + oldS + " -> " + newS + " reason=" + reason);
                        } else if (BluetoothDevice.ACTION_PAIRING_REQUEST.equals(act)) {
                            int variant = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_VARIANT, -1);
                            int key = intent.getIntExtra(BluetoothDevice.EXTRA_PAIRING_KEY, -1);
                            Log.w(TAG, "PAIRING REQUEST BROADCAST: variant=" + variant + " key=" + key
                                    + " (请在手机弹窗和相机上确认配对)");
                            DiagLog.add("BOND", "PAIRING REQUEST variant=" + variant + " key=" + key);
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
            f.addAction(BluetoothDevice.ACTION_PAIRING_REQUEST);
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(bondReceiver, f, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(bondReceiver, f);
            }
            receiverRegistered = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "register bond receiver failed: " + e);
        }
    }

    /** Connects GATT and discovers services. Blocking; call from a worker thread. */
    public static AndroidBleGatt open(Context ctx, BluetoothDevice device, long timeoutMs) throws IOException {
        AndroidBleGatt link = new AndroidBleGatt(ctx, device);
        try {
            link.connect(timeoutMs);
            return link;
        } catch (IOException | RuntimeException e) {
            link.close();
            if (e instanceof IOException) throw (IOException) e;
            throw new IOException("蓝牙连接失败：" + e.getMessage(), e);
        }
    }

    private void connect(long timeoutMs) throws IOException {
        DiagLog.add("GATT", "connectGatt LE addr=" + device.getAddress() + " bondState=" + safeBondState()
                + " sdk=" + android.os.Build.VERSION.SDK_INT);
        try {
            gatt = device.connectGatt(ctx, false, callback, BluetoothDevice.TRANSPORT_LE);
        } catch (SecurityException e) {
            throw new IOException("缺少蓝牙连接权限，请在系统设置中允许“附近设备”权限", e);
        }
        if (gatt == null) throw new IOException("无法发起蓝牙连接");
        try {
            waitVoid(connected, timeoutMs, "连接相机蓝牙超时（请确认相机在附近、蓝牙已打开，且没有连着官方 App）");
        } catch (IOException e) {
            DiagLog.add("GATT", "connect failed: " + e.getMessage());
            throw e;
        }
        DiagLog.add("GATT", "GATT connected callback OK");

        // tiaxter BleGattLink.connect: MTU first (185 like XApp), then discoverServices; no connection priority.
        // From Android 14 (SDK 34) the system exchanges MTU right after link itself -> skip requestMtu there.
        // On Android 12/13 if no MTU reply within 5s, keep default MTU and continue (non-fatal, never cached).
        if (android.os.Build.VERSION.SDK_INT < 34) {
            long mt0 = System.currentTimeMillis();
            CompletableFuture<Integer> mf = new CompletableFuture<>();
            synchronized (lock) {
                mtuFuture = mf;
            }
            try {
                DiagLog.add("GATT", "requestMtu(185)...");
                boolean req = gatt.requestMtu(185);
                if (req) {
                    Integer mv = mf.get(5000, TimeUnit.MILLISECONDS);
                    DiagLog.add("GATT", "onMtuChanged value=" + mv + " in " + (System.currentTimeMillis() - mt0) + "ms");
                } else {
                    DiagLog.add("GATT", "requestMtu(185) returned false -> default MTU");
                }
            } catch (SecurityException se) {
                throw new IOException("缺少蓝牙权限，无法设置蓝牙参数", se);
            } catch (Exception ex) {
                if (disconnectedFlag || closed) {
                    throw new FujiBleProtocol.BleException(-1, "协商蓝牙参数时连接断开");
                }
                DiagLog.add("GATT", "MTU no reply in 5s (keep default MTU and continue): " + ex.getClass().getSimpleName());
            } finally {
                synchronized (lock) {
                    if (mtuFuture == mf) mtuFuture = null;
                }
            }
        } else {
            DiagLog.add("GATT", "SDK>=34: system exchanges MTU automatically -> skip requestMtu");
        }

        CompletableFuture<Integer> f = new CompletableFuture<>();
        synchronized (lock) {
            servicesFuture = f;
        }
        boolean started;
        try {
            started = gatt.discoverServices();
        } catch (SecurityException e) {
            throw new IOException("缺少蓝牙权限", e);
        }
        if (!started) {
            synchronized (lock) {
                if (servicesFuture == f) servicesFuture = null;
            }
            throw new IOException("读取相机蓝牙服务失败：discoverServices 未启动");
        }
        try {
            Integer st = waitFuture(f, 15000, "读取相机蓝牙服务超时");
            if (st != null && st == BluetoothGatt.GATT_SUCCESS) {
                List<BluetoothGattService> list = gatt.getServices();
                Log.i(TAG, "services discovered ok: count=" + (list == null ? 0 : list.size()));
                DiagLog.add("GATT", "discoverServices OK count=" + (list == null ? 0 : list.size())
                        + " keySvcMap=" + keyServiceMap(list));
                return;
            }
            FujiBleProtocol.BleException err = new FujiBleProtocol.BleException(st == null ? -1 : st,
                    "读取相机蓝牙服务失败（GATT " + st + "）");
            DiagLog.add("GATT", err.getMessage());
            throw err;
        } finally {
            synchronized (lock) {
                if (servicesFuture == f) servicesFuture = null;
            }
        }
    }

    private int safeBondState() {
        try {
            return device.getBondState();
        } catch (RuntimeException e) {
            return -1;
        }
    }

    private static String keyServiceMap(List<BluetoothGattService> list) {
        String[] wanted = {
                FujiBleProtocol.CH_PAIRING_KEY, FujiBleProtocol.CH_DEVICE_NAME, FujiBleProtocol.CH_IDENTIFICATION_NUMBER,
                FujiBleProtocol.CH_FUNCTION_LAUNCH_REQUEST, FujiBleProtocol.CH_AP_STATE, FujiBleProtocol.CH_SSID
        };
        StringBuilder sb = new StringBuilder();
        for (String w : wanted) {
            if (list == null) break;
            UUID wu = UUID.fromString(w);
            for (BluetoothGattService s : list) {
                if (s.getCharacteristic(wu) != null) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(w.substring(0, 8)).append('@').append(s.getUuid().toString().substring(0, 8));
                }
            }
        }
        return sb.toString();
    }

    private final BluetoothGattCallback callback = new BluetoothGattCallback() {
        @Override
        public void onConnectionStateChange(BluetoothGatt g, int status, int newState) {
            Log.i(TAG, "ble state " + newState + " status " + status);
            DiagLog.add("GATT", "onConnectionStateChange newState=" + newState + " status=" + status);
            if (newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS) {
                disconnectedFlag = false;
                connected.complete(null);
            } else if (newState == BluetoothProfile.STATE_CONNECTED) {
                disconnectedFlag = true;
                connected.completeExceptionally(new FujiBleProtocol.BleException(status,
                        "蓝牙连接失败（GATT " + status + "）"));
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                disconnectedFlag = true;
                if (!connected.isDone()) {
                    connected.completeExceptionally(new FujiBleProtocol.BleException(status,
                            status == 133 ? "蓝牙连接失败（GATT 133）" : "无法连接相机蓝牙（GATT " + status + "）"));
                }
                disconnected.complete(null);
                failPending(new FujiBleProtocol.BleException(status, "相机蓝牙断开了（status " + status + "）"));
            }
        }

        @Override
        public void onMtuChanged(BluetoothGatt g, int mtu, int status) {
            CompletableFuture<Integer> mf;
            synchronized (lock) {
                mf = mtuFuture;
            }
            if (mf != null) {
                if (status == BluetoothGatt.GATT_SUCCESS) mf.complete(mtu);
                else mf.completeExceptionally(new FujiBleProtocol.BleException(status, "MTU 协商失败（GATT " + status + "）"));
            }
        }

        @Override
        public void onServicesDiscovered(BluetoothGatt g, int status) {
            CompletableFuture<Integer> f;
            synchronized (lock) {
                f = servicesFuture;
            }
            if (f != null) f.complete(status);
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic ch, int status) {
            if (android.os.Build.VERSION.SDK_INT < 33) handleRead(ch.getUuid(), ch.getValue(), status);
        }

        @Override
        public void onCharacteristicRead(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value, int status) {
            handleRead(ch.getUuid(), value, status);
        }

        @Override
        public void onCharacteristicWrite(BluetoothGatt g, BluetoothGattCharacteristic ch, int status) {
            CompletableFuture<Integer> f;
            synchronized (lock) {
                if (writeFuture == null || writeCharUuid == null
                        || !ch.getUuid().toString().equalsIgnoreCase(writeCharUuid)) {
                    Log.w(TAG, "ignoring stale write callback for " + ch.getUuid().toString().substring(0, 8));
                    return;
                }
                f = writeFuture;
                writeFuture = null;
                writeCharUuid = null;
            }
            f.complete(status);
        }

        @Override
        public void onDescriptorWrite(BluetoothGatt g, BluetoothGattDescriptor d, int status) {
            CompletableFuture<Integer> f;
            synchronized (lock) {
                f = descFuture;
                descFuture = null;
            }
            if (f != null) f.complete(status);
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch) {
            if (android.os.Build.VERSION.SDK_INT < 33) enqueueValue(ch.getUuid(), ch.getValue());
        }

        @Override
        public void onCharacteristicChanged(BluetoothGatt g, BluetoothGattCharacteristic ch, byte[] value) {
            enqueueValue(ch.getUuid(), value);
        }
    };

    private void handleRead(UUID cbUuid, byte[] value, int status) {
        CompletableFuture<byte[]> f;
        String chUuid;
        synchronized (lock) {
            if (readFuture == null || readCharUuid == null || !cbUuid.toString().equalsIgnoreCase(readCharUuid)) {
                Log.w(TAG, "ignoring stale read callback for " + cbUuid.toString().substring(0, 8));
                return;
            }
            f = readFuture;
            chUuid = readCharUuid;
            readFuture = null;
            readCharUuid = null;
        }
        if (status == BluetoothGatt.GATT_SUCCESS) {
            f.complete(value == null ? new byte[0] : value.clone());
        } else {
            f.completeExceptionally(new FujiBleProtocol.BleException(status,
                    "读取蓝牙数据失败（GATT " + status + "），特征 " + (chUuid == null ? "?" : shortId(chUuid)),
                    chUuid));
        }
    }

    private void enqueueValue(UUID uuid, byte[] value) {
        if (value == null || uuid == null) return;
        LinkedBlockingQueue<byte[]> q = notificationQueues.computeIfAbsent(key(uuid.toString()), k -> new LinkedBlockingQueue<>());
        while (q.size() >= 32) q.poll();
        q.offer(value.clone());
    }

    private void failPending(IOException e) {
        synchronized (lock) {
            if (readFuture != null) {
                readFuture.completeExceptionally(e);
                readFuture = null;
            }
            if (writeFuture != null) {
                writeFuture.completeExceptionally(e);
                writeFuture = null;
            }
            if (descFuture != null) {
                descFuture.completeExceptionally(e);
                descFuture = null;
            }
            if (servicesFuture != null) {
                servicesFuture.completeExceptionally(e);
                servicesFuture = null;
            }
            if (mtuFuture != null) {
                mtuFuture.completeExceptionally(e);
                mtuFuture = null;
            }
        }
    }

    private static String key(String uuid) {
        return uuid.toLowerCase(Locale.ROOT);
    }

    private BluetoothGattCharacteristic requireChar(String serviceUuid, String characteristicUuid) throws IOException {
        BluetoothGatt g = gatt;
        if (g == null || closed || disconnectedFlag) throw new IOException("相机蓝牙已断开");
        UUID target;
        try {
            target = UUID.fromString(characteristicUuid);
        } catch (IllegalArgumentException e) {
            throw new IOException("非法的特征 UUID");
        }
        // Prefer the expected service instance (avoids legacy/RED duplicate characteristics on same body);
        // fall back to first match across all services only when that service doesn't hold this characteristic.
        if (serviceUuid != null && !serviceUuid.isEmpty()) {
            try {
                BluetoothGattService preferred = g.getService(UUID.fromString(serviceUuid));
                if (preferred != null) {
                    BluetoothGattCharacteristic c = preferred.getCharacteristic(target);
                    if (c != null) return c;
                }
            } catch (IllegalArgumentException ignored) {
            }
        }
        List<BluetoothGattService> services = g.getServices();
        if (services != null) {
            for (BluetoothGattService s : services) {
                BluetoothGattCharacteristic c = s.getCharacteristic(target);
                if (c != null) return c;
            }
        }
        throw new IOException("相机缺少蓝牙特征 " + characteristicUuid.substring(0, Math.min(8, characteristicUuid.length())));
    }

    private static String svcShort(BluetoothGattCharacteristic c) {
        try {
            return c.getService() != null ? c.getService().getUuid().toString().substring(0, 8) : "?";
        } catch (RuntimeException e) {
            return "?";
        }
    }

    @Override
    public boolean hasServiceCharacteristic(String serviceUuid, String characteristicUuid) {
        if (serviceUuid == null || serviceUuid.isEmpty()) return hasCharacteristic(characteristicUuid);
        try {
            BluetoothGatt g = gatt;
            if (g == null || closed) return false;
            UUID target = UUID.fromString(characteristicUuid);
            BluetoothGattService preferred = g.getService(UUID.fromString(serviceUuid));
            if (preferred != null && preferred.getCharacteristic(target) != null) return true;
            // Fallback to global check so callers that use hasServiceCharacteristic for RED detection stay accurate:
            // for RED-specific probe we must NOT report true if it only exists in legacy service.
            return false;
        } catch (RuntimeException ignored) {
            return false;
        }
    }

    @Override
    public boolean hasCharacteristic(String characteristicUuid) {
        try {
            BluetoothGatt g = gatt;
            if (g == null || closed) return false;
            UUID target = UUID.fromString(characteristicUuid);
            List<BluetoothGattService> services = g.getServices();
            if (services == null) return false;
            for (BluetoothGattService s : services) {
                if (s.getCharacteristic(target) != null) return true;
            }
        } catch (RuntimeException ignored) {
        }
        return false;
    }

    @Override
    public byte[] read(String serviceUuid, String characteristicUuid) throws IOException {
        synchronized (opLock) {
            if (closed) throw new IOException("相机蓝牙已断开");
            BluetoothGattCharacteristic c = requireChar(serviceUuid, characteristicUuid);
            CompletableFuture<byte[]> f = new CompletableFuture<>();
            synchronized (lock) {
                readFuture = f;
                readCharUuid = characteristicUuid;
            }
            boolean started;
            try {
                started = gatt.readCharacteristic(c);
            } catch (SecurityException e) {
                synchronized (lock) {
                    if (readFuture == f) {
                        readFuture = null;
                        readCharUuid = null;
                    }
                }
                throw new FujiBleProtocol.BleException(-1, "缺少蓝牙权限", characteristicUuid);
            }
            if (!started) {
                synchronized (lock) {
                    if (readFuture == f) {
                        readFuture = null;
                        readCharUuid = null;
                    }
                }
                DiagLog.add("GATT", "read start=false " + shortId(characteristicUuid) + "@" + svcShort(c));
                throw new FujiBleProtocol.BleException(-1, "发起蓝牙读取失败", characteristicUuid);
            }
            byte[] out;
            try {
                out = waitFuture(f, 20000, "读取蓝牙数据超时（特征 " + shortId(characteristicUuid) + "）");
            } catch (IOException e) {
                synchronized (lock) {
                    if (readFuture == f) {
                        readFuture = null;
                        readCharUuid = null;
                    }
                }
                DiagLog.add("GATT", "read FAIL " + shortId(characteristicUuid) + "@" + svcShort(c) + ": " + e.getMessage());
                throw e;
            }
            Log.i(TAG, "ble read " + shortId(characteristicUuid) + " ok, " + (out == null ? 0 : out.length) + " bytes");
            return out;
        }
    }

    @Override
    public void write(String serviceUuid, String characteristicUuid, byte[] value) throws IOException {
        synchronized (opLock) {
            if (closed) throw new IOException("相机蓝牙已断开");
            BluetoothGattCharacteristic c = requireChar(serviceUuid, characteristicUuid);
            CompletableFuture<Integer> f = new CompletableFuture<>();
            synchronized (lock) {
                writeFuture = f;
                writeCharUuid = characteristicUuid;
            }
            boolean started;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    // Android 13+ non-deprecated overload (tiaxter BleGattLink.kt)
                    started = gatt.writeCharacteristic(c, value, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == 0;
                } else {
                    c.setWriteType(BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT);
                    c.setValue(value);
                    started = gatt.writeCharacteristic(c);
                }
            } catch (SecurityException e) {
                synchronized (lock) {
                    if (writeFuture == f) {
                        writeFuture = null;
                        writeCharUuid = null;
                    }
                }
                throw new FujiBleProtocol.BleException(-1, "缺少蓝牙权限", characteristicUuid);
            }
            if (!started) {
                synchronized (lock) {
                    if (writeFuture == f) {
                        writeFuture = null;
                        writeCharUuid = null;
                    }
                }
                DiagLog.add("GATT", "write start=false " + shortId(characteristicUuid) + "@" + svcShort(c));
                throw new FujiBleProtocol.BleException(-1, "发起蓝牙写入失败", characteristicUuid);
            }
            Integer status;
            try {
                status = waitFuture(f, 20000, "写入蓝牙数据超时（特征 " + shortId(characteristicUuid) + "）");
            } catch (FujiBleProtocol.BleException be) {
                synchronized (lock) {
                    if (writeFuture == f) {
                        writeFuture = null;
                        writeCharUuid = null;
                    }
                }
                DiagLog.add("GATT", "write FAIL " + shortId(characteristicUuid) + "@" + svcShort(c) + ": " + be.getMessage() + " status=" + be.status);
                throw be;
            } catch (IOException e) {
                synchronized (lock) {
                    if (writeFuture == f) {
                        writeFuture = null;
                        writeCharUuid = null;
                    }
                }
                DiagLog.add("GATT", "write FAIL " + shortId(characteristicUuid) + "@" + svcShort(c) + ": " + e.getMessage());
                throw e;
            }
            Log.i(TAG, "ble write " + shortId(characteristicUuid) + " status " + status);
            if (status == null || status != BluetoothGatt.GATT_SUCCESS) {
                int st = status == null ? -1 : status;
                DiagLog.add("GATT", "write status=" + st + " " + shortId(characteristicUuid) + "@" + svcShort(c));
                throw new FujiBleProtocol.BleException(st,
                        "写入蓝牙数据失败（GATT " + st + "），特征 " + shortId(characteristicUuid) + "@" + svcShort(c),
                        characteristicUuid);
            }
            DiagLog.add("GATT", "write OK " + shortId(characteristicUuid) + "@" + svcShort(c) + " len=" + value.length);
        }
    }

    @Override
    public void enableNotifications(String serviceUuid, String characteristicUuid) throws IOException {
        synchronized (opLock) {
            if (closed) throw new IOException("相机蓝牙已断开");
            BluetoothGattCharacteristic c = requireChar(serviceUuid, characteristicUuid);
            BluetoothGattDescriptor descriptor = c.getDescriptor(CCCD);
            if (descriptor == null) {
                try {
                    gatt.setCharacteristicNotification(c, true);
                } catch (SecurityException ignored) {
                }
                return;
            }
            notificationQueues.computeIfAbsent(key(characteristicUuid), k -> new LinkedBlockingQueue<>());
            try {
                if (!gatt.setCharacteristicNotification(c, true)) return;
            } catch (SecurityException e) {
                throw new FujiBleProtocol.BleException(-1, "缺少蓝牙权限");
            }
            byte[] descValue = (c.getProperties() & BluetoothGattCharacteristic.PROPERTY_NOTIFY) != 0
                    ? BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    : BluetoothGattDescriptor.ENABLE_INDICATION_VALUE;
            CompletableFuture<Integer> f = new CompletableFuture<>();
            synchronized (lock) {
                descFuture = f;
            }
            boolean started;
            try {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    started = gatt.writeDescriptor(descriptor, descValue) == 0;
                } else {
                    descriptor.setValue(descValue);
                    started = gatt.writeDescriptor(descriptor);
                }
            } catch (SecurityException e) {
                synchronized (lock) {
                    if (descFuture == f) descFuture = null;
                }
                throw new FujiBleProtocol.BleException(-1, "缺少蓝牙权限");
            }
            if (!started) {
                synchronized (lock) {
                    if (descFuture == f) descFuture = null;
                }
                throw new FujiBleProtocol.BleException(-1, "无法开启蓝牙通知");
            }
            Integer status;
            try {
                status = waitFuture(f, 10000, "订阅相机状态超时");
            } catch (IOException e) {
                synchronized (lock) {
                    if (descFuture == f) descFuture = null;
                }
                throw e;
            }
            if (status == null || status != BluetoothGatt.GATT_SUCCESS) {
                throw new FujiBleProtocol.BleException(status == null ? -1 : status, "订阅相机状态失败（" + status + "）");
            }
        }
    }

    @Override
    public byte[] awaitNotification(String characteristicUuid, long timeoutMs) throws IOException {
        LinkedBlockingQueue<byte[]> q = notificationQueues.computeIfAbsent(key(characteristicUuid), k -> new LinkedBlockingQueue<>());
        try {
            if (timeoutMs <= 0) return q.poll();
            return q.poll(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
    }

    @Override
    public void clearNotifications(String characteristicUuid) {
        LinkedBlockingQueue<byte[]> q = notificationQueues.get(key(characteristicUuid));
        if (q != null) q.clear();
    }

    @Override
    public boolean isBonded() {
        return bondState() == BluetoothDevice.BOND_BONDED;
    }

    @Override
    public int bondState() {
        try {
            return device.getBondState();
        } catch (SecurityException e) {
            return 10;
        }
    }

    @Override
    public boolean isConnected() {
        return !closed && !disconnectedFlag && connected.isDone() && !connected.isCompletedExceptionally();
    }

    @Override
    public void requestBond() throws IOException {
        try {
            int b = device.getBondState();
            Log.w(TAG, "requestBond() called, current bondState=" + b);
            if (b != BluetoothDevice.BOND_BONDED && b != BluetoothDevice.BOND_BONDING) {
                boolean r = device.createBond();
                Log.w(TAG, "device.createBond() returned " + r);
            }
            } catch (SecurityException e) {
                throw new IOException("缺少蓝牙配对权限", e);
            } catch (RuntimeException e) {
                Log.w(TAG, "requestBond exception: " + e);
            }
            DiagLog.add("BOND", "requestBond() invoked");
    }

    @Override
    public void sleep(long ms) throws IOException {
        if (ms <= 0) return;
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        disconnectedFlag = true;
        if (receiverRegistered && bondReceiver != null) {
            try {
                ctx.unregisterReceiver(bondReceiver);
            } catch (RuntimeException ignored) {
            }
            receiverRegistered = false;
        }
        failPending(new IOException("蓝牙连接已关闭"));
        BluetoothGatt g = gatt;
        gatt = null;
        if (g != null) {
            try {
                g.disconnect();
            } catch (RuntimeException ignored) {
            }
            if (Looper.myLooper() != Looper.getMainLooper()) sleepQuiet(150);
            try {
                g.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    public boolean isClosed() {
        return closed;
    }

    private static String shortId(String u) {
        return u.substring(0, Math.min(8, u.length())).toLowerCase(Locale.ROOT);
    }



    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void waitVoid(CompletableFuture<Void> f, long timeoutMs, String msg) throws IOException {
        try {
            f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new FujiBleProtocol.BleException(-1, msg);
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof IOException) throw (IOException) c;
            throw new IOException(c != null && c.getMessage() != null ? c.getMessage() : "蓝牙操作失败", c);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
    }

    private static <T> T waitFuture(CompletableFuture<T> f, long timeoutMs, String timeoutMessage) throws IOException {
        try {
            return f.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            throw new FujiBleProtocol.BleException(-1, timeoutMessage);
        } catch (ExecutionException e) {
            Throwable c = e.getCause();
            if (c instanceof IOException) throw (IOException) c;
            throw new IOException(c != null && c.getMessage() != null ? c.getMessage() : "蓝牙操作失败", c);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("已取消");
        }
    }
}
