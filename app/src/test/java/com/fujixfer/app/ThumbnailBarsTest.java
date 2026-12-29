package com.fujixfer.app;

import java.util.Arrays;

/** Standalone rendering checks, independent of the Android camera and cache. */
public final class ThumbnailBarsTest {
    private static void expect(String name, int expected, ThumbnailBars.Scan scan) {
        expect(name, expected, 320, 240, scan);
    }

    private static void expect(String name, int expected, int across, int length, ThumbnailBars.Scan scan) {
        int actual = ThumbnailBars.inset(across, length, scan);
        if (expected != actual) throw new AssertionError(name + " expected " + expected + ", got " + actual);
    }

    private static ThumbnailBars.Scan margins(int left, int right) {
        return (pos, line) -> {
            Arrays.fill(line, 0xff080809);
            Arrays.fill(line, left, line.length - right, 0xff345671);
        };
    }

    public static void main(String[] args) {
        expect("3:2 in 4:3", 13, margins(13, 13));
        expect("portrait 2:3 in 3:4", 18, 320, 240, margins(18, 18));
        expect("portrait thin side bars", 7, 480, 320, margins(7, 7));
        expect("16:9 in 4:3", 30, margins(30, 30));
        expect("thin border", 2, margins(2, 2));
        expect("normal photo", 0, margins(0, 0));
        expect("single dark edge", 0, margins(16, 0));
        expect("unequal shadows", 0, margins(8, 20));
        expect("night", 0, (pos, line) -> Arrays.fill(line, 0xff040409));
        expect("vignette", 0, (pos, line) -> {
            for (int i = 0; i < line.length; i++) {
                int value = Math.min(i, line.length - 1 - i);
                line[i] = 0xff000000 | value * 0x010101;
            }
        });
        expect("uneven horizon", 0, (pos, line) -> margins(pos / 12, pos / 12).read(pos, line));
        expect("shadow inside bars", 12, (pos, line) -> margins(pos == 160 ? 35 : 12, 12).read(pos, line));
        System.out.println("12 thumbnail frame checks passed");
    }
}
