package app.small.airlive

import android.hardware.Sensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/** 4.14b fork A (Arcade.kt): X3-X7 on made-up heart readings, taps and motion traces (clean, noisy, nothing). */
class ArcadeTest {
    private val t0 = 1_700_000_000_000L
    /** Zones(35, 60)'s lower bounds of zones 1 to 5. */
    private val b = listOf(123, 135, 148, 160, 173)
    private val gN = 9.80665f

    private class Clock(var t: Long)

    private fun env(
        c: Clock,
        ui: UiState = UiState(),
        buzz: (LongArray) -> Unit = {},
        results: List<LabResult> = emptyList(),
        prefs: MutableMap<String, String> = mutableMapOf(),
    ) = LabEnv(
        ui = { ui }, now = { c.t }, buzz = buzz, results = { results },
        pref = { prefs[it] }, setPref = { k, v -> if (v == null) prefs.remove(k) else prefs[k] = v },
    )

    private fun value(rs: List<LabResult>, key: String): Double? = rs.firstOrNull { it.key == key }?.value

    // ---------------------------------------------------------------- shared

    @Test fun pauseClockLeavesPausesOut() {
        val k = PauseClock()
        k.start(1_000)
        assertEquals(4_000L, k.active(5_000))
        k.pause(5_000)
        assertTrue(k.paused)
        assertEquals(4_000L, k.active(20_000))
        k.resume(20_000)
        assertFalse(k.paused)
        assertEquals(6_000L, k.active(22_000))
        k.pause(22_000)
        k.pause(30_000) // a second press while paused changes nothing
        k.resume(32_000)
        assertEquals(7_000L, k.active(33_000))
    }

    @Test fun bestsHighLowAndNeither() {
        fun r(t: Long, k: String, v: Double) = LabResult(t, k, v, "")
        val rs = listOf(
            r(1, ArcadeKeys.PUNCHES, 70.0), r(2, ArcadeKeys.PUNCHES, 82.5), r(3, ArcadeKeys.PUNCHES, 80.0),
            r(1, ArcadeKeys.BEAT_GAP, 60.0), r(2, ArcadeKeys.BEAT_GAP, 45.0), r(3, ArcadeKeys.BEAT_GAP, 52.0),
            r(1, ArcadeKeys.PLANK_RISE, 12.0), r(2, ArcadeKeys.PLANK_RISE, 30.0),
        )
        assertEquals(82.5, ArcadeKeys.best(ArcadeKeys.PUNCHES, rs)!!.value, 1e-9)
        assertEquals(45.0, ArcadeKeys.best(ArcadeKeys.BEAT_GAP, rs)!!.value, 1e-9)
        assertNull(ArcadeKeys.best(ArcadeKeys.PLANK_RISE, rs))
        assertNull(ArcadeKeys.best(ArcadeKeys.SKIP_RATE, rs))
        assertTrue(ArcadeKeys.isNewBest(r(4, ArcadeKeys.PUNCHES, 83.0), rs))
        assertFalse(ArcadeKeys.isNewBest(r(4, ArcadeKeys.PUNCHES, 82.5), rs)) // equal is not new
        assertTrue(ArcadeKeys.isNewBest(r(4, ArcadeKeys.BEAT_GAP, 44.0), rs))
        assertFalse(ArcadeKeys.isNewBest(r(4, ArcadeKeys.BEAT_GAP, 46.0), rs))
        assertFalse(ArcadeKeys.isNewBest(r(4, ArcadeKeys.SKIP_RATE, 120.0), rs)) // a first run has nothing to beat
        assertFalse(ArcadeKeys.isNewBest(r(4, ArcadeKeys.PLANK_RISE, 40.0), rs)) // no better or worse
    }

    @Test fun bestLadderIsMostRungsThenShortestTime() {
        val rs = listOf(
            LabResult(1, ArcadeKeys.LADDER, 3.0, ""), LabResult(1, ArcadeKeys.LADDER_TIME, 400.0, ""),
            LabResult(2, ArcadeKeys.LADDER, 4.0, ""), LabResult(2, ArcadeKeys.LADDER_TIME, 520.0, ""),
            LabResult(3, ArcadeKeys.LADDER, 4.0, ""), LabResult(3, ArcadeKeys.LADDER_TIME, 480.0, ""),
            LabResult(4, ArcadeKeys.LADDER, 2.0, ""), LabResult(4, ArcadeKeys.LADDER_TIME, 200.0, ""),
        )
        val (best, time) = ArcadeKeys.bestLadder(rs)!!
        assertEquals(3L, best.t)
        assertEquals(480.0, time!!.value, 1e-9)
        assertNull(ArcadeKeys.bestLadder(emptyList()))
    }

    // ---------------------------------------------------------------- X3 heart ladder

    @Test fun ladderMath() {
        assertEquals(15, LadderMath.need(20))
        assertEquals(19, LadderMath.need(25))
        assertEquals(23, LadderMath.need(30))
        assertEquals(8, LadderMath.need(10))
        val p = LadderMath.plan(4)
        assertEquals(8, p.size)
        assertEquals(
            listOf(LadderRung(RungKind.CLIMB, 1), LadderRung(RungKind.DOWN, 0), LadderRung(RungKind.CLIMB, 2), LadderRung(RungKind.DOWN, 1)),
            p.take(4),
        )
        assertEquals(LadderRung(RungKind.DOWN, 3), p.last())
        assertEquals(2, LadderMath.plan(0).size)
        assertEquals(0, LadderMath.zoneOf(122, b))
        assertEquals(1, LadderMath.zoneOf(123, b))
        assertEquals(4, LadderMath.zoneOf(172, b))
        assertEquals(5, LadderMath.zoneOf(173, b))
        assertEquals("under zone 1", LadderMath.zoneWords(0))
        assertEquals("zone 3", LadderMath.zoneWords(3))
        // 15 of the last 20 seconds inside holds a rung; 14 does not; under 20 seconds never; only the last 20 count
        assertTrue(LadderMath.held(List(5) { false } + List(15) { true }, 20, 15))
        assertFalse(LadderMath.held(List(6) { false } + List(14) { true }, 20, 15))
        assertFalse(LadderMath.held(List(19) { true }, 20, 15))
        assertFalse(LadderMath.held(List(5) { true } + List(6) { false } + List(14) { true }, 20, 15))
    }

