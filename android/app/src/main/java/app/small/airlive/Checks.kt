package app.small.airlive

import android.content.Context
import android.hardware.Sensor
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/*
 * Air Live 4.11 fork T: the short checks. O1 morning 3-minute check, O6 one-minute downshift, O8 slow breath-out test, O9
 * breaths a minute with the phone on your chest, U8 the monthly check-up day. The four tests run through [Lab] (Heart tests >
 * Checks) and keep their results in lab.csv like every test; this part keeps the check-up days in filesDir/checks
 * (checkups.csv: the date and the steps done). Every heart value is the band's, read live; the breath count is the phone's.
 * Everything here is worked out on the phone with fixed, written-out arithmetic (rolling averages, medians, peak counting).
 */

// ---------------------------------------------------------------- the arithmetic (pure, tested in ChecksTest)

object Checks {
    /** O1: 3 minutes sitting; the lowest rolling 60-second window that has readings in 50 of its 60 seconds. */
    const val MORNING_S = 180
    const val WIN_S = 60
    const val WIN_NEED = 50
    /** O1: a check started at or after 11:00 is kept and marked "not morning"; more than 60 minutes off the usual hour says so. */
    const val MORNING_END = 11 * 60
    const val OFF_MIN = 60

    /** O6: 60 seconds; the start = the first 5 seconds; at least 45 seconds with a reading. */
    const val DOWN_S = 60
    const val DOWN_NEED = 45
    /** O6's breath guide: in for 4 s, out for 6 s. */
    const val GUIDE_IN = 4
    const val GUIDE_OUT = 6

    /** O8: the slow breath out is capped at 2 minutes; under 3 s is a mis-tap. */
    const val OUT_CAP_S = 120
    const val OUT_MIN_S = 3.0

    /** O9: 60 seconds lying, the accelerometer at about 25 Hz. */
    const val CHEST_S = 60
    const val CHEST_RATE_US = 40_000

    fun round1(v: Double): Double = (v * 10).roundToInt() / 10.0

    // ---- O1

    /** The lowest average of any 60-second window of [perSec] with readings in [need] of its seconds: (average, start second). */
    fun lowestMinute(perSec: List<Int?>, win: Int = WIN_S, need: Int = WIN_NEED): Pair<Double, Int>? {
        if (perSec.size < win) return null
        var best: Pair<Double, Int>? = null
        var sum = 0L
        var n = 0
        for (i in perSec.indices) {
            perSec[i]?.let { sum += it; n++ }
            if (i >= win) perSec[i - win]?.let { sum -= it; n-- }
            if (i >= win - 1 && n >= need) {
                val avg = sum.toDouble() / n
                if (best == null || avg < best.first - 1e-9) best = avg to (i - win + 1)
            }
        }
        return best
    }

    /** The minute of the day of an epoch ms. */
    fun minuteOf(t: Long, zone: ZoneId): Int = Instant.ofEpochMilli(t).atZone(zone).let { it.hour * 60 + it.minute }

    /** Your usual hour for the morning check: the median start (minute of the day) of the last 7 checks, from 3. */
    fun usualStart(results: List<LabResult>, zone: ZoneId, skipT: Long? = null): Int? {
        val starts = results.filter { it.key == KEY_MORNING && it.t != skipT }.sortedBy { it.t }.takeLast(7)
            .map { minuteOf(it.t - MORNING_S * 1000L, zone).toDouble() }
        if (starts.size < 3) return null
        return HeartMath.median(starts)?.roundToInt()
    }

    /** Minutes this check started off your usual hour when more than an hour (+ later, − earlier); null = within the hour or no usual. */
    fun offBy(start: Int, usual: Int?): Int? {
        val u = usual ?: return null
        val d = start - u
        return if (abs(d) > OFF_MIN) d else null
    }

    /** The band's resting figure for the check: the newest of 30 days with its date ([UiState.restLatest]), else today's. */
    fun bandRest(ui: UiState, today: LocalDate): Pair<Int, LocalDate>? = ui.restLatest ?: ui.history?.restingHr?.let { it to today }

    /** "band resting 58 bpm" in a kept result's extra, back to a number. */
    fun restOf(extra: String): Int? = Regex("band resting (\\d+) bpm").find(extra)?.groupValues?.get(1)?.toIntOrNull()

    // ---- O6

    /** O6: [start] = the average of the first 5 s, [low] = the lowest 5-second average after it (at [lowAt] s), [drop] = start − low. */
    data class Down(val start: Double, val low: Double, val lowAt: Int, val drop: Double)

    fun downshift(perSec: List<Int?>): Down? {
        val first = perSec.take(5).filterNotNull()
        if (first.size < 3) return null
        val start = first.average()
        var low: Pair<Double, Int>? = null
        for (i in 5..perSec.size - 5) {
            val w = perSec.subList(i, i + 5).filterNotNull()
            if (w.size < 3) continue
            val a = w.average()
            if (low == null || a < low.first - 1e-9) low = a to i
        }
        val l = low ?: return null
        return Down(start, l.first, l.second, start - l.first)
    }

    /** The breath guide at second [s] of the downshift: true = breathing in, and the seconds left in this part. */
    fun guide(s: Int): Pair<Boolean, Int> {
        val c = s % (GUIDE_IN + GUIDE_OUT)
        return if (c < GUIDE_IN) true to (GUIDE_IN - c) else false to (GUIDE_IN + GUIDE_OUT - c)
    }

