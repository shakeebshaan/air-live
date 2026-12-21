package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** 6.0 critic round 5, group 1: the blockers C-101, C-102, C-77 and C-53a, one test each (made-up numbers). */
class R60_R5Group1Test {
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val today: LocalDate = LocalDate.of(2026, 12, 6)

    // ------------------------------------------------------------ C-101

    /** A yes-no share is tested exactly: 3 of 3 against 50 % is chance (0.25 two-sided), never "p < 0.001". */
    @Test fun c101_aShareIsTestedExactly() {
        val p = Chance.fisherP(3, 3, 100, 200)
        assertTrue("3 of 3 vs 100 of 200: $p", p > 0.2)
        // and Welch on the same 0/1 values is what said p < 0.001
        assertTrue(Chance.welchP(List(3) { 1.0 }, List(100) { 1.0 } + List(100) { 0.0 }) < 0.001)
        // a clear difference still passes: 10 of 10 against 29 of 100
        assertTrue(Chance.fisherP(10, 10, 29, 100) < 0.001)
        // symmetric, and no difference gives 1
        assertEquals(Chance.fisherP(2, 10, 30, 50), Chance.fisherP(30, 50, 2, 10), 1e-9)
        assertEquals(1.0, Chance.fisherP(5, 10, 50, 100), 1e-6)
        // a hand-checked table: 1 of 4 vs 3 of 4 (hypergeometric: two-sided 0.486)
        assertEquals(0.4857, Chance.fisherP(1, 4, 3, 4), 1e-3)
    }

    /** Slumps test their counts only from 8 runs; 3 runs that all share a thing are counts with no p (and no pass). */
    @Test fun c101_slumpCountsNeedEightRunsAndAnExactTest() {
        fun days(lowRuns: List<LongRange>): List<DayRec> {
            val low = lowRuns.flatMap { r -> r.map { today.minusDays(it) } }.toSet()
            return (1L..300L).map { k -> val d = today.minusDays(k); DayRec(d, steps = if (d in low) 4_000 else 8_000) }
        }
        // 3 runs, each ending on a Saturday or Sunday would be 3 of 3; whatever they share, no test under 8 runs
        val three = Patterns.slumps(PatIn(today, days(listOf(40L..42L, 80L..82L, 120L..122L)), zone = zone), SlumpNum.STEPS)
        assertEquals(3, three.runs.size)
        assertTrue(three.counts.all { it.p == null && !it.pass })
        // 9 runs: the counts are tested, each by Fisher's exact test on its counts
        val nine = Patterns.slumps(PatIn(today, days((0 until 9).map { k -> (30L + 25 * k)..(32L + 25 * k) }), zone = zone), SlumpNum.STEPS)
        assertEquals(9, nine.runs.size)
        val wk = nine.counts.first { it.id == "weekend" }
        assertNotNull(wk.p)
        assertTrue(Patterns.TEST_RUNS == 8)
    }

    /** The best-day recipe's share rows use the exact test too (10 of 10 against 29 %: about 4e-6, not 1e-25). */
    @Test fun c101_recipeShareRowsAreExact() {
        // 120 days; the 12 best are all weekends, so "A Saturday or Sunday" is a share row
        val days = (1L..120L).map { k -> val d = today.minusDays(k); DayRec(d, steps = if (d.dayOfWeek.value >= 6 && k <= 90) 20_000 + k.toInt() else 6_000 + (k % 7).toInt() * 10) }
        val r = Patterns.recipe(PatIn(today, days, zone = zone), BestNum.STEPS)
        val row = r.rows.first { it.kind == FeatKind.SHARE && it.id == "weekend" }
        assertEquals(Chance.fisherP(row.hitsBest, row.nBest, row.hitsRest, row.nRest), row.p!!, 1e-12)
    }

    // ------------------------------------------------------------ C-102

