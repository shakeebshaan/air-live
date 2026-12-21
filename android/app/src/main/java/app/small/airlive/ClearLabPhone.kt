package app.small.airlive

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.telephony.TelephonyManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Battery5Bar
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.rounded.WavingHand
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Air Live 4.1, the phone's own sensors on screen: the C9 steady hand, C10 balance, C11 jump and C8 walk quality test
 * screens, C6 stairs and C12 compass live on Phone sensors, C14 the sensor lab, and C5 phone against band on Steps.
 * Every number is a rough phone measure and says so; heart values are the band's.
 */

/** Made-up live readings for the renders (the real screens read the sensors themselves). */
internal data class PhoneSample(
    val stairs: StairsUi? = null,
    /** True heading in degrees and the compass's accuracy (SensorManager.SENSOR_STATUS_*). */
    val heading: Double? = null,
    val headingAcc: Int = SensorManager.SENSOR_STATUS_ACCURACY_HIGH,
    val counter: List<CounterSample>? = null,
    /** Sensor type -> its values; -> its last readings' sizes (the sparkline). */
    val values: Map<Int, FloatArray> = emptyMap(),
    val hist: Map<Int, List<Double>> = emptyMap(),
    /** The phone's sensors: type and name. */
    val sensors: List<Pair<Int, String>> = emptyList(),
    val battery: BatteryNow? = null,
    /** Mobile signal, 0 (none) to 4 bars. */
    val signal: Int? = null,
)

internal data class BatteryNow(val pct: Int?, val charging: Boolean, val tempC: Double?, val volts: Double?)

internal val LocalPhoneSample = staticCompositionLocalOf<PhoneSample?> { null }

// ---------------------------------------------------------------- small helpers

@Composable
private fun PGap(h: Int = 12) = Spacer(Modifier.height(h.dp))

@Composable
private fun PSub(text: String) = T(text, AirType.titleS, Modifier.padding(top = 16.dp, bottom = 8.dp))

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PStats(items: List<Pair<String, String>>) {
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

private fun missing(s: UiState, p: Perm): Boolean = PermLogic.applies(p, s.setup.snap.sdk) && !PermLogic.on(p, s.setup.snap)

private fun noSensor(s: UiState, type: Int): String? =
    if (LabSensors.has(s, type)) null else "This phone has no ${LabSensors.name(type)} sensor, so this test cannot run here."

/** Wall time of a sensor reading (its own clock is time since the phone started). */
private fun wallOf(e: SensorEvent): Long = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - e.timestamp) / 1_000_000

/** Listens to [types] while on screen (never in renders). */
@Composable
private fun Listen(types: IntArray, rateUs: Int, onAccuracy: (Int, Int) -> Unit = { _, _ -> }, onEvent: (SensorEvent) -> Unit) {
    val ctx = LocalContext.current
    if (LocalInspectionMode.current) return
    val ev by rememberUpdatedState(onEvent)
    val acc by rememberUpdatedState(onAccuracy)
    val started = rememberStarted() // C-13: registered only while the app is on screen
    DisposableEffect(types.toList(), rateUs, started) {
        if (!started) return@DisposableEffect onDispose {}
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val l = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) = ev(e)
            override fun onAccuracyChanged(s: Sensor?, a: Int) { s?.let { acc(it.type, a) } }
        }
        types.forEach { t -> sm?.getDefaultSensor(t)?.let { sm.registerListener(l, it, rateUs) } }
        onDispose { sm?.unregisterListener(l) }
    }
}

/** The middle of the earlier results (the one just kept left out), from 3 tries on. */
private fun usual(s: UiState, key: String): Pair<Double, Int>? {
    val earlier = s.lab.of(key).filter { r -> s.lab.justKept.none { it.t == r.t && it.key == r.key } }.map { it.value }.sorted()
    if (earlier.size < 3) return null
    val m = if (earlier.size % 2 == 1) earlier[earlier.size / 2] else (earlier[earlier.size / 2 - 1] + earlier[earlier.size / 2]) / 2
    return m to earlier.size
}

@Composable
private fun VsUsual(s: UiState, key: String, value: Double, unit: String, near: Double, higherBetter: Boolean = true) {
    val u = usual(s, key)
    if (u == null) {
        val n = s.lab.of(key).size - s.lab.justKept.count { it.key == key }
        Note(if (n <= 0) "Your first try: the next ones compare with it." else "Your usual shows from your 4th try.")
        return
    }
    val (m, n) = u
    val d = value - m
    val sfx = if (unit.isEmpty()) "" else " $unit"
    val tone = when {
        abs(d) < near -> Tone.NEUTRAL
        (d > 0) == higherBetter -> Tone.GOOD
        else -> Tone.WATCH
    }
    val words = if (abs(d) < near) "About your usual" else "${Fmt.num(abs(d))}$sfx ${if (d > 0) "above" else "below"} your usual"
    ToneLine("$words (${Fmt.num(m)}$sfx, the middle of your $n earlier tries)", tone)
}

/** A live trace of 0.1 s values (mg) with its axes. */
@Composable
private fun MgTrace(trace: List<Double>, totalS: Int, what: String) {
    if (trace.size < 2) return
    var sel by remember { mutableStateOf<Int?>(null) }
    val n = totalS * 10
    val values = List(n) { trace.getOrNull(it) }
    AirChart(
        ChartData(
            ChartKind.LINE, values, List(n) { "${Fmt.num(it / 10.0, 1)} s" },
            (0..totalS step (if (totalS > 20) 10 else 5)).map { (it * 10).coerceAtMost(n - 1) to "$it s" }, "mg", { "${Fmt.num(it, 1)} mg" },
            "$what in each tenth of a second, in mg; the highest ${Fmt.num(trace.max(), 1)} mg.", yMin = 0.0,
        ),
        sel, { sel = it }, plot = 140.dp,
    )
}

@Composable
private fun Countdown(phase: PhonePhase, left: Int, total: Int, ready: String, go: String) {
    if (phase == PhonePhase.READY) {
        ValueUnit("$left", "s", AirType.numL)
        Note(ready)
    } else {
        ValueUnit(TrackMath.clock(left.toLong()), "left", AirType.numL)
        PGap(8)
        ProgressBar(1f - left / total.toFloat())
        PGap(4)
        Note(go)
    }
}

// ---------------------------------------------------------------- C9 steady hand

