package app.small.airlive

import android.hardware.Sensor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.sin

/**
 * Critic round 7, fork L: Heart tests, Walk-to-run and Benchmarks. C-161 the screen kept on only while a watched test runs
 * (never for the pocket, face-down and laid-down tests, never for a page opened to read), C-162 the recording a walk-to-run
 * session started stops with it, C-166 a pocket bench left alone keeps nothing, C-168 Stop once every judged walk has ended
 * keeps the session, and Pause / Resume. Made-up values only.
 */
class R60_R7LTest {
    private val zone: ZoneId = ZoneOffset.UTC
    private val day: LocalDate = LocalDate.of(2026, 12, 6)
    private val t0: Long = day.atTime(9, 0).atZone(zone).toInstant().toEpochMilli()
    private val src = File("src/main/java/app/small/airlive")
    private fun read(f: String) = File(src, f).readText(Charsets.UTF_8)

    // ---------------------------------------------------------------- C-161: no test page holds the screen by itself

    @Test fun c161ATestPageOpenedJustToReadNeverHoldsTheScreen() {
        for (r in listOf("test:breathe", "test:walkrun", "test:flip", "test:standup", "test:bench", "test:bench.pullups", "test:jump", "test:gait", "test:skipping", "test:sensorlab", "record"))
            assertFalse("$r with nothing running", ScreenUse.keepsScreenOn(r))
        assertTrue(ScreenUse.keepsScreenOn("live"))
        assertTrue(ScreenUse.keepsScreenOn("show"))
        assertFalse(ScreenUse.keepsScreenOn("Today"))
        assertFalse(ScreenUse.keepsScreenOn(null))
    }

    private fun going(kind: String): LabRun = object : LabRun { override val kind = kind }

    @Test fun c161EachRouteRunningOrNot() {
        // watched tests: held on their own page while they run, never before or after, never from another test's page
        val watched = listOf(
            "test:breathe" to going("breathe"), "test:intervals" to going("intervals"), "test:walk" to going("walk"), "test:surfer" to going("surfer"),
            "test:bench" to BenchRun(bench = Bench.PUSHUPS), "test:bench.plank" to BenchRun(bench = Bench.PLANK),
            // a pocket bench on a phone with no motion sensor: the user taps each rep, so the user watches it
            "test:bench.pullups" to BenchRun(bench = Bench.PULLUPS, sensor = false),
        )
        for ((route, r) in watched) {
            assertTrue("$route while it runs", ScreenUse.keepsScreenOn(route, r, running = true))
            assertFalse("$route opened to read", ScreenUse.keepsScreenOn(route, null, running = false))
            assertFalse("$route once its test has ended (the result shown)", ScreenUse.keepsScreenOn(route, r, running = false))
            assertFalse("$route while another test runs", ScreenUse.keepsScreenOn(route, going("pattern"), running = true))
        }
        // pocket, face-down and laid-down tests: never held, running or not, on their page or on the recording's
        val darkOnes = listOf(
            "test:walkrun" to WalkRunRun(), "test:flip" to going("flip"), "test:standup" to going("standup"), "test:jump" to going("jump"),
            "test:gait" to going("gait"), "test:skipping" to going(ArcadeTests.SKIP), "test:asleep" to going("asleep"),
            "test:winddown" to going("winddown"), "test:standday" to going("standday"),
            "test:bench" to BenchRun(bench = Bench.PULLUPS), "test:bench.sitstand" to BenchRun(bench = Bench.SITSTAND, phase = BenchPhase.CHECK),
        )
        for ((route, r) in darkOnes) {
            assertTrue("$route is dark", ScreenUse.dark(r))
            assertFalse("$route while it runs", ScreenUse.keepsScreenOn(route, r, running = true))
            assertFalse("$route opened to read", ScreenUse.keepsScreenOn(route))
            assertFalse("the recording's page while $route runs", ScreenUse.keepsScreenOn("record", r, running = true, recording = true))
        }
        for ((_, r) in watched) assertFalse(ScreenUse.dark(r))
        assertFalse(ScreenUse.dark(null))
        // the recording's page: held while it records, as before (C-10), and while a watched test runs elsewhere
        assertTrue(ScreenUse.keepsScreenOn("record", recording = true))
        assertTrue(ScreenUse.keepsScreenOn("record", going("breathe"), running = true, recording = true))
        assertFalse(ScreenUse.keepsScreenOn("record", recording = false))
        // the live heart and Show stay as they were
        for (r in listOf("live", "show", "show:aquarium")) {
            assertTrue(r, ScreenUse.keepsScreenOn(r))
            assertTrue(r, ScreenUse.keepsScreenOn(r, WalkRunRun(), running = true))
        }
        assertFalse(ScreenUse.keepsScreenOn("sensors", going("breathe"), running = true))
        // the window's flag reads the running test and the recording, again whenever one of them changes
        val ma = read("MainActivity.kt")
        assertTrue(ma.contains("ScreenUse.keepsScreenOn(keepOnPage.value, real.lab.run, real.lab.running, real.recording)"))
        assertTrue(ma.contains("DisposableEffect(keepOn)"))
        assertFalse("no flag set by the route alone any more", ma.contains("if (ScreenUse.keepsScreenOn(name))"))
        // and their pages say so
        assertTrue(read("ClearMeasure.kt").contains("Note(\"Turn the screen off: it goes on.\")"))
        assertTrue(read("ClearStrength.kt").contains("Note(\"Turn the screen off: it goes on.\")"))
    }

