package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// 4.9 fork N on screen (the night read closely), all on Sleep > Last night for the night it shows: P3 sleep cycles and P4
// wake-ups (after Stages), P6 wind-down, P13 fast-heart minutes asleep and P14 waking heart (after Night heart), P10 night
// oxygen (after Night vitals); "x49:cycles/nights" lists each night of the last 30 with the usual numbers.

private const val R_NIGHTS = X49.ROUTE + "cycles/nights"
private const val MIN_MS = 60_000L

private val CYCLE_INFO = InfoText(
    what = "Last night as sleep cycles: rounds of light, deep and REM sleep, how long each lasted, and your usual cycle length.",
    how = "The band's stage sequence is cut into rounds that end with REM. The first round starts at the first sleep stage; each " +
        "ends where a REM spell ends (REM spells less than ${Cycles.REM_MERGE_MIN} minutes apart count as one), and the next starts " +
        "there. A round is full when it holds light, deep and REM sleep; the stretch after the last REM is not a round. Your usual " +
        "cycle = the middle length of the full rounds of the last ${Cycles.LOOK} nights that had one, shown from " +
        "${Cycles.USUAL_NIGHTS} such nights.",
    from = "Your band's sleep stages, through Health Connect (older nights: the stages Air Live kept). Worked out by Air Live on this phone.",
    good = "Never used to set an alarm: a stage edge from the band can be minutes off.",
)

private val WAKE_INFO = InfoText(
    what = "The times you woke for 5 minutes or more in the night, and the clock time your wake-ups come at over 30 nights.",
    how = "Awake spells from the band's stages, less than a minute apart joined; ${Cycles.WAKE_MIN} minutes or more count, leaving " +
        "out the time before you first fell asleep and the final wake. Over the last ${Cycles.LOOK} nights with stages, each " +
        "wake-up's start is counted in its ${Cycles.SLOT_MIN}-minute slot of the clock (a night counts once in a slot); the busiest " +
        "slot is named when it holds ${Cycles.SLOT_BUSY} nights or more, from ${Cycles.SLOT_NIGHTS} nights. With the bedroom check " +
        "on, each wake-up shows the brightest light and the loudest reading from 5 minutes before it to 5 minutes after, kept " +
        "${Cycles.KEEP_DAYS} days beside the night (the check's own readings go after 3), and the busiest slot shows the middle " +
        "of those readings over its nights.",
    from = "Your band's sleep stages; the bedroom check (the light sensor and the microphone's level) on nights you started it. Worked out by Air Live on this phone.",
    good = "Lying still awake can count as light sleep, so quiet wakings can be missed.",
)

private val WIND_INFO = InfoText(
    what = "How long before sleep your heart came within 10 beats of its average asleep, from your heart rate over the 90 minutes before sleep.",
    how = "The night's average asleep = the average of the band's heart rate over the minutes it says you were asleep. Going back " +
        "from the sleep start, the last minute with a heart rate more than ${Cycles.WIND_ABOVE} bpm above that average marks the time; " +
        "with no such minute in the ${Cycles.WIND_MIN} minutes, it was within ${Cycles.WIND_ABOVE} beats all along. On the chart, the " +
        "shaded minutes run from then to the sleep start; the dashed line is the average asleep + ${Cycles.WIND_ABOVE}. Needs a reading in " +
        "${Cycles.WIND_COVER} of the ${Cycles.WIND_MIN} minutes and ${Cycles.ASLEEP_HR} minutes of readings asleep. Your usual = the " +
        "middle of the ${Cycles.LOOK} nights before, from ${Cycles.USUAL_NIGHTS}.",
    from = "Your band's heart rate by the minute and its sleep start. Worked out by Air Live on this phone.",
    good = "Late screens, late food and late exercise often show here before they show in the sleep score.",
)

private val OX_INFO = InfoText(
    what = "The spread of your band's blood oxygen readings through the night: the lowest, the middle 80 % and the dips under 90 %.",
    how = "Shown when the band wrote more than ${Cycles.SPO2_MIN} readings inside the night. The middle 80 % runs from the 10th to " +
        "the 90th percentile of the night's readings. A dip is a run of readings in a row under 90 %, counted once, with its lowest " +
        "reading as its depth.",
    from = "Your band's SpO2 readings, through Health Connect.",
    good = "A spread, not a diagnosis: wrist readings dip when the band slips or the arm is pressed.",
)

