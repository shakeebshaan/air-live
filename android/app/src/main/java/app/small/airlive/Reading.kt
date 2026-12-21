package app.small.airlive

import android.content.Context
import java.io.File
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// 4.7 Reading your own data, fork R: N6 before and after a date, N7 sweet spots, V1 find days, V2 any two numbers. One day
// table (the kept day lines plus bedtime, wake time, coffees, drinks, hours from the last bite to bed and screen minutes),
// then fixed, written-out sums over it. Pure logic here (JVM tests); the screens in ClearReading.kt, the Android reads in
// ReadingAndroid.kt.

// ---------------------------------------------------------------- the numbers

/**
 * One number the reading tools use. [up]: true = higher is better, false = lower is better, null = neither. [step] = a
 * round step a person can act on (filters, sweet-spot edges). [clock]: a time of day. [partial]: today's value is not over
 * yet (counts that add up through the day, tonight's bedtime), so today keeps only the numbers already complete.
 */
class RNum(
    val key: String, val name: String, val lower: String, val unit: String, val up: Boolean?, val step: Double,
    val clock: Boolean = false, val partial: Boolean = false,
)

object ReadNums {
    val all: List<RNum> = listOf(
        RNum("steps", "Steps", "steps", "steps", true, 1000.0, partial = true),
        RNum("distance", "Distance", "distance", "km", true, 1.0, partial = true),
        RNum("kcal", "Calories burned", "calories burned", "kcal", null, 100.0, partial = true),
        RNum("rest", "Resting heart rate", "resting heart rate", "bpm", false, 1.0),
        RNum("hrv", "HRV", "HRV", "ms", true, 5.0),
        RNum("hrAvg", "Average heart rate", "average heart rate", "bpm", null, 1.0, partial = true),
        RNum("breath", "Breathing", "breathing rate", "a minute", null, 0.5),
        RNum("spo2", "Blood oxygen", "blood oxygen", "%", true, 0.5),
        RNum("skin", "Skin temperature", "skin temperature", "°C", null, 0.1),
        RNum("vo2", "VO2 max", "VO2 max", "ml/kg/min", true, 1.0),
        RNum("weight", "Weight", "weight", "kg", null, 0.5),
        RNum("stress", "Stress minutes", "stress minutes", "min", false, 10.0, partial = true),
        RNum("sleep", "Sleep", "sleep", "h", true, 0.5),
        RNum("deep", "Deep sleep", "deep sleep", "min", true, 10.0),
        RNum("rem", "REM sleep", "REM sleep", "min", true, 10.0),
        RNum("bed", "Bedtime", "bedtime", "", null, 30.0, clock = true, partial = true),
        RNum("wake", "Wake time", "wake time", "", null, 30.0, clock = true),
        RNum("coffees", "Coffees", "coffees", "", null, 1.0, partial = true),
        RNum("drinks", "Drinks", "drinks", "", null, 1.0, partial = true),
        RNum("lastBite", "Last bite to bed", "hours between your last bite and bed", "h", null, 1.0, partial = true),
        RNum("screen", "Screen time", "screen time", "min", null, 30.0, partial = true),
    )
    val byKey: Map<String, RNum> = all.associateBy { it.key }

    fun name(key: String): String = byKey[key]?.name ?: key

    /** "7 h", "6 h 30 m", "45 min". */
    fun hm(min: Int): String = if (min >= 60 && min % 60 == 0) "${min / 60} h" else Fmt.dur(min)

    private fun d1(v: Double) = String.format(Locale.US, "%.1f", v)

    /** A value in its own words: "8,200 steps", "7 h 5 m", "23:30", "3.5 h". Sleep is kept in hours; bedtime in minutes after noon. */
    fun fmt(key: String, v: Double): String = when (key) {
        "steps" -> "${Fmt.count(v)} steps"
        "kcal" -> Fmt.kcal(v)
        "distance" -> "${d1(v)} km"
        "rest", "hrAvg" -> Fmt.bpm(v)
        "hrv" -> "${v.roundToInt()} ms"
        "breath" -> "${d1(v)} a minute"
        "spo2" -> "${d1(v)} %"
        "skin" -> Fmt.change(v, 1, "°C")
        "vo2" -> d1(v)
        "weight" -> Fmt.kg(v)
        "sleep" -> hm((v * 60).roundToInt())
        "deep", "rem", "stress", "screen" -> hm(v.roundToInt())
        "bed" -> clockOfNoon(v.roundToInt())
        "wake" -> Fmt.clock(((v.roundToInt() % 1440) + 1440) % 1440)
        "coffees", "drinks" -> if (abs(v - v.roundToInt()) < 1e-9) "${v.roundToInt()}" else d1(v)
        "lastBite" -> "${d1(v)} h"
        else -> Fmt.num(v, 1)
    }

    /** A difference in its own words: "+25 min", "1,200 more steps" style signs ("+1,200 steps"), "20 min later". */
    fun diff(key: String, d: Double): String = when (key) {
        "steps" -> Fmt.change(d, 0, "steps")
        "kcal" -> Fmt.change(d, 0, "kcal")
        "distance" -> Fmt.change(d, 1, "km")
        "rest", "hrAvg" -> Fmt.change(d, 0, "bpm")
        "hrv" -> Fmt.change(d, 0, "ms")
        "breath" -> Fmt.change(d, 1, "a minute")
        "spo2" -> Fmt.change(d, 1, "%")
        "skin" -> Fmt.change(d, 1, "°C")
        "vo2" -> Fmt.change(d, 1)
        "weight" -> Fmt.change(d, 1, "kg")
        "sleep" -> Fmt.change(d * 60, 0, "min")
        "deep", "rem", "stress", "screen" -> Fmt.change(d, 0, "min")
        "bed", "wake" -> d.roundToInt().let { m -> if (m == 0) "same time" else "${abs(m)} min ${if (m > 0) "later" else "earlier"}" }
        "coffees", "drinks", "lastBite" -> Fmt.change(d, 1)
        else -> Fmt.change(d, 1)
    }

