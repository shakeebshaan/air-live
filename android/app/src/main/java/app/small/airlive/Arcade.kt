package app.small.airlive

import android.hardware.Sensor
import android.hardware.SensorManager
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.14b fork A: the session games, heart tests run through [Lab] ("test:<id>") and listed in Heart tests > Games
 * after K6: X3 heart ladder ([LadderTest]), X4 beat tap ([BeatTapTest]), X5 shadow-boxing rounds ([BoxTest]), X6 plank and
 * wall-sit holds ([HoldTest]), X7 skipping counter ([SkipTest]). This file is the pure part: every rule and number here is
 * tested off the phone (ArcadeTest).
 *
 * Heart values are the band's live readings; a paired 4.11 strap's beat gaps are used only by beat tap, labelled Strap live
 * and never mixed with the band's. Motion is "counted by the phone" and nothing more is claimed. Fixed, written-out
 * arithmetic only: counts, medians, means, a least-squares slope and thresholds with a refractory gap. The PRO LOOK words:
 * rungs, reps, rounds, hold time, personal best.
 */

// ---------------------------------------------------------------- shared

object ArcadeKeys {
    const val LADDER = "lab.ladderRungs"
    const val LADDER_TIME = "lab.ladderTime"
    const val BEAT_GAP = "lab.beatTapGap"
    const val BEAT_SHARE = "lab.beatTapShare"
    const val PUNCHES = "lab.boxPunches"
    const val BOX_DROP = "lab.boxDrop"
    const val PLANK = "lab.plankHold"
    const val WALL_SIT = "lab.wallSitHold"
    const val PLANK_RISE = "lab.plankRise"
    const val WALL_SIT_RISE = "lab.wallSitRise"
    const val SKIP_RATE = "lab.skipRate"
    const val SKIP_BEATS = "lab.skipBeats"

    /** Kept numbers where lower is better (their personal best is the lowest). */
    val LOWER_BETTER: Set<String> = setOf(LADDER_TIME, BEAT_GAP, SKIP_BEATS)
    /** Kept numbers with no better or worse (no personal best: how far the heart rose in a hold). */
    val NEITHER: Set<String> = setOf(PLANK_RISE, WALL_SIT_RISE)

    /** The personal best of [key] among [results] (the highest, or the lowest where lower is better; null for [NEITHER]). */
    fun best(key: String, results: List<LabResult>): LabResult? {
        if (key in NEITHER) return null
        val rs = results.filter { it.key == key }
        return if (key in LOWER_BETTER) rs.minByOrNull { it.value } else rs.maxByOrNull { it.value }
    }

    /** True when [r] beats every earlier result of its key (and there was one to beat). */
    fun isNewBest(r: LabResult, results: List<LabResult>): Boolean {
        if (r.key in NEITHER) return false
        val older = results.filter { it.key == r.key && it.t < r.t }
        if (older.isEmpty()) return false
        val b = best(r.key, older) ?: return false
        return if (r.key in LOWER_BETTER) r.value < b.value else r.value > b.value
    }

    /**
     * X3's personal best: the run with the most rungs, and among those the shortest time (each run keeps its rungs and its
     * time at the same moment). Null = no run kept.
     */
    fun bestLadder(results: List<LabResult>): Pair<LabResult, LabResult?>? {
        val rungs = results.filter { it.key == LADDER }
        val top = rungs.maxOfOrNull { it.value } ?: return null
        val times = results.filter { it.key == LADDER_TIME }.associateBy { it.t }
        val at = rungs.filter { it.value == top }
        val pick = at.minByOrNull { times[it.t]?.value ?: Double.MAX_VALUE } ?: return null
        return pick to times[pick.t]
    }
}

/** L2: the band buzzes beside the phone's vibration, set by the game screens while they show (it buzzes only with the band
 *  buzz switched on, under its own rules: one try at a time, never a burst). Tests call it; nothing by default. */
object ArcadeBuzz {
    @Volatile var band: () -> Unit = {}
}

/** A game's state on screen; [paused] = its clock waits (Resume or Quit). */
interface ArcadeRun : LabRun {
    val paused: Boolean
}

/** A run's own clock: active time from the start with the pauses left out. */
class PauseClock {
    var t0 = 0L
        private set
    private var pausedAt: Long? = null
    private var pausedMs = 0L
    val paused: Boolean get() = pausedAt != null

    fun start(t: Long) { t0 = t; pausedAt = null; pausedMs = 0L }
    fun pause(t: Long) { if (pausedAt == null) pausedAt = max(t, t0) }
    fun resume(t: Long) { pausedAt?.let { pausedMs += max(0L, t - it) }; pausedAt = null }

    /** Active ms from the start to [t] (pauses left out; while paused it stays where the pause began). */
    fun active(t: Long): Long = max(0L, (pausedAt ?: t) - t0 - pausedMs)
}

private fun clockWords(s: Int): String = TrackMath.clock(s.toLong())

/** Keep the newest [n] entries of a growing list. */
private fun <T> ArrayList<T>.keepLast(n: Int) { if (size > n) subList(0, size - n).clear() }

// ---------------------------------------------------------------- X3 heart ladder

enum class LadderMove(val id: String, val word: String, val unit: String, val how: String) {
    SQUATS("squats", "Squats", "squats", "phone in a trouser pocket: a rep for each squat"),
    JACKS("jacks", "Jumping jacks", "jumping jacks", "phone in a pocket: a rep for each landing"),
    STAIRS("stairs", "Stairs", "steps", "phone in a pocket: each step from the phone's step counter");

    companion object {
        fun of(id: String?): LadderMove = entries.firstOrNull { it.id == id } ?: SQUATS
    }
}

enum class RungKind { CLIMB, DOWN }

/** A step of the ladder: climb into heart zone [zone], or breathe down into it (0 = under zone 1). */
data class LadderRung(val kind: RungKind, val zone: Int)

/** A step held at active second [atS] of the run, with the [reps] counted while it ran (climbs only). */
data class RungDone(val rung: LadderRung, val atS: Int, val reps: Int)

/** How long each rung is held, the steps over the base it grew by, and the words that say what set it. */
data class LadderHold(val secs: Int, val steps: Int, val words: String) {
    val need: Int get() = LadderMath.need(secs)
}

/** X3's start: the move, the hold, the top zone and the zones' lower bounds (zones 1 to 5) when it started. */
data class LadderArg(val move: LadderMove, val hold: Int, val top: Int, val bounds: List<Int>) {
    fun arg() = "${move.id};$hold;$top;${bounds.joinToString(",")}"

    companion object {
        fun parse(s: String): LadderArg? {
            val p = s.split(';')
            if (p.size < 4) return null
            val hold = p[1].toIntOrNull()?.takeIf { it in 10..60 } ?: return null
            val top = p[2].toIntOrNull()?.takeIf { it in 1..5 } ?: return null
            val b = p[3].split(',').mapNotNull { it.trim().toIntOrNull() }
            if (b.size != 5 || b.zipWithNext().any { (x, y) -> y <= x } || b[0] < 40 || b[4] > 230) return null
            return LadderArg(LadderMove.of(p[0]), hold, top, b)
        }
    }
}

object LadderMath {
    const val BASE_S = 20
    const val STEP_S = 5
    /** A rung is held when this share of its hold seconds were inside the zone (15 of 20: a short slip does not reset it). */
    const val SHARE_IN = 0.75
    const val TOP = 4
    /** A band reading older than this is no reading. */
    const val FRESH_MS = 5_000L
    /** VO2 max rise a month for each step of the hold. */
    const val VO2_STEP = 0.5
    /** Resting heart rate fall a month (bpm) for each step. */
    const val REST_STEP = 1.0
    const val REST_DAYS = 56L
    const val REST_NEED = 21
    const val MAX_STEPS = 2

    fun need(hold: Int): Int = ceil(hold * SHARE_IN - 1e-9).toInt()

    /** The ladder to [top]: climb to zone 1, breathe down under it, climb to zone 2, breathe down to zone 1, ... */
    fun plan(top: Int): List<LadderRung> =
        (1..top.coerceIn(1, 5)).flatMap { listOf(LadderRung(RungKind.CLIMB, it), LadderRung(RungKind.DOWN, it - 1)) }

