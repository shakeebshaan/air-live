package app.small.airlive

import android.hardware.Sensor
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AirlineSeatFlat
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.EventAvailable
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Spa
import androidx.compose.material.icons.rounded.WbSunny
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.roundToInt

/*
 * Air Live 4.11 fork T, the screens: the four short checks (O1 morning check, O6 one-minute downshift, O8 slow breath out,
 * O9 breaths a minute with the phone on your chest) in the tests' shared frame, the U8 check-up day routine with its card
 * on Today and its "then against now" page ("x411:checks/compare"). Home checks, not medical ones: every number is set
 * against your own earlier ones, in words, with no verdict.
 */

private const val R_COMPARE = "checks/compare"

fun checksIcon(id: String): ImageVector? = when (id) {
    "morning" -> Icons.Rounded.WbSunny
    "downshift" -> Icons.Rounded.Spa
    "breathout" -> Icons.Rounded.HourglassBottom
    "chestbreath" -> Icons.Rounded.AirlineSeatFlat
    "checkup" -> Icons.Rounded.EventAvailable
    else -> null
}

@Composable
fun ChecksTestScreen(id: String, s: UiState) {
    when (id) {
        "morning" -> MorningScreen(s)
        "downshift" -> DownScreen(s)
        "breathout" -> BreathOutScreen(s)
        "chestbreath" -> ChestScreen(s)
        "checkup" -> CheckupScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This check is not in this build.") }
    }
}

