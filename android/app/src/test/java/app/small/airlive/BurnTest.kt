package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/** 3.2 L1-L14, C7, C13, A8: the pure logic, on made-up traces and days only. */
class BurnTest {
    private val z = ZoneOffset.UTC
    private val day = LocalDate.of(2030, 3, 13) // a made-up Wednesday
    private fun at(d: LocalDate, h: Int, m: Int = 0) = d.atStartOfDay(z).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L
    private val min = 60_000L

    // ------------------------------------------------------------ C7 / L4 counters

    @Test fun motionCountsSlowRepsNotWalking() {
        val reps = MotionReps()
        // 10.5 cycles of a 2-second squat: 0.35 g up and down, 50 samples a second
        var n = 0
        for (k in 0..(21 * 50)) {
            val t = k * 20L
            if (reps.feed(t, 1f + 0.35f * sin(2 * PI * t / 2000.0).toFloat())) n++
        }
        assertEquals(n, reps.reps)
        assertTrue("squats counted ${reps.reps}", reps.reps in 9..11)
        // brisk walking: 2 steps a second at 0.15 g passes the filter too weakly to count
        val walk = MotionReps()
        for (k in 0..(30 * 50)) walk.feed(k * 20L, 1f + 0.15f * sin(2 * PI * k * 20 / 500.0).toFloat())
        assertEquals(0, walk.reps)
    }

    @Test fun jumpsNeedFreeFallAndLanding() {
        val j = JumpReps()
        var t = 0L
        repeat(12) {
            for (k in 0 until 13) { j.feed(t, 0.1f); t += 20 } // 260 ms in the air
            for (k in 0 until 3) { j.feed(t, 2.6f); t += 20 } // landing
            for (k in 0 until 20) { j.feed(t, 1f); t += 20 }
        }
        assertEquals(12, j.reps)
        val walk = JumpReps()
        for (k in 0 until 2000) walk.feed(k * 20L, 1f + 0.3f * sin(k / 5.0).toFloat())
        assertEquals(0, walk.reps)
    }

    @Test fun nearCountsPushUpsAndIgnoresFlicker() {
        val p = NearReps()
        var t = 1_000L
        repeat(15) {
            p.feed(t, true)
            p.feed(t + 200, false); p.feed(t + 230, true) // a 30 ms flicker inside one push-up
            p.feed(t + 400, false)
            t += 1_300
            p.tick(t - 100)
        }
        assertEquals(15, p.reps)
        // a brush of the sensor (60 ms near) is not a push-up
        val q = NearReps()
        q.feed(0, true); q.feed(60, false); q.tick(500)
        assertEquals(0, q.reps)
    }

    // ------------------------------------------------------------ L1, C13

    @Test fun stillAlertRulesAndQuietReasons() {
        val cfg = StillCfg(minutes = 45)
        val since = at(day, 10)
        val now = at(day, 10, 50)
        fun d(c: StillCfg = cfg, nowT: Long = now, mod: Int = 650, doing: Doing? = Doing.STILL, ph: Long? = 3, band: Long? = 5, rec: Boolean = false, dnd: Boolean = false, asleep: Boolean = false, last: Long = 0) =
            StillMath.decide(c, nowT, mod, since, doing, ph, band, rec, false, dnd, asleep, last)
        assertTrue(d().alert)
        assertEquals(50, d().stillMin)
        assertFalse(d(nowT = at(day, 10, 30)).alert)
        assertEquals(since + 45 * min, d(nowT = at(day, 10, 30)).nextAt)
        assertEquals(Quiet.STEPS, d(ph = 40).quiet)
        assertTrue(d(band = 80).restart)
        assertEquals(Quiet.VEHICLE, d(doing = Doing.VEHICLE).quiet)
        assertEquals(Quiet.MOVING, d(doing = Doing.WALK).quiet)
        assertEquals(Quiet.RECORDING, d(rec = true).quiet)
        assertEquals(Quiet.DND, d(dnd = true).quiet)
        assertEquals(Quiet.ASLEEP, d(asleep = true).quiet)
        assertEquals(Quiet.OFF, d(c = cfg.copy(on = false)).quiet)
        assertEquals(Quiet.SNOOZED, d(c = cfg.copy(snoozeUntil = now + 5 * min)).quiet)
        // off hours 22:30-07:00 wrap past midnight; the next check is when they end
        val late = d(mod = 23 * 60, nowT = at(day, 23))
        assertEquals(Quiet.OFF_HOURS, late.quiet)
        assertEquals(at(day.plusDays(1), 7), late.nextAt)
        // after an alert the next needs another full stretch
        assertFalse(d(last = at(day, 10, 40)).alert)
        assertTrue(StillMath.offHours(30, 22 * 60 + 30, 7 * 60))
        assertFalse(StillMath.offHours(12 * 60, 22 * 60 + 30, 7 * 60))
    }

