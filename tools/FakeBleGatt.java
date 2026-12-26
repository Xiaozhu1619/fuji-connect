package com.fujisuper.transfer.core;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/** In-process simulated Fuji BLE peripheral matching the verified reference client's expectations. */
class FakeBleGatt implements BleGatt {
    final boolean red;
    final String pairingKeyHex;
    byte[] expectedKey;
    boolean bonded;
    boolean connected = true;
    boolean rejectWrongKeyWith133 = false;
    int apReadyAfterRequests = 3; // after this many FUNCTION_LAUNCH writes, AP becomes ready
    /** Number of launches that should report starting (kind=2, 0x8002) before ready. */
    int startingNotifiesBeforeReady = 0;

    final Set<String> services = new LinkedHashSet<>();
    final Map<String, byte[]> values = new HashMap<>();
    final Set<String> subscribed = new LinkedHashSet<>();
    final Map<String, LinkedBlockingQueue<byte[]>> queues = new HashMap<>();
    final List<String> log = new ArrayList<>();

    byte[] writtenKey;
    long writtenId = -1;
    String writtenName = "";
    byte[] writtenRawName;
    byte[] writtenAppInfo;
    int launchRequests;
    int utcWrites;
    boolean imageTransferExSet;
    boolean stopNotified;
    int apState = 0x8000;
    boolean apStateUsesPlainLowByte; // simulate camera returning 00 00 / 01 00 instead of 00 80 / 01 80
    String ssid = "FUJIFILM-X-H2-203D";
    String pass = ""; // default to OPEN hotspot like the real X-H2
    int launchingRemaining = 0;
    int startingReadsLeft = 1;
    int bondRequests;
    int failWriteStatus;
    String failWriteChar;
    int failWriteRemaining;
    boolean passReadFail133;

    void setErrorDetails(int err) {
        add(FujiBleProtocol.SVC_CAMERA_STATE, FujiBleProtocol.CH_STATE_ERROR_DETAILS);
        values.put(key(FujiBleProtocol.SVC_CAMERA_STATE, FujiBleProtocol.CH_STATE_ERROR_DETAILS), le16(err));
    }

    FakeBleGatt(boolean red) {
        this.red = red;
        this.pairingKeyHex = red ? "" : "11223344";
        addCommon();
        if (red) {
            add(FujiBleProtocol.SVC_CONNECTED_DEVICE_INFORMATION_RED, FujiBleProtocol.CH_IDENTIFICATION_NUMBER);
            add(FujiBleProtocol.SVC_CAMERA_INFORMATION_RED, FujiBleProtocol.CH_MAC_ADDRESS);
            values.put(key(FujiBleProtocol.SVC_CAMERA_INFORMATION_RED, FujiBleProtocol.CH_MAC_ADDRESS), (mac() + "\0").getBytes());
            // RED camera also exposes legacy key char sometimes; protocol must NOT write it on RED.
            add(FujiBleProtocol.SVC_CONNECTED_DEVICE_INFORMATION, FujiBleProtocol.CH_PAIRING_KEY);
            values.put(key(FujiBleProtocol.SVC_CAMERA_INFORMATION_RED, FujiBleProtocol.CH_IDENTIFICATION_NUMBER), new byte[0]);
        } else {
            add(FujiBleProtocol.SVC_CONNECTED_DEVICE_INFORMATION, FujiBleProtocol.CH_PAIRING_KEY);
            values.put(key(FujiBleProtocol.SVC_CONNECTED_DEVICE_INFORMATION, FujiBleProtocol.CH_PAIRING_KEY), unhexLocal(pairingKeyHex));
        }
    }

    private String mac() { return "AA-BB-CC-DD-EE-FF"; }

    private static String key(String svc, String ch) {
        return norm(svc) + "/" + norm(ch);
    }

