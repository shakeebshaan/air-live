package app.small.airlive

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * Air Live 4.9 "Sleep 2", fork H (sleep habits): P5 what a late night steals, P7 your real sleep need, P9 jet-lag plan before
 * a trip, P11 sleep by place, T11 screen in the dark, T15 your first hour. This file is the pure part: every rule and number
 * here is tested off the phone (HabitsTest). The Android side is HabitsAndroid.kt ([HabitsWork], [LightSampler]); the
 * sections, cards and screens are ClearHabits.kt.
 *
 * Sleep, stages and wake times are the band's; alarm times, screen use, room light and places are the phone's. Every number
 * here is worked out on this phone from those, and each says how on screen. Averages of your own nights: a link, not a cause.
 */

/** The switches and small settings ("outside" prefs). */
object HabitsKeys {
    /** T11 / T15: sample the room light while the screen is on, 18:00 to 12:00; off until switched on. */
    const val T11_ON = "t11.on"
}

private const val MIN_MS = 60_000L
private const val HOUR_MS = 3_600_000L

// ================================================================================================= P5 what a late night steals

/** One side of a comparison: [n] nights, [staged] of them with stages; averages (deep and REM over the staged nights). */
data class StealSide(val n: Int, val staged: Int, val asleep: Double?, val deep: Double?, val rem: Double?)

/**
 * P5: [usualBed] / [usualWake] are clock minutes (the median start and end of the last [HabitsMath.USUAL] nights); [late]
 * against [other] nights of the last [HabitsMath.WINDOW]; [cut] (the alarm ended the sleep more than an hour before your
 * usual wake) against [natural] (you woke by yourself); both null when no alarm times were kept for those nights.
 */
data class Steal(
    val usualBed: Int, val usualWake: Int, val nights: Int, val tagged: Int,
    val late: StealSide, val other: StealSide, val cut: StealSide?, val natural: StealSide?,
) {
    val lateShows: Boolean get() = late.staged >= HabitsMath.MIN_LATE && other.staged >= HabitsMath.MIN_OTHER
    val cutShows: Boolean get() = cut != null && natural != null && cut.staged >= HabitsMath.MIN_CUT && natural.staged >= HabitsMath.MIN_NATURAL
}

// ================================================================================================= P7 your real sleep need

/** P7: one night that qualified (ended with no alarm and no sleep debt going in). */
data class NeedNight(val date: LocalDate, val asleep: Int, val kind: WakeKind, val debtIn: Int)

/**
 * P7: the qualifying [nights] (newest first), their median asleep ([median], from [HabitsMath.NEED_MIN]) and the offer
 * (rounded to 5 min, within 5 to 11 h, the setting's range). The counts say why the other nights of the [looked] did not qualify.
 */
data class RealNeed(
    val nights: List<NeedNight>, val median: Int?, val offer: Int?, val looked: Int, val need: Int,
    val alarm: Int, val noRecord: Int, val inDebt: Int, val debtUnknown: Int, val tagged: Int,
)

// ================================================================================================= P9 jet-lag plan

/** P9: the trip typed in: the destination's time zone id, the travel date, minutes shifted a day (60 or 30). */
data class Trip(val zone: String, val date: LocalDate, val shift: Int = JetLag.SHIFT) {
    fun line() = "$zone,$date,$shift"

    companion object {
        fun parse(s: String): Trip? {
            val p = s.trim().split(',')
            if (p.size < 2) return null
            return try {
                ZoneId.of(p[0])
                Trip(p[0], LocalDate.parse(p[1]), p.getOrNull(2)?.toIntOrNull()?.takeIf { it == 30 || it == 60 } ?: JetLag.SHIFT)
            } catch (_: Exception) { null }
        }
    }
}

/** One day of the plan on your own clock: bed and wake (clock minutes), daylight to seek and to avoid ([from, to) clock
 *  minutes), and the minutes moved so far. */
data class JetDay(val date: LocalDate, val bed: Int, val wake: Int, val seek: Pair<Int, Int>, val avoid: Pair<Int, Int>, val moved: Int)

/**
 * P9: [diff] = minutes the destination's clock is ahead of yours on the travel date (negative = behind); [days] before the
 * trip; [rest] minutes still to move after landing, about [after] days at the same pace; sunrise and sunset at the zone's
 * principal place ([city]; null when the zone is not in [TzCoords]; [sun] null with a [city] = no sunrise or sunset that day).
 */
data class JetPlan(
    val trip: Trip, val diff: Int, val east: Boolean, val days: List<JetDay>, val rest: Int, val after: Int,
    val sun: Pair<Long, Long>?, val city: String?, val usualBed: Int, val usualWake: Int, val usualFrom: Int,
    /** Minutes the destination's clock is ahead of yours as the clocks read (no short way round; -12 h to +14 h). */
    val clock: Int = diff,
)

object JetLag {
    const val SHIFT = 60
    const val MAX_BEFORE = 3
    /** East: bright light for 2 h from waking; dim for the 3 h before bed (west the other way round). */
    const val SEEK_MIN = 120
    const val DIM_MIN = 180
    const val RULE = "Published jet-lag plans (Eastman and Burgess, 2009): move sleep 30 to 60 minutes a day towards the new " +
        "clock in the days before the trip; flying east, bright light soon after waking and dim evenings; flying west, bright " +
        "evenings and dim early mornings."

