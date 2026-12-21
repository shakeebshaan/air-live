package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.7 fork H: N8 aftermath curves, N9 response curves and own buttons, N10 decisions, O13 illness look-back. Made-up values only. */
class AftermathTest {
    private val utc: ZoneId = ZoneId.of("UTC")
    private val today: LocalDate = LocalDate.of(2026, 3, 30)
    private fun ms(d: LocalDate, h: Int, m: Int = 0): Long = d.atStartOfDay(utc).plusMinutes(h * 60L + m).toInstant().toEpochMilli()
    private fun night(end: LocalDate, asleep: Int): Sleep {
        val e = end.atStartOfDay(utc).plusHours(7).toInstant()
        return Sleep(e.minusSeconds(asleep * 60L + 1800), e, asleep)
    }

    // ------------------------------------------------------------ N8 events

    @Test fun hardDaysFromAWorkoutOrTheDaysMinutes() {
        val z = Zones(30, 60) // zone 3 from 60 + 0.7 x 130 = 151
        val d1 = today.minusDays(10)
        val d2 = today.minusDays(8)
        val d3 = today.minusDays(6)
        val w = listOf(
            Workout("run", null, Instant.ofEpochMilli(ms(d1, 7)), Instant.ofEpochMilli(ms(d1, 7, 40)), avgHr = 155),
            Workout("walk", null, Instant.ofEpochMilli(ms(d2, 7)), Instant.ofEpochMilli(ms(d2, 7, 50)), avgHr = 110),
            Workout("run", null, Instant.ofEpochMilli(ms(d3, 7)), Instant.ofEpochMilli(ms(d3, 7, 20)), avgHr = 160),
        )
        val zone3 = mapOf(today.minusDays(4) to 35, today.minusDays(3) to 29)
        val ev = Aftermath.events(AfterEvent.HARD, emptyList(), today, utc, w, z, zone3, emptyList(), emptyMap())
        assertEquals(listOf(d1, today.minusDays(4)), ev)
        // no zones (no age yet): none found
        assertEquals(emptyList<LocalDate>(), Aftermath.events(AfterEvent.HARD, emptyList(), today, utc, w, null, zone3, emptyList(), emptyMap()))
    }

    @Test fun zone3CountsMinutesAtZoneThreeOrAbove() {
        val z = Zones(30, 60)
        val hr = IntArray(1440) { if (it < 40) 155 else if (it < 50) 140 else 0 }
        assertEquals(40, Aftermath.zone3(Minutes(today, hr, IntArray(1440)), z))
        assertEquals(0, Aftermath.zone3(Minutes(today, hr, IntArray(1440)), null))
    }

    @Test fun shortNightIsTheEveningItStarted() {
        val days = listOf(DayRec(today.minusDays(5), night = night(today.minusDays(5), 330)), DayRec(today.minusDays(4), night = night(today.minusDays(4), 420)))
        assertEquals(listOf(today.minusDays(6)), Aftermath.events(AfterEvent.SHORT, days, today, utc, emptyList(), null, emptyMap(), emptyList(), emptyMap()))
    }

    @Test fun aDrinkAfterMidnightBelongsToTheEveningBefore() {
        val d = today.minusDays(3)
        val h = listOf(ms(d, 23, 30) to "alcohol", ms(d.plusDays(1), 1, 30) to "alcohol", ms(today.minusDays(9), 20) to "coffee", ms(today, 19) to "alcohol")
        // today's drink has no day after it yet
        assertEquals(listOf(d), Aftermath.events(AfterEvent.DRINK, emptyList(), today, utc, emptyList(), null, emptyMap(), h, emptyMap()))
    }

    @Test fun aTripCountsOnceOnItsLastDay() {
        val tags = mapOf(today.minusDays(9) to "travel", today.minusDays(8) to "travel", today.minusDays(7) to "travel", today.minusDays(3) to "sick", today.minusDays(2) to "travel")
        assertEquals(listOf(today.minusDays(7), today.minusDays(2)), Aftermath.events(AfterEvent.TRAVEL, emptyList(), today, utc, emptyList(), null, emptyMap(), emptyList(), tags))
    }

    // ------------------------------------------------------------ N8 the curves