    private void addCommon() {
        add(FujiBleProtocol.SVC_DEVICE_INFORMATION, FujiBleProtocol.CH_SERIAL_NUMBER);
        values.put(key(FujiBleProtocol.SVC_DEVICE_INFORMATION, FujiBleProtocol.CH_SERIAL_NUMBER), "123456789012345678".getBytes());

        add(FujiBleProtocol.SVC_DEVICE_INFORMATION, FujiBleProtocol.CH_FIRMWARE_REVISION);
        values.put(key(FujiBleProtocol.SVC_DEVICE_INFORMATION, FujiBleProtocol.CH_FIRMWARE_REVISION), "05.20\0".getBytes());

        add(FujiBleProtocol.SVC_CONNECTED_DEVICE_INFORMATION, FujiBleProtocol.CH_DEVICE_NAME);
        add(FujiBleProtocol.SVC_CONNECTED_DEVICE_INFORMATION, FujiBleProtocol.CH_APP_INFO);

        add(FujiBleProtocol.SVC_CAMERA_CONTROL, FujiBleProtocol.CH_FUNCTION_LAUNCH_REQUEST);
        add(FujiBleProtocol.SVC_CAMERA_STATE, FujiBleProtocol.CH_AP_STATE);
        add(FujiBleProtocol.SVC_CAMERA_STATE, FujiBleProtocol.CH_AP_STATE_EX);
        add(FujiBleProtocol.SVC_CAMERA_STATE, FujiBleProtocol.CH_TRANSFER_STATE);
        add(FujiBleProtocol.SVC_CAMERA_STATE, FujiBleProtocol.CH_DATE_SYNC_STATE);
        add(FujiBleProtocol.SVC_CAMERA_STATE, FujiBleProtocol.CH_LOCATION_SYNC_STATE);

        add(FujiBleProtocol.SVC_CAMERA_SETTING, FujiBleProtocol.CH_SSID);
        add(FujiBleProtocol.SVC_CAMERA_SETTING, FujiBleProtocol.CH_PASSPHRASE);
        add(FujiBleProtocol.SVC_CAMERA_SETTING, FujiBleProtocol.CH_IMAGE_TRANSFER_SETTING_EX);

        values.put(key(FujiBleProtocol.SVC_CAMERA_SETTING, FujiBleProtocol.CH_SSID), (ssid + "\0").getBytes());
        values.put(key(FujiBleProtocol.SVC_CAMERA_SETTING, FujiBleProtocol.CH_PASSPHRASE), (pass + "\0").getBytes());
        values.put(key(FujiBleProtocol.SVC_CAMERA_SETTING, FujiBleProtocol.CH_IMAGE_TRANSFER_SETTING_EX), new byte[]{0});
        putAp(le16(apState), true);
    }

    private static String norm(String s) {
        return s.toUpperCase(java.util.Locale.ROOT);
    }

    void add(String svc, String ch) {
        services.add(key(svc, ch));
        values.putIfAbsent(key(svc, ch), new byte[]{0});
    }

    private static byte[] le16(int v) {
        return new byte[]{(byte) v, (byte) (v >> 8)};
    }

