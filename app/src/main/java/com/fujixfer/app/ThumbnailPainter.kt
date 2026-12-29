package com.fujixfer.app

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize

/** The painter references the original bitmap. No change to thumbnails, previews or files on disk. */
internal fun Bitmap.thumbnailPainter(): BitmapPainter {
    val image = asImageBitmap()
    if (config == Bitmap.Config.HARDWARE) return BitmapPainter(image)
    // Check both axes: portrait files can arrive already rotated or with a later EXIF rotation.
    // The detector's paired-margin guard leaves ordinary photographs untouched.
    val y = ThumbnailBars.inset(width, height) { x, pixels ->
        getPixels(pixels, 0, 1, x, 0, 1, height)
    }
    val x = ThumbnailBars.inset(height, width) { row, pixels ->
        getPixels(pixels, 0, width, 0, row, width, 1)
    }
    return BitmapPainter(image, IntOffset(x, y), IntSize(width - 2 * x, height - 2 * y))
}
