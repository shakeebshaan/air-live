package app.small.airlive

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.4 game screens: K1 zone keeper, K2 the pursuer, K4 reaction test and K6 pulse surfer (each on the heart
 * test frame, with its personal best and history), K3 weekly challenges on Your week and K5 tilt guard on Your heart in
 * your day. CLEAR throughout (Inter, the air tokens, flat surfaces, zone tints); the PRO LOOK words: seconds in band,
 * streaks, the gap, personal best, never points or levels. Motion comes from the data (the needle, the gap, the line)
 * and stops in still renders and with the phone's animations off.
 */

val GAME_IDS = setOf("zonekeep", "pursuer", "reaction", "surfer")

/** "test:<game id>": a game's own screen. */
@Composable
fun GameScreen(id: String, s: UiState) = when (id) {
    "zonekeep" -> ZoneKeepScreen(s)
    "pursuer" -> PursuerScreen(s)
    "reaction" -> ReactionScreen(s)
    "surfer" -> SurferScreen(s)
    else -> DetailScreen(LabKinds.of(id)?.name ?: id, null) { EmptyBlock("This game is not in this build.") }
}

/** A game's personal best (the highest kept value, or the lowest where lower is better). */
fun gameBest(key: String, s: UiState): LabResult? = GameKeys.best(key, s.lab.results)

// ---------------------------------------------------------------- shared pieces

private fun gSecs(n: Int): String = TrackMath.clock(n.toLong())

/** The personal best of [key], and how the run just kept compares (one row when it is the best). */
@Composable
private fun PersonalBest(key: String, s: UiState) {
    val best = gameBest(key, s) ?: return
    val just = s.lab.justKept.firstOrNull { it.key == key }
    val justIsBest = just != null && (just.t == best.t || GameKeys.isNewBest(just, s.lab.results))
    val sub = when {
        !justIsBest -> labWhen(best.t)
        GameKeys.isNewBest(just!!, s.lab.results) -> "This run: a new personal best"
        else -> "This run: your first kept run"
    }
    Spacer(Modifier.height(24.dp))
    Section("Personal best") {
        RowGroup {
            ListRow(bestTitle(key), sub, Icons.Rounded.CheckCircle, value = labValue(best))
            if (just != null && !justIsBest) {
                Divider(56.dp)
                ListRow("This run", gapToBest(just, best), value = labValue(just))
            }
        }
    }
}

/** P-14 (critic round 1): what was best, as the row's title. */
internal fun bestTitle(key: String): String = when (key) {
    GameKeys.PURSUER -> "Longest held off"
    GameKeys.REACTION -> "Fastest median reaction"
    GameKeys.SURFER -> "Smoothest run"
    GameKeys.ZONE -> "Most seconds in band"
    else -> "Personal best"
}

private fun gapToBest(r: LabResult, best: LabResult): String {
    val d = r.value - best.value
    if (kotlin.math.abs(d) < 0.5) return "Equal to your best"
    val unit = LabMetrics.byKey[r.key]?.unit.orEmpty()
    val u = if (unit.isEmpty()) "" else " $unit"
    val how = when { r.key in GameKeys.LOWER_BETTER -> "slower than"; unit.isEmpty() -> "below"; else -> "short of" }
    return "${Fmt.num(kotlin.math.abs(d))}$u $how your best"
}

/** A number between − and + (wraps under the words at large text). */
@Composable
private fun GameStep(title: String, sub: String?, value: String, minus: () -> Unit, plus: () -> Unit) {
    val stacked = LocalDensity.current.fontScale > 1.3f
    val stepper: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconTarget(Icons.Rounded.Remove, "Less: $title", air.accent, minus)
            T(value, AirType.bodyStrong, Modifier.widthIn(min = 96.dp), align = TextAlign.Center)
            IconTarget(Icons.Rounded.Add, "More: $title", air.accent, plus)
        }
    }
    if (!stacked) ListRow(title, sub, trailing = { stepper() })
    else Column(Modifier.fillMaxWidth()) {
        ListRow(title, sub)
        Row(Modifier.fillMaxWidth().padding(end = 8.dp), horizontalArrangement = Arrangement.End) { stepper() }
    }
}

/** Big value + its words, side by side with a second one (stacks at large text). */
@Composable
private fun TwoValues(a: Pair<String, String>, b: Pair<String, String>?) {
    if (LocalDensity.current.fontScale > 1.3f || b == null) {
        ValueUnit(a.first, a.second, AirType.numL)
        b?.let { ValueUnit(it.first, it.second, AirType.titleL) }
        return
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        ValueUnit(a.first, a.second, AirType.numL, Modifier.weight(1f))
        ValueUnit(b.first, b.second, AirType.titleL)
    }
}

/** The "now" readout, animated to its value unless renders or the phone's animations say still. */
@Composable
private fun eased(target: Float): Float {
    val still = LocalStill.current
    val v by animateFloatAsState(target, tween(Motion.MEDIUM, easing = Motion.standard), label = "game")
    return if (still) target else v
}

/**
 * The wall clock for a live game part, each frame while it shows (renders: the fixed clock). C-23: returned as state, so
 * only a draw lambda or a derivedStateOf reads it each frame; the part itself recomposes only when what it shows changes.
 */
@Composable
private fun frameClock(key: Any): androidx.compose.runtime.LongState {
    val still = LocalStill.current
    val clock = LocalClock.current
    val ms = remember(key, still) { mutableLongStateOf(clock.millis()) }
    if (!still) LaunchedEffect(key) { while (true) withFrameMillis { ms.longValue = clock.millis() } }
    return ms
}

/** Text on a canvas in a CLEAR style. */
@Composable
private fun canvasStyle(color: Color): TextStyle = AirType.secondary.copy(color = color)

// ---------------------------------------------------------------- K1 zone keeper

private fun zoneOfLabel(label: String): Int = label.removePrefix("Zone ").take(1).toIntOrNull()?.coerceIn(1, 5) ?: 2

/** Round 6 C-150: where the zones come from, as the zones in use work them out (never "220 − age" beside a measured maximum). */
internal object ZoneSource {
    fun words(z: Zones?): String = when {
        z?.threshold != null -> "your threshold heart rate, your resting heart rate"
        z?.realMax != null -> "your measured maximum, your resting heart rate"
        else -> "220 − age, your resting heart rate"
    }
}

