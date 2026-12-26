package com.fujisuper.transfer.core;

/** One day of the camera card as reported by 0x9053. */
public final class DateGroup {
    public final String date;
    public final int count;

    public DateGroup(String date, int count) {
        this.date = date;
        this.count = count;
    }
}