    @Test fun ladderArgRoundTrip() {
        val a = LadderArg(LadderMove.JACKS, 25, 4, b)
        assertEquals("jacks;25;4;123,135,148,160,173", a.arg())
        assertEquals(a, LadderArg.parse(a.arg()))
        assertEquals(LadderMove.SQUATS, LadderArg.parse("other;20;4;123,135,148,160,173")!!.move)
        assertNull(LadderArg.parse("squats;5;4;123,135,148,160,173"))
        assertNull(LadderArg.parse("squats;20;6;123,135,148,160,173"))
        assertNull(LadderArg.parse("squats;20;4;123,135,148,160"))
        assertNull(LadderArg.parse("squats;20;4;123,135,135,160,173"))
        assertNull(LadderArg.parse(""))
    }

    @Test fun ladderHoldGrowsWithTheFitnessTrend() {
        val today = LocalDate.of(2026, 3, 1)
        fun fit(v: Double?) = Fitness(42.0, v, null, null, null, 30)
        assertEquals(20, LadderMath.hold(fit(0.3), emptyList(), today).secs)
        assertEquals(25, LadderMath.hold(fit(0.5), emptyList(), today).secs)
        assertEquals(30, LadderMath.hold(fit(1.2), emptyList(), today).secs)
        assertEquals(30, LadderMath.hold(fit(3.0), emptyList(), today).secs) // 2 steps at most
        val falling = LadderMath.hold(fit(-0.8), emptyList(), today)
        assertEquals(20, falling.secs)
        assertTrue(falling.words, falling.words.contains("fell 0.8"))
        // no VO2 max trend: the resting heart rate over 8 weeks, falling 1.5 bpm a month
        val year = (0 until 56).map { i -> DayRec(today.minusDays(i.toLong()), rest = 60.0 + i * 1.5 / 28) }
        val h = LadderMath.hold(fit(null), year, today)
        assertEquals(25, h.secs)
        assertTrue(h.words, h.words.contains("resting heart rate fell 1.5 bpm"))
        assertEquals(20, LadderMath.hold(null, year.take(20), today).secs) // 20 days: too few
        val none = LadderMath.hold(null, emptyList(), today)
        assertEquals(20, none.secs)
        assertTrue(none.words, none.words.contains("no fitness trend yet"))
    }

    /** The ladder test: a band reading each active second ([hr] of the second; null = none) and a tick, [during] before
     *  each second's reading, and a pause of [pauseS] seconds (readings of 200 bpm, never counted) after second [pauseAt]. */
    private fun ladderRun(
        t: LadderTest, c: Clock, secs: Int, hr: (Int) -> Int?, pauseAt: Int = -1, pauseS: Int = 0, during: (Int) -> Unit = {},
    ): List<Boolean> {
        val pausedSeen = ArrayList<Boolean>()
        c.t = t0
        t.start(t0)
        var shift = 0L
        for (k in 1..secs) {
            c.t = t0 + k * 1000L + 500 + shift
            during(k)
            hr(k)?.let { t.onBpm(c.t, it, emptyList()) }
            t.onTick(c.t)
            if (k == pauseAt) {
                t.act("pause")
                for (p in 1..pauseS) { c.t += 1000; t.onBpm(c.t, 200, emptyList()); t.onTick(c.t); pausedSeen += t.view().paused }
                t.act("resume")
                shift += pauseS * 1000L
            }
        }
        return pausedSeen
    }

    /** Climb zone 1, breathe under it, climb zone 2 (with a 5-second slip above it), breathe down into zone 1. */
    private fun ladderHr(k: Int): Int = when (k) {
        in 1..20 -> 128
        in 21..40 -> 115
        in 41..60 -> if (k in 48..52) 150 else 140
        else -> 128
    }

    private fun steps(t: LadderTest): (Int) -> Unit = { k -> if (k % 2 == 0) t.onSensor(Sensor.TYPE_STEP_DETECTOR, k * 1_000_000_000L, floatArrayOf(1f)) }

    @Test fun ladderClimbsRungsWithAShortSlip() {
        val c = Clock(t0)
        val buzzes = ArrayList<LongArray>()
        val t = LadderTest(env(c, buzz = { buzzes += it }), LadderArg(LadderMove.STAIRS, 20, 2, b))
        assertEquals(Sensor.TYPE_STEP_DETECTOR, t.sensors.single())
        ladderRun(t, c, 80, ::ladderHr, during = steps(t))
        val v = t.view()
        assertTrue(t.done)
        assertEquals(
            listOf(
                RungDone(LadderRung(RungKind.CLIMB, 1), 20, 10), RungDone(LadderRung(RungKind.DOWN, 0), 40, 0),
                RungDone(LadderRung(RungKind.CLIMB, 2), 60, 10), RungDone(LadderRung(RungKind.DOWN, 1), 80, 0),
            ),
            v.steps,
        )
        assertEquals(2, v.rungs)
        assertEquals(60, v.timeS)
        assertEquals(20, v.repsAll) // steps in the breathe-downs are not counted
        assertNull(v.rung)
        assertEquals(80, v.trace.size)
        assertEquals(4, buzzes.size)
        val rs = t.results()
        assertEquals(2.0, value(rs, ArcadeKeys.LADDER)!!, 1e-9)
        assertEquals(60.0, value(rs, ArcadeKeys.LADDER_TIME)!!, 1e-9)
        assertEquals(1, rs.map { it.t }.toSet().size)
        assertTrue(rs[0].extra, rs[0].extra.contains("2 of 2 rungs") && rs[0].extra.contains("20 steps counted by the phone"))
    }

