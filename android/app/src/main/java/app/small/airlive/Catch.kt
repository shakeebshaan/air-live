package app.small.airlive

import android.content.Context
import android.net.Uri
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.ceil

/*
 * Air Live 4.14b fork C: catching up with your usual, on the outside hub ([Out]). X11 race your average day, X12 pace lines
 * against your usual, X13 catch-up plan, X14 catch-up nudge, X15 week catch-up, X16 on-par streaks. "Usual" is [Usual8]: the
 * median of the same weekday over the last 8 weeks, the middle half as the normal spread, under 3 weeks hidden and said.
 *
 * Fixed, written-out sums only (running totals, medians, percentiles, counts). Pure logic here (CatchMath, CatchNudge: JVM
 * tests in CatchTest); the part's background reads and X14's notification in CatchAndroid.kt; the screens in ClearCatch.kt.
 * The minute curves run midnight to midnight (the band's minutes are kept that way); the week and streak totals are the
 * day lines, so they follow the 4.13 V10 day end the way Ranks.kt does.
 */

// ---------------------------------------------------------------- the numbers

/** The six numbers of X12. [curve] = known minute by minute (a running total by time of day); else a synced day total. */
enum class CatchKind(val key: String, val title: String, val lower: String, val unit: String, val curve: Boolean, private val levelBelow: Double) {
    STEPS("steps", "Steps", "steps", "steps", true, 25.0),
    ACTIVE("active", "Active minutes", "active minutes", "min", true, 0.5),
    ZONE("zone", "Zone 2+ minutes", "zone 2+ minutes", "min", true, 0.5),
    KCAL("kcal", "Band calories", "band calories", "kcal", false, 5.0),
    CLIMB("climb", "Climb", "climb", "m", false, 0.5),
    DIST("distance", "Distance", "distance", "km", false, 0.05);

    /** The number alone: "6,420", "4.6". */
    fun num(v: Double): String = if (this == DIST) Fmt.num(v, 1) else Fmt.count(v)

    /** A value with its unit: "6,420 steps", "34 min", "1,640 kcal", "42 m", "4.6 km". */
    fun fmt(v: Double): String = "${num(v)} $unit"

    /**
     * Round 7 P-114: [v] as [num] shows it (whole, or one decimal for distance; halves up, as Fmt), so a gap or a sum is
     * worked out from the numbers on screen and adds up there (an 8-week usual of 12,505.5 shows 12,506; 20,170 is 7,664 ahead).
     */
    fun shown(v: Double): Double = if (this == DIST) Math.round(v * 10) / 10.0 else Math.round(v).toDouble()

    /** A gap under this reads "level". */
    fun level(d: Double): Boolean = abs(d) < levelBelow

    companion object {
        fun of(key: String?): CatchKind? = entries.firstOrNull { it.key == key }
    }
}

/** One finished circuit's band minutes: its length in whole minutes, steps, active-minute credit and zone 2+ minutes. */
data class CircuitMins(val start: Long, val minutes: Int, val steps: Int, val active: Int?, val zone: Int?)

/**
 * One past day's minute numbers (midnight to midnight). [active] and [zone]: null without heart zones or when the band was
 * worn under [CatchMath.WORN] minutes (a day mostly off the wrist is unknown, not zero). The walk numbers: steady walking
 * (5+ minutes in a row at 90-135 steps a minute, DayMath's rule), its steps, the minutes of it with a heart reading, and the
 * active credit and zone 2+ minutes in those.
 */
data class DayMins(
    val date: LocalDate, val worn: Int, val steps: Int, val active: Int?, val zone: Int?,
    val walkMin: Int = 0, val walkSteps: Int = 0, val walkHr: Int = 0, val walkActive: Int = 0, val walkZone: Int = 0,
    val circuits: List<CircuitMins> = emptyList(),
)

/** Today's readings (calendar day: the minute curves run from midnight). */
class CatchToday(
    val date: LocalDate,
    /** The clock minute now. */
    val nowMin: Int,
    /** The band's steps a minute from midnight (its synced part). */
    val steps: IntArray? = null,
    /** The band's steps are synced up to this clock minute (null = the last minute with steps). */
    val stepsTo: Int? = null,
    /** The band's synced total as the Steps card shows it (null = the minutes' sum). */
    val bandSteps: Int? = null,
    /** Steps this phone counted since the band's newest steps (null = the phone does not count them). */
    val phoneSteps: Int? = null,
    /** The band's heart rate a minute today (0 = no reading), live and synced merged. */
    val bpm: IntArray? = null,
    /** Today's band calories by the hour (the blocks Close today's gap reads), with the minute they cover to. */
    val kcal: PriceDayBurn? = null,
    /** The band's synced distance (km) and climb (m) today, and the clock minutes they are synced to. */
    val distKm: Double? = null,
    val distTo: Int? = null,
    val climbM: Double? = null,
    val climbTo: Int? = null,
)

/** Everything X11-X16 read. [curves]: the running totals (steps, active credit, zone 2+) of the past days that count. */
class CatchIn(
    val today: CatchToday,
    /** The day you are living (4.13 V10) for the week and streak totals. */
    val dayToday: LocalDate,
    val days: List<DayRec>,
    val mins: Map<LocalDate, DayMins>,
    val curves: Map<CatchKind, Map<LocalDate, IntArray>>,
    val zones: Zones?,
    val skip: Set<LocalDate> = emptySet(),
    val tags: Map<LocalDate, String> = emptyMap(),
    val burns: List<PriceDayBurn> = emptyList(),
    val now: Long = 0L,
    /** 5.2 V10 (B11): the minutes the curves run, from the date's midnight to the day's end (1,440 with midnight; 1,680 with 04:00). */
    val dayMinutes: Int = 1440,
    /**
     * Round 7 C-157: today's steps as MOVE shows them (StepsNow: the band's, then this phone's after the band's sync), for the
     * week and streak totals (null = the race's band count, [CatchToday.bandSteps]). The race itself stays on the band's steps.
     */
    val stepsToday: Double? = null,
)

