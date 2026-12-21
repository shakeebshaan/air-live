package app.small.airlive

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.10 "Your day in context", fork A (Pulse): the heart in the day.
 * - O2 Minutes at each heart rate: the day's band minutes binned by 5 bpm, with the shape of your usual day behind them.
 * - O3 Where your heartbeats went: every minute with a reading put in one block (asleep, in a workout, walking, cycling, in
 *   a vehicle, still, not known) and the block's share of the day's beats.
 * - O4 Calm minutes: awake, still (the stressed minutes' own still rule) and within 10 bpm of resting, the longest calm
 *   stretch and the balance against the stressed minutes of the same day.
 * - O15 Your reset menu: your own short actions, offered when stressed minutes pile up or a spike was caught; one tap logs
 *   the one you took and the band's heart rate 10 minutes later shows which works for you.
 * - T2 Meeting load: calendar busy hours a day against stressed minutes, that night's sleep and the next morning.
 * - T13 Last time you looked like this: the past mornings closest to this one in resting rate, HRV, sleep and skin
 *   temperature, by plain arithmetic, and how those days went.
 * The logic here is pure (JVM-tested); PulseAndroid.kt reads the band's minutes, sleeps, workouts, the phone's activity
 * changes and the calendar and runs it on one background thread. Every heart value is the band's.
 */

/** O3: the block a minute of the day is put in (first match wins, in this order). */
enum class BeatBlock(val word: String) {
    ASLEEP("Asleep"), WORKOUT("In a workout"), WALK("Walking"), BIKE("Cycling"), VEHICLE("In a vehicle"), STILL("Still"), UNKNOWN("Not known")
}

/** O3: one block's minutes with a reading, its beats (the sum of its minute rates) and its average rate. */
data class BlockSum(val block: BeatBlock, val minutes: Int, val beats: Long) {
    val avg: Int get() = if (minutes == 0) 0 else (beats.toDouble() / minutes).roundToInt()
}

/** Where the resting rate behind the calm minutes came from. */
enum class RestFrom { DAY, USUAL }

/** O4: one day's calm minutes, its stressed minutes (same still rule), the longest calm stretch and the resting rate used. */
data class Calm(val calm: Int, val stressed: Int, val longestFrom: Int, val longestLen: Int, val rest: Int, val from: RestFrom)

/**
 * O2-O4: one day as worked out. [counts] = minutes at each whole bpm (index = bpm, 0-255); [worn] minutes with a reading;
 * [upTo] = the minutes of the day covered (today: up to now); [stamp] the day's local midnight (epoch ms).
 */
class PulseDay(
    val date: LocalDate, val counts: IntArray, val worn: Int, val upTo: Int, val stamp: Long,
    val blocks: List<BlockSum>, val calm: Calm?, val tagged: Boolean,
)

/** O15: one tap on a reset action, and the band's heart-rate change 10 minutes later (null = not known yet or no readings). */
data class ResetTake(val t: Long, val action: String, val before: Int? = null, val after: Int? = null) {
    val change: Int? get() = if (before != null && after != null) after - before else null
    fun line() = "$t,${action.replace(',', ' ').replace('\n', ' ')}"

    companion object {
        fun parse(l: String): ResetTake? {
            val i = l.indexOf(',')
            if (i <= 0) return null
            val t = l.substring(0, i).toLongOrNull() ?: return null
            val a = l.substring(i + 1).trim()
            return if (a.isEmpty()) null else ResetTake(t, a)
        }
    }
}

/** O15: an action's record: times taken, the changes known, their average. */
data class ResetRecord(val action: String, val taken: Int, val known: Int, val avg: Double?)

/** O15: the pile-up check right now: stressed minutes in the last hour, a spike caught in it, and whether to offer. */
data class Pile(val stressed: Int, val spike: Boolean) {
    val on: Boolean get() = stressed >= Pulse.PILE_MIN || spike
}

/** T2: one calendar event as read (busy, not declined, not all day). */
data class MeetEv(val start: Long, val end: Long)

/** T2: one day's meetings: hours (overlaps counted once), count, back-to-back runs and the longest run. */
data class MeetDay(val date: LocalDate, val minutes: Int, val count: Int, val runs: Int, val longest: Int) {
    val kind: MeetKind get() = Pulse.meetKind(minutes)
}

enum class MeetKind(val word: String, val rule: String) {
    NONE("No meetings", "none"), LIGHT("Light", "under 1 h"), MEDIUM("Medium", "1 h to 3 h"), HEAVY("Heavy", "over 3 h")
}

/** T2: a group's days and its averages (each with its own n: a day missing a value is left out of that average only). */
data class MeetGroup(
    val kind: MeetKind, val days: Int,
    val stress: Double?, val stressN: Int, val asleep: Double?, val asleepN: Int, val ready: Double?, val readyN: Int,
)

data class MeetLoad(val days: List<MeetDay>, val groups: List<MeetGroup>, val skipped: Int)

/** T13: a morning's four numbers (null = the band did not give it). */
data class LookMorning(val date: LocalDate, val rest: Double?, val hrv: Double?, val asleep: Int?, val skin: Double?) {
    val have: Int get() = listOf(rest, hrv, asleep?.toDouble(), skin).count { it != null }
}

/** T13: a past morning close to this one, and how the day and the night after went. */
data class LookMatch(
    val m: LookMorning, val distance: Double, val steps: Int?, val stressed: Int?, val nextAsleep: Int?, val nextRest: Double?,
)

/** T13: this morning, the closest past ones, the spreads used (null = too few to use that number) and the days searched. */
data class LookAlike(
    val today: LookMorning, val matches: List<LookMatch>, val searched: Int, val skipped: Int,
    val spreadRest: Double?, val spreadHrv: Double?, val spreadAsleep: Double?, val spreadSkin: Double?,
)

data class PulseUi(
    val ready: Boolean = false,
    /** When the days were last worked out (epoch ms; 0 = not yet). */
    val at: Long = 0L,
    /** O2-O4: the last 15 days and the day shown with the 14 days before it. */
    val days: Map<LocalDate, PulseDay> = emptyMap(),
    /** O15: your actions in your order, the taps with their changes (newest last), the check right now. */
    val resets: List<String> = emptyList(),
    val taken: List<ResetTake> = emptyList(),
    val pile: Pile? = null,
    /** T2: the last 30 days of meetings (null = not read: no calendar access or nothing read yet). */
    val meet: MeetLoad? = null,
)

sealed interface PulseCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/pulse: drop this part's live state. */
    data object Cleared : PulseCmd
    data class Add(val action: String) : PulseCmd
    data class Remove(val action: String) : PulseCmd
    data class Move(val action: String, val up: Boolean) : PulseCmd
    data class Take(val action: String) : PulseCmd
}

