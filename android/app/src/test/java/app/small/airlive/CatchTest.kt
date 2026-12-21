package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 4.14b fork C: X11-X16 (CatchMath) and X14's rules (CatchNudge). Made-up traces only, never a real person's values. */
class CatchTest {
    private val sun = LocalDate.of(2026, 12, 6)
    private val z = Zones(35, 58) // made up: zone 2 starts at 134 bpm; 120 bpm = 1 active credit, 150 bpm = 2

    /** A made-up day's steps a minute: [rate] from 08:00 to 18:00. */
    private fun stepsDay(rate: Int) = IntArray(1440) { if (it in 480 until 1080) rate else 0 }

    /** A made-up past day worn all day: 60 minutes at 120 bpm from 08:00, 70 bpm otherwise. */
    private fun pastDay(d: LocalDate, rate: Int): Minutes = Minutes.made(d, IntArray(1440) { if (it in 480 until 540) 120 else 70 }, stepsDay(rate))

    private val rates = listOf(10, 12, 14) // the three Sundays before, newest first

    private val curves: Map<CatchKind, Map<LocalDate, IntArray>> by lazy {
        val out = HashMap<CatchKind, HashMap<LocalDate, IntArray>>()
        rates.forEachIndexed { i, r ->
            val d = sun.minusWeeks(i + 1L)
            for ((k, a) in CatchMath.curves(pastDay(d, r), z)!!) out.getOrPut(k) { HashMap() }[d] = a
        }
        out
    }

    private val days: List<DayRec> = listOf(
        DayRec(sun.minusWeeks(1), steps = 6000, distM = 4000.0, kcal = 2400.0, climbM = 10.0),
        DayRec(sun.minusWeeks(2), steps = 7200, distM = 5000.0, kcal = 2600.0, climbM = 20.0),
        DayRec(sun.minusWeeks(3), steps = 8400, distM = 6000.0, kcal = 2800.0),
    )

    /** Seven full made-up days of the band's calories by the hour, flat (half the day's burn by 12:00). */
    private val burns = (1L..7L).map { PriceDayBurn(sun.minusDays(it), List(24) { 100.0 }, 1440, 1440) }

    private val todayBurn = PriceDayBurn(sun, List(24) { if (it < 12) 100.0 else 0.0 }, 720, 720)

    private fun todayIn(
        phone: Int? = 300, zones: Zones? = z, kcal: PriceDayBurn? = todayBurn, burnDays: List<PriceDayBurn> = burns,
        bpm: IntArray? = IntArray(1440) { if (it in 480 until 510) 120 else if (it < 600) 70 else 0 },
    ) = CatchIn(
        CatchToday(sun, 720, steps = stepsDay(8), stepsTo = 700, phoneSteps = phone, bpm = bpm, kcal = kcal, distKm = 1.5, distTo = 720, climbM = 5.0, climbTo = 720),
        sun, days, emptyMap(), curves, zones, burns = burnDays, now = 1L,
    )

    private fun row(i: CatchIn, k: CatchKind) = CatchMath.pace(i).first { it.kind == k }

    // ------------------------------------------------------------ minutes

    @Test fun activeCreditAndZoneMinuteFollowTheAppsRules() {
        assertEquals(0, CatchMath.activeCredit(0, z))
        assertEquals(0, CatchMath.activeCredit(100, z))
        assertEquals(1, CatchMath.activeCredit(120, z))
        assertEquals(2, CatchMath.activeCredit(150, z))
        assertEquals(0, CatchMath.zoneMinute(120, z))
        assertEquals(1, CatchMath.zoneMinute(150, z))
        assertEquals(0, CatchMath.zoneMinute(0, z))
    }

