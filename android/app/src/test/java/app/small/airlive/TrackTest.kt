package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sin

/** 3.0 D1-D4, D10: distance, splits, best km, climb, slope, heartbeats, trail colours and workout matching. */
class TrackTest {
    private val m = 111_195.0 // metres per degree of latitude

    /** A straight run north from 47 N 8 E, one fix a second: (seconds, m/s, bpm) legs. */
    private fun north(vararg legs: Triple<Int, Double, Int>, alt: (Double) -> Double? = { null }): List<Pt> {
        val out = ArrayList<Pt>()
        var d = 0.0
        var t = 0L
        for ((secs, v, bpm) in legs) repeat(secs) {
            out += Pt(1_000_000L + t * 1000, 47.0 + d / m, 8.0, 5f, alt(d), v.toFloat(), bpm)
            d += v
            t++
        }
        return out
    }

    @Test fun distanceAlongAStraightLine() {
        val pts = north(Triple(1000, 2.5, 120))
        val s = TrackMath.stats(pts)
        assertTrue("distance ${s.distanceM}", abs(s.distanceM - 2497.5) < 2497.5 * 0.01)
        assertEquals(999, s.elapsedS)
        assertTrue("moving ${s.movingS}", s.movingS in 990..999)
        assertEquals(2.5, s.speedMps!!, 1e-6)
    }

    @Test fun standingStillDoesNotAddUp() {
        // 5 minutes in one spot with the GPS wandering up to 1.5 m each way
        val pts = List(300) { i ->
            val j = sin(i * 12.9898) * 43758.547
            val k = sin(i * 78.233) * 12345.678
            Pt(i * 1000L, 47.0 + (j - Math.floor(j) - 0.5) * 3 / m, 8.0 + (k - Math.floor(k) - 0.5) * 3 / (m * 0.682), 5f)
        }
        val s = TrackMath.stats(pts)
        assertTrue("drift ${s.distanceM}", s.distanceM < 25)
        // and a fix worse than 25 m is never counted
        val bad = listOf(Pt(0, 47.0, 8.0), Pt(1000, 47.001, 8.0, acc = 60f), Pt(2000, 47.0, 8.0))
        assertEquals(0.0, TrackMath.stats(bad).distanceM, 1e-9)
    }

    @Test fun splitsBestKmAndHeartRatePerKm() {
        // 1 km at 2.5 m/s (120 bpm), 1 km at 4 m/s (160 bpm), 500 m at 2.5 m/s (130 bpm)
        val pts = north(Triple(400, 2.5, 120), Triple(250, 4.0, 160), Triple(200, 2.5, 130))
        val s = TrackMath.stats(pts)
        assertEquals(3, s.splits.size)
        val (a, b, c) = s.splits
        assertTrue("km1 ${a.secs}", abs(a.secs - 400) <= 2)
        assertTrue("km2 ${b.secs}", abs(b.secs - 250) <= 2)
        assertEquals(120, a.avgBpm)
        assertEquals(160, b.avgBpm)
        assertTrue(c.partial)
        assertTrue("last ${c.metres}", abs(c.metres - 497.5) < 6)
        assertEquals(130, c.avgBpm)
        assertTrue("best ${s.bestKmS}", abs(s.bestKmS!! - 250) <= 2)
        assertTrue("best ends ${s.bestKmEnd}", abs(s.bestKmEnd!! - 2000) < 10)
        assertEquals("6:40", TrackMath.pace(a.pace))
        assertEquals(160, s.maxBpm)
    }

    @Test fun climbIgnoresAltitudeNoise() {
        // flat at 400 m with +-1 m noise, a steady 30 m hill, then flat with noise again
        val pts = north(Triple(1200, 2.5, 120)) { d ->
            val noise = sin(d * 0.37)
            when {
                d < 1000 -> 400 + noise
                d < 2000 -> 400 + (d - 1000) * 0.03
                else -> 430 + noise
            }
        }
        val climb = TrackMath.stats(pts).climbM
        assertTrue("climb $climb", climb in 27.0..31.0)
        assertTrue(TrackMath.climb(TrackMath.anchors(north(Triple(600, 2.5, 120)) { 400 + sin(it) })) < 1.0)
    }

