package app.small.airlive

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.11 fork E: effort and sessions.
 * - O10 threshold test ([ThresholdTest]): 30 minutes at the hardest steady effort you can hold; the band's average over
 *   minutes 10 to 30 is the threshold heart rate (a standard field test). Without a test, [Effort.hardestSteady] finds the
 *   hardest steady 20 minutes of the last 90 days in the band's minutes. Zones.kt takes either as `threshold` when
 *   Settings > Your body and goals picks it ([EffortTests.THRESHOLD_PREF]).
 * - O17 stand-up response through the day ([StandDetector]): with its switch on, the phone's accelerometer (about 5 a
 *   second, batched) and steps find each clear stand-up from sitting; the jump in the band's live heart rate is measured
 *   as A4 measures it. Everything not clear is ignored and counted by its reason.
 * - S10 best-effort heart curve ([Effort.curve]): the highest average heart rate held for 10 seconds, 1, 5, 20 and 60
 *   minutes over the last 90 days, this month against last, from the band's minutes and the live seconds Air Live kept.
 * - Y7 add a session afterwards ([AddLater]): a span picked on the day's heart line becomes an A10 session from the band's
 *   minutes; a night's bed and wake times can be corrected ([NightEdits]) and are then marked as edited.
 * Every heart value is the band's. Kept in filesDir/effort (no backup, never uploaded).
 */

// ---------------------------------------------------------------- O10 threshold test

/** O10's screen state. [line] = the 10-second slots so far (null = no reading in it). */
data class ThresholdRun(
    override val kind: String = "threshold",
    val elapsedS: Int = 0,
    val bpm: Int? = null,
    /** The average of every reading so far. */
    val avgAll: Int? = null,
    /** The average since minute 10 (null before minute 10). */
    val avgLast: Int? = null,
    /** The share of the 10-second slots since minute 10 that hold a reading. */
    val coverPct: Int = 0,
    val line: List<Int?> = emptyList(),
    /** The threshold when the test ended well; else [problem] says why nothing was kept. */
    val result: Int? = null,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun

/** O10: one 30-minute threshold test (runs with the screen off). */
class ThresholdTest(private val env: LabEnv) : LabTest {
    companion object {
        const val TOTAL_S = 1800
        const val FROM_S = 600
        const val SLOT_S = 10
        const val NEED_PCT = 90
        const val KEY = "lab.threshold"

        /** The average of [reads] in [from, to) and the share (%) of its 10-second slots that hold a reading. */
        fun window(reads: List<Pair<Long, Int>>, from: Long, to: Long): Pair<Double?, Int> {
            if (to <= from) return null to 0
            val slots = sbSlots(reads, from, to, SLOT_S)
            val inside = reads.filter { it.first in from until to }
            val pct = if (slots.isEmpty()) 0 else (slots.count { it != null } * 100.0 / slots.size).roundToInt()
            return inside.map { it.second }.takeIf { it.isNotEmpty() }?.average() to pct
        }
    }

    override val kind = "threshold"
    override val keepAlive = true
    private var t0 = 0L
    private var now = 0L
    private var started = false
    private var stopped = false
    private val reads = ArrayList<Pair<Long, Int>>()

    override val done: Boolean get() = stopped || (started && now - t0 >= TOTAL_S * 1000L)

    override fun start(t: Long) { t0 = t; now = t; started = true }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        if (!started || done) return
        now = max(now, t)
        if (t >= t0 && t < t0 + TOTAL_S * 1000L && bpm in 30..240) reads += t to bpm
    }

    override fun onTick(t: Long) { if (started && !done) now = max(now, t) }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): ThresholdRun {
        val el = ((now - t0) / 1000).toInt().coerceIn(0, TOTAL_S)
        val full = started && now - t0 >= TOTAL_S * 1000L
        val (last, pct) = if (el >= FROM_S) window(reads, t0 + FROM_S * 1000L, t0 + el * 1000L) else null to 0
        val line = sbSlots(reads, t0, t0 + ceil(el / SLOT_S.toDouble()).toLong() * SLOT_S * 1000L, SLOT_S)
        var result: Int? = null
        var problem: String? = null
        if (done) {
            when {
                !full -> problem = "Stopped at ${sbMinSec(el)}: the test needs the full 30 minutes. Nothing kept."
                last == null || pct < NEED_PCT -> problem = "The band sent readings in only $pct % of the last 20 minutes ($NEED_PCT % needed): nothing kept. Keep the band snug and try again."
                else -> result = last.roundToInt()
            }
        }
        return ThresholdRun(
            elapsedS = el, bpm = reads.lastOrNull()?.second, avgAll = reads.takeIf { it.isNotEmpty() }?.map { it.second }?.average()?.roundToInt(),
            avgLast = last?.roundToInt(), coverPct = pct, line = line, result = result, problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        val r = v.result ?: return emptyList()
        return listOf(LabResult(t0, KEY, r.toDouble(), "average of minutes 10 to 30; readings in ${v.coverPct} % of it"))
    }
}

/** O10 without a test: the hardest steady 20 minutes found in the band's minutes ([minutes] looked at, over [days] days). */
data class PastEffort(val date: LocalDate, val startMin: Int, val avg: Double, val days: Int) {
    val bpm: Int get() = avg.roundToInt()
    /** The kept result's detail (no commas): "on 2026-11-28 at 18:05". */
    fun extra(): String = "on $date at ${clock(startMin)}"

    companion object {
        fun clock(m: Int): String = String.format(java.util.Locale.US, "%02d:%02d", (m / 60) % 24, m % 60)
    }
}

// ---------------------------------------------------------------- S10 best-effort heart curve

/** One best: the average heart rate held and when the window started (epoch ms). */
data class BestPt(val bpm: Double, val t: Long)

/** One day's best for each length of [Effort.LENGTHS_S] (null = no window that counts). */
data class DayBest(val date: LocalDate, val pts: List<BestPt?>)

/**
 * S10: the best for each length over the last 90 days ([all]), in this calendar month and in the last one. [days] = days
 * with minutes looked at; [secDays] = days with live seconds (the 10-second point needs them).
 */
data class BestCurve(
    val all: List<BestPt?>,
    val thisMonth: List<BestPt?>,
    val lastMonth: List<BestPt?>,
    val from: LocalDate,
    val to: LocalDate,
    val days: Int,
    val secDays: Int,
)