private fun steadyInfo(r: SteadyRun?) = InfoText(
    what = "How still you held the phone for 15 seconds, as a score out of 100.",
    how = "Shake = the accelerometer's movement once its slow drift (a 0.3 s average) is taken away, as RMS in mg (thousandths of " +
        "g). Score = 100 − 2 for each mg above the sensor's own noise (2 mg)." +
        (if (r?.score != null) " This try: shake ${Fmt.num(r.rmsMg!!, 1)} mg, so 100 − 2 × (${Fmt.num(r.rmsMg, 1)} − 2) = ${r.score}." else ""),
    from = "This phone's accelerometer" + (if ((r?.hz ?: 0) > 0) ", ${r!!.hz} readings a second" else "") + ". Worked out on this phone.",
    good = "Rough: phones' sensors differ, so compare tries on this phone only. Tag a try to compare fresh against tired, or before and after coffee.",
)

@Composable
fun SteadyScreen(s: UiState) {
    val a = LocalActs.current
    val run = s.lab.run as? SteadyRun
    val tag = s.lab.prefs["steady.tag"]?.takeIf { it in SteadyTest.TAGS }
    LabFrame(
        "steady", s, steadyInfo(run), blocked = noSensor(s, Sensor.TYPE_ACCELEROMETER),
        intro = {
            PGap()
            T("Hold the phone in one hand, arm out in front of you, as still as you can. It starts at the tick after 3 seconds; hold until the chime.", AirType.body)
            PSub("Tag this try")
            ChoiceChips(listOf("None") + SteadyTest.TAGS, tag?.let { SteadyTest.TAGS.indexOf(it) + 1 } ?: 0) { i ->
                a.lab(LabCmd.Pref("steady.tag", if (i == 0) null else SteadyTest.TAGS[i - 1]))
            }
        },
        live = { r ->
            val x = r as? SteadyRun ?: SteadyRun()
            Countdown(x.phase, x.left, if (x.phase == PhonePhase.READY) SteadyTest.READY_S else SteadyTest.HOLD_S, "Get ready: hold the phone out in front of you.", "Hold still")
            if (x.phase == PhonePhase.GO) {
                PGap()
                PStats(listOf("Shake now" to (x.nowMg?.let { "${Fmt.num(it, 1)} mg" } ?: "–")))
                PGap()
                MgTrace(x.trace, SteadyTest.HOLD_S, "The phone's shake")
            }
        },
        result = { r ->
            val x = r as? SteadyRun ?: SteadyRun()
            if (x.score == null) { ToneLine(x.problem ?: "Nothing kept.", Tone.WATCH); return@LabFrame }
            ValueUnit("${x.score}", "out of 100")
            PGap(8)
            VsUsual(s, "lab.steady", x.score.toDouble(), "", 3.0)
            if (x.rmsMg!! < SteadyTest.NOISE_MG) Note("As still as the sensor can feel. A hand is rarely this still: was the phone resting on something?")
            PGap()
            ValueRows(listOfNotNull(
                Triple("Shake", "RMS, slow drift taken away", "${Fmt.num(x.rmsMg, 1)} mg"),
                Triple("Readings", null, "${x.hz} a second"),
                x.tag.takeIf { it.isNotEmpty() }?.let { Triple("Tag", null, it) },
            ))
            PGap()
            MgTrace(x.trace, SteadyTest.HOLD_S, "The phone's shake")
            LabWorkedOut(steadyInfo(x))
        },
        below = { ByTag(s, "lab.steady", "By tag", ::tagOf) },
    )
}

private fun tagOf(r: LabResult): String? = r.extra.split(';').map { it.trim() }.firstOrNull { it in SteadyTest.TAGS }
private fun legOf(r: LabResult): String? = r.extra.split(';').map { it.trim() }.firstOrNull { it.endsWith(" leg") }?.removeSuffix(" leg")

/** The average score of each tag (or leg), from 2 tags with results on. */
@Composable
private fun ByTag(s: UiState, key: String, title: String, of: (LabResult) -> String?) {
    val groups = s.lab.of(key).mapNotNull { r -> of(r)?.let { it to r.value } }.groupBy({ it.first }, { it.second })
    if (groups.size < 2) return
    Section(title) {
        ValueRows(groups.entries.sortedByDescending { it.value.average() }.map { (k, v) ->
            Triple(k, "${v.size} ${if (v.size == 1) "try" else "tries"}", Fmt.num(v.average()))
        })
    }
}

// ---------------------------------------------------------------- C10 balance

private fun balanceInfo(r: BalanceRun?) = InfoText(
    what = "How much your upper body swayed while you stood on one leg for 30 seconds, as a score out of 100.",
    how = "Sway = the RMS of the phone's sideways and front-back acceleration about its 30-second average (tilting counts too), in mg. " +
        "Score = 100 − 1 for each mg above 3 mg. Jolts over 300 mg (a foot down, a hop) are counted apart." +
        (if (r?.score != null) " This try: sway ${Fmt.num(r.swayMg!!, 1)} mg, so 100 − (${Fmt.num(r.swayMg, 1)} − 3) = ${r.score}; ${r.jolts} ${if (r.jolts == 1) "jolt" else "jolts"}." else ""),
    from = "This phone's accelerometer" + (if ((r?.hz ?: 0) > 0) ", ${r!!.hz} readings a second" else "") + ". Worked out on this phone.",
    good = "Rough: the phone at your chest feels your upper body, not your feet. Hold it the same way each time and compare yourself with yourself.",
)

