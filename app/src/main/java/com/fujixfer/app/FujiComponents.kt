package com.fujixfer.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Type scale: the app's own Manrope + Source Han Sans CN; weights are kept restrained (400 / 500 / 700). */
@Composable
internal fun type(size: Int, line: Int, medium: Boolean = false) = TextStyle(
    fontFamily = MaterialTheme.typography.bodyMedium.fontFamily,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = if (medium) FontWeight.SemiBold else FontWeight.Normal,
)

enum class ButtonKind { Filled, Tonal, Outlined, Text }

/** Flat Optical Minimal actions: ink fill for the single primary action, hairline outline for secondary. */
@Composable
fun FujiButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Tonal,
    enabled: Boolean = true,
    height: Dp = if (kind == ButtonKind.Filled) 54.dp else 46.dp,
    contentColor: Color? = null,
    icon: Int? = null,
    shape: Shape = RoundedCornerShape(8.dp),
    compact: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val fg = contentColor ?: when (kind) {
        ButtonKind.Filled -> if (enabled) c.inverseOnSurface else c.onSurfaceVariant.copy(alpha = .55f)
        ButtonKind.Tonal, ButtonKind.Outlined -> if (enabled) c.onSurface else c.onSurfaceVariant.copy(alpha = .55f)
        ButtonKind.Text -> if (enabled) c.onSurface else c.onSurfaceVariant.copy(alpha = .55f)
    }
    val outlined = kind == ButtonKind.Tonal || kind == ButtonKind.Outlined
    val borderColor = when {
        !enabled -> c.outlineVariant.copy(alpha = .55f)
        contentColor != null -> contentColor.copy(alpha = .42f)
        else -> c.outlineVariant
    }
    val base = modifier.height(height).clip(shape).then(when {
        kind == ButtonKind.Filled -> Modifier.background(if (enabled) c.inverseSurface else c.surfaceContainerHigh)
        outlined -> Modifier.border(1.dp, borderColor, shape)
        else -> Modifier
    }).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = if (compact || kind == ButtonKind.Text) 12.dp else 16.dp)
    Box(base, contentAlignment = Alignment.Center) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(painterResource(icon), null, Modifier.size(if (compact) 16.dp else 18.dp), tint = fg)
                Box(Modifier.width(if (compact) 6.dp else 8.dp))
            }
            Text(
                text, color = fg, maxLines = 1, textAlign = TextAlign.Center,
                style = type(if (kind == ButtonKind.Filled && !compact) 15 else 14, 20, medium = true),
            )
        }
    }
}

/** Single-line paper field: 52 dp, 8 dp corners, 1 dp hairline, ink cursor. */
@Composable
fun FujiField(
    value: String, onValueChange: (String) -> Unit, hint: String, enabled: Boolean, modifier: Modifier = Modifier,
    password: Boolean = false, keyboardOptions: KeyboardOptions? = null,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.height(52.dp),
        enabled = enabled,
        singleLine = true,
        textStyle = type(15, 22).copy(color = if (enabled) c.onSurface else c.onSurfaceVariant),
        cursorBrush = SolidColor(c.onSurface),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = keyboardOptions ?: KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxSize().clip(shape).background(c.surfaceContainerLowest)
                    .border(1.dp, c.outlineVariant, shape).padding(horizontal = 14.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(hint, color = c.onSurfaceVariant, style = type(15, 22), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                inner()
            }
        },
    )
}

@Composable
fun GroupButton(
    text: String, container: Color, content: Color, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, icon: Int? = null, height: Dp = 54.dp, textSize: Int = 15,
    description: String? = null,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(8.dp)
    val primary = container == c.primary
    val textOnly = container == Color.Transparent
    val fg = when {
        !enabled -> c.onSurfaceVariant.copy(alpha = .55f)
        textOnly -> content
        primary -> c.inverseOnSurface
        else -> content
    }
    val bg = when {
        !enabled -> c.surfaceContainerHigh
        textOnly -> Color.Transparent
        primary -> if (enabled) c.inverseSurface else c.surfaceContainerHigh
        else -> container
    }
    Box(
        modifier.height(height).clip(shape).background(bg)
            .then(if (enabled) Modifier else Modifier.border(1.dp, c.outlineVariant.copy(alpha = .5f), shape))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(painterResource(icon), null, Modifier.size(18.dp), tint = fg)
                if (text.isNotEmpty()) Box(Modifier.width(8.dp))
            }
            if (text.isNotEmpty()) Text(text, color = fg, style = type(textSize, 20, medium = true), maxLines = 1, textAlign = TextAlign.Center)
        }
    }
}

/** A layer over others: it takes the touches, so what lies under it does not react to them. */
fun Modifier.blockTouches(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent()
    }
}

@Composable
internal fun KindChip(label: String, on: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(5.dp)
    Box(
        Modifier.height(34.dp).clip(shape)
            .background(if (on) c.onSurface else Color.Transparent)
            .then(if (on) Modifier else Modifier.border(1.dp, c.outlineVariant, shape))
            .clickable(role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = if (on) c.surface else c.onSurface, style = type(12, 16, medium = true), maxLines = 1)
    }
}

/** Monochrome optical slider: hairline track, ink fill and a single round thumb; no Material styling. */
@Composable
internal fun FujiSlider(
    value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
) {
    val c = MaterialTheme.colorScheme
    var widthPx by remember { mutableIntStateOf(0) }
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    fun fraction() = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val padDp = 10.dp
    Canvas(
        modifier.fillMaxWidth().height(36.dp).onSizeChanged { widthPx = it.width }
            .pointerInput(valueRange, widthPx) {
                val pad = padDp.toPx()
                fun push(x: Float) {
                    val usable = (widthPx - 2 * pad).coerceAtLeast(1f)
                    val f = ((x - pad) / usable).coerceIn(0f, 1f)
                    onValueChange(valueRange.start + f * span)
                }
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    push(down.position.x)
                    down.consume()
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        push(change.position.x)
                        change.consume()
                    }
                }
            },
    ) {
        val cy = size.height / 2f
        val pad = 10.dp.toPx()
        val start = pad
        val end = size.width - pad
        val x = start + (end - start) * fraction()
        val track = 2.dp.toPx()
        drawLine(c.outlineVariant, Offset(start, cy), Offset(end, cy), track, StrokeCap.Round)
        drawLine(c.onSurface, Offset(start, cy), Offset(x, cy), track, StrokeCap.Round)
        drawCircle(c.onSurface, 8.dp.toPx(), Offset(x, cy))
        drawCircle(c.surface, 3.dp.toPx(), Offset(x, cy))
    }
}

/** Shared nonlinear reveal for every collapsible section: fast eased expansion, shorter ease-in collapse. */
@Composable
fun SmoothReveal(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = expandVertically(
            animationSpec = tween(340, easing = CubicBezierEasing(.22f, 1f, .36f, 1f)), clip = false,
        ) + fadeIn(tween(240, delayMillis = 40)),
        exit = shrinkVertically(
            animationSpec = tween(250, easing = CubicBezierEasing(.4f, 0f, 1f, 1f)), clip = false,
        ) + fadeOut(tween(150)),
    ) { content() }
}
