package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/*
 * Air Live 5.1.2 part 2, Settings > Battery use (Power.kt): where Air Live's power went in the last 24 hours, each part
 * ranked by the mAh measured on this phone (on-time times its measured mA; "time only" while a part has no clean
 * measurement yet), CPU time and network bytes, the battery's fall with the screen off and on, frames and screens, the figure
 * Android shows typed in next to Air Live's own, and Share (text plus a CSV) for the Small chat. The same page in CLEAR and
 * REDLINE (the shared rows and LookNow), and one line on the AUTO RECORD block that opens it.
 */

internal const val BATTERY_USE_ROUTE = "battery-use"

internal val POWER_INFO = InfoText(
    what = "Where Air Live's battery use went in the last 24 hours, measured on this phone.",
    how = "Air Live notes when each of its parts goes on and off (keeping the CPU awake, GPS and network location, the " +
        "band's Bluetooth link and scans, Wi-Fi scans, sensors, the services that run with Air Live closed, jobs and " +
        "alarms), its own CPU time and network bytes. With the screen off and the phone off the charger it reads the " +
        "battery's current when a part starts or stops and again 30 seconds later: the change is that part's mA on your " +
        "phone. The CPU lock has no such step (the CPU is awake at both readings): where the phone gives its charge counter, " +
        "hours with it on are compared with hours with it off, and that figure stays out of the total (it holds all that ran " +
        "while it was held). A part's mAh is its on-time times its measured mA. A part with no clean reading yet shows its " +
        "time only.",
    from = "Air Live's own log on this phone (14 days, no places in it) and the phone's battery readings. Share sends the " +
        "page and the log as a CSV through the apps you pick; nothing goes anywhere by itself.",
    good = "The phone's current reading moves with everything the phone does, so a single step can be off; the median of " +
        "several is kept. Android's own figure also counts the screen while Air Live is open; type it in to compare.",
)

/** Settings > Battery use. */
@Composable
fun BatteryUseScreen(s: UiState) {
    val a = LocalActs.current
    val u = s.out.power
    val r = u.report
    LaunchedEffect(Unit) { a.out(OutCmd.PowerRefresh) }
    DetailScreen("Battery use", POWER_INFO) {
        Section("Last 24 hours") {
            val total = r?.totalMah
            T(total?.let { PwrWords.mah(it) } ?: "Measuring", AirType.numL, color = air.text, maxLines = 1)
            Note(
                if (total != null) "Measured on this phone, the parts below together"
                else "Air Live counts its parts from this version on; a part's mA is measured with the screen off and off the charger.",
            )
            Spacer(Modifier.height(10.dp))
            AndroidFigure(u)
        }
        // 5.1.3: the budget (user ask, 15 Dec: "Consumption Should be under 1% in one hour")
        Section("Under 1 % an hour") { BudgetBlock(u, s.out.heat, s.out.autoRec) }
        Section("Where the power went") {
            val parts = r?.parts.orEmpty().filter { it.onMs > 0 || it.runs > 0 || it.count > 0 }
            if (parts.isEmpty()) Note("Nothing logged yet.")
            else {
                val most = parts.maxOf { it.mah ?: 0.0 }
                val longest = parts.maxOf { it.onMs }.coerceAtLeast(1L)
                RowGroup {
                    for ((i, p) in parts.take(14).withIndex()) {
                        if (i > 0) Divider(16.dp)
                        val f = if (most > 0 && p.mah != null) (p.mah!! / most).toFloat() else p.onMs.toFloat() / longest
                        PartRow(p, f.coerceIn(0f, 1f))
                    }
                }
                if (parts.size > 14) { Spacer(Modifier.height(6.dp)); Note("${parts.size - 14} more in Share.") }
            }
        }
        if (r != null) Section("CPU, network and battery") {
            RowGroup {
                ListRow("CPU time", "screen off ${PwrWords.mins(r.cpuOffMs)} · screen on ${PwrWords.mins(r.cpuOnMs)}", value = PwrWords.mins(r.cpuOffMs + r.cpuOnMs))
                Divider(16.dp)
                ListRow("Network", "sent and received by Air Live", value = PwrWords.bytes(r.netBytes))
                Divider(16.dp)
                ListRow("Battery fall", PwrWords.battLine(r.batt) ?: "needs readings off the charger")
            }
        }
        if (r != null && (r.frames > 0 || r.pages.isNotEmpty())) Section("On screen") {
            RowGroup {
                ListRow("Frames drawn", r.frameMs?.let { "${Fmt.num(it, 1)} ms each on average" }, value = Fmt.count(r.frames))
                for (p in r.pages.take(5)) { Divider(16.dp); ListRow(p.first, null, value = PwrWords.mins(p.second)) }
            }
        }
        Spacer(Modifier.height(4.dp))
        FilledButton("Share") { a.out(OutCmd.PowerShare) }
        Spacer(Modifier.height(6.dp))
        Note("Share sends this page as text and the 14-day log as a CSV (no places) to the app you pick.")
    }
}

