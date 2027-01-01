package com.fujixfer.app

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// Screens the design added under "Schermate che mancavano": settings, first-run permissions, battery, the empty
// gallery, the low-storage dialog before a download, and the panel of a video the phone cannot play.

/** The top bar of a full screen: back arrow and title. */
@Composable
internal fun ScreenBar(title: String, onBack: (() -> Unit)? = null) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) GlassIconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), Modifier.size(22.dp), tint = c.onSurface)
        }
        if (title.isNotEmpty()) Text(title, Modifier.padding(start = if (onBack == null) 14.dp else 2.dp), color = c.onSurface, style = type(20, 28, medium = true))
    }
}

/** Corners of row [i] of [n] in a joined group: wide outside, [inner] between rows. */
internal fun groupShape(i: Int, n: Int, outer: Dp = 18.dp, inner: Dp = 0.dp): RoundedCornerShape = when {
    n == 1 -> RoundedCornerShape(outer)
    i == 0 -> RoundedCornerShape(topStart = outer, topEnd = outer, bottomStart = inner, bottomEnd = inner)
    i == n - 1 -> RoundedCornerShape(topStart = inner, topEnd = inner, bottomStart = outer, bottomEnd = outer)
    else -> RoundedCornerShape(inner)
}

/** The 88 dp circle at the top of the setup screens. */
@Composable
private fun BigCircle(icon: Int, container: Color, content: Color, size: Dp = 68.dp) {
    Box(Modifier.size(size).clip(CircleShape).border(1.dp, MaterialTheme.colorScheme.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), null, Modifier.size(size * 0.40f), tint = MaterialTheme.colorScheme.onSurface)
    }
}

// ------------------------------------------------------------------ settings

/** One row of the settings: what it does on the right ([nav] arrow, a switch, or a small button). */
class SettingRow(
    val icon: Int,
    val title: String,
    val sub: String = "",
    val onClick: (() -> Unit)? = null,
    /** Non-null: a switch in this state. */
    val switch: Boolean? = null,
    val onSwitch: (Boolean) -> Unit = {},
    /** A small tonal button ("Svuota", "Dimentica") instead of the arrow. */
    val button: String = "",
    val onButton: () -> Unit = {},
    val enabled: Boolean = true,
)

class SettingGroup(val title: String, val rows: List<SettingRow>)

/** "Settings": flat hairline groups on paper, no rounded cards. */
@Composable
fun SettingsScreen(groups: List<SettingGroup>) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        ScreenBar(stringResource(R.string.cd_settings))
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            groups.forEach { g ->
                Column(Modifier.animateContentSize(tween(320, easing = CubicBezierEasing(.22f, 1f, .36f, 1f)))) {
                    Text(g.title, Modifier.padding(start = 2.dp, bottom = 5.dp), color = c.onSurfaceVariant, style = type(11, 16, medium = true))
                    g.rows.forEachIndexed { i, r ->
                        if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))
                        SettingsRowView(r, RoundedCornerShape(0.dp))
                    }
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))
                }
            }
        }
    }
}

@Composable
private fun SettingsRowView(r: SettingRow, shape: RoundedCornerShape) {
    val c = MaterialTheme.colorScheme
    val click: (() -> Unit)? = when {
        !r.enabled -> null
        r.switch != null -> { { r.onSwitch(!r.switch) } }
        else -> r.onClick
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 58.dp)
            .then(if (click != null) Modifier.clickable(role = if (r.switch != null) Role.Switch else Role.Button, onClick = click) else Modifier)
            .padding(start = 2.dp, top = 8.dp, end = 2.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingLineIcon(r.icon, if (r.enabled) c.onSurface else c.outline)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Text(r.title, color = if (r.enabled) c.onSurface else c.onSurfaceVariant, style = type(15, 21, medium = true))
            if (r.sub.isNotEmpty()) Text(r.sub, color = c.onSurfaceVariant, style = type(11, 16))
        }
        when {
            r.switch != null -> GlassSwitch(r.switch, r.onSwitch, enabled = r.enabled)
            r.button.isNotEmpty() -> FujiButton(r.button, r.onButton, kind = ButtonKind.Text, enabled = r.enabled, height = 34.dp, compact = true)
            r.onClick != null -> Icon(painterResource(R.drawable.ic_chevron_right), null, Modifier.size(16.dp), tint = c.onSurfaceVariant)
        }
    }
}

