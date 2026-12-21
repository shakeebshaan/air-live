package app.small.airlive

import android.hardware.Sensor
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Architecture
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Stairs
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle as DateStyle
import java.util.Locale
import kotlin.math.abs

/*
 * Air Live 4.12 fork M, the screens: the three tests in the tests' shared frame (Q6 range of motion, Q7 stair power, S7 a
 * walk-to-run session), the angle table on Phone sensors, the plan on Workouts, the session row on Record a route and the
 * plan's own page ("x412:measure/walkrun"). Home tests, not medical ones: each number is set against your own earlier ones.
 */

private const val R_PLAN = "measure/walkrun"

fun measureIcon(id: String): ImageVector? = when (id) {
    "rom" -> Icons.Rounded.Architecture
    "stairs" -> Icons.Rounded.Stairs
    "walkrun" -> Icons.AutoMirrored.Rounded.DirectionsRun
    else -> null
}

@Composable
fun MeasureScreen(id: String, s: UiState) {
    when (id) {
        R_PLAN -> WalkPlanScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This screen is not in this build.") }
    }
}

@Composable
fun MeasureTestScreen(id: String, s: UiState) {
    when (id) {
        "rom" -> RomScreen(s)
        "stairs" -> StairScreen(s)
        "walkrun" -> WrScreen(s)
        else -> DetailScreen("Not found", null) { EmptyBlock("This test is not in this build.") }
    }
}

// ---------------------------------------------------------------- shared pieces

@Composable private fun MGap(h: Int = 8) = Spacer(Modifier.height(h.dp))

private fun deg(v: Double): String = "${Fmt.num(v, 1)}°"

private fun signedDeg(v: Double): String {
    val r = Rom.round1(v)
    return (if (r > 0) "+" else if (r < 0) "−" else "") + "${Fmt.num(abs(r), 1)}°"
}

private fun romMonthWord(m: YearMonth): String = m.month.getDisplayName(DateStyle.SHORT, Locale.UK).take(3) + " " + m.year