/**
 * X11 / X12: one number today against its usual by the same clock minute. [now] = today's value by [at]; [usual] = the usual
 * by [at] (for a day total: the usual day times the usual share of the day by [at]); [day] = the usual whole day; [share] and
 * [shareFrom] for a day total; [why] = why there is no comparison (too few weeks, not synced today, no heart zones), shown
 * instead of numbers. [curve] and [line] (minute numbers): the usual curve and today's running total (minute, value).
 */
data class PaceRow(
    val kind: CatchKind,
    val now: Double?,
    val at: Int?,
    val usual: UsualOf?,
    val day: UsualOf?,
    val share: Double? = null,
    val shareFrom: String? = null,
    val shareDays: Int = 0,
    val why: String? = null,
    val curve: UsualCurve? = null,
    val line: List<Pair<Int, Double>> = emptyList(),
    val phone: Int? = null,
) {
    /** Today minus the usual by [at], each as shown (round 7 P-114: [CatchKind.shown]); null when there is no comparison. */
    val diff: Double? get() = if (why == null && now != null && usual != null && !usual.thin) kind.shown(now) - kind.shown(usual.median) else null
    val ok: Boolean get() = diff != null
    val behind: Boolean get() = diff?.let { it < 0 && !kind.level(it) } == true
    val ahead: Boolean get() = diff?.let { it > 0 && !kind.level(it) } == true
}

/** X13's basis: steady walking over the last 8 weeks and the circuits logged in them. */
data class PlanBasis(
    val walkMin: Int, val walkSteps: Int, val walkHr: Int, val walkActive: Int, val walkZone: Int, val circuits: List<CircuitMins>,
) {
    /** Your usual pace: steps a minute in steady walking (null under [CatchMath.WALK_MIN] minutes of it). */
    val pace: Double? get() = if (walkMin >= CatchMath.WALK_MIN) walkSteps.toDouble() / walkMin else null

    /** What one minute of your steady walking gives of [k] (null = not known from your history). */
    fun perWalkMinute(k: CatchKind): Double? = when (k) {
        CatchKind.STEPS -> pace
        CatchKind.ACTIVE -> if (walkHr >= CatchMath.WALK_MIN) walkActive.toDouble() / walkHr else null
        CatchKind.ZONE -> if (walkHr >= CatchMath.WALK_MIN) walkZone.toDouble() / walkHr else null
        else -> null
    }

    /** The median a circuit gives of [k] over the circuits with a value (null under [CatchMath.MIN_CIRCUITS]). */
    fun perCircuit(k: CatchKind): Double? {
        val v = circuits.mapNotNull { c ->
            when (k) {
                CatchKind.STEPS -> c.steps.toDouble()
                CatchKind.ACTIVE -> c.active?.toDouble()
                CatchKind.ZONE -> c.zone?.toDouble()
                else -> null
            }
        }
        return if (v.size < CatchMath.MIN_CIRCUITS) null else Stats.median(v)
    }

    /** A circuit's usual length in minutes (median). */
    val circuitMinutes: Double? get() = if (circuits.size < CatchMath.MIN_CIRCUITS) null else Stats.median(circuits.map { it.minutes.toDouble() })
}

/** X13: the smallest move that closes [gap] of [kind]: a walk of [walk] minutes or [circuits] circuits; [pick] = the shorter. */
data class CatchPlan(
    val kind: CatchKind, val gap: Double, val walk: Int?, val circuits: Int?, val circuitMin: Int?, val pick: Move?, val why: String?,
) {
    enum class Move { WALK, CIRCUITS }
}

/** X15: one day of this week: its value (today: so far), its usual, and its W2 tag. */
data class WeekDay(val date: LocalDate, val value: Double?, val usual: UsualOf?, val today: Boolean, val past: Boolean, val tag: String?)

/**
 * X15: this week (Monday first, the app's weeks) against the usual week = the sum of each weekday's usual. [soFar] = the
 * finished days and today so far; [usualSoFar] = the finished days' usuals and today's usual by now; [left] = the days not
 * finished (today counts); [more] = what is left of the usual week; [perDay] = [more] over [left]. [thin] = weekdays whose
 * usual is too thin (then there is no usual week).
 */
data class WeekCatch(
    val kind: CatchKind, val monday: LocalDate, val days: List<WeekDay>, val soFar: Double, val usualWeek: Double?, val usualSoFar: Double?,
    val left: Int, val more: Double?, val perDay: Double?, val thin: List<LocalDate>,
) {
    /** Round 7 P-114: the finished days' usuals, as their rows show them (the first part of [usualSoFar]). */
    val usualPast: Double? get() = usualSoFar?.let { days.filter { it.past }.sumOf { d -> kind.shown(d.usual!!.median) } }
    val diff: Double? get() = usualSoFar?.let { soFar - it }
}

/**
 * X16: the run of days at or above that day's usual, for one number, over the last [CatchMath.STREAK_DAYS] days. [current]
 * includes today once today already reached its usual whole day ([todayIn]). Tagged days and days whose usual is too thin
 * freeze the run ([frozenTag], [frozenThin]: inside the current run); a day with no value or under its usual ends it.
 */
data class Streak(
    val kind: CatchKind, val current: Int, val best: Int, val bestEnd: LocalDate?, val todayIn: Boolean,
    val frozenTag: Int, val frozenThin: Int, val judged: Int,
)

