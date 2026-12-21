package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.6 fork L: the glitch filter (W13), the simulated source (Y6), the audit (W1), the gap healer (Y3), dropouts (Y4). Made-up values. */
class LiveGuardTest {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val t0 = 1_800_000_000_000L
    private val MIN = 60_000L

    // ------------------------------------------------------------ W13

    private fun run(vararg bpm: Int, stepMs: Long = 1_000L): Pair<List<Int>, List<Glitch>> {
        val drops = ArrayList<Glitch>()
        val f = GlitchFilter<Int>({ it }) { drops += it }
        val out = ArrayList<Int>()
        bpm.forEachIndexed { i, b -> out += f.offer(t0 + i * stepMs, b) }
        return out to drops
    }

    @Test fun spikeBetweenTwoCloseReadingsIsDropped() {
        val (out, drops) = run(70, 190, 72)
        assertEquals(listOf(70, 72), out)
        assertEquals(1, drops.size)
        assertEquals(Glitch(t0 + 1_000, 190, 70, 72), drops[0])
    }

    @Test fun realJumpIsKeptWithBothReadings() {
        val (out, drops) = run(70, 130, 135)
        assertEquals(listOf(70, 130, 135), out)
        assertTrue(drops.isEmpty())
    }

    @Test fun jumpOfExactly40Passes() {
        val (out, drops) = run(70, 110, 70)
        assertEquals(listOf(70, 110, 70), out)
        assertTrue(drops.isEmpty())
    }

    @Test fun normalReadingsPassAtOnceWithNoDelay() {
        val f = GlitchFilter<Int>({ it })
        assertEquals(listOf(70), f.offer(t0, 70))
        assertEquals(listOf(72), f.offer(t0 + 1_000, 72))
        assertEquals(emptyList<Int>(), f.offer(t0 + 2_000, 150))
        assertTrue(f.holding)
    }

    @Test fun twoGlitchesInARowAreBothDropped() {
        val (out, drops) = run(70, 190, 25, 71)
        assertEquals(listOf(70, 71), out)
        assertEquals(listOf(190, 25), drops.map { it.bpm })
    }

    @Test fun plateauAfterAJumpIsReal() {
        val (out, _) = run(70, 190, 190, 188)
        assertEquals(listOf(70, 190, 190, 188), out)
    }

    @Test fun heldJumpWithNoNextIsDroppedAsNotConfirmed() {
        val drops = ArrayList<Glitch>()
        val f = GlitchFilter<Int>({ it }) { drops += it }
        f.offer(t0, 70)
        f.offer(t0 + 1_000, 180)
        f.tick(t0 + 2_000)
        assertTrue(drops.isEmpty())
        f.tick(t0 + 4_000)
        assertEquals(listOf(Glitch(t0 + 1_000, 180, 70, null)), drops)
        assertFalse(f.holding)
    }

    @Test fun afterAGapOrANewLinkTheFirstReadingPasses() {
        val f = GlitchFilter<Int>({ it })
        f.offer(t0, 70)
        assertEquals(listOf(150), f.offer(t0 + 11_000, 150))
        f.reset()
        assertEquals(listOf(60), f.offer(t0 + 12_000, 60))
    }

    @Test fun resetLetsAHeldReadingGoUncounted() {
        val drops = ArrayList<Glitch>()
        val f = GlitchFilter<Int>({ it }) { drops += it }
        f.offer(t0, 70); f.offer(t0 + 1_000, 180)
        f.reset()
        f.tick(t0 + 10_000)
        assertTrue(drops.isEmpty())
    }

    @Test fun glitchLineRoundTrips() {
        val a = Glitch(t0, 190, 70, 72)
        val b = Glitch(t0 + 5, 180, 70, null)
        assertEquals(a, Glitch.parse(a.line()))
        assertEquals(b, Glitch.parse(b.line()))
        assertNull(Glitch.parse("rubbish"))
    }

    @Test fun glitchCountsByDay() {
        val today = LocalDate.of(2026, 12, 9)
        val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val all = listOf(Glitch(start - 3 * 86_400_000L, 1, 1, 1), Glitch(start + 1_000, 2, 1, 1), Glitch(start + 9_000, 3, 1, 1), Glitch(start - 9 * 86_400_000L, 4, 1, 1))
        assertEquals(listOf(3, 2), Glitches.today(all, today, zone).map { it.bpm })
        assertEquals(3, Glitches.lastDays(all, today, zone))
        assertEquals("No readings dropped today", Glitches.words(0))
        assertEquals("1 reading dropped today", Glitches.words(1))
        assertEquals("3 readings dropped today", Glitches.words(3))
        assertEquals(4, Glitches.keep(all, start + 10_000).size)
        assertEquals(3, Glitches.keep(all, start + 22 * 86_400_000L).size)
    }