    /**
     * Common time zones, listed first in the picker, with their main city (latitude, longitude, rounded to 0.1 degree). Since
     * 5.2 the sun times come from [TzCoords] (every IANA zone); this table is the fallback. Public reference coordinates, not
     * anything of the wearer's.
     */
    val CITIES: Map<String, Pair<Double, Double>> = mapOf(
        "Europe/London" to (51.5 to -0.1), "Europe/Dublin" to (53.3 to -6.3), "Europe/Lisbon" to (38.7 to -9.1),
        "Europe/Paris" to (48.9 to 2.4), "Europe/Madrid" to (40.4 to -3.7), "Europe/Berlin" to (52.5 to 13.4),
        "Europe/Amsterdam" to (52.4 to 4.9), "Europe/Zurich" to (47.4 to 8.5), "Europe/Rome" to (41.9 to 12.5),
        "Europe/Stockholm" to (59.3 to 18.1), "Europe/Athens" to (38.0 to 23.7), "Europe/Istanbul" to (41.0 to 29.0),
        "Europe/Moscow" to (55.8 to 37.6), "Africa/Casablanca" to (33.6 to -7.6), "Africa/Lagos" to (6.5 to 3.4),
        "Africa/Cairo" to (30.0 to 31.2), "Africa/Nairobi" to (-1.3 to 36.8), "Africa/Johannesburg" to (-26.2 to 28.0),
        "Asia/Riyadh" to (24.7 to 46.7), "Asia/Qatar" to (25.3 to 51.5), "Asia/Dubai" to (25.2 to 55.3),
        "Asia/Tehran" to (35.7 to 51.4), "Asia/Karachi" to (24.9 to 67.0), "Asia/Kolkata" to (22.6 to 88.4),
        "Asia/Colombo" to (6.9 to 79.9), "Asia/Kathmandu" to (27.7 to 85.3), "Asia/Dhaka" to (23.8 to 90.4),
        "Asia/Bangkok" to (13.8 to 100.5), "Asia/Jakarta" to (-6.2 to 106.8), "Asia/Kuala_Lumpur" to (3.1 to 101.7),
        "Asia/Singapore" to (1.3 to 103.8), "Asia/Hong_Kong" to (22.3 to 114.2), "Asia/Shanghai" to (31.2 to 121.5),
        "Asia/Taipei" to (25.0 to 121.6), "Asia/Manila" to (14.6 to 121.0), "Asia/Seoul" to (37.6 to 127.0),
        "Asia/Tokyo" to (35.7 to 139.7), "Australia/Perth" to (-32.0 to 115.9), "Australia/Brisbane" to (-27.5 to 153.0),
        "Australia/Sydney" to (-33.9 to 151.2), "Australia/Melbourne" to (-37.8 to 145.0), "Pacific/Auckland" to (-36.8 to 174.8),
        "Pacific/Honolulu" to (21.3 to -157.9), "America/Anchorage" to (61.2 to -149.9), "America/Vancouver" to (49.3 to -123.1),
        "America/Los_Angeles" to (34.1 to -118.2), "America/Phoenix" to (33.4 to -112.1), "America/Denver" to (39.7 to -105.0),
        "America/Mexico_City" to (19.4 to -99.1), "America/Chicago" to (41.9 to -87.6), "America/Toronto" to (43.7 to -79.4),
        "America/New_York" to (40.7 to -74.0), "America/Bogota" to (4.7 to -74.1), "America/Lima" to (-12.0 to -77.0),
        "America/Halifax" to (44.6 to -63.6), "America/Santiago" to (-33.4 to -70.7), "America/Sao_Paulo" to (-23.6 to -46.6),
        "America/Argentina/Buenos_Aires" to (-34.6 to -58.4),
    )

    private val AREAS = setOf("Africa", "America", "Antarctica", "Asia", "Atlantic", "Australia", "Europe", "Indian", "Pacific")

    /** "Kuala Lumpur" from "Asia/Kuala_Lumpur". */
    fun cityName(zone: String): String = zone.substringAfterLast('/').replace('_', ' ')

    /** The zones to pick from: region ids only ("Area/City"), the table's common ones first when [query] is empty, else every
     *  match of the city or the id (case-insensitive), at most [most]. */
    fun zones(all: Collection<String>, query: String, most: Int = 30): List<String> {
        val q = query.trim().lowercase()
        val ok = all.filter { z -> z.substringBefore('/') in AREAS && '/' in z && !z.startsWith("Etc/") }
        if (q.isEmpty()) return CITIES.keys.filter { it in ok }.sortedBy { cityName(it) }.take(most)
        return ok.filter { z -> z.lowercase().contains(q) || cityName(z).lowercase().contains(q) }
            .sortedWith(compareBy({ !cityName(it).lowercase().startsWith(q) }, { it })).take(most)
    }

    /** Minutes [dest]'s clock reads ahead of [home]'s at noon on [date] (negative = behind), as the clocks read. */
    fun clock(home: ZoneId, dest: ZoneId, date: LocalDate): Int {
        val at = date.atTime(12, 0).atZone(home).toInstant()
        return (dest.rules.getOffset(at).totalSeconds - home.rules.getOffset(at).totalSeconds) / 60
    }

    /** Minutes [dest]'s clock is ahead of [home]'s at noon on [date], the short way round (-12 h to +12 h). */
    fun diff(home: ZoneId, dest: ZoneId, date: LocalDate): Int {
        var d = clock(home, dest, date)
        if (d > 720) d -= 1440
        if (d < -720) d += 1440
        return d
    }