    /** Latest is the last weigh-in; the smoothed value is the Trend; one rate (the weigh-ins' line, as Plateau). */
    @Test fun c102_latestIsTheLastWeighInAndOneRate() {
        val w = BurnMath.weight(listOf(Weigh(today.minusDays(14), 80.0, false), Weigh(today.minusDays(7), 79.0, false), Weigh(today, 78.0, true)), today, 75.0)!!
        assertEquals(78.0, w.latest!!, 1e-9)
        assertTrue("trend ${w.trendKg}", w.trendKg!! > 79.0) // the smoothed line lags (79.7)
        assertEquals(ScaleMath.weighSlope(w.weighs, today.minusDays(27), today)!! * 7, w.perWeek!!, 1e-9)
        assertEquals(-1.0, w.perWeek!!, 1e-9)
        // a steady 0.5 kg a week down to 75.5: Latest 75.5 and -0.5 a week (was 78.26 and -0.26)
        val steady = (0..35 step 5).map { k -> Weigh(today.minusDays(35L - k), 78.0 - 0.5 * k / 7.0 * 1.0 - 0.0, false) }
        val s = BurnMath.weight(steady, today, null)!!
        assertEquals(steady.last().kg, s.latest!!, 1e-9)
        assertEquals(-0.5, s.perWeek!!, 1e-6)
    }

    /** Typed weigh-ins (weights.csv, Burn's list) join the weight history; the band never weighs. */
    @Test fun c102_typedWeighInsJoinTheHistory() {
        val weighs = listOf(Weigh(today.minusDays(3), 71.0, true), Weigh(today, 70.5, true))
        val trend = BurnMath.weight(weighs, today, null)
        val s = UiState(burn = BurnUi(ins = BurnIns(weight = trend)))
        val over = HistOverlay.of("weight", s)
        assertEquals(mapOf(today.minusDays(3) to 71.0, today to 70.5), over)
        // no band day line holds a weight, yet the history has both weigh-ins
        val data = HistOverlay.series(Metrics.byKey.getValue("weight"), listOf(DayRec(today.minusDays(1), steps = 5_000)), emptyMap(), today, over)!!
        assertEquals(71.0, data.at(today.minusDays(3))!!, 1e-9)
        assertEquals(70.5, data.at(today)!!, 1e-9)
        assertNull(data.at(today.minusDays(1)))
        // a band weight on a typed day: the typed one wins (Burn's rule)
        val both = HistOverlay.series(Metrics.byKey.getValue("weight"), listOf(DayRec(today, weight = 72.0)), emptyMap(), today, over)!!
        assertEquals(70.5, both.at(today)!!, 1e-9)
    }

    /** number:steps: a phone-only day is a bar, and a day the phone counted more reads the merged count. */
    @Test fun c97_stepsHistoryReadsMergedSteps() {
        val phone = mapOf(
            today.minusDays(2) to DaySteps(today.minusDays(2), band = 5_100, phone = 1_300),
            today.minusDays(1) to DaySteps(today.minusDays(1), band = null, phone = 3_000),
        )
        val s = UiState(phoneDays = phone)
        val data = HistOverlay.series(Metrics.byKey.getValue("steps"), listOf(DayRec(today.minusDays(2), steps = 5_100), DayRec(today.minusDays(3), steps = 9_000)), emptyMap(), today, HistOverlay.of("steps", s))!!
        assertEquals(6_400.0, data.at(today.minusDays(2))!!, 1e-9)
        assertEquals(3_000.0, data.at(today.minusDays(1))!!, 1e-9)
        assertEquals(9_000.0, data.at(today.minusDays(3))!!, 1e-9)
    }

    // ------------------------------------------------------------ C-77

