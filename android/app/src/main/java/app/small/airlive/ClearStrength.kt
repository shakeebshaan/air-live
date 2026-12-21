package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.FitnessCenter
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.12 fork C, the screens:
 * - [RepFadeSection]: Q1 on the Circuit screen: the set in progress (each rep's time as a bar, the marked rep, the fade) or,
 *   with none running, the last circuit set by set against each exercise's usual.
 * - [StrengthCircuitSections]: Hourly circuit, at the end: Q2 push, pull and legs, Q5 circuit time, Q8 your best hour (short),
 *   Q3 the benchmarks with their due days.
 * - [BestHourWorkoutsRow]: Workouts: Q8's one line, opening "x412:strength/besthour" ([StrengthScreen]).
 * - [StrengthTestScreen]: "test:bench" and "test:bench.<id>" (a check-up step): Q3's routine screen (pick, count, check,
 *   keep), the due days and the trend of each benchmark.
 */

@Composable private fun StGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable private fun StSub(text: String) = T(text, AirType.titleS, Modifier.padding(top = 16.dp, bottom = 8.dp))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StStats(items: List<Pair<String, String>>) {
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

/** Step buttons ("−5", "−1", "+1", "+5") that wrap at large text. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StSteps(steps: List<Int>, move: (Int) -> Unit) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        steps.forEach { k -> OutlinedButton(if (k < 0) "−${-k}" else "+$k") { move(k) } }
    }
}

private fun sDay(ms: Long, zone: ZoneId): LocalDate = DayClock.dayOfMs(ms, zone)

private fun sClock(ms: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())

fun strengthIcon(id: String): ImageVector? = if (id == StrengthTests.BENCH || id.startsWith("bench.")) Icons.Rounded.FitnessCenter else null

/** "x412:strength/besthour". */
@Composable
fun StrengthScreen(id: String, s: UiState) {
    when (id) {
        "strength/besthour" -> TrainHourScreen(s)
        else -> DetailScreen("Strength", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- Q1 rep speed fade

private fun fadeInfo(f: SetFade?) = InfoText(
    what = "How much slower your last reps were than your first, set by set.",
    how = "Each rep's time is the gap since the rep before it (the first since the set's start), from the sensor that counts it; tapped reps have no time. " +
        "Gaps over 15 s are pauses: left out and counted. The fade is the mean of the last 3 rep times over the mean of the first 3, minus 1, from " +
        "${RepFade.NEED} rep times. At 30 % or more the set is close to its limit, and the rep where 3 reps in a row first average 1.3 times the first 3 " +
        "is marked. Your usual is the median fade of the same exercise's sets over the 4 weeks before (from ${RepFade.USUAL_NEED} sets; tagged days left out)." +
        (f?.fade?.let { " This set: first 3 ${RepFade.secs(f.first3!!)}, last 3 ${RepFade.secs(f.last3!!)}, ${RepFade.words(it)}." } ?: ""),
    from = "Rep times: this phone's proximity and motion sensors (the circuit's rep counter), timed on this phone.",
    good = "Compares set with set: a set that fades less than usual is not a stronger one by itself.",
)

private fun fadeLastWords(fade: Double): String {
    val p = (fade * 100).roundToInt()
    return when {
        p > 0 -> "Last reps $p % slower than the first"
        p < 0 -> "Last reps ${-p} % faster than the first"
        else -> "Last reps at the same speed as the first"
    }
}

private fun pauseWords(n: Int): String = if (n == 1) "1 pause over 15 s left out." else "$n pauses over 15 s left out."

/** Circuit screen: while a circuit runs, the set in progress; with none running, the last circuit set by set. */
@Composable
fun RepFadeSection(s: UiState) {
    val b = s.burn
    val l = b.live
    if (l != null && !s.past) { LiveFade(l); return }
    val zone = LocalClock.current.zone
    // a past day shown: that day's last circuit or nothing
    val day = s.hist.past?.date
    val r = (if (day != null) b.runs.filter { sDay(it.start, zone) == day }.maxByOrNull { it.start } else b.ins?.lastRun ?: b.runs.maxByOrNull { it.start }) ?: return
    LastFade(s, r)
}

@Composable
private fun LiveFade(l: CircuitLive) {
    val e = l.current ?: return
    val f = remember(l.index, l.repT, l.workFrom, l.reps) { RepFade.live(l) } ?: return
    Section("Rep speed", fadeInfo(f)) {
        T(e.name, AirType.titleS)
        StGap(4)
        if (f.timedMove) { Note("A timed move: the clock runs, so there are no rep times."); return@Section }
        if (f.timedReps == 0) {
            Note(if (e.count == Counting.TAP) "Tapped reps have no rep times: only the sensor's reps are timed." else "Each rep the sensor counts is timed here, the first from the start of the set.")
            return@Section
        }
        RepBars(f)
        StGap(8)
        val fade = f.fade
        when {
            fade == null -> Note("${f.times.size} rep times so far. The fade shows from ${RepFade.NEED}: the last 3 against the first 3.")
            f.close -> {
                ToneLine(fadeLastWords(fade) + ": close to your limit", Tone.WATCH, AirType.bodyStrong)
                f.mark?.let { StGap(4); Note("Rep $it marked: where 3 reps in a row first averaged 1.3 times the first 3.") }
            }
            else -> T(fadeLastWords(fade), AirType.bodyStrong)
        }
        if (f.pauses > 0) { StGap(4); Note(pauseWords(f.pauses)) }
    }
}

/** Each rep time as a bar; the dashed line at 1.3 times the first 3 reps' mean; the marked rep in the watch colour with a dot. */
@Composable
private fun RepBars(f: SetFade) {
    val c = air
    val ts = f.times
    if (ts.isEmpty()) return
    val limit = f.first3?.let { it * (1 + RepFade.LIMIT) }
    val top = max(ts.maxOf { it.ms }.toDouble(), limit ?: 0.0) * 1.15
    Column {
        T("Each bar: one rep's time · 0 to ${RepFade.secs(top)}, bottom to top", AirType.secondary, color = air.text2)
        StGap(4)
        val desc = "Rep times: " + ts.joinToString(", ") { "rep ${it.rep} ${RepFade.secs(it.ms.toDouble())}" } + (f.mark?.let { ". Rep $it marked." } ?: ".")
        Canvas(Modifier.fillMaxWidth().height(104.dp).semantics { contentDescription = desc }) {
            val w = size.width
            val h = size.height
            val slot = w / ts.size
            val bw = (slot * 0.7f).coerceAtMost(28.dp.toPx())
            ts.forEachIndexed { i, rt ->
                val bh = (rt.ms / top * h).toFloat()
                val x = i * slot + (slot - bw) / 2
                val marked = rt.rep == f.mark
                drawRect(if (marked) c.watch else c.accent, Offset(x, h - bh), Size(bw, bh))
                if (marked) drawCircle(c.watch, 4.dp.toPx(), Offset(x + bw / 2, (h - bh - 9.dp.toPx()).coerceAtLeast(5.dp.toPx())))
            }
            limit?.let { lv ->
                val y = (h - lv / top * h).toFloat()
                drawLine(c.text2, Offset(0f, y), Offset(w, y), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f)))
            }
        }
        StGap(4)
        Row(Modifier.fillMaxWidth()) {
            T("Rep ${ts.first().rep}", AirType.secondary, Modifier.weight(1f), air.text2)
            T("Rep ${ts.last().rep}", AirType.secondary, color = air.text2)
        }
        if (limit != null) {
            StGap(4)
            Note("Dashed line: 1.3 times the first 3 reps' mean (${RepFade.secs(limit)})." + if (f.mark != null) " The marked rep's bar has a dot over it." else "")
        }
    }
}

@Composable
private fun LastFade(s: UiState, r: CircuitRun) {
    val clock = LocalClock.current
    val zone = clock.zone
    val today = DayClock.today(clock)
    val runs = s.burn.runs
    Section("Rep speed, set by set", fadeInfo(null)) {
        Note("Your last circuit: ${Fmt.date(sDay(r.start, zone), today)} at ${sClock(r.start, zone)}")
        StGap(8)
        if (!RepFade.hasTimes(r)) { EmptyBlock("Rep times from 4.12 on: this circuit was kept before them."); return@Section }
        val sets = remember(r) { RepFade.run(r) }
        val usual = remember(runs, r) { sets.map { f -> if (f.enough) RepFade.usual(runs, f.name, r.start, zone, DayTags.now.keys) else null } }
        RowGroup {
            sets.forEachIndexed { i, f ->
                if (i > 0) Divider()
                ListRow(f.name, setWords(f, usual[i]), value = f.fade?.let { RepFade.words(it) } ?: "–")
            }
        }
        sets.filter { it.close }.forEach { f ->
            StGap(8)
            ToneLine("${f.name}: close to its limit" + (f.mark?.let { ", rep $it marked (where 3 reps in a row first averaged 1.3 times the first 3)" } ?: ""), Tone.WATCH)
        }
        val p = sets.sumOf { it.pauses }
        if (p > 0) { StGap(8); Note(pauseWords(p)) }
        StGap(8)
        Note("Compares set with set: each fade beside the same exercise's median fade over the 4 weeks before.")
    }
}

private fun setWords(f: SetFade, u: RepFade.Usual?): String = when {
    f.timedMove -> "a timed move: no rep times"
    f.timedReps == 0 -> "${f.reps} reps, none timed (tapped)"
    !f.enough -> "${f.reps} reps · too few timed reps: ${f.times.size} rep times of ${RepFade.NEED}"
    else -> "${f.reps} reps · first 3 ${RepFade.secs(f.first3!!)}, last 3 ${RepFade.secs(f.last3!!)}" + (u?.let { x ->
        x.median?.let { " · usual ${RepFade.words(it).replace(" %", "\u00A0%")} (${x.sets} sets)" } ?: " · usual from ${RepFade.USUAL_NEED} sets in 4 weeks (${x.sets} so far)"
    } ?: "")
}

// ---------------------------------------------------------------- Hourly circuit: Q2, Q5, Q8, Q3

/** Hourly circuit, at the end: Q2 balance, Q5 circuit time, Q8 best hour, Q3 benchmarks (each its own Section). */
@Composable
fun StrengthCircuitSections(s: UiState) {
    if (s.burn.runs.isNotEmpty()) {
        PushPullSection(s)
        CircuitTimeSection(s)
    }
    // the best hour is the last 90 days up to now: not drawn for a past day
    if (!s.past) TrainHourSection(s)
    BenchSection(s)
}

private fun pushPullInfo(v: PushPullView) = InfoText(
    what = "Your reps this week by movement type: push, pull, legs and whole body, and the push-to-pull ratio.",
    how = "Each circuit exercise sits in one group: push-ups (incline and knee too) and dips are push; pull-ups and assisted pull-ups pull; squats, " +
        "jump squats and lunges legs; burpees, jumping jacks and skips whole body; the plank is core, in seconds, shown apart; any other name is other. " +
        "Weeks start on Monday. The ratio is push reps over pull reps; your usual is the median of the 4 weeks before (from ${PushPull.USUAL_NEED} weeks with " +
        "both; tagged days left out). \"Being skipped\" shows only when one side has 0 reps this week and the other ${PushPull.SKIP_OTHER} or more." +
        " This week: ${v.week.of(MoveGroup.PUSH)} push, ${v.week.of(MoveGroup.PULL)} pull, ${PushPull.ratioWords(v.week.ratio)}.",
    from = "Your circuits' counted reps, kept on this phone.",
    good = "A count, not a rule: there is no right ratio for everyone.",
)

private fun tagWords(n: Int): String = when (n) { 0 -> ""; 1 -> " · 1 tagged day left out"; else -> " · $n tagged days left out" }

@Composable
internal fun PushPullSection(s: UiState) {
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    val date = s.hist.past?.date ?: today
    val runs = s.burn.runs
    val v = remember(runs, date) { PushPull.view(runs, date, clock.zone, DayTags.now.keys) }
    val w = v.week
    Section("Push, pull and legs", pushPullInfo(v)) {
        Note(if (date == today) "This week, from Monday ${Fmt.dayMonth(w.from)}" else "The week from Monday ${Fmt.dayMonth(w.from)}, up to ${Fmt.date(date, today)}")
        StGap(8)
        if (w.circuits == 0) EmptyBlock("No circuit this week yet: your reps by movement type show here.")
        else {
            StStats(
                listOf(MoveGroup.PUSH, MoveGroup.PULL, MoveGroup.LEGS, MoveGroup.WHOLE).map { it.word to "${w.of(it)} reps" } +
                    listOfNotNull(w.of(MoveGroup.OTHER).takeIf { it > 0 }?.let { "Other" to "$it reps" }),
            )
            if (w.plankS > 0) { StGap(8); Note("Core: plank ${w.plankS} s this week, held rather than counted, so it sits apart.") }
            StGap()
            v.skipped?.let { g ->
                val other = if (g == MoveGroup.PULL) MoveGroup.PUSH else MoveGroup.PULL
                ToneLine("${g.word} is being skipped: 0 ${g.word.lowercase()} reps this week against ${w.of(other)} ${other.word.lowercase()}", Tone.WATCH)
                StGap()
            }
            ValueRows(listOf(
                Triple("Push to pull", "this week: ${w.of(MoveGroup.PUSH)} push, ${w.of(MoveGroup.PULL)} pull", PushPull.ratioWords(w.ratio)),
                Triple(
                    "Your usual",
                    v.usualRatio?.let { "median of ${v.ratioWeeks} weeks before" } ?: "from ${PushPull.USUAL_NEED} weeks with both: ${v.ratioWeeks} so far",
                    v.usualRatio?.let { PushPull.ratioWords(it) } ?: "–",
                ),
            ))
        }
        StSub("The 4 weeks before")
        RowGroup {
            v.before.forEachIndexed { i, wk ->
                if (i > 0) Divider()
                ListRow(
                    "Week of ${Fmt.dayMonth(wk.from)}",
                    (if (wk.circuits == 0) "no circuits" else "push ${wk.of(MoveGroup.PUSH)} · pull ${wk.of(MoveGroup.PULL)} · legs ${wk.of(MoveGroup.LEGS)} · whole body ${wk.of(MoveGroup.WHOLE)}") + tagWords(wk.tagged),
                    value = if (wk.circuits == 0) "–" else PushPull.ratioWords(wk.ratio),
                )
            }
        }
    }
}

private fun timeInfo(ct: CircuitTime?) = InfoText(
    what = "How long your circuit took: total time, work against rest, and reps a minute of work.",
    how = "Work is each exercise's span from its start until its target, Done or the end of its clock; rest is the time between those spans; the total " +
        "runs from the start to the end of the last exercise. Reps a minute = counted reps over the work minutes of the counted exercises (timed " +
        "moves such as the plank left out). The change sets the newest run beside the newest run of the same exercises 21 or more days before it " +
        "(tagged days left out)." +
        (ct?.takeIf { it.spans }?.let { " This one: work ${CircuitTimes.dur(it.workMs!!)}, rest ${CircuitTimes.dur(it.restMs!!)}, ${it.reps} reps." } ?: ""),
    from = "The circuit's own clock on this phone.",
    good = "The same reps done faster is progress that the beats-used number can miss.",
)

@Composable
internal fun CircuitTimeSection(s: UiState) {
    val clock = LocalClock.current
    val zone = clock.zone
    val today = DayClock.today(clock)
    val date = s.hist.past?.date ?: today
    val endOf = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
    val runs = s.burn.runs
    val r = remember(runs, date) { runs.filter { it.start <= endOf }.maxByOrNull { it.start } } ?: return
    val ct = remember(r) { CircuitTimes.of(r) }
    val same = remember(runs, r) { CircuitTimes.same(runs, r.key, r.start) }
    val p = remember(runs, r) { CircuitTimes.progress(runs, r, zone, DayTags.now.keys) }
    Section("Circuit time", timeInfo(ct)) {
        Note("Last circuit: ${Fmt.date(sDay(r.start, zone), today)} at ${sClock(r.start, zone)} · ${TrainHour.keyWords(r.key)}")
        StGap(8)
        if (!ct.spans) {
            StStats(listOf("Total" to CircuitTimes.dur(ct.totalMs), "Reps" to "${ct.reps}"))
            StGap(8)
            Note("Timed from 4.12 on: this circuit was kept before, so its work, rest and reps a minute are not known.")
        } else {
            StStats(listOf(
                "Total" to CircuitTimes.dur(ct.totalMs), "Work" to CircuitTimes.dur(ct.workMs!!), "Rest" to CircuitTimes.dur(ct.restMs!!),
                "Reps a minute" to (ct.repsPerMin?.let { Fmt.num(it, 1) } ?: "–"),
            ))
            if (ct.timedMoves.isNotEmpty()) { StGap(8); Note("${ct.timedMoves.joinToString(", ")} left out of reps a minute: timed, not counted.") }
        }
        if (same.size >= 2) {
            StSub("The same circuit, last ${same.size} runs")
            TimeChart(same, zone, today, total = true)
            if (same.count { it.repsPerMin != null } >= 2) {
                StGap()
                TimeChart(same, zone, today, total = false)
            }
        }
        StGap()
        if (p != null) {
            if (p.fasterMs > CircuitTimes.SAME_MS) ToneLine(CircuitTimes.line(p), Tone.GOOD, AirType.bodyStrong) else T(CircuitTimes.line(p), AirType.bodyStrong)
        } else Note("The change shows once this circuit has 2 runs 21 or more days apart.")
    }
}

@Composable
private fun TimeChart(pts: List<CircuitTime>, zone: ZoneId, today: LocalDate, total: Boolean) {
    var sel by remember(pts, total) { mutableStateOf<Int?>(null) }
    val vals = pts.map { if (total) it.totalMs / 60_000.0 else it.repsPerMin }
    val labels = pts.map { "${Fmt.date(sDay(it.start, zone), today)} ${sClock(it.start, zone)}" }
    val ticks = listOf(0 to Fmt.dayMonth(sDay(pts.first().start, zone)), pts.lastIndex to Fmt.dayMonth(sDay(pts.last().start, zone)))
    val known = vals.filterNotNull()
    AirChart(
        ChartData(
            ChartKind.LINE, vals, labels, ticks, if (total) "Total time, min" else "Reps a minute of work",
            { v -> if (total) CircuitTimes.dur((v * 60_000).roundToInt().toLong()) else Fmt.num(v, 1) },
            (if (total) "Total time of the last ${pts.size} runs, oldest first: " else "Reps a minute of work of the last ${pts.size} runs, oldest first: ") +
                vals.joinToString(", ") { v -> v?.let { if (total) CircuitTimes.dur((it * 60_000).roundToInt().toLong()) else Fmt.num(it, 1) } ?: "none" },
            yMin = known.minOrNull()?.let { (it * 0.85).coerceAtLeast(0.0) }, yMax = known.maxOrNull()?.let { it * 1.1 + 0.1 },
        ),
        sel, { sel = it }, plot = 140.dp,
    )
}

// ---------------------------------------------------------------- Q8 your best hour to train

private fun hourInfo(v: TrainHourView?) = InfoText(
    what = "Your circuits and workouts by time of day, in 2-hour slots.",
    how = "The last 90 days. For each circuit: the beats it used (the band's minutes during it, each minute's bpm times its share of the minute; counted " +
        "with readings in 80 % of its time) over its minutes, start to end (its average heart rate), its peak and 1-minute drop from the band's live heart rate, and its mean rep time. " +
        "For each band workout: its average and highest heart rate, 2-minute drop and load. A slot shows the medians from ${TrainHour.NEED} sessions. " +
        "The same-circuit line needs two slots with ${TrainHour.NEED} or more runs of the same exercises each. Tagged days are left out." +
        (v?.let { " Now: ${it.nCircuits} circuits, ${it.nWorkouts} workouts" + (if (it.tagged > 0) ", ${it.tagged} on tagged days left out." else ".") } ?: ""),
    from = "Heart rate: your band (live during circuits; minutes and workouts through Health Connect). Reps and times: this phone.",
    good = "A link, not a cause: the hour comes with sleep, food and the day around it.",
)

@Composable
private fun trainHour(s: UiState): TrainHourView {
    val clock = LocalClock.current
    val runs = s.burn.runs
    val beats = s.out.strength.beats
    val ws = s.insight?.workouts?.items.orEmpty()
    return remember(runs, beats, ws) { TrainHour.view(TrainHour.sessions(runs, beats, ws), clock.zone, clock.millis(), DayTags.now.keys) }
}

private fun hourSlotLine(h: HourSlot, circuits: Boolean): String {
    // each fact kept on one line: its number and unit never split
    fun keep(t: String) = t.replace(' ', '\u00A0')
    return if (circuits) {
        listOfNotNull(
            h.perMin?.let { keep("average ${it.roundToInt()} bpm") }, h.peak?.let { keep("peak ${it.roundToInt()} bpm") },
            h.drop?.let { keep("1-min drop ${it.roundToInt()} bpm") }, h.repMs?.let { keep("rep ${RepFade.secs(it)}") },
        ).joinToString(" · ").ifEmpty { "no band readings in these circuits" }
    } else {
        listOfNotNull(
            h.perMin?.let { keep("average ${it.roundToInt()} bpm") }, h.peak?.let { keep("highest ${it.roundToInt()} bpm") },
            h.drop?.let { keep("2-min drop ${it.roundToInt()} bpm") }, h.load?.let { keep("load ${it.roundToInt()}") },
        ).joinToString(" · ").ifEmpty { "no heart readings in these workouts" }
    }
}

@Composable
private fun SlotRows(slots: List<HourSlot>, circuits: Boolean) {
    RowGroup {
        slots.forEachIndexed { i, h ->
            if (i > 0) Divider()
            val what = if (circuits) "circuits" else "workouts"
            // the count opens the line (no value column, so the medians keep the row's width at large text)
            ListRow(
                h.words,
                if (h.shown) "${h.n} $what · " + hourSlotLine(h, circuits) else "${h.n} of ${TrainHour.NEED} $what: not shown yet",
            )
        }
    }
}

@Composable
private fun SameLine(v: TrainHourView) {
    val sm = v.same
    if (sm == null) {
        Note("Not enough runs of one circuit in two slots yet: the comparison needs ${TrainHour.NEED} runs of the same exercises in each of two slots.")
        return
    }
    T(TrainHour.line(sm), AirType.bodyStrong)
    StGap(4)
    Note("${TrainHour.keyWords(sm.key)}: a median ${sm.low.roundToInt()} beats a run (${sm.nLow} runs) against ${sm.high.roundToInt()} (${sm.nHigh} runs).")
}

@Composable
internal fun TrainHourSection(s: UiState) {
    val nav = LocalNav.current
    val v = trainHour(s)
    Section("Your best hour to train", hourInfo(v)) {
        if (v.sessions == 0) { EmptyBlock("Fills in as you train: each 2-hour slot shows from ${TrainHour.NEED} sessions."); return@Section }
        if (v.circuits.isNotEmpty()) SlotRows(v.circuits, circuits = true) else Note("No circuit in the last 90 days: band workouts are on the full view.")
        StGap()
        SameLine(v)
        StGap(8)
        Note("A link, not a cause: the hour comes with sleep, food and the day around it.")
        StGap(8)
        TextButton("Circuits and workouts by the hour") { nav.open(X412.ROUTE + "strength/besthour") }
    }
}

/** Workouts, near the end: one line opening the best-hour screen. */
@Composable
fun BestHourWorkoutsRow(s: UiState) {
    val nav = LocalNav.current
    if (s.past) return
    val v = trainHour(s)
    if (v.sessions == 0) return
    val fullest = (v.circuits + v.workouts).maxOfOrNull { it.n } ?: 0
    Section("Best hour to train") {
        RowGroup {
            ListRow(
                "Your best hour to train",
                v.same?.let { TrainHour.line(it) }
                    ?: if (fullest >= TrainHour.NEED) "Circuits and workouts by time of day" else "Circuits and workouts by time of day · the fullest slot has $fullest of ${TrainHour.NEED}",
                Icons.Rounded.Schedule, chevron = true,
            ) { nav.open(X412.ROUTE + "strength/besthour") }
        }
    }
}

@Composable
private fun TrainHourScreen(s: UiState) {
    val v = trainHour(s)
    val st = s.out.strength
    DetailScreen("Your best hour to train", hourInfo(v)) {
        Section("Circuits by time of day") {
            if (v.circuits.isEmpty()) { EmptyBlock("No circuit in the last 90 days."); return@Section }
            val shown = v.circuits.filter { it.shown && it.perMin != null }
            if (shown.size >= 2) {
                var sel by remember { mutableStateOf<Int?>(null) }
                AirChart(
                    ChartData(
                        ChartKind.BARS, shown.map { it.perMin }, shown.map { it.words }, shown.indices.map { it to String.format(java.util.Locale.US, "%02d", shown[it].fromH) },
                        "Median average heart rate over the circuit, slots with ${TrainHour.NEED}+ circuits", { "${it.roundToInt()}" },
                        "Median average heart rate over the circuit by slot: " + shown.joinToString(", ") { "${it.words} ${it.perMin!!.roundToInt()}" },
                        yMin = 0.0,
                    ),
                    sel, { sel = it }, plot = 160.dp,
                )
                StGap(4)
                Note("Each bar starts at its slot's hour (06 = 06:00 to 08:00).")
                StGap()
            }
            SlotRows(v.circuits, circuits = true)
            if (st.at == 0L && st.beats.isEmpty()) { StGap(8); Note("Reading your band's minutes for the beats each circuit used…") }
        }
        Section("The same circuit at two hours") { SameLine(v) }
        Section("Band workouts by time of day") {
            if (v.workouts.isEmpty()) EmptyBlock("No band workout in the last 30 days.")
            else SlotRows(v.workouts, circuits = false)
            StGap(8)
            Note("Band workouts are the last 30 days your band shares. Their drop is over 2 minutes, a circuit's over 1, so the two are shown apart.")
        }
        Section("What it stands on") {
            Note("The last 90 days: ${v.nCircuits} circuits and ${v.nWorkouts} band workouts" + (if (v.tagged > 0) "; ${v.tagged} on tagged days left out." else "."))
            StGap(8)
            Note("A link, not a cause: the hour comes with sleep, food and the day around it.")
        }
    }
}

// ---------------------------------------------------------------- Q3 strength benchmarks

private fun benchInfo() = InfoText(
    what = "Six strength benchmarks, once a month: most push-ups in one set, most pull-ups, plank hold, dead hang, wall sit and sit-to-stands in 30 seconds.",
    how = "Each starts after a 5-second count. Push-ups are counted by the proximity sensor with the phone under your chest; pull-ups and sit-to-stands " +
        "by the motion sensor in your pocket (the circuit's rep counters); the holds by a clock you stop. You check the number and correct it before it " +
        "is kept. The band's highest live reading from Go until 15 seconds after the end is kept with it as the peak. Each is due 30 days after you last did it.",
    from = "Reps and seconds: this phone's sensors and clock, and your corrections. Heart rate: your band, live.",
    good = "Home tests, not medical ones: compare yourself with yourself, on a rested morning, in the same order.",
)

private fun benchSecInfo() = InfoText(
    what = "Your strength benchmarks: when each was last done and when the next is due.",
    how = "Each benchmark's last kept result and its date; the next is due 30 days after it. Each opens the benchmark's own screen.",
    from = "Your kept benchmark results on this phone.",
    good = "Same morning, same order, same warm-up make them comparable.",
)

private fun trendInfo(b: Bench, t: BenchTrend) = InfoText(
    what = "Your strength benchmark trend: the last 12 results of one benchmark and how fast it changes.",
    how = "The least-squares slope of the last ${Benchmarks.TREND_N} results against their dates, times 30 days, from ${Benchmarks.TREND_NEED} results. " +
        "The best is the highest result kept. ${b.title}: ${b.method}." +
        (t.perMonth?.let { " Now: ${perMonth(it, b)} over ${t.pts.size} results." } ?: " Now: ${t.pts.size} results."),
    from = "Your kept results of this benchmark on this phone.",
    good = "A month apart on the same morning routine reads best; one off day moves a short trend a lot.",
)

private fun perMonth(v: Double, b: Bench): String = (if (v >= 0) "+" else "−") + Fmt.num(abs(v), 1) + " ${b.unit} a month"

private fun benchCountWords(b: Bench, has: Boolean): String = when (b.how) {
    BenchHow.NEAR -> if (has) "Counted by the proximity sensor: a push-up each time your chest comes down to the phone. Fix it with One more or One less; you check it before it is kept."
        else "This phone has no proximity sensor: tap One more for each push-up."
    BenchHow.MOTION -> if (has) "Counted by the motion sensor in your pocket: a rep for each up-and-down. Fix it with One more or One less; you check it before it is kept."
        else "This phone has no motion sensor: tap One more for each rep."
    BenchHow.HOLD -> "A clock: it starts at Go and stops when you tap Stop the clock. You check the seconds before they are kept."
}

private fun holdClock(s: Int): String = String.format(java.util.Locale.US, "%d:%02d", s / 60, s % 60)

/** Hourly circuit: each benchmark's last result and due day (today), or the ones done on a past day shown. */
@Composable
internal fun BenchSection(s: UiState) {
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    if (s.past) {
        val d = s.hist.past?.date ?: return
        val done = s.lab.results.filter { r -> Bench.entries.any { it.key == r.key } && sDay(r.t, clock.zone) == d }
        if (done.isEmpty()) return
        Section("Strength benchmarks", benchSecInfo()) {
            RowGroup {
                done.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    val b = Bench.entries.first { it.key == r.key }
                    ListRow(b.title, Benchmarks.peakOf(r.extra)?.let { "peak $it bpm" } ?: "no peak kept", value = Benchmarks.value(b, r.value))
                }
            }
        }
        return
    }
    Section("Strength benchmarks", benchSecInfo()) {
        Note("Once a month, on a rested morning, in the same order. Each is due 30 days after you last did it.")
        StGap(8)
        BenchRows(s, today, open = true)
        StGap()
        TonalButton("Open the benchmarks", Icons.Rounded.FitnessCenter) { nav.open("test:" + StrengthTests.BENCH) }
    }
}

@Composable
private fun BenchRows(s: UiState, today: LocalDate, open: Boolean) {
    val nav = LocalNav.current
    val zone = LocalClock.current.zone
    RowGroup {
        Bench.entries.forEachIndexed { i, b ->
            if (i > 0) Divider()
            val last = Benchmarks.last(s.lab.results, b)
            val sub = last?.let { r ->
                val d = sDay(r.t, zone)
                val due = Benchmarks.due(d)
                "last ${Fmt.date(d, today)} · " + when {
                    due.isAfter(today) -> "next due ${Fmt.date(due, today)}"
                    due == today -> "due today"
                    else -> "due since ${Fmt.date(due, today)}"
                }
            } ?: "not done yet · about ${b.mins} min"
            ListRow(b.title, sub, value = last?.let { Benchmarks.value(b, it.value) }, chevron = open, onClick = if (open) ({ nav.open("test:bench.${b.id}") }) else null)
        }
    }
}

/** "test:bench" (pick one) and "test:bench.<id>" (a check-up step: that one picked). */
@Composable
fun StrengthTestScreen(id: String, s: UiState) {
    if (id == StrengthTests.BENCH || id.startsWith("bench.")) BenchScreen(s, Benchmarks.fromRoute(id))
    else DetailScreen("Test", null) { EmptyBlock("This test is not in this build.") }
}

@Composable
private fun BenchScreen(s: UiState, pre: Bench?) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    val run = s.lab.run as? BenchRun
    val running = run != null && s.lab.running
    // the one picked (a check-up step's own, else the first not done today); the trend follows it, or the test on screen
    var pick by remember(pre) {
        mutableStateOf(pre ?: Bench.entries.firstOrNull { b -> Benchmarks.last(s.lab.results, b)?.let { sDay(it.t, clock.zone) != today } ?: true } ?: Bench.PUSHUPS)
    }
    // a finished benchmark's result goes when the screen is left
    DisposableEffect(Unit) { onDispose { if (!Lab.running) a.lab(LabCmd.Close) } }
    DetailScreen("Strength benchmarks", benchInfo()) {
        when {
            running -> BenchLive(s, run!!)
            run != null -> BenchDone(s, run)
            else -> BenchPick(s, pick) { pick = it }
        }
        Section("Once a month") { BenchRows(s, today, open = false) }
        BenchTrendSection(s, run?.bench ?: pick)
    }
}

