package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.random.Random

/*
 * Air Live 4.14b, fork B: the games that run through the day and the Games place.
 * - X1 carb-burn raids: every waking hour is a slot; a raid (5+ minutes in a row in heart zone 3 or above, or a logged
 *   circuit) fills the hour it starts in. Each raid's carbohydrate is an ESTIMATE RANGE: band calories (Health Connect, else
 *   Keytel's heart-rate formula ±20 %) times the published carbohydrate share for its heart rate reserve (Romijn et al. 1993;
 *   Brooks and Mercier 1994, averages, ±0.15 of the share), ÷ 4. Never a store, a percent full or "used up".
 * - X2 fasted zone quest: while the L9 fasting clock runs, a quest for 20 / 30 / 45 minutes in the L7 fat-burn band, with the
 *   fat share (1 − the carbohydrate share above) as a range, by heart zone, a published average, not measured in you.
 * - X9 move bingo: a 3 × 3 checklist of tasks drawn from a fixed pool by a shuffle seeded with the date; each is ticked only by
 *   a sensor or a log the app already has; a task whose source this phone lacks is never drawn. Lines and full cards kept.
 * - X10 daily target: your active minutes against your usual for the weekday (Usual8: the median of the same weekday over 8
 *   weeks, the middle half as the spread); reached before the clock time you usually reach it = "Ahead of your usual time".
 * Fixed, written-out sums only. This file is pure (JVM tests in DayGamesTest); the part in DayGamesAndroid.kt, the screens in
 * ClearDayGames.kt. Minute-level counts are clock minutes from the date's midnight; since 5.2 V10 (B11) a day is the day you
 * lived (DayClock.padded: the minutes before the day's end belong to the day before, and the day runs on past 24:00 to it).
 */

// ---------------------------------------------------------------- the crossover curve (X1, X2)

/**
 * The share of energy from carbohydrate by the percent of heart rate reserve used: the published crossover curve (Romijn et
 * al. 1993; Brooks and Mercier 1994), averages of trained adults, with straight lines between them, each ±0.15 of the share.
 */
object Substrate {
    val CURVE: List<Pair<Double, Double>> = listOf(30.0 to 0.15, 50.0 to 0.40, 65.0 to 0.55, 80.0 to 0.75, 90.0 to 0.90)
    const val SHARE_PM = 0.15
    /** Keytel's heart-rate formula is taken as ±20 %. */
    const val KEYTEL_PM = 0.20
    const val CARB_KCAL_G = 4.0
    const val SOURCE = "Romijn et al. 1993; Brooks and Mercier 1994"

    /** The middle of the carbohydrate share at [hrr] % of heart rate reserve (0..1). */
    fun carb(hrr: Double): Double {
        val c = CURVE
        if (hrr <= c.first().first) return c.first().second
        if (hrr >= c.last().first) return c.last().second
        for (i in 1 until c.size) {
            val (x1, y1) = c[i]
            if (hrr <= x1) {
                val (x0, y0) = c[i - 1]
                return y0 + (y1 - y0) * (hrr - x0) / (x1 - x0)
            }
        }
        return c.last().second
    }

    /** The carbohydrate share as a range: the curve ±0.15, held to 0..1. */
    fun carbRange(hrr: Double): Pair<Double, Double> = carb(hrr).let { (it - SHARE_PM).coerceIn(0.0, 1.0) to (it + SHARE_PM).coerceIn(0.0, 1.0) }

    /** The fat share as a range: 1 − the carbohydrate range. */
    fun fatRange(hrr: Double): Pair<Double, Double> = carbRange(hrr).let { (1 - it.second) to (1 - it.first) }
}

// ---------------------------------------------------------------- X1 carb-burn raids

enum class KcalFrom(val words: String) {
    BAND("your band's calories in Health Connect"),
    KEYTEL("Keytel's heart-rate formula, ±20 %"),
}

/**
 * One raid: minutes [start] to [end] (exclusive) of the day, a logged [circuit] or found in the band's minutes, the hour it
 * fills ([slot]), its average heart rate and highest zone (null = no readings), its energy and where that came from, and the
 * carbohydrate estimate range in grams (null = not known, [why] says what is missing).
 */
data class Raid(
    val start: Int, val end: Int, val circuit: Boolean, val slot: Int,
    val avgBpm: Int? = null, val topZone: Int? = null, val kcal: Double? = null, val from: KcalFrom? = null,
    val carbLo: Double? = null, val carbHi: Double? = null, val why: String? = null,
) {
    val minutes: Int get() = end - start
}

/** Energy a minute for the raids: the band's calories by the minute (NaN = none), else Keytel's inputs. */
class RaidEnergy(val band: DoubleArray? = null, val kg: Double? = null, val age: Int? = null, val male: Boolean? = null) {
    val keytel: Boolean get() = kg != null && age != null && male != null
}

/**
 * A day's board: the waking hours ([slots], hour of the day), where its wake and bed came from, the raids, zone 3's lowest
 * bpm, the day's carbohydrate range over the raids that have one ([noGrams] raids without), and the minute it was worked out to.
 */
data class RaidBoard(
    val date: LocalDate, val slots: List<Int>, val wake: Int, val bed: Int, val wakeFrom: String, val bedFrom: String,
    val raids: List<Raid>, val z3: Int, val carbLo: Double?, val carbHi: Double?, val noGrams: Int, val upTo: Int,
) {
    val filled: Set<Int> get() = raids.map { it.slot }.filter { it in slots }.toSet()
    val full: Boolean get() = slots.isNotEmpty() && filled.size >= slots.size
}

// ---------------------------------------------------------------- X2 fasted zone quest