    /** "more steps", "a later bedtime" (the first number of V2's sentence). */
    fun more(key: String): String = when (key) {
        "bed" -> "a later bedtime"
        "wake" -> "a later wake time"
        "rest", "hrv", "hrAvg", "breath", "spo2", "vo2", "weight" -> "a higher ${byKey[key]?.lower ?: key}"
        "skin" -> "a warmer skin temperature"
        "lastBite" -> "more time between your last bite and bed"
        else -> "more ${byKey[key]?.lower ?: key}"
    }
}

// ---------------------------------------------------------------- the day table

/** The inputs: the kept day lines, the quick log, the meal taps, screen minutes by day, and the tagged days. */
class ReadIn(
    val days: List<DayRec>,
    val habits: List<Pair<Long, String>>,
    val bites: List<Long>,
    val screen: Map<LocalDate, Int>,
    val zone: ZoneId,
    val today: LocalDate,
    val tags: Map<LocalDate, String> = DayTags.now,
)

/** Each kept day's numbers by [RNum.key] (a missing key = no value that day, never zero). */
class DayTable(val today: LocalDate, val rows: Map<LocalDate, Map<String, Double>>, val tags: Map<LocalDate, String>) {
    val dates: List<LocalDate> = rows.keys.sorted()
    fun v(d: LocalDate, key: String): Double? = rows[d]?.get(key)
    fun tagged(d: LocalDate): Boolean = d in tags
    /** Days with a value of [key]. */
    fun count(key: String): Int = rows.values.count { key in it }
    /** The numbers with at least [n] days. */
    fun keys(n: Int = 1): List<String> = ReadNums.all.map { it.key }.filter { count(it) >= n }
}

/** A change marked on a date (N6). */
data class Mark(val date: LocalDate, val label: String)

/** One plain row of a V1 filter. [kind]: "num" (with [key], [op], [a], [b]), "weekday", "weekend" or "tag" (with [key]). */
data class FRow(val kind: String, val key: String = "", val op: Op = Op.UNDER, val a: Double = 0.0, val b: Double = 0.0)

enum class Op(val word: String) { UNDER("under"), OVER("over"), BETWEEN("between") }

object Reading {
    const val WINDOW = 30L
    const val MIN_SIDE = 10
    const val MIN_STEP = 5
    const val MIN_PAIRS = 20
    const val MIN_FIND = 3
    private const val HOUR = 3_600_000L

    /** The start of the night that begins on the evening of [d]: the next day's main sleep, if it started between noon of [d] and noon the next day. */
    fun bedStart(next: DayRec?, d: LocalDate, zone: ZoneId): Instant? {
        val n = next?.night ?: return null
        val noon = d.atTime(12, 0).atZone(zone).toInstant()
        val mins = Duration.between(noon, n.start).toMinutes()
        return if (mins in 0 until 1440) n.start else null
    }

    /**
     * The day table. Day numbers are the band's (Metrics' day series); bedtime = the start of the night that begins that
     * evening (minutes after noon, so 23:30 = 690 and 01:00 = 780); wake time = the end of the night that ended that
     * morning; coffees and drinks = the quick-log taps that day, counted only on a day with any tap (a day with no tap is
     * unknown, not zero); last bite to bed = hours from the last meal tap, late-meal tap or food entry in the 12 hours
     * before that night's sleep start; screen = screen-on minutes the phone kept for that day. Today keeps only the numbers
     * that are complete in the morning.
     */
    fun table(i: ReadIn): DayTable {
        val by = i.days.associateBy { it.date }
        // 4.13 V10: a tap belongs to the day you lived (DayClock; midnight unless the day ends later)
        val taps = i.habits.groupBy { DayClock.dayOfMs(it.first, i.zone) }
        val bites = (i.bites + i.habits.filter { it.second == "late meal" }.map { it.first }).sorted()
        val out = HashMap<LocalDate, Map<String, Double>>()
        for (r in i.days) {
            val d = r.date
            if (d.isAfter(i.today)) continue
            val m = HashMap<String, Double>()
            for (def in Metrics.all) {
                val f = def.ofDay ?: continue
                if (def.key !in ReadNums.byKey) continue
                f(r)?.let { m[def.key] = it }
            }
            r.night?.let { n ->
                val e = n.end.atZone(i.zone)
                if (e.toLocalDate() == d) m["wake"] = (e.hour * 60 + e.minute).toDouble()
            }
            bedStart(by[d.plusDays(1)], d, i.zone)?.let { st ->
                val noon = d.atTime(12, 0).atZone(i.zone).toInstant()
                m["bed"] = Duration.between(noon, st).toMinutes().toDouble()
                val s = st.toEpochMilli()
                bites.lastOrNull { it < s && it >= s - 12 * HOUR }?.let { m["lastBite"] = (s - it).toDouble() / HOUR }
            }
            taps[d]?.let { t ->
                m["coffees"] = t.count { it.second == "coffee" }.toDouble()
                m["drinks"] = t.count { it.second == "alcohol" }.toDouble()
            }
            i.screen[d]?.let { m["screen"] = it.toDouble() }
            if (d == i.today) ReadNums.all.filter { it.partial }.forEach { m.remove(it.key) }
            if (m.isNotEmpty()) out[d] = m
        }
        return DayTable(i.today, out, i.tags)
    }

