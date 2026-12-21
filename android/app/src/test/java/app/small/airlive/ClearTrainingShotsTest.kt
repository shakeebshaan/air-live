package app.small.airlive

import androidx.compose.foundation.layout.Column
import org.junit.Rule
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters
import kotlin.math.roundToInt

/*
 * 4.12 fork L renders: the 80/20 check (mostly easy, more moderate, too few minutes), the sameness of the week (varied,
 * flat, too few days), fitness / fatigue / form and its event screen, the week sketch (kept, a moved hard day, none yet),
 * effort ratings after sessions and circuits, and the sweat rate test before, in progress, with its result and too small;
 * light and dark. Made-up data only.
 */
internal object TS {
    val now = Sample.now.toEpochMilli()
    val today: LocalDate = Sample31.today
    private val zone = Sample34.zone
    private const val MIN = 60_000L

    fun at(d: LocalDate, h: Int, m: Int): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun inst(ms: Long): Instant = Instant.ofEpochMilli(ms)
    private val monday: LocalDate = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    // ---- daily loads: Mondays, Wednesdays and Saturdays the main days, the last 2 weeks a bit heavier
    private val base = mapOf(
        DayOfWeek.MONDAY to 90, DayOfWeek.TUESDAY to 0, DayOfWeek.WEDNESDAY to 60, DayOfWeek.THURSDAY to 25,
        DayOfWeek.FRIDAY to 0, DayOfWeek.SATURDAY to 140, DayOfWeek.SUNDAY to 35,
    )

    private fun load(d: LocalDate): Int {
        val b = base.getValue(d.dayOfWeek)
        if (b == 0) return if (d.toEpochDay() % 3 == 0L) 12 else 0
        val j = ((d.toEpochDay() * 37) % 21 - 10).toInt()
        val ramp = if (d.isAfter(today.minusDays(14))) 1.25 else 1.0
        return ((b + j) * ramp).roundToInt()
    }

    val daily: Map<LocalDate, Int> = (0L until 140L).map { today.minusDays(it) }.associateWith { load(it) }

    // ---- S1
    val split = EasySplit(
        listOf(
            EasyWeek(monday.minusWeeks(3), 212, 41, 22, 190, 85, 7),
            EasyWeek(monday.minusWeeks(2), 180, 62, 30, 205, 67, 7),
            EasyWeek(monday.minusWeeks(1), 150, 70, 48, 228, 40, 6),
            EasyWeek(monday, 128, 26, 9, 118, 45, 7),
        ),
        147, 160,
    )
    val splitFew = split.copy(weeks = split.weeks.dropLast(1) + EasyWeek(monday, 30, 8, 4, 30, 12, 2))
    val splitMid = split.copy(weeks = split.weeks.dropLast(1) + EasyWeek(monday, 104, 44, 12, 140, 20, 7))

    // ---- S2
    val same: Sameness = Monotony.week(daily, today)
    private val flatLoads = listOf(52, 48, 55, 50, 49, 53, 51)
    val sameFlat: Sameness = Monotony.week((0 until 56).associate { today.minusDays(it.toLong()) to flatLoads[it % 7] + (it / 7) * 3 }, today)
    val sameFew: Sameness = Monotony.week(mapOf(today to 40, today.minusDays(2) to 70, today.minusDays(5) to 30), today)

    // ---- S3
    val fresh: Fresh = FreshMath.fresh(daily, today, emptySet())!!
    val freshShort: Fresh = FreshMath.fresh(daily.filterKeys { it.isAfter(today.minusDays(20)) }, today, emptySet())!!

    // ---- S11
    private val sessions: List<PlanSession> = daily.filter { it.value >= 50 && it.key.isBefore(today) }.map { PlanSession(it.key, it.value) }
    private val sketchNow = Sketcher.sketch(sessions, today, emptySet(), 72, 1.08, now)
    val sketchKept: WeekSketch = Sketcher.withWas(sketchNow, sketchNow.days.map { if (it.date.dayOfWeek == DayOfWeek.WEDNESDAY) it.copy(kind = SketchKind.HARD) else it })
    private val sundays = (1..6).map { PlanSession(today.minusWeeks(it.toLong()), 160) }
    val sketchMoved: WeekSketch = Sketcher.sketch(sessions.filter { it.date.dayOfWeek != DayOfWeek.SUNDAY } + sundays, today, emptySet(), 41, 1.36, now)
    val sketchNone: WeekSketch = Sketcher.sketch(sessions.filter { it.date.isAfter(today.minusDays(10)) }, today, emptySet(), null, null, now)

    val full = TrainingUi(ready = true, at = now - 5 * MIN, anchor = today, split = split, same = same, fresh = fresh, sketch = sketchKept, event = today.plusDays(20))