/** A quest: started at [start] (epoch ms) for [target] minutes; [pauses] (from, to; to null = paused now); [end] = over. */
data class QuestRun(val start: Long, val target: Int, val pauses: List<Pair<Long, Long?>> = emptyList(), val end: Long? = null) {
    val paused: Boolean get() = end == null && pauses.isNotEmpty() && pauses.last().second == null

    fun line(): String = listOf(start, target, pauses.joinToString(";") { "${it.first}-${it.second ?: ""}" }, end ?: "").joinToString(",")

    companion object {
        fun parse(s: String?): QuestRun? {
            val p = s?.trim()?.split(',') ?: return null
            if (p.size < 4) return null
            val start = p[0].toLongOrNull() ?: return null
            val target = p[1].toIntOrNull()?.takeIf { it in 1..240 } ?: return null
            val pauses = p[2].split(';').filter { it.isNotBlank() }.mapNotNull { e ->
                val a = e.substringBefore('-').toLongOrNull() ?: return@mapNotNull null
                a to e.substringAfter('-', "").toLongOrNull()
            }
            return QuestRun(start, target, pauses, p[3].toLongOrNull())
        }
    }
}

/** A kept quest day: the target, the minutes in the band, and whether the target was met. */
data class QuestDay(val date: LocalDate, val target: Int, val minutes: Int, val done: Boolean) {
    fun line(): String = "$date,$target,$minutes,${if (done) 1 else 0}"

    companion object {
        fun parse(s: String): QuestDay? {
            val p = s.trim().split(',')
            if (p.size < 4) return null
            val d = try { LocalDate.parse(p[0]) } catch (_: Exception) { return null }
            return QuestDay(d, p[1].toIntOrNull() ?: return null, p[2].toIntOrNull() ?: return null, p[3] == "1")
        }
    }
}

/**
 * X2 now: whether the fasting clock runs and since when, the fat-burn band ([lo]..[hi] bpm, null without an age), today's
 * quest ([run], null = not started), the minutes in the band so far, when the target was met, and the median heart rate
 * reserve of those minutes (for the fat share).
 */
data class QuestView(
    val fasting: Boolean, val since: Long? = null, val lo: Int? = null, val hi: Int? = null, val run: QuestRun? = null,
    val minutes: Int = 0, val doneAt: Long? = null, val medianHrr: Double? = null,
) {
    val done: Boolean get() = run != null && minutes >= run.target
    val fat: Pair<Double, Double>? get() = medianHrr?.let { Substrate.fatRange(it) }
}

// ---------------------------------------------------------------- X9 move bingo

/** What a task needs this phone to have; NONE = always there. */
enum class BingoNeed(val words: String) {
    NONE(""),
    MEALS("meals you log (Fat loss > Meals)"),
    FLOORS("floors from your band in Health Connect"),
    ZONES("your heart zones (age and a resting heart rate)"),
    BEDGOAL("a bedtime goal (this week's challenge or a bedtime promise)"),
    SLEEP("your band's sleep"),
    STEPS("your band's steps"),
    AGE("your age, for the fat-burn band"),
}

data class BingoTask(val id: String, val title: String, val how: String, val need: BingoNeed)

/** A day's card: its 9 tasks in grid order and the cells ticked so far. */
data class BingoCard(val date: LocalDate, val tasks: List<BingoTask>, val ticked: Set<Int>) {
    val lines: Int get() = DayGamesMath.lines(ticked)
    val full: Boolean get() = DayGamesMath.CELLS.let { n -> (0 until n).all { it in ticked } }
}

/** A kept card: the date, its task ids in grid order and the ticked cells as bits. */
data class BingoKept(val date: LocalDate, val ids: List<String>, val mask: Int) {
    fun line(): String = "$date,${ids.joinToString(";")},$mask"

    companion object {
        fun parse(s: String): BingoKept? {
            val p = s.trim().split(',')
            if (p.size < 3) return null
            val d = try { LocalDate.parse(p[0]) } catch (_: Exception) { return null }
            val ids = p[1].split(';').filter { it.isNotBlank() }
            if (ids.size != DayGamesMath.CELLS) return null
            return BingoKept(d, ids, p[2].toIntOrNull() ?: return null)
        }
    }
}

/**
 * What ticks the tasks today: band steps (total, by the minute), heart rate by the minute, zones, the fat-burn band, today's
 * circuits (start minute), a meal walk done, floors, last night's bedtime (minutes after 18:00) and its goal, minutes asleep,
 * today's heart test keys, today's raids and the minute now.
 */
class BingoIn(
    val nowMin: Int,
    val steps: Int? = null,
    val stepMin: IntArray? = null,
    val hr: IntArray? = null,
    val zones: Zones? = null,
    val burnLo: Int? = null,
    val burnHi: Int? = null,
    val circuits: List<Int> = emptyList(),
    val mealWalk: Boolean = false,
    val floors: Double? = null,
    val bedMin: Int? = null,
    val bedGoal: Int? = null,
    val asleep: Int? = null,
    val labKeys: Set<String> = emptySet(),
    val raids: Int = 0,
)

// ---------------------------------------------------------------- X10 daily target

/**
 * X10 today: active minutes so far ([today], Air Live's rule), the usual for the weekday ([usual], Usual8), the clock minute
 * you usually reach it ([usualTime], the median over the days of the usual that did, [reachedDays] of them), the minute
 * today reached it (null = not yet) and the minute it was worked out to.
 */
data class BossView(
    val date: LocalDate, val today: Int, val usual: UsualOf?, val usualTime: Int?, val reachedDays: Int, val beatenAt: Int?, val upTo: Int,
) {
    val beaten: Boolean get() = beatenAt != null
    val ahead: Boolean get() = beatenAt != null && usualTime != null && beatenAt < usualTime
    val shown: Boolean get() = usual != null && !usual.thin
}

// ---------------------------------------------------------------- the kept days

