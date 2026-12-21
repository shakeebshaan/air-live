package app.small.airlive

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.ScreenLockPortrait
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.4 the phone's own sensing on screen: C15 step metronome (Record a route), C16 bed motion (Last night), C17
 * 3-minute step test and C21 flip to start (Heart tests), C18 where the phone is (the band sheet), C19 indoor pace (Phone
 * sensors) and C20 shake to mark (Heart now). CLEAR: flat, Inter, the air tokens in both themes, numbers with their
 * method, nothing animated that is not data.
 */

val SENSE_TEST_IDS = setOf("steptest", "flip")

@Composable private fun SGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable private fun SSub(text: String) = T(text, AirType.titleS, Modifier.padding(top = 16.dp, bottom = 8.dp))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SStats(items: List<Pair<String, String>>) {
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

private fun missingPerm(s: UiState, p: Perm): Boolean = PermLogic.applies(p, s.setup.snap.sdk) && !PermLogic.on(p, s.setup.snap)

private fun clockOf(ms: Long): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalTime())

/** "test:steptest" / "test:flip". */
@Composable
fun SenseTestScreen(id: String, s: UiState) = when (id) {
    "steptest" -> StepTestScreen(s)
    else -> FlipScreen(s)
}

// ---------------------------------------------------------------- C17 3-minute step test

private fun stepInfo(r: StepRun?) = InfoText(
    what = "The YMCA 3-minute step test: how fast your heart settles after 3 minutes of stepping.",
    how = "Step up, up, down, down on a 30 cm step to the phone's clicks (96 a minute = 24 steps a minute) for 3 minutes, then sit at once. The score is your band's average heart rate over the next minute, the minute the test counts." +
        (r?.score?.let { " This test: $it bpm from ${r.covered} seconds of readings." } ?: ""),
    from = "Heart rate: your band, live. The clicks and the clock: this phone.",
    good = "Lower = your heart settled sooner. Compare tests on the same step only: a lower step gives a lower count.",
)

@Composable
private fun StepTestScreen(s: UiState) {
    val run = s.lab.run as? StepRun
    LabFrame(
        "steptest", s, stepInfo(run),
        intro = {
            SGap()
            T("You need a step about 30 cm high and a chair next to it. The phone clicks 96 times a minute (media volume): step up with one foot, then the other, then down, down, one foot to each click.", AirType.body)
            SGap(8)
            Note("After 3 minutes the phone says stop: sit down at once and stay still for a minute. A stair is lower than 30 cm; use the same step every time.")
        },
        live = { r ->
            val x = r as? StepRun ?: StepRun()
            when (x.phase) {
                StepPhase.READY -> { ValueUnit("${x.left}", "s", AirType.numL); Note("Stand facing the step. The clicks start at zero.") }
                StepPhase.STEP -> { ValueUnit(TrackMath.clock(x.left.toLong()), "of stepping left", AirType.numL); SGap(8); ProgressBar(1f - x.left / StepTest.STEP_S.toFloat()); SGap(4); Note("Up, up, down, down: one foot to each click.") }
                StepPhase.SIT -> { ValueUnit("${x.left}", "s still to sit", AirType.numL); SGap(8); ProgressBar(1f - x.left / StepTest.SIT_S.toFloat()); SGap(4); Note("Sit still: this minute is the score.") }
                StepPhase.DONE -> {}
            }
            SGap()
            SStats(listOfNotNull("Heart now" to (x.bpm?.let { "$it bpm" } ?: "waiting for the band"), x.peak?.let { "Highest while stepping" to "$it bpm" }))
            if (x.line.size >= 10) { SGap(); StepLine(x.line) }
        },
        result = { r ->
            val x = r as? StepRun ?: StepRun()
            if (x.score == null) { ToneLine(x.problem ?: "Nothing kept.", Tone.WATCH); return@LabFrame }
            ValueUnit("${x.score}", "bpm", AirType.numL)
            Note("Your band's average heart rate in the minute after stepping.")
            SGap(8)
            val prev = s.lab.of("lab.stepTest").dropLast(if (s.lab.justKept.any { it.key == "lab.stepTest" }) 1 else 0).lastOrNull()
            prev?.let { p ->
                val d = x.score - p.value.roundToInt()
                ToneLine(
                    when {
                        d < 0 -> "${-d} bpm lower than your last test (${labWhen(p.t)})"
                        d > 0 -> "$d bpm higher than your last test (${labWhen(p.t)})"
                        else -> "The same as your last test (${labWhen(p.t)})"
                    },
                    if (d < 0) Tone.GOOD else if (d > 0) Tone.WATCH else Tone.NEUTRAL,
                )
                SGap(8)
            }
            ValueRows(listOfNotNull(
                x.peak?.let { Triple("Highest while stepping", "band", "$it bpm") },
                Triple("Readings in the minute after", "of 60 seconds", "${x.covered}"),
                Triple("Step", "the YMCA height", "30 cm"),
            ))
            if (x.line.size >= 10) { SGap(); StepLine(x.line) }
            LabWorkedOut(stepInfo(x))
        },
    )
}

