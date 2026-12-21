package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/*
 * Air Live 4.5, fork T (the Today board): U1 today's headline, U2 guess then see, U5 fact of the day, U11 your year,
 * U13 moments of the day, V6 pin board. This file is the pure part: every rule here is tested off the phone (BoardTest).
 * The Android side is BoardAndroid.kt ([TodayBoard], a part of the outside hub), the screens ClearBoard.kt.
 *
 * Every number is the band's own (through Health Connect, kept day by day on this phone) or counted from those days
 * here; each line says what it stands on. Nothing is guessed to fill a gap: a pattern without enough days says nothing.
 */

// ---------------------------------------------------------------- state

/** U2: one morning's five ratings (1-5, 5 = the good end: Sleep, Tiredness, Soreness, Stress, Readiness) and that
 *  morning's readiness score and parts, as they stood when the ratings were given. */
data class Guess(val date: LocalDate, val r: List<Int>, val score: Int?, val parts: List<Pair<String, Int>> = emptyList()) {
    /** The readiness rating (the fifth). */
    val ready: Int get() = r.getOrElse(4) { 0 }

    fun line(): String = listOf(date.toString(), r.joinToString("|"), score ?: "", parts.joinToString("|") { "${it.first}:${it.second}" }).joinToString(",")

    companion object {
        fun parse(s: String): Guess? = try {
            val p = s.trim().split(',')
            if (p.size < 4) null else {
                val r = p[1].split('|').map { it.toInt() }
                if (r.size != 5 || r.any { it !in 1..5 }) null
                else Guess(
                    LocalDate.parse(p[0]), r, p[2].toIntOrNull(),
                    p[3].split('|').filter { ':' in it }.mapNotNull { x -> x.substringAfterLast(':').toIntOrNull()?.let { x.substringBeforeLast(':') to it } },
                )
            }
        } catch (_: Exception) { null }
    }
}

/** U5: one fact line, how it was found, and the pattern's id (never repeated within [Facts.GAP_DAYS]). */
data class Fact(val id: String, val text: String, val how: String)

/** U5: the pattern shown on a day. */
data class FactPick(val date: LocalDate, val id: String) {
    fun line() = "$date,$id"

    companion object {
        fun parse(s: String): FactPick? = s.trim().split(',').takeIf { it.size >= 2 }?.let { p -> runCatching { FactPick(LocalDate.parse(p[0]), p[1]) }.getOrNull() }
    }
}

/** Fork T's live state ([OutUi.board]). */
data class BoardUi(
    /** U2: the mornings rated, oldest first. */
    val guesses: List<Guess> = emptyList(),
    /** U5: today's fact (null = none picked or nothing to say) and the day it was picked for. */
    val fact: Fact? = null,
    val factDate: LocalDate? = null,
    /** How many kept days the fact engine read. */
    val factDays: Int = 0,
    /** U5: the facts shown before (date, pattern), newest last. */
    val shown: List<FactPick> = emptyList(),
)

sealed interface BoardCmd {
    data object Refresh : BoardCmd
    /** Delete all data (Settings > Band and data) removed this part's files: drop its live state too. */
    data object Cleared : BoardCmd
    /** U2: the five ratings for a morning (a second one the same day replaces the first). */
    data class Rate(val guess: Guess) : BoardCmd
}

object BoardKeys {
    /** U2 off ("Don't ask again"); the day "Skip" was tapped (yyyy-mm-dd). */
    const val U2_OFF = "u2.off"
    const val U2_SKIP = "u2.skip"
    /** U13 off: Today keeps the fixed order (the moment-only cards still show only in their moment). */
    const val U13_OFF = "u13.off"
    /** V6: the pinned ids in pin order, the user's order of the rest, the hidden ids (comma lists). */
    const val PINS = "v6.pins"
    const val ORDER = "v6.order"
    const val HIDDEN = "v6.hidden"
    /** 5.2 G-c, G26: Body weather on Today (the readiness sky at the head of the board); off unless switched on. */
    const val G26_SKY = "g26.today"
}

object BoardText {
    const val PRIVACY = "The Today board (Today's headline, guess then see, the fact of the day, your year, moments of the " +
        "day and Today layout) works on the days already kept on this phone. It keeps, in private storage only (not backed " +
        "up, never uploaded), your morning ratings with that morning's readiness score and parts, and which fact was shown " +
        "on which day; your pins, order and hidden cards are settings. Nothing of it leaves the phone."
}

// ---------------------------------------------------------------- U1 today's headline

/** U1: the headline, its line, the number it is about and how many numbers had a usual range to check. */
data class HeadLine(val text: String, val sub: String, val key: String, val checked: Int)

object Headlines {
    /** Days of history behind a usual range (the 30 days before the value's day, 7 or more values): YourUsual's. */
    val USUAL_DAYS: Long = YourUsual.DAYS.toLong()
    const val MIN_DAYS = YourUsual.MIN

    /** [step]: what the headline rounds the number to (its [words]), so the gap reads as Trends writes it. */
    private class Num(
        val key: String, val name: String, val date: LocalDate, val v: Double?, val get: (DayRec) -> Double?,
        val minGap: (Norm) -> Double, val step: Double, val words: (Double) -> String,
    )

    /** The usual range of [get] over the [USUAL_DAYS] days before [d]; null under [MIN_DAYS] values (5.2 row 16, P-16: YourUsual). */
    fun usual(days: List<DayRec>, d: LocalDate, get: (DayRec) -> Double?): Norm? =
        YourUsual.ofValues(days.filter { YourUsual.inWindow(it.date, d) && it.date !in DayTags.now }.mapNotNull(get)) // 4.6 W2: tagged days left out

