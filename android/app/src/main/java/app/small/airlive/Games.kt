package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/*
 * Air Live 4.4 games: K1 zone keeper, K2 the pursuer, K4 reaction test and K6 pulse surfer run as heart tests
 * ([LabTest], through [Lab]); K3 weekly challenges and K5 tilt guard are the [Games] part of the outside hub ([Out],
 * GamesAndroid.kt). This file is the pure part: every rule and number here is tested off the phone (GamesTest).
 *
 * Every heart value is the band's own reading; what a game works out (seconds in band, the gap, the median reaction,
 * the smoothness, the goals) is worked out on this phone and says how on its screen. The look and the words follow the
 * PRO LOOK rules: seconds, streaks, gaps and personal bests, never points, levels or lives.
 */

// ---------------------------------------------------------------- shared

object GameKeys {
    const val ZONE = "lab.zoneKeep"
    const val PURSUER = "lab.pursuer"
    const val REACTION = "lab.reaction"
    const val SURFER = "lab.surfer"

    /** Kept numbers where lower is better (the personal best is the lowest). */
    val LOWER_BETTER = setOf(REACTION)

    /** The personal best of [key] among [results] (the highest, or the lowest where lower is better). */
    fun best(key: String, results: List<LabResult>): LabResult? {
        val rs = results.filter { it.key == key }
        return if (key in LOWER_BETTER) rs.minByOrNull { it.value } else rs.maxByOrNull { it.value }
    }

    /** True when [r] is the best of its key among [results] and there were earlier results to beat. */
    fun isNewBest(r: LabResult, results: List<LabResult>): Boolean {
        val older = results.filter { it.key == r.key && it.t < r.t }
        if (older.isEmpty()) return false
        val b = best(r.key, older) ?: return false
        return if (r.key in LOWER_BETTER) r.value < b.value else r.value > b.value
    }
}

/** The games' kept numbers (each with a history). */
object GameMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef(GameKeys.ZONE, "Seconds in band", "s", Fam.BODY, true, "the seconds of a 5-minute zone keeper run in which your band's heart rate stayed inside the band you picked", lab = true),
        SeriesDef(GameKeys.PURSUER, "Time held off", "s", Fam.MOVE, true, "seconds from the start of the pursuer until the marker closed the gap or you stopped, from GPS pace or phone steps against your target", lab = true),
        SeriesDef(GameKeys.REACTION, "Reaction time", "ms", Fam.BODY, false, "the median time from the panel changing to your tap over a 1-minute test on this phone's screen (it includes the screen's own delay)", lab = true),
        SeriesDef(GameKeys.SURFER, "Pulse smoothness", "", Fam.BODY, true, "100 minus the average bend of your band's second-by-second heart rate line over 2 minutes of slow breathing, scaled so a bend of 3 bpm or more is 0", lab = true),
    )
}

/** Which class runs each game id; [BAND] = the games that need the band's live heart rate. */
object GameTests {
    val BAND: Set<String> = setOf("zonekeep", "surfer")

    fun create(kind: String, env: LabEnv, arg: String): LabTest? = when (kind) {
        "zonekeep" -> ZoneKeepTest(env, arg)
        "pursuer" -> PursuerTest(env, arg)
        "reaction" -> ReactionTest(env)
        "surfer" -> SurferTest(env)
        else -> null
    }
}

/** K2's drone: the Android side sets [drone] (GamesAndroid.kt); a closeness from 0 (far) to 1 (caught), null = silent. */
object GameAudio {
    @Volatile var drone: (Float?) -> Unit = {}
}

// ---------------------------------------------------------------- K1 zone keeper

/** The band the zone keeper holds: [lo]..[hi] bpm, [label] its name ("Zone 2", "Zone 2 ±5"). */
data class KeepBand(val lo: Int, val hi: Int, val label: String) {
    fun arg() = "$lo:$hi:$label"
    fun words() = "${Fmt.range(lo, hi)} bpm"

    companion object {
        fun parse(arg: String): KeepBand? {
            val p = arg.split(':', limit = 3)
            val lo = p.getOrNull(0)?.toIntOrNull() ?: return null
            val hi = p.getOrNull(1)?.toIntOrNull() ?: return null
            if (lo < 40 || hi > 220 || hi - lo < 4) return null
            return KeepBand(lo, hi, p.getOrNull(2)?.takeIf { it.isNotBlank() } ?: "Your band")
        }

        /**
         * A band from the zones: [zone] 2 or 3 in full ([width] 0), or [width] bpm either side of the zone's middle
         * (5 or 3: the harder bands).
         */
        fun of(z: Zones, zone: Int, width: Int): KeepBand {
            val r = z.rangeOf(zone.coerceIn(1, 5))
            if (width <= 0) return KeepBand(r.first, r.last, "Zone $zone")
            val mid = (r.first + r.last) / 2
            return KeepBand(mid - width, mid + width, "Zone $zone ±$width")
        }
    }
}

enum class KeepNow { IN, ABOVE, BELOW, NONE }

/** K1's state: [trace] one value a second since the start (null = no reading), [secsIn] seconds in band so far. */
data class ZoneKeepRun(
    override val kind: String = "zonekeep",
    val band: KeepBand = KeepBand(110, 125, "Zone 2"),
    val secs: Int = 0,
    val total: Int = ZoneKeepTest.SECS,
    val bpm: Int? = null,
    val now: KeepNow = KeepNow.NONE,
    val secsIn: Int = 0,
    val streak: Int = 0,
    val longest: Int = 0,
    val withReading: Int = 0,
    val trace: List<Int?> = emptyList(),
    val done: Boolean = false,
    /** The run ended before its 5 minutes (nothing kept). */
    val stoppedEarly: Boolean = false,
) : LabRun {
    /** The last 60 seconds of [trace]. */
    val last60: List<Int?> get() = trace.takeLast(60)
}