    // ---------------------------------------------------------------- C-162: the session's own recording stops with it

    @Test fun c162ThePureDecision() {
        assertTrue(WalkRec.starts(WalkRec.ARG, recording = false))
        assertFalse("a recording the user started is left alone", WalkRec.starts(WalkRec.ARG, recording = true))
        assertFalse("started from the test's page: no recording", WalkRec.starts("", recording = false))
        assertTrue(WalkRec.stops(5_000L, recording = true, trackStart = 5_000L))
        assertFalse("never started one", WalkRec.stops(null, true, 5_000L))
        assertFalse("the user stopped it themselves", WalkRec.stops(5_000L, false, null))
        assertFalse("the user started another one mid-session", WalkRec.stops(5_000L, true, 9_000L))
    }

    /** A session with a recording that the test's hooks start and stop ([recAt] = a recording already running, its start). */
    private class RecRun(val test: WalkRunTest, val clock: LongArray, val starts: MutableList<Long>, val stops: MutableList<Long>, val rec: Array<Long?>)

    private fun recRun(arg: String, recAt: Long? = null, week: Int = 1): RecRun {
        val clock = longArrayOf(t0)
        val rec = arrayOf(recAt)
        val starts = ArrayList<Long>()
        val stops = ArrayList<Long>()
        val plan = WalkPlan(week = week)
        val env = LabEnv(ui = { ui(plan).copy(recording = rec[0] != null, trackStart = rec[0]) }, now = { clock[0] })
        val t = WalkRunTest(env, arg = arg,
            startRec = { starts += clock[0]; rec[0] = clock[0]; clock[0] },
            stopRec = { at -> stops += at; rec[0] = null })
        t.start(clock[0])
        return RecRun(t, clock, starts, stops, rec)
    }

    private fun RecRun.secs(n: Int) = repeat(n) { test.onBpm(clock[0] + 500, 125, emptyList()); clock[0] += 1000; test.onTick(clock[0]) }

    @Test fun c162ARecordingTheSessionStartedStopsAtSessionDone() {
        val x = recRun(WalkRec.ARG)
        assertEquals(listOf(t0), x.starts)
        assertTrue(x.test.view().stopsRec)
        x.secs(WalkToRun.total(WalkToRun.week(1)))
        assertTrue(x.test.done)
        assertTrue("not before Lab files the session", x.stops.isEmpty())
        x.test.results()
        assertEquals(listOf(t0), x.stops)
        assertEquals(null, x.rec[0])
        x.test.results()
        assertEquals("stopped once", 1, x.stops.size)
    }

    @Test fun c162AndOnStop() {
        val x = recRun(WalkRec.ARG)
        x.secs(600)
        x.test.stop(x.clock[0])
        x.test.results()
        assertEquals(listOf(t0), x.stops)
    }

    @Test fun c162ARecordingHeStartedHimselfIsLeftAlone() {
        val own = recRun(WalkRec.ARG, recAt = t0 - 3_600_000L)
        assertTrue(own.starts.isEmpty())
        assertFalse(own.test.view().stopsRec)
        own.secs(WalkToRun.total(WalkToRun.week(1)))
        own.test.results()
        assertTrue(own.stops.isEmpty())
        assertEquals(t0 - 3_600_000L, own.rec[0])
        // the session's recording stopped and another started by them mid-session: that one is theirs
        val again = recRun(WalkRec.ARG)
        again.secs(300)
        again.rec[0] = again.clock[0]
        again.secs(200)
        again.test.stop(again.clock[0])
        again.test.results()
        assertTrue(again.stops.isEmpty())
        // from the test's own page: no recording at all
        val page = recRun("")
        assertTrue(page.starts.isEmpty())
        page.secs(10); page.test.stop(page.clock[0]); page.test.results()
        assertTrue(page.stops.isEmpty())
    }

