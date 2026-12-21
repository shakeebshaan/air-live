package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/*
 * 6.0 row 1 fork C (critic round 3): C-54 the Trails delete deletes exactly the dates it names; C-55 today's unfinished day
 * is never counted as a full day (Activity's 7 days, a number's history opened from Trends).
 */
class R60_1CTest {
    private val wed = LocalDate.of(2026, 12, 16)

    // ------------------------------------------------------------ C-54: Trails names and deletes

    @Test fun aRollingSevenDaysIsLastSevenDaysNotThisWeek() {
        val last7 = TrailRanges.last7(wed)
        assertEquals(LocalDate.of(2026, 12, 10), last7.from)
        assertEquals("Last 7 days", TrailRanges.weekTitle(last7, wed))
        // stepped back 7 days: a run of 7 days, not a week
        val back = TrailRanges.step(last7, -1, LocalDate.of(2026, 1, 1), wed)!!
        assertEquals(LocalDate.of(2026, 12, 3), back.from)
        assertEquals("7 days", TrailRanges.weekTitle(back, wed))
        // Monday to Sunday is a week: "This week" while it holds today, else "Week"
        val cal = TrailRanges.period(TrailRange.WEEK, wed, null, wed)
        assertEquals(LocalDate.of(2026, 12, 14), cal.from)
        assertEquals("This week", TrailRanges.weekTitle(cal, wed))
        assertEquals("Week", TrailRanges.weekTitle(TrailRanges.prev(cal)!!, wed))
    }

    @Test fun theDeleteRowNamesTheDatesItDeletesAndNothingElse() {
        // the last 7 days on a Wednesday: 10-16 Dec; last week's Tuesday 9 Dec (today - 7) is kept
        val last7 = TrailRanges.last7(wed)
        val del = TrailRanges.deleteSpan(last7, wed)
        assertEquals(LocalDate.of(2026, 12, 10), del.from)
        assertEquals(wed, del.to)
        assertEquals("10–16 Dec", TrailRanges.deleteWords(last7, wed))
        assertFalse(del.has(wed.minusDays(7)))
        assertTrue(del.has(wed.minusDays(6)))
        // this calendar week so far: Monday 14 to today, never a day to come
        val cal = TrailRanges.period(TrailRange.WEEK, wed, null, wed)
        assertEquals(LocalDate.of(2026, 12, 20), cal.to)
        assertEquals(wed, TrailRanges.deleteSpan(cal, wed).to)
        assertEquals("14–16 Dec", TrailRanges.deleteWords(cal, wed))
        // one day, a whole past month, this month so far, a span over a month end
        assertEquals("Wed 16 Dec", TrailRanges.deleteWords(TrailRanges.period(TrailRange.DAY, wed, null, wed), wed))
        assertEquals("Nov 2026", TrailRanges.deleteWords(TrailRanges.period(TrailRange.MONTH, LocalDate.of(2026, 11, 5), null, wed), wed))
        assertEquals("1–16 Dec", TrailRanges.deleteWords(TrailRanges.period(TrailRange.MONTH, wed, null, wed), wed))
        val jan = LocalDate.of(2027, 1, 2)
        assertEquals("27 Dec – 2 Jan", TrailRanges.deleteWords(TrailRanges.last7(jan), jan))
    }

    // ------------------------------------------------------------ C-55: the last 7 finished days

    @Test fun theSevenFinishedDaysEndYesterdayWhileTodayIsOpen() {
        assertEquals((10..16).map { LocalDate.of(2026, 12, it) }, Week7.days(LocalDate.of(2026, 12, 17), open = true))
        assertEquals((10..16).map { LocalDate.of(2026, 12, it) }, Week7.days(wed, open = false))
        assertEquals((3..9).map { LocalDate.of(2026, 12, it) }, Week7.before(LocalDate.of(2026, 12, 17), open = true))
        assertEquals(wed, Week7.soFar(wed, open = true))
        assertNull(Week7.soFar(wed, open = false))
        assertEquals(wed, Week7.openDay("steps", wed, pastView = false))
        assertEquals(wed, Week7.openDay("kcal", wed, pastView = false))
        assertNull(Week7.openDay("rest", wed, pastView = false)) // a morning number does not grow through the day
        assertNull(Week7.openDay("steps", wed, pastView = true))
    }

    @Test fun activitysSevenDaysLeaveTodaySoFarOutOfEverySum() {
        // the usual pace: 9,000 a finished day; at 09:00 today has 1,500 so far
        val year = (1L..14L).map { DayRec(wed.minusDays(it), steps = 9_000) }
        val w = RlWeek.of(year, wed, 1_500)
        assertEquals(9_000, w.average)            // not 7,928 (the critic's run with today in)
        assertEquals(0, w.gap)                    // even with the 7 before, not −7,500
        assertEquals(63_000, w.total)
        assertEquals(wed to 1_500, w.today)
        assertFalse(w.days.any { it.first == wed })
        // the best day is a finished one, even when today so far is the highest
        val w2 = RlWeek.of(year, wed, 20_000)
        assertTrue(w2.best != wed)
        assertEquals(63_000, w2.total)
    }

    @Test fun aNumbersHistoryNamesTodaySoFarAndLeavesItOutOfTheStats() {
        // 10 days of steps; the last (today) only 1,200 so far
        val first = wed.minusDays(9)
        val v = DoubleArray(10) { if (it == 9) 1_200.0 else 8_000.0 + it * 300 }
        val d = SeriesData(Metrics.byKey.getValue("steps"), first, v)
        val view = buildView(d, 0, 9, 0, emptyList(), emptyList(), wed, 10_000, openDay = wed)
        assertEquals(6, view.open)                // the 7 days shown end on today, index 6
        assertEquals(listOf(0, 1, 2, 3, 4, 5), view.statIdx())
        assertTrue(view.chart.labels[6].endsWith("so far"))
        // the highest and lowest are finished days: today's 1,200 is not the lowest (round 5 P-83: named by the value)
        assertEquals(listOf(5 to "Highest", 0 to "Lowest"), view.chart.marks)
        assertTrue(view.chart.summary.contains("so far 1,200 steps"))
        assertTrue(view.chart.summary.contains("over the finished days"))
        // without an open day everything counts, as before
        val all = buildView(d, 0, 9, 0, emptyList(), emptyList(), wed, 10_000)
        assertNull(all.open)
        assertEquals(7, all.statIdx().size)
        assertEquals(6 to "Lowest", all.chart.marks[1]) // round 5 P-83: the mark names the value, never "Hardest"
        // a whole-day number on the same day is not open (resting heart is measured, not adding up)
        assertNull(buildView(SeriesData(Metrics.byKey.getValue("rest"), first, DoubleArray(10) { 58.0 }), 0, 9, 0, emptyList(), emptyList(), wed, openDay = Week7.openDay("rest", wed, false)).open)
    }

    @Test fun theInfoSheetSaysSoFarAndSetsNoUsualAgainstIt() {
        val steps = Metrics.byKey.getValue("steps")
        val so = numberInfo(steps, 1_200.0, 8_000.0 to 10_000.0, soFar = true).how
        assertTrue(so.contains("Today so far: 1,200 steps"))
        assertFalse(so.contains("your usual 8"))
        val whole = numberInfo(steps, 9_200.0, 8_000.0 to 10_000.0).how
        assertTrue(whole.contains("Today: 9,200 steps, your usual"))
    }
}