    @Test fun ladderSlipTooLongWaitsForTheWindow() {
        val c = Clock(t0)
        val t = LadderTest(env(c), LadderArg(LadderMove.SQUATS, 20, 1, b))
        // zone 1 with its first 6 seconds above it: 14 inside at second 20, 15 of the last 20 at second 21
        ladderRun(t, c, 30, { k -> if (k in 1..6) 140 else 128 })
        assertEquals(21, t.view().steps.first().atS)
    }

    @Test fun ladderPauseLeavesItsTimeOut() {
        val c = Clock(t0)
        val t = LadderTest(env(c), LadderArg(LadderMove.STAIRS, 20, 2, b))
        val paused = ladderRun(t, c, 80, ::ladderHr, pauseAt = 30, pauseS = 45, during = steps(t))
        assertTrue(paused.all { it })
        val v = t.view()
        assertEquals(listOf(20, 40, 60, 80), v.steps.map { it.atS })
        assertEquals(80, v.secs)
        assertEquals(60.0, value(t.results(), ArcadeKeys.LADDER_TIME)!!, 1e-9)
        assertFalse(v.paused)
    }

    @Test fun ladderQuitKeepsTheRungsHeld() {
        val c = Clock(t0)
        val t = LadderTest(env(c), LadderArg(LadderMove.SQUATS, 20, 4, b))
        ladderRun(t, c, 30, ::ladderHr)
        t.stop(c.t)
        assertTrue(t.done)
        val rs = t.results()
        assertEquals(1.0, value(rs, ArcadeKeys.LADDER)!!, 1e-9)
        assertEquals(20.0, value(rs, ArcadeKeys.LADDER_TIME)!!, 1e-9)
        assertTrue(rs[0].extra, rs[0].extra.contains("1 of 4 rungs"))
    }

    @Test fun ladderNoRungOrNoBandKeepsNothing() {
        val c = Clock(t0)
        val low = LadderTest(env(c), LadderArg(LadderMove.SQUATS, 20, 4, b))
        ladderRun(low, c, 60, { 100 })
        low.stop(c.t)
        assertNull(low.view().timeS)
        assertTrue(low.results().isEmpty())
        val none = LadderTest(env(c), LadderArg(LadderMove.SQUATS, 20, 4, b))
        ladderRun(none, c, 60, { null })
        assertNull(none.view().bpm)
        assertTrue(none.view().trace.all { it == null })
        none.stop(c.t)
        assertTrue(none.results().isEmpty())
    }

    @Test fun ladderNeverShowsAStaleReadingAsNow() {
        val c = Clock(t0)
        val t = LadderTest(env(c), LadderArg(LadderMove.SQUATS, 20, 4, b))
        ladderRun(t, c, 10, { k -> if (k == 1) 128 else null })
        assertEquals(List(6) { 128 } + List(4) { null }, t.view().trace)
        assertNull(t.view().bpm)
    }

    @Test fun ladderCountsJacksOnlyWhileClimbing() {
        val c = Clock(t0)
        val t = LadderTest(env(c), LadderArg(LadderMove.JACKS, 20, 2, b))
        assertEquals(Sensor.TYPE_ACCELEROMETER, t.sensors.single())
        assertEquals(20_000, t.rateUs)
        // two jumps a second: a 100 ms free fall, then a landing at 2.5 g
        ladderRun(t, c, 80, ::ladderHr, during = { k ->
            for (i in 0 until 50) {
                val off = (i * 20) % 500
                val g = when (off) { in 100 until 200 -> 0.2f; 200 -> 2.5f; else -> 1.0f }
                t.onSensor(Sensor.TYPE_ACCELEROMETER, (k * 1000L + i * 20) * 1_000_000L, floatArrayOf(0f, 0f, g * gN))
            }
        })
        val v = t.view()
        assertEquals(40, v.steps[0].reps)
        assertEquals(80, v.repsAll)
    }

    @Test fun ladderStairsWithoutAStepCounterSaysSo() {
        val c = Clock(t0)
        val t = LadderTest(env(c), LadderArg(LadderMove.STAIRS, 20, 2, b), stepSensor = false)
        assertEquals(0, t.sensors.size)
        assertEquals(40_000, LadderTest(env(c), LadderArg(LadderMove.SQUATS, 20, 2, b)).rateUs)
        ladderRun(t, c, 30, ::ladderHr)
        t.stop(c.t)
        assertFalse(t.view().counting)
        assertFalse(t.results()[0].extra.contains("counted by the phone"))
    }

    // ---------------------------------------------------------------- X4 beat tap

    /** A beat tap round, events every 20 ms to [toMs]: a band reading each second ([bpm] with [rr]; null = none), a strap
     *  beat gap ([strap] of the ms; null = none) and taps at [taps] (ms from the start). */
    private fun beatRun(
        t: BeatTapTest, c: Clock, toMs: Int, taps: Set<Int>, bpm: Int? = 75, rr: List<Int> = emptyList(), strap: (Int) -> Int? = { null },
    ) {
        c.t = t0
        t.start(t0)
        for (m in 0..toMs step 20) {
            c.t = t0 + m
            if (m % 1000 == 0) {
                bpm?.let { t.onBpm(c.t, it, rr) }
                strap(m)?.let { t.onStrap(c.t, 73, listOf(it)) }
                t.onTick(c.t)
            }
            if (m in taps) t.act("tap:${c.t}")
        }
    }

    /** Taps from 1 s with the gaps of [gaps] in turn, before the minute ends. */
    private fun tapsOf(vararg gaps: Int): Set<Int> {
        val out = linkedSetOf<Int>()
        var at = 1000
        var i = 0
        while (at < 60_000) { out += at; at += gaps[i % gaps.size]; i++ }
        return out
    }

    @Test fun beatMath() {
        val s = listOf(TapScore(1, 800, 800), TapScore(2, 760, 800), TapScore(3, 900, 800), TapScore(4, 800, 800), TapScore(5, 700, 800))
        assertEquals(40, BeatMath.medianGap(s))
        assertEquals(60, BeatMath.share(s))
        assertTrue(TapScore(1, 880, 800).within) // 10 % exactly
        assertFalse(TapScore(1, 881, 800).within)
        assertNull(BeatMath.medianGap(emptyList()))
        assertNull(BeatMath.share(emptyList()))
        assertEquals(800, BeatMath.heartMs(75))
        assertNull(BeatMath.smoothed(listOf(LabResult(1, "lab.repeat", 30.0, ""))))
        assertNotNull(BeatMath.smoothed(listOf(LabResult(1, "lab.repeat", 64.0, ""))))
    }

