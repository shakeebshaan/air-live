package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.1, the heart tests' screens: A3 breathing coach, A4 stand-up test, A5 time to calm, A9 interval trainer,
 * A13 heart pattern, A18 warm-up and cool-down, A21 your real maximum, and A7 calories live (Heart now > Later rows).
 */

// ---------------------------------------------------------------- shared pieces

/** "0:00", "1:00", "2:00" under a one-value-a-second chart. */
private fun secTicks(n: Int): List<Pair<Int, String>> {
    if (n <= 1) return listOf(0 to "0:00")
    val step = when { n <= 90 -> 30; n <= 240 -> 60; n <= 900 -> 300; else -> 600 }
    return (0 until n step step).map { it to TrackMath.clock(it.toLong()) }
}

/** A test's heart rate, one value a second (gaps stay gaps), optionally with shaded slots and a named mark. */
@Composable
private fun TraceChart(trace: List<Int?>, summary: String, shade: List<IntRange> = emptyList(), marks: List<Pair<Int, String>> = emptyList()) {
    if (trace.count { it != null } < 2) {
        Note("The line draws as the band's readings come in.")
        return
    }
    Panel {
        AirChart(
            ChartData(
                ChartKind.LINE, trace.map { it?.toDouble() }, trace.indices.map { TrackMath.clock(it.toLong()) }, secTicks(trace.size),
                "bpm", { Fmt.bpm(it) }, summary, shade = shade, marks = marks,
            ),
            null, null, plot = 140.dp,
        )
    }
}

/** A number against your usual (the median of 3 or more earlier results); [lowerBetter] decides the tone. */
@Composable
private fun AgainstUsual(value: Double, usual: Double?, unit: String, lowerBetter: Boolean, near: Double, words: (Boolean) -> String = { if (it) "better" else "worse" }) {
    if (usual == null) { Note("Your usual shows after 3 tries."); return }
    val d = value - usual
    val u = if (unit.isEmpty()) Fmt.num(usual) else "${Fmt.num(usual)} $unit"
    when {
        abs(d) < near -> ToneLine("About your usual ($u)", Tone.NEUTRAL)
        (d < 0) == lowerBetter -> ToneLine("${Fmt.num(abs(d))}${if (unit.isEmpty()) "" else " $unit"} ${if (d < 0) "below" else "above"} your usual ($u): ${words(true)}", Tone.GOOD)
        else -> ToneLine("${Fmt.num(abs(d))}${if (unit.isEmpty()) "" else " $unit"} ${if (d < 0) "below" else "above"} your usual ($u): ${words(false)}", Tone.WATCH)
    }
}

/** A value between − and +; at a large font scale the stepper sits under the words. */
@Composable
private fun LabStep(title: String, sub: String?, value: String, minus: () -> Unit, plus: () -> Unit) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    val stepper: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "Less: $title", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.widthIn(min = 72.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "More: $title", air.accent, plus)
        }
    }
    if (!stacked) ListRow(title, sub, trailing = { stepper() })
    else Column(Modifier.fillMaxWidth()) {
        ListRow(title, sub)
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) { stepper() }
    }
}

/** A ring that fills as the heart nears its number, with words in the middle. */
@Composable
private fun Ring(progress: Float, color: Color, talk: String, content: @Composable ColumnScope.() -> Unit) {
    val c = air
    Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(220.dp).clearAndSetSemantics { contentDescription = talk }) {
            val sw = 14.dp.toPx()
            val inset = sw / 2
            val box = Size(size.width - sw, size.height - sw)
            drawArc(c.grid, 0f, 360f, false, Offset(inset, inset), box, style = Stroke(sw))
            if (progress > 0f) drawArc(color, -90f, 360f * progress.coerceIn(0f, 1f), false, Offset(inset, inset), box, style = Stroke(sw, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, content = content)
    }
}

private fun usualOf(s: UiState, key: String): Double? = HeartMath.usual(s.lab.results, key, s.lab.justKept.firstOrNull { it.key == key }?.t)

private fun bpmOrDash(v: Number?): String = v?.let { Fmt.bpm(it) } ?: "–"

// ---------------------------------------------------------------- A3 breathing coach

/** "10", "10.9": seconds for a line. */
private fun secWord(v: Double): String = if (abs(v - v.roundToInt()) < 0.05) "${v.roundToInt()}" else Fmt.num(v, 1)

private fun breathInfo(r: BreathRun?, pace: Double) = InfoText(
    what = "Breathe with the circle, ${Pace.word(pace)} breaths a minute for 2 minutes. Your heart speeds up a little as you breathe in and slows as you breathe out; the score is how closely it follows your breath.",
    how = "The slow drift of your heart rate over the 2 minutes is taken out, then a wave at the breathing pace (one every ${secWord(BreathTest.cycleOf(pace))} seconds) is fitted to what is left. " +
        "Score = the share of the rise and fall the wave explains (0 to 100); swing = the wave's height from low to high." +
        (r?.score?.let { " This try: score $it, swing ${Fmt.num(r.swing ?: 0.0, 1)} bpm, from ${r.used} seconds with a reading." } ?: ""),
    from = "Heart rate: your band, live. The score: worked out on this phone.",
    good = "A band that smooths its number shows a smaller swing: check it under Settings > Band and data > Is the band smoothing?",
)

@Composable
fun BreathScreen(s: UiState) {
    val a = LocalActs.current
    val r = s.lab.run as? BreathRun
    // 4.11 O7: the pace kept from Your best breathing pace (6 a minute until one is kept)
    val pace = r?.pace ?: BreathTest.paceOf(s.lab.prefs[BreathTest.PACE_PREF])
    val info = breathInfo(r?.takeIf { it.done }, pace)
    LabFrame(
        "breathe", s, info,
        intro = {
            Spacer(Modifier.height(8.dp))
            Note("Sit comfortably. Breathe in as the circle grows and out as it shrinks: ${secWord(BreathTest.cycleOf(pace) / 2)} seconds each.")
            if (pace != BreathTest.PACE) {
                Spacer(Modifier.height(8.dp))
                Note("Your pace: ${Pace.word(pace)} breaths a minute, from Your best breathing pace.")
                TextButton("Breathe at 6 a minute again") { a.lab(LabCmd.Pref(BreathTest.PACE_PREF, null)) }
            }
        },
        live = { run -> BreathLive(run as? BreathRun ?: BreathRun()) },
        result = { run -> BreathResult(run as? BreathRun ?: BreathRun(), s, info) },
    )
}

