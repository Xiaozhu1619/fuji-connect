package com.fujixfer.app

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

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
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.appearance)) },
        text = {
            Column(Modifier.selectableGroup()) {
                Appearance.entries.forEach { option ->
                    val selected = current == option
                    Row(Modifier.fillMaxWidth()
                        .selectable(selected, role = Role.RadioButton) { choose(option) }
                        .padding(horizontal = 12.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        GlassChoice(selected)
                        Text(stringResource(option.label), Modifier.padding(start = 16.dp))
                    }
                }
            }
        },
        confirmButton = { GlassTextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}
