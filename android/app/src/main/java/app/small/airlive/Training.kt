package app.small.airlive

import android.content.Context
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.12 fork L: the training plan.
 * - Q4 effort rating after a session ([Rpe]): one tap, 1 to 10, for a band workout or a day of circuits, set against your
 *   own usual rating at that load (the least-squares line of rating on load over your last 20 rated sessions).
 * - S1 the 80/20 check ([EasyHard]): this week's band minutes in workouts and walks split by your zones into easy,
 *   moderate and hard, with a 4-week view and a fixed verdict.
 * - S2 sameness of the week ([Monotony]): the mean daily load of the last 7 days over its spread, flagged above 2.
 * - S3 fresh for a date ([FreshMath]): fitness, fatigue and form (the fitness-fatigue model: two running averages of your
 *   daily load and their difference), drawn forward 28 days, and the day to start easing off for an event.
 * - S9 sweat rate test ([Sweat]): two weigh-ins, what you drank and the session's hours.
 * - S11 the week sketch ([Sketcher]): the next 7 days from your usual training days and fixed rules on readiness, the
 *   48 hours after a hard session and the load ratio.
 * Pure logic here (JVM tests); the screens in ClearTraining.kt, the background work in TrainingAndroid.kt. Every load is
 * the F14 load (Insights.load: each band minute counts its zone's number). Kept in filesDir/training (no backup, never
 * uploaded).
 */

private fun f1(v: Double): String = String.format(Locale.US, "%.1f", v)

// ---------------------------------------------------------------- Q4 effort rating after a session

/**
 * Q4: one rating. [id] = the band workout's start (epoch ms) or "circuits:<date>"; [rating] 1 to 10; [load] = the session's
 * F14 load (null = no band minutes yet: filled in when they are read); [t] = when it was rated; [at] = the session's time.
 */
data class RpeRating(val id: String, val rating: Int, val load: Int?, val t: Long, val at: Long) {
    fun line() = "$id,$rating,${load ?: ""},$t,$at"

    companion object {
        fun parse(l: String): RpeRating? {
            val p = l.trim().split(',')
            if (p.size < 4 || p[0].isBlank()) return null
            val r = p[1].toIntOrNull()?.takeIf { it in 1..10 } ?: return null
            val t = p[3].toLongOrNull() ?: return null
            return RpeRating(p[0], r, p[2].toIntOrNull(), t, p.getOrNull(4)?.toLongOrNull() ?: p[0].toLongOrNull() ?: t)
        }
    }
}

/** Q4: a session to rate: a band workout or a day of circuits. */
data class RpeSession(val id: String, val at: Long, val date: LocalDate, val name: String, val minutes: Int, val load: Int?)

/** Q4: the usual rating at a load and the [n] rated sessions behind it ([slope]: rating per load point; null = every load the same). */
data class RpeUsual(val value: Double, val n: Int, val slope: Double?) {
    /** The usual as the line says it: a whole number. */
    val whole: Int get() = value.roundToInt()
}

/** Q4: a rating set against the usual of the sessions rated before it (null = fewer than [Rpe.NEED] of them with a load). */
data class RpeGap(val r: RpeRating, val usual: RpeUsual?) {
    /** The rating minus the usual (unrounded): the kept number. */
    val gap: Double? get() = usual?.let { r.rating - it.value }
    /** The line's rule: the rating is [Rpe.GAP] or more over the usual said on screen. */
    val harder: Boolean get() = usual?.let { r.rating - it.whole >= Rpe.GAP } ?: false
}

object Rpe {
    const val KEY = "lab.rpeGap"
    /** The usual: the last 20 rated sessions with a load, from 6. */
    const val LAST = 20
    const val NEED = 6
    /** "Felt like 8 for a load you usually rate 5" from this gap. */
    const val GAP = 2
    const val TREND = 30
    /** Sessions stay open for a rating this many days. */
    const val OPEN_DAYS = 7
    private const val CIRCUITS = "circuits:"

    fun circuitId(d: LocalDate): String = "$CIRCUITS$d"

    fun circuitDate(id: String): LocalDate? =
        if (!id.startsWith(CIRCUITS)) null else try { LocalDate.parse(id.removePrefix(CIRCUITS)) } catch (_: Exception) { null }

    /**
     * The usual rating at [load]: the least-squares line of rating on load over the last [LAST] of [prior] that have a load
     * (from [NEED]), read at [load]; with every load the same (no line), their mean rating. Kept between 1 and 10.
     */
    fun usual(prior: List<RpeRating>, load: Int): RpeUsual? {
        val use = prior.filter { it.load != null }.sortedBy { it.at }.takeLast(LAST)
        if (use.size < NEED) return null
        val xs = use.map { it.load!!.toDouble() }
        val ys = use.map { it.rating.toDouble() }
        val b = Stats.slope(xs, ys)
        val v = if (b == null) ys.average() else ys.average() + b * (load - xs.average())
        return RpeUsual(v.coerceIn(1.0, 10.0), use.size, b)
    }

    /** Every rating (oldest first) against the usual of the ratings before it; [skip] = left out of every usual (tagged days). */
    fun gaps(ratings: List<RpeRating>, skip: (RpeRating) -> Boolean = { false }): List<RpeGap> {
        val sorted = ratings.sortedBy { it.at }
        return sorted.mapIndexed { i, r -> RpeGap(r, r.load?.let { usual(sorted.subList(0, i).filterNot(skip), it) }) }
    }

    /** "Felt like 8 for a load you usually rate 5" (the gap rule), else the plain pair. */
    fun words(g: RpeGap): String {
        val u = g.usual ?: return "Felt like ${g.r.rating}"
        return if (g.harder) "Felt like ${g.r.rating} for a load you usually rate ${u.whole}"
        else "Felt like ${g.r.rating}; you usually rate ${u.whole} at this load"
    }

    /** The band workouts as sessions to rate (their load is F22's: the workout's minutes, F14's way). */
    fun workouts(items: List<WorkoutIns>, zone: ZoneId): List<RpeSession> = items.map { wi ->
        val w = wi.w
        val a = w.start.toEpochMilli()
        RpeSession("$a", a, w.start.atZone(zone).toLocalDate(), Lanes.workoutName(w.type, w.title), ((w.end.toEpochMilli() - a) / 60_000L).toInt(), wi.load)
    }