    /**
     * The plan: the days before the trip (at most [MAX_BEFORE], fewer when the shift needs fewer), each moving bed and wake
     * [Trip.shift] minutes further towards the destination's clock; the daylight to seek and avoid each day on your own clock;
     * what is left after landing. [usualBed] / [usualWake] are clock minutes. Null when the zone id is not valid.
     */
    fun plan(trip: Trip, home: ZoneId, usualBed: Int, usualWake: Int, usualFrom: Int): JetPlan? {
        val dest = try { ZoneId.of(trip.zone) } catch (_: Exception) { return null }
        val d = diff(home, dest, trip.date)
        val total = abs(d)
        val east = d > 0
        val before = if (total == 0) 0 else min(MAX_BEFORE, ceil(total / trip.shift.toDouble()).toInt())
        val sign = if (east) -1 else 1
        val days = (1..before).map { k ->
            val moved = min(total, trip.shift * k)
            val bed = Math.floorMod(usualBed + sign * moved, 1440)
            val wake = Math.floorMod(usualWake + sign * moved, 1440)
            val morning = wake to Math.floorMod(wake + SEEK_MIN, 1440)
            val evening = Math.floorMod(bed - DIM_MIN, 1440) to bed
            JetDay(trip.date.minusDays((before - k + 1).toLong()), bed, wake, if (east) morning else evening, if (east) evening else morning, moved)
        }
        val rest = max(0, total - trip.shift * before)
        val after = ceil(rest / trip.shift.toDouble()).toInt()
        // 5.2 B2: every IANA zone's principal place (TzCoords, from the tz database), the old table as a fallback
        val c = TzCoords.ALL[trip.zone] ?: CITIES[trip.zone]
        val sun = c?.let { Sun.times(trip.date, it.first, it.second, dest) }
        return JetPlan(trip, d, east, days, rest, after, sun, c?.let { cityName(trip.zone) }, usualBed, usualWake, usualFrom, clock(home, dest, trip.date))
    }
}

// ================================================================================================= P11 sleep by place

/** P11: one night with where it began ([place] = a place name, "Elsewhere", or null when not known) and its numbers;
 *  [fall] = minutes to fall asleep ([fallA19] = the fall-asleep timer's, else the band's time to its first sleep stage). */
data class PlacedNight(
    val date: LocalDate, val place: String?, val home: Boolean, val asleep: Int, val deep: Int?, val fall: Int?, val fallA19: Boolean = false,
    /** How the place was found: "trail" (where the phone last stopped) or "wifi" (the Wi-Fi place seen before sleep). */
    val via: String? = null,
)

/** P11: the averages of one group of nights (deep over the nights with stages, fall over the nights with a time). */
data class PlaceRow(val place: String, val home: Boolean, val n: Int, val asleep: Double, val deep: Double?, val deepN: Int, val fall: Double?, val fallN: Int)

/** P11: every group with [HabitsMath.PLACE_MIN] nights ([rows], most nights first), the first night of each stay away
 *  against the later ones (null under 3 of each), and the counts. */
data class SleepPlaces(
    val rows: List<PlaceRow>, val small: Int, val first: PlaceRow?, val later: PlaceRow?, val firstN: Int, val laterN: Int,
    val located: Int, val nights: Int, val homeKnown: Boolean, val viaWifi: Int,
)

// ================================================================================================= T11 screen in the dark

/** T11: screen minutes in one clock hour of the evening and night: under 5 lux, 5 lux or more, and with no light sample. */
data class HourDark(val hour: Int, val dark: Int, val lit: Int, val unsampled: Int) {
    val total: Int get() = dark + lit + unsampled
}

/**
 * T11: one night (by the day it ended): screen minutes from 18:00 to 06:00 by hour; in the 2 h before the band's sleep start
 * ([dark2h] under 5 lux, [screen2h] in all, [sampled2h] with a light sample); minutes to fall asleep that night.
 */
data class DarkNight(
    val date: LocalDate, val hours: List<HourDark>, val dark2h: Int?, val screen2h: Int?, val sampled2h: Int?, val fall: Int?, val fallA19: Boolean,
) {
    fun line(): String = listOf(
        date.toString(), dark2h ?: "", screen2h ?: "", sampled2h ?: "", fall ?: "", if (fallA19) 1 else 0,
        hours.joinToString(";") { "${it.hour}:${it.dark}:${it.lit}:${it.unsampled}" },
    ).joinToString(",")

    companion object {
        fun parse(l: String): DarkNight? {
            val p = l.trim().split(',')
            if (p.size < 7) return null
            return try {
                DarkNight(
                    LocalDate.parse(p[0]),
                    p[6].split(';').filter { it.isNotEmpty() }.mapNotNull { e -> e.split(':').takeIf { it.size == 4 }?.let { HourDark(it[0].toInt(), it[1].toInt(), it[2].toInt(), it[3].toInt()) } },
                    p[1].toIntOrNull(), p[2].toIntOrNull(), p[3].toIntOrNull(), p[4].toIntOrNull(), p[5] == "1",
                )
            } catch (_: Exception) { null }
        }
    }
}

/** T11: nights with more dark-screen minutes before sleep (above the middle, [cut]) against fewer, minutes to fall asleep. */
data class DarkLink(val more: Double, val moreN: Int, val fewer: Double, val fewerN: Int, val cut: Int)

/** T11: the last [nights] nights' screen minutes by hour (sums), the totals and the link (null under 5 nights a side). */
data class DarkRes(
    val hours: List<HourDark>, val nights: Int, val last: DarkNight?, val link: DarkLink?, val linkNights: Int,
) {
    val screen: Int get() = hours.sumOf { it.total }
    val dark: Int get() = hours.sumOf { it.dark }
    val sampled: Int get() = hours.sumOf { it.dark + it.lit }
}

// ================================================================================================= T15 your first hour

/** T15: one morning: minutes from the band's final wake ([wake], epoch ms) to the first steps, daylight, coffee and screen. */
data class FirstMorning(
    val date: LocalDate, val wake: Long, val steps: Int?, val light: Int?, val lightSampled: Boolean, val coffee: Int?, val screen: Int?,
)

