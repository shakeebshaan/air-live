package app.small.airlive

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.9 "Sleep 2", fork N (the night read closely): P3 sleep cycles, P4 wake-ups and your usual wake-up minute, P6
 * wind-down slope, P10 night oxygen spread, P13 fast-heart minutes while asleep, P14 waking heart response. This file is the
 * pure part: every rule and number here is tested off the phone (CyclesTest). The Android side is CyclesAndroid.kt
 * ([CyclesWork]); the sections on Last night and the 30-night screen are ClearCycles.kt.
 *
 * Every heart value and every SpO2 reading is the band's; the stages are the band's estimate. The rounds, the wake-ups, the
 * wind-down minute, the fast-heart minutes and the waking rise are worked out on this phone, and each says how on screen.
 * Nothing here is a diagnosis.
 */

private const val MIN_MS = 60_000L

/** P3: one round of the night, from its start to the end of its REM (epoch ms), with its stage minutes. */
data class CycleRound(val fromMs: Long, val toMs: Long, val light: Int, val deep: Int, val rem: Int, val awake: Int) {
    val minutes: Int get() = ((toMs - fromMs) / MIN_MS).toInt()
    /** A full round holds light, deep and REM sleep. */
    val full: Boolean get() = light > 0 && deep > 0 && rem > 0
}

/** P4: one wake-up of 5 minutes or more inside the night, with the bedroom check's brightest light and loudest minute in it (null = not on). */
data class WakeUp(val fromMs: Long, val toMs: Long, val lux: Float? = null, val db: Float? = null) {
    val minutes: Int get() = ((toMs - fromMs + 30_000L) / MIN_MS).toInt()
}

/**
 * P6: the band's heart rate per minute over the [Cycles.WIND_MIN] minutes before the sleep start ([hr], oldest first, 0 = no
 * reading), the night's average while asleep ([level]), and how many minutes before sleep it came within 10 beats of it
 * ([within]; null = too few readings; [already] = it was within 10 beats all along).
 */
data class WindSlope(val hr: List<Int>, val level: Int, val within: Int?, val already: Boolean, val covered: Int)

/** P10: one dip under 90 %: a run of readings under it, its first and last reading and its lowest. */
data class Spo2Dip(val fromMs: Long, val toMs: Long, val low: Double, val readings: Int)

/** P10: the night's SpO2 readings: their count, and from more than 10 of them the spread and the dips. */
data class Spo2Night(
    val count: Int, val low: Double? = null, val p10: Double? = null, val p90: Double? = null, val high: Double? = null,
    val dips: List<Spo2Dip> = emptyList(),
) {
    val shown: Boolean get() = count > Cycles.SPO2_MIN && low != null
}

/** P13: one stretch of fast-heart minutes while asleep, its highest minute, and the bedroom check beside it (null = not on). */
data class FastStretch(val fromMs: Long, val toMs: Long, val peak: Int, val lux: Float? = null, val db: Float? = null) {
    val minutes: Int get() = ((toMs - fromMs) / MIN_MS).toInt()
}

/** P13: the night's middle heart rate while asleep, the minutes more than 20 above it and their stretches. */
data class FastHeart(val middle: Int, val minutes: Int, val stretches: List<FastStretch>, val asleepMin: Int) {
    val limit: Int get() = middle + Cycles.FAST_ABOVE
}

/** P14: the average of the last 30 minutes asleep, the highest 5-minute average in the 45 minutes after waking (still minutes only). */
data class WakingRise(val asleepAvg: Int, val peak: Int, val rise: Int, val toPeak: Int, val stillAfter: Int, val stillAsleep: Int)

/** P13: what sat beside the night: the last bite or meal tap under 3 h before sleep, alcohol taps in the 8 h before. */
data class NightContext(val lateMeal: Long? = null, val lateMealIsBite: Boolean = false, val alcohol: Int = 0)

/** One night read closely (the day it ended on). [spo2] null = Health Connect's SpO2 could not be read. */
data class NightRead(
    val date: LocalDate, val startMs: Long, val endMs: Long,
    val runs: List<StageRun> = emptyList(),
    val rounds: List<CycleRound> = emptyList(),
    val wakes: List<WakeUp> = emptyList(),
    val windDown: WindSlope? = null,
    val spo2: Spo2Night? = null,
    val fast: FastHeart? = null,
    val waking: WakingRise? = null,
    val context: NightContext = NightContext(),
    /** The bedroom check (E9) ran that night: from its own samples (kept about 3 days), else (5.2 B2) from the light and
     *  loudness kept beside that night's wake-ups and fast-heart stretches ([BedKept], 60 days). */
    val bedroom: Boolean = false,
    /** Minutes asleep with a heart reading (the P6 / P13 floors). */
    val hrAsleep: Int = 0,
) {
    val staged: Boolean get() = runs.any { it.stage != 0 }
}

