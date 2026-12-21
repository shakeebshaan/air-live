package app.small.airlive

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * 5.2 row 14 (B11, V10 part 2): today's minute counts and the fat-loss day follow the day's end. The counts that think in
 * clock minutes (Catch up's curves, the day games, the fat-loss day, today's stress, heartbeats, time worn, strain, the race
 * and the forecast) read the day you lived counted from its date's midnight (DayClock.padded: a minute index still reads as
 * its clock time, the minutes before the day's end are the day before's, the day runs on past 24:00 to its end). The
 * surfaces' hour cells, the share card's hour marks and the S4 spikes read the merged heart day from the day's end. Each seam
 * at midnight (exactly as before) and at 04:00, in a fixed zone. Made-up numbers only.
 */
class V10DayCountsTest {
    @After fun midnightAgain() { DayClock.endMin = 0 }

    private val utc: ZoneId = ZoneOffset.UTC
    private val d: LocalDate = LocalDate.of(2026, 3, 10) // a Tuesday
    private val z = Zones(35, 58)
    private fun ms(date: LocalDate, h: Int, m: Int = 0): Long = date.atTime(h, m).atZone(utc).toInstant().toEpochMilli()
    private fun inst(date: LocalDate, h: Int, m: Int = 0): Instant = Instant.ofEpochMilli(ms(date, h, m))

    /** A calendar day's minutes: [hr] and [st] per minute of the day (0 = none). */
    private fun cal(date: LocalDate, hr: (Int) -> Int = { 0 }, st: (Int) -> Int = { 0 }) =
        Minutes(date, IntArray(1440) { hr(it) }, IntArray(1440) { st(it) })

    // ------------------------------------------------------------ DayClock's helpers

    @Test fun paddedCountsTheLivedDayFromItsDatesMidnight() {
        // calendar d: 60 bpm all day; calendar d + 1: 90 bpm all day
        val days = mapOf(d to cal(d, { 60 }, { 1 }), d.plusDays(1) to cal(d.plusDays(1), { 90 }, { 2 }))
        val p = DayClock.padded(d, utc, { days[it] }, 240)!!
        assertEquals(1680, p.size) // 00:00 on d to 04:00 on d + 1
        assertEquals(1680, DayClock.paddedMinutes(d, utc, 240))
        assertEquals(0, p.hr[0]); assertEquals(0, p.hr[239]) // 00:00 to 04:00 on d: the day before's
        assertEquals(60, p.hr[240]); assertEquals(60, p.hr[1439]) // 04:00 to 24:00
        assertEquals(90, p.hr[1440]); assertEquals(90, p.hr[1679]) // 00:00 to 04:00 on d + 1, still this day
        assertEquals(1200 * 1 + 240 * 2, p.steps.sum())
        // midnight: the stored day itself
        assertTrue(DayClock.padded(d, utc, { days[it] }, 0) === days[d])
        assertEquals(1440, DayClock.paddedMinutes(d, utc, 0))
        assertEquals(setOf(d), DayClock.paddedAll(listOf(d), utc, { days[it] }, 240).keys)
    }

    @Test fun padIntsMovesAnArrayFromTheDaysEnd() {
        val lived = IntArray(1440) { if (it == 0) 77 else 0 }
        val p = DayClock.padInts(lived, d, utc, 240, -1)
        assertEquals(1680, p.size); assertEquals(-1, p[0]); assertEquals(77, p[240])
        assertTrue(DayClock.padInts(lived, d, utc, 0) === lived)
    }

