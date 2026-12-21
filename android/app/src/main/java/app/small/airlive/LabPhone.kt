package app.small.airlive

import android.hardware.Sensor
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.1, the phone's own sensors: C9 steady hand, C10 balance, C11 jump height and C8 walk quality (tests run
 * through the Lab hub), and the pure parts of C6 stairs, C12 compass and C5 phone against band (their screens are in
 * ClearLabPhone.kt). Every number here is a rough phone-sensor measure and says so on screen. No heart value is made
 * here: C6's heart per floor is the band's live heart rate at each floor.
 */

/** Standard gravity: m/s² in one g. */
internal const val GRAV = 9.80665

internal fun fmt1(v: Double) = String.format(Locale.US, "%.1f", v)
internal fun fmt2(v: Double) = String.format(Locale.US, "%.2f", v)

enum class PhonePhase { READY, GO, DONE }

/**
 * A phone test's time: a get-ready part, then the measured part, both on the sensor's own clock (its readings' times);
 * the wall clock ends the test when the sensor stops sending.
 */
internal class PhaseClock(val readyMs: Long, val goMs: Long) {
    private var started = false
    private var wall0 = 0L
    private var wallNow = 0L
    private var s0 = 0L
    var hasSensor = false
        private set
    /** Sensor ms since the first reading. */
    var ms = 0L
        private set
    var stalled = false
        private set

    fun start(t: Long) { started = true; wall0 = t; wallNow = t }

    fun sensor(tNs: Long): Long {
        if (!hasSensor) { hasSensor = true; s0 = tNs }
        ms = (tNs - s0) / 1_000_000
        return ms
    }

    fun tick(t: Long) {
        wallNow = t
        if (started && wallNow - wall0 > readyMs + goMs + 5_000) stalled = true
    }

    /** Sensor ms since the first reading, with the fraction (call after [sensor]). */
    fun exact(tNs: Long): Double = (tNs - s0) / 1e6

    val elapsed: Long get() = if (hasSensor) ms else if (started) wallNow - wall0 else 0L
    fun phase(at: Long = elapsed): PhonePhase = when {
        at < readyMs -> PhonePhase.READY
        at < readyMs + goMs -> PhonePhase.GO
        else -> PhonePhase.DONE
    }
    val ended: Boolean get() = hasSensor && ms >= readyMs + goMs
    /** Whole seconds left in the current part. */
    fun left(): Int {
        val e = elapsed
        val end = if (e < readyMs) readyMs else readyMs + goMs
        return ceil((end - e).coerceAtLeast(0) / 1000.0).toInt()
    }
    /** Seconds of the measured part so far. */
    val goS: Double get() = ((elapsed - readyMs).coerceIn(0, goMs)) / 1000.0
}

/** A reading minus its slow part (an average with a [tauS] time constant), as a size in mg (thousandths of g). */
internal class HighPass(private val tauS: Double) {
    private var mx = 0.0
    private var my = 0.0
    private var mz = 0.0
    private var last = -1L

    fun mg(tNs: Long, v: FloatArray): Double {
        if (last < 0) { mx = v[0].toDouble(); my = v[1].toDouble(); mz = v[2].toDouble(); last = tNs; return 0.0 }
        val dt = ((tNs - last) / 1e9).coerceIn(0.0, 0.5)
        last = tNs
        val a = dt / (tauS + dt)
        mx += a * (v[0] - mx); my += a * (v[1] - my); mz += a * (v[2] - mz)
        val dx = v[0] - mx; val dy = v[1] - my; val dz = v[2] - mz
        return sqrt(dx * dx + dy * dy + dz * dz) / GRAV * 1000
    }
}

/** RMS of a value in 100 ms buckets (the live traces). */
internal class Buckets(private val ms: Long = 100, private val keep: Int = 300) {
    val out = ArrayList<Double>()
    private var idx = -1L
    private var sq = 0.0
    private var n = 0

    fun add(atMs: Long, v: Double) {
        val i = atMs / ms
        if (i != idx) { flush(); idx = i }
        sq += v * v; n++
    }

    private fun flush() {
        if (n > 0) { out += sqrt(sq / n); if (out.size > keep) out.removeAt(0) }
        sq = 0.0; n = 0
    }

    /** RMS of the last [k] buckets. */
    fun recent(k: Int): Double? = out.takeLast(k).takeIf { it.isNotEmpty() }?.let { l -> sqrt(l.sumOf { it * it } / l.size) }
}

// ---------------------------------------------------------------- C9 steady hand

