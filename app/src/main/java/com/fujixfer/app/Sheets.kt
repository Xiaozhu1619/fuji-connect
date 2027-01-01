package com.fujixfer.app

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

// ------------------------------------------------------------------ stringResource(R.string.cancel_dl_title)

/**
 * What cancelling would do (design "Download · cosa succede se annulli"). [doneFiles]/[doneSize]: already on the
 * phone. [current]/[currentPercent]: the file on its way; its bytes stay and the next download resumes from
 * there. [queued]: files of the batch not started.
 */
class CancelInfo(
    val doneFiles: Int, val doneSize: String, val current: String, val currentPercent: Int,
    val currentSize: String, val queued: Int,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CancelSheet(info: CancelInfo, onKeep: () -> Unit, onCancel: () -> Unit, onFinishCurrent: () -> Unit) {
    val c = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onKeep, containerColor = c.surfaceContainer, contentColor = c.onSurface,
        scrimColor = Color.Black.copy(alpha = 0.32f),
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        dragHandle = null,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, bottom = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.cancel_dl_title), color = c.onSurface, style = type(20, 28, medium = true))
            val rows = ArrayList<Triple<String, String, OutcomeKind>>()
            if (info.doneFiles > 0) rows.add(Triple(
                pluralStringResource(R.plurals.cancel_kept, info.doneFiles, info.doneFiles),
                stringResource(R.string.cancel_kept_sub, info.doneSize), OutcomeKind.Kept,
            ))
            if (info.current.isNotEmpty()) rows.add(Triple(
                stringResource(R.string.cancel_stops, info.current, info.currentPercent),
                stringResource(R.string.cancel_stops_sub, info.currentSize), OutcomeKind.Stopped,
            ))
            if (info.queued > 0) rows.add(Triple(
                pluralStringResource(R.plurals.cancel_skipped, info.queued, info.queued),
                stringResource(R.string.cancel_skipped_sub), OutcomeKind.Skipped,
            ))
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp)),
            ) {
                rows.forEachIndexed { i, (title, sub, kind) ->
                    if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                    OutcomeRow(title, sub, kind)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GroupButton(
                    stringResource(R.string.continue_), container = c.primary, content = c.onPrimary,
                    onClick = onKeep, modifier = Modifier.weight(1f), height = 50.dp, textSize = 14,
                )
                GroupButton(
                    stringResource(R.string.cancel_dl), container = Color.Transparent, content = c.error,
                    onClick = onCancel, modifier = Modifier.weight(1f).border(1.dp, c.error.copy(alpha = .45f), RoundedCornerShape(8.dp)),
                    height = 50.dp, textSize = 14,
                )
            }
            if (info.current.isNotEmpty() && info.queued > 0) {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    FujiButton(
                        stringResource(R.string.finish_then_stop, info.current), onFinishCurrent,
                        kind = ButtonKind.Text, height = 40.dp,
                    )
                }
            }
        }
    }
}

private enum class OutcomeKind { Kept, Stopped, Skipped }

@Composable
private fun OutcomeRow(title: String, sub: String, kind: OutcomeKind) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            when (kind) {
                OutcomeKind.Kept -> Icon(painterResource(R.drawable.ic_check), null, Modifier.size(18.dp), tint = c.onSurface)
                OutcomeKind.Stopped -> Icon(painterResource(R.drawable.ic_retry), null, Modifier.size(17.dp), tint = c.onSurfaceVariant)
                OutcomeKind.Skipped -> Icon(painterResource(R.drawable.ic_minus), null, Modifier.size(16.dp), tint = c.onSurfaceVariant)
            }
        }
        Column(Modifier.padding(start = 10.dp)) {
            Text(title, color = c.onSurface, style = type(14, 20, medium = true))
            Text(sub, color = c.onSurfaceVariant, style = type(12, 17))
        }
    }
}

// ------------------------------------------------------------------ "Scollegare la X-T5?"