private val FAST_INFO = InfoText(
    what = "Minutes asleep with your heart rate more than 20 beats above the night's middle, with their clock times and what sat beside them.",
    how = "The night's middle = the median heart rate of the minutes the band says you were asleep (light, deep or REM; a night " +
        "without stages: the whole night). A minute asleep more than ${Cycles.FAST_ABOVE} bpm above it counts; minutes up to " +
        "${Cycles.FAST_JOIN} apart form one stretch. Beside the night: a last bite or a meal tap under 3 hours before sleep, drinks " +
        "logged in the 8 hours before, and the bedroom check's light and loudness (kept ${Cycles.KEEP_DAYS} days beside the night). " +
        "Needs ${Cycles.ASLEEP_HR} minutes of readings asleep.",
    from = "Your band's heart rate and sleep stages, your bite, meal and quick-log taps, the bedroom check. Worked out by Air Live on this phone.",
    good = "Information, not a diagnosis: a dream, a warm room or a loose band can lift a few minutes.",
)

private val WAKING_INFO = InfoText(
    what = "How far your heart rate climbs in the 45 minutes after waking, against your last 30 minutes asleep.",
    how = "Still minutes only: a minute with a reading and no steps. The highest ${Cycles.PEAK_WIN}-minute average in the " +
        "${Cycles.AFTER_MIN} minutes after the band's wake time (the end of its last sleep stage; a window counts with 3 still " +
        "minutes), minus the average of the still minutes asleep in the last ${Cycles.BEFORE_MIN} minutes before it. Needs ${Cycles.STILL_NEED} still minutes on each side. Your usual = " +
        "the middle of the ${Cycles.LOOK} mornings before, from ${Cycles.USUAL_NIGHTS}.",
    from = "Your band's heart rate, steps and wake time. Worked out by Air Live on this phone.",
    good = "Heart rate and nothing else. Getting up and walking leaves few still minutes, so a quick start can leave no number.",
)

private val NIGHTS_INFO = InfoText(
    what = "Each night of the last 30 read closely: cycles, wake-ups, the wind-down, fast-heart minutes and the waking heart, newest first.",
    how = "Each row is worked out as on Last night. The usual numbers at the top are the middles over these nights; days you tagged " +
        "(ill, travel and the like) are left out of them and counted.",
    from = "Your band's sleep stages, heart rate, steps and SpO2 readings. Worked out by Air Live on this phone.",
)

// ---------------------------------------------------------------- the night shown

/**
 * The night the Last night screen shows (the band's day's sleep that ended on the shown day or the day before, matched by its
 * start; else the kept night of the shown day or the day before), as worked out. Null before the part has run.
 */
@Composable
private fun cycShown(s: UiState): NightRead? {
    val c = s.out.cycles
    if (!c.ready || c.at == 0L) return null
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val b = s.day
    if (b?.sleepStart != null && b.sleepEnd != null && b.sleepMin != null) {
        val d = b.sleepEnd.atZone(zone).toLocalDate()
        if (!d.isAfter(today) && !d.isBefore(today.minusDays(1)))
            c.nights.firstOrNull { abs(it.startMs - b.sleepStart.toEpochMilli()) <= 10 * MIN_MS }?.let { return it }
    }
    return c.night(today)
}

private fun clk(ms: Long, zone: ZoneId) = Cycles.clock(ms, zone)

private fun plural(n: Int, one: String, many: String = one + "s") = "$n " + if (n == 1) one else many

/** "95 %", "94.6 %" (a narrow no-break space before the sign). */
private fun spo(v: Double): String = Fmt.num(v, if (abs(v - Math.rint(v)) < 0.05) 0 else 1) + "\u202F%"

/** "94–97 %". */
private fun spoRange(a: Double, b: Double): String = spo(a).removeSuffix("\u202F%") + "–" + spo(b)

