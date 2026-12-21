package app.small.airlive

import android.content.Context
import android.hardware.Sensor
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.12 fork C: the circuit as strength work.
 * - Q1 rep speed fade ([RepFade]): the time of each rep from the sensor that counted it (CircuitRun.repT, CircuitLive.repT);
 *   the last 3 rep times against the first 3, the rep where the set came close to its limit, and set against set.
 * - Q2 push, pull and legs balance ([PushPull]): this week's reps by movement type and the push-to-pull ratio against the 4
 *   weeks before.
 * - Q3 the monthly strength benchmarks ([Bench], [BenchTest], "test:bench"): six short tests, each counted or clocked, checked
 *   by you before it is kept with the band's peak heart rate; due again 30 days after; a trend per benchmark.
 * - Q5 circuit time ([CircuitTimes]): total, work and rest time from the work spans (CircuitRun.work), reps a minute of work.
 * - Q8 your best hour to train ([TrainHour]): circuits and band workouts in 2-hour slots, shown from 5 sessions a slot.
 * Fixed, written-out methods only (means, medians, a least-squares slope). Every heart value is the band's. The beats each
 * circuit used are worked out from the band's minutes in the background ([StrengthWork]) and kept in filesDir/strength.
 */

// ---------------------------------------------------------------- Q1 rep speed fade

/** One rep's time: its number among the set's timed reps (1 = the first) and the gap before it (ms). */
data class RepTime(val rep: Int, val ms: Int)

/**
 * Q1: one set. [reps] = counted (tapped ones too), [timedReps] = the reps the sensor timed, [times] = rep times with the
 * pauses left out ([pauses] counts them), [first3] / [last3] = the means of the first and last 3 rep times (ms), [fade] =
 * last3 / first3 - 1 (null under [RepFade.NEED] rep times), [mark] = the rep marked as close to the limit.
 */
data class SetFade(
    val name: String,
    val reps: Int,
    val timedReps: Int,
    val times: List<RepTime>,
    val pauses: Int,
    val first3: Double?,
    val last3: Double?,
    val fade: Double?,
    val mark: Int?,
    /** A timed move (seconds, the plank): no reps to time. */
    val timedMove: Boolean = false,
) {
    val enough: Boolean get() = fade != null
    val close: Boolean get() = fade != null && fade >= RepFade.LIMIT - 1e-9
}

object RepFade {
    /** A gap over this is a pause, not a rep (left out and counted). */
    const val PAUSE_MS = 15_000L
    /** Rep times a set needs for its fade (so the first 3 and the last 3 never overlap). */
    const val NEED = 6
    /** A fade of 30 % or more: close to the limit. */
    const val LIMIT = 0.30
    const val USUAL_DAYS = 28L
    const val USUAL_NEED = 3

    /** Rep times from the reps' times (any one time base) and the set's work start in the same base (null = unknown). */
    fun times(reps: List<Long>, from: Long?): Pair<List<RepTime>, Int> {
        val out = ArrayList<RepTime>()
        var pauses = 0
        var prev = from
        reps.sorted().forEachIndexed { i, t ->
            val p = prev
            if (p != null) {
                val g = t - p
                if (g > PAUSE_MS) pauses++ else if (g > 0) out += RepTime(i + 1, g.toInt())
            }
            prev = t
        }
        return out to pauses
    }

    fun set(name: String, reps: Int, repT: List<Long>, from: Long?, timedMove: Boolean = false): SetFade {
        if (timedMove) return SetFade(name, reps, 0, emptyList(), 0, null, null, null, null, true)
        val (ts, pauses) = times(repT, from)
        if (ts.size < NEED) return SetFade(name, reps, repT.size, ts, pauses, null, null, null, null)
        val f3 = ts.take(3).map { it.ms.toDouble() }.average()
        val l3 = ts.takeLast(3).map { it.ms.toDouble() }.average()
        if (f3 <= 0.0) return SetFade(name, reps, repT.size, ts, pauses, null, null, null, null)
        val fade = l3 / f3 - 1
        val mark = if (fade >= LIMIT - 1e-9) {
            (2 until ts.size).firstOrNull { i -> (ts[i].ms + ts[i - 1].ms + ts[i - 2].ms) / 3.0 >= (1 + LIMIT) * f3 - 1e-9 }?.let { ts[it].rep }
        } else null
        return SetFade(name, reps, repT.size, ts, pauses, f3, l3, fade, mark)
    }

    /** Exercise [k] of a kept circuit (rep times in ms after its start; the work span's start, when kept, starts rep 1). */
    fun setOf(r: CircuitRun, k: Int): SetFade = set(
        r.names[k], r.reps.getOrElse(k) { 0 }, r.repT.getOrNull(k).orEmpty().map { it.toLong() }, r.work.getOrNull(k)?.first?.toLong(),
        Moves.of(r.names[k])?.timed == true,
    )

    fun run(r: CircuitRun): List<SetFade> = r.names.indices.map { setOf(r, it) }

    /** False for a circuit kept before 4.12 (no rep times, no work spans). */
    fun hasTimes(r: CircuitRun): Boolean = r.repT.isNotEmpty() || r.work.isNotEmpty()

    /** The set in progress of a circuit running now (epoch ms); null before it has an exercise. */
    fun live(l: CircuitLive): SetFade? {
        val e = l.current ?: return null
        val k = l.index
        return set(e.name, l.reps.getOrElse(k) { 0 }, l.repT.getOrNull(k).orEmpty(), l.workFrom.getOrNull(k)?.takeIf { it != 0L }, e.timed)
    }

    /** The same exercise's fades over the 4 weeks before [before]: their median (from [USUAL_NEED] sets), sets, tagged days' sets left out. */
    data class Usual(val median: Double?, val sets: Int, val tagged: Int)

