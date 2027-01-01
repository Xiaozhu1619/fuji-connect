package com.fujixfer.app

/** Snapshot of the local GPS history. Gallery actions may only target the current listing. */
internal class Footprints(metadata: Map<String, Meta>, private val albumKeys: Set<String>) {
    private data class Shot(val fileAndTime: String, val lat: Double, val lon: Double)

    val points: List<Pair<String, Meta>>
    val days: Map<String, Int>
    val hasAlbumLocation: Boolean
    val cells: Map<Long, Meta>

    init {
        val unique = LinkedHashMap<Shot, Pair<String, Meta>>()
        for ((key, meta) in metadata) {
            if (!meta.hasPosition) continue
            // USB prefixes storage and slot to the same filename|timestamp used over Wi-Fi.
            val id = if (key.startsWith("usb:") && key.substringAfterLast('|', "").isNotBlank())
                key.substringBeforeLast('|').substringAfterLast(':') + "|" + key.substringAfterLast('|')
            else key
            val shot = Shot(id, meta.lat, meta.lon)
            if (key in albumKeys || shot !in unique) unique[shot] = key to meta
        }
        points = unique.values.toList()
        hasAlbumLocation = points.any { it.first in albumKeys }
        days = dates(points)
        cells = points.associate { cell(it.second) to it.second }
    }

    // Resolve real photo locations, never the centroid of a marker that spans several districts.
    data class Area(val name: String, val count: Int, val days: Map<String, Int>, val undated: Int)

    fun areas(names: Map<Long, String>): List<Area> =
        points.groupBy { names[cell(it.second)].orEmpty() }.map { (name, group) ->
            val dates = dates(group)
            Area(name, group.size, dates, group.size - dates.values.sum())
        }.sortedByDescending { it.days.keys.firstOrNull() }

    fun dates(items: List<Pair<String, Meta>>) =
        PhotoDates(items.map { it.first.substringAfterLast('|', "") }).days.descendingMap()

    companion object {
        // Deduplicate GPS jitter within roughly 11 m, without losing the original marker position.
        fun cell(meta: Meta): Long = Math.round(meta.lat * 10000) * 4000000L + Math.round(meta.lon * 10000)

        fun district(city: String?, county: String?, locality: String?, province: String?): String {
            val parts = listOfNotNull(locality, county, city).map { it.trim() }.filter { it.isNotEmpty() }
            val district = parts.firstOrNull { it.endsWith("区") || it.endsWith("县") || it.endsWith("旗") }
                ?: county?.takeIf { it.isNotBlank() } ?: locality?.takeIf { it.isNotBlank() }
                ?: city?.takeIf { it.isNotBlank() } ?: return ""
            val parent = city?.takeIf { it.isNotBlank() && it != district } ?: province
            return listOfNotNull(parent, district).filter { it.isNotBlank() }.distinct().joinToString(" · ")
        }
    }

    fun onDay(day: String?): List<Pair<String, Meta>> =
        if (day == null) points else points.filter { it.first.substringAfterLast('|', "").startsWith(day) }

    /** Album metadata keys belonging to one region row and one of its date cards ("" = unknown date). */
    fun areaDayKeys(names: Map<Long, String>, area: String, day: String): Set<String> {
        val group = points.filter { names[cell(it.second)].orEmpty() == area }
        if (day.isNotEmpty()) {
            return group.filter { it.first.substringAfterLast('|', "").startsWith(day) }.mapTo(HashSet()) { it.first }
        }
        val dated = dates(group).keys
        return group.filter { it.first.substringAfterLast('|', "").take(8) !in dated }.mapTo(HashSet()) { it.first }
    }

    fun available(keys: Set<String>): Set<String> = keys.intersect(albumKeys)
}