/**
 * One finished day as the games keep it: minutes worn, active minutes (null = no zones then), the cumulative active minutes
 * at the end of each 15 minutes ([cum], kept for the last 9 weeks), the board's hours, the hours filled, the raids, and the
 * daily target's verdict ([boss]: 'A' beaten ahead of the usual time, 'B' beaten, 'N' not, 'F' frozen, ' ' not judged).
 */
data class GameDayLog(
    val date: LocalDate, val worn: Int, val active: Int?, val cum: List<Int>, val slots: Int, val filled: Int, val raids: Int, val boss: Char = ' ',
) {
    fun line(): String = listOf(date, worn, active ?: "", cum.joinToString(";"), slots, filled, raids, boss.toString().trim()).joinToString(",")

    companion object {
        fun parse(s: String): GameDayLog? {
            val p = s.trim().split(',')
            if (p.size < 7) return null
            val d = try { LocalDate.parse(p[0]) } catch (_: Exception) { return null }
            return try {
                GameDayLog(
                    d, p[1].toInt(), p[2].toIntOrNull(), p[3].split(';').filter { it.isNotBlank() }.map { it.toInt() },
                    p[4].toInt(), p[5].toInt(), p[6].toInt(), p.getOrNull(7)?.firstOrNull()?.takeIf { it in "ABNF" } ?: ' ',
                )
            } catch (_: Exception) { null }
        }
    }
}

/** Every game's runs and bests over the kept days and today. */
data class GameSums(
    val fullRun: Int = 0, val fullBoards: Int = 0, val bestHours: Int = 0, val bestHoursOn: LocalDate? = null,
    val questRun: Int = 0, val questDays: Int = 0, val questBest: Int = 0,
    val bestLines: Int = 0, val bestLinesOn: LocalDate? = null, val fullCards: Int = 0, val cardDays: Int = 0,
    val bossRun: Int = 0, val bossBest: Int = 0, val bossBeaten: Int = 0, val bossAhead: Int = 0, val bossJudged: Int = 0,
)

// ---------------------------------------------------------------- the part's state and commands

/**
 * What the screens draw (OutUi.dayGames). [ready]: worked out at least once; [day]: the day it is for; [zones]: the heart
 * zones are known (X1, X10 need them); [cardHave] / [cardMissing]: when no card can be drawn, how many tasks this phone can
 * tick and what it lacks.
 */
data class DayGamesUi(
    val ready: Boolean = false,
    val day: LocalDate? = null,
    val zones: Boolean = false,
    val board: RaidBoard? = null,
    val quest: QuestView? = null,
    val card: BingoCard? = null,
    val cardHave: Int = 0,
    val cardMissing: List<BingoNeed> = emptyList(),
    val boss: BossView? = null,
    val sums: GameSums = GameSums(),
)

sealed interface DayGamesCmd {
    /** Delete all data removed filesDir/daygames: drop the live state. */
    data object Cleared : DayGamesCmd
    /** A games screen opened: work it out again now. */
    data object Refresh : DayGamesCmd
    /** X2: start a quest for [target] minutes (only while the fasting clock runs). */
    data class QuestStart(val target: Int) : DayGamesCmd
    data object QuestPause : DayGamesCmd
    data object QuestResume : DayGamesCmd
    /** X2: end the quest now (its minutes are kept). */
    data object QuestQuit : DayGamesCmd
}

// ---------------------------------------------------------------- the sums

object DayGamesMath {
    /** C-16: the band's day counts for today's card only when it was read today. */
    fun readToday(readAt: java.time.Instant?, today: LocalDate, zone: java.time.ZoneId, end: Int = DayClock.endMin): Boolean =
        readAt != null && DayClock.dayOf(readAt, zone, end) == today

    /** A raid: this many minutes in a row in zone 3 or above. */
    const val MIN_RAID = 5
    /** A day counts towards the usual with the band worn this long (Air Live's active-minutes rule). */
    const val WORN_DAY = 480
    const val BLOCK = 15
    /** Days back the kept days are filled in from the band's minutes. */
    const val BACKFILL = 84
    /** Days back the daily target is judged when the history is first read. */
    const val JUDGE_BACK = 28
    const val KEEP_DAYS = 400
    /** The 15-minute curves are kept this long (the usual looks back 8 weeks). */
    const val CUM_DAYS = 63
    const val USUAL_NIGHTS = 14
    const val DEFAULT_WAKE = 7 * 60
    const val DEFAULT_BED = 23 * 60
    /** A band calorie record longer than this is too coarse to share out over a raid's minutes. */
    const val KCAL_ROW_MAX_MS = 15 * 60_000L
    val TARGETS: List<Int> = listOf(20, 30, 45)
    const val DEFAULT_TARGET = 30
    /** Out pref: the X2 target picked. */
    const val TARGET_KEY = "x2.target"
    const val CELLS = 9
    val LINES: List<IntArray> = listOf(
        intArrayOf(0, 1, 2), intArrayOf(3, 4, 5), intArrayOf(6, 7, 8),
        intArrayOf(0, 3, 6), intArrayOf(1, 4, 7), intArrayOf(2, 5, 8),
        intArrayOf(0, 4, 8), intArrayOf(2, 4, 6),
    )

    fun target(pref: String?): Int = pref?.toIntOrNull()?.takeIf { it in TARGETS } ?: DEFAULT_TARGET

    // ------------------------------------------------------------ X10 active minutes

    /** Air Live's rule (F33): a minute at 40 to 59 % of the heart rate reserve counts once, 60 % or more twice; 0 = no reading. */
    fun activeWeight(bpm: Int, z: Zones): Int = ActiveRule.points(bpm, z) // 6.0 C-59: the one rule