@Composable
fun ChecksScreen(id: String, s: UiState) {
    when (id) {
        R_COMPARE -> CheckupCompareScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

// ---------------------------------------------------------------- shared pieces

@Composable private fun CkGap(h: Int = 8) = Spacer(Modifier.height(h.dp))

private fun ckBpm(v: Number?): String = v?.let { Fmt.bpm(it) } ?: "–"

private fun ckSigned(v: Double, unit: String): String {
    val r = v.roundToInt()
    return (if (r > 0) "+$r" else if (r < 0) "−${-r}" else "0") + " $unit"
}

/** "0:00", "0:30" ... under a one-value-a-second chart. */
private fun ckTicks(n: Int): List<Pair<Int, String>> {
    if (n <= 1) return listOf(0 to "0:00")
    val step = when { n <= 90 -> 15; n <= 240 -> 60; else -> 120 }
    return (0 until n step step).map { it to TrackMath.clock(it.toLong()) }
}

/** A check's heart rate, one value a second (gaps stay gaps), with shaded seconds and named marks. */
@Composable
private fun CkTrace(trace: List<Int?>, summary: String, shade: List<IntRange> = emptyList(), marks: List<Pair<Int, String>> = emptyList()) {
    if (trace.count { it != null } < 2) {
        Note("The line draws as the band's readings come in.")
        return
    }
    Panel {
        AirChart(
            ChartData(
                ChartKind.LINE, trace.map { it?.toDouble() }, trace.indices.map { TrackMath.clock(it.toLong()) }, ckTicks(trace.size),
                "bpm", { Fmt.bpm(it) }, summary, shade = shade, marks = marks,
            ),
            null, null, plot = 140.dp,
        )
    }
}

/** The last 30 results of a check as a line over their dates. */
@Composable
private fun CkTrend(points: List<Pair<LocalDate, Double>>, unit: String, fmt: (Double) -> String, summary: String, empty: String) {
    if (points.size < 2) { Note(empty); return }
    val p = points.sortedBy { it.first }.takeLast(30)
    val today = LocalDate.now(LocalClock.current)
    Panel {
        AirChart(
            ChartData(ChartKind.LINE, p.map { it.second }, p.map { Fmt.date(it.first, today) }, dayTicks(p.map { it.first }, today), unit, fmt, summary),
            null, null, plot = 140.dp,
        )
    }
}

/** A result against the median of 3 or more earlier ones, in plain words (no better or worse). */
@Composable
private fun CkUsual(value: Double, usual: Double?, unit: String, near: Double, lower: String = "below", higher: String = "above") {
    if (usual == null) { Note("Your usual shows after 3 tries."); return }
    val d = value - usual
    val u = "${Fmt.num(usual, if (unit == "s") 1 else 0)} $unit"
    if (abs(d) < near) ToneLine("About your usual ($u)", Tone.NEUTRAL)
    else ToneLine("${Fmt.num(abs(d), if (unit == "s") 1 else 0)} $unit ${if (d < 0) lower else higher} your usual ($u)", Tone.NEUTRAL)
}

private fun usualOf(s: UiState, key: String): Double? = HeartMath.usual(s.lab.results, key, s.lab.justKept.firstOrNull { it.key == key }?.t)

private fun dayOf(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

// ---------------------------------------------------------------- O1 morning check

private fun morningInfo(r: MorningRun?) = InfoText(
    what = "The lowest minute of your heart rate in 3 minutes sitting still, set beside the band's own resting figure from the night.",
    how = "For 3 minutes every live reading from your band is put in its second. Each 60-second stretch with readings in at least 50 of its seconds is averaged; the lowest of those averages is kept. " +
        "Your usual time is the middle start time of your last 7 checks; a check more than an hour off it says so, and one started at 11:00 or later is kept and marked not morning." +
        (r?.low?.let { l -> " This one: ${Fmt.num(l, 1)} bpm" + (r.rest?.let { "; the band's resting figure $it bpm" } ?: "") + "." } ?: ""),
    from = "Heart rate: your band, live. The resting figure: your band, through Health Connect. Worked out on this phone.",
    good = "Same chair, same posture, same hour each morning, before coffee: then the days compare.",
)

@Composable
private fun MorningScreen(s: UiState) {
    val clock = LocalClock.current
    val zone = clock.zone
    val today = LocalDate.now(clock)
    val r = s.lab.run as? MorningRun
    val info = morningInfo(r?.takeIf { it.done })
    val rest = Checks.bandRest(s, today)
    val usual = Checks.usualStart(s.lab.results, zone, s.lab.justKept.firstOrNull { it.key == Checks.KEY_MORNING }?.t)
    LabFrame(
        "morning", s, info,
        intro = {
            CkGap()
            Note("Sit down at the same time each morning, before coffee, and keep still and quiet for 3 minutes. Air Live keeps the lowest minute of your heart rate.")
            CkGap()
            ValueRows(listOf(
                Triple("Your usual time", usual?.let { "the middle of your last 7 checks" } ?: "shows after 3 checks", usual?.let { Fmt.clock(it) } ?: "–"),
                Triple("The band's resting figure", rest?.let { Fmt.date(it.second, today) } ?: "not synced yet", ckBpm(rest?.first)),
            ))
        },
        live = { run ->
            val x = run as? MorningRun ?: MorningRun()
            ValueUnit(TrackMath.clock((x.total - x.secs).toLong()), "sitting still", AirType.numL)
            CkGap()
            ProgressBar(x.secs / x.total.toFloat())
            CkGap()
            ValueRows(listOf(
                Triple("Heart now", null, ckBpm(x.bpm)),
                Triple("Lowest minute so far", if (x.low == null) "from the first full minute" else null, x.low?.let { Fmt.bpm(it) } ?: "–"),
            ))
            CkGap(12)
            CkTrace(x.trace, "Your heart rate while you sit.", shade = listOfNotNull(x.lowAt?.let { it until it + Checks.WIN_S }))
        },
        result = { run -> MorningResult(run as? MorningRun ?: MorningRun(), s, info, today) },
        below = { MorningTrend(s, zone) },
    )
}

@Composable
private fun ColumnScope.MorningResult(r: MorningRun, s: UiState, info: InfoText, today: LocalDate) {
    val low = r.low
    if (r.problem != null || low == null) {
        ToneLine(r.problem ?: "Nothing kept.", Tone.WATCH)
        if (r.trace.isNotEmpty()) { CkGap(12); CkTrace(r.trace, "Your heart rate while you sat.") }
        return
    }
    ValueUnit(Fmt.num(low, 0), "bpm, your lowest minute", AirType.numL)
    CkUsual(low, usualOf(s, Checks.KEY_MORNING), "bpm", 2.0)
    CkGap(12)
    ValueRows(listOfNotNull(
        Triple("The band's resting figure", r.restDate?.let { Fmt.date(it, today) } ?: "not synced yet", ckBpm(r.rest)),
        r.gap?.let { Triple("Against the band's resting", "your sit minus the night's figure", ckSigned(it, "bpm")) },
        Triple("Started at", r.usualMin?.let { "your usual time ${Fmt.clock(it)}" }, Fmt.clock(r.startMin)),
    ))
    r.offBy?.let { d -> CkGap(); ToneLine("${Fmt.dur(abs(d))} ${if (d > 0) "later" else "earlier"} than your usual time: compare with care.", Tone.WATCH) }
    if (r.notMorning) { CkGap(); ToneLine("Started after 11:00: kept and marked not morning.", Tone.WATCH) }
    CkGap(12)
    CkTrace(r.trace, "Your heart rate while you sat; the shaded minute is the lowest.", shade = listOfNotNull(r.lowAt?.let { it until it + Checks.WIN_S }))
    WorkedOut(info)
}

@Composable
private fun MorningTrend(s: UiState, zone: ZoneId) {
    val all = s.lab.of(Checks.KEY_MORNING)
    if (all.isEmpty()) return
    Section("Trend") {
        val pts = all.map { dayOf(it.t, zone) to it.value }
        CkTrend(pts, "bpm", { Fmt.bpm(it) }, "Your morning checks: the lowest minute each time.", "Your trend shows from your second morning check.")
        val gaps = all.mapNotNull { r -> Checks.restOf(r.extra)?.let { dayOf(r.t, zone) to r.value - it } }
        if (gaps.size >= 2) {
            CkGap(12)
            T("Against the band's resting figure", AirType.titleS)
            CkGap()
            CkTrend(gaps, "bpm", { ckSigned(it, "bpm") }, "Your morning check minus the band's resting figure of that night.", "")
        }
    }
}

// ---------------------------------------------------------------- O6 one-minute downshift

private fun downInfo(r: DownRun?) = InfoText(
    what = "The beats your heart rate dropped in one minute of slow breaths out.",
    how = "The start is the average of your band's readings in the first 5 seconds; then each 5-second stretch is averaged and the lowest is kept. Beats dropped = the start minus that lowest stretch. " +
        "The day's value in the history is the day's best try." + (r?.drop?.let { " This one: from ${Fmt.num(r.start!!, 0)} to ${Fmt.num(r.low!!, 0)} bpm." } ?: ""),
    from = "Heart rate: your band, live. Worked out on this phone.",
    good = "A skill: long, slow breaths out bring the heart rate down, and the drop grows with practice.",
)

@Composable
private fun DownScreen(s: UiState) {
    val clock = LocalClock.current
    val zone = clock.zone
    val today = LocalDate.now(clock)
    val r = s.lab.run as? DownRun
    val info = downInfo(r?.takeIf { it.done })
    val bests = Checks.dailyBests(s.lab.results, zone)
    val todayBest = bests.lastOrNull { it.first == today }
    val pb = s.lab.of(Checks.KEY_DOWN).maxByOrNull { it.value }
    LabFrame(
        "downshift", s, info,
        intro = {
            CkGap()
            Note("Sit, tap Start and follow the guide: in for 4 seconds, out slowly for 6. The minute counts the beats your heart rate drops.")
            if (todayBest != null || pb != null) {
                CkGap()
                ValueRows(listOfNotNull(
                    todayBest?.let { Triple("Today's best", null, ckDrop(it.second)) },
                    pb?.let { Triple("Personal best", labWhen(it.t), ckDrop(it.value)) },
                ))
            }
        },
        live = { run ->
            val x = run as? DownRun ?: DownRun()
            T(if (x.breathingIn) "Breathe in" else "Breathe out slowly", AirType.titleL)
            Note("${x.partLeft} s more · ${x.total - x.secs} s of the minute left")
            CkGap()
            val part = if (x.breathingIn) Checks.GUIDE_IN else Checks.GUIDE_OUT
            ProgressBar(if (x.breathingIn) 1f - x.partLeft / part.toFloat() else x.partLeft / part.toFloat())
            CkGap(12)
            ValueRows(listOf(
                Triple("Heart now", null, ckBpm(x.bpm)),
                Triple("At the start", "the first 5 seconds", x.start?.let { Fmt.bpm(it) } ?: "–"),
                Triple("Dropped so far", null, x.drop?.let { ckDrop(it) } ?: "–"),
            ))
            CkGap(12)
            CkTrace(x.trace, "Your heart rate during the minute.")
        },
        result = { run -> DownResult(run as? DownRun ?: DownRun(), info, todayBest?.second, pb) },
        below = { DownTrend(bests) },
    )
}

private fun ckDrop(v: Double): String = "${Fmt.num(v, 0)} bpm"

@Composable
private fun ColumnScope.DownResult(r: DownRun, info: InfoText, todayBest: Double?, pb: LabResult?) {
    val drop = r.drop
    if (r.problem != null || drop == null) {
        ToneLine(r.problem ?: "Nothing kept.", Tone.WATCH)
        return
    }
    ValueUnit(Fmt.num(drop, 0), "beats dropped", AirType.numL)
    CkGap(12)
    ValueRows(listOfNotNull(
        Triple("At the start", "the first 5 seconds", Fmt.bpm(r.start!!)),
        Triple("Lowest 5 seconds", "from ${r.lowAt} s", Fmt.bpm(r.low!!)),
        todayBest?.let { Triple("Today's best", null, ckDrop(maxOf(it, drop))) },
        pb?.let { Triple("Personal best", labWhen(it.t), ckDrop(it.value)) },
    ))
    CkGap(12)
    CkTrace(r.trace, "Your heart rate during the minute: it fell ${Fmt.num(drop, 0)} bpm.", marks = listOfNotNull(r.lowAt?.let { (it + 2).coerceAtMost(r.trace.size - 1) to "Lowest" }))
    WorkedOut(info)
}

@Composable
private fun DownTrend(bests: List<Pair<LocalDate, Double>>) {
    if (bests.isEmpty()) return
    Section("Daily bests") {
        CkTrend(bests, "bpm", { ckDrop(it) }, "Your best downshift each day you tried.", "Your trend shows from your second day.")
    }
}

// ---------------------------------------------------------------- O8 slow breath out

private fun outInfo(r: OutRun?) = InfoText(
    what = "The seconds of one breath out as slow as you can, with your heart rate during it.",
    how = "Three normal breaths first (a tap at the end of each breath out), then you breathe in fully, tap, and breathe out as slowly as you can; the second tap ends it. " +
        "The seconds between the two taps are kept, up to 2 minutes, with your band's heart rate at the start, its lowest and at the end." +
        (r?.takeIf { it.problem == null && it.phase == OutPhase.DONE }?.let { " This one: ${Fmt.num(it.seconds, 1)} s." } ?: ""),
    from = "Timer: this phone, from your taps. Heart rate: your band, live.",
    good = "A trend of your breathing control: compare it with your own earlier tries.",
)

@Composable
private fun BreathOutScreen(s: UiState) {
    val a = LocalActs.current
    val zone = LocalClock.current.zone
    val r = s.lab.run as? OutRun
    val info = outInfo(r?.takeIf { it.done })
    LabFrame(
        "breathout", s, info,
        intro = {
            CkGap()
            Note("Sit comfortably. Breathe normally and tap at the end of each of three breaths out. Then breathe in fully, tap, and let the breath out as slowly as you can; tap again when it ends.")
        },
        live = { run ->
            val x = run as? OutRun ?: OutRun()
            when (x.phase) {
                OutPhase.NORMAL -> {
                    T("Breathe normally", AirType.titleL)
                    Note("Tap at the end of each breath out: ${x.taps} of 3.")
                    CkGap(12)
                    FilledButton("End of a breath out", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("tap")) }
                }
                OutPhase.READY -> {
                    T("Breathe in fully", AirType.titleL)
                    Note("Then tap and breathe out as slowly as you can.")
                    CkGap(12)
                    FilledButton("Start the slow breath out", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("tap")) }
                }
                else -> {
                    ValueUnit(Fmt.num(x.seconds, 1), "s, breathing out", AirType.numL)
                    Note("Tap when the breath out ends (it stops by itself at 2 minutes).")
                    CkGap(12)
                    FilledButton("The breath out ended", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("tap")) }
                    CkGap(12)
                    ValueRows(listOf(Triple("Heart now", null, ckBpm(x.bpm))))
                }
            }
        },
        result = { run -> OutResult(run as? OutRun ?: OutRun(), s, info) },
        below = {
            val all = s.lab.of(Checks.KEY_OUT)
            if (all.isNotEmpty()) Section("Trend") {
                CkTrend(all.map { dayOf(it.t, zone) to it.value }, "s", { "${Fmt.num(it, 1)} s" }, "Your slow breaths out, in seconds.", "Your trend shows from your second try.")
            }
        },
    )
}