    // ------------------------------------------------------------ N6 before and after a date

    /** One number before and after: averages, days on each side and the usual spread before the date ([sd], Norm.sd). */
    data class Shift(val key: String, val before: Double, val after: Double, val nB: Int, val nA: Int, val sd: Double) {
        val diff: Double get() = after - before
        /** The change in units of the usual spread before the date. */
        val effect: Double get() = diff / sd
        /** True when the change goes the better way (null = the number has no better way, or the change is small). */
        val better: Boolean? get() = ReadNums.byKey[key]?.up?.takeIf { abs(effect) >= 0.5 }?.let { (diff > 0) == it }
    }

    /** [thin]: numbers with some days but under [MIN_SIDE] on a side (key, before, after). [afterDays]: days from the date so far (30 at most). */
    data class BeforeAfter(val mark: Mark, val shifts: List<Shift>, val thin: List<Triple<String, Int, Int>>, val afterDays: Int, val tagged: Int)

    /**
     * N6: every number, the 30 days before [m]'s date against the 30 days from it (the marked day starts "after"; today
     * counts only with its complete numbers), tagged days left out; each needs [MIN_SIDE] days on each side. Biggest change
     * first, measured in the usual spread of the 30 days before (the middle half, as a spread).
     */
    fun beforeAfter(t: DayTable, m: Mark): BeforeAfter {
        val afterDays = if (m.date.isAfter(t.today)) 0 else min(WINDOW, ChronoUnit.DAYS.between(m.date, t.today) + 1).toInt()
        val bDays = (1..WINDOW).map { m.date.minusDays(it) }
        val aDays = (0 until afterDays).map { m.date.plusDays(it.toLong()) }
        val tagged = (bDays + aDays).count { t.tagged(it) }
        val shifts = ArrayList<Shift>()
        val thin = ArrayList<Triple<String, Int, Int>>()
        for (n in ReadNums.all) {
            val b = bDays.filter { !t.tagged(it) }.mapNotNull { t.v(it, n.key) }
            val a = aDays.filter { !t.tagged(it) }.mapNotNull { t.v(it, n.key) }
            if (b.size < MIN_SIDE || a.size < MIN_SIDE) {
                if (b.isNotEmpty() || a.isNotEmpty()) thin += Triple(n.key, b.size, a.size)
                continue
            }
            // never under half the number's own step: a count that is nearly always 0 has no middle half to measure by
            val sd = max(Stats.norm(b, MIN_SIDE)!!.sd, n.step / 2)
            shifts += Shift(n.key, b.average(), a.average(), b.size, a.size, sd)
        }
        return BeforeAfter(m, shifts.sortedByDescending { abs(it.effect) }, thin, afterDays, tagged)
    }

    /** "About the same" under half a usual spread, "Moderate" under one, else "Large". */
    fun effectWord(e: Double): String = when {
        abs(e) < 0.5 -> "About the same"
        abs(e) < 1.0 -> "Moderate"
        else -> "Large"
    }

    /** "1.3 of your usual spread". */
    fun spreads(e: Double): String = String.format(Locale.US, "%.1f", abs(e)) + " of your usual spread"

    // ------------------------------------------------------------ N7 sweet spots

    /** A cause N7 groups days by. */
    val CAUSES: List<String> = listOf("steps", "bed", "coffees", "lastBite", "screen")

    /** A result N7 reads the day after the cause's day (the night that follows it and the next morning). */
    val RESULTS: List<String> = listOf("hrv", "deep", "sleep", "rest", "stress")

    /** The result's name as N7 says it ("HRV next morning"). */
    fun resultName(key: String): String = when (key) {
        "hrv" -> "HRV next morning"
        "deep" -> "Deep sleep that night"
        "sleep" -> "Sleep that night"
        "rest" -> "Resting heart rate next day"
        "stress" -> "Stress minutes next day"
        else -> ReadNums.name(key)
    }

    /** One step of days: values in lo until hi (null = open end), [n] days, the average result, and the results themselves. */
    data class Step(val lo: Double?, val hi: Double?, val label: String, val n: Int, val avg: Double?, val values: List<Double>)

    /** [best]: the marked step (5+ days and a Welch test against the other days under [P]); [candidate]: the best average among steps with 5+ days. */
    data class Sweet(val cause: String, val result: String, val steps: List<Step>, val days: Int, val candidate: Int?, val best: Int?, val p: Double?) {
        val ready: Boolean get() = steps.count { it.n >= MIN_STEP } >= 2
    }

    const val P = 0.05

    /** Round [v] to the nearest [u]. */
    private fun round(v: Double, u: Double) = Math.round(v / u) * u

    /** Edges for 4 or 5 steps: the days' quantiles rounded to the cause's own step, kept only when they split the days. */
    fun edges(values: List<Double>, cause: String): List<Double> {
        if (values.isEmpty()) return emptyList()
        val s = values.sorted()
        if (cause == "coffees" || cause == "drinks") return listOf(1.0, 2.0, 3.0).filter { e -> s.any { it >= e } }
        val u = ReadNums.byKey[cause]?.step ?: 1.0
        val k = if (s.size >= 50) 5 else 4
        val out = sortedSetOf<Double>()
        for (q in 1 until k) {
            val e = round(Stats.pctl(s, q.toDouble() / k), u)
            if (e > s.first() && e <= s.last()) out += e
        }
        return out.toList()
    }

