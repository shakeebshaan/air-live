package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 4.6 fork R: Y2 checkpoints and the resume rule, Y1 the checklist and the screen-off test, W14 the coverage report. Made-up values only. */
class ReliableTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 3, 10)
    private fun at(d: LocalDate, h: Int, m: Int = 0, s: Int = 0): Long = d.atTime(h, m, s).atZone(utc).toInstant().toEpochMilli()
    private val t0 = at(day, 10, 0)
    /** The screen's words keep a duration on one line with no-break spaces; compared here as plain spaces. */
    private fun plain(s: String) = s.replace('\u00A0', ' ')

    // ------------------------------------------------------------ Y2

    private val cp = RecCheckpoint(t0, t0, "/files/airlive-test.csv", 1234, 3, listOf(10, 200, 300, 40, 5, 0), t0 + 1_234_000L, stops = 1, missingS = 80)

    @Test fun checkpointRoundTrip() {
        val back = RecCheckpoint.parse(cp.json())
        assertEquals(cp, back)
    }

    @Test fun checkpointRefusesBrokenText() {
        assertNull(RecCheckpoint.parse(""))
        assertNull(RecCheckpoint.parse("{\"start\":1"))
        assertNull(RecCheckpoint.parse("{\"start\":1,\"at\":2}")) // no log file
        assertNull(RecCheckpoint.parse("[1,2,3]"))
    }

    @Test fun checkpointOldFieldsDefault() {
        val p = RecCheckpoint.parse("{\"start\":5000,\"log\":\"x.csv\",\"at\":9000}")!!
        assertEquals(5000L, p.trackStart)
        assertEquals(0, p.rows)
        assertEquals(emptyList<Int>(), p.zoneSecs)
        assertEquals(0, p.stops)
    }

    @Test fun resumeUnderTenMinutesElseClose() {
        val r = RecResume.decide(cp, cp.at + 9 * 60_000L)
        assertTrue(r is RecPick.Resume)
        assertEquals(9 * 60_000L, (r as RecPick.Resume).gapMs)
        assertTrue(RecResume.decide(cp, cp.at + 10 * 60_000L) is RecPick.Close)
        assertTrue(RecResume.decide(cp, cp.at + 3 * 3600_000L) is RecPick.Close)
        // a clock set back: no gap, picked up
        val back = RecResume.decide(cp, cp.at - 5_000L)
        assertEquals(0L, (back as RecPick.Resume).gapMs)
    }

    /** Y6: a recording that had simulated seconds is never kept, so start-up drops it, fresh or old. */
    @Test fun simulatedRecordingIsDroppedNeverPickedUp() {
        val sim = cp.copy(sim = true)
        val back = RecCheckpoint.parse(sim.json())!!
        assertEquals(sim, back)
        assertTrue(back.sim)
        assertTrue(RecResume.decide(back, back.at + 5_000L) is RecPick.Drop)
        assertTrue(RecResume.decide(back, back.at + 3 * 3600_000L) is RecPick.Drop)
        // a checkpoint without the field (written before it existed) is a real recording; a broken one counts as simulated
        assertEquals(false, RecCheckpoint.parse(cp.json())!!.sim)
        assertEquals(false, RecCheckpoint.parse("{\"start\":5000,\"log\":\"x.csv\",\"at\":9000}")!!.sim)
        assertTrue(RecCheckpoint.parse("{\"start\":5000,\"log\":\"x.csv\",\"at\":9000,\"sim\":\"yes\"}")!!.sim)
    }

    @Test fun routePointsSkipAHalfWrittenLine() {
        val a = Pt(t0, 10.5, 20.25, 4f, 12.0, 1.5f, 120)
        val b = Pt(t0 + 1000, 10.5001, 20.2501, 5f)
        val pts = RecResume.points(listOf(a.line(), "", b.line(), "17000000"))
        assertEquals(2, pts.size)
        assertEquals(a.t, pts[0].t)
        assertEquals(120, pts[0].bpm)
        assertEquals(b.t, pts[1].t)
    }

    @Test fun dotLimits() {
        assertEquals(RecDot.HEALTHY, RecHealth.of(0))
        assertEquals(RecDot.HEALTHY, RecHealth.of(3_000))
        assertEquals(RecDot.LATE, RecHealth.of(3_001))
        assertEquals(RecDot.LATE, RecHealth.of(30_000))
        assertEquals(RecDot.STOPPED, RecHealth.of(30_001))
    }

    @Test fun dotWords() {
        assertEquals("Healthy · saved 1 s ago", plain(RelyWords.dot(RecDot.HEALTHY, 1)))
        assertEquals("Late · last saved 12 s ago", plain(RelyWords.dot(RecDot.LATE, 12)))
        assertEquals("Stopped · last saved 2 min ago", plain(RelyWords.dot(RecDot.STOPPED, 120)))
    }

    @Test fun pickedAndClosedWords() {
        assertEquals("Picked up after a stop at 10:42 · 1 min 20 s missing",
            plain(RelyWords.picked(PickedUp(at(day, 10, 42), at(day, 10, 43, 20), 80, 1), utc)))
        assertEquals("Picked up after a stop at 10:42 · 3 min missing (2 stops in this session)",
            plain(RelyWords.picked(PickedUp(at(day, 10, 42), at(day, 10, 44), 180, 2), utc)))
        assertEquals("Stopped at 10:42 when Android closed Air Live; saved up to then (3.2 km, 42 min).",
            plain(RelyWords.closed(ClosedRec(at(day, 10, 42), t0, 3_240.0, 400), utc)))
        assertEquals("Stopped at 10:05 when Android closed Air Live; saved up to then (5 min of heart rate; no route).",
            plain(RelyWords.closed(ClosedRec(at(day, 10, 5), t0, null, 0), utc)))
    }

    @Test fun durations() {
        assertEquals("0 s", relySecs(0))
        assertEquals("45 s", relySecs(45))
        assertEquals("1 min", relySecs(60))
        assertEquals("1 min 20 s", relySecs(80))
        assertEquals("24 min", relySecs(24 * 60 + 10))
        assertEquals("1 h", relySecs(3600))
        assertEquals("3 h 10 m", relySecs(3 * 3600 + 600))
    }

    // ------------------------------------------------------------ Y1

    private val allGood = RelyChecks(battery = true, notify = true, btOn = true, btAllowed = true, exact = true, dnd = false)

    @Test fun checklistAllReady() {
        val rows = RelyList.rows(allGood)
        assertEquals(listOf("battery", "notify", "bt", "exact", "dnd"), rows.map { it.key })
        assertTrue(rows.filter { it.key != "dnd" }.all { it.ok == true })
        assertNull(rows.last().ok) // Do Not Disturb is a line, never a failure
        assertTrue(RelyList.blockers(allGood).isEmpty())
    }

    @Test fun checklistNamesWhatIsWrong() {
        val c = allGood.copy(battery = false, btOn = false, exact = false, dnd = true)
        val rows = RelyList.rows(c).associateBy { it.key }
        assertEquals(false, rows.getValue("battery").ok)
        assertTrue(rows.getValue("battery").line.startsWith("Optimised"))
        assertEquals("Off on this phone: the band's live heart rate cannot come in", rows.getValue("bt").line)
        assertTrue(rows.getValue("dnd").line.startsWith("On: alerts stay quiet"))
        // exact alarms never stop a recording: not a blocker
        assertEquals(listOf("battery", "bt"), RelyList.blockers(c).map { it.key })
        val restricted = RelyList.rows(allGood.copy(bgRestricted = true)).first()
        assertEquals(false, restricted.ok)
        assertTrue(restricted.line.startsWith("Restricted"))
        assertEquals("Nearby devices is off for Air Live: it cannot reach the band", RelyList.rows(allGood.copy(btAllowed = false))[2].line)
    }

    /** Feeds a test: [offAfter] seconds with the screen on, then [offFor] seconds off; [heart] gives the age of the newest
     *  reading at each second off (null = none known); [skip] = seconds the timer did not run. */
    private fun run(
        offAfter: Int = 3, offFor: Int = 125, heart: (Int) -> Int? = { 1 }, service: (Int) -> Boolean = { true }, skip: IntRange? = null,
        onAgainAt: Int? = null,
    ): Pair<ScreenTest, Long> {
        var t = ScreenTest(t0)
        var now = t0
        for (i in 1..offAfter) { now = t0 + i * 1000L; t = ScreenTests.feed(t, TestSample(now, false, 1, true)) }
        for (k in 1..offFor) {
            if (skip != null && k in skip) continue
            now = t0 + (offAfter + k) * 1000L
            val off = onAgainAt == null || k < onAgainAt
            t = ScreenTests.feed(t, TestSample(now, off, heart(k), service(k)))
            if (ScreenTests.done(t, now)) break
        }
        return t to now
    }

    @Test fun passWithTheScreenOffForTwoMinutes() {
        val (t, now) = run()
        assertTrue(ScreenTests.done(t, now))
        val r = ScreenTests.result(t, now, allGood)
        assertEquals(Verdict.PASS, r.verdict)
        assertEquals(ScreenTests.LENGTH_S, r.offS)
        assertEquals("2 min with the screen off; the longest gap between readings was 1 s.", r.reason)
        assertTrue(r.serviceOk)
    }

    @Test fun readingsStopFailsAndNamesTheBattery() {
        // the band's readings keep coming for 48 samples, then nothing (the age keeps growing)
        val (t, now) = run(heart = { k -> if (k <= 48) 1 else k - 48 + 1 })
        val r = ScreenTests.result(t, now, allGood.copy(battery = false))
        assertEquals(Verdict.FAIL, r.verdict)
        // the newest reading came 1 s before the 49th second off: 46 s after the screen went off
        assertEquals("Readings stopped after 46 s with the screen off: battery optimisation is on for Air Live.", r.reason)
        assertTrue(r.heartGapS > ScreenTests.HEART_GAP_S)
    }

    @Test fun noReadingsAtAll() {
        val (t, now) = run(heart = { null })
        assertEquals("No heart readings came with the screen off.", ScreenTests.result(t, now, allGood).reason)
    }

    @Test fun aShortGapStillPasses() {
        val (t, now) = run(heart = { k -> if (k in 30..37) k - 29 + 1 else 1 })
        val r = ScreenTests.result(t, now, allGood)
        assertEquals(Verdict.PASS, r.verdict)
        assertEquals(9, r.heartGapS)
    }

    @Test fun aPausedAppFails() {
        // the timer did not run for 35 s (Android froze the app), readings were fresh again after it
        val (t, now) = run(skip = 40..74)
        val r = ScreenTests.result(t, now, allGood)
        assertEquals(Verdict.FAIL, r.verdict)
        assertTrue(r.reason, r.reason.startsWith("Air Live was paused for 35 s with the screen off"))
    }

    @Test fun serviceDownFails() {
        val (t, now) = run(service = { k -> k < 20 })
        val r = ScreenTests.result(t, now, allGood)
        assertEquals(Verdict.FAIL, r.verdict)
        assertEquals("The recording service was not running.", r.reason)
        assertFalse(r.serviceOk)
    }

    @Test fun screenOnEarlyIsNotFinished() {
        val (t, now) = run(onAgainAt = 31)
        assertTrue(ScreenTests.done(t, now))
        val r = ScreenTests.result(t, now, allGood)
        assertEquals(Verdict.INCOMPLETE, r.verdict)
        assertEquals("The screen came on after 30 s: run it again and leave the phone until the 2 minutes are up.", r.reason)
    }

    @Test fun neverTurnedOff() {
        var t = ScreenTest(t0)
        var now = t0
        for (i in 1..59) { now = t0 + i * 1000L; t = ScreenTests.feed(t, TestSample(now, false, 1, true)) }
        assertFalse(ScreenTests.done(t, now))
        now = t0 + 60_000L
        t = ScreenTests.feed(t, TestSample(now, false, 1, true))
        assertTrue(ScreenTests.done(t, now))
        assertEquals(Verdict.INCOMPLETE, ScreenTests.result(t, now, allGood).verdict)
    }

    @Test fun killedDuringTheTest() {
        val r = ScreenTests.killed(t0, t0 + 90_000)
        assertEquals(Verdict.FAIL, r.verdict)
        assertTrue(r.reason.startsWith("Android closed Air Live during the test"))
    }

    @Test fun resultsLineRoundTripAndKeep() {
        val r = TestResult(t0, Verdict.FAIL, 120, 14, 0, true, "Readings stopped after 48 s, then came back; battery optimisation is on.")
        assertEquals(r, TestResult.parse(r.line()))
        assertNull(TestResult.parse("1,NOPE,1,1,1,1,x"))
        var list = emptyList<TestResult>()
        repeat(13) { list = ScreenTests.keep(list, r.copy(at = t0 + it)) }
        assertEquals(ScreenTests.KEEP, list.size)
        assertEquals(t0 + 12, list.last().at)
    }

    // ------------------------------------------------------------ W14

    private val now = at(day, 14, 2)

    /** One reading a minute from 00:00 to 23:59 on each of the 7 days (today up to 14:02), and one 3-hour hole. */
    private val heartTimes: List<Long> = buildList {
        for (b in 6 downTo 0) {
            val d = day.minusDays(b.toLong())
            for (m in 0 until 1440) {
                val t = at(d, 0) + m * 60_000L
                if (t > now) break
                if (b == 2 && m in 600 until 780) continue // 10:00 to 13:00 off
                add(t)
            }
        }
    }

    @Test fun coverageRowCountsSpacingGapAndHours() {
        val before = at(day.minusDays(7), 23, 0) // outside the window
        val r = Coverage.row(CovIn("Heart rate", true, true, heartTimes + before, 1200, others = 3), now, utc)
        assertEquals(CovState.WRITES, r.state)
        assertEquals(listOf(1440, 1440, 1440, 1440, 1260, 1440, 843), r.perDay)
        assertEquals(heartTimes.size, r.samples)
        assertEquals(60L, r.spacingS)
        assertEquals(181 * 60L, r.gapS)
        assertEquals(24, r.hours)
        assertEquals(
            "Heart rate: 9,303 readings in 1,200 records · a day 1,440, 1,440, 1,440, 1,440, 1,260, 1,440, 843 (oldest first, today so far) · " +
                "usual spacing 1 min · biggest gap 3 h 1 m · 24 of 24 hours a day (median) · 3 more from other apps, not counted",
            Coverage.line(r),
        )
    }

    @Test fun coverageOtherStates() {
        assertEquals("VO2 max: none in 7 days", Coverage.line(Coverage.row(CovIn("VO2 max", true), now, utc)))
        assertEquals("Skin temperature: not allowed in Health Connect (Settings > Permissions)", Coverage.line(Coverage.row(CovIn("Skin temperature", false), now, utc)))
        assertEquals("Skin temperature: not available in this phone's Health Connect", Coverage.line(Coverage.row(CovIn("Skin temperature", true, available = false), now, utc)))
        // a type with a record per reading says records only
        val one = Coverage.row(CovIn("Resting heart rate", true, true, listOf(at(day, 6)), 1), now, utc)
        assertEquals("Resting heart rate: 1 record · a day 0, 0, 0, 0, 0, 0, 1 (oldest first, today so far) · 1 of 24 hours a day (median)", Coverage.line(one))
    }

    @Test fun spo2ANight() {
        val n1 = at(day.minusDays(2), 23) to at(day.minusDays(1), 7)
        val n2 = at(day.minusDays(1), 23) to at(day, 6, 30)
        val spo2 = listOf(at(day.minusDays(1), 1), at(day.minusDays(1), 2), at(day, 2), at(day, 12))
        assertEquals(listOf(2, 1), Coverage.nights(spo2, listOf(n2, n1)))
        assertEquals("Oxygen (SpO2) readings a night, band nights oldest first: 2, 1 · median 2 · a night oxygen card needs more than 10 a night",
            Coverage.nightsLine(listOf(2, 1)))
        assertEquals("Oxygen (SpO2) readings a night: no band night in the window, not known", Coverage.nightsLine(null))
    }

    @Test fun reportTextHasNoValues() {
        val ins = listOf(
            CovIn("Heart rate", true, true, heartTimes, 1200),
            CovIn("VO2 max", true),
            CovIn("Skin temperature", false),
        )
        val sleeps = listOf(at(day.minusDays(1), 23) to at(day, 6, 30))
        val rep = Coverage.build(ins, sleeps, listOf(at(day, 1)), CovMeta("4.6", 35, "band.app.example", now, utc))
        assertEquals(listOf(1), rep.nights)
        val lines = rep.text.lines()
        assertEquals("Air Live 4.6 · Health Connect coverage report", lines[0])
        assertEquals("Made 10 Mar 2026 14:02 · Android SDK 35", lines[1])
        assertEquals("Source: band.app.example (the band's records); other apps' records are counted, never named", lines[2])
        assertEquals("Window: 4 Mar 2026 to 10 Mar 2026 (7 days, today so far)", lines[3])
        assertTrue(lines.any { it.startsWith("Heart rate: ") })
        // types that write come first, then the rest
        assertTrue(lines.indexOfFirst { it.startsWith("Heart rate") } < lines.indexOfFirst { it.startsWith("VO2 max") })
        assertTrue(rep.text.endsWith("median 1 · a night oxygen card needs more than 10 a night"))
        // no bpm, no percent, no value words anywhere
        assertFalse(rep.text.contains("bpm"))
        assertFalse(rep.text.contains("%"))
        // the screen's short line
        assertEquals("1,440 a day (median of 7 days) · every 1 min · biggest gap 3 h 1 m · 24 of 24 hours", plain(covSub(rep.rows[0])))
    }

    @Test fun reportWithoutASource() {
        val rep = Coverage.build(listOf(CovIn("Steps", true)), emptyList(), emptyList(), CovMeta("4.6", 34, null, now, utc))
        assertTrue(rep.text.contains("Source: no band records found yet"))
        assertNull(rep.nights)
    }
}
