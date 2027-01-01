package com.fujixfer.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Shared optical motion: the same fast-ease curve as the connection sheet. */
internal val OpticalEnter = CubicBezierEasing(.22f, 1f, .36f, 1f)
internal val OpticalExit = CubicBezierEasing(.4f, 0f, 1f, 1f)

/** Finish the actual exit before dispatching an action, including when animation scale is zero. */
private class PanelMotion(private val scope: CoroutineScope, private val exitMs: Int) {
    val progress = Animatable(0f)
    private var closing = false

    suspend fun enter(ms: Int) {
        if (!closing) progress.animateTo(1f, tween(ms, easing = OpticalEnter))
    }

    fun dismiss(after: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch {
            progress.animateTo(0f, tween(exitMs, easing = OpticalExit))
            after()
        }
    }
}

/** Lets a choice row inside [FujiDialog] play the exit motion before applying its action. */
internal val LocalFujiDismiss = staticCompositionLocalOf<((() -> Unit)?) -> Unit> { {} }

/**
 * Paper dialog (design: 12 dp corners, hairline border, short top handle, no coloured surfaces).
 * Opens with a soft nonlinear rise and plays the exit motion before invoking [onDismiss].
 */
@Composable
internal fun FujiDialog(
    onDismiss: () -> Unit,
    title: String,
    dismissText: String? = null,
    confirmText: String? = null,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    confirmDanger: Boolean = false,
    confirmCloses: Boolean = true,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val motion = remember { PanelMotion(scope, exitMs = 170) }
    val anim by motion.progress.asState()
    LaunchedEffect(motion) { motion.enter(260) }
    fun dismiss(after: (() -> Unit)? = null) = motion.dismiss(after ?: onDismiss)
    fun close() = dismiss()
    Dialog(
        onDismissRequest = { close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = .34f * anim)).imePadding()
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = { close() }),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 20.dp).fillMaxWidth().widthIn(max = 360.dp)
                    .graphicsLayer {
                        alpha = anim
                        scaleX = .96f + .04f * anim
                        scaleY = scaleX
                        translationY = (1f - anim) * 18.dp.toPx()
                    }
                    .clip(RoundedCornerShape(12.dp)).background(c.surfaceContainer)
                    .border(1.dp, c.outlineVariant.copy(alpha = .8f), RoundedCornerShape(12.dp))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}
                    .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 16.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), color = c.onSurface, style = type(19, 26, medium = true))
                    Box(
                        Modifier.size(34.dp).clip(CircleShape).clickable(role = Role.Button, onClick = { close() }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(painterResource(R.drawable.ic_close), null, Modifier.size(18.dp), tint = c.onSurfaceVariant)
                    }
                }
                CompositionLocalProvider(LocalFujiDismiss provides { after -> dismiss(after) }) {
                    Column(
                        Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        content = content,
                    )
                }
                val hasSecondary = dismissText != null
                val hasPrimary = confirmText != null && onConfirm != null
                if (hasSecondary || hasPrimary) {
                    Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (hasSecondary) {
                            FujiButton(dismissText!!, { close() }, Modifier.weight(1f), ButtonKind.Outlined, height = 46.dp)
                        }
                        if (hasPrimary) {
                            FujiButton(
                                confirmText!!,
                                { if (confirmCloses) dismiss(onConfirm!!) else onConfirm!!() },
                                Modifier.weight(1f),
                                if (confirmDanger) ButtonKind.Outlined else ButtonKind.Filled,
                                enabled = confirmEnabled, height = 46.dp,
                                contentColor = if (confirmDanger) c.error else null,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** One choice line inside a [FujiDialog]: ring + label, no filled boxes. */
@Composable
internal fun FujiOptionRow(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.RadioButton, onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassChoice(selected)
        Text(label, Modifier.padding(start = 14.dp), color = c.onSurface, style = type(15, 21))
    }
}

/**
 * Bottom sheet matching the connection-options motion: scrim fades, panel rises from the bottom with the
 * optical ease, and disappears with a shorter ease-in. [content] receives a dismiss function that plays the
 * exit animation before running the optional follow-up action.
 */
@Composable
internal fun FujiBottomSheet(
    onDismiss: () -> Unit,
    content: @Composable (dismiss: (after: (() -> Unit)?) -> Unit) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val motion = remember { PanelMotion(scope, exitMs = 220) }
    LaunchedEffect(motion) { motion.enter(330) }
    BackHandler { motion.dismiss(onDismiss) }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Box(
            Modifier.fillMaxSize().graphicsLayer { alpha = motion.progress.value }
                .background(Color.Black.copy(alpha = .34f))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                    motion.dismiss(onDismiss)
                },
        )
        Box(
            Modifier.graphicsLayer { translationY = size.height * (1f - motion.progress.value) }
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {},
        ) {
            content { after -> motion.dismiss(after ?: onDismiss) }
        }
    }
}

/** Full-height page rising from the bottom over its parent (settings sub-pages); caller keeps content during exit. */
@Composable
internal fun SlideUpPage(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = slideInVertically(tween(330, easing = OpticalEnter)) { it } + fadeIn(tween(140)),
        exit = slideOutVertically(tween(220, easing = OpticalExit)) { it } + fadeOut(tween(200)),
    ) { content() }
}
