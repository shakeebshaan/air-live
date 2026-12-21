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
data class NightCurve(
    val start: Instant, val end: Instant, val pts: List<Int?>, val lowAt: Instant, val low: Int, val frac: Double, val dayAvg: Int?, val usualFrac: Double?,
    /** Round 6 C-127: the day [dayAvg] is the waking average of (the day before the night's lived date); null = none. */
    val avgOn: LocalDate? = null,
    /** True when [dayAvg] is that day's whole-day average from the band (no 08:00 to 22:00 minutes kept). */
    val avgWhole: Boolean = false,
)
data class OffDay(val date: LocalDate, val signs: List<String>)
data class BackNormal(val since: LocalDate, val days: Int, val back: Boolean, val lastDays: Int?)
data class BodyClock(val profile: List<Double?>, val peak: Double, val low: Double, val amp: Double, val mesor: Double, val shift: Int?, val days: Int)
data class WeekGrid(val steps: List<List<Double?>>, val hr: List<List<Double?>>, val topDay: Int, val topHour: Int, val dead: List<Int>, val days: Int)
/** One F10 link; [p] = its two-sided Welch t-test p value (4.6 N11). */
data class Link(val factor: String, val outcome: String, val yes: Double, val no: Double, val nYes: Int, val nNo: Int, val unit: String, val p: Double = 0.0)
/**
 * F10: [links] = the links that passed the chance-link correction (4.6 N11), out of [tested] links tested. 5.2 W2: [tagged]
 * = nights left out because the night or the day before it was tagged (sick, injured, travel, festival, band off).
 */
