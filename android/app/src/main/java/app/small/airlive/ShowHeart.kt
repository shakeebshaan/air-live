package app.small.airlive

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/* 4.2 Show, fork C: the pure logic behind ClearShowHeart.kt (tested in ShowHeartTest). */

// ---------------------------------------------------------------- G12 / G13 / G18 the moments

/**
 * G12 / G13 / G18: reads the state once a second and returns a moment when the zone changed (held 15 s, see ZoneShift),
 * the top zone was entered, the heart came back to rest, today's steps crossed the goal, or a record fell.
 * - Zone moments come only from fresh live readings (band connected, a reading under 3 s old, zones known), at least
 *   [gapMs] apart; after a minute without a reading the watch starts over (no "zone down" from a stale zone).
 * - The goal moment fires once a day, and only after steps under the goal were seen that day (a first read already past
 *   it, or yesterday's total read just after midnight, never fires).
 * - A personal-best moment fires when a record improves on the value first seen this run (the first read never fires), once a
 *   day per record, and only for a record set today or yesterday (an older day filled in later is not a moment).
 * One moment a second: the others wait for the next second.
 */
class MomentWatch(zone: ZoneId? = null, private val gapMs: Long = 30_000L, private val holdS: Int = 15) {
    // critic C-5: the time zone is read at every write and read (a flight or a DST change while the app lives); tests fix it
    private val fixedZone = zone
    private val zone: ZoneId get() = fixedZone ?: ZoneId.systemDefault()
    companion object {
        /** The first goal (PriceGoals.FIRST_STEPS); the moment fires at today's own goal ([dayGoal], round 6 C-146). */
        const val GOAL = 10_000
    }

    private var shift = ZoneShift(holdS)
    private var peak = 0
    private var lastFresh = 0L
    private var lastZoneMoment = -gapMs
    private var n = 0
    private var goalDone: LocalDate? = null
    private var goalUnder: LocalDate? = null
    private val base = HashMap<String, Double>()
    private val firedOn = HashMap<String, LocalDate>()

    fun second(nowMs: Long, s: UiState): Moment? = zoneMoment(nowMs, s) ?: goalMoment(nowMs, s) ?: recordMoment(nowMs, s)

    private fun day(ms: Long): LocalDate = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()

    private fun zoneMoment(nowMs: Long, s: UiState): Moment? {
        val bpm = s.bpm
        val z = s.zones
        if (!s.connected || bpm == null || s.hrStaleS >= 3 || z == null) {
            if (nowMs - lastFresh > 60_000) { shift = ZoneShift(holdS); peak = 0 }
            shift.feed(nowMs / 1000, null)
            return null
        }
        lastFresh = nowMs
        val zn = z.zoneOf(bpm)
        val old = shift.zone
        val new = shift.feed(nowMs / 1000, zn)
        if (old == null) { peak = max(peak, shift.zone ?: zn); return null }
        if (new == null) return null
        val wasPeak = peak
        peak = if (new == 0) 0 else max(peak, new)
        if (nowMs - lastZoneMoment < gapMs) return null
        val kind = when {
            new == 5 && old < 5 -> MomentKind.TOP_ZONE
            new == 0 && wasPeak >= 2 -> MomentKind.REST
            new > old -> MomentKind.ZONE_UP
            else -> MomentKind.ZONE_DOWN
        }
        lastZoneMoment = nowMs
        val words = when {
            kind == MomentKind.REST -> "Back to rest · ${Fmt.bpm(bpm)}"
            new == 0 -> "${ZONE_WORDS[0]} · ${Fmt.bpm(bpm)}"
            else -> "Zone $new · ${ZONE_WORDS[new]} · ${Fmt.bpm(bpm)}"
        }
        return Moment(kind, new, nowMs, words, ++n)
    }