private fun zoneInfo(r: ZoneKeepRun?, z: Zones?) = InfoText(
    what = "Hold your heart inside a band for 5 minutes. Every second inside counts; a streak is seconds in a row inside. A game that teaches pacing.",
    how = "Your band's heart rate is taken a second at a time (gaps up to 3 seconds are filled on the straight line between readings). " +
        "A second counts when it is inside the band. Zone bands come from your zones (" + ZoneSource.words(z) + "); the harder bands are 5 or 3 bpm either side of the zone's middle. " +
        "Only full 5-minute runs with at least 4 minutes of readings are kept." +
        (r?.let { " This run: ${it.secsIn} of ${it.total} s inside ${it.band.words()}, longest streak ${gSecs(it.longest)}." } ?: ""),
    from = "Heart rate: your band, live. Seconds and streaks: worked out on this phone.",
    good = "Ease off as you near the top of the band and pick up near the bottom: small changes early hold it best.",
)

@Composable
fun ZoneKeepScreen(s: UiState) {
    val a = LocalActs.current
    val p = s.lab.prefs
    val z = s.zones
    val zone = if (p["zonekeep.zone"] == "3") 3 else 2
    val width = p["zonekeep.width"]?.toIntOrNull()?.takeIf { it == 5 || it == 3 } ?: 0
    val band = z?.let { KeepBand.of(it, zone, width) }
    val r = s.lab.run as? ZoneKeepRun
    val info = zoneInfo(r?.takeIf { it.done }, z)
    LabFrame(
        "zonekeep", s, info,
        blocked = if (band == null) "Zones need your age and a resting heart rate (Settings > Your body and goals)." else null,
        startArg = { band?.arg() ?: "" },
        intro = {
            Spacer(Modifier.height(12.dp))
            T("Band", AirType.label, color = air.text2)
            ChoiceChips(listOf("Zone 2", "Zone 3"), if (zone == 3) 1 else 0) { a.lab(LabCmd.Pref("zonekeep.zone", if (it == 1) "3" else null)) }
            Spacer(Modifier.height(8.dp))
            T("Width", AirType.label, color = air.text2)
            Spacer(Modifier.height(4.dp))
            Segmented(listOf("Full zone", "±5 bpm", "±3 bpm"), listOf(0, 5, 3).indexOf(width)) { a.lab(LabCmd.Pref("zonekeep.width", listOf(null, "5", "3")[it])) }
            band?.let { b ->
                Spacer(Modifier.height(8.dp))
                Note("${b.label}: ${b.words()}. With Settings > Vibrate on, the phone buzzes twice when you leave the band and once when you are back.")
            }
        },
        live = { run -> ZoneKeepLive(run as? ZoneKeepRun ?: ZoneKeepRun()) },
        result = { run -> ZoneKeepResult(run as? ZoneKeepRun ?: ZoneKeepRun(), s, info, width) },
        below = { PersonalBest(GameKeys.ZONE, s) },
    )
}

/** Where the heart is against the band: a scale with the band as a flat zone tint and a needle at the live bpm. */
@Composable
private fun BandGauge(band: KeepBand, bpm: Int?, zone: Int) {
    val c = air
    val tm = rememberTextMeasurer()
    val lo = band.lo - 25f
    val hi = band.hi + 25f
    val needle = eased(((bpm ?: band.lo) - lo) / (hi - lo))
    val st = canvasStyle(c.text2)
    val talk = bpm?.let { "Heart $it bpm, band ${band.words()}" } ?: "No reading from the band"
    Canvas(Modifier.fillMaxWidth().height(72.dp).clearAndSetSemantics { contentDescription = talk }) {
        val top = 8.dp.toPx(); val h = 28.dp.toPx()
        fun x(v: Float) = size.width * ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
        drawRoundRect(c.surface2, Offset(0f, top), Size(size.width, h), CornerRadius(8.dp.toPx()))
        val bx0 = x(band.lo.toFloat()); val bx1 = x(band.hi.toFloat())
        drawRect(c.z[zone - 1].copy(alpha = 0.28f), Offset(bx0, top), Size(bx1 - bx0, h))
        drawLine(c.z[zone - 1], Offset(bx0, top), Offset(bx0, top + h), 2.dp.toPx())
        drawLine(c.z[zone - 1], Offset(bx1, top), Offset(bx1, top + h), 2.dp.toPx())
        val lt = tm.measure("${band.lo}", st); val ht = tm.measure("${band.hi}", st)
        drawText(lt, topLeft = Offset((bx0 - lt.size.width / 2f).coerceAtLeast(0f), top + h + 4.dp.toPx()))
        drawText(ht, topLeft = Offset((bx1 - ht.size.width / 2f).coerceAtMost(size.width - ht.size.width), top + h + 4.dp.toPx()))
        if (bpm != null) {
            val nx = size.width * needle.coerceIn(0f, 1f)
            drawLine(c.text, Offset(nx, top - 6.dp.toPx()), Offset(nx, top + h + 2.dp.toPx()), 3.dp.toPx(), cap = StrokeCap.Round)
        }
    }
}

/** Seconds before the newest point, for a live last-minute chart. */
private fun gAgo(n: Int): String = if (n == 0) "now" else "$n s ago"

/**
 * A one-value-a-second line (gaps stay gaps) with the band shaded as the usual band: CLEAR chart anatomy.
 * [live] = a moving last-minute window, labelled back from "now"; otherwise from the run's start.
 */
@Composable
private fun SecondsChart(trace: List<Int?>, summary: String, band: Pair<Double, Double>? = null, bandLabel: String? = null, yMin: Double? = null, yMax: Double? = null, live: Boolean = false) {
    if (trace.count { it != null } < 2) { Note("The line draws as the band's readings come in."); return }
    val n = trace.size
    val step = when { live -> 20; n <= 90 -> 30; n <= 360 -> 60; else -> 120 }
    val labels = if (live) trace.indices.map { gAgo(n - 1 - it) } else trace.indices.map { gSecs(it) }
    val ticks = if (live) trace.indices.filter { (n - 1 - it) % step == 0 }.map { it to labels[it] }
                else (0 until n step step).map { it to labels[it] }
    Panel {
        AirChart(
            ChartData(ChartKind.LINE, trace.map { it?.toDouble() }, labels, ticks, "bpm", { Fmt.bpm(it) }, summary,
                usual = band, usualLabel = bandLabel, yMin = yMin, yMax = yMax),
            null, null, plot = 140.dp,
        )
    }
}