/**
 * 5.2 B2 (P4 / P13): what the bedroom check showed beside one night, kept [Cycles.KEEP_DAYS] days (its own samples go after
 * about 3): [kind] 'n' = the check ran that night (no times), 'w' = a wake-up, 'f' = a fast-heart stretch, each with its
 * brightest light and loudest reading (null = none in reach). One line each in cycles/bednights.csv.
 */
data class BedKept(val date: LocalDate, val kind: Char, val fromMs: Long = 0L, val toMs: Long = 0L, val lux: Float? = null, val db: Float? = null) {
    fun line(): String = listOf(date, kind, fromMs, toMs, lux?.let { Cycles.one(it) } ?: "", db?.let { Cycles.one(it) } ?: "").joinToString(",")

    companion object {
        fun parse(s: String): BedKept? {
            val p = s.trim().split(',')
            if (p.size < 6 || p[1].length != 1 || p[1][0] !in "nwf") return null
            val d = runCatching { LocalDate.parse(p[0]) }.getOrNull() ?: return null
            val a = p[2].toLongOrNull() ?: return null
            val b = p[3].toLongOrNull() ?: return null
            return BedKept(d, p[1][0], a, b, p[4].toFloatOrNull(), p[5].toFloatOrNull())
        }
    }
}

/** A usual from earlier nights: its value, the nights behind it and the tagged nights left out. */
data class CycUsual(val value: Int, val nights: Int, val items: Int = nights, val skipped: Int = 0)

/** P4: the busiest 20-minute slot of the clock over the nights with stages: its start (minutes after midnight), nights in it, of. */
data class WakeSlot(val startMin: Int, val nights: Int, val of: Int) {
    val middle: Int get() = (startMin + Cycles.SLOT_MIN / 2) % 1440
}

/** 5.2 B2 (P4): the bedroom check beside the busiest slot's wake-ups: [nights] with a reading of the slot's [of] nights,
 *  the middle of each night's brightest light ([lux]) and loudest reading ([db]). */
data class SlotBed(val nights: Int, val of: Int, val lux: Float?, val db: Float?)

/** P4: wake-up starts per 20-minute slot over the nights with stages ([counts] by slot index, 72 a day). */
data class WakeClock(val counts: List<Int>, val of: Int, val busiest: WakeSlot?, val skipped: Int)

/** Fork N's live state ([OutUi.cycles]): the nights of the last [Cycles.KEEP_DAYS] days, newest first. */
data class CyclesUi(
    val ready: Boolean = false,
    val nights: List<NightRead> = emptyList(),
    /** When the nights were last worked out (epoch ms; 0 = not yet). */
    val at: Long = 0L,
    /** Health Connect's sleep sessions with stages could be read (false = only the kept stages). */
    val hcStages: Boolean = true,
) {
    /** The night that ended on [d], else the one that ended the day before (the Last night screen's rule). */
    fun night(d: LocalDate): NightRead? = nights.firstOrNull { it.date == d } ?: nights.firstOrNull { it.date == d.minusDays(1) }
}

sealed interface CyclesCmd {
    /** Delete all data (Settings > Band and data): drop this part's live state and its kept bedroom lines (the folder goes). */
    data object Cleared : CyclesCmd
}

object Cycles {
    /** P3: REM runs closer than this are one REM (a short wake or light spell inside REM does not end a round). */
    const val REM_MERGE_MIN = 10
    /** P3: the usual cycle length needs this many nights with a full round. */
    const val USUAL_NIGHTS = 5
    /** Nights looked back over for every usual. */
    const val LOOK = 30
    /** Nights worked out (the Last night screen can look back this far). */
    const val KEEP_DAYS = 60
    /** P4 */
    const val WAKE_MIN = 5
    const val WAKE_JOIN_S = 60
    const val SLOT_MIN = 20
    const val SLOT_NIGHTS = 7
    const val SLOT_BUSY = 3
    /** P6 */
    const val WIND_MIN = 90
    const val WIND_COVER = 60
    const val WIND_ABOVE = 10
    /** P6 / P13: minutes asleep with a heart reading needed for the night's average and middle. */
    const val ASLEEP_HR = 60
    /** P10 */
    const val SPO2_MIN = 10
    const val SPO2_DIP = 90.0
    /** P13 */
    const val FAST_ABOVE = 20
    const val FAST_JOIN = 2
    const val LATE_MEAL_MS = 3 * 3_600_000L
    const val ALCOHOL_MS = 8 * 3_600_000L
    /** P14 */
    const val AFTER_MIN = 45
    const val BEFORE_MIN = 30
    const val STILL_NEED = 20
    const val PEAK_WIN = 5
    /** The bedroom check's samples are matched this far around a stretch. */
    const val BED_PAD_MS = 5 * MIN_MS

    private fun overlap(a0: Long, a1: Long, b0: Long, b1: Long): Long = max(0L, min(a1, b1) - max(a0, b0))

    fun median(v: List<Double>): Double? {
        val s = v.sorted()
        if (s.isEmpty()) return null
        return if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
    }

