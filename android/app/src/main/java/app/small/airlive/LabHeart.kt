package app.small.airlive

import android.hardware.Sensor
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Air Live 4.1 Heart tests, the heart part: A3 breathing coach, A4 stand-up test, A5 time to calm, A7 calories live,
 * A9 interval trainer, A13 heart pattern, A18 warm-up and cool-down, A21 your real maximum. Every heart value is the
 * band's own reading; everything here is worked out on the phone from those readings and is pure (tested off the phone).
 */

// ---------------------------------------------------------------- shared

object HeartMath {
    fun median(v: List<Double>): Double? {
        if (v.isEmpty()) return null
        val s = v.sorted()
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    /** Your usual for [key]: the median of your earlier results when there are 3 or more (the newest [skipT] left out). */
    fun usual(results: List<LabResult>, key: String, skipT: Long? = null): Double? =
        results.filter { it.key == key && it.t != skipT }.map { it.value }.takeIf { it.size >= 3 }?.let { median(it) }

    /** One value a second from [t0]: the last reading in each second (null = none that second). */
    fun perSecond(reads: List<Pair<Long, Int>>, t0: Long, secs: Int): Array<Int?> {
        val out = arrayOfNulls<Int>(max(secs, 0))
        for ((t, v) in reads) {
            val i = ((t - t0) / 1000).toInt()
            if (i in out.indices) out[i] = v
        }
        return out
    }

    /** Gaps of up to [maxGap] seconds filled on the straight line between their neighbours; longer gaps stay empty. */
    fun fillShort(v: Array<Int?>, maxGap: Int = 3): Array<Double?> {
        val out = arrayOfNulls<Double>(v.size)
        var last = -1
        for (i in v.indices) {
            val x = v[i] ?: continue
            out[i] = x.toDouble()
            if (last >= 0 && i - last in 2..maxGap + 1) {
                val a = v[last]!!.toDouble()
                for (j in last + 1 until i) out[j] = a + (x - a) * (j - last) / (i - last)
            }
            last = i
        }
        return out
    }

    fun clockWords(secs: Int): String = if (secs < 60) "$secs seconds" else "${secs / 60} minutes ${secs % 60}"
}

// ---------------------------------------------------------------- A3 breathing coach

/**
 * A3's state. [cycle] = seconds into the 10-second breath (in for 5, out for 5). [score] = how much of the heart's
 * up-and-down follows the breath (0 to 100), [swing] = the breath-paced rise and fall in bpm, [peakS] = seconds into
 * each breath where the heart is highest.
 */
data class BreathRun(
    override val kind: String = "breathe",
    val t0: Long = 0L,
    val secs: Int = 0,
    val total: Int = BreathTest.SECS,
    val bpm: Int? = null,
    val trace: List<Int?> = emptyList(),
    val score: Int? = null,
    val swing: Double? = null,
    val peakS: Double? = null,
    val used: Int = 0,
    val done: Boolean = false,
    /** 4.11 O7: the pace (breaths a minute) this try breathed at (Lab pref [BreathTest.PACE_PREF]; 6 by default). */
    val pace: Double = BreathTest.PACE,
) : LabRun {
    /** Seconds per breath at [pace] (10 at 6 a minute). */
    val cycleS: Double get() = BreathTest.cycleOf(pace)
    val cycle: Int get() = (secs % cycleS).toInt()
    val breathingIn: Boolean get() = secs % cycleS < cycleS / 2
}

class BreathTest(private val env: LabEnv) : LabTest {
    companion object {
        const val SECS = 120
        /** 6 breaths a minute: 10 s each, in for 5, out for 5 (the default; 4.11 O7 may set another pace). */
        const val CYCLE = 10
        /** 4.11 O7: the Lab pref holding the coach's pace in breaths a minute ("5.5"); absent = [PACE]. */
        const val PACE_PREF = "breathe.pace"
        const val PACE = 6.0

        /** The kept pace, or 6 when it is missing or outside 3 to 10 breaths a minute. */
        fun paceOf(v: String?): Double = v?.toDoubleOrNull()?.takeIf { it in 3.0..10.0 } ?: PACE

        /** Seconds per breath at [pace] breaths a minute. */
        fun cycleOf(pace: Double): Double = 60.0 / pace
        /** At least this many seconds with a reading (after filling gaps of up to 3 s) for a result. */
        const val MIN_USED = 90

        data class Fit(val score: Int, val swing: Double, val peakS: Double, val used: Int)

        /**
         * The heart's rise and fall against the breath: a straight-line trend is taken out, then the wave at the breathing
         * pace (0.1 Hz at 6 a minute; one wave every [cycleS] seconds) is fitted by least squares. Score = the share of what
         * is left that the wave explains (R², 0 to 100); swing = the wave's peak-to-trough height; peakS = where in the
         * breath the wave is highest.
         */
        fun fit(v: Array<Double?>, cycleS: Double = CYCLE.toDouble()): Fit? {
            val idx = v.indices.filter { v[it] != null }
            if (idx.size < 20) return null
            val n = idx.size.toDouble()
            val xs = idx.map { it + 0.5 }
            val ys = idx.map { v[it]!! }
            val mx = xs.average(); val my = ys.average()
            var sxy = 0.0; var sxx = 0.0
            for (k in xs.indices) { sxy += (xs[k] - mx) * (ys[k] - my); sxx += (xs[k] - mx) * (xs[k] - mx) }
            val slope = if (sxx == 0.0) 0.0 else sxy / sxx
            val r = xs.indices.map { ys[it] - (my + slope * (xs[it] - mx)) }
            val w = 2 * PI / cycleS
            var ss = 0.0; var sc = 0.0; var cc = 0.0; var rs = 0.0; var rc = 0.0
            for (k in xs.indices) {
                val s = sin(w * xs[k]); val c = cos(w * xs[k])
                ss += s * s; sc += s * c; cc += c * c; rs += r[k] * s; rc += r[k] * c
            }
            val det = ss * cc - sc * sc
            if (abs(det) < 1e-9) return null
            val a = (rs * cc - rc * sc) / det
            val b = (rc * ss - rs * sc) / det
            val tot = r.sumOf { it * it }
            val res = xs.indices.sumOf { k -> val f = a * sin(w * xs[k]) + b * cos(w * xs[k]); (r[k] - f) * (r[k] - f) }
            val r2 = if (tot <= 1e-9) 0.0 else (1 - res / tot).coerceIn(0.0, 1.0)
            val amp = sqrt(a * a + b * b)
            val phi = atan2(b, a)
            var peak = ((PI / 2 - phi) / w) % cycleS
            if (peak < 0) peak += cycleS
            return Fit((r2 * 100).roundToInt(), if (tot <= 1e-9) 0.0 else 2 * amp, peak, n.toInt())
        }
    }

