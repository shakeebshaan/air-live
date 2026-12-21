package app.small.airlive

import android.content.Context
import android.content.Intent
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.10 "Your day in context", fork P (Gauges): the phone's own gauges.
 * - T9 air pressure and how you feel: the phone's pressure sensor every 15 minutes; the 24-hour change compares the small
 *   hours of one night with the night before (the phone usually rests in the same place then; in the day, floors and hills
 *   move the reading too); drop days against other days for mood, headache and energy taps, that night's sleep and the
 *   next morning's resting heart rate and HRV.
 * - T10 phone held low: one gravity reading every 10 s while the screen is on; the phone's angle, not the neck's.
 * - T12 loud listening minutes: headphones connected and the media volume above 80 % of its maximum, once a minute.
 * - T14 lift or stairs: climbs seen by the pressure sensor; with steps it was the stairs, without steps the lift.
 * Every sampler is off until its own switch is turned on, and its battery cost is measured on the phone itself.
 * Logic here is plain Kotlin (JVM-tested in GaugesTest); the Android side is GaugesAndroid.kt.
 */

object GaugesKeys {
    /** T9: read the air pressure every 15 minutes; off until switched on. */
    const val T9_ON = "t9.on"
    /** T10: note the phone's angle while the screen is on; off until switched on. */
    const val T10_ON = "t10.on"
    /** T10: a nudge after 20 minutes held low in one go; off until switched on. */
    const val T10_NUDGE = "t10.nudge"
    /** T12: count minutes with headphones on and the volume high; off until switched on. */
    const val T12_ON = "t12.on"
    /** T14: notice climbs from the air pressure; off until switched on. */
    const val T14_ON = "t14.on"

    /** The samplers whose battery cost is measured. */
    val SAMPLERS = listOf(T9_ON, T10_ON, T12_ON, T14_ON)
}

private const val MIN_MS = 60_000L
private const val HOUR_MS = 3_600_000L
private const val DAY_MS = 86_400_000L

private fun dateOf(t: Long, z: ZoneId): LocalDate = Instant.ofEpochMilli(t).atZone(z).toLocalDate()

private fun median(v: List<Double>): Double? {
    if (v.isEmpty()) return null
    val s = v.sorted()
    val m = s.size / 2
    return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
}

// ================================================================================================= T9 air pressure

/** One pressure reading: epoch ms and hPa. */
data class Hpa(val t: Long, val hpa: Double) {
    fun line(): String = "$t,${String.format(java.util.Locale.US, "%.2f", hpa)}"

    companion object {
        fun parse(s: String): Hpa? {
            val p = s.trim().split(',')
            if (p.size < 2) return null
            val t = p[0].toLongOrNull() ?: return null
            val v = p[1].toDoubleOrNull() ?: return null
            return if (v in PressureMath.VALID) Hpa(t, v) else null
        }
    }
}

/**
 * The small hours of the night ending on [date]: the middle reading from 01:00 to 05:00 and how many readings it had.
 * [wx] = from the weather service's hourly sea-level pressure (5.2 B5), not this phone's sensor.
 */
data class NightP(val date: LocalDate, val hpa: Double, val n: Int, val wx: Boolean = false)

/**
 * Day [date]'s 24-hour change: the night after it (ending on date + 1) minus the night before it (ending on date), hPa.
 * Both nights always come from one source: [wx] = both from the weather service.
 */
data class DayChange(val date: LocalDate, val change: Double, val wx: Boolean = false) {
    val drop: Boolean get() = change <= -PressureMath.DROP_HPA
}

/**
 * One row of drop days against other days. [drop] / [other] are the averages (null with too few days: [dropN] / [otherN]
 * say how many there are); [share] = the row is a share of days (a headache that day), shown as a percentage.
 */
data class CmpRow(
    val name: String, val unit: String, val drop: Double?, val dropN: Int, val other: Double?, val otherN: Int,
    val p: Double?, val clear: Boolean, val share: Boolean = false, val dec: Int = 0,
)

data class PressureCmp(val rows: List<CmpRow>, val dropDays: Int, val otherDays: Int, val tagged: Int)

/** [readings] = this phone's sensor, [wx] = the weather service's sea-level pressure by the hour (both the last 14 days). */
data class PressureRes(
    val readings: List<Hpa>, val nights: List<NightP>, val changes: List<DayChange>, val cmp: PressureCmp, val wx: List<Hpa> = emptyList(),
)

object PressureMath {
    /** A reading every 15 minutes. */
    const val EVERY_MS = 15 * MIN_MS
    const val KEEP_DAYS = 90L
    /** The small hours: from 01:00 to 05:00 (the phone usually rests in one place). */
    const val NIGHT_FROM = 1
    const val NIGHT_TO = 5
    /** At least an hour of readings in the small hours. */
    const val NIGHT_MIN = 4
    /** A drop day: the pressure fell 5 hPa or more from the night before the day to the night after it. */
    const val DROP_HPA = 5.0
    /** Each side of a comparison needs 5 days. */
    const val MIN_DAYS = 5
    /** Near sea level the pressure falls about 0.12 hPa for each metre up (one floor of 3 m is about 0.36 hPa). */
    const val HPA_PER_M = 0.12
    /** A reading counts as "now" for 30 minutes. */
    const val NOW_MS = 30 * MIN_MS
    val VALID = 300.0..1100.0

