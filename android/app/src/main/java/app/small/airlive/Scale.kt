package app.small.airlive

import android.content.Context
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToInt

// 4.8 The scale and the real burn, fork W: R1 your real daily burn, R2 plateau check, R3 waist log, R4 fat and lean split,
// R9 weekend leak, R10 weigh-in routine. Pure logic here (ScaleTest); the reads of Health Connect, the band's days and the
// app's own logs, and the two nudges, in ScaleAndroid.kt; the screens in ClearScale.kt. As in section L, nothing here
// measures fat burned: the app has weigh-ins, a tape, taps and the band's calorie figure, and says so on every number.

/** 4.8: Health Connect weigh-ins from any app with their times, read from [from] on (older days keep the band app's daily points). */
data class ScaleWeighs(val from: LocalDate, val rows: List<TimedVal>)

/** R10: one weigh-in with its time: typed here, or from Health Connect ([origin] = the app that saved it). */
data class ScaleWeighIn(val t: Long, val kg: Double, val typed: Boolean, val origin: String? = null)

// ---------------------------------------------------------------- R1 your real daily burn

/**
 * R1 over [days] days, [from] to [to]: the average eaten on the [logged] days with food, the weight trend's slope ([perWeek],
 * kg a week), the real burn worked out from them ([real], null = not shown: too few days, too little food logged, too few
 * weigh-ins, or [odd]) and the band's average over the same days. [weeks] = the same sum over 21 days ending each Sunday,
 * oldest first (from 3 of them); [bandWeeks] = the band's average for each.
 */
data class ScaleBurn(
    val from: LocalDate, val to: LocalDate, val days: Int, val logged: Int, val weighs: Int,
    val eaten: Double?, val perWeek: Double?, val real: Double?, val band: Double?, val bandDays: Int,
    val odd: Boolean = false,
    val weeks: List<Pair<LocalDate, Double>> = emptyList(), val bandWeeks: List<Double?> = emptyList(),
) {
    val shown: Boolean get() = real != null
    /** The band's figure minus the real burn: above 0 = the band reads high. */
    val diff: Double? get() = if (real != null && band != null) band - real else null
    /** Food days the window needs (8 in 10). */
    val needLogged: Int get() = ceil(days * ScaleMath.LOGGED).toInt()
}

// ---------------------------------------------------------------- R2 plateau check

enum class ScalePlateauState { THIN, MOVING, NO_GAP, PLATEAU }

/** R2: a 14-day stretch: the weigh-ins' rate (kg a week, their straight line) and what the days held, each an average a day. */
data class ScaleStretch(
    val from: LocalDate, val to: LocalDate, val perWeek: Double?, val steps: Double?, val eaten: Double?, val logged: Int, val sleep: Double?,
)

/**
 * R2 over the last 14 full days ([now]): THIN (under 14 days of trend or 4 weigh-ins), MOVING (the trend moved 0.1 kg a week
 * or more), NO_GAP (flat, but the logged gap does not say it should fall) or PLATEAU (flat while the logged gap says it
 * should fall); then [before] = the last losing stretch (14 days at 0.2 kg a week down or faster) when one is found.
 */
data class ScalePlateau(val state: ScalePlateauState, val now: ScaleStretch, val weighs: Int, val gap: Double?, val gapDays: Int, val before: ScaleStretch? = null)

// ---------------------------------------------------------------- R3 waist log

/** R3: the waist entries (oldest first), their trend a month, and the height the ratio uses (cm) with where it came from. */
data class ScaleWaist(val entries: List<Pair<LocalDate, Double>>, val perMonth: Double?, val height: Double?, val heightFrom: String?) {
    val latest: Double? get() = entries.lastOrNull()?.second
    val ratio: Double? get() = latest?.let { w -> height?.takeIf { it > 0 }?.let { w / it } }
}

// ---------------------------------------------------------------- R4 fat and lean split

/** R4: a weigh-in with the scale's body fat the same day. */
data class ScaleFatPt(val date: LocalDate, val kg: Double, val pct: Double) {
    val fat: Double get() = kg * pct / 100.0
    val lean: Double get() = kg - fat
}

/**
 * R4: the pairs of the last 90 days ([pts]) and each smoothed over 14 days ([smooth]: date, fat kg, lean kg); [change] =
 * the smoothed weight's change since [since] (negative = lost) and [fatChange] the fat part of it; null = not shown (under
 * 3 pairs or under 14 days between the first and the last). [origin] = the app that saved the body fat.
 */
data class ScaleFatSplit(
    val pts: List<ScaleFatPt>, val smooth: List<Triple<LocalDate, Double, Double>>, val since: LocalDate?, val change: Double?, val fatChange: Double?,
    val origin: String?,
) {
    val shown: Boolean get() = change != null && fatChange != null
}

// ---------------------------------------------------------------- R9 weekend leak

/** R9: one row, weekdays against weekend days, each an average a day over the days with data ([wdN], [weN]). */
data class ScaleLeakRow(val key: String, val title: String, val wd: Double?, val we: Double?, val wdN: Int, val weN: Int) {
    val shown: Boolean get() = wd != null && we != null && wdN >= ScaleMath.MIN_WD && weN >= ScaleMath.MIN_WE
}