    /** 100 made-up days with resting heart rate 55 and HRV 50; each event day E has resting +4, +2, +0 and HRV −6, −3, 0 on E+1..E+3. */
    private fun eventDays(events: List<LocalDate>): List<DayRec> {
        val first = today.minusDays(100)
        return (0..100).map { i ->
            val d = first.plusDays(i.toLong())
            val k = events.firstOrNull { !d.isBefore(it.plusDays(1)) && !d.isAfter(it.plusDays(3)) }?.let { java.time.temporal.ChronoUnit.DAYS.between(it, d).toInt() }
            val rest = 55.0 + when (k) { 1 -> 4.0; 2 -> 2.0; else -> 0.0 }
            val hrv = 50.0 + when (k) { 1 -> -6.0; 2 -> -3.0; else -> 0.0 }
            DayRec(d, rest = rest, hrv = hrv)
        }
    }

    @Test fun theNextThreeDaysAgainstTheUsualBefore() {
        val events = (0 until 6).map { today.minusDays(70L - it * 12) }
        val set = Aftermath.set(AfterEvent.DRINK, events, eventDays(events), emptySet())
        assertTrue(set.enough)
        assertEquals(6, set.used)
        val rest = set.lines.first { it.num == AfterNum.REST }
        assertEquals(4.0, rest.delta[0]!!, 1e-9)
        assertEquals(2.0, rest.delta[1]!!, 1e-9)
        assertEquals(0.0, rest.delta[2]!!, 1e-9)
        assertEquals(listOf(6, 6, 6), rest.n)
        assertEquals(3, rest.backBy)
        // no nights in the made-up days: sleep has no line
        assertTrue(set.lines.first { it.num == AfterNum.SLEEP }.delta.all { it == null })
        // HRV moved 6 of a spread of 1 (2 % of 50); resting 4 of 1.1: HRV leads
        assertEquals(AfterNum.HRV, set.lead()!!.num)
        assertEquals("After a drink: HRV −6 ms the next day, back to usual by day 3 (6 events)", Aftermath.line(set))
    }

    @Test fun underFiveEventsSaysHowManySoFar() {
        val events = (0 until 3).map { today.minusDays(60L - it * 12) }
        val set = Aftermath.set(AfterEvent.TRAVEL, events, eventDays(events), emptySet())
        assertFalse(set.enough)
        assertNull(Aftermath.line(set))
        assertEquals("3 of 5 events so far", Aftermath.soFar(set))
    }

    @Test fun eventsWithNoUsualOrNoDaysAfterAreNotUsed() {
        // the first event has under 7 days before it; the last has no readings after it
        val days = eventDays(emptyList()).filter { it.date.isBefore(today.minusDays(5)) }
        val events = listOf(today.minusDays(98), today.minusDays(50), today.minusDays(3))
        assertEquals(1, Aftermath.set(AfterEvent.DRINK, events, days, emptySet()).used)
    }

    @Test fun aShortNightsOwnSleepIsLeftOut() {
        val first = today.minusDays(60)
        val days = (0..60).map { i -> val d = first.plusDays(i.toLong()); DayRec(d, night = night(d, if (i == 45) 300 else 450)) }
        val e = first.plusDays(44)
        val set = Aftermath.set(AfterEvent.SHORT, listOf(e), days, emptySet())
        val sleep = set.lines.first { it.num == AfterNum.SLEEP }
        assertNull(sleep.delta[0])
        assertEquals(0, sleep.n[0])
        assertEquals(0.0, sleep.delta[1]!!, 1e-9)
        assertEquals(2, set.firstDay(sleep))
    }

    @Test fun taggedDaysStayOutOfTheUsual() {
        val events = (0 until 5).map { today.minusDays(60L - it * 12) }
        // 20 days before the first event tagged sick, with resting heart rate 70: left out, the usual stays 55
        val sick = (1L..20L).map { events[0].minusDays(it) }.toSet()
        val days = eventDays(events).map { if (it.date in sick) it.copy(rest = 70.0) else it }
        val rest = Aftermath.set(AfterEvent.DRINK, events, days, sick).lines.first { it.num == AfterNum.REST }
        assertEquals(4.0, rest.delta[0]!!, 1e-9)
        val unskipped = Aftermath.set(AfterEvent.DRINK, events, days, emptySet()).lines.first { it.num == AfterNum.REST }
        assertTrue(unskipped.delta[0]!! < 4.0)
    }

