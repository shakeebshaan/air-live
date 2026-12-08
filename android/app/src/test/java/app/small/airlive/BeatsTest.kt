package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The real beats: the band's intervals become beats one second late, none invented (kept from 3.3 for the 4.0 heart pulse). */
class BeatsTest {
    @Test
    fun rrIntervalsBecomeBeatsShownOneSecondLate() {
        val b = BeatLine()
        // one packet at t = 10 s carrying two intervals of 800 ms: beats at 9.2 and 10.0, shown at 10.2 and 11.0
        b.feed(10.0, 75, listOf(800, 800))
        val out = FloatArray(8)
        assertEquals(0, b.ages(10.1, out))
        assertEquals(1, b.ages(10.5, out))
        assertEquals(0.3f, out[0], 1e-4f)
        assertEquals(2, b.ages(11.5, out))
        assertEquals(0.5f, out[0], 1e-4f) // newest first
        assertEquals(1.3f, out[1], 1e-4f)
        assertEquals(2L, b.count(11.5))
        assertEquals(0.8f, b.lastRr(11.5), 1e-4f)
        assertEquals(0.5f, b.next(10.5), 1e-4f)
    }

    @Test
    fun noBeatIsInventedWithoutAPacket() {
        val b = BeatLine()
        val out = FloatArray(8)
        assertEquals(0, b.ages(100.0, out))
        assertEquals(0L, b.count(100.0))
        assertEquals(-1f, b.next(100.0))
        // an impossible heart rate with no intervals adds nothing either
        b.feed(5.0, 0, emptyList())
        b.feed(6.0, 400, emptyList())
        assertEquals(0, b.ages(100.0, out))
    }

    @Test
    fun bpmOnlyPacketsGiveOneBeatPerPeriodAndNoDuplicates() {
        val b = BeatLine()
        for (s in 1..10) b.feed(s.toDouble(), 60, emptyList()) // one packet a second at 60 bpm
        val c = b.count(30.0)
        assertTrue("about one beat a second, got $c", c in 9L..11L)
        val out = FloatArray(32)
        val n = b.ages(30.0, out)
        for (i in 1 until n) assertTrue("beats at least MIN_GAP apart", out[i] - out[i - 1] >= BeatLine.MIN_GAP - 1e-6)
    }
}