    /**
     * The number furthest from its usual range (the most spreads from its median) of this morning's resting heart rate,
     * HRV, breathing and skin temperature, last night's sleep and deep sleep, and yesterday's steps and stressed minutes;
     * only one outside its usual range by a real amount (resting 3 bpm, sleep 30 min, steps 20 % ...). With the nearest
     * log or event of the 24 hours before [now]. Null when nothing is outside its range.
     */
    fun pick(
        days: List<DayRec>, today: LocalDate, now: Instant, zone: ZoneId, habits: List<Pair<Long, String>>,
        workouts: List<Workout>, bedUsual: Int?, zones: Zones?,
    ): HeadLine? {
        val t = days.firstOrNull { it.date == today }
        val y = today.minusDays(1)
        val yr = days.firstOrNull { it.date == y }
        val nums = listOf(
            Num("rest", "Resting heart rate", today, t?.rest, { it.rest }, { 3.0 }, 1.0) { "${Fmt.num(it)} bpm" },
            Num("hrv", "HRV", today, t?.hrv, { it.hrv }, { n -> maxOf(5.0, n.med * 0.1) }, 1.0) { "${Fmt.num(it)} ms" },
            Num("sleep", "Sleep last night", today, t?.night?.asleep?.toDouble(), { it.night?.asleep?.toDouble() }, { 30.0 }, 1.0) { Fmt.dur(it.roundToInt()) },
            Num("deep", "Deep sleep last night", today, t?.night?.deep?.toDouble(), { it.night?.deep?.toDouble() }, { 20.0 }, 1.0) { Fmt.dur(it.roundToInt()) },
            Num("breath", "Breathing rate", today, t?.breath, { it.breath }, { 1.0 }, 0.1) { "${Fmt.num(it, 1)} a minute" },
            Num("skin", "Skin temperature", today, t?.skin, { it.skin }, { 0.4 }, 0.1) { "${Fmt.num(it, 1)} °C" },
            Num("steps", "Steps yesterday", y, yr?.steps?.toDouble(), { it.steps?.toDouble() }, { n -> maxOf(1000.0, n.med * 0.2) }, 1.0) { Fmt.count(it) },
            Num("stress", "Stressed minutes yesterday", y, yr?.stress?.toDouble(), { it.stress?.toDouble() }, { 15.0 }, 1.0) { Fmt.dur(it.roundToInt()) },
        )
        var checked = 0
        var best: Pair<Num, Pair<Double, Norm>>? = null
        var bestZ = 0.0
        for (n in nums) {
            val v = n.v ?: continue
            val u = usual(days, n.date, n.get) ?: continue
            checked++
            // picked by how far from the middle (a real amount, [Num.minGap]); outside its range as the screens write it
            if (YourUsual.side(v, u.lo, u.hi, n.step) == 0 || abs(v - u.med) < n.minGap(u)) continue
            val z = abs(u.z(v))
            if (z > bestZ) { bestZ = z; best = n to (v to u) }
        }
        val (n, vu) = best ?: return null
        val (v, u) = vu
        val event = event(days, today, now, zone, habits, workouts, bedUsual, zones)
        // 5.2 row 16 (P-16): the gap from the nearer end of the usual range, as Trends and the Heart tab write it
        val gap = YourUsual.gap(v, u.lo, u.hi, n.step)
        val text = "${n.name} ${n.words(gap)} ${if (YourUsual.side(v, u.lo, u.hi, n.step) > 0) "above" else "below"} your usual" + (event?.let { ", $it" } ?: "")
        val sub = Fmt.date(today, today) + " · furthest from usual of $checked number${if (checked == 1) "" else "s"}"
        return HeadLine(text, sub, n.key, checked)
    }

    /**
     * The nearest log or event of the 24 hours before [now], in this order: quick log taps (drinks, a late meal,
     * coffees, a nap), a bedtime 60+ minutes later than usual ([bedUsual] in minutes after noon), a long or hard band
     * workout (60+ minutes, or an average in zone 3 or above), a nap of 45+ minutes. Words that say "after", never why.
     */
    fun event(
        days: List<DayRec>, today: LocalDate, now: Instant, zone: ZoneId, habits: List<Pair<Long, String>>,
        workouts: List<Workout>, bedUsual: Int?, zones: Zones?,
    ): String? {
        val to = now.toEpochMilli()
        val from = to - 24 * 3_600_000L
        val logs = habits.filter { it.first in from..to }.map { it.second }
        fun n(k: String) = logs.count { it == k }
        if (n("alcohol") > 0) return "after ${n("alcohol")} drink${if (n("alcohol") == 1) "" else "s"} logged"
        if (n("late meal") > 0) return "after a late meal logged"
        if (n("coffee") > 0) return "after ${n("coffee")} coffee${if (n("coffee") == 1) "" else "s"} logged"
        if (n("nap") > 0) return "after a nap logged"
        val night = days.firstOrNull { it.date == today }?.night
        if (night != null && bedUsual != null) {
            val z = night.start.atZone(zone)
            val m = z.hour * 60 + z.minute
            // round 5 C-62: on the circle, so a bedtime either side of noon is never 20 hours early or late
            val late = Insights.wrapDiff(Math.floorMod(m - 720, 1440) - bedUsual)
            if (late >= 60) return "after a bedtime ${Fmt.dur(late)} later than usual"
        }
        val hard = workouts.filter { it.end.toEpochMilli() in from..to }.filter { w ->
            val min = ChronoUnit.MINUTES.between(w.start, w.end)
            min >= 60 || (zones != null && w.avgHr != null && zones.zoneOf(w.avgHr) >= 3)
        }.maxByOrNull { it.end }
        if (hard != null) return "after a ${Fmt.dur(ChronoUnit.MINUTES.between(hard.start, hard.end).toInt())} ${typeWord(hard.type)}"
        val nap = days.filter { !it.date.isBefore(today.minusDays(1)) }.flatMap { it.naps }
            .filter { it.end.toEpochMilli() in from..to && it.asleep >= 45 }.maxByOrNull { it.end }
        if (nap != null) return "after a ${Fmt.dur(nap.asleep)} nap"
        return null
    }

    /** A band workout's type in a word ("run", "walk", "ride", "strength workout", "workout"). */
    fun typeWord(type: String): String {
        val t = type.lowercase()
        return when {
            "run" in t -> "run"
            "walk" in t || "hik" in t -> "walk"
            "cycl" in t || "bik" in t -> "ride"
            "swim" in t -> "swim"
            "strength" in t || "weight" in t -> "strength workout"
            else -> "workout"
        }
    }
}

// ---------------------------------------------------------------- U2 guess, then see

/** U2's five rows: the name, the word at 1 and the word at 5 (5 is always the good end). */
object GuessScale {
    val ROWS: List<Triple<String, String, String>> = listOf(
        Triple("Sleep", "Poor", "Great"),
        Triple("Tiredness", "Exhausted", "Fresh"),
        Triple("Soreness", "Very sore", "Not sore"),
        Triple("Stress", "Very stressed", "Calm"),
        Triple("Readiness", "Not ready", "Ready"),
    )
}

/** How often a readiness part falls on the same side of its median as the readiness feeling. */
data class PartAgree(val name: String, val agree: Int, val compared: Int)

