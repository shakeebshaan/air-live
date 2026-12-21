package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.roundToInt

/*
 * Air Live 4.11 fork S, the screens: I3 the external heart strap (Settings > Band and data, its own screen "x411:strap": pair,
 * live beat gaps, HRV now from true beats, band against strap) and O7 your best breathing pace ("test:pace"). CLEAR look:
 * rows, notes, the kit's charts; strap values carry the "Strap live" tag.
 */

@Composable
private fun Gap(h: Int = 12) = Spacer(Modifier.height(h.dp))

private fun signalWord(rssi: Int): String = when {
    rssi >= -60 -> "Strong signal"
    rssi >= -80 -> "Fair signal"
    else -> "Weak signal: bring it closer"
}

// ---------------------------------------------------------------- I3 in Band and data

@Composable
fun StrapSection(s: UiState) {
    val nav = LocalNav.current
    val u = s.out.strap
    val now = LocalClock.current.millis()
    Section("External heart strap") {
        RowGroup {
            ListRow(
                u.paired?.name ?: "Pair a strap",
                if (u.paired != null) Strap.stateLine(u, now) else "Any chest strap or arm band that shares heart rate over Bluetooth",
                Icons.Rounded.MonitorHeart,
                chevron = true,
            ) { nav.open(X411.ROUTE + "strap") }
        }
        Gap(8)
        Note("For example a Polar H10 chest strap or a Polar Verity Sense arm band. Air Live works without one; with one, the checks that need the gap between beats can use it.")
    }
}

// ---------------------------------------------------------------- I3 the strap's screen

private val STRAP_INFO = InfoText(
    what = "A chest strap or arm band you pair yourself, read over the standard Bluetooth heart rate service, beside your band.",
    how = "Air Live looks for devices that offer the standard Heart Rate service (your band left out), links the one you pick and reads its heart rate " +
        "and the gap between each beat as they come, about once a second. The link is up only while Air Live is open, recording or running a test, " +
        "and closes a minute after.",
    from = "Strap live: your strap over Bluetooth. HRV now and band against strap: worked out on this phone.",
    good = "Wet a chest strap's pads and wear it snug: a dry or loose strap misses beats. Its numbers never replace the band's.",
)

private val HRV_INFO = InfoText(
    what = "How much the gap between your beats changes from one beat to the next, over the last minute of the strap's beat gaps.",
    how = "RMSSD: the root of the mean squared difference between each beat gap and the next. A gap shorter than 300 ms or longer than 2,000 ms, " +
        "or more than 20 % off the middle of the 5 gaps around it, is a missed or extra beat and is dropped; a difference across a dropped gap is not used. " +
        "It shows from ${Strap.MIN_DIFFS} differences.",
    from = "Beat gaps: your strap, live. RMSSD: worked out on this phone.",
    good = "Read it sitting still and breathing normally; talking or moving changes it. The band's HRV on the Heart tab is from the night and is not the same number.",
)

private val AGREE_INFO = InfoText(
    what = "How closely the band's heart rate matched the strap's, second by second, while you wore both.",
    how = "Each second the band's reading is set against the strap's in the same second (or the one either side). Within 5 bpm = the share of those " +
        "seconds the two were 5 bpm apart or less; mean difference = the average gap between them. Kept from ${Strap.AGREE_MIN_S / 60} minutes compared; " +
        "it ends by itself after ${Strap.AGREE_MAX_S / 60} minutes.",
    from = "Heart rate: your band, live, and your strap, live. The comparison: worked out on this phone.",
    good = "Compare sitting, then walking: a band reads light through the skin, a chest strap reads the heart's electrical beat, so they part most when you move.",
)