private fun tagged(u: CycUsual): String = if (u.skipped > 0) "; ${plural(u.skipped, "tagged night")} left out" else ""

// ---------------------------------------------------------------- P3 sleep cycles, P4 wake-ups (after Stages)

/** Sleep > Last night, right after the Stages section: P3 sleep cycles, P4 wake-ups. */
@Composable
fun CyclesStageSections(s: UiState) {
    val n = cycShown(s) ?: return
    val c = s.out.cycles
    val zone = LocalClock.current.zone
    val nav = LocalNav.current
    val skip = DayTags.now.keys

    Section("Sleep cycles", CYCLE_INFO) {
        if (!n.staged) { EmptyBlock("Your band shared this night without its stages; sleep cycles need them."); return@Section }
        val full = n.rounds.count { it.full }
        val head = when {
            n.rounds.isEmpty() -> "No round ended with REM sleep this night"
            full == n.rounds.size -> plural(full, "full cycle") + " of light, deep and REM sleep"
            else -> plural(full, "full cycle") + " and " + plural(n.rounds.size - full, "part round")
        }
        T(head, AirType.bodyStrong)
        Spacer(Modifier.height(12.dp))
        Panel { CycleStrip(n, zone) }
        if (n.rounds.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            ValueRows(n.rounds.mapIndexed { i, r ->
                val parts = listOf("light" to r.light, "deep" to r.deep, "REM" to r.rem, "awake" to r.awake)
                    .filter { it.second > 0 }.joinToString(", ") { "${it.first} ${Fmt.dur(it.second)}" }
                val missing = listOfNotNull("light".takeIf { r.light == 0 }, "deep".takeIf { r.deep == 0 }).joinToString(" or ")
                Triple(
                    "Round ${i + 1} · ${clk(r.fromMs, zone)} to ${clk(r.toMs, zone)}",
                    (if (r.full) "" else "part round, no $missing sleep · ") + parts,
                    Fmt.dur(r.minutes),
                )
            })
            val lastSleep = n.runs.filter { it.stage != 0 }.maxOfOrNull { it.toMs } ?: n.endMs
            val tail = ((lastSleep - n.rounds.last().toMs) / MIN_MS).toInt()
            if (tail >= 5) { Spacer(Modifier.height(8.dp)); Note("The ${Fmt.dur(tail)} of sleep after the last REM is not counted as a round.") }
        }
        Spacer(Modifier.height(12.dp))
        val u = Cycles.usualCycle(c.nights, n.date, skip)
        T(
            u?.let { "Your usual cycle: ${Fmt.dur(it.value)}, the middle of ${plural(it.items, "full cycle")} over the last ${it.nights} nights that had one${tagged(it)}." }
                ?: "Your usual cycle length shows from ${Cycles.USUAL_NIGHTS} nights with a full cycle · ${Cycles.cycleNights(c.nights, n.date, skip)} so far.",
            AirType.body,
        )
        Spacer(Modifier.height(8.dp))
        Note("Worked out on this phone from the band's stages. Never used to set an alarm: a stage edge from the band can be minutes off.")
    }

    Section("Wake-ups", WAKE_INFO) {
        if (!n.staged) { EmptyBlock("Wake-ups need the band's stages; this night came without them."); return@Section }
        if (n.wakes.isEmpty()) T("No wake-up of ${Cycles.WAKE_MIN} minutes or more this night.", AirType.body)
        else {
            T("${plural(n.wakes.size, "wake-up")} of ${Cycles.WAKE_MIN} minutes or more, ${Fmt.dur(n.wakes.sumOf { it.minutes })} in all.", AirType.bodyStrong)
            Spacer(Modifier.height(12.dp))
            ValueRows(n.wakes.map { w ->
                val bed = listOfNotNull(w.lux?.let { "light ${Cycles.lux(it)} lux" }, w.db?.let { "loudness ${Fmt.num(it.toDouble())} dB" })
                Triple(clk(w.fromMs, zone), (listOf("to ${clk(w.toMs, zone)}") + bed).joinToString(" · "), Fmt.dur(w.minutes))
            })
            if (n.bedroom) { Spacer(Modifier.height(8.dp)); Note("Light and loudness from the bedroom check, 5 minutes either side; loudness is the microphone's own level, not calibrated.") }
        }
        Spacer(Modifier.height(16.dp))
        val wc = Cycles.wakeClock(c.nights, n.date, zone, skip)
        if (wc == null) Note("Your usual wake-up minute shows from ${Cycles.SLOT_NIGHTS} nights with stages · ${Cycles.recent(c.nights.filter { it.staged }, n.date, skip).first.size} so far.")
        else {
            T(
                (wc.busiest?.let { Cycles.slotLine(it) + "." } ?: "No ${Cycles.SLOT_MIN}-minute slot held a wake-up on ${Cycles.SLOT_BUSY} or more of the last ${wc.of} nights.") +
                    if (wc.skipped > 0) " (${plural(wc.skipped, "tagged night")} left out)" else "",
                AirType.body,
            )
            wc.busiest?.let { b -> Cycles.slotBedroom(c.nights, n.date, zone, b, skip) }?.let { sb ->
                Spacer(Modifier.height(4.dp))
                Note(Cycles.slotBedLine(sb) + ".")
            }
            Spacer(Modifier.height(12.dp))
            Panel { WakeClockChart(wc) }
        }
        Spacer(Modifier.height(12.dp))
        RowGroup {
            ListRow("Each night of the last 30", "Cycles, wake-ups and the night's heart, night by night", Icons.Rounded.DateRange, chevron = true) { nav.open(R_NIGHTS) }
        }
    }
}

