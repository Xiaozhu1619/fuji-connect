package com.fujixfer.app

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource

internal enum class Appearance(val label: Int) {
    System(R.string.sky_system), Light(R.string.appearance_light), Dark(R.string.appearance_dark);

    fun save(context: Context) {
        context.getSharedPreferences("fuji", Context.MODE_PRIVATE).edit().putString(KEY, name).apply()
    }

    companion object {
        private const val KEY = "displayAppearance"
        fun read(context: Context): Appearance {
            val value = context.getSharedPreferences("fuji", Context.MODE_PRIVATE).getString(KEY, null)
            return entries.firstOrNull { it.name == value } ?: System
        }
    }
}

@Composable
internal fun AppearancePicker(current: Appearance, close: () -> Unit, choose: (Appearance) -> Unit) {
    FujiDialog(
        onDismiss = close,
        title = stringResource(R.string.appearance),
        dismissText = stringResource(R.string.cancel),
    ) {
        val dismiss = LocalFujiDismiss.current
        Column(Modifier.selectableGroup()) {
            Appearance.entries.forEach { option ->
                FujiOptionRow(stringResource(option.label), current == option) {
                    dismiss { choose(option) }
                }
            }
        }
    }
}
