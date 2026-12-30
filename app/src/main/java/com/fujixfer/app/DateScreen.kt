package com.fujixfer.app

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

internal class DateSession(val id: Int, val initial: Pair<String, String>?, val dates: PhotoDates)

private fun dateKey(c: Calendar): String = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(c.time)

private fun dateKey(year: Int, month: Int, day: Int): String = String.format(Locale.ROOT, "%04d%02d%02d", year, month + 1, day)

private fun short(ctx: android.content.Context, k: String): String = try {
    val locale = ctx.resources.configuration.locales[0]
    val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMd")
    SimpleDateFormat(pattern, locale).format(SimpleDateFormat("yyyyMMdd", Locale.ROOT).parse(k)!!).trimEnd('.')
} catch (e: Exception) {
    k
}

/** The quick ranges: the last day out shooting first, then the usual ones; those with no photo in them are left out. */
private fun presetRanges(ctx: android.content.Context, counts: Map<String, Int>, today: String): List<Pair<String, Pair<String, String>>> {
    val cal = Calendar.getInstance()
    fun daysAgo(n: Int) = dateKey((cal.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -n) })
    val monthStart = dateKey((cal.clone() as Calendar).apply { set(Calendar.DAY_OF_MONTH, 1) })
    val monthName = SimpleDateFormat("LLLL", ctx.resources.configuration.locales[0]).format(cal.time).replaceFirstChar { it.uppercase() }
    // the photos on the card are often older than "today"
    val lastShot = counts.keys.maxOrNull()
    val ranges = ArrayList<Pair<String, Pair<String, String>>>()
    if (lastShot != null && lastShot != today) ranges.add(ctx.getString(R.string.date_last_shot, short(ctx, lastShot)) to (lastShot to lastShot))
    ranges.addAll(
        listOf(
            ctx.getString(R.string.today) to (today to today), ctx.getString(R.string.yesterday) to (daysAgo(1) to daysAgo(1)),
            ctx.getString(R.string.date_last_7) to (daysAgo(6) to today), monthName to (monthStart to today),
            ctx.getString(R.string.date_last_30) to (daysAgo(29) to today),
        ),
    )
    return ranges
}

@Composable
private fun MonthPicker(months: List<String>, current: String, choose: (String) -> Unit, close: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val years = remember(months) { months.map { it.take(4) }.distinct().reversed() }
    var year by remember { mutableStateOf(current.take(4)) }
    var expanded by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = close, title = {
        Box {
            Row(Modifier.clip(RoundedCornerShape(6.dp)).clickable { expanded = true }.padding(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.calendar_year, year), style = type(18, 24, medium = true))
                Icon(painterResource(R.drawable.ic_chevron_down), stringResource(R.string.calendar_year_pick), Modifier.size(18.dp))
            }
            DropdownMenu(expanded, { expanded = false }, modifier = Modifier.heightIn(max = 280.dp)) {
                years.forEach { y ->
                    DropdownMenuItem(text = { Text(stringResource(R.string.calendar_year, y)) },
                        trailingIcon = { if (year == y) Icon(painterResource(R.drawable.ic_check), null, tint = c.onSurface) },
                        onClick = { year = y; expanded = false })
                }
            }
        }
    }, text = {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            repeat(4) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    repeat(3) { col ->
                        val number = row * 3 + col + 1
                        val key = year + number.toString().padStart(2, '0')
                        val available = key in months
                        val name = java.time.Month.of(number).getDisplayName(java.time.format.TextStyle.SHORT_STANDALONE, locale)
                        val shape = RoundedCornerShape(5.dp)
                        Box(Modifier.weight(1f).height(44.dp).clip(shape)
                            .background(if (key == current) c.onSurface else Color.Transparent)
                            .then(if (key == current) Modifier else Modifier.border(1.dp, c.outlineVariant, shape))
                            .clickable(enabled = available, role = Role.Button) { choose(key) },
                            contentAlignment = Alignment.Center) {
                            Text(name, color = when {
                                !available -> c.onSurface.copy(alpha = .26f)
                                key == current -> c.surface
                                else -> c.onSurface
                            }, style = type(14, 19, medium = true))
                        }
                    }
                }
            }
        }
    }, confirmButton = { GlassTextButton(close) { Text(stringResource(R.string.cancel)) } },
        shape = RoundedCornerShape(12.dp), containerColor = c.surfaceContainer)
}

@Composable
private fun MonthArrow(next: Boolean, enabled: Boolean, click: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.size(36.dp).clip(RoundedCornerShape(6.dp)).clickable(enabled = enabled, role = Role.Button, onClick = click),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(R.drawable.ic_chevron_right),
            stringResource(if (next) R.string.calendar_next else R.string.calendar_previous),
            Modifier.size(18.dp).rotate(if (next) 0f else 180f),
            tint = if (enabled) c.onSurface else c.outlineVariant)
    }
}