    /** The day's best downshift of each day (the history keeps the same), oldest first. */
    fun dailyBests(results: List<LabResult>, zone: ZoneId): List<Pair<LocalDate, Double>> =
        results.filter { it.key == KEY_DOWN }.groupBy { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() }
            .map { (d, rs) -> d to rs.maxOf { it.value } }.sortedBy { it.first }

    // ---- O9

    /**
     * O9's result. [clean] false = nothing shown, [why] says what spoilt it. [rate] = breaths a minute, [peaks] = each breath's
     * second, [trace] = the breathing line at 2 a second (for the chart), [swing] / [noise] = the breath's size against the
     * jitter (the same units).
     */
    data class Chest(
        val clean: Boolean,
        val why: String? = null,
        val rate: Double? = null,
        val peaks: List<Double> = emptyList(),
        val trace: List<Double?> = emptyList(),
        val swing: Double = 0.0,
        val noise: Double = 0.0,
        val cv: Double? = null,
        val seconds: Double = 0.0,
    )

    /** One accelerometer sample: seconds from the start and the three axes (m/s²). */
    data class Acc(val s: Double, val x: Float, val y: Float, val z: Float)

    const val MOVED = "You moved: lie still with the phone flat on your chest and try again."
    const val TOO_FEW = "Fewer than 4 breaths were clear in the trace: nothing shown. Lie still, breathe normally and try again."
    const val UNEVEN = "The breaths in the trace were too uneven to count with confidence: nothing shown. Lie still and try again."
    const val FAINT = "The breathing movement was too small against the phone's own jitter: nothing shown. Lay the phone flat on your chest, not your belly or the bed."
    const val SHORT = "Under 30 seconds of the motion sensor: nothing shown."

    /**
     * O9, written out: the samples are averaged into 0.1-second bins (an empty bin keeps the last value); a sample more than
     * 1.5 m/s² off the median size of the phone's acceleration (gravity) = a move. Each axis loses its slow drift (a centred
     * 10-second moving average); the breathing line is the drift-free motion along its main direction (the first principal
     * axis of the three axes: on a chest, breathing tilts the phone more than it lifts it, so this direction carries both),
     * smoothed by a centred 0.5-second moving average. A breath = a peak at least 1.5 s from a higher one, standing out from
     * its surroundings (its prominence) by at least half the line's middle-half range. Clean only with 4 breaths or more, the
     * gaps between breaths varying by 35 % or less (coefficient of variation) and the median prominence at least 3 times the
     * jitter (the root mean square of what the smoothing took out). Rate = (breaths − 1) × 60 ÷ seconds from the first to the last.
     */
    fun chest(samples: List<Acc>): Chest {
        if (samples.size < 2 || samples.last().s - samples.first().s < 30.0) return Chest(false, SHORT)
        val mags = samples.map { sqrt((it.x * it.x + it.y * it.y + it.z * it.z).toDouble()) }
        val g = HeartMath.median(mags) ?: return Chest(false, SHORT)
        if (mags.any { abs(it - g) > 1.5 }) return Chest(false, MOVED)
        val t0 = samples.first().s
        val n = ((samples.last().s - t0) * 10).toInt() + 1
        val bx = DoubleArray(n); val by = DoubleArray(n); val bz = DoubleArray(n); val bc = IntArray(n)
        for (a in samples) {
            val i = ((a.s - t0) * 10).toInt().coerceIn(0, n - 1)
            bx[i] += a.x.toDouble(); by[i] += a.y.toDouble(); bz[i] += a.z.toDouble(); bc[i]++
        }
        val first = (0 until n).first { bc[it] > 0 }
        var lx = bx[first] / bc[first]
        var ly = by[first] / bc[first]
        var lz = bz[first] / bc[first]
        for (i in 0 until n) {
            if (bc[i] > 0) { bx[i] /= bc[i]; by[i] /= bc[i]; bz[i] /= bc[i]; lx = bx[i]; ly = by[i]; lz = bz[i] }
            else { bx[i] = lx; by[i] = ly; bz[i] = lz }
        }
        val dx = detrend(bx, 50); val dy = detrend(by, 50); val dz = detrend(bz, 50)
        val u = mainAxis(dx, dy, dz)
        val raw = DoubleArray(n) { dx[it] * u[0] + dy[it] * u[1] + dz[it] * u[2] }
        val sm = movingAvg(raw, 2)
        var se = 0.0
        for (i in 0 until n) se += (raw[i] - sm[i]) * (raw[i] - sm[i])
        val noise = sqrt(se / n)
        val sorted = sm.sorted()
        val iqr = sorted[(n * 3) / 4] - sorted[n / 4]
        val peaks = peaks(sm, 0.5 * iqr, 15)
        val trace = (0 until n step 5).map { sm[it] }
        val secs = (n - 1) / 10.0
        val swing = HeartMath.median(peaks.map { it.second }) ?: 0.0
        val at = peaks.map { it.first / 10.0 }
        if (peaks.size < 4) return Chest(false, TOO_FEW, peaks = at, trace = trace, swing = swing, noise = noise, seconds = secs)
        val gaps = at.zipWithNext { a, b -> b - a }
        val mean = gaps.average()
        val sd = sqrt(gaps.sumOf { (it - mean) * (it - mean) } / gaps.size)
        val cv = if (mean > 0) sd / mean else 1.0
        if (cv > 0.35) return Chest(false, UNEVEN, peaks = at, trace = trace, swing = swing, noise = noise, cv = cv, seconds = secs)
        if (swing < 3 * noise) return Chest(false, FAINT, peaks = at, trace = trace, swing = swing, noise = noise, cv = cv, seconds = secs)
        val rate = (at.size - 1) * 60.0 / (at.last() - at.first())
        return Chest(true, null, round1(rate), at, trace, swing, noise, cv, secs)
    }

