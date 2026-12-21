package app.small.airlive

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sin

/**
 * Air Live 5.2 row 16, fork C1 (critic round 2 findings): C-38 a time-zone change never moves or overwrites the live heart
 * seconds and HRV, C-27 failure 2 the live seconds wait for the key store instead of being lost, C-32 part 2 the pursuer's
 * clock starts at the first counted fix, C-44 the outing pacing grades from the barometer or from real hills only, C-45
 * the skipping heart averaged over the skipping only. Made-up values only.
 */
class Row16C1Test {
    @get:Rule val tmp = TemporaryFolder()

    private val was: TimeZone = TimeZone.getDefault()
    private val ist = ZoneId.of("Asia/Kolkata")
    private val london = ZoneId.of("Europe/London")
    private val d = LocalDate.of(2026, 12, 10)

    @After fun back() {
        TimeZone.setDefault(was)
        SafeIo.askAgain = null
        SafeIo.reset()
    }

    private fun at(z: ZoneId, h: Int, m: Int, day: LocalDate = d): Long = day.atTime(h, m).atZone(z).toInstant().toEpochMilli()
    private fun phoneIn(z: ZoneId) = TimeZone.setDefault(TimeZone.getTimeZone(z))
    private fun bpm(b: ByteArray, sec: Int): Int = b[sec].toInt() and 0xFF

    // ------------------------------------------------------------ C-38 live heart seconds after a flight

    /** India to London on the same date: London's 08:00 (13:30 in India) never lands on India's 08:00; both read at their own times. */
    @Test fun c38_aFlightWestOnTheSameDateOverwritesNothing() {
        phoneIn(ist)
        val dir = tmp.newFolder("lh")
        val st = LiveHeartStore(dir)
        for (s in 0 until 60) st.onBpm(at(ist, 8, 0) + s * 1000L, 70) // 02:30 UTC
        st.flush()
        phoneIn(london)
        for (s in 0 until 60) st.onBpm(at(london, 8, 0) + s * 1000L, 90) // 08:00 UTC = 13:30 in India
        st.flush()
        // the app closed on the flight and started again in London: it goes on in the same file, from that file's start
        val st2 = LiveHeartStore(dir)
        for (s in 0 until 60) st2.onBpm(at(london, 9, 0) + s * 1000L, 100)
        st2.flush()
        val inLondon = LiveHeartStore(dir).seconds(d)!!
        assertEquals(24 * 3600, inLondon.size)
        assertEquals(70, bpm(inLondon, (2 * 60 + 30) * 60)) // 08:00 in India = 02:30 in London
        assertEquals(90, bpm(inLondon, 8 * 3600))
        assertEquals(100, bpm(inLondon, 9 * 3600))
        assertEquals(0, bpm(inLondon, 8 * 3600 - 1))
        phoneIn(ist)
        val inIndia = LiveHeartStore(dir).seconds(d)!!
        assertEquals(70, bpm(inIndia, 8 * 3600))
        assertEquals(90, bpm(inIndia, (13 * 60 + 30) * 60))
        assertEquals(100, bpm(inIndia, (14 * 60 + 30) * 60))
        // the merged day reads the same way (the heart graph)
        val day = HeartMerge.day(d, ist, { LiveHeartStore(dir).seconds(it) }, { null }, null, at(ist, 23, 59), 0)!!
        assertEquals(70, day.bpm[8 * 60])
        assertEquals(90, day.bpm[13 * 60 + 30])
    }

    /** Flying west past the end of the day the file began in: the file runs on (no reading dropped) and each zone reads it right. */
    @Test fun c38_aDayThatRunsOnPastItsEndIsReadBesideItsNeighbours() {
        phoneIn(ist)
        val dir = tmp.newFolder("lh2")
        val st = LiveHeartStore(dir)
        st.onBpm(at(ist, 10, 0), 70)
        phoneIn(london)
        // 23:00 in London on the same date = 04:30 the next day in India: past the end of the India day the file began in
        for (s in 0 until 60) st.onBpm(at(london, 23, 0) + s * 1000L, 120)
        st.flush()
        assertEquals(listOf(d), LiveHeartStore(dir).days())
        assertEquals(120, bpm(LiveHeartStore(dir).seconds(d)!!, 23 * 3600))
        phoneIn(ist)
        val next = LiveHeartStore(dir).seconds(d.plusDays(1))!!
        assertEquals(120, bpm(next, (4 * 60 + 30) * 60))
        assertTrue(LiveHeartStore(dir).seconds(d)!!.none { (it.toInt() and 0xFF) == 120 })
        // the next London day opens from London's midnight
        phoneIn(london)
        val st3 = LiveHeartStore(dir)
        st3.onBpm(at(london, 1, 0, d.plusDays(1)), 80)
        st3.flush()
        assertEquals(80, bpm(LiveHeartStore(dir).seconds(d.plusDays(1))!!, 3600))
    }