@Composable
private fun BenchPick(s: UiState, pick: Bench, onPick: (Bench) -> Unit) {
    val a = LocalActs.current
    Section("Pick a benchmark") {
        ChoiceChips(Bench.entries.map { it.short }, pick.ordinal) { onPick(Bench.entries[it]) }
        StGap()
        T(pick.title, AirType.titleS)
        StGap(4)
        T(pick.doIt, AirType.body)
        StGap(8)
        Note(benchCountWords(pick, pick.sensor?.let { LabSensors.has(s, it) } ?: true))
        StGap(16)
        when {
            s.past -> Note("Tests run on today only.")
            s.lab.running -> { val nv = LocalNav.current; EmptyBlock("Another test is running: stop it first.", s.lab.run?.kind?.let { k -> CardAction("Open") { nv.open("test:$k") } }) } // round 6 C-148: a link to it
            else -> FilledButton("Start: ${pick.short.lowercase()}", Icons.Rounded.PlayArrow, Modifier.fillMaxWidth()) { a.lab(LabCmd.Start(StrengthTests.BENCH, pick.id)) }
        }
        s.lab.refusal(StrengthTests.BENCH)?.let { StGap(8); ToneLine(it, Tone.WATCH) }
        StGap(8)
        Note("A 5-second count gets you ready. With the band linked, its peak heart rate is kept with the result; without it, no peak.")
    }
}

