package app.small.airlive

import android.hardware.Sensor
import android.hardware.SensorManager
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.12 fork M: the phone as the instrument. Q6 range-of-motion angles (the gravity sensor as an angle gauge), Q7
 * the stair power test (the height from the air-pressure sensor, your weight and the time), S7 the 8-week walk-to-run plan
 * led by your heart (the run and walk blocks called out; a fixed rule on the band's live heart rate in the walks decides
 * the next week). The three run through [Lab] (Heart tests > Strength and movement) and keep their numbers in lab.csv like
 * every test; the plan's week and its sessions are kept in filesDir/measure/walkrun.json ([MeasurePart], MeasureAndroid.kt).
 * Everything here is fixed, written-out arithmetic: a dot product, the standard pressure-height formula, 15-second
 * averages and a counted rule. Every heart value is the band's, read live.
 */

private fun mf1(v: Double): String = String.format(Locale.US, "%.1f", v)

// ---------------------------------------------------------------- Q6 range-of-motion angles: the arithmetic (pure)

/** Q6: one movement: [id] goes in the kept key, [where] the phone rests, a one-line how-to, and whether it has a side. */
data class RomMove(val id: String, val name: String, val where: String, val how: String, val sided: Boolean)

/** One reading of "down" in the phone's own axes: seconds from the first reading and the three axes (m/s²). */
data class RomSample(val s: Double, val x: Double, val y: Double, val z: Double) {
    val v: DoubleArray get() = doubleArrayOf(x, y, z)
}

/** One month of the angle table: the month's best on each side (forward bend: [left] only) and left minus right. */
data class RomMonth(val month: YearMonth, val left: Double?, val right: Double?) {
    val gap: Double? get() = if (left != null && right != null) left - right else null
}

object Rom {
    /** A hold = 2 seconds with every reading within 1.5 degrees of their average direction. */
    const val STILL_S = 2.0
    const val STILL_DEG = 1.5
    const val MIN_SAMPLES = 5
    /** The end hold counts only 5 degrees or more away from the start (a pause at the start is not an end). */
    const val MOVE_DEG = 5.0
    /** No start hold in 30 s, or no end hold in 60 s after the start: nothing kept. */
    const val START_CAP_S = 30
    const val END_CAP_S = 60
    /** A phone without a gravity sensor: the accelerometer through a first-order low-pass at 0.5 Hz. */
    const val CUTOFF_HZ = 0.5
    const val KEEP_S = 5.0
    const val MONTHS = 6
    const val PREF_MOVE = "q6.move"
    const val PREF_SIDE = "q6.side"
    const val PREFIX = "lab.rom."

    val MOVES: List<RomMove> = listOf(
        RomMove("ankle", "Ankle bend", "on the shin", "Stand with the phone flat on the front of the shin, heel down, then bend the knee forward over the toes as far as the heel stays down.", true),
        RomMove("shoulder", "Shoulder reach", "on the upper arm", "Stand with the arm hanging and the phone flat on the outside of the upper arm, then raise the straight arm forward and up as far as it goes.", true),
        RomMove("leg", "Leg raise", "on the thigh", "Lie on your back with the phone flat on the front of the thigh, then raise the straight leg as far as it goes.", true),
        RomMove("forward", "Forward bend", "on the upper back", "Stand tall with the phone flat on the upper back (under a snug strap or held there by a helper), then bend forward from the hips as far as it goes.", false),
    )

    fun move(id: String?): RomMove = MOVES.firstOrNull { it.id == id } ?: MOVES[0]

    /** "lab.rom.ankle.left"; a movement without a side: "lab.rom.forward". */
    fun key(move: String, side: String?): String = if (side == null) "$PREFIX$move" else "$PREFIX$move.$side"

    val KEYS: List<String> = MOVES.flatMap { m -> if (m.sided) listOf(key(m.id, "left"), key(m.id, "right")) else listOf(key(m.id, null)) }

    /** "Ankle bend, left" for a kept key. */
    fun name(key: String): String {
        val p = key.removePrefix(PREFIX).split('.')
        return move(p.getOrNull(0)).name + (p.getOrNull(1)?.let { ", $it" } ?: "")
    }

    fun round1(v: Double): Double = (v * 10).roundToInt() / 10.0

    fun unit(v: DoubleArray): DoubleArray? {
        val n = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        if (n < 1e-9) return null
        return doubleArrayOf(v[0] / n, v[1] / n, v[2] / n)
    }

    /** The angle between two directions, in degrees: the arc cosine of the dot product of their unit vectors. */
    fun angle(a: DoubleArray, b: DoubleArray): Double {
        val ua = unit(a) ?: return 0.0
        val ub = unit(b) ?: return 0.0
        val d = (ua[0] * ub[0] + ua[1] * ub[1] + ua[2] * ub[2]).coerceIn(-1.0, 1.0)
        return Math.toDegrees(acos(d))
    }

    /**
     * The phone's direction over the last [secs] of [samples] when it was held still then: the readings cover the window,
     * there are at least 5, and every one lies within [bound] degrees of their average direction (the spread under a
     * fixed bound). Null = not still (or not long enough yet).
     */
    fun still(samples: List<RomSample>, secs: Double = STILL_S, bound: Double = STILL_DEG): DoubleArray? {
        if (samples.isEmpty()) return null
        val end = samples.last().s
        val w = samples.filter { it.s >= end - secs - 1e-9 }
        if (w.size < MIN_SAMPLES || w.last().s - w.first().s < secs - 0.1) return null
        val m = unit(doubleArrayOf(w.sumOf { it.x }, w.sumOf { it.y }, w.sumOf { it.z })) ?: return null
        if (w.any { angle(it.v, m) > bound }) return null
        return m
    }

    /** Seconds the newest readings have stayed within [bound] degrees of the newest one (the screen's hold bar). */
    fun stillFor(samples: List<RomSample>, bound: Double = STILL_DEG): Double {
        if (samples.isEmpty()) return 0.0
        val ref = samples.last().v
        var i = samples.size - 1
        while (i > 0 && angle(samples[i - 1].v, ref) <= bound) i--
        return samples.last().s - samples[i].s
    }

    /** A first-order low-pass filter (cut-off [hz]) on three axes: the accelerometer's slow part is gravity. */
    class LowPass(private val hz: Double = CUTOFF_HZ) {
        private var y: DoubleArray? = null
        private var last = 0.0

        fun feed(s: Double, v: DoubleArray): DoubleArray {
            val cur = y
            if (cur == null) { y = v.copyOf(); last = s; return v.copyOf() }
            val dt = (s - last).coerceIn(0.0, 1.0)
            last = s
            val rc = 1.0 / (2 * PI * hz)
            val a = dt / (rc + dt)
            for (i in 0..2) cur[i] += a * (v[i] - cur[i])
            return cur.copyOf()
        }
    }

