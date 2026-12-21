package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.roundToInt
import kotlin.math.sin

/** 4.11 fork E: O10 threshold (test, past effort, zones), O17 stand-ups on made-up traces, S10 best efforts, Y7 sessions and nights. */
class EffortTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val t0 = 1_765_000_000_000L
    private val day0: LocalDate = LocalDate.of(2026, 12, 1)

    // ---------------------------------------------------------------- O10 zones from a threshold

    @Test fun zonesFromAThreshold() {
        val z = Zones.of(35, 58, null, 160)!!
        assertEquals(listOf(122, 136, 144, 152, 160), z.bounds)
        assertEquals(3, z.zoneOf(150))
        assertEquals(5, z.zoneOf(160))
        assertEquals(0, z.zoneOf(100))
        // without a threshold: the reserve's 50-90 % (Karvonen) as before
        assertEquals(listOf(122, 134, 147, 160, 172), Zones.of(35, 58)!!.bounds)
    }

    @Test fun zoneOneFallsBackWhenTheReserveStartIsNotBelowZoneTwo() {
        val z = Zones.of(35, 58, null, 140)!!
        assertEquals(listOf(105, 119, 126, 133, 140), z.bounds)
        assertTrue(z.bounds.zipWithNext().all { (a, b) -> a < b })
    }

    @Test fun aThresholdOutOfRangeIsIgnored() {
        assertNull(Zones.of(35, 58, null, 70)!!.threshold)   // under resting + 20
        assertNull(Zones.of(35, 58, null, 230)!!.threshold)  // over 225
        assertEquals(78, Zones.of(35, 58, null, 78)!!.threshold)
        assertEquals(Zones.of(35, 58)!!.bounds, Zones.of(35, 58, null, 70)!!.bounds)
    }

    // ---------------------------------------------------------------- O10 the test

    private fun runThreshold(bpm: (Int) -> Int?, stopAtS: Int? = null): ThresholdTest {
        val t = ThresholdTest(LabEnv(now = { t0 }))
        t.start(t0)
        val end = stopAtS ?: ThresholdTest.TOTAL_S
        for (i in 0 until end) {
            bpm(i)?.let { t.onBpm(t0 + i * 1000L + 200, it, emptyList()) }
            t.onTick(t0 + (i + 1) * 1000L)
        }
        if (stopAtS != null) t.stop(t0 + stopAtS * 1000L)
        return t
    }

    @Test fun thresholdIsTheAverageOfMinutesTenToThirty() {
        val t = runThreshold({ i -> if (i < 600) 150 else if (i % 2 == 0) 164 else 166 })
        assertTrue(t.done)
        val v = t.view()
        assertEquals(165, v.result)
        assertEquals(100, v.coverPct)
        val r = t.results().single()
        assertEquals(ThresholdTest.KEY, r.key)
        assertEquals(165.0, r.value, 0.0)
        assertEquals(t0, r.t)
        assertFalse(r.extra.contains(','))
    }

    @Test fun thresholdNeedsReadingsInNinetyPercent() {
        // minutes 15 to 20 missing: 30 of the 120 slots empty = 75 %
        val t = runThreshold({ i -> if (i in 900 until 1200) null else 160 })
        val v = t.view()
        assertNull(v.result)
        assertEquals(75, v.coverPct)
        assertTrue(v.problem!!.contains("75 %"))
        assertTrue(t.results().isEmpty())
    }

    @Test fun thresholdStoppedEarlyKeepsNothing() {
        val t = runThreshold({ 158 }, stopAtS = 720)
        assertTrue(t.done)
        assertNull(t.view().result)
        assertTrue(t.view().problem!!.startsWith("Stopped at 12\u00a0min"))
        assertTrue(t.results().isEmpty())
    }

    @Test fun thresholdLiveNumbers() {
        val t = ThresholdTest(LabEnv())
        t.start(t0)
        for (i in 0 until 700) { t.onBpm(t0 + i * 1000L, if (i < 600) 140 else 160, emptyList()); t.onTick(t0 + (i + 1) * 1000L) }
        val v = t.view()
        assertFalse(t.done)
        assertEquals(700, v.elapsedS)
        assertEquals(160, v.avgLast)
        assertEquals(143, v.avgAll)
        assertEquals(70, v.line.size)
        assertEquals(160, v.bpm)
    }

    // ---------------------------------------------------------------- O10 without a test

    private fun day(vararg blocks: Triple<Int, Int, (Int) -> Int>): IntArray {
        val hr = IntArray(1440)
        for ((from, len, f) in blocks) for (k in 0 until len) hr[from + k] = f(k)
        return hr
    }

    @Test fun hardestSteadyTwentyMinutes() {
        val d1 = day(Triple(600, 20, { k -> 150 + (k % 3) - 1 }))
        // day 2: a higher block that is not steady (one minute 12 bpm off), and a steady one at 152
        val d2 = day(Triple(300, 20, { k -> if (k == 10) 172 else 158 }), Triple(900, 25, { 152 }))
        val p = Effort.hardestSteady(mapOf(day0 to d1, day0.plusDays(1) to d2))!!
        assertEquals(day0.plusDays(1), p.date)
        assertEquals(152, p.bpm)
        assertEquals(905, p.startMin) // a tie inside the day: the later window
        assertEquals(2, p.days)
        assertEquals("on ${day0.plusDays(1)} at 15:05", p.extra())
    }

    @Test fun hardestSteadyNeedsEveryMinuteRead() {
        val d = day(Triple(600, 20, { k -> if (k == 7) 0 else 170 }))
        assertNull(Effort.hardestSteady(mapOf(day0 to d)))
        // a tie between days: the later day
        val a = day(Triple(100, 20, { 150 }))
        val p = Effort.hardestSteady(mapOf(day0 to a, day0.plusDays(3) to a.copyOf()))!!
        assertEquals(day0.plusDays(3), p.date)
    }

    // ---------------------------------------------------------------- S10 best efforts

    @Test fun bestMinutesNeedNinetyPercentOfTheWindow() {
        val hr = IntArray(200)
        for (i in 50 until 70) hr[i] = 160
        hr[55] = 0; hr[60] = 0 // 18 of 20 read: counts
        val p = Effort.bestMinutes(hr, t0, 20)!!
        assertEquals(160.0, p.bpm, 0.0)
        assertEquals(t0 + 50 * 60_000L, p.t)
        hr[65] = 0 // 17 of 20: no 20-minute window counts any more
        assertNull(Effort.bestMinutes(hr, t0, 20))
        assertEquals(160.0, Effort.bestMinutes(hr, t0, 1)!!.bpm, 0.0)
    }

    @Test fun bestSecondsNeedTenReadingsWithSmallGaps() {
        val secs = ByteArray(600)
        for (i in 100 until 112) secs[i] = 170.toByte()
        secs[105] = 0 // one missing second: a 2-second step, still counts
        val p = Effort.bestSeconds(secs, t0)!!
        assertEquals(170.0, p.bpm, 0.0)
        // a 3-second hole breaks it
        val b = ByteArray(600)
        for (i in 200 until 206) b[i] = 180.toByte()
        for (i in 209 until 215) b[i] = 180.toByte()
        assertNull(Effort.bestSeconds(b, t0))
        // the higher of two holds; equal holds: the later
        for (i in 300 until 310) b[i] = 150.toByte()
        for (i in 400 until 410) b[i] = 150.toByte()
        assertEquals(t0 + 400_000L, Effort.bestSeconds(b, t0)!!.t)
    }

    @Test fun curveSplitsTheMonthsAndNamesUntestedLengths() {
        val today = LocalDate.of(2026, 12, 6)
        val days = listOf(
            DayBest(LocalDate.of(2026, 11, 20), listOf(BestPt(181.0, 1), BestPt(172.0, 2), BestPt(165.0, 3), BestPt(158.0, 4), null)),
            DayBest(LocalDate.of(2026, 12, 3), listOf(null, BestPt(170.0, 5), BestPt(166.0, 6), BestPt(155.0, 7), null)),
            DayBest(LocalDate.of(2026, 12, 5), listOf(null, BestPt(170.0, 8), BestPt(150.0, 9), null, null)),
            DayBest(LocalDate.of(2026, 8, 1), listOf(BestPt(190.0, 10), BestPt(185.0, 11), BestPt(180.0, 12), BestPt(175.0, 13), BestPt(170.0, 14))), // over 90 days ago
        )
        val c = Effort.curve(days, today)
        assertEquals(listOf(181.0, 172.0, 166.0, 158.0, null), c.all.map { it?.bpm })
        assertEquals(listOf(null, 170.0, 166.0, 155.0, null), c.thisMonth.map { it?.bpm })
        assertEquals(8L, c.thisMonth[1]!!.t) // equal: the later
        assertEquals(listOf(181.0, 172.0, 165.0, 158.0, null), c.lastMonth.map { it?.bpm })
        assertEquals(3, c.days)
        assertNull(c.all[4]) // 60 minutes: not tested in 90 days
    }

    @Test fun dayBestTakesSecondsForTenSecondsAndMinutesForTheRest() {
        val secs = ByteArray(3600)
        for (i in 0 until 20) secs[i] = 175.toByte()
        val hr = IntArray(60) { 140 }
        val b = Effort.dayBest(day0, t0, hr, secs)
        assertEquals(175.0, b.pts[0]!!.bpm, 0.0)
        assertEquals(140.0, b.pts[1]!!.bpm, 0.0)
        assertEquals(140.0, b.pts[4]!!.bpm, 0.0)
        assertNull(Effort.dayBest(day0, t0, hr, null).pts[0])
    }

    // ---------------------------------------------------------------- O17 stand-ups on made-up traces

    /** Feeds a made-up trace: [g] gives the phone's gravity reading at each sample time (5 a second); ticks every second. */
    private class Trace(val det: StandDetector = StandDetector()) {
        var t = 1_765_000_000_000L
        val out = ArrayList<StandOut>()
        private var nextTick = t + 1000

        fun run(secs: Double, bpm: ((Long) -> Int?)? = null, stepEveryMs: Long? = null, g: (Double) -> Triple<Double, Double, Double>) {
            val end = t + (secs * 1000).toLong()
            val start = t
            var nextStep = stepEveryMs?.let { start + 300 }
            var nextBeat = start
            while (t < end) {
                val (x, y, z) = g((t - start) / 1000.0)
                out += det.onAccel(t, x.toFloat(), y.toFloat(), z.toFloat())
                while (nextStep != null && nextStep <= t) { det.onStep(nextStep); nextStep += stepEveryMs!! }
                while (nextBeat <= t) { bpm?.invoke(nextBeat)?.let { det.onBpm(nextBeat, it) }; nextBeat += 1000 }
                while (nextTick <= t) { out += det.onTick(nextTick); nextTick += 1000 }
                t += 200
            }
        }
    }

    private fun wobble(s: Double, a: Double) = a * sin(s * 7.3)
    private val sitting: (Double) -> Triple<Double, Double, Double> = { s -> Triple(0.3 + wobble(s, 0.04), 0.8, 9.75 + wobble(s + 1, 0.05)) }
    private fun turnUp(over: Double): (Double) -> Triple<Double, Double, Double> = { s ->
        val f = (s / over).coerceIn(0.0, 1.0)
        Triple(0.3 + 0.2 * f, 0.8 + 8.9 * f, 9.75 - 8.75 * f)
    }
    private val walking: (Double) -> Triple<Double, Double, Double> = { s -> Triple(0.5, 9.7 + 2.5 * sin(s * 2 * Math.PI * 2), 1.0 + 0.8 * sin(s * 9.1)) }
    private val standingStill: (Double) -> Triple<Double, Double, Double> = { s -> Triple(0.5, 9.7 + wobble(s, 0.05), 1.0) }
    private val calm: (Long) -> Int = { 72 }

    private fun standUpAndWalk(tr: Trace, beatsAfter: (Long) -> Int?) {
        val turnAt = tr.t
        tr.run(2.0, beatsAfter, null, turnUp(2.0))
        tr.run(40.0, { t -> beatsAfter(t) }, 550, walking)
        assertTrue(tr.t > turnAt)
    }

    @Test fun aClearStandUpIsCountedWithItsJump() {
        val tr = Trace()
        tr.run(240.0, calm, null, sitting)
        val at = tr.t
        standUpAndWalk(tr) { t -> (72 + ((t - at) / 1000.0) * 2).roundToInt().coerceAtMost(95) }
        val ups = tr.out.filterIsInstance<StandUp>()
        assertEquals(tr.out.toString(), 1, ups.size)
        val u = ups.single()
        assertEquals(72, u.before)
        assertEquals(95, u.peak)
        assertEquals(23, u.jump)
        assertTrue(u.t in at..at + 3_000)
        assertTrue(tr.out.none { it is StandMiss })
    }

    @Test fun aPhonePickedUpFromATableIsAnUnclearTurn() {
        val tr = Trace()
        tr.run(240.0, calm, null) { s -> Triple(0.0, 0.0, 9.81 + wobble(s, 0.01)) } // flat on a table
        tr.run(2.0, calm, null) { s -> val f = (s / 2).coerceIn(0.0, 1.0); Triple(0.0, 6.0 * f, 9.81 - 2.1 * f) }
        tr.run(40.0, calm, 550) { s -> Triple(0.4 * sin(s * 3), 6.0 + 1.2 * sin(s * 12.6), 7.7) } // held tilted in a hand while walking
        assertTrue(tr.out.none { it is StandUp })
        assertEquals(listOf(StandWhy.TURN), tr.out.filterIsInstance<StandMiss>().map { it.why })
    }

    @Test fun bendingDownAndBackIsAnUnclearTurn() {
        val tr = Trace()
        tr.run(240.0, calm, null, sitting)
        // lean forward about 30 degrees and back over 4 seconds, then sit on
        tr.run(4.0, calm, null) { s -> val f = sin(Math.PI * (s / 4)).coerceAtLeast(0.0); Triple(0.3, 0.8 + 4.9 * f, 9.75 - 1.3 * f) }
        tr.run(40.0, calm, null, sitting)
        assertTrue(tr.out.none { it is StandUp })
        assertEquals(listOf(StandWhy.TURN), tr.out.filterIsInstance<StandMiss>().map { it.why })
    }

    @Test fun standingUpWithoutWalkingOffIsNotCounted() {
        val tr = Trace()
        tr.run(240.0, calm, null, sitting)
        tr.run(2.0, calm, null, turnUp(2.0))
        tr.run(40.0, { 88 }, null, standingStill)
        assertTrue(tr.out.none { it is StandUp })
        assertEquals(listOf(StandWhy.STEPS), tr.out.filterIsInstance<StandMiss>().map { it.why })
    }

    @Test fun aStepJustBeforeIsMovedBefore() {
        val tr = Trace()
        tr.run(240.0, calm, null, sitting)
        tr.det.onStep(tr.t - 20_000)
        standUpAndWalk(tr) { 90 }
        assertEquals(listOf(StandWhy.MOVED), tr.out.filterIsInstance<StandMiss>().map { it.why })
    }

    @Test fun bandGapsMeanNoBandReading() {
        val tr = Trace()
        tr.run(240.0, { t -> if ((t / 1000) % 3 == 0L) 72 else null }, null, sitting)
        standUpAndWalk(tr) { t -> if ((t / 1000) % 3 == 0L) 90 else null }
        assertTrue(tr.out.none { it is StandUp })
        assertEquals(listOf(StandWhy.BAND), tr.out.filterIsInstance<StandMiss>().map { it.why })
    }

    @Test fun aCarRideFindsNothing() {
        val tr = Trace()
        // bumps every 2 seconds never let the phone be still for 3 minutes
        tr.run(600.0, calm, null) { s -> val bump = if ((s * 5).roundToInt() % 10 == 0) 3.0 else 0.0; Triple(0.3, 0.8, 9.75 + bump) }
        // stopped at a light for 4 minutes, then off again: no turn, so not even a candidate
        tr.run(240.0, calm, null, sitting)
        tr.run(60.0, calm, null) { s -> val bump = if ((s * 5).roundToInt() % 10 == 0) 3.0 else 0.0; Triple(0.3, 0.8, 9.75 + bump) }
        assertEquals(emptyList<StandOut>(), tr.out)
    }

    @Test fun tooShortAStillSpellIsNotACandidate() {
        val tr = Trace()
        tr.run(120.0, calm, null, sitting) // 2 minutes only
        standUpAndWalk(tr) { 95 }
        assertEquals(emptyList<StandOut>(), tr.out)
    }

    @Test fun standLinesRoundTrip() {
        val u = StandUp(t0, 21, 70, 91)
        assertEquals(u, StandUp.parse(u.line()))
        val m = StandMiss(t0, StandWhy.BAND)
        assertEquals(m, StandMiss.parse(m.line()))
        assertNull(StandMiss.parse("$t0,NOPE"))
    }

    @Test fun dayJumpUsualAndMissCounts() {
        val day = { k: Int, h: Int -> LocalDate.of(2026, 12, 10).minusDays(k.toLong()).atTime(h, 0).atZone(zone).toInstant().toEpochMilli() }
        val stands = listOf(StandUp(day(0, 9), 20, 70, 90), StandUp(day(0, 15), 30, 70, 100), StandUp(day(1, 9), 18, 70, 88), StandUp(day(2, 9), 22, 70, 92), StandUp(day(3, 9), 26, 70, 96))
        assertEquals(25.0, Effort.dayJump(stands, LocalDate.of(2026, 12, 10), zone)!!, 0.0)
        assertEquals(22.0 to 3, Effort.usualJump(stands, LocalDate.of(2026, 12, 10), zone))
        assertNull(Effort.usualJump(stands.take(3), LocalDate.of(2026, 12, 10), zone))
        val miss = listOf(StandMiss(day(0, 10), StandWhy.TURN), StandMiss(day(0, 11), StandWhy.TURN), StandMiss(day(0, 12), StandWhy.BAND), StandMiss(day(1, 9), StandWhy.STEPS))
        assertEquals(listOf(StandWhy.TURN to 2, StandWhy.BAND to 1), Effort.missCounts(miss, LocalDate.of(2026, 12, 10), zone))
    }

    @Test fun standDayIsTheDaysAverageInTheHistory() {
        val a = LabResult(t0, EffortTests.STAND_KEY, 20.0)
        val b = LabResult(t0 + 3_600_000L, EffortTests.STAND_KEY, 30.0)
        val d = Instant.ofEpochMilli(t0).atZone(zone).toLocalDate()
        assertEquals(25.0, LabMetrics.byDay(listOf(a, b), zone)[d]!![EffortTests.STAND_KEY]!!, 0.0)
    }

    @Test fun batteryCostFromTwoHoursOffTheCharger() {
        val s = (0..18).map { BatSample(t0 + it * 600_000L, 90 - it, false) } // 1 % per 10 minutes for 3 hours
        val c = Effort.batteryCost(s)!!
        assertEquals(6.0, c.pctPerHour, 1e-9)
        assertEquals(3.0, c.hours, 1e-9)
        assertNull(Effort.batteryCost(s.take(12))) // under 2 hours
        // on the charger, or a gap over 20 minutes, does not count
        val mixed = s.mapIndexed { i, b -> if (i in 3..8) b.copy(plugged = true) else b }
        assertNull(Effort.batteryCost(mixed))
        assertEquals(BatSample(t0, 55, true), BatSample.parse(BatSample(t0, 55, true).line()))
    }

    // ---------------------------------------------------------------- Y7 sessions added afterwards

    @Test fun spanRules() {
        val hr = IntArray(1440) { if (it in 600..700) 120 else 0 }
        assertNotNull(AddLater.problem(620, 610, 1440, hr))
        assertNotNull(AddLater.problem(620, 623, 1440, hr))           // under 5 minutes
        assertNotNull(AddLater.problem(620, 1500, 1440, hr))          // past the day
        assertNotNull(AddLater.problem(620, 700, 650, hr))            // past now
        assertNotNull(AddLater.problem(0, 700, 1440, hr))             // too few readings
        assertNotNull(AddLater.problem(0, 1440, 1440, IntArray(1440) { 70 })) // over 12 hours
        assertNull(AddLater.problem(620, 660, 1440, hr))
    }

    @Test fun aSessionFromMinutes() {
        val hr = IntArray(1440)
        hr[597] = 70; hr[598] = 72; hr[599] = 71           // before
        for (m in 600 until 630) hr[m] = 120 + (m - 600) % 5 // during
        hr[630] = 100; hr[631] = 85; hr[632] = 73; hr[633] = 71; hr[634] = 70 // after
        val start = t0
        val r = AddLater.rec(start, hr, 600, 630, 1440, "a talk, long")!!
        assertEquals(start + 600 * 60_000L, r.t)
        assertEquals("a talk  long".replace("  ", " "), r.tag)
        assertEquals(60, r.stepS)
        assertEquals(30 * 60, r.durS)
        assertEquals(5 * 60, r.afterS)
        assertEquals(71, r.before)
        assertEquals(122, r.during)
        assertEquals(124, r.peak)
        assertEquals(80, r.after)
        assertEquals(3 * 60, r.backS) // the third minute after is within 5 bpm of the before
        assertEquals(3, r.nb)
        assertEquals(30, r.nd)
        assertEquals(38, r.curve.size)
        // it reads back as A10 keeps it
        val kept = LabResult(r.t, SessionTest.KEY, r.during.toDouble(), r.extra())
        assertEquals(r, SessionRec.of(LabResult.parse(kept.line())!!))
    }

    @Test fun aSessionAtTheStartOfTheDayHasNoBefore() {
        val hr = IntArray(1440) { if (it < 40) 110 else 0 }
        val r = AddLater.rec(t0, hr, 0, 20, 1440, "")!!
        assertEquals(0, r.nb)
        assertNull(r.before)
        assertEquals("session", r.tag)
        assertNull(r.backS)
    }

    @Test fun suggestTakesTheHighestHalfHour() {
        val hr = IntArray(1440) { if (it in 300..900) 80 else 0 }
        for (m in 500 until 530) hr[m] = 140
        assertEquals(500 to 530, AddLater.suggest(hr, 1440))
        assertEquals(720 to 750, AddLater.suggest(IntArray(1440), 1440))
    }

    // ---------------------------------------------------------------- Y7 a night's times corrected

    private fun ms(d: LocalDate, h: Int, m: Int) = d.atTime(h, m).atZone(zone).toInstant().toEpochMilli()
    private val wake = LocalDate.of(2026, 12, 6)
    private val night = Sleep(Instant.ofEpochMilli(ms(wake.minusDays(1), 23, 0)), Instant.ofEpochMilli(ms(wake, 7, 0)), 440, 80, 260, 100, 40)

    @Test fun aLongerNightCountsTheAddedTimeAsAwake() {
        val e = NightEdit(wake, ms(wake.minusDays(1), 22, 30), ms(wake, 7, 0), ms(wake.minusDays(1), 23, 0), ms(wake, 7, 0), t0)
        val r = NightEdits.apply(night, e, null)
        assertTrue(r.edited)
        assertEquals(510, r.sleep.inBed)
        assertEquals(440, r.sleep.asleep)
        assertEquals(70, r.sleep.awake)
        assertEquals(80, r.sleep.deep)
    }

    @Test fun aShorterNightScalesTheBandsMinutes() {
        val e = NightEdit(wake, ms(wake.minusDays(1), 23, 0), ms(wake, 6, 0), ms(wake.minusDays(1), 23, 0), ms(wake, 7, 0), t0)
        val r = NightEdits.apply(night, e, null)
        assertEquals(420, r.sleep.inBed)
        assertEquals(385, r.sleep.asleep) // 440 × 7/8
        assertEquals(35, r.sleep.awake)
        assertTrue(r.sleep.asleep <= r.sleep.inBed)
    }

    @Test fun stageRunsAreClippedToTheNewTimes() {
        val s0 = ms(wake.minusDays(1), 23, 0)
        val runs = listOf(
            StageRun(s0, s0 + 20 * 60_000L, 0), StageRun(s0 + 20 * 60_000L, s0 + 200 * 60_000L, 2),
            StageRun(s0 + 200 * 60_000L, s0 + 300 * 60_000L, 3), StageRun(s0 + 300 * 60_000L, s0 + 480 * 60_000L, 1),
        )
        val e = NightEdit(wake, s0 + 60 * 60_000L, s0 + 540 * 60_000L, s0, s0 + 480 * 60_000L, t0)
        val r = NightEdits.apply(night, e, runs)
        assertEquals(480, r.sleep.inBed)
        assertEquals(140, r.sleep.light)
        assertEquals(100, r.sleep.deep)
        assertEquals(180, r.sleep.rem)
        assertEquals(420, r.sleep.asleep)
        assertEquals(60, r.sleep.awake) // the hour after the band's night, with no stage
    }

    @Test fun anEditForANightTheBandChangedIsNotApplied() {
        val e = NightEdit(wake, ms(wake.minusDays(1), 22, 0), ms(wake, 7, 0), ms(wake.minusDays(1), 21, 0), ms(wake, 7, 0), t0)
        val r = NightEdits.apply(night, e, null)
        assertFalse(r.edited)
        assertEquals(night, r.sleep)
        assertEquals(e, NightEdit.parse(e.line()))
    }

    @Test fun nightRules() {
        val d = wake
        assertNotNull(NightEdits.problem(ms(d, 7, 0), ms(d.minusDays(1), 23, 0), d, zone))
        assertNotNull(NightEdits.problem(ms(d, 6, 30), ms(d, 7, 0), d, zone))                 // under an hour
        assertNotNull(NightEdits.problem(ms(d.minusDays(1), 13, 0), ms(d, 7, 0), d, zone))    // over 16 hours
        assertNotNull(NightEdits.problem(ms(d.minusDays(1), 11, 0), ms(d.minusDays(1), 14, 0), d, zone)) // before noon the day before
        assertNull(NightEdits.problem(ms(d.minusDays(1), 23, 0), ms(d, 7, 0), d, zone))
    }

    // ---------------------------------------------------------------- the hub

    @Test fun theTestsAreListedAndCreated() {
        assertTrue(EffortTests.create("threshold", LabEnv(), "") is ThresholdTest)
        assertNull(EffortTests.create("standday", LabEnv(), ""))
        assertNotNull(LabKinds.of("standday"))
        assertNotNull(LabKinds.of("addsession"))
        assertTrue("threshold" in LabTests.BAND)
        for (k in listOf(ThresholdTest.KEY, EffortTests.PAST_KEY, EffortTests.STAND_KEY)) assertNotNull(k, LabMetrics.byKey[k])
    }
}