    private fun goalMoment(nowMs: Long, s: UiState): Moment? {
        if (s.past) return null
        val today = day(nowMs)
        // round 6 C-146: today's own goal and the one steps number MOVE shows (band + phone), not 10,000 and the band's alone
        val steps = StepsNow.steps(s, today, zone) ?: s.history?.steps ?: return null
        val goal = dayGoal(s, today).steps
        if (goalDone == today) return null
        if (steps < goal) { goalUnder = today; return null }
        if (goalUnder != today) return null
        goalDone = today
        return Moment(MomentKind.GOAL, 0, nowMs, "Steps goal · ${Fmt.count(goal)}", ++n)
    }

    private class Rec(val key: String, val v: Double, val up: Boolean, val date: LocalDate, val words: String)

    private fun recordMoment(nowMs: Long, s: UiState): Moment? {
        if (s.past) return null
        val r = s.ins?.records ?: return null
        val today = day(nowMs)
        val cands = ArrayList<Rec>(5)
        // steps: the best earlier full day, or today's steps once they pass it
        val todaySteps = s.history?.steps?.toDouble()
        val steps = listOfNotNull(r.steps?.let { it.second.toDouble() to it.first }, todaySteps?.let { it to today }).maxByOrNull { it.first }
        steps?.let { cands += Rec("steps", it.first, true, it.second, "Personal best · ${Fmt.count(it.first)} steps") }
        r.sleep?.let { cands += Rec("sleep", it.second.toDouble(), true, it.first, "Personal best · ${Fmt.dur(it.second)} asleep") }
        r.rest?.let { cands += Rec("rest", it.second, false, it.first, "Lowest resting heart rate · ${Fmt.bpm(it.second)}") }
        r.hrv?.let { cands += Rec("hrv", it.second, true, it.first, "Highest HRV · ${Fmt.num(it.second)} ms") }
        r.streak?.let { cands += Rec("streak", it.third.toDouble(), true, it.second, "Longest streak · ${it.third} days at your goal") }
        var out: Moment? = null
        for (c in cands) {
            val b = base[c.key]
            if (b == null) { base[c.key] = c.v; continue }
            val better = if (c.up) c.v > b else c.v < b
            if (!better || out != null) continue
            base[c.key] = c.v
            if (firedOn[c.key] == today || c.date.isBefore(today.minusDays(1))) continue
            firedOn[c.key] = today
            out = Moment(MomentKind.RECORD, 0, nowMs, c.words, ++n)
        }
        return out
    }
}

/** G12 / G13: each moment's own sound, made in code (16-bit mono PCM at Sonic.RATE, peak under 0.8 of full scale). */
object MomentSound {
    private const val R = Sonic.RATE

    fun pcm(kind: MomentKind): ShortArray = when (kind) {
        MomentKind.ZONE_UP -> notes(doubleArrayOf(523.25, 659.25, 783.99), 0.09, 0.55)
        MomentKind.ZONE_DOWN -> notes(doubleArrayOf(783.99, 659.25, 523.25), 0.09, 0.55)
        MomentKind.TOP_ZONE -> riser(0.85)
        MomentKind.REST -> swell(1.1)
        MomentKind.GOAL -> bells(doubleArrayOf(1046.5, 1318.51, 1567.98, 2093.0), 0.07, 0.9)
        MomentKind.RECORD -> bells(doubleArrayOf(1046.5, 1318.51, 1567.98, 2093.0, 2637.02), 0.065, 1.0)
    }

    /** Short marimba-like notes [step] seconds apart. */
    private fun notes(f: DoubleArray, step: Double, len: Double): ShortArray = render(len) { t ->
        var v = 0.0
        for (k in f.indices) {
            val u = t - k * step
            if (u >= 0) v += (1 - exp(-u * 400)) * exp(-u * 11) * (sin(2 * PI * f[k] * u) + 0.25 * sin(2 * PI * f[k] * 3 * u) * exp(-u * 25))
        }
        v
    }

