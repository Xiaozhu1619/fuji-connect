package com.fujisuper.transfer.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Fujifilm Bluetooth LE pairing / reconnection / Wi-Fi launch protocol.
 *
 * Aligned byte-for-byte with the sequence verified live against an X-H2 (firmware 05.20):
 *  - legacy bodies (service AF854C2E…, or manufacturer 0x04D8 type 2): 4-byte key written to ABA356EB;
 *  - RED bodies (manufacturer 0x04D8 type 1 + serial): OS bond, read F557D96B, byte[3] = 0x20, write back;
 *  - after that both write device name ("Fuji Transfer\0" UTF-8), 98934B2C = 1 and subscribe the 4 status UUIDs;
 *  - Wi-Fi launch writes 600655E6 = [3, 0] (browse photos) and interprets A68E3F66 as u16 & 0x7FFF:
 *      1 = AP ready -> read SSID/pass (re-reading short/empty passwords); 2 = starting -> do not resend;
 *      anything else -> resend [3, 0] after 200 ms.
 */
public final class FujiBleProtocol {
    private FujiBleProtocol() {}

    public static final int MANUFACTURER_ID = 0x04D8; // 1240

    // Advertised / GATT services (kept for callers that reference them)
    public static final String SVC_FILE_TRANSFER = "AF854C2E-B214-458E-97E2-912C4ECF2CB8";
    public static final String SVC_FILE_TRANSFER_XHALF = "462426E1-D712-4A28-BE62-61A786DAA866";
    public static final String SVC_FILE_TRANSFER_XHALF_RED = "CC74BD26-4ABB-4911-AE72-9CD93109A772";
    public static final String SVC_CAMERA_INFORMATION_RED = "A9D2B304-E8D6-4902-8336-352B772D7597";
    public static final String SVC_CONNECTED_DEVICE_INFORMATION_RED = "123D8F06-62A1-4935-9322-833C531EE225";
    public static final String SVC_CAMERA_INFORMATION_PCSH = "EB894E6E-A8F8-4B3B-9A30-9B2BBA546675";
    public static final String SVC_STARTUP_INFORMATION = "731893F9-744E-4899-B7E3-174106FF2B82";
    public static final String SVC_STARTUP_INFORMATION_RED = "804DAA8E-FFEB-4AB3-8E75-6EDD7303208D";

    public static final String SVC_DEVICE_INFORMATION = "0000180A-0000-1000-8000-00805F9B34FB";
    public static final String SVC_CAMERA_SETTING = "4E941240-D01D-46B9-A5EA-67636806830B";
    public static final String SVC_CAMERA_STATE = "4C0020FE-F3B6-40DE-ACC9-77D129067B14";
    public static final String SVC_CAMERA_CONTROL = "6514EB81-4E8F-458D-AA2A-E691336CDFAC";
    public static final String SVC_CONNECTED_DEVICE_INFORMATION = "91F1DE68-DFF6-466E-8B65-FF13B0F16FB8";
    public static final String SVC_CAMERA_INFORMATION = "117C4142-EDD4-4C77-8696-DD18EEBB770A";
    public static final String SVC_CURRENT_TIME = "E872B11F-D526-4AE1-9BB4-89A99D48FA59";

