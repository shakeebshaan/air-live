package app.small.airlive

import android.hardware.Sensor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material.icons.rounded.AvTimer
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Height
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SportsMma
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.14b fork A: the session games' screens (X3-X7) on one frame. Before: what it does, its options, the personal
 * best and the history of its kept numbers. Running: the live part and one button, Pause; paused, Resume or Quit (Quit keeps
 * what the run has done when it is enough). The holds have Stop instead: a hold is one unbroken hold and cannot pause.
 * After: the numbers, "Personal best" when it is one, and how they were worked out. CLEAR throughout (Inter, the air
 * tokens, flat surfaces, zone tints, 48 dp targets, never colour alone); the PRO LOOK words; motion comes only from the
 * data and stops in still renders and with the phone's animations off.
 */

/** A game's screen by its test id ([ArcadeTests.IDS]), routed from ClearLab.kt's test screen. */
@Composable
fun ArcadeTestScreen(id: String, s: UiState) {
    when (id) {
        ArcadeTests.LADDER -> LadderScreen(s)
        ArcadeTests.BEAT -> BeatTapScreen(s)
        ArcadeTests.BOX -> BoxScreen(s)
        ArcadeTests.HOLDS -> HoldScreen(s)
        ArcadeTests.SKIP -> SkipScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This test is not in this build.") }
    }
}

/** The Heart tests list's icon of a game in [ArcadeTests.KINDS] (null = not one of them). */
fun arcadeIcon(id: String): ImageVector? = when (id) {
    ArcadeTests.LADDER -> Icons.AutoMirrored.Rounded.TrendingUp
    ArcadeTests.BEAT -> Icons.Rounded.Favorite
    ArcadeTests.BOX -> Icons.Rounded.SportsMma
    ArcadeTests.HOLDS -> Icons.Rounded.AvTimer
    ArcadeTests.SKIP -> Icons.Rounded.Height
    else -> null
}

// ---------------------------------------------------------------- shared pieces

private fun aClock(s: Int): String = TrackMath.clock(s.coerceAtLeast(0).toLong())

/** A live readout eased to its value (still in renders and with the phone's animations off). */
@Composable
private fun aEased(target: Float, ms: Int = Motion.MEDIUM): Float {
    val still = LocalStill.current
    val v by animateFloatAsState(target, if (ms >= 1000) tween(ms, easing = LinearEasing) else tween(ms, easing = Motion.standard), label = "arcade")
    return if (still) target else v
}

/** A big value and its words beside a second one (stacked at large text, or when the two would not fit one line). */
@Composable
private fun ArcTwo(a: Pair<String, String>, b: Pair<String, String>?) {
    val long = b != null && (a.first + a.second + b.first + b.second).length > 34
    if (LocalDensity.current.fontScale > 1.3f || b == null || long) {
        ValueUnit(a.first, a.second, AirType.numL)
        b?.let { ValueUnit(it.first, it.second, AirType.titleL) }
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        ValueUnit(a.first, a.second, AirType.numL, Modifier.weight(1f))
        ValueUnit(b.first, b.second, AirType.titleL)
    }
}

@Composable
private fun Gap(h: Int) = Spacer(Modifier.height(h.dp))

/**
 * The frame of a game screen (LabFrame's look, with the games' one button): before, running (Pause; paused: Resume or
 * [quitLabel]) or, for a hold, Stop; the result with Done. Below: [below] and the results of [history]'s first key with a
 * way into each key's history.
 */
@Composable
private fun ArcadeFrame(
    id: String,
    s: UiState,
    info: InfoText,
    blocked: String? = null,
    startArg: () -> String = { "" },
    pausable: Boolean = true,
    quitLabel: String = "Quit",
    quitNote: String = "",
    intro: @Composable ColumnScope.() -> Unit = {},
    live: @Composable ColumnScope.(LabRun) -> Unit,
    result: @Composable ColumnScope.(LabRun) -> Unit,
    below: @Composable ColumnScope.() -> Unit = {},
    history: List<String>,
) {
    val a = LocalActs.current
    val ctx = LocalContext.current
    val kind = LabKinds.of(id)
    val run = s.lab.run?.takeIf { it.kind == id }
    val running = run != null && s.lab.running
    val paused = (run as? ArcadeRun)?.paused == true
    // a finished game's result goes when the screen is left
    DisposableEffect(id) { onDispose { if (!Lab.running) a.lab(LabCmd.Close) } }
    // L2: the band buzzes beside the phone (a rung held, a round, a form note) only with the band buzz on, by its own rules
    DisposableEffect(id) {
        ArcadeBuzz.band = { try { BandBuzzer.buzz(ctx) } catch (_: Exception) {} }
        onDispose { ArcadeBuzz.band = {} }
    }
    DetailScreen(kind?.name ?: id, info) {
        when {
            running && paused -> Section("Paused") {
                live(run!!)
                Gap(16)
                FilledButton("Resume", Icons.Rounded.PlayArrow) { a.lab(LabCmd.Act("resume")) }
                Gap(8)
                OutlinedButton(quitLabel) { a.lab(LabCmd.Stop) }
                if (quitNote.isNotEmpty()) { Gap(8); Note(quitNote) }
            }
            running -> Section("Now") {
                live(run!!)
                Gap(16)
                if (pausable) OutlinedButton("Pause", Icons.Rounded.Pause) { a.lab(LabCmd.Act("pause")) }
                else OutlinedButton("Stop") { a.lab(LabCmd.Stop) }
            }
            run != null -> Section("Result") {
                result(run)
                Gap(16)
                TonalButton("Done") { a.lab(LabCmd.Close) }
            }
            else -> Section("How it works") {
                T(kind?.what ?: "", AirType.body)
                Note(kind?.takes ?: "")
                intro()
                Gap(16)
                val bandOff = id in LabTests.BAND && !(s.connected && s.bpm != null)
                when {
                    s.past -> Note("Tests run on today only.")
                    blocked != null -> EmptyBlock(blocked)
                    bandOff -> EmptyBlock("Connect your band first: this game reads its live heart rate.", CardAction("Connect") { a.scan() })
                    s.lab.running -> { val nv = LocalNav.current; EmptyBlock("Another test is running: stop it first.", s.lab.run?.kind?.let { k -> CardAction("Open") { nv.open("test:$k") } }) } // round 6 C-148: a link to it
                    else -> FilledButton("Start") { a.lab(LabCmd.Start(id, startArg())) }
                }
                s.lab.refusal(id)?.let { Gap(8); ToneLine(it, Tone.WATCH) }
            }
        }
        below()
        ArcadeHistory(history, s)
    }
}