data class SteadyRun(
    override val kind: String = "steady",
    val phase: PhonePhase = PhonePhase.READY,
    val left: Int = SteadyTest.READY_S,
    val nowMg: Double? = null,
    /** The shake in each 0.1 s of the hold, mg. */
    val trace: List<Double> = emptyList(),
    val rmsMg: Double? = null,
    val score: Int? = null,
    val hz: Int = 0,
    val tag: String = "",
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun

/**
 * C9: hold the phone still for 15 s. Shake = the accelerometer's movement once its slow part (0.3 s average) is taken
 * away, as RMS in mg. Score = 100 − 2 per mg above the sensor's own noise (2 mg); 100 = no shake the sensor can feel.
 */
class SteadyTest(private val env: LabEnv) : LabTest {
    companion object {
        const val READY_S = 3
        const val HOLD_S = 15
        const val NOISE_MG = 2.0
        val TAGS = listOf("Fresh", "Tired", "Before coffee", "After coffee")
        fun score(rmsMg: Double): Int = (100 - 2 * max(0.0, rmsMg - NOISE_MG)).roundToInt().coerceIn(0, 100)
    }

    override val kind = "steady"
    override val sensors = intArrayOf(Sensor.TYPE_ACCELEROMETER)
    override val rateUs = 10_000
    private val clock = PhaseClock(READY_S * 1000L, HOLD_S * 1000L)
    private val hp = HighPass(0.3)
    private val buckets = Buckets()
    private var sumSq = 0.0
    private var n = 0
    private var stopped = false
    private var tag = ""
    private var cue = PhonePhase.READY
    override val done: Boolean get() = stopped || clock.ended || clock.stalled

    override fun start(t: Long) {
        clock.start(t)
        tag = env.pref("steady.tag")?.takeIf { it in TAGS }.orEmpty()
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != Sensor.TYPE_ACCELEROMETER || done || v.size < 3) return
        val ms = clock.sensor(tNs)
        val r = hp.mg(tNs, v)
        if (clock.phase(ms) == PhonePhase.GO) {
            if (cue == PhonePhase.READY) { cue = PhonePhase.GO; env.sound(UiSound.TICK) }
            sumSq += r * r; n++
            buckets.add(ms - clock.readyMs, r)
        }
        if (clock.ended && cue != PhonePhase.DONE) { cue = PhonePhase.DONE; env.sound(UiSound.CHIME) }
    }

    override fun onTick(t: Long) { clock.tick(t) }
    override fun stop(t: Long) { stopped = true }

    private fun problem(): String? = when {
        !done -> null
        stopped && !clock.ended -> "Stopped before the 15 seconds ended: nothing kept."
        clock.stalled && !clock.ended -> "The motion sensor stopped sending readings: nothing kept."
        n < HOLD_S * 20 -> "Too few motion readings (${(n / HOLD_S.toDouble()).roundToInt()} a second): nothing kept."
        else -> null
    }

    override fun view(): SteadyRun {
        val p = problem()
        val rms = if (n > 0) sqrt(sumSq / n) else null
        val final = done && p == null && rms != null
        return SteadyRun(
            phase = if (done) PhonePhase.DONE else clock.phase(), left = clock.left(), nowMg = buckets.recent(5),
            trace = buckets.out.toList(), rmsMg = if (final) rms else null, score = if (final) score(rms!!) else null,
            hz = if (clock.goS > 0.5) (n / clock.goS).roundToInt() else 0, tag = tag, problem = p, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val s = r.score ?: return emptyList()
        return listOf(LabResult(env.now(), "lab.steady", s.toDouble(), "shake ${fmt1(r.rmsMg!!)} mg" + if (tag.isEmpty()) "" else "; $tag"))
    }
}

// ---------------------------------------------------------------- C10 balance

data class BalanceRun(
    override val kind: String = "balance",
    val phase: PhonePhase = PhonePhase.READY,
    val left: Int = BalanceTest.READY_S,
    val swayMg: Double? = null,
    val trace: List<Double> = emptyList(),
    val jolts: Int = 0,
    val score: Int? = null,
    val leg: String = "",
    val hz: Int = 0,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun

/**
 * C10: stand on one leg for 30 s with the phone flat against your chest. Sway = the RMS of the phone's sideways and
 * front-back acceleration about its average (gravity's direction over the 30 s), in mg; tilting shows as sway too.
 * Score = 100 − 1 per mg above 3 mg. Big jolts (over 300 mg, a foot down or a hop) are counted apart.
 */
class BalanceTest(private val env: LabEnv) : LabTest {
    companion object {
        const val READY_S = 5
        const val HOLD_S = 30
        const val FLOOR_MG = 3.0
        const val JOLT_MG = 300.0
        val LEGS = listOf("Left", "Right")
        fun score(swayMg: Double): Int = (100 - max(0.0, swayMg - FLOOR_MG)).roundToInt().coerceIn(0, 100)

        /** RMS size of the part of each reading across [mean]'s direction, from the sums of the readings (shifted). */
        internal fun across(n: Int, s: DoubleArray, ss: DoubleArray, ref: DoubleArray): Double? {
            if (n < 2) return null
            val m = DoubleArray(3) { s[it] / n }
            // covariance (shifted sums: the shift does not change it)
            val c = Array(3) { i -> DoubleArray(3) { j -> ss[idx(i, j)] / n - m[i] * m[j] } }
            val g = DoubleArray(3) { m[it] + ref[it] }
            val gl = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])
            if (gl < 1e-6) return null
            val u = DoubleArray(3) { g[it] / gl }
            var along = 0.0
            for (i in 0..2) for (j in 0..2) along += u[i] * c[i][j] * u[j]
            val total = c[0][0] + c[1][1] + c[2][2]
            return sqrt(max(0.0, total - along)) / GRAV * 1000
        }

        internal fun idx(i: Int, j: Int) = if (i <= j) i * 3 + j else j * 3 + i
    }

    override val kind = "balance"
    override val sensors = intArrayOf(Sensor.TYPE_ACCELEROMETER)
    override val rateUs = 10_000
    private val clock = PhaseClock(READY_S * 1000L, HOLD_S * 1000L)
    private val hp = HighPass(0.3)
    private val buckets = Buckets()
    private var n = 0
    private val s = DoubleArray(3)
    private val ss = DoubleArray(9)
    private var ref: DoubleArray? = null
    private var jolts = 0
    private var lastJolt = Long.MIN_VALUE / 2
    private var stopped = false
    private var leg = ""
    private var cue = PhonePhase.READY
    override val done: Boolean get() = stopped || clock.ended || clock.stalled

    override fun start(t: Long) {
        clock.start(t)
        leg = env.pref("balance.leg")?.takeIf { it in LEGS }.orEmpty()
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != Sensor.TYPE_ACCELEROMETER || done || v.size < 3) return
        val ms = clock.sensor(tNs)
        val jolt = hp.mg(tNs, v)
        if (clock.phase(ms) != PhonePhase.GO) {
            if (clock.ended && cue != PhonePhase.DONE) { cue = PhonePhase.DONE; env.sound(UiSound.CHIME) }
            return
        }
        if (cue == PhonePhase.READY) { cue = PhonePhase.GO; env.sound(UiSound.TICK) }
        val r = ref ?: DoubleArray(3) { v[it].toDouble() }.also { ref = it }
        val d = DoubleArray(3) { v[it] - r[it] }
        n++
        for (i in 0..2) {
            s[i] += d[i]
            for (j in i..2) ss[idx(i, j)] += d[i] * d[j]
        }
        // the live trace: the reading's distance from the average so far, across gravity
        val m = DoubleArray(3) { s[it] / n }
        val g = DoubleArray(3) { m[it] + r[it] }
        val gl = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2]).coerceAtLeast(1e-6)
        val e = DoubleArray(3) { d[it] - m[it] }
        val along = (e[0] * g[0] + e[1] * g[1] + e[2] * g[2]) / gl
        val acrossNow = sqrt(max(0.0, e[0] * e[0] + e[1] * e[1] + e[2] * e[2] - along * along))
        buckets.add(ms - clock.readyMs, acrossNow / GRAV * 1000)
        if (jolt > JOLT_MG && ms - lastJolt > 1000) { jolts++; lastJolt = ms }
    }

    override fun onTick(t: Long) { clock.tick(t) }
    override fun stop(t: Long) { stopped = true }

    private fun problem(): String? = when {
        !done -> null
        stopped && !clock.ended -> "Stopped before the 30 seconds ended: nothing kept."
        clock.stalled && !clock.ended -> "The motion sensor stopped sending readings: nothing kept."
        n < HOLD_S * 20 -> "Too few motion readings (${(n / HOLD_S.toDouble()).roundToInt()} a second): nothing kept."
        else -> null
    }

    override fun view(): BalanceRun {
        val p = problem()
        val sway = ref?.let { across(n, s, ss, it) }
        val final = done && p == null && sway != null
        return BalanceRun(
            phase = if (done) PhonePhase.DONE else clock.phase(), left = clock.left(), swayMg = sway, trace = buckets.out.toList(),
            jolts = jolts, score = if (final) score(sway!!) else null, leg = leg,
            hz = if (clock.goS > 0.5) (n / clock.goS).roundToInt() else 0, problem = p, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val sc = r.score ?: return emptyList()
        val parts = listOfNotNull(leg.takeIf { it.isNotEmpty() }?.let { "$it leg" }, "sway ${fmt1(r.swayMg!!)} mg", if (jolts > 0) "$jolts ${if (jolts == 1) "jolt" else "jolts"}" else null)
        return listOf(LabResult(env.now(), "lab.balance", sc.toDouble(), parts.joinToString("; ")))
    }
}

