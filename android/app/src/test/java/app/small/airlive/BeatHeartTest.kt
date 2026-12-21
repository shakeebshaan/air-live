package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** G2 "Beating heart" (critic round 1 P-6): the cycle and the blood, BeatHeart.kt. */
class BeatHeartTest {

    /** Systole is 0.39 x sqrt(RR) seconds: a bigger share of the cycle as the rate rises, within 0.30..0.60. */
    @Test fun systoleTakesMoreOfTheCycleAsTheRateRises() {
        assertEquals(0.39f, BeatHeart.systoleShare(1.0f), 1e-4f) // 60 bpm
        assertEquals(0.39f / kotlin.math.sqrt(0.6f), BeatHeart.systoleShare(0.6f), 1e-4f) // 100 bpm
        assertEquals(0.60f, BeatHeart.systoleShare(0.4f), 1e-4f) // 150 bpm: clamped
        assertEquals(0.30f, BeatHeart.systoleShare(2.0f), 1e-4f) // 30 bpm: clamped
        var last = 0f
        for (bpm in 40..200 step 10) { val s = BeatHeart.systoleShare(60f / bpm); assertTrue("$bpm", s >= last); last = s }
    }

    /** The phases come in order through one cycle, and the valves follow them: lub at the beat, dub at the end of ejection. */
    @Test fun phasesAndValvesComeInOrder() {
        for (rr in floatArrayOf(1.2f, 0.857f, 0.4f)) {
            val sys = BeatHeart.systoleShare(rr)
            val seen = ArrayList<BeatPhase>()
            var f = 0f
            while (f < 1f) {
                val p = BeatHeart.phase(f, sys)
                if (seen.lastOrNull() != p) seen += p
                // inflow and outflow are never open together
                assertFalse("$rr $f", BeatHeart.inflowOpen(p) && BeatHeart.outflowOpen(p))
                f += 0.001f
            }
            assertEquals(BeatPhase.entries.toList(), seen)
            assertFalse(BeatHeart.inflowOpen(BeatHeart.phase(0f, sys))) // the beat: tricuspid and mitral shut
            assertTrue(BeatHeart.outflowOpen(BeatHeart.phase(sys * 0.5f, sys))) // ejection: pulmonary and aortic open
            assertFalse(BeatHeart.outflowOpen(BeatHeart.phase(sys + 0.001f, sys))) // dub: shut again
            assertTrue(BeatHeart.inflowOpen(BeatHeart.phase(0.95f, sys))) // the atrial kick fills through open inflow valves
            assertTrue(BeatHeart.atria(0.95f) > 0f && BeatHeart.atria(0.5f) == 0f)
            assertTrue(BeatHeart.ventricles(sys, sys) > 0.99f && BeatHeart.ventricles(0f, sys) < 0.01f)
        }
    }

    /** A valve swings between shut and open over a short span; it never jumps (no pop). */
    @Test fun valvesSwingNeverJump() {
        val sys = BeatHeart.systoleShare(0.857f)
        var f = 0f
        var lastIn = BeatHeart.inflowOpening(0f, sys); var lastOut = BeatHeart.outflowOpening(0f, sys)
        while (f < 1f) {
            val i = BeatHeart.inflowOpening(f, sys); val o = BeatHeart.outflowOpening(f, sys)
            assertTrue("in $f", kotlin.math.abs(i - lastIn) <= 0.0005f / BeatHeart.SWING + 1e-4f)
            assertTrue("out $f", kotlin.math.abs(o - lastOut) <= 0.0005f / BeatHeart.SWING + 1e-4f)
            lastIn = i; lastOut = o
            f += 0.0005f
        }
    }

    /** No beat = no cycle (a still heart); a late next beat holds the cycle before the end, never a beat the band did not report. */
    @Test fun noBeatWithoutAReading() {
        assertNull(BeatHeart.fraction(null, 0.8f))
        assertEquals(0.5f, BeatHeart.fraction(0.4f, 0.8f)!!, 1e-6f)
        assertEquals(0.999f, BeatHeart.fraction(3.0f, 0.8f)!!, 1e-6f)
        val b = BloodCells(100, floatArrayOf(0.3f, 0.3f), floatArrayOf(0.6f, 0.6f))
        val before = b.s.copyOf()
        b.step(0.5f, null, 0.39f, 1f)
        assertTrue(before.contentEquals(b.s))
    }

    /** The cell count stays the same, and no cell ever crosses a valve while it is shut: blood waits behind it. */
    @Test fun cellsNeverPassAShutValve() {
        val inAt = floatArrayOf(0.31f, 0.28f)
        val outAt = floatArrayOf(0.62f, 0.58f)
        val b = BloodCells(300, inAt, outAt)
        for (rr in floatArrayOf(1.0f, 0.4f)) {
            val sys = BeatHeart.systoleShare(rr)
            var t = 0f
            val dt = 1f / 60f
            while (t < 12f) {
                val f = (t % rr) / rr
                val p = BeatHeart.phase(f, sys)
                val was = b.s.copyOf()
                b.step(dt, f, sys, rr)
                for (i in 0 until b.n) {
                    val a = inAt[b.side[i]]; val o = outAt[b.side[i]]
                    val x = was[i]; val y = b.s[i]
                    if (y < x) continue // wrapped round the body or the lungs
                    if (!BeatHeart.inflowOpen(p)) assertFalse("crossed a shut inflow valve at $t", x < a && y >= a)
                    if (!BeatHeart.outflowOpen(p)) assertFalse("crossed a shut outflow valve at $t", x < o && y >= o)
                }
                assertEquals(300, b.s.size)
                t += dt
            }
        }
    }

    /** The blood moves further in the same time at 150 bpm than at 60. */
    @Test fun bloodFlowsFasterAsTheRateRises() {
        fun travel(rr: Float): Float {
            val b = BloodCells(200, floatArrayOf(0.3f, 0.3f), floatArrayOf(0.6f, 0.6f))
            val sys = BeatHeart.systoleShare(rr)
            var t = 0f; var sum = 0f
            while (t < 10f) {
                val was = b.s.copyOf()
                b.step(1f / 60f, (t % rr) / rr, sys, rr)
                for (i in 0 until b.n) sum += (b.s[i] - was[i]).let { if (it < 0f) it + 1f else it }
                t += 1f / 60f
            }
            return sum
        }
        val slow = travel(1.0f)
        val fast = travel(0.4f)
        assertTrue("$slow $fast", fast > slow * 1.8f)
    }

    /** A finger turns the heart up to about 35 degrees either way. */
    @Test fun aFingerTurnsItWithinLimits() {
        assertEquals(0.14f, HeartTurn.by(0f, 100f, 1000f), 1e-6f)
        assertEquals(HeartTurn.MAX, HeartTurn.by(0.5f, 900f, 1000f), 1e-6f)
        assertEquals(-HeartTurn.MAX, HeartTurn.by(-0.5f, -900f, 1000f), 1e-6f)
        assertEquals(1f, HeartTurn.x(1f, 0.5f, 0f), 1e-6f)
    }
}