class ZoneKeepTest(private val env: LabEnv, arg: String) : LabTest {
    companion object {
        const val SECS = 300
        /** Seconds with a reading a full run needs before its seconds in band are kept. */
        const val MIN_READ = 240
        /** Seconds in band from which the next, narrower band is offered. */
        const val NEXT_AT = 270

        /** Seconds in band, the current streak and the longest streak of a one-value-a-second trace. */
        fun count(v: Array<Double?>, band: KeepBand): Triple<Int, Int, Int> {
            var inn = 0; var cur = 0; var best = 0
            for (x in v) {
                if (x != null && x >= band.lo - 0.5 && x <= band.hi + 0.5) { inn++; cur++; best = max(best, cur) } else cur = 0
            }
            return Triple(inn, cur, best)
        }

        fun where(bpm: Int?, band: KeepBand): KeepNow = when {
            bpm == null -> KeepNow.NONE
            bpm < band.lo -> KeepNow.BELOW
            bpm > band.hi -> KeepNow.ABOVE
            else -> KeepNow.IN
        }

        /** The next band after a strong run: full zone -> ±5 -> ±3; null = already the narrowest. */
        fun nextWidth(width: Int): Int? = when (width) { 0 -> 5; 5 -> 3; else -> null }
    }

    override val kind = "zonekeep"
    val band: KeepBand = KeepBand.parse(arg) ?: KeepBand(110, 125, "Zone 2")
    private var started = false
    private var stopped = false
    private var t0 = 0L
    private var now = 0L
    private var lastBpmT = 0L
    private var lastState = KeepNow.NONE
    private var wasIn = false
    private val reads = ArrayList<Pair<Long, Int>>()
    override val done: Boolean get() = started && (stopped || now - t0 >= SECS * 1000L)

    override fun start(t: Long) { started = true; t0 = t; now = t }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        now = max(now, t)
        if (bpm !in 25..240) return
        reads += t to bpm
        lastBpmT = t
        val w = where(bpm, band)
        // a short buzz on leaving the band, a single one on coming back (only with Settings > Vibrate on)
        if (w != lastState && w != KeepNow.NONE) {
            if (w == KeepNow.IN && wasIn) env.buzz(longArrayOf(0, 60))
            else if (w != KeepNow.IN && lastState == KeepNow.IN) env.buzz(longArrayOf(0, 60, 80, 60))
            if (w == KeepNow.IN) wasIn = true
            lastState = w
        }
    }

    override fun onTick(t: Long) { now = max(now, t) }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    private fun secs() = ((now - t0) / 1000).toInt().coerceIn(0, SECS)
    private fun trace(s: Int) = HeartMath.fillShort(HeartMath.perSecond(reads, t0, s))
    private fun fresh(): Int? = reads.lastOrNull()?.takeIf { now - it.first <= 10_000 }?.second

    override fun view(): ZoneKeepRun {
        val s = secs()
        val v = trace(s)
        val (inn, cur, best) = count(v, band)
        val raw = HeartMath.perSecond(reads, t0, s)
        val bpm = fresh()
        return ZoneKeepRun(
            band = band, secs = s, bpm = bpm, now = where(bpm, band), secsIn = inn, streak = cur, longest = best,
            withReading = v.count { it != null }, trace = raw.toList(), done = done,
            stoppedEarly = done && s < SECS,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        if (r.stoppedEarly || r.withReading < MIN_READ) return emptyList()
        return listOf(LabResult(env.now(), GameKeys.ZONE, r.secsIn.toDouble(),
            "${band.label}: ${band.words()}; longest streak ${TrackMath.clock(r.longest.toLong())}; ${r.withReading} s with a reading"))
    }
}

// ---------------------------------------------------------------- K2 the pursuer

enum class ChaseMode { PACE, CADENCE }

/** K2's target: a pace (seconds per km, GPS) or a cadence (steps a minute, the phone's step sensor). */
data class ChaseTarget(val mode: ChaseMode, val value: Int) {
    fun arg() = "${if (mode == ChaseMode.PACE) "pace" else "cadence"}:$value"
    fun words() = if (mode == ChaseMode.PACE) Fmt.pace(value.toDouble()) else "$value steps a minute"
    /** The pursuer's speed in m/s (cadence: steps a minute × [PursuerTest.STRIDE_M]). */
    fun speed(): Double = if (mode == ChaseMode.PACE) 1000.0 / value else value * PursuerTest.STRIDE_M / 60.0

    companion object {
        fun parse(arg: String): ChaseTarget? {
            val p = arg.split(':')
            val v = p.getOrNull(1)?.toIntOrNull() ?: return null
            return when (p[0]) {
                "pace" -> if (v in 150..1200) ChaseTarget(ChaseMode.PACE, v) else null
                "cadence" -> if (v in 60..220) ChaseTarget(ChaseMode.CADENCE, v) else null
                else -> null
            }
        }
    }
}

/** K2's state: [gapM] metres between you and the marker (0 = caught). */
data class PursuerRun(
    override val kind: String = "pursuer",
    val target: ChaseTarget = ChaseTarget(ChaseMode.PACE, 360),
    val secs: Int = 0,
    val gapM: Double = PursuerTest.START_GAP,
    val speed: Double? = null,
    val spm: Int? = null,
    val waitingGps: Boolean = false,
    val accM: Float? = null,
    val grace: Int = 0,
    /** The gap once a second, the last 5 minutes at most; its first point is at second [gapFrom] of the run. */
    val gapTrace: List<Double> = emptyList(),
    val gapFrom: Int = 0,
    val caughtAt: Int? = null,
    val done: Boolean = false,
    val sound: Boolean = true,
) : LabRun {
    val closeness: Float get() = (1 - gapM / PursuerTest.MAX_GAP).toFloat().coerceIn(0f, 1f)
    val held: Int get() = caughtAt ?: secs
}