    override val kind = "breathe"
    /** 4.11 O7: the pace kept from Your best breathing pace, else 6 a minute. */
    private val pace = paceOf(env.pref(PACE_PREF))
    private val cycleS = cycleOf(pace)
    /** 4.14 Z12: the coach paced by buzz (null while its switch is off or the band buzz has not passed its check: the coach as before). */
    private val pacer = CoachPace.pacer(env, cycleS)
    private var started = false
    private var t0 = 0L
    private var now = 0L
    private var stopped = false
    private var lastCue = -1
    private val reads = ArrayList<Pair<Long, Int>>()
    override val done: Boolean get() = started && (stopped || now - t0 >= SECS * 1000L)

    override fun start(t: Long) { started = true; t0 = t; now = t; cue() }
    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) { now = max(now, t); if (bpm in 25..240) reads += t to bpm; cue() }
    override fun onTick(t: Long) { now = max(now, t); cue() }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    /** A soft tick as each breath in starts (with Sounds on), a chime at the end. */
    private fun cue() {
        val s = secs()
        if (done) { if (lastCue != -2) { lastCue = -2; env.sound(UiSound.CHIME) }; return }
        val k = (s / cycleS).toInt()
        if (k != lastCue) { lastCue = k; env.sound(UiSound.TICK) }
        // 4.14 Z12: the phone at each phase change, the band at most every 20 s (L2's rules)
        pacer?.at(now - t0)
    }

    private fun secs() = ((now - t0) / 1000).toInt().coerceIn(0, SECS)

    private fun result(): Fit? {
        val s = secs()
        val v = HeartMath.fillShort(HeartMath.perSecond(reads, t0, s))
        val f = fit(v, cycleS) ?: return null
        return f.takeIf { it.used >= MIN_USED }
    }

    override fun view(): BreathRun {
        val s = secs()
        val f = if (done) result() else null
        return BreathRun(
            t0 = t0, secs = s, bpm = reads.lastOrNull()?.second, trace = HeartMath.perSecond(reads, t0, s).toList(),
            score = f?.score, swing = f?.swing, peakS = f?.peakS, used = f?.used ?: 0, done = done, pace = pace,
        )
    }

    override fun results(): List<LabResult> {
        val f = result() ?: return emptyList()
        return listOf(LabResult(env.now(), "lab.breath", f.score.toDouble(), "swing ${Fmt.num(f.swing, 1)} bpm; ${f.used} s with a reading; ${Pace.word(pace)} breaths a minute"))
    }
}

// ---------------------------------------------------------------- A4 stand-up test

enum class StandPhase { LYING, STAND, UP }

/** A4's state: lying (2 minutes), the call to stand (up to 30 s), then a minute standing. */
data class StandRun(
    override val kind: String = "standup",
    val phase: StandPhase = StandPhase.LYING,
    val left: Int = StandTest.LYING_S,
    val upSecs: Int = 0,
    val bpm: Int? = null,
    val lying: Double? = null,
    val peak: Int? = null,
    val peakS: Int? = null,
    val after: Int? = null,
    val rise: Int? = null,
    val byPhone: Boolean? = null,
    val restarts: Int = 0,
    val trace: List<Int?> = emptyList(),
    val standAtS: Int? = null,
    val failed: String? = null,
    val done: Boolean = false,
) : LabRun

class StandTest(private val env: LabEnv) : LabTest {
    companion object {
        const val LYING_S = 120
        /** The lying average: the last 60 s before the call. */
        const val BASE_S = 60
        const val WAIT_S = 30
        /** The peak is looked for in the first 30 s standing; the test ends after 60 s standing. */
        const val PEAK_S = 30
        const val UP_S = 60
        /** A turn of the phone this large (degrees) is a stand (or, while lying, a move that restarts the lying time). */
        const val TILT = 45.0

        fun angle(a: FloatArray, b: FloatArray): Double {
            val d = a[0] * b[0] + a[1] * b[1] + a[2] * b[2]
            val n = sqrt((a[0] * a[0] + a[1] * a[1] + a[2] * a[2]).toDouble()) * sqrt((b[0] * b[0] + b[1] * b[1] + b[2] * b[2]).toDouble())
            if (n < 1e-6) return 0.0
            return Math.toDegrees(acos((d / n).coerceIn(-1.0, 1.0)))
        }
    }

    override val kind = "standup"
    override val sensors = intArrayOf(Sensor.TYPE_ACCELEROMETER)
    override val rateUs = 50_000
    override val keepAlive = true
    private var started = false
    private var t0 = 0L
    private var now = 0L
    private var phase = StandPhase.LYING
    private var callT = 0L
    private var standT = 0L
    private var byPhone: Boolean? = null
    private var stopped = false
    private var failed: String? = null
    private var restarts = 0
    private var saidDone = false
    private val reads = ArrayList<Pair<Long, Int>>()
    private var g: FloatArray? = null
    private val refSum = FloatArray(3)
    private var refN = 0
    private var tiltNs = 0L