    @Test fun inside_usual_and_not_back() {
        val inside = AfterSet(AfterEvent.HARD, List(5) { today.minusDays(it * 5L + 5) }, 5, listOf(AfterLine(AfterNum.REST, listOf(1.0, 0.5, 0.0), listOf(5, 5, 5), 2.0)))
        assertEquals("After a hard workout day: resting heart rate +1 bpm the next day, inside your usual range (5 events)", Aftermath.line(inside))
        val stuck = AfterSet(AfterEvent.HARD, List(5) { today.minusDays(it * 5L + 5) }, 5, listOf(AfterLine(AfterNum.REST, listOf(5.0, 4.0, 3.0), listOf(5, 5, 5), 2.0)))
        assertEquals("After a hard workout day: resting heart rate +5 bpm the next day, still +3 bpm on day 3 (5 events)", Aftermath.line(stuck))
    }

    // 5.2 B1: N8 on Today, the day after an event
    private fun set(kind: AfterEvent, events: List<LocalDate>, used: Int, line: AfterLine) = AfterSet(kind, events.sorted(), used, listOf(line))

    @Test fun dayAfterPicksYesterdaysKindThatMovesMost() {
        val y = today.minusDays(1)
        val hard = set(AfterEvent.HARD, List(4) { today.minusDays(it * 5L + 6) } + y, 5, AfterLine(AfterNum.REST, listOf(4.0, 2.0, 0.5), listOf(5, 5, 5), 2.0))
        val drink = set(AfterEvent.DRINK, List(5) { today.minusDays(it * 3L + 1) }, 5, AfterLine(AfterNum.HRV, listOf(-6.0, -2.0, 0.0), listOf(5, 5, 5), 4.0))
        // both were yesterday: the hard day's resting rate moves 2 usual half-widths, the drink's HRV 1.5
        assertEquals(AfterEvent.HARD, Aftermath.dayAfter(listOf(drink, hard), today)?.kind)
        assertEquals(AfterEvent.DRINK, Aftermath.dayAfter(listOf(drink), today)?.kind)
        // the day after that (day 2) it no longer shows
        assertNull(Aftermath.dayAfter(listOf(drink, hard), today.plusDays(1)))
    }

    @Test fun dayAfterNeedsFiveEventsAndALine() {
        val y = today.minusDays(1)
        val few = set(AfterEvent.TRAVEL, List(4) { today.minusDays(it * 7L + 1) }, 4, AfterLine(AfterNum.REST, listOf(3.0, 1.0, 0.0), listOf(4, 4, 4), 2.0))
        assertFalse(few.enough)
        assertNull(Aftermath.dayAfter(listOf(few), today))
        val noData = set(AfterEvent.SHORT, List(5) { today.minusDays(it * 4L + 1) }, 5, AfterLine(AfterNum.SLEEP, listOf(null, null, null), listOf(0, 0, 0), null))
        assertEquals(y, noData.events.last())
        assertNull(Aftermath.dayAfter(listOf(noData), today))
        // an event two days ago: today is day 2, not the day after
        val older = set(AfterEvent.DRINK, List(5) { today.minusDays(it * 3L + 2) }, 5, AfterLine(AfterNum.HRV, listOf(-6.0, -2.0, 0.0), listOf(5, 5, 5), 4.0))
        assertNull(Aftermath.dayAfter(listOf(older), today))
    }

    // ------------------------------------------------------------ N9 response curves

    private fun flatDay(d: LocalDate, hr: Int = 60): Minutes = Minutes(d, IntArray(1440) { hr }, IntArray(1440))

    @Test fun stillMinutesOnly() {
        val d = today
        val m = flatDay(d).also { it.steps[600] = 20; it.steps[700] = 5; it.hr[800] = 0 }
        val mins = mapOf(d to m, d.minusDays(1) to flatDay(d.minusDays(1)).also { it.steps[1439] = 12 })
        assertNull(Responses.still(mins, d, 600)) // steps in the minute
        assertNull(Responses.still(mins, d, 701)) // steps in the minute before
        assertEquals(60, Responses.still(mins, d, 702))
        assertNull(Responses.still(mins, d, 800)) // no reading
        assertNull(Responses.still(mins, d, 0)) // the minute before (yesterday 23:59) had steps
        assertEquals(60, Responses.still(mins, d, -5)) // 23:55 yesterday
        assertNull(Responses.still(mins, d, 1445)) // tomorrow: no minutes
    }