data class Helps(val links: List<Link>, val nights: Int, val tested: Int = links.size, val tagged: Int = 0)
/** 5.2 F10: one day's weather from weather.csv's readings that day: the day's forecast top and whether any rain fell (null = not read). */
data class DayWx(val tMax: Double?, val rain: Boolean?)
/** 5.2 F10: the phone's light samples before noon one day: minutes sampled and minutes at 1,000 lux or more (daylight). */
data class DayLight(val sampled: Int, val bright: Int)
/** 6.0 C-112: [p] holds each difference's Welch p ("rest", "steps", "stress"); [passed] the ones that pass the Benjamini-Hochberg correction. */
data class NightCost(
    val shortN: Int, val goodN: Int, val rest: Pair<Double, Double>?, val steps: Pair<Double, Double>?, val stress: Pair<Double, Double>?,
    val p: Map<String, Double> = emptyMap(), val passed: Set<String> = emptySet(),
)
/** 5.2 V10 (B11): [actual] and [proj] are by the hour from the date's midnight (DayClock.padded); [fromH] = the hour the day starts at. */
data class Forecast(val soFar: Int, val projected: Int, val goal: Int, val walkMin: Int, val actual: List<Int>, val proj: List<Int>, val days: Int, val fromH: Int = 0)
data class Fitness(val vo2: Double?, val vo2Per30: Double?, val rest: Double?, val restPer30: Double?, val fitAge: Int?, val days: Int)
/** F14. 5.2 W2: [tagged] = tagged days of the last 28 left out of the usual week ([chronic]). */
data class Load(val weeks: List<Int>, val acute: Int, val chronic: Int, val ratio: Double?, val label: String, val days: Int, val tagged: Int = 0)
data class Strain(val today: Int, val usualByNow: Int?, val usualDay: Int?)
data class Records(
    val steps: Pair<LocalDate, Int>?, val sleep: Pair<LocalDate, Int>?, val rest: Pair<LocalDate, Double>?, val hrv: Pair<LocalDate, Double>?,
    val streak: Triple<LocalDate, LocalDate, Int>?, val current: Int, val days: Int,
    /** 4.6 W2: tagged days inside the current run (frozen: they neither break nor extend it). */
    val frozen: Int = 0,
    /** 6.0 row 2 (P-31): the step goal the runs count (the one every page shows). */
    val goal: Int = 10_000,
    /** 6.0 C-77: false when days in the current run had goals of their own (each day is judged at its own week's goal). */
    val oneGoal: Boolean = true,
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
/** [gaps] in minutes from the date's midnight (a minute index reads as its clock time); [size] = the day's minutes so far. */
data class WearDay(val date: LocalDate, val minutes: Int, val gaps: List<IntRange>, val size: Int)
/** [soFar]: 6.0 C-85, the open day's active minutes so far (in no sum); null on a finished day. */
data class Active(val moderate: Int, val vigorous: Int, val perDay: List<Pair<LocalDate, Int>>, val soFar: Int? = null) {
    val total: Int get() = moderate + 2 * vigorous
}
/** 5.2 V10 (B11): running steps every 10 minutes from the date's midnight; [from] = the 10 minutes the day starts at. */
data class Race(val today: List<Int>, val yesterday: List<Int>, val best: List<Int>, val bestDate: LocalDate?, val ahead: Int?, val from: Int = 0)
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
    /** F6 off day, raised only when the rule holds two nights in a row (4.6 O14). */
    val offDay: OffDay? = null,
    /** 4.6 O14: the rule held on the newest night only ("night 1 of 2"): the readiness stays Normal, with a note. */
    val offFirst: OffDay? = null,
    val backNormal: BackNormal? = null,
    val stressToday: Int? = null,
    val stressBins: List<Int> = emptyList(),
    /** 5.2 V10 (B11): the 10-minute bin of [stressBins] the day starts at (its bins count from the date's midnight; 0 with midnight). */
    val stressFrom: Int = 0,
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
    /** 6.0 C-79: the insights of a past day on view (over, so its 7 days end on it). */
    val past: Boolean = false,
    /** 6.0 C-77: each day's own steps goal (stepGoalOf: that day's week); null = [goal] for every day. */
    val goalOf: ((LocalDate) -> Int)? = null,
    /** 6.0 C-77: each day's merged steps where the phone counted (UiState.phoneDays totals), over the band's. */
    val phone: Map<LocalDate, Int> = emptyMap(),
    /** 3.2 E16: one-tap habit log (time, kind). */
    val habits: List<Pair<Long, String>> = emptyList(),
    /** 4.6 W2: days tagged sick, injured, travel, festival or band off: shown, but left out of the usual ranges. */
    val tags: Map<LocalDate, String> = DayTags.now,
    /** 5.2 F10: screen-on minutes per full day (the reading part's screen.csv, with Usage access). */
    val screen: Map<LocalDate, Int> = emptyMap(),
    /** 5.2 F10: the room light the phone sampled before noon, per day with any sample (T11 / T15's light switch). */
    val light: Map<LocalDate, DayLight> = emptyMap(),
    /** 5.2 F10: each day's weather from weather.csv. */
    val wx: Map<LocalDate, DayWx> = emptyMap(),
    /** 5.2 V10 (B11): the hour the day ends (DayClock; 0 = midnight). */
    val end: Int = DayClock.endMin,
    /** Round 5 P-68: false while [need] is the 8 h default (the user has not set their own): the readiness line names it so. */
    val needSet: Boolean = true,
    /** Round 6 C-74: the wearer's age, for fitness age; set without a resting rate too (zones need both). */
    val age: Int? = null,
) {
    /** 4.13 V10: the day you are living (DayClock; midnight unless the day ends later). */
    val today: LocalDate = DayClock.dayOf(now, zone, end)
    val byDate: Map<LocalDate, DayRec> = days.associateBy { it.date }
    fun minuteOf(t: Instant): Int = Duration.between(today.atStartOfDay(zone).toInstant(), t).toMinutes().toInt()

    /**
     * 5.2 V10 (B11): the days by the minute as the day you lived ([DayClock.padded]: from the date's midnight on past 24:00 to
     * the next day's end, so a minute index still reads as its clock time and [minuteOf] counts in it). Today's minute counts
     * (stress, heartbeats, time worn, strain, active minutes, the race and the forecast) run on these. [end] 0 = [mins].
     */
    val lived: Map<LocalDate, Minutes> by lazy {
        if (end == 0) mins else DayClock.paddedAll((mins.keys.filter { !it.isAfter(today) } + today).distinct().sorted(), zone, { mins[it] }, end)
    }

    /** Where the day you lived starts in [lived]'s minutes (0 with midnight). */
    fun livedFrom(d: LocalDate): Int = if (end == 0) 0 else DayClock.split(d, zone, end).offA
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
    fun readiness(days: List<DayRec>, date: LocalDate, need: Int, skip: Set<LocalDate> = emptySet(), needSet: Boolean = true): Readiness? {
        val d = days.lastOrNull { !it.date.isAfter(date) && (it.hrv != null || it.rest != null) } ?: return null
        if (ChronoUnit.DAYS.between(d.date, date) > 1) return null
        val base = days.filter { it.date.isBefore(d.date) && !it.date.isBefore(d.date.minusDays(30)) && it.date !in skip }
        // 6.0 row 2 (P-30): the one usual (YourUsual: the 30 days before the morning, tagged days out, the middle half), the
        // range the Heart tab and Trends show, written the same way ("normal for you (40–48)", "3 above your usual (55–57)")
        val by = base.associateBy { it.date }
        val hrvN = YourUsual.of(d.date, skip) { by[it]?.hrv }
        val restN = YourUsual.of(d.date, skip) { by[it]?.rest }
        if (hrvN == null && restN == null) return null
        val breathN = Stats.norm(base.mapNotNull { it.breath })
        val parts = ArrayList<Pair<Part, Int>>()
        fun clamp(v: Double) = v.coerceIn(0.0, 100.0).roundToInt()
        if (d.hrv != null && hrvN != null) {
            parts += Part("HRV", clamp(70 + 15 * hrvN.z(d.hrv).coerceIn(-4.0, 3.0)), 100, "${d.hrv.roundToInt()} ms, ${Fmt.vsUsual(d.hrv, hrvN.lo, hrvN.hi, "ms")}") to 30
        }
        if (d.rest != null && restN != null) {
            parts += Part("RESTING HR", clamp(70 - 15 * restN.z(d.rest).coerceIn(-3.0, 4.0)), 100,
                "${d.rest.roundToInt()} bpm, ${Fmt.vsUsual(d.rest, restN.lo, restN.hi, "bpm")}") to 25
        }
        d.night?.let { n ->
            // round 5 P-68: the default need named as one, as SleepNeed.ofNeed words it on every page
            parts += Part("SLEEP", clamp(100.0 * n.asleep / need), 100, "${durHm(n.asleep)} asleep " + if (needSet) "of your ${durHm(need)} need" else "of the ${durHm(need)} default need") to 25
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
    fun baseNights(days: List<DayRec>, date: LocalDate, skip: Set<LocalDate> = emptySet()) =
        days.count { it.date.isBefore(date) && !it.date.isBefore(date.minusDays(30)) && it.date !in skip && (it.hrv != null || it.rest != null) }

    /**
     * F6: resting heart rate one spread or more above normal while HRV is one spread or more below it, the same morning.
     * Skin temperature 0.5 °C or more over usual and breathing one spread above normal are added as further signs.
     */
    fun offDay(days: List<DayRec>, date: LocalDate, skip: Set<LocalDate> = emptySet()): OffDay? {
        val d = days.firstOrNull { it.date == date } ?: return null
        val base = days.filter { it.date.isBefore(date) && !it.date.isBefore(date.minusDays(30)) && it.date !in skip }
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

    /**
     * 4.6 O14: the off-day flag (F6) is raised only when the rule holds on [date] and on the night before it; one odd
     * night alone stays Normal ("night 1 of 2"). Returns [date]'s signs, or null.
     */
    fun offDayConfirmed(days: List<DayRec>, date: LocalDate, skip: Set<LocalDate> = emptySet()): OffDay? =
        offDay(days, date, skip)?.takeIf { offDay(days, date.minusDays(1), skip) != null }

    /**
     * F30: from the newest off day, the days until resting heart rate and HRV are both back within one spread of normal.
     * 4.6 O14: an episode counts only once two nights in a row met the F6 rule; it starts on the first of them.
     */
    fun backNormal(days: List<DayRec>, today: LocalDate, skip: Set<LocalDate> = emptySet()): BackNormal? {
        val raw = days.filter { !it.date.isAfter(today) }.map { it.date }.filter { offDay(days, it, skip) != null }.toSet()
        val flagged = raw.filter { it.minusDays(1) in raw || it.plusDays(1) in raw }.sorted()
        if (flagged.isEmpty()) return null
        fun episode(start: LocalDate): Pair<Int, Boolean> {
            val base = days.filter { it.date.isBefore(start) && !it.date.isBefore(start.minusDays(30)) && it.date !in skip }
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

    /** 6.0 C-62: a gap between two clock times as the short way round (−720 until 720): 13:00 is 8 h after 05:00, not 16 h before. */
    fun wrapDiff(d: Int): Int = Math.floorMod(d + 720, 1440) - 720

    /**
     * 6.0 C-62: clock times (minutes, any 24 h frame) laid out as one run around their circular mean, so a late start
     * past noon sits after the others instead of wrapping to the earliest bedtime of all. Empty in, empty out.
     */
    fun unwrap(mins: List<Int>): List<Int> {
        if (mins.isEmpty()) return mins
        val a = mins.map { it * 2 * Math.PI / 1440 }
        val mean = Math.floorMod((kotlin.math.atan2(a.sumOf { kotlin.math.sin(it) }, a.sumOf { kotlin.math.cos(it) }) * 1440 / (2 * Math.PI)).roundToInt(), 1440)
        val anchor = mins.firstOrNull()?.let { mean + 1440 * Math.floorDiv(it, 1440) } ?: mean
        return mins.map { anchor + wrapDiff(it - anchor) }
    }

    /** 6.0 C-62: the middle of clock times (minutes after noon), worked out on their circular run, back in 0 until 1440; null when empty. */
    fun usualOf(beds: List<Int>): Int? = Stats.median(unwrap(beds).map { it.toDouble() })?.roundToInt()?.let { Math.floorMod(it, 1440) }

    /** 6.0 C-62: the nights the usual bedtime and wake time stand on: the 30 nights before [date] (never that night itself), tagged days out. */
    fun usualNights(days: List<DayRec>, date: LocalDate, skip: Set<LocalDate> = emptySet()): List<DayRec> =
        days.filter { it.night != null && it.date.isBefore(date) && !it.date.isBefore(date.minusDays(30)) && it.date !in skip }.sortedBy { it.date }

    /**
     * 6.0 C-62: ONE usual bedtime and wake time for the night that ended on [date] (minutes after noon): the middles of
     * the 30 nights before it. The Sleep board and the sleep score's REGULAR part both read this, so they never differ.
     * Null under 3 nights.
     */
    fun usualNight(days: List<DayRec>, date: LocalDate, zone: ZoneId, skip: Set<LocalDate> = emptySet()): Pair<Int, Int>? {
        val ns = usualNights(days, date, skip)
        if (ns.size < 3) return null
        val beds = unwrap(ns.map { bedMin(it.night!!, zone) })
        val bed = Stats.median(beds.map { it.toDouble() })!!.roundToInt()
        val wake = Stats.median(beds.indices.map { (beds[it] + ns[it].night!!.inBed).toDouble() })!!.roundToInt()
        val shift = bed - Math.floorMod(bed, 1440)
        return (bed - shift) to (wake - shift)
    }

    /**
     * F2, our own score: length against the need (40 points), deep and REM share against 40 % (20), time awake (15:
     * a point lost every 3 minutes after the first 15, none left at 60 min; round 7 C-170), bedtime against the usual of the 30 nights before (6.0 C-62, [usualNight]; 15, none off by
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
        // 6.0 C-62: the usual on the circular run (a start past noon is late, not early), the short way round
        usualOf(prevBeds)?.takeIf { prevBeds.size >= 3 }?.let { med ->
            val dev = abs(wrapDiff(bedMin(n, zone) - med)).toDouble()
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
    fun rhythm(days: List<DayRec>, today: LocalDate, zone: ZoneId, skip: Set<LocalDate> = emptySet()): Rhythm? {
        val ns = days.filter { it.night != null && within(it.date, today.minusDays(29), today) && it.date !in skip }.sortedBy { it.date }
        if (ns.size < 5) return null
        // 6.0 C-62: bedtimes on their circular run, so one start past noon is a late night, not the earliest bedtime
        val run = unwrap(ns.map { bedMin(it.night!!, zone) })
        val frame = Stats.median(run.map { it.toDouble() })!!.roundToInt().let { it - Math.floorMod(it, 1440) }
        val beds = run.map { it - frame }
        val wakes = ns.indices.map { beds[it] + ns[it].night!!.inBed }
        fun sd(v: List<Int>): Int { val m = v.average(); return sqrt(v.sumOf { (it - m) * (it - m) } / v.size).roundToInt() }
        val bedSd = sd(beds)
        val mid = ns.indices.map { beds[it] + ns[it].night!!.inBed / 2 }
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
        // 6.0 C-62: ONE usual app-wide: the 30 nights before the newest night ([usualNight], what the board and the score read)
        val usual = usualNight(days, ns.last().date, zone, skip)
        return Rhythm(
            bedSd, sd(wakes), label, shift, type, beds.zip(wakes),
            usual?.first ?: Stats.median(beds.map { it.toDouble() })!!.roundToInt(), usual?.second ?: Stats.median(wakes.map { it.toDouble() })!!.roundToInt(),
        )
    }

    /** Round 7 P-109: the band's heart rate in the minute holding [t] (0 = no reading), from whichever days a page holds. */
    fun interface HrAt { fun bpm(t: Instant): Int }

    /** Round 7 P-109: the archive's calendar-day minutes as an [HrAt] (a minute's index counted from its date's midnight). */
    fun hrAt(mins: Map<LocalDate, Minutes>, zone: ZoneId): HrAt = HrAt { at ->
        val t = at.atZone(zone)
        val m = mins[t.toLocalDate()]
        val idx = Duration.between(t.toLocalDate().atStartOfDay(zone), t).toMinutes().toInt()
        if (m != null && idx in 0 until m.size) m.hr[idx] else 0
    }

    /** The band's per-minute heart rate between two instants, across days (0 = no reading). */
    fun series(from: Instant, to: Instant, mins: Map<LocalDate, Minutes>, zone: ZoneId): IntArray = series(from, to, hrAt(mins, zone))

    fun series(from: Instant, to: Instant, hr: HrAt): IntArray =
        IntArray(Duration.between(from, to).toMinutes().toInt().coerceIn(0, 24 * 60)) { i -> hr.bpm(from.plusSeconds(i * 60L)) }

    /**
     * Round 6 C-127: the waking day a night's dip is measured against: the day before the night's lived date (the DayClock
     * date of its wake, the date the archive keeps the night under), never the calendar date it started on: a 05:00 bedtime
     * started on the morning of a day slept through.
     */
    fun dipDay(n: Sleep, zone: ZoneId): LocalDate = DayClock.dayOf(n.end, zone).minusDays(1)

    /** Round 7 C-127: the sleep of [d] a waking average leaves out: the night that ended that day (up to its wake) and its naps. */
    fun sleptOn(days: List<DayRec>, d: LocalDate): List<Sleep> = days.lastOrNull { it.date == d }?.let { listOfNotNull(it.night) + it.naps }.orEmpty()

    /** Waking minutes a waking average needs (2 hours). */
    const val WAKING_MIN = 120

    /**
     * Round 7 P-109 + C-127: THE waking average a night's dip is measured against: [dipDay] 08:00 to 22:00, never past the
     * night's start, with that day's own sleep left out ([slept]: its night up to the wake, and its naps; [sleptOn]), so a
     * night that runs to 13:30 adds no asleep minutes to it. [WAKING_MIN] minutes with a reading at least, else null.
     */
    fun wakingAvg(n: Sleep, slept: List<Sleep>, hr: HrAt, zone: ZoneId): Int? {
        val d = dipDay(n, zone)
        val to = d.atTime(22, 0).atZone(zone).toInstant().let { if (n.start.isBefore(it)) n.start else it }
        var t = d.atTime(8, 0).atZone(zone).toInstant()
        var sum = 0L
        var c = 0
        while (t.isBefore(to)) {
            if (slept.none { !t.isBefore(it.start) && t.isBefore(it.end) }) hr.bpm(t).takeIf { it > 0 }?.let { sum += it; c++ }
            t = t.plusSeconds(60)
        }
        return if (c >= WAKING_MIN) (sum.toDouble() / c).roundToInt() else null
    }

    /** Round 6 C-127 / round 7: [wakingAvg] on the archive's minutes ([slept]: the day before's own sleep, left out). */
    fun dipAvg(n: Sleep, mins: Map<LocalDate, Minutes>, zone: ZoneId, slept: List<Sleep> = emptyList()): Int? = wakingAvg(n, slept, hrAt(mins, zone), zone)

    /**
     * Round 7 P-109 + C-127: THE heart dip of a night, the one function Last night, the sleep score's HEART DIP and the Heart
     * graph's Night dip read: the night's lowest 15 minutes ([nightCurve]) against [wakingAvg] of [dipDay]; [whole] = that
     * day's band average, used (and said: avgWhole) only when it has no waking minutes kept.
     */
    fun nightDip(n: Sleep, slept: List<Sleep>, hr: HrAt, zone: ZoneId, whole: Int? = null): NightCurve? {
        val avg = wakingAvg(n, slept, hr, zone)
        val use = avg ?: whole
        return nightCurve(n, hr, use)?.copy(avgOn = dipDay(n, zone).takeIf { use != null }, avgWhole = avg == null && whole != null)
    }

    /** Round 7 P-109: the dip as a share: 1 − the night's lowest 15 minutes ÷ the waking average; null without that average. */
    fun dipOf(c: NightCurve): Double? = c.dayAvg?.takeIf { it > 0 }?.let { 1 - c.low.toDouble() / it }

    /**
     * F5: the night's heart rate in 5-minute steps; its lowest point is the lowest 15-minute stretch. frac = how far into
     * the night it came (early = good recovery). The dip is [nightDip]'s.
     */
    fun nightCurve(n: Sleep, mins: Map<LocalDate, Minutes>, zone: ZoneId, dayAvg: Int?): NightCurve? = nightCurve(n, hrAt(mins, zone), dayAvg)

    fun nightCurve(n: Sleep, hr: HrAt, dayAvg: Int?): NightCurve? {
        val s = series(n.start, n.end, hr)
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

    fun hourlySteps(m: Minutes, hours: Int = 24): List<Int> = (0 until hours).map { h -> m.steps.slice((h * 60).coerceAtMost(m.size) until min(m.size, h * 60 + 60)).sum() }

    /** F8: a 24-hour rhythm fitted to the hourly heart rate of the last 30 days; the shift is the last 7 days against the 23 before. */
    fun bodyClock(mins: Map<LocalDate, Minutes>, today: LocalDate, skip: Set<LocalDate> = emptySet()): BodyClock? {
        val days = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(30)) && it !in skip }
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
    fun weekGrid(mins: Map<LocalDate, Minutes>, today: LocalDate, skip: Set<LocalDate> = emptySet()): WeekGrid? {
        val days = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) && it !in skip }.filterValues { it.worn() > 360 || it.steps.sum() > 500 }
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

    /** 6.0 C-111: HealthReader reads the workouts of the last [WORKOUT_DAYS] days, at most [WORKOUT_CAP]; older days are unknown to What helps. */
    const val WORKOUT_DAYS = 30L
    const val WORKOUT_CAP = 40

    /**
     * F10: each night against what the day before held. A link is shown only with 5 or more nights on each side; the
     * card says how many. Day factors: steps at or over the median, a workout, late activity (1,500+ steps after 20:00 or
     * a workout ending after 20:00) and going to bed before the median bedtime. 5.2 adds the phone's day: screen time under
     * the median, daylight before noon ([daylightFactor]), a rainy day and a day hotter than the median top temperature
     * (each day without the reading is unknown, never "no"). 5.2 W2: a night is left out when it or the day before it is
     * tagged ([skip]); [Helps.tagged] counts them.
     */
    fun helps(
        days: List<DayRec>, mins: Map<LocalDate, Minutes>, workouts: List<Workout>, today: LocalDate, zone: ZoneId, habits: List<Pair<Long, String>> = emptyList(),
        skip: Set<LocalDate> = emptySet(), screen: Map<LocalDate, Int> = emptyMap(), light: Map<LocalDate, DayLight> = emptyMap(), wx: Map<LocalDate, DayWx> = emptyMap(),
    ): Helps {
        val byDate = days.associateBy { it.date }
        val all = days.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(60)) }.mapNotNull { d ->
            val next = byDate[d.date.plusDays(1)] ?: return@mapNotNull null
            val n = next.night ?: return@mapNotNull null
            d to next
        }
        val pairs = all.filter { it.first.date !in skip && it.second.date !in skip }
        val tagged = all.size - pairs.size
        val links = ArrayList<Link>()
        if (pairs.isEmpty()) return Helps(links, 0, 0, tagged)
        val medSteps = Stats.median(pairs.mapNotNull { it.first.steps?.toDouble() })
        // 6.0 C-62: the usual bedtime is the Sleep board's (usualNight, on the circular run), never a median wrapped at noon
        val medBed = (usualNight(days, today, zone, skip)?.first ?: usualOf(pairs.map { bedMin(it.second.night!!, zone) }))?.toDouble()
        // 6.0 C-111: workouts are read for the last WORKOUT_DAYS days (HealthReader) and minutes for fewer days than the 60
        // nights: a day outside the read is unknown (null), never a "no"
        // (the read starts at this hour 30 days ago, so that first day is part-read; a full cap leaves days before its oldest unknown)
        val wkOldest = workouts.minOfOrNull { it.start.atZone(zone).toLocalDate() }
        val wkFrom = today.minusDays(WORKOUT_DAYS - 1).let { f -> if (workouts.size >= WORKOUT_CAP && wkOldest != null && wkOldest.isAfter(f)) wkOldest else f }
        fun workoutOn(d: LocalDate): Boolean? = if (d.isBefore(wkFrom)) null else workouts.any { it.start.atZone(zone).toLocalDate() == d }
        fun late(d: LocalDate): Boolean? {
            val lateWk = if (d.isBefore(wkFrom)) null else workouts.any { it.start.atZone(zone).toLocalDate() == d && it.end.atZone(zone).hour >= 20 }
            val st = mins[d]?.steps
            val lateSteps = st?.let { s -> (20 * 60 until s.size).sumOf { s[it] } }
            return when {
                lateWk == true || (lateSteps ?: 0) >= 1500 -> true
                lateWk == null || lateSteps == null -> null
                else -> false
            }
        }
        val factors: List<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>> = listOf<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>>(
            "${medSteps?.let { num0(it) } ?: "median"}+ steps" to { p -> if (medSteps == null) null else p.first.steps?.let { it >= medSteps } },
            "a workout day" to { p -> workoutOn(p.first.date) },
            "late activity" to { p -> late(p.first.date) },
            "bed before ${medBed?.let { clockOfNoon(Math.floorMod(it.roundToInt(), 1440)) } ?: "usual"}" to { p -> if (medBed == null) null else wrapDiff(bedMin(p.second.night!!, zone) - medBed.roundToInt()) < 0 },
        ) + habitFactors(habits, zone) + phoneFactors(pairs.map { it.first.date }, screen, light, wx)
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
            if (yes.size >= 5 && no.size >= 5) links += Link(fname, oname, yes.average(), no.average(), yes.size, no.size, unit, Chance.welchP(yes, no))
        }
        // 4.6 N11: every link with 5+ nights each side was tested; only those that pass the Benjamini-Hochberg
        // correction at 1 false find in 10 are shown
        val pass = Chance.bh(links.map { it.p }, Chance.Q)
        return Helps(links.filterIndexed { k, _ -> pass[k] }, pairs.size, links.size, tagged)
    }

    /** 5.2 F10: daylight = this many minutes at 1,000 lux or more before noon. */
    const val DAYLIGHT_MIN = 5
    /** 5.2 F10: a morning with fewer bright minutes counts as "no daylight" only once this many minutes were sampled. */
    const val LIGHT_SAMPLED_MIN = 15

    /** 5.2 F10: daylight before noon: yes from [DAYLIGHT_MIN] bright minutes, no from [LIGHT_SAMPLED_MIN] sampled ones without, else unknown. */
    fun daylightFactor(l: DayLight?): Boolean? = when {
        l == null -> null
        l.bright >= DAYLIGHT_MIN -> true
        l.sampled >= LIGHT_SAMPLED_MIN -> false
        else -> null
    }

    /**
     * 5.2 F10: the phone's day as factors, over the paired days [dates]: screen time under its median (with Usage access), daylight
     * before noon, a rainy day, and a day whose top temperature was over the median (rounded to a whole degree). A day without
     * the reading is unknown; a median needs 5 days with the reading.
     */
    fun phoneFactors(dates: List<LocalDate>, screen: Map<LocalDate, Int>, light: Map<LocalDate, DayLight>, wx: Map<LocalDate, DayWx>): List<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>> {
        val out = ArrayList<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>>()
        val sv = dates.mapNotNull { screen[it]?.toDouble() }
        val medScreen = if (sv.size >= 5) Stats.median(sv)?.roundToInt() else null
        val hm = medScreen?.let { durHm(it) }
        if (medScreen != null && medScreen > 0) out += "under $hm of screen time" to { p -> screen[p.first.date]?.let { it < medScreen } }
        if (dates.any { light[it] != null }) out += "daylight before noon" to { p -> daylightFactor(light[p.first.date]) }
        if (dates.any { wx[it]?.rain != null }) out += "a rainy day" to { p -> wx[p.first.date]?.rain }
        val tv = dates.mapNotNull { wx[it]?.tMax }
        val medT = if (tv.size >= 5) Stats.median(tv)?.roundToInt() else null
        if (medT != null) out += "a day over $medT °C" to { p -> wx[p.first.date]?.tMax?.let { it > medT } }
        return out
    }

    /** 5.2 F10: the light samples (epoch minute to lux) before noon, per local day: minutes sampled and minutes at 1,000 lux or more. */
    fun lightByDay(lux: Map<Long, Float>, zone: ZoneId): Map<LocalDate, DayLight> {
        val acc = HashMap<LocalDate, IntArray>()
        for ((m, v) in lux) {
            val z = Instant.ofEpochMilli(m * 60_000L).atZone(zone)
            if (z.hour >= 12) continue
            val a = acc.getOrPut(z.toLocalDate()) { IntArray(2) }
            a[0]++
            if (v >= HabitsMath.DAYLIGHT_LUX) a[1]++
        }
        return acc.mapValues { DayLight(it.value[0], it.value[1]) }
    }

    /** 5.2 F10: weather.csv's readings per local day: the highest forecast top (else the warmest reading) and any rain seen. */
    fun wxByDay(rows: List<Wx>, zone: ZoneId): Map<LocalDate, DayWx> = rows.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }.mapValues { (_, l) ->
        val rains = l.mapNotNull { it.rain }
        DayWx(l.mapNotNull { it.tMax }.maxOrNull() ?: l.mapNotNull { it.tempC }.maxOrNull(), if (rains.isEmpty()) null else rains.any { it > 0.0 })
    }

    /**
     * 3.2 E16: the habit log as factors for F10. A day counts only once anything was tapped on it (a day with no taps is
     * unknown, not "no coffee"); the late ones count from 15:00 (coffee) and 21:00 (a meal).
     */
    fun habitFactors(habits: List<Pair<Long, String>>, zone: ZoneId): List<Pair<String, (Pair<DayRec, DayRec>) -> Boolean?>> {
        if (habits.isEmpty()) return emptyList()
        // 4.13 V10: a tap belongs to the day you lived (DayClock; midnight unless the day ends later)
        val byDay = habits.groupBy { DayClock.dayOfMs(it.first, zone) }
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

    /** Round 5 P-69(5): this week's effort against the usual week in plain words, as the readiness reasons say it. */
    fun effortWords(r: Double): String {
        val p = Math.round((r - 1) * 100).toInt()
        return if (p == 0) "this week's effort as usual" else "this week's effort ${abs(p)} % ${if (p > 0) "above" else "below"} your usual"
    }

    /**
     * F11: the day after a short night (an hour or more under the need) against the day after a good one (within 15 minutes
     * of it or over). 6.0 C-112: a tagged day, or the day after one, is left out ([skip]); each difference gets a Welch
     * t-test and the three run through the Benjamini-Hochberg correction, as What helps does.
     */
    fun cost(days: List<DayRec>, today: LocalDate, need: Int, skip: Set<LocalDate> = emptySet()): NightCost? {
        val full = days.filter {
            it.date.isBefore(today) && it.night != null && !it.date.isBefore(today.minusDays(60)) && it.date !in skip && it.date.minusDays(1) !in skip
        }
        val short = full.filter { it.night!!.asleep < need - 60 }
        val good = full.filter { it.night!!.asleep >= need - 15 }
        if (short.size < 3 || good.size < 3) return null
        val ps = LinkedHashMap<String, Double>()
        fun pair(key: String, f: (DayRec) -> Double?): Pair<Double, Double>? {
            val a = short.mapNotNull(f)
            val b = good.mapNotNull(f)
            if (a.size < 3 || b.size < 3) return null
            ps[key] = Chance.welchP(a, b)
            return a.average() to b.average()
        }
        val rest = pair("rest") { it.rest }
        val steps = pair("steps") { it.steps?.toDouble() }
        val stress = pair("stress") { it.stress?.toDouble() }
        val ok = Chance.bh(ps.values.toList(), Chance.Q)
        val passed = ps.keys.filterIndexed { i, _ -> ok[i] }.toSet()
        return NightCost(short.size, good.size, rest, steps, stress, ps, passed)
    }

    // ------------------------------------------------------------ F12 forecast, F34 race

    /**
     * F12: steps so far plus, for each hour still to come, the usual steps of that hour (same kind of day, weekday or
     * weekend, when 4+ such days exist) over the last 28 days. The walk that closes the gap at 100 steps a minute.
     */
    fun forecast(mins: Map<LocalDate, Minutes>, today: LocalDate, soFar: Int, syncedMin: Int, goal: Int, skip: Set<LocalDate> = emptySet(), fromH: Int = 0): Forecast? {
        val past = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) && it !in skip }.filterValues { it.steps.sum() > 500 }
        if (past.size < 5) return null
        val weekend = today.dayOfWeek.value >= 6
        val same = past.filterKeys { (it.dayOfWeek.value >= 6) == weekend }
        val use = if (same.size >= 4) same else past
        val todayM = mins[today]
        // 5.2 V10 (B11): the hours from the date's midnight to the day's end (past 24:00 when the day ends later; 24 with midnight)
        val hN = (use.values + listOfNotNull(todayM)).maxOf { (it.size + 59) / 60 }.coerceAtLeast(24)
        val hours = use.values.map { hourlySteps(it, hN) }
        val avg = (0 until hN).map { h -> hours.map { it[h] }.average() }
        val nowH = (syncedMin / 60).coerceIn(0, hN - 1)
        val frac = (syncedMin % 60) / 60.0
        var proj = soFar.toDouble() + avg[nowH] * (1 - frac)
        for (h in nowH + 1 until hN) proj += avg[h]
        val actual = (0..nowH).map { h -> todayM?.steps?.let { s -> (0 until minOf(s.size, (h + 1) * 60, syncedMin.coerceAtLeast(0))).sumOf { s[it] } } ?: 0 }
        var c = 0.0
        val curve = (0 until hN).map { h -> c += avg[h]; c.roundToInt() }
        val p = proj.roundToInt()
        return Forecast(soFar, p, goal, ceil((goal - p).coerceAtLeast(0) / 100.0).toInt(), actual, curve, use.size, fromH)
    }

    /** Running total of steps at the end of each 10 minutes. */
    fun cum10(m: Minutes, upTo: Int = m.size): List<Int> {
        var c = 0
        return (0 until (upTo.coerceAtMost(m.size) + 9) / 10).map { b -> for (i in b * 10 until minOf(upTo, m.size, b * 10 + 10)) c += m.steps[i]; c }
    }

    /** F34: today's running steps against yesterday's and the best day of the last 30 at the same time of day. */
    fun race(mins: Map<LocalDate, Minutes>, today: LocalDate, syncedMin: Int, from: Int = 0): Race? {
        val t = mins[today] ?: return null
        val y = mins[today.minusDays(1)]
        val best = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(30)) }.maxByOrNull { it.value.steps.sum() }
        if (y == null && best == null) return null
        val tc = cum10(t, syncedMin)
        val yc = y?.let { cum10(it) }.orEmpty()
        val at = tc.size - 1
        val ahead = if (at >= 0 && yc.isNotEmpty()) tc[at] - yc[at.coerceAtMost(yc.size - 1)] else null
        return Race(tc, yc, best?.value?.let { cum10(it) }.orEmpty(), best?.key, ahead, from)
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
        // 6.0 P-61: from VO2 max as shown (one decimal), so the same 44.2 always gives the same fitness age
        val fitAge = if (vo2 != null && age != null) (25 + (49 - Math.round(vo2 * 10) / 10.0) / 0.42).roundToInt().coerceIn(18, 90) else null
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
     * under 0.8 = slipping, else steady. Needs 14 days by the minute. 5.2 W2: tagged days ([skip]) are left out of the usual
     * week: it is the untagged days' average day of the last 28, times 7 (a day not worn still counts as 0, as before); the
     * last 7 days and the weekly bars keep every day.
     */
    fun trainingLoad(mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?, skip: Set<LocalDate> = emptySet()): Load? {
        if (z == null) return null
        val days = mins.filterKeys { within(it, today.minusDays(34), today) }
        if (days.count { it.key.isBefore(today) && it.key !in skip } < 14) return null
        val daily = days.mapValues { load(it.value.hr, z) }
        fun sum(from: LocalDate, to: LocalDate) = daily.filterKeys { within(it, from, to) }.values.sum()
        val weeks = (4 downTo 0).map { k -> sum(today.minusDays(7L * k + 6), today.minusDays(7L * k)) }
        val acute = weeks.last()
        val tagged = (0L until 28L).count { today.minusDays(it) in skip }
        val kept = daily.filterKeys { within(it, today.minusDays(27), today) && it !in skip }.values.sum()
        val chronic = if (tagged >= 28) 0 else (kept * 7.0 / (28 - tagged)).roundToInt()
        val ratio = if (chronic > 0) acute.toDouble() / chronic else null
        val label = when {
            ratio == null -> "STEADY"
            ratio > 1.3 -> "BUILDING FAST"
            ratio < 0.8 -> "SLIPPING"
            else -> "STEADY"
        }
        return Load(weeks, acute, chronic, ratio, label, days.size, tagged)
    }

    /** A6: today's load so far against the average day of the last 28 worn, in full and by this time of day. */
    fun strain(mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?, upTo: Int, skip: Set<LocalDate> = emptySet()): Strain? {
        if (z == null) return null
        val t = mins[today]?.let { load(it.hr, z, 0, upTo) } ?: 0
        val past = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) && it !in skip }.filterValues { it.worn() > 600 }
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
            // 6.0 C-78: the one 2-minute drop (HeartFacts.drop2): the last minute against two minutes later, not three
            val m0 = HeartFacts.lastMinute(w.end)
            val after = series(m0, m0.plusSeconds(180), mins, zone)
            val drop = HeartFacts.drop2(after.getOrNull(0), after.getOrNull(2))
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
            // round 5 P-74: named for what it is: the recovery tests' first minute, not the workouts' 2-minute drop
            if (d >= 25) { h *= 0.9; reasons += "fast heart recovery in your recovery tests (${d.roundToInt()} bpm in their first minute): −10 %" }
            else if (d < 15) { h *= 1.15; reasons += "slow heart recovery in your recovery tests (${d.roundToInt()} bpm in their first minute): +15 %" }
        }
        return RecoverTime(wi.w, h, wi.w.end.plusSeconds((h * 3600).toLong()), reasons)
    }

    /**
     * F26: PUSH when readiness is 70+, the load ratio is 1.3 or under and the last hard day (load 1.5x the usual day or
     * more) was 2+ days ago; EASY when readiness is under 50, the ratio is over 1.5, the sleep score is under 50 or an
     * off day is flagged; else STEADY. Advice only.
     */
    fun advice(r: Readiness?, ld: Load?, sleep: SleepScore?, off: OffDay?, mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?, skip: Set<LocalDate> = emptySet()): Advice? {
        if (r == null) return null
        val reasons = mutableListOf("readiness ${r.score}")
        // round 4 P-69: the week's load in plain words ("this week's effort 33 % above your usual"), never "load 1.33"
        ld?.ratio?.let { r -> reasons += effortWords(r) }
        sleep?.let { reasons += "sleep score ${it.score}" }
        var hardAgo: Int? = null
        if (z != null) {
            val past = mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(28)) && it !in skip }.mapValues { load(it.value.hr, z) }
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

    /** Round 7 C-156: the first of the 7 nights the HRV status judges; its range is the usual of the 30 days before it. */
    fun hrvFrom(today: LocalDate): LocalDate = today.minusDays(6)

    /**
     * F28: the last 7 nights' HRV (5 or more of them) against your range. Round 7 C-156: the range is YourUsual (the middle
     * half, tagged days out, [YourUsual.MIN] nights at least) of the 30 days before the first of the 7 ([hrvFrom]), so
     * none of the nights it judges is in it; [get] = each day's HRV as the one usual reads it (the day line, else Health
     * Connect's point: Ins.bands' rule), else the day lines of [days].
     */
    fun hrvStatus(days: List<DayRec>, today: LocalDate, skip: Set<LocalDate> = emptySet(), get: ((LocalDate) -> Double?)? = null): HrvStatus? {
        val last7 = days.filter { it.hrv != null && within(it.date, hrvFrom(today), today) }
        if (last7.size < 5) return null
        val byDay = days.associateBy { it.date }
        val base = YourUsual.of(hrvFrom(today), skip, get ?: { byDay[it]?.hrv }) ?: return null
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
    fun stressScore(days: List<DayRec>, today: LocalDate, ld: Load?, sleep: SleepScore?, rh: Rhythm?, skip: Set<LocalDate> = emptySet()): SleepScore? {
        val d = days.lastOrNull { !it.date.isAfter(today) && (it.rest != null || it.hrv != null) } ?: return null
        val base = days.filter { it.date.isBefore(d.date) && !it.date.isBefore(d.date.minusDays(30)) && it.date !in skip }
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
            parts += Part("EXERTION BALANCE", (40 * (1 - off / 0.5)).coerceIn(0.0, 40.0).roundToInt(), 40, effortWords(r)) // round 5 P-69(5): plain words, never "1.33 of your usual"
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

    /** Round 5 C-77: [days] with each day's merged steps (the phone's total where higher; a phone-only day added), as [records] counts them. */
    fun withPhone(days0: List<DayRec>, phone: Map<LocalDate, Int>): List<DayRec> {
        // round 6 C-126: a day's kept band + phone total first (it outlives the 14-day merge)
        val days = days0.map { r -> r.stepsAll?.takeIf { it != r.steps }?.let { r.copy(steps = it) } ?: r }
        if (phone.isEmpty()) return days
        val have = days.map { it.date }.toSet()
        return (days.map { r -> phone[r.date]?.takeIf { it > (r.steps ?: 0) }?.let { r.copy(steps = it) } ?: r } +
            phone.filter { (d, v) -> d !in have && v > 0 }.map { (d, v) -> DayRec(d, steps = v) }).sortedBy { it.date }
    }

    /**
     * 6.0 row 2 (P-31): runs count days at the step goal every page shows (not a separate 8,000).
     * 6.0 C-77: each day at ITS OWN goal ([goalOf]: that day's week, never today's eased one) on its merged steps ([stepsOf]:
     * the band's, or the phone's on a day the band has none, as MOVE's chart counts it). [goal] = today's, the one printed.
     */
    fun records(
        days: List<DayRec>, today: LocalDate, skip: Set<LocalDate> = emptySet(), goal: Int = 10_000,
        goalOf: (LocalDate) -> Int = { goal }, phone: Map<LocalDate, Int> = emptyMap(),
    ): Records? {
        if (days.size < 3) return null
        // round 6 C-126: each day's kept band + phone total (DayRec.stepsAll) outlives the 14-day merge in [phone]
        val bySteps = days.associate { it.date to it.stepsAll }
        // a merge made from an older band count never undercuts the band's own newer count
        fun stepsOf(d: LocalDate): Int = maxOf(phone[d] ?: 0, bySteps[d] ?: 0)
        fun met(d: LocalDate): Boolean = stepsOf(d) >= goalOf(d).coerceAtLeast(1)
        // 6.0 C-75: a tagged day (sick, travel, band off ...) is never a record: a 13 h sick-day sleep or a glitch never wins
        val kept = days.filter { it.date !in skip }
        val dates = (days.map { it.date } + phone.keys.filter { !it.isAfter(today) }).distinct().sorted()
        // round 6 C-149: Most steps on each full day's merged steps (as the run and the calendar count it), a phone-only day too
        val steps = dates.filter { it.isBefore(today) && it !in skip && stepsOf(it) > 0 }.maxByOrNull { stepsOf(it) }?.let { it to stepsOf(it) }
        val sleep = kept.filter { it.night != null }.maxByOrNull { it.night!!.asleep }?.let { it.date to it.night!!.asleep }
        val rest = kept.filter { it.rest != null }.minByOrNull { it.rest!! }?.let { it.date to it.rest!! }
        val hrv = kept.filter { it.hrv != null }.maxByOrNull { it.hrv!! }?.let { it.date to it.hrv!! }
        var best: Triple<LocalDate, LocalDate, Int>? = null
        var runStart: LocalDate? = null
        var run = 0
        var prev: LocalDate? = null
        // 4.6 W2: a tagged day neither breaks nor extends a run (frozen): runs bridge over tagged days
        fun bridged(a: LocalDate, b: LocalDate): Boolean {
            var k = a.plusDays(1)
            while (k.isBefore(b)) { if (k !in skip) return false; k = k.plusDays(1) }
            return true
        }
        for (date in dates) {
            if (date in skip) continue
            val ok = met(date)
            val consecutive = prev != null && date.isAfter(prev) && bridged(prev, date)
            if (ok) {
                if (run == 0 || !consecutive) { runStart = date; run = 0 }
                run++
                if (best == null || run > best.third) best = Triple(runStart!!, date, run)
            } else run = 0
            prev = date
        }
        // the current run counts today only once it reaches the goal
        val now = runBack(today, dates.firstOrNull() ?: today, skip, ::met, goalOf)
        return Records(steps, sleep, rest, hrv, best, now.days.size, days.size, now.frozen, goal, now.goals.all { it == goal })
    }

    /** Round 6 C-149: the run now, its days newest first, the tagged days inside it ([frozen]) and the goals they were judged at. */
    data class RunBack(val days: List<LocalDate>, val frozen: Int, val goals: Set<Int>)

    /**
     * Round 6 C-149: the current run of days at their goal counted back from [today] (today only once it is [met]), a
     * tagged day ([skip]) neither breaking nor extending it, back to [first]. One count for [records] and the Records page
     * (GoalDays.recordsNow, today's steps as MOVE has them now).
     */
    fun runBack(today: LocalDate, first: LocalDate, skip: Set<LocalDate>, met: (LocalDate) -> Boolean, goalOf: (LocalDate) -> Int): RunBack {
        val run = ArrayList<LocalDate>()
        val goals = HashSet<Int>()
        var frozen = 0
        var held = 0
        var d = today
        if (d !in skip && !met(d)) d = d.minusDays(1)
        while (!d.isBefore(first)) {
            if (d in skip) { held++; d = d.minusDays(1); continue }
            if (!met(d)) break
            goals += goalOf(d)
            run += d; frozen += held; held = 0; d = d.minusDays(1)
        }
        return RunBack(run, if (run.isNotEmpty()) frozen else 0, goals)
    }

    /**
     * F16: the week against the one before, its best day and worst night, and one thing to try, picked from what slipped
     * most. Round 6 P-101: the week is WEEK's own (Week7: the 7 finished days, [open] = today not over yet) against the 7
     * before, never the calendar week, so the page WEEK opens reads the week WEEK shows; the tip's numbers are worked out
     * from the values as the page shows them (rounded), so "Sleep fell 29 min" sits beside 6 h 59 m -> 6 h 30 m.
     */
    fun story(days: List<DayRec>, today: LocalDate, open: Boolean = true): Story? {
        val span = Week7.days(today, open)
        val from = span.first()
        val to = span.last()
        val wk = days.filter { within(it.date, from, to) }
        if (wk.size < 4) return null
        val by = days.associateBy { it.date }
        // each row: its name, WEEK's key for it and its day value
        val fs: List<Triple<String, String, (DayRec) -> Double?>> = listOf(
            Triple("STEPS", "steps", { r: DayRec -> r.steps?.toDouble() }),
            Triple("SLEEP", "sleep", { r: DayRec -> r.night?.asleep?.toDouble() }),
            Triple("RESTING HR", "rest", { r: DayRec -> r.rest }),
            Triple("HRV", "hrv", { r: DayRec -> r.hrv }),
        )
        // round 6 C-120: a night's number over WEEK's own nights (7 ending on the newest night kept); round 7 C-169: every row
        // in WEEK's own window for its number (RlWeekVs.ofKey: steps over the finished days, resting and HRV over the 7
        // mornings to this one, as WEEK and Week against week count them), so an ill morning moves the story as it moves WEEK
        val nights = Week7.days(RlWeekVs.nightRef(by, today), false)
        val nwk = days.filter { within(it.date, nights.first(), nights.last()) }
        val changes = fs.map { (n, key, f) -> RlWeekVs.ofKey(key, today, open, by) { d -> by[d]?.let(f) }.let { v -> Change(n, v?.week, v?.prev) } }
        val best = wk.filter { it.steps != null }.maxByOrNull { it.steps!! }?.let { it.date to it.steps!! }
        val worst = nwk.filter { it.night != null }.minByOrNull { it.night!!.asleep }?.let { it.date to it.night!!.asleep }
        // round 6 P-101: each change from the values as shown (whole minutes, bpm, ms and steps)
        fun shown(n: String) = changes.first { it.name == n }.let { c -> if (c.now != null && c.before != null) c.now.roundToInt() to c.before.roundToInt() else null }
        fun ch(n: String) = shown(n)?.let { (a, b) -> (a - b).toDouble() }
        fun rel(n: String) = shown(n)?.let { (a, b) -> if (b > 0) (a - b).toDouble() / b else null }
        val sleepD = ch("SLEEP")
        val stepsD = rel("STEPS")
        val restD = ch("RESTING HR")
        val hrvD = rel("HRV")
        val tip = when {
            sleepD != null && sleepD <= -20 -> "Sleep fell ${(-sleepD).roundToInt()} min a night: try bed 30 minutes earlier on weeknights."
            restD != null && restD >= 2 -> "Resting heart rate rose ${restD.roundToInt()} bpm: an easy day or two and earlier nights."
            hrvD != null && hrvD <= -0.10 -> "HRV dropped ${(-hrvD * 100).roundToInt()} %: go easy and keep bedtime steady."
            stepsD != null && stepsD <= -0.10 -> "Steps fell ${(-stepsD * 100).roundToInt()} %: a 15-minute walk after lunch."
            else -> "Nothing slipped: keep the same rhythm next week."
        }
        return Story(from, to, changes, best, worst, tip, false)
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
    fun wear(mins: Map<LocalDate, Minutes>, today: LocalDate, upTo: Int, from: (LocalDate) -> Int = { 0 }): List<WearDay> = (6 downTo 0).mapNotNull { k ->
        val d = today.minusDays(k.toLong())
        val m = mins[d] ?: return@mapNotNull null
        // 5.2 V10 (B11): from where the day you lived starts ([from]; 0 with midnight), minutes counted from the date's midnight
        val start = from(d).coerceIn(0, m.size)
        val end = (if (d == today) upTo.coerceIn(0, m.size) else m.size).coerceAtLeast(start)
        val gaps = ArrayList<IntRange>()
        var i = start
        while (i < end) {
            if (m.hr[i] > 0) { i++; continue }
            var j = i
            while (j < end && m.hr[j] == 0) j++
            if (j - i >= 15) gaps += i until j
            i = j
        }
        WearDay(d, (start until end).count { m.hr[it] > 0 }, gaps, end - start)
    }

    /** F33 (from the band's heart rate): minutes at 40-59 % of the heart rate reserve (moderate) and 60 %+ (vigorous) over the last 7 days. */
    fun active(mins: Map<LocalDate, Minutes>, today: LocalDate, z: Zones?, open: Boolean = true): Active? {
        if (z == null) return null
        // 6.0 row 2 (C-64): the last 7 FINISHED days (Week7), as every "last 7 days" in the app; today stands apart
        // 6.0 C-79: a past day on view is over ([open] false), so its 7 end on it, as the WORKOUTS header says
        val days = Week7.days(today, open).filter { mins.containsKey(it) }
        if (days.isEmpty()) return null
        // 6.0 C-85: the open day's minutes so far, shown apart (never in the sum)
        val soFar = if (open) mins[today]?.hr?.sumOf { ActiveRule.points(it, z) } else null
        var mod = 0
        var vig = 0
        val per = days.map { d ->
            var dm = 0
            // 6.0 row 2 (C-59): the one rule for active minutes (ActiveRule), as every other count of them
            for (v in mins.getValue(d).hr) {
                when (ActiveRule.points(v, z)) {
                    2 -> { vig++; dm += 2 }
                    1 -> { mod++; dm++ }
                }
            }
            d to dm
        }
        return Active(mod, vig, per, soFar)
    }

    // ------------------------------------------------------------ F18 outliers, F25 bands

    /** F18: readings more than 3 robust spreads (1.4826 x the median absolute deviation) from the median, with how far in %. */
    fun outliers(pts: List<DayPoint>, skip: Set<LocalDate> = emptySet()): List<Outlier> {
        // 4.6 W2: the median and spread leave the tagged days out; a tagged day can still stand out against them
        val v = pts.filter { it.date !in skip }.map { it.value }
        if (v.size < 10) return emptyList()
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

    /**
     * Round 4 P-55: the food you typed on the Energy page wins over Health Connect's on its day, as the burned-against-eaten
     * bars count it (Burn.food), so the 30-day line and the bars read the same eaten.
     */
    fun withTypedFood(trends: Map<Kind, List<DayPoint>>, typed: List<Pair<Long, Int>>, dayOf: (Long) -> LocalDate): Map<Kind, List<DayPoint>> {
        if (typed.isEmpty()) return trends
        val by = typed.groupBy { dayOf(it.first) }.mapValues { (_, v) -> v.sumOf { it.second }.toDouble() }
        val hc = trends[Kind.FOOD_KCAL].orEmpty().filter { it.date !in by }
        return trends + (Kind.FOOD_KCAL to (hc + by.map { (d, v) -> DayPoint(d, v) }).sortedBy { it.date })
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
        val skip = i.tags.keys
        val readiness = readiness(days, today, i.need, skip, i.needSet)
        val latestNight = days.lastOrNull { it.night != null && !it.date.isBefore(today.minusDays(1)) }
        val nightCurve = latestNight?.night?.let { n ->
            // round 7 P-109 + C-127: THE dip (nightDip): the waking day before the night's lived date with its own sleep left
            // out, its band average when no minutes are kept; the Heart graph's Night dip reads this one
            val on = dipDay(n, zone)
            nightDip(n, sleptOn(days, on), hrAt(i.mins, zone), zone, days.firstOrNull { it.date == on }?.hrAvg)
        }?.let { c ->
            // where the low usually comes, over the nights by the minute
            val fr = days.filter { it.night != null && it.date != latestNight.date && !it.date.isBefore(today.minusDays(30)) && it.date !in skip }
                .mapNotNull { d -> nightCurve(d.night!!, i.mins, zone, null)?.frac }
            c.copy(usualFrac = if (fr.size >= 5) Stats.median(fr) else null)
        }
        val dip = nightCurve?.let { c -> c.dayAvg?.let { 1 - c.low.toDouble() / it } }
        val sleepScore = latestNight?.night?.let { n ->
            // 6.0 C-62: the same 30 nights before it as the Sleep board's usual bedtime ([usualNight])
            val prevBeds = usualNights(days, latestNight.date, skip).map { bedMin(it.night!!, zone) }
            sleepScore(n, latestNight.date, i.need, prevBeds, dip, zone)
        }
        return Core(readiness, latestNight, nightCurve, sleepScore, rhythm(days, today, zone, skip), trainingLoad(i.mins, today, i.zones, skip))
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
        // round 7 C-154: a day keeps a sleep score only for its own night (the night that ended on it); a day with no night
        // (the band off, or this morning before the night syncs) never stores the night before's score again
        c.sleepScore?.takeIf { c.latestNight?.date == today }?.let { out["sleepScore"] = it.score.toDouble() }
        val skip = i.tags.keys
        stressScore(days, today, c.load, c.sleepScore, c.rhythm, skip)?.let { out["stressScore"] = it.score.toDouble() }
        debt(days, today, i.need)?.let { out["debt"] = it.owed.toDouble() }
        hrvStatus(days, today, skip)?.let { out["hrv7"] = it.avg7 }
        c.load?.ratio?.let { out["load"] = it }
        strain(i.lived, today, i.zones, synced, skip)?.let { out["strain"] = it.today.toDouble() }
        fitness(days, today, i.age ?: i.zones?.age)?.fitAge?.let { out["fitAge"] = it.toDouble() }
        return out
    }

    fun compute(i: InsIn): Ins {
        val today = i.today
        val zone = i.zone
        val days = i.days.sortedBy { it.date }
        // 5.2 V10 (B11): today's minute counts run over the day you lived (InsIn.lived; the stored days with midnight)
        val lm = i.lived
        val tm = lm[today]
        val nowMin = i.minuteOf(i.now).coerceAtLeast(0)
        val synced = i.syncedTo?.let { i.minuteOf(it) }?.coerceIn(0, nowMin) ?: nowMin
        val todayRec = i.byDate[today]

        val c = core(i, days)
        val readiness = c.readiness
        val nightCurve = c.nightCurve
        val sleepScore = c.sleepScore
        val rhythm = c.rhythm
        val skip = i.tags.keys
        // F6 + 4.6 O14: the newest night with a reading (yesterday's while today's has not synced); raised only when the
        // night before it met the rule too, else "night 1 of 2"
        val offRef = if (todayRec?.rest != null) today else today.minusDays(1)
        val offNow = offDay(days, offRef, skip)
        val off = offNow?.takeIf { offDay(days, offRef.minusDays(1), skip) != null }
        val offFirst = offNow?.takeIf { off == null }
        val ld = c.load
        val wi = workouts(i.workouts, i.mins, zone, i.zones, today)
        val sleepsToday = listOfNotNull(todayRec?.night) + todayRec?.naps.orEmpty()
        val stress = stressToday(tm, todayRec?.rest ?: days.lastOrNull { it.rest != null }?.rest, sleepsToday, zone, synced)
        val stressUsual = Stats.median(days.filter { it.stress != null && it.date.isBefore(today) && !it.date.isBefore(today.minusDays(14)) && it.date !in skip }.map { it.stress!!.toDouble() })
            ?.takeIf { days.count { it.stress != null && it.date.isBefore(today) && it.date !in skip } >= 5 }?.roundToInt()
        val wg = weekGrid(i.mins, today, skip)
        val allHours = i.mins.filterKeys { it.isBefore(today) && !it.isBefore(today.minusDays(30)) && it !in skip }.values.map { hourly(it) }
        val usualAll = (0 until 24).map { h -> allHours.mapNotNull { it[h] }.takeIf { it.size >= 3 }?.average() }
        val sinceDay = i.installed
        val beatsToday = tm?.let { DayMath.beats(it.hr, synced) }
        val beatsSince = sinceDay?.let { s -> days.filter { !it.date.isBefore(s) && it.date.isBefore(today) }.sumOf { it.beats ?: 0L } + (beatsToday ?: 0L) }
        // 5.2 row 16 (P-16): the one usual (YourUsual): the 30 days before today from the kept day lines (Trends and the
        // headline read the same), Health Connect's point where a day line has no value; tagged days left out
        val bands = i.trends.mapNotNull { (k, pts) ->
            val byPt = pts.associate { it.date to it.value }
            val f = YourUsual.field(k)
            YourUsual.of(today, skip) { d -> f?.let { g -> i.byDate[d]?.let(g) } ?: byPt[d] }?.let { k to it }
        }.toMap()
        // round 7 C-156: the 7-night HRV status takes the same day values (the day line, else Health Connect's point) over its
        // own window, the 30 days before its 7 nights (hrvFrom), never today's 30 that hold 6 of them
        val hrvPts = i.trends[Kind.HRV].orEmpty().associate { it.date to it.value }
        val hrvOf: (LocalDate) -> Double? = { d -> i.byDate[d]?.hrv ?: hrvPts[d] }
        val outs = i.trends.mapValues { outliers(it.value, skip) }.filterValues { it.isNotEmpty() }
        val recover = wi?.let { recoverTime(it.items, sleepScore, i.recoveries, i.now) }

        return Ins(
            today = today,
            readiness = readiness,
            baseNights = baseNights(days, today, skip),
            sleepScore = sleepScore,
            debt = debt(days, today, i.need),
            rhythm = rhythm,
            night = nightCurve,
            offDay = off,
            offFirst = offFirst,
            backNormal = backNormal(days, today, skip),
            stressToday = stress?.first,
            stressBins = stress?.second.orEmpty(),
            stressFrom = i.end / 10,
            stressUsual = stressUsual,
            clock = bodyClock(i.mins, today, skip),
            week = wg,
            helps = helps(days, i.mins, i.workouts, today, zone, i.habits, skip, i.screen, i.light, i.wx),
            cost = cost(days, today, i.need, skip),
            forecast = forecast(lm, today, i.todaySteps ?: tm?.steps?.sum() ?: 0, synced, i.goal, skip, i.end / 60),
            fitness = fitness(days, today, i.age ?: i.zones?.age),
            load = ld,
            strain = strain(lm, today, i.zones, synced, skip),
            records = records(days, today, skip, i.goal.coerceAtLeast(1), i.goalOf ?: { i.goal }, i.phone),
            story = story(withPhone(days, i.phone), today, open = !i.past), // round 5 C-77: the week's steps merged, as MOVE counts them
            big = big(days, today),
            naps = naps(days, today),
            workouts = wi,
            recover = recover,
            advice = advice(readiness, ld, sleepScore, off, i.mins, today, i.zones, skip),
            hrvStatus = hrvStatus(days, today, skip, hrvOf),
            stressScore = stressScore(days, today, ld, sleepScore, rhythm, skip),
            walk = walk(days),
            wear = wear(lm, today, synced, i::livedFrom),
            active = active(lm, today, i.zones, open = !i.past),
            race = race(lm, today, synced, i.end / 10),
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

internal fun durHm(min: Int) = Fmt.dur(min) // round 5 P-87: one duration format ("8 h", never "8 h 0 m"; round 4 P-68)
internal fun num0(v: Double) = String.format(java.util.Locale.US, "%,d", v.roundToInt())

/** A time from minutes after noon (690 = 23:30). */
internal fun clockOfNoon(m: Int): String {
    val t = ((m + 720) % 1440 + 1440) % 1440
    return String.format(java.util.Locale.US, "%02d:%02d", t / 60, t % 60)
}
