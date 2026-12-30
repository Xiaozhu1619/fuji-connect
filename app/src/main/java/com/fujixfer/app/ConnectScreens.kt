package com.fujixfer.app

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalFocusManager
import kotlinx.coroutines.flow.drop
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import kotlinx.coroutines.delay
import com.fujixfer.core.CameraModels

// ------------------------------------------------------------------ connect

/** What the connect screen shows (MainActivity.updateConnect fills it). */
data class ConnectUi(
    val useWifi: Boolean = true,
    /** Not connected and not busy: the buttons and fields work. */
    val canConnect: Boolean = true,
    val cameraName: String = "Fujifilm",
    val pairTag: String = "",
    val hint: String = "",
    val paired: Boolean = false,
    /** What the app knows of the camera's Wi-Fi link right now ("Wi-Fi non collegato", "Wi-Fi in avvio", ...). */
    val wifiTag: String = "",
    /** The app's own link to the camera's Wi-Fi is up (the dot beside [wifiTag] is green). */
    val wifiOn: Boolean = false,
    /** stringResource(R.string.last_session): when ("Ieri, 18:42") and what came of it; empty = no session yet. */
    val lastWhen: String = "",
    val lastText: String = "",
    /** Files of the listing saved at the last connection: "Apri la galleria salvata" (0 = none saved). */
    val cachedCount: Int = 0,
    val manualOpen: Boolean = false,
    val usbStatus: String = "",
)

class ConnectActions(
    val onWifi: () -> Unit,
    val onUsb: () -> Unit,
    val onConnect: () -> Unit,
    val onRepair: () -> Unit,
    val onForget: () -> Unit,
    val onManualToggle: () -> Unit,
    val onManualConnect: () -> Unit,
    val onLog: () -> Unit,
    val onShareLog: () -> Unit,
    val onSavedGallery: () -> Unit = {},
    val onSettings: () -> Unit = {},
    val onFrame: () -> Unit = {},
)

@Composable
internal fun ConnectionOptions(
    ui: ConnectUi,
    ssid: String,
    onSsid: (String) -> Unit,
    pass: String,
    onPass: (String) -> Unit,
    a: ConnectActions,
) {
    val target = if (ui.useWifi) 0 else 1
    val pager = rememberPagerState(initialPage = target) { 2 }
    val focus = LocalFocusManager.current
    val currentUi by rememberUpdatedState(ui)
    val actions by rememberUpdatedState(a)
    LaunchedEffect(target) {
        if (pager.currentPage != target || pager.currentPageOffsetFraction != 0f) {
            focus.clearFocus()
            pager.animateScrollToPage(target)
        }
    }
    // A swipe commits the existing transport choice only when the page comes to rest.
    LaunchedEffect(pager) {
        snapshotFlow { if (pager.isScrollInProgress) null else pager.currentPage }.drop(1).collect { page ->
            if (page != null && currentUi.canConnect && (page == 0) != currentUi.useWifi) {
                focus.clearFocus()
                if (page == 0) actions.onWifi() else actions.onUsb()
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
        Segmented(pager, ui.canConnect, a.onWifi, a.onUsb)
        HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(),
            userScrollEnabled = ui.canConnect, beyondViewportPageCount = 1) { page ->
            val wireless = page == 0
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val compact = maxHeight < 330.dp
                val scroll = rememberScrollState()
                Column(if (compact) Modifier.fillMaxSize().verticalScroll(scroll) else Modifier.fillMaxSize()) {
                    val body = if (compact) Modifier.fillMaxWidth()
                        else Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                    Column(body.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) {
                        if (wireless) WifiBody(ui, ssid, onSsid, pass, onPass, a) else UsbBody(ui)
                    }
                    ConnectionFooter(wireless, ui, a)
                }
            }
        }
    }
}