@Composable
private fun ZoneKeepLive(r: ZoneKeepRun) {
    val zone = zoneOfLabel(r.band.label)
    BandGauge(r.band, r.bpm, zone)
    Spacer(Modifier.height(4.dp))
    when (r.now) {
        KeepNow.IN -> ToneLine("In the band", Tone.GOOD)
        KeepNow.ABOVE -> ToneLine("Above the band by ${(r.bpm ?: 0) - r.band.hi} bpm: ease off", Tone.WATCH)
        KeepNow.BELOW -> ToneLine("Below the band by ${r.band.lo - (r.bpm ?: 0)} bpm: pick up", Tone.WATCH)
        KeepNow.NONE -> ToneLine("No reading from the band in the last 10 seconds", Tone.WATCH)
    }
    Spacer(Modifier.height(12.dp))
    TwoValues("${r.secsIn}" to "of ${r.total} s in band", (r.bpm?.let { "$it" } ?: "–") to "bpm now")
    Spacer(Modifier.height(8.dp))
    ProgressBar(r.secs / r.total.toFloat())
    Spacer(Modifier.height(12.dp))
    ValueRows(listOf(
        Triple("Current streak", null, gSecs(r.streak)),
        Triple("Longest streak", null, gSecs(r.longest)),
        Triple("Time left", null, gSecs((r.total - r.secs).coerceAtLeast(0))),
    ))
    Spacer(Modifier.height(12.dp))
    SecondsChart(r.last60, "The last minute of your heart rate against the band ${r.band.words()}.", r.band.lo.toDouble() to r.band.hi.toDouble(), r.band.label, live = true)
}

@Composable
private fun ZoneKeepResult(r: ZoneKeepRun, s: UiState, info: InfoText, width: Int) {
    if (r.stoppedEarly) { ToneLine("Stopped at ${gSecs(r.secs)}: only full 5-minute runs are kept.", Tone.WATCH); return }
    if (r.withReading < ZoneKeepTest.MIN_READ) { ToneLine("Too few readings to keep this run (${r.withReading} seconds with a reading; 240 needed). Keep the band linked and try again.", Tone.WATCH); return }
    TwoValues("${r.secsIn}" to "of ${r.total} s in band", Share.pct(r.secsIn.toDouble(), r.total.toDouble()) to "of the run")
    Spacer(Modifier.height(8.dp))
    val next = ZoneKeepTest.nextWidth(width)
    if (r.secsIn >= ZoneKeepTest.NEXT_AT && next != null) ToneLine("Held for ${gSecs(r.secsIn)}: ready for the ±$next bpm band.", Tone.GOOD)
    else if (r.secsIn >= ZoneKeepTest.NEXT_AT) ToneLine("Held for ${gSecs(r.secsIn)} in the narrowest band.", Tone.GOOD)
    Spacer(Modifier.height(12.dp))
    ValueRows(listOf(
        Triple("Band", r.band.label, r.band.words()),
        Triple("Longest streak", null, gSecs(r.longest)),
        Triple("Seconds with a reading", null, "${r.withReading} of ${r.total}"),
    ))
    Spacer(Modifier.height(12.dp))
    SecondsChart(r.trace, "Your heart rate over the 5 minutes against the band ${r.band.words()}.", r.band.lo.toDouble() to r.band.hi.toDouble(), r.band.label)
    WorkedOut(info)
}

// ---------------------------------------------------------------- K2 the pursuer

private fun pursuerInfo(r: PursuerRun?) = InfoText(
    what = "A chase in sound. A marker starts 50 m behind you and moves at your target. Under your target pace or cadence it closes in, with a low drone growing louder; over it, the marker drops back.",
    how = "Every second, the gap changes by your speed minus the marker's speed. Your speed: GPS distance over the last 15 seconds (pace), or steps a minute × 0.75 m a step from the phone's step sensor (cadence). " +
        "The marker waits 10 seconds at the start and never drops more than 100 m behind. The kept number is the time until it closes the gap, or until you stop." +
        (r?.let { " This run: ${gSecs(it.held)}${if (it.caughtAt != null) " until the gap closed" else ", stopped with a ${it.gapM.roundToInt()} m gap"}." } ?: ""),
    from = "Pace: this phone's GPS. Cadence: this phone's step sensor. The drone: made on this phone. Worked out on this phone.",
    good = "Set the target a little faster than your easy pace; holding the gap steady is the skill.",
)

@Composable
fun PursuerScreen(s: UiState) {
    val a = LocalActs.current
    val p = s.lab.prefs
    val cadence = p["pursuer.mode"] == "cadence"
    val pace = p["pursuer.pace"]?.toIntOrNull()?.coerceIn(150, 1200) ?: 360
    val spm = p["pursuer.spm"]?.toIntOrNull()?.coerceIn(60, 220) ?: 165
    val target = if (cadence) ChaseTarget(ChaseMode.CADENCE, spm) else ChaseTarget(ChaseMode.PACE, pace)
    val missing = if (cadence) needs("sensors", s) else needs("record", s)?.takeIf { it == Perm.LOCATION }
    val r = s.lab.run as? PursuerRun
    val info = pursuerInfo(r?.takeIf { it.done })
    LabFrame(
        "pursuer", s, info,
        blocked = missing?.let { if (cadence) "Cadence needs the phone's step sensor: turn on Physical activity above." else "Pace needs this phone's location: turn it on above." },
        startArg = { target.arg() },
        intro = {
            Spacer(Modifier.height(12.dp))
            Segmented(listOf("Pace", "Cadence"), if (cadence) 1 else 0) { a.lab(LabCmd.Pref("pursuer.mode", if (it == 1) "cadence" else null)) }
            Spacer(Modifier.height(8.dp))
            RowGroup {
                if (!cadence) GameStep("Target pace", "GPS, outdoors", Fmt.pace(pace.toDouble()),
                    { a.lab(LabCmd.Pref("pursuer.pace", (pace + 5).coerceIn(150, 1200).toString())) },
                    { a.lab(LabCmd.Pref("pursuer.pace", (pace - 5).coerceIn(150, 1200).toString())) })
                else GameStep("Target cadence", "steps a minute, phone in a pocket", "$spm",
                    { a.lab(LabCmd.Pref("pursuer.spm", (spm - 5).coerceIn(60, 220).toString())) },
                    { a.lab(LabCmd.Pref("pursuer.spm", (spm + 5).coerceIn(60, 220).toString())) })
                Divider()
                SwitchRow("Drone sound", "A low tone that comes closer as the marker does, at media volume", p[PursuerTest.PREF_SOUND] != "0") {
                    a.lab(LabCmd.Pref(PursuerTest.PREF_SOUND, if (it) null else "0"))
                }
            }
            missing?.let { Spacer(Modifier.height(8.dp)); NeedsBlock(it) }
            Spacer(Modifier.height(8.dp))
            Note("The marker starts 50 m behind and waits 10 seconds. It runs with the screen off; Stop is in the notification.")
        },
        live = { run -> PursuerLive(run as? PursuerRun ?: PursuerRun()) },
        result = { run -> PursuerResult(run as? PursuerRun ?: PursuerRun(), info) },
        below = { PersonalBest(GameKeys.PURSUER, s) },
    )
}

