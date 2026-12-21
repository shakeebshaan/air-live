package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/** 4.11 fork S: the strap's arithmetic (beats, artefacts, RMSSD, band against strap, pairing) and O7's pace check. Made-up values only. */
class StrapTest {
    private val t0 = 1_800_000_000_000L

    // ---------------------------------------------------------------- the strap's beats

    @Test fun beatTimesRunBackFromThePacket() {
        assertEquals(listOf(StrapBeat(9_100, 800), StrapBeat(10_000, 900)), Strap.beats(10_000, listOf(800, 900)))
        assertTrue(Strap.beats(10_000, emptyList()).isEmpty())
    }

    @Test fun keepHoldsTwoMinutes() {
        var b = emptyList<StrapBeat>()
        for (i in 0 until 200) b = Strap.keep(b, t0 + i * 1_000L, listOf(1_000))
        assertTrue(b.all { it.t > t0 + 199_000L - Strap.KEEP_MS })
        assertEquals(120, b.size)
    }

    @Test fun artefactsAndImplausibleGapsAreDropped() {
        val g = listOf(800, 810, 790, 1_600, 805, 800, 250, 795)
        val k = Strap.clean(g)
        assertEquals(listOf(true, true, true, false, true, true, false, true), k.toList())
        // a gap 19 % off the middle stays, 21 % goes
        assertTrue(Strap.clean(listOf(1_000, 1_000, 1_190, 1_000, 1_000))[2])
        assertFalse(Strap.clean(listOf(1_000, 1_000, 1_210, 1_000, 1_000))[2])
    }

    @Test fun rmssdUsesOnlyNeighbouringKeptGaps() {
        val alt = List(40) { if (it % 2 == 0) 800 else 850 }
        val h = Strap.rmssd(alt)!!
        assertEquals(50.0, h.rmssd, 1e-9)
        assertEquals(40, h.used)
        assertEquals(0, h.dropped)
        // an extra beat in the middle: dropped, and the two differences around it are not used
        val withArt = alt.take(20) + 1_700 + alt.drop(20)
        val h2 = Strap.rmssd(withArt)!!
        assertEquals(50.0, h2.rmssd, 1e-9)
        assertEquals(1, h2.dropped)
        // under 30 differences: not shown
        assertNull(Strap.rmssd(List(30) { 800 }))
        assertNotNull(Strap.rmssd(List(31) { 800 }))
    }

    @Test fun hrvNowReadsTheLastMinute() {
        // 90 s of alternating gaps, then the minute before now holds the last 60 s
        var b = emptyList<StrapBeat>()
        var t = t0
        for (i in 0 until 110) { val g = if (i % 2 == 0) 800 else 840; t += g; b = Strap.keep(b, t, listOf(g)) }
        val h = Strap.hrvNow(b, t)!!
        assertEquals(40.0, h.rmssd, 1e-9)
        assertTrue(h.used in 70..76)
        assertEquals(h.used, Strap.gapsNow(b, t))
        assertNull(Strap.hrvNow(b, t + 120_000))
    }

    @Test fun bandAgainstStrapPairsEachSecond() {
        val a = AgreeCounter()
        assertNull(a.sum())
        for (i in 0 until 10) {
            a.band(t0 + i * 1_000L + 100, 70 + i)
            a.strap(t0 + i * 1_000L + 600, if (i == 9) 90 else 70 + i + (if (i % 2 == 0) 1 else 0))
        }
        // the band's second 10 has no strap reading in its own second, so it takes the one before
        a.band(t0 + 10_000L + 100, 80)
        val s = a.sum()!!
        assertEquals(11, s.seconds)
        // differences: 1,0,1,0,1,0,1,0,1, |79-90| = 11, |80-90| = 10
        assertEquals((5 + 11 + 10) / 11.0, s.meanDiff, 1e-9)
        assertEquals(9 * 100.0 / 11, s.within, 1e-9)
        // a reading outside 25-240 is not counted
        a.band(t0 + 20_000L, 20)
        assertEquals(11, a.sum()!!.seconds)
    }

    @Test fun aComparisonIsKeptFromTwoMinutes() {
        assertNull(Strap.keepResult(t0, null))
        assertNull(Strap.keepResult(t0, AgreeSum(119, 2.0, 90.0)))
        val r = Strap.keepResult(t0, AgreeSum(150, 1.84, 93.333))!!
        assertEquals(Strap.AGREE_KEY, r.key)
        assertEquals(93.3, r.value, 1e-9)
        assertEquals("mean difference 1.8 bpm; 150 seconds compared", r.extra)
        assertNotNull(LabMetrics.byKey[Strap.AGREE_KEY])
    }