    /** The zone of [bpm] by the zones' lower bounds: 0 = under zone 1, 5 = zone 5. */
    fun zoneOf(bpm: Int, bounds: List<Int>): Int = bounds.count { bpm >= it }

    /** True when the step has run [hold] seconds and at least [need] of its last [hold] seconds were inside. */
    fun held(inside: List<Boolean>, hold: Int, need: Int): Boolean =
        inside.size >= hold && inside.subList(inside.size - hold, inside.size).count { it } >= need

    /** "zone 3", "under zone 1". */
    fun zoneWords(z: Int): String = if (z <= 0) "under zone 1" else "zone $z"

    /** The band's resting heart rate over the 8 weeks to [today]: the least-squares slope in bpm a month (28 days) and the days behind it. */
    fun restTrend(year: List<DayRec>, today: LocalDate): Pair<Double, Int>? {
        val from = today.minusDays(REST_DAYS - 1)
        val pts = year.filter { it.rest != null && !it.date.isBefore(from) && !it.date.isAfter(today) }
        if (pts.size < REST_NEED) return null
        val s = Stats.slope(pts.map { ChronoUnit.DAYS.between(today, it.date).toDouble() }, pts.map { it.rest!! }) ?: return null
        return s * 28 to pts.size
    }

    /**
     * "Harder as your fitness trend rises": the base hold of 20 s grows 5 s a step, at most 2 steps. It reads the band's
     * VO2 max trend (F13: the least-squares direction over 30 days, from 7 readings): a step for each 0.5 ml/kg/min a month of
     * rise. Without one, the band's resting heart rate over 8 weeks (21 days needed): a step for each 1 bpm a month of fall.
     * Without either, the base hold.
     */
    fun hold(fit: Fitness?, year: List<DayRec>, today: LocalDate): LadderHold {
        val v = fit?.vo2Per30
        if (v != null) {
            val steps = if (v <= 0) 0 else minOf(MAX_STEPS, (v / VO2_STEP + 1e-9).toInt())
            val secs = BASE_S + STEP_S * steps
            val dir = if (v >= 0) "rose ${Fmt.num(v, 1)}" else "fell ${Fmt.num(-v, 1)}"
            return LadderHold(secs, steps,
                "Each rung holds $secs s: your band's VO2 max $dir ml/kg/min a month over the last 30 days " +
                    if (steps > 0) "(5 s more for each 0.5 of rise)." else "(the hold grows 5 s from a rise of 0.5 a month).")
        }
        val r = restTrend(year, today)
        if (r != null) {
            val fall = -r.first
            val steps = if (fall <= 0) 0 else minOf(MAX_STEPS, (fall / REST_STEP + 1e-9).toInt())
            val secs = BASE_S + STEP_S * steps
            val dir = if (fall >= 0) "fell ${Fmt.num(fall, 1)}" else "rose ${Fmt.num(-fall, 1)}"
            return LadderHold(secs, steps,
                "Each rung holds $secs s: your resting heart rate $dir bpm a month over the last 8 weeks (${r.second} days) " +
                    if (steps > 0) "(5 s more for each 1 bpm of fall)." else "(the hold grows 5 s from a fall of 1 bpm a month).")
        }
        return LadderHold(BASE_S, 0,
            "Each rung holds 20 s, the base: no fitness trend yet (it needs 7 VO2 max readings from your band in 30 days, or 21 resting heart rates in 8 weeks).")
    }
}

/** X3's state on screen. [rung] = the step now (null = every step held); [inNow] = seconds inside in its window. */
data class LadderRun(
    override val kind: String = ArcadeTests.LADDER,
    val move: LadderMove = LadderMove.SQUATS,
    val hold: Int = LadderMath.BASE_S,
    val top: Int = LadderMath.TOP,
    val bounds: List<Int> = emptyList(),
    val rung: LadderRung? = LadderRung(RungKind.CLIMB, 1),
    val inNow: Int = 0,
    val stepSecs: Int = 0,
    val secs: Int = 0,
    val bpm: Int? = null,
    val reps: Int = 0,
    val repsAll: Int = 0,
    /** False = stairs on a phone with no step counter (nothing counted, said). */
    val counting: Boolean = true,
    val steps: List<RungDone> = emptyList(),
    /** The heart rate each active second (null = no reading). */
    val trace: List<Int?> = emptyList(),
    /** The breathing coach's pace (breaths a minute) for the breathe-downs. */
    val pace: Double = BreathTest.PACE,
    override val paused: Boolean = false,
    val done: Boolean = false,
) : ArcadeRun {
    val need: Int get() = LadderMath.need(hold)
    val rungs: Int get() = steps.count { it.rung.kind == RungKind.CLIMB }
    /** Active seconds from Start until the last rung was held (null = none held). */
    val timeS: Int? get() = steps.lastOrNull { it.rung.kind == RungKind.CLIMB }?.atS
    val zone: Int? get() = bpm?.takeIf { bounds.size == 5 }?.let { LadderMath.zoneOf(it, bounds) }
    /** The climb number now (1-based) or, in a breathe-down, the rung just held. */
    val rungNo: Int get() = rungs + if (rung?.kind == RungKind.CLIMB) 1 else 0
}

/**
 * X3: climb one heart zone per rung, then breathe down one; [a] = the move, hold, top and zones. A rung (or a breathe-down)
 * is held when [LadderMath.need] of its last [LadderArg.hold] seconds had the band's heart rate inside its zone. Reps are
 * counted beside by C7's counters (or the step counter for stairs) and never decide a rung. One Pause button; Quit keeps
 * the rungs held so far.
 */
class LadderTest(private val env: LabEnv, val a: LadderArg, stepSensor: Boolean = true) : LabTest {
    override val kind = ArcadeTests.LADDER
    private val counts: Boolean = a.move != LadderMove.STAIRS || stepSensor
    override val sensors: IntArray = when {
        a.move != LadderMove.STAIRS -> intArrayOf(Sensor.TYPE_ACCELEROMETER)
        stepSensor -> intArrayOf(Sensor.TYPE_STEP_DETECTOR)
        else -> IntArray(0)
    }
    /** Jumps need about 50 readings a second to see the free fall; squats 25; steps arrive as events. */
    override val rateUs: Int = when (a.move) {
        LadderMove.JACKS -> 20_000
        LadderMove.SQUATS -> 40_000
        LadderMove.STAIRS -> SensorManager.SENSOR_DELAY_NORMAL
    }
    /** The phone sits in a pocket: the band link and the sensor stay up behind the notification. */
    override val keepAlive = true
    private val plan = LadderMath.plan(a.top)
    private val clock = PauseClock()
    private var started = false
    private var stopped = false
    private var now = 0L
    private var idx = 0
    private var processed = 0
    private var stepFrom = 0
    private val inside = ArrayList<Boolean>()
    private val reads = ArrayList<Pair<Long, Int>>()
    private val trace = ArrayList<Int?>()
    private val held = ArrayList<RungDone>()
    private var reps = 0
    private var repsAll = 0
    private val motion = MotionReps()
    private val jumps = JumpReps()
    private var pace = BreathTest.PACE
    private var lastBreath = -1

    override val done: Boolean get() = started && (stopped || idx >= plan.size)

    override fun start(t: Long) {
        started = true; now = t; clock.start(t)
        pace = BreathTest.paceOf(env.pref(BreathTest.PACE_PREF))
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        if (bpm in 30..240) { reads += t to bpm; reads.keepLast(20) }
        advance(t)
    }

    override fun onTick(t: Long) { if (!done) advance(t) }

    private fun fresh(t: Long): Int? = reads.lastOrNull()?.takeIf { t - it.first in -1_000L..LadderMath.FRESH_MS }?.second