/** The night's stages on four rows with the rounds shaded behind them and numbered above, clock times under. */
@Composable
private fun CycleStrip(n: NightRead, zone: ZoneId) {
    val tm = rememberTextMeasurer()
    val axis = AirType.secondary.copy(color = air.text2)
    val c = air
    val cols = (0..3).map { stageColor(it) }
    val from = min(n.startMs, n.runs.minOfOrNull { it.fromMs } ?: n.startMs)
    val to = max(n.endMs, n.runs.maxOfOrNull { it.toMs } ?: n.endMs)
    val span = (to - from).coerceAtLeast(MIN_MS).toFloat()
    val talk = "Sleep stages with the rounds marked. " + if (n.rounds.isEmpty()) "No round ended with REM." else n.rounds.mapIndexed { i, r ->
        "Round ${i + 1}${if (r.full) "" else ", part"}: ${clk(r.fromMs, zone)} to ${clk(r.toMs, zone)}, ${Fmt.dur(r.minutes)}"
    }.joinToString("; ") + "."
    val labelH = with(LocalDensity.current) { tm.measure("00:00", axis).size.height.toDp() }
    CappedScale(1.3f) {
        Canvas(Modifier.fillMaxWidth().height(labelH + 6.dp + 28.dp * 4 + 6.dp + labelH).clearAndSetSemantics { contentDescription = talk }) {
            val left = STAGES.maxOf { tm.measure(it, axis).size.width }.toFloat() + 12.dp.toPx()
            val w = size.width - left
            val top = labelH.toPx() + 6.dp.toPx()
            val row = 28.dp.toPx()
            fun x(t: Long) = left + w * ((t - from) / span)
            // rounds: every other one shaded, each numbered above, a line at its end
            n.rounds.forEachIndexed { i, r ->
                val x0 = x(r.fromMs); val x1 = x(r.toMs)
                if (i % 2 == 0) drawRect(c.surface2, Offset(x0, top), Size(max(1f, x1 - x0), row * 4))
                drawLine(c.outline, Offset(x1, top), Offset(x1, top + row * 4), 1.dp.toPx())
                val m = tm.measure("${i + 1}", axis)
                if (x1 - x0 >= m.size.width + 4.dp.toPx()) drawText(m, topLeft = Offset((x0 + x1) / 2f - m.size.width / 2f, 0f))
            }
            for (r in 0..3) {
                val m = tm.measure(STAGES[r], axis)
                drawText(m, topLeft = Offset(0f, top + r * row + (row - m.size.height) / 2f))
                drawLine(c.grid, Offset(left, top + (r + 1) * row), Offset(size.width, top + (r + 1) * row), 1.dp.toPx())
            }
            for (b in n.runs) {
                val st = b.stage.coerceIn(0, 3)
                val x0 = x(b.fromMs)
                val bw = max(1.5f, x(b.toMs) - x0)
                drawRoundRect(cols[st], Offset(x0, top + st * row + 5.dp.toPx()), Size(bw, row - 10.dp.toPx()), CornerRadius(3.dp.toPx()))
            }
            // hour ticks: every 1, 2 or 3 hours, the first step whose labels do not touch
            val startMin = Instant.ofEpochMilli(from).atZone(zone).let { it.hour * 60 + it.minute }
            val spanMin = (span / MIN_MS).toInt()
            val lw = tm.measure("00:00", axis).size.width + 12.dp.toPx()
            val every = listOf(60, 120, 180, 240).firstOrNull { w * it / spanMin >= lw } ?: 360
            var t = ((startMin + 59) / 60) * 60
            var last = -Float.MAX_VALUE
            while (t <= startMin + spanMin) {
                if ((t / 60) % (every / 60) == 0) {
                    val xx = left + w * (t - startMin) / spanMin
                    val m = tm.measure(Fmt.clock(t % 1440), axis)
                    val lx = (xx - m.size.width / 2f).coerceIn(left, size.width - m.size.width)
                    if (lx >= last + 8.dp.toPx()) { drawText(m, topLeft = Offset(lx, top + row * 4 + 6.dp.toPx())); last = lx + m.size.width }
                }
                t += 60
            }
        }
    }
}