/** The chase as a flat track: you at the right, the marker behind by the gap (0 to 100 m). */
@Composable
private fun ChaseTrack(r: PursuerRun) {
    val c = air
    val tm = rememberTextMeasurer()
    val gap = eased(r.gapM.toFloat())
    val st = canvasStyle(c.text2)
    val near = r.gapM < 15
    Canvas(Modifier.fillMaxWidth().height(84.dp).clearAndSetSemantics { contentDescription = "The marker is ${r.gapM.roundToInt()} metres behind you" }) {
        val y = 30.dp.toPx(); val h = 8.dp.toPx()
        drawRoundRect(c.surface2, Offset(0f, y - h / 2), Size(size.width, h), CornerRadius(h / 2))
        val pad = 14.dp.toPx()
        val w = size.width - 2 * pad
        val you = size.width - pad
        val mk = you - w * (gap / PursuerTest.MAX_GAP.toFloat()).coerceIn(0f, 1f)
        drawRect((if (near) c.watch else c.accent).copy(alpha = 0.35f), Offset(mk, y - h / 2), Size(you - mk, h))
        // the marker: a hollow ring; you: a filled dot (shape tells them apart, not colour)
        drawCircle(if (near) c.watch else c.text2, 9.dp.toPx(), Offset(mk, y), style = Stroke(3.dp.toPx()))
        drawCircle(c.accent, 10.dp.toPx(), Offset(you, y))
        for (m in listOf(0, 50, 100)) {
            val t = tm.measure(if (m == 0) "You" else "$m m", st)
            val x = you - w * (m / 100f)
            drawText(t, topLeft = Offset((x - t.size.width / 2f).coerceIn(0f, size.width - t.size.width), y + 16.dp.toPx()))
        }
    }
}

@Composable
private fun PursuerLive(r: PursuerRun) {
    val a = LocalActs.current
    ChaseTrack(r)
    when {
        r.waitingGps -> ToneLine("Waiting for GPS${r.accM?.let { " (±${it.roundToInt()} m)" } ?: ""}: the marker waits too.", Tone.NEUTRAL)
        r.grace > 0 -> ToneLine("The marker moves in ${r.grace} s.", Tone.NEUTRAL)
        r.gapM < 15 -> ToneLine("Closing: ${r.gapM.roundToInt()} m behind.", Tone.WATCH)
        else -> {
            val diff = (r.speed ?: 0.0) - r.target.speed()
            ToneLine(if (diff >= 0) "Pulling away" else "It is gaining", if (diff >= 0) Tone.GOOD else Tone.WATCH)
        }
    }
    Spacer(Modifier.height(12.dp))
    val yours = if (r.target.mode == ChaseMode.PACE) r.speed?.takeIf { it > 0.3 }?.let { Fmt.pace(1000 / it) } ?: "–" else r.spm?.let { "$it" } ?: "–"
    TwoValues("${r.gapM.roundToInt()}" to "m gap", yours to if (r.target.mode == ChaseMode.PACE) "your pace" else "steps a minute")
    Spacer(Modifier.height(12.dp))
    ValueRows(listOf(
        Triple("Target", null, r.target.words()),
        Triple("Held off for", null, gSecs(r.secs)),
    ))
    Spacer(Modifier.height(12.dp))
    TonalButton(if (r.sound) "Drone sound off" else "Drone sound on") { a.lab(LabCmd.Act("sound")) }
    if (r.gapTrace.size >= 2) {
        Spacer(Modifier.height(12.dp))
        GapChart(r.gapTrace, r.gapFrom)
    }
}

/** The gap a second at a time, labelled with the run's clock from second [from]. */
@Composable
private fun GapChart(trace: List<Double>, from: Int) {
    val n = trace.size
    val step = when { n <= 90 -> 30; else -> 60 }
    val labels = trace.indices.map { gSecs(from + it) }
    val ticks = trace.indices.filter { (from + it) % step == 0 }.map { it to labels[it] }
    Panel {
        AirChart(
            ChartData(ChartKind.LINE, trace, labels, ticks, "m",
                { "${it.roundToInt()} m" }, "The gap to the marker from ${labels.first()} to ${labels.last()} of the run.", yMin = 0.0, yMax = PursuerTest.MAX_GAP),
            null, null, plot = 120.dp,
        )
    }
}

@Composable
private fun PursuerResult(r: PursuerRun, info: InfoText) {
    if (r.held < PursuerTest.MIN_S) { ToneLine("Under a minute: runs of a minute or more are kept.", Tone.WATCH); return }
    if (r.caughtAt != null) {
        TwoValues(gSecs(r.held) to "held off", null)
        Spacer(Modifier.height(8.dp))
        ToneLine("Then the marker closed the gap.", Tone.NEUTRAL)
    } else {
        TwoValues(gSecs(r.held) to "held off", "${r.gapM.roundToInt()} m" to "gap at the end")
        Spacer(Modifier.height(8.dp))
        ToneLine("You stopped with the marker ${r.gapM.roundToInt()} m behind.", Tone.GOOD)
    }
    Spacer(Modifier.height(12.dp))
    ValueRows(listOf(Triple("Target", null, r.target.words())))
    if (r.gapTrace.size >= 2) { Spacer(Modifier.height(12.dp)); GapChart(r.gapTrace, r.gapFrom) }
    WorkedOut(info)
}

// ---------------------------------------------------------------- K4 reaction test

private fun reactionInfo(r: ReactionRun?) = InfoText(
    what = "One minute: tap the panel each time it changes. The panel changes shape, colour and word at random, every 1.5 to 4 seconds.",
    how = "Each reaction is the time from the frame the change was drawn to your touch. Faster than 0.1 s counts as a guess (early); slower than 1.5 s as missed. " +
        "The kept number is the median of your reactions (5 or more needed); it includes the screen's own delay, so compare tries on the same phone." +
        (r?.median?.let { " This try: median $it ms from ${r.hits.size} taps." } ?: ""),
    from = "Your taps: this phone's screen. Last night's sleep and this morning's resting heart rate: your band, kept with each try.",
    good = "A trend of your own, not a health measure.",
)

