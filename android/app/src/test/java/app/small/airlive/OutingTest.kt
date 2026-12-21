package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import kotlin.math.abs
import kotlin.math.sin

/**
 * 4.12 fork R: S12 auto-pause (the state machine on made-up fixes and steps; the track's numbers with pauses left out),
 * S8 pacing (an even route, a too-fast start, a faster second half, hills with and without the slope adjustment, pauses
 * left out) and S13 photo pins (nearest point by time, outside the span, the pins file, EXIF time with a time zone).
 * Made-up routes on open water far from any coast, made-up heart rates.
 */
class OutingTest {
    private val m = 111_195.0 // metres per degree of latitude
    private val t0 = 1_000_000L
    private val lat0 = 0.1
    private val lon0 = -30.0

    /** A straight route north, one fix a second: (seconds, m/s, bpm) legs; [spd] false = fixes with no GPS speed. */
    private fun north(vararg legs: Triple<Int, Double, Int>, spd: Boolean = true, alt: ((Double) -> Double)? = null): List<Pt> {
        val out = ArrayList<Pt>()
        var d = 0.0
        var t = 0L
        for ((secs, v, bpm) in legs) repeat(secs) {
            out += Pt(t0 + t * 1000, lat0 + d / m, lon0, 5f, alt?.invoke(d), if (spd) v.toFloat() else null, bpm)
            d += v
            t++
        }
        return out
    }

    /** Feeds fixes and steps in time order (a fix before a step at the same time) and collects what the machine says. */
    private fun feed(fixes: List<Pt>, steps: List<Long>, ap: AutoPause = AutoPause()): List<PauseEvent> {
        val ev = ArrayList<PauseEvent>()
        val all = fixes.map { it.t to it } + steps.map { it to null }
        for ((t, p) in all.sortedWith(compareBy({ it.first }, { if (it.second != null) 0 else 1 }))) {
            (if (p != null) ap.fix(p) else ap.step(t))?.let { ev += it }
        }
        return ev
    }

    private fun stepsEvery(fromMs: Long, toMs: Long, gap: Long): List<Long> = (fromMs until toMs step gap).map { t0 + it }

    // ------------------------------------------------------------ S12 the state machine

    @Test fun aStopAtACrossingPausesAndGoesOn() {
        // walk 60 s at 1.4 m/s (steps every 0.6 s), stand 30 s, walk on
        val fixes = north(Triple(60, 1.4, 110), Triple(30, 0.1, 104), Triple(60, 1.4, 112))
            .mapIndexed { i, p -> if (i in 90..92) p.copy(spd = listOf(0.4f, 0.9f, 1.0f)[i - 90]) else p }
        val steps = stepsEvery(0, 60_000, 600) + stepsEvery(90_000, 150_000, 600)
        val ev = feed(fixes, steps)
        assertEquals(2, ev.size)
        // still from the first slow fix (the last step was before it), paused 5 s later
        assertEquals(PauseEvent.Paused(t0 + 60_000), ev[0])
        // on again at the first of 3 steps within 5 s
        assertEquals(PauseEvent.Resumed(t0 + 60_000, t0 + 90_000), ev[1])
    }

    @Test fun aSlowUphillWalkDoesNotPause() {
        // GPS speed under the line, but steps all the way
        val slow = north(Triple(180, 0.45, 128))
        assertTrue(feed(slow, stepsEvery(0, 180_000, 800)).isEmpty())
        // over the line with no steps (no step sensor): no pause either
        assertTrue(feed(north(Triple(180, 0.7, 126)), emptyList()).isEmpty())
        // two steps within 5 s do not resume a pause; a third does
        val ap = AutoPause()
        assertEquals(listOf(PauseEvent.Paused(t0)), feed(north(Triple(10, 0.1, 90)), emptyList(), ap))
        assertNull(ap.step(t0 + 12_000))
        assertNull(ap.step(t0 + 13_000))
        assertNull(ap.step(t0 + 18_500)) // the first two are now over 5 s back
        assertNull(ap.step(t0 + 18_900))
        assertEquals(PauseEvent.Resumed(t0, t0 + 18_500), ap.step(t0 + 19_000))
    }

