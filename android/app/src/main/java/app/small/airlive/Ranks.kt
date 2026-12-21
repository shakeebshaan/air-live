package app.small.airlive

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

/*
 * Air Live 4.13 fork C: V3 where a day ranks among your days, V4 what moved this month, U9 next milestones, U12 four
 * questions on Today. Fixed, written-out sums only (counts, averages, percentiles, least-squares slopes), no models. Pure
 * logic here (JVM tests); the screens in ClearRanks.kt. The part reads the kept day lines and the back-dated scores on one
 * background thread, at most once a minute and only when the insights or the date changed (or every 30 minutes).
 */

// ---------------------------------------------------------------- V3 where a day ranks

/**
 * V3: where [day]'s value sits among the other days with a value in the [Ranks.WINDOW] days up to and including it
 * (tagged days left out, counted in [tagged]). [below] / [above] / [same]: the other days under, over and equal to it;
 * [n]: days with a value, the day included. [share]: the percent written by direction (better, or higher for a number
 * with no better way), days with the same value counting half; null when hidden (no value that day, or under
 * [Ranks.MIN_DAYS] days). [bins]: every one of those days (the day too) in equal-width steps from [lo] to [hi]; the day
 * sits in step [dayBin]. [span]: calendar days from the oldest day used to [day].
 */
data class DayRank(
    val day: LocalDate, val value: Double?, val n: Int, val below: Int, val above: Int, val same: Int, val tagged: Int,
    val first: LocalDate?, val span: Int, val share: Double?, val bins: List<Int>, val lo: Double, val hi: Double, val dayBin: Int,
) {
    val others: Int get() = below + above + same
}

// ---------------------------------------------------------------- V4 what moved

/** One number's month against the month before: averages, days on each side, and the usual spread it is measured in. */
data class Move(val key: String, val now: Double, val before: Double, val nNow: Int, val nBefore: Int, val spread: Double) {
    val diff: Double get() = now - before
    /** The change in units of the usual spread (the middle half's width of the earlier month's days). */
    val effect: Double get() = diff / spread
    /** 1 up, -1 down, 0 about the same (under [Ranks.SAME] of the usual spread). */
    val way: Int get() = if (abs(effect) < Ranks.SAME) 0 else if (effect > 0) 1 else -1
    /** True = moved the better way, false = the worse way, null = about the same or a number with no better way. */
    val better: Boolean? get() = Metrics.byKey[key]?.up?.takeIf { way != 0 }?.let { (way > 0) == it }
}

/**
 * V4: every number of [Metrics.all] over [nowFrom]..[nowTo] against [beforeFrom]..[beforeTo]. [best] and [worst]: up to
 * three moved the better and the worse way (largest first); [rest]: everything else by the size of the move. [few]: numbers
 * with days but under [Ranks.MIN_MONTH] in a month (key, days now, days before). [tagged]: tagged days left out.
 */
data class Moved(
    val nowFrom: LocalDate, val nowTo: LocalDate, val beforeFrom: LocalDate, val beforeTo: LocalDate, val soFar: Boolean,
    val best: List<Move>, val worst: List<Move>, val rest: List<Move>, val few: List<Triple<String, Int, Int>>, val tagged: Int,
) {
    val all: List<Move> get() = best + worst + rest
    val moved: Int get() = all.count { it.way != 0 }
    /** Full days in the newer window (0 on the 1st for "so far"). */
    val nowDays: Int get() = if (nowTo.isBefore(nowFrom)) 0 else ChronoUnit.DAYS.between(nowFrom, nowTo).toInt() + 1
}

/** U9: an all-time sum of one total ([Ranks.TOTALS]) over every kept day, the oldest of them, and how many days held one. */
data class Total(val key: String, val sum: Double, val days: Int, val first: LocalDate?)

// ---------------------------------------------------------------- U9 next milestones

/**
 * U9: one next mark. [title]: "311 km to 1,000 km this year"; [sub]: what it stands on; [whenText]: "about Thu 24 Dec",
 * "not at this pace this year". [date]: null when no date can be said.
 */
data class Mile(val id: String, val title: String, val sub: String, val whenText: String, val date: LocalDate?, val have: Double, val mark: Double)

/** The inputs of U9. [year]: the kept day lines of about the last year (Ins.year, today included); [stepRun]: Records' run now. */
class MileIn(
    val today: LocalDate,
    val year: List<DayRec>,
    val totals: List<Total> = emptyList(),
    val stepRun: Int? = null,
    val floor: List<FloorDay>? = null,
    val floorWords: String? = null,
    val promises: List<Promise> = emptyList(),
    val tags: Set<LocalDate> = emptySet(),
    /** 6.0 row 2 (P-31): the step goal Records' run counts (the one every page shows). */
    val stepGoal: Int = 10_000,
    /** Round 5 C-77: today's merged steps (StepsNow, MOVE's number); null = the band's day line. */
    val todaySteps: Int? = null,
    /** Round 5 C-77: what the run is of ("8,000+ steps", or "your step goal" when its days had goals of their own). */
    val runWhat: String? = null,
)

// ---------------------------------------------------------------- U12 four questions

/** One of the four questions answered: the sentence first, the number second, a status word, and what it used. */
data class Answer(
    val id: String, val sentence: String, val number: String, val tone: Tone, val word: String,
    /** The numbers the rule used, each with its dates and where it comes from. */
    val used: List<String>,
    /** False = too little to say yet (the sentence says what it needs). */
    val enough: Boolean,
    /** On a past day: which day it answers for, and anything kept for today only. */
    val past: String? = null,
)

/**
 * The inputs of U12. [day]: the day answered for (today, or the past day open); [days]: the kept day lines up to it
 * (Ins.year); [spikes]: the spikes the phone kept (null = the spike check has not run on this phone); [alert]: today's
 * newest heart alert (its words and time), null = none today.
 */
class FourIn(
    val day: LocalDate,
    val today: LocalDate,
    val days: List<DayRec>,
    val tags: Set<LocalDate> = emptySet(),
    val fitAge: Int? = null,
    val load: Load? = null,
    val off: OffDay? = null,
    val offFirst: OffDay? = null,
    val spikes: List<Spike>? = null,
    val alert: Pair<String, Long>? = null,
    val alertsOn: Boolean = false,
    val zone: ZoneId = ZoneId.systemDefault(),
)

object Ranks {
    const val WINDOW = 365
    const val MIN_DAYS = 14
    const val BINS = 12
    const val MIN_MONTH = 10
    const val SAME = 0.25

    /** Out pref: the Today view ("questions" = the four questions; missing = the cards). */
    const val U12_VIEW = "u12.view"

    // ------------------------------------------------------------ V3

    /** C-18: a number that adds up through the day is not ranked on the day itself until that day is over. */
    fun waitsForDayEnd(growing: Boolean, day: LocalDate, today: LocalDate): Boolean = growing && !day.isBefore(today)