private fun mDay(t: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()

/** A one-line number field (the look of the Activity screens' fields). */
@Composable
private fun MField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    val c = air
    Column(modifier) {
        T(label, AirType.secondary, color = c.text2)
        Spacer(Modifier.height(4.dp))
        BasicTextField(
            value, onChange,
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(Radius.md).border(1.dp, c.outline, Radius.md)
                .padding(horizontal = 12.dp, vertical = 12.dp).semantics { contentDescription = label },
            textStyle = AirType.body.copy(color = c.text), singleLine = true, cursorBrush = SolidColor(c.accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
        )
    }
}

// ---------------------------------------------------------------- Q6 range-of-motion angles

private fun romInfo(r: RomRun?) = InfoText(
    what = "The angle between where the phone rested at the start and at the end of a movement, in degrees.",
    how = "The gravity sensor gives the direction of down in the phone's own axes, about 15 times a second (a phone without one: the motion sensor, smoothed at 0.5 Hz). " +
        "The start is the average direction over 2 seconds held still, every reading within 1.5 degrees of it; then you move, and the end is the first 2 seconds held still at least 5 degrees away. " +
        "The angle is the arc cosine of the dot product of the two directions, to one decimal; the sensor is good to about 1 degree." +
        (r?.angle?.let { " This one: ${Fmt.num(it, 1)} degrees." } ?: ""),
    from = "This phone's gravity sensor (or its motion sensor). Worked out on this phone.",
    good = "The same spot on the limb and the same start each time make the months compare: compare yourself with yourself.",
)

private val romTableInfo = InfoText(
    what = "Your angles, left and right, month by month: each month's best and the gap between the sides.",
    how = "Each kept angle is filed by its movement, its side and its month. A month shows its best on each side; the gap is left minus right. The last 6 months with a result show.",
    from = "Your kept angles, measured with this phone's gravity sensor.",
    good = "One try moves with the start position and the spot on the limb; months of tries show the trend.",
)

@Composable
private fun RomScreen(s: UiState) {
    val zone = LocalClock.current.zone
    val r = s.lab.run as? RomRun
    val mv = Rom.move(r?.move ?: s.lab.prefs[Rom.PREF_MOVE])
    val side = if (!mv.sided) null else (r?.side ?: s.lab.prefs[Rom.PREF_SIDE]?.takeIf { it == "right" } ?: "left")
    val gravity = LabSensors.has(s, Sensor.TYPE_GRAVITY)
    val motion = LabSensors.has(s, Sensor.TYPE_ACCELEROMETER)
    val info = romInfo(r?.takeIf { it.done })
    LabFrame(
        "rom", s, info,
        blocked = if (!gravity && !motion) "This phone has no gravity or motion sensor, so it cannot measure an angle." else null,
        startArg = { "${mv.id}.${side ?: "none"}" },
        intro = { RomIntro(s, mv, side, gravity) },
        live = { run -> RomLive(run as? RomRun ?: RomRun(), mv) },
        result = { run -> RomResult(run as? RomRun ?: RomRun(), s, info) },
        below = { RomTable(s, mv, zone) },
    )
}

@Composable
private fun RomIntro(s: UiState, mv: RomMove, side: String?, gravity: Boolean) {
    val a = LocalActs.current
    MGap(12)
    T("Movement", AirType.titleS)
    MGap()
    ChoiceChips(Rom.MOVES.map { it.name }, Rom.MOVES.indexOf(mv)) { i -> a.lab(LabCmd.Pref(Rom.PREF_MOVE, Rom.MOVES[i].id)) }
    if (mv.sided) {
        MGap(12)
        T("Side", AirType.titleS)
        MGap()
        Segmented(listOf("Left", "Right"), if (side == "right") 1 else 0) { i -> a.lab(LabCmd.Pref(Rom.PREF_SIDE, if (i == 1) "right" else "left")) }
    }
    MGap(12)
    Note("Phone ${mv.where}. ${mv.how}")
    MGap()
    Note("Hold still at your start for 2 seconds until the buzz, move slowly to your end point, and hold still there for 2 seconds until the second buzz. Good to about 1 degree.")
    if (!gravity) { MGap(); Note("This phone has no gravity sensor: the motion sensor is used, smoothed, so each hold may take a moment longer.") }
    val key = Rom.key(mv.id, side)
    val mine = s.lab.of(key)
    val last = mine.lastOrNull()
    val best = mine.maxByOrNull { it.value }
    if (last != null) {
        MGap(12)
        ValueRows(listOfNotNull(
            Triple("Last time", labWhen(last.t), deg(last.value)),
            best?.takeIf { it !== last }?.let { Triple("Your best", labWhen(it.t), deg(it.value)) },
        ))
    }
}

@Composable
private fun RomLive(x: RomRun, mv: RomMove) {
    when {
        x.phase == RomPhase.START -> {
            T("Hold still at your start", AirType.titleL)
            Note("Phone ${mv.where}; keep it there.")
            MGap(12)
            ProgressBar((x.held / Rom.STILL_S).toFloat())
            MGap(4)
            Note("${Fmt.num(x.held, 1)} of 2 s held still")
        }
        !x.moved -> {
            T("Now move", AirType.titleL)
            Note("Slowly, to your end point.")
            MGap(12)
            ValueUnit(Fmt.num(x.tilt ?: 0.0, 1), "degrees from the start", AirType.numXL)
        }
        else -> {
            T("Hold still at the end", AirType.titleL)
            Note("Keep the phone there for 2 seconds.")
            MGap(12)
            ValueUnit(Fmt.num(x.tilt ?: 0.0, 1), "degrees from the start", AirType.numXL)
            MGap(12)
            ProgressBar((x.held / Rom.STILL_S).toFloat())
            MGap(4)
            Note("${Fmt.num(x.held, 1)} of 2 s held still")
        }
    }
}

@Composable
private fun RomResult(r: RomRun, s: UiState, info: InfoText) {
    val angle = r.angle
    if (r.problem != null || angle == null) {
        ToneLine(r.problem ?: "Nothing kept.", Tone.WATCH)
        return
    }
    val mv = Rom.move(r.move)
    ValueUnit(Fmt.num(angle, 1), "degrees", AirType.numL)
    Note(mv.name + (r.side?.let { ", $it" } ?: "") + " · good to about 1 degree")
    val key = Rom.key(mv.id, r.side)
    val earlier = s.lab.of(key).filter { k -> s.lab.justKept.none { it.t == k.t && it.key == k.key } }
    val best = earlier.maxByOrNull { it.value }
    val other = r.side?.let { if (it == "left") "right" else "left" }
    val otherLast = other?.let { o -> s.lab.of(Rom.key(mv.id, o)).lastOrNull() }
    val rows = listOfNotNull(
        best?.let { Triple("Your best before", labWhen(it.t), deg(it.value)) },
        otherLast?.let { Triple("The $other side, last", labWhen(it.t), deg(it.value)) },
        otherLast?.let { Triple("Left minus right", "this try against the other side's last", signedDeg(if (r.side == "left") angle - it.value else it.value - angle)) },
    )
    if (rows.isNotEmpty()) { MGap(12); ValueRows(rows) }
    MGap()
    Note(if (r.gravity) "From the gravity sensor." else "From the motion sensor, smoothed: this phone has no gravity sensor.")
    WorkedOut(info)
}

@Composable
private fun RomTable(s: UiState, mv: RomMove, zone: ZoneId) {
    val nav = LocalNav.current
    val rows = Rom.months(s.lab.results, zone, mv)
    Section("${mv.name}, month by month", romTableInfo) {
        if (rows.isEmpty()) { EmptyBlock("Your angles show here month by month after your first measure."); return@Section }
        RowGroup {
            rows.forEachIndexed { i, m ->
                if (i > 0) Divider()
                if (mv.sided) ListRow(romMonthWord(m.month), "left ${m.left?.let { deg(it) } ?: "–"} · right ${m.right?.let { deg(it) } ?: "–"}", value = m.gap?.let { "gap ${signedDeg(it)}" })
                else ListRow(romMonthWord(m.month), "the month's best", value = m.left?.let { deg(it) })
            }
        }
        MGap()
        Note(if (mv.sided) "Each month's best on each side; the gap is left minus right." else "Each month's best.")
        val keys = if (mv.sided) listOf(Rom.key(mv.id, "left"), Rom.key(mv.id, "right")) else listOf(Rom.key(mv.id, null))
        keys.filter { k -> s.lab.results.any { it.key == k } }.forEach { k ->
            TextButton("History of ${Rom.name(k).lowercase()}") { nav.open("number:$k") }
        }
    }
}

/** Phone sensors, at the end: Q6 the last angle on each side of each movement, opening the test. */
@Composable
fun RomSection(s: UiState) {
    val nav = LocalNav.current
    val a = LocalActs.current
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val past = s.hist.past?.date
    val upTo = past?.plusDays(1)?.atStartOfDay(clock.zone)?.toInstant()?.toEpochMilli()
    val res = s.lab.results.filter { it.key in Rom.KEYS && (upTo == null || it.t < upTo) }
    Section("Range of motion", romTableInfo) {
        if (!LabSensors.has(s, Sensor.TYPE_GRAVITY) && !LabSensors.has(s, Sensor.TYPE_ACCELEROMETER)) {
            Note("This phone has no gravity or motion sensor, so it cannot measure angles.")
            return@Section
        }
        if (res.isEmpty()) {
            if (past != null) Note("No angle measured by this day.")
            else EmptyBlock(
                "Rest the phone on your shin, arm, thigh or back and it measures how far the joint bends, kept left and right, month by month.",
                CardAction("Measure an angle") { nav.open("test:rom") },
            )
            return@Section
        }
        RowGroup {
            Rom.MOVES.filter { m -> res.any { it.key.startsWith(Rom.PREFIX + m.id) } }.forEachIndexed { i, m ->
                if (i > 0) Divider()
                val l = res.lastOrNull { it.key == Rom.key(m.id, if (m.sided) "left" else null) }
                val r = if (m.sided) res.lastOrNull { it.key == Rom.key(m.id, "right") } else null
                val newest = listOfNotNull(l, r).maxByOrNull { it.t }
                val sides = if (m.sided) "left ${l?.let { deg(it.value) } ?: "–"} · right ${r?.let { deg(it.value) } ?: "–"}" else (l?.let { deg(it.value) } ?: "–")
                ListRow(
                    m.name, sides + (newest?.let { " · " + Fmt.date(mDay(it.t, clock.zone), today) } ?: ""),
                    value = if (l != null && r != null) "gap ${signedDeg(l.value - r.value)}" else null,
                    chevron = past == null,
                    onClick = if (past == null) ({ a.lab(LabCmd.Pref(Rom.PREF_MOVE, m.id)); nav.open("test:rom") }) else null,
                )
            }
        }
        MGap()
        Note("Your last angle on each side, the phone as an angle gauge (good to about 1 degree); the gap is left minus right. Tap a movement for its months.")
        if (past == null) { MGap(12); TonalButton("Measure an angle") { nav.open("test:rom") } }
    }
}

// ---------------------------------------------------------------- Q7 stair power

private fun stairInfo(r: StairRun?) = InfoText(
    what = "Your power on the stairs in watts: the work of lifting your weight up the height you climbed, per second.",
    how = "Power = your weight in kg × 9.81 × the height in metres ÷ the seconds from Go to your tap at the top. " +
        "The height comes from the air pressure: the middle reading of the 2 seconds before Go and of the 2 seconds after the top, each turned into a height with the standard formula 44330 × (1 − (pressure ÷ 1013.25)^(1 ÷ 5.255)); the day's weather cancels in the difference. " +
        "A phone without a pressure sensor uses the steps you typed × their height. Under 3 m is too little to time. " +
        "With the band: the peak is its highest reading from Go to 30 s after the top, and the drop is that peak minus the average of its readings 55 to 65 s after the top." +
        (r?.watts?.let { w -> " This one: ${Fmt.num(r.kg ?: 0.0, 1)} kg × 9.81 × ${Fmt.num(r.heightM ?: 0.0, 1)} m ÷ ${Fmt.num(r.climbS, 1)} s = ${Fmt.num(w, 0)} W." } ?: ""),
    from = "Height: this phone's air pressure sensor (or your step count). Time: this phone, from your taps. Weight: your newest weigh-in or what you typed. Heart rate: your band, live.",
    good = "Same stairs, same start: compare yourself with yourself.",
)

@Composable
private fun StairScreen(s: UiState) {
    val a = LocalActs.current
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val r = s.lab.run as? StairRun
    val info = stairInfo(r?.takeIf { it.done })
    val hasP = LabSensors.has(s, Sensor.TYPE_PRESSURE)
    val newest = Stairs.newestKg(s.out.scale.weighIns, s.burn.ins?.weight?.weighs.orEmpty(), clock.zone)
    val typed = Stairs.typedKg(s.lab.prefs[Stairs.PREF_KG])
    val use = Stairs.kgFor(newest, typed)
    var kgText by remember(newest?.second) { mutableStateOf(use?.let { Fmt.num(it.first, 1) } ?: "") }
    var stepsText by remember { mutableStateOf(s.lab.prefs[Stairs.PREF_STEPS] ?: "") }
    var cmText by remember { mutableStateOf(s.lab.prefs[Stairs.PREF_CM] ?: Fmt.num(Stairs.STEP_CM, 0)) }
    val kg = kgText.replace(',', '.').trim().toDoubleOrNull()?.takeIf { it in 25.0..300.0 }
    val steps = stepsText.trim().toIntOrNull()?.takeIf { it in 1..2000 }
    val cm = cmText.replace(',', '.').trim().toDoubleOrNull()?.takeIf { it in 5.0..40.0 }
    val band = s.connected && s.bpm != null
    LabFrame(
        "stairs", s, info,
        blocked = when {
            kg == null -> "Type your weight first: power needs it."
            !hasP && (steps == null || cm == null) -> "This phone has no air pressure sensor: type the number of steps and their height first."
            else -> null
        },
        startArg = { Stairs.arg(kg, if (hasP) null else steps, cm) },
        intro = {
            MGap(12)
            Note("Stand at the bottom of two or three floors of stairs. Tap Start and keep still for the 3-second count; at the buzz, climb as fast as you safely can, a hand near the rail. Tap At the top the moment you arrive, then stand still.")
            MGap(12)
            MField(kgText, { v ->
                kgText = v
                v.replace(',', '.').trim().toDoubleOrNull()?.takeIf { it in 25.0..300.0 }?.let { k ->
                    if (newest == null || abs(k - newest.first) > 0.05) a.lab(LabCmd.Pref(Stairs.PREF_KG, "$k@${clock.millis()}"))
                }
            }, "Your weight (kg)")
            MGap(4)
            Note(when {
                newest != null && (typed == null || newest.second >= typed.second) -> "Your weigh-in of ${Fmt.date(mDay(newest.second, clock.zone), today)}; change it here for this test."
                typed != null -> "Typed here, ${Fmt.date(mDay(typed.second, clock.zone), today)}."
                else -> "No weigh-in yet: type your weight."
            })
            MGap(12)
            if (hasP) Note("Height: from the air pressure, read by this phone just before Go and just after the top.")
            else {
                Note("This phone has no air pressure sensor: the height is the number of steps times their height.")
                MGap()
                Row {
                    MField(stepsText, { v -> stepsText = v; v.trim().toIntOrNull()?.let { a.lab(LabCmd.Pref(Stairs.PREF_STEPS, "$it")) } }, "Steps", Modifier.weight(1f))
                    Spacer(Modifier.width(16.dp))
                    MField(cmText, { v -> cmText = v; v.replace(',', '.').trim().toDoubleOrNull()?.let { a.lab(LabCmd.Pref(Stairs.PREF_CM, v.trim())) } }, "Step height (cm)", Modifier.weight(1f))
                }
            }
            MGap(12)
            Note(if (band) "With the band: your peak in the climb and the 30 seconds after, and the drop in the minute after the top. The test runs on for that minute." else "Without the band: power only, no peak heart rate and no drop.")
        },
        live = { run -> StairLive(run as? StairRun ?: StairRun()) },
        result = { run -> StairResult(run as? StairRun ?: StairRun(), s, info) },
    )
}

@Composable
private fun StairLive(x: StairRun) {
    val a = LocalActs.current
    when (x.phase) {
        StairPhase.COUNT -> {
            T("Keep still at the bottom", AirType.titleL)
            MGap()
            ValueUnit("${x.countLeft}", "s to Go", AirType.numXL)
            x.hPa?.let { MGap(); Note("Air pressure now ${Fmt.num(it, 2)} hPa") }
        }
        StairPhase.CLIMB -> {
            T("Climb", AirType.titleL)
            MGap()
            ValueUnit(Fmt.num(x.climbS, 1), "s since Go", AirType.numXL)
            MGap(16)
            FilledButton("At the top", modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp)) { a.lab(LabCmd.Act("top")) }
            x.bpm?.let { MGap(12); ValueRows(listOf(Triple("Heart now", null, Fmt.bpm(it)))) }
        }
        else -> {
            T("Stand still and breathe easy", AirType.titleL)
            MGap()
            if (x.band) {
                ValueUnit(TrackMath.clock((x.afterTotal - x.afterS).coerceAtLeast(0).toLong()), "left of the 65 s after the top", AirType.numL)
                MGap()
                ProgressBar(x.afterS / x.afterTotal.toFloat())
            } else Note("Reading the air pressure at the top: 2 seconds.")
            MGap(12)
            ValueRows(listOfNotNull(
                Triple("Climb time", "from Go to your tap", "${Fmt.num(x.climbS, 1)} s"),
                x.bpm?.let { Triple("Heart now", null, Fmt.bpm(it)) },
                x.peak?.let { Triple("Peak so far", "the climb and the 30 s after", Fmt.bpm(it)) },
            ))
        }
    }
}