    override val done: Boolean get() = started && (stopped || failed != null || (phase == StandPhase.UP && now - standT >= UP_S * 1000L))

    override fun start(t: Long) {
        started = true; t0 = t; now = t
        env.say("Lie down and keep still for two minutes")
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
        step()
    }

    override fun onTick(t: Long) { now = max(now, t); step() }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != Sensor.TYPE_ACCELEROMETER || v.size < 3 || done) return
        val p = g
        g = if (p == null) floatArrayOf(v[0], v[1], v[2]) else FloatArray(3) { 0.8f * p[it] + 0.2f * v[it] }
        val cur = g!!
        val lyingS = (now - t0) / 1000
        if (phase == StandPhase.LYING && lyingS in 5 until 10) {
            for (i in 0..2) refSum[i] += cur[i]
            refN++
        }
        val ref = if (refN > 0) FloatArray(3) { refSum[it] / refN } else return
        val tilted = angle(cur, ref) > TILT
        if (!tilted) { tiltNs = 0; return }
        if (tiltNs == 0L) tiltNs = tNs
        when (phase) {
            // a big move while lying: the lying time starts again (the lying average must be lying)
            StandPhase.LYING -> if (lyingS >= 10 && tNs - tiltNs >= 1_000_000_000L) restartLying()
            StandPhase.STAND -> if (tNs - tiltNs >= 500_000_000L) stood(true)
            StandPhase.UP -> {}
        }
    }

    override fun act(what: String) { if (what == "stand" && phase == StandPhase.STAND) stood(false) }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    private fun restartLying() {
        restarts++
        t0 = now
        reads.clear()
        refSum.fill(0f); refN = 0; tiltNs = 0
        env.say("You moved. Lying time starts again")
    }

    private fun step() {
        when (phase) {
            StandPhase.LYING -> if (now - t0 >= LYING_S * 1000L) {
                phase = StandPhase.STAND
                callT = t0 + LYING_S * 1000L
                tiltNs = 0
                env.say("Stand up now")
                env.buzz(longArrayOf(0, 400))
            }
            StandPhase.STAND -> if (now - callT > WAIT_S * 1000L) failed = "No stand found in 30 seconds: nothing kept. Try again and tap I am standing if the phone misses it."
            StandPhase.UP -> if (now - standT >= UP_S * 1000L && !stopped && !saidDone) { saidDone = true; env.say("Done") }
        }
    }

    private fun stood(phone: Boolean) {
        phase = StandPhase.UP
        standT = now
        byPhone = phone
        env.buzz(longArrayOf(0, 150))
    }

    private fun lyingAvg(): Pair<Double, Int>? {
        if (callT == 0L) return null
        val r = reads.filter { it.first in (callT - BASE_S * 1000L) until callT }
        if (r.size < 30) return null
        return r.map { it.second }.average() to r.size
    }

    override fun view(): StandRun {
        val base = lyingAvg()
        val up = if (phase == StandPhase.UP) reads.filter { it.first > standT && it.first <= standT + PEAK_S * 1000L } else emptyList()
        val pk = up.maxByOrNull { it.second }
        val upSecs = if (phase == StandPhase.UP) ((now - standT) / 1000).toInt().coerceIn(0, UP_S) else 0
        val after = if (phase == StandPhase.UP && upSecs >= UP_S) reads.filter { it.first in (standT + 50_000)..(standT + 60_000) }.takeIf { it.isNotEmpty() }?.map { it.second }?.average()?.roundToInt() else null
        val rise = if (base != null && pk != null && upSecs >= PEAK_S && up.size >= 15) (pk.second - base.first).roundToInt() else null
        val from = if (phase == StandPhase.LYING) t0 else callT - LYING_S * 1000L
        val endS = ((now - from) / 1000).toInt().coerceAtLeast(0)
        val why = when {
            failed != null || rise != null || !done -> null
            stopped && (phase != StandPhase.UP || upSecs < PEAK_S) -> "Stopped before the end: nothing kept."
            else -> "Too few readings to work it out (the band needs to send at least 30 while lying and 15 after standing)."
        }
        return StandRun(
            phase = phase, left = (LYING_S - ((now - t0) / 1000).toInt()).coerceIn(0, LYING_S), upSecs = upSecs,
            bpm = reads.lastOrNull()?.second, lying = base?.first, peak = pk?.second, peakS = pk?.let { ((it.first - standT) / 1000).toInt() },
            after = after, rise = rise, byPhone = byPhone, restarts = restarts,
            trace = HeartMath.perSecond(reads, from, minOf(endS + 1, LYING_S + WAIT_S + UP_S)).toList(),
            standAtS = if (phase == StandPhase.UP) ((standT - from) / 1000).toInt() else null,
            failed = failed ?: why,
            done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val rise = r.rise ?: return emptyList()
        val extra = "lying ${Fmt.num(r.lying ?: 0.0)} bpm; peak ${r.peak} bpm ${r.peakS} s after standing" +
            (r.after?.let { "; after 1 min $it bpm" } ?: "") + if (r.byPhone == true) "; stand found by the phone" else "; stand tapped"
        return listOf(LabResult(env.now(), "lab.standup", rise.toDouble(), extra))
    }
}

// ---------------------------------------------------------------- A9 interval trainer

enum class IntervalPhase { WORK, REST }