/** The kept results of the first key, newest first, and a way into the history of each key. */
@Composable
private fun ArcadeHistory(keys: List<String>, s: UiState) {
    val nav = LocalNav.current
    val main = keys.firstOrNull() ?: return
    val all = s.lab.of(main)
    Section("Your results") {
        if (all.isEmpty()) {
            EmptyBlock("Your results show here after your first kept run.")
            return@Section
        }
        RowGroup {
            all.takeLast(5).reversed().forEachIndexed { i, r ->
                if (i > 0) Divider()
                ListRow(labWhen(r.t), r.extra.takeIf { it.isNotBlank() }?.replace(';', ','), value = labValue(r))
            }
        }
        Gap(8)
        for (k in keys) LabMetrics.byKey[k]?.let { d ->
            TextButton("History of ${d.name.replaceFirstChar { it.lowercase() }}") { nav.open("number:$k") }
        }
    }
}

/** The personal best of each (label, key), with how the run just kept compares. */
@Composable
private fun ArcadeBests(rows: List<Pair<String, String>>, s: UiState) {
    val shown = rows.mapNotNull { (label, key) -> ArcadeKeys.best(key, s.lab.results)?.let { Triple(label, key, it) } }
    if (shown.isEmpty()) return
    // At large text the value moves to the row's first line, so a long title is never broken mid-word beside it.
    val big = LocalDensity.current.fontScale > 1.3f
    Section("Personal best") {
        RowGroup {
            shown.forEachIndexed { i, (label, key, best) ->
                if (i > 0) Divider(56.dp)
                val just = s.lab.justKept.firstOrNull { it.key == key }
                val sub = when {
                    just == null -> labWhen(best.t)
                    ArcadeKeys.isNewBest(just, s.lab.results) -> "This run: a new personal best"
                    just.t == best.t && s.lab.of(key).size == 1 -> "This run: your first kept run"
                    else -> "${labWhen(best.t)} · this run ${labValue(just)}"
                }
                if (big) ListRow(label, "${labValue(best)} · $sub", Icons.Rounded.CheckCircle)
                else ListRow(label, sub, Icons.Rounded.CheckCircle, value = labValue(best))
            }
        }
    }
}

/** A one-value-a-second heart line from the run's start (gaps stay gaps): CLEAR chart anatomy. */
@Composable
private fun SecsLine(trace: List<Int?>, summary: String) {
    if (trace.count { it != null } < 2) { Note("The line draws as the band's readings come in."); return }
    val n = trace.size
    val step = when { n <= 90 -> 30; n <= 360 -> 60; n <= 900 -> 120; else -> 300 }
    val labels = trace.indices.map { aClock(it) }
    val ticks = (0 until n step step).map { it to labels[it] }
    Panel {
        AirChart(ChartData(ChartKind.LINE, trace.map { it?.toDouble() }, labels, ticks, "bpm", { Fmt.bpm(it) }, summary), null, null, plot = 140.dp)
    }
}

/** Bars, one a slot (rounds, 10-second blocks). */
@Composable
private fun BarsPanel(values: List<Double>, labels: List<String>, ticks: List<Pair<Int, String>>, unit: String, fmt: (Double) -> String, summary: String, note: String) {
    if (values.size < 2) return
    Panel {
        AirChart(ChartData(ChartKind.BARS, values, labels, ticks, unit, fmt, summary, yMin = 0.0), null, null, plot = 120.dp)
        Gap(8)
        Note(note)
    }
}

@Composable
private fun PausedLine(secs: Int, what: String) {
    ToneLine("Paused at ${aClock(secs)}: $what", Tone.NEUTRAL)
    Gap(12)
}

// ---------------------------------------------------------------- X3 heart ladder

private fun ladderInfo(r: LadderRun?, holdWords: String?) = InfoText(
    what = "Climb one heart zone per rung with squats, stairs or jumping jacks, then breathe down into the zone below. The rungs you climb and the time they took are kept.",
    how = "Each second takes your band's newest heart rate (5 seconds old at most) and its zone. A rung is held when 15 of its last 20 seconds were inside its zone (75 % of a longer hold), so a short slip does not reset it. " +
        "After each rung, breathe down at your breathing coach's pace into the zone below and hold it the same way. The hold grows 5 seconds a step as your fitness trend rises, 2 steps at most. " + (holdWords ?: "") +
        " The time runs from Start until your last rung was held, pauses left out. The reps beside are counted by the phone and never decide a rung." +
        (r?.timeS?.let { " This run: ${r.rungs} of ${r.top} rungs in ${aClock(it)}, holds of ${r.hold} s." } ?: ""),
    from = "Heart rate: your band, live. Zones: your heart zones (heart rate reserve from 220 − age or your measured maximum and your resting heart rate; your threshold zones when set). Reps: this phone's motion sensor or step counter. Worked out on this phone.",
    good = "Climb steadily: overshooting a zone costs time, because only the seconds inside count.",
)

@Composable
fun LadderScreen(s: UiState) {
    val a = LocalActs.current
    val p = s.lab.prefs
    val move = LadderMove.of(p["x3.move"])
    val top = p["x3.top"]?.toIntOrNull()?.takeIf { it in 3..5 } ?: LadderMath.TOP
    val z = s.zones
    val today = LocalDate.now(LocalClock.current)
    val hold = remember(s.ins, today) { LadderMath.hold(s.ins?.fitness, s.ins?.year.orEmpty(), today) }
    val r = s.lab.run as? LadderRun
    val info = ladderInfo(r?.takeIf { it.done }, hold.words)
    ArcadeFrame(
        ArcadeTests.LADDER, s, info,
        blocked = if (z == null) "Zones need your age and a resting heart rate (Settings > Your body and goals)." else null,
        startArg = { z?.let { LadderArg(move, hold.secs, top, it.bounds).arg() } ?: "" },
        quitNote = "Quit keeps the rungs held so far.",
        intro = {
            Gap(12)
            T("Move", AirType.label, color = air.text2)
            ChoiceChips(LadderMove.entries.map { it.word }, move.ordinal) { i ->
                a.lab(LabCmd.Pref("x3.move", LadderMove.entries[i].id.takeIf { i > 0 }))
            }
            Note(move.how.replaceFirstChar { it.uppercase() } + ".")
            Gap(12)
            T("Top rung", AirType.label, color = air.text2)
            Gap(4)
            Segmented(listOf("Zone 3", "Zone 4", "Zone 5"), top - 3) { i -> a.lab(LabCmd.Pref("x3.top", if (i == 1) null else "${i + 3}")) }
            Gap(12)
            Note(hold.words)
            z?.let {
                Gap(12)
                RungList(LadderRun(move = move, hold = hold.secs, top = top, bounds = it.bounds, rung = null), preview = true)
            }
        },
        live = { run -> LadderLive(run as? LadderRun ?: LadderRun()) },
        result = { run -> LadderResult(run as? LadderRun ?: LadderRun(), info) },
        below = { LadderBest(s) },
        history = listOf(ArcadeKeys.LADDER, ArcadeKeys.LADDER_TIME),
    )
}