    @Test fun beatTapExactTaps() {
        val c = Clock(t0)
        val t = BeatTapTest(env(c))
        beatRun(t, c, 60_000, tapsOf(800))
        val v = t.view()
        assertTrue(t.done)
        assertFalse(v.stoppedEarly)
        assertEquals(74, v.taps)
        assertEquals(73, v.scores.size)
        assertEquals(BeatSrc.BAND_BPM, v.src)
        assertTrue(v.scores.all { it.heartMs == 800 })
        val rs = t.results()
        assertEquals(0.0, value(rs, ArcadeKeys.BEAT_GAP)!!, 1e-9)
        assertEquals(100.0, value(rs, ArcadeKeys.BEAT_SHARE)!!, 1e-9)
        assertTrue(rs[0].extra, rs[0].extra.contains("the band's heart rate") && !rs[0].extra.contains("smooths"))
    }

    @Test fun beatTapNoisyTaps() {
        val c = Clock(t0)
        val t = BeatTapTest(env(c))
        beatRun(t, c, 60_000, tapsOf(800, 760, 900, 800, 700))
        val v = t.view()
        assertEquals(74, v.scores.size)
        val rs = t.results()
        assertEquals(40.0, value(rs, ArcadeKeys.BEAT_GAP)!!, 1e-9) // 30 of 0 ms, 15 of 40 ms, 29 of 100 ms
        assertEquals(61.0, value(rs, ArcadeKeys.BEAT_SHARE)!!, 1e-9) // 45 of 74 within 10 %
    }

    @Test fun beatTapLeavesOutDoubleTapsAndLongGaps() {
        val c = Clock(t0)
        val t = BeatTapTest(env(c))
        beatRun(t, c, 10_000, setOf(1000, 1160, 1960, 4600, 5400))
        val v = t.view()
        assertEquals(5, v.taps)
        assertEquals(2, v.unscored) // 160 ms and 2640 ms
        assertEquals(listOf(800, 800), v.scores.map { it.tapMs })
    }

    @Test fun beatTapStrapAndBandGapsAreLabelled() {
        val c = Clock(t0)
        val strap = BeatTapTest(env(c))
        beatRun(strap, c, 60_000, tapsOf(800), strap = { 820 })
        assertEquals(BeatSrc.STRAP_RR, strap.view().src)
        val rs = strap.results()
        assertEquals(20.0, value(rs, ArcadeKeys.BEAT_GAP)!!, 1e-9)
        assertTrue(rs[0].extra, rs[0].extra.contains("the strap's beat gaps"))
        val band = BeatTapTest(env(c))
        beatRun(band, c, 60_000, tapsOf(800), rr = listOf(790))
        assertEquals(BeatSrc.BAND_RR, band.view().src)
        assertEquals(10.0, value(band.results(), ArcadeKeys.BEAT_GAP)!!, 1e-9)
        // the source is fixed at the first measured gap: a strap linked later is not mixed in
        val late = BeatTapTest(env(c))
        beatRun(late, c, 60_000, tapsOf(800), strap = { m -> if (m >= 10_000) 820 else null })
        assertEquals(BeatSrc.BAND_BPM, late.view().src)
        assertTrue(late.view().scores.all { it.heartMs == 800 })
    }

    @Test fun beatTapNotesTheBandsSmoothing() {
        val c = Clock(t0)
        val smooth = BeatTapTest(env(c, results = listOf(LabResult(t0 - 86_400_000L, "lab.repeat", 64.0, ""))))
        beatRun(smooth, c, 60_000, tapsOf(800))
        assertEquals(t0 - 86_400_000L, smooth.view().smoothAt)
        assertTrue(smooth.results()[0].extra.contains("the band smooths its number"))
        val plain = BeatTapTest(env(c, results = listOf(LabResult(t0 - 86_400_000L, "lab.repeat", 30.0, ""))))
        beatRun(plain, c, 60_000, tapsOf(800))
        assertNull(plain.view().smoothAt)
    }

    @Test fun beatTapKeepsNothingShortEarlyOrWithoutABand() {
        val c = Clock(t0)
        val few = BeatTapTest(env(c))
        beatRun(few, c, 60_000, setOf(1000, 1800, 2600, 3400, 4200, 5000))
        assertFalse(few.view().enough)
        assertTrue(few.results().isEmpty())
        val early = BeatTapTest(env(c))
        beatRun(early, c, 30_000, tapsOf(800))
        early.stop(c.t)
        assertTrue(early.view().stoppedEarly)
        assertTrue(early.results().isEmpty())
        val none = BeatTapTest(env(c))
        beatRun(none, c, 60_000, tapsOf(800), bpm = null)
        assertNull(none.view().src)
        assertEquals(73, none.view().unscored)
        assertTrue(none.results().isEmpty())
    }

    @Test fun beatTapPauseWaitsAndStartsANewGap() {
        val c = Clock(t0)
        val t = BeatTapTest(env(c))
        t.start(t0)
        var pausedMid = false
        for (m in 0..70_000 step 20) {
            c.t = t0 + m
            if (m % 1000 == 0) { t.onBpm(c.t, 75, emptyList()); t.onTick(c.t) }
            if (m == 20_000) t.act("pause")
            if (m == 25_000) pausedMid = t.view().paused
            if (m == 30_000) t.act("resume")
            if (m >= 1000 && (m - 1000) % 800 == 0) t.act("tap:${c.t}") // taps go on while paused: left out
        }
        val v = t.view()
        assertTrue(pausedMid)
        assertTrue(t.done)
        assertFalse(v.stoppedEarly)
        assertEquals(60, v.secs)
        assertEquals(74, v.taps) // 24 before the pause, 50 after
        assertEquals(72, v.scores.size) // no gap across the pause
        assertEquals(0.0, value(t.results(), ArcadeKeys.BEAT_GAP)!!, 1e-9)
    }