data class GuessStats(
    /** Rated mornings that had a readiness score. */
    val mornings: Int,
    /** Mornings where the readiness feeling and the score fell on the same side of their own medians, of [compared]. */
    val agree: Int,
    val compared: Int,
    val parts: List<PartAgree>,
    /** Mornings they disagreed, and which side the day took (steps against your median; stress minutes if no steps). */
    val disagreed: Int,
    val dayFeeling: Int,
    val dayScore: Int,
) {
    val bestPart: PartAgree? get() = parts.filter { it.compared > 0 }.maxWithOrNull(compareBy<PartAgree>({ it.agree.toDouble() / it.compared }, { it.compared }))
}

object GuessMath {
    const val MIN = 7

    /** -1, 0 or 1: below, on or above the median. */
    fun side(v: Double, med: Double): Int = if (v > med) 1 else if (v < med) -1 else 0

    /**
     * Null under [MIN] rated mornings with a score. Ties (a value on its median) are left out of each count. A day's side
     * is its full-day steps against the median of the rated days' steps (above = the better day), else its stressed
     * minutes against their median (below = the better day); today's partial day does not count.
     */
    fun stats(gs: List<Guess>, days: List<DayRec>, today: LocalDate): GuessStats? {
        val g = gs.filter { it.score != null }.sortedBy { it.date }.takeLast(120)
        if (g.size < MIN) return null
        val fMed = Stats.median(g.map { it.ready.toDouble() })!!
        val sMed = Stats.median(g.map { it.score!!.toDouble() })!!
        var agree = 0
        var compared = 0
        val dis = ArrayList<Triple<Guess, Int, Int>>()
        for (x in g) {
            val fs = side(x.ready.toDouble(), fMed)
            val ss = side(x.score!!.toDouble(), sMed)
            if (fs == 0 || ss == 0) continue
            compared++
            if (fs == ss) agree++ else dis += Triple(x, fs, ss)
        }
        val names = g.flatMap { x -> x.parts.map { it.first } }.distinct()
        val parts = names.mapNotNull { name ->
            val vs = g.mapNotNull { x -> x.parts.firstOrNull { it.first == name }?.second?.let { x to it } }
            if (vs.size < MIN) return@mapNotNull null
            val pMed = Stats.median(vs.map { it.second.toDouble() })!!
            var a = 0
            var c = 0
            for ((x, v) in vs) {
                val fs = side(x.ready.toDouble(), fMed)
                val ps = side(v.toDouble(), pMed)
                if (fs == 0 || ps == 0) continue
                c++
                if (fs == ps) a++
            }
            PartAgree(name, a, c)
        }
        val byDate = days.associateBy { it.date }
        val full = g.map { it.date }.filter { it.isBefore(today) }.mapNotNull { byDate[it] }
        val stepsMed = Stats.median(full.mapNotNull { it.steps?.toDouble() })
        val stressMed = Stats.median(full.mapNotNull { it.stress?.toDouble() })
        var dFeel = 0
        var dScore = 0
        var nDis = 0
        for ((x, fs, ss) in dis) {
            val d = byDate[x.date]?.takeIf { x.date.isBefore(today) }
            val daySide = when {
                d?.steps != null && stepsMed != null -> side(d.steps.toDouble(), stepsMed)
                d?.stress != null && stressMed != null -> -side(d.stress.toDouble(), stressMed)
                else -> 0
            }
            nDis++
            if (daySide == 0) continue
            if (daySide == fs) dFeel++
            if (daySide == ss) dScore++
        }
        return GuessStats(g.size, agree, compared, parts, nDis, dFeel, dScore)
    }
}

// ---------------------------------------------------------------- U5 fact of the day, U11 your year

object Facts {
    /** A pattern shown is not shown again within this many days. */
    const val GAP_DAYS = 60L
    /** Days a record, a total or a range needs. */
    const val MIN = 14

    private class Met(
        val id: String, val noun: String, val get: (DayRec) -> Double?, val fmt: (Double) -> String,
        /** Count only full days (before today): steps, distance, heartbeats, stress, climb. */
        val full: Boolean,
        /** The month and weekday averages ("8,240 steps a day"). */
        val avg: (Double) -> String = fmt,
    )

    private fun km(v: Double) = "${Fmt.num(v, 1)} km"
    private val STEPS = Met("steps", "steps", { it.steps?.toDouble() }, { "${Fmt.count(it)} steps" }, true) { "${Fmt.count(it)} steps a day" }
    private val KM = Met("km", "distance", { it.distM?.div(1000.0) }, { km(it) }, true) { "${km(it)} a day" }
    private val REST = Met("rest", "resting heart rate", { it.rest }, { "${Fmt.num(it)} bpm" }, false)
    private val HRV = Met("hrv", "HRV", { it.hrv }, { "${Fmt.num(it)} ms" }, false)
    private val SLEEP = Met("sleep", "sleep", { it.night?.asleep?.toDouble() }, { Fmt.dur(it.roundToInt()) }, false) { "${Fmt.dur(it.roundToInt())} a night" }
    private val DEEP = Met("deep", "deep sleep", { it.night?.deep?.toDouble() }, { Fmt.dur(it.roundToInt()) }, false) { "${Fmt.dur(it.roundToInt())} a night" }
    private val REM = Met("rem", "REM sleep", { it.night?.rem?.toDouble() }, { Fmt.dur(it.roundToInt()) }, false) { "${Fmt.dur(it.roundToInt())} a night" }
    private val BEATS = Met("beats", "heartbeats", { it.beats?.toDouble() }, { "about ${Fmt.count(it)} heartbeats" }, true)
    private val STRESS = Met("stress", "stressed minutes", { it.stress?.toDouble() }, { Fmt.dur(it.roundToInt()) }, true) { "${Fmt.dur(it.roundToInt())} a day" }
    private val CLIMB = Met("climb", "climb", { it.climbM }, { "${Fmt.count(it)} m" }, true)
    private val VO2 = Met("vo2", "VO2 max", { it.vo2 }, { Fmt.num(it, 1) }, false)
    private val BREATH = Met("breath", "breathing rate", { it.breath }, { "${Fmt.num(it, 1)} a minute" }, false)

    /** A record: the metric, highest (true) or lowest, its id and its sentence ("Your ... : <value> on <date><ctx>."). */
    private class Rec(val m: Met, val hi: Boolean, val text: (v: String, d: String) -> String)