// ---------------------------------------------------------------- O17 stand-ups through the day

/** Why a stand-up candidate was not counted. */
enum class StandWhy(val words: String) {
    TURN("unclear turn"), MOVED("moved before"), STEPS("no steps after"), BAND("no band reading");

    companion object { fun of(s: String): StandWhy? = entries.firstOrNull { it.name == s } }
}

sealed interface StandOut { val t: Long }

/** One clear stand-up: the jump (highest band reading in the 30 s after the turn minus the average of the 60 s before). */
data class StandUp(override val t: Long, val jump: Int, val before: Int, val peak: Int) : StandOut {
    fun line() = "$t,$jump,$before,$peak"

    companion object {
        fun parse(l: String): StandUp? {
            val p = l.trim().split(',')
            if (p.size < 4) return null
            return StandUp(p[0].toLongOrNull() ?: return null, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null, p[3].toIntOrNull() ?: return null)
        }
    }
}

/** One candidate the detector ignored, and why. */
data class StandMiss(override val t: Long, val why: StandWhy) : StandOut {
    fun line() = "$t,${why.name}"

    companion object {
        fun parse(l: String): StandMiss? {
            val p = l.trim().split(',')
            if (p.size < 2) return null
            return StandMiss(p[0].toLongOrNull() ?: return null, StandWhy.of(p[1]) ?: return null)
        }
    }
}

/**
 * O17: finds stand-ups in the phone's accelerometer (gravity included, m/s², about 5 a second), the phone's steps and the
 * band's live heart rate, all with their own times (epoch ms). Pure and fed in time order; [onAccel] and [onTick] return
 * what was decided.
 *
 * The rule, second by second: a second is still when its samples' magnitude spread is under [STILL_SPREAD] and its
 * gravity direction moved under [STILL_DEG] from the second before. After [STILL_S] seconds still, the first second
 * that is not still opens a watch of [WATCH_MS]: the turn is the angle between each second's gravity and the last still
 * one. Under [TURN_MIN] degrees = not a stand-up attempt (nothing counted). Otherwise it is a candidate, CLEAR when the
 * phone turned [TURN_DEG] degrees or more within [TURN_WITHIN_MS], was not upright before (long side vertical in under
 * [NOT_UPRIGHT] of gravity) and is upright after ([UPRIGHT] of gravity on the long side over the 3 s after the turn),
 * with no phone step in the minute before, [STEPS_N] steps or more in the [STEPS_MS] after, and band readings in
 * [BEFORE_NEED] of the 60 s before and [AFTER_NEED] of the 30 s after.
 */
class StandDetector {
    companion object {
        const val STILL_S = 180
        const val STILL_SPREAD = 0.6
        const val STILL_DEG = 8.0
        const val TURN_MIN = 20.0
        const val TURN_DEG = 45.0
        const val TURN_WITHIN_MS = 5_000L
        const val WATCH_MS = 15_000L
        const val UPRIGHT = 0.75
        const val NOT_UPRIGHT = 0.6
        const val STEPS_N = 4
        const val STEPS_MS = 20_000L
        const val BEFORE_MS = 60_000L
        const val AFTER_MS = 30_000L
        const val BEFORE_NEED = 50
        const val AFTER_NEED = 25
        /** Seconds with no sample after which the still run starts again (the sensor paused). */
        const val GAP_S = 3
        /** A sensor watch still open this long after its end (no samples came) is decided with what it has. */
        const val STALL_MS = 15_000L

        fun angle(a: DoubleArray, b: DoubleArray): Double {
            val na = sqrt(a[0] * a[0] + a[1] * a[1] + a[2] * a[2])
            val nb = sqrt(b[0] * b[0] + b[1] * b[1] + b[2] * b[2])
            if (na == 0.0 || nb == 0.0) return 0.0
            val c = ((a[0] * b[0] + a[1] * b[1] + a[2] * b[2]) / (na * nb)).coerceIn(-1.0, 1.0)
            return Math.toDegrees(acos(c))
        }

        /** The share of gravity along the phone's long side (0 = flat, 1 = upright). */
        fun upright(g: DoubleArray): Double {
            val n = sqrt(g[0] * g[0] + g[1] * g[1] + g[2] * g[2])
            return if (n == 0.0) 0.0 else abs(g[1]) / n
        }
    }

    private class Block(val t: Long, val g: DoubleArray)
    private class Watch(val tm: Long, val ref: DoubleArray, val blocks: ArrayList<Block> = ArrayList())
    private class Cand(val turnT: Long, val unclear: Boolean)

    private var sec = Long.MIN_VALUE
    private var n = 0
    private var sx = 0.0; private var sy = 0.0; private var sz = 0.0
    private var lo = Double.MAX_VALUE; private var hi = -Double.MAX_VALUE
    private var prevG: DoubleArray? = null
    private var lastSec: Long? = null
    private var stillFrom: Long? = null
    private var ref: DoubleArray? = null
    private var watch: Watch? = null
    private val pending = ArrayList<Cand>()
    private val beats = ArrayDeque<Pair<Long, Int>>()
    private val steps = ArrayDeque<Long>()

    /** Seconds the phone has been still so far (0 = moving or no samples). */
    fun stillSeconds(now: Long): Int = stillFrom?.let { ((now - it) / 1000).toInt().coerceAtLeast(0) } ?: 0

    fun onAccel(t: Long, x: Float, y: Float, z: Float): List<StandOut> {
        val s = Math.floorDiv(t, 1000L)
        if (s != sec) {
            if (n > 0) close()
            sec = s; n = 0; sx = 0.0; sy = 0.0; sz = 0.0; lo = Double.MAX_VALUE; hi = -Double.MAX_VALUE
        }
        n++
        sx += x; sy += y; sz += z
        val m = sqrt(x.toDouble() * x + y.toDouble() * y + z.toDouble() * z)
        if (m < lo) lo = m
        if (m > hi) hi = m
        val out = ArrayList<StandOut>()
        watch?.let { w -> if (t >= w.tm + WATCH_MS) { endWatch(w); watch = null } }
        decide(t, out)
        return out
    }

    fun onStep(t: Long) {
        steps.addLast(t)
        while (steps.isNotEmpty() && steps.first() < t - 5 * 60_000L) steps.removeFirst()
    }