@Composable
fun BalanceScreen(s: UiState) {
    val a = LocalActs.current
    val run = s.lab.run as? BalanceRun
    val leg = s.lab.prefs["balance.leg"]?.takeIf { it in BalanceTest.LEGS }
    LabFrame(
        "balance", s, balanceInfo(run), blocked = noSensor(s, Sensor.TYPE_ACCELEROMETER),
        intro = {
            PGap()
            T("Hold the phone flat against your chest with both hands. At the tick, lift one foot and stand still for 30 seconds; the chime ends it. Stand near a wall or a chair.", AirType.body)
            PSub("Standing on")
            ChoiceChips(listOf("Not saying") + BalanceTest.LEGS.map { "$it leg" }, leg?.let { BalanceTest.LEGS.indexOf(it) + 1 } ?: 0) { i ->
                a.lab(LabCmd.Pref("balance.leg", if (i == 0) null else BalanceTest.LEGS[i - 1]))
            }
        },
        live = { r ->
            val x = r as? BalanceRun ?: BalanceRun()
            Countdown(x.phase, x.left, if (x.phase == PhonePhase.READY) BalanceTest.READY_S else BalanceTest.HOLD_S, "Phone at your chest; lift one foot at the tick.", "Stand on one leg")
            if (x.phase == PhonePhase.GO) {
                PGap()
                PStats(listOf("Sway so far" to (x.swayMg?.let { "${Fmt.num(it, 1)} mg" } ?: "–"), "Jolts" to "${x.jolts}"))
                PGap()
                MgTrace(x.trace, BalanceTest.HOLD_S, "Your sway")
            }
        },
        result = { r ->
            val x = r as? BalanceRun ?: BalanceRun()
            if (x.score == null) { ToneLine(x.problem ?: "Nothing kept.", Tone.WATCH); return@LabFrame }
            ValueUnit("${x.score}", "out of 100")
            PGap(8)
            VsUsual(s, "lab.balance", x.score.toDouble(), "", 3.0)
            if (x.jolts > 0) Note("${x.jolts} big ${if (x.jolts == 1) "jolt" else "jolts"}: a foot down or a hop shows as one.")
            PGap()
            ValueRows(listOfNotNull(
                Triple("Sway", "RMS across gravity, about the average", "${Fmt.num(x.swayMg!!, 1)} mg"),
                Triple("Jolts", "over 300 mg", "${x.jolts}"),
                x.leg.takeIf { it.isNotEmpty() }?.let { Triple("Standing on", null, "$it leg") },
            ))
            PGap()
            MgTrace(x.trace, BalanceTest.HOLD_S, "Your sway")
            LabWorkedOut(balanceInfo(x))
        },
        below = { ByTag(s, "lab.balance", "Left against right", ::legOf) },
    )
}

// ---------------------------------------------------------------- C11 jump height

private fun jumpInfo(r: JumpRun?) = InfoText(
    what = "How high you jumped, from your time in the air.",
    how = "In the air the phone falls with you, so its accelerometer reads near 0 g. Time in the air t = from the reading's drop " +
        "below 0.5 g to its rise back above it. A jump counts only with a push before it, a real fall and a landing thump. Height = g × t² ÷ 8, " +
        "the flight-time formula jump mats use." +
        (r?.best?.let { " Best this try: ${fmt2(it.flightS)} s in the air, so 9.81 × ${fmt2(it.flightS)}² ÷ 8 = ${Fmt.num(it.cm, 1)} cm." } ?: ""),
    from = "This phone's accelerometer, in your pocket. Worked out on this phone.",
    good = "Rough: a loose pocket and landing with bent knees both add time in the air. Land the same way each time and compare yourself with yourself.",
)

@Composable
fun JumpScreen(s: UiState) {
    val run = s.lab.run as? JumpRun
    LabFrame(
        "jump", s, jumpInfo(run), blocked = noSensor(s, Sensor.TYPE_ACCELEROMETER),
        intro = {
            PGap()
            T("Put the phone in a front trouser pocket. After the tick, jump straight up and land on both feet with straight legs: up to 3 jumps in 10 seconds. The best counts.", AirType.body)
            PGap(); Note("Turn the screen off: it goes on.") // round 7 C-161
        },
        live = { r ->
            val x = r as? JumpRun ?: JumpRun()
            Countdown(x.phase, x.left, if (x.phase == PhonePhase.READY) JumpTest.READY_S else JumpTest.GO_S, "Phone in your pocket; jump after the tick.", "Jump now")
            if (x.jumps.isNotEmpty()) { PGap(); JumpRows(x) }
        },
        result = { r ->
            val x = r as? JumpRun ?: JumpRun()
            val b = x.best
            if (b == null) { ToneLine(x.problem ?: "Nothing kept.", Tone.WATCH); x.note?.let { Note(it) }; return@LabFrame }
            ValueUnit(Fmt.num(b.cm, 1), "cm")
            PGap(8)
            VsUsual(s, "lab.jump", (b.cm * 10).roundToInt() / 10.0, "cm", 2.0)
            PGap()
            JumpRows(x)
            x.note?.let { PGap(8); Note(it) }
            LabWorkedOut(jumpInfo(x))
        },
    )
}

@Composable
private fun JumpRows(x: JumpRun) {
    val best = x.best
    ValueRows(x.jumps.mapIndexed { i, j ->
        Triple("Jump ${i + 1}" + if (j == best && x.jumps.size > 1) " · best" else "", "${fmt2(j.flightS)} s in the air", "${Fmt.num(j.cm, 1)} cm")
    })
}

// ---------------------------------------------------------------- C8 walk quality

private fun gaitInfo(r: GaitRun?) = InfoText(
    what = "How even your steps are, and how alike your left and right steps are, from a minute of walking.",
    how = "The size of the phone's acceleration repeats with every stride. Evenness = how alike each stride is to the next (the " +
        "autocorrelation at one stride, the method of Moe-Nilssen and Helbostad, 2004), from 0 to 100 %. Left against right = the " +
        "same at one step, over the stride's; shown only when the other leg's steps reach the pocket clearly." +
        (if (r?.evenness != null) " This walk: stride ${fmt2(r.strideS!!)} s, autocorrelation ${fmt2(r.ad2!!)} at one stride, ${fmt2(r.ad1!!)} at one step." else ""),
    from = "This phone's accelerometer in your pocket" + (if (r?.spmFromMotion == false) " and its step counter" else "") + ". Worked out on this phone.",
    good = "Rough: a loose pocket, a turn or a stop lowers it. Walk the same straight, level path each time and compare yourself with yourself. Not a medical test.",
)