/** P4: wake-up starts per 20-minute slot from 18:00 to 12:00, the busiest marked. */
@Composable
private fun WakeClockChart(wc: WakeClock) {
    var sel by remember { mutableStateOf<Int?>(null) }
    val first = 18 * 60 / Cycles.SLOT_MIN
    val n = 18 * 60 / Cycles.SLOT_MIN // 18:00 to 12:00
    val slots = (0 until n).map { (first + it) % wc.counts.size }
    val values = slots.map { wc.counts[it].toDouble() }
    val labels = slots.map { sl -> "${Fmt.clock(sl * Cycles.SLOT_MIN)}–${Fmt.clock((sl + 1) * Cycles.SLOT_MIN % 1440)}" }
    val ticks = slots.indices.filter { (slots[it] * Cycles.SLOT_MIN) % 180 == 0 }.map { it to Fmt.clock(slots[it] * Cycles.SLOT_MIN) }
    val busy = wc.busiest?.let { b -> slots.indexOf(b.startMin / Cycles.SLOT_MIN).takeIf { it >= 0 } }
    AirChart(
        ChartData(
            ChartKind.BARS, values, labels, ticks, "nights", { "${it.toInt()} of ${wc.of} nights" },
            "Wake-ups by the clock over ${wc.of} nights, in 20-minute slots from 18:00 to 12:00." +
                (wc.busiest?.let { " Most often around ${Fmt.clock(it.middle)}, on ${it.nights} nights." } ?: ""),
            marks = busy?.let { listOf(it to "Most") }.orEmpty(), yMin = 0.0,
        ),
        sel, { sel = it }, plot = 140.dp,
    )
}

// ---------------------------------------------------------------- P6, P13, P14 (after Night heart)

