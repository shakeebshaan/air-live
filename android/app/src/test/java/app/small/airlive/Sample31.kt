package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3.1's made-up history for the renders and the demo clip (never a real person's data): about 400 invented days up to
 * 2.0's sample day (Sunday 6 Dec, 19:30), the last 35 of them minute by minute: nights from about 23:00, a walk to work
 * and back on weekdays, a run every few days, a still-but-racing patch most weekday afternoons and the band charging
 * most evenings. One off-day episode (2-3 Dec) settles two days later.
 */
object Sample31 {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private fun noise(i: Int) = fract(sin(i * 12.9898f) * 43758.547f).toDouble()
    private fun at(d: LocalDate, min: Int): Instant = d.atStartOfDay(zone).toInstant().plusSeconds(min * 60L)
    private val nowMin = 19 * 60 + 30
    private val syncedMin = nowMin - 9
    private fun seed(d: LocalDate) = d.toEpochDay().toInt()
    private val offDays = setOf(today.minusDays(4), today.minusDays(3))
    private fun runDay(d: LocalDate) = d == today || (seed(d) % 3 == 0 && d.dayOfWeek != DayOfWeek.SUNDAY)
    private fun weekend(d: LocalDate) = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY

    /**
     * Round 5 P-89: one story per day. The evening run the phone's trail caught at 18:50 (Sample32 draws it) on a day the
     * band logged no workout: its seconds, else null. Its minutes are in the band's day too, so WORKOUTS counts them.
     */
    internal fun trailRunSecs(d: LocalDate): Int? {
        val k = (today.toEpochDay() - d.toEpochDay()).toInt()
        return if (k in 1..13 && k % 2 == 0 && !runDay(d)) 1800 - k * 12 else null
    }

    /** Round 5 P-89: the recovery taken at 19:30 on [d] (Sample3.recoveries), whose effort the band's minutes carry. */
    private fun recoveryOn(d: LocalDate): RecoveryResult? = Sample3.recoveries.firstOrNull { Instant.ofEpochSecond(it.at).atZone(zone).toLocalDate() == d }

    // P-10 (critic round 1): today's resting heart rate and last night are the band day's own (Sample.history), so the
    // Heart and Sleep tabs (the day) and Trends and the dashboard (the history) read one record and show one value
    private fun rest(d: LocalDate): Double {
        if (d == today) return Sample.history.restingHr!!.toDouble()
        val k = seed(d)
        // round 4 P-73: whole bpm, as the band writes a resting rate (a decimal one never matched the header's rounding)
        return Math.round(58 + 2.2 * sin(k / 9.0) + 2.0 * (noise(k) - 0.5) - java.time.temporal.ChronoUnit.DAYS.between(LocalDate.of(2025, 11, 1), d) * 0.004 + (if (d in offDays) 7.0 else 0.0)).toDouble()
    }
    private fun hrv(d: LocalDate): Double {
        val k = seed(d)
        return 44 + 5 * sin(k / 11.0 + 1) + 6 * (noise(k + 3) - 0.5) + (if (d in offDays) -14.0 else 0.0)
    }

    /** The night that ended on [d]: in bed from about 23:00 (an hour later on weekend nights), 6.5-8 h. */
    private fun night(d: LocalDate): Sleep {
        if (d == today) Sample.history.let { b ->
            return Sleep(b.sleepStart!!, b.sleepEnd!!, b.sleepMin!!, b.deepMin, b.lightMin, b.remMin, b.awakeMin)
        }
        val k = seed(d)
        val prev = d.minusDays(1)
        val late = if (prev.dayOfWeek == DayOfWeek.FRIDAY || prev.dayOfWeek == DayOfWeek.SATURDAY) 55 else 0
        val bed = 23 * 60 - 25 + (noise(k + 11) * 55).toInt() + late
        val inBed = 400 + (noise(k + 12) * 85).toInt() + (if (d in offDays) -70 else 0)
        val start = prev.atStartOfDay(zone).toInstant().plusSeconds(bed * 60L)
        val awake = 18 + (noise(k + 13) * 22).toInt()
        val asleep = inBed - awake
        val deep = (asleep * (0.15 + 0.05 * noise(k + 14))).roundToInt()
        val rem = (asleep * (0.20 + 0.05 * noise(k + 15))).roundToInt()
        return Sleep(start, start.plusSeconds(inBed * 60L), asleep, deep, asleep - deep - rem, rem, awake)
    }

    private fun nap(d: LocalDate): Sleep? {
        if (seed(d) % 5 != 1 || d == today) return null
        val s = at(d, 14 * 60 + 10)
        return Sleep(s, s.plusSeconds(38 * 60L), 31)
    }