class DisconnectInfo(val camera: String, val since: String, val usb: Boolean)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DisconnectSheet(info: DisconnectInfo, onStay: () -> Unit, onDisconnect: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var closing by remember { mutableStateOf(false) }
    // Every action lets the sheet slide down to its hidden position before the dialog is removed.
    fun dismiss(after: () -> Unit) {
        if (closing) return
        closing = true
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                after()
            }
        }
    }
    ModalBottomSheet(
        onDismissRequest = { dismiss(onStay) },
        sheetState = sheetState,
        containerColor = c.surfaceContainer, contentColor = c.onSurface,
        scrimColor = Color.Black.copy(alpha = .28f),
        shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp),
        dragHandle = null,
    ) {
        val model = DisplayNames.galleryModel(info.camera).takeUnless { it == "FUJIFILM" } ?: info.camera
        Column(Modifier.fillMaxWidth().padding(start = 22.dp, end = 22.dp, top = 12.dp, bottom = 22.dp)) {
            Box(Modifier.align(Alignment.CenterHorizontally).width(36.dp).height(4.dp)
                .background(c.outlineVariant, CircleShape))
            Row(Modifier.padding(top = 22.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(46.dp).background(c.surfaceContainerHigh, CircleShape),
                    contentAlignment = Alignment.Center) {
                    Icon(painterResource(if (info.usb) R.drawable.ic_usb else R.drawable.ic_wifi),
                        null, Modifier.size(23.dp), tint = c.onSurface)
                }
                Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.disconnect_title, model), style = type(19, 26, medium = true))
                    Text(info.since, color = c.onSurfaceVariant, style = type(12, 18))
                }
            }
            Column(Modifier.fillMaxWidth().background(c.surfaceContainerHigh, RoundedCornerShape(14.dp))
                .padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(stringResource(if (info.usb) R.string.disc_usb else R.string.disc_wifi),
                    color = c.onSurface, style = type(14, 21))
                Text(stringResource(R.string.disc_again), color = c.onSurfaceVariant, style = type(13, 20))
            }
            Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                FujiButton(stringResource(R.string.disconnect_short), { dismiss(onDisconnect) }, Modifier.weight(1f),
                    ButtonKind.Outlined, height = 48.dp, contentColor = c.error, shape = RoundedCornerShape(14.dp))
                FujiButton(stringResource(R.string.stay_connected), { dismiss(onStay) }, Modifier.weight(1f),
                    ButtonKind.Filled, height = 48.dp, shape = RoundedCornerShape(14.dp))
            }
        }
    }
}

// ------------------------------------------------------------------ screen on, light at the minimum

/**
 * Over everything while a download runs with "Tieni lo schermo acceso" (design "Download · schermo acceso, luce
 * bassa"): almost black, the progress in dim green; the window's brightness is lowered by the activity. A tap
 * anywhere brings the normal screen back.
 */
@Composable
fun DimScreen(ui: DownloadUi, onWake: () -> Unit) {
    val dimText = Color(0xFFA6A096)
    val dimInk = Color(0xFFF2EFE8)
    val dimFaint = Color(0xFF777269)
    val pct = if (ui.currentTotal > 0) (ui.currentDone * 100 / ui.currentTotal).toInt().coerceIn(0, 100) else 0
    val name = ui.batch.getOrNull(ui.batchIndex - 1)?.filename ?: ""
    Box(
        Modifier.fillMaxSize().background(Color(0xFF080808))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, role = Role.Button, onClick = onWake),
    ) {
        Row(
            Modifier.align(Alignment.TopCenter).padding(top = 28.dp).height(32.dp).clip(RoundedCornerShape(4.dp))
                .border(1.dp, Color(0xFF34322E), RoundedCornerShape(4.dp)).padding(start = 10.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_phone), null, Modifier.size(15.dp), tint = dimText)
            Text(stringResource(R.string.dim_keep), Modifier.padding(start = 7.dp), color = dimText, style = type(12, 18, medium = true))
        }
        Column(Modifier.align(Alignment.Center), horizontalAlignment = Alignment.CenterHorizontally) {
            Row {
                Text("${ui.batchIndex}", Modifier.alignByBaseline(), color = dimInk, style = type(64, 72, medium = true))
                Text(stringResource(R.string.of_m, ui.batch.size), Modifier.alignByBaseline().padding(start = 6.dp), color = dimText, style = type(26, 34, medium = true))
            }
            if (name.isNotEmpty()) Text("$name · $pct%", color = dimText, style = type(13, 20))
            Box(Modifier.padding(vertical = 14.dp).size(104.dp), contentAlignment = Alignment.Center) {
                LightRing(Modifier.fillMaxSize(), ui.progress / 1000f, light = false)
                Text("${ui.progress / 10}%", color = dimInk, style = type(22, 28, medium = true))
            }
            Text("${ui.bytes} · ${ui.eta}", color = dimFaint, style = type(13, 19))
        }
        Text(
            stringResource(R.string.dim_hint),
            Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp), color = dimFaint,
            textAlign = TextAlign.Center, style = type(12, 18),
        )
    }
}
