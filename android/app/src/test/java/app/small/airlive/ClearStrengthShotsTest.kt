package app.small.airlive

import org.junit.Rule
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.12 fork C renders: Q1 rep speed live and set by set, Q2 push / pull / legs, Q5 circuit time, Q8 the best hour (Hourly
 * circuit, Workouts row, its screen), Q3 the benchmarks from the pick to the result; light and dark. Made-up data only.
 */
internal object QS {
    val now = Sample.now.toEpochMilli()
    val today: LocalDate = Sample31.today
    private val zone = Sample34.zone
    private const val DAY = 86_400_000L
    private const val MIN = 60_000L

    private fun at(d: LocalDate, h: Int, m: Int) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun noise(i: Int): Double { val x = sin(i * 12.9898) * 43758.5453; return x - Math.floor(x) }

    /** [n] rep gaps (ms): the first 3 at [base], then slower towards [fade]. */
    private fun gaps(n: Int, base: Int, fade: Double, seed: Int): List<Int> = List(n) { i ->
        val f = if (i < 3) 0.0 else fade * 1.12 * (i - 2) / (n - 3).coerceAtLeast(1)
        (base * (1 + f) + 80 * noise(seed + i) - 40).roundToInt()
    }

    private val A = listOf("Push-ups", "Squats", "Pull-ups")
    private val B = listOf("Push-ups", "Squats", "Plank")

    private fun circuit(start: Long, names: List<String>, reps: List<Int>, sets: List<List<Int>>, restS: Int, peak: Int, drop: Int): CircuitRun {
        var t = 0
        val work = ArrayList<Pair<Int, Int>>()
        val repT = ArrayList<List<Int>>()
        names.indices.forEach { k ->
            if (k > 0) t += restS * 1_000
            val from = t
            if (Moves.of(names[k])?.timed == true) { repT += emptyList<Int>(); t = from + reps[k] * 1_000 }
            else { var x = from; repT += sets[k].map { x += it; x }; t = x + 400 }
            work += from to t
        }
        return CircuitRun(start, start + t, names, reps, names.map { if (it == "Plank") 45 else 15 }, 72, peak, drop, repT, work)
    }

    /** Six weeks: circuit A in the morning (every third day) and the evening, circuit B at midday three times. */
    val runs: List<CircuitRun> = buildList {
        for (k in 41 downTo 0) {
            val d = today.minusDays(k.toLong())
            val restS = 90 - (41 - k) * 35 / 41
            if (k % 3 == 0 && k > 0) {
                val st = at(d, 7, 10 + k % 7)
                add(circuit(st, A, listOf(15, 15, 10), listOf(gaps(15, 2_000, 0.22, k), gaps(15, 2_300, 0.07, k + 50), gaps(10, 2_900, 0.27, k + 90)), restS, 146 + k % 5, 27 + k % 4))
            }
            if (k % 3 == 1 || k == 0) {
                val st = if (k == 0) at(d, 18, 40) else at(d, 18, 5 + k % 9)
                val fade = if (k == 0) 0.32 else 0.19
                val pull = gaps(10, 2_900, if (k == 0) 0.33 else 0.25, k + 130).let { g -> if (k == 0) g.take(5) + listOf(17_200) + g.drop(6) else g }
                add(circuit(st, A, listOf(15, 15, 10), listOf(gaps(15, 2_000, fade, k + 7), gaps(15, 2_300, 0.08, k + 70), pull), restS, 141 + k % 4, 31 + k % 4))
            }
            if (k in setOf(2, 11, 20)) add(circuit(at(d, 12, 20), B, listOf(15, 15, 45), listOf(gaps(15, 2_000, 0.2, k + 200), gaps(15, 2_300, 0.06, k + 230), emptyList()), 70, 138, 29))
        }
    }.sortedBy { it.start }.filter { it.start < now }

