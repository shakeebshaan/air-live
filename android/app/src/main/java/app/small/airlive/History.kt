package app.small.airlive

import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 3.4 "History + speed": everything Health Connect holds about the band, kept on the phone for as long as the
 * wearer wants, and a history behind every daily number and every score. This file is the pure part (no Android): the
 * list of series, the back-dated scores, the week / month / year rollups, the downsampler that draws years in a few
 * hundred pixels without losing a peak, the plan for Health Connect's change notes, and the month-by-month read-back.
 */

// ---------------------------------------------------------------- the series

/** How a family of series moves in its history view (each family has its own motion). */
enum class Fam { BODY, SLEEP, SCORE, MOVE }

/**
 * One number with a history. [ofDay] reads it from the day line; scores ([ofDay] null) come from the back-dated
 * history. [up]: true = higher is better, false = lower is better, null = neither. [how] says how it is worked out.
 */
class SeriesDef(
    val key: String, val name: String, val unit: String, val fam: Fam, val up: Boolean?, val how: String, val dec: Int = 0,
    /** 4.1: a test's kept result ([LabMetrics]): its days come from lab.csv, not the day lines or the scores. */
    val lab: Boolean = false,
    val ofDay: ((DayRec) -> Double?)? = null,
) {
    fun fmt(v: Double): String = if (dec == 0) String.format(Locale.US, "%,d", v.roundToInt()) else String.format(Locale.US, "%.${dec}f", v)
}

object Metrics {
    /** C-18: numbers that add up through the day: today's value is not a whole day until the day ends. */
    val GROWS = setOf("steps", "distance", "kcal", "beats", "wear", "stress", "strain")

    val all: List<SeriesDef> = listOf(
        // round 7 C-151: a day the band counted keeps the band's steps alone; a day it counted none keeps this phone's total (DayRec.stepsAll)
        SeriesDef("steps", "Steps", "steps", Fam.MOVE, true, "the band's steps for the day, summed by Health Connect; a day the band counted none keeps this phone's count", 0) { it.stepsAll?.toDouble() },
        SeriesDef("distance", "Distance", "km", Fam.MOVE, true, "the band's distance for the day", 1) { it.distM?.div(1000) },
        SeriesDef("kcal", "Calories burned", "kcal", Fam.MOVE, null, "the band's own estimate of the day's calories", 0) { it.kcal },
        SeriesDef("beats", "Heartbeats", "beats", Fam.MOVE, null, "counted from the band's heart rate minute by minute; gaps up to 30 min filled in a straight line, longer gaps count nothing", 0) { it.beats?.toDouble() },
        SeriesDef("rest", "Resting heart rate", "bpm", Fam.BODY, false, "the band's resting heart rate for the day", 0) { it.rest },
        SeriesDef("hrv", "HRV", "ms", Fam.BODY, true, "the band's night-time HRV (RMSSD)", 0) { it.hrv },
        SeriesDef("breath", "Breathing", "/min", Fam.BODY, null, "the band's night-time breathing rate", 1) { it.breath },
        SeriesDef("spo2", "SpO2", "%", Fam.BODY, true, "the band's night-time blood oxygen", 1) { it.spo2 },
        SeriesDef("skin", "Skin temperature", "°C", Fam.BODY, null, "the band's skin temperature against its own usual", 1) { it.skin },
        SeriesDef("vo2", "VO2 max", "ml/kg/min", Fam.BODY, true, "the band's VO2 max estimate", 1) { it.vo2 },
        SeriesDef("weight", "Weight", "kg", Fam.BODY, null, "weigh-ins logged in the band's app (Google Health); not measured by the band", 1) { it.weight },
        SeriesDef("hrAvg", "Average heart rate", "bpm", Fam.BODY, null, "the mean of the band's minutes with a reading", 0) { it.hrAvg?.toDouble() },
        SeriesDef("wear", "Time worn", "h", Fam.BODY, true, "minutes with a heart rate reading, in hours", 1) { it.wear?.div(60.0) },
        SeriesDef("stress", "Stress minutes", "min", Fam.BODY, false, "awake minutes with the heart 20+ bpm over resting while nothing moved", 0) { it.stress?.toDouble() },
        SeriesDef("sleep", "Sleep", "h", Fam.SLEEP, true, "the band's main sleep that ended on the day, minutes asleep", 2) { it.night?.asleep?.div(60.0) },
        SeriesDef("deep", "Deep sleep", "min", Fam.SLEEP, true, "the band's deep stage minutes", 0) { it.night?.deep?.toDouble() },
        SeriesDef("rem", "REM sleep", "min", Fam.SLEEP, true, "the band's REM stage minutes", 0) { it.night?.rem?.toDouble() },
        SeriesDef("readiness", "Readiness", "", Fam.SCORE, true, "HRV 30 %, resting heart rate 25 %, sleep 25 %, skin 10 %, breathing 10 %, each against your own 30 days before"),
        SeriesDef("sleepScore", "Sleep score", "", Fam.SCORE, true, "length 40, deep + REM 20, awake 15, regular 15, heart dip 10"),
        SeriesDef("stressScore", "Stress score", "", Fam.SCORE, true, "responsiveness 30, exertion balance 40, sleep patterns 30 (higher = handling it better)"),
        SeriesDef("debt", "Sleep debt", "min", Fam.SLEEP, false, "minutes short of your sleep need over the last 14 nights"),
        SeriesDef("hrv7", "HRV, 7 nights", "ms", Fam.SCORE, true, "the average of the last 7 nights' HRV", 0),
        SeriesDef("load", "Training load", "x", Fam.SCORE, null, "the last 7 days' zone minutes against your average week of the last 28", 2),
        SeriesDef("strain", "Strain", "", Fam.SCORE, null, "the day's zone minutes, each counted by its zone (1 to 5)"),
        SeriesDef("fitAge", "Fitness age", "years", Fam.SCORE, false, "the band's VO2 max against published age norms"),
    )
    /** The 25 numbers and, from 4.1, the tests' kept numbers (their history views; not in the 25-number lists). */
    val byKey: Map<String, SeriesDef> = (all + LabMetrics.all).associateBy { it.key }
    val SCORES: List<String> = all.filter { it.ofDay == null && !it.lab }.map { it.key }
}

