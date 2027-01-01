package com.fujixfer.app

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private val opticalInk = Color(0xFF111110)
private val darkInk = Color(0xFFF2EFE8)

/**
 * CSS-style conic loader: a thick ring whose visible colour fades from transparent (the leading 30 % gap)
 * to a solid head, drawn as a round track-less ring around the centre.
 * Indeterminate rings rotate once per second; determinate progress draws the same conic tail over its arc.
 */
internal fun DrawScope.drawOpticalRing(
    ink: Color, fraction: Float?, rotationDeg: Float, strokeWidth: Float, radius: Float, alpha: Float = 1f,
) {
    if (radius <= 0f || strokeWidth <= 0f || alpha <= 0f) return
    val style = Stroke(strokeWidth, cap = StrokeCap.Butt)
    val head = ink.copy(alpha = ink.alpha * alpha)
    if (fraction == null) {
        val brush = Brush.sweepGradient(
            colorStops = arrayOf(
                0f to ink.copy(alpha = 0f),
                .30f to ink.copy(alpha = 0f),
                1f to head,
            ),
            center = center,
        )
        rotate(rotationDeg) {
            drawCircle(brush = brush, radius = radius, center = center, style = style)
        }
    } else {
        val f = fraction.coerceIn(0f, 1f)
        if (f <= 0.002f) return
        val stops = if (f >= .995f) {
            arrayOf(0f to ink.copy(alpha = 0f), .55f to head.copy(alpha = .55f * ink.alpha * alpha), 1f to head)
        } else {
            arrayOf(0f to ink.copy(alpha = 0f), f * .55f to head.copy(alpha = .55f * ink.alpha * alpha), f to head)
        }
        val brush = Brush.sweepGradient(colorStops = stops, center = center)
        rotate(-90f + rotationDeg) {
            drawArc(
                brush = brush, startAngle = 0f, sweepAngle = f * 360f, useCenter = false,
                topLeft = Offset(center.x - radius, center.y - radius),
                size = Size(radius * 2f, radius * 2f), style = style,
            )
        }
    }
}

@Composable
internal fun LightRing(
    modifier: Modifier, fraction: Float? = null,
    light: Boolean = !androidx.compose.foundation.isSystemInDarkTheme(),
    tint: Color? = null,
) {
    val value = fraction?.coerceIn(0f, 1f)
    val filled = animateFloatAsState(value ?: 0f, tween(190), label = "ring")
    val rotation = if (value == null) rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "phase"
    ) else null
    val ink = tint ?: if (light) opticalInk else darkInk
    Canvas(modifier.semantics {
        progressBarRangeInfo = if (value == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(value, 0f..1f)
    }) {
        val width = (size.minDimension * .10f).coerceIn(1.4.dp.toPx(), 6.5.dp.toPx())
        val radius = (size.minDimension - width) / 2f
        drawOpticalRing(ink, if (value == null) null else filled.value, rotation?.value ?: 0f, width, radius)
    }
}

/** Filled sector for reading photos. The fraction is the same value used by the item counter. */
@Composable
internal fun PhotoProgress(modifier: Modifier, fraction: Float? = null) {
    val ink = androidx.compose.material3.MaterialTheme.colorScheme.onSurface
    val value = fraction?.coerceIn(0f, 1f)
    val sweep = animateFloatAsState(value ?: .32f, tween(180), label = "read photos")
    val spin = if (value == null) rememberInfiniteTransition(label = "photo").animateFloat(
        0f, 360f, infiniteRepeatable(tween(950, easing = LinearEasing)), label = "reading"
    ) else null
    Canvas(modifier.semantics {
        progressBarRangeInfo = if (value == null) ProgressBarRangeInfo.Indeterminate else ProgressBarRangeInfo(value, 0f..1f)
    }) {
        drawCircle(ink.copy(alpha = .13f))
        drawArc(ink, -90f + (spin?.value ?: 0f), sweep.value * 360f, useCenter = true)
    }
}

internal val dayRing = Brush.sweepGradient(listOf(Color.Transparent, opticalInk))
