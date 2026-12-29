package com.fujixfer.app

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip

import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.fujixfer.core.ObjectInfo

data class DoneUi(
    val id: Long = 0,
    val saved: List<ObjectInfo> = emptyList(),
    val batchSize: Int = 0,
    val failed: Int = 0,
    /** "512 MB in 3 min 4 s · Galleria › Fujifilm". */
    val summary: String = "",
    /** The camera switched its Wi-Fi off and the batch stopped. */
    val dropped: Boolean = false,
    val droppedScreenOff: Boolean = false,
    val partialName: String = "",
    val partialPercent: Int = 0,
    val left: Int = 0,
    val keepAwake: Boolean = true,
    val thumbVersion: Int = 0,
)

class DoneActions(
    val onBack: () -> Unit,
    val onReconnect: () -> Unit,
    val onKeepAwake: (Boolean) -> Unit,
    val size: (ObjectInfo) -> String,
)

@Composable
fun DownloadDoneScreen(ui: DoneUi, a: DoneActions) {
    val c = MaterialTheme.colorScheme
    NightSky(amount = 1f)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(64.dp).padding(start = 4.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(onClick = a.onBack) {
                Icon(painterResource(R.drawable.ic_back), stringResource(R.string.back_to_gallery), tint = c.onSurface)
            }
            Text(stringResource(R.string.download_title), Modifier.padding(start = 4.dp), color = c.onSurface, style = type(22, 28))
        }

        if (ui.dropped) {
            DroppedPart(ui, a)
        } else {
            // summary
            Row(
                Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp).fillMaxWidth()
                    .glass(RoundedCornerShape(28.dp), Glass.Soft).padding(horizontal = 20.dp, vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(c.primary), contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.ic_check), null, Modifier.size(28.dp), tint = c.onPrimary)
                }
                Column(Modifier.padding(start = 16.dp)) {
                    Text(
                        pluralStringResource(R.plurals.done_on_phone, ui.saved.size, ui.saved.size),
                        color = c.onPrimaryContainer, style = type(28, 36, medium = true),
                    )
                    Text(ui.summary, color = c.onPrimaryContainer, style = type(14, 20))
                    if (ui.failed > 0) {
                        Text(
                            pluralStringResource(R.plurals.done_failed, ui.failed, ui.failed),
                            color = c.onPrimaryContainer, style = type(14, 20, medium = true),
                        )
                    }
                }
            }
        }

        // list header
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(start = 20.dp, end = 8.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.files_header),
                Modifier.weight(1f), color = c.onSurface, style = type(16, 24, medium = true),
            )
                Text(
                    if (ui.dropped) stringResource(R.string.n_of_m, ui.saved.size, ui.batchSize) else stringResource(R.string.n_completed, ui.saved.size),
                    Modifier.padding(end = 12.dp), color = c.onSurfaceVariant, style = type(13, 18, medium = true),
                )
        }

        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 12.dp)) {
            items(ui.saved, key = { it.handle }) { info ->
                DoneRow(info, a.size(info), ui.thumbVersion)
            }
        }

        Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 10.dp, end = 16.dp, bottom = 16.dp)) {
            if (!ui.dropped) {
                FujiButton(stringResource(R.string.back_to_gallery), a.onBack, Modifier.fillMaxWidth(), kind = ButtonKind.Filled)
            }
        }
    }
}