@Composable
private fun BenchHeart(s: UiState, r: BenchRun) {
    val live = s.bpm?.takeIf { s.connected && s.hrStaleS < 5 }
    Note(
        when {
            live == null && r.peak == null -> "No band reading: this try keeps no peak heart rate."
            live == null -> "Peak so far ${r.peak} bpm; the band's readings stopped."
            else -> "Heart $live bpm" + (r.peak?.let { " · peak so far $it bpm" } ?: "")
        },
    )
}

@Composable
private fun BenchLive(s: UiState, r: BenchRun) {
    val a = LocalActs.current
    val b = r.bench
    Section(b.title) {
        when (r.phase) {
            BenchPhase.READY -> {
                ValueUnit("${r.readyLeft}", "s, get ready", AirType.hero)
                StGap(8)
                T(b.doIt, AirType.body)
                // round 7 C-161: a pocket count does not hold the screen
                if (b.how == BenchHow.MOTION && r.sensor) { StGap(8); Note("Turn the screen off: it goes on.") }
            }
            BenchPhase.COUNT -> if (b.hold) {
                ValueUnit(holdClock(r.elapsedS), "held", AirType.hero)
                StGap(8)
                Note("The clock runs from Go. Stop it the moment the hold ends.")
                StGap()
                FilledButton("Stop the clock", Icons.Rounded.Stop, Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("done")) }
            } else {
                r.left?.let { left ->
                    ValueUnit("$left", "s left")
                    StGap(4)
                    ProgressBar(1f - left / (b.limitS ?: 30).toFloat())
                    StGap()
                }
                ValueUnit("${r.value}", "reps", AirType.hero)
                StGap(8)
                // side by side; one under the other at large text (never squeezed)
                if (LocalDensity.current.fontScale > 1.5f) {
                    FilledButton("One more", Icons.Rounded.Add, Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("plus")) }
                    StGap(8)
                    OutlinedButton("One less", Icons.Rounded.Remove, Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("minus")) }
                } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton("One less", Icons.Rounded.Remove, Modifier.weight(1f)) { a.lab(LabCmd.Act("minus")) }
                    FilledButton("One more", Icons.Rounded.Add, Modifier.weight(1f)) { a.lab(LabCmd.Act("plus")) }
                }
                StGap(8)
                Note(if (!r.sensor) "No sensor for this on this phone: tap One more for each rep." else if (b.how == BenchHow.NEAR) "Counted by the proximity sensor under your chest." else "Counted by the motion sensor in your pocket.")
                // round 7 C-161: a pocket count does not hold the screen
                if (b.how == BenchHow.MOTION && r.sensor) { StGap(4); Note("Turn the screen off: it goes on.") }
                if (b.limitS == null) {
                    StGap()
                    TonalButton("Done: check the count", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("done")) }
                }
            }
            BenchPhase.CHECK -> {
                T("Check the number before it is kept", AirType.titleS)
                StGap(8)
                ValueUnit("${r.value}", b.unit, AirType.hero)
                Note(
                    when {
                        r.value != r.counted -> (if (b.hold) "The clock said " else if (r.sensor) "The sensor counted " else "You tapped ") + "${r.counted}; corrected to ${r.value}."
                        b.hold -> "From the clock."
                        r.sensor -> "Counted by the sensor."
                        else -> "Your taps."
                    },
                )
                StGap(8)
                StSteps(if (b.hold) listOf(-5, -1, 1, 5) else listOf(-1, 1)) { k ->
                    a.lab(LabCmd.Act(when (k) { -5 -> "minus5"; -1 -> "minus"; 1 -> "plus"; else -> "plus5" }))
                }
                // round 7 C-166: a pocket count waits 5 minutes for this check, then nothing is kept
                if (b.how == BenchHow.MOTION) { StGap(8); Note("Check it within 5 minutes: a count left unchecked is not kept.") }
                StGap()
                // round 7 C-166: Keep is the check ("keep"), then the end; the notification's Stop keeps no unchecked count
                FilledButton("Keep ${r.value} ${b.unit}", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("keep")); a.lab(LabCmd.Stop) }
            }
            BenchPhase.DONE -> {}
        }
        StGap()
        BenchHeart(s, r)
        StGap(8)
        TextButton(if (r.phase == BenchPhase.CHECK) "Leave this try out" else "Stop without keeping") { a.lab(LabCmd.Act("discard")); a.lab(LabCmd.Stop) }
    }
}