/** A9's state: the round, the phase, how far the heart is from this phase's number, and the rounds done. */
data class IntervalRun(
    override val kind: String = "intervals",
    val work: Int = 0,
    val rest: Int = 0,
    val round: Int = 1,
    val phase: IntervalPhase = IntervalPhase.WORK,
    val phaseSecs: Int = 0,
    val secs: Int = 0,
    val bpm: Int? = null,
    val from: Int? = null,
    val noReadingS: Int = 0,
    /** Seconds of each work phase (to the work number) and each rest (from the work number down to the rest number). */
    val works: List<Int> = emptyList(),
    val rests: List<Int> = emptyList(),
    val bad: String? = null,
    val done: Boolean = false,
) : LabRun {
    val target: Int get() = if (phase == IntervalPhase.WORK) work else rest

    /** 0..1: how far the heart has come from where this phase started towards its number (the ring). */
    val progress: Float get() {
        val b = bpm ?: return 0f
        val f = from ?: return 0f
        if (f == target) return 1f
        return ((b - f).toFloat() / (target - f)).coerceIn(0f, 1f)
    }
}

class IntervalTest(private val env: LabEnv, private val arg: String) : LabTest {
    companion object {
        /** Readings in a row at or past the number before a phase turns (one stray reading does not). */
        const val HITS = 3
        const val MAX_MS = 2 * 60 * 60_000L

        /** "160:120" -> (160, 120); null unless work is 80..220, rest 50..200 and work at least 10 above rest. */
        fun parse(arg: String): Pair<Int, Int>? {
            val p = arg.split(':')
            val w = p.getOrNull(0)?.trim()?.toIntOrNull() ?: return null
            val r = p.getOrNull(1)?.trim()?.toIntOrNull() ?: return null
            return (w to r).takeIf { w in 80..220 && r in 50..200 && w - r >= 10 }
        }
    }

    override val kind = "intervals"
    override val keepAlive = true
    private val targets = parse(arg)
    private var started = false
    private var t0 = 0L
    private var now = 0L
    private var stopped = false
    private var phase = IntervalPhase.WORK
    private var phaseT = 0L
    private var round = 1
    private var hits = 0
    private var firstHitT = 0L
    private var from: Int? = null
    private var last: Pair<Long, Int>? = null
    private val works = ArrayList<Int>()
    private val rests = ArrayList<Int>()

    override val done: Boolean get() = started && (stopped || targets == null || now - t0 >= MAX_MS)

    override fun start(t: Long) {
        started = true; t0 = t; now = t; phaseT = t
        if (targets != null) env.say("Round one. Work until ${targets.first}")
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm !in 25..240 || targets == null || done) return
        last = t to bpm
        if (from == null) from = bpm
        val reached = if (phase == IntervalPhase.WORK) bpm >= targets.first else bpm <= targets.second
        if (!reached) { hits = 0; return }
        if (hits == 0) firstHitT = t
        hits++
        if (hits < HITS) return
        hits = 0
        val secs = ((firstHitT - phaseT) / 1000).toInt()
        if (phase == IntervalPhase.WORK) {
            works += secs
            phase = IntervalPhase.REST
            env.say("Rest until ${targets.second}")
            env.buzz(longArrayOf(0, 300, 150, 300))
        } else {
            rests += secs
            round++
            phase = IntervalPhase.WORK
            env.say("Round $round. Go")
            env.buzz(longArrayOf(0, 600))
        }
        phaseT = firstHitT
        from = bpm
    }

    override fun onTick(t: Long) { now = max(now, t) }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): IntervalRun = IntervalRun(
        work = targets?.first ?: 0, rest = targets?.second ?: 0, round = round, phase = phase,
        phaseSecs = ((now - phaseT) / 1000).toInt().coerceAtLeast(0), secs = ((now - t0) / 1000).toInt().coerceAtLeast(0),
        bpm = last?.second, from = from, noReadingS = last?.let { ((now - it.first) / 1000).toInt().coerceAtLeast(0) } ?: ((now - t0) / 1000).toInt(),
        works = works.toList(), rests = rests.toList(),
        bad = if (targets == null) "Pick a work number at least 10 above the rest number." else null, done = done,
    )

    /** Kept: the average seconds to fall from the work number to the rest number, once at least one rest is done. */
    override fun results(): List<LabResult> {
        val t = targets ?: return emptyList()
        if (rests.isEmpty()) return emptyList()
        val avg = rests.average()
        return listOf(LabResult(env.now(), "lab.intervals", avg.roundToInt().toDouble(),
            "${rests.size} rounds; work until ${t.first}; rest until ${t.second}; fastest ${rests.min()} s"))
    }
}

// ---------------------------------------------------------------- A13 heart pattern

/** A13's state: each second's reading against the next second's, as (x, y) dots. Visual only: not HRV. */
data class PatternRun(
    override val kind: String = "pattern",
    val secs: Int = 0,
    val bpm: Int? = null,
    val pairs: List<Pair<Int, Int>> = emptyList(),
    val lo: Int? = null,
    val hi: Int? = null,
    val done: Boolean = false,
) : LabRun

class PatternTest(private val env: LabEnv) : LabTest {
    companion object {
        const val MIN_S = 60
        const val MAX_S = 600
        const val KEEP = 600

        /** Dots from one value a second: a dot only where two seconds in a row both have a reading. */
        fun pairs(v: Array<Int?>): List<Pair<Int, Int>> = (0 until v.size - 1).mapNotNull { i -> v[i]?.let { a -> v[i + 1]?.let { b -> a to b } } }
    }

    override val kind = "pattern"
    private var started = false
    private var t0 = 0L
    private var now = 0L
    private var stopped = false
    private val reads = ArrayList<Pair<Long, Int>>()
    override val done: Boolean get() = started && (stopped || now - t0 >= MAX_S * 1000L)

