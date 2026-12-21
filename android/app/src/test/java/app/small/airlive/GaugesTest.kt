package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 4.10 fork P: T9 air pressure (the small-hours rule, night-to-night changes, drop days against other days), T10 phone held
 * low (the angle rule, runs, the nudge), T12 loud listening (the volume share, minutes), T14 lift or stairs (the climb finder
 * on made-up pressure series, steps, the week) and the measured battery cost, on made-up readings (UTC). No real data.
 */
class GaugesTest {
    private val z: ZoneId = ZoneOffset.UTC
    private val today: LocalDate = LocalDate.of(2026, 3, 20)
    private val min = 60_000L
    private val hour = 3_600_000L
    private val day = 86_400_000L

    private fun ms(d: LocalDate, h: Int, m: Int = 0): Long = d.atTime(h, m).atZone(z).toInstant().toEpochMilli()

    /** Readings every 15 minutes from 00:00 of [from] for [days] days at [f](epoch ms). */
    private fun series(from: LocalDate, days: Int, f: (Long) -> Double): List<Hpa> {
        val t0 = ms(from, 0)
        return (0 until days * 96).map { k -> val t = t0 + k * 15 * min; Hpa(t, f(t)) }
    }

    /** The pressure at [altM] metres in the standard atmosphere (the inverse of the stair counter's formula). */
    private fun hpaAt(altM: Double): Double = 1013.25 * (1 - altM / 44_330.0).pow(5.255)

    // ------------------------------------------------------------ T9

    @Test fun readingLinesRoundTripAndRejectNonsense() {
        val h = Hpa(1_000L, 1012.345)
        assertEquals("1000,1012.35", h.line())
        assertEquals(1012.35, Hpa.parse(h.line())!!.hpa, 1e-9)
        assertNull(Hpa.parse("1000,2000"))
        assertNull(Hpa.parse("x,1012"))
        assertNull(Hpa.parse("1000"))
    }

    @Test fun smallHoursAreTheMiddleOfTheReadingsFrom1To5() {
        val rs = listOf(
            Hpa(ms(today, 0, 45), 1000.0), // before 01:00: out
            Hpa(ms(today, 1, 0), 1010.0), Hpa(ms(today, 2, 0), 1011.0), Hpa(ms(today, 3, 0), 1013.0), Hpa(ms(today, 4, 45), 1012.0),
            Hpa(ms(today, 5, 0), 1030.0), // 05:00: out
        )
        val n = PressureMath.night(rs, today, z)!!
        assertEquals(4, n.n)
        assertEquals(1011.5, n.hpa, 1e-9)
        // three readings are not enough
        assertNull(PressureMath.night(rs.drop(1).take(3), today, z))
    }

    @Test fun changesNeedANightOnBothSidesAndDropAt5() {
        val nights = listOf(
            NightP(today.minusDays(3), 1015.0, 16), NightP(today.minusDays(2), 1010.0, 16), // fell 5.0: a drop day
            NightP(today.minusDays(1), 1005.1, 16), // fell 4.9: not
            NightP(today.plusDays(1), 1000.0, 16), // today's night missing: no change for yesterday or today
        )
        val ch = PressureMath.changes(nights)
        assertEquals(listOf(today.minusDays(3), today.minusDays(2)), ch.map { it.date })
        assertEquals(-5.0, ch[0].change, 1e-9)
        assertTrue(ch[0].drop)
        assertFalse(ch[1].drop)
    }

    @Test fun aFloorChangeInTheDayDoesNotMoveTheNightToNightChange() {
        // steady weather; every day 09:00-17:00 the phone sits 30 m higher (an office floor): about 3.6 hPa lower
        val rs = series(today.minusDays(4), 5) { t ->
            val h = java.time.Instant.ofEpochMilli(t).atZone(z).hour
            if (h in 9..16) hpaAt(30.0) else hpaAt(0.0)
        }
        val ch = PressureMath.changes(PressureMath.nights(rs, z))
        assertEquals(4, ch.size)
        assertTrue(ch.all { kotlin.math.abs(it.change) < 0.01 && !it.drop })
    }