    /** 40 days at 60 bpm; on 10 of them a tap at 09:00 and the heart 5 or 7 bpm higher for 70 minutes. */
    private fun coffeeWorld(taps: Int = 10, lift: Boolean = true): Pair<List<Long>, Map<LocalDate, Minutes>> {
        val mins = HashMap<LocalDate, Minutes>()
        val ts = ArrayList<Long>()
        for (i in 1..40) {
            val d = today.minusDays(i.toLong())
            val m = flatDay(d)
            if (i <= taps) {
                ts += ms(d, 9)
                if (lift) for (k in 540 until 610) m.hr[k] = 60 + if (i % 2 == 0) 5 else 7
            }
            mins[d] = m
        }
        return ts to mins
    }

    @Test fun coffeeSixBpmForSeventyMinutes() {
        val (taps, mins) = coffeeWorld()
        val r = Responses.curve("coffee", "Coffee", taps, mins, utc)
        assertEquals(10, r.used)
        assertEquals(0, r.noData)
        assertEquals(30, r.pool)
        assertEquals(Responses.BINS, r.bins.size)
        assertEquals(0.0, r.bins[0]!!, 1e-9) // half an hour before: no difference
        assertEquals(6.0, r.bins[Responses.AT]!!, 1e-9)
        assertEquals(6.0, r.peak!!, 1e-9)
        assertEquals(70, r.lasts)
        assertTrue(r.p!! < 0.001)
        assertTrue(r.clear)
        assertEquals("Coffee: +6 bpm for 70 minutes", Responses.line(r))
    }

    @Test fun noLiftIsNoClearChange() {
        val (taps, mins) = coffeeWorld(lift = false)
        val r = Responses.curve("coffee", "Coffee", taps, mins, utc)
        assertEquals(0.0, r.peak!!, 1e-9)
        assertNull(r.lasts)
        assertFalse(r.clear)
        assertTrue(Responses.line(r).startsWith("Coffee: no clear change"))
    }

    @Test fun underEightTapsAndTapsWithoutMinutes() {
        val (taps, mins) = coffeeWorld(taps = 5)
        val extra = listOf(ms(today.minusDays(80), 9), ms(today.minusDays(81), 9)) // no band minutes those days
        val r = Responses.curve("coffee", "Coffee", taps + extra, mins, utc)
        assertEquals(5, r.used)
        assertEquals(2, r.noData)
        assertFalse(r.enough)
        assertEquals("5 of 8 taps so far · 2 left out", Responses.line(r))
    }

    @Test fun movingAfterTheTapLeavesItOut() {
        val (taps, mins) = coffeeWorld(taps = 9)
        // the newest tap's day: walking for the 2 hours after it
        val d = today.minusDays(1)
        for (k in 540 until 660) mins.getValue(d).steps[k] = 90
        val r = Responses.curve("coffee", "Coffee", taps, mins, utc)
        assertEquals(8, r.used)
        assertEquals(1, r.noData)
    }

    @Test fun aTapNearMidnightReadsTheNextDay() {
        val mins = (0..40).associate { today.minusDays(it.toLong()) to flatDay(today.minusDays(it.toLong())) }
        val taps = (2..9).map { ms(today.minusDays(it.toLong()), 23, 50) }
        val r = Responses.curve("alcohol", "Alcohol", taps, mins, utc)
        assertEquals(8, r.used)
        assertEquals(0.0, r.bins.last()!!, 1e-9)
    }

    @Test fun theButtonsAndTheirTaps() {
        assertEquals(listOf("coffee", "meal", "alcohol", "own:Cold shower"), Responses.kinds(listOf("Cold shower")).map { it.first })
        val h = listOf(3L to "late meal", 1L to "coffee", 5L to "own:Cold shower")
        assertEquals(listOf(2L, 3L), Responses.tapsOf("meal", h, listOf(2L)))
        assertEquals(listOf(5L), Responses.tapsOf("own:Cold shower", h, emptyList()))
    }

