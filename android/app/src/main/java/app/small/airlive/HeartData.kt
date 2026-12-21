package app.small.airlive

import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * 4.2c: the heart graph's data (design/day-chart-data/HANDOFF.md). Lanes under the line on the same time axis (activity,
 * steps, sleep, HRV, calories, places, night values), rise tags worked out from the lanes only, recovery after effort,
 * zones by hour, the distribution, day numbers against your usual, the 30-day heat map, day ranges, compare with another
 * day, notes and the minutes as a table. Every number is measured (the band, Health Connect from the band, the phone's
 * sensors) or worked out by a fixed rule written next to it; nothing is a model, nothing is a guess. Pure logic except
 * the small stores at the end (app-private files, never uploaded).
 */

// ================================================================================================= lanes

enum class Lane(val label: String) {
    ACTIVITY("Activity"), STEPS("Steps"), SLEEP("Sleep"), HRV("HRV"), CALORIES("Calories"), PLACES("Places"), NIGHT("Night");

    /** The Layers sheet's second line: where the lane's values come from. */
    val from: String get() = when (this) {
        ACTIVITY -> "Band sessions and your recordings; phone motion outlined"
        STEPS -> "Band per minute, drawn per 5 minutes; phone between syncs"
        SLEEP -> "Band sleep stages"
        HRV -> "Band at night; worked out from beat intervals while live"
        CALORIES -> "Band per hour"
        PLACES -> "Your saved places, from the phone's trail"
        NIGHT -> "Band: oxygen, breathing, skin temperature, once a night"
    }

    companion object {
        /**
         * 5.2 row 16a (user ask, 15 Dec: seven lanes of tiny marks under the graph, "not usable"): two lanes by default, Steps
         * and Sleep; Activity, HRV, Calories, Places and Night wait in Layers, off.
         */
        val DEFAULT_ON = setOf(STEPS, SLEEP)
    }
}

/**
 * The lanes in their order and which are on (Layers sheet; stored in the settings line with ';' between lanes).
 * 5.2 row 16a: the line starts with [VERSION]; a line without it (kept before 5.2) is read once with the new default
 * lanes on (its order stays), so a phone that had seven lanes on opens with two. A choice made after that is kept.
 */
data class LaneSet(val order: List<Lane> = Lane.entries.toList(), val on: Set<Lane> = Lane.DEFAULT_ON) {
    val shown: List<Lane> get() = order.filter { it in on }
    fun line(): String = VERSION + ";" + order.joinToString(";") { it.name + if (it in on) "+" else "-" }
    fun toggle(l: Lane): LaneSet = copy(on = if (l in on) on - l else on + l)
    /** Moves [l] by [by] places (−1 = up), clamped. */
    fun move(l: Lane, by: Int): LaneSet {
        val i = order.indexOf(l)
        if (i < 0) return this
        val j = (i + by).coerceIn(0, order.lastIndex)
        if (i == j) return this
        val o = order.toMutableList()
        o.removeAt(i)
        o.add(j, l)
        return copy(order = o)
    }

    companion object {
        /** 5.2 row 16a: the first part of a lanes line written since the two-lane default. */
        const val VERSION = "v2"

        fun parse(s: String?): LaneSet {
            if (s.isNullOrBlank()) return LaneSet()
            val parts = s.split(';')
            // a line kept before 5.2 (no version): its order stays, the lanes on are the new default (once: the next
            // save writes the version)
            val fresh = parts.first() == VERSION
            val order = ArrayList<Lane>()
            val on = HashSet<Lane>()
            parts.forEach { p ->
                val l = Lane.entries.firstOrNull { it.name == p.trimEnd('+', '-') } ?: return@forEach
                if (l in order) return@forEach
                order += l
                if (if (fresh) p.endsWith("+") else l in Lane.DEFAULT_ON) on += l
            }
            Lane.entries.forEach { if (it !in order) { order += it; if (it in Lane.DEFAULT_ON) on += it } }
            return LaneSet(order, on)
        }
    }
}

/** Where an activity segment comes from. Band sessions and recordings are filled; phone motion is outlined. */
enum class ActSrc(val words: String) { SESSION("band session"), RECORDED("recorded"), PHONE("phone") }

/** One stretch of activity: "Walk", "Run", "Cycle", "Vehicle" (phone), a band workout's name, or "Recording". */
data class ActSeg(val fromMs: Long, val toMs: Long, val name: String, val src: ActSrc) {
    val minutes: Int get() = ((toMs - fromMs) / 60_000L).toInt()
    val vehicle: Boolean get() = name == "Vehicle"
    /** "Walk · band session", "Run · recorded", "Walk · phone". */
    val words: String get() = "$name · ${src.words}"
}

/** A run of one sleep stage (0 Awake, 1 REM, 2 Light, 3 Deep: [STAGES] order). */
data class StageRun(val fromMs: Long, val toMs: Long, val stage: Int)

/** One night's values from the band (one each per night), over the night's span. */
data class NightVals(val fromMs: Long, val toMs: Long, val spo2: Double?, val breath: Double?, val skin: Double?) {
    val any: Boolean get() = spo2 != null || breath != null || skin != null
}

/** Time at a place; [name] null = not at a saved place. */
data class PlaceSeg(val fromMs: Long, val toMs: Long, val name: String?) {
    companion object {
        /**
         * 5.2 V10: stays in time order with one place's stays that touch (a minute apart or less) made one: a day that ends
         * after midnight reads two calendar days' trails, and the stay at home across midnight comes back in two parts.
         */
        fun joined(segs: List<PlaceSeg>): List<PlaceSeg> {
            val out = ArrayList<PlaceSeg>()
            for (s in segs.sortedBy { it.fromMs }) {
                val l = out.lastOrNull()
                if (l != null && l.name == s.name && s.fromMs - l.toMs <= 60_000L) out[out.size - 1] = l.copy(toMs = maxOf(l.toMs, s.toMs))
                else out += s
            }
            return out
        }
    }
}

/**
 * One local day's lanes. Arrays are per minute from local midnight (steps, floors, phone steps) or per 5 minutes
 * (live HRV) or per hour (calories); null = the lane has no data that day, and [why] says why.
 */
class DayLanes(
    val date: LocalDate, val startMs: Long, val minutes: Int,
    val acts: List<ActSeg> = emptyList(),
    /** Band steps per minute; [stepsTo] = the band's newest synced steps (phone steps fill after it, today only). */
    val steps: IntArray? = null, val stepsTo: Long? = null,
    val phoneSteps: IntArray? = null,
    val floors: IntArray? = null,
    val stages: List<StageRun> = emptyList(),
    /** Sleep sessions (with or without stages), for "asleep". */
    val sleeps: List<Pair<Long, Long>> = emptyList(),
    val hrvNight: Double? = null,
    /** RMSSD per 5 minutes worked out from the band's beat intervals while live (NaN = none). */
    val hrvLive: FloatArray? = null,
    val kcalHour: FloatArray? = null,
    /** null = Places is off. */
    val places: List<PlaceSeg>? = null,
    val night: NightVals? = null,
    /** The day's record (totals for Day ranges). */
    val rec: DayRec? = null,
    /** The band is linked now (today only; the live HRV lane's empty words). */
    val bandLinked: Boolean = false,
) {
    fun minuteOf(t: Long): Int = ((t - startMs) / 60_000L).toInt()
    fun asleepAt(t: Long): Boolean = sleeps.any { t >= it.first && t < it.second } || stages.any { it.stage != 0 && t >= it.fromMs && t < it.toMs }
    fun stageAt(t: Long): Int? = stages.firstOrNull { t >= it.fromMs && t < it.toMs }?.stage
    /** Band steps, or phone steps after the band's newest synced steps, in minutes [a, b). */
    fun stepsIn(a: Int, b: Int): Int {
        var n = 0
        for (m in max(0, a) until min(b, minutes)) {
            val t = startMs + m * 60_000L
            val band = steps?.getOrNull(m) ?: 0
            val ph = if (stepsTo != null && t >= stepsTo) phoneSteps?.getOrNull(m)?.coerceAtLeast(0) ?: 0 else 0
            n += if (band > 0) band else ph
        }
        return n
    }
    fun floorsIn(a: Int, b: Int): Int { var n = 0; for (m in max(0, a) until min(b, minutes)) n += floors?.getOrNull(m) ?: 0; return n }
    val stepsTotal: Int get() = stepsIn(0, minutes)
    val hasSteps: Boolean get() = (steps?.any { it > 0 } == true) || (phoneSteps?.any { it > 0 } == true)
    val activeMin: Int get() = acts.filter { !it.vehicle && it.src != ActSrc.PHONE }.sumOf { it.minutes } +
        acts.filter { it.src == ActSrc.PHONE && !it.vehicle && acts.none { o -> o.src != ActSrc.PHONE && o.fromMs < it.toMs && o.toMs > it.fromMs } }.sumOf { it.minutes }
    val stageTotals: IntArray? get() = if (stages.isEmpty()) rec?.night?.let { n -> if (n.deep == null) null else intArrayOf(n.awake ?: 0, n.rem ?: 0, n.light ?: 0, n.deep) }
        else IntArray(4).also { t -> stages.forEach { t[it.stage] += ((it.toMs - it.fromMs) / 60_000L).toInt() } }
    val kcalTotal: Double? get() = kcalHour?.filter { !it.isNaN() }?.takeIf { it.isNotEmpty() }?.sum()?.toDouble() ?: rec?.kcal
}