    private fun stageMin(rs: List<StageRun>, a: Long, b: Long, stage: Int): Int =
        ((rs.filter { it.stage == stage }.sumOf { overlap(it.fromMs, it.toMs, a, b) } + 30_000L) / MIN_MS).toInt()

    // ---------------------------------------------------------------- P3 sleep cycles

    /**
     * The night's rounds: the first starts at the first sleep stage; each ends at the end of a REM block (REM runs less than
     * [REM_MERGE_MIN] minutes apart are one block); the next starts there. The tail after the last REM is not a round.
     */
    fun rounds(runs: List<StageRun>): List<CycleRound> {
        val rs = runs.filter { it.toMs > it.fromMs }.sortedBy { it.fromMs }
        val onset = rs.firstOrNull { it.stage != 0 }?.fromMs ?: return emptyList()
        val blocks = ArrayList<LongArray>()
        for (r in rs) if (r.stage == 1) {
            val last = blocks.lastOrNull()
            if (last != null && r.fromMs - last[1] < REM_MERGE_MIN * MIN_MS) last[1] = max(last[1], r.toMs)
            else blocks += longArrayOf(r.fromMs, r.toMs)
        }
        val out = ArrayList<CycleRound>()
        var from = onset
        for (b in blocks) {
            val to = b[1]
            if (to <= from) continue
            out += CycleRound(from, to, stageMin(rs, from, to, 2), stageMin(rs, from, to, 3), stageMin(rs, from, to, 1), stageMin(rs, from, to, 0))
            from = to
        }
        return out
    }

    /** Your usual cycle: the median length of the full rounds of the last [LOOK] nights with one, from [USUAL_NIGHTS] nights. */
    fun usualCycle(nights: List<NightRead>, upTo: LocalDate, skip: Set<LocalDate> = emptySet()): CycUsual? {
        val (ns, skipped) = recent(nights.filter { n -> n.rounds.any { it.full } }, upTo, skip)
        if (ns.size < USUAL_NIGHTS) return null
        val lens = ns.flatMap { n -> n.rounds.filter { it.full }.map { it.minutes.toDouble() } }
        return CycUsual(median(lens)!!.roundToInt(), ns.size, lens.size, skipped)
    }

    /** The last [LOOK] nights up to [upTo] (newest first), tagged days left out and counted. */
    fun recent(nights: List<NightRead>, upTo: LocalDate, skip: Set<LocalDate>): Pair<List<NightRead>, Int> {
        val inRange = nights.filter { !it.date.isAfter(upTo) }.sortedByDescending { it.date }.take(LOOK)
        val kept = inRange.filter { it.date !in skip }
        return kept to (inRange.size - kept.size)
    }

    /** The nights with stages counted towards the cycle usual so far (for the "how many" line). */
    fun cycleNights(nights: List<NightRead>, upTo: LocalDate, skip: Set<LocalDate> = emptySet()): Int =
        recent(nights.filter { n -> n.rounds.any { it.full } }, upTo, skip).first.size

    // ---------------------------------------------------------------- P4 wake-ups

    /**
     * Awake runs inside the night: runs less than [WAKE_JOIN_S] seconds apart are joined; one before the first sleep stage and
     * the final wake (no sleep stage after it) are left out; the rest of [WAKE_MIN] minutes or more count.
     */
    fun wakeUps(runs: List<StageRun>): List<WakeUp> {
        val rs = runs.filter { it.toMs > it.fromMs }.sortedBy { it.fromMs }
        val sleep = rs.filter { it.stage != 0 }
        val onset = sleep.firstOrNull()?.fromMs ?: return emptyList()
        val lastSleep = sleep.maxOf { it.toMs }
        val joined = ArrayList<LongArray>()
        for (r in rs) if (r.stage == 0) {
            val last = joined.lastOrNull()
            if (last != null && r.fromMs - last[1] < WAKE_JOIN_S * 1000L) last[1] = max(last[1], r.toMs)
            else joined += longArrayOf(r.fromMs, r.toMs)
        }
        return joined.filter { it[0] >= onset && it[0] < lastSleep && it[1] <= lastSleep && it[1] - it[0] >= WAKE_MIN * MIN_MS }
            .map { WakeUp(it[0], it[1]) }
    }

    /** The 20-minute slot of the clock a time falls in (0 = 00:00-00:20). */
    fun slotOf(ms: Long, zone: ZoneId): Int = Instant.ofEpochMilli(ms).atZone(zone).let { (it.hour * 60 + it.minute) / SLOT_MIN }