    /** The words of a step of [cause]: "8,000 to 11,000", "under 4,000", "23:30 or later", "3 or more". */
    fun stepLabel(cause: String, lo: Double?, hi: Double?): String {
        fun f(v: Double) = when (cause) {
            "steps" -> Fmt.count(v)
            "bed" -> clockOfNoon(v.roundToInt())
            "coffees", "drinks" -> "${v.roundToInt()}"
            "lastBite" -> "${Fmt.num(v, if (v == v.roundToInt().toDouble()) 0 else 1)} h"
            "screen" -> ReadNums.hm(v.roundToInt())
            else -> Fmt.num(v, 1)
        }
        val count = cause == "coffees" || cause == "drinks"
        return when {
            count && hi != null && lo != null && hi - lo <= 1.0 + 1e-9 -> f(lo)
            count && lo == null && hi != null -> if (hi <= 1.0 + 1e-9) "0" else "under ${f(hi)}"
            count && hi == null && lo != null -> "${f(lo)} or more"
            lo == null && hi != null -> if (cause == "bed") "before ${f(hi)}" else "under ${f(hi)}"
            hi == null && lo != null -> if (cause == "bed") "${f(lo)} or later" else "${f(lo)} or more"
            lo != null && hi != null -> "${f(lo)} to ${f(hi)}"
            else -> "all"
        }
    }

    /**
     * N7: the days of [cause] grouped into 4 or 5 steps, the average of [result] the day after (the night that follows and
     * the next morning; tagged days on either side left out) per step. A step under [MIN_STEP] days is greyed out; the best
     * step is marked only with [MIN_STEP]+ days and a two-sided Welch test against all other days under [P].
     */
    fun sweet(t: DayTable, cause: String, result: String): Sweet {
        val pairs = t.dates.mapNotNull { d ->
            if (t.tagged(d) || t.tagged(d.plusDays(1))) return@mapNotNull null
            val c = t.v(d, cause) ?: return@mapNotNull null
            val r = t.v(d.plusDays(1), result) ?: return@mapNotNull null
            c to r
        }
        val e = edges(pairs.map { it.first }, cause)
        val bounds = listOf<Double?>(null) + e + listOf<Double?>(null)
        val steps = (0 until bounds.size - 1).map { k ->
            val lo = bounds[k]
            val hi = bounds[k + 1]
            val vs = pairs.filter { (c, _) -> (lo == null || c >= lo) && (hi == null || c < hi) }.map { it.second }
            Step(lo, hi, stepLabel(cause, lo, hi), vs.size, vs.takeIf { it.isNotEmpty() }?.average(), vs)
        }.filter { it.n > 0 }
        val up = ReadNums.byKey[result]?.up ?: true
        val ok = steps.indices.filter { steps[it].n >= MIN_STEP }
        val cand = if (ok.size < 2) null else if (up) ok.maxByOrNull { steps[it].avg!! } else ok.minByOrNull { steps[it].avg!! }
        // round 5 C-112: the best of [ok] groups was picked before the test, so its p is corrected for the pick (× the
        // groups that could have been picked, Bonferroni): a group that stands out by luck no longer passes 18-27 % of the time
        val p = cand?.let { c -> Chance.welchP(steps[c].values, steps.filterIndexed { i, _ -> i != c }.flatMap { it.values }) }?.let { minOf(1.0, it * ok.size) }
        val best = cand?.takeIf { p != null && p < P }
        return Sweet(cause, result, steps, pairs.size, cand, best, p)
    }

    /**
     * Round 5 C-112: several results of one cause read together ("Your best bedtime": deep, sleep, HRV) pass the one gate
     * What helps uses: Benjamini-Hochberg over their corrected p; a result that does not pass keeps its numbers, no "best".
     */
    /** Round 6 C-135: the outcomes Your best bedtime tests together (one gate for the three: [sweets]). */
    val BED_RESULTS = listOf("deep", "sleep", "hrv")

    /**
     * Round 6 C-135: THE sweet spot of [cause] for [result] every card and page shows: a bedtime against deep sleep, sleep
     * or HRV is read from the same [sweets] gate as Your best bedtime (Bonferroni over the groups, then BH over the three),
     * so Sweet spots and Your best bedtime never give two verdicts on one bedtime; every other pair is [sweet] alone.
     */
    fun sweetOf(t: DayTable, cause: String, result: String): Sweet =
        if (cause == "bed" && result in BED_RESULTS) sweets(t, cause, BED_RESULTS)[BED_RESULTS.indexOf(result)] else sweet(t, cause, result)

    fun sweets(t: DayTable, cause: String, results: List<String>): List<Sweet> {
        val ws = results.map { sweet(t, cause, it) }
        val pass = Chance.bh(ws.map { it.p ?: 1.0 }, P)
        return ws.mapIndexed { i, w -> if (pass[i]) w else w.copy(best = null) }
    }

    /** "HRV next morning is highest after 8,000 to 11,000 step days (23 days)"; null when no step stands out. */
    fun sweetLine(w: Sweet): String? {
        val b = w.best ?: return null
        val st = w.steps[b]
        val up = ReadNums.byKey[w.result]?.up ?: true
        val head = when (w.result) {
            "hrv" -> "HRV next morning is ${if (up) "highest" else "lowest"}"
            "deep" -> "Your deep sleep is highest"
            "sleep" -> "Your sleep is longest"
            "rest" -> "Resting heart rate the next day is lowest"
            "stress" -> "Stress minutes the next day are lowest"
            else -> "${resultName(w.result)} is best"
        }
        val days = if (w.cause == "bed") "${st.n} night${if (st.n == 1) "" else "s"}" else "${st.n} day${if (st.n == 1) "" else "s"}"
        return "$head ${causeWords(w.cause, st.label)} ($days)"
    }