    @Test fun curvesNeedEightHoursWorn() {
        val short = Minutes.made(sun, IntArray(1440) { if (it < 479) 70 else 0 }, stepsDay(10))
        assertNull(CatchMath.curves(short, z))
        val enough = Minutes.made(sun, IntArray(1440) { if (it < 480) 70 else 0 }, stepsDay(10))
        val c = CatchMath.curves(enough, z)!!
        assertEquals(setOf(CatchKind.STEPS, CatchKind.ACTIVE, CatchKind.ZONE), c.keys)
        assertEquals(6000, c.getValue(CatchKind.STEPS).last())
        // no heart zones: the steps curve only
        assertEquals(setOf(CatchKind.STEPS), CatchMath.curves(enough, null)!!.keys)
    }

    @Test fun dayMinsFindSteadyWalkingAndCircuits() {
        val hr = IntArray(1440) { 70 }
        val st = IntArray(1440)
        for (i in 600 until 610) { st[i] = 110; hr[i] = 120 } // 10 minutes of steady walking
        for (i in 700 until 703) st[i] = 100 // 3 minutes: too short to count
        for (i in 800 until 810) { st[i] = 150; hr[i] = 150 } // a circuit, faster than walking
        val m = CatchMath.dayMins(Minutes.made(sun, hr, st), z, 0L, listOf(800 * 60_000L to 810 * 60_000L))
        assertEquals(1440, m.worn)
        assertEquals(2900, m.steps)
        assertEquals(30, m.active) // 10 x 1 + 10 x 2
        assertEquals(10, m.zone)
        assertEquals(10, m.walkMin)
        assertEquals(1100, m.walkSteps)
        assertEquals(10, m.walkHr)
        assertEquals(10, m.walkActive)
        assertEquals(0, m.walkZone)
        assertEquals(listOf(CircuitMins(800 * 60_000L, 10, 1500, 20, 10)), m.circuits)
    }

    @Test fun dayMinsWornUnderEightHoursHaveNoActiveMinutes() {
        val m = CatchMath.dayMins(Minutes.made(sun, IntArray(1440) { if (it < 400) 120 else 0 }, IntArray(1440)), z, 0L)
        assertEquals(400, m.worn)
        assertNull(m.active)
        assertNull(m.zone)
        assertNull(CatchMath.dayMins(Minutes.made(sun, IntArray(1440) { 120 }, IntArray(1440)), null, 0L).active)
    }

    @Test fun valuesLeaveShortWearOutOfTheUsualOnly() {
        val d = listOf(DayRec(sun.minusDays(1), steps = 900, wear = 300), DayRec(sun.minusDays(2), steps = 8000, wear = 900), DayRec(sun.minusDays(3), steps = 7000))
        assertEquals(setOf(sun.minusDays(2), sun.minusDays(3)), CatchMath.values(CatchKind.STEPS, d, emptyMap(), true).keys)
        assertEquals(3, CatchMath.values(CatchKind.STEPS, d, emptyMap(), false).size)
        val dist = CatchMath.values(CatchKind.DIST, listOf(DayRec(sun, distM = 4500.0)), emptyMap(), false)
        assertEquals(4.5, dist.getValue(sun), 1e-9)
        val mins = mapOf(sun to DayMins(sun, 900, 5000, 42, 7), sun.minusDays(1) to DayMins(sun.minusDays(1), 300, 100, null, null))
        assertEquals(mapOf(sun to 42.0), CatchMath.values(CatchKind.ACTIVE, emptyList(), mins, true))
        assertEquals(mapOf(sun to 7.0), CatchMath.values(CatchKind.ZONE, emptyList(), mins, false))
        assertEquals(sun.minusWeeks(1), CatchMath.lastDay(CatchKind.KCAL, days, sun))
    }

    // ------------------------------------------------------------ X11 / X12