class PursuerTest(private val env: LabEnv, arg: String) : LabTest {
    companion object {
        const val START_GAP = 50.0
        /** The marker never falls further back than this, so it can always come back. */
        const val MAX_GAP = 100.0
        /** Seconds at the start before the marker moves. */
        const val GRACE_S = 10
        /** Cadence mode: metres a step (said on the screen). */
        const val STRIDE_M = 0.75
        const val ACC_M = 25f
        /** C-28: a fix faster than this (m/s, a sprint) from the last counted one is a GPS glitch and is not counted. */
        const val MAX_MPS = 7.0
        /** At least this long before a run is kept. */
        const val MIN_S = 60
        const val PREF_SOUND = "pursuer.sound"
        /** android.hardware.Sensor.TYPE_STEP_DETECTOR. */
        const val STEP_SENSOR = 18

        /** Steps a minute from step times (ms) in the 10 s up to [now]; 0 when the last step is over 3 s old. */
        fun cadence(steps: List<Long>, now: Long): Int {
            val w = steps.filter { it in (now - 10_000)..now }
            if (w.isEmpty() || now - w.last() > 3_000) return 0
            if (w.size < 3) return 0
            return ((w.size - 1) * 60_000.0 / (w.last() - w.first()).coerceAtLeast(1)).roundToInt()
        }

        /** The new gap after [dt] seconds at [speed] against the pursuer's [target] speed, held to 0..[MAX_GAP]. */
        fun step(gap: Double, speed: Double, target: Double, dt: Double): Double = (gap + (speed - target) * dt).coerceIn(0.0, MAX_GAP)
    }

    override val kind = "pursuer"
    val target: ChaseTarget = ChaseTarget.parse(arg) ?: ChaseTarget(ChaseMode.PACE, 360)
    override val sensors: IntArray = if (target.mode == ChaseMode.CADENCE) intArrayOf(STEP_SENSOR) else IntArray(0)
    override val rateUs: Int = 0
    override val needsFix: Boolean = target.mode == ChaseMode.PACE
    override val keepAlive = true
    private var started = false
    private var stopped = false
    /**
     * Critic C-32 part 2: when the run's clock and the marker's grace start: at Start, or in pace mode at the first counted GPS
     * fix (null = still waiting for it), so the minutes spent waiting for GPS are never held off.
     */
    private var clock0: Long? = null
    /** The marker moved at least once (the grace ran out with a speed to chase): a run where it never did is not kept. */
    private var moved = false
    private var now = 0L
    private var lastTick = 0L
    private var gap = START_GAP
    private var caughtAt: Int? = null
    private var sound = true
    private val steps = ArrayList<Long>()
    private var anchor: LabFix? = null
    private var lastFix: LabFix? = null
    private var metres = 0.0
    private val path = ArrayList<Pair<Long, Double>>()
    private var accM: Float? = null
    private val gaps = ArrayList<Double>()
    override val done: Boolean get() = started && (stopped || caughtAt != null)

    override fun start(t: Long) {
        started = true; now = t; lastTick = t
        clock0 = if (target.mode == ChaseMode.PACE) null else t
        sound = env.pref(PREF_SOUND) != "0"
        drone()
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != STEP_SENSOR || done) return
        steps += env.now()
        if (steps.size > 200) steps.subList(0, steps.size - 200).clear()
    }

    override fun onFix(f: LabFix) {
        if (done) return
        now = max(now, f.t)
        accM = f.accM
        val acc = f.accM ?: return
        if (acc > ACC_M) return
        val a = anchor
        if (a == null) {
            anchor = f; lastFix = f; path += f.t to 0.0
            if (clock0 == null) { clock0 = now; lastTick = now } // C-32 part 2: the clock starts with the first counted fix
            return
        }
        val lf = lastFix
        if (lf != null && f.t - lf.t > 15_000) anchor = f // no distance across a gap
        lastFix = f
        val an = anchor ?: return
        val d = TrackMath.dist(an.lat, an.lon, f.lat, f.lon)
        if (d < max(4.0, 0.8 * acc)) return
        // C-28: faster than MAX_MPS from the last counted fix is a GPS glitch, never distance
        val dt = (f.t - an.t) / 1000.0
        if (dt <= 0 || d / dt > MAX_MPS) return
        metres += d
        anchor = f
        path += f.t to metres
        if (path.size > 120) path.subList(0, path.size - 120).clear()
    }

    /** Your speed now: GPS metres over the last 15 s, or steps a minute × the stride. */
    private fun speedNow(): Double? = when (target.mode) {
        ChaseMode.CADENCE -> cadence(steps, now) * STRIDE_M / 60.0
        ChaseMode.PACE -> {
            if (anchor == null) null
            else {
                val back = path.lastOrNull { it.first <= now - 15_000 } ?: path.firstOrNull()
                val last = path.lastOrNull()
                if (back == null || last == null) 0.0
                else {
                    val span = (now - back.first) / 1000.0
                    if (span < 5) 0.0 else ((last.second - back.second) / span).coerceAtLeast(0.0)
                }
            }
        }
    }

    override fun onTick(t: Long) {
        if (done) return
        now = max(now, t)
        if (clock0 == null) { lastTick = t; drone(); return } // waiting for the first GPS fix: no clock, no marker
        val dt = ((t - lastTick) / 1000.0).coerceIn(0.0, 3.0)
        lastTick = t
        val s = secs()
        val sp = speedNow()
        if (sp != null && s >= GRACE_S) {
            moved = true
            gap = step(gap, sp, target.speed(), dt)
            if (gap <= 0.0) {
                caughtAt = s
                env.say("Caught")
                env.buzz(longArrayOf(0, 300))
            }
        }
        gaps += gap
        if (gaps.size > 600) gaps.subList(0, gaps.size - 600).clear()
        drone()
    }

    override fun act(what: String) {
        if (what == "sound") { sound = !sound; env.setPref(PREF_SOUND, if (sound) null else "0"); drone() }
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true; drone() }

    private fun drone() = try { GameAudio.drone(if (done || !sound || !started) null else view().closeness) } catch (_: Exception) {}

    private fun secs(): Int = clock0?.let { ((now - it) / 1000).toInt().coerceAtLeast(0) } ?: 0

    override fun view(): PursuerRun {
        val s = secs()
        val sp = speedNow()
        val kept = gaps.takeLast(300).toList()
        return PursuerRun(
            target = target, secs = s, gapM = gap, speed = sp,
            spm = if (target.mode == ChaseMode.CADENCE) cadence(steps, now) else null,
            waitingGps = target.mode == ChaseMode.PACE && anchor == null, accM = accM,
            grace = (GRACE_S - s).coerceAtLeast(0), gapTrace = kept,
            gapFrom = ((caughtAt ?: s) - kept.size + 1).coerceAtLeast(0),
            caughtAt = caughtAt, done = done, sound = sound,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        if (!moved || r.held < MIN_S) return emptyList()
        return listOf(LabResult(env.now(), GameKeys.PURSUER, r.held.toDouble(),
            "target ${target.words()}; ${if (caughtAt != null) "caught at ${TrackMath.clock(r.held.toLong())}" else "stopped with a ${r.gapM.roundToInt()} m gap"}"))
    }
}