    /** 5.2 B5: an hourly reading from the weather service counts as "now" for 90 minutes. */
    const val WX_NOW_MS = 90 * MIN_MS
    /** 5.2 B5: the weather service is asked for the last 72 hours (three small hours), at most once an hour. */
    const val WX_PAST_H = 72
    const val WX_RETRY_MS = 60 * MIN_MS

    /** The newest reading at most [within] old at [now] (30 minutes for the sensor); null = none. */
    fun latest(rs: List<Hpa>, now: Long, within: Long = NOW_MS): Hpa? = rs.lastOrNull { it.t <= now }?.takeIf { now - it.t <= within }

    /** The small hours of the night ending on [d]: the middle of the readings from 01:00 to 05:00, from [NIGHT_MIN]. */
    fun night(rs: List<Hpa>, d: LocalDate, z: ZoneId): NightP? {
        val from = d.atTime(NIGHT_FROM, 0).atZone(z).toInstant().toEpochMilli()
        val to = d.atTime(NIGHT_TO, 0).atZone(z).toInstant().toEpochMilli()
        val v = rs.filter { it.t in from until to }.map { it.hpa }
        if (v.size < NIGHT_MIN) return null
        return NightP(d, median(v)!!, v.size)
    }

    /** Every night with enough readings, oldest first. */
    fun nights(rs: List<Hpa>, z: ZoneId): List<NightP> =
        rs.map { dateOf(it.t, z) }.distinct().sorted().mapNotNull { night(rs, it, z) }

    /** Each day with a night on both sides: the night after it minus the night before it. */
    fun changes(nights: List<NightP>): List<DayChange> {
        val by = nights.associateBy { it.date }
        return nights.mapNotNull { n -> by[n.date.plusDays(1)]?.let { DayChange(n.date, it.hpa - n.hpa) } }
    }

    /**
     * 5.2 B5: the nights and changes from both sources. A night is the sensor's where it has one, else the weather
     * service's. A change uses two nights of one source only: the sensor reads the pressure where the phone is and the
     * weather service the pressure corrected to the sea, so the two differ by the height of the place. The sensor's
     * change comes first; the weather's fills the days the sensor has none.
     */
    fun both(rs: List<Hpa>, wx: List<Hpa>, z: ZoneId): Pair<List<NightP>, List<DayChange>> {
        val own = nights(rs, z)
        val w = nights(wx, z).map { it.copy(wx = true) }
        val byOwn = own.associateBy { it.date }
        val byWx = w.associateBy { it.date }
        val ns = (byOwn.keys + byWx.keys).sorted().map { byOwn[it] ?: byWx.getValue(it) }
        val chOwn = changes(own).associateBy { it.date }
        val chWx = changes(w).associateBy { it.date }
        val ch = (chOwn.keys + chWx.keys).sorted().map { chOwn[it] ?: chWx.getValue(it).copy(wx = true) }
        return ns to ch
    }

    /**
     * 5.2 B5: whether to ask the weather service: one of the last two small hours that are over (from 05:00) has no night
     * from the sensor ([own]) or from the weather hours kept ([wx]).
     */
    fun wxWanted(own: List<NightP>, wx: List<Hpa>, now: Long, z: ZoneId): Boolean {
        val t = Instant.ofEpochMilli(now).atZone(z)
        val last = if (t.hour >= NIGHT_TO) t.toLocalDate() else t.toLocalDate().minusDays(1)
        val have = own.map { it.date }.toSet() + nights(wx, z).map { it.date }
        return last !in have || last.minusDays(1) !in have
    }

    /** 5.2 B5: the weather hours kept after an answer: a newer value for an hour replaces the old one; none after [now]; [KEEP_DAYS]. */
    fun mergeWx(kept: List<Hpa>, got: List<Hpa>, now: Long): List<Hpa> {
        val by = LinkedHashMap<Long, Hpa>()
        for (h in kept) by[h.t] = h
        for (h in got) if (h.t <= now) by[h.t] = h
        return keep(by.values.sortedBy { it.t }, now)
    }

    /** The day's readings as hourly middles (hour of the day 0-23 to hPa), for the day's line. */
    fun hourly(rs: List<Hpa>, d: LocalDate, z: ZoneId): List<Pair<Int, Double>> =
        rs.filter { dateOf(it.t, z) == d }.groupBy { Instant.ofEpochMilli(it.t).atZone(z).hour }.toSortedMap()
            .map { (h, v) -> h to median(v.map { it.hpa })!! }

    /** The readings to keep: those of the last [KEEP_DAYS] days. */
    fun keep(rs: List<Hpa>, now: Long): List<Hpa> = rs.filter { it.t >= now - KEEP_DAYS * DAY_MS }