@Composable
private fun ColumnScope.OutResult(r: OutRun, s: UiState, info: InfoText) {
    if (r.problem != null || r.phase != OutPhase.DONE) {
        ToneLine(r.problem ?: "Nothing kept.", Tone.WATCH)
        return
    }
    ValueUnit(Fmt.num(r.seconds, 1), "s, one breath out", AirType.numL)
    CkUsual(r.seconds, usualOf(s, Checks.KEY_OUT), "s", 1.0, lower = "shorter than", higher = "longer than")
    if (r.capped) { CkGap(); ToneLine("Reached the 2-minute cap.", Tone.NEUTRAL) }
    CkGap(12)
    ValueRows(listOf(
        Triple("Heart at the start", null, ckBpm(r.hrStart)),
        Triple("Lowest during it", null, ckBpm(r.hrLow)),
        Triple("Heart at the end", null, ckBpm(r.hrEnd)),
    ))
    CkGap(12)
    CkTrace(r.trace, "Your heart rate during the slow breath out.")
    WorkedOut(info)
}

// ---------------------------------------------------------------- O9 breaths a minute, phone on your chest

private fun chestInfo(r: ChestRun?) = InfoText(
    what = "Your breaths a minute counted by the phone's motion sensor on your chest, beside the band's breathing rate while you sleep.",
    how = "For a minute the motion sensor is read about 25 times a second. The slow drift is taken out, the motion along the direction the phone moves most is smoothed, and each breath is a peak that stands out by at least half the line's middle range, 1.5 s or more from the next. " +
        "Nothing is shown unless the trace is clean: 4 breaths or more, gaps that vary by 35 % or less, a breath at least 3 times the jitter, and no move. Breaths a minute = (breaths − 1) × 60 ÷ the seconds from the first to the last." +
        (r?.res?.takeIf { it.clean }?.let { " This one: ${it.peaks.size} breaths, ${Fmt.num(it.rate!!, 1)} a minute." } ?: ""),
    from = "Breaths: this phone's motion sensor. Heart rate: your band, live, if linked. The band's breathing rate: Health Connect, from the night.",
    good = "Counted by the phone while you lie awake; the band's rate is worked out while you sleep, so they need not match.",
)