    /** Cumulative active minutes at the end of each minute up to [upto]. */
    fun activeCum(hr: IntArray, z: Zones, upto: Int = hr.size): IntArray {
        val n = min(upto, hr.size).coerceAtLeast(0)
        val out = IntArray(n)
        var c = 0
        for (i in 0 until n) { c += activeWeight(hr[i], z); out[i] = c }
        return out
    }

    /** The cumulative value at the end of each [BLOCK] minutes of a [minutes]-long day (minutes past [cum] carry its last value). */
    fun blocks(cum: IntArray, minutes: Int): List<Int> {
        val k = (minutes + BLOCK - 1) / BLOCK
        val last = cum.lastOrNull() ?: 0
        return (0 until k).map { b -> val i = min((b + 1) * BLOCK, minutes) - 1; if (i < cum.size) cum[i] else last }
    }

    /** The minute of the day a 15-minute curve reached [target], straight lines inside the 15 minutes; null = never. */
    fun reachBlocks(cum: List<Int>, target: Double): Int? {
        if (target <= 0) return 0
        for (b in cum.indices) {
            if (cum[b] >= target) {
                val prev = if (b == 0) 0 else cum[b - 1]
                val f = if (cum[b] > prev) (target - prev) / (cum[b] - prev) else 1.0
                return (b * BLOCK + BLOCK * f.coerceIn(0.0, 1.0)).roundToInt()
            }
        }
        return null
    }

    /** The minute of the day (the end of the minute) a by-the-minute curve reached [target]; null = not yet. */
    fun reachMinute(cum: IntArray, target: Double): Int? {
        for (i in cum.indices) if (cum[i] >= target) return i + 1
        return null
    }

    fun worn(hr: IntArray, upto: Int = hr.size): Int { var n = 0; for (i in 0 until min(upto, hr.size)) if (hr[i] > 0) n++; return n }

    // ------------------------------------------------------------ X1 raids

    /** Zone 3's lowest bpm (the 3.0 zones, or the 4.11 threshold zones when set). */
    fun zone3(z: Zones): Int = z.bounds[2]

    /**
     * The waking hours: from the hour nearest the wake to the hour nearest bedtime ([bed] past 1440 = after midnight), held to
     * the day ([hours] from the date's midnight: 24, or 28 when the day ends at 04:00, 5.2 V10).
     */
    fun slots(wake: Int, bed: Int, hours: Int = 24): List<Int> {
        val first = ((wake + 30) / 60).coerceIn(0, hours)
        val last = ((bed + 30) / 60).coerceIn(0, hours)
        return (first until last).toList()
    }

    /** Runs of [minLen] or more minutes in a row with a reading at or over [lo] bpm, up to minute [upto]. */
    fun zoneRuns(hr: IntArray, upto: Int, lo: Int, minLen: Int = MIN_RAID): List<IntRange> {
        val n = min(upto, hr.size)
        val out = ArrayList<IntRange>()
        var s = -1
        for (i in 0..n) {
            val inZone = i < n && hr[i] > 0 && hr[i] >= lo
            if (inZone && s < 0) s = i
            if (!inZone && s >= 0) { if (i - s >= minLen) out += s until i; s = -1 }
        }
        return out
    }

    /** Today's logged circuits as minute spans of the day starting at [dayStart] ([minutes] long). */
    fun circuitSpans(runs: List<CircuitRun>, dayStart: Long, minutes: Int): List<IntRange> = runs.mapNotNull { r ->
        val a = ((r.start - dayStart) / 60_000L).toInt()
        val b = ((r.end - dayStart + 59_999L) / 60_000L).toInt()
        if (a !in 0 until minutes) null else a until max(a + 1, min(b, minutes))
    }

    /** Raid spans from the band and the circuits, overlapping ones joined (a circuit in it marks it a circuit). */
    fun spans(found: List<IntRange>, circuits: List<IntRange>): List<Pair<IntRange, Boolean>> {
        val all = (found.map { it to false } + circuits.map { it to true }).sortedBy { it.first.first }
        val out = ArrayList<Pair<IntRange, Boolean>>()
        for ((r, c) in all) {
            val last = out.lastOrNull()
            if (last != null && r.first <= last.first.last) {
                out[out.size - 1] = (last.first.first..max(last.first.last, r.last)) to (last.second || c)
            } else out += r to c
        }
        return out
    }

    /** Keytel et al. 2005, kcal a minute (never under 0). */
    fun keytel(bpm: Int, e: RaidEnergy): Double = max(0.0, LiveBurn.keytel(bpm.toDouble(), e.kg!!, e.age!!, e.male!!))

    /** One raid over the minutes [r] of the day, with its estimate when the readings allow. */
    fun raid(r: IntRange, circuit: Boolean, hr: IntArray, z: Zones, e: RaidEnergy?): Raid {
        val ms = r.filter { it in hr.indices }
        val bpms = ms.map { hr[it] }.filter { it > 0 }
        val avg = if (bpms.isEmpty()) null else bpms.average().roundToInt()
        val top = bpms.maxOrNull()?.let { z.zoneOf(it) }
        val slot = r.first / 60
        val base = Raid(r.first, r.last + 1, circuit, slot, avg, top)
        if (ms.isEmpty() || bpms.size < ms.size) return base.copy(why = "no heart reading in part of it")
        val band = e?.band
        val bandAll = band != null && ms.all { it < band.size && !band[it].isNaN() }
        val from = when {
            bandAll -> KcalFrom.BAND
            e != null && e.keytel -> KcalFrom.KEYTEL
            else -> return base.copy(why = "needs your band's calories in Health Connect, or your weight and sex for the heart-rate formula")
        }
        var kcal = 0.0
        var lo = 0.0
        var hi = 0.0
        val pm = if (from == KcalFrom.KEYTEL) Substrate.KEYTEL_PM else 0.0
        for (m in ms) {
            val k = if (from == KcalFrom.BAND) band!![m] else keytel(hr[m], e!!)
            val (a, b) = Substrate.carbRange(z.hrr(hr[m]).toDouble())
            kcal += k
            lo += k * (1 - pm) * a / Substrate.CARB_KCAL_G
            hi += k * (1 + pm) * b / Substrate.CARB_KCAL_G
        }
        return base.copy(kcal = kcal, from = from, carbLo = lo, carbHi = hi)
    }