    fun onBpm(t: Long, bpm: Int) {
        if (bpm !in 30..240) return
        beats.addLast(t to bpm)
        while (beats.isNotEmpty() && beats.first().first < t - 5 * 60_000L) beats.removeFirst()
    }

    /** Once a second: decides the candidates whose 30 seconds are over (and a watch the sensor left open). */
    fun onTick(t: Long): List<StandOut> {
        val out = ArrayList<StandOut>()
        watch?.let { w -> if (t >= w.tm + WATCH_MS + STALL_MS) { endWatch(w); watch = null } }
        decide(t, out)
        return out
    }

    /** Forget everything (the switch went off, or Delete all data). */
    fun reset() {
        sec = Long.MIN_VALUE; n = 0; prevG = null; lastSec = null; stillFrom = null; ref = null; watch = null
        pending.clear(); beats.clear(); steps.clear()
    }

    private fun close() {
        val g = doubleArrayOf(sx / n, sy / n, sz / n)
        val t = sec * 1000
        lastSec?.let { if (sec - it > GAP_S) { stillFrom = null; prevG = null } }
        val w = watch
        if (w != null) {
            w.blocks += Block(t, g)
        } else {
            val still = n >= 2 && hi - lo < STILL_SPREAD && (prevG?.let { angle(g, it) < STILL_DEG } ?: true)
            if (still) {
                if (stillFrom == null) stillFrom = t
                ref = g
            } else {
                val from = stillFrom
                val r = ref
                if (from != null && r != null && t - from >= STILL_S * 1000L) watch = Watch(t, r).also { it.blocks += Block(t, g) }
                stillFrom = null
            }
        }
        prevG = g
        lastSec = sec
    }

    private fun endWatch(w: Watch) {
        val angles = w.blocks.map { angle(it.g, w.ref) }
        if (angles.isEmpty() || angles.max() < TURN_MIN) return
        val cross = w.blocks.indices.firstOrNull { angles[it] >= TURN_DEG }?.let { w.blocks[it] }
        val turnOk = cross != null && cross.t - w.tm <= TURN_WITHIN_MS
        val turnT = cross?.t ?: w.tm
        val after = w.blocks.filter { it.t >= turnT && it.t <= turnT + 3_000L }
        val mean = if (after.isEmpty()) null else doubleArrayOf(after.sumOf { it.g[0] } / after.size, after.sumOf { it.g[1] } / after.size, after.sumOf { it.g[2] } / after.size)
        val upNow = mean != null && upright(mean) >= UPRIGHT
        val notUpBefore = upright(w.ref) < NOT_UPRIGHT
        pending += Cand(turnT, !(turnOk && upNow && notUpBefore))
    }

    private fun decide(t: Long, out: MutableList<StandOut>) {
        val it = pending.iterator()
        while (it.hasNext()) {
            val c = it.next()
            if (t < c.turnT + AFTER_MS) continue
            it.remove()
            out += judge(c)
        }
    }

    private fun judge(c: Cand): StandOut {
        val tt = c.turnT
        if (c.unclear) return StandMiss(tt, StandWhy.TURN)
        if (steps.any { it >= tt - BEFORE_MS && it < tt }) return StandMiss(tt, StandWhy.MOVED)
        if (steps.count { it >= tt && it <= tt + STEPS_MS } < STEPS_N) return StandMiss(tt, StandWhy.STEPS)
        val before = beats.filter { it.first >= tt - BEFORE_MS && it.first < tt }
        val after = beats.filter { it.first >= tt && it.first < tt + AFTER_MS }
        val sb = before.map { Math.floorDiv(it.first, 1000L) }.toSet().size
        val sa = after.map { Math.floorDiv(it.first, 1000L) }.toSet().size
        if (sb < BEFORE_NEED || sa < AFTER_NEED) return StandMiss(tt, StandWhy.BAND)
        val avg = before.map { it.second }.average()
        val peak = after.maxOf { it.second }
        return StandUp(tt, (peak - avg).roundToInt(), avg.roundToInt(), peak)
    }
}

/** O17's measured battery cost: one sample of the phone's charge (%), and whether it was charging. */
data class BatSample(val t: Long, val pct: Int, val plugged: Boolean) {
    fun line() = "$t,$pct,${if (plugged) 1 else 0}"

    companion object {
        fun parse(l: String): BatSample? {
            val p = l.trim().split(',')
            if (p.size < 3) return null
            return BatSample(p[0].toLongOrNull() ?: return null, p[1].toIntOrNull() ?: return null, p[2] == "1")
        }
    }
}

/** O17's battery cost: percent an hour and the hours behind it. */
data class BatCost(val pctPerHour: Double, val hours: Double)

// ---------------------------------------------------------------- Y7 add a session afterwards, correct a night

/** Y7: the minutes of the day picked on (the band's minutes, live over synced), for a past day read on request. */
class PickDay(val date: LocalDate, val startMs: Long, val bpm: IntArray, val upTo: Int)

/** Y7: a night's corrected times (epoch ms), with the band's own times it replaced. */
data class NightEdit(val date: LocalDate, val fromMs: Long, val toMs: Long, val origFromMs: Long, val origToMs: Long, val at: Long) {
    fun line() = "$date,$fromMs,$toMs,$origFromMs,$origToMs,$at"

    companion object {
        fun parse(l: String): NightEdit? {
            val p = l.trim().split(',')
            if (p.size < 6) return null
            return try {
                NightEdit(LocalDate.parse(p[0]), p[1].toLong(), p[2].toLong(), p[3].toLong(), p[4].toLong(), p[5].toLong())
            } catch (_: Exception) { null }
        }
    }
}

/** A night after a correction: [edited] true when the edit applied; [how] says how the stage minutes were worked out. */
data class EditedNight(val sleep: Sleep, val edited: Boolean, val how: String)

/** Y7: A10 sessions from the band's minutes of a span picked afterwards. */
object AddLater {
    const val MIN_SPAN = 5
    const val MAX_SPAN = 12 * 60
    const val BEFORE = 3
    const val AFTER = 5

    /** Why [startMin]..[endMin] cannot be kept (null = it can): minutes from the day's start; [upTo] = minutes there are. */
    fun problem(startMin: Int, endMin: Int, upTo: Int, hr: IntArray): String? {
        val len = endMin - startMin
        return when {
            endMin <= startMin -> "The end must come after the start."
            startMin < 0 || endMin > min(upTo, hr.size) -> "Pick a span inside the day, up to now."
            len < MIN_SPAN -> "A session needs at least $MIN_SPAN minutes."
            len > MAX_SPAN -> "A session can be at most 12 hours."
            else -> {
                val have = (startMin until endMin).count { hr[it] > 0 }
                if (have < 3 || have * 2 < len) "Too few readings: $have of $len minutes have one (half needed)." else null
            }
        }
    }