    @Test fun clockHelpers() {
        assertEquals(240, DayClock.clockMin(0, 240)); assertEquals(0, DayClock.clockMin(1200, 240)); assertEquals(239, DayClock.clockMin(1439, 240))
        assertEquals(0, DayClock.livedHour(4, 240)); assertEquals(20, DayClock.livedHour(0, 240)); assertEquals(7, DayClock.livedHour(7, 0))
        // a meal set at 01:00 on the day you lived d falls after midnight; 13:00 stays on d
        assertEquals(ms(d.plusDays(1), 1), DayClock.clockOn(d, 60, utc, 240))
        assertEquals(ms(d, 13), DayClock.clockOn(d, 780, utc, 240))
        assertEquals(ms(d, 1), DayClock.clockOn(d, 60, utc, 0))
        assertEquals("midnight to midnight", DayClock.spanWords(0))
        assertEquals("04:00 to 04:00", DayClock.spanWords(240))
    }

    // ------------------------------------------------------------ the fat-loss day (Burn.kt)

    private fun burnIn(now: Long, mins: Map<LocalDate, Minutes>, end: Int, runs: List<CircuitRun> = emptyList(), meals: MealCfg = MealCfg(),
                       fasts: List<FastMark> = emptyList(), food: List<Pair<Long, Int>> = emptyList(), weighs: List<Pair<Long, Double>> = emptyList(),
                       workouts: List<Workout> = emptyList(), phone: (LocalDate) -> IntArray? = { null }) = BurnIn(
        now, utc, mins, emptyList(), runs, emptyList(), emptyList(), meals, fasts, food, weighs, null, Plan.DEFAULT, StillCfg(), BurnBand(), 35,
        phoneMinutes = phone, workouts = workouts, end = end,
    )

    @Test fun theFatLossDayAt0230IsStillTheEveningBefore() {
        val at = ms(d.plusDays(1), 2, 30)
        assertEquals(d, burnIn(at, emptyMap(), 240).today)
        assertEquals(d.plusDays(1), burnIn(at, emptyMap(), 0).today)
        // a food log at 01:00 belongs to the evening's day with 04:00 set
        val i = burnIn(at, emptyMap(), 240, food = listOf(ms(d.plusDays(1), 1) to 500))
        assertEquals(d, i.dateOf(ms(d.plusDays(1), 1)))
        assertEquals(500.0, BurnMath.food(i).today.eaten!!, 1e-9)
        // with midnight it is d + 1's: today's and nothing on d
        val mid = BurnMath.food(burnIn(at, emptyMap(), 0, food = listOf(ms(d.plusDays(1), 1) to 500)))
        assertEquals(d.plusDays(1), mid.today.date)
        assertNull(mid.days.last().eaten)
    }

    @Test fun burnMinutesCountTheHoursAfterMidnightOnTheirDay() {
        // 30 minutes in the fat-burn band at 01:00 on d + 1: with 04:00 set they are d's (and still read at 01:00)
        val v = (BurnBand().lo(35) + BurnBand().hi(35)) / 2
        val days = mapOf(d to cal(d), d.plusDays(1) to cal(d.plusDays(1), { if (it in 60 until 90) v else 0 }))
        val lived = DayClock.paddedAll(listOf(d, d.plusDays(1)), utc, { days[it] }, 240)
        assertEquals(30, BurnMath.compute(burnIn(ms(d.plusDays(1), 2, 30), lived, 240)).burnToday)
        // the minute index still reads as its clock time: minute 1,500 = 01:00 after midnight
        assertEquals(v, lived.getValue(d).hr[1500])
        // with midnight the same minutes are d + 1's
        assertEquals(30, BurnMath.compute(burnIn(ms(d.plusDays(1), 2, 30), days, 0)).burnToday)
        assertEquals(0, BurnMath.compute(burnIn(ms(d, 23), days, 0)).burnToday)
    }