/** The band's newest breathing rate (from its nights) and its date. */
private fun bandBreath(s: UiState): Pair<Double, LocalDate?>? {
    val t = s.day?.trends?.get(Kind.BREATHING)?.lastOrNull()
    if (t != null) return t.value to t.date
    return s.day?.breathing?.let { it to null }
}

@Composable
private fun ChestScreen(s: UiState) {
    val today = LocalDate.now(LocalClock.current)
    val zone = LocalClock.current.zone
    val r = s.lab.run as? ChestRun
    val info = chestInfo(r?.takeIf { it.done })
    val band = bandBreath(s)
    LabFrame(
        "chestbreath", s, info,
        blocked = if (!LabSensors.has(s, Sensor.TYPE_ACCELEROMETER)) "This phone has no motion sensor, so it cannot count breaths." else null,
        intro = {
            CkGap()
            Note("Lie on your back, lay the phone flat on your chest, screen up, and breathe normally for a minute. Keep still and quiet: the count is worked out when the minute ends.")
            CkGap()
            ValueRows(listOf(Triple("The band's breathing rate while asleep", band?.second?.let { Fmt.date(it, today) } ?: if (band == null) "not synced yet" else null, band?.let { "${Fmt.num(it.first, 1)} a minute" } ?: "–")))
            if (!(s.connected && s.bpm != null)) { CkGap(); Note("Connect your band to see your heart rate rise and fall with each breath.") }
        },
        live = { run ->
            val x = run as? ChestRun ?: ChestRun()
            ValueUnit(TrackMath.clock((x.total - x.secs).toLong()), "lying still", AirType.numL)
            CkGap()
            ProgressBar(x.secs / x.total.toFloat())
            CkGap()
            Note("Breathe normally and keep still.")
            if (x.heart.isNotEmpty()) { CkGap(12); ValueRows(listOf(Triple("Heart now", null, ckBpm(x.bpm)))) }
        },
        result = { run -> ChestResult(run as? ChestRun ?: ChestRun(), band, today, info) },
        below = {
            val all = s.lab.of(Checks.KEY_CHEST)
            if (all.isNotEmpty()) Section("Trend") {
                CkTrend(all.map { dayOf(it.t, zone) to it.value }, "/min", { "${Fmt.num(it, 1)} a minute" }, "Your breaths a minute, counted by the phone.", "Your trend shows from your second count.")
            }
        },
    )
}