    @Test fun oneSampleTest() {
        assertNull(Responses.oneSampleP(listOf(1.0, 2.0)))
        assertEquals(1.0, Responses.oneSampleP(listOf(0.0, 0.0, 0.0))!!, 1e-9)
        // t = 2 with 10 degrees of freedom: p about 0.0734
        val v = listOf(-0.5, 0.5, 1.5, 2.5, 3.5, 0.0, 1.0, 2.0, 0.6, 1.4, 1.0)
        val m = v.average()
        val sd = kotlin.math.sqrt(v.sumOf { (it - m) * (it - m) } / (v.size - 1))
        val t = m / (sd / kotlin.math.sqrt(v.size.toDouble()))
        assertEquals(Chance.tTwoSided(t, 10.0), Responses.oneSampleP(v)!!, 1e-12)
    }

    // ------------------------------------------------------------ own buttons

    @Test fun ownButtonNames() {
        assertEquals("Cold shower", OwnButtons.clean("  Cold   shower!! "))
        assertNull(OwnButtons.clean("!!! ,,"))
        assertEquals(20, OwnButtons.clean("A very long button name indeed")!!.length)
        assertEquals("Tea 2", OwnButtons.clean("Tea, 2"))
        val five = listOf("A", "B", "C", "D", "E")
        assertEquals(five + "Stretch", OwnButtons.add(five, "Stretch"))
        assertNull(OwnButtons.add(five, "b"))
        assertNull(OwnButtons.add(five + "F", "G"))
        assertEquals(listOf("Tea", "Stretch"), OwnButtons.parse("Tea\n\nStretch\nTEA\n"))
        assertEquals("Tea\nStretch\n", OwnButtons.format(listOf("Tea", "Stretch")))
    }

    // ------------------------------------------------------------ N10 decisions

    @Test fun aDecisionKeepsItsStateAndRating() {
        val d = Decision(1_700_000_000_000L, 84, 72, 370, 95, "below", true)
        assertEquals(d, Decision.parse(d.line()))
        val bare = Decision(1_700_000_000_000L, null, null, null, null, null)
        assertEquals(bare, Decision.parse(bare.line()))
        assertNull(Decision.parse("x,1,2"))
        assertEquals("heart 84 bpm, 12 over your usual · slept 6 h 10 m · sleep debt 1 h 35 m · HRV below your range", Decisions.stateWords(d).replace(' ', ' '))
        assertEquals("no live heart reading", Decisions.stateWords(bare))
    }

    @Test fun theSnapshotTakesTheUsualForThisHour() {
        val at = ms(LocalDate.of(2026, 3, 30), 15, 10) // a Monday
        val usual = List(7) { wd -> List<Double?>(24) { h -> if (wd == 0 && h == 15) 70.4 else null } }
        val ins = Ins(
            LocalDate.of(2026, 3, 30), usual = usual, usualAll = List(24) { 66.0 },
            debt = Debt(130, 14, 0, emptyList(), 480),
            hrvStatus = HrvStatus(41.0, 7, Norm(50.0, 45.0, 55.0, 30), "BELOW YOUR RANGE", emptyList()),
            year = listOf(DayRec(LocalDate.of(2026, 3, 30), night = night(LocalDate.of(2026, 3, 30), 395))),
        )
        val d = Decisions.snapshot(at, utc, 88, ins, 58)
        assertEquals(Decision(at, 88, 70, 395, 130, "below"), d)
        // another weekday: the hour over all days; no insights: the resting heart rate
        assertEquals(66, Decisions.snapshot(at + 86_400_000L, utc, null, ins, 58).usual)
        assertEquals(58, Decisions.snapshot(at, utc, null, null, 58).usual)
    }

    @Test fun countsByStateFromTwentyRated() {
        val l = ArrayList<Decision>()
        var t = 0L
        // 14 rested (10 good), 9 with 2 h+ of debt (4 good), 3 not rated
        repeat(14) { l += Decision(t++, 70, 70, 450, 20, "in", it < 10) }
        repeat(9) { l += Decision(t++, 90, 70, 300, 150, "below", it < 4) }
        repeat(3) { l += Decision(t++, null, null, null, null, null) }
        assertEquals("Good calls: ${Fmt.pct(71)} when rested, ${Fmt.pct(44)} with 2 hours of sleep debt", Decisions.headline(l))
        val g = Decisions.groups(l).associateBy { it.label }
        assertEquals(DecisionGroup("Heart 10+ bpm over your usual", 4, 9), g["Heart 10+ bpm over your usual"])
        assertEquals(14, g.getValue("HRV in or above your range").n)
        assertEquals(10, g.getValue("Heart near your usual").good)
        // under 20 rated: no counts, how many so far
        val few = l.take(12)
        assertNull(Decisions.headline(few))
        assertEquals("12 of 20 rated", Decisions.soFar(few))
    }

