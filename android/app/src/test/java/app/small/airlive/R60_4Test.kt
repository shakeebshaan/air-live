package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 6.0 row 4: the page map (tab names, WEEK's one week and its moves). Made-up values only. */
class R60_4Test {
    private val sun = LocalDate.of(2026, 12, 6)

    @Test fun tabsAreNamedBySubject() {
        assertEquals(listOf("Move", "Heart", "Workouts", "Sleep", "Week"), RL_TABS)
        assertEquals(TABS.size, RL_TABS.size)
    }

    @Test fun weekIsTheSevenFinishedDaysAgainstTheSevenBefore() {
        // today open: Sun 29 Nov .. Sat 5 Dec against 22 .. 28 Nov
        // 6.0 C-87 short form; C-84: the nights and mornings count through the day on view, and the header says so
        assertEquals("29 Nov–5 Dec vs 22–28 Nov · nights to 6 Dec", RlWeekVs.window(sun, true))
        // a past day on view is over: its 7 days end on it (days and nights alike)
        assertEquals("30 Nov–6 Dec vs 23–29 Nov", RlWeekVs.window(sun, false))
        val v = RlWeekVs.of(sun, true) { d -> if (d.isBefore(sun.minusDays(7))) 8_000.0 else if (d == sun) 99_999.0 else 10_000.0 }!!
        assertEquals(10_000.0, v.week, 0.0) // today's open count is in no sum
        assertEquals(8_000.0, v.prev!!, 0.0)
        assertEquals(7, v.n)
        // a missing day is not a zero; one value is too few
        val few = RlWeekVs.of(sun, true) { d -> if (d == sun.minusDays(1)) 5_000.0 else null }
        assertNull(few)
        val gaps = RlWeekVs.of(sun, true) { d -> if (d == sun.minusDays(1) || d == sun.minusDays(2)) 6_000.0 else null }!!
        assertEquals(6_000.0, gaps.week, 0.0)
        assertNull(gaps.prev)
    }

    @Test fun movesNameWhatGotBetterAndWorse() {
        val year = (1L..14L).map { k ->
            val d = sun.minusDays(k)
            val thisWeek = k <= 7
            DayRec(d, steps = if (thisWeek) 12_000 else 9_000, rest = if (thisWeek) 62.0 else 58.0)
        }
        val m = RlWeekVs.moves(year, sun, true).associateBy { it.def.key }
        assertTrue(m.getValue("steps").better) // more steps is better
        assertTrue(!m.getValue("rest").better) // a higher resting rate is worse
        assertEquals(12_000.0, m.getValue("steps").week, 0.0)
        assertEquals(9_000.0, m.getValue("steps").prev, 0.0)
        // a level number is no move
        val level = (1L..14L).map { k -> DayRec(sun.minusDays(k), steps = 10_000) }
        assertTrue(RlWeekVs.moves(level, sun, true).none { it.def.key == "steps" })
        // a move that rounds away is no move: 39.4 against 38.6 ms both show 39
        val hrv = (1L..14L).map { k -> DayRec(sun.minusDays(k), hrv = if (k <= 7) 39.4 else 38.6) }
        assertTrue(RlWeekVs.moves(hrv, sun, true).none { it.def.key == "hrv" })
    }
}
