package com.fujixfer.app

import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

private const val repo = "Xiaozhu1619/fuji-connect"
private const val releases = "https://github.com/$repo/releases"
private const val limit = 512L * 1024 * 1024

internal data class Release(val tag: String, val newer: Boolean, val url: String?,
    val size: Long = 0, val sha256: String? = null)
internal class InvalidUpdate : Exception()

private fun request(url: URL) = (url.openConnection() as HttpURLConnection).apply {
    connectTimeout = 12000
    readTimeout = 30000
    instanceFollowRedirects = false
    useCaches = false
    setRequestProperty("User-Agent", "FujiConnect-UpdateChecker")
    setRequestProperty("Accept-Encoding", "identity")
}

internal fun latestRelease(installed: String): Release {
    val api = request(URL("https://api.github.com/repos/$repo/releases/latest"))
    try {
        if (api.responseCode == 200) {
            val json = JSONObject(api.inputStream.bufferedReader().use { it.readText() })
            val tag = json.getString("tag_name")
            val newer = DisplayNames.newer(tag, installed)
            val assets = json.getJSONArray("assets")
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val url = asset.optString("browser_download_url")
                if (!url.startsWith("$releases/download/$tag/") || !url.endsWith(".apk", true)) continue
                val digest = asset.optString("digest").takeIf { it.startsWith("sha256:") }?.substringAfter(':')
                return Release(tag, newer, url, asset.optLong("size"), digest)
            }
            return Release(tag, newer, null)
        }
    } catch (_: java.io.IOException) {
        // GitHub may still serve the release redirect when the API is unavailable.
    } finally { api.disconnect() }

    val page = request(URL("$releases/latest"))
    try {
        page.requestMethod = "HEAD"
        check(page.responseCode in 301..308)
        val url = page.getHeaderField("Location").orEmpty()
        check(url.startsWith("$releases/tag/"))
        val tag = url.substringAfterLast('/')
        val version = tag.removePrefix("v").removePrefix("V")
        return Release(tag, DisplayNames.newer(tag, installed), "$releases/download/$tag/FujiConnect-$version.apk")
    } finally { page.disconnect() }
}

private suspend fun transfer(release: Release, target: File, progress: (Long, Long) -> Unit) {
    var url = URL(requireNotNull(release.url))
    repeat(6) {
        currentCoroutineContext().ensureActive()
        if (!UpdatePolicy.allowed(url)) throw InvalidUpdate()
        val conn = request(url)
        try {
            val status = conn.responseCode
            if (status in listOf(301, 302, 303, 307, 308)) {
                url = URL(url, requireNotNull(conn.getHeaderField("Location")))
                return@repeat
            }
            check(status == 200)
            val expected = if (release.size > 0) release.size else conn.contentLengthLong
            if (expected > limit) throw InvalidUpdate()
            val hash = MessageDigest.getInstance("SHA-256")
            var done = 0L
            var last = 0L
            conn.inputStream.use { input ->
                target.outputStream().buffered().use { out ->
                    val buffer = ByteArray(65536)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > limit || (expected > 0 && done > expected)) throw InvalidUpdate()
                        out.write(buffer, 0, n)
                        hash.update(buffer, 0, n)
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - last >= 125) {
                            progress(done, expected)
                            last = now
                        }
                    }
                }
            }
            if (done == 0L || (expected > 0 && done != expected)) throw InvalidUpdate()
            if (release.sha256 != null && !hash.digest().joinToString("") { "%02x".format(it) }
                    .equals(release.sha256, ignoreCase = true)) throw InvalidUpdate()
            progress(done, done)
            return
        } finally { conn.disconnect() }
    }
    throw InvalidUpdate()
}

@Suppress("DEPRECATION")
private fun verify(context: Context, file: File, release: Release) {
    val pm = context.packageManager
    val flags = PackageManager.GET_SIGNING_CERTIFICATES
    val archive = pm.getPackageArchiveInfo(file.absolutePath, flags) ?: throw InvalidUpdate()
    val installed = pm.getPackageInfo(context.packageName, flags)
    val valid = UpdatePolicy.matches(
        context.packageName, installed.longVersionCode, installed.signingInfo?.apkContentsSigners?.toSet(), release.tag,
        archive.packageName, archive.longVersionCode, archive.signingInfo?.apkContentsSigners?.toSet(), archive.versionName
    )
    if (!valid) throw InvalidUpdate()
}

internal suspend fun fetchUpdate(context: Context, release: Release, progress: (Long, Long) -> Unit): File {
    val dir = File(context.cacheDir, "updates").apply { mkdirs() }
    val file = File.createTempFile("download-", ".apk", context.cacheDir)
    try {
        transfer(release, file, progress)
        currentCoroutineContext().ensureActive()
        verify(context, file, release)
        currentCoroutineContext().ensureActive()
        val ready = File(dir, "FujiConnect-${release.tag}.apk")
        check(file.renameTo(ready))
        dir.listFiles()?.filter { it != ready && it.name.startsWith("FujiConnect-") }?.forEach { it.delete() }
        return ready
    } finally { file.delete() }
}