    /** "after 8,000 to 11,000 step days", "when you go to bed 22:30 to 23:00", "after days with 0 coffees". */
    fun causeWords(cause: String, label: String): String = when (cause) {
        "steps" -> "after $label step days"
        "bed" -> "when you go to bed $label"
        "coffees" -> "after days with $label ${if (label == "1") "coffee" else "coffees"}"
        "drinks" -> "after days with $label ${if (label == "1") "drink" else "drinks"}"
        "lastBite" -> "when your last bite is $label before bed"
        "screen" -> "after days with $label of screen time"
        else -> "at $label"
    }

    // ------------------------------------------------------------ V1 find days

    /** "sleep under 6 h", "steps over 10,000", "weekday", "tagged travel". */
    fun rowWords(r: FRow): String = when (r.kind) {
        "weekday" -> "weekday"
        "weekend" -> "weekend"
        "tag" -> "tagged ${DayTag.of(r.key)?.word?.lowercase() ?: r.key}"
        else -> {
            val n = ReadNums.byKey[r.key]
            val name = n?.lower ?: r.key
            // "steps over 10,000", not "steps over 10,000 steps"
            fun f(v: Double) = if (r.key == "steps") Fmt.count(v) else ReadNums.fmt(r.key, v)
            when (r.op) {
                Op.UNDER -> if (n?.clock == true) "$name before ${f(r.a)}" else "$name under ${f(r.a)}"
                Op.OVER -> if (n?.clock == true) "$name after ${f(r.a)}" else "$name over ${f(r.a)}"
                Op.BETWEEN -> "$name between ${f(min(r.a, r.b))} and ${f(max(r.a, r.b))}"
            }
        }
    }

    /** Does [d] pass [r]? null = not known (the number has no value that day). */
    fun pass(t: DayTable, d: LocalDate, r: FRow): Boolean? = when (r.kind) {
        "weekday" -> d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY
        "weekend" -> d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
        "tag" -> t.tags[d] == r.key
        else -> t.v(d, r.key)?.let { v ->
            when (r.op) {
                Op.UNDER -> v < r.a
                Op.OVER -> v > r.a
                Op.BETWEEN -> v >= min(r.a, r.b) && v <= max(r.a, r.b)
            }
        }
    }

    /** One number on the found days against all other days; [sd] = its usual spread over both sides (never under half its step). */
    data class Cmp(val key: String, val on: Double, val off: Double, val nOn: Int, val nOff: Int, val sd: Double = 1.0) {
        val diff: Double get() = on - off
        /** The gap in units of the usual spread, so steps and sleep can be ranked together. */
        val effect: Double get() = diff / sd
    }

    /** [unknown]: days a row could not judge; [tagged]: tagged days left out (only when no row asks for a tag). */
    data class Found(val days: List<LocalDate>, val others: Int, val unknown: Int, val tagged: Int, val cmp: List<Cmp>, val hidden: List<Triple<String, Int, Int>>)

    /**
     * V1: the days that pass every row (rows joined by AND), and every number not used in a row on those days against all
     * other days, biggest gap (in its usual spread) first. A day a row cannot judge is left out of both sides and counted;
     * tagged days are left out unless a row asks for a tag. A number with under [MIN_FIND] days on either side is hidden
     * with its counts.
     */
    fun find(t: DayTable, rows: List<FRow>): Found {
        val tagRow = rows.any { it.kind == "tag" }
        val on = ArrayList<LocalDate>()
        val off = ArrayList<LocalDate>()
        var unknown = 0
        var tagged = 0
        for (d in t.dates) {
            if (!tagRow && t.tagged(d)) { tagged++; continue }
            val res = rows.map { pass(t, d, it) }
            when {
                res.any { it == false } -> off += d
                res.any { it == null } -> unknown++
                else -> on += d
            }
        }
        val used = rows.filter { it.kind == "num" }.map { it.key }.toSet()
        val cmp = ArrayList<Cmp>()
        val hidden = ArrayList<Triple<String, Int, Int>>()
        if (rows.isNotEmpty()) for (n in ReadNums.all) {
            if (n.key in used) continue
            val a = on.mapNotNull { t.v(it, n.key) }
            val b = off.mapNotNull { t.v(it, n.key) }
            if (a.isEmpty() && b.isEmpty()) continue
            if (a.size < MIN_FIND || b.size < MIN_FIND) { hidden += Triple(n.key, a.size, b.size); continue }
            val sd = max(Stats.norm(a + b, 1)!!.sd, n.step / 2)
            cmp += Cmp(n.key, a.average(), b.average(), a.size, b.size, sd)
        }
        return Found(on.sortedDescending(), off.size, unknown, tagged, cmp.sortedByDescending { abs(it.effect) }, hidden)
    }

    /** A filter row's default value: the number's middle value rounded to its step. */
    fun defaultValue(t: DayTable, key: String): Double {
        val u = ReadNums.byKey[key]?.step ?: 1.0
        val m = Stats.median(t.dates.mapNotNull { t.v(it, key) }) ?: return 0.0
        return round(m, u)
    }

