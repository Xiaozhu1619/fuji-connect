package com.fujisuper.transfer.app;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.fujisuper.transfer.core.FujiBleProtocol;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * XApp-style one-tap BLE orchestrator:
 *  - Pairing is needed only ONCE (or if the user pairs the same camera with another app, rotating its key).
 *  - On subsequent launches it keeps searching for up to 60 s: early-stopping scan the instant the saved
 *    camera advertises, and trying direct GATT by saved MAC if scan sees nothing for a while.
 *  - Transient BLE errors (GATT 133 while camera radio is still switching modes, discovery stalls, etc.)
 *    are retried with clean GATT disconnect+close and a 2 s settle between rounds until the 60 s budget runs out.
 *  - Only persistent key rejections tell the user to run a fresh pairing.
 */
public final class BleConnectController {
    private static final String TAG = "FujiBle";
    private static final int MODE_PAIR = 0;
    private static final int MODE_RECONNECT = 1;
    private static final int MODE_ADOPT = 2;

    private static final long OVERALL_BUDGET_MS = 60_000L;
    private static final long SCAN_WINDOW_MS = 8_000L;
    private static final long ROUND_SETTLE_MS = 2_000L;
    private static final int MAX_CONSECUTIVE_KEY_REJECTS = 4;

    private static final int ROUND_SUCCESS = 1;
    private static final int ROUND_CANCELLED = 2;
    private static final int ROUND_FAILED = 3;
    private static final int ROUND_NEED_PAIR_MODE = 4;

    public interface ChoiceCallback {
        void onChoice(BleCentral.Found found);
    }

    public interface Listener {
        void onBleStatus(String message);

        void onBlePaired(FujiBleProtocol.Pairing pairing);

        void onBleChoose(String title, List<BleCentral.Found> options, ChoiceCallback callback);

        void onBleWifiReady(FujiBleProtocol.WifiCredentials credentials);

        void onBleFailed(String message);
    }

    private final Context app;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Object lock = new Object();

    private volatile int gen;
    private volatile boolean busy;
    private AndroidBleGatt activeGatt;
    private AndroidBleGatt inProgressGatt;
    private boolean activeRed;
    private volatile IOException lastRoundError;

    public BleConnectController(Context ctx, Listener listener) {
        this.app = ctx.getApplicationContext();
        this.listener = listener;
    }

    public boolean isBusy() {
        return busy;
    }

    private boolean isCancelled(int g) {
        return gen != g;
    }

    public void start(final FujiBleProtocol.Pairing saved, boolean forcePair) {
        final int myGen;
        synchronized (lock) {
            gen++;
            myGen = gen;
            busy = true;
            closeActiveGattLocked();
        }
        if (!BleCentral.hasBluetooth(app)) {
            fail(myGen, "这台手机不支持蓝牙，请改用「手动连接 Wi-Fi」。");
            return;
        }
        if (!BleCentral.hasScanPermission(app)) {
            fail(myGen, "缺少蓝牙权限。请在系统设置中允许本应用使用“附近的设备”，或改用「手动连接 Wi-Fi」。");
            return;
        }
        if (!BleCentral.isBluetoothReady(app)) {
            fail(myGen, "请先打开手机蓝牙，再点连接。");
            return;
        }
        final FujiBleProtocol.Pairing existing = forcePair ? null : saved;
        Log.i(TAG, "ble start (persistent 60s) myGen=" + myGen + " forcePair=" + forcePair
                + " existing=" + (existing == null ? "null" : (existing.red + ":" + existing.address)));
        status(myGen, existing != null ? "正在查找已配对的相机蓝牙…（无需进配对界面）" : "正在查找相机蓝牙…（首次配对请让相机停在配对界面）");
        io.execute(() -> runFlow(myGen, existing, forcePair));
    }

    // ------------------------------------------------------------------ persistent scan + GATT loop