    /** Each whole active second since the last: its reading, inside or not, and the step held when the window is. */
    private fun advance(t: Long) {
        now = max(now, t)
        val s = (clock.active(now) / 1000).toInt()
        val need = LadderMath.need(a.hold)
        while (processed < s && idx < plan.size) {
            processed++
            val bpm = fresh(now)
            trace += bpm
            val r = plan[idx]
            inside += bpm != null && LadderMath.zoneOf(bpm, a.bounds) == r.zone
            if (r.kind == RungKind.DOWN) breathCue(processed - stepFrom)
            if (LadderMath.held(inside, a.hold, need)) {
                held += RungDone(r, processed, if (r.kind == RungKind.CLIMB) reps else 0)
                idx++; inside.clear(); reps = 0; stepFrom = processed; lastBreath = -1
                if (r.kind == RungKind.CLIMB) {
                    env.buzz(longArrayOf(0, 120, 80, 120)); env.sound(UiSound.CHIME); ArcadeBuzz.band()
                } else env.buzz(longArrayOf(0, 120))
            }
        }
    }

    /** A soft tick as each breath in starts (with Sounds on). */
    private fun breathCue(secsInStep: Int) {
        val k = (secsInStep / BreathTest.cycleOf(pace)).toInt()
        if (k != lastBreath) { lastBreath = k; env.sound(UiSound.TICK) }
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (done || clock.paused || v.isEmpty()) return
        val climbing = plan.getOrNull(idx)?.kind == RungKind.CLIMB
        when (type) {
            Sensor.TYPE_ACCELEROMETER -> if (v.size >= 3) {
                val g = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) / 9.80665f
                val ms = tNs / 1_000_000L
                val rep = if (a.move == LadderMove.JACKS) jumps.feed(ms, g) else motion.feed(ms, g)
                if (rep && climbing) rep()
            }
            Sensor.TYPE_STEP_DETECTOR -> if (climbing) rep()
        }
    }

    private fun rep() { reps++; repsAll++ }

    override fun act(what: String) {
        val t = env.now()
        when (what) {
            "pause" -> { advance(t); clock.pause(t) }
            "resume" -> { clock.resume(t); now = max(now, t) }
        }
    }

    override fun stop(t: Long) { advance(t); stopped = true }

    override fun view(): LadderRun = LadderRun(
        move = a.move, hold = a.hold, top = a.top, bounds = a.bounds, rung = plan.getOrNull(idx),
        inNow = inside.takeLast(a.hold).count { it }, stepSecs = processed - stepFrom, secs = processed,
        bpm = if (done) null else fresh(now), reps = reps, repsAll = repsAll, counting = counts, steps = held.toList(),
        trace = trace.toList(), pace = pace, paused = clock.paused && !done, done = done,
    )

    override fun results(): List<LabResult> {
        val v = view()
        val time = v.timeS ?: return emptyList()
        val t = env.now()
        val extra = "${a.move.word.lowercase()}; holds of ${a.hold} s; top zone ${a.top}; ${v.rungs} of ${a.top} rungs" +
            if (counts) "; $repsAll ${a.move.unit} counted by the phone" else ""
        return listOf(LabResult(t, ArcadeKeys.LADDER, v.rungs.toDouble(), extra), LabResult(t, ArcadeKeys.LADDER_TIME, time.toDouble(), extra))
    }
}

// ---------------------------------------------------------------- X4 beat tap

/** What a round's taps are scored against (fixed at its first scored tap gap, never mixed). */
enum class BeatSrc(val words: String, val short: String) {
    BAND_BPM("your band's heart rate, not single beats (the band sends no beat timing)", "the band's heart rate"),
    BAND_RR("the beat gaps your band sent", "the band's beat gaps"),
    STRAP_RR("your strap's beat gaps (Strap live)", "the strap's beat gaps"),
}

/** One scored tap gap: at active second [atS], your gap between two taps and your heart's interval then (ms). */
data class TapScore(val atS: Int, val tapMs: Int, val heartMs: Int) {
    val gapMs: Int get() = abs(tapMs - heartMs)
    val within: Boolean get() = gapMs * 10 <= heartMs
}

object BeatMath {
    const val SECS = 60
    /** Tap gaps outside 0.3-2 s (200 to 30 a minute) are a double tap or a lost beat: left out. */
    const val MIN_TAP_MS = 300
    const val MAX_TAP_MS = 2_000
    /** Scored gaps a round needs before it is kept. */
    const val NEED = 10
    const val BPM_FRESH_MS = 5_000L
    const val RR_FRESH_MS = 3_000L
    /** A20's kept result and the share of repeats from which it calls the band smoothed. */
    const val SMOOTH_KEY = "lab.repeat"
    const val SMOOTH_PCT = 50.0

    fun heartMs(bpm: Int): Int = (60_000.0 / bpm).roundToInt()
    fun medianGap(s: List<TapScore>): Int? = HeartMath.median(s.map { it.gapMs.toDouble() })?.roundToInt()
    fun share(s: List<TapScore>): Int? = if (s.isEmpty()) null else (s.count { it.within } * 100.0 / s.size).roundToInt()
    /** The newest A20 smoothing test when it found the band smoothing (50 % repeats or more); null = none or not smoothed. */
    fun smoothed(results: List<LabResult>): LabResult? = results.lastOrNull { it.key == SMOOTH_KEY }?.takeIf { it.value >= SMOOTH_PCT }
}

data class BeatTapRun(
    override val kind: String = ArcadeTests.BEAT,
    val secs: Int = 0,
    val total: Int = BeatMath.SECS,
    val taps: Int = 0,
    val scores: List<TapScore> = emptyList(),
    /** Tap gaps outside 0.3-2 s, or with no heart interval from the round's source then. */
    val unscored: Int = 0,
    val src: BeatSrc? = null,
    /** When the A20 test that found the band smoothing ran (null = not smoothed, or never tested). */
    val smoothAt: Long? = null,
    override val paused: Boolean = false,
    val done: Boolean = false,
    val stoppedEarly: Boolean = false,
) : ArcadeRun {
    val medianGap: Int? get() = BeatMath.medianGap(scores)
    val share: Int? get() = BeatMath.share(scores)
    val enough: Boolean get() = scores.size >= BeatMath.NEED
}

/**
 * X4: a 60-second round of taps ("tap:<epoch ms>" from the pad). Each gap between two taps is scored against the heart's
 * interval at that moment: a strap's beat gap (Strap live) when one is linked, else a beat gap in the band's packet, else
 * 60000 ÷ the band's live bpm. The source is fixed at the round's first scored gap. Kept: the median gap (ms, lower is
 * closer) and the share within 10 %. A round stopped early is not kept.
 */
class BeatTapTest(private val env: LabEnv) : LabTest {
    override val kind = ArcadeTests.BEAT
    private val clock = PauseClock()
    private var started = false
    private var stopped = false
    private var now = 0L
    private var lastTap: Long? = null
    private var taps = 0
    private val scores = ArrayList<TapScore>()
    private var unscored = 0
    private var src: BeatSrc? = null
    private var smoothAt: Long? = null
    private val bpms = ArrayList<Pair<Long, Int>>()
    private val bandRr = ArrayList<Pair<Long, Int>>()
    private val strapRr = ArrayList<Pair<Long, Int>>()

    override val done: Boolean get() = started && (stopped || clock.active(now) >= BeatMath.SECS * 1000L)

    override fun start(t: Long) {
        started = true; now = t; clock.start(t)
        smoothAt = BeatMath.smoothed(env.results())?.t
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        now = max(now, t)
        if (bpm in 30..240) { bpms += t to bpm; bpms.keepLast(30) }
        for (g in rr) if (g in 250..2_500) bandRr += t to g
        bandRr.keepLast(30)
    }

    override fun onStrap(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        now = max(now, t)
        for (g in rr) if (g in 250..2_500) strapRr += t to g
        strapRr.keepLast(30)
    }

    override fun onTick(t: Long) { now = max(now, t) }

    private fun heart(s: BeatSrc, t: Long): Int? = when (s) {
        BeatSrc.STRAP_RR -> strapRr.lastOrNull { t - it.first in -500L..BeatMath.RR_FRESH_MS }?.second
        BeatSrc.BAND_RR -> bandRr.lastOrNull { t - it.first in -500L..BeatMath.RR_FRESH_MS }?.second
        BeatSrc.BAND_BPM -> bpms.lastOrNull { t - it.first in -500L..BeatMath.BPM_FRESH_MS }?.second?.let { BeatMath.heartMs(it) }
    }

