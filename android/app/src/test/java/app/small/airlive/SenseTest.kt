package app.small.airlive

import android.hardware.Sensor
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** 4.4 SENSE: the pure parts of C15-C21 on made-up readings (no phone, no band). */
class SenseTest {
    @After fun clear() { PhonePlace.reset(); SenseTests.beat = {} }

    private val g = GRAV.toFloat()

    // ---------------------------------------------------------------- C18 place

    @Test fun deskWhenFlatAndStill() {
        assertEquals(PhoneSpot.DESK, PlaceRules.classify(PlaceIn(0.1f, 0.2f, g, 2f, 120f, false)))
        // face down, covered and dark, perfectly still
        assertEquals(PhoneSpot.DESK, PlaceRules.classify(PlaceIn(0f, 0.1f, -g, 1.5f, 0f, true)))
        // propped on a stand in the light: still but not flat
        assertEquals(PhoneSpot.DESK, PlaceRules.classify(PlaceIn(0f, 7f, 6.8f, 2.5f, 200f, false)))
    }

    @Test fun pocketWhenCoveredAndDark() {
        assertEquals(PhoneSpot.POCKET, PlaceRules.classify(PlaceIn(0.5f, -9.6f, 1f, 40f, 0f, true)))
        // sitting: the phone lies along the thigh, but a pocket moves with breathing
        assertEquals(PhoneSpot.POCKET, PlaceRules.classify(PlaceIn(0.3f, 0.5f, 9.7f, 6f, 1f, true)))
        // no light sensor: covered is enough
        assertEquals(PhoneSpot.POCKET, PlaceRules.classify(PlaceIn(0.3f, 9.5f, 1f, 30f, null, true)))
    }

    @Test fun bagHandAndUnknown() {
        assertEquals(PhoneSpot.BAG, PlaceRules.classify(PlaceIn(3f, 4f, 8f, 25f, 2f, false)))
        assertEquals(PhoneSpot.HAND, PlaceRules.classify(PlaceIn(0.2f, 6f, 7.5f, 12f, 150f, false)))
        // a hand over the sensor in the light
        assertEquals(PhoneSpot.HAND, PlaceRules.classify(PlaceIn(0.2f, 6f, 7.5f, 12f, 150f, true)))
        // in free motion: cannot tell
        assertNull(PlaceRules.classify(PlaceIn(0f, 1f, 2f, 300f, 100f, false)))
        // neither light nor proximity: stillness alone
        assertEquals(PhoneSpot.DESK, PlaceRules.classify(PlaceIn(0f, 0f, g, 1f, null, null)))
        assertEquals(PhoneSpot.HAND, PlaceRules.classify(PlaceIn(0f, 5f, 8f, 20f, null, null)))
    }

    @Test fun trackerNeedsThreeSeconds() {
        val t = PlaceTracker()
        assertFalse(t.feed(PhoneSpot.HAND)); assertFalse(t.feed(PhoneSpot.HAND)); assertTrue(t.feed(PhoneSpot.HAND))
        assertEquals(PhoneSpot.HAND, t.place)
        assertFalse(t.feed(PhoneSpot.DESK)); assertFalse(t.feed(null)); assertFalse(t.feed(PhoneSpot.HAND)) // a bump and a gap
        assertFalse(t.feed(PhoneSpot.DESK)); assertFalse(t.feed(PhoneSpot.DESK)); assertTrue(t.feed(PhoneSpot.DESK))
        assertEquals(PhoneSpot.DESK, t.place)
    }

    @Test fun jitterInMilliG() {
        assertEquals(0f, Jitter.mg(FloatArray(20) { g }), 1e-4f)
        // ±0.1 m/s² square wave = 0.1 m/s² RMS = about 10.2 mg
        assertEquals(10.2f, Jitter.mg(FloatArray(20) { if (it % 2 == 0) g + 0.1f else g - 0.1f }), 0.1f)
    }