object CatchMath {
    /** A day counts in a usual when the band was worn this many minutes (8 h, as the views' active minutes). */
    const val WORN = 480
    /** X13: steady walking needed for a usual pace (minutes over the 8 weeks). */
    const val WALK_MIN = 30
    /** X13: circuits needed for a circuit's usual. */
    const val MIN_CIRCUITS = 2
    /** The days X13's basis looks back over (8 weeks). */
    const val LOOK = 56
    /** X16 looks back this many days. */
    const val STREAK_DAYS = 90
    /** The Today pace card waits until the usual day has this share of its steps (before it, there is nothing to say). */
    const val CARD_FROM = 0.05

    // ------------------------------------------------------------ minutes

    /** F33's credit of one minute: 1 at 40-59 % of the heart rate reserve, 2 at 60 % or more (Activity's active minutes). */
    fun activeCredit(bpm: Int, z: Zones): Int = ActiveRule.points(bpm, z) // 6.0 C-59: the one rule

    /** 1 for a minute in heart zone 2 or above (the 3.0 zones, or the 4.11 threshold zones when set). */
    fun zoneMinute(bpm: Int, z: Zones): Int = if (bpm > 0 && z.zoneOf(bpm) >= 2) 1 else 0

    /** The running totals of a past day's steps, active credit and zone 2+ minutes; null when worn under [WORN] minutes. */
    fun curves(m: Minutes, z: Zones?): Map<CatchKind, IntArray>? {
        if (m.worn() < WORN) return null
        val out = HashMap<CatchKind, IntArray>()
        out[CatchKind.STEPS] = Usual8.cum(m.steps)
        if (z != null) {
            out[CatchKind.ACTIVE] = Usual8.cum(IntArray(m.size) { activeCredit(m.hr[it], z) })
            out[CatchKind.ZONE] = Usual8.cum(IntArray(m.size) { zoneMinute(m.hr[it], z) })
        }
        return out
    }

    /** One past day's minute numbers ([DayMins]); [circuits] = each finished circuit's start and end (epoch ms). */
    fun dayMins(m: Minutes, z: Zones?, dayStart: Long, circuits: List<Pair<Long, Long>> = emptyList()): DayMins {
        val n = m.size
        val worn = m.worn()
        var walkMin = 0; var walkSteps = 0; var walkHr = 0; var walkActive = 0; var walkZone = 0
        var i = 0
        while (i < n) {
            if (m.steps[i] !in DayMath.WALK_MIN_SPM..DayMath.WALK_MAX_SPM) { i++; continue }
            var j = i
            while (j < n && m.steps[j] in DayMath.WALK_MIN_SPM..DayMath.WALK_MAX_SPM) j++
            if (j - i >= DayMath.WALK_RUN_MIN) for (k in i until j) {
                walkMin++
                walkSteps += m.steps[k]
                if (m.hr[k] > 0) {
                    walkHr++
                    if (z != null) { walkActive += activeCredit(m.hr[k], z); walkZone += zoneMinute(m.hr[k], z) }
                }
            }
            i = j
        }
        val enough = z != null && worn >= WORN
        val active = if (enough) (0 until n).sumOf { activeCredit(m.hr[it], z!!) } else null
        val zone = if (enough) (0 until n).sumOf { zoneMinute(m.hr[it], z!!) } else null
        val circ = circuits.mapNotNull { (s, e) ->
            val a = ((s - dayStart) / 60_000L).toInt().coerceIn(0, n)
            val b = ceil((e - dayStart) / 60_000.0).toInt().coerceIn(0, n)
            if (b <= a) return@mapNotNull null
            val hr = (a until b).any { m.hr[it] > 0 }
            CircuitMins(
                s, b - a, (a until b).sumOf { m.steps[it] },
                if (z != null && hr) (a until b).sumOf { activeCredit(m.hr[it], z) } else null,
                if (z != null && hr) (a until b).sumOf { zoneMinute(m.hr[it], z) } else null,
            )
        }
        return DayMins(m.date, worn, m.steps.sum(), active, zone, walkMin, walkSteps, walkHr, walkActive, walkZone, circ)
    }

    // ------------------------------------------------------------ day values

    /**
     * Each day's value of [k]: the day lines for steps, distance (km), band calories and climb (m); the minute numbers for
     * active and zone 2+ minutes. [forUsual]: only the days worn [WORN] minutes or more (a day line with no minute detail
     * counts), the days a usual is made of. Round 7 C-157: a day's steps are its steps as MOVE and WEEK count them
     * ([DayRec.stepsAll]: the kept band + phone total where it is higher; [stepsOf] adds the 14-day merge and the phone-only
     * days), for the week's days and the usual week alike.
     */
    fun values(k: CatchKind, days: List<DayRec>, mins: Map<LocalDate, DayMins>, forUsual: Boolean): Map<LocalDate, Double> {
        val out = HashMap<LocalDate, Double>()
        when (k) {
            CatchKind.ACTIVE, CatchKind.ZONE -> for ((d, m) in mins) (if (k == CatchKind.ACTIVE) m.active else m.zone)?.let { out[d] = it.toDouble() }
            else -> for (r in days) {
                if (forUsual && (r.wear ?: WORN) < WORN) continue
                val v = when (k) {
                    CatchKind.STEPS -> r.stepsAll?.toDouble()
                    CatchKind.DIST -> r.distM?.div(1000)
                    CatchKind.KCAL -> r.kcal
                    CatchKind.CLIMB -> r.climbM
                    else -> null
                } ?: continue
                if (!v.isNaN()) out[r.date] = v
            }
        }
        return out
    }