object Lanes {
    /** The band's workout names as the lane shows them ("Run", "Walk", "Cycle", else the name with a capital). */
    fun workoutName(type: String, title: String?): String = when (type.lowercase(Locale.ROOT)) {
        "run", "treadmill run", "running" -> "Run"
        "walk", "walking", "hike" -> if (type.startsWith("hike")) "Hike" else "Walk"
        "ride", "stationary bike", "biking", "cycling" -> "Cycle"
        else -> type.replaceFirstChar { it.titlecase(Locale.ROOT) }
    }.let { if (title.isNullOrBlank() || it != "Workout") it else title }

    fun doingName(d: Doing): String = when (d) { Doing.WALK -> "Walk"; Doing.RUN -> "Run"; Doing.BIKE -> "Cycle"; Doing.VEHICLE -> "Vehicle"; Doing.STILL -> "Still" }

    /**
     * The activity lane of a day: band workouts ([workouts]: start, end, name), the app's recordings ([recs]: start, end),
     * then phone activity from [doings] (changes in time order; STILL ends a stretch, shorter than 2 minutes dropped).
     */
    fun acts(dayStart: Long, dayEnd: Long, workouts: List<Triple<Long, Long, String>>, recs: List<Pair<Long, Long>>, doings: List<DoingMark>, nowMs: Long): List<ActSeg> {
        val out = ArrayList<ActSeg>()
        fun clip(a: Long, b: Long) = max(a, dayStart) to min(b, dayEnd)
        workouts.forEach { (a, b, n) -> val (x, y) = clip(a, b); if (y > x) out += ActSeg(x, y, n, ActSrc.SESSION) }
        recs.forEach { (a, b) ->
            val (x, y) = clip(a, b)
            // a recording the band also logged as a session is shown once, as recorded
            if (y > x) { out.removeAll { it.src == ActSrc.SESSION && it.fromMs < y && it.toMs > x && overlap(it.fromMs, it.toMs, x, y) > 0.5 * min(it.toMs - it.fromMs, y - x) }; out += ActSeg(x, y, "Recording", ActSrc.RECORDED) }
        }
        val ds = doings.sortedBy { it.t }
        for (i in ds.indices) {
            val m = ds[i]
            if (m.what == Doing.STILL) continue
            val end = ds.getOrNull(i + 1)?.t ?: nowMs
            val (x, y) = clip(m.t, min(end, nowMs))
            if (y - x < 2 * 60_000L) continue
            out += ActSeg(x, y, doingName(m.what), ActSrc.PHONE)
        }
        // recordings carry the name of the phone's motion during them ("Run · recorded")
        return out.map { a ->
            if (a.src != ActSrc.RECORDED) a else {
                val ph = out.filter { it.src == ActSrc.PHONE && !it.vehicle }.maxByOrNull { overlap(it.fromMs, it.toMs, a.fromMs, a.toMs) }
                if (ph != null && overlap(ph.fromMs, ph.toMs, a.fromMs, a.toMs) >= 0.5 * (a.toMs - a.fromMs)) a.copy(name = ph.name) else a
            }
        }.sortedBy { it.fromMs }
    }

    fun overlap(a0: Long, a1: Long, b0: Long, b1: Long): Long = max(0L, min(a1, b1) - max(a0, b0))

    /** Health Connect stage rows (DEEP, LIGHT, REM, AWAKE) as runs. */
    fun stages(rows: List<HcRow>): List<StageRun> = rows.mapNotNull { r ->
        val s = when (r.kind) { Kind.AWAKE -> 0; Kind.REM -> 1; Kind.LIGHT -> 2; Kind.DEEP -> 3; else -> return@mapNotNull null }
        StageRun(r.start.toEpochMilli(), r.end.toEpochMilli(), s)
    }.sortedBy { it.fromMs }

    /** Spreads interval rows (calories, floors) over local hours / minutes of the day in proportion to the overlap. */
    fun perHour(rows: List<HcRow>, dayStart: Long, hours: Int = 24): FloatArray {
        val out = FloatArray(hours) { Float.NaN }
        for (r in rows) {
            val a = r.start.toEpochMilli(); val b = r.end.toEpochMilli()
            if (b <= a) { val h = Math.floorDiv(a - dayStart, 3_600_000L).toInt(); if (h in 0 until hours) out[h] = (if (out[h].isNaN()) 0f else out[h]) + r.value.toFloat(); continue }
            for (h in max(0, ((a - dayStart) / 3_600_000L).toInt())..min(hours - 1, ((b - 1 - dayStart) / 3_600_000L).toInt())) {
                val o = overlap(a, b, dayStart + h * 3_600_000L, dayStart + (h + 1) * 3_600_000L)
                if (o <= 0) continue
                out[h] = (if (out[h].isNaN()) 0f else out[h]) + (r.value * o / (b - a)).toFloat()
            }
        }
        return out
    }

    fun perMinute(rows: List<HcRow>, dayStart: Long, minutes: Int): IntArray {
        val out = IntArray(minutes)
        for (r in rows) {
            val a = r.start.toEpochMilli(); val b = r.end.toEpochMilli()
            if (b <= a) { val m = Math.floorDiv(a - dayStart, 60_000L).toInt(); if (m in 0 until minutes) out[m] += r.value.roundToInt(); continue }
            // each row's whole count stays in its own minutes: the running share, floored (a hair of slack for float error)
            var share = 0.0; var given = 0
            for (m in max(0, ((a - dayStart) / 60_000L).toInt())..min(minutes - 1, ((b - 1 - dayStart) / 60_000L).toInt())) {
                val o = overlap(a, b, dayStart + m * 60_000L, dayStart + (m + 1) * 60_000L)
                if (o <= 0) continue
                share += r.value * o / (b - a)
                val now = (share + 1e-6).toInt()
                out[m] += now - given
                given = now
            }
        }
        return out
    }

    /** Phone steps (per minute, −1 = none) as lane values. */
    fun phone(p: IntArray?): IntArray? = p?.let { a -> IntArray(a.size) { max(0, a[it]) } }?.takeIf { a -> a.any { it > 0 } }

    /** The words a lane shows when it has nothing to draw for [d] (null = it has something). */
    fun empty(l: Lane, d: DayLanes, today: Boolean, multiDay: Boolean): String? = when (l) {
        Lane.ACTIVITY -> if (d.acts.isEmpty()) "No sessions or phone motion yet" else null
        Lane.STEPS -> if (!d.hasSteps) "No steps from your band yet" else null
        Lane.SLEEP -> if (d.stages.isEmpty() && d.sleeps.isEmpty()) "No sleep stages for this night" else null
        Lane.HRV -> if (d.hrvNight == null && d.hrvLive?.any { !it.isNaN() } != true) (if (today && !d.bandLinked) "Band not connected" else "No HRV reading") else null
        Lane.CALORIES -> if (d.kcalHour?.any { !it.isNaN() } != true) "No calories from your band yet" else null
        Lane.PLACES -> when { multiDay -> "Places show in Day view"; d.places == null -> "Places is off · Turn on"; d.places.isEmpty() -> "No saved place"; else -> null }
        Lane.NIGHT -> if (d.night?.any != true) "No night values: band not worn" else null
    }
}

// ================================================================================================= rises

enum class RiseCause { SESSION, STAIRS, WALKING, ASLEEP, PHONE, REST }

/**
 * A rise: 25+ bpm within 5 minutes, or a peak entering zone 3+. [up] bpm over [mins] minutes up to the peak at [atMs]
 * ([bpm]); [cause] from the lanes only; [detail] says what the lanes held ("0 floors, 23 steps in 10:55–11:03").
 */
data class Rise(val atMs: Long, val bpm: Int, val up: Int, val mins: Int, val fromMs: Long, val cause: RiseCause, val words: String, val detail: String) {
    val key: String get() = "RISE@$atMs"
}

object Rises {
    const val UP = 25
    const val WITHIN = 5
    const val STEPS = 150
    const val FLOORS = 2
    /** Steps and floors count from this many minutes before the rise began. */
    const val LEAD = 3