    fun usual(runs: List<CircuitRun>, name: String, before: Long, zone: ZoneId, tags: Set<LocalDate> = emptySet()): Usual {
        val from = before - USUAL_DAYS * 86_400_000L
        val fades = ArrayList<Double>()
        var tagged = 0
        for (r in runs) {
            if (r.start < from || r.start >= before) continue
            val k = r.names.indexOf(name)
            if (k < 0) continue
            val f = setOf(r, k).fade ?: continue
            if (DayClock.dayOfMs(r.start, zone) in tags) { tagged++; continue }
            fades += f
        }
        return Usual(if (fades.size >= USUAL_NEED) Stats.median(fades) else null, fades.size, tagged)
    }

    /** Q8: a whole circuit's mean rep time (ms, pauses left out); null without rep times. */
    fun meanRep(r: CircuitRun): Double? = run(r).flatMap { it.times }.map { it.ms.toDouble() }.takeIf { it.isNotEmpty() }?.average()

    /** "34 % slower", "5 % faster", "the same speed". */
    fun words(fade: Double): String {
        val p = (fade * 100).roundToInt()
        return when {
            p > 0 -> "$p % slower"
            p < 0 -> "${-p} % faster"
            else -> "the same speed"
        }
    }

    /** "2.1 s" */
    fun secs(ms: Double): String = String.format(Locale.US, "%.1f s", ms / 1000)
}

// ---------------------------------------------------------------- Q2 push, pull and legs

enum class MoveGroup(val word: String) { PUSH("Push"), PULL("Pull"), LEGS("Legs"), WHOLE("Whole body"), CORE("Core"), OTHER("Other") }

/** Q2: one week's counted reps by group (from [from], a Monday), the plank's seconds apart, circuits, and tagged days left out. */
data class WeekReps(val from: LocalDate, val reps: Map<MoveGroup, Int>, val plankS: Int, val circuits: Int, val tagged: Int = 0) {
    fun of(g: MoveGroup): Int = reps[g] ?: 0
    /** Push reps over pull reps (null without pull reps). */
    val ratio: Double? get() = if (of(MoveGroup.PULL) > 0) of(MoveGroup.PUSH).toDouble() / of(MoveGroup.PULL) else null
}

/** Q2: this week (up to the day shown), the 4 weeks before (newest first), their median ratio and the skip rule's side. */
data class PushPullView(val week: WeekReps, val before: List<WeekReps>, val usualRatio: Double?, val ratioWeeks: Int, val skipped: MoveGroup?)

object PushPull {
    const val SKIP_OTHER = 30
    const val WEEKS = 4
    const val USUAL_NEED = 2

    fun group(name: String): MoveGroup = when (name) {
        "Push-ups", "Incline push-ups", "Knee push-ups", "Dips" -> MoveGroup.PUSH
        "Pull-ups", "Assisted pull-ups" -> MoveGroup.PULL
        "Squats", "Jump squats", "Lunges" -> MoveGroup.LEGS
        "Burpees", "Jumping jacks", "Skips" -> MoveGroup.WHOLE
        "Plank" -> MoveGroup.CORE
        else -> MoveGroup.OTHER
    }

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** The week from [from] (7 days, local), up to [upTo] inclusive; runs on days in [leaveOut] are left out and counted. */
    fun week(runs: List<CircuitRun>, from: LocalDate, zone: ZoneId, upTo: LocalDate = from.plusDays(6), leaveOut: Set<LocalDate> = emptySet()): WeekReps {
        val to = minOf(from.plusDays(6), upTo)
        val reps = LinkedHashMap<MoveGroup, Int>()
        var plank = 0
        var n = 0
        val tagged = HashSet<LocalDate>()
        for (r in runs) {
            val d = DayClock.dayOfMs(r.start, zone)
            if (d.isBefore(from) || d.isAfter(to)) continue
            if (d in leaveOut) { tagged += d; continue }
            n++
            r.names.forEachIndexed { k, name ->
                val v = r.reps.getOrElse(k) { 0 }
                val g = group(name)
                when {
                    g == MoveGroup.CORE -> plank += v
                    Moves.of(name)?.timed == true -> {}
                    else -> reps[g] = (reps[g] ?: 0) + v
                }
            }
        }
        return WeekReps(from, reps, plank, n, tagged.size)
    }

    /** "Pull is being skipped" only when one side has 0 reps and the other [SKIP_OTHER] or more; else null. */
    fun skipped(w: WeekReps): MoveGroup? = when {
        w.of(MoveGroup.PULL) == 0 && w.of(MoveGroup.PUSH) >= SKIP_OTHER -> MoveGroup.PULL
        w.of(MoveGroup.PUSH) == 0 && w.of(MoveGroup.PULL) >= SKIP_OTHER -> MoveGroup.PUSH
        else -> null
    }

    fun view(runs: List<CircuitRun>, date: LocalDate, zone: ZoneId, tags: Set<LocalDate> = emptySet()): PushPullView {
        val m = monday(date)
        val week = week(runs, m, zone, date)
        val before = (1..WEEKS).map { week(runs, m.minusWeeks(it.toLong()), zone, leaveOut = tags) }
        val ratios = before.mapNotNull { it.ratio }
        return PushPullView(week, before, if (ratios.size >= USUAL_NEED) Stats.median(ratios) else null, ratios.size, skipped(week))
    }

    fun ratioWords(r: Double?): String = r?.let { String.format(Locale.US, "%.1f to 1", it) } ?: "no pull reps"
}

// ---------------------------------------------------------------- Q5 circuit time

