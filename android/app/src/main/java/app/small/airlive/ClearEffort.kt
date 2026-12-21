package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.EmojiPeople
import androidx.compose.material.icons.rounded.MoreTime
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * Air Live 4.11 fork E, the screens:
 * - [EffortTestScreen]: "test:threshold" (O10, [LabFrame], with the past effort below), "test:standday" (O17: the switch,
 *   the day's stand-ups, what was ignored and why, the measured battery cost), "test:addsession" (Y7 for any of the last 30
 *   days, and a night's times).
 * - [BestEffortSection]: S10 at the end of Heart > Fitness (full) and of Activity > Workouts (one line).
 * - [ThresholdZonesRow]: O10, Settings > Your body and goals: where the zones come from.
 * - [AddSessionSection]: Y7 in Trends > Go to a day, for the day shown.
 * - [EffortScreen]: "x411:effort/best" (S10 in full).
 */

@Composable private fun EGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable private fun ESub(text: String) = T(text, AirType.titleS, Modifier.padding(top = 16.dp, bottom = 8.dp))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EStats(items: List<Pair<String, String>>) {
    if (items.isEmpty()) return
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        items.forEach { (label, value) ->
            Column(Modifier.widthIn(min = 72.dp).semantics(mergeDescendants = true) {}) {
                T(label, AirType.secondary, color = air.text2)
                T(value, AirType.titleM)
            }
        }
    }
}

private fun eClock(ms: Long): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime())

private fun eDate(ms: Long, today: LocalDate): String = Fmt.date(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate(), today)

fun effortIcon(id: String): ImageVector? = when (id) {
    "threshold" -> Icons.Rounded.Bolt
    "standday" -> Icons.Rounded.EmojiPeople
    "addsession" -> Icons.Rounded.MoreTime
    else -> null
}

/** "test:threshold" / "test:standday" / "test:addsession". */
@Composable
fun EffortTestScreen(id: String, s: UiState) {
    when (id) {
        "threshold" -> ThresholdScreen(s)
        "standday" -> StandDayScreen(s)
        "addsession" -> AddSessionScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This check is not in this build.") }
    }
}