    /** [v] minus its centred moving average over 2 × [half] + 1 bins (shorter at the ends). */
    fun detrend(v: DoubleArray, half: Int): DoubleArray {
        val m = movingAvg(v, half)
        return DoubleArray(v.size) { v[it] - m[it] }
    }

    /** The centred moving average over 2 × [half] + 1 values (shorter at the ends). */
    fun movingAvg(v: DoubleArray, half: Int): DoubleArray {
        val n = v.size
        val pre = DoubleArray(n + 1)
        for (i in 0 until n) pre[i + 1] = pre[i] + v[i]
        return DoubleArray(n) { i ->
            val a = max(0, i - half); val b = min(n - 1, i + half)
            (pre[b + 1] - pre[a]) / (b - a + 1)
        }
    }

    /** The direction the three drift-free axes move most along (the covariance matrix's first eigenvector, by power iteration). */
    fun mainAxis(x: DoubleArray, y: DoubleArray, z: DoubleArray): DoubleArray {
        val c = Array(3) { DoubleArray(3) }
        val a = arrayOf(x, y, z)
        for (i in 0..2) for (j in 0..2) { var s = 0.0; for (k in x.indices) s += a[i][k] * a[j][k]; c[i][j] = s }
        var v = doubleArrayOf(1.0, 1.0, 1.0)
        repeat(50) {
            val w = DoubleArray(3) { i -> c[i][0] * v[0] + c[i][1] * v[1] + c[i][2] * v[2] }
            val len = sqrt(w[0] * w[0] + w[1] * w[1] + w[2] * w[2])
            if (len < 1e-12) return doubleArrayOf(0.0, 0.0, 1.0)
            v = DoubleArray(3) { w[it] / len }
        }
        return v
    }

    /** Peaks of [v]: (index, prominence) with prominence ≥ [minProm], each at least [gap] bins from a higher kept one. */
    fun peaks(v: DoubleArray, minProm: Double, gap: Int): List<Pair<Int, Double>> {
        val n = v.size
        val cand = ArrayList<Pair<Int, Double>>()
        for (i in 1 until n - 1) {
            if (!(v[i] > v[i - 1] && v[i] >= v[i + 1])) continue
            var lmin = v[i]; var j = i - 1
            while (j >= 0 && v[j] <= v[i]) { lmin = min(lmin, v[j]); j-- }
            var rmin = v[i]; var k = i + 1
            while (k < n && v[k] <= v[i]) { rmin = min(rmin, v[k]); k++ }
            val prom = v[i] - max(lmin, rmin)
            if (prom >= minProm && prom > 0) cand += i to prom
        }
        val kept = ArrayList<Pair<Int, Double>>()
        for (p in cand.sortedByDescending { v[it.first] }) if (kept.none { abs(it.first - p.first) < gap }) kept += p
        return kept.sortedBy { it.first }
    }

    // ---- U8

    /** The check-up day of a month by the rule ("sat1" = the first Saturday; "1".."28" = that day of the month). */
    fun planned(month: YearMonth, rule: String?): LocalDate {
        val d = rule?.toIntOrNull()?.takeIf { it in 1..28 }
        return if (d != null) month.atDay(d) else month.atDay(1).with(TemporalAdjusters.firstInMonth(DayOfWeek.SATURDAY))
    }

    /** "2026-12:2026-12-06" = December's check-up moved to the 6th; null when this month's day was not moved. */
    fun moved(month: YearMonth, pref: String?): LocalDate? {
        val p = pref?.split(':') ?: return null
        if (p.size != 2 || p[0] != month.toString()) return null
        return try { LocalDate.parse(p[1]) } catch (_: Exception) { null }
    }

    /** This month's check-up day: moved, else planned. */
    fun dayOf(month: YearMonth, rule: String?, movedPref: String?): LocalDate = moved(month, movedPref) ?: planned(month, rule)

    /** True when [today] is a check-up day (this month's, or last month's moved into this one). */
    fun isDay(today: LocalDate, rule: String?, movedPref: String?): Boolean {
        val m = YearMonth.from(today)
        return dayOf(m, rule, movedPref) == today || dayOf(m.minusMonths(1), rule, movedPref) == today
    }

    /** The next check-up day on or after [today]. */
    fun next(today: LocalDate, rule: String?, movedPref: String?): LocalDate {
        val m = YearMonth.from(today)
        val prev = dayOf(m.minusMonths(1), rule, movedPref)
        if (!prev.isBefore(today)) return prev
        val d = dayOf(m, rule, movedPref)
        return if (!d.isBefore(today)) d else dayOf(m.plusMonths(1), rule, movedPref)
    }