    /** 5.1.3: a held-back still check comes back when that check said (off hours' end, 15 min), not every minute. */
    @Test fun stillAlarmWaitsForTheHeldBackCheck() {
        val cfg = StillCfg(minutes = 45)
        val since = at(day, 22)
        val now = at(day, 23)
        // off hours from 22:30: the check at 23:00 says "look again at 07:00"; the alarm waits for it
        val late = StillMath.decide(cfg, now, 23 * 60, since, Doing.STILL, 3, 5, false, false, false, false, 0)
        assertEquals(at(day.plusDays(1), 7), StillMath.nextCheck(since, cfg.minutes, 0, late.nextAt, now))
        // before 5.1.3 (nothing kept): a minute later, all night
        assertEquals(now + min, StillMath.nextCheck(since, cfg.minutes, 0, null, now))
        // recording: 15 minutes on
        val rec = StillMath.decide(cfg, now, 15 * 60, since, Doing.STILL, 3, 5, true, false, false, false, 0)
        assertEquals(now + 15 * min, StillMath.nextCheck(since, cfg.minutes, 0, rec.nextAt, now))
        // the stretch not yet over: its end; a snooze: its end
        assertEquals(since + 45 * min, StillMath.nextCheck(since, cfg.minutes, 0, null, since + 10 * min))
        assertEquals(now + 20 * min, StillMath.nextCheck(since, cfg.minutes, now + 20 * min, null, now))
    }

    @Test fun stillCfgAndPlanRoundTrip() {
        val c = StillCfg(true, 60, 23 * 60, 6 * 60 + 30, 123L)
        assertEquals(c, StillCfg.parse(c.line()))
        assertEquals(StillCfg(), StillCfg.parse("garbage"))
        val p = Plan(listOf(Exercise("Knee push-ups", 12, Counting.NEAR), Exercise("Plank", 40, Counting.SECONDS)), 45, 8, 20, false)
        assertEquals(p, Plan.parse(p.line()))
        assertEquals("Push ups x", Exercise.clean("Push,ups|x"))
        assertNull(Plan.parse(""))
    }

    @Test fun sittingBlocksFromBandMinutes() {
        val hr = IntArray(1440) { if (it in 7 * 60 until 22 * 60) 70 else 0 }
        val steps = IntArray(1440)
        // walks at 09:00 (5 min), 11:30 (10 min), 12:00 (2 min); everything else still
        for (k in 9 * 60 until 9 * 60 + 5) steps[k] = 90
        for (k in 11 * 60 + 30 until 11 * 60 + 40) steps[k] = 100
        for (k in 12 * 60 until 12 * 60 + 2) steps[k] = 60
        val s = SitMath.blocks(hr, steps, upto = 13 * 60)
        // 07:00-09:00 (120), 09:05-11:30 (145), 11:40-12:00 (20), 12:02-13:00 (58)
        assertEquals(listOf(Block(420, 120), Block(545, 145), Block(700, 20), Block(722, 58)), s.blocks)
        assertEquals(145, s.longest?.len)
        assertEquals(2, s.over60)
        // minutes inside sleep do not count
        val withSkip = SitMath.blocks(hr, steps, upto = 13 * 60, skip = { it < 8 * 60 })
        assertEquals(Block(480, 60), withSkip.blocks.first())
    }

    // ------------------------------------------------------------ L5, L7, A8

    @Test fun circuitRunLineAndRise() {
        val r = CircuitRun(1000, 2000, listOf("Push-ups", "Plank"), listOf(15, 45), listOf(15, 45), 72, 131, 24)
        assertEquals(r, CircuitRun.parse(r.line()))
        assertEquals(59, r.rise)
        assertTrue(r.complete)
        assertEquals(15, r.totalReps)
        val noHr = CircuitRun(1000, 2000, listOf("Squats"), listOf(9), listOf(15), null, null, null)
        assertEquals(noHr, CircuitRun.parse(noHr.line()))
        assertFalse(noHr.complete)
        assertNull(noHr.rise)
    }