    @Test fun aFrontIsADropDay() {
        // 1015 hPa falling 8 hPa through one day, then steady
        val start = ms(today.minusDays(2), 0)
        val rs = series(today.minusDays(3), 5) { t -> if (t < start) 1015.0 else if (t < start + day) 1015.0 - 8.0 * (t - start) / day else 1007.0 }
        val ch = PressureMath.changes(PressureMath.nights(rs, z)).associateBy { it.date }
        assertTrue(ch.getValue(today.minusDays(2)).drop)
        assertEquals(-8.0 * 22 / 24, ch.getValue(today.minusDays(2)).change, 0.5)
        assertFalse(ch.getValue(today.minusDays(3)).drop)
        assertFalse(ch.getValue(today).drop)
    }

    @Test fun latestIsAtMost30MinutesOldAndHourlyGroupsTheDay() {
        val rs = listOf(Hpa(ms(today, 10, 0), 1010.0), Hpa(ms(today, 10, 30), 1012.0), Hpa(ms(today, 12, 10), 1011.0))
        assertEquals(1011.0, PressureMath.latest(rs, ms(today, 12, 40))!!.hpa, 1e-9)
        assertNull(PressureMath.latest(rs, ms(today, 12, 41)))
        assertEquals(listOf(10 to 1011.0, 12 to 1011.0), PressureMath.hourly(rs, today, z))
    }

    private fun changes(drops: Int, others: Int): List<DayChange> =
        (1..drops).map { DayChange(today.minusDays(it.toLong() * 2), -6.0) } + (1..others).map { DayChange(today.minusDays(it.toLong() * 2 + 1), 1.0) }

    @Test fun dropDaysAgainstOtherDaysAverageEachSideFromFiveDays() {
        val ch = changes(6, 8)
        val recs = ch.map { c -> DayRec(c.date.plusDays(1), rest = if (c.drop) 60.0 else 55.0, hrv = if (c.drop) 40.0 else 50.0, night = null) }
        val taps = ch.flatMap { c ->
            val t = ms(c.date, 12)
            listOf(t to (if (c.drop) "mood2" else "mood4"), t + min to (if (c.drop) "energy2" else "energy4")) + if (c.drop) listOf(t + 2 * min to "headache") else emptyList()
        } + listOf(ms(today.minusDays(2), 13) to "coffee")
        val c = PressureMath.compare(ch, recs, taps, emptySet(), z)
        assertEquals(6, c.dropDays)
        assertEquals(8, c.otherDays)
        val by = c.rows.associateBy { it.name }
        assertEquals(2.0, by.getValue("Mood").drop!!, 1e-9)
        assertEquals(4.0, by.getValue("Mood").other!!, 1e-9)
        assertEquals(100.0, by.getValue("A headache").drop!!, 1e-9)
        assertEquals(0.0, by.getValue("A headache").other!!, 1e-9)
        assertTrue(by.getValue("A headache").share)
        assertEquals(60.0, by.getValue("Next morning's resting rate").drop!!, 1e-9)
        assertEquals(50.0, by.getValue("Next morning's HRV").other!!, 1e-9)
        // no nights in the made-up days: the sleep row says how many it has
        assertNull(by.getValue("That night's sleep").drop)
        assertEquals(0, by.getValue("That night's sleep").dropN)
        // clear differences with no spread pass the check
        assertTrue(by.getValue("Mood").clear)
    }

    @Test fun fourDropDaysHideTheAveragesAndTaggedDaysAreLeftOut() {
        val ch = changes(5, 8)
        val taps = ch.map { ms(it.date, 9) to "mood3" }
        val tags = setOf(ch.first().date)
        val c = PressureMath.compare(ch, emptyList(), taps, tags, z)
        assertEquals(1, c.tagged)
        assertEquals(4, c.dropDays)
        val mood = c.rows.first { it.name == "Mood" }
        assertNull(mood.drop)
        assertNull(mood.p)
        assertEquals(4, mood.dropN)
        assertEquals(8, mood.otherN)
        assertFalse(mood.clear)
        // never a headache logged: no headache row
        assertTrue(c.rows.none { it.name == "A headache" })
    }

    // ------------------------------------------------------------ T10