/** Sleep > Last night, right after the Night heart section: P6 wind-down, P13 fast-heart minutes asleep, P14 waking heart. */
@Composable
fun CyclesHeartSections(s: UiState) {
    val n = cycShown(s) ?: return
    val c = s.out.cycles
    val zone = LocalClock.current.zone
    val skip = DayTags.now.keys
    val before = n.date.minusDays(1)

    Section("Wind-down", WIND_INFO) {
        val w = n.windDown
        when {
            w == null -> EmptyBlock("Needs ${Cycles.ASLEEP_HR} minutes of your band's heart rate while asleep for the night's average asleep · ${n.hrAsleep} this night.")
            w.within == null -> EmptyBlock("Needs your band's heart rate in ${Cycles.WIND_COVER} of the ${Cycles.WIND_MIN} minutes before sleep · ${w.covered} this night.")
            else -> {
                Panel { WindChart(w, n.startMs, zone) }
                Spacer(Modifier.height(12.dp))
                T(Cycles.windLine(w)!!, AirType.body)
                Spacer(Modifier.height(4.dp))
                val u = Cycles.usualWind(c.nights, before, skip)
                T(
                    u?.let { "Usually ${Fmt.dur(it.value)} before sleep: the middle of the ${it.nights} nights before with enough readings${tagged(it)}." }
                        ?: "Your usual shows from ${Cycles.USUAL_NIGHTS} earlier nights with enough readings.",
                    AirType.body, color = air.text2,
                )
                Spacer(Modifier.height(8.dp))
                Note("Late screens, late food and late exercise often show here before they show in the sleep score: a pattern to look at, not a cause.")
            }
        }
    }

    Section("Fast-heart minutes asleep", FAST_INFO) {
        val f = n.fast
        if (f == null) { EmptyBlock("Needs ${Cycles.ASLEEP_HR} minutes of your band's heart rate while asleep · ${n.hrAsleep} this night."); return@Section }
        if (f.minutes == 0) T("No minute asleep was more than ${Cycles.FAST_ABOVE} beats above the night's middle of ${f.middle} bpm.", AirType.body)
        else {
            T("${f.minutes} min asleep more than ${Cycles.FAST_ABOVE} beats above the night's middle of ${f.middle} bpm, in ${plural(f.stretches.size, "stretch", "stretches")}.", AirType.bodyStrong)
            Spacer(Modifier.height(12.dp))
            ValueRows(f.stretches.take(6).map { st ->
                val sub = listOfNotNull(
                    "up to ${st.peak} bpm",
                    st.lux?.let { "${Cycles.lux(it)} lux" },
                    st.db?.let { "${Fmt.num(it.toDouble())} dB" },
                ).joinToString(" · ")
                Triple("${clk(st.fromMs, zone)} to ${clk(st.toMs, zone)}", sub, Fmt.dur(max(1, st.minutes)))
            })
            if (f.stretches.size > 6) { Spacer(Modifier.height(8.dp)); Note("${f.stretches.size} stretches; the first 6 above.") }
        }
        Spacer(Modifier.height(12.dp))
        val cx = n.context
        ValueRows(listOf(
            Triple(
                "Late meal",
                cx.lateMeal?.let { "${if (cx.lateMealIsBite) "last bite" else "meal tap"}, ${Fmt.dur(((n.startMs - it) / MIN_MS).toInt())} before sleep" }
                    ?: "a last bite or meal tap under 3 h before sleep",
                cx.lateMeal?.let { clk(it, zone) } ?: "none logged",
            ),
            Triple("Drinks logged", "in the 8 h before sleep", if (cx.alcohol == 0) "none" else "${cx.alcohol}"),
            Triple("Bedroom check", if (n.bedroom) "its light (lux) and loudness (dB) beside each stretch" else "not on this night", if (n.bedroom) "on" else "off"),
        ))
        Spacer(Modifier.height(12.dp))
        val u = Cycles.usualFast(c.nights, before, skip)
        T(
            u?.let { (any, us) -> "Over the ${us.nights} nights before: ${any} had fast-heart minutes; the middle night had ${us.value} min${tagged(us)}." }
                ?: "Your usual shows from ${Cycles.USUAL_NIGHTS} earlier nights with enough readings.",
            AirType.body, color = air.text2,
        )
        Spacer(Modifier.height(8.dp))
        Note("Information, not a diagnosis. Worked out on this phone from your band's heart rate.")
    }

    Section("Waking heart", WAKING_INFO) {
        val r = n.waking
        if (r == null) { EmptyBlock("Needs ${Cycles.STILL_NEED} still minutes with your band's heart rate in your last ${Cycles.BEFORE_MIN} minutes asleep and in the ${Cycles.AFTER_MIN} after waking."); return@Section }
        ValueRows(listOf(
            Triple("Last ${Cycles.BEFORE_MIN} minutes asleep", "average of ${r.stillAsleep} still minutes", Fmt.bpm(r.asleepAvg)),
            Triple("Highest ${Cycles.PEAK_WIN} minutes after waking", "starting ${Fmt.dur(r.toPeak)} after waking", Fmt.bpm(r.peak)),
            Triple("Rise", "${r.stillAfter} still minutes in the ${Cycles.AFTER_MIN} after waking", Fmt.change(r.rise.toDouble(), 0, "bpm")),
        ))
        Spacer(Modifier.height(12.dp))
        val u = Cycles.usualWaking(c.nights, before, skip)
        T(
            u?.let { "Usually ${Fmt.change(it.value.toDouble(), 0, "bpm")}: the middle of the ${it.nights} mornings before with enough still minutes${tagged(it)}." }
                ?: "Your usual shows from ${Cycles.USUAL_NIGHTS} earlier mornings with enough still minutes.",
            AirType.body, color = air.text2,
        )
        Spacer(Modifier.height(8.dp))
        Note("Heart rate and nothing else; minutes with steps are left out.")
    }
}

