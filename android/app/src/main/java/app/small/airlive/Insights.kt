package app.small.airlive

import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Air Live 3.1 "Insights": everything here is worked out on the phone from what the app already reads (the band's
 * synced days in Health Connect and the app's own day history). Our own formulas, written out in the comments and on
 * screen; advice only, never a diagnosis. A number that has too few days behind it is not shown: the card says how
 * many days it still needs.
 */

/** The usual range of a reading: the middle half of the days given (25th to 75th percentile) and the median. */
data class Norm(val med: Double, val lo: Double, val hi: Double, val n: Int) {
    /** A spread from the middle half (as a normal spread would give it), never zero. */
    val sd: Double get() = max((hi - lo) / 1.349, abs(med) * 0.02 + 1e-6)
    fun z(v: Double) = (v - med) / sd
    fun pct(v: Double) = if (med == 0.0) 0.0 else (v - med) / abs(med) * 100
    fun inside(v: Double) = v in lo..hi
}

object Stats {
    fun pctl(sorted: List<Double>, p: Double): Double {
        if (sorted.size == 1) return sorted[0]
        val x = p * (sorted.size - 1)
        val i = floor(x).toInt().coerceIn(0, sorted.size - 1)
        val j = min(i + 1, sorted.size - 1)
        return sorted[i] + (sorted[j] - sorted[i]) * (x - i)
    }

    fun median(v: List<Double>): Double? = v.sorted().takeIf { it.isNotEmpty() }?.let { pctl(it, 0.5) }

    fun norm(values: List<Double>, minN: Int = 7): Norm? {
        if (values.size < minN) return null
        val s = values.sorted()
        return Norm(pctl(s, 0.5), pctl(s, 0.25), pctl(s, 0.75), s.size)
    }

    /** Least-squares slope of y on x. */
    fun slope(xs: List<Double>, ys: List<Double>): Double? {
        if (xs.size < 3 || xs.size != ys.size) return null
        val mx = xs.average()
        val my = ys.average()
        var sxx = 0.0
        var sxy = 0.0
        for (i in xs.indices) { sxx += (xs[i] - mx) * (xs[i] - mx); sxy += (xs[i] - mx) * (ys[i] - my) }
        return if (sxx < 1e-9) null else sxy / sxx
    }

    /** Fits y = mesor + amp * cos(2π(t - peak)/24) to (hour, value) points: mesor, amp, peak hour. */
    fun cosinor(points: List<Pair<Double, Double>>): Triple<Double, Double, Double>? {
        if (points.size < 12) return null
        val w = 2 * PI / 24
        val a = Array(3) { DoubleArray(4) }
        for ((t, y) in points) {
            val x = doubleArrayOf(1.0, cos(w * t), sin(w * t))
            for (i in 0..2) { for (j in 0..2) a[i][j] += x[i] * x[j]; a[i][3] += x[i] * y }
        }
        // Gaussian elimination with partial pivoting
        for (c in 0..2) {
            val p = (c..2).maxBy { abs(a[it][c]) }
            if (abs(a[p][c]) < 1e-9) return null
            val tmp = a[c]; a[c] = a[p]; a[p] = tmp
            for (r in 0..2) if (r != c) {
                val f = a[r][c] / a[c][c]
                for (k in c..3) a[r][k] -= f * a[c][k]
            }
        }
        val m = a[0][3] / a[0][0]
        val b1 = a[1][3] / a[1][1]
        val b2 = a[2][3] / a[2][2]
        val amp = sqrt(b1 * b1 + b2 * b2)
        var peak = atan2(b2, b1) / w
        if (peak < 0) peak += 24
        return Triple(m, amp, peak % 24)
    }
}

/** One part of a score: its points out of [max] and the line that explains it. */
data class Part(val name: String, val points: Int, val max: Int, val text: String)

data class Readiness(val score: Int, val label: String, val parts: List<Part>, val date: LocalDate, val nights: Int)
data class SleepScore(val score: Int, val parts: List<Part>, val date: LocalDate)
data class Debt(val owed: Int, val nights: Int, val early: Int, val series: List<Int>, val need: Int)
data class Rhythm(
    val bedSd: Int, val wakeSd: Int, val label: String, val shift: Int?, val type: String?, val nights: List<Pair<Int, Int>>,
    val bedMed: Int, val wakeMed: Int,
)
data class NightCurve(val start: Instant, val end: Instant, val pts: List<Int?>, val lowAt: Instant, val low: Int, val frac: Double, val dayAvg: Int?, val usualFrac: Double?)
data class OffDay(val date: LocalDate, val signs: List<String>)
data class BackNormal(val since: LocalDate, val days: Int, val back: Boolean, val lastDays: Int?)
data class BodyClock(val profile: List<Double?>, val peak: Double, val low: Double, val amp: Double, val mesor: Double, val shift: Int?, val days: Int)
data class WeekGrid(val steps: List<List<Double?>>, val hr: List<List<Double?>>, val topDay: Int, val topHour: Int, val dead: List<Int>, val days: Int)
data class Link(val factor: String, val outcome: String, val yes: Double, val no: Double, val nYes: Int, val nNo: Int, val unit: String)
data class Helps(val links: List<Link>, val nights: Int)
data class NightCost(val shortN: Int, val goodN: Int, val rest: Pair<Double, Double>?, val steps: Pair<Double, Double>?, val stress: Pair<Double, Double>?)
data class Forecast(val soFar: Int, val projected: Int, val goal: Int, val walkMin: Int, val actual: List<Int>, val proj: List<Int>, val days: Int)
data class Fitness(val vo2: Double?, val vo2Per30: Double?, val rest: Double?, val restPer30: Double?, val fitAge: Int?, val days: Int)
data class Load(val weeks: List<Int>, val acute: Int, val chronic: Int, val ratio: Double?, val label: String, val days: Int)
data class Strain(val today: Int, val usualByNow: Int?, val usualDay: Int?)
data class Records(
    val steps: Pair<LocalDate, Int>?, val sleep: Pair<LocalDate, Int>?, val rest: Pair<LocalDate, Double>?, val hrv: Pair<LocalDate, Double>?,
    val streak: Triple<LocalDate, LocalDate, Int>?, val current: Int, val days: Int,
)
data class Change(val name: String, val now: Double?, val before: Double?)
data class Story(val from: LocalDate, val to: LocalDate, val changes: List<Change>, val best: Pair<LocalDate, Int>?, val worst: Pair<LocalDate, Int>?, val tip: String, val fresh: Boolean)
data class Big(val monthKm: Double, val climbM: Double, val weekBeats: Long, val monthSteps: Long, val month: YearMonth)
data class Naps(val list: List<Sleep>, val after: Pair<Double, Double>?, val nNap: Int, val nNo: Int)
data class WorkoutIns(val w: Workout, val zoneMin: IntArray?, val drop2: Int?, val load: Int?)
data class Workouts(val items: List<WorkoutIns>, val sameKind: Map<String, List<Pair<LocalDate, Int>>>)
data class RecoverTime(val w: Workout, val hours: Double, val until: Instant, val reasons: List<String>)
data class Advice(val call: String, val reasons: List<String>)
data class HrvStatus(val avg7: Double, val nights: Int, val norm: Norm, val label: String, val rolling: List<DayPoint>)
data class WalkEff(val months: List<Triple<YearMonth, Double, Int>>, val change: Double?)
data class WearDay(val date: LocalDate, val minutes: Int, val gaps: List<IntRange>, val size: Int)
data class Active(val moderate: Int, val vigorous: Int, val perDay: List<Pair<LocalDate, Int>>) {
    val total: Int get() = moderate + 2 * vigorous
}
data class Race(val today: List<Int>, val yesterday: List<Int>, val best: List<Int>, val bestDate: LocalDate?, val ahead: Int?)
data class OnThisDay(val month: DayRec?, val year: DayRec?, val first: LocalDate?)
data class Outlier(val date: LocalDate, val value: Double, val pct: Int)
/** F17: a day as hourly heart rate and running steps by the hour. */
data class DayProfile(val hr: List<Double?>, val steps: List<Int>) {
    val total: Int get() = steps.lastOrNull() ?: 0
}
/** F24: days with food logged in the last 30, average in and out on them, and the weight trend per week. */
data class Balance(val days: Int, val kcalIn: Double?, val kcalOut: Double?, val weights: List<DayPoint>, val perWeek: Double?)

/** Everything the 3.1 cards show, worked out at once off the main thread. */
data class Ins(
    val today: LocalDate,
    val readiness: Readiness? = null,
    val baseNights: Int = 0,
    val sleepScore: SleepScore? = null,
    val debt: Debt? = null,
    val rhythm: Rhythm? = null,
    val night: NightCurve? = null,
    val offDay: OffDay? = null,
    val backNormal: BackNormal? = null,
    val stressToday: Int? = null,
    val stressBins: List<Int> = emptyList(),
    val stressUsual: Int? = null,
    val clock: BodyClock? = null,
    val week: WeekGrid? = null,
    val helps: Helps? = null,
    val cost: NightCost? = null,
    val forecast: Forecast? = null,
    val fitness: Fitness? = null,
    val load: Load? = null,
    val strain: Strain? = null,
    val records: Records? = null,
    val story: Story? = null,
    val big: Big? = null,
    val naps: Naps? = null,
    val workouts: Workouts? = null,
    val recover: RecoverTime? = null,
    val advice: Advice? = null,
    val hrvStatus: HrvStatus? = null,
    val stressScore: SleepScore? = null,
    val walk: WalkEff? = null,
    val wear: List<WearDay> = emptyList(),
    val active: Active? = null,
    val race: Race? = null,
    val onThisDay: OnThisDay? = null,
    val year: List<DayRec> = emptyList(),
    val profiles: Map<LocalDate, DayProfile> = emptyMap(),
    val balance: Balance? = null,
    val bands: Map<Kind, Norm> = emptyMap(),
    val outliers: Map<Kind, List<Outlier>> = emptyMap(),
    /** A12: the usual heart rate by weekday (0 = Monday) and hour, and by hour over all days. */
    val usual: List<List<Double?>> = emptyList(),
    val usualAll: List<Double?> = emptyList(),
    /** A15: heartbeats today (up to the newest synced minute) and since the app was installed. */
    val beatsToday: Long? = null,
    val beatsSince: Long? = null,
    val since: LocalDate? = null,
    val days: Int = 0,
)

/** The inputs: the app's day history (today included), recent days by the minute, and what the band and app know now. */
class InsIn(
    val days: List<DayRec>,
    val mins: Map<LocalDate, Minutes>,
    val now: Instant,
    val zone: ZoneId,
    val zones: Zones?,
    val need: Int = 480,
    val workouts: List<Workout> = emptyList(),
    val recoveries: List<RecoveryResult> = emptyList(),
    val trends: Map<Kind, List<DayPoint>> = emptyMap(),
    val todaySteps: Int? = null,
    val syncedTo: Instant? = null,
    val installed: LocalDate? = null,
    val goal: Int = 10_000,
    /** 3.2 E16: one-tap habit log (time, kind). */
    val habits: List<Pair<Long, String>> = emptyList(),
) {
    val today: LocalDate = now.atZone(zone).toLocalDate()
    val byDate: Map<LocalDate, DayRec> = days.associateBy { it.date }
    fun minuteOf(t: Instant): Int = Duration.between(today.atStartOfDay(zone).toInstant(), t).toMinutes().toInt()
}

object Insights {
    const val MIN_BASE = 7

    private fun within(d: LocalDate, from: LocalDate, to: LocalDate) = !d.isBefore(from) && !d.isAfter(to)

    // ------------------------------------------------------------ F1 readiness, F6 off day, F30 back to normal

    /**
     * F1, our own formula: HRV (30 %), resting heart rate (25 %), sleep against the need (25 %), skin temperature (10 %)
     * and breathing (10 %), each scored 70 at the wearer's own 30-day median: HRV 70 + 15 per spread above it, resting
     * heart rate 70 - 15 per spread above it, breathing 80 - 20 per spread above it, sleep 100 x asleep / need, skin
     * temperature 100 until 0.2 °C away from usual, then down to 0 at 1.2 °C. Missing parts are left out.
     */
    fun readiness(days: List<DayRec>, date: LocalDate, need: Int): Readiness? {
        val d = days.lastOrNull { !it.date.isAfter(date) && (it.hrv != null || it.rest != null) } ?: return null
        if (ChronoUnit.DAYS.between(d.date, date) > 1) return null
        val base = days.filter { it.date.isBefore(d.date) && !it.date.isBefore(d.date.minusDays(30)) }
        val hrvN = Stats.norm(base.mapNotNull { it.hrv })
        val restN = Stats.norm(base.mapNotNull { it.rest })
        if (hrvN == null && restN == null) return null
        val breathN = Stats.norm(base.mapNotNull { it.breath })
        val parts = ArrayList<Pair<Part, Int>>()
        fun clamp(v: Double) = v.coerceIn(0.0, 100.0).roundToInt()
        fun pct(n: Norm, v: Double) = n.pct(v).roundToInt().let { if (it >= 0) "$it % above" else "${-it} % below" }
        if (d.hrv != null && hrvN != null) {
            parts += Part("HRV", clamp(70 + 15 * hrvN.z(d.hrv).coerceIn(-4.0, 3.0)), 100, "${d.hrv.roundToInt()} ms, ${pct(hrvN, d.hrv)} your normal ${hrvN.med.roundToInt()}") to 30
        }
        if (d.rest != null && restN != null) {
            val diff = (d.rest - restN.med).roundToInt()
            parts += Part("RESTING HR", clamp(70 - 15 * restN.z(d.rest).coerceIn(-3.0, 4.0)), 100,
                "${d.rest.roundToInt()} bpm, " + (if (diff == 0) "same as your normal" else "${abs(diff)} ${if (diff > 0) "above" else "below"} your normal ${restN.med.roundToInt()}")) to 25
        }
        d.night?.let { n ->
            parts += Part("SLEEP", clamp(100.0 * n.asleep / need), 100, "${durHm(n.asleep)} asleep of the ${durHm(need)} you need") to 25
        }
        d.skin?.let { s ->
            val off = (abs(s) - 0.2).coerceAtLeast(0.0)
            parts += Part("SKIN TEMP", clamp(100 - off * 100), 100, String.format(java.util.Locale.US, "%+.1f °C against your usual", s)) to 10
        }
        if (d.breath != null && breathN != null) {
            parts += Part("BREATHING", clamp(80 - 20 * breathN.z(d.breath).coerceAtLeast(0.0)), 100,
                String.format(java.util.Locale.US, "%.1f a minute, normal %.1f", d.breath, breathN.med)) to 10
        }
        val w = parts.sumOf { it.second }
        val score = (parts.sumOf { it.first.points * it.second }.toDouble() / w).roundToInt()
        return Readiness(score, label(score), parts.map { it.first }, d.date, max(hrvN?.n ?: 0, restN?.n ?: 0))
    }

    fun label(score: Int) = when {
        score >= 75 -> "READY"
        score >= 55 -> "STEADY"
        else -> "TAKE IT EASY"
    }

    /** Nights behind the normal so far (the readiness waits for [MIN_BASE]). */
    fun baseNights(days: List<DayRec>, date: LocalDate) =
        days.count { it.date.isBefore(date) && !it.date.isBefore(date.minusDays(30)) && (it.hrv != null || it.rest != null) }

    /**
     * F6: resting heart rate one spread or more above normal while HRV is one spread or more below it, the same morning.
     * Skin temperature 0.5 °C or more over usual and breathing one spread above normal are added as further signs.
     */
    fun offDay(days: List<DayRec>, date: LocalDate): OffDay? {
        val d = days.firstOrNull { it.date == date } ?: return null
        val base = days.filter { it.date.isBefore(date) && !it.date.isBefore(date.minusDays(30)) }
        val restN = Stats.norm(base.mapNotNull { it.rest }) ?: return null
        val hrvN = Stats.norm(base.mapNotNull { it.hrv }) ?: return null
        val rest = d.rest ?: return null
        val hrv = d.hrv ?: return null
        if (restN.z(rest) < 1 || hrvN.z(hrv) > -1) return null
        val signs = mutableListOf(
            "resting heart rate +${(rest - restN.med).roundToInt()} bpm",
            "HRV −${(-hrvN.pct(hrv)).roundToInt()} %",
        )
        d.skin?.takeIf { it >= 0.5 }?.let { signs += String.format(java.util.Locale.US, "skin %+.1f °C", it) }
        val breathN = Stats.norm(base.mapNotNull { it.breath })
        if (d.breath != null && breathN != null && breathN.z(d.breath) >= 1) signs += String.format(java.util.Locale.US, "breathing %.1f a minute", d.breath)
        return OffDay(date, signs)
    }

    /** F30: from the newest off day, the days until resting heart rate and HRV are both back within one spread of normal. */
    fun backNormal(days: List<DayRec>, today: LocalDate): BackNormal? {
        val flagged = days.filter { !it.date.isAfter(today) }.map { it.date }.filter { offDay(days, it) != null }
        if (flagged.isEmpty()) return null
        fun episode(start: LocalDate): Pair<Int, Boolean> {
            val base = days.filter { it.date.isBefore(start) && !it.date.isBefore(start.minusDays(30)) }
            val restN = Stats.norm(base.mapNotNull { it.rest }) ?: return 0 to false
            val hrvN = Stats.norm(base.mapNotNull { it.hrv }) ?: return 0 to false
            var d = start.plusDays(1)
            while (!d.isAfter(today)) {
                val r = days.firstOrNull { it.date == d }
                if (r?.rest != null && r.hrv != null && restN.z(r.rest) < 1 && hrvN.z(r.hrv) > -1) {
                    return ChronoUnit.DAYS.between(start, d).toInt() to true
                }
                d = d.plusDays(1)
            }
            return ChronoUnit.DAYS.between(start, today).toInt() to false
        }
        // episodes start on a flagged day whose day before was not flagged
        val starts = flagged.filter { !flagged.contains(it.minusDays(1)) }
        val last = starts.last()
        val (n, back) = episode(last)
        val prev = starts.dropLast(1).lastOrNull()?.let { episode(it) }?.takeIf { it.second }?.first
        if (back && ChronoUnit.DAYS.between(last, today) > 14) return null
        return BackNormal(last, n, back, prev)
    }

    // ------------------------------------------------------------ F2-F5, F21: sleep

    /** Minutes from noon of the day a sleep started (23:30 = 690, 01:00 = 780). */
    fun bedMin(s: Sleep, zone: ZoneId): Int {
        val z = s.start.atZone(zone)
        val m = z.hour * 60 + z.minute
        return if (z.hour >= 12) m - 720 else m + 720
    }

    /**
     * F2, our own score: length against the need (40 points), deep and REM share against 40 % (20), time awake, losing
     * a point a minute after the first 15 of 60 (15), bedtime against the median of the 14 nights before (15, none off by
     * two hours) and the night's heart rate dip below the day (10, full at 15 %).
     */
    fun sleepScore(n: Sleep, date: LocalDate, need: Int, prevBeds: List<Int>, dip: Double?, zone: ZoneId): SleepScore {
        val parts = ArrayList<Part>()
        parts += Part("LENGTH", (40.0 * min(1.0, n.asleep.toDouble() / need)).roundToInt(), 40, "${durHm(n.asleep)} of ${durHm(need)}")
        if (n.deep != null && n.rem != null && n.asleep > 0) {
            val share = (n.deep + n.rem).toDouble() / n.asleep
            parts += Part("DEEP + REM", (20 * min(1.0, share / 0.40)).roundToInt(), 20, "${(share * 100).roundToInt()} % of the night")
        }
        n.awake?.let { a ->
            parts += Part("AWAKE", (15 * (1 - (a - 15).coerceAtLeast(0) / 45.0)).coerceIn(0.0, 15.0).roundToInt(), 15, "${durHm(a)} awake")
        }
        Stats.median(prevBeds.map { it.toDouble() })?.takeIf { prevBeds.size >= 3 }?.let { med ->
            val dev = abs(bedMin(n, zone) - med)
            parts += Part("REGULAR", (15 * (1 - dev / 120)).coerceIn(0.0, 15.0).roundToInt(), 15, "bed ${dev.roundToInt()} min off your usual")
        }
        dip?.let { parts += Part("HEART DIP", (10 * min(1.0, it / 0.15)).coerceAtLeast(0.0).roundToInt(), 10, "${(it * 100).roundToInt()} % below the day") }
        val score = (parts.sumOf { it.points } * 100.0 / parts.sumOf { it.max }).roundToInt()
        return SleepScore(score, parts, date)
    }

    /** F3: over the last 14 nights, minutes short of the need minus minutes over it (never below 0), and early nights (one hour each) to clear it. */
    fun debt(days: List<DayRec>, today: LocalDate, need: Int): Debt? {
        val nights = days.filter { it.night != null && within(it.date, today.minusDays(13), today) }.sortedBy { it.date }
        if (nights.size < 3) return null
        var run = 0
        val series = nights.map { run = (run + need - it.night!!.asleep).coerceAtLeast(0); run }
        return Debt(run, nights.size, ceil(run / 60.0).toInt(), series, need)
    }

    /**
     * F4: bed and wake times over the last 30 nights: their spread, the shift of mid-sleep from weeknights to the weekend
     * (Friday and Saturday nights), and a morning or evening type from mid-sleep on weekend nights (before 03:00 morning,
     * after 04:30 evening; all nights when there are no weekend ones yet).
     */
    fun rhythm(days: List<DayRec>, today: LocalDate, zone: ZoneId): Rhythm? {
        val ns = days.filter { it.night != null && within(it.date, today.minusDays(29), today) }.sortedBy { it.date }
        if (ns.size < 5) return null
        val beds = ns.map { bedMin(it.night!!, zone) }
        val wakes = ns.map { bedMin(it.night!!, zone) + it.night!!.inBed }
        fun sd(v: List<Int>): Int { val m = v.average(); return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).roundToInt() }
        val bedSd = sd(beds)
        val mid = ns.map { bedMin(it.night!!, zone) + it.night!!.inBed / 2 }
        val weekend = ns.indices.filter { ns[it].date.dayOfWeek == DayOfWeek.SATURDAY || ns[it].date.dayOfWeek == DayOfWeek.SUNDAY }
        val weekday = ns.indices - weekend.toSet()
        val shift = if (weekend.size >= 2 && weekday.size >= 3) (weekend.map { mid[it] }.average() - weekday.map { mid[it] }.average()).roundToInt() else null
        val free = (if (weekend.size >= 2) weekend.map { mid[it] } else mid).average() - 720 // minutes after midnight
        val type = when {
            free < 180 -> "a morning type"
            free > 270 -> "an evening type"
            else -> "in between"
        }
        val label = when {
            bedSd <= 30 -> "VERY REGULAR"
            bedSd <= 60 -> "FAIRLY REGULAR"
            else -> "IRREGULAR"
        }
        return Rhythm(bedSd, sd(wakes), label, shift, type, beds.zip(wakes), Stats.median(beds.map { it.toDouble() })!!.roundToInt(), Stats.median(wakes.map { it.toDouble() })!!.roundToInt())
    }

    /** The band's per-minute heart rate between two instants, across days (0 = no reading). */
    fun series(from: Instant, to: Instant, mins: Map<LocalDate, Minutes>, zone: ZoneId): IntArray {
        val n = Duration.between(from, to).toMinutes().toInt().coerceIn(0, 24 * 60)
        val out = IntArray(n)
        for (i in 0 until n) {
            val t = from.plusSeconds(i * 60L).atZone(zone)
            val m = mins[t.toLocalDate()] ?: continue
            val idx = Duration.between(t.toLocalDate().atStartOfDay(zone), t).toMinutes().toInt()
            if (idx in 0 until m.size) out[i] = m.hr[idx]
        }
        return out
    }

    /** Mean of awake minutes 08:00-22:00 on a day (the "day" a night's dip is measured against). */
    fun dayAvg(m: Minutes?): Int? = m?.hr?.slice(8 * 60 until min(22 * 60, m.size))?.filter { it > 0 }?.takeIf { it.size >= 120 }?.average()?.roundToInt()

    /**
     * F5: the night's heart rate in 5-minute steps; its lowest point is the lowest 15-minute stretch. frac = how far into
     * the night it came (early = good recovery). The dip is measured against the day the night started on.
     */
    fun nightCurve(n: Sleep, mins: Map<LocalDate, Minutes>, zone: ZoneId, dayAvg: Int?): NightCurve? {
        val s = series(n.start, n.end, mins, zone)
        if (s.count { it > 0 } < 60) return null
        val bins = (0 until (s.size + 4) / 5).map { b -> s.slice(b * 5 until min(s.size, b * 5 + 5)).filter { it > 0 }.takeIf { it.isNotEmpty() }?.average() }
        var best = -1
        var bestV = Double.MAX_VALUE
        for (i in bins.indices) {
            val w = listOfNotNull(bins.getOrNull(i - 1), bins[i], bins.getOrNull(i + 1))
            if (bins[i] == null || w.size < 2) continue
            val v = w.average()
            if (v < bestV) { bestV = v; best = i }
        }
        if (best < 0) return null
        return NightCurve(
            n.start, n.end, bins.map { it?.roundToInt() }, n.start.plusSeconds(best * 300L + 150), bestV.roundToInt(),
            (best + 0.5) / bins.size, dayAvg, null,
        )
    }

    /** F21: naps of the last 30 days, and the next night after nap days against days without one. */
    fun naps(days: List<DayRec>, today: LocalDate): Naps? {
        val recent = days.filter { within(it.date, today.minusDays(29), today) }
        val list = recent.flatMap { it.naps }.sortedByDescending { it.start }
        if (list.isEmpty()) return null
        val byDate = days.associateBy { it.date }
        val withNap = ArrayList<Double>()
        val without = ArrayList<Double>()
        for (d in recent) {
            val next = byDate[d.date.plusDays(1)]?.night ?: continue
            if (d.naps.isNotEmpty()) withNap += next.asleep.toDouble() else without += next.asleep.toDouble()
        }
        val after = if (withNap.size >= 3 && without.size >= 3) withNap.average() to without.average() else null
        return Naps(list, after, withNap.size, without.size)
    }

    // ------------------------------------------------------------ F7 stress minutes, A15 heartbeats

    fun stressToday(m: Minutes?, rest: Double?, sleeps: List<Sleep>, zone: ZoneId, upTo: Int): Pair<Int, List<Int>>? {
        if (m == null || rest == null) return null
        val asleep = DayMath.asleepMask(m, zone, sleeps)
        val mask = DayMath.stressMask(m, rest, asleep, upTo)
        val bins = (0 until (upTo.coerceAtMost(m.size) + 9) / 10).map { b -> (b * 10 until min(m.size, b * 10 + 10)).count { mask[it] } }
        return mask.count { it } to bins
    }

    // ------------------------------------------------------------ F8 body clock, F9 week grid, A12 usual

    /** Mean heart rate of each hour of a day (null under 20 worn minutes). */
    fun hourly(m: Minutes): List<Double?> = (0 until 24).map { h ->
        m.hr.slice(h * 60 until min(m.size, h * 60 + 60)).filter { it > 0 }.takeIf { it.size >= 20 }?.average()
    }

    fun hourlySteps(m: Minutes): List<Int> = (0 until 24).map { h -> m.steps.slice(h * 60 until min(m.size, h * 60 + 60)).sum() }

    /** F8: a 24-hour rhythm fitted to the hourly heart rate of the last 30 days; the shift is the last 7 days against the 23 before. */
    fun bodyClock(mins: Map<LocalDate, Minutes>, today: LocalDate): BodyClock? {
        val days = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(30)) }
        if (days.size < 5) return null
        val pts = ArrayList<Pair<Double, Double>>()
        val recent = ArrayList<Pair<Double, Double>>()
        val older = ArrayList<Pair<Double, Double>>()
        val prof = Array(24) { ArrayList<Double>() }
        for ((d, m) in days) {
            hourly(m).forEachIndexed { h, v ->
                if (v == null) return@forEachIndexed
                val p = (h + 0.5) to v
                pts += p
                prof[h] += v
                if (!d.isBefore(today.minusDays(7))) recent += p else older += p
            }
        }
        val fit = Stats.cosinor(pts) ?: return null
        val shift = if (recent.size >= 48 && older.size >= 72) {
            val a = Stats.cosinor(recent)?.third
            val b = Stats.cosinor(older)?.third
            if (a != null && b != null) {
                var d = (a - b) * 60
                while (d > 720) d -= 1440
                while (d < -720) d += 1440
                d.roundToInt()
            } else null
        } else null
        return BodyClock(prof.map { it.takeIf { l -> l.isNotEmpty() }?.average() }, fit.third, (fit.third + 12) % 24, fit.second, fit.first, shift, days.size)
    }

    /** F9 + A12: steps and heart rate by weekday (Monday first) and hour over the last 28 days before today. */
    fun weekGrid(mins: Map<LocalDate, Minutes>, today: LocalDate): WeekGrid? {
        val days = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) }.filterValues { it.worn() > 360 || it.steps.sum() > 500 }
        if (days.size < 7) return null
        val st = Array(7) { Array(24) { ArrayList<Double>() } }
        val hr = Array(7) { Array(24) { ArrayList<Double>() } }
        for ((d, m) in days) {
            val wd = d.dayOfWeek.value - 1
            hourlySteps(m).forEachIndexed { h, v -> st[wd][h] += v.toDouble() }
            hourly(m).forEachIndexed { h, v -> if (v != null) hr[wd][h] += v }
        }
        val steps = st.map { row -> row.map { it.takeIf { l -> l.isNotEmpty() }?.average() } }
        val hrs = hr.map { row -> row.map { it.takeIf { l -> l.isNotEmpty() }?.average() } }
        var top = 0 to 0
        var topV = -1.0
        for (w in 0 until 7) for (h in 0 until 24) { val v = steps[w][h] ?: continue; if (v > topV) { topV = v; top = w to h } }
        val byHour = (0 until 24).map { h -> (0 until 7).mapNotNull { steps[it][h] }.takeIf { it.isNotEmpty() }?.average() ?: 0.0 }
        val dead = (8..21).filter { byHour[it] < 60 }
        return WeekGrid(steps, hrs, top.first, top.second, dead, days.size)
    }

    // ------------------------------------------------------------ F10, F11: what helps sleep, what a bad night costs

    /**
     * F10: each night against what the day before held. A link is shown only with 5 or more nights on each side; the
     * card says how many. Day factors: steps at or over the median, a workout, late activity (1,500+ steps after 20:00 or
     * a workout ending after 20:00) and going to bed before the median bedtime.
     */
    fun helps(days: List<DayRec>, mins: Map<LocalDate, Minutes>, workouts: List<Workout>, today: LocalDate, zone: ZoneId, habits: List<Pair<Long, String>> = emptyList()): Helps {
        val byDate = days.associateBy { it.date }
        val pairs = days.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(60)) }.mapNotNull { d ->
            val next = byDate[d.date.plusDays(1)] ?: return@mapNotNull null
            val n = next.night ?: return@mapNotNull null
            d to next
        }
        val links = ArrayList<Link>()
        if (pairs.isEmpty()) return Helps(links, 0)
        val medSteps = Stats.median(pairs.mapNotNull { it.first.steps?.toDouble() })
        val medBed = Stats.median(pairs.map { bedMin(it.second.night!!, zone).toDouble() })
        fun workoutOn(d: LocalDate) = workouts.any { it.start.atZone(zone).toLocalDate() == d }
        fun late(d: LocalDate): Boolean {
            val m = mins[d]
            val lateSteps = m?.steps?.let { s -> (20 * 60 until s.size).sumOf { s[it] } } ?: 0
            return lateSteps >= 1500 || workouts.any { it.start.atZone(zone).toLocalDate() == d && it.end.atZone(zone).hour >= 20 }
        }
        val factors: List<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>> = listOf<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>>(
            "${medSteps?.let { num0(it) } ?: "median"}+ steps" to { p -> if (medSteps == null) null else p.first.steps?.let { it >= medSteps } },
            "a workout day" to { p -> workoutOn(p.first.date) },
            "late activity" to { p -> late(p.first.date) },
            "bed before ${medBed?.let { clockOfNoon(it.roundToInt()) } ?: "usual"}" to { p -> if (medBed == null) null else bedMin(p.second.night!!, zone) < medBed },
        ) + habitFactors(habits, zone)
        val outcomes: List<Triple<String, String, (DayRec) -> Double?>> = listOf(
            Triple("deep sleep", "min", { r -> r.night?.deep?.toDouble() }),
            Triple("HRV next morning", "ms", { r -> r.hrv }),
        )
        for ((fname, f) in factors) for ((oname, unit, o) in outcomes) {
            val yes = ArrayList<Double>()
            val no = ArrayList<Double>()
            for (p in pairs) {
                val k = f(p) ?: continue
                val v = o(p.second) ?: continue
                if (k) yes += v else no += v
            }
            if (yes.size >= 5 && no.size >= 5) links += Link(fname, oname, yes.average(), no.average(), yes.size, no.size, unit)
        }
        return Helps(links, pairs.size)
    }

    /**
     * 3.2 E16: the habit log as factors for F10. A day counts only once anything was tapped on it (a day with no taps is
     * unknown, not "no coffee"); the late ones count from 15:00 (coffee) and 21:00 (a meal).
     */
    fun habitFactors(habits: List<Pair<Long, String>>, zone: ZoneId): List<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>> {
        if (habits.isEmpty()) return emptyList()
        val byDay = habits.groupBy { Instant.ofEpochMilli(it.first).atZone(zone).toLocalDate() }
        fun f(test: (java.time.ZonedDateTime, String) -> Boolean): (Pair<DayRec, DayRec>) -> Boolean? = { p ->
            byDay[p.first.date]?.any { (t, k) -> test(Instant.ofEpochMilli(t).atZone(zone), k) }
        }
        return listOf(
            "coffee after 3 pm" to f { z, k -> k == "coffee" && z.hour >= 15 },
            "alcohol" to f { _, k -> k == "alcohol" },
            "a late meal" to f { z, k -> k == "late meal" || (k == "meal" && z.hour >= 21) },
            "a nap" to f { _, k -> k == "nap" },
        )
    }

    /** F11: the day after a short night (an hour or more under the need) against the day after a good one (within 15 minutes of it or over). */
    fun cost(days: List<DayRec>, today: LocalDate, need: Int): NightCost? {
        val full = days.filter { it.date.isBefore(today) && it.night != null && !it.date.isBefore(today.minusDays(60)) }
        val short = full.filter { it.night!!.asleep < need - 60 }
        val good = full.filter { it.night!!.asleep >= need - 15 }
        if (short.size < 3 || good.size < 3) return null
        fun pair(f: (DayRec) -> Double?): Pair<Double, Double>? {
            val a = short.mapNotNull(f)
            val b = good.mapNotNull(f)
            return if (a.size >= 3 && b.size >= 3) a.average() to b.average() else null
        }
        return NightCost(short.size, good.size, pair { it.rest }, pair { it.steps?.toDouble() }, pair { it.stress?.toDouble() })
    }

    // ------------------------------------------------------------ F12 forecast, F34 race

    /**
     * F12: steps so far plus, for each hour still to come, the usual steps of that hour (same kind of day, weekday or
     * weekend, when 4+ such days exist) over the last 28 days. The walk that closes the gap at 100 steps a minute.
     */
    fun forecast(mins: Map<LocalDate, Minutes>, today: LocalDate, soFar: Int, syncedMin: Int, goal: Int): Forecast? {
        val past = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) }.filterValues { it.steps.sum() > 500 }
        if (past.size < 5) return null
        val weekend = today.dayOfWeek.value >= 6
        val same = past.filterKeys { (it.dayOfWeek.value >= 6) == weekend }
        val use = if (same.size >= 4) same else past
        val hours = use.values.map { hourlySteps(it) }
        val avg = (0 until 24).map { h -> hours.map { it[h] }.average() }
        val nowH = (syncedMin / 60).coerceIn(0, 23)
        val frac = (syncedMin % 60) / 60.0
        var proj = soFar.toDouble() + avg[nowH] * (1 - frac)
        for (h in nowH + 1 until 24) proj += avg[h]
        val todayM = mins[today]
        val actual = (0..nowH).map { h -> todayM?.steps?.let { s -> (0 until minOf(s.size, (h + 1) * 60, syncedMin.coerceAtLeast(0))).sumOf { s[it] } } ?: 0 }
        var c = 0.0
        val curve = (0 until 24).map { h -> c += avg[h]; c.roundToInt() }
        val p = proj.roundToInt()
        return Forecast(soFar, p, goal, ceil((goal - p).coerceAtLeast(0) / 100.0).toInt(), actual, curve, use.size)
    }

    /** Running total of steps at the end of each 10 minutes. */
    fun cum10(m: Minutes, upTo: Int = m.size): List<Int> {
        var c = 0
        return (0 until (upTo.coerceAtMost(m.size) + 9) / 10).map { b -> for (i in b * 10 until minOf(upTo, m.size, b * 10 + 10)) c += m.steps[i]; c }
    }

    /** F34: today's running steps against yesterday's and the best day of the last 30 at the same time of day. */
    fun race(mins: Map<LocalDate, Minutes>, today: LocalDate, syncedMin: Int): Race? {
        val t = mins[today] ?: return null
        val y = mins[today.minusDays(1)]
        val best = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(30)) }.maxByOrNull { it.value.steps.sum() }
        if (y == null && best == null) return null
        val tc = cum10(t, syncedMin)
        val yc = y?.let { cum10(it) }.orEmpty()
        val at = tc.size - 1
        val ahead = if (at >= 0 && yc.isNotEmpty()) tc[at] - yc[at.coerceAtMost(yc.size - 1)] else null
        return Race(tc, yc, best?.value?.let { cum10(it) }.orEmpty(), best?.key, ahead)
    }

    // ------------------------------------------------------------ F13 fitness, F14 load, A6 strain, F22 workouts, F27, F26

    /**
     * F13: the 30-day direction of VO2 max and resting heart rate (least squares, per 30 days), and a fitness age: the
     * age whose average VO2 max, men and women together, matches yours (49 ml/kg/min at 25, 0.42 lower a year: a rough
     * guide from population studies, not a test).
     */
    fun fitness(days: List<DayRec>, today: LocalDate, age: Int?): Fitness? {
        val recent = days.filter { within(it.date, today.minusDays(29), today) }
        val v = recent.filter { it.vo2 != null }
        val r = recent.filter { it.rest != null }
        if (v.isEmpty() && r.size < 7) return null
        fun per30(rs: List<DayRec>, f: (DayRec) -> Double): Double? =
            Stats.slope(rs.map { ChronoUnit.DAYS.between(today, it.date).toDouble() }, rs.map(f))?.times(30)
        val vo2 = v.lastOrNull()?.vo2
        val fitAge = if (vo2 != null && age != null) (25 + (49 - vo2) / 0.42).roundToInt().coerceIn(18, 90) else null
        return Fitness(vo2, if (v.size >= 7) per30(v) { it.vo2!! } else null, r.lastOrNull()?.rest, if (r.size >= 7) per30(r) { it.rest!! } else null, fitAge, max(v.size, r.size))
    }

    /** Training load of minutes: each minute counts its zone (zone 1 = 1 ... zone 5 = 5; the Edwards method). */
    fun load(hr: IntArray, z: Zones, from: Int = 0, to: Int = hr.size): Int {
        var s = 0
        for (i in from.coerceAtLeast(0) until to.coerceAtMost(hr.size)) if (hr[i] > 0) s += z.zoneOf(hr[i])
        return s
    }

    /**
     * F14: the last 7 days' load against the average week of the last 28 (acute : chronic). Over 1.3 = building too fast,
     * under 0.8 = slipping, else steady. Needs 14 days by the minute.
     */
    fun trainingLoad(mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?): Load? {
        if (z == null) return null
        val days = mins.filterKeys { within(it, today.minusDays(34), today) }
        if (days.count { it.key.isBefore(today) } < 14) return null
        val daily = days.mapValues { load(it.value.hr, z) }
        fun sum(from: LocalDate, to: LocalDate) = daily.filterKeys { within(it, from, to) }.values.sum()
        val weeks = (4 downTo 0).map { k -> sum(today.minusDays(7L * k + 6), today.minusDays(7L * k)) }
        val acute = weeks.last()
        val chronic = (sum(today.minusDays(27), today) / 4.0).roundToInt()
        val ratio = if (chronic > 0) acute.toDouble() / chronic else null
        val label = when {
            ratio == null -> "STEADY"
            ratio > 1.3 -> "BUILDING FAST"
            ratio < 0.8 -> "SLIPPING"
            else -> "STEADY"
        }
        return Load(weeks, acute, chronic, ratio, label, days.size)
    }

    /** A6: today's load so far against the average day of the last 28 worn, in full and by this time of day. */
    fun strain(mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?, upTo: Int): Strain? {
        if (z == null) return null
        val t = mins[today]?.let { load(it.hr, z, 0, upTo) } ?: 0
        val past = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) }.filterValues { it.worn() > 600 }
        // an average, not a median: on most days nothing may reach a zone, and a median of those days reads 0
        if (past.size < 5) return Strain(t, null, null)
        val byNow = past.values.map { load(it.hr, z, 0, upTo) }.average().roundToInt()
        val day = past.values.map { load(it.hr, z) }.average().roundToInt()
        return Strain(t, byNow, day)
    }

    /** F22: each workout of the last 30 days: minutes per zone, the drop two minutes after it ended, its load; and the same kind over time (average heart rate). */
    fun workouts(ws: List<Workout>, mins: Map<LocalDate, Minutes>, zone: ZoneId, z: Zones?, today: LocalDate): Workouts? {
        val recent = ws.filter { !it.start.atZone(zone).toLocalDate().isBefore(today.minusDays(30)) }.sortedByDescending { it.start }
        if (recent.isEmpty()) return null
        val items = recent.map { w ->
            val s = series(w.start, w.end, mins, zone)
            val after = series(w.end.minusSeconds(60), w.end.plusSeconds(180), mins, zone)
            val drop = if (after.size >= 4 && after[0] > 0 && after[3] > 0) after[0] - after[3] else null
            val zm = if (z != null && s.count { it > 0 } >= 3) IntArray(6).also { a -> s.forEach { v -> if (v > 0) a[z.zoneOf(v)]++ } } else null
            WorkoutIns(w, zm, drop, if (z != null && s.any { it > 0 }) load(s, z) else null)
        }
        val same = recent.filter { it.avgHr != null }.groupBy { it.type }.filterValues { it.size >= 2 }
            .mapValues { (_, l) -> l.sortedBy { it.start }.map { it.start.atZone(zone).toLocalDate() to it.avgHr!! } }
        return Workouts(items, same)
    }

    /**
     * F27: hours until fresh after the newest workout of the last 3 days: 8 h plus 0.22 h per load point (6 to 72 h),
     * longer after a poor night (sleep score under 60: x1.2), shorter after a good one (80+: x0.9), and by the usual
     * recovery-test drop (first minute 25+ bpm: x0.9; under 15: x1.15).
     */
    fun recoverTime(items: List<WorkoutIns>, sleep: SleepScore?, recoveries: List<RecoveryResult>, now: Instant): RecoverTime? {
        val wi = items.filter { it.load != null && Duration.between(it.w.end, now).toHours() in 0..72 }.maxByOrNull { it.w.end } ?: return null
        var h = (8 + 0.22 * wi.load!!).coerceIn(6.0, 72.0)
        val reasons = mutableListOf("load ${wi.load} → ${h.roundToInt()} h")
        if (sleep != null) {
            if (sleep.score < 60) { h *= 1.2; reasons += "sleep score ${sleep.score}: +20 %" }
            else if (sleep.score >= 80) { h *= 0.9; reasons += "sleep score ${sleep.score}: −10 %" }
        }
        Stats.median(recoveries.takeLast(10).map { it.drop60.toDouble() })?.let { d ->
            if (d >= 25) { h *= 0.9; reasons += "fast heart recovery (${d.roundToInt()} bpm in a minute): −10 %" }
            else if (d < 15) { h *= 1.15; reasons += "slow heart recovery (${d.roundToInt()} bpm in a minute): +15 %" }
        }
        return RecoverTime(wi.w, h, wi.w.end.plusSeconds((h * 3600).toLong()), reasons)
    }

    /**
     * F26: PUSH when readiness is 70+, the load ratio is 1.3 or under and the last hard day (load 1.5x the usual day or
     * more) was 2+ days ago; EASY when readiness is under 50, the ratio is over 1.5, the sleep score is under 50 or an
     * off day is flagged; else STEADY. Advice only.
     */
    fun advice(r: Readiness?, ld: Load?, sleep: SleepScore?, off: OffDay?, mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?): Advice? {
        if (r == null) return null
        val reasons = mutableListOf("readiness ${r.score}")
        ld?.ratio?.let { reasons += String.format(java.util.Locale.US, "load %.2f of your usual week", it) }
        sleep?.let { reasons += "sleep score ${it.score}" }
        var hardAgo: Int? = null
        if (z != null) {
            val past = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) }.mapValues { load(it.value.hr, z) }
            val usual = Stats.median(past.values.map { it.toDouble() })
            if (usual != null && usual > 0) {
                hardAgo = past.filter { it.value >= usual * 1.5 }.keys.maxOrNull()?.let { ChronoUnit.DAYS.between(it, today).toInt() }
                reasons += hardAgo?.let { "last hard day $it day${if (it == 1) "" else "s"} ago" } ?: "no hard day in 4 weeks"
            }
        }
        off?.let { reasons += "off-day signs" }
        val ratio = ld?.ratio
        val call = when {
            r.score < 50 || (ratio != null && ratio > 1.5) || (sleep != null && sleep.score < 50) || off != null -> "EASY"
            r.score >= 70 && (ratio == null || ratio <= 1.3) && (hardAgo == null || hardAgo >= 2) -> "PUSH"
            else -> "STEADY"
        }
        return Advice(call, reasons)
    }

    // ------------------------------------------------------------ F28 HRV status, F29 stress score

    /** F28: the last 7 nights' HRV (5 or more of them) against the usual range of the nights before (14 or more, up to 60). */
    fun hrvStatus(days: List<DayRec>, today: LocalDate): HrvStatus? {
        val last7 = days.filter { it.hrv != null && within(it.date, today.minusDays(6), today) }
        if (last7.size < 5) return null
        val base = Stats.norm(days.filter { it.hrv != null && within(it.date, today.minusDays(66), today.minusDays(7)) }.map { it.hrv!! }, 14) ?: return null
        val avg = last7.map { it.hrv!! }.average()
        val label = when {
            avg < base.lo -> "BELOW YOUR RANGE"
            avg > base.hi -> "ABOVE YOUR RANGE"
            else -> "IN RANGE"
        }
        val hs = days.filter { it.hrv != null && within(it.date, today.minusDays(36), today) }
        val rolling = hs.filter { !it.date.isBefore(today.minusDays(29)) }.mapNotNull { d ->
            val w = hs.filter { within(it.date, d.date.minusDays(6), d.date) }
            if (w.size >= 4) DayPoint(d.date, w.map { it.hrv!! }.average()) else null
        }
        return HrvStatus(avg, last7.size, base, label, rolling)
    }

    /**
     * F29, in the spirit of a stress management score (higher = handling it better): responsiveness 30 (resting heart
     * rate and HRV against normal, 15 each, 7.5 at normal), exertion balance 40 (the load ratio: full at 0.8-1.3, none at
     * 0.3 or 1.8+) and sleep patterns 30 (sleep score x 0.2 and bedtime spread: full under 30 min, none at 120).
     */
    fun stressScore(days: List<DayRec>, today: LocalDate, ld: Load?, sleep: SleepScore?, rh: Rhythm?): SleepScore? {
        val d = days.lastOrNull { !it.date.isAfter(today) && (it.rest != null || it.hrv != null) } ?: return null
        val base = days.filter { it.date.isBefore(d.date) && !it.date.isBefore(d.date.minusDays(30)) }
        val parts = ArrayList<Part>()
        val restN = Stats.norm(base.mapNotNull { it.rest })
        val hrvN = Stats.norm(base.mapNotNull { it.hrv })
        if (restN != null && hrvN != null && d.rest != null && d.hrv != null) {
            val a = (7.5 - 3.75 * restN.z(d.rest)).coerceIn(0.0, 15.0)
            val b = (7.5 + 3.75 * hrvN.z(d.hrv)).coerceIn(0.0, 15.0)
            parts += Part("RESPONSIVENESS", (a + b).roundToInt(), 30, "resting heart rate and HRV against your normal")
        }
        ld?.ratio?.let { r ->
            val off = when {
                r < 0.8 -> 0.8 - r
                r > 1.3 -> r - 1.3
                else -> 0.0
            }
            parts += Part("EXERTION BALANCE", (40 * (1 - off / 0.5)).coerceIn(0.0, 40.0).roundToInt(), 40, String.format(java.util.Locale.US, "this week %.2f of your usual", r))
        }
        if (sleep != null || rh != null) {
            var pts = 0.0
            var mx = 0
            sleep?.let { pts += it.score * 0.2; mx += 20 }
            rh?.let { pts += (10 * (1 - (it.bedSd - 30).coerceAtLeast(0) / 90.0)).coerceIn(0.0, 10.0); mx += 10 }
            parts += Part("SLEEP PATTERNS", pts.roundToInt(), mx, listOfNotNull(sleep?.let { "sleep score ${it.score}" }, rh?.let { "bedtime spread ${it.bedSd} min" }).joinToString(" · "))
        }
        if (parts.size < 2) return null
        val score = (parts.sumOf { it.points } * 100.0 / parts.sumOf { it.max }).roundToInt().coerceIn(1, 100)
        return SleepScore(score, parts, d.date)
    }

    // ------------------------------------------------------------ F15 records, F16 story, F20 big numbers

    fun records(days: List<DayRec>, today: LocalDate): Records? {
        if (days.size < 3) return null
        val full = days.filter { it.date.isBefore(today) }
        val steps = full.filter { it.steps != null }.maxByOrNull { it.steps!! }?.let { it.date to it.steps!! }
        val sleep = days.filter { it.night != null }.maxByOrNull { it.night!!.asleep }?.let { it.date to it.night!!.asleep }
        val rest = days.filter { it.rest != null }.minByOrNull { it.rest!! }?.let { it.date to it.rest!! }
        val hrv = days.filter { it.hrv != null }.maxByOrNull { it.hrv!! }?.let { it.date to it.hrv!! }
        var best: Triple<LocalDate, LocalDate, Int>? = null
        var runStart: LocalDate? = null
        var run = 0
        var prev: LocalDate? = null
        for (d in days.sortedBy { it.date }) {
            val ok = (d.steps ?: 0) >= 8000
            val consecutive = prev != null && d.date == prev.plusDays(1)
            if (ok) {
                if (run == 0 || !consecutive) { runStart = d.date; run = 0 }
                run++
                if (best == null || run > best.third) best = Triple(runStart!!, d.date, run)
            } else run = 0
            prev = d.date
        }
        // the current run counts today only once it reaches 8,000
        var cur = 0
        var d = today
        val byDate = days.associateBy { it.date }
        if ((byDate[d]?.steps ?: 0) < 8000) d = d.minusDays(1)
        while ((byDate[d]?.steps ?: 0) >= 8000) { cur++; d = d.minusDays(1) }
        return Records(steps, sleep, rest, hrv, best, cur, days.size)
    }

    /**
     * F16: the newest complete Monday-Sunday week against the one before (on a Sunday: this week so far), its best
     * day and worst night, and one thing to try, picked from what slipped most.
     */
    fun story(days: List<DayRec>, today: LocalDate): Story? {
        val sunday = today.dayOfWeek == DayOfWeek.SUNDAY
        val to = if (sunday) today else today.minusDays(today.dayOfWeek.value.toLong())
        val from = to.minusDays(6)
        val wk = days.filter { within(it.date, from, to) }
        val pw = days.filter { within(it.date, from.minusDays(7), to.minusDays(7)) }
        if (wk.size < 4) return null
        fun avg(l: List<DayRec>, f: (DayRec) -> Double?) = l.mapNotNull(f).takeIf { it.isNotEmpty() }?.average()
        val fs: List<Pair<String, (DayRec) -> Double?>> = listOf(
            "STEPS" to { r -> if (r.date == today) null else r.steps?.toDouble() },
            "SLEEP" to { r -> r.night?.asleep?.toDouble() },
            "RESTING HR" to { r -> r.rest },
            "HRV" to { r -> r.hrv },
        )
        val changes = fs.map { (n, f) -> Change(n, avg(wk, f), avg(pw, f)) }
        val best = wk.filter { it.steps != null && it.date != today }.maxByOrNull { it.steps!! }?.let { it.date to it.steps!! }
        val worst = wk.filter { it.night != null }.minByOrNull { it.night!!.asleep }?.let { it.date to it.night!!.asleep }
        fun ch(n: String) = changes.first { it.name == n }.let { if (it.now != null && it.before != null) it.now - it.before else null }
        val sleepD = ch("SLEEP")
        val stepsD = changes.first { it.name == "STEPS" }.let { if (it.now != null && it.before != null && it.before > 0) (it.now - it.before) / it.before else null }
        val restD = ch("RESTING HR")
        val hrvD = changes.first { it.name == "HRV" }.let { if (it.now != null && it.before != null && it.before > 0) (it.now - it.before) / it.before else null }
        val tip = when {
            sleepD != null && sleepD <= -20 -> "Sleep fell ${(-sleepD).roundToInt()} min a night: try bed 30 minutes earlier on weeknights."
            restD != null && restD >= 2 -> "Resting heart rate rose ${restD.roundToInt()} bpm: an easy day or two and earlier nights."
            hrvD != null && hrvD <= -0.10 -> "HRV dropped ${(-hrvD * 100).roundToInt()} %: go easy and keep bedtime steady."
            stepsD != null && stepsD <= -0.10 -> "Steps fell ${(-stepsD * 100).roundToInt()} %: a 15-minute walk after lunch."
            else -> "Nothing slipped: keep the same rhythm next week."
        }
        return Story(from, to, changes, best, worst, tip, sunday)
    }

    /** F20: this month's distance and climb, and the heartbeats of the last 7 days. */
    fun big(days: List<DayRec>, today: LocalDate): Big? {
        val month = YearMonth.from(today)
        val m = days.filter { YearMonth.from(it.date) == month }
        if (m.isEmpty()) return null
        val wk = days.filter { within(it.date, today.minusDays(6), today) }
        return Big(m.sumOf { it.distM ?: 0.0 } / 1000, m.sumOf { it.climbM ?: 0.0 }, wk.sumOf { it.beats ?: 0L }, m.sumOf { (it.steps ?: 0).toLong() }, month)
    }

    // ------------------------------------------------------------ F31 walk, F32 wear, F33 active minutes

    /** F31: steps per heartbeat in steady walking, month by month (months with 60+ walking minutes). */
    fun walk(days: List<DayRec>): WalkEff? {
        val months = days.filter { (it.walkBeats ?: 0) > 0 }.groupBy { YearMonth.from(it.date) }.toSortedMap().mapNotNull { (ym, l) ->
            val s = l.sumOf { it.walkSteps ?: 0 }
            val b = l.sumOf { it.walkBeats ?: 0 }
            // about 110 steps a minute: 60 minutes of walking is about 6,600 steps
            if (s < 6600 || b <= 0) null else Triple(ym, s.toDouble() / b, s)
        }
        if (months.isEmpty()) return null
        val change = if (months.size >= 2) (months.last().second / months[months.size - 2].second - 1) * 100 else null
        return WalkEff(months, change)
    }

    /** F32: worn minutes and the gaps of 15 minutes or more for each of the last 7 days. */
    fun wear(mins: Map<LocalDate, Minutes>, today: LocalDate, upTo: Int): List<WearDay> = (6 downTo 0).mapNotNull { k ->
        val d = today.minusDays(k.toLong())
        val m = mins[d] ?: return@mapNotNull null
        val end = if (d == today) upTo.coerceIn(0, m.size) else m.size
        val gaps = ArrayList<IntRange>()
        var i = 0
        while (i < end) {
            if (m.hr[i] > 0) { i++; continue }
            var j = i
            while (j < end && m.hr[j] == 0) j++
            if (j - i >= 15) gaps += i until j
            i = j
        }
        WearDay(d, (0 until end).count { m.hr[it] > 0 }, gaps, end)
    }

    /** F33 (from the band's heart rate): minutes at 40-59 % of the heart rate reserve (moderate) and 60 %+ (vigorous) over the last 7 days. */
    fun active(mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?): Active? {
        if (z == null) return null
        val days = (6 downTo 0).map { today.minusDays(it.toLong()) }.filter { mins.containsKey(it) }
        if (days.isEmpty()) return null
        var mod = 0
        var vig = 0
        val per = days.map { d ->
            var dm = 0
            for (v in mins.getValue(d).hr) {
                if (v <= 0) continue
                val p = z.hrr(v)
                if (p >= 60) { vig++; dm += 2 } else if (p >= 40) { mod++; dm++ }
            }
            d to dm
        }
        return Active(mod, vig, per)
    }

    // ------------------------------------------------------------ F18 outliers, F25 bands

    /** F18: readings more than 3 robust spreads (1.4826 x the median absolute deviation) from the median, with how far in %. */
    fun outliers(pts: List<DayPoint>): List<Outlier> {
        if (pts.size < 10) return emptyList()
        val v = pts.map { it.value }
        val med = Stats.median(v)!!
        val mad = Stats.median(v.map { abs(it - med) })!! * 1.4826
        if (mad < 1e-9) return emptyList()
        return pts.filter { abs(it.value - med) > 3 * mad }.map { Outlier(it.date, it.value, if (med == 0.0) 0 else ((it.value - med) / abs(med) * 100).roundToInt()) }
    }

    /** F17: hourly heart rate and running steps of a day by the minute (up to [upTo] for today). */
    fun profile(m: Minutes, upTo: Int = m.size): DayProfile {
        val hr = hourly(m).mapIndexed { h, v -> if (h * 60 >= upTo) null else v }
        var c = 0
        val st = (0 until 24).map { h -> for (i in h * 60 until minOf(upTo, m.size, h * 60 + 60)) c += m.steps[i]; c }
        return DayProfile(hr, st)
    }

    /** F24: only with food logged on 3+ of the last 30 days, or 3+ weights. */
    fun balance(trends: Map<Kind, List<DayPoint>>, today: LocalDate): Balance? {
        val food = trends[Kind.FOOD_KCAL].orEmpty().filter { it.date.isBefore(today) }
        val out = trends[Kind.TOTAL_KCAL].orEmpty().associate { it.date to it.value }
        val w = trends[Kind.WEIGHT].orEmpty()
        if (food.size < 3 && w.size < 3) return Balance(food.size, null, null, w, null)
        val both = food.filter { out[it.date] != null }
        val per = if (w.size >= 3) Stats.slope(w.map { ChronoUnit.DAYS.between(today, it.date).toDouble() }, w.map { it.value })?.times(7) else null
        return Balance(
            food.size, both.takeIf { it.size >= 3 }?.map { it.value }?.average(), both.takeIf { it.size >= 3 }?.map { out.getValue(it.date) }?.average(), w, per,
        )
    }

    // ------------------------------------------------------------ everything

    /** The scores the history keeps, worked out once here so the live screen and the back-dated history agree exactly. */
    class Core(val readiness: Readiness?, val latestNight: DayRec?, val nightCurve: NightCurve?, val sleepScore: SleepScore?, val rhythm: Rhythm?, val load: Load?)

    fun core(i: InsIn, days: List<DayRec>): Core {
        val today = i.today
        val zone = i.zone
        val readiness = readiness(days, today, i.need)
        val latestNight = days.lastOrNull { it.night != null && !it.date.isBefore(today.minusDays(1)) }
        val nightCurve = latestNight?.night?.let { n ->
            nightCurve(n, i.mins, zone, dayAvg(i.mins[n.start.atZone(zone).toLocalDate()]) ?: days.lastOrNull { it.date.isBefore(latestNight.date) }?.hrAvg)
        }?.let { c ->
            // where the low usually comes, over the nights by the minute
            val fr = days.filter { it.night != null && it.date != latestNight.date && !it.date.isBefore(today.minusDays(30)) }
                .mapNotNull { d -> nightCurve(d.night!!, i.mins, zone, null)?.frac }
            c.copy(usualFrac = if (fr.size >= 5) Stats.median(fr) else null)
        }
        val dip = nightCurve?.let { c -> c.dayAvg?.let { 1 - c.low.toDouble() / it } }
        val sleepScore = latestNight?.night?.let { n ->
            val prevBeds = days.filter { it.night != null && it.date.isBefore(latestNight.date) && !it.date.isBefore(latestNight.date.minusDays(14)) }.map { bedMin(it.night!!, zone) }
            sleepScore(n, latestNight.date, i.need, prevBeds, dip, zone)
        }
        return Core(readiness, latestNight, nightCurve, sleepScore, rhythm(days, today, zone), trainingLoad(i.mins, today, i.zones))
    }

    /**
     * 3.4: the numbers the history keeps for one day, from the same functions as [compute] on the same inputs. The
     * back-dated history passes the data up to that day only, with now = the end of that day.
     */
    fun historyPoint(i: InsIn): Map<String, Double> {
        val days = i.days.sortedBy { it.date }
        val today = i.today
        val c = core(i, days)
        val nowMin = i.minuteOf(i.now).coerceAtLeast(0)
        val synced = i.syncedTo?.let { i.minuteOf(it) }?.coerceIn(0, nowMin) ?: nowMin
        val out = HashMap<String, Double>()
        c.readiness?.let { out["readiness"] = it.score.toDouble() }
        c.sleepScore?.let { out["sleepScore"] = it.score.toDouble() }
        stressScore(days, today, c.load, c.sleepScore, c.rhythm)?.let { out["stressScore"] = it.score.toDouble() }
        debt(days, today, i.need)?.let { out["debt"] = it.owed.toDouble() }
        hrvStatus(days, today)?.let { out["hrv7"] = it.avg7 }
        c.load?.ratio?.let { out["load"] = it }
        strain(i.mins, today, i.zones, synced)?.let { out["strain"] = it.today.toDouble() }
        fitness(days, today, i.zones?.age)?.fitAge?.let { out["fitAge"] = it.toDouble() }
        return out
    }

    fun compute(i: InsIn): Ins {
        val today = i.today
        val zone = i.zone
        val days = i.days.sortedBy { it.date }
        val tm = i.mins[today]
        val nowMin = i.minuteOf(i.now).coerceAtLeast(0)
        val synced = i.syncedTo?.let { i.minuteOf(it) }?.coerceIn(0, nowMin) ?: nowMin
        val todayRec = i.byDate[today]

        val c = core(i, days)
        val readiness = c.readiness
        val nightCurve = c.nightCurve
        val sleepScore = c.sleepScore
        val rhythm = c.rhythm
        val off = offDay(days, today) ?: offDay(days, today.minusDays(1))?.takeIf { todayRec?.rest == null }
        val ld = c.load
        val wi = workouts(i.workouts, i.mins, zone, i.zones, today)
        val sleepsToday = listOfNotNull(todayRec?.night) + todayRec?.naps.orEmpty()
        val stress = stressToday(tm, todayRec?.rest ?: days.lastOrNull { it.rest != null }?.rest, sleepsToday, zone, synced)
        val stressUsual = Stats.median(days.filter { it.stress != null && it.date.isBefore(today) && !it.date.isBefore(today.minusDays(14)) }.map { it.stress!!.toDouble() })
            ?.takeIf { days.count { it.stress != null && it.date.isBefore(today) } >= 5 }?.roundToInt()
        val wg = weekGrid(i.mins, today)
        val allHours = i.mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(30)) }.values.map { hourly(it) }
        val usualAll = (0 until 24).map { h -> allHours.mapNotNull { it[h] }.takeIf { it.size >= 3 }?.average() }
        val sinceDay = i.installed
        val beatsToday = tm?.let { DayMath.beats(it.hr, synced) }
        val beatsSince = sinceDay?.let { s -> days.filter { !it.date.isBefore(s) && it.date.isBefore(today) }.sumOf { it.beats ?: 0L } + (beatsToday ?: 0L) }
        val bands = i.trends.mapNotNull { (k, pts) ->
            val prior = pts.filter { it.date.isBefore(today) }
            Stats.norm(prior.map { it.value })?.let { k to it }
        }.toMap()
        val outs = i.trends.mapValues { outliers(it.value) }.filterValues { it.isNotEmpty() }
        val recover = wi?.let { recoverTime(it.items, sleepScore, i.recoveries, i.now) }

        return Ins(
            today = today,
            readiness = readiness,
            baseNights = baseNights(days, today),
            sleepScore = sleepScore,
            debt = debt(days, today, i.need),
            rhythm = rhythm,
            night = nightCurve,
            offDay = off,
            backNormal = backNormal(days, today),
            stressToday = stress?.first,
            stressBins = stress?.second.orEmpty(),
            stressUsual = stressUsual,
            clock = bodyClock(i.mins, today),
            week = wg,
            helps = helps(days, i.mins, i.workouts, today, zone, i.habits),
            cost = cost(days, today, i.need),
            forecast = forecast(i.mins, today, i.todaySteps ?: tm?.steps?.sum() ?: 0, synced, i.goal),
            fitness = fitness(days, today, i.zones?.age),
            load = ld,
            strain = strain(i.mins, today, i.zones, synced),
            records = records(days, today),
            story = story(days, today),
            big = big(days, today),
            naps = naps(days, today),
            workouts = wi,
            recover = recover,
            advice = advice(readiness, ld, sleepScore, off, i.mins, today, i.zones),
            hrvStatus = hrvStatus(days, today),
            stressScore = stressScore(days, today, ld, sleepScore, rhythm),
            walk = walk(days),
            wear = wear(i.mins, today, synced),
            active = active(i.mins, today, i.zones),
            race = race(i.mins, today, synced),
            onThisDay = OnThisDay(i.byDate[today.minusMonths(1)], i.byDate[today.minusYears(1)], days.firstOrNull()?.date),
            year = days.filter { !it.date.isBefore(today.minusDays(370)) },
            profiles = i.mins.mapValues { (d, m) -> profile(m, if (d == today) synced else m.size) },
            balance = balance(i.trends, today),
            bands = bands,
            outliers = outs,
            usual = wg?.hr.orEmpty(),
            usualAll = usualAll,
            beatsToday = beatsToday,
            beatsSince = beatsSince,
            since = sinceDay,
            days = days.size,
        )
    }
}

internal fun durHm(min: Int) = if (min >= 60) "${min / 60}h ${min % 60}m" else "${min}m"
internal fun num0(v: Double) = String.format(java.util.Locale.US, "%,d", v.roundToInt())

/** A time from minutes after noon (690 = 23:30). */
internal fun clockOfNoon(m: Int): String {
    val t = ((m + 720) % 1440 + 1440) % 1440
    return String.format(java.util.Locale.US, "%02d:%02d", t / 60, t % 60)
}