@Composable
private fun BreathLive(r: BreathRun) {
    BreathOrb(r)
    Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        ValueUnit(r.bpm?.let { "$it" } ?: "–", "bpm now", AirType.numL, Modifier.weight(1f))
        T(TrackMath.clock((r.total - r.secs).coerceAtLeast(0).toLong()) + " left", AirType.bodyStrong, color = air.text2)
    }
    Spacer(Modifier.height(8.dp))
    ProgressBar(r.secs / r.total.toFloat())
    Spacer(Modifier.height(16.dp))
    TraceChart(r.trace, "Your heart rate during the breathing, ${r.trace.count { it != null }} readings.", inhales(r.trace.size, r.cycleS))
    Note("Shaded: breathing in.")
}

/** The breathing-in seconds of each breath ([cycleS] seconds long: 10 at 6 a minute). */
private fun inhales(n: Int, cycleS: Double = BreathTest.CYCLE.toDouble()): List<IntRange> {
    val out = ArrayList<IntRange>()
    var k = 0
    while (k * cycleS < n) {
        val from = (k * cycleS).roundToInt()
        val to = minOf((k * cycleS + cycleS / 2).roundToInt() - 1, n - 1)
        if (to >= from) out += from..to
        k++
    }
    return out
}

/** The pacer: grows for 5 s (breathe in), shrinks for 5 s (breathe out). Still renders draw the second it is at. */
@Composable
private fun BreathOrb(r: BreathRun) {
    val still = LocalStill.current
    val clock = LocalClock.current
    val msS = remember(r.t0, still) { mutableLongStateOf(clock.millis()) }
    if (!still) LaunchedEffect(r.t0) { while (true) withFrameMillis { msS.longValue = clock.millis() } }
    val fixed = still || r.t0 == 0L
    val secs = r.secs
    val t0 = r.t0
    val cycMs = (r.cycleS * 1000).roundToInt().toLong().coerceAtLeast(1L)
    fun el(): Long = if (fixed) secs * 1000L else (msS.longValue - t0).coerceAtLeast(0)
    // C-23: the words and the seconds change about once a second (composition); the orb reads the clock in its draw only
    val inBreath by remember(fixed, secs, t0, cycMs) { androidx.compose.runtime.derivedStateOf { (el() % cycMs) / cycMs.toFloat() < 0.5f } }
    // whole seconds left in this half of the breath, from exact milliseconds (a Float slip turned 3 into 4)
    val left by remember(fixed, secs, t0, cycMs) { androidx.compose.runtime.derivedStateOf {
        val e = el()
        val ib = (e % cycMs) / cycMs.toFloat() < 0.5f
        kotlin.math.ceil(((if (ib) cycMs / 2.0 else cycMs.toDouble()) - e % cycMs) / 1000.0).toInt().coerceAtLeast(1)
    } }
    val col = air
    Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(240.dp).clearAndSetSemantics { contentDescription = if (inBreath) "Breathe in" else "Breathe out" }) {
            val c = (el() % cycMs) / cycMs.toFloat()
            val grow = (0.5f - 0.5f * cos(2 * PI * c).toFloat())
            val rMax = size.minDimension / 2
            val rr = rMax * (0.45f + 0.55f * grow)
            drawCircle(col.accentC, rMax, style = Stroke(2.dp.toPx()))
            drawCircle(col.accent.copy(alpha = 0.22f + 0.2f * grow), rr)
            drawCircle(col.accent, rr, style = Stroke(3.dp.toPx()))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            T(if (inBreath) "Breathe in" else "Breathe out", AirType.titleL)
            T("$left", AirType.numL, color = air.text2)
        }
    }
}

@Composable
private fun BreathResult(r: BreathRun, s: UiState, info: InfoText) {
    val score = r.score
    if (score == null) {
        ToneLine("Too few readings to score it (${r.used} seconds with a reading; 90 needed). Keep the band linked and try again.", Tone.WATCH)
        return
    }
    ValueUnit("$score", "of 100 in sync", AirType.numL)
    val usual = usualOf(s, "lab.breath")
    if (usual != null) AgainstUsual(score.toDouble(), usual, "", lowerBetter = false, near = 8.0, words = { if (it) "more in sync" else "less in sync" })
    else ToneLine(
        when {
            score >= 60 -> "Your heart followed your breath closely."
            score >= 30 -> "Your heart partly followed your breath."
            else -> "Little of your heart's rise and fall followed the breath."
        },
        if (score >= 30) Tone.GOOD else Tone.WATCH,
    )
    Spacer(Modifier.height(12.dp))
    ValueRows(listOf(
        Triple("Swing", "the breath-paced rise and fall", "${Fmt.num(r.swing ?: 0.0, 1)} bpm"),
        Triple("Heart highest", "seconds into each ${secWord(r.cycleS)}-second breath", "${Fmt.num(r.peakS ?: 0.0, 1)} s"),
        Triple("Seconds with a reading", null, "${r.used} of ${BreathTest.SECS}"),
    ))
    Spacer(Modifier.height(12.dp))
    TraceChart(r.trace, "Your heart rate during the 2 minutes of paced breathing. Score $score.", inhales(r.trace.size, r.cycleS))
    Note("Shaded: breathing in.")
    WorkedOut(info)
}

// ---------------------------------------------------------------- A4 stand-up test