@Composable
private fun StairResult(r: StairRun, s: UiState, info: InfoText) {
    val w = r.watts
    if (r.problem != null || w == null) {
        ToneLine(r.problem ?: "Nothing kept.", Tone.WATCH)
        return
    }
    ValueUnit(Fmt.num(w, 0), "watts", AirType.numL)
    val earlier = s.lab.of(Stairs.KEY).filter { k -> s.lab.justKept.none { it.t == k.t && it.key == k.key } }
    earlier.maxByOrNull { it.value }?.let { Note("Your best before: ${Fmt.num(it.value, 0)} W, ${labWhen(it.t)}") }
    MGap(12)
    ValueRows(listOf(
        Triple("Height", if (r.fromPressure) "from the air pressure" else "${r.steps} steps of ${Fmt.num(r.stepCm, 0)} cm", "${Fmt.num(r.heightM ?: 0.0, 1)} m"),
        Triple("Time", "from Go to your tap at the top", "${Fmt.num(r.climbS, 1)} s"),
        Triple("Weight", null, Fmt.kg(r.kg ?: 0.0)),
        Triple("Peak heart rate", "the climb and the 30 s after", r.peak?.let { Fmt.bpm(it) } ?: "no band"),
        Triple("Drop in the minute after", "the peak minus 55 to 65 s after the top", r.drop?.let { "${Fmt.num(it, 0)} bpm" } ?: "–"),
    ))
    r.note?.let { MGap(); ToneLine(it, Tone.NEUTRAL) }
    WorkedOut(info)
}

