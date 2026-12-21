package app.small.airlive

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.7 fork X: experiments (N1-N5), the worst night of the week (P8) and U11's wins. Made-up values only. */
class ExperimentsTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 20)

    private fun ms(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()

    /** A night that starts on the evening of [eve] at [h]:[m] and lasts [asleep] minutes; its DayRec is the next day. */
    private fun night(eve: LocalDate, h: Int, m: Int, asleep: Int, deep: Int? = 70): Sleep {
        val start = if (h >= 12) eve.atTime(h, m) else eve.plusDays(1).atTime(h, m)
        val s = start.atZone(zone).toInstant()
        return Sleep(s, s.plusSeconds((asleep + 20) * 60L), asleep, deep, 200, 90, 20)
    }

    private fun rec(d: LocalDate, deep: Int? = 70, hrv: Double? = 40.0, rest: Double? = 58.0, stress: Int? = 30, bedH: Int = 23, bedM: Int = 0, asleep: Int = 420) =
        DayRec(d, steps = 8000, rest = rest, hrv = hrv, stress = stress, night = night(d.minusDays(1), bedH, bedM, asleep, deep))

    private fun exp(habit: ExpHabit, plan: ExpPlan = ExpPlan(PlanKind.BLOCK, 14), start: LocalDate = today.minusDays(30), outcome: ExpOutcome = ExpOutcome.DEEP, id: Long = 42L) =
        Experiment(id, habit, outcome, plan, start)

    private fun ci(byDate: Map<LocalDate, DayRec> = emptyMap(), habits: List<Pair<Long, String>> = emptyList(), meals: List<Long> = emptyList(),
                   minutes: Map<LocalDate, Minutes> = emptyMap(), usage: Boolean = false, nights: List<NightUse> = emptyList(), usageFrom: LocalDate? = null,
                   taps: Map<LocalDate, Boolean> = emptyMap(), now: LocalDate = today) =
        ExpCheckIn(zone, now, byDate, habits, meals, minutes, usage, nights, usageFrom, taps)

    private fun minutesWith(d: LocalDate, from: Int, len: Int, spm: Int = 100, worn: Boolean = true): Minutes {
        val hr = IntArray(1440) { if (worn) 70 else 0 }
        val st = IntArray(1440)
        for (i in from until from + len) st[i] = spm
        return Minutes(d, hr, st)
    }

    // ------------------------------------------------------------ plans and the coin (N1, N2)

    @Test fun plansSplitTheDays() {
        val b = exp(ExpHabit(HabitKind.NO_COFFEE), ExpPlan(PlanKind.BLOCK, 14))
        assertEquals(21, b.total)
        assertEquals(Arm.NORMAL, b.armOf(b.start.plusDays(6)))
        assertEquals(Arm.TEST, b.armOf(b.start.plusDays(7)))
        assertEquals(17, ExpPlan(PlanKind.BLOCK, 10).total)
        assertEquals(21, ExpPlan(PlanKind.BLOCK, 30).total) // test days capped at 14
        val a = exp(ExpHabit(HabitKind.NO_COFFEE), ExpPlan(PlanKind.ABAB))
        assertEquals(28, a.total)
        assertEquals(listOf(Arm.NORMAL, Arm.TEST, Arm.NORMAL, Arm.TEST), (0..3).map { a.armOf(a.start.plusDays(it * 7L + 3)) })
        assertEquals(14, ExpPlan(PlanKind.COIN, 14).total)
        assertEquals(28, ExpPlan(PlanKind.COIN, 28).total)
    }

    @Test fun theCoinIsFixedForADateAndMixesDays() {
        val d = today.minusDays(5)
        assertEquals(ExpMath.coin(7L, d), ExpMath.coin(7L, d))
        val flips = (0 until 28).map { ExpMath.coin(7L, today.plusDays(it.toLong())) }
        val on = flips.count { it }
        assertTrue("test days $on of 28", on in 8..20)
        // neighbouring days are not all the same and another experiment gets another pattern
        assertTrue((1 until 28).count { flips[it] != flips[it - 1] } >= 6)
        val other = (0 until 28).map { ExpMath.coin(8L, today.plusDays(it.toLong())) }
        assertNotEquals(flips, other)
        // over many dates the coin is fair
        val many = (0 until 2000).count { ExpMath.coin(99L, today.plusDays(it.toLong())) }
        assertTrue("$many of 2000", many in 900..1100)
    }

    // ------------------------------------------------------------ the result maths (N1)

    private fun daysOf(test: List<Double>, normal: List<Double>): List<ExpDay> =
        test.mapIndexed { i, v -> ExpDay(today.minusDays(100L - i), Arm.TEST, Tick(Kept.KEPT, "x"), v, DayState.COUNTED) } +
            normal.mapIndexed { i, v -> ExpDay(today.minusDays(50L - i), Arm.NORMAL, Tick(Kept.KEPT, "x"), v, DayState.COUNTED) }

    private val gapTest = listOf(84.0, 88.0, 80.0, 86.0, 90.0, 83.0, 87.0, 85.0, 82.0, 89.0)
    private val gapNormal = listOf(72.0, 75.0, 70.0, 74.0, 76.0, 71.0, 73.0)

    @Test fun shufflesFindAKnownGapAndNotAMadeUpOne() {
        val beat = ExpMath.shuffles(gapTest, gapNormal, gapTest.average() - gapNormal.average(), 1L)
        assertTrue("beat $beat", beat < 10)
        val same = listOf(70.0, 74.0, 72.0, 76.0, 71.0, 75.0, 73.0)
        val flat = ExpMath.shuffles(same, same.map { it + 0.5 }, -0.5, 1L)
        assertTrue("flat $flat", flat > 1000)
        // seeded: the same every time
        assertEquals(beat, ExpMath.shuffles(gapTest, gapNormal, gapTest.average() - gapNormal.average(), 1L))
    }

    @Test fun theLikelyRangeHoldsTheGap() {
        val (lo, hi) = ExpMath.range(gapTest, gapNormal, 5L)
        val d = gapTest.average() - gapNormal.average()
        assertTrue(lo < d && d < hi)
        assertTrue("lo $lo", lo > 8)
        assertTrue("hi $hi", hi < 17)
        assertEquals(lo to hi, ExpMath.range(gapTest, gapNormal, 5L))
    }

    @Test fun helpsWhenTheGapIsClearAndTheBetterWay() {
        val e = exp(ExpHabit(HabitKind.NO_COFFEE))
        val r = ExpMath.result(e, daysOf(gapTest, gapNormal), 10.0)
        assertEquals(ExpVerdict.HELPS, r.verdict)
        assertEquals(10, r.nTest); assertEquals(7, r.nNormal)
        assertEquals(gapTest.average() - gapNormal.average(), r.diff!!, 1e-9)
        assertTrue(r.p!! < 0.05)
        assertTrue(ExpMath.line(e, r).startsWith("Helps: deep sleep +12 min (likely +"))
        assertTrue(ExpMath.line(e, r).endsWith("over 10 test and 7 normal days"))
    }

    @Test fun worksAgainstItWhenTheNumberMovesTheWrongWay() {
        // resting heart rate: lower is better, so a clear rise on test days works against it
        val e = exp(ExpHabit(HabitKind.NO_COFFEE), outcome = ExpOutcome.REST)
        val r = ExpMath.result(e, daysOf(gapTest.map { it - 20 }, gapNormal.map { it - 20 }), 5.0)
        assertEquals(ExpVerdict.AGAINST, r.verdict)
        assertTrue(ExpMath.line(e, r).startsWith("Works against it: resting heart rate +12 bpm"))
    }

    @Test fun noClearEffectOnlyWhenTheRangeRulesOutAChangeThatMatters() {
        val e = exp(ExpHabit(HabitKind.NO_COFFEE))
        val t = List(14) { 75.0 + (it % 3) - 1 }
        val n = List(14) { 75.0 + (it % 3) - 1 + if (it % 2 == 0) 0.3 else -0.3 }
        val r = ExpMath.result(e, daysOf(t, n), 12.0)
        assertEquals(ExpVerdict.NONE, r.verdict)
        assertTrue(ExpMath.line(e, r).startsWith("No clear effect on deep sleep"))
        // the same days against a narrow usual spread cannot rule out a change that matters: more days
        assertEquals(ExpVerdict.MORE, ExpMath.result(e, daysOf(t, n), 0.5).verdict)
    }

    @Test fun thinDaysNeedMoreDays() {
        val e = exp(ExpHabit(HabitKind.NO_COFFEE))
        val r = ExpMath.result(e, daysOf(gapTest.take(4), gapNormal), 10.0)
        assertEquals(ExpVerdict.MORE, r.verdict)
        assertNotNull(r.diff)
        assertTrue(ExpMath.line(e, r).contains("so far"))
        val r1 = ExpMath.result(e, daysOf(gapTest.take(1), gapNormal), 10.0)
        assertEquals(ExpVerdict.MORE, r1.verdict)
        assertNull(r1.diff)
        assertEquals("Needs more days: 1 test and 7 normal days counted so far, 5 of each needed", ExpMath.line(e, r1))
    }

    @Test fun theSumSaysEveryStep() {
        val e = exp(ExpHabit(HabitKind.NO_COFFEE))
        val r = ExpMath.result(e, daysOf(gapTest, gapNormal), 10.0).copy(notKept = 2, tagged = 1)
        val sum = ExpMath.sum(e, r)
        assertTrue(sum[0].startsWith("Test days counted: 10, average 85"))
        assertTrue(sum[1].startsWith("Normal days counted: 7, average 73"))
        assertTrue(sum[2].startsWith("Gap: 85"))
        assertTrue(sum.any { it.startsWith("Chance alone gave a gap this big in ") && it.contains("of 2,000 shuffles") })
        assertTrue(sum.any { it == "2 not kept, 1 tagged left out" })
        assertEquals("Rule: 5 counted days on each side, p under 0.05", sum.last())
    }

    // ------------------------------------------------------------ the days and the pairing (N1, N3, W2)

    @Test fun eachDayIsReadAgainstTheNightAfterIt() {
        val d = today.minusDays(3)
        val day = DayRec(d, stress = 41, night = night(d.minusDays(1), 23, 0, 400, 60), hrv = 30.0)
        val next = DayRec(d.plusDays(1), stress = 12, night = night(d, 23, 0, 460, 95), hrv = 52.0, rest = 55.0)
        assertEquals(95.0, ExpOutcome.DEEP.of(day, next)!!, 0.0)
        assertEquals(460.0, ExpOutcome.SLEEP.of(day, next)!!, 0.0)
        assertEquals(52.0, ExpOutcome.HRV.of(day, next)!!, 0.0)
        assertEquals(55.0, ExpOutcome.REST.of(day, next)!!, 0.0)
        assertEquals(41.0, ExpOutcome.STRESS.of(day, next)!!, 0.0)
    }

    @Test fun daysLeaveOutTaggedNotKeptAndUnknown() {
        val start = today.minusDays(25)
        val e0 = exp(ExpHabit(HabitKind.NO_COFFEE), start = start)
        val by = (0..27).associate { k -> start.plusDays(k.toLong()).let { it to rec(it, deep = 60 + k) } }
        val ticks = (0..20).associate { k ->
            start.plusDays(k.toLong()) to when (k) {
                8 -> Tick(Kept.NOT, "coffee logged at 15:20")
                12 -> Tick(Kept.UNKNOWN, "no band night")
                else -> Tick(Kept.KEPT, "x")
            }
        }
        val e = e0.copy(ticks = ticks)
        val tags = setOf(start.plusDays(10))
        val days = ExpMath.days(e, by, tags, today)
        assertEquals(21, days.size)
        assertEquals(DayState.NOT_KEPT, days[8].state)
        // the day before a tagged day: its night ends on the tagged day, so it is left out too
        assertEquals(DayState.TAGGED, days[9].state)
        assertEquals(DayState.TAGGED, days[10].state)
        assertEquals(DayState.NOT_KNOWN, days[12].state)
        assertEquals(DayState.COUNTED, days[0].state)
        assertEquals(61.0, days[0].value!!, 0.0) // the night after day 0 ends on day 1
        val r = ExpMath.result(e, days, 10.0)
        assertEquals(1, r.notKept); assertEquals(1, r.unknown); assertEquals(2, r.tagged)
        assertEquals(7, r.nNormal); assertEquals(10, r.nTest)
        assertEquals("1 not kept, 1 not known, 2 tagged left out", ExpMath.leftOut(r))
    }

    @Test fun aNightEndingOnATaggedDayIsLeftOut() {
        val start = today.minusDays(25)
        val e = exp(ExpHabit(HabitKind.NO_COFFEE), start = start).copy(ticks = (0..20).associate { start.plusDays(it.toLong()) to Tick(Kept.KEPT, "x") })
        val by = (0..27).associate { k -> start.plusDays(k.toLong()).let { it to rec(it) } }
        val days = ExpMath.days(e, by, setOf(start.plusDays(5)), today)
        assertEquals(DayState.TAGGED, days[4].state)
        assertEquals(DayState.TAGGED, days[5].state)
        // stressed minutes are of the day itself: only the tagged day goes
        val s = ExpMath.days(e.copy(outcome = ExpOutcome.STRESS), by, setOf(start.plusDays(5)), today)
        assertEquals(DayState.COUNTED, s[4].state)
        assertEquals(DayState.TAGGED, s[5].state)
    }

    @Test fun aMissingValueWaitsThenCountsAsNoReading() {
        val e = exp(ExpHabit(HabitKind.NO_COFFEE), start = today.minusDays(4)).copy(ticks = (0..3).associate { today.minusDays(4L - it) to Tick(Kept.KEPT, "x") })
        val days = ExpMath.days(e, emptyMap(), emptySet(), today)
        assertEquals(DayState.NO_READING, days[0].state) // its night ended 3 days ago
        assertEquals(DayState.WAITING, days[2].state)
        assertEquals(DayState.WAITING, days[3].state)
        assertEquals(DayState.FUTURE, days[4].state)
        assertEquals(1, ExpMath.result(e, days, null).noReading)
    }

    // ------------------------------------------------------------ the checks (N3)

    @Test fun coffeeAt1359IsKeptAt1400IsNot() {
        val e = exp(ExpHabit(HabitKind.NO_COFFEE))
        val d = e.start.plusDays(10) // a test day
        assertEquals(Arm.TEST, e.armOf(d))
        val kept = ExpMath.check(e, d, ci(habits = listOf(ms(d, 13, 59) to "coffee")))!!
        assertEquals(Kept.KEPT, kept.kept)
        assertEquals("quick log: no coffee from 14:00", kept.src)
        val not = ExpMath.check(e, d, ci(habits = listOf(ms(d, 13, 59) to "coffee", ms(d, 14, 0) to "coffee")))!!
        assertEquals(Kept.NOT, not.kept)
        assertEquals("coffee logged at 14:00", not.src)
        // a normal day of a habit you leave out is your usual life
        assertEquals(Tick(Kept.KEPT, "normal day, not checked"), ExpMath.check(e, e.start.plusDays(2), ci(habits = listOf(ms(e.start.plusDays(2), 16) to "coffee"))))
        // today is not over yet
        assertNull(ExpMath.check(e, d, ci(now = d)))
    }

    @Test fun aLateMealCountsUntilFourInTheMorning() {
        val e = exp(ExpHabit(HabitKind.NO_LATE_MEAL))
        val d = e.start.plusDays(10)
        assertEquals(Kept.KEPT, ExpMath.check(e, d, ci(meals = listOf(ms(d, 20, 30))))!!.kept)
        assertEquals(Kept.NOT, ExpMath.check(e, d, ci(meals = listOf(ms(d.plusDays(1), 1, 15))))!!.kept)
        assertEquals(Kept.NOT, ExpMath.check(e, d, ci(habits = listOf(ms(d, 18) to "late meal")))!!.kept)
        assertEquals(Kept.KEPT, ExpMath.check(e, d, ci(meals = listOf(ms(d.plusDays(1), 7, 30))))!!.kept)
    }

    @Test fun walkRunsAllowOneSlowMinute() {
        val st = IntArray(1440)
        for (i in 1180 until 1186) st[i] = 100
        st[1186] = 20 // one slow minute
        for (i in 1187 until 1191) st[i] = 100
        assertEquals(1180..1190, ExpMath.walkRun(st, 1080, 1320))
        // two slow minutes break it: 6 + 4 minutes is no 10-minute walk
        st[1187] = 0
        st[1188] = 0
        assertNull(ExpMath.walkRun(st, 1080, 1320))
        // nine minutes are not enough
        val nine = IntArray(1440).also { a -> for (i in 1200 until 1209) a[i] = 90 }
        assertNull(ExpMath.walkRun(nine, 1080, 1320))
        assertEquals("19:42–19:52", ExpMath.runWords(1182..1191))
    }

    @Test fun theWalkIsFoundInBandStepsAfterDinner() {
        val e = exp(ExpHabit(HabitKind.WALK))
        val d = e.start.plusDays(10)
        val walk = minutesWith(d, 19 * 60 + 42, 12)
        val t = ExpMath.check(e, d, ci(minutes = mapOf(d to walk)))!!
        assertEquals(Kept.KEPT, t.kept)
        assertEquals("band steps 19:42–19:54", t.src)
        // a meal logged at 20:00 starts the window then: the walk before it does not count
        val n = ExpMath.check(e, d, ci(minutes = mapOf(d to walk), meals = listOf(ms(d, 20, 0))))!!
        assertEquals(Kept.NOT, n.kept)
        assertEquals("no 10-minute walk in band steps 20:00–22:00", n.src)
        // the band off: not known once the day is 3 days back, waiting before
        val off = minutesWith(d, 0, 0, worn = false)
        assertNull(ExpMath.check(e, d, ci(minutes = mapOf(d to off), now = d.plusDays(1))))
        assertEquals(Tick(Kept.UNKNOWN, "band off 18:00–22:00"), ExpMath.check(e, d, ci(minutes = mapOf(d to off))))
        // a normal day with a walk anyway is left out
        val nd = e.start.plusDays(2)
        assertEquals(Kept.NOT, ExpMath.check(e, nd, ci(minutes = mapOf(nd to minutesWith(nd, 19 * 60, 15))))!!.kept)
        assertEquals(Kept.KEPT, ExpMath.check(e, nd, ci(minutes = mapOf(nd to minutesWith(nd, 12 * 60, 15))))!!.kept)
    }

    @Test fun aWalkAtTheStillHourLooksInThatHourOnly() {
        val e = exp(ExpHabit(HabitKind.WALK_HOUR, 15))
        val d = e.start.plusDays(10)
        assertEquals(Kept.KEPT, ExpMath.check(e, d, ci(minutes = mapOf(d to minutesWith(d, 15 * 60 + 20, 11))))!!.kept)
        assertEquals(Kept.NOT, ExpMath.check(e, d, ci(minutes = mapOf(d to minutesWith(d, 16 * 60 + 5, 11))))!!.kept)
    }

    @Test fun bedByElevenAcrossMidnight() {
        val e = exp(ExpHabit(HabitKind.BED, ExpHabit.BED_11))
        val d = e.start.plusDays(10)
        fun byNight(h: Int, m: Int) = mapOf(d.plusDays(1) to DayRec(d.plusDays(1), night = night(d, h, m, 420)))
        assertEquals(Tick(Kept.KEPT, "band sleep start 22:48"), ExpMath.check(e, d, ci(byNight(22, 48))))
        assertEquals(Tick(Kept.NOT, "band sleep start 00:30"), ExpMath.check(e, d, ci(byNight(0, 30))))
        assertEquals(Kept.NOT, ExpMath.check(e, d, ci(byNight(23, 0)))!!.kept)
        // no night yet: waiting, then not known
        assertNull(ExpMath.check(e, d, ci(now = d.plusDays(2))))
        assertEquals(Kept.UNKNOWN, ExpMath.check(e, d, ci())!!.kept)
        // a normal day asleep by 11 anyway is left out
        val nd = e.start.plusDays(1)
        val n = ExpMath.check(e, nd, ci(mapOf(nd.plusDays(1) to DayRec(nd.plusDays(1), night = night(nd, 22, 30, 420)))))!!
        assertEquals(Tick(Kept.NOT, "asleep by 22:30 anyway: a normal day left out"), n)
        assertEquals("Bed by 11", ExpHabit(HabitKind.BED, 660).title)
        assertEquals("Bed by 22:45", ExpHabit(HabitKind.BED, 645).title)
        assertEquals(660, ExpMath.bedAt("23:00"))
        assertEquals(750, ExpMath.bedAt("00:30"))
    }

    @Test fun thePhoneIsCheckedInsideTheNight() {
        val e = exp(ExpHabit(HabitKind.PHONE))
        val d = e.start.plusDays(10)
        val end = d.plusDays(1)
        val by = mapOf(end to DayRec(end, night = night(d, 23, 0, 420)))
        assertEquals(Tick(Kept.UNKNOWN, "needs Usage access"), ExpMath.check(e, d, ci(by)))
        fun nu(inBed: Int) = NightUse(end, null, null, 0, 70, inBed, null, 0L)
        assertEquals(Tick(Kept.NOT, "screen on 4 min inside the night"), ExpMath.check(e, d, ci(by, usage = true, nights = listOf(nu(4)), usageFrom = today.minusDays(40))))
        assertEquals(Kept.KEPT, ExpMath.check(e, d, ci(by, usage = true, nights = listOf(nu(0)), usageFrom = today.minusDays(40)))!!.kept)
        assertEquals(Tick(Kept.KEPT, "no screen use near the night"), ExpMath.check(e, d, ci(by, usage = true, usageFrom = today.minusDays(40))))
        // older than the phone keeps: not known
        assertEquals(Kept.UNKNOWN, ExpMath.check(e, d, ci(by, usage = true, usageFrom = today.minusDays(7)))!!.kept)
    }

    @Test fun yourOwnHabitIsYourTap() {
        val e = exp(ExpHabit(HabitKind.OWN, own = "No screens after 22:00"))
        val d = e.start.plusDays(10)
        assertEquals(Tick(Kept.KEPT, "your tap"), ExpMath.check(e, d, ci(taps = mapOf(d to true))))
        assertEquals(Kept.NOT, ExpMath.check(e, d, ci(taps = mapOf(d to false)))!!.kept)
        assertEquals(Tick(Kept.UNKNOWN, "not tapped"), ExpMath.check(e, d, ci()))
        assertNull(ExpMath.check(e, d, ci(now = d.plusDays(1))))
        assertEquals("No screens after 22:00", ExpHabit.ownName("  No   screens after 22:00!! "))
        assertNull(ExpHabit.ownName("!!!"))
        assertEquals(30, ExpHabit.ownName("x".repeat(60))!!.length)
    }

    @Test fun ticksKeepAKnownDayWhenItsDataIsGone() {
        val e0 = exp(ExpHabit(HabitKind.PHONE), start = today.minusDays(25))
        val d = e0.start.plusDays(10)
        val e = e0.copy(ticks = mapOf(d to Tick(Kept.KEPT, "no screen use inside the night")))
        val t = ExpMath.tick(e, ci(usage = true, usageFrom = today.minusDays(7)))
        assertEquals(Tick(Kept.KEPT, "no screen use inside the night"), t.ticks[d])
        // a day never seen becomes not known once its data cannot come any more
        assertEquals(Kept.UNKNOWN, t.ticks[e0.start.plusDays(11)]!!.kept)
        // normal days of a habit you leave out are ticked as not checked
        assertEquals("normal day, not checked", t.ticks[e0.start]!!.src)
    }

    // ------------------------------------------------------------ finishing and stopping

    @Test fun aPlanIsStoredTwoDaysAfterItsLastDay() {
        val start = today.minusDays(22)
        val e = exp(ExpHabit(HabitKind.NO_COFFEE), start = start) // 21 days: last day today - 2
        val by = (0..23).associate { k -> start.plusDays(k.toLong()).let { it to rec(it, deep = if (k >= 8) 85 + k % 3 else 70 + k % 3) } }
        val ticked = e.copy(ticks = (0..20).associate { start.plusDays(it.toLong()) to Tick(Kept.KEPT, "x") })
        assertTrue(ExpMath.finishIfDue(ticked, by, emptySet(), today.minusDays(1)).running)
        val f = ExpMath.finishIfDue(ticked, by, emptySet(), today)
        assertFalse(f.running)
        assertEquals(today, f.done)
        assertEquals(ExpVerdict.HELPS, f.result!!.verdict)
        val st = ExpMath.stop(ticked.copy(start = today.minusDays(9)), by, emptySet(), today)
        assertEquals(today.minusDays(1), st.stopped)
        assertEquals(ExpMath.Shelf.OPEN, ExpMath.shelf(st))
    }

    // ------------------------------------------------------------ offers (N4)

    private fun weekGrid(still: Int): WeekGrid {
        val steps = List(7) { List(24) { h -> if (h == still) 120.0 else if (h in 8..21) 700.0 else 10.0 } }
        return WeekGrid(steps, List(7) { List(24) { null } }, 0, 12, emptyList(), 28)
    }

    @Test fun threeOffersFromYourOwnData() {
        val helps = Helps(listOf(
            Link("a workout day", "deep sleep", 84.0, 80.0, 14, 31, "min", 0.01),
            Link("coffee after 3 pm", "deep sleep", 55.0, 78.0, 9, 30, "min", 0.002),
        ), 46, 12)
        val worst = WorstNights(emptyList(), WdRow(DayOfWeek.SUNDAY, 8, 380.0, null, 0, 680), -52.0, 56, 8, 668)
        val o = ExpMath.offers(helps, weekGrid(15), worst)
        assertEquals(3, o.size)
        assertEquals(ExpHabit(HabitKind.NO_COFFEE), o[0].habit)
        assertEquals(ExpOutcome.DEEP, o[0].outcome)
        assertTrue(o[0].why.startsWith("Your strongest link on What helps your sleep: deep sleep 55 min after days with coffee after 3 pm against 78 without (9 and 30 nights)"))
        assertEquals(ExpHabit(HabitKind.WALK_HOUR, 15), o[1].habit)
        assertTrue(o[1].why.startsWith("Your stillest waking hour: 15:00 to 16:00, 120 steps on average (28 days)"))
        assertEquals(ExpHabit(HabitKind.BED, 675), o[2].habit) // 668 after noon rounded to 15 minutes: 23:15
        assertEquals(ExpOutcome.SLEEP, o[2].outcome)
        assertTrue(o[2].why.startsWith("Your worst night: Sunday nights: 52 min less than your other nights (8 weeks)"))
        assertTrue(o.all { it.plan == ExpPlan(PlanKind.BLOCK, 14) })
    }

    @Test fun aLinkThatFitsNoHabitIsSkippedAndNoDataMeansNoOffers() {
        val odd = Helps(listOf(Link("coffee after 3 pm", "deep sleep", 85.0, 70.0, 9, 30, "min", 0.002)), 46, 1)
        assertTrue(ExpMath.offers(odd, null, null).isEmpty())
        assertTrue(ExpMath.offers(null, null, null).isEmpty())
        val bed = Helps(listOf(Link("bed before 23:10", "HRV next morning", 46.0, 41.0, 22, 23, "ms", 0.006)), 46, 1)
        val o = ExpMath.offers(bed, null, null).single()
        assertEquals(ExpHabit(HabitKind.BED, ExpMath.bedAt("23:10")!!), o.habit)
        assertEquals(ExpOutcome.HRV, o.outcome)
        // a weekday that does not stand out gives no third offer
        val flat = WorstNights(emptyList(), WdRow(DayOfWeek.MONDAY, 8, 420.0, null, 0, 660), -4.0, 56, 8, 660)
        assertTrue(ExpMath.offers(null, null, flat).isEmpty())
    }

    @Test fun theRunningHabitAndRecentAnswersAreNotOfferedAgain() {
        val helps = Helps(listOf(
            Link("coffee after 3 pm", "deep sleep", 55.0, 78.0, 9, 30, "min", 0.002),
            Link("a late meal", "deep sleep", 60.0, 71.0, 8, 31, "min", 0.01),
        ), 46, 12)
        val running = exp(ExpHabit(HabitKind.NO_COFFEE))
        val recent = finished(ExpHabit(HabitKind.WALK_HOUR, 15), ExpVerdict.NONE, today.minusDays(20))
        val old = finished(ExpHabit(HabitKind.NO_LATE_MEAL), ExpVerdict.HELPS, today.minusMonths(8))
        val open = finished(ExpHabit(HabitKind.PHONE), ExpVerdict.MORE, today.minusDays(5))
        val skip = ExpMath.answered(listOf(running, recent, old, open), today)
        assertEquals(setOf(ExpHabit(HabitKind.NO_COFFEE), ExpHabit(HabitKind.WALK_HOUR, 15)), skip)
        val o = ExpMath.offers(helps, weekGrid(15), null, skip)
        // the next link takes the place of the running habit's; the still hour was answered 20 days ago
        assertEquals(listOf(ExpHabit(HabitKind.NO_LATE_MEAL)), o.map { it.habit })
    }

    @Test fun theStillHourNeedsFourWeekdays() {
        val few = WeekGrid(List(7) { w -> List(24) { h -> if (w < 3) (if (h == 10) 50.0 else 600.0) else null } }, List(7) { List(24) { null } }, 0, 0, emptyList(), 9)
        assertNull(ExpMath.stillHour(few))
        assertEquals(15, ExpMath.stillHour(weekGrid(15))!!.first)
    }

    // ------------------------------------------------------------ playbook (N5) and the year (U11)

    private fun finished(habit: ExpHabit, v: ExpVerdict, done: LocalDate, diff: Double = 9.0, stopped: LocalDate? = null) = Experiment(
        done.toEpochDay(), habit, ExpOutcome.DEEP, ExpPlan(PlanKind.BLOCK, 14), done.minusDays(23), stopped = stopped,
        result = ExpResult(v, 12, 7, 84.0, 75.0, diff, 3.0, 15.0, 40, 0.02, 12.0), done = done,
    )

    @Test fun thePlaybookShelvesAndOffersARetest() {
        assertEquals(ExpMath.Shelf.WORKS, ExpMath.shelf(finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.HELPS, today)))
        assertEquals(ExpMath.Shelf.NONE, ExpMath.shelf(finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.NONE, today)))
        assertEquals(ExpMath.Shelf.AGAINST, ExpMath.shelf(finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.AGAINST, today)))
        assertEquals(ExpMath.Shelf.OPEN, ExpMath.shelf(finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.MORE, today)))
        assertEquals(ExpMath.Shelf.OPEN, ExpMath.shelf(finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.NONE, today, stopped = today.minusDays(3))))
        assertNull(ExpMath.shelf(exp(ExpHabit(HabitKind.NO_COFFEE))))
        assertTrue(ExpMath.stale(finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.HELPS, today.minusMonths(7)), today))
        assertFalse(ExpMath.stale(finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.HELPS, today.minusMonths(5)), today))
    }

    @Test fun theYearListsOnlyThisYearsWins() {
        val list = listOf(
            finished(ExpHabit(HabitKind.NO_COFFEE), ExpVerdict.HELPS, LocalDate.of(2026, 5, 12)),
            finished(ExpHabit(HabitKind.PHONE), ExpVerdict.NONE, LocalDate.of(2026, 6, 2)),
            finished(ExpHabit(HabitKind.BED, 660), ExpVerdict.HELPS, LocalDate.of(2025, 11, 2)),
            exp(ExpHabit(HabitKind.WALK)),
        )
        assertEquals(listOf("No coffee after 2 pm: deep sleep +9 min, May"), ExpMath.yearWins(list, 2026))
        assertEquals(listOf("Bed by 11: deep sleep +9 min, November"), expYearWins(ExpUi(true, list), 2025))
    }

    // ------------------------------------------------------------ P8 worst night of the week

    @Test fun worstNightByTheEveningItStarts() {
        val days = ArrayList<DayRec>()
        for (k in 0 until 56) {
            val end = today.minusDays(k.toLong())
            val eve = end.minusDays(1)
            val sunday = eve.dayOfWeek == DayOfWeek.SUNDAY
            // Sunday evenings start after midnight and run short; the rest start at 22:40
            val n = if (sunday) night(eve, 0, 40, 380) else night(eve, 22, 40, 440)
            days += DayRec(end, night = n)
        }
        val scores = days.filter { it.date.isAfter(today.minusDays(14)) }.associate { it.date to 80.0 }
        val w = WorstNight.of(days, scores, today, zone, emptySet())
        assertEquals(56, w.nights)
        assertEquals(DayOfWeek.SUNDAY, w.worst!!.dow)
        assertEquals(8, w.worst.n)
        assertEquals(380.0, w.worst.sleep!!, 1e-9)
        assertEquals(-60.0, w.diff!!, 1e-9)
        assertTrue(w.standsOut)
        assertEquals("Sunday nights: 1 h less than your other nights", w.line())
        assertEquals(clockOfNoon(w.worst.bed!!), "00:40")
        // scores: only the nights kept
        assertTrue(w.rows.all { it.scoreN <= 2 })
        assertEquals(8, w.weeks)
    }

    @Test fun aWeekdayNeedsFourNightsAndTagsAreLeftOut() {
        val days = (0 until 20).map { k -> today.minusDays(k.toLong()).let { DayRec(it, night = night(it.minusDays(1), 23, 0, 420 - (k % 7) * 5)) } }
        val w = WorstNight.of(days, emptyMap(), today, zone, emptySet())
        assertTrue(w.rows.all { it.n <= 3 })
        assertNull(w.worst)
        val more = (0 until 56).map { k -> today.minusDays(k.toLong()).let { DayRec(it, night = night(it.minusDays(1), 23, 0, 420)) } }
        val tags = more.filter { it.date.minusDays(1).dayOfWeek == DayOfWeek.MONDAY }.map { it.date }.take(6).toSet()
        val t = WorstNight.of(more, emptyMap(), today, zone, tags)
        assertEquals(2, t.rows.first { it.dow == DayOfWeek.MONDAY }.n)
        assertFalse(t.standsOut)
    }

    // ------------------------------------------------------------ the file

    @Test fun theFileRoundTrips() {
        val e = exp(ExpHabit(HabitKind.OWN, own = "No screens after 22:00"), ExpPlan(PlanKind.COIN, 21), id = 1_765_000_000_123L).copy(
            ticks = mapOf(today.minusDays(3) to Tick(Kept.KEPT, "your tap"), today.minusDays(2) to Tick(Kept.UNKNOWN, "not tapped")),
            stopped = today.minusDays(1), done = today,
            result = ExpResult(ExpVerdict.MORE, 4, 6, 81.5, 74.0, 7.5, -1.25, 16.0, 312, 0.156, 11.2, 2, 1, 0, 1),
        )
        val f = finished(ExpHabit(HabitKind.BED, 645), ExpVerdict.HELPS, today.minusDays(40))
        val back = ExpStore.parse(ExpStore.toJson(listOf(e, f)))
        assertEquals(listOf(e, f), back)
        assertTrue(ExpStore.parse("not json").isEmpty())
        assertEquals(ExpHabit(HabitKind.WALK_HOUR, 15), ExpHabit.parse(ExpHabit(HabitKind.WALK_HOUR, 15).code()))
    }

    @Test fun theRenderSamplesReadAsMeant() {
        val x = ExpSamples
        assertEquals(DayOfWeek.SUNDAY, x.today.dayOfWeek)
        assertEquals(ExpVerdict.HELPS, x.bed.result!!.verdict)
        assertEquals(1, x.bed.result!!.notKept)
        assertEquals(LocalDate.of(2026, 10, 31), x.phone.stopped)
        assertEquals(ExpVerdict.MORE, x.full.views.getValue(x.coffee.id).result.verdict)
        assertEquals(Kept.NOT, x.coffee.ticks.getValue(x.today.minusDays(3)).kept)
        assertEquals(Arm.TEST, x.coffee.armOf(x.today))
        assertEquals(Arm.NORMAL, x.coffeeNormal.armOf(x.today))
        assertTrue(x.coffeeDone.dayNo(x.today) > x.coffeeDone.total)
        assertTrue(x.coffeeDone.running)
        val w = WorstNight.of(x.year, x.scores, x.today, x.zone, emptySet())
        assertEquals(DayOfWeek.SUNDAY, w.worst!!.dow)
        assertTrue(w.standsOut)
        assertFalse(WorstNight.of(x.makeYear(sundayShort = false), emptyMap(), x.today, x.zone, emptySet()).standsOut)
        // three offers with none running; the running habit and recent answers drop out
        assertEquals(3, ExpMath.offers(x.helps, x.week, w, ExpMath.answered(x.noRun.list, x.today)).size)
        val o = ExpMath.offers(x.helps, x.week, w, ExpMath.answered(x.full.list, x.today))
        assertFalse(o.any { it.habit == x.coffee.habit })
        assertEquals(ExpHabit(HabitKind.NO_LATE_MEAL), o.first().habit)
    }

    @Test fun privacyAndSheetsArePlain() {
        assertTrue(ExpText.PRIVACY.contains("private storage"))
        assertFalse(ExpText.PRIVACY.contains('!'))
        for (o in ExpHabit.PRESETS) assertFalse(o.title.contains('!'))
        assertEquals("expResult", Explain.num(InfoText("The result of one experiment: x", "", ""))?.id)
        assertEquals("worstNight", Explain.num(InfoText("Your sleep by the night of the week: x", "", ""))?.id)
        assertNotNull(Explain.feature(InfoText("Test one habit at a time against x", "", "")))
        assertNotNull(Explain.feature(InfoText("Build a test of one habit: x", "", "")))
    }
}