    /** The newest day before [today] with a value of [k] in the day lines (for "last on ..."). */
    fun lastDay(k: CatchKind, days: List<DayRec>, today: LocalDate): LocalDate? =
        values(k, days, emptyMap(), false).keys.filter { it.isBefore(today) }.maxOrNull()

    // ------------------------------------------------------------ X11 / X12

    /** The six pace rows of today, in [CatchKind] order. */
    fun pace(i: CatchIn): List<PaceRow> = CatchKind.entries.map { k -> if (k.curve) curveRow(k, i) else totalRow(k, i) }

    /** Today's running total every [Usual8.STEP] minutes up to [at] (and the point at [at]). */
    private fun line(cum: IntArray, at: Int, end: Pair<Int, Double>? = null): List<Pair<Int, Double>> {
        val out = ArrayList<Pair<Int, Double>>()
        var m = 0
        while (m < at) { out += m to Usual8.by(cum, m); m += Usual8.STEP }
        out += end ?: (at to Usual8.by(cum, at))
        return out
    }

    private fun curveRow(k: CatchKind, i: CatchIn): PaceRow {
        val t = i.today
        val cums = i.curves[k].orEmpty()
        val curve = Usual8.curve(cums, t.date, i.skip, minutes = i.dayMinutes)
        val dayU = curve?.let { c -> UsualOf(c.med.last(), c.lo.last(), c.hi.last(), c.weeks, c.days) }
        if (k != CatchKind.STEPS && i.zones == null) return PaceRow(k, null, null, null, dayU, why = "Needs your age and a resting heart rate for heart zones", curve = curve)
        var phone: Int? = null
        val now: Double
        val at: Int
        val ln: List<Pair<Int, Double>>
        if (k == CatchKind.STEPS) {
            val st = t.steps
            if (st == null && t.bandSteps == null && t.phoneSteps == null) return PaceRow(k, null, null, null, dayU, why = "No steps synced today yet", curve = curve)
            val to = (t.stepsTo ?: st?.let { a -> a.indexOfLast { it > 0 } + 1 } ?: 0).coerceIn(0, t.nowMin.coerceAtLeast(0))
            val cum = st?.let { Usual8.cum(it, to) } ?: IntArray(0)
            val band = t.bandSteps?.toDouble() ?: Usual8.by(cum, to)
            // critic C-2: the race is the band's steps only (the usual curve is built from band-only days, and README
            // 3.0: phone steps are labelled phone, never added to the band's totals); the phone's count since the band's
            // last sync rides along as its own labelled number
            phone = t.phoneSteps
            at = to
            now = band
            ln = line(cum, to, to to band)
        } else {
            val z = i.zones!!
            val hr = t.bpm
            val to = hr?.let { a -> a.indexOfLast { it > 0 } + 1 } ?: 0
            if (hr == null || to == 0) return PaceRow(k, null, null, null, dayU, why = "No heart readings from your band today yet", curve = curve)
            val per = IntArray(hr.size) { if (k == CatchKind.ACTIVE) activeCredit(hr[it], z) else zoneMinute(hr[it], z) }
            val cum = Usual8.cum(per, to)
            at = to
            now = Usual8.by(cum, to)
            ln = line(cum, to)
        }
        val u = Usual8.atMinute(cums, t.date, at, i.skip)
        val why = when {
            u == null -> "No ${Usual8.weekdays(t.date)} in the last ${Usual8.WEEKS} weeks with the band worn ${WORN / 60} hours or more"
            u.thin -> Usual8.thinWords(u.weeks, t.date)
            else -> null
        }
        return PaceRow(k, now, at, u, dayU, why = why, curve = curve, line = ln, phone = phone)
    }

    private fun totalRow(k: CatchKind, i: CatchIn): PaceRow {
        val t = i.today
        val dayU = Usual8.of(values(k, i.days, i.mins, true), i.dayToday, i.skip)
        val (now, at) = when (k) {
            CatchKind.KCAL -> t.kcal?.takeIf { it.date == t.date && it.covered > 0 }?.let { it.total to it.upTo } ?: (null to null)
            CatchKind.DIST -> t.distKm to t.distTo
            else -> t.climbM to t.climbTo
        }
        if (now == null || at == null) {
            val last = lastDay(k, i.days, i.dayToday)
            return PaceRow(k, null, null, null, dayU, why = "No ${k.lower} synced today" + (last?.let { "; last on ${Fmt.date(it, i.dayToday)}" } ?: ""))
        }
        if (dayU == null) return PaceRow(k, now, at, null, null, why = "No ${Usual8.weekdays(i.dayToday)} in the last ${Usual8.WEEKS} weeks with ${k.lower}")
        if (dayU.thin) return PaceRow(k, now, at, null, dayU, why = Usual8.thinWords(dayU.weeks, i.dayToday))
        val share: Double
        val from: String
        val n: Int
        if (k == CatchKind.KCAL) {
            val us = PriceGapMath.usualShare(i.burns, t.date, at)
            if (us == null) {
                val have = i.burns.count { it.date.isBefore(t.date) && it.full }
                return PaceRow(k, now, at, null, dayU, why = "The share of your calories by this hour needs ${PriceGapMath.MIN_DAYS} full days of the band's calories by the hour; it has ${minOf(have, PriceGapMath.MIN_DAYS - 1)}")
            }
            share = us.first; n = us.second; from = "your band's calories by the hour, the middle of your newest $n full days"
        } else {
            val su = Usual8.shareAt(i.curves[CatchKind.STEPS].orEmpty(), t.date, at, i.skip)
            if (su == null || su.thin) return PaceRow(k, now, at, null, dayU, why = "The share of the day by this hour comes from your steps curve: " + Usual8.thinWords(su?.weeks ?: 0, t.date).replaceFirstChar { it.lowercase() })
            share = su.median; n = su.weeks; from = "your steps curve, the middle of $n ${Usual8.weekdays(t.date)}"
        }
        val u = UsualOf(dayU.median * share, dayU.lo * share, dayU.hi * share, dayU.weeks, dayU.days)
        return PaceRow(k, now, at, u, dayU, share, from, n)
    }