    /**
     * Drop days against other days, each measured day once ([changes]); W2 tagged days ([tags]) are left out and counted.
     * Rows: mood (the day's mood taps, 1-5), a headache that day (a share of days, only once one was ever logged), energy (the
     * day's energy taps, 1-5), that night's asleep (the night ending the next day), the next morning's resting heart rate and
     * HRV. Averages from [MIN_DAYS] days a side; Welch's test with Benjamini-Hochberg across the rows says "clear".
     */
    fun compare(changes: List<DayChange>, recs: List<DayRec>, taps: List<Pair<Long, String>>, tags: Set<LocalDate>, z: ZoneId): PressureCmp {
        val kept = changes.filter { it.date !in tags }
        val tagged = changes.size - kept.size
        val drops = kept.filter { it.drop }.map { it.date }
        val others = kept.filter { !it.drop }.map { it.date }
        val byDay = recs.associateBy { it.date }
        val tapDays = taps.groupBy { dateOf(it.first, z) }
        fun level(prefix: String): (LocalDate) -> Double? = { d ->
            tapDays[d]?.mapNotNull { (_, k) -> if (k.startsWith(prefix)) k.removePrefix(prefix).toIntOrNull()?.takeIf { it in 1..5 }?.toDouble() else null }
                ?.takeIf { it.isNotEmpty() }?.average()
        }
        val anyHeadache = taps.any { it.second == FeelKinds.HEADACHE }
        val getters = buildList<Triple<String, String, (LocalDate) -> Double?>> {
            add(Triple("Mood", "of 5", level(FeelKinds.MOOD)))
            if (anyHeadache) add(Triple("A headache", "of days", { d -> if (tapDays[d]?.any { it.second == FeelKinds.HEADACHE } == true) 100.0 else 0.0 }))
            add(Triple("Energy", "of 5", level(FeelKinds.ENERGY)))
            add(Triple("That night's sleep", "asleep", { d -> byDay[d.plusDays(1)]?.night?.asleep?.toDouble() }))
            add(Triple("Next morning's resting rate", "bpm", { d -> byDay[d.plusDays(1)]?.rest }))
            add(Triple("Next morning's HRV", "ms", { d -> byDay[d.plusDays(1)]?.hrv }))
        }
        val raw = getters.map { (name, unit, get) ->
            val a = drops.mapNotNull(get)
            val b = others.mapNotNull(get)
            val ok = a.size >= MIN_DAYS && b.size >= MIN_DAYS
            val p = if (ok) Chance.welchP(a, b) else null
            CmpRow(name, unit, if (ok) a.average() else null, a.size, if (ok) b.average() else null, b.size, p, false,
                share = name == "A headache", dec = if (unit == "of 5") 1 else 0)
        }
        val ps = raw.mapNotNull { it.p }
        val pass = if (ps.isEmpty()) BooleanArray(0) else Chance.bh(ps)
        var k = 0
        val rows = raw.map { r -> if (r.p == null) r else r.copy(clear = pass[k++]) }
        return PressureCmp(rows, drops.size, others.size, tagged)
    }
}

/** The kinds the "how you feel" taps write into the Quick log's file (mood already there: "mood1" to "mood5"). */
object FeelKinds {
    const val MOOD = "mood"
    const val HEADACHE = "headache"
    const val ENERGY = "energy"
    val ENERGY_WORDS = listOf("Drained", "Low", "OK", "Good", "Full")
}

// ================================================================================================= T10 phone held low

/** One minute of tilt readings: the epoch minute, the readings taken (one every 10 s) and how many were held low. */
data class TiltMin(val minute: Long, val samples: Int, val low: Int) {
    fun line(): String = "$minute,$samples,$low"

    companion object {
        fun parse(s: String): TiltMin? {
            val p = s.trim().split(',')
            if (p.size < 3) return null
            val m = p[0].toLongOrNull() ?: return null
            val n = p[1].toIntOrNull() ?: return null
            val l = p[2].toIntOrNull() ?: return null
            return if (n in 1..12 && l in 0..n) TiltMin(m, n, l) else null
        }
    }
}

/** A day of tilt readings: seconds held low, seconds sampled and the longest run of mostly-low minutes (minutes). */
data class TiltDay(val date: LocalDate, val lowSec: Int, val sampledSec: Int, val longestMin: Int)

data class TiltRes(val days: List<TiltDay>)

object TiltMath {
    /** One reading every 10 s while the screen is on; each reading stands for its 10 s. */
    const val EVERY_S = 10
    /** Held low: the screen faces up and lies 30 degrees or less from flat. */
    const val LOW_DEG = 30.0
    /** Flatter than 3 degrees: the phone is lying on something (a table), not held; not counted as held low. */
    const val FLAT_DEG = 3.0
    /** The nudge: 20 minutes held low in one go, at most one an hour. */
    const val NUDGE_S = 20 * 60
    const val NUDGE_GAP_MS = HOUR_MS
    /** A run ends after 3 readings in a row (30 s) not held low, or a gap of more than 30 s (the screen went off). */
    const val BREAK_READINGS = 3
    const val GAP_MS = 30_000L
    const val KEEP_DAYS = 30L
    const val SHOW_DAYS = 14

