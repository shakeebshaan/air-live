package app.small.airlive

import android.content.Context
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sqrt

/*
 * Air Live 4.12 fork R: a recorded route.
 * - S12 auto-pause ([AutoPause]): a recording pauses when the GPS speed stays under 0.5 m/s for 5 s and the phone took no
 *   step in those 5 s, and goes on at the first fix over 1.0 m/s or at 3 steps within 5 s. It reads only the fixes and steps
 *   the recording already has (no new sensor). The pauses (filesDir/outing/pauses.csv) reach [TrackMath.stats] through
 *   [TrackMath.pausesOf]; [PauseMath.stats] leaves them out of moving time, the splits' times, the best kilometre and the
 *   heart average.
 * - S8 pacing ([PacingMath]): the route in minutes of moving time, each minute's pace slope-adjusted with D22's running-cost
 *   formula ([Height.cost]); how even they were (100 minus their coefficient of variation) and the first half against the
 *   second, with the heart's drift.
 * - S13 photo pins ([PinMath]): photos taken with the phone's own camera app and picked in the system photo picker, each
 *   pinned by the time it was taken to the route point nearest in time and to the heart line then. Only the photo's link,
 *   its time and the point are kept (filesDir/outing/pins.csv); the photo stays in the gallery.
 * Logic here is pure (JVM tests: OutingTest); the files, the photo picker's answers, thumbnails and the camera app are in
 * OutingAndroid.kt, the screens in ClearOuting.kt.
 */

// ---------------------------------------------------------------- S12 auto-pause

/** S12's fixed rule and its switch ("s12.on": on unless switched off, "0"). */
object AutoPauseRule {
    const val KEY = "s12.on"
    /** Pause under this GPS speed (m/s)... */
    const val STOP_MPS = 0.5
    /** ...held this long with no step. */
    const val STILL_MS = 5_000L
    /** Go on at a fix over this speed (m/s)... */
    const val GO_MPS = 1.0
    /** ...or at this many steps within [GO_STEPS_MS]. */
    const val GO_STEPS = 3
    const val GO_STEPS_MS = 5_000L
    /** A fix with no GPS speed: the straight distance from the last fix at least this long before, over the time between. */
    const val BASE_MS = 10_000L

    /** On by default: only "0" switches it off. */
    fun on(o: OutUi): Boolean = o.pref(KEY) != "0"
}

sealed interface PauseEvent {
    data class Paused(val from: Long) : PauseEvent
    data class Resumed(val from: Long, val to: Long) : PauseEvent
}

/** S12's state machine, fed each kept GPS fix and each phone step of one recording (in time order). */
class AutoPause {
    /** The open pause's start (epoch ms); null = moving. */
    var pausedFrom: Long? = null
        private set
    private var slowSince: Long? = null
    private var lastStep: Long? = null
    private val goSteps = ArrayDeque<Long>()
    /** Recent fixes good enough to measure a distance on (accuracy within [TrackMath.MAX_ACC]). */
    private val recent = ArrayDeque<Pt>()

    /** [p]'s speed (m/s): its GPS speed, else the distance from the last good fix at least [AutoPauseRule.BASE_MS] before over
     *  the time between (so a few metres of GPS wander while standing reads slow); null = not known yet. */
    private fun speedOf(p: Pt): Double? {
        p.spd?.let { return it.toDouble() }
        if (p.acc > TrackMath.MAX_ACC) return null
        val base = recent.firstOrNull()?.takeIf { it !== p && it.t <= p.t - AutoPauseRule.BASE_MS } ?: return null
        val dt = (p.t - base.t) / 1000.0
        return if (dt > 0) TrackMath.dist(base, p) / dt else null
    }

    fun fix(p: Pt): PauseEvent? {
        if (p.acc <= TrackMath.MAX_ACC) {
            recent.addLast(p)
            while (recent.size >= 2 && recent[1].t <= p.t - AutoPauseRule.BASE_MS) recent.removeFirst()
        }
        val v = speedOf(p) ?: return null
        if (pausedFrom != null) return if (v > AutoPauseRule.GO_MPS) resume(p.t) else null
        if (v >= AutoPauseRule.STOP_MPS) { slowSince = null; return null }
        val since = slowSince ?: p.t.also { slowSince = it }
        // the 5 still seconds start after the last step
        val c = max(since, lastStep ?: Long.MIN_VALUE)
        if (p.t - c >= AutoPauseRule.STILL_MS) {
            pausedFrom = c
            goSteps.clear()
            return PauseEvent.Paused(c)
        }
        return null
    }

    fun step(t: Long): PauseEvent? {
        lastStep = max(lastStep ?: t, t)
        val from = pausedFrom ?: return null
        if (t < from) return null
        goSteps.addLast(t)
        while (goSteps.isNotEmpty() && goSteps.first() < t - AutoPauseRule.GO_STEPS_MS) goSteps.removeFirst()
        return if (goSteps.size >= AutoPauseRule.GO_STEPS) resume(goSteps.first()) else null
    }