    @Test fun gpsWanderWhileStillPausesOnceAndStaysPaused() {
        // no GPS speed, positions wandering 1.5 m each way, no steps: one pause, never a false start
        val jitter = List(180) { i ->
            val a = sin(i * 12.9898) * 43758.547
            val b = sin(i * 78.233) * 12345.678
            Pt(t0 + i * 1000L, lat0 + (a - Math.floor(a) - 0.5) * 3 / m, lon0 + (b - Math.floor(b) - 0.5) * 3 / m, 5f)
        }
        val ev = feed(jitter, emptyList())
        assertEquals(1, ev.size)
        val p = ev[0] as PauseEvent.Paused
        assertTrue("paused from ${p.from - t0}", p.from - t0 in 10_000L..12_000L)
        // with a small GPS speed on each fix: paused from the first fix, 5 s later
        val withSpd = jitter.mapIndexed { i, q -> q.copy(spd = (0.1 + 0.3 * abs(sin(i * 0.7))).toFloat()) }
        assertEquals(listOf<PauseEvent>(PauseEvent.Paused(t0)), feed(withSpd, emptyList()))
        // a poor fix (accuracy over 25 m) with no speed says nothing
        val ap = AutoPause()
        assertNull(ap.fix(Pt(t0, lat0, lon0, 60f)))
        assertNull(ap.fix(Pt(t0 + 20_000, lat0 + 0.01, lon0, 60f)))
        assertNull(ap.pausedFrom)
    }

    @Test fun fixesWithNoSpeedUseTheDistanceOverTenSeconds() {
        val fixes = north(Triple(60, 1.4, 110), Triple(40, 0.0, 100), Triple(40, 1.4, 112), spd = false)
        val ev = feed(fixes, emptyList())
        assertEquals(2, ev.size)
        val p = ev[0] as PauseEvent.Paused
        val r = ev[1] as PauseEvent.Resumed
        // 10 s after the stop the distance from 10 s back reads under 0.5 m/s (from 67 s), 5 s more = paused
        assertEquals(t0 + 67_000, p.from)
        // walking again: 8 s in, 11.2 m from the fix 10 s back reads over 1.0 m/s
        assertEquals(t0 + 108_000, r.to)
        assertEquals(p.from, r.from)
    }

    @Test fun theRecordingEndingClosesAnOpenPause() {
        val ap = AutoPause()
        assertNull(ap.close(t0))
        feed(north(Triple(20, 0.0, 95)), emptyList(), ap)
        assertEquals(t0, ap.pausedFrom)
        assertEquals(t0 to t0 + 19_000, ap.close(t0 + 19_000))
        assertNull(ap.pausedFrom)
        // the switch: on unless switched off
        assertTrue(AutoPauseRule.on(OutUi()))
        assertTrue(AutoPauseRule.on(OutUi(prefs = mapOf(AutoPauseRule.KEY to "1"))))
        assertFalse(AutoPauseRule.on(OutUi(prefs = mapOf(AutoPauseRule.KEY to "0"))))
    }

    // ------------------------------------------------------------ S12 the spans

    @Test fun spansMergeClipAndRoundTrip() {
        val sp = PauseMath.norm(listOf(50L to 60L, 10L to 20L, 15L to 30L, 70L to 70L, 80L to 90L), 0, 85)
        assertEquals(listOf(10L to 30L, 50L to 60L, 80L to 85L), sp)
        assertEquals(15L, PauseMath.overlap(sp, 20, 55))
        assertEquals(0L, PauseMath.overlap(sp, 30, 50))
        assertTrue(PauseMath.inside(sp, 10))
        assertFalse(PauseMath.inside(sp, 30))
        assertEquals(35L, PauseMath.total(sp))
        // the open pause runs to the track's end
        val pts = listOf(Pt(100, lat0, lon0), Pt(200, lat0, lon0))
        assertEquals(listOf(100L to 120L, 150L to 200L), PauseMath.forTrack(listOf(90L to 120L, 300L to 400L), 150L, pts))
        assertEquals(listOf(150L to 180L), PauseMath.ofRecording(listOf(10L to 20L), 150L, 100L, 180L))
        assertEquals(1_000L to 2_000L, PauseMath.parse(PauseMath.line(1_000L to 2_000L)))
        assertNull(PauseMath.parse("5,5"))
        assertNull(PauseMath.parse("x,7"))
        // kept only inside a recording still on the phone, or the recording now
        val sessions = listOf(SessionMeta(1_000, 2_000, 900.0, 60))
        assertEquals(listOf(1_500L to 1_600L, 5_000L to 5_100L), PauseMath.keep(listOf(1_500L to 1_600L, 3_000L to 3_100L, 5_000L to 5_100L), sessions, 4_000L))
    }

