package com.fujixfer.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.contract.ActivityResultContracts.RequestPermission
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts.PickVisualMedia
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*

internal class FrameModel(app: Application) : AndroidViewModel(app) {
    private val resolver = app.contentResolver
    var photo by mutableStateOf<FramePhoto?>(null)
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableIntStateOf(0)
    var saved by mutableStateOf<Uri?>(null)
        private set

    fun clearResult() {
        saved = null
        error = 0
    }

    fun load(uri: Uri, location: Boolean) = process(R.string.frame_failed) {
        photo = withContext(Dispatchers.IO) { PhotoFrame.open(resolver, uri, location) }
    }

    fun refreshLocation() {
        val current = photo ?: return
        process(R.string.frame_failed) {
            val caption = withContext(Dispatchers.IO) { PhotoFrame.caption(resolver, current.uri, true) }
            photo = current.copy(caption = caption)
        }
    }

    fun save(options: FrameStyle) {
        val selected = photo ?: return
        process(R.string.frame_save_failed) {
            saved = withContext(Dispatchers.IO) { PhotoFrame.save(getApplication(), selected.uri, options) }
        }
    }

    private fun process(message: Int, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = 0
        saved = null
        viewModelScope.launch {
            try {
                work()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = message
            } catch (_: OutOfMemoryError) {
                error = message
            } finally {
                busy = false
            }
        }
    }
}

class PhotoFrameActivity : ToolActivity() {
    private val model by lazy { ViewModelProvider(this)[FrameModel::class.java] }

    @Composable override fun Content() {
        val prefs = remember { getSharedPreferences("fuji", MODE_PRIVATE) }
        var info by remember { mutableStateOf(FrameInfo.read(prefs, automatic = false)) }
        val permission = rememberLauncherForActivityResult(RequestPermission()) { model.refreshLocation() }
        val picker = rememberLauncherForActivityResult(PickVisualMedia()) { uri ->
            if (uri != null) model.load(uri, info.detail == FrameDetail.LOCATION)
        }
        val choose = {
            try {
                picker.launch(PickVisualMediaRequest(PickVisualMedia.ImageOnly))
            } catch (_: ActivityNotFoundException) {
                model.error = R.string.frame_no_picker
            }
        }
        val photo = model.photo
        var themes by remember { mutableStateOf(FrameThemes.all(prefs)) }
        val themesLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            themes = FrameThemes.all(prefs)
            model.clearResult()
        }
        val pager = key(themes) {
            val initial = FrameThemes.selected(prefs, automatic = false)
            rememberPagerState(themes.indexOfFirst { it.id == initial }.coerceAtLeast(0)) { themes.size }
        }
        val colors = MaterialTheme.colorScheme
        LaunchedEffect(pager.currentPage, info) { model.clearResult() }
        LaunchedEffect(themes, pager.settledPage) {
            FrameThemes.choose(prefs, themes[pager.settledPage], automatic = false)
        }
        Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.fillMaxWidth()) {
                ScreenBar(stringResource(R.string.frame_title)) { finish() }
                Box(Modifier.align(Alignment.CenterEnd).padding(end = 8.dp)) {
                    GlassTextButton({ themesLauncher.launch(Intent(this@PhotoFrameActivity, FrameThemeActivity::class.java)) }) {
                        Text(stringResource(R.string.frame_themes), color = if (model.busy || pager.isScrollInProgress) colors.onSurfaceVariant else colors.onSurface)
                    }
                }
            }
            FramePicker(themes, pager, Modifier.fillMaxWidth().weight(1f), info, photo, !model.busy)
            Box(Modifier.padding(horizontal = 18.dp)) {
                FrameInfoControls(info, !model.busy) { next ->
                    info = next
                    next.save(prefs, automatic = false)
                    if (next.detail == FrameDetail.LOCATION && photo?.caption?.location.isNullOrEmpty()) {
                        if (checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED)
                            permission.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
                        else model.refreshLocation()
                    }
                }
            }

            val busyH = 22.dp
            if (model.busy) {
                Box(Modifier.fillMaxWidth().height(busyH), contentAlignment = Alignment.Center) { LightRing(Modifier.size(18.dp)) }
            } else Spacer(Modifier.height(busyH))
            val saved = model.saved
            val hint = when {
                model.busy -> stringResource(R.string.frame_busy)
                model.error != 0 -> stringResource(model.error)
                saved != null -> stringResource(R.string.frame_saved, PhotoFrame.FOLDER)
                info.detail == FrameDetail.LOCATION && photo == null -> stringResource(R.string.frame_gps_hint)
                info.detail == FrameDetail.LOCATION && photo?.caption?.location.isNullOrBlank() ->
                    stringResource(R.string.frame_no_gps)
                photo != null && photo.caption.camera.isBlank() && photo.caption.lens.isBlank() ->
                    stringResource(R.string.frame_missing)
                else -> stringResource(R.string.frame_note)
            }
            Text(hint, Modifier.padding(horizontal = 20.dp, vertical = 2.dp),
                color = if (model.error != 0) colors.error else colors.onSurfaceVariant,
                style = type(11, 17), textAlign = TextAlign.Center)
            if (saved != null) GlassTextButton(onClick = { viewCopy(saved) }) {
                Text(stringResource(R.string.frame_open), color = colors.onSurface)
            } else Spacer(Modifier.height(4.dp))
            Row(Modifier.fillMaxWidth().padding(start = 18.dp, top = 8.dp, end = 18.dp, bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FujiButton(stringResource(if (photo == null) R.string.frame_pick else R.string.frame_change),
                    choose, Modifier.weight(1f), if (photo == null) ButtonKind.Filled else ButtonKind.Outlined,
                    enabled = !model.busy, height = 50.dp)
                if (photo != null) {
                    FujiButton(stringResource(R.string.frame_export),
                        { model.save(FrameStyle(themes[pager.currentPage], info)) }, Modifier.weight(1f),
                        ButtonKind.Filled, enabled = !model.busy && !pager.isScrollInProgress, height = 50.dp)
                }
            }
        }
    }

    private fun viewCopy(uri: Uri) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: ActivityNotFoundException) {
            model.error = R.string.frame_no_viewer
        }
    }
}