    /**
     * The rises of one day's minutes ([bpm], 0 = none) up to [upTo]. Peaks closer than 10 minutes are one rise (the
     * higher). [lanes] gives the cause; null = no lanes (cause "At rest" is never claimed then: the rise is left out).
     */
    fun of(bpm: IntArray, upTo: Int, dayStart: Long, zones: Zones?, lanes: DayLanes?, hm: (Long) -> String): List<Rise> {
        val n = min(upTo, bpm.size)
        val peaks = ArrayList<Int>()
        var i = 0
        while (i < n) {
            if (!rising(bpm, i)) { i++; continue }
            var j = i
            while (j + 1 < n && rising(bpm, j + 1)) j++
            var p = i
            for (k in i..j) if (bpm[k] > bpm[p]) p = k
            // on up to the top, stopping at the first minute there (past a plateau the 5-minute base would sit on the plateau: up 0)
            while (p + 1 < n && bpm[p + 1] > bpm[p]) p++
            peaks += p
            i = max(j, p) + 1
        }
        val z3 = zones?.bounds?.get(2)
        if (z3 != null) {
            var k = 0
            while (k < n) {
                if (bpm[k] < z3) { k++; continue }
                var e = k
                while (e < n && bpm[e] >= z3) e++
                var p = k
                for (q in k until e) if (bpm[q] > bpm[p]) p = q
                if (peaks.none { abs(it - p) < 10 }) peaks += p
                k = e
            }
        }
        peaks.sort()
        val kept = ArrayList<Int>()
        for (p in peaks) {
            val last = kept.lastOrNull()
            if (last != null && p - last < 10) { if (bpm[p] > bpm[last]) kept[kept.lastIndex] = p } else kept += p
        }
        return kept.mapNotNull { p ->
            var b = -1
            for (q in max(0, p - WITHIN) until p) if (bpm[q] > 0 && (b < 0 || bpm[q] <= bpm[b])) b = q
            if (b < 0) return@mapNotNull null
            val at = dayStart + p * 60_000L
            val from = dayStart + b * 60_000L
            val c = cause(lanes ?: return@mapNotNull null, b - LEAD, p + 1, at, hm)
            Rise(at, bpm[p], bpm[p] - bpm[b], p - b, from, c.first, c.second, c.third)
        }
    }

    private fun rising(bpm: IntArray, i: Int): Boolean {
        val v = bpm[i]
        if (v <= 0) return false
        var lo = Int.MAX_VALUE
        for (q in max(0, i - WITHIN) until i) if (bpm[q] in 1 until lo) lo = bpm[q]
        return lo != Int.MAX_VALUE && v - lo >= UP
    }

    /** The cause of a rise over minutes [a, b) peaking at [at], in the handoff's order. */
    fun cause(l: DayLanes, a: Int, b: Int, at: Long, hm: (Long) -> String): Triple<RiseCause, String, String> {
        val t0 = l.startMs + max(0, a) * 60_000L
        val t1 = l.startMs + b * 60_000L
        val floors = l.floorsIn(a, b)
        val steps = l.stepsIn(a, b)
        val detail = "$floors floor${if (floors == 1) "" else "s"}, ${Fmt.count(steps)} steps in ${hm(t0)}–${hm(t1 - 60_000L)}"
        val sess = l.acts.firstOrNull { it.src != ActSrc.PHONE && it.fromMs <= at && it.toMs > t0 }
        return when {
            sess != null -> Triple(RiseCause.SESSION, sess.words, detail)
            floors >= FLOORS -> Triple(RiseCause.STAIRS, "Stairs · $floors floors", detail)
            steps >= STEPS -> Triple(RiseCause.WALKING, "Walking · ${Fmt.count(steps)} steps", detail)
            l.asleepAt(at) -> Triple(RiseCause.ASLEEP, "Asleep", detail)
            else -> {
                val ph = l.acts.firstOrNull { it.src == ActSrc.PHONE && it.fromMs <= at && it.toMs > t0 }
                if (ph != null) Triple(RiseCause.PHONE, ph.words, detail) else Triple(RiseCause.REST, "At rest", detail)
            }
        }
    }

    /** "1 rise at rest today · usual 1 a day" (null usual = fewer than 7 earlier days with lanes). */
    fun restWords(n: Int, usual: Int?, today: Boolean): String =
        "$n rise${if (n == 1) "" else "s"} at rest ${if (today) "today" else "this day"}" + (usual?.let { " · usual $it a day" } ?: "")
}

// ================================================================================================= recovery

/**
 * Recovery after one effort ([name] "Walk", "Run", "Zone 3+ effort" ...): the heart rate at its end ([endBpm]) minus
 * the rate 1 and 2 minutes later. [beat] = read from the band's live seconds (the exact end second), else Health
 * Connect's minutes (the end can be up to a minute off). [open] = fewer than 2 minutes since it ended.
 */
data class Recov(val name: String, val fromMs: Long, val toMs: Long, val endBpm: Int?, val drop1: Int?, val drop2: Int?, val beat: Boolean, val open: Boolean) {
    val minutes: Int get() = ((toMs - fromMs) / 60_000L).toInt()
    val key: String get() = "RECOV@$toMs"
    val srcWords: String get() = "Per minute, as HEART counts its drop" // round 5 C-78: one minute rule (no beat-by-beat view)
    /** "−14 bpm in 1 min". */
    val tag: String? get() = drop1?.let { "${minus(it)} bpm in 1 min" }
}

/** The usual drops of one kind: medians over the last 30 days and how many efforts they come from. */
data class RecovUsual(val drop1: Int, val drop2: Int, val n: Int)

/** "−14" for a drop of 14 (a real minus); "+3" when the rate went up. */
fun minus(drop: Int): String = if (drop >= 0) "−$drop" else "+${-drop}"

object Recovery {
    const val EFFORT_MIN = 3
    /** The plot tag shows for efforts this long or longer. */
    const val TAG_MIN = 20

    /**
     * Efforts of one day: each band session or recording, and each zone 3+ run of [EFFORT_MIN]+ minutes outside them.
     * [bpm] = the day's minute values, [secs] = its live seconds (null = none).
     */
    fun of(l: DayLanes?, bpm: IntArray, upTo: Int, secs: ByteArray?, dayStart: Long, zones: Zones?, nowMs: Long, openRec: Long?, synced: IntArray? = null): List<Recov> {
        val out = ArrayList<Recov>()
        val sessions = l?.acts.orEmpty().filter { it.src != ActSrc.PHONE }
        sessions.forEach { a -> out += at(a.name, a.fromMs, a.toMs, bpm, secs, dayStart, nowMs, synced) }
        if (openRec != null && openRec in dayStart until dayStart + bpm.size * 60_000L) out += Recov("Recording", openRec, nowMs, null, null, null, false, true)
        val z3 = zones?.bounds?.get(2)
        if (z3 != null) {
            var k = 0
            val n = min(upTo, bpm.size)
            while (k < n) {
                if (bpm[k] < z3) { k++; continue }
                var e = k
                while (e < n && bpm[e] >= z3) e++
                val a = dayStart + k * 60_000L; val b = dayStart + e * 60_000L
                if (e - k >= EFFORT_MIN && sessions.none { it.fromMs < b && it.toMs > a } && (openRec == null || b <= openRec)) out += at("Zone 3+ effort", a, b, bpm, secs, dayStart, nowMs, synced)
                k = e
            }
        }
        return out.sortedBy { it.toMs }
    }

    fun at(name: String, from: Long, to: Long, bpm: IntArray, secs: ByteArray?, dayStart: Long, nowMs: Long, synced: IntArray? = null): Recov {
        // round 6 P-74: the drop reads the synced minutes HEART reads (live wins in [bpm] where it has more readings, and
        // live seconds read higher), so a run recorded while live-linked has one drop on every page; [bpm] where none synced
        val m0 = ((to - 1 - dayStart) / 60_000L).toInt()
        val use = if (synced != null && (synced.getOrNull(m0) ?: 0) > 0 && (synced.getOrNull(m0 + 1) ?: 0) > 0) synced else bpm
        if (nowMs < to + 120_000L) {
            val d = if (nowMs >= to + 60_000L) drops(to, use, secs, dayStart, 1) else null
            return Recov(name, from, to, d?.first, d?.second, null, d?.third ?: false, true)
        }
        val d = drops(to, use, secs, dayStart, 2)
        return Recov(name, from, to, d?.first, d?.second, d?.fourth, d?.third ?: false, false)
    }

    private data class Q(val first: Int?, val second: Int?, val third: Boolean, val fourth: Int?)