private fun standInfo(r: StandRun?) = InfoText(
    what = "How far your heart jumps when you stand up after lying still for 2 minutes.",
    how = "Lying = the average of the band's readings in the last 60 seconds before Air Live says stand. Rise = the highest reading in the 30 seconds after you stand, minus that average. " +
        "The phone finds the stand from its turn (45° or more); you can tap I am standing instead." +
        (r?.rise?.let { " This try: ${r.peak} − ${Fmt.num(r.lying ?: 0.0)} = $it bpm." } ?: ""),
    from = "Heart rate: your band, live. The stand: this phone's motion sensor or your tap. The rise: worked out on this phone.",
    good = "Compare it with your own usual, at the same time of day. A bigger jump than usual can come with being tired or run down. This is not a medical test.",
)

@Composable
fun StandScreen(s: UiState) {
    val a = LocalActs.current
    val r = s.lab.run as? StandRun
    val info = standInfo(r?.takeIf { it.done })
    LabFrame(
        "standup", s, info,
        intro = {
            Spacer(Modifier.height(8.dp))
            Note("Lie on your back with the phone in a pocket or on your chest. After 2 minutes Air Live says stand up: stand and stay still for a minute. Keep still while lying: a big move starts the 2 minutes again.")
            Spacer(Modifier.height(8.dp)); Note("Turn the screen off: it goes on.") // round 7 C-161
        },
        live = { run ->
            val x = run as? StandRun ?: StandRun()
            when (x.phase) {
                StandPhase.LYING -> {
                    ValueUnit(TrackMath.clock(x.left.toLong()), "lying still", AirType.numL)
                    Spacer(Modifier.height(8.dp))
                    ProgressBar(1f - x.left / StandTest.LYING_S.toFloat())
                    Spacer(Modifier.height(8.dp))
                    T("Heart now ${bpmOrDash(x.bpm)}", AirType.body)
                    if (x.restarts > 0) ToneLine("You moved, so the lying time started again.", Tone.WATCH)
                }
                StandPhase.STAND -> {
                    T("Stand up now", AirType.titleL)
                    Spacer(Modifier.height(8.dp))
                    Note("Stand and keep still. The phone notices the stand; if not, tap below.")
                    Spacer(Modifier.height(12.dp))
                    FilledButton("I am standing", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("stand")) }
                }
                StandPhase.UP -> {
                    ValueUnit(x.bpm?.let { "$it" } ?: "–", "bpm now", AirType.numL)
                    Spacer(Modifier.height(8.dp))
                    ProgressBar(x.upSecs / StandTest.UP_S.toFloat())
                    Spacer(Modifier.height(8.dp))
                    ValueRows(listOf(
                        Triple("Lying", "last 60 s", bpmOrDash(x.lying?.roundToInt())),
                        Triple("Highest since standing", x.peakS?.let { "$it s after standing" }, bpmOrDash(x.peak)),
                    ))
                }
            }
            Spacer(Modifier.height(12.dp))
            TraceChart(x.trace, "Your heart rate while lying and standing.", marks = listOfNotNull(x.standAtS?.let { it to "Stood" }))
        },
        result = { run -> StandResult(run as? StandRun ?: StandRun(), s, info) },
    )
}

@Composable
private fun StandResult(r: StandRun, s: UiState, info: InfoText) {
    val rise = r.rise
    if (rise == null) {
        ToneLine(r.failed ?: "Nothing kept.", Tone.WATCH)
        return
    }
    ValueUnit(if (rise >= 0) "+$rise" else "−${-rise}", "bpm rise", AirType.numL)
    AgainstUsual(rise.toDouble(), usualOf(s, "lab.standup"), "bpm", lowerBetter = true, near = 5.0,
        words = { if (it) "a smaller jump than usual" else "a bigger jump than usual, which can come with being tired or run down" })
    Spacer(Modifier.height(12.dp))
    ValueRows(listOfNotNull(
        Triple("Lying", "average of the last 60 s", bpmOrDash(r.lying?.roundToInt())),
        Triple("Highest after standing", r.peakS?.let { "$it s after standing" }, bpmOrDash(r.peak)),
        r.after?.let { Triple("After 1 minute standing", null, Fmt.bpm(it)) },
        Triple("Stand found by", null, if (r.byPhone == true) "the phone" else "your tap"),
    ))
    Spacer(Modifier.height(12.dp))
    TraceChart(r.trace, "Your heart rate lying, then standing: it rose $rise bpm.", marks = listOfNotNull(r.standAtS?.let { it to "Stood" }))
    WorkedOut(info)
}

// ---------------------------------------------------------------- A5 time to calm

private fun calmInfo(today: List<LabResult>) = InfoText(
    what = "How long your heart takes to settle after a spike while you sit still. Air Live finds the spikes by itself whenever your band is linked.",
    how = "After 2 minutes still (no steps, no recording, the phone's activity says still), a spike is 5 seconds at 15 bpm or more over the middle value of the 2 minutes before. " +
        "Time to calm runs from the spike's peak until your heart stays within 5 bpm of that value for 10 seconds. A spike is dropped when you move, the band stops sending for 15 seconds or it takes over 10 minutes. " +
        "The day's number is the average of its spikes." +
        (if (today.isNotEmpty()) " Today: ${today.size} spike${if (today.size == 1) "" else "s"}, average ${Fmt.num(today.map { it.value }.average())} s." else ""),
    from = "Heart rate: your band, live. Still: this phone's step counter and activity. Worked out on this phone.",
    good = "Shorter means your heart settles faster. Coffee, stress, a warm room and little sleep make it longer.",
)

