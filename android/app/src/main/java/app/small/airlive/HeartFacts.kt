package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/*
 * 6.0 row 2 (C-59, C-66, P-28, P-30, P-37): one definition of each heart and body number, read by every page.
 * - Resting heart rate: the band's for the day on show, else its newest of the 30 days before it, always with its date;
 *   never the typed one (that is only the zones' input).
 * - HRV: the band's newest night with its date (an older night is never "last night").
 * - The usual of resting and HRV: YourUsual (the 30 days before the day, tagged days left out, the middle half); HRV
 *   status, Readiness, the Heart tiles, Trends and the details all read this one range.
 * - Recovery: the newest drop in 2 minutes after an effort, from a recovery test or a band workout, dated, against the
 *   usual of the results in the 30 days before it.
 * - Active minutes: one rule ([ActiveRule]), said in bpm from the zones in use.
 * - Weight: the newest weigh-in as weighed, with its date.
 */

/** A value with the day it belongs to. */
data class Dated<T>(val value: T, val date: LocalDate)

internal object HeartFacts {
    /** 6.0 C-74: what the zones are missing, as it is: the age, or (age set) a resting heart rate. */
    fun zonesNeed(age: Int?): String = if (age == null) "Zones need your age (Settings > Your body and goals)."
    else "Zones need a resting heart rate: your band's once it syncs one, or type one (Settings > Your body and goals)."

    /** A resting rate older than this many days is not shown as yours (the band's 30-day history). */
    const val REST_DAYS = 30L

    /**
     * Resting heart rate for [day]: [dayRest] (the band's own for that day) with [day], else the newest of [older] (date to
     * bpm) on or before [day] and not more than [REST_DAYS] before it; null when none.
     */
    fun rest(day: LocalDate, dayRest: Int?, older: Map<LocalDate, Int>): Dated<Int>? {
        if (dayRest != null) return Dated(dayRest, day)
        return older.filterKeys { !it.isAfter(day) && !it.isBefore(day.minusDays(REST_DAYS)) }.maxByOrNull { it.key }?.let { Dated(it.value, it.key) }
    }

    /** The band's resting rates by day the state holds: the kept day lines, the 30-day history read and the newest one picked. */
    fun restsKnown(s: UiState): Map<LocalDate, Int> {
        val out = HashMap<LocalDate, Int>()
        s.history?.trends?.get(Kind.RESTING_HR)?.forEach { out[it.date] = it.value.roundToInt() }
        s.insight?.year?.forEach { r -> r.rest?.let { out[r.date] = it.roundToInt() } }
        if (!s.past) s.restLatest?.let { (v, d) -> out[d] = v }
        return out
    }

    /** Resting heart rate for the day on show ([day]), dated: today's once read today (HcFresh), a past day's own, else the newest before. */
    fun rest(s: UiState, day: LocalDate, zone: ZoneId): Dated<Int>? = rest(day, HcFresh.day(s, day, zone)?.restingHr, restsKnown(s))

    /** HRV for [day]: the newest night on or before it within 7 days (the band writes HRV for the night that ended on a date). */
    fun hrv(s: UiState, day: LocalDate): Dated<Double>? {
        val out = HashMap<LocalDate, Double>()
        s.history?.trends?.get(Kind.HRV)?.forEach { out[it.date] = it.value }
        s.insight?.year?.forEach { r -> r.hrv?.let { out[r.date] = it } }
        return hrv(day, out)
    }

    fun hrv(day: LocalDate, known: Map<LocalDate, Double>): Dated<Double>? =
        known.filterKeys { !it.isAfter(day) && !it.isBefore(day.minusDays(6)) }.maxByOrNull { it.key }?.let { Dated(it.value, it.key) }

    /** When a once-a-day number is from: [todayWord] for [today], "yesterday", else its date ("Tue 8 Dec"). */
    fun whenWords(d: LocalDate, today: LocalDate, todayWord: String = "this morning"): String = when (d) {
        today -> todayWord
        today.minusDays(1) -> "yesterday"
        else -> Fmt.date(d, today)
    }

    /** "58 bpm" for [today]'s, "58 bpm · yesterday", "58 bpm · Tue 8 Dec" otherwise. */
    fun restWords(r: Dated<Int>, today: LocalDate): String = Fmt.bpm(r.value) + if (r.date == today) "" else " · " + whenWords(r.date, today)

