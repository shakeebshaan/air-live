package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test

/*
 * 4.9 fork N renders (the night read closely) on Sleep > Last night: P3 sleep cycles and P4 wake-ups (full, too few nights for
 * the usuals, a night without stages), P6 wind-down, P13 fast-heart minutes and P14 waking heart (full, too few readings), P10
 * night oxygen (shown, too few readings), the 30-night screen and the Last night screen with the sections in place. Every
 * night is made up: stage plans, heart minutes, steps, SpO2 readings and the bedroom check are generated here.
 */
internal object CycSamples {
    private val zone: ZoneId = ZoneId.systemDefault()
    private val today: LocalDate = Sample.now.atZone(zone).toLocalDate()
    private const val MIN = 60_000L
    private fun noise(i: Int): Double = (sin(i * 12.9898) * 43758.5453).let { it - kotlin.math.floor(it) }
    private fun at(d: LocalDate, h: Int, m: Int): Long = d.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60L + m) * MIN

    private fun plan(t0: Long, vararg p: Pair<Int, Int>): List<StageRun> {
        var t = t0
        return p.map { (s, m) -> StageRun(t, t + m * MIN, s).also { t += m * MIN } }
    }

    /**
     * A made-up night's band minutes: a wind-down falling towards the sleeping level, stage-shaped minutes asleep, fast
     * stretches ([fast]: start and minutes), the waking rise, then a walk from [walkAfter] minutes after the last sleep stage.
     */
    private fun read(
        d: LocalDate, runs: List<StageRun>, seed: Int, tau: Double, fast: List<Pair<Long, Int>>, rise: Int, walkAfter: Int,
        spo2: List<Pair<Long, Double>>?, ctx: NightContext, bed: List<BedLog>,
    ): NightRead {
        val start = runs.first().fromMs
        val end = runs.last().toMs
        val from = start - Cycles.WIND_MIN * MIN
        val wake = runs.filter { it.stage != 0 }.maxOf { it.toMs }
        val n = ((end - from) / MIN).toInt() + Cycles.AFTER_MIN + 1
        val hr = IntArray(n)
        val steps = IntArray(n)
        for (k in 0 until n) {
            val t = from + k * MIN
            val j = noise(seed * 1000 + k)
            hr[k] = when {
                t < start -> if (j < 0.05) 0 else (57 + 24 * exp(-k / tau) + j * 3).roundToInt()
                t < wake -> when (runs.firstOrNull { t + 30_000L >= it.fromMs && t + 30_000L < it.toMs }?.stage) {
                    0 -> 63 + (j * 5).toInt()
                    1 -> 57 + (j * 4).toInt()
                    3 -> 50 + (j * 3).toInt()
                    else -> 53 + (j * 3).toInt() + (2 * sin(k / 40.0)).roundToInt()
                }
                else -> {
                    val m = ((t - wake) / MIN).toInt()
                    if (m >= walkAfter) { steps[k] = 70 + (j * 30).toInt(); 92 + (j * 8).toInt() }
                    else (58 + rise * sin(PI / 2 * minOf(m, 9) / 9.0) - (if (m > 14) (m - 14) * 0.4 else 0.0) + j * 2).roundToInt()
                }
            }
        }
        for ((ft, len) in fast) {
            val k0 = ((ft - from) / MIN).toInt()
            for (k in k0 until k0 + len) if (k in 0 until n) hr[k] = 79 + (noise(seed * 77 + k) * 6).toInt()
        }
        return Cycles.read(d, start, end, runs, from, hr, steps, spo2, ctx, bed)
    }

    private fun spo2(start: Long, end: Long, seed: Int, dips: Map<Int, Double>): List<Pair<Long, Double>> {
        val out = ArrayList<Pair<Long, Double>>()
        var t = start + 10 * MIN
        var i = 0
        while (t < end) {
            out += t to (dips[i] ?: (94.0 + (noise(seed * 31 + i) * 4).toInt()))
            t += 12 * MIN; i++
        }
        return out
    }

    /** The newest night: the sample's own stages (5 Dec 23:10 to 6 Dec 07:05), the bedroom check on, a late bite. */
    val shown: NightRead = run {
        val runs = Lanes.stages(Sample.stages)
        val start = runs.first().fromMs
        val end = runs.last().toMs
        val d = today.minusDays(1)
        val bed = (0 until ((end - start) / (5 * MIN)).toInt()).map { i ->
            val t = start + i * 5 * MIN
            val lamp = t in at(today, 3, 55)..at(today, 4, 10)
            BedLog(t, if (lamp) 14f else 0.3f + (noise(900 + i) * 0.4).toFloat(), if (lamp) 51f else 31f + (noise(700 + i) * 6).toFloat())
        }
        read(
            today, runs, 1, 26.0,
            fast = listOf(at(today, 2, 57) to 7, at(today, 4, 31) to 3), rise = 16, walkAfter = 31,
            spo2 = spo2(start, end, 1, mapOf(17 to 89.0, 18 to 88.0, 27 to 87.0)),
            ctx = NightContext(at(d, 21, 5), true, 1), bed = bed,
        )
    }

    /** 30 earlier made-up nights: rounds of 80 to 130 minutes, a common wake-up near 03:30, varied heart numbers. */
    val earlier: List<NightRead> = (1..30).map { k ->
        val d = today.minusDays(k.toLong())
        val bedtime = at(d.minusDays(1), 22, 50) + ((k * 13) % 50) * MIN
        val runs = plan(
            bedtime,
            0 to 8 + k % 5, 2 to 16 + k % 9, 3 to 40 + (k * 7) % 15, 2 to 20 + k % 6, 1 to 12 + k % 7,
            0 to if (k % 3 == 0) 6 else 2, 2 to 35 + (k * 5) % 20, 3 to 20 + k % 11, 2 to 25, 1 to 22 + k % 9,
            0 to if (k % 10 < 7) 7 + k % 4 else 2, 2 to 50 + k % 12, 1 to 30 + (k * 3) % 14, 2 to 30 + k % 15, 0 to 12,
        )
        val start = runs.first().fromMs
        val end = runs.last().toMs
        read(
            d, runs, k + 1, 18.0 + (k * 7) % 22,
            fast = if (k % 3 == 1) listOf(start + (180 + k * 3) * MIN to 3 + k % 5) else emptyList(),
            rise = 8 + (k * 5) % 13, walkAfter = 26 + k % 12,
            spo2 = spo2(start, end, k + 1, if (k % 4 == 0) mapOf(9 to 89.0) else emptyMap()),
            ctx = NightContext(alcohol = if (k % 6 == 2) 2 else 0), bed = emptyList(),
        )
    }

    private val nowMs = Sample.now.toEpochMilli()
    val full = CyclesUi(true, listOf(shown) + earlier, nowMs)
    /** Three nights so far: no usuals yet. */
    val few = CyclesUi(true, listOf(shown) + earlier.take(2), nowMs)

    /** A night shared without stages and with few heart minutes and SpO2 readings: every section says what it needs. */
    val thin = CyclesUi(true, listOf(run {
        val start = at(today.minusDays(1), 23, 10)
        val end = at(today, 7, 5)
        val from = start - Cycles.WIND_MIN * MIN
        val n = ((end - from) / MIN).toInt() + Cycles.AFTER_MIN + 1
        val hr = IntArray(n) { if (it % 11 == 0) 56 else 0 }
        Cycles.read(today, start, end, emptyList(), from, hr, IntArray(n), (0 until 8).map { start + it * 40 * MIN to 95.0 }, NightContext(), emptyList())
    }), nowMs)

    fun st(u: CyclesUi): UiState = CS.ui.copy(out = CS.ui.out.copy(cycles = u))
}

class ClearCyclesShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // P3 + P4
    @Test fun cyclesAndWakeUps() = paparazzi.afterAlone(CycSamples.st(CycSamples.full), "Last night") { CyclesStageSections(it) }
    @Test fun cyclesFewNights() = paparazzi.afterAlone(CycSamples.st(CycSamples.few), "Last night") { CyclesStageSections(it) }
    @Test fun cyclesNoStages() = paparazzi.afterAlone(CycSamples.st(CycSamples.thin), "Last night") { CyclesStageSections(it) }

    // P6 + P13 + P14
    @Test fun nightHeart() = paparazzi.afterAlone(CycSamples.st(CycSamples.full), "Last night") { CyclesHeartSections(it) }
    @Test fun nightHeartFewNights() = paparazzi.afterAlone(CycSamples.st(CycSamples.few), "Last night") { CyclesHeartSections(it) }
    @Test fun nightHeartTooFewReadings() = paparazzi.afterAlone(CycSamples.st(CycSamples.thin), "Last night") { CyclesHeartSections(it) }

    // P10
    @Test fun nightOxygen() = paparazzi.afterAlone(CycSamples.st(CycSamples.full), "Last night") { NightOxygenSection(it) }
    @Test fun nightOxygenTooFew() = paparazzi.afterAlone(CycSamples.st(CycSamples.thin), "Last night") { NightOxygenSection(it) }

    // the 30-night screen and Last night with the sections in place
    @Test fun eachNightScreen() = paparazzi.both(CycSamples.st(CycSamples.full), tab = 3, stack = listOf("night", X49.ROUTE + "cycles/nights"))
    @Test fun lastNightScreen() = paparazzi.both(CycSamples.st(CycSamples.full), tab = 3, stack = listOf("night"))
}
