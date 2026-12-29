package com.fujixfer.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.withResumed
import kotlinx.coroutines.*
import java.io.File

// The operation belongs to the activity. Rotation or a settings round trip must not start a second download.
internal class UpdateModel(app: Application) : AndroidViewModel(app) {
    var release by mutableStateOf<Release?>(null)
    var error by mutableIntStateOf(0)
    var bytes by mutableStateOf(0L to 0L)
    var downloading by mutableStateOf(false)
    var ready by mutableStateOf<File?>(null)
    var launchInstaller by mutableStateOf(false)
    private var job: Job? = null

    fun reset() {
        job?.cancel()
        job = null
        release = null
        error = 0
        downloading = false
        ready = null
        launchInstaller = false
    }

    fun checkVersion(installed: String) {
        if (job != null) return
        job = viewModelScope.launch {
            try {
                release = withContext(Dispatchers.IO) { latestRelease(installed) }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = R.string.release_failed }
        }
    }

    fun download(found: Release) {
        if (downloading) return
        error = 0
        downloading = true
        bytes = 0L to found.size
        job = viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    fetchUpdate(getApplication(), found) { done, total ->
                        if (isActive) bytes = done to total
                    }
                }
                ready = result
                launchInstaller = true
            } catch (e: CancellationException) { throw e }
            catch (_: InvalidUpdate) { error = R.string.update_invalid }
            catch (_: Exception) { error = R.string.update_failed }
            downloading = false
        }
    }
}

@Composable
internal fun ReleaseDialog(activity: ComponentActivity, installed: String, close: () -> Unit) {
    val model = remember(activity) { ViewModelProvider(activity)[UpdateModel::class.java] }
    LaunchedEffect(installed) { model.checkVersion(installed) }
    val dismiss = { model.reset(); close() }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (model.ready != null && activity.packageManager.canRequestPackageInstalls()) {
            model.error = 0
            model.launchInstaller = true
        }
    }
    val file = model.ready
    LaunchedEffect(model.launchInstaller, file) {
        if (model.launchInstaller && file != null) {
            activity.lifecycle.withResumed {
                model.launchInstaller = false
                try {
                    if (!file.isFile) {
                        model.ready = null
                        model.error = R.string.update_failed
                    } else if (!activity.packageManager.canRequestPackageInstalls()) {
                        model.error = R.string.update_allow
                        permission.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                    } else {
                        val uri = FileProvider.getUriForFile(activity, activity.packageName + ".updates", file)
                        activity.startActivity(Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        model.error = 0
                    }
                } catch (_: Exception) { model.error = R.string.update_unavailable }
            }
        }
    }
    val found = model.release
    val error = model.error
    val busy = model.downloading
    AlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(R.string.release_check)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.release_current, installed))
                if (found?.newer == true) Text(stringResource(R.string.release_found, found.tag))
                when {
                    error != 0 -> Text(stringResource(error))
                    found == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        LightRing(Modifier.size(21.dp))
                        Text(stringResource(R.string.release_checking), Modifier.padding(start = 10.dp))
                    }
                    !found.newer -> Text(stringResource(R.string.release_latest, found.tag))
                    found.url == null -> Text(stringResource(R.string.update_missing))
                    busy -> {
                        val (done, total) = model.bytes
                        val fraction = if (total > 0) done.toFloat() / total else null
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LightRing(Modifier.size(36.dp), fraction)
                            val size = Formatter.formatShortFileSize(activity, done)
                            val detail = if (total > 0) "${100 * done / total}% · $size / ${Formatter.formatShortFileSize(activity, total)}" else size
                            Text(if (done == total && total > 0) stringResource(R.string.update_checking_file)
                                else stringResource(R.string.update_progress, detail), Modifier.padding(start = 12.dp))
                        }
                    }
                    file != null -> Text(stringResource(R.string.update_ready))
                    found.size > 0 -> Text(Formatter.formatShortFileSize(activity, found.size))
                }
            }
        },
        confirmButton = {
            when {
                busy -> Unit
                file != null -> GlassTextButton({ model.launchInstaller = true }) {
                    Text(stringResource(if (error == R.string.update_allow) R.string.update_permission else R.string.update_install))
                }
                error != 0 || (found?.newer == true && found.url == null) ->
                    GlassTextButton({ model.reset(); model.checkVersion(installed) }) { Text(stringResource(R.string.retry)) }
                found?.newer == true -> GlassTextButton({ model.download(found) }) { Text(stringResource(R.string.update_get)) }
                else -> Unit
            }
        },
        dismissButton = { GlassTextButton(dismiss) { Text(stringResource(if (busy) R.string.update_cancel else R.string.close)) } })
}