    @Test fun c162TheRowChecksLabsGateAndTheTestHoldsTheHooks() {
        val cm = read("ClearMeasure.kt")
        assertTrue(cm.contains("val gate = LabGate.refusal(\"walkrun\", s.out.guard.sim, false, true, true)"))
        assertTrue(cm.contains("if (gate == null && band && line != null) a.lab(LabCmd.Start(\"walkrun\", WalkRec.ARG))"))
        val m = read("Measure.kt")
        assertTrue(m.contains("onEnd = { MeasurePart.sessionDone(it) }, arg = arg,"))
        assertTrue(m.contains("startRec = { MeasureRec.start() }, stopRec = { MeasureRec.stop(it) })"))
        val ma = read("MeasureAndroid.kt")
        assertTrue(ma.contains("if (WalkRec.stops(at, e.ui.recording, e.ui.trackStart)) e.stopRecord()"))
        // the simulated heart rate: the row says Lab's own words and starts nothing
        assertEquals(LabGate.SIM, LabGate.refusal("walkrun", sim = true, needsFix = false, locAllowed = true, locOn = true))
    }

    // ---------------------------------------------------------------- C-162: Record a route's row no longer starts the recording itself

    @Test fun c162TheRecordRowLeavesTheRecordingToTheSession() {
        val cm = read("ClearMeasure.kt")
        assertFalse("the row started a recording before the test could refuse", cm.contains("a.toggleRecord()"))
    }

    // ---------------------------------------------------------------- C-166: a pocket bench left alone keeps nothing

    /** A 0.6 g bounce at 1 a second for [secs] seconds from [from] ms, 50 readings a second (a walk with the phone pocketed). */
    private fun bounce(b: BenchTest, clock: LongArray, from: Long, secs: Int) {
        for (k in 0 until secs * 50) {
            val t = from + k * 20L
            clock[0] = t
            val g = ((1.0 + 0.6 * sin(2 * PI * t / 1000.0)) * 9.80665).toFloat()
            b.onSensor(Sensor.TYPE_ACCELEROMETER, t * 1_000_000L, floatArrayOf(0f, 0f, g))
        }
    }

    @Test fun c166APullUpBenchLeftAloneInAPocketKeepsNothing() {
        val clock = longArrayOf(0)
        val b = BenchTest(LabEnv(now = { clock[0] }), Bench.PULLUPS, true)
        b.start(0)
        b.onTick(5_000)
        bounce(b, clock, 5_000, 120)
        assertTrue("the bounce counted reps", b.view().counted > 20)
        // nobody ends the count, nobody checks it: the count cap, then the check cap
        clock[0] = 5_000 + Benchmarks.POCKET_CAP_MS; b.onTick(clock[0])
        assertEquals(BenchPhase.CHECK, b.view().phase)
        clock[0] = 5_000 + 2 * Benchmarks.POCKET_CAP_MS; b.onTick(clock[0])
        assertTrue(b.done)
        assertFalse("an unchecked count is never kept", b.view().kept)
        assertTrue("never into best, due date or trend", b.results().isEmpty())
    }

    @Test fun c166ACountHeEndedHimselfIsStillKeptWhenTheCheckIsLeft() {
        val clock = longArrayOf(0)
        val b = BenchTest(LabEnv(now = { clock[0] }), Bench.PULLUPS, true)
        b.start(0)
        b.onTick(5_000)
        bounce(b, clock, 5_000, 30)
        b.act("done") // the user took the phone out and ended the count: the check screen shows the number
        assertEquals(BenchPhase.CHECK, b.view().phase)
        val seen = b.view().value
        clock[0] += Benchmarks.POCKET_CAP_MS; b.onTick(clock[0])
        assertTrue(b.done)
        assertTrue(b.view().kept)
        assertEquals(seen.toDouble(), b.results().single().value, 1e-9)
    }

    // ---------------------------------------------------------------- C-168: Stop after the judged walks keeps the session

    private fun ui(plan: WalkPlan) = UiState(age = 40, restLatest = 58 to day, connected = true, bpm = 120, out = OutUi(measure = MeasureUi(ready = true, walk = plan)))