    @Test fun theAngleIsFromFlatFaceUp() {
        assertEquals(0.0, TiltMath.angle(0.0, 0.0, 9.81)!!, 1e-9)
        assertEquals(90.0, TiltMath.angle(0.0, 9.81, 0.0)!!, 1e-9)
        assertEquals(180.0, TiltMath.angle(0.0, 0.0, -9.81)!!, 1e-9)
        val r = Math.toRadians(20.0)
        assertEquals(20.0, TiltMath.angle(0.0, 9.81 * kotlin.math.sin(r), 9.81 * kotlin.math.cos(r))!!, 1e-6)
        assertNull(TiltMath.angle(0.1, 0.1, 0.1))
    }

    @Test fun heldLowIsMoreThan3AndAtMost30Degrees() {
        assertFalse(TiltMath.low(2.9))
        assertFalse(TiltMath.low(3.0))
        assertTrue(TiltMath.low(3.1))
        assertTrue(TiltMath.low(30.0))
        assertFalse(TiltMath.low(30.1))
        assertFalse(TiltMath.low(75.0))
    }

    @Test fun aRunSurvivesTwoUprightReadingsAndEndsAtThreeOrAGap() {
        val r = TiltRun()
        var t = 0L
        repeat(10) { r.feed(t, true); t += 10_000 }
        assertEquals(100, r.lowSec)
        r.feed(t, false); t += 10_000
        r.feed(t, false); t += 10_000
        assertEquals(110, r.feed(t, true)); t += 10_000
        repeat(3) { r.feed(t, false); t += 10_000 }
        assertEquals(0, r.lowSec)
        r.feed(t, true)
        // the screen was off for a minute
        assertEquals(10, r.feed(t + 61_000, true))
    }

    @Test fun theNudgeComesAt20MinutesAndAtMostOnceAnHour() {
        assertFalse(TiltMath.nudgeDue(false, 1_500, 0, 10 * hour))
        assertFalse(TiltMath.nudgeDue(true, 1_190, 0, 10 * hour))
        assertTrue(TiltMath.nudgeDue(true, 1_200, 0, 10 * hour))
        assertFalse(TiltMath.nudgeDue(true, 1_200, 10 * hour - 59 * min, 10 * hour))
        assertTrue(TiltMath.nudgeDue(true, 1_200, 9 * hour, 10 * hour))
    }

    @Test fun daysSumTheMinutesAndFindTheLongestMostlyLowRun() {
        val m0 = ms(today, 8) / min
        val mins = listOf(
            TiltMin(m0, 6, 6), TiltMin(m0 + 1, 6, 4), TiltMin(m0 + 2, 6, 3), // 3 mostly-low minutes in a row
            TiltMin(m0 + 3, 6, 1), // not mostly low: ends the run
            TiltMin(m0 + 10, 6, 6), TiltMin(m0 + 12, 6, 6), // a gap between them: runs of 1
            TiltMin(ms(today.minusDays(1), 22) / min, 3, 3),
        )
        val days = TiltMath.days(mins, today, z)
        assertEquals(TiltMath.SHOW_DAYS, days.size)
        val d = days.last()
        assertEquals(today, d.date)
        assertEquals((6 + 4 + 3 + 1 + 6 + 6) * 10, d.lowSec)
        assertEquals(36 * 10, d.sampledSec)
        assertEquals(3, d.longestMin)
        assertEquals(30, days[days.size - 2].lowSec)
        assertEquals(0, days.first().sampledSec)
        assertNull(TiltMin.parse("1,13,1"))
        assertNull(TiltMin.parse("1,6,7"))
        assertEquals(TiltMin(5, 6, 2), TiltMin.parse(TiltMin(5, 6, 2).line()))
    }

    // ------------------------------------------------------------ T12

    @Test fun loudIsAbove80PercentOfTheMaximum() {
        assertEquals(80, LoudMath.pct(12, 15))
        assertFalse(LoudMath.loud(LoudMath.pct(12, 15)))
        assertEquals(87, LoudMath.pct(13, 15))
        assertTrue(LoudMath.loud(87))
        assertEquals(0, LoudMath.pct(5, 0))
        assertEquals(100, LoudMath.pct(20, 15))
    }