/**
 * R9 over 4 full weeks, [from] (a Monday) to [to] (a Sunday): rows "steps", "burned", "eaten", "window" (hours from the
 * first to the last bite) and "gap" (eaten minus burned); [undo] = the share of the weekday gap the weekend gives back (0 =
 * none; null = no weekday gap to undo or too few days); [bump] = Monday's weigh-in minus the Friday before, averaged over
 * [bumpN] weeks (from 2).
 */
data class ScaleLeak(val from: LocalDate, val to: LocalDate, val rows: List<ScaleLeakRow>, val undo: Double?, val bump: Double?, val bumpN: Int) {
    fun row(key: String): ScaleLeakRow? = rows.firstOrNull { it.key == key }
}

// ---------------------------------------------------------------- R10 weigh-in routine

/**
 * R10: your usual weigh-in time ([usual], minutes of the day; null = under 5 weigh-ins with a time) from the last [n]; the
 * weigh-ins of that period more than 2 h from it ([outside], newest first) and those kept out of the trend ([skip]: outside
 * and not included); your usual wake time from the band's last [nights] main sleeps ([wake]).
 */
data class ScaleRoutine(val usual: Int?, val n: Int, val outside: List<ScaleWeighIn>, val skip: Set<Long>, val wake: Int?, val nights: Int) {
    /** The morning nudge: 15 minutes after your usual wake time. */
    val nudgeAt: Int? get() = wake?.let { Math.floorMod(it + ScaleMath.NUDGE_AFTER, 1440) }
}

/** Everything the scale screens show, worked out together off the main thread. */
data class ScaleRes(
    val burn: ScaleBurn? = null,
    val plateau: ScalePlateau? = null,
    val waist: ScaleWaist = ScaleWaist(emptyList(), null, null, null),
    val split: ScaleFatSplit? = null,
    /** Body fat records found in the last 90 days (0 = no scale saves it to Health Connect). */
    val fats: Int = 0,
    val leak: ScaleLeak? = null,
    val routine: ScaleRoutine? = null,
)

object ScaleMath {
    const val KCAL_PER_KG = BurnMath.KCAL_PER_KG
    // R1
    const val BURN_MIN = 21
    const val BURN_MAX = 42
    const val LOGGED = 0.8
    const val BURN_WEIGHS = 3
    /** A real burn outside this range does not add up (food left out of the log, or water moving the scale): not shown. */
    const val BURN_LO = 1_000.0
    const val BURN_HI = 5_000.0
    const val WEEK_POINTS = 3
    // R2
    const val FLAT_DAYS = 14
    const val FLAT_KG_WEEK = 0.1
    const val LOSE_KG_WEEK = 0.2
    /** The logged gap says the weight should fall when eaten minus burned averages this or lower (about 0.2 kg a week). */
    const val GAP_FALL = -250.0
    const val GAP_DAYS = 7
    const val FLAT_WEIGHS = 4
    const val LOSE_WEIGHS = 3
    // R3
    const val WAIST_LINE = 0.5
    const val WAIST_LAST = 8
    // R4
    const val SMOOTH = 14L
    const val SPLIT_MIN = 3
    const val SPLIT_DAYS = 90L
    // R9
    const val WEEKS = 4
    const val MIN_WD = 6
    const val MIN_WE = 2
    const val BUMP_MIN = 2
    // R10
    const val ROUTINE_MIN = 5
    const val ROUTINE_LAST = 30
    const val OFF_MIN = 120
    const val WAKE_NIGHTS = 14
    const val NUDGE_AFTER = 15

    // ------------------------------------------------------------ clock times

    /**
     * The median of clock times (minutes of the day) on the circle: the circle is cut at its widest empty gap first, so
     * times either side of midnight stay together (23:50 and 00:10 give 00:00, not noon).
     */
    fun clockMedian(mins: List<Int>): Int? {
        if (mins.isEmpty()) return null
        val s = mins.map { Math.floorMod(it, 1440) }.sorted()
        var cut = 0
        var widest = -1
        for (i in s.indices) {
            val next = if (i + 1 < s.size) s[i + 1] else s[0] + 1440
            if (next - s[i] > widest) { widest = next - s[i]; cut = (i + 1) % s.size }
        }
        val unrolled = s.indices.map { k -> val idx = (cut + k) % s.size; (s[idx] + if (idx < cut) 1440 else 0).toDouble() }
        return Math.floorMod(Stats.median(unrolled)!!.roundToInt(), 1440)
    }

    /** Minutes between two clock times the short way round (at most 720). */
    fun clockDist(a: Int, b: Int): Int {
        val d = abs(Math.floorMod(a, 1440) - Math.floorMod(b, 1440))
        return min(d, 1440 - d)
    }

    fun minOfDay(t: Long, zone: ZoneId): Int = Instant.ofEpochMilli(t).atZone(zone).let { it.hour * 60 + it.minute }