    private fun resume(at: Long): PauseEvent.Resumed {
        val from = pausedFrom ?: at
        pausedFrom = null
        slowSince = null
        goSteps.clear()
        return PauseEvent.Resumed(from, max(from, at))
    }

    /** The recording stopped or the switch went off at [t]: the open pause, closed there (null = none was open). */
    fun close(t: Long): Pair<Long, Long>? {
        val from = pausedFrom ?: return null
        pausedFrom = null
        slowSince = null
        goSteps.clear()
        return from to max(from, t)
    }
}

/** Paused spans (epoch ms, from to to: the start counts, the end does not) and a track's numbers without them. */
object PauseMath {
    /** The spans sorted, clipped to [from]..[to], empty ones dropped and overlapping ones merged. */
    fun norm(spans: List<Pair<Long, Long>>, from: Long = Long.MIN_VALUE, to: Long = Long.MAX_VALUE): List<Pair<Long, Long>> {
        val c = spans.map { max(it.first, from) to min(it.second, to) }.filter { it.second > it.first }.sortedBy { it.first }
        val out = ArrayList<Pair<Long, Long>>()
        for (s in c) {
            val l = out.lastOrNull()
            if (l != null && s.first <= l.second) out[out.size - 1] = l.first to max(l.second, s.second) else out += s
        }
        return out
    }

    /** Paused milliseconds inside [from, to). */
    fun overlap(spans: List<Pair<Long, Long>>, from: Long, to: Long): Long {
        if (to <= from) return 0L
        var o = 0L
        for ((a, b) in spans) {
            val x = min(b, to) - max(a, from)
            if (x > 0) o += x
        }
        return o
    }

    fun inside(spans: List<Pair<Long, Long>>, t: Long): Boolean = spans.any { t >= it.first && t < it.second }

    fun total(spans: List<Pair<Long, Long>>): Long = spans.sumOf { max(0L, it.second - it.first) }

    /** The pauses that apply to a track: the stored ones and the open one ([openFrom] to [openTo]) overlapping its span, clipped to it. */
    fun forTrack(stored: List<Pair<Long, Long>>, openFrom: Long?, pts: List<Pt>, openTo: Long = Long.MAX_VALUE): List<Pair<Long, Long>> {
        if (pts.size < 2) return emptyList()
        return norm(if (openFrom != null) stored + (openFrom to openTo) else stored, pts.first().t, pts.last().t)
    }

    /** The pauses of the recording that started at [start], up to [now] (an open one runs to [now]). */
    fun ofRecording(stored: List<Pair<Long, Long>>, openFrom: Long?, start: Long, now: Long): List<Pair<Long, Long>> =
        norm(if (openFrom != null) stored + (openFrom to now) else stored, start, now)

    /** Pauses kept: those inside a recording still on the phone, or after [live] (the recording now). */
    fun keep(spans: List<Pair<Long, Long>>, sessions: List<SessionMeta>, live: Long?): List<Pair<Long, Long>> =
        spans.filter { (a, b) -> (live != null && b > live) || sessions.any { a < it.end && b > it.start } }

    fun line(p: Pair<Long, Long>): String = "${p.first},${p.second}"

    fun parse(line: String): Pair<Long, Long>? {
        val p = line.trim().split(',')
        if (p.size < 2) return null
        val a = p[0].toLongOrNull() ?: return null
        val b = p[1].toLongOrNull() ?: return null
        return if (b > a) a to b else null
    }

    // ---- the track's numbers with its pauses left out ([TrackMath.stats] calls this only when the track has pauses)

    fun stats(base: TrackStats, pts: List<Pt>, a: List<TrackMath.Anchor>, pauses: List<Pair<Long, Long>>): TrackStats {
        if (pts.size < 2) return base
        val sp = norm(pauses, pts.first().t, pts.last().t)
        if (sp.isEmpty()) return base
        var moving = 0L
        for (i in 1 until a.size) {
            val dt = a[i].t - a[i - 1].t
            if (dt <= 20_000) moving += dt - overlap(sp, a[i - 1].t, a[i].t)
        }
        val bpms = pts.filter { it.bpm != null && !inside(sp, it.t) }.map { it.bpm!! }
        val best = best(a, sp)
        return base.copy(
            movingS = moving / 1000,
            avgBpm = bpms.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
            splits = splits(pts, a, sp),
            bestKmS = best?.first,
            bestKmEnd = best?.second,
        )
    }

    /** Average bpm of the points in [from, to) outside the pauses. */
    fun avgBpm(pts: List<Pt>, from: Long, to: Long, sp: List<Pair<Long, Long>>): Int? =
        pts.filter { it.t in from until to && it.bpm != null && !inside(sp, it.t) }.takeIf { it.isNotEmpty() }?.map { it.bpm!! }?.average()?.roundToInt()