/** "x411:effort/best". */
@Composable
fun EffortScreen(id: String, s: UiState) {
    when (id) {
        "effort/best" -> DetailScreen("Best-effort heart curve", bestInfo(s.out.effort.best)) { Column { BestBody(s, full = true) } }
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- O10 threshold test

private fun thresholdInfo(r: ThresholdRun?) = InfoText(
    what = "Your threshold heart rate: the average of the last 20 minutes of a 30-minute effort at the hardest pace you can hold steady.",
    how = "After a warm-up, go as hard as you can hold evenly for 30 minutes (run, ride or row). The band's live readings from minute 10 to minute 30 are averaged: " +
        "the first 10 minutes are left out while your heart climbs (a standard field test). It is kept only with readings in 90 % of the 10-second slots of those 20 minutes." +
        (r?.result?.let { " This test: $it bpm, readings in ${r.coverPct} % of them." } ?: ""),
    from = "Heart rate: your band, live. The clock: this phone.",
    good = "Use it for your zones in Settings > Your body and goals. Compare tests run the same way: same route or machine, same time of day.",
)

private fun pastInfo(p: PastEffort?, days: Int) = InfoText(
    what = "Your hardest steady 20 minutes of the last 90 days, found in your band's minutes without a test.",
    how = "Every 20 minutes in a row in your band's minutes of the last 90 days (live readings over synced ones) where every minute has a reading and none is more than " +
        "${Effort.STEADY_BPM} bpm off the 20 minutes' average; the highest average is kept (a tie: the later one). Days looked at: $days." +
        (p?.let { " Found: ${it.bpm} bpm ${it.extra()}." } ?: ""),
    from = "Heart rate: your band's minutes on this phone. Worked out on this phone.",
    good = "Not a test: usually lower than a real threshold test, because few everyday efforts are flat out for 20 minutes.",
)

@Composable
private fun ThresholdScreen(s: UiState) {
    val run = s.lab.run as? ThresholdRun
    LabFrame(
        "threshold", s, thresholdInfo(run),
        intro = {
            EGap()
            T("Warm up for 10 to 15 minutes first. Then press Start and go at the hardest pace you can hold evenly for 30 minutes: running, riding or rowing.", AirType.body)
            EGap(8)
            Note("The screen can be off: Air Live keeps the band linked and shows a notification with Stop. Stopping early keeps nothing; the last 20 minutes are the ones that count.")
        },
        live = { r ->
            val x = r as? ThresholdRun ?: ThresholdRun()
            ValueUnit(TrackMath.clock(x.elapsedS.toLong()), "of 30:00", AirType.numL)
            EGap(8)
            ProgressBar(x.elapsedS / ThresholdTest.TOTAL_S.toFloat())
            EGap(4)
            Note(if (x.elapsedS < ThresholdTest.FROM_S) "The count starts at minute 10: settle into your pace." else "Counting: hold the pace evenly to the end.")
            EGap()
            EStats(listOfNotNull(
                "Heart now" to (x.bpm?.let { "$it bpm" } ?: "waiting for the band"),
                x.avgAll?.let { "Average so far" to "$it bpm" },
                x.avgLast?.let { "Since minute 10" to "$it bpm" },
            ))
            if (x.line.count { it != null } >= 6) { EGap(); ThresholdLine(x.line) }
        },
        result = { r ->
            val x = r as? ThresholdRun ?: ThresholdRun()
            val res = x.result
            if (res == null) { ToneLine(x.problem ?: "Nothing kept.", Tone.WATCH); return@LabFrame }
            ValueUnit("$res", "bpm", AirType.numL)
            Note("Your threshold heart rate: the band's average over minutes 10 to 30.")
            EGap(8)
            ValueRows(listOfNotNull(
                x.avgAll?.let { Triple("Average of all 30 minutes", "warm start included", "$it bpm") },
                Triple("Readings in the last 20 minutes", "of the 10-second slots", "${x.coverPct} %"),
            ))
            EGap(8)
            UseForZones(s, ThresholdTest.KEY, res)
            if (x.line.count { it != null } >= 6) { EGap(); ThresholdLine(x.line) }
            LabWorkedOut(thresholdInfo(x))
        },
        below = { PastEffortSection(s) },
    )
}

/** "Use for my zones" for a kept threshold ([key]), and the zones it gives. */
@Composable
private fun UseForZones(s: UiState, key: String, bpm: Int) {
    val a = LocalActs.current
    val on = s.lab.prefs[EffortTests.THRESHOLD_PREF] == key
    val z = Zones.of(s.age, s.history?.restingHr ?: s.restLatest?.first ?: s.restTyped, s.realMax, bpm)
    if (on) ToneLine("Your zones use this threshold now.", Tone.NEUTRAL)
    else TonalButton("Use it for my zones") { a.lab(LabCmd.Pref(EffortTests.THRESHOLD_PREF, key)) }
    Effort.zoneLine(z)?.let { EGap(8); Note("With it: $it.") }
}

@Composable
private fun PastEffortSection(s: UiState) {
    val e = s.out.effort
    val p = e.past
    Section("Without a test", pastInfo(p, e.pastDays)) {
        when {
            p == null && e.at == 0L -> EmptyBlock("Looking through your band's minutes of the last 90 days…")
            p == null -> EmptyBlock("No steady 20 minutes in your band's minutes of the last 90 days (${e.pastDays} days read): every minute needs a reading, none more than ${Effort.STEADY_BPM} bpm off the average.")
            else -> {
                RowGroup { ListRow("Hardest steady 20 minutes", "${Fmt.date(p.date, LocalDate.now(LocalClock.current))} at ${PastEffort.clock(p.startMin)} · not a test", Icons.Rounded.Speed, value = "${p.bpm} bpm") }
                EGap(8)
                Note("Usually lower than a test: few everyday efforts are flat out for 20 minutes.")
                EGap(8)
                UseForZones(s, EffortTests.PAST_KEY, p.bpm)
            }
        }
    }
}

/** The test's 10-second slots, with the first 10 minutes shaded (not counted). */
@Composable
private fun ThresholdLine(line: List<Int?>) {
    val c = air
    val vals = line.filterNotNull()
    if (vals.size < 6) return
    val lo = (vals.min() - 5).toFloat()
    val hi = (vals.max() + 5).toFloat()
    val total = ThresholdTest.TOTAL_S / ThresholdTest.SLOT_S
    val split = ThresholdTest.FROM_S / ThresholdTest.SLOT_S
    Column {
        T("Heart rate from your band · ${lo.toInt()} to ${hi.toInt()} bpm, bottom to top", AirType.secondary, color = air.text2)
        EGap(4)
        Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = "Heart rate through the test: from ${vals.first()} to ${vals.last()} bpm" }) {
            val w = size.width; val h = size.height
            val sx = w * split / total
            drawRect(c.surface2, Offset(0f, 0f), Size(sx, h))
            drawLine(c.outline, Offset(sx, 0f), Offset(sx, h), 2f)
            val p = Path()
            var started = false
            line.forEachIndexed { i, v ->
                if (v == null) { started = false; return@forEachIndexed }
                val x = w * (i + 0.5f) / total
                val y = h - (v - lo) / (hi - lo) * h
                if (!started) { p.moveTo(x, y); started = true } else p.lineTo(x, y)
            }
            drawPath(p, c.accent, style = Stroke(width = 3.dp.toPx()))
        }
        Row(Modifier.fillMaxWidth()) {
            T("Settling, not counted", AirType.secondary, Modifier.weight(1f), air.text2)
            T("Counted, minutes 10 to 30", AirType.secondary, Modifier.weight(2f), air.text2)
        }
    }
}

