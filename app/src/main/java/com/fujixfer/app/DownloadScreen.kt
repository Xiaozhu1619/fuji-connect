package com.fujixfer.app

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import android.content.res.ColorStateList
import android.view.View
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import androidx.compose.ui.graphics.Color

import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.fujixfer.core.ObjectInfo

/**
 * What the download screen shows, ready to draw. MainActivity builds a new one on every change of TransferState
 * (updateDownload) and hands it to Compose; the screen itself keeps no state of its own.
 */
data class DownloadUi(
    /** Files of the running batch, in order (the one in progress is batchIndex, 1-based). */
    val batch: List<ObjectInfo> = emptyList(),
    val batchIndex: Int = 0,
    val title: String = "",
    val bytes: String = "",
    /** Progress of the whole batch, 0..1000. */
    val progress: Int = 0,
    val speed: String = "…",
    val eta: String = "…",
    val retryNote: String = "",
    val counts: String = "",
    /** Bytes of the file in progress: its percentage is drawn on its ring. */
    val currentDone: Long = 0,
    val currentTotal: Long = 0,
    /** Bumped when thumbnails arrive: the rows read them from Thumbs when they are drawn. */
    val thumbVersion: Int = 0,
)

@Composable
fun DownloadScreen(
    ui: DownloadUi,
    rowMeta: (info: ObjectInfo, current: Boolean, finished: Boolean) -> String,
    onBack: () -> Unit,
    onCancel: () -> Unit,
    onBackground: () -> Unit,
    keepAwake: Boolean = true,
    onKeepAwake: (Boolean) -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    NightSky(amount = 1f)
    Column(Modifier.fillMaxSize()) {
        // top bar
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back_to_gallery), tint = c.onSurface)
            }
            Text(stringResource(R.string.download_title), Modifier.padding(start = 2.dp), color = c.onSurface, style = type(20, 28, medium = true))
        }

        Row(Modifier.padding(horizontal = 18.dp, vertical = 6.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            val fraction = ui.progress.coerceIn(0, 1000) / 1000f
            Box(Modifier.size(118.dp), contentAlignment = Alignment.Center) {
                LightRing(Modifier.fillMaxSize(), fraction)
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.batch_progress_label), color = c.onSurfaceVariant, style = type(10, 15))
                    Text("${ui.progress / 10}%", color = c.onSurface, style = type(26, 32, medium = true))
                    Text(ui.title, color = c.onSurfaceVariant, style = type(10, 14), maxLines = 1)
                }
            }
            Column(Modifier.weight(1f).padding(start = 18.dp)) {
                Text(stringResource(R.string.sky_time), color = c.onSurfaceVariant, style = type(11, 16))
                Text(ui.eta, Modifier.padding(top = 2.dp), color = c.onSurface, style = type(21, 28, medium = true))
                Row(Modifier.padding(top = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(painterResource(R.drawable.ic_download), null, Modifier.size(14.dp), tint = c.onSurfaceVariant)
                    Text(ui.speed, Modifier.padding(start = 5.dp), color = c.onSurfaceVariant, style = type(12, 18, medium = true))
                }
                Text(ui.bytes, Modifier.padding(top = 2.dp), color = c.onSurfaceVariant, style = type(11, 16))
            }
        }

        // the connection dropped and the transfer went on (can be put away)
        var closedNote by remember { mutableStateOf("") }
        if (ui.retryNote.isNotEmpty() && ui.retryNote != closedNote) {
            Row(
                Modifier.padding(start = 18.dp, top = 8.dp, end = 18.dp).fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp)).background(c.errorContainer),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.width(2.dp).heightIn(min = 44.dp).background(c.error))
                Icon(painterResource(R.drawable.ic_retry), null, Modifier.padding(start = 10.dp).size(16.dp), tint = c.onErrorContainer)
                Text(ui.retryNote, Modifier.weight(1f).padding(start = 8.dp), color = c.onErrorContainer, style = type(12, 18))
                GlassIconButton(onClick = { closedNote = ui.retryNote }) {
                    Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.close_notice), Modifier.size(18.dp), tint = c.onErrorContainer)
                }
            }
        }

        // list header
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, top = 14.dp, end = 18.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.files_header), Modifier.weight(1f), color = c.onSurface, style = type(14, 20, medium = true))
            Text(ui.counts, color = c.onSurfaceVariant, style = type(11, 16))
        }

        // one row per file of the batch
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(horizontal = 18.dp)) {
            items(ui.batch.size) { i ->
                val info = ui.batch[i]
                val current = i == ui.batchIndex - 1
                val finished = i < ui.batchIndex - 1
                val pct = if (current && ui.currentTotal > 0) (ui.currentDone * 100 / ui.currentTotal).toInt().coerceIn(0, 100) else 0
                FileRow(info, current, finished, pct, rowMeta(info, current, finished), ui.thumbVersion)
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))
            }
        }

        KeepAwakeRow(keepAwake, onKeepAwake, Modifier.padding(start = 18.dp, top = 6.dp, end = 18.dp))
        Box(Modifier.fillMaxWidth().padding(horizontal = 18.dp).height(1.dp).background(c.outlineVariant.copy(alpha = .65f)))

        // cancel (outlined) / keep downloading in the background (back to the gallery, the main way out)
        Row(
            Modifier.fillMaxWidth().padding(start = 18.dp, top = 10.dp, end = 18.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FujiButton(stringResource(R.string.cancel), onCancel, Modifier.weight(1f), kind = ButtonKind.Outlined, height = 48.dp, contentColor = c.onSurface)
            FujiButton(stringResource(R.string.keep_in_background), onBackground, Modifier.weight(2f), kind = ButtonKind.Filled, height = 48.dp)
        }
    }
}

@Composable
private fun FileRow(info: ObjectInfo, current: Boolean, finished: Boolean, pct: Int, meta: String, thumbVersion: Int) {
    val c = MaterialTheme.colorScheme
    // Thumbs is a plain cache, not Compose state: thumbVersion changes when thumbnails land, so the row is drawn again
    val bitmap = remember(info, thumbVersion) { Thumbs.get(info)?.thumbnailPainter() }
    Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(2.dp)).background(c.surfaceContainerHigh)) {
            if (bitmap != null) {
                Image(bitmap, contentDescription = null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(info.filename, color = c.onSurface, style = type(14, 21), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(meta, color = c.onSurfaceVariant, style = type(11, 16), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when {
            finished -> Box(Modifier.padding(start = 8.dp).size(28.dp), contentAlignment = Alignment.Center) {
                Icon(
                    painterResource(R.drawable.ic_downloaded), contentDescription = stringResource(R.string.cd_done),
                    Modifier.size(19.dp), tint = c.onSurface,
                )
            }
            current -> {
                val cd = stringResource(R.string.cd_in_progress, pct)
                Box(
                    Modifier.padding(start = 8.dp).size(34.dp)
                        .semantics { contentDescription = cd },
                    contentAlignment = Alignment.Center,
                ) {
                    LightRing(Modifier.size(30.dp), pct / 100f)
                    Text("$pct%", color = c.onSurface, style = type(8, 11, medium = true))
                }
            }
            else -> Text(stringResource(R.string.queued), Modifier.padding(start = 8.dp), color = c.onSurfaceVariant, style = type(11, 16), maxLines = 1)
        }
    }
}
