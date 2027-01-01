package com.fujixfer.app;

public final class CameraNetworkTest {
    public static void main(String[] args) {
        CameraNetwork policy = CameraNetwork.INSTANCE;
        String ap = "AA:BB:CC:DD:EE:FF";
        String name = "FUJIFILM-X-T6";
        assert policy.requestedBssid(ap, true, 1).equals(ap);
        assert policy.timeoutMs(true, ap, 1) < 33000;
        assert policy.requestedBssid(ap, true, 2).isEmpty();
        assert policy.timeoutMs(true, ap, 2) == 60000;
        for (int i = 1; i <= 3; i++) {
            assert policy.requestedBssid(ap, false, i).equals(ap);
            assert policy.timeoutMs(false, ap, i) == 60000;
        }
        assert policy.matches(name, ap, "\"" + name + "\"", "aa:bb:cc:dd:ee:ff");
        assert !policy.matches(name, ap, name + "-2", ap);
        assert !policy.matches(name, ap, name, "02:00:00:00:00:00");
        assert !policy.matches(name, ap, "<unknown ssid>", ap);
        assert !policy.matches(name, "", name, "");
        for (String model : new String[]{"X-T6", "1602X-T5", "X-S20-C77A", "GFX100RF", "X-M5", "XM5"})
            assert policy.looksLikeFuji(model) : model;
        assert !policy.looksLikeFuji("LE_WH-1000XM6");
        assert !policy.looksLikeFuji("WH-1000XM6");
        System.out.println("CameraNetworkTest passed");
    }
}