    /**
     * Wake-up starts per slot over the last [LOOK] nights with stages (a night counts once in a slot); the busiest slot when it
     * holds [SLOT_BUSY] or more nights (ties: the earliest in the night, counting from noon). Null under [SLOT_NIGHTS] nights.
     */
    fun wakeClock(nights: List<NightRead>, upTo: LocalDate, zone: ZoneId, skip: Set<LocalDate> = emptySet()): WakeClock? {
        val (ns, skipped) = recent(nights.filter { it.staged }, upTo, skip)
        if (ns.size < SLOT_NIGHTS) return null
        val counts = IntArray(1440 / SLOT_MIN)
        for (n in ns) for (sl in n.wakes.map { slotOf(it.fromMs, zone) }.toSet()) counts[sl]++
        val noon = 12 * 60 / SLOT_MIN
        val order = (0 until counts.size).sortedBy { (it - noon + counts.size) % counts.size }
        val top = order.maxByOrNull { counts[it] }?.takeIf { counts[it] >= SLOT_BUSY }
        return WakeClock(counts.toList(), ns.size, top?.let { WakeSlot(it * SLOT_MIN, counts[it], ns.size) }, skipped)
    }

    /**
     * 5.2 B2 (P4 over 30 nights): the bedroom check beside the wake-ups in [slot], over the same nights as [wakeClock]: the
     * nights whose wake-up there has a light or loudness reading, and the middle of each night's brightest light and loudest
     * reading. Null when none has one.
     */
    fun slotBedroom(nights: List<NightRead>, upTo: LocalDate, zone: ZoneId, slot: WakeSlot, skip: Set<LocalDate> = emptySet()): SlotBed? {
        val (ns, _) = recent(nights.filter { it.staged }, upTo, skip)
        val at = slot.startMin / SLOT_MIN
        val hits = ns.mapNotNull { n -> n.wakes.filter { slotOf(it.fromMs, zone) == at && (it.lux != null || it.db != null) }.takeIf { it.isNotEmpty() } }
        if (hits.isEmpty()) return null
        val lux = hits.mapNotNull { ws -> ws.mapNotNull { it.lux }.maxOrNull()?.toDouble() }
        val db = hits.mapNotNull { ws -> ws.mapNotNull { it.db }.maxOrNull()?.toDouble() }
        return SlotBed(hits.size, slot.nights, median(lux)?.toFloat(), median(db)?.toFloat())
    }

    /** 5.2 B2: the brightest light and loudest reading beside a night's wake-ups and fast-heart stretches (nulls = none). */
    fun nightBedroom(n: NightRead): Pair<Float?, Float?> {
        val l = n.wakes.mapNotNull { it.lux } + n.fast?.stretches.orEmpty().mapNotNull { it.lux }
        val d = n.wakes.mapNotNull { it.db } + n.fast?.stretches.orEmpty().mapNotNull { it.db }
        return l.maxOrNull() to d.maxOrNull()
    }

    // ---------------------------------------------------------------- the night's minutes

    /**
     * Stitches band minutes across midnight: [n] minutes from [fromMs] (a whole minute), hr and steps per minute from each
     * local day's [Minutes] (missing day = 0, no reading).
     */
    fun stitch(fromMs: Long, n: Int, zone: ZoneId, day: (LocalDate) -> Minutes?): Pair<IntArray, IntArray> {
        val hr = IntArray(n)
        val st = IntArray(n)
        var cur: LocalDate? = null
        var m: Minutes? = null
        var startMs = 0L
        for (k in 0 until n) {
            val t = fromMs + k * MIN_MS
            val d = Instant.ofEpochMilli(t).atZone(zone).toLocalDate()
            if (d != cur) { cur = d; m = day(d); startMs = d.atStartOfDay(zone).toInstant().toEpochMilli() }
            val mm = m ?: continue
            val i = ((t - startMs) / MIN_MS).toInt()
            if (i in 0 until mm.size) { hr[k] = mm.hr[i]; st[k] = mm.steps.getOrElse(i) { 0 } }
        }
        return hr to st
    }

    /** True when the minute starting at [t] is asleep: in a light, deep or REM run; a night without stages: inside it. */
    fun asleepAt(t: Long, runs: List<StageRun>, startMs: Long, endMs: Long): Boolean {
        val mid = t + 30_000L
        if (runs.none { it.stage != 0 }) return mid in startMs until endMs
        return runs.any { it.stage != 0 && mid >= it.fromMs && mid < it.toMs }
    }

    // ---------------------------------------------------------------- P6 wind-down slope

    /**
     * The last minute before the sleep start whose heart rate was more than [WIND_ABOVE] above the night's average while
     * asleep ([level]) gives how long before sleep the heart came within 10 beats of it. [before] = the [WIND_MIN] minutes
     * before the sleep start, oldest first (0 = no reading); null [WindSlope.within] under [WIND_COVER] minutes with a reading.
     */
    fun windDown(before: List<Int>, level: Double): WindSlope {
        val covered = before.count { it > 0 }
        val lv = level.roundToInt()
        if (covered < WIND_COVER) return WindSlope(before, lv, null, false, covered)
        val i = before.indices.lastOrNull { before[it] > 0 && before[it] > level + WIND_ABOVE }
        return if (i == null) WindSlope(before, lv, before.size, true, covered) else WindSlope(before, lv, before.size - 1 - i, false, covered)
    }

