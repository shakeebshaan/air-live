package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 5.0 REDLINE release half: the units-in-capitals rule, the week's lap board sums and the 30-day week-against-week rows. */
class RedlinePagesTest {
    @Test fun unitsKeepTheirCaseInCapitals() {
        assertEquals("5.9 km", Caps.up("5.9 km"))
        assertEquals("149 bpm", Caps.up("149 bpm"))
        assertEquals("ABOUT 45 m", Caps.up("About 45 m"))
        assertEquals("6:23 /km", Caps.up("6:23 /km"))
        assertEquals("SUN 13 DEC · 19:30", Caps.up("Sun 13 Dec · 19:30"))
        // a unit joined to its number keeps its case too
        assertEquals("AVERAGE 6h 30m · NEED MET 0 OF 7", Caps.up("Average 6h 30m · need met 0 of 7"))
        assertEquals("BEST 7h05", Caps.up("Best 7h05"))
        assertEquals("ZONE 2 OF 5 · 134–146 bpm", Caps.up("Zone 2 of 5 · 134–146 bpm"))
        // the no-break spaces of a duration split words too
        assertEquals("6\u00A0h\u00A027\u00A0m", Caps.up("6\u00A0h\u00A027\u00A0m"))
        assertEquals("LAST 3 min", Caps.up("Last 3 min"))
        assertEquals("STEPS", Caps.up("Steps"))
        assertEquals("7\u00A0h\u00A016\u00A0m", rlDur(436))
        assertEquals("32\u00A0min", rlDur(32))
        assertEquals("8\u00A0h", rlDur(480))
        assertEquals("7h05", rlDurShort(425))
    }

    private val sun = LocalDate.of(2026, 12, 13)
    private fun rec(d: LocalDate, steps: Int?) = DayRec(d, steps = steps)

    @Test fun theBoardCountsTheLastSevenFinishedDaysAgainstTheSevenBefore() {
        // 6.0 (C-55): Sun 13 is open (12,345 so far), so the 7 finished days are Sun 6 .. Sat 12 and the 7 before
        // 29 Nov .. 5 Dec; today stands apart, in no sum
        val year = (1L..14L).map { k -> sun.minusDays(k) }.map { rec(it, 8_000 + it.dayOfMonth * 100) }
        val w = RlWeek.of(year, sun, 12_345)
        assertEquals(7, w.days.size)
        assertEquals(LocalDate.of(2026, 12, 6), w.first)
        assertEquals(LocalDate.of(2026, 12, 12), w.last)
        assertEquals(sun to 12_345, w.today)
        assertEquals(7, w.counted)
        val thisWeek = (6..12).sumOf { 8_000 + it * 100 }
        assertEquals(thisWeek, w.total)
        val last = listOf(29, 30).sumOf { 8_000 + it * 100 } + (1..5).sumOf { 8_000 + it * 100 }
        assertEquals(last, w.lastSame)
        assertEquals(thisWeek - last, w.gap)
        assertEquals(LocalDate.of(2026, 12, 12), w.best)
        assertEquals(0, w.onGoal(10_000))
        assertEquals(3, w.onGoal(9_000))
        assertEquals(Math.round(thisWeek / 7.0).toInt(), w.average)
        // a past day on view is over: its 7 days end on it, nothing apart
        val sat = LocalDate.of(2026, 12, 12)
        val p = RlWeek.of(year, sat, null, open = false)
        assertEquals(LocalDate.of(2026, 12, 6), p.first)
        assertEquals(sat, p.last)
        assertNull(p.today)
        assertEquals(thisWeek, p.total)
        // a Wednesday: Wed 2 .. Tue 8 finished; the 7 before (25 Nov ..) are not all kept: no comparison
        val wed = LocalDate.of(2026, 12, 9)
        val w2 = RlWeek.of(year, wed, null)
        assertEquals(LocalDate.of(2026, 12, 2), w2.first)
        assertEquals(7, w2.counted)
        assertEquals(8_000 + 500, w2.days[3].second)
        assertNull(w2.lastSame)
        // a day missing last week: no comparison (never a guess)
        val gap = year.filter { it.date != LocalDate.of(2026, 12, 1) }
        assertNull(RlWeek.of(gap, sun, 12_345).lastSame)
        // the first week: nothing kept before Monday 7
        val first = year.filter { !it.date.isBefore(LocalDate.of(2026, 12, 7)) }
        assertNull(RlWeek.of(first, sun, 12_345).gap)
        assertEquals(6, RlWeek.of(first, sun, 12_345).counted)
        assertEquals(0, RlWeek.of(emptyList(), sun, null).counted)
        assertNull(RlWeek.of(emptyList(), sun, null).average)
    }

    @Test fun trendRowsSetTheLastSevenAgainstTheSevenBefore() {
        val def = Metrics.byKey.getValue("rest")
        // 30 days to Sun 13: the 7 before the last 7 at 60, the last 7 at 57, the best (lowest) 55 on 25 Nov
        val by = (0L..29L).map { k -> sun.minusDays(k) }.associateWith { d ->
            val k = java.time.temporal.ChronoUnit.DAYS.between(d, sun)
            DayRec(d, rest = when { d == LocalDate.of(2026, 11, 25) -> 55.0; k <= 6 -> 57.0; k <= 13 -> 60.0; else -> 59.0 })
        }
        val r = RlTrend.of(def, by, sun)
        assertEquals(sun, r.end)
        assertEquals(30, r.line.size)
        assertEquals(57.0, r.week!!, 1e-9)
        assertEquals(7, r.weekN)
        assertEquals(60.0, r.prev!!, 1e-9)
        assertEquals(-3.0, r.delta!!, 1e-9)
        // lower resting heart rate is better
        assertEquals(true, r.better())
        assertEquals(LocalDate.of(2026, 11, 25), r.end.minusDays((29 - r.best!!).toLong()))
        assertEquals("−3 bpm", RlTrend.signed(def, r.delta!!))
        // steps add up through the day: the line ends yesterday
        val steps = RlTrend.of(Metrics.byKey.getValue("steps"), by.mapValues { (d, _) -> DayRec(d, steps = 9_000) }, sun)
        assertEquals(sun.minusDays(1), steps.end)
        assertEquals("Level", RlTrend.signed(steps.def, 0.2))
        // within 1 % of last week is level (10 steps on 15,499), 1 % or more is not (155)
        assertEquals("Level", RlTrend.signed(steps.def, -10.0, 15_499.0))
        assertEquals("−155 steps", RlTrend.signed(steps.def, -155.0, 15_499.0))
        assertNull(steps.better())
        // calories: neither way is better, no best, no tone
        val kcal = RlTrend.of(Metrics.byKey.getValue("kcal"), by.mapValues { (d, _) -> DayRec(d, kcal = 2_000.0 + d.dayOfMonth) }, sun)
        assertNull(kcal.best)
        assertNull(kcal.better())
        // one week kept: no week before
        val short = by.filterKeys { !it.isBefore(sun.minusDays(6)) }
        assertNull(RlTrend.of(def, short, sun).prev)
        assertFalse(RlTrend.of(def, emptyMap(), sun).week != null)
        // sleep in hours reads as hours and minutes
        assertEquals("+44\u00A0min", RlTrend.signed(Metrics.byKey.getValue("sleep"), 44 / 60.0))
        assertEquals("7\u00A0h\u00A016\u00A0m" to "", RlTrend.value(Metrics.byKey.getValue("sleep"), 436 / 60.0))
        assertTrue(RlTrend.level(Metrics.byKey.getValue("sleep"), 0.004))
    }
}