object Pulse {
    const val MIN_MS = 60_000L
    /** O2: bins of this many bpm. */
    const val BIN = 5
    /** O2: the day needs this many minutes with a reading; the usual needs this many days of 60 minutes or more. */
    const val DAY_MIN = 60
    const val USUAL_DAYS = 3
    /** O2 / O4: the usual comes from the days before the one shown. */
    const val USUAL_SPAN = 14
    /** O3: a phone activity change stands for at most this long without a new one. */
    const val MARK_MAX_MS = 12 * 3_600_000L
    /** O3: band steps in a minute that count as walking when the phone saw no activity. */
    const val WALK_STEPS = 60
    /** O4: within this many bpm of resting. */
    const val CALM_OVER_REST = 10
    /** O4: a day counts towards the usual calm minutes with this much band wear; the usual needs this many days. */
    const val CALM_WEAR = 360
    const val CALM_DAYS = 5
    /** O15: stressed minutes in the last hour that call for the offer; actions offered; takes before an action ranks. */
    const val PILE_MIN = 15
    const val OFFER = 3
    const val RANK_TAKES = 3
    const val MAX_ACTIONS = 8
    val SUGGESTED = listOf("A 5-minute walk", "A glass of water", "Two minutes of breathing")
    /** O15: a nudge at most every 2 hours, only from 08:00 to 22:00. */
    const val NUDGE_GAP_MS = 2 * 3_600_000L
    const val NUDGE_FROM_H = 8
    const val NUDGE_TO_H = 22
    /** T2: meetings starting this close after the last one ends are back to back. */
    const val B2B_MIN = 5
    const val MEET_DAYS = 30
    const val GROUP_DAYS = 3
    /** T13: the last days left out of the search, the days it needs, the spread's window and its least values. */
    const val LOOK_SKIP = 7
    const val LOOK_NEED = 30
    const val SPREAD_DAYS = 90
    const val SPREAD_MIN = 10
    const val LOOK_SHOW = 3