    // ---------------------------------------------------------------- P13 fast-heart minutes

    /**
     * Minutes asleep with a heart rate more than [FAST_ABOVE] above the night's middle (median of the asleep minutes with a
     * reading), grouped into stretches (gaps of up to [FAST_JOIN] minutes joined). [hr] / [asleep] per minute from [fromMs].
     * Null under [ASLEEP_HR] asleep minutes with a reading.
     */
    fun fastHeart(fromMs: Long, hr: IntArray, asleep: BooleanArray): FastHeart? {
        val vals = hr.indices.filter { asleep[it] && hr[it] > 0 }
        if (vals.size < ASLEEP_HR) return null
        val mid = median(vals.map { hr[it].toDouble() })!!.roundToInt()
        val over = vals.filter { hr[it] > mid + FAST_ABOVE }
        val stretches = ArrayList<FastStretch>()
        var a = -1; var b = -1; var peak = 0
        for (i in over) {
            if (a >= 0 && i - b - 1 <= FAST_JOIN) { b = i; peak = max(peak, hr[i]) }
            else {
                if (a >= 0) stretches += FastStretch(fromMs + a * MIN_MS, fromMs + (b + 1) * MIN_MS, peak)
                a = i; b = i; peak = hr[i]
            }
        }
        if (a >= 0) stretches += FastStretch(fromMs + a * MIN_MS, fromMs + (b + 1) * MIN_MS, peak)
        return FastHeart(mid, over.size, stretches, vals.size)
    }

    /** The night's average heart rate while asleep (null under [ASLEEP_HR] minutes with a reading). */
    fun asleepAverage(hr: IntArray, asleep: BooleanArray): Double? {
        val v = hr.indices.filter { asleep[it] && hr[it] > 0 }.map { hr[it] }
        return if (v.size < ASLEEP_HR) null else v.average()
    }

    // ---------------------------------------------------------------- P14 waking heart response

    /**
     * The highest [PEAK_WIN]-minute average in the [AFTER_MIN] minutes after waking minus the average of the last [BEFORE_MIN]
     * minutes asleep (the asleep minutes among them), still minutes only (a reading and no steps). [w] = the wake minute's index in [hr] / [steps]; a window
     * counts with 3 still minutes; null under [STILL_NEED] still minutes on either side.
     */
    fun wakingRise(hr: IntArray, steps: IntArray, asleep: BooleanArray, w: Int): WakingRise? {
        fun still(i: Int) = i in hr.indices && hr[i] > 0 && steps[i] == 0
        val before = (w - BEFORE_MIN until w).filter { still(it) && asleep[it] }
        val after = (w until w + AFTER_MIN).filter { still(it) }
        if (before.size < STILL_NEED || after.size < STILL_NEED) return null
        val base = before.map { hr[it] }.average()
        var best: Double? = null
        var at = 0
        for (k in 0..AFTER_MIN - PEAK_WIN) {
            val v = (w + k until w + k + PEAK_WIN).filter { still(it) }.map { hr[it] }
            if (v.size < 3) continue
            val avg = v.average()
            if (best == null || avg > best) { best = avg; at = k }
        }
        val pk = best ?: return null
        return WakingRise(base.roundToInt(), pk.roundToInt(), (pk - base).roundToInt(), at, after.size, before.size)
    }

    // ---------------------------------------------------------------- P10 night oxygen spread

    /** The night's SpO2 readings ([t], %): the count, and from more than [SPO2_MIN] the spread and the dips under 90 %. */
    fun spo2(readings: List<Pair<Long, Double>>): Spo2Night {
        val rs = readings.sortedBy { it.first }
        if (rs.size <= SPO2_MIN) return Spo2Night(rs.size)
        val v = rs.map { it.second }.sorted()
        val dips = ArrayList<Spo2Dip>()
        var run = ArrayList<Pair<Long, Double>>()
        fun close() { if (run.isNotEmpty()) dips += Spo2Dip(run.first().first, run.last().first, run.minOf { it.second }, run.size); run = ArrayList() }
        for (r in rs) if (r.second < SPO2_DIP) run += r else close()
        close()
        return Spo2Night(rs.size, v.first(), Stats.pctl(v, 0.1), Stats.pctl(v, 0.9), v.last(), dips)
    }

    // ---------------------------------------------------------------- beside the night

    /** The last bite (or a meal tap) under 3 h before sleep, and alcohol taps in the 8 h before it. */
    fun context(startMs: Long, lastBites: List<Long>, mealTaps: List<Long>, alcohol: List<Long>): NightContext {
        val win = startMs - LATE_MEAL_MS until startMs
        val bite = lastBites.filter { it in win }.maxOrNull()
        val tap = mealTaps.filter { it in win }.maxOrNull()
        val late = listOfNotNull(bite, tap).maxOrNull()
        return NightContext(late, late != null && late == bite, alcohol.count { it in startMs - ALCOHOL_MS until startMs })
    }