    /** Critic C-2: the race counts the band's steps only; the phone's 300 since the sync stay a separate number. */
    @Test fun stepsRaceCountsBandOnly() {
        val r = row(todayIn(), CatchKind.STEPS)
        assertNull(r.why)
        assertEquals(700, r.at)
        assertEquals(1760.0, r.now!!, 1e-9) // 220 synced minutes x 8; the phone's 300 are not added
        assertEquals(300, r.phone)
        assertEquals(2640.0, r.usual!!.median, 1e-9) // 220 minutes x 10, 12, 14
        assertEquals(2420.0, r.usual.lo, 1e-9) // middle half: 11 and 13 a minute
        assertEquals(2860.0, r.usual.hi, 1e-9)
        assertEquals(3, r.usual.weeks)
        assertEquals(-880.0, r.diff!!, 1e-9)
        assertTrue(r.behind)
        assertEquals("Ghost 880 steps ahead at 11:40", CatchMath.raceLine(r))
        assertEquals("Behind by 880 steps", CatchMath.byWords(r))
        assertEquals(Tone.WATCH to "Behind", CatchMath.status(r))
        assertEquals("below your normal spread (2,420–2,860)", CatchMath.spreadWords(r))
        // today's line ends at the band's last sync: no phone tail added on top
        assertEquals(700 to 1760.0, r.line.last())
        assertEquals(0 to 0.0, r.line.first())
        // the usual curve: whole day 6,000, 7,200, 8,400
        assertEquals(7200.0, r.curve!!.end, 1e-9)
        assertEquals(7200.0, r.day!!.median, 1e-9)
    }

    @Test fun stepsWithoutThePhoneStopAtTheSync() {
        val r = row(todayIn(phone = null), CatchKind.STEPS)
        assertEquals(700, r.at)
        assertEquals(1760.0, r.now!!, 1e-9)
        assertEquals(2640.0, r.usual!!.median, 1e-9) // 220 x 12
        assertNull(r.phone)
    }

    @Test fun aheadAndEvenRead() {
        val ahead = PaceRow(CatchKind.STEPS, 3500.0, 720, UsualOf(2880.0, 2640.0, 3120.0, 3, emptyList()), null)
        assertEquals("You are 620 ahead at 12:00", CatchMath.raceLine(ahead))
        assertEquals(Tone.GOOD to "Ahead", CatchMath.status(ahead))
        assertEquals("above your normal spread (2,640–3,120)", CatchMath.spreadWords(ahead))
        val even = ahead.copy(now = 2890.0)
        assertEquals("Even with the ghost at 12:00", CatchMath.raceLine(even))
        assertEquals("On par with your usual", CatchMath.byWords(even))
        assertEquals(Tone.NEUTRAL to "On par", CatchMath.status(even))
        assertEquals("inside your normal spread (2,640–3,120)", CatchMath.spreadWords(even))
        // ahead but inside the spread: neutral, the word says which side
        assertEquals(Tone.NEUTRAL to "Ahead", CatchMath.status(ahead.copy(now = 3000.0)))
    }

    @Test fun activeAndZoneMinutesNeedZonesAndHeartReadings() {
        val a = row(todayIn(), CatchKind.ACTIVE)
        assertEquals(600, a.at)
        assertEquals(30.0, a.now!!, 1e-9)
        assertEquals(60.0, a.usual!!.median, 1e-9)
        assertTrue(a.behind)
        assertEquals(Tone.WATCH to "Behind", CatchMath.status(a))
        val zr = row(todayIn(), CatchKind.ZONE)
        assertEquals(0.0, zr.diff!!, 1e-9)
        assertEquals("On par with your usual", CatchMath.byWords(zr))
        assertEquals("Needs your age and a resting heart rate for heart zones", row(todayIn(zones = null), CatchKind.ACTIVE).why)
        assertEquals("No heart readings from your band today yet", row(todayIn(bpm = null), CatchKind.ZONE).why)
        assertNull(row(todayIn(bpm = null), CatchKind.ZONE).diff)
    }