    // ---------------------------------------------------------------- O2

    /** Minutes at each whole bpm (0-255) from [hr] over the first [upTo] minutes; 0 = no reading. */
    fun counts(hr: IntArray, upTo: Int = hr.size): IntArray {
        val c = IntArray(256)
        for (i in 0 until min(upTo, hr.size)) { val v = hr[i]; if (v in 1..255) c[v]++ }
        return c
    }

    /** The value at share [p] (0-1) of the minutes counted in [c] (nearest rank); null = none counted. */
    fun pctl(c: IntArray, p: Double): Int? {
        val n = c.sum()
        if (n == 0) return null
        val rank = max(1, kotlin.math.ceil(p * n).toInt())
        var acc = 0
        for (v in c.indices) { acc += c[v]; if (acc >= rank) return v }
        return c.indices.last { c[it] > 0 }
    }

    /** The share (0-100) of the minutes in [c] above [bpm]. */
    fun above(c: IntArray, bpm: Int): Double {
        val n = c.sum()
        if (n == 0) return 0.0
        var a = 0
        for (v in bpm + 1 until c.size) a += c[v]
        return 100.0 * a / n
    }

    /** O2: the usual days behind [date] (the [USUAL_SPAN] days before it with [DAY_MIN]+ minutes, tagged days out). */
    data class UsualShape(val shares: DoubleArray, val pooled: IntArray, val days: Int, val skipped: Int)

    fun usual(days: Map<LocalDate, PulseDay>, date: LocalDate, skip: Set<LocalDate>): UsualShape? {
        val shares = DoubleArray(256)
        val pooled = IntArray(256)
        var n = 0
        var skipped = 0
        for (k in 1..USUAL_SPAN) {
            val d = days[date.minusDays(k.toLong())] ?: continue
            if (d.worn < DAY_MIN) continue
            if (d.tagged || d.date in skip) { skipped++; continue }
            val tot = d.counts.sum().toDouble()
            for (v in 0 until 256) { shares[v] += d.counts[v] / tot; pooled[v] += d.counts[v] }
            n++
        }
        if (n < USUAL_DAYS) return null
        for (v in 0 until 256) shares[v] /= n
        return UsualShape(shares, pooled, n, skipped)
    }

    /** How many usual days [usual] would have (for the "so far" line when it has too few). */
    fun usualCount(days: Map<LocalDate, PulseDay>, date: LocalDate, skip: Set<LocalDate>): Int =
        (1..USUAL_SPAN).count { k -> days[date.minusDays(k.toLong())]?.let { it.worn >= DAY_MIN && !it.tagged && it.date !in skip } == true }

    /** O2 as drawn: 5-bpm bins from [lo] (each bin = [lo] + i * BIN to + BIN - 1), the day's minutes and the usual scaled. */
    data class Histo(
        val lo: Int, val day: List<Int>, val usual: List<Double>?, val dayMid: Int, val usualMid: Int?,
        val high: Int?, val dayAbove: Double?, val usualAbove: Double?, val usualDays: Int, val skipped: Int,
    )

    fun histo(day: PulseDay, u: UsualShape?): Histo? {
        if (day.worn < DAY_MIN) return null
        val c = day.counts
        val vals = c.indices.filter { c[it] > 0 } + (u?.let { uu -> uu.pooled.indices.filter { uu.pooled[it] > 0 } } ?: emptyList())
        val lo = (vals.min() / BIN) * BIN
        val hi = (vals.max() / BIN) * BIN
        val nb = (hi - lo) / BIN + 1
        val dayBins = List(nb) { b -> (0 until BIN).sumOf { c.getOrElse(lo + b * BIN + it) { 0 } } }
        val total = c.sum().toDouble()
        val usualBins = u?.let { uu -> List(nb) { b -> (0 until BIN).sumOf { uu.shares.getOrElse(lo + b * BIN + it) { 0.0 } } * total } }
        val high = u?.let { pctl(it.pooled, 0.9) }
        return Histo(
            lo, dayBins, usualBins, pctl(c, 0.5)!!, u?.let { pctl(it.pooled, 0.5) }, high,
            high?.let { above(c, it) }, u?.let { uu -> high?.let { above(uu.pooled, it) } }, u?.days ?: 0, u?.skipped ?: 0,
        )
    }