    /** The bedroom check's brightest light and loudest minute from [fromMs] to [toMs] (± 5 min); nulls when it was not on. */
    fun bedroom(log: List<BedLog>, fromMs: Long, toMs: Long): Pair<Float?, Float?> {
        val s = log.filter { it.t >= fromMs - BED_PAD_MS && it.t <= toMs + BED_PAD_MS }
        return s.mapNotNull { it.lux }.maxOrNull() to s.mapNotNull { it.db }.maxOrNull()
    }

    // ---------------------------------------------------------------- 5.2 B2: the bedroom check kept beside each night

    /** The bedroom check's own samples cover nights that began this recently (its file keeps 72 h). */
    const val BED_LIVE_MS = 60 * 3_600_000L

    /** "14.0" with a point in any phone language (the kept file's numbers). */
    fun one(v: Float): String = String.format(java.util.Locale.US, "%.1f", v)

    /** The lines to keep for a night read with the bedroom check's own samples; none when the check did not run. */
    fun keepOf(n: NightRead): List<BedKept> {
        if (!n.bedroom) return emptyList()
        return listOf(BedKept(n.date, 'n')) +
            n.wakes.filter { it.lux != null || it.db != null }.map { BedKept(n.date, 'w', it.fromMs, it.toMs, it.lux, it.db) } +
            n.fast?.stretches.orEmpty().filter { it.lux != null || it.db != null }.map { BedKept(n.date, 'f', it.fromMs, it.toMs, it.lux, it.db) }
    }

    /**
     * The kept lines after a run over [nights] (read with the check's own samples only): a night the check ran replaces its
     * date's lines while it began under [BED_LIVE_MS] before [now] (all its samples are still there), or when nothing is kept
     * for that date yet; dates more than [KEEP_DAYS] before [today] go.
     */
    fun mergeKept(old: List<BedKept>, nights: List<NightRead>, now: Long, today: LocalDate): List<BedKept> {
        val had = old.map { it.date }.toSet()
        val fresh = nights.filter { it.bedroom && (it.startMs > now - BED_LIVE_MS || it.date !in had) }
        val dates = fresh.map { it.date }.toSet()
        val from = today.minusDays(KEEP_DAYS.toLong())
        return (old.filter { it.date !in dates } + fresh.flatMap { keepOf(it) })
            .filter { !it.date.isBefore(from) }
            .sortedWith(compareBy<BedKept>({ it.date }, { it.kind }, { it.fromMs }))
    }

    /**
     * A night read without the check's own samples, with what was kept for its date: each wake-up and fast-heart stretch takes
     * the kept line of its kind that overlaps it most. A night read with its own samples, or with nothing kept, comes back as it is.
     */
    fun withKept(n: NightRead, kept: List<BedKept>): NightRead {
        if (n.bedroom) return n
        val mine = kept.filter { it.date == n.date }
        if (mine.isEmpty()) return n
        fun near(kind: Char, a: Long, b: Long): BedKept? =
            mine.filter { it.kind == kind }.map { it to overlap(a, b, it.fromMs, it.toMs) }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
        return n.copy(
            bedroom = true,
            wakes = n.wakes.map { u -> near('w', u.fromMs, u.toMs)?.let { k -> u.copy(lux = k.lux, db = k.db) } ?: u },
            fast = n.fast?.let { f -> f.copy(stretches = f.stretches.map { st -> near('f', st.fromMs, st.toMs)?.let { k -> st.copy(lux = k.lux, db = k.db) } ?: st }) },
        )
    }

    // ---------------------------------------------------------------- one night

    /**
     * Everything above for one night. [runs] = its stage runs (empty = none); [hr] / [steps] = band minutes stitched from
     * [WIND_MIN] minutes before its start to [AFTER_MIN] after its end ([fromMs] = the first of them); [spo2] = null when not read.
     */
    fun read(
        date: LocalDate, startMs: Long, endMs: Long, runs: List<StageRun>, fromMs: Long, hr: IntArray, steps: IntArray,
        spo2: List<Pair<Long, Double>>?, ctx: NightContext, bed: List<BedLog>,
    ): NightRead {
        val rs = runs.filter { it.toMs > startMs - 10 * MIN_MS && it.fromMs < endMs + 10 * MIN_MS }.sortedBy { it.fromMs }
        val n = hr.size
        val asleep = BooleanArray(n) { k -> asleepAt(fromMs + k * MIN_MS, rs, startMs, endMs) }
        val s0 = ((startMs - fromMs) / MIN_MS).toInt().coerceIn(0, n)
        val level = asleepAverage(hr, asleep)
        val wind = level?.let { lv -> windDown((s0 - WIND_MIN until s0).map { if (it in 0 until n) hr[it] else 0 }, lv) }
        // the band's wake time: the end of its last sleep stage (the night's end when it has no stages), so a final awake spell
        // inside the session is not taken as asleep
        val wakeMs = rs.filter { it.stage != 0 }.maxOfOrNull { it.toMs }?.coerceIn(startMs, endMs) ?: endMs
        val w = ((wakeMs - fromMs) / MIN_MS).toInt()
        val nightBed = bed.filter { it.t in startMs..endMs }
        val wakes = wakeUps(rs).map { u -> if (nightBed.isEmpty()) u else bedroom(nightBed, u.fromMs, u.toMs).let { (l, d) -> u.copy(lux = l, db = d) } }
        val fast = fastHeart(fromMs, hr, asleep)?.let { f ->
            if (nightBed.isEmpty()) f else f.copy(stretches = f.stretches.map { st -> bedroom(nightBed, st.fromMs, st.toMs).let { (l, d) -> st.copy(lux = l, db = d) } })
        }
        return NightRead(
            date, startMs, endMs, rs, rounds(rs), wakes, wind,
            spo2?.let { r -> spo2(r.filter { it.first in startMs..endMs }) },
            fast, wakingRise(hr, steps, asleep, w), ctx, nightBed.isNotEmpty(),
            hr.indices.count { asleep[it] && hr[it] > 0 },
        )
    }