@Composable
fun ReactionScreen(s: UiState) {
    val r = s.lab.run as? ReactionRun
    val info = reactionInfo(r?.takeIf { it.done })
    LabFrame(
        "reaction", s, info,
        intro = {
            Spacer(Modifier.height(8.dp))
            Note("Hold the phone as you usually do and tap only when the panel shows Tap. A tap while it says Wait puts the next change off.")
            val ctx = listOfNotNull(s.history?.sleepMin?.let { "last night ${Fmt.dur(it)} asleep" }, s.history?.restingHr?.let { "resting ${Fmt.bpm(it)} this morning" })
            if (ctx.isNotEmpty()) { Spacer(Modifier.height(4.dp)); Note("Kept with this try: ${ctx.joinToString(", ")} (your band).") }
        },
        live = { run -> ReactionLive(run as? ReactionRun ?: ReactionRun()) },
        result = { run -> ReactionResult(run as? ReactionRun ?: ReactionRun(), s, info) },
        below = {
            PersonalBest(GameKeys.REACTION, s)
            ReactionScatter(s)
        },
    )
}

/** The pad: Wait (a hollow ring on the plain surface) or Tap (a filled square on the accent): never colour alone. */
@Composable
private fun ReactionPad(r: ReactionRun) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val c = air
    val nowS = frameClock(r.t0)
    val changed by remember(r.nextAt) { androidx.compose.runtime.derivedStateOf { r.nextAt in 1..nowS.longValue } }
    // [0] = the change on show, [1] = the frame it was first drawn in (not state: it only times the taps)
    val mark = remember { longArrayOf(0L, 0L) }
    if (changed && mark[0] != r.nextAt) { mark[0] = r.nextAt; mark[1] = nowS.longValue }
    val run by rememberUpdatedState(r)
    val isOn by rememberUpdatedState(changed)
    Box(
        Modifier.fillMaxWidth().height(280.dp).clip(Radius.card).background(if (changed) c.accent else c.surface2)
            .semantics { role = Role.Button; contentDescription = if (changed) "Tap now" else "Wait" }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val t = clock.millis()
                    val cur = run
                    if (cur.done) return@awaitEachGesture
                    if (isOn && mark[0] == cur.nextAt) a.lab(LabCmd.Act(ReactionTest.hit(t - mark[1], t)))
                    else a.lab(LabCmd.Act(ReactionTest.early(t)))
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Canvas(Modifier.size(72.dp)) {
                if (changed) drawRoundRect(c.onAccent, Offset(8.dp.toPx(), 8.dp.toPx()), Size(size.width - 16.dp.toPx(), size.height - 16.dp.toPx()), CornerRadius(8.dp.toPx()))
                else drawCircle(c.text2, size.minDimension / 2 - 4.dp.toPx(), style = Stroke(4.dp.toPx()))
            }
            Spacer(Modifier.height(12.dp))
            T(if (changed) "Tap" else "Wait", AirType.headline, color = if (changed) c.onAccent else c.text)
        }
    }
}

@Composable
private fun ReactionLive(r: ReactionRun) {
    ReactionPad(r)
    Spacer(Modifier.height(12.dp))
    TwoValues((r.hits.lastOrNull()?.let { "$it" } ?: "–") to "ms, last tap", gSecs((r.total - r.secs).coerceAtLeast(0)) to "left")
    Spacer(Modifier.height(8.dp))
    ProgressBar(r.secs / r.total.toFloat())
    Spacer(Modifier.height(12.dp))
    ValueRows(listOf(
        Triple("Taps", null, "${r.hits.size}"),
        Triple("Early", "before the change", "${r.early}"),
        Triple("Missed", "no tap within 1.5 s", "${r.missed}"),
    ))
}

@Composable
private fun ReactionResult(r: ReactionRun, s: UiState, info: InfoText) {
    val m = r.median
    if (m == null || r.hits.size < ReactionTest.MIN_HITS) {
        ToneLine(if (r.secs < r.total) "Stopped before the minute: nothing kept." else "Only ${r.hits.size} taps counted; 5 are needed for a result.", Tone.WATCH)
        return
    }
    TwoValues("$m" to "ms, median", "${r.hits.size}" to "taps")
    Spacer(Modifier.height(8.dp))
    val usual = HeartMath.usual(s.lab.results, GameKeys.REACTION, s.lab.justKept.firstOrNull { it.key == GameKeys.REACTION }?.t)
    if (usual == null) Note("Your usual shows after 3 tries.")
    else {
        val d = m - usual
        when {
            kotlin.math.abs(d) < 15 -> ToneLine("About your usual (${usual.roundToInt()} ms)", Tone.NEUTRAL)
            d < 0 -> ToneLine("${(-d).roundToInt()} ms faster than your usual (${usual.roundToInt()} ms)", Tone.GOOD)
            else -> ToneLine("${d.roundToInt()} ms slower than your usual (${usual.roundToInt()} ms)", Tone.WATCH)
        }
    }
    Spacer(Modifier.height(12.dp))
    ValueRows(listOfNotNull(
        Triple("Fastest", null, "${r.hits.min()} ms"),
        Triple("Slowest counted", null, "${r.hits.max()} ms"),
        Triple("Early / missed", null, "${r.early} / ${r.missed}"),
        r.sleepMin?.let { Triple("Last night", "asleep, your band", Fmt.dur(it)) },
        r.restHr?.let { Triple("Resting heart rate", "this morning, your band", Fmt.bpm(it)) },
    ))
    WorkedOut(info)
}