/** T15: one number on days with an early first step against a late one: averages and their days. */
data class FirstPair(val early: Double, val earlyN: Int, val late: Double, val lateN: Int)

/** T15: the mornings (newest first), the middle minutes to the first steps ([cut]) and how early and late starts went on. */
data class FirstHour(val mornings: List<FirstMorning>, val cut: Int?, val stepsN: Int, val steps: FirstPair?, val stress: FirstPair?, val sleep: FirstPair?)

// ================================================================================================= the math

object HabitsMath {
    /** P5 / P7: nights looked at. */
    const val WINDOW = 60
    /** P5: nights for the usual bedtime and wake time. */
    const val USUAL = 30
    const val LATE_MIN = 60
    const val MIN_LATE = 3
    const val MIN_OTHER = 5
    const val MIN_CUT = 3
    const val MIN_NATURAL = 5
    /** P7 */
    const val NEED_MIN = 5
    const val DEBT_MAX = 30
    // round 5 C-121: the setting's own range (SleepNeed: 5 to 11 h), so an offer is always a value the stepper can hold
    const val NEED_LO = SleepNeed.MIN
    const val NEED_HI = SleepNeed.MAX
    /** P11 */
    const val PLACE_MIN = 3
    const val AWAY_MIN = 3
    /** T11 */
    const val DARK_LUX = 5f
    const val EVENING_HOUR = 18
    const val NIGHT_HOURS = 12
    const val BEFORE_MIN = 120
    const val LINK_MIN = 5
    const val DARK_NIGHTS = 14
    /** T15 */
    const val DAYLIGHT_LUX = 1000f
    const val FIRST_DAYS = 30
    const val FIRST_MIN = 5
    const val MORNING_END_HOUR = 12

    fun median(v: List<Double>): Double? = Stats.median(v)

    /** Minutes after [anchorHour]:00 (bed: 12, so 23:30 = 690 and 01:00 = 780; wake: 18, so 07:00 = 780). */
    fun minFrom(t: Instant, zone: ZoneId, anchorHour: Int): Int {
        val z = t.atZone(zone)
        return Math.floorMod(z.hour * 60 + z.minute - anchorHour * 60, 1440)
    }

    fun clockOf(fromAnchor: Int, anchorHour: Int): Int = Math.floorMod(fromAnchor + anchorHour * 60, 1440)

    /** Main nights ending in the [window] days up to [today], oldest first, and those of them on a tagged day (left out). */
    private fun nights(days: List<DayRec>, today: LocalDate, window: Int, skip: Set<LocalDate>): Pair<List<DayRec>, Int> {
        val all = days.filter { it.night != null && !it.date.isAfter(today) && it.date.isAfter(today.minusDays(window.toLong())) }.sortedBy { it.date }
        return all.filter { it.date !in skip } to all.count { it.date in skip }
    }

    private fun side(ns: List<DayRec>): StealSide {
        val st = ns.filter { it.night!!.deep != null && it.night.rem != null }
        return StealSide(
            ns.size, st.size, ns.takeIf { it.isNotEmpty() }?.map { it.night!!.asleep.toDouble() }?.average(),
            st.takeIf { it.isNotEmpty() }?.map { it.night!!.deep!!.toDouble() }?.average(),
            st.takeIf { it.isNotEmpty() }?.map { it.night!!.rem!!.toDouble() }?.average(),
        )
    }

    /**
     * P5: the usual bedtime and wake time = the medians of the last [USUAL] nights; late = started more than [LATE_MIN]
     * minutes after the usual bedtime; cut short = the alarm ended the sleep ([Eve.kind] ALARM) more than [LATE_MIN] minutes
     * before the usual wake time, against mornings you woke by yourself (NONE or BEFORE). Null under [MIN_OTHER] nights.
     */
    fun steal(days: List<DayRec>, today: LocalDate, alarms: List<AlarmRead>, zone: ZoneId, skip: Set<LocalDate> = emptySet()): Steal? {
        val (ns, tagged) = nights(days, today, WINDOW, skip)
        if (ns.size < MIN_OTHER) return null
        val recent = ns.takeLast(USUAL)
        val bed = median(recent.map { minFrom(it.night!!.start, zone, 12).toDouble() })!!.roundToInt()
        val wake = median(recent.map { minFrom(it.night!!.end, zone, 18).toDouble() })!!.roundToInt()
        val late = ns.filter { minFrom(it.night!!.start, zone, 12) > bed + LATE_MIN }
        val other = ns.filter { it !in late }
        val kinds = ns.associate { it.date to Eve.kind(it.night!!, alarms) }
        val known = kinds.values.any { it != null }
        val cut = ns.filter { kinds[it.date] == WakeKind.ALARM && minFrom(it.night!!.end, zone, 18) < wake - LATE_MIN }
        val nat = ns.filter { kinds[it.date] == WakeKind.NONE || kinds[it.date] == WakeKind.BEFORE }
        return Steal(
            clockOf(bed, 12), clockOf(wake, 18), ns.size, tagged, side(late), side(other),
            if (known) side(cut) else null, if (known) side(nat) else null,
        )
    }

    /** P7: the offer from a median: rounded to 5 minutes, kept within 5 to 11 h (the sleep need stepper's limits, SleepNeed). */
    fun offer(median: Double): Int = ((median / 5).roundToInt() * 5).coerceIn(NEED_LO, NEED_HI)

