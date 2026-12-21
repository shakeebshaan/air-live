package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/*
 * Critic round 6, group 2: the regressions of round-5 fixes and the quantities that read two ways (C-130 .. C-137, P-74,
 * P-81, P-94, P-95, P-101). C-132 and P-93 are in R60_R6Group1Test (written first, red on cbb01cdb). Made-up values only.
 */
class R60_R6Group2Test {
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val d: LocalDate = LocalDate.of(2026, 12, 16) // a Wednesday

    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = LocalDateTime.of(day, LocalTime.of(h, m)).atZone(zone).toInstant()

    // ---------------------------------------------------------------- C-130

    @Test fun c130TheFloatingHeartComesBackOnlyWhereHeCanSeeIt() {
        assertTrue(FloatRestore.now(want = true, shown = false, allowed = true, screenOn = true, locked = false))
        assertFalse("a widget update at night: screen off", FloatRestore.now(true, false, true, screenOn = false, locked = true))
        assertFalse("screen on behind the lock screen: wait for the unlock", FloatRestore.now(true, false, true, screenOn = true, locked = true))
        assertFalse("closed by them", FloatRestore.now(false, false, true, true, false))
        assertFalse("already up", FloatRestore.now(true, true, true, true, false))
        assertFalse("Display over other apps off", FloatRestore.now(true, false, false, true, false))
    }

    // ---------------------------------------------------------------- C-131

    @Test fun c131AStopForStillnessAtANamedPlaceBringsItsNudge() {
        assertEquals("Home for the night", Arrival.nudge(PlaceKind.HOME, 21)!!.first)
        assertEquals("Home for the night", Arrival.nudge(PlaceKind.HOME, 1)!!.first)
        assertNull("home in the afternoon: nothing", Arrival.nudge(PlaceKind.HOME, 15))
        assertEquals("At the gym", Arrival.nudge(PlaceKind.GYM, 7)!!.first)
        assertNull(Arrival.nudge(PlaceKind.WORK, 9))
        assertFalse("the nudge never points at the PHONE page REDLINE removed", Arrival.nudge(PlaceKind.HOME, 21)!!.second.contains("PHONE page"))
        assertTrue(Arrival.trailOn(TrailCfg(true), 1_000L))
        assertFalse(Arrival.trailOn(TrailCfg(false), 1_000L))
        assertFalse("paused", Arrival.trailOn(TrailCfg(true, pausedUntil = 5_000L), 1_000L))
    }

    // ---------------------------------------------------------------- C-133