    // ------------------------------------------------------------ the inputs

    /**
     * Every weigh-in with a time: the typed ones and Health Connect's from any app. A Health Connect weigh-in within 5
     * minutes and 0.3 kg of another (the same step on the scale saved by two apps, or typed here too) counts once; the typed
     * one wins.
     */
    fun weighIns(typed: List<Pair<Long, Double>>, hc: List<TimedVal>): List<ScaleWeighIn> {
        val out = ArrayList<ScaleWeighIn>()
        typed.forEach { out += ScaleWeighIn(it.first, it.second, true) }
        for (r in hc.sortedBy { it.t }) {
            val t = r.t.toEpochMilli()
            if (out.any { abs(it.t - t) <= 5 * 60_000L && abs(it.kg - r.v) <= 0.3 }) continue
            out += ScaleWeighIn(t, r.v, false, r.origin)
        }
        return out.sortedBy { it.t }
    }

    /**
     * Eaten a day: typed here wins on its day, else Health Connect's from any app ([hcFood]), else the band app's food line
     * of the day.
     */
    fun eaten(typed: List<Pair<Long, Int>>, hcFood: Map<LocalDate, Double>, days: List<DayRec>, zone: ZoneId): Map<LocalDate, Double> {
        val out = HashMap<LocalDate, Double>()
        days.forEach { d -> d.food?.takeIf { it > 0 }?.let { out[d.date] = it } }
        hcFood.forEach { (d, v) -> if (v > 0) out[d] = v }
        typed.groupBy { DayClock.dayOfMs(it.first, zone) }.forEach { (d, v) -> v.sumOf { it.second }.takeIf { it > 0 }?.let { out[d] = it.toDouble() } }
        return out
    }

    /**
     * Food a day from Health Connect's records of any app: the app with the most that day, since two apps often hold copies
     * of the same meals (a food app and the band's app); summing them would count a meal twice.
     */
    fun hcFoodByDay(rows: List<TimedVal>, zone: ZoneId): Map<LocalDate, Double> =
        rows.groupBy { DayClock.dayOf(it.t, zone) }.mapValues { (_, v) -> v.groupBy { it.origin }.values.maxOf { r -> r.sumOf { it.v } } }
            .filterValues { it > 0 }

    /** The eating window a day in hours: the first "first bite" to the last "last bite" (a tap before 04:00 counts for the day
     *  before); without both, the first to the last of the meal taps and typed food of the day when they are an hour or more apart. */
    fun windows(marks: List<FastMark>, fallback: List<Long>, zone: ZoneId): Map<LocalDate, Double> {
        val out = HashMap<LocalDate, Double>()
        val byDay = marks.groupBy { Aftermath.eveningOf(it.t, zone) }
        for ((d, ms) in byDay) {
            val first = ms.filter { it.first }.minOfOrNull { it.t } ?: continue
            val last = ms.filter { !it.first && it.t > first }.maxOfOrNull { it.t } ?: continue
            out[d] = (last - first) / 3_600_000.0
        }
        for ((d, ts) in fallback.groupBy { Aftermath.eveningOf(it, zone) }) {
            if (d in out) continue
            val span = (ts.max() - ts.min()) / 3_600_000.0
            if (span >= 1.0) out[d] = span
        }
        return out
    }

    // ------------------------------------------------------------ R1

    private fun slopeOver(trendBy: Map<LocalDate, Double>, from: LocalDate, to: LocalDate): Pair<Int, Double?> {
        val pts = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.mapNotNull { d -> trendBy[d]?.let { d to it } }.toList()
        return pts.size to Stats.slope(pts.map { ChronoUnit.DAYS.between(from, it.first).toDouble() }, pts.map { it.second })
    }

    private fun weighDays(kept: List<Weigh>, from: LocalDate, to: LocalDate): Int =
        kept.map { it.date }.distinct().count { !it.isBefore(from) && !it.isAfter(to) }

