package app.small.airlive

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 3.4's made-up history for the tests, the renders and the demo clip (never a real person's data): about three years of
 * invented days ending on 3.1's sample day. The last 400 days are 3.1's; before them a slower, seasonal person (more
 * steps in summer, the resting heart a little higher in winter, fitter year on year), with one 12-day gap when the
 * band was away, and every day minute by minute.
 */
object Sample34 {
    val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = Sample31.today
    const val SPAN = 3 * 365 + 40
    val first: LocalDate = today.minusDays(SPAN.toLong())
    val zones = Zones(35, 58)
    private val recent = Sample31.days.associateBy { it.date }
    private val away = (0 until 12).map { today.minusDays(610L + it) }.toSet()

    private fun noise(i: Int) = fract(sin(i * 12.9898f) * 43758.547f).toDouble()
    private fun seed(d: LocalDate) = d.toEpochDay().toInt()
    private fun season(d: LocalDate) = cos(2 * PI * (d.dayOfYear - 196) / 365.0) // 1 in mid-July, -1 in mid-January
    private fun years(d: LocalDate) = java.time.temporal.ChronoUnit.DAYS.between(d, today) / 365.0

    /** Days before 3.1's first sample day (where its own formulas take over, so the seam is smooth). */
    private val seam = LocalDate.of(2025, 11, 1)
    private fun before(d: LocalDate) = java.time.temporal.ChronoUnit.DAYS.between(d, seam).toDouble()
    // round 4 P-73: whole bpm, as the band writes a resting rate
    private fun rest(d: LocalDate): Double = Math.round(58 + 2.2 * sin(seed(d) / 9.0) + 2.0 * (noise(seed(d)) - 0.5) + 0.004 * before(d) - 1.2 * (season(d) - season(seam))).toDouble()
    private fun night(d: LocalDate): Sleep {
        val k = seed(d)
        val late = if (d.minusDays(1).dayOfWeek in setOf(DayOfWeek.FRIDAY, DayOfWeek.SATURDAY)) 50 else 0
        val start = d.minusDays(1).atStartOfDay(zone).toInstant().plusSeconds((23 * 60 - 20 + (noise(k + 11) * 60).toInt() + late) * 60L)
        val inBed = 395 + (noise(k + 12) * 95).toInt() - (if (season(d) > 0.6) 25 else 0)
        val awake = 16 + (noise(k + 13) * 24).toInt()
        val asleep = inBed - awake
        val deep = (asleep * (0.14 + 0.05 * noise(k + 14))).roundToInt()
        val rem = (asleep * (0.19 + 0.06 * noise(k + 15))).roundToInt()
        return Sleep(start, start.plusSeconds(inBed * 60L), asleep, deep, asleep - deep - rem, rem, awake)
    }

    /** An older invented day minute by minute: asleep, walks to work and back on weekdays, a run every third day. */
    private fun older(d: LocalDate): Minutes {
        val n = Minutes.minutesIn(d, zone)
        val hr = IntArray(n)
        val st = IntArray(n)
        val k = seed(d)
        val r = rest(d)
        val wd = d.dayOfWeek != DayOfWeek.SATURDAY && d.dayOfWeek != DayOfWeek.SUNDAY
        val start = d.atStartOfDay(zone).toInstant()
        val sleeps = listOf(night(d), night(d.plusDays(1)))
        val sum = season(d)
        for (i in 0 until n) {
            val t = start.plusSeconds(i * 60L)
            val z = noise(k * 1440 + i)
            when {
                sleeps.any { !t.isBefore(it.start) && t.isBefore(it.end) } -> hr[i] = (r + 2 + 3 * z).roundToInt()
                i in 20 * 60 + 10 until 20 * 60 + 40 -> {} // on the charger
                k % 3 == 0 && i in 18 * 60 until 18 * 60 + 35 + (sum * 6).toInt() -> { hr[i] = (140 + 18 * z + 6 * years(d)).roundToInt(); st[i] = 150 + (z * 14).toInt() }
                (wd && (i in 8 * 60 + 5 until 8 * 60 + 32 || i in 17 * 60 + 20 until 17 * 60 + 47)) || (!wd && i in 10 * 60 until 11 * 60 + (sum * 30).toInt().coerceAtLeast(0)) -> {
                    hr[i] = (99 + 9 * z).roundToInt(); st[i] = 100 + (z * 24).toInt()
                }
                else -> { hr[i] = (70 + 7 * sin(i / 180.0 - 1.2) + 6 * z).roundToInt(); st[i] = if (z < 0.6) 0 else ((z - 0.6) * 55).toInt() }
            }
        }
        return Minutes.made(d, hr, st)
    }

    /** Minutes for any kept day (null in the gap). */
    fun minutes(d: LocalDate): Minutes? = when {
        d in away || d.isBefore(first) || d.isAfter(today) -> null
        Sample31.mins.containsKey(d) -> Sample31.mins.getValue(d)
        else -> older(d)
    }

    val days: List<DayRec> = (SPAN downTo 0).mapNotNull { b ->
        val d = today.minusDays(b.toLong())
        recent[d] ?: if (d in away) null else {
            val k = seed(d)
            val m = older(d)
            val n = night(d)
            val dv = DayMath.derive(m, rest(d), listOf(n, night(d.plusDays(1))), zone)
            val steps = m.steps.sum()
            DayRec(
                d, steps, steps * 0.74, 2200 + steps * 0.035 + 120 * noise(k + 22), null, 10 + 30 * noise(k + 23),
                rest(d), 44 + 5 * sin(k / 11.0 + 1) + 6 * (noise(k + 3) - 0.5) - 0.006 * before(d) + 1.5 * (season(d) - season(seam)), 14.6 + 0.5 * (noise(k + 24) - 0.5),
                0.3 * (noise(k + 25) - 0.5), 95.8 + 0.6 * noise(k + 26), 42.6 - 0.004 * before(d), null,
                n, emptyList(), dv.wear, dv.beats, dv.stress, dv.walkSteps, dv.walkBeats, dv.hrAvg,
            )
        }
    }

    val dates: List<LocalDate> = days.map { it.date }

    /** The back-dated scores of every kept day (worked out once, the same pass the phone runs). */
    val scores: Map<LocalDate, Map<String, Double>> by lazy { ScoreHistory.pass(days, ::minutes, dates, zone, zones, 480) }

    fun series(key: String): SeriesData = SeriesData.of(Metrics.byKey.getValue(key), days, scores, today)!!
}

/** A Minutes day with the per-minute low and high filled as the reader fills them (one reading a minute: low = high). */
internal fun Minutes.Companion.made(d: LocalDate, hr: IntArray, st: IntArray) = Minutes(d, hr, st, hr.copyOf(), hr.copyOf())
