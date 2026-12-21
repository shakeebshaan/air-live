package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/*
 * Air Live 4.8 "Fat loss and food 2", fork F: food, cravings and medicines.
 * - R5 protein and water: Health Connect nutrition (protein grams) and hydration (litres) from any app, a day at a time,
 *   against targets you set (protein per kilo of your newest weigh-in), and the days hit this week.
 * - R6 meal clock: your first- and last-bite taps (L9) over 30 days: how regular they are, how far the eating window moves
 *   at weekends, the late-eating days this month, and a 7-day strip of meals beside the band's sleep and night heart rate.
 * - R7 craving log: one tap on "Craving"; when they come, and how they follow short nights, long fasts and stressed hours,
 *   each against how common that condition is in your days. A link, not a cause.
 * - R12 medicine and supplement log: items with their times and days, a dose log (taken, late, skipped, missed), counts,
 *   a count left with "running low", reminders you switch on. A plain log: no advice on doses or medicines. It stays on
 *   the phone, never in the quick log and never in an AI request; each item can be an experiment's habit (N1) and gets
 *   its heart curve (N9).
 * Pure logic here (JVM tests); the part, its files, reads and reminders in FoodAndroid.kt, the screens in ClearFood.kt.
 */

private const val DAY_MS = 86_400_000L
private const val HOUR_MS = 3_600_000L

/** The day an eating tap belongs to: before 04:00 it is the evening before. */
internal fun eatDayOf(ms: Long, zone: ZoneId): LocalDate {
    val z = Instant.ofEpochMilli(ms).atZone(zone)
    return if (z.hour < 4) z.toLocalDate().minusDays(1) else z.toLocalDate()
}

/** Minutes after [d]'s midnight (a tap after midnight that belongs to [d] passes 1440). */
internal fun minutesAfter(d: LocalDate, ms: Long, zone: ZoneId): Int =
    ((ms - d.atStartOfDay(zone).toInstant().toEpochMilli()) / 60_000L).toInt()

// ---------------------------------------------------------------- R5 protein and water

/** R5: one day's protein (g) and water (litres) from Health Connect, any app; null = nothing logged that day. */
data class FoodIntakeDay(val date: LocalDate, val protein: Double?, val water: Double?)

/**
 * R5, as read: every day of the last [FoodMath.INTAKE_DAYS] (oldest first), whether each read is allowed, and the apps that
 * wrote the records (their names on this phone).
 */
data class FoodIntake(
    val days: List<FoodIntakeDay> = emptyList(),
    val proteinOk: Boolean = false,
    val waterOk: Boolean = false,
    val proteinApps: List<String> = emptyList(),
    val waterApps: List<String> = emptyList(),
) {
    val any: Boolean get() = days.any { it.protein != null || it.water != null }
    fun on(d: LocalDate): FoodIntakeDay? = days.firstOrNull { it.date == d }
}

/** R5: this week (Monday to today): days with a record and days at or over the target, for each. */
data class FoodIntakeWeek(val proteinHit: Int, val proteinDays: Int, val waterHit: Int, val waterDays: Int)

// ---------------------------------------------------------------- R6 meal clock

/** R6: one eating day: first and last bite (minutes after its midnight; a last bite after midnight passes 1440), by tap kind. */
data class FoodEatDay(val date: LocalDate, val first: Int?, val last: Int?, val fromBites: Boolean)

/** The middle half of a set of clock times (minutes): its edges, middle and count. */
data class FoodSpread(val n: Int, val q1: Int, val q3: Int, val median: Int) {
    val width: Int get() = q3 - q1
}

/** R6 over the last 30 days. */
data class FoodMealClock(
    /** Days with a first and a last bite. */
    val days: Int,
    val first: FoodSpread?,
    val last: FoodSpread?,
    /** Weekend middle minus weekday middle (minutes, + = later at weekends); null = too few days on a side. */
    val weekendFirst: Int?,
    val weekendLast: Int?,
    val weekendDays: Int,
    val weekDays: Int,
    /** This month: days whose last bite came under 3 h before the band's sleep start that night, of the days with both. */
    val late: Int,
    val lateOf: Int,
    /** Days whose times came from meal taps (no first- or last-bite tap that day). */
    val fromMeals: Int,
)

/** R6 strip: one day from 05:00 to 05:00, its meals, the band's sleep at either end and the night's average heart rate. */
data class FoodStripDay(
    val date: LocalDate,
    val first: Long? = null,
    val last: Long? = null,
    val meals: List<Long> = emptyList(),
    /** The night that ended this morning (start, end ms). */
    val nightBefore: Pair<Long, Long>? = null,
    /** The night that starts this evening. */
    val nightAfter: Pair<Long, Long>? = null,
    /** The band's average heart rate over [nightAfter] (bpm). */
    val nightHr: Int? = null,
)

// ---------------------------------------------------------------- R7 cravings

/** R7: one condition, for the cravings and for your days: known = could be told, hits = the condition was true. */
data class FoodCraveCond(
    val key: String, val title: String, val after: String,
    val known: Int, val hits: Int, val baseKnown: Int, val baseHits: Int, val baseWord: String,
    /** The binomial chance check: how likely this many hits or more if cravings followed the condition no more than usual. */
    val p: Double?,
) {
    val share: Double? get() = if (known > 0) hits * 100.0 / known else null
    val base: Double? get() = if (baseKnown > 0) baseHits * 100.0 / baseKnown else null
    /** Clearly more often than usual: 10 points or more over the base rate and the chance check passes (p under 0.05). */
    val more: Boolean get() = share != null && base != null && share!! - base!! >= FoodMath.MORE_POINTS && (p ?: 1.0) < 0.05
}