    /** When the track passed [metres] (as [TrackMath.splits] finds it). */
    private fun timeAt(a: List<TrackMath.Anchor>, metres: Double, from: Int): Pair<Long, Int>? {
        for (j in max(1, from) until a.size) {
            if (a[j].d >= metres) {
                val p = a[j - 1]
                val q = a[j]
                val f = if (q.d > p.d) (metres - p.d) / (q.d - p.d) else 1.0
                return (p.t + ((q.t - p.t) * f).toLong()) to j
            }
        }
        return null
    }

    /** D2's kilometres, each one's time without the paused seconds in it, its heart average without the paused readings. */
    fun splits(pts: List<Pt>, a: List<TrackMath.Anchor>, sp: List<Pair<Long, Long>>): List<Split> {
        if (a.size < 2) return emptyList()
        val out = ArrayList<Split>()
        var prevT = a.first().t
        var k = 1
        var from = 1
        while (true) {
            val hit = timeAt(a, k * 1000.0, from) ?: break
            out += Split(k, ((hit.first - prevT - overlap(sp, prevT, hit.first)) / 1000.0).roundToLong(), avgBpm(pts, prevT, hit.first, sp))
            prevT = hit.first
            from = hit.second
            k++
        }
        val rest = a.last().d - (k - 1) * 1000.0
        if (rest >= 50) out += Split(k, ((a.last().t - prevT - overlap(sp, prevT, a.last().t)) / 1000.0).roundToLong(), avgBpm(pts, prevT, a.last().t + 1, sp), rest)
        return out
    }

    /** D3's fastest [metres], its time without the paused seconds in it. */
    fun best(a: List<TrackMath.Anchor>, sp: List<Pair<Long, Long>>, metres: Double = 1000.0): Pair<Long, Double>? {
        if (a.isEmpty() || a.last().d < metres) return null
        var bestS = Long.MAX_VALUE
        var at = 0.0
        var i = 0
        for (j in a.indices) {
            val target = a[j].d - metres
            if (target < 0) continue
            while (i + 1 < a.size && a[i + 1].d <= target) i++
            val p = a[i]
            val q = a[min(i + 1, a.size - 1)]
            val f = if (q.d > p.d) ((target - p.d) / (q.d - p.d)).coerceIn(0.0, 1.0) else 0.0
            val startT = p.t + ((q.t - p.t) * f).toLong()
            val s = a[j].t - startT - overlap(sp, startT, a[j].t)
            if (s in 1 until bestS) { bestS = s; at = a[j].d }
        }
        return if (bestS == Long.MAX_VALUE) null else (bestS / 1000.0).roundToLong() to at
    }
}

// ---------------------------------------------------------------- S8 pacing

enum class PacingSplit { TOO_FAST, EVEN, NEGATIVE }

/** One minute of moving time: its real span (paused time skipped), metres, grade (null = no height), its time as if flat
 *  (seconds; 60 when not adjusted) and the heart readings in it (outside pauses). */
data class PaceMinute(val k: Int, val from: Long, val to: Long, val metres: Double, val grade: Double?, val flatS: Double, val bpmSum: Long, val bpmN: Int) {
    /** As run, seconds per km. */
    val pace: Double get() = 60_000.0 / metres
    /** Slope-adjusted (D22), seconds per km. */
    val adjusted: Double get() = flatS * 1000.0 / metres
    val bpm: Int? get() = if (bpmN > 0) (bpmSum.toDouble() / bpmN).roundToInt() else null
}

/**
 * S8 of one route: the kept minutes (of [total] full moving minutes; [stopped] under 30 m left out), [pausedS] paused,
 * [hills] = slope-adjusted; the adjusted paces' [mean] and population [sd] (s per km), [cv] = sd / mean (%), [evenness] =
 * 100 - cv; each half's adjusted pace ([first], [second], s per km), [pct] = how much faster the faster half was (%, whole;
 * + = the first half), [split] its verdict; each half's average heart rate.
 */
data class Pacing(
    val minutes: List<PaceMinute>, val total: Int, val stopped: Int, val pausedS: Long, val hills: Boolean,
    val mean: Double, val sd: Double, val cv: Double, val evenness: Int,
    val first: Double, val second: Double, val pct: Int, val split: PacingSplit,
    val firstBpm: Int?, val secondBpm: Int?,
) {
    /** The heart's drift: the second half's average minus the first's (bpm). */
    val drift: Int? get() = if (firstBpm != null && secondBpm != null) secondBpm - firstBpm else null
}

sealed interface PacingResult {
    data class Ok(val p: Pacing) : PacingResult
    /** Under 1 km or 10 moving minutes: the route's metres and full moving minutes. */
    data class TooShort(val metres: Double, val minutes: Int) : PacingResult
    /** Fewer than 10 minutes left once the stops are out. */
    data class TooFew(val minutes: Int, val stopped: Int) : PacingResult
}

object PacingMath {
    const val MIN_M = 1000.0
    const val MIN_MINUTES = 10
    /** A minute under this distance (0.5 m/s on average, auto-pause's line) is a stop. */
    const val STOP_M = 30.0
    /** The halves within this many per cent are "Even". */
    const val EVEN_PCT = 5