    // Characteristics
    public static final String CH_SERIAL_NUMBER = "00002A25-0000-1000-8000-00805F9B34FB";
    public static final String CH_FIRMWARE_REVISION = "00002A26-0000-1000-8000-00805F9B34FB";
    public static final String CH_PAIRING_KEY = "ABA356EB-9633-4E60-B73F-F52516DBD671";
    public static final String CH_DEVICE_NAME = "85B9163E-62D1-49FF-A6F5-054B4630D4A1";
    public static final String CH_IDENTIFICATION_NUMBER = "F557D96B-8284-4667-8793-B971C1DECA2A";
    public static final String CH_APP_INFO = "8B5ECF55-FC6B-40D0-B4C1-76F64E5453C7";
    public static final String CH_FUNCTION_LAUNCH_REQUEST = "600655E6-3637-42F1-8FB2-44EFC5C63B13";
    public static final String CH_AP_STATE = "A68E3F66-0FCC-4395-8D4C-AA980B5877FA";
    public static final String CH_STATE_ERROR_DETAILS = "1587B102-0B6D-4B63-9226-66FCC6D17387";
    public static final String CH_SSID = "BF6DC9CF-3606-4EC9-A4C8-D77576E93EA4";
    public static final String CH_PASSPHRASE = "E809256A-915C-4967-92E8-53B7D4CAD213";
    public static final String CH_MAC_ADDRESS = "49A12959-DFAA-4EB2-89CE-62548AD948F3";
    public static final String CH_DISCONNECTED_REASON = "7EDE1988-B27E-43FC-80F4-6FEC994F0552";
    public static final String CH_IMAGE_RECEIVE_STATE = "A80BE3F8-8BCB-4ADD-A725-170B7A53ADC9";
    public static final String CH_TRANSFER_STATE = "BD17BA04-B76B-4892-A545-B73BA1F74DAE";
    public static final String CH_DATE_SYNC_STATE = "F9150137-5D40-4801-A8DC-F7FC5B01DA50";
    public static final String CH_LOCATION_SYNC_STATE = "AD06C7B7-F41A-46F4-A29A-712055319122";
    public static final String CH_CAMERA_VITAL_STATE = "E6692C5C-B7CD-44F4-95FC-EDA07CE32560";
    public static final String CH_REMOTE_BOOT_SETTING = "7170FD5A-56D9-4C19-B043-7A7047D8E1A0";
    public static final String CH_LOGGING_SETTING = "75823784-FBB7-4B71-ABAE-CD9A34072E3C";
    public static final String CH_IMAGE_TRANSFER_SETTING_EX = "98934B2C-756C-4632-AA2F-DCBA1BFEC824";
    public static final String CH_LOCATION_SYNC_SETTING = "AAB609C4-94DD-4D89-BC60-665D5090B828";
    public static final String CH_IMAGE_RESIZE_SETTING = "82A9F452-C5CE-4EF5-8203-3FC9A47F8171";
    public static final String CH_LOCATION_SYNC_CYCLE = "C95D91AE-B247-4D6D-8661-7DD5D6A0F85B";
    public static final String CH_UTC_AND_TIMEZONE = "C52EDBCE-1FE2-4ECC-9483-907E6592BE9E";
    /** Extra AP state notification subscribed by the reference client (2E27ED9F…). */
    public static final String CH_AP_STATE_EX = "2E27ED9F-5506-41CD-BA48-DAC06669AD95";

    public static final int LAUNCH_BROWSE_PHOTOS = 3;
    public static final int AP_NOT_LAUNCHED = 0x8000;
    public static final int AP_LAUNCHED = 0x8001;
    public static final int AP_LAUNCHING = 0x8002;
    public static final int AP_LAUNCHED_RESERVED = 0x8003;
    public static final long XAPP_IDENTIFIER = 0x20000000L;

    /** Device name written in the BLE handshake; NUL-terminated UTF-8, matching the camera's expectations. */
    public static final byte[] BLE_DEVICE_NAME_BYTES = "Fuji Transfer\0".getBytes(StandardCharsets.UTF_8);

    public interface Log {
        void onMessage(String message);

        default void onTrace(String trace) {}
    }

    /** GATT operation failed with a status code (e.g. 133, 5 = insufficient authentication, -1 = local fail). */
    public static final class BleException extends IOException {
        private static final long serialVersionUID = 1L;
        public final int status;
        /** Characteristic UUID this operation targeted, when known (prevents mislabelling non-key writes as key rejects). */
        public final String charUuid;

        public BleException(int status, String message) {
            this(status, message, null);
        }

        public BleException(int status, String message, String charUuid) {
            super(message);
            this.status = status;
            this.charUuid = charUuid == null ? null : charUuid.toUpperCase(Locale.ROOT);
        }
    }

    /** Camera was found in a non-pairing advertisement without a usable key: stop GATT loops and wait for pairing mode. */
    public static final class PairingModeRequiredException extends IOException {
        private static final long serialVersionUID = 1L;

        public PairingModeRequiredException(String message) {
            super(message);
        }
    }

    public static boolean statusNeedsBonding(int status) {
        return status == 5 || status == 8 || status == 15 || status == 137;
    }

    private static boolean retryableStatus(int status) {
        return status == -1 || statusNeedsBonding(status);
    }

    // ------------------------------------------------------------------ advertisement

    public static final class Advert {
        public final String name;
        public final String address;
        public final boolean red;
        public final boolean pairingMode;
        /** Legacy pairing mode only: 4-byte pairing key to write back. */
        public final byte[] pairingKey;
        public final String shortSerial;

        public Advert(String name, String address, boolean red, boolean pairingMode, byte[] pairingKey, String shortSerial) {
            this.name = name == null ? "" : name;
            this.address = address == null ? "" : address;
            this.red = red;
            this.pairingMode = pairingMode;
            this.pairingKey = pairingKey;
            this.shortSerial = shortSerial == null ? "" : shortSerial;
        }