    private val RECORDS = listOf(
        Rec(STEPS, true) { v, d -> "Your most steps in one day: $v on $d" },
        Rec(STEPS, false) { v, d -> "Your quietest full day: $v on $d" },
        Rec(KM, true) { v, d -> "Your longest distance in a day: $v on $d" },
        Rec(REST, false) { v, d -> "Your lowest resting heart rate: $v on $d" },
        Rec(REST, true) { v, d -> "Your highest resting heart rate: $v on $d" },
        Rec(HRV, true) { v, d -> "Your highest HRV: $v on $d" },
        Rec(HRV, false) { v, d -> "Your lowest HRV: $v on $d" },
        Rec(SLEEP, true) { v, d -> "Your longest night asleep: $v, ending on $d" },
        Rec(SLEEP, false) { v, d -> "Your shortest night asleep: $v, ending on $d" },
        Rec(DEEP, true) { v, d -> "Your most deep sleep in a night: $v, ending on $d" },
        Rec(REM, true) { v, d -> "Your most REM sleep in a night: $v, ending on $d" },
        Rec(BEATS, true) { v, d -> "Your heart's busiest day: $v on $d" },
        Rec(STRESS, true) { v, d -> "Your most stressed minutes in a day: $v on $d" },
        Rec(CLIMB, true) { v, d -> "Your most climbing in a day: $v on $d" },
        Rec(VO2, true) { v, d -> "Your highest VO2 max from the band: $v on $d" },
        Rec(BREATH, false) { v, d -> "Your lowest breathing rate in sleep: $v on $d" },
    )

    private val MONTH_METS = listOf(STEPS, REST, HRV, SLEEP, DEEP, REM, STRESS, BREATH)

    private fun values(days: List<DayRec>, m: Met, today: LocalDate): List<Pair<LocalDate, Double>> =
        days.filter { !it.date.isAfter(today) && (!m.full || it.date.isBefore(today)) }.mapNotNull { d -> m.get(d)?.let { d.date to it } }

    private fun monthName(ym: YearMonth, today: LocalDate): String =
        ym.month.getDisplayName(TextStyle.FULL, Locale.UK) + if (ym.year != today.year) " ${ym.year}" else ""

    private fun dayName(d: DayOfWeek): String = d.getDisplayName(TextStyle.FULL, Locale.UK)

    /** ", after 3 days over 12,000 steps" / ", after 3 days averaging 7,400 steps" from the 3 days before [d]; "" without all 3. */
    private fun context(byDate: Map<LocalDate, DayRec>, d: LocalDate): String {
        val prior = (1L..3L).map { byDate[d.minusDays(it)]?.steps }
        if (prior.any { it == null }) return ""
        val ps = prior.map { it!! }
        val lo = ps.min()
        return if (lo >= 10_000) ", after 3 days over ${Fmt.count(floor(lo / 1000.0) * 1000)} steps" else ", after 3 days averaging ${Fmt.count(ps.average())} steps"
    }

    /** Longest run of consecutive dates in [dates] (sorted): length, first, last. */
    private fun longestRun(dates: List<LocalDate>): Triple<Int, LocalDate, LocalDate>? {
        if (dates.isEmpty()) return null
        var best = Triple(1, dates[0], dates[0])
        var start = dates[0]
        var len = 1
        for (i in 1 until dates.size) {
            if (dates[i] == dates[i - 1].plusDays(1)) len++ else { len = 1; start = dates[i] }
            if (len > best.first) best = Triple(len, start, dates[i])
        }
        return best
    }

    /** Monthly averages of [m] with at least 10 values each, oldest first. */
    private fun months(vs: List<Pair<LocalDate, Double>>): List<Pair<YearMonth, Double>> =
        vs.groupBy { YearMonth.from(it.first) }.filterValues { it.size >= 10 }.map { (k, v) -> k to v.map { it.second }.average() }.sortedBy { it.first }

    /** "the same as" when the difference rounds to nothing in the metric's own words. */
    private fun same(m: Met, a: Double, b: Double): Boolean = m.fmt(a) == m.fmt(b)