    @Test fun sameCircuitTrend() {
        val runs = (0 until 9).map { k -> CircuitRun(k * 86_400_000L, k * 86_400_000L + 600_000, listOf("Squats", "Push-ups"), listOf(15, 15), listOf(15, 15), 70, 70 + 50 - k * 2, 20) }
        val s = BurnMath.same(runs.shuffled(java.util.Random(4)))!!
        assertEquals(9, s.n)
        assertEquals(48.0, s.early!!, 0.01) // the first 3 runs: 50, 48, 46
        assertEquals(36.0, s.late!!, 0.01) // the last 3: 38, 36, 34
    }

    @Test fun zoneCoachCuesAboveAndBelow() {
        val c = ZoneCoach(110, 130)
        val cues = ArrayList<Pair<Long, Cue>>()
        fun run(from: Long, to: Long, bpm: Int) { for (s in from until to) c.feed(s, bpm)?.let { cues += s to it } }
        run(0, 60, 100) // a walk starts below the band: no cue
        run(60, 120, 120)
        run(120, 200, 140) // above: one cue after 15 s
        run(200, 300, 100) // below after being in it: one cue after 15 s
        assertEquals(listOf(135L to Cue.ABOVE, 215L to Cue.BELOW), cues)
    }

    @Test fun heartWatchHighStillLowAndZone() {
        val w = HeartWatch()
        val cfg = AlertCfg(on = true, highStill = 110, floor = 40, zone = 2)
        val zones = Zones(40, 60)
        val got = ArrayList<Pair<Long, Cue>>()
        for (s in 0L until 200) w.feed(s, 120, moving = true, zones = null, cfg = cfg.copy(zone = 0))?.let { got += s to it }
        assertTrue("moving: no high alert", got.isEmpty())
        val w2 = HeartWatch()
        for (s in 0L until 200) w2.feed(s, 120, moving = false, zones = null, cfg = cfg.copy(zone = 0))?.let { got += s to it }
        assertEquals(listOf(120L to Cue.HIGH_STILL), got)
        got.clear()
        val w3 = HeartWatch()
        for (s in 0L until 100) w3.feed(s, 38, false, null, cfg.copy(zone = 0))?.let { got += s to it }
        assertEquals(listOf(60L to Cue.LOW), got)
        // left the chosen zone for 30 s after being in it
        got.clear()
        val w4 = HeartWatch()
        val inZ2 = (90..200).first { zones.zoneOf(it) == 2 }
        val above = (90..220).first { zones.zoneOf(it) == 4 }
        for (s in 0L until 40) w4.feed(s, inZ2, true, zones, cfg)?.let { got += s to it }
        for (s in 40L until 100) w4.feed(s, above, true, zones, cfg)?.let { got += s to it }
        assertEquals(listOf(70L to Cue.LEFT_ZONE), got)
        assertNull(HeartWatch().feed(0, 200, false, zones, cfg.copy(on = false)))
    }

    @Test fun fatBurnBand() {
        val b = BurnBand()
        assertEquals(114, b.lo(30)) // 190 x 60 %
        assertEquals(133, b.hi(30))
        assertEquals(BurnBand(55, 65), BurnBand.parse("55,65"))
        assertEquals(BurnBand(), BurnBand.parse("70,60"))
    }

    // ------------------------------------------------------------ L8, L9

    @Test fun walkAfterMeal() {
        val meal = at(day, 13)
        val walked = BurnMath.walk(meal, true, meal + 2 * 3_600_000L) { t -> if (t >= meal + 22 * min && t < meal + 32 * min) 95 else 2 }
        assertEquals(true, walked.done)
        assertTrue(walked.steps >= 950)
        val sat = BurnMath.walk(meal, true, meal + 2 * 3_600_000L) { 5 }
        assertEquals(false, sat.done)
        assertNull(BurnMath.walk(meal, true, meal + 40 * min) { 5 }.done) // window still open
        assertNull(BurnMath.walk(meal, true, meal + 3 * 3_600_000L) { null }.done) // no step data at all
    }