    @Test fun tooFewWeeksHidesTheRaceAndSaysWhy() {
        val two = curves.mapValues { (_, m) -> m.filterKeys { it != sun.minusWeeks(3) } }
        val i = todayIn()
        val r = row(CatchIn(i.today, sun, days, emptyMap(), two, z, burns = burns), CatchKind.STEPS)
        assertNull(r.diff)
        assertFalse(r.ok)
        assertEquals("Your usual needs 3 Sundays of the last 8 weeks; it has 2", r.why)
        assertNull(CatchMath.raceLine(r))
        assertNull(CatchMath.status(r))
        val none = row(CatchIn(i.today, sun, days, emptyMap(), emptyMap(), z), CatchKind.STEPS)
        assertEquals("No Sundays in the last 8 weeks with the band worn 8 hours or more", none.why)
    }

    @Test fun taggedDaysAreLeftOutOfTheCurve() {
        val i = todayIn()
        val r = row(CatchIn(i.today, sun, days, emptyMap(), curves, z, skip = setOf(sun.minusWeeks(1))), CatchKind.STEPS)
        assertEquals(2, r.curve!!.weeks)
        assertEquals("Your usual needs 3 Sundays of the last 8 weeks; it has 2", r.why)
    }

    @Test fun noStepsAtAllSaysSo() {
        val r = row(CatchIn(CatchToday(sun, 720), sun, days, emptyMap(), curves, z), CatchKind.STEPS)
        assertEquals("No steps synced today yet", r.why)
        assertEquals(3, r.curve!!.weeks)
    }

    @Test fun bandCaloriesUseTheBandsOwnHourlyShare() {
        val r = row(todayIn(), CatchKind.KCAL)
        assertNull(r.why)
        assertEquals(720, r.at)
        assertEquals(1200.0, r.now!!, 1e-9)
        assertEquals(0.5, r.share!!, 1e-9)
        assertEquals(7, r.shareDays)
        assertEquals(2600.0, r.day!!.median, 1e-9)
        assertEquals(1300.0, r.usual!!.median, 1e-9)
        assertEquals(1250.0, r.usual.lo, 1e-9)
        assertTrue(r.behind)
        assertEquals("your band's calories by the hour, the middle of your newest 7 full days", r.shareFrom)
        val few = row(todayIn(burnDays = burns.take(3)), CatchKind.KCAL)
        assertNull(few.diff)
        assertEquals("The share of your calories by this hour needs 7 full days of the band's calories by the hour; it has 3", few.why)
        val none = row(todayIn(kcal = null), CatchKind.KCAL)
        assertNull(none.now)
        assertEquals("No band calories synced today; last on Sun 29 Nov", none.why)
        // yesterday's blocks are not today's
        assertEquals("No band calories synced today; last on Sun 29 Nov", row(todayIn(kcal = todayBurn.copy(date = sun.minusDays(1))), CatchKind.KCAL).why)
    }

    @Test fun distanceAndClimbUseTheStepsCurvesShare() {
        val r = row(todayIn(), CatchKind.DIST)
        assertEquals(0.4, r.share!!, 1e-9) // 240 of 600 walking minutes by 12:00
        assertEquals(5.0, r.day!!.median, 1e-9)
        assertEquals(2.0, r.usual!!.median, 1e-9)
        assertEquals("Behind by 0.5 km", CatchMath.byWords(r))
        assertEquals("your steps curve, the middle of 3 Sundays", r.shareFrom)
        // climb has two Sundays: thin, said
        val c = row(todayIn(), CatchKind.CLIMB)
        assertNull(c.diff)
        assertEquals(5.0, c.now!!, 1e-9)
        assertEquals("Your usual needs 3 Sundays of the last 8 weeks; it has 2", c.why)
    }

    @Test fun paceRowsComeInOrder() {
        assertEquals(CatchKind.entries.toList(), CatchMath.pace(todayIn()).map { it.kind })
    }

    // ------------------------------------------------------------ X13

    private val basis = PlanBasis(
        40, 4400, 40, 40, 0,
        listOf(CircuitMins(1L, 10, 1500, 20, 10), CircuitMins(2L, 10, 1300, 18, 8)),
    )