    /** X11: "Ghost 600 steps ahead at 14:00", "You are 600 ahead at 14:00", "Even with the ghost at 14:00" (null = no race). */
    fun raceLine(r: PaceRow): String? {
        val d = r.diff ?: return null
        val at = Fmt.clock(r.at ?: return null)
        return when {
            r.behind -> "Ghost ${Fmt.count(-d)} steps ahead at $at"
            r.ahead -> "You are ${Fmt.count(d)} ahead at $at"
            else -> "Even with the ghost at $at"
        }
    }

    /** X12: "Ahead by 600 steps" / "Behind by 12 min" / "On par with your usual". */
    fun byWords(r: PaceRow): String? {
        val d = r.diff ?: return null
        return when {
            r.ahead -> "Ahead by ${r.kind.fmt(d)}"
            r.behind -> "Behind by ${r.kind.fmt(-d)}"
            else -> "On par with your usual"
        }
    }

    /** Ahead / Behind / On par, and its tone: outside the normal spread good or watch, inside it neutral (the word says which side). */
    fun status(r: PaceRow): Pair<Tone, String>? {
        val u = r.usual ?: return null
        val now = r.now ?: return null
        if (!r.ok) return null
        val word = if (r.ahead) "Ahead" else if (r.behind) "Behind" else "On par"
        val tone = when {
            now > u.hi && r.ahead -> Tone.GOOD
            now < u.lo && r.behind -> Tone.WATCH
            else -> Tone.NEUTRAL
        }
        return tone to word
    }

    /** "inside your normal spread (6,100–7,800)" / "above" / "below". */
    fun spreadWords(r: PaceRow): String? {
        val u = r.usual ?: return null
        val now = r.now ?: return null
        if (u.hi <= 0.0) return if (now > 0.0) "above it" else "level with it"
        val band = if (r.kind == CatchKind.DIST) Fmt.range(u.lo, u.hi, 1) else Fmt.range(u.lo, u.hi)
        return when {
            now > u.hi -> "above your normal spread ($band)"
            now < u.lo -> "below your normal spread ($band)"
            else -> "inside your normal spread ($band)"
        }
    }

    // ------------------------------------------------------------ X13