    /** Each day of circuits as one session; [loads] = the day's circuits load (absent = not read yet). */
    fun circuitDays(runs: List<CircuitRun>, loads: Map<LocalDate, Int?>, zone: ZoneId): List<RpeSession> =
        runs.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }.map { (d, rs) ->
            RpeSession(circuitId(d), rs.minOf { it.start }, d, if (rs.size == 1) "Circuit" else "${rs.size} circuits",
                rs.sumOf { ((it.end - it.start) / 60_000L).toInt() }, loads[d])
        }

    /** The sessions of the [OPEN_DAYS] days up to [today] not rated yet, newest first. */
    fun open(sessions: List<RpeSession>, ratings: List<RpeRating>, today: LocalDate): List<RpeSession> {
        val done = ratings.map { it.id }.toSet()
        return sessions.filter { it.id !in done && !it.date.isAfter(today) && !it.date.isBefore(today.minusDays(OPEN_DAYS - 1L)) }.sortedByDescending { it.at }
    }

    /** A day's circuits load: each run's band minutes counted by zone (F14), summed; null when no run has a reading. */
    fun circuitLoad(runs: List<CircuitRun>, mins: Map<LocalDate, Minutes>, zone: ZoneId, z: Zones): Int? {
        var any = false
        var sum = 0
        for (r in runs) {
            val s = Insights.series(Instant.ofEpochMilli(r.start), Instant.ofEpochMilli(r.end), mins, zone)
            if (s.any { it > 0 }) { any = true; sum += Insights.load(s, z) }
        }
        return if (any) sum else null
    }

    /** The kept number of a rating with a usual: rating minus usual, one decimal. */
    fun result(g: RpeGap): LabResult? {
        val u = g.usual ?: return null
        return LabResult(g.r.at, KEY, Math.round((g.r.rating - u.value) * 10) / 10.0, "rated ${g.r.rating}; usual ${f1(u.value)} at load ${g.r.load}; ${u.n} sessions")
    }

    /** The trend: the last [TREND] ratings that have a usual. */
    fun trend(gaps: List<RpeGap>): List<RpeGap> = gaps.filter { it.usual != null }.takeLast(TREND)
}

// ---------------------------------------------------------------- S1 the 80/20 check

/** S1: one week's training minutes (Monday start) by zone band; [days] = its days with band minutes so far. */
data class EasyWeek(val from: LocalDate, val easy: Int, val moderate: Int, val hard: Int, val workoutMin: Int, val walkMin: Int, val days: Int) {
    val total: Int get() = easy + moderate + hard
    fun pct(v: Int): Double = if (total == 0) 0.0 else v * 100.0 / total
    val easyPct: Double get() = pct(easy)
    val enough: Boolean get() = total >= EasyHard.NEED_MIN
}

/** S1: the 4 weeks (oldest first, the week of the day shown last) and the zone edges: easy under [easyBelow], hard from [hardFrom]. */
data class EasySplit(val weeks: List<EasyWeek>, val easyBelow: Int, val hardFrom: Int) {
    val now: EasyWeek get() = weeks.last()
}

object EasyHard {
    const val NEED_MIN = 60
    /** A walk: 10 minutes or more in a row at 100 steps a minute or more. */
    const val WALK_SPM = 100
    const val WALK_RUN = 10
    const val WEEKS = 4
    const val PATTERN = 80
    const val EASY_OK = 75.0
    const val EASY_MID = 60.0

    /** The minutes of walks: runs of [WALK_RUN] minutes or more in a row at [WALK_SPM] steps or more. */
    fun walkMask(steps: IntArray): BooleanArray {
        val n = steps.size
        val out = BooleanArray(n)
        var i = 0
        while (i < n) {
            if (steps[i] < WALK_SPM) { i++; continue }
            var j = i
            while (j < n && steps[j] >= WALK_SPM) j++
            if (j - i >= WALK_RUN) for (k in i until j) out[k] = true
            i = j
        }
        return out
    }

    /** The minutes of a day ([dayStart], [n] minutes) inside any span (epoch ms: from, to). */
    fun spanMask(dayStart: Long, n: Int, spans: List<Pair<Long, Long>>): BooleanArray {
        val out = BooleanArray(n)
        val dayEnd = dayStart + n * 60_000L
        for ((a, b) in spans) {
            if (b <= dayStart || a >= dayEnd || b <= a) continue
            val from = Math.floorDiv(a - dayStart, 60_000L).coerceAtLeast(0L).toInt()
            val to = ((b - dayStart + 59_999L) / 60_000L).coerceAtMost(n.toLong()).toInt()
            for (k in from until to) out[k] = true
        }
        return out
    }

    /** One day: its band minutes inside workouts, then in walks outside them, each with a reading, by zone band. */
    fun day(m: Minutes, dayStart: Long, spans: List<Pair<Long, Long>>, easyBelow: Int, hardFrom: Int): EasyWeek {
        val n = m.size
        val inW = spanMask(dayStart, n, spans)
        val walk = walkMask(m.steps)
        var e = 0; var mo = 0; var h = 0; var wm = 0; var km = 0
        for (i in 0 until n) {
            val w = inW[i]
            val k = !w && i < walk.size && walk[i]
            if (!w && !k) continue
            val v = m.hr[i]
            if (v <= 0) continue
            if (w) wm++ else km++
            when {
                v < easyBelow -> e++
                v < hardFrom -> mo++
                else -> h++
            }
        }
        return EasyWeek(m.date, e, mo, h, wm, km, if (m.worn() > 0) 1 else 0)
    }

    /** The week of [anchor] (Monday start, up to [anchor]) and the 3 before it. */
    fun view(mins: Map<LocalDate, Minutes>, spans: List<Pair<Long, Long>>, z: Zones, anchor: LocalDate, zone: ZoneId): EasySplit {
        val easyBelow = z.bounds[2]
        val hardFrom = z.bounds[3]
        val monday = anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val weeks = (WEEKS - 1 downTo 0).map { k ->
            val from = monday.minusWeeks(k.toLong())
            val end = from.plusDays(6).let { if (it.isAfter(anchor)) anchor else it }
            var acc = EasyWeek(from, 0, 0, 0, 0, 0, 0)
            var d = from
            while (!d.isAfter(end)) {
                mins[d]?.let { m ->
                    val x = day(m, d.atStartOfDay(zone).toInstant().toEpochMilli(), spans, easyBelow, hardFrom)
                    acc = acc.copy(easy = acc.easy + x.easy, moderate = acc.moderate + x.moderate, hard = acc.hard + x.hard,
                        workoutMin = acc.workoutMin + x.workoutMin, walkMin = acc.walkMin + x.walkMin, days = acc.days + x.days)
                }
                d = d.plusDays(1)
            }
            acc
        }
        return EasySplit(weeks, easyBelow, hardFrom)
    }

    /** The fixed verdict on a week's easy share; null = too few minutes to split. */
    fun verdict(w: EasyWeek): String? = when {
        !w.enough -> null
        w.easyPct >= EASY_OK -> "Mostly easy, as most endurance plans use"
        w.easyPct >= EASY_MID -> "More moderate than the 80/20 pattern"
        else -> "Mostly moderate and hard"
    }
}

// ---------------------------------------------------------------- S2 sameness of the week