// ------------------------------------------------------------------ permissions (first start)

@Composable
fun PermissionsScreen(
    near: Boolean?, notif: Boolean?, location: Boolean, photos: Boolean, limited: Boolean,
    onNear: () -> Unit, onLocation: () -> Unit, onPhotos: () -> Unit, onNotif: () -> Unit,
    onContinue: () -> Unit, onSkip: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 22.dp, top = 54.dp, end = 22.dp),
        ) {
            Text(stringResource(R.string.perm_overline), color = c.error, style = type(11, 16, medium = true))
            Text(
                stringResource(R.string.perm_title), Modifier.padding(top = 6.dp, end = 4.dp),
                color = c.onSurface, style = type(27, 36, medium = true),
            )
            Text(
                stringResource(R.string.perm_body),
                Modifier.padding(top = 8.dp), color = c.onSurfaceVariant, style = type(13, 21),
            )
            Row(
                Modifier.padding(top = 22.dp).fillMaxWidth().padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_camera), null, Modifier.size(22.dp), tint = c.onSurface)
                Column(Modifier.padding(start = 13.dp)) {
                    Text(stringResource(R.string.perm_card_title), color = c.onSurface, style = type(14, 20, medium = true))
                    Text(stringResource(R.string.perm_card_sub), color = c.onSurfaceVariant, style = type(11, 17))
                }
            }
            Column(Modifier.padding(top = 18.dp)) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                if (near != null) PermissionRow(
                    R.drawable.ic_bluetooth, stringResource(R.string.perm_near),
                    stringResource(R.string.perm_near_sub), near, onNear,
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                PermissionRow(
                    R.drawable.ic_map, stringResource(R.string.perm_location),
                    stringResource(R.string.perm_location_sub), location, onLocation,
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                PermissionRow(
                    R.drawable.ic_photos, stringResource(R.string.perm_photos),
                    stringResource(if (limited) R.string.perm_limited else R.string.perm_photos_sub), photos, onPhotos,
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                if (notif != null) PermissionRow(
                    R.drawable.ic_bell, stringResource(R.string.perm_notif), stringResource(R.string.perm_notif_sub),
                    notif, onNotif,
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
            }
            Text(
                stringResource(R.string.perm_notif_note),
                Modifier.padding(start = 2.dp, top = 12.dp), color = c.onSurfaceVariant, style = type(11, 17),
            )
        }
        Column(
            Modifier.fillMaxWidth().padding(start = 20.dp, top = 8.dp, end = 20.dp, bottom = 18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FujiButton(
                stringResource(R.string.perm_continue), onContinue, Modifier.fillMaxWidth(),
                kind = ButtonKind.Filled, height = 52.dp,
            )
            Box(Modifier.padding(top = 4.dp)) {
                GlassTextButton(onClick = onSkip) { Text(stringResource(R.string.perm_skip), color = c.onSurfaceVariant) }
            }
        }
    }
}

@Composable
private fun PermissionRow(
    icon: Int, title: String, sub: String, granted: Boolean, onAsk: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val description = stringResource(if (granted) R.string.perm_cd_granted else R.string.perm_cd_ask, title)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = c.onSurface)
        Column(Modifier.weight(1f).padding(start = 14.dp, end = 8.dp)) {
            Text(title, color = c.onSurface, style = type(14, 20, medium = true))
            Text(sub, color = c.onSurfaceVariant, style = type(11, 17))
        }
        if (granted) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(painterResource(R.drawable.ic_check), null, Modifier.size(14.dp), tint = c.onSurfaceVariant)
                Text(stringResource(R.string.allowed), Modifier.padding(start = 4.dp), color = c.onSurfaceVariant, style = type(12, 17))
            }
        } else {
            val shape = RoundedCornerShape(5.dp)
            Box(
                Modifier.height(32.dp).clip(shape).border(1.dp, c.outlineVariant, shape)
                    .clickable(role = Role.Button, onClick = onAsk).padding(horizontal = 12.dp)
                    .semantics { contentDescription = description },
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.allow), color = c.onSurface, style = type(12, 17, medium = true))
            }
        }
    }
}