/** Reaction against hours asleep for the newest 14 tries that have last night's sleep (shown from 5). */
@Composable
private fun ReactionScatter(s: UiState) {
    val pts = ReactionTest.scatter(s.lab.results)
    Spacer(Modifier.height(24.dp))
    Section("Against your sleep") {
        if (pts.size < 5) { EmptyBlock("Shows once 5 tries have last night's sleep from your band (${pts.size} so far)."); return@Section }
        val c = air
        val tm = rememberTextMeasurer()
        val st = canvasStyle(c.text2)
        val xs = pts.map { it.first }; val ys = pts.map { it.second }
        val x0 = floor1(xs.min() - 0.5); val x1 = ceil1(xs.max() + 0.5)
        val ticksY = niceTicks(ys.min() - 20, ys.max() + 20, 4)
        val y0 = ticksY.first(); val y1 = ticksY.last()
        Panel {
            T("ms", AirType.secondary, color = air.text2)
            Spacer(Modifier.height(4.dp))
            val big = LocalDensity.current.fontScale > 1.3f
            Canvas(Modifier.fillMaxWidth().height(if (big) 240.dp else 180.dp).clearAndSetSemantics {
                contentDescription = "${pts.size} tries: reaction time against hours asleep the night before, from ${xs.min().fmtH()} to ${xs.max().fmtH()} hours."
            }) {
                // margins from the measured labels, so large text never runs into the plot or the "ms" above it
                val yl = ticksY.map { tm.measure("${it.roundToInt()}", st) }
                val hourLabels = generateSequence(kotlin.math.ceil(x0)) { it + 1.0 }.takeWhile { it <= x1 }.toList()
                val xl = hourLabels.map { tm.measure("${it.roundToInt()} h", st) }
                val gap = 6.dp.toPx()
                val left = max(44.dp.toPx(), yl.maxOf { it.size.width } + gap)
                val top = max(12.dp.toPx(), yl.first().size.height / 2f + 2.dp.toPx())
                val bottom = xl.maxOfOrNull { it.size.height }?.let { it + 6.dp.toPx() } ?: 24.dp.toPx()
                val w = size.width - left; val h = size.height - bottom
                fun px(x: Double) = left + w * ((x - x0) / (x1 - x0)).toFloat()
                fun py(y: Double) = top + (h - top) * (1 - ((y - y0) / (y1 - y0)).toFloat())
                ticksY.forEachIndexed { k, t ->
                    drawLine(c.grid, Offset(left, py(t)), Offset(size.width, py(t)), 1.dp.toPx())
                    drawText(yl[k], topLeft = Offset(left - yl[k].size.width - gap, py(t) - yl[k].size.height / 2f))
                }
                // every hour that fits: skip labels that would touch the one before
                var lastEnd = Float.NEGATIVE_INFINITY
                hourLabels.forEachIndexed { k, hx ->
                    val lt = xl[k]
                    val x = (px(hx) - lt.size.width / 2f).coerceIn(left, size.width - lt.size.width)
                    if (x >= lastEnd + 2 * gap) { drawText(lt, topLeft = Offset(x, h + 4.dp.toPx())); lastEnd = x + lt.size.width }
                }
                pts.forEachIndexed { i, (x, y) ->
                    val newest = i == pts.lastIndex
                    drawCircle(if (newest) c.accent else c.series, if (newest) 6.dp.toPx() else 4.dp.toPx(), Offset(px(x), py(y)))
                }
            }
            Spacer(Modifier.height(4.dp))
            Note("Each dot is a try: across, hours asleep the night before (your band); up, the median reaction. The newest is larger.")
        }
    }
}

private fun floor1(v: Double) = kotlin.math.floor(v)
private fun ceil1(v: Double) = kotlin.math.ceil(v)
private fun Double.fmtH() = Fmt.num(this, 1)

// ---------------------------------------------------------------- K6 pulse surfer

private fun surferInfo(r: SurferRun?) = InfoText(
    what = "Two minutes of slow breathing while your live heart rate draws the line. Calm breathing smooths its waves; the smoother the line, the higher the number.",
    how = "The line is your band's heart rate a second at a time. Its bend at each second is |next − 2 × this + previous|; the average bend over the run gives the smoothness: " +
        "100 × (1 − bend ÷ 3), so a bend of 3 bpm or more is 0. Needs 90 seconds with a reading. The guide paces 5.5 breaths a minute." +
        (r?.smooth?.let { " This run: average bend ${Fmt.num(r.bend ?: 0.0, 2)} bpm, smoothness $it." } ?: ""),
    from = "Heart rate: your band, live. Smoothness: worked out on this phone.",
    good = "A band that smooths its own number scores higher for that alone: compare runs with yourself (Band and data > Is the band smoothing?).",
)

@Composable
fun SurferScreen(s: UiState) {
    val r = s.lab.run as? SurferRun
    val info = surferInfo(r?.takeIf { it.done })
    LabFrame(
        "surfer", s, info,
        intro = { Spacer(Modifier.height(8.dp)); Note("Sit still. Breathe in as the ring widens and out as it narrows, about 11 seconds a breath.") },
        live = { run -> SurferLive(run as? SurferRun ?: SurferRun()) },
        result = { run -> SurferResult(run as? SurferRun ?: SurferRun(), s, info) },
        below = { PersonalBest(GameKeys.SURFER, s) },
    )
}

/** The pacer: a ring that widens for the breath in and narrows for the breath out. */
@Composable
private fun SurfPacer(r: SurferRun) {
    val nowS = frameClock(r.t0)
    val still = LocalStill.current
    val fixed = still || r.t0 == 0L
    val secs = r.secs
    val t0 = r.t0
    fun phase(): Float = SurferTest.breath(if (fixed) secs * 1000L else nowS.longValue - t0)
    // C-23: the words change twice a breath (composition); the ring reads the frame clock in its draw only
    val inBreath by remember(fixed, secs, t0) { androidx.compose.runtime.derivedStateOf { phase() < 0.5f } }
    val c = air
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Canvas(Modifier.size(96.dp).clearAndSetSemantics { contentDescription = if (inBreath) "Breathe in" else "Breathe out" }) {
            val grow = (0.5f - 0.5f * cos(2 * PI * phase()).toFloat())
            val rMax = size.minDimension / 2
            drawCircle(c.accentC, rMax, style = Stroke(2.dp.toPx()))
            drawCircle(c.accent, rMax * (0.4f + 0.6f * grow), style = Stroke(4.dp.toPx()))
        }
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            T(if (inBreath) "Breathe in" else "Breathe out", AirType.titleL)
            T("${gSecs((r.total - r.secs).coerceAtLeast(0))} left", AirType.body, color = air.text2)
        }
    }
}

