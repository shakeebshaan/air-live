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

/** 6.0 critic round 4, the five blockers: C-76, C-77, C-78, C-79 (= P-58), C-80. One test each (C-79 has two). */
class R60_R4BlockersTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = d.atTime(h, m).atZone(zone).toInstant()

    // ---------------------------------------------------------------- C-76: the bedtime plan's usual wake

    /** A night that ended on [d] at [wakeH]:[wakeM] after [inBed] minutes in bed. */
    private fun nightRec(d: LocalDate, wakeH: Int, wakeM: Int, inBed: Int = 480): DayRec {
        val end = at(d, wakeH, wakeM)
        return DayRec(d, night = Sleep(end.minusSeconds(inBed * 60L), end, inBed - 20))
    }

    @Test fun c76BedPlanWakeIsTheBoardsUnwrappedUsualAcrossNoon() {
        // their mornings run 11:30 to 12:30: folding at noon gave 00:00 (or 13:25); the board's usual is about 12:00
        val wakes = listOf(11 to 30, 12 to 30, 11 to 45, 12 to 15, 12 to 0, 11 to 50, 12 to 10)
        val days = wakes.mapIndexed { i, (h, m) -> nightRec(today.minusDays((7 - i).toLong()), h, m) }
        val plan = Brief.bedPlan(Brief.planNights(days, today), 480, 0, zone)!!
        val usual = Insights.usualNight(days, today, zone)!!
        assertEquals(Math.floorMod(usual.second + 720, 1440), plan.wakeMin) // the Sleep board's usual wake, to the minute
        assertEquals(12 * 60, plan.wakeMin)
        assertEquals(7, plan.nights)
        // and a spread across noon the other way (11:35 to 13:50) reads the same as the board, not an hour off
        val w2 = listOf(11 to 35, 13 to 50, 13 to 20, 12 to 40, 13 to 0)
        val d2 = w2.mapIndexed { i, (h, m) -> nightRec(today.minusDays((5 - i).toLong()), h, m) }
        val p2 = Brief.bedPlan(Brief.planNights(d2, today), 480, 0, zone)!!
        assertEquals(Math.floorMod(Insights.usualNight(d2, today, zone)!!.second + 720, 1440), p2.wakeMin)
        assertEquals(13 * 60, p2.wakeMin)
        // tagged days stay out, as on the board
        assertEquals(4, Brief.planNights(d2, today, setOf(today.minusDays(1))).size)
    }

    // ---------------------------------------------------------------- C-77: the streak at each day's own goal

    @Test fun c77StreakJudgesEachDayAtItsOwnGoalOnMergedSteps() {
        // 40 finished days of 8,600-9,200 steps; the weeks' goal is 10,000; this morning is low readiness (eased to 8,000)
        val days = (40 downTo 1).map { DayRec(today.minusDays(it.toLong()), steps = 8_600 + (it % 7) * 100) } + DayRec(today, steps = 500)
        val goalOf = { d: LocalDate -> if (d == today) 8_000 else 10_000 }
        val r = Insights.records(days, today, goal = 8_000, goalOf = goalOf)!!
        assertEquals(0, r.current) // never "40 days in a row at your goal of 8,000" beside "goal met 0 of 7"
        assertNull(r.streak)
        // each day at its own goal: 3 days at a 9,000 goal pass, today not yet
        val goal9 = { _: LocalDate -> 9_000 }
        val d3 = (3 downTo 1).map { DayRec(today.minusDays(it.toLong()), steps = 9_100) } + DayRec(today, steps = 500)
        assertEquals(3, Insights.records(d3, today, goal = 9_000, goalOf = goal9)!!.current)
        // a day on phone steps alone keeps the run (the chart counts it): the band has 0 for yesterday, the phone 9,400
        val gap = d3.map { if (it.date == today.minusDays(1)) it.copy(steps = null) else it }
        assertEquals(0, Insights.records(gap, today, goal = 9_000, goalOf = goal9)!!.current)
        assertEquals(3, Insights.records(gap, today, goal = 9_000, goalOf = goal9, phone = mapOf(today.minusDays(1) to 9_400))!!.current)
        // the run's goals differ from today's: the MOVE line says so
        val mixed = { d: LocalDate -> if (d == today.minusDays(3)) 8_000 else 9_000 }
        assertFalse(Insights.records(d3, today, goal = 9_000, goalOf = mixed)!!.oneGoal)
        assertTrue(Insights.records(d3, today, goal = 9_000, goalOf = goal9)!!.oneGoal)
    }

    // ---------------------------------------------------------------- C-78: one 2-minute drop

    @Test fun c78OneDropRuleEndMinuteAgainstTwoMinutesLaterAndALikeForLikeUsual() {
        // a run 18:00-18:40: last minute 18:39 at 160, then 150, 140, 130
        val hr = IntArray(1440)
        for (i in 18 * 60 until 18 * 60 + 39) hr[i] = 155
        hr[18 * 60 + 39] = 160; hr[18 * 60 + 40] = 150; hr[18 * 60 + 41] = 140; hr[18 * 60 + 42] = 130
        val mins = mapOf(today to Minutes(today, hr, IntArray(1440)))
        val w = Workout("RUNNING", "Evening run", at(today, 18), at(today, 18, 40), avgHr = 155)
        val wi = Insights.workouts(listOf(w), mins, zone, Zones(40, 55), today)!!.items.single()
        assertEquals(20, wi.drop2) // 160 at 18:39 against 140 at 18:41; never the 3-minute 30
        assertEquals(20, HeartFacts.drop2(160, 140))
        assertNull(HeartFacts.drop2(160, 0))
        assertEquals(at(today, 18, 39), HeartFacts.lastMinute(w.end))
        // the usual counts like with like: three tests of 40 never set the usual of a workout's drop
        val tests = (1..3).map { RecoveryResult(at(today.minusDays(it.toLong()), 9).epochSecond, 170, 25, 40, false) }
        val ws = (1..3).map { k -> WorkoutIns(w.copy(start = at(today.minusDays(k.toLong()), 18), end = at(today.minusDays(k.toLong()), 18, 40)), null, 22 + k, null) } + wi
        val r = HeartFacts.recovery(HeartFacts.drops(tests, ws), Instant.MAX, zone)!!
        assertEquals("Evening run", r.newest.workout)
        assertEquals(24, r.usual) // the middle of 23, 24, 25 (the workouts' drops), not of the tests' 40s
        assertEquals(3, r.n)
    }

    // ---------------------------------------------------------------- C-79 / P-58: a past day's WORKOUTS window

    @Test fun c79PastDayActiveMinutesEndOnTheDayAsTheHeaderSays() {
        val past = LocalDate.of(2026, 11, 27)
        val z = Zones(40, 55)
        val mins = (0L..9L).associate { k ->
            val d = past.minusDays(k)
            val hr = IntArray(1440); for (i in 0 until 30) hr[600 + i] = 150 // 30 vigorous minutes each day
            d to Minutes(d, hr, IntArray(1440))
        }
        val a = Insights.active(mins, past, z, open = false)!!
        assertEquals(Week7.days(past, false), a.perDay.map { it.first }) // Sat 21 to Fri 27 Nov, the header's window
        assertEquals(past, a.perDay.last().first)
        assertNull(a.soFar)
        // the open day stands apart as "so far", never in the sum
        val live = Insights.active(mins, past, z, open = true)!!
        assertEquals(past.minusDays(1), live.perDay.last().first)
        assertEquals(60, live.soFar)
        assertEquals(7 * 60, live.total)
    }

    @Test fun c79PastDayInsightsCarryTheWorkoutsAndTheirWindow() {
        val past = LocalDate.of(2026, 11, 27)
        val days = (0L..9L).map { DayRec(past.minusDays(it), steps = 9_000) }
        val runs = listOf(21, 24, 27).map { d -> Workout("RUNNING", "Run", at(LocalDate.of(2026, 11, d), 18), at(LocalDate.of(2026, 11, d), 18, 40)) }
        val ins = Insights.compute(InsIn(days, emptyMap(), at(past, 23, 59), zone, Zones(40, 55), workouts = runs, past = true))
        assertEquals(3, ins.workouts!!.items.size) // never "Workouts 0" on a past day with runs on 21, 24 and 27 Nov
    }

    // ---------------------------------------------------------------- C-80: a second edit keeps the band's times

    @Test fun c80SecondEditStartsFromTheBandsNightAndAJoinedNightKeepsAnOldEdit() {
        val d = LocalDate.of(2026, 12, 4)
        val band = Sleep(at(d.minusDays(1), 23), at(d, 7), 450)
        val raw = DayRec(d, night = band)
        val os = band.start.toEpochMilli(); val oe = band.end.toEpochMilli()
        // first edit: bed an hour earlier
        val e1 = NightEdit(d, os - 3_600_000L, oe, os, oe, 1L)
        val r1 = NightEdits.edited(raw, e1)
        assertEquals(at(d.minusDays(1), 22), r1.night!!.start)
        assertEquals(os to oe, NightEdits.bandTimes(r1)) // the band's times stay known on the edited day
        // second edit, made from the page (orig = the band's times, not the first edit's): it applies
        val (bs, be) = NightEdits.bandTimes(r1)!!
        val e2 = NightEdit(d, os - 1_800_000L, oe + 1_800_000L, bs, be, 2L)
        val r2 = NightEdits.edited(r1, e2)
        assertEquals(at(d.minusDays(1), 22, 30), r2.night!!.start)
        assertEquals(at(d, 7, 30), r2.night!!.end)
        assertEquals(band, r2.bandNight)
        // a pre-6.0 edit made on the first piece (23:00-07:00, wake moved to 06:30) of a night 6.0 now joins with a second
        // piece to 23:00-09:30: the bed end still matches, so the edit still applies there; the wake stays the band's
        val joined = DayRec(d, night = Sleep(at(d.minusDays(1), 23), at(d, 9, 30), 560))
        val old = NightEdit(d, os - 900_000L, at(d, 6, 30).toEpochMilli(), os, oe, 3L)
        val rj = NightEdits.edited(joined, old)
        assertEquals(at(d.minusDays(1), 22, 45), rj.night!!.start)
        assertEquals(at(d, 9, 30), rj.night!!.end)
        // an edit for another night entirely is not applied
        val far = NightEdit(d, os - 86_400_000L, oe - 86_400_000L, os - 86_400_000L, oe - 86_400_000L, 4L)
        assertEquals(raw, NightEdits.edited(raw, far))
        assertNotNull(NightEdits.bandTimes(raw))
    }
}