/** The zones as a flat scale: each zone a tint, the step's zone stronger with its edges, a needle at the live bpm. */
@Composable
private fun ZoneScale(bounds: List<Int>, target: Int, bpm: Int?) {
    if (bounds.size != 5) return
    val c = air
    val tm = rememberTextMeasurer()
    val st = AirType.secondary.copy(color = c.text2)
    val lo = bounds[0] - 30f
    val hi = bounds[4] + 20f
    val needle = aEased((((bpm ?: bounds[0]) - lo) / (hi - lo)).coerceIn(0f, 1f))
    val tLo = if (target <= 0) lo else bounds[target - 1].toFloat()
    val tHi = when { target <= 0 -> bounds[0].toFloat(); target < 5 -> bounds[target].toFloat(); else -> hi }
    val talk = (bpm?.let { "Heart $it bpm" } ?: "No reading") + ", the step's zone is " + LadderMath.zoneWords(target)
    Canvas(Modifier.fillMaxWidth().height(72.dp).clearAndSetSemantics { contentDescription = talk }) {
        val top = 8.dp.toPx()
        val h = 28.dp.toPx()
        fun x(v: Float) = size.width * ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
        drawRoundRect(c.surface2, Offset(0f, top), Size(size.width, h), CornerRadius(8.dp.toPx()))
        for (zn in 1..5) {
            val x0 = x(bounds[zn - 1].toFloat())
            val x1 = if (zn < 5) x(bounds[zn].toFloat()) else size.width
            drawRect(c.z[zn - 1].copy(alpha = if (zn == target) 0.45f else 0.14f), Offset(x0, top), Size(x1 - x0, h))
        }
        val bx0 = x(tLo)
        val bx1 = x(tHi)
        val edge = if (target <= 0) c.text2 else c.z[target - 1]
        if (target <= 0) drawRect(c.text2.copy(alpha = 0.18f), Offset(bx0, top), Size(bx1 - bx0, h))
        if (target > 0) drawLine(edge, Offset(bx0, top), Offset(bx0, top + h), 2.dp.toPx())
        if (target < 5) drawLine(edge, Offset(bx1, top), Offset(bx1, top + h), 2.dp.toPx())
        val y = top + h + 4.dp.toPx()
        val loL = if (target > 0) tm.measure("${bounds[target - 1]}", st) else null
        val hiL = if (target < 5) tm.measure(if (target <= 0) "${bounds[0]}" else "${bounds[target] - 1}", st) else null
        if (loL != null && hiL != null && bx0 + loL.size.width / 2f + 6.dp.toPx() > bx1 - hiL.size.width / 2f) {
            // Too close to label each edge (large text): one "147–159" under the zone's middle.
            val l = tm.measure("${bounds[target - 1]}–${bounds[target] - 1}", st)
            drawText(l, topLeft = Offset(((bx0 + bx1) / 2f - l.size.width / 2f).coerceIn(0f, size.width - l.size.width), y))
        } else {
            loL?.let { drawText(it, topLeft = Offset((bx0 - it.size.width / 2f).coerceIn(0f, size.width - it.size.width), y)) }
            hiL?.let { drawText(it, topLeft = Offset((bx1 - it.size.width / 2f).coerceIn(0f, size.width - it.size.width), y)) }
        }
        if (bpm != null) {
            val nx = size.width * needle
            drawLine(c.text, Offset(nx, top - 6.dp.toPx()), Offset(nx, top + h + 2.dp.toPx()), 3.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

/** The rungs from the top down: each zone's tint, its range, and when it was held (or Now). */
@Composable
private fun RungList(r: LadderRun, preview: Boolean = false) {
    val c = air
    val b = r.bounds
    if (b.size != 5) return
    RowGroup {
        for (zn in r.top downTo 1) {
            if (zn != r.top) Divider(32.dp)
            val heldAt = r.steps.firstOrNull { it.rung.kind == RungKind.CLIMB && it.rung.zone == zn }
            val now = !preview && r.rung?.kind == RungKind.CLIMB && r.rung.zone == zn
            val range = if (zn < 5) "${Fmt.range(b[zn - 1], b[zn] - 1)} bpm" else "${b[4]} bpm and above"
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp).semantics(mergeDescendants = true) {},
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(width = 4.dp, height = 32.dp).clip(Radius.full).background(c.z[zn - 1]))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    T("Rung $zn · zone $zn", AirType.body)
                    T(range, AirType.secondary, color = c.text2)
                }
                when {
                    heldAt != null -> {
                        Spacer(Modifier.width(8.dp))
                        Icon(Icons.Rounded.CheckCircle, null, Modifier.size(20.dp), tint = c.good)
                        Spacer(Modifier.width(6.dp))
                        T("Held at ${aClock(heldAt.atS)}", AirType.bodyStrong)
                    }
                    now -> { Spacer(Modifier.width(8.dp)); StatusPill(Tone.NEUTRAL, "Now") }
                }
            }
        }
    }
}

/** The breathe-down pacer: a ring that widens for the breath in and narrows for the breath out, at the coach's pace. */
@Composable
private fun BreathRing(r: LadderRun) {
    val c = air
    val cyc = BreathTest.cycleOf(r.pace)
    val ph = ((r.stepSecs % cyc) / cyc).toFloat()
    val inBreath = ph < 0.5f
    val grow = aEased(0.5f - 0.5f * cos(2 * PI * ph).toFloat(), 1000)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(80.dp).clearAndSetSemantics { contentDescription = if (inBreath) "Breathe in" else "Breathe out" }) {
            val rMax = size.minDimension / 2
            drawCircle(c.accentC, rMax, style = Stroke(2.dp.toPx()))
            drawCircle(c.accent, rMax * (0.4f + 0.6f * grow), style = Stroke(4.dp.toPx()))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            T(if (inBreath) "Breathe in" else "Breathe out", AirType.titleM)
            Note("${Fmt.num(r.pace, 1)} breaths a minute, your breathing coach's pace")
        }
    }
}