    // ------------------------------------------------------------ Y6

    @Test fun simulatedCurvesAreFixedInRangeAndNeverTripTheFilter() {
        for (p in SimPattern.entries) {
            var before = SimHeart.bpm(p, 0)
            for (t in 0..1_200) {
                val b = SimHeart.bpm(p, t)
                assertEquals(b, SimHeart.bpm(p, t))
                assertTrue("$p $t $b", b in SimHeart.MIN..SimHeart.MAX)
                assertTrue("$p $t jump", abs(b - before) <= GlitchFilter.JUMP)
                before = b
            }
        }
    }

    @Test fun simulatedShapes() {
        val rest = (0 until 300).map { SimHeart.bpm(SimPattern.REST, it) }
        assertTrue(rest.all { it in 55..69 })
        assertTrue(SimHeart.bpm(SimPattern.CLIMB, 30) in 69..71)
        assertTrue(SimHeart.bpm(SimPattern.CLIMB, 300) in 160..170)
        assertTrue(SimHeart.bpm(SimPattern.CLIMB, 150) in 100..135)
        assertTrue(SimHeart.bpm(SimPattern.DROP, 10) in 160..170)
        assertTrue(SimHeart.bpm(SimPattern.DROP, 235) in 74..78)
        assertTrue(SimHeart.bpm(SimPattern.DROP, 70) < SimHeart.bpm(SimPattern.DROP, 40))
        assertEquals(1_000, SimHeart.rrMs(60))
    }

    @Test fun simulatedLastThreeMinutesStartAtZero() {
        val l = SimHeart.last(SimPattern.REST, 10, 180)
        assertEquals(180, l.size)
        assertEquals(0, l[0])
        assertEquals(0, l[168])
        assertEquals(SimHeart.bpm(SimPattern.REST, 0), l[169])
        assertEquals(SimHeart.bpm(SimPattern.REST, 10), l[179])
    }

    // ------------------------------------------------------------ W1

    private fun liveDay(minutes: Int, bpmAt: (Int) -> Int, readsPerMin: Int = 60): ByteArray {
        val b = ByteArray(minutes * 60)
        for (m in 0 until minutes) for (s in 0 until readsPerMin) b[m * 60 + s] = bpmAt(m).toByte()
        return b
    }

    @Test fun auditAgreesWhenTheTwoAreWithinTwoBeats() {
        val n = 1440
        val live = liveDay(200, { 70 + (it % 5) })
        val synced = IntArray(n) { m -> if (m < 200) 71 + wig(m) else 0 }
        val a = AccuracyAudit.audit(listOf(AuditDay(t0, live, synced)))
        assertEquals(200, a.shared)
        assertTrue(a.share >= 0.8)
        assertEquals(AuditWord.AGREE, AccuracyAudit.word(a))
        assertTrue(AccuracyAudit.verdict(a).startsWith("The two agree"))
        assertEquals(1, a.days)
    }

    private fun wig(m: Int) = (m % 5) - (m % 3)

    @Test fun auditSaysWhichWayTheyDisagree() {
        val live = liveDay(120, { 80 })
        val synced = IntArray(1440) { if (it < 120) 72 else 0 }
        val a = AccuracyAudit.audit(listOf(AuditDay(t0, live, synced)))
        assertEquals(0, a.within2)
        assertEquals(8.0, a.meanGap, 1e-9)
        assertEquals(8.0, a.meanAbs, 1e-9)
        assertEquals(AuditWord.APART, AccuracyAudit.word(a))
        assertTrue(AccuracyAudit.verdict(a).contains("runs 8.0 above the synced one"))
        assertTrue(Glitches.line(Glitch(t0, 176, 82, null), zone).endsWith("176 after 82, no next reading within 3 s"))
        assertTrue(Glitches.line(Glitch(t0, 190, 70, 72), zone).endsWith("190 between 70 and 72"))
    }

    @Test fun auditIsThinUnder60SharedMinutes() {
        val live = liveDay(59, { 70 })
        val synced = IntArray(1440) { 70 }
        val a = AccuracyAudit.audit(listOf(AuditDay(t0, live, synced)))
        assertEquals(59, a.shared)
        assertEquals(AuditWord.THIN, AccuracyAudit.word(a))
        assertTrue(AccuracyAudit.verdict(a).startsWith("Needs 60 minutes"))
    }