    /**
     * Round 5 C-78 / P-74: always the one minute rule (HeartFacts.drop2: the effort's last minute against the minutes one and
     * two later), the rule HEART's card, the Recovery page and the Workouts page read; live seconds read about 7 bpm higher,
     * so the same run had three drops. [secs] is no longer read here.
     */
    @Suppress("UNUSED_PARAMETER")
    private fun drops(end: Long, bpm: IntArray, secs: ByteArray?, dayStart: Long, upto: Int): Q? {
        val m0 = ((end - 1 - dayStart) / 60_000L).toInt()
        val v0 = bpm.getOrNull(m0)?.takeIf { it > 0 } ?: return null
        val v1 = bpm.getOrNull(m0 + 1)?.takeIf { it > 0 }
        val v2 = if (upto >= 2) bpm.getOrNull(m0 + 2)?.takeIf { it > 0 } else null
        if (v1 == null) return null
        return Q(v0, v0 - v1, false, HeartFacts.drop2(v0, v2)) // 6.0 C-78: the one 2-minute rule
    }

    /**
     * Medians of finished efforts' drops by kind (at least 3 of a kind). Round 5 C-78: like for like as HEART's usual
     * (HeartFacts.recovery): every band session is "a workout" (not one usual per workout name), a zone 3+ effort or a
     * recording its own kind.
     */
    fun kind(name: String): String = if (name == "Zone 3+ effort" || name == "Recording") name else "Workout"

    fun usual(past: List<Recov>): Map<String, RecovUsual> = past.filter { !it.open && it.drop1 != null && it.drop2 != null }.groupBy { kind(it.name) }
        .filterValues { it.size >= 3 }.mapValues { (_, rs) -> RecovUsual(HrPro.median(rs.map { it.drop1!! }), HrPro.median(rs.map { it.drop2!! }), rs.size) }
}

// ================================================================================================= zones by hour, distribution

/** One hour: the highest zone held 2+ minutes ([zone] 0 = none), minutes at or above it, minutes with data, the hour's span. */
data class HourCell(val hour: Int, val zone: Int, val held: Int, val data: Int, val span: Int, val live: Int)

object HourZones {
    const val HOLD = 2

    fun of(bpm: IntArray, src: ByteArray?, upTo: Int, zones: Zones): List<HourCell> = (0 until 24).map { h ->
        val a = h * 60; val b = min((h + 1) * 60, bpm.size)
        val span = (min(b, upTo) - a).coerceAtLeast(0)
        var data = 0; var live = 0
        val at = IntArray(6)
        for (m in a until min(b, upTo)) {
            val v = bpm[m]
            if (v <= 0) continue
            data++
            if (src?.getOrNull(m)?.toInt() == HrSrc.LIVE.ordinal) live++
            at[zones.zoneOf(v)]++
        }
        var z = 0; var held = 0
        var cum = 0
        for (k in 5 downTo 1) { cum += at[k]; if (cum >= HOLD && z == 0) { z = k; held = cum } }
        HourCell(h, z, held, data, span, live)
    }
}

/** Minutes per 5 bpm bin from [lo] (bin i = lo + 5i), today's [counts] and your usual's ([usual], median, NaN = none). */
class Dist(val lo: Int, val counts: IntArray, val usual: FloatArray?, val usualDays: Int, val median: Int, val lowest: Int, val highest: Int) {
    val bins: Int get() = counts.size
    /** The bin holding the most minutes ("Most minutes between 80 and 85 bpm"). */
    val top: Int get() = counts.indices.maxByOrNull { counts[it] } ?: 0
}

object Dists {
    const val BIN = 5

    fun of(bpm: IntArray, upTo: Int, usualDays: List<IntArray>): Dist? {
        val vals = (0 until min(upTo, bpm.size)).map { bpm[it] }.filter { it > 0 }.sorted()
        if (vals.isEmpty()) return null
        val all = vals + usualDays.flatMap { d -> (0 until min(upTo, d.size)).map { d[it] }.filter { it > 0 } }
        val lo = all.min() / BIN * BIN
        val hi = all.max() / BIN * BIN
        val n = (hi - lo) / BIN + 1
        val counts = IntArray(n)
        vals.forEach { counts[(it - lo) / BIN]++ }
        val usual = if (usualDays.size >= 2) FloatArray(n) { i ->
            HrPro.median(usualDays.map { d -> (0 until min(upTo, d.size)).count { m -> d[m] > 0 && (d[m] - lo) / BIN == i && d[m] >= lo } }).toFloat()
        } else null
        val med = if (vals.size % 2 == 1) vals[vals.size / 2] else ((vals[vals.size / 2 - 1] + vals[vals.size / 2]) / 2.0).roundToInt()
        return Dist(lo, counts, usual, usualDays.size, med, vals.first(), vals.last())
    }
}

// ================================================================================================= day numbers

enum class NumKey(val label: String) { AVG("Average"), WAKING("Waking average"), SLEEPING("Sleeping average"), LOW("Lowest"), HIGH("Highest"), REST("Resting"), DIP("Night dip"), BEATS("Total beats"), COVER("Coverage") }

/** The day's numbers up to [span] minutes after midnight. Heart values are minutes' averages from the band. */
data class DayNums(
    val avg: Int?, val waking: Int?, val sleeping: Int?, val low: Int?, val lowAt: Long, val high: Int?, val highAt: Long,
    val rest: Int?, val dip: Int?, val beats: Long, val cover: Int, val span: Int, val hours: Int, val hoursSpan: Int,
) {
    /** Coverage as a percentage of the span. */
    val coverPct: Int get() = if (span == 0) 0 else (cover * 100.0 / span).roundToInt()
    fun value(k: NumKey): Double? = when (k) {
        NumKey.AVG -> avg?.toDouble(); NumKey.WAKING -> waking?.toDouble(); NumKey.SLEEPING -> sleeping?.toDouble()
        NumKey.LOW -> low?.toDouble(); NumKey.HIGH -> high?.toDouble(); NumKey.REST -> rest?.toDouble(); NumKey.DIP -> dip?.toDouble()
        NumKey.BEATS -> if (cover == 0) null else beats.toDouble(); NumKey.COVER -> if (span == 0) null else coverPct.toDouble()
    }
}

/** The middle half of a number over earlier days ([days] of them). */
data class Usual(val lo: Double, val hi: Double, val days: Int)

/** "Normal for you", "3 above your usual", "2 below your usual" (CLEAR compare style: an icon and words, never colour alone). */
enum class VsMark { NORMAL, ABOVE, BELOW }

object DayNumbers {
    /** Days of history the usual needs. */
    const val NEED = 7

    /**
     * [bpm] = the day's minutes, [upTo] = minutes to count (now's minute for today: the span from 00:00 to now, floored,
     * so 22:15 counts 22 h 15 m), [asleep] = is minute m asleep. Total beats = the one estimate [DayMath.beats] (6.0 C-91:
     * each minute's value, gaps up to 30 minutes filled in a straight line). Round 7 P-109: [dip] = the Night dip in %, THE
     * dip of the night that ended on the day ([HrDataLoad.nightDip]: Insights.nightDip, as Last night and the sleep score
     * count it), never this day's sleeping average against its own waking one (that takes in the evening after the night).
     */
    fun of(bpm: IntArray, upTo: Int, dayStart: Long, asleep: (Int) -> Boolean, rest: Int?, dip: Int? = null): DayNums {
        val n = min(upTo, bpm.size)
        var sum = 0L; var c = 0; var ws = 0L; var wc = 0; var ss = 0L; var sc = 0
        var lo = 0; var lowM = -1; var hi = 0; var highM = -1
        val hourHas = BooleanArray(25)
        for (m in 0 until n) {
            val v = bpm[m]
            if (v <= 0) continue
            sum += v; c++
            if (asleep(m)) { ss += v; sc++ } else { ws += v; wc++ }
            if (lowM < 0 || v < lo) { lo = v; lowM = m }
            if (highM < 0 || v > hi) { hi = v; highM = m }
            hourHas[min(24, m / 60)] = true
        }
        val wAvg = if (wc > 0) (ws.toDouble() / wc) else null
        val sAvg = if (sc > 0) (ss.toDouble() / sc) else null
        return DayNums(
            if (c > 0) (sum.toDouble() / c).roundToInt() else null, wAvg?.roundToInt(), sAvg?.roundToInt(),
            if (lowM >= 0) lo else null, dayStart + max(0, lowM) * 60_000L, if (highM >= 0) hi else null, dayStart + max(0, highM) * 60_000L,
            // 6.0 C-91: total beats = the one heartbeat estimate (DayMath.beats: gaps up to 30 min filled), as Heartbeats today counts them
            rest, dip, DayMath.beats(bpm, n), c, n, hourHas.count { it }, (n + 59) / 60,
        )
    }

    /** The middle half of each number over [past] (each worked out up to the same time of day); under [NEED] days: none. */
    fun usual(past: List<DayNums>): Map<NumKey, Usual> = NumKey.entries.mapNotNull { k ->
        val xs = past.mapNotNull { it.value(k) }.sorted()
        if (xs.size < NEED) null else k to Usual(q(xs, 0.25), q(xs, 0.75), xs.size)
    }.toMap()