@Composable
private fun BenchDone(s: UiState, r: BenchRun) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    val b = r.bench
    Section("Result") {
        if (!r.kept) {
            // round 7 C-166: an unchecked pocket count is never kept (never their best, due date or trend)
            ToneLine(
                when {
                    r.leftAlone -> "Left alone: nothing kept."
                    r.unchecked -> "Stopped before your check: nothing kept."
                    r.discarded -> "Left out: nothing kept."
                    else -> "Nothing to keep: 0 ${b.unit}."
                },
                Tone.WATCH,
            )
            if (r.unchecked) { StGap(8); Note("A count from your pocket is kept only after you check it, so an unchecked count never becomes your best.") }
        } else {
            T(b.title, AirType.titleS)
            ValueUnit("${r.value}", b.unit, AirType.numL)
            StGap(8)
            val kept = s.lab.justKept.firstOrNull { it.key == b.key }
            val prev = s.lab.of(b.key).lastOrNull { it.t != kept?.t }
            ValueRows(listOfNotNull(
                Triple("Peak heart rate", "the band's highest from Go to 15 s after", r.peak?.let { "$it bpm" } ?: "no band reading"),
                prev?.let { Triple("Last time", Fmt.date(sDay(it.t, clock.zone), today), Benchmarks.value(b, it.value)) },
                Triple("Next due", "30 days from today", Fmt.date(Benchmarks.due(today), today)),
            ))
            if (r.value != r.counted) { StGap(8); Note("Counted ${r.counted}, kept as ${r.value} after your check.") }
        }
        StGap(16)
        TonalButton("Done") { a.lab(LabCmd.Close) }
    }
}