@Composable
private fun ColumnScope.ChestResult(r: ChestRun, band: Pair<Double, LocalDate?>?, today: LocalDate, info: InfoText) {
    val c = r.res
    if (r.problem != null || c == null || !c.clean) {
        ToneLine(r.problem ?: "Nothing counted.", Tone.WATCH)
        Note("Nothing is kept from a trace that is not clean.")
        return
    }
    ValueUnit(Fmt.num(c.rate!!, 1), "breaths a minute, counted by the phone", AirType.numL)
    CkGap(12)
    ValueRows(listOf(
        Triple("Breaths counted", "in ${Fmt.num(c.peaks.last() - c.peaks.first(), 1)} s from the first to the last", "${c.peaks.size}"),
        Triple("The band's rate while asleep", band?.second?.let { Fmt.date(it, today) } ?: "not synced yet", band?.let { "${Fmt.num(it.first, 1)} a minute" } ?: "–"),
    ))
    CkGap(12)
    T("Your breathing", AirType.titleS)
    CkGap()
    Panel {
        AirChart(
            ChartData(
                ChartKind.LINE, c.trace, c.trace.indices.map { TrackMath.clock((it / 2).toLong()) }, ckTicks(c.trace.size).map { (i, _) -> i to TrackMath.clock((i / 2).toLong()) },
                "", { "" }, "The phone's movement with each breath; each ring is a counted breath.",
                marks = c.peaks.map { ((it * 2).roundToInt().coerceIn(0, c.trace.size - 1)) to "" },
            ),
            null, null, plot = 120.dp,
        )
    }
    if (r.heart.count { it != null } >= 2) {
        CkGap(12)
        T("Your heart with each breath", AirType.titleS)
        CkGap()
        val shade = c.peaks.zipWithNext().filterIndexed { i, _ -> i % 2 == 0 }.map { (a, b) -> a.roundToInt() until b.roundToInt() }
        CkTrace(r.heart, "Your heart rate during the minute; every other breath is shaded.", shade = shade)
    }
    WorkedOut(info)
}