/** One series as days (index 0 = [first]) and values (NaN = no value that day: a gap, never filled). */
class SeriesData(val def: SeriesDef, val first: LocalDate, val values: DoubleArray) {
    val size: Int get() = values.size
    fun dateAt(i: Int): LocalDate = first.plusDays(i.toLong())
    fun indexOf(d: LocalDate): Int = ChronoUnit.DAYS.between(first, d).toInt()
    fun at(d: LocalDate): Double? = indexOf(d).let { if (it in values.indices && !values[it].isNaN()) values[it] else null }

    /** The best and worst day (by [SeriesDef.up]; null when the series has no better direction). */
    fun best(): Pair<LocalDate, Double>? = def.up?.let { pick(it) }
    fun worst(): Pair<LocalDate, Double>? = def.up?.let { pick(!it) }
    private fun pick(high: Boolean): Pair<LocalDate, Double>? {
        var bi = -1
        for (i in values.indices) {
            val v = values[i]
            if (v.isNaN()) continue
            if (bi < 0 || (high && v > values[bi]) || (!high && v < values[bi])) bi = i
        }
        return if (bi < 0) null else dateAt(bi) to values[bi]
    }

    /**
     * The wearer's usual band at day [i]: the middle half of the 30 days before it (7 values at least). 4.6 W2: tagged
     * days ([skip]: sick, injured, travel, festival, band off) are left out.
     */
    fun usual(i: Int, skip: Set<LocalDate> = DayTags.now.keys): Pair<Double, Double>? {
        val w = ArrayList<Double>()
        for (k in max(0, i - YourUsual.DAYS) until i) if (!values[k].isNaN() && (skip.isEmpty() || dateAt(k) !in skip)) w += values[k]
        // 5.2 row 16 (P-16): the one usual (YourUsual): the middle half of the 30 days before, 7 values at least
        return YourUsual.ofValues(w)?.let { it.lo to it.hi }
    }