/** P6: the 90 minutes before sleep, the sleeping level + 10 as a line, the minute it came within marked. */
@Composable
private fun WindChart(w: WindSlope, startMs: Long, zone: ZoneId) {
    var sel by remember { mutableStateOf<Int?>(null) }
    val k = w.hr.size
    val t0 = startMs - k * MIN_MS
    val values = w.hr.map { if (it > 0) it.toDouble() else null }
    val labels = (0 until k).map { clk(t0 + it * MIN_MS, zone) }
    val ticks = (0 until k step 30).map { it to labels[it] }
    val at = w.within?.takeIf { !w.already && it > 0 }?.let { k - it }?.takeIf { it in 0 until k }
    AirChart(
        ChartData(
            ChartKind.LINE, values, labels, ticks, "bpm", { Fmt.bpm(it) },
            "Heart rate over the ${Cycles.WIND_MIN} minutes before sleep, ${labels.first()} to ${clk(startMs, zone)}. " + (Cycles.windLine(w) ?: "") +
                (if (at != null) " The minutes from then on are shaded." else ""),
            goal = (w.level + Cycles.WIND_ABOVE).toDouble(), goalLabel = "Average asleep + ${Cycles.WIND_ABOVE}",
            // the minutes from when it came within to the sleep start, shaded (a ring or a word there would sit on the level's label)
            shade = at?.let { listOf(it until k) }.orEmpty(),
        ),
        sel, { sel = it }, plot = 160.dp,
    )
}

// ---------------------------------------------------------------- P10 (after Night vitals)

/** Sleep > Last night, right after the Night vitals section: P10 night oxygen spread (only from more than 10 readings). */
@Composable
fun NightOxygenSection(s: UiState) {
    val n = cycShown(s) ?: return
    val o = n.spo2 ?: return
    val zone = LocalClock.current.zone
    if (!o.shown) {
        Note("The band wrote ${plural(o.count, "SpO2 reading")} this night; the night oxygen spread shows from ${Cycles.SPO2_MIN + 1}.")
        return
    }
    Section("Night oxygen", OX_INFO) {
        ValueRows(listOf(
            Triple("Lowest reading", null, spo(o.low!!)),
            Triple("Middle 80\u202F% of readings", "10th to 90th percentile", spoRange(o.p10!!, o.p90!!)),
            Triple("All readings", "${o.count} this night", spoRange(o.low, o.high!!)),
            Triple("Dips under 90\u202F%", "runs of readings under 90\u202F%, each counted once", "${o.dips.size}"),
        ))
        if (o.dips.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            T("The dips", AirType.titleS)
            Spacer(Modifier.height(8.dp))
            ValueRows(o.dips.take(6).map { d ->
                Triple(if (d.toMs > d.fromMs) "${clk(d.fromMs, zone)} to ${clk(d.toMs, zone)}" else clk(d.fromMs, zone), plural(d.readings, "reading"), "lowest ${spo(d.low)}")
            })
            if (o.dips.size > 6) { Spacer(Modifier.height(8.dp)); Note("${o.dips.size} dips; the first 6 above.") }
        }
        Spacer(Modifier.height(8.dp))
        Note("A spread of the band's wrist readings, not a diagnosis.")
    }
}

// ---------------------------------------------------------------- "x49:cycles/..." screens