// ---------------------------------------------------------------- U8 check-up day

private class CkPlan(val today: LocalDate, val isDay: Boolean, val next: LocalDate, val done: Set<String>, val minute: Int)

@Composable
private fun ckPlan(s: UiState): CkPlan {
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val rule = s.lab.prefs[Checks.U8_DAY]
    val mv = s.lab.prefs[Checks.U8_MOVED]
    val done = Checks.done(today, clock.zone, s.lab.results, s.out.scale.waists, s.out.scale.weighIns)
    val t = LocalTime.now(clock)
    return CkPlan(today, Checks.isDay(today, rule, mv), Checks.next(today, rule, mv), done, t.hour * 60 + t.minute)
}

private fun stepText(step: CheckupStep, v: Double): String = when (step.id) {
    "waist" -> "${Fmt.num(v, 1)} cm"
    "weight" -> Fmt.kg(v)
    else -> step.key?.let { labValue(LabResult(0L, it, v)) } ?: Fmt.num(v, 1)
}

/** Today, on the month's check-up day: the steps done and the minutes left. */
@Composable
fun CheckupTodayCard(s: UiState) {
    val nav = LocalNav.current
    val p = ckPlan(s)
    if (!Checks.cardShows(p.isDay, p.done.size, p.minute)) return
    val left = CheckupSteps.list.filter { it.id !in p.done }.sumOf { it.mins }
    SummaryCard(
        Icons.Rounded.EventAvailable, "Check-up day", "${p.done.size} of ${CheckupSteps.list.size}", "done",
        line = "about $left minutes left · then set against last month",
    ) { nav.open("test:checkup") }
}