@Composable
fun StrapScreen(id: String, s: UiState) {
    val a = LocalActs.current
    val u = s.out.strap
    val now = LocalClock.current.millis()
    val live = Strap.live(u, now)
    DetailScreen("External heart strap", STRAP_INFO) {
        Section("Your strap") {
            val p = u.paired
            if (p != null) {
                RowGroup {
                    ListRow(p.name, Strap.stateLine(u, now), Icons.Rounded.MonitorHeart)
                }
                if (live) {
                    Gap()
                    Row(verticalAlignment = Alignment.Bottom) {
                        ValueUnit("${u.bpm}", "bpm now", AirType.numL, Modifier.weight(1f))
                        SourceTag(Src.STRAP)
                    }
                }
                if (u.contact == false) { Gap(8); ToneLine("The strap says it has no skin contact: wet its pads and wear it snug.", Tone.WATCH) }
                Gap()
                OutlinedButton("Forget this strap") { a.out(OutCmd.Strap(StrapCmd.Forget)) }
            } else {
                if (u.found.isNotEmpty()) {
                    RowGroup {
                        u.found.forEachIndexed { i, f ->
                            if (i > 0) Divider()
                            ListRow(f.name, signalWord(f.rssi), Icons.Rounded.Bluetooth, chevron = true) { a.out(OutCmd.Strap(StrapCmd.PairWith(f))) }
                        }
                    }
                    Gap(8)
                    Note("Tap yours to pair it. Only devices that share heart rate over the standard Bluetooth service show; your band is left out.")
                    Gap()
                }
                if (u.scanning) {
                    Note("Looking for straps that share heart rate… Put yours on: a chest strap wakes with skin contact.")
                    Gap()
                    OutlinedButton("Stop looking") { a.out(OutCmd.Strap(StrapCmd.StopScan)) }
                } else {
                    if (u.found.isEmpty()) {
                        Note("Pair any chest strap or arm band that shares heart rate over Bluetooth, for example a Polar H10 or a Polar Verity Sense. Nothing to buy for Air Live to work.")
                        Gap()
                    }
                    FilledButton("Find a strap") { a.out(OutCmd.Strap(StrapCmd.Scan)) }
                }
            }
            u.status?.let { Gap(8); ToneLine(it, Tone.WATCH) }
        }
        if (p0(u) && live) BeatsSection(u, now)
        if (p0(u)) AgreeSection(s, u, live)
        Section("What a strap adds") {
            Note("A strap sends the gap between each beat as it happens; the band sends a heart rate about once a second. Your best breathing pace uses the strap's beat gaps when the band smooths its number.")
            Gap(8)
            Note("A Polar Verity Sense's raw motion (x, y, z) comes over Polar's own measurement service, not the standard heart rate service, so Air Live does not read it.")
        }
    }
}

private fun p0(u: StrapUi) = u.paired != null

@Composable
private fun BeatsSection(u: StrapUi, now: Long) {
    val gaps = u.beats.takeLast(60)
    Section("Beat gaps") {
        if (gaps.size < 2) {
            Note("The gaps draw as the strap sends them. A strap that sends no beat gaps shows only its heart rate.")
        } else {
            Panel {
                AirChart(
                    ChartData(
                        ChartKind.LINE, gaps.map { it.ms.toDouble() }, gaps.indices.map { "beat ${it + 1}" },
                        listOf(0 to "${gaps.size} beats ago", gaps.size - 1 to "now"), "ms", { "${it.roundToInt()} ms" },
                        "The gap between each of your last ${gaps.size} beats, from ${gaps.minOf { it.ms }} to ${gaps.maxOf { it.ms }} ms.",
                    ),
                    null, null, plot = 120.dp,
                )
            }
            Gap(8)
            Note("Each point is one gap between beats in milliseconds: a longer gap is a slower beat.")
        }
    }
    Section("HRV now", HRV_INFO) {
        val h = Strap.hrvNow(u.beats, now)
        if (h == null) {
            Note("Shows from a minute of steady beat gaps: ${Strap.gapsNow(u.beats, now)} in the last minute so far. Sit still and breathe normally.")
        } else {
            Row(verticalAlignment = Alignment.Bottom) {
                ValueUnit("${h.rmssd.roundToInt()}", "ms", AirType.numL, Modifier.weight(1f))
                SourceTag(Src.STRAP)
            }
            Gap(8)
            Note("RMSSD of ${h.used} beat gaps in the last minute" + if (h.dropped > 0) "; ${h.dropped} dropped as missed or extra beats." else "; none dropped.")
        }
    }
}