// ---------------------------------------------------------------- C11 jump height

data class Jump(val flightS: Double, val cm: Double)

data class JumpRun(
    override val kind: String = "jump",
    val phase: PhonePhase = PhonePhase.READY,
    val left: Int = JumpTest.READY_S,
    val jumps: List<Jump> = emptyList(),
    val unclear: Int = 0,
    val note: String? = null,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun {
    val best: Jump? get() = jumps.maxByOrNull { it.cm }
}

/**
 * C11: jump with the phone in a trouser pocket. In the air the phone falls with you, so the accelerometer reads near
 * 0 g: time in the air t = from its drop below 0.5 g (take-off) to its rise back above 0.5 g (landing). A jump counts
 * only with a push (over 1.3 g in the second before), a real fall (under 0.3 g) and a landing thump (over 1.8 g within
 * 0.25 s). Height = g × t² ÷ 8. Up to 3 jumps in 10 s; the best is kept.
 */
class JumpTest(private val env: LabEnv) : LabTest {
    companion object {
        const val READY_S = 3
        const val GO_S = 10
        const val MAX_JUMPS = 3
        const val EDGE_G = 0.5
        const val PUSH_G = 1.3
        const val FALL_G = 0.3
        const val THUMP_G = 1.8
        const val MIN_S = 0.20
        const val MAX_S = 0.90
        fun cm(flightS: Double): Double = GRAV * flightS * flightS / 8 * 100
    }

    private enum class St { GROUND, AIR, LAND }

    override val kind = "jump"
    override val sensors = intArrayOf(Sensor.TYPE_ACCELEROMETER)
    override val rateUs = 5_000
    /** The phone is in a pocket: the screen may go off. */
    override val keepAlive = true
    private val clock = PhaseClock(READY_S * 1000L, GO_S * 1000L)
    private val jumps = ArrayList<Jump>()
    private var unclear = 0
    private var note: String? = null
    private var st = St.GROUND
    private var prevG = 1.0
    private var prevMs = -1.0
    private var lastPush = Double.NEGATIVE_INFINITY
    private var takeoff = 0.0
    private var land = 0.0
    private var minG = 1.0
    private var peak = 0.0
    private var stopped = false
    private var cue = PhonePhase.READY
    override val done: Boolean get() = stopped || clock.stalled || jumps.size >= MAX_JUMPS || (clock.ended && st == St.GROUND)

    override fun start(t: Long) { clock.start(t) }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != Sensor.TYPE_ACCELEROMETER || done || v.size < 3) return
        clock.sensor(tNs)
        val ms = clock.exact(tNs)
        val g = sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble()) / GRAV
        if (prevMs < 0) { prevMs = ms; prevG = g; return }
        val go = clock.phase(ms.toLong()) == PhonePhase.GO
        if (go && cue == PhonePhase.READY) { cue = PhonePhase.GO; env.sound(UiSound.TICK) }
        when (st) {
            St.GROUND -> {
                if (g > PUSH_G) lastPush = ms
                if (go && prevG >= EDGE_G && g < EDGE_G) {
                    takeoff = cross(prevMs, prevG, ms, g)
                    if (takeoff - lastPush <= 1000) { st = St.AIR; minG = g }
                }
            }
            St.AIR -> {
                minG = min(minG, g)
                if (ms - takeoff > 1200) {
                    st = St.GROUND
                    note = "Something fell or was thrown: not counted as a jump."
                } else if (prevG < EDGE_G && g >= EDGE_G) {
                    land = cross(prevMs, prevG, ms, g)
                    peak = g
                    st = St.LAND
                }
            }
            St.LAND -> {
                peak = max(peak, g)
                if (ms - land > 250) {
                    val flight = (land - takeoff) / 1000
                    if (peak >= THUMP_G && minG <= FALL_G && flight in MIN_S..MAX_S) {
                        jumps += Jump(flight, cm(flight))
                        env.sound(UiSound.TICK)
                    } else {
                        unclear++
                        note = "A movement that did not look like a clean jump was left out."
                    }
                    st = St.GROUND
                    lastPush = Double.NEGATIVE_INFINITY
                }
            }
        }
        prevMs = ms
        prevG = g
        if (done && cue != PhonePhase.DONE) { cue = PhonePhase.DONE; env.sound(UiSound.CHIME) }
    }

    /** When the reading crossed [EDGE_G] between two readings (a straight line between them). */
    private fun cross(t0: Double, g0: Double, t1: Double, g1: Double): Double =
        if (abs(g1 - g0) < 1e-9) t1 else t0 + (t1 - t0) * (EDGE_G - g0) / (g1 - g0)

    override fun onTick(t: Long) { clock.tick(t) }
    override fun stop(t: Long) { stopped = true }

    override fun view(): JumpRun {
        val p = when {
            !done -> null
            jumps.isEmpty() && clock.stalled && !clock.ended -> "The motion sensor stopped sending readings: nothing kept."
            jumps.isEmpty() -> "No clean jump found. Phone in a front trouser pocket, jump straight up, land on both feet."
            else -> null
        }
        return JumpRun(
            phase = if (done) PhonePhase.DONE else clock.phase(), left = clock.left(), jumps = jumps.toList(), unclear = unclear,
            note = note, problem = p, done = done,
        )
    }

    /** Stop early keeps the jumps found so far. */
    override fun results(): List<LabResult> {
        val b = view().best ?: return emptyList()
        return listOf(LabResult(env.now(), "lab.jump", (b.cm * 10).roundToInt() / 10.0, "best of ${jumps.size}; ${fmt2(b.flightS)} s in the air"))
    }
}