    @Test fun scanListLeavesOutTheBandAndThePairedStrap() {
        var l = emptyList<StrapSeen>()
        l = Strap.addFound(l, StrapSeen("00:11:22:33:44:55", "Chest strap", -70), "AA:BB:CC:DD:EE:FF", null)
        l = Strap.addFound(l, StrapSeen("AA:BB:CC:DD:EE:FF", "Air", -50), "aa:bb:cc:dd:ee:ff", null)
        l = Strap.addFound(l, StrapSeen("00:11:22:33:44:66", "Fitbit Air", -40), null, null)
        l = Strap.addFound(l, StrapSeen("00:11:22:33:44:77", "Arm band", -55), null, null)
        l = Strap.addFound(l, StrapSeen("00:11:22:33:44:88", "Paired one", -45), null, "00:11:22:33:44:88")
        assertEquals(listOf("Arm band", "Chest strap"), l.map { it.name })
        // the same device again: one row, its new signal
        l = Strap.addFound(l, StrapSeen("00:11:22:33:44:55", "Chest strap", -30), null, null)
        assertEquals(listOf("Chest strap", "Arm band"), l.map { it.name })
    }

    @Test fun thePairingFileRoundTrips() {
        val d = StrapDev("00:11:22:33:44:55", "Chest strap")
        assertEquals(d, Strap.parseDev(Strap.devText(d)))
        assertEquals(StrapDev("0A:11:22:33:44:5B", "Heart strap"), Strap.parseDev("{\"address\":\"0a:11:22:33:44:5b\"}"))
        assertNull(Strap.parseDev("{\"address\":\"not an address\",\"name\":\"x\"}"))
        assertNull(Strap.parseDev("not json"))
    }

    @Test fun aPacketUpdatesTheStateAndGoesStale() {
        val u = Strap.onPacket(StrapUi(paired = StrapDev("00:11:22:33:44:55", "Chest strap")), t0, 64, true, listOf(930, 940))
        assertTrue(u.linked)
        assertEquals(64, u.bpm)
        assertEquals(2, u.beats.size)
        assertTrue(Strap.live(u, t0 + 4_000))
        assertFalse(Strap.live(u, t0 + 6_000))
        assertNull(Strap.onPacket(u, t0 + 1_000, 300, true, emptyList()).bpm)
        assertEquals("Linked · 64 bpm", Strap.stateLine(u, t0 + 1_000))
        assertEquals("Paired · links while Air Live is open", Strap.stateLine(u.copy(linked = false), t0 + 1_000))
        assertEquals("Not paired", Strap.stateLine(StrapUi(), t0))
    }

    @Test fun packetBeatGapsParseFromTheStandardService() {
        // flags: 8-bit bpm, contact detected, RR present; RR 1024 and 870 (1/1024 s)
        val v = byteArrayOf(0x16, 60, 0x00, 0x04, (870 and 0xFF).toByte(), (870 shr 8).toByte())
        val r = HeartRate.parse(v)!!
        assertEquals(60, r.bpm)
        assertEquals(true, r.contact)
        assertEquals(listOf(1_000, 850), r.rrMs)
    }

    // ---------------------------------------------------------------- O7

    @Test fun theSourceRule() {
        assertEquals(Pace.Source.Use(PaceSrc.STRAP), Pace.source(true, null))
        assertEquals(Pace.Source.Use(PaceSrc.STRAP), Pace.source(true, 80.0))
        assertEquals(Pace.Source.NoCheck, Pace.source(false, null))
        assertEquals(Pace.Source.Use(PaceSrc.BAND), Pace.source(false, 49.0))
        assertEquals(Pace.Source.Smoothed, Pace.source(false, 50.0))
    }

    @Test fun breathsPerPaceAndTheirBounds() {
        assertEquals(listOf(14, 13, 12, 11, 10, 9), Pace.PACES.indices.map { Pace.count(it) })
        assertEquals(720, Pace.TOTAL_S)
        val (a, b) = Pace.breath(2, 3)
        assertEquals(240.0 + 30.0, a, 1e-9)
        assertEquals(240.0 + 40.0, b, 1e-9)
        assertEquals(360.0, Pace.breath(2, 11).second, 1e-6)
    }