    /** A rising whoosh: a sine sweep with a soft noise wash, louder towards the end, cut with a short fade. */
    private fun riser(len: Double): ShortArray {
        var phase = 0.0
        var seed = 0x5DEECE66DL
        var lp = 0.0
        return render(len) { t ->
            val p = t / len
            val f = 180 + 1500 * p * p
            phase += 2 * PI * f / R
            seed = seed * 6364136223846793005L + 1442695040888963407L
            val noise = ((seed ushr 33) % 2001 - 1000) / 1000.0
            lp += (noise - lp) * (0.05 + 0.4 * p) // brighter noise as it rises
            val env = p * p * (1 - exp(-(len - t) * 40))
            env * (0.6 * sin(phase) + 0.5 * lp)
        }
    }

    /** A soft swell: a low open fifth with a slow rise and a long fall. */
    private fun swell(len: Double): ShortArray = render(len) { t ->
        val env = (1 - exp(-t * 5)) * exp(-t * 2.2)
        env * (sin(2 * PI * 220.0 * t) + 0.7 * sin(2 * PI * 329.63 * t) + 0.25 * sin(2 * PI * 440.0 * t))
    }

    /** A bright run of bells. */
    private fun bells(f: DoubleArray, step: Double, len: Double): ShortArray = render(len) { t ->
        var v = 0.0
        for (k in f.indices) {
            val u = t - k * step
            if (u >= 0) v += (1 - exp(-u * 300)) * exp(-u * 6) * (sin(2 * PI * f[k] * u) + 0.3 * sin(2 * PI * f[k] * 2.76 * u) * exp(-u * 10))
        }
        v
    }

    /** Samples [fn] over [len] seconds, normalised to a peak of 0.75 with 20 ms fades at both ends. */
    private fun render(len: Double, fn: (Double) -> Double): ShortArray {
        val n = (R * len).toInt()
        val raw = DoubleArray(n) { fn(it / R.toDouble()) }
        val peak = raw.maxOf { abs(it) }.coerceAtLeast(1e-9)
        val k = 0.75 / peak
        val fade = R * 0.02
        return ShortArray(n) { i ->
            val f = min(1.0, min(i, n - 1 - i) / fade)
            (raw[i] * k * f).coerceIn(-1.0, 1.0).let { (it * Short.MAX_VALUE).toInt().toShort() }
        }
    }
}

// ---------------------------------------------------------------- G12 warp tunnel and calm sea, G13 burst (5.2 G-a)

/** One straight stroke of a moment's drawing in px, with its alpha (0..1) and its width in dp. */
data class FxLine(val x0: Float, val y0: Float, val x1: Float, val y1: Float, val alpha: Float, val widthDp: Float)

/** A fixed pseudo-random share (0..1) for item [i], channel [k]: the same picture every run, no Random. */
internal fun fxHash(i: Int, k: Int): Float {
    val v = sin(i * 12.9898 + k * 78.233) * 43758.5453
    return (v - kotlin.math.floor(v)).toFloat()
}

/** 0 below [a], 1 above [b], a smooth step between. */
internal fun fxStep(a: Float, b: Float, x: Float): Float { val u = ((x - a) / (b - a)).coerceIn(0f, 1f); return u * u * (3 - 2 * u) }

/** The decelerate curve of the CLEAR motion tokens (no overshoot): 1 - (1 - u)^3. */
internal fun fxOut(u: Float): Float { val v = 1f - u.coerceIn(0f, 1f); return 1f - v * v * v }

/**
 * G12 top zone: a warp tunnel. [N] thin speed lines stream out of a vanishing point a little above the middle and rush to
 * the screen's edges, slowly at first and then faster (the jump into the top zone), each longer as the speed builds;
 * screen-shaped frames rush past like the tunnel's walls. The middle stays clear (nothing inside [CLEAR_R] of the
 * reach), and after [RUN] ms the lines are gone and only the thin frame on the screen's edge is left.
 * Depth model: a line at depth z sits at radius reach x Z_NEAR / z; travel moves every line nearer.
 */
