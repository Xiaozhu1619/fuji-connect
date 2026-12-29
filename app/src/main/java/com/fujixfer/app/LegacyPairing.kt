package com.fujixfer.app

import android.content.Context
import com.fujixfer.core.FujiBle

/** Keeps the paired camera when this app replaces the earlier 富士互联 APK. */
internal object LegacyPairing {
    fun migrate(context: Context) {
        val target = context.getSharedPreferences("fuji", Context.MODE_PRIVATE)
        if (FujiBle.Pairing.parse(target.getString("ble_pairing", null)) != null) return
        val old = context.getSharedPreferences("app", Context.MODE_PRIVATE).getString("ble_pairing", null) ?: return
        if (!old.startsWith("v1|")) return
        val converted = old.replace('|', ';')
        if (FujiBle.Pairing.parse(converted) != null) {
            target.edit().putString("ble_pairing", converted).apply()
        }
    }
}