    /** One invented day minute by minute (up to [upTo] for today). */
    private fun minutes(d: LocalDate, upTo: Int): Minutes {
        val n = Minutes.minutesIn(d, zone)
        val hr = IntArray(n)
        val st = IntArray(n)
        val k = seed(d)
        val r = rest(d)
        val start = d.atStartOfDay(zone).toInstant()
        val sleeps = listOf(night(d), night(d.plusDays(1)))
        val wd = !weekend(d)
        for (i in 0 until minOf(n, upTo)) {
            val t = start.plusSeconds(i * 60L)
            val s = sleeps.firstOrNull { !t.isBefore(it.start) && t.isBefore(it.end) }
            val z = noise(k * 1440 + i)
            when {
                s != null -> {
                    val f = (t.epochSecond - s.start.epochSecond).toDouble() / (s.end.epochSecond - s.start.epochSecond)
                    hr[i] = (r + 3 - 9 * exp(-((f - 0.4) / 0.2) * ((f - 0.4) / 0.2)) + 3 * z).roundToInt()
                }
                i in 20 * 60 + 5 until 20 * 60 + 45 && seed(d) % 4 != 0 -> {} // the band on its charger
                runDay(d) && i in 18 * 60 until 18 * 60 + 40 -> {
                    val f = (i - 18 * 60) / 40.0
                    // 6.0 P-44: never above the run's own high (the workout's 171), so the route and the graph agree
                    hr[i] = (128 + 36 * (1 - exp(-f * 5)) + 8 * sin(f * 9) + 4 * z).roundToInt().coerceAtMost(171)
                    st[i] = 158 + (z * 12).toInt()
                }
                runDay(d) && i in 18 * 60 + 40 until 18 * 60 + 44 -> hr[i] = (160 - (i - 18 * 60 - 40) * 11 + 3 * z).roundToInt()
                // round 5 P-89: today the user walked home after the run (18:44 to 18:58) and has sat since 18:58 (Sample60.STILL_MIN)
                d == today && i in 18 * 60 + 44 until 18 * 60 + 58 -> { hr[i] = (96 + 6 * z).roundToInt(); st[i] = 100 + (z * 16).toInt() }
                d == today && i >= 18 * 60 + 58 -> hr[i] = (Sample60.CALM - 2 + 4 * z).roundToInt()
                // round 5 P-89: the trail's run (Sample32's loop: 128 bpm rising by 40) and the recovery test's effort
                trailRunSecs(d)?.let { i in 18 * 60 + 50 until 18 * 60 + 50 + it / 60 } == true -> {
                    val f = (i - 18 * 60 - 50) * 60.0 / trailRunSecs(d)!!
                    hr[i] = (128 + 40 * f + 4 * z).roundToInt()
                    st[i] = 150 + (z * 12).toInt()
                }
                recoveryOn(d)?.let { i in 19 * 60 + 22 until 19 * 60 + 33 } == true -> {
                    val r = recoveryOn(d)!!
                    hr[i] = when {
                        i < 19 * 60 + 30 -> r.peak - 3 * (19 * 60 + 29 - i)
                        i == 19 * 60 + 30 -> r.peak - r.drop60 / 2
                        i == 19 * 60 + 31 -> r.peak - r.drop60
                        else -> r.peak - r.drop120
                    }
                    if (i < 19 * 60 + 30) st[i] = 160 + (z * 10).toInt()
                }
                (wd && (i in 8 * 60 + 5 until 8 * 60 + 35 || i in 17 * 60 + 20 until 17 * 60 + 50)) || (!wd && i in 10 * 60 until 11 * 60 + 10) -> {
                    hr[i] = (98 + 9 * z).roundToInt()
                    st[i] = 104 + (z * 22).toInt()
                }
                wd && i in 15 * 60 until 15 * 60 + 22 && k % 2 == 0 -> hr[i] = (r + 26 + 5 * z).roundToInt()
                i in 13 * 60 until 13 * 60 + 15 -> { hr[i] = (88 + 6 * z).roundToInt(); st[i] = 70 + (z * 30).toInt() }
                else -> {
                    hr[i] = (69 + 7 * sin(i / 180.0 - 1.2) + 6 * z).roundToInt()
                    st[i] = if (z < 0.55) 0 else ((z - 0.55) * 60).toInt()
                }
            }
        }
        return Minutes(d, hr, st)
    }

    val mins: Map<LocalDate, Minutes> = (34 downTo 0).associate { b ->
        val d = today.minusDays(b.toLong())
        d to minutes(d, if (d == today) syncedMin else Int.MAX_VALUE)
    }