    // ---------------------------------------------------------------- usuals over 30 nights

    /** P6: the usual minutes before sleep (median of nights with a result, from 5). */
    fun usualWind(nights: List<NightRead>, upTo: LocalDate, skip: Set<LocalDate> = emptySet()): CycUsual? {
        val (ns, sk) = recent(nights.filter { it.windDown?.within != null }, upTo, skip)
        if (ns.size < USUAL_NIGHTS) return null
        return CycUsual(median(ns.map { it.windDown!!.within!!.toDouble() })!!.roundToInt(), ns.size, skipped = sk)
    }

    /** P13: nights with any fast-heart minute, and the usual minutes (median), over nights with enough readings. */
    fun usualFast(nights: List<NightRead>, upTo: LocalDate, skip: Set<LocalDate> = emptySet()): Pair<Int, CycUsual>? {
        val (ns, sk) = recent(nights.filter { it.fast != null }, upTo, skip)
        if (ns.size < USUAL_NIGHTS) return null
        return ns.count { it.fast!!.minutes > 0 } to CycUsual(median(ns.map { it.fast!!.minutes.toDouble() })!!.roundToInt(), ns.size, skipped = sk)
    }

    /** P14: the usual rise (median of mornings with a result, from 5). */
    fun usualWaking(nights: List<NightRead>, upTo: LocalDate, skip: Set<LocalDate> = emptySet()): CycUsual? {
        val (ns, sk) = recent(nights.filter { it.waking != null }, upTo, skip)
        if (ns.size < USUAL_NIGHTS) return null
        return CycUsual(median(ns.map { it.waking!!.rise.toDouble() })!!.roundToInt(), ns.size, skipped = sk)
    }

    // ---------------------------------------------------------------- words

    fun clock(ms: Long, zone: ZoneId): String = Fmt.clock(Instant.ofEpochMilli(ms).atZone(zone).toLocalTime())

    /** "Awake around 03:40 on 9 of 30 nights". */
    fun slotLine(s: WakeSlot): String = "Awake around ${Fmt.clock(s.middle)} on ${s.nights} of ${s.of} nights"

    /** "0.6" under 10 lux, "14" from 10. */
    fun lux(v: Float): String = Fmt.num(v.toDouble(), if (v < 10) 1 else 0)

    /** 5.2 B2 (P4): "Bedroom check on 4 of those 9 nights: light 0.6 lux and loudness 38 dB at those wake-ups (the middle night)". */
    fun slotBedLine(b: SlotBed): String {
        val parts = listOfNotNull(b.lux?.let { "light ${lux(it)} lux" }, b.db?.let { "loudness ${Fmt.num(it.toDouble())} dB" }).joinToString(" and ")
        return "Bedroom check on ${b.nights} of those ${b.of} nights: $parts at those wake-ups" + if (b.nights > 1) " (the middle night)" else ""
    }

    /** 5.2 B2: a night's row on the 30-night list: "bedroom check: up to 14 lux, 51 dB" ("bedroom check on" with no reading in reach). */
    fun bedBit(n: NightRead): String? {
        if (!n.bedroom) return null
        val (l, d) = nightBedroom(n)
        val parts = listOfNotNull(l?.let { "${lux(it)} lux" }, d?.let { "${Fmt.num(it.toDouble())} dB" })
        return if (parts.isEmpty()) "bedroom check on" else "bedroom check: up to " + parts.joinToString(", ")
    }