    // ---------------------------------------------------------------- X5 shadow boxing

    private fun punches(counter: PunchCounter, toMs: Int, base: FloatArray = floatArrayOf(0f, 0f, 0f), g: (Int) -> Float): Int {
        for (m in 0..toMs step 20) {
            val v = base.copyOf()
            v[0] += g(m) * gN
            counter.feed(m.toLong(), v[0], v[1], v[2])
        }
        return counter.punches
    }

    @Test fun punchCounterCleanNoisyAndNothing() {
        // clean: a 2 g push every 0.5 s from 0.5 s
        assertEquals(10, punches(PunchCounter(), 5_480) { m -> if (m >= 500 && m % 500 < 40) 2.0f else 0.1f })
        // two pushes 0.1 s apart are one punch (the stop at full reach)
        assertEquals(1, punches(PunchCounter(), 1_000) { m -> if (m in 500 until 540 || m in 600 until 640) 2.0f else 0.1f })
        // a long push is one punch until it falls back
        assertEquals(1, punches(PunchCounter(), 2_000) { m -> if (m in 500 until 1_500) 2.0f else 0.1f })
        // soft pushes under 1.5 g are not punches
        assertEquals(0, punches(PunchCounter(), 5_000) { m -> if (m % 500 < 40) 1.2f else 0.1f })
        // noise within ±0.3 g on each axis: nothing
        val rnd = Random(7)
        val noisy = PunchCounter()
        for (m in 0..10_000 step 20) noisy.feed(m.toLong(), (rnd.nextFloat() - 0.5f) * 0.6f * gN, (rnd.nextFloat() - 0.5f) * 0.6f * gN, (rnd.nextFloat() - 0.5f) * 0.6f * gN)
        assertEquals(0, noisy.punches)
        assertEquals(0, PunchCounter().punches)
    }

    @Test fun punchCounterTakesGravityOutOfTheMotionSensor() {
        val held = floatArrayOf(0f, 0f, gN)
        assertEquals(10, punches(PunchCounter(linear = false), 5_480, held) { m -> if (m >= 500 && m % 500 < 40) 2.0f else 0f })
        assertEquals(0, punches(PunchCounter(linear = false), 5_000, held) { 0f })
        // turning the phone a quarter turn over 2 seconds is not a punch
        val turn = PunchCounter(linear = false)
        for (m in 0..4_000 step 20) {
            val a = (Math.PI / 2 * (m.coerceAtMost(2_000) / 2_000.0)).toFloat()
            turn.feed(m.toLong(), gN * sin(a), 0f, gN * cos(a))
        }
        assertEquals(0, turn.punches)
    }

    @Test fun boxMathSchedule() {
        assertEquals(365, BoxMath.total(3))
        assertEquals(Triple(BoxPhase.READY, -1, 5), BoxMath.at(0, 3))
        assertEquals(Triple(BoxPhase.WORK, 0, 60), BoxMath.at(5, 3))
        assertEquals(Triple(BoxPhase.REST, 0, 60), BoxMath.at(65, 3))
        assertEquals(Triple(BoxPhase.WORK, 1, 60), BoxMath.at(125, 3))
        assertEquals(Triple(BoxPhase.DONE, 2, 0), BoxMath.at(365, 3))
        assertEquals(245, BoxMath.workFrom(2))
        assertEquals(305, BoxMath.workTo(2))
        val reads = listOf(1_000L to 150, 3_000L to 166, 9_000L to 140)
        assertEquals(166, BoxMath.peak(reads, 0, 5_000))
        assertEquals(140, BoxMath.near(reads, 10_000)) // the newest of the 5 s before
        assertNull(BoxMath.near(reads, 20_000))
        assertEquals(26, BoxMath.drop(166, 140))
        assertNull(BoxMath.drop(166, null))
    }

    /** Heart rate at active second [s] of 3 rounds: rising in the work to 160, 166 for 8 s of wrist lag, then down to 124. */
    private fun boxHr(s: Int): Int {
        val (ph, _, left) = BoxMath.at(s, 3)
        return when (ph) {
            BoxPhase.READY -> 100
            BoxPhase.WORK -> 124 + (60 - left) * 36 / 59
            BoxPhase.REST -> (60 - left).let { j -> if (j < 8) 166 else maxOf(124, 166 - (j - 8)) }
            BoxPhase.DONE -> 124
        }
    }

    /** A punch at 0.2 s of every wall second (and at 0.7 s too in round 2's work); readings every 20 ms. */
    private fun boxRun(t: BoxTest, c: Clock, toS: Int, band: Boolean = true, pause: IntRange? = null) {
        c.t = t0
        t.start(t0)
        for (m in 0..toS * 1000 step 20) {
            c.t = t0 + m
            val s = m / 1000
            if (pause != null && m == pause.first * 1000) t.act("pause")
            if (pause != null && m == pause.last * 1000) t.act("resume")
            if (m % 1000 == 0) { if (band) t.onBpm(c.t, boxHr(s), emptyList()); t.onTick(c.t) }
            val off = m % 1000
            val hit = off in 200 until 240 || (s in 125..184 && off in 700 until 740)
            t.onSensor(Sensor.TYPE_LINEAR_ACCELERATION, m * 1_000_000L, floatArrayOf((if (hit) 2.0f else 0.1f) * gN, 0f, 0f))
        }
    }