    /** A first span to offer: the day's highest 30 minutes with readings in each (else 12:00 to 12:30, cut to [upTo]). */
    fun suggest(hr: IntArray, upTo: Int): Pair<Int, Int> {
        val end = min(upTo, hr.size)
        var best = -1.0
        var at = -1
        if (end >= 30) {
            var sum = 0; var cnt = 0
            for (i in 0 until end) {
                if (hr[i] > 0) { sum += hr[i]; cnt++ }
                if (i >= 30) { val o = hr[i - 30]; if (o > 0) { sum -= o; cnt-- } }
                if (i >= 29 && cnt == 30) { val avg = sum / 30.0; if (avg >= best) { best = avg; at = i - 29 } }
            }
        }
        if (at >= 0) return at to at + 30
        val s = min(12 * 60, max(0, end - 30))
        return s to min(s + 30, max(end, s + MIN_SPAN))
    }

    /** The session as A10 keeps it, 1-minute slots: 3 minutes before, the span, 5 minutes after (as far as there are). */
    fun rec(dayStartMs: Long, hr: IntArray, startMin: Int, endMin: Int, upTo: Int, tag: String): SessionRec? {
        if (problem(startMin, endMin, upTo, hr) != null) return null
        val lim = min(upTo, hr.size)
        fun v(i: Int): Int? = hr.getOrNull(i)?.takeIf { it > 0 }
        val b0 = max(0, startMin - BEFORE)
        val before = (b0 until startMin).map { v(it) }
        val during = (startMin until endMin).map { v(it) }
        val after = (endMin until min(endMin + AFTER, lim)).map { v(it) }
        val bAvg = before.filterNotNull().takeIf { it.size >= 2 }?.average()
        val aAvg = after.filterNotNull().takeIf { it.size >= 3 }?.average()
        val d = during.filterNotNull()
        val back = bAvg?.let { b -> after.indexOfFirst { it != null && abs(it - b) <= SessionTest.BACK_BPM }.takeIf { it >= 0 }?.let { (it + 1) * 60 } }
        return SessionRec(
            t = dayStartMs + startMin * 60_000L, tag = SessionTest.clean(tag).ifEmpty { "session" }, stepS = 60,
            durS = (endMin - startMin) * 60, afterS = after.size * 60, before = bAvg?.roundToInt(), during = d.average().roundToInt(),
            after = aAvg?.roundToInt(), peak = d.max(), backS = back, nb = before.size, nd = during.size, curve = before + during + after,
        )
    }
}

/** Y7: a night's bed and wake times corrected by hand. */
object NightEdits {
    /** 6.0 C-80: the day with [e] applied to the band's own night (kept as [DayRec.bandNight], so a second edit starts from
     *  the band's times, never the first edit's). */
    fun edited(r: DayRec, e: NightEdit?): DayRec {
        val n = r.bandNight ?: r.night ?: return r
        if (e == null) return r
        val x = apply(n, e, null)
        return if (x.edited) r.copy(night = x.sleep, bandNight = n) else r
    }

    /** Round 5 C-63: [n] carries [e] (a time the edit changed is the night's time): the "edited by you" note may show. */
    fun shows(n: Sleep, e: NightEdit): Boolean =
        (e.fromMs != e.origFromMs && n.start.toEpochMilli() == e.fromMs) || (e.toMs != e.origToMs && n.end.toEpochMilli() == e.toMs)

    /** Round 6 C-80: which ends of [e] the night shown [n] carries: (bed, wake). A bed+wake edit on a night 6.0 joins can
     *  apply only one end; the notes then name only that end. */
    fun ends(n: Sleep, e: NightEdit): Pair<Boolean, Boolean> =
        (e.fromMs != e.origFromMs && n.start.toEpochMilli() == e.fromMs) to (e.toMs != e.origToMs && n.end.toEpochMilli() == e.toMs)

    /** Round 6 C-80: the note for the night shown [n] with [e]: only the end that applied, with the band's time for it. */
    fun words(n: Sleep, e: NightEdit, clock: (Long) -> String): String = when (ends(n, e)) {
        true to true -> "times edited by you; the band said ${clock(e.origFromMs)} to ${clock(e.origToMs)}"
        true to false -> "bed time edited by you; the band said ${clock(e.origFromMs)}"
        false to true -> "wake time edited by you; the band said ${clock(e.origToMs)}"
        else -> ""
    }

    /** 6.0 C-80: the band's own bed and wake times (epoch ms) of a day's night, whether or not it was edited. */
    fun bandTimes(r: DayRec): Pair<Long, Long>? = (r.bandNight ?: r.night)?.let { it.start.toEpochMilli() to it.end.toEpochMilli() }

    const val MIN_IN_BED = 60
    const val MAX_IN_BED = 16 * 60
    /** An edit made for a night the band later changed by more than this is not applied (the night is no longer the same). */
    const val SAME_NIGHT_MS = 30 * 60_000L

    /** Why bed [fromMs] and wake [toMs] cannot be the night that ended on [date] (null = they can). */
    fun problem(fromMs: Long, toMs: Long, date: LocalDate, zone: ZoneId): String? {
        val len = (toMs - fromMs) / 60_000L
        val earliest = date.minusDays(1).atTime(12, 0).atZone(zone).toInstant().toEpochMilli()
        val latest = date.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        return when {
            toMs <= fromMs -> "Wake time must come after bed time."
            len < MIN_IN_BED -> "A night needs at least an hour in bed."
            len > MAX_IN_BED -> "A night can be at most 16 hours in bed."
            fromMs < earliest || toMs > latest -> "Keep the night between noon the day before and 18:00 that day."
            else -> null
        }
    }

