package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate

/**
 * 6.0 row 7 (critic round 3: C-71, P-42, C-72, C-74, C-75, P-47, P-49): the numbers on a page add up, say which kind
 * they are, and a tagged or older day never lends its value to another.
 */
class R60_7Test {
    private val sun = LocalDate.of(2026, 11, 29)

    // ---------------------------------------------------------------- C-71 / P-42

    @Test fun theRouteLineNamesTheMovingTimeBesideItsPace() {
        // elapsed 39:59, moving 37:41: the pace is the moving pace and says so
        assertEquals("39:59 · moving 37:41 at 6:23 /km", RouteWords.line(2399, 2261, "6:23 /km"))
        assertEquals("39:59", RouteWords.line(2399, null, null))
    }

    @Test fun drivingIsNeverPartOfTheKmYouMoved() {
        val n = RangeNums(4.0, 2.5, 30.0, 0, 1, 1, null, null, 1, 1, 0, null, 0.0)
        assertEquals(6.5, n.movedKm, 1e-9)
        assertEquals(36.5, n.totalKm, 1e-9)
        val d = DayTrail(sun, emptyList(), emptyList(), emptyList(), mapOf(Doing.WALK to 3.0, Doing.VEHICLE to 12.0), 0, 0, 0, 0)
        assertEquals(3.0, d.movedKm, 1e-9)
    }

    // ---------------------------------------------------------------- C-72

    @Test fun aGapThatPrintsAsZeroHasNoSign() {
        val one: (Double) -> String = { Fmt.num(it, 1) }
        assertEquals("±0.0", signed(0.03, one))
        assertEquals("±0.0", signed(-0.04, one))
        assertEquals("±0.0", signed(0.0, one))
        assertEquals("+0.1", signed(0.06, one))
        assertEquals("−1.2", signed(-1.2, one))
    }

    @Test fun aBeatUnderRestingIsNeverANegativeShare() {
        val z = Zones(35, 58)
        assertEquals(0, z.hrr(50))
        assertEquals(0, z.hrr(58))
        assertTrue(z.hrr(122) > 0)
    }

    // ---------------------------------------------------------------- C-74

    @Test fun theZonesAskNamesWhatIsMissing() {
        assertTrue(ZonesNeed.words(null).contains("age"))
        assertTrue(ZonesNeed.words(40).contains("resting rate"))
        assertTrue(!ZonesNeed.words(40).contains("age"))
        assertEquals("Zones need a resting rate", ZonesNeed.short(40))
    }

    // ---------------------------------------------------------------- C-75

    @Test fun aTaggedDayIsNeverARecord() {
        val today = sun
        val days = (1L..10L).map { k -> today.minusDays(k) }.map { d ->
            val sick = d == today.minusDays(3)
            DayRec(d, steps = if (sick) 30_000 else 8_000 + d.dayOfMonth,
                night = Sleep(Instant.EPOCH, Instant.EPOCH.plusSeconds(3600), if (sick) 780 else 420 + d.dayOfMonth))
        }
        val skip = setOf(today.minusDays(3))
        val all = Insights.records(days, today)!!
        assertEquals(today.minusDays(3), all.steps!!.first)
        val kept = Insights.records(days, today, skip)!!
        assertNotEquals(today.minusDays(3), kept.steps!!.first)
        assertNotEquals(780, kept.sleep!!.second)
    }

    @Test fun theThirtyDayBestSkipsTaggedDaysAndAPastDayCountsItself() {
        val def = Metrics.byKey.getValue("steps")
        val by = (0L..40L).map { k -> sun.minusDays(k) }.associateWith { d ->
            DayRec(d, steps = if (d == sun.minusDays(5)) 40_000 else 9_000 + d.dayOfMonth)
        }
        val r = RlTrend.of(def, by, sun, open = true, skip = setOf(sun.minusDays(5)))
        assertEquals(sun.minusDays(1), r.end)
        val bestDay = r.end.minusDays((29 - r.best!!).toLong())
        assertNotEquals(sun.minusDays(5), bestDay)
        // a past day is whole: its own steps are in the line
        val past = RlTrend.of(def, by, sun, open = false)
        assertEquals(sun, past.end)
        assertEquals(sun.minusDays(5), past.end.minusDays((29 - past.best!!).toLong()))
    }

    @Test fun eachPastDayIsJudgedByItsOwnGoal() {
        val year = (1L..8L).map { k -> sun.minusDays(k) }.map { d -> DayRec(d, steps = 9_000) }
        val w = RlWeek.of(year, sun, 500)
        // today's goal 10,000: none met; each day's own goal of 8,000 that week: all 7 met
        assertEquals(0, w.onGoal(10_000))
        assertEquals(7, w.onGoal { 8_000 })
        val even = w.days.count { it.first.dayOfMonth % 2 == 0 }
        assertEquals(even, w.onGoal { d -> if (d.dayOfMonth % 2 == 0) 8_000 else 10_000 })
        assertEquals("Your goal", goalWords(10_000, listOf(10_000, 10_000), "Your goal"))
        assertTrue(goalWords(10_000, listOf(8_000, 10_000), "Your goal").startsWith("Each day against its own week's goal"))
    }

    // ---------------------------------------------------------------- row 2 leftover (C-56): the board's run fact

    @Test fun theBoardsRunFactCountsAtTheStepGoal() {
        val today = sun
        // 5 days of 9,000 then 4 of 12,000 before today: at a 10,000 goal the run is the 4, at 8,000 all 9
        val days = (1L..9L).map { k -> today.minusDays(k) }.map { d -> DayRec(d, steps = if (d.isAfter(today.minusDays(5))) 12_000 else 9_000) }
        val at10 = Facts.all(days, today, goal = 10_000).firstOrNull { it.id == "run.steps8k" }
        assertTrue(at10 != null && at10.text.contains("4 days") && at10.text.contains("10,000"))
        val at8 = Facts.all(days, today, goal = 8_000).firstOrNull { it.id == "run.steps8k" }
        assertTrue(at8 != null && at8.text.contains("9 days") && at8.text.contains("8,000"))
    }
}
