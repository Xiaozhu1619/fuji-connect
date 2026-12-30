package com.fujixfer.app

import androidx.compose.ui.res.stringResource
import android.app.Dialog
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

// The parts of the full-size viewer that are not the picture: the top bar and the "original on its way" panel.
// The viewer is still a Dialog with the pager, the zoomable picture, the video and the film strip as Views.

/**
 * A Compose view inside a Dialog needs the lifecycle and the saved-state owners on the dialog's window, which only an
 * Activity's window has by itself. Call it after setContentView, before show.
 */
fun Dialog.composeOwners(owner: ComponentActivity) {
    val decor = window?.decorView ?: return
    decor.setViewTreeLifecycleOwner(owner)
    decor.setViewTreeSavedStateRegistryOwner(owner)
}

data class ViewerTopUi(
    val name: String = "",
    /** "3 di 20 · 4 nov 2026", or what the picture on screen is. */
    val note: String = "",
    /** Shown over a quick preview: the full photo from the camera. */
    val hd: Boolean = false,
    val hdLoading: Boolean = false,
    /** The file on screen is chosen for the download. */
    val selected: Boolean = false,
)

@Composable
internal fun PhotoMark(chosen: Boolean, modifier: Modifier, small: Boolean = true) {
    // Selection is a crisp white square; "already on phone" is just a small white check.
    if (chosen) {
        Box(
            modifier.size(if (small) 18.dp else 20.dp).clip(RoundedCornerShape(2.dp)).background(Color.White),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.ic_check), stringResource(R.string.cd_selected_tap),
                Modifier.size(if (small) 12.dp else 14.dp), tint = Color(0xFF111110))
        }
    } else {
        Icon(painterResource(R.drawable.ic_downloaded), stringResource(R.string.already_downloaded),
            modifier.size(if (small) 14.dp else 16.dp), tint = Color.White)
    }
}

@Composable
fun ViewerBar(ui: ViewerTopUi, hdProgress: Int, onBack: () -> Unit, onHd: () -> Unit, onSelect: () -> Unit, onInfo: () -> Unit) {
    val originalCd = stringResource(R.string.cd_original)
    val detailsCd = stringResource(R.string.details)
    val selectCd = stringResource(if (ui.selected) R.string.cd_selected_tap else R.string.cd_select_download)
    val box = RoundedCornerShape(5.dp)
    Row(
        Modifier.fillMaxWidth().height(60.dp).background(Color(0x66000000)).padding(start = 4.dp, end = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), Modifier.size(22.dp), tint = Color.White)
        }
        Column(Modifier.weight(1f).padding(start = 2.dp)) {
            Text(ui.name, color = Color.White, style = type(16, 22, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(ui.note, color = Color(0xFFB9B4AA), style = type(11, 16), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (ui.hd || ui.hdLoading) {
            Box(Modifier.padding(end = 2.dp).size(38.dp)
                .clickable(enabled = ui.hd, role = Role.Button, onClick = onHd)
                .semantics { contentDescription = originalCd }, contentAlignment = Alignment.Center) {
                if (ui.hdLoading) LightRing(Modifier.size(30.dp), hdProgress.takeIf { it > 0 }?.div(1000f), light = false)
                else Text("HD", color = Color.White, style = type(11, 14, medium = true))
            }
        }
        Box(Modifier.size(38.dp)
            .clickable(role = Role.Button, onClick = onSelect)
            .semantics { contentDescription = selectCd },
            contentAlignment = Alignment.Center) {
            Icon(painterResource(if (ui.selected) R.drawable.ic_check else R.drawable.ic_select_all),
                null, Modifier.size(19.dp), tint = Color.White)
        }
        Box(Modifier.size(38.dp)
            .clickable(role = Role.Button, onClick = onInfo)
            .semantics { contentDescription = detailsCd }, contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.ic_info), null, Modifier.size(19.dp), tint = Color.White)
        }
    }
}

data class ViewerLoadUi(
    val status: String = "",
    val progressVisible: Boolean = true,
    /** 0..1000 */
    val progress: Int = 0,
    val bytes: String = "",
    /** A video the phone could not play: what it is ("È un video H.265, 3840 × 2160") and why; "" = no error. */
    val videoWhat: String = "",
    val videoWhy: String = "",
    /** The video is not on the phone yet: the error panel offers "Scarica il video". */
    val videoCanDownload: Boolean = false,
)

/**
 * What is on its way over the picture (preview or original): a compact pill as wide as its text, with a thin wavy
 * bar and the bytes so far only when there are some; the bar gives it a steady width so it does not jump as it fills.
 */
@Composable
fun ViewerLoading(ui: ViewerLoadUi) {
    val c = MaterialTheme.colorScheme
    val bar = ui.progressVisible || ui.status == stringResource(R.string.vw_preparing) ||
        ui.status == stringResource(R.string.vw_opening)
    val shape = RoundedCornerShape(8.dp)
    Column(
        Modifier.widthIn(min = if (bar) 220.dp else 0.dp, max = 360.dp).clip(shape).background(Color(0xB3000000))
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(ui.status, color = Color.White, textAlign = TextAlign.Center, style = type(13, 19, medium = true))
        if (bar) {
            LightRing(Modifier.padding(top = 8.dp).size(26.dp), ui.progress.takeIf { bar && ui.progressVisible && it > 0 }?.div(1000f), light = false)
        }
        if (ui.bytes.isNotEmpty()) {
            Text(ui.bytes, Modifier.padding(top = 6.dp), color = Color(0xFFB9B4AA), style = type(11, 15))
        }
    }
}
