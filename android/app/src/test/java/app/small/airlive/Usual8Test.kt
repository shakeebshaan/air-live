package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/** 4.14b: the one weekday usual (Usual8) that X10-X16 share. Made-up values only. */
class Usual8Test {
    private val sun = LocalDate.of(2026, 12, 6)

    private fun weeksBack(vararg v: Double?): Map<LocalDate, Double> =
        v.withIndex().mapNotNull { (i, x) -> x?.let { sun.minusWeeks(i + 1L) to it } }.toMap()

    @Test fun sameWeekdaysAreTheEightBeforeNeverTheDayItself() {
        val w = Usual8.sameWeekdays(sun)
        assertEquals(8, w.size)
        assertTrue(w.all { it.dayOfWeek == DayOfWeek.SUNDAY })
        assertEquals(sun.minusWeeks(1), w.first())
        assertEquals(sun.minusWeeks(8), w.last())
        assertFalse(sun in w)
    }

    @Test fun medianAndMiddleHalfOfEightWeeks() {
        val u = Usual8.of(weeksBack(1000.0, 2000.0, 3000.0, 4000.0, 5000.0, 6000.0, 7000.0, 8000.0), sun)!!
        assertEquals(4500.0, u.median, 1e-9)
        assertEquals(2750.0, u.lo, 1e-9)
        assertEquals(6250.0, u.hi, 1e-9)
        assertEquals(8, u.weeks)
        assertFalse(u.thin)
        assertEquals(sun.minusWeeks(1), u.days.first())
    }

    @Test fun oddCountMedianIsTheMiddleValue() {
        val u = Usual8.of(weeksBack(9000.0, 1000.0, 5000.0), sun)!!
        assertEquals(5000.0, u.median, 1e-9)
        assertEquals(3000.0, u.lo, 1e-9)
        assertEquals(7000.0, u.hi, 1e-9)
        assertEquals(3, u.weeks)
        assertFalse(u.thin)
    }

    @Test fun oneWeekIsItsOwnSpreadAndThin() {
        val u = Usual8.of(weeksBack(null, null, 4200.0), sun)!!
        assertEquals(4200.0, u.median, 1e-9)
        assertEquals(4200.0, u.lo, 1e-9)
        assertEquals(4200.0, u.hi, 1e-9)
        assertEquals(1, u.weeks)
        assertTrue(u.thin)
    }

    @Test fun twoWeeksAreThinThreeAreNot() {
        assertTrue(Usual8.of(weeksBack(1.0, 2.0), sun)!!.thin)
        assertFalse(Usual8.of(weeksBack(1.0, 2.0, 3.0), sun)!!.thin)
    }

    @Test fun noValueIsNullAndOtherWeekdaysDoNotCount() {
        assertNull(Usual8.of(emptyMap(), sun))
        // a Saturday and the day itself are never part of Sunday's usual
        assertNull(Usual8.of(mapOf(sun.minusDays(1) to 5000.0, sun to 6000.0), sun))
    }

    @Test fun olderThanEightWeeksIsLeftOut() {
        val v = weeksBack(1.0, 2.0, 3.0) + (sun.minusWeeks(9) to 1000.0)
        val u = Usual8.of(v, sun)!!
        assertEquals(3, u.weeks)
        assertEquals(2.0, u.median, 1e-9)
    }

    @Test fun taggedDaysAreLeftOutAndDoNotCountAsWeeks() {
        val v = weeksBack(100.0, 5000.0, 5200.0, 5400.0)
        val u = Usual8.of(v, sun, skip = setOf(sun.minusWeeks(1)))!!
        assertEquals(3, u.weeks)
        assertEquals(5200.0, u.median, 1e-9)
        assertFalse(sun.minusWeeks(1) in u.days)
    }

    @Test fun quantileIsLinearBetweenNeighbours() {
        assertTrue(Usual8.quantile(emptyList(), 0.5).isNaN())
        assertEquals(7.0, Usual8.quantile(listOf(7.0), 0.25), 1e-9)
        assertEquals(1.5, Usual8.quantile(listOf(1.0, 2.0), 0.5), 1e-9)
        assertEquals(1.25, Usual8.quantile(listOf(1.0, 2.0), 0.25), 1e-9)
        assertEquals(4.0, Usual8.quantile(listOf(1.0, 2.0, 4.0), 1.0), 1e-9)
        assertEquals(1.0, Usual8.quantile(listOf(1.0, 2.0, 4.0), -1.0), 1e-9)
    }

    @Test fun thinWordsSayHowManyItHas() {
        assertEquals("Your usual needs 3 Sundays of the last 8 weeks; it has 2", Usual8.thinWords(Usual8.of(weeksBack(1.0, 2.0), sun), sun))
        assertEquals("Your usual needs 3 Sundays of the last 8 weeks; it has 0", Usual8.thinWords(null, sun))
        assertEquals("Your usual needs 3 Mondays of the last 8 weeks; it has 1", Usual8.thinWords(1, sun.plusDays(1)))
    }