object WarpTunnel {
    const val RUN = 1_500f
    const val N = 96
    const val VX = 0.5f
    const val VY = 0.42f
    /** Nothing is drawn inside this share of the reach (the middle of the screen stays clear). */
    const val CLEAR_R = 0.16f
    /** The edge frame draws in over these ms (out from the middle of each side). */
    const val LAND_FROM = 1_000f
    const val LAND_TO = 1_350f
    private const val Z_NEAR = 0.12f
    private const val SPAN = 1f - Z_NEAR

    /** Depth travelled by [ms]: ease-in (slow, then fast), monotonic, 2.2 depth units over the run. */
    fun travel(ms: Float): Float { val p = (ms / RUN).coerceIn(0f, 1f); return 2.2f * (0.35f * p + 0.65f * p * p) }

    /** Speed as a share of the top speed (0.21 at the start, 1 at the end). */
    fun speed(ms: Float): Float { val p = (ms / RUN).coerceIn(0f, 1f); return (0.35f + 1.3f * p) / 1.65f }

    /** In over 200 ms, out over the last 300 ms of the run, nothing after it. */
    fun envelope(ms: Float): Float = if (ms <= 0f || ms >= RUN) 0f else min(ms / 200f, (RUN - ms) / 300f).coerceIn(0f, 1f)

    /**
     * The tunnel-vision veil at [ms]: alpha of the screen's ground laid over the edges (none inside [CLEAR_R] x 1.5 of
     * the reach, [VEIL] at the corners), so the lines read over a busy screen.
     */
    fun veil(ms: Float): Float = VEIL * envelope(ms)
    const val VEIL = 0.55f

    /** How far the edge frame has drawn in (0..1, decelerate). */
    fun landing(ms: Float): Float = fxOut((ms - LAND_FROM) / (LAND_TO - LAND_FROM))

    /** From the vanishing point to the farthest screen corner (px). */
    fun reach(w: Float, h: Float): Float { val dx = max(VX, 1 - VX) * w; val dy = max(VY, 1 - VY) * h; return sqrt(dx * dx + dy * dy) }

    /** Line [i]'s depth at [ms] (Z_NEAR at the edge, 1 at the far end). */
    private fun depth(i: Int, ms: Float): Float {
        val u = ((fxHash(i, 2) * SPAN - travel(ms)) % SPAN + SPAN) % SPAN
        return Z_NEAR + u
    }

    /** Line [i]'s outer end as a share of the reach at [ms]. */
    fun radius(i: Int, ms: Float): Float = Z_NEAR / depth(i, ms)

    fun angle(i: Int): Float = (2 * PI * (i + 0.8 * (fxHash(i, 1) - 0.5)) / N).toFloat()

    /** The speed lines at [ms] on a [w] x [h] screen (the ones that show). */
    fun lines(ms: Float, w: Float, h: Float): List<FxLine> {
        val env = envelope(ms)
        if (env <= 0f) return emptyList()
        val d = reach(w, h)
        val vx = VX * w; val vy = VY * h
        val len = (0.04f + 0.22f * speed(ms))
        val out = ArrayList<FxLine>(N)
        for (i in 0 until N) {
            val z = depth(i, ms)
            val rOut = Z_NEAR / z
            val rIn = max(CLEAR_R, Z_NEAR / (z + len * (0.6f + 0.8f * fxHash(i, 3))))
            if (rOut <= CLEAR_R) continue
            val a = env * 0.9f * fxStep(CLEAR_R, 0.42f, rOut)
            if (a < 0.01f) continue
            val th = angle(i)
            val cx = kotlin.math.cos(th); val sy = sin(th)
            out += FxLine(vx + cx * rIn * d, vy + sy * rIn * d, vx + cx * rOut * d, vy + sy * rOut * d, a, 0.8f + 1.7f * min(1f, rOut))
        }
        return out
    }