data class FoodCravings(
    val total: Int,
    val today: Int,
    val week: Int,
    /** Cravings per clock hour (0 to 23) over the window. */
    val hours: List<Int>,
    val conds: List<FoodCraveCond>,
    /** Days the window covers. */
    val span: Int,
) {
    val enough: Boolean get() = total >= FoodMath.MIN_CRAVINGS
}

// ---------------------------------------------------------------- R12 medicines and supplements

enum class MedKind(val key: String, val word: String) {
    MED("med", "Medicine"), SUPP("supp", "Supplement");

    companion object { fun of(k: String) = entries.firstOrNull { it.key == k } }
}

/**
 * R12: one item you take. [times] = minutes of the day; [days] empty = every day; [left] = how many are left (each taken dose
 * lowers it), null = not counted; [remind] = a reminder at each time (off until you switch it on).
 */
data class MedItem(
    val id: Long, val name: String, val kind: MedKind, val times: List<Int>, val days: Set<DayOfWeek> = emptySet(),
    val left: Int? = null, val remind: Boolean = false,
) {
    val everyDay: Boolean get() = days.isEmpty() || days.size == 7
    fun on(d: LocalDate): Boolean = everyDay || d.dayOfWeek in days
    /** Doses planned a week. */
    val perWeek: Int get() = times.size * (if (everyDay) 7 else days.size)

    /** "08:00 and 20:00, every day" / "08:00, Mon, Wed, Fri". */
    val schedule: String
        get() = (if (times.isEmpty()) "No set time" else times.joinToString(", ") { Fmt.clock(it) }) + ", " +
            (if (everyDay) "every day" else DayOfWeek.entries.filter { it in days }.joinToString(", ") { MedMath.dayWord(it) })

    fun line(): String = listOf(id, kind.key, name, times.joinToString(";"), DayOfWeek.entries.filter { it in days }.joinToString(";") { "${it.value}" },
        left ?: "", if (remind) 1 else 0).joinToString("|")

    companion object {
        fun parse(s: String): MedItem? {
            val p = s.trim().split('|')
            if (p.size < 7) return null
            val id = p[0].toLongOrNull() ?: return null
            val name = MedMath.clean(p[2]) ?: return null
            val times = p[3].split(';').mapNotNull { it.toIntOrNull()?.takeIf { m -> m in 0..1439 } }.distinct().sorted()
            val days = p[4].split(';').mapNotNull { it.toIntOrNull()?.takeIf { d -> d in 1..7 }?.let(DayOfWeek::of) }.toSet()
            return MedItem(id, name, MedKind.of(p[1]) ?: MedKind.MED, times, days, p[5].toIntOrNull()?.coerceAtLeast(0), p[6] == "1")
        }
    }
}

/** R12: a dose taken (or skipped) at [t] for item [item]; [due] = the planned time it answers (null = an extra dose). */
data class MedDose(val t: Long, val item: Long, val taken: Boolean, val due: Long? = null) {
    fun line(): String = "$t,$item,${if (taken) "T" else "S"},${due ?: ""}"

    companion object {
        fun parse(s: String): MedDose? {
            val p = s.trim().split(',')
            if (p.size < 3) return null
            val t = p[0].toLongOrNull() ?: return null
            val item = p[1].toLongOrNull() ?: return null
            return MedDose(t, item, p[2] == "T", p.getOrNull(3)?.toLongOrNull())
        }
    }
}

enum class MedDoseState(val word: String) { OPEN("to take"), TAKEN("taken"), LATE("taken late"), SKIPPED("skipped"), MISSED("not logged") }

/** R12: one planned dose of a day and what happened to it. */
data class MedDue(val item: MedItem, val due: Long, val state: MedDoseState, val dose: MedDose?)

/** R12: one item over a span: planned doses whose time has come, taken (late among them), skipped, not logged; extras. */
data class MedCount(val item: MedItem, val planned: Int, val taken: Int, val late: Int, val skipped: Int, val missed: Int, val extra: Int)

/** What the 4.8 food screens draw (OutUi.food). */
data class FoodUi(
    val ready: Boolean = false,
    /** R5, read from Health Connect off the main thread (null = not read yet). */
    val intake: FoodIntake? = null,
    /** R6, worked out from the taps (null = not yet). */
    val clock: FoodMealClock? = null,
    val strip: List<FoodStripDay> = emptyList(),
    /** R7: the craving taps, oldest first, and what they follow (null = not worked out yet). */
    val cravings: List<Long> = emptyList(),
    val crave: FoodCravings? = null,
    /** R12: your items and the dose log (oldest first). */
    val items: List<MedItem> = emptyList(),
    val doses: List<MedDose> = emptyList(),
)

sealed interface FoodCmd {
    /** R7: a craving now. */
    data object Crave : FoodCmd
    data object UndoCrave : FoodCmd
    data class DeleteCrave(val t: Long) : FoodCmd
    /** R12: add an item (its id is given here). */
    data class AddItem(val name: String, val kind: MedKind, val times: List<Int>, val days: Set<DayOfWeek>, val left: Int?) : FoodCmd
    data class RemoveItem(val id: Long) : FoodCmd
    data class Remind(val id: Long, val on: Boolean) : FoodCmd
    data class SetLeft(val id: Long, val left: Int?) : FoodCmd
    /** R12: a dose of [item] taken or skipped now, answering [due] (null = the next one still to take today, else an extra). */
    data class Log(val item: Long, val taken: Boolean, val due: Long? = null) : FoodCmd
    data class DeleteDose(val t: Long) : FoodCmd
    /** R5: read Health Connect again now. */
    data object Read : FoodCmd
    /** Delete all data (Settings > Band and data) removed filesDir/food: drop this part's live state too. */
    data object Cleared : FoodCmd
}