    // ------------------------------------------------------------ S12 the track's numbers without the pauses

    /** 1 km at 2.5 m/s (140 bpm), 15 s standing (100 bpm), then 1050 m at 2.5 m/s. */
    private val withStop = north(Triple(400, 2.5, 140), Triple(15, 0.0, 100), Triple(420, 2.5, 140))
    private val stop = (t0 + 400_000) to (t0 + 415_000)

    @Test fun noPausesGiveTheOldNumbersExactly() {
        val base = TrackMath.stats(withStop, emptyList())
        assertEquals(base, TrackMath.stats(withStop))
        // pauses outside the track change nothing
        assertEquals(base, TrackMath.stats(withStop, listOf(0L to 5_000L, t0 + 2_000_000 to t0 + 3_000_000)))
    }

    @Test fun movingTimeAndPaceLeaveThePauseOut() {
        val base = TrackMath.stats(withStop, emptyList())
        val p = TrackMath.stats(withStop, listOf(stop))
        // the 15 s stand sits inside a 17 s gap between counted points, so the old moving time has it
        assertEquals(15L, base.movingS - p.movingS)
        assertEquals(base.distanceM, p.distanceM, 1e-9)
        assertEquals(base.elapsedS, p.elapsedS)
        assertTrue(p.movingS * 1000.0 / p.distanceM < base.movingS * 1000.0 / base.distanceM)
        // distance, heartbeats and the highest heart rate keep every second
        assertEquals(base.beats, p.beats, 1e-9)
        assertEquals(base.maxBpm, p.maxBpm)
    }

    @Test fun aSplitAcrossAPauseAndTheHeartAverage() {
        val base = TrackMath.stats(withStop, emptyList())
        val p = TrackMath.stats(withStop, listOf(stop))
        assertEquals(400L, p.splits[0].secs)
        assertEquals(400L, base.splits[0].secs)
        // the second kilometre had the stand in it: 415 s as recorded, 400 s moving
        assertEquals(415L, base.splits[1].secs)
        assertEquals(400L, p.splits[1].secs)
        assertEquals(139, base.splits[1].avgBpm)
        assertEquals(140, p.splits[1].avgBpm)
        // the route's heart average without the paused seconds
        assertEquals(139, base.avgBpm)
        assertEquals(140, p.avgBpm)
        assertEquals(400L, p.bestKmS)
        assertEquals(p.splits.size, base.splits.size)
    }

    // ------------------------------------------------------------ S8 pacing

    private fun ok(r: PacingResult): Pacing = (r as? PacingResult.Ok)?.p ?: throw AssertionError("not worked out: $r")

    @Test fun anEvenRoute() {
        val p = ok(PacingMath.of(north(Triple(1200, 3.0, 150))))
        assertEquals(19, p.total)
        assertEquals(19, p.minutes.size)
        assertEquals(100, p.evenness)
        assertEquals(PacingSplit.EVEN, p.split)
        assertEquals(0, p.pct)
        assertEquals(0, p.drift)
        assertFalse(p.hills) // no GPS height: the plain paces
        assertEquals(1000 / 3.0, p.first, 0.5)
        assertEquals("Even: the halves within ${Fmt.pct(5)}", PacingMath.verdict(p))
    }

    @Test fun aTooFastStart() {
        val p = ok(PacingMath.of(north(Triple(600, 3.3, 150), Triple(600, 3.0, 160))))
        assertEquals(PacingSplit.TOO_FAST, p.split)
        assertEquals(10, p.pct)
        assertEquals("Started ${Fmt.pct(10)} too fast", PacingMath.verdict(p))
        assertEquals(10, p.drift)
        assertEquals(150, p.firstBpm)
        // paces 303 and 333 s per km in about equal shares: a spread near 5 %
        assertTrue("evenness ${p.evenness}", p.evenness in 94..96)
    }