    /**
     * The night with the edited times. With the band's stage runs: each run clipped to the new times and counted again;
     * time in bed with no run is counted as awake. Without runs: the band's minutes scaled to the part of its night kept,
     * and time added outside it counted as awake. An edit whose original times are more than [SAME_NIGHT_MS] off the
     * band's night is not applied.
     */
    fun apply(night: Sleep, e: NightEdit, runs: List<StageRun>?): EditedNight {
        val os = night.start.toEpochMilli()
        val oe = night.end.toEpochMilli()
        // 6.0 C-80: keyed on the band's raw night, end by end: an end applies when the edit's original for it is that end
        // (within 30 min). A night 6.0 joined from two pieces (C-63) keeps a pre-6.0 edit on the end it was made for.
        val okFrom = abs(os - e.origFromMs) <= SAME_NIGHT_MS
        val okTo = abs(oe - e.origToMs) <= SAME_NIGHT_MS
        val overlaps = e.origFromMs < oe + SAME_NIGHT_MS && e.origToMs > os - SAME_NIGHT_MS
        val from = if (okFrom) e.fromMs else os
        val to = if (okTo) e.toMs else oe
        if (!overlaps || (!okFrom && !okTo) || to - from < MIN_IN_BED * 60_000L) return EditedNight(night, false, "the band's night changed after the edit, so it is not applied")
        // what is left of the edit keeps the band's own times: nothing to apply (never "edited" for an unchanged night)
        if (from == os && to == oe) return EditedNight(night, false, "the band's night changed after the edit, so it is not applied")
        val inBed = ((to - from) / 60_000L).toInt()
        val start = Instant.ofEpochMilli(from)
        val end = Instant.ofEpochMilli(to)
        if (!runs.isNullOrEmpty()) {
            val ms = LongArray(4)
            for (r in runs) {
                val a = max(r.fromMs, from); val b = min(r.toMs, to)
                if (b > a && r.stage in 0..3) ms[r.stage] += b - a
            }
            val m = ms.map { (it / 60_000.0).roundToInt() }
            val asleep = m[1] + m[2] + m[3]
            val awake = (inBed - asleep).coerceAtLeast(m[0])
            return EditedNight(Sleep(start, end, asleep.coerceAtMost(inBed), m[3], m[2], m[1], awake), true, "the band's stages clipped to the new times; time in bed with no stage counted as awake")
        }
        val origLen = ((oe - os) / 60_000.0)
        val keptMs = max(0L, min(oe, to) - max(os, from))
        val f = if (origLen <= 0) 0.0 else (keptMs / 60_000.0) / origLen
        val added = (inBed - (keptMs / 60_000.0)).roundToInt().coerceAtLeast(0)
        fun sc(v: Int?) = v?.let { (it * f).roundToInt() }
        val asleep = (night.asleep * f).roundToInt().coerceAtMost(inBed)
        val awake = if (night.awake == null && added == 0) null else (sc(night.awake) ?: 0) + added
        return EditedNight(Sleep(start, end, asleep, sc(night.deep), sc(night.light), sc(night.rem), awake), true, "the band's minutes scaled to the part of its night kept; time added outside it counted as awake")
    }
}

// ---------------------------------------------------------------- the part's state

data class EffortUi(
    val ready: Boolean = false,
    /** When S10 and the past effort were last worked out (epoch ms; 0 = not yet). */
    val at: Long = 0L,
    /** S10: the best-effort curve (null = not worked out yet or no band minutes). */
    val best: BestCurve? = null,
    /** O10: the hardest steady 20 minutes of the last 90 days (null = none found, or not worked out yet). */
    val past: PastEffort? = null,
    /** O10: days of band minutes the past-effort search looked at. */
    val pastDays: Int = 0,
    /** O17: clear stand-ups of the last 90 days and ignored ones of the last 14 (oldest first). */
    val stands: List<StandUp> = emptyList(),
    val missed: List<StandMiss> = emptyList(),
    /** O17: seconds the phone has been still (live, while the switch is on). */
    val stillS: Int = 0,
    /** O17: the phone's battery samples while the switch was on (last 7 days). */
    val battery: List<BatSample> = emptyList(),
    /** Y7: the start times (epoch ms) of the sessions added afterwards. */
    val added: Set<Long> = emptySet(),
    /** Y7: corrected nights by the date they ended. */
    val nights: Map<LocalDate, NightEdit> = emptyMap(),
    /** Y7: a past day's minutes, read for the picker. */
    val pick: PickDay? = null,
)

sealed interface EffortCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/effort: drop this part's live state. */
    data object Cleared : EffortCmd
    /** Work S10 and the past effort out again now. */
    data object Refresh : EffortCmd
    /** Y7: read [date]'s minutes for the picker. */
    data class LoadDay(val date: LocalDate) : EffortCmd
    /** Y7: keep a session built afterwards (kept in the heart tests' results like A10's, and marked as added). */
    data class AddSession(val rec: SessionRec) : EffortCmd
    data class EditNight(val e: NightEdit) : EffortCmd
    data class UndoNight(val date: LocalDate) : EffortCmd
}

/** Which class runs O10 (and lists O17, Y7 in Heart tests > Checks); [BAND] = need the band's live heart rate. */
object EffortTests {
    /** Lab pref: the key of the kept result the zones use as the threshold ("lab.threshold" or the past effort's); absent = off. */
    const val THRESHOLD_PREF = "threshold.use"
    const val PAST_KEY = "lab.thresholdPast"
    const val STAND_KEY = "lab.standDay"

    val KINDS: List<LabKind> = listOf(
        LabKind("threshold", "O10", "Threshold test", "Thirty minutes at the hardest steady effort you can hold: the last 20 minutes' average is your threshold", "30 minutes · band", ThresholdTest.KEY),
        LabKind("standday", "O17", "Stand-ups through the day", "The jump in your heart rate each time the phone sees you stand up and walk off", "through the day · band + phone", STAND_KEY),
        LabKind("addsession", "Y7", "Add a session afterwards", "Forgot to press start? Pick the start and end on the day's heart line and tag it", "after the fact · band minutes", null),
    )
    val IDS: Set<String> get() = KINDS.map { it.id }.toSet()
    val BAND: Set<String> = setOf("threshold")

    fun create(kind: String, env: LabEnv, arg: String): LabTest? = when (kind) {
        "threshold" -> ThresholdTest(env)
        else -> null
    }
}