    /** Records' calendar, Your week and the milestones judge each day at its own goal on merged steps (GoalDays). */
    @Test fun c77_eachDayAtItsOwnGoalOnMergedSteps() {
        // 40 days of 8,600-9,200 steps (the phone added 700 on each of the last 10), a 10,000 week goal eased to 8,000 today
        val year = (0L..39L).map { k -> today.minusDays(k).let { d -> DayRec(d, steps = 8_600 + (k % 7).toInt() * 100 - (if (k < 10) 700 else 0)) } }
        val phone = (0L..9L).associate { k -> today.minusDays(k).let { d -> d to DaySteps(d, band = 8_600 + (k % 7).toInt() * 100 - 700, phone = 700) } }
        val s = UiState(phoneDays = phone)
        val by = GoalDays.steps(s, year, null, zone)
        for (k in 0L..9L) assertEquals(8_600 + (k % 7).toInt() * 100, by[today.minusDays(k)])
        val goalOf: (LocalDate) -> Int = { d -> if (d == today) 8_000 else 8_500 }
        // every day at its own goal: all 40 met (the band-only count missed the last 10)
        assertEquals(40, by.keys.count { GoalDays.met(by[it], goalOf(it)) })
        val rec = Insights.records(year, today, goal = 8_000, goalOf = goalOf, phone = phone.mapValues { it.value.total!! })!!
        assertEquals(40, rec.current)
        assertFalse(rec.oneGoal)
        assertEquals("your step goal", GoalDays.runWhat(rec))
        assertEquals("at that day's goal", GoalDays.atGoal(listOf(8_000, 8_500)))
        assertEquals("at your goal of 8,500", GoalDays.atGoal(listOf(8_500, 8_500)))
        // a goal raised to 10,400 today does not make "14 days of 10,400+" out of days that never reached it
        val raised = Insights.records(year, today, goal = 10_400, goalOf = { d -> if (d == today) 10_400 else 8_500 }, phone = phone.mapValues { it.value.total!! })!!
        assertEquals(39, raised.current) // today has not reached 10,400; the 39 days before reached their own 8,500
        assertEquals("your step goal", GoalDays.runWhat(raised))
        // milestones: today's merged steps count, and the run is named for its own goals
        val m = Ranks.miles(MileIn(today, year, stepRun = 39, stepGoal = 8_000, todaySteps = 8_600, runWhat = GoalDays.runWhat(raised)))
        val run = m.first { it.id == "run.steps" }
        assertTrue(run.title, run.title.endsWith("run of your step goal"))
        assertTrue(run.sub, run.sub.contains("today included"))
    }

    /** The weekly story's sum counts each day of the week at its own goal on merged steps. */
    @Test fun c77_weekSumCountsMergedStepsAtEachDaysGoal() {
        val from = today.minusDays(6)
        val year = (0L..6L).map { k -> DayRec(from.plusDays(k), steps = 9_500) }
        val phone = mapOf(from to DaySteps(from, band = 9_500, phone = 700))
        val ins = Ins(today, year = year, story = Story(from, today, emptyList(), null, null, "", true))
        val s = UiState(phoneDays = phone, ins = ins)
        val wk = Sums.week(ins, s, zone)!!
        // the default goal is 10,000 on each day: only the day the phone lifted to 10,200 is at it; round 6 C-149: today
        // (not over, 9,500) counts only once it reaches its goal, so 6 days are counted
        assertEquals("1 of 6", wk.result)
        assertTrue(wk.lines.last(), wk.lines.last().startsWith("1 of 6 days at your goal of"))
    }

    // ------------------------------------------------------------ C-53a

    /** Zones today and Today's heart read only today's minutes: yesterday's read and yesterday's merged day are not today's. */
    @Test fun c53a_dayMinutesNeverShowYesterdayAsToday() {
        val z = heartZone // the page's zone (the phone's)
        val now = today.atTime(0, 40).atZone(z).toInstant()
        val yesterday = today.minusDays(1)
        val mins = List(1440) { if (it in 600..700) 120 else null }
        val oldRead = BandDay(source = "org.example.band", excluded = emptyMap(), hrMin = mins, readAt = yesterday.atTime(23, 10).atZone(z).toInstant())
        val oldHeart = HeartDay(yesterday, yesterday.atStartOfDay(z).toInstant().toEpochMilli(), IntArray(1440) { if (it in 600..700) 120 else 0 }, IntArray(1440), IntArray(1440), ByteArray(1440), null, 1440, emptyList())
        val s = UiState(history = oldRead, heartToday = oldHeart)
        // after midnight, before today's first read: nothing, never yesterday's minutes as today's
        assertNull(dayMinutes(s, today))
        // today's own read is used
        assertNotNull(dayMinutes(s.copy(history = oldRead.copy(readAt = now)), today))
        // and yesterday's merged day still reads on yesterday
        assertNotNull(dayMinutes(s, yesterday))
    }
}
