package app.small.airlive

import java.time.LocalDate
import kotlin.math.floor

/*
 * Air Live 4.14b: the one "usual" of X10 to X16 (rules file, 4.14b): the median of the same weekday over the last 8 weeks,
 * with the middle half (25th to 75th percentile) as the normal spread. Fewer weeks: it says how many; under 3: hidden, and
 * the card says why (the W6 thin-data guard). Days tagged out of usual (W2: sick, travel, band off ...) and days with no
 * value are left out (they do not count as weeks). Pure, tested in Usual8Test.
 *
 * Curves by time of day (X11, X12): the usual curve at minute m = the median of the same weekdays' running totals at m, the
 * spread their 25th to 75th percentile ([Usual8.curve]); the share of the day done by m likewise ([Usual8.shareAt]).
 *
 * Owner: fork C (Catch). Fork B (X10 daily boss) and fork D call it; neither changes it.
 */
data class UsualOf(
    /** The median of the weeks that had a value. */
    val median: Double,
    /** The 25th and 75th percentile (linear between the sorted values); equal to [median] with one week. */
    val lo: Double,
    val hi: Double,
    /** How many of the [Usual8.WEEKS] same weekdays had a value. */
    val weeks: Int,
    /** The days it rests on, newest first. */
    val days: List<LocalDate>,
) {
    /** Under [Usual8.MIN_WEEKS]: too thin to show. */
    val thin: Boolean get() = weeks < Usual8.MIN_WEEKS
}

/**
 * A usual day as a curve: every [step] minutes from midnight (point k = minute k x [step], the last point = the end of the
 * day), the median ([med]) and the middle half ([lo] to [hi]) of the same weekdays' running totals. [weeks] and [days] as
 * in [UsualOf].
 */
class UsualCurve(
    val step: Int,
    val med: DoubleArray,
    val lo: DoubleArray,
    val hi: DoubleArray,
    val weeks: Int,
    val days: List<LocalDate>,
) {
    val thin: Boolean get() = weeks < Usual8.MIN_WEEKS

    /** The minute of the last point (the end of the usual day). */
    val endMinute: Int get() = (med.size - 1) * step

    /** The median running total at the end of the day. */
    val end: Double get() = med.last()

    /** The median, low and high of the curve at [minute] (straight between two points). */
    fun at(minute: Int): Triple<Double, Double, Double> {
        val m = minute.coerceIn(0, endMinute)
        val i = m / step
        if (i >= med.size - 1) return Triple(med.last(), lo.last(), hi.last())
        val f = (m - i * step).toDouble() / step
        fun lerp(a: DoubleArray) = a[i] + f * (a[i + 1] - a[i])
        return Triple(lerp(med), lerp(lo), lerp(hi))
    }
}

object Usual8 {
    const val WEEKS = 8
    const val MIN_WEEKS = 3

    /** The minutes between two points of a [UsualCurve]. */
    const val STEP = 10

    /** The same weekday as [day] in each of the [weeks] weeks before it, newest first (never [day] itself). */
    fun sameWeekdays(day: LocalDate, weeks: Int = WEEKS): List<LocalDate> = (1..weeks).map { day.minusWeeks(it.toLong()) }

    /**
     * The usual of [day]'s weekday from [values] (date -> the day's value). [skip] = days tagged out of usual. Null when no
     * week had a value; a result with [UsualOf.thin] when under [MIN_WEEKS] (show "N of 3 weeks", never the number).
     */
    fun of(values: Map<LocalDate, Double>, day: LocalDate, skip: Set<LocalDate> = emptySet(), weeks: Int = WEEKS): UsualOf? {
        val used = sameWeekdays(day, weeks).filter { it !in skip && values[it] != null }
        if (used.isEmpty()) return null
        val v = used.mapNotNull { values[it] }.sorted()
        return UsualOf(quantile(v, 0.5), quantile(v, 0.25), quantile(v, 0.75), used.size, used)
    }

    /** The [q] quantile of sorted [v] (linear between neighbours, as numpy's default). */
    fun quantile(v: List<Double>, q: Double): Double {
        if (v.isEmpty()) return Double.NaN
        if (v.size == 1) return v[0]
        val pos = q.coerceIn(0.0, 1.0) * (v.size - 1)
        val i = floor(pos).toInt()
        val f = pos - i
        return if (i + 1 >= v.size) v[i] else v[i] + f * (v[i + 1] - v[i])
    }