private fun checkupInfo() = InfoText(
    what = "Once a month, the home checks in one routine, on the same kind of morning, so the numbers can be compared.",
    how = "The routine: ${CheckupSteps.list.joinToString(", ") { it.name.lowercase() }}, in that order, about ${CheckupSteps.minutes} minutes. A step is done when its result is kept that day. " +
        "The day is the first Saturday of the month or a day you pick; after a night 60 minutes or more under your usual it offers to move to tomorrow. Each check-up day is kept with the steps done.",
    from = "The tests' own results (band and phone), the waist and the weight you log. Worked out on this phone.",
    good = "Home checks, not medical ones: compare yourself with yourself.",
)

@Composable
private fun CheckupScreen(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val clock = LocalClock.current
    val p = ckPlan(s)
    val rule = s.lab.prefs[Checks.U8_DAY]
    val mv = s.lab.prefs[Checks.U8_MOVED]
    val kept = s.out.checks.checkups
    DetailScreen("Check-up day", checkupInfo()) {
        Section(if (p.isDay) "Today" else "Next check-up") {
            if (!p.isDay) {
                T(Fmt.date(p.next, p.today), AirType.titleM)
                Note("About ${CheckupSteps.minutes} minutes, on a rested morning. The steps show here; each opens its own check.")
                CkGap(12)
            } else {
                val short = if (p.done.isEmpty()) Checks.shortNight(s.insight?.year.orEmpty(), p.today) else null
                if (short != null) {
                    ToneLine("Last night was ${Fmt.dur(short)} under your usual. A rested morning gives numbers you can compare.", Tone.WATCH)
                    CkGap()
                    TonalButton("Move to tomorrow") { a.lab(LabCmd.Pref(Checks.U8_MOVED, Checks.moveToTomorrow(p.today, rule, mv))) }
                    CkGap(12)
                }
            }
            RowGroup {
                CheckupSteps.list.forEachIndexed { i, step ->
                    if (i > 0) Divider()
                    val v = if (p.isDay) Checks.stepValue(step, p.today, clock.zone, s.lab.results, s.out.scale.waists, s.out.scale.weighIns) else null
                    ListRow(
                        step.name,
                        if (v != null) "Done today" else "${step.what} · about ${step.mins} min",
                        if (v != null) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        value = v?.let { stepText(step, it) },
                        chevron = true,
                    ) { nav.open(step.route) }
                }
            }
            if (p.isDay) {
                val next = CheckupSteps.list.firstOrNull { it.id !in p.done }
                CkGap(12)
                if (next != null) FilledButton("Start next: ${next.name}", modifier = Modifier.fillMaxWidth()) { nav.open(next.route) }
                else ToneLine("Every step done today. See how it compares below.", Tone.NEUTRAL)
            }
        }
        Section("Then against now") {
            val past = kept.filter { it.date != p.today || p.isDay }
            if (past.size >= 2 || (past.size == 1 && past.first().date != p.today)) {
                RowGroup {
                    ListRow(
                        "Compare check-up days", "${past.size} kept · the last on ${Fmt.date(past.last().date, p.today)}", Icons.Rounded.EventAvailable, chevron = true,
                    ) { nav.open(X411.ROUTE + R_COMPARE) }
                }
            } else EmptyBlock("Your first check-up day is the starting line: the comparison shows from the second one.")
        }
        Section("When") {
            val dom = rule?.toIntOrNull()
            ChoiceChips(listOf("First Saturday", "A day of the month"), if (dom == null) 0 else 1) { i ->
                a.lab(LabCmd.Pref(Checks.U8_DAY, if (i == 0) null else "${p.today.dayOfMonth.coerceAtMost(28)}"))
            }
            if (dom != null) {
                CkGap()
                RowGroup {
                    ListRow("Day of the month", "1 to 28, so every month has it", trailing = {
                        IconTarget(Icons.Rounded.Remove, "Earlier day", air.accent) { a.lab(LabCmd.Pref(Checks.U8_DAY, "${(dom - 1).coerceAtLeast(1)}")) }
                        T("$dom", AirType.bodyStrong)
                        IconTarget(Icons.Rounded.Add, "Later day", air.accent) { a.lab(LabCmd.Pref(Checks.U8_DAY, "${(dom + 1).coerceAtMost(28)}")) }
                    })
                }
            }
            CkGap()
            Note("Pick a morning you can keep each month: rested, before coffee and breakfast, the steps in the same order.")
        }
    }
}