// ------------------------------------------------------------------ battery

/** stringResource(R.string.battery_title): the battery exemption, explained before Android's own dialog. */
@Composable
fun BatteryScreen(onAllow: () -> Unit, onLater: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        ScreenBar("", onLater)
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
            Box(Modifier.padding(start = 4.dp)) { BigCircle(R.drawable.ic_battery, c.tertiaryContainer, c.onTertiaryContainer) }
            Text(
                stringResource(R.string.battery_title), Modifier.padding(start = 4.dp, top = 20.dp, end = 4.dp, bottom = 8.dp),
                color = c.onSurface, style = type(26, 34, medium = true),
            )
            Text(
                stringResource(R.string.battery_body),
                Modifier.padding(horizontal = 4.dp), color = c.onSurfaceVariant, style = type(16, 24),
            )
            Column(
                Modifier.padding(top = 18.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp)).padding(horizontal = 12.dp, vertical = 4.dp),
            ) {
                BatteryPoint(R.drawable.ic_check, stringResource(R.string.battery_p1), stringResource(R.string.battery_p1_sub))
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))
                BatteryPoint(R.drawable.ic_clock, stringResource(R.string.battery_p2), stringResource(R.string.battery_p2_sub))
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))
                BatteryPoint(R.drawable.ic_settings, stringResource(R.string.battery_p3), stringResource(R.string.battery_p3_sub))
            }
            Row(
                Modifier.padding(top = 10.dp, bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp)).padding(horizontal = 14.dp, vertical = 11.dp),
            ) {
                Icon(painterResource(R.drawable.ic_info), null, Modifier.padding(top = 1.dp).size(18.dp), tint = c.onSurfaceVariant)
                Text(
                    buildAnnotatedString {
                        append(stringResource(R.string.battery_oppo_before))
                        withStyle(SpanStyle(fontWeight = FontWeight.Medium, color = c.onSurface)) {
                            append(stringResource(R.string.battery_oppo_path))
                        }
                        append(".")
                    },
                    Modifier.padding(start = 10.dp), color = c.onSurfaceVariant, style = type(12, 19),
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(start = 16.dp, top = 12.dp, end = 16.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            FujiButton(stringResource(R.string.allow), onAllow, Modifier.fillMaxWidth(), kind = ButtonKind.Filled, height = 56.dp)
            FujiButton(stringResource(R.string.not_now), onLater, Modifier.padding(top = 4.dp).fillMaxWidth(), kind = ButtonKind.Text)
            Text(stringResource(R.string.android_confirms), color = c.onSurfaceVariant, style = type(13, 18))
        }
    }
}

@Composable
private fun BatteryPoint(icon: Int, title: String, sub: String) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(18.dp), tint = c.onSurface)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, color = c.onSurface, style = type(13, 20, medium = true))
            Text(sub, color = c.onSurfaceVariant, style = type(11, 17))
        }
    }
}

// ------------------------------------------------------------------ empty gallery

/**
 * Nothing to show in the gallery: every file is on the phone already ([cardEmpty] false: stringResource(R.string.show_all_photos)),
 * or the card holds nothing.
 */
@Composable
fun EmptyGallery(cardEmpty: Boolean, count: Int, onShowAll: () -> Unit, onDisconnect: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 32.dp, top = 48.dp, end = 32.dp, bottom = 64.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        BigCircle(if (cardEmpty) R.drawable.ic_sd_card else R.drawable.ic_photos_done, c.outlineVariant, c.onSurface, 72.dp)
        Text(
            if (cardEmpty) stringResource(R.string.empty_card) else stringResource(R.string.empty_nothing_new), Modifier.padding(top = 8.dp),
            color = c.onSurface, textAlign = TextAlign.Center, style = type(20, 28, medium = true),
        )
        Text(
            if (cardEmpty) stringResource(R.string.empty_card_body)
            else pluralStringResource(R.plurals.empty_nothing_new_body, count, java.text.NumberFormat.getIntegerInstance().format(count)),
            color = c.onSurfaceVariant, textAlign = TextAlign.Center, style = type(13, 21),
        )
        Column(Modifier.padding(top = 12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!cardEmpty) FujiButton(stringResource(R.string.show_all_photos), onShowAll, Modifier.fillMaxWidth(), kind = ButtonKind.Filled, height = 50.dp)
            FujiButton(stringResource(R.string.disconnect_short), onDisconnect, Modifier.fillMaxWidth(), kind = ButtonKind.Text, height = 42.dp)
        }
    }
}