    @Test fun aFasterSecondHalf() {
        val p = ok(PacingMath.of(north(Triple(600, 3.0, 150), Triple(600, 3.3, 156))))
        assertEquals(PacingSplit.NEGATIVE, p.split)
        assertEquals(-10, p.pct)
        assertEquals("Faster second half, by ${Fmt.pct(10)}", PacingMath.verdict(p))
        // within 5 %: even
        val q = ok(PacingMath.of(north(Triple(600, 3.0, 150), Triple(600, 3.1, 150))))
        assertEquals(PacingSplit.EVEN, q.split)
        assertEquals(-3, q.pct)
    }

    @Test fun hillsWithAndWithoutTheAdjustment() {
        // the same effort up and down 6 % slopes: speeds set by the running-cost formula, so as-if-flat every minute is 3 m/s
        val up = 0.06
        val vUp = 3.0 * Height.cost(0.0) / Height.cost(up)
        val vDown = 3.0 * Height.cost(0.0) / Height.cost(-up)
        val pts = ArrayList<Pt>()
        var d = 0.0
        var h = 200.0
        for (s in 0 until 1200) {
            val climbing = (s / 300) % 2 == 0
            val v = if (climbing) vUp else vDown
            pts += Pt(t0 + s * 1000L, lat0 + d / m, lon0, 5f, h, v.toFloat(), 150)
            d += v
            h += (if (climbing) up else -up) * v
        }
        val adj = ok(PacingMath.of(pts))
        val plain = ok(PacingMath.of(pts, hills = false))
        assertTrue(adj.hills)
        assertFalse(plain.hills)
        assertTrue("adjusted ${adj.evenness}", adj.evenness >= 95)
        assertTrue("plain ${plain.evenness}", plain.evenness <= 75)
        assertEquals(PacingSplit.EVEN, adj.split)
        // the uphill minutes' grade is read from the GPS height
        assertEquals(6.0, adj.minutes[2].grade!! * 100, 0.6)
    }

    @Test fun pausesAreLeftOut() {
        // 10 minutes, 3 minutes standing (heart falling), 10 minutes
        val pts = north(Triple(600, 3.0, 150), Triple(180, 0.0, 100), Triple(600, 3.0, 150))
        val pause = (t0 + 600_000) to (t0 + 780_000)
        val p = ok(PacingMath.of(pts, listOf(pause)))
        assertEquals(0, p.stopped)
        assertEquals(180L, p.pausedS)
        assertEquals(19, p.total)
        assertEquals(100, p.evenness)
        // minute 11 starts where the pause ends
        assertEquals(t0 + 780_000, p.minutes[10].from)
        assertEquals(150, p.firstBpm)
        assertEquals(150, p.secondBpm)
        // without the pause the standing minutes are counted as stops and left out
        val q = ok(PacingMath.of(pts))
        assertEquals(3, q.stopped)
        assertEquals(0L, q.pausedS)
        assertEquals(22, q.total)
        assertEquals(19, q.minutes.size)
    }

    @Test fun tooShortAndTooFew() {
        val short = PacingMath.of(north(Triple(300, 3.0, 150))) as PacingResult.TooShort
        assertTrue(short.metres < 1000)
        assertEquals(4, short.minutes)
        // 30 minutes but under 1 km
        assertTrue(PacingMath.of(north(Triple(1800, 0.5, 100))) is PacingResult.TooShort)
        // 20 minutes and 1.8 km, but 10 of them standing
        val few = PacingMath.of(north(Triple(300, 3.0, 150), Triple(600, 0.0, 90), Triple(300, 3.0, 150))) as PacingResult.TooFew
        assertEquals(9, few.minutes)
        assertEquals(10, few.stopped)
        assertTrue(PacingMath.of(emptyList()) is PacingResult.TooShort)
    }

    // ------------------------------------------------------------ S13 photo pins

    private val route = List(100) { i -> Pt(t0 + i * 1000L, lat0 + i * 2.0 / m, lon0, 5f, bpm = if (i in 40..44) null else 120 + i % 7) }