    /**
     * P7: nights of the last [WINDOW] that ended with no alarm (woke with none set, or before it) and with under [DEBT_MAX]
     * minutes of sleep debt going in (Insights' debt over the 14 nights before, at your sleep need [need]; under 3 nights
     * before = unknown, not counted). The median asleep of those from [NEED_MIN] nights.
     */
    fun realNeed(days: List<DayRec>, today: LocalDate, alarms: List<AlarmRead>, need: Int, skip: Set<LocalDate> = emptySet()): RealNeed {
        val (ns, tagged) = nights(days, today, WINDOW, skip)
        var alarm = 0; var noRecord = 0; var inDebt = 0; var unknown = 0
        val ok = ArrayList<NeedNight>()
        for (d in ns) {
            val n = d.night!!
            val k = Eve.kind(n, alarms)
            if (k == null) { noRecord++; continue }
            if (k == WakeKind.ALARM || k == WakeKind.AFTER) { alarm++; continue }
            val debt = Insights.debt(days, d.date.minusDays(1), need)?.owed
            if (debt == null) { unknown++; continue }
            if (debt >= DEBT_MAX) { inDebt++; continue }
            ok += NeedNight(d.date, n.asleep, k, debt)
        }
        val med = if (ok.size >= NEED_MIN) median(ok.map { it.asleep.toDouble() }) else null
        return RealNeed(ok.sortedByDescending { it.date }, med?.roundToInt(), med?.let(::offer), ns.size, need, alarm, noRecord, inDebt, unknown, tagged)
    }

    // ------------------------------------------------------------------------------------- P11

    private fun row(place: String, home: Boolean, ns: List<PlacedNight>): PlaceRow {
        val dp = ns.mapNotNull { it.deep }
        val fl = ns.mapNotNull { it.fall }
        return PlaceRow(place, home, ns.size, ns.map { it.asleep.toDouble() }.average(), dp.takeIf { it.isNotEmpty() }?.average(), dp.size,
            fl.takeIf { it.isNotEmpty() }?.average(), fl.size)
    }

    /**
     * P11: nights grouped by the place they began (unknown places left out and counted); a group shows from [PLACE_MIN]
     * nights. A stay away = nights on consecutive dates not at home (home known); its first night against the later ones,
     * from [AWAY_MIN] of each.
     */
    fun byPlace(nights: List<PlacedNight>): SleepPlaces {
        val located = nights.filter { it.place != null }
        val groups = located.groupBy { it.place!! }
        val rows = groups.filter { it.value.size >= PLACE_MIN }.map { (p, ns) -> row(p, ns.any { it.home }, ns) }
            .sortedWith(compareBy({ !it.home }, { -it.n }))
        val homeKnown = located.any { it.home }
        val firsts = ArrayList<PlacedNight>()
        val laters = ArrayList<PlacedNight>()
        if (homeKnown) {
            var prev: PlacedNight? = null
            for (n in located.sortedBy { it.date }) {
                if (!n.home) {
                    val cont = prev != null && !prev.home && prev.date == n.date.minusDays(1)
                    if (cont) laters += n else firsts += n
                }
                prev = n
            }
        }
        val show = firsts.size >= AWAY_MIN && laters.size >= AWAY_MIN
        return SleepPlaces(
            rows, groups.count { it.value.size < PLACE_MIN }, if (show) row("First night away", false, firsts) else null,
            if (show) row("Later nights away", false, laters) else null, firsts.size, laters.size, located.size, nights.size, homeKnown,
            located.count { it.via == "wifi" },
        )
    }

    /** P11 / T11: the band's minutes from a session's start to its first light, deep or REM stage; null without stages. */
    fun bandFall(n: NightRuns): Int? {
        val first = n.runs.firstOrNull { it.stage != 0 } ?: return null
        return ((first.fromMs - n.startMs) / MIN_MS).toInt().coerceAtLeast(0)
    }

    /** The A19 fall-asleep timer's result for a night (a result kept from 4 h before its start to its end), else null. */
    fun a19(results: List<LabResult>, start: Long, end: Long): Int? =
        results.filter { it.key == Eve.A19_KEY && it.value >= 0 && it.t in (start - 4 * HOUR_MS)..end }.maxByOrNull { it.t }?.value?.roundToInt()

    // ------------------------------------------------------------------------------------- T11

    /**
     * T11: screen minutes in [from, to) split by the room light: [lux] holds one sample per epoch minute (ms / 60,000). A
     * minute counts as screen time when a span covers its start. Returns (under 5 lux, 5 lux or more, not sampled).
     */
    fun split(spans: List<Pair<Long, Long>>, lux: Map<Long, Float>, from: Long, to: Long): Triple<Int, Int, Int> {
        var d = 0; var l = 0; var u = 0
        var m = Math.floorDiv(from + MIN_MS - 1, MIN_MS)
        val end = Math.floorDiv(to - 1, MIN_MS)
        val ss = spans.filter { it.second > from && it.first < to }
        while (m <= end) {
            val t = m * MIN_MS
            if (ss.any { t >= it.first && t < it.second }) {
                val v = lux[m]
                when { v == null -> u++; v < DARK_LUX -> d++; else -> l++ }
            }
            m++
        }
        return Triple(d, l, u)
    }

    /** T11: one night ending on [date]: 18:00 the day before to 06:00 by hour, and the 2 h before [sleepStart] (null = no night). */
    fun darkNight(date: LocalDate, zone: ZoneId, spans: List<Pair<Long, Long>>, lux: Map<Long, Float>, sleepStart: Long?, fall: Int?, fallA19: Boolean): DarkNight {
        // C-50 f: each hour by the wall clock (18:00, 19:00 ... 05:00), so on a clock-change night the hour labels stay true:
        // a skipped hour holds nothing, a repeated one holds both
        val ev = date.minusDays(1)
        val hours = (0 until NIGHT_HOURS).map { k ->
            val a = WallClock.at(ev, (EVENING_HOUR + k) * 60, zone)
            val b = WallClock.at(ev, (EVENING_HOUR + k + 1) * 60, zone)
            val (d, l, u) = split(spans, lux, a, maxOf(a, b))
            HourDark((EVENING_HOUR + k) % 24, d, l, u)
        }
        val two = sleepStart?.let { s -> split(spans, lux, s - BEFORE_MIN * MIN_MS, s) }
        return DarkNight(date, hours, two?.first, two?.let { it.first + it.second + it.third }, two?.let { it.first + it.second }, fall, fallA19)
    }