    /** A made-up heart rate that rises and falls with each breath: [amp] bpm either side of 70 at pace i, the first breath spiked. */
    private fun hr(s: Double, amp: List<Double>): Double {
        val i = (s / Pace.PACE_S).toInt().coerceAtMost(5)
        val inPace = s - i * Pace.PACE_S
        val c = Pace.cycleS(Pace.PACES[i])
        val spike = if (inPace in 1.0..3.0) 40.0 else 0.0
        return 70 + amp[i] * sin(2 * PI * inPace / c) + spike
    }

    private val amps = listOf(2.0, 3.0, 4.0, 6.0, 5.0, 3.5)

    @Test fun swingPerBreathLeavesOutTheFirst() {
        val sm = (0 until Pace.TOTAL_S * 4).map { q -> val s = q / 4.0; s to hr(s, amps) }
        val sw = Pace.swings(sm, 3)
        assertEquals(Pace.count(3) - 1, sw.size)
        // 4 samples a second over a breath of 10.9 s: the swing is close to twice the amplitude, never the first breath's spike
        for (v in sw) assertEquals(12.0, v!!, 0.3)
        val avg = Pace.PACES.indices.map { Pace.average(Pace.swings(sm, it)) }
        assertEquals(3, Pace.best(avg))
    }

    @Test fun aPaceNeedsHalfItsBreathsAndTiesGoSlower() {
        assertNull(Pace.average(listOf(1.0, null, null)))
        assertEquals(1.5, Pace.average(listOf(1.0, 2.0, null))!!, 1e-9)
        assertNull(Pace.average(emptyList()))
        assertEquals(5, Pace.best(List(6) { 3.0 }))
        // 5.04 and 5.0 round to the same tenth: the slower pace
        assertEquals(1, Pace.best(listOf(5.04, 5.0, 4.0, 3.0, 2.0, 1.0)))
        assertEquals(0, Pace.best(listOf(5.06, 5.0, 4.0, 3.0, 2.0, 1.0)))
        assertNull(Pace.best(listOf(5.0, null, 4.0, 3.0, 2.0, 1.0)))
        // a breath with under 3 readings has no swing
        assertTrue(Pace.swings(listOf(130.0 to 70.0, 131.0 to 72.0), 1).all { it == null })
    }

    private class Clock(var t: Long)

    private fun env(c: Clock) = LabEnv(now = { c.t })

    @Test fun theBandRunPicksTheWidestPaceAndKeepsIt() {
        val c = Clock(t0)
        val t = PaceTest(env(c), "band")
        t.start(t0)
        for (s in 0 until Pace.TOTAL_S) {
            c.t = t0 + s * 1_000L
            t.onBpm(c.t, hr(s.toDouble(), amps).roundToInt(), emptyList())
            t.onTick(c.t)
        }
        c.t = t0 + Pace.TOTAL_S * 1_000L
        t.onTick(c.t)
        assertTrue(t.done)
        val v = t.view()
        assertNull(v.problem)
        assertEquals(3, v.best)
        assertEquals(Pace.PACE_S, v.trace.size)
        val r = t.results().single()
        assertEquals(Pace.KEY, r.key)
        assertEquals(5.5, r.value, 1e-9)
        assertTrue(r.extra, r.extra.endsWith("from the band's live readings"))
        assertFalse(r.extra.contains(','))
    }

    @Test fun theStrapRunUsesBeatGaps() {
        val c = Clock(t0)
        val t = PaceTest(env(c), "strap")
        t.start(t0)
        // the band's packets are ignored in a strap run
        t.onBpm(t0 + 500, 150, emptyList())
        var at = 0.0
        while (at < Pace.TOTAL_S) {
            val gap = (60_000.0 / hr(at, amps)).roundToInt()
            at += gap / 1000.0
            c.t = t0 + (at * 1000).toLong()
            t.onStrap(c.t, (60_000.0 / gap).roundToInt(), listOf(gap))
        }
        t.onTick(t0 + Pace.TOTAL_S * 1_000L + 1)
        assertTrue(t.done)
        val v = t.view()
        assertEquals(PaceSrc.STRAP, v.src)
        assertEquals(3, v.best)
        assertTrue(t.results().single().extra.endsWith("from the strap's beat gaps"))
    }

