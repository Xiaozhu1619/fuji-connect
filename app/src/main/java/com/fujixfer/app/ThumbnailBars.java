package com.fujixfer.app;

import java.util.Arrays;

/** Detect matching solid black margins in a camera thumbnail, for square UI tiles only. */
final class ThumbnailBars {
    private ThumbnailBars() {}

    interface Scan {
        void read(int position, int[] line);
    }

    // Read nine narrow cross-sections. A dark subject or a single shadow isn't a pair of bars.
    static int inset(int across, int length, Scan scan) {
        if (length < 32 || length > 2048) return 0;
        int[] line = new int[length];
        int[] edges = new int[18];
        int budget = length / 4;
        for (int i = 0; i < 9; i++) {
            scan.read(across * (i + 1) / 10, line);
            edges[i] = edge(line, 0, 1, budget);
            edges[9 + i] = edge(line, length - 1, -1, budget);
            // Ordinary pictures usually have colour on both edges of the first scan.
            if (edges[i] == 0 || edges[9 + i] == 0) return 0;
        }
        Arrays.sort(edges);
        int median = edges[8];
        if (median < 1 || median >= budget) return 0;
        int tolerance = Math.max(1, length / 160);
        if (edges[1] < median - tolerance || edges[13] > median + tolerance) return 0;
        return median;
    }

    private static int peak(int rgb) {
        return Math.max(rgb & 255, Math.max((rgb >> 8) & 255, (rgb >> 16) & 255));
    }

    private static int edge(int[] line, int start, int direction, int limit) {
        for (int i = 0; i < limit; i++) {
            int at = start + i * direction;
            if (peak(line[at]) <= 16) continue;
            if (i == 0) return 0;
            // A gradual fade out of black is likely picture detail, not padding.
            return Math.max(peak(line[at]), peak(line[at + direction])) >= 32 ? i : limit;
        }
        return limit;
    }
}