/** O10, O17's kept numbers (each with a history). */
object EffortMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef(ThresholdTest.KEY, "Threshold heart rate", "bpm", Fam.BODY, null, "the band's average heart rate over minutes 10 to 30 of a 30-minute hard steady effort (the threshold test)", lab = true),
        SeriesDef(EffortTests.PAST_KEY, "Hardest steady 20 minutes", "bpm", Fam.BODY, null, "the highest 20-minute average of the band's minutes in the 90 days before, with every minute read and none more than 10 bpm off the average", lab = true),
        SeriesDef(EffortTests.STAND_KEY, "Stand-ups through the day", "bpm", Fam.BODY, null, "the day's average jump: the band's highest reading in the 30 s after each clear stand-up minus the average of the 60 s before it", lab = true),
    )
    /** Keys whose day value (history) is the day's average / highest / lowest result instead of the day's last ([LabMetrics.byDay]). */
    val AVG: Set<String> = setOf(EffortTests.STAND_KEY)
    val BEST_HIGH: Set<String> = emptySet()
    val BEST_LOW: Set<String> = emptySet()
}

// ---------------------------------------------------------------- the arithmetic

object Effort {
    /** S10: the lengths of effort, in seconds. */
    val LENGTHS_S = listOf(10, 60, 300, 1200, 3600)
    val LENGTH_WORDS = listOf("10 s", "1 min", "5 min", "20 min", "60 min")
    const val SPAN_DAYS = 90
    /** A window of minutes counts with readings in this share of them. */
    const val COVER = 0.9
    /** S10's 10-second window: this many readings in a row, none more than [GAP_S] seconds after the one before. */
    const val SEC_N = 10
    const val GAP_S = 2
    /** O10's past effort: 20 minutes, every minute read, none more than [STEADY_BPM] off the window's average. */
    const val PAST_MIN = 20
    const val STEADY_BPM = 10
    const val STAND_KEEP_DAYS = 90
    const val MISS_KEEP_DAYS = 14
    const val BAT_KEEP_DAYS = 7
    /** O17's battery samples: every 10 minutes while on; a pair counts when both are off the charger and at most 20 minutes apart. */
    const val BAT_EVERY_MS = 10 * 60_000L
    const val BAT_PAIR_MS = 20 * 60_000L
    const val BAT_NEED_H = 2.0

    /** The best 10-second hold in a day's live seconds (bpm a second, 0 = none); null when no window counts. */
    fun bestSeconds(secs: ByteArray, dayStartMs: Long, n: Int = SEC_N, maxGap: Int = GAP_S): BestPt? {
        val idx = ArrayList<Int>()
        for (i in secs.indices) if ((secs[i].toInt() and 0xFF) > 0) idx += i
        if (idx.size < n) return null
        var sum = 0L
        var bad = 0
        var best: BestPt? = null
        for (k in idx.indices) {
            sum += secs[idx[k]].toInt() and 0xFF
            if (k > 0 && idx[k] - idx[k - 1] > maxGap) bad++
            if (k >= n) {
                sum -= secs[idx[k - n]].toInt() and 0xFF
                if (idx[k - n + 1] - idx[k - n] > maxGap) bad--
            }
            if (k >= n - 1 && bad == 0) {
                val avg = sum.toDouble() / n
                if (best == null || avg >= best.bpm) best = BestPt(avg, dayStartMs + idx[k - n + 1] * 1000L)
            }
        }
        return best
    }

    /** The best [len]-minute average in a day's minutes (0 = no reading), with readings in [COVER] of them; null = none counts. */
    fun bestMinutes(hr: IntArray, dayStartMs: Long, len: Int): BestPt? {
        if (hr.size < len || len <= 0) return null
        val need = ceil(COVER * len - 1e-9).toInt().coerceAtLeast(1)
        var sum = 0L
        var cnt = 0
        var best: BestPt? = null
        for (i in hr.indices) {
            if (hr[i] > 0) { sum += hr[i]; cnt++ }
            if (i >= len) { val o = hr[i - len]; if (o > 0) { sum -= o; cnt-- } }
            if (i >= len - 1 && cnt >= need) {
                val avg = sum.toDouble() / cnt
                if (best == null || avg >= best.bpm) best = BestPt(avg, dayStartMs + (i - len + 1) * 60_000L)
            }
        }
        return best
    }

    /** One day's bests for every length (10 s from [secs]; the rest from [hr]). */
    fun dayBest(date: LocalDate, dayStartMs: Long, hr: IntArray?, secs: ByteArray?): DayBest =
        DayBest(date, LENGTHS_S.map { l ->
            if (l < 60) secs?.let { bestSeconds(it, dayStartMs) } else hr?.let { bestMinutes(it, dayStartMs, l / 60) }
        })

    private fun pick(a: BestPt?, b: BestPt?): BestPt? = when {
        a == null -> b
        b == null -> a
        b.bpm > a.bpm || (b.bpm == a.bpm && b.t > a.t) -> b
        else -> a
    }

    /** S10: the curve over the 90 days up to [today], this calendar month and the last one. */
    fun curve(days: List<DayBest>, today: LocalDate, secDays: Int = days.count { it.pts.first() != null }): BestCurve {
        val from = today.minusDays(SPAN_DAYS - 1L)
        val inSpan = days.filter { !it.date.isBefore(from) && !it.date.isAfter(today) }
        val ym = YearMonth.from(today)
        fun best(ds: List<DayBest>) = LENGTHS_S.indices.map { i -> ds.fold(null as BestPt?) { acc, d -> pick(acc, d.pts[i]) } }
        return BestCurve(
            all = best(inSpan),
            thisMonth = best(inSpan.filter { YearMonth.from(it.date) == ym }),
            lastMonth = best(inSpan.filter { YearMonth.from(it.date) == ym.minusMonths(1) }),
            from = from, to = today, days = inSpan.size, secDays = secDays,
        )
    }

    /** O10 without a test: the hardest steady [PAST_MIN] minutes in [days] (each day's minutes, 0 = no reading); a tie: the later. */
    fun hardestSteady(days: Map<LocalDate, IntArray>): PastEffort? {
        var best: PastEffort? = null
        for ((d, hr) in days.entries.sortedBy { it.key }) {
            if (hr.size < PAST_MIN) continue
            var sum = 0
            var cnt = 0
            for (i in hr.indices) {
                if (hr[i] > 0) { sum += hr[i]; cnt++ }
                if (i >= PAST_MIN) { val o = hr[i - PAST_MIN]; if (o > 0) { sum -= o; cnt-- } }
                if (i < PAST_MIN - 1 || cnt < PAST_MIN) continue
                val avg = sum.toDouble() / PAST_MIN
                if (best != null && avg < best.avg) continue
                var steady = true
                for (j in i - PAST_MIN + 1..i) if (abs(hr[j] - avg) > STEADY_BPM) { steady = false; break }
                if (steady) best = PastEffort(d, i - PAST_MIN + 1, avg, 0)
            }
        }
        return best?.copy(days = days.size)
    }