/** The test's heart rate, stepping then the minute after (0 = no reading), with the line between them. */
@Composable
private fun StepLine(line: List<Int>) {
    val c = air
    val vals = line.filter { it > 0 }
    if (vals.size < 5) return
    val lo = (vals.min() - 5).toFloat()
    val hi = (vals.max() + 5).toFloat()
    val total = StepTest.STEP_S + StepTest.SIT_S
    Column {
        T("Heart rate from your band · ${lo.toInt()} to ${hi.toInt()} bpm, bottom to top", AirType.secondary, color = air.text2)
        SGap(4)
        Canvas(Modifier.fillMaxWidth().height(120.dp).semantics { contentDescription = "Heart rate through the test: from ${vals.first()} to ${vals.last()} bpm" }) {
            val w = size.width; val h = size.height
            val split = w * StepTest.STEP_S / total
            drawRect(c.surface2, Offset(split, 0f), Size(w - split, h))
            drawLine(c.outline, Offset(split, 0f), Offset(split, h), 2f)
            val p = Path()
            var started = false
            line.forEachIndexed { i, v ->
                if (v <= 0) { started = false; return@forEachIndexed }
                val x = w * i / total
                val y = h - (v - lo) / (hi - lo) * h
                if (!started) { p.moveTo(x, y); started = true } else p.lineTo(x, y)
            }
            drawPath(p, c.accent, style = Stroke(width = 3.dp.toPx()))
        }
        Row(Modifier.fillMaxWidth()) {
            T("Stepping, 3 min", AirType.secondary, Modifier.weight(3f), air.text2)
            T("Sitting, 1 min", AirType.secondary, Modifier.weight(1.4f), air.text2)
        }
    }
}

// ---------------------------------------------------------------- C21 flip to start

private fun flipInfo(r: FlipRun?) = InfoText(
    what = "Lay the phone face down to start breathing or a quiet sit; lift it to end. The screen stays dark.",
    how = "Face down = the phone's gravity reading points up through its back and the proximity sensor is covered, both for 2 seconds; lifted = either gone for a second. Breathing: in 4 s, out 6 s (6 breaths a minute), a soft buzz at each in-breath with Settings > Vibrate on." +
        (r?.takeIf { it.bpmStart != null && it.bpmEnd != null }?.let { " Heart: the first 15 s average, then the last 30 s." } ?: ""),
    from = "Motion and proximity: this phone. Heart rate: your band, when linked.",
)