    @Test fun aSmallStateIsNotShown() {
        val l = List(20) { Decision(it.toLong(), null, null, null, 30, null, it % 2 == 0) } + Decision(99, null, null, null, 200, null, true)
        val gs = Decisions.groups(l)
        assertEquals(listOf("When rested (sleep debt under 1 h)"), gs.map { it.label })
        assertEquals("Good calls: ${Fmt.pct(50)} when rested", Decisions.headline(l))
    }

    @Test fun hrvWords() {
        assertEquals("below", Decisions.hrvKey("BELOW YOUR RANGE"))
        assertEquals("in", Decisions.hrvKey("IN RANGE"))
        assertNull(Decisions.hrvKey(null))
    }

    // ------------------------------------------------------------ O13 illness look-back

    /** 80 made-up days: resting 55, HRV 50, skin 0.0, breathing 14.0; the 3 days before [sick] resting 59, HRV 42, skin +0.4. */
    private fun illDays(sick: List<LocalDate>): List<DayRec> {
        val first = today.minusDays(80)
        return (0..80).map { i ->
            val d = first.plusDays(i.toLong())
            val before = sick.any { s -> d.isBefore(s) && !d.isBefore(s.minusDays(3)) }
            DayRec(d, rest = if (before) 59.0 else 55.0, hrv = if (before) 42.0 else 50.0, skin = if (before) 0.4 else 0.0, breath = 14.0)
        }
    }

    @Test fun theSevenDaysBeforeADate() {
        val sick = today.minusDays(10)
        val l = IllBack.look(sick, illDays(listOf(sick)), emptySet())
        assertEquals((7 downTo 1).toList(), l.days.map { it.back })
        val d1 = l.days.last()
        assertEquals(4.0, d1.rest!!, 1e-9)
        assertEquals(-8.0, d1.hrv!!, 1e-9)
        assertEquals(0.4, d1.skin!!, 1e-9)
        assertEquals(0.0, d1.breath!!, 1e-9)
        assertEquals(0.0, l.days.first().rest!!, 1e-9)
        assertEquals(30, l.usualDays)
        // the off-day flag: two nights in a row from 3 days before, so first up 2 days before
        assertEquals(sick.minusDays(2), l.flag)
        assertEquals("resting heart rate +4 bpm, HRV −8 ms, skin +0.4 °C, breathing 0.0 a minute", IllBack.dayWords(d1)?.replace(' ', ' '))
    }

    @Test fun yourOwnPictureFromTwoDates() {
        val a = today.minusDays(40)
        val b = today.minusDays(10)
        val days = illDays(listOf(a, b))
        val one = listOf(IllBack.look(a, days, emptySet()))
        assertNull(IllBack.picture(one))
        // a third date with no readings at all does not count
        val looks = listOf(IllBack.look(a, days, emptySet()), IllBack.look(b, days, emptySet()), IllBack.look(today.minusDays(200), days, emptySet()))
        val p = IllBack.picture(looks)!!
        assertEquals(2, p.n)
        assertEquals(2, p.flagged)
        assertEquals(4.0, p.days.last().rest!!, 1e-9)
        assertEquals("The off-day flag (two nights in a row) was up in the 3 days before 2 of 2 sick dates", IllBack.flagLine(p))
    }

    @Test fun noFlagWhenOnlyOneNight() {
        val sick = today.minusDays(10)
        val days = illDays(emptyList()).map { if (it.date == sick.minusDays(1)) it.copy(rest = 59.0, hrv = 42.0) else it }
        val l = IllBack.look(sick, days, emptySet())
        assertNull(l.flag)
        assertTrue(l.hasData)
    }

    @Test fun sickDatesFile() {
        val l = IllBack.parse("2026-03-02\nnot a date\n2026-01-20\n2026-03-02\n")
        assertEquals(listOf(LocalDate.of(2026, 1, 20), LocalDate.of(2026, 3, 2)), l)
        assertEquals("2026-01-20\n2026-03-02\n", IllBack.format(l))
        assertNotNull(AfterText.PRIVACY.takeIf { it.isNotBlank() })
    }
}