    /**
     * Every pattern's line for the kept [days] up to [today] (about 60 patterns: records, month against month, weekdays,
     * totals, weekends against weekdays, anniversaries, runs and counts, best months, clock times, naps, usual ranges and
     * changes). A pattern without enough days gives nothing. [scope] (the year's screen, "2026") drops the totals'
     * "Since <date>" lead: the screen already names the year.
     */
    fun all(days: List<DayRec>, today: LocalDate, zone: ZoneId = ZoneId.systemDefault(), scope: String? = null, goal: Int = 10_000): List<Fact> {
        val ds = days.filter { !it.date.isAfter(today) }.sortedBy { it.date }
        if (ds.isEmpty()) return emptyList()
        val byDate = ds.associateBy { it.date }
        val out = ArrayList<Fact>()
        fun add(id: String, text: String?, how: String) { if (text != null) out += Fact(id, "$text.", how) }
        fun d(x: LocalDate) = Fmt.date(x, today)
        val first = ds.first().date
        val kept = "kept on this phone since ${d(first)}"

        // records (16)
        for (r in RECORDS) {
            val vs = values(ds, r.m, today)
            if (vs.size < MIN) continue
            val pick = if (r.hi) vs.maxBy { it.second } else vs.minBy { it.second }
            add(
                "rec.${r.m.id}.${if (r.hi) "hi" else "lo"}", r.text(r.m.fmt(pick.second), d(pick.first)) + context(byDate, pick.first),
                "The ${if (r.hi) "highest" else "lowest"} of the ${vs.size} days with ${r.m.noun} $kept; the 3 days before it give the context.",
            )
        }
        // this month against the last (8)
        for (m in MONTH_METS) {
            val ms = months(values(ds, m, today))
            if (ms.size < 2) continue
            val (a, av) = ms[ms.size - 1]
            val (b, bv) = ms[ms.size - 2]
            if (b != a.minusMonths(1)) continue
            val more = when (m) { STEPS -> "more" to "fewer"; SLEEP, DEEP, REM -> "more" to "less"; STRESS -> "more" to "fewer"; else -> "higher" to "lower" }
            val subject = when (m) {
                STEPS -> "You averaged ${Fmt.count(av)} steps a day in ${monthName(a, today)}"
                SLEEP -> "You slept ${Fmt.dur(av.roundToInt())} a night on average in ${monthName(a, today)}"
                else -> "Your ${m.noun} averaged ${m.avg(av)} in ${monthName(a, today)}"
            }
            val diff = if (m == STEPS) Fmt.count(abs(av - bv)) else m.fmt(abs(av - bv))
            val was = if (m == STEPS) Fmt.count(bv) else m.fmt(bv)
            val cmp = if (same(m, av, bv)) "the same as in ${monthName(b, today)}"
            else "$diff ${if (av > bv) more.first else more.second} than in ${monthName(b, today)} ($was)"
            add("mon.${m.id}", "$subject, $cmp", "The average of each month's days with ${m.noun} (10 or more days a month), $kept.")
        }
        // best weekday (4)
        for ((m, best) in listOf(STEPS to true, SLEEP to true, REST to false, DEEP to true)) {
            val vs = values(ds, m, today)
            val by = vs.groupBy { it.first.dayOfWeek }
            if (by.size < 7 || by.values.any { it.size < 3 }) continue
            val avg = by.mapValues { (_, l) -> l.map { it.second }.average() }
            val (dow, v) = if (best) avg.maxBy { it.value } else avg.minBy { it.value }
            val n = by.getValue(dow).size
            val text = when (m) {
                STEPS -> "Your most active weekday is ${dayName(dow)}: ${m.avg(v).removeSuffix(" a day")} on average over $n ${dayName(dow)}s"
                SLEEP -> "You sleep longest on nights ending on a ${dayName(dow)}: ${m.fmt(v)} on average over $n"
                DEEP -> "Your most deep sleep comes on nights ending on a ${dayName(dow)}: ${m.fmt(v)} on average over $n"
                else -> "Your resting heart rate is lowest on ${dayName(dow)}s: ${m.fmt(v)} on average over $n"
            }
            add("wd.${m.id}", text, "The average of each weekday's days with ${m.noun} (3 or more of each weekday), $kept.")
        }
        // totals (5)
        val lead = if (scope != null) "" else "Since ${d(first)}: "
        for ((m, words) in listOf(
            STEPS to { v: Double -> "${Fmt.count(v)} steps" },
            KM to { v: Double -> "${km(v)} walked and run" },
            BEATS to { v: Double -> "about ${Fmt.count(v)} heartbeats" },
            SLEEP to { v: Double -> "${Fmt.count(v / 60)} hours asleep" },
            CLIMB to { v: Double -> "${Fmt.count(v)} m climbed" },
        )) {
            val vs = values(ds, m, today)
            if (vs.size < MIN) continue
            val unit = if (m == SLEEP) "night" else "day"
            add("tot.${m.id}", "$lead${words(vs.sumOf { it.second })} on ${vs.size} kept ${unit}s".replaceFirstChar { it.uppercase() },
                "The sum of every kept $unit with ${m.noun}" + (if (m == BEATS) " (the band's minute-by-minute heart rate, added up)" else "") + ".")
        }
        // weekends against weekdays (3)
        fun weekend(x: LocalDate) = x.dayOfWeek == DayOfWeek.SATURDAY || x.dayOfWeek == DayOfWeek.SUNDAY
        for (m in listOf(STEPS, SLEEP, REST)) {
            val vs = values(ds, m, today)
            val we = vs.filter { weekend(it.first) }.map { it.second }
            val wd = vs.filter { !weekend(it.first) }.map { it.second }
            if (we.size < 4 || wd.size < 8) continue
            val a = we.average()
            val b = wd.average()
            val text = when (m) {
                STEPS -> "On weekends you average ${Fmt.count(a)} steps, " + if (same(m, a, b)) "the same as on weekdays" else "${Fmt.count(abs(a - b))} ${if (a > b) "more" else "fewer"} than on weekdays (${Fmt.count(b)})"
                SLEEP -> "Weekend nights: ${m.fmt(a)} asleep on average, " + if (same(m, a, b)) "the same as weeknights" else "${m.fmt(abs(a - b))} ${if (a > b) "more" else "less"} than weeknights"
                else -> if (same(m, a, b)) "Your resting heart rate is the same on weekends and weekdays (${m.fmt(a)})"
                else "Your resting heart rate is ${m.fmt(abs(a - b))} ${if (a < b) "lower" else "higher"} on weekends (${Fmt.num(a)} against ${Fmt.num(b)})"
            }
            add("we.${m.id}", text, "The average of weekend days (Saturday, Sunday; a night counts on the day it ended) against weekdays, $kept.")
        }
        // anniversaries (6)
        byDate[today.minusYears(1)]?.let { r ->
            r.steps?.let { add("ann.year.steps", "A year ago today: ${Fmt.count(it)} steps (${d(r.date)})", "The day a year before today, kept on this phone.") }
            r.night?.let { add("ann.year.sleep", "A year ago last night: ${Fmt.dur(it.asleep)} asleep (${d(r.date)})", "The night that ended a year before today, kept on this phone.") }
        }
        byDate[today.minusMonths(1)]?.let { r ->
            r.steps?.let { add("ann.month.steps", "A month ago today: ${Fmt.count(it)} steps (${d(r.date)})", "The day a month before today, kept on this phone.") }
            r.night?.let { add("ann.month.sleep", "A month ago last night: ${Fmt.dur(it.asleep)} asleep (${d(r.date)})", "The night that ended a month before today, kept on this phone.") }
        }
        ds.firstOrNull { it.steps != null }?.let { r ->
            if (ds.size >= MIN) add("ann.first", "Your first kept day was ${d(r.date)}: ${Fmt.count(r.steps!!)} steps", "The oldest day kept on this phone with steps.")
        }
        if (ds.size >= MIN) add("ann.days", "You have ${ds.size} days kept on this phone, back to ${d(first)}", "Every day this phone keeps a line of your band's numbers for.")
        // runs and counts (4)
        val stepDays = values(ds, STEPS, today)
        // 6.0 C-56 (row 2): the run is the app's one streak rule, days in a row at your step goal ([goal], the goal Today
        // shows), not a fixed 8,000
        longestRun(stepDays.filter { it.second >= goal }.map { it.first })?.takeIf { it.first >= 3 }?.let { (n, a, b) ->
            add("run.steps8k", "Your longest run at your step goal of ${Fmt.count(goal)}: $n days, ${d(a)} to ${d(b)}", "Days in a row with ${Fmt.count(goal)} steps or more (your step goal), $kept.")
        }
        val nights = values(ds, SLEEP, today)
        longestRun(nights.filter { it.second >= 420 }.map { it.first })?.takeIf { it.first >= 3 }?.let { (n, _, b) ->
            add("run.sleep7h", "Your longest run of 7-hour nights: $n nights in a row, up to the night ending ${d(b)}", "Nights in a row with 7 hours asleep or more, $kept.")
        }
        if (stepDays.size >= MIN) add("cnt.steps10k", "On ${stepDays.count { it.second >= 10_000 }} of ${stepDays.size} days you took 10,000 steps or more",
            "Full days with steps $kept, counted.")
        if (nights.size >= MIN) add("cnt.sleep730", "${nights.count { it.second >= 450 }} of ${nights.size} nights had 7 h 30 m asleep or more",
            "Nights with sleep $kept, counted.")
        // best months (3)
        for ((m, hi) in listOf(STEPS to true, SLEEP to true, REST to false)) {
            val ms = months(values(ds, m, today))
            if (ms.size < 2) continue
            val (ym, v) = if (hi) ms.maxBy { it.second } else ms.minBy { it.second }
            val text = when (m) {
                STEPS -> "Your most active month: ${monthName(ym, today)}, ${m.avg(v)}"
                SLEEP -> "You slept longest in ${monthName(ym, today)}: ${m.avg(v)}"
                else -> "Your resting heart rate was lowest in ${monthName(ym, today)}: ${m.fmt(v)} on average"
            }
            add("mb.${m.id}", text, "The average of each month with 10 or more days of ${m.noun}, $kept.")
        }
        // clock times (4)
        val sleeps = ds.mapNotNull { r -> r.night?.let { r.date to it } }
        if (sleeps.size >= MIN) {
            fun mins(t: Instant): Int = t.atZone(zone).let { it.hour * 60 + it.minute }
            fun noon(t: Instant): Int = mins(t).let { if (it >= 720) it - 720 else it + 720 }
            val wakes = sleeps.filter { mins(it.second.end) in 180..720 }
            if (wakes.size >= MIN) {
                val e = wakes.minBy { mins(it.second.end) }
                val l = wakes.maxBy { mins(it.second.end) }
                add("clk.wake.early", "Your earliest wake-up: ${Fmt.clock(mins(e.second.end))}, on ${d(e.first)}", "The earliest end of a night (from 03:00 to noon) of ${wakes.size} nights, $kept.")
                add("clk.wake.late", "Your latest wake-up: ${Fmt.clock(mins(l.second.end))}, on ${d(l.first)}", "The latest end of a night (from 03:00 to noon) of ${wakes.size} nights, $kept.")
            }
            val lb = sleeps.maxBy { noon(it.second.start) }
            val eb = sleeps.minBy { noon(it.second.start) }
            add("clk.bed.late", "Your latest night began at ${Fmt.clock(mins(lb.second.start))}, ending on ${d(lb.first)}", "The latest start of a night of ${sleeps.size}, $kept.")
            add("clk.bed.early", "Your earliest night began at ${Fmt.clock(mins(eb.second.start))}, ending on ${d(eb.first)}", "The earliest start of a night of ${sleeps.size}, $kept.")
        }
        // naps (1)
        val naps = ds.flatMap { r -> r.naps.map { r.date to it } }
        if (naps.size >= 3) naps.maxBy { it.second.asleep }.let { (x, n) ->
            add("nap.long", "Your longest nap: ${Fmt.dur(n.asleep)}, on ${d(x)}", "The longest of ${naps.size} naps your band recorded, $kept.")
        }
        // usual ranges (4)
        for (m in listOf(HRV, REST, SLEEP, STEPS)) {
            val vs = values(ds, m, today)
            val n = Stats.norm(vs.map { it.second }, MIN) ?: continue
            val unit = if (m == SLEEP) "nights" else "days"
            val text = when (m) {
                SLEEP -> "You usually sleep between ${Fmt.dur(n.lo.roundToInt())} and ${Fmt.dur(n.hi.roundToInt())} (the middle half of ${n.n} nights)"
                STEPS -> "Your usual full day is between ${Fmt.count(n.lo)} and ${Fmt.count(n.hi)} steps (the middle half of ${n.n} days)"
                else -> "Your ${m.noun} usually sits between ${m.fmt(n.lo).substringBefore(' ')} and ${m.fmt(n.hi)} (the middle half of ${n.n} $unit)"
            }
            add("rng.${m.id}", text, "The middle half (25th to 75th percentile) of every kept value, $kept.")
        }
        // changes (2): the first 30 days against the last 30, 60 days or more apart
        for (m in listOf(VO2, REST)) {
            val vs = values(ds, m, today)
            if (vs.size < 10) continue
            val a = vs.filter { it.first.isBefore(vs.first().first.plusDays(30)) }
            val b = vs.filter { it.first.isAfter(vs.last().first.minusDays(30)) }
            if (a.size < 5 || b.size < 5 || ChronoUnit.DAYS.between(vs.first().first, vs.last().first) < 60) continue
            val av = a.map { it.second }.average()
            val bv = b.map { it.second }.average()
            val name = if (m == VO2) "Your VO2 max from the band" else "Your resting heart rate"
            add("chg.${m.id}", "$name moved from ${m.fmt(av)} to ${m.fmt(bv)} between ${monthName(YearMonth.from(a.first().first), today)} and ${monthName(YearMonth.from(b.last().first), today)}",
                "The average of the first 30 days with ${m.noun} against the last 30, $kept.")
        }
        return out
    }