    /** No zone change: the same seconds as before; a day kept before 5.2 (no start line) reads from its midnight as before. */
    @Test fun c38_noFlightReadsAsBefore() {
        val z = ZoneOffset.UTC
        val dir = tmp.newFolder("lh3")
        File(dir, "2026-12-09.bin").writeBytes(ByteArray(86_400).also { it[43_200] = 66 })
        val st = LiveHeartStore(dir, z)
        for (s in 0 until 10) st.onBpm(at(z, 12, 0) + s * 1000L, 75)
        st.flush()
        val f = File(dir, "$d.bin")
        assertEquals(43_210L, f.length())
        assertEquals(listOf("$d,${at(z, 0, 0)},86400"), File(dir, DayStarts.NAME).readLines())
        assertEquals(75, bpm(LiveHeartStore(dir, z).seconds(d)!!, 43_200))
        assertEquals(66, bpm(LiveHeartStore(dir, z).seconds(LocalDate.of(2026, 12, 9))!!, 43_200))
        assertEquals(listOf(LocalDate.of(2026, 12, 9), d), LiveHeartStore(dir, z).days())
    }

    // ------------------------------------------------------------ C-38 live HRV

    @Test fun c38_liveHrvKeepsItsBinsAcrossAFlight() {
        phoneIn(ist)
        val dir = tmp.newFolder("hrv")
        val st = LiveHrvStore(dir)
        st.onRr(at(ist, 8, 0), List(41) { if (it % 2 == 0) 800 else 820 }) // RMSSD 20
        st.flush()
        phoneIn(london)
        st.onRr(at(london, 8, 0), List(41) { if (it % 2 == 0) 800 else 840 }) // RMSSD 40, 13:30 in India
        st.flush()
        val inLondon = LiveHrvStore(dir).rmssd(d)!!
        assertEquals(20f, inLondon[30], 0.01f) // 02:30
        assertEquals(40f, inLondon[96], 0.01f) // 08:00
        phoneIn(ist)
        val inIndia = LiveHrvStore(dir).rmssd(d)!!
        assertEquals(20f, inIndia[96], 0.01f)
        assertEquals(40f, inIndia[162], 0.01f)
    }

    // ------------------------------------------------------------ C-27 failure 2 live seconds while the key store is down

    private val key = GcmKey.soft(ByteArray(32) { it.toByte() })

    @Test fun c27_liveSecondsWaitForTheKeyStoreAndAreNeverLost() {
        val z = ZoneOffset.UTC
        val dir = tmp.newFolder("lh27")
        SafeIo.setUp(key, true)
        val a = LiveHeartStore(dir, z)
        for (s in 0 until 60) a.onBpm(at(z, 12, 0) + s * 1000L, 80)
        a.flush()
        val f = File(dir, "$d.bin")
        assertTrue(SafeIo.sealed(f))
        val sealedBefore = f.readBytes()
        // the next start: the key store does not answer
        SafeIo.reset()
        var asked = 0
        SafeIo.askAgain = { asked++ }
        SafeIo.setUp(null, false)
        val b = LiveHeartStore(dir, z)
        for (s in 60 until 120) b.onBpm(at(z, 12, 0) + s * 1000L, 90)
        b.flush()
        assertArrayEquals(sealedBefore, f.readBytes()) // not written over, never plain, never as less
        assertTrue(b.waiting())
        assertTrue(asked > 0)
        assertEquals(90, bpm(b.seconds(d)!!, 43_260)) // held in memory meanwhile
        b.flush()
        assertTrue(b.waiting())
        // it answers: the held seconds go in beside the earlier ones
        SafeIo.setUp(key, true)
        b.flush()
        assertFalse(b.waiting())
        val back = LiveHeartStore(dir, z).seconds(d)!!
        assertEquals(80, bpm(back, 43_200))
        assertEquals(80, bpm(back, 43_259))
        assertEquals(90, bpm(back, 43_260))
        assertEquals(90, bpm(back, 43_319))
    }