    /** X13's basis: the [LOOK] days before [today] (tagged days left out). */
    fun basis(mins: Map<LocalDate, DayMins>, today: LocalDate, skip: Set<LocalDate>): PlanBasis {
        val use = mins.values.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(LOOK.toLong())) && it.date !in skip }
        return PlanBasis(use.sumOf { it.walkMin }, use.sumOf { it.walkSteps }, use.sumOf { it.walkHr }, use.sumOf { it.walkActive },
            use.sumOf { it.walkZone }, use.flatMap { it.circuits }.sortedBy { it.start })
    }

    /** X13 for one row: nothing unless the row is behind; else the walk and the circuits that close the gap, the shorter picked. */
    fun plan(r: PaceRow, b: PlanBasis): CatchPlan? {
        if (!r.behind || r.kind !in setOf(CatchKind.STEPS, CatchKind.ACTIVE, CatchKind.ZONE)) return null
        val gap = -(r.diff ?: return null)
        val pw = b.perWalkMinute(r.kind)
        val walk = pw?.takeIf { it > 0 }?.let { ceil(gap / it - 1e-9).toInt().coerceAtLeast(1) }
        val pc = b.perCircuit(r.kind)
        val circuits = pc?.takeIf { it > 0 }?.let { ceil(gap / it - 1e-9).toInt().coerceAtLeast(1) }
        val cMin = b.circuitMinutes?.let { ceil(it - 1e-9).toInt().coerceAtLeast(1) }
        val pick = when {
            walk != null && circuits != null && cMin != null -> if (circuits * cMin < walk) CatchPlan.Move.CIRCUITS else CatchPlan.Move.WALK
            walk != null -> CatchPlan.Move.WALK
            circuits != null -> CatchPlan.Move.CIRCUITS
            else -> null
        }
        val why = if (pick != null) null else {
            val w = when {
                pw == null && r.kind == CatchKind.STEPS -> "under $WALK_MIN minutes of steady walking in the last 8 weeks"
                pw == null -> "too few minutes of steady walking with a heart reading in the last 8 weeks"
                else -> "your steady walks do not reach ${r.kind.lower}"
            }
            val c = if (b.circuits.size < MIN_CIRCUITS) "${b.circuits.size} circuit${if (b.circuits.size == 1) "" else "s"} logged (needs $MIN_CIRCUITS)" else "your circuits give no ${r.kind.lower}"
            "Nothing in your history closes it yet: $w, and $c"
        }
        return CatchPlan(r.kind, gap, walk, circuits, cMin, pick, why)
    }

    /** "A walk of 14 minutes at your usual pace closes it" / "2 circuits close it (about 9 minutes each)". */
    fun planWords(p: CatchPlan): String = when (p.pick) {
        CatchPlan.Move.WALK -> "A walk of ${p.walk} minute${if (p.walk == 1) "" else "s"} at your usual pace closes it"
        CatchPlan.Move.CIRCUITS -> if (p.circuits == 1) "1 circuit closes it (about ${p.circuitMin} minutes)" else "${p.circuits} circuits close it (about ${p.circuitMin} minutes each)"
        null -> p.why ?: "Nothing in your history closes it yet"
    }

    // ------------------------------------------------------------ X15

    fun monday(d: LocalDate): LocalDate = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /**
     * X15 for [k]: [values] = each day's own value, [usualValues] = the days a usual is made of, [todayValue] = today so far,
     * [todayUsualByNow] = today's usual by now (X12). The usual week = the sum of each weekday's usual median (every one of
     * them 3 weeks or more, else [WeekCatch.thin] names the weekdays and there is no usual week).
     */
    fun week(
        k: CatchKind, values: Map<LocalDate, Double>, usualValues: Map<LocalDate, Double>, today: LocalDate, todayValue: Double?,
        todayUsualByNow: Double?, skip: Set<LocalDate> = emptySet(), tags: Map<LocalDate, String> = emptyMap(),
    ): WeekCatch {
        val mon = monday(today)
        val days = (0L..6L).map { mon.plusDays(it) }.map { d ->
            val v = if (d == today) todayValue else if (d.isBefore(today)) values[d] else null
            WeekDay(d, v, Usual8.of(usualValues, d, skip), d == today, d.isBefore(today), tags[d])
        }
        val thin = days.filter { it.usual == null || it.usual.thin }.map { it.date }
        // round 7 P-114: every sum is its rows as shown added up (each usual and value rounded as on screen), so "of your
        // usual 85,815" is the seven rows' usuals and "By now in a usual week" the finished days' plus today's by now
        val usualWeek = if (thin.isEmpty()) days.sumOf { k.shown(it.usual!!.median) } else null
        val soFar = days.filter { it.past || it.today }.sumOf { it.value?.let(k::shown) ?: 0.0 }
        val usualSoFar = if (thin.isEmpty() && todayUsualByNow != null) days.filter { it.past }.sumOf { k.shown(it.usual!!.median) } + k.shown(todayUsualByNow) else null
        val left = days.count { !it.past }
        val more = usualWeek?.let { it - soFar }
        val perDay = more?.takeIf { it > 0 && left > 0 }?.let { it / left }
        return WeekCatch(k, mon, days, soFar, usualWeek, usualSoFar, left, more, perDay, thin)
    }

    /** "Each day left needs 8,300 steps (today and 2 more)" / "Today needs 4,100 more steps" / "Your usual week is reached: 2,100 over". */
    fun weekWords(w: WeekCatch): String? {
        val more = w.more ?: return null
        if ((w.usualWeek ?: 0.0) <= 0.0) return null // a usual week of none: nothing to reach or catch up
        val k = w.kind
        return when {
            more <= 0 -> "Your usual week is reached: ${k.fmt(-more)} over"
            w.left <= 1 -> "Today needs ${k.num(more)} more ${k.unit} to finish at your usual week"
            else -> "Each day left needs ${k.fmt(w.perDay ?: 0.0)} (today and ${w.left - 1} more)"
        }
    }

    // ------------------------------------------------------------ X16

    /**
     * X16 for [k] over the [window] days before [today], then today once it already reached its usual whole day. A day counts
     * on par at or above its own usual median ([Usual8.of] over [usualValues]); tagged days ([skip]) and days with a thin, zero or
     * no usual freeze the run (a usual of zero is met by any day, so it proves nothing); a day with no value or under its usual ends it.
     */
    fun streak(
        k: CatchKind, values: Map<LocalDate, Double>, usualValues: Map<LocalDate, Double>, today: LocalDate, todayValue: Double?,
        skip: Set<LocalDate> = emptySet(), window: Int = STREAK_DAYS,
    ): Streak {
        var run = 0
        var best = 0
        var bestEnd: LocalDate? = null
        var fTag = 0
        var fThin = 0
        var judged = 0
        var d = today.minusDays(window.toLong())
        while (d.isBefore(today)) {
            val u = Usual8.of(usualValues, d, skip)
            when {
                d in skip -> if (run > 0) fTag++
                u == null || u.thin || u.median <= 0.0 -> if (run > 0) fThin++
                else -> {
                    judged++
                    val v = values[d]
                    if (v != null && v >= u.median) {
                        run++
                        if (run > best) { best = run; bestEnd = d }
                    } else { run = 0; fTag = 0; fThin = 0 }
                }
            }
            d = d.plusDays(1)
        }
        val ut = Usual8.of(usualValues, today, skip)
        val todayIn = today !in skip && todayValue != null && ut != null && !ut.thin && ut.median > 0.0 && todayValue >= ut.median
        if (todayIn) {
            run++
            if (run > best) { best = run; bestEnd = today }
        }
        return Streak(k, run, best, bestEnd, todayIn, fTag, fThin, judged)
    }

    // ------------------------------------------------------------ everything

    /** Every X11-X16 number for [i] (the part's state; the screens draw it). */
    fun work(i: CatchIn): CatchUi {
        val rows = pace(i)
        val basis = basis(i.mins, i.today.date, i.skip)
        val plans = rows.mapNotNull { plan(it, basis) }
        val byKind = rows.associateBy { it.kind }
        // round 7 C-157: the week and streak totals count today's steps as MOVE shows them (the race keeps the band's)
        fun todayOf(k: CatchKind): Double? = if (k == CatchKind.STEPS) i.stepsToday ?: byKind.getValue(k).now else byKind.getValue(k).now
        val weeks = listOf(CatchKind.STEPS, CatchKind.ACTIVE).map { k ->
            val r = byKind.getValue(k)
            val byNow = if (k == CatchKind.STEPS && i.stepsToday != null) stepsByNow(i, r) else r.usual?.takeIf { r.ok }?.median
            week(k, values(k, i.days, i.mins, false), values(k, i.days, i.mins, true), i.dayToday, todayOf(k), byNow, i.skip, i.tags)
        }
        val streaks = CatchKind.entries.map { k ->
            streak(k, values(k, i.days, i.mins, false), values(k, i.days, i.mins, true), i.dayToday, todayOf(k), i.skip)
        }
        return CatchUi(true, i.today.date, i.now, rows, plans, basis, weeks, streaks)
    }

    /**
     * Round 7 C-157: today's usual steps by now for the week, on the same day totals as the usual week: the usual whole day
     * (the merged day totals of the same weekday) times the usual share of the day done by the minute today's count runs to
     * (now when this phone added steps after the band's sync, else the band's synced minute; the steps curve). Null when
     * either is under [Usual8.MIN_WEEKS] weeks.
     */
    private fun stepsByNow(i: CatchIn, r: PaceRow): Double? {
        val day = Usual8.of(values(CatchKind.STEPS, i.days, i.mins, true), i.dayToday, i.skip)?.takeIf { !it.thin } ?: return null
        val at = if ((i.stepsToday ?: 0.0) > (r.now ?: 0.0)) i.today.nowMin else r.at ?: i.today.nowMin
        val share = Usual8.shareAt(i.curves[CatchKind.STEPS].orEmpty(), i.today.date, at, i.skip)?.takeIf { !it.thin } ?: return null
        return day.median * share.median
    }

    /**
     * Round 7 C-157: the day lines with each day's steps as MOVE and WEEK count them (RlWeekVs.merged: the kept band + phone
     * total, then the 14-day merge where it is higher, a phone-only day included) and today's steps as MOVE shows them
     * (GoalDays' rule: StepsNow, never a past day on view, and never under the day's merged line).
     */
    fun stepsOf(s: UiState, year: List<DayRec>, today: LocalDate, zone: java.time.ZoneId): Pair<List<DayRec>, Double?> {
        val live = if (s.hist.past != null) s.copy(hist = s.hist.copy(past = null)) else s
        val days = RlWeekVs.merged(year, live.phoneDays)
        val kept = days.firstOrNull { it.date == today }?.stepsAll
        val now = StepsNow.steps(live, today, zone)?.toInt()
        val t = if (now == null) kept else maxOf(kept ?: 0, now)
        return days to t?.toDouble()
    }
}

