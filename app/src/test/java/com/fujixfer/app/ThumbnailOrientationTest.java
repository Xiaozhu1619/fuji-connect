package com.fujixfer.app;

public final class ThumbnailOrientationTest {
    public static void main(String[] args) {
        check(6, 1, 6, 6000, 4000, 640, 480, false);
        check(8, 8, 6, 6000, 4000, 640, 480, false);
        check(1, 6, 6, 6000, 4000, 480, 640, false);
        check(1, 0, 3, 6000, 4000, 640, 480, true);
        check(3, 0, 3, 6000, 4000, 640, 480, false);
        check(6, 0, 0, 4000, 6000, 640, 480, false);
        check(1, 0, 0, 0, 0, 640, 480, false);
        check(1, 0, 0, 6000, 4000, 640, 480, false);
        System.out.println("ThumbnailOrientationTest OK");
    }

    private static void check(int expected, int tag, int shot, long w, long h, int tw, int th, boolean upright) {
        int actual = ThumbnailOrientation.resolve(tag, shot, w, h, tw, th, upright);
        if (actual != expected) throw new AssertionError(actual + " != " + expected);
    }
}