    @Test fun c133AShortNightSettlesOnceHeIsUpAndADozeGivesWayToTheMainSleep() {
        // (a) a real short night (05:00-07:40), then a steady 450 steps an hour, never 1,000 inside 2 h
        val short = Sleep(at(d, 5), at(d, 7, 40), 150)
        val steady: (Instant) -> Int = { t -> ((at(d, 8, 30).epochSecond - t.epochSecond).coerceAtLeast(0) * 450 / 3600).toInt() }
        assertEquals("settled by 08:30, not held all day", short, DayMath.nightAndNaps(d, zone, listOf(short), now = at(d, 8, 30), stepsAfter = steady).first)
        assertNull("08:00: only 20 min up", DayMath.nightAndNaps(d, zone, listOf(short), now = at(d, 8), stepsAfter = steady).first)
        // a sleep started since it ended (a nap at 09:30): round 8 C-152 replaced this expectation (it was held all day):
        // back to bed within 2 h joins the short night, 05:00-09:50, a long night that settles at once
        val again = Sleep(at(d, 9, 30), at(d, 9, 50), 20)
        val steady10: (Instant) -> Int = { t -> ((at(d, 10).epochSecond - t.epochSecond).coerceAtLeast(0) * 450 / 3600).toInt() }
        val joined = DayMath.nightAndNaps(d, zone, listOf(short, again), now = at(d, 10), stepsAfter = steady10).first!!
        assertEquals(at(d, 5), joined.start)
        assertEquals(at(d, 9, 50), joined.end)
        assertEquals(170, joined.asleep)
        // the old rule's good case still holds: a short night with a short back-to-bed sleep is still short, and a sleep
        // since (or no steps up) keeps it unsettled: 05:00-06:00 + 07:10-07:40 is not the night at 07:50
        val s1 = Sleep(at(d, 5), at(d, 6), 60)
        val s2 = Sleep(at(d, 7, 10), at(d, 7, 40), 30)
        val third = Sleep(at(d, 8, 30), at(d, 8, 45), 15)
        assertNull(DayMath.nightAndNaps(d, zone, listOf(s1, s2), now = at(d, 7, 50), stepsAfter = steady).first)
        assertEquals(at(d, 8, 45), DayMath.nightAndNaps(d, zone, listOf(s1, s2, third), null, steady).first?.end)
        // (b) a doze kept before the main sleep synced gives way to it, whichever read is newer
        val doze = Sleep(at(d, 0, 30), at(d, 1, 15), 45)
        val main = Sleep(at(d, 5), at(d, 13, 40), 480)
        assertEquals(main, DayRec(d, night = doze).over(DayRec(d, night = main)).night)
        assertEquals(main, DayRec(d, night = main).over(DayRec(d, night = doze)).night)
        // a long night is never replaced by another read's
        val other = Sleep(at(d.minusDays(1), 23), at(d, 6, 30), 420)
        assertEquals(other, DayRec(d, night = other).over(DayRec(d, night = main)).night)
    }

    // ---------------------------------------------------------------- C-135

    @Test fun c135SweetSpotsAndYourBestBedtimeReadOneGate() {
        val rows = (0 until 80).associate { k ->
            val day = d.minusDays(80L - k)
            val bed = 22 * 60.0 + (k * 37 % 120)
            day to mapOf("bed" to bed, "hrv" to (if (bed < 23 * 60) 48.0 else 44.5) + (k * 13 % 7), "deep" to 80.0 + (k * 7 % 11), "sleep" to 420.0 + (k * 11 % 30), "steps" to 6000.0 + k * 50)
        }
        val t = DayTable(d, rows, emptyMap())
        val all = Reading.sweets(t, "bed", Reading.BED_RESULTS)
        for ((i, r) in Reading.BED_RESULTS.withIndex()) assertEquals(r, all[i], Reading.sweetOf(t, "bed", r))
        assertEquals(Reading.sweet(t, "steps", "hrv"), Reading.sweetOf(t, "steps", "hrv"))
    }

    // ---------------------------------------------------------------- C-137

    @Test fun c137APinnedGoalAppliesFromTheDayItWasSet() {
        val v = PinGoal.set(null, 12_000, d)
        assertNull("the days before keep their own goal", PinGoal.on(v, d.minusDays(1)))
        assertEquals(12_000, PinGoal.on(v, d))
        assertEquals(d, PinGoal.since(v, d.plusDays(5)))
        val raised = PinGoal.set(v, 12_500, d.plusDays(2))
        assertEquals(12_000, PinGoal.on(raised, d.plusDays(1)))
        assertEquals(12_500, PinGoal.on(raised, d.plusDays(2)))
        val off = PinGoal.set(raised, null, d.plusDays(3))
        assertNull(PinGoal.on(off, d.plusDays(3)))
        assertEquals("off from that day; the pinned days stay pinned", 12_500, PinGoal.on(off, d.plusDays(2)))
        assertNull("never pinned: nothing kept", PinGoal.set(null, null, d))
        // a pin kept before round 6 (no day) applies as it did
        assertEquals(12_000, PinGoal.on("12000", d.minusDays(40)))
        // the 40 days at 11,000 against a 10,000 week goal stay met when the user pins 12,000 today
        val goalOf: (LocalDate) -> Int = { day -> PinGoal.on(v, day) ?: 10_000 }
        val days = (40 downTo 1).map { DayRec(d.minusDays(it.toLong()), steps = 11_000) }
        assertEquals(40, Insights.records(days, d, goal = 12_000, goalOf = goalOf)!!.current)
    }