/**
 * S2: the 7 days up to the day shown ([days], oldest first; a day with no band minutes counts 0) with [have] days of band
 * minutes; [monotony] = mean / population SD (null: too few days, or SD 0); [weeks] = the 8 weeks' monotony, each window of
 * 7 days ending on its date, oldest first (null = too few days or SD 0).
 */
data class Sameness(
    val days: List<Pair<LocalDate, Int>>, val have: Int, val mean: Double, val sd: Double, val monotony: Double?,
    val weeks: List<Pair<LocalDate, Double?>>,
) {
    val shown: Boolean get() = have >= Monotony.NEED_DAYS
    /** SD 0 with a load over 0: every day the same. */
    val same: Boolean get() = shown && sd < 1e-9 && mean > 0
    val flat: Boolean get() = shown && (same || (monotony ?: 0.0) > Monotony.FLAT)
}

object Monotony {
    const val NEED_DAYS = 4
    const val FLAT = 2.0
    const val WEEKS = 8

    /** Mean, population SD and mean / SD (null when the SD is 0). */
    fun of(loads: List<Int>): Triple<Double, Double, Double?> {
        if (loads.isEmpty()) return Triple(0.0, 0.0, null)
        val m = loads.average()
        val sd = sqrt(loads.sumOf { (it - m) * (it - m) } / loads.size)
        return Triple(m, sd, if (sd < 1e-9) null else m / sd)
    }

    /** [daily] = the load of each day with band minutes. */
    fun week(daily: Map<LocalDate, Int>, anchor: LocalDate): Sameness {
        fun window(end: LocalDate): Pair<List<Pair<LocalDate, Int>>, Int> {
            val ds = (6 downTo 0).map { end.minusDays(it.toLong()) }
            return ds.map { it to (daily[it] ?: 0) } to ds.count { it in daily }
        }
        val (days, have) = window(anchor)
        val (m, sd, mono) = of(days.map { it.second })
        val weeks = (WEEKS - 1 downTo 0).map { k ->
            val end = anchor.minusDays(7L * k)
            val (ds, h) = window(end)
            end to (if (h >= NEED_DAYS) of(ds.map { it.second }).third else null)
        }
        return Sameness(days, have, m, sd, if (have >= NEED_DAYS) mono else null, weeks)
    }
}

// ---------------------------------------------------------------- S3 fresh for a date

/** S3: one day's fitness (the 42-day running average of load) and fatigue (the 7-day one); form = their difference. */
data class FreshPt(val date: LocalDate, val fit: Double, val fat: Double) {
    val form: Double get() = fit - fat
}

/** S3: the day to start easing off for [event] and the form it gives there; [keepForm] = the form with no easing at all. */
data class FreshEase(val event: LocalDate, val start: LocalDate, val form: Double, val keepForm: Double) {
    val restDays: Int get() = ChronoUnit.DAYS.between(start, event).toInt()
}

/**
 * S3: [past] = the last 90 days up to the day shown; [rest] / [usual] = the 28 days after it with no load / with the usual
 * week ([week]: the average load of each weekday, Monday first, over the 28 days before); [days] = days of history behind
 * it from [first] ([seed] = the average daily load both lines start from); [tagged] = tagged days left out of the usual week.
 */
data class Fresh(
    val past: List<FreshPt>, val rest: List<FreshPt>, val usual: List<FreshPt>, val week: List<Double>,
    val days: Int, val first: LocalDate, val seed: Double, val tagged: Int,
) {
    val now: FreshPt get() = past.last()
    val enough: Boolean get() = days >= FreshMath.HISTORY
}

object FreshMath {
    const val FIT_N = 42
    const val FAT_N = 7
    const val HISTORY = 42
    const val SHOW = 90
    const val AHEAD = 28
    const val EVENT_MAX = 120
    /** Days of band minutes read: the 90 shown and 42 before them. */
    const val SPAN = SHOW + FIT_N

    /** One day of a running average with time constant [n]: it moves 1 / [n] of the way to the day's load. */
    fun next(prev: Double, load: Double, n: Int): Double = prev + (load - prev) / n

    /** Fitness and fatigue after each day of [loads], from [fit0] and [fat0]. */
    fun run(loads: List<Double>, fit0: Double, fat0: Double): List<Pair<Double, Double>> {
        var f = fit0
        var a = fat0
        return loads.map { l -> f = next(f, l, FIT_N); a = next(a, l, FAT_N); f to a }
    }

    /** The [n] days after [from] with the load [loadOf] gives each day. */
    fun forward(from: FreshPt, n: Int, loadOf: (LocalDate) -> Double): List<FreshPt> {
        var f = from.fit
        var a = from.fat
        return (1..n).map { k ->
            val d = from.date.plusDays(k.toLong())
            val l = loadOf(d)
            f = next(f, l, FIT_N); a = next(a, l, FAT_N)
            FreshPt(d, f, a)
        }
    }

    /** The usual week: each weekday's average load (Monday first) over the 28 days before [anchor] from [first] on, tagged days left out. */
    fun usualWeek(daily: Map<LocalDate, Int>, anchor: LocalDate, first: LocalDate, tags: Set<LocalDate>): List<Double> {
        val by = List(7) { ArrayList<Int>() }
        for (k in 1..28) {
            val d = anchor.minusDays(k.toLong())
            if (d.isBefore(first) || d in tags) continue
            by[d.dayOfWeek.value - 1] += daily[d] ?: 0
        }
        return by.map { if (it.isEmpty()) 0.0 else it.average() }
    }

    /**
     * [daily] = the load of each day with band minutes (a day between them with none counts 0). Both lines start at [seed]:
     * the average daily load of the first 42 days read (or of all of them, when fewer).
     */
    fun fresh(daily: Map<LocalDate, Int>, anchor: LocalDate, tags: Set<LocalDate>): Fresh? {
        val first = daily.keys.filter { !it.isAfter(anchor) }.minByOrNull { it.toEpochDay() } ?: return null
        val days = ChronoUnit.DAYS.between(first, anchor).toInt() + 1
        val dates = (0 until days).map { first.plusDays(it.toLong()) }
        val loads = dates.map { (daily[it] ?: 0).toDouble() }
        val seed = loads.take(HISTORY).average()
        val fa = run(loads, seed, seed)
        val pts = dates.indices.map { FreshPt(dates[it], fa[it].first, fa[it].second) }
        val now = pts.last()
        val week = usualWeek(daily, anchor, first, tags)
        val tagged = (1..28).count { k -> anchor.minusDays(k.toLong()).let { it in tags && !it.isBefore(first) } }
        return Fresh(
            pts.takeLast(SHOW), forward(now, AHEAD) { 0.0 }, forward(now, AHEAD) { week[it.dayOfWeek.value - 1] }, week,
            days, first, seed, tagged,
        )
    }