@Composable
private fun ConnectionFooter(wireless: Boolean, ui: ConnectUi, a: ConnectActions) {
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 16.dp)) {
        FujiButton(
            if (wireless) stringResource(R.string.connect) else stringResource(R.string.connect_usb), { if (wireless == ui.useWifi) a.onConnect() }, Modifier.fillMaxWidth(),
            kind = ButtonKind.Filled, enabled = ui.canConnect, height = 64.dp,
            icon = if (wireless) R.drawable.ic_wifi else R.drawable.ic_usb,
        )
        if (wireless) {
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FujiButton(stringResource(R.string.pair_new_camera), a.onRepair, Modifier.weight(1f), kind = ButtonKind.Text, enabled = ui.canConnect)
                FujiButton(
                    if (ui.manualOpen) stringResource(R.string.manual_close) else stringResource(R.string.manual_connection), a.onManualToggle, Modifier.weight(1f),
                    kind = ButtonKind.Text,
                )
            }
        }
    }
}

/** Fixed-width targets with a separate composited indicator. No per-frame text measurement. */
@Composable
private fun Segmented(pager: PagerState, enabled: Boolean, onWifi: () -> Unit, onUsb: () -> Unit) {
    val useWifi = pager.currentPage == 0
    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(64.dp)
        .glass(tone = Glass.Soft).selectableGroup().padding(4.dp)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(.5f).graphicsLayer {
            translationX = size.width * (pager.currentPage + pager.currentPageOffsetFraction).coerceIn(0f, 1f)
        }.glass(tone = Glass.Clear))
        Row(Modifier.fillMaxSize()) {
            ModeTab(Modifier.weight(1f), R.drawable.sky_wifi, R.string.tab_wifi, useWifi, enabled, onWifi)
            ModeTab(Modifier.weight(1f), R.drawable.ic_usb, R.string.tab_usb, !useWifi, enabled, onUsb)
        }
    }
}

@Composable
private fun ModeTab(modifier: Modifier, icon: Int, label: Int, selected: Boolean, enabled: Boolean, click: () -> Unit) {
    val tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Row(modifier.fillMaxHeight().clip(CircleShape)
        .selectable(selected = selected, interactionSource = remember { MutableInteractionSource() },
            indication = null, enabled = enabled, role = Role.Tab, onClick = click),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(22.dp), tint = tint)
        Spacer(Modifier.width(8.dp))
        Text(stringResource(label), color = tint, style = type(15, 21, medium = true), maxLines = 1)
    }
}

/** The camera's circle (88 dp), with a small round badge on its lower right edge, ringed with the card colour. */
@Composable
private fun HeroCircle(icon: Int, badge: Int? = null) {
    val c = MaterialTheme.colorScheme
    Box(Modifier.size(96.dp)) {
        Box(Modifier.size(88.dp).glass(tone = Glass.Selected).padding(24.dp)) {
            Icon(painterResource(icon), null, Modifier.fillMaxSize(), tint = c.onPrimaryContainer)
        }
        if (badge != null) {
            Box(
                Modifier.align(Alignment.BottomEnd).size(36.dp).clip(CircleShape).background(c.surfaceContainer).padding(3.dp)
                    .clip(CircleShape).background(c.tertiary).padding(7.dp),
            ) {
                Icon(painterResource(badge), null, Modifier.fillMaxSize(), tint = c.onTertiary)
            }
        }
    }
}