    @Test fun weekdayWords() {
        assertEquals("Sundays", Usual8.weekdays(sun))
        assertEquals("From the last 8 Sundays", Usual8.fromWords(8, sun))
        assertEquals("From 5 of the last 8 Sundays", Usual8.fromWords(5, sun))
    }

    @Test fun runningTotals() {
        val per = intArrayOf(10, 0, 5, 20)
        assertArrayEquals(intArrayOf(10, 10, 15, 35), Usual8.cum(per))
        // minutes from upTo on add nothing
        assertArrayEquals(intArrayOf(10, 10, 10, 10), Usual8.cum(per, 2))
        val c = Usual8.cum(per)
        assertEquals(0.0, Usual8.by(c, 0), 1e-9)
        assertEquals(10.0, Usual8.by(c, 1), 1e-9)
        assertEquals(15.0, Usual8.by(c, 3), 1e-9)
        assertEquals(35.0, Usual8.by(c, 4), 1e-9)
        assertEquals(35.0, Usual8.by(c, 99), 1e-9)
        assertEquals(0.0, Usual8.by(IntArray(0), 5), 1e-9)
    }

    /** A made-up day of 60 minutes: [a] steps a minute for the first half, [b] for the second. */
    private fun halfDay(a: Int, b: Int) = Usual8.cum(IntArray(60) { if (it < 30) a else b })

    @Test fun curveIsTheMedianRunningTotalAtEachPoint() {
        val cums = mapOf(
            sun.minusWeeks(1) to halfDay(10, 0),
            sun.minusWeeks(2) to halfDay(20, 0),
            sun.minusWeeks(3) to halfDay(30, 0),
            sun.minusDays(1) to halfDay(99, 99), // a Saturday: not part of it
        )
        val c = Usual8.curve(cums, sun, step = 10, minutes = 60)!!
        assertEquals(7, c.med.size)
        assertEquals(60, c.endMinute)
        assertEquals(3, c.weeks)
        assertFalse(c.thin)
        assertEquals(0.0, c.med[0], 1e-9)
        assertEquals(200.0, c.med[1], 1e-9) // by minute 10: 100, 200, 300
        assertEquals(150.0, c.lo[1], 1e-9)
        assertEquals(250.0, c.hi[1], 1e-9)
        assertEquals(600.0, c.end, 1e-9) // 300, 600, 900
        // straight between two points
        assertEquals(100.0, c.at(5).first, 1e-9)
        assertEquals(600.0, c.at(45).first, 1e-9)
        assertEquals(600.0, c.at(999).first, 1e-9)
        assertEquals(0.0, c.at(-5).first, 1e-9)
    }

    @Test fun curveSkipsTaggedDaysAndIsNullWithNone() {
        val cums = mapOf(sun.minusWeeks(1) to halfDay(10, 0), sun.minusWeeks(2) to halfDay(20, 0))
        val c = Usual8.curve(cums, sun, skip = setOf(sun.minusWeeks(1)), step = 10, minutes = 60)!!
        assertEquals(1, c.weeks)
        assertTrue(c.thin)
        assertEquals(listOf(sun.minusWeeks(2)), c.days)
        assertNull(Usual8.curve(cums, sun, skip = cums.keys))
        assertNull(Usual8.curve(emptyMap(), sun))
    }

    @Test fun atMinuteIsExactNotFromThePoints() {
        val cums = mapOf(
            sun.minusWeeks(1) to halfDay(10, 0),
            sun.minusWeeks(2) to halfDay(20, 0),
            sun.minusWeeks(3) to halfDay(30, 0),
        )
        val u = Usual8.atMinute(cums, sun, 7)!!
        assertEquals(140.0, u.median, 1e-9) // 70, 140, 210
        assertEquals(105.0, u.lo, 1e-9)
        assertEquals(175.0, u.hi, 1e-9)
        assertEquals(3, u.weeks)
        assertEquals(2, Usual8.atMinute(cums, sun, 7, skip = setOf(sun.minusWeeks(3)))!!.weeks)
    }

    @Test fun shareOfTheDayByAMinute() {
        val cums = mapOf(
            sun.minusWeeks(1) to halfDay(10, 10), // half by minute 30
            sun.minusWeeks(2) to halfDay(30, 10), // 3/4 by minute 30
            sun.minusWeeks(3) to halfDay(10, 30), // 1/4 by minute 30
            sun.minusWeeks(4) to IntArray(60), // no steps all day: no share
        )
        val s = Usual8.shareAt(cums, sun, 30)!!
        assertEquals(3, s.weeks)
        assertEquals(0.5, s.median, 1e-9)
        assertEquals(0.375, s.lo, 1e-9)
        assertEquals(0.625, s.hi, 1e-9)
        assertEquals(1.0, Usual8.shareAt(cums, sun, 60)!!.median, 1e-9)
        assertEquals(0.0, Usual8.shareAt(cums, sun, 0)!!.median, 1e-9)
        assertNotNull(Usual8.shareAt(cums, sun, 30))
        assertNull(Usual8.shareAt(mapOf(sun.minusWeeks(1) to IntArray(60)), sun, 30))
    }
}