// ---------------------------------------------------------------- C8 walk quality

data class GaitRun(
    override val kind: String = "gait",
    val phase: PhonePhase = PhonePhase.READY,
    val left: Int = GaitTest.READY_S,
    val steps: Int = 0,
    val spm: Int? = null,
    /** True = the cadence came from the motion (no step counter). */
    val spmFromMotion: Boolean = false,
    val evenness: Int? = null,
    val symmetry: Int? = null,
    val ad1: Double? = null,
    val ad2: Double? = null,
    val strideS: Double? = null,
    val walkS: Int = 0,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun

/** What a minute of walking showed (C8). */
data class GaitResult(val ad1: Double, val ad2: Double, val strideS: Double, val evenness: Int, val symmetry: Int?)

/**
 * C8: walk for a minute with the phone in a trouser pocket. The size of the accelerometer reading repeats with each
 * stride; how alike one stride is to the next (the autocorrelation at one stride, Moe-Nilssen and Helbostad 2004) is the
 * evenness; the same at one step (left against right) over the stride's gives the symmetry, shown only when the other
 * leg's steps reach the pocket clearly.
 */
class GaitTest(private val env: LabEnv) : LabTest {
    companion object {
        const val READY_S = 5
        const val GO_S = 60
        const val MIN_WALK_S = 40
        const val HZ = 50.0

        /** [tMs] and [g] = the readings of the walk; [spm] = the phone's steps a minute (null = find the stride alone). */
        fun analyze(tMs: DoubleArray, g: DoubleArray, spm: Double?): Pair<GaitResult?, String?> {
            if (tMs.size < 2 || tMs.last() - tMs.first() < MIN_WALK_S * 1000) return null to "Walk for the whole minute: nothing kept."
            val step = 1000 / HZ
            val n = ((tMs.last() - tMs.first()) / step).toInt() + 1
            val x = DoubleArray(n)
            var k = 0
            for (i in 0 until n) {
                val t = tMs.first() + i * step
                while (k < tMs.size - 2 && tMs[k + 1] < t) k++
                val a = tMs[k]; val b = tMs[k + 1]
                x[i] = if (b - a < 1e-9) g[k] else g[k] + (g[k + 1] - g[k]) * ((t - a) / (b - a)).coerceIn(0.0, 1.0)
            }
            val mean = x.average()
            for (i in 0 until n) x[i] -= mean
            val v0 = x.sumOf { it * it } / n
            if (sqrt(v0) < 0.05) return null to "Hardly any movement: walk at your usual pace with the phone in a trouser pocket."
            fun ac(lag: Int): Double {
                if (lag <= 0 || lag >= n) return 0.0
                var s = 0.0
                for (i in 0 until n - lag) s += x[i] * x[i + lag]
                return s / (n - lag) / v0
            }
            fun peak(lo: Double, hi: Double): Pair<Int, Double> {
                val a = (lo * HZ).roundToInt().coerceAtLeast(1)
                val b = (hi * HZ).roundToInt().coerceAtMost(n - 1)
                var best = a to ac(a)
                for (l in a + 1..b) { val c = ac(l); if (c > best.second) best = l to c }
                return best
            }
            val (lag2, ad2, ad1) = if (spm != null && spm in 60.0..160.0) {
                val stepS = 60 / spm
                val p2 = peak(0.75 * 2 * stepS, 1.25 * 2 * stepS)
                val p1 = peak(0.75 * stepS, 1.25 * stepS)
                Triple(p2.first, p2.second, p1.second)
            } else {
                val p2 = peak(0.8, 1.6)
                val p1 = peak(0.35 * p2.first / HZ, 0.65 * p2.first / HZ)
                Triple(p2.first, p2.second, p1.second)
            }
            if (ad2 < 0.3) return null to "Your steps were not steady enough to measure: walk a straight, level path for the whole minute."
            val even = (ad2.coerceIn(0.0, 1.0) * 100).roundToInt()
            val sym = if (ad1 >= 0.2) (min(ad1 / ad2, 1.0) * 100).roundToInt() else null
            return GaitResult(ad1, ad2, lag2 / HZ, even, sym) to null
        }
    }

    override val kind = "gait"
    override val sensors = intArrayOf(Sensor.TYPE_ACCELEROMETER)
    override val rateUs = 10_000
    /** The phone is in a pocket: the screen may go off. */
    override val keepAlive = true
    private val clock = PhaseClock(READY_S * 1000L, GO_S * 1000L)
    private var t = DoubleArray(4096)
    private var g = DoubleArray(4096)
    private var n = 0
    private var steps = 0
    private var goWall = -1L
    private var endWall = -1L
    private var stopped = false
    private var cue = PhonePhase.READY
    private var cached: Pair<GaitResult?, String?>? = null
    /** 4.4 C18: seconds of the walk with a known phone place, and those in a pocket. */
    private var placeN = 0
    private var pocketN = 0
    override val done: Boolean get() = stopped || clock.ended || clock.stalled

    override fun start(t: Long) { clock.start(t) }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != Sensor.TYPE_ACCELEROMETER || done || v.size < 3) return
        val ms = clock.sensor(tNs)
        if (clock.phase(ms) != PhonePhase.GO) {
            if (clock.ended) end()
            return
        }
        if (cue == PhonePhase.READY) { cue = PhonePhase.GO; goWall = env.now(); env.sound(UiSound.TICK); env.buzz(longArrayOf(0, 120)) }
        if (n == t.size) { t = t.copyOf(n * 2); g = g.copyOf(n * 2) }
        t[n] = tNs / 1e6
        g[n] = sqrt((v[0] * v[0] + v[1] * v[1] + v[2] * v[2]).toDouble()) / GRAV
        n++
    }

    override fun onStep(t: Long) {
        if (!done && goWall >= 0 && t >= goWall) steps++
    }

    private fun end() {
        if (endWall < 0) endWall = env.now()
        if (cue != PhonePhase.DONE) { cue = PhonePhase.DONE; env.sound(UiSound.CHIME); env.buzz(longArrayOf(0, 120, 100, 120)) }
    }

    override fun onTick(t: Long) {
        clock.tick(t)
        if (goWall >= 0 && !done) PhonePlace.now(t)?.let { placeN++; if (it == PhoneSpot.POCKET) pocketN++ }
        if (done) end()
    }
    override fun stop(t: Long) { stopped = true; end() }

    private fun spm(): Double? {
        if (goWall < 0) return null
        val to = if (endWall >= 0) endWall else env.now()
        val min = (to - goWall) / 60_000.0
        return if (min < 0.25 || steps < 20) null else steps / min
    }

    override fun view(): GaitRun {
        val walkS = if (n >= 2) ((t[n - 1] - t[0]) / 1000).roundToInt() else 0
        val base = GaitRun(
            phase = if (done) PhonePhase.DONE else clock.phase(), left = clock.left(), steps = steps,
            spm = spm()?.roundToInt(), walkS = walkS, done = done,
        )
        if (!done) return base
        // 4.4 C18: the phone's place was known for 20 s or more and it was in a pocket for under half of them
        if (placeN >= 20 && pocketN * 2 < placeN) return base.copy(problem = "The phone was not in a pocket for most of the minute: nothing kept. Put it in a trouser pocket and walk again.")
        val (r, p) = cached ?: GaitTest.analyze(t.copyOf(n), g.copyOf(n), spm()).also { cached = it }
        if (r == null) return base.copy(problem = p ?: "Nothing kept.")
        val fromMotion = base.spm == null
        return base.copy(
            spm = base.spm ?: (120 / r.strideS).roundToInt(), spmFromMotion = fromMotion, evenness = r.evenness, symmetry = r.symmetry,
            ad1 = r.ad1, ad2 = r.ad2, strideS = r.strideS,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val e = r.evenness ?: return emptyList()
        val parts = listOfNotNull(r.symmetry?.let { "left and right $it %" }, r.spm?.let { "$it steps a minute" })
        return listOf(LabResult(env.now(), "lab.gait", e.toDouble(), parts.joinToString("; ")))
    }
}