    /**
     * Today's fact: the one already picked for [today] if it still has a line, else one of the patterns not shown in the
     * [GAP_DAYS] days before today, chosen by the date (the same all day). Null when every pattern was shown recently.
     */
    fun pick(all: List<Fact>, today: LocalDate, shown: List<FactPick>): Fact? {
        shown.lastOrNull { it.date == today }?.let { p -> all.firstOrNull { it.id == p.id }?.let { return it } }
        val recent = shown.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(GAP_DAYS)) }.map { it.id }.toSet()
        val free = all.filter { it.id !in recent }.sortedBy { it.id }
        if (free.isEmpty()) return null
        val i = Math.floorMod(today.toEpochDay() * 37 + 11, free.size.toLong()).toInt()
        return free[i]
    }

    // ------------------------------------------------------------ U11 your year

    /** The year's twelve facts are the first twelve of these that have a line. */
    val YEAR_ORDER = listOf(
        "tot.steps", "tot.km", "tot.beats", "tot.sleep", "rec.steps.hi", "rec.sleep.hi", "rec.rest.lo", "rec.hrv.hi",
        "cnt.steps10k", "run.steps8k", "cnt.sleep730", "run.sleep7h", "wd.steps", "we.steps", "tot.climb", "rec.km.hi",
        "rec.vo2.hi", "clk.wake.early", "nap.long", "rng.rest", "rng.hrv", "rec.beats.hi", "rec.deep.hi", "rec.climb.hi",
    )

    /** The year a "Your year" screen shows on [today]: the year before during the first week of January. */
    fun yearOf(today: LocalDate): Int = if (today.monthValue == 1 && today.dayOfMonth <= 7) today.year - 1 else today.year

    fun year(days: List<DayRec>, year: Int, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): YearSum {
        val end = minOf(today, LocalDate.of(year, 12, 31).plusDays(1))
        val ds = days.filter { it.date.year == year && it.date.isBefore(end.plusDays(1)) }
        val all = all(ds, end, zone, "$year").associateBy { it.id }
        val facts = YEAR_ORDER.mapNotNull { all[it] }.take(12)
        fun bestMonth(m: Met, hi: Boolean) = months(values(ds, m, end)).let { ms -> (if (hi) ms.maxByOrNull { it.second } else ms.minByOrNull { it.second })?.let { it.first to m.avg(it.second) } }
        // the biggest change: first full month against the last, the largest change against the year's spread
        val change = listOf(
            Triple(REST, "Resting heart rate", false), Triple(HRV, "HRV", false), Triple(VO2, "VO2 max from the band", false),
            Triple(Met("weight", "weight", { it.weight }, { Fmt.kg(it) }, false), "Weight", false), Triple(STEPS, "Steps a day", true),
        ).mapNotNull { (m, name, _) ->
            val vs = values(ds, m, end)
            val ms = months(vs)
            if (ms.size < 2) return@mapNotNull null
            val sd = Stats.norm(vs.map { it.second }, MIN)?.sd ?: return@mapNotNull null
            val (a, av) = ms.first()
            val (b, bv) = ms.last()
            abs(bv - av) / sd to YearChange(name, a, if (m == STEPS) Fmt.count(av) else m.fmt(av), b, if (m == STEPS) Fmt.count(bv) else m.fmt(bv))
        }.maxByOrNull { it.first }?.second
        return YearSum(year, ds.size, facts, bestMonth(STEPS, true), bestMonth(SLEEP, true), change)
    }
}

