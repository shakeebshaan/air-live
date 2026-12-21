package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import kotlin.math.abs

/*
 * 4.1 fork B: A10 session (+ A17 ghost), A11 the Rockport walk test, A19 the fall-asleep timer, A14 heart drift, and
 * A17's yesterday line. Made-up traces only; the positions are an invented test origin (46.5, 9.5), never a real place.
 * Tests start at t = 0 on purpose (no "time 0 = not started" sentinel may hide in the logic).
 */
class LabSessionTest {
    private class Clock { var t = 0L }

    private fun env(st: UiState = UiState(), clock: Clock = Clock(), results: List<LabResult> = emptyList(), prefs: Map<String, String> = emptyMap()) =
        LabEnv(ui = { st }, now = { clock.t }, results = { results }, pref = { prefs[it] })

    private fun band(rest: Int? = null, weight: Double? = null, vo2: Double? = null) = BandDay(
        source = "org.example.band", excluded = emptyMap(), restingHr = rest, vo2max = vo2,
        trends = weight?.let { mapOf(Kind.WEIGHT to listOf(DayPoint(LocalDate.of(2026, 12, 1), it))) }.orEmpty(),
        readAt = Instant.EPOCH,
    )

    // ---------------------------------------------------------------- shared

    @Test fun slotsAverageAndLeaveGaps() {
        val reads = (0 until 10).map { it * 1000L to 60 } + (20 until 30).map { it * 1000L to 80 }
        assertEquals(listOf(60, null, 80), sbSlots(reads, 0, 30_000, 10))
        assertEquals(emptyList<Int?>(), sbSlots(reads, 5, 5, 10))
    }

    @Test fun medianNeedsThree() {
        assertNull(sbMedian(listOf(1.0, 2.0)))
        assertEquals(2.0, sbMedian(listOf(3.0, 1.0, 2.0))!!, 1e-9)
        assertEquals(2.5, sbMedian(listOf(4.0, 1.0, 2.0, 3.0))!!, 1e-9)
    }

    @Test fun minSecWords() {
        // no-break spaces, as Fmt writes durations
        assertEquals("45 s", sbMinSec(45))
        assertEquals("2 min", sbMinSec(120))
        assertEquals("2 min 5 s", sbMinSec(125))
    }

    // ---------------------------------------------------------------- A10 session

    /** 3 min at 70 before, 2 min at [during] during, then 60 s at 85 and 70 after: the whole session, ended by itself. */
    private fun runSession(tag: String = "sauna", during: Int = 90, results: List<LabResult> = emptyList(), check: (SessionTest, Long) -> Unit = { _, _ -> }): SessionTest {
        val c = Clock()
        val t = SessionTest(env(UiState(hrHistory = List(180) { 70 }), c, results), tag)
        t.start(0)
        for (s in 1 until 120) { c.t = s * 1000L; t.onBpm(c.t, during, emptyList()); check(t, c.t) }
        c.t = 120_000
        t.act(SessionTest.END)
        assertFalse(t.done)
        var s = 120
        while (!t.done && s <= 600) {
            c.t = s * 1000L
            t.onBpm(c.t, if (s < 180) 85 else 70, emptyList())
            t.onTick(c.t)
            s++
        }
        return t
    }

    @Test fun sessionBeforeDuringAfter() {
        val t = runSession()
        assertTrue(t.done)
        val v = t.view()
        assertEquals(2, v.phase)
        assertTrue(v.kept)
        val r = v.rec!!
        assertEquals(70, r.before)
        assertEquals(90, r.during)
        assertEquals(90, r.peak)
        assertEquals(120, r.durS)
        assertEquals(300, r.afterS)
        assertEquals(73, r.after) // (60 × 85 + 240 × 70) / 300
        assertEquals(18, r.nb)
        assertEquals(12, r.nd)
        assertEquals(30, r.na)
        // back within 5 bpm of 70: the 30-second average reaches 75 when 10 of its readings are still 85, 80 s after End
        assertTrue("back ${r.backS}", r.backS!! in 78..82)
        val kept = t.results().single()
        assertEquals(SessionTest.KEY, kept.key)
        assertEquals(90.0, kept.value, 1e-9)
    }

    @Test fun sessionKeptLineReadsBack() {
        val kept = runSession(tag = "cold shower").results().single()
        val back = LabResult.parse(kept.line())!!
        assertEquals(kept, back)
        val rec = SessionRec.of(back)!!
        assertEquals("cold shower", rec.tag)
        assertEquals(runSession(tag = "cold shower").view().rec, rec.copy(t = 0))
        assertNull(SessionRec.parse(0, "nonsense"))
        assertNull(SessionRec.of(back.copy(key = "lab.other")))
    }

