package com.fujixfer.app;

public final class UsbDiscoveryTest {
    private static void check(boolean ok, String detail) {
        if (!ok) throw new AssertionError(detail);
    }

    public static void main(String[] args) {
        UsbDiscovery gate = new UsbDiscovery();
        for (int elapsed : new int[]{215, 407}) {
            check(gate.begin(1000), "first tap");
            for (int t = 0; t <= elapsed; t += UsbDiscovery.POLL_MS)
                check(!gate.timeout(1000 + t), "premature device-not-found");
            check(!gate.begin(1100), "second tap");
            check(gate.found("camera", true) && gate.starting(), "attach during scan");
            check(!gate.found("camera", true) && !gate.timeout(5000), "duplicate start or late timeout");
            gate.reset();
        }
        gate.begin(0);
        check(!gate.timeout(2999) && gate.timeout(3000) && !gate.pending(), "no device timeout");
        gate.begin(0);
        check(gate.found("camera", false) && !gate.timeout(5000), "permission can take longer");
        check(!gate.permission("other", true) && gate.permission("camera", true), "permission identity");
        check(!gate.permission("camera", true), "duplicate permission");
        gate.reset();
        gate.begin(0);
        gate.found("camera", false);
        check(gate.permission("camera", false) && !gate.pending(), "permission refusal");
        gate.begin(0);
        gate.reset();
        check(!gate.found("camera", true) && !gate.timeout(5000), "cancelled search");
        System.out.println("USB discovery timing and permission checks passed");
    }
}