    fun ui(t: TrainingUi, st: UiState = CS.ui): UiState = st.copy(out = st.out.copy(training = t))

    // ---- Q4: twelve rated sessions on a line of rating on load, then one that felt harder
    private val loads = listOf(42, 96, 60, 130, 75, 110, 55, 88, 140, 66, 102, 120)
    private val rates = listOf(3, 6, 4, 8, 5, 7, 4, 6, 8, 5, 6, 7)
    private val kinds = listOf("run", "cycling", "run", "run", "walk", "cycling", "run", "run", "cycling", "run", "run", "cycling")
    private val rated: List<Workout> = loads.indices.map { k ->
        val d = today.minusDays(36L - 3 * k)
        Workout(kinds[k], null, inst(at(d, 18, 0)), inst(at(d, 18, 0) + (35 + k % 4 * 10) * MIN))
    }
    private val yesterday = Workout("run", null, inst(at(today.minusDays(1), 7, 0)), inst(at(today.minusDays(1), 7, 45)))
    private val todayRun = Workout("run", null, inst(at(today, 18, 0)), inst(at(today, 18, 40)))
    private val ride = Workout("cycling", null, inst(at(today.minusDays(2), 9, 30)), inst(at(today.minusDays(2), 11, 0)))
    private val todayWalk = Workout("walk", null, inst(at(today, 12, 10)), inst(at(today, 12, 45)))

    val ratings: List<RpeRating> = rated.mapIndexed { k, w ->
        val a = w.start.toEpochMilli()
        RpeRating("$a", rates[k], loads[k], a + 50 * MIN, a)
    } + RpeRating("${yesterday.start.toEpochMilli()}", 8, 70, now - 3 * MIN, yesterday.start.toEpochMilli())

    private val items: List<WorkoutIns> =
        rated.mapIndexed { k, w -> WorkoutIns(w, null, null, loads[k]) } +
            WorkoutIns(yesterday, null, null, 70) + WorkoutIns(ride, null, null, 150) + WorkoutIns(todayRun, null, null, 96)

    /** The sessions to rate: these band workouts and no circuits. */
    private fun withWorkouts(st: UiState, list: List<WorkoutIns>): UiState =
        st.copy(ins = st.ins?.copy(workouts = Workouts(list, emptyMap())), burn = st.burn.copy(runs = emptyList(), live = null))

    val rateFull: UiState = withWorkouts(ui(TrainingUi(ready = true, ratings = ratings)), items)
    val rateEmpty: UiState = withWorkouts(ui(TrainingUi(ready = true)), emptyList())
    val rateFirst: UiState = withWorkouts(ui(TrainingUi(ready = true, ratings = ratings.take(2))), items.take(2) + items.last())

    // ---- Q4 after circuits
    private val runs = listOf(
        CircuitRun(at(today, 7, 10), at(today, 7, 24), listOf("Squat", "Push-up", "Lunge"), listOf(15, 12, 12), listOf(15, 12, 12), 74, 141, 28),
        CircuitRun(at(today, 7, 30), at(today, 7, 42), listOf("Squat", "Push-up", "Lunge"), listOf(15, 10, 12), listOf(15, 12, 12), 92, 146, 24),
    )
    private val circuitUi = TrainingUi(ready = true, ratings = ratings, circuitLoads = mapOf(today to 48))
    val circuitOpen: UiState = ui(circuitUi).let { it.copy(burn = it.burn.copy(runs = runs, live = null)) }
    val circuitRated: UiState = ui(circuitUi.copy(ratings = ratings + RpeRating(Rpe.circuitId(today), 9, 48, now - 2 * MIN, runs[0].start)))
        .let { it.copy(burn = it.burn.copy(runs = runs, live = null)) }

    // ---- S9
    private val weighBefore = ScaleWeighIn(at(today, 17, 48), 70.6, false, "Scale app")
    private val oldSweat = listOf(
        LabResult(at(today.minusDays(40), 7, 5), Sweat.KEY, 1.31, Sweat.extra(24.0, 62, 500)),
        LabResult(at(today.minusDays(23), 17, 40), Sweat.KEY, 0.94, Sweat.extra(null, 40, 0)),
        LabResult(at(today.minusDays(9), 8, 15), Sweat.KEY, 1.12, Sweat.extra(17.5, 50, 300)),
    )

    private fun sweat(d: SweatDraft?, temp: SweatTemp? = null, wx: Boolean = true, kept: List<LabResult> = oldSweat): UiState {
        val st = ui(TrainingUi(ready = true, draft = d, temp = temp))
        return st.copy(
            history = st.history?.copy(workouts = listOf(todayRun, todayWalk)),
            out = st.out.copy(scale = st.out.scale.copy(weighIns = listOf(weighBefore))),
            lab = st.lab.copy(results = kept),
            trail = st.trail.copy(wxOn = wx),
        )
    }