    override fun start(t: Long) { started = true; t0 = t; now = t }
    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) { now = max(now, t); if (bpm in 25..240) reads += t to bpm }
    override fun onTick(t: Long) { now = max(now, t) }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): PatternRun {
        val s = ((now - t0) / 1000).toInt().coerceIn(0, MAX_S)
        val p = pairs(HeartMath.perSecond(reads, t0, s + 1)).takeLast(KEEP)
        return PatternRun(secs = s, bpm = reads.lastOrNull()?.second, pairs = p, lo = p.minOfOrNull { minOf(it.first, it.second) },
            hi = p.maxOfOrNull { max(it.first, it.second) }, done = done)
    }
}

// ---------------------------------------------------------------- A18 warm-up and cool-down

enum class WarmPhase { WARMING, WORKING, COOLING }

/** A18's state: when the heart reached working level, then the cool-down to resting + 10. */
data class WarmRun(
    override val kind: String = "warmup",
    val phase: WarmPhase = WarmPhase.WARMING,
    val zone: Int = 2,
    val level: Int = 0,
    val coolTo: Int = 0,
    val secs: Int = 0,
    val bpm: Int? = null,
    val warmS: Int? = null,
    val workS: Int = 0,
    val coolS: Int = 0,
    val coolFrom: Int? = null,
    val cooledS: Int? = null,
    val bad: String? = null,
    val done: Boolean = false,
) : LabRun {
    /** 0..1 of the cool-down: from the heart rate at the stop down to resting + 10. */
    val coolProgress: Float get() {
        val f = coolFrom ?: return 0f
        val b = bpm ?: return 0f
        if (f <= coolTo) return 1f
        return ((f - b).toFloat() / (f - coolTo)).coerceIn(0f, 1f)
    }
}

class WarmTest(private val env: LabEnv, private val arg: String) : LabTest {
    companion object {
        /** Working level held this long (every reading at or above it) = warm. */
        const val WARM_HOLD_S = 15
        /** Back at resting + 10 for this long (every reading at or below) = cooled down. */
        const val COOL_HOLD_S = 10
        const val COOL_PLUS = 10
        const val MAX_COOL_S = 30 * 60
        const val MAX_S = 4 * 60 * 60

        /** The first reading of the newest span of [hold] seconds whose readings all pass [ok] (null = none yet). */
        fun heldSince(reads: List<Pair<Long, Int>>, now: Long, hold: Int, after: Long, ok: (Int) -> Boolean): Long? {
            var first: Long? = null
            var prev: Long? = null
            for ((t, v) in reads) {
                if (t < after) continue
                if (!ok(v) || (prev != null && t - prev > 3_000)) { first = if (ok(v)) t else null; prev = t; continue }
                if (first == null) first = t
                prev = t
            }
            val f = first ?: return null
            return f.takeIf { (prev ?: f) - f >= (hold - 1) * 1000L && now - (prev ?: f) <= 3_000 }
        }
    }

    override val kind = "warmup"
    override val keepAlive = true
    private val zone = arg.toIntOrNull()?.takeIf { it in 1..4 } ?: 2
    private var zones: Zones? = null
    private var started = false
    private var t0 = 0L
    private var now = 0L
    private var stopped = false
    private var phase = WarmPhase.WARMING
    private var warmT: Long? = null
    private var coolT = 0L
    private var coolFrom: Int? = null
    private var cooledT: Long? = null
    private val reads = ArrayList<Pair<Long, Int>>()

    private val level: Int get() = zones?.bounds?.get(zone - 1) ?: 0
    private val coolTo: Int get() = (zones?.rest ?: 0) + COOL_PLUS

    override val done: Boolean get() = started && (stopped || zones == null || cooledT != null ||
        (phase == WarmPhase.COOLING && now - coolT >= MAX_COOL_S * 1000L) || now - t0 >= MAX_S * 1000L)

    override fun start(t: Long) {
        started = true; t0 = t; now = t
        zones = env.ui().zones
        zones?.let { env.say("Warm-up started. Working level is ${level}") }
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm !in 25..240 || done) return
        reads += t to bpm
        if (reads.size > 4 * 3600) reads.subList(0, reads.size - 4 * 3600).clear()
        val z = zones ?: return
        when (phase) {
            WarmPhase.WARMING -> heldSince(reads, t, WARM_HOLD_S, t0) { it >= level }?.let { w ->
                warmT = w
                phase = WarmPhase.WORKING
                val s = ((w - t0) / 1000).toInt()
                env.say("Warm after ${s / 60} minutes ${s % 60}")
                env.buzz(longArrayOf(0, 300))
            }
            WarmPhase.WORKING -> {}
            WarmPhase.COOLING -> heldSince(reads, t, COOL_HOLD_S, coolT) { it <= z.rest + COOL_PLUS }?.let { c ->
                cooledT = c
                env.say("Cool-down done")
                env.buzz(longArrayOf(0, 300, 150, 300))
            }
        }
    }

    override fun onTick(t: Long) { now = max(now, t) }

    /** "cool": the workout is over, the cool-down starts. */
    override fun act(what: String) {
        if (what != "cool" || phase == WarmPhase.COOLING || zones == null) return
        phase = WarmPhase.COOLING
        coolT = now
        coolFrom = reads.lastOrNull()?.second
        env.say("Cool-down. Walk easy until your heart is near resting")
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): WarmRun = WarmRun(
        phase = phase, zone = zone, level = level, coolTo = coolTo, secs = ((now - t0) / 1000).toInt().coerceAtLeast(0),
        bpm = reads.lastOrNull()?.second, warmS = warmT?.let { ((it - t0) / 1000).toInt() },
        workS = warmT?.let { ((if (phase == WarmPhase.COOLING) coolT else now) - it).div(1000).toInt().coerceAtLeast(0) } ?: 0,
        coolS = if (phase == WarmPhase.COOLING) (((cooledT ?: now) - coolT) / 1000).toInt().coerceAtLeast(0) else 0,
        coolFrom = coolFrom, cooledS = cooledT?.let { ((it - coolT) / 1000).toInt().coerceAtLeast(0) },
        bad = if (started && zones == null) "Needs your age and a resting heart rate for the working level (Settings > Your body and goals)." else null,
        done = done,
    )

    /** Kept: the warm-up time when it was reached; the cool-down time when it was done (after a warm-up). */
    override fun results(): List<LabResult> {
        val z = zones ?: return emptyList()
        val w = warmT ?: return emptyList()
        val first = reads.firstOrNull { it.first >= t0 }?.second
        val out = mutableListOf(LabResult(env.now(), "lab.warmup", ((w - t0) / 1000).toDouble(), "to $level bpm (zone $zone)" + (first?.let { " from $it bpm" } ?: "")))
        cooledT?.let { c -> out += LabResult(env.now(), "lab.cooldown", ((c - coolT) / 1000).toDouble(), "to ${z.rest + COOL_PLUS} bpm" + (coolFrom?.let { " from $it bpm" } ?: "")) }
        return out
    }
}