@Composable
private fun LadderLive(r: LadderRun) {
    if (r.paused) PausedLine(r.secs, "the clock and the hold wait for you.")
    val rung = r.rung
    if (rung == null) { ToneLine("Every rung held.", Tone.GOOD); return }
    val climb = rung.kind == RungKind.CLIMB
    T(if (climb) "Rung ${r.rungNo} of ${r.top}: climb to zone ${rung.zone}" else "Breathe down to ${LadderMath.zoneWords(rung.zone)}", AirType.titleL)
    Gap(4)
    Note(if (climb) "${r.move.word}: reach the zone, then stay in it." else "Slow breaths and stillness: let your heart settle into the zone below.")
    Gap(12)
    ZoneScale(r.bounds, rung.zone, r.bpm)
    val z = r.zone
    when {
        r.bpm == null -> ToneLine("No reading from the band in the last 5 seconds", Tone.WATCH)
        z == rung.zone -> ToneLine("Inside ${LadderMath.zoneWords(rung.zone)}", Tone.GOOD)
        z != null && z > rung.zone -> ToneLine(if (climb) "Above zone ${rung.zone}: ease off a little" else "Still above it: keep the breaths slow", Tone.WATCH)
        else -> ToneLine(if (climb) "Below zone ${rung.zone}: keep going" else "Below it: move gently to come back up", Tone.WATCH)
    }
    Gap(12)
    ArcTwo("${r.inNow}" to "of ${r.need} s inside", (r.bpm?.toString() ?: "–") to "bpm now")
    Gap(8)
    ProgressBar(r.inNow / r.need.toFloat())
    Gap(4)
    Note("The last ${r.hold} seconds count: ${r.need} inside holds the ${if (climb) "rung" else "breathe-down"}.")
    if (!climb) { Gap(12); BreathRing(r) }
    Gap(12)
    ValueRows(listOfNotNull(
        if (climb) Triple("Reps this rung", if (r.counting) "${r.move.unit}, counted by the phone" else "this phone has no step counter", if (r.counting) "${r.reps}" else "–") else null,
        Triple("Rungs climbed", null, "${r.rungs} of ${r.top}"),
        Triple("Time", "pauses left out", aClock(r.secs)),
    ))
    Gap(12)
    RungList(r)
}

@Composable
private fun LadderResult(r: LadderRun, info: InfoText) {
    val t = r.timeS
    if (t == null) {
        ToneLine("No rung held: nothing kept. A rung needs ${r.need} of ${r.hold} seconds inside its zone.", Tone.WATCH)
        if (r.trace.count { it != null } >= 2) { Gap(12); SecsLine(r.trace, "Your heart rate over the run, a second at a time.") }
        return
    }
    ArcTwo("${r.rungs}" to "of ${r.top} rungs", aClock(t) to "to the last rung")
    Gap(8)
    if (r.rungs >= r.top) ToneLine("Every rung climbed, with holds of ${r.hold} s.", Tone.GOOD)
    else ToneLine("Stopped after ${r.rungs} of ${r.top} rungs; the rungs held are kept.", Tone.NEUTRAL)
    Gap(12)
    T("Each step and the time it was held", AirType.label, color = air.text2)
    Gap(4)
    ValueRows(r.steps.map { d ->
        if (d.rung.kind == RungKind.CLIMB) Triple("Rung ${d.rung.zone} · zone ${d.rung.zone}", if (r.counting) "${d.reps} ${r.move.unit}, counted by the phone" else null, aClock(d.atS))
        else Triple("Down to ${LadderMath.zoneWords(d.rung.zone)}", "breathing", aClock(d.atS))
    })
    Gap(12)
    SecsLine(r.trace, "Your heart rate over the run, a second at a time.")
    WorkedOut(info)
}

/** The best ladder: the most rungs, and the shortest time among those. */
@Composable
private fun LadderBest(s: UiState) {
    val (best, time) = ArcadeKeys.bestLadder(s.lab.results) ?: return
    val just = s.lab.justKept.firstOrNull { it.key == ArcadeKeys.LADDER }
    val sub = when {
        just != null && just.t == best.t && s.lab.of(ArcadeKeys.LADDER).size > 1 -> "This run: a new personal best"
        just != null && just.t == best.t -> "This run: your first kept run"
        else -> labWhen(best.t)
    }
    Section("Personal best") {
        RowGroup {
            ListRow("Most rungs", (time?.let { "in ${aClock(it.value.roundToInt())} · " } ?: "") + sub, Icons.Rounded.CheckCircle, value = labValue(best))
        }
    }
}

// ---------------------------------------------------------------- X4 beat tap