// ------------------------------------------------------------------ low storage

/** Before a download that does not fit on the phone ([fitCount] files of the batch would, [fitSize] in all). */
class LowStorageInfo(val need: String, val free: String, val fitCount: Int, val fitSize: String, val fitHandles: LongArray)

@Composable
fun LowStorageDialog(info: LowStorageInfo, onFirst: () -> Unit, onFree: () -> Unit, onCancel: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val lowTitle = stringResource(R.string.low_title)
    Box(
        Modifier.fillMaxSize().background(Color(0x80000000)).clickable(onClick = onCancel, indication = null,
            interactionSource = androidx.compose.runtime.remember { androidx.compose.foundation.interaction.MutableInteractionSource() }),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(16.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.background)
                .border(1.dp, c.outlineVariant, RoundedCornerShape(12.dp))
                .clickable(enabled = false) {}.padding(start = 18.dp, top = 20.dp, end = 18.dp, bottom = 14.dp)
                .semantics { contentDescription = lowTitle },
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BigCircle(R.drawable.ic_phone, c.outlineVariant, c.onSurface, 44.dp)
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(stringResource(R.string.low_title), color = c.onSurface, style = type(19, 26, medium = true))
                Text(
                    stringResource(R.string.low_body, info.need, info.free),
                    color = c.onSurfaceVariant, style = type(12, 19),
                )
            }
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (info.fitCount > 0) {
                    DialogChoice(
                        pluralStringResource(R.plurals.low_first, info.fitCount, info.fitCount, info.fitSize),
                        c.inverseSurface, c.inverseOnSurface, onFirst,
                    )
                }
                DialogChoice(stringResource(R.string.low_free), c.secondaryContainer, c.onSecondaryContainer, onFree)
                DialogChoice(stringResource(R.string.low_cancel), Color.Transparent, c.primary, onCancel)
            }
            Text(
                stringResource(R.string.low_note), Modifier.fillMaxWidth(),
                color = c.onSurfaceVariant, textAlign = TextAlign.Center, style = type(13, 18),
            )
        }
    }
}

@Composable
private fun DialogChoice(text: String, bg: Color, fg: Color, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Box(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(shape)
            .background(bg).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = fg, textAlign = TextAlign.Center, style = type(13, 19, medium = true))
    }
}

// ------------------------------------------------------------------ video the phone cannot play

/** stringResource(R.string.video_title): what the video is, why it does not play, and the two ways on. */
@Composable
fun VideoErrorPanel(what: String, why: String, onRetry: () -> Unit, onDownload: (() -> Unit)?) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp))
            .padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 14.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row {
            Box(Modifier.size(34.dp).clip(CircleShape).border(1.dp, c.outlineVariant, CircleShape), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_play), null, Modifier.size(17.dp), tint = c.onSurface)
            }
            Column(Modifier.padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(stringResource(R.string.video_title), color = c.onSurface, style = type(16, 22, medium = true))
                Text(what, color = c.onSurfaceVariant, style = type(12, 18))
            }
        }
        Text(why, Modifier.padding(horizontal = 2.dp), color = c.onSurfaceVariant, style = type(12, 18))
        Row(Modifier.padding(top = 2.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GroupButton(
                stringResource(R.string.video_retry), container = Color.Transparent, content = c.onSurface,
                onClick = onRetry, modifier = Modifier.weight(1f).border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp)), height = 46.dp, textSize = 13,
            )
            if (onDownload != null) {
                GroupButton(
                    stringResource(R.string.video_download), container = c.primary, content = c.onPrimary,
                    onClick = onDownload, modifier = Modifier.weight(1f), icon = R.drawable.ic_download, height = 46.dp, textSize = 13,
                )
            }
        }
    }
}

// ------------------------------------------------------------------ save folder

/**
 * "Cartella di salvataggio": one path for all files or, with "Cartelle separate per tipo", one for photos, RAW
 * and videos. Each path is edited in place (top-level folder as chips, subfolder as text) and saved at once.
 */