// ---------------------------------------------------------------- C6 stairs, live

data class StairFloor(val t: Long, val up: Boolean, val bpmFrom: Int?, val bpmAt: Int?) {
    val rise: Int? get() = if (bpmFrom != null && bpmAt != null) bpmAt - bpmFrom else null
}

data class StairsUi(
    val altM: Double = 0.0,
    val up: Int = 0,
    val down: Int = 0,
    val lifts: Int = 0,
    val floors: List<StairFloor> = emptyList(),
    val hPa: Double? = null,
    /** +1 climbing now, −1 going down, 0 level. */
    val moving: Int = 0,
    val since: Long = 0,
) {
    /** The band's heart rise for each floor climbed (bpm at the floor minus bpm at the floor below). */
    val rises: List<Int> get() = floors.filter { it.up }.mapNotNull { it.rise }
}

/**
 * C6: floors from the phone's air-pressure sensor. Height from pressure with the standard atmosphere
 * (44 330 × (1 − (p ÷ 1013.25)^(1 ÷ 5.255)) m), smoothed over half a second. A floor = 3 m up or down that took at
 * least 4 s (faster = a lift, not counted). Weather moves the pressure too, but slowly (about 1 m an hour).
 */
class StairCounter(private val floorM: Double = 3.0, private val minMs: Long = 4_000) {
    companion object {
        fun altitude(hPa: Double): Double = 44_330.0 * (1 - (hPa / 1013.25).pow(1 / 5.255))
    }