    /** The one usual range of a Health Connect number (Ins.bands: YourUsual, the 30 days before today). */
    fun usual(s: UiState, k: Kind): Norm? = s.insight?.bands?.get(k)

    // ------------------------------------------------------------ recovery

    /** One drop in 2 minutes after an effort: from a recovery test ([workout] null) or a band workout (its name). */
    data class Drop(val at: Instant, val drop2: Int, val workout: String?)

    /**
     * 6.0 C-78: THE 2-minute drop after an effort, one rule for the workout card, the Heart graph and the usual: the
     * effort's last minute (the minute holding its end − 1 ms, [lastMinute]) against the minute two later. Null
     * without both readings.
     */
    fun drop2(v0: Int?, v2: Int?): Int? = if (v0 != null && v2 != null && v0 > 0 && v2 > 0) v0 - v2 else null

    /** 6.0 C-78: the start of an effort's last minute (the minute that holds [end] − 1 ms). */
    fun lastMinute(end: Instant): Instant = Instant.ofEpochMilli(Math.floorDiv(end.toEpochMilli() - 1, 60_000L) * 60_000L)

    /**
     * The newest drop, and the usual (median) of the drops in the 30 days before it (3 or more, else null). Round 7 P-108:
     * [before] = the like-for-like drops that usual stands on ([n] of them), so a page that adds a column (the Heart
     * graph's 1-minute drop) reads the same efforts.
     */
    data class Recovery(val newest: Drop, val usual: Int?, val n: Int, val all: List<Drop>, val before: List<Drop> = emptyList())

    /** Every drop known: the recovery tests (A2) and the band workouts' 2-minute drop (worked out from their minutes). */
    fun drops(tests: List<RecoveryResult>, workouts: List<WorkoutIns>): List<Drop> =
        (tests.map { Drop(Instant.ofEpochSecond(it.at), it.drop120, null) } +
            workouts.mapNotNull { wi -> wi.drop2?.takeIf { it > 0 }?.let { Drop(wi.w.end, it, wi.w.title ?: Headlines.typeWord(wi.w.type).replaceFirstChar { c -> c.uppercase() }) } })
            .sortedBy { it.at }

    fun recovery(drops: List<Drop>, upTo: Instant, zone: ZoneId): Recovery? {
        val l = drops.filter { !it.at.isAfter(upTo) }
        val newest = l.lastOrNull() ?: return null
        val from = newest.at.atZone(zone).toLocalDate().minusDays(30)
        // 6.0 C-78: the usual from like-for-like drops only: a workout's against workouts', a test's against tests'
        val before = l.dropLast(1).filter { !it.at.atZone(zone).toLocalDate().isBefore(from) && (it.workout == null) == (newest.workout == null) }
        val usual = before.takeIf { it.size >= 3 }?.let { b -> Stats.median(b.map { it.drop2.toDouble() })?.roundToInt() }
        return Recovery(newest, usual, before.size, l, before)
    }

    /**
     * Round 7 P-108: the usual after a band workout as HEART states it, for the Heart graph's "Usual after a workout" row on
     * [day]: [recovery] over the band workouts alone, up to the end of [day] ([open] = the day still running: all of
     * them), so its median and count are HEART's whenever HEART's newest drop is a workout's. Null with no workout.
     */
    fun workoutRecovery(s: UiState, day: LocalDate, zone: ZoneId, open: Boolean): Recovery? {
        val upTo = if (open) Instant.MAX else day.plusDays(1).atStartOfDay(zone).toInstant()
        return recovery(drops(emptyList(), s.insight?.workouts?.items.orEmpty()), upTo, zone)
    }

    /** The recovery for the day on show: tests and workouts up to its end (a past day: as it stood that day). */
    fun recovery(s: UiState, day: LocalDate, zone: ZoneId): Recovery? {
        val tests = if (s.past) s.recoveries.filter { !Instant.ofEpochSecond(it.at).atZone(zone).toLocalDate().isAfter(day) } else s.recoveries
        val upTo = if (s.past) day.plusDays(1).atStartOfDay(zone).toInstant() else Instant.MAX
        return recovery(drops(tests, s.insight?.workouts?.items.orEmpty()), upTo, zone)
    }

