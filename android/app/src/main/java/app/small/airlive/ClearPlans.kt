package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.TrackChanges
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.roundToInt

/*
 * Air Live 4.5, fork P: the day's plans on screen. Today cards (O5 spikes in the evening, S4 days since past a limit,
 * S6 best hour, T3 best slot, U3 one promise, U4 the floor after a miss) draw nothing when they do not apply; the
 * sections sit where IA.md puts each idea (Heart > Stress, Activity > Workouts and Record a route, Trends > Records and
 * streaks, Settings > Alerts and reminders); "outdoors" and "promises" are their own screens.
 */

/** Fork P's screen ids (routed as "d45:<id>"). */
val PLAN_IDS: Set<String> = setOf("outdoors", "promises")

@Composable
fun PlanScreen(id: String, s: UiState) {
    when (id) {
        "outdoors" -> OutdoorsScreen(s)
        else -> PromisesScreen(s)
    }
}

private val planZone: ZoneId get() = ZoneId.systemDefault()

private fun clockOf(t: Long): String = Fmt.clock(Instant.ofEpochMilli(t).atZone(planZone).toLocalTime())

private fun span(a: Long, b: Long): String = "${clockOf(a)}–${clockOf(b)}"

@Composable
private fun planNow(): Long = LocalClock.current.millis()

/** A card with a title row and free content (the Quick log card's frame). */
@Composable
private fun PlanPanel(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().heightIn(min = 112.dp).clip(Radius.card).background(air.surface).padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(24.dp), tint = air.text2)
            Spacer(Modifier.width(8.dp))
            T(title, AirType.titleS, Modifier.weight(1f).semantics { heading() })
        }
        Spacer(Modifier.height(8.dp))
        content()
    }
}

/** A number with − and + (48 dp targets), its words beside it. */
@Composable
private fun Stepper(title: String, value: String, talk: String, onMinus: (() -> Unit)?, onPlus: (() -> Unit)?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        T(title, AirType.body, Modifier.weight(1f))
        if (onMinus != null) IconTarget(Icons.Rounded.Remove, "Lower $talk", onClick = onMinus) else Spacer(Modifier.size(48.dp))
        T(value, AirType.bodyStrong, Modifier.widthIn(min = 72.dp).semantics { contentDescription = "$talk: $value" }, align = TextAlign.Center)
        if (onPlus != null) IconTarget(Icons.Rounded.Add, "Raise $talk", onClick = onPlus) else Spacer(Modifier.size(48.dp))
    }
}

// ---------------------------------------------------------------- O5 unexplained spikes

private val spikesInfo = InfoText(
    what = "Quick rises in your heart rate the phone could not explain, asked about once in the evening. Over the weeks you see what causes most of them.",
    how = Spikes.HOW,
    from = "Heart rate, steps, floors and workouts: your band. Activity, calls, calendar, places and apps: this phone, each only where you allowed it. Worked out on this phone.",
    good = "A spike is not a problem by itself: standing up, a laugh or a cold room all raise the heart for a moment.",
)

/** Today, from 18:00: the spikes still waiting for a tap. */
@Composable
fun SpikesCard(s: UiState) {
    val p = s.out.plans
    if (!p.ready) return
    val now = planNow()
    val t = Instant.ofEpochMilli(now).atZone(planZone)
    if (t.hour * 60 + t.minute < Spikes.EVENING) return
    val inbox = Spikes.inbox(p.spikes, t.toLocalDate(), planZone)
    if (inbox.isEmpty()) return
    val nav = LocalNav.current
    PlanPanel(Icons.Rounded.MonitorHeart, "Unexplained spikes") {
        T(if (inbox.size == 1) "1 spike today the phone could not explain" else "${inbox.size} spikes today the phone could not explain", AirType.body)
        Note("No steps, workout, call or event at the time. What was it? One tap each, one at a time.")
        Spacer(Modifier.height(12.dp))
        SpikeAsk(inbox.first())
        if (inbox.size > 1) { Spacer(Modifier.height(8.dp)); Note("Next: " + inbox.drop(1).joinToString(", ") { clockOf(it.t) } + ".") }
        TextButton("All spikes on Stress") { nav.open("stress") }
    }
}

