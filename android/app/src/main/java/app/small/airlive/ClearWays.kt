package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.Work
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.roundToInt

// 4.10 fork B on screen (places and moving): T1 office days against home days (Trends card, its screen "x410:ways/daykinds"),
// T4 when to leave (Today's trail and places, after Commute), T5 your usual walking speed (Heart > Fitness in full, Activity >
// Steps as one line), S5 what heat costs you (Activity > Workouts, its screen "x410:ways/heat").

private const val R_KINDS = X410.ROUTE + "ways/daykinds"
private const val R_HEAT = X410.ROUTE + "ways/heat"

private val KINDS_INFO = InfoText(
    what = "Your office days against your home days: steps, sitting, stressed minutes, heart rate and that night's sleep for each kind of day.",
    how = "Each finished day of the last ${DayKindMath.WINDOW} gets a kind from where the day's trail placed you: an office day has " +
        "${DayKindMath.OFFICE_MIN / 60} hours or more at Work; a home day has no time at Work and spends most of its placed time between " +
        "08:00 and 20:00 at Home; the rest are other days. A day needs ${DayKindMath.KNOWN_MIN / 60} hours of 08:00-20:00 placed, else " +
        "it is not counted. A day with no trail is placed by Wi-Fi places where they cover it (the time the phone was on your " +
        "named places' Wi-Fi, kept with Air Live closed too). A day with neither counts as home when the day before ended at " +
        "Home and the day after began there (within ${DayKindMath.CARRY_DAYS} days): the trail records nothing while the phone " +
        "stays put. Work and Home are the " +
        "places you named, else the ones found from your stays. Sitting blocks are still stretches of 20 minutes or more on days " +
        "with 8 hours of band wear, sleep and rides left out. Office and home days are compared from ${DayKindMath.MIN_KIND} days of " +
        "each: Welch's test on each number, corrected for testing five at once. Tagged days are left out.",
    from = "The day's trail, Wi-Fi places and your places, your band's days and minutes, all on this phone. Worked out by Air Live.",
    good = "A link in your own days, not a cause: office days may also be the days you sleep less the night before.",
)

private val LEAVE_INFO = InfoText(
    what = "When to leave: your trips between home and work by the time you set off, in 15-minute steps.",
    how = "Each trip from Home to Work or back on the day's trail (the last 60 days) is filed under the quarter hour you left in. A " +
        "time shows from ${LeaveMath.MIN_TRIPS} trips: its average door-to-door minutes and your band's average heart rate on the way " +
        "(from ${LeaveMath.MIN_HR} trips with one). The tip sets your most used time against the quickest other time with " +
        "${LeaveMath.MIN_TRIPS} trips, when it saves ${LeaveMath.MIN_SAVE} minutes or more.",
    from = "The day's trail, your Home and Work, and your band's heart rate. Worked out by Air Live.",
    good = "Traffic changes day to day: a link, not a cause. A quicker time may also be a lighter day of the week.",
)

private val WALK_INFO = InfoText(
    what = "Your usual walking speed: the middle speed of your everyday walking, month by month, from the day's trail.",
    how = "Walking parts of the day's trail are cut into stretches wherever you pause (under ${Fmt.num(WalkMath.PAUSE_MPS, 1)} m/s " +
        "between fixes), a fix is missing for a minute or a fix is worse than ${WalkMath.ACC.roundToInt()} m. A stretch counts from " +
        "${WalkMath.MIN_SECS / 60} minutes at ${Fmt.num(WalkMath.MIN_KMH, 0)} to ${Fmt.num(WalkMath.MAX_KMH, 1)} km/h: its distance over " +
        "its time. A month's speed is the middle of its stretches, each weighted by its minutes, from ${WalkMath.MIN_N} stretches.",
    from = "This phone's GPS on the day's trail. Measured by the phone, the middle worked out by Air Live.",
    good = "It tends to fall when you are tired or unwell and rise as you get fitter; crowds, hills and company change it too.",
)