/** K2's drone: the tone, its loudness and its throb from how close the marker is (0 far .. 1 caught). */
object DroneMath {
    data class Tone(val hz: Double, val amp: Double, val throbHz: Double)

    fun tone(c: Float): Tone {
        val k = c.coerceIn(0f, 1f).toDouble()
        return Tone(hz = 55.0 + 30.0 * k, amp = 0.12 + 0.78 * k * k, throbHz = 0.5 + 2.5 * k)
    }
}

// ---------------------------------------------------------------- K4 reaction test

/** K4's state: [nextAt] = when the panel changes next (epoch ms, 0 = none left), [hits] the reaction times so far. */
data class ReactionRun(
    override val kind: String = "reaction",
    val t0: Long = 0L,
    val secs: Int = 0,
    val total: Int = ReactionTest.SECS,
    val nextAt: Long = 0L,
    val shown: Int = 0,
    val hits: List<Int> = emptyList(),
    val early: Int = 0,
    val missed: Int = 0,
    val median: Int? = null,
    val sleepMin: Int? = null,
    val restHr: Int? = null,
    val done: Boolean = false,
) : LabRun

class ReactionTest(private val env: LabEnv, private val seed: Long? = null) : LabTest {
    companion object {
        const val SECS = 60
        const val MIN_GAP_MS = 1_500
        const val MAX_GAP_MS = 4_000
        /** Faster than this is a guess, not a reaction. */
        const val ANTICIPATE_MS = 100
        /** No tap within this = missed. */
        const val MISS_MS = 1_500
        /** Taps a result needs. */
        const val MIN_HITS = 5

        /** "hit:<ms>:<t>" / "early:<t>": what the screen sends. */
        fun hit(ms: Long, t: Long) = "hit:$ms:$t"
        fun early(t: Long) = "early:$t"

        /** "slept 7 h 42 m", "slept 8 h", "slept 45 min" (also reads the older "slept 7 h 42 min" and "slept 462 min"). */
        private val SLEPT = Regex("slept (?:(\\d+) h)?(?: ?(\\d+) m(?:in)?)?")
        private val REST = Regex("resting (\\d+) bpm")

        /** How a result's line says last night's sleep, in Fmt.dur's words with plain spaces (P-13): "slept 7 h 42 m". */
        fun slept(min: Int): String = "slept " + Fmt.dur(min).replace('\u00A0', ' ')

        /** Last night's minutes asleep and the morning resting heart rate kept with a result (null = not known then). */
        fun context(r: LabResult): Pair<Int?, Int?> {
            val sl = SLEPT.find(r.extra)?.groupValues?.let { g ->
                val h = g[1].toIntOrNull(); val m = g[2].toIntOrNull()
                if (h == null && m == null) null else (h ?: 0) * 60 + (m ?: 0)
            }
            return sl to REST.find(r.extra)?.groupValues?.get(1)?.toIntOrNull()
        }

        /** The newest 14 results that have last night's sleep: (hours asleep, median ms); shown once there are 5. */
        fun scatter(results: List<LabResult>): List<Pair<Double, Double>> =
            results.filter { it.key == GameKeys.REACTION }.sortedBy { it.t }.takeLast(14)
                .mapNotNull { r -> context(r).first?.let { it / 60.0 to r.value } }
    }

    override val kind = "reaction"
    private var started = false
    private var stopped = false
    private var t0 = 0L
    private var now = 0L
    private var nextAt = 0L
    private var shown = 0
    private val hits = ArrayList<Int>()
    private var early = 0
    private var missed = 0
    private var rnd: Random = Random(0)
    private var sleepMin: Int? = null
    private var restHr: Int? = null
    override val done: Boolean get() = started && (stopped || now - t0 >= SECS * 1000L)

    override fun start(t: Long) {
        started = true; t0 = t; now = t
        rnd = Random(seed ?: t)
        val s = env.ui()
        sleepMin = s.history?.sleepMin
        restHr = s.history?.restingHr
        schedule(t)
    }