    @Test fun tilesLightClockHoursOfTheLivedDay() {
        val days = mapOf(d to cal(d, st = { if (it / 60 == 10) 5 else 0 }), d.plusDays(1) to cal(d.plusDays(1)))
        val lived = DayClock.padded(d, utc, { days[it] }, 240)!!
        val h = BurnMath.hourSteps(lived, null)
        assertEquals(24, h.size)
        assertEquals(300, h[10]) // 10:00 to 11:00 by the clock
        // a circuit at 01:30 on d + 1 lights no tile of d + 1 with 04:00 set (it is d's, at 01:00)
        val run = CircuitRun(ms(d.plusDays(1), 1, 30), ms(d.plusDays(1), 1, 40), listOf("Squat"), listOf(10), listOf(10), null, null, null)
        assertTrue(BurnMath.litOn(IntArray(24), listOf(run), d, 0, 24, utc, 240).first { it.hour == 1 }.circuit)
        assertFalse(BurnMath.litOn(IntArray(24), listOf(run), d.plusDays(1), 0, 24, utc, 240).any { it.circuit })
        assertTrue(BurnMath.litOn(IntArray(24), listOf(run), d.plusDays(1), 0, 24, utc, 0).first { it.hour == 1 }.circuit)
    }

    @Test fun aMealTimeBeforeTheDaysEndIsThatNights() {
        val cfg = MealCfg(on = true, times = listOf(60))
        val late = BurnMath.meals(emptyList(), cfg, d, d, ms(d.plusDays(1), 3), utc, 240)
        assertEquals(listOf(ms(d.plusDays(1), 1) to false), late)
        assertEquals(listOf(ms(d, 1) to false), BurnMath.meals(emptyList(), cfg, d, d, ms(d.plusDays(1), 3), utc, 0))
    }

    @Test fun anEatingWindowClosedAfterMidnightStaysOnItsDay() {
        // eat from 18:00 on d, close at 01:00 on d + 1, asked at 02:00
        val marks = listOf(FastMark(ms(d, 18), true), FastMark(ms(d.plusDays(1), 1), false))
        val f = BurnMath.fasting(marks, ms(d.plusDays(1), 2), utc, 240)
        assertEquals(ms(d, 18) to ms(d.plusDays(1), 1), f.windowToday)
        assertEquals(ms(d, 18) to null, BurnMath.fasting(marks, ms(d, 20), utc, 0).windowToday)
    }

    @Test fun neatCountsAWorkoutAcrossMidnightOnItsDay() {
        // walking minutes 00:30 to 01:30 on d + 1 (outside any workout): d's with 04:00 set
        val days = mapOf(d to cal(d), d.plusDays(1) to cal(d.plusDays(1), st = { if (it in 30 until 90) 100 else 0 }))
        val lived = DayClock.padded(d, utc, { days[it] }, 240)
        assertEquals(60, BurnMath.neat(d, lived, emptyList(), emptyList(), null, utc, 240)!!.minutes)
        // the same with a workout over them: none count
        val w = Workout("walk", null, inst(d.plusDays(1), 0, 30), inst(d.plusDays(1), 1, 30))
        assertEquals(0, BurnMath.neat(d, lived, listOf(w), emptyList(), null, utc, 240)!!.minutes)
    }

    @Test fun aWeighInAfterMidnightIsTheEveningsDay() {
        val w = BurnMath.weighsFrom(null, emptyList(), listOf(ms(d.plusDays(1), 1) to 80.0), emptySet(), utc, 240)
        assertEquals(d, w.single().date)
        assertEquals(d.plusDays(1), BurnMath.weighsFrom(null, emptyList(), listOf(ms(d.plusDays(1), 1) to 80.0), emptySet(), utc, 0).single().date)
    }

    @Test fun phoneMinutesOfTheLivedDay() {
        // phone readings every 5 minutes from 03:00 to 05:00 on d + 1
        val samples = (0..24).map { CounterSample(ms(d.plusDays(1), 3) + it * 300_000L, (it * 50).toLong()) }
        val p = PhoneMinutes.lived(samples, d, utc, 240)!!
        assertEquals(1680, p.size)
        assertEquals(-1, p[100]) // before the day's start: the day before's
        assertEquals(10, p[1440 + 180]) // 03:00 on d + 1 = minute 1,620 from d's midnight
        val mid = PhoneMinutes.lived(samples, d.plusDays(1), utc, 0)!!
        assertArrayEquals(PhoneMinutes.of(samples, d.plusDays(1), utc), mid)
    }