private val HEAT_INFO = InfoText(
    what = "What heat costs you: how many more beats a minute your heart runs at the same pace when the hour is 5 °C warmer.",
    how = "Each saved walk or run (your recordings and the trail's own) is read minute by minute after its first " +
        "${HeatMath.WARM_MIN} minutes. Steady minutes are within ${(HeatMath.STEADY_PCT * 100).roundToInt()} % of its middle speed, in " +
        "runs of ${HeatMath.STEADY_RUN} or more; the session keeps their average pace and your band's average heart rate (from " +
        "${HeatMath.MIN_BPM_MIN} minutes). The hour's temperature comes from the weather kept for Places, else the free hourly " +
        "record for that place. Sessions are grouped by walking or running and pace in ${Fmt.num(HeatMath.BAND_KMH, 1)} km/h steps; in a " +
        "group with ${HeatMath.MIN_N} sessions over ${HeatMath.MIN_SPAN.roundToInt()}\u00A0°C or more, a straight line through heart rate " +
        "against temperature gives its slope, shown per 5 °C. After ${HeatMath.HOT_N} sessions at ${HeatMath.HOT_C.roundToInt()}\u00A0°C or " +
        "more, the slope of the earlier half is set against the later half.",
    from = "Your saved walks and runs, your band's heart rate and steps, and the hour's outdoor temperature. Worked out by Air Live.",
    good = "Sun, wind, hills and tiredness move your heart too, and the temperature is the hour's, not the street's.",
)

private fun zone(): ZoneId = ZoneId.systemDefault()

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private fun monthWord(m: YearMonth, short: Boolean = false): String =
    m.month.getDisplayName(if (short) DateStyle.SHORT else DateStyle.FULL, Locale.UK).let { if (short) it.take(3) else it }

private fun days(n: Int) = "$n day${if (n == 1) "" else "s"}"

// ---------------------------------------------------------------- T1 on Trends

/** Trends: T1 office days against home days. */
@Composable
fun DayKindTrendsCard(s: UiState) {
    // like the other 4.10 parts: nothing until the part has started (it works its numbers out right after)
    if (!s.out.ways.ready) return
    val nav = LocalNav.current
    val w = s.out.ways
    val k = w.kinds
    val steps = k?.rows?.firstOrNull { it.metric == KindMetric.STEPS }?.diff
    val stress = k?.rows?.firstOrNull { it.metric == KindMetric.STRESS }?.diff
    val state = when {
        !w.ready || w.at == 0L -> CardState.Loading
        !s.trail.cfg.on && (k == null || k.office + k.home == 0) -> CardState.Off("Needs WORKOUTS > Trails on")
        k == null || !k.workKnown -> CardState.Empty("Shows once Work is named or found in WORKOUTS > Trails")
        steps == null -> CardState.Empty("Shows from ${DayKindMath.MIN_KIND} office and ${DayKindMath.MIN_KIND} home days · so far ${k.office} office, ${k.home} home")
        else -> CardState.Normal
    }
    val stepsR = steps?.let { (kotlin.math.abs(it) / 100).roundToInt() * 100 }
    SummaryCard(
        Icons.Rounded.Work, "Office and home days", stepsR?.let { Fmt.count(it) },
        steps?.let { if (it < 0) "fewer steps on office days" else "more steps on office days" } ?: "",
        line = k?.let { kk ->
            listOfNotNull(
                stress?.let { d -> d.roundToInt().let { r -> if (r == 0) "About the same stressed minutes" else "${kotlin.math.abs(r)} ${if (r < 0) "fewer" else "more"} stressed minutes" } },
                "${kk.office} office and ${kk.home} home days",
            ).joinToString(" · ")
        },
        state = state,
    ) { nav.open(R_KINDS) }
}