    /** The day's board up to minute [upTo]. */
    fun board(
        date: LocalDate, hr: IntArray, upTo: Int, z: Zones, circuits: List<IntRange>, wake: Int, bed: Int,
        wakeFrom: String, bedFrom: String, e: RaidEnergy?, hours: Int = 24,
    ): RaidBoard {
        val z3 = zone3(z)
        val found = zoneRuns(hr, upTo, z3)
        val raids = spans(found, circuits.filter { it.first < upTo }).map { (r, c) -> raid(r, c, hr, z, e) }
        val known = raids.filter { it.carbLo != null }
        return RaidBoard(
            date, slots(wake, bed, hours), wake, bed, wakeFrom, bedFrom, raids, z3,
            known.takeIf { it.isNotEmpty() }?.sumOf { it.carbLo!! }, known.takeIf { it.isNotEmpty() }?.sumOf { it.carbHi!! },
            raids.size - known.size, upTo,
        )
    }

    /** The band's total calories by the minute from its Health Connect records no longer than 15 minutes (NaN = none). */
    fun bandKcal(rows: List<HcRow>, dayStart: Long, minutes: Int): DoubleArray? {
        val fine = rows.filter { it.kind == Kind.TOTAL_KCAL && it.end.toEpochMilli() - it.start.toEpochMilli() <= KCAL_ROW_MAX_MS }
        if (fine.isEmpty()) return null
        return PriceMath.perMinute(fine, dayStart, minutes)
    }

    private fun minuteOf(t: Instant, d: LocalDate, zone: ZoneId): Int =
        ((t.toEpochMilli() - d.atStartOfDay(zone).toInstant().toEpochMilli()) / 60_000L).toInt()

    /** The minute of [d] the band's night that ended on it ended (null = none kept that day). */
    fun wakeOn(d: LocalDate, recs: Map<LocalDate, DayRec>, zone: ZoneId): Int? =
        recs[d]?.night?.end?.let { minuteOf(it, d, zone) }?.takeIf { it in 0 until 1440 }

    /** The minute of [d] the night that started that evening began (past 1440 = after midnight); null = not kept. */
    fun bedOn(d: LocalDate, recs: Map<LocalDate, DayRec>, zone: ZoneId): Int? =
        recs[d.plusDays(1)]?.night?.start?.let { minuteOf(it, d, zone) }?.takeIf { it in 12 * 60 until 36 * 60 }

    /** The median wake minute of the last [USUAL_NIGHTS] nights before [d]. */
    fun usualWake(recs: Map<LocalDate, DayRec>, d: LocalDate, zone: ZoneId): Int? {
        val v = (1L..USUAL_NIGHTS).mapNotNull { wakeOn(d.minusDays(it), recs, zone)?.toDouble() }.sorted()
        return if (v.size < 3) null else Usual8.quantile(v, 0.5).roundToInt()
    }

    /** The median bedtime of the last [USUAL_NIGHTS] nights before [d] (as a minute of the evening's day). */
    fun usualBed(recs: Map<LocalDate, DayRec>, d: LocalDate, zone: ZoneId): Int? {
        val v = (1L..USUAL_NIGHTS).mapNotNull { bedOn(d.minusDays(it), recs, zone)?.toDouble() }.sorted()
        return if (v.size < 3) null else Usual8.quantile(v, 0.5).roundToInt()
    }

    /** A finished day's kept line from its minutes ([hr], null = no band minutes kept). */
    fun logOf(d: LocalDate, hr: IntArray?, minutes: Int, z: Zones, wake: Int, bed: Int, circuits: List<IntRange>, hours: Int = 24): GameDayLog {
        val h = hr ?: IntArray(0)
        val cum = activeCum(h, z)
        val worn = worn(h)
        val b = board(d, h, h.size, z, circuits, wake, bed, "", "", null, hours)
        return GameDayLog(d, worn, if (h.isEmpty()) 0 else cum.lastOrNull() ?: 0, if (h.isEmpty()) emptyList() else blocks(cum, minutes),
            b.slots.size, b.filled.size, b.raids.size)
    }

    // ------------------------------------------------------------ X2 quest

    /** The L7 fat-burn band in bpm for [age] (null without an age); [max] = the zones' maximum. */
    fun burnBand(age: Int?, b: BurnBand, max: Int? = null): Pair<Int, Int>? = age?.let { b.lo(it, max) to b.hi(it, max) }

    /** Round 6 C-146: the fasted fat-burn band from the zones' own maximum (your measured one when it is on), as HEART's. */
    fun burnBandOf(s: UiState): Pair<Int, Int>? = burnBand(s.age, s.burn.band, s.zones?.max)

    /**
     * The quest's minutes: each clock minute from its start to its end (or [now]) that is not paused and whose band heart rate
     * ([hrAt] by epoch minute, 0 = none) sits inside [lo]..[hi]. Stops at the target. Returns (minutes, when the target was
     * met, the median heart rate reserve of the counted minutes).
     */
    fun questCount(run: QuestRun, now: Long, lo: Int, hi: Int, hrAt: (Long) -> Int, z: Zones?): Triple<Int, Long?, Double?> {
        val stop = run.end ?: now
        var k = run.start / 60_000L
        var n = 0
        var doneAt: Long? = null
        val hrrs = ArrayList<Double>()
        while ((k + 1) * 60_000L <= stop) {
            val t = k * 60_000L
            val paused = run.pauses.any { (a, b) -> t >= a / 60_000L * 60_000L && t < (b ?: Long.MAX_VALUE) }
            if (!paused) {
                val v = hrAt(k)
                if (v > 0 && v in lo..hi) {
                    n++
                    if (z != null) hrrs += z.hrr(v).toDouble()
                    if (n >= run.target) { doneAt = t + 60_000L; break }
                }
            }
            k++
        }
        val med = if (hrrs.isEmpty()) null else Usual8.quantile(hrrs.sorted(), 0.5)
        return Triple(n, doneAt, med)
    }