private fun beatInfo(r: BeatTapRun?) = InfoText(
    what = "Tap along with your heartbeat for one minute without touching your pulse. Each gap between two taps is set against your heart's interval at that moment.",
    how = "Your heart's interval is 60000 ÷ the band's heart rate in bpm, because the band sends heart rate, not single beats; a beat gap is used instead when the band's packet carries one, or a paired strap's (then labelled Strap live and never mixed with the band). " +
        "The round's source is set at its first measured gap. Tap gaps under 0.3 s or over 2 s are left out. The kept numbers are the median gap in ms between your tap gaps and your heart's (lower is closer) and the share within 10 %; a round needs 10 measured gaps and its full minute." +
        (r?.medianGap?.let { " This round: median gap $it ms, ${r.share} % within 10 %, from ${r.scores.size} tap gaps against ${r.src?.short ?: "the band's heart rate"}." } ?: ""),
    from = "Heart rate: your band, live (or your strap's beat gaps). Taps: this phone's screen. Worked out on this phone.",
    good = "Feeling your own heartbeat varies a lot between people and grows with practice: compare yourself with yourself.",
)

@Composable
fun BeatTapScreen(s: UiState) {
    val r = s.lab.run as? BeatTapRun
    val info = beatInfo(r?.takeIf { it.done && it.enough && !it.stoppedEarly })
    val strap = s.out.strap.linked
    val smooth = BeatMath.smoothed(s.lab.results)
    ArcadeFrame(
        ArcadeTests.BEAT, s, info,
        quitNote = "A round stopped before its minute is not kept.",
        intro = {
            Gap(8)
            Note("Sit still and breathe as usual. Do not hold your wrist or neck: feel for the beat, then tap the pad with each one. Your heart rate stays hidden until the round ends.")
            Gap(8)
            ToneLine("Compared with " + (if (strap) BeatSrc.STRAP_RR.words else BeatSrc.BAND_BPM.words) + ".", Tone.NEUTRAL)
            smooth?.let { Gap(4); Note("Your smoothing test (${labWhen(it.t)}) found the band smooths its number: the interval it sends is smoothed too.") }
        },
        live = { run -> BeatLive(run as? BeatTapRun ?: BeatTapRun()) },
        result = { run -> BeatResult(run as? BeatTapRun ?: BeatTapRun(), info) },
        below = { ArcadeBests(listOf("Closest median gap" to ArcadeKeys.BEAT_GAP, "Most within 10 %" to ArcadeKeys.BEAT_SHARE), s) },
        history = listOf(ArcadeKeys.BEAT_GAP, ArcadeKeys.BEAT_SHARE),
    )
}

/** The pad: a tap anywhere sends its time; the ring answers each tap (still in renders). */
@Composable
private fun TapPad(r: BeatTapRun) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val c = air
    val still = LocalStill.current
    val pulse = remember { Animatable(0f) }
    var taps by remember { mutableIntStateOf(0) }
    LaunchedEffect(taps) {
        if (taps > 0 && !still) { pulse.snapTo(1f); pulse.animateTo(0f, tween(Motion.LONG, easing = Motion.decelerate)) }
    }
    val run by rememberUpdatedState(r)
    Box(
        Modifier.fillMaxWidth().height(260.dp).clip(Radius.card).background(c.surface2)
            .semantics { role = Role.Button; contentDescription = if (r.paused) "Paused" else "Tap with each heartbeat" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val t = clock.millis()
                    val cur = run
                    if (cur.paused || cur.done) return@awaitEachGesture
                    a.lab(LabCmd.Act("tap:$t"))
                    taps++
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.size(96.dp)) {
                val rr = size.minDimension / 2
                val k = pulse.value
                drawCircle(c.accent, rr * (0.55f + 0.35f * k), style = Stroke(4.dp.toPx()))
                drawCircle(c.accent.copy(alpha = 0.25f + 0.5f * k), rr * 0.4f)
            }
            Gap(12)
            T(if (r.paused) "Paused" else "Tap with each beat", AirType.headline)
        }
    }
}

@Composable
private fun BeatLive(r: BeatTapRun) {
    if (r.paused) PausedLine(r.secs, "the round waits; your next tap starts a new gap.")
    TapPad(r)
    Gap(12)
    ArcTwo("${r.taps}" to "taps", aClock(r.total - r.secs) to "left")
    Gap(8)
    ProgressBar(r.secs / r.total.toFloat())
    Gap(8)
    Note("Your heart rate and how close you are stay hidden until the minute is up.")
}

@Composable
private fun BeatResult(r: BeatTapRun, info: InfoText) {
    if (r.stoppedEarly) { ToneLine("Stopped at ${aClock(r.secs)}: only full one-minute rounds are kept.", Tone.WATCH); return }
    if (!r.enough) { ToneLine("Only ${r.scores.size} tap gaps measured; 10 are needed for a result. Tap with every beat you feel, without long breaks.", Tone.WATCH); return }
    val gap = r.medianGap ?: return
    ArcTwo("$gap" to "ms, median gap", Fmt.pct(r.share ?: 0) to "within 10 %")
    Gap(8)
    ToneLine("Compared with ${(r.src ?: BeatSrc.BAND_BPM).words}.", Tone.NEUTRAL)
    if (r.smoothAt != null && r.src != BeatSrc.STRAP_RR) { Gap(4); Note("Your smoothing test (${labWhen(r.smoothAt)}) found the band smooths its number, so its interval is smoothed too.") }
    Gap(12)
    val heart = HeartMath.median(r.scores.map { it.heartMs.toDouble() })?.roundToInt()
    val tap = HeartMath.median(r.scores.map { it.tapMs.toDouble() })?.roundToInt()
    ValueRows(listOfNotNull(
        Triple("Tap gaps measured", null, "${r.scores.size}"),
        Triple("Left out", "under 0.3 s, over 2 s or no heart reading", "${r.unscored}"),
        tap?.let { Triple("Your tap gap", "median", "$it ms") },
        heart?.let { Triple("Your heart's interval", "median", "$it ms") },
    ))
    Gap(12)
    BeatChart(r)
    WorkedOut(info)
}

/** Each scored gap: your tap gap (solid) against your heart's interval (dashed), in the order you tapped. */
@Composable
private fun BeatChart(r: BeatTapRun) {
    val sc = r.scores
    if (sc.size < 2) return
    val labels = sc.map { aClock(it.atS) }
    val ticks = sc.indices.filter { i -> i == 0 || sc[i].atS / 15 != sc[i - 1].atS / 15 }.map { it to labels[it] }
    Panel {
        AirChart(
            ChartData(ChartKind.LINE, sc.map { it.tapMs.toDouble() }, labels, ticks, "ms", { "${it.roundToInt()} ms" },
                "Your tap gaps against your heart's interval, ${sc.size} gaps over the minute.", prev = sc.map { it.heartMs.toDouble() }),
            null, null, plot = 140.dp,
        )
        Gap(8)
        Note("Solid line: your tap gaps. Dashed line: your heart's interval (${(r.src ?: BeatSrc.BAND_BPM).short}).")
    }
}

// ---------------------------------------------------------------- X5 shadow-boxing rounds