/** The hill: the last minute of heart rate as a flat filled line, the live end marked. */
@Composable
private fun SurfHill(trace: List<Int?>) {
    val c = air
    val tm = rememberTextMeasurer()
    val st = canvasStyle(c.text2)
    val vals = trace.filterNotNull()
    if (vals.size < 2) { Note("The line draws as the band's readings come in."); return }
    val lo = (vals.min() - 4).toFloat(); val hi = (vals.max() + 4).toFloat()
    val n = max(trace.size, 60)
    Panel {
        T("bpm", AirType.secondary, color = air.text2)
        Canvas(Modifier.fillMaxWidth().height(150.dp).clearAndSetSemantics { contentDescription = "Your heart rate over the last minute, ${vals.min()} to ${vals.max()} bpm." }) {
            val left = 32.dp.toPx()
            val w = size.width - left; val h = size.height
            fun px(i: Int) = left + w * i / (n - 1).toFloat()
            fun py(v: Int) = h * (1 - (v - lo) / (hi - lo))
            for (v in listOf(lo + 4, hi - 4)) {
                val y = py(v.roundToInt())
                drawLine(c.grid, Offset(left, y), Offset(size.width, y), 1.dp.toPx())
                val t = tm.measure("${v.roundToInt()}", st)
                drawText(t, topLeft = Offset(0f, y - t.size.height / 2f))
            }
            // the line in runs between gaps (gaps stay gaps), each run filled down to the floor
            var i = 0
            val off = n - trace.size
            while (i < trace.size) {
                if (trace[i] == null) { i++; continue }
                var j = i
                while (j + 1 < trace.size && trace[j + 1] != null) j++
                if (j > i) {
                    val line = Path(); val fill = Path()
                    for (k in i..j) {
                        val x = px(k + off); val y = py(trace[k]!!)
                        if (k == i) { line.moveTo(x, y); fill.moveTo(x, h); fill.lineTo(x, y) } else { line.lineTo(x, y); fill.lineTo(x, y) }
                    }
                    fill.lineTo(px(j + off), h); fill.close()
                    drawPath(fill, c.series.copy(alpha = 0.16f))
                    drawPath(line, c.series, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
                i = j + 1
            }
            val last = trace.indexOfLast { it != null }
            if (last >= 0) drawCircle(c.live, 6.dp.toPx(), Offset(px(last + off), py(trace[last]!!)))
        }
    }
}

private fun bendWords(b: Double): Pair<String, Tone> = when {
    b < 0.8 -> "Smooth" to Tone.GOOD
    b < 1.6 -> "Some chop" to Tone.NEUTRAL
    else -> "Choppy: slow the breath" to Tone.WATCH
}

@Composable
private fun SurferLive(r: SurferRun) {
    SurfPacer(r)
    Spacer(Modifier.height(12.dp))
    SurfHill(r.trace.takeLast(60))
    Spacer(Modifier.height(12.dp))
    TwoValues((r.bpm?.let { "$it" } ?: "–") to "bpm now", (r.rough?.let { Fmt.num(it, 1) } ?: "–") to "bpm bend now")
    r.rough?.let { val (w, t) = bendWords(it); ToneLine("$w (last 15 seconds)", t) }
    Spacer(Modifier.height(8.dp))
    ProgressBar(r.secs / r.total.toFloat())
}

@Composable
private fun SurferResult(r: SurferRun, s: UiState, info: InfoText) {
    val sm = r.smooth
    if (sm == null) {
        ToneLine(if (r.stoppedEarly) "Stopped at ${gSecs(r.secs)}: only full 2-minute runs are kept." else "Too few readings to score it (${r.used} seconds with a reading; 90 needed).", Tone.WATCH)
        return
    }
    TwoValues("$sm" to "of 100 smoothness", null)
    Spacer(Modifier.height(8.dp))
    val usual = HeartMath.usual(s.lab.results, GameKeys.SURFER, s.lab.justKept.firstOrNull { it.key == GameKeys.SURFER }?.t)
    if (usual == null) Note("Your usual shows after 3 runs.")
    else {
        val d = sm - usual
        when {
            kotlin.math.abs(d) < 5 -> ToneLine("About your usual (${usual.roundToInt()})", Tone.NEUTRAL)
            d > 0 -> ToneLine("${d.roundToInt()} smoother than your usual (${usual.roundToInt()})", Tone.GOOD)
            else -> ToneLine("${(-d).roundToInt()} less smooth than your usual (${usual.roundToInt()})", Tone.WATCH)
        }
    }
    Spacer(Modifier.height(12.dp))
    ValueRows(listOf(
        Triple("Average bend", "of the line, a second at a time", "${Fmt.num(r.bend ?: 0.0, 2)} bpm"),
        Triple("Breathing pace", null, "${Fmt.num(SurferTest.BREATHS, 1)} a minute"),
        Triple("Seconds with a reading", null, "${r.used} of ${r.total}"),
    ))
    Spacer(Modifier.height(12.dp))
    SecondsChart(r.trace, "Your heart rate over the 2 minutes, smoothness $sm.")
    WorkedOut(info)
}

// ---------------------------------------------------------------- K3 weekly challenges

private fun goalIcon(k: GoalKind) = when (k) {
    GoalKind.STEPS -> Icons.AutoMirrored.Rounded.DirectionsWalk
    GoalKind.ZONE -> Icons.Rounded.MonitorHeart
    GoalKind.BED -> Icons.Rounded.Bedtime
    GoalKind.BREATHE -> Icons.Rounded.Air
}

/** K3 on Your week. */
@Composable
fun WeeklyChallengesSection(s: UiState) {
    if (s.past) return
    val a = LocalActs.current
    val g = s.out.games
    LaunchedEffect(Unit) { a.out(OutCmd.Game(GameCmd.Refresh)) }
    val info = InfoText(
        what = "Each Monday, three goals set from your own last 4 weeks. Each finished week is kept on this phone under Weeks completed. No leaderboard, no one else.",
        how = (g.week?.goals?.joinToString(" ") { "${it.title()}: ${it.how}" }?.takeIf { it.isNotBlank() }
            ?: "Steps: your median day + 5 %, on 4 days. Zone 2+ minutes: your median week + 10 %. Bedtime: your median bedtime rounded down to the quarter hour, on 5 nights. Each needs 14 days of its own data; a breathing round on 3 days fills any gap.") +
            " Progress counts this Monday to Sunday; nights count on the morning they end.",
        from = "Steps, sleep and heart rate: your band. Breathing rounds: Heart tests. Goals and weeks completed: worked out and kept on this phone.",
    )
    Spacer(Modifier.height(24.dp))
    Section("This week's challenges", info) {
        val w = g.week
        when {
            w == null && !g.ready -> Note("Working out this week's goals…")
            w == null -> EmptyBlock("Your challenges start with 14 days of your band's data (Air Live has ${g.dataDays} from the last 4 weeks). They are set each Monday from your own numbers.")
            else -> {
                RowGroup {
                    w.goals.forEachIndexed { i, goal ->
                        if (i > 0) Divider(56.dp)
                        GoalRow(goal)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Note("Set on ${Fmt.weekday(w.monday)} ${Fmt.dayMonth(w.monday)} from your last 4 weeks; runs to ${Fmt.dayMonth(w.sunday)}.")
            }
        }
        if (g.badges.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            T("Weeks completed", AirType.titleS)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                g.badges.take(12).forEach { WeekBadgeView(it) }
            }
        }
    }
}

@Composable
private fun GoalRow(goal: WeekGoal) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.Top) {
        Icon(goalIcon(goal.kind), null, Modifier.size(24.dp), tint = air.text2)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(goal.title(), AirType.body, Modifier.weight(1f))
                if (goal.met) { Spacer(Modifier.width(8.dp)); StatusPill(Tone.GOOD, "Met") }
            }
            Spacer(Modifier.height(8.dp))
            ProgressBar(goal.fraction)
            Spacer(Modifier.height(4.dp))
            T(goal.progress(), AirType.secondary, color = air.text2)
        }
    }
}

