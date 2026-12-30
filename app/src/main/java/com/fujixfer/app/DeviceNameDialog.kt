package com.fujixfer.app

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding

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
    val c = MaterialTheme.colorScheme
    FujiDialog(
        onDismiss = close,
        title = stringResource(R.string.device_title),
        dismissText = stringResource(R.string.cancel),
        confirmText = stringResource(R.string.device_save),
        confirmEnabled = valid,
        onConfirm = {
            context.getSharedPreferences("fuji", Context.MODE_PRIVATE).edit()
                .putString(KEY, name.takeUnless { it == model }).apply()
            close()
        },
    ) {
        Text(
            stringResource(R.string.device_rules, name.length),
            color = if (valid) c.onSurfaceVariant else c.error,
            style = type(11, 17),
        )
        FujiField(
            value = name,
            onValueChange = { name = it },
            hint = model,
            enabled = true,
            modifier = Modifier.padding(top = 4.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
        )
        GlassTextButton(onClick = { name = model }) { Text(stringResource(R.string.device_reset, model)) }
        Text(stringResource(R.string.device_next), color = c.onSurfaceVariant, style = type(11, 17))
    }
}