    // ---------------------------------------------------------------- O3

    /**
     * The phone's activity per minute of a day from its changes ([marks], any order): each change stands until the next one
     * or [MARK_MAX_MS], whichever comes first; minutes before the first change of the day take the last one before the
     * day (within the same limit). Null = no activity known for that minute.
     */
    fun doings(dayStart: Long, size: Int, marks: List<DoingMark>): Array<Doing?> {
        val out = arrayOfNulls<Doing>(size)
        val ms = marks.sortedBy { it.t }
        for (i in ms.indices) {
            val m = ms[i]
            val end = min(ms.getOrNull(i + 1)?.t ?: Long.MAX_VALUE, m.t + MARK_MAX_MS)
            val a = Math.floorDiv(m.t - dayStart, MIN_MS).coerceIn(0, size.toLong()).toInt()
            val b = if (end == Long.MAX_VALUE) size else Math.floorDiv(end - dayStart + MIN_MS - 1, MIN_MS).coerceIn(0, size.toLong()).toInt()
            for (k in a until b) out[k] = m.what
        }
        return out
    }

    /** A mask of the minutes of a day covered by [spans] (start, end in epoch ms). */
    fun mask(dayStart: Long, size: Int, spans: List<Pair<Long, Long>>): BooleanArray {
        val out = BooleanArray(size)
        for ((a, b) in spans) {
            val i = Math.floorDiv(a - dayStart, MIN_MS).coerceIn(0, size.toLong()).toInt()
            val j = Math.floorDiv(b - dayStart + MIN_MS - 1, MIN_MS).coerceIn(0, size.toLong()).toInt()
            for (k in i until j) out[k] = true
        }
        return out
    }

    /** The block of one minute: asleep, then a workout, then the phone's activity, then [WALK_STEPS]+ band steps, else not known. */
    fun blockOf(asleep: Boolean, work: Boolean, doing: Doing?, steps: Int): BeatBlock = when {
        asleep -> BeatBlock.ASLEEP
        work -> BeatBlock.WORKOUT
        doing == Doing.WALK || doing == Doing.RUN -> BeatBlock.WALK
        doing == Doing.BIKE -> BeatBlock.BIKE
        doing == Doing.VEHICLE -> BeatBlock.VEHICLE
        doing == Doing.STILL -> BeatBlock.STILL
        steps >= WALK_STEPS -> BeatBlock.WALK
        else -> BeatBlock.UNKNOWN
    }

    /** O3: the day's minutes with a reading put in blocks, in [BeatBlock] order (blocks with no minutes left out). */
    fun blocks(hr: IntArray, steps: IntArray?, asleep: BooleanArray, work: BooleanArray, doing: Array<Doing?>, upTo: Int = hr.size): List<BlockSum> {
        val mins = IntArray(BeatBlock.entries.size)
        val beats = LongArray(BeatBlock.entries.size)
        for (i in 0 until min(upTo, hr.size)) {
            val v = hr[i]
            if (v <= 0) continue
            val b = blockOf(asleep.getOrElse(i) { false }, work.getOrElse(i) { false }, doing.getOrNull(i), steps?.getOrNull(i) ?: 0)
            mins[b.ordinal]++
            beats[b.ordinal] += v.toLong()
        }
        return BeatBlock.entries.filter { mins[it.ordinal] > 0 }.map { BlockSum(it, mins[it.ordinal], beats[it.ordinal]) }
    }

    // ---------------------------------------------------------------- O4

    /** Still the way the stressed minutes are (DayMath.stressMask): no band steps in the 5 minutes around [i]. */
    fun still(steps: IntArray, i: Int): Boolean {
        for (j in (i - 2)..(i + 2)) if (j in steps.indices && steps[j] > 0) return false
        return true
    }

    /** O4: awake, still and at most [CALM_OVER_REST] bpm over [rest] (a reading below resting counts too). */
    fun calmMask(m: Minutes, rest: Double, asleep: BooleanArray, upTo: Int = m.size): BooleanArray {
        val out = BooleanArray(m.size)
        val limit = rest + CALM_OVER_REST
        for (i in 0 until min(upTo, m.size)) {
            val v = m.hr[i]
            if (v <= 0 || asleep.getOrElse(i) { false } || v > limit) continue
            if (still(m.steps, i)) out[i] = true
        }
        return out
    }