    @Test fun boxThreeRoundsPunchesPeaksAndDrops() {
        val c = Clock(t0)
        val buzzes = ArrayList<LongArray>()
        val t = BoxTest(env(c, buzz = { buzzes += it }), "3")
        assertEquals(Sensor.TYPE_LINEAR_ACCELERATION, t.sensors.single())
        boxRun(t, c, 365)
        assertTrue(t.done)
        val v = t.view()
        assertEquals(listOf(60, 120, 60), v.past.map { it.punches }) // only the work counts
        assertEquals(listOf(166, 166, 166), v.past.map { it.peak })
        assertEquals(listOf(42, 42, 42), v.past.map { it.drop })
        assertTrue(v.band)
        assertEquals(6, buzzes.size)
        val rs = t.results()
        assertEquals(80.0, value(rs, ArcadeKeys.PUNCHES)!!, 1e-9)
        assertEquals(42.0, value(rs, ArcadeKeys.BOX_DROP)!!, 1e-9)
        assertTrue(rs[0].extra, rs[0].extra.contains("punches 60 / 120 / 60"))
    }

    @Test fun boxQuitKeepsFullRoundsOnly() {
        val c = Clock(t0)
        val rest = BoxTest(env(c), "3")
        boxRun(rest, c, 90)
        rest.stop(c.t)
        val rs = rest.results()
        assertEquals(1, rs.size) // the drop needs the full minute after the round
        assertEquals(60.0, value(rs, ArcadeKeys.PUNCHES)!!, 1e-9)
        val mid = BoxTest(env(c), "3")
        boxRun(mid, c, 30)
        mid.stop(c.t)
        assertEquals(listOf(false), mid.view().past.map { it.full })
        assertEquals(25, mid.view().past.single().punches)
        assertTrue(mid.results().isEmpty())
    }

    @Test fun boxWithoutABandCountsPunchesOnly() {
        val c = Clock(t0)
        val t = BoxTest(env(c), "3")
        boxRun(t, c, 365, band = false)
        val v = t.view()
        assertFalse(v.band)
        assertNull(v.bpm)
        assertTrue(v.past.all { it.peak == null && it.drop == null })
        val rs = t.results()
        assertEquals(listOf(ArcadeKeys.PUNCHES), rs.map { it.key })
        assertTrue(rs[0].extra, rs[0].extra.contains("no band: punches only"))
    }

    @Test fun boxPauseHoldsTheRoundClock() {
        val c = Clock(t0)
        val t = BoxTest(env(c), "3")
        boxRun(t, c, 90, pause = 30..50)
        t.stop(c.t)
        val v = t.view()
        assertEquals(70, v.secs)
        assertEquals(60, v.past.first().punches) // punches while paused are not counted, the round still has its 60 seconds
        assertTrue(v.past.first().full)
    }

    // ---------------------------------------------------------------- X6 plank and wall-sit holds

    /** Gravity turned [deg] about the phone's side-to-side axis (sag) or its length (tilt), in m/s². */
    private fun sagBy(deg: Double) = doubleArrayOf(0.0, 9.81 * sin(Math.toRadians(deg)), 9.81 * cos(Math.toRadians(deg)))
    private fun tiltBy(deg: Double) = doubleArrayOf(9.81 * sin(Math.toRadians(deg)), 0.0, 9.81 * cos(Math.toRadians(deg)))
    private fun unsteady(m: Int) = tiltBy(if ((m / 100) % 2 == 0) 10.0 else -10.0)

    /** A hold: gravity every 100 ms ([g] of the ms) and a band reading each second ([hr] of the second; null = no band). */
    private fun holdRun(t: HoldTest, c: Clock, toMs: Int, g: (Int) -> DoubleArray, hr: ((Int) -> Int)? = { 80 + it / 2 }, type: Int = Sensor.TYPE_GRAVITY) {
        c.t = t0
        t.start(t0)
        for (m in 0..toMs step 100) {
            c.t = t0 + m
            if (m % 1000 == 0) hr?.let { t.onBpm(c.t, it(m / 1000), emptyList()) }
            val v = g(m)
            t.onSensor(type, m * 1_000_000L, floatArrayOf(v[0].toFloat(), v[1].toFloat(), v[2].toFloat()))
            if (m % 1000 == 0) t.onTick(c.t)
        }
    }

    @Test fun holdMathAngles() {
        assertEquals(-170.0, HoldMath.wrap(190.0), 1e-9)
        assertEquals(170.0, HoldMath.wrap(-190.0), 1e-9)
        val flat = doubleArrayOf(0.0, 0.0, 9.81)
        assertEquals(15.0, HoldMath.sag(flat, sagBy(15.0)), 1e-6)
        assertEquals(0.0, HoldMath.tilt(flat, sagBy(15.0)), 1e-6)
        assertEquals(-12.0, HoldMath.tilt(flat, tiltBy(-12.0)), 1e-6)
        assertEquals(0.0, HoldMath.sag(flat, tiltBy(-12.0)), 1e-6)
    }

    @Test fun plankSettlesNotesASagAndEndsOnATip() {
        val c = Clock(t0)
        val buzzes = ArrayList<LongArray>()
        val t = HoldTest(env(c, buzz = { buzzes += it }), "plank")
        assertEquals(Sensor.TYPE_GRAVITY, t.sensors.single())
        holdRun(t, c, 41_000, { m ->
            when {
                m < 1_500 -> unsteady(m)
                m in 20_000 until 23_000 -> sagBy(15.0)
                m >= 40_000 -> sagBy(60.0)
                else -> sagBy(0.0)
            }
        })
        assertTrue(t.done)
        val v = t.view()
        assertEquals(HoldEnd.TIPPED, v.ended)
        assertEquals(38, v.holdS) // from the first steady reading at 1.5 s to the tip at 40 s
        assertEquals(listOf(FormNote(FormKind.SAG, 18, 15)), v.notes)
        assertEquals(80, v.startBpm)
        assertEquals(100, v.peakBpm)
        assertEquals(20, v.rise)
        assertEquals(3, buzzes.size) // the start, the form note, the end
        val rs = t.results()
        assertEquals(38.0, value(rs, ArcadeKeys.PLANK)!!, 1e-9)
        assertEquals(20.0, value(rs, ArcadeKeys.PLANK_RISE)!!, 1e-9)
        assertTrue(rs[0].extra, rs[0].extra.contains("1 form note (sag at 0:18)") && rs[0].extra.contains("tipped past 45 degrees"))
    }

