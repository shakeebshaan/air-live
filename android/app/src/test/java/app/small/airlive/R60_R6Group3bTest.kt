package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * Critic round 6, group 3 (fork B): C-143 the band-link reasons drawn, C-144 the real maximum, C-145 Tools sessions that
 * close by themselves, C-146 Show and Games on the app's own goal, steps and zones, C-147 Heart tests that run blind or
 * point nowhere. Made-up values only.
 */
class R60_R6Group3bTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 12, 18)
    private val dayStart: Instant = day.atStartOfDay(zone).toInstant()
    private val noon = dayStart.toEpochMilli() + 12 * 3_600_000L
    private val g = 9.80665f

    private fun src(name: String): String = File("src/main/java/app/small/airlive/$name").readText()

    // ---------------------------------------------------------------- C-143

    @Test fun c143LocationOffBelowAndroid12IsTheReasonHeartAndTheBandSheetShow() {
        assertEquals(RlHeartGone.LOCATION_OFF, RlHeartGone.scanStatus(29, locationOn = false, foundAny = false))
        assertEquals(RlHeartGone.LOCATION_OFF, RlHeartGone.scanStatus(30, false, true))
        assertFalse("Android 12+: BLUETOOTH_SCAN is neverForLocation", RlHeartGone.scanStatus(31, false, false).startsWith("Location is off"))
        assertTrue(RlHeartGone.scanStatus(29, true, false).startsWith("Looking for the band"))
        // the scan's 25 s: the reason, never "Searching … Keep it close"
        val off = UiState(scanning = true, status = RlHeartGone.LOCATION_OFF)
        assertEquals("Location is off", RlHeartGone.words(off).first)
        assertEquals("Location is off", RlHeartGone.words(off.copy(scanning = false)).first)
        // Nearby devices refused (also twice: Android shows no dialog): said, on HEART and the Band sheet
        val nearby = UiState(status = RlHeartGone.NEARBY_OFF)
        assertEquals("Nearby devices off", RlHeartGone.words(nearby).first)
        assertEquals(RlHeartGone.NEARBY_OFF, RlHeartGone.sheetLine(nearby, live = false))
        assertEquals("Bluetooth is off", RlHeartGone.words(UiState(status = "Turn Bluetooth on, then tap Scan")).first)
        // no reason: the plain words stay
        assertEquals("Not linked", RlHeartGone.words(UiState()).first)
        assertEquals("Searching", RlHeartGone.words(UiState(scanning = true, status = RlHeartGone.scanStatus(33, true, false))).first)
        assertNull("live: no line under Status", RlHeartGone.sheetLine(nearby, live = true))
        // wired: the engine writes them, the Band sheet draws the line
        val engine = src("Engine.kt")
        assertTrue(engine.contains("RlHeartGone.scanStatus(Build.VERSION.SDK_INT, phoneLocationOn()"))
        assertTrue(engine.contains("status(if (Build.VERSION.SDK_INT >= 31) RlHeartGone.NEARBY_OFF"))
        assertTrue(src("ClearApp.kt").contains("RlHeartGone.sheetLine(s, heartLive(s))"))
    }

    // ---------------------------------------------------------------- C-144

    @Test fun c144TheRealMaxPageUsesTheZonesRestingRateAndNeverSwitchesThemOff() {
        // before today's sync: the zones' resting rate is the latest one, so the page has one too
        val s = UiState(age = 35, restLatest = 58 to day.minusDays(1))
        assertEquals(58, RealMax.restOf(s))
        assertEquals(s.zones!!.rest, RealMax.restOf(s))
        assertNull(RealMax.unusable(181, s.age, RealMax.restOf(s)))
        val page = src("ClearLabHeart.kt")
        assertTrue(page.contains("val rest = RealMax.restOf(s)"))
        assertFalse("opening the page clears no setting", page.contains("LabCmd.Pref(RealMax.PREF, null)"))
    }

    @Test fun c144TheHeldMaxComesDownWhenItsPeakIsOlderThan90Days() {
        val aug1 = LocalDate.of(2026, 8, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val dec10 = LocalDate.of(2026, 12, 10).atStartOfDay(zone).toInstant().toEpochMilli()
        val rs = listOf(
            LabResult(aug1, RealMax.HELD, 192.0), LabResult(aug1 + 60_000, RealMax.KEY, 192.0),
            LabResult(dec10, RealMax.HELD, 181.0),
        )
        assertEquals(192, RealMax.held90(rs, aug1 + 30 * 86_400_000L))
        assertEquals("18 Dec: the 90-day best", 181, RealMax.held90(rs, noon))
        assertEquals(181, RealMax.inUse(rs, mapOf(RealMax.PREF to "1"), noon))
        assertNull("switch off: 220 − age", RealMax.inUse(rs, emptyMap(), noon))
        assertNull("nothing in 90 days", RealMax.held90(rs.take(2), noon))
        assertTrue(src("Engine.kt").contains("RealMax.inUse(l.results, l.prefs, System.currentTimeMillis())"))
        // under 90 % of 220 − age the zones keep the age estimate (the page no longer switches it off)
        assertNull(Zones.of(35, 60, 160)!!.realMax)
        assertEquals(181, Zones.of(35, 60, 181)!!.max)
    }

    @Test fun c144ALiveHeldPeakIsKeptPastAnExpiredOne() {
        val aug1 = LocalDate.of(2026, 8, 1).atStartOfDay(zone).toInstant().toEpochMilli()
        val kept = mutableListOf(LabResult(aug1, RealMax.HELD, 192.0), LabResult(aug1, RealMax.KEY, 192.0))
        val hp = HeldPeak(LabEnv(results = { kept.sortedBy { it.t } }, keep = { kept += it }), zone)
        for (i in 0..10) hp.onBpm(noon + i * 1000L, 181)
        hp.onTick(noon + 75_000L)
        assertTrue("181 is kept as the real maximum: the 192 of 1 Aug is older than 90 days", kept.any { it.key == RealMax.KEY && it.value == 181.0 })
    }

    // ---------------------------------------------------------------- C-145

    @Test fun c145FlipToStartNeverHoldsThePhoneAwakeForever() {
        val clock = longArrayOf(0)
        val env = LabEnv(now = { clock[0] })
        val never = FlipTest(env, "breathe")
        never.start(0)
        never.onTick(FlipTest.WAIT_MS - 1000)
        assertFalse(never.done)
        never.onTick(FlipTest.WAIT_MS)
        assertTrue("2 min without being laid face down: stopped", never.done)
        assertTrue(never.view().problem!!.contains("2 minutes"))
        assertTrue(never.results().isEmpty())

        val run = FlipTest(env, "sit")
        run.start(0)
        for (ms in 0..3_000 step 100) { clock[0] = ms.toLong(); run.feed(clock[0], -g, true) }
        assertEquals(FlipPhase.RUNNING, run.view().phase)
        val from = clock[0]
        clock[0] = from + FlipTest.RUN_MS - 5000; run.onTick(clock[0])
        assertFalse(run.done)
        clock[0] = from + FlipTest.RUN_MS + 5000; run.onTick(clock[0])
        assertTrue("never lifted: ends at 60 min", run.done)
        assertTrue(run.view().seconds in 3590..3600)
        assertEquals(1, run.results().size)
    }

    @Test fun c145APocketBenchStopsCountingAt5MinutesAndACheckLeftAloneEnds() {
        val clock = longArrayOf(0)
        val env = LabEnv(now = { clock[0] })
        val b = BenchTest(env, Bench.PULLUPS, true)
        assertTrue(b.keepAlive)
        b.start(0)
        b.onTick(5_000)
        assertEquals(BenchPhase.COUNT, b.view().phase)
        b.onTick(5_000 + Benchmarks.POCKET_CAP_MS)
        assertEquals(BenchPhase.CHECK, b.view().phase)
        b.onTick(5_000 + 2 * Benchmarks.POCKET_CAP_MS - 1000)
        assertFalse(b.done)
        b.onTick(5_000 + 2 * Benchmarks.POCKET_CAP_MS)
        assertTrue("a check nobody answers ends as Stop would", b.done)
        // a bench on the screen (no wake lock) keeps its own pace
        val p = BenchTest(env, Bench.PUSHUPS, false)
        assertFalse(p.keepAlive)
        p.start(0)
        p.onTick(5_000 + 4 * Benchmarks.POCKET_CAP_MS)
        assertEquals(BenchPhase.COUNT, p.view().phase)
    }

    @Test fun c145ACameraThatOpensAfterBackIsClosedThere() {
        assertTrue(CamGate.keep(wanted = true, openedAt = 3, gen = 3))
        assertFalse("closed since it was asked", CamGate.keep(true, 3, 4))
        assertFalse("no longer wanted", CamGate.keep(false, 3, 3))
        val fx = src("ClearShowFx.kt")
        assertTrue(fx.contains("if (!CamGate.keep(wanted, g, gen)) { d.close(); t.quitSafely()"))
        assertTrue("a camera still opening keeps its thread for onOpened", fx.contains("if (!opening) thread?.quitSafely()"))
    }

    // ---------------------------------------------------------------- C-146

    private val read: Instant = dayStart.plusSeconds(11 * 3600L)

    @Test fun c146ShowsGoalMomentFiresAtTodaysOwnGoalOnTheMergedSteps() {
        val pinned = UiState().let { it.copy(out = it.out.copy(prefs = it.out.prefs + (PriceKeys.U6_PIN_STEPS to "8000"))) }
        fun at(n: Long) = pinned.copy(history = BandDay(null, emptyMap(), steps = n, readAt = read))
        val w = MomentWatch(zone)
        assertNull(w.second(noon, at(7_900)))
        val m = w.second(noon + 1000, at(8_050))
        assertEquals("goal 8,000: the moment fires at 8,050, not at 10,000", MomentKind.GOAL, m!!.kind)
        assertEquals("Steps goal · 8,000", m.words)
        // band 9,500 + phone 700 = 10,200: past the first goal of 10,000
        val band = UiState().copy(history = BandDay(null, emptyMap(), steps = 9_500, readAt = read))
        val v = MomentWatch(zone)
        assertNull(v.second(noon, band))
        val merged = band.copy(phoneDays = mapOf(day to DaySteps(day, 9_500, 700)))
        assertEquals(MomentKind.GOAL, v.second(noon + 1000, merged)!!.kind)
    }

    @Test fun c146DayClockAndReplayTotalIsTheMergedSteps() {
        val s = UiState(history = BandDay(null, emptyMap(), steps = 9_500, readAt = read), phoneDays = mapOf(day to DaySteps(day, 9_500, 700)))
        assertEquals(10_200L, DayModels.of(s, noon, zone).stepsTotal)
        assertTrue(src("ClearShow.kt").contains("stepsToday(s).let { v ->"))
        assertTrue(src("ClearShowViz.kt").contains("steps = stepsToday(s), goal = stepGoal(s)"))
    }

    @Test fun c146ZoneCaptureAndTheFastedQuestUseTheMeasuredMax() {
        val real = UiState(age = 35, restTyped = 60, realMax = 195)
        assertEquals("HEART's fat-burn band", 117 to 137, Capture.bandOf(real))
        assertEquals(117 to 137, DayGamesMath.burnBandOf(real))
        val est = UiState(age = 35, restTyped = 60)
        assertEquals(111 to 130, Capture.bandOf(est))
        assertEquals(111 to 130, DayGamesMath.burnBandOf(est))
        assertNull(Capture.bandOf(UiState()))
        assertTrue(src("DayGamesAndroid.kt").contains("DayGamesMath.burnBandOf(s)"))
        assertFalse(src("Capture.kt").contains("Capture.band(s.burn.band, s.age)"))
    }

    // ---------------------------------------------------------------- C-147

    @Test fun c147BandTestsAreRefusedWhileSimulatedAndGpsTestsWithoutLocation() {
        assertEquals(LabGate.SIM, LabGate.refusal("breathe", sim = true, needsFix = false, locAllowed = true, locOn = true))
        assertEquals(LabGate.SIM, LabGate.refusal("intervals", true, false, true, true))
        assertNull("a phone-only test runs with the simulation", LabGate.refusal("flip", true, false, true, true))
        assertEquals(LabGate.LOC_PERM, LabGate.refusal("walk", false, true, locAllowed = false, locOn = true))
        assertEquals(LabGate.LOC_OFF, LabGate.refusal("walk", false, true, locAllowed = true, locOn = false))
        assertNull(LabGate.refusal("walk", false, true, true, true))
        assertNull(LabGate.refusal("breathe", false, false, false, false))
        assertTrue(src("Lab.kt").contains("LabGate.refusal(kind, s.out.guard.sim || LiveGuard.simOn, t.needsFix, locAllowed, locOn)"))
        assertTrue(src("ClearLab.kt").contains("simRefused != null -> EmptyBlock(simRefused)"))
        val walk = src("ClearLabSession.kt")
        assertTrue(walk.contains("locRefused != null -> locRefused"))
        assertTrue(walk.contains("if (!locAllowed) { NeedsBlock(Perm.LOCATION)"))
    }

    @Test fun c147HeartTestsHasARecoveryRowAndTheBedtimeTagOpensItsTest() {
        val lab = src("ClearLab.kt")
        assertTrue(lab.contains("ListRow(\"Recovery test\", \"Recovery after effort\", Icons.Rounded.Timer, chevron = true) { nav.open(\"recovery\") }"))
        for (w in listOf("Recovery test", "Recovery after effort")) for (l in listOf(AppLang.HI, AppLang.TE, AppLang.UR))
            assertNotNull("$w in $l", Lang.rows(l).filterIndexed { i, _ -> i % 2 == 0 }.firstOrNull { it == w })
        val tag = src("OutData.kt")
        assertTrue(tag.contains("e.goScreen(1, \"test:asleep\")"))
        assertFalse(tag.contains("e.goScreen(0, \"night\")"))
    }
}