@Composable
fun GaitScreen(s: UiState) {
    val run = s.lab.run as? GaitRun
    LabFrame(
        "gait", s, gaitInfo(run), blocked = noSensor(s, Sensor.TYPE_ACCELEROMETER),
        intro = {
            PGap()
            T("Put the phone in a trouser pocket. At the buzz, walk at your usual pace on a straight, level path for a minute; a double buzz ends it.", AirType.body)
            PGap(); Note("Turn the screen off: it goes on.") // round 7 C-161
        },
        live = { r ->
            val x = r as? GaitRun ?: GaitRun()
            Countdown(x.phase, x.left, if (x.phase == PhonePhase.READY) GaitTest.READY_S else GaitTest.GO_S, "Phone in your pocket; walk at the buzz.", "Keep walking")
            if (x.phase == PhonePhase.GO) {
                PGap()
                PStats(listOfNotNull("Steps" to "${x.steps}", x.spm?.let { "Steps a minute" to "$it" }))
            }
        },
        result = { r ->
            val x = r as? GaitRun ?: GaitRun()
            val e = x.evenness
            if (e == null) { ToneLine(x.problem ?: "Nothing kept.", Tone.WATCH); return@LabFrame }
            ValueUnit("$e", "% even")
            PGap(8)
            VsUsual(s, "lab.gait", e.toDouble(), "%", 3.0)
            PGap()
            ValueRows(listOf(
                Triple("Left against right", null, x.symmetry?.let { "$it %" } ?: "Unclear"),
                Triple("Steps a minute", if (x.spmFromMotion) "from the motion" else "from the step counter", x.spm?.toString() ?: "–"),
                Triple("Stride", "one left and one right step", "${fmt2(x.strideS!!)} s"),
            ))
            if (x.symmetry == null) { PGap(8); Note("Left against right is left out: the other leg's steps barely reached the phone in this pocket.") }
            LabWorkedOut(gaitInfo(x))
        },
    )
}

// ---------------------------------------------------------------- C14 sensor lab

private class Instrument(val type: Int, val title: String, val icon: ImageVector, val main: (FloatArray) -> String, val detail: (FloatArray) -> String?, val size: (FloatArray) -> Double)

private fun mag(v: FloatArray, n: Int = 3): Double = sqrt((0 until minOf(n, v.size)).sumOf { (v[it] * v[it]).toDouble() })
private fun xyz(v: FloatArray, unit: String, dec: Int = 2): String = if (v.size < 3) "" else "x ${Fmt.num(v[0].toDouble(), dec)} · y ${Fmt.num(v[1].toDouble(), dec)} · z ${Fmt.num(v[2].toDouble(), dec)} $unit"

private val INSTRUMENTS = listOf(
    Instrument(Sensor.TYPE_ACCELEROMETER, "Motion", Icons.Rounded.Vibration, { "${Fmt.num(mag(it) / GRAV, 2)} g" }, { xyz(it, "m/s²") }, { mag(it) }),
    Instrument(Sensor.TYPE_LINEAR_ACCELERATION, "Movement, gravity removed", Icons.Rounded.WavingHand, { "${Fmt.num(mag(it), 2)} m/s²" }, { xyz(it, "m/s²") }, { mag(it) }),
    Instrument(Sensor.TYPE_GRAVITY, "Gravity", Icons.Rounded.Vibration,
        { v -> val g = mag(v); if (g < 0.1 || v.size < 3) "–" else "${Math.toDegrees(acos((v[2] / g).coerceIn(-1.0, 1.0))).roundToInt()}° tilt" }, { xyz(it, "m/s²") }, { mag(it) }),
    Instrument(Sensor.TYPE_GYROSCOPE, "Rotation", Icons.Rounded.Sync, { "${Math.toDegrees(mag(it)).roundToInt()}°/s" }, { xyz(it, "rad/s") }, { mag(it) }),
    Instrument(Sensor.TYPE_ROTATION_VECTOR, "Orientation", Icons.Rounded.Explore, { v -> orientation(v)?.let { "${it.first.roundToInt()}° ${CompassMath.point(it.first)}" } ?: "–" },
        { v -> orientation(v)?.let { "pitch ${it.second.roundToInt()}° · roll ${it.third.roundToInt()}° (magnetic north)" } }, { v -> orientation(v)?.first ?: 0.0 }),
    Instrument(Sensor.TYPE_MAGNETIC_FIELD, "Magnetic field", Icons.Rounded.Explore, { "${Fmt.num(mag(it), 1)} µT" }, { xyz(it, "µT", 1) + " · the Earth's own is 25–65 µT" }, { mag(it) }),
    Instrument(Sensor.TYPE_PRESSURE, "Air pressure", Icons.Rounded.Air, { "${Fmt.num(it[0].toDouble(), 1)} hPa" },
        { "about ${Fmt.num(StairCounter.altitude(it[0].toDouble()))} m above sea level (standard air; weather moves it)" }, { it[0].toDouble() }),
    Instrument(Sensor.TYPE_LIGHT, "Light", Icons.Rounded.LightMode, { "${Fmt.count(it[0])} lux" }, { null }, { it[0].toDouble() }),
    Instrument(Sensor.TYPE_PROXIMITY, "Proximity", Icons.Rounded.WavingHand, { if (it[0] < 1f) "Near" else "Far" }, { "${Fmt.num(it[0].toDouble(), 1)} cm (most phones say only near or far)" }, { it[0].toDouble() }),
    Instrument(Sensor.TYPE_AMBIENT_TEMPERATURE, "Air temperature", Icons.Rounded.Memory, { "${Fmt.num(it[0].toDouble(), 1)} °C" }, { null }, { it[0].toDouble() }),
    Instrument(Sensor.TYPE_RELATIVE_HUMIDITY, "Humidity", Icons.Rounded.Air, { "${it[0].roundToInt()} %" }, { null }, { it[0].toDouble() }),
)

/** Azimuth, pitch, roll in degrees from a rotation vector (magnetic north). */
private fun orientation(v: FloatArray): Triple<Double, Double, Double>? {
    if (v.size < 3) return null
    val r = FloatArray(9)
    val o = FloatArray(3)
    return try {
        SensorManager.getRotationMatrixFromVector(r, if (v.size > 4) v.copyOf(4) else v)
        SensorManager.getOrientation(r, o)
        Triple(CompassMath.norm(Math.toDegrees(o[0].toDouble())), Math.toDegrees(o[1].toDouble()), Math.toDegrees(o[2].toDouble()))
    } catch (_: Exception) { null }
}