    // ------------------------------------------------------------ V2 any two numbers

    /** Ranks 1..n, ties sharing their average rank. */
    fun ranks(v: List<Double>): DoubleArray {
        val idx = v.indices.sortedBy { v[it] }
        val r = DoubleArray(v.size)
        var i = 0
        while (i < idx.size) {
            var j = i
            while (j + 1 < idx.size && v[idx[j + 1]] == v[idx[i]]) j++
            val avg = (i + j) / 2.0 + 1
            for (k in i..j) r[idx[k]] = avg
            i = j + 1
        }
        return r
    }

    /** Spearman's rank correlation (Pearson on the ranks); null under 3 pairs or when one side never changes. */
    fun spearman(a: List<Double>, b: List<Double>): Double? {
        if (a.size != b.size || a.size < 3) return null
        val ra = ranks(a)
        val rb = ranks(b)
        val ma = ra.average()
        val mb = rb.average()
        var sab = 0.0
        var saa = 0.0
        var sbb = 0.0
        for (i in ra.indices) { sab += (ra[i] - ma) * (rb[i] - mb); saa += (ra[i] - ma) * (ra[i] - ma); sbb += (rb[i] - mb) * (rb[i] - mb) }
        if (saa < 1e-12 || sbb < 1e-12) return null
        return sab / sqrt(saa * sbb)
    }

    /** Two-sided p of a rank correlation [r] over [n] pairs (the t approximation, n - 2 degrees of freedom). */
    fun rhoP(r: Double, n: Int): Double {
        if (n < 3) return 1.0
        if (abs(r) >= 1 - 1e-12) return 0.0
        val t = r * sqrt((n - 2) / (1 - r * r))
        return Chance.tTwoSided(t, (n - 2).toDouble())
    }

    /** One lag: the second number [lag] days after the first. */
    data class LagFit(val lag: Int, val rho: Double?, val n: Int, val p: Double?, val pass: Boolean)

    /** [pairs] per lag: (the first number's day, x, y). [best]: the passing lag with the strongest link. */
    data class Two(val x: String, val y: String, val fits: List<LagFit>, val best: LagFit?, val pairs: Map<Int, List<Triple<LocalDate, Double, Double>>>) {
        val most: Int get() = fits.maxOfOrNull { it.n } ?: 0
        val tested: Int get() = fits.count { it.rho != null }
    }

    /** The day pairs of [x] and [y] at [lag]: neither day tagged. */
    fun pairs(t: DayTable, x: String, y: String, lag: Int): List<Triple<LocalDate, Double, Double>> = t.dates.mapNotNull { d ->
        val d2 = d.plusDays(lag.toLong())
        if (t.tagged(d) || t.tagged(d2)) return@mapNotNull null
        val a = t.v(d, x) ?: return@mapNotNull null
        val b = t.v(d2, y) ?: return@mapNotNull null
        Triple(d, a, b)
    }

    /**
     * V2: Spearman's rank correlation of [x] on a day with [y] the same day, the next day and two days later; a lag is
     * worked out only from [MIN_PAIRS] pairs; the p values of the lags worked out go through Benjamini-Hochberg at 1
     * false find in 10 (Chance.bh); the best lag = the strongest that passes.
     */
    fun two(t: DayTable, x: String, y: String): Two {
        val pairs = (0..2).associateWith { pairs(t, x, y, it) }
        val raw = (0..2).map { lag ->
            val ps = pairs.getValue(lag)
            val rho = if (ps.size >= MIN_PAIRS) spearman(ps.map { it.second }, ps.map { it.third }) else null
            Triple(lag, rho, ps.size)
        }
        val tested = raw.filter { it.second != null }
        val p = tested.map { rhoP(it.second!!, it.third) }
        val ok = Chance.bh(p, Chance.Q)
        val fits = raw.map { (lag, rho, n) ->
            val k = tested.indexOfFirst { it.first == lag }
            LagFit(lag, rho, n, if (k >= 0) p[k] else null, k >= 0 && ok[k])
        }
        val best = fits.filter { it.pass }.maxByOrNull { abs(it.rho!!) }
        return Two(x, y, fits, best, pairs)
    }

    /**
     * 5.2 V2: the ringed dot at one lag. [today] = the pair whose second number is today's (at the same day: both of today's
     * numbers); else the newest pair, with [why] today has no dot.
     */
    data class Ring(val date: LocalDate, val x: Double, val y: Double, val today: Boolean, val why: String?)

    /** 5.2 V2: today's dot when today has both numbers at [lag] (the second number on today), else the newest pair and why not today. */
    fun ring(t: DayTable, x: String, y: String, lag: Int, pts: List<Triple<LocalDate, Double, Double>>): Ring? {
        val d0 = t.today.minusDays(lag.toLong())
        pts.firstOrNull { it.first == d0 }?.let { return Ring(it.first, it.second, it.third, true, null) }
        val newest = pts.maxByOrNull { it.first } ?: return null
        return Ring(newest.first, newest.second, newest.third, false, whyNoToday(t, x, y, lag))
    }