    @Test fun planPicksTheShorterMove() {
        val steps = CatchMath.plan(row(todayIn(), CatchKind.STEPS), basis)!!
        assertEquals(880.0, steps.gap, 1e-9) // C-2: the band's steps only (the phone's 300 are not added)
        assertEquals(8, steps.walk) // 880 / 110 a minute, rounded up
        assertEquals(1, steps.circuits)
        assertEquals(10, steps.circuitMin)
        assertEquals(CatchPlan.Move.WALK, steps.pick)
        assertEquals("A walk of 8 minutes at your usual pace closes it", CatchMath.planWords(steps))
        val active = CatchMath.plan(row(todayIn(), CatchKind.ACTIVE), basis)!!
        assertEquals(30, active.walk)
        assertEquals(2, active.circuits) // 30 / 19, rounded up
        assertEquals(CatchPlan.Move.CIRCUITS, active.pick)
        assertEquals("2 circuits close it (about 10 minutes each)", CatchMath.planWords(active))
    }

    @Test fun planWalksNeverReachZoneTwo() {
        val r = PaceRow(CatchKind.ZONE, 2.0, 600, UsualOf(14.0, 10.0, 18.0, 4, emptyList()), null)
        val p = CatchMath.plan(r, basis)!!
        assertNull(p.walk)
        assertEquals(2, p.circuits) // 12 / 9
        assertEquals(CatchPlan.Move.CIRCUITS, p.pick)
        assertEquals("A walk of 1 minute at your usual pace closes it",
            CatchMath.planWords(p.copy(pick = CatchPlan.Move.WALK, walk = 1)))
        assertEquals("1 circuit closes it (about 10 minutes)", CatchMath.planWords(p.copy(circuits = 1)))
    }

    @Test fun noPlanWhenNotBehindOrForDayTotals() {
        val ahead = PaceRow(CatchKind.STEPS, 3500.0, 720, UsualOf(2880.0, 2640.0, 3120.0, 3, emptyList()), null)
        assertNull(CatchMath.plan(ahead, basis))
        assertNull(CatchMath.plan(row(todayIn(), CatchKind.DIST), basis))
        assertNull(CatchMath.plan(row(todayIn(), CatchKind.KCAL), basis))
    }

    @Test fun noHistoryMeansNoMoveAndSaysWhy() {
        val p = CatchMath.plan(row(todayIn(), CatchKind.STEPS), PlanBasis(0, 0, 0, 0, 0, emptyList()))!!
        assertNull(p.pick)
        assertEquals("Nothing in your history closes it yet: under 30 minutes of steady walking in the last 8 weeks, and 0 circuits logged (needs 2)", CatchMath.planWords(p))
    }

    @Test fun basisLooksBackEightWeeksWithoutTaggedDays() {
        fun dm(d: LocalDate) = DayMins(d, 900, 5000, 30, 5, 20, 2200, 20, 20, 0, listOf(CircuitMins(d.toEpochDay(), 9, 1200, 15, 6)))
        val mins = listOf(sun.minusDays(1), sun.minusDays(2), sun.minusDays(57), sun.minusDays(3), sun).associateWith { dm(it) }
        val b = CatchMath.basis(mins, sun, setOf(sun.minusDays(3)))
        assertEquals(40, b.walkMin)
        assertEquals(4400, b.walkSteps)
        assertEquals(110.0, b.pace!!, 1e-9)
        assertEquals(2, b.circuits.size)
        assertEquals(9.0, b.circuitMinutes!!, 1e-9)
        assertEquals(1200.0, b.perCircuit(CatchKind.STEPS)!!, 1e-9)
        assertEquals(1.0, b.perWalkMinute(CatchKind.ACTIVE)!!, 1e-9)
        // under 30 minutes of walking: no usual pace
        assertNull(CatchMath.basis(mins, sun, setOf(sun.minusDays(1), sun.minusDays(3))).pace)
        assertNull(PlanBasis(0, 0, 0, 0, 0, listOf(CircuitMins(1L, 9, 1200, 15, 6))).perCircuit(CatchKind.STEPS))
    }

    // ------------------------------------------------------------ X15