    /**
     * Critic C-30 (round 2): kg a day, the least-squares line through the kept weigh-ins themselves in [from]..[to] (one a
     * day: the typed one, else the day's last), not through the smoothed trend, which moves only on weigh-in days and lags
     * a steady loss by weeks (with weekly weigh-ins a 0.5 kg-a-week loss read as about 0.3). Null under 3 weigh-in days.
     */
    fun weighSlope(kept: List<Weigh>, from: LocalDate, to: LocalDate): Double? {
        val byDay = kept.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }.groupBy { it.date }
            .mapValues { (_, v) -> v.firstOrNull { it.typed } ?: v.last() }.toSortedMap()
        return Stats.slope(byDay.keys.map { ChronoUnit.DAYS.between(from, it).toDouble() }, byDay.values.map { it.kg })
    }

    /** R1 for one window of [n] days ending [end]. */
    fun burnWindow(trendBy: Map<LocalDate, Double>, kept: List<Weigh>, eaten: Map<LocalDate, Double>, band: Map<LocalDate, Double>, end: LocalDate, n: Int): ScaleBurn {
        val from = end.minusDays(n - 1L)
        val dates = (0 until n).map { from.plusDays(it.toLong()) }
        val food = dates.mapNotNull { eaten[it]?.takeIf { v -> v > 0 } }
        val weighs = weighDays(kept, from, end)
        // the trend still says how many days the weight is known for (the 21-day floor); the slope comes from the weigh-ins
        val pts = slopeOver(trendBy, from, end).first
        val slope = weighSlope(kept, from, end)
        val eat = food.takeIf { it.isNotEmpty() }?.average()
        val bandVals = dates.mapNotNull { band[it]?.takeIf { v -> v > 0 } }
        val ok = n >= BURN_MIN && pts >= BURN_MIN && food.size >= ceil(n * LOGGED) && weighs >= BURN_WEIGHS && slope != null && eat != null
        val real = if (ok) eat!! - slope!! * KCAL_PER_KG else null
        val odd = real != null && (real < BURN_LO || real > BURN_HI)
        return ScaleBurn(from, end, n, food.size, weighs, eat, slope?.times(7), real.takeIf { !odd }, bandVals.takeIf { it.isNotEmpty() }?.average(), bandVals.size, odd)
    }

    /**
     * R1: eaten a day minus the weigh-ins' change (C-30: their own straight line, [weighSlope]) at 7,700 kcal a kg, over the last 21 to 42 full days (today is not
     * over yet); shown only with 21 days of trend, food logged on 8 days in 10 and 3 weigh-ins. Null = no trend at all.
     */
    fun realBurn(trend: List<Pair<LocalDate, Double>>, kept: List<Weigh>, eaten: Map<LocalDate, Double>, band: Map<LocalDate, Double>, today: LocalDate): ScaleBurn? {
        val first = trend.firstOrNull()?.first ?: return null
        val end = today.minusDays(1)
        val have = ChronoUnit.DAYS.between(first, end).toInt() + 1
        if (have < 1) return null
        val trendBy = trend.toMap()
        val main = burnWindow(trendBy, kept, eaten, band, end, min(BURN_MAX, have))
        val sunday = end.with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val weeks = (7 downTo 0).map { sunday.minusWeeks(it.toLong()) }.filter { ChronoUnit.DAYS.between(first, it) + 1 >= BURN_MIN }
            .map { burnWindow(trendBy, kept, eaten, band, it, BURN_MIN) }.filter { it.shown }
        return if (weeks.size >= WEEK_POINTS) main.copy(weeks = weeks.map { it.to to it.real!! }, bandWeeks = weeks.map { it.band }) else main
    }

    /** "The band reads 210 kcal high" / "low" / "matches it within 50 kcal". */
    fun burnLine(b: ScaleBurn): String? {
        val d = b.diff ?: return null
        return when {
            abs(d) < 50 -> "The band's figure matches it within 50 kcal"
            d > 0 -> "The band reads ${Fmt.count(d)} kcal high"
            else -> "The band reads ${Fmt.count(-d)} kcal low"
        }
    }

    // ------------------------------------------------------------ R2

    /**
     * One 14-day stretch. Its rate (kg a week) is the straight line through the kept weigh-ins in it ([weighSlope]), not
     * through the smoothed trend: the trend moves only on weigh-in days and lags, so after a losing spell it kept falling
     * through 14 flat days of weigh-ins and the check said "Not stalled" (STATE.md, as critic C-30 found for the burn).
     */
    fun stretch(from: LocalDate, to: LocalDate, kept: List<Weigh>, days: Map<LocalDate, DayRec>, eaten: Map<LocalDate, Double>): ScaleStretch {
        val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()
        val food = dates.mapNotNull { eaten[it]?.takeIf { v -> v > 0 } }
        return ScaleStretch(
            from, to, weighSlope(kept, from, to)?.times(7),
            dates.mapNotNull { days[it]?.steps?.takeIf { s -> s > 0 }?.toDouble() }.takeIf { it.isNotEmpty() }?.average(),
            food.takeIf { it.isNotEmpty() }?.average(), food.size,
            dates.mapNotNull { days[it]?.night?.asleep?.takeIf { a -> a > 0 }?.toDouble() }.takeIf { it.isNotEmpty() }?.average(),
        )
    }

    /** R2 over the last 14 full days. Null = no trend at all. */
    fun plateau(trend: List<Pair<LocalDate, Double>>, kept: List<Weigh>, days: List<DayRec>, eaten: Map<LocalDate, Double>, today: LocalDate): ScalePlateau? {
        val first = trend.firstOrNull()?.first ?: return null
        val trendBy = trend.toMap()
        val by = days.associateBy { it.date }
        val end = today.minusDays(1)
        val from = end.minusDays(FLAT_DAYS - 1L)
        val now = stretch(from, end, kept, by, eaten)
        val weighs = weighDays(kept, from, end)
        val gaps = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(end) }
            .mapNotNull { d -> val e = eaten[d]?.takeIf { it > 0 }; val b = by[d]?.kcal?.takeIf { it > 0 }; if (e != null && b != null) e - b else null }.toList()
        val gap = gaps.takeIf { it.isNotEmpty() }?.average()
        val span = slopeOver(trendBy, from, end).first
        fun p(st: ScalePlateauState, before: ScaleStretch? = null) = ScalePlateau(st, now, weighs, gap, gaps.size, before)
        if (span < FLAT_DAYS || weighs < FLAT_WEIGHS || now.perWeek == null) return p(ScalePlateauState.THIN)
        if (abs(now.perWeek) >= FLAT_KG_WEEK) return p(ScalePlateauState.MOVING)
        if (gaps.size < GAP_DAYS || gap == null || gap > GAP_FALL) return p(ScalePlateauState.NO_GAP)
        var e = from.minusDays(1)
        while (!e.minusDays(FLAT_DAYS - 1L).isBefore(first)) {
            val f = e.minusDays(FLAT_DAYS - 1L)
            // the trend says the weight is known all 14 days; the rate comes from the weigh-ins themselves (as [stretch])
            val n = slopeOver(trendBy, f, e).first
            val sl = weighSlope(kept, f, e)
            if (n >= FLAT_DAYS && sl != null && sl * 7 <= -LOSE_KG_WEEK && weighDays(kept, f, e) >= LOSE_WEIGHS) return p(ScalePlateauState.PLATEAU, stretch(f, e, kept, by, eaten))
            e = e.minusDays(1)
        }
        return p(ScalePlateauState.PLATEAU)
    }

    // ------------------------------------------------------------ R3

    fun parseWaists(text: String): List<Pair<LocalDate, Double>> = text.lineSequence().mapNotNull { l ->
        val p = l.trim().split(',')
        val d = runCatching { LocalDate.parse(p[0]) }.getOrNull() ?: return@mapNotNull null
        p.getOrNull(1)?.toDoubleOrNull()?.takeIf { it in 30.0..300.0 }?.let { d to it }
    }.groupBy { it.first }.map { it.value.last() }.sortedBy { it.first }

    fun formatWaists(l: List<Pair<LocalDate, Double>>): String = l.sortedBy { it.first }.joinToString("") { "${it.first},${Fmt.num(it.second, 1).replace(",", "")}\n" }

    /** A typed waist in cm (40 to 250), else null. */
    fun cleanCm(s: String, lo: Double = 40.0, hi: Double = 250.0): Double? = s.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in lo..hi }

    /** R3: the trend of the last 8 entries (a straight line, cm a month) from 3 entries over 14 days; the height: Health
     *  Connect's newest from any app, else the one typed here. */
    fun waist(entries: List<Pair<LocalDate, Double>>, hcHeight: TimedVal?, typedHeight: Double?): ScaleWaist {
        val last = entries.sortedBy { it.first }.takeLast(WAIST_LAST)
        val span = if (last.size >= 2) ChronoUnit.DAYS.between(last.first().first, last.last().first) else 0
        val perMonth = if (last.size >= 3 && span >= 14) {
            val x0 = last.first().first
            Stats.slope(last.map { ChronoUnit.DAYS.between(x0, it.first).toDouble() }, last.map { it.second })?.times(30)
        } else null
        val h = hcHeight?.v?.takeIf { it in 100.0..250.0 }
        return when {
            h != null -> ScaleWaist(entries, perMonth, h, "Health Connect (${hcHeight.origin})")
            typedHeight != null -> ScaleWaist(entries, perMonth, typedHeight, "typed here")
            else -> ScaleWaist(entries, perMonth, null, null)
        }
    }

    // ------------------------------------------------------------ R4

    /** R4: each day's newest body fat record paired with that day's weigh-in nearest in time (the same app first). */
    fun fatPairs(weighs: List<ScaleWeighIn>, fats: List<TimedVal>, zone: ZoneId): List<ScaleFatPt> {
        val wBy = weighs.groupBy { DayClock.dayOfMs(it.t, zone) }
        return fats.filter { it.v in 3.0..70.0 }.groupBy { DayClock.dayOf(it.t, zone) }.mapNotNull { (d, fs) ->
            val f = fs.maxBy { it.t }
            val ws = wBy[d].orEmpty()
            val w = ws.filter { it.origin == f.origin }.minByOrNull { abs(it.t - f.t.toEpochMilli()) } ?: ws.minByOrNull { abs(it.t - f.t.toEpochMilli()) }
            w?.let { ScaleFatPt(d, it.kg, f.v) }
        }.sortedBy { it.date }
    }

    /** R4: the last 90 days' pairs, each smoothed over the 14 days up to it; the change from the first smoothed point to the last. */
    fun split(pairs: List<ScaleFatPt>, today: LocalDate, origin: String?): ScaleFatSplit? {
        val pts = pairs.filter { !it.date.isBefore(today.minusDays(SPLIT_DAYS)) }.sortedBy { it.date }
        if (pts.isEmpty()) return null
        val smooth = pts.map { p ->
            val w = pts.filter { !it.date.isAfter(p.date) && !it.date.isBefore(p.date.minusDays(SMOOTH - 1)) }
            Triple(p.date, w.map { it.fat }.average(), w.map { it.lean }.average())
        }
        val ok = pts.size >= SPLIT_MIN && ChronoUnit.DAYS.between(pts.first().date, pts.last().date) >= SMOOTH
        if (!ok) return ScaleFatSplit(pts, smooth, pts.first().date, null, null, origin)
        val a = smooth.first()
        val b = smooth.last()
        return ScaleFatSplit(pts, smooth, a.first, (b.second + b.third) - (a.second + a.third), b.second - a.second, origin)
    }

    /** "Of 2.1 kg lost since 3 Nov, 1.7 kg was fat (the scale's estimate)". */
    fun splitLine(f: ScaleFatSplit, today: LocalDate): String? {
        val c = f.change ?: return null
        val fc = f.fatChange ?: return null
        val since = Fmt.date(f.since ?: return null, today)
        return when {
            abs(c) < 0.2 -> "Weight about the same since $since; fat ${Fmt.change(fc, 1, "kg")}, lean ${Fmt.change(c - fc, 1, "kg")} (the scale's estimate)"
            c < 0 -> "Of ${Fmt.num(-c, 1)} kg lost since $since, ${Fmt.num(-fc, 1)} kg was fat (the scale's estimate)"
            else -> "Of ${Fmt.num(c, 1)} kg gained since $since, ${Fmt.num(fc, 1)} kg was fat (the scale's estimate)"
        }
    }

    // ------------------------------------------------------------ R9

    /** R9 over the last 4 full weeks (Monday to Sunday) before [today]. */
    fun leak(days: List<DayRec>, eaten: Map<LocalDate, Double>, windows: Map<LocalDate, Double>, weighBy: Map<LocalDate, Double>, today: LocalDate): ScaleLeak {
        val to = today.minusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
        val from = to.minusDays(WEEKS * 7L - 1)
        val by = days.associateBy { it.date }
        val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()
        fun weekend(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
        fun row(key: String, title: String, f: (LocalDate) -> Double?): ScaleLeakRow {
            val wd = dates.filter { !weekend(it) }.mapNotNull(f)
            val we = dates.filter { weekend(it) }.mapNotNull(f)
            return ScaleLeakRow(key, title, wd.takeIf { it.isNotEmpty() }?.average(), we.takeIf { it.isNotEmpty() }?.average(), wd.size, we.size)
        }
        val burned: (LocalDate) -> Double? = { d -> by[d]?.kcal?.takeIf { it > 0 } }
        val eat: (LocalDate) -> Double? = { d -> eaten[d]?.takeIf { it > 0 } }
        val rows = listOf(
            row("steps", "Steps") { d -> by[d]?.steps?.takeIf { it > 0 }?.toDouble() },
            row("burned", "Burned (band)", burned),
            row("eaten", "Eaten (logged)", eat),
            row("window", "Eating window") { windows[it] },
            row("gap", "Gap: eaten minus burned") { d -> val e = eat(d); val b = burned(d); if (e != null && b != null) e - b else null },
        )
        val g = rows.last()
        val undo = if (g.shown && g.wd!! < 0) (if (g.we!! > 0) 2 * g.we / (5 * -g.wd) else 0.0) else null
        val bumps = dates.filter { it.dayOfWeek == DayOfWeek.MONDAY }.mapNotNull { m -> val a = weighBy[m]; val f = weighBy[m.minusDays(3)]; if (a != null && f != null) a - f else null }
        return ScaleLeak(from, to, rows, undo, bumps.takeIf { it.size >= BUMP_MIN }?.average(), bumps.size)
    }

    /** "Weekends undo 35 % of the weekday gap" / "Weekends keep a gap too"; null = not enough days. */
    fun leakLine(l: ScaleLeak): String? {
        val u = l.undo ?: return null
        return if (u <= 0.0) "Weekends keep a gap too: nothing of the weekday gap is given back"
        else "Weekends undo ${Fmt.share(u * 100)} of the weekday gap"
    }

    /** The sum behind [leakLine]: "weekend 2 days × +260 kcal = +520 against weekdays 5 × −300 kcal = −1,500". */
    fun leakSum(l: ScaleLeak): String? {
        val g = l.row("gap")?.takeIf { it.shown } ?: return null
        return "Weekend 2 days × ${Fmt.change(g.we!!, 0, "kcal")} = ${Fmt.change(2 * g.we, 0, "kcal")} against weekdays 5 × " +
            "${Fmt.change(g.wd!!, 0, "kcal")} = ${Fmt.change(5 * g.wd, 0, "kcal")}"
    }

    // ------------------------------------------------------------ R10

    /**
     * R10: the usual weigh-in time = the median clock time of the last 30 weigh-ins (from 5); a weigh-in of that period more
     * than 2 h from it is outside your routine and kept out of the trend unless included. The usual wake time = the median
     * end of the band's last 14 main sleeps.
     */
    fun routine(weighs: List<ScaleWeighIn>, include: Set<Long>, nights: List<Sleep>, zone: ZoneId): ScaleRoutine {
        val last = weighs.sortedBy { it.t }.takeLast(ROUTINE_LAST)
        val usual = if (last.size >= ROUTINE_MIN) clockMedian(last.map { minOfDay(it.t, zone) }) else null
        val outside = if (usual == null) emptyList() else last.filter { clockDist(minOfDay(it.t, zone), usual) > OFF_MIN }.sortedByDescending { it.t }
        val ends = nights.sortedBy { it.end }.takeLast(WAKE_NIGHTS)
        val wake = if (ends.size >= 7) clockMedian(ends.map { minOfDay(it.end.toEpochMilli(), zone) }) else null
        return ScaleRoutine(usual, last.size, outside, outside.map { it.t }.filter { it !in include }.toSet(), wake, ends.size)
    }

    /** [skip] plus the Health Connect copies of a kept-out weigh-in (within 5 minutes and 0.3 kg), so a copy cannot bring it back. */
    fun withCopies(skip: Set<Long>, ins: List<ScaleWeighIn>, hc: List<TimedVal>): Set<Long> {
        if (skip.isEmpty()) return skip
        val out = skip.toMutableSet()
        val gone = ins.filter { it.t in skip }
        for (r in hc) { val t = r.t.toEpochMilli(); if (gone.any { abs(it.t - t) <= 5 * 60_000L && abs(it.kg - r.v) <= 0.3 }) out += t }
        return out
    }

    /** One weight a day, the way the L11 trend picks it: the typed one, else the day's last. */
    fun dayWeights(kept: List<Weigh>): Map<LocalDate, Double> =
        kept.groupBy { it.date }.mapValues { (_, v) -> (v.firstOrNull { it.typed } ?: v.last()).kg }

    /** The next [dow] at [atMin] after [now] (epoch ms). */
    fun nextWeekly(now: Long, dow: DayOfWeek, atMin: Int, zone: ZoneId): Long {
        val today = DayClock.dayOfMs(now, zone)
        var d = today.with(TemporalAdjusters.nextOrSame(dow))
        fun at(x: LocalDate) = WallClock.at(x, Math.floorMod(atMin, 1440), zone) // C-50 f: the wall-clock time on a clock-change day too
        if (at(d) <= now) d = d.plusWeeks(1)
        return at(d)
    }

    /** True when a weigh-in was taken on [d]. */
    fun weighedOn(weighs: List<ScaleWeighIn>, d: LocalDate, zone: ZoneId): Boolean = weighs.any { DayClock.dayOfMs(it.t, zone) == d }

    fun parseInclude(text: String): Set<Long> = text.lineSequence().mapNotNull { it.trim().toLongOrNull() }.toSet()
    fun formatInclude(s: Set<Long>): String = s.sorted().joinToString("") { "$it\n" }
}