    private fun tap(t: Long) {
        if (!started || clock.paused) return
        now = max(now, t)
        if (done) return
        taps++
        val prev = lastTap
        lastTap = t
        if (prev == null) return
        val iv = (t - prev).toInt()
        if (iv !in BeatMath.MIN_TAP_MS..BeatMath.MAX_TAP_MS) { unscored++; return }
        val s = src ?: listOf(BeatSrc.STRAP_RR, BeatSrc.BAND_RR, BeatSrc.BAND_BPM).firstOrNull { heart(it, t) != null }
        val h = s?.let { heart(it, t) }
        if (s == null || h == null) { unscored++; return }
        src = s
        scores += TapScore((clock.active(t) / 1000).toInt(), iv, h)
    }

    override fun act(what: String) {
        when {
            what == "pause" -> { val t = env.now(); now = max(now, t); clock.pause(t); lastTap = null }
            what == "resume" -> { val t = env.now(); clock.resume(t); now = max(now, t) }
            what.startsWith("tap:") -> tap(what.removePrefix("tap:").toLongOrNull() ?: env.now())
        }
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): BeatTapRun {
        val secs = (clock.active(now) / 1000).toInt().coerceIn(0, BeatMath.SECS)
        return BeatTapRun(
            secs = secs, taps = taps, scores = scores.toList(), unscored = unscored, src = src, smoothAt = smoothAt,
            paused = clock.paused && !done, done = done, stoppedEarly = done && secs < BeatMath.SECS,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        if (v.stoppedEarly || !v.enough) return emptyList()
        val gap = v.medianGap ?: return emptyList()
        val share = v.share ?: return emptyList()
        val t = env.now()
        val extra = "compared with ${v.src?.short ?: "the band's heart rate"}; ${v.scores.size} tap gaps measured; ${v.unscored} left out" +
            if (smoothAt != null && v.src != BeatSrc.STRAP_RR) "; the band smooths its number (smoothing test)" else ""
        return listOf(LabResult(t, ArcadeKeys.BEAT_GAP, gap.toDouble(), extra), LabResult(t, ArcadeKeys.BEAT_SHARE, share.toDouble(), extra))
    }
}

// ---------------------------------------------------------------- X5 shadow-boxing rounds

/**
 * X5: punches from the phone's motion in the hand. The size of the acceleration with gravity taken out (the linear
 * acceleration sensor, or else the accelerometer minus its own 0.5 Hz low-pass), in g. A punch = a rise over [hiG] after
 * a fall under [loG], at least [gapMs] after the last one (the stop at full reach and the pull back fall inside the gap).
 * Any direction counts: the grip decides which way the phone faces, so no axis is assumed.
 */
class PunchCounter(
    private val linear: Boolean = true,
    private val hiG: Float = 1.5f,
    private val loG: Float = 0.5f,
    private val gapMs: Long = 300,
    private val fc: Float = 0.5f,
) {
    private var gx = 0f
    private var gy = 0f
    private var gz = 0f
    private var lastT = -1L
    private var armed = true
    private var lastHit = Long.MIN_VALUE / 2
    var punches = 0
        private set
    /** The newest size of the acceleration (g), for the screen. */
    var level = 0f
        private set

    /** One reading: time (ms) and the three axes (m/s²). True when it counted a punch. */
    fun feed(tMs: Long, x: Float, y: Float, z: Float): Boolean {
        var ax = x
        var ay = y
        var az = z
        if (!linear) {
            if (lastT < 0) { gx = x; gy = y; gz = z }
            else {
                val dt = ((tMs - lastT) / 1000f).coerceIn(0.001f, 0.2f)
                val rc = 1f / (2f * PI.toFloat() * fc)
                val k = dt / (rc + dt)
                gx += (x - gx) * k; gy += (y - gy) * k; gz += (z - gz) * k
            }
            ax = x - gx; ay = y - gy; az = z - gz
        }
        lastT = tMs
        val g = sqrt(ax * ax + ay * ay + az * az) / 9.80665f
        level = g
        if (g < loG) armed = true
        if (armed && g > hiG && tMs - lastHit >= gapMs) {
            punches++
            lastHit = tMs
            armed = false
            return true
        }
        return false
    }
}

enum class BoxPhase { READY, WORK, REST, DONE }

/** One round: its [punches], the band's [peak] from its start to 15 s after its end, the [drop] from that peak to 60 s
 *  after the end (null = no band reading then); [full] = it ran its whole 60 seconds. */
data class BoxRound(val n: Int, val punches: Int, val peak: Int?, val drop: Int?, val full: Boolean)

object BoxMath {
    const val READY_S = 5
    const val WORK_S = 60
    const val REST_S = 60
    const val PEAK_AFTER_MS = 15_000L
    const val DROP_AT_MS = 60_000L
    /** The reading for "60 s after" comes from the 5 s up to it (never from the next round). */
    const val DROP_BEFORE_MS = 5_000L
    val ROUNDS = listOf(3, 5, 8)
    const val DEFAULT_ROUNDS = 3

    fun total(rounds: Int): Int = READY_S + rounds * (WORK_S + REST_S)

    /** The phase at active second [s]: (phase, round index from 0, seconds left in the phase). */
    fun at(s: Int, rounds: Int): Triple<BoxPhase, Int, Int> {
        if (s < READY_S) return Triple(BoxPhase.READY, -1, READY_S - s)
        val x = s - READY_S
        val k = x / (WORK_S + REST_S)
        if (k >= rounds) return Triple(BoxPhase.DONE, rounds - 1, 0)
        val inRound = x % (WORK_S + REST_S)
        return if (inRound < WORK_S) Triple(BoxPhase.WORK, k, WORK_S - inRound) else Triple(BoxPhase.REST, k, WORK_S + REST_S - inRound)
    }

    /** Active second at which round [k]'s work starts and ends. */
    fun workFrom(k: Int): Int = READY_S + k * (WORK_S + REST_S)
    fun workTo(k: Int): Int = workFrom(k) + WORK_S

    fun peak(reads: List<Pair<Long, Int>>, from: Long, to: Long): Int? = reads.filter { it.first in from..to }.maxOfOrNull { it.second }

    /** The reading closest to [at] from the 5 s up to it (and 1 s after). */
    fun near(reads: List<Pair<Long, Int>>, at: Long): Int? =
        reads.filter { it.first in (at - DROP_BEFORE_MS)..(at + 1_000) }.minByOrNull { abs(it.first - at) }?.second

    fun drop(peak: Int?, after: Int?): Int? = if (peak != null && after != null) peak - after else null
}

data class BoxRun(
    override val kind: String = ArcadeTests.BOX,
    val rounds: Int = BoxMath.DEFAULT_ROUNDS,
    val phase: BoxPhase = BoxPhase.READY,
    /** The round now, from 1 (0 = the count before round 1). */
    val round: Int = 0,
    val left: Int = BoxMath.READY_S,
    val secs: Int = 0,
    val punchesNow: Int = 0,
    val past: List<BoxRound> = emptyList(),
    val bpm: Int? = null,
    /** A band reading came during the run (false = punches only, said). */
    val band: Boolean = false,
    val linear: Boolean = true,
    override val paused: Boolean = false,
    val done: Boolean = false,
) : ArcadeRun {
    val full: List<BoxRound> get() = past.filter { it.full }
    val avgPunches: Double? get() = full.takeIf { it.isNotEmpty() }?.map { it.punches }?.average()
    val avgDrop: Double? get() = full.mapNotNull { it.drop }.takeIf { it.isNotEmpty() }?.average()
}

/**
 * X5: [rounds] rounds of 60 s with 60 s of rest after each (the rest is the recovery minute), after a 5-second count. Punches
 * count only in the work. One Pause button; Quit keeps the full rounds done. Band optional: without it, punches only.
 */
class BoxTest(private val env: LabEnv, arg: String, val linear: Boolean = true) : LabTest {
    val rounds: Int = arg.toIntOrNull()?.takeIf { it in BoxMath.ROUNDS } ?: BoxMath.DEFAULT_ROUNDS
    override val kind = ArcadeTests.BOX
    override val sensors: IntArray = intArrayOf(if (linear) Sensor.TYPE_LINEAR_ACCELERATION else Sensor.TYPE_ACCELEROMETER)
    /** Punches last a tenth of a second: about 50 readings a second. */
    override val rateUs = 20_000
    override val keepAlive = true
    private val counter = PunchCounter(linear)
    private val clock = PauseClock()
    private val punches = IntArray(rounds)
    private val startT = LongArray(rounds)
    private val endT = LongArray(rounds)
    private val reads = ArrayList<Pair<Long, Int>>()
    private var started = false
    private var stopped = false
    private var now = 0L
    private var lastPhase = BoxPhase.READY
    private var lastRound = -1