@Composable
private fun DayKindScreen(s: UiState) {
    val k = s.out.ways.kinds
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("Office and home days", KINDS_INFO) {
        if (k == null) { EmptyBlock(if (s.out.ways.at == 0L) "Working your days out…" else "Shows once WORKOUTS > Trails has days."); return@DetailScreen }
        if (!s.trail.cfg.on && !s.trail.wifiLog.on) { Note("WORKOUTS > Trails is off: no new days are placed until it is on again."); Gap(8) }
        if (!k.workKnown || !k.homeKnown) {
            Note(if (!k.workKnown) "Name Work in WORKOUTS > Trails (or spend weekdays there) to tell office days." else "Name Home in WORKOUTS > Trails to tell home days.")
            Gap(8)
        }
        Section("Your days by kind") {
            k.lead?.let { T("$it.", AirType.bodyStrong); Gap(8) }
            ValueRows(listOfNotNull(
                Triple("Office days", "${DayKindMath.OFFICE_MIN / 60} h or more at Work", "${k.office}"),
                Triple("Home days", "No time at Work, most of the day at Home", "${k.home}"),
                Triple("Other days", "Out, travelling, somewhere else", "${k.other}"),
                Triple("Not counted", "No trail, or too little of the day placed", "${k.unknown}"),
                k.tagged.takeIf { it > 0 }?.let { Triple("Tagged days", "Left out (sick, travel and the like)", "$it") },
                k.byWifi.takeIf { it > 0 }?.let { Triple("Placed by Wi-Fi", "No trail that day: your places' Wi-Fi told the kind", "$it") },
            ))
            if (k.lead == null) { Gap(8); Note("The comparison shows from ${DayKindMath.MIN_KIND} office and ${DayKindMath.MIN_KIND} home days: so far ${k.office} office, ${k.home} home.") }
        }
        Section("Side by side") {
            ValueRows(k.rows.map { r ->
                // day counts only where a value is missing on some days (the totals are in the section above)
                fun n(a: KindAvg, of: Int) = if (a.n == of) "" else " (${days(a.n)})"
                val o = r.office?.let { "office ${r.metric.fmt(it.mean)}${n(it, k.office)}" } ?: "office –"
                val h = r.home?.let { "home ${r.metric.fmt(it.mean)}${n(it, k.home)}" } ?: "home –"
                val ot = r.other?.let { ", other ${r.metric.fmt(it.mean)}${n(it, k.other)}" } ?: ""
                if (r.office == null && r.home == null && r.other == null) return@map Triple(r.metric.label, "None on record yet", "–")
                val diff = r.diff?.let { d ->
                    val v = if (r.metric == KindMetric.SITTING) Fmt.change(d, 1) else if (r.metric == KindMetric.STRESS || r.metric == KindMetric.SLEEP) Fmt.change(d) + " min" else if (r.metric == KindMetric.HEART) Fmt.change(d) + " bpm" else Fmt.change((d / 100).roundToInt() * 100.0)
                    v
                } ?: "–"
                val p = r.p?.let { " · ${if (r.clear) "clear" else "could be chance"} (${Chance.pWords(it)})" } ?: ""
                Triple(r.metric.label, "$o, $h$ot$p", diff)
            })
            Gap(8)
            Note("The number on the right is office days minus home days. A link in your own days, not a cause.")
        }
        val recent = k.days.filter { it.kind != null }.sortedByDescending { it.date }.take(10)
        if (recent.isNotEmpty()) Section("Recent days") {
            ValueRows(recent.map { d ->
                val sub = when {
                    d.carried -> "No trail: carried from the days around it"
                    d.wifi && d.kind == DayKind.OFFICE -> "By Wi-Fi: ${Fmt.dur(d.workMin)} at Work"
                    d.wifi -> "By Wi-Fi: ${Fmt.dur(d.homeMin)} of ${Fmt.dur(d.knownMin)} at Home, 08:00-20:00"
                    d.kind == DayKind.OFFICE -> "${Fmt.dur(d.workMin)} at Work"
                    else -> "${Fmt.dur(d.homeMin)} of ${Fmt.dur(d.knownMin)} placed at Home, 08:00-20:00"
                }
                Triple(Fmt.date(d.date, today), sub, d.kind!!.word)
            })
        }
    }
}

// ---------------------------------------------------------------- T4 after Commute