/**
 * Q5: one kept circuit's clock. [totalMs] = end minus start; [workMs] = the work spans summed, [restMs] = the gaps between
 * them (both null for a circuit kept before 4.12); [repsPerMin] = counted reps over the work minutes of counted exercises
 * ([timedMoves] left out).
 */
data class CircuitTime(
    val start: Long, val key: String, val totalMs: Long, val workMs: Long?, val restMs: Long?,
    val reps: Int, val countedWorkMs: Long?, val repsPerMin: Double?, val timedMoves: List<String>,
) {
    val spans: Boolean get() = workMs != null
}

/** Q5: the newest run against the newest run of the same circuit [days] days before it (21 or more). */
data class TimeProgress(val now: CircuitTime, val then: CircuitTime, val days: Int) {
    val fasterMs: Long get() = then.totalMs - now.totalMs
}

object CircuitTimes {
    const val LAST = 8
    const val APART_DAYS = 21L
    /** Within 5 s counts as the same time. */
    const val SAME_MS = 5_000L
    /** Reps a minute need 10 s of counted work. */
    const val MIN_WORK_MS = 10_000L

    fun of(r: CircuitRun): CircuitTime {
        val total = (r.end - r.start).coerceAtLeast(0)
        val timed = r.names.filter { Moves.of(it)?.timed == true }
        if (r.work.isEmpty()) return CircuitTime(r.start, r.key, total, null, null, r.totalReps, null, null, timed)
        val spans = r.work.mapIndexed { k, w -> Triple(k, w.first.toLong(), w.second.toLong()) }
        val work = spans.sumOf { (it.third - it.second).coerceAtLeast(0) }
        val sorted = spans.sortedBy { it.second }
        val rest = sorted.zipWithNext().sumOf { (a, b) -> (b.second - a.third).coerceAtLeast(0) }
        val counted = spans.filter { Moves.of(r.names.getOrElse(it.first) { "" })?.timed != true }.sumOf { (it.third - it.second).coerceAtLeast(0) }
        val reps = r.totalReps
        val perMin = if (counted >= MIN_WORK_MS && reps > 0) reps / (counted / 60_000.0) else null
        return CircuitTime(r.start, r.key, total, work, rest, reps, counted, perMin, timed)
    }

    /** The last [LAST] runs of the circuit [key] started up to [upTo], oldest first. */
    fun same(runs: List<CircuitRun>, key: String, upTo: Long = Long.MAX_VALUE): List<CircuitTime> =
        runs.filter { it.key == key && it.start <= upTo }.sortedBy { it.start }.takeLast(LAST).map(::of)

    /** [latest] against the newest run of its circuit [APART_DAYS]+ days before it (runs on tagged days left out). */
    fun progress(runs: List<CircuitRun>, latest: CircuitRun, zone: ZoneId, tags: Set<LocalDate> = emptySet()): TimeProgress? {
        val then = runs.filter {
            it.key == latest.key && it.start <= latest.start - APART_DAYS * 86_400_000L &&
                DayClock.dayOfMs(it.start, zone) !in tags
        }.maxByOrNull { it.start } ?: return null
        val days = ChronoUnit.DAYS.between(DayClock.dayOfMs(then.start, zone), DayClock.dayOfMs(latest.start, zone)).toInt()
        return TimeProgress(of(latest), of(then), days)
    }

    /** "Same reps, 1 min 10 s faster than 4 weeks ago". */
    fun line(p: TimeProgress): String {
        val weeks = (p.days / 7.0).roundToInt()
        val ago = if (weeks >= 2) "$weeks weeks ago" else "${p.days} days ago"
        val f = p.fasterMs
        val speed = when {
            f > SAME_MS -> "${dur(f)} faster than $ago"
            f < -SAME_MS -> "${dur(-f)} slower than $ago"
            else -> "in about the same time as $ago"
        }
        return if (p.now.reps == p.then.reps) "Same reps, $speed" else "${p.now.reps} reps against ${p.then.reps}, $speed"
    }

    /** "9 min 10 s", "45 s", "12 min". */
    fun dur(ms: Long): String {
        val s = (ms / 1000.0).roundToInt()
        return when {
            s < 60 -> "$s s"
            s % 60 == 0 -> "${s / 60} min"
            else -> "${s / 60} min ${s % 60} s"
        }
    }
}

// ---------------------------------------------------------------- Q8 your best hour to train

/** Q8: one session. Circuits: [beats] used, [perMin] = beats over the circuit's minutes (its average bpm), live [peak], [drop1], mean [repMs]. Band
 *  workouts: [avg] (also [perMin]), [peak] = highest, [drop2], [load]. */
data class HourSession(
    val t: Long, val circuit: Boolean, val key: String?, val beats: Double?, val perMin: Double?, val peak: Int?,
    val drop1: Int?, val drop2: Int?, val repMs: Double?, val load: Int? = null,
)

/** Q8: one 2-hour slot from [fromH]: sessions and the medians (null = no value to take one from). */
data class HourSlot(val fromH: Int, val n: Int, val perMin: Double?, val peak: Double?, val drop: Double?, val repMs: Double?, val load: Double? = null) {
    val shown: Boolean get() = n >= TrainHour.NEED
    val words: String get() = TrainHour.slotWords(fromH)
}

/** Q8: the same circuit ([key]) in its cheapest and dearest slot (each with [TrainHour.NEED]+ runs): median beats a run. */
data class SameSlots(val key: String, val lowH: Int, val highH: Int, val low: Double, val high: Double, val nLow: Int, val nHigh: Int, val runs: Int) {
    val pct: Double get() = if (high > 0) (high - low) / high * 100 else 0.0
}

data class TrainHourView(
    val circuits: List<HourSlot>, val workouts: List<HourSlot>, val same: SameSlots?,
    val nCircuits: Int, val nWorkouts: Int, val tagged: Int,
) {
    val sessions: Int get() = nCircuits + nWorkouts
}

