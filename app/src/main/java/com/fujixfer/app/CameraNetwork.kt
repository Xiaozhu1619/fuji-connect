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

    // Only delay fast BLE handoffs. The camera may be reachable over TCP while its gallery is still starting.
    fun remainingSettleMs(elapsedMs: Long): Long = (6000L - elapsedMs).coerceIn(0L, 3000L)

    // Older Android releases report both a dismissed prompt and failed association as
    // onUnavailable. Repeated association with no link is positive evidence of the latter.
    fun retryAssociation(attempt: Int, associations: Int, linked: Boolean) =
        attempt in 1..2 && associations >= 2 && !linked

    fun offerWifiSettings(sdk: Int, exact: Boolean, address: String) =
        sdk >= 37 && exact && address.isNotBlank() && !address.equals("02:00:00:00:00:00", true)

    fun matches(ssid: String, bssid: String, currentName: String?, currentAddress: String?): Boolean =
        bssid.isNotBlank() && !bssid.equals("02:00:00:00:00:00", true) &&
            bssid.equals(currentAddress, true) && ssid == currentName?.removeSurrounding("\"")
}

/** WifiInfo and LinkProperties can arrive in either order, including on dual Wi-Fi phones. */
internal class WifiCandidates<T> {
    private val matched = mutableSetOf<T>()
    private val addressed = mutableSetOf<T>()

    fun identity(network: T, verified: Boolean): Boolean {
        if (verified) matched.add(network) else matched.remove(network)
        return verified && network in addressed
    }

    fun ip(network: T, valid: Boolean): Boolean {
        if (valid) addressed.add(network) else addressed.remove(network)
        return valid && network in matched
    }

    fun lost(network: T) {
        matched.remove(network)
        addressed.remove(network)
    }
}
