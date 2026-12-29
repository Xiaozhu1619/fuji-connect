package com.fujixfer.app

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Null means the camera has not supplied a byte count yet. */
@Composable
internal fun LightRing(
    modifier: Modifier, fraction: Float? = null,
    light: Boolean = !androidx.compose.foundation.isSystemInDarkTheme(),
) {
    val value = fraction?.coerceIn(0f, 1f)
    val filled = animateFloatAsState(value ?: 0f, tween(190), label = "ring")
    val rotation = if (value == null) rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "phase"
    ) else null
    Canvas(modifier.semantics {
        progressBarRangeInfo = if (value == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(value, 0f..1f)
    }) {
        val width = (size.minDimension * .065f).coerceIn(1.45.dp.toPx(), 7.dp.toPx())
        val radius = (size.minDimension - width) / 2
        if (radius <= 0f) return@Canvas
        val style = Stroke(width, cap = StrokeCap.Round)
        if (value == null) {
            // A closed stroke with matching end colours has neither caps nor a visible gradient seam.
            rotate((rotation?.value ?: 0f) - 90f) {
                drawCircle(if (light) daySpinner else spinner, radius, style = Stroke(width))
            }
        } else {
            drawCircle(Color(0x465E819F), radius, style = style)
            val sweep = filled.value * 360f
            if (sweep > 0f) {
                val edge = androidx.compose.ui.geometry.Offset(width / 2, width / 2)
                drawArc(if (light) dayRing else progressInk, -90f, sweep, false, edge,
                    androidx.compose.ui.geometry.Size(2 * radius, 2 * radius), style = style)
            }
        }
    }
}

private val spinner = Brush.sweepGradient(
    0f to Color(0x0DA8E1FF), .18f to Color(0x22A8E1FF), .42f to Color(0x71B2C9FF),
    .68f to Color(0xC9A2E9FF), .84f to Color(0xF8E4FFFF), .91f to Color(0xBBD4F8FF),
    .97f to Color(0x25A8E1FF), 1f to Color(0x0DA8E1FF)
)
private val progressInk = Brush.sweepGradient(listOf(
    Color(0xFF95DAFF), Color(0xFFADA9FF), Color(0xFF9CBEFF), Color(0xFF95DAFF)
))

internal val dayRing = Brush.sweepGradient(listOf(
    Color(0xFF275EBD), Color(0xFF415C89), Color(0xFF597DCC), Color(0xFF275EBD)
))
private val daySpinner = Brush.sweepGradient(
    0f to Color(0x09245CC0), .46f to Color(0x77245CC0), .83f to Color(0xFF245CC0),
    1f to Color(0x09245CC0)
)
