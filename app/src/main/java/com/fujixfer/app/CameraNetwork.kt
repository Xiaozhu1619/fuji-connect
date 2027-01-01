package com.fujixfer.app

/** A protected AP can also be matched by its exact name and BLE-supplied password.
 * Never drop the address of an open AP or substitute a different network by subnet. */
internal object CameraNetwork {
    // Permit the four-digit serial prefix, but never match the XM6 suffix of WH-1000XM6.
    private val cameraName = Regex(
        "(?i)(fuji|gfx|(?:^\\d{4}|^|[^a-z0-9])(?:x-?[tsehma]\\d|x-?pro|x100|x-?half|xf\\d|x30))"
    )

    fun looksLikeFuji(name: String?) = name != null && cameraName.containsMatchIn(name)

    fun requestedBssid(bssid: String, protected: Boolean, attempt: Int): String =
        if (attempt > 1 && protected) "" else bssid

    fun timeoutMs(protected: Boolean, bssid: String, attempt: Int): Int =
        // X-T6 switched its AP off after 33 s. Leave time for another scan.
        if (attempt == 1 && protected && bssid.isNotEmpty()) 20_000 else 60_000

    fun matches(ssid: String, bssid: String, currentName: String?, currentAddress: String?): Boolean =
        bssid.isNotBlank() && !bssid.equals("02:00:00:00:00:00", true) &&
            bssid.equals(currentAddress, true) && ssid == currentName?.removeSurrounding("\"")
}
