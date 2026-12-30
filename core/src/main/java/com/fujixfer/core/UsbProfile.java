package com.fujixfer.core;

/** Only used when opening a new USB pipe. Never change framing or repeat a command mid-session. */
public enum UsbProfile {
    STANDARD(16, 0, false),
    INFO_FIRST(16, 0, true),
    FUJI(16, 1, false),
    LEGACY(256, 1, false);

    public final int readBytes;
    public final int openTid;
    public final boolean infoFirst;

    UsbProfile(int kib, int openTid, boolean infoFirst) {
        this.readBytes = kib * 1024;
        this.openTid = openTid;
        this.infoFirst = infoFirst;
    }

    /** Zero-based attempt. A retry starts on a freshly claimed interface. */
    public static UsbProfile forAttempt(boolean compatibility, int attempt) {
        if (!compatibility) return LEGACY;
        switch (attempt % 3) {
            case 1: return INFO_FIRST;
            case 2: return FUJI;
            default: return STANDARD;
        }
    }
}