@Composable
private fun FlipScreen(s: UiState) {
    val a = LocalActs.current
    val run = s.lab.run as? FlipRun
    val mode = s.lab.prefs["flip.mode"]?.takeIf { it in FlipTest.MODES } ?: "breathe"
    LabFrame(
        "flip", s, flipInfo(run), startArg = { mode },
        intro = {
            SGap()
            SSub("What starts")
            Segmented(listOf("Breathing", "Quiet sit"), FlipTest.MODES.indexOf(mode)) { i -> a.lab(LabCmd.Pref("flip.mode", FlipTest.MODES[i])) }
            SGap(8)
            Note(if (mode == "breathe") "In for 4 seconds, out for 6. With Vibrate on, a soft buzz marks each in-breath, so you need not look." else "No cues: sit, breathe as you like, lift the phone when you are done.")
        },
        live = { r ->
            val x = r as? FlipRun ?: FlipRun()
            if (x.phase == FlipPhase.WAITING) {
                T("Lay the phone face down on a table or your lap to start.", AirType.titleS)
                SGap(8)
                Note("It starts with a short buzz; lift it to end.")
            } else {
                DimWindow(true)
                Box(Modifier.fillMaxWidth().heightIn(min = 240.dp).clip(RoundedCornerShape(16.dp)).background(Color.Black).padding(24.dp)) {
                    Column {
                        T(if (x.mode == "breathe") "Breathing" else "Quiet sit", AirType.titleS, color = Color(0xFF8A8F98))
                        SGap(8)
                        T(TrackMath.clock(x.seconds.toLong()), AirType.numL, color = Color(0xFF8A8F98))
                        SGap(8)
                        T("Lift the phone to end.", AirType.body, color = Color(0xFF8A8F98))
                    }
                }
            }
        },
        result = { r ->
            val x = r as? FlipRun ?: FlipRun()
            if (x.problem != null) { ToneLine(x.problem, Tone.WATCH); return@LabFrame }
            ValueUnit(TrackMath.clock(x.seconds.toLong()), if (x.mode == "breathe") "breathing" else "sitting", AirType.numL)
            SGap(8)
            ValueRows(listOfNotNull(
                x.bpmStart?.let { Triple("Heart at the start", "the first 15 s, band", "$it bpm") },
                x.bpmEnd?.let { Triple("Heart at the end", "the last 30 s, band", "$it bpm") },
                if (x.bpmStart != null && x.bpmEnd != null) Triple("Change", null, Fmt.change((x.bpmEnd - x.bpmStart).toDouble(), unit = " bpm")) else null,
            ))
            if (x.bpmStart == null || x.bpmEnd == null) Note("Link your band to see your heart at the start and the end.")
            LabWorkedOut(flipInfo(x))
        },
    )
}

/** The screen as dark as Android allows while [on] (back to before when it leaves). Nothing in a render. */
@Composable
private fun DimWindow(on: Boolean) {
    val view = LocalView.current
    DisposableEffect(on) {
        val w = view.context.activity()?.window
        val old = w?.attributes?.screenBrightness
        if (on && w != null) w.attributes = w.attributes.apply { screenBrightness = 0.01f }
        onDispose { if (w != null && old != null) w.attributes = w.attributes.apply { screenBrightness = old } }
    }
}

private fun Context.activity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) { if (c is Activity) return c; c = c.baseContext }
    return null
}

// ---------------------------------------------------------------- C15 step metronome (Record a route)

private val metroInfo = InfoText(
    what = "The phone clicks the steps a minute you choose and shows your real rhythm and how many heartbeats each step costs.",
    how = "Your rhythm = the phone's steps over the last 10 seconds. Beats a step = your band's heart rate ÷ your rhythm. A run of 4 minutes or more is kept, its first minute left out while your heart settles; the lowest beats a step is the rhythm where your heart worked least.",
    from = "Steps: counted by this phone. Heart rate: your band, live.",
    good = "Compare runs at the same speed and ground: a hill or a faster pace raises the heart at any rhythm.",
)