// ---------------------------------------------------------------- X14 the catch-up nudge (the rules; posting in CatchAndroid.kt)

object CatchNudge {
    const val ON = "x14.on"
    const val NUMS = "x14.nums"
    const val MARGIN = "x14.margin"
    const val AT = "x14.at"
    /** "1" = the band buzzes too (only while the L2 band buzz is on). */
    const val BAND = "x14.band"

    val MARGINS: List<Int> = listOf(10, 20, 30)
    const val DEF_MARGIN = 20
    val TIMES: List<Int> = listOf(11 * 60, 13 * 60, 15 * 60, 17 * 60, 19 * 60)
    const val DEF_AT = 15 * 60
    /** The numbers a nudge can watch (minute curves and synced day totals alike). */
    val KINDS: List<CatchKind> = CatchKind.entries
    /** A late check (the app started after the time) still runs this long after it. */
    const val LATE_MIN = 120

    /** The numbers picked ("steps,active"; missing = steps). */
    fun picked(pref: String?): Set<CatchKind> =
        pref?.split(',')?.mapNotNull { CatchKind.of(it.trim()) }?.toSet()?.takeIf { it.isNotEmpty() } ?: setOf(CatchKind.STEPS)

    fun pickedText(set: Set<CatchKind>): String? = set.takeIf { it.isNotEmpty() }?.let { s -> CatchKind.entries.filter { it in s }.joinToString(",") { it.key } }

    /** [set] with [k] switched (never empty: the last one stays). */
    fun toggle(set: Set<CatchKind>, k: CatchKind): Set<CatchKind> = if (k in set) (set - k).ifEmpty { set } else set + k

    fun margin(pref: String?): Int = pref?.toIntOrNull()?.takeIf { it in MARGINS } ?: DEF_MARGIN
    fun at(pref: String?): Int = pref?.toIntOrNull()?.takeIf { it in TIMES } ?: DEF_AT

    /** Quiet hours (the still alert's off hours, Move reminder): true = [minOfDay] is inside them. */
    fun quiet(minOfDay: Int, from: Int, to: Int): Boolean = StillMath.offHours(minOfDay, from, to)

    /**
     * The rows to nudge about: picked, a usual of 3 weeks or more, and today under its usual by now by more than [marginPct]
     * percent of that usual; at most once a day per number ([sentToday] = the keys already nudged today).
     */
    fun behind(rows: List<PaceRow>, picked: Set<CatchKind>, marginPct: Int, sentToday: Set<String>): List<PaceRow> = rows.filter { r ->
        val u = r.usual
        val now = r.now
        r.kind in picked && r.kind.key !in sentToday && r.ok && u != null && now != null && u.median > 0 && now < u.median * (1 - marginPct / 100.0)
    }

    /** The notification: "Behind your usual Sunday" and one line a number, the catch-up plan after it. */
    fun text(rows: List<PaceRow>, plans: List<CatchPlan>, day: LocalDate): Pair<String, String> {
        val title = "Behind your usual ${day.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK)}"
        val lines = rows.map { r ->
            val u = r.usual!!
            val p = plans.firstOrNull { it.kind == r.kind }?.takeIf { it.pick != null }
            "${r.kind.title}: ${r.kind.fmt(r.now!!)} against your usual ${r.kind.num(u.median)} by ${Fmt.clock(r.at ?: 0)}" +
                (p?.let { ". " + CatchMath.planWords(it) } ?: "") + "."
        }
        return title to lines.joinToString(" ")
    }