// ---------------------------------------------------------------- S7 the walk-to-run plan

private const val RULE = "The rule: a walk straight after a run came back when your band's 15-second average got under the line before the walk ended. " +
    "A session passes when at least 2 of every 3 of those walks came back. Three passed sessions in a row move you up a week; a session that does not pass starts the week again."

private fun wrInfo(line: Int?) = InfoText(
    what = "An 8-week plan from walking to 30 minutes of running, three sessions a week, moved on by a fixed rule on your heart.",
    how = "Each session: a 5-minute walk, the week's run and walk blocks, a 5-minute walk; each change is called out (a buzz with Vibrate on, the app's sound with Sounds on, the voice coach's voice when it is on). " +
        "The line is where your zone 3 starts" + (line?.let { " ($it bpm)" } ?: "") + ". A walk straight after a run came back when the average of the band's readings over 15 seconds (8 readings or more) got under the line before the walk ended. " +
        "A session passes when at least 2 of every 3 of those walks came back; three passed sessions in a row move you up a week, and a session that does not pass starts the week again. " +
        "Walks with too few readings are left out; with readings in fewer than half of them the session is not judged. " +
        "Stop once every judged walk has ended (from the cool-down's start; in weeks 7 and 8, where the cool-down is the judged walk, " +
        "after its first ${WalkToRun.COOL_JUDGE_S / 60} minutes) keeps the session judged; an earlier stop changes nothing in the plan. " +
        "Pause stops the session's clock until Resume; after ${WalkToRun.PAUSE_MAX_MIN} minutes paused the session ends as a stop. " +
        "Started from Record a route with no recording running, the session starts one and stops it when it ends.",
    from = "Heart rate: your band, live. Time: this phone. Distance: the route you record, when one runs. Worked out on this phone.",
    good = "A common beginner progression, written out: your own heart sets the pace through it.",
)

