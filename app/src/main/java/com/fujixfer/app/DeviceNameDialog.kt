package com.fujixfer.app

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType

private const val KEY = "cameraDeviceName"
internal fun cameraDeviceName(context: Context): String =
    context.getSharedPreferences("fuji", Context.MODE_PRIVATE).getString(KEY, null)
        ?.takeIf(DeviceName::valid) ?: DeviceName.fromModel(Build.MODEL)

@Composable
internal fun DeviceNameDialog(close: () -> Unit) {
    val context = LocalContext.current
    val model = remember { DeviceName.fromModel(Build.MODEL) }
    var name by rememberSaveable { mutableStateOf(cameraDeviceName(context)) }
    val valid = DeviceName.valid(name)
    AlertDialog(onDismissRequest = close, title = { Text(stringResource(R.string.device_title)) },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    isError = !valid, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    supportingText = { Text(stringResource(R.string.device_rules, name.length)) })
                GlassTextButton(onClick = { name = model }) { Text(stringResource(R.string.device_reset, model)) }
                Text(stringResource(R.string.device_next), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = {
                context.getSharedPreferences("fuji", Context.MODE_PRIVATE).edit()
                    .putString(KEY, name.takeUnless { it == model }).apply()
                close()
            }) { Text(stringResource(R.string.device_save)) }
        },
        dismissButton = { GlassTextButton(onClick = close) { Text(stringResource(R.string.cancel)) } })
}