/** One spike with the cause chips (the one tapped is selected; a second tap clears it). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpikeAsk(sp: Spike) {
    val a = LocalActs.current
    T("${clockOf(sp.t)} · ${sp.from} to ${sp.to} bpm (+${sp.rise})", AirType.bodyStrong)
    Spacer(Modifier.height(4.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (c in Spikes.CAUSES) Chip(c, sp.mine == c) { a.out(OutCmd.Plans(PlanCmd.Cause(sp.t, if (sp.mine == c) null else c))) }
    }
}

/** Heart > Stress: today's spikes, spikes a day over 14 days and what caused them. */
@Composable
fun SpikesSection(s: UiState) {
    if (s.past) return
    val p = s.out.plans
    if (!p.ready) return
    val now = planNow()
    val today = Instant.ofEpochMilli(now).atZone(planZone).toLocalDate()
    val todays = p.spikes.filter { Instant.ofEpochMilli(it.t).atZone(planZone).toLocalDate() == today }
    val per = Spikes.perDay(p.spikes, today, planZone)
    val month = p.spikes.filter { it.t >= today.minusDays(29).atStartOfDay(planZone).toInstant().toEpochMilli() }
    val asking = todays.firstOrNull { it.open }
    Section("Heart-rate spikes", spikesInfo) {
        if (per.all { it.second == 0 }) {
            EmptyBlock("No spikes in the last 14 days. A spike is a rise of ${Spikes.RISE} bpm or more within a minute in your band's heart rate.")
            return@Section
        }
        val days = per.count { it.second > 0 }
        T("${todays.size} today · ${Fmt.num(per.sumOf { it.second } / 14.0, 1)} a day over 14 days", AirType.bodyStrong)
        Spacer(Modifier.height(12.dp))
        DayBars(per)
        Spacer(Modifier.height(4.dp))
        Note("Spikes a day, the last 14 days (${days} with at least one).")
        if (todays.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            T("Today", AirType.titleS)
            todays.takeLast(8).forEach { sp ->
                Spacer(Modifier.height(8.dp))
                if (sp === asking) SpikeAsk(sp) else {
                    T("${clockOf(sp.t)} · ${sp.from} to ${sp.to} bpm (+${sp.rise})", AirType.bodyStrong)
                    T(listOfNotNull(sp.mine?.let { "You: $it" }, sp.phone?.let { "Phone: $it" }).joinToString(" · ").ifEmpty { "Not answered yet" }, AirType.secondary, color = air.text2)
                }
            }
        }
        val causes = Spikes.causes(month)
        if (causes.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            T("What caused them", AirType.titleS)
            Spacer(Modifier.height(8.dp))
            ValueRows(causes.take(8).map { (c, n) -> Triple(c, null, "$n") })
            Spacer(Modifier.height(4.dp))
            Note("The last 30 days, ${month.size} spikes: your tap where you gave one, else what the phone saw. ${month.count { it.open }} not answered.")
        }
    }
}

/** A row of day bars with the count above each and the weekday letter under it (numbers, not colour, carry it). */
@Composable
private fun DayBars(per: List<Pair<LocalDate, Int>>) {
    val top = (per.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth().height(112.dp).clearAndSetSemantics {
        contentDescription = "Spikes a day: " + per.joinToString(", ") { "${Fmt.dayMonth(it.first)} ${it.second}" }
    }, horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
        per.forEach { (d, n) ->
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                T(if (n > 0) "$n" else "", AirType.secondary, color = air.text2, maxLines = 1)
                Box(Modifier.fillMaxWidth().height((4 + 56f * n / top).dp).clip(Radius.sm).background(if (n > 0) air.series else air.grid))
                Spacer(Modifier.height(4.dp))
                T(Fmt.weekday(d).take(1), AirType.secondary, color = air.text2, maxLines = 1)
            }
        }
    }
}

// ---------------------------------------------------------------- S4 days since

private fun sinceInfo(items: List<SinceItem>) = InfoText(
    what = "How many days since a hard effort, a long walk, a rest day, a strength day and a long night. Past the limit you set, a counter says Watch.",
    how = SinceKind.entries.joinToString(" ") { "${it.title}: ${it.how}." } +
        " Days are counted from the last such day to today; a counter that has not happened in the days kept counts from the first day kept." +
        (items.firstOrNull()?.let { " Looked at the last ${it.looked} days kept." } ?: ""),
    from = "Your band's heart rate, workouts, steps and nights, circuits done in Air Live, walking counted by the phone. Counted on this phone.",
)

private fun sinceValue(it: SinceItem): String = it.days?.toString() ?: "${it.looked}+"

private fun sinceLine(it: SinceItem, today: LocalDate): String = when {
    it.last == null -> "not in the ${it.looked} days kept"
    it.days == 0 -> "today"
    else -> "last ${Fmt.date(it.last, today)}"
}

/** Today: only the counters past their limit (the most overdue as the number). */
@Composable
fun DaysSinceCard(s: UiState) {
    val p = s.out.plans
    if (!p.ready) return
    val over = p.since.filter { it.over }
    if (over.isEmpty()) return
    val nav = LocalNav.current
    val top = over.maxBy { (it.days ?: it.looked) - it.limit }
    val rest = over.filter { it !== top }
    SummaryCard(
        Icons.Rounded.History, "Days since", sinceValue(top), "days",
        status = Tone.WATCH to "Watch",
        line = "since ${top.kind.title.replaceFirstChar { it.lowercase() }} · your limit ${top.limit}" +
            (if (rest.isNotEmpty()) ". Also past: " + rest.joinToString(", ") { "${it.kind.title.replaceFirstChar { c -> c.lowercase() }} (${sinceValue(it)})" } else ""),
        lineTone = Tone.WATCH,
    ) { nav.open("workouts") }
}