/** Pref keys of the food part. */
object FoodKeys {
    /** R5: protein target in grams per kilo ("1.6"); none = grams shown without a target. */
    const val PER_KG = "r5.perkg"
    /** R5: water target in litres a day ("2.0"). */
    const val WATER = "r5.water"
}

// ---------------------------------------------------------------- the maths

object FoodMath {
    const val INTAKE_DAYS = 14
    const val CLOCK_DAYS = 30
    const val MIN_CLOCK = 7
    const val MIN_WEEKEND = 3
    const val MIN_WEEKDAYS = 5
    const val LATE_MIN = 180
    const val MIN_CRAVINGS = 10
    const val CRAVE_DAYS = 60
    const val SHORT_NIGHT = 360
    const val LONG_FAST_MIN = 300
    const val STRESS_HOUR = 5
    const val WORN_HOUR = 30
    const val MORE_POINTS = 10.0
    val PER_KG = listOf(0.8, 1.2, 1.6, 2.0)
    val WATER_L = listOf(1.5, 2.0, 2.5, 3.0)

    // ------------------------------------------------------------ R5

    /**
     * Records summed by the local day they start on, over the [INTAKE_DAYS] days to [today]; a null list stays "not allowed".
     * Critic C-42: two food apps often hold copies of the same meals in Health Connect, so a day is the biggest one app's
     * sum that day (as the weight screen's food reading, ScaleMath.hcFoodByDay), never the apps added together.
     */
    fun intake(water: List<TimedVal>?, protein: List<TimedVal>?, today: LocalDate, zone: ZoneId, names: (String) -> String = { it }): FoodIntake {
        val from = today.minusDays(INTAKE_DAYS - 1L)
        // round 5 C-123: by the day you live (the day end), as every other day number on the screens
        fun byDay(l: List<TimedVal>?): Map<LocalDate, Double> = l.orEmpty().groupBy { DayClock.dayOf(it.t, zone) }
            .filterKeys { !it.isBefore(from) && !it.isAfter(today) }
            .mapValues { (_, v) -> v.groupBy { it.origin }.values.maxOf { r -> r.sumOf { it.v } } }.filterValues { it > 0 }
        val p = byDay(protein)
        val w = byDay(water)
        val days = (0 until INTAKE_DAYS).map { from.plusDays(it.toLong()) }.map { d -> FoodIntakeDay(d, p[d], w[d]) }
        fun apps(l: List<TimedVal>?) = l.orEmpty().filter { !it.t.atZone(zone).toLocalDate().isBefore(from) }.map { names(it.origin) }.distinct().sorted()
        return FoodIntake(days, protein != null, water != null, apps(protein), apps(water))
    }

    /** Protein target in grams a day: [perKg] x your newest weigh-in; null without either. */
    fun proteinTarget(perKg: Double?, kg: Double?): Double? = if (perKg == null || kg == null || kg <= 0) null else perKg * kg

    /** Monday to [today]: days with a record, and days at or over the target (no target = no hits counted). */
    fun week(i: FoodIntake, today: LocalDate, protein: Double?, water: Double?): FoodIntakeWeek {
        val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val days = i.days.filter { !it.date.isBefore(mon) && !it.date.isAfter(today) }
        val pd = days.mapNotNull { it.protein }
        val wd = days.mapNotNull { it.water }
        return FoodIntakeWeek(protein?.let { t -> pd.count { it >= t } } ?: 0, pd.size, water?.let { t -> wd.count { it >= t - 1e-9 } } ?: 0, wd.size)
    }

    fun parseTarget(v: String?, allowed: List<Double>): Double? = v?.toDoubleOrNull()?.takeIf { t -> allowed.any { abs(it - t) < 1e-6 } }

    // ------------------------------------------------------------ R6

    /**
     * R6: each eating day's first and last bite from your first- and last-bite taps; a day with neither uses its meal taps
     * (the first and the last of them). A tap before 04:00 belongs to the evening before.
     */
    fun eatDays(marks: List<FastMark>, meals: List<Long>, zone: ZoneId, from: LocalDate, to: LocalDate): List<FoodEatDay> {
        val byMark = marks.groupBy { eatDayOf(it.t, zone) }
        val byMeal = meals.groupBy { eatDayOf(it, zone) }
        val out = ArrayList<FoodEatDay>()
        var d = from
        while (!d.isAfter(to)) {
            val m = byMark[d].orEmpty()
            if (m.isNotEmpty()) {
                val f = m.filter { it.first }.minOfOrNull { it.t }
                val l = m.filter { !it.first }.maxOfOrNull { it.t }
                out += FoodEatDay(d, f?.let { minutesAfter(d, it, zone) }, l?.let { minutesAfter(d, it, zone) }, true)
            } else byMeal[d]?.takeIf { it.isNotEmpty() }?.let { t ->
                out += FoodEatDay(d, minutesAfter(d, t.min(), zone), minutesAfter(d, t.max(), zone), false)
            }
            d = d.plusDays(1)
        }
        return out
    }

