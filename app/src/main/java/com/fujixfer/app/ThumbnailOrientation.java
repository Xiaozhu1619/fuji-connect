package com.fujixfer.app;

final class ThumbnailOrientation {
    private ThumbnailOrientation() {}

    static int resolve(int embedded, int shot, long width, long height,
                       int bitmapWidth, int bitmapHeight, boolean normalized) {
        if (normalized) return 1;
        // Some GetThumb responses report 1 for the thumbnail, even when the shot says 6 or 8.
        int value = embedded >= 2 && embedded <= 8 ? embedded : shot;
        if (value >= 5 && value <= 8 && bitmapHeight > bitmapWidth) return 1;
        if (value >= 1 && value <= 8) return value;
        // Last resort for an untagged landscape thumbnail of a portrait file.
        return embedded == 0 && width > 0 && height > width && bitmapWidth > bitmapHeight ? 6 : 1;
    }
}
