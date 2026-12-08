package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** 3.2 D5-D26: the pure logic on made-up trails (an invented spot in open sea, no real place or route). */
class PlacesTest {
    private val z = ZoneOffset.UTC
    private val day = LocalDate.of(2030, 3, 13) // a made-up Wednesday
    private fun at(h: Int, m: Int = 0, d: LocalDate = day) = d.atStartOfDay(z).toInstant().toEpochMilli() + (h * 60 + m) * 60_000L
    private val home = 0.5 to 0.5
    private val work = 0.5 to 0.635
    private val m = 111_320.0

    /** A loop of radius [r] m that starts and ends at ([lat], [lon]), [turns] times round, a fix every [step] s. */
    private fun loop(t0: Long, secs: Int, lat: Double, lon: Double, r: Double, turns: Double = 1.0, step: Int = 5, bpm: Int = 100, acc: Float = 6f) =
        (0..secs step step).map { s ->
            val a = 2 * PI * turns * s / secs
            Pt(t0 + s * 1000L, lat + r / m - r * cos(a) / m, lon + r * sin(a) / m, acc, 20.0 + 10 * sin(a), null, bpm)
        }

    private fun line(t0: Long, secs: Int, a: Pair<Double, Double>, b: Pair<Double, Double>, step: Int = 5, bpm: Int = 82) =
        (0..secs step step).map { s -> val f = s.toDouble() / secs; Pt(t0 + s * 1000L, a.first + (b.first - a.first) * f, a.second + (b.second - a.second) * f, 8f, 15.0, null, bpm) }

    private fun marks(d: LocalDate = day) = listOf(
        DoingMark(at(7, 40, d), Doing.WALK, 'g'), DoingMark(at(8, 7, d), Doing.STILL, 'g'),
        DoingMark(at(8, 20, d), Doing.VEHICLE, 'g'), DoingMark(at(8, 52, d), Doing.STILL, 'g'),
        DoingMark(at(18, 0, d), Doing.VEHICLE, 'g'), DoingMark(at(18, 37, d), Doing.STILL, 'g'),
        DoingMark(at(18, 50, d), Doing.RUN, 'g'), DoingMark(at(19, 21, d), Doing.STILL, 'g'),
    )

    private fun dayPts(d: LocalDate = day) =
        loop(at(7, 40, d), 1500, home.first, home.second, 250.0) + line(at(8, 20, d), 1800, home, work) +
            line(at(18, 0, d), 2100, work, home) + loop(at(18, 50, d), 1800, home.first, home.second, 600.0, 1.5, bpm = 155)

    @Test fun keepDropsPoorFixesAndJumps() {
        val a = Pt(0, 0.5, 0.5, 5f)
        assertFalse(TrailMath.keep(a, Pt(5_000, 0.5, 0.5001, 25f), Doing.WALK)) // 25 m accuracy
        assertTrue(TrailMath.keep(a, Pt(5_000, 0.5, 0.5001, 8f), Doing.WALK)) // 11 m in 5 s
        assertFalse(TrailMath.keep(a, Pt(5_000, 0.5, 0.502, 8f), Doing.WALK)) // 220 m in 5 s on foot: a jump
        assertTrue(TrailMath.keep(a, Pt(5_000, 0.5, 0.502, 8f), Doing.VEHICLE)) // 44 m/s in a car is believable
        assertTrue(TrailMath.keep(a, Pt(600_000, 0.5, 0.6, 8f), Doing.WALK)) // after a long gap anything goes: the trail breaks
        assertFalse(TrailMath.keep(a, Pt(0, 0.5, 0.5, 5f), null)) // not after the last
        assertEquals(2_000, TrailMath.intervalMs(Doing.BIKE))
        assertEquals(5_000, TrailMath.intervalMs(Doing.WALK))
    }

