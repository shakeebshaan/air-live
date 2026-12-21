package app.small.airlive

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.14b fork D: patterns from your history, on the outside hub ([Out]).
 * - X17 pattern cards: a fixed list of comparisons (each weekday and part of the day against the other days, for steps, zone
 *   2+ minutes, stress minutes, sleep and resting heart rate), each tested with Welch's t and the Benjamini-Hochberg
 *   correction ([Chance], the 4.6 N11 chance-link guard); the effect size in plain words and the days behind it.
 * - X18 weekday by hour map: 7 x 24 cells for each number, the median of each cell over the weeks, with the days per cell.
 * - X19 best-day recipe: your best 10 % of days (by a number you pick) against the rest on a fixed list of features.
 * - X20 slump finder: runs of 3 or more days under the X10-X16 usual ([Usual8]), what came before and what ended them.
 * - X21 seasons: month-of-year medians across years and the days you tagged, once there is more than a year of history;
 *   since 5.2 B7 also the public holidays of the phone's holiday calendar (READ_CALENDAR, already declared for T2 / T3).
 * Fixed, written-out statistics only (medians, means, percentiles, Welch's t, Benjamini-Hochberg), no models. Pure logic here
 * (JVM tests, PatternsTest); the screens in ClearPatterns.kt. The part reads the kept day lines, the back-dated scores and 26
 * weeks of the band's minutes on one background thread, at most once a minute and only when the day, the tags, the notes or the
 * zones changed (or every 6 hours). It keeps no file of its own.
 */

// ---------------------------------------------------------------- one day's hours (from its minutes)

/**
 * One day's hours from the band's minutes (minute index / 60 from local midnight, so a clock-change day is an hour off).
 * [steps]: steps in the hour; [worn]: minutes with a heart reading; [hrSum]: the sum of those readings; [sleep]: minutes inside
 * one of the band's sleep records (null = no night known around the day); [stress]: F7 stress minutes (null = no resting heart
 * rate that day); [zone]: minutes at zone 2 or above (null = no heart zones set).
 */
class PatHours(
    val date: LocalDate,
    val steps: IntArray,
    val worn: IntArray,
    val hrSum: IntArray,
    val sleep: IntArray?,
    val stress: IntArray?,
    val zone: IntArray?,
)

/** X18's numbers: what one cell of the map holds. */
enum class HourNum(val id: String, val title: String, val unit: String) {
    STEPS("steps", "Steps", "steps in the hour"),
    HEART("heart", "Heart rate", "bpm"),
    WORN("worn", "Time worn", "min in the hour"),
    SLEEP("sleep", "Sleep", "min in the hour"),
    STRESS("stress", "Stress minutes", "min in the hour"),
    ZONE("zone", "Zone 2+ minutes", "min in the hour"),
}

/**
 * X18: one number's week by hour. [med][weekday 0 = Monday][hour] = the median over the days with a reading in that cell (null
 * under [Patterns.MIN_CELL] days); [n] = the days per cell; [days] = days that added anything; [from]..[to] = the oldest and
 * newest of them.
 */
data class HourMap(
    val num: HourNum, val med: List<List<Double?>>, val n: List<List<Int>>, val days: Int, val from: LocalDate?, val to: LocalDate?,
) {
    /** The highest cell shown: weekday (0 = Monday), hour, its median. */
    val top: Triple<Int, Int, Double>?
        get() {
            var best: Triple<Int, Int, Double>? = null
            for (w in 0 until 7) for (h in 0 until 24) {
                val v = med[w][h] ?: continue
                if (best == null || v > best.third) best = Triple(w, h, v)
            }
            return best
        }

    /** Cells with a median shown. */
    val shown: Int get() = med.sumOf { r -> r.count { it != null } }
}

// ---------------------------------------------------------------- X17 pattern cards

/** X17's numbers: [parts] = it is compared by part of the day (from the minutes); else by whole day (from the day lines). */
enum class PatNum(val id: String, val parts: Boolean) {
    STEPS("steps", true), ZONE("zone", true), STRESS("stress", true), SLEEP("sleep", false), REST("rest", false),
}

/** A part of the day, hours [from] until [to]; id 3 = the whole day. */
data class DayPart(val id: Int, val word: String, val from: Int, val to: Int)

/**
 * X17: one comparison. [mean] over [n] of the weekday's days (or parts), [restMean] over [restN] other days; [p] = Welch's
 * two-sided p; [d] = the difference in pooled standard deviations (the effect size); [pass] = passed the chance check; [big] =
 * as large as [Patterns.bigEnough] asks.
 */
data class Pattern(
    val num: PatNum, val weekday: DayOfWeek, val part: Int, val mean: Double, val restMean: Double, val n: Int, val restN: Int,
    val p: Double, val d: Double, val pass: Boolean = false, val big: Boolean = false,
) {
    val diff: Double get() = mean - restMean
}

/**
 * X17's answer: [tested] comparisons with enough days, [shown] = passed the chance check and large enough (largest effect
 * first), [small] = passed but too small to matter; [days] = days with any value in the window [from]..[to]; [missing] = the
 * numbers that could not be compared and why.
 */
data class PatternFind(
    val tested: Int, val shown: List<Pattern>, val small: Int, val days: Int, val from: LocalDate, val to: LocalDate,
    val missing: List<String> = emptyList(),
)

// ---------------------------------------------------------------- X19 best-day recipe

/** X19: what "best" is measured by. [up] = higher is better. */
enum class BestNum(val id: String, val title: String, val up: Boolean) {
    READINESS("readiness", "Readiness", true),
    STEPS("steps", "Steps", true),
    SLEEP_SCORE("sleepScore", "Sleep score", true),
    HRV("hrv", "Heart rate variability", true),
    REST("rest", "Resting heart rate", false),
}

/** How a feature's value reads: a duration in minutes, a bedtime (minutes from noon), a count, minutes, or a yes / no share. */
enum class FeatKind { DUR, CLOCK, COUNT, MIN, SHARE }

/**
 * X19: one feature, best days against the rest. Values: [best] and [rest] are medians (SHARE: the share of days that had it,
 * 0..1, with [hitsBest] of [nBest] and [hitsRest] of [nRest]); [p] = Welch's p (null = too few to test); [pass] = passed the
 * chance check.
 */
data class RecipeRow(
    val id: String, val name: String, val kind: FeatKind, val best: Double?, val rest: Double?, val nBest: Int, val nRest: Int,
    val hitsBest: Int = 0, val hitsRest: Int = 0, val p: Double? = null, val pass: Boolean = false,
)

/**
 * X19's answer for one number: [days] with a value in the window [from]..[to], [nBest] best days (the top 10 %), [cut] the
 * value the best days reach, [rows] each feature, [left] the features left out and why.
 */
data class Recipe(
    val num: BestNum, val days: Int, val nBest: Int, val cut: Double?, val rows: List<RecipeRow>, val left: List<String>,
    val from: LocalDate, val to: LocalDate,
) {
    val thin: Boolean get() = nBest < Patterns.MIN_BEST
}

// ---------------------------------------------------------------- X20 slump finder

/** X20: the numbers a slump is read on (all higher = better, so "below your usual" is the worse side). */
enum class SlumpNum(val id: String, val title: String) {
    STEPS("steps", "Steps"), SLEEP("sleep", "Sleep"), HRV("hrv", "Heart rate variability"), READINESS("readiness", "Readiness"),
}

/** X20: one day around a run: its value and usual, the night before it (minutes asleep), its tag and its first note. */
data class SlumpDay(val date: LocalDate, val value: Double?, val usual: Double?, val sleep: Int?, val tag: String?, val note: String?)

/**
 * X20: one run of [below] days under the usual from [from] to [to] ([skipped] days with no value or a thin usual inside it,
 * neither breaking nor extending it); [pct] = the median of how far under the usual each day was (percent); [before] = the 3
 * days before it; [end] = the day it ended (null when it ran into 3 days with no reading, or [open] = it is still going).
 */
data class Slump(
    val from: LocalDate, val to: LocalDate, val below: Int, val skipped: Int, val pct: Double, val before: List<SlumpDay>,
    val end: SlumpDay?, val open: Boolean,
)

/**
 * X20: one fixed count across the runs: [runs] of [of] runs had it; [base] = the share of your other days that had it
 * ([baseN] days); [p] = Welch's p of the two (null = too few runs); [pass] = passed the chance check.
 */
data class SlumpCount(val id: String, val words: String, val runs: Int, val of: Int, val base: Double?, val baseN: Int, val p: Double?, val pass: Boolean)

/** X20's answer for one number: the runs (newest first), the counts, the days checked against a usual and those skipped. */
data class Slumps(
    val num: SlumpNum, val runs: List<Slump>, val counts: List<SlumpCount>, val checked: Int, val skipped: Int,
    val from: LocalDate, val to: LocalDate,
)

// ---------------------------------------------------------------- X21 seasons

enum class SeasonNum(val id: String, val title: String) {
    STEPS("steps", "Steps"), SLEEP("sleep", "Sleep"), REST("rest", "Resting heart rate"), HRV("hrv", "Heart rate variability"),
}

/** X21: one month of the year across years: median, days, years, means of it and of the rest, the chance check. */
data class MonthRow(
    val month: Int, val median: Double?, val n: Int, val years: Int, val mean: Double?, val restMean: Double?,
    val p: Double?, val pass: Boolean, val big: Boolean,
)

/** X21: the days you tagged [tag] against your untagged days. */
data class TagRow(
    val tag: DayTag, val n: Int, val median: Double?, val restMedian: Double?, val mean: Double?, val restMean: Double?,
    val p: Double?, val pass: Boolean, val big: Boolean,
)

/**
 * X21 (5.2 B7): your public holidays against your other days since the first holiday the calendar holds ([from]): [n]
 * holidays with a value (days tagged sick, injured or band off left out), [restN] untagged other days.
 */
data class HolidayRow(
    val n: Int, val median: Double?, val restMedian: Double?, val mean: Double?, val restMean: Double?, val restN: Int,
    val p: Double?, val pass: Boolean, val big: Boolean, val from: LocalDate,
)

/**
 * X21's answer for one number: [days] with a value, [span] calendar days from the first to yesterday; [holiday] = the
 * public holidays row (null = no holiday calendar read, or it holds no day of your history).
 */
data class Seasons(
    val num: SeasonNum, val days: Int, val span: Int, val first: LocalDate?, val months: List<MonthRow>, val tags: List<TagRow>,
    val holiday: HolidayRow? = null,
) {
    val enough: Boolean get() = span >= Patterns.SEASON_DAYS
}

/** X21 (5.2 B7): calendar access off, no holiday calendar on the phone, or read. */
enum class HolState { NO_ACCESS, NONE, READ }

/** X21 (5.2 B7): what the phone's holiday calendars gave: the public holidays in your history and the calendars' names. */
data class Holidays(val state: HolState = HolState.NO_ACCESS, val days: Set<LocalDate> = emptySet(), val calendars: List<String> = emptyList())

/** X21 (5.2 B7): which calendars are holiday calendars and which of their days count (pure; HolidayRead reads them). */
object HolidayCal {
    /** One event of a holiday calendar: start and end (ms), all day or not, its description (the kind of holiday). */
    data class Ev(val begin: Long, val end: Long, val allDay: Boolean, val desc: String?)

    /** Google's public holiday calendars (owner "en.indian#holiday@group.v.calendar.google.com"), or one named for holidays. */
    fun isHoliday(name: String?, owner: String?, account: String?): Boolean {
        if (listOfNotNull(owner, account).any { it.lowercase().contains("#holiday@group.v.calendar.google.com") }) return true
        return name != null && Regex("\\bholidays?\\b").containsMatchIn(name.lowercase())
    }

    /** Observances and restricted (optional) holidays are left out: Google writes the kind in each event's description. */
    fun kept(desc: String?): Boolean {
        val d = desc?.lowercase() ?: return true
        return !d.contains("observance") && !d.contains("restricted holiday")
    }

    /** The kept events' days in [from]..[to]: an all-day event's UTC dates (its end is the next day), a timed one's start date. */
    fun days(evs: List<Ev>, from: LocalDate, to: LocalDate, zone: ZoneId): Set<LocalDate> {
        val out = java.util.TreeSet<LocalDate>()
        for (e in evs) {
            if (!kept(e.desc)) continue
            if (e.allDay) {
                var d = java.time.Instant.ofEpochMilli(e.begin).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                val end = java.time.Instant.ofEpochMilli(e.end).atZone(java.time.ZoneOffset.UTC).toLocalDate()
                do {
                    if (!d.isBefore(from) && !d.isAfter(to)) out += d
                    d = d.plusDays(1)
                } while (d.isBefore(end))
            } else {
                val d = java.time.Instant.ofEpochMilli(e.begin).atZone(zone).toLocalDate()
                if (!d.isBefore(from) && !d.isAfter(to)) out += d
            }
        }
        return out
    }
}

// ---------------------------------------------------------------- inputs

/**
 * Everything the patterns read. [today] = the screens' today (the 4.13 V10 day end); [days] = the kept day lines; [scores] =
 * the back-dated scores; [hours] = the band's minutes of the last [Patterns.DAYS] days by hour; [tags] = W2 day tags (left out
 * of every comparison and usual, read on their own in X20 and X21); [notes] = V7 day notes by day; [kinds] = 4.10 T1 office /
 * home days; [hasZones] = heart zones are set (age and resting heart rate known).
 */
class PatIn(
    val today: LocalDate,
    val days: List<DayRec>,
    val scores: Map<LocalDate, Map<String, Double>> = emptyMap(),
    val hours: List<PatHours> = emptyList(),
    val tags: Map<LocalDate, String> = emptyMap(),
    val notes: Map<LocalDate, List<String>> = emptyMap(),
    val kinds: Map<LocalDate, DayKind> = emptyMap(),
    val zone: ZoneId = ZoneId.systemDefault(),
    val hasZones: Boolean = true,
    val holidays: Holidays = Holidays(),
)

object Patterns {
    /** X17 / X18 read the band's minutes of the last 26 weeks. */
    const val WEEKS = 26
    const val DAYS = WEEKS * 7
    /** X17: days needed on each side of a comparison. */
    const val MIN_N = 8
    /** X18: days a cell needs before its median shows. */
    const val MIN_CELL = 3
    /** An hour counts for steps, stress and zone minutes when the band read heart rate in 30 of its minutes. */
    const val WORN_HOUR = 30
    /** A heart rate hour needs 20 minutes with a reading (as F8's hourly heart rate). */
    const val HR_HOUR = 20
    /** A whole day counts for steps, stress and zone minutes with 10 hours worn. */
    const val WORN_DAY = 600
    /** X19 / X20 read the last 365 days of day lines. */
    const val YEAR = 365
    const val BEST_SHARE = 0.10
    /** X19: best days needed (so 100 days with a value). */
    const val MIN_BEST = 10
    /** X19 / X21: values each side needs before a test. */
    const val MIN_SIDE = 5
    /** X20: a run is 3 or more days under the usual; 3 days in a row with no reading end it. */
    const val RUN = 3
    /** Round 5 C-101: runs a slump's counts need before the chance check tests them (fewer show the counts only). */
    const val TEST_RUNS = 8
    const val GAP = 3
    /** X21: more than a year of history. */
    const val SEASON_DAYS = 366
    const val MIN_MONTH = 10

    val PARTS: List<DayPart> = listOf(
        DayPart(0, "morning", 6, 12), DayPart(1, "afternoon", 12, 18), DayPart(2, "evening", 18, 24), DayPart(3, "day", 0, 24),
    )

    // ------------------------------------------------------------ hours

    /** One day's [PatHours] from its minutes; [sleeps] null = no night known around the day; [rest] = that day's resting heart rate. */
    fun hoursOf(m: Minutes, sleeps: List<Sleep>?, rest: Double?, zones: Zones?, zone: ZoneId): PatHours {
        val steps = IntArray(24)
        val worn = IntArray(24)
        val hrSum = IntArray(24)
        val n = min(m.hr.size, m.steps.size)
        val asleep = DayMath.asleepMask(m, zone, sleeps.orEmpty())
        val sl = if (sleeps != null) IntArray(24) else null
        val mask = rest?.let { DayMath.stressMask(m, it, asleep) }
        val st = if (mask != null) IntArray(24) else null
        val zn = if (zones != null) IntArray(24) else null
        for (i in 0 until n) {
            val h = min(23, i / 60)
            steps[h] += m.steps[i].coerceAtLeast(0)
            val v = m.hr[i]
            if (v > 0) {
                worn[h]++
                hrSum[h] += v
                if (zn != null && zones!!.zoneOf(v) >= 2) zn[h]++
            }
            if (sl != null && i < asleep.size && asleep[i]) sl[h]++
            if (st != null && mask != null && i < mask.size && mask[i]) st[h]++
        }
        return PatHours(m.date, steps, worn, hrSum, sl, st, zn)
    }

    /** [hoursOf] with the nights, naps and resting heart rate of the day lines ([by] = day lines by date). */
    fun hoursFor(m: Minutes, by: Map<LocalDate, DayRec>, zones: Zones?, zone: ZoneId): PatHours {
        val d = m.date
        val here = by[d]
        val next = by[d.plusDays(1)]
        val sleeps = if (here?.night != null || next?.night != null) listOfNotNull(here?.night, next?.night) + here?.naps.orEmpty() else null
        return hoursOf(m, sleeps, here?.rest, zones, zone)
    }

    // ------------------------------------------------------------ X18

    /**
     * Round 5 C-116: the one "busiest hour" every page shows (WEEK, Trends, the board tile, Patterns, Explain): X18's steps map,
     * its top cell, and the map with the days behind it. Null while the map is not worked out or no cell has its days.
     */
    fun busiest(u: PatternsUi): Pair<HourMap, Triple<Int, Int, Double>>? =
        u.maps.firstOrNull { it.num == HourNum.STEPS }?.let { m -> m.top?.let { m to it } }

    /** Round 5 C-116: the steps map's hours 08:00 to 21:00 under 60 steps on the median weekday (the old page's quiet hours). */
    fun quietHours(m: HourMap): List<Int> = (8..21).filter { h ->
        val v = (0 until 7).mapNotNull { m.med[it][h] }
        v.isNotEmpty() && v.average() < 60
    }

    /** X18: one cell's value on one day (null = not counted that day). */
    fun cell(h: PatHours, n: HourNum, hour: Int): Double? = when (n) {
        HourNum.STEPS -> if (h.worn[hour] >= WORN_HOUR) h.steps[hour].toDouble() else null
        HourNum.HEART -> if (h.worn[hour] >= HR_HOUR) h.hrSum[hour].toDouble() / h.worn[hour] else null
        HourNum.WORN -> h.worn[hour].toDouble()
        HourNum.SLEEP -> h.sleep?.get(hour)?.toDouble()
        HourNum.STRESS -> if (h.worn[hour] >= WORN_HOUR) h.stress?.get(hour)?.toDouble() else null
        HourNum.ZONE -> if (h.worn[hour] >= WORN_HOUR) h.zone?.get(hour)?.toDouble() else null
    }

    /** X18: the last [DAYS] days before [today] (tagged days left out), each cell's median over the days that count in it. */
    fun hourMap(hours: Collection<PatHours>, n: HourNum, today: LocalDate, skip: Set<LocalDate> = emptySet()): HourMap {
        val cells = Array(7) { Array(24) { ArrayList<Double>() } }
        val from = today.minusDays(DAYS.toLong())
        var used = 0
        var first: LocalDate? = null
        var last: LocalDate? = null
        for (d in hours) {
            if (!d.date.isBefore(today) || d.date.isBefore(from) || d.date in skip) continue
            val w = d.date.dayOfWeek.value - 1
            var any = false
            for (h in 0 until 24) {
                val v = cell(d, n, h) ?: continue
                cells[w][h] += v
                any = true
            }
            if (any) {
                used++
                if (first == null || d.date.isBefore(first)) first = d.date
                if (last == null || d.date.isAfter(last)) last = d.date
            }
        }
        val med = cells.map { row -> row.map { l -> if (l.size >= MIN_CELL) Stats.median(l) else null } }
        val nn = cells.map { row -> row.map { it.size } }
        return HourMap(n, med, nn, used, first, last)
    }

    // ------------------------------------------------------------ X17

    /** A part's total of [num] on one day, or null when the band was worn too little in it (or the number is not known that day). */
    fun partValue(h: PatHours, num: PatNum, part: DayPart): Double? {
        val arr = when (num) {
            PatNum.STEPS -> h.steps
            PatNum.ZONE -> h.zone
            PatNum.STRESS -> h.stress
            else -> null
        } ?: return null
        var worn = 0
        var sum = 0
        for (x in part.from until part.to) { worn += h.worn[x]; sum += arr[x] }
        val need = if (part.from == 0 && part.to == 24) WORN_DAY else (part.to - part.from) * WORN_HOUR
        return if (worn >= need) sum.toDouble() else null
    }

    /**
     * X17's whole-day numbers by day: sleep keyed to the evening it began (the night that ended the next morning, minutes
     * asleep), resting heart rate by its day.
     */
    fun dayValues(num: PatNum, by: Map<LocalDate, DayRec>, from: LocalDate, to: LocalDate, skip: Set<LocalDate>): Map<LocalDate, Double> {
        val out = LinkedHashMap<LocalDate, Double>()
        var d = from
        while (!d.isAfter(to)) {
            if (d !in skip) {
                val v = when (num) {
                    PatNum.SLEEP -> by[d.plusDays(1)]?.night?.asleep?.toDouble()
                    PatNum.REST -> by[d]?.rest
                    else -> null
                }
                if (v != null && !v.isNaN()) out[d] = v
            }
            d = d.plusDays(1)
        }
        return out
    }

    /** The difference of the means in pooled standard deviations (Cohen's d); 0 when neither side varies. */
    fun effect(a: List<Double>, b: List<Double>): Double {
        if (a.size < 2 || b.size < 2) return 0.0
        val ma = a.average()
        val mb = b.average()
        val va = a.sumOf { (it - ma) * (it - ma) } / (a.size - 1)
        val vb = b.sumOf { (it - mb) * (it - mb) } / (b.size - 1)
        val sp = sqrt(((a.size - 1) * va + (b.size - 1) * vb) / (a.size + b.size - 2))
        return if (sp < 1e-9) 0.0 else (ma - mb) / sp
    }

    /** Cohen's conventional words for an effect size. */
    fun sizeWords(d: Double): String = when {
        abs(d) < 0.2 -> "a very small difference"
        abs(d) < 0.5 -> "a small difference"
        abs(d) < 0.8 -> "a medium difference"
        else -> "a large difference"
    }

    /** Large enough to matter: steps 10 % and 200 steps, zone and stress minutes 10 % and 3 min, sleep 15 min, resting heart rate 1 bpm. */
    fun bigEnough(num: PatNum, diff: Double, base: Double): Boolean {
        val dd = abs(diff)
        return when (num) {
            PatNum.STEPS -> dd >= 200 && dd >= 0.10 * abs(base)
            PatNum.ZONE, PatNum.STRESS -> dd >= 3 && dd >= 0.10 * abs(base)
            PatNum.SLEEP -> dd >= 15
            PatNum.REST -> dd >= 1.0
        }
    }

    /** X17: every comparison of the fixed list over the last [DAYS] days, the chance check over all of them. */
    fun find(i: PatIn): PatternFind {
        val from = i.today.minusDays(DAYS.toLong())
        val to = i.today.minusDays(1)
        val skip = i.tags.keys
        val by = i.days.associateBy { it.date }
        val hours = i.hours.filter { !it.date.isBefore(from) && !it.date.isAfter(to) && it.date !in skip }
        val tested = ArrayList<Pattern>()
        val dates = HashSet<LocalDate>()
        val missing = ArrayList<String>()
        for (num in PatNum.entries) {
            val parts = if (num.parts) PARTS else listOf(PARTS[3])
            var had = false
            for (part in parts) {
                val vals: Map<LocalDate, Double> = if (num.parts) {
                    val m = LinkedHashMap<LocalDate, Double>()
                    for (h in hours) partValue(h, num, part)?.let { m[h.date] = it }
                    m
                } else dayValues(num, by, from, to, skip)
                if (vals.isEmpty()) continue
                had = true
                dates += vals.keys
                for (wd in DayOfWeek.entries) {
                    val a = ArrayList<Double>()
                    val b = ArrayList<Double>()
                    for ((d, v) in vals) if (d.dayOfWeek == wd) a += v else b += v
                    if (a.size < MIN_N || b.size < MIN_N) continue
                    tested += Pattern(num, wd, part.id, a.average(), b.average(), a.size, b.size, Chance.welchP(a, b), effect(a, b))
                }
            }
            if (!had) missing += when (num) {
                PatNum.ZONE -> if (!i.hasZones) "zone 2+ minutes: set your age and resting heart rate for heart zones" else "zone 2+ minutes: no band minutes with 10 hours worn"
                PatNum.STRESS -> "stress minutes: needs the band's resting heart rate and its minutes"
                PatNum.STEPS -> "steps by part of the day: no band minutes with enough wear"
                PatNum.SLEEP -> "sleep: no nights from the band"
                PatNum.REST -> "resting heart rate: none from the band"
            }
        }
        val pass = Chance.bh(tested.map { it.p })
        val marked = tested.mapIndexed { k, p -> p.copy(pass = pass[k], big = bigEnough(p.num, p.diff, p.restMean)) }
        val shown = marked.filter { it.pass && it.big }.sortedWith(compareByDescending<Pattern> { abs(it.d) }.thenBy { it.p })
        return PatternFind(tested.size, shown, marked.count { it.pass && !it.big }, dates.size, from, to, missing)
    }

    fun dayName(wd: DayOfWeek): String = wd.getDisplayName(TextStyle.FULL, Locale.UK)

    private fun hourWord(h: Int): String = if (h >= 24) "24:00" else Fmt.clock(h * 60)

    /** "Wednesday afternoons (12:00–18:00)", "On Wednesdays", "Friday nights". */
    fun whenWords(p: Pattern): String = when {
        p.num == PatNum.SLEEP -> "${dayName(p.weekday)} nights"
        p.part == 3 -> "On ${dayName(p.weekday)}s"
        else -> PARTS[p.part].let { pt -> "${dayName(p.weekday)} ${pt.word}s (${hourWord(pt.from)}–${hourWord(pt.to)})" }
    }

    /** "24 Wednesdays", "22 Friday nights". */
    fun daysWords(p: Pattern): String = "${p.n} ${dayName(p.weekday)}${if (p.num == PatNum.SLEEP) " night" else ""}${if (p.n == 1) "" else "s"}"

    /** A share only when the other days hold enough to share (300 steps, 5 minutes); else the plain difference. */
    private fun pctOk(num: PatNum, base: Double): Boolean = when (num) {
        PatNum.STEPS -> base >= 300
        PatNum.ZONE, PatNum.STRESS -> base >= 5
        else -> false
    }

    /** X17 in plain words: "Wednesday afternoons (12:00–18:00) you walk 38 % less (24 Wednesdays)." */
    fun sentence(p: Pattern): String {
        val more = p.diff > 0
        val share = if (pctOk(p.num, p.restMean)) Fmt.pct(abs(p.diff) / p.restMean * 100) else null
        val what = when (p.num) {
            PatNum.STEPS -> "you walk ${share ?: (Fmt.count(abs(p.diff)) + " steps")} ${if (more) "more" else "less"}"
            PatNum.ZONE -> "you spend ${share ?: Fmt.dur(abs(p.diff).roundToInt())} ${if (more) "more" else "less"} time in zone 2 or above"
            PatNum.STRESS -> if (share != null) "you have $share ${if (more) "more" else "fewer"} stress minutes"
                else "you have ${Fmt.dur(abs(p.diff).roundToInt())} ${if (more) "more" else "fewer"} stress minutes"
            PatNum.SLEEP -> "you sleep ${Fmt.dur(abs(p.diff).roundToInt())} ${if (more) "longer" else "less"}"
            PatNum.REST -> "your resting heart rate is ${Fmt.num(abs(p.diff), 1)} bpm ${if (more) "higher" else "lower"}"
        }
        return "${whenWords(p)} $what (${daysWords(p)})."
    }

    /** One value of an X17 number with its unit. */
    fun valueWords(num: PatNum, v: Double): String = when (num) {
        PatNum.STEPS -> "${Fmt.count(v)} steps"
        PatNum.ZONE, PatNum.STRESS, PatNum.SLEEP -> Fmt.dur(v.roundToInt())
        PatNum.REST -> "${Fmt.num(v, 1)} bpm"
    }

    /** "On average 3,120 steps against 5,030 on 150 other days · a large difference (0.9 of a usual spread) · p = 0.004". */
    fun detail(p: Pattern): String =
        "On average ${valueWords(p.num, p.mean)} against ${valueWords(p.num, p.restMean)} on ${p.restN} other ${if (p.num == PatNum.SLEEP) "nights" else "days"} · " +
            "${sizeWords(p.d)} (${Fmt.num(abs(p.d), 1)} of a usual spread) · ${Chance.pWords(p.p)}, " +
            if (p.pass) "passed the chance check" else "could be chance"

    // ------------------------------------------------------------ X19

    fun bestValue(num: BestNum, d: LocalDate, by: Map<LocalDate, DayRec>, scores: Map<LocalDate, Map<String, Double>>): Double? = when (num) {
        BestNum.READINESS -> scores[d]?.get("readiness")
        BestNum.SLEEP_SCORE -> scores[d]?.get("sleepScore")
        BestNum.STEPS -> by[d]?.steps?.toDouble()
        BestNum.HRV -> by[d]?.hrv
        BestNum.REST -> by[d]?.rest
    }?.takeIf { !it.isNaN() }

    /** One fixed feature of X19: its value on the best-day candidate [LocalDate]; [leftOut] = the best numbers it is part of. */
    class Feat(val id: String, val name: String, val kind: FeatKind, val leftOut: Set<BestNum>, val of: (LocalDate) -> Double?)

    /** X19's fixed features (place only when office and home days are known). */
    fun features(i: PatIn, by: Map<LocalDate, DayRec>): List<Feat> {
        val out = ArrayList<Feat>()
        out += Feat("sleep", "Sleep the night before", FeatKind.DUR, setOf(BestNum.READINESS, BestNum.SLEEP_SCORE)) { d -> by[d]?.night?.asleep?.toDouble() }
        out += Feat("bed", "Bedtime the night before", FeatKind.CLOCK, setOf(BestNum.SLEEP_SCORE)) { d -> by[d]?.night?.let { Insights.bedMin(it, i.zone).toDouble() } }
        out += Feat("stepsBefore", "Steps the day before", FeatKind.COUNT, emptySet()) { d -> by[d.minusDays(1)]?.steps?.toDouble() }
        out += Feat("stressBefore", "Stress minutes the day before", FeatKind.MIN, emptySet()) { d -> by[d.minusDays(1)]?.stress?.toDouble() }
        out += Feat("weekend", "A Saturday or Sunday", FeatKind.SHARE, emptySet()) { d -> if (d.dayOfWeek.value >= 6) 1.0 else 0.0 }
        if (i.kinds.isNotEmpty()) {
            out += Feat("office", "An office day", FeatKind.SHARE, emptySet()) { d -> i.kinds[d]?.let { if (it == DayKind.OFFICE) 1.0 else 0.0 } }
            out += Feat("home", "A home day", FeatKind.SHARE, emptySet()) { d -> i.kinds[d]?.let { if (it == DayKind.HOME) 1.0 else 0.0 } }
        }
        return out
    }

    /** X19: the top 10 % of the last [YEAR] days by [num] (tagged days left out) against the rest, on each fixed feature. */
    fun recipe(i: PatIn, num: BestNum): Recipe {
        val by = i.days.associateBy { it.date }
        val from = i.today.minusDays(YEAR.toLong())
        val to = i.today.minusDays(1)
        val vals = LinkedHashMap<LocalDate, Double>()
        var d = from
        while (!d.isAfter(to)) {
            if (d !in i.tags) bestValue(num, d, by, i.scores)?.let { vals[d] = it }
            d = d.plusDays(1)
        }
        val k = (vals.size * BEST_SHARE).toInt()
        if (k < MIN_BEST) return Recipe(num, vals.size, k, null, emptyList(), emptyList(), from, to)
        val sorted = vals.entries.sortedWith(compareBy<Map.Entry<LocalDate, Double>> { if (num.up) -it.value else it.value }.thenByDescending { it.key })
        val best = sorted.take(k).map { it.key }.toSet()
        val others = vals.keys.filter { it !in best }
        val cut = sorted[k - 1].value
        val rows = ArrayList<RecipeRow>()
        val left = ArrayList<String>()
        for (f in features(i, by)) {
            if (num in f.leftOut) { left += "${f.name}: left out, it is part of ${num.title.lowercase()} itself"; continue }
            val a = best.mapNotNull(f.of)
            val b = others.mapNotNull(f.of)
            if (a.isEmpty() || b.isEmpty()) { left += "${f.name}: no value on ${if (a.isEmpty()) "the best days" else "the other days"}"; continue }
            val tested = a.size >= MIN_SIDE && b.size >= MIN_SIDE
            rows += if (f.kind == FeatKind.SHARE) {
                val ha = a.count { it >= 0.5 }
                val hb = b.count { it >= 0.5 }
                // round 5 C-101: a yes-no share by Fisher's exact test, never Welch on 0/1 values
                RecipeRow(f.id, f.name, f.kind, ha.toDouble() / a.size, hb.toDouble() / b.size, a.size, b.size, ha, hb, if (tested) Chance.fisherP(ha, a.size, hb, b.size) else null)
            } else RecipeRow(f.id, f.name, f.kind, Stats.median(a), Stats.median(b), a.size, b.size, p = if (tested) Chance.welchP(a, b) else null)
        }
        if (i.kinds.isEmpty()) left += "Place: needs WORKOUTS > Trails to tell office and home days apart" // round 5 C-125: a REDLINE place
        val idx = rows.indices.filter { rows[it].p != null }
        val pass = Chance.bh(idx.map { rows[it].p!! })
        val marked = rows.toMutableList()
        idx.forEachIndexed { j, r -> marked[r] = rows[r].copy(pass = pass[j]) }
        return Recipe(num, vals.size, k, cut, marked, left, from, to)
    }

    /** A feature value in words. */
    fun featWords(kind: FeatKind, v: Double): String = when (kind) {
        FeatKind.DUR, FeatKind.MIN -> Fmt.dur(v.roundToInt())
        FeatKind.CLOCK -> Fmt.clock(((v.roundToInt() + 720) % 1440 + 1440) % 1440)
        FeatKind.COUNT -> Fmt.count(v)
        FeatKind.SHARE -> Fmt.pct(v * 100)
    }

    /** "Best days: 7 h 40 m (18 days) · other days: 7 h 5 m (160 days)" or for a share "7 of 18 best days (39 %) · 27 % of 160 other days". */
    fun rowWords(r: RecipeRow): String =
        if (r.kind == FeatKind.SHARE) "${r.hitsBest} of ${r.nBest} best days (${Fmt.pct((r.best ?: 0.0) * 100)}) · ${Fmt.pct((r.rest ?: 0.0) * 100)} of ${r.nRest} other days (${r.hitsRest})"
        else "Best days: ${r.best?.let { featWords(r.kind, it) } ?: "–"} (median of ${r.nBest}) · other days: ${r.rest?.let { featWords(r.kind, it) } ?: "–"} (median of ${r.nRest})"

    /** The guard's word for a row. */
    fun guardWords(p: Double?, pass: Boolean): String = when {
        p == null -> "Too few days to test"
        pass -> "Passed the chance check (${Chance.pWords(p)})"
        else -> "Could be chance (${Chance.pWords(p)})"
    }

    fun bestWords(num: BestNum, v: Double): String = when (num) {
        BestNum.STEPS -> "${Fmt.count(v)} steps"
        BestNum.HRV -> "${v.roundToInt()} ms"
        BestNum.REST -> Fmt.bpm(v)
        else -> "${v.roundToInt()}"
    }

    // ------------------------------------------------------------ X20

    /** X20's values by day: sleep = minutes asleep in the night that ended that day. */
    fun slumpValues(num: SlumpNum, days: List<DayRec>, scores: Map<LocalDate, Map<String, Double>>): Map<LocalDate, Double> {
        val out = HashMap<LocalDate, Double>()
        when (num) {
            SlumpNum.READINESS -> for ((d, row) in scores) row["readiness"]?.takeIf { !it.isNaN() }?.let { out[d] = it }
            else -> for (r in days) {
                val v = when (num) {
                    SlumpNum.STEPS -> r.steps?.toDouble()
                    SlumpNum.SLEEP -> r.night?.asleep?.toDouble()
                    SlumpNum.HRV -> r.hrv
                    else -> null
                }
                if (v != null && !v.isNaN()) out[r.date] = v
            }
        }
        return out
    }

    private fun sleepOf(by: Map<LocalDate, DayRec>, d: LocalDate): Int? = by[d]?.night?.asleep

    private fun slumpDay(d: LocalDate, vals: Map<LocalDate, Double>, i: PatIn, by: Map<LocalDate, DayRec>, skip: Set<LocalDate>): SlumpDay {
        val u = Usual8.of(vals, d, skip)
        return SlumpDay(d, vals[d], u?.takeIf { !it.thin }?.median, sleepOf(by, d), i.tags[d], i.notes[d]?.firstOrNull())
    }

    /**
     * X20: the days of the last [YEAR] before [PatIn.today] against their usual ([Usual8]: the median of the same weekday over
     * the 8 weeks before, tagged days left out of it, 3 weeks at least). Under the usual = below. A run = [RUN] or more days
     * below; a day with no value or a thin usual neither breaks nor extends it, but [GAP] such days in a row end it.
     */
    fun slumps(i: PatIn, num: SlumpNum): Slumps {
        val by = i.days.associateBy { it.date }
        val vals = slumpValues(num, i.days, i.scores)
        val sleepVals = slumpValues(SlumpNum.SLEEP, i.days, i.scores)
        val skip = i.tags.keys
        val from = i.today.minusDays(YEAR.toLong())
        val to = i.today.minusDays(1)
        // 1 = below, 0 = at or over, -1 = skipped
        val state = LinkedHashMap<LocalDate, Int>()
        val usual = HashMap<LocalDate, Double>()
        var checked = 0
        var skipped = 0
        var d = from
        while (!d.isAfter(to)) {
            val v = vals[d]
            val u = Usual8.of(vals, d, skip)
            if (v == null || u == null || u.thin) { state[d] = -1; skipped++ }
            else { state[d] = if (v < u.median) 1 else 0; usual[d] = u.median; checked++ }
            d = d.plusDays(1)
        }
        val runs = ArrayList<Slump>()
        var cur = ArrayList<LocalDate>()
        var gap = 0
        var inSkips = 0
        fun close(end: LocalDate?, open: Boolean) {
            if (cur.size >= RUN) {
                val pct = Stats.median(cur.map { x -> (usual.getValue(x) - vals.getValue(x)) / usual.getValue(x) * 100 }) ?: 0.0
                val start = cur.first()
                val before = (3L downTo 1L).map { slumpDay(start.minusDays(it), vals, i, by, skip) }
                runs += Slump(start, cur.last(), cur.size, inSkips, pct, before, end?.let { slumpDay(it, vals, i, by, skip) }, open)
            }
            cur = ArrayList()
            gap = 0
            inSkips = 0
        }
        for ((day, st) in state) {
            when (st) {
                1 -> { if (cur.isNotEmpty()) inSkips += gap; gap = 0; cur.add(day) }
                0 -> if (cur.isNotEmpty()) close(day, false)
                else -> if (cur.isNotEmpty()) { gap++; if (gap >= GAP) close(null, false) }
            }
        }
        if (cur.isNotEmpty()) close(null, true)
        // the fixed counts, each against the same thing on your other days (days at or over the usual, outside any run)
        val inRun = HashSet<LocalDate>()
        for (r in runs) { var x = r.from; while (!x.isAfter(r.to)) { inRun += x; x = x.plusDays(1) } }
        val baseDays = state.filter { (day, st) -> st == 0 && day !in inRun }.keys
        fun shortNights(start: LocalDate): Double? {
            var known = 0
            var short = 0
            for (k in 1L..3L) {
                val x = start.minusDays(k)
                val s = sleepVals[x] ?: continue
                val u = Usual8.of(sleepVals, x, skip)?.takeIf { !it.thin } ?: continue
                known++
                if (s < u.median) short++
            }
            return if (known < 2) null else if (short >= 2) 1.0 else 0.0
        }
        fun tagged(start: LocalDate, end: LocalDate): Double {
            var x = start
            while (!x.isAfter(end)) { if (x in i.tags) return 1.0; x = x.plusDays(1) }
            return 0.0
        }
        fun noted(start: LocalDate): Double = if ((1L..3L).any { i.notes[start.minusDays(it)]?.isNotEmpty() == true }) 1.0 else 0.0
        fun weekend(x: LocalDate): Double = if (x.dayOfWeek.value >= 6) 1.0 else 0.0
        fun longNight(x: LocalDate): Double? {
            val s = sleepVals[x] ?: return null
            val u = Usual8.of(sleepVals, x, skip)?.takeIf { !it.thin } ?: return null
            return if (s >= u.median) 1.0 else 0.0
        }
        val ended = runs.filter { it.end != null }
        val specs: List<Triple<String, String, Pair<List<Double>, List<Double>>>> = listOf(
            Triple("sleep", "Sleep under your usual on 2 or more of the 3 nights before",
                runs.mapNotNull { shortNights(it.from) } to baseDays.mapNotNull { shortNights(it) }),
            Triple("tag", "A tagged day (sick, injured, travel, festival, band off) in the 3 days before or during it",
                runs.map { tagged(it.from.minusDays(3), it.to) } to baseDays.map { tagged(it.minusDays(3), it) }),
            Triple("note", "A day note in the 3 days before",
                runs.map { noted(it.from) } to baseDays.map { noted(it) }),
            Triple("weekend", "Ended on a Saturday or Sunday",
                ended.map { weekend(it.end!!.date) } to baseDays.map { weekend(it) }),
            Triple("night", "Ended after a night at or over your usual sleep",
                ended.mapNotNull { longNight(it.end!!.date) } to baseDays.mapNotNull { longNight(it) }),
        )
        val raw = specs.map { (id, words, ab) ->
            val (a, b) = ab
            // round 5 C-101: each count is a yes-no share: Fisher's exact test against the other days, and only from
            // [TEST_RUNS] runs (3 of 3 runs at 50 % is chance one time in four)
            val ha = a.count { it >= 0.5 }
            val p = if (a.size >= TEST_RUNS && b.size >= MIN_SIDE) Chance.fisherP(ha, a.size, b.count { it >= 0.5 }, b.size) else null
            SlumpCount(id, words, ha, a.size, if (b.isEmpty()) null else b.average(), b.size, p, false)
        }
        val idx = raw.indices.filter { raw[it].p != null }
        val pass = Chance.bh(idx.map { raw[it].p!! })
        val counts = raw.toMutableList()
        idx.forEachIndexed { j, r -> counts[r] = raw[r].copy(pass = pass[j]) }
        return Slumps(num, runs.sortedByDescending { it.from }, counts, checked, skipped, from, to)
    }

    /** A slump value in words. */
    fun slumpWords(num: SlumpNum, v: Double): String = when (num) {
        SlumpNum.STEPS -> "${Fmt.count(v)} steps"
        SlumpNum.SLEEP -> Fmt.dur(v.roundToInt())
        SlumpNum.HRV -> "${v.roundToInt()} ms"
        SlumpNum.READINESS -> "readiness ${v.roundToInt()}"
    }

    /** One day around a run in words: "Fri 31 Oct: 6,200 steps (usual 8,100) · slept 6 h 10 m · tagged travel · note: late flight". */
    fun dayLine(num: SlumpNum, d: SlumpDay, today: LocalDate): String = buildString {
        append(Fmt.date(d.date, today))
        append(": ")
        append(d.value?.let { slumpWords(num, it) + (d.usual?.let { u -> " (usual ${slumpWords(num, u).removePrefix("readiness ")})" } ?: "") } ?: "no reading")
        if (num != SlumpNum.SLEEP) d.sleep?.let { append(" · slept ${Fmt.dur(it)}") }
        DayTag.of(d.tag)?.let { append(" · tagged ${it.word.lowercase()}") }
        d.note?.let { append(" · note: ${it.take(60)}") }
    }

    /** "Before 4 of 6 runs (67 %), against 31 % of your other days". */
    fun countWords(c: SlumpCount): String =
        "${c.runs} of ${c.of} run${if (c.of == 1) "" else "s"}" + (if (c.of > 0) " (${Fmt.pct(c.runs * 100.0 / c.of)})" else "") +
            (c.base?.let { ", against ${Fmt.pct(it * 100)} of ${c.baseN} other days" } ?: "")

    // ------------------------------------------------------------ X21

    fun seasonValues(num: SeasonNum, days: List<DayRec>): Map<LocalDate, Double> {
        val out = HashMap<LocalDate, Double>()
        for (r in days) {
            val v = when (num) {
                SeasonNum.STEPS -> r.steps?.toDouble()
                SeasonNum.SLEEP -> r.night?.asleep?.toDouble()
                SeasonNum.REST -> r.rest
                SeasonNum.HRV -> r.hrv
            }
            if (v != null && !v.isNaN()) out[r.date] = v
        }
        return out
    }

    /** Large enough to matter for X21: steps 10 % and 200, sleep 15 min, resting heart rate 1 bpm, HRV 10 % and 3 ms. */
    fun seasonBig(num: SeasonNum, diff: Double, base: Double): Boolean {
        val dd = abs(diff)
        return when (num) {
            SeasonNum.STEPS -> dd >= 200 && dd >= 0.10 * abs(base)
            SeasonNum.SLEEP -> dd >= 15
            SeasonNum.REST -> dd >= 1.0
            SeasonNum.HRV -> dd >= 3 && dd >= 0.10 * abs(base)
        }
    }

    /**
     * X21: every kept day before today. Under [SEASON_DAYS] calendar days from the first day with a value: not enough (no rows).
     * Else each month of the year (untagged days of every year) against the other months, and the days you tagged festival or
     * travel against your untagged days; Welch's t on each, Benjamini-Hochberg over them all.
     */
    fun seasons(i: PatIn, num: SeasonNum): Seasons {
        val to = i.today.minusDays(1)
        val vals = seasonValues(num, i.days).filterKeys { !it.isAfter(to) }
        val first = vals.keys.minOrNull()
        val span = first?.let { ChronoUnit.DAYS.between(it, to).toInt() + 1 } ?: 0
        if (span < SEASON_DAYS) return Seasons(num, vals.size, span, first, emptyList(), emptyList())
        val plain = vals.filterKeys { it !in i.tags }
        val months = ArrayList<MonthRow>()
        for (m in 1..12) {
            val a = plain.filterKeys { it.monthValue == m }
            val b = plain.filterKeys { it.monthValue != m }.values.toList()
            val av = a.values.toList()
            val p = if (av.size >= MIN_MONTH && b.size >= MIN_MONTH) Chance.welchP(av, b) else null
            val mean = av.takeIf { it.isNotEmpty() }?.average()
            val rest = b.takeIf { it.isNotEmpty() }?.average()
            months += MonthRow(m, Stats.median(av), av.size, a.keys.map { it.year }.toSet().size, mean, rest, p, false,
                mean != null && rest != null && seasonBig(num, mean - rest, rest))
        }
        val tags = ArrayList<TagRow>()
        for (t in listOf(DayTag.FESTIVAL, DayTag.TRAVEL)) {
            val a = vals.filterKeys { i.tags[it] == t.key }.values.toList()
            if (a.isEmpty()) continue
            val b = plain.values.toList()
            val p = if (a.size >= MIN_SIDE && b.size >= MIN_SIDE) Chance.welchP(a, b) else null
            val mean = a.average()
            val rest = b.takeIf { it.isNotEmpty() }?.average()
            tags += TagRow(t, a.size, Stats.median(a), Stats.median(b), mean, rest, p, false, rest != null && seasonBig(num, mean - rest, rest))
        }
        val hol = holidayRow(i, num, vals)
        val ps = months.mapNotNull { it.p } + tags.mapNotNull { it.p } + listOfNotNull(hol?.p)
        val pass = Chance.bh(ps)
        var k = 0
        val mOut = months.map { r -> if (r.p != null) r.copy(pass = pass[k++]) else r }
        val tOut = tags.map { r -> if (r.p != null) r.copy(pass = pass[k++]) else r }
        val hOut = hol?.let { r -> if (r.p != null) r.copy(pass = pass[k++]) else r }
        return Seasons(num, vals.size, span, first, mOut, tOut, hOut)
    }

    /**
     * X21 (5.2 B7): the public holidays with a value (days tagged sick, injured or band off left out) against your untagged
     * other days, both from the first holiday the calendar holds (a calendar that keeps one year back compares that year);
     * null = no holiday calendar read or no holiday in your history.
     */
    fun holidayRow(i: PatIn, num: SeasonNum, vals: Map<LocalDate, Double>): HolidayRow? {
        val h = i.holidays
        if (h.state != HolState.READ || h.days.isEmpty()) return null
        val from = h.days.min()
        val off = setOf(DayTag.SICK.key, DayTag.INJURED.key, DayTag.BAND_OFF.key)
        val since = vals.filterKeys { !it.isBefore(from) }
        val a = since.filterKeys { it in h.days && i.tags[it] !in off }.values.toList()
        val b = since.filterKeys { it !in h.days && it !in i.tags }.values.toList()
        val p = if (a.size >= MIN_SIDE && b.size >= MIN_SIDE) Chance.welchP(a, b) else null
        val mean = a.takeIf { it.isNotEmpty() }?.average()
        val rest = b.takeIf { it.isNotEmpty() }?.average()
        return HolidayRow(a.size, Stats.median(a), Stats.median(b), mean, rest, b.size, p, false,
            mean != null && rest != null && seasonBig(num, mean - rest, rest), from)
    }

    fun monthName(m: Int): String = java.time.Month.of(m).getDisplayName(TextStyle.FULL, Locale.UK)

    fun seasonWords(num: SeasonNum, v: Double): String = when (num) {
        SeasonNum.STEPS -> "${Fmt.count(v)} steps"
        SeasonNum.SLEEP -> Fmt.dur(v.roundToInt())
        SeasonNum.REST -> "${Fmt.num(v, 1)} bpm"
        SeasonNum.HRV -> "${v.roundToInt()} ms"
    }

    /** "you walk 22 % more", "you sleep 25 min less", "your resting heart rate is 1.8 bpm higher". */
    fun seasonWhat(num: SeasonNum, diff: Double, base: Double): String {
        val more = diff > 0
        return when (num) {
            SeasonNum.STEPS -> "you walk ${if (base >= 300) Fmt.pct(abs(diff) / base * 100) else Fmt.count(abs(diff)) + " steps"} ${if (more) "more" else "less"}"
            SeasonNum.SLEEP -> "you sleep ${Fmt.dur(abs(diff).roundToInt())} ${if (more) "longer" else "less"}"
            SeasonNum.REST -> "your resting heart rate is ${Fmt.num(abs(diff), 1)} bpm ${if (more) "higher" else "lower"}"
            SeasonNum.HRV -> "your HRV is ${abs(diff).roundToInt()} ms ${if (more) "higher" else "lower"}"
        }
    }

    /** "In July you walk 22 % more than the rest of the year (61 days over 2 years)." */
    fun monthSentence(num: SeasonNum, r: MonthRow): String =
        "In ${monthName(r.month)} ${seasonWhat(num, (r.mean ?: 0.0) - (r.restMean ?: 0.0), r.restMean ?: 0.0)} than the rest of the year " +
            "(${r.n} days over ${r.years} year${if (r.years == 1) "" else "s"})."

    /** "On days you tagged travel you walk 31 % less than on untagged days (12 days)." */
    /** "On public holidays you walk 22 % more than on your other days (14 holidays)." */
    fun holidaySentence(num: SeasonNum, r: HolidayRow): String =
        "On public holidays ${seasonWhat(num, (r.mean ?: 0.0) - (r.restMean ?: 0.0), r.restMean ?: 0.0)} than on your other days " +
            "(${r.n} holiday${if (r.n == 1) "" else "s"})."

    fun tagSentence(num: SeasonNum, r: TagRow): String =
        "On days you tagged ${r.tag.word.lowercase()} ${seasonWhat(num, (r.mean ?: 0.0) - (r.restMean ?: 0.0), r.restMean ?: 0.0)} than on untagged days " +
            "(${r.n} day${if (r.n == 1) "" else "s"})."

    // ------------------------------------------------------------ all of it

    /** Everything the screens show, worked out at once. */
    fun all(i: PatIn): PatternsUi {
        val skip = i.tags.keys
        return PatternsUi(
            ready = true,
            at = i.today,
            found = find(i),
            maps = HourNum.entries.map { hourMap(i.hours, it, i.today, skip) },
            recipes = BestNum.entries.map { recipe(i, it) },
            slumps = SlumpNum.entries.map { slumps(i, it) },
            seasons = SeasonNum.entries.map { seasons(i, it) },
            history = i.days.size,
            holidays = i.holidays,
        )
    }

    /** X19's number when none is picked: readiness when it has its 10 best days, else steps. */
    fun bestDefault(u: PatternsUi): BestNum =
        if (u.recipes.firstOrNull { it.num == BestNum.READINESS }?.thin == false) BestNum.READINESS else BestNum.STEPS
}

// ---------------------------------------------------------------- the part

/**
 * What this part draws (OutUi.patterns). [at] = the day it was worked out for; [found] X17; [maps] X18 (one per [HourNum]);
 * [recipes] X19 (one per [BestNum]); [slumps] X20 (one per [SlumpNum]); [seasons] X21 (one per [SeasonNum]); [history] = day
 * lines read.
 */
data class PatternsUi(
    val ready: Boolean = false,
    val at: LocalDate? = null,
    val found: PatternFind? = null,
    val maps: List<HourMap> = emptyList(),
    val recipes: List<Recipe> = emptyList(),
    val slumps: List<Slumps> = emptyList(),
    val seasons: List<Seasons> = emptyList(),
    val history: Int = 0,
    /** X21 (5.2 B7): the phone's holiday calendars as last read. */
    val holidays: Holidays = Holidays(),
)

sealed interface PatternsCmd {
    /** Delete all data removed filesDir/patterns: drop the live state. */
    data object Cleared : PatternsCmd
    /** Work everything out again now (the screen's pull, a tag or a note changed). */
    data object Again : PatternsCmd
}

object PatternsText {
    const val PRIVACY = "Patterns in your days (4.14b X17-X21: pattern cards, the week by hour map, the best-day recipe, the slump " +
        "finder and seasons) are worked out on this phone from the day lines, scores, minutes, day tags, notes and office or home " +
        "days Air Live already keeps, and, with calendar access, the dates of the public holidays in the phone's holiday calendars " +
        "(never your own events); they add no new readings and keep no file of their own (the numbers you pick on their " +
        "screens are not kept). Nothing of it leaves the phone."

    const val CARD = "Patterns in your days"

    val CARDS: Map<String, Src> = mapOf(CARD to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        CARD to "a count of the patterns that passed the chance check; each one's two averages and days are on its row",
    )
    val FEATURES: Map<String, String> = mapOf(
        "Patterns in your days, found by fixed comparisons" to "a list of patterns found in your own days by fixed comparisons",
        "Your week by hour for one number" to "a map of your usual week by weekday and hour",
        "What your best days had in common" to "a comparison of your best days against the rest, feature by feature",
        "Runs of 3 or more days below your usual" to "a list of your slumps with what came before and what ended them",
        "Your seasons: your numbers by month" to "your numbers by month of the year and on the days you tagged",
    )
    val NUMS: List<Num> = emptyList()
}

@SuppressLint("StaticFieldLeak") // holds the application context only (init, 5.2 B7's holiday calendar), never a screen
object PatternsPart : OutPart {
    @Volatile private var busy = false
    @Volatile private var again = false
    private var lastCheck = 0L
    private var lastRun = 0L
    private var lastDay: LocalDate? = null
    private var lastTags: Any? = null
    private var lastNotes: Any? = null
    private var lastKinds: Any? = null
    private var lastZones: Zones? = null
    private var lastCal: Boolean? = null
    @Volatile private var app: Context? = null

    override fun init(app: Context) {
        this.app = app.applicationContext
        Out.set { it.copy(patterns = it.patterns.copy(ready = true)) }
    }

    /**
     * At most once a minute: work it out again when the day, the tags, the notes, the office and home days or the zones changed,
     * every 6 hours, or every 10 minutes while nothing has been read yet.
     */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastCheck < 60_000L) return
        lastCheck = now
        if (Engine.peek() == null) return
        val today = DayClock.today(Clock.systemDefaultZone())
        val tags = s.out.tags.tags
        val notes = s.out.dayNotes.notes
        val kinds = s.out.ways.kinds
        val z = s.zones
        val empty = s.out.patterns.found == null || s.out.patterns.history == 0
        // X21 (5.2 B7): calendar access switched on or off reads the holiday calendars again
        val cal = app?.let { HolidayRead.allowed(it) }
        val due = today != lastDay || tags !== lastTags || notes !== lastNotes || kinds !== lastKinds || z != lastZones ||
            cal != lastCal || now - lastRun >= 6 * 3600_000L || (empty && now - lastRun >= 10 * 60_000L)
        if (!due) return
        lastCal = cal
        lastDay = today
        lastTags = tags
        lastNotes = notes
        lastKinds = kinds
        lastZones = z
        lastRun = now
        refresh()
    }

    /** Reads the day lines, scores and 26 weeks of minutes off the main thread (in 14-day steps) and works everything out. */
    private fun refresh() {
        if (busy) { again = true; return }
        busy = true
        val t = Thread {
            try {
                do {
                    again = false
                    val e = Engine.peek() ?: break
                    val st = Out.state
                    val ui = Out.ui()
                    val zone = ZoneId.systemDefault()
                    val today = DayClock.today(Clock.systemDefaultZone())
                    val days = e.dayRecs()
                    val scores = try { e.hist.scoreMap() } catch (_: Exception) { emptyMap() }
                    val zones = ui.zones
                    val by = days.associateBy { it.date }
                    val hours = ArrayList<PatHours>()
                    var from = today.minusDays(Patterns.DAYS.toLong())
                    val last = today.minusDays(1)
                    while (!from.isAfter(last)) {
                        val to = minOf(from.plusDays(13), last)
                        val mins = try { e.minutesRange(from, to) } catch (_: Exception) { emptyMap() }
                        for (m in mins.values) hours += Patterns.hoursFor(m, by, zones, zone)
                        from = to.plusDays(1)
                    }
                    val notes = st.dayNotes.notes.groupBy({ it.date }, { it.text })
                    val kinds = st.ways.kinds?.days.orEmpty().mapNotNull { k -> k.kind?.let { k.date to it } }.toMap()
                    val first = days.minOfOrNull { it.date }
                    // no kept day yet: nothing to set holidays against (the seasons screen waits for a year anyway)
                    val hol = first?.let { f -> app?.let { HolidayRead.read(it, f, today.minusDays(1), zone) } } ?: Holidays()
                    val i = PatIn(today, days, scores, hours, st.tags.tags, notes, kinds, zone, zones != null, hol)
                    val out = Patterns.all(i)
                    Out.set { s -> s.copy(patterns = out) }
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
        if (c !is OutCmd.Patterns) return
        when (c.c) {
            PatternsCmd.Cleared -> { Out.set { it.copy(patterns = PatternsUi(ready = true)) }; lastRun = 0L; refresh() }
            PatternsCmd.Again -> { lastRun = System.currentTimeMillis(); refresh() }
        }
    }
}

/**
 * X21 (5.2 B7): reads the phone's holiday calendars (CalendarContract, READ_CALENDAR): their names, then the dates and the
 * kind (description) of their events in the history; no event of any other calendar is read and nothing is kept.
 */
object HolidayRead {
    fun allowed(ctx: Context): Boolean = ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    fun read(ctx: Context, from: LocalDate, to: LocalDate, zone: ZoneId): Holidays {
        if (!allowed(ctx)) return Holidays(HolState.NO_ACCESS)
        return try {
            val cals = ArrayList<Pair<Long, String>>()
            val cc = arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                CalendarContract.Calendars.OWNER_ACCOUNT, CalendarContract.Calendars.ACCOUNT_NAME)
            ctx.contentResolver.query(CalendarContract.Calendars.CONTENT_URI, cc, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(1)
                    if (HolidayCal.isHoliday(name, c.getString(2), c.getString(3))) cals += c.getLong(0) to (name ?: "Holidays")
                }
            }
            if (cals.isEmpty()) return Holidays(HolState.NONE)
            // a day either side, so an all-day event stored in UTC is never cut at the ends of the range
            val a = from.minusDays(1).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            val b = to.plusDays(2).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, a); ContentUris.appendId(it, b) }.build()
            val cols = arrayOf(CalendarContract.Instances.BEGIN, CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY,
                CalendarContract.Instances.DESCRIPTION)
            val sel = CalendarContract.Instances.CALENDAR_ID + " IN (" + cals.joinToString(",") { it.first.toString() } + ")"
            val evs = ArrayList<HolidayCal.Ev>()
            ctx.contentResolver.query(uri, cols, sel, null, CalendarContract.Instances.BEGIN)?.use { c ->
                while (c.moveToNext()) evs += HolidayCal.Ev(c.getLong(0), c.getLong(1), c.getInt(2) == 1, c.getString(3))
            }
            Holidays(HolState.READ, HolidayCal.days(evs, from, to, zone), cals.map { it.second }.distinct())
        } catch (_: SecurityException) {
            Holidays(HolState.NO_ACCESS)
        } catch (_: Exception) {
            Holidays(HolState.NONE)
        }
    }
}