    @Test fun aMinuteCountsOnceAndTheWeekHasSevenDays() {
        val m0 = ms(today, 18) / min
        val mins = listOf(LoudMin(m0, 90), LoudMin(m0, 50), LoudMin(m0 + 1, 85), LoudMin(m0 + 2, 60), LoudMin(ms(today.minusDays(6), 9) / min, 95), LoudMin(ms(today.minusDays(7), 9) / min, 95))
        val days = LoudMath.days(mins, today, z)
        assertEquals(7, days.size)
        // the second sample of the first minute replaces the first
        assertEquals(LoudDay(today, 3, 1), days.last())
        assertEquals(LoudDay(today.minusDays(6), 1, 1), days.first())
        assertNull(LoudMin.parse("1,101"))
    }

    // ------------------------------------------------------------ T14

    /** Readings once a second from [t0] of the heights [alt] (m), with a little sensor noise. */
    private fun feed(f: ClimbFinder, t0: Long, alt: List<Double>): List<Climb> {
        val out = ArrayList<Climb>()
        alt.forEachIndexed { i, a -> f.feed(t0 + i * 1000L, hpaAt(a + if (i % 2 == 0) 0.05 else -0.05))?.let { out += it } }
        return out
    }

    @Test fun aStairClimbOfThreeFloorsIsOneClimb() {
        val alt = List(60) { 10.0 } + List(45) { 10.0 + 9.0 * (it + 1) / 45 } + List(60) { 19.0 }
        val f = ClimbFinder()
        val cs = feed(f, 0L, alt)
        assertEquals(1, cs.size)
        assertEquals(9.0, cs[0].riseM, 0.3)
        assertTrue(cs[0].t1 - cs[0].t0 in 40_000L..50_000L)
    }

    @Test fun aLiftRideAndTheWayBackDown() {
        // 30 m up in 25 s, a minute there, back down in 25 s: one climb (down is never one)
        val alt = List(30) { 0.0 } + List(25) { 30.0 * (it + 1) / 25 } + List(60) { 30.0 } + List(25) { 30.0 - 30.0 * (it + 1) / 25 } + List(60) { 0.0 }
        val cs = feed(ClimbFinder(), 0L, alt)
        assertEquals(1, cs.size)
        assertEquals(30.0, cs[0].riseM, 0.5)
    }

    @Test fun weatherDriftNoiseAndADoorAreNotClimbs() {
        // the weather: 1.5 hPa an hour falling (about 12 m an hour "up") for an hour, plus a door's one-reading jump of 6 m
        val f = ClimbFinder()
        var n = 0
        for (i in 0 until 3600) {
            val a = 12.0 * i / 3600 + (if (i == 1800) 6.0 else 0.0) + (if (i % 3 == 0) 0.2 else -0.1)
            if (f.feed(i * 1000L, hpaAt(a)) != null) n++
        }
        assertEquals(0, n)
        assertNull(f.finish())
    }

    @Test fun aGapEndsAClimbAtItsTop() {
        val f = ClimbFinder()
        feed(f, 0L, List(20) { 0.0 } + List(10) { 4.0 * (it + 1) / 10 } + List(3) { 4.0 })
        // the batch was lost: the next reading comes 40 s later
        val c = f.feed(73_000L, hpaAt(4.0))
        assertNotNull(c)
        assertEquals(4.0, c!!.riseM, 0.3)
    }

    @Test fun stepsTellTheStairsFromTheLift() {
        assertEquals(ClimbKind.STAIRS, ClimbMath.kind(18, 40_000))
        assertEquals(ClimbKind.STAIRS, ClimbMath.kind(8, 40_000))
        assertEquals(ClimbKind.UNSURE, ClimbMath.kind(5, 40_000))
        assertEquals(ClimbKind.LIFT, ClimbMath.kind(3, 30_000))
        assertEquals(ClimbKind.LIFT, ClimbMath.kind(0, 90_000))
        assertEquals(ClimbKind.UNSURE, ClimbMath.kind(0, 91_000))
        assertEquals(ClimbKind.UNSURE, ClimbMath.kind(null, 30_000))
        val counter = listOf(0L to 100L, 20_000L to 110L, 50_000L to 130L, 90_000L to 131L)
        assertEquals(20, ClimbMath.stepsBetween(counter, 25_000L, 60_000L))
        assertNull(ClimbMath.stepsBetween(counter, -5_000L, 60_000L))
        // nothing after the climb's end and the last reading long before it: not counted
        assertNull(ClimbMath.stepsBetween(counter, 95_000L, 200_000L))
    }

