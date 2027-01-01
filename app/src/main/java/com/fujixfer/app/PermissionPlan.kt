package com.fujixfer.app

import android.Manifest.permission.*

/** Keep permissions that Android requires in the same request together, even on upgrades. */
internal class PermissionPlan(sdk: Int) {
    val nearby = buildList {
        if (sdk >= 31) { add(BLUETOOTH_SCAN); add(BLUETOOTH_CONNECT) }
        if (sdk >= 33) add(NEARBY_WIFI_DEVICES)
    }
    val location = listOf(ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION)
    val photos = when {
        sdk >= 34 -> listOf(READ_MEDIA_IMAGES, READ_MEDIA_VISUAL_USER_SELECTED)
        sdk >= 33 -> listOf(READ_MEDIA_IMAGES)
        else -> listOf(READ_EXTERNAL_STORAGE)
    }
    val notifications = if (sdk >= 33) listOf(POST_NOTIFICATIONS) else emptyList()
    val groups = listOf(nearby, location, photos, notifications).filter { it.isNotEmpty() }
    val connection = if (sdk < 33) nearby + location else nearby

    fun pending(group: List<String>, granted: (String) -> Boolean): List<String> {
        if (group == photos) return if (group.any(granted)) emptyList() else group
        val missing = group.filterNot(granted)
        if (missing.none { it in location }) return missing
        return missing.filterNot { it in location } + location
    }
}
