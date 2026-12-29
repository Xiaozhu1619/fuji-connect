package com.fujixfer.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.unit.dp

internal enum class Glass { Clear, Soft, Selected, Bright, Action, Panel, Inset }

@Composable
internal fun Modifier.glass(shape: Shape = CircleShape, tone: Glass = Glass.Soft): Modifier {
    val c = MaterialTheme.colorScheme
    val base = clip(shape)
    return when (tone) {
        Glass.Action -> base.background(c.inverseSurface)
        Glass.Bright -> base.background(c.primary)
        Glass.Soft -> base.background(c.secondaryContainer)
        Glass.Selected -> base.background(c.primaryContainer)
        Glass.Clear -> base.background(c.surfaceContainer)
        Glass.Inset -> base.background(c.surfaceContainerLow)
        Glass.Panel -> base.background(c.surfaceContainerHigh)
    }
}

@Composable
internal fun GlassIconButton(onClick: () -> Unit, active: Boolean = false, content: @Composable () -> Unit) {
    androidx.compose.material3.IconButton(onClick = onClick) {
        Box(Modifier.size(36.dp).then(if (active) Modifier.glass(tone = Glass.Bright) else Modifier),
            contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
internal fun GlassTextButton(onClick: () -> Unit, content: @Composable () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick, contentPadding = PaddingValues(horizontal = 12.dp)) {
        androidx.compose.material3.ProvideTextStyle(type(14, 20, medium = true), content)
    }
}

@Composable
internal fun GlassSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    androidx.compose.material3.Switch(checked, onCheckedChange, modifier, enabled = enabled,
        colors = androidx.compose.material3.SwitchDefaults.colors(
            uncheckedTrackColor = c.outlineVariant, uncheckedBorderColor = Color.Transparent,
            uncheckedThumbColor = Color.White, checkedThumbColor = c.onPrimary
        ))
}

@Composable
internal fun GlassChoice(selected: Boolean) {
    androidx.compose.material3.RadioButton(selected, onClick = null)
}