    @Test fun ghostIsTheLastSessionWithTheSameTag() {
        val first = runSession(tag = "Sauna", during = 95).results()
        val other = runSession(tag = "gaming", during = 60).results().map { it.copy(t = 5) }
        var seen: Pair<Int, Int>? = null
        val t = runSession(tag = "sauna", during = 90, results = first + other) { x, now -> if (now == 119_000L) seen = x.view().ghostNow }
        assertEquals("Sauna", t.view().ghost!!.tag)
        assertEquals(95, t.view().ghost!!.during)
        // minute 1 of this one against the same minute of the ghost: 5 lower
        assertEquals(1 to -5, seen)
        // once ended there is no running comparison
        assertNull(t.view().ghostNow)
    }

    @Test fun noGhostForANewTag() {
        val first = runSession(tag = "sauna").results()
        val t = runSession(tag = "a film", results = first)
        assertNull(t.view().ghost)
    }

    @Test fun stopDuringHasNoAfterPart() {
        val c = Clock()
        val t = SessionTest(env(UiState(hrHistory = List(180) { 70 }), c), "work")
        t.start(0)
        for (s in 1..60) { c.t = s * 1000L; t.onBpm(c.t, 80, emptyList()) }
        t.stop(61_000)
        assertTrue(t.done)
        val r = t.view().rec!!
        assertEquals(0, r.afterS)
        assertNull(r.after)
        assertNull(r.backS)
        assertEquals(1, t.results().size)
    }

    @Test fun tooShortOrNoReadingsKeepsNothing() {
        val c = Clock()
        val t = SessionTest(env(UiState(), c), "work")
        t.start(0)
        for (s in 1..20) { c.t = s * 1000L; t.onBpm(c.t, 80, emptyList()) }
        t.stop(21_000)
        assertFalse(t.view().kept)
        assertTrue(t.results().isEmpty())
        // no before part when the band had no readings yet
        assertNull(t.view().rec!!.before)

        val e = SessionTest(env(), "work")
        e.start(0)
        e.stop(90_000)
        assertNull(e.view().rec)
        assertTrue(e.results().isEmpty())
    }

    @Test fun endBeforeStartIsIgnoredAndReadingsBeforeStartDoNotCount() {
        val c = Clock()
        val t = SessionTest(env(UiState(), c), "work")
        t.act(SessionTest.END)
        t.onBpm(5_000, 80, emptyList())
        t.start(10_000)
        assertEquals(0, t.view().phase)
        t.onBpm(9_000, 200, emptyList())
        assertNull(t.view().rec)
    }

    @Test fun tagsAreCleanAndOwnOnesAdded() {
        assertEquals("a b c d", SessionTest.clean(" a|b,c;d\n "))
        assertEquals(24, SessionTest.clean("x".repeat(40)).length)
        assertEquals("session", SessionTest(env(), "  |  ").tag)
        val tags = sessionTags(mapOf(SessionTest.PREF_TAGS to "Chess|sauna|"))
        assertEquals(SessionTest.TAGS + "Chess", tags)
        assertEquals(10, SessionTest.stepFor(0))
        assertEquals(60, SessionTest.stepFor(3601))
    }

    // ---------------------------------------------------------------- A11 walk test

    private val walker = UiState(age = 40, history = band(weight = 80.0, vo2 = 41.0))
    private val walkPrefs = mapOf(WalkTest.PREF_SEX to "m")

    /** A straight walk north from the invented origin at [mps], one fix a second; [skip] = seconds without a fix. */
    private fun walk(mps: Double, st: UiState = walker, prefs: Map<String, String> = walkPrefs, acc: Float = 5f, skip: IntRange = IntRange.EMPTY, maxS: Int = 3000, endBpm: Int = 120): WalkTest {
        val c = Clock()
        val t = WalkTest(env(st, c, prefs = prefs))
        t.start(0)
        var s = 0
        while (!t.done && s < maxS) {
            c.t = s * 1000L
            t.onTick(c.t)
            if (t.done) break
            if (s >= 5 && s !in skip) {
                val m = (s - 5) * mps
                t.onFix(LabFix(c.t, 46.5 + m / 111_195.0, 9.5, acc, mps.toFloat(), 400.0))
            }
            t.onBpm(c.t, endBpm, emptyList())
            s++
        }
        return t
    }

    @Test fun rockportFormula() {
        // 70 kg (154.32 lb), 30, female, 15 min, 130 bpm
        assertEquals(40.04, WalkTest.vo2(70.0, 30, false, 15.0, 130.0), 0.01)
        assertEquals(6.315, WalkTest.vo2(70.0, 30, true, 15.0, 130.0) - WalkTest.vo2(70.0, 30, false, 15.0, 130.0), 1e-9)
    }

