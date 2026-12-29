package com.fujixfer.app;

/** Equal weight per item. Size estimates for the remaining queue may change between files. */
final class BatchDisplay {
    private BatchDisplay() {}

    static int permille(int index, int count, long done, long total) {
        if (count <= 0 || index <= 0) return 0;
        if (index > count || (index == count && total > 0 && done >= total)) return 1000;
        double fraction = total > 0 ? Math.min(1.0, (double) Math.max(0L, done) / total) : 0.0;
        return Math.min(999, (int) (1000.0 * (index - 1 + fraction) / count));
    }
}