// ---------------------------------------------------------------- A5, A21, A7: what listens whenever the band is linked

/**
 * Fork A's listener (the hub creates one): A5 finds spikes while you sit still and times the settle; A21 keeps the
 * highest heart rate held for 10 seconds; A7 logs each minute's average for the calories since the band's last sync.
 */
class CalmWatch(private val env: LabEnv) : LabWatch {
    private val calm = CalmSpotter(env)
    private val held = HeldPeak(env)
    private val burn = BurnLog(env)

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        try { calm.onBpm(t, bpm) } catch (_: Exception) {}
        try { held.onBpm(t, bpm) } catch (_: Exception) {}
        try { burn.onBpm(t, bpm) } catch (_: Exception) {}
    }

    override fun onTick(t: Long) {
        try { calm.onTick(t) } catch (_: Exception) {}
        try { held.onTick(t) } catch (_: Exception) {}
        try { burn.onTick(t) } catch (_: Exception) {}
    }
}

/**
 * A5: after 2 minutes still, a spike = 5 s at 15 bpm or more over the median of the 2 minutes before. Time to calm = from
 * the spike's peak until the first reading of 10 s that all stay within 5 bpm of that median. Dropped when you move,
 * the band stops sending for 15 s or it takes over 10 minutes.
 */
class CalmSpotter(private val env: LabEnv) {
    companion object {
        const val RISE = 15
        const val SETTLE = 5
        const val HOLD_S = 5
        const val QUIET_S = 120
        const val CALM_S = 10
        const val MAX_S = 600
        const val GAP_MS = 15_000L
        const val REST_MS = 60_000L
    }

    private val reads = ArrayDeque<Pair<Long, Int>>()
    private var stillSince = -1L
    private var lastT = -1L
    private var aboveSince = -1L
    private var base: Double? = null
    private var peak = 0
    private var peakT = 0L
    private var restUntil = 0L

    /** Still = not recording, no test running, no phone steps, and the phone's activity says still (or is not allowed). */
    private fun still(): Boolean {
        val s = env.ui()
        return !s.recording && !s.lab.running && (s.spm ?: 0) == 0 && (s.doing == null || s.doing == Doing.STILL)
    }

    private fun checkStill(t: Long) {
        if (!still()) { stillSince = -1; aboveSince = -1; base = null; return }
        if (stillSince < 0) stillSince = t
    }

    fun onTick(t: Long) {
        checkStill(t)
        if (lastT >= 0 && t - lastT > GAP_MS) { base = null; aboveSince = -1 }
    }

    fun onBpm(t: Long, bpm: Int) {
        if (bpm !in 30..230) return
        if (lastT >= 0 && t - lastT > GAP_MS) { reads.clear(); base = null; aboveSince = -1; stillSince = -1 }
        lastT = t
        checkStill(t)
        reads.addLast(t to bpm)
        while (reads.isNotEmpty() && reads.first().first < t - 180_000) reads.removeFirst()
        val b = base
        if (b != null) {
            if (stillSince < 0) return // moved: checkStill dropped it
            if (bpm > peak) { peak = bpm; peakT = t }
            if (t - peakT > MAX_S * 1000L) { base = null; return }
            val win = reads.filter { it.first >= t - CALM_S * 1000L && it.first > peakT }
            if (win.isNotEmpty() && t - win.first().first >= (CALM_S - 1) * 1000L && win.all { it.second <= b + SETTLE }) {
                val settleT = win.first().first
                val secs = ((settleT - peakT) / 1000.0).roundToInt()
                env.keep(LabResult(peakT, "lab.calm", secs.toDouble(), "peak $peak bpm from ${b.roundToInt()} bpm"))
                base = null
                restUntil = t + REST_MS
            }
            return
        }
        if (stillSince < 0 || t < restUntil || t - stillSince < QUIET_S * 1000L) { aboveSince = -1; return }
        val before = reads.filter { it.first >= t - QUIET_S * 1000L && it.first < t - 10_000 }.map { it.second.toDouble() }
        if (before.size < 60) return
        val med = HeartMath.median(before) ?: return
        if (bpm < med + RISE) { aboveSince = -1; return }
        if (aboveSince < 0) aboveSince = t
        if (t - aboveSince >= HOLD_S * 1000L) {
            base = med
            val since = reads.filter { it.first >= aboveSince }
            val p = since.maxBy { it.second }
            peak = p.second; peakT = p.first
            aboveSince = -1
        }
    }
}

/**
 * A21 (live part): the lowest reading of every 10-second span with no gap over 3 s is a heart rate you held for 10 s;
 * the day's best is kept as lab.held10 once it has not risen for a minute. Your real maximum (lab.realMax), once the
 * A21 screen has worked it out, is raised when a new held peak passes it.
 */