    /** The middle half (linear between ranks) of [v]; null under [min] values. */
    fun spread(v: List<Int>, min: Int = MIN_CLOCK): FoodSpread? {
        if (v.size < min) return null
        val s = v.sorted()
        fun q(p: Double): Int {
            val x = p * (s.size - 1)
            val i = x.toInt()
            val f = x - i
            return if (i + 1 < s.size) (s[i] + f * (s[i + 1] - s[i])).roundToInt() else s[i]
        }
        return FoodSpread(s.size, q(0.25), q(0.75), q(0.5))
    }

    fun median(v: List<Int>): Int? = spread(v, 1)?.median

    /**
     * R6 over the [CLOCK_DAYS] days to [today]: the spread of first and last bites, the weekend shift (weekend middle minus
     * weekday middle) and this month's late days: a last bite under [LATE_MIN] minutes before the band's sleep start that
     * night ([sleepStart] = the start of the night that begins on that evening, ms).
     */
    fun clock(days: List<FoodEatDay>, today: LocalDate, sleepStart: (LocalDate) -> Long?, zone: ZoneId): FoodMealClock {
        val win = days.filter { !it.date.isBefore(today.minusDays(CLOCK_DAYS - 1L)) && !it.date.isAfter(today) }
        val both = win.filter { it.first != null && it.last != null }
        fun weekend(d: FoodEatDay) = d.date.dayOfWeek == DayOfWeek.SATURDAY || d.date.dayOfWeek == DayOfWeek.SUNDAY
        val we = both.filter(::weekend)
        val wd = both.filter { !weekend(it) }
        fun shift(f: (FoodEatDay) -> Int?): Int? {
            if (we.size < MIN_WEEKEND || wd.size < MIN_WEEKDAYS) return null
            val a = median(we.mapNotNull(f)) ?: return null
            val b = median(wd.mapNotNull(f)) ?: return null
            return a - b
        }
        val month = today.withDayOfMonth(1)
        var late = 0
        var lateOf = 0
        for (d in win) {
            if (d.date.isBefore(month) || d.last == null) continue
            val start = sleepStart(d.date) ?: continue
            val lastMs = d.date.atStartOfDay(zone).toInstant().toEpochMilli() + d.last * 60_000L
            lateOf++
            if (start - lastMs < LATE_MIN * 60_000L) late++
        }
        return FoodMealClock(both.size, spread(both.mapNotNull { it.first }), spread(both.mapNotNull { it.last }), shift { it.first }, shift { it.last },
            we.size, wd.size, late, lateOf, both.count { !it.fromBites })
    }

    /** "08:10" for a minute that may pass midnight (a last bite at 1470 = 00:30). */
    fun clockOf(min: Int): String = Fmt.clock(Math.floorMod(min, 1440))

    /** "1 h 10 m later" / "25 min earlier" / "the same". */
    fun shiftWords(min: Int): String = when {
        abs(min) < 5 -> "about the same"
        min > 0 -> "${Fmt.dur(min)} later"
        else -> "${Fmt.dur(-min)} earlier"
    }

    /** The band's average heart rate over [from]..[to] from its minutes (worn minutes only; under 30 = null). */
    fun nightHr(from: Long, to: Long, mins: Map<LocalDate, Minutes>, zone: ZoneId): Int? {
        var sum = 0L
        var n = 0
        var t = from - Math.floorMod(from, 60_000L)
        while (t < to) {
            // C-50 f: the minute's slot in its day (minutes since midnight), right on a clock-change night too
            val (d, i) = WallClock.slot(t, zone)
            val m = mins[d]
            if (m != null && i < m.size && m.hr[i] > 0) { sum += m.hr[i]; n++ }
            t += 60_000L
        }
        return if (n < 30) null else (sum.toDouble() / n).roundToInt()
    }

    /** R6 strip: the last 7 days to [today], oldest first. [nights] = the band's main sleeps (start, end). */
    fun strip(
        marks: List<FastMark>, meals: List<Long>, nights: List<Pair<Long, Long>>, mins: Map<LocalDate, Minutes>, today: LocalDate, zone: ZoneId,
    ): List<FoodStripDay> = (6 downTo 0).map { k ->
        val d = today.minusDays(k.toLong())
        val a = d.atTime(5, 0).atZone(zone).toInstant().toEpochMilli()
        val b = a + DAY_MS
        val m = marks.filter { it.t in a until b }
        val before = nights.filter { it.second in (a - 12 * HOUR_MS)..(a + 14 * HOUR_MS) && it.first < a + 6 * HOUR_MS }.maxByOrNull { it.second - it.first }
        val after = nights.filter { it.first in (a + 12 * HOUR_MS) until (b + 4 * HOUR_MS) }.maxByOrNull { it.second - it.first }
        FoodStripDay(
            d, m.filter { it.first }.minOfOrNull { it.t }, m.filter { !it.first }.maxOfOrNull { it.t }, meals.filter { it in a until b }.sorted(),
            before, after, after?.let { nightHr(it.first, it.second, mins, zone) },
        )
    }

    /** The start of the main sleep that begins on [d]'s evening (18:00 to 06:00 next morning), from the band's nights. */
    fun sleepStartOn(d: LocalDate, nights: List<Pair<Long, Long>>, zone: ZoneId): Long? {
        val a = d.atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        return nights.filter { it.first in a until a + 12 * HOUR_MS }.maxByOrNull { it.second - it.first }?.first
    }