    private val runStart = todayRun.start.toEpochMilli()
    private val mid = (runStart + todayRun.end.toEpochMilli()) / 2
    val sweatEmpty: UiState = sweat(null, kept = emptyList())
    val sweatBefore: UiState = sweat(SweatDraft(workout = runStart, drunkMl = 400))
    val sweatResult: UiState = sweat(SweatDraft(workout = runStart, drunkMl = 400, afterKg = 69.9, afterT = at(today, 18, 52)), SweatTemp(mid, 21.5))
    val sweatSmall: UiState = sweat(SweatDraft(70.4, at(today, 9, 0), null, 45, 0, 70.4, at(today, 9, 55)), wx = false)
    val sweatWxOff: UiState = sweat(SweatDraft(70.8, at(today, 6, 30), null, 75, 600, 70.1, at(today, 7, 55)), wx = false)
}

class ClearTrainingShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // S1
    @Test fun splitMostlyEasy() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SplitSection(TS.split, TS.today, TS.today) }
    @Test fun splitMoreModerate() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SplitSection(TS.splitMid, TS.today, TS.today) }
    @Test fun splitTooFew() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SplitSection(TS.splitFew, TS.today, TS.today) }

    // S2
    @Test fun sameVaried() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SameSection(TS.same, TS.today) }
    @Test fun sameFlat() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SameSection(TS.sameFlat, TS.today) }
    @Test fun sameTooFewDays() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SameSection(TS.sameFew, TS.today) }

    // S3
    @Test fun freshSection() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { FreshSection(it, TS.fresh, TS.today) }
    @Test fun freshTooFewDays() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { FreshSection(it, TS.freshShort, TS.today) }
    @Test fun freshScreenWithEvent() = paparazzi.both(TS.ui(TS.full), tab = 2, stack = listOf("workouts", X412.ROUTE + "training/fresh"))
    @Test fun freshScreenNoEvent() = paparazzi.both(TS.ui(TS.full.copy(event = null)), tab = 2, stack = listOf("workouts", X412.ROUTE + "training/fresh"))

    // S11
    @Test fun sketchKept() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SketchSection(TS.sketchKept, TS.today) }
    @Test fun sketchMovedHardDay() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SketchSection(TS.sketchMoved, TS.today) }
    @Test fun sketchNoneYet() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") { SketchSection(TS.sketchNone, TS.today) }

    // the whole block's waiting states
    @Test fun sectionsNoZones() = paparazzi.afterAlone(TS.ui(TS.full, CS.ui.copy(age = null)), "Workouts") { TrainingSections(it) }
    @Test fun sectionsWorking() = paparazzi.afterAlone(TS.ui(TrainingUi(ready = true)), "Workouts") { TrainingSections(it) }

    // Q4
    @Test fun rateSessions() = paparazzi.afterAlone(TS.rateFull, "Workouts") { RateSessionsSection(it) }
    @Test fun rateSessionsFirst() = paparazzi.afterAlone(TS.rateFirst, "Workouts") { RateSessionsSection(it) }
    @Test fun rateSessionsEmpty() = paparazzi.afterAlone(TS.rateEmpty, "Workouts") { RateSessionsSection(it) }
    @Test fun rateCircuitOpen() = paparazzi.afterAlone(TS.circuitOpen, "Circuit") { Column { RateCircuitRow(it) } }
    @Test fun rateCircuitHarder() = paparazzi.afterAlone(TS.circuitRated, "Circuit") { Column { RateCircuitRow(it) } }

    // S9
    @Test fun sweatSectionNew() = paparazzi.afterAlone(TS.sweatEmpty, "Workouts") { SweatSection(it) }
    @Test fun sweatSectionInProgress() = paparazzi.afterAlone(TS.sweatBefore, "Workouts") { SweatSection(it) }
    @Test fun sweatScreenEmpty() = paparazzi.both(TS.sweatEmpty, tab = 2, stack = listOf("workouts", X412.ROUTE + "training/sweat"))
    @Test fun sweatScreenWeighedBefore() = paparazzi.both(TS.sweatBefore, tab = 2, stack = listOf("workouts", X412.ROUTE + "training/sweat"))
    @Test fun sweatScreenResult() = paparazzi.both(TS.sweatResult, tab = 2, stack = listOf("workouts", X412.ROUTE + "training/sweat"))
    @Test fun sweatScreenTooSmall() = paparazzi.both(TS.sweatSmall, tab = 2, stack = listOf("workouts", X412.ROUTE + "training/sweat"))
    @Test fun sweatScreenWeatherOff() = paparazzi.both(TS.sweatWxOff, tab = 2, stack = listOf("workouts", X412.ROUTE + "training/sweat"))
}