    /** Distance along the counted points at real time [t] (interpolated; 0 before the first, the total after the last). */
    fun distAt(a: List<TrackMath.Anchor>, t: Long): Double {
        if (a.isEmpty()) return 0.0
        if (t <= a.first().t) return a.first().d
        if (t >= a.last().t) return a.last().d
        var lo = 0
        var hi = a.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (a[mid].t <= t) lo = mid else hi = mid }
        val p = a[lo]
        val q = a[hi]
        return if (q.t > p.t) p.d + (q.d - p.d) * (t - p.t) / (q.t - p.t) else q.d
    }

    /** C-44: the barometer's own wobble (about 0.1 hPa = 1 m) ignored. */
    const val BARO_PLAY_M = 1.0
    /** C-44: a GPS height move under C-17's dead band (after the 30 s median) is wander, not a hill. */
    const val GPS_DEAD_M = TrackMath.CLIMB_DEAD_M

    /**
     * Height along the route by time for the grades (critic C-44): the phone's barometer when it covers most of the route
     * ([hpa], epoch ms to hPa, RecBaro's log: a 30 s median through a 1 m dead band), else GPS height (a 30 s median as
     * C-17's climb, then only its turns of [GPS_DEAD_M] or more, joined by straight lines), so a flat route's GPS wobble is no
     * slope; null with too few heights (the grades are then 0: plain paces).
     */
    fun heights(pts: List<Pt>, hpa: List<Pair<Long, Float>> = emptyList()): List<Pair<Long, Double>>? {
        if (hpa.isNotEmpty() && Height.baroCovers(pts, hpa)) {
            val p = hpa.sortedBy { it.first }
            val ts = LongArray(p.size) { p[it].first }
            val out = ArrayList<Pair<Long, Double>>()
            for (q in pts) {
                var i = java.util.Arrays.binarySearch(ts, q.t)
                if (i < 0) i = -i - 1
                val near = listOfNotNull(p.getOrNull(i), p.getOrNull(i - 1)).minByOrNull { abs(it.first - q.t) } ?: continue
                if (abs(near.first - q.t) <= 30_000) out += q.t to Height.baro(near.second)
            }
            if (out.size >= 2) return play(median(out), BARO_PLAY_M)
        }
        val al = pts.filter { it.alt != null && it.acc <= TrackMath.MAX_ACC }
        if (al.size < 5) return null
        return turns(median(al.map { it.t to it.alt!! }), GPS_DEAD_M)
    }

    /** A running median over [windowMs] around each point (C-17's climb uses the same). */
    fun median(h: List<Pair<Long, Double>>, windowMs: Long = 30_000L): List<Pair<Long, Double>> {
        val out = ArrayList<Pair<Long, Double>>(h.size)
        var lo = 0
        var hi = 0
        for (i in h.indices) {
            while (h[lo].first < h[i].first - windowMs / 2) lo++
            if (hi < i) hi = i
            while (hi + 1 < h.size && h[hi + 1].first <= h[i].first + windowMs / 2) hi++
            val w = DoubleArray(hi - lo + 1) { h[lo + it].second }.also { it.sort() }
            out += h[i].first to w[w.size / 2]
        }
        return out
    }

    /**
     * Hills only: the points where the height turned by [d] metres or more (a foot, a top), where it reached their level and
     * where it left it (within a quarter of [d]), joined by straight lines; before the first and after the last the height
     * stands still. GPS wander that never moves [d] from its last turn gives one flat line (grade 0); a real hill keeps its
     * rise from its foot to its top, and the flat stretches around it stay flat.
     */
    fun turns(h: List<Pair<Long, Double>>, d: Double): List<Pair<Long, Double>> {
        if (h.size < 2) return h
        val piv = ArrayList<Int>()
        // a turn at [e], seen at [i] (or the route's end): the first point at its level since the last turn, the turn, then
        // the last point still at its level (where the next hill starts)
        fun turn(e: Int, i: Int) {
            val from = (piv.lastOrNull() ?: -1) + 1
            for (j in from until e) if (abs(h[j].second - h[e].second) <= d / 4) { piv += j; break }
            piv += e
            for (j in i - 1 downTo e + 1) if (abs(h[j].second - h[e].second) <= d / 4) { piv += j; break }
        }
        var lo = 0
        var hi = 0
        var dir = 0
        var ext = 0
        for (i in 1 until h.size) {
            val v = h[i].second
            when (dir) {
                0 -> {
                    if (v < h[lo].second) lo = i
                    if (v > h[hi].second) hi = i
                    if (v - h[lo].second >= d) { turn(lo, i); dir = 1; ext = i } else if (h[hi].second - v >= d) { turn(hi, i); dir = -1; ext = i }
                }
                1 -> if (v >= h[ext].second) ext = i else if (h[ext].second - v >= d) { turn(ext, i); dir = -1; ext = i }
                else -> if (v <= h[ext].second) ext = i else if (v - h[ext].second >= d) { turn(ext, i); dir = 1; ext = i }
            }
        }
        if (dir == 0) return listOf(h.first(), h.last().first to h.first().second)
        turn(ext, h.size) // the last hill's top (or foot): reached, then held to the end
        val out = ArrayList<Pair<Long, Double>>()
        if (piv.first() > 0) out += h.first().first to h[piv.first()].second
        for (p in piv) out += h[p]
        if (piv.last() < h.size - 1) out += h.last().first to h[piv.last()].second
        return out
    }

    /** A dead band: the height stands still until it leaves [d] metres either side of where it stands, then follows. */
    fun play(h: List<Pair<Long, Double>>, d: Double): List<Pair<Long, Double>> {
        if (h.isEmpty()) return h
        var ref = h[0].second
        return h.map { (t, v) ->
            if (v > ref + d) ref = v - d else if (v < ref - d) ref = v + d
            t to ref
        }
    }

    fun heightAt(h: List<Pair<Long, Double>>, t: Long): Double {
        if (t <= h.first().first) return h.first().second
        if (t >= h.last().first) return h.last().second
        var lo = 0
        var hi = h.size - 1
        while (hi - lo > 1) { val mid = (lo + hi) / 2; if (h[mid].first <= t) lo = mid else hi = mid }
        val (ta, ha) = h[lo]
        val (tb, hb) = h[hi]
        return if (tb > ta) ha + (hb - ha) * (t - ta) / (tb - ta) else hb
    }

    /** The real time at [movingMs] of moving time after [t0], the paused spans [sp] (sorted, merged) skipped. */
    fun realAt(t0: Long, sp: List<Pair<Long, Long>>, movingMs: Long): Long {
        var r = t0 + movingMs
        for ((f, to) in sp) { if (f <= r) r += to - f else break }
        return r
    }

    /**
     * S8 of a route; [pauses] = its paused spans; [hills] false = no slope adjustment (the plain paces); [hpa] = the phone's
     * barometer over the route (RecBaro), used for the grades when it covers most of it (C-44).
     */
    fun of(pts: List<Pt>, pauses: List<Pair<Long, Long>> = emptyList(), hills: Boolean = true, hpa: List<Pair<Long, Float>> = emptyList()): PacingResult {
        val a = TrackMath.anchors(pts)
        if (a.size < 2) return PacingResult.TooShort(0.0, 0)
        val t0 = a.first().t
        val t1 = a.last().t
        val sp = PauseMath.norm(pauses, t0, t1)
        val n = (((t1 - t0) - PauseMath.overlap(sp, t0, t1)) / 60_000L).toInt()
        if (a.last().d < MIN_M || n < MIN_MINUTES) return PacingResult.TooShort(a.last().d, n)
        val h = if (hills) heights(pts, hpa) else null
        val hr = pts.filter { it.bpm != null && !PauseMath.inside(sp, it.t) }.sortedBy { it.t }
        // distance by moving time, so a gap between counted points that spans a pause adds nothing inside the pause
        val mt = LongArray(a.size) { a[it].t - t0 - PauseMath.overlap(sp, t0, a[it].t) }
        fun distMoving(ms: Long): Double {
            if (ms <= mt[0]) return a[0].d
            if (ms >= mt[a.size - 1]) return a.last().d
            var lo = 0
            var hi = a.size - 1
            while (hi - lo > 1) { val mid = (lo + hi) / 2; if (mt[mid] <= ms) lo = mid else hi = mid }
            return if (mt[hi] > mt[lo]) a[lo].d + (a[hi].d - a[lo].d) * (ms - mt[lo]) / (mt[hi] - mt[lo]) else a[hi].d
        }
        val minutes = ArrayList<PaceMinute>()
        var stopped = 0
        var j = 0
        for (k in 0 until n) {
            val from = realAt(t0, sp, k * 60_000L)
            val to = realAt(t0, sp, (k + 1) * 60_000L)
            val m = distMoving((k + 1) * 60_000L) - distMoving(k * 60_000L)
            while (j < hr.size && hr[j].t < from) j++
            var sum = 0L
            var cnt = 0
            var q = j
            while (q < hr.size && hr[q].t < to) { sum += hr[q].bpm!!; cnt++; q++ }
            if (m < STOP_M) { stopped++; continue }
            val g = h?.let { (heightAt(it, to) - heightAt(it, from)) / m }
            val flat = if (g == null) 60.0 else 60.0 * Height.cost(0.0) / Height.cost(g)
            minutes += PaceMinute(k, from, to, m, g, flat, sum, cnt)
        }
        if (minutes.size < MIN_MINUTES) return PacingResult.TooFew(minutes.size, stopped)
        val half = n / 2
        val firstM = minutes.filter { it.k < half }
        val secondM = minutes.filter { it.k >= n - half }
        if (firstM.isEmpty() || secondM.isEmpty()) return PacingResult.TooFew(minutes.size, stopped)
        fun paceOf(ms: List<PaceMinute>) = ms.sumOf { it.flatS } * 1000.0 / ms.sumOf { it.metres }
        fun bpmOf(ms: List<PaceMinute>): Int? = ms.sumOf { it.bpmN }.takeIf { it > 0 }?.let { c -> (ms.sumOf { it.bpmSum }.toDouble() / c).roundToInt() }
        val p1 = paceOf(firstM)
        val p2 = paceOf(secondM)
        // the faster half's speed over the slower's, minus 1: + = the first half was faster
        val pct = if (p1 <= p2) ((p2 / p1 - 1) * 100).roundToInt() else -((p1 / p2 - 1) * 100).roundToInt()
        val split = when {
            pct >= EVEN_PCT -> PacingSplit.TOO_FAST
            pct <= -EVEN_PCT -> PacingSplit.NEGATIVE
            else -> PacingSplit.EVEN
        }
        val paces = minutes.map { it.adjusted }
        val mean = paces.average()
        val sd = sqrt(paces.sumOf { (it - mean) * (it - mean) } / paces.size)
        val cv = if (mean > 0) sd / mean * 100 else 0.0
        return PacingResult.Ok(Pacing(
            minutes, n, stopped, PauseMath.total(sp) / 1000, h != null, mean, sd, cv, (100 - cv).roundToInt().coerceIn(0, 100),
            p1, p2, pct, split, bpmOf(firstM), bpmOf(secondM),
        ))
    }

    /** "Started 9 % too fast", "Even: the halves within 5 %", "Faster second half, by 6 %". */
    fun verdict(p: Pacing): String = when (p.split) {
        PacingSplit.TOO_FAST -> "Started ${Fmt.pct(p.pct)} too fast"
        PacingSplit.NEGATIVE -> "Faster second half, by ${Fmt.pct(-p.pct)}"
        PacingSplit.EVEN -> "Even: the halves within ${Fmt.pct(EVEN_PCT)}"
    }
}