    /** The angle between the screen and flat, from the gravity vector in the phone's axes (z out of the screen): 0 = flat
     *  face up, 90 = upright, 180 = face down. Null when the vector is too short to read (free fall, a bad reading). */
    fun angle(gx: Double, gy: Double, gz: Double): Double? {
        val n = sqrt(gx * gx + gy * gy + gz * gz)
        if (n < 1.0) return null
        return Math.toDegrees(acos((gz / n).coerceIn(-1.0, 1.0)))
    }

    /** Held low: more than [FLAT_DEG] and at most [LOW_DEG] from flat, face up. */
    fun low(angle: Double): Boolean = angle > FLAT_DEG && angle <= LOW_DEG

    /** The nudge is due: its switch on, 20 minutes held low in this run, the last nudge an hour ago or more. */
    fun nudgeDue(on: Boolean, runSec: Int, lastNudge: Long, now: Long): Boolean = on && runSec >= NUDGE_S && now - lastNudge >= NUDGE_GAP_MS

    /** The last [SHOW_DAYS] days up to [today], oldest first (days with no readings count 0). */
    fun days(mins: List<TiltMin>, today: LocalDate, z: ZoneId): List<TiltDay> {
        val by = mins.groupBy { dateOf(it.minute * MIN_MS, z) }
        return (SHOW_DAYS - 1 downTo 0).map { k ->
            val d = today.minusDays(k.toLong())
            val ms = by[d].orEmpty().sortedBy { it.minute }
            var best = 0
            var run = 0
            var prev = Long.MIN_VALUE
            for (m in ms) {
                val mostly = m.low * 2 >= m.samples && m.low > 0
                run = if (mostly) (if (m.minute == prev + 1) run + 1 else 1) else 0
                if (run > best) best = run
                prev = m.minute
            }
            TiltDay(d, ms.sumOf { it.low } * EVERY_S, ms.sumOf { it.samples } * EVERY_S, best)
        }
    }
}

/** T10's live run: seconds held low in the current run; a run ends after [TiltMath.BREAK_READINGS] readings in a row not
 *  held low, a gap of more than [TiltMath.GAP_MS] between readings, or the screen going off. */
class TiltRun {
    var lowSec = 0
        private set
    private var notLow = 0
    private var lastT = Long.MIN_VALUE

    fun feed(t: Long, low: Boolean): Int {
        if (lastT != Long.MIN_VALUE && t - lastT > TiltMath.GAP_MS) reset()
        lastT = t
        if (low) {
            notLow = 0
            lowSec += TiltMath.EVERY_S
        } else if (++notLow >= TiltMath.BREAK_READINGS) {
            lowSec = 0
            notLow = 0
        }
        return lowSec
    }

    fun reset() {
        lowSec = 0
        notLow = 0
        lastT = Long.MIN_VALUE
    }
}

// ================================================================================================= T12 loud listening

/** One minute with headphones connected: the epoch minute and the media volume as a share of its maximum (0-100). */
data class LoudMin(val minute: Long, val pct: Int) {
    fun line(): String = "$minute,$pct"

    companion object {
        fun parse(s: String): LoudMin? {
            val p = s.trim().split(',')
            if (p.size < 2) return null
            val m = p[0].toLongOrNull() ?: return null
            val v = p[1].toIntOrNull()?.takeIf { it in 0..100 } ?: return null
            return LoudMin(m, v)
        }
    }
}

/** A day: minutes with headphones connected and minutes of those with the volume above 80 %. */
data class LoudDay(val date: LocalDate, val connected: Int, val loud: Int)

data class LoudRes(val days: List<LoudDay>)

object LoudMath {
    /** Loud: the media volume above 80 % of its maximum. */
    const val LOUD_PCT = 80
    const val KEEP_DAYS = 30L
    const val WEEK_DAYS = 7

    /** The volume as a whole share of its maximum (0 when the maximum is not known). */
    fun pct(index: Int, max: Int): Int = if (max <= 0) 0 else (100.0 * index.coerceIn(0, max) / max).roundToInt()

    fun loud(pct: Int): Boolean = pct > LOUD_PCT

    /** The last [WEEK_DAYS] days up to [today], oldest first; a minute counts once (the newest sample of that minute). */
    fun days(mins: List<LoudMin>, today: LocalDate, z: ZoneId): List<LoudDay> {
        val one = mins.associateBy { it.minute }.values
        val by = one.groupBy { dateOf(it.minute * MIN_MS, z) }
        return (WEEK_DAYS - 1 downTo 0).map { k ->
            val d = today.minusDays(k.toLong())
            val ms = by[d].orEmpty()
            LoudDay(d, ms.size, ms.count { loud(it.pct) })
        }
    }
}

// ================================================================================================= T14 lift or stairs

enum class ClimbKind(val word: String) { STAIRS("stairs"), LIFT("lift"), UNSURE("not sure") }

