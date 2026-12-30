package com.fujixfer.app

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** No ripple anywhere: taps respond with state changes only, never an Android/Material ripple. */
internal object NoIndication : IndicationNodeFactory {
    private class EmptyNode : Modifier.Node(), DrawModifierNode {
        override fun ContentDrawScope.draw() { drawContent() }
    }
    override fun create(interactionSource: InteractionSource): DelegatableNode = EmptyNode()
    override fun hashCode(): Int = -1
    override fun equals(other: Any?): Boolean = other === this
}

internal enum class Glass { Clear, Soft, Selected, Bright, Action, Panel, Inset }

/** Flat surfaces only: every tone is paper, ink or the soft beige fill, never Material tonal colour. */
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
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.size(44.dp).clip(RoundedCornerShape(8.dp))
            .then(if (active) Modifier.background(c.inverseSurface) else Modifier)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
internal fun GlassTextButton(onClick: () -> Unit, enabled: Boolean = true, content: @Composable () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.height(40.dp).clip(RoundedCornerShape(6.dp))
            .then(if (enabled) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.graphicsLayer { alpha = .42f })
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) c.onSurface else c.onSurfaceVariant) {
            androidx.compose.material3.ProvideTextStyle(type(14, 20, medium = true), content)
        }
    }
}

/** Monochrome flat switch: ink track when on, hairline track when off, paper thumb. */
@Composable
internal fun GlassSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val c = MaterialTheme.colorScheme
    val t by animateFloatAsState(if (checked) 1f else 0f, tween(180), label = "switch")
    val track = if (checked) c.onSurface else c.surfaceContainerHigh
    val border = if (checked) c.onSurface else c.outlineVariant
    Box(
        modifier.size(width = 44.dp, height = 26.dp).clip(CircleShape)
            .background(track).border(1.dp, border, CircleShape)
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
            .then(if (!enabled) Modifier.graphicsLayer { alpha = .42f } else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier.padding(start = 3.dp).size(18.dp).graphicsLayer {
                translationX = 18.dp.toPx() * t
            }.clip(CircleShape).background(if (checked) c.onPrimary else c.surface)
                .border(1.dp, if (checked) c.onPrimary.copy(alpha = 0f) else c.outlineVariant, CircleShape),
        )
    }
}

@Composable
internal fun GlassChoice(selected: Boolean) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.size(20.dp).clip(CircleShape).border(1.5.dp, if (selected) c.onSurface else c.outline, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(10.dp).clip(CircleShape).background(c.onSurface))
    }
}