    companion object {
        /** Round 4 P-65: the stored back-dated sleep scores by night, from the score history ([ScoreHistory.all]). */
        fun sleepScores(scores: Map<LocalDate, Map<String, Double>>): Map<LocalDate, Double> =
            scores.mapNotNull { (d, m) -> m["sleepScore"]?.let { d to it } }.toMap()

        /**
         * Round 4 P-65: a score's usual for the day [date] from the stored scores only, through the score page's own helper
         * ([usual]: the middle half of the 30 days before it, tagged days out); null under 7 scored days (never made up).
         */
        fun usualOn(def: SeriesDef, scores: Map<LocalDate, Double>, date: LocalDate, skip: Set<LocalDate> = DayTags.now.keys): Pair<Double, Double>? {
            val before = scores.filterKeys { it.isBefore(date) }
            if (before.isEmpty()) return null
            val d = of(def, emptyList(), before.mapValues { mapOf(def.key to it.value) }, date) ?: return null
            return d.usual(d.size - 1, skip)
        }

        /** A day series from the day lines, or a score series from the back-dated history. */
        fun of(def: SeriesDef, days: List<DayRec>, scores: Map<LocalDate, Map<String, Double>>, today: LocalDate): SeriesData? {
            val pts: List<Pair<LocalDate, Double>> = if (def.ofDay != null) days.mapNotNull { d -> def.ofDay.invoke(d)?.let { d.date to it } }
            else scores.mapNotNull { (d, m) -> m[def.key]?.let { d to it } }
            if (pts.isEmpty()) return null
            val first = pts.minOf { it.first }
            val n = ChronoUnit.DAYS.between(first, today).toInt() + 1
            if (n <= 0) return null
            val v = DoubleArray(n) { Double.NaN }
            for ((d, x) in pts) {
                val i = ChronoUnit.DAYS.between(first, d).toInt()
                if (i in 0 until n) v[i] = x
            }
            return SeriesData(def, first, v)
        }
    }
}

// ---------------------------------------------------------------- back-dated scores

/**
 * The scores for every past day, each worked out from the data up to that day only (now = the end of that day), with
 * the same functions the live screen uses. Kept in history/scores-v<[ALG]>.csv; a new [ALG] works them all out again.
 */
class ScoreHistory(private val dir: File) {
    companion object {
        /** 4.6 W9: follows the score methods (Explain.kt Methods); a new method works the whole history out again. */
        val ALG: Int get() = Methods.ALG
        /** Minute days each back-dated day needs (training load reads 34 days back). */
        const val MIN_WINDOW = 35L

        fun endOf(d: LocalDate, zone: ZoneId): Instant = d.plusDays(1).atStartOfDay(zone).toInstant().minusSeconds(60)

        /**
         * The back-dated values for each day of [dates]: [days] sorted by date, [mins] reads a day's minutes. No
         * look-ahead: day D sees only the lines and minutes up to D.
         */
        fun pass(days: List<DayRec>, mins: (LocalDate) -> Minutes?, dates: Collection<LocalDate>, zone: ZoneId, zones: Zones?, need: Int): Map<LocalDate, Map<String, Double>> {
            val sorted = days.sortedBy { it.date }
            val out = java.util.TreeMap<LocalDate, Map<String, Double>>()
            val cache = HashMap<LocalDate, Minutes?>()
            var hi = 0
            for (d in dates.sorted()) {
                while (hi < sorted.size && !sorted[hi].date.isAfter(d)) hi++
                val upTo = sorted.subList(0, hi)
                if (upTo.isEmpty()) continue
                cache.keys.filter { it.isBefore(d.minusDays(MIN_WINDOW)) }.forEach { cache.remove(it) }
                val window = LinkedHashMap<LocalDate, Minutes>()
                var k = d.minusDays(MIN_WINDOW)
                while (!k.isAfter(d)) {
                    val m = if (cache.containsKey(k)) cache[k] else mins(k).also { cache[k] = it }
                    if (m != null) window[k] = m
                    k = k.plusDays(1)
                }
                val p = Insights.historyPoint(InsIn(upTo, window, endOf(d, zone), zone, zones, need))
                if (p.isNotEmpty()) out[d] = p
            }
            return out
        }

        fun line(d: LocalDate, m: Map<String, Double>) = d.toString() + "," + m.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${String.format(Locale.US, "%.4f", it.value)}" }

        fun parse(s: String): Pair<LocalDate, Map<String, Double>>? = try {
            val c = s.indexOf(',')
            val d = LocalDate.parse(s.substring(0, c))
            d to s.substring(c + 1).split(';').filter { it.contains('=') }.associate { it.substringBefore('=') to it.substringAfter('=').toDouble() }
        } catch (_: Exception) {
            null
        }
    }