    @Test fun auditCountsOnlyLiveMinutesWith20Readings() {
        val live = liveDay(100, { 70 }, readsPerMin = 19)
        val a = AccuracyAudit.audit(listOf(AuditDay(t0, live, IntArray(1440) { 70 })))
        assertEquals(0, a.shared)
        assertEquals(0, a.liveMin)
        assertEquals(1440, a.syncedMin)
    }

    @Test fun auditSmoothingAndWorstMinutes() {
        // live moves 4 a minute (70, 74, 70, 74 ...), synced 2 (71, 73, 71 ...): synced moves half as much
        val live = liveDay(100, { if (it % 2 == 0) 70 else 74 })
        val synced = IntArray(1440) { m -> if (m >= 100) 0 else if (m == 7) 90 else if (m % 2 == 0) 71 else 73 }
        val a = AccuracyAudit.audit(listOf(AuditDay(t0, live, synced)))
        assertNotNull(a.smooth)
        assertTrue(a.smooth!! in 0.45..0.7)
        assertEquals(t0 + 7 * MIN, a.worst.first().t)
        assertEquals(90, a.worst.first().synced)
        assertEquals(5, a.worst.size)
        assertTrue(AccuracyAudit.smoothWords(0.6)!!.startsWith("The synced line moves 40 % less"))
        assertNull(AccuracyAudit.smoothWords(null))
    }

    @Test fun auditGapsBreakTheSmoothingPairs() {
        val live = liveDay(40, { 70 })
        val synced = IntArray(1440) { m -> if (m < 40 && m % 2 == 0) 70 else 0 }
        val a = AccuracyAudit.audit(listOf(AuditDay(t0, live, synced)))
        assertEquals(20, a.shared)
        assertEquals(0, a.steps)
        assertNull(a.smooth)
    }

    // ------------------------------------------------------------ Y3

    private val day = LocalDate.of(2026, 12, 9)
    private val dayStart = day.atStartOfDay(zone).toInstant().toEpochMilli()

    private fun heartDay(srcOf: (Int) -> HrSrc, upTo: Int = 1440): HeartDay {
        val src = ByteArray(1440) { srcOf(it).ordinal.toByte() }
        val bpm = IntArray(1440) { if (src[it].toInt() == 0) 0 else 70 }
        return HeartDay(day, dayStart, bpm, bpm.copyOf(), bpm.copyOf(), src, null, upTo, emptyList())
    }

    @Test fun stretchesCarryTheirSourceAndCountTheFilledHoles() {
        // synced 0-59, live 60-101, synced 102-110 (a dropped link the sync filled), live 111-140, 2 empty, live 143-150, none after
        val d = heartDay({ m ->
            when {
                m < 60 -> HrSrc.SYNCED
                m < 102 -> HrSrc.LIVE
                m < 111 -> HrSrc.SYNCED
                m < 141 -> HrSrc.LIVE
                m < 143 -> HrSrc.NONE
                m < 151 -> HrSrc.LIVE
                else -> HrSrc.NONE
            }
        }, upTo = 160)
        val h = GapHealer.heal(listOf(d), dayStart, dayStart + 1440 * MIN, afterFirstLive = true)!!
        assertEquals(dayStart + 60 * MIN, h.fromMs)
        assertEquals(listOf(HrSrc.LIVE, HrSrc.SYNCED, HrSrc.LIVE, HrSrc.NONE), h.stretches.map { it.src })
        assertEquals(listOf(42, 9, 40, 9), h.stretches.map { it.minutes })
        assertEquals(9, h.healed)
        assertEquals(80, h.liveMin)
        assertEquals(11, h.noneMin)
        assertTrue(GapHealer.line(h, zone).startsWith("Band live 01:00–01:42 · Band synced 01:42–01:51"))
    }

    @Test fun aDayWithNoLiveMinuteHasNoLiveRecord() {
        val d = heartDay({ HrSrc.SYNCED }, upTo = 100)
        assertNull(GapHealer.heal(listOf(d), dayStart, dayStart + 1440 * MIN, afterFirstLive = true))
        val all = GapHealer.heal(listOf(d), dayStart, dayStart + 1440 * MIN, afterFirstLive = false)!!
        assertEquals(1, all.stretches.size)
        assertEquals(0, all.healed)
    }