    private fun schedule(from: Long) {
        val at = from + MIN_GAP_MS + rnd.nextInt(MAX_GAP_MS - MIN_GAP_MS + 1)
        nextAt = if (at + 300 < t0 + SECS * 1000L) at else 0L
        if (nextAt != 0L) shown++
    }

    override fun act(what: String) {
        if (done) return
        val p = what.split(':')
        when (p[0]) {
            "hit" -> {
                val ms = p.getOrNull(1)?.toLongOrNull() ?: return
                val t = p.getOrNull(2)?.toLongOrNull() ?: env.now()
                now = max(now, t)
                if (nextAt == 0L || t < nextAt) { early++; schedule(t); return }
                when {
                    ms < ANTICIPATE_MS -> early++
                    ms > MISS_MS -> missed++
                    else -> hits += ms.toInt()
                }
                schedule(t)
            }
            "early" -> {
                val t = p.getOrNull(1)?.toLongOrNull() ?: env.now()
                now = max(now, t)
                if (nextAt != 0L && t >= nextAt) {
                    // the change was due: the screen had not drawn it yet, so it is neither early nor a hit
                    schedule(t); return
                }
                early++
                // a tap while waiting puts the change off, so it cannot be timed by rhythm
                if (nextAt != 0L) { shown--; schedule(t) }
            }
        }
    }

    override fun onTick(t: Long) {
        if (done) return
        now = max(now, t)
        if (nextAt != 0L && now > nextAt + MISS_MS + 300) { missed++; schedule(now) }
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    private fun median(): Int? = HeartMath.median(hits.map { it.toDouble() })?.roundToInt()

    override fun view(): ReactionRun = ReactionRun(
        t0 = t0, secs = ((now - t0) / 1000).toInt().coerceIn(0, SECS), nextAt = if (done) 0L else nextAt, shown = shown,
        hits = hits.toList(), early = early, missed = missed, median = median(), sleepMin = sleepMin, restHr = restHr, done = done,
    )

    override fun results(): List<LabResult> {
        val m = median() ?: return emptyList()
        if (hits.size < MIN_HITS || stopped) return emptyList()
        val ctx = listOfNotNull(sleepMin?.let { slept(it) }, restHr?.let { "resting $it bpm" })
        return listOf(LabResult(env.now(), GameKeys.REACTION, m.toDouble(),
            (listOf("${hits.size} taps", "$early early", "$missed missed") + ctx).joinToString("; ")))
    }
}

// ---------------------------------------------------------------- K6 pulse surfer

/** K6's state: [trace] the run's heart rate a second at a time (null = no reading), [rough] the bend of the last 15 seconds. */
data class SurferRun(
    override val kind: String = "surfer",
    val t0: Long = 0L,
    val secs: Int = 0,
    val total: Int = SurferTest.SECS,
    val bpm: Int? = null,
    val trace: List<Int?> = emptyList(),
    val rough: Double? = null,
    val smooth: Int? = null,
    val bend: Double? = null,
    val used: Int = 0,
    val done: Boolean = false,
    val stoppedEarly: Boolean = false,
) : LabRun

class SurferTest(private val env: LabEnv) : LabTest {
    companion object {
        const val SECS = 120
        /** 5.5 breaths a minute: one breath every 10.9 s, in for half, out for half. */
        const val BREATHS = 5.5
        const val CYCLE_MS = (60_000 / BREATHS).toLong()
        /** The bend that scores 0. */
        const val BEND_ZERO = 3.0
        const val MIN_USED = 90
        const val MIN_TRIPLES = 60

        /**
         * The average bend of a one-value-a-second line: the mean of |v[i+1] − 2·v[i] + v[i−1]| over every three seconds
         * in a row that all have a reading. A smooth wave bends little even when it rises and falls; jagged steps bend a
         * lot. Returns (bend, triples used).
         */
        fun bend(v: List<Int?>): Pair<Double, Int>? {
            var sum = 0.0; var n = 0
            for (i in 1 until v.size - 1) {
                val a = v[i - 1] ?: continue; val b = v[i] ?: continue; val c = v[i + 1] ?: continue
                sum += abs(c - 2 * b + a); n++
            }
            return if (n == 0) null else sum / n to n
        }

        /** Smoothness 0 to 100: 100 × (1 − min(bend, 3) ÷ 3). */
        fun smoothness(bend: Double): Int = (100 * (1 - min(bend, BEND_ZERO) / BEND_ZERO)).roundToInt()

        /** 0..1 through the breath (in for the first half) at [ms] since the start. */
        fun breath(ms: Long): Float = ((ms.coerceAtLeast(0) % CYCLE_MS) / CYCLE_MS.toFloat())
    }

    override val kind = "surfer"
    private var started = false
    private var stopped = false
    private var t0 = 0L
    private var now = 0L
    private var lastCue = -1L
    private val reads = ArrayList<Pair<Long, Int>>()
    override val done: Boolean get() = started && (stopped || now - t0 >= SECS * 1000L)

    override fun start(t: Long) { started = true; t0 = t; now = t; cue() }
    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (done) return
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
        cue()
    }
    override fun onTick(t: Long) { now = max(now, t); cue() }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    /** A soft tick as each breath in starts (with Sounds on). */
    private fun cue() {
        if (done) return
        val k = (now - t0) / CYCLE_MS
        if (k != lastCue) { lastCue = k; env.sound(UiSound.TICK) }
    }

    private fun secs() = ((now - t0) / 1000).toInt().coerceIn(0, SECS)