// ---------------------------------------------------------------- O10 where the zones come from (Settings)

@Composable
fun ThresholdZonesRow(s: UiState) {
    val a = LocalActs.current
    val pref = s.lab.prefs[EffortTests.THRESHOLD_PREF]
    val test = s.lab.last(ThresholdTest.KEY)
    val past = s.lab.last(EffortTests.PAST_KEY)
    var missing by remember { mutableStateOf<String?>(null) }
    val sel = when (pref) { ThresholdTest.KEY -> 1; EffortTests.PAST_KEY -> 2; else -> 0 }
    val today = LocalDate.now(LocalClock.current)
    EGap()
    T("Zones from", AirType.titleS)
    EGap(8)
    ChoiceChips(listOf("Maximum", "Threshold test", "Hardest 20 min"), sel) { i ->
        val key = when (i) { 1 -> ThresholdTest.KEY; 2 -> EffortTests.PAST_KEY; else -> null }
        val have = when (i) { 1 -> test != null; 2 -> past != null; else -> true }
        if (!have) {
            missing = if (i == 1) "No threshold test yet: run one in Heart tests > Checks > Threshold test." else "No steady 20 minutes found in your band's minutes of the last 90 days yet."
        } else {
            missing = null
            a.lab(LabCmd.Pref(EffortTests.THRESHOLD_PREF, key))
        }
    }
    EGap(8)
    missing?.let { ToneLine(it, Tone.WATCH); EGap(8) }
    val used = when (sel) { 1 -> test; 2 -> past; else -> null }
    Note(
        when {
            used == null -> "From your maximum heart rate (220 − age, or your real maximum when its switch is on) and your resting rate: the reserve's 50, 60, 70, 80 and 90 %."
            else -> "Zones 2 to 5 start at 85, 90, 95 and 100 % of " + (if (sel == 1) "your threshold test's" else "your hardest steady 20 minutes'") +
                " ${used.value.roundToInt()} bpm (${eDate(used.t, today)}): Friel's heart-rate zones from a threshold. Zone 1 keeps its start from the reserve." +
                (if (sel == 2) " Not a test: usually lower than one." else "")
        },
    )
}

// ---------------------------------------------------------------- O17 stand-ups through the day