@Composable
private fun WifiBody(ui: ConnectUi, ssid: String, onSsid: (String) -> Unit, pass: String, onPass: (String) -> Unit, a: ConnectActions) {
    val c = MaterialTheme.colorScheme
    val modelName = remember(ui.cameraName) { DisplayNames.galleryModel(ui.cameraName) }
    var howOpen by rememberSaveable { mutableStateOf(false) }
    // the camera: circle, name, pairing chip and what the app knows of its Wi-Fi
    Column(
        Modifier.padding(top = 24.dp).fillMaxWidth().padding(horizontal = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(modelName, color = c.onSurface, textAlign = TextAlign.Center, style = type(24, 32, medium = true))
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.height(32.dp).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.ic_bluetooth), null, Modifier.size(16.dp), tint = c.onSecondaryContainer)
                Text(ui.pairTag, Modifier.padding(start = 6.dp), color = c.onSecondaryContainer, style = type(14, 20, medium = true), maxLines = 1)
            }
        }
        if (ui.hint.isNotEmpty()) {
            Text(ui.hint, Modifier.padding(top = 12.dp), color = c.onSurfaceVariant, textAlign = TextAlign.Center, style = type(14, 20))
        }
    }

    if (ui.lastWhen.isNotEmpty()) {
        Column(
            Modifier.padding(top = 12.dp).fillMaxWidth().glass(RoundedCornerShape(28.dp), Glass.Clear)
                .padding(start = 20.dp, top = 16.dp, end = 16.dp, bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.last_session), Modifier.weight(1f), color = c.primary, style = type(14, 20, medium = true))
                if (ui.lastWhen.isNotEmpty()) Text(ui.lastWhen, color = c.onSurfaceVariant, style = type(13, 18))
            }
            if (ui.lastText.isNotEmpty()) {
                Text(ui.lastText, Modifier.padding(top = 4.dp), color = c.onSurface, style = type(16, 24))
            }
        }
    }


    // stringResource(R.string.how_it_works): folded away, the steps behind a chevron
    val turn by animateFloatAsState(if (howOpen) 180f else 0f, tween(200), label = "chevron")
    Row(
        Modifier.padding(top = 4.dp).height(48.dp)
            .clickable(role = Role.Button, onClick = { howOpen = !howOpen }).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.how_it_works), color = c.primary, style = type(14, 20, medium = true))
        Icon(
            painterResource(R.drawable.ic_chevron_down), null,
            Modifier.padding(start = 4.dp).size(20.dp).graphicsLayer { rotationZ = turn }, tint = c.primary,
        )
    }
    if (howOpen) {
        Column(Modifier.animateContentSize()) {
            HowStep(1, stringResource(R.string.how_1), stringResource(R.string.how_1_sub))
            HowStep(2, stringResource(R.string.how_2), stringResource(R.string.how_2_sub))
            HowStep(3, stringResource(R.string.how_3), stringResource(R.string.how_3_sub))
            if (ui.paired) {
                FujiButton(
                    stringResource(R.string.forget_paired), a.onForget, kind = ButtonKind.Text, enabled = ui.canConnect,
                    height = 40.dp, contentColor = c.onSurfaceVariant,
                )
            }
        }
    }

    // manual connection (Wi-Fi started from the camera menu)
    if (ui.manualOpen) {
        Column(
            Modifier.padding(top = 4.dp, bottom = 8.dp).fillMaxWidth().glass(RoundedCornerShape(28.dp), Glass.Clear).padding(16.dp),
        ) {
            Text(stringResource(R.string.manual_connection), Modifier.padding(bottom = 4.dp), color = c.primary, style = type(14, 20, medium = true))
            Text(
                stringResource(R.string.manual_hint), Modifier.padding(bottom = 12.dp),
                color = c.onSurfaceVariant, style = type(14, 20),
            )
            FujiField(ssid, onSsid, stringResource(R.string.manual_ssid), ui.canConnect, Modifier.fillMaxWidth())
            FujiField(pass, onPass, stringResource(R.string.manual_pass), ui.canConnect, Modifier.padding(top = 8.dp).fillMaxWidth(), password = true)
            FujiButton(
                stringResource(R.string.manual_connect), a.onManualConnect, Modifier.padding(top = 12.dp).fillMaxWidth(),
                kind = ButtonKind.Tonal, enabled = ui.canConnect,
            )
        }
    }
}

@Composable
private fun HowStep(n: Int, title: String, sub: String) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(c.secondaryContainer), contentAlignment = Alignment.Center) {
            Text("$n", color = c.onSecondaryContainer, style = type(16, 24, medium = true))
        }
        Column(Modifier.padding(start = 16.dp)) {
            Text(title, color = c.onSurface, style = type(16, 24))
            Text(sub, color = c.onSurfaceVariant, style = type(14, 20))
        }
    }
}