    @Test fun dayTrailLegsStopsAndKilometres() {
        val raw = dayPts().toMutableList()
        raw += Pt(at(8, 0) + 2_500, 0.52, 0.52, 6f) // a jump inside the walk
        raw += Pt(at(18, 55) + 1_000, 0.5, 0.5, 40f) // a poor fix in the run
        val minutes = Minutes(day, IntArray(1440) { 70 }, IntArray(1440))
        val d = TrailMath.day(day, raw, marks(), minutes, z)
        assertEquals(2, d.dropped)
        assertEquals(listOf(Doing.WALK, Doing.VEHICLE, Doing.VEHICLE, Doing.RUN), d.legs.map { it.mode })
        assertEquals(2 * PI * 250 / 1000, d.km.getValue(Doing.WALK), 0.05)
        assertEquals(30.0, d.km.getValue(Doing.VEHICLE), 0.4) // 15 km each way
        assertEquals(2 * PI * 600 * 1.5 / 1000, d.km.getValue(Doing.RUN), 0.1)
        assertEquals(3, d.stops.size)
        assertEquals(TrackMath.dist(d.stops[1].lat, d.stops[1].lon, work.first, work.second), 0.0, 5.0) // the day at work
        assertEquals(d.pts.size, d.liveHr) // every fix had a live heart rate
        // with no live heart rate the band's synced minute fills in
        val noLive = TrailMath.day(day, dayPts().map { it.copy(bpm = null) }, marks(), minutes, z)
        assertEquals(0, noLive.liveHr)
        assertEquals(noLive.pts.size, noLive.syncedHr)
    }

    @Test fun legsGuessFromSpeedWithoutActivityChanges() {
        val d = TrailMath.day(day, dayPts(), emptyList(), null, z)
        assertEquals(listOf(Doing.WALK, Doing.BIKE, Doing.BIKE, Doing.RUN), d.legs.map { it.mode }) // 8.3 m/s reads as a bike
        assertEquals(Doing.VEHICLE, TrailMath.guess(15.0))
    }

    @Test fun placesFindHomeAndWorkAndCommutes() {
        val days = (0L until 10).map { k -> day.minusDays(k) }.filter { it.dayOfWeek.value <= 5 }.map { d -> TrailMath.day(d, dayPts(d), marks(d), null, z) }
        val now = at(23, 0)
        val stays = days.flatMap { PlaceMath.stays(it, z, now) }
        val ps = PlaceMath.places(stays, emptyList(), z, { 64 }, { 2 })
        assertEquals(PlaceKind.HOME, ps.first { TrackMath.dist(it.lat, it.lon, home.first, home.second) < 150 }.guess)
        assertEquals(PlaceKind.WORK, ps.first { TrackMath.dist(it.lat, it.lon, work.first, work.second) < 150 }.guess)
        assertEquals(64, ps.first().avgHr)
        val named = listOf(Place(1, home.first, home.second, PlaceKind.HOME), Place(2, work.first, work.second, PlaceKind.WORK))
        val c = PlaceMath.commutes(days, named, z, now)
        assertEquals(days.size * 2, c.size)
        assertEquals(30, c.first { it.toWork }.minutes)
        assertEquals(35, c.first { !it.toWork }.minutes)
        assertEquals(82, c.first().hr)
        assertEquals(Place(3, 0.12345, -0.5, PlaceKind.GYM), Place.parse(Place(3, 0.12345, -0.5, PlaceKind.GYM).line()))
    }

    @Test fun doorStepCalm() {
        val arrive = at(18, 37)
        // made-up minutes: 96 on arrival, falling 4 a minute to 64
        val hr = { t: Long -> val k = ((t - arrive) / 60_000).toInt(); maxOf(64, 96 - 4 * k) }
        assertEquals(7, PlaceMath.settle(arrive, 60, hr)) // 68 at minute 7, then 3 minutes in a row at or under 70
        assertNull(PlaceMath.settle(arrive, 40, hr))
        assertNull(PlaceMath.settle(arrive, 60) { null })
    }

    @Test fun heatAndFog() {
        val pts = loop(at(7), 4 * 3600, home.first, home.second, 400.0, 4.0, step = 5, bpm = 120)
        val stays = listOf(Stay(work.first, work.second, at(9), at(17)))
        val cells = Grid.heat(pts, stays, { 61 })
        val calm = cells.minBy { it.bpm }
        assertEquals(61.0, calm.bpm, 1e-9)
        assertTrue(TrackMath.dist(calm.lat, calm.lon, work.first, work.second) < 10)
        assertTrue(cells.any { it.bpm == 120.0 })
        val (lit, share) = Grid.fog(pts, home.first, home.second)
        // a 2.5 km loop of 25 m cells lights about 100 of the 20,000 in a 2 km circle
        assertTrue("lit ${lit.size}", lit.size in 90..170)
        assertEquals(lit.size / (PI * 2000 * 2000 / 625), share, 1e-9)
    }