private fun standInfo() = InfoText(
    what = "The jump in your heart rate each time the phone sees you stand up and walk off, through the day.",
    how = "With the switch on, the phone's motion sensor is read about 5 times a second. A stand-up counts when the phone was still for 3 minutes or more, " +
        "then turned 45 degrees or more within 5 seconds from lying flat to upright (as in a trouser pocket when you stand), with no step in the minute before " +
        "and 4 or more steps in the 20 seconds after. The jump = your band's highest reading in the 30 seconds after the turn minus its average over the 60 " +
        "seconds before, with readings in 50 of those 60 and 25 of those 30 seconds. Everything else is ignored and counted by its reason.",
    from = "Heart rate: your band, live. Motion and steps: this phone.",
    good = "A home check, not a medical one: compare your days with each other. The 2-minute stand-up test is the deliberate version.",
)

@Composable
private fun StandDayScreen(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val e = s.out.effort
    val on = s.out.on(EffortPart.ON_KEY)
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(LocalClock.current)
    val date = s.hist.past?.date ?: today
    DetailScreen("Stand-ups through the day", standInfo()) {
        if (!s.past) Section("Watch for stand-ups") {
            RowGroup {
                SwitchRow("Watch for stand-ups", "Keeps the band linked all day and reads the phone's motion", on) { a.out(OutCmd.Switch(EffortPart.ON_KEY, it)) }
            }
            EGap(8)
            Note("Carry the phone in a trouser pocket. It costs band and phone battery: the band stays linked and the phone's motion sensor stays on while this is on; a notification says so, with Stop.")
            EGap(8)
            val cost = Effort.batteryCost(e.battery)
            Note(
                cost?.let { "Measured on this phone: the battery fell ${Fmt.num(it.pctPerHour, 1)} % an hour with this on, everything else the phone did included, over ${Fmt.num(it.hours, 1)} hours off the charger." }
                    ?: "Battery cost: not measured yet (it needs 2 hours with this on, off the charger).",
            )
            if (on) {
                EGap(8)
                ToneLine(
                    when {
                        !(s.connected && s.bpm != null) -> "Waiting for the band: stand-ups count only with its live heart rate."
                        e.stillS >= StandDetector.STILL_S -> "Ready: the phone has been still for ${Fmt.dur(e.stillS / 60)}."
                        else -> "Watching: a stand-up counts after 3 minutes still."
                    },
                    Tone.NEUTRAL,
                )
            }
        }
        val day = e.stands.filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == date }
        Section(if (date == today) "Today" else Fmt.date(date, today)) {
            if (day.isEmpty()) EmptyBlock(if (on || date != today) "No clear stand-up on this day." else "Turn it on above: each clear stand-up shows here with its jump.")
            else {
                val avg = day.map { it.jump.toDouble() }.average()
                val usual = Effort.usualJump(e.stands, date, zone)
                EStats(listOfNotNull(
                    "Stand-ups" to "${day.size}",
                    "Average jump" to "${avg.roundToInt()} bpm",
                    usual?.let { "Usual, ${it.second} days" to "${it.first.roundToInt()} bpm" },
                ))
                if (usual == null) { EGap(8); Note("Your usual shows after 3 days with stand-ups in the last 14.") }
                EGap()
                RowGroup {
                    day.takeLast(8).reversed().forEachIndexed { i, u ->
                        if (i > 0) Divider()
                        ListRow(eClock(u.t), "from ${u.before} to ${u.peak} bpm", value = "+${u.jump} bpm")
                    }
                }
                if (day.size > 8) { EGap(8); Note("The newest 8 of ${day.size}.") }
            }
            val miss = Effort.missCounts(e.missed, date, zone)
            if (miss.isNotEmpty()) {
                EGap()
                Note("Ignored as not clear: " + miss.joinToString(", ") { (w, n) -> "$n ${w.words}" } + ".")
            }
        }
        Section("For comparison") {
            val a4 = s.lab.last("lab.standup")
            RowGroup {
                ListRow("Stand-up test", a4?.let { "the 2-minute test · ${labWhen(it.t)}" } ?: "the 2-minute test, not run yet", labIcon("standup"),
                    value = a4?.let { labValue(it) }, chevron = true) { nav.open("test:standup") }
            }
        }
        // Day by day (the kept history holds one result per stand-up, so the list is by day, not LabHistory's last five)
        val byDay = e.stands.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.filterKeys { it != date }.toSortedMap().entries.toList().takeLast(7).reversed()
        Section("Day by day") {
            if (byDay.isEmpty()) EmptyBlock("Other days with stand-ups show here.")
            else RowGroup {
                byDay.forEachIndexed { i, (d, ups) ->
                    if (i > 0) Divider()
                    ListRow(Fmt.date(d, today), "${ups.size} stand-ups · average jump", value = "${ups.map { it.jump.toDouble() }.average().roundToInt()} bpm")
                }
            }
            EGap(8)
            TextButton("History of stand-ups through the day") { nav.open("number:${EffortTests.STAND_KEY}") }
        }
    }
}