/** Activity > Today's trail and places, right after Commute: T4 when to leave. */
@Composable
fun LeaveTimeSection(s: UiState) {
    val cm = s.trail.commutes
    if (cm.isEmpty()) return
    val plan = remember(cm) { LeaveMath.plan(cm, zone()) }
    Section("When to leave", LEAVE_INFO) {
        plan.tips.forEach { T(LeaveMath.words(it), AirType.body); Gap(8) }
        var any = false
        for (w in listOf(true, false)) {
            val ok = plan.slots.filter { it.toWork == w && it.trips >= LeaveMath.MIN_TRIPS }
            if (ok.isEmpty()) continue
            any = true
            T(if (w) "To work" else "Home", AirType.label, color = air.text2)
            Gap(4)
            ValueRows(ok.map { sl ->
                Triple("Leaving ${LeaveMath.span(sl.slot)}", "${sl.trips} trips" + (sl.hr?.let { " · heart ${Fmt.bpm(it)} on the way" } ?: ""), Fmt.dur(sl.avgMin.roundToInt()))
            })
            Gap(8)
        }
        if (!any) {
            val top = plan.slots.maxByOrNull { it.trips }
            Note("A time to leave shows from ${LeaveMath.MIN_TRIPS} trips that left in the same quarter hour" +
                (top?.let { "; the most so far is ${it.trips} (${if (it.toWork) "to work" else "home"} at ${Fmt.clock(it.slot)})" } ?: "") + ".")
        } else if (plan.tips.isEmpty()) Note("No other time is ${LeaveMath.MIN_SAVE} minutes quicker yet.")
        Gap(4)
        Note("Traffic changes day to day: a link, not a cause.")
    }
}

// ---------------------------------------------------------------- T5 on Fitness and Steps

/** T5 your usual walking speed: Heart > Fitness in full ([full] = true), Activity > Steps as one line or nothing. */
@Composable
fun WalkSpeedSection(s: UiState, full: Boolean) {
    if (!s.out.ways.ready) return
    val w = s.out.ways.walk
    val today = LocalDate.now(LocalClock.current)
    val thisM = YearMonth.from(today)
    if (!full) {
        val cur = w?.months?.firstOrNull { it.month == thisM && it.kmh != null } ?: return
        val prev = w.months.firstOrNull { it.month == thisM.minusMonths(1) && it.kmh != null }
        Section("Usual walking speed", WALK_INFO) {
            ValueRows(listOf(Triple(
                "This month", "${cur.n} walking stretches" + (prev?.let { " · ${monthWord(it.month)} ${Fmt.num(it.kmh!!, 1)}$KMH" } ?: ""),
                "${Fmt.num(cur.kmh!!, 1)}$KMH",
            )))
        }
        return
    }
    Section("Usual walking speed", WALK_INFO) {
        when {
            w == null -> { Note(if (s.out.ways.at == 0L) "Working your walks out…" else "Shows once WORKOUTS > Trails is on and you walk."); return@Section }
            w.stretches == 0 -> { Note(if (s.trail.cfg.on) "No walking stretch of ${WalkMath.MIN_SECS / 60} minutes on your trail yet." else "Needs WORKOUTS > Trails on: your walks come from the day's trail."); return@Section }
        }
        val w2 = w!!
        val ms = w2.months.takeLast(12)
        val shown = ms.filter { it.kmh != null }
        if (shown.isEmpty()) {
            Note("A month's speed shows from ${WalkMath.MIN_N} walking stretches: ${ms.lastOrNull()?.n ?: 0} so far this month.")
            return@Section
        }
        val last = shown.last()
        ValueUnit(Fmt.num(last.kmh!!, 1), "km/h, ${monthWord(last.month)}")
        val before = shown.dropLast(1).lastOrNull()
        T(
            "From ${last.n} stretches, ${Fmt.dur(last.minutes)} of walking" + (before?.let { b ->
                val d = last.kmh - b.kmh!!
                " · ${if (kotlin.math.abs(d) < 0.05) "the same as" else "${Fmt.num(kotlin.math.abs(d), 1)}$KMH ${if (d > 0) "faster than" else "slower than"}"} ${monthWord(b.month)}"
            } ?: ""),
            AirType.body, color = air.text2,
        )
        Gap()
        HeartScrubChart(
            ChartData(
                ChartKind.BARS, ms.map { it.kmh }, ms.map { "${monthWord(it.month, true)} ${it.month.year} · ${it.n} stretches" },
                ms.indices.map { it to monthWord(ms[it].month, true) }.filterIndexed { i, _ -> ms.size <= 6 || i % 2 == (ms.size - 1) % 2 },
                "km/h", { Fmt.num(it, 1) + " km/h" },
                "Usual walking speed by month: " + ms.joinToString(", ") { "${monthWord(it.month)} " + (it.kmh?.let { v -> Fmt.num(v, 1) + " km/h" } ?: "too few stretches") } + ".",
            ),
            160.dp,
        )
        Gap(8)
        Note("A month with fewer than ${WalkMath.MIN_N} stretches shows no bar.")
    }
}