/** A finished week: a flat ring of one arc per goal (met arcs filled), a check when all were met, and its dates. */
@Composable
private fun WeekBadgeView(b: WeekBadge) {
    val c = air
    val all = b.met.size == b.of && b.of > 0
    Column(Modifier.width(88.dp).semantics(mergeDescendants = true) {
        contentDescription = "Week of ${Fmt.dayMonth(b.monday)}: ${b.met.size} of ${b.of} goals met"
    }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(64.dp)) {
                val sw = 6.dp.toPx()
                val box = Size(size.width - sw, size.height - sw)
                val n = b.of.coerceAtLeast(1)
                val sweep = 360f / n
                for (k in 0 until n) {
                    drawArc(if (k < b.met.size) c.good else c.grid, -90f + k * sweep + 6f, sweep - 12f, false, Offset(sw / 2, sw / 2), box, style = Stroke(sw, cap = StrokeCap.Round))
                }
            }
            if (all) Icon(Icons.Rounded.Check, null, Modifier.size(28.dp), tint = c.good)
            else T("${b.met.size}/${b.of}", AirType.label)
        }
        Spacer(Modifier.height(4.dp))
        T(Fmt.dayMonth(b.monday), AirType.secondary, color = c.text2, align = TextAlign.Center)
    }
}

// ---------------------------------------------------------------- K5 tilt guard

/** K5 on Your heart in your day. */
@Composable
fun TiltGuardSection(s: UiState) {
    if (s.past) return
    val a = LocalActs.current
    val g = s.out.games
    val on = s.out.on("k5.on")
    var picking by remember { mutableStateOf(false) }
    val info = InfoText(
        what = "You choose apps (a trading app, say). If your heart rate stays well above your usual for 3 minutes while one is open, the phone offers a 2-minute breathing round. Each stretch in a chosen app is kept with how your heart ran.",
        how = "Every 10 seconds: the app in front (usage access) and your band's heart rate. Well above = at least ${TiltGuard.ABOVE} bpm over your usual for that hour (Air Live's hourly usual from your band's past days; without one, resting + ${TiltGuard.REST_PLUS}). " +
            "At most one offer every 20 minutes. A stretch is kept when it lasts a minute or more with 3 readings or more.",
        from = "Heart rate: your band. The app in front: this phone's usage access (names only, never what is on screen). Kept on this phone.",
        good = "While it is on, the band link stays up behind a notification with Stop.",
    )
    Spacer(Modifier.height(24.dp))
    Section("Tilt guard", info) {
        RowGroup {
            SwitchRow("Breathing offer", "A 2-minute breathing round when your heart runs well above usual in a chosen app", on, Icons.Rounded.Shield) { a.out(OutCmd.Switch("k5.on", it)) }
        }
        if (on) {
            needs("context.apps", s)?.let {
                Spacer(Modifier.height(8.dp)); NeedsBlock(it)
                Spacer(Modifier.height(4.dp)); Note("Tilt guard uses it to see which app is in front: names only, kept on this phone.")
            }
            Spacer(Modifier.height(12.dp))
            T("Chosen apps", AirType.titleS)
            Spacer(Modifier.height(8.dp))
            if (g.tiltApps.isEmpty() && !picking) EmptyBlock("No app chosen yet: the guard watches only the apps you pick.")
            if (g.tiltApps.isNotEmpty()) RowGroup {
                g.tiltApps.forEachIndexed { i, app ->
                    if (i > 0) Divider(56.dp)
                    ListRow(app.label, null, Icons.Rounded.Apps, trailing = {
                        TextButton("Remove") { a.out(OutCmd.Game(GameCmd.ToggleApp(app))) }
                    })
                }
            }
            Spacer(Modifier.height(8.dp))
            if (!picking) TonalButton("Choose apps") { picking = true; a.out(OutCmd.Game(GameCmd.LoadApps)) }
            else AppPicker(g) { picking = false }
            g.tilt?.let { t ->
                Spacer(Modifier.height(12.dp))
                ValueRows(listOfNotNull(
                    Triple("In front now", null, t.app ?: "No chosen app"),
                    Triple("Heart now", "your band", t.bpm?.let { Fmt.bpm(it) } ?: "No reading"),
                    t.usual?.let { Triple("Your usual", t.usualFrom, Fmt.bpm(it)) },
                    t.aboveS.takeIf { it > 0 }?.let { Triple("Well above for", "offer at 3:00", gSecs(it)) },
                ))
            }
        }
        if (g.sessions.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            T("Your sessions", AirType.titleS)
            Spacer(Modifier.height(8.dp))
            val zone = ZoneId.systemDefault()
            RowGroup {
                g.sessions.take(10).forEachIndexed { i, ss ->
                    if (i > 0) Divider()
                    val start = Instant.ofEpochMilli(ss.start).atZone(zone)
                    ListRow(ss.label, "${labWhen(ss.start)} ${Fmt.clock(start.toLocalTime())} · ${Fmt.dur(max(1, ss.minutes))} · highest ${Fmt.bpm(ss.max)}",
                        value = Fmt.bpm(ss.avg))
                }
            }
            Spacer(Modifier.height(4.dp))
            Note("Your band's average heart rate while the app was in front, and its highest.")
            TextButton("Clear sessions") { a.out(OutCmd.Game(GameCmd.ClearSessions)) }
        }
    }
}

@Composable
internal fun AppPicker(g: GameUi, done: () -> Unit) {
    val a = LocalActs.current
    val chosen = g.tiltApps.map { it.pkg }.toSet()
    Note("Tick the apps to watch; the ones you used most in the last 7 days come first.")
    Spacer(Modifier.height(8.dp))
    Panel(padding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp)) {
        if (g.appChoices.isEmpty()) Note("Reading this phone's apps…", Modifier.padding(16.dp))
        g.appChoices.forEachIndexed { i, app ->
            if (i > 0) Divider(56.dp)
            val sel = app.pkg in chosen
            Row(
                Modifier.fillMaxWidth().height(56.dp)
                    .clickable(role = Role.Checkbox, onClickLabel = app.label) { a.out(OutCmd.Game(GameCmd.ToggleApp(app))) }
                    .semantics(mergeDescendants = true) { contentDescription = app.label + if (sel) ", chosen" else "" }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (sel) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked, null, Modifier.size(24.dp), tint = if (sel) air.accent else air.text2)
                Spacer(Modifier.width(16.dp))
                T(app.label, AirType.body, maxLines = 1)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    TonalButton("Done") { done() }
}