    /** The pref that moves [today]'s check-up to tomorrow. */
    fun moveToTomorrow(today: LocalDate, rule: String?, movedPref: String?): String {
        val m = YearMonth.from(today)
        val month = if (dayOf(m, rule, movedPref) == today) m else m.minusMonths(1)
        return "$month:${today.plusDays(1)}"
    }

    /** One step's value on a date: the lab key's last result that day, the waist typed that day, the day's last weigh-in. */
    fun stepValue(step: CheckupStep, date: LocalDate, zone: ZoneId, lab: List<LabResult>, waists: List<Pair<LocalDate, Double>>, weighs: List<ScaleWeighIn>): Double? =
        when (step.id) {
            "waist" -> waists.lastOrNull { it.first == date }?.second
            "weight" -> weighs.filter { Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == date }.maxByOrNull { it.t }?.kg
            else -> step.key?.let { k -> lab.filter { it.key == k && Instant.ofEpochMilli(it.t).atZone(zone).toLocalDate() == date }.maxByOrNull { it.t }?.value }
        }

    /** The ids of the steps done on [date]. */
    fun done(date: LocalDate, zone: ZoneId, lab: List<LabResult>, waists: List<Pair<LocalDate, Double>>, weighs: List<ScaleWeighIn>): Set<String> =
        CheckupSteps.list.filter { stepValue(it, date, zone, lab, waists, weighs) != null }.map { it.id }.toSet()

    /** Lower / higher / about the same, by the step's own small band; nothing judged. */
    fun direction(now: Double, then: Double, near: Double): String = when {
        abs(now - then) < near -> "about the same"
        now < then -> "lower"
        else -> "higher"
    }

    /** The minutes asleep last night ([today]'s night) against the median of the 14 nights before it (from 5): minutes short, or null. */
    fun shortNight(days: List<DayRec>, today: LocalDate): Int? {
        val last = days.firstOrNull { it.date == today }?.night?.asleep ?: return null
        val before = days.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(14)) }.mapNotNull { it.night?.asleep?.toDouble() }
        if (before.size < 5) return null
        val usual = HeartMath.median(before) ?: return null
        val short = (usual - last).roundToInt()
        return if (short >= 60) short else null
    }

    /** The card shows on the day while steps are left, until 14:00 unless one is done already. */
    fun cardShows(isDay: Boolean, doneCount: Int, minuteOfDay: Int): Boolean =
        isDay && doneCount < CheckupSteps.list.size && (minuteOfDay < 14 * 60 || doneCount > 0)

    // ---- the kept file

    fun parseCheckups(text: String): List<Checkup> = text.lineSequence().mapNotNull { l ->
        val p = l.trim().split(',')
        if (p.isEmpty() || p[0].isBlank()) return@mapNotNull null
        val d = try { LocalDate.parse(p[0]) } catch (_: Exception) { return@mapNotNull null }
        Checkup(d, p.drop(1).filter { it.isNotBlank() }.toSet())
    }.toList().distinctBy { it.date }.sortedBy { it.date }

    fun formatCheckups(l: List<Checkup>): String = l.sortedBy { it.date }.joinToString("") { c -> (listOf(c.date.toString()) + c.done.sorted()).joinToString(",") + "\n" }

    /** [list] with [date]'s line set to [done] (added when new). */
    fun upsert(list: List<Checkup>, date: LocalDate, done: Set<String>): List<Checkup> =
        (list.filter { it.date != date } + Checkup(date, done)).sortedBy { it.date }

    const val KEY_MORNING = "lab.morning"
    const val KEY_DOWN = "lab.downshift"
    const val KEY_OUT = "lab.breathOut"
    const val KEY_CHEST = "lab.chestBreath"
    /** Lab prefs of U8: the day rule and this month's move. */
    const val U8_DAY = "u8.day"
    const val U8_MOVED = "u8.moved"
}

/** U8: one step of the check-up routine: [route] opens it, [key] = the lab result that marks it done (null: waist / weight). */
data class CheckupStep(val id: String, val name: String, val what: String, val mins: Int, val route: String, val key: String?, val near: Double, val unit: String)

/** U8: the routine's steps in order (4.12: Q3's six strength benchmarks after the step test). */
object CheckupSteps {
    val list: List<CheckupStep> = listOf(
        CheckupStep("morning", "Morning check", "3 minutes sitting still", 5, "test:morning", Checks.KEY_MORNING, 2.0, "bpm"),
        CheckupStep("standup", "Stand-up test", "2 minutes lying, then stand", 4, "test:standup", "lab.standup", 3.0, "bpm"),
        CheckupStep("steptest", "Step test", "3 minutes stepping, then sit", 5, "test:steptest", "lab.stepTest", 3.0, "bpm"),
    ) + Benchmarks.CHECKUP + listOf( // 4.12 Q3: the six strength benchmarks join after the step test
        CheckupStep("waist", "Waist", "a tape round your waist", 2, "weight", null, 0.5, "cm"),
        CheckupStep("weight", "Weight", "on your scale", 2, "weight", null, 0.3, "kg"),
    )
    val minutes: Int get() = list.sumOf { it.mins }
}