    /**
     * T11: the last [DARK_NIGHTS] nights' hours summed; the link: nights whose 2 h before sleep had at least half their screen
     * minutes sampled and a time to fall asleep, split at the middle of their dark minutes (above it = more), from [LINK_MIN]
     * nights a side.
     */
    fun dark(nights: List<DarkNight>, today: LocalDate): DarkRes? {
        val ns = nights.filter { !it.date.isAfter(today) }.sortedBy { it.date }
        if (ns.isEmpty()) return null
        val last = ns.takeLast(DARK_NIGHTS)
        val hours = (0 until NIGHT_HOURS).map { k ->
            val h = (EVENING_HOUR + k) % 24
            val hs = last.mapNotNull { n -> n.hours.firstOrNull { it.hour == h } }
            HourDark(h, hs.sumOf { it.dark }, hs.sumOf { it.lit }, hs.sumOf { it.unsampled })
        }
        val usable = ns.filter { n -> n.fall != null && n.screen2h != null && n.sampled2h != null && n.dark2h != null && (n.screen2h == 0 || n.sampled2h * 2 >= n.screen2h) }
        var link: DarkLink? = null
        if (usable.size >= 2 * LINK_MIN) {
            val cut = median(usable.map { it.dark2h!!.toDouble() })!!
            val more = usable.filter { it.dark2h!! > cut }
            val fewer = usable.filter { it.dark2h!! <= cut }
            if (more.size >= LINK_MIN && fewer.size >= LINK_MIN)
                link = DarkLink(more.map { it.fall!!.toDouble() }.average(), more.size, fewer.map { it.fall!!.toDouble() }.average(), fewer.size, cut.roundToInt())
        }
        return DarkRes(hours, last.size, ns.lastOrNull { it.dark2h != null } ?: ns.last(), link, usable.size)
    }

    // ------------------------------------------------------------------------------------- T15

    /** Minutes from [wake] to [t] (null when [t] is null or before the wake). */
    fun after(wake: Long, t: Long?): Int? = t?.takeIf { it >= wake }?.let { ((it - wake) / MIN_MS).toInt() }

    /** The first coffee tap after [wake] and before 18:00 that day. */
    fun firstCoffee(habits: List<Pair<Long, String>>, wake: Long, zone: ZoneId): Long? {
        val stop = Instant.ofEpochMilli(wake).atZone(zone).toLocalDate().atTime(18, 0).atZone(zone).toInstant().toEpochMilli()
        return habits.filter { it.second == "coffee" && it.first >= wake && it.first < stop }.minOfOrNull { it.first }
    }

    private fun pair(early: List<Double>, late: List<Double>): FirstPair? =
        if (early.size >= FIRST_MIN && late.size >= FIRST_MIN) FirstPair(early.average(), early.size, late.average(), late.size) else null

    /**
     * T15: the last [FIRST_DAYS] mornings; days with the first steps at or before the middle minute ([cut]) against later
     * ones: steps that day, stressed minutes that day, the next night's asleep. Today is left out of the comparison (its
     * day is not over). Each pair from [FIRST_MIN] days a side.
     */
    fun firstHour(mornings: List<FirstMorning>, days: List<DayRec>, today: LocalDate): FirstHour {
        val ms = mornings.filter { !it.date.isAfter(today) && it.date.isAfter(today.minusDays(FIRST_DAYS.toLong())) }.sortedByDescending { it.date }
        val past = ms.filter { it.date.isBefore(today) && it.steps != null }
        val cut = median(past.map { it.steps!!.toDouble() })?.roundToInt()
        val by = days.associateBy { it.date }
        if (cut == null) return FirstHour(ms, null, 0, null, null, null)
        val early = past.filter { it.steps!! <= cut }
        val late = past.filter { it.steps!! > cut }
        fun of(ds: List<FirstMorning>, f: (FirstMorning) -> Double?) = ds.mapNotNull(f)
        val steps = pair(of(early) { by[it.date]?.steps?.toDouble() }, of(late) { by[it.date]?.steps?.toDouble() })
        val stress = pair(of(early) { by[it.date]?.stress?.toDouble() }, of(late) { by[it.date]?.stress?.toDouble() })
        val sleep = pair(of(early) { by[it.date.plusDays(1)]?.night?.asleep?.toDouble() }, of(late) { by[it.date.plusDays(1)]?.night?.asleep?.toDouble() })
        return FirstHour(ms, cut, past.size, steps, stress, sleep)
    }

    /** T15's Today card shows from the band's wake time to 12:00 on the day it ended. */
    fun morningShows(m: FirstMorning?, now: Long, zone: ZoneId): Boolean {
        if (m == null) return false
        val z = Instant.ofEpochMilli(now).atZone(zone)
        return m.date == z.toLocalDate() && now >= m.wake && z.hour < MORNING_END_HOUR
    }
}

// ================================================================================================= the sentences

/** The plain sentences the screens show (here so the tests read them). */
object HabitsWords {
    /** "18 min less deep sleep" / "5 min more REM" / "the same REM" from [less] = other minus this side. */
    fun diff(less: Double, what: String): String {
        val m = less.roundToInt()
        return when {
            m > 0 -> "${Fmt.dur(m)} less $what"
            m < 0 -> "${Fmt.dur(-m)} more $what"
            else -> "the same $what"
        }
    }