    val days: List<DayRec> = (400 downTo 0).map { b ->
        val d = today.minusDays(b.toLong())
        val k = seed(d)
        val m = mins[d]
        val n = night(d)
        val naps = listOfNotNull(nap(d))
        val dv = m?.let { DayMath.derive(it, rest(d), listOf(n, night(d.plusDays(1))) + naps, zone) }
        val steps = m?.steps?.sum() ?: (8400 + 2600 * sin(k / 6.0) + 1800 * (noise(k + 21) - 0.5) + (if (weekend(d)) 1500 else 0)).roundToInt()
        DayRec(
            d, steps, steps * 0.74, 2250 + steps * 0.035 + 120 * noise(k + 22), null, 12 + 40 * noise(k + 23),
            rest(d), hrv(d), 14.6 + 0.5 * (noise(k + 24) - 0.5) + (if (d in offDays) 1.2 else 0.0),
            0.3 * (noise(k + 25) - 0.5) + (if (d in offDays) 0.6 else 0.0), 95.8 + 0.6 * noise(k + 26), 42.6 + (400 - b) * 0.004, null,
            n, naps,
            dv?.wear ?: (1310 + (noise(k + 27) * 90).toInt()), dv?.beats ?: (98_000L + (noise(k + 28) * 9000).toLong()), dv?.stress,
            dv?.walkSteps ?: (6400 + (noise(k + 29) * 2600).toInt()), dv?.walkBeats ?: ((6400 + (noise(k + 29) * 2600)) / (1.02 + b * 0.0002)).toInt(), dv?.hrAvg,
        )
    }

    val workouts: List<Workout> = (30 downTo 0).map { today.minusDays(it.toLong()) }.filter(::runDay).map { d ->
        val k = seed(d)
        Workout("run", if (d == today) "Evening run" else null, at(d, 18 * 60), at(d, 18 * 60 + 40), avgHr = 152 - (30 - (today.toEpochDay() - d.toEpochDay()).toInt()) / 6 + (noise(k) * 4).toInt(), maxHr = 171, steps = 6300, distanceM = 6400.0, kcal = 430.0)
    }.sortedByDescending { it.start }

    /** 2.0's 30-day tiles with one outlier day (a long hike on 2 Dec), food logged on some days and a weekly weight. */
    val trends: Map<Kind, List<DayPoint>> = Sample.history.trends.toMutableMap().also { t ->
        t[Kind.STEPS] = t.getValue(Kind.STEPS).map { if (it.date == today.minusDays(4)) it.copy(value = 23_400.0) else it }
        t[Kind.FOOD_KCAL] = (29 downTo 1).filter { it % 2 == 0 || it < 6 }.map { DayPoint(today.minusDays(it.toLong()), 2150 + 300 * noise(it + 40)) }
        t[Kind.WEIGHT] = (4 downTo 0).map { DayPoint(today.minusDays(it * 7L), 70.4 - (4 - it) * 0.12) }
        // round 5 P-89 (3): the band's calories a day are the day records' (one source: Energy's 30 days = Week against week's)
        t[Kind.TOTAL_KCAL] = days.filter { it.date.isBefore(today) && !it.date.isBefore(today.minusDays(30)) }.mapNotNull { r -> r.kcal?.let { DayPoint(r.date, it) } }
    }

    val ins: Ins = Insights.compute(
        InsIn(
            days, mins, Sample.now, zone, Zones(35, 58), 480, workouts, Sample3.recoveries, trends,
            mins.getValue(today).steps.sum(), Sample.now.minusSeconds(9 * 60), LocalDate.of(2026, 10, 1),
        ),
    )

    val ui: UiState = Sample3.ui.copy(
        ins = ins, sleepNeed = 480, historyPerm = false, installedAt = LocalDate.of(2026, 10, 1),
        history = Sample3.ui.history!!.copy(workouts = workouts, trends = trends, steps = mins.getValue(today).steps.sum().toLong()),
    )

    /** The morning of an off day: resting heart rate up, HRV down, skin warmer (made up). */
    val offDay: UiState = run {
        val d2 = days.map { if (it.date == today) it.copy(rest = 67.0, hrv = 29.0, skin = 0.7, breath = 16.1) else it }
        val i2 = Insights.compute(
            InsIn(d2, mins, Sample.now, zone, Zones(35, 58), 480, workouts, Sample3.recoveries, trends, mins.getValue(today).steps.sum(), Sample.now.minusSeconds(9 * 60), LocalDate.of(2026, 10, 1)),
        )
        ui.copy(ins = i2)
    }

    /** A first week with the app: too few days for most cards, each saying what it waits for. */
    val firstWeek: UiState = run {
        val d3 = days.filter { !it.date.isBefore(today.minusDays(3)) }
        val m3 = mins.filterKeys { !it.isBefore(today.minusDays(3)) }
        ui.copy(ins = Insights.compute(InsIn(d3, m3, Sample.now, zone, null, 480, emptyList(), emptyList(), emptyMap(), m3.getValue(today).steps.sum(), Sample.now.minusSeconds(540), today.minusDays(3))), age = null, zonesAsked = false, historyPerm = null)
    }
}