    /** Why today has no dot (words after "today has no dot: "): tagged, a number still adding up today, or a number not in. */
    fun whyNoToday(t: DayTable, x: String, y: String, lag: Int): String {
        val d0 = t.today.minusDays(lag.toLong())
        fun day(d: LocalDate) = when (ChronoUnit.DAYS.between(d, t.today)) { 0L -> "today"; 1L -> "yesterday"; else -> "2 days ago" }
        val xn = ReadNums.byKey[x]?.lower ?: x
        val yn = ReadNums.byKey[y]?.lower ?: y
        return when {
            t.tagged(t.today) -> "today is tagged, so it is left out"
            t.tagged(d0) -> "${day(d0)} is tagged, so it is left out"
            lag == 0 && ReadNums.byKey[x]?.partial == true -> "$xn not complete until today ends"
            ReadNums.byKey[y]?.partial == true -> "$yn not complete until today ends"
            t.v(d0, x) == null -> "no $xn ${day(d0)}"
            else -> "no $yn today yet"
        }
    }

    /** "none", "weak", "medium", "strong" by the rank correlation's size. */
    fun strength(rho: Double): String = when {
        abs(rho) < 0.1 -> "none"
        abs(rho) < 0.3 -> "weak"
        abs(rho) < 0.5 -> "medium"
        else -> "strong"
    }

    fun lagWords(lag: Int): String = when (lag) {
        0 -> "the same day"
        1 -> "the next day"
        else -> "two days later"
    }

    /** "On days with more steps, your deep sleep the next day was higher: a medium link over 62 days." */
    fun twoLine(w: Two, f: LagFit): String {
        val rho = f.rho ?: return ""
        val yName = ReadNums.byKey[w.y]?.lower ?: w.y
        val clock = ReadNums.byKey[w.y]?.clock == true
        val way = if (rho > 0) (if (clock) "later" else "higher") else (if (clock) "earlier" else "lower")
        val s = strength(rho)
        return if (s == "none") "Your ${ReadNums.more(w.x).removePrefix("a ").removePrefix("more ")} and your $yName ${lagWords(f.lag)} hardly moved together over ${f.n} days."
        else "On days with ${ReadNums.more(w.x)}, your $yName ${lagWords(f.lag)} was $way: a $s link over ${f.n} days."
    }

    // ------------------------------------------------------------ screen minutes by day

    /** Screen-on minutes per full day from [spans] (from, to in ms) for the days from the first that starts at or after [from] to the day before [today]. */
    fun screenByDay(spans: List<Pair<Long, Long>>, zone: ZoneId, from: Long, today: LocalDate): Map<LocalDate, Int> {
        val out = java.util.TreeMap<LocalDate, Int>()
        var d = Instant.ofEpochMilli(from).atZone(zone).toLocalDate()
        if (d.atStartOfDay(zone).toInstant().toEpochMilli() < from) d = d.plusDays(1)
        while (d.isBefore(today)) {
            val s = d.atStartOfDay(zone).toInstant().toEpochMilli()
            val e = d.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val ms = spans.sumOf { (a, b) -> max(0L, min(b, e) - max(a, s)) }
            out[d] = (ms / 60_000L).toInt()
            d = d.plusDays(1)
        }
        return out
    }
}

// ---------------------------------------------------------------- the files

/** The part's three small files: marks (date,label), the last filter (one row a line) and screen minutes (date,minutes). */
object ReadStore {
    /** A mark's words: no commas or line breaks, 40 characters at most. */
    fun clean(label: String): String = label.replace(Regex("[,;\\r\\n\\t]+"), " ").replace(Regex(" +"), " ").trim().take(40)

    fun marks(text: String): List<Mark> = text.lineSequence().mapNotNull { l ->
        val c = l.indexOf(',')
        if (c <= 0) return@mapNotNull null
        val d = try { LocalDate.parse(l.substring(0, c).trim()) } catch (_: Exception) { return@mapNotNull null }
        val label = clean(l.substring(c + 1))
        if (label.isEmpty()) null else Mark(d, label)
    }.toList()

    fun marksText(m: List<Mark>): String = m.sortedBy { it.date }.joinToString("") { "${it.date},${clean(it.label)}\n" }

    fun rows(text: String): List<FRow> = text.lineSequence().mapNotNull { l ->
        val p = l.trim().split(';')
        when (p[0]) {
            "weekday", "weekend" -> FRow(p[0])
            "tag" -> p.getOrNull(1)?.takeIf { DayTag.of(it) != null }?.let { FRow("tag", it) }
            "num" -> {
                val key = p.getOrNull(1)?.takeIf { it in ReadNums.byKey } ?: return@mapNotNull null
                val op = Op.entries.firstOrNull { it.name == p.getOrNull(2) } ?: return@mapNotNull null
                val a = p.getOrNull(3)?.toDoubleOrNull() ?: return@mapNotNull null
                FRow("num", key, op, a, p.getOrNull(4)?.toDoubleOrNull() ?: a)
            }
            else -> null
        }
    }.toList()

    fun rowsText(r: List<FRow>): String = r.joinToString("") { row ->
        when (row.kind) {
            "num" -> "num;${row.key};${row.op.name};${row.a};${row.b}\n"
            "tag" -> "tag;${row.key}\n"
            else -> "${row.kind}\n"
        }
    }

    fun screen(text: String): Map<LocalDate, Int> {
        val out = java.util.TreeMap<LocalDate, Int>()
        for (l in text.lineSequence()) {
            val p = l.split(',')
            if (p.size < 2) continue
            val d = try { LocalDate.parse(p[0].trim()) } catch (_: Exception) { continue }
            p[1].trim().toIntOrNull()?.takeIf { it in 0..1440 }?.let { out[d] = it }
        }
        return out
    }

    fun screenText(m: Map<LocalDate, Int>): String = m.toSortedMap().entries.joinToString("") { "${it.key},${it.value}\n" }
}

// ---------------------------------------------------------------- the part

