package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Critic round 8, C-174 (safety): "High while still" fires again for a still body in zone 3 or above, and C-163's own cases
 * stay quiet. Each case is fed the way BurnCtl.cues feeds [MoveGate] and [HeartWatch] each second. [OldGate] is the
 * 6b1a1ae0 gate copied as it was, so every "the finding" line is the red-first proof. Made-up values only.
 */
class R60_R8ATest {
    /** Made-up zones: age 40, resting 60, so zone 3 starts at 144 bpm. */
    private val zones = Zones(40, 60)
    private val high = AlertCfg(on = true, highStill = 110, floor = 40, zone = 0)
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8)

    /** The round-7 gate at 6b1a1ae0 (any beat at or over zone 3 counted as moving for 10 minutes). */
    private class OldGate {
        private var hardAt = Long.MIN_VALUE / 2
        fun moving(sec: Long, bpm: Int?, zones: Zones?, stepsOrRide: Boolean, measuring: Boolean, testing: Boolean): Boolean {
            if (bpm != null && bpm >= MoveGate.hardFrom(zones)) hardAt = sec
            return stepsOrRide || measuring || testing || sec - hardAt <= MoveGate.AFTER_S
        }
    }

    private inner class Alerts(val z: Zones?, val cfg: AlertCfg = high, val old: Boolean = false) {
        val gate = MoveGate()
        val oldGate = OldGate()
        val watch = HeartWatch()
        var s = 0L
        val got = ArrayList<Pair<Long, Cue>>()
        fun run(secs: Int, steps: Boolean = false, measuring: Boolean = false, testing: Boolean = false, bpm: (Int) -> Int) {
            for (i in 0 until secs) {
                val b = bpm(i)
                val moving = if (old) oldGate.moving(s, b, z, steps, measuring, testing) else gate.moving(s, b, z, steps, measuring, testing)
                watch.feed(s, b, moving, z, cfg)?.let { got += s to it }
                s++
            }
        }
        fun highs() = got.filter { it.second == Cue.HIGH_STILL }.map { it.first }
    }

    private val twoTwelveTwentyTwo = listOf(120L, 720L, 1320L)

    // ---------------------------------------------------------------- the new case: a still body in zone 3 or above

    @Test fun c174AStillBodyAt150155And180AlertsAt2_12And22Minutes() {
        for (bpm in listOf(150, 155, 180)) {
            assertEquals("the finding at $bpm: never", emptyList<Long>(), Alerts(zones, old = true).apply { run(30 * 60) { bpm } }.highs())
            assertEquals("still at $bpm", twoTwelveTwentyTwo, Alerts(zones).apply { run(30 * 60) { bpm } }.highs())
        }
    }

    @Test fun c174WithNoAgeSetEverythingFrom120UpAlerts() {
        for (bpm in listOf(120, 130, 150, 180)) {
            assertEquals("the finding at $bpm: never", emptyList<Long>(), Alerts(null, old = true).apply { run(30 * 60) { bpm } }.highs())
            assertEquals("no zones, still at $bpm", twoTwelveTwentyTwo, Alerts(null).apply { run(30 * 60) { bpm } }.highs())
        }
    }

    @Test fun c174AThresholdSetAtOrAboveZone3CanFire() {
        val cfg = high.copy(highStill = 160) // zone 3 starts at 144
        assertEquals("the finding: never", emptyList<Long>(), Alerts(zones, cfg, old = true).apply { run(30 * 60) { 165 } }.highs())
        assertEquals(twoTwelveTwentyTwo, Alerts(zones, cfg).apply { run(30 * 60) { 165 } }.highs())
    }

    @Test fun c174AWalkBelowZone3OpensNoWindowSoSittingAt150AlertsAt2Minutes() {
        // the user walks to the sofa at 100 bpm (steps, zone 1), then sits with a fast rhythm at 150
        val a = Alerts(zones).apply { run(300, steps = true) { 100 }; run(20 * 60) { 150 } }
        assertEquals(listOf(300L + 120L, 300L + 720L, 300L + 1320L).filter { it < 1500 }, a.highs())
    }

    // ---------------------------------------------------------------- the old good cases (C-163) still hold

    @Test fun c163TheRecoveryTestAfterAHardRunStaysQuiet() {
        fun session(a: Alerts) {
            a.run(300, steps = true) { 150 } // a hard run (zone 3)
            a.run(121, measuring = true) { 150 - it * 19 / 120 } // "stay still for 2 minutes", 150 to 131
            a.run(240) { 131 - it / 40 } // the result chimed; still standing, 131 easing to 125
        }
        assertEquals(emptyList<Long>(), Alerts(zones).also { session(it) }.highs())
        assertEquals(emptyList<Long>(), Alerts(null).also { session(it) }.highs())
        // the test after an effort in zone 2 (no zone-3 steps): the 10 minutes after the test itself are quiet too
        val zone2 = Alerts(zones).apply { run(300, steps = true) { 130 }; run(121, measuring = true) { 130 - it / 10 }; run(240) { 118 } }
        assertEquals(emptyList<Long>(), zone2.highs())
    }

    @Test fun c163ARunningHeartTestAndItsAfterMinutesStayQuiet() {
        val a = Alerts(zones).apply { run(5 * 60, testing = true) { 150 }; run(5 * 60) { 130 } }
        assertEquals(emptyList<Long>(), a.highs())
    }

    @Test fun c163AfterAHardRunTheCoolDownIsQuietForTenMinutesThenAStillHighRateAlerts() {
        // 5 min running at 150 (steps), then standing at 150 with no steps: quiet to 299 + 600, then 2 min
        val a = Alerts(zones).apply { run(300, steps = true) { 150 }; run(25 * 60) { 150 } }
        assertEquals(listOf(299L + 600L + 1L + 120L, 299L + 600L + 1L + 120L + 600L), a.highs())
    }

    @Test fun c163ARecordedSpinBikeAndACircuitStayQuiet() {
        val spin = Alerts(zones).apply { run(20 * 60, steps = true) { 150 }; run(10 * 60) { 150 - it * 40 / 600 }; run(300) { 98 } }
        assertEquals(emptyList<Long>(), spin.highs())
    }

    @Test fun c174TheWordsSayWhatStillMeans() {
        val (_, line) = BurnCtl.alertWords(Cue.HIGH_STILL, 150, high, sim = false)
        assertEquals("Over 110 for most of 2 minutes with no steps, ride or test · the band's live heart rate", line)
        val page = read("ClearHeart.kt")
        assertTrue(page.contains("\"Most of 2 minutes with no steps, ride or test\"") && !page.contains("\"For 2 minutes with no steps")) // round 10 C-180 wording
        assertTrue(page.contains("Your heart rate alone is never moving: record a spin bike or weights session to keep it quiet."))
        assertTrue("the old copy is gone", !page.contains("without moving or a hard effort"))
        for (f in listOf("LangHi.kt", "LangTe.kt", "LangUr.kt")) assertTrue(f, read(f).contains("Your heart rate alone is never moving"))
    }
}