/** The camera switched its Wi-Fi off during the batch: what is safe, what is left, and how to go on. */
@Composable
private fun DroppedPart(ui: DoneUi, a: DoneActions) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.padding(start = 16.dp, top = 4.dp, end = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(c.surfaceContainer).padding(horizontal = 20.dp, vertical = 16.dp),
    ) {
        Row(Modifier.fillMaxWidth()) {
            Text("${ui.saved.size}", Modifier.alignByBaseline(), color = c.onSurface, style = type(40, 48, medium = true))
            Text(stringResource(R.string.of_m, ui.batchSize), Modifier.weight(1f).alignByBaseline(), color = c.onSurface, style = type(22, 28))
        }
        Text(stringResource(R.string.interrupted), Modifier.padding(top = 4.dp), color = c.onSurfaceVariant, style = type(14, 20))
    }
    Column(
        Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
            .background(c.errorContainer).padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Box(Modifier.size(44.dp).clip(CircleShape).background(c.error), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_wifi_off), null, Modifier.size(22.dp), tint = c.onError)
            }
            Column(Modifier.padding(start = 14.dp)) {
                Text(stringResource(R.string.drop_title), color = c.onErrorContainer, style = type(18, 24, medium = true))
                Text(
                    if (ui.droppedScreenOff) stringResource(R.string.drop_screen_off) else stringResource(R.string.drop_during),
                    Modifier.padding(top = 2.dp), color = c.onErrorContainer, style = type(14, 20),
                )
            }
        }
        Column(Modifier.padding(start = 58.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (ui.saved.isNotEmpty()) {
                Bullet(R.drawable.ic_check, pluralStringResource(R.plurals.drop_kept, ui.saved.size, ui.saved.size))
            }
            if (ui.partialName.isNotEmpty()) Bullet(R.drawable.ic_retry, stringResource(R.string.drop_partial, ui.partialName, ui.partialPercent))
            val rest = ui.left - (if (ui.partialName.isNotEmpty()) 1 else 0)
            if (rest > 0) Bullet(R.drawable.ic_download, pluralStringResource(R.plurals.drop_rest, rest, rest))
        }
        Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            GroupButton(
                stringResource(R.string.later), container = c.surface, content = c.onSurface,
                onClick = a.onBack, modifier = Modifier.weight(1f), height = 48.dp, textSize = 14,
            )
            GroupButton(
                stringResource(R.string.reconnect_resume), container = c.primary, content = c.onPrimary,
                onClick = a.onReconnect, modifier = Modifier.weight(1.5f), height = 48.dp, textSize = 14, icon = R.drawable.ic_retry,
            )
        }
    }
    KeepAwakeRow(ui.keepAwake, a.onKeepAwake, Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp))
}

/** "Tieni lo schermo acceso · Durante i download, a luce minima". */
@Composable
fun KeepAwakeRow(on: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Row(
        modifier.fillMaxWidth()
            .clickable(role = Role.Switch) { onChange(!on) }.padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.keep_awake), color = c.onSurface, style = type(16, 22))
            Text(stringResource(R.string.keep_awake_sub), color = c.onSurfaceVariant, style = type(13, 18))
        }
        GlassSwitch(on, onChange)
    }
}

@Composable
private fun Bullet(icon: Int, text: String) {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(18.dp), tint = c.onErrorContainer)
        Text(text, Modifier.padding(start = 8.dp), color = c.onErrorContainer, style = type(14, 20))
    }
}

@Composable
private fun DoneRow(info: ObjectInfo, size: String, thumbVersion: Int) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().height(64.dp).clip(shape)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).background(c.surfaceContainerHigh), contentAlignment = Alignment.Center) {
            val bmp = remember(info.handle, thumbVersion) { Thumbs.get(info)?.thumbnailPainter() }
            if (bmp != null) androidx.compose.foundation.Image(bmp, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(painterResource(R.drawable.ic_photos), null, Modifier.size(22.dp), tint = c.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(info.filename, color = c.onSurface, style = type(16, 22), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(size, color = c.onSurfaceVariant, style = type(14, 20))
        }
            Box(Modifier.size(32.dp).clip(CircleShape).background(c.primary), contentAlignment = Alignment.Center) {
                Icon(painterResource(R.drawable.ic_check), contentDescription = stringResource(R.string.details_on_phone), Modifier.size(16.dp), tint = c.onPrimary)
            }
    }
}