    /** The longest run of true in [mask]: start index and length (0 = none). */
    fun longest(mask: BooleanArray): Pair<Int, Int> {
        var best = 0; var bestAt = -1; var i = 0
        while (i < mask.size) {
            if (!mask[i]) { i++; continue }
            var j = i
            while (j < mask.size && mask[j]) j++
            if (j - i > best) { best = j - i; bestAt = i }
            i = j
        }
        return bestAt to best
    }

    /** O4 for one day: calm and stressed minutes by the same still rule, the longest calm stretch, the resting rate used. */
    fun calm(m: Minutes, rest: Double, from: RestFrom, asleep: BooleanArray, upTo: Int = m.size): Calm {
        val c = calmMask(m, rest, asleep, upTo)
        val st = DayMath.stressMask(m, rest, asleep, upTo).count { it }
        val (at, len) = longest(c)
        return Calm(c.count { it }, st, at, len, rest.roundToInt(), from)
    }

    /** O4: the usual calm minutes: the median of the [USUAL_SPAN] days before [date] with [CALM_WEAR]+ minutes worn, from [CALM_DAYS]. */
    data class CalmUsual(val value: Int, val days: Int, val skipped: Int)

    fun calmUsual(days: Map<LocalDate, PulseDay>, date: LocalDate, skip: Set<LocalDate>): Pair<CalmUsual?, Int> {
        val v = ArrayList<Double>()
        var skipped = 0
        for (k in 1..USUAL_SPAN) {
            val d = days[date.minusDays(k.toLong())] ?: continue
            val c = d.calm ?: continue
            if (d.worn < CALM_WEAR) continue
            if (d.tagged || d.date in skip) { skipped++; continue }
            v += c.calm.toDouble()
        }
        return (if (v.size >= CALM_DAYS) CalmUsual(Stats.median(v)!!.roundToInt(), v.size, skipped) else null) to v.size
    }

    // ---------------------------------------------------------------- O15

    /** O15: the stressed minutes in the hour before minute [nowMin] of today's [stress] mask, and a spike caught in it. */
    fun pile(stress: BooleanArray?, nowMin: Int, spikeTimes: List<Long>, nowMs: Long): Pile {
        val n = stress?.let { s -> (max(0, nowMin - 60) until min(nowMin, s.size)).count { s[it] } } ?: 0
        return Pile(n, spikeTimes.any { it in (nowMs - 3_600_000L)..nowMs })
    }

    /** O15: the band's change 10 minutes after a tap at [t]: the average of minutes 9 to 11 after it minus the 5 before it. */
    fun change(t: Long, hrAt: (Long) -> Int): Pair<Int?, Int?> {
        val m0 = Math.floorDiv(t, MIN_MS) * MIN_MS
        val before = (1..5).map { hrAt(m0 - it * MIN_MS) }.filter { it > 0 }
        val after = (9..11).map { hrAt(m0 + it * MIN_MS) }.filter { it > 0 }
        val b = if (before.size >= 3) before.average().roundToInt() else null
        val a = if (after.size >= 2) after.average().roundToInt() else null
        return b to a
    }

    /** O15: each of your actions with its takes and the average change of the ones known. */
    fun records(actions: List<String>, takes: List<ResetTake>): List<ResetRecord> = actions.map { a ->
        val t = takes.filter { it.action == a }
        val k = t.mapNotNull { it.change }
        ResetRecord(a, t.size, k.size, k.takeIf { it.isNotEmpty() }?.average())
    }

    /** O15: what to offer: actions with [RANK_TAKES]+ known changes, the biggest fall first, then the least tried. */
    fun offer(actions: List<String>, takes: List<ResetTake>, n: Int = OFFER): List<ResetRecord> {
        val r = records(actions, takes)
        val ranked = r.filter { it.known >= RANK_TAKES && it.avg != null }.sortedBy { it.avg }
        val rest = (r - ranked.toSet()).sortedWith(compareBy<ResetRecord> { it.taken }.thenBy { actions.indexOf(it.action) })
        return (ranked + rest).take(n)
    }