/** C14: every sensor of this phone as a live instrument. */
@Composable
fun SensorLabScreen(s: UiState) {
    val sample = LocalPhoneSample.current
    val ctx = LocalContext.current
    val inspect = LocalInspectionMode.current
    val still = LocalStill.current
    val vals = remember { HashMap<Int, FloatArray>() }
    val hist = remember { HashMap<Int, ArrayDeque<Double>>() }
    var tick by remember { mutableIntStateOf(0) }
    val sm = remember(ctx) { if (inspect) null else ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    val present = remember(sm, sample) {
        sample?.sensors ?: sm?.getSensorList(Sensor.TYPE_ALL)?.map { it.type to it.name }.orEmpty()
    }
    val types = present.map { it.first }.toSet()
    Listen(INSTRUMENTS.map { it.type }.filter { it in types }.toIntArray(), SensorManager.SENSOR_DELAY_UI) { e -> vals[e.sensor.type] = e.values.copyOf() }
    val started = rememberStarted() // C-13: the instruments' sampling stops with the screen
    LaunchedEffect(inspect, still, started) {
        if (inspect || !started) return@LaunchedEffect
        while (true) {
            delay(250)
            for (ins in INSTRUMENTS) vals[ins.type]?.let { v -> hist.getOrPut(ins.type) { ArrayDeque() }.apply { addLast(ins.size(v)); while (size > 40) removeFirst() } }
            tick++
        }
    }
    var battery by remember { mutableStateOf<BatteryNow?>(null) }
    var signal by remember { mutableStateOf<Int?>(null) }
    // 5.1.3: read only while Air Live is on screen (the loop went on every 5 s after the screen went off)
    LaunchedEffect(inspect, started) {
        if (inspect || !started) return@LaunchedEffect
        while (true) {
            battery = withContext(Dispatchers.IO) { readBattery(ctx) }
            signal = readSignal(ctx)
            delay(5_000)
        }
    }
    val info = InfoText(
        what = "Every sensor this phone has, each read live while this screen is open.",
        how = "Each row shows the sensor's own numbers as the phone reports them, a few times a second, with its last 10 seconds as a line. " +
            "Nothing here is kept or sent.",
        from = "This phone's sensors, its satellite receiver, battery and mobile signal.",
        good = "Phones differ: some have no barometer, thermometer or step counter.",
    )
    DetailScreen("Sensor lab", info) {
        if (tick < 0) return@DetailScreen // reading the beat redraws the instruments 4 times a second
        Section("Live instruments") {
            val shown = INSTRUMENTS.filter { it.type in types || sample?.values?.containsKey(it.type) == true }
            if (shown.isEmpty()) { EmptyBlock("This phone reports none of these sensors."); return@Section }
            RowGroup {
                shown.forEachIndexed { i, ins ->
                    if (i > 0) Divider(56.dp)
                    val v = sample?.values?.get(ins.type) ?: vals[ins.type]
                    val h = sample?.hist?.get(ins.type) ?: hist[ins.type]?.toList().orEmpty()
                    InstrumentRow(ins, v, h)
                }
            }
            val missingNames = INSTRUMENTS.filter { it.type !in types && sample?.values?.containsKey(it.type) != true }.map { it.title.lowercase() }
            if (missingNames.isNotEmpty()) { PGap(8); Note("Not on this phone: ${missingNames.joinToString(", ")}.") }
        }
        Section("Satellites") {
            val sats = s.trail.sats
            if (sats.isEmpty()) { EmptyBlock("Shows while GPS is on: during a recording, or with Trail on."); return@Section }
            val used = sats.count { it.used }
            PStats(listOf("In view" to "${sats.size}", "Used for the fix" to "$used", "Strongest" to "${sats.maxOf { it.cn0 }.roundToInt()} dB-Hz"))
            PGap(8)
            Note(sats.groupBy { Sky.name(it.con) }.entries.sortedByDescending { it.value.size }.joinToString(" · ") { "${it.key} ${it.value.size}" })
            s.accuracyM?.let { Note("Location accurate to about ${it.roundToInt()} m.") }
        }
        Section("Battery and signal") {
            val b = sample?.battery ?: battery
            val sig = sample?.signal ?: signal
            RowGroup {
                ListRow("Battery", b?.let { listOfNotNull(if (it.charging) "Charging" else "Not charging", it.tempC?.let { t -> "${Fmt.num(t, 1)} °C" }, it.volts?.let { v -> "${Fmt.num(v, 2)} V" }).joinToString(" · ") },
                    Icons.Rounded.Battery5Bar, value = (b?.pct ?: s.phone.battery)?.let { Fmt.pct(it) } ?: "–")
                Divider(56.dp)
                ListRow("Mobile signal", if (sig == null) "Not reported by this phone" else "0 to 4 bars", Icons.Rounded.SignalCellularAlt, value = sig?.let { "$it of 4" } ?: "–")
            }
        }
        Section("All sensors on this phone") {
            if (present.isEmpty()) { EmptyBlock("This phone lists no sensors."); return@Section }
            var all by remember { mutableStateOf(false) }
            val list = if (all) present else present.take(10)
            RowGroup {
                list.forEachIndexed { i, (type, name) ->
                    if (i > 0) Divider()
                    ListRow(name, typeName(type))
                }
            }
            if (present.size > 10) { PGap(8); TextButton(if (all) "Show fewer" else "Show all ${present.size}") { all = !all } }
        }
    }
}

@Composable
private fun InstrumentRow(ins: Instrument, v: FloatArray?, h: List<Double>) {
    Row(Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.material3.Icon(ins.icon, null, Modifier.size(24.dp), tint = air.text2)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f)) {
            T(ins.title, AirType.bodyStrong)
            T(if (v == null) "Waiting for a reading…" else ins.main(v), AirType.num)
            v?.let { ins.detail(it) }?.let { Note(it) }
        }
        if (h.size >= 2) {
            Spacer(Modifier.width(12.dp))
            Sparkline(h, Modifier.size(80.dp, 36.dp))
        }
    }
}

private fun typeName(type: Int): String = when (type) {
    Sensor.TYPE_ACCELEROMETER -> "Accelerometer"
    Sensor.TYPE_ACCELEROMETER_UNCALIBRATED -> "Accelerometer, raw"
    Sensor.TYPE_LINEAR_ACCELERATION -> "Movement, gravity removed"
    Sensor.TYPE_GRAVITY -> "Gravity"
    Sensor.TYPE_GYROSCOPE -> "Gyroscope"
    Sensor.TYPE_GYROSCOPE_UNCALIBRATED -> "Gyroscope, raw"
    Sensor.TYPE_ROTATION_VECTOR -> "Rotation vector"
    Sensor.TYPE_GAME_ROTATION_VECTOR -> "Rotation vector, no compass"
    Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> "Rotation vector, compass only"
    Sensor.TYPE_MAGNETIC_FIELD -> "Magnetometer"
    Sensor.TYPE_MAGNETIC_FIELD_UNCALIBRATED -> "Magnetometer, raw"
    Sensor.TYPE_PRESSURE -> "Barometer"
    Sensor.TYPE_LIGHT -> "Light"
    Sensor.TYPE_PROXIMITY -> "Proximity"
    Sensor.TYPE_STEP_COUNTER -> "Step counter"
    Sensor.TYPE_STEP_DETECTOR -> "Step detector"
    Sensor.TYPE_SIGNIFICANT_MOTION -> "Significant motion"
    Sensor.TYPE_AMBIENT_TEMPERATURE -> "Thermometer"
    Sensor.TYPE_RELATIVE_HUMIDITY -> "Humidity"
    Sensor.TYPE_HEART_RATE -> "Heart rate"
    else -> "Other (type $type)"
}