    private fun q(s: List<Double>, p: Double): Double { val r = p * (s.size - 1); val a = r.toInt(); val b = min(a + 1, s.size - 1); return s[a] + (s[b] - s[a]) * (r - a) }

    /** Normal = inside the middle half (rounded); else how far above or below its edge. */
    fun vs(v: Double, u: Usual): Pair<VsMark, Double> = when {
        v > u.hi + 1e-9 && (v - u.hi).roundToInt() >= 1 -> VsMark.ABOVE to (v - u.hi)
        v < u.lo - 1e-9 && (u.lo - v).roundToInt() >= 1 -> VsMark.BELOW to (u.lo - v)
        else -> VsMark.NORMAL to 0.0
    }

    /** "21 h 01 m of 22 h 15 m". */
    fun coverWords(d: DayNums): String = "${hm(d.cover)} of ${hm(d.span)}"
    fun hm(min: Int): String = String.format(Locale.US, "%d h %02d m", min / 60, min % 60)
}

// ================================================================================================= several days: heat map, day ranges

/** [days] rows × 24 hours of average bpm ([avg] row-major, NaN = fewer than [HeatMap.MIN] minutes with data). */
class HeatGrid(val days: List<LocalDate>, val avg: FloatArray) {
    fun at(d: Int, h: Int): Float = avg[d * 24 + h]
}

/** The most active day of 30: its zone 2+ minutes and its busiest hour (the hour with the highest average). */
data class ActiveDay(val date: LocalDate, val z2: Int, val hour: Int, val hourAvg: Int)

object HeatMap {
    const val MIN = 5
    /** The legend: <60 to 120+ in 8 steps of 10 bpm (alpha step 0..7). */
    fun step(avg: Float): Int = ((avg - 50f) / 10f).toInt().coerceIn(0, 7)

    fun of(days: List<LocalDate>, day: (LocalDate) -> HeartDay?): HeatGrid {
        val out = FloatArray(days.size * 24) { Float.NaN }
        days.forEachIndexed { i, d ->
            val hd = day(d) ?: return@forEachIndexed
            for (h in 0 until 24) {
                var s = 0L; var c = 0
                for (m in h * 60 until min((h + 1) * 60, min(hd.upTo, hd.minutes))) { val v = hd.bpm[m]; if (v > 0) { s += v; c++ } }
                if (c >= MIN) out[i * 24 + h] = s.toFloat() / c
            }
        }
        return HeatGrid(days, out)
    }

    fun active(days: List<LocalDate>, day: (LocalDate) -> HeartDay?, zones: Zones?): ActiveDay? {
        val f = zones?.bounds?.get(1) ?: return null
        var best: ActiveDay? = null
        for (d in days) {
            val hd = day(d) ?: continue
            var z = 0
            for (m in 0 until min(hd.upTo, hd.minutes)) if (hd.bpm[m] >= f) z++
            if (z == 0 || (best != null && z <= best.z2)) continue
            var bh = 0; var ba = 0.0
            for (h in 0 until 24) {
                var s = 0L; var c = 0
                for (m in h * 60 until min((h + 1) * 60, min(hd.upTo, hd.minutes))) { val v = hd.bpm[m]; if (v > 0) { s += v; c++ } }
                if (c >= MIN && s.toDouble() / c > ba) { ba = s.toDouble() / c; bh = h }
            }
            best = ActiveDay(d, z, bh, ba.roundToInt())
        }
        return best
    }
}

/** One day of Day ranges: lowest → highest minute, average, the band's resting, zone 2+ minutes, and the lanes as one value each. */
data class DayRange(
    val date: LocalDate, val low: Int?, val high: Int?, val avg: Int?, val rest: Int?, val z2: Int?,
    val active: Int?, val steps: Int?, val stages: IntArray?, val asleep: Int?, val hrv: Double?, val kcal: Double?, val spo2: Double?,
)

object DayRanges {
    fun of(d: LocalDate, hd: HeartDay?, lanes: DayLanes?, rest: Int?, zones: Zones?): DayRange {
        var lo = 0; var hi = 0; var s = 0L; var c = 0; var z = 0
        val f = zones?.bounds?.get(1)
        if (hd != null) for (m in 0 until min(hd.upTo, hd.minutes)) {
            val v = hd.bpm[m]
            if (v <= 0) continue
            if (c == 0 || v < lo) lo = v
            if (c == 0 || v > hi) hi = v
            s += v; c++
            if (f != null && v >= f) z++
        }
        val r = lanes?.rec
        return DayRange(
            d, if (c > 0) lo else null, if (c > 0) hi else null, if (c > 0) (s.toDouble() / c).roundToInt() else null, rest, if (f != null && c > 0) z else null,
            lanes?.activeMin?.takeIf { lanes.acts.isNotEmpty() }, lanes?.takeIf { it.hasSteps }?.stepsTotal ?: r?.steps, lanes?.stageTotals,
            r?.night?.asleep ?: lanes?.stages?.filter { it.stage != 0 }?.sumOf { ((it.toMs - it.fromMs) / 60_000L).toInt() }?.takeIf { it > 0 },
            lanes?.hrvNight ?: r?.hrv, lanes?.kcalTotal, lanes?.night?.spo2 ?: r?.spo2,
        )
    }
}

// ================================================================================================= compare

enum class CompareKind(val label: String) { NONE("Nothing"), YESTERDAY("Yesterday"), USUAL("Usual weekday"), DAY("A day you pick"), ACTIVE("Your most active day (30 days)") }

/** What the graph compares with (stored with the card, not in settings). */
data class ComparePick(val kind: CompareKind = CompareKind.NONE, val day: LocalDate? = null)

/**
 * The compare line, on the shown day's axis ([series] shifted onto it; the usual weekday is its 5-minute median), and
 * its numbers up to the same time of day ([byMin]; the whole day for a past day) for the stat deltas.
 */
class HrCompare(val pick: ComparePick, val date: LocalDate?, val label: String, val series: HrSeries, val z2: Int?, val high: Int?, val low: Int?)

object Compares {
    fun day(kind: CompareKind, shown: LocalDate, picked: LocalDate?, active: ActiveDay?): LocalDate? = when (kind) {
        CompareKind.YESTERDAY -> shown.minusDays(1)
        CompareKind.DAY -> picked
        CompareKind.ACTIVE -> active?.date
        else -> null
    }

    /** A day's minutes as a series on [shownStart]'s axis. */
    fun shifted(hd: HeartDay, shownStart: Long): HrSeries {
        val n = hd.minutes
        val v = FloatArray(n) { if (it < hd.upTo && hd.bpm[it] > 0) hd.bpm[it].toFloat() else Float.NaN }
        return HrSeries(shownStart, 60_000L, v, v.copyOf(), v.copyOf(), hd.src.copyOf(n), HrSeries.gapFlags(v, 60_000L))
    }

    /** The usual weekday's 5-minute medians as a series on [shownStart]'s axis. */
    fun ghost(g: FloatArray, shownStart: Long): HrSeries =
        HrSeries(shownStart + 150_000L, 300_000L, g.copyOf(), g.copyOf(), g.copyOf(), ByteArray(g.size), HrSeries.gapFlags(g, 300_000L, 15 * 60_000L))

    /** Zone 2+ minutes, highest and lowest of [s] up to [byMin] minutes after its axis start. */
    fun nums(s: HrSeries, byMin: Int, zones: Zones?): Triple<Int?, Int?, Int?> {
        val f = zones?.bounds?.get(1)
        var z = 0; var hi = Float.NaN; var lo = Float.NaN
        val end = s.t0 + byMin * 60_000L - (if (s.stepMs > 60_000L) s.stepMs / 2 else 0L)
        for (i in 0 until s.size) {
            if (s.tAt(i) >= end) break
            val x = s.v[i]
            if (x.isNaN()) continue
            if (hi.isNaN() || x > hi) hi = x
            if (lo.isNaN() || x < lo) lo = x
            if (f != null && x.roundToInt() >= f) z += (s.stepMs / 60_000L).toInt()
        }
        return Triple(if (f != null && !hi.isNaN()) z else null, if (hi.isNaN()) null else hi.roundToInt(), if (lo.isNaN()) null else lo.roundToInt())
    }

    /** "−39 vs Mon", "+4 vs Mon", "same as Mon". */
    fun delta(now: Int?, then: Int?, label: String): String? {
        if (now == null || then == null) return null
        val d = now - then
        return when { d == 0 -> "same as $label"; d > 0 -> "+$d vs $label"; else -> "−${-d} vs $label" }
    }
}

// ================================================================================================= notes

enum class NoteKind(val label: String) { COFFEE("Coffee"), MEAL("Meal"), STRESS("Stress"), ALCOHOL("Alcohol"), MEDICINE("Medicine"), CUSTOM("Custom") }