    /** O15: a nudge may go now: on, between [NUDGE_FROM_H] and [NUDGE_TO_H] local time, [NUDGE_GAP_MS] after the last. */
    fun mayNudge(now: Long, last: Long, zone: ZoneId): Boolean {
        val h = Instant.ofEpochMilli(now).atZone(zone).hour
        return h in NUDGE_FROM_H until NUDGE_TO_H && now - last >= NUDGE_GAP_MS
    }

    /** O15: the list after a command (trimmed, no blanks, no repeats, at most [MAX_ACTIONS]). */
    fun edit(list: List<String>, c: PulseCmd): List<String> = when (c) {
        is PulseCmd.Add -> c.action.trim().replace(',', ' ').replace('\n', ' ').let { a ->
            if (a.isEmpty() || list.any { it.equals(a, ignoreCase = true) } || list.size >= MAX_ACTIONS) list else list + a
        }
        is PulseCmd.Remove -> list - c.action
        is PulseCmd.Move -> {
            val i = list.indexOf(c.action)
            val j = if (c.up) i - 1 else i + 1
            if (i < 0 || j !in list.indices) list else list.toMutableList().also { it[i] = list[j]; it[j] = list[i] }
        }
        else -> list
    }

    // ---------------------------------------------------------------- T2

    /** T2: each day's meetings (by the day they start): overlaps counted once, back-to-back runs and the longest run. */
    fun meetDays(evs: List<MeetEv>, zone: ZoneId): List<MeetDay> =
        evs.groupBy { Instant.ofEpochMilli(it.start).atZone(zone).toLocalDate() }.toSortedMap().map { (d, l) ->
            val s = l.sortedBy { it.start }
            // minutes, overlaps once
            var mins = 0L
            var curA = -1L; var curB = -1L
            for (e in s) {
                if (e.start > curB) { if (curB > curA) mins += curB - curA; curA = e.start; curB = e.end }
                else curB = max(curB, e.end)
            }
            if (curB > curA) mins += curB - curA
            // back-to-back: the next starts at most B2B_MIN after the furthest end so far (overlaps count)
            var runs = 0; var longest = 1; var run = 1; var end = s.first().end
            for (i in 1 until s.size) {
                if (s[i].start - end <= B2B_MIN * MIN_MS) { run++; if (run == 2) runs++ } else run = 1
                longest = max(longest, run)
                end = max(end, s[i].end)
            }
            MeetDay(d, (mins / MIN_MS).toInt(), s.size, runs, if (s.size >= 2) longest else 1)
        }

    fun meetKind(minutes: Int): MeetKind = when {
        minutes <= 0 -> MeetKind.NONE
        minutes < 60 -> MeetKind.LIGHT
        minutes <= 180 -> MeetKind.MEDIUM
        else -> MeetKind.HEAVY
    }

    /**
     * T2: the days from [from] to [to] (complete days: [to] is the day before today) grouped by meeting hours; per group the
     * stressed minutes that day, the asleep minutes of the night that ended the next morning and the next morning's
     * readiness ([ready]); tagged days out and counted.
     */
    fun meetLoad(days: List<MeetDay>, recs: Map<LocalDate, DayRec>, ready: (LocalDate) -> Int?, from: LocalDate, to: LocalDate, skip: Set<LocalDate>): MeetLoad {
        val byDate = days.associateBy { it.date }
        val all = ArrayList<MeetDay>()
        var skipped = 0
        var d = from
        while (!d.isAfter(to)) {
            if (d in skip) skipped++
            else if (recs[d] != null || byDate[d] != null) all += byDate[d] ?: MeetDay(d, 0, 0, 0, 0)
            d = d.plusDays(1)
        }
        val groups = MeetKind.entries.map { k ->
            val ds = all.filter { it.kind == k }
            val st = ds.mapNotNull { recs[it.date]?.stress?.toDouble() }
            val sl = ds.mapNotNull { recs[it.date.plusDays(1)]?.night?.asleep?.toDouble() }
            val rd = ds.mapNotNull { ready(it.date.plusDays(1))?.toDouble() }
            MeetGroup(k, ds.size, st.avgOrNull(), st.size, sl.avgOrNull(), sl.size, rd.avgOrNull(), rd.size)
        }
        return MeetLoad(all, groups, skipped)
    }