    // ------------------------------------------------------------ X9 move bingo

    /** The fixed pool, each task with how it is ticked and what it needs. */
    val POOL: List<BingoTask> = listOf(
        BingoTask("mealwalk", "A walk after a meal", "800 steps in 10 minutes, 15 to 60 minutes after a meal you logged (your band's or the phone's steps)", BingoNeed.MEALS),
        BingoTask("circuits2", "2 circuits", "Two circuits finished in your circuit log today", BingoNeed.NONE),
        BingoTask("circuitam", "A circuit before 12:00", "A circuit from your circuit log that started before noon", BingoNeed.NONE),
        BingoTask("floors3", "3 floors", "3 floors or more today, from your band in Health Connect", BingoNeed.FLOORS),
        BingoTask("zone10", "10 minutes in zone 3", "10 minutes with your band's heart rate in zone 3 or above", BingoNeed.ZONES),
        BingoTask("bedtime", "In bed on time", "Last night's sleep, from your band, started by your bedtime goal", BingoNeed.BEDGOAL),
        BingoTask("sleep7", "7 hours asleep", "Last night, 7 hours asleep or more by your band", BingoNeed.SLEEP),
        BingoTask("steps8k", "8,000 steps", "8,000 steps today by your band", BingoNeed.STEPS),
        BingoTask("steps5k15", "5,000 steps by 15:00", "5,000 of your band's steps before 15:00", BingoNeed.STEPS),
        BingoTask("brisk10", "10 minutes of brisk walking", "10 minutes in a row at 100 steps a minute or more by your band", BingoNeed.STEPS),
        BingoTask("hours8", "Steps in 8 different hours", "250 steps or more in each of 8 clock hours by your band", BingoNeed.STEPS),
        BingoTask("fatburn20", "20 minutes in your fat-burn band", "20 minutes with your band's heart rate inside your fat-burn band", BingoNeed.AGE),
        BingoTask("breathe", "A breathing round", "A breathing coach round kept in Heart tests today", BingoNeed.NONE),
        BingoTask("raid", "A carb-burn effort", "One effort today: 5 minutes in a row in zone 3 or above, or a circuit", BingoNeed.ZONES),
        BingoTask("game", "A heart test or game", "Any heart test or game kept today", BingoNeed.NONE),
        BingoTask("active30", "30 active minutes", "30 active minutes today, Air Live's count from your band's heart rate", BingoNeed.ZONES),
    )
    val POOL_BY_ID: Map<String, BingoTask> = POOL.associateBy { it.id }

    /** The day's 9 tasks: the pool shuffled with the date as the seed, the first 9 this phone can tick; null = fewer than 9. */
    fun draw(date: LocalDate, have: Set<BingoNeed>): List<BingoTask>? {
        val order = POOL.shuffled(Random(date.toEpochDay()))
        val ok = order.filter { it.need == BingoNeed.NONE || it.need in have }
        return if (ok.size < CELLS) null else ok.take(CELLS)
    }

    /** How many tasks this phone can tick, and what it lacks for the rest. */
    fun drawable(have: Set<BingoNeed>): Pair<Int, List<BingoNeed>> {
        val ok = POOL.count { it.need == BingoNeed.NONE || it.need in have }
        val lack = POOL.map { it.need }.filter { it != BingoNeed.NONE && it !in have }.distinct()
        return ok to lack
    }

    /** Whether [t] is ticked by today's readings and logs. */
    fun tick(t: BingoTask, i: BingoIn): Boolean {
        val hr = i.hr
        val st = i.stepMin
        val z = i.zones
        val n = i.nowMin
        return when (t.id) {
            "mealwalk" -> i.mealWalk
            "circuits2" -> i.circuits.size >= 2
            "circuitam" -> i.circuits.any { it < 12 * 60 }
            "floors3" -> (i.floors ?: 0.0) >= 3.0
            "zone10" -> hr != null && z != null && (0 until min(n, hr.size)).count { hr[it] > 0 && hr[it] >= zone3(z) } >= 10
            "bedtime" -> i.bedMin != null && i.bedGoal != null && i.bedMin <= i.bedGoal
            "sleep7" -> (i.asleep ?: 0) >= 7 * 60
            "steps8k" -> (i.steps ?: 0) >= 8000
            "steps5k15" -> st != null && (0 until min(15 * 60, st.size)).sumOf { st[it] } >= 5000
            "brisk10" -> st != null && zoneRuns(st, min(n, st.size), 100, 10).isNotEmpty()
            "hours8" -> st != null && (0 until 24).count { h -> (h * 60 until min((h + 1) * 60, st.size)).sumOf { st[it] } >= 250 } >= 8
            "fatburn20" -> hr != null && i.burnLo != null && i.burnHi != null && (0 until min(n, hr.size)).count { hr[it] > 0 && hr[it] in i.burnLo..i.burnHi } >= 20
            "breathe" -> "lab.breath" in i.labKeys
            "raid" -> i.raids >= 1
            "game" -> i.labKeys.isNotEmpty()
            "active30" -> hr != null && z != null && (activeCum(hr, z, n).lastOrNull() ?: 0) >= 30
            else -> false
        }
    }