@Composable
private fun UsbBody(ui: ConnectUi) {
    val c = MaterialTheme.colorScheme
    Column(
        Modifier.padding(top = 16.dp).fillMaxWidth().glass(RoundedCornerShape(28.dp), Glass.Clear)
            .padding(start = 24.dp, top = 28.dp, end = 24.dp, bottom = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HeroCircle(R.drawable.ic_usb)
        Text(stringResource(R.string.usb_plug), Modifier.padding(top = 16.dp), color = c.onSurface, style = type(24, 30))
        Text(
            stringResource(R.string.usb_hint) + "\n\n" + stringResource(R.string.camera_delete_hint),
            Modifier.padding(top = 12.dp), color = c.onSurfaceVariant, textAlign = TextAlign.Center, style = type(14, 20),
        )
        val tag = RoundedCornerShape(8.dp)
        Box(
            Modifier.padding(top = 16.dp).height(32.dp).padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(ui.usbStatus, color = c.onSurfaceVariant, style = type(14, 20, medium = true))
        }
    }
}

// ------------------------------------------------------------------ connecting

data class ConnectingUi(
    val usb: Boolean = false,
    /** 0 Bluetooth and pairing, 1 the camera's Wi-Fi, 2 the phone joins it, 3 list of the photos. */
    val step: Int = 0,
    val title: String = "",
    val icon: Int = R.drawable.ic_bluetooth,
    /** When this attempt started (wall clock, ms): the screen counts the seconds from here. 0 = unknown. */
    val startedAt: Long = 0,
    /** When the step in progress started. */
    val stepStartedAt: Long = 0,
    /** How long each step took in this attempt (ms), null = not done or skipped. */
    val took: List<Long?> = listOf(null, null, null, null),
    /** How long each step usually takes on this phone (ms, from the last connections), null = not known yet. */
    val typical: List<Long?> = listOf(null, null, null, null),
    /** "di solito 25–30 s in tutto" from the last connections, "" = not known yet. */
    val typicalTotal: String = "",
    /** Longest total of the last connections (ms): the bar fills towards it. 0 = not known: the bar only sweeps. */
    val typicalMax: Long = 0,
    /** The elenco delle foto checks against a saved one. */
    val hasCache: Boolean = false,
)

@Composable
internal fun stepSub(k: Int, step: Int, hasCache: Boolean): String = stringResource(
    when (k) {
        0 -> if (k < step) R.string.step_bluetooth_done else R.string.step_bluetooth_now
        1 -> if (k < step) R.string.step_camera_wifi_done else R.string.step_camera_wifi_now
        2 -> if (k < step) R.string.step_join_done else R.string.step_join_now
        else -> if (hasCache) R.string.step_list_cached else R.string.step_list_new
    },
)

/** "5,6 s", "12 s", "1 min 4 s". */
internal fun seconds(ms: Long, decimals: Boolean = false): String {
    val s = ms / 1000.0
    return when {
        s >= 60 -> "${(s / 60).toInt()} min ${(s % 60).toInt()} s"
        decimals && s < 10 -> String.format(java.util.Locale.getDefault(), "%.1f s", s)
        else -> "${s.toInt()} s"
    }
}

/** The wall clock, ticking every half second while shown (for the "12 s trascorsi" counters). */
@Composable
internal fun tickingNow(): Long {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(500)
        }
    }
    return now
}

// ------------------------------------------------------------------ error

/**
 * What the error screen shows. Title and tips come from [errorUiFor], which only reads the message the connection
 * actually failed with: it names what went wrong, never a guessed cause.
 */
data class ErrorUi(
    val title: String = "",
    val message: String = "",
    val icon: Int = R.drawable.ic_wifi_off,
    val tips: List<Pair<Int, String>> = emptyList(),
    val log: String = "",
    /** The steps of this attempt, in order, and the one that failed (filled by MainActivity). */
    val events: List<ConnectEvent> = emptyList(),
)

/** One line of stringResource(R.string.what_happened): a step done (ok) or the one that failed, with its time of day ("15:42:07"). */
data class ConnectEvent(val ok: Boolean, val text: String, val time: String)