    private void runFlow(final int myGen, FujiBleProtocol.Pairing existing, boolean forcePair) {
        final long startMs = System.currentTimeMillis();
        final long budgetMs = (forcePair || existing == null) ? 90_000L : OVERALL_BUDGET_MS;
        final long deadline = startMs + budgetMs;
        int attemptIndex = 0;
        int consecutiveKeyRejects = 0;
        String lastError = null;
        final java.util.Map<String, Long> adoptCooldown = new java.util.HashMap<>();

        while (System.currentTimeMillis() < deadline && !isCancelled(myGen)) {
            final long elapsed = System.currentTimeMillis() - startMs;
            final FujiBleProtocol.Pairing matchExisting = existing;

            Predicate<BleCentral.Found> early = new Predicate<BleCentral.Found>() {
                @Override
                public boolean test(BleCentral.Found f) {
                    if (f == null) return false;
                    if (f.advert != null && f.advert.pairingMode) return true; // explicit pairing screen
                    if (matchExisting != null && !forcePair) {
                        return f.address.equalsIgnoreCase(matchExisting.address) || matchExisting.matches(f.advert);
                    }
                    return false;
                }
            };

            long window = Math.min(SCAN_WINDOW_MS, Math.max(2000, deadline - System.currentTimeMillis()));
            List<BleCentral.Found> found = scanBlocking(window, early, myGen);
            if (isCancelled(myGen)) return;

            // 1) Camera on pairing screen: explicit fresh pair (highest priority).
            List<BleCentral.Found> pairable = new ArrayList<>();
            for (BleCentral.Found f : found) {
                if (f.advert != null && f.advert.pairingMode) pairable.add(f);
            }
            if (!pairable.isEmpty()) {
                BleCentral.Found chosen = pairable.get(0);
                if (pairable.size() > 1 && existing == null) {
                    Integer pick = chooseBlocking(myGen, "选择要配对的相机", pairable);
                    if (pick == null || isCancelled(myGen)) return;
                    chosen = pairable.get(pick);
                }
                int r = attemptOneRound(myGen, chosen, MODE_PAIR, null, attemptIndex + 1);
                if (r == ROUND_SUCCESS) return;
                if (r == ROUND_CANCELLED) return;
                lastError = lastRoundError == null ? null : lastRoundError.getMessage();
                attemptIndex++;
                if (lastRoundError instanceof FujiBleProtocol.WifiLaunchRefusedException
                        || lastRoundError instanceof FujiBleProtocol.WifiLaunchTimeoutException) {
                    fail(myGen, friendly(lastRoundError, false));
                    return;
                }
                // First pairing never aborts early on transient GATT 133: show exact failure and keep retrying.
                status(myGen, "配对尝试未成功（第 " + attemptIndex + " 轮）：" + shortFailReason(lastRoundError)
                        + "\n正在自动重试…（可点下方「诊断日志」查看实时详情）");
                sleepQuiet(ROUND_SETTLE_MS);
                continue;
            }

            // 2) Saved pairing exists (normal one-tap reconnect).
            if (existing != null && !forcePair) {
                BleCentral.Found target = null;
                for (BleCentral.Found f : found) {
                    if (f.address.equalsIgnoreCase(existing.address) || existing.matches(f.advert)) {
                        target = f;
                        break;
                    }
                }
                boolean directFallback = false;
                if (target == null && elapsed >= 8000 && attemptIndex % 2 == 1 && existing.address.length() >= 11) {
                    BluetoothDevice dev = remoteDevice(existing.address);
                    if (dev != null) {
                        target = new BleCentral.Found(dev, existing.name, existing.address, null, -100);
                        directFallback = true;
                    }
                }

                if (target != null) {
                    status(myGen, directFallback ? "正在直接连接相机蓝牙…" : "找到相机，正在连接蓝牙…");
                    int r = attemptOneRound(myGen, target, MODE_RECONNECT, existing, attemptIndex + 1);
                    if (r == ROUND_SUCCESS) return;
                    if (r == ROUND_CANCELLED) return;
                    if (lastRoundError instanceof FujiBleProtocol.WifiLaunchRefusedException
                            || lastRoundError instanceof FujiBleProtocol.WifiLaunchTimeoutException) {
                        // Wi-Fi launch already refused/timed out on an authenticated BLE link: never drop back into
                        // blind BLE rescan / direct-MAC GATT connect, which only masks the real camera-side reason.
                        fail(myGen, friendly(lastRoundError, false));
                        return;
                    }
                    lastError = lastRoundError == null ? null : lastRoundError.getMessage();
                    boolean keyRej = isKeyRejected(lastRoundError);
                    consecutiveKeyRejects = keyRej ? consecutiveKeyRejects + 1 : 0;
                    attemptIndex++;
                    if (consecutiveKeyRejects >= MAX_CONSECUTIVE_KEY_REJECTS) {
                        fail(myGen, friendly(lastRoundError, true));
                        return;
                    }
                    if (!keyRej) {
                        status(myGen, "重连暂未成功：" + shortFailReason(lastRoundError) + "（自动继续重试）");
                    }
                    sleepQuiet(ROUND_SETTLE_MS);
                    continue;
                }

                long left = Math.max(0, deadline - System.currentTimeMillis());
                status(myGen, "正在等相机蓝牙信号…（已等待 " + (elapsed / 1000) + " 秒，剩约 " + ((left + 999) / 1000)
                        + " 秒。相机放在拍摄界面、蓝牙开启即可，无需进配对页）");
                sleepQuiet(1200);
                continue;
            }

            // 3) First-time pairing / adopt path (no saved key). Non-pairing devices get a cooldown so we don't
            // hammer them with GATT/adopt loops: pure scan keeps watching and early-stops the instant pairingMode appears.
            long nowMs = System.currentTimeMillis();
            List<BleCentral.Found> adoptable = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            String coolingName = null;
            for (BluetoothDevice d : BleCentral.knownCandidates(app, null)) {
                String addr = d.getAddress();
                if (addr == null) continue;
                Long until = adoptCooldown.get(addr);
                if (until != null && until > nowMs) {
                    coolingName = BleCentral.deviceName(d);
                    continue;
                }
                if (seen.add(addr)) adoptable.add(new BleCentral.Found(d, BleCentral.deviceName(d), addr, null, 0));
            }
            List<BleCentral.Found> legacyFound = new ArrayList<>();
            for (BleCentral.Found f : found) {
                if (f.advert == null) continue;
                if (!f.advert.red || isBondedDevice(f.device)) {
                    Long until = adoptCooldown.get(f.address);
                    if (until != null && until > nowMs) {
                        coolingName = f.displayName();
                        continue;
                    }
                    if (seen.add(f.address)) legacyFound.add(f);
                }
            }

            List<BleCentral.Found> allChoices = new ArrayList<>(adoptable);
            for (BleCentral.Found lf : legacyFound) {
                if (!containsAddr(allChoices, lf.address)) allChoices.add(lf);
            }

            BleCentral.Found chosen = null;
            if (allChoices.size() == 1) {
                chosen = allChoices.get(0);
            } else if (allChoices.size() > 1) {
                Integer pick = chooseBlocking(myGen, "选择附近的相机", allChoices);
                if (pick == null || isCancelled(myGen)) return;
                chosen = allChoices.get(pick);
            }

            if (chosen == null) {
                long left = Math.max(0, deadline - System.currentTimeMillis());
                if (coolingName != null && !coolingName.isEmpty()) {
                    status(myGen, "已找到「" + coolingName + "」，但它当前不在配对状态（普通广播不带密钥）。\n"
                            + "请在相机菜单进入：网络/USB 设置 → 蓝牙/智能手机设置 → 「配对注册」（不是「选择配对目的地」，后者选「无连接」不会配对）。\n"
                            + "进入后 App 会自动识别并继续配对，不用再点屏幕。（剩余约 " + ((left + 999) / 1000) + " 秒）");
                } else {
                    status(myGen, "正在查找相机蓝牙…（首次配对请让相机停在「配对注册」界面；已等待 " + (elapsed / 1000) + " 秒，剩 "
                            + ((left + 999) / 1000) + " 秒）");
                }
                sleepQuiet(1200);
                continue;
            }

            int r = attemptOneRound(myGen, chosen, MODE_ADOPT, null, attemptIndex + 1);
            if (r == ROUND_SUCCESS) return;
            if (r == ROUND_CANCELLED) return;
            lastError = lastRoundError == null ? null : lastRoundError.getMessage();
            attemptIndex++;
            if (r == ROUND_NEED_PAIR_MODE) {
                adoptCooldown.put(chosen.address, System.currentTimeMillis() + 12_000L);
                status(myGen, "找到「" + chosen.displayName() + "」但不在配对注册状态。\n"
                        + "请进相机「配对注册」界面，进入后 App 会自动继续（也可立即点「诊断日志」查看广播内容）。");
                // Loop straight back to pure scanning so a pairing-mode advert early-stops within ~1 s.
                continue;
            }
            if (lastRoundError instanceof FujiBleProtocol.WifiLaunchRefusedException) {
                fail(myGen, friendly(lastRoundError, false));
                return;
            }
            status(myGen, "沿用已有配对未成功：" + shortFailReason(lastRoundError) + "（自动重试，或请相机进「配对注册」）");
            sleepQuiet(ROUND_SETTLE_MS);
        }

        if (isCancelled(myGen)) return;
        if (existing != null && !forcePair) {
            fail(myGen, "60 秒内没有连上「" + existing.displayName() + "」。\n"
                    + "不用重新配对——请确认：\n"
                    + "1  相机处于普通拍摄界面（退出回放/菜单，并结束上一段无线连接页），且已退出其它富士 App；\n"
                    + "2  相机菜单「蓝牙/智能手机设置 → Bluetooth 连接」处于「开」（开着以后手机才能随时发现它）。\n"
                    + "满足后点「一键连接相机」即可。只有最近用其它 App 重新配对过相机时，才需要点「重新配对」。");
        } else {
            fail(myGen, lastError != null ? friendly(lastRoundError, false)
                    : "长时间没有发现相机的配对广播。首次配对请让相机停在「网络 / USB 设置 → 蓝牙/智能手机设置 → 配对注册」界面（不是「选择配对目的地」）再点「重新配对」，并确认相机飞行模式为关、Bluetooth 开/关为开。");
        }
    }