/** U11: the biggest change of the year: the first full month's average against the last one's. */
data class YearChange(val name: String, val fromMonth: YearMonth, val from: String, val toMonth: YearMonth, val to: String)

/** U11: the year in one place. [experiments] are the finished experiments that worked (none until the experiment builder). */
data class YearSum(
    val year: Int, val days: Int, val facts: List<Fact>, val bestSteps: Pair<YearMonth, String>?, val bestSleep: Pair<YearMonth, String>?,
    val change: YearChange?, val experiments: List<String> = emptyList(),
) {
    /** Under 30 kept days the screen says the year is thin. */
    val thin: Boolean get() = days < 30
}

// ---------------------------------------------------------------- U13 moments of the day

enum class DayMoment(val word: String) {
    WAKING("Morning"), MIDDAY("Midday"), WORKOUT_HOUR("Your workout hour"), AFTER_WORKOUT("After your workout"), EVENING("Evening"), DAY("Day");
}

object Moments {
    /** A usual workout hour needs this many band workouts or circuits in [WORKOUT_DAYS] days. */
    const val MIN_WORKOUTS = 4
    const val WORKOUT_DAYS = 28L

    /** Round 7 C-159: WAKING lasts this long from the wake. */
    const val WAKING_MIN = 180
    /** Round 7 C-159: with no band wake yet today, WAKING starts this long before the usual wake (05:00 for 07:00). */
    const val EARLY_MIN = 120

    /**
     * The moment at [nowMin] (minutes after midnight): AFTER_WORKOUT within 2 h of a workout's end ([sinceWorkoutMin]),
     * then WORKOUT_HOUR within 60 min of the usual start ([workoutHour]), then WAKING for 3 h from the band's final wake
     * ([wakeMin]), then EVENING, then (no band wake yet) WAKING for 3 h from 2 h before the usual wake ([usualWakeMin],
     * else from 05:00), then MIDDAY 11:00-14:00, else DAY.
     * Round 7 C-159: the windows follow the plan. EVENING runs from 18:00, or 3 h before tonight's lights out ([bedMin]) if
     * earlier, through the night to 04:00, or to 1 h after lights out if later; WAKING has no 11:00 cap. So a 13:30 wake
     * gets "This morning" from 13:30 and a 05:10 lights out keeps "This evening" to 06:10, never DAY from 04:00 or a
     * guessed morning before the user has slept. For a 23:00 to 07:00 plan nothing changes.
     */
    fun of(nowMin: Int, wakeMin: Int?, workoutHour: Int?, sinceWorkoutMin: Int?, bedMin: Int?, usualWakeMin: Int? = null): DayMoment {
        if (sinceWorkoutMin != null && sinceWorkoutMin in 0..120) return DayMoment.AFTER_WORKOUT
        if (workoutHour != null && abs(nowMin - workoutHour * 60) <= 60) return DayMoment.WORKOUT_HOUR
        if (wakeMin != null && Math.floorMod(nowMin - wakeMin, 1440) < WAKING_MIN) return DayMoment.WAKING
        if (evening(nowMin, bedMin)) return DayMoment.EVENING
        val guess = usualWakeMin?.let { it - EARLY_MIN } ?: 300
        if (wakeMin == null && Math.floorMod(nowMin - guess, 1440) < WAKING_MIN) return DayMoment.WAKING
        if (nowMin in 660 until 840) return DayMoment.MIDDAY
        return DayMoment.DAY
    }

    /** Round 7 C-159: the EVENING window of [of] on a noon-to-noon line (minutes after noon), so a lights out after
     *  midnight sits after the evening that leads to it. */
    private fun evening(nowMin: Int, bedMin: Int?): Boolean {
        fun line(m: Int) = Math.floorMod(m - 720, 1440)
        val bed = bedMin?.let { line(it) }
        val from = minOf(line(18 * 60), bed?.let { (it - 180).coerceAtLeast(0) } ?: Int.MAX_VALUE)
        val to = maxOf(line(4 * 60), bed?.let { (it + 60).coerceAtMost(1440) } ?: 0)
        return line(nowMin) in from until to
    }

    /** The usual workout start hour: the median start hour of the band's workouts and circuits in the last 28 days; null under 4. */
    fun usualHour(starts: List<Instant>, now: Instant, zone: ZoneId): Int? {
        val from = now.minusSeconds(WORKOUT_DAYS * 86_400)
        val hs = starts.filter { it.isAfter(from) && !it.isAfter(now) }.map { it.atZone(zone).let { z -> z.hour + z.minute / 60.0 } }
        if (hs.size < MIN_WORKOUTS) return null
        return Stats.median(hs)!!.roundToInt() % 24
    }