/** One climb: from [t0] to [t1] (epoch ms), [riseM] metres up, the phone's steps during it (null = not counted) and where. */
data class Climb(val t0: Long, val t1: Long, val riseM: Double, val steps: Int?, val place: String?) {
    val kind: ClimbKind get() = ClimbMath.kind(steps, t1 - t0)

    fun line(): String = listOf(t0, t1, String.format(java.util.Locale.US, "%.1f", riseM), steps ?: "", place?.replace(',', ' ') ?: "").joinToString(",")

    companion object {
        fun parse(s: String): Climb? {
            val p = s.trim().split(',')
            if (p.size < 5) return null
            val t0 = p[0].toLongOrNull() ?: return null
            val t1 = p[1].toLongOrNull() ?: return null
            val r = p[2].toDoubleOrNull() ?: return null
            return Climb(t0, t1, r, p[3].toIntOrNull(), p[4].takeIf { it.isNotBlank() })
        }
    }
}

/** A week of climbs: counts by kind and, per place where known, stairs and lift rides. */
data class ClimbWeek(val stairs: Int, val lift: Int, val unsure: Int, val places: List<Triple<String, Int, Int>>)

data class ClimbRes(val climbs: List<Climb>)

object ClimbMath {
    /** A climb: 2.5 m up or more within 2 minutes (about a floor). */
    const val RISE_M = 2.5
    const val WINDOW_MS = 120_000L
    /** A climb ends when the height has not gone up by 0.1 m for 20 s, or falls 1.5 m back from its top. */
    const val SETTLE_MS = 20_000L
    const val STEP_UP_M = 0.1
    const val FALL_BACK_M = 1.5
    /** The low a climb starts from: the last reading within 0.3 m of the lowest of the 2 minutes (the sensor's noise). */
    const val LOW_NOISE_M = 0.3
    /** A gap of more than 30 s between readings starts again (the sensor's batch was lost or the app paused). */
    const val GAP_MS = 30_000L
    /** 8 or more phone steps during it: the stairs; 3 or fewer: the lift; in between, or steps not counted: not sure. */
    const val STAIRS_STEPS = 8
    const val LIFT_STEPS = 3
    /** A ride with no steps that lasts over 90 s is not called a lift (a road up a hill in a car reads the same). */
    const val LIFT_MAX_MS = 90_000L
    const val FLOOR_M = 3.0
    const val KEEP_DAYS = 90L
    const val WEEK_DAYS = 7

    fun kind(steps: Int?, durMs: Long): ClimbKind = when {
        steps == null -> ClimbKind.UNSURE
        steps >= STAIRS_STEPS -> ClimbKind.STAIRS
        steps <= LIFT_STEPS -> if (durMs <= LIFT_MAX_MS) ClimbKind.LIFT else ClimbKind.UNSURE
        else -> ClimbKind.UNSURE
    }

    /** Steps between [t0] and [t1] from the step counter's readings (epoch ms, its running count): the count at the last
     *  reading at or before [t1] minus the last at or before [t0]; null when there is no reading before [t0] or after it. */
    fun stepsBetween(counter: List<Pair<Long, Long>>, t0: Long, t1: Long): Int? {
        val a = counter.lastOrNull { it.first <= t0 } ?: return null
        val b = counter.lastOrNull { it.first <= t1 } ?: return null
        if (counter.none { it.first >= t1 } && b.first < t1 - SETTLE_MS) return null
        return (b.second - a.second).coerceAtLeast(0).toInt()
    }

    /** The last [WEEK_DAYS] days up to [today]: counts by kind and, by place (where known), stairs and lift rides. */
    fun week(climbs: List<Climb>, today: LocalDate, z: ZoneId): ClimbWeek {
        val from = today.minusDays((WEEK_DAYS - 1).toLong())
        val w = climbs.filter { val d = dateOf(it.t0, z); !d.isBefore(from) && !d.isAfter(today) }
        val places = w.filter { it.place != null && it.kind != ClimbKind.UNSURE }.groupBy { it.place!! }
            .map { (p, cs) -> Triple(p, cs.count { it.kind == ClimbKind.STAIRS }, cs.count { it.kind == ClimbKind.LIFT }) }
            .sortedByDescending { it.second + it.third }
        return ClimbWeek(w.count { it.kind == ClimbKind.STAIRS }, w.count { it.kind == ClimbKind.LIFT }, w.count { it.kind == ClimbKind.UNSURE }, places)
    }

    /** Height from pressure with the standard atmosphere (the same formula as the C6 stair counter). */
    fun altitude(hPa: Double): Double = StairCounter.altitude(hPa)
}

/**
 * T14's climb finder, fed the pressure readings in order. Heights are smoothed with the middle of the last 5 readings
 * (a door's pressure jump is one reading). A climb starts when the height is [ClimbMath.RISE_M] above its lowest point of
 * the last 2 minutes, runs while it keeps going up, and ends at its top ([ClimbMath.SETTLE_MS] without going higher, or a
 * fall of [ClimbMath.FALL_BACK_M] from the top). Going down is never a climb; the weather's slow drift (about 1 m an hour)
 * never reaches 2.5 m in 2 minutes. Steps and the place are added by the caller.
 */