    /**
     * V3 (see [DayRank]). [days]: the number's values by day; [up]: true higher is better, false lower, null neither.
     * Round 4 P-73: [shown] writes a value as the screen does; two days that print the same are the same (a raw 58.4 and
     * 57.9 both read "58": never "no other day has the same value" under a list of equal numbers).
     */
    fun rank(days: Map<LocalDate, Double>, day: LocalDate, up: Boolean?, tags: Set<LocalDate> = emptySet(), shown: ((Double) -> String)? = null): DayRank {
        val from = day.minusDays(WINDOW - 1L)
        val v = days[day]?.takeIf { !it.isNaN() }
        val others = ArrayList<Double>()
        var tagged = 0
        var first: LocalDate? = if (v != null) day else null
        for ((d, x) in days) {
            if (d == day || d.isBefore(from) || d.isAfter(day) || x.isNaN()) continue
            if (d in tags) { tagged++; continue }
            others += x
            if (first == null || d.isBefore(first)) first = d
        }
        val span = first?.let { ChronoUnit.DAYS.between(it, day).toInt() + 1 } ?: 0
        if (v == null) return DayRank(day, null, others.size, 0, 0, 0, tagged, first, span, null, emptyList(), 0.0, 0.0, -1)
        val sv = shown?.invoke(v)
        fun same(x: Double) = sv != null && shown?.invoke(x) == sv
        val below = others.count { it < v && !same(it) }
        val above = others.count { it > v && !same(it) }
        val same = others.size - below - above
        val n = others.size + 1
        var lo: Double = v
        var hi: Double = v
        for (x in others) { if (x < lo) lo = x; if (x > hi) hi = x }
        val k = if (hi > lo) BINS else 1
        val bins = IntArray(k)
        bins[bin(v, lo, hi, k)]++
        for (x in others) bins[bin(x, lo, hi, k)]++
        val share = if (n < MIN_DAYS || others.isEmpty()) null else 100.0 * ((if (up == false) above else below) + same / 2.0) / others.size
        return DayRank(day, v, n, below, above, same, tagged, first, span, share, bins.toList(), lo, hi, bin(v, lo, hi, k))
    }

    /** The step of [x] among [k] equal-width steps from [lo] to [hi] (the highest value falls in the last step). */
    fun bin(x: Double, lo: Double, hi: Double, k: Int): Int = if (k <= 1 || hi <= lo) 0 else ((x - lo) / (hi - lo) * k).toInt().coerceIn(0, k - 1)

    /** "Better than 83 % of your last 365 days" ("Higher than" for a number with no better way). */
    fun rankLine(r: DayRank, up: Boolean?): String =
        "${if (up == null) "Higher" else "Better"} than ${Fmt.pct(r.share ?: 0.0)} of your last ${r.span} days"

    // ------------------------------------------------------------ V4

    /** A round step per number: the usual spread is never taken under half of it (a count that barely varies has no middle half). */
    val STEP: Map<String, Double> = mapOf(
        "steps" to 1000.0, "distance" to 1.0, "kcal" to 100.0, "beats" to 5000.0, "rest" to 1.0, "hrv" to 5.0, "breath" to 0.5,
        "spo2" to 0.5, "skin" to 0.1, "vo2" to 1.0, "weight" to 0.5, "hrAvg" to 1.0, "wear" to 0.5, "stress" to 10.0, "sleep" to 0.5,
        "deep" to 10.0, "rem" to 10.0, "readiness" to 5.0, "sleepScore" to 5.0, "stressScore" to 5.0, "debt" to 30.0, "hrv7" to 5.0,
        "load" to 0.1, "strain" to 5.0, "fitAge" to 1.0,
    )

    /** Every number's values by day: the day numbers from the day lines, the scores from the back-dated history. */
    fun values(days: List<DayRec>, scores: Map<LocalDate, Map<String, Double>>): Map<String, Map<LocalDate, Double>> {
        val out = HashMap<String, Map<LocalDate, Double>>()
        for (def in Metrics.all) {
            val m = HashMap<LocalDate, Double>()
            val f = def.ofDay
            if (f != null) for (r in days) { f(r)?.takeIf { !it.isNaN() }?.let { m[r.date] = it } }
            else for ((d, row) in scores) { row[def.key]?.takeIf { !it.isNaN() }?.let { m[d] = it } }
            out[def.key] = m
        }
        return out
    }

    private fun inside(d: LocalDate, from: LocalDate, to: LocalDate) = !d.isBefore(from) && !d.isAfter(to)

    /**
     * V4: each number's average over [nowFrom]..[nowTo] minus its average over [beforeFrom]..[beforeTo], in units of its
     * usual spread (the middle half's width of the earlier window's days, never under half its [STEP]). A number needs
     * [MIN_MONTH] days with a value in each window; tagged days are left out of both and counted.
     */
    fun moved(
        values: Map<String, Map<LocalDate, Double>>, nowFrom: LocalDate, nowTo: LocalDate, beforeFrom: LocalDate, beforeTo: LocalDate,
        tags: Set<LocalDate> = emptySet(), soFar: Boolean = false,
    ): Moved {
        val moves = ArrayList<Move>()
        val few = ArrayList<Triple<String, Int, Int>>()
        for (def in Metrics.all) {
            val m = values[def.key] ?: continue
            val a = ArrayList<Double>()
            val b = ArrayList<Double>()
            for ((d, x) in m) {
                if (d in tags) continue
                if (inside(d, nowFrom, nowTo)) a += x else if (inside(d, beforeFrom, beforeTo)) b += x
            }
            if (a.isEmpty() && b.isEmpty()) continue
            if (a.size < MIN_MONTH || b.size < MIN_MONTH) { few += Triple(def.key, a.size, b.size); continue }
            b.sort()
            val iqr = Stats.pctl(b, 0.75) - Stats.pctl(b, 0.25)
            val spread = max(iqr, (STEP[def.key] ?: 1.0) / 2)
            moves += Move(def.key, a.average(), b.average(), a.size, b.size, spread)
        }
        val tagged = tags.count { inside(it, nowFrom, nowTo) || inside(it, beforeFrom, beforeTo) }
        val best = moves.filter { it.better == true }.sortedByDescending { abs(it.effect) }.take(3)
        val worst = moves.filter { it.better == false }.sortedByDescending { abs(it.effect) }.take(3)
        val rest = moves.filter { it !in best && it !in worst }.sortedByDescending { abs(it.effect) }
        return Moved(nowFrom, nowTo, beforeFrom, beforeTo, soFar, best, worst, rest, few, tagged)
    }

    /**
     * V4's two comparisons on [today]: the month just ended against the one before it, and this month so far (its full
     * days: today is not over) against the month just ended.
     */
    fun months(values: Map<String, Map<LocalDate, Double>>, today: LocalDate, tags: Set<LocalDate> = emptySet()): Pair<Moved, Moved> {
        val last = YearMonth.from(today).minusMonths(1)
        val before = last.minusMonths(1)
        val ended = moved(values, last.atDay(1), last.atEndOfMonth(), before.atDay(1), before.atEndOfMonth(), tags, false)
        val soFar = moved(values, today.withDayOfMonth(1), today.minusDays(1), last.atDay(1), last.atEndOfMonth(), tags, true)
        return ended to soFar
    }