    // ------------------------------------------------------------ R7

    /**
     * R7 over the [CRAVE_DAYS] days to [now]. Each condition is judged the same way for a craving and for your days:
     * - a short night: the band's main night that ended that morning was under 6 h asleep ([asleep] by date; days with a
     *   night only), against the share of your days that followed one;
     * - a long fast: 5 h or more since the last bite, meal tap or typed food ([eats]), told only with something eaten in the
     *   24 h before; against every full hour 08:00 to 21:00 of the days with an eating tap;
     * - a stressed hour: [STRESS_HOUR] or more stressed minutes in the hour before ([stressIn] gives stressed and worn
     *   minutes of an hour ending at a time; under [WORN_HOUR] worn = not known), against every full hour 08:00 to 21:00.
     */
    fun cravings(
        taps: List<Long>, now: Long, zone: ZoneId, asleep: Map<LocalDate, Int>, eats: List<Long>,
        stressIn: (Long) -> Pair<Int, Int>?,
    ): FoodCravings {
        val from = now - CRAVE_DAYS * DAY_MS
        val win = taps.filter { it in from..now }.sorted()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val mon = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val hours = IntArray(24)
        for (t in win) hours[Instant.ofEpochMilli(t).atZone(zone).hour]++
        val firstDay = Instant.ofEpochMilli(win.firstOrNull() ?: now).atZone(zone).toLocalDate()
        val days = generateSequence(firstDay) { it.plusDays(1) }.takeWhile { !it.isAfter(today) }.toList()
        val sortedEats = eats.sorted()

        // short nights
        fun short(d: LocalDate): Boolean? = asleep[d]?.let { it < SHORT_NIGHT }
        val cShort = win.mapNotNull { short(Instant.ofEpochMilli(it).atZone(zone).toLocalDate()) }
        val bShort = days.mapNotNull(::short)

        // long fasts
        fun fasting(t: Long): Boolean? {
            val i = lastBefore(sortedEats, t) ?: return null
            val gap = t - sortedEats[i]
            return if (gap > DAY_MS) null else gap >= LONG_FAST_MIN * 60_000L
        }
        val eatDays = sortedEats.map { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }.toSet()
        val samples = days.flatMap { d -> (8..21).map { h -> d.atTime(h, 0).atZone(zone).toInstant().toEpochMilli() }.filter { it <= now } }
        val cFast = win.mapNotNull(::fasting)
        val bFast = samples.filter { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() in eatDays }.mapNotNull(::fasting)

        // stressed hours
        fun stressed(t: Long): Boolean? = stressIn(t)?.takeIf { it.second >= WORN_HOUR }?.let { it.first >= STRESS_HOUR }
        val cStress = win.mapNotNull(::stressed)
        val bStress = samples.mapNotNull(::stressed)

        fun cond(key: String, title: String, after: String, c: List<Boolean>, b: List<Boolean>, baseWord: String): FoodCraveCond {
            val hits = c.count { it }
            val base = if (b.isEmpty()) null else b.count { it }.toDouble() / b.size
            return FoodCraveCond(key, title, after, c.size, hits, b.size, b.count { it }, baseWord, base?.let { binomUpper(hits, c.size, it) })
        }
        return FoodCravings(
            win.size, win.count { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() == today },
            win.count { !Instant.ofEpochMilli(it).atZone(zone).toLocalDate().isBefore(mon) }, hours.toList(),
            listOf(
                cond("short", "After a night under 6 h", "come after nights under 6 hours", cShort, bShort, "of your days follow one"),
                cond("fast", "After 5 h or more without food", "come 5 hours or more after you last ate", cFast, bFast, "of your waking hours are that far from food"),
                cond("stress", "In a stressed hour", "come after a stressed hour", cStress, bStress, "of your waking hours are stressed"),
            ),
            days.size,
        )
    }

    /** The index of the last value in [sorted] at or before [t]; null = none. */
    private fun lastBefore(sorted: List<Long>, t: Long): Int? {
        var lo = 0
        var hi = sorted.size - 1
        var ans: Int? = null
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] <= t) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }

    /** P(X >= k) for X ~ Binomial(n, p): exact, summed in logs. */
    fun binomUpper(k: Int, n: Int, p: Double): Double? {
        if (n <= 0) return null
        if (k <= 0) return 1.0
        if (p <= 0.0) return 0.0
        if (p >= 1.0) return 1.0
        var sum = 0.0
        for (i in k..n) sum += exp(lnChoose(n, i) + i * ln(p) + (n - i) * ln(1 - p))
        return sum.coerceIn(0.0, 1.0)
    }

    private fun lnChoose(n: Int, k: Int): Double {
        var s = 0.0
        for (i in 1..k) s += ln((n - k + i).toDouble()) - ln(i.toDouble())
        return s
    }

    /** "68 % of cravings come after nights under 6 hours; 30 % of your days follow one (19 cravings)". */
    fun condLine(c: FoodCraveCond): String? {
        val s = c.share ?: return null
        val b = c.base ?: return null
        return "${Fmt.share(s)} of cravings ${c.after}; ${Fmt.share(b)} ${c.baseWord} (${c.known} cravings, ${c.baseKnown} ${if (c.key == "short") "days" else "hours"})"
    }

    /** Remove the newest craving (Undo). */
    fun undo(taps: List<Long>): List<Long> = if (taps.isEmpty()) taps else taps.dropLast(1)

    fun cravingsText(taps: List<Long>): String = taps.joinToString("") { "$it\n" }
    fun parseCravings(s: String): List<Long> = s.lineSequence().mapNotNull { it.trim().toLongOrNull() }.toList().sorted()

    /** N1 / N9 hooks: each item's name and the times its doses were taken (oldest first). */
    fun doseTimes(u: FoodUi): Map<String, List<Long>> =
        u.items.associate { i -> i.name to u.doses.filter { it.item == i.id && it.taken }.map { it.t }.sorted() }
}

