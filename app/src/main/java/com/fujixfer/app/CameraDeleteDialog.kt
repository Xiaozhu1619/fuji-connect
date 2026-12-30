package com.fujixfer.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fujixfer.core.ObjectInfo
import com.fujixfer.core.TransferEngine.DeleteResult

@Composable
internal fun CameraDeleteDialog(
    targets: List<ObjectInfo>?, date: String, deleting: Boolean, error: DeleteResult?, done: Int, total: Int,
    onDismiss: () -> Unit, onConfirm: () -> Unit,
) {
    if (deleting) {
        AlertDialog(onDismissRequest = {}, confirmButton = {
            GlassTextButton({ TransferState.deleteStop = true }) { Text(stringResource(R.string.camera_delete_stop)) }
        }, text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator(Modifier.size(24.dp))
                Text(stringResource(R.string.camera_delete_progress, done, total))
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
        AlertDialog(onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.camera_delete)) },
            text = {
                val progress = if (total > 0) stringResource(R.string.camera_delete_done, done, total) + "\n" else ""
                Text(progress + stringResource(message))
            },
            confirmButton = { GlassTextButton(onDismiss) { Text(stringResource(R.string.close)) } })
        return
    }
    if (targets.isNullOrEmpty()) return
    val target = targets.singleOrNull()
    val groups = targets.groupBy { it.cardSlot() }.toSortedMap()
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.camera_delete_title, targets.size)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (target != null) {
                    Thumbs.get(target)?.let {
                        Image(it.thumbnailPainter(), null, Modifier.fillMaxWidth().height(128.dp))
                    }
                    Text(target.filename, style = MaterialTheme.typography.titleMedium)
                    Text(TransferState.cameraName + " · " + stringResource(R.string.sky_card, target.cardSlot()) +
                        " · " + date, style = MaterialTheme.typography.bodySmall)
                } else {
                    for ((slot, photos) in groups) {
                        Text(stringResource(R.string.sky_card, slot) + " · " + photos.size,
                            style = MaterialTheme.typography.titleMedium)
                        Text(photos.joinToString(", ", limit = 5) { it.filename })
                    }
                }
                Text(stringResource(R.string.camera_delete_warning))
            }
        },
        dismissButton = { GlassTextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
        confirmButton = {
            GlassTextButton(onConfirm) {
                Text(stringResource(R.string.camera_delete_confirm), color = MaterialTheme.colorScheme.error)
            }
        })
}