    /** P6's line: "Your heart came within 10 beats of its sleeping level 25 min before sleep." */
    fun windLine(w: WindSlope): String? = when {
        w.within == null -> null
        w.already -> "Your heart was within $WIND_ABOVE beats of its average asleep (${w.level} bpm) all ${Fmt.dur(WIND_MIN)} before sleep."
        w.within == 0 -> "Your heart came within $WIND_ABOVE beats of its average asleep (${w.level} bpm) only as sleep began."
        else -> "Your heart came within $WIND_ABOVE beats of its average asleep (${w.level} bpm) ${Fmt.dur(w.within)} before sleep."
    }

    /** P14's line: "+18 bpm: from 54 bpm in the last 30 minutes asleep to 72 bpm, its highest 5 minutes starting 12 min after waking." */
    fun wakingLine(r: WakingRise): String =
        "${Fmt.change(r.rise.toDouble(), 0, "bpm")}: from ${r.asleepAvg} bpm in your last $BEFORE_MIN minutes asleep to ${r.peak} bpm, " +
            "its highest $PEAK_WIN minutes starting ${Fmt.dur(r.toPeak)} after waking."
}

/** The 4.6 trust layer's lists for the night's sections and screen, and the privacy paragraph. */
object CyclesText {
    val CARDS: Map<String, Src> = emptyMap()
    val NO_SUM: Map<String, String> = emptyMap()
    val FEATURES: Map<String, String> = mapOf(
        "Each night of the last 30 read closely" to "a list of the nights behind the usual numbers",
    )
    val NUMS: List<Num> = listOf(
        Num("cycCycles", Src.WORKED, listOf("Last night as sleep cycles"),
            "Not a lab sleep study: rounds counted from the band's own stage estimate.",
            "A stage edge from the band can be minutes off, which moves where a round ends.",
            keys = listOf("Sleep cycles")),
        Num("cycWakeUps", Src.WORKED, listOf("The times you woke for 5 minutes or more"),
            "Not every waking: shorter ones, and those the band reads as light sleep, are left out.",
            "Lying still awake can count as light sleep, and stage edges can be minutes off.",
            keys = listOf("Wake-ups")),
        Num("cycWindDown", Src.WORKED, listOf("How long before sleep your heart came within 10 beats"),
            "Not how relaxed you felt: your heart rate against the night's own average, nothing more.",
            "The band's sleep start can be minutes off, and a loose band before bed drops readings.",
            keys = listOf("Wind-down")),
        Num("cycOxygen", Src.SYNCED, listOf("The spread of your band's blood oxygen readings through the night"),
            "Not a diagnosis and not a medical oxygen test: a spread of wrist readings.",
            "Wrist readings dip when the band slips or the arm is pressed, and the band writes few readings a night.",
            keys = listOf("Night oxygen")),
        Num("cycFastHeart", Src.WORKED, listOf("Minutes asleep with your heart rate more than 20 beats"),
            "Not a diagnosis: minutes above the night's own middle, nothing more.",
            "A loose band or a vivid dream can lift a minute; the band's stages decide which minutes count as asleep.",
            keys = listOf("Fast-heart minutes asleep")),
        Num("cycWaking", Src.WORKED, listOf("How far your heart rate climbs in the 45 minutes after waking"),
            "Heart rate and nothing else: not a hormone or a stress reading.",
            "The band's wake time can be off by minutes, and minutes with steps are left out, so a quick start leaves few minutes.",
            keys = listOf("Waking heart")),
    )
    const val PRIVACY = "The night read closely (4.9): sleep cycles, wake-ups, the wind-down, night oxygen, fast-heart minutes and " +
        "the waking heart are worked out on this phone from what Air Live already reads (the band's sleep stages, heart rate, steps " +
        "and SpO2 readings through Health Connect, the bedroom check and your own meal and drink taps). They are worked out again " +
        "while the app runs; only the bedroom check's light and loudness beside each night's wake-ups and fast-heart stretches is " +
        "kept, ${Cycles.KEEP_DAYS} days, in a file of its own (5.2), so older nights keep it. Nothing of it leaves the phone."
}

object CyclesPart : OutPart {
    private var lastKey: Any? = null
    private var lastAt = 0L

    override fun init(app: Context) {
        Out.set { it.copy(cycles = it.cycles.copy(ready = true)) }
    }

    /** Works the nights out again (off the main thread) at most once a minute when their inputs changed; Health Connect's
     *  stages and SpO2 are read again every 15 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        lastAt = now
        val h = s.history
        // the bedroom check's samples are left out of the key (they come every few minutes while it runs): the 15-minute
        // Health Connect round picks them up
        val key = listOf(
            s.ins?.today, s.ins?.year?.size, s.ins?.year?.lastOrNull()?.night, h?.sleepEnd, h?.newest,
            s.phone.habits.size, s.burn.ins?.fasting,
        )
        if (key == lastKey && s.out.cycles.at != 0L && !CyclesWork.due(now)) return
        lastKey = key
        CyclesWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Cycles && c.c is CyclesCmd.Cleared) {
            lastKey = null
            lastAt = 0L
            CyclesWork.forget()
            Out.set { it.copy(cycles = CyclesUi(true)) }
        }
    }
}