/** U8: a kept check-up day and the steps done on it. */
data class Checkup(val date: LocalDate, val done: Set<String>)

data class ChecksUi(
    val ready: Boolean = false,
    /** U8: every check-up day kept, oldest first. */
    val checkups: List<Checkup> = emptyList(),
)

sealed interface ChecksCmd {
    /** Delete all data (Settings > Band and data) removed filesDir/checks: drop this part's live state. */
    data object Cleared : ChecksCmd
}

// ---------------------------------------------------------------- O1 morning check

data class MorningRun(
    override val kind: String = "morning",
    val secs: Int = 0,
    val total: Int = Checks.MORNING_S,
    val bpm: Int? = null,
    val trace: List<Int?> = emptyList(),
    /** The lowest 60-second average so far (from 60 s) and where it starts. */
    val low: Double? = null,
    val lowAt: Int? = null,
    /** The band's resting figure and its day. */
    val rest: Int? = null,
    val restDate: LocalDate? = null,
    val startMin: Int = 0,
    val usualMin: Int? = null,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun {
    val offBy: Int? get() = Checks.offBy(startMin, usualMin)
    val notMorning: Boolean get() = startMin >= Checks.MORNING_END
    val gap: Double? get() = if (low != null && rest != null) low - rest else null
}

class MorningTest(private val env: LabEnv, private val zone: ZoneId = ZoneId.systemDefault()) : LabTest {
    override val kind = "morning"
    private var started = false
    private var stopped = false
    private var t0 = 0L
    private var now = 0L
    private val reads = ArrayList<Pair<Long, Int>>()
    private var rest: Pair<Int, LocalDate>? = null
    private var startMin = 0
    private var usual: Int? = null

    override val done: Boolean get() = started && (stopped || now - t0 >= Checks.MORNING_S * 1000L)

    override fun start(t: Long) {
        started = true; t0 = t; now = t
        rest = Checks.bandRest(env.ui(), Instant.ofEpochMilli(t).atZone(zone).toLocalDate())
        startMin = Checks.minuteOf(t, zone)
        usual = Checks.usualStart(env.results(), zone)
        env.say("Sit still for three minutes")
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
    }

    override fun onTick(t: Long) {
        now = max(now, t)
        if (!said && now - t0 >= Checks.MORNING_S * 1000L) { said = true; env.buzz(longArrayOf(0, 150)); env.say("Done") }
    }

    private var said = false
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): MorningRun {
        val secs = ((now - t0) / 1000).toInt().coerceIn(0, Checks.MORNING_S)
        val trace = HeartMath.perSecond(reads, t0, min(secs + 1, Checks.MORNING_S)).toList()
        val low = Checks.lowestMinute(trace)
        val full = now - t0 >= Checks.MORNING_S * 1000L
        val problem = when {
            !done -> null
            !full -> "Stopped before 3 minutes: nothing kept. Each check needs the same 3 minutes so days compare."
            low == null -> "Too few readings: no minute had the band's heart rate in 50 of its 60 seconds. Keep the band snug and try again."
            else -> null
        }
        return MorningRun(
            secs = secs, bpm = reads.lastOrNull()?.second, trace = trace,
            low = low?.first?.let { Checks.round1(it) }, lowAt = low?.second, rest = rest?.first, restDate = rest?.second,
            startMin = startMin, usualMin = usual, problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val low = r.low ?: return emptyList()
        if (r.problem != null) return emptyList()
        val extra = listOfNotNull(
            r.rest?.let {
                val day0 = Instant.ofEpochMilli(t0).atZone(zone).toLocalDate()
                "band resting $it bpm" + (r.restDate?.takeIf { d -> d != day0 }?.let { d -> " from ${Fmt.date(d, day0)}" } ?: "")
            },
            "at ${Fmt.clock(r.startMin)}",
            if (r.notMorning) "not morning" else null,
            r.offBy?.let { "${Fmt.dur(abs(it))} ${if (it > 0) "later" else "earlier"} than usual" },
        ).joinToString("; ").replace(' ', ' ').replace(",", "")
        return listOf(LabResult(env.now(), Checks.KEY_MORNING, low, extra))
    }
}

// ---------------------------------------------------------------- O6 one-minute downshift

data class DownRun(
    override val kind: String = "downshift",
    val secs: Int = 0,
    val total: Int = Checks.DOWN_S,
    val bpm: Int? = null,
    val trace: List<Int?> = emptyList(),
    val start: Double? = null,
    val low: Double? = null,
    val lowAt: Int? = null,
    val drop: Double? = null,
    val readings: Int = 0,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun {
    val breathingIn: Boolean get() = Checks.guide(secs).first
    val partLeft: Int get() = Checks.guide(secs).second
}

class DownTest(private val env: LabEnv) : LabTest {
    override val kind = "downshift"
    private var started = false
    private var stopped = false
    private var t0 = 0L
    private var now = 0L
    private val reads = ArrayList<Pair<Long, Int>>()

    override val done: Boolean get() = started && (stopped || now - t0 >= Checks.DOWN_S * 1000L)

    override fun start(t: Long) {
        started = true; t0 = t; now = t
        env.say("Breathe in for four, out slowly for six")
    }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
    }

    override fun onTick(t: Long) { now = max(now, t) }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): DownRun {
        val secs = ((now - t0) / 1000).toInt().coerceIn(0, Checks.DOWN_S)
        val trace = HeartMath.perSecond(reads, t0, min(secs + 1, Checks.DOWN_S)).toList()
        val d = Checks.downshift(trace)
        val n = trace.count { it != null }
        val full = now - t0 >= Checks.DOWN_S * 1000L
        val problem = when {
            !done -> null
            !full -> "Stopped before the minute was up: nothing kept."
            n < Checks.DOWN_NEED || d == null -> "The band sent its heart rate in only $n of the 60 seconds (45 needed): nothing kept. Keep the band snug and try again."
            else -> null
        }
        return DownRun(
            secs = secs, bpm = reads.lastOrNull()?.second, trace = trace, start = d?.start, low = d?.low, lowAt = d?.lowAt,
            drop = d?.drop, readings = n, problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        if (r.problem != null || r.drop == null || !r.done) return emptyList()
        val extra = "from ${r.start!!.roundToInt()} to ${r.low!!.roundToInt()} bpm; lowest at ${r.lowAt} s"
        return listOf(LabResult(env.now(), Checks.KEY_DOWN, Checks.round1(r.drop), extra))
    }
}

// ---------------------------------------------------------------- O8 slow breath out

enum class OutPhase { NORMAL, READY, OUT, DONE }

data class OutRun(
    override val kind: String = "breathout",
    val phase: OutPhase = OutPhase.NORMAL,
    /** Normal breaths tapped (0 to 3). */
    val taps: Int = 0,
    /** Seconds of the slow breath out so far (one decimal). */
    val seconds: Double = 0.0,
    val capped: Boolean = false,
    val bpm: Int? = null,
    /** The band's heart rate during the slow breath out, one a second. */
    val trace: List<Int?> = emptyList(),
    val hrStart: Int? = null,
    val hrLow: Int? = null,
    val hrEnd: Int? = null,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun

class BreathOutTest(private val env: LabEnv) : LabTest {
    override val kind = "breathout"
    private var started = false
    private var stopped = false
    private var now = 0L
    private var phase = OutPhase.NORMAL
    private var taps = 0
    private var outT = 0L
    private var endT = 0L
    private val reads = ArrayList<Pair<Long, Int>>()

    override val done: Boolean get() = started && (stopped || phase == OutPhase.DONE)

    override fun start(t: Long) { started = true; now = t }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
        cap()
    }

    override fun onTick(t: Long) { now = max(now, t); cap() }

    private fun cap() {
        if (phase == OutPhase.OUT && now - outT >= Checks.OUT_CAP_S * 1000L) { endT = outT + Checks.OUT_CAP_S * 1000L; phase = OutPhase.DONE }
    }

    /** "tap": the end of a normal breath out (three), then the start of the slow one, then its end. */
    override fun act(what: String) {
        if (what != "tap" || done) return
        now = max(now, env.now())
        when (phase) {
            OutPhase.NORMAL -> { taps++; if (taps >= 3) phase = OutPhase.READY }
            OutPhase.READY -> { phase = OutPhase.OUT; outT = now; env.buzz(longArrayOf(0, 80)) }
            OutPhase.OUT -> { endT = max(now, outT); phase = OutPhase.DONE; env.buzz(longArrayOf(0, 80)) }
            OutPhase.DONE -> {}
        }
    }

    override fun stop(t: Long) { now = max(now, t); stopped = true }

    /** Taps come through [act] with the time the screen saw last; a test feeds the clock with [onTick] first. */
    override fun view(): OutRun {
        val end = if (phase == OutPhase.DONE) endT else now
        val secs = if (phase == OutPhase.OUT || phase == OutPhase.DONE) ((end - outT) / 100).toInt() / 10.0 else 0.0
        val n = if (phase == OutPhase.OUT || phase == OutPhase.DONE) ((end - outT) / 1000).toInt() + 1 else 0
        val trace = if (n > 0) HeartMath.perSecond(reads, outT, min(n, Checks.OUT_CAP_S + 1)).toList() else emptyList()
        val vals = trace.filterNotNull()
        val capped = phase == OutPhase.DONE && endT - outT >= Checks.OUT_CAP_S * 1000L
        val problem = when {
            !done -> null
            phase != OutPhase.DONE -> "Stopped before the slow breath out ended: nothing kept."
            secs < Checks.OUT_MIN_S -> "Under 3 seconds: that looks like a slip of the finger. Nothing kept."
            else -> null
        }
        return OutRun(
            phase = phase, taps = taps, seconds = secs, capped = capped, bpm = reads.lastOrNull()?.second, trace = trace,
            hrStart = trace.take(3).filterNotNull().firstOrNull(), hrLow = vals.minOrNull(), hrEnd = trace.takeLast(3).filterNotNull().lastOrNull(),
            problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        if (r.problem != null || !r.done) return emptyList()
        val heart = if (r.hrStart != null) "heart ${r.hrStart} at the start; lowest ${r.hrLow}; ${r.hrEnd} at the end" else "no heart readings"
        return listOf(LabResult(env.now(), Checks.KEY_OUT, r.seconds, heart + if (r.capped) "; reached the 2-minute cap" else ""))
    }
}

// ---------------------------------------------------------------- O9 breaths a minute, phone on your chest

data class ChestRun(
    override val kind: String = "chestbreath",
    val secs: Int = 0,
    val total: Int = Checks.CHEST_S,
    val bpm: Int? = null,
    /** The band's heart rate, one a second (empty without the band). */
    val heart: List<Int?> = emptyList(),
    /** The count, worked out when the minute ends. */
    val res: Checks.Chest? = null,
    val moved: Boolean = false,
    val problem: String? = null,
    val done: Boolean = false,
) : LabRun

class ChestTest(private val env: LabEnv) : LabTest {
    override val kind = "chestbreath"
    override val sensors = intArrayOf(Sensor.TYPE_ACCELEROMETER)
    override val rateUs = Checks.CHEST_RATE_US
    private var started = false
    private var stopped = false
    private var t0 = 0L
    private var now = 0L
    private var ns0 = -1L
    private val acc = ArrayList<Checks.Acc>()
    private val reads = ArrayList<Pair<Long, Int>>()
    private var res: Checks.Chest? = null

    override val done: Boolean get() = started && (stopped || now - t0 >= Checks.CHEST_S * 1000L)

    override fun start(t: Long) { started = true; t0 = t; now = t; env.say("Lie still and breathe normally") }

    override fun onBpm(t: Long, bpm: Int, rr: List<Int>) {
        now = max(now, t)
        if (bpm in 25..240) reads += t to bpm
    }

    override fun onSensor(type: Int, tNs: Long, v: FloatArray) {
        if (type != Sensor.TYPE_ACCELEROMETER || v.size < 3 || done) return
        if (ns0 < 0) ns0 = tNs
        acc += Checks.Acc((tNs - ns0) / 1e9, v[0], v[1], v[2])
    }

    override fun onTick(t: Long) { now = max(now, t) }
    override fun stop(t: Long) { now = max(now, t); stopped = true }

    override fun view(): ChestRun {
        val secs = ((now - t0) / 1000).toInt().coerceIn(0, Checks.CHEST_S)
        if (done && res == null && now - t0 >= Checks.CHEST_S * 1000L) res = Checks.chest(acc)
        val r = res
        val problem = when {
            !done -> null
            now - t0 < Checks.CHEST_S * 1000L -> "Stopped before the minute was up: nothing counted."
            r != null && !r.clean -> r.why
            else -> null
        }
        return ChestRun(
            secs = secs, bpm = reads.lastOrNull()?.second,
            heart = if (reads.isEmpty()) emptyList() else HeartMath.perSecond(reads, t0, min(secs + 1, Checks.CHEST_S)).toList(),
            res = r, problem = problem, done = done,
        )
    }

    override fun results(): List<LabResult> {
        val r = view()
        val c = r.res ?: return emptyList()
        if (!c.clean || r.problem != null) return emptyList()
        val hr = r.heart.filterNotNull()
        val extra = "${c.peaks.size} breaths in ${Fmt.num(c.peaks.last() - c.peaks.first(), 1)} s; counted by the phone" +
            if (hr.isNotEmpty()) "; heart ${hr.min()} to ${hr.max()} bpm" else ""
        return listOf(LabResult(env.now(), Checks.KEY_CHEST, c.rate!!, extra))
    }
}

// ---------------------------------------------------------------- registry, numbers, words

/** Which class runs O1, O6, O8, O9, U8 ([KINDS] are listed in Heart tests > Checks); [BAND] = need the band's live heart rate. */
object ChecksTests {
    val KINDS: List<LabKind> = listOf(
        LabKind("morning", "O1", "Morning check", "Sit at the same time each morning: your lowest minute of heart rate beside the band's resting figure", "3 minutes · band", Checks.KEY_MORNING),
        LabKind("downshift", "O6", "One-minute downshift", "Bring your heart rate down as far as you can in 60 seconds with slow breaths out", "1 minute · band", Checks.KEY_DOWN),
        LabKind("breathout", "O8", "Slow breath out", "Three normal breaths, then one breath out as slowly as you can", "about 1 minute · band", Checks.KEY_OUT),
        LabKind("chestbreath", "O9", "Breaths a minute", "Lie down with the phone on your chest: it counts each breath while the band shows your heart", "1 minute · phone, band if linked", Checks.KEY_CHEST),
        LabKind("checkup", "U8", "Check-up day", "Once a month on a rested morning: the checks in one guided routine, then against now", "about ${CheckupSteps.minutes} minutes · band + phone", null),
    )
    val IDS: Set<String> get() = KINDS.map { it.id }.toSet()
    val BAND: Set<String> = setOf("morning", "downshift", "breathout")

    fun create(kind: String, env: LabEnv, arg: String): LabTest? = when (kind) {
        "morning" -> MorningTest(env)
        "downshift" -> DownTest(env)
        "breathout" -> BreathOutTest(env)
        "chestbreath" -> ChestTest(env)
        else -> null
    }
}

/** O1, O6, O8, O9's kept numbers (each with a history). */
object ChecksMetrics {
    val all: List<SeriesDef> = listOf(
        SeriesDef(Checks.KEY_MORNING, "Morning check", "bpm", Fam.BODY, false, "the lowest one-minute average of your band's live heart rate in 3 minutes sitting, kept beside the band's resting figure from the night", 1, lab = true),
        SeriesDef(Checks.KEY_DOWN, "Downshift", "bpm", Fam.BODY, true, "the beats your heart rate dropped in one minute of slow breaths out: the first 5 seconds' average minus the lowest 5 seconds after; the day's best", 1, lab = true),
        SeriesDef(Checks.KEY_OUT, "Slow breath out", "s", Fam.BODY, true, "the seconds of one breath out as slow as you can, from your tap at its start to your tap at its end", 1, lab = true),
        SeriesDef(Checks.KEY_CHEST, "Breaths a minute (phone)", "/min", Fam.BODY, null, "your breaths a minute counted by the phone's motion sensor on your chest while lying still for a minute", 1, lab = true),
    )
    /** Keys whose day value (history) is the day's average / highest / lowest result instead of the day's last ([LabMetrics.byDay]). */
    val AVG: Set<String> = emptySet()
    val BEST_HIGH: Set<String> = setOf(Checks.KEY_DOWN)
    val BEST_LOW: Set<String> = emptySet()
}

object ChecksText {
    const val PRIVACY = "Heart checks (4.11): the results of the morning check, the one-minute downshift, the slow breath out and the " +
        "chest breathing count stay on this phone with every other test result (lab.csv, in the app's private storage, until you " +
        "delete them); the check-up days you kept and the steps done on each stay in filesDir/checks. The phone's motion readings " +
        "for the breathing count are used for that minute only and not kept. All of it goes with Delete all history. Nothing of it " +
        "leaves the phone."
    val CARDS: Map<String, Src> = mapOf("Check-up day" to Src.WORKED)
    val NO_SUM: Map<String, String> = mapOf("Check-up day" to "a count of the routine's steps done today; nothing is worked out in its line")
    val FEATURES: Map<String, String> = mapOf(
        "Once a month, the home checks in one routine" to "a guided routine of the home checks, kept by date",
        "Each check-up's numbers set against" to "a comparison of check-up days, in words, with no verdict",
    )
    val NUMS: List<Num> = listOf(
        Num("morningCheck", Src.WORKED, listOf("The lowest minute of your heart rate in 3 minutes sitting"),
            "Not the band's resting heart rate, which comes from the night: a short sit at your own hour, set beside it.",
            "Coffee, talking, a full bladder, another chair or another hour move it; days compare only at the same hour and posture.",
            keys = listOf("Morning check")),
        Num("downshift", Src.WORKED, listOf("The beats your heart rate dropped in one minute"),
            "Not a fitness or health score: how far slow breathing brought your heart rate down this minute.",
            "A high start (after climbing stairs or coffee) leaves more room to drop, and the band's readings lag a few seconds.",
            keys = listOf("Downshift")),
        Num("breathOut", Src.WORKED, listOf("The seconds of one breath out as slow as you can"),
            "Not a lung test: your own tap at the start and at the end of one breath out, timed by the phone.",
            "It depends on how full the breath in was and on when you tap; one try is one try.",
            keys = listOf("Slow breath out")),
        Num("chestBreath", Src.PHONE, listOf("Your breaths a minute counted by the phone"),
            "Not the band's breathing rate, which it works out while you sleep: a minute's count awake, lying down.",
            "Talking, moving or the phone sliding spoil the trace; then nothing is shown rather than a guess.",
            keys = listOf("Breaths a minute (phone)")),
    )
}

// ---------------------------------------------------------------- the part (U8's kept days)

object ChecksPart : OutPart {
    @Volatile private var dir: File? = null
    private var lastAt = 0L

    override fun init(app: Context) {
        val d = File(app.filesDir, "checks")
        dir = d
        val kept = try { File(d, FILE).takeIf { it.exists() }?.zText()?.let(Checks::parseCheckups).orEmpty() } catch (_: Exception) { emptyList() }
        Out.set { it.copy(checks = it.checks.copy(ready = true, checkups = kept)) }
    }

    /** Once a minute: on a check-up day with a step done, today's line in checkups.csv follows the steps done. */
    override fun onSecond(now: Long, s: UiState) {
        if (now - lastAt < 60_000L) return
        lastAt = now
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        if (!Checks.isDay(today, s.lab.prefs[Checks.U8_DAY], s.lab.prefs[Checks.U8_MOVED])) return
        val done = Checks.done(today, zone, s.lab.results, s.out.scale.waists, s.out.scale.weighIns)
        if (done.isEmpty()) return
        val list = Out.state.checks.checkups
        if (list.firstOrNull { it.date == today }?.done == done) return
        val next = Checks.upsert(list, today, done)
        Out.set { it.copy(checks = it.checks.copy(checkups = next)) }
        dir?.let { write(it, next) }
    }

    override fun cmd(c: OutCmd) {
        if (c !is OutCmd.Checks) return
        when (c.c) {
            ChecksCmd.Cleared -> { lastAt = 0L; Out.set { it.copy(checks = ChecksUi(ready = true)) } }
        }
    }

    private fun write(d: File, l: List<Checkup>) {
        try {
            d.mkdirs()
            val tmp = File(d, "$FILE.tmp")
            SafeIo.writeAtomic(File(d, FILE), (Checks.formatCheckups(l)).toByteArray(), tmp)
        } catch (_: Exception) {}
    }

    private const val FILE = "checkups.csv"
}