// ---------------------------------------------------------------- the part

/** The switches and the typed height ([OutUi.prefs]). */
object ScaleKeys {
    const val R10_NUDGE = "r10.nudge"
    const val R3_NUDGE = "r3.nudge"
    const val R3_HEIGHT = "r3.height"
}

/** What the 4.8 scale screens draw (OutUi.scale). */
data class ScaleUi(
    val ready: Boolean = false,
    /** R3: the waist entries typed here (date, cm), oldest first. */
    val waists: List<Pair<LocalDate, Double>> = emptyList(),
    /** R10: weigh-ins (epoch ms) you chose to keep in the trend although outside your routine. */
    val include: Set<Long> = emptySet(),
    /** Health Connect weigh-ins from any app, with times (null = not read yet); the L11 trend uses them (BurnIn.scaleWeighs). */
    val hcWeighs: ScaleWeighs? = null,
    /** Food a day from any app in Health Connect (the L10 gap uses it where nothing was typed). */
    val hcFood: Map<LocalDate, Double>? = null,
    /** R10: the weigh-ins kept out of the trend (BurnIn.skipWeighs). */
    val skip: Set<Long> = emptySet(),
    /** Every weigh-in with a time (typed and Health Connect's), oldest first: R10's list. */
    val weighIns: List<ScaleWeighIn> = emptyList(),
    /** Worked out off the main thread (null = not yet). */
    val res: ScaleRes? = null,
    /** False = Health Connect's weight read is not allowed (only typed weigh-ins then). */
    val hcAllowed: Boolean = true,
)