    @Test fun walkGivesVo2FromTheMileTimeAndEndHeart() {
        val t = walk(1.6)
        assertTrue(t.done)
        val v = t.view()
        val secs = v.finishS!!
        assertTrue("mile in $secs s", secs in 1000..1010) // 1609 m at 1.6 m/s
        assertEquals(120, v.endBpm)
        val want = WalkTest.vo2(80.0, 40, true, secs / 60.0, 120.0)
        assertEquals(want, v.vo2!!, 0.15)
        assertNull(v.why)
        val r = t.results().single()
        assertEquals(WalkTest.KEY, r.key)
        assertFalse(r.extra.contains(','))
    }

    @Test fun walkAsksInsteadOfGuessing() {
        val noAge = walk(1.6, st = walker.copy(age = null))
        assertTrue(noAge.done)
        assertTrue(noAge.view().why!!.contains("age"))
        val noSex = walk(1.6, prefs = emptyMap())
        assertTrue(noSex.view().why!!.contains("sex"))
        // no band weight: the typed one is used; none typed = asked
        val noKg = walk(1.6, st = walker.copy(history = band()))
        assertTrue(noKg.view().why!!.contains("weight"))
        val typed = walk(1.6, st = walker.copy(history = band()), prefs = walkPrefs + (WalkTest.PREF_KG to "72.5"))
        assertEquals(72.5, typed.view().kg!!, 1e-9)
        assertNotNull(typed.view().vo2)
        assertNull(WalkTest.weight(UiState(), "12"))
    }

    @Test fun walkLeavesOutWhatCanBeBadlyWrong() {
        val jog = walk(3.2)
        assertNull(jog.view().vo2)
        assertTrue(jog.view().why!!.contains("jog"))
        assertTrue(jog.results().isEmpty())
        val gap = walk(1.6, skip = 300..315)
        assertNull(gap.view().vo2)
        assertTrue(gap.view().why!!.contains("GPS lost you"))
        val old = walk(1.6, st = walker.copy(age = 75))
        assertNull(old.view().vo2)
        assertTrue(old.view().why!!.contains("20 to 69"))
    }

    @Test fun walkWaitsForAGoodFixThenGivesUp() {
        val t = walk(1.6, acc = 50f)
        assertTrue(t.done)
        assertEquals(0.0, t.view().metres, 1e-9)
        assertTrue(t.view().why!!.contains("No GPS fix"))
        assertTrue(t.results().isEmpty())
    }

    @Test fun walkStoppedEarlyKeepsNothing() {
        val c = Clock()
        val t = WalkTest(env(walker, c, prefs = walkPrefs))
        t.start(0)
        for (s in 0..100) { c.t = s * 1000L; t.onFix(LabFix(c.t, 46.5 + s * 1.6 / 111_195.0, 9.5, 5f, 1.6f, null)) }
        assertEquals(1, t.view().phase)
        assertTrue(t.view().metres > 100)
        t.stop(101_000)
        assertTrue(t.done)
        assertTrue(t.view().why!!.contains("Stopped"))
        assertTrue(t.results().isEmpty())
    }

    @Test fun bandVo2AndWeightComeFromTheBand() {
        assertEquals(41.0, WalkTest.bandVo2(walker)!!.first, 1e-9)
        assertEquals(80.0, WalkTest.bandWeight(walker)!!.first, 1e-9)
        assertNull(WalkTest.bandVo2(UiState()))
    }

    // ---------------------------------------------------------------- A19 fall-asleep timer

    /** Minutes at 70 then at 55 from minute [drop] (one reading a second); stops feeding when done. */
    private fun asleep(rest: Int? = 58, drop: Int = 10, until: Int = 120, low: Int = 55, stopAt: Int? = null): AsleepTest {
        val c = Clock()
        val t = AsleepTest(env(UiState(history = band(rest = rest)), c))
        t.start(0)
        var s = 0
        while (!t.done && s < until * 60) {
            c.t = s * 1000L
            t.onBpm(c.t, if (s / 60 < drop) 70 else low, emptyList())
            if (s % 60 == 59) t.onTick(c.t + 1000)
            if (stopAt != null && s == stopAt * 60) t.stop(c.t)
            s++
        }
        return t
    }

    @Test fun asleepFindsTheSettleAndKeepsIt() {
        val t = asleep()
        assertTrue(t.done)
        val v = t.view()
        // the 5-minute average first reaches 58 at minute 14 (minutes 10-13 at 55 and 9 at 70), then holds 10 minutes
        assertEquals(14, v.settled)
        assertTrue(v.confirmed)
        assertNull(v.why)
        val r = t.results().single()
        assertEquals(AsleepTest.KEY, r.key)
        assertEquals(14.0, r.value, 1e-9)
    }

    @Test fun asleepNeedsTheBandsRestingHeart() {
        val t = asleep(rest = null)
        assertTrue(t.done)
        assertTrue(t.view().why!!.contains("resting heart rate"))
        assertTrue(t.results().isEmpty())
    }