private fun readBattery(ctx: Context): BatteryNow? = try {
    val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    i?.let {
        val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val st = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val temp = it.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        val mv = it.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1)
        BatteryNow(
            if (level >= 0 && scale > 0) level * 100 / scale else null,
            st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL,
            if (temp == Int.MIN_VALUE) null else temp / 10.0, if (mv > 0) mv / 1000.0 else null,
        )
    }
} catch (_: Exception) { null }

private fun readSignal(ctx: Context): Int? = try {
    if (Build.VERSION.SDK_INT < 28) null
    else (ctx.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.signalStrength?.level
} catch (_: Exception) { null }

// ---------------------------------------------------------------- C6, C8, C12, C14 on Phone sensors

/** C6, C8, C12, C14: Phone sensors > Later. */
@Composable
fun PhoneSensorsMore(s: UiState) {
    StairsSection(s)
    CompassSection(s)
    val nav = LocalNav.current
    Section("Tests and tools") {
        val last = s.lab.last("lab.gait")
        RowGroup {
            ListRow("Walk quality", last?.let { "${labWhen(it.t)} · how even your steps are" } ?: "A minute of walking, phone in a pocket",
                labIcon("gait"), value = last?.let { labValue(it) }, chevron = true) { nav.open("test:gait") }
            Divider(56.dp)
            ListRow("Sensor lab", "Every sensor on this phone, live", Icons.Rounded.Memory, chevron = true) { nav.open("test:sensorlab") }
        }
    }
}

private val stairsInfo = InfoText(
    what = "Floors you climb or go down while this screen is open, with your heart's rise for each floor climbed.",
    how = "Height comes from air pressure with the standard atmosphere: 44 330 × (1 − (pressure ÷ 1013.25)^(1 ÷ 5.255)) m, smoothed " +
        "over half a second. A floor = 3 m up or down that took at least 4 seconds; faster rises (a lift) are left out. Heart per floor = " +
        "the band's heart rate when you reached the floor minus when you left the one below.",
    from = "This phone's air-pressure sensor and your band's live heart rate. Worked out on this phone.",
    good = "Rough: floors are not all 3 m, and a door or the air system can nudge the pressure. Weather moves it only slowly (about 1 m an hour).",
)

@Composable
private fun StairsSection(s: UiState) {
    val sample = LocalPhoneSample.current?.stairs
    val has = LabSensors.has(s, Sensor.TYPE_PRESSURE)
    val counter = remember { StairCounter() }
    var live by remember { mutableStateOf(StairsUi()) }
    var shownAt by remember { mutableStateOf(0L) }
    val bpm by rememberUpdatedState(if (s.connected) s.bpm else null)
    if (has && sample == null) Listen(intArrayOf(Sensor.TYPE_PRESSURE), SensorManager.SENSOR_DELAY_NORMAL) { e ->
        val t = wallOf(e)
        counter.onPressure(t, e.values[0].toDouble(), bpm)
        if (t - shownAt >= 500) { shownAt = t; live = counter.view() }
    }
    val st = sample ?: live
    Section("Stairs, live", stairsInfo) {
        if (!has) { Note("This phone has no air-pressure sensor, so floors cannot be counted."); return@Section }
        if (st.hPa == null) { EmptyBlock("Counting starts with the first pressure reading."); return@Section }
        ValueUnit("${st.up}", if (st.up == 1) "floor up" else "floors up")
        PGap(8)
        ToneLine(when (st.moving) { 1 -> "Climbing now"; -1 -> "Going down now"; else -> "Level" }, if (st.moving == 1) Tone.GOOD else null)
        PGap()
        PStats(listOf(
            "Floors down" to "${st.down}",
            "Height change" to "${if (st.altM >= 0) "+" else "−"}${Fmt.num(abs(st.altM), 1)} m",
            "Air pressure" to "${Fmt.num(st.hPa, 1)} hPa",
        ))
        val rises = st.rises
        if (st.floors.isNotEmpty()) {
            PSub("Each floor")
            val zone = ZoneId.systemDefault()
            ValueRows(st.floors.takeLast(5).reversed().map { f ->
                Triple(
                    "${if (f.up) "Up" else "Down"} · ${Fmt.clock(Instant.ofEpochMilli(f.t).atZone(zone).toLocalTime())}",
                    if (f.bpmFrom != null && f.bpmAt != null) "${f.bpmFrom} → ${f.bpmAt} bpm" else "No band reading",
                    f.rise?.let { (if (it >= 0) "+" else "−") + "${abs(it)} bpm" } ?: "–",
                )
            })
            if (rises.size >= 2) { PGap(8); ToneLine("Your heart rose ${Fmt.num(rises.average(), 0)} bpm a floor on average (${rises.size} floors)", null) }
        }
        if (!s.connected || s.bpm == null) { PGap(8); Note("Connect your band to see your heart's rise for each floor.") }
        if (st.lifts > 0) { PGap(8); Note("${st.lifts} quick ${if (st.lifts == 1) "rise" else "rises"} left out (a lift, not stairs).") }
        PGap(8)
        Note("Counts while this screen is open, from the moment it opened.")
        WorkedOut(stairsInfo)
    }
}

private val compassInfo = InfoText(
    what = "Which way the phone points, and the way and distance to home.",
    how = "Heading from the phone's rotation sensor (compass, gyroscope and accelerometer together), turned from magnetic north to " +
        "true north for where you are (the Earth's field model built into Android). Home's way and distance: the great-circle bearing " +
        "and distance from your location fix to home.",
    from = "This phone's compass and GPS. Home: the place you named Home, or the place Air Live found you spend your nights. Worked out on this phone.",
    good = "Rough: metal, magnets and a phone case's clasp can turn a phone compass by 10° or more. Hold the phone flat, away from metal.",
)

@Composable
private fun CompassSection(s: UiState) {
    val sample = LocalPhoneSample.current
    val hasVec = LabSensors.has(s, Sensor.TYPE_ROTATION_VECTOR)
    val hasMag = LabSensors.has(s, Sensor.TYPE_MAGNETIC_FIELD)
    var heading by remember { mutableStateOf<Double?>(null) }
    var acc by remember { mutableIntStateOf(SensorManager.SENSOR_STATUS_ACCURACY_HIGH) }
    var shownAt by remember { mutableStateOf(0L) }
    val smooth = remember { DoubleArray(2) }
    val lat = s.lat
    val lon = s.lon
    val decl = remember(lat?.let { (it * 10).roundToInt() }, lon?.let { (it * 10).roundToInt() }) {
        if (lat == null || lon == null) 0.0 else try { GeomagneticField(lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis()).declination.toDouble() } catch (_: Throwable) { 0.0 }
    }
    if (sample == null && hasVec && hasMag) Listen(intArrayOf(Sensor.TYPE_ROTATION_VECTOR, Sensor.TYPE_MAGNETIC_FIELD), SensorManager.SENSOR_DELAY_UI,
        onAccuracy = { type, a -> if (type == Sensor.TYPE_MAGNETIC_FIELD) acc = a }) { e ->
        if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return@Listen
        val o = orientation(e.values) ?: return@Listen
        // a smoothed angle (as a direction, so 359° and 1° average to 0°)
        val r = Math.toRadians(o.first)
        smooth[0] = smooth[0] * 0.8 + cos(r) * 0.2
        smooth[1] = smooth[1] * 0.8 + sin(r) * 0.2
        val t = SystemClock.elapsedRealtime()
        if (t - shownAt >= 200) { shownAt = t; heading = CompassMath.norm(Math.toDegrees(atan2(smooth[1], smooth[0])) + decl) }
    }
    val h = sample?.heading ?: heading
    val accNow = if (sample != null) sample.headingAcc else acc
    val home = CompassMath.home(s)
    Section("Compass", compassInfo) {
        if (!hasVec || !hasMag) { Note("This phone has no compass (magnetometer), so it cannot show a heading."); return@Section }
        if (h == null) { EmptyBlock("Hold the phone flat: the heading shows in a moment."); return@Section }
        val way = if (home != null && lat != null && lon != null) CompassMath.toward(lat, lon, home) else null
        val rel = way?.let { CompassMath.rel(it.second, h) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Dial(h, rel, Modifier.size(128.dp))
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                ValueUnit("${h.roundToInt()}°", CompassMath.point(h))
                Note("Facing ${CompassMath.name(h)} (true north)")
            }
        }
        PGap()
        when {
            home == null -> Note("Home's way shows once Air Live knows home: name a place Home on Places, or it finds where you spend your nights.")
            way == null -> Note("Home's way needs a location fix: turn Location on.")
            way.first < 30 -> ToneLine("You are home (within ${way.first.roundToInt()} m).", Tone.GOOD)
            else -> {
                ToneLine("Home is ${Fmt.dist(way.first)} away, ${CompassMath.words(rel!!)}", null)
                Note("Bearing ${way.second.roundToInt()}° ${CompassMath.point(way.second)} as the crow flies (roads differ).")
            }
        }
        if (accNow <= SensorManager.SENSOR_STATUS_ACCURACY_LOW) { PGap(8); ToneLine("The compass needs calibrating: wave the phone in a figure 8 a few times.", Tone.WATCH) }
        WorkedOut(compassInfo)
    }
}