sealed interface ScaleCmd {
    data class AddWaist(val cm: Double, val date: LocalDate) : ScaleCmd
    data class RemoveWaist(val date: LocalDate) : ScaleCmd
    /** R3: the height typed here (cm); null clears it. */
    data class Height(val cm: Double?) : ScaleCmd
    /** R10: keep a weigh-in outside your routine in the trend (or take it out again). */
    data class Include(val t: Long, val on: Boolean) : ScaleCmd
    /** Delete all data (Settings > Band and data) removed filesDir/scale: drop this part's live state too. */
    data object Cleared : ScaleCmd
}

/** The 4.6 trust layer's lists for the scale screens, and the privacy paragraph. */
object ScaleText {
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "A tape measure round your waist" to "a log you keep",
        "The time you usually weigh yourself" to "a log setting",
    )
    val NUMS: List<Num> = listOf(
        Num("realBurn", Src.WORKED, listOf("What you really burn a day"),
            "Not a measurement of your metabolism: an estimate from the food you log and your weight trend, at 7,700 kcal a kg.",
            "It rests on logging every meal: food left out of the log makes the burn read low, and water moves the weight for days.",
            keys = listOf("Your real daily burn")),
        Num("plateau", Src.WORKED, listOf("Whether your weight trend has stalled"),
            "Not a verdict on your plan: a check of your own trend against your own logged gap, with what changed since it last fell.",
            "Two weeks is short: water, salt and a missed weigh-in can flatten the trend for a while.",
            keys = listOf("Plateau check")),
        Num("waistRatio", Src.PHONE, listOf("Your waist from a tape"),
            "Not a body fat reading: the tape you type, and the tape divided by your height.",
            "A tape a centimetre higher or lower moves it: measure at the same place, at the same time of day.",
            keys = listOf("Waist")),
        Num("fatSplit", Src.WORKED, listOf("Your weight split into fat and lean"),
            "Not a body scan: the scale's own body fat estimate times your weight, smoothed over 14 days.",
            "Bathroom scales estimate body fat from a small current, which moves with water, food and the time of day.",
            keys = listOf("Fat and lean")),
        Num("weekendLeak", Src.WORKED, listOf("Weekdays against weekends"),
            "Not a judgement of weekends: averages of your own days, weekdays against Saturdays and Sundays.",
            "Four weeks give 8 weekend days: one big meal or a day the band was off moves the weekend side a lot.",
            keys = listOf("Weekdays and weekends")),
    )
    const val PRIVACY = "The scale and the real burn (4.8): the waist measures and the height you type, and the weigh-ins you keep in the " +
        "trend although they were outside your routine, are kept on this phone in small files until you delete them or use Delete all " +
        "history. Weigh-ins, body fat, height and food from any app are read from Health Connect only to work the numbers out on this " +
        "phone; nothing is copied out or sent."
}