@Composable
fun StepMetronomeSection(s: UiState) {
    if (s.past) return
    val a = LocalActs.current
    val m = s.out.sense.metro
    Section("Step metronome", metroInfo) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton("− 5") { a.out(OutCmd.Sense(SenseCmd.MetroTarget(m.target - 5))) }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                T("${m.target}", AirType.numL)
                T("steps a minute", AirType.secondary, color = air.text2)
            }
            TextButton("+ 5") { a.out(OutCmd.Sense(SenseCmd.MetroTarget(m.target + 5))) }
        }
        SGap(8)
        if (m.on) OutlinedButton("Stop the clicks", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Metro(false))) }
        else FilledButton("Start the clicks", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Metro(true))) }
        m.why?.let { SGap(8); ToneLine(it, Tone.WATCH) }
        if (m.on) {
            SGap()
            SStats(listOfNotNull(
                "Your rhythm" to (m.cadence?.let { "$it a minute" } ?: "walk or run to count"),
                m.cadence?.let { "Against the clicks" to (if (it == m.target) "on the beat" else Fmt.change((it - m.target).toDouble())) },
                "Beats a step" to (m.beatsPerStep?.let { Fmt.num(it, 2) } ?: "needs the band live"),
            ))
            SGap(8)
            Note("Since ${m.since?.let { clockOf(it) } ?: "now"} · ${Fmt.count(m.steps)} steps counted by the phone. The clicks keep playing with the screen off.")
        }
        if (m.runs.isNotEmpty()) {
            SSub("Where your heart works least")
            val best = SenseMath.easiest(m.runs)
            RowGroup {
                m.runs.reversed().forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    // Title + sub only: a value and a pill squeeze the title to a letter a line at large text.
                    ListRow(
                        "${Fmt.num(r.beatsPerStep, 2)} heart beats a step" + if (r == best && m.runs.size > 1) " · lowest" else "",
                        "${r.cadence} steps a minute · ${labWhen(r.at)} · ${r.minutes} min · clicks at ${r.target}",
                    )
                }
            }
            SGap(4)
            TextButton("Clear these runs") { a.out(OutCmd.Sense(SenseCmd.MetroForget)) }
        }
        if (missingPerm(s, Perm.ACTIVITY)) { SGap(8); NeedsBlock(Perm.ACTIVITY) }
        SGap(8)
        Note("The clicks play at media volume even with Sounds off, because you started them.")
    }
}

// ---------------------------------------------------------------- C16 bed motion (Last night)

private val bedInfo = InfoText(
    what = "The phone on your mattress counts your tosses through the night, set under your band's sleep stages.",
    how = "A toss = the phone's motion sensor moving more than 0.04 g after 5 seconds or more of stillness; the first minute after Start is left out. Bars = tosses in each 10 minutes. A restless block = 2 or more tosses; the line under the chart counts how many of them hold a minute your band called awake.",
    from = "Tosses: counted by this phone. Stages: your band, through Health Connect.",
    good = "A toss count is not a sleep score: it shows when you moved, nothing more.",
)

@Composable
fun BedMotionSection(s: UiState) {
    val a = LocalActs.current
    val b = s.out.sense.bed
    val zone = ZoneId.systemDefault()
    Section("Bed motion", bedInfo) {
        if (b.on) {
            SStats(listOf("Counting since" to (b.since?.let { clockOf(it) } ?: "now"), "Tosses so far" to Fmt.count(b.tosses)))
            SGap(8)
            OutlinedButton("Stop bed motion", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Bed(false))) }
            SGap(8)
            Note("It stops by itself at noon. The phone stays awake for it: plug it in.")
        } else if (!s.past) {
            TonalButton("Start bed motion", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Bed(true))) }
            SGap(8)
            Note("Lay the phone on the mattress near your pillow, then tap Start. Android does not let it start by itself.")
        }
        b.why?.let { SGap(8); ToneLine(it, Tone.WATCH) }
        val day = s.day
        val from = day?.sleepStart
        val to = day?.sleepEnd
        if (day != null && from != null && to != null) {
            val f = minOf(from, day.stages.minOfOrNull { it.start } ?: from).toEpochMilli()
            val t = maxOf(to, day.stages.maxOfOrNull { it.end } ?: to).toEpochMilli()
            val night = BedMath.overlapping(b.nights, f, t)
            if (night != null) {
                SGap()
                BedChart(f, t, day.stages, night, zone)
                return@Section
            }
        }
        val newest = b.nights.lastOrNull()
        if (newest != null && !b.on) {
            SGap()
            BedChart(newest.start, newest.end, emptyList(), newest, zone)
            SGap(4)
            Note("Your band's night for these hours is not in yet: the stages show once it is.")
        } else if (!b.on && b.nights.isEmpty()) {
            SGap(8)
            Note("No nights counted yet.")
        }
    }
}

