package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 4.8 fork M: R8, R11, T6, T7, T8, U6, U7 on made-up values. */
class PriceTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 18) // a Wednesday
    private val start: Long = day.atStartOfDay(zone).toInstant().toEpochMilli()
    private fun at(min: Int, sec: Int = 0): Instant = Instant.ofEpochMilli(start + min * 60_000L + sec * 1000L)
    private fun row(kind: Kind, from: Int, to: Int, v: Double, fromSec: Int = 0, toSec: Int = 0) = HcRow(kind, "band", at(from, fromSec), at(to, toSec), v)

    // ------------------------------------------------------------ R8

    @Test fun aBlockIsSplitByTimeAndUncoveredMinutesStayUnknown() {
        val m = PriceMath.perMinute(listOf(row(Kind.ACTIVE_KCAL, 0, 2, 4.0, fromSec = 30, toSec = 30)), start, 5)
        assertEquals(1.0, m[0], 1e-9)
        assertEquals(2.0, m[1], 1e-9)
        assertEquals(1.0, m[2], 1e-9)
        assertTrue(m[3].isNaN() && m[4].isNaN())
    }

    @Test fun walksAreTenMinutesOrMoreAtWalkingPace() {
        val steps = IntArray(60)
        for (k in 5 until 17) steps[k] = 100 // 12 minutes
        for (k in 30 until 39) steps[k] = 100 // 9 minutes: too short
        for (k in 45 until 58) steps[k] = if (k == 50) 140 else 100 // broken by a running minute: 5 + 7
        assertEquals(listOf(5..16), PriceMath.walkRuns(steps))
    }

    @Test fun stretchesPriceAWalkAKilometreACircuitAndAFlight() {
        val n = 120
        val act = DoubleArray(n) { 1.0 }
        for (k in 10 until 22) act[k] = 5.0 // the walk: 5 kcal a minute
        val steps = IntArray(n).also { for (k in 10 until 22) it[k] = 100 }
        val floors = DoubleArray(n) { Double.NaN }.also { it[60] = 2.0; it[61] = 1.0 }
        act[60] = 6.0; act[61] = 6.0
        val st = PriceMath.stretches(start, act, steps, floors, 0.75, listOf((start + 90 * 60_000L) to (start + 95 * 60_000L + 30_000L)))
        val walk = st.single { it.kind == PriceKind.WALK10 }
        assertEquals(60.0, walk.kcal, 1e-9)
        assertEquals(50.0, walk.price, 1e-9) // 60 kcal over 12 minutes = 50 kcal for 10
        val km = st.single { it.kind == PriceKind.KM }
        assertEquals(0.9, km.amount, 1e-9) // 1,200 steps x 0.75 m
        assertEquals(60.0 / 0.9, km.price, 1e-9)
        val c = st.single { it.kind == PriceKind.CIRCUIT }
        assertEquals(5.5, c.kcal, 1e-9) // 5.5 minutes at 1 kcal, the last minute split by time
        val f = st.single { it.kind == PriceKind.FLIGHT }
        assertEquals(3.0, f.amount, 1e-9)
        assertEquals(4.0, f.price, 1e-9)
    }

    @Test fun aStretchWithAnUncoveredMinuteIsLeftOut() {
        val act = DoubleArray(30) { 3.0 }.also { it[12] = Double.NaN }
        val steps = IntArray(30).also { for (k in 5 until 20) it[k] = 90 }
        assertTrue(PriceMath.stretches(start, act, steps, null, null, emptyList()).isEmpty())
        assertTrue(PriceMath.stretches(start, null, steps, null, null, emptyList()).isEmpty())
    }

    @Test fun pricesNeedTenStretchesAndTakeTheMiddle() {
        val now = start + 86_400_000L
        val nine = (1..9).map { PriceStretch(PriceKind.WALK10, now - it * 3_600_000L, 40.0 + it, 10.0) }
        assertNull(PriceMath.prices(nine, now).first { it.kind == PriceKind.WALK10 }.kcal)
        assertEquals(9, PriceMath.prices(nine, now).first { it.kind == PriceKind.WALK10 }.n)
        val ten = nine + PriceStretch(PriceKind.WALK10, now - 20 * 3_600_000L, 50.0, 10.0)
        val p = PriceMath.prices(ten, now).first { it.kind == PriceKind.WALK10 }
        assertEquals(45.5, p.kcal!!, 1e-9) // 41..50
        // older than 60 days is left out
        val old = ten + PriceStretch(PriceKind.WALK10, now - 61 * 86_400_000L, 500.0, 10.0)
        assertEquals(10, PriceMath.prices(old, now).first { it.kind == PriceKind.WALK10 }.n)
    }

    @Test fun theReverseIsMinutesOfWalking() {
        val walk = Price(PriceKind.WALK10, 50.0, 12)
        assertEquals(50, PriceMath.walkMinutes(250.0, walk))
        assertEquals(51, PriceMath.walkMinutes(251.0, walk))
        assertNull(PriceMath.walkMinutes(250.0, Price(PriceKind.WALK10, null, 3)))
        assertTrue(PriceMath.reverse(250, walk)!!.startsWith("250 kcal = 50"))
        assertTrue(PriceMath.reverse(250, walk)!!.endsWith("of walking for you"))
    }

    @Test fun aStretchLineReadsBack() {
        val s = PriceStretch(PriceKind.KM, 123L, 61.25, 0.875)
        assertEquals(s, PriceStretch.parse(s.line()))
        assertNull(PriceStretch.parse("walk10,1,2"))
    }

    // ------------------------------------------------------------ R11

    private fun flatDay(d: LocalDate, perHour: Double = 100.0) = PriceDayBurn(d, List(24) { perHour }, 1440, 1440)

    @Test fun aDaysBurnByTheHour() {
        val tot = DoubleArray(1440) { Double.NaN }
        for (k in 0 until 600) tot[k] = 1.0
        val b = PriceGapMath.dayBurn(day, tot)
        assertEquals(600, b.covered)
        assertEquals(600, b.upTo)
        assertEquals(60.0, b.hours[0], 1e-9)
        assertEquals(0.0, b.hours[10], 1e-9)
        assertFalse(b.full)
        assertEquals(b, PriceDayBurn.parse(b.line()))
    }

    @Test fun theUsualShareIsTheMiddleOfFullDaysAndNeedsSeven() {
        val six = (1..6L).map { flatDay(day.minusDays(it)) }
        assertNull(PriceGapMath.usualShare(six, day, 1080))
        val seven = six + flatDay(day.minusDays(7)) + PriceDayBurn(day.minusDays(8), List(24) { 1.0 }, 1000, 1000) // a short day is left out
        val (share, n) = PriceGapMath.usualShare(seven, day, 1080)!!
        assertEquals(0.75, share, 1e-9)
        assertEquals(7, n)
        assertEquals(0.5 + 0.5 / 24, PriceGapMath.shareAt(flatDay(day), 750)!!, 1e-9) // 12:30
    }

    @Test fun closeTodaysGapWorksOutThePaceTheNeedAndTheWalk() {
        val days = (1..14L).map { flatDay(day.minusDays(it)) }
        val today = PriceDayBurn(day, List(24) { h -> if (h < 18) 1650.0 / 18 else 0.0 }, 1080, 1080)
        val g = PriceGapMath.now(today, days, day, 1900.0, 400, Price(PriceKind.WALK10, 50.0, 12))!!
        assertEquals(1650.0, g.soFar, 1e-9)
        assertEquals(2200.0, g.onPace!!, 1e-6)
        assertEquals(2300.0, g.needed!!, 1e-9)
        assertEquals(100.0, g.short!!, 1e-6)
        assertEquals(20, g.walkMin)
        assertEquals("Burned 1,650 so far, on pace for 2,200. Your target gap needs 2,300: a 20-minute walk.", PriceGapMath.sentence(g))
        // no gap set or nothing eaten logged: no need, no walk
        assertNull(PriceGapMath.now(today, days, day, null, 400, null)!!.needed)
        assertNull(PriceGapMath.now(today, days, day, 1900.0, null, null)!!.walkMin)
        // on pace already
        assertTrue(PriceGapMath.sentence(PriceGapMath.now(today, days, day, 1500.0, 400, null)!!).endsWith("on pace to close it."))
        // too early in the day: no pace
        val early = PriceDayBurn(day, List(24) { h -> if (h < 4) 100.0 else 0.0 }, 240, 240)
        assertNull(PriceGapMath.now(early, days, day, 1900.0, 400, null)!!.onPace)
    }

    // ------------------------------------------------------------ T6

    private fun wx(d: LocalDate, h: Int, temp: Double = 25.0, aqi: Double = 40.0, rain: Double? = 0.0, tMax: Double = 28.0) =
        Wx(d.atStartOfDay(zone).plusHours(h.toLong()).toInstant().toEpochMilli(), temp, 60.0, 3.0, aqi, tMax, rain)

    @Test fun weatherDaysGetTheirKinds() {
        val k = PriceWxSteps.kinds(listOf(
            wx(day, 8, rain = 0.2), wx(day, 9, rain = 0.1), wx(day, 10, rain = 0.1), // 3 wet readings
            wx(day.minusDays(1), 9, rain = 1.2), // 1 mm or more
            wx(day.minusDays(2), 13, tMax = 36.0), wx(day.minusDays(3), 13, aqi = 120.0), wx(day.minusDays(4), 9),
            wx(day.minusDays(5), 9, rain = 0.3), wx(day.minusDays(5), 10, rain = 0.3), // two light readings: still fine
        ), zone)
        assertEquals(setOf(PriceWxKind.RAIN), k[day])
        assertEquals(setOf(PriceWxKind.RAIN), k[day.minusDays(1)])
        assertEquals(setOf(PriceWxKind.HOT), k[day.minusDays(2)])
        assertEquals(setOf(PriceWxKind.AIR), k[day.minusDays(3)])
        assertEquals(emptySet<PriceWxKind>(), k[day.minusDays(4)])
        assertEquals(emptySet<PriceWxKind>(), k[day.minusDays(5)])
    }

    @Test fun rainyDaysAgainstFineDaysFromFiveEach() {
        val today = day
        val kinds = HashMap<LocalDate, Set<PriceWxKind>>()
        val steps = HashMap<LocalDate, Int>()
        for (i in 1..6) { val d = today.minusDays(i.toLong()); kinds[d] = setOf(PriceWxKind.RAIN); steps[d] = 6000 + i * 100 }
        for (i in 7..13) { val d = today.minusDays(i.toLong()); kinds[d] = emptySet(); steps[d] = 8500 }
        for (i in 14..17) { val d = today.minusDays(i.toLong()); kinds[d] = setOf(PriceWxKind.HOT); steps[d] = 7000 }
        kinds[today.minusDays(18)] = setOf(PriceWxKind.RAIN); steps[today.minusDays(18)] = 100 // band off: left out
        val rows = PriceWxSteps.rows(kinds, steps, emptySet(), today)
        val rain = rows.first { it.kind == PriceWxKind.RAIN }
        assertEquals(6, rain.days)
        assertEquals(6350, rain.median)
        assertEquals(-2150, rain.diff)
        assertEquals("Rain costs you 2,150 steps over 6 rainy days", PriceWxSteps.line(rain))
        val hot = rows.first { it.kind == PriceWxKind.HOT }
        assertEquals(4, hot.days)
        assertNull(hot.median) // under 5 days
        assertNull(PriceWxSteps.line(hot))
        // tagged days left out: rain drops to 5, still shows
        assertEquals(5, PriceWxSteps.rows(kinds, steps, setOf(today.minusDays(1)), today).first { it.kind == PriceWxKind.RAIN }.days)
    }

    @Test fun rainAheadReadsTheHoursLeftToday() {
        val now = start + 10 * 3_600_000L
        val hours = (0..23).map { h -> WxHour(start + h * 3_600_000L, h, rainPct = if (h == 8 || h == 15) 70.0 else 10.0) }
        val w = WxDay(start, 0.0, 0.0, hours, null, null)
        assertEquals(15, PriceWxSteps.rainAhead(w, now, 30)?.hour)
        assertNull(PriceWxSteps.rainAhead(w, now, 80))
        assertNull(PriceWxSteps.rainAhead(null, now, 30))
    }

    // ------------------------------------------------------------ T7

    @Test fun aScreenLinkNeedsFourteenDays() {
        val rows = (1..13).map { PriceScreenDay(day.minusDays(it.toLong()), 100 + it * 10, 9000 - it * 300, 40, 420) }
        val l13 = PriceScreenSteps.link(rows, emptySet())
        assertNull(l13.rho)
        assertEquals("A link needs 14 days with screen minutes and band steps; 13 so far.", PriceScreenSteps.linkLine(l13))
        val rows14 = rows + PriceScreenDay(day.minusDays(14), 250, 4800, 50, 400)
        val l = PriceScreenSteps.link(rows14, emptySet())
        assertEquals(-1.0, l.rho!!, 1e-9)
        assertTrue(PriceScreenSteps.linkLine(l).startsWith("On days with more screen time you took fewer steps: a strong link over 14 days"))
        assertTrue(PriceScreenSteps.linkLine(l).endsWith("A link, not a cause."))
        // a tagged day drops it under the floor
        assertNull(PriceScreenSteps.link(rows14, setOf(day.minusDays(2))).rho)
    }

    @Test fun idleHoursHaveScreenTimeTheBandOnAndNoSteps() {
        val hr = IntArray(1440) { 70 }
        val steps = IntArray(1440)
        for (k in 9 * 60 until 9 * 60 + 5) steps[k] = 30 // 09:00 hour has steps
        for (k in 13 * 60 until 13 * 60 + 40) hr[k] = 0 // 13:00 hour: band off for 40 minutes
        val m = Minutes(day, hr, steps)
        val spans = listOf(9, 11, 13, 21).map { h -> (start + h * 3_600_000L) to (start + h * 3_600_000L + 15 * 60_000L) } +
            ((start + 15 * 3_600_000L) to (start + 15 * 3_600_000L + 5 * 60_000L)) // only 5 screen minutes
        val idle = PriceScreenSteps.idle(spans, mapOf(day to m), zone, listOf(day))
        assertEquals(listOf(11, 21), idle.map { it.hour })
        assertEquals(15, idle.first().screen)
        assertEquals(1, PriceScreenSteps.byHour(idle)[21])
        assertEquals(15, PriceScreenSteps.perHour(spans, start, 1440)[9])
    }

    // ------------------------------------------------------------ T8

    @Test fun unlockedSpansNeedTheScreenOnAndTheLockScreenGone() {
        val t0 = start
        val ev = listOf(UseEv(t0, 15, ""), UseEv(t0 + 10_000, 17, ""), UseEv(t0 + 60_000, 18, ""), UseEv(t0 + 300_000, 16, ""),
            UseEv(t0 + 301_000, 17, ""), UseEv(t0 + 400_000, 15, ""), UseEv(t0 + 500_000, 16, ""))
        val (spans, lock) = PriceLook.spans(ev, t0 + 900_000)
        assertTrue(lock)
        assertEquals(listOf((t0 + 60_000) to (t0 + 300_000)), spans) // the second screen-on stayed on the lock screen
        // a phone that never reports its lock screen: every screen-on span counts
        val (open, lock2) = PriceLook.spans(listOf(UseEv(t0, 15, ""), UseEv(t0 + 120_000, 16, "")), t0 + 900_000)
        assertFalse(lock2)
        assertEquals(listOf(t0 to (t0 + 120_000)), open)
    }

    @Test fun phoneStepsByTheMinuteFromJoinedReadings() {
        val s = listOf(CounterSample(start, 1000), CounterSample(start + 60_000, 1080), CounterSample(start + 120_000, 1180),
            CounterSample(start + 600_000, 1500)) // the last gap is too long to join
        val (steps, cov) = PriceLook.phonePerMinute(s, start, 15)
        assertEquals(80, steps[0])
        assertEquals(100, steps[1])
        assertTrue(cov[0] && cov[1])
        assertFalse(cov[2] || cov[5])
    }

    @Test fun stepsWhileLookingCountThePhoneWhereItHasReadingsElseTheBand() {
        val band = Minutes(day, IntArray(1440) { 70 }, IntArray(1440) { k -> if (k in 600 until 620) 90 else 0 })
        val phone = listOf(CounterSample(start + 600 * 60_000L, 5000), CounterSample(start + 601 * 60_000L, 5100), CounterSample(start + 602 * 60_000L, 5150))
        val spans = listOf((start + 600 * 60_000L) to (start + 605 * 60_000L + 40_000L)) // 10:00 to 10:05:40
        val d = PriceLook.day(day, start, 1440, spans, band, phone, 9000)!!
        assertEquals(6, d.looked) // 10:00-10:05, the 10:05 minute on for 40 s
        assertEquals(2, d.phoneMin)
        assertEquals(4, d.bandMin)
        assertEquals(100 + 50 + 4 * 90, d.steps)
        assertEquals(6, d.walkMin)
        assertEquals((510 * 100.0 / 9000), d.share!!, 1e-9)
        assertEquals("phone and band", d.by)
        assertTrue(PriceLook.line(listOf(d))!!.contains("of your steps (510) were taken looking at the phone"))
    }

    // ------------------------------------------------------------ U6

    @Test fun aGoalMovesToTheMiddlePlusFivePercentAtMostTenPercentAWeek() {
        val fourteen = List(14) { 9000 }
        val (s1, w1) = PriceGoals.move(9000, fourteen, 5000, 10_000, 100, "steps")
        assertEquals(9500, s1) // 9,000 x 1.05 = 9,450, rounded to 100
        assertTrue(w1, w1.startsWith("Up 6 %: your last 14 days' middle was 9,000"))
        val (s2, w2) = PriceGoals.move(10_000, List(14) { 6000 }, 5000, 10_000, 100, "steps")
        assertEquals(9000, s2) // capped at 10 % down
        assertTrue(w2, w2.startsWith("Down 10 %, the most it moves in a week"))
        val (s3, w3) = PriceGoals.move(5200, List(14) { 3000 }, 5000, 10_000, 100, "steps")
        assertEquals(5000, s3) // never under the floor
        assertTrue(w3, w3.startsWith("At your floor of 5,000 steps"))
        val (s4, w4) = PriceGoals.move(null, List(9) { 7000 }, 5000, 10_000, 100, "steps")
        assertEquals(10_000, s4) // the first goal until 10 days have data
        assertTrue(w4, w4.contains("9 so far"))
        val (s5, w5) = PriceGoals.move(8000, List(9) { 7000 }, 5000, 10_000, 100, "steps")
        assertEquals(8000, s5)
        assertTrue(w5, w5.startsWith("Kept"))
        assertEquals(25, PriceGoals.move(24, List(14) { 24 }, 20, 22, 1, "minutes").first)
    }

    @Test fun todaysGoalIsEasedOnALowReadinessDayAndPinnedGoalsStay() {
        val mon = PriceGoals.monday(day)
        assertEquals(LocalDate.of(2026, 3, 16), mon)
        val weeks = listOf(PriceGoalWeek(mon.minusWeeks(1), 8000, 25, "a", "b"), PriceGoalWeek(mon, 9000, 30, "Up 6 %: x", "Up 5 %: y"))
        val floor = PriceGoals.floor(null)
        val g = PriceGoals.today(weeks, day, null, null, null, floor)
        assertEquals(9000, g.steps)
        assertEquals(30, g.active)
        assertEquals("Up 6 %: x", g.stepsWhy)
        val low = Readiness(40, PriceGoals.LOW, emptyList(), day, 20)
        val e = PriceGoals.today(weeks, day, null, null, low, floor)
        assertEquals(7200, e.steps)
        assertEquals(24, e.active)
        assertTrue(e.eased)
        // yesterday's low readiness does not ease today
        assertEquals(9000, PriceGoals.today(weeks, day, null, null, low.copy(date = day.minusDays(1)), floor).steps)
        val p = PriceGoals.today(weeks, day, 12_000, null, low, floor)
        assertEquals(12_000, p.steps)
        assertTrue(p.pinnedSteps)
        assertEquals(24, p.active)
        // the floor holds under easing
        assertEquals(6000, PriceGoals.today(listOf(PriceGoalWeek(mon, 6500, 21, "", "")), day, null, null, low, PriceGoals.floor(6000)).steps)
        // no week yet: the first goals
        assertEquals(PriceGoals.FIRST_STEPS, PriceGoals.today(emptyList(), day, null, null, null, floor).steps)
    }

    @Test fun nextWeekUsesTheFourteenDaysBeforeMondayWithoutTaggedDays() {
        val mon = PriceGoals.monday(day)
        val by = (1..14L).associate { mon.minusDays(it) to 8000 + it.toInt() }
        val w = PriceGoals.window(mon, setOf(mon.minusDays(1)), by::get)
        assertEquals(13, w.size)
        assertFalse(w.contains(8001))
        val g = PriceGoals.next(mon, null, w, List(12) { 30 }, PriceGoals.floor(null))
        assertEquals(mon, g.monday)
        assertEquals(PriceGoalWeek.parse(g.line()), g)
    }

    // ------------------------------------------------------------ U7

    private fun stat(d: LocalDate, active: Int?, sit: Int?) = PriceDayStat(d, 8000, active, 900, sit)

    @Test fun aWeekGetsItsFourTicks() {
        val mon = LocalDate.of(2026, 3, 9)
        val sun = mon.plusDays(6)
        val stats = (0L..6L).associate { k -> mon.plusDays(k) to stat(mon.plusDays(k), 25, if (k < 5) 45 else 80) }
        val strength = setOf(mon.plusDays(1), mon.plusDays(4))
        val sleep = (0L..6L).associate { mon.plusDays(it) to 430 }
        val w = PriceGuide.week(mon, sun.plusDays(1), stats, strength, sleep, true)
        assertTrue(w.done)
        assertEquals(listOf(PriceTickState.MET, PriceTickState.MET, PriceTickState.MET, PriceTickState.MET), w.ticks.map { it.state })
        assertEquals("4 of 4 that week", PriceGuide.line(w))
        // short sleep and too few active minutes in a finished week are misses
        val w2 = PriceGuide.week(mon, sun.plusDays(1), stats.mapValues { (d, s) -> s.copy(active = 10) }, emptySet(), sleep.mapValues { 380 }, true)
        assertEquals(listOf(PriceTickState.MISSED, PriceTickState.MISSED, PriceTickState.MISSED, PriceTickState.MET), w2.ticks.map { it.state })
    }

    @Test fun daysStillToComeAreNotMisses() {
        val mon = LocalDate.of(2026, 3, 16)
        val wed = mon.plusDays(2)
        val stats = mapOf(mon to stat(mon, 30, 70), mon.plusDays(1) to stat(mon.plusDays(1), 30, 50), wed to stat(wed, 10, 30))
        val w = PriceGuide.week(mon, wed, stats, emptySet(), mapOf(mon to 400), true)
        assertFalse(w.done)
        assertEquals(PriceTickState.OPEN, w.ticks[0].state) // 70 of 150 so far
        assertEquals("70 of 150 active minutes", w.ticks[0].have)
        assertEquals(PriceTickState.OPEN, w.ticks[1].state) // 0 of 2, 5 days left
        assertEquals(PriceTickState.OPEN, w.ticks[2].state) // 6 h 40 m so far
        // sitting: Monday over 60 (one judged day lost), Tuesday good, today not judged yet: 1 good + 5 left = 6 >= 5
        assertEquals(PriceTickState.OPEN, w.ticks[3].state)
        assertEquals("1 of 5 days (1 with a longer block)", w.ticks[3].have)
        // on Saturday with 2 good days, 2 left: 4 < 5 = missed already
        val sat = mon.plusDays(5)
        val st2 = (0L..4L).associate { k -> mon.plusDays(k) to stat(mon.plusDays(k), 30, if (k < 2) 40 else 90) }
        assertEquals(PriceTickState.MISSED, PriceGuide.week(mon, sat, st2, emptySet(), emptyMap(), true).ticks[3].state)
        // no zones: the active tick waits and says why
        assertEquals("Needs your age for the heart zones", PriceGuide.week(mon, wed, stats, emptySet(), emptyMap(), false).ticks[0].have)
    }

    @Test fun dayStatsCountActiveMinutesTwiceForVigorousAndJudgeSitting() {
        val z = Zones(40, 60) // max 180, reserve 120: 40 % = 108 bpm, 60 % = 132 bpm
        val hr = IntArray(1440) { 70 }
        for (k in 600 until 620) hr[k] = 115 // 20 moderate
        for (k in 620 until 630) hr[k] = 140 // 10 vigorous, counted twice
        val steps = IntArray(1440) { k -> if (k % 50 == 0) 40 else 0 } // a still block of 49 minutes at most
        val m = Minutes(day, hr, steps)
        val s = PriceDayStats.of(day, m, z, { false })
        assertEquals(40, s.active)
        assertEquals(1440, s.worn)
        assertEquals(49, s.sit)
        assertNull(PriceDayStats.of(day, m, null, { false }).active)
        val off = Minutes(day, IntArray(1440) { k -> if (k < 300) 70 else 0 }, IntArray(1440))
        assertNull(PriceDayStats.of(day, off, z, { false }).sit) // under 8 h worn: sitting not judged
    }

    @Test fun strengthIsNamedLikeStrength() {
        assertTrue(PriceGuide.strengthName("strength training"))
        assertTrue(PriceGuide.strengthName("weightlifting"))
        assertFalse(PriceGuide.strengthName("walk"))
    }

    @Test fun thePrivacyParagraphSaysWhatIsKeptAndNothingLeaves() {
        assertTrue(PriceText.PRIVACY.contains("Nothing here leaves the phone"))
        assertFalse(PriceText.PRIVACY.contains('!'))
        assertNotNull(PriceText.CARDS["Close today's gap"])
    }
}
