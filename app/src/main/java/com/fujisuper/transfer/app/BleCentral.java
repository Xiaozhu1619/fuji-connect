package com.fujisuper.transfer.app;

import android.Manifest;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanRecord;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.util.Log;

import com.fujisuper.transfer.core.FujiBleProtocol;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/** BLE scan for Fuji cameras, direct GATT connect, and bonded-device lookup. */
public final class BleCentral {
    private static final String TAG = "FujiBle";

    private BleCentral() {}

    public static final class Found {
        public final BluetoothDevice device;
        public final String name;
        public final String address;
        public final FujiBleProtocol.Advert advert;
        public final int rssi;

        public Found(BluetoothDevice device, String name, String address, FujiBleProtocol.Advert advert, int rssi) {
            this.device = device;
            this.name = name == null ? "" : name;
            this.address = address == null ? "" : address;
            this.advert = advert;
            this.rssi = rssi;
        }

        public String displayName() {
            return name.isEmpty() ? "FUJIFILM 相机" : name;
        }

        public String label() {
            return displayName() + "  ·  " + address + (advert != null && advert.pairingMode ? "  ·  配对模式" : "");
        }
    }

    public interface ScanCallback {
        void onFinished(List<Found> found);

        void onError(String message);

        default void onUpdate(int foundCount) {}
    }

    public static boolean isBluetoothReady(Context ctx) {
        BluetoothManager bm = (BluetoothManager) ctx.getApplicationContext().getSystemService(Context.BLUETOOTH_SERVICE);
        BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        if (adapter == null) return false;
        try {
            return adapter.isEnabled();
        } catch (RuntimeException e) {
            return false;
        }
    }

    public static boolean hasBluetooth(Context ctx) {
        BluetoothManager bm = (BluetoothManager) ctx.getApplicationContext().getSystemService(Context.BLUETOOTH_SERVICE);
        return bm != null && bm.getAdapter() != null;
    }