class ClimbFinder {
    private val raw = ArrayDeque<Double>()
    private val win = ArrayDeque<Pair<Long, Double>>()
    private var start: Pair<Long, Double>? = null
    private var top: Pair<Long, Double>? = null
    private var lastT = Long.MIN_VALUE

    /** One reading; returns a climb when one has just ended. */
    fun feed(t: Long, hPa: Double): Climb? {
        if (hPa !in PressureMath.VALID) return null
        var done: Climb? = null
        if (lastT != Long.MIN_VALUE && t - lastT > ClimbMath.GAP_MS) {
            done = finish()
            raw.clear(); win.clear()
        }
        lastT = t
        raw.addLast(ClimbMath.altitude(hPa))
        if (raw.size > 5) raw.removeFirst()
        val a = median(raw.toList())!!
        val s = start
        val tp = top
        if (s != null && tp != null) {
            when {
                a > tp.second + ClimbMath.STEP_UP_M -> top = t to a
                a < tp.second - ClimbMath.FALL_BACK_M || t - tp.first >= ClimbMath.SETTLE_MS -> {
                    done = finish()
                    win.clear()
                    win.addLast(t to a)
                }
            }
            return done
        }
        win.addLast(t to a)
        while (win.isNotEmpty() && win.first().first < t - ClimbMath.WINDOW_MS) win.removeFirst()
        val low = win.minOf { it.second }
        if (a - low >= ClimbMath.RISE_M) {
            // the climb starts where the height last sat at its low (within the sensor's noise), not at the window's oldest low
            start = win.last { it.second <= low + ClimbMath.LOW_NOISE_M }
            top = t to a
        }
        return done
    }

    /** Ends a climb in progress (the stream stopped): its top so far. */
    fun finish(): Climb? {
        val s = start ?: return null
        val tp = top ?: return null
        start = null
        top = null
        return Climb(s.first, tp.first, tp.second - s.second, null, null)
    }
}

// ================================================================================================= battery cost

/** One battery reading: when, the level (%), the charge counter (µAh; null = not given) and which samplers were on. */
data class BattMark(val t: Long, val pct: Int, val uah: Long?, val plugged: Boolean, val on: Set<String>) {
    fun line(): String = listOf(t, pct, uah ?: "", if (plugged) 1 else 0, on.joinToString(";")).joinToString(",")

    companion object {
        fun parse(s: String): BattMark? {
            val p = s.trim().split(',')
            if (p.size < 5) return null
            val t = p[0].toLongOrNull() ?: return null
            val pct = p[1].toIntOrNull()?.takeIf { it in 0..100 } ?: return null
            return BattMark(t, pct, p[2].toLongOrNull()?.takeIf { it > 0 }, p[3] == "1", p[4].split(';').filter { it.isNotBlank() }.toSet())
        }
    }
}

/**
 * A sampler's measured cost: hours on battery with it on and with every gauge off, and the drain in each (mA when the phone
 * gives its charge counter on every reading used, else % an hour).
 */
data class BattCost(val onH: Double, val offH: Double, val onRate: Double?, val offRate: Double?, val mA: Boolean) {
    val ready: Boolean get() = onH >= BattMath.MIN_H && offH >= BattMath.MIN_H && onRate != null && offRate != null
    val extra: Double? get() = if (ready) onRate!! - offRate!! else null
}

object BattMath {
    const val EVERY_MS = 15 * MIN_MS
    /** Two readings up to 3 hours apart make one stretch (the phone may sleep through the 15-minute tick). */
    const val MAX_GAP_MS = 3 * HOUR_MS
    /** Each side needs 2 hours on battery. */
    const val MIN_H = 2.0
    const val KEEP_DAYS = 30L

    /**
     * The cost of [key]: stretches between two readings in a row, on battery at both ends and not charged in between, either
     * with [key] the ONLY gauge on at both ends or with no gauge on at both ends. The drain of each side = its total fall over
     * its total time. (Critic C-40: a stretch with several gauges on was billed in full to each of them; it now counts for
     * none, so four gauges on together no longer each read the drain of all four.)
     */
    fun cost(marks: List<BattMark>, key: String): BattCost {
        val on = ArrayList<Pair<BattMark, BattMark>>()
        val off = ArrayList<Pair<BattMark, BattMark>>()
        val alone = setOf(key)
        for ((a, b) in marks.sortedBy { it.t }.zipWithNext()) {
            val dt = b.t - a.t
            if (dt <= 0 || dt > MAX_GAP_MS || a.plugged || b.plugged || b.pct > a.pct) continue
            when {
                a.on == alone && b.on == alone -> on += a to b
                a.on.isEmpty() && b.on.isEmpty() -> off += a to b
            }
        }
        val mA = (on + off).isNotEmpty() && (on + off).all { it.first.uah != null && it.second.uah != null }
        fun hours(l: List<Pair<BattMark, BattMark>>) = l.sumOf { it.second.t - it.first.t } / HOUR_MS.toDouble()
        fun rate(l: List<Pair<BattMark, BattMark>>): Double? {
            val h = hours(l)
            if (h <= 0) return null
            val fall = if (mA) l.sumOf { (it.first.uah!! - it.second.uah!!).toDouble() } / 1000.0 else l.sumOf { (it.first.pct - it.second.pct).toDouble() }
            return fall / h
        }
        return BattCost(hours(on), hours(off), rate(on), rate(off), mA)
    }
}

