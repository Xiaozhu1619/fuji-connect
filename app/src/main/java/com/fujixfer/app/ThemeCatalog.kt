package com.fujixfer.app

import android.content.Context
import android.content.SharedPreferences
import androidx.core.graphics.ColorUtils
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import org.json.JSONObject

/** Declarative themes only. No scripts, external assets, file paths or redirects. */
internal object ThemeCatalog {
    private const val URL_MAIN = "https://raw.githubusercontent.com/Xiaozhu1619/fuji-connect/main/themes/catalog.json"
    data class Entry(val theme: FrameTheme, val json: String)
    data class Result(val entries: List<Entry>, val online: Boolean)

    private fun parse(o: JSONObject): Entry {
        require(o.length() == 6)
        val slug = o.get("id") as String
        require(slug.matches(Regex("[a-z0-9][a-z0-9_-]{0,39}")))
        val name = (o.get("name") as String).trim()
        require(name.length in 1..24 && name.none { it.isISOControl() })
        val motif = o.get("motif") as String
        require(motif == "none" || FrameAccents.season(motif))
        fun color(k: String): Int {
            val s = o.get(k) as String
            require(s.matches(Regex("[0-9a-fA-F]{6}")))
            return s.toInt(16) or 0xff000000.toInt()
        }
        val revision = o.get("version") as Int
        require(revision > 0)
        val theme = FrameTheme("cloud:$slug", color("start"), name, accent = motif,
            endColor = color("end"), revision = revision)
        require(ColorUtils.calculateContrast(theme.ink, theme.color) >= 4.5 &&
            ColorUtils.calculateContrast(theme.ink, theme.endColor) >= 4.5)
        return Entry(theme, o.toString())
    }

    fun installed(prefs: SharedPreferences) = prefs.all.keys.filter { it.startsWith("cloud:") }.mapNotNull { key ->
        runCatching { parse(JSONObject(prefs.getString(key, "").orEmpty())).theme.takeIf { it.id == key } }.getOrNull()
    }.sortedBy { it.id }

    private fun catalog(json: String): List<Entry> {
        val root = JSONObject(json)
        require(root.get("schema") == 1)
        val list = root.getJSONArray("themes")
        require(list.length() in 1..100)
        return List(list.length()) { parse(list.getJSONObject(it)) }.also {
            require(it.distinctBy { row -> row.theme.id }.size == it.size)
        }
    }

    fun fetch(context: Context): Result = try {
        val conn = URL(URL_MAIN).openConnection() as HttpsURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 8000
            conn.useCaches = false
            require(conn.responseCode == 200)
            val bytes = conn.inputStream.use { input ->
                val buffer = ByteArray(65537)
                var n = 0
                while (n < buffer.size) {
                    val count = input.read(buffer, n, buffer.size - n)
                    if (count < 0) break
                    n += count
                }
                require(n < buffer.size)
                buffer.copyOf(n)
            }
            Result(catalog(bytes.toString(Charsets.UTF_8)), true)
        } finally { conn.disconnect() }
    } catch (e: Exception) {
        DebugLog.detail("Frame catalog: ${e.message}")
        Result(catalog(context.assets.open("catalog.json").bufferedReader().use { it.readText() }), false)
    }
}