/** A note you put on the graph at a minute: your own data, not the band's, kept on this phone only. */
data class HrNote(val atMs: Long, val kind: NoteKind, val text: String = "") {
    val words: String get() = if (kind == NoteKind.CUSTOM && text.isNotBlank()) text else kind.label
    val key: String get() = "NOTE@$atMs"
    fun line(): String = "$atMs,${kind.name}," + text.replace('\n', ' ').replace(',', ' ').take(80)

    companion object {
        fun parse(s: String): HrNote? {
            val p = s.split(',', limit = 3)
            if (p.size < 2) return null
            return try { HrNote(p[0].toLong(), NoteKind.valueOf(p[1]), p.getOrNull(2).orEmpty()) } catch (_: Exception) { null }
        }
    }
}

/** The notes file (app-private, never uploaded; Delete all removes it). */
class NoteStore(private val f: File) {
    private var cache: List<HrNote>? = null

    // 4.14 W4: a restore adds notes through the store this process holds (the engine's), found by its file
    init { SafeLive.add(this, f) }
    @Volatile var version = 0L
        private set

    @Synchronized fun all(): List<HrNote> = cache ?: (try { SafeIo.lines(f)?.mapNotNull(HrNote::parse) ?: emptyList() } catch (_: Exception) { emptyList() })
        .sortedBy { it.atMs }.also { cache = it }

    @Synchronized fun put(n: HrNote) = save(all().filter { it.atMs != n.atMs } + n)
    @Synchronized fun remove(atMs: Long) = save(all().filter { it.atMs != atMs })
    @Synchronized fun deleteAll() { f.delete(); cache = emptyList(); version++ }

    /** 4.14 W4: adds the notes whose time this store lacks (a note it has stays as it is); the number added. */
    @Synchronized fun addMissing(notes: List<HrNote>): Int {
        val add = SafeRestore.missing(all(), notes) { it.atMs }
        if (add.isNotEmpty()) save(all() + add)
        return add.size
    }

    private fun save(l: List<HrNote>) {
        val s = l.sortedBy { it.atMs }
        cache = s
        version++
        try { f.parentFile?.mkdirs(); SafeIo.write(f, s.joinToString("") { it.line() + "\n" }.toByteArray()) } catch (_: Exception) {}
    }
}

sealed interface NoteCmd {
    data class Put(val note: HrNote) : NoteCmd
    data class Remove(val atMs: Long) : NoteCmd
}

/** How a range of several days is drawn: the line, one bar per day (Day ranges), or 30 days x 24 hours (Heat map). */
enum class HrMode(val label: String) { LINE("Line"), RANGES("Day ranges"), HEAT("Heat map") }

// ================================================================================================= share as a table

object HrCsv {
    /** "time,bpm,zone,source" then one row a minute with a reading (zone blank without your age). */
    fun minutes(s: HrSeries, zones: Zones?, zone: ZoneId): String {
        val b = StringBuilder("time,bpm,zone,source\n")
        val f = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)
        for (i in 0 until s.size) {
            val x = s.v[i]
            if (x.isNaN()) continue
            val bpm = x.roundToInt()
            b.append(f.format(Instant.ofEpochMilli(s.tAt(i)).atZone(zone))).append(',').append(bpm).append(',')
                .append(zones?.zoneOf(bpm)?.toString() ?: "").append(',')
                .append(when (s.src[i].toInt()) { HrSrc.LIVE.ordinal -> "band live"; HrSrc.SYNCED.ordinal -> "band synced"; else -> "" }).append('\n')
        }
        return b.toString()
    }

    fun rows(s: HrSeries): Int = s.v.count { !it.isNaN() }
}

// ================================================================================================= live HRV from beat intervals

/**
 * RMSSD per 5 minutes from the band's beat intervals while Air Live holds the link: successive differences of beat
 * intervals between 300 and 2,000 ms, a difference dropped when it is more than 20 % of the interval before (a missed
 * or extra beat), a bin shown from [MIN_N] differences. One small file a day, app-private.
 */
class LiveHrvStore(private val dir: File, zone: ZoneId? = null) {
    // critic C-5: the time zone is read at every write and read (a flight or a DST change while the app lives); tests fix it
    private val fixedZone = zone
    private val zone: ZoneId get() = fixedZone ?: ZoneId.systemDefault()

    /** A day held in memory, 5-minute bins from [start] (as LiveHeartStore.Held: critics C-38 and C-27 failure 2). */
    private class Held(val day: LocalDate, val start: Long, var sum: DoubleArray, var cnt: IntArray, val len0: Int, var loaded: Boolean) {
        var dirty = false
    }

    private var cur: Held? = null
    private val held = ArrayList<Held>()
    private val starts = DayStarts(dir)
    private var lastRr = 0
    private var lastAt = 0L

    private fun file(d: LocalDate) = File(dir, "$d.txt")
    private fun startIn(d: LocalDate, z: ZoneId): Long = d.atStartOfDay(z).toInstant().toEpochMilli()
    private fun binsIn(d: LocalDate, z: ZoneId): Int = (Minutes.minutesIn(d, z) + 4) / 5

    @Synchronized
    fun onRr(tMs: Long, rrs: List<Int>) {
        val o = openFor(tMs)
        if (tMs - lastAt > 3_000L) lastRr = 0
        lastAt = tMs
        val b0 = (tMs - o.start) / BIN_MS
        if (b0 < 0 || b0 >= CAP_BINS) return
        val b = b0.toInt()
        if (b >= o.sum.size) {
            val n = min(CAP_BINS, maxOf(b + 1, o.sum.size + 12))
            o.sum = o.sum.copyOf(n); o.cnt = o.cnt.copyOf(n)
        }
        if (b >= o.len0) starts.grew(o.day)
        for (rr in rrs) {
            if (rr !in 300..2000) { lastRr = 0; continue }
            if (lastRr > 0) {
                val df = rr - lastRr
                if (abs(df) <= 0.2 * lastRr) { o.sum[b] += df.toDouble() * df; o.cnt[b]++; o.dirty = true }
            }
            lastRr = rr
        }
    }

    /** The day [tMs] falls on in the zone now; a time-zone change alone keeps the open day and its start (critic C-38). */
    private fun openFor(tMs: Long): Held {
        val z = zone
        val d = Instant.ofEpochMilli(tMs).atZone(z).toLocalDate()
        cur?.let { if (it.day == d) return it }
        flushLocked()
        cur?.let { if (it.dirty) held += it }
        cur = null
        lastRr = 0
        held.firstOrNull { it.day == d }?.let { held.remove(it); cur = it; return it }
        while (held.size > MAX_HELD) held.removeAt(0)
        val s = starts.keep(d, startIn(d, z), binsIn(d, z))
        val n = maxOf(s.len, ((startIn(d.plusDays(1), z) - s.ms + BIN_MS - 1) / BIN_MS).toInt()).coerceIn(1, CAP_BINS)
        val o = Held(d, s.ms, DoubleArray(n), IntArray(n), s.len, false)
        load(o)
        cur = o
        return o
    }

    /** The file's bins as kept (from its own start), or null when there is no file; throws when it cannot be read. */
    private fun readRaw(d: LocalDate): Pair<DoubleArray, IntArray>? {
        val f = file(d)
        if (!f.exists()) return null
        val ls = SafeIo.lines(f) ?: return null
        val idx = ArrayList<Triple<Int, Double, Int>>()
        for (l in ls) {
            val p = l.split(':')
            val i = p.getOrNull(0)?.toIntOrNull() ?: continue
            if (i in 0 until CAP_BINS) idx += Triple(i, p.getOrNull(1)?.toDoubleOrNull() ?: 0.0, p.getOrNull(2)?.toIntOrNull() ?: 0)
        }
        val n = (idx.maxOfOrNull { it.first } ?: -1) + 1
        val s = DoubleArray(n); val c = IntArray(n)
        for ((i, v, k) in idx) { s[i] = v; c[i] = k }
        return s to c
    }

    /** Adds the file's bins to what [o] holds since it opened; false while the file cannot be read (C-27 failure 2: the key store). */
    private fun load(o: Held): Boolean {
        val r = try { readRaw(o.day) } catch (_: Exception) { return false }
        if (r != null) {
            val (s, c) = r
            if (s.size > o.sum.size) { o.sum = o.sum.copyOf(min(CAP_BINS, s.size)); o.cnt = o.cnt.copyOf(o.sum.size) }
            for (i in 0 until min(s.size, o.sum.size)) { o.sum[i] += s[i]; o.cnt[i] += c[i] }
        }
        o.loaded = true
        return true
    }

    @Synchronized fun flush() = flushLocked()

    private fun flushLocked() {
        val it = held.iterator()
        while (it.hasNext()) if (write(it.next())) it.remove()
        cur?.let { write(it) }
        starts.flush()
    }