    /**
     * The tunnel's walls at [ms]: 5 screen-shaped frames as (scale, alpha), scale = the share of the screen round the
     * vanishing point (1 = the screen's edge).
     */
    fun frames(ms: Float): List<Pair<Float, Float>> {
        val env = envelope(ms)
        if (env <= 0f) return emptyList()
        return (0 until 5).mapNotNull { k ->
            val u = ((k / 5f * SPAN - travel(ms) * 0.9f) % SPAN + SPAN) % SPAN
            val s = Z_NEAR / (Z_NEAR + u)
            val a = env * 0.45f * fxStep(0.2f, 0.5f, s) * (1f - fxStep(0.85f, 1f, s))
            if (a < 0.01f) null else s to a
        }
    }
}

/**
 * G12 back to rest: a calm sea along the foot of the screen. [ROWS] swells from a horizon at [HORIZON] of the height
 * down to the bottom edge, smaller and closer together towards the horizon, drifting one wavelength every [PERIOD_S]
 * seconds with a slow breath in their height. It rises in over [RISE] ms and stays for the whole moment ([TOTAL]).
 */
object CalmSea {
    const val ROWS = 6
    const val HORIZON = 0.70f
    const val PERIOD_S = 9f
    const val RISE = 700f
    const val TOTAL = 3_200f
    const val FADE = 500f

    private fun near(row: Int): Float = row / (ROWS - 1f)

    /** Row [row]'s resting line (px; row 0 at the horizon, the last near the bottom edge). */
    fun base(row: Int, h: Float): Float = h * (HORIZON + (0.97f - HORIZON) * near(row).let { it * (0.35f + 0.65f * it) })

    /** Row [row]'s swell height in dp (2 at the horizon, 11 nearest). */
    fun amp(row: Int): Float = 2f + 9f * near(row).let { it * sqrt(it) }

    /** Row [row]'s wavelength in px. */
    fun wavelength(row: Int, w: Float): Float = w * (0.18f + 0.55f * near(row).let { it * it })

    /** The water line of row [row] at x [x] px and [ms] (px; dp = px per dp). The sea comes up from below as it rises. */
    fun y(row: Int, x: Float, ms: Float, w: Float, h: Float, dp: Float): Float {
        val lam = wavelength(row, w)
        val th = 2f * PI.toFloat() * (x / lam - ms / 1000f / PERIOD_S) + row * 1.7f
        val breath = 0.85f + 0.15f * sin(2f * PI.toFloat() * ms / 4_000f + row)
        val wave = amp(row) * dp * breath * (sin(th) + 0.18f * sin(2f * th + 0.6f)) / 1.18f
        val sink = (1f - fxOut(ms / RISE)) * (h - base(row, h) + amp(row) * dp + 2f * dp)
        return base(row, h) - wave + sink
    }

    /** The calm water under the swells: alpha of the screen's ground from the horizon down (in as it rises, out at the end). */
    fun veil(ms: Float): Float = if (ms <= 0f) 0f else 0.72f * fxOut(ms / RISE) * (1f - ((ms - (TOTAL - FADE)) / FADE).coerceIn(0f, 1f))

    /** Row [row]'s alpha at [ms]: the far rows fainter, out over the last [FADE] ms. */
    fun alpha(row: Int, ms: Float): Float {
        val out = 1f - ((ms - (TOTAL - FADE)) / FADE).coerceIn(0f, 1f)
        return if (ms <= 0f) 0f else (0.25f + 0.6f * near(row)) * out
    }
}

/**
 * G13: a goal reached or a record broken. When the tag's ring has drawn closed ([START] ms) a burst of thin rays leaves
 * it: each ray flies out and shortens to nothing over [LEN] ms on a decelerate curve (no bounce, one colour, no
 * confetti), with one thin ring spreading behind them. A record has more rays than a goal, long and short in turn.
 */
object WinBurst {
    const val START = 300f
    const val LEN = 520f