    @Test fun holdNotesATiltAndShowsLiveAngles() {
        val c = Clock(t0)
        val t = HoldTest(env(c), "plank")
        holdRun(t, c, 12_000, { m -> if (m in 5_000 until 8_000) tiltBy(-12.0) else sagBy(0.0) })
        val v = t.view()
        assertEquals(HoldPhase.HOLD, v.phase)
        assertEquals(listOf(FormKind.TILT), v.notes.map { it.kind })
        assertEquals(12, v.notes.single().deg)
        assertEquals(0.0, v.tilt!!, 1e-6)
        assertEquals(12, v.holdS)
        t.stop(c.t)
        assertEquals(HoldEnd.STOPPED, t.view().ended)
        assertEquals(12.0, value(t.results(), ArcadeKeys.PLANK)!!, 1e-9)
    }

    @Test fun holdKeepsNothingShortUnsettledOrStoppedEarly() {
        val c = Clock(t0)
        val short = HoldTest(env(c), "plank")
        holdRun(short, c, 9_000, { m -> if (m < 1_500) unsteady(m) else if (m >= 8_000) sagBy(60.0) else sagBy(0.0) })
        assertTrue(short.done)
        assertEquals(6, short.view().holdS)
        assertFalse(short.view().kept)
        assertTrue(short.results().isEmpty())
        val restless = HoldTest(env(c), "plank")
        holdRun(restless, c, 31_000, ::unsteady)
        assertTrue(restless.done)
        assertNotNull(restless.view().problem)
        assertTrue(restless.results().isEmpty())
        val early = HoldTest(env(c), "plank")
        holdRun(early, c, 1_000, ::unsteady)
        early.stop(c.t)
        assertTrue(early.view().problem!!.startsWith("Stopped before the hold started"))
        assertTrue(early.results().isEmpty())
    }

    @Test fun wallSitOnTheMotionSensorWithoutABand() {
        val c = Clock(t0)
        val t = HoldTest(env(c), "wallsit", gravity = false)
        assertEquals(Sensor.TYPE_ACCELEROMETER, t.sensors.single())
        holdRun(t, c, 20_000, { sagBy(0.0) }, hr = null, type = Sensor.TYPE_ACCELEROMETER)
        t.stop(c.t)
        val v = t.view()
        assertEquals(20, v.holdS)
        assertNull(v.rise)
        val rs = t.results()
        assertEquals(listOf(ArcadeKeys.WALL_SIT), rs.map { it.key })
        assertTrue(rs[0].extra, rs[0].extra.contains("no band: hold time only") && rs[0].extra.contains("smoothed"))
    }

    // ---------------------------------------------------------------- X7 skipping counter

    @Test fun skipMath() {
        val j = listOf(0L, 500L, 1_000L, 4_000L, 4_500L)
        assertEquals(3 to 1_500L, SkipMath.skipping(j))
        assertEquals(120.0, SkipMath.perMin(j)!!, 1e-9)
        assertNull(SkipMath.perMin(listOf(0L)))
        assertNull(SkipMath.perMin(listOf(0L, 5_000L)))
        assertEquals(125.0, SkipMath.per100(150.0, 120.0), 1e-9)
        assertEquals(listOf(3, 1, 1), SkipMath.blocks(listOf(0, 5, 9, 10, 25), 30))
        assertEquals(150.0 to 2, SkipMath.avgHr(listOf(1_000L to 140, 2_000L to 160, 9_000L to 100), 0, 5_000))
        assertNull(SkipRun(perMin = 120.0, avgHr = 150.0, hrReads = 9).per100)
        assertEquals(125.0, SkipRun(perMin = 120.0, avgHr = 150.0, hrReads = 10).per100!!, 1e-9)
    }

    /** Skipping: the motion sensor every 20 ms, a jump each 0.5 s while [skipping] (a 100 ms free fall, then a landing). */
    private fun skipRun(t: SkipTest, c: Clock, toMs: Int, skipping: (Int) -> Boolean, hr: Int? = 150, pause: IntRange? = null) {
        c.t = t0
        t.start(t0)
        for (m in 0..toMs step 20) {
            c.t = t0 + m
            if (pause != null && m == pause.first) t.act("pause")
            if (pause != null && m == pause.last) t.act("resume")
            if (m % 1000 == 0) { hr?.let { t.onBpm(c.t, it, emptyList()) }; t.onTick(c.t) }
            val g = if (!skipping(m)) 1.0f else when (m % 500) { in 100 until 200 -> 0.2f; 200 -> 2.5f; else -> 1.0f }
            t.onSensor(Sensor.TYPE_ACCELEROMETER, m * 1_000_000L, floatArrayOf(0f, 0f, g * gN))
        }
    }

    @Test fun skippingCountsJumpsAndLeavesStopsOut() {
        val c = Clock(t0)
        val t = SkipTest(env(c))
        skipRun(t, c, 20_000, { true })
        assertEquals(120, t.view().rateNow) // 20 jumps in the last 10 s
        val s = SkipTest(env(c))
        skipRun(s, c, 66_000, { m -> m < 30_000 || m in 35_000 until 65_000 })
        s.stop(c.t)
        val v = s.view()
        assertEquals(120, v.jumps)
        assertEquals(59_000L, v.skipMs) // the 5.5 s stop is left out
        assertEquals(120.0, v.perMin!!, 1e-9)
        assertEquals(58, v.hrReads) // C-45: the 29 + 29 readings while skipping; the 6 in the stop are left out
        assertEquals(125.0, v.per100!!, 1e-9)
        assertEquals(listOf(20, 20, 20, 10, 20, 20, 10), v.blocks)
        val rs = s.results()
        assertEquals(120.0, value(rs, ArcadeKeys.SKIP_RATE)!!, 1e-9)
        assertEquals(125.0, value(rs, ArcadeKeys.SKIP_BEATS)!!, 1e-9)
        assertTrue(rs[0].extra, rs[0].extra.contains("120 jumps; 0:59 of skipping") && rs[0].extra.contains("from 58 readings"))
    }