    /**
     * The day to start easing off for [event], a fixed rule: each start day from the day after [now] to the event is tried
     * (the usual [week] until it, no load from it to the event); the form on the event day (after the day before it) is
     * highest for the start kept; a tie goes to the later start. Null when the event is not 1 to [EVENT_MAX] days ahead.
     */
    fun ease(now: FreshPt, event: LocalDate, week: List<Double>): FreshEase? {
        val ahead = ChronoUnit.DAYS.between(now.date, event)
        if (ahead < 1 || ahead > EVENT_MAX) return null
        val n = (ahead - 1).toInt()
        var best: Pair<LocalDate, Double>? = null
        var keep = now.form
        var s = now.date.plusDays(1)
        while (!s.isAfter(event)) {
            val start = s
            val form = forward(now, n) { d -> if (d.isBefore(start)) week[d.dayOfWeek.value - 1] else 0.0 }.lastOrNull()?.form ?: now.form
            if (start == event) keep = form
            if (best == null || form >= best.second - 1e-9) best = start to form
            s = s.plusDays(1)
        }
        return best?.let { FreshEase(event, it.first, it.second, keep) }
    }
}

// ---------------------------------------------------------------- S11 the week sketch

enum class SketchKind(val word: String) { REST("Rest"), EASY("Easy"), STEADY("Steady"), HARD("Hard") }

/** S11: one day of the sketch, why it is what it is, and [was]: its kind in the first sketch kept for it, when that differs. */
data class SketchDay(val date: LocalDate, val kind: SketchKind, val why: String, val was: SketchKind? = null)

/** S11: a band workout or a day of circuits, with its load (null = no band minutes). */
data class PlanSession(val date: LocalDate, val load: Int?)

/**
 * S11: the next 7 days from today ([days]; empty = no usual training day yet). [usual] = weekdays with a session in 3 or more
 * of the last 6 weeks; [hard] = hard days wanted (2, 1 when the load [ratio] is over 1.3); [lastHard] = the last session in
 * the top quarter of the last 8 weeks ([hardEdge] = that quarter's lower load); [sessions6] / [sessions8] = sessions behind
 * them; [tagged] = sessions on tagged days left out of the usual days.
 */
data class WeekSketch(
    val at: Long, val days: List<SketchDay>, val usual: List<DayOfWeek>, val hard: Int, val readiness: Int?, val ratio: Double?,
    val lastHard: LocalDate?, val hardEdge: Int?, val sessions6: Int, val sessions8: Int, val tagged: Int,
)

object Sketcher {
    const val WEEKS = 6
    const val NEED_WEEKS = 3
    const val HARD = 2
    const val RATIO = 1.3
    /** Insights' own line for low readiness: F26 Workout advice says EASY under 50 ([Insights.advice]). */
    const val READY_LINE = 50
    /** 48 hours: a hard day at least 2 days after another. */
    const val GAP_DAYS = 2
    const val TOP_WEEKS = 8
    const val TOP_Q = 0.75
    const val MIN_TOP = 4

    /** Weekdays with a session in [NEED_WEEKS] or more of the [WEEKS] weeks before [today], tagged days left out. */
    fun usualDays(sessions: List<PlanSession>, today: LocalDate, tags: Set<LocalDate>): List<DayOfWeek> {
        val from = today.minusDays(WEEKS * 7L)
        val dates = sessions.map { it.date }.filter { !it.isBefore(from) && it.isBefore(today) && it !in tags }.toSet()
        return DayOfWeek.entries.filter { w -> dates.count { it.dayOfWeek == w } >= NEED_WEEKS }
    }

    /** The latest session of the last [TOP_WEEKS] weeks whose load is in their top quarter (from [MIN_TOP] with a load), and the quarter's edge. */
    fun lastHard(sessions: List<PlanSession>, today: LocalDate): Pair<LocalDate, Int>? {
        val from = today.minusDays(TOP_WEEKS * 7L)
        val ls = sessions.filter { it.load != null && !it.date.isBefore(from) && !it.date.isAfter(today) }
        if (ls.size < MIN_TOP) return null
        val edge = Stats.pctl(ls.map { it.load!!.toDouble() }.sorted(), TOP_Q)
        val d = ls.filter { it.load!! >= edge - 1e-9 }.maxBy { it.date.toEpochDay() }.date
        return d to edge.roundToInt()
    }