/** @param onApply the range picked (null = no date filter) and the label for the gallery chip. */
@Composable
internal fun DateScreen(session: DateSession, onApply: (range: Pair<String, String>?, label: String) -> Unit, onClose: () -> Unit) {
    val c = MaterialTheme.colorScheme
    val dates = session.dates
    val counts = dates.days
    val ini = session.initial?.let { dates.range(it.first, it.second)?.let { (a, b) -> a to b } }
    var start by remember(session.id) { mutableStateOf(ini?.first) }
    var end by remember(session.id) { mutableStateOf(if (ini != null && ini.second != ini.first) ini.second else null) }
    val today = remember(session.id) { dateKey(Calendar.getInstance()) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val presets = remember(session.id) {
        presetRanges(ctx, counts, today).mapNotNull { (label, range) ->
            dates.range(range.first, range.second)?.let { (a, b) -> label to (a to b) }
        }.distinctBy { it.second }
    }
    val months = dates.months
    var month by remember(session.id) { mutableStateOf(ini?.first?.take(6) ?: months.lastOrNull().orEmpty()) }
    var picker by remember(session.id) { mutableStateOf(false) }
    if (picker) MonthPicker(months, month, { month = it; picker = false }, { picker = false })

    fun set(a: String?, b: String?) {
        start = a
        end = b
    }

    fun pick(k: String) {
        if (k !in counts) return
        val s = start
        when {
            s == null || end != null -> set(k, null)
            k < s -> set(k, s)
            k == s -> set(null, null)
            else -> set(s, k)
        }
    }

    val lo = start
    val hi = end ?: start
    var count = 0
    var days = 0
    if (lo != null && hi != null) for ((k, n) in counts) if (k in lo..hi) {
        count += n
        days++
    }

    Column(Modifier.fillMaxSize()) {
        // top bar: close, title, reset
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 6.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            GlassIconButton(onClick = onClose) {
                Icon(painterResource(R.drawable.ic_close), contentDescription = stringResource(R.string.close), tint = c.onSurface)
            }
            Text(stringResource(R.string.date_taken), Modifier.weight(1f).padding(start = 2.dp), color = c.onSurface, style = type(19, 26, medium = true))
            FujiButton(stringResource(R.string.reset), { set(null, null) }, kind = ButtonKind.Text, height = 40.dp, compact = true)
        }

        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())) {
            Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp)) {
                Text(stringResource(R.string.date_taken), color = c.onSurfaceVariant, style = type(11, 16))
                Text(
                    when {
                        lo == null -> stringResource(R.string.date_pick_days)
                        hi == lo -> short(ctx, lo)
                        else -> short(ctx, lo) + " – " + short(ctx, hi!!)
                    },
                    Modifier.padding(top = 2.dp),
                    color = c.onSurface, style = type(25, 34, medium = true),
                )
            }

            if (months.isEmpty()) {
                Text(stringResource(R.string.calendar_empty), Modifier.padding(24.dp), color = c.onSurfaceVariant)
            } else {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    for ((label, range) in presets) {
                        val on = lo == range.first && hi == range.second
                        FilterChip(label, on, if (on) R.drawable.ic_check else null, null, onClick = {
                            month = range.second.take(6)
                            set(range.first, if (range.second == range.first) null else range.second)
                        })
                    }
                }

                val index = months.indexOf(month)
                val year = month.take(4).toInt()
                val m = month.takeLast(2).toInt() - 1
                val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
                val title = remember(month, locale) {
                    val calendar = Calendar.getInstance().apply { clear(); set(year, m, 1) }
                    SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMMM"), locale).format(calendar.time)
                }
                Column(Modifier.padding(horizontal = 14.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.weight(1f).heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { picker = true }.padding(start = 4.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(title, color = c.onSurface, style = type(17, 24, medium = true))
                            Icon(painterResource(R.drawable.ic_chevron_down), stringResource(R.string.calendar_pick), Modifier.padding(start = 4.dp).size(17.dp), tint = c.onSurfaceVariant)
                        }
                        MonthArrow(false, index > 0) { month = months[index - 1] }
                        Spacer(Modifier.width(6.dp))
                        MonthArrow(true, index < months.lastIndex) { month = months[index + 1] }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp)) {
                        val weekdays = remember(locale) {
                            java.time.DayOfWeek.values().map { it.getDisplayName(java.time.format.TextStyle.NARROW_STANDALONE, locale) }
                        }
                        for (w in weekdays) {
                            Text(w, Modifier.weight(1f), color = c.onSurfaceVariant, textAlign = TextAlign.Center, style = type(11, 15))
                        }
                    }
                    MonthBlock(year, m, counts, today, lo, hi, ::pick)
                    Box(Modifier.padding(top = 2.dp)) {
                        GlassTextButton(onClick = {
                            dates.range(month + "01", month + "31")?.let { (a, b) -> set(a, b.takeIf { it != a }) }
                        }) { Text(stringResource(R.string.calendar_whole)) }
                    }
                }
            }
        }
        Box(Modifier.fillMaxWidth()) {
            Column(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(c.surfaceContainer).padding(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 18.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(c.outlineVariant))
                Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(5.dp).clip(CircleShape).background(c.error))
                    Text(
                        stringResource(R.string.date_days_with_photos), Modifier.weight(1f).padding(start = 7.dp),
                        color = c.onSurfaceVariant, style = type(11, 16),
                    )
                    Text(
                        if (lo == null) "" else pluralStringResource(R.plurals.n_photos, count, count) + (if (days > 1) stringResource(R.string.in_n_days, days) else ""),
                        color = c.onSurface, style = type(12, 17, medium = true),
                    )
                }
                FujiButton(
                    when {
                        lo == null -> stringResource(R.string.show_all_photos)
                        count == 0 -> stringResource(R.string.date_none)
                        else -> pluralStringResource(R.plurals.show_n_photos, count, count)
                    },
                    {
                        if (lo == null || hi == null) onApply(null, "")
                        else onApply(lo to hi, if (lo == hi) short(ctx, lo) else short(ctx, lo) + " – " + short(ctx, hi))
                    },
                    Modifier.padding(top = 9.dp).fillMaxWidth(),
                    kind = ButtonKind.Filled, enabled = lo == null || count > 0, height = 48.dp,
                )
            }
        }
    }
}