    override val done: Boolean get() = started && (stopped || clock.active(now) >= BoxMath.total(rounds) * 1000L)

    override fun start(t: Long) { started = true; now = t; clock.start(t) }

    /** The clock moves on: a round's start and end are stamped (in wall time, for the heart) as they pass. */
    private fun step(t: Long) {
        now = max(now, t)
        val act = clock.active(now)
        val (ph, k, _) = BoxMath.at((act / 1000).toInt(), rounds)
        if (ph == lastPhase && k == lastRound) return
        // every boundary crossed since the last call, in order (a late tick can cross two)
        for (r in 0 until rounds) {
            val from = BoxMath.workFrom(r) * 1000L
            val to = BoxMath.workTo(r) * 1000L
            if (startT[r] == 0L && act >= from) {
                startT[r] = now - (act - from)
                if (act < to) { env.buzz(longArrayOf(0, 400)); env.sound(UiSound.CHIME); ArcadeBuzz.band() }
            }
            if (endT[r] == 0L && act >= to) {
                endT[r] = now - (act - to)
                env.buzz(longArrayOf(0, 120, 80, 120)); env.sound(UiSound.CHIME)
            }
        }
        lastPhase = ph; lastRound = k
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (done || v.size < 3 || type != sensors[0]) return
        val t = env.now()
        step(t)
        if (clock.paused) return
        val hit = counter.feed(tNs / 1_000_000L, v[0], v[1], v[2])
        if (!hit) return
        val (ph, k, _) = BoxMath.at((clock.active(now) / 1000).toInt(), rounds)
        if (ph == BoxPhase.WORK) punches[k]++
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        if (bpm in 30..240) reads += t to bpm
        step(t)
    }

    override fun onTick(t: Long) { if (!done) step(t) }

    override fun act(what: String) {
        val t = env.now()
        when (what) {
            "pause" -> { step(t); clock.pause(t) }
            "resume" -> { clock.resume(t); step(t) }
        }
    }

    override fun stop(t: Long) { step(t); stopped = true }

    private fun pastRounds(): List<BoxRound> = (0 until rounds).filter { startT[it] != 0L }.map { k ->
        val full = endT[k] != 0L
        val end = if (full) endT[k] else now
        val peak = BoxMath.peak(reads, startT[k], end + BoxMath.PEAK_AFTER_MS)
        val after = if (full && now >= endT[k] + BoxMath.DROP_AT_MS - 1_000) BoxMath.near(reads, endT[k] + BoxMath.DROP_AT_MS) else null
        BoxRound(k + 1, punches[k], peak, BoxMath.drop(peak, after), full)
    }

    override fun view(): BoxRun {
        val s = (clock.active(now) / 1000).toInt()
        val (ph, k, left) = BoxMath.at(s, rounds)
        val phase = if (done) BoxPhase.DONE else ph
        return BoxRun(
            rounds = rounds, phase = phase, round = if (phase == BoxPhase.READY) 0 else k + 1, left = left, secs = s,
            punchesNow = if (k in 0 until rounds) punches[k] else 0, past = pastRounds(),
            bpm = reads.lastOrNull()?.takeIf { now - it.first <= 5_000 }?.second, band = reads.isNotEmpty(), linear = linear,
            paused = clock.paused && !done, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        val full = v.full
        val avg = v.avgPunches ?: return emptyList()
        val t = env.now()
        val extra = "${full.size} rounds of 60 s; punches ${full.joinToString(" / ") { "${it.punches}" }}" +
            (if (full.any { it.peak != null }) "; peaks ${full.joinToString(" / ") { it.peak?.toString() ?: "none" }} bpm" else "; no band: punches only") +
            (if (full.any { it.drop != null }) "; drops ${full.joinToString(" / ") { it.drop?.toString() ?: "none" }} bpm" else "")
        val out = arrayListOf(LabResult(t, ArcadeKeys.PUNCHES, Rom.round1(avg), extra))
        v.avgDrop?.let { out += LabResult(t, ArcadeKeys.BOX_DROP, Rom.round1(it), extra) }
        return out
    }
}

// ---------------------------------------------------------------- X6 plank and wall-sit holds

enum class HoldMove(val id: String, val word: String, val key: String, val riseKey: String, val where: String) {
    PLANK("plank", "Plank", ArcadeKeys.PLANK, ArcadeKeys.PLANK_RISE, "flat on your back between the shoulder blades, its top towards your head"),
    WALL_SIT("wallsit", "Wall sit", ArcadeKeys.WALL_SIT, ArcadeKeys.WALL_SIT_RISE, "flat on one thigh, its top towards your knee");

    companion object {
        fun of(id: String?): HoldMove = entries.firstOrNull { it.id == id } ?: PLANK
    }
}

enum class FormKind(val word: String) { SAG("Sag"), TILT("Tilt") }

/** A form note: [kind] past the limit for 2 s, starting at second [atS] of the hold, [deg] the most it reached by then. */
data class FormNote(val kind: FormKind, val atS: Int, val deg: Int)

enum class HoldPhase { SETTLE, HOLD, DONE }

enum class HoldEnd(val words: String) { TIPPED("the phone tipped past 45 degrees"), STOPPED("you pressed Stop") }

object HoldMath {
    const val LIMIT_DEG = 10.0
    const val NOTE_MS = 2_000L
    const val TIP_DEG = 45.0
    const val TIP_MS = 500L
    /** The start: 1 second with every reading within 2 degrees of their average direction. */
    const val STEADY_S = 1.0
    const val STEADY_DEG = 2.0
    const val SETTLE_CAP_S = 30
    const val MIN_HOLD_S = 10
    const val KEEP_S = 3.0

    fun wrap(d: Double): Double {
        var x = d % 360.0
        if (x > 180) x -= 360
        if (x < -180) x += 360
        return x
    }

    /**
     * Sag: the turn about the phone's side-to-side axis since the start, in degrees (the phone lies along the spine or the
     * thigh, top towards the head or the knee): the change of the gravity direction's angle in the phone's length-and-depth
     * plane. Tilt: the same in the side-and-depth plane (a roll to one side).
     */
    fun sag(ref: DoubleArray, g: DoubleArray): Double = wrap(Math.toDegrees(atan2(g[1], g[2]) - atan2(ref[1], ref[2])))
    fun tilt(ref: DoubleArray, g: DoubleArray): Double = wrap(Math.toDegrees(atan2(g[0], g[2]) - atan2(ref[0], ref[2])))
}

data class HoldRun(
    override val kind: String = ArcadeTests.HOLDS,
    val move: HoldMove = HoldMove.PLANK,
    val phase: HoldPhase = HoldPhase.SETTLE,
    /** Settling: seconds the phone has been steady so far (0 to 1) and seconds spent settling. */
    val steadyS: Double = 0.0,
    val settleS: Int = 0,
    val holdS: Int = 0,
    val sag: Double? = null,
    val tilt: Double? = null,
    val notes: List<FormNote> = emptyList(),
    val bpm: Int? = null,
    val startBpm: Int? = null,
    val peakBpm: Int? = null,
    /** Band readings in the hold. */
    val reads: Int = 0,
    val ended: HoldEnd? = null,
    val gravity: Boolean = true,
    val problem: String? = null,
    override val paused: Boolean = false,
    val done: Boolean = false,
) : ArcadeRun {
    val rise: Int? get() = if (startBpm != null && peakBpm != null && reads >= 3) peakBpm - startBpm else null
    val kept: Boolean get() = done && problem == null && ended != null && holdS >= HoldMath.MIN_HOLD_S
}

/**
 * X6: the phone lies on the back (plank) or a thigh (wall sit). The gravity direction over the first steady second is the
 * start; sag or tilt past 10 degrees for 2 s is a form note (a short buzz and its time); the hold ends when the phone tips
 * past 45 degrees for half a second, or on Stop. A hold cannot pause (it is one unbroken hold): its button is Stop.
 */
class HoldTest(private val env: LabEnv, arg: String, val gravity: Boolean = true) : LabTest {
    val move: HoldMove = HoldMove.of(arg)
    override val kind = ArcadeTests.HOLDS
    override val sensors: IntArray = intArrayOf(if (gravity) Sensor.TYPE_GRAVITY else Sensor.TYPE_ACCELEROMETER)
    override val rateUs: Int = SensorManager.SENSOR_DELAY_UI
    override val keepAlive = true