    fun rays(record: Boolean): Int = if (record) 16 else 12

    /** How far the burst has run at [ms] (0..1), null before the ring closes or after it is over. */
    fun progress(ms: Float): Float? { val u = (ms - START) / LEN; return if (u < 0f || u >= 1f) null else u }

    /** The rays round a ring of radius [r] px centred at ([cx], [cy]); [dp] = px per dp. */
    fun lines(ms: Float, cx: Float, cy: Float, r: Float, dp: Float, record: Boolean): List<FxLine> {
        val u = progress(ms) ?: return emptyList()
        val q = fxOut(u)
        val n = rays(record)
        val r0 = r + 3f * dp + q * 26f * dp
        val a = (1f - u) * (1f - u)
        return (0 until n).map { i ->
            val th = (2 * PI * i / n - PI / 2).toFloat()
            val c = kotlin.math.cos(th); val s = sin(th)
            val r1 = r0 + (2f + 18f * (1f - q)) * dp * (if (record && i % 2 == 1) 0.6f else 1f)
            FxLine(cx + c * r0, cy + s * r0, cx + c * r1, cy + s * r1, a, 2.5f)
        }
    }

    /** The spreading ring as (radius px, alpha), null outside the burst. */
    fun ring(ms: Float, r: Float, dp: Float): Pair<Float, Float>? {
        val u = progress(ms) ?: return null
        return (r + fxOut(u) * 34f * dp) to 0.5f * (1f - u) * (1f - u)
    }
}

// ---------------------------------------------------------------- G6 monitor mode

/**
 * G6: the monitor trace. Each beat the band reported becomes one drawn blip (a smooth P-QRS-T outline, the same for every
 * beat: a picture, not the heart's electrical signal) at its own time; the trace sweeps [SPAN] seconds across the screen
 * and writes over the old trace behind a small gap.
 */
object MonitorWave {
    const val SPAN = 4f
    /** The gap ahead of the write head, as a share of the width. */
    const val ERASE = 0.035f

    private fun g(dt: Float, c: Float, w: Float, a: Float): Float { val x = (dt - c) / w; return a * exp(-x * x) }

    /** The outline's height [dt] seconds from a beat (1 at the peak); the T wave comes sooner at a fast heart rate. */
    fun blip(dt: Float, rr: Float): Float {
        if (dt < -0.35f || dt > 0.75f) return 0f
        val k = sqrt(rr.coerceIn(0.3f, 2f))
        return g(dt, -0.17f * k, 0.03f, 0.12f) + g(dt, -0.028f, 0.011f, -0.12f) + g(dt, 0f, 0.011f, 1f) +
            g(dt, 0.032f, 0.013f, -0.24f) + g(dt, 0.25f * k, 0.05f, 0.28f)
    }

    /** The trace at time [t] (seconds on the beat clock) from the beats at [beats] (first [n] used). */
    fun value(t: Float, beats: FloatArray, n: Int, rr: Float): Float {
        var v = 0f
        for (i in 0 until n) v += blip(t - beats[i], rr)
        return v
    }

    /** Where the write head is (0..1 across the screen) at beat-clock time [t]. */
    fun head(t: Float): Float = ((t / SPAN) % 1f + 1f) % 1f

    /** How many seconds ago the trace at screen share [f] was written, with the head at [head]. */
    fun ageAt(f: Float, head: Float): Float = (if (f <= head) head - f else head - f + 1f) * SPAN

    /** True inside the gap just ahead of the head (nothing drawn there). */
    fun erased(f: Float, head: Float): Boolean { val d = ((f - head) % 1f + 1f) % 1f; return d > 0f && d < ERASE }