    // ---------------------------------------------------------------- P-74

    @Test fun p74TheRecoveryDropReadsTheSyncedMinutesHeartReads() {
        val dayStart = at(d, 0).toEpochMilli()
        val end = 18 * 60 + 42
        // live seconds read higher (live wins in the merged minutes); the synced minutes are HEART's
        val merged = IntArray(1440) { m -> when (m) { end - 1 -> 152; end -> 136; end + 1 -> 128; else -> 0 } }
        val synced = IntArray(1440) { m -> when (m) { end - 1 -> 147; end -> 135; end + 1 -> 128; else -> 0 } }
        val to = dayStart + end * 60_000L
        val now = to + 10 * 60_000L
        val r = Recovery.at("Zone 3+ effort", to - 40 * 60_000L, to, merged, null, dayStart, now, synced)
        assertEquals(147, r.endBpm)
        assertEquals(HeartFacts.drop2(147, 128), r.drop2)
        assertEquals("no synced minutes: the merged ones", 152, Recovery.at("x", to - 40 * 60_000L, to, merged, null, dayStart, now, null).endBpm)
    }

    // ---------------------------------------------------------------- P-94

    @Test fun p94OneReadinessVerdictOnTheRowThePillAndTheCall() {
        val r = RedSample.full.ins!!.readiness!!.copy(label = "READY", date = d)
        val easy = Advice("EASY", listOf("readiness 84", "this week's effort 66% above your usual"))
        assertEquals("Take it easy", ReadyWords.word(r, false, easy))
        assertEquals("Take it easy", readinessPill(r, false, easy).second)
        assertEquals(Tone.WATCH, readinessPill(r, false, easy).first)
        assertTrue(readinessWords(easy, r)!!.first.startsWith("Take it easy"))
        val line = ReadyWords.line(r, false, d, easy)
        assertTrue(line, line.startsWith("Take it easy: this week's effort 66"))
        // no call: the score's own label, never Good / Low
        assertEquals("Ready", readinessPill(r, false).second)
        assertEquals("Take it easy", readinessPill(r.copy(label = "TAKE IT EASY"), false).second)
        assertEquals("Go easy", readinessPill(r, true).second)
    }

    // ---------------------------------------------------------------- P-101

    @Test fun p101TheWeekStoryIsWeeksOwnSevenDaysAndItsTipReadsTheShownValues() {
        val today = d // Wednesday: the calendar week and WEEK's 7 finished days differ
        assertEquals(DayOfWeek.WEDNESDAY, today.dayOfWeek)
        val now = listOf(390, 389, 390, 389, 390, 390, 389)
        val before = listOf(419, 419, 420, 419, 420, 419, 420)
        fun night(day: LocalDate, a: Int) = Sleep(at(day.minusDays(1), 23), at(day.minusDays(1), 23).plusSeconds(a * 60L + 600), a)
        val days = (14 downTo 1).map { k ->
            val day = today.minusDays(k.toLong())
            DayRec(day, steps = 9_000, night = night(day, if (k <= 7) now[7 - k] else before[14 - k]), rest = 58.0, hrv = 40.0)
        } + DayRec(today, steps = 3_000)
        val st = Insights.story(days, today, open = true)!!
        assertEquals(Week7.days(today, true).first(), st.from)
        assertEquals(today.minusDays(1), st.to)
        assertFalse(st.fresh)
        assertEquals("6 h 59 m -> 6 h 30 m as shown: 29, never 30", "Sleep fell 29 min a night: try bed 30 minutes earlier on weeknights.", st.tip)
    }
}