object TrainHour {
    const val NEED = 5
    const val DAYS = 90L
    /** A circuit's beats count with band readings over 80 % of its time. */
    const val COVER = 0.8

    fun slotOf(t: Long, zone: ZoneId): Int = Instant.ofEpochMilli(t).atZone(zone).hour / 2 * 2

    fun slotWords(fromH: Int): String = String.format(Locale.US, "%02d:00 to %02d:00", fromH, (fromH + 2) % 24)

    /**
     * The beats a span used from the band's minutes of its day ([hr] per minute from [dayStart], 0 = no reading): each
     * minute's bpm times its share of the span's seconds in it; the seconds with no reading filled at the read seconds' rate;
     * null under [COVER] of the span read.
     */
    fun beatsUsed(start: Long, end: Long, hr: IntArray, dayStart: Long): Double? {
        if (end <= start) return null
        val totalS = (end - start) / 1000.0
        var beats = 0.0
        var readS = 0.0
        var m = Math.floorDiv(start - dayStart, 60_000L)
        val last = Math.floorDiv(end - 1 - dayStart, 60_000L)
        while (m <= last) {
            val a = max(start, dayStart + m * 60_000L)
            val b = min(end, dayStart + (m + 1) * 60_000L)
            val ov = (b - a) / 1000.0
            val v = if (m >= 0 && m < hr.size) hr[m.toInt()] else 0
            if (v > 0 && ov > 0) { beats += v * ov / 60.0; readS += ov }
            m++
        }
        if (readS <= 0 || readS < COVER * totalS - 1e-9) return null
        return beats * totalS / readS
    }

    fun circuit(r: CircuitRun, beats: Double?): HourSession {
        val ct = CircuitTimes.of(r)
        // the beats over the circuit's whole time (rest included) = its average heart rate, so slots compare circuits of any length
        val allMin = ct.totalMs / 60_000.0
        return HourSession(r.start, true, r.key, beats, if (beats != null && allMin > 0) beats / allMin else null, r.peakHr, r.drop60, null, RepFade.meanRep(r))
    }

    fun workout(wi: WorkoutIns): HourSession {
        val w = wi.w
        val minutes = (w.end.toEpochMilli() - w.start.toEpochMilli()) / 60_000.0
        return HourSession(w.start.toEpochMilli(), false, w.type, w.avgHr?.let { it * minutes }, w.avgHr?.toDouble(), w.maxHr, null, wi.drop2, null, wi.load)
    }

    fun sessions(runs: List<CircuitRun>, beats: Map<Long, Double>, workouts: List<WorkoutIns>): List<HourSession> =
        runs.map { circuit(it, beats[it.start]) } + workouts.map { workout(it) }

    /** The last [DAYS] days up to [now], tagged days left out and counted. */
    fun view(sessions: List<HourSession>, zone: ZoneId, now: Long, tags: Set<LocalDate> = emptySet()): TrainHourView {
        val from = now - DAYS * 86_400_000L
        fun day(t: Long) = DayClock.dayOfMs(t, zone)
        val inSpan = sessions.filter { it.t in from..now }
        val tagged = inSpan.count { day(it.t) in tags }
        val use = inSpan.filter { day(it.t) !in tags }
        val c = use.filter { it.circuit }
        val w = use.filter { !it.circuit }
        fun med(xs: List<Double>): Double? = Stats.median(xs)
        val cs = c.groupBy { slotOf(it.t, zone) }.toSortedMap().map { (h, l) ->
            HourSlot(h, l.size, med(l.mapNotNull { it.perMin }), med(l.mapNotNull { it.peak?.toDouble() }), med(l.mapNotNull { it.drop1?.toDouble() }), med(l.mapNotNull { it.repMs }))
        }
        val ws = w.groupBy { slotOf(it.t, zone) }.toSortedMap().map { (h, l) ->
            HourSlot(h, l.size, med(l.mapNotNull { it.perMin }), med(l.mapNotNull { it.peak?.toDouble() }), med(l.mapNotNull { it.drop2?.toDouble() }), null, med(l.mapNotNull { it.load?.toDouble() }))
        }
        return TrainHourView(cs, ws, same(c, zone), c.size, w.size, tagged)
    }

    /** The circuit with the most runs among those with [NEED]+ runs (and beats) in two slots or more; null = none yet. */
    fun same(c: List<HourSession>, zone: ZoneId): SameSlots? {
        var best: SameSlots? = null
        for ((key, l) in c.filter { it.key != null && it.beats != null }.groupBy { it.key!! }) {
            val slots = l.groupBy { slotOf(it.t, zone) }.filterValues { it.size >= NEED }
                .mapValues { (_, v) -> (Stats.median(v.map { it.beats!! }) ?: 0.0) to v.size }
            if (slots.size < 2) continue
            val lo = slots.entries.minByOrNull { it.value.first }!!
            val hi = slots.entries.maxByOrNull { it.value.first }!!
            val cand = SameSlots(key, lo.key, hi.key, lo.value.first, hi.value.first, lo.value.second, hi.value.second, slots.values.sumOf { it.second })
            if (best == null || cand.runs > best.runs) best = cand
        }
        return best
    }

    /** "Between 17:00 and 19:00 the same circuit costs 6 % fewer beats than between 09:00 and 11:00". */
    fun line(s: SameSlots): String {
        val p = s.pct.roundToInt()
        return if (p < 1) "The same circuit costs about the same beats ${between(s.lowH)} as ${between(s.highH)}"
        else "${between(s.lowH).replaceFirstChar { it.uppercase() }} the same circuit costs $p % fewer beats than ${between(s.highH)}"
    }

