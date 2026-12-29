package com.fujixfer.app

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Details of one file, ready to draw (MainActivity.detailsUi fills it). */
data class DetailsUi(
    val title: String,
    /** "RAF · Provia", "JPG"... */
    val format: String,
    val date: String,
    val dims: String,
    val size: String,
    val done: String,
    val canDownload: Boolean,
    val selected: Boolean,
    /** "26 MP" next to the format ("" = unknown). */
    val megapixels: String = "",
    /** For the viewer's panel: "JPG", the film simulation and its symbol ("" / null = unknown), the place ("" = none). */
    val kind: String = "",
    val film: String = "",
    val filmIcon: Int? = null,
    val place: String = "",
    /** The file is already on the phone. */
    val onPhone: Boolean = false,
)


@Composable
fun SheetHandle() {
    val c = MaterialTheme.colorScheme
    Box(Modifier.padding(top = 12.dp).size(width = 32.dp, height = 4.dp).clip(RoundedCornerShape(2.dp)).background(c.outline))
}

@Composable
fun DetailsContent(ui: DetailsUi, onSelect: () -> Boolean, onDownload: () -> Unit) {
    val c = MaterialTheme.colorScheme
    var selected by remember(ui) { mutableStateOf(ui.selected) }
    Column(Modifier.fillMaxWidth().padding(start = 24.dp, top = 16.dp, end = 24.dp, bottom = 24.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                ui.title, Modifier.weight(1f), color = c.onSurface, style = type(22, 28),
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            Box(
                Modifier.padding(start = 8.dp).height(28.dp).clip(RoundedCornerShape(8.dp)).background(c.secondaryContainer)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(ui.format, color = c.onSecondaryContainer, style = type(12, 16, medium = true), maxLines = 1)
            }
            if (ui.megapixels.isNotEmpty()) {
                Box(
                    Modifier.padding(start = 8.dp).height(28.dp).clip(RoundedCornerShape(8.dp))
                        .border(1.dp, c.outlineVariant, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(ui.megapixels, color = c.onSurface, style = type(12, 16, medium = true), maxLines = 1)
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 16.dp)) {
            Column(Modifier.weight(1f)) {
                Field(stringResource(R.string.details_taken), ui.date)
            }
            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                Field(stringResource(R.string.details_size), ui.size)
                Field(stringResource(R.string.details_on_phone), ui.done, Modifier.padding(top = 14.dp))
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 24.dp)) {
            GroupButton(
                "", 
                container = if (selected) c.secondaryContainer else c.surfaceContainerHighest,
                content = if (selected) c.onSecondaryContainer else c.onSurface,
                onClick = { selected = onSelect() }, modifier = Modifier.width(56.dp),
                icon = if (selected) R.drawable.ic_check else R.drawable.ic_select_all,
                description = if (selected) stringResource(R.string.cd_selected_tap) else stringResource(R.string.select),
            )
            Box(Modifier.size(12.dp))
            GroupButton(
                stringResource(R.string.download_now), container = c.primary, content = c.onPrimary,
                onClick = onDownload, modifier = Modifier.weight(1.2f), enabled = ui.canDownload, icon = R.drawable.ic_download,
                textSize = 14,
            )
        }
    }
}

@Composable
private fun Field(label: String, value: String, modifier: Modifier = Modifier, valueColor: Color? = null) {
    val c = MaterialTheme.colorScheme
    Column(modifier) {
        Text(label, color = c.onSurfaceVariant, style = type(12, 16))
        Text(value, color = valueColor ?: c.onSurface, style = type(16, 24), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