    @Test fun sunTimesAtTheEquator() {
        val (rise, set) = Sun.times(LocalDate.of(2030, 3, 20), 0.0, 0.0, z)!!
        // about 06:04 and 18:11 UTC at 0, 0 near the equinox
        assertEquals(at(6, 4, LocalDate.of(2030, 3, 20)).toDouble(), rise.toDouble(), 5 * 60_000.0)
        assertEquals(at(18, 11, LocalDate.of(2030, 3, 20)).toDouble(), set.toDouble(), 5 * 60_000.0)
        assertNull(Sun.times(LocalDate.of(2030, 6, 21), 80.0, 0.0, z)) // midnight sun
        val d = TrailMath.day(day, dayPts(), marks(), null, z)
        // the walk (25 min) and the run (30 min) in daylight; the drives do not count
        assertEquals(55, Sun.outdoorMinutes(d, at(6), at(20)))
        assertEquals(25, Sun.outdoorMinutes(d, at(6), at(18, 20))) // a sunset before the run: only the walk
    }

    @Test fun heightAndSlopeAdjustedPace() {
        // a straight 2 km climb of 100 m at 3 m/s, GPS height noisy by 6 m
        val pts = (0..666).map { k -> Pt(k * 1000L, 0.5 + k * 3 / m, 0.5, 5f, 100.0 + k * 3 * 0.05 + if (k % 2 == 0) 6.0 else -6.0, 3f, 150) }
        val prof = Height.profile(pts, emptyList())
        assertEquals(100.0, prof.last().second - prof.first().second, 12.0)
        assertTrue(Height.climb(prof) < 130) // smoothing keeps most of the noise out
        // with a pressure sensor: 100 m up is about 11.9 hPa down near sea level
        val hpa = pts.map { it.t to (1013.25 - (it.t / 1000) * 3 * 0.05 * 0.1189).toFloat() }
        val baro = Height.profile(pts, hpa)
        assertEquals(100.0, baro.last().second - baro.first().second, 3.0)
        assertTrue(Height.climb(baro) < 110)
        val flat = Height.flatPace(pts, baro)!!
        assertTrue("uphill adjusted pace $flat should be faster than the raw 333 s/km", flat < 300)
        assertEquals(3.6, Height.cost(0.0), 1e-9)
        assertTrue(Height.cost(0.1) > Height.cost(0.0) && Height.cost(-0.1) < Height.cost(0.0))
    }

    @Test fun weatherParsesTheFreeServiceReply() {
        val f = """{"latitude":0.5,"current_units":{"temperature_2m":"°C"},"current":{"time":"2030-03-13T12:00","interval":900,"temperature_2m":29.4,"relative_humidity_2m":78,"uv_index":9.15},"daily":{"time":["2030-03-13"],"temperature_2m_max":[31.2]}}"""
        val a = """{"current":{"time":"2030-03-13T12:00","us_aqi":42}}"""
        val w = Weather.parse(5L, f, a)!!
        assertEquals(29.4, w.tempC!!, 1e-9)
        assertEquals(78.0, w.humidity!!, 1e-9)
        assertEquals(9.15, w.uv!!, 1e-9)
        assertEquals(42.0, w.aqi!!, 1e-9)
        assertEquals(31.2, w.tMax!!, 1e-9)
        assertEquals(w, Wx.parse(w.line()))
        assertNull(Weather.parse(5L, null, null))
        assertTrue(Weather.url(12.345678, -0.98765).contains("latitude=12.35&longitude=-0.99"))
    }

    @Test fun ghostAheadAndBehind() {
        val old = line(0, 600, home, 0.5 to 0.5 + 1800 / m, step = 5, bpm = 150) // 1.8 km in 10 min
        val (ahead, hr) = Ghost.compare(old, 900.0, 280.0, 158)!!
        assertEquals(20, ahead) // the ghost took 300 s to 900 m
        assertEquals(8, hr)
        assertEquals(-40, Ghost.compare(old, 900.0, 340.0, null)!!.first)
        assertNull(Ghost.compare(old, 5_000.0, 900.0, null))
    }