private fun callWords(s: UiState): String {
    val ways = listOfNotNull(
        if (s.settings.haptics) "a buzz" else null,
        if (s.settings.sounds) "the app's sound" else null,
        if (s.out.on(PingKeys.H9)) "the voice coach's voice" else null,
    )
    val head = if (ways.isEmpty()) "Each change shows on screen only: Vibrate, Sounds and the voice coach are off." else "Each change is called out: ${ways.joinToString(", ")}."
    return head + if (!s.out.on(PingKeys.H9)) " Switch on the voice coach in Record a route to hear the calls spoken." else ""
}

/** The blocks of a session as a strip: filled = run, pale = walk, outlined = the block now (said in words too). */
@Composable
private fun BlockStrip(blocks: List<WalkBlock>, current: Int?) {
    val c = air
    val now = current?.takeIf { it < blocks.size }
    val words = "${blocks.count { it.run }} runs and ${blocks.count { !it.run }} walks" + (now?.let { ", now block ${it + 1} of ${blocks.size}" } ?: "")
    Row(Modifier.fillMaxWidth().height(28.dp).clip(Radius.sm).semantics { contentDescription = words }) {
        blocks.forEachIndexed { i, b ->
            Box(
                Modifier.weight(b.secs.toFloat()).fillMaxHeight().padding(end = if (i < blocks.lastIndex) 2.dp else 0.dp)
                    .background(if (b.run) c.accent else c.surface2)
                    .then(if (i == now) Modifier.border(3.dp, c.text) else Modifier),
            )
        }
    }
    MGap(4)
    Note("Filled: run · pale: walk" + if (now != null) " · outlined: now" else "")
}

private fun verdictPill(v: WalkVerdict): Pair<Tone, String> = when (v) {
    WalkVerdict.PASS -> Tone.GOOD to "Passed"
    WalkVerdict.REPEAT -> Tone.WATCH to "Repeat"
    WalkVerdict.NOT_JUDGED -> Tone.NEUTRAL to "Not judged"
    WalkVerdict.STOPPED -> Tone.NEUTRAL to "Stopped"
}

