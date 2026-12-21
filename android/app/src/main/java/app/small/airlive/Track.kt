package app.small.airlive

import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Air Live 3.0: D1-D4 and D10, the phone's GPS track with the band's live heart rate on every point. Tracks are kept in
 * the app's private storage only (never uploaded, never in a backup); this file is the pure maths, tested off the phone.
 */

/** One GPS fix while recording. t = epoch ms, acc = accuracy (m), alt = metres, spd = m/s, bpm = the band's live heart rate then. */
data class Pt(
    val t: Long, val lat: Double, val lon: Double, val acc: Float = 5f, val alt: Double? = null, val spd: Float? = null, val bpm: Int? = null,
) {
    fun line(): String = String.format(Locale.US, "%d,%.6f,%.6f,%.1f,%s,%s,%s", t, lat, lon, acc, alt?.let { String.format(Locale.US, "%.1f", it) } ?: "",
        spd?.let { String.format(Locale.US, "%.2f", it) } ?: "", bpm?.toString() ?: "")

    companion object {
        fun parse(line: String): Pt? {
            val p = line.trim().split(',')
            if (p.size < 7) return null
            return try {
                Pt(p[0].toLong(), p[1].toDouble(), p[2].toDouble(), p[3].toFloat(), p[4].toDoubleOrNull(), p[5].toFloatOrNull(), p[6].toIntOrNull())
            } catch (_: NumberFormatException) {
                null
            }
        }
    }
}

/** A saved recording: its file in the app's private tracks folder and what the list shows. */
data class SessionMeta(val start: Long, val end: Long, val metres: Double, val points: Int) {
    val file: String get() = "$start.csv"
    fun line() = String.format(Locale.US, "%d,%d,%.0f,%d", start, end, metres, points)

    companion object {
        fun parse(line: String): SessionMeta? {
            val p = line.trim().split(',')
            if (p.size < 4) return null
            return try { SessionMeta(p[0].toLong(), p[1].toLong(), p[2].toDouble(), p[3].toInt()) } catch (_: NumberFormatException) { null }
        }
    }
}

/** D2: one kilometre (the last one may be partial). */
data class Split(val km: Int, val secs: Long, val avgBpm: Int?, val metres: Double = 1000.0) {
    val partial: Boolean get() = metres < 999.0
    /** Seconds per km. */
    val pace: Double get() = secs * 1000.0 / metres.coerceAtLeast(1.0)
}

/** D3: one ~100 m stretch: its grade (%) and the average heart rate on it. */
data class SlopePoint(val grade: Double, val bpm: Int)

data class TrackStats(
    val distanceM: Double,
    val elapsedS: Long,
    val movingS: Long,
    val climbM: Double,
    val speedMps: Double?,
    val avgBpm: Int?,
    val maxBpm: Int?,
    val splits: List<Split>,
    /** D3: fastest 1 km anywhere on the track (seconds) and the km mark where it ended. */
    val bestKmS: Long?,
    val bestKmEnd: Double?,
    val slope: List<SlopePoint>,
    /** D3: bpm per 1 % of grade (least squares over [slope]); null with too few stretches. */
    val bpmPerGrade: Double?,
    val beats: Double,
    val mPerBeat: Double?,
    /** C-17: true = climb from GPS height alone (smoothed, 10 m dead band): shown as "about". */
    val climbApprox: Boolean = true,
)

object TrackMath {
    /** Fixes less accurate than this are drawn but never counted. */
    const val MAX_ACC = 25f
    private const val R = 6_371_000.0