    @Test fun placeGoesStaleAfterTenSeconds() {
        PhonePlace.put(PhoneSpot.HAND, 1_000_000)
        assertEquals(PhoneSpot.HAND, PhonePlace.now(1_005_000))
        assertNull(PhonePlace.now(1_011_000))
        assertFalse(PhonePlace.blocksReps(1_005_000))
        PhonePlace.put(PhoneSpot.BAG, 1_020_000)
        assertTrue(PhonePlace.blocksReps(1_021_000))
        assertNotNull(PhonePlace.repWords(1_021_000))
        assertFalse(PhonePlace.blocksReps(1_040_000)) // stale: unknown counts
    }

    @Test fun deskSightingInsideTheStillStretch() {
        val t0 = 10_000_000L
        PhonePlace.put(PhoneSpot.HAND, t0)
        PhonePlace.put(PhoneSpot.DESK, t0 + 5_000)
        PhonePlace.put(PhoneSpot.DESK, t0 + 60_000)
        assertEquals("${t0 + 5_000},${t0 + 60_000}", PhonePlace.deskLine(t0 + 61_000))
        // still since just before it was laid down (activity reports lag a little)
        assertTrue(PhonePlace.onDeskThrough(t0 + 30_000, t0 + 3_600_000))
        // the still stretch began after the last desk sighting: the phone moved in between
        assertFalse(PhonePlace.onDeskThrough(t0 + 600_000, t0 + 3_600_000))
        // seen in a hand later: no longer on the desk
        PhonePlace.put(PhoneSpot.HAND, t0 + 120_000)
        assertFalse(PhonePlace.onDeskThrough(t0, t0 + 3_600_000))
        // a fresh process: only the kept line
        PhonePlace.reset()
        assertTrue(PhonePlace.onDeskThrough(t0 + 30_000, t0 + 3_600_000, "${t0 + 5_000},${t0 + 60_000}"))
        assertFalse(PhonePlace.onDeskThrough(t0 + 30_000, t0 + 3_600_000, null))
    }

    @Test fun repsPauseOnTheDesk() {
        fun squats(r: MotionReps, from: Long): Int {
            // 6 slow reps: ±0.3 g at 0.5 Hz for 12 s, 50 readings a second
            for (i in 0 until 600) { val t = from + i * 20L; r.feed(t, 1f + 0.3f * sin(2 * PI * 0.5 * i / 50.0).toFloat()) }
            return r.reps
        }
        val free = squats(MotionReps(), 0)
        assertTrue(free >= 4)
        PhonePlace.put(PhoneSpot.DESK, System.currentTimeMillis())
        assertEquals(0, squats(MotionReps(), 0))
        PhonePlace.put(PhoneSpot.POCKET, System.currentTimeMillis())
        assertEquals(free, squats(MotionReps(), 0))
    }

    @Test fun stillAlertWaitsForTheBandOnADesk() {
        val cfg = StillCfg().copy(on = true, minutes = 45, offFrom = 0, offTo = 0)
        val now = 50_000_000L
        val since = now - 50 * 60_000L
        PhonePlace.put(PhoneSpot.DESK, since + 10_000)
        val d = StillMath.decide(cfg, now, 600, since, Doing.STILL, null, null, false, false, false, false, 0L)
        assertEquals(Quiet.PHONE_DOWN, d.quiet)
        assertFalse(d.alert)
        // with the band's steps the alarm decides by them as before
        val e = StillMath.decide(cfg, now, 600, since, Doing.STILL, null, 4L, false, false, false, false, 0L)
        assertTrue(e.alert)
        // not on a desk: as before
        PhonePlace.reset()
        assertTrue(StillMath.decide(cfg, now, 600, since, Doing.STILL, null, null, false, false, false, false, 0L).alert)
    }

