package com.fujixfer.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import androidx.core.graphics.ColorUtils

internal data class FrameTheme(val id: String, val color: Int, val name: String = "",
                               val image: String? = null, val crop: FrameCrop = FrameCrop(),
                               val accent: String = id, val endColor: Int = color, val revision: Int = 0) {
    val hasImage get() = image != null || id == FrameThemes.NEW_YEAR
    private val luminance = ColorUtils.calculateLuminance(color)
    val ink = when {
        luminance < .18 -> 0xffffffff.toInt()
        luminance < .35 -> 0xff000000.toInt()
        else -> 0xff191a1c.toInt()
    }
    val muted = if (hasImage) 0xfffcefdc.toInt() else ColorUtils.blendARGB(color, ink, if (luminance in 0.08..0.36) .94f else .73f)
    val plain get() = id == "instant" || id == "even" || id == "film"
    // Instant paper margins follow the short side of the exposed image.
    fun fraction(aspect: Float) = when (id) {
        "instant", "even" -> 1f / (1f + .15f * minOf(1f, aspect))
        "film" -> .94f
        else -> 1f - PhotoFrame.INSET / 50f
    }
    fun top(aspect: Float) = when (id) {
        "even" -> 7.5f * fraction(aspect) * minOf(1f, aspect)
        "instant" -> 9.5f * fraction(aspect) * minOf(1f, aspect)
        "film" -> 6f
        else -> PhotoFrame.INSET
    }
    fun base(aspect: Float) = when (id) {
        "even" -> top(aspect)
        "instant" -> 29f * fraction(aspect) * minOf(1f, aspect)
        "film" -> 6f
        else -> PhotoFrame.FOOTER
    }

    fun label(context: Context) = when (id) {
        "white" -> context.getString(R.string.frame_light)
        "black" -> context.getString(R.string.frame_dark)
        FrameThemes.NEW_YEAR -> context.getString(R.string.frame_new_year)
        "instant" -> context.getString(R.string.frame_instant)
        "even" -> context.getString(R.string.frame_even)
        "film" -> context.getString(R.string.frame_film)
        "spring" -> context.getString(R.string.frame_spring)
        "summer" -> context.getString(R.string.frame_summer)
        "autumn" -> context.getString(R.string.frame_autumn)
        "winter" -> context.getString(R.string.frame_winter)
        else -> name
    }
}

internal enum class FrameDetail(val label: Int) {
    TIME(R.string.frame_date), DATE(R.string.frame_day), LOCATION(R.string.frame_location),
    HIDDEN(R.string.frame_hidden), NONE(R.string.frame_plain)
}

internal data class FrameInfo(val text: String = "", val detail: FrameDetail = FrameDetail.TIME) {
    fun save(prefs: SharedPreferences, automatic: Boolean) {
        val key = if (automatic) "autoFrame" else "manualFrame"
        prefs.edit().putString(key + "Text", text).putString(key + "Detail", detail.name).apply()
    }

    companion object {
        fun read(prefs: SharedPreferences, automatic: Boolean): FrameInfo {
            val key = if (automatic) "autoFrame" else "manualFrame"
            val detail = prefs.getString(key + "Detail", null)
            val fallback = if (automatic && !prefs.getBoolean("autoFrameTime", true)) FrameDetail.HIDDEN else FrameDetail.TIME
            return FrameInfo(prefs.getString(key + "Text", "").orEmpty(),
                FrameDetail.entries.find { it.name == detail } ?: fallback)
        }
    }
}

internal data class FrameStyle(val theme: FrameTheme, val info: FrameInfo) {
    val plain get() = theme.plain || info.detail == FrameDetail.NONE
}

/** A stable ID keeps selections independent of the order of built-in and user themes. */
internal object FrameThemes {
    private const val CUSTOM = "frameThemes.v1"
    private const val AUTO = "autoFrameTheme"
    private const val MANUAL = "manualFrameTheme"
    const val NEW_YEAR = "new_year"
    val defaults = listOf(FrameTheme("white", -1), FrameTheme("black", 0xff121315.toInt()),
        FrameTheme(NEW_YEAR, 0xff860e17.toInt()),
        FrameTheme("instant", 0xfffffdf7.toInt()), FrameTheme("even", 0xfffffdf7.toInt()),
        FrameTheme("film", 0xff191817.toInt()),
        FrameTheme("spring", 0xfffff5f4.toInt()), FrameTheme("summer", 0xffeef8f4.toInt()),
        FrameTheme("autumn", 0xfffff6e7.toInt()), FrameTheme("winter", 0xfff0f5fa.toInt()))