class HeldPeak(private val env: LabEnv, private val zone: ZoneId = ZoneId.systemDefault()) {
    private val win = ArrayDeque<Pair<Long, Int>>()
    private var day: LocalDate? = null
    private var kept = 0
    private var pending = 0
    private var pendingT = 0L

    fun onBpm(t: Long, bpm: Int) {
        if (bpm !in 30..230) return
        if (win.isNotEmpty() && t - win.last().first > 3_000) win.clear()
        win.addLast(t to bpm)
        while (win.first().first < t - 10_000) win.removeFirst()
        if (t - win.first().first >= 9_000) consider(win.minOf { it.second }, t)
        flush(t)
    }

    fun onTick(t: Long) = flush(t)

    private fun consider(held: Int, t: Long) {
        val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
        if (d != day) {
            if (day != null) keepNow(t) // the old day's peak first
            day = d
            pending = 0
            kept = env.results().filter { it.key == RealMax.HELD && Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == d }
                .maxOfOrNull { it.value.toInt() } ?: 0
        }
        if (held > max(kept, pending)) { pending = held; pendingT = t }
    }

    private fun flush(t: Long) { if (pending > kept && t - pendingT >= 60_000) keepNow(t) }

    private fun keepNow(t: Long) {
        if (pending <= kept) return
        val v = pending
        val at = pendingT
        kept = v
        pending = 0
        env.keep(LabResult(at, RealMax.HELD, v.toDouble(), "held 10 s with the band linked"))
        if (env.results().none { it.key == RealMax.KEY }) return
        // round 6 C-144: raised past the best kept in the last 90 days (an older one no longer counts), kept at the peak's time
        val best = env.results().filter { it.key == RealMax.KEY && at - it.t <= RealMax.DAYS * 86_400_000L }.maxOfOrNull { it.value } ?: 0.0
        if (v > best) env.keep(LabResult(at, RealMax.KEY, v.toDouble(), "held 10 s with the band linked, ${Fmt.dayMonth(Instant.ofEpochMilli(at).atZone(zone).toLocalDate())}"))
    }
}

/** A21: your real maximum from what the band measured (pure; the screen reads the synced minutes). */
object RealMax {
    const val DAYS = 90L
    const val KEY = "lab.realMax"
    const val HELD = "lab.held10"
    const val PREF = "realmax.use"
    /** The band's heart readings must be at most this many seconds apart for a minute's low to count as held. */
    const val GRAIN_S = 10L

    data class Peak(val bpm: Int, val t: Long, val synced: Boolean)

    /** The best heart rate held for 10 s with the band linked to Air Live, in the 90 days before [now]. */
    fun live(results: List<LabResult>, now: Long): Peak? = results
        .filter { it.key == HELD && it.t <= now && now - it.t <= DAYS * 86_400_000L && it.value in 40.0..230.0 }
        .maxWithOrNull(compareBy<LabResult> { it.value }.thenBy { it.t })?.let { Peak(it.value.toInt(), it.t, false) }

    /**
     * The best from the band's synced minutes: a minute's lowest reading, when every reading of that minute was at or
     * above it (so it was held for the minute), both its neighbours were worn and the band reads at least every 10 s.
     */
    fun synced(days: Map<LocalDate, Minutes>, grainS: Long?, zone: ZoneId): Peak? {
        if (grainS == null || grainS > GRAIN_S) return null
        var best: Peak? = null
        for ((d, m) in days) {
            val lo = m.lo ?: continue
            val start = d.atStartOfDay(zone).toInstant().toEpochMilli()
            for (i in 1 until m.size - 1) {
                val v = lo[i]
                if (v !in 40..230 || m.hr[i - 1] == 0 || m.hr[i + 1] == 0 || m.hr[i] == 0) continue
                val t = start + i * 60_000L
                if (best == null || v > best.bpm || (v == best.bpm && t > best.t)) best = Peak(v, t, true)
            }
        }
        return best
    }

    fun best(vararg p: Peak?): Peak? = p.filterNotNull().maxWithOrNull(compareBy<Peak> { it.bpm }.thenBy { it.t })

    /** Round 6 C-144: the resting rate the zones themselves use (UiState.zones, Ui.kt), never today's read alone. */
    fun restOf(s: UiState): Int? = s.history?.restingHr ?: s.restLatest?.first ?: s.restTyped

    /**
     * Round 6 C-144: the best held in the 90 days before [now], from the live 10-s peaks and the kept values (each kept at
     * its peak's own time), so a peak older than 90 days drops out and the maximum can come down. Null = none in 90 days.
     */
    fun held90(results: List<LabResult>, now: Long): Int? = results
        .filter { (it.key == HELD || it.key == KEY) && it.t <= now && now - it.t <= DAYS * 86_400_000L && it.value in 40.0..230.0 }
        .maxOfOrNull { it.value.toInt() }

    /** Round 6 C-144: the real maximum the zones use whenever they are built: with its switch on, [held90]; null = 220 − age. */
    fun inUse(results: List<LabResult>, prefs: Map<String, String>, now: Long): Int? =
        if (prefs[PREF] == "1") held90(results, now) else null

    /** Why it cannot set your zones (null = it can). Under 90 % of 220 − age it is probably not your maximum yet. */
    fun unusable(bpm: Int, age: Int?, rest: Int?): String? = when {
        age == null || rest == null -> "Your zones need your age and a resting heart rate first."
        bpm < rest + 30 || bpm > 230 -> "Out of the range zones can use."
        bpm < 0.9 * (220 - age) -> "It is under 90 % of the age estimate (${220 - age} bpm), so it is probably not your maximum yet: the zones keep the age estimate."
        else -> null
    }
}

// ---------------------------------------------------------------- A7 calories, live