    @Test fun walkTestKeepsNothingOutOfAPocket() {
        fun walk(place: PhoneSpot): GaitRun {
            val clock = longArrayOf(1_000_000)
            val t = GaitTest(LabEnv(now = { clock[0] }))
            t.start(clock[0])
            for (i in 0 until 66 * 50) {
                val sec = i / 50.0
                clock[0] = 1_000_000 + (sec * 1000).toLong()
                val a = (GRAV + 3.0 * sin(2 * PI * 1.8 * sec) + 1.0 * sin(2 * PI * 0.9 * sec)).toFloat()
                t.onSensor(Sensor.TYPE_ACCELEROMETER, i * 20_000_000L, floatArrayOf(0f, a, 0f))
                if (i % 50 == 49) { PhonePlace.put(place, clock[0]); t.onTick(clock[0]) }
            }
            assertTrue(t.done)
            return t.view()
        }
        assertTrue(walk(PhoneSpot.HAND).problem!!.contains("not in a pocket"))
        assertFalse(walk(PhoneSpot.POCKET).problem.orEmpty().contains("not in a pocket"))
    }

    // ---------------------------------------------------------------- C15 metronome

    @Test fun cadenceFromTheLastTenSeconds() {
        val steps = (0 until 30).map { 1_000L + it * 375L } // 160 a minute
        assertEquals(160, SenseMath.cadence(steps, steps.last()))
        assertNull(SenseMath.cadence(steps.take(4), steps[3]))
        assertNull(SenseMath.cadence(steps, steps.last() + 20_000)) // stopped walking
    }

    @Test fun beatsPerStepAndSpeed() {
        assertEquals(0.9, SenseMath.beatsPerStep(144, 160)!!, 1e-9)
        assertNull(SenseMath.beatsPerStep(null, 160))
        assertNull(SenseMath.beatsPerStep(144, null))
        assertEquals(5.04, SenseMath.kmh(112, 0.75), 1e-9)
    }

    @Test fun clickTrackHoldsItsTempo() {
        val rate = 8_000
        val tick = SenseMath.tick(rate)
        val buf = ShortArray(rate * 60)
        SenseMath.fill(buf, 0, 165, rate, tick)
        // a beat = sound after a silence (the tick's own zero crossings are single samples)
        var onsets = 0
        var zeros = 1_000
        for (v in buf) { if (v != 0.toShort()) { if (zeros >= 20) onsets++; zeros = 0 } else zeros++ }
        assertEquals(165, onsets)
        // in chunks, the same samples
        val a = ShortArray(1000); val b = ShortArray(1000)
        SenseMath.fill(a, 12_345, 96, rate, tick)
        SenseMath.fill(b, 12_345, 96, rate, tick)
        assertTrue(a.contentEquals(b))
        val whole = ShortArray(2000); SenseMath.fill(whole, 12_345, 96, rate, tick)
        val second = ShortArray(1000); SenseMath.fill(second, 13_345, 96, rate, tick)
        assertTrue(whole.copyOfRange(1000, 2000).contentEquals(second))
    }

    @Test fun runSummaryLeavesTheFirstMinuteOut() {
        val secs = List(60) { 150 to 160 } + List(240) { 160 to 144 }
        val r = SenseMath.summary(1L, 160, secs)!!
        assertEquals(160, r.cadence)
        assertEquals(0.9, r.beatsPerStep, 1e-9)
        assertEquals(4, r.minutes)
        assertNull(SenseMath.summary(1L, 160, List(200) { 160 to 144 }))
        val runs = listOf(MetroRun(1, 160, 160, 0.95, 4), MetroRun(2, 170, 171, 0.88, 5), MetroRun(3, 180, 178, 0.80, 2))
        assertEquals(2L, SenseMath.easiest(runs)!!.at) // the 2-minute run is too short to count
        assertEquals(8, (1..12).fold(emptyList<MetroRun>()) { l, i -> SenseMath.keepRun(l, MetroRun(i.toLong(), 160, 160, 0.9, 4)) }.size)
        assertEquals(runs, MetroRun.list(MetroRun.join(runs)))
    }

    // ---------------------------------------------------------------- C19 stride

    @Test fun strideFromAWalk() {
        assertEquals(0.75, SenseMath.stride(400.0, 533)!!, 0.001)
        assertNull(SenseMath.stride(400.0, 90))
        assertNull(SenseMath.stride(400.0, 2000)) // 0.2 m: not a walk
        assertEquals(111_195.0, SenseMath.metres(0.0, 0.0, 1.0, 0.0), 10.0)
    }