    /** True = written (or nothing to write); false = kept for the next flush (never written plain, never as less). */
    private fun write(o: Held): Boolean {
        if (!o.dirty) return true
        if (!o.loaded && !load(o)) return false
        starts.keep(o.day, o.start, o.len0)
        return try {
            dir.mkdirs()
            SafeIo.write(file(o.day), (o.sum.indices).filter { o.cnt[it] > 0 }.joinToString("") { "$it:${String.format(Locale.US, "%.1f", o.sum[it])}:${o.cnt[it]}\n" }.toByteArray())
            o.dirty = false
            true
        } catch (_: Exception) { false }
    }

    private fun mem(d: LocalDate): Held? = cur?.takeIf { it.day == d } ?: held.firstOrNull { it.day == d }

    /**
     * RMSSD per 5 minutes for [d] from its midnight in the zone now (NaN = fewer than [MIN_N] differences), or null when nothing
     * was kept. Critic C-38: a day kept in another time zone has its bins placed by its own file's start, with the days beside it.
     */
    @Synchronized
    fun rmssd(d: LocalDate): FloatArray? {
        val z = zone
        val n = binsIn(d, z)
        val near = listOf(d.minusDays(1), d, d.plusDays(1))
        if (near.none { starts.moved(it, startIn(it, z)) }) {
            mem(d)?.let { return rmssd(it.sum.copyOf(n), it.cnt.copyOf(n)) }
            val (s, c) = (try { readRaw(d) } catch (_: Exception) { null }) ?: return null
            return rmssd(s.copyOf(n), c.copyOf(n))
        }
        val from = startIn(d, z)
        val s = DoubleArray(n); val c = IntArray(n)
        for (e in near) {
            val m = mem(e)
            val (es, ec, st) = if (m != null) Triple(m.sum, m.cnt, m.start) else {
                val r = (try { readRaw(e) } catch (_: Exception) { null }) ?: continue
                Triple(r.first, r.second, starts.of(e)?.ms ?: startIn(e, z))
            }
            val shift = Math.round((st - from) / BIN_MS.toDouble()).toInt()
            for (i in es.indices) {
                if (ec[i] == 0) continue
                val k = i + shift
                if (k in 0 until n) { s[k] += es[i]; c[k] += ec[i] }
            }
        }
        return rmssd(s, c)
    }

    @Synchronized fun deleteBefore(date: LocalDate) {
        dir.listFiles()?.forEach { f -> val d = try { LocalDate.parse(f.name.removeSuffix(".txt")) } catch (_: Exception) { null }; if (d != null && d.isBefore(date)) f.delete() }
        held.removeAll { it.day.isBefore(date) }
        cur?.takeIf { it.day.isBefore(date) }?.let { it.sum.fill(0.0); it.cnt.fill(0); it.dirty = false }
        starts.dropBefore(date)
    }

    @Synchronized fun deleteAll() {
        dir.listFiles()?.forEach { it.delete() }
        held.clear()
        starts.clear()
        cur?.let { o -> o.sum.fill(0.0); o.cnt.fill(0); o.dirty = false; o.loaded = true; starts.keep(o.day, o.start, o.len0) }
    }

    @Synchronized fun bytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        const val BIN_MS = 300_000L
        /** C-38: 50 hours of 5-minute bins at most (LiveHeartStore.CAP_SECS). */
        const val CAP_BINS = 600
        const val MAX_HELD = 3
        const val MIN_N = 30
        fun rmssd(s: DoubleArray, c: IntArray): FloatArray? {
            if (c.none { it >= MIN_N }) return null
            return FloatArray(s.size) { if (c[it] >= MIN_N) sqrt(s[it] / c[it]).toFloat() else Float.NaN }
        }
    }
}

// ================================================================================================= kept lanes per day

/**
 * What Health Connect gives only for the newest day or night (stage timeline, calories per hour, floors per minute, the
 * band's workouts), kept per day as it is read so earlier days keep their lanes. One small text file a day, app-private.
 */
class LaneStore(private val dir: File) {
    class Part(val stages: List<StageRun>? = null, val kcalHour: FloatArray? = null, val floors: IntArray? = null, val workouts: List<Triple<Long, Long, String>>? = null)

    private fun file(d: LocalDate) = File(dir, "$d.txt")

    @Synchronized
    fun get(d: LocalDate): Part? {
        val f = file(d)
        if (!f.exists()) return null
        return try { parse(SafeIo.lines(f) ?: return null) } catch (_: Exception) { null }
    }

    /** Merges [p] into the day's file: a part given replaces the one kept. */
    @Synchronized
    fun put(d: LocalDate, p: Part) {
        val o = get(d)
        val m = Part(p.stages ?: o?.stages, p.kcalHour ?: o?.kcalHour, p.floors ?: o?.floors, p.workouts ?: o?.workouts)
        try { dir.mkdirs(); SafeIo.write(file(d), lines(m).joinToString("\n").toByteArray()) } catch (_: Exception) {}
    }

    @Synchronized fun deleteBefore(date: LocalDate) { dir.listFiles()?.forEach { f -> val d = try { LocalDate.parse(f.name.removeSuffix(".txt")) } catch (_: Exception) { null }; if (d != null && d.isBefore(date)) f.delete() } }
    @Synchronized fun deleteAll() { dir.listFiles()?.forEach { it.delete() } }
    @Synchronized fun bytes(): Long = dir.listFiles()?.sumOf { it.length() } ?: 0L

    companion object {
        fun lines(p: Part): List<String> = listOfNotNull(
            p.stages?.let { s -> "stages=" + s.joinToString(";") { "${it.fromMs}:${it.toMs}:${it.stage}" } },
            p.kcalHour?.let { k -> "kcal=" + k.joinToString(";") { if (it.isNaN()) "" else String.format(Locale.US, "%.1f", it) } },
            p.floors?.let { f -> "floors=" + f.indices.filter { f[it] > 0 }.joinToString(";") { "$it:${f[it]}" } + "|" + f.size },
            p.workouts?.let { w -> "workouts=" + w.joinToString(";") { "${it.first}:${it.second}:${it.third.replace(':', ' ').replace(';', ' ')}" } },
        )

        fun parse(ls: List<String>): Part {
            var st: List<StageRun>? = null; var k: FloatArray? = null; var fl: IntArray? = null; var w: List<Triple<Long, Long, String>>? = null
            for (l in ls) {
                val (key, v) = l.split('=', limit = 2).let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
                when (key) {
                    "stages" -> st = v.split(';').filter { it.isNotEmpty() }.mapNotNull { e -> e.split(':').let { p -> if (p.size < 3) null else StageRun(p[0].toLong(), p[1].toLong(), p[2].toInt()) } }
                    "kcal" -> k = v.split(';').map { it.toFloatOrNull() ?: Float.NaN }.toFloatArray()
                    "floors" -> {
                        val (list, n) = v.split('|').let { (it.getOrNull(0) ?: "") to (it.getOrNull(1)?.toIntOrNull() ?: 1440) }
                        val a = IntArray(n)
                        list.split(';').filter { it.isNotEmpty() }.forEach { e -> val p = e.split(':'); val i = p[0].toInt(); if (i in 0 until n) a[i] = p[1].toInt() }
                        fl = a
                    }
                    "workouts" -> w = v.split(';').filter { it.isNotEmpty() }.mapNotNull { e -> e.split(':', limit = 3).let { p -> if (p.size < 3) null else Triple(p[0].toLong(), p[1].toLong(), p[2]) } }
                }
            }
            return Part(st, k, fl, w)
        }
    }
}

// ================================================================================================= everything one view adds

/**
 * 4.2c: what the graph's data features add to one [HrView], worked out with it off the main thread. Lanes for each day
 * of the window; for one day: rises, recovery, zones by hour, the distribution, day numbers; for several days: day ranges;
 * the heat map for 30 days; trends; the compare line; notes in the window.
 */
class DataExtra(
    val lanes: List<DayLanes>,
    val rises: List<Rise>, val restRises: Int, val restUsual: Int?,
    val recov: List<Recov>, val recovUsual: Map<String, RecovUsual>,
    val hours: List<HourCell>?,
    val dist: Dist?,
    val nums: DayNums?, val numsUsual: Map<NumKey, Usual>,
    val restTrend: List<Pair<LocalDate, Int>>, val hrvTrend: List<Pair<LocalDate, Double>>,
    val heat: HeatGrid?, val active: ActiveDay?,
    val ranges: List<DayRange>,
    val compare: HrCompare?,
    val notes: List<HrNote>,
    /** Round 7 P-108: the finished efforts of the [HrDataLoad.BACK] days before, for the 1-minute drop of HEART's workout usual. */
    val recPast: List<Recov> = emptyList(),
    /** Round 7 P-109: THE dip of the night that ended on the day shown, from the graph's minutes ([HrDataLoad.nightDip]). */
    val dip: NightCurve? = null,
) {
    /** The lanes of the day holding [t]. */
    fun lanesAt(t: Long): DayLanes? = lanes.firstOrNull { t >= it.startMs && t < it.startMs + it.minutes * 60_000L }
}