    /** Runs one complete GATT connect -> pair/reconnect -> launchWifi attempt on the worker thread. */
    private int attemptOneRound(int myGen, BleCentral.Found found, int mode, FujiBleProtocol.Pairing existing, int roundNum) {
        AndroidBleGatt gatt = null;
        try {
            if (isCancelled(myGen)) return ROUND_CANCELLED;
            status(myGen, mode == MODE_PAIR ? "找到配对中的相机，正在连接蓝牙…" : "找到相机，正在连接蓝牙…");
            Log.i(TAG, "attempt #" + roundNum + " mode=" + mode + " addr=" + found.address
                    + " advert=" + (found.advert != null ? (found.advert.pairingMode ? "PAIR" : "normal") : "direct-mac"));
            DiagLog.add("FLOW", "attempt #" + roundNum + " mode=" + mode + " addr=" + found.address);
            gatt = openGattWithRetry(found.device, 3, 15000, myGen);
            synchronized (lock) {
                if (gen != myGen) {
                    gatt.close();
                    return ROUND_CANCELLED;
                }
                inProgressGatt = gatt;
            }

            final FujiBleProtocol.Log log = new FujiBleProtocol.Log() {
                @Override
                public void onMessage(String message) {
                    status(myGen, message);
                }

                @Override
                public void onTrace(String trace) {
                    Log.i(TAG, trace);
                    DiagLog.add("BLE", trace);
                }
            };
            status(myGen, "正在和相机确认身份…");
            String phoneName = android.os.Build.MODEL;
            FujiBleProtocol.Pairing p;
            if (mode == MODE_PAIR) {
                if (found.advert == null) throw new IOException("没有读到相机的配对广播，请让相机停在配对界面");
                p = FujiBleProtocol.pair(gatt, found.advert, phoneName, log);
            } else if (mode == MODE_ADOPT) {
                if (found.advert != null && found.advert.pairingMode && !found.advert.red
                        && found.advert.pairingKey != null) {
                    p = FujiBleProtocol.pair(gatt, found.advert, phoneName, log);
                } else {
                    p = FujiBleProtocol.adopt(gatt, found.address, found.name, phoneName, log);
                }
            } else {
                if (existing == null) throw new IOException("缺少配对记录");
                p = FujiBleProtocol.reconnect(gatt, existing, phoneName, log);
            }
            if (isCancelled(myGen)) {
                gatt.close();
                return ROUND_CANCELLED;
            }
            final FujiBleProtocol.Pairing pairedNow = p;
            main.post(() -> {
                if (!isCancelled(myGen)) listener.onBlePaired(pairedNow);
            });

            status(myGen, "正在让相机打开 Wi-Fi…");
            Log.i(TAG, "BLE authenticated, red=" + p.red + ", launching camera Wi-Fi");
            FujiBleProtocol.WifiCredentials cred = FujiBleProtocol.launchWifi(gatt, p.red, 30000, log);
            if (isCancelled(myGen)) {
                gatt.close();
                return ROUND_CANCELLED;
            }
            synchronized (lock) {
                if (gen != myGen) {
                    gatt.close();
                    return ROUND_CANCELLED;
                }
                inProgressGatt = null;
                closeActiveGattLocked();
                activeGatt = gatt;
                activeRed = p.red;
                busy = false;
            }
            main.post(() -> {
                if (!isCancelled(myGen)) listener.onBleWifiReady(cred);
            });
            return ROUND_SUCCESS;
        } catch (FujiBleProtocol.PairingModeRequiredException e) {
            Log.i(TAG, "pairing mode required for " + found.address + ": " + e.getMessage());
            DiagLog.add("FLOW", "need pairing registration on " + found.address + ": " + e.getMessage());
            lastRoundError = e;
            return isCancelled(myGen) ? ROUND_CANCELLED : ROUND_NEED_PAIR_MODE;
        } catch (Exception e) {
            Log.w(TAG, "GATT attempt #" + roundNum + " failed: " + e);
            DiagLog.add("FLOW", "round #" + roundNum + " failed: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            lastRoundError = e instanceof IOException ? (IOException) e : new IOException(String.valueOf(e.getMessage()), e);
            return isCancelled(myGen) ? ROUND_CANCELLED : ROUND_FAILED;
        } finally {
            if (gatt != null) {
                synchronized (lock) {
                    if (inProgressGatt == gatt) inProgressGatt = null;
                }
                try {
                    gatt.close();
                } catch (RuntimeException ignored) {
                }
            }
        }
    }

    /** tiaxter TransferService.openBle: retry a fresh GATT connect up to 3 times (800 ms apart) before giving up. */
    private AndroidBleGatt openGattWithRetry(BluetoothDevice device, int attempts, long timeoutMs, int myGen) throws IOException {
        IOException last = null;
        for (int i = 1; i <= attempts; i++) {
            if (isCancelled(myGen)) throw new IOException("已取消");
            try {
                if (i > 1) status(myGen, "正在重试连接相机蓝牙（第 " + i + "/" + attempts + " 次）…");
                return BleCentral.connect(app, device, timeoutMs);
            } catch (Exception e) {
                last = e instanceof IOException ? (IOException) e : new IOException(String.valueOf(e.getMessage()), e);
                Log.w(TAG, "BLE GATT open attempt " + i + "/" + attempts + " failed: " + last.getMessage());
                DiagLog.add("GATT", "open attempt " + i + "/" + attempts + " failed: " + last.getMessage());
                if (isCancelled(myGen)) throw last;
                if (i < attempts) sleepQuiet(800);
            }
        }
        throw last != null ? last : new IOException("蓝牙连接失败");
    }

    private static boolean isBondedDevice(BluetoothDevice d) {
        try {
            return d != null && d.getBondState() == BluetoothDevice.BOND_BONDED;
        } catch (RuntimeException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ blocking helpers (worker thread only)

    private List<BleCentral.Found> scanBlocking(long windowMs, Predicate<BleCentral.Found> early, final int myGen) {
        final CountDownLatch latch = new CountDownLatch(1);
        final AtomicReference<List<BleCentral.Found>> out = new AtomicReference<>(new ArrayList<BleCentral.Found>());
        final AtomicReference<String> err = new AtomicReference<>();
        main.post(() -> {
            if (isCancelled(myGen)) {
                latch.countDown();
                return;
            }
            BleCentral.scanForFuji(app, windowMs, new Predicate<BleCentral.Found>() {
                @Override
                public boolean test(BleCentral.Found f) {
                    return isCancelled(myGen) || (early != null && early.test(f));
                }
            }, new BleCentral.ScanCallback() {
                @Override
                public void onFinished(List<BleCentral.Found> found) {
                    out.set(found);
                    latch.countDown();
                }

                @Override
                public void onError(String message) {
                    err.set(message);
                    latch.countDown();
                }

                @Override
                public void onUpdate(int foundCount) {
                    // outer loop drives status text; avoid flicker on every advert packet
                }
            });
        });
        try {
            latch.await(windowMs + 8000, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        String e = err.get();
        if (e != null) Log.w(TAG, "scan window error (will retry): " + e);
        return out.get();
    }

    /** Shows the chooser dialog on the UI thread and blocks worker thread until user picks. */
    private Integer chooseBlocking(final int myGen, final String title, final List<BleCentral.Found> options) {
        final CountDownLatch latch = new CountDownLatch(1);
        final int[] chosen = {-1};
        main.post(() -> {
            if (isCancelled(myGen)) {
                latch.countDown();
                return;
            }
            listener.onBleChoose(title, options, new ChoiceCallback() {
                @Override
                public void onChoice(BleCentral.Found found) {
                    for (int i = 0; i < options.size(); i++) {
                        if (options.get(i).address.equalsIgnoreCase(found.address)) {
                            chosen[0] = i;
                            break;
                        }
                    }
                    latch.countDown();
                }
            });
        });
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        return chosen[0] >= 0 ? chosen[0] : null;
    }

    private BluetoothDevice remoteDevice(String address) {
        try {
            BluetoothManager bm = (BluetoothManager) app.getSystemService(Context.BLUETOOTH_SERVICE);
            BluetoothAdapter ad = bm == null ? null : bm.getAdapter();
            if (ad != null) return ad.getRemoteDevice(address);
        } catch (RuntimeException e) {
            Log.w(TAG, "getRemoteDevice failed: " + e);
        }
        return null;
    }

    private static boolean containsAddr(List<BleCentral.Found> list, String addr) {
        for (BleCentral.Found f : list) {
            if (f.address.equalsIgnoreCase(addr)) return true;
        }
        return false;
    }

    public void cancel() {
        synchronized (lock) {
            gen++;
            busy = false;
            closeActiveGattLocked();
            closeInProgressLocked();
        }
        listener.onBleFailed("已取消。");
    }

    /** Stops an in-progress BLE search/connect worker if no persistent GATT link has been established yet. */
    public void cancelPendingIfNoGatt() {
        boolean doStop = false;
        synchronized (lock) {
            if (activeGatt == null) {
                doStop = true;
                gen++;
                busy = false;
            }
        }
        if (doStop) {
            synchronized (lock) {
                closeInProgressLocked();
            }
        }
    }

    public void close() {
        synchronized (lock) {
            gen++;
            busy = false;
            closeActiveGattLocked();
            closeInProgressLocked();
        }
    }

    private void closeActiveGattLocked() {
        AndroidBleGatt g = activeGatt;
        activeGatt = null;
        activeRed = false;
        if (g != null) {
            try {
                g.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void closeInProgressLocked() {
        AndroidBleGatt g = inProgressGatt;
        if (g != null) {
            try {
                g.close();
            } catch (RuntimeException ignored) {
            }
        }
    }

    /**
     * A key is only "rejected" when an authentication status (5/8/15/137) happens on the ABA356EB pairing-key
     * characteristic itself. GATT 133 is a link-level error and NEVER means key rotation; writes to other
     * characteristics (85B9163E, 600655E6...) failing must never be mislabelled as a rotated key.
     */
    private static boolean isKeyRejected(IOException e) {
        if (e == null) return false;
        Throwable t = e;
        for (int depth = 0; t != null && depth < 6; depth++, t = t.getCause()) {
            if (t instanceof FujiBleProtocol.BleException) {
                FujiBleProtocol.BleException be = (FujiBleProtocol.BleException) t;
                if (FujiBleProtocol.statusNeedsBonding(be.status)) {
                    if (be.charUuid != null) {
                        if (FujiBleProtocol.CH_PAIRING_KEY.equalsIgnoreCase(be.charUuid)) return true;
                    } else {
                        String m = be.getMessage() == null ? "" : be.getMessage().toLowerCase(java.util.Locale.ROOT);
                        if (m.contains("aba356eb")) return true;
                    }
                }
            }
        }
        String m = e.getMessage();
        return m != null && (m.contains("缺少这台相机的配对密钥") || m.contains("没有收到相机的配对密钥"));
    }

    private String friendly(Exception e, boolean reconnectContext) {
        String m = e == null || e.getMessage() == null || e.getMessage().isEmpty() ? "蓝牙连接失败，请重试。" : e.getMessage();
        String out;
        if (e instanceof FujiBleProtocol.WifiLaunchRefusedException) {
            out = m + "\n配对密钥仍然有效，无需重新配对。在相机上处理好上述状态并让相机停在拍摄界面后，再点一次「连接相机」即可。";
        } else if (e instanceof FujiBleProtocol.WifiLaunchTimeoutException) {
            out = m + "\n配对密钥仍然有效，无需重新配对。让相机停留在拍摄界面后，再点一次「连接相机」。";
        } else if (reconnectContext && isKeyRejected(e instanceof IOException ? (IOException) e : null)) {
            out = "相机多次拒绝了已保存的配对密钥，说明密钥很可能被其它 App 重新配对轮换过。\n请把相机停在「配对注册」界面，点本页的「重新配对」做一次配对；配好这一次以后就不用了。";
        } else if (m.contains("缺少这台相机的配对密钥") || m.contains("没有收到相机的配对密钥")) {
            out = "缺少这台相机的配对密钥。请让相机停在「配对注册」界面后点「重新配对」完成一次配对。";
        } else if (m.contains("GATT 133")) {
            out = "蓝牙连接被拒绝或链路忙（GATT 133）。最后失败步骤：" + m
                    + "\n请彻底退出官方 XApp、富士快传，确认相机没连着别的手机，并与相机靠近一些后再试。";
        } else if (m.contains("GATT 5") || m.contains("GATT 137") || m.contains("GATT 8") || m.contains("GATT 15")) {
            out = "相机没有认可这台手机的系统蓝牙配对：" + m
                    + "\n可在手机系统「蓝牙」设置里忽略这台相机后，让相机停在「配对注册」界面再点「重新配对」。";
        } else {
            out = m;
        }
        if (!out.contains("诊断日志")) out += "\n（可点首页下方「诊断日志」复制或分享完整记录发回排查）";
        return out;
    }

    private static String shortFailReason(IOException e) {
        if (e == null || e.getMessage() == null || e.getMessage().isEmpty()) return "蓝牙连接未就绪";
        String m = e.getMessage().replace('\n', ' ').trim();
        return m.length() > 70 ? m.substring(0, 70) + "…" : m;
    }

    private String lastLoggedStatus;

    private void status(final int myGen, final String message) {
        if (isCancelled(myGen)) return;
        if (!message.equals(lastLoggedStatus)) {
            lastLoggedStatus = message;
            DiagLog.add("STATUS", message);
        }
        main.post(() -> {
            if (!isCancelled(myGen)) listener.onBleStatus(message);
        });
    }

    private void fail(int myGen, String message) {
        DiagLog.add("FAIL", message);
        synchronized (lock) {
            if (gen != myGen) return;
            busy = false;
            closeActiveGattLocked();
            closeInProgressLocked();
        }
        main.post(() -> {
            if (gen == myGen) listener.onBleFailed(message);
        });
    }

    private static void sleepQuiet(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