    private val wed = LocalDate.of(2026, 12, 9)
    private val usual8000: Map<LocalDate, Double> = (1L..70L).associate { wed.minusDays(it) to 8000.0 }

    @Test fun weekAgainstTheUsualWeekMondayFirst() {
        val values = usual8000 + mapOf(wed.minusDays(2) to 9000.0, wed.minusDays(1) to 7000.0)
        val w = CatchMath.week(CatchKind.STEPS, values, values, wed, 3000.0, 4000.0)
        assertEquals(LocalDate.of(2026, 12, 7), w.monday)
        assertEquals(7, w.days.size)
        assertEquals(56000.0, w.usualWeek!!, 1e-9)
        assertEquals(19000.0, w.soFar, 1e-9)
        assertEquals(20000.0, w.usualSoFar!!, 1e-9)
        assertEquals(-1000.0, w.diff!!, 1e-9)
        assertEquals(5, w.left)
        assertEquals(37000.0, w.more!!, 1e-9)
        assertEquals(7400.0, w.perDay!!, 1e-9)
        assertEquals("Each day left needs 7,400 steps (today and 4 more)", CatchMath.weekWords(w))
        assertTrue(w.days[2].today)
        assertTrue(w.days[1].past)
        assertNull(w.days[3].value)
        assertTrue(w.thin.isEmpty())
    }

    @Test fun weekThinWeekdayMeansNoUsualWeek() {
        // Sundays: only the two newest kept
        val values = usual8000.filterKeys { !(it.dayOfWeek == java.time.DayOfWeek.SUNDAY && it.isBefore(wed.minusDays(10))) }
        val w = CatchMath.week(CatchKind.STEPS, values, values, wed, 3000.0, 4000.0)
        assertEquals(listOf(LocalDate.of(2026, 12, 13)), w.thin)
        assertNull(w.usualWeek)
        assertNull(w.usualSoFar)
        assertNull(CatchMath.weekWords(w))
    }

    @Test fun weekReachedAndLastDay() {
        val w = CatchMath.week(CatchKind.STEPS, usual8000, usual8000, wed, 50000.0, 4000.0)
        assertEquals("Your usual week is reached: 10,000 steps over", CatchMath.weekWords(w))
        val sunNext = LocalDate.of(2026, 12, 13)
        val v = (1L..80L).associate { sunNext.minusDays(it) to 8000.0 }
        val last = CatchMath.week(CatchKind.STEPS, v, v, sunNext, 5000.0, null)
        assertEquals(1, last.left)
        assertNull(last.usualSoFar)
        assertEquals("Today needs 3,000 more steps to finish at your usual week", CatchMath.weekWords(last))
        val m30 = (1L..70L).associate { wed.minusDays(it) to 30.0 }
        assertEquals("Each day left needs 30 min (today and 4 more)", CatchMath.weekWords(CatchMath.week(CatchKind.ACTIVE, m30, m30, wed, 0.0, 10.0)))
    }

    @Test fun weekCarriesTags() {
        val w = CatchMath.week(CatchKind.STEPS, usual8000, usual8000, wed, 1000.0, 2000.0, tags = mapOf(wed.minusDays(1) to "sick"))
        assertEquals("sick", w.days[1].tag)
    }

    // ------------------------------------------------------------ X16

    private val usual5000: Map<LocalDate, Double> = (1L..150L).associate { sun.minusDays(it) to 5000.0 }

    @Test fun streakFreezesOnTaggedDaysAndBreaksBelowUsual() {
        val values = (1L..14L).associate { sun.minusDays(it) to if (it == 10L) 4000.0 else 6000.0 }
        val s = CatchMath.streak(CatchKind.STEPS, values, usual5000, sun, 6000.0, skip = setOf(sun.minusDays(5)), window = 14)
        assertEquals(9, s.current)
        assertEquals(9, s.best)
        assertEquals(sun, s.bestEnd)
        assertTrue(s.todayIn)
        assertEquals(1, s.frozenTag)
        assertEquals(0, s.frozenThin)
        assertEquals(13, s.judged)
    }