/**
 * Builds the error screen from the failure detail ([detail], the exception's message as the service got it) and
 * the last log lines. The detail may be in the app's language or, from the protocol code, in English or Italian:
 * the words looked for are in both.
 */
fun errorUiFor(ctx: android.content.Context, detail: String, log: String): ErrorUi {
    fun s(id: Int) = ctx.getString(id)
    val TIP_NEAR = R.drawable.ic_bluetooth to s(R.string.tip_near)
    val TIP_USB = R.drawable.ic_usb to s(R.string.tip_usb)
    val TIP_APPS = R.drawable.ic_tip_close_apps to s(R.string.tip_apps)
    fun has(m: String, vararg words: String) = words.any { it in m }
    // Only the display copy is localized. Copying diagnostics still includes the original exception.
    val m = detail.trim().lowercase()
    val msg = when {
        "usb bulk-in" in m -> s(R.string.usb_read_error)
        "usb bulk-out" in m -> s(R.string.usb_write_error)
        has(m, "accesso alle foto", "access to the photos", "access to photos") -> s(R.string.sky_access)
        has(m, "devicebusy", "device busy") -> s(R.string.sky_busy)
        has(m, "nome della rete") -> s(R.string.sky_ssid)
        has(m, "non ha acceso il wi-fi", "avvio del wi-fi") -> s(R.string.sky_wifi_start)
        has(m, "abbinata", "abbinamento", "non sembra una fotocamera", "identificazione bluetooth") -> s(R.string.sky_pair)
        has(m, "init reply", "cannot connect to camera", "closed the connection", "sessione") -> s(R.string.sky_session)
        else -> detail.trim().replaceFirstChar { it.uppercase() }
    }
    return when {
        has(m, "non ha acceso il wi-fi", "avvio del wi-fi", "nome della rete", "did not turn on its wi-fi", "network name") -> ErrorUi(
            s(R.string.err_wifi_title), msg, R.drawable.ic_wifi_off, listOf(TIP_USB, TIP_APPS, TIP_NEAR), log,
        )
        has(m, "配对", "non risulta abbinata", "abbinamento", "non sembra una fotocamera", "identificazione", "pairing", "not look like a camera") -> ErrorUi(
            s(R.string.err_pairing_title), msg, R.drawable.ic_bluetooth,
            listOf(
                R.drawable.ic_camera to s(R.string.tip_pairing),
                TIP_NEAR,
            ),
            log,
        )
        has(m, "权限", "定位", "dispositivi nelle vicinanze", "permesso", "geolocalizzazione", "nearby devices", "permission", "location") -> ErrorUi(
            s(R.string.err_permission_title), msg, R.drawable.ic_lock,
            listOf(R.drawable.ic_phone to s(R.string.tip_permission)), log,
        )
        has(m, "蓝牙", "bluetooth") -> ErrorUi(
            s(R.string.err_bluetooth_title), msg, R.drawable.ic_bluetooth,
            listOf(TIP_NEAR, R.drawable.ic_phone to s(R.string.tip_bluetooth_on), TIP_APPS), log,
        )
        has(m, "usb", "bulk") -> ErrorUi(
            s(R.string.err_usb_title), msg, R.drawable.ic_usb,
            listOf(
                R.drawable.ic_camera to s(R.string.usb_mode_tip),
                R.drawable.ic_usb to s(R.string.tip_usb_replug),
                R.drawable.ic_phone to s(R.string.tip_usb_allow),
            ),
            log,
        )
        has(m, "网络", "热点", "rete", "network") -> ErrorUi(
            s(R.string.err_network_title), msg, R.drawable.ic_wifi_off,
            listOf(
                R.drawable.ic_wifi to s(R.string.tip_network_prompt),
                TIP_NEAR, TIP_APPS,
            ),
            log,
        )
        has(m, "access to photos", "会话", "sessione", "session", "closed the connection", "cannot connect", "accesso alle foto", "access to the photos", "init reply") -> ErrorUi(
            s(R.string.err_session_title), msg, R.drawable.ic_camera, listOf(TIP_APPS, TIP_NEAR), log,
        )
        else -> ErrorUi(s(R.string.err_generic_title), msg, R.drawable.ic_wifi_off, listOf(TIP_NEAR, TIP_USB, TIP_APPS), log)
    }
}