    @Test fun c27_aDayHeldBackIsWrittenAfterMidnightToo() {
        val z = ZoneOffset.UTC
        val dir = tmp.newFolder("lh27b")
        SafeIo.setUp(key, true)
        LiveHeartStore(dir, z).apply { onBpm(at(z, 22, 0), 70); flush() }
        SafeIo.reset()
        SafeIo.setUp(null, false)
        val b = LiveHeartStore(dir, z)
        b.onBpm(at(z, 23, 0), 95)
        b.onBpm(at(z, 1, 0, d.plusDays(1)), 60) // the next day opens while yesterday waits
        b.flush()
        assertTrue(b.waiting())
        assertEquals(95, bpm(b.seconds(d)!!, 23 * 3600))
        SafeIo.setUp(key, true)
        b.flush()
        assertFalse(b.waiting())
        val back = LiveHeartStore(dir, z).seconds(d)!!
        assertEquals(70, bpm(back, 22 * 3600))
        assertEquals(95, bpm(back, 23 * 3600))
    }

    @Test fun c27_liveHrvWaitsTooAndAddsItsBins() {
        val z = ZoneOffset.UTC
        val dir = tmp.newFolder("hrv27")
        SafeIo.setUp(key, true)
        LiveHrvStore(dir, z).apply { onRr(at(z, 8, 0), List(21) { if (it % 2 == 0) 800 else 820 }); flush() } // 20 differences
        SafeIo.reset()
        SafeIo.setUp(null, false)
        val b = LiveHrvStore(dir, z)
        b.onRr(at(z, 8, 1), List(21) { if (it % 2 == 0) 800 else 820 }) // 20 more in the same 5 minutes
        b.flush()
        SafeIo.setUp(key, true)
        b.flush()
        // 40 differences of 20 ms: shown (30 needed), RMSSD 20
        assertEquals(20f, LiveHrvStore(dir, z).rmssd(d)!![96], 0.01f)
    }

    // ------------------------------------------------------------ C-32 part 2 the pursuer's clock

    private val lat0 = 46.5
    private fun north(m: Double) = lat0 + m / 111_195.0

    /** Pace mode, no GPS fix for 2:50, then Stop: nothing held off, nothing kept (it read "Held off 2:50"). */
    @Test fun c32_noFixNoClockNoRecord() {
        val t0 = 1_700_000_000_000L
        var now = t0
        val p = PursuerTest(LabEnv(now = { now }), "pace:360")
        p.start(t0)
        for (s in 0..170) { now = t0 + s * 1000L; p.onTick(now) }
        val v = p.view()
        assertTrue(v.waitingGps)
        assertEquals(0, v.secs)
        assertEquals(PursuerTest.GRACE_S, v.grace)
        assertTrue(v.gapTrace.isEmpty())
        p.stop(now)
        assertTrue(p.results().isEmpty())
    }

    /** The first fix comes a minute after Start: the clock and the grace start there. */
    @Test fun c32_theClockStartsAtTheFirstCountedFix() {
        val t0 = 1_700_000_000_000L
        var now = t0
        val p = PursuerTest(LabEnv(now = { now }), "pace:360")
        p.start(t0)
        for (s in 0 until 60) { now = t0 + s * 1000L; p.onTick(now) }
        val v = 1000.0 / 360 // the target's own speed: the gap holds
        for (s in 60..260) {
            now = t0 + s * 1000L
            p.onFix(LabFix(now, north(v * (s - 60)), 9.5, 5f, v.toFloat(), null))
            p.onTick(now)
            if (s == 65) assertEquals(5, p.view().grace)
        }
        val r = p.view()
        assertFalse(r.waitingGps)
        assertEquals(200, r.secs)
        assertNull(r.caughtAt)
        p.stop(now)
        val kept = p.results().single()
        assertEquals(200.0, kept.value, 0.0)
    }

    // ------------------------------------------------------------ C-44 the outing pacing grades

    private val t0 = 1_700_000_000_000L

    /** An even flat run at 6:00 a km with 2-5 m of GPS height wander: no slope read, so it scores even (it read 83-92). */
    @Test fun c44_gpsWanderOnAFlatRunIsNoSlope() {
        val v = 1000.0 / 360
        val rnd = java.util.Random(7)
        val pts = List(1800) { s ->
            val wander = 2.5 * sin(2 * PI * s / 240) + 1.5 * sin(2 * PI * s / 97) + rnd.nextGaussian() * 0.6
            Pt(t0 + s * 1000L, north(v * s), 9.5, 5f, 100 + wander, v.toFloat(), 150)
        }
        val p = (PacingMath.of(pts) as PacingResult.Ok).p
        assertTrue(p.minutes.all { it.grade == 0.0 })
        assertEquals(100, p.evenness)
        assertEquals(PacingSplit.EVEN, p.split)
    }

