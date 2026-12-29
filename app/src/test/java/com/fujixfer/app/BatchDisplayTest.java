package com.fujixfer.app;

/** Standalone UI regression checks. No camera, Android runtime or network required. */
public final class BatchDisplayTest {
    private static void check(int index, int count, long done, long total, int expected) {
        int actual = BatchDisplay.permille(index, count, done, total);
        if (actual != expected) throw new AssertionError("expected " + expected + ", got " + actual);
    }

    public static void main(String[] args) {
        check(0, 0, 0, 0, 0);
        check(0, 4, 84, 100, 0);
        check(1, 4, 50, 100, 125);
        check(1, 4, 100, 100, 250);
        check(2, 4, 0, 0, 250);
        check(2, 4, 0, 20000000, 250);
        check(2, 4, 10000000, 20000000, 375);
        check(3, 4, -1, 70, 500);
        check(3, 4, 99, 70, 750);
        check(4, 4, 0, 0, 750);
        check(4, 4, Long.MAX_VALUE - 1, Long.MAX_VALUE, 999);
        check(4, 4, 2, 2, 1000);
        check(1, 1, 10, 20, 500);
        int last = 0;
        for (int file = 1; file <= 2433; file++) {
            for (int percent = 0; percent <= 100; percent++) {
                int value = BatchDisplay.permille(file, 2433, percent, 100);
                if (value < last || value > 1000) throw new AssertionError("batch regressed");
                last = value;
            }
        }
        if (last != 1000) throw new AssertionError("did not finish");
        System.out.println("Batch progress checks passed");
    }
}