    @Test fun heartAgainstSlope() {
        // flat, a 6 % hill from 500 to 1500 m, flat: 130 bpm flat, 148 on the hill (+3 bpm per 1 %)
        val legs = ArrayList<Pt>()
        var d = 0.0
        for (t in 0 until 800) {
            val alt = when { d < 500 -> 400.0; d < 1500 -> 400 + (d - 500) * 0.06; else -> 460.0 }
            legs += Pt(t * 1000L, 47.0 + d / m, 8.0, 5f, alt, 2.5f, if (d in 500.0..1500.0) 148 else 130)
            d += 2.5
        }
        val s = TrackMath.stats(legs)
        assertTrue("stretches ${s.slope.size}", s.slope.size in 17..21)
        assertTrue(s.slope.any { abs(it.grade - 6.0) < 0.6 && it.bpm == 148 })
        assertTrue(s.slope.any { abs(it.grade) < 0.3 && it.bpm == 130 })
        assertTrue("fit ${s.bpmPerGrade}", s.bpmPerGrade!! in 2.5..3.5)
        assertEquals("+3.0 bpm per 1% grade", TrackMath.gradeNote(3.0))
        assertNull(TrackMath.fit(s.slope.take(3)))
    }

    @Test fun heartbeatsAndMetresPerBeat() {
        val pts = north(Triple(1000, 2.5, 120))
        val s = TrackMath.stats(pts)
        assertEquals(1998.0, s.beats, 1e-6) // 999 s at 2 beats a second
        assertEquals(s.distanceM / 1998.0, s.mPerBeat!!, 1e-9)
        // gaps count 5 s at most
        val gap = listOf(Pt(0, 47.0, 8.0, bpm = 120), Pt(60_000, 47.0, 8.0, bpm = 120))
        assertEquals(10.0, TrackMath.beats(gap), 1e-9)
        assertNull(TrackMath.stats(gap).mPerBeat)
    }

    @Test fun trailColoursRunByZone() {
        val z = Zones(35, 58) // zones start 122, 134, 147, 160, 172
        val pts = listOf(100, 100, 125, 126, 150, null, null).mapIndexed { i, b -> Pt(i * 1000L, 47.0 + i * 1e-4, 8.0, bpm = b) }
        val runs = TrackMath.runs(pts) { trailIndex(z, it) }
        assertEquals(
            listOf(TrackMath.Run(0, 1, 0), TrackMath.Run(1, 3, 1), TrackMath.Run(3, 4, 3), TrackMath.Run(4, 6, -1)),
            runs,
        )
        // without zones, 2.0's bands: 95 -> easy (2), 100 -> active (3), 150 -> hard (4)
        assertEquals(2, trailIndex(null, 95))
        assertEquals(3, trailIndex(null, 100))
        assertEquals(4, trailIndex(null, 150))
        assertEquals(-1, trailIndex(null, null))
        assertTrue(TrackMath.runs(pts.take(1)) { 0 }.isEmpty())
    }

    @Test fun workoutsGetTheTrackForTheSameMinutes() {
        val min = 60_000L
        val a = SessionMeta(0, 40 * min, 5000.0, 2400)
        val b = SessionMeta(100 * min, 130 * min, 3000.0, 1800)
        val sessions = listOf(a, b)
        assertEquals(a, TrackMath.match(5 * min, 45 * min, sessions)) // 35 of 40 minutes covered
        assertEquals(b, TrackMath.match(110 * min, 160 * min, sessions)) // 20 min covered: over 5 min
        assertNull(TrackMath.match(42 * min, 98 * min, sessions)) // nothing recorded then
        assertNull(TrackMath.match(129 * min, 131 * min + 30_000, sessions)) // 1 of 2.5 minutes: under half
        val pts = List(10) { Pt(it * min, 47.0, 8.0) }
        assertEquals(4, TrackMath.clip(pts, 3 * min, 6 * min).size)
    }

    @Test fun filesRoundTrip() {
        val p = Pt(1_765_000_000_123L, 47.123456, 8.654321, 4.5f, 431.2, 2.75f, 151)
        assertEquals(p, Pt.parse(p.line()))
        val q = Pt(5, 1.0, 2.0, 7f)
        assertEquals(q, Pt.parse(q.line()))
        assertNull(Pt.parse("1,2"))
        val s = SessionMeta(1, 2, 3456.0, 78)
        assertEquals(s, SessionMeta.parse(s.line()))
        val xy = TrackMath.local(listOf(Pt(0, 47.0, 8.0), Pt(1, 47.0 + 100 / m, 8.0)))
        assertEquals(0f, xy[1].first, 0.01f)
        assertEquals(100f, xy[1].second, 0.1f)
        assertEquals("-", TrackMath.pace(null))
        assertEquals("1:02:03", TrackMath.clock(3723))
    }
}