object ScalePart : OutPart {
    private var dir: File? = null
    private var lastKey: Any? = null
    private var lastAt = 0L

    override fun init(app: Context) {
        val d = File(app.filesDir, "scale")
        dir = d
        fun read(n: String) = try { File(d, n).takeIf { it.exists() }?.zText().orEmpty() } catch (_: Exception) { "" }
        val waists = ScaleMath.parseWaists(read("waist.csv"))
        val include = ScaleMath.parseInclude(read("include.csv"))
        Out.set { it.copy(scale = it.scale.copy(ready = true, waists = waists, include = include)) }
        ScaleNudge.init(app)
    }

    private fun write(name: String, text: String) {
        val d = dir ?: return
        try {
            d.mkdirs()
            val f = File(d, name)
            val tmp = File(d, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    /** Works everything out again (off the main thread) at most once a minute, when the days, the logs or the entries changed;
     *  Health Connect is read again every 15 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        lastAt = now
        val w = s.burn.ins?.weight
        val key = listOf(
            s.ins?.today, s.ins?.year?.size, s.ins?.year?.lastOrNull(), w?.weighs?.size, w?.latest, s.burn.ins?.food?.today, s.burn.target,
            s.out.scale.waists, s.out.scale.include, s.out.pref(ScaleKeys.R3_HEIGHT),
        )
        if (key == lastKey && s.out.scale.res != null && !ScaleWork.due(now)) return
        lastKey = key
        ScaleWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Switch && (c.key == ScaleKeys.R10_NUDGE || c.key == ScaleKeys.R3_NUDGE)) { ScaleNudge.arm(); return }
        if (c is OutCmd.Pref && c.key == ScaleKeys.R3_HEIGHT) { lastKey = null; return }
        if (c !is OutCmd.Scale) return
        val u = Out.state.scale
        when (val x = c.c) {
            is ScaleCmd.AddWaist -> waists((u.waists.filter { it.first != x.date } + (x.date to x.cm)).sortedBy { it.first })
            is ScaleCmd.RemoveWaist -> waists(u.waists.filter { it.first != x.date })
            is ScaleCmd.Height -> Out.setPref(ScaleKeys.R3_HEIGHT, x.cm?.let { Fmt.num(it, 1).replace(",", "") })
            is ScaleCmd.Include -> {
                val inc = if (x.on) u.include + x.t else u.include - x.t
                write("include.csv", ScaleMath.formatInclude(inc))
                Out.set { it.copy(scale = it.scale.copy(include = inc)) }
            }
            ScaleCmd.Cleared -> { lastKey = null; Out.set { it.copy(scale = ScaleUi(true)) }; ScaleNudge.arm() }
        }
        lastKey = null
        lastAt = 0L
    }

    private fun waists(l: List<Pair<LocalDate, Double>>) {
        write("waist.csv", ScaleMath.formatWaists(l))
        Out.set { it.copy(scale = it.scale.copy(waists = l)) }
    }

    override fun alarm(app: Context, i: android.content.Intent): Boolean = ScaleNudge.alarm(app, i)
}