    // ------------------------------------------------------------ today's minute counts (Insights)

    private fun insDays(n: Int, end: LocalDate) = (n - 1 downTo 0).map { k ->
        val dd = end.minusDays(k.toLong())
        DayRec(dd, steps = 8000, rest = 60.0)
    }

    @Test fun stressHeartbeatsAndWearCountUpToTheDaysEnd() {
        // calendar d + 1 has 100 bpm still minutes from 00:00 to 02:00; asked at 02:30 with 04:00 set they are d's
        val mins = mapOf(
            d to cal(d, { if (it >= 240) 62 else 0 }),
            d.plusDays(1) to cal(d.plusDays(1), { if (it < 120) 100 else 0 }),
        )
        val now = inst(d.plusDays(1), 2, 30)
        val i = InsIn(insDays(20, d), mins, now, utc, z, end = 240)
        assertEquals(d, i.today)
        val ins = Insights.compute(i)
        assertEquals(120, ins.stressToday) // 00:00 to 02:00 after midnight, 38+ over resting, nothing moving
        assertEquals(1200L * 62 + 120 * 100, ins.beatsToday) // 04:00 to 24:00 at 62, 00:00 to 02:00 at 100
        val wear = ins.wear.last()
        assertEquals(d, wear.date)
        assertEquals(1200 + 120, wear.minutes)
        assertEquals(1590 - 240, wear.size) // 04:00 to 02:30: the day so far
        assertTrue(wear.gaps.none { it.first < 240 }) // no false gap from 00:00 to 04:00
        // with midnight: the calendar day, so far
        val mid = Insights.compute(InsIn(insDays(20, d.plusDays(1)), mins, now, utc, z, end = 0))
        assertEquals(d.plusDays(1), mid.today)
        assertEquals(120, mid.stressToday)
        assertEquals(120, mid.wear.last().minutes)
    }

    @Test fun theStressChartStartsAtTheDaysEndHour() {
        val i = InsIn(insDays(20, d), mapOf(d to cal(d, { 100 })), inst(d, 12), utc, z, end = 240)
        assertEquals(24, Insights.compute(i).stressFrom)
        assertEquals(0, Insights.compute(InsIn(insDays(20, d), mapOf(d to cal(d, { 100 })), inst(d, 12), utc, z, end = 0)).stressFrom)
    }

    @Test fun theForecastAndTheRaceRunToTheDaysEnd() {
        // 28 days of 300 steps an hour, every hour, then today
        val mins = (0..28L).associate { k -> val dd = d.minusDays(k); dd to cal(dd, st = { 5 }) }
        val f = Insights.forecast(DayClock.paddedAll(mins.keys.sorted(), utc, { mins[it] }, 240), d, 2400, 720, 10_000, fromH = 4)!!
        assertEquals(4, f.fromH)
        assertEquals(28, f.proj.size) // the date's midnight to 04:00 after it
        assertEquals(24, Insights.forecast(mins, d, 2400, 720, 10_000)!!.proj.size)
        val r = Insights.race(DayClock.paddedAll(mins.keys.sorted(), utc, { mins[it] }, 240), d, 720, 24)!!
        assertEquals(24, r.from)
        assertEquals(0, r.yesterday[23]) // 00:00 to 04:00 belongs to the day before
        assertTrue(r.yesterday.size == 168) // 28 hours of 10 minutes
        // the pace board's "goal by" reads the 28 hours
        val fc = Forecast(2400, 9000, 8000, 0, List(13) { 0 }, List(28) { h -> if (h < 4) 0 else (h - 3) * 300 }, 20, 4)
        val by = RlPace.goalBy(fc, 8000)!!
        assertEquals(25, by) // 01:00 after midnight (hour 25 from the date's midnight)
        // 24 hours (midnight): as before, the end of hour 20 (21:00)
        assertEquals(21, RlPace.goalBy(Forecast(2400, 9000, 8000, 0, List(13) { 0 }, List(24) { h -> h * 300 }, 20), 8000))
    }

