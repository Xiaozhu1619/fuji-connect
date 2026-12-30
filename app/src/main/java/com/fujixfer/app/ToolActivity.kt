package com.fujixfer.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import com.fujixfer.core.FujiBle
import java.util.Date

/** Separate windows so Android handles launch, back gestures and task restoration. */
abstract class ToolActivity : ComponentActivity() {
    internal var appearance by mutableStateOf(Appearance.System)
    internal var appDialog by mutableStateOf<AppDialog?>(null)
    override fun attachBaseContext(base: Context) = super.attachBaseContext(AppLanguage.wrap(base))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        DebugLog.init(this)
        appearance = Appearance.read(this)
        setContent {
            FujiTheme(appearance) {
                val dark = isSystemInDarkTheme()
                SideEffect {
                    WindowCompat.getInsetsController(window, window.decorView).apply {
                        isAppearanceLightStatusBars = !dark
                        isAppearanceLightNavigationBars = !dark
                    }
                }
                Box(Modifier.fillMaxSize().paperSurface().systemBarsPadding().imePadding()) {
                    Content()
                    AppDialogs(appDialog) { appDialog = null }
                }
            }
        }
    }

    @Composable protected abstract fun Content()
}

internal sealed class AppDialog {
    /** [onDismiss] runs on the negative button and when the dialog is cancelled. */
    class Confirm(
        val title: String, val message: String, val confirm: String, val dismiss: String,
        val onConfirm: () -> Unit, val onDismiss: () -> Unit = {},
    ) : AppDialog()

}

@Composable
internal fun AppDialogs(appDialog: AppDialog?, close: () -> Unit) {
    when (val d = appDialog) {
        null -> {}
        is AppDialog.Confirm -> androidx.compose.material3.AlertDialog(
            onDismissRequest = {
                close()
                d.onDismiss()
            },
            title = { androidx.compose.material3.Text(d.title) },
            text = { androidx.compose.material3.Text(d.message) },
            confirmButton = {
                GlassTextButton(onClick = {
                    close()
                    d.onConfirm()
                }) { androidx.compose.material3.Text(d.confirm) }
            },
            dismissButton = {
                GlassTextButton(onClick = {
                    close()
                    d.onDismiss()
                }) { androidx.compose.material3.Text(d.dismiss) }
            },
        )
    }
}

internal fun Activity.formatSize(b: Long): String = when {
    b >= 1L shl 30 -> "%.2f GB".format(resources.configuration.locales[0], b / 1073741824.0)
    b >= 1L shl 20 -> "%.1f MB".format(resources.configuration.locales[0], b / 1048576.0)
    b >= 1L shl 10 -> "%d KB".format(b shr 10)
    else -> "$b B"
}

internal fun Activity.pairing(): FujiBle.Pairing? =
    FujiBle.Pairing.parse(getSharedPreferences("fuji", Context.MODE_PRIVATE).getString(TransferService.PREF_PAIRING, null))

internal fun Activity.forgetCameraDialog(changed: () -> Unit): AppDialog {
    return AppDialog.Confirm(
        title = getString(R.string.dlg_forget_title),
        message = getString(R.string.dlg_forget_body),
        confirm = getString(R.string.forget),
        dismiss = getString(R.string.cancel),
        onConfirm = {
            getSharedPreferences("fuji", Context.MODE_PRIVATE).edit().remove(TransferService.PREF_PAIRING).apply()
            changed()
        },
    )
}

internal fun Activity.showLog() = startActivity(Intent(this, LogActivity::class.java))

class LogActivity : ToolActivity() {
    @Composable override fun Content() {
        LogScreen(onBack = { finish() }, onCopy = { copyLog(it) },
            onShare = { shareLog() }, onClear = { confirmClearLog() })
    }

    private fun confirmClearLog() {
        appDialog = AppDialog.Confirm(
            title = getString(R.string.dlg_clear_log_title),
            message = getString(R.string.dlg_clear_log_body),
            confirm = getString(R.string.clear),
            dismiss = getString(R.string.cancel),
            onConfirm = { DebugLog.clear() },
        )
    }
}

/** [text] = the lines the log screen shows with its current chip. */
internal fun Activity.copyLog(text: String) {
    if (text.isEmpty()) return
    val cm = getSystemService(android.content.ClipboardManager::class.java)
    cm.setPrimaryClip(android.content.ClipData.newPlainText("${getString(R.string.app_name)} log", text))
    android.widget.Toast.makeText(this, getString(R.string.log_copied), android.widget.Toast.LENGTH_SHORT).show()
}

/**
 * The full log (DebugLog's files: this run and the ones before) as one text file, shared with the app the
 * user picks (mail, chat, Drive...). A header says what phone, app and connection it comes from.
 */
internal fun Activity.shareLog() {
    val st = TransferState
    val version = try {
        packageManager.getPackageInfo(packageName, 0).versionName
    } catch (e: Exception) {
        "?"
    }
    val header = buildString {
        appendLine("${getString(R.string.app_name)} $version — ${getString(R.string.cd_log)}")
        appendLine("Creato: " + java.text.DateFormat.getDateTimeInstance().format(Date()))
        appendLine("Telefono: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("Camera: ${st.cameraName.ifEmpty { "—" }} · ${st.connectionLabel.ifEmpty { "—" }} · " +
            (if (st.connected) "connessa, ${st.objects.size} file" else "non connessa"))
        appendLine("Stato: ${st.status}")
        append("Righe con «·»: dettaglio (comandi alla camera, rete, visualizzatore). «w+N» = secondi dall'ingresso nel Wi-Fi della camera.")
    }
    val f = DebugLog.export(this, header)
    if (f == null) {
        android.widget.Toast.makeText(this, getString(R.string.log_empty_short), android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    val uri = LogProvider.uriFor(this, f)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/plain")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, "${getString(R.string.app_name)} — ${f.name}")
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = android.content.ClipData.newRawUri(f.name, uri) // the chooser's targets get the grant too
    DebugLog.detail("registro condiviso: ${f.name}, ${f.length() / 1024} kB")
    startActivity(Intent.createChooser(send, getString(R.string.share_log)))
}