    /** The Today card: from the 1st to the 7th of a month, until it is opened ([seen] = "2026-12"), worked out this month. */
    fun cardShows(today: LocalDate, seen: String?, m: Moved?, at: LocalDate?): Boolean =
        m != null && m.all.isNotEmpty() && today.dayOfMonth <= 7 && seen != YearMonth.from(today).toString() &&
            at != null && YearMonth.from(at) == YearMonth.from(today)

    fun monthName(d: LocalDate): String = d.month.getDisplayName(TextStyle.FULL, Locale.UK)

    /** "November against October", "1–5 Dec so far against November", "This month so far against November". */
    fun movedTitle(m: Moved): String = when {
        !m.soFar -> "${monthName(m.nowFrom)} against ${monthName(m.beforeFrom)}"
        m.nowDays == 0 -> "This month so far against ${monthName(m.beforeFrom)}"
        m.nowDays == 1 -> "${Fmt.dayMonth(m.nowFrom)} so far against ${monthName(m.beforeFrom)}"
        else -> "${m.nowFrom.dayOfMonth}–${Fmt.dayMonth(m.nowTo)} so far against ${monthName(m.beforeFrom)}"
    }

    fun wayWord(w: Int): String = when (w) { 1 -> "Up"; -1 -> "Down"; else -> "About the same" }

    /** "0.8 of your usual spread". */
    fun spreads(e: Double): String = String.format(Locale.US, "%.1f", abs(e)) + " of your usual spread"

    /** "9,120 steps against 8,400 steps · up 0.8 of your usual spread". */
    fun moveLine(m: Move): String {
        val def = Metrics.byKey.getValue(m.key)
        val way = when (m.way) { 1 -> "up ${spreads(m.effect)}"; -1 -> "down ${spreads(m.effect)}"; else -> "about the same (${spreads(m.effect)})" }
        return "${numLine(def, m.now)} against ${numLine(def, m.before)} · $way"
    }

    // ------------------------------------------------------------ U9

    /** The totals U9 sums: steps, distance (km) and heartbeats (the app keeps each per day). */
    val TOTALS: List<String> = listOf("steps", "distance", "beats")

    fun totalOf(key: String, r: DayRec): Double? = when (key) {
        "steps" -> r.stepsAll?.toDouble() // round 6 C-149: the kept band + phone total, as every steps count reads it
        "distance" -> r.distM?.div(1000)
        "beats" -> r.beats?.toDouble()
        else -> null
    }

    /** The all-time sums over every kept day. */
    fun totals(days: List<DayRec>): List<Total> = TOTALS.map { k ->
        var sum = 0.0
        var n = 0
        var first: LocalDate? = null
        for (r in days) {
            val v = totalOf(k, r) ?: continue
            sum += v
            n++
            val f = first
            if (f == null || r.date.isBefore(f)) first = r.date
        }
        Total(k, sum, n, first)
    }

    /** The run marks: 7, 14, 21, 30, 50, 100, 150, 200, 365, then each further 365. */
    val RUNS: List<Int> = listOf(7, 14, 21, 30, 50, 100, 150, 200, 365)

    /** The next of 1, 2, 5 x 10^k above [total]. */
    fun nextMark(total: Double): Double {
        var p = 1.0
        while (true) {
            for (m in doubleArrayOf(1.0, 2.0, 5.0)) if (m * p > total + 1e-9) return m * p
            p *= 10
        }
    }

    fun nextRun(n: Int): Int = RUNS.firstOrNull { it > n } ?: ((n / 365) + 1) * 365

    /** The average per day of the last 14 full days (today left out) over the days with a value; null under 7 such days. */
    fun pace(values: Map<LocalDate, Double>, today: LocalDate): Pair<Double?, Int> {
        val v = (1..14).mapNotNull { values[today.minusDays(it.toLong())] }
        return (if (v.size >= 7) v.average() else null) to v.size
    }

    /**
     * The day a total reaches its mark at [pace] a day: the days needed = what is left ÷ the pace, rounded up, today the
     * first of them. Null at a pace of 0 or none.
     */
    fun reachDate(left: Double, pace: Double?, today: LocalDate): LocalDate? {
        if (pace == null || pace <= 0) return null
        val days = ceil(left / pace - 1e-9).toLong().coerceAtLeast(1)
        return today.plusDays(days - 1)
    }

    private fun totalWords(key: String, v: Double): String = when (key) {
        "steps" -> "${Fmt.count(v)} steps"
        "distance" -> if (v < 10) "${Fmt.num(v, 1)} km" else "${Fmt.count(v)} km"
        "beats" -> "${Fmt.count(v)} heartbeats"
        else -> Fmt.count(v)
    }

    private fun paceWords(key: String, pace: Double?, n: Int): String =
        if (pace == null) "the pace needs 7 of your last 14 full days with a reading, has $n"
        else "${totalWords(key, pace)} a day, the average of your last 14 full days ($n with a reading)"

    /**
     * Round 7 P-106 (4): which count [have] is, the Heartbeats page's rule (a count names its span by its start): this
     * year's "this year so far" (", from Thu 1 Oct" when the kept days start after 1 January), all time "since Sun 1 Sep
     * 2024" (the first day kept with a value, [since]).
     */
    private fun countWords(allTime: Boolean, since: LocalDate?, today: LocalDate): String = when {
        allTime -> since?.let { "since ${Fmt.date(it, today)}" } ?: "all time"
        since != null && since.isAfter(LocalDate.of(today.year, 1, 1)) -> "this year so far, from ${Fmt.date(since, today)}"
        else -> "this year so far"
    }

    private fun totalMile(key: String, allTime: Boolean, have: Double, pace: Double?, n: Int, today: LocalDate, since: LocalDate? = null): Mile {
        val mark = nextMark(have)
        val left = mark - have
        val date = reachDate(left, pace, today)
        val endOfYear = LocalDate.of(today.year, 12, 31)
        val sub = "${totalWords(key, have)} ${countWords(allTime, since, today)} · ${paceWords(key, pace, n)}"
        // round 6 P-105: a this-year mark the pace cannot reach by 31 Dec says where the pace lands then (a number the user is on
        // course for), never "not at this pace this year"; the mark itself stays in the line under it
        if (!allTime && pace != null && date != null && date.isAfter(endOfYear)) {
            val lands = landing(have, pace, today)
            return Mile("$key.year", "About ${totalWords(key, lands)} by 31 Dec", "$sub · next mark ${totalWords(key, mark)}", "at your pace", null, have, lands)
        }
        val whenText = when {
            pace == null -> "no pace yet"
            date == null -> "not at this pace"
            else -> "about ${Fmt.date(date, today)}"
        }
        val scope = if (allTime) "all time" else "this year"
        val title = "${totalWords(key, left)} to ${totalWords(key, mark)} $scope"
        return Mile("$key.${if (allTime) "all" else "year"}", title, sub, whenText, date, have, mark)
    }

    /** Round 6 P-105: where a this-year total lands on 31 Dec at [pace] a day (today the first of the days left), to 3 figures. */
    fun landing(have: Double, pace: Double, today: LocalDate): Double {
        val days = ChronoUnit.DAYS.between(today, LocalDate.of(today.year, 12, 31)) + 1
        return round3(have + pace * days)
    }