/**
 * 5.1.3: each hour of the last 24 with the screen off against 1 % of the battery (red = over, with the part that drew most),
 * what Air Live does about it now (stepped down, warm, hot, Auto record resting), and the time Air Live was open (shown, not
 * capped: the screen itself draws more than 1 %).
 */
@Composable
private fun BudgetBlock(u: PwrUi, h: HeatUi, ar: AutoRecUi) {
    val hours = u.hours
    val budget = PowerBudget.budgetMah(u.capMah)
    val last = hours.lastOrNull { it.to - it.from >= PowerBudget.HOUR_MS / 2 } ?: hours.lastOrNull()
    val over = hours.filter { it.over && it.to - it.from >= PowerBudget.HOUR_MS / 2 }
    if (last == null) {
        Note("Each hour is checked against 1 % of the battery (${PwrWords.mah(budget)} on this phone) once Air Live has logged an hour.")
        return
    }
    T("${Fmt.num(last.pct, 1)} %", AirType.numL, color = if (last.over) air.low else air.good, maxLines = 1)
    Note("Last hour with the screen off: ${PwrWords.mah(last.mah)} of ${PwrWords.mah(budget)} (1 % of " +
        (u.capMah?.let { "this phone's ${Fmt.count(it.toLong())} mAh" } ?: "a 5,000 mAh battery") + ")" +
        (if (last.top != null && last.mah > 0) ", most: ${PowerBudget.label(last.top)}" else "") +
        (if (last.typical) ". Parts not measured yet count at their typical mA." else "."))
    Spacer(Modifier.height(10.dp))
    BudgetBars(hours)
    Spacer(Modifier.height(10.dp))
    RowGroup {
        val zone = ZoneId.systemDefault()
        val hm = { t: Long -> Fmt.clock(Instant.ofEpochMilli(t).atZone(zone).toLocalTime()) }
        ListRow("Hours over 1 %", if (over.isEmpty()) "none in the last 24 hours" else "the most: ${PowerBudget.label(over.maxBy { it.pct }.top)}", value = "${over.size} of ${hours.size}")
        for (x in over.sortedByDescending { it.pct }.take(4)) {
            Divider(16.dp)
            ListRow("${hm(x.from)} to ${hm(x.to)}", "most: ${PowerBudget.label(x.top)} (${PwrWords.mah(x.topMah)})", pill = Tone.LOW to "${Fmt.num(x.pct, 1)} %")
        }
        Divider(16.dp)
        ListRow("Now", GuardWords.now(h, ar), value = null)
        Divider(16.dp)
        val open = hours.sumOf { it.screenMs }
        ListRow("Screen on", "shown, not capped: the screen itself draws more than 1 % an hour", value = PwrWords.mins(open))
    }
}