    /** P5: late nights against the others (null until it shows). */
    fun late(st: Steal): String? {
        if (!st.lateShows) return null
        val a = st.late; val b = st.other
        return "After a late night: ${diff(b.deep!! - a.deep!!, "deep sleep")} and ${diff(b.rem!! - a.rem!!, "REM")} than on your other " +
            "nights (${a.staged} late nights, ${b.staged} others)."
    }

    /** P5: alarm mornings that cut the night short against mornings you woke by yourself (null until it shows). */
    fun cut(st: Steal): String? {
        if (!st.cutShows) return null
        val a = st.cut!!; val b = st.natural!!
        return "When an alarm cut the night short: ${diff(b.rem!! - a.rem!!, "REM")} and ${diff(b.deep!! - a.deep!!, "deep sleep")} than " +
            "when you woke by yourself (${a.staged} and ${b.staged} mornings)."
    }

    /** P7: why the other nights did not count. */
    fun needLeftOut(r: RealNeed): String {
        val parts = listOfNotNull(
            r.alarm.takeIf { it > 0 }?.let { "$it ended at or after an alarm" },
            r.inDebt.takeIf { it > 0 }?.let { "$it had ${HabitsMath.DEBT_MAX} min or more of sleep debt going in" },
            r.debtUnknown.takeIf { it > 0 }?.let { "$it had too few nights before to know the debt" },
            r.noRecord.takeIf { it > 0 }?.let { "$it came before alarm times were kept" },
            r.tagged.takeIf { it > 0 }?.let { "$it fell on a tagged day" },
        )
        val all = r.looked + r.tagged
        return if (parts.isEmpty()) "All ${r.nights.size} of the last $all nights counted."
        else "Of the last $all nights, ${r.nights.size} counted: " + parts.joinToString("; ") + "."
    }

    /** P7: one qualifying night's words. */
    fun needNight(n: NeedNight): String = (if (n.kind == WakeKind.BEFORE) "Woke before the alarm" else "No alarm set") +
        " · debt going in ${Fmt.dur(n.debtIn)}"

    /** P11: the first night of a stay away against the later ones. */
    fun away(p: SleepPlaces): String? {
        val f = p.first ?: return null
        val l = p.later ?: return null
        val deep = if (f.deep != null && l.deep != null) diff(l.deep - f.deep, "deep sleep") else null
        val fall = if (f.fall != null && l.fall != null) (f.fall - l.fall).roundToInt().let { m ->
            when { m > 0 -> "${Fmt.dur(m)} longer to fall asleep"; m < 0 -> "${Fmt.dur(-m)} quicker to fall asleep"; else -> "the same time to fall asleep" }
        } else null
        val parts = listOfNotNull(diff(l.asleep - f.asleep, "sleep"), deep, fall)
        return "The first night away: " + parts.joinToString(", ") + " than the later nights of a stay (${f.n} and ${l.n} nights)."
    }

    /** T11: the link of dark-screen minutes before sleep and falling asleep. */
    fun link(k: DarkLink): String {
        val d = (k.more - k.fewer).roundToInt()
        val how = when {
            d > 0 -> "${Fmt.dur(d)} longer to fall asleep"
            d < 0 -> "${Fmt.dur(-d)} less time to fall asleep"
            else -> "the same time to fall asleep"
        }
        return "On nights with more than ${Fmt.dur(k.cut)} on the screen in the dark in the 2 hours before sleep, you took $how " +
            "(${Fmt.dur(k.more.roundToInt())} against ${Fmt.dur(k.fewer.roundToInt())}; ${k.moreN} and ${k.fewerN} nights)."
    }

    /** T15: one morning's firsts, minutes after the band's wake ("first steps 6 min · daylight not sampled ..."). */
    fun firsts(m: FirstMorning): String = listOf(
        "steps " + (m.steps?.let { Fmt.dur(it) } ?: "not seen"),
        "daylight " + (m.light?.let { Fmt.dur(it) } ?: if (m.lightSampled) "none seen" else "not sampled"),
        "coffee " + (m.coffee?.let { Fmt.dur(it) } ?: "not logged"),
        "screen " + (m.screen?.let { Fmt.dur(it) } ?: "not seen"),
    ).joinToString(" · ")

    /** T15: early starts against late ones, one line per number that shows. */
    fun pairs(f: FirstHour): List<Pair<String, String>> = listOfNotNull(
        f.steps?.let { "Steps that day" to "Early starts ${Fmt.count(it.early)} · late starts ${Fmt.count(it.late)} (${it.earlyN} and ${it.lateN} days)" },
        f.stress?.let { "Stressed minutes that day" to "Early starts ${Fmt.dur(it.early.roundToInt())} · late starts ${Fmt.dur(it.late.roundToInt())} (${it.earlyN} and ${it.lateN} days)" },
        f.sleep?.let { "Asleep the next night" to "Early starts ${Fmt.dur(it.early.roundToInt())} · late starts ${Fmt.dur(it.late.roundToInt())} (${it.earlyN} and ${it.lateN} nights)" },
    )

    /** T15's Trends card line. */
    fun trend(f: FirstHour): String? {
        val st = f.steps ?: return f.cut?.let { "Middle of ${f.stepsN} mornings · early against late starts from ${HabitsMath.FIRST_MIN} days a side" }
        val d = (st.early - st.late).roundToInt()
        return if (d >= 0) "Early starts went with ${Fmt.count(d)} more steps that day (${st.earlyN} and ${st.lateN} days)"
        else "Early starts went with ${Fmt.count(-d)} fewer steps that day (${st.earlyN} and ${st.lateN} days)"
    }
}

// ================================================================================================= state and commands