    /** "in 2 min after Evening run · Sun 6 Dec · usual −38" / "in 2 min, recovery test · yesterday". */
    fun recoveryWords(r: Recovery, today: LocalDate, zone: ZoneId, past: Boolean = false): String {
        val d = r.newest.at.atZone(zone).toLocalDate()
        // round 5 P-84: on a past day the day on view is "that day", never "today"
        val w = if (past) when (d) { today -> "that day"; today.minusDays(1) -> "the day before"; else -> Fmt.date(d, today) } else whenWords(d, today, "today")
        // round 7 P-108: the usual drop always with its sign, as the drop is written ("usual −20"), on every page
        return "in 2 min " + (r.newest.workout?.let { "after $it" } ?: "in a recovery test") + " · " + w +
            (r.usual?.let { " · usual ${usualDrop(it)}" } ?: "")
    }

    /** Round 7 P-108: a usual drop as the drops are written: "−20" for a fall of 20, "+3" for a rise. */
    fun usualDrop(drop: Int): String = Fmt.change(-drop.toDouble())

    // ------------------------------------------------------------ round 7 C-155: a band read's value belongs to its night

    /**
     * Round 7 C-155: a value from the band's newest Health Connect row (HRV, breathing, SpO2, skin temperature: [end] = the
     * row's end) belongs to the night that ended on [date] ([night] its span) only when the row's lived date (DayClock) is
     * that date, or it ends inside that night. An undated row, or an older night's, is never this night's.
     */
    fun ofNight(end: Instant?, date: LocalDate, night: Sleep?, zone: ZoneId): Boolean {
        if (end == null) return false
        if (DayClock.dayOf(end, zone) == date) return true
        return night != null && !end.isBefore(night.start) && !end.isAfter(night.end)
    }

    /** Round 7 C-155: [v] (from a band row ending at [end]) when [ofNight], else null. */
    fun <T> onNight(v: T?, end: Instant?, date: LocalDate, night: Sleep?, zone: ZoneId): T? = v?.takeIf { ofNight(end, date, night, zone) }
}

/**
 * The one rule for active minutes (F33, WHO 2020): a band minute at 40 to 59 % of the heart rate reserve counts once
 * (moderate), at 60 % or more twice (vigorous). Every count of active minutes calls [points].
 */
internal object ActiveRule {
    const val MODERATE = 40
    const val VIGOROUS = 60

    /** What one minute at [bpm] adds: 0, 1 (moderate) or 2 (vigorous). */
    fun points(bpm: Int, z: Zones): Int {
        if (bpm <= 0) return 0
        val p = z.hrr(bpm)
        return if (p >= VIGOROUS) 2 else if (p >= MODERATE) 1 else 0
    }

    /** The lowest bpm at [pct] % of the reserve or more (as [Zones.hrr] rounds). */
    fun from(z: Zones, pct: Int): Int {
        var b = z.rest
        while (z.hrr(b) < pct && b < 260) b++
        return b
    }

    /** "zone 2 and up" when vigorous starts where zone 2 does (no threshold set), else null. */
    fun vigorousZone(z: Zones): String? = if (z.bounds.getOrNull(1) == from(z, VIGOROUS)) "zone 2 and up" else null

    /** "118–129 bpm" (counts once). */
    fun moderateRange(z: Zones): String = "${from(z, MODERATE)}–${from(z, VIGOROUS) - 1} bpm"

    /** "130 bpm and up" (counts twice). */
    fun vigorousFrom(z: Zones): String = "${from(z, VIGOROUS)} bpm and up"

    /** The rule in one sentence, from the zones in use. */
    fun words(z: Zones): String = "Active minutes: a minute at ${moderateRange(z)} counts once, ${vigorousFrom(z)}" +
        (vigorousZone(z)?.let { " ($it)" } ?: "") + " counts twice, as the WHO's 150 minutes a week counts them."
}

/** The newest weigh-in, as weighed, with its date (Activity's Weight row and Trends read this one). */
internal object WeightFacts {
    fun latest(s: UiState): Dated<Double>? {
        val w = s.burn.ins?.weight?.weighs?.maxByOrNull { it.date }?.let { Dated(it.kg, it.date) }
        val y = s.insight?.year?.lastOrNull { it.weight != null }?.let { Dated(it.weight!!, it.date) }
        return listOfNotNull(w, y).maxByOrNull { it.date }
    }

    /** "71.0 kg on Tue 1 Dec" ("today", "yesterday"). */
    fun words(w: Dated<Double>, today: LocalDate): String = Fmt.kg(w.value) + " " + when (w.date) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> "on " + Fmt.date(w.date, today)
    }
}