    /** "today", "tomorrow" or the weekday's name (the sketch's days are 7 in a row). */
    fun dayWord(d: LocalDate, today: LocalDate): String = when (ChronoUnit.DAYS.between(today, d)) {
        0L -> "today"
        1L -> "tomorrow"
        else -> d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.UK)
    }

    /**
     * The fixed rules. The plan before them: the usual days you usually go hardest (their weekday's average load over 6
     * weeks), 2 days apart, [hard] of them. Then a hard day moves to the next usual day that passes when readiness is under
     * [READY_LINE] today, or it is within 48 hours of the last hard session (or of another hard day); with none free it is
     * dropped. A usual day after a hard one is easy, the other usual days steady, the rest rest.
     */
    fun sketch(sessions: List<PlanSession>, today: LocalDate, tags: Set<LocalDate>, readiness: Int?, ratio: Double?, at: Long): WeekSketch {
        val usual = usualDays(sessions, today, tags)
        val hardN = if (ratio != null && ratio > RATIO) 1 else HARD
        val last = lastHard(sessions, today)
        val from6 = today.minusDays(WEEKS * 7L)
        val in6 = sessions.filter { !it.date.isBefore(from6) && it.date.isBefore(today) }
        val s8 = sessions.count { it.load != null && !it.date.isBefore(today.minusDays(TOP_WEEKS * 7L)) && !it.date.isAfter(today) }
        fun mk(days: List<SketchDay>) = WeekSketch(at, days, usual, hardN, readiness, ratio, last?.first, last?.second, in6.size, s8, in6.count { it.date in tags })
        if (usual.isEmpty()) return mk(emptyList())
        val days = (0L..6L).map { today.plusDays(it) }
        val train = days.filter { it.dayOfWeek in usual }
        val wLoad = usual.associateWith { w ->
            in6.filter { it.date.dayOfWeek == w && it.load != null && it.date !in tags }.map { it.load!!.toDouble() }.takeIf { it.isNotEmpty() }?.average() ?: 0.0
        }
        fun apart(a: LocalDate, b: LocalDate) = abs(ChronoUnit.DAYS.between(a, b)) >= GAP_DAYS
        val base = ArrayList<LocalDate>()
        for (d in train.sortedWith(compareByDescending<LocalDate> { wLoad[it.dayOfWeek] ?: 0.0 }.thenBy { it })) {
            if (base.size >= hardN) break
            if (base.all { apart(it, d) }) base += d
        }
        base.sortBy { it.toEpochDay() }
        fun why(d: LocalDate): String? = when {
            d == today && readiness != null && readiness < READY_LINE -> "readiness low today ($readiness, under $READY_LINE)"
            last != null && last.first == d -> "a hard session already done today"
            last != null && ChronoUnit.DAYS.between(last.first, d) < GAP_DAYS -> "within 48 hours of the hard session on ${Fmt.date(last.first, today)}"
            else -> null
        }
        val hard = ArrayList<LocalDate>()
        val moved = LinkedHashMap<LocalDate, Pair<LocalDate?, String>>()
        for ((k, d) in base.withIndex()) {
            val w = why(d)
            if (w == null && hard.all { apart(it, d) }) { hard += d; continue }
            val reason = w ?: "within 48 hours of the hard day ${dayWord(hard.first { !apart(it, d) }, today)}"
            val later = base.drop(k + 1)
            val to = train.firstOrNull { c -> c.isAfter(d) && c !in hard && c !in later && why(c) == null && hard.all { apart(it, c) } && later.all { apart(it, c) } }
            if (to != null) hard += to
            moved[d] = to to reason
        }
        val out = days.map { d ->
            val from = moved.entries.firstOrNull { it.value.first == d }
            when {
                d in hard && from != null -> SketchDay(d, SketchKind.HARD, "Moved from ${dayWord(from.key, today)}: ${from.value.second}")
                d in hard -> SketchDay(d, SketchKind.HARD, "One of your usual training days, a day you usually go hardest")
                d in moved -> moved.getValue(d).let { (to, r) ->
                    SketchDay(d, SketchKind.EASY, if (to != null) "Moved to ${dayWord(to, today)}: $r" else "No hard day: $r, and no usual day free after it this week")
                }
                d.dayOfWeek !in usual -> SketchDay(d, SketchKind.REST, "Not one of your usual training days")
                hard.any { ChronoUnit.DAYS.between(it, d) == 1L } -> SketchDay(d, SketchKind.EASY, "The day after a hard one")
                last != null && ChronoUnit.DAYS.between(last.first, d) in 0L until GAP_DAYS.toLong() ->
                    SketchDay(d, SketchKind.EASY, "Within 48 hours of the hard session on ${Fmt.date(last.first, today)}")
                else -> SketchDay(d, SketchKind.STEADY, "One of your usual training days")
            }
        }
        return mk(out)
    }

    /** Each day's kind in the first sketch kept for it ([kept]), when it differs now. */
    fun withWas(s: WeekSketch, kept: List<SketchDay>): WeekSketch {
        val k = kept.associateBy { it.date }
        return s.copy(days = s.days.map { d -> val o = k[d.date]; d.copy(was = (o?.was ?: o?.kind)?.takeIf { it != d.kind }) })
    }
}

// ---------------------------------------------------------------- S9 sweat rate test

/** S9: a sweat test in progress (typed values; Health Connect weigh-ins fill what is not typed). [workout] = a band workout's start. */
data class SweatDraft(
    val beforeKg: Double? = null, val beforeT: Long? = null,
    val workout: Long? = null, val typedMin: Int? = null,
    val drunkMl: Int = 0,
    val afterKg: Double? = null, val afterT: Long? = null,
) {
    fun json(): String {
        val o = J.Obj()
        beforeKg?.let { o["beforeKg"] = jNum(it) }
        beforeT?.let { o["beforeT"] = jNum(it.toDouble()) }
        workout?.let { o["workout"] = jStr("$it") }
        typedMin?.let { o["typedMin"] = jNum(it) }
        o["drunkMl"] = jNum(drunkMl)
        afterKg?.let { o["afterKg"] = jNum(it) }
        afterT?.let { o["afterT"] = jNum(it.toDouble()) }
        return Json.write(o)
    }

    companion object {
        fun parse(text: String): SweatDraft? = try {
            val o = Json.parse(text) as? J.Obj
            o?.let {
                SweatDraft(
                    it.num("beforeKg"), it.num("beforeT")?.toLong(), it.str("workout")?.toLongOrNull(), it.num("typedMin")?.toInt(),
                    it.num("drunkMl")?.toInt() ?: 0, it.num("afterKg"), it.num("afterT")?.toLong(),
                )
            }
        } catch (_: Exception) { null }
    }
}

/** S9: one weigh-in as used: typed here ([hc] false) or Health Connect's. */
data class SweatSide(val kg: Double, val t: Long?, val hc: Boolean)

/** S9: what the sums use: the weigh-ins, the session's minutes and span (null = typed minutes), what was drunk. */
data class SweatIn(val before: SweatSide?, val after: SweatSide?, val minutes: Int?, val start: Long?, val end: Long?, val drunkMl: Int)

/** S9: litres an hour (null = not read, [problem] says why), the weight lost and the hours. */
data class SweatCalc(val lph: Double?, val lossKg: Double, val hours: Double, val problem: String?)

/** S9: the hour's temperature for a session's middle ([mid]); null = not known. */
data class SweatTemp(val mid: Long, val tempC: Double?)

object Sweat {
    const val KEY = "lab.sweat"
    const val BEFORE_MS = 30 * 60_000L
    const val AFTER_MS = 60 * 60_000L
    const val SMALL_KG = 0.1
    /** The drink plan: a session this long, the loss kept under this share of the weight. */
    const val PLAN_H = 2
    const val LOSS_PCT = 2.0
    const val MIN_MIN = 10
    const val MAX_MIN = 600
    const val MIN_KG = 20.0
    const val MAX_KG = 300.0

    /** A typed weight ("71.4"), when it is one a scale could show. */
    fun kg(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in MIN_KG..MAX_KG }

    /** The newest Health Connect weigh-in in the [BEFORE_MS] before [start]. */
    fun hcBefore(ws: List<ScaleWeighIn>, start: Long): ScaleWeighIn? = ws.filter { !it.typed && it.t in (start - BEFORE_MS)..start }.maxByOrNull { it.t }

    /** The first Health Connect weigh-in in the [AFTER_MS] after [end]. */
    fun hcAfter(ws: List<ScaleWeighIn>, end: Long): ScaleWeighIn? = ws.filter { !it.typed && it.t in end..(end + AFTER_MS) }.minByOrNull { it.t }

    /** Typed values win; a band workout's span brings Health Connect's weigh-ins around it. */
    fun inputs(d: SweatDraft, workouts: List<Workout>, weighs: List<ScaleWeighIn>): SweatIn {
        val w = d.workout?.let { id -> workouts.firstOrNull { it.start.toEpochMilli() == id } }
        val start = w?.start?.toEpochMilli()
        val end = w?.end?.toEpochMilli()
        val minutes = if (start != null && end != null) ((end - start) / 60_000L).toInt() else d.typedMin
        val before = d.beforeKg?.let { SweatSide(it, d.beforeT, false) } ?: start?.let { hcBefore(weighs, it) }?.let { SweatSide(it.kg, it.t, true) }
        val after = d.afterKg?.let { SweatSide(it, d.afterT, false) } ?: end?.let { hcAfter(weighs, it) }?.let { SweatSide(it.kg, it.t, true) }
        return SweatIn(before, after, minutes, start, end, d.drunkMl)
    }