object MedMath {
    const val NAME_LEN = 30
    /** A dose taken this long after its time is late (minutes). */
    const val LATE_MIN = 60
    /** A planned dose with nothing logged this long after its time is "not logged" (minutes). */
    const val MISSED_MIN = 180
    /** A taken dose with no planned time is matched to a planned one this close (minutes). */
    const val MATCH_MIN = 180
    const val LOW_DAYS = 7
    const val MAX_ITEMS = 20
    /** The preset times on the add form: morning, midday, evening, bedtime. */
    val TIMES = listOf(8 * 60 to "Morning 08:00", 13 * 60 to "Midday 13:00", 19 * 60 to "Evening 19:00", 22 * 60 to "Bedtime 22:00")

    /** Letters, digits, spaces and a few marks, [NAME_LEN] characters at most; null when nothing is left. */
    fun clean(raw: String): String? =
        raw.filter { it.isLetterOrDigit() || it == ' ' || it in "-.'%/+" }.replace(Regex(" +"), " ").trim().take(NAME_LEN).trim().ifEmpty { null }

    fun dayWord(d: DayOfWeek): String = d.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.UK)

    /** The planned times of [i] on [d] (ms), in order. */
    fun dueOn(i: MedItem, d: LocalDate, zone: ZoneId): List<Long> =
        if (!i.on(d)) emptyList() else i.times.map { WallClock.at(d, it, zone) } // C-50 f: the wall-clock time on a clock-change day too

    /**
     * [d]'s planned doses of every item and what happened to each: a dose logged for that time; else a taken dose with no
     * planned time within [MATCH_MIN] minutes (the nearest, each used once); taken over [LATE_MIN] minutes after = late;
     * nothing [MISSED_MIN] minutes after = not logged; else still to take.
     */
    fun day(items: List<MedItem>, doses: List<MedDose>, d: LocalDate, now: Long, zone: ZoneId): List<MedDue> {
        val out = ArrayList<MedDue>()
        for (i in items) {
            val mine = doses.filter { it.item == i.id }
            val used = HashSet<Long>()
            for (due in dueOn(i, d, zone)) {
                val exact = mine.firstOrNull { it.due == due }
                val dose = exact ?: mine.filter { it.due == null && it.taken && it.t !in used && abs(it.t - due) <= MATCH_MIN * 60_000L }.minByOrNull { abs(it.t - due) }
                dose?.let { used += it.t }
                val state = when {
                    dose == null -> if (now > due + MISSED_MIN * 60_000L) MedDoseState.MISSED else MedDoseState.OPEN
                    !dose.taken -> MedDoseState.SKIPPED
                    dose.t - due > LATE_MIN * 60_000L -> MedDoseState.LATE
                    else -> MedDoseState.TAKEN
                }
                out += MedDue(i, due, state, dose)
            }
        }
        return out.sortedWith(compareBy({ it.due }, { it.item.name }))
    }

    /** The planned time a tap on [item] now answers: its earliest dose today still to take or not logged; null = an extra. */
    fun nextFor(item: MedItem, doses: List<MedDose>, now: Long, zone: ZoneId): Long? {
        val d = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return day(listOf(item), doses, d, now, zone).firstOrNull { it.state == MedDoseState.OPEN || it.state == MedDoseState.MISSED }?.due
    }

    /** Each item from [from] to [now]: planned doses whose time has come and what happened to them, and extra doses. */
    fun count(items: List<MedItem>, doses: List<MedDose>, from: LocalDate, now: Long, zone: ZoneId): List<MedCount> {
        val to = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val days = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.toList()
        val fromMs = from.atStartOfDay(zone).toInstant().toEpochMilli()
        return items.map { i ->
            val due = days.flatMap { day(listOf(i), doses, it, now, zone) }.filter { it.due <= now }
            val matched = due.mapNotNull { it.dose?.t }.toSet()
            val extra = doses.count { it.item == i.id && it.taken && it.t in fromMs..now && it.t !in matched }
            MedCount(i, due.size, due.count { it.state == MedDoseState.TAKEN || it.state == MedDoseState.LATE }, due.count { it.state == MedDoseState.LATE },
                due.count { it.state == MedDoseState.SKIPPED }, due.count { it.state == MedDoseState.MISSED }, extra)
        }
    }

    /** Days the count left lasts at the planned rate; null = not counted or no plan. */
    fun daysLeft(i: MedItem): Int? {
        val left = i.left ?: return null
        if (i.perWeek <= 0) return null
        return (left * 7.0 / i.perWeek).toInt()
    }

    fun low(i: MedItem): Boolean = daysLeft(i)?.let { it <= LOW_DAYS } == true

    /** The next planned time after [now] of an item with its reminder on and nothing logged for it yet (8 days ahead). */
    fun nextReminder(items: List<MedItem>, doses: List<MedDose>, now: Long, zone: ZoneId): Long? {
        val on = items.filter { it.remind && it.times.isNotEmpty() }
        if (on.isEmpty()) return null
        val d0 = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val logged = doses.mapNotNull { it.due }.toSet()
        for (k in 0..8L) {
            val d = d0.plusDays(k)
            val t = on.flatMap { dueOn(it, d, zone) }.filter { it > now && it !in logged }.minOrNull()
            if (t != null) return t
        }
        return null
    }

    /**
     * Round 8 C-177: how late a reminder still shows. The alarm is inexact (no exact-alarm permission): Android 12 and later
     * may deliver it up to about an hour late, Doze and battery saver later still. Before, a dose more than 30 minutes past
     * its time when the alarm came was dropped without a word (an 08:00 dose at 08:40).
     */
    const val LATE_MAX_MIN = 120

    /** Round 8 C-177: up to this late, a reminder reads as on time (the inexact alarm's usual few minutes). */
    const val ON_TIME_MIN = 5

    /**
     * The reminding items' doses due with nothing logged, what a reminder shows: up to now + 1 min. Round 8 C-177: from the
     * last reminder's reach ([since], exclusive, so none shows twice), at most [LATE_MAX_MIN] back: a late alarm shows every
     * dose it held back (round 7 kept only the last 30 minutes and dropped the rest without a word). Round 9 C-179: older
     * ones show in [missed]'s one line.
     */
    fun dueNow(
        items: List<MedItem>, doses: List<MedDose>, now: Long, zone: ZoneId, since: Long? = null, onSince: Map<Long, Long> = emptyMap(),
    ): List<MedDue> {
        val d = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val from = maxOf(now - LATE_MAX_MIN * 60_000L, (since ?: Long.MIN_VALUE / 2) + 1)
        return listOf(d.minusDays(1), d).flatMap { day(items.filter { it.remind }, doses, it, now, zone) }
            .filter { it.dose == null && it.due in from..(now + 60_000L) && reminded(it, onSince, now) }
    }

    /** Round 10 P-130: [due] is at or after its item's reminder start ([remindFrom]; [onSince] the kept starts by id). */
    private fun reminded(due: MedDue, onSince: Map<Long, Long>, now: Long): Boolean =
        remindFrom(due.item, onSince[due.item.id], now)?.let { due.due >= it } ?: true

    /** Round 10 P-130: the pref keeping when item [id]'s reminder was switched on (or the item added). */
    fun fromKey(id: Long): String = "food.remindFrom.$id"

    /** Round 10 P-130: an id this large is MedMath.add's clock time (the item's creation), from 2017 on. */
    const val CREATED_MIN = 1_500_000_000_000L

    /**
     * Round 10 P-130: since when [i]'s reminder runs: [kept] (its [fromKey] pref), else its id when that is a creation time
     * not after [now] (MedMath.add uses now), else null (no start known: every planned time counts, as before).
     */
    fun remindFrom(i: MedItem, kept: Long?, now: Long): Long? = kept ?: i.id.takeIf { it in CREATED_MIN..now }

    /** Round 8 C-177: what a reminder run covers up to ([dueNow]'s end), kept as the next run's [dueNow] since. */
    fun reach(now: Long): Long = now + 60_000L

    /** Round 9 C-179: how far back the missed line looks (the phone off for days: one line, never a flood). */
    const val MISSED_DAYS = 7L

    /**
     * Round 9 C-179: the reminding items' doses with nothing logged that [dueNow] no longer shows: due after the last run's
     * reach ([since], exclusive) and more than [LATE_MAX_MIN] before [now] (Android held the alarm back over 2 h, or the
     * phone was off). Round 8 dropped them without a word; now they show as ONE line ([missedText]), never a card each, and
     * never twice (the next run's [since] is past them). No reach kept yet (the first run after the update): none, as it
     * cannot tell what an older build already reminded. Round 10 P-130: never a dose due before its item's reminder was
     * on ([onSince] / [remindFrom]: an item added at 13:00 with an 08:00 time, a reminder switched back on after days off).
     */
    fun missed(items: List<MedItem>, doses: List<MedDose>, now: Long, zone: ZoneId, since: Long?, onSince: Map<Long, Long> = emptyMap()): List<MedDue> {
        if (since == null) return emptyList()
        val to = now - LATE_MAX_MIN * 60_000L
        val from = maxOf(since + 1, now - MISSED_DAYS * 86_400_000L)
        if (from >= to) return emptyList()
        val on = items.filter { it.remind }
        val last = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        return generateSequence(Instant.ofEpochMilli(from).atZone(zone).toLocalDate()) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }
            .flatMap { day(on, doses, it, now, zone) }.filter { it.dose == null && it.due >= from && it.due < to && reminded(it, onSince, now) }
            .sortedBy { it.due }.toList()
    }

    /**
     * Round 9 C-179: the one missed line's title and text ("2 doses missed" / "Made-up tablet 06:00, Iron 06:00: no reminder
     * came in time ..."), the first three named, a day other than [now]'s with its weekday; null when none. Round 10 C-181:
     * Medicines logs today's doses only, so a line naming an earlier day's dose no longer sends them there to log it: "Open
     * Medicines to log today's; earlier ones stay as missed", or, with no dose of today's, "It stays as missed" / "They stay
     * as missed". The fixed words in their language ([w], Lang.words: Hindi, Telugu, Urdu); names and times as written.
     */
    fun missedText(m: List<MedDue>, now: Long, zone: ZoneId, w: Words? = null): Pair<String, String>? {
        if (m.isEmpty()) return null
        fun t(en: String): String = w?.get(en) ?: en
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        fun dayOf(d: MedDue): LocalDate = Instant.ofEpochMilli(d.due).atZone(zone).toLocalDate()
        fun one(d: MedDue): String = Instant.ofEpochMilli(d.due).atZone(zone).let { at ->
            "${d.item.name} " + (if (at.toLocalDate() == today) "" else Fmt.weekday(at.toLocalDate()) + " ") + Fmt.clock(at.toLocalTime())
        }
        val more = m.size - 3
        val names = m.take(3).joinToString(", ") { one(it) } + if (more > 0) " " + t("and N more").replace("N", "$more") else ""
        val title = if (m.size == 1) t("1 dose missed") else "${m.size} " + t("doses missed")
        val earlier = m.count { dayOf(it) != today }
        val end = when {
            earlier == 0 -> t(if (m.size == 1) "Open Medicines to log it." else "Open Medicines to log them.")
            earlier < m.size -> t("Open Medicines to log today's; earlier ones stay as missed.")
            else -> t(if (m.size == 1) "It stays as missed: Medicines logs today's doses only." else "They stay as missed: Medicines logs today's doses only.")
        }
        return title to "$names: " + t("no reminder came in time (the phone was off or Android held it back).") + " " + end
    }

    /** Round 8 C-177: a reminder's line: how late it comes when Android held the alarm back past [ON_TIME_MIN]. */
    fun remindText(due: Long, now: Long): String {
        val late = ((now - due) / 60_000L).toInt()
        return if (late <= ON_TIME_MIN) "The reminder you set. Taken or Skip logs it."
        else "The reminder you set, ${Fmt.dur(late)} late: Android held it back. Taken or Skip logs it."
    }

    /** [items] with [id]'s count lowered by one for a taken dose (raised again when one is deleted). */
    fun countDose(items: List<MedItem>, id: Long, taken: Boolean, delta: Int): List<MedItem> =
        if (!taken) items else items.map { if (it.id == id && it.left != null) it.copy(left = (it.left + delta).coerceAtLeast(0)) else it }

    /** A new item, or null when the name is empty, taken (any case) or the list is full. */
    fun add(items: List<MedItem>, id: Long, raw: String, kind: MedKind, times: List<Int>, days: Set<DayOfWeek>, left: Int?): MedItem? {
        val n = clean(raw) ?: return null
        if (items.size >= MAX_ITEMS || items.any { it.name.equals(n, ignoreCase = true) }) return null
        return MedItem(id, n, kind, times.filter { it in 0..1439 }.distinct().sorted(), if (days.size == 7) emptySet() else days, left?.coerceIn(0, 9999))
    }

    fun itemsText(l: List<MedItem>): String = l.joinToString("") { it.line() + "\n" }
    fun parseItems(s: String): List<MedItem> = s.lineSequence().mapNotNull { MedItem.parse(it) }.toList()
    fun dosesText(l: List<MedDose>): String = l.joinToString("") { it.line() + "\n" }
    fun parseDoses(s: String): List<MedDose> = s.lineSequence().mapNotNull { MedDose.parse(it) }.toList().sortedBy { it.t }

    /** "9 of 10 taken this week, 1 late" for one count. */
    fun countWords(c: MedCount): String = when {
        c.planned == 0 && c.extra == 0 -> "Nothing planned so far this week"
        c.planned == 0 -> "${c.extra} taken this week"
        else -> "${c.taken} of ${c.planned} taken this week" + listOfNotNull(
            c.late.takeIf { it > 0 }?.let { "$it late" }, c.skipped.takeIf { it > 0 }?.let { "$it skipped" },
            c.missed.takeIf { it > 0 }?.let { "$it not logged" }, c.extra.takeIf { it > 0 }?.let { "$it extra" },
        ).joinToString("") { ", $it" }
    }
}