// ---------------------------------------------------------------- S5 on Workouts

/** Activity > Workouts, at the end: S5 what heat costs you. */
@Composable
fun HeatCostSection(s: UiState) {
    if (!s.out.ways.ready) return
    val nav = LocalNav.current
    val h = s.out.ways.heat
    Section("What heat costs you", HEAT_INFO) {
        if (h == null) { Note(if (s.out.ways.at == 0L) "Working your walks and runs out…" else "Shows once a walk or run is saved."); return@Section }
        val m = h.main
        if (m == null) {
            val most = h.bands.maxByOrNull { it.n }
            Note(when {
                h.sessions.isEmpty() -> "Shows from your saved walks and runs with the band's heart rate: none with a steady part yet."
                most == null -> "Your walks and runs need the hour's temperature: switch on the weather in WORKOUTS > Trails > Places tools. ${h.noTemp} without one so far."
                else -> "Shows from ${HeatMath.MIN_N} sessions at one pace, spread over ${HeatMath.MIN_SPAN.roundToInt()}\u00A0°C or more: so far ${most.n} (${HeatMath.bandWords(most)}, ${Fmt.num(most.lo)} to ${Fmt.num(most.hi)}\u00A0°C)."
            })
        } else {
            val c = m.cost5!!
            ValueUnit(Fmt.change(c.toDouble()), "bpm per 5 °C warmer")
            T("${cap(HeatMath.bandWords(m))}: ${m.n} sessions from ${Fmt.num(m.lo)} to ${Fmt.num(m.hi)}\u00A0°C.", AirType.body, color = air.text2)
            val t = m.trend
            if (t != null) {
                Gap(8)
                T(
                    if (t.falling) "Falling: the earlier half of these sessions cost ${Fmt.change(t.first.toDouble())} bpm per 5 °C, the later half ${Fmt.change(t.second.toDouble())}."
                    else "Not falling yet: the earlier half cost ${Fmt.change(t.first.toDouble())} bpm per 5 °C, the later half ${Fmt.change(t.second.toDouble())}.",
                    AirType.body,
                )
            } else if (m.hot > 0) {
                Gap(8)
                Note(
                    if (m.hot >= HeatMath.HOT_N) "Whether the cost is falling needs each half of these sessions to span ${HeatMath.MIN_SPAN.roundToInt()}\u00A0°C over ${HeatMath.MIN_N} sessions."
                    else "Whether the cost is falling shows after ${HeatMath.HOT_N} sessions at ${HeatMath.HOT_C.roundToInt()}\u00A0°C or more: ${m.hot} so far.",
                )
            }
        }
        Gap(8)
        RowGroup { ListRow("Each pace and session", "${h.sessions.size} walks and runs with a steady part", Icons.Rounded.Thermostat, chevron = true) { nav.open(R_HEAT) } }
    }
}

@Composable
private fun HeatScreen(s: UiState) {
    val h = s.out.ways.heat
    val today = LocalDate.now(LocalClock.current)
    DetailScreen("What heat costs you", HEAT_INFO) {
        if (h == null || h.sessions.isEmpty()) { EmptyBlock("Shows from your saved walks and runs with the band's heart rate."); return@DetailScreen }
        for (b in h.bands.sortedByDescending { it.n }) Section(cap(HeatMath.bandWords(b))) {
            if (b.cost5 != null) T("${HeatMath.costWords(b.cost5)}: ${b.n} sessions, ${Fmt.num(b.lo)} to ${Fmt.num(b.hi)}\u00A0°C.", AirType.body)
            else Note("${b.n} session${if (b.n == 1) "" else "s"}, ${Fmt.num(b.lo)} to ${Fmt.num(b.hi)}\u00A0°C: the line needs ${HeatMath.MIN_N} sessions spread over ${HeatMath.MIN_SPAN.roundToInt()}\u00A0°C or more.")
            Gap(8)
            Panel { HeatDots(b) }
        }
        if (h.noTemp > 0) Note("${h.noTemp} walk${if (h.noTemp == 1) "" else "s"} or run${if (h.noTemp == 1) "" else "s"} without the hour's temperature ${if (h.noTemp == 1) "is" else "are"} left out.")
        Section("Sessions") {
            ValueRows(h.sessions.sortedByDescending { it.start }.take(20).map { x ->
                val d = java.time.Instant.ofEpochMilli(x.start).atZone(zone()).toLocalDate()
                Triple(
                    "${Fmt.date(d, today)} · ${x.kind.one}",
                    "${Fmt.num(x.kmh, 1)} km/h for ${Fmt.dur(x.steadyMin)} steady" + (x.tempC?.let { " · ${Fmt.num(it)}\u00A0°C" } ?: " · no temperature"),
                    Fmt.bpm(x.bpm),
                )
            })
        }
    }
}