    @Test fun stoppedEarlyKeepsNothing() {
        val c = Clock(t0)
        val t = PaceTest(env(c), "band")
        t.start(t0)
        for (s in 0 until 300) { c.t = t0 + s * 1_000L; t.onBpm(c.t, hr(s.toDouble(), amps).roundToInt(), emptyList()); t.onTick(c.t) }
        t.stop(c.t)
        assertTrue(t.done)
        val v = t.view()
        assertNotNull(v.problem)
        assertNotNull(v.avg[0])
        assertNotNull(v.avg[1])
        assertNull(v.avg[2])
        assertTrue(t.results().isEmpty())
    }

    @Test fun tooFewReadingsAtOnePaceKeepsNothing() {
        val c = Clock(t0)
        val t = PaceTest(env(c), "band")
        t.start(t0)
        for (s in 0 until Pace.TOTAL_S) {
            c.t = t0 + s * 1_000L
            // the band drops out for most of the 5-a-minute pace
            if (s !in 490..590) t.onBpm(c.t, hr(s.toDouble(), amps).roundToInt(), emptyList())
            t.onTick(c.t)
        }
        t.onTick(t0 + Pace.TOTAL_S * 1_000L)
        val v = t.view()
        assertNull(v.best)
        assertTrue(v.problem!!, v.problem!!.startsWith("Too few readings at 5 breaths a minute"))
        assertTrue(t.results().isEmpty())
    }

    // ---------------------------------------------------------------- the breathing coach's pace

    @Test fun theCoachTakesTheKeptPace() {
        assertEquals(6.0, BreathTest.paceOf(null), 0.0)
        assertEquals(6.0, BreathTest.paceOf("fast"), 0.0)
        assertEquals(6.0, BreathTest.paceOf("12"), 0.0)
        assertEquals(5.5, BreathTest.paceOf("5.5"), 0.0)
        val run = BreathRun(secs = 5, pace = 5.0)
        assertEquals(12.0, run.cycleS, 1e-9)
        assertTrue(run.breathingIn)
        assertFalse(run.copy(secs = 7).breathingIn)
        assertEquals(10.0, BreathRun().cycleS, 1e-9)
    }

    /** Feeds a coach run at [pace] a minute with a heart wave at [wavePace] a minute; returns its kept result. */
    private fun coach(pref: String?, wavePace: Double): LabResult? {
        val c = Clock(t0)
        val t = BreathTest(LabEnv(now = { c.t }, pref = { k -> if (k == BreathTest.PACE_PREF) pref else null }))
        t.start(t0)
        for (s in 0 until BreathTest.SECS) {
            c.t = t0 + s * 1_000L
            t.onBpm(c.t, (70 + 5 * sin(2 * PI * (s + 0.5) / (60.0 / wavePace))).roundToInt(), emptyList())
            t.onTick(c.t)
        }
        c.t = t0 + BreathTest.SECS * 1_000L
        t.onTick(c.t)
        return t.results().singleOrNull()
    }

    @Test fun theCoachFitsTheWaveAtItsOwnPace() {
        val own = coach("5", 5.0)!!
        assertTrue(own.extra, own.extra.endsWith("; 5 breaths a minute"))
        assertTrue("score ${own.value}", own.value >= 90)
        // the same heart wave scored at the old 6 a minute fits far worse
        val old = coach(null, 5.0)!!
        assertTrue(old.extra.endsWith("; 6 breaths a minute"))
        assertTrue("${old.value} < ${own.value}", old.value < own.value - 20)
        // the fit with no pace given is the 10-second one, as before
        val v = Array<Double?>(120) { i -> 70 + 5 * sin(2 * PI * (i + 0.5) / 10) }
        assertEquals(BreathTest.fit(v), BreathTest.fit(v, 10.0))
    }

    @Test fun theNewKeysHaveHistories() {
        assertNotNull(LabMetrics.byKey[Pace.KEY])
        assertEquals("pace", LabKinds.of("pace")?.id)
        assertTrue("pace" in LabKinds.checks.map { it.id })
        assertTrue(StrapTests.create("pace", LabEnv(), "band") is PaceTest)
        assertNull(StrapTests.create("other", LabEnv(), ""))
        assertEquals("5.5", Pace.word(5.5))
        assertEquals("6", Pace.word(6.0))
    }
}
