package com.fujixfer.app;

/** Main-thread gate shared by the Connect tap, Android attachment intent and permission reply. */
final class UsbDiscovery {
    static final int TIMEOUT_MS = 3000;
    static final int POLL_MS = 100;
    private enum Stage { IDLE, SEARCH, PERMISSION, STARTING }
    private Stage stage = Stage.IDLE;
    private long deadline;
    private String device;

    boolean begin(long now) {
        if (pending()) return false;
        deadline = now + TIMEOUT_MS;
        stage = Stage.SEARCH;
        return true;
    }

    boolean pending() { return stage != Stage.IDLE; }
    boolean searching() { return stage == Stage.SEARCH; }
    boolean starting() { return stage == Stage.STARTING; }

    boolean timeout(long now) {
        if (!searching() || now < deadline) return false;
        reset();
        return true;
    }

    boolean found(String name, boolean granted) {
        if (!searching()) return false;
        device = name;
        stage = granted ? Stage.STARTING : Stage.PERMISSION;
        return true;
    }

    boolean permission(String name, boolean granted) {
        if (stage != Stage.PERMISSION || (name != null && !device.equals(name))) return false;
        if (granted && name != null) stage = Stage.STARTING;
        else reset();
        return true;
    }

    void reset() {
        stage = Stage.IDLE;
        device = null;
    }
}