private fun cap(t: String) = t.replaceFirstChar { it.uppercase() }

/** " km/h" that never breaks inside or from its number (a no-break space, word joiners round the slash). */
private const val KMH = " km⁠/⁠h"

/** S5: each session of a pace band as a dot (temperature across, heart rate up), the fitted line where there is one. */
@Composable
private fun HeatDots(b: HeatBand) {
    val c = air
    val tm = rememberTextMeasurer()
    val ss = b.sessions.filter { it.tempC != null }
    val desc = "Heart rate against temperature, ${b.n} sessions" + (b.cost5?.let { ": ${HeatMath.costWords(it)}" } ?: "")
    val label = TextStyle(fontSize = 12.sp, color = c.text2)
    Canvas(Modifier.fillMaxWidth().height(180.dp).clearAndSetSemantics { contentDescription = desc }) {
        if (ss.isEmpty()) return@Canvas
        val t0 = (ss.minOf { it.tempC!! } - 1)
        val t1 = (ss.maxOf { it.tempC!! } + 1)
        val y0 = ss.minOf { it.bpm } - 4
        val y1 = ss.maxOf { it.bpm } + 4
        val left = 40.dp.toPx()
        val bottom = size.height - 20.dp.toPx()
        fun x(t: Double) = (left + (t - t0) / (t1 - t0) * (size.width - left)).toFloat()
        fun y(v: Double) = (bottom - (v - y0) / (y1 - y0) * bottom).toFloat()
        for (g in listOf(y0, (y0 + y1) / 2, y1)) {
            drawLine(c.grid, Offset(left, y(g)), Offset(size.width, y(g)), 1.dp.toPx())
            drawText(tm, "${g.roundToInt()}", Offset(0f, y(g) - 8.dp.toPx()), label)
        }
        // the coldest and warmest session under their own dots (the same numbers as the text above)
        val lo = ss.minOf { it.tempC!! }
        val hi = ss.maxOf { it.tempC!! }
        val l = tm.measure("${Fmt.num(lo)}\u00A0°C", label)
        drawText(l, topLeft = Offset((x(lo) - l.size.width / 2f).coerceAtLeast(left), bottom + 2.dp.toPx()))
        val r = tm.measure("${Fmt.num(hi)}\u00A0°C", label)
        drawText(r, topLeft = Offset((x(hi) - r.size.width / 2f).coerceAtMost(size.width - r.size.width), bottom + 2.dp.toPx()))
        if (b.slope != null && b.intercept != null) {
            drawLine(c.seriesPrev, Offset(x(t0), y(b.intercept + b.slope * t0)), Offset(x(t1), y(b.intercept + b.slope * t1)), 2.dp.toPx())
        }
        for (p in ss) {
            val hot = p.tempC!! >= HeatMath.HOT_C
            if (hot) drawCircle(c.series, 5.dp.toPx(), Offset(x(p.tempC), y(p.bpm)))
            else drawCircle(c.series, 5.dp.toPx(), Offset(x(p.tempC), y(p.bpm)), style = Stroke(2.dp.toPx()))
        }
    }
    Gap(4)
    Note("Each dot is one session; filled dots were ${HeatMath.HOT_C.roundToInt()}\u00A0°C or warmer." + if (b.slope != null) " The line is the straight-line fit." else "")
}

// ---------------------------------------------------------------- screens

/** A 4.10 fork B screen ("ways/daykinds", "ways/heat"; after "x410:"). */
@Composable
fun WaysScreen(id: String, s: UiState) {
    when (id.removePrefix(X410.ROUTE)) {
        "ways/daykinds" -> DayKindScreen(s)
        "ways/heat" -> HeatScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}