    // ------------------------------------------------------------ the day games

    @Test fun theBoardsHoursRunPastMidnightToTheDaysEnd() {
        // wake 07:00, bed 01:00 (1,500): held to 24 with midnight, to 25 with 04:00 (28 hours from the date's midnight)
        assertEquals((7 until 24).toList(), DayGamesMath.slots(420, 1500))
        assertEquals((7 until 25).toList(), DayGamesMath.slots(420, 1500, 28))
        assertTrue(DayGamesMath.readToday(inst(d.plusDays(1), 2), d, utc, 240))
        assertFalse(DayGamesMath.readToday(inst(d.plusDays(1), 2), d, utc, 0))
    }

    // ------------------------------------------------------------ Catch up's curves

    @Test fun theUsualCurveRunsToTheDaysEnd() {
        val cums = (1..8L).associate { k -> val dd = d.minusWeeks(k); dd to Usual8.cum(IntArray(1680) { if (it >= 240) 1 else 0 }) }
        val c = Usual8.curve(cums, d, minutes = 1680)!!
        assertEquals(1680, c.endMinute)
        assertEquals(1440.0, c.med.last(), 1e-9)
        assertEquals(0.0, Usual8.by(cums.values.first(), 240).toDouble(), 1e-9)
    }

    // ------------------------------------------------------------ the surfaces' hour cells, the share card, S4 spikes

    private fun heart(date: LocalDate, end: Int, bpm: (Int) -> Int): HeartDay {
        val n = DayClock.minutesIn(date, utc, end)
        val b = IntArray(n) { bpm(it) }
        return HeartDay(date, DayClock.startMs(date, utc, end), b, b.copyOf(), b.copyOf(), ByteArray(n), null, n, emptyList())
    }

    @Test fun theDayClocksCellsStayClockHours() {
        // the lived day's first hour (04:00 to 05:00 with 04:00 set) at 180 bpm: the dial's 04 cell
        val hd = heart(d, 240) { if (it < 60) 180 else 0 }
        val cells = LiveSnap.hourZones(hd, z, 240)
        assertEquals(z.zoneOf(180), cells[4])
        assertEquals(-1, cells[0])
        val mid = LiveSnap.hourZones(heart(d, 0) { if (it < 60) 180 else 0 }, z, 0)
        assertEquals(z.zoneOf(180), mid[0])
    }

    @Test fun theShareCardsHourMarksStartAtTheDaysEnd() {
        val line = Posters.line(heart(d, 240) { 70 }, z, 240)!!
        assertEquals(listOf("04:00", "10:00", "16:00", "22:00", "04:00"), line.ticks.map { it.second })
        assertEquals(listOf("00:00", "06:00", "12:00", "18:00", "24:00"), Posters.line(heart(d, 0) { 70 }, z, 0)!!.ticks.map { it.second })
    }

    @Test fun aKeptSpikeBeforeTheDaysEndStaysTheDayBefores() {
        // a spike at 02:00 on d + 1 kept from the scan of d (04:00 set); today d + 1 starts at 04:00, so the new scan keeps it
        val old = Spike(ms(d.plusDays(1), 2), 70, 120, 'M')
        val kept = Spikes.merge(listOf(old), emptyList(), d.plusDays(1), utc, 240)
        assertTrue(old in kept)
        // with midnight it was today's and, not found again and never tapped, it goes
        assertFalse(old in Spikes.merge(listOf(old), emptyList(), d.plusDays(1), utc, 0))
    }
}