/** Activity > Workouts: all five counters, each with its last day and its limit. */
@Composable
fun DaysSinceSection(s: UiState) {
    if (s.past || !s.out.plans.ready) return
    val a = LocalActs.current
    val p = s.out.plans
    val today = Instant.ofEpochMilli(planNow()).atZone(planZone).toLocalDate()
    LaunchedEffect(Unit) { a.out(OutCmd.Plans(PlanCmd.Refresh)) }
    Section("Days since", sinceInfo(p.since)) {
        if (p.since.isEmpty()) { Note("Counting your days…"); return@Section }
        RowGroup {
            p.since.forEachIndexed { i, it ->
                if (i > 0) Divider()
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Row(Modifier.padding(horizontal = 16.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            T(it.kind.title, AirType.body)
                            T(sinceLine(it, today), AirType.secondary, color = air.text2)
                        }
                        ValueUnit(sinceValue(it), "days", AirType.titleM)
                        if (it.over) { Spacer(Modifier.width(8.dp)); StatusPill(Tone.WATCH, "Watch") }
                    }
                    val k = "s4." + it.kind.key
                    Stepper("Watch after", "${it.limit} days", "${it.kind.title} limit",
                        if (it.limit > 1) { { a.out(OutCmd.Pref(k, (it.limit - 1).toString())) } } else null,
                        if (it.limit < 60) { { a.out(OutCmd.Pref(k, (it.limit + 1).toString())) } } else null)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Note("From the last ${p.sinceLooked} days kept on this phone. Tap (i) for what counts as each.")
    }
}

// ---------------------------------------------------------------- S6 best hour, T3 best slot

private fun outInfo() = InfoText(
    what = "The best one or two windows today for a walk or run, from the hourly forecast for heat, UV, rain and air quality against limits you set; and with Best slot, a free half hour in your calendar inside those hours and daylight.",
    how = "Hours from now to 21:00. A window is a run of hours inside every limit (feels-like temperature, UV index, US air quality index, chance of rain); " +
        "a longer run gives its nicest 2 hours (closest to a feels-like 20 °C, cleaner air, lower UV, less rain, daylight). With no hour inside your limits " +
        "the least bad hour is shown and said. Best slot: the free gaps of 30 minutes or more in your calendar from 15 minutes from now to 21:00, between " +
        "sunrise and sunset, inside your limits; the nicest start, 30 to 45 minutes long.",
    from = "Forecast and air quality: Open-Meteo (free, no account), for your place rounded to about 1 km, read at most every 3 hours. Calendar: this phone, read on the phone only. The pick: worked out on this phone.",
    good = "A forecast can be wrong; look outside before you go.",
)

/** Today: the best window while Best hour is on. */
@Composable
fun BestHourCard(s: UiState) {
    val p = s.out.plans
    if (!p.ready || !s.out.on(PlanKeys.S6_ON)) return
    val nav = LocalNav.current
    val a = LocalActs.current
    val now = planNow()
    val wx = p.wx?.takeIf { wxToday(it, now) }
    val open = { nav.open(Daily.ROUTE + "outdoors") }
    when {
        !NetGate.on -> SummaryCard(Icons.Rounded.WbSunny, "Going out", null, state = CardState.Off(NetGate.OFF_WORDS), onClick = open) // 4.14 Z3
        wx == null && !p.place -> SummaryCard(Icons.Rounded.WbSunny, "Going out", null,
            state = CardState.Off("Needs your place for the forecast."), action = CardAction("Allow location") { a.out(OutCmd.Plans(PlanCmd.AskPlace)) }, onClick = open)
        wx == null && p.wxBusy -> SummaryCard(Icons.Rounded.WbSunny, "Going out", null, state = CardState.Loading, onClick = open)
        wx == null -> SummaryCard(Icons.Rounded.WbSunny, "Going out", null, state = CardState.Empty(p.wxError ?: "Reading today's forecast…"), onClick = open)
        else -> {
            val ws = BestHour.windows(wx, now, PlanKeys.limits(s.out))
            val w = ws.firstOrNull() ?: return
            val second = ws.getOrNull(1)
            SummaryCard(
                Icons.Rounded.WbSunny, "Going out", span(w.from, w.to),
                status = if (w.inside) Tone.GOOD to "Inside limits" else Tone.WATCH to "Least bad",
                line = w.reason + (second?.let { " · also ${span(it.from, it.to)}, ${it.reason}" } ?: "") +
                    (if (!w.inside) ". No hour today is inside all your limits." else ""),
                source = "Forecast: Open-Meteo, read ${clockOf(wx.at)}",
                onClick = open,
            )
        }
    }
}

/** Today: the best free slot while Best slot is on, with Remind me. */
@Composable
fun BestSlotCard(s: UiState) {
    val p = s.out.plans
    if (!p.ready || !s.out.on(PlanKeys.T3_ON)) return
    val nav = LocalNav.current
    val a = LocalActs.current
    val now = planNow()
    val open = { nav.open(Daily.ROUTE + "outdoors") }
    val slot = p.slot?.takeIf { it.to > now }
    when {
        !p.calendar -> SummaryCard(Icons.Rounded.EventAvailable, "Best slot today", null,
            state = CardState.Off("Needs your calendar to find a free half hour."), action = CardAction("Allow calendar") { a.out(OutCmd.Plans(PlanCmd.AskCalendar)) }, onClick = open)
        slot == null -> if (p.slotNone != null) SummaryCard(Icons.Rounded.EventAvailable, "Best slot today", null, state = CardState.Empty(p.slotNone), onClick = open)
        else -> SummaryCard(
            Icons.Rounded.EventAvailable, "Best slot today", span(slot.from, slot.to),
            line = "Walk: ${slot.reason}" + if (!s.out.on(PlanKeys.S6_ON)) ". Switch on Best hour to weigh the weather too." else "",
            source = p.remindAt?.let { "Reminder set for ${clockOf(it)}" },
            action = if (p.remindAt == null) CardAction("Remind me 10 minutes before") { a.out(OutCmd.Plans(PlanCmd.RemindSlot)) }
            else CardAction("Cancel the reminder") { a.out(OutCmd.Plans(PlanCmd.CancelSlot)) },
            onClick = open,
        )
    }
}

private fun wxToday(w: WxDay, now: Long): Boolean =
    w.hours.firstOrNull()?.let { Instant.ofEpochMilli(it.t + 6 * 3_600_000L).atZone(planZone).toLocalDate() == Instant.ofEpochMilli(now).atZone(planZone).toLocalDate() } ?: false

/** Activity > Record a route: the two switches and today's best window. */
@Composable
fun BestHourSection(s: UiState) {
    if (s.past || !s.out.plans.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val p = s.out.plans
    val on = s.out.on(PlanKeys.S6_ON)
    val now = planNow()
    Section("Best hour to go out", outInfo()) {
        RowGroup {
            SwitchRow("Best hour to go out", "Today's forecast and air quality for your place, rounded to about 1 km", on, Icons.Rounded.WbSunny) { a.out(OutCmd.Switch(PlanKeys.S6_ON, it)) }
            Divider(56.dp)
            SwitchRow("Best slot today", "A free half hour in your calendar in good weather and daylight", s.out.on(PlanKeys.T3_ON), Icons.Rounded.EventAvailable) { a.out(OutCmd.Switch(PlanKeys.T3_ON, it)) }
        }
        val wx = p.wx?.takeIf { wxToday(it, now) }
        if (on && wx != null) {
            Spacer(Modifier.height(12.dp))
            BestHour.windows(wx, now, PlanKeys.limits(s.out)).forEachIndexed { i, w ->
                ToneLine((if (i == 0) "Best: " else "Also: ") + "${span(w.from, w.to)}, ${w.reason}" + if (!w.inside) " (least bad: no hour is inside all your limits)" else "", if (w.inside) null else Tone.WATCH)
            }
        }
        Spacer(Modifier.height(8.dp))
        TextButton("Hour by hour and your limits") { nav.open(Daily.ROUTE + "outdoors") }
        Note(if (on) "Air Live asks Open-Meteo for the forecast at most every 3 hours, with your place rounded to about 1 km; nothing else about you is sent." else "Off. When on, Air Live asks Open-Meteo for today's forecast at your place rounded to about 1 km.")
    }
}

/** "outdoors": the switches, the windows, hour by hour, your limits and the best slot. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OutdoorsScreen(s: UiState) {
    val a = LocalActs.current
    val p = s.out.plans
    val now = planNow()
    val on = s.out.on(PlanKeys.S6_ON)
    val lim = PlanKeys.limits(s.out)
    LaunchedEffect(Unit) { a.out(OutCmd.Plans(PlanCmd.Refresh)) }
    DetailScreen("Going out today", outInfo()) {
        Section("Switches") {
            RowGroup {
                SwitchRow("Best hour to go out", "Today's forecast and air quality, at most every 3 hours", on, Icons.Rounded.WbSunny) { a.out(OutCmd.Switch(PlanKeys.S6_ON, it)) }
                Divider(56.dp)
                SwitchRow("Best slot today", "A free half hour in your calendar, with a reminder if you want one", s.out.on(PlanKeys.T3_ON), Icons.Rounded.EventAvailable) { a.out(OutCmd.Switch(PlanKeys.T3_ON, it)) }
            }
        }
        val wx = p.wx?.takeIf { wxToday(it, now) }
        if (on) Section("Best windows") {
            when {
                !NetGate.on -> EmptyBlock(NetGate.OFF_WORDS) // 4.14 Z3
                wx == null && !p.place -> EmptyBlock("Needs your place for the forecast. Air Live sends it rounded to about 1 km.", CardAction("Allow location") { a.out(OutCmd.Plans(PlanCmd.AskPlace)) })
                wx == null -> EmptyBlock(if (p.wxBusy) "Reading today's forecast…" else p.wxError ?: "Reading today's forecast…")
                else -> {
                    val ws = BestHour.windows(wx, now, lim)
                    if (ws.isEmpty()) EmptyBlock("No hours left today before 21:00.")
                    ws.forEachIndexed { i, w ->
                        if (i > 0) Spacer(Modifier.height(12.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            T(span(w.from, w.to), AirType.titleL, Modifier.align(Alignment.CenterVertically), maxLines = 1)
                            Box(Modifier.align(Alignment.CenterVertically)) { StatusPill(if (w.inside) Tone.GOOD else Tone.WATCH, if (w.inside) "Inside limits" else "Least bad") }
                        }
                        T(w.reason, AirType.body)
                        BestHour.runOf(wx, now, lim, w)?.takeIf { it.second - it.first > 3 * 3_600_000L }?.let { r ->
                            Note("Inside your limits from ${span(r.first, r.second)}; these are its nicest 2 hours.")
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    Note("Forecast: Open-Meteo, read ${clockOf(wx.at)}." + (wx.sunrise?.let { r -> wx.sunset?.let { st -> " Daylight ${span(r, st)}." } } ?: ""))
                }
            }
        }
        if (on && wx != null) Section("Hour by hour") {
            HourStrip(BestHour.ahead(wx, now), lim)
            Spacer(Modifier.height(8.dp))
            Note("Swipe for later hours. A check = inside every limit you set; a dash = outside at least one. Feels-like temperature, US air quality index, UV, chance of rain.")
        }
        Section("Your limits") {
            RowGroup {
                fun set(k: String, v: Int) = a.out(OutCmd.Pref(k, v.toString()))
                Stepper("Feels like up to", "${lim.feels} °C", "feels-like limit", { set(PlanKeys.S6_FEELS, (lim.feels - 1).coerceAtLeast(10)) }, { set(PlanKeys.S6_FEELS, (lim.feels + 1).coerceAtMost(45)) })
                Divider()
                Stepper("UV index up to", "${lim.uv}", "UV limit", { set(PlanKeys.S6_UV, (lim.uv - 1).coerceAtLeast(1)) }, { set(PlanKeys.S6_UV, (lim.uv + 1).coerceAtMost(11)) })
                Divider()
                Stepper("Air quality index up to", "${lim.aqi}", "air quality limit", { set(PlanKeys.S6_AQI, (lim.aqi - 10).coerceAtLeast(20)) }, { set(PlanKeys.S6_AQI, (lim.aqi + 10).coerceAtMost(300)) })
                Divider()
                Stepper("Chance of rain up to", "${lim.rain} %", "rain limit", { set(PlanKeys.S6_RAIN, (lim.rain - 10).coerceAtLeast(0)) }, { set(PlanKeys.S6_RAIN, (lim.rain + 10).coerceAtMost(100)) })
            }
            Spacer(Modifier.height(8.dp))
            Note("US air quality index: up to 50 good, up to 100 moderate, up to 150 poor for sensitive groups and above that poor for everyone.")
        }
        if (s.out.on(PlanKeys.T3_ON)) Section("Best slot today") {
            val slot = p.slot?.takeIf { it.to > now }
            when {
                !p.calendar -> EmptyBlock("Needs your calendar to find a free half hour. Event times are read on this phone only.", CardAction("Allow calendar") { a.out(OutCmd.Plans(PlanCmd.AskCalendar)) })
                slot == null -> EmptyBlock(p.slotNone ?: "Looking for a free half hour…")
                else -> {
                    T(BestSlot.words(slot, planZone), AirType.bodyStrong)
                    Spacer(Modifier.height(8.dp))
                    if (p.remindAt == null) TonalButton("Remind me 10 minutes before") { a.out(OutCmd.Plans(PlanCmd.RemindSlot)) }
                    else { Note("Reminder set for ${clockOf(p.remindAt)}. It comes even with One notification a day on: you asked for it."); TextButton("Cancel the reminder") { a.out(OutCmd.Plans(PlanCmd.CancelSlot)) } }
                }
            }
        }
    }
}

/** The hours ahead side by side: hour, feels-like, air, UV, rain, and a check or a dash with what breaks. */
@Composable
private fun HourStrip(hours: List<WxHour>, lim: OutLimits) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        hours.forEach { h ->
            val ok = BestHour.inside(h, lim)
            val br = BestHour.breaks(h, lim)
            Column(
                Modifier.widthIn(min = 84.dp).clip(Radius.md).background(if (ok) air.accentC else air.surface2).padding(vertical = 10.dp, horizontal = 6.dp)
                    .clearAndSetSemantics {
                        contentDescription = "${Fmt.clock(h.hour * 60)}: " + listOfNotNull(
                            (h.feelsC ?: h.tempC)?.let { "feels ${it.roundToInt()} degrees" }, h.aqi?.let { "air ${BestHour.airWord(it)}" },
                            h.uv?.let { "UV ${it.roundToInt()}" }, h.rainPct?.let { "rain ${it.roundToInt()} percent" },
                        ).joinToString(", ") + if (ok) ". Inside your limits." else ". Outside: ${br.joinToString(", ")}."
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val fg = if (ok) air.onAccentC else air.text
                T(Fmt.clock(h.hour * 60), AirType.label, color = fg, maxLines = 1)
                Icon(if (ok) Icons.Rounded.Check else Icons.Rounded.Remove, null, Modifier.size(20.dp), tint = fg)
                T((h.feelsC ?: h.tempC)?.let { "${it.roundToInt()}\u00A0°C" } ?: "–", AirType.bodyStrong, color = fg, maxLines = 1)
                T(h.aqi?.let { "air ${it.roundToInt()}" } ?: "air –", AirType.secondary, color = fg, maxLines = 1)
                T(h.uv?.let { "UV ${it.roundToInt()}" } ?: "UV –", AirType.secondary, color = fg, maxLines = 1)
                T(h.rainPct?.let { "rain ${it.roundToInt()}%" } ?: "rain –", AirType.secondary, color = fg, maxLines = 1)
                if (h.dark) T("dark", AirType.secondary, color = fg)
            }
        }
    }
}

// ---------------------------------------------------------------- U3 tomorrow's one promise

private val promiseInfo = InfoText(
    what = "One promise for tomorrow with a time. The band and the phone check it the day after; how often you keep them is the only number.",
    how = "Walk at a time: ${Fmt.count(Promises.WALK_STEPS)} or more of your band's steps in the hour from 15 minutes before it. Circuit at a time: a circuit started in Air Live within an hour of it. " +
        "In bed by a time: the night your band recorded started no later than 15 minutes after it. A promise not yet checked can be changed; never more than one a day. The kept rate counts the last ${Promises.KEEP} checked.",
    from = "Your band's steps and nights, circuits done in Air Live. Checked on this phone.",
)

/** Today: today's promise and its check; from 17:00, tomorrow's to pick. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PromiseCard(s: UiState) {
    val p = s.out.plans
    if (!p.ready) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val t = Instant.ofEpochMilli(planNow()).atZone(planZone)
    val today = t.toLocalDate()
    val tp = p.promises.firstOrNull { it.date == today }
    val tomorrow = p.promises.firstOrNull { it.date == today.plusDays(1) }
    val ask = t.hour * 60 + t.minute >= Promises.ASK_FROM
    if (tp == null && !ask) return
    var editing by rememberSaveable { mutableStateOf(false) }
    PlanPanel(Icons.Rounded.TaskAlt, "Your one promise") {
        if (tp != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T("Today: ${tp.words}", AirType.bodyStrong, Modifier.weight(1f))
                when (tp.kept) {
                    true -> StatusPill(Tone.GOOD, "Kept")
                    false -> StatusPill(Tone.WATCH, "Not kept")
                    null -> {}
                }
            }
            T(tp.detail ?: p.promiseWhy ?: "Checked after its time by your band.", AirType.secondary, color = air.text2)
        }
        if (ask) {
            if (tp != null) Spacer(Modifier.height(16.dp))
            if (tomorrow != null && !editing) {
                T("Tomorrow: ${tomorrow.words}", AirType.bodyStrong)
                Row {
                    TextButton("Change") { editing = true }
                    TextButton("Remove") { a.out(OutCmd.Plans(PlanCmd.DropPromise)) }
                }
            } else {
                var kind by rememberSaveable { mutableStateOf(PromiseKind.WALK.code) }
                val k = PromiseKind.of(kind) ?: PromiseKind.WALK
                val usualBed = s.insight?.rhythm?.bedMed?.let { Math.floorMod(it + 720, 1440) }
                val choices = Promises.choices(k, usualBed)
                var at by rememberSaveable(kind) { mutableStateOf(tomorrow?.takeIf { it.kind == k }?.min ?: choices[choices.size / 2]) }
                T("Tomorrow's one promise", AirType.bodyStrong)
                Note("Pick one thing with a time. The sensors check it the day after.")
                Spacer(Modifier.height(8.dp))
                ChoiceChips(PromiseKind.entries.map { it.words }, PromiseKind.entries.indexOf(k)) { kind = PromiseKind.entries[it].code }
                Spacer(Modifier.height(4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (m in (choices + at).distinct().sorted()) Chip(Fmt.clock(m), m == at) { at = m }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTarget(Icons.Rounded.Remove, "15 minutes earlier") { at = Math.floorMod(at - 15, 1440) }
                    T(Fmt.clock(at), AirType.bodyStrong)
                    IconTarget(Icons.Rounded.Add, "15 minutes later") { at = Math.floorMod(at + 15, 1440) }
                }
                Spacer(Modifier.height(4.dp))
                FilledButton("Promise ${k.words.lowercase()} ${Fmt.clock(at)}", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Plans(PlanCmd.MakePromise(k, at))); editing = false }
            }
        }
        val (kept, of) = Promises.rate(p.promises)
        if (of > 0) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Open your promises") { nav.open(Daily.ROUTE + "promises") }, verticalAlignment = Alignment.CenterVertically) {
                T("Kept $kept of $of", AirType.body, Modifier.weight(1f))
                Icon(Icons.Rounded.ChevronRight, null, Modifier.size(24.dp), tint = air.text2)
            }
        }
    }
}

/** "promises": the kept rate and every promise with what the sensors saw. */
@Composable
private fun PromisesScreen(s: UiState) {
    val p = s.out.plans
    val (kept, of) = Promises.rate(p.promises)
    val today = Instant.ofEpochMilli(planNow()).atZone(planZone).toLocalDate()
    DetailScreen("Your promises", promiseInfo) {
        Section("Kept") {
            if (of == 0) { EmptyBlock("No promise checked yet. From 17:00, Today asks for tomorrow's."); return@Section }
            ValueUnit("$kept", "of $of", AirType.numL)
            Note(if (of < Promises.KEEP) "All $of promises checked so far." else "The last ${Promises.KEEP} promises checked.")
        }
        if (p.promises.isNotEmpty()) Section("Each promise") {
            RowGroup {
                p.promises.reversed().take(30).forEachIndexed { i, pr ->
                    if (i > 0) Divider()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            T("${Fmt.date(pr.date, today)} · ${pr.words}", AirType.body)
                            T(pr.detail ?: "Not checked yet", AirType.secondary, color = air.text2)
                        }
                        when (pr.kept) {
                            true -> StatusPill(Tone.GOOD, "Kept")
                            false -> StatusPill(Tone.WATCH, "Not kept")
                            null -> StatusPill(Tone.NEUTRAL, "Open")
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------- U4 the floor

private fun floorInfo(cfg: FloorCfg) = InfoText(
    what = "Your minimum day: ${Floor.words(cfg)}. The calendar marks each day that met it. After a miss, Today leads with one rule: never miss twice.",
    how = "A day meets the floor when every part you set is met: your band's steps that day, circuits done in Air Live that day, and minutes in bed in the night that ended that morning. " +
        "A part set to 0 is not part of it. A day with a part not in from the band is left open, not missed. The run counts floor days in a row up to today.",
    from = "Your band's steps and nights, circuits done in Air Live. Counted on this phone.",
)

/** Today: only after a miss (yesterday under the floor, today not there yet). */
@Composable
fun FloorCard(s: UiState) {
    if (!floorLeads(s)) return
    val nav = LocalNav.current
    val p = s.out.plans
    val cfg = PlanKeys.floor(s.out)
    val t = p.floor.last()
    val y = p.floor.firstOrNull { it.date == t.date.minusDays(1) } ?: return
    val steps = t.steps
    SummaryCard(
        Icons.Rounded.TrackChanges, "Your floor", if (cfg.steps > 0) steps?.let { Fmt.count(it) } ?: "–" else null, if (cfg.steps > 0) "of ${Fmt.count(cfg.steps)} steps today" else "",
        status = Tone.WATCH to "Missed yesterday",
        line = "Yesterday: ${y.short.joinToString(", ")}. Never miss twice: ${Floor.words(cfg)} today.",
        progress = if (cfg.steps > 0 && steps != null) (steps.toFloat() / cfg.steps).coerceIn(0f, 1f) else null,
    ) { nav.open("records") }
}

/** Trends > Records and streaks: the floor, its parts, the run and the month calendar. */
@Composable
fun FloorSection(s: UiState) {
    if (s.past || !s.out.plans.ready) return
    val a = LocalActs.current
    val p = s.out.plans
    val cfg = PlanKeys.floor(s.out)
    Section("Your floor", floorInfo(cfg)) {
        if (p.floor.isEmpty()) { Note("Counting your days…"); return@Section }
        val today = p.floor.last().date
        val run = Floor.run(p.floor, today)
        ValueUnit("$run", if (run == 1) "floor day in a row" else "floor days in a row", AirType.numL)
        val last30 = p.floor.filter { !it.date.isBefore(today.minusDays(30)) && it.date.isBefore(today) }
        T("Met ${last30.count { it.met == true }} of the last ${last30.size} days" + last30.count { it.met == null }.let { if (it > 0) " ($it with no data)" else "" }, AirType.body)
        if (Floor.leads(p.floor, today)) {
            Spacer(Modifier.height(4.dp))
            ToneLine("Yesterday was under your floor (${p.floor.firstOrNull { it.date == today.minusDays(1) }?.short?.joinToString(", ")}). Never miss twice.", Tone.WATCH)
        }
        Spacer(Modifier.height(12.dp))
        FloorMonth(p.floor, today)
        Spacer(Modifier.height(16.dp))
        T("Your minimum day", AirType.titleS)
        Spacer(Modifier.height(8.dp))
        RowGroup {
            fun set(k: String, v: Int) = a.out(OutCmd.Pref(k, v.toString()))
            Stepper("Steps", if (cfg.steps == 0) "Off" else Fmt.count(cfg.steps), "steps on your floor",
                if (cfg.steps > 0) { { set(PlanKeys.U4_STEPS, cfg.steps - 500) } } else null, { set(PlanKeys.U4_STEPS, (cfg.steps + 500).coerceAtMost(30_000)) })
            Divider()
            Stepper("Circuits", if (cfg.circuits == 0) "Off" else "${cfg.circuits}", "circuits on your floor",
                if (cfg.circuits > 0) { { set(PlanKeys.U4_CIRCUITS, cfg.circuits - 1) } } else null, { set(PlanKeys.U4_CIRCUITS, (cfg.circuits + 1).coerceAtMost(5)) })
            Divider()
            Stepper("In bed", if (cfg.bedMin == 0) "Off" else Fmt.dur(cfg.bedMin), "hours in bed on your floor",
                if (cfg.bedMin > 0) { { set(PlanKeys.U4_BED, cfg.bedMin - 30) } } else null, { set(PlanKeys.U4_BED, (cfg.bedMin + 30).coerceAtMost(12 * 60)) })
        }
        Spacer(Modifier.height(8.dp))
        Note("Off = not part of your floor. A small floor you meet every day beats a big one you miss.")
    }
}

/** A month of floor days: a check for met, a dash for missed, nothing for no data; today ringed. */
@Composable
private fun FloorMonth(days: List<FloorDay>, today: LocalDate) {
    val by = days.associateBy { it.date }
    val first = YearMonth.from(days.first().date)
    val last = YearMonth.from(today)
    var month by rememberSaveable { mutableStateOf(last.toString()) }
    val m = YearMonth.parse(month)
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (m > first) IconTarget(Icons.Rounded.ChevronLeft, "Previous month") { month = m.minusMonths(1).toString() } else Spacer(Modifier.size(48.dp))
            T("${m.month.getDisplayName(TextStyle.FULL, Locale.UK)} ${m.year}", AirType.titleS, Modifier.weight(1f), align = TextAlign.Center)
            if (m < last) IconTarget(Icons.Rounded.ChevronRight, "Next month") { month = m.plusMonths(1).toString() } else Spacer(Modifier.size(48.dp))
        }
        Row(Modifier.fillMaxWidth()) {
            for (i in 1..7) T(java.time.DayOfWeek.of(i).getDisplayName(TextStyle.SHORT, Locale.UK), AirType.secondary, Modifier.weight(1f), air.text2, align = TextAlign.Center)
        }
        val off = m.atDay(1).dayOfWeek.value - 1
        val n = m.lengthOfMonth()
        for (r in 0 until (off + n + 6) / 7) Row(Modifier.fillMaxWidth()) {
            for (c in 0..6) {
                val k = r * 7 + c - off
                if (k !in 0 until n) { Spacer(Modifier.weight(1f).height(52.dp)); continue }
                val d = m.atDay(k + 1)
                val fd = by[d]
                val word = when (fd?.met) { true -> "met"; false -> "missed: " + fd.short.joinToString(", "); null -> if (d.isAfter(today)) "ahead" else "no data" }
                Column(
                    Modifier.weight(1f).height(52.dp).semantics(mergeDescendants = true) { contentDescription = "${Fmt.dayMonth(d)}, $word" },
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier.size(30.dp).clip(CircleShape).background(if (fd?.met == true) air.accentC else Color.Transparent)
                            .then(if (d == today) Modifier.border(1.dp, air.outline, CircleShape) else Modifier),
                        contentAlignment = Alignment.Center,
                    ) {
                        T("${d.dayOfMonth}", AirType.secondary, color = if (fd?.met == true) air.onAccentC else if (d.isAfter(today)) air.text2 else air.text)
                    }
                    Box(Modifier.height(16.dp), contentAlignment = Alignment.Center) {
                        when (fd?.met) {
                            true -> Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = air.good)
                            false -> Icon(Icons.Rounded.Remove, null, Modifier.size(16.dp), tint = air.watch)
                            null -> {}
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Note("A check = floor met, a dash = missed, empty = no data from the band.")
    }
}

// ---------------------------------------------------------------- U10 one notification a day

/** Settings > Alerts and reminders: the mode, its time, what still comes and the last one sent. */
@Composable
fun OneADaySection(s: UiState) {
    if (!s.out.plans.ready) return
    val a = LocalActs.current
    val p = s.out.plans
    val on = s.out.on(PlanKeys.U10_ON)
    val at = s.out.int(PlanKeys.U10_AT, PlanKeys.U10_DEFAULT)
    Section("One notification a day") {
        RowGroup {
            SwitchRow("One notification a day", "Only the one most useful line, once a day", on, Icons.Rounded.NotificationsActive) { a.out(OutCmd.Switch(PlanKeys.U10_ON, it)) }
        }
        if (on) {
            Spacer(Modifier.height(12.dp))
            T("When", AirType.label, color = air.text2)
            Spacer(Modifier.height(4.dp))
            val times = listOf(7 * 60, 8 * 60, 9 * 60, 12 * 60, 18 * 60)
            val opts = (times + at).distinct().sorted()
            ChoiceChips(opts.map { Fmt.clock(it) }, opts.indexOf(at)) { a.out(OutCmd.Pref(PlanKeys.U10_AT, opts[it].toString())) }
        }
        Spacer(Modifier.height(8.dp))
        Note("It picks a fix for your band or tonight's data first, then today's promise, then Today's headline; nothing worth saying, nothing sent. " +
            "Held while it is on: the morning brief, reminders, the still alert, move nudges, the tilt guard and the evening reminders. " +
            "Still sent when they happen: heart alerts, the wake window alarm and a slot reminder you set yourself.")
        p.sent?.let { Spacer(Modifier.height(4.dp)); Note("Last: $it") }
    }
}