    @Test fun gpsWalkSkipsBadFixesAndWander() {
        val w = GpsWalk()
        val dLat = 1.0 / 111_195.0 // a metre north
        assertTrue(w.feed(LabFix(0, 10.0, 20.0, 5f, null, null)))
        assertFalse(w.feed(LabFix(1_000, 10.0 + 1.4 * dLat, 20.0, 40f, null, null))) // poor accuracy
        assertTrue(w.feed(LabFix(2_000, 10.0 + 2.8 * dLat, 20.0, 5f, null, null)))
        assertFalse(w.feed(LabFix(3_000, 10.0 + 30 * dLat, 20.0, 5f, null, null))) // 27 m in a second
        assertFalse(w.feed(LabFix(4_000, 10.0 + 3.3 * dLat, 20.0, 5f, null, null))) // 0.5 m: standing
        for (i in 1..10) w.feed(LabFix(4_000L + i * 1_000, 10.0 + (2.8 + 1.4 * i) * dLat, 20.0, 5f, null, null))
        assertEquals(16.8, w.metres, 0.2)
    }

    // ---------------------------------------------------------------- C16 bed motion

    @Test fun tossesAfterQuietOnly() {
        val start = 1_000_000L
        val c = TossCounter(start)
        fun still(from: Long, s: Int) { for (i in 0 until s * 5) c.feed(from + i * 200L, 0f, 0f, g) }
        fun toss(at: Long) { c.feed(at, 0f, 0f, g); c.feed(at + 200, 0.8f, 0.3f, g - 0.5f); c.feed(at + 400, 0f, 0f, g) }
        still(start, 30)
        toss(start + 30_000) // inside the first minute: lying down
        assertEquals(0, c.total)
        still(start + 31_000, 60)
        toss(start + 91_000)
        assertEquals(1, c.total)
        toss(start + 93_000) // 2 s later: the same toss
        assertEquals(1, c.total)
        still(start + 94_000, 10)
        toss(start + 104_000)
        assertEquals(2, c.total)
        val n = c.night(start + 10 * 60_000)
        assertEquals(11, n.counts.size)
        assertEquals(2, n.counts[1])
        assertEquals(n, BedNight.parse(n.line()))
    }

    @Test fun nightBlocksAndEnds() {
        val zone = ZoneId.of("UTC")
        val start = LocalDate.of(2026, 1, 5).atTime(23, 0).atZone(zone).toInstant().toEpochMilli()
        val n = BedNight(start, start + 60 * 60_000L, IntArray(60) { if (it in 12..14) 1 else 0 })
        assertEquals(listOf(0, 3, 0, 0, 0, 0), n.blocks(start, 6).toList())
        assertEquals(listOf(0, 0, 3), n.blocks(start - 10 * 60_000L, 3).toList()) // a start before the night
        assertFalse(BedMath.ends(start, start + 8 * 3600_000L, zone))
        assertTrue(BedMath.ends(start, LocalDate.of(2026, 1, 6).atTime(LocalTime.NOON).atZone(zone).toInstant().toEpochMilli(), zone))
        assertTrue(BedMath.ends(start, start + 14 * 3600_000L, zone))
        val kept = (1..20).fold(emptyList<BedNight>()) { l, i -> BedMath.keep(l, BedNight(i * 1000L, i * 1000L + 1, IntArray(1))) }
        assertEquals(14, kept.size)
        assertEquals(n, BedMath.overlapping(listOf(n, BedNight(0, 60_000, IntArray(1))), start - 3600_000, start + 7200_000))
        assertNull(BedMath.overlapping(listOf(n), start + 2 * 3600_000, start + 9 * 3600_000))
    }

    @Test fun restlessBlocksAgainstTheBandsAwake() {
        val from = 0L
        val blocks = intArrayOf(0, 3, 0, 2, 1, 4)
        val awake = listOf(10 * 60_000L..14 * 60_000L, 52 * 60_000L..55 * 60_000L)
        assertEquals(2 to 3, BedMath.restlessAwake(blocks, from, awake))
        assertNull(BedMath.restlessAwake(intArrayOf(1, 0, 1), from, awake))
    }