@Composable
private fun AgreeSection(s: UiState, u: StrapUi, strapLive: Boolean) {
    val a = LocalActs.current
    val bandLive = s.connected && s.bpm != null
    Section("Band against strap", AGREE_INFO) {
        val g = u.agree
        val running = u.compareFrom != 0L
        if (g != null) {
            ValueRows(listOf(
                Triple("Within ${Strap.WITHIN} bpm", "share of the seconds compared", Fmt.pct(g.within)),
                Triple("Mean difference", "band against strap", "${Fmt.num(g.meanDiff, 1)} bpm"),
                Triple("Seconds compared", if (running) "so far" else "last comparison", Fmt.count(g.seconds)),
            ))
            Gap(8)
            if (!running) Note(if (g.seconds >= Strap.AGREE_MIN_S) "Kept with your results." else "Under ${Strap.AGREE_MIN_S / 60} minutes compared: not kept.")
            Gap()
        }
        when {
            running -> OutlinedButton("Stop comparing") { a.out(OutCmd.Strap(StrapCmd.CompareStop)) }
            !bandLive || !strapLive -> Note(
                when {
                    !bandLive && !strapLive -> "Wear both and link them: your band (Connect) and the strap."
                    !bandLive -> "Connect your band to compare: the strap is linked."
                    else -> "Wear the strap and keep it linked to compare."
                },
            )
            else -> {
                if (g == null) { Note("Wear both for ${Strap.AGREE_MIN_S / 60} minutes or more: sitting, then walking, shows where they part."); Gap() }
                FilledButton("Start comparing") { a.out(OutCmd.Strap(StrapCmd.CompareStart)) }
            }
        }
    }
    if (s.lab.of(Strap.AGREE_KEY).isNotEmpty()) LabHistory(Strap.AGREE_KEY, s, "Your comparisons")
}

// ---------------------------------------------------------------- O7 your best breathing pace

private fun paceInfo(r: PaceRun?) = InfoText(
    what = "The breathing pace at which your heart rate rose and fell most, from six paces of 2 minutes each: 7, 6.5, 6, 5.5, 5 and 4.5 breaths a minute.",
    how = "Within each breath the swing is your highest heart rate minus your lowest. A pace's swing is the average over its breaths, the first breath " +
        "of each pace left out while you settle in; a pace counts with readings in half its breaths or more. The pace with the widest average swing is " +
        "your best; a tie goes to the slower pace." +
        (r?.best?.let { " This try: ${Pace.word(Pace.PACES[it])} breaths a minute, an average swing of ${Fmt.num(r.avg[it] ?: 0.0, 1)} bpm, from ${r.src.words}." } ?: ""),
    from = "Heart rate: your strap's beat gaps (Strap live), or your band's live readings when its smoothing check shows it sends a fresh number most seconds. The swing: worked out on this phone.",
    good = "A home check, not a medical one: the pace that suits you can move from week to week. Breathe gently at each pace; do not force it.",
)

@Composable
fun StrapTestScreen(id: String, s: UiState) {
    if (id != "pace") { DetailScreen("Not found", null) { EmptyBlock("This test is not in this build.") }; return }
    val a = LocalActs.current
    val nav = LocalNav.current
    val now = LocalClock.current.millis()
    val r = s.lab.run as? PaceRun
    val info = paceInfo(r?.takeIf { it.done })
    val repeat = s.lab.last("lab.repeat")?.value
    val src = Pace.source(Strap.live(s.out.strap, now), repeat)
    val bandOn = s.connected && s.bpm != null
    val blocked = when (src) {
        Pace.Source.NoCheck -> "First check whether your band smooths its heart rate (2 minutes), or pair a strap: the swing within one breath needs a fresh reading most seconds."
        Pace.Source.Smoothed -> "Your band smooths its heart rate (its last check: ${repeat?.roundToInt()} % of readings repeated), so the swing within each breath would look flat. Pair a chest strap or arm band to run this check."
        is Pace.Source.Use -> if (src.src == PaceSrc.BAND && !bandOn) "Connect your band first: this check reads its live heart rate." else null
    }
    LabFrame(
        "pace", s, info,
        blocked = blocked,
        startArg = { if ((src as? Pace.Source.Use)?.src == PaceSrc.STRAP) "strap" else "band" },
        intro = {
            Gap(8)
            Note("Sit upright and breathe with the circle. It changes pace every 2 minutes, from 7 breaths a minute down to 4.5; a chime marks each change.")
            Gap(8)
            when (src) {
                is Pace.Source.Use -> Row(verticalAlignment = Alignment.CenterVertically) {
                    T(if (src.src == PaceSrc.STRAP) "Beats from your strap: the gap between each beat." else "Beats from your band: its last check shows it sends a fresh number most seconds.", AirType.secondary, Modifier.weight(1f), air.text2)
                    SourceTag(if (src.src == PaceSrc.STRAP) Src.STRAP else Src.LIVE)
                }
                Pace.Source.NoCheck -> {
                    TextButton("Is the band smoothing? (2 minutes)") { nav.open("test:smooth") }
                    TextButton("Pair a strap") { nav.open(X411.ROUTE + "strap") }
                }
                Pace.Source.Smoothed -> TextButton("Pair a strap") { nav.open(X411.ROUTE + "strap") }
            }
            val kept = s.lab.prefs[BreathTest.PACE_PREF]
            if (kept != null) { Gap(8); Note("The breathing coach breathes at ${Pace.word(BreathTest.paceOf(kept))} a minute, from your last kept pace.") }
        },
        live = { run -> PaceLive(run as? PaceRun ?: PaceRun()) },
        result = { run -> PaceResult(run as? PaceRun ?: PaceRun(), s, info, a) },
    )
}

