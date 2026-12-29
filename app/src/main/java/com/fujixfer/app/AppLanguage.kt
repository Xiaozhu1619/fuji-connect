package com.fujixfer.app

import android.app.Activity
import android.app.LocaleManager
import android.content.Context
import android.content.res.Configuration
import android.os.Build
import android.os.LocaleList
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.util.Locale

internal object AppLanguage {
    private const val KEY = "displayLanguage"
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("fuji", Context.MODE_PRIVATE)

    private fun current(ctx: Context): String = if (Build.VERSION.SDK_INT >= 33) {
        ctx.getSystemService(LocaleManager::class.java).applicationLocales[0]?.language.orEmpty()
    } else prefs(ctx).getString(KEY, "").orEmpty()

    fun wrap(base: Context): Context {
        if (Build.VERSION.SDK_INT >= 33) return base
        val tag = current(base).ifEmpty { return base }
        val configuration = Configuration(base.resources.configuration)
        configuration.setLocale(Locale.forLanguageTag(tag))
        return base.createConfigurationContext(configuration)
    }

    private fun set(activity: Activity, tag: String) {
        if (tag == current(activity)) return
        if (Build.VERSION.SDK_INT >= 33) {
            activity.getSystemService(LocaleManager::class.java).applicationLocales = LocaleList.forLanguageTags(tag)
        } else {
            prefs(activity).edit().putString(KEY, tag).apply()
            activity.recreate()
        }
    }

    private fun choices(ctx: Context) = linkedMapOf(
        "" to ctx.getString(R.string.sky_system), "zh" to "简体中文", "en" to "English"
    )

    fun label(ctx: Context) = choices(ctx)[current(ctx)] ?: ctx.getString(R.string.sky_system)

    @Composable
    fun Picker(activity: Activity, close: () -> Unit) {
        AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.sky_language)) },
            text = {
                Column {
                    choices(activity).forEach { (code, name) ->
                        Row(Modifier.fillMaxWidth()
                            .clickable { close(); set(activity, code) }.padding(horizontal = 12.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            GlassChoice(current(activity) == code)
                            Text(name, Modifier.padding(start = 16.dp))
                        }
                    }
                }
            }, confirmButton = { GlassTextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
    }
}