    /** The beats each circuit used: a little fewer in the evening. */
    val beats: Map<Long, Double> = runs.associate { r ->
        val h = Instant.ofEpochMilli(r.start).atZone(zone).hour
        val rate = when { h < 10 -> 121.0; h < 15 -> 117.0; else -> 113.5 }
        r.start to (r.end - r.start) / 60_000.0 * rate + 6 * noise(r.start.toInt())
    }

    /** Band workouts: six early runs, four late ones. */
    private val workoutItems: List<WorkoutIns> = (1..10).map { i ->
        val d = today.minusDays(i * 2L + 1)
        val early = i <= 6
        val s = if (early) at(d, 6, 30) else at(d, 17, 15)
        WorkoutIns(Workout("RUNNING", null, Instant.ofEpochMilli(s), Instant.ofEpochMilli(s + (34 + i) * MIN), if (early) 148 else 144, if (early) 171 else 168), null, if (early) 36 else 39, 80 + i * 3)
    }

    private val lastRun = runs.last()
    private val burn = CS.ui.burn.copy(runs = runs, ins = (CS.ui.burn.ins ?: BurnIns()).copy(lastRun = lastRun))
    private val ins = CS.ui.ins?.copy(workouts = Workouts(workoutItems, emptyMap()))
    private val strength = StrengthUi(ready = true, at = now - 5 * MIN, beats = beats)

    // Q3
    private fun res(daysAgo: Int, b: Bench, v: Double, extra: String) = LabResult(at(today.minusDays(daysAgo.toLong()), 8, 5 + daysAgo % 11), b.key, v, extra)
    val bench: List<LabResult> = listOf(
        res(140, Bench.PUSHUPS, 18.0, "peak 146 bpm"), res(110, Bench.PUSHUPS, 19.0, "peak 148 bpm"), res(80, Bench.PUSHUPS, 21.0, "peak 147 bpm"),
        res(52, Bench.PUSHUPS, 22.0, "peak 149 bpm; counted 21 reps, kept as 22"), res(24, Bench.PUSHUPS, 24.0, "peak 151 bpm"),
        res(112, Bench.PULLUPS, 5.0, "peak 139 bpm"), res(82, Bench.PULLUPS, 6.0, "peak 141 bpm"), res(54, Bench.PULLUPS, 6.0, "peak 140 bpm"), res(33, Bench.PULLUPS, 7.0, "peak 143 bpm"),
        res(110, Bench.PLANK, 70.0, "peak 118 bpm"), res(80, Bench.PLANK, 82.0, "peak 121 bpm"), res(52, Bench.PLANK, 95.0, "no peak: no band reading"), res(24, Bench.PLANK, 104.0, "peak 124 bpm"),
        res(54, Bench.HANG, 35.0, "peak 117 bpm"), res(24, Bench.HANG, 41.0, "peak 119 bpm"),
        res(80, Bench.WALLSIT, 60.0, "peak 122 bpm"), res(52, Bench.WALLSIT, 75.0, "peak 125 bpm"), res(24, Bench.WALLSIT, 80.0, "peak 127 bpm"),
        res(24, Bench.SITSTAND, 15.0, "peak 131 bpm"),
    ).sortedBy { it.t }

    private fun st(b: BurnUi = burn, i: Ins? = ins, lab: LabUi = LabUi(results = bench), s: StrengthUi = strength, band: Boolean = true): UiState =
        CS.ui.copy(burn = b, ins = i, lab = lab, out = CS.ui.out.copy(strength = s), connected = band, bpm = if (band) 128 else null, hrStaleS = if (band) 0 else 600)

    val ui: UiState = st()

