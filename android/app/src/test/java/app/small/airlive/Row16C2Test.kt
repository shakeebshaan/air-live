package app.small.airlive

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Air Live 5.2 row 16, fork C2 (day maths): critic round-2 findings C-40, C-41, C-42, C-43, C-50 (f) and the plateau check
 * read from the smoothed trend (critic-loop/STATE.md). Made-up days only.
 */
class Row16C2Test {
    private val utc: ZoneId = ZoneOffset.UTC
    private val london: ZoneId = ZoneId.of("Europe/London")
    /** Clocks go forward at 01:00 GMT (a 23 h day) and back at 02:00 BST (a 25 h day) in 2026. */
    private val spring: LocalDate = LocalDate.of(2026, 3, 29)
    private val autumn: LocalDate = LocalDate.of(2026, 10, 25)
    private val hourMs = 3_600_000L

    private fun wall(d: LocalDate, h: Int, m: Int = 0, zone: ZoneId = london): Long = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private fun hourOf(t: Long, zone: ZoneId = london): Int = Instant.ofEpochMilli(t).atZone(zone).hour

    // ---------------------------------------------------------------- C-40 the gauges' battery cost

    /** Readings every 15 minutes for [hours] h from [t0], falling [mA] mA an hour (charge counter), with [on] on. */
    private fun stretch(t0: Long, hours: Int, uah0: Long, mA: Long, on: Set<String>): List<BattMark> =
        (0..hours * 4).map { k -> BattMark(t0 + k * 15 * 60_000L, 80, uah0 - mA * 1000L * k / 4, false, on) }

    @Test fun c40_aStretchWithSeveralGaugesOnIsBilledToNoneOfThem() {
        val all = setOf(GaugesKeys.T9_ON, GaugesKeys.T10_ON, GaugesKeys.T12_ON, GaugesKeys.T14_ON)
        // the critic's case: 4 h with no gauge on at 100 mA, then 4 h with all four on at 300 mA
        val off = stretch(0L, 4, 3_000_000L, 100, emptySet())
        val four = stretch(4 * hourMs + 60_000L, 4, 2_500_000L, 300, all)
        val marks = off + four
        for (k in all) {
            val c = BattMath.cost(marks, k)
            assertEquals("$k is not billed the shared 4 h", 0.0, c.onH, 1e-9)
            assertFalse(c.ready)
            assertTrue(GaugesWords.cost(c).contains("with only this gauge on"))
        }
        // then 2 h with only T9 on at 150 mA: T9 alone gets a cost (50 mA more), the other three still none
        val solo = stretch(9 * hourMs, 2, 1_000_000L, 150, setOf(GaugesKeys.T9_ON))
        val c9 = BattMath.cost(marks + solo, GaugesKeys.T9_ON)
        assertEquals(2.0, c9.onH, 1e-9)
        assertEquals(4.0, c9.offH, 1e-9)
        assertEquals(50.0, c9.extra!!, 1e-6)
        assertTrue(GaugesWords.cost(c9).contains("about 50 mA more"))
        assertEquals(0.0, BattMath.cost(marks + solo, GaugesKeys.T14_ON).onH, 1e-9)
    }

    // ---------------------------------------------------------------- C-41 day sitting blocks cached too early

    @Test fun c41_aDayIsKeptOnlyOnceItsNightIsKnownOr36HoursOn() {
        val d = LocalDate.of(2026, 12, 14)
        val end = d.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli()
        // the first run after midnight, tonight's sleep not synced yet: not kept (worked out again next run)
        assertFalse(DayKindMath.final(d, nextNightKnown = false, zone = utc, now = end + 10 * 60_000L))
        // the night has synced: kept
        assertTrue(DayKindMath.final(d, nextNightKnown = true, zone = utc, now = end + 10 * 60_000L))
        // no night at all (band off): kept once 36 h have passed since the day's end
        assertFalse(DayKindMath.final(d, false, utc, end + 35 * hourMs))
        assertTrue(DayKindMath.final(d, false, utc, end + 36 * hourMs))
    }