/** The six paces' swings as bars, the widest named. */
@Composable
private fun SwingBars(r: PaceRun) {
    val got = r.avg.count { it != null }
    if (got == 0) { Note("Each pace's swing shows when its 2 minutes end."); return }
    val words = Pace.PACES.map { Pace.word(it) }
    Panel {
        AirChart(
            ChartData(
                ChartKind.BARS, r.avg, words, words.indices.map { it to words[it] }, "bpm", { "${Fmt.num(it, 1)} bpm" },
                "Average swing at each pace: " + Pace.PACES.indices.joinToString("; ") { "${words[it]} a minute " + (r.avg[it]?.let { v -> "${Fmt.num(v, 1)} bpm" } ?: "none yet") } + ".",
                marks = listOfNotNull(r.best?.let { it to "Widest" }), yMin = 0.0,
                // headroom so the "Widest" word sits above the tallest bar, not on it
                yMax = r.best?.let { (r.avg.filterNotNull().maxOrNull() ?: 1.0) * 1.4 },
            ),
            null, null, plot = 140.dp,
        )
    }
    Gap(4)
    Note("Breaths a minute along the bottom; the bar is the average swing within a breath at that pace.")
}

/** A test's heart rate, one value a second over a 2-minute pace, breathing in shaded. */
@Composable
private fun PaceTrace(trace: List<Int?>, pace: Double, summary: String) {
    if (trace.count { it != null } < 2) { Note("The line draws as the readings come in."); return }
    val c = Pace.cycleS(pace)
    val shade = ArrayList<IntRange>()
    var k = 0
    while (k * c < trace.size) {
        val from = (k * c).roundToInt()
        val to = minOf((k * c + c / 2).roundToInt() - 1, trace.size - 1)
        if (to >= from) shade += from..to
        k++
    }
    val ticks = (0 until trace.size step 30).map { it to TrackMath.clock(it.toLong()) }
    Panel {
        AirChart(
            ChartData(ChartKind.LINE, trace.map { it?.toDouble() }, trace.indices.map { TrackMath.clock(it.toLong()) }, ticks, "bpm", { Fmt.bpm(it) }, summary, shade = shade),
            null, null, plot = 140.dp,
        )
    }
    Gap(4)
    Note("Shaded: breathing in.")
}