    @Test fun aRecordingSpanCountsSyncedMinutesAfterItsFirstLiveOne() {
        val d = heartDay({ m -> if (m in 200..209 || m in 230..239) HrSrc.LIVE else HrSrc.SYNCED })
        val h = GapHealer.heal(listOf(d), dayStart + 200 * MIN, dayStart + 240 * MIN, afterFirstLive = false)!!
        assertEquals(listOf(10, 20, 10), h.stretches.map { it.minutes })
        assertEquals(20, h.healed)
    }

    @Test fun aSpanOverMidnightReadsBothDays() {
        val d1 = heartDay({ HrSrc.LIVE })
        val next = day.plusDays(1)
        val s2 = next.atStartOfDay(zone).toInstant().toEpochMilli()
        val src2 = ByteArray(1440) { HrSrc.SYNCED.ordinal.toByte() }
        val b2 = IntArray(1440) { 70 }
        val d2 = HeartDay(next, s2, b2, b2, b2, src2, null, 1440, emptyList())
        val h = GapHealer.heal(listOf(d2, d1), s2 - 10 * MIN, s2 + 5 * MIN, afterFirstLive = false)!!
        assertEquals(listOf(HrSrc.LIVE to 10, HrSrc.SYNCED to 5), h.stretches.map { it.src to it.minutes })
    }

    // ------------------------------------------------------------ Y4

    @Test fun aDropoutOpensAfter10sOfNoBeatAndABeatClosesIt() {
        val tr = DropoutTracker()
        val beat = t0
        assertNull(tr.second(t0 + 5_000, wanted = true, linked = false, lastBeat = beat, btOn = true, moving = true))
        assertNull(tr.open)
        tr.second(t0 + 10_000, true, false, beat, true, true)
        assertEquals(Dropout(beat, null, DropKind.LINK, true), tr.open)
        val closed = tr.beat(t0 + 5 * MIN)
        assertEquals(t0 + 5 * MIN, closed!!.toMs)
        assertNull(tr.open)
    }

    @Test fun aShortDropoutIsNotKept() {
        val tr = DropoutTracker()
        tr.second(t0 + 10_000, true, true, t0, true, false)
        assertEquals(DropKind.SILENT, tr.open!!.kind)
        assertNull(tr.beat(t0 + 30_000))
    }

    @Test fun noDropoutWhenTheBandIsNotWantedOrNeverBeat() {
        val tr = DropoutTracker()
        tr.second(t0 + 60_000, wanted = false, linked = false, lastBeat = t0, btOn = true, moving = false)
        assertNull(tr.open)
        tr.second(t0 + 60_000, wanted = true, linked = false, lastBeat = 0L, btOn = true, moving = false)
        assertNull(tr.open)
    }

    @Test fun letGoClosesAndBluetoothOffIsItsOwnKind() {
        val tr = DropoutTracker()
        tr.second(t0 + 10_000, true, false, t0, false, false)
        assertEquals(DropKind.BT_OFF, tr.open!!.kind)
        val c = tr.letGo(t0 + 3 * MIN)
        assertEquals(DropKind.BT_OFF, c!!.kind)
        assertNull(tr.open)
    }

    @Test fun aLinkBackWithoutHeartRateBecomesSilent() {
        val tr = DropoutTracker()
        tr.second(t0 + 10_000, true, false, t0, true, false)
        val done = tr.second(t0 + 4 * MIN, true, true, t0, true, false)
        assertEquals(DropKind.LINK, done!!.kind)
        assertEquals(DropKind.SILENT, tr.open!!.kind)
        assertEquals(t0 + 4 * MIN, tr.open!!.fromMs)
    }

    private fun mins(n: Int, heart: (Int) -> Int, steps: (Int) -> Int = { 0 }) = (0 until n).map { heart(it) to steps(it) }

    @Test fun theBandsOwnRecordSaysWhy() {
        val link = Dropout(t0, t0 + 20 * MIN, DropKind.LINK, false)
        val silent = link.copy(kind = DropKind.SILENT)
        val covered = t0 + 30 * MIN
        assertEquals(Cause.OUT_OF_RANGE, Causes.judge(link, mins(20, { 70 }), covered, covered).cause)
        assertEquals(Cause.SHARING_OFF, Causes.judge(silent, mins(20, { 70 }), covered, covered).cause)
        assertEquals(Cause.OFF_WRIST, Causes.judge(link, mins(20, { 0 }), covered, covered).cause)
        assertEquals(Cause.UNCLEAR, Causes.judge(link, mins(20, { if (it < 5) 70 else 0 }), covered, covered).cause)
        assertEquals(Cause.UNCLEAR, Causes.judge(link, mins(20, { 0 }, { if (it == 3) 12 else 0 }), covered, covered).cause)
        val j = Causes.judge(link, mins(20, { if (it < 15) 70 else 0 }), covered, covered)
        assertEquals(Cause.OUT_OF_RANGE, j.cause)
        assertEquals(15, j.heartMin)
        assertTrue(j.final)
        assertEquals("Heart readings in 15 of 20 synced minutes: worn, but out of the phone's reach. Phone still when it began.", Causes.why(j))
    }