@Composable
private fun BenchTrendSection(s: UiState, b: Bench) {
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = DayClock.today(clock)
    val t = remember(s.lab.results, b) { Benchmarks.trend(s.lab.results, b) }
    Section("Trend: ${b.short.lowercase()}", trendInfo(b, t)) {
        if (t.pts.isEmpty()) { EmptyBlock("Your ${b.short.lowercase()} results show here after the first one."); return@Section }
        if (t.pts.size >= 2) {
            var sel by remember(b) { mutableStateOf<Int?>(null) }
            val days = t.pts.map { sDay(it.t, clock.zone) }
            val vals = t.pts.map { it.value }
            AirChart(
                ChartData(
                    ChartKind.LINE, vals, days.map { Fmt.date(it, today) }, listOf(0 to Fmt.dayMonth(days.first()), days.lastIndex to Fmt.dayMonth(days.last())),
                    b.unit, { v -> Benchmarks.value(b, v) },
                    "${b.title}, the last ${t.pts.size} results, oldest first: " + t.pts.joinToString(", ") { Benchmarks.value(b, it.value) },
                    yMin = (vals.min() * 0.8).coerceAtLeast(0.0), yMax = vals.max() * 1.15 + 1,
                ),
                sel, { sel = it }, plot = 160.dp,
            )
            StGap()
        }
        val last = t.pts.last()
        StStats(listOfNotNull(
            "Last" to Benchmarks.value(b, last.value),
            t.best?.let { "Best" to Benchmarks.value(b, it.value) },
            t.perMonth?.let { "Trend" to perMonth(it, b) },
        ))
        StGap(8)
        Note(if (t.perMonth == null) "The trend shows from ${Benchmarks.TREND_NEED} results: ${t.pts.size} so far." else "Trend: the straight line through the last ${t.pts.size} results, per month.")
        Benchmarks.peakOf(last.extra)?.let { StGap(4); Note("Peak heart rate last time: $it bpm.") }
        StGap(8)
        TextButton("History of ${b.title.lowercase()}") { nav.open("number:${b.key}") }
    }
}