private fun nextWords(x: WalkSession): String = when {
    x.planDone -> "The plan is done: 30 minutes of running."
    x.verdict == WalkVerdict.PASS && x.weekAfter > x.week -> "On to week ${x.weekAfter}: its first session next."
    x.verdict == WalkVerdict.PASS -> "Next: week ${x.week}, session ${x.n + 1} of 3."
    x.verdict == WalkVerdict.REPEAT -> "Next: week ${x.week} again, from session 1 of 3."
    else -> "The plan stays at week ${x.week}, session ${x.n} of 3."
}

@Composable
private fun SessionRow(x: WalkSession, today: LocalDate, zone: ZoneId) {
    val known = x.walks.count { it.came != null }
    val came = x.walks.count { it.came == true }
    val what = when (x.verdict) {
        WalkVerdict.PASS, WalkVerdict.REPEAT -> "$came of $known walks came back"
        WalkVerdict.NOT_JUDGED -> if (x.line == null) "no heart zones" else "readings missing"
        WalkVerdict.STOPPED -> "stopped at ${TrackMath.clock(x.secs.toLong())}"
    }
    val sub = listOfNotNull(Fmt.date(mDay(x.t, zone), today), what, x.distM?.takeIf { it >= 10 }?.let { Fmt.dist(it) }).joinToString(" · ")
    ListRow("Week ${x.week} · session ${x.n}", sub, pill = verdictPill(x.verdict))
}

@Composable
private fun WrScreen(s: UiState) {
    val p = s.out.measure.walk
    val line = WalkToRun.line(s.zones)
    val info = wrInfo(line)
    LabFrame(
        "walkrun", s, info,
        blocked = if (line == null) "Your heart zones are not set, so the line (where zone 3 starts) is not known: set your age first." else null,
        intro = { WrIntro(s, p, line) },
        live = { run -> WrLive(run as? WalkRunRun ?: WalkRunRun()) },
        result = { run -> WrResult(run as? WalkRunRun ?: WalkRunRun(), info) },
    )
}

@Composable
private fun WrIntro(s: UiState, p: WalkPlan, line: Int?) {
    val nav = LocalNav.current
    val wk = p.nextWeek
    val blocks = WalkToRun.week(wk)
    MGap(12)
    if (p.done) { ToneLine("Plan done: 30 minutes of running reached. Sessions now repeat week 8.", Tone.GOOD); MGap(12) }
    ValueRows(listOfNotNull(
        Triple("This session", "week $wk of 8 · session ${p.nextN} of 3", "${WalkToRun.total(blocks) / 60} min"),
        Triple("Running in it", null, "${WalkToRun.running(blocks) / 60} min"),
        line?.let { Triple("The line", "where your zone 3 starts: a walk comes back under it", "under $it bpm") },
    ))
    MGap(12)
    T("The blocks", AirType.titleS)
    MGap()
    Note(WalkToRun.describe(wk))
    MGap()
    BlockStrip(blocks, null)
    MGap(12)
    Note(RULE)
    MGap()
    Note(callWords(s))
    MGap()
    // round 7 C-161: a pocket test: the screen is not held while it runs
    Note("Turn the screen off: it goes on.")
    MGap()
    Note(if (s.recording) "Recording a route now: its distance shows on the session." else "Start a recording in Record a route first and its distance shows on the session.")
    if (line == null) { MGap(); TextButton("Set your age") { nav.open("settings-body") } }
    TextButton("The whole plan") { nav.open(X412.ROUTE + R_PLAN) }
}

@Composable
private fun WrLive(x: WalkRunRun) {
    val a = LocalActs.current
    val b = x.blocks.getOrNull(x.index)
    val run = b?.run == true
    T("Week ${x.week} · session ${x.n} of 3", AirType.secondary, color = air.text2)
    MGap(4)
    T(if (b == null) "Done" else if (run) "Run" else "Walk", AirType.headline)
    // round 7 C-168: paused, the session's clock stands still
    if (x.paused) { MGap(4); ToneLine("Paused: the clock waits for you.", Tone.WATCH) }
    ValueUnit(TrackMath.clock(x.left.toLong()), if (run) "left in this run" else "left in this walk", AirType.numXL)
    MGap()
    ProgressBar(b?.let { 1f - x.left / it.secs.toFloat() } ?: 1f)
    MGap()
    Note(x.blocks.getOrNull(x.index + 1)?.let { "Next: ${if (it.run) "run" else "walk"} ${WalkToRun.span(it.secs)}" } ?: "Last block")
    MGap(12)
    BlockStrip(x.blocks, x.index)
    MGap(12)
    val cur = x.walks.lastOrNull()?.takeIf { it.block == x.index }
    val finished = x.walks.filter { it.block != x.index }
    val came = finished.count { it.came == true }
    val known = finished.count { it.came != null }
    val l = x.line
    val avg = x.avg15
    ValueRows(listOfNotNull(
        Triple("Heart now", null, x.bpm?.let { Fmt.bpm(it) } ?: "–"),
        Triple("Last 15 seconds", "the band's average" + if (l != null && avg != null) (if (avg < l) " · under the line" else " · not under the line") else "", avg?.let { Fmt.bpm(it) } ?: "–"),
        l?.let { Triple("The line", "where your zone 3 starts", "under $it bpm") },
        cur?.let { w -> Triple("This walk", null, if (w.came == true) "back at ${TrackMath.clock((w.atS ?: 0).toLong())}" else "not under yet") },
        Triple("Walks came back", "of the walks done", "$came of $known"),
        Triple("Session", "of ${TrackMath.clock(x.total.toLong())}", TrackMath.clock(x.secs.toLong())),
        x.distM?.let { Triple("Distance", "the route recording", Fmt.dist(it)) },
    ))
    x.call?.let { MGap(); Note("Last call: $it") }
    // round 7 C-161: the screen is not held for it (a pocket test); C-162: the recording it started stops with it
    MGap()
    Note(if (x.paused) "Resume when you go on. After 15 minutes paused, the session ends as a stop." else "Turn the screen off: it goes on.")
    if (x.stopsRec) { MGap(); Note("The recording started with the session and stops with it.") }
    // round 7 C-168: a traffic light or a shoelace no longer eats into a block
    MGap(12)
    if (x.paused) FilledButton("Resume", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("resume")) }
    else TonalButton("Pause", modifier = Modifier.fillMaxWidth()) { a.lab(LabCmd.Act("pause")) }
}