    @Test fun streakEndsOnAMissingDayAndTodayWaitsForItsUsual() {
        val values = (1L..14L).filter { it != 3L }.associate { sun.minusDays(it) to if (it == 10L) 4000.0 else 6000.0 }
        val s = CatchMath.streak(CatchKind.STEPS, values, usual5000, sun, 4000.0, skip = setOf(sun.minusDays(5)), window = 14)
        assertEquals(2, s.current)
        assertFalse(s.todayIn)
        assertEquals(5, s.best)
        assertEquals(sun.minusDays(4), s.bestEnd)
        assertEquals(0, s.frozenTag)
    }

    @Test fun streakWithThinUsualsJudgesNothing() {
        val thinUsual = (8L..20L).associate { sun.minusDays(it) to 5000.0 }
        val values = (1L..7L).associate { sun.minusDays(it) to 9000.0 }
        val s = CatchMath.streak(CatchKind.STEPS, values, thinUsual, sun, 9000.0, window = 7)
        assertEquals(0, s.judged)
        assertEquals(0, s.current)
        assertEquals(0, s.best)
        assertNull(s.bestEnd)
        assertFalse(s.todayIn)
    }

    // ------------------------------------------------------------ everything

    @Test fun workFillsEveryPart() {
        val mins = rates.withIndex().associate { (i, r) -> sun.minusWeeks(i + 1L) to CatchMath.dayMins(pastDay(sun.minusWeeks(i + 1L), r), z, 0L) }
        val i = todayIn()
        val u = CatchMath.work(CatchIn(i.today, sun, days, mins, curves, z, burns = burns, now = 42L))
        assertTrue(u.ready)
        assertEquals(sun, u.day)
        assertEquals(42L, u.at)
        assertEquals(6, u.rows.size)
        assertEquals(listOf(CatchKind.STEPS, CatchKind.ACTIVE), u.weeks.map { it.kind })
        assertEquals(6, u.streaks.size)
        // nothing walked in the made-up days: no usual pace, no circuits, so the plan says why
        assertNotNull(u.plan(CatchKind.STEPS))
        assertNull(u.plan(CatchKind.STEPS)!!.pick)
        assertEquals(60.0, u.row(CatchKind.ACTIVE)!!.usual!!.median, 1e-9)
        assertNull(u.week(CatchKind.DIST))
    }

    // ------------------------------------------------------------ X14

    private val behind15 = PaceRow(CatchKind.STEPS, 850.0, 900, UsualOf(1000.0, 900.0, 1100.0, 5, emptyList()), null)

    @Test fun nudgeOnlyPastTheMarginOncePerNumber() {
        val steps = setOf(CatchKind.STEPS)
        assertEquals(listOf(behind15), CatchNudge.behind(listOf(behind15), steps, 10, emptySet()))
        assertTrue(CatchNudge.behind(listOf(behind15), steps, 20, emptySet()).isEmpty())
        assertTrue(CatchNudge.behind(listOf(behind15), steps, 10, setOf("steps")).isEmpty())
        assertTrue(CatchNudge.behind(listOf(behind15), setOf(CatchKind.ACTIVE), 10, emptySet()).isEmpty())
        // a thin usual is never nudged about
        assertTrue(CatchNudge.behind(listOf(behind15.copy(usual = behind15.usual!!.copy(weeks = 2))), steps, 10, emptySet()).isEmpty())
        assertTrue(CatchNudge.behind(listOf(behind15.copy(why = "No steps synced today yet")), steps, 10, emptySet()).isEmpty())
    }