    /** [v] to 3 significant figures (3,712,345 -> 3,710,000; 732.4 -> 732). */
    fun round3(v: Double): Double {
        if (v <= 0) return 0.0
        val p = Math.pow(10.0, Math.floor(Math.log10(v)) - 2)
        return Math.round(v / p) * p
    }

    /**
     * A run's next mark: one more qualifying day per day. [todayIn]: today already counts; [todayCan]: today can still
     * count (then the mark is reached on today + left - 1, else today + left).
     */
    fun runMile(id: String, have: Int, todayIn: Boolean, todayCan: Boolean, unit: String, what: String, sub: String, today: LocalDate): Mile {
        val mark = nextRun(have)
        val left = mark - have
        val date = if (!todayIn && todayCan) today.plusDays(left - 1L) else today.plusDays(left.toLong())
        val title = "$left more $unit${if (left == 1) "" else "s"} for a $mark-$unit $what"
        return Mile(id, title, sub, "about ${Fmt.date(date, today)}", date, have.toDouble(), mark.toDouble())
    }

    /** Kept bedtime promises in a row up to today (today counts once kept), and whether tonight's promise can still count. */
    fun bedRun(promises: List<Promise>, today: LocalDate): Triple<Int, Boolean, Boolean>? {
        val bed = promises.filter { it.kind == PromiseKind.BED }.associateBy { it.date }
        if (bed.isEmpty()) return null
        val todayIn = bed[today]?.kept == true
        val todayCan = bed[today]?.let { it.kept == null } == true
        var d = if (todayIn) today else today.minusDays(1)
        var n = 0
        while (bed[d]?.kept == true) { n++; d = d.minusDays(1) }
        return Triple(n, todayIn, todayCan)
    }

    /**
     * U9: for each total this year (and all time where its next mark comes within a year and the history goes back before
     * this year) and each run, the next round mark and about when it comes at your pace. Soonest first; undated last.
     */
    fun miles(i: MileIn): List<Mile> {
        val out = ArrayList<Mile>()
        val today = i.today
        val jan1 = LocalDate.of(today.year, 1, 1)
        for (key in TOTALS) {
            val vals = HashMap<LocalDate, Double>()
            for (r in i.year) { if (!r.date.isAfter(today)) totalOf(key, r)?.let { vals[r.date] = it } }
            // round 6 C-149: today's steps as MOVE has them (merged, StepsNow), so the year's total and the run read one number
            if (key == "steps") i.todaySteps?.let { t -> vals[today] = maxOf(vals[today] ?: 0.0, t.toDouble()) }
            val have = vals.filterKeys { !it.isBefore(jan1) }.values.sum()
            val (pace, n) = pace(vals, today)
            if (have <= 0 && pace == null) continue
            // round 7 P-106 (4): the year's count names its span ("from" its first day when the kept days start this year)
            val t = i.totals.firstOrNull { it.key == key }
            val startedThisYear = vals.keys.none { it.isBefore(jan1) } && t?.first?.isBefore(jan1) != true
            val yearFrom = if (startedThisYear) vals.keys.minOrNull() else null
            out += totalMile(key, false, have, pace, n, today, yearFrom)
            if (t == null) continue
            if (t.first == null || !t.first.isBefore(jan1) || t.sum <= have) continue
            val all = totalMile(key, true, t.sum, pace, n, today, t.first)
            if (all.date != null && !all.date.isAfter(today.plusDays(365))) out += all
        }
        i.stepRun?.let { run ->
            // round 5 C-77: today on its merged steps (MOVE's number) at today's goal, as Records' run counts it
            val todaySteps = i.todaySteps ?: i.year.firstOrNull { it.date == today }?.steps ?: 0
            val todayIn = todaySteps >= i.stepGoal.coerceAtLeast(1) && today !in i.tags
            out += runMile("run.steps", run, todayIn, today !in i.tags, "day", "run of ${i.runWhat ?: "${Fmt.count(i.stepGoal)}+ steps"}",
                "$run day${if (run == 1) "" else "s"} in a row now" + (if (todayIn) ", today included" else ", today joins at ${Fmt.count(i.stepGoal)}"), today)
        }
        i.floor?.takeIf { it.isNotEmpty() }?.let { fl ->
            val run = Floor.run(fl, today, i.tags)
            val todayIn = today !in i.tags && fl.firstOrNull { it.date == today }?.met == true
            out += runMile("run.floor", run, todayIn, today !in i.tags, "day", "floor run",
                "$run day${if (run == 1) "" else "s"} in a row on your floor" + (i.floorWords?.let { " ($it)" } ?: "") +
                    (if (todayIn) ", today included" else if (today !in i.tags) "; today still counts" else ""), today)
        }
        bedRun(i.promises, today)?.let { (run, todayIn, todayCan) ->
            out += runMile("run.bed", run, todayIn, todayCan, "night", "bedtime run",
                "$run kept bedtime promise${if (run == 1) "" else "s"} in a row" + (if (todayCan) "; tonight's still counts" else ""), today)
        }
        return out.sortedWith(compareBy<Mile> { it.date == null }.thenBy { it.date })
    }

    // ------------------------------------------------------------ U12

    /** The four questions in their order: id and the question. */
    val QUESTIONS: List<Pair<String, String>> = listOf(
        "heart" to "How is my heart?", "fit" to "How fit am I?", "off" to "Is something off?", "heading" to "Where am I heading?",
    )

    fun question(id: String): String = QUESTIONS.firstOrNull { it.first == id }?.second ?: id

    /** A number of a day line by key (sleep in hours; null = none that day). */
    fun dayValue(key: String, r: DayRec): Double? = when (key) {
        "rest" -> r.rest
        "hrv" -> r.hrv
        "breath" -> r.breath
        "spo2" -> r.spo2
        "skin" -> r.skin
        "sleep" -> r.night?.asleep?.div(60.0)
        "steps" -> r.steps?.toDouble()
        "weight" -> r.weight
        "vo2" -> r.vo2
        else -> null
    }

    private fun lowerName(key: String): String = when (key) {
        "rest" -> "resting heart rate"; "hrv" -> "HRV"; "breath" -> "breathing"; "spo2" -> "blood oxygen"
        "skin" -> "skin temperature"; "sleep" -> "sleep"; "steps" -> "steps"; "weight" -> "weight"; else -> key
    }

    /** "30 Nov to 6 Dec" (the year added when it is not [today]'s). */
    fun span(a: LocalDate, b: LocalDate, today: LocalDate): String =
        "${Fmt.dayMonth(a)}${if (a.year != b.year) " ${a.year}" else ""} to ${Fmt.dayMonth(b)}${if (b.year != today.year) " ${b.year}" else ""}"

    private fun valueWords(key: String, v: Double): String = when (key) {
        "rest" -> Fmt.bpm(v)
        "hrv" -> "${v.roundToInt()} ms"
        "breath" -> "${Fmt.num(v, 1)} a minute"
        "spo2" -> "${Fmt.num(v, 1)} %"
        "skin" -> Fmt.change(v, 1, "°C")
        "sleep" -> Fmt.dur((v * 60).roundToInt())
        "steps" -> Fmt.count(v)
        "weight" -> Fmt.kg(v)
        else -> Fmt.num(v, 1)
    }