    private class Run(val test: WalkRunTest, val clock: LongArray, val calls: MutableList<String>, val ended: MutableList<WalkSession>)

    private fun walkRun(plan: WalkPlan): Run {
        val clock = longArrayOf(t0)
        val calls = ArrayList<String>()
        val ended = ArrayList<WalkSession>()
        val t = WalkRunTest(LabEnv(ui = { ui(plan) }, now = { clock[0] }), voice = { calls += it }, onEnd = { ended += it })
        t.start(clock[0])
        return Run(t, clock, calls, ended)
    }

    /** [secs] wall seconds: a reading each second (runs 150, the warm-up 100, walks [walk]), then the tick. */
    private fun Run.go(secs: Int, walk: Int = 125, bpm: Int? = null) {
        repeat(secs) {
            val v = test.view()
            val b = v.blocks.getOrNull(v.index)
            val x = bpm ?: when { b == null || v.index == 0 -> 100; b.run -> 150; else -> walk }
            test.onBpm(clock[0] + 500, x, emptyList())
            clock[0] += 1000
            test.onTick(clock[0])
        }
    }

    @Test fun c168StopInTheCoolDownOfWeeks1To6KeepsTheFinishedSession() {
        val plan = WalkPlan(week = 3, passed = 0)
        val blocks = WalkToRun.week(3)
        val cool = WalkToRun.startOf(blocks, blocks.lastIndex)
        val x = walkRun(plan)
        x.go(cool + 60) // all six runs and walks done, a minute into the cool-down
        x.test.stop(x.clock[0])
        assertTrue(x.test.done)
        assertEquals(WalkVerdict.PASS, x.test.view().verdict)
        assertEquals("the week reached: week 3, one session passed", 3.0, x.test.results().single().value, 1e-9)
        assertEquals(WalkVerdict.PASS, x.ended.single().verdict)
        assertEquals(cool + 60, x.ended.single().secs)
        // a stop before the cool-down is still a stop
        val y = walkRun(plan)
        y.go(cool - 30)
        y.test.stop(y.clock[0])
        assertEquals(WalkVerdict.STOPPED, y.test.view().verdict)
        assertTrue(y.test.results().isEmpty())
    }

    @Test fun c168InWeeks7And8TheCoolDownIsTheJudgedWalkSoStopCountsAfterItsFirst2Minutes() {
        val plan = WalkPlan(week = 7, passed = 0)
        val blocks = WalkToRun.week(7)
        val cool = WalkToRun.startOf(blocks, blocks.lastIndex)
        val x = walkRun(plan)
        x.go(cool + 150)
        x.test.stop(x.clock[0])
        assertEquals(WalkVerdict.PASS, x.test.view().verdict)
        assertEquals(1, x.test.view().walks.size)
        val y = walkRun(plan)
        y.go(cool + 60)
        y.test.stop(y.clock[0])
        assertEquals(WalkVerdict.STOPPED, y.test.view().verdict)
    }

    @Test fun c168PauseStopsTheClockAndResumeGoesOnFromThere() {
        val x = walkRun(WalkPlan(week = 1))
        x.go(320) // 20 s into the first run
        val callsBefore = x.calls.size
        x.test.act("pause")
        x.go(90, bpm = 110) // a traffic light
        assertEquals("the clock stood still while paused", 320, x.test.view().secs)
        x.test.act("resume")
        assertEquals(320, x.test.view().secs)
        assertEquals("40 s left in the run, as before the pause", 40, x.test.view().left)
        x.go(40)
        assertEquals(360, x.test.view().secs)
        assertTrue("the next block's call came at its time", x.calls.drop(callsBefore).any { it.startsWith("Walk") })
        // the whole session ends 90 s later on the wall clock than it would have
        val total = WalkToRun.total(WalkToRun.week(1))
        x.go(total - 360 - 1)
        assertFalse(x.test.done)
        x.go(1)
        assertTrue(x.test.done)
        assertEquals(WalkVerdict.PASS, x.test.view().verdict)
    }

    @Test fun c168TheJudgePointOfEachWeek() {
        for (w in 1..6) {
            val b = WalkToRun.week(w)
            assertEquals("week $w: the cool-down's start", WalkToRun.startOf(b, b.lastIndex), WalkToRun.judgeFrom(b))
        }
        for (w in 7..8) {
            val b = WalkToRun.week(w)
            assertEquals("week $w: 2 min into the cool-down (the judged walk)", WalkToRun.startOf(b, b.lastIndex) + 120, WalkToRun.judgeFrom(b))
        }
    }

