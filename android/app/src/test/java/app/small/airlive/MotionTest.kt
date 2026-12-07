package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs

/** 3.0 C1-C4 (phone motion, steps, activity), H1 (the recording service's choices), G1/G4 (auto-lite, liquid), D1 (tiles). */
class MotionTest {
    @Test fun stepsPerMinute() {
        val c = Cadence()
        for (i in 0..20) c.step(i * 500L) // a step every half second
        assertEquals(120, c.spm(10_000))
        assertNull(c.spm(15_500)) // no step for over 4 s: stopped
        val d = Cadence()
        d.step(0); d.step(400); d.step(800)
        assertNull(d.spm(900)) // three steps are not enough
        assertEquals(0.88, Cadence.beatsPerStep(150, 170)!!, 0.005)
        assertNull(Cadence.beatsPerStep(150, 10))
        assertNull(Cadence.beatsPerStep(null, 120))
    }

    @Test fun phoneStepsFillTheGapAfterTheBandsLastSync() {
        val s = listOf(CounterSample(0, 1000), CounterSample(60_000, 1100), CounterSample(120_000, 1300))
        // band synced up to 30 s: half of the first minute's 100 steps, then 200
        assertEquals(PhoneGap(250, 30_000, true), PhoneSteps.since(s, 30_000))
        // the phone's readings start after the sync: at least 300
        assertEquals(PhoneGap(300, -10, false), PhoneSteps.since(s, -10))
        // the phone restarted (counter back near 0): counting goes on from there
        val r = listOf(CounterSample(0, 5000), CounterSample(60_000, 5100), CounterSample(120_000, 40), CounterSample(180_000, 140))
        assertEquals(190, PhoneSteps.since(r, 30_000)!!.steps)
        assertNull(PhoneSteps.since(s, 120_000)) // nothing after the sync yet
        val day = 24 * 3600_000L
        val pruned = PhoneSteps.prune(listOf(CounterSample(0, 1), CounterSample(4 * day, 9), CounterSample(4 * day + 1000, 10), CounterSample(4 * day + 61_000, 12)), 4 * day + 70_000)
        assertEquals(listOf(CounterSample(4 * day + 1000, 10), CounterSample(4 * day + 61_000, 12)), pruned)
        assertEquals(CounterSample(5, 7), CounterSample.parse(CounterSample(5, 7).line()))
    }

    @Test fun guessesWhatHeIsDoingWithoutPlayServices() {
        assertEquals(Doing.VEHICLE, DoingMath.guess(55f, null, 0.05f))
        assertEquals(Doing.RUN, DoingMath.guess(null, 165, 0.5f))
        assertEquals(Doing.RUN, DoingMath.guess(11f, 120, null))
        assertEquals(Doing.WALK, DoingMath.guess(5f, 110, 0.2f))
        assertEquals(Doing.WALK, DoingMath.guess(4f, null, null))
        assertEquals(Doing.BIKE, DoingMath.guess(20f, null, 0.2f))
        assertEquals(Doing.VEHICLE, DoingMath.guess(20f, null, 0.04f))
        assertEquals(Doing.STILL, DoingMath.guess(0.2f, null, 0.01f))
        assertNull(DoingMath.guess(null, null, null))
    }

    @Test fun theDayAsActivityStretchesWithHeartRate() {
        val day0 = LocalDate.of(2026, 12, 6).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        fun at(h: Int, m: Int) = day0 + (h * 60 + m) * 60_000L
        val marks = listOf(
            DoingMark(at(-2, 0), Doing.STILL, 'g'), DoingMark(at(7, 10), Doing.WALK, 'g'), DoingMark(at(7, 50), Doing.STILL, 'g'),
            DoingMark(at(7, 55), Doing.STILL, 'p'), DoingMark(at(18, 0), Doing.RUN, 'g'),
        )
        // per-minute heart rate: 55 at night, 100 walking, 70 the rest, 150 running
        val hr = List(19 * 60 + 30) { i ->
            when {
                i < 7 * 60 + 10 -> 55
                i < 7 * 60 + 50 -> 100
                i < 18 * 60 -> 70
                else -> 150
            }
        }
        val segs = DoingMath.segments(marks, day0, at(19, 30), hr)
        assertEquals(listOf(Doing.STILL, Doing.WALK, Doing.STILL, Doing.RUN), segs.map { it.what })
        assertEquals(day0, segs[0].from) // the night carries over from before midnight
        assertEquals(at(18, 0), segs[2].to) // 07:50 and 07:55 merged
        assertEquals(listOf(55, 100, 70, 150), segs.map { it.avgBpm })
        assertEquals(DoingMark(9, Doing.BIKE, 'g'), DoingMark.parse(DoingMark(9, Doing.BIKE, 'g').line()))
        assertNull(DoingMark.parse("9,FLYING,g"))
    }

