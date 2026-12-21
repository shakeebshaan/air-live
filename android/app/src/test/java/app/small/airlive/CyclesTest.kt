package app.small.airlive

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/* 4.9 fork N: P3, P4, P6, P10, P13, P14 on made-up stage sequences, heart minutes, steps and SpO2 readings (UTC). */
class CyclesTest {
    private val z: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 11, 20)
    private val min = 60_000L
    private fun at(d: LocalDate, h: Int, m: Int): Long = LocalDateTime.of(d, LocalTime.of(h, m)).toInstant(ZoneOffset.UTC).toEpochMilli()

    /** Stage runs from [t0], one per (stage, minutes): 0 awake, 1 REM, 2 light, 3 deep. */
    private fun plan(t0: Long, vararg p: Pair<Int, Int>): List<StageRun> {
        var t = t0
        return p.map { (s, m) -> StageRun(t, t + m * min, s).also { t += m * min } }
    }

    private val L = 2
    private val D = 3
    private val R = 1
    private val A = 0

    /** A made-up night ending on [d]: in bed 23:00, three rounds (two full), wake-ups at 00:55 and 03:11, the final wake at 05:29. */
    private fun sampleRuns(d: LocalDate, wakeAt: Int = 0): List<StageRun> = plan(
        at(d.minusDays(1), 23, 0),
        A to 10, L to 20, D to 50, L to 20, R to 15,      // round 1: 23:10-00:55 (105 min), full
        A to 6, L to 40, D to 30, L to 30, R to 30,       // round 2: 00:55-03:11 (136), full, a 6-min wake at its start
        A to 8 + wakeAt, L to 60, R to 40,                // round 3: 03:11-04:59 (108), no deep
        L to 30, A to 20,                                 // the tail and the final wake
    )

    // ---------------------------------------------------------------- P3

    @Test fun roundsEndWithRemAndOnlyLightDeepRemRoundsAreFull() {
        val rs = Cycles.rounds(sampleRuns(day))
        assertEquals(3, rs.size)
        assertEquals(listOf(true, true, false), rs.map { it.full })
        // the first round starts at the first sleep stage, not at bedtime
        assertEquals(at(day.minusDays(1), 23, 10), rs[0].fromMs)
        assertEquals(105, rs[0].minutes)
        assertEquals(listOf(40, 50, 15, 0), rs[0].let { listOf(it.light, it.deep, it.rem, it.awake) })
        assertEquals(136, rs[1].minutes)
        assertEquals(6, rs[1].awake)
        assertEquals(rs[0].toMs, rs[1].fromMs)
        // the light sleep after the last REM is not a round
        assertEquals(at(day, 4, 59), rs[2].toMs)
        assertEquals(108, rs[2].minutes)
    }

    @Test fun remSpellsLessThanTenMinutesApartAreOne() {
        val t0 = at(day, 1, 0)
        val near = Cycles.rounds(plan(t0, L to 30, D to 20, R to 10, L to 9, R to 10, L to 30))
        assertEquals(1, near.size)
        assertEquals(79, near[0].minutes)
        val far = Cycles.rounds(plan(t0, L to 30, D to 20, R to 10, L to 10, R to 10, L to 30))
        assertEquals(2, far.size)
        assertTrue(far[0].full)
        assertFalse(far[1].full) // light and REM only
    }

    @Test fun noStagesOrNoRemGiveNoRounds() {
        assertTrue(Cycles.rounds(emptyList()).isEmpty())
        assertTrue(Cycles.rounds(plan(at(day, 1, 0), A to 30)).isEmpty())
        assertTrue(Cycles.rounds(plan(at(day, 1, 0), L to 60, D to 40, L to 30)).isEmpty())
    }

    private fun nightOf(d: LocalDate, runs: List<StageRun>): NightRead {
        val rs = runs.sortedBy { it.fromMs }
        return NightRead(d, rs.first().fromMs, rs.last().toMs, rs, Cycles.rounds(rs), Cycles.wakeUps(rs))
    }

    @Test fun usualCycleIsTheMedianOfFullRoundsFromFiveNights() {
        val four = (0 until 4).map { nightOf(day.minusDays(it.toLong()), sampleRuns(day.minusDays(it.toLong()))) }
        assertNull(Cycles.usualCycle(four, day))
        assertEquals(4, Cycles.cycleNights(four, day))
        val five = (0 until 5).map { nightOf(day.minusDays(it.toLong()), sampleRuns(day.minusDays(it.toLong()))) }
        val u = Cycles.usualCycle(five, day)!!
        assertEquals(5, u.nights)
        assertEquals(10, u.items) // two full rounds a night
        assertEquals(121, u.value) // the middle of five 105s and five 136s: 120.5
        // a tagged night is left out and counted
        val tagged = Cycles.usualCycle(five, day, setOf(day))
        assertNull(tagged)
        val six = (0 until 6).map { nightOf(day.minusDays(it.toLong()), sampleRuns(day.minusDays(it.toLong()))) }
        assertEquals(1, Cycles.usualCycle(six, day, setOf(day))!!.skipped)
    }

    // ---------------------------------------------------------------- P4

    @Test fun wakeUpsOfFiveMinutesOrMoreInsideTheNight() {
        val ws = Cycles.wakeUps(sampleRuns(day))
        // the 10 min before the first sleep and the final 20 min are left out; the 6 and the 8 count
        assertEquals(listOf(6, 8), ws.map { it.minutes })
        assertEquals(at(day, 0, 55), ws[0].fromMs)
        // 4 minutes is too short; 5 counts
        val t0 = at(day, 1, 0)
        assertTrue(Cycles.wakeUps(plan(t0, L to 30, A to 4, L to 30)).isEmpty())
        assertEquals(1, Cycles.wakeUps(plan(t0, L to 30, A to 5, L to 30)).size)
    }

    @Test fun awakeRunsLessThanAMinuteApartAreJoined() {
        val t0 = at(day, 2, 0)
        val rs = listOf(
            StageRun(t0, t0 + 30 * min, L), StageRun(t0 + 30 * min, t0 + 33 * min, A), StageRun(t0 + 33 * min, t0 + 33 * min + 30_000L, L),
            StageRun(t0 + 33 * min + 30_000L, t0 + 36 * min + 30_000L, A), StageRun(t0 + 36 * min + 30_000L, t0 + 80 * min, L),
        )
        val ws = Cycles.wakeUps(rs)
        assertEquals(1, ws.size)
        assertEquals(t0 + 30 * min, ws[0].fromMs)
        assertEquals(7, ws[0].minutes) // 6.5 min rounds to 7
    }

    @Test fun wakeClockCountsTwentyMinuteSlotsAcrossMidnightFromSevenNights() {
        // nights whose second wake-up starts at 03:25..03:39 on 9 of 30 nights (slot 03:20-03:40, named by its middle 03:30)
        fun n(k: Int): NightRead {
            val d = day.minusDays(k.toLong())
            val shift = if (k < 9) 4 + (k % 3) * 4 else 40 + k // 03:25, 03:29, 03:33 on 9 nights; later otherwise
            return nightOf(d, sampleRuns(d)).let { base ->
                val w2 = at(d, 3, 21) + shift * min
                base.copy(wakes = listOf(base.wakes[0], WakeUp(w2, w2 + 8 * min)))
            }
        }
        val six = (0 until 6).map(::n)
        assertNull(Cycles.wakeClock(six, day, z))
        val all = (0 until 30).map(::n)
        val c = Cycles.wakeClock(all, day, z)!!
        assertEquals(30, c.of)
        assertEquals(72, c.counts.size)
        // every night woke at 00:55 (slot 00:40-01:00): the busiest slot, counted once a night
        assertEquals(30, c.counts[2])
        assertEquals(30, c.busiest!!.nights)
        assertEquals("Awake around 00:50 on 30 of 30 nights", Cycles.slotLine(c.busiest!!))
        assertEquals(9, c.counts[10])
        // a slot across midnight: 23:50 is slot 71
        assertEquals(71, Cycles.slotOf(at(day, 23, 50), z))
        assertEquals(0, Cycles.slotOf(at(day, 0, 5), z))
        // under 3 nights in every slot: no busiest
        val sparse = (0 until 8).map { k ->
            val d = day.minusDays(k.toLong())
            val w = at(d, 2, 0) + k * 25 * min
            NightRead(d, at(d, 0, 0), at(d, 7, 0), plan(at(d, 0, 0), L to 420), wakes = listOf(WakeUp(w, w + 6 * min)))
        }
        assertNull(Cycles.wakeClock(sparse, day, z)!!.busiest)
    }

    @Test fun slotMiddleWrapsPastMidnight() {
        assertEquals(23 * 60 + 50, WakeSlot(23 * 60 + 40, 3, 7).middle)
        assertEquals("Awake around 03:30 on 9 of 30 nights", Cycles.slotLine(WakeSlot(3 * 60 + 20, 9, 30)))
    }

    // ---------------------------------------------------------------- P6

    @Test fun windDownTakesTheLastMinuteMoreThanTenAbove() {
        // 90 minutes falling from 80 to 63; the night's average 55: the last minute over 65 is minute 69 (66 bpm), whose end
        // is 20 min before sleep
        val hr = (0 until 90).map { if (it < 70) 80 - it * 15 / 70 else 63 }
        val w = Cycles.windDown(hr, 55.0)
        assertEquals(90, w.covered)
        assertEquals(20, w.within)
        assertFalse(w.already)
        assertEquals("Your heart came within 10 beats of its average asleep (55 bpm) 20 min before sleep.", Cycles.windLine(w)!!.replace('\u00A0', ' '))
        // already within 10 the whole time
        val calm = Cycles.windDown(List(90) { 60 }, 55.0)
        assertTrue(calm.already)
        assertEquals(90, calm.within)
        // too few readings: no answer
        val thin = Cycles.windDown(List(90) { if (it % 2 == 0) 70 else 0 }, 55.0)
        assertEquals(45, thin.covered)
        assertNull(thin.within)
        assertNull(Cycles.windLine(thin))
        // the very last minute still high: within only as sleep began
        val late = Cycles.windDown(List(90) { 75 }, 55.0)
        assertEquals(0, late.within)
    }

    // ---------------------------------------------------------------- P13

    @Test fun fastHeartIsMinutesAsleepMoreThanTwentyOverTheMiddle() {
        val n = 200
        val hr = IntArray(n) { 55 }
        val asleep = BooleanArray(n) { it in 10 until 190 }
        // a stretch 100..104 at 80 with a 2-minute gap joined to 107..108; one at 150 alone; a high minute awake (5) not counted
        for (i in 100..104) hr[i] = 80
        for (i in 107..108) hr[i] = 78
        hr[150] = 90
        hr[5] = 120
        hr[120] = 75 // exactly 20 above: not more than 20
        val f = Cycles.fastHeart(0L, hr, asleep)!!
        assertEquals(55, f.middle)
        assertEquals(75, f.limit)
        assertEquals(8, f.minutes)
        assertEquals(2, f.stretches.size)
        assertEquals(100 * min, f.stretches[0].fromMs)
        assertEquals(109 * min, f.stretches[0].toMs)
        assertEquals(80, f.stretches[0].peak)
        assertEquals(1, f.stretches[1].minutes)
        // under an hour of readings asleep: nothing
        assertNull(Cycles.fastHeart(0L, IntArray(80) { 55 }, BooleanArray(80) { it < 59 }))
    }

    @Test fun asleepMeansASleepStageOrTheWholeNightWithoutStages() {
        val t0 = at(day, 1, 0)
        val rs = plan(t0, L to 30, A to 10, D to 30)
        assertTrue(Cycles.asleepAt(t0 + 5 * min, rs, t0, t0 + 70 * min))
        assertFalse(Cycles.asleepAt(t0 + 32 * min, rs, t0, t0 + 70 * min))
        assertTrue(Cycles.asleepAt(t0 + 32 * min, emptyList(), t0, t0 + 70 * min))
        assertFalse(Cycles.asleepAt(t0 + 80 * min, emptyList(), t0, t0 + 70 * min))
    }

    // ---------------------------------------------------------------- P14

    @Test fun wakingRiseUsesStillMinutesOnly() {
        val n = 120
        val w = 60
        val hr = IntArray(n) { if (it < w) 52 else 60 }
        val steps = IntArray(n)
        val asleep = BooleanArray(n) { it < w }
        // after waking: a peak of 78 at minutes 72..76, but 74 has steps (left out); the walk from 105 is past the 45 minutes
        for (i in 72..76) hr[i] = 78
        steps[74] = 30
        for (i in 105 until 120) { hr[i] = 110; steps[i] = 90 }
        val r = Cycles.wakingRise(hr, steps, asleep, w)!!
        assertEquals(52, r.asleepAvg)
        assertEquals(78, r.peak)
        assertEquals(26, r.rise)
        assertEquals(12, r.toPeak)
        assertEquals(30, r.stillAsleep)
        assertEquals(44, r.stillAfter) // 45 minutes minus the one with steps
        assertTrue(Cycles.wakingLine(r).startsWith("+26 bpm: from 52 bpm"))
        // fewer than 20 still minutes after waking: no number
        val busy = IntArray(n) { if (it in w + 10 until w + 45) 80 else 0 }
        assertNull(Cycles.wakingRise(hr, busy, asleep, w))
        // no readings before waking
        assertNull(Cycles.wakingRise(IntArray(n) { if (it < w) 0 else 60 }, IntArray(n), asleep, w))
    }

    // ---------------------------------------------------------------- P10

    @Test fun oxygenSpreadNeedsMoreThanTenReadingsAndCountsDipRuns() {
        val t0 = at(day, 1, 0)
        val ten = (0 until 10).map { t0 + it * 10 * min to 95.0 }
        val few = Cycles.spo2(ten)
        assertFalse(few.shown)
        assertEquals(10, few.count)
        assertNull(few.low)
        val v = listOf(96.0, 95.0, 89.0, 88.0, 94.0, 97.0, 87.0, 95.0, 96.0, 98.0, 93.0, 94.0)
        val o = Cycles.spo2(v.mapIndexed { i, x -> t0 + i * 10 * min to x }.reversed())
        assertTrue(o.shown)
        assertEquals(12, o.count)
        assertEquals(87.0, o.low!!, 1e-9)
        assertEquals(98.0, o.high!!, 1e-9)
        val sorted = v.sorted()
        assertEquals(Stats.pctl(sorted, 0.1), o.p10!!, 1e-9)
        assertEquals(Stats.pctl(sorted, 0.9), o.p90!!, 1e-9)
        assertEquals(2, o.dips.size)
        assertEquals(88.0, o.dips[0].low, 1e-9)
        assertEquals(2, o.dips[0].readings)
        assertEquals(t0 + 20 * min, o.dips[0].fromMs)
        assertEquals(t0 + 30 * min, o.dips[0].toMs)
        assertEquals(87.0, o.dips[1].low, 1e-9)
    }

    // ---------------------------------------------------------------- beside the night

    @Test fun contextFindsALateMealAndDrinks() {
        val start = at(day, 23, 0)
        val c = Cycles.context(start, lastBites = listOf(at(day, 19, 0), at(day, 21, 30)), mealTaps = listOf(at(day, 20, 30)), alcohol = listOf(at(day, 14, 0), at(day, 16, 0), at(day, 22, 0)))
        assertEquals(at(day, 21, 30), c.lateMeal)
        assertTrue(c.lateMealIsBite)
        assertEquals(2, c.alcohol) // 14:00 is more than 8 h before
        val tap = Cycles.context(start, emptyList(), listOf(at(day, 20, 30)), emptyList())
        assertEquals(at(day, 20, 30), tap.lateMeal)
        assertFalse(tap.lateMealIsBite)
        assertNull(Cycles.context(start, listOf(at(day, 19, 59)), emptyList(), emptyList()).lateMeal)
    }

    @Test fun bedroomTakesTheBrightestAndLoudestAroundAStretch() {
        val t = at(day, 3, 0)
        val log = listOf(BedLog(t - 10 * min, 9f, 60f), BedLog(t - 4 * min, 2f, 41f), BedLog(t + 2 * min, 0.5f, 45f), BedLog(t + 20 * min, 30f, 70f))
        val (lux, db) = Cycles.bedroom(log, t, t + 6 * min)
        assertEquals(2f, lux!!, 1e-6f)
        assertEquals(45f, db!!, 1e-6f)
        assertEquals(null to null, Cycles.bedroom(emptyList(), t, t + min))
    }

    // ---------------------------------------------------------------- the night's minutes and one whole night

    @Test fun stitchJoinsTwoLocalDaysAcrossMidnight() {
        val d0 = day.minusDays(1)
        val m0 = Minutes(d0, IntArray(1440) { if (it >= 1430) 61 else 0 }, IntArray(1440))
        val m1 = Minutes(day, IntArray(1440) { if (it < 10) 52 else 0 }, IntArray(1440) { if (it == 3) 7 else 0 })
        val from = at(d0, 23, 50)
        val (hr, st) = Cycles.stitch(from, 20, z) { if (it == d0) m0 else if (it == day) m1 else null }
        assertEquals(61, hr[0])
        assertEquals(61, hr[9])
        assertEquals(52, hr[10])
        assertEquals(7, st[13])
        // a missing day reads as no reading
        val (h2, _) = Cycles.stitch(from, 20, z) { if (it == d0) m0 else null }
        assertEquals(0, h2[15])
    }

    @Test fun readPutsTheWholeNightTogether() {
        val runs = sampleRuns(day)
        val start = runs.first().fromMs
        val end = runs.last().toMs
        val from = start - Cycles.WIND_MIN * min
        val n = ((end - from) / min).toInt() + Cycles.AFTER_MIN + 1
        val hr = IntArray(n)
        val steps = IntArray(n)
        val s0 = Cycles.WIND_MIN
        val e0 = ((end - from) / min).toInt()
        for (k in 0 until n) hr[k] = when {
            k < s0 -> if (k < 60) 78 else 62          // winding down: within 10 of 54 from 30 min before
            k < e0 -> 54
            else -> 66
        }
        for (k in s0 + 200 until s0 + 206) hr[k] = 85 // a fast stretch asleep
        for (k in e0 + 30 until n) steps[k] = 40
        val spo = (0 until 30).map { start + it * 13 * min to if (it == 12) 88.0 else 95.0 }
        val bed = listOf(BedLog(start + 130 * min, 0.4f, 38f))
        val r = Cycles.read(day, start, end, runs, from, hr, steps, spo, NightContext(alcohol = 1), bed)
        assertEquals(3, r.rounds.size)
        assertEquals(2, r.rounds.count { it.full })
        assertEquals(2, r.wakes.size)
        assertTrue(r.bedroom)
        assertEquals(30, r.windDown!!.within)
        assertNotNull(r.fast)
        assertEquals(6, r.fast!!.minutes)
        assertEquals(1, r.fast!!.stretches.size)
        assertEquals(30, r.spo2!!.count)
        assertEquals(1, r.spo2!!.dips.size)
        // the waking rise from the end of the last sleep stage (05:29, not the session's 05:49): 66 from 05:49 against 54 asleep
        assertEquals(12, r.waking!!.rise)
        assertEquals(20, r.waking!!.toPeak)
        assertEquals(30, r.waking!!.stillAsleep)
        assertEquals(1, r.context.alcohol)
        assertTrue(r.staged)
        // without SpO2 read: null, not "no readings"
        assertNull(Cycles.read(day, start, end, runs, from, hr, steps, null, NightContext(), emptyList()).spo2)
    }

    @Test fun nightOfADayFallsBackToTheDayBefore() {
        val a = NightRead(day, 0L, 1L)
        val b = NightRead(day.minusDays(2), 0L, 1L)
        val u = CyclesUi(true, listOf(a, b), 5L)
        assertEquals(a, u.night(day))
        assertEquals(a, u.night(day.plusDays(1)))
        assertNull(u.night(day.minusDays(4)))
    }

    @Test fun usualsComeFromFiveEarlierNightsWithAResult() {
        val ns = (1..6).map { k ->
            NightRead(day.minusDays(k.toLong()), 0L, 1L,
                windDown = WindSlope(emptyList(), 55, 10 * k, false, 90),
                fast = FastHeart(55, if (k % 2 == 0) 0 else k, emptyList(), 300),
                waking = WakingRise(54, 54 + 10 + k, 10 + k, 5, 40, 30))
        }
        assertNull(Cycles.usualWind(ns.take(4), day))
        assertEquals(35, Cycles.usualWind(ns, day)!!.value) // 10..60: middle of 30 and 40
        val (any, u) = Cycles.usualFast(ns, day)!!
        assertEquals(3, any)
        assertEquals(1, u.value) // 1, 0, 3, 0, 5, 0 -> 0.5 rounds to 1
        assertEquals(14, Cycles.usualWaking(ns, day)!!.value) // 11..16: 13.5 rounds to 14
        // a tagged night is left out and counted
        assertEquals(1, Cycles.usualWind(ns, day, setOf(day.minusDays(1)))!!.skipped)
    }

    @Test fun trustListsAreComplete() {
        val ids = CyclesText.NUMS.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        for (n in CyclesText.NUMS) {
            assertTrue(n.id, n.not.endsWith(".") && n.weak.endsWith("."))
            assertNotNull(Explain.num(InfoText(n.whats.first() + " and the rest.", "", "")))
        }
        assertTrue(CyclesText.PRIVACY.isNotEmpty())
    }
}