    fun dist(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val dLat = Math.toRadians(bLat - aLat)
        val dLon = Math.toRadians(bLon - aLon)
        val h = sin(dLat / 2).let { it * it } + cos(Math.toRadians(aLat)) * cos(Math.toRadians(bLat)) * sin(dLon / 2).let { it * it }
        return 2 * R * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    fun dist(a: Pt, b: Pt) = dist(a.lat, a.lon, b.lat, b.lon)

    /** A counted point: t, distance so far along the track, altitude, index in the track. */
    data class Anchor(val i: Int, val t: Long, val d: Double, val alt: Double?)

    /**
     * Critic C-28 (round 2): a fix that would mean moving faster than this from the last counted fix is a GPS glitch (one
     * fix far off that still claims good accuracy) and is never counted, unless the GPS itself measured that speed.
     */
    const val MAX_MPS = 12.0

    /** True when [p] is a glitch against the last counted fix [l]: over [maxMps] between them while its own speed is not. */
    fun glitch(l: Pt, p: Pt, step: Double, maxMps: Double = MAX_MPS): Boolean {
        val dt = (p.t - l.t) / 1000.0
        val fast = dt <= 0 || step / dt > maxMps
        return fast && (p.spd == null || p.spd < maxMps)
    }

    /**
     * The distance walk: GPS jitters a few metres while standing, so a fix counts only once it is far enough from the last
     * counted one (4 m, or 80 % of its accuracy if worse). A straight walk at 1 fix a second counts every few seconds.
     * C-28: a fix faster than [MAX_MPS] from the last counted one is a glitch and is left out ([glitch]).
     */
    fun anchors(pts: List<Pt>): List<Anchor> {
        val out = ArrayList<Anchor>()
        var last: Pt? = null
        var d = 0.0
        pts.forEachIndexed { i, p ->
            if (p.acc > MAX_ACC) return@forEachIndexed
            val l = last
            if (l == null) {
                out += Anchor(i, p.t, 0.0, p.alt); last = p
            } else {
                val step = dist(l, p)
                if (step >= max(4.0, 0.8 * p.acc) && !glitch(l, p, step)) {
                    d += step
                    out += Anchor(i, p.t, d, p.alt)
                    last = p
                }
            }
        }
        return out
    }

    /** Average bpm of the points in [from, to) (epoch ms). */
    fun avgBpm(pts: List<Pt>, from: Long, to: Long): Int? =
        pts.filter { it.t in from until to && it.bpm != null }.takeIf { it.isNotEmpty() }?.map { it.bpm!! }?.average()?.roundToInt()

    /** Time (epoch ms) at which the track passed [metres], by interpolating between counted points. */
    private fun timeAt(a: List<Anchor>, metres: Double, from: Int = 1): Pair<Long, Int>? {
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

    fun splits(pts: List<Pt>, a: List<Anchor> = anchors(pts)): List<Split> {
        if (a.size < 2) return emptyList()
        val out = ArrayList<Split>()
        var prevT = a.first().t
        var k = 1
        var from = 1
        while (true) {
            val hit = timeAt(a, k * 1000.0, from) ?: break
            out += Split(k, ((hit.first - prevT) / 1000.0).roundToLong(), avgBpm(pts, prevT, hit.first))
            prevT = hit.first
            from = hit.second
            k++
        }
        val rest = a.last().d - (k - 1) * 1000.0
        if (rest >= 50) out += Split(k, ((a.last().t - prevT) / 1000.0).roundToLong(), avgBpm(pts, prevT, a.last().t + 1), rest)
        return out
    }

    /** D3: the fastest [metres] anywhere on the track: seconds and the distance mark where it ended. */
    fun best(a: List<Anchor>, metres: Double = 1000.0): Pair<Long, Double>? {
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
            val s = a[j].t - startT
            if (s in 1 until bestS) { bestS = s; at = a[j].d }
        }
        return if (bestS == Long.MAX_VALUE) null else (bestS / 1000.0).roundToLong() to at
    }

    /** C-17: GPS height wanders 5-15 m: the dead band for GPS-only climb, after a 30 s median. */
    const val CLIMB_DEAD_M = 10.0

    /**
     * C-17 (critic round 1): metres climbed and whether it is approximate. With the barometer's readings ([hpa], epoch ms
     * to hPa) over most of the route: their changes (Height.profile), 3 m dead band. Otherwise GPS height, a 30 s median
     * and a 10 m dead band, flagged approximate.
     */
    fun climbOf(pts: List<Pt>, hpa: List<Pair<Long, Float>>): Pair<Double, Boolean> {
        if (hpa.isNotEmpty() && Height.baroCovers(pts, hpa)) return Height.climb(Height.profile(pts, hpa)) to false
        return gpsClimb(pts) to true
    }

    fun gpsClimb(pts: List<Pt>, windowMs: Long = 30_000L, dead: Double = CLIMB_DEAD_M): Double {
        val al = pts.filter { it.alt != null && it.acc <= MAX_ACC }
        if (al.size < 2) return 0.0
        val med = DoubleArray(al.size)
        var lo = 0
        var hi = 0
        for (i in al.indices) {
            while (al[lo].t < al[i].t - windowMs / 2) lo++
            if (hi < i) hi = i
            while (hi + 1 < al.size && al[hi + 1].t <= al[i].t + windowMs / 2) hi++
            val w = DoubleArray(hi - lo + 1) { al[lo + it].alt!! }.also { it.sort() }
            med[i] = w[w.size / 2]
        }
        // a climb starts once the height is [dead] over the last low, then counts every metre up to its top; a drop of
        // [dead] from the top ends it (smaller wobbles on the way add nothing)
        var ref = med[0]
        var up = 0.0
        var climbing = false
        for (h in med) {
            if (h > ref) {
                if (climbing || h - ref >= dead) { up += h - ref; ref = h; climbing = true }
            } else if (h < ref) {
                if (!climbing) ref = h else if (ref - h >= dead) { climbing = false; ref = h }
            }
        }
        return up
    }

    /** Climb with a 3 m dead band on the counted points' height (before C-17; kept for its old callers). */
    fun climb(a: List<Anchor>): Double {
        var ref: Double? = null
        var up = 0.0
        for (x in a) {
            val alt = x.alt ?: continue
            val r = ref
            if (r == null) ref = alt
            else if (alt - r >= 3) { up += alt - r; ref = alt }
            else if (r - alt >= 3) ref = alt
        }
        return up
    }

    /** D3: grade and average heart rate over stretches of about [seg] metres (altitude smoothed over 5 counted points). */
    fun slope(pts: List<Pt>, a: List<Anchor>, seg: Double = 100.0): List<SlopePoint> {
        if (a.size < 3) return emptyList()
        val alts = a.indices.map { i ->
            val near = (max(0, i - 2)..min(a.size - 1, i + 2)).mapNotNull { a[it].alt }
            if (near.isEmpty()) null else near.average()
        }
        val out = ArrayList<SlopePoint>()
        var s = 0
        for (e in 1 until a.size) {
            if (a[e].d - a[s].d < seg) continue
            val h0 = alts[s]
            val h1 = alts[e]
            val bpm = avgBpm(pts, a[s].t, a[e].t)
            if (h0 != null && h1 != null && bpm != null) out += SlopePoint((h1 - h0) / (a[e].d - a[s].d) * 100, bpm)
            s = e
        }
        return out
    }

    /** Least-squares bpm per 1 % grade; null with fewer than 4 stretches or no spread in grade. */
    fun fit(sp: List<SlopePoint>): Double? {
        if (sp.size < 4) return null
        val mx = sp.map { it.grade }.average()
        val my = sp.map { it.bpm.toDouble() }.average()
        val sxx = sp.sumOf { (it.grade - mx) * (it.grade - mx) }
        if (sxx < 1e-6) return null
        return sp.sumOf { (it.grade - mx) * (it.bpm - my) } / sxx
    }

    /** Heartbeats over the track: bpm / 60 for each second between fixes (gaps over 5 s count 5 s). */
    fun beats(pts: List<Pt>): Double {
        var b = 0.0
        for (i in 1 until pts.size) {
            val bpm = pts[i].bpm ?: continue
            val dt = ((pts[i].t - pts[i - 1].t) / 1000.0).coerceIn(0.0, 5.0)
            b += bpm / 60.0 * dt
        }
        return b
    }

    /**
     * Critic C-4: the distance covered while the band gave a heart rate (the same seconds [beats] counts, gaps capped at
     * 5 s the same way) and the share of the track's time those seconds cover. Metres per beat divides this distance, so
     * a band that drops out for part of a run cannot inflate it.
     */
    fun heartDistance(pts: List<Pt>, a: List<Anchor> = anchors(pts)): Pair<Double, Double> {
        if (pts.size < 2 || a.isEmpty()) return 0.0 to 0.0
        var d = 0.0
        var withHr = 0.0
        var all = 0.0
        for (i in 1 until pts.size) {
            val raw = (pts[i].t - pts[i - 1].t) / 1000.0
            if (raw <= 0) continue
            val dt = raw.coerceAtMost(5.0)
            all += dt
            if (pts[i].bpm == null) continue
            withHr += dt
            d += (dAt(a, pts[i].t) - dAt(a, pts[i - 1].t)) * (dt / raw)
        }
        return d to (if (all > 0) withHr / all else 0.0)
    }

    /** The track's distance at time [t], between the counted points (before the first: 0; after the last: the whole). */
    private fun dAt(a: List<Anchor>, t: Long): Double {
        if (t <= a.first().t) return a.first().d
        if (t >= a.last().t) return a.last().d
        var lo = 0
        var hi = a.size - 1
        while (hi - lo > 1) { val m = (lo + hi) / 2; if (a[m].t <= t) lo = m else hi = m }
        val p = a[lo]
        val q = a[hi]
        return if (q.t > p.t) p.d + (q.d - p.d) * (t - p.t) / (q.t - p.t) else p.d
    }

    /** Critic C-4: metres per beat needs the band's heart rate over 90 % of the track's time. */
    const val PER_BEAT_COVER = 0.9

    /** 4.12 S12: the paused spans (epoch ms, from to to) that apply to a track: auto-pause's, set by [OutingPart] at start
     *  (stored per recording); none by default, so the maths and its tests stay as they were without it. */
    @Volatile var pausesOf: (List<Pt>) -> List<Pair<Long, Long>> = { emptyList() }

    /** [pauses]: 4.12 S12 auto-pause spans (time inside them is not moving time and leaves pace and averages alone). */
    fun stats(pts: List<Pt>, pauses: List<Pair<Long, Long>> = pausesOf(pts), hpa: List<Pair<Long, Float>> = emptyList()): TrackStats {
        val a = anchors(pts)
        val (climbM, climbApprox) = climbOf(pts, hpa)
        val dist = a.lastOrNull()?.d ?: 0.0
        var moving = 0L
        for (i in 1 until a.size) {
            val dt = a[i].t - a[i - 1].t
            if (dt <= 20_000) moving += dt
        }
        val last = pts.lastOrNull()
        val speed = last?.spd?.toDouble() ?: run {
            // no GPS speed: distance over the last 15 s of counted points
            val end = a.lastOrNull() ?: return@run null
            val from = a.lastOrNull { it.t <= end.t - 15_000 } ?: return@run null
            if (end.t > from.t) (end.d - from.d) / ((end.t - from.t) / 1000.0) else null
        }
        val bpms = pts.mapNotNull { it.bpm }
        val best = best(a)
        val sl = slope(pts, a)
        val beats = beats(pts)
        val (hrDist, cover) = heartDistance(pts, a)
        val base = TrackStats(
            distanceM = dist,
            elapsedS = if (pts.size > 1) (pts.last().t - pts.first().t) / 1000 else 0,
            movingS = moving / 1000,
            climbM = climbM,
            speedMps = speed,
            avgBpm = bpms.takeIf { it.isNotEmpty() }?.average()?.roundToInt(),
            maxBpm = bpms.maxOrNull(),
            splits = splits(pts, a),
            bestKmS = best?.first,
            bestKmEnd = best?.second,
            slope = sl,
            bpmPerGrade = fit(sl),
            beats = beats,
            mPerBeat = if (beats > 30 && hrDist > 50 && cover >= PER_BEAT_COVER) hrDist / beats else null,
            climbApprox = climbApprox,
        )
        // 4.12 S12: paused spans on this track leave moving time, the splits' and best kilometre's times and the heart
        // average (PauseMath, Outing.kt); with none the numbers are exactly the ones above
        return if (pauses.isEmpty()) base else PauseMath.stats(base, pts, a, pauses)
    }

    /** A run of the trail in one colour: points [from]..[to] (inclusive, so runs join up), coloured by [zone] (-1 = no heart rate). */
    data class Run(val from: Int, val to: Int, val zone: Int)

    /** D1: the trail split into same-colour runs; each segment takes the colour of the heart rate at its end. */
    fun runs(pts: List<Pt>, zoneOf: (Int?) -> Int): List<Run> {
        if (pts.size < 2) return emptyList()
        val out = ArrayList<Run>()
        var start = 0
        var zone = zoneOf(pts[1].bpm)
        for (i in 2 until pts.size) {
            val z = zoneOf(pts[i].bpm)
            if (z != zone) {
                out += Run(start, i - 1, zone)
                start = i - 1
                zone = z
            }
        }
        out += Run(start, pts.size - 1, zone)
        return out
    }

    /**
     * D10: the recording that covers a band workout best: the most minutes in common, at least half the workout or
     * 5 minutes. Null when no recording covers it.
     */
    fun match(start: Long, end: Long, sessions: List<SessionMeta>): SessionMeta? {
        val need = min((end - start) / 2, 5 * 60_000L)
        return sessions.map { it to (min(end, it.end) - max(start, it.start)) }
            .filter { it.second > 0 && it.second >= need }
            .maxByOrNull { it.second }?.first
    }

    fun clip(pts: List<Pt>, from: Long, to: Long): List<Pt> = pts.filter { it.t in from..to }

    /** Local metres east / north of the first point (for drawing a track without a map). */
    fun local(pts: List<Pt>): List<Pair<Float, Float>> {
        val o = pts.firstOrNull() ?: return emptyList()
        val k = cos(Math.toRadians(o.lat))
        val m = R * PI / 180
        return pts.map { ((it.lon - o.lon) * m * k).toFloat() to ((it.lat - o.lat) * m).toFloat() }
    }

    /** "5:42" minutes:seconds per km, or "-" when not moving. */
    fun pace(secPerKm: Double?): String {
        if (secPerKm == null || secPerKm.isNaN() || secPerKm <= 0 || secPerKm > 60 * 60) return "-"
        val s = secPerKm.roundToInt()
        return "${s / 60}:${"%02d".format(s % 60)}"
    }

    fun clock(secs: Long): String = if (secs >= 3600) "${secs / 3600}:${"%02d".format(secs / 60 % 60)}:${"%02d".format(secs % 60)}" else "${secs / 60}:${"%02d".format(secs % 60)}"

    /** Heart rate gained or lost with grade, without claiming better or worse. */
    fun gradeNote(b: Double?): String? = b?.let { if (abs(it) < 0.05) null else String.format(Locale.US, "%+.1f bpm per 1%% grade", it) }
}