    private val map = java.util.TreeMap<LocalDate, Map<String, Double>>()
    private fun file() = File(dir, "scores-v$ALG.csv")

    @Synchronized
    fun load(): Boolean {
        map.clear()
        dir.listFiles()?.filter { it.name.startsWith("scores-v") && it.name != file().name }?.forEach {
            Methods.reworked(dir, it.name.removePrefix("scores-v").removeSuffix(".csv").toIntOrNull()) // 4.6 W9: the change is logged
            it.delete() // an older formula: work out again
        }
        val f = file()
        if (!f.exists()) return false
        try { f.zLines().mapNotNull(::parse).forEach { map[it.first] = it.second } } catch (_: Exception) {}
        return true
    }

    @Synchronized fun all(): Map<LocalDate, Map<String, Double>> = java.util.TreeMap(map)
    @Synchronized fun put(m: Map<LocalDate, Map<String, Double>>) { map.putAll(m) }
    @Synchronized fun dropBefore(d: LocalDate) { map.headMap(d).clear() }
    @Synchronized fun clear() { map.clear() }

    @Synchronized
    fun save() {
        try {
            dir.mkdirs()
            val tmp = File(dir, file().name + ".tmp")
            SafeIo.writeAtomic(file(), (map.entries.joinToString("") { line(it.key, it.value) + "\n" }).toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}

// ---------------------------------------------------------------- rollups

/** Week (Monday), month and year buckets: what the ALL and 1Y views draw instead of thousands of days. */
enum class Level { WEEK, MONTH, YEAR }

data class Bucket(val start: LocalDate, val n: Int, val sum: Double, val lo: Double, val hi: Double) {
    val mean: Double get() = sum / n
}

object Rollups {
    fun startOf(d: LocalDate, level: Level): LocalDate = when (level) {
        Level.WEEK -> d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Level.MONTH -> d.withDayOfMonth(1)
        Level.YEAR -> d.withDayOfYear(1)
    }

    fun next(start: LocalDate, level: Level): LocalDate = when (level) {
        Level.WEEK -> start.plusWeeks(1)
        Level.MONTH -> start.plusMonths(1)
        Level.YEAR -> start.plusYears(1)
    }

    /**
     * Round 6 C-149: [level]'s buckets for a history page: the kept ones ([stored], made from the band's day lines), or
     * [data]'s own when an overlay joined it ([overlaid]: merged steps, typed weigh-ins) or nothing is kept, so the Month
     * and Year ranges read the values the days do.
     */
    fun pick(stored: List<Bucket>, data: SeriesData, level: Level, overlaid: Boolean): List<Bucket> =
        if (overlaid || stored.isEmpty()) of(data, level) else stored

    /** All the buckets of [s] at [level] (empty buckets left out: a gap stays a gap). */
    fun of(s: SeriesData, level: Level): List<Bucket> {
        val out = ArrayList<Bucket>()
        var i = 0
        while (i < s.size) {
            val start = startOf(s.dateAt(i), level)
            val end = next(start, level)
            var n = 0; var sum = 0.0; var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
            while (i < s.size && s.dateAt(i).isBefore(end)) {
                val v = s.values[i]
                if (!v.isNaN()) { n++; sum += v; lo = min(lo, v); hi = max(hi, v) }
                i++
            }
            if (n > 0) out += Bucket(start, n, sum, lo, hi)
        }
        return out
    }

    /** The buckets that hold [days] again, from [s]: an incremental update touches only these. */
    fun touched(days: Collection<LocalDate>, level: Level): Set<LocalDate> = days.map { startOf(it, level) }.toSet()

    fun bucket(s: SeriesData, start: LocalDate, level: Level): Bucket? {
        val end = next(start, level)
        var n = 0; var sum = 0.0; var lo = Double.MAX_VALUE; var hi = -Double.MAX_VALUE
        var d = start
        while (d.isBefore(end)) {
            s.at(d)?.let { v -> n++; sum += v; lo = min(lo, v); hi = max(hi, v) }
            d = d.plusDays(1)
        }
        return if (n > 0) Bucket(start, n, sum, lo, hi) else null
    }
}

/**
 * Rollups on disk (history/rollups.csv: key, level, start, n, sum, low, high), so an ALL view opens with no day work.
 * [update] works out again only the buckets that hold changed days.
 */
class RollupStore(private val dir: File) {
    private val map = HashMap<Triple<String, Level, LocalDate>, Bucket>()
    private fun file() = File(dir, "rollups.csv")

    @Synchronized
    fun load() {
        map.clear()
        try {
            SafeIo.lines(file())?.forEach { l ->
                val p = l.split(',')
                if (p.size == 7) {
                    val start = LocalDate.parse(p[2])
                    map[Triple(p[0], Level.valueOf(p[1]), start)] = Bucket(start, p[3].toInt(), p[4].toDouble(), p[5].toDouble(), p[6].toDouble())
                }
            }
        } catch (_: Exception) {}
    }

    @Synchronized
    fun update(s: SeriesData, changed: Collection<LocalDate>) {
        for (level in Level.values()) for (start in Rollups.touched(changed, level)) {
            val k = Triple(s.def.key, level, start)
            val b = Rollups.bucket(s, start, level)
            if (b == null) map.remove(k) else map[k] = b
        }
    }

    @Synchronized
    fun rebuild(s: SeriesData) {
        map.keys.removeAll { it.first == s.def.key }
        for (level in Level.values()) for (b in Rollups.of(s, level)) map[Triple(s.def.key, level, b.start)] = b
    }

    @Synchronized
    fun get(key: String, level: Level): List<Bucket> = map.filterKeys { it.first == key && it.second == level }.values.sortedBy { it.start }

    @Synchronized fun clear() = map.clear()

    @Synchronized
    fun save() {
        try {
            dir.mkdirs()
            SafeIo.writeAtomic(file(), map.entries.sortedWith(compareBy({ it.key.first }, { it.key.second }, { it.key.third })).joinToString("") { (k, b) ->
                "${k.first},${k.second},${k.third},${b.n},${b.sum},${b.lo},${b.hi}\n"
            }.toByteArray())
        } catch (_: Exception) {}
    }
}

// ---------------------------------------------------------------- M8: years in a few hundred pixels

object Decimate {
    /**
     * Values [from, to) of [v] into [cols] pixel columns: per column the lowest and the highest value (NaN, NaN = no value
     * in that column). Never more than two points per column, and a real peak or dip is always one of them.
     */
    fun minMax(v: DoubleArray, from: Int, to: Int, cols: Int): FloatArray = minMax(v, from, to, cols, FloatArray(cols * 2))

    /** The same into [out] (2 x [cols] floats at least), so a view that redraws every frame allocates nothing. */
    fun minMax(v: DoubleArray, from: Int, to: Int, cols: Int, out: FloatArray): FloatArray {
        java.util.Arrays.fill(out, 0, cols * 2, Float.NaN)
        val n = to - from
        if (n <= 0 || cols <= 0) return out
        for (i in from until to) {
            val x = v.getOrElse(i) { Double.NaN }
            if (x.isNaN()) continue
            val c = ((i - from).toLong() * cols / n).toInt().coerceIn(0, cols - 1)
            val f = x.toFloat()
            if (out[2 * c].isNaN() || f < out[2 * c]) out[2 * c] = f
            if (out[2 * c + 1].isNaN() || f > out[2 * c + 1]) out[2 * c + 1] = f
        }
        return out
    }
}

// ---------------------------------------------------------------- Health Connect change notes

/** What one of Health Connect's change notes says: a record written or edited over [start, end], or one deleted. */
sealed interface HcChange {
    data class Upsert(val start: Instant, val end: Instant) : HcChange
    data object Delete : HcChange
}

object ChangePlan {
    const val FALLBACK_DAYS = 30L

    /**
     * The local days to read again: each day a written or edited record touches; and the last [FALLBACK_DAYS] days when
     * the token has expired (Health Connect keeps changes about 30 days) or a record was deleted (a deletion names only
     * the record, not its day).
     */
    fun days(changes: List<HcChange>, expired: Boolean, today: LocalDate, zone: ZoneId): Set<LocalDate> {
        val out = java.util.TreeSet<LocalDate>()
        if (expired || changes.any { it is HcChange.Delete }) {
            var d = today.minusDays(FALLBACK_DAYS - 1)
            while (!d.isAfter(today)) { out += d; d = d.plusDays(1) }
        }
        for (c in changes) if (c is HcChange.Upsert) {
            var d = c.start.atZone(zone).toLocalDate()
            val e = c.end.atZone(zone).toLocalDate()
            while (!d.isAfter(e) && !d.isAfter(today)) { out += d; d = d.plusDays(1) }
        }
        return out
    }
}

// ---------------------------------------------------------------- M1: the read-back, month by month

/** One month read back: its day lines, its days by the minute, and how many records it held (0 = an empty month). */
class MonthData(val month: YearMonth, val days: List<DayRec>, val minutes: List<Minutes>, val records: Int)

/** Thrown by a [MonthSource] when Health Connect says too many reads (rate limit or quota): wait, then try again. */
class TooFast(msg: String) : Exception(msg)

fun interface MonthSource {
    suspend fun month(m: YearMonth): MonthData
}

/**
 * Where the read-back stands, saved after every month (history/fill.txt), so it carries on after the app is closed or
 * the phone restarts. [next] = the month to read next (it walks back from this month); [done] after [Backfill.EMPTY_STOP]
 * empty months in a row.
 */
data class FillState(
    val next: YearMonth?, val emptyRun: Int = 0, val done: Boolean = false, val monthsRead: Int = 0, val oldest: YearMonth? = null,
    val tries: Int = 0, val waitUntil: Long = 0, val records: Long = 0,
) {
    fun line() = listOf(next ?: "", emptyRun, done, monthsRead, oldest ?: "", tries, waitUntil, records).joinToString(",")

    companion object {
        fun parse(s: String): FillState? = try {
            val p = s.trim().split(',')
            FillState(
                p[0].takeIf { it.isNotEmpty() }?.let(YearMonth::parse), p[1].toInt(), p[2].toBoolean(), p[3].toInt(),
                p[4].takeIf { it.isNotEmpty() }?.let(YearMonth::parse), p[5].toInt(), p[6].toLong(), p.getOrNull(7)?.toLong() ?: 0,
            )
        } catch (_: Exception) {
            null
        }
    }
}

object Backfill {
    const val EMPTY_STOP = 3
    const val MAX_WAIT_MS = 15 * 60_000L

    fun start(today: LocalDate): FillState = FillState(YearMonth.from(today))

    fun afterMonth(s: FillState, d: MonthData): FillState {
        val empty = d.records == 0
        val run = if (empty) s.emptyRun + 1 else 0
        return s.copy(
            next = d.month.minusMonths(1), emptyRun = run, done = run >= EMPTY_STOP, monthsRead = s.monthsRead + 1,
            oldest = if (empty) s.oldest else d.month, tries = 0, waitUntil = 0, records = s.records + d.records,
        )
    }

    /** Back off after a rate-limit answer: 30 s, 1, 2, 4 ... minutes, at most [MAX_WAIT_MS]. */
    fun afterTooFast(s: FillState, now: Long): FillState {
        val wait = min(MAX_WAIT_MS, 30_000L shl min(s.tries, 10))
        return s.copy(tries = s.tries + 1, waitUntil = now + wait)
    }

    /**
     * Reads up to [months] months from [s] on, handing each to [keep] and saving the state after it with [save].
     * Stops early when done, when told to wait (rate limit: [FillState.waitUntil] set) or when [go] turns false.
     */
    suspend fun run(s0: FillState, src: MonthSource, keep: (MonthData) -> Unit, save: (FillState) -> Unit, months: Int, now: () -> Long, go: () -> Boolean = { true }): FillState {
        var s = s0
        var n = 0
        while (!s.done && n < months && go()) {
            if (s.waitUntil > now()) break
            val m = s.next ?: break
            val d = try {
                src.month(m)
            } catch (e: TooFast) {
                s = afterTooFast(s, now()); save(s); break
            }
            keep(d)
            s = afterMonth(s, d)
            save(s)
            n++
        }
        return s
    }
}

// ---------------------------------------------------------------- M6: a past day as the pages show it

object PastDay {
    /**
     * A kept day as the pages read the band's day: its totals, its night and its minutes in 10-minute blocks. [m] = the
     * calendar day's minutes ([BandDay.todayMin]); [pm] = the day you lived counted from its midnight (5.2 V10, B12:
     * [DayClock.padded]), which the blocks, the heart minutes and the day's low and high read, as today's do.
     */
    fun band(rec: DayRec?, m: Minutes?, source: String?, date: LocalDate, zone: ZoneId, pm: Minutes? = m): BandDay {
        val bin = BandHistory.BIN_MIN
        val stepBins = pm?.let { mm -> (0 until (mm.size + bin - 1) / bin).map { b -> (b * bin until min(mm.size, b * bin + bin)).sumOf { mm.steps[it] } } }.orEmpty()
        val hrBins = pm?.let { mm ->
            (0 until (mm.size + bin - 1) / bin).map { b ->
                val w = (b * bin until min(mm.size, b * bin + bin)).map { mm.hr[it] }.filter { it > 0 }
                if (w.isEmpty()) null else w.average().roundToInt()
            }
        }.orEmpty()
        val worn = pm?.hr?.filter { it > 0 }.orEmpty()
        // the day's last minute: before the next day's start (DayClock; 23:59 with midnight set)
        val endAt = DayClock.startOf(date.plusDays(1), zone).minusSeconds(60)
        val n = rec?.night
        return BandDay(
            source, emptyMap(),
            steps = rec?.steps?.toLong(), distanceM = rec?.distM, totalKcal = rec?.kcal, restingHr = rec?.rest?.roundToInt(), hrvMs = rec?.hrv,
            spo2 = rec?.spo2, breathing = rec?.breath, sleepMin = n?.asleep, sleepEnd = n?.end, skinTempDeltaC = rec?.skin, vo2max = rec?.vo2,
            elevationM = rec?.climbM, deepMin = n?.deep, lightMin = n?.light, remMin = n?.rem, awakeMin = n?.awake,
            hrCount = worn.size, hrLow = (pm?.lo?.filter { it > 0 } ?: worn).minOrNull(), hrHigh = (pm?.hi ?: pm?.hr)?.maxOrNull()?.takeIf { it > 0 },
            newest = endAt, stepBins = stepBins, hrBins = hrBins,
            hrMin = pm?.hr?.map { if (it > 0) it else null }.orEmpty(), sleepStart = n?.start,
            sleeps = listOfNotNull(n) + rec?.naps.orEmpty(), todayMin = m, readAt = endAt,
        )
    }
}