@Composable
fun SaveFolderScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    var split by remember { mutableStateOf(SaveFolder.isSplit(ctx)) }
    val kinds = if (split) {
        listOf(
            Triple(SaveFolder.Kind.PHOTO, R.drawable.ic_photos, stringResource(R.string.folder_photo)),
            Triple(SaveFolder.Kind.RAW, R.drawable.ic_camera, stringResource(R.string.folder_raw)),
            Triple(SaveFolder.Kind.VIDEO, R.drawable.ic_play, stringResource(R.string.folder_video)),
        )
    } else {
        listOf(Triple(SaveFolder.Kind.ALL, R.drawable.ic_folder, stringResource(R.string.folder_all)))
    }
    Column(Modifier.fillMaxSize()) {
        ScreenBar(stringResource(R.string.set_folder), onBack)
        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SettingsRowView(
                SettingRow(
                    R.drawable.ic_folder, stringResource(R.string.folder_split_title), stringResource(R.string.folder_split_sub),
                    switch = split, onSwitch = {
                        SaveFolder.setSplit(ctx, it)
                        split = it
                    },
                ),
                groupShape(0, 1),
            )
            Column(Modifier.animateContentSize(tween(320, easing = CubicBezierEasing(.22f, 1f, .36f, 1f)))) {
                Text(
                    stringResource(if (split) R.string.folder_group_kind else R.string.folder_group_all),
                    Modifier.padding(start = 2.dp, bottom = 4.dp), color = c.onSurfaceVariant, style = type(11, 16, medium = true),
                )
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                kinds.forEachIndexed { i, (kind, icon, title) ->
                    // keyed by kind and switch: turning the switch on may have just filled the three paths
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))
                    key(kind, split) { PathCard(kind, icon, title, groupShape(i, kinds.size)) }
                }
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
            }
            Text(stringResource(R.string.folder_note), Modifier.padding(horizontal = 2.dp), color = c.onSurfaceVariant, style = type(11, 17))
        }
    }
}

/** One path: icon, kind and the resulting folder; the top-level folders it may use; the subfolder. */
@Composable
private fun PathCard(kind: SaveFolder.Kind, icon: Int, title: String, shape: RoundedCornerShape) {
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    val start = remember { SaveFolder.path(ctx, kind) }
    var base by remember { mutableStateOf(start.base) }
    var name by remember { mutableStateOf(start.name) }
    val save = { SaveFolder.setPath(ctx, kind, SaveFolder.Path(base, name)) }
    val order = listOf(SaveFolder.PICTURES, SaveFolder.DCIM, SaveFolder.MOVIES, SaveFolder.DOWNLOAD)
    val bases = SaveFolder.bases(kind).sortedBy { order.indexOf(it) }
    Column(
        Modifier.fillMaxWidth().padding(start = 2.dp, top = 12.dp, end = 2.dp, bottom = 14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(34.dp).clip(RoundedCornerShape(6.dp)).border(1.dp, c.outlineVariant, RoundedCornerShape(6.dp)), contentAlignment = Alignment.Center) {
                Icon(painterResource(icon), null, Modifier.size(17.dp), tint = c.onSurface)
            }
            Column(Modifier.weight(1f).padding(start = 11.dp)) {
                Text(title, color = c.onSurface, style = type(14, 20, medium = true))
                Text(SaveFolder.Path(base, SaveFolder.clean(name)).toString(), color = c.onSurfaceVariant, style = type(11, 17))
            }
        }
        Text(
            stringResource(R.string.folder_base), Modifier.padding(start = 2.dp, top = 12.dp, bottom = 6.dp),
            color = c.onSurfaceVariant, style = type(11, 16),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            bases.forEach { b ->
                KindChip(b, base == b) {
                    base = b
                    save()
                }
            }
        }
        Text(
            stringResource(R.string.folder_name), Modifier.padding(start = 2.dp, top = 12.dp, bottom = 5.dp),
            color = c.onSurfaceVariant, style = type(11, 16),
        )
        FujiField(
            value = name,
            onValueChange = {
                name = it
                save()
            },
            hint = stringResource(R.string.folder_name),
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