    /** The session's middle, for the hour's temperature (a typed session: from the weigh-in times; null = not known). */
    fun mid(i: SweatIn): Long? {
        if (i.start != null && i.end != null) return (i.start + i.end) / 2
        val m = i.minutes ?: return null
        val b = i.before?.t
        val a = i.after?.t
        return when {
            b != null && a != null && a > b -> (a + b) / 2
            b != null -> b + m * 30_000L
            a != null -> a - m * 30_000L
            else -> null
        }
    }

    /** Litres an hour = (kg before - kg after + litres drunk) / hours. */
    fun calc(before: Double, after: Double, drunkMl: Int, minutes: Int): SweatCalc {
        val loss = before - after
        val h = minutes / 60.0
        return when {
            minutes !in MIN_MIN..MAX_MIN -> SweatCalc(null, loss, h, "A session needs 10 minutes to 10 hours.")
            abs(loss) < SMALL_KG && drunkMl == 0 -> SweatCalc(null, loss, h, "A weight change under 0.1 kg with nothing drunk is too small to read on a home scale.")
            loss + drunkMl / 1000.0 <= 0 -> SweatCalc(null, loss, h, "You weighed more after than before plus what you drank: check both weigh-ins.")
            else -> SweatCalc((loss + drunkMl / 1000.0) / h, loss, h, null)
        }
    }

    fun calc(i: SweatIn): SweatCalc? {
        val b = i.before ?: return null
        val a = i.after ?: return null
        val m = i.minutes ?: return null
        return calc(b.kg, a.kg, i.drunkMl, m)
    }

    /**
     * The drink plan, a fixed rule: for [PLAN_H] hours, drink the sweat an hour minus the loss an hour that keeps the
     * whole loss under [LOSS_PCT] % of the weight ([kg]); in ml an hour, to the nearest 50, never under 0.
     */
    fun plan(lph: Double, kg: Double): Int {
        val allowed = kg * LOSS_PCT / 100.0 / PLAN_H * 1000.0
        return (Math.round((lph * 1000.0 - allowed) / 50.0) * 50).toInt().coerceAtLeast(0)
    }

    /** The kept result's detail (no commas): "temp 24.0 C; 62 min; drank 500 ml". */
    fun extra(tempC: Double?, minutes: Int, drunkMl: Int): String =
        (tempC?.let { "temp ${f1(it)} C" } ?: "temp not known") + "; $minutes min; drank $drunkMl ml"

    /** The temperature, minutes and ml back out of [extra] (null where it does not say). */
    fun parseExtra(e: String): Triple<Double?, Int?, Int?> {
        val t = Regex("temp (-?[0-9.]+) C").find(e)?.groupValues?.get(1)?.toDoubleOrNull()
        val m = Regex("([0-9]+) min").find(e)?.groupValues?.get(1)?.toIntOrNull()
        val ml = Regex("drank ([0-9]+) ml").find(e)?.groupValues?.get(1)?.toIntOrNull()
        return Triple(t, m, ml)
    }

    fun result(i: SweatIn, c: SweatCalc, tempC: Double?, now: Long): LabResult? {
        val lph = c.lph ?: return null
        val t = i.start ?: i.before?.t ?: i.after?.t ?: now
        return LabResult(t, KEY, Math.round(lph * 100) / 100.0, extra(tempC, i.minutes ?: 0, i.drunkMl))
    }
}

// ---------------------------------------------------------------- the work: inputs and outputs

/**
 * What [Training.compute] needs: band minutes up to [anchor] (the day shown), band workouts (epoch ms: start, end), the
 * circuits, the zones, the tagged days, today's readiness and the load ratio (F14's acute : chronic).
 */
class TrainIn(
    val mins: Map<LocalDate, Minutes>, val workouts: List<Pair<Long, Long>>, val runs: List<CircuitRun>, val z: Zones?,
    val anchor: LocalDate, val today: LocalDate, val zone: ZoneId, val tags: Set<LocalDate>, val readiness: Int?, val ratio: Double?,
    val now: Long,
    /** 4.13 V10: the day you are living (DayClock: the calendar day before [today] until your day's end). */
    val lived: LocalDate = today,
) {
    /**
     * Critic C-43: the last whole day S2 and S3 run to. While the day shown is today (or the day you are still living), that
     * is the day before the day you live: today's unfinished load would pull fitness and fatigue down in the morning and turn
     * a varied week flat. A past day runs to itself.
     */
    val done: LocalDate get() = if (!anchor.isBefore(lived)) lived.minusDays(1) else anchor
}

/** S1, S2, S3 for the day shown; S11 for today only; and the circuit days' loads (Q4, S11). */
class TrainOut(
    val noZones: Boolean, val split: EasySplit?, val same: Sameness?, val fresh: Fresh?, val sketch: WeekSketch?,
    val circuitLoads: Map<LocalDate, Int?>,
)

// ---------------------------------------------------------------- the part's state

data class TrainingUi(
    val ready: Boolean = false,
    /** When S1, S2, S3 and S11 were last worked out (epoch ms; 0 = not yet), and for which day. */
    val at: Long = 0L,
    val anchor: LocalDate? = null,
    /** No zones yet (age and resting heart rate): nothing to split or count. */
    val noZones: Boolean = false,
    val split: EasySplit? = null,
    val same: Sameness? = null,
    val fresh: Fresh? = null,
    val sketch: WeekSketch? = null,
    /** S11: the sketch kept in sketch.json (what each day first was). */
    val kept: List<SketchDay> = emptyList(),
    /** Q4: every rating, oldest first, and the circuit days' loads (absent = not read yet; null = no band minutes). */
    val ratings: List<RpeRating> = emptyList(),
    val circuitLoads: Map<LocalDate, Int?> = emptyMap(),
    /** S3: the event date picked. */
    val event: LocalDate? = null,
    /** S9: the test in progress and the hour's temperature for its session. */
    val draft: SweatDraft? = null,
    val temp: SweatTemp? = null,
)

sealed interface TrainingCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/training: drop this part's live state. */
    data object Cleared : TrainingCmd
    data object Refresh : TrainingCmd
    /** Q4: one tap, 1 to 10. */
    data class Rate(val session: RpeSession, val rating: Int) : TrainingCmd
    data class Unrate(val id: String) : TrainingCmd
    /** S3: the event date (null clears it). */
    data class Event(val date: LocalDate?) : TrainingCmd
    /** S9: the test in progress (null = start over). */
    data class Draft(val d: SweatDraft?) : TrainingCmd
    /** S9: keep the result (and clear the test). */
    data class KeepSweat(val r: LabResult) : TrainingCmd
    /** S9: read the temperature at [mid] from the weather already kept (only when that is on). */
    data class ReadTemp(val mid: Long) : TrainingCmd
}