    /** Lines complete among [ticked] cells: rows, columns and the two diagonals (0 to 8). */
    fun lines(ticked: Set<Int>): Int = LINES.count { l -> l.all { it in ticked } }

    fun mask(ticked: Set<Int>): Int = ticked.filter { it in 0 until CELLS }.fold(0) { m, c -> m or (1 shl c) }
    fun cells(mask: Int): Set<Int> = (0 until CELLS).filter { mask and (1 shl it) != 0 }.toSet()

    /** Today's card: the kept one when it is today's (its ticks stay), else a new draw; ticks added, never taken away. */
    fun card(date: LocalDate, kept: BingoKept?, have: Set<BingoNeed>, i: BingoIn): BingoCard? {
        val tasks = kept?.takeIf { it.date == date }?.ids?.mapNotNull { POOL_BY_ID[it] }?.takeIf { it.size == CELLS } ?: draw(date, have) ?: return null
        val was = if (kept?.date == date) cells(kept.mask) else emptySet()
        val now = tasks.indices.filter { tick(tasks[it], i) }.toSet()
        return BingoCard(date, tasks, was + now)
    }

    // ------------------------------------------------------------ X10 daily target

    /** The days that count towards the usual: worn 8 hours or more, with active minutes. */
    fun usualValues(logs: Map<LocalDate, GameDayLog>): Map<LocalDate, Double> =
        logs.values.filter { it.worn >= WORN_DAY && it.active != null }.associate { it.date to it.active!!.toDouble() }

    /** The clock minute the usual's days reached its median (the median over the days that did) and how many did. */
    fun usualTime(u: UsualOf, logs: Map<LocalDate, GameDayLog>): Pair<Int?, Int> {
        val t = u.days.mapNotNull { d -> logs[d]?.cum?.takeIf { it.isNotEmpty() }?.let { reachBlocks(it, u.median) }?.toDouble() }.sorted()
        return (if (t.isEmpty()) null else Usual8.quantile(t, 0.5).roundToInt()) to t.size
    }

    /** X10 today from today's by-the-minute curve ([cum], up to [upTo]), the kept days and the tagged days. */
    fun boss(date: LocalDate, cum: IntArray, upTo: Int, logs: Map<LocalDate, GameDayLog>, tags: Set<LocalDate>): BossView {
        val u = Usual8.of(usualValues(logs), date, tags)
        val (time, reached) = if (u != null && !u.thin) usualTime(u, logs) else null to 0
        val at = if (u != null && !u.thin && date !in tags) reachMinute(cum, u.median) else null
        return BossView(date, cum.lastOrNull() ?: 0, u, time, reached, at, upTo)
    }

    /** A finished day's verdict (see [GameDayLog.boss]). Frozen: tagged, a thin usual, or worn under 8 hours and short of it. */
    fun judge(d: LocalDate, logs: Map<LocalDate, GameDayLog>, tags: Set<LocalDate>): Char {
        val log = logs[d] ?: return ' '
        if (d in tags) return 'F'
        val a = log.active ?: return 'F'
        val u = Usual8.of(usualValues(logs), d, tags)
        if (u == null || u.thin) return 'F'
        if (a >= u.median) {
            val t = usualTime(u, logs).first
            val r = log.cum.takeIf { it.isNotEmpty() }?.let { reachBlocks(it, u.median) }
            return if (t != null && r != null && r < t) 'A' else 'B'
        }
        return if (log.worn >= WORN_DAY) 'N' else 'F'
    }

    // ------------------------------------------------------------ runs

    /**
     * Days in a row up to [today]: [state] of a day 1 = counts, -1 = frozen (neither breaks nor counts), 0 or null = breaks.
     * Today counts once [todayIn]; before that it can still count, so the run is the one up to yesterday.
     */
    fun streak(today: LocalDate, todayIn: Boolean, state: (LocalDate) -> Int?): Int {
        var n = if (todayIn) 1 else 0
        var d = today.minusDays(1)
        repeat(KEEP_DAYS) {
            when (state(d)) {
                1 -> n++
                -1 -> {}
                else -> return n
            }
            d = d.minusDays(1)
        }
        return n
    }

    /** The longest run in [states] (date -> 1 / -1 / 0); a day with no state breaks it. */
    fun bestStreak(states: Map<LocalDate, Int>): Int {
        if (states.isEmpty()) return 0
        var d = states.keys.min()
        val end = states.keys.max()
        var cur = 0
        var best = 0
        while (!d.isAfter(end)) {
            when (states[d]) {
                1 -> { cur++; best = max(best, cur) }
                -1 -> {}
                else -> cur = 0
            }
            d = d.plusDays(1)
        }
        return best
    }

    private fun bossState(c: Char): Int = when (c) { 'A', 'B' -> 1; 'F' -> -1; else -> 0 }