@Composable
fun ErrorScreen(ui: ErrorUi, onBack: () -> Unit, onCopy: () -> Unit, onRetry: () -> Unit, onRepair: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().height(64.dp).padding(start = 4.dp, end = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIconButton(onClick = onBack) {
                Icon(painterResource(R.drawable.ic_back), contentDescription = stringResource(R.string.back), tint = c.onSurface)
            }
            Text(stringResource(R.string.connection_title), Modifier.padding(start = 4.dp), color = c.onSurface, style = type(22, 28))
        }

        Column(
            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(start = 16.dp, top = 8.dp, end = 16.dp),
        ) {
            // icon and title side by side, the message below
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(64.dp).clip(CircleShape).background(c.errorContainer).padding(17.dp)) {
                    Icon(painterResource(ui.icon), null, Modifier.fillMaxSize(), tint = c.onErrorContainer)
                }
                Text(
                    ui.title, Modifier.padding(start = 16.dp).weight(1f),
                    color = c.onSurface, style = type(24, 30, medium = true),
                )
            }
            if (ui.message.isNotEmpty() && ui.message != ui.title + ".") {
                Text(ui.message, Modifier.padding(top = 12.dp), color = c.onSurfaceVariant, style = type(15, 22))
            }

            // what this attempt got through, with the time of each step, and where it stopped
            if (ui.events.isNotEmpty()) {
                Column(
                    Modifier.padding(top = 16.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(c.surfaceContainer)
                        .padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 8.dp),
                ) {
                    Text(stringResource(R.string.what_happened), color = c.primary, style = type(14, 20, medium = true))
                    ui.events.forEach { e -> EventRow(e) }
                }
            }

            if (ui.tips.isNotEmpty()) {
                Column(
                    Modifier.padding(top = 12.dp, bottom = 8.dp).fillMaxWidth().clip(RoundedCornerShape(28.dp))
                        .background(c.surfaceContainer).padding(start = 16.dp, top = 14.dp, end = 16.dp, bottom = 8.dp),
                ) {
                    Text(stringResource(R.string.things_that_help), color = c.primary, style = type(14, 20, medium = true))
                    ui.tips.forEach { (icon, text) -> Tip(icon, text) }
                }
            }
        }

        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            FujiButton(stringResource(R.string.retry), onRetry, Modifier.fillMaxWidth(), kind = ButtonKind.Filled, height = 60.dp, icon = R.drawable.ic_retry)
            Row(Modifier.padding(top = 8.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FujiButton(
                    stringResource(R.string.copy_details), onCopy, Modifier.weight(1f), kind = ButtonKind.Outlined,
                    icon = R.drawable.ic_copy, contentColor = c.onSurface,
                )
                FujiButton(stringResource(R.string.pair_new_camera), onRepair, Modifier.weight(1f), kind = ButtonKind.Text)
            }
        }
    }
}

@Composable
private fun EventRow(e: ConnectEvent) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(24.dp).clip(CircleShape).background(if (e.ok) c.primary else c.error),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painterResource(if (e.ok) R.drawable.ic_check else R.drawable.ic_close), null,
                Modifier.size(if (e.ok) 16.dp else 14.dp), tint = if (e.ok) c.onPrimary else c.onError,
            )
        }
        Text(e.text, Modifier.weight(1f).padding(start = 12.dp, end = 8.dp), color = c.onSurface, style = type(14, 20))
        Text(
            e.time, color = c.onSurfaceVariant,
            style = type(12, 16).copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
private fun Tip(icon: Int, text: String) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(32.dp).clip(CircleShape).background(c.secondaryContainer).padding(7.dp)) {
            Icon(painterResource(icon), null, Modifier.fillMaxSize(), tint = c.onSecondaryContainer)
        }
        Text(text, Modifier.padding(start = 12.dp), color = c.onSurface, style = type(14, 20))
    }
}