    /** The month table of one movement: each month's best left and right (forward bend: one value), newest first, the last [keep] months with a result. */
    fun months(results: List<LabResult>, zone: ZoneId, move: RomMove, keep: Int = MONTHS): List<RomMonth> {
        val l = key(move.id, if (move.sided) "left" else null)
        val r = if (move.sided) key(move.id, "right") else null
        val by = results.filter { it.key == l || it.key == r }.groupBy { YearMonth.from(Instant.ofEpochMilli(it.t).atZone(zone)) }
        return by.keys.sortedDescending().take(keep).map { m ->
            val rs = by.getValue(m)
            RomMonth(m, rs.filter { it.key == l }.maxOfOrNull { it.value }, r?.let { k -> rs.filter { it.key == k }.maxOfOrNull { it.value } })
        }
    }
}

// ---------------------------------------------------------------- Q6 the test

enum class RomPhase { START, MOVE, DONE }

data class RomRun(
    override val kind: String = "rom",
    val move: String = "ankle",
    val side: String? = "left",
    val phase: RomPhase = RomPhase.START,
    /** Seconds held still in the current hold (0 to 2). */
    val held: Double = 0.0,
    /** True once the phone has moved 5 degrees or more from the start. */
    val moved: Boolean = false,
    /** The live angle from the start (degrees), once the start is held. */
    val tilt: Double? = null,
    val angle: Double? = null,
    val gravity: Boolean = true,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun

/** Q6: hold still at the start, move, hold still at the end; [arg] = "<movement>.<side>" ("ankle.left", "forward.none"). */
class RomTest(private val env: LabEnv, arg: String) : LabTest {
    override val kind = "rom"
    private val mv: RomMove
    private val side: String?

    init {
        val p = arg.split('.')
        mv = Rom.move(p.getOrNull(0))
        side = if (!mv.sided) null else p.getOrNull(1)?.takeIf { it == "left" || it == "right" } ?: "left"
    }

    /** The gravity sensor when the phone has one; else the accelerometer, low-passed. */
    val gravity: Boolean = env.ui().lab.sensorTypes.let { it.isEmpty() || Sensor.TYPE_GRAVITY in it }
    override val sensors: IntArray = intArrayOf(if (gravity) Sensor.TYPE_GRAVITY else Sensor.TYPE_ACCELEROMETER)
    override val rateUs: Int = SensorManager.SENSOR_DELAY_UI
    private val buf = ArrayList<RomSample>()
    private val lp = Rom.LowPass()
    private var ns0 = -1L
    private var started = false
    private var stopped = false
    private var phase = RomPhase.START
    private var phaseT = 0L
    private var now = 0L
    private var startV: DoubleArray? = null
    private var moved = false
    private var angle: Double? = null
    private var problem: String? = null

    override val done: Boolean get() = started && (stopped || phase == RomPhase.DONE)

    override fun start(t: Long) { started = true; now = t; phaseT = t }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (done || v.size < 3 || type != sensors[0]) return
        if (ns0 < 0) ns0 = tNs
        val s = (tNs - ns0) / 1e9
        val raw = doubleArrayOf(v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
        val g = if (gravity) raw else lp.feed(s, raw)
        buf += RomSample(s, g[0], g[1], g[2])
        while (buf.size > 2 && buf.first().s < s - Rom.KEEP_S) buf.removeAt(0)
        step()
    }

    private fun step() {
        when (phase) {
            RomPhase.START -> Rom.still(buf)?.let { v ->
                startV = v; phase = RomPhase.MOVE; phaseT = now
                env.buzz(longArrayOf(0, 120)); env.sound(UiSound.TICK)
            }
            RomPhase.MOVE -> {
                val st = startV ?: return
                if (!moved && Rom.angle(buf.last().v, st) >= Rom.MOVE_DEG) moved = true
                if (moved) Rom.still(buf)?.let { e ->
                    val a = Rom.angle(st, e)
                    if (a >= Rom.MOVE_DEG) {
                        angle = Rom.round1(a); phase = RomPhase.DONE
                        env.buzz(longArrayOf(0, 120, 100, 120)); env.sound(UiSound.CHIME)
                    }
                }
            }
            RomPhase.DONE -> {}
        }
    }

    override fun onTick(t: Long) {
        now = max(now, t)
        if (phase == RomPhase.START && now - phaseT >= Rom.START_CAP_S * 1000L) {
            problem = "No 2 seconds held still in 30 seconds: nothing kept. Rest the phone firmly on the limb and keep still at the start."
            phase = RomPhase.DONE
        } else if (phase == RomPhase.MOVE && now - phaseT >= Rom.END_CAP_S * 1000L) {
            problem = "No end held still within a minute of the start: nothing kept. Move to your end point and keep still there for 2 seconds."
            phase = RomPhase.DONE
        }
    }

    override fun stop(t: Long) {
        now = max(now, t)
        if (angle == null && problem == null) problem = "Stopped before the end hold: nothing kept."
        stopped = true
    }

    override fun view(): RomRun {
        val st = startV
        val held = if (phase == RomPhase.START || (phase == RomPhase.MOVE && moved)) Rom.stillFor(buf).coerceAtMost(Rom.STILL_S) else 0.0
        return RomRun(
            move = mv.id, side = side, phase = phase, held = Rom.round1(held), moved = moved,
            tilt = if (st != null && buf.isNotEmpty()) Rom.round1(Rom.angle(buf.last().v, st)) else null,
            angle = angle, gravity = gravity, problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val a = angle ?: return emptyList()
        if (problem != null) return emptyList()
        val extra = (if (gravity) "gravity sensor" else "motion sensor smoothed at 0.5 Hz") + "; start and end each held still 2 s"
        return listOf(LabResult(env.now(), Rom.key(mv.id, side), a, extra))
    }
}

// ---------------------------------------------------------------- Q7 stair power: the arithmetic (pure)

object Stairs {
    /** A 3-second count at the bottom (the pressure before the start), then Go. */
    const val COUNT_S = 3
    /** The pressure: the median of the 2 s before Go and of the 2 s after the top. */
    const val P_WIN_MS = 2_000L
    /** The band's peak: from Go to 30 s after the top; the drop: the peak minus the average of 55 to 65 s after the top. */
    const val PEAK_AFTER_MS = 30_000L
    const val DROP_FROM_MS = 55_000L
    const val DROP_TO_MS = 65_000L
    const val MIN_M = 3.0
    const val MIN_CLIMB_S = 2.0
    const val STEP_CM = 17.0
    const val G = 9.81
    /** The pressure sensor at 5 a second (the lowest rate a 2-second median needs). */
    const val RATE_US = 200_000
    const val KEY = "lab.stairPower"
    /** Lab prefs: the weight typed here ("72.5@<epoch ms>"), the steps and the step height (cm) without a pressure sensor. */
    const val PREF_KG = "q7.kg"
    const val PREF_STEPS = "q7.steps"
    const val PREF_CM = "q7.stepCm"

    /** The standard pressure-height formula: metres above the 1013.25 hPa level (the reference cancels in a difference). */
    fun alt(hPa: Double): Double = 44330.0 * (1 - (hPa / 1013.25).pow(1 / 5.255))

    /** Metres climbed from the pressure at the bottom to the pressure at the top. */
    fun height(bottomHpa: Double, topHpa: Double): Double = alt(topHpa) - alt(bottomHpa)

    fun stepsHeight(steps: Int, cm: Double): Double = steps * cm / 100.0

    /** Watts = kg × 9.81 × metres ÷ seconds. */
    fun power(kg: Double, m: Double, secs: Double): Double? = if (secs <= 0) null else kg * G * m / secs

    /** The median pressure of the samples (epoch ms, hPa) in [from, to). */
    fun median(samples: List<Pair<Long, Double>>, from: Long, to: Long): Double? =
        HeartMath.median(samples.filter { it.first >= from && it.first < to }.map { it.second })

    /** The band's highest reading in [from, to]. */
    fun peak(reads: List<Pair<Long, Int>>, from: Long, to: Long): Int? = reads.filter { it.first in from..to }.maxOfOrNull { it.second }

    /** The average of the band's readings 55 to 65 s after the top (null = none then). */
    fun dropBase(reads: List<Pair<Long, Int>>, top: Long): Double? =
        reads.filter { it.first >= top + DROP_FROM_MS && it.first <= top + DROP_TO_MS }.map { it.second }.takeIf { it.isNotEmpty() }?.average()

    data class Arg(val kg: Double?, val steps: Int?, val cm: Double)

    fun arg(kg: Double?, steps: Int?, cm: Double?): String =
        listOfNotNull(kg?.let { "kg=$it" }, steps?.let { "steps=$it" }, cm?.let { "cm=$it" }).joinToString(";")

    fun parseArg(s: String): Arg {
        val m = s.split(';').mapNotNull { p -> p.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        return Arg(
            m["kg"]?.toDoubleOrNull()?.takeIf { it in 25.0..300.0 },
            m["steps"]?.toIntOrNull()?.takeIf { it in 1..2000 },
            m["cm"]?.toDoubleOrNull()?.takeIf { it in 5.0..40.0 } ?: STEP_CM,
        )
    }

    /** The newest weigh-in of either list (the scale's and the burn's: typed or Health Connect) as (kg, epoch ms). */
    fun newestKg(scale: List<ScaleWeighIn>, weighs: List<Weigh>, zone: ZoneId): Pair<Double, Long>? {
        val a = scale.map { it.kg to it.t }
        val b = weighs.map { w -> w.kg to (w.t ?: w.date.atStartOfDay(zone).toInstant().toEpochMilli()) }
        return (a + b).filter { it.first in 25.0..300.0 }.maxByOrNull { it.second }
    }

    /** "72.5@1765000000000" (a weight typed on the test's screen, and when) back to (kg, epoch ms). */
    fun typedKg(pref: String?): Pair<Double, Long>? {
        val p = pref?.split('@') ?: return null
        if (p.size != 2) return null
        val kg = p[0].toDoubleOrNull()?.takeIf { it in 25.0..300.0 } ?: return null
        return kg to (p[1].toLongOrNull() ?: return null)
    }

    /** The weight the test uses: the newer of the newest weigh-in and the one typed here. */
    fun kgFor(newest: Pair<Double, Long>?, typed: Pair<Double, Long>?): Pair<Double, Long>? = listOfNotNull(newest, typed).maxByOrNull { it.second }
}

// ---------------------------------------------------------------- Q7 the test

enum class StairPhase { COUNT, CLIMB, AFTER, DONE }

data class StairRun(
    override val kind: String = "stairs",
    val phase: StairPhase = StairPhase.COUNT,
    /** Seconds left of the count at the bottom. */
    val countLeft: Int = Stairs.COUNT_S,
    /** Seconds from Go to the top (live while climbing). */
    val climbS: Double = 0.0,
    /** Seconds since the top, and how long the test runs on after it (65 with the band, 2 without). */
    val afterS: Int = 0,
    val afterTotal: Int = 65,
    val kg: Double? = null,
    /** This phone has a pressure sensor; [hPa] = its newest reading. */
    val pressure: Boolean = true,
    val hPa: Double? = null,
    val steps: Int? = null,
    val stepCm: Double = Stairs.STEP_CM,
    val heightM: Double? = null,
    val fromPressure: Boolean = true,
    val watts: Double? = null,
    val bpm: Int? = null,
    val band: Boolean = false,
    val peak: Int? = null,
    val drop: Double? = null,
    val problem: String? = null,
    val note: String? = null,
    val done: Boolean = false,
) : LabRun

/** Q7: a 3-second count at the bottom, Go, climb, "At the top" (a big button), then the minute after with the band; [arg] = [Stairs.arg]. */
class StairTest(private val env: LabEnv, arg: String) : LabTest {
    override val kind = "stairs"
    private val a = Stairs.parseArg(arg)
    private val hasP: Boolean = env.ui().lab.sensorTypes.let { it.isEmpty() || Sensor.TYPE_PRESSURE in it }
    override val sensors: IntArray = if (hasP) intArrayOf(Sensor.TYPE_PRESSURE) else IntArray(0)
    override val rateUs: Int = Stairs.RATE_US
    private val bandAtStart = env.ui().let { it.connected && it.bpm != null }
    private var started = false
    private var stopped = false
    private var t0 = 0L
    private var now = 0L
    private var goT = 0L
    private var topT: Long? = null
    private var said = false
    private val ps = ArrayList<Pair<Long, Double>>()
    private val reads = ArrayList<Pair<Long, Int>>()

    private val band: Boolean get() = bandAtStart || reads.isNotEmpty()
    private val after: Long get() = if (band) Stairs.DROP_TO_MS else Stairs.P_WIN_MS

    override val done: Boolean get() = started && (stopped || topT?.let { now >= it + after } == true)

    override fun start(t: Long) { started = true; t0 = t; now = t; goT = t + Stairs.COUNT_S * 1000L }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != Sensor.TYPE_PRESSURE || v.isEmpty() || done) return
        val t = env.now()
        now = max(now, t)
        val p = v[0].toDouble()
        if (p in 300.0..1100.0) ps += t to p
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
    }

    override fun onTick(t: Long) {
        now = max(now, t)
        if (!said && now >= goT && topT == null) { said = true; env.buzz(longArrayOf(0, 400)); env.sound(UiSound.CHIME) }
    }

    /** "top": the big button at the top of the stairs. */
    override fun act(what: String) {
        if (what != "top" || done || topT != null) return
        val t = max(env.now(), now)
        if (t < goT) return
        now = t
        topT = t
        env.buzz(longArrayOf(0, 150, 100, 150))
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): StairRun {
        val top = topT
        val phase = when { done -> StairPhase.DONE; now < goT -> StairPhase.COUNT; top == null -> StairPhase.CLIMB; else -> StairPhase.AFTER }
        // the time and the height to one decimal, so the sum on the screen is the kept number's
        val climb = Rom.round1((((top ?: now) - goT).coerceAtLeast(0)) / 1000.0)
        val pb = Stairs.median(ps, goT - Stairs.P_WIN_MS, goT)
        val pt = top?.takeIf { now >= it + Stairs.P_WIN_MS || done }?.let { Stairs.median(ps, it, it + Stairs.P_WIN_MS) }
        val fromP = pb != null && pt != null
        val h = when {
            pb != null && pt != null -> Rom.round1(Stairs.height(pb, pt))
            a.steps != null && (top != null) -> Rom.round1(Stairs.stepsHeight(a.steps, a.cm))
            else -> null
        }
        val kg = a.kg
        val watts = if (top != null && h != null && h >= Stairs.MIN_M && kg != null && climb >= Stairs.MIN_CLIMB_S) Stairs.power(kg, h, climb) else null
        val peak = if (phase != StairPhase.COUNT) Stairs.peak(reads, goT, (top ?: now) + Stairs.PEAK_AFTER_MS) else null
        val base = top?.let { if (now >= it + Stairs.DROP_TO_MS) Stairs.dropBase(reads, it) else null }
        val drop = if (peak != null && base != null) peak - base else null
        val problem = if (!done) null else when {
            top == null -> "Stopped before the top: nothing kept."
            kg == null -> "No weight: nothing kept. Type your weight and try again."
            h == null -> if (hasP) "The air pressure was not read before the start and after the top, and no steps were typed: nothing kept." else "No steps typed: nothing kept."
            h < Stairs.MIN_M -> "Too little height to time: ${mf1(max(h, 0.0))} m climbed, 3 m needed. Climb two or three floors and try again."
            climb < Stairs.MIN_CLIMB_S -> "Under 2 seconds from Go to the top: that looks like a slip of the finger. Nothing kept."
            else -> null
        }
        val note = when {
            !done || problem != null -> null
            !band -> "No band: power only, no peak heart rate and no drop."
            top != null && now < top + Stairs.DROP_TO_MS -> "Stopped before the minute after the top ended: no drop."
            base == null -> "The band sent no reading 55 to 65 seconds after the top: no drop."
            else -> null
        }
        return StairRun(
            phase = phase,
            countLeft = ((goT - now + 999) / 1000).toInt().coerceIn(0, Stairs.COUNT_S),
            climbS = Rom.round1(climb),
            afterS = top?.let { ((now - it) / 1000).toInt().coerceAtLeast(0) } ?: 0,
            afterTotal = (after / 1000).toInt(),
            kg = kg, pressure = hasP, hPa = ps.lastOrNull()?.second, steps = a.steps, stepCm = a.cm,
            heightM = h?.let { Rom.round1(it) }, fromPressure = fromP, watts = watts,
            bpm = reads.lastOrNull()?.takeIf { now - it.first < 5_000 }?.second, band = band, peak = peak, drop = drop,
            problem = problem, note = note, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val w = r.watts ?: return emptyList()
        if (r.problem != null || !r.done) return emptyList()
        val h = r.heightM ?: return emptyList()
        val extra = listOfNotNull(
            "height ${mf1(h)} m " + if (r.fromPressure) "from air pressure" else "from ${r.steps} steps of ${mf1(r.stepCm)} cm",
            "${mf1(r.climbS)} s",
            "weight ${mf1(r.kg ?: 0.0)} kg",
            r.peak?.let { "peak $it bpm" } ?: "no band",
            r.drop?.let { "drop ${it.roundToInt()} bpm" },
        ).joinToString("; ")
        return listOf(LabResult(env.now(), Stairs.KEY, w.roundToInt().toDouble(), extra))
    }
}

// ---------------------------------------------------------------- S7 the walk-to-run plan: the arithmetic (pure)

/** One block of a session: running or walking, for [secs] seconds. */
data class WalkBlock(val run: Boolean, val secs: Int)

/** How one walk straight after a run went: [came] = the band's 15-second average got under the line in it (null = too few
 *  readings to tell), [atS] = when (seconds into the walk), [low] = its lowest 15-second average. */
data class WalkBack(val block: Int, val came: Boolean?, val atS: Int? = null, val low: Double? = null)

enum class WalkVerdict { PASS, REPEAT, NOT_JUDGED, STOPPED }

/** One session kept in walkrun.json. */
data class WalkSession(
    val t: Long,
    val week: Int,
    /** The session's number in its week (1 to 3). */
    val n: Int,
    /** Seconds done (the whole session unless stopped). */
    val secs: Int,
    val verdict: WalkVerdict,
    val walks: List<WalkBack>,
    val line: Int?,
    val distM: Double? = null,
    /** The week the plan stood at after this session, and whether that finished the plan. */
    val weekAfter: Int,
    val planDone: Boolean = false,
)

/** The plan's state: the week, the sessions passed in a row this week, done after week 8, and every session kept. */
data class WalkPlan(val week: Int = 1, val passed: Int = 0, val done: Boolean = false, val sessions: List<WalkSession> = emptyList()) {
    /** The week the next session runs (week 8 again once the plan is done) and its number in its week. */
    val nextWeek: Int get() = if (done) WalkToRun.WEEKS else week
    val nextN: Int get() = if (done) 1 else (passed + 1).coerceAtMost(WalkToRun.PER_WEEK)
}

object WalkToRun {
    const val WEEKS = 8
    const val PER_WEEK = 3
    /** A walk came back when the average of the band's readings over 15 s (8 readings or more) got under the line. */
    const val AVG_MS = 15_000L
    const val AVG_NEED = 8
    const val WARM_S = 300
    const val COOL_S = 300
    const val KEEP = 120
    const val KEY = "lab.walkrun"

    /** Weeks 1 to 6: repeats × (run seconds / walk seconds). Weeks 7 and 8: one run (25, then 30 minutes). */
    private val REPS = listOf(Triple(8, 60, 90), Triple(6, 90, 120), Triple(6, 120, 120), Triple(4, 240, 120), Triple(3, 360, 120), Triple(2, 600, 120))
    private val LONG = mapOf(7 to 25 * 60, 8 to 30 * 60)

    /** The written-out table: a 5-minute walk, the week's blocks, a 5-minute walk. */
    fun week(n: Int): List<WalkBlock> {
        val w = n.coerceIn(1, WEEKS)
        val out = ArrayList<WalkBlock>()
        out += WalkBlock(false, WARM_S)
        val r = REPS.getOrNull(w - 1)
        if (r != null) repeat(r.first) { out += WalkBlock(true, r.second); out += WalkBlock(false, r.third) }
        else out += WalkBlock(true, LONG.getValue(w))
        out += WalkBlock(false, COOL_S)
        return out
    }

    fun total(blocks: List<WalkBlock>): Int = blocks.sumOf { it.secs }
    fun running(blocks: List<WalkBlock>): Int = blocks.filter { it.run }.sumOf { it.secs }

    /** "5 min walk, 8 × (1 min run / 1 min 30 s walk), 5 min walk". */
    fun describe(n: Int): String {
        val w = n.coerceIn(1, WEEKS)
        val r = REPS.getOrNull(w - 1)
        val mid = if (r != null) "${r.first} × (${span(r.second)} run / ${span(r.third)} walk)" else "${span(LONG.getValue(w))} run"
        return "${span(WARM_S)} walk, $mid, ${span(COOL_S)} walk"
    }

    fun span(secs: Int): String = when {
        secs < 60 -> "$secs s"
        secs % 60 == 0 -> "${secs / 60} min"
        else -> "${secs / 60} min ${secs % 60} s"
    }

    /** The block running [s] seconds into the session and its seconds left; null once the session is over. */
    fun at(blocks: List<WalkBlock>, s: Int): Pair<Int, Int>? {
        var acc = 0
        for ((i, b) in blocks.withIndex()) {
            if (s < acc + b.secs) return i to (acc + b.secs - s)
            acc += b.secs
        }
        return null
    }

    fun startOf(blocks: List<WalkBlock>, i: Int): Int = blocks.take(i).sumOf { it.secs }

    /** The walks the rule looks at: each walk block straight after a run (the warm-up walk is not one). */
    fun judged(blocks: List<WalkBlock>): List<Int> = blocks.indices.filter { it > 0 && !blocks[it].run && blocks[it - 1].run }

    /** Round 7 C-168: where the judged walk is the session's last block (the cool-down of weeks 7 and 8), Stop judges it
     *  on its first 2 minutes or more. */
    const val COOL_JUDGE_S = 120
    /** Round 7 C-168: a pause longer than this ends the session as Stop does (the band link and the process are held
     *  behind the notification while it waits: the battery rule). */
    const val PAUSE_MAX_MIN = 15
    const val PAUSE_MAX_MS = PAUSE_MAX_MIN * 60_000L

    /**
     * Round 7 C-168: the seconds into the session from which Stop still judges it: once every judged walk has ended (the
     * cool-down's start in weeks 1 to 6, where the cool-down is not judged), or [COOL_JUDGE_S] into the cool-down where it
     * is the judged walk (weeks 7 and 8). Before that a stop changes nothing in the plan.
     */
    fun judgeFrom(blocks: List<WalkBlock>): Int {
        val last = judged(blocks).lastOrNull() ?: return total(blocks)
        val st = startOf(blocks, last)
        return if (last == blocks.lastIndex) st + minOf(COOL_JUDGE_S, blocks[last].secs) else st + blocks[last].secs
    }

    /** The line: where zone 3 starts (its first bpm), so "under the line" = in zone 2 or below (null = no zones yet). */
    fun line(z: Zones?): Int? = z?.bounds?.getOrNull(2)

    /**
     * The came-back rule for one walk from [from] to [to] (epoch ms): every 15-second window that sits inside the walk
     * ((t − 15 s, t], t at a reading at least 15 s in) with 8 readings or more is averaged; the walk came back at the first
     * such average under [line]. No such window at all (gaps) = not known.
     */
    fun cameBack(reads: List<Pair<Long, Int>>, from: Long, to: Long, line: Int, block: Int = 0): WalkBack {
        val rs = reads.filter { it.first >= from && it.first < to }.sortedBy { it.first }
        var i = 0
        var sum = 0L
        var low: Double? = null
        var at: Int? = null
        for (j in rs.indices) {
            sum += rs[j].second
            while (rs[i].first <= rs[j].first - AVG_MS) { sum -= rs[i].second; i++ }
            if (rs[j].first - from < AVG_MS) continue
            val n = j - i + 1
            if (n < AVG_NEED) continue
            val avg = sum.toDouble() / n
            if (low == null || avg < low) low = avg
            if (at == null && avg < line) at = ((rs[j].first - from) / 1000).toInt()
        }
        return WalkBack(block, if (low == null) null else at != null, at, low)
    }

    /** The fixed rule: a session passes when at least 2 of every 3 known walks came back; with readings in fewer than half
     *  of its walks it is not judged. */
    fun verdict(walks: List<WalkBack>): WalkVerdict {
        val known = walks.filter { it.came != null }
        if (known.isEmpty() || known.size * 2 < walks.size) return WalkVerdict.NOT_JUDGED
        val came = known.count { it.came == true }
        return if (came * 3 >= known.size * 2) WalkVerdict.PASS else WalkVerdict.REPEAT
    }

    /** The plan after a session: the 3rd passed session in a row moves up a week (after week 8: done); a session that does
     *  not pass starts the week again; one not judged or stopped changes nothing. */
    fun next(p: WalkPlan, v: WalkVerdict): WalkPlan {
        if (p.done) return p
        return when (v) {
            WalkVerdict.PASS -> when {
                p.passed + 1 < PER_WEEK -> p.copy(passed = p.passed + 1)
                p.week >= WEEKS -> p.copy(passed = PER_WEEK, done = true)
                else -> p.copy(week = p.week + 1, passed = 0)
            }
            WalkVerdict.REPEAT -> p.copy(passed = 0)
            WalkVerdict.NOT_JUDGED, WalkVerdict.STOPPED -> p
        }
    }

    /** [p] after [s]: the rule applied and the session kept (the newest [KEEP]). */
    fun record(p: WalkPlan, s: WalkSession): WalkPlan = next(p, s.verdict).copy(sessions = (p.sessions + s).sortedBy { it.t }.takeLast(KEEP))

    /** The words called at the start of block [i] ([blocks].size = the end). */
    fun callLine(blocks: List<WalkBlock>, i: Int): String {
        val b = blocks.getOrNull(i) ?: return "Session done."
        val d = Coach.dur(b.secs.toLong())
        return when {
            b.run -> "Run, $d."
            i == 0 -> "Walk $d to warm up."
            i == blocks.lastIndex -> "Walk $d to cool down."
            else -> "Walk, $d."
        }
    }

    /** The block whose call is due [s] seconds in when the last call was for block [last] (null = none due); a late tick
     *  calls only the block running now. */
    fun due(blocks: List<WalkBlock>, last: Int, s: Int): Int? {
        val i = at(blocks, s)?.first ?: blocks.size
        return if (i != last) i else null
    }

    /** "7 of 8 walks came back under 143 bpm" and the like, for a kept session. */
    fun why(s: WalkSession): String {
        val known = s.walks.filter { it.came != null }
        val came = known.count { it.came == true }
        val miss = s.walks.size - known.size
        val more = if (miss > 0) "; no reading in $miss" else ""
        val line = s.line?.let { "$it bpm" } ?: "the line"
        return when (s.verdict) {
            WalkVerdict.PASS -> "$came of ${known.size} walks came back under $line$more"
            WalkVerdict.REPEAT -> "Repeat week ${s.week}: your heart did not get under $line in ${known.size - came} of ${known.size} walks$more"
            WalkVerdict.NOT_JUDGED -> if (s.line == null) "Not judged: no heart zones, so no line" else "Not judged: the band's readings were missing in $miss of ${s.walks.size} walks"
            WalkVerdict.STOPPED -> "Stopped after ${TrackMath.clock(s.secs.toLong())}: not judged"
        }
    }

    // ---- the kept file

    fun toJson(p: WalkPlan): String = Json.write(jObj(
        "week" to jNum(p.week), "passed" to jNum(p.passed), "done" to J.Bool(p.done),
        "sessions" to jArr(p.sessions.map { s ->
            jObj(
                "t" to jNum(s.t.toDouble()), "week" to jNum(s.week), "n" to jNum(s.n), "secs" to jNum(s.secs),
                "verdict" to jStr(s.verdict.name), "line" to (s.line?.let { jNum(it) } ?: J.Null),
                "dist" to (s.distM?.let { jNum(it) } ?: J.Null), "after" to jNum(s.weekAfter), "planDone" to J.Bool(s.planDone),
                "walks" to jArr(s.walks.map { w ->
                    jObj(
                        "i" to jNum(w.block), "came" to (w.came?.let { J.Bool(it) } ?: J.Null),
                        "at" to (w.atS?.let { jNum(it) } ?: J.Null), "low" to (w.low?.let { jNum(it) } ?: J.Null),
                    )
                }),
            )
        }),
    ))

    fun parse(text: String): WalkPlan? = try {
        val o = Json.parse(text) as? J.Obj
        if (o == null) null else {
            val sessions = o.arr("sessions")?.l.orEmpty().mapNotNull { x ->
                val s = x as? J.Obj ?: return@mapNotNull null
                val t = s.num("t")?.toLong() ?: return@mapNotNull null
                val walks = s.arr("walks")?.l.orEmpty().mapNotNull { y ->
                    val w = y as? J.Obj
                    if (w == null) null else WalkBack(w.num("i")?.toInt() ?: 0, (w["came"] as? J.Bool)?.v, w.num("at")?.toInt(), w.num("low"))
                }
                WalkSession(
                    t = t, week = (s.num("week")?.toInt() ?: 1).coerceIn(1, WEEKS), n = (s.num("n")?.toInt() ?: 1).coerceIn(1, PER_WEEK),
                    secs = s.num("secs")?.toInt() ?: 0,
                    verdict = s.str("verdict")?.let { v -> WalkVerdict.entries.firstOrNull { it.name == v } } ?: WalkVerdict.NOT_JUDGED,
                    walks = walks, line = s.num("line")?.toInt(), distM = s.num("dist"),
                    weekAfter = (s.num("after")?.toInt() ?: 1).coerceIn(1, WEEKS), planDone = (s["planDone"] as? J.Bool)?.v == true,
                )
            }
            WalkPlan(
                (o.num("week")?.toInt() ?: 1).coerceIn(1, WEEKS), (o.num("passed")?.toInt() ?: 0).coerceIn(0, PER_WEEK),
                (o["done"] as? J.Bool)?.v == true, sessions.sortedBy { it.t }.takeLast(KEEP),
            )
        }
    } catch (_: Exception) { null }
}

// ---------------------------------------------------------------- S7 the session (a test)

data class WalkRunRun(
    override val kind: String = "walkrun",
    val week: Int = 1,
    val n: Int = 1,
    val blocks: List<WalkBlock> = WalkToRun.week(1),
    /** Seconds into the session; the block running and its seconds left ([index] = blocks.size at the end). */
    val secs: Int = 0,
    val index: Int = 0,
    val left: Int = 0,
    val bpm: Int? = null,
    /** The band's average over the last 15 s (8 readings or more). */
    val avg15: Double? = null,
    val line: Int? = null,
    /** The walks straight after a run reached so far (the running one live). */
    val walks: List<WalkBack> = emptyList(),
    /** The distance of the recording during the session (null = none running). */
    val distM: Double? = null,
    /** The band's heart rate in 10-second averages from the start. */
    val trace: List<Double?> = emptyList(),
    /** The last call-out. */
    val call: String? = null,
    val verdict: WalkVerdict? = null,
    val weekAfter: Int? = null,
    val planDone: Boolean = false,
    val done: Boolean = false,
    /** Round 7 C-168: paused (the session's clock stands still until Resume). */
    val paused: Boolean = false,
    /** Round 7 C-162: the recording running is the one this session started: it stops with the session. */
    val stopsRec: Boolean = false,
) : LabRun {
    val total: Int get() = WalkToRun.total(blocks)
}

/**
 * Round 7 C-162: Record a route's "Run this week's session with this recording" starts the session with [ARG]. The session
 * then starts a recording only when none runs, remembers it (its start), and stops it when the session ends (Session done,
 * Stop, a pause left too long); a recording the user started themselves, or one the user started again mid-session, is left alone. The
 * recording starts inside the session's start, which Lab reaches only past its gates (LabGate, the band), so a refused
 * session never leaves a recording running.
 */
object WalkRec {
    const val ARG = "rec"

    /** At the session's start: start a recording too (asked for, and none runs). */
    fun starts(arg: String, recording: Boolean): Boolean = arg == ARG && !recording

    /** At its end: stop the recording only when this session started it ([startedAt]) and that same one still runs. */
    fun stops(startedAt: Long?, recording: Boolean, trackStart: Long?): Boolean = startedAt != null && recording && trackStart == startedAt
}

/**
 * S7: this week's session. Each block change is called out: a buzz (Settings > Vibrate), the app's sound (Settings >
 * Sounds) and [voice] (the 4.3 H9 voice coach's speak path, only while that switch is on: MeasureAndroid.kt). Runs with the
 * screen off (the record service holds the band link). [onEnd] gets the session once it ends, judged or not.
 * Round 7 C-162: with [arg] = [WalkRec.ARG] the session starts a recording when none runs ([startRec], its start back) and
 * stops that one when it ends ([stopRec]). Round 7 C-168: Stop once every judged walk has ended judges the session
 * ([WalkToRun.judgeFrom]); "pause" / "resume" stop and restart its clock (t0 moves on by the pause, and so do the
 * readings before it; readings while paused are left out of the walks), a pause over [WalkToRun.PAUSE_MAX_MIN] min ends it
 * as Stop does.
 */
class WalkRunTest(
    private val env: LabEnv,
    private val voice: (String) -> Unit = {},
    private val onEnd: (WalkSession) -> Unit = {},
    private val arg: String = "",
    private val startRec: () -> Long? = { null },
    private val stopRec: (Long) -> Unit = {},
) : LabTest {
    override val kind = "walkrun"
    override val keepAlive = true
    private val plan: WalkPlan = env.ui().out.measure.walk
    private val week = plan.nextWeek
    private val n = plan.nextN
    private val blocks = WalkToRun.week(week)
    private val total = WalkToRun.total(blocks)
    private val line: Int? = WalkToRun.line(env.ui().zones)
    private val judged = WalkToRun.judged(blocks)
    private val judgeFrom = WalkToRun.judgeFrom(blocks)
    /** The band's readings while the clock runs, on the session's clock (moved on by each pause, as t0 is). */
    private val reads = ArrayList<Pair<Long, Int>>()
    private val backs = HashMap<Int, WalkBack>()
    private var started = false
    private var stopped = false
    private var ended = false
    /** The session's start as kept (t0 moves on by each pause). */
    private var start0 = 0L
    private var t0 = 0L
    private var now = 0L
    private var pausedAt: Long? = null
    /** The band's last reading (wall clock), for "Heart now" while paused too. */
    private var heart: Pair<Long, Int>? = null
    /** Round 7 C-162: the start of the recording this session started (null = none, or the user had their own). */
    private var ownRec: Long? = null
    private var last = -1
    private var call: String? = null
    private var d0: Double? = null
    private var dist: Double? = null
    private var session: WalkSession? = null

    override val done: Boolean get() = started && (stopped || (pausedAt == null && now - t0 >= total * 1000L))

    override fun start(t: Long) {
        started = true; t0 = t; start0 = t; now = t
        if (WalkRec.starts(arg, env.ui().recording)) ownRec = startRec()
        follow()
        callNow(0)
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm !in 25..240) return
        heart = t to bpm
        if (pausedAt == null) reads += t to bpm
    }

    override fun onTick(t: Long) {
        now = max(now, t)
        follow()
        val p = pausedAt
        if (p != null) { if (!stopped && now - p >= WalkToRun.PAUSE_MAX_MS) stop(now); return }
        if (!stopped) WalkToRun.due(blocks, last, secs())?.let { callNow(it) }
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    /** "pause" / "resume" (round 7 C-168). */
    override fun act(what: String) {
        if (!started || done) return
        now = max(now, env.now())
        when (what) {
            "pause" -> if (pausedAt == null) {
                pausedAt = now
                env.buzz(longArrayOf(0, 150))
                voice("Paused.")
            }
            "resume" -> pausedAt?.let { p ->
                val gap = now - p
                t0 += gap
                for (k in reads.indices) reads[k] = (reads[k].first + gap) to reads[k].second
                pausedAt = null
                env.buzz(longArrayOf(0, 150))
                voice("Go on.")
            }
        }
    }

    /** The session's clock now: it stands still while paused. */
    private fun clock(): Long = pausedAt ?: now

    private fun secs(): Int = ((clock() - t0) / 1000).toInt().coerceIn(0, total)

    private fun callNow(i: Int) {
        last = i
        val words = WalkToRun.callLine(blocks, i)
        call = words
        val b = blocks.getOrNull(i)
        env.buzz(when {
            b == null -> longArrayOf(0, 200, 120, 200, 120, 200)
            b.run -> longArrayOf(0, 400, 150, 400)
            else -> longArrayOf(0, 700)
        })
        env.sound(UiSound.CHIME)
        voice(words)
    }

    /** The recording's distance during the session (a recording started again mid-session carries on from the last). */
    private fun follow() {
        val u = env.ui()
        if (!u.recording) return
        val d = u.trackStats?.distanceM ?: return
        val base = d0
        if (base == null) d0 = d
        else if (d < base + (dist ?: 0.0) - 1.0) d0 = d - (dist ?: 0.0)
        dist = d - (d0 ?: d)
    }

    private fun walks(): List<WalkBack> {
        val s = secs()
        val out = ArrayList<WalkBack>()
        val l = line
        for (i in judged) {
            val st = WalkToRun.startOf(blocks, i)
            if (st > s || (st == s && s < total)) break
            val end = st + blocks[i].secs
            val from = t0 + st * 1000L
            out += if (l == null) WalkBack(i, null)
            else if (end <= s) backs.getOrPut(i) { WalkToRun.cameBack(reads, from, from + blocks[i].secs * 1000L, l, i) }
            else WalkToRun.cameBack(reads, from, min(clock() + 1, from + blocks[i].secs * 1000L), l, i)
        }
        return out
    }

    private fun trace(s: Int): List<Double?> {
        val k = (s + 9) / 10
        if (k <= 0) return emptyList()
        val sum = DoubleArray(k)
        val cnt = IntArray(k)
        for ((t, b) in reads) {
            val j = ((t - t0) / 10_000L).toInt()
            if (j in 0 until k) { sum[j] += b.toDouble(); cnt[j]++ }
        }
        return (0 until k).map { if (cnt[it] > 0) sum[it] / cnt[it] else null }
    }

    private fun session(): WalkSession {
        session?.let { return it }
        val s = secs()
        val ws = walks()
        val v = when {
            // round 7 C-168: a stop once every judged walk has ended keeps the session judged (was: any stop before the end)
            s < judgeFrom -> WalkVerdict.STOPPED
            line == null -> WalkVerdict.NOT_JUDGED
            else -> WalkToRun.verdict(ws)
        }
        val after = WalkToRun.next(plan, v)
        val x = WalkSession(start0, week, n, s, v, ws, line, dist, after.week, after.done)
        session = x
        return x
    }

    override fun view(): WalkRunRun {
        val s = secs()
        val at = WalkToRun.at(blocks, s)
        val recent = reads.filter { it.first > clock() - WalkToRun.AVG_MS }
        val sess = if (done) session() else null
        return WalkRunRun(
            week = week, n = n, blocks = blocks, secs = s, index = at?.first ?: blocks.size, left = at?.second ?: 0,
            bpm = heart?.takeIf { now - it.first < 5_000 }?.second,
            avg15 = recent.takeIf { it.size >= WalkToRun.AVG_NEED }?.map { it.second }?.average(),
            line = line, walks = sess?.walks ?: walks(), distM = dist, trace = trace(s), call = call,
            verdict = sess?.verdict, weekAfter = sess?.weekAfter, planDone = sess?.planDone == true, done = done,
            paused = pausedAt != null && !done, stopsRec = !done && env.ui().let { u -> WalkRec.stops(ownRec, u.recording, u.trackStart) },
        )
    }

    override fun results(): List<LabResult> {
        if (!done) return emptyList()
        val x = session()
        if (!ended) { ended = true; onEnd(x); endRec() }
        if (x.verdict != WalkVerdict.PASS && x.verdict != WalkVerdict.REPEAT) return emptyList()
        val extra = listOfNotNull(
            "week ${x.week} session ${x.n}",
            WalkToRun.why(x),
            if (x.planDone) "plan done" else null,
            x.distM?.takeIf { it >= 10 }?.let { String.format(Locale.US, "%.2f km recorded", it / 1000) },
        ).joinToString("; ")
        return listOf(LabResult(env.now(), WalkToRun.KEY, x.weekAfter.toDouble(), extra))
    }

    /** Round 7 C-162: the recording this session started stops with it, if it is still the one running. */
    private fun endRec() {
        val r = ownRec ?: return
        ownRec = null
        val u = env.ui()
        if (WalkRec.stops(r, u.recording, u.trackStart)) stopRec(r)
    }
}

// ---------------------------------------------------------------- the part's state

data class MeasureUi(
    val ready: Boolean = false,
    /** S7: the plan's week and its sessions (filesDir/measure/walkrun.json). */
    val walk: WalkPlan = WalkPlan(),
)

sealed interface MeasureCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/measure: drop this part's live state. */
    data object Cleared : MeasureCmd
}

// ---------------------------------------------------------------- registry, numbers, words

/** The tests this part runs through [Lab] (Heart tests > Strength and movement); [BAND] = need the band's live heart rate. */
object MeasureTests {
    val KINDS: List<LabKind> = listOf(
        LabKind("rom", "Q6", "Range of motion", "The phone as an angle gauge: how far your ankle, shoulder, hip or back bends, left and right, month by month", "about 1 minute · phone", null),
        LabKind("stairs", "Q7", "Stair power", "Climb two or three floors as fast as you safely can: your power in watts from the height, your weight and the time", "about 2 minutes · phone, band if linked", Stairs.KEY),
        LabKind("walkrun", "S7", "Walk-to-run session", "This week's session of the 8-week plan from walking to 30 minutes of running; your heart in the walks decides the next week", "30 to 40 minutes · band", WalkToRun.KEY),
    )
    val IDS: Set<String> get() = KINDS.map { it.id }.toSet()
    val BAND: Set<String> = setOf("walkrun")

    fun create(kind: String, env: LabEnv, arg: String): LabTest? = when (kind) {
        "rom" -> RomTest(env, arg)
        "stairs" -> StairTest(env, arg)
        // round 7 C-162: Record a route's row passes WalkRec.ARG: the session starts and stops its own recording
        "walkrun" -> WalkRunTest(env, voice = { MeasureVoice.say(it) }, onEnd = { MeasurePart.sessionDone(it) }, arg = arg,
            startRec = { MeasureRec.start() }, stopRec = { MeasureRec.stop(it) })
        else -> null
    }
}

/** Kept numbers (each with a history), and the keys whose day value is the day's average / highest / lowest ([LabMetrics.byDay]). */
object MeasureMetrics {
    val all: List<SeriesDef> = Rom.KEYS.map { k ->
        SeriesDef(k, Rom.name(k), "°", Fam.MOVE, true, "the angle between where the phone rested at the start and at the end of the movement, from the gravity sensor (about 1 degree); the day's best", 1, lab = true)
    } + listOf(
        SeriesDef(Stairs.KEY, "Stair power", "W", Fam.MOVE, true, "your weight × 9.81 × the height climbed ÷ the seconds from Go to the top; the day's best", 0, lab = true),
        SeriesDef(WalkToRun.KEY, "Walk-to-run week", "of 8", Fam.MOVE, true, "the week of the 8-week walk-to-run plan reached after each judged session", 0, lab = true),
    )
    val AVG: Set<String> = emptySet()
    val BEST_HIGH: Set<String> = Rom.KEYS.toSet() + Stairs.KEY
    val BEST_LOW: Set<String> = emptySet()
}

object MeasureText {
    const val PRIVACY = "The phone as the instrument (4.12): your range-of-motion angles and stair power results stay on this phone with " +
        "every other test result (lab.csv, in the app's private storage, until you delete them); the walk-to-run plan's week and " +
        "each session (its blocks, which walks came back, the distance when a recording ran) stay in filesDir/measure. The " +
        "gravity, motion and air pressure readings are used during the test only and not kept. Spoken call-outs use the phone's " +
        "own voice through the voice coach, on the phone. All of it goes with Delete all history. Nothing of it leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "An 8-week plan from walking to 30 minutes of running" to "the walk-to-run plan: fixed run and walk blocks, moved on by a fixed rule on your heart",
        "Your angles, left and right, month by month" to "a table of the angles you kept: each month's best and the gap between the sides",
    )
    val NUMS: List<Num> = listOf(
        Num("romAngle", Src.PHONE, listOf("The angle between where the phone rested at the start and at the end"),
            "Not a clinical joint measurement: the change in the phone's tilt, which follows the joint only as well as the phone sits on the limb.",
            "A phone that slips or rests on soft tissue moves the angle; the same spot and the same start each time make the months compare.",
            keys = Rom.KEYS.map { Rom.name(it) }),
        Num("stairPower", Src.WORKED, listOf("Your power on the stairs in watts"),
            "Not a fitness test or a medical one: the work of lifting your own weight up the stairs, per second, on this try.",
            "A door or a gust can move the air pressure by a fraction of a metre, and a late tap at the top adds time; climb 3 m or more.",
            keys = listOf("Stair power")),
        Num("walkRunWeek", Src.WORKED, listOf("The week of the walk-to-run plan you have reached"),
            "Not a fitness score: where you stand in a fixed 8-week plan, moved on by a fixed rule on your heart in the walks.",
            "Heat, a short night or a hilly route keep the heart higher in the walks, and the band's wrist readings lag a few seconds.",
            keys = listOf("Walk-to-run week")),
    )
}