    /** The four answers for [i.day]. */
    fun four(i: FourIn): List<Answer> = listOf(heart(i), fit(i), off(i), heading(i))

    private fun pastNote(i: FourIn): String? = if (i.day == i.today) null else "For ${Fmt.date(i.day, i.today)}, from the days up to it."

    /**
     * U12 heart: resting heart rate and HRV, each averaged over the 7 days up to the day (4 with a value at least), against
     * the usual = the middle half of the 30 days before those 7 (10 with a value at least); tagged days left out. Resting
     * heart rate above its usual or HRV below it counts as off. None off: As usual (Better than usual when one sits on its
     * better side); one off: One off usual; both: Both off usual.
     */
    fun heart(i: FourIn): Answer {
        val by = i.days.associateBy { it.date }
        val week = (0L..6L).map { i.day.minusDays(it) }.filter { it !in i.tags }
        val base = (7L..36L).map { i.day.minusDays(it) }.filter { it !in i.tags }
        val phrases = ArrayList<String>()
        val nums = ArrayList<String>()
        val used = ArrayList<String>()
        val lacking = ArrayList<String>()
        var worse = 0
        var better = 0
        var judged = 0
        for (key in listOf("rest", "hrv")) {
            val w = week.mapNotNull { d -> by[d]?.let { dayValue(key, it) } }
            val b = base.mapNotNull { d -> by[d]?.let { dayValue(key, it) } }
            if (w.size < 4 || b.size < 10) { lacking += "${lowerName(key)}: ${w.size} of 4 days this week, ${b.size} of 10 before"; continue }
            judged++
            val avg = w.average()
            // 5.2 row 16 (P-16): the range through the one usual's function; judged as the reason writes it (one decimal)
            val n = YourUsual.ofValues(b, 10)!!
            val side = YourUsual.side(avg, n.lo, n.hi, 0.1)
            val bad = if (key == "rest") side == 1 else side == -1
            val good = side != 0 && !bad
            if (bad) worse++
            if (good) better++
            val name = if (key == "rest") "resting heart rate" else "HRV"
            phrases += "$name is " + when (side) { 1 -> "above your usual"; -1 -> "below your usual"; else -> "inside your usual range" } +
                (if (bad) " (the worse way)" else if (good) " (the better way)" else "")
            nums += valueWords(key, avg)
            // one decimal in the reason, so an average just under its usual never reads as "57 below 57-59"
            val unit = if (key == "rest") "bpm" else "ms"
            used += "${if (key == "rest") "Resting heart rate" else "HRV"}: ${Fmt.num(avg, 1)} $unit, the average of ${w.size} days " +
                "(${span(i.day.minusDays(6), i.day, i.today)}); your usual ${Fmt.num(n.lo, 1)}–${Fmt.num(n.hi, 1)} $unit, the middle half of ${b.size} days " +
                "(${span(i.day.minusDays(36), i.day.minusDays(7), i.today)}). Band synced"
        }
        if (judged == 0) return Answer(
            "heart", "Too little to say yet: needs 4 of the last 7 days with resting heart rate or HRV and 10 days in the 30 before them (${lacking.joinToString("; ")}).",
            "–", Tone.NEUTRAL, "Too few days", lacking.map { it.replaceFirstChar { c -> c.uppercase() } }, false, pastNote(i),
        )
        val (tone, word, lead) = when {
            worse >= 2 -> Triple(Tone.LOW, "Both off usual", "Both of your heart's numbers are off your usual")
            worse == 1 -> Triple(Tone.WATCH, "One off usual", "One of your heart's numbers is off your usual")
            better > 0 -> Triple(Tone.GOOD, "Better than usual", "Your heart is better than usual")
            else -> Triple(Tone.GOOD, "As usual", "Your heart is as usual")
        }
        val missing = if (lacking.isNotEmpty()) " (${lacking.joinToString("; ").substringBefore(":")}: too few days)" else ""
        // P-16: the numbers are 7-day averages, so the tile says so next to the day's own resting rate and HRV
        return Answer("heart", "$lead: ${phrases.joinToString(" and ")} over the last 7 days$missing.", nums.joinToString(" · ") + " · $AVG7", tone, word, used, true, pastNote(i))
    }

    /** P-16 (critic round 2): the heart answer's numbers are averages; its tile and card say so. */
    const val AVG7 = "7-day average"

    /** Load over this ratio makes the fitness answer Watch, whatever VO2 max does (A6's "building fast"). */
    const val LOAD_HIGH = 1.3
    /** The VO2 max change over 90 days that counts as rising or slipping. */
    const val VO2_SIZE = 0.5

    /**
     * U12 fit: the newest VO2 max of the 90 days up to the day, and its direction = the least-squares slope of those 90 days'
     * readings (7 at least, over 30 days or more) times 90. Rising at +0.5 or more, Slipping at -0.5 or less, else Holding.
     * A training load over 1.3x your usual week: Building fast, whatever VO2 max does. Fitness age is named when known.
     */
    fun fit(i: FourIn): Answer {
        val from = i.day.minusDays(89)
        val v = i.days.filter { inside(it.date, from, i.day) && it.vo2 != null && it.date !in i.tags }.sortedBy { it.date }
        if (v.isEmpty()) return Answer(
            "fit", "Too little to say yet: needs a VO2 max reading from your band in the 90 days up to ${Fmt.date(i.day, i.today)}.",
            "–", Tone.NEUTRAL, "Too few readings", listOf("VO2 max: no reading in ${span(from, i.day, i.today)}"), false, pastNote(i),
        )
        val newest = v.last()
        val vo2 = newest.vo2!!
        val spanDays = ChronoUnit.DAYS.between(v.first().date, newest.date)
        val dir = if (v.size >= 7 && spanDays >= 30) Stats.slope(v.map { ChronoUnit.DAYS.between(i.day, it.date).toDouble() }, v.map { it.vo2!! })?.times(90) else null
        val ratio = i.load?.ratio
        val (tone, word) = when {
            ratio != null && ratio > LOAD_HIGH -> Tone.WATCH to "Building fast"
            dir == null -> Tone.NEUTRAL to "No direction yet"
            dir >= VO2_SIZE -> Tone.GOOD to "Rising"
            dir <= -VO2_SIZE -> Tone.WATCH to "Slipping"
            else -> Tone.NEUTRAL to "Holding"
        }
        val dirWords = when {
            dir == null -> "; its direction needs 7 readings over 30 days or more (has ${v.size} over $spanDays days)"
            dir >= VO2_SIZE -> " and rising: ${Fmt.change(dir, 1)} over 90 days"
            dir <= -VO2_SIZE -> " and slipping: ${Fmt.change(dir, 1)} over 90 days"
            else -> " and holding steady over 90 days (${Fmt.change(dir, 1)})"
        }
        val loadWords = i.load?.let { l ->
            l.ratio?.let { r ->
                " Training load " + (when { r > LOAD_HIGH -> "is building fast"; r < 0.8 -> "is slipping"; else -> "is steady" }) +
                    String.format(Locale.US, " (%.2f× your usual week).", r)
            }
        } ?: ""
        val sentence = "Your VO2 max is ${Fmt.num(vo2, 1)}$dirWords." + (i.fitAge?.let { " Fitness age $it." } ?: "") + loadWords
        val used = ArrayList<String>()
        used += "VO2 max: ${Fmt.num(vo2, 1)} on ${Fmt.date(newest.date, i.today)}, the newest of ${v.size} readings (${span(from, i.day, i.today)}). Band synced"
        if (dir != null) used += "Direction: the least-squares slope of those ${v.size} readings times 90 days, ${Fmt.change(dir, 1)}. Worked out"
        i.fitAge?.let { used += "Fitness age: $it, VO2 max against published age norms for your age. Worked out" }
        i.load?.ratio?.let { used += String.format(Locale.US, "Training load: %.2f×", it) + ", the last 7 days' zone minutes against your average week of the last 28. Worked out" }
        return Answer("fit", sentence, "${Fmt.num(vo2, 1)} VO2 max", tone, word, used, true, pastNote(i))
    }