private fun boxInfo(r: BoxRun?) = InfoText(
    what = "Box 60-second rounds holding the phone. Punches are counted from the phone's motion, with your peak heart rate and the drop in the 60 seconds after each round.",
    how = "A punch is a sharp push of the phone: the size of its acceleration with gravity taken out (the linear acceleration sensor, or the motion sensor minus its slow part) rising over 1.5 g after falling under 0.5 g, at least 0.3 s after the last punch. Any direction counts, since the grip decides which way the phone faces. " +
        "Each round is 60 s of work and 60 s of rest. The peak is your band's highest reading from the round's start to 15 s after its end; the drop is that peak minus the reading 60 s after the round ended. The kept numbers are the punches a round and the drop, each the average over the full rounds." +
        (r?.avgPunches?.let { " This run: ${Fmt.num(it, 1)} punches a round over ${r.full.size} rounds" + (r.avgDrop?.let { d -> ", a drop of ${Fmt.num(d, 1)} bpm" } ?: "") + "." } ?: ""),
    from = "Punches: this phone's motion sensor. Heart rate: your band, if linked (without it, punches only). Worked out on this phone.",
    good = "Counted by the phone, nothing more: compare your own rounds. A larger drop after similar rounds often comes with fitness; heat and sleep move it too.",
)

@Composable
fun BoxScreen(s: UiState) {
    val a = LocalActs.current
    val rounds = s.lab.prefs["x5.rounds"]?.toIntOrNull()?.takeIf { it in BoxMath.ROUNDS } ?: BoxMath.DEFAULT_ROUNDS
    val r = s.lab.run as? BoxRun
    val info = boxInfo(r?.takeIf { it.done })
    val linear = LabSensors.has(s, Sensor.TYPE_LINEAR_ACCELERATION)
    ArcadeFrame(
        ArcadeTests.BOX, s, info,
        startArg = { "$rounds" },
        quitNote = "Quit keeps the full rounds done so far.",
        intro = {
            Gap(12)
            T("Rounds", AirType.label, color = air.text2)
            ChoiceChips(BoxMath.ROUNDS.map { "$it rounds" }, BoxMath.ROUNDS.indexOf(rounds)) { i ->
                a.lab(LabCmd.Pref("x5.rounds", BoxMath.ROUNDS[i].takeIf { it != BoxMath.DEFAULT_ROUNDS }?.toString()))
            }
            Gap(8)
            Note("Hold the phone firmly in one hand and box. Each round is 60 seconds of work, then 60 seconds of rest in which your heart's drop is measured. A 5-second count starts it.")
            if (!(s.connected && s.bpm != null)) { Gap(4); Note("No live band reading now: punches only (the peak and the drop need the band).") }
            if (!linear) { Gap(4); Note("This phone has no linear acceleration sensor: the motion sensor is used with its slow part (gravity) taken out.") }
        },
        live = { run -> BoxLive(run as? BoxRun ?: BoxRun()) },
        result = { run -> BoxResult(run as? BoxRun ?: BoxRun(), info) },
        below = { ArcadeBests(listOf("Best average a round" to ArcadeKeys.PUNCHES, "Best average drop after a round" to ArcadeKeys.BOX_DROP), s) },
        history = listOf(ArcadeKeys.PUNCHES, ArcadeKeys.BOX_DROP),
    )
}

@Composable
private fun BoxRounds(rounds: List<BoxRound>) {
    if (rounds.isEmpty()) return
    ValueRows(rounds.map { r ->
        Triple("Round ${r.n}", listOfNotNull(r.peak?.let { "peak $it bpm" }, r.drop?.let { "drop $it bpm" }).joinToString(" · ").ifEmpty { null }, "${r.punches} punches")
    })
}

@Composable
private fun BoxLive(r: BoxRun) {
    if (r.paused) PausedLine(r.secs, "the round clock waits.")
    when (r.phase) {
        BoxPhase.READY -> {
            T("Get ready", AirType.titleL)
            Gap(4)
            ValueUnit("${r.left}", "s to round 1", AirType.numXL)
        }
        BoxPhase.WORK -> {
            T("Round ${r.round} of ${r.rounds}", AirType.titleL)
            Gap(8)
            ArcTwo("${r.punchesNow}" to "punches", aClock(r.left) to "left")
            Gap(8)
            ProgressBar((BoxMath.WORK_S - r.left) / BoxMath.WORK_S.toFloat())
            Gap(8)
            Note(r.bpm?.let { "Heart now: $it bpm (your band)." } ?: if (r.band) "No band reading in the last 5 seconds." else "No band reading: punches only.")
        }
        BoxPhase.REST -> {
            T("Rest after round ${r.round}", AirType.titleL)
            Gap(8)
            ArcTwo(aClock(r.left) to "rest left", (r.bpm?.toString() ?: "–") to "bpm now")
            Gap(8)
            ProgressBar((BoxMath.REST_S - r.left) / BoxMath.REST_S.toFloat())
            val cur = r.past.lastOrNull()
            val pk = cur?.peak
            if (pk != null && r.bpm != null) { Gap(8); ToneLine("Down ${max(0, pk - r.bpm)} bpm from the round's peak of $pk so far", Tone.NEUTRAL) }
        }
        BoxPhase.DONE -> {}
    }
    val full = r.past.filter { it.full }
    if (full.isNotEmpty()) { Gap(12); BoxRounds(full) }
}

@Composable
private fun BoxResult(r: BoxRun, info: InfoText) {
    val avg = r.avgPunches
    if (avg == null) { ToneLine("Stopped before a full round: nothing kept. A round is kept once its 60 seconds are done.", Tone.WATCH); return }
    ArcTwo(Fmt.num(avg, 1) to "punches a round", r.avgDrop?.let { Fmt.num(it, 1) to "bpm drop after a round" })
    Gap(8)
    ToneLine(if (r.full.size >= r.rounds) "${r.rounds} rounds of 60 s done." else "${r.full.size} of ${r.rounds} rounds done; the full rounds are kept.", Tone.NEUTRAL)
    if (!r.band) { Gap(4); Note("No band reading during the run: punches only.") }
    Gap(12)
    BoxRounds(r.full)
    Gap(12)
    BarsPanel(
        r.full.map { it.punches.toDouble() }, r.full.map { "Round ${it.n}" }, r.full.indices.map { it to "${r.full[it].n}" }, "punches",
        { "${it.roundToInt()} punches" }, "Punches in each of ${r.full.size} rounds.", "Punches in each round, counted by the phone.",
    )
    WorkedOut(info)
}

// ---------------------------------------------------------------- X6 plank and wall-sit holds

