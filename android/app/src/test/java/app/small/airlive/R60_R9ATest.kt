package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Critic round 9, C-178 (alert class, left open by C-174): the automatic recovery test starts on the heart rate alone, so
 * on a still body with a fast rhythm that varies at all it measured again and again, and each time counted as moving for
 * 10 minutes: one "High while still" alert at 2 minutes, then none. Each case here runs the REAL chain once a second, as
 * Engine and BurnCtl do: [RecoveryDetector.feed] (effort line = zone 3's floor, as Engine's recovery.effortMin), its
 * [RecoveryDetector.view] (what BurnCtl reads as s.recov), [MoveGate.live] and [HeartWatch.feed]. No hand-set
 * `measuring`, and the heart traces vary (the round-9 critics' traces, made-up, seeded). [Gate793] is the 793a0f68 gate
 * copied as it was, so each "the finding" line is the red-first proof.
 */
class R60_R9ATest {
    /** Made-up zones: age 40, resting 60, so zone 3 starts at 144 bpm. */
    private val zones = Zones(40, 60)
    private val high = AlertCfg(on = true, highStill = 110, floor = 40, zone = 0)
    private val twoTwelveTwentyTwo = listOf(120L, 720L, 1320L)
    private val half = 30 * 60

    /** The gate at 793a0f68: the recovery test measuring (any, automatic too) counted as moving, and the 10 minutes after. */
    private class Gate793 {
        private var effortAt = Long.MIN_VALUE / 2
        private var testAt = Long.MIN_VALUE / 2
        fun live(sec: Long, bpm: Int?, zones: Zones?, stepsOrRide: Boolean, recov: RecoveryView?, testing: Boolean): Boolean {
            if (stepsOrRide && bpm != null && bpm >= MoveGate.hardFrom(zones)) effortAt = sec
            if (recov != null || testing) testAt = sec
            return stepsOrRide || recov != null || testing || sec - effortAt <= MoveGate.AFTER_S || sec - testAt <= MoveGate.AFTER_S
        }
    }

    /** One second at a time through the real detector, gate and watch. */
    private inner class Live(val z: Zones?, val cfg: AlertCfg = high, val old: Boolean = false) {
        val det = RecoveryDetector(MoveGate.hardFrom(z))
        val gate = MoveGate()
        val gate793 = Gate793()
        val watch = HeartWatch()
        var s = 0L
        val highs = ArrayList<Long>()
        var autoTests = 0
        var measured = 0
        private var was = false

        fun run(secs: Int, steps: Boolean = false, testing: Boolean = false, bpm: (Int) -> Int) {
            for (i in 0 until secs) {
                val b = bpm(i)
                det.effortMin = MoveGate.hardFrom(z) // Engine: recovery.effortMin = z?.bounds?.get(2) ?: 120
                det.feed(s, b)
                val v = det.view(s, b)
                if (v != null) { measured++; if (!was && v.auto) autoTests++ }
                was = v != null
                val moving = if (old) gate793.live(s, b, z, steps, v, testing) else gate.live(s, b, z, steps, v, testing)
                if (watch.feed(s, b, moving, z, cfg) == Cue.HIGH_STILL) highs += s
                s++
            }
        }

        /** The Recovery test button (Engine: recovery.start(now)). */
        fun press() = assertTrue("a fresh beat in the last 10 s", det.start(s - 1))
    }

    /** A still body's heart drifting around [mid] (sd about 5 bpm, or [step] per second), seeded. */
    private fun drift(mid: Double, seed: Long, step: Double = 1.5): List<Int> {
        val r = Random(seed)
        var x = mid
        return List(half) { x += -0.05 * (x - mid) + r.nextGaussian() * step; x.roundToInt() }
    }

    /** The finding with the 793a0f68 gate, the fix with this build's, on the same trace; every beat over the alert line. */
    private fun stillCase(name: String, trace: List<Int>, z: Zones? = zones, cfg: AlertCfg = high) {
        assertTrue("$name: every beat at or over ${cfg.highStill}", trace.all { it >= cfg.highStill })
        val old = Live(z, cfg, old = true).apply { run(trace.size) { trace[it] } }
        assertTrue("$name: the automatic test starts on the heart rate alone", old.autoTests > 0)
        assertEquals("$name, the finding: one alert, then none", listOf(120L), old.highs)
        val now = Live(z, cfg).apply { run(trace.size) { trace[it] } }
        assertEquals("$name: alerts at 2, 12 and 22 min", twoTwelveTwentyTwo, now.highs)
    }

    // ---------------------------------------------------------------- the new case: a still, uneven fast heart alerts again

    @Test fun c178AFlat150StillAlertsAt2_12And22MinutesAsBefore() {
        // the round-8 case, now through the real detector: a flat trace never dips, so no automatic test starts
        val flat = Live(zones).apply { run(half) { 150 } }
        assertEquals(0, flat.autoTests)
        assertEquals(twoTwelveTwentyTwo, flat.highs)
    }

    @Test fun c178A150Plus5WaveAlertsAgainAndAgain() {
        stillCase("150 ± 5, a 60-s wave", List(half) { (150 + 5 * sin(2 * PI * it / 60)).roundToInt() })
    }

    @Test fun c178A150DriftAlertsAgainAndAgain() {
        for (seed in 1L..3L) stillCase("150 drifting, seed $seed", drift(150.0, seed))
    }

    @Test fun c178A165DriftAlertsAgainAndAgain() {
        stillCase("165 drifting", drift(165.0, 8, step = 2.0))
    }

    @Test fun c178AnIrregular130To180RhythmAlertsAgainAndAgain() {
        val r = Random(7)
        stillCase("irregular 130-180 each second", List(half) { 130 + r.nextInt(51) })
    }

    @Test fun c178With135AndNoAgeSetAlertsAgainAndAgain() {
        // no zones: the effort line and zone 3 are 120 bpm
        stillCase("135 drifting, no age", drift(135.0, 10), z = null)
    }

    @Test fun c178AThresholdAtOrOverZone3FiresOnAnIrregularRhythmOverIt() {
        val r = Random(11)
        stillCase("160 line, irregular 160-190", List(half) { 160 + r.nextInt(31) }, cfg = high.copy(highStill = 160))
    }

    @Test fun c178ControlUnderZone3NoTestStartsAndItAlertedBeforeToo() {
        val t = drift(130.0, 9)
        val old = Live(zones, old = true).apply { run(half) { t[it] } }
        assertEquals(0, old.autoTests)
        assertEquals(twoTwelveTwentyTwo, old.highs)
        assertEquals(twoTwelveTwentyTwo, Live(zones).apply { run(half) { t[it] } }.highs)
    }

    // ---------------------------------------------------------------- the old good cases (C-163) through the same chain

    @Test fun c163ARunsCoolDownStaysQuietItsAutomaticTestCounts() {
        // a hard run (zone 3, steps) to 299; the user stops: 150 down to 120 in a minute (the automatic test measures it), then
        // stands about, 120 easing to 113, to 1,100 s: past the run's own 10 minutes (899), inside the test's (it ends at
        // 420, so 1,020) + 2 min. Without the test counting, the alert would come at 1,020.
        fun session(a: Live) {
            a.run(300, steps = true) { 150 }
            a.run(60) { 150 - it / 2 }
            a.run(740) { 120 - it / 100 }
        }
        for (z in listOf(zones, null)) {
            val a = Live(z).also { session(it) }
            assertTrue("the cool-down starts the automatic test", a.autoTests > 0)
            assertEquals("cool-down, zones $z", emptyList<Long>(), a.highs)
        }
    }

    @Test fun c163HisRecoveryTestAfterAZone2EffortStaysQuiet() {
        val a = Live(zones)
        a.run(300, steps = true) { 130 } // a brisk walk in zone 2 (no zone-3 steps: no effort window)
        a.press() // "stay still for 2 minutes"
        a.run(121) { 130 - it / 10 }
        a.run(240) { 118 } // the result chimed; still standing
        assertTrue("their own test measured: ${a.measured} s", a.measured >= 110)
        assertEquals(emptyList<Long>(), a.highs)
    }

    @Test fun c163HisRecoveryTestSittingWithAFastRateCountsAsHisTest() {
        // the user presses Recovery test while sitting at 150 (no movement): their test is theirs to run, quiet while it runs and after
        val a = Live(zones)
        a.run(20) { 150 }
        a.press()
        a.run(121) { 150 - it / 12 }
        a.run(300) { 140 }
        assertEquals(emptyList<Long>(), a.highs)
    }

    @Test fun c163AHeartTestStaysQuietWhateverTheRate() {
        val a = Live(zones).apply { run(5 * 60, testing = true) { 150 + (it % 7) - 3 }; run(5 * 60) { 130 } }
        assertEquals(emptyList<Long>(), a.highs)
    }

    @Test fun c178AfterARunAStillUnevenFastRateAlertsOnceTheWindowsEnd() {
        // 5 min running at 150, then sitting with a 150 ± 4 rhythm for 25 min: quiet after the run (its window and an
        // automatic test that began inside it), then the alerts come back every 10 minutes
        val r = Random(5)
        val a = Live(zones).apply { run(300, steps = true) { 150 }; run(25 * 60) { 146 + r.nextInt(9) } }
        val first = a.highs.firstOrNull()
        assertTrue("alerts again: ${a.highs}", first != null)
        // never inside the run's 10 minutes (to 299 + 600) + 2 min; at the latest: an automatic test that began at the
        // window's end (it measures at most 120 s), its 10 minutes, then 2 min
        assertTrue("first at $first", first!! >= 299 + 600 + 120 && first <= 299 + 600 + 120 + 600 + 121)
        assertEquals("then every 10 minutes", a.highs.zipWithNext { x, y -> y - x }.distinct().ifEmpty { listOf(600L) }, listOf(600L))
        assertTrue("the 793a0f68 gate: none at all", Live(zones, old = true).apply {
            val r2 = Random(5); run(300, steps = true) { 150 }; run(25 * 60) { 146 + r2.nextInt(9) }
        }.highs.isEmpty())
    }
}