    /** The night numbers the two-day check reads. */
    val OFF_KEYS: List<String> = listOf("rest", "hrv", "breath", "spo2", "skin", "sleep")

    /** Which way is worse for the two-day check: 1 = higher, -1 = lower, 0 = either (no better way). */
    private fun worseSide(key: String): Int = when (key) { "rest" -> 1; "hrv", "spo2", "sleep" -> -1; else -> 0 }

    /**
     * A number off its usual two days in a row: on the newest day with a value (the day, or the day before when the day's
     * night has not synced) and the day before it, each one usual spread (Norm.sd) or more from the middle of its own 30
     * days before (7 days at least, tagged days left out; the spread never under half the number's [STEP]), on the same side, and that side the worse one (either side for
     * breathing and skin temperature). Returns (key, side) for each, and how many numbers could be checked.
     */
    fun twoDays(days: List<DayRec>, day: LocalDate, tags: Set<LocalDate> = emptySet()): Pair<List<Pair<String, Int>>, Int> {
        val by = days.associateBy { it.date }
        val out = ArrayList<Pair<String, Int>>()
        var checked = 0
        for (key in OFF_KEYS) {
            val d1 = listOf(day, day.minusDays(1)).firstOrNull { d -> d !in tags && by[d]?.let { dayValue(key, it) } != null } ?: continue
            val d0 = d1.minusDays(1)
            if (d0 in tags) continue
            fun side(d: LocalDate): Int? {
                val v = by[d]?.let { dayValue(key, it) } ?: return null
                val base = (1L..30L).map { d.minusDays(it) }.filter { it !in tags }.mapNotNull { x -> by[x]?.let { dayValue(key, it) } }
                val n = Stats.norm(base, 7) ?: return null
                val z = (v - n.med) / max(n.sd, (STEP[key] ?: 0.0) / 2)
                return if (z >= 1) 1 else if (z <= -1) -1 else 0
            }
            val s1 = side(d1) ?: continue
            val s0 = side(d0) ?: continue
            checked++
            if (s1 == 0 || s1 != s0) continue
            val w = worseSide(key)
            if (w == 0 || w == s1) out += key to s1
        }
        return out to checked
    }

    /**
     * U12 something off: off-day signs (F6 two nights in a row; one night = night 1 of 2), unexplained spikes that day,
     * a heart alert today, and the two-day check ([twoDays]). Nothing: Nothing off; off-day signs two nights in a row:
     * Off-day signs; anything else: Worth a look.
     */
    fun off(i: FourIn): Answer {
        val (two, checked) = twoDays(i.days, i.day, i.tags)
        val signs = ArrayList<String>()
        val used = ArrayList<String>()
        val isToday = i.day == i.today
        i.off?.let { signs += "off-day signs two nights in a row (${it.signs.joinToString(", ")})" }
        if (i.off == null) i.offFirst?.let { signs += "off-day signs last night only, night 1 of 2 (${it.signs.joinToString(", ")})" }
        used += "Off-day signs: " + (i.off?.let { "two nights in a row up to ${Fmt.date(it.date, i.today)}" } ?: i.offFirst?.let { "night 1 of 2 on ${Fmt.date(it.date, i.today)}" } ?: "none") +
            ". Your band's resting heart rate and HRV against your 30 days before, worked out"
        // one sign per number, said once: several numbers share one phrase so the sentence stays short
        when (two.size) {
            0 -> {}
            1 -> signs += "${lowerName(two[0].first)} ${if (two[0].second > 0) "above" else "below"} its usual two days in a row"
            else -> signs += "two days in a row off their usual: " + two.joinToString(", ") { (k, s) -> "${lowerName(k)} (${if (s > 0) "above" else "below"})" }
        }
        val twoExtra = max(0, two.size - 1)
        used += "Two days in a row: $checked of ${OFF_KEYS.size} night numbers checked" + (if (two.isEmpty()) ", none off" else ", " + two.joinToString(", ") { lowerName(it.first) } + " off") +
            ". Band synced, worked out"
        val dayWord = if (isToday) "today" else "that day"
        i.spikes?.let { sp ->
            val n = sp.count { it.open && Instant.ofEpochMilli(it.t).atZone(i.zone).toLocalDate() == i.day }
            if (n > 0) signs += "$n unexplained heart rate spike${if (n == 1) "" else "s"} $dayWord"
            used += "Unexplained spikes: $n $dayWord. Your band's heart rate, checked against the phone's steps, calendar and your taps"
        }
        if (isToday) {
            i.alert?.let { (what, t) -> signs += "a heart alert at ${Fmt.clock(Instant.ofEpochMilli(t).atZone(i.zone).toLocalTime())} ($what)" }
            if (i.alertsOn || i.alert != null) used += "Heart alerts: " + (i.alert?.let { "one today, ${it.first}" } ?: "none today") + ". Band live"
        }
        val count = signs.size + twoExtra
        if (checked == 0 && i.off == null && i.offFirst == null && signs.isEmpty()) return Answer(
            "off", "Too little to say yet: the two-day check needs 7 days of your band's night numbers in the 30 days before.",
            "–", Tone.NEUTRAL, "Too few days", used, false, pastNote(i),
        )
        val (tone, word) = when {
            i.off != null -> Tone.LOW to "Off-day signs"
            signs.isEmpty() -> Tone.GOOD to "Nothing off"
            else -> Tone.WATCH to "Worth a look"
        }
        val sentence = if (signs.isEmpty()) {
            val parts = ArrayList<String>()
            parts += "no off-day signs"
            if (i.spikes != null) parts += "no unexplained spikes"
            if (isToday && i.alertsOn) parts += "no heart alerts"
            parts += "no night number off its usual two days in a row"
            "Nothing stands out: " + parts.dropLast(1).joinToString(", ") + " and " + parts.last() + "."
        } else if (i.off != null) signs.joinToString("; ").replaceFirstChar { it.uppercase() } + "."
        else "Worth a look: " + signs.joinToString("; ") + "."
        val past = if (isToday) null else pastNote(i) + " Heart alerts are kept for today only, so they are left out."
        return Answer("off", sentence, "$count sign${if (count == 1) "" else "s"}", tone, word, used, true, past)
    }

    /** The change over 30 days below which U12 says "steady" (steps a day, bpm, hours of sleep, kg). */
    val HEADING_SIZE: Map<String, Double> = mapOf("steps" to 1000.0, "rest" to 1.5, "sleep" to 0.25, "weight" to 0.5)

