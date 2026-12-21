package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Critic round 10, C-180 (heart-alert class, older code: NB-3): High while still needed 2 minutes UNBROKEN at or over the
 * line, and Below a floor 60 s unbroken: one second on the other side, or a reading missing for 3 s (freshBpm null, a
 * contact flicker), started the count over. So an uneven fast rhythm clearly over the line (155-195 at a 160 line: 88 %
 * of seconds over) never alerted, nor a flat 150 losing a reading every 100 s. Now HIGH fires when the last 120 s hold at
 * least 100 fresh readings, none moving, 80 % of them at or over the line (LOW: 60 s, 50 readings, 80 % at or under the
 * floor); a missing reading never resets, moving does. Each case runs the REAL chain once a second, as Engine and
 * BurnCtl do (RecoveryDetector.feed/view -> MoveGate.live -> HeartWatch.feed), with null for a missing reading.
 * [Watch60d] is the 60d223ee high / low rule copied as it was: each "the finding" line is the red-first proof.
 * Made-up traces, seeded, after the round-10 code critic's (critic-code-tmp/r10/window_fix.py).
 */
class R60_R10ATest {
    /** Made-up zones: age 40, resting 60, so zone 3 starts at 144 bpm. */
    private val zones = Zones(40, 60)
    private val high = AlertCfg(on = true, highStill = 110, floor = 40, zone = 0)
    private val half = 30 * 60

    /** HeartWatch's high and low rules at 60d223ee: unbroken, a missing reading restarts them. */
    private class Watch60d {
        private var highFrom = -1L
        private var lowFrom = -1L
        private var lowSpent = false
        private var overFrom = -1L
        private val last = HashMap<Cue, Long>()
        fun feed(sec: Long, bpm: Int?, moving: Boolean, cfg: AlertCfg, asleep: Boolean): Cue? {
            if (bpm == null) { highFrom = -1; lowFrom = -1; overFrom = -1; return null }
            fun fire(c: Cue): Cue? { val l = last[c]; if (l != null && sec - l < 600) return null; last[c] = sec; return c }
            highFrom = if (bpm >= cfg.highStill && !moving) (if (highFrom < 0) sec else highFrom) else -1
            if (bpm <= cfg.floor) {
                overFrom = -1
                if (asleep) { lowSpent = true; lowFrom = -1 } else if (!lowSpent && lowFrom < 0) lowFrom = sec
            } else {
                lowFrom = -1
                if (overFrom < 0) overFrom = sec
                if (sec - overFrom >= HeartWatch.LOW_ENDS_S) lowSpent = false
            }
            if (highFrom >= 0 && sec - highFrom >= 120) fire(Cue.HIGH_STILL)?.let { highFrom = -1; return it }
            if (lowFrom >= 0 && sec - lowFrom >= 60) fire(Cue.LOW)?.let { lowFrom = -1; lowSpent = true; return it }
            return null
        }
    }

    /** One second at a time through the real detector, gate and watch; a null beat = no fresh reading that second. */
    private inner class Live(val z: Zones?, val cfg: AlertCfg = high, val old: Boolean = false) {
        val det = RecoveryDetector(MoveGate.hardFrom(z))
        val gate = MoveGate()
        val watch = HeartWatch()
        val w60 = Watch60d()
        var s = 0L
        val highs = ArrayList<Long>()
        val lows = ArrayList<Long>()

        fun run(secs: Int, steps: Boolean = false, asleep: Boolean = false, bpm: (Int) -> Int?) {
            for (i in 0 until secs) {
                val b = bpm(i)
                det.effortMin = MoveGate.hardFrom(z) // Engine: recovery.effortMin = z?.bounds?.get(2) ?: 120
                det.feed(s, b)
                val moving = gate.live(s, b, z, steps, det.view(s, b), testing = false)
                val c = if (old) w60.feed(s, b, moving, cfg, asleep) else watch.feed(s, b, moving, z, cfg, asleep)
                if (c == Cue.HIGH_STILL) highs += s
                if (c == Cue.LOW) lows += s
                s++
            }
        }
    }

    private fun still(trace: List<Int?>, cfg: AlertCfg = high, old: Boolean = false) = Live(zones, cfg, old).apply { run(trace.size) { trace[it] } }

    /** Each second an independent beat from [lo] to [hi]. */
    private fun uniform(lo: Int, hi: Int, seed: Long): List<Int> = Random(seed).let { r -> List(half) { lo + r.nextInt(hi - lo + 1) } }

    /** A rhythm around [mid] with spread [sd] and a [mem]-second memory (the critic's smooth()). */
    private fun smooth(mid: Double, sd: Double, mem: Int, seed: Long): List<Int> {
        val r = Random(seed)
        var x = mid
        val a = 1.0 / mem
        return List(half) { x += a * (mid + r.nextGaussian() * sd * sqrt(2.0 * mem - 1) - x); x.roundToInt() }
    }

    /** [trace] with no reading for 3 s every [every] s, from second [at] of each period. */
    private fun gaps(trace: List<Int>, every: Int, at: Int): List<Int?> = trace.mapIndexed { s, b -> if (s % every in at until at + 3) null else b }

    // ---------------------------------------------------------------- the new cases: most of the window, gaps tolerated

    @Test fun c180AnIrregular155To195RhythmAtA160LineAlerts() {
        val line = high.copy(highStill = 160)
        for (seed in 1L..5L) {
            val t = uniform(155, 195, seed)
            assertEquals("seed $seed, the finding: never (one beat under 160 restarts the 2 min)", emptyList<Long>(), still(t, line, old = true).highs)
            val now = still(t, line).highs
            assertEquals("seed $seed: 3 alerts in 30 min, $now", 3, now.size)
            assertTrue("never before 2 min", now.first() >= 120)
        }
    }

