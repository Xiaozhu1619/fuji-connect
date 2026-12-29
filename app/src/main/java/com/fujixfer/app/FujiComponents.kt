package com.fujixfer.app
import androidx.compose.foundation.shape.CircleShape

import android.content.res.ColorStateList
import android.view.View
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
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
import androidx.compose.ui.viewinterop.AndroidView

/** Type scale of the Compose screens (Material 3: sizes as in res/values/themes.xml, weight 500 at most). */
@Composable
internal fun type(size: Int, line: Int, medium: Boolean = false) = TextStyle(
    fontFamily = MaterialTheme.typography.bodyMedium.fontFamily,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = if (medium) FontWeight.Medium else FontWeight.Normal,
)

enum class ButtonKind { Filled, Tonal, Outlined, Text }

/** Filled actions lead a screen. Inline and list actions use text with a full tap target. */
@Composable
fun FujiButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Tonal,
    enabled: Boolean = true,
    height: Dp = if (kind == ButtonKind.Filled) 56.dp else 48.dp,
    contentColor: Color? = null,
    icon: Int? = null,
    shape: androidx.compose.ui.graphics.Shape = RoundedCornerShape(16.dp),
    compact: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val tone = when {
        !enabled -> Glass.Inset
        kind == ButtonKind.Filled -> Glass.Action
        kind == ButtonKind.Tonal -> Glass.Soft
        else -> Glass.Clear
    }
    val content = contentColor ?: when (kind) {
        ButtonKind.Filled -> if (enabled) c.inverseOnSurface else c.onSurfaceVariant
        ButtonKind.Tonal -> if (enabled) c.onSecondaryContainer else c.onSurfaceVariant
        else -> if (enabled) c.primary else c.outline
    }
    Box(
        modifier.height(height).then(when (kind) {
            ButtonKind.Text -> Modifier.clip(shape)
            ButtonKind.Outlined -> Modifier.clip(shape).border(1.dp, c.outlineVariant, shape)
            else -> Modifier.glass(shape, tone)
        })
            .clickable(interactionSource = source, indication = LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = if (compact || kind == ButtonKind.Text) 12.dp else 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(painterResource(icon), null, Modifier.size(if (compact) 16.dp else 18.dp), tint = content)
                Box(Modifier.width(if (compact) 6.dp else 8.dp))
            }
            Text(
                text, color = content, maxLines = 1, textAlign = TextAlign.Center,
                style = type(if (kind == ButtonKind.Filled && !compact) 16 else 14, 20, medium = true),
            )
        }
    }
}

/** Single-line text box like the old EditText (56 dp, 12 dp corners, 1 dp outline, hint while empty). */
@Composable
fun FujiField(value: String, onValueChange: (String) -> Unit, hint: String, enabled: Boolean, modifier: Modifier = Modifier, password: Boolean = false) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.height(56.dp),
        enabled = enabled,
        singleLine = true,
        textStyle = type(16, 24).copy(color = if (enabled) c.onSurface else c.onSurfaceVariant),
        cursorBrush = SolidColor(c.primary),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else KeyboardType.Text),
        decorationBox = { inner ->
            Box(
                Modifier.fillMaxSize().glass(shape, Glass.Inset)
                    .padding(horizontal = 16.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                if (value.isEmpty()) {
                    Text(hint, color = c.onSurfaceVariant, style = type(16, 24), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                inner()
            }
        },
    )
}

@Composable
fun GroupButton(
    text: String, container: Color, content: Color, onClick: () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, icon: Int? = null, height: Dp = 56.dp, textSize: Int = 16,
    description: String? = null,
) {
    val c = MaterialTheme.colorScheme
    val source = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(16.dp)
    val fg = when {
        !enabled -> c.onSurfaceVariant
        container == c.primary -> c.inverseOnSurface
        else -> content
    }
    Box(
        modifier.height(height).then(when {
            !enabled -> Modifier.glass(shape, Glass.Inset)
            container == c.primary -> Modifier.glass(shape, Glass.Action)
            else -> Modifier.clip(shape).background(container)
        })
            .clickable(interactionSource = source, indication = LocalIndication.current, enabled = enabled, role = Role.Button, onClick = onClick)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(painterResource(icon), null, Modifier.size(20.dp), tint = fg)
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
    val shape = CircleShape
    Row(
        Modifier.height(40.dp).clip(shape).background(if (on) c.primaryContainer else Color.Transparent)
            .clickable(role = Role.Checkbox, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (on) Icon(painterResource(R.drawable.ic_check), null, Modifier.padding(end = 6.dp).size(18.dp), tint = c.onSecondaryContainer)
        Text(label, color = if (on) c.onSecondaryContainer else c.onSurface, style = type(14, 20, medium = true))
    }
}