    private class Exc { var from: Long? = null; var max = 0.0; var noted = false }

    private val buf = ArrayList<RomSample>()
    private val lp = Rom.LowPass()
    private var started = false
    private var t0 = 0L
    private var now = 0L
    private var phase = HoldPhase.SETTLE
    private var ref: DoubleArray? = null
    private var holdFrom = 0L
    private var holdTo = 0L
    private var ended: HoldEnd? = null
    private var problem: String? = null
    private var sag: Double? = null
    private var tilt: Double? = null
    private var tipFrom: Long? = null
    private val exc = mapOf(FormKind.SAG to Exc(), FormKind.TILT to Exc())
    private val notes = ArrayList<FormNote>()
    private val reads = ArrayList<Pair<Long, Int>>()

    override val done: Boolean get() = started && phase == HoldPhase.DONE

    override fun start(t: Long) { started = true; t0 = t; now = t }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (done || v.size < 3 || type != sensors[0]) return
        val t = env.now()
        now = max(now, t)
        val s = (t - t0) / 1000.0
        val raw = doubleArrayOf(v[0].toDouble(), v[1].toDouble(), v[2].toDouble())
        val g = if (gravity) raw else lp.feed(s, raw)
        buf += RomSample(s, g[0], g[1], g[2])
        while (buf.size > 2 && buf.first().s < s - HoldMath.KEEP_S) buf.removeAt(0)
        when (phase) {
            HoldPhase.SETTLE -> Rom.still(buf, HoldMath.STEADY_S, HoldMath.STEADY_DEG)?.let { r ->
                ref = r
                phase = HoldPhase.HOLD
                holdFrom = max(t0, t - (HoldMath.STEADY_S * 1000).toLong())
                env.buzz(longArrayOf(0, 120)); env.sound(UiSound.TICK)
            }
            HoldPhase.HOLD -> form(t, g)
            HoldPhase.DONE -> {}
        }
    }

    private fun form(t: Long, g: DoubleArray) {
        val r = ref ?: return
        val p = HoldMath.sag(r, g)
        val q = HoldMath.tilt(r, g)
        sag = p; tilt = q
        if (Rom.angle(r, g) > HoldMath.TIP_DEG) {
            val f = tipFrom ?: t.also { tipFrom = it }
            if (t - f >= HoldMath.TIP_MS) end(f, HoldEnd.TIPPED)
            return
        }
        tipFrom = null
        excursion(FormKind.SAG, abs(p), t)
        excursion(FormKind.TILT, abs(q), t)
    }

    private fun excursion(k: FormKind, d: Double, t: Long) {
        val e = exc.getValue(k)
        if (d <= HoldMath.LIMIT_DEG) { e.from = null; e.noted = false; e.max = 0.0; return }
        val from = e.from ?: t.also { e.from = it }
        e.max = max(e.max, d)
        if (!e.noted && t - from >= HoldMath.NOTE_MS) {
            e.noted = true
            notes += FormNote(k, ((from - holdFrom) / 1000).toInt().coerceAtLeast(0), e.max.roundToInt())
            env.buzz(longArrayOf(0, 250)); env.sound(UiSound.TICK); ArcadeBuzz.band()
        }
    }

    private fun end(at: Long, why: HoldEnd) {
        holdTo = max(at, holdFrom)
        ended = why
        phase = HoldPhase.DONE
        env.buzz(longArrayOf(0, 120, 80, 120)); env.sound(UiSound.CHIME)
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        now = max(now, t)
        if (bpm in 30..240) { reads += t to bpm; reads.keepLast(1_200) }
    }

    override fun onTick(t: Long) {
        if (done) return
        now = max(now, t)
        if (phase == HoldPhase.SETTLE && now - t0 >= HoldMath.SETTLE_CAP_S * 1000L) {
            problem = "No steady second in 30 seconds: nothing kept. Lay the phone flat and keep still for a moment to start."
            phase = HoldPhase.DONE
        }
    }

    override fun stop(t: Long) {
        now = max(now, t)
        if (phase == HoldPhase.HOLD) end(now, HoldEnd.STOPPED)
        else if (phase == HoldPhase.SETTLE) { problem = "Stopped before the hold started: nothing kept."; phase = HoldPhase.DONE }
    }

    override fun view(): HoldRun {
        val holding = holdFrom > 0L
        val end = if (phase == HoldPhase.DONE && ended != null) holdTo else now
        val inHold = if (holding) reads.filter { it.first in holdFrom..end } else emptyList()
        val first = if (holding) reads.firstOrNull { it.first in (holdFrom - 5_000)..(holdFrom + 10_000) }?.second else null
        return HoldRun(
            move = move, phase = phase,
            steadyS = if (phase == HoldPhase.SETTLE) Rom.stillFor(buf, HoldMath.STEADY_DEG).coerceAtMost(HoldMath.STEADY_S) else 0.0,
            settleS = ((now - t0) / 1000).toInt(), holdS = if (holding) ((end - holdFrom) / 1000).toInt().coerceAtLeast(0) else 0,
            sag = sag, tilt = tilt, notes = notes.toList(),
            bpm = if (done) null else reads.lastOrNull()?.takeIf { now - it.first <= 5_000 }?.second,
            startBpm = first, peakBpm = inHold.maxOfOrNull { it.second }, reads = inHold.size,
            ended = ended, gravity = gravity, problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        if (!v.kept) return emptyList()
        val t = env.now()
        val notesWords = if (v.notes.isEmpty()) "no form notes" else
            "${v.notes.size} form note${if (v.notes.size == 1) "" else "s"} (" + v.notes.joinToString(" / ") { "${it.kind.word.lowercase()} at ${clockWords(it.atS)}" } + ")"
        val extra = "$notesWords; ended when ${v.ended!!.words}" +
            (v.rise?.let { "; heart ${v.startBpm} to ${v.peakBpm} bpm" } ?: "; no band: hold time only") +
            if (gravity) "" else "; motion sensor smoothed at 0.5 Hz"
        val out = arrayListOf(LabResult(t, move.key, v.holdS.toDouble(), extra))
        v.rise?.let { out += LabResult(t, move.riseKey, it.toDouble(), extra) }
        return out
    }
}

// ---------------------------------------------------------------- X7 skipping counter

object SkipMath {
    /** A gap between two jumps over this is a pause: left out of jumps a minute. */
    const val GAP_MAX_MS = 2_000L
    const val NEED_JUMPS = 30
    const val NEED_SKIP_MS = 20_000L
    /** Band readings the heartbeats per 100 jumps need. */
    const val NEED_READS = 10
    const val BLOCK_S = 10

    /** The gaps between jumps of 2 s or less: how many and their total ms (longer gaps are pauses, left out). */
    fun skipping(jumps: List<Long>): Pair<Int, Long> {
        var n = 0
        var ms = 0L
        for (i in 1 until jumps.size) {
            val g = jumps[i] - jumps[i - 1]
            if (g in 1..GAP_MAX_MS) { n++; ms += g }
        }
        return n to ms
    }