    private fun List<Double>.avgOrNull(): Double? = if (isEmpty()) null else average()

    // ---------------------------------------------------------------- T13

    fun morning(r: DayRec): LookMorning = LookMorning(r.date, r.rest, r.hrv, r.night?.asleep, r.skin)

    /** The interquartile range of [v] (null below [SPREAD_MIN] values or when it is 0). */
    fun spread(v: List<Double>): Double? {
        if (v.size < SPREAD_MIN) return null
        val s = v.sorted()
        val iqr = Stats.pctl(s, 0.75) - Stats.pctl(s, 0.25)
        return iqr.takeIf { it > 1e-9 }
    }

    /**
     * T13: the distance between two mornings: the root of the mean, over the numbers both have and that have a spread, of
     * ((past − today) / spread)². Null when they share fewer than 3 such numbers.
     */
    fun distance(a: LookMorning, b: LookMorning, sp: List<Double?>): Double? {
        val pa = listOf(a.rest, a.hrv, a.asleep?.toDouble(), a.skin)
        val pb = listOf(b.rest, b.hrv, b.asleep?.toDouble(), b.skin)
        var sum = 0.0; var n = 0
        for (i in 0..3) {
            val x = pa[i] ?: continue
            val y = pb[i] ?: continue
            val s = sp[i] ?: continue
            val z = (y - x) / s
            sum += z * z; n++
        }
        return if (n >= 3) sqrt(sum / n) else null
    }

    /** T13 for [date] from the kept day lines [recs]: null when that morning has fewer than 3 of the numbers. */
    fun lookAlike(recs: List<DayRec>, date: LocalDate, skip: Set<LocalDate>): LookAlike? {
        val byDate = recs.associateBy { it.date }
        val today = byDate[date]?.let(::morning)?.takeIf { it.have >= 3 } ?: return null
        val window = recs.filter { it.date.isBefore(date) && !it.date.isBefore(date.minusDays(SPREAD_DAYS.toLong())) && it.date !in skip }
        val sp = listOf(
            spread(window.mapNotNull { it.rest }), spread(window.mapNotNull { it.hrv }),
            spread(window.mapNotNull { it.night?.asleep?.toDouble() }), spread(window.mapNotNull { it.skin }),
        )
        // the [LOOK_SKIP] days before this one are left out (they are close by being recent)
        val last = date.minusDays(LOOK_SKIP.toLong())
        var skipped = 0
        val cands = recs.filter { it.date.isBefore(last) }.mapNotNull { r ->
            if (r.date in skip) { skipped++; return@mapNotNull null }
            val m = morning(r)
            if (m.have < 3) return@mapNotNull null
            distance(today, m, sp)?.let { r to (m to it) }
        }
        val best = cands.sortedWith(compareBy<Pair<DayRec, Pair<LookMorning, Double>>> { it.second.second }.thenByDescending { it.first.date }).take(LOOK_SHOW)
        val matches = best.map { (r, md) ->
            val next = byDate[r.date.plusDays(1)]
            LookMatch(md.first, md.second, r.steps, r.stress, next?.night?.asleep, next?.rest)
        }
        return LookAlike(today, if (cands.size >= LOOK_NEED) matches else emptyList(), cands.size, skipped, sp[0], sp[1], sp[2], sp[3])
    }

    // ---------------------------------------------------------------- files (filesDir/pulse)

    fun readActions(dir: File): List<String> = try {
        File(dir, "resets.csv").takeIf { it.exists() }?.zLines()?.map { it.trim() }?.filter { it.isNotEmpty() }?.distinct()?.take(MAX_ACTIONS).orEmpty()
    } catch (_: Exception) { emptyList() }

    fun writeActions(dir: File, list: List<String>) = atomic(File(dir, "resets.csv"), list.joinToString("") { "$it\n" })

    fun readTakes(dir: File, since: Long): List<ResetTake> = try {
        File(dir, "taken.csv").takeIf { it.exists() }?.zLines()?.mapNotNull(ResetTake::parse)?.filter { it.t >= since }?.sortedBy { it.t }.orEmpty()
    } catch (_: Exception) { emptyList() }

    fun writeTakes(dir: File, takes: List<ResetTake>) = atomic(File(dir, "taken.csv"), takes.joinToString("") { it.line() + "\n" })