private fun holdInfo(r: HoldRun?) = InfoText(
    what = "Hold a plank or a wall sit with the phone lying on your back or thigh. The phone times the hold, notes sag or tilt, and shows how far your heart rises.",
    how = "The phone's gravity direction over the first steady second is the start, and the clock starts with that second. Sag is the turn forwards or backwards from the start and tilt the turn to one side, in degrees, with the phone along your spine or thigh. " +
        "Past 10 degrees for 2 seconds is a form note (a short buzz, with its time). The hold ends when the phone tips past 45 degrees for half a second, or on Stop. The heart rise is the band's highest reading in the hold minus its first one. Holds under 10 seconds are not kept." +
        (r?.takeIf { it.kept }?.let { " This hold: ${aClock(it.holdS)}, ${it.notes.size} form notes" + (it.rise?.let { x -> ", heart up $x bpm" } ?: "") + "." } ?: ""),
    from = "Angle and time: this phone's gravity sensor (or its motion sensor, smoothed). Heart rate: your band, if linked. Worked out on this phone.",
    good = "Counted by the phone, nothing more: a long hold with few form notes is the aim.",
)

@Composable
fun HoldScreen(s: UiState) {
    val a = LocalActs.current
    val move = HoldMove.of(s.lab.prefs["x6.move"])
    val r = s.lab.run as? HoldRun
    val shown = r?.move ?: move
    val info = holdInfo(r?.takeIf { it.done })
    val gravity = LabSensors.has(s, Sensor.TYPE_GRAVITY)
    ArcadeFrame(
        ArcadeTests.HOLDS, s, info,
        startArg = { move.id },
        pausable = false,
        intro = {
            Gap(12)
            Segmented(HoldMove.entries.map { it.word }, move.ordinal) { i -> a.lab(LabCmd.Pref("x6.move", HoldMove.entries[i].id.takeIf { i > 0 })) }
            Gap(8)
            Note("Lay the phone ${move.where}. Keep still for a moment: the clock starts after 1 steady second.")
            Gap(4)
            Note("Sag or tilt past 10 degrees for 2 seconds gives a form note (a short buzz). The hold ends when the phone tips past 45 degrees, or on Stop; a hold cannot pause.")
            if (!gravity) { Gap(4); Note("This phone has no gravity sensor: its motion sensor is used, smoothed, so the angle settles a little slower.") }
            if (!(s.connected && s.bpm != null)) { Gap(4); Note("No live band reading now: hold time only.") }
        },
        live = { run -> HoldLive(run as? HoldRun ?: HoldRun()) },
        result = { run -> HoldResult(run as? HoldRun ?: HoldRun(), info) },
        below = { ArcadeBests(listOf("Longest plank" to ArcadeKeys.PLANK, "Longest wall sit" to ArcadeKeys.WALL_SIT), s) },
        history = listOf(shown.key, shown.riseKey),
    )
}

/** One angle against its limit: a flat track, the ±10 degree span tinted, a dot at the angle (its number beside). */
@Composable
private fun AngleBar(label: String, deg: Double?) {
    val c = air
    val span = 30f
    val lim = HoldMath.LIMIT_DEG.toFloat()
    val v = aEased((deg ?: 0.0).toFloat().coerceIn(-span, span))
    val over = deg != null && abs(deg) > HoldMath.LIMIT_DEG
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        T(label, AirType.body, Modifier.weight(1f))
        T(deg?.let { d -> d.roundToInt().let { n -> if (n < 0) "−${-n}°" else "$n°" } + if (over) ", past the limit" else "" } ?: "–", AirType.bodyStrong)
    }
    Canvas(Modifier.fillMaxWidth().height(24.dp).clearAndSetSemantics { contentDescription = "$label ${deg?.roundToInt() ?: 0} degrees; the limit is 10" }) {
        val h = 12.dp.toPx()
        val top = (size.height - h) / 2
        fun x(d: Float) = size.width * ((d + span) / (2 * span))
        drawRoundRect(c.surface2, Offset(0f, top), Size(size.width, h), CornerRadius(h / 2))
        drawRect(c.goodC, Offset(x(-lim), top), Size(x(lim) - x(-lim), h))
        for (e in listOf(-lim, lim)) drawLine(c.good, Offset(x(e), 0f), Offset(x(e), size.height), 2.dp.toPx())
        drawLine(c.text2, Offset(x(0f), top), Offset(x(0f), top + h), 1.dp.toPx())
        if (deg != null) drawCircle(if (over) c.watch else c.text, 7.dp.toPx(), Offset(x(v), size.height / 2))
    }
}

@Composable
private fun FormNotes(notes: List<FormNote>) {
    if (notes.isEmpty()) return
    ValueRows(notes.map { Triple("Form note: ${it.kind.word.lowercase()}", "at ${aClock(it.atS)} of the hold", "${it.deg}°") })
}

@Composable
private fun HoldLive(r: HoldRun) {
    when (r.phase) {
        HoldPhase.SETTLE -> {
            T("Hold still", AirType.titleL)
            Gap(4)
            Note("${r.move.word}: the clock starts after 1 second with the phone steady on you.")
            Gap(8)
            ProgressBar((r.steadyS / HoldMath.STEADY_S).toFloat())
        }
        HoldPhase.HOLD, HoldPhase.DONE -> {
            T(r.move.word, AirType.titleL)
            Gap(4)
            ArcTwo(aClock(r.holdS) to "hold time", (r.bpm?.toString() ?: "–") to "bpm now")
            Gap(12)
            AngleBar("Sag", r.sag)
            Gap(8)
            AngleBar("Tilt", r.tilt)
            Gap(8)
            val sag = abs(r.sag ?: 0.0)
            val tilt = abs(r.tilt ?: 0.0)
            when {
                sag > HoldMath.LIMIT_DEG && sag >= tilt -> ToneLine("Sag ${sag.roundToInt()} degrees: back towards the start", Tone.WATCH)
                tilt > HoldMath.LIMIT_DEG -> ToneLine("Tilt ${tilt.roundToInt()} degrees: roll back flat", Tone.WATCH)
                else -> ToneLine("Form steady, within 10 degrees", Tone.GOOD)
            }
            if (r.startBpm != null && r.peakBpm != null) { Gap(8); Note("Heart: ${r.startBpm} bpm at the start, up to ${r.peakBpm} so far (your band).") }
            if (r.notes.isNotEmpty()) { Gap(12); FormNotes(r.notes) }
        }
    }
}