    /** "between 18:00 and 20:00". */
    fun between(fromH: Int): String = String.format(Locale.US, "between %02d:00 and %02d:00", fromH, (fromH + 2) % 24)

    /** "Push-ups, squats, pull-ups" from a circuit key. */
    fun keyWords(key: String): String = key.split('+').joinToString(", ").lowercase().replaceFirstChar { it.uppercase() }
}

// ---------------------------------------------------------------- Q3 strength benchmarks

enum class BenchHow { NEAR, MOTION, HOLD }

/** Q3: the six benchmarks, in the routine's order. [limitS] = a fixed count time; [mins] = minutes it takes in U8's routine. */
enum class Bench(
    val id: String, val short: String, val title: String, val key: String, val unit: String, val how: BenchHow, val limitS: Int?,
    val mins: Int, val near: Double, val step: String, val doIt: String, val method: String,
) {
    PUSHUPS(
        "pushups", "Push-ups", "Most push-ups in one set", "lab.benchPushups", "reps", BenchHow.NEAR, null, 2, 2.0,
        "one set, as many as you can",
        "Phone on the floor under your chest. As many push-ups as you can in one set, chest down to the phone each time.",
        "the most push-ups in one set, counted by the phone's proximity sensor under your chest and checked by you, with the band's peak heart rate",
    ),
    PULLUPS(
        "pullups", "Pull-ups", "Most pull-ups", "lab.benchPullups", "reps", BenchHow.MOTION, null, 2, 1.0,
        "one set, as many as you can",
        "Phone in a trouser pocket. As many full pull-ups as you can in one set, arms straight at the bottom.",
        "the most pull-ups in one set, counted by the phone's motion sensor in your pocket and checked by you, with the band's peak heart rate",
    ),
    PLANK(
        "plank", "Plank", "Plank hold", "lab.benchPlank", "s", BenchHow.HOLD, null, 3, 10.0,
        "hold as long as you can",
        "Get into the plank on the 5-second count and hold, body straight, as long as you can. Stop the clock when you drop.",
        "the seconds you held a plank, by the phone's clock from Go until you stopped it, checked by you",
    ),
    HANG(
        "hang", "Dead hang", "Dead hang", "lab.benchHang", "s", BenchHow.HOLD, null, 2, 5.0,
        "hang as long as you can",
        "Hang from a bar with straight arms from Go for as long as you can. Stop the clock when you let go.",
        "the seconds you hung from a bar, by the phone's clock from Go until you stopped it, checked by you",
    ),
    WALLSIT(
        "wallsit", "Wall sit", "Wall sit", "lab.benchWallSit", "s", BenchHow.HOLD, null, 3, 10.0,
        "hold as long as you can",
        "Back flat to a wall, thighs level with the floor, from Go for as long as you can. Stop the clock when you stand.",
        "the seconds you held a wall sit, by the phone's clock from Go until you stopped it, checked by you",
    ),
    SITSTAND(
        "sitstand", "Sit-to-stands", "Sit-to-stands in 30 seconds", "lab.benchSitStand", "reps", BenchHow.MOTION, 30, 2, 2.0,
        "30 seconds, as many as you can",
        "Phone in a trouser pocket, a chair behind you. From Go, stand up fully and sit down again as many times as you can in 30 seconds.",
        "the sit-to-stands in 30 seconds, counted by the phone's motion sensor in your pocket and checked by you, with the band's peak heart rate",
    );

    val hold: Boolean get() = how == BenchHow.HOLD
    /** The sensor that counts it (null = a clock). */
    val sensor: Int? get() = when (how) { BenchHow.NEAR -> Sensor.TYPE_PROXIMITY; BenchHow.MOTION -> Sensor.TYPE_ACCELEROMETER; BenchHow.HOLD -> null }
}

/** Q3's trend of one benchmark: its last [Benchmarks.TREND_N] results, the slope a month (from 3), its best result. */
data class BenchTrend(val pts: List<LabResult>, val perMonth: Double?, val best: LabResult?)

object Benchmarks {
    const val EVERY_DAYS = 30L
    const val TREND_N = 12
    const val TREND_NEED = 3
    /** The count before Go. */
    const val READY_S = 5
    /** The peak is the band's highest reading from Go until this long after the end. */
    const val PEAK_AFTER_MS = 15_000L
    /**
     * Round 6 C-145 (battery rule): a pocket bench (it keeps the phone awake) stops counting 5 min after Go, and a check
     * left alone 5 min ends as Stop does (keeps the number shown).
     */
    const val POCKET_CAP_MS = 5 * 60_000L

    val minutes: Int get() = Bench.entries.sumOf { it.mins }

    fun of(id: String): Bench? = Bench.entries.firstOrNull { it.id == id }

    /** "bench.plank" (a check-up step's route) -> the plank; "bench" -> null. */
    fun fromRoute(id: String): Bench? = if (id.startsWith("bench.")) of(id.removePrefix("bench.")) else null

    fun last(results: List<LabResult>, b: Bench): LabResult? = results.lastOrNull { it.key == b.key }

    /** The next due day: 30 days after the last one done. */
    fun due(last: LocalDate): LocalDate = last.plusDays(EVERY_DAYS)

    fun trend(results: List<LabResult>, b: Bench): BenchTrend {
        val all = results.filter { it.key == b.key }.sortedBy { it.t }
        val pts = all.takeLast(TREND_N)
        val per = if (pts.size >= TREND_NEED) Stats.slope(pts.map { (it.t - pts.first().t) / 86_400_000.0 }, pts.map { it.value })?.times(30) else null
        return BenchTrend(pts, per, all.maxByOrNull { it.value })
    }