    /** The sent log: "2026-12-06,steps" lines; only the last 14 days are kept. */
    fun parseSent(text: String): Map<LocalDate, Set<String>> {
        val out = HashMap<LocalDate, MutableSet<String>>()
        for (l in text.lineSequence()) {
            val p = l.trim().split(',')
            if (p.size < 2) continue
            val d = try { LocalDate.parse(p[0]) } catch (_: Exception) { continue }
            if (CatchKind.of(p[1]) == null) continue
            out.getOrPut(d) { HashSet() } += p[1]
        }
        return out
    }

    fun sentText(m: Map<LocalDate, Set<String>>, today: LocalDate): String =
        m.filterKeys { !it.isBefore(today.minusDays(14)) }.toSortedMap().entries.joinToString("") { (d, ks) -> ks.sorted().joinToString("") { "$d,$it\n" } }
}

// ---------------------------------------------------------------- the part's state

/**
 * What this part draws (OutUi.catchUp), worked out once a minute at most while the app ticks: [day] = the calendar day it
 * is for (a card from another day draws nothing), [at] = when. [last] = X14's last check in words.
 */
data class CatchUi(
    val ready: Boolean = false,
    val day: LocalDate? = null,
    val at: Long = 0L,
    val rows: List<PaceRow> = emptyList(),
    val plans: List<CatchPlan> = emptyList(),
    val basis: PlanBasis? = null,
    val weeks: List<WeekCatch> = emptyList(),
    val streaks: List<Streak> = emptyList(),
    val last: String? = null,
) {
    fun row(k: CatchKind): PaceRow? = rows.firstOrNull { it.kind == k }
    fun plan(k: CatchKind): CatchPlan? = plans.firstOrNull { it.kind == k }
    fun week(k: CatchKind): WeekCatch? = weeks.firstOrNull { it.kind == k }
}

sealed interface CatchCmd {
    /** Delete all data removed filesDir/catch: drop the live state. */
    data object Cleared : CatchCmd
}

object CatchText {
    const val PRIVACY = "Catching up with your usual (4.14b: race your usual day, pace lines, the catch-up plan and nudge, week " +
        "catch-up, on-par streaks) is worked out on this phone from the band's minutes and day lines Air Live already keeps, this " +
        "phone's steps Air Live already keeps (the week and streak totals count them as MOVE does), the circuits you logged and today's band calories read for Close today's gap; it adds no new readings and keeps no copy of " +
        "them. One small file in the app's private storage (filesDir/catch) keeps which numbers the catch-up nudge already " +
        "nudged about, for 14 days, and the words of its last check; it goes with Delete all history. The nudge's switches are kept " +
        "with the app's other settings. Nothing of it leaves the phone."

    const val PACE_CARD = "Pace against your usual"
    const val WEEK_CARD = "Week catch-up"
    const val STREAK_CARD = "On-par streaks"

    val CARDS: Map<String, Src> = mapOf(PACE_CARD to Src.WORKED, WEEK_CARD to Src.WORKED, STREAK_CARD to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf(
        PACE_CARD to "two running totals at the same clock minute and the gap between them; the race and its days are on the card",
        WEEK_CARD to "a sum of the week's days against a sum of your usual weekdays; each day's pair is on its screen",
        STREAK_CARD to "a count of days in a row; each number's run and best run are on its screen",
    )
    val FEATURES: Map<String, String> = mapOf(
        "Today against your usual day by this time" to "a comparison view (each number's line says its days and where it comes from)",
        "A nudge when you fall behind your usual" to "a reminder setting",
    )
    val NUMS: List<Num> = listOf(
        Num("paceRace", Src.WORKED, listOf("How far your steps are ahead of or behind your usual"),
            "Not a target set for you: the middle of your own same weekdays by this clock time, nothing more.",
            "Synced steps reach the phone 10 to 40 minutes late, and a usual from few weeks or one odd week moves easily.",
            keys = listOf(RlCatch.RACE_HEAD), card = PACE_CARD), // round 8 P-127 (2)
        Num("catchPlan", Src.WORKED, listOf("The smallest move that closes"),
            "Not advice for your health: your own past walking pace and circuits, scaled to today's gap.",
            "It assumes today's walk goes like your past steady walks; a hill, a slower day or another circuit changes it.",
            keys = listOf("Catch-up plan")),
        Num("weekCatch", Src.WORKED, listOf("Your week so far against your usual week"),
            "Not a weekly goal: the sum of your own usual weekdays, nothing more.",
            "A usual from few weeks, or a week with sick or travel days, makes the usual week too high or too low.",
            keys = listOf("Week catch-up"), card = WEEK_CARD),
        Num("onPar", Src.WORKED, listOf("Days in a row at or above your usual"),
            "Not a ranking: a count of your own days that reached the middle of their own same weekdays.",
            "One day with no sync ends a run, and tagged days, thin days and days whose usual is zero freeze it, so a run can stand still for a while.",
            keys = listOf("On-par streaks"), card = STREAK_CARD),
    )
}

/** The part on the outside hub: refresh off the main thread, X14's alarm and late check (both in [CatchDroid]). */
object CatchPart : OutPart {
    override fun init(app: Context) = CatchDroid.init(app)
    override fun onSecond(now: Long, s: UiState) = CatchDroid.onSecond(now, s)
    override fun cmd(c: OutCmd) = CatchDroid.cmd(c)
    override fun alarm(app: Context, i: android.content.Intent): Boolean = CatchDroid.alarm(app, i)
    override fun open(app: Context, action: String?, data: Uri?): Boolean = CatchDroid.open(app, action)
}