        /**
         * Parses company 0x04D8 manufacturer data (WITHOUT the 2-byte company id) plus service UUIDs.
         * Legacy pairing advertises manufacturer type 2 (`02 + 4-byte key`); RED advertises type 1 + 5-char tag.
         * Legacy normal-mode advertising (`AF854C2E` service, no type-2 manufacturer data) is also recognised.
         */
        public static Advert parse(String name, String address, byte[] manufacturerData, List<String> serviceUuids) {
            if (name == null) name = "";
            byte[] md = manufacturerData == null ? new byte[0] : manufacturerData;
            boolean legacySvc = containsUuid(serviceUuids, SVC_FILE_TRANSFER)
                    || containsUuid(serviceUuids, SVC_CAMERA_INFORMATION)
                    || containsUuid(serviceUuids, SVC_FILE_TRANSFER_XHALF);
            boolean redSvc = containsUuid(serviceUuids, SVC_CAMERA_INFORMATION_RED);
            String first4 = name.length() >= 4 ? name.substring(0, 4) : "";

            if (md.length >= 5 && md[0] == 2) {
                return new Advert(name, address, false, true, Arrays.copyOfRange(md, 1, 5), first4);
            }
            if (md.length >= 6 && md[0] == 1) {
                String serial = new String(md, 1, 5, StandardCharsets.US_ASCII);
                return new Advert(name, address, true, redSvc, null, serial);
            }
            if (legacySvc) {
                // Normal-mode legacy advertising (e.g. X-H2 bonded/already-paired): no temporary key in adv.
                return new Advert(name, address, false, false, null, first4);
            }
            if (redSvc) {
                return new Advert(name, address, true, true, null, "");
            }
            if (md.length > 0) return null; // unknown manufacturer payload
            if (name.toUpperCase(Locale.ROOT).startsWith("FUJIFILM")) {
                return new Advert(name, address, true, false, null, "");
            }
            return null;
        }
    }

    // ------------------------------------------------------------------ stored pairing

    public static final class Pairing {
        public final boolean red;
        public final String address;
        public final String name;
        public final String shortSerial;
        public final byte[] pairingKey;
        public final long identificationNumber;

        public Pairing(boolean red, String address, String name, String shortSerial, byte[] pairingKey,
                       long identificationNumber) {
            this.red = red;
            this.address = address == null ? "" : address;
            this.name = name == null ? "" : name;
            this.shortSerial = shortSerial == null ? "" : shortSerial;
            this.pairingKey = pairingKey;
            this.identificationNumber = identificationNumber;
        }

        public boolean matches(Advert a) {
            if (a == null || a.red != red) return false;
            if (!address.isEmpty() && address.equalsIgnoreCase(a.address)) return true;
            if (!red && pairingKey != null && a.pairingKey != null && Arrays.equals(pairingKey, a.pairingKey)) return true;
            return false;
        }

        public String serialize() {
            return "v1|" + (red ? 1 : 0) + "|" + address + "|" + shortSerial + "|"
                    + (pairingKey == null ? "" : hex(pairingKey)) + "|" + identificationNumber + "|" + name.replace("|", " ");
        }

        public static Pairing parse(String s) {
            if (s == null) return null;
            String[] f = s.split("\\|", 7);
            if (f.length != 7 || !"v1".equals(f[0])) return null;
            try {
                return new Pairing("1".equals(f[1]), f[2], f[6], f[3], f[4].isEmpty() ? null : unhex(f[4]),
                        Long.parseLong(f[5]));
            } catch (RuntimeException e) {
                return null;
            }
        }

        public String displayName() {
            return name == null || name.isEmpty() ? "FUJIFILM 相机" : name;
        }
    }

    public static final class WifiCredentials {
        public final String ssid;
        public final String passphrase;
        public final String bssid;

        public WifiCredentials(String ssid, String passphrase, String bssid) {
            this.ssid = ssid == null ? "" : ssid;
            this.passphrase = passphrase == null ? "" : passphrase;
            this.bssid = bssid == null ? "" : bssid;
        }
    }

    // ------------------------------------------------------------------ bonding & settle

    /** Original o.c(): OS-level bonding with proper BOND_NONE/BOND_BONDING/BOND_BONDED state tracking. */
    public static void ensureBonded(BleGatt g, Log log) throws IOException {
        if (g.bondState() == 12) return;
        message(log, "请核对手机和相机上的 6 位数字，一致就在两边都点确认");
        if (g.bondState() == 10) {
            try {
                g.requestBond();
            } catch (IOException ignored) {
            }
        }
        long start = System.currentTimeMillis();
        boolean bondingSeen = false;
        while (true) {
            int bs = g.bondState();
            if (bs == 12) return;
            if (bs == 11) bondingSeen = true;
            long secs = (System.currentTimeMillis() - start) / 1000;
            boolean keep = (bs != 10 || (!bondingSeen && g.isConnected() && secs <= 10)) && secs <= 90;
            if (!keep || !g.isConnected()) break;
            g.sleep(200);
        }
        throw new IOException("配对没有完成。请确认相机停在「配对」界面，并先在手机系统蓝牙里忽略旧的同名设备后再试。");
    }