/** Kept numbers (each with a history), and the keys whose day value is the day's average / highest / lowest ([LabMetrics.byDay]). */
object TrainingMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef(Rpe.KEY, "Effort felt against usual", "", Fam.BODY, null, "your 1-to-10 rating of a session minus your usual rating at its load (the least-squares line of rating on load over your last 20 rated sessions), the day's average", 1, lab = true),
        SeriesDef(Sweat.KEY, "Sweat rate", "l/h", Fam.BODY, null, "(weight before - weight after + litres drunk) / hours of the session, from a sweat rate test", 2, lab = true),
    )
    val AVG: Set<String> = setOf(Rpe.KEY)
    val BEST_HIGH: Set<String> = emptySet()
    val BEST_LOW: Set<String> = emptySet()
}

object TrainingText {
    const val PRIVACY = "Training plan (4.12): your effort ratings (each session's time, your 1-to-10 rating and its load), the event " +
        "date you pick, the last week sketch and a sweat rate test you have not finished stay on this phone in the app's private " +
        "storage (filesDir/training) and go with Delete all history; the rating gaps and sweat rates you keep go with the heart tests' " +
        "results. The 80/20 split, the sameness of the week, fitness, fatigue and form are worked out on this phone from your " +
        "band's minutes, workouts and circuits and are not kept. The sweat test reads your weigh-ins from Health Connect only to " +
        "fill its two weights, and the hour's temperature only from what the weather (WORKOUTS > Trails) already read: " +
        "this part asks no service itself. Nothing of it leaves the phone."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "A sketch of your next 7 days" to "a week outline from fixed rules on your usual training days, load and readiness",
    )
    val NUMS: List<Num> = listOf(
        Num("q4RpeGap", Src.WORKED, listOf("How hard each session felt to you"),
            "Not a fitness test or a sign of illness: your own rating set against your own usual rating at that load.",
            "A rating moves with mood, sleep, heat and what you expected; it needs 6 rated sessions with a load before it has a usual.",
            keys = listOf("Effort felt against usual", "How hard it felt")),
        Num("s1EasyShare", Src.WORKED, listOf("Your training minutes this week split into easy"),
            "Not a training plan or a fitness test: the share of your band's minutes in workouts and walks under your zone 3.",
            "Wrist readings lag in fast changes, and zones from 220 minus age can sit several beats off for you.",
            keys = listOf("Easy, moderate and hard")),
        Num("s2Monotony", Src.WORKED, listOf("How alike your days' training loads were"),
            "Not strain or a warning: the average daily load of 7 days divided by how much the days differed.",
            "Days with the band off count as no load, and a week with few days of data swings it.",
            keys = listOf("Sameness of the week")),
        Num("s3Form", Src.WORKED, listOf("Fitness, fatigue and form: two running averages"),
            "Not a measured fitness or a race prediction: running averages of your heart-based load and their difference.",
            "It knows only the load the band saw; strength work, illness and sleep do not move it, and the first 6 weeks lean on the starting value.",
            keys = listOf("Fitness, fatigue and form", "Fresh for a date")),
        Num("s9Sweat", Src.WORKED, listOf("Your sweat rate: litres lost an hour"),
            "Not a hydration test or medical advice: two weigh-ins and what you drank, over the session's hours.",
            "A home scale reads to about 0.1 kg; a toilet visit, food or wet clothes between the weigh-ins change it.",
            keys = listOf("Sweat rate", "Sweat rate test")),
    )
}

// ---------------------------------------------------------------- the arithmetic that joins it up, and the files

object Training {
    const val RATINGS = "ratings.csv"
    const val EVENT = "event.json"
    const val SKETCH = "sketch.json"
    const val SWEAT = "sweat.json"

    /** S1, S2, S3, S11 and the circuit days' loads from the inputs (pure). */
    fun compute(i: TrainIn): TrainOut {
        val z = i.z ?: return TrainOut(true, null, null, null, null, emptyMap())
        val zone = i.zone
        val daily = java.util.TreeMap<LocalDate, Int>()
        for ((d, m) in i.mins) if (!d.isAfter(i.anchor) && m.worn() > 0) daily[d] = Insights.load(m.hr, z)
        val split = EasyHard.view(i.mins, i.workouts, z, i.anchor, zone)
        // C-43: whole days only (TrainIn.done): today's load so far would read as a light day
        val same = Monotony.week(daily, i.done)
        val fresh = FreshMath.fresh(daily, i.done, i.tags)
        val from = i.anchor.minusDays(Sketcher.TOP_WEEKS * 7L)
        val byDay = i.runs.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }.filterKeys { !it.isBefore(from) && !it.isAfter(i.anchor) }
        val loads = byDay.mapValues { (_, rs) -> Rpe.circuitLoad(rs, i.mins, zone, z) }
        val sketch = if (i.anchor != i.today) null else {
            val ws = i.workouts.mapNotNull { (a, b) ->
                val d = Instant.ofEpochMilli(a).atZone(zone).toLocalDate()
                if (d.isBefore(from) || d.isAfter(i.today)) return@mapNotNull null
                val s = Insights.series(Instant.ofEpochMilli(a), Instant.ofEpochMilli(b), i.mins, zone)
                PlanSession(d, if (s.any { it > 0 }) Insights.load(s, z) else null)
            }
            Sketcher.sketch(ws + loads.map { PlanSession(it.key, it.value) }, i.today, i.tags, i.readiness, i.ratio, i.now)
        }
        return TrainOut(false, split, same, fresh, sketch, loads)
    }

    /** Q4: a rating's day is tagged (left out of every usual). */
    fun tagged(tags: Set<LocalDate>, zone: ZoneId): (RpeRating) -> Boolean = { r -> Instant.ofEpochMilli(r.at).atZone(zone).toLocalDate() in tags }

    fun eventJson(d: LocalDate): String = Json.write(jObj("date" to jStr(d.toString())))

    fun eventOf(text: String): LocalDate? = try { (Json.parse(text) as? J.Obj)?.str("date")?.let { LocalDate.parse(it) } } catch (_: Exception) { null }

    fun sketchJson(days: List<SketchDay>, at: Long): String = Json.write(jObj(
        "at" to jNum(at.toDouble()),
        "days" to jArr(days.map { d ->
            jObj(*listOfNotNull("date" to jStr(d.date.toString()), "kind" to jStr(d.kind.name), "why" to jStr(d.why), d.was?.let { "was" to jStr(it.name) }).toTypedArray())
        }),
    ))

    fun sketchOf(text: String): List<SketchDay> = try {
        ((Json.parse(text) as? J.Obj)?.arr("days")?.l ?: emptyList()).mapNotNull { j ->
            val o = j as? J.Obj ?: return@mapNotNull null
            val d = o.str("date")?.let { LocalDate.parse(it) } ?: return@mapNotNull null
            val k = o.str("kind")?.let { n -> SketchKind.entries.firstOrNull { it.name == n } } ?: return@mapNotNull null
            SketchDay(d, k, o.str("why").orEmpty(), o.str("was")?.let { n -> SketchKind.entries.firstOrNull { it.name == n } })
        }
    } catch (_: Exception) { emptyList() }

    /** Written whole through a temporary file (app-private). */
    fun write(f: File, text: String) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    fun lines(f: File): List<String> = try { if (f.exists()) f.zLines().filter { it.isNotBlank() } else emptyList() } catch (_: Exception) { emptyList() }

    fun text(f: File): String? = try { if (f.exists()) f.zText() else null } catch (_: Exception) { null }
}