    /** The monitor's beep: a short 1 kHz tone with soft edges. */
    fun beep(): ShortArray {
        val n = (Sonic.RATE * 0.09).toInt()
        return ShortArray(n) { i ->
            val t = i / Sonic.RATE.toDouble()
            val env = min(1.0, min(i, n - 1 - i) / (Sonic.RATE * 0.008))
            (0.45 * env * (sin(2 * PI * 1000 * t) + 0.15 * sin(2 * PI * 3000 * t))).let { (it * Short.MAX_VALUE).toInt().toShort() }
        }
    }
}

// ---------------------------------------------------------------- G7 day clock, G8 day replay: today in one model

/** A part of last night on the clock face: minutes from today's midnight (negative = before it), length, stage 0-3 (awake, REM, light, deep) or 4 = asleep without stages. */
data class SleepArc(val from: Int, val len: Int, val stage: Int)

/**
 * Today from midnight to now: the heart rate a minute (0 = none; the merged band and live minutes), steps a minute (the
 * band's minutes, else its 10-minute blocks spread evenly), last night's sleep, the time now.
 */
class DayModel(
    val date: LocalDate,
    val nowMin: Int,
    val bpm: IntArray,
    val steps: IntArray,
    val sleep: List<SleepArc>,
    /** The band's total for today (the step minutes may lag behind it). */
    val stepsTotal: Long?,
) {
    /** Running steps through minute [m]. */
    val cum: IntArray = IntArray(steps.size).also { var a = 0; for (i in steps.indices) { a += steps[i]; it[i] = a } }

    val hasHeart: Boolean get() = bpm.any { it > 0 }
    val hasSteps: Boolean get() = steps.any { it > 0 }
    val empty: Boolean get() = !hasHeart && !hasSteps && sleep.isEmpty()
    val heartMinutes: Int get() = bpm.count { it > 0 }

    /** The reading at minute [m], or the nearest within 5 minutes; null = none. */
    fun bpmAt(m: Int): Int? {
        if (bpm.isEmpty()) return null
        val c = m.coerceIn(0, bpm.size - 1)
        for (d in 0..5) {
            bpm.getOrNull(c - d)?.takeIf { it > 0 }?.let { return it }
            bpm.getOrNull(c + d)?.takeIf { it > 0 && c + d <= nowMin }?.let { return it }
        }
        return null
    }

    fun stepsAt(m: Int): Int = if (cum.isEmpty() || m < 0) 0 else cum[m.coerceAtMost(cum.size - 1)]

    /** Steps in each hour (24). */
    fun hours(): IntArray = IntArray(24) { h -> (h * 60 until min(steps.size, h * 60 + 60)).sumOf { steps[it] } }

    /** The mean heart rate in each 5-minute block (288; 0 = none). */
    fun fives(): IntArray = IntArray(288) { b ->
        var s = 0; var c = 0
        for (m in b * 5 until min(bpm.size, b * 5 + 5)) if (bpm[m] > 0) { s += bpm[m]; c++ }
        if (c == 0) 0 else (s.toDouble() / c).roundToInt()
    }

    /** The lowest and highest minute reading (null when none). */
    fun range(): Pair<Int, Int>? {
        var lo = Int.MAX_VALUE; var hi = 0
        for (v in bpm) if (v > 0) { if (v < lo) lo = v; if (v > hi) hi = v }
        return if (hi == 0) null else lo to hi
    }

    /** The minute shown at share [f] of the replay (00:00 to now). */
    fun minuteAt(f: Float): Int = (f.coerceIn(0f, 1f) * nowMin).roundToInt()
}