// ---------------------------------------------------------------- S10 best-effort heart curve

private fun bestInfo(b: BestCurve?) = InfoText(
    what = "The highest average heart rate you held for 10 seconds, 1, 5, 20 and 60 minutes over the last 90 days, this month against last.",
    how = "For each length, the highest rolling average of your band's readings: 10 seconds from the live seconds Air Live kept (10 readings in a row, none more " +
        "than 2 s after the one before), 1 minute and longer from your band's minutes (live over synced), a window counting with readings in 90 % of its minutes." +
        (b?.let { " Behind it: ${it.days} days with minutes, ${it.secDays} with live seconds." } ?: ""),
    from = "Heart rate: your band. Worked out on this phone.",
    good = "A length with a low number or none is one you have not gone hard for lately, not a weakness.",
)

@Composable
fun BestEffortSection(s: UiState, full: Boolean) {
    val nav = LocalNav.current
    val b = s.out.effort.best
    if (!full) {
        val i = 3 // 20 minutes
        val now = b?.thisMonth?.get(i)
        val last = b?.lastMonth?.get(i)
        if (b == null || (now == null && last == null)) return
        Section("Best efforts") {
            RowGroup {
                ListRow(
                    "Best 20 minutes this month",
                    last?.let { "last month ${it.bpm.roundToInt()} bpm · the full curve" } ?: "nothing last month · the full curve",
                    Icons.Rounded.Speed, value = now?.let { "${it.bpm.roundToInt()} bpm" } ?: "none yet", chevron = true,
                ) { nav.open(X411.ROUTE + "effort/best") }
            }
        }
        return
    }
    Section("Best-effort heart curve", bestInfo(b)) { BestBody(s, full = false) }
}

/** The curve and its rows; [full] = the screen (adds the 90-day best of each length with its date). */
@Composable
private fun ColumnScope.BestBody(s: UiState, full: Boolean) {
    val b = s.out.effort.best
    val today = LocalDate.now(LocalClock.current)
    if (b == null) {
        EmptyBlock(if (s.out.effort.at == 0L) "Working out your best efforts from your band's minutes…" else "No band minutes in the last 90 days yet.")
        return
    }
    val vals = b.thisMonth.map { it?.bpm }
    val prev = b.lastMonth.map { it?.bpm }
    val all = (vals + prev).filterNotNull()
    if (all.isNotEmpty()) {
        val d = ChartData(
            ChartKind.LINE, vals, Effort.LENGTH_WORDS, Effort.LENGTH_WORDS.indices.map { it to Effort.LENGTH_WORDS[it] }, "bpm",
            { v -> "${v.roundToInt()}" },
            "Best average heart rate held, this month: " + Effort.LENGTH_WORDS.indices.joinToString(", ") { i -> Effort.LENGTH_WORDS[i] + " " + (vals[i]?.roundToInt()?.let { "$it bpm" } ?: "none") },
            prev = prev, yMin = (all.min() - 10).coerceAtLeast(30.0), yMax = all.max() + 10,
        )
        Panel { AirChart(d, null, null, plot = 180.dp) }
        EGap(8)
        Note("Solid line: this month. Dashed line: last month. Lengths from 10 seconds to 60 minutes.")
        EGap()
    }
    RowGroup {
        Effort.LENGTH_WORDS.forEachIndexed { i, w ->
            if (i > 0) Divider()
            val n = b.thisMonth[i]
            val l = b.lastMonth[i]
            val best = b.all[i]
            ListRow(
                w,
                listOfNotNull(
                    l?.let { "last month ${it.bpm.roundToInt()}" } ?: "last month none",
                    if (full) best?.let { "90 days ${it.bpm.roundToInt()} on ${eDate(it.t, today)}" } else null,
                ).joinToString(" · "),
                value = n?.let { "${it.bpm.roundToInt()} bpm" } ?: if (best == null) "not tested" else "none yet",
            )
        }
    }
    val untested = Effort.LENGTH_WORDS.indices.filter { b.all[it] == null }
    if (untested.isNotEmpty()) {
        EGap(8)
        Note("Not tested in 90 days: " + untested.joinToString(", ") { Effort.LENGTH_WORDS[it] } + (if (untested.first() == 0) " (the 10-second point needs the band linked to Air Live during a hard effort)" else "") + ".")
    }
    s.lab.last("lab.realMax")?.let { r ->
        EGap(8)
        Note("Your real maximum (held 10 seconds, from the heart tests): ${r.value.roundToInt()} bpm, worked out ${labWhen(r.t)}.")
    }
}