/** Two lanes over the same hours: the band's stages, then the phone's tosses in 10-minute bars. */
@Composable
private fun BedChart(from: Long, to: Long, stages: List<HcRow>, night: BedNight, zone: ZoneId) {
    val c = air
    val span = max(10, ((to - from) / 60_000L).toInt())
    val nBlocks = (span + 9) / 10
    val blocks = night.blocks(from, nBlocks)
    val top = max(4, blocks.maxOrNull() ?: 0)
    val awake = stages.filter { it.kind == Kind.AWAKE }.map { it.start.toEpochMilli()..it.end.toEpochMilli() }
    val total = blocks.sum()
    Column {
        if (stages.isNotEmpty()) {
            T("Your band's stages", AirType.label, color = air.text2)
            SGap(4)
            val cols = (0..3).map { stageColor(it) }
            Canvas(Modifier.fillMaxWidth().height(28.dp).semantics { contentDescription = "Your band's sleep stages through the night" }) {
                val w = size.width
                for (r in stages) {
                    val i = when (r.kind) { Kind.AWAKE -> 0; Kind.REM -> 1; Kind.LIGHT -> 2; else -> 3 }
                    val x0 = w * (r.start.toEpochMilli() - from) / (to - from).toFloat()
                    val x1 = w * (r.end.toEpochMilli() - from) / (to - from).toFloat()
                    // awake stands taller than sleep, so it reads without its colour
                    val h = if (i == 0) size.height else size.height * 0.6f
                    drawRect(cols[i], Offset(x0, size.height - h), Size(max(1f, x1 - x0), h))
                }
            }
            SGap(4)
            Row(verticalAlignment = Alignment.CenterVertically) {
                listOf("Awake" to 0, "REM" to 1, "Light" to 2, "Deep" to 3).forEach { (n, i) ->
                    Box(Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(stageColor(i)))
                    Spacer(Modifier.width(4.dp))
                    T(n, AirType.secondary, color = air.text2)
                    Spacer(Modifier.width(12.dp))
                }
            }
            SGap()
        }
        T("Tosses in each 10 minutes, counted by the phone", AirType.label, color = air.text2)
        SGap(4)
        Canvas(Modifier.fillMaxWidth().height(96.dp).semantics { contentDescription = "Tosses in each 10 minutes: $total in all" }) {
            val w = size.width; val h = size.height
            val bw = w / nBlocks
            drawLine(c.grid, Offset(0f, h), Offset(w, h), 1.dp.toPx())
            blocks.forEachIndexed { i, n ->
                if (n <= 0) return@forEachIndexed
                val bh = h * n / top
                drawRoundRect(c.accent, Offset(i * bw + bw * 0.15f, h - bh), Size(bw * 0.7f, bh), CornerRadius(2.dp.toPx()))
            }
        }
        Row(Modifier.fillMaxWidth()) {
            T(clockOf(from), AirType.secondary, Modifier.weight(1f), air.text2)
            T(clockOf(to), AirType.secondary, color = air.text2)
        }
        SGap(8)
        val ra = BedMath.restlessAwake(blocks, from, awake)
        T(
            "$total tosses from ${clockOf(night.start)} to ${clockOf(night.end)}" +
                (if (stages.isNotEmpty()) ra?.let { (hit, n) -> ". $hit of $n restless blocks hold a minute your band called awake." } ?: ". No restless block (2 or more tosses in 10 minutes)." else "."),
            AirType.body,
        )
    }
}