    /** Waits without writing anything after GATT connect/bond so the camera's BLE stack settles. */
    public static void settle(BleGatt g, long ms) throws IOException {
        long end = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < end) {
            if (!g.isConnected()) throw new IOException("相机蓝牙在握手中途断开了");
            g.sleep(Math.min(100, Math.max(10, end - System.currentTimeMillis())));
        }
        if (!g.isConnected()) throw new IOException("相机蓝牙在握手中途断开了");
    }

    // ------------------------------------------------------------------ GATT read/write with original retry policy

    /** Expected GATT service per XApp's service map; AndroidBleGatt still falls back globally if absent there. */
    private static String serviceFor(String charUuid, boolean red) {
        String c = charUuid.toUpperCase(Locale.ROOT);
        if (c.equals(CH_PAIRING_KEY) || c.equals(CH_DEVICE_NAME) || c.equals(CH_APP_INFO)) {
            return red ? SVC_CONNECTED_DEVICE_INFORMATION_RED : SVC_CONNECTED_DEVICE_INFORMATION;
        }
        if (c.equals(CH_IDENTIFICATION_NUMBER)) {
            return red ? SVC_CONNECTED_DEVICE_INFORMATION_RED : SVC_CONNECTED_DEVICE_INFORMATION;
        }
        if (c.equals(CH_MAC_ADDRESS)) {
            return red ? SVC_CAMERA_INFORMATION_RED : SVC_CAMERA_INFORMATION;
        }
        if (c.equals(CH_FUNCTION_LAUNCH_REQUEST)) return SVC_CAMERA_CONTROL;
        if (c.equals(CH_SSID) || c.equals(CH_PASSPHRASE) || c.equals(CH_IMAGE_TRANSFER_SETTING_EX)) return SVC_CAMERA_SETTING;
        return SVC_CAMERA_STATE;
    }

    public static byte[] readRetry(BleGatt g, String charUuid, long budgetMs) throws IOException {
        return readRetry(g, charUuid, budgetMs, false);
    }

    private static byte[] readRetry(BleGatt g, String charUuid, long budgetMs, boolean red) throws IOException {
        if (!g.hasCharacteristic(charUuid)) {
            throw new IOException("这台相机缺少需要的蓝牙功能（" + charUuid.substring(0, 8) + "）");
        }
        long start = System.currentTimeMillis();
        long deadline = start + budgetMs;
        IOException last = null;
        String svc = serviceFor(charUuid, red);
        while (true) {
            try {
                byte[] v = g.read(svc, charUuid);
                if (v == null) throw new IOException("相机蓝牙读取为空");
                return v;
            } catch (BleException be) {
                last = be;
                if (!g.isConnected()) throw new IOException("相机蓝牙断开了", be);
                if (statusNeedsBonding(be.status)) {
                    try {
                        g.requestBond();
                    } catch (IOException ignored) {
                    }
                }
                if (!retryableStatus(be.status) || System.currentTimeMillis() > deadline) throw be;
            } catch (IOException e) {
                last = e;
                if (!g.isConnected()) throw e;
                if (System.currentTimeMillis() > deadline) throw e;
            }
            g.sleep(400);
        }
    }

    public static void writeRetry(BleGatt g, String charUuid, byte[] value, long budgetMs) throws IOException {
        writeRetry(g, charUuid, value, budgetMs, null);
    }

    public static void writeRetry(BleGatt g, String charUuid, byte[] value, long budgetMs, Log log) throws IOException {
        writeRetry(g, charUuid, value, budgetMs, log, false);
    }

    private static void writeRetry(BleGatt g, String charUuid, byte[] value, long budgetMs, Log log, boolean red) throws IOException {
        if (!g.hasCharacteristic(charUuid)) {
            throw new IOException("这台相机缺少需要的蓝牙功能（" + charUuid.substring(0, 8) + "）");
        }
        long start = System.currentTimeMillis();
        long deadline = start + budgetMs;
        long hardCap = start + Math.max(budgetMs, 90_000L); // human confirmation on two devices needs up to 90 s
        boolean bondPrompted = false;
        String svc = serviceFor(charUuid, red);
        while (true) {
            try {
                g.write(svc, charUuid, value);
                return;
            } catch (BleException be) {
                int st = be.status;
                if (!g.isConnected()) {
                    throw new IOException("蓝牙在配对过程中断开（GATT " + st + "，绑定状态 " + g.bondState() + "），正在自动重连…", be);
                }
                boolean needsBond = statusNeedsBonding(st); // only real encryption/auth codes trigger OS createBond
                if (needsBond) {
                    trace(log, "write " + charUuid.substring(0, 8) + " status=" + st + " bondState=" + g.bondState() + " -> requestBond");
                    try {
                        g.requestBond();
                    } catch (IOException ignored) {
                    }
                    // While OS pairing is in progress (or just finished and link encryption is settling), allow more time.
                    int bs = g.bondState();
                    long now = System.currentTimeMillis();
                    if (bs == 11 || bs == 12) {
                        deadline = Math.min(hardCap, Math.max(deadline, now + 25_000));
                    }
                    if (!bondPrompted) {
                        bondPrompted = true;
                        message(log, "请在手机弹窗点「配对」，并在相机上核对数字后按确认（最长等待 90 秒）");
                    }
                }
                boolean retryable = retryableStatus(st);
                if (!retryable || System.currentTimeMillis() > deadline) throw be;
            } catch (IOException e) {
                if (!g.isConnected()) throw e;
                if (System.currentTimeMillis() > deadline) throw e;
            }
            g.sleep(400);
        }
    }

    private static long applyHandshake(BleGatt g, byte[] legacyKey, Log log) throws IOException {
        long writtenId = 0;
        boolean red = (legacyKey == null);
        if (legacyKey != null) {
            if (g.hasCharacteristic(CH_SERIAL_NUMBER)) {
                try {
                    readRetry(g, CH_SERIAL_NUMBER, 15000, false);
                } catch (IOException e) {
                    if (!g.isConnected()) throw e;
                    trace(log, "skip 00002a25: " + e.getMessage());
                }
            }
            writeRetry(g, CH_PAIRING_KEY, legacyKey, 30000, log, false);
        } else {
            byte[] id = readRetry(g, CH_IDENTIFICATION_NUMBER, 15000, true);
            if (id.length != 4) throw new IOException("相机返回了异常的配对状态");
            trace(log, "pair status " + hex(id));
            byte[] out = id.clone();
            out[3] = 0x20; // exact byte write from the reference client (0x20000000 little-endian)
            writeRetry(g, CH_IDENTIFICATION_NUMBER, out, 15000, log, true);
            writtenId = Ptp.u32(out, 0);
        }
        applyCommonTail(g, red, log);
        return writtenId;
    }

    /** q.b(): writes FUNCTION_LAUNCH [mode,0] with the exact AP-state resend/poll state machine. */
    private static WifiCredentials launchWifiMode(BleGatt g, long timeoutMs, int mode, boolean red, Log log) throws IOException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        boolean resend = true;
        boolean sawLaunching = false;
        int notReadyPolls = 0;
        // Drop stale state from the handshake once, then NEVER clear notifications mid-loop: clearing inside
        // the loop can discard the async "AP launching" push and force a slow 3s blocking read every iteration.
        g.clearNotifications(CH_AP_STATE);
        while (System.currentTimeMillis() <= deadline) {
            if (resend) {
                writeRetry(g, CH_FUNCTION_LAUNCH_REQUEST, new byte[]{(byte) mode, 0}, 15000, log, red);
            }
            byte[] d = g.awaitNotification(CH_AP_STATE, sawLaunching ? 1000 : 2000);
            if (d == null) d = readRetry(g, CH_AP_STATE, 5000, red);

            int kind;
            int stateVal = -1;
            boolean rawReservedOn = d.length >= 2 && Ptp.u16(d, 0) == 0x8003; // AP_LAUNCHED_RESERVED_TRANSFER: AP is ON
            if (d.length == 0) {
                kind = 0;
            } else if (d.length == 1) {
                stateVal = d[0] & 0xFF;
                kind = (d[0] == 1) ? 1 : 0;
            } else {
                stateVal = Ptp.u16(d, 0) & 0x7FFF;
                if (stateVal == 1) kind = 1;
                else if (stateVal == 2) kind = 2;
                else kind = 0;
            }
            trace(log, "ap state " + hex(d));

            if (kind == 1 || rawReservedOn || (mode == 1 && stateVal == 3)) {
                String ssid = "";
                String pass = "";
                for (int i = 0; i < 4; i++) {
                    if (i > 0) g.sleep(400);
                    ssid = g.hasCharacteristic(CH_SSID) ? stringZ(readRetry(g, CH_SSID, 15000, red)) : "";
                    // tiaxter launchWifi: passphrase read failure is non-fatal -> fall back to open network attempt
                    if (g.hasCharacteristic(CH_PASSPHRASE)) {
                        try {
                            pass = stringZ(readRetry(g, CH_PASSPHRASE, 8000, red));
                        } catch (IOException pe) {
                            if (!g.isConnected()) throw pe;
                            pass = "";
                            trace(log, "passphrase read failed (" + pe.getMessage() + "), try without pass");
                        }
                    }
                    boolean passShort = !pass.isEmpty() && pass.length() < 8;
                    boolean missingButPresent = (pass.isEmpty() && g.hasCharacteristic(CH_PASSPHRASE))
                            || (ssid.isEmpty() && g.hasCharacteristic(CH_SSID));
                    if (!passShort && (!missingButPresent || i >= 2)) break;
                    trace(log, "reread, ssid length " + ssid.length() + ", passphrase length " + pass.length());
                }
                String bssid = "";
                if (g.hasCharacteristic(CH_MAC_ADDRESS)) {
                    try {
                        String mac = stringZ(readRetry(g, CH_MAC_ADDRESS, 8000, red)).replace('-', ':').trim();
                        if (mac.matches("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")) {
                            bssid = mac.toUpperCase(Locale.ROOT);
                            trace(log, "bssid " + bssid);
                        } else {
                            trace(log, "skip invalid bssid str len=" + mac.length());
                        }
                    } catch (IOException e) {
                        if (!g.isConnected()) throw e;
                        trace(log, "skip bssid read: " + e.getMessage());
                    }
                }
                trace(log, "ssid length " + ssid.length() + ", passphrase length " + pass.length());
                return new WifiCredentials(ssid, pass, bssid);
            }

            resend = (kind == 0);
            if (kind == 2) {
                // Camera explicitly launching its AP: stay quiet, never resend or read error details over it.
                sawLaunching = true;
                notReadyPolls = 0;
            } else {
                boolean fellBack = sawLaunching && kind == 0; // was launching (2) and dropped back to 0
                sawLaunching = false;
                notReadyPolls++;
                // tiaxter/FujiBle: read STATE_ERROR_DETAILS (1587B102) only on a 2->0 fallback or after 3 quiet polls.
                // Busy codes (2, 3, 4) are normal right after BLE handshake/mode switch: keep the SAME GATT link and
                // keep waiting/re-requesting for the full window (like 1.2.1 did) instead of aborting at 5s.
                if ((fellBack || notReadyPolls >= 3) && g.hasCharacteristic(CH_STATE_ERROR_DETAILS)) {
                    byte[] eb;
                    try {
                        eb = readRetry(g, CH_STATE_ERROR_DETAILS, 5000, red);
                    } catch (IOException re) {
                        if (!g.isConnected()) throw re;
                        trace(log, "read 1587B102 failed: " + re.getMessage());
                        eb = null;
                    }
                    notReadyPolls = 0;
                    if (eb != null) {
                        int err = eb.length >= 2 ? (int) Ptp.u16(eb, 0) : 0;
                        trace(log, "camera error details 1587B102 = " + err);
                        if (err != 0 && isHardWifiRefusal(err)) {
                            throw new WifiLaunchRefusedException(err, errorTextZh(err));
                        }
                        if (isBusyWifiError(err)) {
                            trace(log, "camera busy (err=" + err + "), staying on BLE link and retrying launch");
                            g.sleep(400);
                        }
                    }
                }
            }
            g.sleep(200);
        }
        throw new WifiLaunchTimeoutException("30 秒内相机没有打开 Wi-Fi。请先退出官方 XApp / 富士快传，确认相机不在菜单界面、没插数据线，稍等几秒后再试。");
    }

    private static final int ERR_CAMERA_BUSY_SHORT = 2;

    private static boolean isBusyWifiError(int err) {
        return err == ERR_CAMERA_BUSY_SHORT || err == 3 || err == 4;
    }

    /** Camera explicitly refused Wi-Fi launch with a specific non-busy reason (1587B102). */
    public static final class WifiLaunchRefusedException extends IOException {
        public final int errorCode;

        WifiLaunchRefusedException(int code, String m) {
            super(m);
            this.errorCode = code;
        }
    }

    /** Camera did not bring up Wi-Fi within the 30s window on the SAME BLE link; pairing key is still valid. */
    public static final class WifiLaunchTimeoutException extends IOException {
        WifiLaunchTimeoutException(String m) {
            super(m);
        }
    }

    private static boolean isHardWifiRefusal(int err) {
        // 2 (busy short), 3 (processing/capturing), 4 (operation in progress) are transient busy states on X-H2 etc.
        // Genuine non-busy refusals: 1=FTP, 5=initial setup incomplete, 6=USB mode, 7/8=tethering, 9=USB RAW, 10=Webcam, 11..13.
        return err == 1 || (err >= 5 && err <= 13);
    }

    /** Human-readable Chinese explanation for 1587B102 error details (from XApp / tiaxter errorText). */
    public static String errorTextZh(int err) {
        switch (err) {
            case 1: return "相机正在使用 FTP 传输功能，请先结束 FTP 后再连接";
            case 2: return "相机暂时忙，请稍后重试";
            case 3: return "相机正忙（正在拍摄、录像或处理文件），请结束相机上的操作后重试";
            case 4: return "请先结束相机上正在进行的操作再连接";
            case 5: return "相机初始设置（日期、语言等）尚未完成，请先在相机上完成初始设置";
            case 6: return "相机当前处于 USB 连接模式，请拔掉数据线或退出 USB 模式后重试";
            case 7:
            case 8: return "相机当前处于电脑连线拍摄（Tethering）模式，请先退出该模式";
            case 9: return "相机当前处于 USB RAW 转换模式，请退出该模式后重试";
            case 10: return "相机当前处于网络摄像头（Webcam）模式，请退出该模式后重试";
            case 11: return "相机当前处于远程实时控制模式，请先退出该模式";
            case 12: return "相机有等待自动传输的图片，请先结束自动传输（或把「自动图像传输指令」设为关）后重试";
            case 13: return "相机正在使用 Frame.io 上传，请先暂停 Frame.io 传输后重试";
            default: return "相机拒绝了打开 Wi-Fi 的请求（原因码 " + err + "）";
        }
    }

    public static Pairing pair(BleGatt g, Advert adv, String phoneName, Log log) throws IOException {
        if (adv == null) throw new IOException("没有读到相机的配对广播");
        if (adv.red) {
            if (!g.isBonded()) ensureBonded(g, log);
            settle(g, 1200);
            long id = applyHandshake(g, null, log);
            return new Pairing(true, adv.address, adv.name, adv.shortSerial, null, id);
        }
        if (adv.pairingKey == null || adv.pairingKey.length != 4) {
            throw new IOException("没有收到相机的配对密钥。请让相机停留在「配对」界面后重试。");
        }
        trace(log, "legacy first-pair bondState=" + g.bondState());
        // If the OS has already started bonding on GATT connect, let that pairing complete before writing key.
        long waitBondStart = System.currentTimeMillis();
        boolean toldBonding = false;
        while (g.bondState() == 11 && g.isConnected() && System.currentTimeMillis() - waitBondStart < 45_000) {
            if (!toldBonding) {
                toldBonding = true;
                message(log, "系统正在与相机蓝牙配对，请留意手机上的配对确认弹窗并在手机上点「配对」…");
            }
            g.sleep(300);
        }
        settle(g, 1200);
        applyHandshake(g, adv.pairingKey, log);
        return new Pairing(false, adv.address, adv.name, adv.shortSerial, adv.pairingKey, 0);
    }

    public static Pairing reconnect(BleGatt g, Pairing p, String phoneName, Log log) throws IOException {
        if (p.red) {
            if (!g.isBonded()) ensureBonded(g, log);
            settle(g, 1200);
            long id = applyHandshake(g, null, log);
            return new Pairing(true, p.address, p.name, p.shortSerial, null, id);
        }
        settle(g, 1200);
        byte[] key = p.pairingKey;
        if (key == null) {
            if (g.hasCharacteristic(CH_PAIRING_KEY)) {
                try {
                    byte[] k = readRetry(g, CH_PAIRING_KEY, 5000);
                    if (k != null && k.length == 4) key = k;
                } catch (IOException ignored) {
                }
            }
            if (key == null) {
                throw new IOException("缺少这台相机的配对密钥。请点「重新配对」并在相机上进入配对界面完成一次配对。");
            }
        }
        applyHandshake(g, key, log);
        return new Pairing(false, p.address, p.name, p.shortSerial, key, 0);
    }

    public static Pairing adopt(BleGatt g, String address, String name, String phoneName, Log log) throws IOException {
        // F557D96B is listed in XApp's maps for BOTH 91F1DE68 (legacy) and 123D8F06 (RED). Only the RED service
        // instance proves this is a RED body; never call createBond on an unbonded legacy camera from adopt().
        boolean redBody = g.hasServiceCharacteristic(SVC_CONNECTED_DEVICE_INFORMATION_RED, CH_IDENTIFICATION_NUMBER);
        if (redBody) {
            if (g.bondState() == 12 || g.isBonded()) {
                settle(g, 1200);
                long id = applyHandshake(g, null, log);
                return new Pairing(true, address, name, "", null, id);
            }
            throw new PairingModeRequiredException("这台相机属于安全配对代际且尚未与手机建立系统配对");
        }
        byte[] key = null;
        // Legacy ABA356EB is write-only on unbonded cameras; attempting to read it can stall or pop pairing.
        // Only try reading it when the phone already has an OS-level bond with this camera. NEVER createBond here.
        if (g.bondState() == 12 && g.hasCharacteristic(CH_PAIRING_KEY)) {
            try {
                byte[] k = readRetry(g, CH_PAIRING_KEY, 3000, false);
                if (k != null && k.length == 4) key = k;
            } catch (IOException ignored) {
            }
        }
        if (key == null) {
            throw new PairingModeRequiredException("相机当前不在配对注册状态（普通广播不带密钥）");
        }
        settle(g, 1200);
        applyHandshake(g, key, log);
        return new Pairing(false, address, name, "", key, 0);
    }

    private static void applyCommonTail(BleGatt g, boolean red, Log log) throws IOException {
        writeRetry(g, CH_DEVICE_NAME, BLE_DEVICE_NAME_BYTES, 15000, log, red);
        if (g.hasCharacteristic(CH_IMAGE_TRANSFER_SETTING_EX)) {
            try {
                writeRetry(g, CH_IMAGE_TRANSFER_SETTING_EX, new byte[]{1}, 15000, log, red);
            } catch (IOException e) {
                if (!g.isConnected()) throw e;
                trace(log, "skip 98934b2c: " + e.getMessage());
            }
        }
        if (g.hasCharacteristic(CH_FIRMWARE_REVISION)) {
            try {
                trace(log, "camera firmware " + string(readRetry(g, CH_FIRMWARE_REVISION, 15000, red)));
            } catch (IOException e) {
                if (!g.isConnected()) throw e;
            }
        }
        String[] subs = {CH_AP_STATE, CH_AP_STATE_EX, CH_DATE_SYNC_STATE, CH_LOCATION_SYNC_STATE};
        for (String u : subs) {
            if (!g.hasCharacteristic(u)) continue;
            try {
                g.enableNotifications(SVC_CAMERA_STATE, u);
            } catch (IOException e) {
                trace(log, "subscribe failed " + u.substring(0, 8));
            }
        }
    }

    public static WifiCredentials launchWifi(BleGatt g, boolean red, long timeoutMs, Log log) throws IOException {
        long budget = timeoutMs > 0 ? timeoutMs : 30000;
        return launchWifiMode(g, budget, LAUNCH_BROWSE_PHOTOS, red, log);
    }

    /** The reference client closes GATT directly on disconnect without writing extra vendor characteristics. */
    public static void notifyUserStop(BleGatt g, boolean red, Log log) {
        // intentionally no vendor writes on disconnect
    }

    // ------------------------------------------------------------------ helpers

    private static boolean containsUuid(List<String> uuids, String target) {
        if (uuids == null) return false;
        for (String u : uuids) {
            if (u != null && u.equalsIgnoreCase(target)) return true;
        }
        return false;
    }

    private static void message(Log log, String m) {
        if (log != null) log.onMessage(m);
    }

    private static void trace(Log log, String m) {
        if (log != null) log.onTrace(m);
    }

    /** Reference q.c(): bytes up to first NUL, decoded as UTF-8 and trimmed. */
    public static String string(byte[] b) {
        if (b == null) return "";
        return stringZ(b);
    }

    private static String stringZ(byte[] b) {
        if (b == null) return "";
        int i = 0;
        while (i < b.length && b[i] != 0) i++;
        return new String(b, 0, i, StandardCharsets.UTF_8).trim();
    }

    public static String hex(byte[] b) {
        if (b == null) return "";
        StringBuilder sb = new StringBuilder();
        for (byte value : b) sb.append(String.format(Locale.ROOT, "%02x", value & 0xFF));
        return sb.toString();
    }

    public static byte[] unhex(String s) {
        if (s == null) return new byte[0];
        int n = s.length() / 2;
        byte[] out = new byte[n];
        for (int i = 0; i < n; i++) out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        return out;
    }

    /** Kept for callers/tests that format the UTC + timezone characteristic payload. */
    public static byte[] utcAndTimeZone(long epochMs, TimeZone tz) {
        TimeZone zone = tz == null ? TimeZone.getDefault() : tz;
        Calendar utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        utc.setTimeInMillis(epochMs);
        Calendar local = Calendar.getInstance(zone);
        local.setTimeInMillis(epochMs);
        int offsetMinutes = zone.getOffset(epochMs) / 60000;
        long hundredths = (long) (offsetMinutes / 60) * 100 + Math.abs(offsetMinutes % 60);
        byte[] out = new byte[12];
        Ptp.putU16(out, 0, utc.get(Calendar.YEAR));
        out[2] = (byte) (utc.get(Calendar.MONTH) + 1);
        out[3] = (byte) utc.get(Calendar.DAY_OF_MONTH);
        out[4] = (byte) utc.get(Calendar.HOUR_OF_DAY);
        out[5] = (byte) utc.get(Calendar.MINUTE);
        out[6] = (byte) utc.get(Calendar.SECOND);
        out[7] = (byte) hundredths;
        out[8] = (byte) (hundredths >> 8);
        out[9] = (byte) (hundredths >> 16);
        out[10] = (byte) (hundredths >> 24);
        out[11] = (byte) (zone.inDaylightTime(new java.util.Date(epochMs)) ? 1 : 0);
        return out;
    }
}