/** 24 bars, one an hour (screen off, % of the battery), the 1 % line across; over = the alert colour. */
@Composable
private fun BudgetBars(hours: List<PwrHour>) {
    val c = air
    val top = maxOf(2.0, hours.maxOfOrNull { it.pct } ?: 0.0).toFloat()
    val label = "Hourly battery use, last ${hours.size} hours: " + hours.count { it.over } + " over 1 %"
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().height(72.dp).clearAndSetSemantics { contentDescription = label }) {
        val n = hours.size.coerceAtLeast(1)
        val slot = size.width / 24f
        val w = slot * 0.62f
        val x0 = size.width - n * slot
        for ((i, x) in hours.withIndex()) {
            val hgt = (x.pct.toFloat() / top).coerceIn(0f, 1f) * size.height
            val left = x0 + i * slot + (slot - w) / 2
            drawRect(if (x.over) c.low else c.good, topLeft = androidx.compose.ui.geometry.Offset(left, size.height - hgt.coerceAtLeast(1.5f)), size = androidx.compose.ui.geometry.Size(w, hgt.coerceAtLeast(1.5f)))
        }
        val y = size.height - (1f / top) * size.height
        drawLine(c.text2, androidx.compose.ui.geometry.Offset(0f, y), androidx.compose.ui.geometry.Offset(size.width, y), strokeWidth = 1.5f,
            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(8f, 6f)))
    }
    Row(Modifier.fillMaxWidth()) {
        T("24 h ago", AirType.label, Modifier.weight(1f), air.text2, maxLines = 1)
        T("1 % line", AirType.label, color = air.text2, maxLines = 1)
        Spacer(Modifier.weight(1f))
        T("now", AirType.label, color = air.text2, maxLines = 1)
    }
}

/** A part: what it is, its on-time and how its mA was found, its mAh (or time), and a bar against the biggest. */
@Composable
private fun PartRow(p: PwrUse, f: Float) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).semantics(mergeDescendants = true) {}) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                T(PwrPart.label(p.part), AirType.body, color = air.text)
                PwrWords.sub(p).takeIf { it.isNotEmpty() }?.let { T(it, AirType.secondary, color = air.text2) }
            }
            Spacer(Modifier.width(12.dp))
            T(PwrWords.value(p), AirType.bodyStrong, color = if (p.mah != null) air.text else air.text2, maxLines = 1)
        }
        // a bar against the biggest (mAh for measured parts, on-time for the rest); counted things have none
        if (p.onMs > 0 || p.runs > 0) {
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).clip(Radius.sm).background(air.surface2)) {
                Box(Modifier.fillMaxWidth(f.coerceAtLeast(0.02f)).height(6.dp).clip(Radius.sm).background(if (p.mah != null) air.accent else air.text2))
            }
        }
    }
}

/** The figure Android's battery page shows for Air Live, typed in to sit next to Air Live's own. */
@Composable
private fun AndroidFigure(u: PwrUi) {
    val a = LocalActs.current
    var v by remember(u.android) { mutableStateOf(u.android?.toString() ?: "") }
    val c = air
    T("Android's figure for Air Live (Settings > Battery)", AirType.label, color = air.text2)
    Spacer(Modifier.height(6.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        BasicTextField(
            v, { x -> v = x.filter { it.isDigit() }.take(5) },
            Modifier.weight(1f).heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = "Android's figure in mAh" },
            textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        Spacer(Modifier.width(12.dp))
        TonalButton("Save") { a.out(OutCmd.PowerAndroid(v.toIntOrNull()?.takeIf { it > 0 })) }
    }
    val at = u.androidAt
    if (u.android != null && at != null) {
        Spacer(Modifier.height(6.dp))
        val d = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
        val today = LocalDate.now(LocalClock.current)
        val typed = if (d == today) "today" else Fmt.date(d, today)
        Note("Android said ${u.android} mAh (typed in $typed)" + (u.report?.totalMah?.let { " · Air Live measured ${PwrWords.mah(it)}" } ?: ""))
    }
}

/** The AUTO RECORD block's battery line: the 24 h measured total and the biggest part; a tap opens Battery use. */
@Composable
internal fun PowerBlockLine(s: UiState) {
    val line = PwrWords.blockLine(s.out.power.report) ?: return
    val nav = LocalNav.current
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { nav.open(BATTERY_USE_ROUTE) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(line, AirType.secondary, Modifier.weight(1f), air.text2, maxLines = 2)
        Spacer(Modifier.width(12.dp))
        T("Battery use", AirType.label, color = air.accent, maxLines = 1)
    }
}