    @Test fun motionFeedRingBuffer() {
        val f = MotionFeed(64)
        for (i in 0 until 200) f.accel(i * 10_000_000L, 0f, 0f, 9.80665f * (if (i == 190) 2.5f else 1f))
        assertEquals(64, f.at.size)
        assertEquals(1990_000_000L, f.at[f.a(0)])
        assertEquals(1.0f, f.az[f.a(0)], 1e-5f)
        assertEquals(64, f.hz()) // only 64 samples kept: all within the newest second
        assertEquals(2.5f, f.peakG(), 1e-4f)
        assertEquals(-1, f.a(64))
        assertTrue(f.shake()!! < 0.3f)
    }

    @Test fun recordingServiceChoices() {
        val both = RecordPlan.CONNECTED_DEVICE or RecordPlan.LOCATION
        assertEquals(both, RecordPlan.types(34, btConnect = true, location = true))
        assertEquals(RecordPlan.LOCATION, RecordPlan.types(34, btConnect = false, location = true))
        assertEquals(RecordPlan.CONNECTED_DEVICE, RecordPlan.types(35, btConnect = true, location = false))
        assertNull(RecordPlan.types(34, btConnect = false, location = false)) // Android 14 would refuse: record on screen only
        assertEquals(RecordPlan.CONNECTED_DEVICE, RecordPlan.types(33, btConnect = false, location = false))
        assertEquals(both, RecordPlan.types(30, btConnect = false, location = true)) // before 12 there is no Nearby permission
        assertEquals(16, RecordPlan.CONNECTED_DEVICE)
        assertEquals(8, RecordPlan.LOCATION)
        assertEquals("142 bpm · recording" to "12:34  ·  2.35 km  ·  tap Stop to end", RecordPlan.text(142, true, true, 2346.0, 754))
        assertEquals("Recording · waiting for the band's beat", RecordPlan.text(142, false, true, null, 5).first)
        assertEquals("Recording · band lost, reconnecting" to "0:05  ·  tap Stop to end", RecordPlan.text(null, false, false, 4.0, 5))
    }

    @Test fun autoLiteOnlyWhenFramesStaySlow() {
        fun run(ms: List<Float>): Boolean {
            val b = FrameBudget()
            var t = 1_000_000_000L
            var lite = false
            for (d in ms) { t += (d * 1_000_000).toLong(); lite = b.frame(t) }
            return lite
        }
        assertFalse(run(List(300) { 16.7f }))
        assertTrue(run(List(300) { 33.3f }))
        assertFalse(run(List(150) { 16.7f } + listOf(900f) + List(150) { 16.7f })) // a pause is not slowness
        assertFalse(run(List(300) { if (it % 10 == 0) 50f else 16.7f })) // an odd hitch is fine
    }

    @Test fun liquidLevelFillsTheRingByArea() {
        val ri = 40.0
        val ro = 55.0
        assertEquals(0.0, Liquid.level(0.5, ri, ro), 1e-6)
        assertEquals(ro, Liquid.level(0.0, ri, ro), 1e-6)
        assertEquals(-ro, Liquid.level(1.0, ri, ro), 1e-6)
        for (f in listOf(0.1, 0.25, 0.8)) {
            val s = Liquid.level(f, ri, ro)
            val filled = (Liquid.cap(ro, s) - Liquid.cap(ri, s)) / (PI * (ro * ro - ri * ri))
            assertEquals(f, filled, 1e-6)
        }
        assertTrue(Liquid.level(0.25, ri, ro) > 0) // a quarter full stands below the centre
    }

    @Test fun mapTilesMaths() {
        assertEquals(128.0, Mercator.x(0.0, 0.0), 1e-9)
        assertEquals(128.0, Mercator.y(0.0, 0.0), 1e-9)
        assertEquals(256.0 * 2, Mercator.x(180.0, 1.0), 1e-9)
        val x = Mercator.x(8.5417, 15.0)
        val y = Mercator.y(47.3769, 15.0)
        assertEquals(8.5417, Mercator.lon(x, 15.0), 1e-9)
        assertEquals(47.3769, Mercator.lat(y, 15.0), 1e-9)
        // about 1 km square at 47 N fits a 300 px view at zoom 14-15
        val z = Mercator.fit(47.0, 47.009, 8.0, 8.0132, 300.0, 300.0, 20.0)
        assertTrue("zoom $z", z in 14.0..15.5)
        assertEquals(17.0, Mercator.fit(47.0, 47.0, 8.0, 8.0, 300.0, 300.0, 20.0, maxZ = 17.0), 1e-9) // one point: the closest allowed
        assertTrue(abs(Mercator.metresPerPixel(0.0, 0.0) - 156_543.0) < 1)
        assertEquals(4, TileStore.cover(1, 0.0, 0.0, 512.0, 512.0).size)
        assertEquals(listOf(Triple(3, 2, 1), Triple(3, 3, 1)), TileStore.cover(3, 600.0, 300.0, 300.0, 100.0))
        assertEquals(500.0, niceMetres(730.0), 1e-9)
        assertEquals(2000.0, niceMetres(2100.0), 1e-9)
    }
}