    @Test fun nudgeText() {
        val plan = CatchPlan(CatchKind.STEPS, 150.0, 2, null, null, CatchPlan.Move.WALK, null)
        val (title, body) = CatchNudge.text(listOf(behind15), listOf(plan), sun)
        assertEquals("Behind your usual Sunday", title)
        assertEquals("Steps: 850 steps against your usual 1,000 by 15:00. A walk of 2 minutes at your usual pace closes it.", body)
        assertFalse(title.contains("!") || body.contains("!"))
        assertEquals("Steps: 850 steps against your usual 1,000 by 15:00.", CatchNudge.text(listOf(behind15), emptyList(), sun).second)
    }

    @Test fun nudgePrefs() {
        assertEquals(setOf(CatchKind.STEPS), CatchNudge.picked(null))
        assertEquals(setOf(CatchKind.STEPS), CatchNudge.picked("junk"))
        assertEquals(setOf(CatchKind.ACTIVE, CatchKind.ZONE), CatchNudge.picked("active, zone"))
        assertEquals("steps,zone", CatchNudge.pickedText(setOf(CatchKind.ZONE, CatchKind.STEPS)))
        assertNull(CatchNudge.pickedText(emptySet()))
        assertEquals(setOf(CatchKind.STEPS), CatchNudge.toggle(setOf(CatchKind.STEPS), CatchKind.STEPS))
        assertEquals(setOf(CatchKind.STEPS, CatchKind.KCAL), CatchNudge.toggle(setOf(CatchKind.STEPS), CatchKind.KCAL))
        assertEquals(30, CatchNudge.margin("30"))
        assertEquals(20, CatchNudge.margin("25"))
        assertEquals(20, CatchNudge.margin(null))
        assertEquals(660, CatchNudge.at("660"))
        assertEquals(900, CatchNudge.at("600"))
        assertTrue(CatchNudge.quiet(23 * 60, 22 * 60, 7 * 60))
        assertFalse(CatchNudge.quiet(15 * 60, 22 * 60, 7 * 60))
    }

    @Test fun sentLogKeepsFourteenDays() {
        val m = CatchNudge.parseSent("2026-12-06,steps\n2026-12-06,active\nbad\n2026-12-05,nope\n2026-11-01,steps\n")
        assertEquals(setOf("steps", "active"), m[sun])
        assertNull(m[sun.minusDays(1)])
        assertEquals(setOf("steps"), m[LocalDate.of(2026, 11, 1)])
        assertEquals("2026-12-06,active\n2026-12-06,steps\n", CatchNudge.sentText(m, sun))
        assertEquals(m.filterKeys { it == sun }, CatchNudge.parseSent(CatchNudge.sentText(m, sun)))
    }

    // ------------------------------------------------------------ words

    @Test fun numbersReadWithTheirUnits() {
        assertEquals("6,420 steps", CatchKind.STEPS.fmt(6420.0))
        assertEquals("1,640 kcal", CatchKind.KCAL.fmt(1640.4))
        assertEquals("34 min", CatchKind.ACTIVE.fmt(34.0))
        assertEquals("4.6 km", CatchKind.DIST.fmt(4.6))
        assertTrue(CatchKind.STEPS.level(24.0))
        assertFalse(CatchKind.STEPS.level(-25.0))
        assertEquals(CatchKind.ZONE, CatchKind.of("zone"))
        assertNull(CatchKind.of("floors"))
    }

    @Test fun textIsPlainAndRegistered() {
        assertEquals(CatchText.CARDS.keys, CatchText.NO_SUM.keys)
        val all = CatchText.NUMS.flatMap { listOf(it.not, it.weak) } + CatchText.PRIVACY + CatchText.NO_SUM.values + CatchText.FEATURES.keys
        for (t in all) {
            assertFalse(t, t.contains("!"))
            assertFalse(t, Regex("\\b(points|XP|level|combo|score)\\b", RegexOption.IGNORE_CASE).containsMatchIn(t))
        }
        for (n in CatchText.NUMS) assertTrue(n.id, n.not.endsWith(".") && n.weak.endsWith("."))
        assertTrue(CatchText.PRIVACY.contains("filesDir/catch"))
        assertTrue(CatchText.PRIVACY.contains("Nothing of it leaves the phone"))
    }
}