    // ---------------------------------------------------------------- C-42 food apps holding copies

    @Test fun c42_twoFoodAppsHoldingCopiesOfTheSameMealsCountOnce() {
        val today = LocalDate.of(2026, 12, 14)
        fun at(d: LocalDate, h: Int) = d.atTime(h, 0).atZone(utc).toInstant()
        val protein = listOf(
            TimedVal(at(today, 8), 30.0, "food.app"), TimedVal(at(today, 13), 42.0, "food.app"), // 72 g in one app
            TimedVal(at(today, 8), 30.0, "band.app"), TimedVal(at(today, 13), 42.0, "band.app"), // the same 72 g copied
            TimedVal(at(today.minusDays(1), 9), 50.0, "food.app"), TimedVal(at(today.minusDays(1), 9), 60.0, "band.app"),
        )
        val water = listOf(TimedVal(at(today, 10), 1.5, "food.app"), TimedVal(at(today, 10), 1.5, "drink.app"))
        val i = FoodMath.intake(water, protein, today, utc)
        val t = i.days.first { it.date == today }
        assertEquals("72 g, not 144 g", 72.0, t.protein!!, 1e-9)
        assertEquals("1.5 L, not 3.0 L", 1.5, t.water!!, 1e-9)
        // two apps with different amounts: the one with the most
        assertEquals(60.0, i.days.first { it.date == today.minusDays(1) }.protein!!, 1e-9)
        // the critic's target: 72 g is no hit against 128 g
        assertEquals(0, FoodMath.week(i, today, 128.0, null).proteinHit)
    }

    // ---------------------------------------------------------------- C-43 training on today's unfinished day

    private val z: Zones = Zones.of(35, 58)!!

    /** A steady training day (the same as TrainingTest's made-up day). */
    private fun day(d: LocalDate): Minutes {
        val hr = IntArray(1440) { 70 }
        for (i in 480 until 520) hr[i] = 130
        for (i in 520 until 535) hr[i] = 150
        for (i in 535 until 540) hr[i] = 165
        for (i in 600 until 620) hr[i] = 105
        for (i in 720 until 730) hr[i] = 150
        return Minutes(d, hr, IntArray(1440))
    }

    @Test fun c43_fitnessFatigueFormAndSamenessLeaveTodaysUnfinishedDayOut() {
        val today = LocalDate.of(2026, 12, 9)
        val mins = HashMap<LocalDate, Minutes>()
        for (k in 1..80) mins[today.minusDays(k.toLong())] = day(today.minusDays(k.toLong()))
        // today at 07:00: worn since midnight, no training yet (load 0 so far)
        mins[today] = Minutes(today, IntArray(1440) { if (it < 420) 62 else 0 }, IntArray(1440))
        val load = Insights.load(day(today).hr, z).toDouble()
        assertTrue(load > 0)
        val o = Training.compute(TrainIn(mins, emptyList(), emptyList(), z, today, today, utc, emptySet(), null, null, 0L))
        val f = o.fresh!!
        // the lines end yesterday: a steady load reads fitness = fatigue = the day's load, form 0 (today's 0 would read +)
        assertEquals(today.minusDays(1), f.now.date)
        assertEquals(load, f.now.fit, 1e-6)
        assertEquals(load, f.now.fat, 1e-6)
        assertEquals(0.0, f.now.form, 1e-6)
        // sameness: the 7 days to yesterday, every day the same load (not today's 0 making it look varied)
        val s = o.same!!
        assertEquals(today.minusDays(1), s.days.last().first)
        assertEquals(7, s.have)
        assertTrue(s.same)
        // a past day runs to itself
        val past = today.minusDays(10)
        assertEquals(past, TrainIn(mins, emptyList(), emptyList(), z, past, today, utc, emptySet(), null, null, 0L).done)
        // V10: with the day still being lived (00:30 with the day ending at 04:00), the last whole day is the one before it
        assertEquals(today.minusDays(2), TrainIn(mins, emptyList(), emptyList(), z, today, today, utc, emptySet(), null, null, 0L, lived = today.minusDays(1)).done)
    }

