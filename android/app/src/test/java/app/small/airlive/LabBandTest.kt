package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** 4.1: L2 the band buzz (its rules, the channel hold), A16 link health, A20 the smoothing test, the lab's stored results. */
class LabBandTest {
    private fun b(vararg v: Int) = v.map { it.toByte() }.toByteArray()

    // ------------------------------------------------------------ L2: what is sent and what is accepted

    @Test fun strengthReadAcceptsOnlyTheTwoKnownAnswers() {
        assertEquals(2, BuzzRules.parseStrength(2, b(10, 4, 10, 2, 8, 2)))
        assertEquals(3, BuzzRules.parseStrength(2, b(10, 4, 10, 2, 8, 3)))
        assertNull("not a success", BuzzRules.parseStrength(4, b(10, 4, 10, 2, 8, 2)))
        assertNull("unknown strength", BuzzRules.parseStrength(2, b(10, 4, 10, 2, 8, 5)))
        assertNull("other entry", BuzzRules.parseStrength(2, b(10, 4, 10, 2, 9, 2)))
        assertNull("too short", BuzzRules.parseStrength(2, b(10, 4, 10, 2, 8)))
        assertNull("too long", BuzzRules.parseStrength(2, b(10, 4, 10, 2, 8, 2, 0)))
        assertNull("empty", BuzzRules.parseStrength(2, ByteArray(0)))
    }

    @Test fun tapEndsOnTheWearersStrength() {
        // one message: the other strength first (the pulse), then the wearer's (what stays set)
        assertArrayEquals(b(10, 4, 10, 2, 8, 3, 10, 4, 10, 2, 8, 2), BuzzRules.tap(2))
        assertArrayEquals(b(10, 4, 10, 2, 8, 2, 10, 4, 10, 2, 8, 3), BuzzRules.tap(3))
        assertArrayEquals(b(10, 4, 10, 2, 8, 3), BuzzRules.write(3))
        assertArrayEquals(b(0x0a, 0x01, 0x01), BuzzRules.PROBE)
        assertEquals(3, BuzzRules.other(2))
        assertEquals(2, BuzzRules.other(3))
    }

    @Test(expected = IllegalArgumentException::class) fun unknownStrengthIsNeverWritten() {
        BuzzRules.tap(5)
    }

    @Test fun tapOutcomes() {
        assertEquals(BuzzOutcome.DONE, BuzzRules.tapOutcome(BuzzRules.Write.OK, wroteBack = false))
        assertEquals(BuzzOutcome.NOT_VERIFIED, BuzzRules.tapOutcome(BuzzRules.Write.OK, wroteBack = true))
        assertEquals(BuzzOutcome.REFUSED, BuzzRules.tapOutcome(BuzzRules.Write.REFUSED, wroteBack = false))
        assertEquals(BuzzOutcome.NO_REPLY, BuzzRules.tapOutcome(BuzzRules.Write.SILENT, wroteBack = false))
        assertTrue(BuzzOutcome.NOT_VERIFIED.refusal)
        assertFalse("silence is not a refusal", BuzzOutcome.NO_REPLY.refusal)
        assertFalse("a busy band is not a refusal", BuzzOutcome.BUSY.refusal)
    }

    // ------------------------------------------------------------ L2: the switch

    @Test fun offByDefault() {
        val s = BuzzUi()
        assertFalse(s.on)
        assertEquals("Not tried yet" to null, BuzzText.status(s))
    }

    @Test fun twoRefusalsSwitchItOff() {
        var s = BuzzRules.switched(BuzzUi(), true)
        s = BuzzRules.after(s, BuzzOutcome.REFUSED, 1_000)
        assertTrue(s.on)
        assertEquals(1, s.refusals)
        s = BuzzRules.after(s, BuzzOutcome.DONE, 2_000)
        assertTrue(s.on)
        assertEquals(true, s.lastOk)
        s = BuzzRules.after(s, BuzzOutcome.NOT_VERIFIED, 3_000)
        assertFalse(s.on)
        assertEquals(2, s.refusals)
        assertTrue(s.offReason!!.contains("2 refusals"))
        assertEquals(Tone.WATCH, BuzzText.status(s).second)
    }

    @Test fun aDroppedLinkSwitchesItOffAtOnce() {
        val s = BuzzRules.after(BuzzRules.switched(BuzzUi(), true), BuzzOutcome.DROPPED, 1_000)
        assertFalse(s.on)
        assertTrue(s.offReason!!.contains("dropped"))
    }

    @Test fun switchingOnAgainStartsAFreshCount() {
        val off = BuzzUi(on = false, refusals = 2, offReason = "Switched itself off after 2 refusals from the band.")
        val on = BuzzRules.switched(off, true)
        assertTrue(on.on)
        assertEquals(0, on.refusals)
        assertNull(on.offReason)
        assertFalse(BuzzRules.switched(on, false).on)
    }