    @Test fun theWeekCountsByKindAndPlace() {
        fun c(d: LocalDate, steps: Int?, place: String?) = Climb(ms(d, 10), ms(d, 10) + 40_000, 3.1, steps, place)
        val cs = listOf(
            c(today, 20, "Office"), c(today, 0, "Office"), c(today.minusDays(1), 0, "Office"), c(today.minusDays(2), 15, "Home"),
            c(today.minusDays(3), 5, "Office"), c(today.minusDays(6), 12, null), c(today.minusDays(7), 12, "Home"),
        )
        val w = ClimbMath.week(cs, today, z)
        assertEquals(3, w.stairs)
        assertEquals(2, w.lift)
        assertEquals(1, w.unsure)
        assertEquals(listOf(Triple("Office", 1, 2), Triple("Home", 1, 0)), w.places)
        assertEquals("Stairs 3 of 5 times in the last 7 days (1 not sure).", GaugesWords.climbLine(w))
        val one = Climb(1L, 2L, 3.04, null, "Place, 2")
        assertEquals(Climb(1L, 2L, 3.0, null, "Place  2"), Climb.parse(one.line()))
    }

    // ------------------------------------------------------------ battery

    @Test fun theCostComparesHoursWithItOnAgainstEveryGaugeOff() {
        val k = GaugesKeys.T14_ON
        val q = 15 * min
        val marks = ArrayList<BattMark>()
        // 3 h with every gauge off: 1 % an hour; 3 h with T14 on: 1.5 % an hour
        var t = 0L
        repeat(13) { i -> marks += BattMark(t, 90 - i * 25 / 100, null, false, emptySet()); t += q }
        var ten = 870
        repeat(13) { marks += BattMark(t, ten / 10, null, false, setOf(k)); t += q; ten -= 4 }
        // charging and plugged stretches are left out
        marks += BattMark(t, 50, null, true, setOf(k)); t += q
        marks += BattMark(t, 60, null, true, setOf(k))
        val c = BattMath.cost(marks, k)
        assertEquals(3.0, c.offH, 1e-9)
        assertEquals(3.0, c.onH, 1e-9)
        assertTrue(c.ready)
        assertFalse(c.mA)
        assertTrue(c.extra!! > 0)
        // another sampler's switch: no hours with it on
        assertEquals(0.0, BattMath.cost(marks, GaugesKeys.T9_ON).onH, 1e-9)
        assertFalse(BattMath.cost(marks, GaugesKeys.T9_ON).ready)
    }

    @Test fun theChargeCounterGivesMilliampsAndLongGapsAreLeftOut() {
        val k = GaugesKeys.T9_ON
        val marks = listOf(
            BattMark(0L, 80, 3_000_000, false, emptySet()), BattMark(2 * hour, 78, 2_800_000, false, emptySet()), // 100 mA off
            BattMark(3 * hour, 78, 2_800_000, false, setOf(k)), BattMark(5 * hour, 75, 2_560_000, false, setOf(k)), // 120 mA on
            BattMark(9 * hour, 70, 2_000_000, false, setOf(k)), // 4 h gap: out
        )
        val c = BattMath.cost(marks, k)
        assertTrue(c.mA)
        assertEquals(2.0, c.onH, 1e-9)
        assertEquals(120.0, c.onRate!!, 1e-6)
        assertEquals(100.0, c.offRate!!, 1e-6)
        assertEquals(20.0, c.extra!!, 1e-6)
        assertTrue(GaugesWords.cost(c).contains("about 20 mA more"))
        assertTrue(GaugesWords.cost(BattMath.cost(marks.take(2), k)).startsWith("Battery cost: not measured yet"))
        val m = BattMark(5L, 40, null, true, setOf(GaugesKeys.T9_ON, GaugesKeys.T12_ON))
        assertEquals(m, BattMark.parse(m.line()))
    }

    @Test fun thePrivacyParagraphSaysWhatIsKept() {
        assertTrue(GaugesText.PRIVACY.contains("private storage"))
        assertTrue(GaugesText.PRIVACY.contains("Nothing else is sent"))
        assertFalse(GaugesText.PRIVACY.contains('!'))
    }
}