// ---------------------------------------------------------------- Y7 add a session afterwards, correct a night

private fun addInfo() = InfoText(
    what = "Add a session you forgot to start: pick its start and end on the day's heart line and tag it.",
    how = "The span becomes a session like one you start in Heart tests > Session, from your band's minutes (live over synced): the 3 minutes before, " +
        "the span and the 5 minutes after, one value a minute. It needs at least 5 minutes, at most 12 hours, and readings in half its minutes.",
    from = "Heart rate: your band's minutes. Your start, end and tag.",
    good = "It is marked as added afterwards. Minute values are smoother than a live session's seconds.",
)

private fun nightInfo() = InfoText(
    what = "Correct a night's bed and wake times when the band got them wrong.",
    how = "The night that ended on the day shown takes your times. Its stage minutes are the band's, cut to the part of its night you kept; time you add " +
        "outside the band's night counts as awake in bed. The night is then marked as edited, and Undo brings the band's times back.",
    from = "The band's night through Health Connect. Your times.",
)

@Composable
private fun AddSessionScreen(s: UiState) {
    val today = LocalDate.now(LocalClock.current)
    var back by remember { mutableIntStateOf(0) }
    val date = today.minusDays(back.toLong())
    DetailScreen("Add a session afterwards", addInfo()) {
        Section("Day") {
            Row(Modifier.fillMaxWidth()) {
                if (back < 30) TextButton("Earlier") { back++ }
                T(Fmt.date(date, today), AirType.bodyStrong, Modifier.weight(1f).padding(top = 12.dp), align = androidx.compose.ui.text.style.TextAlign.Center)
                if (back > 0) TextButton("Later") { back-- }
            }
        }
        Section("Your session") { AddLaterBody(s, date) }
        Section("Correct the night's times", nightInfo()) { NightFixBlock(s, date) }
    }
}

/** Y7 in Go to a day: the day shown. */
@Composable
fun AddSessionSection(s: UiState) {
    val date = s.hist.past?.date ?: LocalDate.now(LocalClock.current)
    Section("Add a session afterwards", addInfo()) { AddLaterBody(s, date) }
    Section("Correct the night's times", nightInfo()) { NightFixBlock(s, date) }
}

/** The day's minutes for the picker: today's merged minutes, or a past day read on request. */
@Composable
private fun pickOf(s: UiState, date: LocalDate): PickDay? {
    val a = LocalActs.current
    s.heartToday?.takeIf { it.date == date && it.has() }?.let { h -> return PickDay(h.date, h.startMs, h.bpm, h.upTo) }
    val p = s.out.effort.pick?.takeIf { it.date == date }
    LaunchedEffect(date, p == null) { if (p == null) a.out(OutCmd.Effort(EffortCmd.LoadDay(date))) }
    return p
}

