package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

/** 3.0 A1 heart zones and A2 the recovery test. */
class ZonesTest {
    @Test fun karvonenZones() {
        val z = Zones(35, 58) // max 185, reserve 127
        assertEquals(185, z.max)
        assertEquals(listOf(122, 134, 147, 160, 172), z.bounds) // 58 + 50/60/70/80/90 % of 127, rounded
        assertEquals(0, z.zoneOf(121))
        assertEquals(1, z.zoneOf(122))
        assertEquals(3, z.zoneOf(150))
        assertEquals(5, z.zoneOf(172))
        assertEquals(5, z.zoneOf(200))
        assertEquals(50, z.hrr(122) - 0) // 64/127 = 50 %
        assertEquals(100, z.hrr(185))
    }

    @Test fun zonesOnlyWhenBothKnownAndSane() {
        assertNull(Zones.of(null, 60))
        assertNull(Zones.of(35, null))
        assertNull(Zones.of(5, 60))
        assertNull(Zones.of(35, 140))
        assertNull(Zones.of(95, 100)) // max 125 is too close to resting
        assertNotNull(Zones.of(35, 60))
    }

    @Test fun minutesPerZone() {
        val z = Zones(35, 58)
        val m = Zones.minutes(listOf(60, null, 125, 150, 150, 180, null), z)
        assertEquals(listOf(1, 1, 0, 2, 0, 1), m.toList())
    }

    /** Warm-up at 95, 3 minutes hard at 160, then an exponential fall of 30 bpm in the first minute. */
    private fun effort(rest: Int = 90): List<Int> {
        val out = ArrayList<Int>()
        repeat(60) { out += rest }
        repeat(30) { out += 95 + it * 2 }
        repeat(180) { out += 158 + (it % 5) }
        // peak 162 at the end, then the fall: about -30 at 60 s, -44 at 120 s
        repeat(200) { s -> out += (118 + 44 * exp(-s / 45.0)).roundToInt() }
        return out
    }

    @Test fun findsTheEffortsEndAndMeasuresTheDrop() {
        val d = RecoveryDetector(effortMin = 140)
        var r: RecoveryResult? = null
        effort().forEachIndexed { i, bpm -> d.feed(1_000L + i, bpm)?.let { r = it } }
        val res = r!!
        assertTrue(res.auto)
        assertTrue("peak ${res.peak}", res.peak in 160..162)
        // t0 = the highest reading of the last 20 s before the fall: drop at 60 s about 162 - (118 + 44e^(-60/45+~2/45))
        assertTrue("drop60 ${res.drop60}", abs(res.drop60 - 32) <= 4)
        assertTrue("drop120 ${res.drop120}", abs(res.drop120 - 41) <= 4)
        assertTrue(res.drop120 > res.drop60)
        assertEquals(RecoveryDetector.Phase.WATCH, d.phase)
    }

    @Test fun aShortBurstIsNoEffort() {
        val d = RecoveryDetector(effortMin = 140)
        val stream = List(60) { 90 } + List(60) { 160 } + List(200) { 100 }
        assertTrue(stream.mapIndexedNotNull { i, b -> d.feed(i.toLong(), b) }.isEmpty())
        assertEquals(RecoveryDetector.Phase.WATCH, d.phase)
    }

    @Test fun effortGoingOnAgainIsNotAnEnd() {
        val d = RecoveryDetector(effortMin = 140)
        var sec = 0L
        repeat(150) { d.feed(sec++, 160) }
        repeat(5) { d.feed(sec++, 150) } // a dip of 10: looks like an end
        assertEquals(RecoveryDetector.Phase.MEASURE, d.phase)
        repeat(5) { d.feed(sec++, 166) } // back above the peak: the effort went on
        assertEquals(RecoveryDetector.Phase.EFFORT, d.phase)
    }

    @Test fun theButtonMeasuresFromNowAndAGapCancels() {
        val d = RecoveryDetector()
        var sec = 0L
        repeat(10) { d.feed(sec++, 130 + it) }
        assertTrue(d.start(sec))
        assertEquals(139, d.peak)
        assertFalse(d.auto)
        var r: RecoveryResult? = null
        repeat(125) { i -> d.feed(sec++, 139 - i / 4)?.let { r = it } }
        // t0 = 9 s (139 bpm); at 69 s the newest readings are 125 (i/4 = 14), at 129 s 110
        assertEquals(14, r!!.drop60)
        assertEquals(29, r!!.drop120)
        // a gap of 20 s without a beat cancels a running test
        val e = RecoveryDetector()
        repeat(5) { e.feed(it.toLong(), 120) }
        assertTrue(e.start(5))
        e.feed(26, 110)
        assertEquals(RecoveryDetector.Phase.WATCH, e.phase)
        assertFalse(RecoveryDetector().start(100)) // no beat yet: nothing to measure from
    }

    @Test fun resultsRoundTrip() {
        val r = RecoveryResult(1_765_000_000L, 171, 28, 47, true)
        assertEquals(r, RecoveryResult.parse(r.line()))
        assertNull(RecoveryResult.parse("garbage"))
    }
}