@Composable
fun CalmScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(clock)
    val todays = s.lab.of("lab.calm").filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == today }
    val info = calmInfo(todays)
    DetailScreen("Time to calm", info) {
        Section("How it works") {
            T(LabKinds.of("calm")?.what ?: "", AirType.body)
            Spacer(Modifier.height(12.dp))
            when {
                s.past -> Note("Spikes are found live, on today only.")
                heartLive(s) -> ToneLine("Listening: your band is linked. Sit as usual; nothing to start.", Tone.GOOD)
                else -> EmptyBlock("Connect your band: spikes are found only while it is linked to Air Live.", CardAction("Connect") { a.scan() })
            }
        }
        Section("Today", info) {
            if (todays.isEmpty()) { EmptyBlock("No spike while you sat still today yet."); return@Section }
            ValueUnit(Fmt.num(todays.map { it.value }.average()), "s on average", AirType.numL)
            AgainstUsual(todays.map { it.value }.average(), dayUsual(s, today, zone), "s", lowerBetter = true, near = 10.0,
                words = { if (it) "settling faster" else "settling slower" })
            Spacer(Modifier.height(12.dp))
            RowGroup {
                todays.reversed().take(8).forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    val t = Instant.ofEpochMilli(r.t).atZone(zone).toLocalTime()
                    ListRow(Fmt.clock(t), r.extra.replace(';', ','), value = "${Fmt.num(r.value)} s")
                }
            }
            Spacer(Modifier.height(4.dp))
            WorkedOut(info)
        }
        LabHistory("lab.calm", s, "Each spike")
    }
}

/** The usual day: the median of the day averages before today (3 days or more). */
private fun dayUsual(s: UiState, today: LocalDate, zone: ZoneId): Double? {
    val days = LabMetrics.byDay(s.lab.of("lab.calm"), zone).filterKeys { it < today }.values.mapNotNull { it["lab.calm"] }
    return days.takeIf { it.size >= 3 }?.let { HeartMath.median(it) }
}

// ---------------------------------------------------------------- A9 interval trainer

private fun intervalInfo(r: IntervalRun?) = InfoText(
    what = "Work until your heart reaches one number, rest until it falls to another. The rounds turn on your heart rate, not on a clock, with voice calls.",
    how = "A phase turns when 3 readings in a row reach its number. Recovery = the seconds from reaching the work number to reaching the rest number; " +
        "the kept number is the average of the rounds' recoveries." +
        (r?.takeIf { it.rests.isNotEmpty() }?.let { " This try: ${it.rests.joinToString(" + ") { s -> "$s" }} s over ${it.rests.size} rounds = ${Fmt.num(it.rests.average())} s." } ?: ""),
    from = "Heart rate: your band, live. Voice: this phone's text-to-speech. Worked out on this phone.",
    good = "A faster recovery at the same numbers usually means fitter. Pick numbers from your zones; stop if you feel unwell.",
)

@Composable
fun IntervalScreen(s: UiState) {
    val a = LocalActs.current
    val p = s.lab.prefs
    val z = s.zones
    val work = p["intervals.work"]?.toIntOrNull() ?: z?.bounds?.get(3)
    val rest = p["intervals.rest"]?.toIntOrNull() ?: z?.bounds?.get(1)
    val ok = work != null && rest != null && IntervalTest.parse("$work:$rest") != null
    val r = s.lab.run as? IntervalRun
    val info = intervalInfo(r?.takeIf { it.done })
    LabFrame(
        "intervals", s, info,
        blocked = when {
            work == null || rest == null -> "Set a work number and a rest number above."
            !ok -> "The work number must be at least 10 above the rest number."
            else -> null
        },
        startArg = { "$work:$rest" },
        intro = {
            Spacer(Modifier.height(12.dp))
            RowGroup {
                LabStep("Work until", if (p["intervals.work"] == null && work != null) "from your zones: zone 4" else null, work?.let { Fmt.bpm(it) } ?: "Not set",
                    { a.lab(LabCmd.Pref("intervals.work", ((work ?: 151) - 1).coerceIn(80, 220).toString())) },
                    { a.lab(LabCmd.Pref("intervals.work", ((work ?: 149) + 1).coerceIn(80, 220).toString())) })
                Divider()
                LabStep("Rest until", if (p["intervals.rest"] == null && rest != null) "from your zones: zone 2" else null, rest?.let { Fmt.bpm(it) } ?: "Not set",
                    { a.lab(LabCmd.Pref("intervals.rest", ((rest ?: 121) - 1).coerceIn(50, 200).toString())) },
                    { a.lab(LabCmd.Pref("intervals.rest", ((rest ?: 119) + 1).coerceIn(50, 200).toString())) })
            }
            Spacer(Modifier.height(8.dp))
            Note("The phone says each change out loud, so the screen can be off.")
        },
        live = { run -> IntervalLive(run as? IntervalRun ?: IntervalRun()) },
        result = { run -> IntervalResult(run as? IntervalRun ?: IntervalRun(), s, info) },
    )
}

@Composable
private fun IntervalLive(r: IntervalRun) {
    val work = r.phase == IntervalPhase.WORK
    val col = if (work) air.live else air.good
    val talk = "Round ${r.round}, ${if (work) "work" else "rest"} until ${r.target} bpm; now ${r.bpm ?: "no reading"}."
    Ring(r.progress, col, talk) {
        T(if (work) "Work" else "Rest", AirType.titleM, color = col)
        ValueUnit(r.bpm?.let { "$it" } ?: "–", "bpm", AirType.numXL)
        T("${if (work) "up" else "down"} to ${r.target}", AirType.body, color = air.text2)
    }
    if (r.noReadingS >= 10) ToneLine("No reading for ${r.noReadingS} s: the round waits for the band.", Tone.WATCH)
    ValueRows(listOf(
        Triple("Round", null, "${r.round}"),
        Triple(if (work) "Working for" else "Resting for", null, TrackMath.clock(r.phaseSecs.toLong())),
        Triple("Total", null, TrackMath.clock(r.secs.toLong())),
    ))
    if (r.rests.isNotEmpty()) {
        Spacer(Modifier.height(12.dp))
        T("Recoveries so far", AirType.titleS)
        Spacer(Modifier.height(4.dp))
        IntervalRounds(r)
    }
}

@Composable
private fun IntervalRounds(r: IntervalRun) {
    RowGroup {
        r.rests.forEachIndexed { i, rs ->
            if (i > 0) Divider()
            ListRow("Round ${i + 1}", r.works.getOrNull(i)?.let { "work ${TrackMath.clock(it.toLong())} to ${r.work} bpm" }, value = "$rs s to ${r.rest}")
        }
    }
}