    @Test fun theTestWorksWhileOffAndLeavesItOff() {
        val s = BuzzRules.after(BuzzUi(), BuzzOutcome.DONE, 5_000)
        assertFalse(s.on)
        assertEquals("Buzzed", s.last)
        assertEquals(5_000L, s.lastAt)
    }

    @Test fun aMissingLibraryMarksThePhoneUnable() {
        val s = BuzzRules.after(BuzzUi(on = true), BuzzOutcome.NO_LIBRARY, 1)
        assertFalse(s.available)
        assertEquals(BuzzOutcome.NO_LIBRARY.words, s.unavailable)
        assertEquals(Tone.WATCH, BuzzText.status(s).second)
    }

    @Test fun theBandLinkDroppingRightAfterABuzzSwitchesItOff() {
        val on = BuzzUi(on = true)
        assertFalse(BuzzRules.linkDropped(on, 0).on)
        assertFalse(BuzzRules.linkDropped(on, 15_000).on)
        assertTrue("later drops are not the buzz's", BuzzRules.linkDropped(on, 15_001).on)
        assertEquals(BuzzUi(), BuzzRules.linkDropped(BuzzUi(), 1_000))
    }

    // ------------------------------------------------------------ L2: Google Health's sync comes first

    @Test fun aQuietChannelStartsSoon() {
        val h = ChannelHold().apply { begin(0) }
        assertEquals(ChannelHold.Decision.WAIT, h.decide(200))
        assertEquals(ChannelHold.Decision.START, h.decide(300))
    }

    @Test fun lightPollingDoesNotHold() {
        val h = ChannelHold().apply { begin(0) }
        // ~100 bytes a second: the app's foreground polling
        for (t in 0L..700L step 100) h.record(t, 10)
        assertEquals(ChannelHold.Decision.WAIT, h.decide(600))
        assertEquals(ChannelHold.Decision.START, h.decide(700))
    }

    @Test fun aSyncWaitsThenSkipsAfterTenSeconds() {
        val h = ChannelHold().apply { begin(0) }
        var t = 0L
        while (t < 10_000) { h.record(t, 120); t += 100 } // a sync: over 1 kB a second, never quiet
        assertEquals(ChannelHold.Decision.WAIT, h.decide(5_000))
        assertEquals(ChannelHold.Decision.WAIT, h.decide(9_999))
        assertEquals(ChannelHold.Decision.SKIP, h.decide(10_000))
    }

    @Test fun aSyncThatEndsLetsTheBuzzStart() {
        val h = ChannelHold().apply { begin(0) }
        var t = 0L
        while (t < 4_000) { h.record(t, 120); t += 100 }
        assertEquals(ChannelHold.Decision.WAIT, h.decide(4_500))
        assertEquals("quiet for the whole 1.2 s window", ChannelHold.Decision.START, h.decide(5_200))
    }

    // ------------------------------------------------------------ A16: link health