/** The pacer at the pace now: grows for half the breath (in), shrinks for the other half (out). Still renders draw the second it is at. */
@Composable
private fun PaceOrb(r: PaceRun) {
    val still = LocalStill.current
    val clock = LocalClock.current
    val msS = remember(r.t0, r.idx, still) { mutableLongStateOf(clock.millis()) }
    if (!still) LaunchedEffect(r.t0, r.idx) { while (true) withFrameMillis { msS.longValue = clock.millis() } }
    val paceStart = r.t0 + r.idx * Pace.PACE_S * 1000L
    val fixed = still || r.t0 == 0L
    val inPace = r.inPace
    val cyc = Pace.cycleS(r.pace)
    val cycMs = (cyc * 1000).roundToInt().toLong().coerceAtLeast(1L)
    fun el(): Long = if (fixed) inPace * 1000L else (msS.longValue - paceStart).coerceAtLeast(0)
    // C-23: the words and the seconds change about once a second (composition); the orb reads the clock in its draw only
    val inBreath by remember(fixed, inPace, paceStart, cycMs) { androidx.compose.runtime.derivedStateOf { (el() % cycMs) / cycMs.toFloat() < 0.5f } }
    // whole seconds left in this half of the breath, from exact milliseconds (Float maths turns 3.0 into 3.0000001)
    val left by remember(fixed, inPace, paceStart, cycMs) { androidx.compose.runtime.derivedStateOf {
        val e = el()
        val ib = (e % cycMs) / cycMs.toFloat() < 0.5f
        ceil(((if (ib) cycMs / 2.0 else cycMs.toDouble()) - e % cycMs) / 1000.0).toInt().coerceAtLeast(1)
    } }
    val col = air
    Box(Modifier.fillMaxWidth().height(240.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(240.dp).clearAndSetSemantics { contentDescription = if (inBreath) "Breathe in" else "Breathe out" }) {
            val c = (el() % cycMs) / cycMs.toFloat()
            val grow = (0.5f - 0.5f * cos(2 * PI * c).toFloat())
            val rMax = size.minDimension / 2
            // smallest circle still holds "Breathe out"
            val rr = rMax * (0.62f + 0.38f * grow)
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
private fun ColumnScope.PaceLive(r: PaceRun) {
    T("Pace ${r.idx + 1} of ${Pace.PACES.size} · ${Pace.word(r.pace)} breaths a minute", AirType.titleS)
    Gap(8)
    PaceOrb(r)
    Gap(8)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        ValueUnit(r.bpm?.let { "$it" } ?: "–", "bpm now", AirType.numL, Modifier.weight(1f))
        SourceTag(if (r.src == PaceSrc.STRAP) Src.STRAP else Src.LIVE)
    }
    Gap(8)
    T(TrackMath.clock((Pace.PACE_S - r.inPace).coerceAtLeast(0).toLong()) + " left at this pace · " + TrackMath.clock((r.total - r.secs).coerceAtLeast(0).toLong()) + " left in all", AirType.bodyStrong, color = air.text2)
    Gap(8)
    ProgressBar(r.secs / r.total.toFloat())
    Gap(16)
    PaceTrace(r.trace, r.pace, "Your heart rate at ${Pace.word(r.pace)} breaths a minute, ${r.trace.count { it != null }} seconds with a reading.")
    Gap(16)
    T("Swing at each pace", AirType.titleS)
    Gap(8)
    SwingBars(r)
}

@Composable
private fun ColumnScope.PaceResult(r: PaceRun, s: UiState, info: InfoText, a: Actions) {
    val b = r.best
    if (r.problem != null || b == null) {
        ToneLine(r.problem ?: "Too few readings: nothing kept.", Tone.WATCH)
        Gap()
        SwingBars(r)
        return
    }
    val w = Pace.word(Pace.PACES[b])
    ValueUnit(w, "breaths a minute: your widest swing", AirType.numL)
    Gap(12)
    SwingBars(r)
    Gap(12)
    ValueRows(Pace.PACES.indices.map { i ->
        Triple(
            "${Pace.word(Pace.PACES[i])} a minute",
            (if (i == b) "widest · " else "") + "${r.counted[i]} of ${Pace.count(i) - 1} breaths",
            r.avg[i]?.let { "${Fmt.num(it, 1)} bpm" } ?: "–",
        )
    })
    Gap(12)
    val kept = s.lab.prefs[BreathTest.PACE_PREF]?.let { BreathTest.paceOf(it) }
    if (kept == Pace.PACES[b]) Note("The breathing coach breathes at $w a minute.")
    else TonalButton("Use $w a minute for the breathing coach") { a.lab(LabCmd.Pref(BreathTest.PACE_PREF, Pace.PACES[b].toString())) }
    Gap(16)
    PaceTrace(r.trace, Pace.PACES[b], "Your heart rate at $w breaths a minute, the pace with the widest swing.")
    WorkedOut(info)
}

fun strapIcon(id: String): ImageVector? = when (id) {
    "pace" -> Icons.Rounded.Equalizer
    else -> null
}