    @Test fun c180AnAfLike150Sd25RhythmAtTheDefault110Alerts3TimesIn30Min() {
        var before = 0
        for (seed in 1L..5L) {
            val t = smooth(150.0, 25.0, 3, seed)
            before += still(t, old = true).highs.size
            assertEquals("seed $seed", 3, still(t).highs.size)
        }
        assertTrue("the finding: fewer than 3 in some runs ($before of 15)", before < 15)
    }

    @Test fun c180AFlat150LosingAReadingFor3SecondsEvery100SecondsAlerts() {
        val t = gaps(List(half) { 150 }, 100, 50)
        assertEquals("the finding: never", emptyList<Long>(), still(t, old = true).highs)
        assertEquals(listOf(120L, 720L, 1320L), still(t).highs)
    }

    @Test fun c180ALowTraceUnderTheFloorLosingAReadingEvery50SecondsAlertsOnce() {
        val t = gaps(List(half) { 37 }, 50, 25)
        assertEquals("the finding: never", emptyList<Long>(), still(t, old = true).lows)
        assertEquals("once: one low stretch (C-164)", listOf(60L), still(t).lows)
    }

    // ---------------------------------------------------------------- stays quiet: the documented limit and the controls

    @Test fun c180TheFiled140To180AtA160LineStaysQuietAboutHalfOver() {
        for (seed in 1L..5L) assertEquals("seed $seed", emptyList<Long>(), still(uniform(140, 180, seed), high.copy(highStill = 160)).highs)
    }

    @Test fun c180Smooth105Sd5And100Sd8AtA110LineStayQuiet() {
        for (seed in 1L..5L) {
            assertEquals("105 ± 5, seed $seed", emptyList<Long>(), still(smooth(105.0, 5.0, 5, seed)).highs)
            assertEquals("100 ± 8, seed $seed", emptyList<Long>(), still(smooth(100.0, 8.0, 5, seed)).highs)
        }
    }

    // ---------------------------------------------------------------- old good cases through the same chain

    @Test fun c178OldGoodCaseAFlat150StillAlertsAt2_12And22Minutes() {
        assertEquals(listOf(120L, 720L, 1320L), still(List(half) { 150 }).highs)
        assertEquals(listOf(120L, 720L, 1320L), still(List(half) { 150 }, old = true).highs)
    }

    @Test fun c180OldGoodCaseTheWindowIsAFull2MinutesARiseAfterAQuietSpellAlerts2MinutesLater() {
        // 10 min at 100 (under the line), then 150: the alert 2 min after the rise, as before (never on the rise)
        val a = Live(zones).apply { run(600) { 100 }; run(600) { 150 } }
        assertEquals(listOf(720L), a.highs)
        assertEquals(listOf(720L), Live(zones, old = true).apply { run(600) { 100 }; run(600) { 150 } }.highs)
    }

    @Test fun c163OldGoodCaseMovingStillStartsTheWindowOverAndACoolDownStaysQuiet() {
        // a hard run (steps, zone 3), then standing at 150 with gaps: quiet to the run's 10 minutes (899), then 2 min
        val a = Live(zones).apply { run(300, steps = true) { 150 }; run(25 * 60) { s -> if (s % 100 in 50..52) null else 150 } }
        assertEquals(listOf(1020L, 1620L), a.highs)
        // walking at 150 (steps) for 20 min: never
        assertEquals(emptyList<Long>(), Live(zones).apply { run(20 * 60, steps = true) { 150 } }.highs)
        // the cool-down after a run: 150 down to 120 in a minute, then easing to 113 to 1,100 s (R60_R9ATest's session)
        val cool = Live(zones).apply { run(300, steps = true) { 150 }; run(60) { 150 - it / 2 }; run(740) { 120 - it / 100 } }
        assertEquals(emptyList<Long>(), cool.highs)
    }

    @Test fun c164OldGoodCasesOncePerLowStretchAndNoneAsleepWithGaps() {
        val cfg = AlertCfg(on = true, highStill = 110, floor = 50, zone = 0)
        val gap: (Int) -> Boolean = { it in 30..32 }
        val a = Live(null, cfg)
        a.run(120) { if (gap(it)) null else 48 } // awake under the floor: the alert at 60 s
        a.run(300) { 55 } // 5 min over it: the same stretch
        a.run(120) { if (gap(it)) null else 48 } // no second alert
        a.run(660) { 55 } // 11 min over the floor end the stretch
        a.run(120) { if (gap(it)) null else 48 } // a new stretch: its alert
        assertEquals(listOf(60L, 1260L), a.lows)
        // a stretch that began asleep runs on past the wake: a sleeping low, no alert
        val b = Live(null, cfg).apply { run(600, asleep = true) { if (gap(it % 100)) null else 47 }; run(1800) { if (gap(it % 100)) null else 48 } }
        assertEquals(emptyList<Long>(), b.lows)
        // a sleeping-hours night at 47-49 with gaps: none
        val c = Live(null, cfg).apply { run(2 * 3600, asleep = true) { if (gap(it % 100)) null else 47 + (it / 7) % 3 } }
        assertEquals(emptyList<Long>(), c.lows)
        // a low that sits mostly over the floor (half the readings under): no alert
        val d = Live(null, cfg).apply { run(600) { if (it % 2 == 0) 48 else 53 } }
        assertEquals(emptyList<Long>(), d.lows)
    }
}