    fun atomic(f: File, text: String) {
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    /** A clock time from minute [i] of a day ("07:40"). */
    fun clock(i: Int): String = Fmt.clock(i % 1440)

    /** Rounded for a line: "+6", "−4". */
    fun signed(v: Int): String = if (v > 0) "+$v" else if (v < 0) "−${abs(v)}" else "0"
}

object PulseText {
    const val PRIVACY = "The heart in your day (4.10): the reset actions you write yourself and each time you tap one (kept for " +
        "90 days) stay on this phone in the app's private storage (filesDir/pulse) and go with Delete all history. The minutes at each " +
        "heart rate, where your heartbeats went, the calm minutes, the meeting load and the closest past mornings are worked out " +
        "on this phone from what Air Live already reads (the band's heart rate, steps and sleep, the phone's activity changes and " +
        "your calendar's busy times, never their titles) and are not kept in a file of their own. Nothing of it leaves the phone."
    // 5.2 B1: T13's Today card
    val CARDS: Map<String, Src> = mapOf("Last time you looked like this" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf("Last time you looked like this" to "a past morning's own numbers; the closeness sum is on its screen")
    val FEATURES: Map<String, String> = mapOf(
        "Your own short reset actions" to "a list of your own actions and how the band's heart rate went after each",
        "Your meeting hours a day set against" to "a comparison of days with no, light, medium and heavy meetings",
        "Each day of the last 30 with its meetings" to "a list of the days behind the meeting groups",
        "The past mornings closest to this one" to "a search of past mornings by four of the band's numbers",
    )
    val NUMS: List<Num> = listOf(
        Num("pulseHisto", Src.SYNCED, listOf("How many minutes of the day your heart spent at each rate"),
            "Not a fitness or health score: a count of minutes at each heart rate, nothing more.",
            "Minutes with no reading are left out, and synced minutes reach the phone 10 to 40 minutes late.",
            keys = listOf("Minutes at each heart rate")),
        Num("pulseBlocks", Src.WORKED, listOf("The day's heartbeats split by what you were doing"),
            "Not calories or effort: heartbeats counted per block of the day.",
            "The phone's activity detection can be late or wrong, and minutes it did not see stay as not known.",
            keys = listOf("Where your heartbeats went")),
        Num("pulseCalm", Src.WORKED, listOf("Minutes awake, still and within 10 beats of your resting heart rate"),
            "Not a measure of mood: heart rate and movement only.",
            "A still minute with a low heart rate counts even on a busy day, and the resting rate used can be a day old.",
            keys = listOf("Calm minutes")),
    )
}

object PulsePart : OutPart {
    private var lastKey: Any? = null
    private var lastAt = 0L
    @Volatile private var dir: File? = null

    override fun init(app: Context) {
        val d = File(app.filesDir, "pulse")
        dir = d
        val acts = Pulse.readActions(d)
        val takes = Pulse.readTakes(d, System.currentTimeMillis() - 90 * 86_400_000L)
        Out.set { it.copy(pulse = it.pulse.copy(ready = true, resets = acts, taken = takes)) }
    }

    /** Works the days out again (off the main thread) at most once a minute when their inputs changed, and every 5 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        val key = listOf(s.heartStamp, s.history?.readAt, s.hist.past?.date, s.ins?.today, s.ins?.year?.size, s.out.pulse.taken.size, s.out.plans.spikes.size)
        if (key == lastKey && s.out.pulse.at != 0L && now - s.out.pulse.at < 5 * 60_000L) return
        lastAt = now
        lastKey = key
        PulseWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Pulse) return
        val d = dir
        when (val p = c.c) {
            is PulseCmd.Cleared -> {
                lastKey = null; lastAt = 0L
                Out.set { it.copy(pulse = PulseUi(ready = true)) }
            }
            is PulseCmd.Take -> {
                val t = ResetTake(System.currentTimeMillis(), p.action)
                val list = Out.state.pulse.taken + t
                Out.set { it.copy(pulse = it.pulse.copy(taken = list)) }
                d?.let { Pulse.writeTakes(it, list) }
                lastKey = null
            }
            else -> {
                val list = Pulse.edit(Out.state.pulse.resets, p)
                Out.set { it.copy(pulse = it.pulse.copy(resets = list)) }
                d?.let { Pulse.writeActions(it, list) }
            }
        }
    }
}