    // ---------------------------------------------------------------- the plateau check on the smoothed trend

    @Test fun plateauReadsTheWeighInsNotTheLaggingSmoothedTrend() {
        val today = LocalDate.of(2026, 3, 18)
        // daily weigh-ins: 42 days losing 0.5 kg a week, then 14 flat days (and today)
        val lose = (56 downTo 15).mapIndexed { i, k -> Weigh(today.minusDays(k.toLong()), 84.0 - 0.5 / 7 * i, true) }
        val flatKg = lose.last().kg
        val flat = (14 downTo 0).map { k -> Weigh(today.minusDays(k.toLong()), flatKg, true) }
        val kept = lose + flat
        // the app's own smoothed trend (10 % a day)
        val trend = BurnMath.weight(kept, today, null)!!.trend
        // the smoothed line is still falling over the 14 flat days (what read "Not stalled" before)
        val last14 = trend.filter { !it.first.isBefore(today.minusDays(14)) && it.first.isBefore(today) }
        val trendWeek = Stats.slope(last14.indices.map { it.toDouble() }, last14.map { it.second })!! * 7
        assertTrue("the smoothed trend lags: $trendWeek kg a week", trendWeek <= -ScaleMath.FLAT_KG_WEEK)
        val recs = (56 downTo 1).map { k ->
            val d = today.minusDays(k.toLong())
            DayRec(d, steps = if (k > 14) 9000 else 6000, kcal = 2500.0,
                night = Sleep(d.minusDays(1).atTime(23, 0).atZone(utc).toInstant(), d.atTime(7, 0).atZone(utc).toInstant(), 420))
        }
        val eaten = (56 downTo 1).associate { today.minusDays(it.toLong()) to 2100.0 }
        val p = ScaleMath.plateau(trend, kept, recs, eaten, today)!!
        assertEquals(ScalePlateauState.PLATEAU, p.state)
        assertEquals(0.0, p.now.perWeek!!, 1e-9)
        val b = p.before
        assertNotNull("the last losing stretch is found", b)
        assertEquals(-0.5, b!!.perWeek!!, 1e-6)
        assertEquals(9000.0, b.steps!!, 1e-6)
    }

    // ---------------------------------------------------------------- C-50 (f) clock-change days

    @Test fun c50f_wallClockTimesAndMinuteSlotsOnA23And25HourDay() {
        // 07:00 on the wall clock, not midnight + 7 h (08:00 in spring, 06:00 in autumn)
        assertEquals(7, hourOf(WallClock.at(spring, 7 * 60, london)))
        assertEquals(7, hourOf(WallClock.at(autumn, 7 * 60, london)))
        assertEquals(wall(spring, 7), WallClock.at(spring, 7 * 60, london))
        // past 24:00 and before 00:00: the next / the day before
        assertEquals(wall(spring.plusDays(1), 0, 30), WallClock.at(spring, 24 * 60 + 30, london))
        assertEquals(wall(spring.minusDays(1), 23), WallClock.at(spring, -60, london))
        // a skipped time moves on by the gap
        assertEquals(wall(spring, 2, 30), WallClock.at(spring, 60 + 30, london))
        assertEquals(2, hourOf(WallClock.at(spring, 60 + 30, london)))
        // slots: minutes since midnight (a 23 h day holds 1,380, a 25 h day 1,500)
        assertEquals(1380, Minutes.minutesIn(spring, london))
        assertEquals(spring to 9 * 60, WallClock.slot(wall(spring, 10), london))
        assertEquals(autumn to 11 * 60, WallClock.slot(wall(autumn, 10), london))
        assertEquals(LocalDate.of(2026, 12, 14) to 600, WallClock.slot(wall(LocalDate.of(2026, 12, 14), 10), london))
    }