// ================================================================================================= the part's state

data class GaugesRes(
    val at: Long,
    val pressure: PressureRes?,
    val tilt: TiltRes?,
    val loud: LoudRes?,
    val climbs: ClimbRes?,
    /** Each sampler's measured battery cost (key of [GaugesKeys.SAMPLERS]). */
    val costs: Map<String, BattCost> = emptyMap(),
)

data class GaugesUi(
    val ready: Boolean = false,
    /** This phone has a pressure sensor (null = not known yet). */
    val baro: Boolean? = null,
    /** A gravity sensor, or an accelerometer to read gravity from. */
    val gravity: Boolean? = null,
    /** A step counter for T14's stairs or lift. */
    val stepCounter: Boolean? = null,
    val res: GaugesRes? = null,
)

sealed interface GaugesCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/gauges: drop this part's live state. */
    data object Cleared : GaugesCmd
    /** Work the numbers out again now. */
    data object Refresh : GaugesCmd
}

// ================================================================================================= words and the trust layer

object GaugesWords {
    fun hpa(v: Double): String = "${Fmt.num(v, 1)} hPa"
    fun hpaChange(v: Double): String = Fmt.change(v, 1, "hPa")

    /** "about 0.4 % an hour more with it on" or how long it still needs. */
    fun cost(c: BattCost?): String {
        if (c == null) return "Battery cost: not measured yet."
        val unit = if (c.mA) "mA" else "% an hour"
        val x = c.extra
        return if (x == null) {
            "Battery cost: not measured yet (${Fmt.num(c.onH, 1)} h on battery with only this gauge on and ${Fmt.num(c.offH, 1)} h with every gauge off so far; 2 h each needed)."
        } else {
            val word = if (x > 0) "more" else "less"
            "Battery cost measured on this phone: about ${Fmt.num(abs(x), if (c.mA) 0 else 1)} $unit $word with it on " +
                "(${Fmt.num(c.onH, 0)} h with only this gauge on, ${Fmt.num(c.offH, 0)} h with every gauge off; screen use and other apps move it too)."
        }
    }

    fun cmpValue(r: CmpRow): String = when {
        r.drop == null || r.other == null -> "–"
        r.share -> "${Fmt.share(r.drop)} / ${Fmt.share(r.other)}"
        r.unit == "asleep" -> "${Fmt.dur(r.drop.roundToInt())} / ${Fmt.dur(r.other.roundToInt())}"
        else -> "${Fmt.num(r.drop, r.dec)} / ${Fmt.num(r.other, r.dec)}"
    }

    fun cmpSub(r: CmpRow): String = when {
        r.drop == null || r.other == null -> "From ${PressureMath.MIN_DAYS} days a side · ${r.dropN} drop, ${r.otherN} other so far"
        else -> "Drop days / other days · ${r.dropN} and ${r.otherN} days · " + if (r.clear) "clear" else "could be chance"
    }

    /** 5.2 B5: "3 of 20 night-to-night changes come from the weather service ..." */
    fun wxLine(wx: Int, all: Int): String =
        "$wx of $all night-to-night ${if (all == 1) "change comes" else "changes come"} from the weather service: its pressure is " +
            "corrected to the sea, so it is compared only with its own nights."

    fun climbLine(w: ClimbWeek): String {
        val n = w.stairs + w.lift
        val head = if (n == 0) "No stairs or lift rides told apart in the last 7 days" else "Stairs ${w.stairs} of $n times in the last 7 days"
        return head + if (w.unsure > 0) " (${w.unsure} not sure)." else "."
    }
}