@Composable
private fun CheckupCompareScreen(s: UiState) {
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val days = s.out.checks.checkups.sortedBy { it.date }
    val info = InfoText(
        what = "Each check-up's numbers set against your last check-up day and your first one, in words.",
        how = "For each step, the value kept on each check-up day: the test's result that day, the waist typed that day, the day's last weigh-in. Lower, higher or about the same uses a small fixed band per number (2 bpm for the morning check, 3 bpm for the stand-up and step tests, 0.5 cm, 0.3 kg).",
        from = "The tests' own results, the waist and the weight you log, kept on this phone.",
        good = "Lower or higher is not better or worse by itself.",
    )
    DetailScreen("Then against now", info) {
        if (days.isEmpty()) { EmptyBlock("No check-up day kept yet."); return@DetailScreen }
        val now = days.last()
        val prev = days.dropLast(1).lastOrNull()
        val first = days.first().takeIf { it.date != now.date && it.date != prev?.date }
        fun v(step: CheckupStep, d: LocalDate) = Checks.stepValue(step, d, clock.zone, s.lab.results, s.out.scale.waists, s.out.scale.weighIns)
        Section(Fmt.date(now.date, today) + (prev?.let { " against " + Fmt.date(it.date, today) } ?: "")) {
            RowGroup {
                CheckupSteps.list.forEachIndexed { i, step ->
                    if (i > 0) Divider()
                    val nv = v(step, now.date)
                    val parts = listOfNotNull(
                        prev?.let { c -> v(step, c.date)?.let { pv -> "last time ${stepText(step, pv)}" + (nv?.let { ", now ${Checks.direction(it, pv, step.near)}" } ?: "") } },
                        first?.let { c -> v(step, c.date)?.let { fv -> "first (${Fmt.dayMonth(c.date)}) ${stepText(step, fv)}" + (nv?.let { ", now ${Checks.direction(it, fv, step.near)}" } ?: "") } },
                    )
                    ListRow(step.name, parts.joinToString(" · ").ifEmpty { if (prev == null) "your starting line" else "not done then" }, value = nv?.let { stepText(step, it) } ?: "not done")
                }
            }
            CkGap()
            Note("Same morning, same order, same hour make them comparable. Lower or higher is not better or worse by itself.")
        }
        if (days.size > 1) Section("Every check-up day") {
            RowGroup {
                days.reversed().forEachIndexed { i, c ->
                    if (i > 0) Divider()
                    ListRow(Fmt.date(c.date, today), "${c.done.size} of ${CheckupSteps.list.size} steps done")
                }
            }
        }
    }
}