// ---------------------------------------------------------------- C18 where is the phone (the band sheet)

@Composable
fun PhonePlaceSection(s: UiState) {
    val x = s.out.sense
    Section("Where the phone is") {
        RowGroup {
            ListRow(x.place?.word ?: "Working it out…", x.place?.line ?: "from gravity, light and the proximity sensor", Icons.Rounded.PhoneAndroid)
        }
        SGap(8)
        Note("Worked out on this phone while Air Live is open. While the phone lies on a desk or sits in a bag, the rep counter pauses, the walk test keeps nothing, and the still alert waits for your band's steps.")
        if (x.placeMissing.isNotEmpty()) { SGap(4); Note("This phone has no ${x.placeMissing.joinToString(" or ")} sensor, so pocket and bag are harder to tell apart.") }
    }
}

/** For the circuit screen: why the rep counter is paused (null = it counts). */
@Composable
fun RepPlaceNote(s: UiState, count: Counting) {
    if (count != Counting.MOTION && count != Counting.JUMP) return
    val words = when (s.out.sense.place) {
        PhoneSpot.DESK -> "Paused: the phone seems to be lying on a desk. Hold it or put it in a pocket."
        PhoneSpot.BAG -> "Paused: the phone seems to be in a bag. Hold it or put it in a pocket."
        else -> return
    }
    ToneLine(words, Tone.WATCH)
}

// ---------------------------------------------------------------- C19 indoor pace (Phone sensors)

private val paceInfo = InfoText(
    what = "Speed and distance indoors or on a treadmill, where GPS cannot help.",
    how = "Once, outdoors: walk 400 m; your stride = the GPS distance ÷ the steps the phone counted (fixes worse than 20 m and jumps faster than 4 m/s are left out). Indoors: speed = your steps a minute × your stride; distance = steps × stride.",
    from = "Steps: counted by this phone. The stride walk: this phone's GPS, nothing uploaded.",
    good = "A stride changes with speed: learn it at the pace you walk indoors. A running stride is longer.",
)