    private static byte[] unhexLocal(String s) {
        int n = s.length() / 2;
        byte[] b = new byte[n];
        for (int i = 0; i < n; i++) b[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return b;
    }

    private String findKey(String ch) {
        String c = norm(ch);
        for (String k : services) {
            if (k.endsWith("/" + c)) return k;
        }
        return null;
    }

    @Override
    public boolean hasServiceCharacteristic(String serviceUuid, String characteristicUuid) {
        if (serviceUuid == null || serviceUuid.isEmpty()) return hasCharacteristic(characteristicUuid);
        return services.contains(key(serviceUuid, characteristicUuid));
    }

    @Override
    public boolean hasCharacteristic(String characteristicUuid) {
        return findKey(characteristicUuid) != null;
    }

    @Override
    public byte[] read(String serviceUuid, String characteristicUuid) throws IOException {
        String ch = norm(characteristicUuid);
        log.add("R " + ch.substring(0, 8));
        if (ch.equals(FujiBleProtocol.CH_IDENTIFICATION_NUMBER)) {
            if (red && !bonded) throw new FujiBleProtocol.BleException(5, "GATT 5 insufficient auth");
            return new byte[]{0x78, 0x56, 0x34, 0x12}; // 0x12345678
        }
        if (ch.equals(FujiBleProtocol.CH_AP_STATE)) {
            if (apState == 0x8002 && startingNotifiesBeforeReady == 0) {
                if (startingReadsLeft-- <= 0) {
                    apState = 0x8001;
                    putAp(apByteValue(), false);
                    notifySubscribers(FujiBleProtocol.CH_AP_STATE, apByteValue());
                }
            }
            return apByteValue();
        }
        String k = findKey(ch);
        if (k == null) throw new IOException("unknown char");
        if (ch.equals(FujiBleProtocol.CH_PASSPHRASE) && passReadFail133) {
            throw new FujiBleProtocol.BleException(133, "读取蓝牙数据失败（GATT 133）", ch);
        }
        return values.get(k).clone();
    }

    private byte[] apByteValue() {
        if (apStateUsesPlainLowByte) {
            // e.g. 0x0001 => [0x01,0x00], 0x8000 masked state 0 -> [0,0]
            return new byte[]{(byte) (apState & 0xFF), (byte) ((apState >> 8) & 0x7F)};
        }
        return le16(apState);
    }

    @Override
    public void write(String serviceUuid, String characteristicUuid, byte[] value) throws IOException {
        String ch = norm(characteristicUuid);
        log.add("W " + ch.substring(0, 8));
        if (failWriteChar != null && ch.equals(norm(failWriteChar)) && failWriteRemaining != 0) {
            if (failWriteRemaining > 0) failWriteRemaining--;
            throw new FujiBleProtocol.BleException(failWriteStatus, "写入蓝牙数据失败（GATT " + failWriteStatus + "）", ch);
        }
        if (ch.equals(FujiBleProtocol.CH_FUNCTION_LAUNCH_REQUEST)) {
            if (value.length != 2 || (value[0] & 0xFF) != 3 || value[1] != 0) {
                throw new IOException("expected [3,0], got " + FujiBleProtocol.hex(value));
            }
            launchRequests++;
            if (launchRequests < apReadyAfterRequests) {
                // still not started -> kind 0 (0080 or 0000) -> client resends
                apState = 0x8000;
                if (apStateUsesPlainLowByte) apState = 0x0000;
                putAp(apByteValue(), false);
                notifySubscribers(FujiBleProtocol.CH_AP_STATE, apByteValue());
            } else if (startingNotifiesBeforeReady > 0) {
                startingNotifiesBeforeReady--;
                // starting: u16 & 0x7FFF == 2 (0x8002)
                startingReadsLeft = 1;
                apState = 0x8002;
                putAp(le16(0x8002), false);
                notifySubscribers(FujiBleProtocol.CH_AP_STATE, le16(0x8002));
            } else {
                // ready: u16 & 0x7FFF == 1
                apState = 0x8001;
                putAp(apByteValue(), false);
                notifySubscribers(FujiBleProtocol.CH_AP_STATE, apByteValue());
            }
            return;
        }
        switch (ch) {
            case FujiBleProtocol.CH_PAIRING_KEY:
                if (rejectWrongKeyWith133) {
                    throw new FujiBleProtocol.BleException(133, "写入蓝牙数据失败（GATT 133）");
                }
                writtenKey = value.clone();
                break;
            case FujiBleProtocol.CH_IDENTIFICATION_NUMBER:
                writtenId = Ptp.u32(value, 0);
                break;
            case FujiBleProtocol.CH_DEVICE_NAME:
                writtenRawName = value.clone();
                writtenName = FujiBleProtocol.string(value);
                break;
            case FujiBleProtocol.CH_APP_INFO:
                writtenAppInfo = value.clone();
                break;
            case FujiBleProtocol.CH_UTC_AND_TIMEZONE:
                utcWrites++;
                break;
            case FujiBleProtocol.CH_IMAGE_TRANSFER_SETTING_EX:
                imageTransferExSet = value.length > 0 && value[0] == 1;
                break;
            default:
                String k = findKey(ch);
                if (k != null) values.put(k, value.clone());
        }
    }

    private void putAp(byte[] v, boolean alsoQueue) {
        String k = findKey(FujiBleProtocol.CH_AP_STATE);
        if (k != null) values.put(k, v.clone());
        if (alsoQueue) {
            LinkedBlockingQueue<byte[]> q = queues.get(norm(FujiBleProtocol.CH_AP_STATE));
            if (q != null && subscribed.contains(norm(FujiBleProtocol.CH_AP_STATE))) q.offer(v.clone());
        }
    }

    @Override
    public void enableNotifications(String serviceUuid, String characteristicUuid) throws IOException {
        String ch = norm(characteristicUuid);
        subscribed.add(ch);
        queues.computeIfAbsent(ch, k -> new LinkedBlockingQueue<>());
    }

    @Override
    public byte[] awaitNotification(String characteristicUuid, long timeoutMs) throws IOException {
        LinkedBlockingQueue<byte[]> q = queues.get(norm(characteristicUuid));
        if (q == null) return null;
        try {
            if (timeoutMs <= 0) return q.poll();
            // Simulated queue already received the state on write; short poll avoids 3s idle per loop in tests.
            return q.poll(Math.min(timeoutMs, 20), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    @Override
    public void clearNotifications(String characteristicUuid) {
        LinkedBlockingQueue<byte[]> q = queues.get(norm(characteristicUuid));
        if (q != null) q.clear();
    }

    private void notifySubscribers(String characteristicUuid, byte[] value) {
        String ch = norm(characteristicUuid);
        if (!subscribed.contains(ch)) return;
        LinkedBlockingQueue<byte[]> q = queues.computeIfAbsent(ch, k -> new LinkedBlockingQueue<>());
        q.offer(value.clone());
    }

    @Override
    public boolean isBonded() {
        return bonded;
    }

    @Override
    public int bondState() {
        return bonded ? 12 : 10;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    @Override
    public void requestBond() throws IOException {
        bondRequests++;
        bonded = true; // simulate user accepting the system pairing dialog
    }

    @Override
    public void sleep(long ms) throws IOException {
        try {
            // Cap long sleeps so unit tests run fast; settle loops use wall-clock so keep a few ms per tick.
            Thread.sleep(Math.min(ms, ms >= 1000 ? 30 : 5));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }

    /** Override sleep for settle loops: keep real-time small for wall-clock settle loops. */
}