@Composable
private fun ColumnScope.AddLaterBody(s: UiState, date: LocalDate) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val p = pickOf(s, date)
    if (p == null) { EmptyBlock("Reading the day's minutes…"); return }
    if (p.bpm.none { it > 0 }) { EmptyBlock("Your band has no heart readings on this day."); return }
    val upTo = minOf(p.upTo, p.bpm.size)
    val first = remember(date, p.startMs) { AddLater.suggest(p.bpm, upTo) }
    var start by remember(date, p.startMs) { mutableIntStateOf(first.first) }
    var end by remember(date, p.startMs) { mutableIntStateOf(first.second) }
    val tags = sessionTags(s.lab.prefs)
    var tag by remember(date) { mutableIntStateOf(0) }
    var saved by remember(date) { mutableStateOf<Long?>(null) }
    DayPickChart(p.bpm, upTo, start, end)
    EGap(8)
    TimeSteps("Start", start, { start = (start + it).coerceIn(0, upTo) })
    TimeSteps("End", end, { end = (end + it).coerceIn(0, upTo) })
    EGap(8)
    val problem = AddLater.problem(start, end, upTo, p.bpm)
    if (problem != null) ToneLine(problem, Tone.WATCH)
    else {
        val have = (start until end).count { p.bpm[it] > 0 }
        val avg = (start until end).mapNotNull { p.bpm[it].takeIf { v -> v > 0 } }.average().roundToInt()
        Note("${Fmt.dur(end - start)} · $have minutes with a reading · average $avg bpm")
    }
    ESub("Tag")
    ChoiceChips(tags, tag.coerceIn(0, tags.size - 1)) { tag = it; saved = null }
    EGap()
    val already = s.out.effort.added.contains(p.startMs + start * 60_000L)
    when {
        saved != null || already -> {
            ToneLine("Saved as a session, marked as added afterwards.", Tone.NEUTRAL)
            EGap(8)
            TextButton("See it in Heart tests > Session") { nav.open("test:session") }
        }
        problem == null -> FilledButton("Save as a session") {
            AddLater.rec(p.startMs, p.bpm, start, end, upTo, tags[tag.coerceIn(0, tags.size - 1)])?.let { r ->
                a.out(OutCmd.Effort(EffortCmd.AddSession(r)))
                saved = r.t
            }
        }
    }
    val zone = ZoneId.systemDefault()
    val mine = sessionsOf(s.lab.results).filter { it.t in s.out.effort.added && Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == date }
    if (mine.isNotEmpty()) {
        ESub("Added afterwards on this day")
        RowGroup {
            mine.forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(r.tag.replaceFirstChar { it.uppercase() }, "${eClock(r.t)} to ${eClock(r.t + r.durS * 1000L)} · added afterwards", value = "${r.during} bpm", chevron = true) { nav.open("test:session") }
            }
        }
    }
}

/** The day's heart line in 5-minute slots, with the picked span shaded. */
@Composable
private fun DayPickChart(bpm: IntArray, upTo: Int, start: Int, end: Int) {
    val step = 5
    val n = (bpm.size + step - 1) / step
    val vals = (0 until n).map { k ->
        val a = k * step
        if (a >= upTo) null else (a until minOf(a + step, upTo)).mapNotNull { bpm[it].takeIf { v -> v > 0 } }.takeIf { it.isNotEmpty() }?.average()
    }
    val d = ChartData(
        ChartKind.LINE, vals, (0 until n).map { Fmt.clock(it * step) }, listOf(0 to "00:00", 72 to "06:00", 144 to "12:00", 216 to "18:00").filter { it.first < n }, "bpm",
        { v -> "${v.roundToInt()}" },
        "The day's heart rate, the span from ${Fmt.clock(start)} to ${Fmt.clock(end)} shaded",
        shade = if (end > start) listOf((start / step)..((end - 1) / step).coerceAtLeast(start / step)) else emptyList(),
        yMin = ((vals.filterNotNull().minOrNull() ?: 40.0) - 10).coerceAtLeast(30.0), yMax = (vals.filterNotNull().maxOrNull() ?: 180.0) + 15,
    )
    Panel { AirChart(d, null, null, plot = 160.dp) }
}

/** A time with − 5, − 1, + 1, + 5 minute steps. */
@Composable
private fun TimeSteps(label: String, minute: Int, move: (Int) -> Unit) = Stepper(label, Fmt.clock(minute), listOf(-5, -1, 1, 5), move)