    @Test fun linkLogCountsDropsGapsAndLinkedTime() {
        val day0 = LocalDate.of(2026, 3, 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val l = LinkLog(ZoneOffset.UTC)
        val t0 = day0 + 9 * 3_600_000L
        l.onConnect(t0)
        for (i in 0..59) l.onBpm(t0 + i * 1_000L)
        l.onBpm(t0 + 59_000 + 25_000) // 25 s without a beat
        l.onBpm(t0 + 59_000 + 25_000 + 9_000) // 9 s: not a gap
        var u = l.ui(t0 + 120_000)
        assertEquals(1, u.gapsToday)
        assertEquals(25, u.longestGapS)
        assertEquals(0, u.dropsToday)
        assertEquals(2, u.linkedMin)
        l.onDown(t0 + 180_000, dropped = true)
        l.onConnect(t0 + 240_000)
        l.onBpm(t0 + 241_000)
        l.onBpm(t0 + 242_000) // the drop's own gap is not counted again
        u = l.ui(t0 + 300_000)
        assertEquals(1, u.dropsToday)
        assertEquals(1, u.gapsToday)
        assertEquals(4, u.linkedMin) // 3 min, then 1 more
        l.onDown(t0 + 300_000, dropped = false) // the wearer's Disconnect is not a dropout
        assertEquals(1, l.ui(t0 + 310_000).dropsToday)
    }

    @Test fun linkLogStartsAgainEachDay() {
        val day0 = LocalDate.of(2026, 3, 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val l = LinkLog(ZoneOffset.UTC)
        val late = day0 + 23 * 3_600_000L + 50 * 60_000L
        l.onConnect(late)
        l.onDown(late + 60_000, dropped = true)
        l.onConnect(late + 120_000)
        assertEquals(1, l.ui(late + 9 * 60_000).dropsToday)
        val next = l.ui(day0 + 86_400_000L + 30 * 60_000L)
        assertEquals(0, next.dropsToday)
        assertEquals("only today's linked minutes", 30, next.linkedMin)
    }

    @Test fun farAfterThreeWeakReads() {
        val l = LinkLog(ZoneOffset.UTC)
        l.onConnect(1_000)
        l.onRssi(-70, 1_000)
        l.onRssi(-88, 11_000)
        l.onRssi(-90, 21_000)
        assertFalse(l.ui(21_000).far)
        l.onRssi(-86, 31_000)
        assertTrue(l.ui(31_000).far)
        assertEquals(-86, l.ui(31_000).rssi)
        l.onRssi(-60, 41_000)
        assertFalse(l.ui(41_000).far)
        assertEquals("Strong", LinkRules.words(-60))
        assertEquals("Fair", LinkRules.words(-75))
        assertEquals("Weak", LinkRules.words(-84))
        assertEquals("Very weak", LinkRules.words(-85))
        assertNull(LinkRules.words(null))
        l.onDown(50_000, dropped = true)
        assertNull("no signal once the link is down", l.ui(50_000).rssi)
    }

    // ------------------------------------------------------------ A20: is the band smoothing?

    private fun smooth(trace: (Int) -> Int?, secs: Int, stopAt: Int? = null): SmoothTest {
        var now = 0L
        val t = SmoothTest(LabEnv(now = { now }))
        t.start(0)
        for (i in 1..secs) {
            now = i * 1_000L
            if (stopAt != null && i == stopAt) { t.stop(now); break }
            trace(i)?.let { t.onBpm(now, it, emptyList()) }
            t.onTick(now)
        }
        return t
    }

    @Test fun aSmoothedBandRepeatsItsValue() {
        val t = smooth({ 70 + it / 10 }, 120) // a new value only every 10 s
        assertTrue(t.done)
        val r = t.view()
        assertEquals(120, r.n)
        assertTrue(r.repeatPct >= 88)
        assertTrue(r.smoothed)
        assertEquals(1, r.maxJump)
        val kept = t.results().single()
        assertEquals("lab.repeat", kept.key)
        assertEquals(r.repeatPct.toDouble(), kept.value, 0.0)
    }

    @Test fun aSharpBandSendsFreshValues() {
        val t = smooth({ 70 + (it * 7) % 5 }, 120)
        val r = t.view()
        assertFalse(r.smoothed)
        assertEquals(5, r.distinct)
        assertEquals(60.0, r.perMin, 0.5)
    }

    @Test fun stoppedEarlyKeepsNothing() {
        val t = smooth({ 70 }, 120, stopAt = 40)
        assertTrue(t.done)
        assertTrue(t.results().isEmpty())
    }

    @Test fun aSparseStreamKeepsNothing() {
        val t = smooth({ if (it % 5 == 0) 70 else null }, 120) // 24 readings in 2 minutes
        assertTrue(t.done)
        assertTrue(t.results().isEmpty())
    }

    // ------------------------------------------------------------ the lab's stored results

    @Test fun resultLinesRoundTrip() {
        val r = LabResult(1_700_000_000_000, "lab.walk", 41.5, "1.6 km, 13:40\nflat")
        val back = LabResult.parse(r.line())
        assertNotNull(back)
        assertEquals("1.6 km; 13:40 flat", back!!.extra)
        assertEquals(41.5, back.value, 0.0)
        assertNull(LabResult.parse("x,lab.walk,1"))
        assertNull(LabResult.parse("1,lab.walk,NaN"))
    }

    @Test fun byDayKeepsTheLastOrTheAverage() {
        val d = LocalDate.of(2026, 3, 2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val rs = listOf(
            LabResult(d + 1_000, "lab.repeat", 80.0), LabResult(d + 2_000, "lab.repeat", 60.0),
            LabResult(d + 1_000, "lab.calm", 10.0), LabResult(d + 2_000, "lab.calm", 20.0),
            LabResult(d + 3_000, "not.a.lab.key", 1.0),
        )
        val m = LabMetrics.byDay(rs, ZoneOffset.UTC).getValue(LocalDate.of(2026, 3, 2))
        assertEquals(60.0, m.getValue("lab.repeat"), 0.0)
        assertEquals(15.0, m.getValue("lab.calm"), 0.0)
        assertFalse(m.containsKey("not.a.lab.key"))
    }

    // ------------------------------------------------------------ A21: the zones from a real maximum

    @Test fun zonesUseARealMaximumOnlyWhenItIsSensible() {
        assertEquals(185, Zones.of(35, 58, null)?.max)
        assertEquals(192, Zones.of(35, 58, 192)?.max)
        assertEquals("under rest + 30 is not a maximum", 185, Zones.of(35, 58, 80)?.max)
        assertEquals("over 230 is not a heart rate", 185, Zones.of(35, 58, 240)?.max)
    }
}