    /** Steps and sleep up, resting heart rate down = the better way; weight has no better way here (words only). */
    private fun headingBetter(key: String, change: Double): Boolean? = when (key) {
        "steps", "sleep" -> change > 0
        "rest" -> change < 0
        else -> null
    }

    private fun changeWords(key: String, c: Double): String {
        val way = if (c > 0) "up" else "down"
        return when (key) {
            "steps" -> "steps went $way about ${Fmt.count(abs(c))} a day"
            "rest" -> "resting heart rate went $way about ${Fmt.num(abs(c), 1)} bpm"
            "sleep" -> "sleep went $way about ${Fmt.dur((abs(c) * 60).roundToInt())}"
            else -> "weight went $way about ${Fmt.kg(abs(c))}"
        }
    }

    private fun changeNumber(key: String, c: Double): String = when (key) {
        "steps" -> "${Fmt.change(c, 0)} steps a day"
        "rest" -> "${Fmt.change(c, 1)} bpm resting"
        "sleep" -> "${Fmt.change(c * 60, 0)} min sleep"
        else -> Fmt.change(c, 1, "kg")
    }

    /**
     * U12 heading: over the 30 days up to the day (tagged days left out), the least-squares slope of steps (full days
     * only), resting heart rate, sleep and weight, times 29 days = the change over the window. Each needs 14 days with a
     * value (weight: 4 weigh-ins over 14 days or more). Said only past [HEADING_SIZE]; smaller = steady. More numbers the
     * better way: Better way; more the worse way: Worse way; else Steady.
     */
    fun heading(i: FourIn): Answer {
        val from = i.day.minusDays(29)
        val moves = ArrayList<Pair<String, Double>>()
        val steady = ArrayList<String>()
        val few = ArrayList<String>()
        val used = ArrayList<String>()
        for (key in listOf("steps", "rest", "sleep", "weight")) {
            val pts = i.days.filter { r ->
                inside(r.date, from, i.day) && r.date !in i.tags && !(key == "steps" && r.date == i.today)
            }.mapNotNull { r -> dayValue(key, r)?.let { ChronoUnit.DAYS.between(i.day, r.date).toDouble() to it } }
            val spanDays = if (pts.isEmpty()) 0.0 else pts.maxOf { it.first } - pts.minOf { it.first }
            val ok = if (key == "weight") pts.size >= 4 && spanDays >= 14 else pts.size >= 14
            if (!ok) { few += lowerName(key); used += "${lowerName(key).replaceFirstChar { it.uppercase() }}: ${pts.size} days with a value, too few"; continue }
            val slope = Stats.slope(pts.map { it.first }, pts.map { it.second }) ?: run { few += lowerName(key); null } ?: continue
            val change = slope * 29
            val size = HEADING_SIZE.getValue(key)
            if (abs(change) >= size) moves += key to change else steady += lowerName(key)
            used += "${lowerName(key).replaceFirstChar { it.uppercase() }}: ${changeNumber(key, change)} over 30 days, the least-squares line through ${pts.size} days " +
                "(${span(from, i.day, i.today)}); said past ${changeNumber(key, size).removePrefix("+")}. " +
                (if (key == "weight") "Weigh-ins you log" else "Band synced")
        }
        val checked = moves.size + steady.size
        if (checked == 0) return Answer(
            "heading", "Too little to say yet: each number needs 14 days with a value in the last 30 (weight: 4 weigh-ins over 14 days).",
            "–", Tone.NEUTRAL, "Too few days", used, false, pastNote(i),
        )
        val better = moves.count { headingBetter(it.first, it.second) == true }
        val worse = moves.count { headingBetter(it.first, it.second) == false }
        val (tone, word) = when {
            better > worse -> Tone.GOOD to "Better way"
            worse > better -> Tone.WATCH to "Worse way"
            else -> Tone.NEUTRAL to "Steady"
        }
        fun joinAnd(l: List<String>) = if (l.size <= 1) l.joinToString("") else l.dropLast(1).joinToString(", ") + " and " + l.last()
        val sentence = buildString {
            append("Over the last 30 days ")
            if (moves.isEmpty()) append("${joinAnd(steady)} ${if (steady.size == 1) "held" else "all held"} steady")
            else {
                append("your " + joinAnd(moves.map { changeWords(it.first, it.second) }))
                if (steady.isNotEmpty()) append("; ${joinAnd(steady)} held steady")
            }
            if (few.isNotEmpty()) append(" (too few days for ${joinAnd(few)})")
            append(".")
        }
        val top = moves.maxByOrNull { abs(it.second) / HEADING_SIZE.getValue(it.first) }
        return Answer("heading", sentence, top?.let { changeNumber(it.first, it.second) } ?: "All steady", tone, word, used, true, pastNote(i))
    }
}

// ---------------------------------------------------------------- the part

/**
 * What this part draws (OutUi.ranks). [at]: the day [moved], [soFar] and [totals] were worked out for; [seen]: the month
 * ("2026-12") whose What moved card was opened.
 */
data class RanksUi(
    val ready: Boolean = false,
    val at: LocalDate? = null,
    val moved: Moved? = null,
    val soFar: Moved? = null,
    val seen: String? = null,
    val totals: List<Total> = emptyList(),
)

sealed interface RanksCmd {
    /** The What moved card (or its screen) was opened in [month] ("2026-12"): the card stays away until next month. */
    data class Seen(val month: String) : RanksCmd
    /** Delete all data (Settings > Band and data) removed this part's folder: drop the live state too. */
    data object Cleared : RanksCmd
}

/** The one small file: the month whose card was opened. */
object RanksStore {
    fun seen(text: String): String? = text.trim().takeIf { t -> try { YearMonth.parse(t); true } catch (_: Exception) { false } }
    fun seenText(month: String): String = month.trim() + "\n"
}

object RanksText {
    /** One privacy paragraph (empty = nothing kept). */
    const val PRIVACY = "Where a day ranks, What moved this month, Next milestones and Four questions (4.13) are worked out on this " +
        "phone from the day lines and scores Air Live already keeps; they add no new readings. One small file in the app's private " +
        "storage (filesDir/ranks) keeps the month whose What moved card you opened, so the card stays away until the next month; " +
        "it goes with Delete all history. Which Today view you picked (cards or four questions) is kept with the app's other settings. " +
        "Nothing of it leaves the phone."

