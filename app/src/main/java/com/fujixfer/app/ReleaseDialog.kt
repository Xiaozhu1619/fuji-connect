package com.fujixfer.app

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

private const val repo = "Xiaozhu1619/fuji-connect"
private const val releases = "https://github.com/$repo/releases"
private data class Release(val tag: String, val newer: Boolean, val apk: String?)

private fun request(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 6000
    readTimeout = 8000
    instanceFollowRedirects = false
    useCaches = false
    setRequestProperty("User-Agent", "FujiConnect-UpdateChecker")
}

// Explicit checks only. The browser handles the release download, including GitHub's CDN redirect.
private fun latestRelease(installed: String): Release {
    val api = request("https://api.github.com/repos/$repo/releases/latest")
    try {
        if (api.responseCode == 200) {
            val json = JSONObject(api.inputStream.bufferedReader().use { it.readText() })
            val tag = json.getString("tag_name")
            val assets = json.optJSONArray("assets")
            val apk = if (assets == null) null else (0 until assets.length()).map {
                assets.getJSONObject(it).optString("browser_download_url")
            }.firstOrNull { it.startsWith("$releases/download/$tag/") && it.endsWith(".apk", ignoreCase = true) }
            return Release(tag, DisplayNames.newer(tag, installed), apk)
        }
    } finally { api.disconnect() }
    // Public API rate limits do not affect the latest-release link.
    val page = request("$releases/latest")
    try {
        page.requestMethod = "HEAD"
        check(page.responseCode in 301..308)
        val url = page.getHeaderField("Location").orEmpty()
        check(url.startsWith("$releases/tag/"))
        val tag = url.substringAfterLast("/")
        return Release(tag, DisplayNames.newer(tag, installed), null)
    } finally { page.disconnect() }
}

@Composable
internal fun ReleaseDialog(installed: String, close: () -> Unit) {
    val context = LocalContext.current
    var release by remember { mutableStateOf<Release?>(null) }
    var failed by remember { mutableStateOf(false) }
    var noBrowser by remember { mutableStateOf(false) }
    LaunchedEffect(installed) {
        try { release = withContext(Dispatchers.IO) { latestRelease(installed) } }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
    }
    val found = release
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.release_check)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.release_current, installed))
                when {
                    failed -> Text(stringResource(R.string.release_failed))
                    found == null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        LightRing(Modifier.size(21.dp))
                        Text(stringResource(R.string.release_checking), Modifier.padding(start = 10.dp))
                    }
                    found.newer -> Text(stringResource(R.string.release_found, found.tag))
                    else -> Text(stringResource(R.string.release_latest, found.tag))
                }
                if (noBrowser) Text(releases)
            }
        },
        confirmButton = {
            if (failed || found != null) GlassTextButton(onClick = {
                try {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(found?.apk?.takeIf { found.newer } ?: releases)))
                    close()
                } catch (_: android.content.ActivityNotFoundException) { noBrowser = true }
            }) { Text(stringResource(if (found?.newer == true && found.apk != null) R.string.release_download else R.string.release_page)) }
        },
        dismissButton = { GlassTextButton(onClick = close) { Text(stringResource(R.string.close)) } })
}