/** The whole of fork H's numbers, worked out off the main thread. A part is null when it cannot be worked out yet. */
data class HabitsRes(
    val steal: Steal? = null,
    val need: RealNeed? = null,
    val places: SleepPlaces? = null,
    /** P11: false = Today's trail and places is off and no Wi-Fi place was seen: nights cannot be placed. */
    val placesOn: Boolean = true,
    val dark: DarkRes? = null,
    val first: FirstHour? = null,
)

/** Fork H's live state ([OutUi.habits]). Nothing shows until [ready] (the part has read its files). */
data class HabitsUi(
    val ready: Boolean = false,
    val res: HabitsRes? = null,
    /** P9: the trip planned (null = none). */
    val trip: Trip? = null,
)

sealed interface HabitsCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/habits: drop this part's live state too. */
    data object Cleared : HabitsCmd
    /** P9: keep this trip (replacing the one kept) or delete it. */
    data class SaveTrip(val trip: Trip) : HabitsCmd
    data object DeleteTrip : HabitsCmd
    /** Work everything out again now. */
    data object Refresh : HabitsCmd
}

/** The 4.6 trust layer's lists for fork H's screens, and the privacy paragraph. */
object HabitsText {
    val CARDS: Map<String, Src> = mapOf("Your first hour" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf("Your first hour" to "its line is the times themselves: minutes from waking to each first")
    val FEATURES: Map<String, String> = mapOf(
        "Your sleep by where you slept" to "a view of your nights grouped by place",
        "A plan to move your sleep to a new time zone" to "a planning tool",
        "Your first hour each morning" to "a view of your mornings",
    )
    val NUMS: List<Num> = listOf(
        Num("p5LateCost", Src.WORKED, listOf("What a late night costs your deep sleep and REM"),
            "Not a measured effect of going to bed late: averages of your own late nights against your other nights.",
            "Few late nights make the average jumpy, and the band's stages can be minutes off.",
            keys = listOf("What a late night steals")),
        Num("p7RealNeed", Src.WORKED, listOf("Your real sleep need"),
            "Not a medical sleep need: the middle length of your own nights that ended without an alarm and without sleep debt.",
            "A night you woke early for another reason counts too; it needs at least 5 such nights to say anything.",
            keys = listOf("Your real sleep need")),
        Num("t11DarkScreen", Src.PHONE, listOf("Minutes you used the phone in a dark room"),
            "Not a measure of screen light in your eyes: the room's light at the phone's sensor while the screen was on.",
            "The sensor sits on the front of the phone: a hand or a cover over it reads as dark; minutes without a sample are left out.",
            keys = listOf("Screen in the dark")),
    )
    const val PRIVACY = "Sleep habits (4.9): the trip you plan for the jet-lag plan (a time zone and a date), the room-light " +
        "samples taken while the screen is on (one value a minute from 18:00 to 12:00, only while that switch is on, kept 60 days), " +
        "one line a night of screen minutes in the dark and the names of the Wi-Fi places seen before sleep are kept on this phone " +
        "in private storage until you delete them or use Delete all history. Your places, sleep, alarm times and screen use are read only " +
        "to work the numbers out on this phone; nothing is sent."
}

/** Fork H's files: filesDir/habits (private, no backup), written whole through a tmp file and a rename. */
object HabitsFiles {
    fun write(dir: File, name: String, text: String) {
        try {
            dir.mkdirs()
            val f = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    fun read(dir: File, name: String): String = try { File(dir, name).takeIf { it.exists() }?.zText().orEmpty() } catch (_: Exception) { "" }
}

object HabitsPart : OutPart {
    private var dir: File? = null
    private var lastKey: Any? = null
    private var lastAt = 0L

    override fun init(app: Context) {
        val d = File(app.filesDir, "habits")
        dir = d
        val trip = HabitsFiles.read(d, "trip.csv").lineSequence().firstOrNull { it.isNotBlank() }?.let(Trip::parse)
        Out.set { it.copy(habits = it.habits.copy(ready = true, trip = trip)) }
        LightSampler.init(app)
    }

    /** Works everything out again (off the main thread) at most once a minute when the inputs changed, else every 15 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        // P11's Wi-Fi places: since 5.2 B4 the Wi-Fi place log (WifiLog.kt) keeps them, with Air Live closed too
        if (now - lastAt < MIN_MS) return
        val key = listOf(s.ins?.today, s.ins?.year?.size, s.ins?.year?.lastOrNull(), s.out.eve.alarms.size, s.out.eve.outOfBed.size,
            s.sleepNeed, s.lab.results.size, s.phone.usage, s.phone.nights.size, s.phone.habits.size, s.trail.named.size, s.out.on(HabitsKeys.T11_ON))
        if (key == lastKey && s.out.habits.res != null && now - lastAt < 15 * MIN_MS) return
        lastAt = now
        lastKey = key
        HabitsWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Switch && c.key == HabitsKeys.T11_ON) { LightSampler.check(); lastKey = null; return }
        if (c !is OutCmd.Habits) return
        val d = dir
        when (val x = c.c) {
            is HabitsCmd.SaveTrip -> {
                d?.let { HabitsFiles.write(it, "trip.csv", x.trip.line() + "\n") }
                Out.set { it.copy(habits = it.habits.copy(trip = x.trip)) }
            }
            HabitsCmd.DeleteTrip -> {
                d?.let { File(it, "trip.csv").delete() }
                Out.set { it.copy(habits = it.habits.copy(trip = null)) }
            }
            HabitsCmd.Refresh -> { lastKey = null; lastAt = 0L }
            HabitsCmd.Cleared -> {
                lastKey = null; lastAt = 0L
                Out.set { it.copy(habits = HabitsUi(true)) }
                LightSampler.check()
            }
        }
    }
}