    /** The peak bpm kept in a result's detail ("peak 148 bpm"), null when none was kept. */
    fun peakOf(extra: String): Int? = Regex("peak (\\d+) bpm").find(extra)?.groupValues?.get(1)?.toIntOrNull()

    /** A kept result's detail (no commas): the peak, and the count before your correction. */
    fun extra(peak: Int?, counted: Int, value: Int, unit: String): String =
        (peak?.let { "peak $it bpm" } ?: "no peak: no band reading") + if (counted != value) "; counted $counted $unit, kept as $value" else ""

    /** "23 reps", "105 s". */
    fun value(b: Bench, v: Double): String = "${v.roundToInt()} ${b.unit}"

    /** Q3 joins U8's check-up day: the benchmarks as its steps (air-dev adds them to [CheckupSteps.list]). */
    val CHECKUP: List<CheckupStep>
        get() = Bench.entries.map { b -> CheckupStep("bench.${b.id}", b.title, b.step, b.mins, "test:bench.${b.id}", b.key, b.near, b.unit) }
}

enum class BenchPhase { READY, COUNT, CHECK, DONE }

/** Q3's screen state. [counted] = the sensor's count or the clock's seconds; [value] = after your corrections. */
data class BenchRun(
    override val kind: String = StrengthTests.BENCH,
    val bench: Bench = Bench.PUSHUPS,
    val phase: BenchPhase = BenchPhase.READY,
    val readyLeft: Int = Benchmarks.READY_S,
    val elapsedS: Int = 0,
    val counted: Int = 0,
    val value: Int = 0,
    /** A sensor counts (false = this phone lacks it: tap One more for each rep). */
    val sensor: Boolean = true,
    val peak: Int? = null,
    val discarded: Boolean = false,
    /** Seconds left of a fixed count time (sit-to-stands). */
    val left: Int? = null,
    /** Round 7 C-166: a pocket count nobody checked, so nothing was kept ([leftAlone] = it waited out the check's 5 min;
     *  else a Stop from the notification came first). */
    val unchecked: Boolean = false,
    val leftAlone: Boolean = false,
) : LabRun {
    val kept: Boolean get() = phase == BenchPhase.DONE && !discarded && value > 0
}

/**
 * Q3: one benchmark. A 5-second count, then counting ([BenchPhase.COUNT]): reps from the sensor (NearReps under the chest,
 * MotionReps in a pocket; + and - for taps and fixes) or a clock you stop. Then you check the number ([BenchPhase.CHECK],
 * + and -) and keep it (Stop) or leave it out ("discard", then Stop). The band's highest reading from Go until 15 s after
 * the end is the peak.
 */
class BenchTest(private val env: LabEnv, val bench: Bench, private val sensor: Boolean) : LabTest {
    override val kind = StrengthTests.BENCH
    override val sensors: IntArray = bench.sensor?.takeIf { sensor }?.let { intArrayOf(it) } ?: IntArray(0)
    override val rateUs = 20_000
    /** In a pocket the screen may go off: the band link and the sensor stay up behind the notification. */
    override val keepAlive: Boolean = bench.how == BenchHow.MOTION
    private var t0 = 0L
    private var go = 0L
    private var now = 0L
    private var phase = BenchPhase.READY
    private var countEnd = 0L
    private var counted = 0
    private var adj = 0
    private var peak: Int? = null
    private var discarded = false
    /**
     * Round 7 C-166: the user checked the count on the screen: ended it themselves ("done": the check shows the number), fixed it
     * in the check or pressed Keep ("keep"). A tap during the count is not a check (the count went on after it). A pocket
     * bench keeps nothing unchecked: the check left alone for 5 min, or a Stop from the notification, ends with nothing kept.
     */
    private var checked = false
    private var unchecked = false
    private var leftAlone = false
    private val near = NearReps()
    private val motion = MotionReps()
    private var proxMax = 0f

    override val done: Boolean get() = phase == BenchPhase.DONE

    override fun start(t: Long) { t0 = t; now = t; go = t + Benchmarks.READY_S * 1000L }

    private fun clock(t: Long) {
        now = max(now, t)
        if (phase == BenchPhase.READY && now >= go) {
            phase = BenchPhase.COUNT
            env.sound(UiSound.TICK); env.buzz(longArrayOf(0, 120)); env.say("Go")
        }
        val lim = bench.limitS
        if (phase == BenchPhase.COUNT && lim != null && now >= go + lim * 1000L) {
            endCount(go + lim * 1000L)
            env.sound(UiSound.CHIME); env.buzz(longArrayOf(0, 120, 80, 120)); env.say("Time")
        }
        // round 6 C-145: a pocket bench never holds the phone awake for long: the count, then the check, 5 min each
        if (keepAlive && phase == BenchPhase.COUNT && now >= go + Benchmarks.POCKET_CAP_MS) {
            endCount(go + Benchmarks.POCKET_CAP_MS)
            env.sound(UiSound.CHIME); env.buzz(longArrayOf(0, 120, 80, 120))
        }
        // round 7 C-166: a check nobody came to keeps nothing (it was kept as their best, unchecked)
        if (keepAlive && phase == BenchPhase.CHECK && now >= countEnd + Benchmarks.POCKET_CAP_MS) {
            if (!checked && !discarded) leftAlone = true
            dropUnchecked()
            phase = BenchPhase.DONE
        }
    }

    /** Round 7 C-166: a pocket bench ending with its count unchecked keeps nothing. */
    private fun dropUnchecked() {
        if (keepAlive && !checked && !discarded) { discarded = true; unchecked = true }
    }

    private fun endCount(at: Long) {
        if (phase != BenchPhase.COUNT) return
        countEnd = max(go, at)
        if (bench.hold) counted = ((countEnd - go) / 1000).toInt()
        phase = BenchPhase.CHECK
    }