    /** Jumps a minute: the gaps of 2 s or less, counted, ÷ their total time × 60 s. */
    fun perMin(jumps: List<Long>): Double? {
        val (n, ms) = skipping(jumps)
        return if (n == 0 || ms <= 0) null else n * 60_000.0 / ms
    }

    /** Heartbeats per 100 jumps: average heart rate (beats a minute) ÷ jumps a minute × 100. */
    fun per100(avgHr: Double, perMin: Double): Double = avgHr / perMin * 100

    /** The band's average from [from] to [to] and the readings behind it. */
    fun avgHr(reads: List<Pair<Long, Int>>, from: Long, to: Long): Pair<Double, Int>? {
        val r = reads.filter { it.first in from..to }
        return if (r.isEmpty()) null else r.map { it.second }.average() to r.size
    }

    /**
     * Critic C-45: the band's average over the skipping only, and the readings behind it: a reading counts when it falls
     * inside a gap of [GAP_MAX_MS] or less between two jumps, so the resting heart of a pause (Pause pressed or simply
     * stopping) never lowers it.
     */
    fun avgHrSkipping(reads: List<Pair<Long, Int>>, jumps: List<Long>): Pair<Double, Int>? {
        if (jumps.size < 2) return null
        var sum = 0.0
        var n = 0
        var j = 1
        for ((t, b) in reads.sortedBy { it.first }) {
            while (j < jumps.size && jumps[j] < t) j++
            if (j >= jumps.size) break
            val a = jumps[j - 1]
            if (t >= a && jumps[j] - a in 1..GAP_MAX_MS) { sum += b; n++ }
        }
        return if (n == 0) null else sum / n to n
    }

    /** Jumps in each 10 s of active time (from [secs] of the jumps). */
    fun blocks(jumpSecs: List<Int>, secs: Int): List<Int> {
        val n = (secs + BLOCK_S - 1) / BLOCK_S
        val out = IntArray(max(n, 0))
        for (s in jumpSecs) { val i = s / BLOCK_S; if (i in out.indices) out[i]++ }
        return out.toList()
    }
}

data class SkipRun(
    override val kind: String = ArcadeTests.SKIP,
    val secs: Int = 0,
    val jumps: Int = 0,
    /** Jumps in the last 10 s × 6 (null in the first 10 s). */
    val rateNow: Int? = null,
    val perMin: Double? = null,
    val skipMs: Long = 0L,
    val avgHr: Double? = null,
    val hrReads: Int = 0,
    val bpm: Int? = null,
    val blocks: List<Int> = emptyList(),
    override val paused: Boolean = false,
    val done: Boolean = false,
) : ArcadeRun {
    val per100: Double? get() = if (avgHr != null && perMin != null && perMin > 0 && hrReads >= SkipMath.NEED_READS) SkipMath.per100(avgHr, perMin) else null
    val enough: Boolean get() = jumps >= SkipMath.NEED_JUMPS && skipMs >= SkipMath.NEED_SKIP_MS
}

/** X7: C7's jump counter on the accelerometer with the phone in a pocket, until Stop (Pause leaves time out). */
class SkipTest(private val env: LabEnv) : LabTest {
    override val kind = ArcadeTests.SKIP
    override val sensors: IntArray = intArrayOf(Sensor.TYPE_ACCELEROMETER)
    /** The free fall lasts a tenth of a second: about 50 readings a second. */
    override val rateUs = 20_000
    override val keepAlive = true
    private val counter = JumpReps()
    private val clock = PauseClock()
    private val jumps = ArrayList<Long>()
    private val jumpSecs = ArrayList<Int>()
    private val reads = ArrayList<Pair<Long, Int>>()
    private var started = false
    private var stopped = false
    private var now = 0L

    override val done: Boolean get() = started && stopped

    override fun start(t: Long) { started = true; now = t; clock.start(t) }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (done || clock.paused || type != Sensor.TYPE_ACCELEROMETER || v.size < 3) return
        val g = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) / 9.80665f
        if (counter.feed(tNs / 1_000_000L, g)) {
            val t = env.now()
            now = max(now, t)
            jumps += t
            jumpSecs += (clock.active(t) / 1000).toInt()
        }
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        now = max(now, t)
        if (bpm in 30..240) reads += t to bpm
    }

    override fun onTick(t: Long) { now = max(now, t) }

    override fun act(what: String) {
        val t = env.now()
        when (what) {
            "pause" -> { now = max(now, t); clock.pause(t) }
            "resume" -> { clock.resume(t); now = max(now, t) }
        }
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): SkipRun {
        val secs = (clock.active(now) / 1000).toInt()
        val (_, ms) = SkipMath.skipping(jumps)
        val hr = SkipMath.avgHrSkipping(reads, jumps) // C-45: never the pauses' readings
        val rate = if (secs >= SkipMath.BLOCK_S && !clock.paused) jumps.count { it in (now - 10_000)..now } * 6 else null
        return SkipRun(
            secs = secs, jumps = jumps.size, rateNow = rate, perMin = SkipMath.perMin(jumps), skipMs = ms,
            avgHr = hr?.first, hrReads = hr?.second ?: 0, bpm = if (done) null else reads.lastOrNull()?.takeIf { now - it.first <= 5_000 }?.second,
            blocks = SkipMath.blocks(jumpSecs, secs), paused = clock.paused && !done, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        if (!v.enough) return emptyList()
        val pm = v.perMin ?: return emptyList()
        val t = env.now()
        val extra = "${v.jumps} jumps; ${clockWords((v.skipMs / 1000).toInt())} of skipping" +
            (v.per100?.let { "; average heart rate ${v.avgHr!!.roundToInt()} bpm from ${v.hrReads} readings" } ?: "; no band: jumps only")
        val out = arrayListOf(LabResult(t, ArcadeKeys.SKIP_RATE, Rom.round1(pm), extra))
        v.per100?.let { out += LabResult(t, ArcadeKeys.SKIP_BEATS, Rom.round1(it), extra) }
        return out
    }
}

// ---------------------------------------------------------------- the registry

/*
 * Air Live 4.14b, fork A: the session games in Heart tests > Games, after K6. Names and signatures as the hub calls them.
 */
object ArcadeTests {
    const val LADDER = "ladder"
    const val BEAT = "beattap"
    const val BOX = "shadowbox"
    const val HOLDS = "holds"
    const val SKIP = "skipping"

    /** The games' entries in Heart tests > Games (after K6), in order. */
    val KINDS: List<LabKind> = listOf(
        LabKind(LADDER, "X3", "Heart ladder", "Climb one heart zone per rung with squats, stairs or jumping jacks, then breathe down one rung. Your rungs and your time are kept; the hold grows as your fitness trend rises",
            "about 5 minutes · band", ArcadeKeys.LADDER),
        LabKind(BEAT, "X4", "Beat tap", "Tap along with your heartbeat without touching your pulse. Your band's heart rate shows how close your taps came",
            "1 minute · band", ArcadeKeys.BEAT_SHARE),
        LabKind(BOX, "X5", "Shadow-boxing rounds", "Box 60-second rounds with the phone in your hand: punches counted by the phone, your peak heart rate and the drop in the minute after each round",
            "3 to 8 rounds · phone, band if linked", ArcadeKeys.PUNCHES),
        LabKind(HOLDS, "X6", "Plank and wall-sit holds", "Lay the phone on your back or thigh: it times the hold, notes sag or tilt and shows how far your heart rises",
            "as long as you hold · phone, band if linked", ArcadeKeys.PLANK),
        LabKind(SKIP, "X7", "Skipping counter", "Skip with the phone in a pocket: jumps a minute and your heartbeats per 100 jumps, so you can see fitness change",
            "as long as you like · phone in a pocket, band if linked", ArcadeKeys.SKIP_RATE),
    )
    /** Every id [ArcadeTestScreen] draws (the KINDS' ids and any sub-route of them). */
    val IDS: Set<String> get() = KINDS.map { it.id }.toSet()
    /** The games that need the band's live heart rate (the Lab asks to connect first). */
    val BAND: Set<String> = setOf(LADDER, BEAT)