    @Test fun c50f_remindersAndDueTimesLandOnTheWallClock() {
        // medicine doses at 08:00 and 21:00
        val med = MedItem(1L, "Vitamin D", MedKind.SUPP, listOf(8 * 60, 21 * 60))
        for (d in listOf(spring, autumn)) assertEquals(listOf(8, 21), MedMath.dueOn(med, d, london).map { hourOf(it) })
        // the records routine's 07:00 and 21:00
        val r = Recs.nextRemind(spring, wall(spring, 0, 30), london)!!
        assertEquals(wall(spring, 7), r)
        assertEquals(wall(autumn, 21), Recs.nextRemind(autumn, wall(autumn, 8), london))
        // the weekly weigh-in at 07:15 on Sunday
        assertEquals(wall(spring, 7, 15), ScaleMath.nextWeekly(wall(spring.minusDays(1), 12), DayOfWeek.SUNDAY, 7 * 60 + 15, london))
        // the walk nudge 20 minutes after a set 13:00 meal
        assertEquals(wall(spring, 13, 20), BurnMath.nextMealNudge(emptyList(), MealCfg(true, listOf(13 * 60)), wall(spring, 0, 30), london))
    }

    @Test fun c50f_nightHeartAndScreenHoursReadTheRightMinutes() {
        // the night's heart: 60 bpm in the minutes before 05:00 BST (elapsed index under 240), 90 after
        val n = Minutes.minutesIn(spring, london)
        val m = Minutes(spring, IntArray(n) { if (it < 240) 60 else 90 }, IntArray(n))
        // 04:00 to 06:00 BST = elapsed 180..299: 60 minutes at 60, 60 at 90
        assertEquals(75, FoodMath.nightHr(wall(spring, 4), wall(spring, 6), mapOf(spring to m), london))
        // T11's hours by the wall clock: the skipped 01:00 hour holds nothing, the repeated one in autumn holds two
        val screenOn = { d: LocalDate -> listOf(wall(d.minusDays(1), 17) to wall(d, 8)) }
        val sp = HabitsMath.darkNight(spring, london, screenOn(spring), emptyMap(), null, null, false)
        assertEquals((18..23) + (0..5), sp.hours.map { it.hour })
        assertEquals(0, sp.hours.first { it.hour == 1 }.total)
        sp.hours.filter { it.hour != 1 }.forEach { assertEquals("hour ${it.hour}", 60, it.total) }
        val au = HabitsMath.darkNight(autumn, london, screenOn(autumn), emptyMap(), null, null, false)
        assertEquals(120, au.hours.first { it.hour == 1 }.total)
        // T1's day window 08:00-20:00 on the wall clock: an hour at home from 08:00 counts
        val home = Pin(51.5, -0.12)
        val k = DayKindMath.classify(spring, listOf(Stay(51.5, -0.12, wall(spring, 8), wall(spring, 9))), home, null, london)
        assertEquals(60, k.knownMin)
        assertEquals(60, k.homeMin)
    }

    @Test fun c50f_anOrdinaryDayIsUnchanged() {
        val d = LocalDate.of(2026, 12, 14)
        assertEquals(LocalDateTime.of(2026, 12, 14, 7, 0).atZone(london).toInstant().toEpochMilli(), WallClock.at(d, 420, london))
        assertEquals(d.atStartOfDay(utc).toInstant().toEpochMilli() + 420 * 60_000L, WallClock.at(d, 420, utc))
        assertEquals(listOf(8, 21), MedMath.dueOn(MedItem(1L, "Iron", MedKind.MED, listOf(8 * 60, 21 * 60)), d, utc).map { hourOf(it, utc) })
    }
}