    /** The words for a thin usual: "Usual needs 3 Mondays; it has 2". */
    fun thinWords(u: UsualOf?, day: LocalDate): String {
        val wd = day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK) + "s"
        val have = u?.weeks ?: 0
        return "Your usual needs $MIN_WEEKS $wd of the last $WEEKS weeks; it has $have"
    }

    // ------------------------------------------------------------ curves (X11, X12)

    /** "Sundays". */
    fun weekdays(day: LocalDate): String = day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK) + "s"

    /** "From 6 of the last 8 Sundays" ("From all 8 of the last 8 Sundays" is said "From the last 8 Sundays"). */
    fun fromWords(weeks: Int, day: LocalDate): String =
        if (weeks >= WEEKS) "From the last $WEEKS ${weekdays(day)}" else "From $weeks of the last $WEEKS ${weekdays(day)}"

    /** The thin words for a curve or a share with [weeks] weeks (same sentence as [thinWords]). */
    fun thinWords(weeks: Int, day: LocalDate): String = "Your usual needs $MIN_WEEKS ${weekdays(day)} of the last $WEEKS weeks; it has $weeks"

    /**
     * The running total of a day by clock minute [m] from its running totals [cum] ([cum] at i = the sum of minutes 0 to i):
     * 0 at midnight, the sum of the minutes before [m]; past the day's end, the day's total.
     */
    fun by(cum: IntArray, m: Int): Double = when {
        cum.isEmpty() || m <= 0 -> 0.0
        m >= cum.size -> cum.last().toDouble()
        else -> cum[m - 1].toDouble()
    }

    /** Running totals of [per] (a value a minute); minutes from [upTo] on add nothing. */
    fun cum(per: IntArray, upTo: Int = per.size): IntArray {
        val out = IntArray(per.size)
        var c = 0
        for (i in per.indices) { if (i < upTo) c += per[i]; out[i] = c }
        return out
    }

    /**
     * The usual curve of [day]'s weekday from [cums] (date -> that day's running totals, only the days that count). [skip] =
     * tagged days. Points every [step] minutes up to [minutes] (1,440: the curves run midnight to midnight). Null when no
     * same weekday of the last [weeks] weeks is in [cums].
     */
    fun curve(
        cums: Map<LocalDate, IntArray>, day: LocalDate, skip: Set<LocalDate> = emptySet(), step: Int = STEP, minutes: Int = 1440,
        weeks: Int = WEEKS,
    ): UsualCurve? {
        val used = sameWeekdays(day, weeks).filter { it !in skip && cums[it] != null }
        if (used.isEmpty()) return null
        val n = minutes / step + 1
        val med = DoubleArray(n)
        val lo = DoubleArray(n)
        val hi = DoubleArray(n)
        val cs = used.map { cums.getValue(it) }
        for (k in 0 until n) {
            val m = minOf(k * step, minutes)
            val v = cs.map { by(it, m) }.sorted()
            med[k] = quantile(v, 0.5)
            lo[k] = quantile(v, 0.25)
            hi[k] = quantile(v, 0.75)
        }
        return UsualCurve(step, med, lo, hi, used.size, used)
    }

    /** The usual running total of [day]'s weekday by clock minute [minute] (exactly, not from the curve's points). */
    fun atMinute(cums: Map<LocalDate, IntArray>, day: LocalDate, minute: Int, skip: Set<LocalDate> = emptySet()): UsualOf? =
        of(sameWeekdays(day).mapNotNull { d -> cums[d]?.let { d to by(it, minute) } }.toMap(), day, skip)

    /**
     * The usual share of the day done by clock minute [minute]: for each same weekday with a total over 0, its running total
     * by [minute] over its day's total; their median and middle half (0 to 1).
     */
    fun shareAt(cums: Map<LocalDate, IntArray>, day: LocalDate, minute: Int, skip: Set<LocalDate> = emptySet()): UsualOf? =
        of(sameWeekdays(day).mapNotNull { d ->
            val c = cums[d] ?: return@mapNotNull null
            val tot = c.lastOrNull() ?: 0
            if (tot <= 0) null else d to by(c, minute) / tot
        }.toMap(), day, skip)
}