    fun create(kind: String, env: LabEnv, arg: String): LabTest? {
        val types = try { env.ui().lab.sensorTypes } catch (_: Exception) { emptySet() }
        fun has(t: Int) = types.isEmpty() || t in types
        return when (kind) {
            LADDER -> LadderArg.parse(arg)?.let { LadderTest(env, it, has(Sensor.TYPE_STEP_DETECTOR)) }
            BEAT -> BeatTapTest(env)
            BOX -> BoxTest(env, arg, has(Sensor.TYPE_LINEAR_ACCELERATION))
            HOLDS -> HoldTest(env, arg, has(Sensor.TYPE_GRAVITY))
            SKIP -> SkipTest(env)
            else -> null
        }
    }
}

/** Kept numbers (each with a history), and the keys whose day value is the day's average / highest / lowest ([LabMetrics.byDay]). */
object ArcadeMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef(ArcadeKeys.LADDER, "Heart ladder rungs", "rungs", Fam.BODY, true, "the heart zones you climbed and held (15 of 20 seconds inside, or 75 % of a longer hold) in a heart ladder run, each followed by a breathe-down into the zone below", lab = true),
        SeriesDef(ArcadeKeys.LADDER_TIME, "Heart ladder time", "s", Fam.BODY, false, "seconds from Start until the last rung was held in a heart ladder run, pauses left out", lab = true),
        SeriesDef(ArcadeKeys.BEAT_GAP, "Beat tap gap", "ms", Fam.BODY, false, "the median gap between your tap intervals and your heart's interval (60000 ÷ the band's bpm, or a strap's beat gaps) over a 1-minute beat tap round", lab = true),
        SeriesDef(ArcadeKeys.BEAT_SHARE, "Beat tap within 10 %", "%", Fam.BODY, true, "the share of your tap intervals within 10 % of your heart's interval in a 1-minute beat tap round", lab = true),
        SeriesDef(ArcadeKeys.PUNCHES, "Average punches a round", "punches", Fam.MOVE, true, "the average punches per 60-second round of shadow boxing, counted by the phone in your hand (a sharp push of the phone over 1.5 g)", 1, lab = true),
        SeriesDef(ArcadeKeys.BOX_DROP, "Average drop after a round", "bpm", Fam.BODY, true, "the average fall of your band's heart rate from each round's peak to 60 seconds after the round ended", 1, lab = true),
        SeriesDef(ArcadeKeys.PLANK, "Plank hold time", "s", Fam.MOVE, true, "seconds from the first steady second of the phone on your back until it tipped past 45 degrees or you pressed Stop", lab = true),
        SeriesDef(ArcadeKeys.WALL_SIT, "Wall-sit hold time", "s", Fam.MOVE, true, "seconds from the first steady second of the phone on your thigh until it tipped past 45 degrees or you pressed Stop", lab = true),
        SeriesDef(ArcadeKeys.PLANK_RISE, "Heart rise in a plank", "bpm", Fam.BODY, null, "the band's highest heart rate in a plank hold minus its first reading at the start of the hold", lab = true),
        SeriesDef(ArcadeKeys.WALL_SIT_RISE, "Heart rise in a wall sit", "bpm", Fam.BODY, null, "the band's highest heart rate in a wall-sit hold minus its first reading at the start of the hold", lab = true),
        SeriesDef(ArcadeKeys.SKIP_RATE, "Skipping jumps a minute", "jumps/min", Fam.MOVE, true, "jumps counted by the phone in your pocket (a free fall, then a landing) per minute of skipping, pauses over 2 seconds left out", lab = true),
        SeriesDef(ArcadeKeys.SKIP_BEATS, "Heartbeats per 100 jumps", "beats", Fam.BODY, false, "the band's average heart rate over a skipping session ÷ your jumps a minute × 100", lab = true),
    )
    val AVG: Set<String> = emptySet()
    val BEST_HIGH: Set<String> = setOf(ArcadeKeys.LADDER, ArcadeKeys.BEAT_SHARE, ArcadeKeys.PUNCHES, ArcadeKeys.BOX_DROP, ArcadeKeys.PLANK, ArcadeKeys.WALL_SIT, ArcadeKeys.SKIP_RATE)
    val BEST_LOW: Set<String> = setOf(ArcadeKeys.BEAT_GAP, ArcadeKeys.SKIP_BEATS)
}

object ArcadeText {
    const val PRIVACY = "Session games (4.14b): the heart ladder, beat tap, shadow-boxing rounds, plank and wall-sit holds and the " +
        "skipping counter keep their results (rungs and time, the tap gap and the share within 10 %, punches a round and the drop " +
        "after a round, hold times and the heart rise, jumps a minute and heartbeats per 100 jumps) with every other test result " +
        "(lab.csv, in the app's private storage, until you delete them). The motion, gravity and step sensors are read only while " +
        "a game runs, and nothing of them is kept but the counts and the times; your taps in beat tap are not kept, only the " +
        "round's numbers. Nothing of it leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Climb one heart zone per rung" to "a game",
        "Tap along with your heartbeat" to "a game",
        "Box 60-second rounds" to "a game",
        "Hold a plank or a wall sit" to "a game",
        "Skip with the phone in a pocket" to "a game",
    )
    val NUMS: List<Num> = listOf(
        Num("arcadeLadder", Src.WORKED, listOf("Heart ladder rungs, ", "Heart ladder time, "),
            "Not a fitness test or a check of your zones: how many zones you climbed and held in one run, and how long it took.",
            "Wrist readings lag a fast climb by a few seconds and a loose band can drop a zone for a moment; the 15-of-20-seconds rule absorbs short slips, not long ones.",
            keys = listOf("Heart ladder rungs", "Heart ladder time")),
        Num("arcadeBeat", Src.WORKED, listOf("Beat tap gap, ", "Beat tap within 10 %, "),
            "Not a measure of heart health: how close your taps came to your heart's pace.",
            "The band sends heart rate, not single beats: each tap is compared with 60000 ÷ the band's bpm, which hides the beat-to-beat changes a strap would show.",
            keys = listOf("Beat tap gap", "Beat tap within 10 %")),
        Num("arcadePunches", Src.PHONE, listOf("Average punches a round, "),
            "Not a measure of punch power or technique: sharp pushes of the phone, counted by the phone.",
            "Any sharp jab of the phone counts and a punch softer than 1.5 g does not; no accuracy is claimed.",
            keys = listOf("Average punches a round")),
        Num("arcadeBoxDrop", Src.WORKED, listOf("Average drop after a round, "),
            "Not a recovery test under set conditions: the fall of your heart rate in the minute after each 60-second round.",
            "Moving in the rest makes the drop smaller, and wrist lag can put the peak a few seconds after the round.",
            keys = listOf("Average drop after a round")),
        Num("arcadeHold", Src.PHONE, listOf("Plank hold time, ", "Wall-sit hold time, "),
            "Not a strength or posture test: the time the phone lay steady on you.",
            "The hold ends when the phone tips past 45 degrees or on Stop; a phone that slides without tipping keeps the clock running.",
            keys = listOf("Plank hold time", "Wall-sit hold time")),
        Num("arcadeHoldRise", Src.WORKED, listOf("Heart rise in a plank, ", "Heart rise in a wall sit, "),
            "Not effort as you feel it: the band's highest reading in the hold minus its first.",
            "Wrist readings lag a few seconds, so a short hold shows less of its rise.",
            keys = listOf("Heart rise in a plank", "Heart rise in a wall sit")),
        Num("arcadeSkipRate", Src.PHONE, listOf("Skipping jumps a minute, "),
            "Not a count anyone checked: jumps counted by the phone in your pocket.",
            "A landing the phone misses or a stumble it counts moves the number; pauses over 2 seconds are left out.",
            keys = listOf("Skipping jumps a minute")),
        Num("arcadeSkipBeats", Src.WORKED, listOf("Heartbeats per 100 jumps, "),
            "Not a fitness test: the band's average heart rate over the session divided by your jumps a minute, times 100.",
            "It moves with heat, coffee, sleep and how long you skipped as well as with fitness; compare sessions of a similar length.",
            keys = listOf("Heartbeats per 100 jumps")),
    )
}