/** What the data features read besides the heart days (the engine gives the real ones; renders give made-up ones). */
interface LaneSource {
    fun lanes(d: LocalDate): DayLanes? = null
    fun notes(): List<HrNote> = emptyList()
    /** The band's nightly HRV by day (the trend). */
    fun hrvs(): Map<LocalDate, Double> = emptyMap()
}

object HrDataLoad {
    /** Earlier days the usuals look back over. */
    const val BACK = 30 // round 5 C-78: the 30 days before, as HEART's usual drop

    fun extra(
        v: HrView, zones: Zones?, zone: ZoneId, day: (LocalDate) -> HeartDay?, src: LaneSource?, rests: Map<LocalDate, Int>,
        cmp: ComparePick, hm: (Long) -> String, openRec: Long?,
    ): DataExtra {
        // 5.2 V10: days as the window cut them (from the day's end when it is later than midnight)
        val today = DayClock.dayOfMs(v.nowMs, zone, v.win.endMin)
        val lanes = v.win.days.mapNotNull { d -> src?.lanes(d) }
        val single = v.win.days.size == 1 && v.pick.range != HrRange.LIVE
        val d0 = v.win.days.lastOrNull() ?: today
        val hd = if (single) day(d0) else null
        val ln = lanes.firstOrNull { it.date == d0 }
        val upTo = hd?.let { min(it.upTo, it.minutes) } ?: 0
        val byMin = if (d0 == today) ((v.nowMs - DayClock.startMs(d0, zone, v.win.endMin)) / 60_000L).toInt() else upTo
        // earlier days, for the usuals (29 before the shown day)
        val back = if (single) (1..BACK).map { d0.minusDays(it.toLong()) } else emptyList()
        val rises = if (hd != null && ln != null) Rises.of(hd.bpm, upTo, hd.startMs, zones, ln, hm) else emptyList()
        val restN = rises.count { it.cause == RiseCause.REST }
        val restPast = if (hd != null) back.mapNotNull { d -> val h = day(d) ?: return@mapNotNull null; val l = src?.lanes(d)?.takeIf { it.hasSteps } ?: return@mapNotNull null; Rises.of(h.bpm, min(h.upTo, h.minutes), h.startMs, zones, l, hm).count { it.cause == RiseCause.REST } } else emptyList()
        val recov = if (hd != null) Recovery.of(ln, hd.bpm, upTo, hd.secs, hd.startMs, zones, v.nowMs, openRec.takeIf { d0 == today }, hd.synced) else emptyList()
        val recPast = if (hd != null) back.flatMap { d -> val h = day(d) ?: return@flatMap emptyList(); Recovery.of(src?.lanes(d), h.bpm, min(h.upTo, h.minutes), h.secs, h.startMs, zones, v.nowMs, null, h.synced) } else emptyList()
        val hours = if (hd != null && zones != null) HourZones.of(hd.bpm, hd.src, upTo, zones) else null
        val sameWd = if (hd != null) (1..4).mapNotNull { k -> day(d0.minusWeeks(k.toLong()))?.takeIf { it.bpm.count { b -> b > 0 } >= HrPro.USUAL_MIN }?.bpm } else emptyList()
        val dist = if (hd != null) Dists.of(hd.bpm, upTo, sameWd) else null
        val rest = v.rest?.takeIf { it.second == d0 }?.first
        // round 7 P-109: the Night dip is THE dip of the night that ended on the day (nightDip), its usual the same dip of each
        // day before
        val dip0 = if (hd != null) nightDip(d0, zone, day, src) else null
        val nums = if (hd != null) DayNumbers.of(hd.bpm, if (d0 == today) byMin else upTo, hd.startMs, { m -> ln?.asleepAt(hd.startMs + m * 60_000L) ?: false }, rest, dipPct(dip0)) else null
        val numsU = if (hd != null) DayNumbers.usual(back.mapNotNull { d ->
            if (d in DayTags.now) return@mapNotNull null // 4.6 W2: tagged days left out of the usual
            val h = day(d) ?: return@mapNotNull null
            if (h.bpm.none { it > 0 }) return@mapNotNull null
            val l = src?.lanes(d)
            DayNumbers.of(h.bpm, min(if (d0 == today) byMin else h.minutes, h.upTo), h.startMs, { m -> l?.asleepAt(h.startMs + m * 60_000L) ?: false }, rests[d], dipPct(nightDip(d, zone, day, src)))
        }) else emptyMap()
        val end = v.win.days.lastOrNull() ?: today
        // round 7 C-172: the 30 days before the newest point (YourUsual's window) plus the newest
        val restT = rests.filterKeys { !it.isAfter(end) && !it.isBefore(end.minusDays(30)) }.toSortedMap().map { it.key to it.value }
        val hrvT = src?.hrvs().orEmpty().filterKeys { !it.isAfter(end) && !it.isBefore(end.minusDays(30)) }.toSortedMap().map { it.key to it.value }
        val d30 = (29 downTo 0).map { end.minusDays(it.toLong()) }
        val heat = if (v.pick.range == HrRange.D30) HeatMap.of(d30, day) else null
        val active = if (v.pick.range == HrRange.D30 || cmp.kind == CompareKind.ACTIVE) HeatMap.active(d30, day, zones) else null
        val ranges = if (v.win.days.size >= 2) v.win.days.map { d -> DayRanges.of(d, day(d), lanes.firstOrNull { it.date == d }, rests[d], zones) } else emptyList()
        val compare = if (single && hd != null && cmp.kind != CompareKind.NONE) compareOf(cmp, d0, hd.startMs, day, zones, if (d0 == today) byMin else hd.minutes, active, v) else null
        val notes = src?.notes().orEmpty().filter { it.atMs >= v.win.fromMs && it.atMs < v.win.toMs }
        return DataExtra(
            lanes, rises, restN, if (restPast.size >= DayNumbers.NEED) HrPro.median(restPast) else null,
            recov, Recovery.usual(recPast), hours, dist, nums, numsU, restT, hrvT, heat, active, ranges, compare, notes,
            recPast.filter { !it.open }, dip0,
        )
    }

    /**
     * Round 7 P-109 + C-127: the Night dip of [d]: THE dip (Insights.nightDip, the function Last night and the sleep score
     * read) of the night that ended on [d] (its day line, DayLanes.rec), against the waking hours of the day before with
     * that day's own sleep left out (Insights.sleptOn), on the graph's minutes. Null with no night or too few minutes.
     */
    fun nightDip(d: LocalDate, zone: ZoneId, day: (LocalDate) -> HeartDay?, src: LaneSource?): NightCurve? {
        val ls = src ?: return null
        val n = ls.lanes(d)?.rec?.night ?: return null
        val on = Insights.dipDay(n, zone)
        val before = ls.lanes(on)?.rec
        val hds = listOfNotNull(day(on), day(d)).distinct()
        val hr = Insights.HrAt { t ->
            val ms = t.toEpochMilli()
            hds.firstOrNull { ms >= it.startMs && ms < it.startMs + it.minutes * 60_000L }?.let { h -> h.bpm[((ms - h.startMs) / 60_000L).toInt()] } ?: 0
        }
        return Insights.nightDip(n, Insights.sleptOn(listOfNotNull(before), on), hr, zone, before?.hrAvg)
    }

    /** Round 7 P-109: a dip as the pages write it, in whole % (Fmt.pct's rounding). */
    fun dipPct(c: NightCurve?): Int? = c?.let { Insights.dipOf(it) }?.let { (it * 100).roundToInt() }

    private fun compareOf(cmp: ComparePick, shown: LocalDate, start: Long, day: (LocalDate) -> HeartDay?, zones: Zones?, byMin: Int, active: ActiveDay?, v: HrView): HrCompare? {
        if (cmp.kind == CompareKind.USUAL) {
            val g = v.pro?.usual?.ghost ?: HrPro.usual(shown, day, zones, 1440, weekday = true)?.ghost ?: return null
            val s = Compares.ghost(g, start)
            val (z, h, l) = Compares.nums(s, byMin, zones)
            val wd = shown.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.ENGLISH)
            return HrCompare(cmp, null, "usual $wd", s, z, h, l)
        }
        val d = Compares.day(cmp.kind, shown, cmp.day, active) ?: return null
        if (d == shown) return null
        val hd = day(d) ?: return null
        val s = Compares.shifted(hd, start)
        val (z, h, l) = Compares.nums(s, byMin, zones)
        return HrCompare(cmp, d, Fmt.weekday(d), s, z, h, l)
    }
}