// ---------------------------------------------------------------- S13 photo pins

/**
 * One photo pinned to a recording ([session] = its start): the photo's link ([uri], from the system photo picker), when it
 * was [taken], the route point it pins to ([at], its position, [metres] along the route) and the band's heart rate then.
 */
data class PhotoPin(
    val session: Long, val taken: Long, val at: Long, val lat: Double, val lon: Double, val metres: Double, val bpm: Int?, val uri: String,
) {
    /** The link goes last, so a comma in it stays whole. */
    fun line(): String = String.format(Locale.US, "%d,%d,%d,%.6f,%.6f,%.1f,%s,%s", session, taken, at, lat, lon, metres, bpm?.toString() ?: "", uri)

    companion object {
        fun parse(line: String): PhotoPin? {
            val p = line.trim().split(',', limit = 8)
            if (p.size < 8 || p[7].isBlank()) return null
            return try {
                PhotoPin(p[0].toLong(), p[1].toLong(), p[2].toLong(), p[3].toDouble(), p[4].toDouble(), p[5].toDouble(), p[6].toIntOrNull(), p[7])
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

sealed interface PinTry {
    data class Pinned(val pin: PhotoPin) : PinTry
    /** Taken before the route's first point or after its last. */
    data object Outside : PinTry
    /** No time it was taken (neither the picker nor the photo's EXIF has one). */
    data object NoTime : PinTry
}

object PinMath {
    /** Photos picked at once. */
    const val MAX_PICK = 30
    /** A point with no heart rate takes the nearest reading within this. */
    const val BPM_NEAR_MS = 10_000L

    /** The index of the point nearest in time to [t] (a tie goes to the earlier); null when [t] is outside the route's span. */
    fun nearest(pts: List<Pt>, t: Long): Int? {
        if (pts.isEmpty() || t < pts.first().t || t > pts.last().t) return null
        var lo = 0
        var hi = pts.size - 1
        while (lo < hi) { val mid = (lo + hi) / 2; if (pts[mid].t < t) lo = mid + 1 else hi = mid }
        return if (lo > 0 && t - pts[lo - 1].t <= pts[lo].t - t) lo - 1 else lo
    }

    /** The heart rate at point [i]: its own, else the nearest reading within [BPM_NEAR_MS]; null = none. */
    fun bpmNear(pts: List<Pt>, i: Int): Int? {
        pts[i].bpm?.let { return it }
        var best: Pt? = null
        var j = i - 1
        while (j >= 0 && pts[i].t - pts[j].t <= BPM_NEAR_MS) { if (pts[j].bpm != null) { best = pts[j]; break }; j-- }
        var k = i + 1
        while (k < pts.size && pts[k].t - pts[i].t <= BPM_NEAR_MS) {
            if (pts[k].bpm != null) { val b = best; if (b == null || pts[k].t - pts[i].t < pts[i].t - b.t) best = pts[k]; break }
            k++
        }
        return best?.bpm
    }

    /** A photo taken at [taken] pinned to the recording [session]'s points [pts]. */
    fun pin(session: Long, uri: String, taken: Long?, pts: List<Pt>, a: List<TrackMath.Anchor> = TrackMath.anchors(pts)): PinTry {
        if (taken == null || taken <= 0) return PinTry.NoTime
        val i = nearest(pts, taken) ?: return PinTry.Outside
        val p = pts[i]
        return PinTry.Pinned(PhotoPin(session, taken, p.t, p.lat, p.lon, PacingMath.distAt(a, p.t), bpmNear(pts, i), uri))
    }

    private val EXIF: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)

    /** EXIF DateTimeOriginal ("2026:12:06 18:14:05") as epoch ms: in its own offset (OffsetTimeOriginal, "+01:00") when the
     *  photo has one, else in [zone] (the phone's time zone); null when missing or not a date. */
    fun exifTime(dateTime: String?, offset: String?, zone: ZoneId): Long? {
        val d = dateTime?.trim()?.takeIf { it.length >= 19 } ?: return null
        val local = try { LocalDateTime.parse(d.substring(0, 19), EXIF) } catch (_: Exception) { return null }
        val off = offset?.trim()?.takeIf { it.isNotEmpty() }?.let { o -> try { ZoneOffset.of(o) } catch (_: Exception) { null } }
        return (if (off != null) local.atOffset(off).toInstant() else local.atZone(zone).toInstant()).toEpochMilli()
    }

    /** [new] added; a photo pinned again to the same recording replaces its old pin. */
    fun add(pins: List<PhotoPin>, new: List<PhotoPin>): List<PhotoPin> {
        val keys = new.map { it.session to it.uri }.toSet()
        return (pins.filter { (it.session to it.uri) !in keys } + new).sortedWith(compareBy({ it.session }, { it.at }))
    }

    /** The pins on the route [pts] shows (their point inside its span), in the order they were taken there. */
    fun ofRoute(pins: List<PhotoPin>, pts: List<Pt>): List<PhotoPin> {
        if (pts.size < 2) return emptyList()
        val a = pts.first().t
        val b = pts.last().t
        return pins.filter { it.at in a..b }.distinctBy { it.uri }.sortedWith(compareBy({ it.at }, { it.taken }))
    }

    /** What a pick did: "2 photos pinned. 1 was taken outside this route: not pinned." */
    fun note(pinned: Int, outside: Int, noTime: Int): String = listOfNotNull(
        when (pinned) { 0 -> "No photo pinned."; 1 -> "1 photo pinned."; else -> "$pinned photos pinned." },
        outside.takeIf { it > 0 }?.let { if (it == 1) "1 was taken outside this route: not pinned." else "$it were taken outside this route: not pinned." },
        noTime.takeIf { it > 0 }?.let { if (it == 1) "1 has no time taken in it: not pinned." else "$it have no time taken in them: not pinned." },
    ).joinToString(" ")
}

// ---------------------------------------------------------------- the part's state

data class OutingUi(
    val ready: Boolean = false,
    /** S12: the open pause's start (epoch ms; null = moving or not recording). */
    val pausedFrom: Long? = null,
    /** S12: every kept pause (sorted, merged). */
    val pauses: List<Pair<Long, Long>> = emptyList(),
    /** Whether this phone has a step sensor (null = not known yet). */
    val stepSensor: Boolean? = null,
    /** S13: every photo pin. */
    val pins: List<PhotoPin> = emptyList(),
    /** S13: photos being pinned now. */
    val pinning: Int = 0,
    /** S13: what the last pick did. */
    val pinNote: String? = null,
    /** S13: pinned photos that could not be read (deleted, or the access ended): "photo not available: pick it again". */
    val gone: Set<String> = emptySet(),
)

sealed interface OutingCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/outing: drop this part's live state. */
    data object Cleared : OutingCmd
    /** S13: photos picked in the system photo picker, for the recording that started at [session]. */
    data class Pick(val session: Long, val uris: List<String>) : OutingCmd
    data class Unpin(val session: Long, val uri: String) : OutingCmd
    /** S13: a pinned photo could not be read. */
    data class Gone(val uri: String) : OutingCmd
    data object HideNote : OutingCmd
}

object OutingText {
    const val PRIVACY = "Recorded routes (4.12): auto-pause keeps the start and end time of each pause it finds in the app's " +
        "private storage (filesDir/outing/pauses.csv), worked out from the GPS fixes and phone steps the recording already reads; " +
        "a pause stays while its recording is on the phone. Photo pins keep, for each photo you pick, only the link Android's " +
        "photo picker gives (with the read access Android grants), the time it was taken, the route point it was pinned to (time, " +
        "position, distance along) and the band's heart rate then (filesDir/outing/pins.csv), until you remove the pin or use Delete all " +
        "history. The photos themselves stay in your gallery: Air Live never copies, uploads or changes them, shows them only " +
        "as small pictures made on the phone, and asks for no camera or media permission (the camera button opens your own " +
        "camera app; you choose photos in Android's photo picker). The pacing is worked out on the phone each time a route is " +
        "shown and is not kept. Record by itself (4.15.2) keeps one line in the app's private preferences: the start of a " +
        "recording running that started by itself, when activity recognition last saw you move or stop, whether you stopped " +
        "the last one, and the start times of the ones it kept and of the short ones it left out (2 days). Nothing of it leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Auto-pause stops the route's clock" to "a recording tool: it leaves stops out of pace and averages",
        "Air Live records a walk, run or ride by itself" to "a recording tool: it starts and stops route recordings",
        "Photos you took on an outing, pinned" to "photos pinned to a route by the time each was taken, not a number",
    )
    val NUMS: List<Num> = listOf(
        Num("pacing", Src.WORKED, listOf("How evenly you paced this route"),
            "Not a measure of fitness or of how hard you went: only how much your pace changed from one minute to the next.",
            "GPS speed wanders on bends, under trees and between buildings, and GPS height makes the slope adjustment rough on short climbs.",
            keys = listOf("Pacing", "Pacing so far")),
    )
}

// ---------------------------------------------------------------- the part

/** S12 auto-pause on each fix and step of a recording; S13's picks and pins (files and photos: OutingAndroid.kt). */
object OutingPart : OutPart {
    /** Every stored pause (sorted, merged), the open one's start and the last fix seen: read by [TrackMath.pausesOf] on any thread. */
    @Volatile private var stored: List<Pair<Long, Long>> = emptyList()
    @Volatile private var openFrom: Long? = null
    @Volatile private var lastFix = 0L
    private var machine = AutoPause()
    /** The recording the machine follows (its start); null = none. */
    private var rec: Long? = null

    override fun init(app: Context) {
        stored = OutingStore.init(app)
        TrackMath.pausesOf = { pts -> pausesFor(pts) }
        val all = stored
        Out.set { it.copy(outing = it.outing.copy(pauses = all)) }
    }

    /** The pauses on a track (none while auto-pause is off); an open pause runs to the last fix. */
    fun pausesFor(pts: List<Pt>): List<Pair<Long, Long>> =
        if (!AutoPauseRule.on(Out.state)) emptyList() else PauseMath.forTrack(stored, openFrom, pts, lastFix + 1)

    override fun onFix(p: Pt) {
        sync(Out.ui())
        if (!AutoPauseRule.on(Out.state)) return
        lastFix = max(lastFix, p.t)
        handle(machine.fix(p))
    }

    override fun onStep(now: Long) {
        if (rec == null || !AutoPauseRule.on(Out.state)) return
        handle(machine.step(now))
    }

    override fun onSecond(now: Long, s: UiState) {
        sync(s, now)
    }

    /** A recording began or ended: the ended one's open pause closes at its last fix, pauses of recordings no longer kept go. */
    private fun sync(s: UiState, now: Long = System.currentTimeMillis()) {
        val r = if (s.recording) s.trackStart else null
        if (r == rec) return
        if (rec != null) {
            closeOpen(if (lastFix > 0) lastFix else now)
            if (s.sessions.isNotEmpty()) {
                val kept = PauseMath.keep(stored, s.sessions, r)
                if (kept != stored) { stored = kept; publish() }
            }
        }
        machine = AutoPause()
        lastFix = 0L
        rec = r
    }

    private fun handle(e: PauseEvent?) {
        when (e) {
            null -> {}
            is PauseEvent.Paused -> {
                openFrom = e.from
                Out.set { it.copy(outing = it.outing.copy(pausedFrom = e.from)) }
            }
            is PauseEvent.Resumed -> {
                openFrom = null
                stored = PauseMath.norm(stored + (e.from to e.to))
                publish()
            }
        }
    }

    private fun closeOpen(t: Long) {
        val span = machine.close(t)
        openFrom = null
        if (span != null) stored = PauseMath.norm(stored + span)
        publish()
    }

    private fun publish() {
        val all = stored
        val open = openFrom
        Out.set { it.copy(outing = it.outing.copy(pausedFrom = open, pauses = all)) }
        OutingStore.savePauses(all)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Pref && c.key == AutoPauseRule.KEY && c.value == "0") {
            // switched off: an open pause ends now and nothing more is found until it is on again
            if (machine.pausedFrom != null) closeOpen(if (lastFix > 0) lastFix else System.currentTimeMillis())
            machine = AutoPause()
            return
        }
        if (c !is OutCmd.Outing) return
        when (val x = c.c) {
            OutingCmd.Cleared -> {
                OutingStore.cleared()
                stored = emptyList()
                openFrom = null
                machine = AutoPause()
                Out.set { it.copy(outing = OutingUi(ready = true, stepSensor = it.outing.stepSensor)) }
            }
            is OutingCmd.Pick -> OutingStore.pick(x.session, x.uris)
            is OutingCmd.Unpin -> OutingStore.unpin(x.session, x.uri)
            is OutingCmd.Gone -> Out.set { it.copy(outing = it.outing.copy(gone = it.outing.gone + x.uri)) }
            OutingCmd.HideNote -> Out.set { it.copy(outing = it.outing.copy(pinNote = null)) }
        }
    }
}
