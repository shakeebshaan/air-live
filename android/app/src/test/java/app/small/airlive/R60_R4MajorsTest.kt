package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** 6.0 critic round 4, the majors (group 4): one test per finding that has logic to pin down. */
class R60_R4MajorsTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 6)
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = day.atTime(h, m).atZone(zone).toInstant()

    // ---------------------------------------------------------------- C-81: a night split by a mid-morning wake

    @Test fun c81ANightSplitAfterNineIsOneNightNotANightAndANap() {
        val a = Sleep(at(d, 5), at(d, 10, 50), 330)
        val b = Sleep(at(d, 11, 20), at(d, 13, 30), 125) // nap-like on its own (starts 11:20, 2h 10m)
        val (n, naps) = DayMath.nightAndNaps(d, zone, listOf(a, b))
        assertNotNull(n)
        assertEquals(at(d, 5), n!!.start)
        assertEquals(at(d, 13, 30), n.end) // wake 13:30, not 10:50
        assertEquals(455, n.asleep)
        assertTrue("the tail is never also a nap", naps.isEmpty())
        // two naps half an hour apart stay two naps, and never the night
        val n1 = Sleep(at(d, 14), at(d, 14, 40), 35)
        val n2 = Sleep(at(d, 15, 10), at(d, 15, 50), 35)
        val (nn, nps) = DayMath.nightAndNaps(d, zone, listOf(n1, n2))
        assertNull(nn)
        assertEquals(2, nps.size)
    }

    // ---------------------------------------------------------------- C-82: a short doze is not last night all morning

    @Test fun c82AShortDozeIsTheNightOnlyOnceNoLongerSleepCanEndThatDay() {
        val doze = Sleep(at(d, 0, 30), at(d, 1, 15), 45)
        // 08:00, the main sleep (05:00-13:30) still running or not synced: no night yet
        assertNull(DayMath.nightAndNaps(d, zone, listOf(doze), now = at(d, 8)) { 200 }.first)
        // the user has been up and walking since (1,000+ steps after it): the doze was the night
        assertEquals(doze, DayMath.nightAndNaps(d, zone, listOf(doze), now = at(d, 15)) { 1500 }.first)
        // the day is over: it was the night
        assertEquals(doze, DayMath.nightAndNaps(d, zone, listOf(doze), now = at(d.plusDays(1), 0, 5)) { 0 }.first)
        // a closed day (now unknown, the archive's older days) as before
        assertEquals(doze, DayMath.nightAndNaps(d, zone, listOf(doze)).first)
        // once the main sleep syncs it is the night, the doze 3h 45m before it is not
        val main = Sleep(at(d, 5), at(d, 13, 30), 480)
        assertEquals(main, DayMath.nightAndNaps(d, zone, listOf(doze, main), now = at(d, 14)) { 0 }.first)
        // the band's day read picks the same
        val rows = listOf(HcRow(Kind.SLEEP, "band", doze.start, doze.end, 45.0))
        assertNull(BandHistory.mainNight(rows, at(d, 0), zone, now = at(d, 8)) { 0 })
        assertNotNull(BandHistory.mainNight(rows, at(d, 0), zone, now = at(d, 15)) { 1200 })
    }

    // ---------------------------------------------------------------- C-83: a joined night adds up with itself

    @Test fun c83AJoinedNightCountsItsGapAwakeOnEveryPageAndNoMinuteTwice() {
        // no stages: 04:30-07:00 + 07:40-12:30 = 8 h in bed, 7h 20m in its parts, 40 min between
        val a = Sleep(at(d, 4, 30), at(d, 7), 150)
        val b = Sleep(at(d, 7, 40), at(d, 12, 30), 290)
        val n = DayMath.join(listOf(a, b), zone).single()
        assertEquals(480, n.inBed)
        assertEquals(440, n.asleep)
        assertEquals("7\u00A0h\u00A020\u00A0m asleep of 8\u00A0h in bed · the 40\u00A0min between its parts awake (no stages from the band)", asleepOfInBed(n)) // round 5 P-87: one format
        // overlapping sessions: stage minutes capped at the time in bed
        val o1 = Sleep(at(d, 0), at(d, 6), 340, 80, 200, 60, 20)
        val o2 = Sleep(at(d, 5), at(d, 8, 30), 200, 40, 120, 40, 10)
        val j = DayMath.join(listOf(o1, o2), zone).single()
        assertEquals(510, j.inBed)
        assertTrue("stages ${j.deep}+${j.light}+${j.rem}+${j.awake}", (j.deep!! + j.light!! + j.rem!! + j.awake!!) <= j.inBed)
        // the band's day: the gap counts as awake (Last night = the score page), overlapping stage rows count once
        val night = HcRow(Kind.SLEEP, "band", at(d, 4, 30), at(d, 12, 30), 440.0)
        val sessions = listOf(HcRow(Kind.SLEEP, "band", a.start, a.end, 150.0), HcRow(Kind.SLEEP, "band", b.start, b.end, 290.0))
        assertEquals(40, BandHistory.gapMin(sessions, night))
        val st = BandHistory.clipStages(listOf(
            HcRow(Kind.LIGHT, "band", at(d, 1), at(d, 3), 120.0),
            HcRow(Kind.LIGHT, "band", at(d, 2), at(d, 4), 120.0), // overlaps the first by an hour
        ))
        assertEquals(180.0, st.sumOf { it.value }, 0.0)
    }

    // ---------------------------------------------------------------- C-61: the morning brief's last night

    @Test fun c61TheMorningBriefNeverCallsTheNightBeforeLastLastNight() {
        val y = DayRec(d.minusDays(1), night = Sleep(at(d.minusDays(1), 0), at(d.minusDays(1), 7), 400))
        assertNull(Brief.lastNight(listOf(y), d))
        val t = DayRec(d, night = Sleep(at(d, 0), at(d, 7), 410))
        assertEquals(d, Brief.lastNight(listOf(y, t), d)!!.first)
    }

    // ---------------------------------------------------------------- P-49: the heart graph's floor

    @Test fun p49TheAxisFloorIsTheTenUnderTheLowNotAWholeStepLower() {
        val ax = HeartRead.yAxis(52f, 170f)
        assertEquals(40, ax.lo)
        assertTrue(ax.lines.all { it % ax.step == 0 && it >= ax.lo })
        assertTrue(ax.lines.size in 3..6)
    }

    // ---------------------------------------------------------------- C-91: one heartbeat count

    @Test fun c91TheHeartGraphsTotalBeatsIsTheHeartbeatsEstimate() {
        val hr = IntArray(600) { if (it % 7 == 3) 0 else 60 + it % 30 } // gaps of a minute here and there
        val n = DayNumbers.of(hr, 600, 0L, { false }, null)
        assertEquals(DayMath.beats(hr, 600), n.beats)
    }

    // ---------------------------------------------------------------- C-95: the budget's second step

    @Test fun c95StillOverAfterTheStepDownRestsAutoRecordForTheDay() {
        val h = 3_600_000L
        fun hour(pct: Double) = PwrHour(0L, h, 50.0, pct, null, 0.0, 0L, 0L, false)
        assertTrue(PowerBudget.restDay(true, hour(1.3)))
        assertTrue("first hour over only steps down", !PowerBudget.restDay(false, hour(1.3)))
        assertTrue("back under 1 %: no rest", !PowerBudget.restDay(true, hour(0.9)))
        assertTrue("a short log is not judged", !PowerBudget.restDay(true, PwrHour(0L, h / 4, 50.0, 2.0, null, 0.0, 0L, 0L, false)))
    }

    // ---------------------------------------------------------------- C-58: the maximum in use

    @Test fun c58TheFatBurnBandUsesTheMaximumInUse() {
        val b = BurnBand()
        assertEquals(108, b.lo(40)) // 60 % of 220 - 40 = 180
        assertEquals(115, b.lo(40, 192)) // 60 % of a measured 192
        assertEquals(134, b.hi(40, 192))
        assertEquals("64 % to your est. max", Zones(35, 60).pctShort(140))
    }

    // ---------------------------------------------------------------- C-66: no resting rate older than 30 days

    @Test fun c66RestPickNeverReachesPast30Days() {
        val rests = mapOf(d.minusDays(40) to 55, d.minusDays(3) to 58)
        assertEquals(58 to d.minusDays(3), RestPick.pick(d, rests))
        assertNull(RestPick.pick(d, mapOf(d.minusDays(40) to 55)))
    }

    // ---------------------------------------------------------------- C-64: a tagged day pauses the goal on MOVE's board

    @Test fun c64ATaggedDayIsNeitherAMissNorAHit() {
        val days = (7 downTo 1).map { d.minusDays(it.toLong()) }.mapIndexed { i, x -> x to (if (i == 2) 1_200 else 11_000) }
        val w = RlWeek.Week(days, days.sumOf { it.second }, 7, null, null)
        assertEquals(6 to 7, w.goalMet({ 10_000 }, emptySet()))
        val sick = setOf(days[2].first)
        assertEquals(6 to 6, w.goalMet({ 10_000 }, sick))
        assertEquals("Goal paused: sick day", DayTags.goalPause(days[2].first, mapOf(days[2].first to "sick")))
    }

    // ---------------------------------------------------------------- C-65: hours asleep are not "not moved"

    @Test fun c65HoursAsleepAreLeftOutOfHoursMoved() {
        val night = Sleep(at(d.minusDays(1), 23, 20), at(d, 8, 30), 520)
        val hours = 7 until 22
        val asleep = HoursMoved.asleepHours(d, zone, hours, listOf(night))
        assertEquals(setOf(7, 8), asleep) // 07:00-08:00 all asleep, 08:00-08:30 half
        val tiles = hours.map { h -> HourTile(h, if (h in 10..12) 400 else 0, false) }
        val hm = HoursMoved.of(tiles, 13 * 60, asleep)!!
        assertEquals(3, hm.lit)
        assertEquals(4, hm.soFar) // 09:00 to 13:00, not 07:00 and 08:00
        assertEquals(2, hm.asleep)
        assertTrue(hm.window(), hm.window().endsWith(" · 2 h asleep, not counted"))
        // a lit hour counts even inside a sleep (up early and walking)
        val early = tiles.map { if (it.hour == 7) it.copy(steps = 900) else it }
        assertEquals(4, HoursMoved.of(early, 13 * 60, asleep)!!.lit)
        assertEquals(0, HoursMoved.of(tiles, 13 * 60)!!.asleep)
    }

    // ---------------------------------------------------------------- P-54: one step timeline

    @Test fun p54TheGoalPassedTimeAndTheStepsLineReadOneSeries() {
        val bins = List(24 * 6) { i -> if (i in 42..47 || i in 108..113) 900 else 20 } // 07:00-08:00 and 18:00-19:00 walks
        val goal = 10_000
        val crossed = RlPace.crossedAt(bins, goal)!!
        val line = StepsNow.byHour(bins, 24, emptyList())
        val firstHour = line.indexOfFirst { it >= goal }
        assertEquals("the line passes the goal in the hour the board says", (crossed - 1) / 60, firstHour)
        assertEquals(bins.sum(), line.last())
        assertEquals(listOf(5, 9), StepsNow.byHour(emptyList(), 2, listOf(5, 9, 14))) // no bins: the forecast's hours
    }

    // ---------------------------------------------------------------- P-55: typed food in the 30-day line

    @Test fun p55TypedFoodWinsInTheThirtyDayLine() {
        val hc = (10 downTo 1).map { DayPoint(d.minusDays(it.toLong()), 2_300.0) }
        val out = (10 downTo 1).map { DayPoint(d.minusDays(it.toLong()), 2_400.0) }
        val noon = { x: LocalDate -> at(x, 13).toEpochMilli() }
        val typed = listOf(noon(d.minusDays(1)) to 1_000, noon(d.minusDays(1)) + 3_600_000 to 500, noon(d.minusDays(12)) to 1_800)
        val t = Insights.withTypedFood(mapOf(Kind.FOOD_KCAL to hc, Kind.TOTAL_KCAL to out), typed) { DayClock.dayOfMs(it, zone, 0) }
        val food = t.getValue(Kind.FOOD_KCAL).associate { it.date to it.value }
        assertEquals(1_500.0, food[d.minusDays(1)]!!, 0.0) // typed wins on its day
        assertEquals(2_300.0, food[d.minusDays(2)]!!, 0.0)
        assertEquals(1_800.0, food[d.minusDays(12)]!!, 0.0) // a typed-only day joins
        assertEquals(11, food.size)
        val bal = Insights.balance(t, d)!!
        assertEquals(11, bal.days)
        assertEquals((2_300.0 * 9 + 1_500) / 10, bal.kcalIn!!, 0.01) // the 10 days with both sides
    }

    // ---------------------------------------------------------------- P-60: Health Connect off on HEART

    @Test fun p60HeartAndWorkoutsKnowHealthConnectIsOff() {
        val off = UiState().copy(setup = SetupUi(snap = PermSnapshot(sdk = 35, hcWanted = setOf("hc")), seen = true))
        assertNotNull(needs("history", off))
        assertNotNull(needs("workouts", off))
        assertNotNull(needs("steps", off))
        val on = UiState().copy(setup = SetupUi(snap = PermSnapshot(sdk = 35, hcWanted = setOf("hc"), hcGranted = setOf("hc")), seen = true))
        assertNull(needs("history", on))
        assertNull(needs("workouts", on))
    }
}