    @Test fun skippingPauseCountsNothing() {
        val c = Clock(t0)
        val t = SkipTest(env(c))
        skipRun(t, c, 30_000, { true }, pause = 10_000..15_000)
        t.stop(c.t)
        val v = t.view()
        assertEquals(25, v.secs)
        assertEquals(50, v.jumps) // 20 before, none in the 5 s pause, 30 after
    }

    @Test fun skippingWithoutABandOrTooShortOrNoise() {
        val c = Clock(t0)
        val nb = SkipTest(env(c))
        skipRun(nb, c, 40_000, { true }, hr = null)
        nb.stop(c.t)
        val rs = nb.results()
        assertEquals(listOf(ArcadeKeys.SKIP_RATE), rs.map { it.key })
        assertTrue(rs[0].extra, rs[0].extra.contains("no band: jumps only"))
        val short = SkipTest(env(c))
        skipRun(short, c, 10_000, { true })
        short.stop(c.t)
        assertFalse(short.view().enough)
        assertTrue(short.results().isEmpty())
        val rnd = Random(11)
        val noise = SkipTest(env(c))
        noise.start(t0)
        for (m in 0..30_000 step 20) noise.onSensor(Sensor.TYPE_ACCELEROMETER, m * 1_000_000L, floatArrayOf(0f, 0f, (0.8f + 0.4f * rnd.nextFloat()) * gN))
        noise.stop(t0 + 30_000)
        assertEquals(0, noise.view().jumps)
        assertTrue(noise.results().isEmpty())
    }

    // ---------------------------------------------------------------- the registry and the words

    @Test fun registryWiresTheGames() {
        assertEquals(listOf("ladder", "beattap", "shadowbox", "holds", "skipping"), ArcadeTests.KINDS.map { it.id })
        assertEquals(listOf("X3", "X4", "X5", "X6", "X7"), ArcadeTests.KINDS.map { it.idea })
        for (k in ArcadeTests.KINDS) {
            assertTrue(k.id, LabKinds.games.any { it.id == k.id })
            assertNotNull(k.id, LabKinds.of(k.id))
            assertNotNull(k.id, LabMetrics.byKey[k.key!!])
        }
        assertTrue(LabTests.BAND.containsAll(ArcadeTests.BAND))
        val c = Clock(t0)
        val e = env(c)
        assertTrue(LabTests.create("ladder", e, LadderArg(LadderMove.SQUATS, 20, 4, b).arg()) is LadderTest)
        assertNull(LabTests.create("ladder", e, "nonsense"))
        assertTrue(LabTests.create("beattap", e, "") is BeatTapTest)
        assertEquals(5, (LabTests.create("shadowbox", e, "5") as BoxTest).rounds)
        assertEquals(3, (LabTests.create("shadowbox", e, "4") as BoxTest).rounds)
        assertEquals(HoldMove.WALL_SIT, (LabTests.create("holds", e, "wallsit") as HoldTest).move)
        assertTrue(LabTests.create("skipping", e, "") is SkipTest)
        // a phone without the linear acceleration, gravity or step sensors gets the fallbacks
        val bare = env(c, ui = UiState(lab = LabUi(sensorTypes = setOf(Sensor.TYPE_ACCELEROMETER))))
        assertFalse((ArcadeTests.create("shadowbox", bare, "3") as BoxTest).linear)
        assertFalse((ArcadeTests.create("holds", bare, "plank") as HoldTest).gravity)
        assertEquals(0, ArcadeTests.create("ladder", bare, LadderArg(LadderMove.STAIRS, 20, 4, b).arg())!!.sensors.size)
    }

    @Test fun keptNumbersHaveDirectionsAndDaySets() {
        val keys = ArcadeMetrics.all.map { it.key }
        assertEquals(keys.size, keys.toSet().size)
        for (d in ArcadeMetrics.all) {
            assertTrue(d.key, d.key.startsWith("lab.") && d.lab && d.unit.isNotBlank())
            assertNotNull(d.key, LabMetrics.byKey[d.key])
            when (d.key) {
                in ArcadeKeys.LOWER_BETTER -> assertEquals(d.key, false, d.up)
                in ArcadeKeys.NEITHER -> assertNull(d.key, d.up)
                else -> assertEquals(d.key, true, d.up)
            }
        }
        assertTrue(keys.containsAll(ArcadeMetrics.BEST_HIGH + ArcadeMetrics.BEST_LOW))
        assertTrue(ArcadeMetrics.BEST_LOW.all { it in ArcadeKeys.LOWER_BETTER })
        assertTrue(ArcadeMetrics.BEST_HIGH.none { it in ArcadeKeys.LOWER_BETTER || it in ArcadeKeys.NEITHER })
        // the Games list shows each game's personal best as its highest: every game's own number is higher-is-better
        for (k in ArcadeTests.KINDS) assertTrue(k.id, k.key !in ArcadeKeys.LOWER_BETTER && k.key !in ArcadeKeys.NEITHER)
    }

    @Test fun proWordsOnly() {
        val texts = ArcadeTests.KINDS.flatMap { listOf(it.name, it.what, it.takes) } +
            ArcadeMetrics.all.flatMap { listOf(it.name, it.how) } +
            ArcadeText.NUMS.flatMap { it.whats + it.not + it.weak } + ArcadeText.PRIVACY + ArcadeText.FEATURES.keys +
            LadderMove.entries.flatMap { listOf(it.word, it.how) } + HoldMove.entries.map { it.where } +
            BeatSrc.entries.map { it.words } + HoldEnd.entries.map { it.words }
        val banned = Regex("\\b(scores?|scored|points?|levels?|combo|xp|lives|boss|coins?|trophy|trophies|stars?)\\b", RegexOption.IGNORE_CASE)
        for (s in texts) {
            assertFalse(s, s.contains('!'))
            assertNull(s, banned.find(s)?.value)
        }
        for (n in ArcadeText.NUMS) {
            assertTrue(n.id, n.not.endsWith('.') && n.weak.endsWith('.'))
            for (w in n.whats) assertTrue(w, ArcadeMetrics.all.any { "${it.name}, " == w })
        }
    }
}
