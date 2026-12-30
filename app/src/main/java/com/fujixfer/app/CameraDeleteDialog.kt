package com.fujixfer.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.fujixfer.core.ObjectInfo
import com.fujixfer.core.TransferEngine.DeleteResult

@Composable
internal fun CameraDeleteDialog(
    targets: List<ObjectInfo>?, date: String, deleting: Boolean, error: DeleteResult?, done: Int, total: Int,
    onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    if (deleting) {
        AlertDialog(onDismissRequest = {}, shape = shape, containerColor = c.surfaceContainer,
            confirmButton = {
                GlassTextButton({ TransferState.deleteStop = true }) { Text(stringResource(R.string.camera_delete_stop)) }
            }, text = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    LightRing(Modifier.size(22.dp))
                    Text(stringResource(R.string.camera_delete_progress, done, total), style = type(13, 20))
                }
            })
        return
    }
    if (error != null) {
        val message = when (error) {
            DeleteResult.STOPPED -> R.string.camera_delete_stopped
            DeleteResult.UNSUPPORTED -> R.string.camera_delete_unsupported
            DeleteResult.PROTECTED -> R.string.camera_delete_protected
            DeleteResult.BUSY -> R.string.sky_busy
            DeleteResult.REFUSED -> R.string.camera_delete_refused
            DeleteResult.STALE -> R.string.camera_delete_stale
            else -> R.string.camera_delete_unknown
        }
        AlertDialog(onDismissRequest = onDismiss, shape = shape, containerColor = c.surfaceContainer,
            title = { Text(stringResource(R.string.camera_delete), color = c.onSurface, style = type(18, 26, medium = true)) },
            text = {
                val progress = if (total > 0) stringResource(R.string.camera_delete_done, done, total) + "\n" else ""
                Text(progress + stringResource(message), color = c.onSurfaceVariant, style = type(13, 20))
            },
            confirmButton = { GlassTextButton(onDismiss) { Text(stringResource(R.string.close)) } })
        return
    }
    if (targets.isNullOrEmpty()) return
    val target = targets.singleOrNull()
    val groups = targets.groupBy { it.cardSlot() }.toSortedMap()
    AlertDialog(onDismissRequest = onDismiss, shape = shape, containerColor = c.surfaceContainer,
        title = { Text(stringResource(R.string.camera_delete_title, targets.size), color = c.onSurface, style = type(18, 26, medium = true)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (target != null) {
                    Thumbs.get(target)?.let {
                        Image(it.thumbnailPainter(), null, Modifier.fillMaxWidth().height(120.dp).clip(RoundedCornerShape(2.dp)))
                    }
                    Text(target.filename, color = c.onSurface, style = type(14, 20, medium = true))
                    Text(TransferState.cameraName + " · " + stringResource(R.string.sky_card, target.cardSlot()) + " · " + date,
                        color = c.onSurfaceVariant, style = type(11, 17))
                } else {
                    for ((slot, photos) in groups) {
                        Text(stringResource(R.string.sky_card, slot) + " · " + photos.size,
                            color = c.onSurfaceVariant, style = type(11, 17, medium = true))
                        Text(photos.joinToString(", ", limit = 5) { it.filename }, color = c.onSurface, style = type(12, 18))
                    }
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(c.errorContainer),
                ) {
                    Box(Modifier.width(2.dp).heightIn(min = 38.dp).background(c.error))
                    Text(stringResource(R.string.camera_delete_warning), Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                        color = c.onErrorContainer, style = type(11, 18))
                }
            }
        },
        dismissButton = { GlassTextButton(onDismiss) { Text(stringResource(R.string.cancel), color = c.onSurfaceVariant) } },
        confirmButton = {
            Box(
                Modifier.clip(RoundedCornerShape(6.dp)).background(c.error).clickable(role = Role.Button, onClick = onConfirm)
                    .padding(horizontal = 14.dp, vertical = 9.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(stringResource(R.string.camera_delete_confirm), color = Color.White, style = type(13, 18, medium = true))
            }
        })
}