@Composable
private fun WrResult(x: WalkRunRun, info: InfoText) {
    val v = x.verdict ?: WalkVerdict.STOPPED
    val sess = WalkSession(0L, x.week, x.n, x.secs, v, x.walks, x.line, x.distM, x.weekAfter ?: x.week, x.planDone)
    val tone = when (v) { WalkVerdict.PASS -> Tone.GOOD; WalkVerdict.REPEAT -> Tone.WATCH; else -> Tone.NEUTRAL }
    T(when (v) { WalkVerdict.PASS -> "Passed"; WalkVerdict.REPEAT -> "Repeat the week"; WalkVerdict.NOT_JUDGED -> "Not judged"; WalkVerdict.STOPPED -> "Stopped" }, AirType.headline)
    MGap(4)
    ToneLine(WalkToRun.why(sess) + ".", tone)
    MGap()
    Note(nextWords(sess))
    if (x.walks.isNotEmpty()) {
        MGap(12)
        T("The walks after each run", AirType.titleS)
        MGap()
        RowGroup {
            x.walks.forEachIndexed { k, w ->
                if (k > 0) Divider()
                val runS = x.blocks.getOrNull(w.block - 1)?.secs ?: 0
                ListRow(
                    "Walk ${k + 1}",
                    "after a ${WalkToRun.span(runS)} run" + (w.low?.let { " · lowest 15-s average ${Fmt.bpm(it)}" } ?: ""),
                    when (w.came) { true -> Icons.Rounded.CheckCircle; false -> Icons.Rounded.RadioButtonUnchecked; null -> Icons.Rounded.Remove },
                    value = when (w.came) { true -> "back at ${TrackMath.clock((w.atS ?: 0).toLong())}"; false -> "not under"; null -> "no reading" },
                )
            }
        }
    }
    WrTrace(x)
    MGap(12)
    ValueRows(listOfNotNull(
        Triple("Session time", "of ${TrackMath.clock(x.total.toLong())}", TrackMath.clock(x.secs.toLong())),
        x.distM?.let { Triple("Distance", "the route recording", Fmt.dist(it)) },
    ))
    WorkedOut(info)
}

@Composable
private fun WrTrace(x: WalkRunRun) {
    if (x.trace.count { it != null } < 2) return
    val n = x.trace.size
    val shade = x.blocks.indices.filter { x.blocks[it].run }.map { i ->
        val a = WalkToRun.startOf(x.blocks, i) / 10
        a until (a + x.blocks[i].secs / 10)
    }.filter { it.first < n }
    MGap(12)
    Panel {
        AirChart(
            ChartData(
                ChartKind.LINE, x.trace, (0 until n).map { TrackMath.clock(it * 10L) }, (0 until n step 30).map { it to TrackMath.clock(it * 10L) },
                "bpm", { Fmt.bpm(it) }, "Your heart rate through the session in 10-second averages; the run blocks shaded; the flat line is the line.",
                goal = x.line?.toDouble(), goalLabel = x.line?.let { "line $it" }, shade = shade,
            ),
            null, null, plot = 160.dp,
        )
    }
    MGap(4)
    Note("Shaded: the run blocks. The flat line: where your zone 3 starts.")
}

