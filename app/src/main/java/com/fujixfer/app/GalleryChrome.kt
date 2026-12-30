package com.fujixfer.app

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// The parts of the gallery around the grid of photos: the top (bar, error banner, filter chips, work bar) and the
// bottom (download strip, selection bar). The grid itself is still a ListView in activity_main.xml.

data class ChipUi(val label: String, val selected: Boolean)

data class GalleryTopUi(
    val cardCount: Int = 1,
    val cardFilter: Int = 0,
    val title: String = "",
    val info: String = "",
    /** Every shown file is selected: the select-all button turns into "deselect". */
    val allSelected: Boolean = false,
    /** Error while connected (a failed download, a lost connection); empty = no banner. */
    val banner: String = "",
    val dated: Boolean = false,
    val dateLabel: String = "",
    val chips: List<ChipUi> = emptyList(),
    val working: Boolean = false,
    val workLabel: String = "",
    val workCount: String = "",
    /** 0..1000 */
    val workProgress: Int = 0,
    val subtitle: String = "",
    /** The files come from the listing saved at the last connection, not from the camera (hollow dot). */
    val cached: Boolean = false,
    /** The card over the saved gallery: the camera being connected, or not connected; null = none. */
    val link: GalleryLink? = null,
)

/** "Collego la camera… 14 s" (counted from [startedAt], 0 = no counter) with its action ("Annulla", "Connetti"). */
data class GalleryLink(val title: String, val sub: String, val startedAt: Long, val action: String)

class GalleryTopActions(
    val onBack: () -> Unit,
    val onSelectAll: () -> Unit,
    val onBanner: () -> Unit,
    val onDate: () -> Unit,
    val onClearDate: () -> Unit,
    val onFilter: (Int) -> Unit,
    val onCard: (Int) -> Unit,
    val onLink: () -> Unit = {},
)

@Composable
fun GalleryTop(ui: GalleryTopUi, a: GalleryTopActions) {
    val c = MaterialTheme.colorScheme
    var slots by remember { mutableStateOf(false) }
    var filters by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(68.dp).padding(start = 18.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val home = stringResource(R.string.sky_home)
            Box(Modifier.weight(1f).height(48.dp).clickable(onClickLabel = home, onClick = a.onBack),
                contentAlignment = Alignment.CenterStart) {
                Text(ui.title, color = c.onSurface, style = type(21, 28, medium = true),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (ui.cardCount == 2) {
                Box {
                    val slot = ui.cardFilter
                    SkyButton(R.drawable.sky_slot, stringResource(R.string.sky_slot), slot != 0) { slots = true }
                    if (slot != 0) Box(Modifier.align(Alignment.BottomEnd).padding(2.dp).size(17.dp)
                        .background(c.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                        Text(slot.toString(), style = type(11, 14, medium = true), color = c.onPrimaryContainer)
                    }
                    DropdownMenu(shape = RoundedCornerShape(18.dp), containerColor = c.surfaceContainer,
                        expanded = slots, onDismissRequest = { slots = false }) {
                        for (i in 0..2) {
                            val title = if (i == 0) stringResource(R.string.sky_all) else stringResource(R.string.sky_card, i)
                            DropdownMenuItem(text = { Text(title) }, trailingIcon = {
                                if (i == slot) Icon(painterResource(R.drawable.ic_check), null, tint = c.primary)
                            }, onClick = { slots = false; if (i != slot) a.onCard(i) })
                        }
                    }
                }
            }
            Box {
                SkyButton(R.drawable.sky_filter, stringResource(R.string.sky_filter),
                    ui.chips.drop(1).any { it.selected }) { filters = true }
                DropdownMenu(shape = RoundedCornerShape(18.dp), containerColor = c.surfaceContainer,
                        expanded = filters, onDismissRequest = { filters = false }) {
                    ui.chips.forEachIndexed { i, chip ->
                        DropdownMenuItem(text = { Text(chip.label) }, trailingIcon = {
                            if (chip.selected) Icon(painterResource(R.drawable.ic_check), null, tint = c.primary)
                        }, onClick = { filters = false; a.onFilter(i) })
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(if (ui.allSelected) R.string.deselect_all else R.string.select_all)) },
                        trailingIcon = { Icon(painterResource(R.drawable.ic_select_all), null) },
                        onClick = { filters = false; a.onSelectAll() })
                }
            }
            SkyButton(R.drawable.sky_date, stringResource(R.string.filter_date), ui.dated, a.onDate)
        }
        if (ui.dated) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                FilterChip(ui.dateLabel, true, R.drawable.sky_date, R.drawable.ic_close, onClick = a.onDate,
                    onTrailing = a.onClearDate, trailingDescription = stringResource(R.string.filter_date_clear))
            }
        }
        // errors while connected
        if (ui.banner.isNotEmpty()) {
            Text(
                ui.banner,
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
                    .background(c.errorContainer).clickable(role = Role.Button, onClick = a.onBanner).padding(14.dp),
                color = c.onErrorContainer, style = type(14, 20),
            )
        }

        // over the saved gallery: the connection being made (or the way to make one)
        ui.link?.let { LinkCard(it, a.onLink) }

        // Show listing progress while the gallery fills.
        if (ui.working) {
            Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LightRing(Modifier.padding(end = 9.dp).size(18.dp), ui.workProgress / 1000f)
                    Text(ui.workLabel, Modifier.weight(1f), color = c.onSurfaceVariant, style = type(12, 16), maxLines = 1)
                    Text(ui.workCount, color = c.onSurfaceVariant, style = type(12, 16, medium = true))
                }
            }
        }

        if (ui.subtitle.isNotEmpty()) {
            Text(
                ui.subtitle, Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                color = c.onSurfaceVariant, style = type(12, 16),
            )
        }
    }
}