/** The 4.6 trust layer's lists for the food screens, and the privacy paragraph. */
object FoodText {
    const val PRIVACY = "Food, cravings and medicines (4.8): your craving taps, the medicines and supplements you add (name, times, days, " +
        "the count left, reminders) and each dose you log are kept on this phone in private storage, in three small files, until " +
        "you delete them or use Delete all history. They are never written to the quick log and never part of an AI request. Protein, " +
        "water and the meal clock are worked out on this phone from Health Connect and your own taps, and nothing is kept from them."
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "A log of the medicines and supplements you take" to "a log you keep",
        "Reminders at the times you set for each medicine or supplement" to "a reminder you set",
    )
    val NUMS: List<Num> = listOf(
        Num("intake", Src.PHONE, listOf("Protein and water from the apps you log food and drink in"),
            "Not what you ate or drank: only what an app saved to Health Connect, summed by day.",
            "A day you did not log reads as nothing logged, never as zero; targets are the ones you set.", keys = listOf("Protein and water")),
        Num("mealClock", Src.WORKED, listOf("How regular your first and last bites are"),
            "Not your meal times: the times you tapped first and last bite (or a meal), spread over 30 days.",
            "A day you forgot to tap is missing, and a tap made late moves the clock.", keys = listOf("Meal clock")),
        Num("cravings", Src.WORKED, listOf("When your cravings come, and what they follow"),
            "Not a cause: how often your craving taps follow a short night, a long fast or a stressed hour, against how common each is.",
            "Rests on your taps; a craving you did not tap is missing, and few cravings make the shares jump.", keys = listOf("Cravings")),
    )
}