    /**
     * The cards each moment puts first (after the pins). 5.2 B1: the morning adds N8's day after an event and T13's look-alike
     * morning; the evening puts the cards with a time on them first (the data check before bed, lights out, the gap to close,
     * the spikes to label), then the day in one line, so REDLINE's two-card moment slot ([MomentSlot]) carries the right ones.
     */
    fun leads(m: DayMoment): List<String> = when (m) {
        DayMoment.WAKING -> listOf("lastnight", "readiness", "aftermath", "lookalike", "fact")
        DayMoment.MIDDAY -> listOf("steps", "besthour", "bestslot")
        DayMoment.WORKOUT_HOUR -> listOf("effort")
        DayMoment.AFTER_WORKOUT -> listOf("workout")
        DayMoment.EVENING -> listOf("datacheck", "sleepop", "closegap", "spikes", "daysentence", "promise")
        DayMoment.DAY -> emptyList()
    }

    /** The cards that show only in their moment (an insight shows once, when it matters). */
    fun shows(id: String, m: DayMoment, nowMin: Int): Boolean = when (id) {
        "effort" -> m == DayMoment.WORKOUT_HOUR
        "workout" -> m == DayMoment.AFTER_WORKOUT
        "daysentence" -> m == DayMoment.EVENING
        "fact" -> nowMin in 240 until 840
        // 5.2 B1, T13: a morning card, 04:00 to noon (the guess's hours)
        "lookalike" -> nowMin in 240 until 720
        else -> true
    }
}

/**
 * 5.2 B1 (U13 on REDLINE): the moment slot on the REDLINE Today board. The board draws steps, the small rows, the hours
 * moved, still now, last night with readiness and the 24 h strip itself, so the slot holds the cards with a time or an
 * event on them, in the CLEAR order for this moment ([BoardOrder.order] with [Moments.leads]): the first [MAX] that draw,
 * then one line naming the rest. A fix card ("sharing": the band sends no heart rate) goes first whatever the moment.
 */
object MomentSlot {
    const val MAX = 2

    /** Cards the REDLINE board already draws in its own blocks (never twice). */
    val ON_BOARD = setOf("readiness", "heartnow", "steps", "lastnight", "dashboard", "pace", "move")

    /**
     * Cards that show every day, not at a moment: never in the slot. Round 6 P-98: REDLINE has no pin board, so each has
     * its own place instead: Games, Quick log and AI insights in Tools, the week catch-up (x414b:catch/week) and On this
     * day as WEEK rows, experiments on WEEK > Experiments.
     */
    val DAILY = setOf("games", "weekcatch", "quicklog", "ai", "onthisday", "experiment")

    /** Fix cards: first in the slot whatever the moment. */
    val FIRST = listOf("sharing")

    /**
     * The slot's candidates in order: [FIRST], then the pinned cards (in pin order), then the CLEAR order (the floor after
     * a miss, the moment's [leads], the rest in [order]), without the board's own cards, the every-day cards and the
     * [hidden] ones. Each candidate still draws only when its own rule says so. Round 6 C-139: REDLINE passes no pins,
     * order or hidden set (no REDLINE screen edits them, so a 5.x setting never decides the Tools slot).
     */
    fun ids(all: List<String>, pins: List<String>, order: List<String>, hidden: Set<String>, floorFirst: Boolean, leads: List<String>): List<String> {
        val o = BoardOrder.order(all, emptyList(), order, hidden, floorFirst, leads)
            .filter { it !in ON_BOARD && it !in DAILY }
        val pinned = pins.filter { it in o && it !in FIRST }.take(BoardOrder.MAX_PINS)
        return FIRST.filter { it in o } + pinned + o.filter { it !in FIRST && it !in pinned }
    }

    /** The slot's title for the moment ("Now · This morning"); with U13 off ([moments] false) just "Now". */
    fun label(m: DayMoment, moments: Boolean): String? = if (!moments) null else when (m) {
        DayMoment.WAKING -> "This morning"
        DayMoment.MIDDAY -> "Midday"
        DayMoment.WORKOUT_HOUR -> "Your workout hour"
        DayMoment.AFTER_WORKOUT -> "After your workout"
        DayMoment.EVENING -> "This evening"
        DayMoment.DAY -> null
    }
}

// ---------------------------------------------------------------- V6 pin board

object BoardOrder {
    const val MAX_PINS = 4

    fun parse(s: String?): List<String> = s?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct().orEmpty()
    fun join(l: List<String>): String? = l.distinct().takeIf { it.isNotEmpty() }?.joinToString(",")

    /**
     * The user's order of every card in [all]: their [order] (unknown ids dropped), with a card they never placed put
     * right after the card it follows in [all] (so a card added later lands where it belongs).
     */
    fun base(all: List<String>, order: List<String>): List<String> {
        val out = order.filter { it in all }.distinct().toMutableList()
        for ((i, id) in all.withIndex()) {
            if (id in out) continue
            val prev = all.subList(0, i).lastOrNull { it in out }
            out.add(if (prev == null) 0 else out.indexOf(prev) + 1, id)
        }
        return out
    }

    /** Today's order: pins first (in pin order, up to 4), then "floor" when it leads, then the moment's [leads], then the rest
     *  in the user's order; hidden cards left out (a hidden card is never shown, pinned or not). */
    fun order(all: List<String>, pins: List<String>, order: List<String>, hidden: Set<String>, floorFirst: Boolean, leads: List<String>): List<String> {
        val out = LinkedHashSet<String>()
        pins.filter { it in all && it !in hidden }.take(MAX_PINS).forEach { out += it }
        if (floorFirst && "floor" in all && "floor" !in hidden) out += "floor"
        leads.filter { it in all && it !in hidden }.forEach { out += it }
        base(all, order).filter { it !in hidden }.forEach { out += it }
        return out.toList()
    }

    /** Pin or unpin [id]; null = already 4 pinned (unpin one first). */
    fun togglePin(pins: List<String>, id: String): List<String>? = when {
        id in pins -> pins - id
        pins.size >= MAX_PINS -> null
        else -> pins + id
    }

    /** Move [id] one place up (or down) in [list]; unchanged at an end. */
    fun move(list: List<String>, id: String, up: Boolean): List<String> {
        val i = list.indexOf(id)
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j !in list.indices) return list
        return list.toMutableList().also { val t = it[i]; it[i] = it[j]; it[j] = t }
    }
}