    /** A real 6 % hill read from GPS keeps its grade, and the flat before it stays flat. */
    @Test fun c44_aRealHillFromGpsKeepsItsGrade() {
        val pts = ArrayList<Pt>()
        var dist = 0.0
        var h = 50.0
        val rnd = java.util.Random(3)
        for (s in 0 until 1500) {
            val climbing = s >= 600 && s < 1200
            val vv = if (climbing) 2.2 else 3.0
            pts += Pt(t0 + s * 1000L, north(dist), 9.5, 5f, h + rnd.nextGaussian() * 1.0, vv.toFloat(), 150)
            dist += vv
            if (climbing) h += 0.06 * vv
        }
        val p = (PacingMath.of(pts) as PacingResult.Ok).p
        assertTrue(p.minutes.filter { it.k in 1..8 }.all { abs(it.grade!!) < 0.005 }) // the flat first 10 minutes
        assertEquals(6.0, p.minutes.first { it.k == 14 }.grade!! * 100, 0.8)
    }

    private fun hpaAt(h: Double): Float = (1013.25 * (1 - h / 44_330.0).pow(5.255)).toFloat()

    /** With the phone's barometer over the route its heights give the grades (the route's GPS has no height at all). */
    @Test fun c44_theBarometerGivesTheGrades() {
        val pts = ArrayList<Pt>()
        val hpa = ArrayList<Pair<Long, Float>>()
        var dist = 0.0
        var h = 200.0
        for (s in 0 until 1200) {
            val climbing = (s / 300) % 2 == 0
            val vv = if (climbing) 2.4 else 3.6
            val t = t0 + s * 1000L
            pts += Pt(t, north(dist), 9.5, 5f, null, vv.toFloat(), 150)
            hpa += t to hpaAt(h)
            dist += vv
            h += (if (climbing) 0.05 else -0.05) * vv
        }
        val p = (PacingMath.of(pts, hpa = hpa) as PacingResult.Ok).p
        assertTrue(p.hills)
        assertEquals(5.0, p.minutes.first { it.k == 2 }.grade!! * 100, 0.6)
        assertEquals(-5.0, p.minutes.first { it.k == 7 }.grade!! * 100, 0.6)
        // without it, no height at all: the plain paces
        assertFalse((PacingMath.of(pts) as PacingResult.Ok).p.hills)
        // the barometer's own wobble on a flat route is no slope
        val flat = List(1200) { s -> Pt(t0 + s * 1000L, north(3.0 * s), 9.5, 5f, null, 3f, 150) }
        val jitter = java.util.Random(11)
        val flatHpa = flat.map { it.t to (hpaAt(100.0) + (jitter.nextGaussian() * 0.04).toFloat()) }
        val q = (PacingMath.of(flat, hpa = flatHpa) as PacingResult.Ok).p
        assertTrue(q.minutes.all { abs(it.grade!!) < 0.002 })
        assertEquals(100, q.evenness)
    }

    // ------------------------------------------------------------ C-45 the skipping heart

    /** 2 min skipping at 120 a minute (HR 160), a 5-min pause (HR 90), 20 s more (HR 150): 132 beats per 100 jumps, not 93. */
    @Test fun c45_aPauseNeverLowersTheSkippingHeart() {
        val jumps = ArrayList<Long>()
        val reads = ArrayList<Pair<Long, Int>>()
        for (k in 0..240) jumps += t0 + k * 500L // 0-120 s
        for (s in 0..120) reads += t0 + s * 1000L to 160
        for (s in 121..420) reads += t0 + s * 1000L to 90
        val back = t0 + 420_000L
        for (k in 0..40) jumps += back + k * 500L // 420-440 s
        for (s in 0..20) reads += back + s * 1000L to 150
        val hr = SkipMath.avgHrSkipping(reads, jumps)!!
        val per = SkipMath.per100(hr.first, SkipMath.perMin(jumps)!!)
        assertEquals(132.1, per, 0.6)
        // the old average from the first jump to the last took the pause in
        val old = SkipMath.avgHr(reads, jumps.first(), jumps.last())!!
        assertEquals(93.2, SkipMath.per100(old.first, SkipMath.perMin(jumps)!!), 0.6)
        assertNull(SkipMath.avgHrSkipping(reads, listOf(t0)))
    }
}