    private fun rep(n: Int) { counted += n; env.sound(UiSound.TICK) }

    override fun onTick(t: Long) {
        clock(t)
        if (phase == BenchPhase.COUNT && bench.how == BenchHow.NEAR && sensor) near.tick(t).let { if (it > 0) rep(it) }
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        clock(env.now())
        if (phase != BenchPhase.COUNT || v.isEmpty() || !sensor) return
        when {
            type == Sensor.TYPE_PROXIMITY && bench.how == BenchHow.NEAR -> {
                val x = v[0]
                if (x > proxMax) proxMax = x
                // near: 0, or under 5 cm and under the farthest value seen (binary sensors report 0 / their range)
                val isNear = x == 0f || (x < 5f && x < proxMax)
                near.feed(now, isNear).let { if (it > 0) rep(it) }
            }
            type == Sensor.TYPE_ACCELEROMETER && bench.how == BenchHow.MOTION && v.size >= 3 -> {
                val g = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2]) / 9.80665f
                if (motion.feed(tNs / 1_000_000L, g)) rep(1)
            }
        }
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        clock(t)
        if (bpm !in 30..240 || t < go) return
        val end = if (countEnd > 0) countEnd + Benchmarks.PEAK_AFTER_MS else Long.MAX_VALUE
        if (t <= end) peak = max(peak ?: 0, bpm)
    }

    override fun act(what: String) {
        clock(env.now())
        val canFix = phase == BenchPhase.CHECK || (phase == BenchPhase.COUNT && !bench.hold)
        // round 7 C-166: the user is at the number: the check, the count the user ends themselves, or Keep
        if (phase == BenchPhase.CHECK || (what == "done" && phase == BenchPhase.COUNT) || what == "keep") checked = true
        when (what) {
            "done" -> if (phase == BenchPhase.COUNT) endCount(now)
            "plus" -> if (canFix) adj += 1
            "minus" -> if (canFix) adj = max(-counted, adj - 1)
            "plus5" -> if (phase == BenchPhase.CHECK) adj += 5
            "minus5" -> if (phase == BenchPhase.CHECK) adj = max(-counted, adj - 5)
            "discard" -> discarded = true
        }
    }

    /** Stop: keeps what is shown (from the count or the check); before Go nothing is kept. Round 7 C-166: a pocket bench
     *  keeps it only once the user checked it (the screen's Keep sends "keep" first; the notification's Stop does not). */
    override fun stop(t: Long) {
        clock(t)
        if (phase == BenchPhase.READY) discarded = true
        if (phase == BenchPhase.COUNT) endCount(now)
        if (phase != BenchPhase.DONE) dropUnchecked()
        phase = BenchPhase.DONE
    }

    override fun view(): BenchRun {
        val el = if (now < go) 0 else (((if (countEnd > 0) countEnd else now) - go) / 1000).toInt().coerceAtLeast(0)
        val live = bench.hold && phase == BenchPhase.COUNT
        val c = if (live) el else counted
        return BenchRun(
            bench = bench, phase = phase, readyLeft = ((go - now + 999) / 1000).toInt().coerceIn(0, Benchmarks.READY_S), elapsedS = el,
            counted = c, value = if (live) el else (counted + adj).coerceAtLeast(0), sensor = sensor || bench.hold, peak = peak,
            discarded = discarded, left = bench.limitS?.let { (it - el).coerceIn(0, it) }, unchecked = unchecked, leftAlone = leftAlone,
        )
    }

    override fun results(): List<LabResult> {
        val v = view()
        if (!v.kept) return emptyList()
        return listOf(LabResult(t0, bench.key, v.value.toDouble(), Benchmarks.extra(peak, v.counted, v.value, bench.unit)))
    }
}

// ---------------------------------------------------------------- the part's state

data class StrengthUi(
    val ready: Boolean = false,
    /** When the beats were last worked out (epoch ms; 0 = not yet). */
    val at: Long = 0L,
    /** Q8: the beats each circuit used (its start -> beats), from the band's minutes. */
    val beats: Map<Long, Double> = emptyMap(),
    /** Q8: circuits whose minutes were read and held too few readings (their starts). */
    val thin: Set<Long> = emptySet(),
)

sealed interface StrengthCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/strength: drop this part's live state. */
    data object Cleared : StrengthCmd
    /** Work the beats out again now. */
    data object Refresh : StrengthCmd
}

/** The tests this part runs through [Lab] (Heart tests > Strength and movement); [BAND] = need the band's live heart rate. */
object StrengthTests {
    const val BENCH = "bench"

    val KINDS: List<LabKind> = listOf(
        LabKind(BENCH, "Q3", "Strength benchmarks", "Once a month: most push-ups, most pull-ups, plank hold, dead hang, wall sit and sit-to-stands in 30 seconds, each with your peak heart rate",
            "about ${Benchmarks.minutes} minutes · phone, band if linked", null),
    )
    /** "bench" and each benchmark's own route ("bench.plank", the check-up steps), all drawn by [StrengthTestScreen]. */
    val IDS: Set<String> get() = KINDS.map { it.id }.toSet() + Bench.entries.map { "bench.${it.id}" }
    /** The benchmarks run without the band (no band = no peak, said). */
    val BAND: Set<String> = emptySet()

    fun create(kind: String, env: LabEnv, arg: String): LabTest? {
        if (kind != BENCH) return null
        val b = Benchmarks.of(arg) ?: Bench.PUSHUPS
        val types = try { env.ui().lab.sensorTypes } catch (_: Exception) { emptySet() }
        val has = b.sensor?.let { types.isEmpty() || it in types } ?: false
        return BenchTest(env, b, has)
    }
}