    @Test fun segmentsFromRepeatedLoops() {
        val runs = (0 until 4).map { k -> loop(at(18, 50, day.minusDays(k.toLong())), 1620 + k * 60, home.first, home.second, 600.0, 1.0, bpm = 150) }
        val segs = Segments.find(runs)
        assertTrue(segs.isNotEmpty())
        val s = segs.first()
        assertEquals(4, s.passes.size)
        assertTrue(s.metres in 400.0..3000.0)
        // the newest run was the fastest
        assertTrue(s.newBest)
        assertTrue(Segments.find(runs.take(1)).isEmpty())
    }

    @Test fun turnAroundAndArrow() {
        val c = TurnCfg(true, true, 40, 4000)
        assertFalse(Turn.half(c, 19 * 60, 0.0))
        assertTrue(Turn.half(c, 20 * 60, 0.0))
        assertTrue(Turn.half(c.copy(byTime = false), 0, 2000.0))
        assertEquals(c, TurnCfg.parse(c.line()))
        assertEquals(90.0, Turn.bearing(0.0, 0.0, 0.0, 1.0), 0.01)
        // heading east, the start is behind: the arrow points back (180)
        val out = line(0, 300, home, 0.5 to 0.505)
        assertEquals(180.0, Turn.arrow(out)!!, 1.0)
    }

    @Test fun safetyAsksThenSendsOnce() {
        val c = SafetyCfg(true, 10, "+15550100")
        assertEquals(Safety.Step.NONE, Safety.step(c, true, 0L, 9 * 60_000L, 0, false))
        assertEquals(Safety.Step.ASK, Safety.step(c, true, 0L, 10 * 60_000L, 0, false))
        assertEquals(Safety.Step.NONE, Safety.step(c, true, 0L, 10 * 60_000L + 30_000, 10 * 60_000L, false))
        assertEquals(Safety.Step.SEND, Safety.step(c, true, 0L, 11 * 60_000L, 10 * 60_000L, false))
        assertEquals(Safety.Step.NONE, Safety.step(c, true, 0L, 12 * 60_000L, 10 * 60_000L, true)) // once
        assertEquals(Safety.Step.NONE, Safety.step(c, false, 0L, 20 * 60_000L, 0, false)) // only on a recorded outing
        assertEquals(Safety.Step.NONE, Safety.step(c.copy(number = "12"), true, 0L, 20 * 60_000L, 0, false))
        assertEquals(c, SafetyCfg.parse(c.line()))
        assertTrue(Safety.text(0.5, 0.5).contains("q=0.50000,0.50000"))
    }

    @Test fun gpxAndTrailCfg() {
        val pts = line(at(8), 20, home, work, step = 5) + line(at(9), 10, work, home, step = 5)
        val g = TrailMath.gpx(pts, "Made-up & day")
        assertTrue(g.contains("<name>Made-up &amp; day</name>"))
        assertEquals(pts.size, Regex("<trkpt ").findAll(g).count())
        assertEquals(2, Regex("<trkseg>").findAll(g).count()) // the gap starts a new segment
        assertTrue(g.contains("<gpxtpx:hr>82</gpxtpx:hr>"))
        val c = TrailCfg(true, 123L, false)
        assertEquals(c, TrailCfg.parse(c.line()))
        assertEquals(TrailCfg(), TrailCfg.parse(null))
        assertEquals(listOf(Triple("GPS", 2, 1), Triple("NavIC", 1, 0)), Sky.counts(listOf(Sat(1, 3, 0f, 40f, 30f, true), Sat(1, 5, 0f, 10f, 20f, false), Sat(7, 2, 0f, 50f, 25f, false))))
        assertNotNull(pearson(listOf(1.0, 2.0, 3.0, 4.0, 5.0), listOf(2.0, 4.0, 6.0, 8.0, 10.0)))
        assertEquals(1.0, pearson(listOf(1.0, 2.0, 3.0, 4.0, 5.0), listOf(2.0, 4.0, 6.0, 8.0, 10.0))!!, 1e-9)
        assertTrue(abs(Turn.bearing(0.0, 0.0, 1.0, 0.0)) < 0.01)
    }
}