    /** Every game's runs and bests over the kept days ([logs], [quests], [cards]) and today. */
    fun sums(
        today: LocalDate, logs: Map<LocalDate, GameDayLog>, quests: Map<LocalDate, QuestDay>, cards: Map<LocalDate, BingoKept>,
        tags: Set<LocalDate>, board: RaidBoard?, quest: QuestView?, card: BingoCard?, boss: BossView?,
    ): GameSums {
        val past = logs.filterKeys { it.isBefore(today) }
        fun fullOf(l: GameDayLog): Int = if (l.date in tags) -1 else if (l.slots > 0 && l.filled >= l.slots) 1 else 0
        val boardFull = board?.full == true
        val fullStates = past.mapValues { fullOf(it.value) } + (if (boardFull) mapOf(today to 1) else emptyMap())
        val hours = past.values.map { it.date to it.filled } + listOfNotNull(board?.let { today to it.filled.size })
        val bestH = hours.filter { it.second > 0 }.maxWithOrNull(compareBy<Pair<LocalDate, Int>> { it.second }.thenBy { it.first })

        val qPast = quests.filterKeys { it.isBefore(today) }
        val qToday = quest?.done == true || quests[today]?.done == true
        fun questOf(d: LocalDate): Int? = qPast[d]?.let { if (it.done) 1 else if (d in tags) -1 else 0 } ?: if (d in tags) -1 else null
        val qStates = qPast.mapValues { (d, q) -> if (q.done) 1 else if (d in tags) -1 else 0 } + (if (qToday) mapOf(today to 1) else emptyMap())

        val cardList = cards.filterKeys { it.isBefore(today) }.values.map { it.date to DayGamesMath.lines(cells(it.mask)) to (cells(it.mask).size >= CELLS) } +
            listOfNotNull(card?.let { (today to it.lines) to it.full })
        val bestL = cardList.map { it.first }.filter { it.second > 0 }.maxWithOrNull(compareBy<Pair<LocalDate, Int>> { it.second }.thenBy { it.first })

        val bossToday = boss?.beaten == true
        val bStates = past.filterValues { it.boss != ' ' }.mapValues { bossState(it.value.boss) } + (if (bossToday) mapOf(today to 1) else emptyMap())
        return GameSums(
            fullRun = streak(today, boardFull) { d -> past[d]?.let { fullOf(it) } ?: if (d in tags) -1 else null },
            fullBoards = fullStates.values.count { it == 1 },
            bestHours = bestH?.second ?: 0, bestHoursOn = bestH?.first,
            questRun = streak(today, qToday) { questOf(it) },
            questDays = qStates.values.count { it == 1 },
            questBest = bestStreak(qStates),
            bestLines = bestL?.second ?: 0, bestLinesOn = bestL?.first,
            fullCards = cardList.count { it.second }, cardDays = cardList.size,
            bossRun = streak(today, bossToday) { d -> past[d]?.boss?.takeIf { it != ' ' }?.let { bossState(it) } },
            bossBest = bestStreak(bStates),
            bossBeaten = bStates.values.count { it == 1 },
            bossAhead = past.values.count { it.boss == 'A' } + (if (boss?.ahead == true) 1 else 0),
            bossJudged = past.values.count { it.boss in "ABN" } + (if (bossToday) 1 else 0),
        )
    }
}

// ---------------------------------------------------------------- the trust layer and privacy

object DayGamesText {
    const val PRIVACY = "Games (4.14b): the carb-burn hours, the fasted fat-burn minutes, move grid and the daily target are worked " +
        "out on this phone from the band's minutes, the circuit log, the fasting clock, the meals you log and the heart tests Air " +
        "Live already keeps; they add no new readings and sample no sensor. A few small files in the app's private storage " +
        "(filesDir/daygames, no backup) keep one line a day (active minutes, the day's hours and efforts, the daily target's " +
        "result) for 400 days, each day's grid and fasted count, and the count running now; they go with Delete all history. The " +
        "fasted-minutes target you pick is kept with the app's other settings. Nothing of it leaves the phone."

    /** The X1 sheet's method, in words (the screen adds today's numbers). */
    const val RAID_METHOD = "Energy a minute: your band's calories for those minutes from Health Connect when they are there, " +
        "else Keytel's heart-rate formula (2005) from your age, sex and weight, taken as ±20 %. The carbohydrate share for each " +
        "minute's heart rate reserve (Karvonen, with the resting heart rate Air Live has) on the published crossover curve " +
        "(Romijn et al. 1993; Brooks and Mercier 1994, averages): 30 % of reserve or under 15 % carbohydrate, 50 % 40 %, 65 % " +
        "55 %, 80 % 75 %, 90 % or over 90 %, straight lines between, each widened by 15 % of the energy either way. Grams = calories × share ÷ 4. The range " +
        "takes the low and high ends of both uncertainties together."

    val CARDS: Map<String, Src> = mapOf("Games" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        "Games" to "several games in one card; each game's numbers, readings and method are on its own screen",
    )
    val FEATURES: Map<String, String> = mapOf(
        "The Games place: every game in Air Live" to "The Games place: every game with its personal best or current run, and the way into it.",
        "Carb-burn hours: every waking hour" to "X1 carb-burn hours: waking hours filled by efforts in zone 3 or above, each with a carbohydrate estimate range.",
        "Fasted fat-burn minutes: while your fasting clock runs" to "X2 fasted fat-burn minutes: minutes in your fat-burn band while the fasting clock runs.",
        "Move grid: a 3 by 3 checklist" to "X9 move grid: nine tasks a day, ticked by the band, the phone and your logs.",
        "Daily target: your active minutes" to "X10 daily target: today's active minutes against your usual for the weekday.",
    )
    val NUMS: List<Num> = listOf(
        Num("x1carbs", Src.WORKED, listOf("The carbohydrate your efforts used, as an estimate range"),
            "Not a measurement of the carbohydrate in your muscles or liver: band calories times a published average share for each heart rate.",
            "The share is an average of adults tested in a lab; yours can sit well outside it, and wrist heart rate and band calories carry their own errors.",
            keys = listOf("Carbohydrate in efforts")),
        Num("x2fat", Src.WORKED, listOf("The share of energy from fat in your fasted minutes, as an estimate range"),
            "Not measured in you and not a claim that fasting changes the split: a published average by heart rate.",
            "The curve is an average of adults tested in a lab, and one median heart rate stands for all the fasted minutes.",
            keys = listOf("Fat share, estimate")),
        Num("x10usual", Src.WORKED, listOf("Your usual active minutes for this weekday"),
            "Not a goal set for you: the middle of your own same weekdays over the last 8 weeks.",
            "Eight of one weekday is few: an odd week moves it unless that day is tagged, and a day worn under 8 hours is left out.",
            keys = listOf("Your usual active minutes")),
    )
}