@Composable
private fun IntervalResult(r: IntervalRun, s: UiState, info: InfoText) {
    if (r.rests.isEmpty()) {
        ToneLine(r.bad ?: "No round finished its rest, so nothing was kept.", Tone.WATCH)
        return
    }
    val avg = r.rests.average()
    ValueUnit(Fmt.num(avg), "s to recover, average", AirType.numL)
    AgainstUsual(avg, usualOf(s, "lab.intervals"), "s", lowerBetter = true, near = 5.0, words = { if (it) "a faster recovery" else "a slower recovery" })
    Spacer(Modifier.height(8.dp))
    Note("Work until ${r.work} bpm, rest until ${r.rest} bpm: ${r.rests.size} round${if (r.rests.size == 1) "" else "s"} in ${TrackMath.clock(r.secs.toLong())}.")
    Spacer(Modifier.height(12.dp))
    IntervalRounds(r)
    WorkedOut(info)
}

// ---------------------------------------------------------------- A13 heart pattern

private val patternInfo = InfoText(
    what = "Each second's heart rate against the next second's, as dots. Calm draws a tight knot on the line; effort or a change of pace draws a trail.",
    how = "A dot for every two seconds in a row that both have a reading: across = this second, up = the next. Dots on the diagonal line mean no change.",
    from = "Heart rate: your band, live, one reading a second. Drawn on this phone.",
    good = "Visual only: it is not HRV, because the band sends one heart rate a second, not the gaps between beats.",
)

@Composable
fun PatternScreen(s: UiState) {
    LabFrame(
        "pattern", s, patternInfo,
        intro = { Spacer(Modifier.height(8.dp)); Note("Sit still for a calm pattern, or start it during exercise. A minute or more; it stops by itself after 10 minutes.") },
        live = { run ->
            val r = run as? PatternRun ?: PatternRun()
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
                ValueUnit(r.bpm?.let { "$it" } ?: "–", "bpm now", AirType.numL, Modifier.weight(1f))
                T(TrackMath.clock(r.secs.toLong()), AirType.bodyStrong, color = air.text2)
            }
            if (r.secs < PatternTest.MIN_S) Note("Keep going: a minute or more draws a clear pattern.")
            Spacer(Modifier.height(12.dp))
            PatternPlot(r)
        },
        result = { run ->
            val r = run as? PatternRun ?: PatternRun()
            if (r.pairs.size < 10) { ToneLine("Too few readings to draw a pattern (${r.pairs.size} dots).", Tone.WATCH); return@LabFrame }
            PatternPlot(r)
            Spacer(Modifier.height(12.dp))
            ValueRows(listOf(
                Triple("Dots", null, "${r.pairs.size}"),
                Triple("Heart rate", "lowest to highest", "${Fmt.range(r.lo ?: 0, r.hi ?: 0)} bpm"),
                Triple("Time", null, TrackMath.clock(r.secs.toLong())),
            ))
            Note("Visual only: not HRV.")
            WorkedOut(patternInfo)
        },
    )
}

/** The dots: across = this second's bpm, up = the next second's, older dots fainter, the no-change line drawn. */
@Composable
private fun PatternPlot(r: PatternRun) {
    val c = air
    val tm = rememberTextMeasurer()
    val axis = AirType.secondary.copy(color = c.text2)
    val lo0 = (r.lo ?: 60).toDouble()
    val hi0 = (r.hi ?: 100).toDouble()
    val mid = (lo0 + hi0) / 2
    val half = max((hi0 - lo0) / 2 + 2, 10.0)
    val ticks = niceTicks(mid - half, mid + half, 5)
    val yLo = ticks.first()
    val yHi = ticks.last().let { if (it <= yLo) yLo + 1 else it }
    val talk = if (r.pairs.isEmpty()) "No dots yet." else
        "${r.pairs.size} dots from ${r.lo} to ${r.hi} bpm. " + if ((r.hi ?: 0) - (r.lo ?: 0) <= 6) "A tight knot: a steady heart rate." else "A spread trail: the heart rate changed."
    Panel {
        CappedScale(1.3f) {
            Column {
                T("bpm the next second", AirType.secondary, color = c.text2)
                Spacer(Modifier.height(4.dp))
                Canvas(Modifier.fillMaxWidth().aspectRatio(1f).clearAndSetSemantics { contentDescription = talk }) {
                    val labels = ticks.map { tm.measure(Fmt.num(it), axis) }
                    val left = labels.maxOf { it.size.width } + 8.dp.toPx()
                    val bottom = labels.first().size.height + 8.dp.toPx()
                    val w = size.width - left - 8.dp.toPx()
                    val h = size.height - bottom - 8.dp.toPx()
                    val side = minOf(w, h)
                    fun x(v: Double) = left + ((v - yLo) / (yHi - yLo)).toFloat() * side
                    fun y(v: Double) = 8.dp.toPx() + side - ((v - yLo) / (yHi - yLo)).toFloat() * side
                    ticks.forEachIndexed { i, t ->
                        drawLine(c.grid, Offset(left, y(t)), Offset(left + side, y(t)), 1.dp.toPx())
                        drawLine(c.grid, Offset(x(t), 8.dp.toPx()), Offset(x(t), 8.dp.toPx() + side), 1.dp.toPx())
                        val m = labels[i]
                        drawText(m, topLeft = Offset(left - m.size.width - 6.dp.toPx(), y(t) - m.size.height / 2f))
                        drawText(m, topLeft = Offset((x(t) - m.size.width / 2f).coerceIn(left, size.width - m.size.width), 8.dp.toPx() + side + 4.dp.toPx()))
                    }
                    drawLine(c.text2.copy(alpha = 0.5f), Offset(x(yLo), y(yLo)), Offset(x(yHi), y(yHi)), 1.5f.dp.toPx())
                    val n = r.pairs.size
                    r.pairs.forEachIndexed { i, (a, b) ->
                        val alpha = 0.18f + 0.82f * ((i + 1f) / n)
                        drawCircle(c.live.copy(alpha = alpha), 3.5f.dp.toPx(), Offset(x(a.toDouble()), y(b.toDouble())))
                    }
                }
                T("bpm this second", AirType.secondary, Modifier.fillMaxWidth(), c.text2, align = TextAlign.End)
            }
        }
    }
}

