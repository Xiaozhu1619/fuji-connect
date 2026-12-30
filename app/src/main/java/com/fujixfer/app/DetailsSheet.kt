package com.fujixfer.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Details of one file, ready to draw (MainActivity.detailsUi fills it). */
data class DetailsUi(
    val title: String,
    /** "RAF", "JPG"... */
    val format: String,
    val date: String,
    val dims: String,
    val size: String,
    val done: String,
    val canDownload: Boolean,
    val selected: Boolean,
    /** "26 MP" next to the format ("" = unknown). */
    val megapixels: String = "",
    /** "JPG" and the like (kept for the viewer's strip). */
    val kind: String = "",
    val place: String = "",
    /** "卡槽 1". */
    val slot: String = "",
    /** The file is already on the phone. */
    val onPhone: Boolean = false,
)

private val panelInk = Color(0xFFF2EFE8)
private val panelMuted = Color(0xFFA6A096)
private val panelLine = Color(0x33F2EFE8)
private val panelAccent = Color(0xFFFF6B70)

@Composable
fun SheetHandle() {
    Box(Modifier.padding(top = 9.dp).size(width = 36.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x55F2EFE8)))
}

/** Dark viewer details sheet: only fields the app actually reads; no film simulation, no placeholders. */
@Composable
fun DetailsContent(ui: DetailsUi, onSelect: () -> Boolean, onDownload: () -> Unit) {
    var selected by remember(ui) { mutableStateOf(ui.selected) }
    Column(Modifier.fillMaxWidth().padding(start = 20.dp, top = 14.dp, end = 20.dp, bottom = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                ui.title, Modifier.weight(1f), color = panelInk, style = type(19, 26, medium = true),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            val meta = listOf(ui.format.takeIf { it.isNotBlank() }, ui.megapixels.takeIf { it.isNotBlank() }).filterNotNull().joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(meta, Modifier.padding(start = 10.dp), color = panelMuted, style = type(10, 15, medium = true), maxLines = 1)
            }
        }
        Box(Modifier.padding(top = 12.dp).fillMaxWidth().height(1.dp).background(panelLine))

        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Column(Modifier.weight(1.25f)) { Field(stringResource(R.string.details_taken), ui.date) }
            Column(Modifier.weight(1f).padding(start = 14.dp)) { Field(stringResource(R.string.details_dims), ui.dims) }
        }
        Row(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Column(Modifier.weight(1f)) { Field(stringResource(R.string.details_size), ui.size) }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Field(stringResource(R.string.details_slot), ui.slot.ifBlank { "—" })
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
            Text(stringResource(R.string.details_on_phone), color = panelMuted, style = type(10, 15))
            Text(
                ui.done, Modifier.padding(top = 2.dp),
                color = if (ui.onPhone) panelInk else panelAccent, style = type(14, 20, medium = !ui.onPhone),
            )
        }

        Row(Modifier.fillMaxWidth().padding(top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            val selectCd = if (selected) stringResource(R.string.cd_selected_tap) else stringResource(R.string.select)
            Box(
                Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)).border(1.dp, panelLine, RoundedCornerShape(6.dp))
                    .clickable(role = Role.Button) { selected = onSelect() }.semantics { contentDescription = selectCd },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(if (selected) R.drawable.ic_check else R.drawable.ic_select_all), null,
                    Modifier.size(20.dp), tint = if (selected) panelInk else panelMuted,
                )
            }
            Box(Modifier.width(10.dp))
            val shape = RoundedCornerShape(6.dp)
            Row(
                Modifier.weight(1f).height(48.dp).clip(shape)
                    .background(if (ui.canDownload) panelInk else panelInk.copy(alpha = .28f))
                    .then(if (ui.canDownload) Modifier.clickable(role = Role.Button, onClick = onDownload) else Modifier),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.Center,
            ) {
                Icon(painterResource(R.drawable.ic_download), null, Modifier.size(18.dp), tint = Color(0xFF111110))
                Text(stringResource(R.string.download_now), Modifier.padding(start = 7.dp), color = Color(0xFF111110), style = type(14, 20, medium = true))
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color? = null) {
    Column(modifier) {
        Text(label, color = panelMuted, style = type(10, 15))
        Text(value, color = valueColor ?: panelInk, style = type(13, 19, medium = true), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