    @Test fun nearestPointByTime() {
        assertEquals(10, PinMath.nearest(route, t0 + 10_400))
        assertEquals(11, PinMath.nearest(route, t0 + 10_600))
        assertEquals(10, PinMath.nearest(route, t0 + 10_500)) // a tie goes to the earlier point
        assertEquals(0, PinMath.nearest(route, t0))
        assertEquals(99, PinMath.nearest(route, t0 + 99_000))
        val pin = (PinMath.pin(t0, "content://picker/7", t0 + 30_200, route) as PinTry.Pinned).pin
        assertEquals(t0 + 30_000, pin.at)
        assertEquals(route[30].lat, pin.lat, 1e-12)
        assertEquals(60.0, pin.metres, 1.0)
        assertEquals(route[30].bpm, pin.bpm)
        assertEquals(t0 + 30_200, pin.taken)
        // a point with no heart rate takes the nearest reading within 10 s
        assertEquals(route[39].bpm, (PinMath.pin(t0, "u", t0 + 41_000, route) as PinTry.Pinned).pin.bpm)
        assertEquals(route[45].bpm, (PinMath.pin(t0, "u", t0 + 43_800, route) as PinTry.Pinned).pin.bpm)
        assertNull(PinMath.bpmNear(List(30) { Pt(it * 1000L, lat0, lon0) }, 15))
    }

    @Test fun aPhotoOutsideTheRouteIsNotPinned() {
        assertNull(PinMath.nearest(route, t0 - 1))
        assertNull(PinMath.nearest(route, t0 + 99_001))
        assertNull(PinMath.nearest(emptyList(), t0))
        assertEquals(PinTry.Outside, PinMath.pin(t0, "u", t0 - 60_000, route))
        assertEquals(PinTry.Outside, PinMath.pin(t0, "u", t0 + 200_000, route))
        assertEquals(PinTry.NoTime, PinMath.pin(t0, "u", null, route))
        assertEquals("2 photos pinned. 1 was taken outside this route: not pinned.", PinMath.note(2, 1, 0))
        assertEquals("No photo pinned. 2 were taken outside this route: not pinned. 1 has no time taken in it: not pinned.", PinMath.note(0, 2, 1))
        assertEquals("1 photo pinned.", PinMath.note(1, 0, 0))
    }

    @Test fun thePinsFileRoundTrip() {
        val a = PhotoPin(1_765_000_000_000L, 1_765_000_123_456L, 1_765_000_123_000L, 0.123456, -30.654321, 1234.5, 151, "content://media/picker/0/a,b/media/1000000123")
        assertEquals(a, PhotoPin.parse(a.line()))
        val b = a.copy(bpm = null, uri = "content://media/picker/0/x/media/9")
        assertEquals(b, PhotoPin.parse(b.line()))
        assertNull(PhotoPin.parse("1,2,3"))
        assertNull(PhotoPin.parse("1,2,3,0.1,0.2,5.0,,"))
        assertNull(PhotoPin.parse("x,2,3,0.1,0.2,5.0,,u"))
        // a photo pinned again to the same recording replaces its pin; pins on a route by its span, in order
        val later = a.copy(at = a.at + 60_000, metres = 1400.0)
        assertEquals(listOf(b, later).sortedBy { it.at }, PinMath.add(listOf(a, b), listOf(later)))
        val pts = listOf(Pt(a.at - 1_000, lat0, lon0), Pt(a.at + 30_000, lat0, lon0))
        assertEquals(listOf(a), PinMath.ofRoute(listOf(later, a), pts))
        assertTrue(PinMath.ofRoute(listOf(a), pts.take(1)).isEmpty())
    }

    @Test fun exifTimeWithATimeZone() {
        val want = Instant.parse("2026-12-06T16:14:05Z").toEpochMilli()
        // the photo's own offset wins
        assertEquals(want, PinMath.exifTime("2026:12:06 18:14:05", "+02:00", ZoneOffset.ofHours(-5)))
        // none: the phone's time zone
        assertEquals(want, PinMath.exifTime("2026:12:06 13:14:05", null, ZoneOffset.ofHours(-3)))
        assertEquals(want, PinMath.exifTime("2026:12:06 13:14:05", "  ", ZoneOffset.ofHours(-3)))
        // a broken offset falls back to the zone; extra characters after the seconds are ignored
        assertEquals(want, PinMath.exifTime("2026:12:06 16:14:05", "+99:99", ZoneOffset.UTC))
        assertEquals(want, PinMath.exifTime("2026:12:06 16:14:05\u0000", null, ZoneOffset.UTC))
        assertNull(PinMath.exifTime("0000:00:00 00:00:00", null, ZoneOffset.UTC))
        assertNull(PinMath.exifTime(null, "+01:00", ZoneOffset.UTC))
        assertNull(PinMath.exifTime("2026-12-06", null, ZoneOffset.UTC))
    }
}