    private var started = false
    private var last = 0L
    private var smooth = 0.0
    private var base = 0.0
    private var mark = 0.0
    private var bpmMark: Int? = null
    private var leftAt = -1L
    private var lastFloorAt = Long.MIN_VALUE / 2
    private var hPa: Double? = null
    private var up = 0
    private var down = 0
    private var lifts = 0
    private var since = 0L
    private val floors = ArrayList<StairFloor>()

    fun onPressure(t: Long, p: Double, bpm: Int?) {
        if (p !in 300.0..1100.0) return
        val alt = altitude(p)
        hPa = p
        if (!started) {
            started = true; last = t; smooth = alt; base = alt; mark = alt; bpmMark = bpm; since = t
            return
        }
        val dt = ((t - last) / 1000.0).coerceIn(0.0, 5.0)
        last = t
        smooth += dt / (0.5 + dt) * (alt - smooth)
        val d = smooth - mark
        if (abs(d) < 0.5) {
            leftAt = -1
            // resting on a level for over 5 s: the next climb starts from the heart rate now (passing a floor keeps the one at the floor)
            if (bpm != null && t - lastFloorAt > 5_000) bpmMark = bpm
            return
        }
        if (leftAt < 0) leftAt = t
        if (abs(d) >= floorM) {
            val upNow = d > 0
            if (t - leftAt < minMs) {
                // too fast for stairs: a lift (or a door slam's pressure jump): start again from here
                lifts++
                mark = smooth
                leftAt = -1
                bpmMark = bpm ?: bpmMark
                return
            }
            floors += StairFloor(t, upNow, bpmMark, bpm)
            lastFloorAt = t
            if (floors.size > 50) floors.removeAt(0)
            if (upNow) up++ else down++
            mark += if (upNow) floorM else -floorM
            bpmMark = bpm ?: bpmMark
            leftAt = t
        }
    }