    @Test fun asleepStoppedOrNeverSettledKeepsNothing() {
        val stopped = asleep(stopAt = 16)
        assertTrue(stopped.done)
        assertEquals(14, stopped.view().settled)
        assertFalse(stopped.view().confirmed)
        assertTrue(stopped.view().why!!.contains("10 minutes"))
        assertTrue(stopped.results().isEmpty())
        val never = asleep(low = 64)
        assertTrue(never.done)
        assertNull(never.view().settled)
        assertTrue(never.view().why!!.contains("90 minutes"))
        assertTrue(never.results().isEmpty())
    }

    @Test fun asleepSettleNeedsTheHold() {
        val mins = List(10) { 70 } + List(5) { 55 } + List(4) { 66 } + List(20) { 55 }
        // the first dip does not hold (66 climbs back over 58 + 3), the second does
        val st = AsleepTest.settle(mins, 58)!!
        assertTrue(st.second)
        assertTrue("settled at ${st.first}", st.first > 15)
        assertEquals(null, AsleepTest.settle(List(30) { 70 }, 58))
        // a gap in a window means no average there
        assertNull(AsleepTest.rolling(listOf(55, null, 55, 55, 55))[4])
    }

    // ---------------------------------------------------------------- A14 heart drift

    private fun track(minutes: Int, mps: (Int) -> Double, bpm: (Int) -> Int?, alt: (Int) -> Double? = { 500.0 }): List<Pt> {
        val mLat = 111_195.0
        var m = 0.0
        return (0..minutes * 60).map { s ->
            if (s > 0) m += mps(s)
            Pt(s * 1000L, 46.5 + m / mLat, 9.5, 5f, alt(s), mps(s).toFloat(), bpm(s))
        }
    }

    @Test fun driftOfASteadyRun() {
        val d = Drift.of(track(35, { 2.5 }, { s -> 140 + 10 * s / 2100 }))
        assertNull(d.why)
        assertEquals(5, d.fromMin)
        assertEquals(35, d.toMin)
        // beats a metre in the second half against the first, at the same speed: about 3 %
        assertEquals(3.0, d.pct!!, 0.3)
        assertTrue(d.b!!.bpm > d.a!!.bpm)
        assertEquals(30, d.perMin.size)
        assertEquals(2.5 * 60 / 145.0, d.mPerBeat!!, 0.03)
        assertFalse(d.extra().contains(','))
    }

    @Test fun driftLeftOutWhenSpeedOrHillsChange() {
        val faster = Drift.of(track(35, { s -> if (s < 1200) 2.5 else 2.85 }, { 145 }))
        assertNull(faster.pct)
        assertTrue(faster.why!!.contains("speed"))
        val noAlt = Drift.of(track(35, { 2.5 }, { 145 }, { null }))
        assertNull(noAlt.pct)
        assertTrue(noAlt.why!!.contains("altitude"))
        val hill = Drift.of(track(35, { 2.5 }, { 145 }, { s -> if (s < 1200) 500.0 else 500.0 + (s - 1200) * 0.05 }))
        assertNull(hill.pct)
        assertTrue(hill.why!!.contains("hills"))
    }

    @Test fun driftNeedsTheBandAndTime() {
        assertTrue(Drift.of(track(35, { 2.5 }, { null })).why!!.contains("No band heart rate"))
        assertTrue(Drift.of(track(20, { 2.5 }, { 140 })).why!!.contains("25 min"))
        assertTrue(Drift.of(emptyList()).why!!.contains("No GPS"))
        // a 5-minute stop in the middle leaves no 20-minute steady stretch
        val stop = Drift.of(track(35, { s -> if (s in 900..1200) 0.0 else 2.5 }, { 140 }))
        assertNull(stop.pct)
        assertTrue(stop.why!!.contains("steady stretch"))
    }

    // ---------------------------------------------------------------- A17 yesterday's line

    @Test fun hourlyAveragesUpToNow() {
        val mins = List(24 * 60) { i -> if (i / 60 == 3) null else 60 + i / 60 }
        val h = sbHourly(mins, 5)
        assertEquals(60.0, h[0]!!, 1e-9)
        assertNull(h[3])
        assertEquals(65.0, h[5]!!, 1e-9)
        assertNull(h[6])
        assertEquals(24, sbHourly(emptyList(), 23).size)
    }

    @Test fun ghostGapAtThisHourElseTheLatestWithBoth() {
        val today = (0..23).map { if (it <= 19) 70.0 else null }
        val yest = (0..23).map { if (it == 19) null else 76.0 }
        assertEquals(18 to -6, ghostGap(today, yest, 19))
        assertEquals(10 to -6, ghostGap(today, yest, 10))
        assertNull(ghostGap(today, List(24) { null }, 19))
        assertTrue(abs(ghostGap(today, yest, 30)!!.second) == 6)
    }
}