    @Test fun c168ReadingsWhilePausedAreLeftOutOfTheWalk() {
        // week 3: the first walk after a run is 420-540 s; their heart stays high in it, but a pause at a bench reads low
        val x = walkRun(WalkPlan(week = 3))
        x.go(430, walk = 150)
        x.test.act("pause")
        assertTrue(x.test.view().paused)
        x.go(60, bpm = 100)
        assertEquals("Heart now still shows while paused", 100, x.test.view().bpm)
        x.test.act("resume")
        assertFalse(x.test.view().paused)
        x.go(130, walk = 150)
        val first = x.test.view().walks.first()
        assertEquals(2, first.block)
        assertEquals("the paused minute's low readings never counted as coming back", false, first.came)
        // the readings before the pause moved on with the clock: the trace keeps its first minute where it was
        assertEquals(100.0, x.test.view().trace.first()!!, 1e-9)
    }

    @Test fun c168APauseLeftTooLongEndsTheSessionAsAStop() {
        assertEquals(15, WalkToRun.PAUSE_MAX_MIN)
        assertTrue("the screen says the same number", read("ClearMeasure.kt").contains("After 15 minutes paused, the session ends as a stop."))
        val x = walkRun(WalkPlan(week = 2))
        x.go(400)
        x.test.act("pause")
        x.go(WalkToRun.PAUSE_MAX_MIN * 60 - 1)
        assertFalse(x.test.done)
        x.go(1)
        assertTrue("the band link and the process are let go", x.test.done)
        assertEquals(WalkVerdict.STOPPED, x.test.view().verdict)
        assertEquals("the session's time is what ran, not the pause", 400, x.ended.let { x.test.results(); it.single().secs })
        // Pause and Resume do nothing once it has ended
        x.test.act("resume")
        assertTrue(x.test.done)
    }

    // ---------------------------------------------------------------- C-166: more paths

    @Test fun c166ATapDuringTheCountIsNotACheckAndTheNotificationsStopKeepsNothingUnchecked() {
        val clock = longArrayOf(0)
        val b = BenchTest(LabEnv(now = { clock[0] }), Bench.PULLUPS, true)
        b.start(0)
        b.onTick(5_000)
        bounce(b, clock, 5_000, 30)
        b.act("plus") // early in the count; then the phone goes back in the pocket
        clock[0] = 5_000 + 2 * Benchmarks.POCKET_CAP_MS; b.onTick(clock[0]); b.onTick(clock[0]) // the count cap, then the check's
        assertTrue(b.done)
        assertTrue(b.results().isEmpty())
        val v = b.view()
        assertTrue(v.leftAlone && v.unchecked)
        // the record notification's Stop mid-count: nothing the user checked, nothing kept
        val n = BenchTest(LabEnv(now = { clock[0] }), Bench.SITSTAND, true)
        clock[0] = 0; n.start(0); n.onTick(5_000)
        bounce(n, clock, 5_000, 10)
        n.stop(clock[0])
        assertTrue(n.results().isEmpty())
        assertTrue(n.view().unchecked && !n.view().leftAlone)
        // the screen's Keep in the check is a check: kept
        val k = BenchTest(LabEnv(now = { clock[0] }), Bench.SITSTAND, true)
        clock[0] = 0; k.start(0); k.onTick(5_000)
        bounce(k, clock, 5_000, 31)
        assertEquals(BenchPhase.CHECK, k.view().phase)
        k.act("keep"); k.stop(clock[0])
        assertEquals(k.view().value.toDouble(), k.results().single().value, 1e-9)
        assertFalse(k.view().unchecked)
        // a bench the user watches (push-ups under their chest): Stop keeps what is shown, as before
        val p = BenchTest(LabEnv(now = { clock[0] }), Bench.PUSHUPS, false)
        clock[0] = 0; p.start(0); p.onTick(5_000)
        repeat(12) { p.act("plus") }
        p.stop(6_000)
        assertEquals(12.0, p.results().single().value, 1e-9)
        // the screen: Keep sends the check first; the result says why nothing was kept
        val cs = read("ClearStrength.kt")
        assertTrue(cs.contains("a.lab(LabCmd.Act(\"keep\")); a.lab(LabCmd.Stop)"))
        assertTrue(cs.contains("r.leftAlone -> \"Left alone: nothing kept.\""))
    }
}