    fun view(): StairsUi = StairsUi(
        altM = if (started) smooth - base else 0.0, up = up, down = down, lifts = lifts, floors = floors.toList(), hPa = hPa,
        moving = if (!started || leftAt < 0) 0 else if (smooth > mark) 1 else -1, since = since,
    )
}

// ---------------------------------------------------------------- C12 compass

object CompassMath {
    private val POINTS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    private val NAMES = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")

    fun norm(d: Double): Double = ((d % 360) + 360) % 360
    fun point(d: Double): String = POINTS[((norm(d) + 22.5) / 45).toInt() % 8]
    fun name(d: Double): String = NAMES[((norm(d) + 22.5) / 45).toInt() % 8]

    /** [bearing] seen from [heading]: −180..180, + = to the right. */
    fun rel(bearing: Double, heading: Double): Double = norm(bearing - heading).let { if (it > 180) it - 360 else it }

    fun words(rel: Double): String {
        val a = abs(rel)
        val side = if (rel > 0) "right" else "left"
        return when {
            a <= 15 -> "straight ahead"
            a <= 60 -> "ahead, to your $side"
            a <= 120 -> "to your $side"
            a <= 165 -> "behind you, to the $side"
            else -> "behind you"
        }
    }

    /** Home: the place you named Home, else the place Air Live guessed is home (night-time stays). */
    fun home(s: UiState): Pair<Double, Double>? =
        s.trail.named.firstOrNull { it.kind == PlaceKind.HOME }?.let { it.lat to it.lon }
            ?: s.trail.places.firstOrNull { it.guess == PlaceKind.HOME }?.let { it.lat to it.lon }

    /** Distance (m) and bearing (degrees from north) from here to [to]. */
    fun toward(lat: Double, lon: Double, to: Pair<Double, Double>): Pair<Double, Double> =
        TrackMath.dist(lat, lon, to.first, to.second) to Turn.bearing(lat, lon, to.first, to.second)
}

// ---------------------------------------------------------------- C5 phone against band