    @Test fun noVerdictUntilASyncCoversItOrWhenTooShort() {
        val d = Dropout(t0, t0 + 20 * MIN, DropKind.LINK, true)
        assertNull(Causes.judge(d, emptyList(), null, t0 + 30 * MIN).cause)
        assertNull(Causes.judge(d, mins(2, { 70 }), t0 + 2 * MIN, t0 + 30 * MIN).cause)
        assertTrue(Causes.why(Causes.judge(d, emptyList(), null, t0)).startsWith("Said once the band's next sync covers it."))
        val short = Dropout(t0, t0 + 2 * MIN, DropKind.LINK, false)
        assertNull(Causes.judge(short, mins(2, { 70 }), t0 + 9 * MIN, t0 + 9 * MIN).cause)
        assertTrue(Causes.why(short).startsWith("The band's synced record is by the minute"))
        // a partial cover: a verdict, not final
        val p = Causes.judge(d, mins(8, { 70 }), t0 + 8 * MIN, t0 + 30 * MIN)
        assertEquals(Cause.OUT_OF_RANGE, p.cause)
        assertFalse(p.final)
    }

    @Test fun bluetoothOffIsKnownAtOnce() {
        val d = Dropout(t0, null, DropKind.BT_OFF, false)
        assertEquals(Cause.BT_OFF, Causes.judge(d, emptyList(), null, t0 + MIN).cause)
        assertEquals("The phone's Bluetooth was off.", Causes.why(d.copy(cause = Cause.BT_OFF)))
    }

    @Test fun minuteStartsAreWholeMinutesInsideTheCoveredPart() {
        val d = Dropout(t0 + 30_000, t0 + 5 * MIN, DropKind.LINK, false)
        val s = Causes.minuteStarts(d, t0 + 10 * MIN, t0 + 10 * MIN)
        assertEquals(listOf(1L, 2L, 3L, 4L).map { t0 + it * MIN }, s)
        assertEquals(listOf(1L, 2L).map { t0 + it * MIN }, Causes.minuteStarts(d, t0 + 3 * MIN, t0 + 10 * MIN))
    }

    @Test fun dropoutLineRoundTrips() {
        val a = Dropout(t0, t0 + 9 * MIN, DropKind.SILENT, true, Cause.SHARING_OFF, 9, 8, 2, true)
        val b = Dropout(t0, null, DropKind.LINK, false)
        assertEquals(a, Dropout.parse(a.line()))
        assertEquals(b, Dropout.parse(b.line()))
        assertNull(Dropout.parse("x"))
    }

    // ------------------------------------------------------------ the chip

    @Test fun theChipSaysSimulatedTheCauseOrNotKnownYet() {
        val now = Sample.now.toEpochMilli()
        val off = CS.ui.copy(connected = false, bpm = null)
        assertEquals("Air · simulated" to false, linkCauseNote(off.copy(out = off.out.copy(guard = GuardUi(sim = true))), now))
        assertNull(linkCauseNote(CS.ui, now))
        val open = Dropout(now - 20 * MIN, null, DropKind.LINK, false, Cause.OFF_WRIST, 15, 0, 0)
        assertEquals("Air · off the wrist" to true, linkCauseNote(off.copy(out = off.out.copy(guard = GuardUi(dropouts = listOf(open)))), now))
        val pending = open.copy(cause = null)
        val note = linkCauseNote(off.copy(out = off.out.copy(guard = GuardUi(dropouts = listOf(pending)))), now)
        assertEquals(bandChipNote(off, now) ?: ("Air · not known yet" to false), note)
        // a closed one says nothing on the chip; a fresh one (under 3 minutes) neither
        assertNull(linkCauseNote(off.copy(out = off.out.copy(guard = GuardUi(dropouts = listOf(open.copy(toMs = now - MIN))))), now))
        assertNull(linkCauseNote(off.copy(out = off.out.copy(guard = GuardUi(dropouts = listOf(pending.copy(fromMs = now - MIN))))), now))
    }
}