    // ---------------------------------------------------------------- C20 shake

    @Test fun doubleShakeOnly() {
        val s = ShakeDetector()
        assertFalse(s.feed(0, 3f)); assertFalse(s.feed(20, 3.2f)) // one held peak
        assertFalse(s.feed(100, 1f))
        assertTrue(s.feed(500, 2.8f)) // the second peak within a second
        assertFalse(s.feed(600, 1f)); assertFalse(s.feed(700, 3f)); assertFalse(s.feed(800, 1f)); assertFalse(s.feed(900, 3f)) // within 3 s
        assertFalse(s.feed(5_000, 1f)); assertFalse(s.feed(5_100, 3f)); assertFalse(s.feed(5_200, 1f))
        assertFalse(s.feed(7_000, 3f)) // too far apart
        assertFalse(s.feed(7_100, 1f))
        assertTrue(s.feed(7_600, 3f))
    }

    // ---------------------------------------------------------------- C17 step test

    private fun env(clock: LongArray, buzzes: MutableList<LongArray> = mutableListOf()) = LabEnv(now = { clock[0] }, buzz = { buzzes.add(it) })

    @Test fun stepTestScoresTheMinuteAfter() {
        val beats = mutableListOf<Int?>()
        SenseTests.beat = { beats.add(it) }
        val clock = longArrayOf(0)
        val t = StepTest(env(clock))
        t.start(0)
        val stepEnd = StepTest.READY_S + StepTest.STEP_S
        for (s in 1..(stepEnd + StepTest.SIT_S)) {
            clock[0] = s * 1000L
            val bpm = when {
                s < StepTest.READY_S -> 80
                s < stepEnd -> 100 + (s - StepTest.READY_S) / 6
                else -> 128 - (s - stepEnd) / 2
            }
            t.onBpm(clock[0], bpm, emptyList())
            t.onTick(clock[0])
        }
        assertTrue(t.done)
        val v = t.view()
        assertEquals(StepPhase.DONE, v.phase)
        assertEquals(129, v.peak)
        assertEquals(60, v.covered)
        assertEquals((0 until 60).map { 128 - it / 2 }.average().roundToInt(), v.score)
        val r = t.results().single()
        assertEquals("lab.stepTest", r.key)
        assertEquals(96, beats.first())
        assertNull(beats.last())
    }

    @Test fun stepTestNeedsTheBandAfter() {
        val clock = longArrayOf(0)
        val t = StepTest(env(clock))
        t.start(0)
        for (s in 1..(StepTest.READY_S + StepTest.STEP_S + StepTest.SIT_S)) {
            clock[0] = s * 1000L
            if (s <= StepTest.READY_S + StepTest.STEP_S + 20) t.onBpm(clock[0], 120, emptyList())
            t.onTick(clock[0])
        }
        assertNull(t.view().score)
        assertTrue(t.view().problem!!.contains("only 26 seconds"))
        assertTrue(t.results().isEmpty())
        assertNull(StepTest.score(List(60) { if (it < 39) 100 else 0 }))
        assertEquals(100, StepTest.score(List(60) { if (it < 40) 100 else 0 }))
    }

    @Test fun stepTestStoppedEarlyKeepsNothing() {
        val clock = longArrayOf(0)
        val t = StepTest(env(clock))
        t.start(0)
        clock[0] = 30_000; t.onTick(clock[0])
        t.stop(clock[0])
        assertTrue(t.done)
        assertTrue(t.results().isEmpty())
        assertNotNull(t.view().problem)
    }

    // ---------------------------------------------------------------- C21 flip