    /** Zone bounds as words for a threshold ("Zone 2 from 143 bpm"); null when the zones are not known. */
    fun zoneLine(z: Zones?): String? = z?.let { "Zone 1 from ${it.bounds[0]}, zone 2 from ${it.bounds[1]}, zone 3 from ${it.bounds[2]}, zone 4 from ${it.bounds[3]}, zone 5 from ${it.bounds[4]} bpm" }

    /** O17: the day's average jump over the clear stand-ups of [date]. */
    fun dayJump(stands: List<StandUp>, date: LocalDate, zone: ZoneId): Double? =
        stands.filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == date }.map { it.jump.toDouble() }.takeIf { it.isNotEmpty() }?.average()

    /** O17: the median of the daily average jumps of the 14 days before [date] (from 3 days; else null), and the days. */
    fun usualJump(stands: List<StandUp>, date: LocalDate, zone: ZoneId): Pair<Double, Int>? {
        val byDay = stands.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }
            .filterKeys { it.isBefore(date) && !it.isBefore(date.minusDays(14)) }
            .mapValues { (_, v) -> v.map { it.jump.toDouble() }.average() }
        if (byDay.size < 3) return null
        return (Stats.median(byDay.values.toList()) ?: return null) to byDay.size
    }

    /** O17: the phone's battery drop per hour while the switch was on (pairs off the charger), from [BAT_NEED_H] hours. */
    fun batteryCost(samples: List<BatSample>): BatCost? {
        val s = samples.sortedBy { it.t }
        var ms = 0L
        var drop = 0
        for (i in 1 until s.size) {
            val a = s[i - 1]; val b = s[i]
            if (a.plugged || b.plugged || b.t - a.t > BAT_PAIR_MS || b.t <= a.t || b.pct > a.pct) continue
            ms += b.t - a.t
            drop += a.pct - b.pct
        }
        val h = ms / 3_600_000.0
        if (h < BAT_NEED_H) return null
        return BatCost(drop / h, h)
    }

    /** O17: ignored candidates by reason, in [StandWhy] order, for [date]. */
    fun missCounts(missed: List<StandMiss>, date: LocalDate, zone: ZoneId): List<Pair<StandWhy, Int>> {
        val day = missed.filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == date }
        return StandWhy.entries.map { w -> w to day.count { it.why == w } }.filter { it.second > 0 }
    }

    // ---- files (app-private, written whole through a temporary file)

    fun write(f: File, lines: List<String>) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, (lines.joinToString("") { it + "\n" }).toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    fun read(f: File): List<String> = try { if (f.exists()) f.zLines().filter { it.isNotBlank() } else emptyList() } catch (_: Exception) { emptyList() }
}

object EffortText {
    const val PRIVACY = "Effort and sessions (4.11): your threshold results, the hardest steady 20 minutes found in your band's minutes, " +
        "each stand-up's heart rate jump and the sessions you add afterwards are kept with the heart tests' results; the " +
        "stand-ups the phone caught (kept 90 days), the ones it ignored and " +
        "why (14 days), the phone's battery charge while stand-ups were on (7 days), which sessions were added afterwards and any " +
        "night times you corrected stay on this phone in the app's private storage (filesDir/effort) and go with Delete all history. " +
        "The phone's motion is read only while the stand-ups switch is on and is not kept, only each stand-up's time and heart " +
        "rate jump. Nothing of it leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Add a session you forgot to start" to "a tool that turns a span of the day's heart line into a session",
        "Correct a night's bed and wake times" to "a tool that corrects a night's times by hand",
    )
    val NUMS: List<Num> = listOf(
        Num("effortThreshold", Src.LIVE, listOf("Your threshold heart rate: the average of the last 20 minutes"),
            "Not a lab measure of the lactate threshold: a field test's average heart rate, nothing more.",
            "It moves with how hard you went, the heat, the ground and the day: compare tests run the same way.",
            keys = listOf("Threshold test")),
        Num("effortPast", Src.SYNCED, listOf("Your hardest steady 20 minutes of the last 90 days"),
            "Not a test: the highest steady stretch found in your band's minutes, usually lower than a real test.",
            "It is only as hard as the hardest effort you happened to do, and synced minutes are averages.",
            keys = listOf("Hardest steady 20 minutes")),
        Num("effortStand", Src.LIVE, listOf("The jump in your heart rate each time the phone sees you stand up"),
            "Not a medical test of blood pressure control: the rise in heart rate as you get up, nothing more.",
            "Only clear stand-ups count: the phone must be in a trouser pocket, and the band must be linked.",
            keys = listOf("Stand-ups through the day")),
        Num("effortBest", Src.WORKED, listOf("The highest average heart rate you held for 10 seconds"),
            "Not your maximum heart rate or a fitness score: the hardest holds the band saw, for each length.",
            "A length you never went hard for shows a low number, and a loose band can add a short false peak.",
            keys = listOf("Best-effort heart curve")),
    )
}

object EffortPart : OutPart {
    const val ON_KEY = "o17.on"
    private const val HOUR = 3_600_000L
    @Volatile private var dir: File? = null
    private val det = StandDetector()
    private var lastWork = 0L
    private var lastKey: Any? = null
    private var lastBat = 0L

    private fun f(name: String): File? = dir?.let { File(it, name) }

    override fun init(app: Context) {
        val d = File(app.filesDir, "effort")
        dir = d
        val now = System.currentTimeMillis()
        val stands = Effort.read(File(d, "standups.csv")).mapNotNull(StandUp::parse).filter { it.t >= now - Effort.STAND_KEEP_DAYS * 86_400_000L }
        val missed = Effort.read(File(d, "missed.csv")).mapNotNull(StandMiss::parse).filter { it.t >= now - Effort.MISS_KEEP_DAYS * 86_400_000L }
        val bat = Effort.read(File(d, "battery.csv")).mapNotNull(BatSample::parse).filter { it.t >= now - Effort.BAT_KEEP_DAYS * 86_400_000L }
        val added = Effort.read(File(d, "added.csv")).mapNotNull { it.trim().toLongOrNull() }.toSet()
        val nights = Effort.read(File(d, "nights.csv")).mapNotNull(NightEdit::parse).associateBy { it.date }
        Out.set { it.copy(effort = it.effort.copy(ready = true, stands = stands.sortedBy { s -> s.t }, missed = missed.sortedBy { m -> m.t }, battery = bat, added = added, nights = nights)) }
        if (Out.on(ON_KEY)) EffortSensors.on(app, true)
    }