@Composable
private fun MonthBlock(
    year: Int, month: Int, counts: Map<String, Int>, today: String, lo: String?, hi: String?, onPick: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val ym = remember(year, month) { java.time.YearMonth.of(year, month + 1) }
    val first = ym.atDay(1).dayOfWeek.value - 1
    val days = ym.lengthOfMonth()
    Column(Modifier.fillMaxWidth()) {
        val rows = (first + days + 6) / 7
        for (r in 0 until rows) {
            Row(Modifier.fillMaxWidth()) {
                for (col in 0 until 7) {
                    val n = r * 7 + col - first + 1
                    if (n < 1 || n > days) {
                        Spacer(Modifier.weight(1f).height(46.dp))
                    } else {
                        val key = dateKey(year, month, n)
                        DayCell(key, n, counts[key] ?: 0, key == today, lo, hi, Modifier.weight(1f)) { onPick(key) }
                    }
                }
            }
        }
    }
}

/**
 * One day of the calendar, drawn like the design: a 40 dp circle (primary at the ends of the range, a ring for
 * today), a tonal band joining the days in the range, a dot under the number when the camera has photos.
 */
@Composable
private fun DayCell(
    key: String, n: Int, photos: Int, isToday: Boolean, lo: String?, hi: String?, modifier: Modifier, onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val inRange = photos > 0 && lo != null && hi != null && key >= lo && key <= hi
    val edge = key == lo || key == hi
    val ranged = lo != null && hi != null && hi > lo
    val desc = "$n, " + (if (photos > 0) pluralStringResource(R.plurals.n_photos, photos, photos) else stringResource(R.string.no_photos)) +
        (if (isToday) ", " + stringResource(R.string.today_lower) else "")
    Box(
        modifier.height(44.dp).semantics { contentDescription = desc }
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = photos > 0, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val cx = size.width / 2
            val cy = size.height / 2
            val r = 18.5.dp.toPx()
            if (ranged && inRange) {
                if (key != lo) drawRect(c.secondaryContainer, Offset(0f, cy - r), Size(cx, 2 * r))
                if (key != hi) drawRect(c.secondaryContainer, Offset(cx, cy - r), Size(size.width - cx, 2 * r))
            }
            if (edge) drawCircle(c.onSurface, r, Offset(cx, cy))
            if (!edge && isToday && photos > 0) {
                drawCircle(c.outline, r - 0.5.dp.toPx(), Offset(cx, cy), style = Stroke(1.dp.toPx()))
            }
            if (photos > 0) drawCircle(if (edge) c.surface else c.error, 1.8.dp.toPx(), Offset(cx, cy + 11.dp.toPx()))
        }
        Text(
            n.toString(),
            color = when {
                photos == 0 -> c.onSurface.copy(alpha = .28f)
                edge -> c.surface
                else -> c.onSurface
            },
            style = TextStyle(fontFamily = MaterialTheme.typography.bodyMedium.fontFamily, fontSize = 13.sp, fontWeight = if (edge || isToday) FontWeight.SemiBold else FontWeight.Normal),
        )
    }
}