/**
 * A7 (live part): each minute with at least 20 readings, its average is added to the prefs line "a7.min" (minute:bpm),
 * keeping only today's minutes after the band's newest sync.
 */
class BurnLog(private val env: LabEnv) {
    private var minute = -1L
    private var sum = 0L
    private var n = 0

    fun onBpm(t: Long, bpm: Int) {
        if (bpm !in 30..230) return
        roll(t)
        sum += bpm; n++
    }

    fun onTick(t: Long) = roll(t)

    private fun roll(t: Long) {
        val m = t / 60_000
        if (m == minute) return
        val done = minute
        val avg = if (n >= LiveBurn.MIN_READS) (sum.toDouble() / n).roundToInt() else null
        minute = m; sum = 0; n = 0
        if (done < 0 || avg == null) return
        val after = env.ui().history?.newest?.toEpochMilli()?.div(60_000) ?: (done - 24 * 60)
        val keep = (LiveBurn.parse(env.pref(LiveBurn.PREF)) + (done to avg)).filter { it.first > after && it.first > done - 24 * 60 }
        env.setPref(LiveBurn.PREF, LiveBurn.format(keep))
    }
}

object LiveBurn {
    const val PREF = "a7.min"
    /** Shared with A11's walk test: typed weight (kg) and sex ("m" / "f"), asked once. */
    const val PREF_KG = "walk.kg"
    const val PREF_SEX = "walk.sex"
    const val MIN_READS = 20
    /** The formula is for exercise: under this, a minute counts at the band's own resting rate. */
    const val MIN_BPM = 90
    const val MAX_BPM = 200

    /**
     * Keytel et al. 2005 (Journal of Sports Sciences 23: 289-297): energy in kcal a minute from heart rate (bpm),
     * weight (kg), age and sex, for exercise heart rates.
     */
    fun keytel(bpm: Double, kg: Double, age: Int, male: Boolean): Double =
        if (male) (-55.0969 + 0.6309 * bpm + 0.1988 * kg + 0.2017 * age) / 4.184
        else (-20.4022 + 0.4472 * bpm - 0.1263 * kg + 0.074 * age) / 4.184

    fun parse(s: String?): List<Pair<Long, Int>> = s.orEmpty().split(',').mapNotNull { p ->
        val (m, v) = p.split(':').takeIf { it.size == 2 } ?: return@mapNotNull null
        val mm = m.toLongOrNull() ?: return@mapNotNull null
        val vv = v.toIntOrNull()?.takeIf { it in 30..230 } ?: return@mapNotNull null
        mm to vv
    }.distinctBy { it.first }.sortedBy { it.first }

    fun format(v: List<Pair<Long, Int>>): String = v.sortedBy { it.first }.joinToString(",") { "${it.first}:${it.second}" }

    fun sexOf(p: String?): Boolean? = when (p) { "m" -> true; "f" -> false; else -> null }

    /** The band's newest weight (kg), else the one typed. */
    fun weight(s: UiState, typed: String?): Double? {
        val h = s.history
        h?.trends?.get(Kind.WEIGHT)?.lastOrNull()?.value?.takeIf { it in 25.0..300.0 }?.let { return it }
        h?.more?.get(Kind.WEIGHT)?.takeIf { it in 25.0..300.0 }?.let { return it }
        return typed?.toDoubleOrNull()?.takeIf { it in 25.0..300.0 }
    }

    fun bandWeight(s: UiState): Double? = weight(s, null)

    /** The band's resting burn today, kcal a minute: (total − active) ÷ minutes from midnight to its newest sync. */
    fun restRate(day: BandDay?, zone: ZoneId): Double? {
        val d = day ?: return null
        val tot = d.totalKcal ?: return null
        val act = d.activeKcal ?: return null
        val nw = d.newest ?: return null
        val mins = java.time.Duration.between(nw.atZone(zone).toLocalDate().atStartOfDay(zone).toInstant(), nw).toMinutes()
        if (mins < 60) return null
        return ((tot - act) / mins).takeIf { it in 0.5..3.0 }
    }

    /** Minutes since the band's sync, with a live reading, and the ones of them over [MIN_BPM]. */
    data class Since(val kcal: Double, val span: Int, val live: Int, val worked: Int, val skipped: Int)

    /**
     * The estimate for the minutes after the band's newest sync ([syncMin], epoch minutes) up to [nowMin]: a minute over
     * 90 bpm by Keytel's formula (never under the resting rate), one under at the band's resting rate; minutes with no
     * live reading are not counted (nothing is guessed for them). Null without what the formula needs.
     */
    fun since(mins: List<Pair<Long, Int>>, syncMin: Long, nowMin: Long, kg: Double?, age: Int?, male: Boolean?, rest: Double?): Since? {
        if (kg == null || age == null || male == null) return null
        var kcal = 0.0; var live = 0; var worked = 0; var skipped = 0
        for ((m, bpm) in mins) {
            if (m <= syncMin || m > nowMin) continue
            live++
            if (bpm >= MIN_BPM) {
                worked++
                kcal += max(keytel(bpm.coerceAtMost(MAX_BPM).toDouble(), kg, age, male), rest ?: 0.0)
            } else if (rest != null) kcal += rest else skipped++
        }
        return Since(kcal, (nowMin - syncMin).toInt().coerceAtLeast(0), live, worked, skipped)
    }

    /** Burning now, kcal a minute, from the last 30 s average (null under 90 bpm or without the inputs). */
    fun now(hh: List<Int>, kg: Double?, age: Int?, male: Boolean?): Double? {
        if (kg == null || age == null || male == null || hh.size < 10) return null
        val avg = hh.takeLast(30).average()
        if (avg < MIN_BPM) return null
        return keytel(avg.coerceAtMost(MAX_BPM.toDouble()), kg, age, male)
    }
}