@Composable
private fun HoldResult(r: HoldRun, info: InfoText) {
    r.problem?.let { ToneLine(it, Tone.WATCH); return }
    if (!r.kept) { ToneLine("Held ${aClock(r.holdS)}: holds under 10 seconds are not kept.", Tone.WATCH); return }
    ArcTwo(aClock(r.holdS) to "hold time", r.rise?.let { "+$it" to "bpm heart rise" })
    Gap(8)
    ToneLine("${r.move.word}: ended when ${r.ended?.words ?: "you pressed Stop"}.", Tone.NEUTRAL)
    Gap(12)
    ValueRows(listOfNotNull(
        Triple("Form notes", "sag or tilt past 10 degrees for 2 s", "${r.notes.size}"),
        r.startBpm?.let { Triple("Heart at the start", "your band", Fmt.bpm(it)) },
        r.peakBpm?.let { Triple("Heart at its highest", "your band", Fmt.bpm(it)) },
    ))
    if (r.rise == null) { Gap(4); Note("Too few band readings in the hold: hold time only.") }
    if (r.notes.isNotEmpty()) { Gap(12); FormNotes(r.notes) }
    WorkedOut(info)
}

// ---------------------------------------------------------------- X7 skipping counter

private fun skipInfo(r: SkipRun?) = InfoText(
    what = "Skip with the phone in a pocket. It counts the jumps and works out jumps a minute and your heartbeats per 100 jumps, so you can see fitness change.",
    how = "A jump is a free fall (under 0.4 g for 50 ms) then a landing (over 1.6 g within a second), the phone's jump counter, at least 0.25 s apart. Jumps a minute = the gaps between jumps of 2 seconds or less, counted, ÷ their total time × 60, so pauses are left out. " +
        "Heartbeats per 100 jumps = the band's average heart rate while skipping (its readings inside those gaps of 2 seconds or less, so a pause's slower heart is left out) ÷ jumps a minute × 100 (beats a minute over jumps a minute is beats per jump). A session needs 30 jumps and 20 seconds of skipping; the heart number needs 10 band readings." +
        (r?.takeIf { it.enough }?.perMin?.let { pm -> " This session: ${Fmt.num(pm)} jumps a minute" + (r.per100?.let { ", ${Fmt.num(r.avgHr ?: 0.0)} bpm ÷ ${Fmt.num(pm, 1)} × 100 = ${Fmt.num(it)} heartbeats per 100 jumps" } ?: "") + "." } ?: ""),
    from = "Jumps: this phone's motion sensor. Heart rate: your band, if linked (without it, jumps only). Worked out on this phone.",
    good = "Fewer heartbeats per 100 jumps at a similar pace, over weeks, is the fitness line. Counted by the phone, nothing more.",
)

@Composable
fun SkipScreen(s: UiState) {
    val r = s.lab.run as? SkipRun
    val info = skipInfo(r?.takeIf { it.done })
    ArcadeFrame(
        ArcadeTests.SKIP, s, info,
        quitLabel = "End session",
        quitNote = "End session keeps it when it has 30 jumps and 20 seconds of skipping.",
        intro = {
            Gap(8)
            Note("Put the phone in a trouser pocket and skip at an even pace. Each landing is a jump; pauses over 2 seconds are left out. Pause, then End session, to finish.")
            Gap(4); Note("Turn the screen off: it goes on.") // round 7 C-161
            if (!(s.connected && s.bpm != null)) { Gap(4); Note("No live band reading now: jumps only (heartbeats per 100 jumps need the band).") }
        },
        live = { run -> SkipLive(run as? SkipRun ?: SkipRun()) },
        result = { run -> SkipResult(run as? SkipRun ?: SkipRun(), info) },
        below = { ArcadeBests(listOf("Most jumps a minute" to ArcadeKeys.SKIP_RATE, "Fewest heartbeats per 100 jumps" to ArcadeKeys.SKIP_BEATS), s) },
        history = listOf(ArcadeKeys.SKIP_RATE, ArcadeKeys.SKIP_BEATS),
    )
}

@Composable
private fun SkipLive(r: SkipRun) {
    if (r.paused) PausedLine(r.secs, "the clock waits; jumps are not counted.")
    ValueUnit("${r.jumps}", "jumps", AirType.numXL)
    Gap(8)
    ArcTwo((r.rateNow?.toString() ?: "–") to "jumps a minute, last 10 s", (r.bpm?.toString() ?: "–") to "bpm now")
    Gap(12)
    ValueRows(listOf(
        Triple("Time", "pauses left out", aClock(r.secs)),
        Triple("Skipping time", "gaps of 2 s or less", aClock((r.skipMs / 1000).toInt())),
    ))
    Gap(8)
    Note("Counted by the phone in your pocket.")
}

@Composable
private fun SkipResult(r: SkipRun, info: InfoText) {
    val skipS = (r.skipMs / 1000).toInt()
    if (!r.enough) { ToneLine("${r.jumps} jumps over ${aClock(skipS)} of skipping: a session needs 30 jumps and 20 seconds of skipping to be kept.", Tone.WATCH); return }
    val pm = r.perMin ?: return
    val per = r.per100
    ArcTwo(Fmt.num(pm) to "jumps a minute", per?.let { Fmt.num(it) to "heartbeats per 100 jumps" })
    Gap(8)
    if (per != null) ToneLine("${Fmt.num(r.avgHr ?: 0.0)} bpm average ÷ ${Fmt.num(pm, 1)} jumps a minute × 100 = ${Fmt.num(per)}", Tone.NEUTRAL)
    else Note("Too few band readings while skipping (10 needed): jumps only.")
    Gap(12)
    ValueRows(listOfNotNull(
        Triple("Jumps", "counted by the phone", "${r.jumps}"),
        Triple("Skipping time", "pauses over 2 s left out", aClock(skipS)),
        r.avgHr?.takeIf { per != null }?.let { Triple("Average heart rate", "${r.hrReads} band readings", Fmt.bpm(it)) },
    ))
    Gap(12)
    BarsPanel(
        r.blocks.map { it.toDouble() }, r.blocks.indices.map { "${aClock(it * SkipMath.BLOCK_S)}–${aClock((it + 1) * SkipMath.BLOCK_S)}" },
        r.blocks.indices.filter { (it * SkipMath.BLOCK_S) % 30 == 0 }.map { it to aClock(it * SkipMath.BLOCK_S) }, "jumps",
        { "${it.roundToInt()} jumps" }, "Jumps in each 10 seconds of the session.", "Jumps in each 10 seconds, counted by the phone.",
    )
    WorkedOut(info)
}