// ---------------------------------------------------------------- A18 warm-up and cool-down

private fun warmInfo(r: WarmRun?, z: Zones?) = InfoText(
    what = "Tells you when your heart has reached working level after you start, and when it is back near resting after you stop.",
    how = "Working level = the start of the zone you pick (" + (z?.let { "zone 2 ${it.bounds[1]} bpm, zone 3 ${it.bounds[2]} bpm" } ?: "needs your zones") + "). " +
        "Warm = every reading at or above it for 15 seconds; the time counts from Start to the first of those readings. " +
        "Cool-down done = every reading at or below resting + 10 (" + (z?.let { "${it.rest} + 10 = ${it.rest + 10} bpm" } ?: "needs your resting heart rate") + ") for 10 seconds, counted from Start cool-down." +
        (r?.warmS?.let { " This try: warm after ${TrackMath.clock(it.toLong())}" + (r.cooledS?.let { c -> ", cooled down in ${TrackMath.clock(c.toLong())}." } ?: ".") } ?: ""),
    from = "Heart rate: your band, live. Zones: your age and resting heart rate. Worked out on this phone.",
    good = "A longer warm-up than usual at the same effort, or a slower cool-down, can mean you are tired.",
)

@Composable
fun WarmScreen(s: UiState) {
    val a = LocalActs.current
    val z = s.zones
    val zn = s.lab.prefs["warmup.zone"]?.toIntOrNull()?.takeIf { it in 2..3 } ?: 2
    val r = s.lab.run as? WarmRun
    val info = warmInfo(r?.takeIf { it.done }, z)
    LabFrame(
        "warmup", s, info,
        blocked = if (z == null) "Needs your age and a resting heart rate for the working level (Settings > Your body and goals)." else null,
        startArg = { "$zn" },
        intro = {
            Spacer(Modifier.height(12.dp))
            T("Working level", AirType.titleS)
            Spacer(Modifier.height(8.dp))
            Segmented(listOf("Zone 2", "Zone 3"), zn - 2) { a.lab(LabCmd.Pref("warmup.zone", "${it + 2}")) }
            z?.let {
                Spacer(Modifier.height(8.dp))
                Note("Warm at ${it.bounds[zn - 1]} bpm; cool-down done at ${it.rest + WarmTest.COOL_PLUS} bpm (resting + 10).")
            }
        },
        live = { run -> WarmLive(run as? WarmRun ?: WarmRun()) },
        result = { run -> WarmResult(run as? WarmRun ?: WarmRun(), s, info) },
        below = { LabHistory("lab.cooldown", s, "Your cool-downs") },
    )
}

@Composable
private fun WarmLive(r: WarmRun) {
    val a = LocalActs.current
    when (r.phase) {
        WarmPhase.WARMING -> {
            ValueUnit(TrackMath.clock(r.secs.toLong()), "warming up", AirType.numL)
            Spacer(Modifier.height(8.dp))
            T("Heart now ${bpmOrDash(r.bpm)} · working level ${r.level} bpm", AirType.body)
            Spacer(Modifier.height(8.dp))
            ProgressBar(((r.bpm ?: 0).toFloat() / r.level.coerceAtLeast(1)).coerceIn(0f, 1f))
        }
        WarmPhase.WORKING -> {
            ToneLine("Warm after ${TrackMath.clock((r.warmS ?: 0).toLong())}", Tone.GOOD, AirType.titleM)
            Spacer(Modifier.height(8.dp))
            ValueUnit(r.bpm?.let { "$it" } ?: "–", "bpm now", AirType.numL)
            Note("Working for ${TrackMath.clock(r.workS.toLong())}.")
            Spacer(Modifier.height(12.dp))
            FilledButton("Start cool-down", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("cool")) }
        }
        WarmPhase.COOLING -> {
            val toGo = ((r.bpm ?: r.coolTo) - r.coolTo).coerceAtLeast(0)
            Ring(r.coolProgress, air.good, "Cooling down: ${r.bpm ?: "no reading"} bpm, $toGo to go to ${r.coolTo}.") {
                T("Cool-down", AirType.titleM, color = air.good)
                ValueUnit("$toGo", "bpm to go", AirType.numXL)
                T("down to ${r.coolTo}", AirType.body, color = air.text2)
            }
            ValueRows(listOf(
                Triple("Heart now", null, bpmOrDash(r.bpm)),
                Triple("Cooling for", null, TrackMath.clock(r.coolS.toLong())),
                Triple("Warm after", null, r.warmS?.let { TrackMath.clock(it.toLong()) } ?: "not reached"),
            ))
        }
    }
}

@Composable
private fun WarmResult(r: WarmRun, s: UiState, info: InfoText) {
    val w = r.warmS
    if (w == null) {
        ToneLine(r.bad ?: "Working level not reached, so nothing was kept.", Tone.WATCH)
        return
    }
    ValueUnit(TrackMath.clock(w.toLong()), "to warm up", AirType.numL)
    AgainstUsual(w.toDouble(), usualOf(s, "lab.warmup"), "s", lowerBetter = false, near = 30.0, words = { if (it) "a longer warm-up" else "a shorter warm-up" })
    Spacer(Modifier.height(12.dp))
    ValueRows(listOfNotNull(
        Triple("Working level", "zone ${r.zone}", Fmt.bpm(r.level)),
        Triple("Cool-down", "to ${r.coolTo} bpm" + (r.coolFrom?.let { " from $it" } ?: ""), r.cooledS?.let { TrackMath.clock(it.toLong()) } ?: "not finished"),
    ))
    WorkedOut(info)
}