@Composable
private fun WalkPlanScreen(s: UiState) {
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val p = s.out.measure.walk
    val line = WalkToRun.line(s.zones)
    DetailScreen("Walk-to-run plan", wrInfo(line)) {
        Section("Where you are") {
            if (p.done) { ToneLine("Plan done: 30 minutes of running reached.", Tone.GOOD); MGap(12) }
            ValueRows(listOf(
                Triple("The plan's week", if (p.done) "week 8 again, as often as you like" else "${p.passed} of 3 sessions passed in a row", "${p.nextWeek} of 8"),
                Triple("Next session", WalkToRun.describe(p.nextWeek), "${WalkToRun.total(WalkToRun.week(p.nextWeek)) / 60} min"),
            ))
            if (!s.past) { MGap(12); FilledButton("Start this week's session", modifier = Modifier.fillMaxWidth()) { nav.open("test:walkrun") } }
        }
        Section("The rule") {
            Note("$RULE Walks with too few readings are left out and said; with readings in fewer than half of them the session is not judged.")
            MGap()
            ValueRows(listOf(Triple("The line", "where your zone 3 starts, from your heart zones: a walk comes back under it", line?.let { "under $it bpm" } ?: "not set")))
        }
        Section("The 8 weeks") {
            RowGroup {
                (1..WalkToRun.WEEKS).forEach { w ->
                    if (w > 1) Divider()
                    val b = WalkToRun.week(w)
                    ListRow(
                        "Week $w · ${WalkToRun.running(b) / 60} min running",
                        WalkToRun.describe(w) + " · ${WalkToRun.total(b) / 60} min in all",
                        pill = when { p.done || w < p.week -> Tone.GOOD to "Done"; w == p.week -> Tone.NEUTRAL to "Now"; else -> null },
                    )
                }
            }
            MGap()
            Note("A common beginner progression, written out: the running rises from 8 to 30 minutes, three sessions a week.")
        }
        Section("Sessions") {
            if (p.sessions.isEmpty()) { EmptyBlock("Your sessions show here, each with how many walks came back."); return@Section }
            RowGroup {
                p.sessions.reversed().take(20).forEachIndexed { i, x ->
                    if (i > 0) Divider()
                    SessionRow(x, today, clock.zone)
                }
            }
        }
    }
}

/** Workouts, near the end: S7 the plan's week, the next session and the last sessions (a past day: that day's sessions). */
@Composable
fun WalkRunSection(s: UiState) {
    val nav = LocalNav.current
    val clock = LocalClock.current
    val today = LocalDate.now(clock)
    val p = s.out.measure.walk
    val past = s.hist.past?.date
    if (past != null) {
        val those = p.sessions.filter { mDay(it.t, clock.zone) == past }
        if (those.isEmpty()) return
        Section("Walk-to-run plan") {
            RowGroup { those.forEachIndexed { i, x -> if (i > 0) Divider(); SessionRow(x, today, clock.zone) } }
        }
        return
    }
    val wk = p.nextWeek
    Section("Walk-to-run plan", wrInfo(WalkToRun.line(s.zones))) {
        RowGroup {
            ListRow(
                if (p.done) "Plan done" else "Week ${p.week} of 8",
                if (p.done) "30 minutes of running reached · week 8 again as you like" else "${p.passed} of 3 sessions passed in a row this week",
                Icons.AutoMirrored.Rounded.DirectionsRun, chevron = true,
            ) { nav.open(X412.ROUTE + R_PLAN) }
            Divider()
            ListRow(
                "Next session · week $wk, ${p.nextN} of 3",
                "${WalkToRun.describe(wk)} · ${WalkToRun.total(WalkToRun.week(wk)) / 60} min",
                chevron = true,
            ) { nav.open("test:walkrun") }
            p.sessions.reversed().take(3).forEach { x -> Divider(); SessionRow(x, today, clock.zone) }
        }
        if (p.sessions.isEmpty()) {
            MGap()
            Note("8 weeks from walking to 30 minutes of running, three sessions a week. Your heart in the walks decides when you move up.")
        }
    }
}

/** Record a route, under Start / Stop recording: S7 run this week's session with the recording (rows, no Section). */
@Composable
fun WalkRunRecordRow(s: UiState) {
    if (s.past) return
    val a = LocalActs.current
    val nav = LocalNav.current
    val run = s.lab.run as? WalkRunRun
    val live = run != null && s.lab.running
    if (s.lab.running && !live) return
    MGap()
    RowGroup {
        if (run != null && live) {
            val b = run.blocks.getOrNull(run.index)
            ListRow(
                (if (b?.run == true) "Run" else "Walk") + " · ${TrackMath.clock(run.left.toLong())} left",
                listOfNotNull("Week ${run.week}, session ${run.n} of 3", run.bpm?.let { Fmt.bpm(it) }, run.line?.let { "the line: under $it bpm" }, run.distM?.let { Fmt.dist(it) }).joinToString(" · "),
                Icons.AutoMirrored.Rounded.DirectionsRun, chevron = true,
            ) { nav.open("test:walkrun") }
        } else {
            val p = s.out.measure.walk
            val band = s.connected && s.bpm != null
            val line = WalkToRun.line(s.zones)
            val wk = p.nextWeek
            // round 7 C-162: Lab's own gate, said before anything starts; the session starts the recording itself (only
            // once Lab has let it start) and stops it with the session, and leaves one already running alone
            val gate = LabGate.refusal("walkrun", s.out.guard.sim, false, true, true)
            ListRow(
                "Run this week's session with this recording",
                when {
                    gate != null -> gate
                    !band -> "Connect your band first: the plan reads its live heart rate."
                    line == null -> "Set your age first: the line is where your zone 3 starts."
                    else -> "Week $wk, session ${p.nextN} of 3 · ${WalkToRun.total(WalkToRun.week(wk)) / 60} min" + if (!s.recording) " · starts the recording and stops it with the session" else ""
                },
                Icons.AutoMirrored.Rounded.DirectionsRun, chevron = true,
            ) {
                if (gate == null && band && line != null) a.lab(LabCmd.Start("walkrun", WalkRec.ARG))
                else nav.open("test:walkrun")
            }
        }
    }
}