    fun hidden(prefs: SharedPreferences) = prefs.getStringSet("frames.hidden", emptySet()).orEmpty().toSet()

    fun visible(prefs: SharedPreferences): List<FrameTheme> {
        val list = all(prefs)
        val hidden = hidden(prefs)
        return list.filterNot { it.id in hidden }.ifEmpty { list.take(1) }
    }

    fun arrange(prefs: SharedPreferences, list: List<FrameTheme>, hidden: Set<String>) {
        val first = list.firstOrNull { it.id !in hidden } ?: return
        val ids = list.map { it.id }
        val edit = prefs.edit().putString("frames.order", ids.joinToString(","))
            .putStringSet("frames.hidden", hidden.intersect(ids.toSet()))
        for (auto in listOf(false, true)) {
            val chosen = selected(prefs, auto)
            if (chosen !in ids || chosen in hidden) edit.putString(if (auto) AUTO else MANUAL, first.id)
        }
        edit.apply()
    }

    fun all(prefs: SharedPreferences): List<FrameTheme> {
        val order = prefs.getString("frames.order", "").orEmpty().split(",").withIndex().associate { it.value to it.index }
        return (local(prefs) + ThemeCatalog.installed(prefs)).sortedBy { order[it.id] ?: Int.MAX_VALUE }
    }

    private fun local(prefs: SharedPreferences): List<FrameTheme> = buildList {
        addAll(defaults)
        val entries = runCatching { JSONArray(prefs.getString(CUSTOM, "[]")) }.getOrNull() ?: return@buildList
        for (i in 0 until entries.length()) {
            val obj = entries.optJSONObject(i) ?: continue
            val id = obj.optString("id")
            val name = obj.optString("name").trim()
            val rgb = obj.optString("color").takeIf { it.length == 6 }?.toIntOrNull(16) ?: continue
            if (id.startsWith("user:") && name.isNotEmpty() && none { it.id == id }) {
                val image = obj.optString("image").takeIf { it.isNotEmpty() && runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
                val crop = FrameCrop(obj.optDouble("zoom", 1.0).toFloat().coerceIn(1f, 5f),
                    obj.optDouble("x", .5).toFloat().coerceIn(0f, 1f), obj.optDouble("y", .5).toFloat().coerceIn(0f, 1f))
                add(FrameTheme(id, rgb or 0xff000000.toInt(), name, image, crop))
            }
        }
    }

    fun selected(prefs: SharedPreferences, automatic: Boolean): String {
        val legacy = if (automatic && prefs.getBoolean("autoFrameDark", false)) "black" else "white"
        return prefs.getString(if (automatic) AUTO else MANUAL, legacy) ?: legacy
    }

    fun choose(prefs: SharedPreferences, theme: FrameTheme, automatic: Boolean) {
        prefs.edit().putString(if (automatic) AUTO else MANUAL, theme.id).apply()
    }

    fun save(prefs: SharedPreferences, original: FrameTheme?, name: String, color: Int,
             image: String?, crop: FrameCrop): FrameTheme {
        val theme = FrameTheme(original?.id ?: "user:" + UUID.randomUUID(), color, name.trim(), image, crop)
        val themes = all(prefs).filter { it.id.startsWith("user:") }.toMutableList()
        val index = themes.indexOfFirst { it.id == theme.id }
        if (index < 0) themes.add(theme) else themes[index] = theme
        write(prefs, themes)
        return theme
    }

    fun remove(prefs: SharedPreferences, theme: FrameTheme) {
        val list = all(prefs).filterNot { it.id == theme.id }
        if (theme.id.startsWith("cloud:")) prefs.edit().remove(theme.id).apply()
        else write(prefs, list.filter { it.id.startsWith("user:") })
        val hidden = hidden(prefs)
        arrange(prefs, list, if (list.all { it.id in hidden }) hidden - list.first().id else hidden)
    }

    private fun write(prefs: SharedPreferences, themes: List<FrameTheme>) {
        val entries = JSONArray()
        themes.forEach { theme ->
            entries.put(JSONObject().put("id", theme.id).put("name", theme.name)
                .put("image", theme.image).put("zoom", theme.crop.zoom).put("x", theme.crop.x).put("y", theme.crop.y)
                .put("color", theme.color.toUInt().toString(16).takeLast(6)))
        }
        prefs.edit().putString(CUSTOM, entries.toString()).apply()
    }
}