    @Test fun mealTimesAndNudges() {
        val cfg = MealCfg(true, listOf(8 * 60 + 30, 13 * 60, 20 * 60))
        val taps = listOf(at(day, 13, 40))
        val meals = BurnMath.meals(taps, cfg, day, day, at(day, 21), z)
        // the 13:00 set time has a tap within 90 minutes, so it is not added
        assertEquals(listOf(at(day, 8, 30) to false, at(day, 13, 40) to true, at(day, 20) to false), meals)
        assertEquals(at(day, 14), BurnMath.nextMealNudge(taps, cfg, at(day, 13, 45), z))
        assertEquals(at(day, 20, 20), BurnMath.nextMealNudge(taps, cfg, at(day, 14, 1), z))
        assertEquals(at(day, 14), BurnMath.nextMealNudge(taps, cfg.copy(on = false), at(day, 13, 45), z))
        assertEquals(cfg, MealCfg.parse(cfg.line()))
    }

    @Test fun fastingClock() {
        val marks = listOf(
            FastMark(at(day.minusDays(1), 12), true), FastMark(at(day.minusDays(1), 20), false),
            FastMark(at(day, 12), true), FastMark(at(day, 19, 30), false),
        )
        val f = BurnMath.fasting(marks, at(day, 23, 30), z)
        assertEquals(at(day, 19, 30), f.since)
        assertEquals(1, f.fasts.size)
        assertEquals(16.0, f.longestH!!, 1e-9)
        assertEquals(at(day, 12) to at(day, 19, 30), f.windowToday)
        assertEquals(7.75, f.windowAvgH!!, 1e-9) // 8 h and 7.5 h
        assertEquals(FastMark(5, true), FastMark.parse(FastMark(5, true).line()))
        val nxt = BurnMath.nextWindowNudge(FastCfg(true, 12 * 60, 20 * 60), at(day, 13), z)
        assertEquals(at(day, 20) to false, nxt)
        assertNull(BurnMath.nextWindowNudge(FastCfg(false), at(day, 13), z))
    }

    // ------------------------------------------------------------ L10, L11

    @Test fun weightTrendSmoothsAndFindsRate() {
        // made-up: 82 kg falling 0.5 kg a week with +-0.6 kg of water noise, a weigh-in every other day for 6 weeks
        val start = day.minusDays(42)
        val weighs = (0..42 step 2).map { k ->
            val noise = if (k % 4 == 0) 0.6 else -0.6
            Weigh(start.plusDays(k.toLong()), 82.0 - 0.5 * k / 7 + noise, false)
        }
        val w = BurnMath.weight(weighs, day, 78.0)!!
        assertTrue("rate ${w.perWeek}", abs(w.perWeek!! + 0.5) < 0.15)
        // the trend moves far less than the raw numbers
        val raw = weighs.zipWithNext { a, b -> abs(a.kg - b.kg) }.average()
        val tr = w.trend.zipWithNext { a, b -> abs(a.second - b.second) }.average()
        assertTrue(tr < raw / 4)
        assertNotNull(w.eta)
        assertTrue(w.eta!!.isAfter(day))
        // a target the wrong way gives no date
        assertNull(BurnMath.weight(weighs, day, 90.0)!!.eta)
        // a typed weigh-in wins on its day
        val typed = BurnMath.weight(listOf(Weigh(day, 80.0, false), Weigh(day, 79.0, true)), day, null)!!
        assertEquals(79.0, typed.latest!!, 1e-9)
        assertNull(typed.perWeek)
    }

    private fun input(
        runs: List<CircuitRun> = emptyList(), mins: Map<LocalDate, Minutes> = emptyMap(), food: List<Pair<Long, Int>> = emptyList(),
        fasts: List<FastMark> = emptyList(), nudged: List<Nudged> = emptyList(), now: Long = at(day, 18),
    ) = BurnIn(
        now, z, mins, emptyList(), runs, nudged, emptyList(), MealCfg(), fasts, food, emptyList(), null, Plan.DEFAULT, StillCfg(), BurnBand(), 35,
    )