object TrainingPart : OutPart {
    private const val HOUR = 3_600_000L
    @Volatile private var dir: File? = null
    private var lastWork = 0L
    private var lastKey: Any? = null

    private fun f(name: String): File? = dir?.let { File(it, name) }

    override fun init(app: Context) {
        val d = File(app.filesDir, "training")
        dir = d
        val ratings = Training.lines(File(d, Training.RATINGS)).mapNotNull(RpeRating::parse).sortedBy { it.at }
        val event = Training.text(File(d, Training.EVENT))?.let(Training::eventOf)
        val kept = Training.text(File(d, Training.SKETCH))?.let(Training::sketchOf).orEmpty()
        val draft = Training.text(File(d, Training.SWEAT))?.let(SweatDraft::parse)
        Out.set { it.copy(training = it.training.copy(ready = true, ratings = ratings, event = event, kept = kept, draft = draft)) }
    }

    override fun onSecond(now: Long, s: UiState) {
        // at most once a minute; again when what goes in changed, else once an hour (S11's readiness and the day's minutes)
        if (now - lastWork < 60_000L) return
        val today = LocalDate.now(ZoneId.systemDefault())
        val key = listOf(s.hist.past?.date ?: today, s.ins?.today, s.ins?.year?.size, s.zones, s.burn.runs.size, s.history?.workouts?.size,
            s.ins?.readiness?.score, s.ins?.load?.ratio, DayTags.now.size)
        if (key == lastKey && Out.state.training.at != 0L && now - lastWork < HOUR) return
        lastWork = now
        lastKey = key
        TrainingWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Training) return
        when (val e = c.c) {
            TrainingCmd.Cleared -> {
                lastKey = null; lastWork = 0L
                Out.set { it.copy(training = TrainingUi(ready = true)) }
            }
            TrainingCmd.Refresh -> { lastKey = null; lastWork = 0L; TrainingWork.start(Out.ui()) }
            is TrainingCmd.Rate -> rate(e.session, e.rating)
            is TrainingCmd.Unrate -> {
                val r = Out.state.training.ratings.firstOrNull { it.id == e.id } ?: return
                val list = Out.state.training.ratings - r
                Out.set { it.copy(training = it.training.copy(ratings = list)) }
                saveRatings(list)
                Lab.cmd(LabCmd.Delete(r.at, Rpe.KEY))
            }
            is TrainingCmd.Event -> {
                Out.set { it.copy(training = it.training.copy(event = e.date)) }
                f(Training.EVENT)?.let { if (e.date == null) it.delete() else Training.write(it, Training.eventJson(e.date)) }
            }
            is TrainingCmd.Draft -> {
                val d = e.d
                Out.set { it.copy(training = it.training.copy(draft = d, temp = if (d == null) null else it.training.temp)) }
                f(Training.SWEAT)?.let { if (d == null) it.delete() else Training.write(it, d.json()) }
            }
            is TrainingCmd.ReadTemp -> if (Out.state.training.temp?.mid != e.mid) TrainingWork.temp(e.mid, Out.ui().trail.wxOn)
            is TrainingCmd.KeepSweat -> {
                Lab.cmd(LabCmd.Keep(e.r))
                Out.set { it.copy(training = it.training.copy(draft = null, temp = null)) }
                f(Training.SWEAT)?.delete()
            }
        }
    }

    private fun rate(sess: RpeSession, rating: Int) {
        val r = RpeRating(sess.id, rating.coerceIn(1, 10), sess.load, System.currentTimeMillis(), sess.at)
        val list = (Out.state.training.ratings.filter { it.id != r.id } + r).sortedBy { it.at }
        Out.set { it.copy(training = it.training.copy(ratings = list)) }
        saveRatings(list)
        keepGap(list, r.id)
    }

    private fun keepGap(list: List<RpeRating>, id: String) {
        val g = Rpe.gaps(list, Training.tagged(DayTags.now.keys, ZoneId.systemDefault())).firstOrNull { it.r.id == id } ?: return
        Rpe.result(g)?.let { Lab.cmd(LabCmd.Keep(it)) }
    }

    private fun saveRatings(list: List<RpeRating>) {
        f(Training.RATINGS)?.let { Training.write(it, list.joinToString("") { r -> r.line() + "\n" }) }
    }

    /** From [TrainingWork]: the numbers for [anchor]; circuit days rated before their band minutes were read get their load. */
    fun worked(at: Long, anchor: LocalDate, today: LocalDate, out: TrainOut) {
        val st = Out.state.training
        val filled = ArrayList<String>()
        val ratings = st.ratings.map { r ->
            if (r.load != null) r
            else Rpe.circuitDate(r.id)?.let { d -> out.circuitLoads[d] }?.let { l -> filled += r.id; r.copy(load = l) } ?: r
        }
        val sk = if (anchor == today) out.sketch?.let { Sketcher.withWas(it, st.kept) } else null
        Out.set {
            it.copy(training = it.training.copy(
                at = at, anchor = anchor, noZones = out.noZones, split = out.split, same = out.same, fresh = out.fresh,
                sketch = sk ?: it.training.sketch.takeIf { anchor != today }, kept = sk?.days ?: it.training.kept,
                circuitLoads = out.circuitLoads, ratings = ratings,
            ))
        }
        if (filled.isNotEmpty()) { saveRatings(ratings); filled.forEach { keepGap(ratings, it) } }
        if (sk != null && sk.days.isNotEmpty()) f(Training.SKETCH)?.let { Training.write(it, Training.sketchJson(sk.days, at)) }
    }

    /** From [TrainingWork]: S9's hour temperature. */
    fun temp(t: SweatTemp) {
        Out.set { it.copy(training = it.training.copy(temp = t)) }
    }
}