    override fun onBpm(now: Long, bpm: Int, rrMs: List<Int>) { if (Out.on(ON_KEY)) det.onBpm(now, bpm) }

    override fun onStep(now: Long) { if (Out.on(ON_KEY)) det.onStep(now) }

    /** A phone accelerometer sample (from [EffortSensors], on the main thread). */
    fun onAccel(t: Long, x: Float, y: Float, z: Float) {
        if (!Out.on(ON_KEY)) return
        take(det.onAccel(t, x, y, z))
    }

    override fun onSecond(now: Long, s: UiState) {
        if (Out.on(ON_KEY)) {
            take(det.onTick(now))
            val still = det.stillSeconds(now)
            if (still != Out.state.effort.stillS) Out.set { it.copy(effort = it.effort.copy(stillS = still)) }
            if (now - lastBat >= Effort.BAT_EVERY_MS) { lastBat = now; EffortSensors.battery(now)?.let { addBattery(it) } }
        }
        // S10 and the past effort: at most once an hour, or when a day's numbers changed (a new day, a sync)
        val key = listOf(s.ins?.year?.size, LocalDate.now(ZoneId.systemDefault()))
        if (now - lastWork < 60_000L) return
        if (key == lastKey && Out.state.effort.at != 0L && now - lastWork < HOUR) return
        lastWork = now
        lastKey = key
        EffortWork.start(s)
    }

    override fun holds(s: UiState): String? = if (Out.on(ON_KEY)) "Stand-ups" else null

    override fun stopHolds() {
        if (!Out.on(ON_KEY)) return
        Out.setPref(ON_KEY, null)
        Out.app()?.let { EffortSensors.on(it, false) }
        det.reset()
    }

    private fun take(evs: List<StandOut>) {
        if (evs.isEmpty()) return
        val now = System.currentTimeMillis()
        val ups = evs.filterIsInstance<StandUp>()
        val miss = evs.filterIsInstance<StandMiss>()
        val st = Out.state.effort
        val stands = (st.stands + ups).filter { it.t >= now - Effort.STAND_KEEP_DAYS * 86_400_000L }.sortedBy { it.t }
        val missed = (st.missed + miss).filter { it.t >= now - Effort.MISS_KEEP_DAYS * 86_400_000L }.sortedBy { it.t }
        Out.set { it.copy(effort = it.effort.copy(stands = stands, missed = missed)) }
        if (ups.isNotEmpty()) f("standups.csv")?.let { Effort.write(it, stands.map { u -> u.line() }) }
        if (miss.isNotEmpty()) f("missed.csv")?.let { Effort.write(it, missed.map { m -> m.line() }) }
        for (u in ups) Lab.cmd(LabCmd.Keep(LabResult(u.t, EffortTests.STAND_KEY, u.jump.toDouble(), "before ${u.before} bpm; highest ${u.peak} bpm")))
    }

    private fun addBattery(b: BatSample) {
        val list = (Out.state.effort.battery + b).filter { it.t >= b.t - Effort.BAT_KEEP_DAYS * 86_400_000L }
        Out.set { it.copy(effort = it.effort.copy(battery = list)) }
        f("battery.csv")?.let { Effort.write(it, list.map { x -> x.line() }) }
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Switch && c.key == ON_KEY) {
            det.reset()
            Out.app()?.let { EffortSensors.on(it, c.on) }
            if (c.on) { lastBat = System.currentTimeMillis(); EffortSensors.battery(lastBat)?.let { addBattery(it) } }
            return
        }
        if (c !is OutCmd.Effort) return
        when (val e = c.c) {
            EffortCmd.Cleared -> {
                det.reset()
                lastKey = null; lastWork = 0L
                Out.set { it.copy(effort = EffortUi(ready = true)) }
            }
            EffortCmd.Refresh -> { lastWork = 0L; lastKey = null; EffortWork.start(Out.ui()) }
            is EffortCmd.LoadDay -> EffortWork.loadDay(e.date)
            is EffortCmd.AddSession -> {
                val r = e.rec
                Lab.cmd(LabCmd.Keep(LabResult(r.t, SessionTest.KEY, r.during.toDouble(), r.extra())))
                val added = Out.state.effort.added + r.t
                Out.set { it.copy(effort = it.effort.copy(added = added)) }
                f("added.csv")?.let { Effort.write(it, added.sorted().map { t -> "$t" }) }
            }
            is EffortCmd.EditNight -> {
                val nights = Out.state.effort.nights + (e.e.date to e.e)
                Out.set { it.copy(effort = it.effort.copy(nights = nights)) }
                f("nights.csv")?.let { Effort.write(it, nights.values.sortedBy { n -> n.date }.map { n -> n.line() }) }
                Out.again() // the insights read the nights again (Archive applies the edit)
            }
            is EffortCmd.UndoNight -> {
                val nights = Out.state.effort.nights - e.date
                Out.set { it.copy(effort = it.effort.copy(nights = nights)) }
                f("nights.csv")?.let { Effort.write(it, nights.values.sortedBy { n -> n.date }.map { n -> n.line() }) }
                Out.again() // the insights read the nights again (Archive applies the edit)
            }
        }
    }

    /** From [EffortWork]: the curve and the past effort; the past effort is kept with the tests' results when it changes. */
    fun worked(at: Long, best: BestCurve?, past: PastEffort?, pastDays: Int) {
        Out.set { it.copy(effort = it.effort.copy(at = at, best = best, past = past, pastDays = pastDays)) }
        if (past == null) return
        val last = Lab.ui.last(EffortTests.PAST_KEY)
        if (last == null || last.value.roundToInt() != past.bpm || last.extra != past.extra()) {
            Lab.cmd(LabCmd.Keep(LabResult(at, EffortTests.PAST_KEY, past.bpm.toDouble(), past.extra())))
        }
    }
}
