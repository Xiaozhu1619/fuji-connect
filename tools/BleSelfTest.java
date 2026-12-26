package com.fujisuper.transfer.core;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.TimeZone;

/** Offline JVM tests for the Fuji BLE protocol against FakeBleGatt. */
public final class BleSelfTest {
    private static int checks = 0;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError("FAILED: " + what);
        System.out.println("  ok  " + what);
    }

    private static FujiBleProtocol.Log silent() {
        return new FujiBleProtocol.Log() {
            @Override public void onMessage(String message) {}
            @Override public void onTrace(String trace) {}
        };
    }

    public static void main(String[] args) throws Exception {
        byte[] legacyMd = {2, 0x11, 0x22, 0x33, 0x44};
        FujiBleProtocol.Advert legacyAdv = FujiBleProtocol.Advert.parse("203DX-H2-203D", "04:7B:CB:86:4D:51", legacyMd,
                Collections.singletonList(FujiBleProtocol.SVC_FILE_TRANSFER.toLowerCase()));
        check(legacyAdv != null && !legacyAdv.red && legacyAdv.pairingMode, "legacy pairing advert (md type 2) recognised");
        check(Arrays.equals(legacyAdv.pairingKey, new byte[]{0x11, 0x22, 0x33, 0x44}), "legacy pairing key = 11 22 33 44");

        FujiBleProtocol.Advert normalLegacy = FujiBleProtocol.Advert.parse("203DX-H2-203D", "04:7B:CB:86:4D:51", null,
                Collections.singletonList(FujiBleProtocol.SVC_FILE_TRANSFER));
        check(normalLegacy != null && !normalLegacy.red && !normalLegacy.pairingMode && normalLegacy.pairingKey == null,
                "X-H2 normal advert (AF854C2E without manufacturer data) recognised");

        byte[] redMd = new byte[6];
        redMd[0] = 1;
        System.arraycopy("ABCDE".getBytes(StandardCharsets.US_ASCII), 0, redMd, 1, 5);
        FujiBleProtocol.Advert redAdv = FujiBleProtocol.Advert.parse("FUJIFILM-XH2", "AA:BB:CC:00:00:02", redMd,
                Collections.singletonList(FujiBleProtocol.SVC_CAMERA_INFORMATION_RED));
        check(redAdv != null && redAdv.red && redAdv.pairingMode && "ABCDE".equals(redAdv.shortSerial), "RED pairing advert parsed");
        check(FujiBleProtocol.Advert.parse("Random", "11:22:33:44:55:66", null, null) == null, "non-Fuji advert ignored");

        FakeBleGatt legacy = new FakeBleGatt(false);
        legacy.apReadyAfterRequests = 2;
        legacy.startingNotifiesBeforeReady = 1;
        FujiBleProtocol.Pairing lp = FujiBleProtocol.pair(legacy, legacyAdv, "ELS-AN00", silent());
        check(!lp.red && Arrays.equals(lp.pairingKey, legacyAdv.pairingKey), "legacy pairing record keeps 4-byte key");

        int idxRead25 = legacy.log.indexOf("R 00002A25");
        int idxWriteKey = legacy.log.indexOf("W ABA356EB");
        int idxWriteName = legacy.log.indexOf("W 85B9163E");
        check(idxRead25 >= 0 && idxWriteKey > idxRead25 && idxWriteName > idxWriteKey,
                "legacy handshake order: read 2A25 -> write ABA356EB -> write 85B9163E");
        byte[] expectedName = "Fuji Transfer\0".getBytes(StandardCharsets.UTF_8);
        check(Arrays.equals(legacy.writtenRawName, expectedName) && legacy.writtenName.equals("Fuji Transfer"),
                "device name written as NUL-terminated 'Fuji Transfer\\0' UTF-8");
        check(legacy.writtenAppInfo == null, "8B5ECF55 app info is NEVER written (unlike third-party docs)");
        check(legacy.utcWrites == 0, "UTC characteristic is NOT written in q.a handshake");
        check(legacy.imageTransferExSet, "98934B2C image transfer setting ex = 1 written");

        for (String sub : new String[]{
                FujiBleProtocol.CH_AP_STATE, FujiBleProtocol.CH_AP_STATE_EX,
                FujiBleProtocol.CH_DATE_SYNC_STATE, FujiBleProtocol.CH_LOCATION_SYNC_STATE}) {
            check(legacy.subscribed.contains(sub), "subscribed required status UUID " + sub);
        }
        check(legacy.subscribed.size() == 4, "exactly 4 status UUIDs subscribed (no extra noisy subscriptions)");

        FujiBleProtocol.WifiCredentials lc = FujiBleProtocol.launchWifi(legacy, false, 15000, silent());
        check("FUJIFILM-X-H2-203D".equals(lc.ssid) && "".equals(lc.passphrase),
                "Wi-Fi credentials read with OPEN passphrase (length 0 accepted)");
        check(legacy.launchRequests >= 2 && legacy.launchRequests <= 5,
                "launch requests resent on state 0 and not spammed during starting state (writes=" + legacy.launchRequests + ")");

        FakeBleGatt reconnectCam = new FakeBleGatt(false);
        reconnectCam.apStateUsesPlainLowByte = true;
        reconnectCam.apReadyAfterRequests = 3;
        FujiBleProtocol.Pairing lp2 = FujiBleProtocol.Pairing.parse(lp.serialize());
        check(lp2 != null && Arrays.equals(lp2.pairingKey, lp.pairingKey), "pairing serialize/parse round-trip");
        FujiBleProtocol.Pairing lpRe = FujiBleProtocol.reconnect(reconnectCam, lp2, "ELS-AN00", silent());
        check(!lpRe.red && reconnectCam.writtenKey != null && Arrays.equals(reconnectCam.writtenKey, lp.pairingKey),
                "legacy reconnect writes saved key after settle");
        reconnectCam.log.clear();
        reconnectCam.launchRequests = 0;
        FujiBleProtocol.WifiCredentials lc2 = FujiBleProtocol.launchWifi(reconnectCam, false, 15000, silent());
        check("FUJIFILM-X-H2-203D".equals(lc2.ssid) && reconnectCam.launchRequests == 3,
                "AP state with plain 01 00 bytes recognised via &0x7FFF; resend on 00 00 (writes=" + reconnectCam.launchRequests + ")");

        int logBefore = reconnectCam.log.size();
        FujiBleProtocol.notifyUserStop(reconnectCam, false, silent());
        check(reconnectCam.log.size() == logBefore, "notifyUserStop writes no extra characteristics (clean release)");

        FakeBleGatt redCam = new FakeBleGatt(true);
        redCam.bonded = false;
        FujiBleProtocol.Pairing rp = FujiBleProtocol.pair(redCam, redAdv, "ELS-AN00", silent());
        check(rp.red && redCam.bonded, "RED pair ensures OS bonding when not yet bonded");
        check(redCam.writtenKey == null, "RED handshake NEVER writes legacy ABA356EB key");
        check(redCam.writtenId == 0x20345678L, "RED writes id with byte[3] = 0x20 -> 0x" + Long.toHexString(redCam.writtenId));
        check(!redCam.log.contains("W ABA356EB"), "RED never touches ABA356EB characteristic");
        redCam.launchRequests = 0;
        FujiBleProtocol.WifiCredentials rc = FujiBleProtocol.launchWifi(redCam, true, 15000, silent());
        check("FUJIFILM-X-H2-203D".equals(rc.ssid) && redCam.launchRequests == 3, "RED launchWifi uses same [3,0] mode 3 flow");

        FakeBleGatt failBond = new FakeBleGatt(true) {
            boolean req = false;
            int after = 0;
            @Override public void requestBond() { req = true; }
            @Override public int bondState() {
                if (!req) return 10;
                return after++ < 2 ? 11 : 10;
            }
        };
        long tb = System.currentTimeMillis();
        boolean bondFailed = false;
        try {
            FujiBleProtocol.ensureBonded(failBond, silent());
        } catch (Exception e) {
            bondFailed = true;
        }
        check(bondFailed && System.currentTimeMillis() - tb < 3000, "ensureBonded aborts promptly on BONDING -> BOND_NONE failure");

        byte[] utc = FujiBleProtocol.utcAndTimeZone(1700000000000L, TimeZone.getTimeZone("GMT+08:00"));
        check(utc.length == 12 && Ptp.u16(utc, 0) == 2023, "utcAndTimeZone helper still works");

        // ---- 1.3.0 additions: X-T5 legacy / non-pairing adopt / GATT 133 non-key write / 1587B102 details ----
        byte[] md6 = {2, 0x11, 0x22, 0x33, 0x44, 0x01}; // type 2 + key + extra trailing byte
        FujiBleProtocol.Advert adv6 = FujiBleProtocol.Advert.parse("XT5A", "AA:BB:CC:DD:EE:01", md6,
                Collections.singletonList(FujiBleProtocol.SVC_CAMERA_INFORMATION));
        check(adv6 != null && adv6.pairingMode && Arrays.equals(adv6.pairingKey, new byte[]{0x11, 0x22, 0x33, 0x44}),
                "md type2 with extra trailing byte still yields first 4-byte key");

        // Legacy GATT body that happens to expose F557D96B inside LEGACY service 91F1DE68: adopt must NOT treat as RED
        // and must NEVER call createBond when not OS-bonded.
        FakeBleGatt xt5Normal = new FakeBleGatt(false);
        xt5Normal.add(FujiBleProtocol.SVC_CONNECTED_DEVICE_INFORMATION, FujiBleProtocol.CH_IDENTIFICATION_NUMBER);
        xt5Normal.bonded = false;
        boolean needPair = false;
        try {
            FujiBleProtocol.adopt(xt5Normal, "AA:BB:CC:DD:EE:01", "X-T5", "TEST", silent());
        } catch (FujiBleProtocol.PairingModeRequiredException e) {
            needPair = true;
        }
        check(needPair && xt5Normal.bondRequests == 0,
                "adopt on unbonded legacy with F557D96B in legacy svc -> PairingModeRequiredException, ZERO createBond");

        // Legacy already OS-bonded (paired via system/XApp bond): adopt can read key and run legacy handshake, still no createBond.
        FakeBleGatt xt5Bonded = new FakeBleGatt(false);
        xt5Bonded.bonded = true;
        xt5Bonded.apReadyAfterRequests = 1;
        FujiBleProtocol.Pairing adopted = FujiBleProtocol.adopt(xt5Bonded, "AA:BB:CC:DD:EE:02", "X-T5", "TEST", silent());
        check(!adopted.red && Arrays.equals(adopted.pairingKey, new byte[]{0x11, 0x22, 0x33, 0x44}) && xt5Bonded.bondRequests == 0,
                "adopt on OS-bonded legacy reads ABA356EB and handshakes without createBond");

        // Transient GATT 133 on NON-KEY characteristic (85B9163E device name): writeRetry retries (-1/5/etc rules: 133 is non-retryable
        // inside writeRetry so outer round catches it; test status & charUuid on BleException and verify key already written).
        FakeBleGatt nameFail = new FakeBleGatt(false);
        nameFail.failWriteChar = FujiBleProtocol.CH_DEVICE_NAME;
        nameFail.failWriteStatus = 133;
        nameFail.failWriteRemaining = 1;
        boolean nameFailedWithMeta = false;
        try {
            FujiBleProtocol.pair(nameFail, legacyAdv, "TEST", silent());
        } catch (FujiBleProtocol.BleException be) {
            nameFailedWithMeta = be.status == 133 && be.charUuid != null
                    && FujiBleProtocol.CH_DEVICE_NAME.equalsIgnoreCase(be.charUuid);
        }
        check(nameFailedWithMeta && Arrays.equals(nameFail.writtenKey, new byte[]{0x11, 0x22, 0x33, 0x44})
                        && nameFail.bondRequests == 0,
                "GATT 133 on 85B9163E carries its own charUuid (not key) and never triggers requestBond");
        // Retry once more with clean link succeeds (outer BleConnectController loop behaviour).
        nameFail.failWriteRemaining = 0;
        FujiBleProtocol.Pairing retryOk = FujiBleProtocol.pair(nameFail, legacyAdv, "TEST", silent());
        check(Arrays.equals(retryOk.pairingKey, new byte[]{0x11, 0x22, 0x33, 0x44}),
                "next round legacy pair succeeds cleanly after transient non-key 133");

        // 1587B102 hard refusal (6 = USB mode): fail fast with specific Chinese reason, not 30s blind resend loop.
        FakeBleGatt usbBusy = new FakeBleGatt(false);
        usbBusy.setErrorDetails(6);
        usbBusy.apReadyAfterRequests = 999;
        long tu0 = System.currentTimeMillis();
        boolean usbRefused = false;
        try {
            FujiBleProtocol.launchWifi(usbBusy, false, 8000, silent());
        } catch (FujiBleProtocol.WifiLaunchRefusedException e) {
            usbRefused = e.errorCode == 6 && e.getMessage().contains("USB");
        }
        long tuMs = System.currentTimeMillis() - tu0;
        check(usbRefused && tuMs < 4000, "launchWifi reads 1587B102=6 (USB mode) and fails fast with clear reason (" + tuMs + " ms)");

        // 1587B102 short-busy (2): retry launch requests and succeed once camera clears busy.
        FakeBleGatt shortBusy = new FakeBleGatt(false);
        shortBusy.setErrorDetails(2);
        shortBusy.apReadyAfterRequests = 5; // launches 1..4 stay 0x8000 -> kind 0 -> resend; 5th launches AP
        FujiBleProtocol.WifiCredentials sb = FujiBleProtocol.launchWifi(shortBusy, false, 10000, silent());
        check(sb != null && sb.ssid.length() > 0 && shortBusy.launchRequests >= 4,
                "1587B102=2 short busy is NOT treated as hard refusal (retries and launches Wi-Fi)");

        // Regression (1.8.5): err 3 / err 4 on X-H2 right after BLE handshake are transient busy windows, NOT hard refusals.
        FakeBleGatt busy3Cam = new FakeBleGatt(false);
        busy3Cam.setErrorDetails(3);
        busy3Cam.apReadyAfterRequests = 7;
        FujiBleProtocol.WifiCredentials b3 = FujiBleProtocol.launchWifi(busy3Cam, false, 10000, silent());
        check(b3 != null && b3.ssid.length() > 0 && busy3Cam.launchRequests == 7 && busy3Cam.isConnected(),
                "1587B102=3 (processing busy) stays on same BLE link and launches Wi-Fi once camera clears busy");

        FakeBleGatt busy4Cam = new FakeBleGatt(false);
        busy4Cam.setErrorDetails(4);
        busy4Cam.apReadyAfterRequests = 99999;
        boolean busy4TimeoutNotHardRefusal = false;
        try {
            FujiBleProtocol.launchWifi(busy4Cam, false, 2200, silent());
        } catch (FujiBleProtocol.WifiLaunchTimeoutException e) {
            busy4TimeoutNotHardRefusal = busy4Cam.isConnected();
        } catch (FujiBleProtocol.WifiLaunchRefusedException e) {
            busy4TimeoutNotHardRefusal = false;
        }
        check(busy4TimeoutNotHardRefusal, "1587B102=4 persistent busy never throws WifiLaunchRefusedException before deadline");

        // kind=2 (starting) must not be interrupted with launch writes while camera brings the AP up.
        FakeBleGatt startingCam = new FakeBleGatt(false);
        startingCam.apReadyAfterRequests = 1;
        startingCam.startingNotifiesBeforeReady = 1;
        FujiBleProtocol.WifiCredentials st = FujiBleProtocol.launchWifi(startingCam, false, 8000, silent());
        check(st != null && st.ssid.length() > 0 && startingCam.launchRequests == 1,
                "kind=2 starting state is never resent until AP becomes ready (launchRequests=" + startingCam.launchRequests + ")");

        // Passphrase characteristic unreadable (GATT 133): non-fatal fallback to open pass, still returns SSID/BSSID.
        FakeBleGatt passFail = new FakeBleGatt(false);
        passFail.passReadFail133 = true;
        passFail.apReadyAfterRequests = 1;
        FujiBleProtocol.WifiCredentials pf = FujiBleProtocol.launchWifi(passFail, false, 5000, silent());
        check(pf != null && pf.ssid.length() > 0 && "".equals(pf.passphrase),
                "passphrase read failure is non-fatal -> open pass fallback with SSID intact");

        System.out.println("ALL " + checks + " BLE CHECKS PASSED");
    }
}