@Composable
fun IndoorPaceSection(s: UiState) {
    if (s.past) return
    val a = LocalActs.current
    val p = s.out.sense.pace
    Section("Indoor pace", paceInfo) {
        RowGroup {
            ListRow(
                "Your stride",
                when (p.strideFrom) {
                    "calibrated" -> "learnt on a 400 m walk" + (p.strideAt?.let { " · ${labWhen(it)}" } ?: "")
                    "profile" -> "from your Google Health profile, until you walk 400 m"
                    else -> "not learnt yet"
                },
                Icons.Rounded.PhoneAndroid,
                value = p.strideM?.let { "${Fmt.num(it, 2)} m" },
            )
        }
        SGap()
        when {
            p.calibrating -> {
                T("Walk at your usual pace outdoors", AirType.titleS)
                SGap(8)
                ProgressBar((p.calM / SenseMath.CAL_M).toFloat())
                SGap(4)
                Note("${p.calM.roundToInt()} of ${SenseMath.CAL_M.toInt()} m · ${Fmt.count(p.calSteps)} steps" + (p.calAcc?.let { " · GPS within ${it.roundToInt()} m" } ?: " · waiting for GPS"))
                SGap(8)
                OutlinedButton("Stop the stride walk", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Calibrate(false))) }
            }
            p.indoor -> {
                SStats(listOfNotNull(
                    "Speed" to (p.kmh?.let { "${Fmt.num(it, 1)} km/h" } ?: "walk to count"),
                    "Distance" to (p.distM?.let { Fmt.dist(it) } ?: "–"),
                    "Steps" to Fmt.count(p.steps),
                    p.cadence?.let { "Rhythm" to "$it a minute" },
                ))
                SGap(8)
                Note("Since ${p.since?.let { clockOf(it) } ?: "now"}. Worked out: steps counted by the phone × your stride.")
                SGap(8)
                OutlinedButton("Stop indoor pace", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Indoor(false))) }
            }
            else -> {
                if (p.strideM != null) FilledButton("Start indoor pace", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Indoor(true))) }
                SGap(8)
                TonalButton(if (p.strideFrom == "calibrated") "Walk 400 m again" else "Learn my stride: 400 m outdoors", modifier = Modifier.fillMaxWidth()) { a.out(OutCmd.Sense(SenseCmd.Calibrate(true))) }
                if (p.strideFrom == "calibrated") { SGap(4); TextButton("Forget my stride") { a.out(OutCmd.Sense(SenseCmd.ForgetStride)) } }
            }
        }
        p.why?.let { SGap(8); ToneLine(it, Tone.WATCH) }
        if (missingPerm(s, Perm.LOCATION) && !p.indoor) { SGap(8); NeedsBlock(Perm.LOCATION) }
        if (missingPerm(s, Perm.ACTIVITY)) { SGap(8); NeedsBlock(Perm.ACTIVITY) }
    }
}

// ---------------------------------------------------------------- C20 shake to mark (Heart now)

@Composable
fun ShakeMarkSection(s: UiState) {
    val a = LocalActs.current
    val on = s.out.on(SenseKeys.SHAKE)
    val key = s.out.on(SenseKeys.VOLUME)
    val keyOff = s.out.on(SenseKeys.VOLUME_OFF)
    val m = s.out.sense.mark
    Section("Mark a moment") {
        RowGroup {
            SwitchRow("Shake to mark", "Two firm shakes drop a marker on your heart graph", on, Icons.Rounded.Vibration) { a.out(OutCmd.Switch(SenseKeys.SHAKE, it)) }
            Divider(56.dp)
            SwitchRow("Volume down marks", "While Air Live is on screen; the key stops changing the volume then", key, Icons.Rounded.PhoneAndroid) { a.out(OutCmd.Switch(SenseKeys.VOLUME, it)) }
            Divider(56.dp)
            // 5.2 B6: the phone in a pocket, a recording running with the screen off
            SwitchRow("Volume down marks with the screen off", "While a recording runs with the screen dark, phone in a pocket; volume up still turns the sound up", keyOff, Icons.Rounded.ScreenLockPortrait) { a.out(OutCmd.Switch(SenseKeys.VOLUME_OFF, it)) }
        }
        if (keyOff) {
            SGap(8)
            if (s.settings.haptics) Note("Each marker buzzes once, so you know it landed.") else Note("Turn on Vibrate on real events (Settings, Sound and haptics) to feel each marker land.")
            Note("Volume down cannot turn the sound down while it marks.")
        }
        SGap(8)
        val last = m.lastAt
        if (last != null) {
            T("Marked at ${clockOf(last)}" + (m.how?.let { " · $it" } ?: "") + " · ${m.today} today", AirType.body)
            SGap(8)
            T("Name it", AirType.label, color = air.text2)
            ChoiceChips(NoteKind.entries.map { if (it == NoteKind.CUSTOM) "Marker" else it.label }, -1) { i -> a.out(OutCmd.Sense(SenseCmd.NameMark(last, NoteKind.entries[i]))) }
            SGap(8)
        }
        TextButton("Mark now") { a.out(OutCmd.Sense(SenseCmd.Mark)) }
        Note("Shakes count while Air Live is on screen or recording, never during a phone test. Each marker shows on the heart graph with your notes.")
    }
}