/** Kept numbers (each with a history), and the keys whose day value is the day's average / highest / lowest ([LabMetrics.byDay]). */
object StrengthMetrics {
    val all: List<SeriesDef> = Bench.entries.map { b -> SeriesDef(b.key, b.title, b.unit, Fam.MOVE, true, b.method, lab = true) }
    val AVG: Set<String> = emptySet()
    val BEST_HIGH: Set<String> = Bench.entries.map { it.key }.toSet()
    val BEST_LOW: Set<String> = emptySet()
}

object StrengthText {
    const val PRIVACY = "Strength (4.12): each circuit's rep times and work spans are kept with the circuit in the circuit log on " +
        "this phone (as the circuit's reps always were); your benchmark results, with the peak heart rate and any correction, are kept " +
        "with the heart tests' results. The beats each circuit of the last 90 days used, worked out from your band's minutes, are kept " +
        "in the app's private storage (filesDir/strength) and go with Delete all history. The proximity and motion sensors are read " +
        "only while a benchmark counts; nothing of them is kept but the count. Nothing of it leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Six strength benchmarks, once a month" to "a routine of strength tests (each result has its own history)",
    )
    val NUMS: List<Num> = listOf(
        Num("strengthFade", Src.WORKED, listOf("How much slower your last reps were than your first"),
            "Not a measure of strength or of the muscle itself: the time between counted reps, nothing more.",
            "Only reps the sensor counts have a time: a tapped rep has none, and a rep the sensor misses makes one gap twice as long.",
            keys = listOf("Rep speed", "Rep speed, set by set")),
        Num("strengthBalance", Src.PHONE, listOf("Your reps this week by movement type"),
            "Not a training plan or a rule for the right ratio: a count of the reps you did, nothing more.",
            "Only circuits done in Air Live count, and each exercise sits in one group even when it works more than one.",
            keys = listOf("Push, pull and legs")),
        Num("strengthTime", Src.PHONE, listOf("How long your circuit took"),
            "Not a fitness score: the circuit's own clock, nothing more.",
            "A set's work ends when its target is reached or Done is tapped, so a late tap adds work; rest you skip shortens the total.",
            keys = listOf("Circuit time")),
        Num("strengthHour", Src.WORKED, listOf("Your circuits and workouts by time of day"),
            "Not the hour your body works best: a link between the hour and the numbers, not a cause.",
            "The hour comes with other things (sleep, food, a busy day), and a slot needs 5 sessions before it shows.",
            keys = listOf("Your best hour to train", "Best hour to train")),
        Num("strengthBench", Src.PHONE, listOf("Your strength benchmark trend", "Your strength benchmarks"),
            "Not a medical test or a fitness score: your own count or clock on the day, compared with yourself.",
            "The count moves with rest, warm-up, form and the time of day, and a sensor can miss or add a rep: check it before keeping.",
            keys = listOf("Strength benchmarks")),
    )
}

// ---------------------------------------------------------------- files and the beats

object Strength {
    /** The beats file: "start,beats" a line ("start,thin" for a circuit with too few readings). */
    fun beatsLines(beats: Map<Long, Double>, thin: Set<Long>): List<String> =
        beats.entries.sortedBy { it.key }.map { "${it.key}," + String.format(Locale.US, "%.1f", it.value) } + thin.sorted().map { "$it,thin" }

    fun parseBeats(lines: List<String>): Pair<Map<Long, Double>, Set<Long>> {
        val beats = HashMap<Long, Double>()
        val thin = HashSet<Long>()
        for (l in lines) {
            val p = l.trim().split(',')
            if (p.size < 2) continue
            val t = p[0].toLongOrNull() ?: continue
            if (p[1] == "thin") thin += t else p[1].toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }?.let { beats[t] = it }
        }
        return beats to (thin - beats.keys)
    }

    fun write(f: File, lines: List<String>) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, (lines.joinToString("") { it + "\n" }).toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    fun read(f: File): List<String> = try { if (f.exists()) f.zLines().filter { it.isNotBlank() } else emptyList() } catch (_: Exception) { emptyList() }
}

object StrengthPart : OutPart {
    private const val HOUR = 3_600_000L
    @Volatile private var dir: File? = null
    private var lastWork = 0L
    private var lastKey: Any? = null

    fun file(): File? = dir?.let { File(it, "beats.csv") }

    override fun init(app: Context) {
        val d = File(app.filesDir, "strength")
        dir = d
        val (beats, thin) = Strength.parseBeats(Strength.read(File(d, "beats.csv")))
        Out.set { it.copy(strength = it.strength.copy(ready = true, beats = beats, thin = thin)) }
    }

    override fun onSecond(now: Long, s: UiState) {
        // at most once a minute; again when a circuit was kept, on a new day, else hourly (a late sync fills a day's minutes)
        if (now - lastWork < 60_000L) return
        val runs = s.burn.runs
        val key = listOf(runs.size, runs.lastOrNull()?.start, LocalDate.now(ZoneId.systemDefault()))
        if (key == lastKey && Out.state.strength.at != 0L && now - lastWork < HOUR) return
        lastWork = now
        lastKey = key
        StrengthWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Strength) return
        when (c.c) {
            StrengthCmd.Cleared -> {
                lastKey = null; lastWork = 0L
                Out.set { it.copy(strength = StrengthUi(ready = true)) }
            }
            StrengthCmd.Refresh -> { lastWork = 0L; lastKey = null; StrengthWork.start(Out.ui()) }
        }
    }

    /** From [StrengthWork] (main thread): the beats of the last 90 days' circuits. */
    fun worked(at: Long, beats: Map<Long, Double>, thin: Set<Long>) {
        Out.set { it.copy(strength = it.strength.copy(ready = true, at = at, beats = beats, thin = thin)) }
    }
}