    override fun view(): SurferRun {
        val s = secs()
        val raw = HeartMath.perSecond(reads, t0, s).toList()
        val recent = bend(raw.takeLast(15))?.first
        val all = bend(raw)
        val used = raw.count { it != null }
        val ok = done && s >= SECS && used >= MIN_USED && (all?.second ?: 0) >= MIN_TRIPLES
        return SurferRun(
            t0 = t0, secs = s, bpm = reads.lastOrNull()?.takeIf { now - it.first <= 10_000 }?.second, trace = raw,
            rough = recent, smooth = if (ok) smoothness(all!!.first) else null, bend = if (ok) all!!.first else null,
            used = used, done = done, stoppedEarly = done && s < SECS,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val sm = r.smooth ?: return emptyList()
        return listOf(LabResult(env.now(), GameKeys.SURFER, sm.toDouble(),
            "average bend ${Fmt.num(r.bend ?: 0.0, 2)} bpm; ${Fmt.num(BREATHS, 1)} breaths a minute; ${r.used} s with a reading"))
    }
}

// ---------------------------------------------------------------- K3 weekly challenges

enum class GoalKind { STEPS, ZONE, BED, BREATHE }

/** One day as the challenges see it: band steps, Zone 2+ minutes, the bedtime of the night that ended that morning
 *  (minutes after 18:00), and whether a breathing round was kept. */
data class GameDay(val date: LocalDate, val steps: Int? = null, val zoneMin: Int? = null, val bedMin: Int? = null, val breathe: Boolean = false)

/**
 * A goal: STEPS = [target] steps on [times] days; ZONE = [target] Zone 2+ minutes in the week; BED = in bed by
 * [target] (minutes after 18:00) on [times] nights; BREATHE = a breathing round on [times] days. [done] = so far.
 */
data class WeekGoal(val kind: GoalKind, val target: Int, val times: Int, val done: Int = 0, val how: String = "") {
    val met: Boolean get() = if (kind == GoalKind.ZONE) done >= target else done >= times
    val fraction: Float get() = (if (kind == GoalKind.ZONE) done / target.coerceAtLeast(1).toFloat() else done / times.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)

    fun title(): String = when (kind) {
        GoalKind.STEPS -> "${Fmt.count(target)} steps on $times days"
        GoalKind.ZONE -> "$target Zone 2+ minutes this week"
        GoalKind.BED -> "In bed by ${Fmt.clock(18 * 60 + target)} on $times nights"
        GoalKind.BREATHE -> "A breathing round on $times days"
    }

    fun progress(): String = when (kind) {
        GoalKind.ZONE -> "$done of $target min"
        GoalKind.BED -> "$done of $times nights"
        else -> "$done of $times days"
    }

    fun code() = "${kind.name}:$target:$times"

    companion object {
        fun parse(s: String): WeekGoal? {
            val p = s.split(':')
            val k = p.getOrNull(0)?.let { n -> GoalKind.entries.firstOrNull { it.name == n } } ?: return null
            val target = p.getOrNull(1)?.toIntOrNull() ?: return null
            val times = p.getOrNull(2)?.toIntOrNull() ?: return null
            return WeekGoal(k, target, times)
        }
    }
}

/** This week's three goals (set on its Monday) with their progress. */
data class WeekPlan(val monday: LocalDate, val goals: List<WeekGoal>) {
    val sunday: LocalDate get() = monday.plusDays(6)
    fun code() = "$monday|" + goals.joinToString("|") { it.code() }

    companion object {
        fun parse(s: String?): WeekPlan? {
            if (s.isNullOrBlank()) return null
            val p = s.split('|')
            val d = try { LocalDate.parse(p[0]) } catch (_: Exception) { return null }
            val gs = p.drop(1).mapNotNull { WeekGoal.parse(it) }
            return if (gs.isEmpty()) null else WeekPlan(d, gs)
        }
    }
}

/** A finished week kept on the phone: which of its goals were met, of how many. */
data class WeekBadge(val monday: LocalDate, val met: List<GoalKind>, val of: Int) {
    fun code() = "$monday:${met.joinToString(",") { it.name }}/$of"

    companion object {
        fun parse(s: String): WeekBadge? {
            val a = s.split(':', limit = 2)
            val d = try { LocalDate.parse(a[0]) } catch (_: Exception) { return null }
            val b = a.getOrNull(1)?.split('/') ?: return null
            val of = b.getOrNull(1)?.toIntOrNull() ?: return null
            val met = b[0].split(',').filter { it.isNotBlank() }.mapNotNull { n -> GoalKind.entries.firstOrNull { it.name == n } }
            return WeekBadge(d, met, of)
        }

        fun list(s: String?): List<WeekBadge> = s?.split(';')?.mapNotNull { if (it.isBlank()) null else parse(it) }.orEmpty().sortedByDescending { it.monday }
        fun join(bs: List<WeekBadge>): String = bs.sortedByDescending { it.monday }.take(104).joinToString(";") { it.code() }
    }
}

object Challenges {
    /** Days of data the goals need before they are set. */
    const val MIN_DAYS = 14
    const val STEP_DAYS = 4
    const val BED_NIGHTS = 5
    const val BREATHE_DAYS = 3

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    private fun ceilTo(v: Double, step: Int) = (ceil(v / step) * step).toInt()
    private fun floorTo(v: Double, step: Int) = (floor(v / step) * step).toInt()

    /** Bedtime of a night as minutes after 18:00 local (23:10 = 310; 00:40 = 400). */
    fun bedMin(start: Instant, zone: ZoneId): Int {
        val t = start.atZone(zone).toLocalTime()
        return ((t.hour * 60 + t.minute) - 18 * 60 + 1440) % 1440
    }

