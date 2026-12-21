package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import org.junit.Rule
import org.junit.Test

/*
 * 4.8 fork W renders: R1 your real daily burn and R9 weekdays and weekends (Calories burned), R2 plateau check, R3 waist,
 * R4 fat and lean, R10 weigh-in routine (Weight), each with enough data and too little; the routine and waist screens; the
 * Weight screen with the sections in place. Made-up values only.
 */
internal object ScaleSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private fun at(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** The last full week ends on the Sunday before today (as in ScaleMath.realBurn and leak). */
    private val lastSunday: LocalDate = today.minusDays(1).with(TemporalAdjusters.previousOrSame(DayOfWeek.SUNDAY))
    /** A made-up app name (the app shows the saving app's name, not its package). */
    private const val APP = "Body Scale"
    private val realWeeks = listOf(2470.0, 2505.0, 2480.0, 2530.0, 2545.0, 2558.0)
    val burn = ScaleBurn(
        today.minusDays(42), today.minusDays(1), 42, 38, 19, 2140.0, -0.38, 2140.0 + 0.38 / 7 * 7700, 2690.0, 42,
        weeks = (5 downTo 0).map { k -> lastSunday.minusWeeks(k.toLong()) to realWeeks[5 - k] },
        bandWeeks = listOf(2720.0, 2700.0, 2655.0, 2730.0, 2690.0, 2700.0),
    )
    val plateau = ScalePlateau(
        ScalePlateauState.PLATEAU, ScaleStretch(today.minusDays(14), today.minusDays(1), -0.04, 6200.0, 2050.0, 12, 372.0), 9, -380.0, 12,
        ScaleStretch(today.minusDays(60), today.minusDays(47), -0.45, 9100.0, 1880.0, 14, 431.0),
    )
    val waists = listOf(28L, 21L, 14L, 7L, 0L).mapIndexed { i, k -> today.minusDays(k) to listOf(94.0, 93.2, 92.5, 92.6, 91.8)[i] }
    private val pairs = (0 until 8).map { i -> today.minusDays(70L - i * 10) }.mapIndexed { i, d -> ScaleFatPt(d, 73.5 - 0.35 * i, 27.0 - 0.2 * i) }
    val split = ScaleMath.split(pairs, today, APP)!!
    val leak = ScaleLeak(
        lastSunday.minusDays(27), lastSunday, listOf(
            ScaleLeakRow("steps", "Steps", 9200.0, 5400.0, 19, 7),
            ScaleLeakRow("burned", "Burned (band)", 2620.0, 2380.0, 20, 8),
            ScaleLeakRow("eaten", "Eaten (logged)", 2090.0, 2810.0, 18, 7),
            ScaleLeakRow("window", "Eating window", 9.5, 12.75, 15, 6),
            ScaleLeakRow("gap", "Gap: eaten minus burned", -530.0, 430.0, 18, 7),
        ), 2 * 430.0 / (5 * 530.0), 0.7, 4,
    )
    private val evening = ScaleWeighIn(at(today.minusDays(2), 19, 40), 71.4, false, APP)
    private val lunch = ScaleWeighIn(at(today.minusDays(9), 13, 5), 71.9, true)
    val routine = ScaleRoutine(7 * 60 + 10, 30, listOf(evening, lunch), setOf(evening.t), 6 * 60 + 50, 14)
    val res = ScaleRes(burn, plateau, ScaleMath.waist(waists, TimedVal(Instant.ofEpochMilli(at(today.minusDays(40), 8)), 176.0, APP), null), split, 8, leak, routine)
    val full = ScaleUi(ready = true, waists = waists, include = setOf(lunch.t), res = res, weighIns = listOf(lunch, evening))

    private val thinLeak = ScaleLeak(lastSunday.minusDays(27), lastSunday, leak.rows.map { it.copy(wdN = 4, weN = 1) }, null, null, 1)
    val thin = ScaleUi(ready = true, res = ScaleRes(
        burn = ScaleBurn(today.minusDays(18), today.minusDays(1), 18, 9, 2, 2100.0, -0.2, null, 2500.0, 18),
        plateau = ScalePlateau(ScalePlateauState.THIN, ScaleStretch(today.minusDays(14), today.minusDays(1), null, 7000.0, null, 0, 410.0), 2, null, 0),
        split = null, fats = 0, leak = thinLeak, routine = ScaleRoutine(null, 3, emptyList(), emptySet(), null, 4),
    ))
    val stalledNoBefore = full.copy(res = res.copy(plateau = plateau.copy(before = null), split = ScaleMath.split(pairs.take(2), today, APP)))
    val flatNoGap = full.copy(res = res.copy(plateau = ScalePlateau(ScalePlateauState.NO_GAP, plateau.now, 9, -120.0, 11), burn = burn.copy(real = null, odd = true)))
    /** The routine with full data (no body fat, no waist yet, so it is in the frame). */
    val routineOnly get() = lower.copy(res = lower.res!!.copy(split = null, fats = 0))
    /** The lower half of Weight with full data: fat and lean, the routine (the trend moving, no waist yet). */
    val lower = full.copy(waists = emptyList(), res = res.copy(plateau = ScalePlateau(ScalePlateauState.MOVING, plateau.before!!, 9, -420.0, 12), waist = ScaleMath.waist(emptyList(), null, null)))

    fun scale(u: ScaleUi = full, st: UiState = CS.ui): UiState = st.copy(out = st.out.copy(scale = u))
}

class ClearScaleShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // R1, R9
    @Test fun caloriesSections() = paparazzi.afterAlone(ScaleSamples.scale(), "Calories burned") { ScaleCaloriesSections(it) }
    @Test fun caloriesTooFew() = paparazzi.afterAlone(ScaleSamples.scale(ScaleSamples.thin), "Calories burned") { ScaleCaloriesSections(it) }

    // R2, R3, R4, R10
    @Test fun weightSections() = paparazzi.afterAlone(ScaleSamples.scale(), "Weight") { ScaleWeightSections(it) }
    @Test fun weightTooFew() = paparazzi.afterAlone(ScaleSamples.scale(ScaleSamples.thin), "Weight") { ScaleWeightSections(it) }
    @Test fun weightStalledNothingToCompare() = paparazzi.afterAlone(ScaleSamples.scale(ScaleSamples.stalledNoBefore), "Weight", only = false) { ScaleWeightSections(it) }
    @Test fun weightFatLean() = paparazzi.afterAlone(ScaleSamples.scale(ScaleSamples.lower), "Weight") { ScaleWeightSections(it) }
    @Test fun weightRoutine() = paparazzi.afterAlone(ScaleSamples.scale(ScaleSamples.routineOnly), "Weight") { ScaleWeightSections(it) }
    @Test fun weightFlatNotStalled() = paparazzi.afterAlone(ScaleSamples.scale(ScaleSamples.flatNoGap), "Weight", only = false) { ScaleWeightSections(it) }
    @Test fun caloriesDoNotAddUp() = paparazzi.afterAlone(ScaleSamples.scale(ScaleSamples.flatNoGap), "Calories burned", only = false) { ScaleCaloriesSections(it) }

    // the screens, and the sections in place on Weight
    @Test fun routineScreen() = paparazzi.both(ScaleSamples.scale(), tab = 2, stack = listOf(X48.ROUTE + "scale/routine"))
    @Test fun waistScreen() = paparazzi.both(ScaleSamples.scale(), tab = 2, stack = listOf(X48.ROUTE + "scale/waist"))
    @Test fun weightScreen() = paparazzi.both(ScaleSamples.scale(), tab = 2, stack = listOf("weight"))
}