// ---------------------------------------------------------------- A21 your real maximum

/** The synced part of A21: loaded from the band's minute files on the phone (renders provide a made-up one). */
data class SyncedMax(val peak: RealMax.Peak?, val grainOk: Boolean, val loaded: Boolean = true)

val LocalSyncedMax = staticCompositionLocalOf<SyncedMax?> { null }

private fun realInfo(best: RealMax.Peak?, z: Zones?, age: Int?) = InfoText(
    what = "The highest heart rate you held in the last 90 days, to use instead of 220 − your age behind your zones.",
    how = "Two sources, the higher wins. The band's synced minutes: a minute whose every reading was at or above its lowest one counts at that lowest one " +
        "(only when the band reads at least every 10 seconds and the minutes either side were worn). Live with Air Live: the lowest reading of any 10 seconds in a row. " +
        (best?.let { "Yours: ${it.bpm} bpm" + (age?.let { a -> " against 220 − $a = ${220 - a} bpm." } ?: ".") } ?: "") +
        (z?.let { " Zones then start at 50, 60, 70, 80 and 90 % of the reserve above your resting ${it.rest} bpm." } ?: ""),
    from = "Heart rate: your band (synced through Health Connect, and live). Worked out on this phone.",
    good = "It can only be as high as you pushed: use it once you have gone close to your limit (a race or hill sprints) in the last 90 days.",
)

@Composable
fun RealMaxScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val now = clock.millis()
    val zone = ZoneId.systemDefault()
    val synced = syncedMax(s, zone)
    val live = RealMax.live(s.lab.results, now)
    val best = RealMax.best(live, synced.peak)
    val rest = RealMax.restOf(s) // round 6 C-144: the zones' own resting rate, not today's read alone
    val why = best?.let { RealMax.unusable(it.bpm, s.age, rest) }
    val on = s.lab.prefs[RealMax.PREF] == "1"
    val kept = s.lab.last(RealMax.KEY)
    val inspect = LocalInspectionMode.current
    // keep the number (with its history) when it changes, at its peak's own time (round 6 C-144: the zones take the
    // 90-day best of these themselves); the page never switches a setting off by being opened
    LaunchedEffect(best?.bpm, synced.loaded) {
        if (inspect || !synced.loaded || s.past) return@LaunchedEffect
        if (best != null && kept?.value?.toInt() != best.bpm) a.lab(LabCmd.Keep(LabResult(best.t, RealMax.KEY, best.bpm.toDouble(), peakWords(best, zone))))
    }
    val zr = Zones.of(s.age, rest, best?.bpm?.takeIf { why == null })
    val info = realInfo(best, zr, s.age)
    DetailScreen("Your real maximum", info) {
        Section("Held in the last 90 days", info) {
            if (!synced.loaded) { Note("Reading your band's synced minutes…"); return@Section }
            if (best == null) {
                EmptyBlock("Nothing yet: it fills in from your band's synced heart rate and from workouts with the band linked to Air Live.")
                return@Section
            }
            ValueUnit("${best.bpm}", "bpm", AirType.numL)
            Note(peakWords(best, zone))
            s.age?.let { age ->
                val d = best.bpm - (220 - age)
                Spacer(Modifier.height(4.dp))
                ToneLine(if (d == 0) "The same as 220 − $age" else "${abs(d)} bpm ${if (d > 0) "above" else "below"} 220 − $age = ${220 - age} bpm", Tone.NEUTRAL)
            }
            Spacer(Modifier.height(12.dp))
            ValueRows(listOf(
                Triple("Band's synced minutes", if (synced.grainOk) "held a whole minute" else "the band reads too seldom to tell", synced.peak?.let { Fmt.bpm(it.bpm) } ?: "–"),
                Triple("Live with Air Live", "held 10 seconds", live?.let { Fmt.bpm(it.bpm) } ?: "–"),
                Triple("Age estimate", "220 − age", s.age?.let { Fmt.bpm(220 - it) } ?: "age not set"),
            ))
            WorkedOut(info)
        }
        Section("For your zones") {
            when {
                best == null -> Note("Your zones use 220 − your age until a real maximum is found.")
                why != null -> ToneLine(why, Tone.NEUTRAL)
                else -> {
                    RowGroup {
                        SwitchRow("Use it for my zones", if (on) "Zones use ${best.bpm} bpm" else "Zones use 220 − your age", on) {
                            a.lab(LabCmd.Pref(RealMax.PREF, if (it) "1" else null))
                        }
                    }
                    zr?.let { z ->
                        Spacer(Modifier.height(12.dp))
                        val old = Zones.of(s.age, rest)
                        ValueRows((2..5).map { n ->
                            Triple("Zone $n", old?.let { o -> "with 220 − age: ${o.rangeOf(n).let { r -> Fmt.range(r.first, r.last) }}" }, "${z.rangeOf(n).let { r -> Fmt.range(r.first, r.last) }} bpm")
                        })
                    }
                }
            }
        }
        LabHistory(RealMax.KEY, s, "Kept values")
    }
}

private fun peakWords(p: RealMax.Peak, zone: ZoneId): String {
    val d = Instant.ofEpochMilli(p.t).atZone(zone)
    return "${Fmt.dayMonth(d.toLocalDate())} at ${Fmt.clock(d.toLocalTime())}, " + if (p.synced) "held a whole minute (band's synced minutes)" else "held 10 seconds (band linked to Air Live)"
}