object DayModels {
    /** Today's model from the state (the band's synced day, the merged heart minutes) at [nowMs]. */
    fun of(s: UiState, nowMs: Long, zone: ZoneId): DayModel {
        val now = Instant.ofEpochMilli(nowMs).atZone(zone)
        val date = now.toLocalDate()
        val dayStart = date.atStartOfDay(zone).toInstant()
        val nowMin = Duration.between(dayStart, now.toInstant()).toMinutes().toInt().coerceIn(0, 1440)
        val h = s.history
        // 5.2 V10 (B11): the merged heart day runs from the day's end; each clock minute of today reads its own minute of it
        // (with midnight set it is today's day itself; 00:00 to 04:00 with 04:00 set are the evening before's last hours)
        val heart = s.heartToday
        val shift = heart?.let { ((dayStart.toEpochMilli() - it.startMs) / 60_000L).toInt() } ?: 0
        val bpm = IntArray(1440).also { a ->
            heart?.let { d -> val n = min(d.bpm.size, d.upTo.coerceAtLeast(0)); for (m in 0 until 1440) { val i = m + shift; if (i in 0 until n) a[m] = d.bpm[i] } }
        }
        // 5.2 V10 (B12): the band's blocks count from the midnight of the day you lived (the date before, until the day's end)
        val lived = DayClock.dayOf(now.toInstant(), zone)
        val bOff = if (lived == date) 0 else (Duration.between(lived.atStartOfDay(zone).toInstant(), dayStart).toMinutes() / BandHistory.BIN_MIN).toInt()
        val steps = steps(h?.todayMin?.takeIf { it.date == date }?.steps, h?.stepBins.orEmpty().drop(bOff), BandHistory.BIN_MIN, nowMin)
        // round 6 C-146: the day's total is the one steps number (band + phone after its sync), as MOVE's
        return DayModel(date, nowMin, bpm, steps, sleepArcs(h?.stages.orEmpty(), h?.sleeps.orEmpty(), dayStart, now.toInstant()), StepsNow.steps(s, lived, zone) ?: h?.steps)
    }

    /** Steps a minute: the band's minutes when it has them, else its [binMin]-minute blocks spread evenly (none after now). */
    fun steps(minutes: IntArray?, bins: List<Int>, binMin: Int, nowMin: Int): IntArray {
        val out = IntArray(1440)
        if (minutes != null && minutes.any { it > 0 }) {
            for (m in 0 until min(1440, minutes.size)) out[m] = max(0, minutes[m])
            return out
        }
        bins.forEachIndexed { b, v ->
            if (v <= 0) return@forEachIndexed
            val a = b * binMin
            if (a >= 1440 || a > nowMin) return@forEachIndexed
            val e = min(min(1440, a + binMin), nowMin + 1)
            val k = e - a
            for (m in a until e) out[m] = v / k + (if (m - a < v % k) 1 else 0)
        }
        return out
    }

    /**
     * Last night: the band's stages of its newest night when that night ended today (after [dayStart] - 2 h), else the
     * main sleep that ended today as one "asleep" arc. Minutes from midnight (negative before it).
     */
    fun sleepArcs(stages: List<HcRow>, sleeps: List<Sleep>, dayStart: Instant, now: Instant): List<SleepArc> {
        fun mins(t: Instant) = Duration.between(dayStart, t).toMinutes().toInt()
        val cut = dayStart.minus(Duration.ofHours(2))
        val rows = stages.filter { it.end.isAfter(cut) && !it.start.isAfter(now) }
        if (rows.isNotEmpty() && rows.maxOf { it.end }.isAfter(dayStart.minus(Duration.ofHours(1)))) {
            return rows.sortedBy { it.start }.mapNotNull { r ->
                val st = when (r.kind) { Kind.AWAKE -> 0; Kind.REM -> 1; Kind.LIGHT -> 2; Kind.DEEP -> 3; else -> return@mapNotNull null }
                val a = mins(r.start)
                SleepArc(a, (mins(r.end) - a).coerceAtLeast(1), st)
            }.filter { it.from > -12 * 60 }
        }
        val main = sleeps.filter { it.end.isAfter(dayStart) && !it.end.isAfter(now) && Duration.between(dayStart, it.end).toHours() < 16 }.maxByOrNull { it.asleep }
            ?: return emptyList()
        val a = mins(main.start).coerceAtLeast(-12 * 60)
        return listOf(SleepArc(a, (mins(main.end) - a).coerceAtLeast(1), 4))
    }
}