/** A compass dial: north's marker turns against [heading]; the arrow points home ([rel] degrees from straight ahead). */
@Composable
private fun Dial(heading: Double, rel: Double?, modifier: Modifier) {
    val c = air
    val talk = "Heading ${heading.roundToInt()} degrees, ${CompassMath.name(heading)}" + (rel?.let { ". Home is ${CompassMath.words(it)}" } ?: "")
    Box(modifier.semantics { contentDescription = talk }) {
        Canvas(Modifier.size(128.dp)) {
            val r = size.minDimension / 2
            val ctr = Offset(size.width / 2, size.height / 2)
            drawCircle(c.surface2, r, ctr)
            drawCircle(c.outline, r - 1.dp.toPx(), ctr, style = Stroke(2.dp.toPx()))
            // ticks every 30°, turned with north
            rotate(-heading.toFloat(), ctr) {
                for (k in 0 until 12) {
                    val a = Math.toRadians(k * 30.0)
                    val o = Offset(ctr.x + (r - 6.dp.toPx()) * sin(a).toFloat(), ctr.y - (r - 6.dp.toPx()) * cos(a).toFloat())
                    val i = Offset(ctr.x + (r - (if (k % 3 == 0) 16 else 11).dp.toPx()) * sin(a).toFloat(), ctr.y - (r - (if (k % 3 == 0) 16 else 11).dp.toPx()) * cos(a).toFloat())
                    drawLine(c.text2, i, o, 2.dp.toPx())
                }
                val n = Path().apply {
                    moveTo(ctr.x, ctr.y - r + 4.dp.toPx())
                    lineTo(ctr.x - 9.dp.toPx(), ctr.y - r + 22.dp.toPx())
                    lineTo(ctr.x + 9.dp.toPx(), ctr.y - r + 22.dp.toPx())
                    close()
                }
                drawPath(n, c.accent)
            }
            // straight ahead
            drawLine(c.text2, Offset(ctr.x, ctr.y - 10.dp.toPx()), Offset(ctr.x, ctr.y - r + 28.dp.toPx()), 2.dp.toPx())
            if (rel != null) rotate(rel.toFloat(), ctr) {
                val tip = Offset(ctr.x, ctr.y - r + 26.dp.toPx())
                drawLine(c.good, ctr, tip, 4.dp.toPx())
                val head = Path().apply {
                    moveTo(tip.x, tip.y - 6.dp.toPx())
                    lineTo(tip.x - 8.dp.toPx(), tip.y + 8.dp.toPx())
                    lineTo(tip.x + 8.dp.toPx(), tip.y + 8.dp.toPx())
                    close()
                }
                drawPath(head, c.good)
            }
            drawCircle(c.text, 4.dp.toPx(), ctr)
        }
    }
}

// ---------------------------------------------------------------- C5 phone against band