    // Q1 live
    private val liveGaps = listOf(2_000, 2_050, 1_950, 2_050, 2_100, 2_200, 2_250, 2_350, 2_450, 2_500, 2_550, 2_650, 2_700, 2_700)
    private val liveFrom = now - 34_000
    private val liveReps: List<Long> = run { var t = liveFrom; liveGaps.map { t += it; t } }
    val live: UiState = st(b = burn.copy(live = CircuitLive(Plan.DEFAULT, 0, listOf(14, 0, 0), CircuitLive.Phase.WORK, 0, now - 40_000, restHr = 74, peak = 131,
        repT = listOf(liveReps), workFrom = listOf(liveFrom))))
    val liveFew: UiState = st(b = burn.copy(live = CircuitLive(Plan.DEFAULT, 1, listOf(15, 4, 0), CircuitLive.Phase.WORK, 0, now - 160_000, restHr = 74, peak = 129,
        repT = listOf(liveReps.take(0), (1..4).map { now - 10_000 + it * 2_300L }), workFrom = listOf(now - 160_000, now - 10_000))))
    /** Circuits kept before 4.12 (no rep times, no spans). */
    val old: UiState = st(b = burn.copy(runs = Sample32.runs, ins = (CS.ui.burn.ins ?: BurnIns()).copy(lastRun = Sample32.runs.last())))

    // Q2 skip: this week only push, legs and the plank
    private val skipRuns = (0..2).map { k -> circuit(at(today.minusDays(k.toLong()), 11, 15), B, listOf(15, 15, 45), listOf(gaps(15, 2_000, 0.18, k + 300), gaps(15, 2_300, 0.06, k + 330), emptyList()), 65, 136, 28) } +
        runs.filter { it.start < at(PushPull.monday(today), 0, 0) }
    val skip: UiState = st(b = burn.copy(runs = skipRuns.sortedBy { it.start }, ins = (CS.ui.burn.ins ?: BurnIns()).copy(lastRun = skipRuns.maxBy { it.start })))
    val nothing: UiState = st(b = burn.copy(runs = emptyList(), ins = (CS.ui.burn.ins ?: BurnIns()).copy(lastRun = null)), i = CS.ui.ins?.copy(workouts = null), lab = LabUi(), s = StrengthUi(ready = true))
    /** A fortnight in: few sessions a slot. */
    val few: UiState = st(b = burn.copy(runs = runs.filter { it.start > now - 14 * DAY }), i = CS.ui.ins?.copy(workouts = Workouts(workoutItems.take(2), emptyMap())))

    // Q3 the benchmark screen
    private val kept = LabResult(now - 2 * MIN, Bench.PUSHUPS.key, 25.0, "peak 151 bpm; counted 24 reps, kept as 25")
    private fun benchLab(r: BenchRun?, running: Boolean, results: List<LabResult> = bench, justKept: List<LabResult> = emptyList()) = LabUi(run = r, running = running, results = results, justKept = justKept)
    val benchPick = ui
    val benchReady = st(lab = benchLab(BenchRun(bench = Bench.PUSHUPS, readyLeft = 3), true))
    val benchCounting = st(lab = benchLab(BenchRun(bench = Bench.PUSHUPS, phase = BenchPhase.COUNT, elapsedS = 21, counted = 17, value = 17, peak = 142), true))
    val benchHold = st(lab = benchLab(BenchRun(bench = Bench.PLANK, phase = BenchPhase.COUNT, elapsedS = 74, counted = 74, value = 74, peak = 119), true))
    val benchSitStand = st(lab = benchLab(BenchRun(bench = Bench.SITSTAND, phase = BenchPhase.COUNT, elapsedS = 18, counted = 11, value = 11, peak = 128, left = 12), true))
    val benchCheck = st(lab = benchLab(BenchRun(bench = Bench.PUSHUPS, phase = BenchPhase.CHECK, elapsedS = 38, counted = 24, value = 25, peak = 151), true))
    val benchCheckNoBand = st(lab = benchLab(BenchRun(bench = Bench.WALLSIT, phase = BenchPhase.CHECK, elapsedS = 86, counted = 86, value = 86), true), band = false)
    val benchResult = st(lab = benchLab(BenchRun(bench = Bench.PUSHUPS, phase = BenchPhase.DONE, elapsedS = 38, counted = 24, value = 25, peak = 151), false, bench + kept, listOf(kept)))
    val benchLeftOut = st(lab = benchLab(BenchRun(bench = Bench.PULLUPS, phase = BenchPhase.DONE, elapsedS = 20, counted = 6, value = 6, peak = 140, discarded = true), false))
    val benchNone = st(lab = LabUi())
}

class ClearStrengthShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val bench = listOf("tests", "test:bench")

    // Q1 rep speed
    @Test fun repSpeedLiveCloseToTheLimit() = paparazzi.afterAlone(QS.live, "Circuit") { RepFadeSection(it) }
    @Test fun repSpeedLiveTooFewYet() = paparazzi.afterAlone(QS.liveFew, "Circuit") { RepFadeSection(it) }
    @Test fun repSpeedLastCircuitSetBySet() = paparazzi.afterAlone(QS.ui, "Circuit") { RepFadeSection(it) }
    @Test fun repSpeedCircuitKeptBefore412() = paparazzi.afterAlone(QS.old, "Circuit") { RepFadeSection(it) }
    @Test fun circuitRunningScreen() = paparazzi.both(QS.live, tab = 2, stack = listOf("circuit-run"))

    // Q2, Q5, Q8, Q3 on the Hourly circuit screen
    @Test fun hourlyCircuitBalanceAndTime() = paparazzi.afterAlone(QS.ui, "Hourly circuit") { PushPullSection(it); CircuitTimeSection(it) }
    @Test fun hourlyCircuitBestHourAndBenchmarks() = paparazzi.afterAlone(QS.ui, "Hourly circuit") { TrainHourSection(it); BenchSection(it) }
    @Test fun hourlyCircuitPullSkipped() = paparazzi.afterAlone(QS.skip, "Hourly circuit") { PushPullSection(it) }
    @Test fun hourlyCircuitTimeOfOlderRuns() = paparazzi.afterAlone(QS.old, "Hourly circuit") { CircuitTimeSection(it) }
    @Test fun hourlyCircuitNothingYet() = paparazzi.afterAlone(QS.nothing, "Hourly circuit") { StrengthCircuitSections(it) }

    // Q8
    @Test fun bestHourScreen() = paparazzi.both(QS.ui, tab = 2, stack = listOf("workouts", X412.ROUTE + "strength/besthour"))
    @Test fun bestHourScreenFewSessions() = paparazzi.both(QS.few, tab = 2, stack = listOf("workouts", X412.ROUTE + "strength/besthour"))
    @Test fun bestHourWorkoutsRow() = paparazzi.afterAlone(QS.ui, "Workouts") { BestHourWorkoutsRow(it) }

    // Q3
    @Test fun benchPick() = paparazzi.both(QS.benchPick, tab = 1, stack = bench)
    @Test fun benchPickFromTheCheckUp() = paparazzi.both(QS.benchPick, tab = 1, stack = listOf("tests", "test:bench.plank"))
    @Test fun benchFirstTime() = paparazzi.both(QS.benchNone, tab = 1, stack = bench)
    @Test fun benchReady() = paparazzi.both(QS.benchReady, tab = 1, stack = bench)
    @Test fun benchCountingReps() = paparazzi.both(QS.benchCounting, tab = 1, stack = bench)
    @Test fun benchHoldClock() = paparazzi.both(QS.benchHold, tab = 1, stack = bench)
    @Test fun benchSitToStands() = paparazzi.both(QS.benchSitStand, tab = 1, stack = bench)
    @Test fun benchCheck() = paparazzi.both(QS.benchCheck, tab = 1, stack = bench)
    @Test fun benchCheckNoBand() = paparazzi.both(QS.benchCheckNoBand, tab = 1, stack = bench)
    @Test fun benchResult() = paparazzi.both(QS.benchResult, tab = 1, stack = bench)
    @Test fun benchLeftOut() = paparazzi.both(QS.benchLeftOut, tab = 1, stack = bench)
}