    /** Days of data in the 4 weeks before [monday] (a day counts when it has steps, zone minutes or a bedtime). */
    fun dataDays(monday: LocalDate, days: List<GameDay>): Int =
        days.count { !it.date.isBefore(monday.minusDays(28)) && it.date.isBefore(monday) && (it.steps != null || it.zoneMin != null || it.bedMin != null) }

    /**
     * The week's goals from the 4 weeks before [monday]: steps (the median day + 5 %, rounded up to 500, on 4 days),
     * Zone 2+ minutes (the median week + 10 %, rounded up to 10, at least 30) and bedtime (the median bedtime rounded
     * down to the quarter hour, on 5 nights), each only with 14 days of its own data; a breathing round on 3 days fills
     * the rest. Null when there are fewer than 14 days of data.
     */
    fun plan(monday: LocalDate, days: List<GameDay>): WeekPlan? {
        if (dataDays(monday, days) < MIN_DAYS) return null
        val back = days.filter { !it.date.isBefore(monday.minusDays(28)) && it.date.isBefore(monday) }
        val goals = ArrayList<WeekGoal>()
        val steps = back.mapNotNull { it.steps?.takeIf { s -> s > 0 }?.toDouble() }
        if (steps.size >= MIN_DAYS) {
            val med = HeartMath.median(steps)!!
            goals += WeekGoal(GoalKind.STEPS, ceilTo(med * 1.05, 500), STEP_DAYS,
                how = "Your median day over the last ${steps.size} days with steps was ${Fmt.count(med)}; the goal is 5 % more, rounded up to 500.")
        }
        val zoneDays = back.filter { it.zoneMin != null }
        if (zoneDays.size >= MIN_DAYS) {
            // each of the 4 weeks with 4+ days of readings, scaled to 7 days
            val weeks = (1..4).mapNotNull { k ->
                val from = monday.minusDays(7L * k)
                val w = zoneDays.filter { !it.date.isBefore(from) && it.date.isBefore(from.plusDays(7)) }
                if (w.size >= 4) w.sumOf { it.zoneMin!! } * 7.0 / w.size else null
            }
            if (weeks.isNotEmpty()) {
                val med = HeartMath.median(weeks)!!
                goals += WeekGoal(GoalKind.ZONE, max(30, ceilTo(med * 1.10, 10)), 1,
                    how = "Your median week over the last ${weeks.size} weeks had ${med.roundToInt()} minutes in zone 2 or above (your band's heart rate, minute by minute); the goal is 10 % more, rounded up to 10.")
            }
        }
        val beds = back.mapNotNull { it.bedMin?.toDouble() }
        if (beds.size >= MIN_DAYS) {
            val med = HeartMath.median(beds)!!
            goals += WeekGoal(GoalKind.BED, floorTo(med, 15), BED_NIGHTS,
                how = "Your median bedtime over the last ${beds.size} nights was ${Fmt.clock(18 * 60 + med.roundToInt())} (your band's sleep start); the goal is that time rounded down to the quarter hour.")
        }
        if (goals.size < 3) goals += WeekGoal(GoalKind.BREATHE, 0, BREATHE_DAYS, how = "A 2-minute breathing round on 3 days (Heart tests > Breathing coach).")
        return WeekPlan(monday, goals.take(3))
    }

    /** [plan] with what this week has done so far ([days] of the week; nights by the morning they ended). */
    fun progress(plan: WeekPlan, days: List<GameDay>): WeekPlan {
        val w = days.filter { !it.date.isBefore(plan.monday) && !it.date.isAfter(plan.sunday) }
        return plan.copy(goals = plan.goals.map { g ->
            g.copy(done = when (g.kind) {
                GoalKind.STEPS -> w.count { (it.steps ?: 0) >= g.target }
                GoalKind.ZONE -> w.sumOf { it.zoneMin ?: 0 }
                GoalKind.BED -> w.count { it.bedMin != null && it.bedMin <= g.target }
                GoalKind.BREATHE -> w.count { it.breathe }
            })
        })
    }

    fun badge(done: WeekPlan): WeekBadge = WeekBadge(done.monday, done.goals.filter { it.met }.map { it.kind }, done.goals.size)

    /**
     * The state for [today]: the plan kept in [kept] if it is this week's, else a new one (the badge of the kept week,
     * scored with its full days, is added to [badges]). Returns (plan with progress or null, badges, days of data).
     */
    fun roll(today: LocalDate, kept: WeekPlan?, badges: List<WeekBadge>, days: List<GameDay>): Triple<WeekPlan?, List<WeekBadge>, Int> {
        val mon = monday(today)
        var bs = badges
        if (kept != null && kept.monday.isBefore(mon) && bs.none { it.monday == kept.monday }) bs = bs + badge(progress(kept, days))
        val plan = if (kept?.monday == mon) kept else plan(mon, days)
        return Triple(plan?.let { progress(it, days) }, bs.sortedByDescending { it.monday }, dataDays(mon, days))
    }
}

// ---------------------------------------------------------------- K5 tilt guard

/** A chosen app: its package and the name the phone shows. */
data class TiltApp(val pkg: String, val label: String)

/** One stretch with a chosen app in front and the band linked: start, end, the band's average and highest bpm. */
data class TiltSession(val pkg: String, val label: String, val start: Long, val end: Long, val avg: Int, val max: Int, val n: Int) {
    val minutes: Int get() = ((end - start) / 60_000).toInt()
    fun line() = listOf(pkg, label.replace(',', ' '), start, end, avg, max, n).joinToString(",")