    @Test fun flipStartsFaceDownAndEndsWhenLifted() {
        val clock = longArrayOf(0)
        val buzzes = mutableListOf<LongArray>()
        val t = FlipTest(env(clock, buzzes), "breathe")
        t.start(0)
        for (ms in 0..1_900 step 100) { clock[0] = ms.toLong(); t.feed(clock[0], -g, true) }
        assertEquals(FlipPhase.WAITING, t.view().phase) // under 2 s
        for (ms in 2_000..3_000 step 100) { clock[0] = ms.toLong(); t.feed(clock[0], -g, true) }
        assertEquals(FlipPhase.RUNNING, t.view().phase)
        val from = clock[0]
        for (s in 1..200) {
            clock[0] = from + s * 1000L
            t.onBpm(clock[0], if (s < 30) 74 else 66, emptyList())
            t.feed(clock[0], -g, true)
            t.onTick(clock[0])
        }
        assertEquals(FlipPhase.RUNNING, t.view().phase)
        val breaths = buzzes.count { it.contentEquals(longArrayOf(0, 40)) }
        assertEquals(20, breaths) // one every 10 s over 200 s
        // lift: 1 s of not face down
        val up = clock[0]
        for (ms in 100..1_200 step 100) { clock[0] = up + ms; t.feed(clock[0], 2f, false) }
        assertTrue(t.done)
        val v = t.view()
        assertEquals(74, v.bpmStart)
        assertEquals(66, v.bpmEnd)
        val r = t.results().single()
        assertEquals("lab.flip", r.key)
        assertEquals(3.3, r.value, 1e-9) // 201 s = 3.35 min, kept to 0.1 down
        assertTrue(r.extra.contains("74 to 66"))
    }

    @Test fun flipNeverDownOrTooShortKeepsNothing() {
        val clock = longArrayOf(0)
        val t = FlipTest(env(clock), "sit")
        t.start(0)
        clock[0] = 5_000; t.stop(clock[0])
        assertTrue(t.done)
        assertTrue(t.view().problem!!.contains("never laid"))
        assertTrue(t.results().isEmpty())
        val u = FlipTest(env(clock), "sit")
        for (ms in 0..3_000 step 100) { clock[0] = 10_000L + ms; u.feed(clock[0], -g, true) }
        for (ms in 3_100..20_000 step 100) { clock[0] = 10_000L + ms; u.feed(clock[0], -g, true) }
        for (ms in 20_100..21_500 step 100) { clock[0] = 10_000L + ms; u.feed(clock[0], 0f, false) }
        assertTrue(u.done)
        assertTrue(u.results().isEmpty())
        assertEquals(listOf(Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_PROXIMITY), u.sensors.toList())
    }

    // ---------------------------------------------------------------- wiring

    @Test fun registryAndMetricsMatchTheTestsList() {
        val env = LabEnv()
        assertTrue(SenseTests.create("steptest", env, "") is StepTest)
        assertTrue(SenseTests.create("flip", env, "sit") is FlipTest)
        assertNull(SenseTests.create("zonekeep", env, ""))
        for (id in SENSE_TEST_IDS) {
            val k = LabKinds.of(id)!!
            assertTrue(SenseMetrics.all.any { it.key == k.key })
            assertTrue(LabMetrics.byKey.containsKey(k.key))
        }
        assertTrue("steptest" in LabTests.BAND)
        assertFalse("flip" in LabTests.BAND)
    }

    @Test fun holdWordsName_eachRunningPart() {
        val off = UiState()
        assertNull(PhoneSense.holds(off))
        val on = UiState(out = OutUi(sense = SenseUi(metro = MetroUi(on = true, target = 170), bed = BedUi(on = true))))
        assertEquals("Step metronome 170 a minute · Bed motion", PhoneSense.holds(on))
        val pace = UiState(out = OutUi(sense = SenseUi(pace = PaceUi(calibrating = true))))
        assertEquals("Stride walk", PhoneSense.holds(pace))
    }

    @Test fun paceNumbers() {
        val p = PaceUi(strideM = 0.75, steps = 1000, cadence = 112)
        assertEquals(750.0, p.distM!!, 1e-9)
        assertEquals(5.04, p.kmh!!, 1e-9)
        assertNull(PaceUi(steps = 10).distM)
        assertTrue(abs(SenseMath.kmh(0, 0.7)) < 1e-9)
    }
}