@Composable
private fun LinkCard(link: GalleryLink, onAction: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val now = tickingNow()
    Row(
        Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp).fillMaxWidth().height(64.dp)
            .clip(RoundedCornerShape(20.dp)).background(c.secondaryContainer).padding(start = 14.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (link.startedAt > 0) {
            LightRing(Modifier.size(32.dp))
        } else {
            Icon(painterResource(R.drawable.ic_wifi_off), null, Modifier.size(24.dp), tint = c.onSecondaryContainer)
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            val secs = if (link.startedAt > 0) " " + seconds((now - link.startedAt).coerceAtLeast(0)) else ""
            Text(link.title + secs, color = c.onSecondaryContainer, style = type(14, 20, medium = true), maxLines = 1)
            Text(link.sub, color = c.onSecondaryContainer, style = type(12, 16), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        FujiButton(link.action, onAction, kind = ButtonKind.Text, height = 48.dp)
    }
}

/**
 * Filter chip: outlined with 10 dp corners, or a tonal pill when on. [leading] is the icon before the text, [trailing] the one
 * after it; with [onTrailing] the trailing icon is its own button (the x of a set filter), the rest of the chip
 * still opens the filter.
 */
@Composable
internal fun FilterChip(
    label: String, selected: Boolean, leading: Int?, trailing: Int?, onClick: () -> Unit,
    onTrailing: (() -> Unit)? = null, trailingDescription: String? = null,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(24.dp)
    val content = if (selected) c.onSecondaryContainer else c.onSurfaceVariant
    Row(
        Modifier.height(40.dp).clip(shape).background(if (selected) c.primaryContainer else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = if (leading != null && selected && trailing == null) 8.dp else 16.dp, end = if (onTrailing != null) 0.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            Icon(painterResource(leading), null, Modifier.size(18.dp), tint = content)
            Box(Modifier.width(6.dp))
        }
        Text(label, color = content, style = type(14, 20, medium = true), maxLines = 1)
        if (trailing != null) {
            if (onTrailing != null) {
                Box(
                    Modifier.fillMaxHeight().width(40.dp).clickable(role = Role.Button, onClick = onTrailing),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(trailing), trailingDescription, Modifier.size(18.dp), tint = content)
                }
            } else {
                Box(Modifier.width(6.dp))
                Icon(painterResource(trailing), null, Modifier.size(18.dp), tint = content)
            }
        }
    }
}

// ------------------------------------------------------------------ bottom

data class GalleryBottomUi(
    /** Downloads run while the gallery is shown: a strip brings back the download screen. */
    val strip: Boolean = false,
    val stripPercent: Int = 0,
    val stripTitle: String = "",
    val stripSub: String = "",
    val selTitle: String = "",
    val selInfo: String = "",
    val canDownload: Boolean = false,
    val canDelete: Boolean = false,
    /** A tip above the selection bar ("Tieni premuto e trascina…"), empty = none. */
    val hint: String = "",
    /** The camera is not there yet: "Scarica" queues the files for when it is (clock instead of the arrow). */
    val later: Boolean = false,
)

@Composable
fun GalleryBottom(
    ui: GalleryBottomUi, onStrip: () -> Unit, onDownload: () -> Unit,
    onDelete: () -> Unit, onClear: () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        if (ui.strip) {
            Row(
                Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp).fillMaxWidth().height(64.dp)
                    .glass(RoundedCornerShape(28.dp), Glass.Panel)
                    .clickable(role = Role.Button, onClick = onStrip).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                    LightRing(Modifier.size(36.dp), ui.stripPercent / 100f)
                    Text(ui.stripPercent.toString(), color = c.onPrimaryContainer, style = type(10, 12, medium = true))
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(ui.stripTitle, color = c.onPrimaryContainer, style = type(14, 20, medium = true), maxLines = 1)
                    Text(ui.stripSub, color = c.onPrimaryContainer, style = type(12, 16), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(stringResource(R.string.open), Modifier.padding(start = 8.dp), color = c.onPrimaryContainer, style = type(14, 20, medium = true))
            }
        }

        if (ui.canDownload) {
            // Both ends are semicircles. The equal inset keeps the two right arcs concentric.
            val shape = CircleShape
            val inset = 10.dp
            Row(Modifier.padding(horizontal = 12.dp, vertical = 14.dp).fillMaxWidth()
                .height(IntrinsicSize.Min).shadow(10.dp, shape).glass(shape, Glass.Panel)
                .padding(start = 4.dp, end = inset, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                GlassIconButton(onClick = onClear) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.clear_selection), tint = c.onSurface)
                }
                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(ui.selTitle, color = c.onSurface, style = type(15, 20, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(ui.selInfo, color = c.onSurfaceVariant, style = type(12, 18), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (ui.canDelete) {
                    GlassIconButton(onClick = onDelete) {
                        Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.camera_delete), tint = c.error)
                    }
                }
                FujiButton(stringResource(if (ui.later) R.string.tile_queue else R.string.download_title), onDownload,
                    modifier = Modifier.fillMaxHeight().padding(vertical = 2.dp), kind = ButtonKind.Filled,
                    enabled = ui.canDownload, height = 44.dp, shape = shape, compact = true,
                    icon = if (ui.later) R.drawable.ic_clock else R.drawable.ic_download)
            }
        }
    }
}