    companion object {
        fun parse(l: String): TiltSession? {
            val p = l.trim().split(',')
            if (p.size < 7) return null
            return try { TiltSession(p[0], p[1], p[2].toLong(), p[3].toLong(), p[4].toInt(), p[5].toInt(), p[6].toInt()) } catch (_: Exception) { null }
        }
    }
}

/** What the tilt guard sees now (for the section). */
data class TiltNow(val app: String? = null, val bpm: Int? = null, val usual: Int? = null, val usualFrom: String? = null, val aboveS: Int = 0)

/** The app in front from usage events in time order: a resume brings an app forward, its pause or the screen going off clears it. */
object Foreground {
    const val RESUMED = 1
    const val PAUSED = 2
    const val SCREEN_OFF = 16

    fun of(events: List<UseEv>, prev: String?): String? {
        var fg = prev
        for (e in events.sortedBy { it.t }) when (e.type) {
            RESUMED -> fg = e.pkg
            PAUSED -> if (e.pkg == fg) fg = null
            SCREEN_OFF -> fg = null
        }
        return fg
    }
}

/**
 * K5: fed every 10 s with the app in front, the band's bpm (null = none fresh) and your usual for the hour. Alerts once
 * the bpm has been at least [ABOVE] over the usual for [HOLD_MS] while a chosen app is in front, at most once per
 * [QUIET_MS]; keeps each stretch with a chosen app in front (1 minute or longer, 3 readings or more).
 */
class TiltGuard(private var lastAlert: Long = 0L) {
    companion object {
        const val ABOVE = 20
        const val HOLD_MS = 180_000L
        const val QUIET_MS = 20 * 60_000L
        /** No reading for this long ends a run of high readings. */
        const val LOST_MS = 30_000L
        /** Without an hourly usual: resting + this. */
        const val REST_PLUS = 25

        /** Your usual for the hour: Air Live's hourly usual from your band's past days, else resting + 25. */
        fun usual(hourly: Double?, resting: Int?): Pair<Int, String>? = when {
            hourly != null -> hourly.roundToInt() to "this hour, from your band's past days"
            resting != null -> (resting + REST_PLUS) to "resting + $REST_PLUS bpm (no hourly usual yet)"
            else -> null
        }
    }

    data class Feed(val alert: Boolean, val ended: TiltSession?, val aboveS: Int)

    private class Open(val pkg: String, val label: String, val start: Long) {
        val bpms = ArrayList<Int>()
        var last = start
    }

    private var open: Open? = null
    private var aboveSince: Long? = null
    private var lastHigh = 0L

    fun feed(t: Long, fg: String?, chosen: Map<String, String>, bpm: Int?, usual: Int?): Feed {
        val inChosen = fg != null && fg in chosen
        var ended: TiltSession? = null
        val o = open
        if (o != null && (!inChosen || o.pkg != fg)) { ended = close(o); open = null }
        if (inChosen) {
            val cur = open ?: Open(fg!!, chosen[fg] ?: fg, t).also { open = it }
            cur.last = t
            if (bpm != null) cur.bpms += bpm
        }
        var alert = false
        if (inChosen && bpm != null && usual != null && bpm >= usual + ABOVE) {
            if (aboveSince == null) aboveSince = t
            lastHigh = t
        } else if (bpm != null || t - lastHigh > LOST_MS || !inChosen) {
            aboveSince = null
        }
        val since = aboveSince
        if (since != null && t - since >= HOLD_MS && t - lastAlert >= QUIET_MS) {
            alert = true
            lastAlert = t
            aboveSince = null
        }
        return Feed(alert, ended, since?.let { ((t - it) / 1000).toInt() } ?: 0)
    }

    /** End the open stretch now (switch off, the guard stopped). */
    fun flush(): TiltSession? { val o = open ?: return null; open = null; aboveSince = null; return close(o) }

    val alertAt: Long get() = lastAlert

    private fun close(o: Open): TiltSession? {
        if (o.last - o.start < 60_000 || o.bpms.size < 3) return null
        return TiltSession(o.pkg, o.label, o.start, o.last, o.bpms.average().roundToInt(), o.bpms.max(), o.bpms.size)
    }
}

// ---------------------------------------------------------------- the part's state

/** K3 / K5 state for the screens. */
data class GameUi(
    /** K3: this week's goals with their progress (null = not set yet: see [dataDays]). */
    val week: WeekPlan? = null,
    /** K3: days of data in the 4 weeks before this Monday (the goals wait for 14). */
    val dataDays: Int = 0,
    val badges: List<WeekBadge> = emptyList(),
    /** K3: worked out at least once (false = still reading). */
    val ready: Boolean = false,
    /** K5: the chosen apps, the apps to choose from (loaded when the picker opens) and the kept stretches. */
    val tiltApps: List<TiltApp> = emptyList(),
    val appChoices: List<TiltApp> = emptyList(),
    val sessions: List<TiltSession> = emptyList(),
    val tilt: TiltNow? = null,
    val usage: Boolean = true,
    /** K5: when the last alert went out (epoch ms, 0 = never). */
    val lastAlert: Long = 0L,
)

sealed interface GameCmd {
    /** Work K3 out again now (Your week opened). */
    data object Refresh : GameCmd
    /** K5: load the apps to choose from. */
    data object LoadApps : GameCmd
    data class ToggleApp(val app: TiltApp) : GameCmd
    data object ClearSessions : GameCmd
}

/** K5's chosen apps as kept in the "k5.apps" setting: "pkg=label" joined by "|". */
object TiltApps {
    fun parse(s: String?): List<TiltApp> = s?.split('|')?.mapNotNull { e ->
        val i = e.indexOf('=')
        if (i <= 0) null else TiltApp(e.substring(0, i), e.substring(i + 1))
    }.orEmpty()

    fun join(apps: List<TiltApp>): String? = apps.distinctBy { it.pkg }.takeIf { it.isNotEmpty() }
        ?.joinToString("|") { "${it.pkg}=${it.label.replace("|", " ").replace("=", " ")}" }
}