/** What the reading tools draw (OutUi.read). [days]: every kept day line (empty = the screens use the last 370 days). */
data class ReadUi(
    val ready: Boolean = false,
    val days: List<DayRec> = emptyList(),
    val marks: List<Mark> = emptyList(),
    val rows: List<FRow> = emptyList(),
    /** Meal taps, food entries and last-bite marks from Eating and fasting (ms). */
    val bites: List<Long> = emptyList(),
    /** Screen-on minutes per full day, kept by this part while Usage access is on. */
    val screen: Map<LocalDate, Int> = emptyMap(),
)

sealed interface ReadCmd {
    data class AddMark(val m: Mark) : ReadCmd
    data class RemoveMark(val m: Mark) : ReadCmd
    data class SetRows(val rows: List<FRow>) : ReadCmd
    /** Delete all data (Settings > Band and data) removed filesDir/read: drop this part's live state too. */
    data object Cleared : ReadCmd
}

object ReadText {
    /** One privacy paragraph (empty = nothing kept). */
    const val PRIVACY = "Reading tools (4.7): the changes you mark (a date and your own words), the last Find days filter and, while " +
        "Usage access is on, each day's screen-on minutes (a number a day, never which apps) are kept on this phone in three " +
        "small files until you remove them or use Delete all history. Before and after, Sweet spots, Find days and Any two numbers " +
        "are worked out on this phone; nothing is sent."
    val CARDS: Map<String, Src> = mapOf(
        "Before and after" to Src.WORKED, "Sweet spots" to Src.WORKED, "Find days" to Src.WORKED, "Any two numbers" to Src.WORKED,
    )
    val NO_SUM: Map<String, String> = mapOf(
        "Before and after" to "a list of changes; each change's sum is on its screen",
        "Sweet spots" to "averages per step, each with its days on its screen",
        "Find days" to "a filter you build; the averages it shows have their days named",
        "Any two numbers" to "a link in words; its days and lags are on its screen",
    )
    val FEATURES: Map<String, String> = mapOf(
        "A change you mark in your life" to "a before-and-after view (each number has its own sheet)",
        "Which amount of one thing went with" to "a view of averages by group (each number has its own sheet)",
        "Your bedtimes in half-hour steps" to "a view of averages by bedtime (each number has its own sheet)",
        "Days that match the rows you build" to "a filter you build",
        "Two numbers you pick, a dot per day" to "a view of how two numbers move together (each number has its own sheet)",
    )
    val NUMS: List<Num> = emptyList()
}

object ReadPart : OutPart {
    private var dir: File? = null
    private var app: Context? = null
    @Volatile private var busy = false
    @Volatile private var again = false
    private var lastIns: Any? = null
    private var lastCheck = 0L
    private var lastSlow = 0L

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
        this.app = app
        dir = File(app.filesDir, "read")
        val marks = ReadStore.marks(read("changes.csv"))
        val rows = ReadStore.rows(read("filter.txt"))
        val screen = ReadStore.screen(read("screen.csv"))
        Out.set { it.copy(read = it.read.copy(ready = true, marks = marks, rows = rows, screen = screen)) }
        lastSlow = System.currentTimeMillis()
        refresh(true)
    }

    /** At most once a minute: the day lines again when the insights changed; bites and screen minutes every 30 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastCheck < 60_000L) return
        lastCheck = now
        val slow = now - lastSlow >= 30 * 60_000L
        if (s.ins !== lastIns || slow) {
            lastIns = s.ins
            if (slow) lastSlow = now
            refresh(slow)
        }
    }

    /** Reads the kept day lines (and, when [slow], the meal taps and the screen minutes) off the main thread. */
    private fun refresh(slow: Boolean) {
        val a = app ?: return
        if (busy) { again = true; return }
        busy = true
        val t = Thread {
            try {
                do {
                    again = false
                    val days = ReadDroid.days()
                    val bites = if (slow) ReadDroid.bites() else null
                    val fresh = if (slow) ReadDroid.screenDays(a) else null
                    var merged: Map<LocalDate, Int>? = null
                    if (fresh != null && fresh.isNotEmpty()) {
                        merged = java.util.TreeMap(Out.state.read.screen).also { it.putAll(fresh) }
                        write("screen.csv", ReadStore.screenText(merged))
                    }
                    Out.set { st ->
                        var r = st.read
                        if (days != null) r = r.copy(days = days)
                        if (bites != null) r = r.copy(bites = bites)
                        if (merged != null) r = r.copy(screen = merged)
                        st.copy(read = r)
                    }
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
        if (c !is OutCmd.Read) return
        when (val r = c.c) {
            is ReadCmd.AddMark -> {
                val m = Mark(r.m.date, ReadStore.clean(r.m.label))
                if (m.label.isEmpty()) return
                val list = (Out.state.read.marks.filter { it != m } + m).sortedBy { it.date }
                Out.set { it.copy(read = it.read.copy(marks = list)) }
                write("changes.csv", ReadStore.marksText(list))
            }
            is ReadCmd.RemoveMark -> {
                val list = Out.state.read.marks.filter { it != r.m }
                Out.set { it.copy(read = it.read.copy(marks = list)) }
                write("changes.csv", ReadStore.marksText(list))
            }
            is ReadCmd.SetRows -> {
                Out.set { it.copy(read = it.read.copy(rows = r.rows)) }
                write("filter.txt", ReadStore.rowsText(r.rows))
            }
            ReadCmd.Cleared -> {
                Out.set { it.copy(read = ReadUi(true)) }
                refresh(false)
            }
        }
    }
}
