package com.fujixfer.app

import android.content.Intent
import android.content.Context.MODE_PRIVATE
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class SettingsPage { Folder, Battery }

internal class SettingsTab(private val host: ComponentActivity) : TransferState.Listener {
    private val installedVersion by lazy { host.packageManager.getPackageInfo(host.packageName, 0).versionName.orEmpty() }
    private var appDialog by mutableStateOf<AppDialog?>(null)
    private var intervalPicker by mutableStateOf(false)
    private var languagePicker by mutableStateOf(false)
    private var appearancePicker by mutableStateOf(false)
    private var settingsTick by mutableIntStateOf(0)
    private var page by mutableStateOf<SettingsPage?>(null)
    private var shownPage by mutableStateOf<SettingsPage?>(null)
    private var frameStyleOpen by mutableStateOf(false)
    private var savedDataBytes by mutableStateOf<Long?>(null)
    private val prefs by lazy { host.getSharedPreferences("fuji", MODE_PRIVATE) }

    override fun onChanged() { settingsTick++ }

    @Composable
    fun Content(appearance: Appearance, onAppearance: (Appearance) -> Unit,
                onPair: () -> Unit) = with(host) {
        DisposableEffect(host) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_START) {
                    onChanged()
                    refreshSize()
                }
            }
            lifecycle.addObserver(observer)
            TransferState.add(this@SettingsTab)
            onDispose {
                TransferState.remove(this@SettingsTab)
                lifecycle.removeObserver(observer)
            }
        }
        var checkRelease by rememberSaveable { mutableStateOf(false) }
        var editingName by rememberSaveable { mutableStateOf(false) }
        val openPage: (SettingsPage?) -> Unit = { next ->
            if (next != null) shownPage = next
            page = next
            onChanged()
        }
        BackHandler(enabled = page != null) {
            openPage(null)
        }
        val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            if (LocationSyncService.granted(host)) LocationSyncService.enable(host)
            else android.widget.Toast.makeText(host, R.string.geo_denied, android.widget.Toast.LENGTH_LONG).show()
            onChanged()
        }
        val sync: (Boolean) -> Unit = { enable ->
            if (!enable) {
                LocationSyncService.disable(host)
                onChanged()
            } else {
                appDialog = AppDialog.Confirm(getString(R.string.geo_title), getString(R.string.geo_confirm),
                    getString(R.string.geo_enable), getString(R.string.cancel), onConfirm = {
                        if (LocationSyncService.granted(host)) {
                            LocationSyncService.enable(host)
                            onChanged()
                        } else access.launch(LocationSyncService.permissions())
                    })
            }
        }
        if (intervalPicker) FujiDialog(onDismiss = { intervalPicker = false },
            title = getString(R.string.geo_interval), dismissText = getString(R.string.cancel)) {
            val dismiss = LocalFujiDismiss.current
            Column(Modifier.selectableGroup()) {
                LocationSyncService.intervals.forEach { seconds ->
                    FujiOptionRow(getString(R.string.geo_seconds, seconds), seconds == LocationSyncService.seconds(host)) {
                        dismiss {
                            intervalPicker = false
                            prefs.edit().putInt(LocationSyncService.INTERVAL, seconds).apply()
                            onChanged()
                        }
                    }
                }
            }
        }
        val groups = settingsGroups(settingsTick, appearance, prefs.getBoolean("keepAwake", true),
            editName = { editingName = true }, check = { checkRelease = true }, openPage = openPage, onPair = onPair, sync = sync)
        Box(Modifier.fillMaxSize()) {
            SettingsScreen(groups)
            // Scrim and a full-height paper page that rises with the connection-sheet motion.
            AnimatedVisibility(
                visible = page != null,
                enter = fadeIn(tween(220)),
                exit = fadeOut(tween(180)),
            ) {
                Box(
                    Modifier.fillMaxSize().background(Color.Black.copy(alpha = .34f))
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { openPage(null) },
                )
            }
            SlideUpPage(visible = page != null, modifier = Modifier.fillMaxSize()) {
                val c = MaterialTheme.colorScheme
                val which = page ?: shownPage ?: SettingsPage.Folder
                Box(
                    Modifier.fillMaxSize().padding(top = 6.dp).clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp))
                        .background(c.background).blockTouches(),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    when (which) {
                        SettingsPage.Folder -> SaveFolderScreen(onBack = { openPage(null) })
                        SettingsPage.Battery -> BatteryScreen(onAllow = { batteryAllow() }, onLater = { openPage(null) })
                    }
                }
            }
        }
        if (editingName) DeviceNameDialog { editingName = false; onChanged() }
        if (frameStyleOpen) FrameStyleDialog(AutoFrame.style(prefs), { frameStyleOpen = false }) {
            FrameThemes.choose(prefs, it.theme, automatic = true)
            it.info.save(prefs, automatic = true)
            onChanged()
            frameStyleOpen = false
        }
        if (checkRelease) ReleaseDialog(this, installedVersion) { checkRelease = false }
        if (languagePicker) AppLanguage.Picker(this) { languagePicker = false }
        if (appearancePicker) AppearancePicker(appearance, { appearancePicker = false }) { choice ->
            appearancePicker = false
            choice.save(host)
            onAppearance(choice)
        }
        AppDialogs(appDialog) { appDialog = null }
    }

    private fun setFrameOption(key: String, enabled: Boolean) {
        val editor = prefs.edit().putBoolean(key, enabled)
        if (key == AutoFrame.ENABLED && !enabled) editor.putBoolean(AutoFrame.OVERWRITE, false)
        editor.apply()
        onChanged()
    }

    private fun ComponentActivity.frameSettings(): SettingGroup {
        val enabled = prefs.getBoolean(AutoFrame.ENABLED, false)
        val overwrite = prefs.getBoolean(AutoFrame.OVERWRITE, false)
        val style = AutoFrame.style(prefs)
        return SettingGroup(getString(R.string.frame_title), buildList {
            add(SettingRow(R.drawable.ic_frame, getString(R.string.frame_auto), getString(R.string.frame_auto_sub),
                switch = enabled, onSwitch = { setFrameOption(AutoFrame.ENABLED, it) }))
            if (enabled) {
                add(SettingRow(R.drawable.ic_appearance, getString(R.string.frame_style),
                    if (style.plain) style.theme.label(host) + " · " + getString(R.string.frame_plain)
                    else listOf(style.theme.label(host), style.info.text, getString(style.info.detail.label))
                        .filter { it.isNotBlank() }.joinToString(" · "),
                    onClick = { frameStyleOpen = true }))
                add(SettingRow(R.drawable.ic_photos, getString(R.string.frame_replace),
                    getString(if (overwrite) R.string.frame_replace_sub else R.string.frame_keep),
                    switch = overwrite, onSwitch = { replace ->
                        if (replace) appDialog = AppDialog.Confirm(
                            getString(R.string.frame_replace), getString(R.string.frame_replace_confirm),
                            getString(R.string.frame_replace_enable), getString(R.string.cancel),
                            onConfirm = { setFrameOption(AutoFrame.OVERWRITE, true) })
                        else setFrameOption(AutoFrame.OVERWRITE, false)
                    }))
            }
            add(SettingRow(R.drawable.ic_frame, getString(R.string.frame_manage),
                onClick = { startActivity(Intent(host, FrameThemeActivity::class.java)) }))
        })
    }

    private fun setKeepAwake(on: Boolean) {
        prefs.edit().putBoolean("keepAwake", on).apply()
        onChanged()
    }

    private fun ComponentActivity.batteryAllow() {
        page = null
        try {
            @android.annotation.SuppressLint("BatteryLife")
            val i = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                android.net.Uri.parse("package:$packageName"))
            startActivity(i)
        } catch (e: android.content.ActivityNotFoundException) {
            DebugLog.add("此手机不支持申请忽略电池优化")
        }
    }

    private fun refreshSize() {
        host.lifecycleScope.launch {
            savedDataBytes = withContext(Dispatchers.IO) { host.savedDataSize() }
        }
    }

    /** The listings, thumbnails and previews the app keeps, in bytes. */
    private fun ComponentActivity.savedDataSize(): Long {
        fun size(f: java.io.File): Long = if (f.isDirectory) f.listFiles()?.sumOf { size(it) } ?: 0L else f.length()
        val listings = filesDir.listFiles { f -> f.name.startsWith("listing-") }?.sumOf { it.length() } ?: 0L
        return listings + getDatabasePath("meta.db").length() + size(java.io.File(cacheDir, "thumbs")) + size(java.io.File(cacheDir, "preview")) +
            size(java.io.File(cacheDir, "usb-preview")) + size(java.io.File(cacheDir, "usb-view"))
    }

    private fun ComponentActivity.confirmClearSaved() {
        appDialog = AppDialog.Confirm(
            title = getString(R.string.dlg_clear_saved_title),
            message = getString(R.string.dlg_clear_saved_body),
            confirm = getString(R.string.clear),
            dismiss = getString(R.string.cancel),
            onConfirm = clear@{
                if (TransferState.connected || TransferState.busy) return@clear
                filesDir.listFiles { f -> f.name.startsWith("listing-") }?.forEach { it.delete() }
                MetaStore(this).use { it.writableDatabase.delete("meta", null, null) }
                getSharedPreferences("footprint-regions", MODE_PRIVATE).edit().clear().apply()
                TransferState.meta.clear()
                TransferState.metaVersion++
                java.io.File(cacheDir, "thumbs").listFiles()?.forEach { it.delete() }
                java.io.File(cacheDir, "preview").listFiles()?.forEach { it.delete() }
                java.io.File(cacheDir, "usb-preview").listFiles()?.forEach { it.delete() }
                java.io.File(cacheDir, "usb-view").listFiles()?.forEach { folder ->
                    folder.listFiles()?.forEach { it.delete() }
                    folder.delete()
                }

                DebugLog.add("已清除相册列表和缩略图缓存")
                refreshSize()
                onChanged()
            },
        )
    }

    /** The rows of "Impostazioni"; [tick] and [awake] are read so the screen follows changes. */
    private fun ComponentActivity.settingsGroups(@Suppress("UNUSED_PARAMETER") tick: Int, appearance: Appearance, awake: Boolean,
                               editName: () -> Unit, check: () -> Unit, openPage: (SettingsPage?) -> Unit, onPair: () -> Unit, sync: (Boolean) -> Unit): List<SettingGroup> {
        val st = TransferState
        val idle = !st.connected && !st.busy
        val paired = pairing()
        val syncStatus = LocationSyncService.status
        val syncing = LocationSyncService.enabled(this)
        val pm = getSystemService(android.os.PowerManager::class.java)
        val unlimited = pm.isIgnoringBatteryOptimizations(packageName)
        return listOf(
            SettingGroup(getString(R.string.sky_display), listOf(
                SettingRow(R.drawable.ic_appearance, getString(R.string.appearance), getString(appearance.label),
                    onClick = { appearancePicker = true }),
                SettingRow(R.drawable.ic_globe, getString(R.string.sky_language), AppLanguage.label(this),
                    onClick = { languagePicker = true }),
            )),
            SettingGroup(getString(R.string.camera_label), listOf(
                SettingRow(R.drawable.ic_phone, getString(R.string.device_title), cameraDeviceName(this),
                    onClick = editName),
                SettingRow(R.drawable.ic_usb, getString(R.string.usb_compat), getString(R.string.usb_compat_hint),
                    switch = prefs.getBoolean(UsbCamera.PREF_COMPAT, true),
                    onSwitch = {
                        prefs.edit().putBoolean(UsbCamera.PREF_COMPAT, it).apply()
                        settingsTick++
                    }),
                SettingRow(
                    R.drawable.ic_camera, if (paired != null) paired.name.ifEmpty { getString(R.string.set_paired_camera) } else getString(R.string.set_no_camera),
                    getString(if (paired != null) R.string.set_paired_sub else R.string.set_no_camera_sub),
                    button = if (paired != null) getString(R.string.forget) else "", onButton = { appDialog = forgetCameraDialog { settingsTick++ } }, enabled = idle || paired == null,
                ),
                SettingRow(R.drawable.ic_plus, getString(R.string.pair_new_camera), onClick = onPair, enabled = idle),
            )),
            SettingGroup(getString(R.string.geo_title), listOf(
                SettingRow(R.drawable.ic_map, getString(R.string.geo_switch),
                    getString(when {
                        paired == null -> R.string.geo_no_pair
                        syncStatus != 0 -> syncStatus
                        else -> R.string.geo_hint
                    }), switch = syncing, onSwitch = sync, enabled = paired != null || syncing),
                SettingRow(R.drawable.ic_clock, getString(R.string.geo_interval),
                    getString(R.string.geo_seconds, LocationSyncService.seconds(this)),
                    onClick = { intervalPicker = true }),
            )),
            frameSettings(),
            SettingGroup(getString(R.string.download_title), listOf(
                SettingRow(R.drawable.ic_sun, getString(R.string.keep_awake), getString(R.string.keep_awake_sub), switch = awake, onSwitch = { setKeepAwake(it) }),
                SettingRow(R.drawable.ic_folder, getString(R.string.set_folder), if (SaveFolder.isSplit(this)) getString(R.string.folder_split_sub) else SaveFolder.describe(this),
                    onClick = { openPage(SettingsPage.Folder) }),
            )),
            SettingGroup(getString(R.string.set_battery), listOf(
                SettingRow(
                    R.drawable.ic_battery, getString(R.string.set_background),
                    getString(if (unlimited) R.string.set_unlimited else R.string.set_limited),
                    onClick = {
                        if (unlimited) {
                            try {
                                startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            } catch (e: android.content.ActivityNotFoundException) {
                                DebugLog.add("无法打开电池设置")
                            }
                        } else {
                            openPage(SettingsPage.Battery)
                        }
                    },
                ),
            )),
            SettingGroup(getString(R.string.set_saved), listOf(
                SettingRow(
                    R.drawable.ic_photos, getString(R.string.set_saved_list),
                    getString(R.string.set_saved_list_sub, savedDataBytes?.let { formatSize(it) } ?: "…"),
                    button = getString(R.string.clear), onButton = { confirmClearSaved() }, enabled = idle,
                ),
                SettingRow(R.drawable.ic_log, getString(R.string.cd_log), onClick = { showLog() }),
            )),
            SettingGroup(getString(R.string.release_about), listOf(
                SettingRow(R.drawable.sky_info, getString(R.string.release_check),
                    getString(R.string.release_current, installedVersion), onClick = { check() }),
            )),
        )
    }
}
