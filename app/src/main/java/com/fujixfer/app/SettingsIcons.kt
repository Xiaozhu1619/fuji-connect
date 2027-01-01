package com.fujixfer.app

import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp

/** One quiet, unfilled stroke family for every settings row. */
@Composable
internal fun SettingLineIcon(resource: Int, tint: Color) {
    val image = remember(resource) {
        when (resource) {
            R.drawable.ic_map -> lineIcon(
                "M12 21s7-6.2 7-12a7 7 0 1 0-14 0c0 5.8 7 12 7 12z",
                "M9.5 9a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0",
            )
            R.drawable.ic_clock -> lineIcon("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18", "M12 6.5V12l4 2.5")
            R.drawable.ic_appearance -> lineIcon(
                "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18",
                "M12 3v18 M12 7a5 5 0 0 1 0 10",
            )
            R.drawable.ic_globe -> lineIcon(
                "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18",
                "M3 12h18 M12 3c3 3 3 15 0 18 M12 3c-3 3-3 15 0 18",
            )
            R.drawable.ic_phone -> lineIcon("M7 2.5h10q1.5 0 1.5 1.5v16q0 1.5-1.5 1.5H7q-1.5 0-1.5-1.5V4Q5.5 2.5 7 2.5 M10 18.5h4")
            R.drawable.ic_frame -> lineIcon(
                "M5.5 3.5h13a2 2 0 0 1 2 2v13a2 2 0 0 1-2 2h-13a2 2 0 0 1-2-2v-13a2 2 0 0 1 2-2z",
                "M7.5 6h9v8.5h-9z",
                "M9.5 18h5",
            )
            R.drawable.ic_camera -> lineIcon(
                "M3 8h3l1.5-2h6L15 8h4a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H4a2 2 0 0 1-2-2v-8a2 2 0 0 1 1-2",
                "M12 10a4 4 0 1 0 0 8a4 4 0 1 0 0-8 M17 11h1",
            )
            R.drawable.ic_plus -> lineIcon("M12 5v14 M5 12h14")
            R.drawable.ic_usb -> lineIcon("M9 2v5 M15 2v5 M6 7h12v5a6 6 0 0 1-12 0Z M12 18v4")
            R.drawable.ic_delete -> lineIcon("M4 7h16 M9 7V4h6v3 M6 7l1 13h10l1-13 M10 11v5 M14 11v5")
            R.drawable.ic_sun -> lineIcon(
                "M12 8a4 4 0 1 0 0 8a4 4 0 1 0 0-8",
                "M12 2v2 M12 20v2 M2 12h2 M20 12h2 M4.9 4.9l1.4 1.4 M17.7 17.7l1.4 1.4 M19.1 4.9l-1.4 1.4 M6.3 17.7l-1.4 1.4",
            )
            R.drawable.ic_folder -> lineIcon(
                "M3 7a2 2 0 0 1 2-2h5l2 2h7a2 2 0 0 1 2 2v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z",
                "M3 10h18",
            )
            R.drawable.ic_battery -> lineIcon(
                "M5 6h13a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2",
                "M22 10v4 M7 10v4 M10.5 10v4",
            )
            R.drawable.ic_photos -> lineIcon(
                "M5 6h14a2 2 0 0 1 2 2v11H3V8a2 2 0 0 1 2-2",
                "M7 3h12a2 2 0 0 1 2 2v10 M3 16l5-5 4 4 3-3 6 6 M15.5 9.5v0.1",
            )
            R.drawable.ic_log -> lineIcon(
                "M6 3h8l4 4v14H6z M14 3v5h4",
                "M9 12h6 M9 16h6 M9 8h2",
            )
            R.drawable.sky_info -> lineIcon(
                "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18",
                "M12 11v6 M12 7.5v0.1",
            )
            else -> lineIcon("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18")
        }
    }
    Icon(image, null, Modifier.size(22.dp), tint = tint)
}

private fun lineIcon(vararg paths: String): ImageVector =
    ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp, viewportWidth = 24f, viewportHeight = 24f)
        .apply {
            paths.forEach { path ->
                addPath(
                    pathData = PathParser().parsePathString(path).toNodes(),
                    stroke = SolidColor(Color.White),
                    strokeLineWidth = 1.65f,
                    strokeLineCap = StrokeCap.Round,
                    strokeLineJoin = StrokeJoin.Round,
                )
            }
        }.build()