/** A label and time with step buttons beside it; the buttons go under the time when they do not fit (large text). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Stepper(label: String, time: String, steps: List<Int>, move: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.padding(top = 8.dp, end = 12.dp)) {
            T(label, AirType.secondary, color = air.text2)
            T(time, AirType.titleM, maxLines = 1)
        }
        Row { steps.forEach { k -> TextButton(if (k < 0) "−${-k}" else "+$k") { move(k) } } }
    }
}

@Composable
private fun ColumnScope.NightFixBlock(s: UiState, date: LocalDate) {
    val a = LocalActs.current
    val zone = ZoneId.systemDefault()
    // 6.0 C-80: the band's own night (an edited day keeps it apart), so a second edit keeps the band's times as the original
    val rec = s.insight?.year?.firstOrNull { it.date == date }
    val night = rec?.let { it.bandNight ?: it.night }
    if (night == null) { EmptyBlock("No night from your band ends on this day."); return }
    val edit = s.out.effort.nights[date]
    val os = night.start.toEpochMilli()
    val oe = night.end.toEpochMilli()
    var from by remember(date, os, edit) { mutableStateOf(edit?.fromMs ?: os) }
    var to by remember(date, os, edit) { mutableStateOf(edit?.toMs ?: oe) }
    val bandWords = "The band's times: ${eClock(os)} to ${eClock(oe)}, asleep ${Fmt.dur(night.asleep)}."
    Note(bandWords)
    EGap(8)
    NightSteps("Bed", from) { from += it * 60_000L }
    NightSteps("Wake", to) { to += it * 60_000L }
    EGap(8)
    val problem = NightEdits.problem(from, to, date, zone)
    val changed = from != os || to != oe
    if (problem != null) ToneLine(problem, Tone.WATCH)
    else if (changed) {
        val after = NightEdits.apply(night, NightEdit(date, from, to, os, oe, 0L), null)
        Note("With your times: in bed ${Fmt.dur(after.sleep.inBed)}, asleep ${Fmt.dur(after.sleep.asleep)} (${after.how}).")
    }
    EGap()
    if (edit != null) {
        // round 5 C-80: an edit that no longer applies (a pre-6.0 edit on a night 6.0 now joins) says so, never "Edited"
        val x = NightEdits.apply(night, edit, null)
        val applied = x.edited
        // round 6 C-80: the note names only the end that applied, so one night never shows two wake times
        if (applied) ToneLine(when (NightEdits.ends(x.sleep, edit)) {
            true to false -> "Edited: bed ${eClock(edit.fromMs)} (the band said ${eClock(edit.origFromMs)}); the wake is the band's ${eClock(x.sleep.end.toEpochMilli())}."
            false to true -> "Edited: wake ${eClock(edit.toMs)} (the band said ${eClock(edit.origToMs)}); the bed is the band's ${eClock(x.sleep.start.toEpochMilli())}."
            else -> "Edited: ${eClock(edit.fromMs)} to ${eClock(edit.toMs)} (the band said ${eClock(edit.origFromMs)} to ${eClock(edit.origToMs)})."
        }, Tone.NEUTRAL)
        else ToneLine("Your edit (${eClock(edit.fromMs)} to ${eClock(edit.toMs)}) is not applied: the band's night changed after it (${eClock(edit.origFromMs)} to ${eClock(edit.origToMs)} then). Set the times again to keep them.", Tone.WATCH)
        EGap(8)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (problem == null && changed && (edit == null || edit.fromMs != from || edit.toMs != to)) {
            FilledButton("Save the times") { a.out(OutCmd.Effort(EffortCmd.EditNight(NightEdit(date, from, to, os, oe, System.currentTimeMillis())))) }
        }
        if (edit != null) OutlinedButton("Undo") { a.out(OutCmd.Effort(EffortCmd.UndoNight(date))) }
    }
}

@Composable
private fun NightSteps(label: String, ms: Long, move: (Int) -> Unit) = Stepper(label, eClock(ms), listOf(-15, -5, 5, 15), move)
