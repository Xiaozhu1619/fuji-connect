package com.fujixfer.app

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.*
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

internal val TabHeight = 66.dp
internal enum class AppTab(val icon: Int, val title: Int) {
    Camera(R.drawable.ic_camera, R.string.tab_camera),
    Map(R.drawable.ic_map, R.string.tab_map),
    Frame(R.drawable.ic_frame, R.string.tab_frame),
    Settings(R.drawable.ic_settings, R.string.tab_settings)
}

/** Keep the tab bar stationary. Adjacent and non-adjacent jumps always move just two pages. */
@Composable
internal fun HomeTabs(
    current: AppTab,
    linking: Boolean,
    select: (AppTab) -> Unit,
    page: @Composable (AppTab) -> Unit,
) {
    val focus = LocalFocusManager.current
    Box(Modifier.fillMaxSize()) {
        AnimatedContent(
            targetState = current,
            modifier = Modifier.fillMaxSize().clipToBounds(),
            transitionSpec = {
                val direction = if (targetState.ordinal > initialState.ordinal) 1 else -1
                slideInHorizontally(tween(310, easing = OpticalEnter)) { it * direction } togetherWith
                    slideOutHorizontally(tween(310, easing = OpticalEnter)) { -it * direction }
            },
            label = "home tabs",
        ) { tab ->
            // Camera draws its sky edge-to-edge and reserves the tab height itself.
            val bounds = Modifier.fillMaxSize().clipToBounds()
            if (tab == AppTab.Camera) Box(bounds) { page(tab) }
            else Box(bounds.paperSurface().systemBarsPadding().imePadding().padding(bottom = TabHeight)) {
                Box(Modifier.fillMaxSize().clipToBounds()) { page(tab) }
            }
        }
        if (!linking) {
            AppTabs(current, Modifier.align(Alignment.BottomCenter).systemBarsPadding().imePadding()) {
                focus.clearFocus(force = true)
                select(it)
            }
        }
    }
}

@Composable
private fun AppTabs(current: AppTab, modifier: Modifier = Modifier, select: (AppTab) -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().height(TabHeight)) {
        HorizontalDivider(color = c.outlineVariant.copy(alpha = .65f), thickness = .5.dp)
        Row(Modifier.fillMaxSize().selectableGroup()) {
            for (tab in AppTab.entries) {
                val active = tab == current
                val tint = if (active) c.onSurface else c.onSurfaceVariant.copy(alpha = .8f)
                Column(Modifier.weight(1f).fillMaxHeight().selectable(active, role = Role.Tab) {
                    if (!active) select(tab)
                }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(painterResource(tab.icon), null, Modifier.size(22.dp), tint = tint)
                    Text(stringResource(tab.title), Modifier.padding(top = 4.dp), color = tint,
                        style = type(11, 15, medium = active), maxLines = 1)
                }
            }
        }
    }
}