private fun pvbInfo(u: PhoneVsBandUi?) = InfoText(
    what = "Steps per hour from your band and from this phone, side by side: when the phone sat on the desk, and when the band was off your wrist.",
    how = "The band's steps: its synced 10-minute blocks. The phone's: its step counter, read about once a minute while Air Live is open; " +
        "an hour shows only when the readings cover 90 % of it, and a longer stretch without readings shows as one total. Phone on the desk = " +
        "the band counted 300 or more steps in an hour and the phone under a fifth of them. Band off your wrist = a finished hour with under 5 " +
        "minutes of the band's heart readings." +
        (u?.let { " Today: ${it.desk.size} desk hours, ${it.off.size} band-off hours." } ?: ""),
    from = "Your band's synced steps and heart readings (Health Connect) and this phone's step counter. Worked out on this phone.",
    good = "Phone steps are labelled phone; the two never add up as one count.",
)

@Composable
fun PhoneVsBandSection(s: UiState) {
    val sample = LocalPhoneSample.current?.counter
    val ctx = LocalContext.current
    val inspect = LocalInspectionMode.current
    val clock = LocalClock.current
    val now = clock.millis()
    val zone = ZoneId.systemDefault()
    // 5.2 V10 (B12): the day you lived, hour by hour from its start; the band's blocks and minutes count from that day's
    // midnight, so they are read from its start ([off] minutes in). Midnight set = 00:00 to now, as before
    val today = DayClock.today(clock)
    val dayStart = DayClock.startMs(today, zone)
    val off = DayClock.padOff(today, zone)
    val fromMin = Instant.ofEpochMilli(dayStart).atZone(zone).let { it.hour * 60 + it.minute }
    var loaded by remember { mutableStateOf<List<CounterSample>>(emptyList()) }
    // 5.1.3: read only while Air Live is on screen (the loop went on every minute after the screen went off)
    val started = rememberStarted()
    LaunchedEffect(inspect, sample, started) {
        if (inspect || sample != null || Demo.on(s.out) || !started) return@LaunchedEffect // 4.14 W5: no real step counter in demo mode
        while (true) {
            loaded = withContext(Dispatchers.IO) { Engine.loadCounter(ctx) }
            delay(60_000)
        }
    }
    val samples = sample ?: loaded
    val hist = s.history
    val u = hist?.let { PhoneVsBand.of(it.stepBins.drop(off / BandHistory.BIN_MIN), it.hrMin.drop(off), it.stepsNewest?.toEpochMilli(), samples, dayStart, now) }
    Section("Phone against band", pvbInfo(u)) {
        if (missing(s, Perm.ACTIVITY)) { NeedsBlock(Perm.ACTIVITY); return@Section }
        if (!s.hasStepSensor) { Note("This phone has no step counter, so there is nothing to set against the band."); return@Section }
        if (hist == null || u == null || hist.stepBins.isEmpty()) { EmptyBlock("Fills in when the band syncs today's steps."); return@Section }
        if (!u.hasPhone) { EmptyBlock("The phone's own count shows here for the hours Air Live is open; it reads the phone's step counter about once a minute."); return@Section }
        val c = air
        var sel by remember { mutableStateOf<Int?>(null) }
        val hrs = u.hours
        val shade = hrs.filter { it.bandOff }.map { it.hour..it.hour }
        AirChart(
            ChartData(
                ChartKind.BARS, hrs.map { it.band?.toDouble() },
                hrs.map { h -> "${Fmt.clock(fromMin + h.hour * 60)}$EN_DASH${Fmt.clock(fromMin + h.hour * 60 + 60)}: band ${h.band?.let { Fmt.count(it) } ?: "not synced"} · phone ${h.phone?.let { Fmt.count(it) } ?: "not read"}" +
                    (if (h.desk) " · phone on the desk" else "") + if (h.bandOff) " · band off" else "" },
                hrs.indices.filter { it % 6 == 0 }.map { it to Fmt.clock(fromMin + it * 60) }, "steps an hour", { Fmt.count(it) },
                "Steps each hour today: bars the band's, the dashed line the phone's. ${u.desk.size} hours the phone sat on the desk, ${u.off.size} hours the band was off.",
                prev = hrs.map { it.phone?.toDouble() }, shade = shade, colors = hrs.map { if (it.desk) c.watch else null }, yMin = 0.0,
            ),
            sel, { sel = it },
        )
        PGap(8)
        ClearMapLegend(listOfNotNull(
            RouteInk(c.series, "Band"), RouteInk(c.seriesPrev, "Phone", dashed = true),
            if (u.desk.isNotEmpty()) RouteInk(c.watch, "Phone on the desk") else null,
            if (u.off.isNotEmpty()) RouteInk(c.surface2, "Band off (shaded)") else null,
        ))
        PGap()
        if (u.desk.isNotEmpty()) ToneLine("Phone on the desk: ${spans(u.desk, fromMin)}", Tone.NEUTRAL)
        if (u.off.isNotEmpty()) ToneLine("Band off your wrist: ${spans(u.off, fromMin)}", Tone.WATCH)
        if (u.desk.isEmpty() && u.off.isEmpty()) ToneLine("Phone and band agree in every hour both counted.", Tone.GOOD)
        if (u.closed.isNotEmpty()) {
            PSub("While Air Live was closed")
            ValueRows(u.closed.map { sp ->
                val f = Instant.ofEpochMilli(sp.from).atZone(zone).toLocalTime()
                val t = Instant.ofEpochMilli(sp.to).atZone(zone).toLocalTime()
                Triple("${Fmt.clock(f)}$EN_DASH${Fmt.clock(t)}", "band ${sp.band?.let { Fmt.count(it) } ?: "not synced yet"}", "phone ${Fmt.count(sp.phone)}")
            })
        }
        WorkedOut(pvbInfo(u))
    }
}

private const val EN_DASH = "–"

/** Hours as "07:00–09:00, 14:00–15:00" (runs joined); [fromMin] = the clock minute hour 0 starts at (5.2 V10: the day's start). */
internal fun spans(hours: List<Int>, fromMin: Int = 0): String {
    if (hours.isEmpty()) return ""
    val out = ArrayList<String>()
    var a = hours.first()
    var b = a
    for (h in hours.drop(1)) {
        if (h == b + 1) b = h else { out += "${Fmt.clock(fromMin + a * 60)}$EN_DASH${Fmt.clock(fromMin + b * 60 + 60)}"; a = h; b = h }
    }
    out += "${Fmt.clock(fromMin + a * 60)}$EN_DASH${Fmt.clock(fromMin + b * 60 + 60)}"
    return out.joinToString(", ")
}