/** One hour of today: the band's synced steps, the phone's counted steps, minutes the band read a heart rate. */
data class HourCmp(val hour: Int, val band: Int?, val phone: Int?, val wornMin: Int?, val desk: Boolean, val bandOff: Boolean)

/** A stretch while Air Live was closed: the phone's count over it is known, not hour by hour. */
data class ClosedSpan(val from: Long, val to: Long, val phone: Int, val band: Int?)

data class PhoneVsBandUi(val hours: List<HourCmp>, val closed: List<ClosedSpan>) {
    val desk: List<Int> get() = hours.filter { it.desk }.map { it.hour }
    val off: List<Int> get() = hours.filter { it.bandOff }.map { it.hour }
    val hasPhone: Boolean get() = hours.any { it.phone != null } || closed.isNotEmpty()
}

/**
 * C5: steps per hour from each. The band's: its synced 10-minute blocks (hours past its last sync are left out). The
 * phone's: its step counter's readings, kept while Air Live is open (about once a minute); an hour counts only when
 * readings cover 90 % of it. Longer stretches without readings show as one total. Phone on the desk = the band counted
 * 300+ steps in an hour and the phone under a fifth of them. Band off the wrist = a finished hour with under 5 minutes
 * of heart readings.
 */
object PhoneVsBand {
    const val FINE_MS = 20 * 60_000L
    const val HOUR = 3_600_000L

    fun of(stepBins: List<Int>, hrMin: List<Int?>, bandUpTo: Long?, samples: List<CounterSample>, dayStart: Long, now: Long): PhoneVsBandUi {
        val hours = ((now - dayStart) / HOUR).toInt().coerceIn(0, 23)
        val perHour = 60 / BandHistory.BIN_MIN
        val phone = DoubleArray(hours + 1)
        val cover = LongArray(hours + 1)
        val closed = ArrayList<ClosedSpan>()
        val s = samples.filter { it.t in (dayStart - FINE_MS)..now }.sortedBy { it.t }
        for (k in 1 until s.size) {
            val a = s[k - 1]; val b = s[k]
            if (b.t <= a.t) continue
            val inc = if (b.count >= a.count) (b.count - a.count).toDouble() else b.count.toDouble()
            val gap = b.t - a.t
            if (gap <= FINE_MS || inc == 0.0) {
                // a short stretch (or none counted at all): spread evenly over it, hour by hour
                val from = max(a.t, dayStart); val to = min(b.t, now)
                var t0 = from
                while (t0 < to) {
                    val h = ((t0 - dayStart) / HOUR).toInt()
                    if (h !in 0..hours) break
                    val t1 = min(to, dayStart + (h + 1) * HOUR)
                    phone[h] += inc * (t1 - t0) / gap
                    cover[h] += t1 - t0
                    t0 = t1
                }
            } else if (b.t > dayStart) {
                val band = if (bandUpTo != null && b.t <= bandUpTo) binsBetween(stepBins, dayStart, max(a.t, dayStart), b.t) else null
                closed += ClosedSpan(max(a.t, dayStart), b.t, inc.roundToInt(), band)
            }
        }
        val hrEnd = hrMin.indexOfLast { it != null }.let { if (it < 0) null else dayStart + (it + 1) * 60_000L }
        val out = (0..hours).map { h ->
            val hs = dayStart + h * HOUR
            val hEnd = min(hs + HOUR, now)
            val band = if (bandUpTo != null && hEnd <= bandUpTo && h * perHour < stepBins.size)
                stepBins.subList(h * perHour, min((h + 1) * perHour, stepBins.size)).sum() else null
            val ph = if (hEnd > hs && cover[h] >= 0.9 * (hEnd - hs)) phone[h].roundToInt() else null
            val worn = if (hrEnd != null && hs + HOUR <= hrEnd) (h * 60 until min((h + 1) * 60, hrMin.size)).count { hrMin[it] != null } else null
            HourCmp(
                h, band, ph, worn,
                desk = band != null && ph != null && band >= 300 && ph < band / 5.0,
                bandOff = worn != null && worn < 5 && hs + HOUR <= now,
            )
        }
        return PhoneVsBandUi(out, closed.sortedByDescending { it.to - it.from }.take(3).sortedBy { it.from })
    }

    /** The band's steps from [from] to [to], taking each 10-minute block in proportion to its overlap. */
    fun binsBetween(bins: List<Int>, dayStart: Long, from: Long, to: Long): Int {
        val bin = BandHistory.BIN_MIN * 60_000L
        var sum = 0.0
        for (i in bins.indices) {
            val bs = dayStart + i * bin
            val o = min(to, bs + bin) - max(from, bs)
            if (o > 0) sum += bins[i] * o.toDouble() / bin
        }
        return sum.roundToInt()
    }
}