object GaugesText {
    val CARDS: Map<String, Src> = mapOf("Pressure and how you feel" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf("Pressure and how you feel" to "its line is counts of days: drop days and the days measured")
    val FEATURES: Map<String, String> = mapOf(
        "Air pressure through the day and how you feel on days it drops" to "a view of the pressure readings and the drop days",
        "Climbs the phone noticed from the air pressure" to "a list of climbs, each with its steps",
    )
    val NUMS: List<Num> = listOf(
        Num("t9Pressure", Src.PHONE, listOf("The air pressure from this phone's pressure sensor"),
            "Not the weather station's pressure, which is corrected to the sea: the reading where the phone is, so floors and hills move it too. " +
                "Nights the sensor missed can take the weather service's pressure, corrected to the sea, and a change never mixes the two.",
            "Readings come only while Air Live runs; the change uses the small hours, when the phone usually rests in one place. The " +
                "weather service is asked only with the weather on, for the place the phone last knew.",
            keys = listOf("Air pressure")),
        Num("t10HeldLow", Src.PHONE, listOf("Minutes a day you used the phone tilted steeply down"),
            "Not the angle of your neck: the phone's own angle from flat, read while the screen is on.",
            "Reading while lying down or with the phone on your knees counts too; minutes with no reading are left out.",
            keys = listOf("Phone held low")),
        Num("t12Loud", Src.PHONE, listOf("Minutes with headphones on and the volume above"),
            "Not how loud the sound is in decibels: the phone's volume setting, which plays louder on some headphones than on others.",
            "A minute counts once a minute's check sees it; headphones that set their own volume are read as the phone reports them.",
            keys = listOf("Calls and headphones")),
        Num("t14Climbs", Src.PHONE, listOf("Climbs of a floor or more seen by the phone's pressure sensor"),
            "Not a floor count from the building: a rise of 2.5 m or more within 2 minutes, from the air pressure.",
            "An escalator reads as a lift; a climb while the phone sleeps can be missed; steps come from the phone, not the band.",
            keys = listOf("Lift or stairs")),
    )
    const val PRIVACY = "The phone's gauges (4.10): with their switches on, the air pressure every 15 minutes (kept 90 days), the " +
        "phone's angle while the screen is on (one line a minute, kept 30 days), the minutes with headphones on and the volume " +
        "setting (kept 30 days) and each climb the pressure sensor saw with its steps and the named place you were at (kept 90 " +
        "days) are kept on this phone in private storage until you delete them or use Delete all history. While Air Live runs it also " +
        "notes the battery level every 15 minutes, even with every gauge off, so each gauge's cost can be measured against the " +
        "time it is off (kept 30 days, same storage). The headache and energy taps go into the Quick log's own file. No sound " +
        "is recorded. With the air pressure on and the weather on (WORKOUTS > Trails), a night with no reading from the " +
        "sensor asks Open-Meteo (free, no account) at most once an hour for the last ${PressureMath.WX_PAST_H} hours' pressure " +
        "corrected to the sea, sending only the place rounded to about 1 km; the hours that come back are kept 90 days in the " +
        "same storage. Nothing else is sent."
}

// ================================================================================================= the part

object GaugesPart : OutPart {
    private var lastKey: Any? = null
    private var lastAt = 0L

    override fun init(app: Context) {
        Out.set { it.copy(gauges = it.gauges.copy(ready = true)) }
        GaugeSampler.init(app)
    }

    /** Works everything out again (off the main thread) at most once a minute when the inputs changed, else every 15 minutes. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < MIN_MS) return
        val key = listOf(GaugeSampler.stamp, s.phone.habits.size, s.ins?.year?.size, s.ins?.today, DayTags.now.size,
            GaugesKeys.SAMPLERS.map { s.out.on(it) }, s.trail.wxOn)
        if (key == lastKey && s.out.gauges.res != null && now - lastAt < 15 * MIN_MS) return
        lastAt = now
        lastKey = key
        GaugesWork.start(s)
    }

    override fun cmd(c: OutCmd) {
        if (c is OutCmd.Switch && (c.key in GaugesKeys.SAMPLERS || c.key == GaugesKeys.T10_NUDGE)) {
            GaugeSampler.check()
            lastKey = null; lastAt = 0L
            return
        }
        if (c !is OutCmd.Gauges) return
        when (c.c) {
            GaugesCmd.Refresh -> { lastKey = null; lastAt = 0L }
            GaugesCmd.Cleared -> {
                lastKey = null; lastAt = 0L
                GaugeSampler.cleared()
                Out.set { it.copy(gauges = GaugesUi(true, it.gauges.baro, it.gauges.gravity, it.gauges.stepCounter)) }
            }
        }
    }

    override fun alarm(app: Context, i: Intent): Boolean = GaugeSampler.alarm(app, i)
}

/** Fork P's files: filesDir/gauges (private, no backup); appended a line at a time, pruned whole through a tmp file and a rename. */
object GaugesFiles {
    const val PRESSURE = "pressure.csv"
    const val TILT = "tilt.csv"
    const val LOUD = "loud.csv"
    const val CLIMBS = "climbs.csv"
    const val BATT = "batt.csv"
    /** 5.2 B5: the weather service's sea-level pressure by the hour (Hpa lines), for nights the sensor has none. */
    const val WXPRESSURE = "wxpressure.csv"

    fun lines(dir: File, name: String): List<String> = try {
        File(dir, name).takeIf { it.exists() }?.zLines().orEmpty()
    } catch (_: Exception) { emptyList() }

    fun append(dir: File, name: String, line: String) {
        try {
            dir.mkdirs()
            File(dir, name).zAppend(line + "\n")
        } catch (_: Exception) {}
    }

    fun write(dir: File, name: String, text: String) {
        try {
            dir.mkdirs()
            val f = File(dir, name)
            val tmp = File(dir, "$name.tmp")
            SafeIo.writeAtomic(f, text.toByteArray(), tmp)
        } catch (_: Exception) {}
    }
}