    const val RULE_HEART = "Resting heart rate and HRV, each as its average over the 7 days up to the day (4 days with a value " +
        "at least), against your usual: the middle half of the 30 days before those 7 (10 days with a value at least), tagged " +
        "days left out. Resting heart rate above its usual or HRV below it counts as off. Neither off: As usual (Better than " +
        "usual when one sits on its better side). One off: One off usual. Both off: Both off usual."
    const val RULE_FIT = "VO2 max: the newest reading of the 90 days up to the day, and its direction: the least-squares slope of " +
        "those readings (7 at least, over 30 days or more) times 90 days. +0.5 or more: Rising. −0.5 or less: Slipping. Else: " +
        "Holding. A training load over 1.3× your usual week (the last 7 days' zone minutes against your average week of the last " +
        "28): Building fast, whatever VO2 max does. Fitness age is named when your age is set."
    const val RULE_OFF = "Four checks on the day: off-day signs (resting heart rate one usual spread over its middle while HRV is " +
        "one under it, two nights in a row; one night alone is night 1 of 2), unexplained heart rate spikes that day, a heart " +
        "alert today, and resting heart rate, HRV, breathing, blood oxygen, skin temperature or sleep one usual spread or more " +
        "from the middle of its own 30 days before (the spread never under half its round step), on its worse side (either side for breathing and skin temperature), two days " +
        "in a row. None: Nothing off. Off-day signs two nights in a row: Off-day signs. Anything else: Worth a look."
    const val RULE_HEADING = "The 30 days up to the day, tagged days left out: the least-squares line through steps (full days " +
        "only), resting heart rate, sleep and weight, its slope times 29 days = the change over the 30 days. Each needs 14 days " +
        "with a value (weight: 4 weigh-ins over 14 days or more). Words only past a set size: 1,000 steps a day, 1.5 bpm, 15 " +
        "minutes of sleep, 0.5 kg; smaller is steady. Steps and sleep up and resting heart rate down are the better way; weight " +
        "is said in words only. More the better way: Better way. More the worse way: Worse way. Else: Steady."

    /** The four rules by question id. */
    val RULES: Map<String, String> = mapOf("heart" to RULE_HEART, "fit" to RULE_FIT, "off" to RULE_OFF, "heading" to RULE_HEADING)

    /** Where each answer's numbers come from. */
    val FROM: Map<String, String> = mapOf(
        "heart" to "Resting heart rate and HRV: your band, through Health Connect. The averages and your usual range: worked out on this phone.",
        "fit" to "VO2 max: your band's own estimate, through Health Connect. Its direction, fitness age and training load (from your band's heart rate by the minute): worked out on this phone.",
        "off" to "Off-day signs and the two-day check: your band's night numbers, worked out on this phone. Spikes: your band's heart rate checked against the phone's steps, calendar and your taps. Heart alerts: your band's live heart rate while linked.",
        "heading" to "Steps, resting heart rate and sleep: your band, through Health Connect. Weight: the weigh-ins you log in the band's app. The lines: worked out on this phone.",
    )

    val CARDS: Map<String, Src> = mapOf("What moved this month" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        "What moved this month" to "a count of numbers that moved; each number's two averages and days are on its row",
    )
    val FEATURES: Map<String, String> = emptyMap()
    val NUMS: List<Num> = listOf(
        Num("rankDay", Src.WORKED, listOf("Where one day's value ranks among your other days"),
            "Not a grade of the day: a count of your own days above and below it, nothing more.",
            "A short or patchy history makes the share jump, and days with the same value count half.",
            keys = listOf("Where this day ranks")),
        Num("movedMonth", Src.WORKED, listOf("Each of the 25 numbers, one month's average against the month before"),
            "Not a judgement of the month: two averages and the gap between them, sized by how much your days usually vary.",
            "An average hides when in the month things changed, and a narrow usual spread makes a small change look big.",
            keys = listOf("What moved this month")),
        Num("nextMiles", Src.WORKED, listOf("The next round mark of each total and run"),
            "Not a goal set for you: round numbers and your own recent pace, nothing more.",
            "The date assumes your last 14 full days carry on unchanged; a trip, a sick week or a missed sync moves it.",
            keys = listOf("Next milestones")),
        Num("askHeart", Src.WORKED, listOf("Your heart in one sentence"),
            "Not a check of your heart's health: two of the band's numbers against your own usual, nothing more.",
            "Seven days of wrist readings can be pulled by a loose band, a late night or a hard week.",
            keys = listOf("How is my heart?")),
        Num("askFit", Src.WORKED, listOf("Your fitness in one sentence"),
            "Not a fitness test: the band's own VO2 max estimate and its direction, with your training load beside it.",
            "The band estimates VO2 max from walks and runs; few readings make the direction shaky.",
            keys = listOf("How fit am I?")),
        Num("askOff", Src.WORKED, listOf("Whether something is off, in one sentence"),
            "Not an alarm and not a finding about your body: a count of the app's own checks that fired.",
            "Each check rests on wrist readings and your own usual: one odd night or a loose band can trip one, and a quiet answer misses what the band cannot see.",
            keys = listOf("Is something off?")),
        Num("askHeading", Src.WORKED, listOf("Where you are heading, in one sentence"),
            "Not a forecast: the straight line that fits your last 30 days, said only past a set size.",
            "A straight line over 30 days is pulled by a few unusual days at either end, and weight needs regular weigh-ins.",
            keys = listOf("Where am I heading?")),
    )
}

object RanksPart : OutPart {
    private var dir: File? = null
    @Volatile private var busy = false
    @Volatile private var again = false
    private var lastIns: Any? = null
    private var lastDay: LocalDate? = null
    private var lastCheck = 0L
    private var lastRead = 0L

    private fun read(name: String): String = try { dir?.let { File(it, name) }?.takeIf { it.exists() }?.zText() ?: "" } catch (_: Exception) { "" }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    override fun init(app: Context) {
        dir = File(app.filesDir, "ranks")
        val seen = RanksStore.seen(read("seen.txt"))
        Out.set { it.copy(ranks = it.ranks.copy(ready = true, seen = seen)) }
        refresh()
    }

    /** At most once a minute: work it out again when the insights or the date changed, or 30 minutes after the last read. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastCheck < 60_000L) return
        lastCheck = now
        val today = LocalDate.now()
        if (s.ins !== lastIns || today != lastDay || now - lastRead >= 30 * 60_000L) {
            lastIns = s.ins
            lastDay = today
            lastRead = now
            refresh()
        }
    }

    /** Reads the kept day lines and the back-dated scores off the main thread and works V4's months and U9's all-time sums out. */
    private fun refresh() {
        if (busy) { again = true; return }
        busy = true
        val t = Thread {
            try {
                do {
                    again = false
                    val e = Engine.peek() ?: break
                    val days = e.dayRecs()
                    val scores = try { e.hist.scoreMap() } catch (_: Exception) { emptyMap() }
                    val today = LocalDate.now()
                    val values = Ranks.values(days, scores)
                    val (ended, soFar) = Ranks.months(values, today, DayTags.now.keys)
                    val totals = Ranks.totals(days)
                    Out.set { st -> st.copy(ranks = st.ranks.copy(ready = true, at = today, moved = ended, soFar = soFar, totals = totals)) }
                } while (again)
            } catch (_: Exception) {
            } finally {
                busy = false
            }
        }
        t.isDaemon = true
        t.priority = Thread.MIN_PRIORITY
        t.start()
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Ranks) return
        when (val r = c.c) {
            is RanksCmd.Seen -> {
                val m = RanksStore.seen(r.month) ?: return
                Out.set { it.copy(ranks = it.ranks.copy(seen = m)) }
                write("seen.txt", RanksStore.seenText(m))
            }
            RanksCmd.Cleared -> {
                Out.set { it.copy(ranks = RanksUi(ready = true)) }
                refresh()
            }
        }
    }
}