/** The band's minute files of the last 90 days, read off the main thread (a made-up one in renders). */
@Composable
private fun syncedMax(s: UiState, zone: ZoneId): SyncedMax {
    LocalSyncedMax.current?.let { return it }
    val grain = s.history?.grainS?.get(Kind.HEART_RATE)
    val grainOk = grain != null && grain <= RealMax.GRAIN_S
    if (LocalInspectionMode.current || Demo.on(s.out)) return SyncedMax(null, grainOk) // 4.14 W5: no real minute file in demo mode
    val ctx = LocalContext.current
    val today = LocalDate.now(LocalClock.current)
    var got by remember(today, grain) { mutableStateOf(SyncedMax(null, grainOk, loaded = false)) }
    LaunchedEffect(today, grain) {
        got = withContext(Dispatchers.IO) {
            val days = HashMap<LocalDate, Minutes>()
            for (i in 0 until RealMax.DAYS) {
                val d = today.minusDays(i)
                val f = File(ctx.filesDir, "history/min/$d.bin")
                if (f.exists()) Minutes.read(f, d)?.let { days[d] = it }
            }
            SyncedMax(RealMax.synced(days, grain, zone), grainOk)
        }
    }
    return got
}

// ---------------------------------------------------------------- A7 calories, live (Heart now > Later rows)

private fun burnInfo(total: Double?, since: LiveBurn.Since?, rest: Double?, kg: Double?, age: Int?, male: Boolean?) = InfoText(
    what = "Calories so far today, moving between the band's syncs: the band's own figure plus an estimate for the minutes since its last sync.",
    how = "The band's total at its last sync, plus each minute since that had a live reading: over 90 bpm by Keytel's heart-rate formula (2005), " +
        "under 90 bpm at the band's own resting rate today (its total minus its active calories, per minute so far). Minutes with no live reading are not counted. " +
        "When the band syncs again its figure replaces the estimate." +
        (if (kg != null && age != null && male != null) " Your inputs: ${Fmt.kg(kg)}, age $age, ${if (male) "male" else "female"}." else "") +
        (rest?.let { " Resting rate: ${Fmt.num(it, 2)} kcal a minute." } ?: "") +
        (since?.let { s -> total?.let { " Now: ${Fmt.count(it)} + ${Fmt.num(s.kcal)} from ${s.live} minutes." } } ?: ""),
    from = "Calories at the sync: your band. Heart rate: your band, live. The estimate: worked out on this phone.",
    good = "An estimate: heart-rate formulas can be off by 20 % or more for one person. The band's own figure is the one to trust.",
)

@Composable
fun CaloriesLiveSection(s: UiState) {
    val a = LocalActs.current
    val nav = LocalNav.current
    val clock = LocalClock.current
    val zone = ZoneId.systemDefault()
    val now = clock.millis()
    val today = LocalDate.now(clock)
    val p = s.lab.prefs
    val typedKg = p[LiveBurn.PREF_KG]?.toDoubleOrNull()
    val bandKg = LiveBurn.bandWeight(s)
    val kg = LiveBurn.weight(s, p[LiveBurn.PREF_KG])
    val male = LiveBurn.sexOf(p[LiveBurn.PREF_SEX])
    val day = s.history
    val newest = day?.newest
    val total = day?.totalKcal?.takeIf { newest != null && newest.atZone(zone).toLocalDate() == today }
    val rest = LiveBurn.restRate(day, zone)
    val since = if (total != null && newest != null) LiveBurn.since(LiveBurn.parse(p[LiveBurn.PREF]), newest.toEpochMilli() / 60_000, now / 60_000, kg, s.age, male, rest) else null
    val burning = if (heartLive(s)) LiveBurn.now(s.hrHistory, kg, s.age, male) else null
    val info = burnInfo(total, since, rest, kg, s.age, male)
    Section("Calories, live (estimate)", info) {
        Panel {
            when {
                total == null -> T("Waiting for the band's first sync today.", AirType.body, color = air.text2)
                since == null -> {
                    ValueUnit(Fmt.count(total), "kcal", AirType.numL)
                    Note("The band's figure at ${Fmt.clock(newest!!.atZone(zone).toLocalTime())}. The live estimate needs your age, weight and sex below.")
                }
                else -> {
                    ValueUnit(Fmt.count(total + since.kcal), "kcal today, estimate", AirType.numL)
                    Note("Band ${Fmt.kcal(total)} at ${Fmt.clock(newest!!.atZone(zone).toLocalTime())} + about ${Fmt.kcal(since.kcal)} since, " +
                        "from ${since.live} of ${since.span} minutes with a live reading.")
                }
            }
            if (heartLive(s) && since != null) {
                Spacer(Modifier.height(8.dp))
                T(
                    burning?.let { "Burning now: about ${Fmt.num(it, 1)} kcal a minute" }
                        ?: rest?.let { "Under 90 bpm now: counted at the band's resting rate, ${Fmt.num(it, 1)} kcal a minute" }
                        ?: "Under 90 bpm now: not counted (the band's resting rate is not known yet today)",
                    AirType.body,
                )
            }
        }
        if (s.age == null || kg == null || male == null || (bandKg == null && typedKg != null)) {
            Spacer(Modifier.height(12.dp))
            T("For the estimate (asked once)", AirType.titleS)
            Spacer(Modifier.height(8.dp))
            if (s.age == null || bandKg == null) RowGroup {
                if (s.age == null) ListRow("Age", "Settings > Your body and goals", value = "Not set", chevron = true) { nav.open("settings-body") }
                if (bandKg == null) {
                    if (s.age == null) Divider()
                    LabStep("Weight", "typed here: no weight synced from Google Health", typedKg?.let { Fmt.kg(it) } ?: "Not set",
                        { a.lab(LabCmd.Pref(LiveBurn.PREF_KG, ((typedKg ?: 71.0) - 1).coerceIn(30.0, 250.0).roundToInt().toString())) },
                        { a.lab(LabCmd.Pref(LiveBurn.PREF_KG, ((typedKg ?: 69.0) + 1).coerceIn(30.0, 250.0).roundToInt().toString())) })
                }
            }
            if (male == null) {
                Spacer(Modifier.height(8.dp))
                Note("Sex, for the formula")
                ChoiceChips(listOf("Female", "Male"), -1) { a.lab(LabCmd.Pref(LiveBurn.PREF_SEX, if (it == 0) "f" else "m")) }
            }
            Note("Also used by the fitness walk test.")
        }
        Spacer(Modifier.height(4.dp))
        WorkedOut(info)
    }
}