/** A fork N screen by its id ("x49:cycles..."). */
@Composable
fun CyclesScreen(id: String, s: UiState) {
    when (id) {
        "cycles/nights" -> CycNightsScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

/** One night's line on the 30-night list. */
private fun cycNightLine(n: NightRead): String = listOfNotNull(
    if (n.staged) plural(n.rounds.count { it.full }, "full cycle") else "no stages",
    if (n.staged) plural(n.wakes.size, "wake-up") else null,
    n.windDown?.within?.let { if (n.windDown.already) "settled all 90 min before" else "settled ${Fmt.dur(it)} before sleep" },
    n.fast?.let { "fast-heart ${it.minutes} min" },
    n.waking?.let { "waking ${Fmt.change(it.rise.toDouble(), 0, "bpm")}" },
    n.spo2?.takeIf { it.shown }?.let { "SpO2 low ${spo(it.low!!)}" },
    Cycles.bedBit(n),
).joinToString(" · ")

@Composable
private fun CycNightsScreen(s: UiState) {
    val zone = LocalClock.current.zone
    val today = slToday(s)
    val skip = DayTags.now.keys
    DetailScreen("Each night, read closely", NIGHTS_INFO) {
        val c = s.out.cycles
        if (!c.ready || c.at == 0L) { EmptyOrWait("Reading your band's nights…"); return@DetailScreen }
        val ns = Cycles.recent(c.nights, today, emptySet()).first
        if (ns.isEmpty()) { EmptyBlock("Wear your band tonight; your nights show here in the morning."); return@DetailScreen }
        Section("Your usual") {
            val cyc = Cycles.usualCycle(c.nights, today, skip)
            val wc = Cycles.wakeClock(c.nights, today, zone, skip)
            val wind = Cycles.usualWind(c.nights, today, skip)
            val fast = Cycles.usualFast(c.nights, today, skip)
            val wake = Cycles.usualWaking(c.nights, today, skip)
            ValueRows(listOf(
                Triple("Cycle length", cyc?.let { "${plural(it.items, "full cycle")}, ${it.nights} nights" } ?: "from ${Cycles.USUAL_NIGHTS} nights with a full cycle", cyc?.let { Fmt.dur(it.value) } ?: "not yet"),
                Triple(
                    "Wake-ups by the clock",
                    wc?.let { c2 -> c2.busiest?.let { "awake around then on ${it.nights} of ${c2.of} nights with stages" } ?: "${c2.of} nights with stages" }
                        ?: "from ${Cycles.SLOT_NIGHTS} nights with stages",
                    wc?.busiest?.let { Fmt.clock(it.middle) } ?: if (wc == null) "not yet" else "none common",
                ),
                Triple("Wind-down", wind?.let { "before sleep, ${it.nights} nights" } ?: "from ${Cycles.USUAL_NIGHTS} nights", wind?.let { Fmt.dur(it.value) } ?: "not yet"),
                Triple("Fast-heart minutes asleep", fast?.let { "the middle night; ${it.first} of ${it.second.nights} had any" } ?: "from ${Cycles.USUAL_NIGHTS} nights", fast?.let { "${it.second.value} min" } ?: "not yet"),
                Triple("Waking heart", wake?.let { "${it.nights} mornings" } ?: "from ${Cycles.USUAL_NIGHTS} mornings", wake?.let { Fmt.change(it.value.toDouble(), 0, "bpm") } ?: "not yet"),
            ))
            val sk = ns.count { it.date in skip }
            if (sk > 0) { Spacer(Modifier.height(8.dp)); Note("${plural(sk, "tagged night")} left out of the usual numbers.") }
        }
        Section("Night by night") {
            RowGroup {
                ns.forEachIndexed { i, n ->
                    if (i > 0) Divider()
                    ListRow(
                        "${Fmt.date(n.date.minusDays(1), today)}, ${clk(n.startMs, zone)} to ${clk(n.endMs, zone)}" + if (n.date in skip) " (tagged)" else "",
                        cycNightLine(n),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            Note("Worked out on this phone from your band's stages, heart rate and steps. Stages are the band's estimate.")
        }
    }
}