    public static boolean hasScanPermission(Context ctx) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                return ctx.checkSelfPermission("android.permission.BLUETOOTH_SCAN") == PackageManager.PERMISSION_GRANTED;
            }
            return ctx.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Regex from tiaxter BleScanner.FUJI_NAME: catches model names like "X-T5" or "203DX-H2-203D", not just FUJIFILM*. */
    private static final java.util.regex.Pattern FUJI_NAME_RE = java.util.regex.Pattern.compile(
            "(?i)(fuji|x-?t\\d|x-?s\\d|x-?e\\d|x-?h\\d|x-?m\\d|x-?pro|x-?a\\d|x100|x-?half|xf\\d|gfx|x30)");

    public static boolean looksLikeFujiName(String name) {
        return name != null && FUJI_NAME_RE.matcher(name).find();
    }

    /**
     * Candidates the phone already knows (GATT-connected or OS-bonded, non-classic), sorted like tiaxter:
     * stored address first, then already GATT-connected, then bonded. Covers cameras held open by XApp that
     * have stopped advertising, or cameras already paired in system Bluetooth settings.
     */
    public static List<BluetoothDevice> knownCandidates(Context ctx, String storedAddress) {
        List<BluetoothDevice> out = new ArrayList<>();
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getApplicationContext().getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter == null) return out;
            List<BluetoothDevice> connected = new ArrayList<>();
            try {
                List<BluetoothDevice> c = bm.getConnectedDevices(android.bluetooth.BluetoothProfile.GATT);
                if (c != null) connected.addAll(c);
            } catch (RuntimeException ignored) {
            }
            List<BluetoothDevice> bonded = new ArrayList<>();
            try {
                Set<BluetoothDevice> b = adapter.getBondedDevices();
                if (b != null) bonded.addAll(b);
            } catch (RuntimeException ignored) {
            }
            Set<String> seen = new java.util.HashSet<>();
            Set<String> connAddrs = new java.util.HashSet<>();
            List<BluetoothDevice> merged = new ArrayList<>();
            for (BluetoothDevice d : connected) {
                if (d == null || !seen.add(d.getAddress())) continue;
                connAddrs.add(d.getAddress().toUpperCase(Locale.ROOT));
                merged.add(d);
            }
            for (BluetoothDevice d : bonded) {
                if (d == null || !seen.add(d.getAddress())) continue;
                merged.add(d);
            }
            for (BluetoothDevice d : merged) {
                String n = deviceName(d);
                boolean addrMatch = storedAddress != null && !storedAddress.isEmpty()
                        && storedAddress.equalsIgnoreCase(d.getAddress());
                if (!addrMatch && !looksLikeFujiName(n)) continue;
                if (d.getType() == BluetoothDevice.DEVICE_TYPE_CLASSIC) continue;
                out.add(d);
            }
            Collections.sort(out, (a, b) -> {
                int ra = rankKnown(a, storedAddress, connAddrs);
                int rb = rankKnown(b, storedAddress, connAddrs);
                return Integer.compare(ra, rb);
            });
            DiagLog.add("SCAN", "knownCandidates connected=" + connected.size() + " bonded=" + bonded.size()
                    + " fujiPicked=" + out.size());
        } catch (RuntimeException e) {
            DiagLog.add("SCAN", "knownCandidates error: " + e);
        }
        return out;
    }

    private static int rankKnown(BluetoothDevice d, String storedAddress, Set<String> connAddrs) {
        if (storedAddress != null && storedAddress.equalsIgnoreCase(d.getAddress())) return 0;
        if (connAddrs.contains(d.getAddress().toUpperCase(Locale.ROOT))) return 1;
        return 2;
    }

    /** Fuji cameras already bonded at OS level (for example paired earlier by XApp). */
    public static List<BluetoothDevice> bondedFujiDevices(Context ctx) {
        List<BluetoothDevice> out = new ArrayList<>();
        try {
            BluetoothManager bm = (BluetoothManager) ctx.getApplicationContext().getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
            if (adapter == null) return out;
            Set<BluetoothDevice> bonded = adapter.getBondedDevices();
            if (bonded == null) return out;
            for (BluetoothDevice d : bonded) {
                String n = "";
                try {
                    n = d.getName();
                } catch (SecurityException ignored) {
                }
                if (n != null && n.toUpperCase(Locale.ROOT).startsWith("FUJIFILM")) out.add(d);
            }
        } catch (RuntimeException ignored) {
        }
        return out;
    }

    public static String deviceName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return n == null ? "" : n;
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** Connects GATT and discovers services. Blocking; call from a worker thread. */
    public static AndroidBleGatt connect(Context ctx, BluetoothDevice device, long timeoutMs) throws IOException {
        return AndroidBleGatt.open(ctx.getApplicationContext(), device, timeoutMs);
    }

    /**
     * Scans for Fuji cameras (advertising Fuji services or naming themselves FUJIFILM) for {@code durationMs}.
     * Must be called on the main thread; callbacks arrive on the main thread.
     */
    public static void scanForFuji(final Context ctx, final long durationMs, final ScanCallback cb) {
        scanForFuji(ctx, durationMs, null, cb);
    }

    /** Same as scanForFuji, but stops scanning immediately once any collected device satisfies earlyStop. */
    public static void scanForFuji(final Context ctx, final long durationMs,
                                   final java.util.function.Predicate<Found> earlyStop, final ScanCallback cb) {
        final Handler main = new Handler(Looper.getMainLooper());
        final Context app = ctx.getApplicationContext();
        if (!isBluetoothReady(app)) {
            cb.onError("请先打开手机蓝牙，再点连接。");
            return;
        }
        if (!hasScanPermission(app)) {
            cb.onError("缺少蓝牙扫描权限，请在系统设置中允许本应用使用“附近的设备”。");
            return;
        }
        final BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
        final BluetoothAdapter adapter = bm == null ? null : bm.getAdapter();
        final BluetoothLeScanner scanner;
        try {
            scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        } catch (SecurityException e) {
            cb.onError("缺少蓝牙扫描权限，请在系统设置中允许本应用使用“附近的设备”。");
            return;
        }
        if (scanner == null) {
            cb.onError("无法使用手机蓝牙扫描，请确认蓝牙已打开。");
            return;
        }
        final Map<String, Found> found = new LinkedHashMap<>();
        final AtomicBoolean done = new AtomicBoolean(false);
        final int[] scanErrors = {0};
        final Runnable[] restartScan = new Runnable[1];
        final Runnable[] stop = new Runnable[1];

        final android.bluetooth.le.ScanCallback[] scHolder = new android.bluetooth.le.ScanCallback[1];
        final android.bluetooth.le.ScanCallback scanCallback = scHolder[0] = new android.bluetooth.le.ScanCallback() {
            private void deliver(ScanResult result) {
                handleResult(result, found, cb);
                if (earlyStop != null && !done.get() && stop[0] != null) {
                    try {
                        for (Found f : found.values()) {
                            if (earlyStop.test(f)) {
                                Log.i(TAG, "early-stop scan on match " + f.address);
                                stop[0].run();
                                break;
                            }
                        }
                    } catch (RuntimeException ignored) {
                    }
                }
            }

            @Override
            public void onScanResult(int callbackType, ScanResult result) {
                main.post(() -> deliver(result));
            }

            @Override
            public void onBatchScanResults(List<ScanResult> results) {
                if (results == null) return;
                main.post(() -> {
                    for (ScanResult r : results) deliver(r);
                });
            }

            @Override
            public void onScanFailed(int errorCode) {
                main.post(() -> {
                    if (done.get()) return;
                    Log.w(TAG, "scan failed code=" + errorCode);
                    DiagLog.add("SCAN", "onScanFailed errorCode=" + errorCode);
                    // Android SCAN_FAILED_SCANNING_TOO_FREQUENTLY (6): stop, wait 8 s, restart like the reference client.
                    if (errorCode == 6 && scanErrors[0] < 3) {
                        scanErrors[0]++;
                        try { scanner.stopScan(scHolder[0]); } catch (RuntimeException ignored) {}
                        main.postDelayed(() -> {
                            if (!done.get()) restartScan[0].run();
                        }, 8000);
                        return;
                    }
                    if (done.compareAndSet(false, true)) {
                        cb.onError("蓝牙搜索失败（错误码 " + errorCode + "）。请关闭再打开手机蓝牙，并退出其它富士 App 后重试。");
                    }
                });
            }
        };

        stop[0] = () -> {
            if (done.compareAndSet(false, true)) {
                try {
                    scanner.stopScan(scHolder[0]);
                } catch (RuntimeException ignored) {
                }
                List<Found> out = new ArrayList<>(found.values());
                DiagLog.add("SCAN", "scan window end (earlyOrTimer), foundCandidates=" + out.size());
                Collections.sort(out, (a, b) -> {
                    boolean pa = a.advert != null && a.advert.pairingMode;
                    boolean pb = b.advert != null && b.advert.pairingMode;
                    if (pa != pb) return pa ? -1 : 1;
                    return Integer.compare(b.rssi, a.rssi);
                });
                cb.onFinished(out);
            }
        };

        final ScanSettings settings;
        try {
            settings = new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                    .build();
        } catch (RuntimeException e) {
            cb.onError("无法创建蓝牙扫描参数");
            return;
        }

        restartScan[0] = () -> {
            // ALWAYS scan unfiltered at the chip level: on HarmonyOS hardware-offload ScanFilters drop
            // hidden/scan-response or 117C4142 adverts before onScanResult ever fires. Filter in Java instead.
            try {
                scanner.startScan(new ArrayList<ScanFilter>(), settings, scanCallback);
                DiagLog.add("SCAN", "startScan unfiltered LOW_LATENCY ok");
            } catch (SecurityException e) {
                if (done.compareAndSet(false, true)) cb.onError("缺少蓝牙扫描权限，请在系统设置中允许本应用使用“附近的设备”。");
            } catch (RuntimeException e) {
                if (done.compareAndSet(false, true)) cb.onError("无法开始蓝牙搜索：" + e.getMessage());
            }
        };

        try {
            restartScan[0].run();
        } catch (RuntimeException e) {
            cb.onError("无法开始蓝牙搜索：" + e.getMessage());
            return;
        }
        final long delay = Math.max(500, durationMs);
        main.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (done.get()) return;
                if (earlyStop != null) {
                    // Post again so queued scan-result callbacks drain before timeout stop.
                    main.post(stop[0]);
                } else {
                    stop[0].run();
                }
            }
        }, delay);
    }

    private static void handleResult(ScanResult result, Map<String, Found> found, ScanCallback cb) {
        try {
            if (result == null || result.getDevice() == null) return;
            BluetoothDevice device = result.getDevice();
            String address = device.getAddress();
            if (address == null) return;
            ScanRecord rec = result.getScanRecord();
            String name = rec != null ? rec.getDeviceName() : null;
            if (name == null || name.isEmpty()) {
                try {
                    name = device.getName();
                } catch (SecurityException ignored) {
                }
            }
            byte[] md = null;
            List<String> uuids = new ArrayList<>();
            if (rec != null) {
                md = rec.getManufacturerSpecificData(FujiBleProtocol.MANUFACTURER_ID);
                List<ParcelUuid> su = rec.getServiceUuids();
                if (su != null) {
                    for (ParcelUuid p : su) uuids.add(p.toString());
                }
            }
            FujiBleProtocol.Advert advert = null;
            try {
                advert = FujiBleProtocol.Advert.parse(name, address, md, uuids);
            } catch (RuntimeException ignored) {
            }
            boolean fujiName = name != null && name.toUpperCase(Locale.ROOT).startsWith("FUJIFILM");
            boolean fujiSvc = false;
            for (String u : uuids) {
                String lu = u.toLowerCase(Locale.ROOT);
                if (lu.startsWith("af854c2e") || lu.startsWith("117c4142") || lu.startsWith("a9d2b304")
                        || lu.startsWith("462426e1") || lu.startsWith("6514eb81") || lu.startsWith("91f1de68")
                        || lu.startsWith("123d8f06") || lu.startsWith("cc74bd26") || lu.startsWith("eb894e6e")
                        || lu.startsWith("731893f9") || lu.startsWith("804daa8e")) {
                    fujiSvc = true;
                    break;
                }
            }
            boolean matched = advert != null || fujiName || fujiSvc;
            String verdict = advert != null
                    ? (advert.red ? "RED" : "legacy") + (advert.pairingMode ? "/PAIR" : "/normal")
                    : (matched ? "fuji-hint(unparsed)" : "ignore");
            if (matched || md != null || looksLikeFujiName(name)) {
                DiagLog.rawDevice(address, name, result.getRssi(), md, uuids, verdict);
            }
            // Log every distinct nearby device once per scan window so nothing is invisible in debugging.
            Log.d(TAG, "raw " + address + " name=[" + name + "] rssi=" + result.getRssi() + " md="
                    + FujiBleProtocol.hex(md) + " uuids=" + uuids + " matched=" + matched);
            if (advert == null && !fujiName && !fujiSvc) return;
            Log.d(TAG, "found " + address + " name=[" + name + "] rssi=" + result.getRssi() + " md="
                    + FujiBleProtocol.hex(md) + " uuids=" + uuids + " advert=" + (advert != null ? ("red=" + advert.red + ",pairing=" + advert.pairingMode + ",short=" + advert.shortSerial) : "null"));
            Found old = found.get(address);
            if (old != null && old.advert != null && advert == null) return;
            FujiBleProtocol.Advert bestAdv = advert != null ? advert : (old == null ? null : old.advert);
            if (old != null && old.advert != null && old.advert.pairingMode && (bestAdv == null || !bestAdv.pairingMode)) {
                bestAdv = old.advert;
            }
            Found f = new Found(device, name, address, bestAdv, result.getRssi());
            found.put(address, f);
            cb.onUpdate(found.size());
        } catch (RuntimeException e) {
            Log.w(TAG, "scan result parse: " + e);
        }
    }
}