    @Test fun foodBalanceNeedsBothNumbers() {
        val i = BurnIn(
            at(day, 18), z, emptyMap(), emptyList(), emptyList(), emptyList(), emptyList(), MealCfg(), emptyList(),
            listOf(at(day, 9) to 600, at(day, 13) to 900), emptyList(), null, Plan.DEFAULT, StillCfg(), BurnBand(), 35, todayBurned = 2100.0,
        )
        val f = BurnMath.food(i)
        assertEquals(1500.0, f.today.eaten!!, 1e-9)
        assertEquals(-600.0, f.today.gap!!, 1e-9)
        assertTrue(f.today.typed)
        assertEquals(0, f.weekDays)
        assertNull(f.weekGap)
    }

    // ------------------------------------------------------------ L6, L13, L14

    @Test fun hourTilesAndStreak() {
        fun walkDay(d: LocalDate, hours: IntRange): Minutes {
            val steps = IntArray(1440)
            for (h in hours) for (k in 0 until 5) steps[h * 60 + k] = 60 // 300 steps in the hour
            return Minutes(d, IntArray(1440) { 70 }, steps)
        }
        val mins = mapOf(
            day to walkDay(day, 9..12),
            day.minusDays(1) to walkDay(day.minusDays(1), 9..17),
            day.minusDays(2) to walkDay(day.minusDays(2), 9..16),
            day.minusDays(3) to walkDay(day.minusDays(3), 9..11),
        )
        val run = CircuitRun(at(day, 15, 5), at(day, 15, 15), listOf("Squats"), listOf(15), listOf(15), null, null, null)
        val t = BurnMath.tiles(input(runs = listOf(run), mins = mins), 9, 19)
        assertEquals(10, t.tiles.size)
        assertEquals(5, t.lit) // 4 walking hours and the circuit hour
        assertTrue(t.tiles.first { it.hour == 15 }.circuit)
        assertEquals(2, t.streak) // yesterday 9 tiles, the day before 8, then 3
        assertEquals(15, t.repsToday["Squats"])
    }

    @Test fun weekCountsAnsweredAlerts() {
        val from = day.minusDays(2)
        val steps = IntArray(1440)
        for (k in 10 * 60 + 5 until 10 * 60 + 10) steps[k] = 40
        val mins = mapOf(from to Minutes(from, IntArray(1440) { 70 }, steps))
        val nudged = listOf(
            Nudged(at(from, 10), "still"), // answered by 200 steps
            Nudged(at(from, 14), "still"), Nudged(at(from, 14, 2), "snooze"),
            Nudged(at(from, 16), "still"), // ignored
        )
        val w = BurnMath.week(input(mins = mins, nudged = nudged), from, null, null)
        assertEquals(1, w.answered)
        assertEquals(1, w.snoozed)
        assertEquals(1, w.ignored)
    }

    @Test fun levelUpAndStepBack() {
        val now = at(day, 20)
        fun r(daysAgo: Int, rise: Int, done: Int = 15) = CircuitRun(now - daysAgo * 86_400_000L, now - daysAgo * 86_400_000L + 600_000, listOf("Squats", "Push-ups"), listOf(done, done), listOf(15, 15), 70, 70 + rise, null)
        val plan = Plan(listOf(Exercise("Squats", 15, Counting.MOTION), Exercise("Push-ups", 15, Counting.NEAR)))
        val good = listOf(r(1, 30), r(2, 31), r(3, 29), r(4, 30), r(5, 30), r(8, 40), r(9, 41), r(10, 39))
        val up = BurnMath.level(good, plan, now)!!
        assertEquals(true, up.up)
        assertEquals("Jump squats", up.changes[0].second.name) // the harder version
        assertEquals(17, up.changes[1].second.reps)
        val poor = listOf(r(1, 30, 8), r(3, 30, 8), r(9, 30))
        val back = BurnMath.level(poor, plan, now)!!
        assertEquals(false, back.up)
        assertEquals(13, back.changes.first { it.first.name == "Squats" }.second.reps)
        assertNull(BurnMath.level(listOf(r(1, 30)), plan, now)) // too new to judge
    }

    @Test fun circuitHourNudge() {
        assertEquals(at(day, 9), Nudges.nextHour(at(day, 7, 10), 9, 19, z))
        assertEquals(at(day, 15), Nudges.nextHour(at(day, 14, 59), 9, 19, z))
        assertEquals(at(day.plusDays(1), 9), Nudges.nextHour(at(day, 18, 30), 9, 19, z))
    }
}
