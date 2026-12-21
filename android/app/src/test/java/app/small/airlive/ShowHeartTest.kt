package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

/** 4.2 fork C: the moments (G12 / G13 / G18), their sounds, the monitor trace (G6) and today's model (G7 / G8), on made-up data. */
class ShowHeartTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day0: Instant = LocalDate.of(2030, 3, 13).atStartOfDay(zone).toInstant()
    private val t0 = day0.toEpochMilli() + 10 * 3_600_000L // 10:00

    /** Age 35, resting 60: zones from 123 bpm (zone 1) to 173 bpm (zone 5). */
    private val base = UiState(connected = true, hrStaleS = 0, age = 35, restTyped = 60)
    private val z = base.zones!!
    private fun bpmIn(n: Int) = if (n == 0) z.bounds[0] - 10 else z.rangeOf(n).first + 1

    /** Feeds [secs] seconds of zone [n] from second [from]; returns the moments seen. */
    private fun MomentWatch.run(from: Int, secs: Int, n: Int?, st: UiState = base): List<Moment> = (from until from + secs).mapNotNull { s ->
        val u = if (n == null) st.copy(bpm = null) else st.copy(bpm = bpmIn(n))
        second(t0 + s * 1000L, u)
    }

    @Test fun zoneChangeNeedsFifteenSecondsHeld() {
        val w = MomentWatch(zone)
        assertTrue("the first zone is never a moment", w.run(0, 60, 1).isEmpty())
        val m = w.run(60, 40, 3)
        assertEquals(1, m.size)
        assertEquals(MomentKind.ZONE_UP, m[0].kind)
        assertEquals(3, m[0].zone)
        assertEquals("Zone 3 · Aerobic · ${bpmIn(3)} bpm", m[0].words)
        // held 15 s: seen at second 60 + 15
        assertEquals(t0 + 75_000L, m[0].at)
    }

    @Test fun flickerAcrossABoundaryMakesNoMoment() {
        val w = MomentWatch(zone)
        w.run(0, 30, 2)
        val seen = (30 until 200).mapNotNull { s -> w.second(t0 + s * 1000L, base.copy(bpm = bpmIn(if (s % 6 < 3) 2 else 3))) }
        assertTrue(seen.isEmpty())
    }

    @Test fun zoneMomentsAreAtLeastThirtySecondsApart() {
        val w = MomentWatch(zone)
        w.run(0, 20, 1)
        assertEquals(1, w.run(20, 16, 2).size) // moment at 35 s
        assertTrue("a second change 16 s later stays quiet", w.run(36, 16, 3).isEmpty())
        assertEquals(1, w.run(52, 40, 2).size) // after the gap the next change shows
    }

    @Test fun topZoneRestAndBelowZones() {
        val w = MomentWatch(zone)
        w.run(0, 20, 3)
        val top = w.run(20, 40, 5)
        assertEquals(MomentKind.TOP_ZONE, top.single().kind)
        assertEquals("Zone 5 · Peak · ${bpmIn(5)} bpm", top.single().words)
        val rest = w.run(60, 40, 0)
        assertEquals(MomentKind.REST, rest.single().kind)
        assertTrue(rest.single().words.startsWith("Back to rest"))
        // from zone 1 only down to below zones is a plain zone-down
        w.run(100, 40, 1)
        val down = w.run(140, 40, 0)
        assertEquals(MomentKind.ZONE_DOWN, down.single().kind)
        assertTrue(down.single().words.startsWith("Below zones"))
    }

    @Test fun staleOrMissingReadingsMakeNoMomentAndAMinuteGapStartsOver() {
        val w = MomentWatch(zone)
        w.run(0, 20, 1)
        assertTrue(w.run(20, 40, 4, base.copy(hrStaleS = 3)).isEmpty())
        assertTrue(w.run(60, 70, null).isEmpty())
        // after more than a minute without a reading the next zone is a fresh start, not a change
        assertTrue(w.run(130, 40, 4).isEmpty())
        // no zones known: nothing
        val nz = MomentWatch(zone)
        assertTrue(nz.run(0, 100, 4, base.copy(age = null)).isEmpty())
    }

    private fun bd(n: Long) = BandDay(null, emptyMap(), steps = n, readAt = day0)
    private fun steps(n: Long) = base.copy(bpm = null, history = bd(n))

    @Test fun goalOnceADayAfterSeeingStepsUnderIt() {
        val w = MomentWatch(zone)
        assertNull(w.second(t0, steps(9_200)))
        val g = w.second(t0 + 1000, steps(10_040))
        assertEquals(MomentKind.GOAL, g!!.kind)
        assertEquals("Steps goal · 10,000", g.words)
        assertNull(w.second(t0 + 2000, steps(11_000)))
        // the next day: under, then over again
        val next = t0 + 86_400_000L
        assertNull(w.second(next, steps(12_000))) // yesterday's total read after midnight: never seen under today
        assertNull(w.second(next + 1000, steps(300)))
        assertEquals(MomentKind.GOAL, w.second(next + 2000, steps(10_001))!!.kind)
    }

    @Test fun firstReadPastTheGoalNeverFires() {
        val w = MomentWatch(zone)
        assertNull(w.second(t0, steps(13_000)))
        assertNull(w.second(t0 + 1000, steps(13_500)))
    }

    private val today = LocalDate.of(2030, 3, 13)
    private fun rec(stepsBest: Int = 12_000, rest: Double = 55.0, restDay: LocalDate = today.minusDays(20), todaySteps: Long? = 10_500) = // first read already past the 10,000 goal: no goal moment that day
        base.copy(bpm = null, history = todaySteps?.let { bd(it) },
            ins = Ins(today, records = Records(today.minusDays(5) to stepsBest, today.minusDays(3) to 470, restDay to rest, today.minusDays(9) to 61.0, null, 0, 40)))

    @Test fun recordsFireOnANewBestOnceADay() {
        val w = MomentWatch(zone)
        assertNull("the first read only sets the bests", w.second(t0, rec()))
        assertNull(w.second(t0 + 1000, rec(todaySteps = 11_000)))
        val r = w.second(t0 + 2000, rec(todaySteps = 12_210))
        assertEquals(MomentKind.RECORD, r!!.kind)
        assertEquals("Personal best · 12,210 steps", r.words)
        assertNull("more steps the same day: no second moment", w.second(t0 + 3000, rec(todaySteps = 13_000)))
        val low = w.second(t0 + 4000, rec(todaySteps = 13_000, rest = 52.0, restDay = today.minusDays(1)))
        assertEquals("Lowest resting heart rate · 52 bpm", low!!.words)
    }

    @Test fun anOlderDayFilledInLaterIsNotAMoment() {
        val w = MomentWatch(zone)
        w.second(t0, rec())
        assertNull(w.second(t0 + 1000, rec(rest = 50.0, restDay = today.minusDays(10))))
        // and the best moved with it: a later 51 is not a record
        assertNull(w.second(t0 + 2000, rec(rest = 51.0, restDay = today)))
    }

    @Test fun oneMomentASecondTheOthersWait() {
        val w = MomentWatch(zone)
        // zone 1 settled and steps seen under the goal
        (0 until 20).forEach { w.second(t0 + it * 1000L, base.copy(bpm = bpmIn(1), history = bd(9_000))) }
        val seen = (20 until 45).mapNotNull { w.second(t0 + it * 1000L, base.copy(bpm = bpmIn(2), history = bd(if (it >= 35) 10_100 else 9_000))) }
        assertEquals(listOf(MomentKind.ZONE_UP, MomentKind.GOAL), seen.map { it.kind })
        assertEquals(1, seen[1].n - seen[0].n)
        assertEquals(t0 + 36_000L, seen[1].at)
    }

    @Test fun momentSoundsAreShortCleanAndTheSameEachTime() {
        for (k in MomentKind.entries) {
            val a = MomentSound.pcm(k)
            val secs = a.size / Sonic.RATE.toDouble()
            assertTrue("$k length $secs", secs in 0.4..1.2)
            val peak = a.maxOf { abs(it.toInt()) }
            assertTrue("$k peak $peak", peak in 16_000..26_000)
            assertEquals("$k starts silent", 0, a.first().toInt())
            assertArrayEquals(a, MomentSound.pcm(k))
        }
        // up and down are the same notes in opposite order: their sound differs
        assertFalse(MomentSound.pcm(MomentKind.ZONE_UP).contentEquals(MomentSound.pcm(MomentKind.ZONE_DOWN)))
    }

    // ---------------------------------------------------------------- 5.2 G-a: G12 tunnel and sea, G13 burst

    @Test fun warpTunnelRunsOutwardFasterAndFasterAndLeavesTheMiddleClear() {
        val w = 1080f; val h = 2340f
        val d = WarpTunnel.reach(w, h)
        val vx = WarpTunnel.VX * w; val vy = WarpTunnel.VY * h
        // nothing before it starts or after its 1.5 s run; lines in between
        assertTrue(WarpTunnel.lines(0f, w, h).isEmpty())
        assertTrue(WarpTunnel.lines(WarpTunnel.RUN, w, h).isEmpty())
        assertTrue(WarpTunnel.lines(2_000f, w, h).isEmpty())
        assertTrue(WarpTunnel.frames(WarpTunnel.RUN).isEmpty())
        // the tunnel-vision veil only while the lines run, never more than half-opaque at the corners
        assertEquals(0f, WarpTunnel.veil(0f)); assertEquals(0f, WarpTunnel.veil(WarpTunnel.RUN))
        assertTrue(WarpTunnel.veil(700f) in 0.3f..WarpTunnel.VEIL)
        val mid = WarpTunnel.lines(700f, w, h)
        assertTrue("${mid.size} lines", mid.size in 20..WarpTunnel.N)
        // the middle stays clear: no end of any line inside the clear radius, at any frame
        for (ms in 16..1_480 step 16) for (l in WarpTunnel.lines(ms.toFloat(), w, h)) {
            for ((x, y) in listOf(l.x0 to l.y0, l.x1 to l.y1)) {
                val r = kotlin.math.hypot(x - vx, y - vy) / d
                assertTrue("r $r at $ms ms", r >= WarpTunnel.CLEAR_R - 1e-4f)
            }
            assertTrue(l.alpha in 0f..1f)
        }
        // every line moves outward each frame, or wraps back to the far end (a new line near the middle); never inward
        for (i in 0 until WarpTunnel.N) for (ms in 0..1_480 step 16) {
            val a = WarpTunnel.radius(i, ms.toFloat()); val b = WarpTunnel.radius(i, ms + 16f)
            assertTrue("line $i at $ms: $a -> $b", b >= a || b < 0.3f)
        }
        // the jump builds: travel only grows, the lines are longer late in the run than early on
        for (ms in 0..1_490 step 10) assertTrue(WarpTunnel.travel(ms + 10f) > WarpTunnel.travel(ms.toFloat()))
        fun meanLen(ms: Float) = WarpTunnel.lines(ms, w, h).map { kotlin.math.hypot(it.x1 - it.x0, it.y1 - it.y0) }.average()
        assertTrue(meanLen(1_150f) > meanLen(350f) * 1.25)
        // the edge frame draws in as the lines go, and is whole before the run ends
        assertEquals(0f, WarpTunnel.landing(900f))
        assertEquals(1f, WarpTunnel.landing(WarpTunnel.RUN), 1e-4f)
        // the same picture every time
        assertEquals(mid, WarpTunnel.lines(700f, w, h))
        for ((s, a) in WarpTunnel.frames(700f)) { assertTrue(s in 0f..1f); assertTrue(a in 0f..0.45f) }
    }

    @Test fun calmSeaStaysLowSlowAndCalm() {
        val w = 1080f; val h = 2340f; val dp = 2.75f
        for (row in 0 until CalmSea.ROWS) {
            // the rows run from the horizon down to the foot, the far ones smaller
            if (row > 0) {
                assertTrue(CalmSea.base(row, h) > CalmSea.base(row - 1, h))
                assertTrue(CalmSea.amp(row) > CalmSea.amp(row - 1))
                assertTrue(CalmSea.alpha(row, 1_500f) > CalmSea.alpha(row - 1, 1_500f))
            }
            for (ms in 0..3_200 step 50) for (x in 0..1_080 step 30) {
                val y = CalmSea.y(row, x.toFloat(), ms.toFloat(), w, h, dp)
                // never in the top two thirds of the screen: the sea stays at the foot
                assertTrue("row $row y $y", y >= h * 0.66f)
                // calm: once risen, each swell stays within its own height of its line
                if (ms >= CalmSea.RISE) assertTrue(kotlin.math.abs(y - CalmSea.base(row, h)) <= CalmSea.amp(row) * dp * 1.01f)
            }
        }
        // slow: a swell moves under a ninth of its wavelength a second (one wavelength every 9 s)
        assertTrue(CalmSea.PERIOD_S >= 8f)
        val row = CalmSea.ROWS - 1
        val lam = CalmSea.wavelength(row, w)
        val c1 = (0..1_080).minBy { CalmSea.y(row, it.toFloat(), 1_000f, w, h, dp) }
        val c2 = ((c1 - (lam / 4).toInt())..(c1 + (lam / 4).toInt())).minBy { CalmSea.y(row, it.toFloat(), 2_000f, w, h, dp) }
        val moved = kotlin.math.abs(c2 - c1)
        assertTrue("moved $moved px in 1 s", moved in 1..(lam / 8f).toInt())
        // it comes up from below (out of sight at the start) and fades out at the end
        assertTrue(CalmSea.y(0, 0f, 0f, w, h, dp) >= h)
        assertEquals(0f, CalmSea.alpha(0, 0f))
        assertEquals(0f, CalmSea.alpha(row, CalmSea.TOTAL))
        // the calm water under the swells rises in with them and goes with them
        assertEquals(0f, CalmSea.veil(0f)); assertEquals(0f, CalmSea.veil(CalmSea.TOTAL))
        assertTrue(CalmSea.veil(1_500f) > 0.5f)
    }

    @Test fun winBurstFollowsTheRingClosingFliesOutOnceAndRecordsHaveMore() {
        val dp = 2.75f; val r = 12f * dp
        // only once the ring has drawn closed, and gone 520 ms later
        assertTrue(WinBurst.lines(WinBurst.START - 1f, 0f, 0f, r, dp, false).isEmpty())
        assertTrue(WinBurst.lines(WinBurst.START + WinBurst.LEN, 0f, 0f, r, dp, true).isEmpty())
        assertNull(WinBurst.ring(100f, r, dp))
        assertEquals(12, WinBurst.lines(400f, 0f, 0f, r, dp, false).size)
        assertEquals(16, WinBurst.lines(400f, 0f, 0f, r, dp, true).size)
        // the rays start outside the ring, fly out without coming back (no bounce) and fade
        var lastIn = 0f; var lastA = 1f
        for (ms in 300..815 step 5) {
            val ls = WinBurst.lines(ms.toFloat(), 0f, 0f, r, dp, false)
            val rin = ls.minOf { kotlin.math.hypot(it.x0, it.y0) }
            assertTrue(rin > r)
            assertTrue("in $rin after $lastIn", rin >= lastIn - 1e-3f)
            assertTrue(ls[0].alpha <= lastA + 1e-6f)
            ls.forEach { assertTrue(kotlin.math.hypot(it.x1, it.y1) >= kotlin.math.hypot(it.x0, it.y0) - 1e-3f) }
            lastIn = rin; lastA = ls[0].alpha
        }
        // a record's rays are long and short in turn, a goal's all the same
        fun len(l: FxLine) = kotlin.math.hypot(l.x1 - l.x0, l.y1 - l.y0)
        val rec = WinBurst.lines(400f, 0f, 0f, r, dp, true)
        assertTrue(len(rec[1]) < len(rec[0]) * 0.8f)
        val goal = WinBurst.lines(400f, 0f, 0f, r, dp, false)
        assertEquals(len(goal[0]), len(goal[1]), 1e-3f)
        // evenly round the ring, the first straight up
        val ls = WinBurst.lines(400f, 0f, 0f, r, dp, false)
        assertEquals(0f, ls[0].x0, 1e-3f)
        assertTrue(ls[0].y0 < 0f)
    }

    @Test fun momentTimelinesFitTheirDrawings() {
        assertEquals(2_000f, MomentTime.total(MomentKind.TOP_ZONE))
        assertEquals(CalmSea.TOTAL, MomentTime.total(MomentKind.REST))
        assertEquals(1_600f, MomentTime.total(MomentKind.GOAL))
        // the tunnel's run and its landed frame end before the top-zone moment fades
        assertTrue(WarpTunnel.RUN <= MomentTime.total(MomentKind.TOP_ZONE) - MomentTime.OUT)
        assertTrue(WarpTunnel.LAND_TO < WarpTunnel.RUN)
        // the burst starts as the ring closes and is over before the tag fades
        assertEquals(MomentTime.IN, WinBurst.START)
        assertTrue(WinBurst.START + WinBurst.LEN <= MomentTime.TOTAL - MomentTime.OUT)
        assertEquals(1f, MomentTime.shown(1_700f, 2_000f))
        assertEquals(0f, MomentTime.shown(2_000f, 2_000f))
    }

    @Test fun monitorBlipPeaksOnTheBeatAndIsQuietBetweenBeats() {
        assertEquals(1.0, MonitorWave.blip(0f, 1f).toDouble(), 0.02)
        assertEquals(0f, MonitorWave.blip(0.9f, 1f))
        assertEquals(0f, MonitorWave.blip(-0.5f, 1f))
        // the T wave comes sooner at a fast heart rate
        fun tPeak(rr: Float) = (100..600).maxBy { MonitorWave.blip(it / 1000f, rr) }
        assertTrue(tPeak(0.4f) < tPeak(1.2f))
        // two beats: the trace peaks at each
        val beats = floatArrayOf(10f, 10.8f)
        assertEquals(1.0, MonitorWave.value(10.8f, beats, 2, 0.8f).toDouble(), 0.05)
        assertTrue(abs(MonitorWave.value(10.55f, beats, 2, 0.8f)) < 0.05f)
    }

    @Test fun monitorSweepWritesOverTheOldTrace() {
        assertEquals(0f, MonitorWave.head(0f))
        assertEquals(0.5f, MonitorWave.head(2f), 1e-6f)
        assertEquals(0.25f, MonitorWave.head(9f), 1e-6f)
        assertEquals(1.0f, MonitorWave.ageAt(0.25f, 0.5f), 1e-5f)
        assertEquals(3.0f, MonitorWave.ageAt(0.75f, 0.5f), 1e-5f)
        assertTrue(MonitorWave.erased(0.51f, 0.5f))
        assertFalse(MonitorWave.erased(0.6f, 0.5f))
        assertFalse(MonitorWave.erased(0.49f, 0.5f))
        val b = MonitorWave.beep()
        assertEquals((Sonic.RATE * 0.09).toInt(), b.size)
        assertTrue(b.maxOf { abs(it.toInt()) } < Short.MAX_VALUE)
    }

    @Test fun stepsPreferTheBandsMinutesElseSpreadItsBlocks() {
        val mins = IntArray(1440).also { it[600] = 40; it[601] = 12 }
        assertEquals(52, DayModels.steps(mins, listOf(999), 10, 700).sum())
        val spread = DayModels.steps(null, listOf(0, 25, 7), 10, 30)
        assertEquals(32, spread.sum())
        assertEquals(3, spread[10]); assertEquals(2, spread[19])
        assertEquals(0, spread[5])
        assertEquals(0, DayModels.steps(null, emptyList(), 10, 30).sum())
    }

    private fun row(k: Kind, fromMin: Int, toMin: Int) = HcRow(k, "band", day0.plusSeconds(fromMin * 60L), day0.plusSeconds(toMin * 60L), 0.0)

    @Test fun lastNightKeepsItsStagesAcrossMidnight() {
        val now = day0.plusSeconds(19 * 3600L)
        val arcs = DayModels.sleepArcs(listOf(row(Kind.LIGHT, -70, -10), row(Kind.DEEP, -10, 60), row(Kind.REM, 60, 90), row(Kind.AWAKE, 90, 95)), emptyList(), day0, now)
        assertEquals(listOf(SleepArc(-70, 60, 2), SleepArc(-10, 70, 3), SleepArc(60, 30, 1), SleepArc(90, 5, 0)), arcs)
        // stages of a night that ended yesterday morning: the main sleep that ended today stands in, as one arc
        val old = listOf(row(Kind.DEEP, -1500, -1400))
        val sl = Sleep(day0.minusSeconds(80 * 60L), day0.plusSeconds(400 * 60L), 450)
        assertEquals(listOf(SleepArc(-80, 480, 4)), DayModels.sleepArcs(old, listOf(sl), day0, now))
        assertTrue(DayModels.sleepArcs(old, emptyList(), day0, now).isEmpty())
        // a nap that ends after now is not last night
        val later = Sleep(day0.plusSeconds(18 * 3600L), day0.plusSeconds(20 * 3600L), 100)
        assertTrue(DayModels.sleepArcs(emptyList(), listOf(later), day0, now).isEmpty())
    }

    @Test fun theDayModelReadsNearestMinutesAndRunningSteps() {
        val bpm = IntArray(1440).also { it[600] = 80; it[610] = 95 }
        val st = IntArray(1440).also { it[300] = 100; it[900] = 50 }
        val m = DayModel(LocalDate.of(2030, 3, 13), 720, bpm, st, emptyList(), null)
        assertEquals(80, m.bpmAt(603))
        assertEquals(95, m.bpmAt(608))
        assertNull(m.bpmAt(620))
        assertNull("not after now", DayModel(m.date, 602, bpm.copyOf().also { a -> a[600] = 0 }, st, emptyList(), null).bpmAt(605))
        assertEquals(0, m.stepsAt(299)); assertEquals(100, m.stepsAt(300)); assertEquals(150, m.stepsAt(1439))
        assertEquals(100, m.hours()[5]); assertEquals(50, m.hours()[15])
        assertEquals(80, m.fives()[120]); assertEquals(0, m.fives()[121])
        assertEquals(80 to 95, m.range())
        assertEquals(360, m.minuteAt(0.5f)); assertEquals(720, m.minuteAt(2f))
        assertFalse(m.empty)
        assertTrue(DayModel(m.date, 10, IntArray(1440), IntArray(1440), emptyList(), null).empty)
    }

    @Test fun todayFromTheStateIgnoresAnotherDaysHeart() {
        val now = day0.toEpochMilli() + 12 * 3_600_000L
        val hd = HeartDay(LocalDate.of(2030, 3, 12), day0.toEpochMilli() - 86_400_000L, IntArray(1440) { 70 }, IntArray(1440), IntArray(1440), ByteArray(1440), null, 1440, emptyList())
        val m = DayModels.of(UiState(heartToday = hd), now, zone)
        assertFalse(m.hasHeart)
        assertEquals(720, m.nowMin)
        val hdToday = HeartDay(LocalDate.of(2030, 3, 13), day0.toEpochMilli(), IntArray(1440) { 70 }, IntArray(1440), IntArray(1440), ByteArray(1440), null, 700, emptyList())
        val m2 = DayModels.of(UiState(heartToday = hdToday), now, zone)
        assertEquals(700, m2.heartMinutes)
        assertNotNull(m2.range())
    }
}
