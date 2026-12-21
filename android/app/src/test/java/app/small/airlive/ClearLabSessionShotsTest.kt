package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

/*
 * 4.1 fork B renders: A10 session (before, during with A17's ghost, the 5 minutes after, the result), A11 the walk test
 * (before, waiting for GPS, walking, a result, no result), A19 the fall-asleep timer (before, in bed, settled), A17's
 * yesterday line on Heart now, A14 heart drift on Workouts and A19's row on Last night. Made-up data only: the traces
 * below are invented curves, the track starts at the invented test origin (46.5, 9.5).
 */

internal object LS {
    private val now = Sample.now.toEpochMilli()
    private const val DAY = 86_400_000L

    /** A made-up session through the real logic: [mins] minutes during, rising to [top]; after End it falls back. */
    fun session(tag: String, t0: Long, mins: Int, top: Int, results: List<LabResult> = emptyList(), stopAtS: Int? = null): SessionTest {
        var clock = t0
        val hist = List(180) { i -> (68 + 2 * sin(i / 9.0)).roundToInt() }
        val t = SessionTest(LabEnv(ui = { UiState(hrHistory = hist) }, now = { clock }, results = { results }), tag)
        t.start(t0)
        val dur = mins * 60
        for (s in 1 until dur) {
            if (stopAtS != null && s >= stopAtS) return t
            clock = t0 + s * 1000L
            val v = 70 + (top - 70) * (1 - exp(-s / (dur / 3.0))) + 2 * sin(s / 7.0)
            t.onBpm(clock, v.roundToInt(), emptyList())
        }
        clock = t0 + dur * 1000L
        t.act(SessionTest.END)
        var s = dur
        while (!t.done) {
            clock = t0 + s * 1000L
            val k = s - dur
            t.onBpm(clock, (70 + (top - 70) * exp(-k / 70.0) + 2 * sin(s / 7.0)).roundToInt(), emptyList())
            t.onTick(clock)
            s++
        }
        return t
    }

    val older: List<LabResult> = listOf(
        session("sauna", now - 9 * DAY, 12, 118).results(),
        session("a talk", now - 6 * DAY, 8, 96).results(),
        session("sauna", now - 4 * DAY, 12, 114).results(),
        session("meditation", now - 2 * DAY, 10, 74).results(),
    ).flatten()

    private val todayT0 = now - 40 * 60_000L
    val running: SessionRun = session("sauna", todayT0, 15, 110, older, stopAtS = 12 * 60 + 20).view()
    private val done = session("sauna", todayT0, 12, 109, older)
    val result: SessionRun = done.view()
    val allSessions: List<LabResult> = older + done.results()
    val after: SessionRun = run {
        // 2 minutes into the after part
        var clock = todayT0
        val hist = List(180) { 69 }
        val t = SessionTest(LabEnv(ui = { UiState(hrHistory = hist) }, now = { clock }, results = { older }), "sauna")
        t.start(todayT0)
        for (s in 1 until 720) { clock = todayT0 + s * 1000L; t.onBpm(clock, (70 + 40 * (1 - exp(-s / 240.0))).roundToInt(), emptyList()) }
        clock = todayT0 + 720_000
        t.act(SessionTest.END)
        for (k in 0 until 125) { clock = todayT0 + 720_000 + k * 1000L; t.onBpm(clock, (70 + 40 * exp(-k / 70.0)).roundToInt(), emptyList()); t.onTick(clock) }
        t.view()
    }

    fun lab(run: LabRun?, running: Boolean, results: List<LabResult> = allSessions, justKept: List<LabResult> = emptyList()) =
        CS.ui.copy(lab = LabUi(run = run, running = running, results = results, justKept = justKept))

    // A11
    private val walks = listOf(36.2, 37.0, 36.6, 37.9).mapIndexed { i, v ->
        LabResult(now - (30 - i * 7) * DAY, WalkTest.KEY, v, "1.6 km in 15:${40 - i * 3}; 1${18 + i} bpm at the end; 74.5 kg; female; age 35")
    }
    private val walkUi = CS.ui.copy(age = 35)
    val walkBefore = walkUi.copy(lab = LabUi(prefs = mapOf(WalkTest.PREF_SEX to "f"), results = walks))
    val walkNoWeight = walkUi.copy(history = walkUi.history?.copy(trends = walkUi.history!!.trends - Kind.WEIGHT, more = walkUi.history!!.more - Kind.WEIGHT), lab = LabUi(results = walks))
    val walkWaiting = walkUi.copy(lab = LabUi(run = WalkRun(phase = 0, accM = 34f, kg = 74.5, male = false, age = 35), running = true, results = walks))
    val walkWalking = walkUi.copy(lab = LabUi(run = WalkRun(phase = 1, metres = 912.0, secs = 541, bpm = 121, accM = 6f, kg = 74.5, male = false, age = 35), running = true, results = walks))
    private val keptWalk = LabResult(now - 20 * 60_000L, WalkTest.KEY, 38.4, "1.6 km in 15:02; 124 bpm at the end; 74.5 kg; female; age 35")
    val walkResult = walkUi.copy(lab = LabUi(
        run = WalkRun(phase = 2, metres = WalkTest.MILE_M, secs = 902, finishS = 902, endBpm = 124, vo2 = 38.4, kg = 74.5, male = false, age = 35),
        results = walks + keptWalk, justKept = listOf(keptWalk),
    ))
    val walkNoResult = walkUi.copy(lab = LabUi(
        run = WalkRun(phase = 2, metres = WalkTest.MILE_M, secs = 507, finishS = 507, endBpm = 151, kg = 74.5, male = false, age = 35,
            why = "1.6 km in under 10 minutes is a jog; the formula is for walking, so no result."),
        results = walks,
    ))

    // A19
    private val nights = listOf(18.0, 23.0, 15.0, 21.0, 19.0).mapIndexed { i, v -> LabResult(now - (6 - i) * DAY - 3 * 3_600_000L, AsleepTest.KEY, v, "sleeping level 58 bpm") }
    private fun mins(n: Int) = List(n) { k -> (72 - 16 * (1 - exp(-k / 7.0)) + 1.5 * sin(k / 2.3)).roundToInt() }
    private val rest = CS.ui.copy(history = CS.ui.history?.copy(restingHr = 58))
    val asleepBefore = rest.copy(lab = LabUi(results = nights))
    val asleepRunning = rest.copy(lab = LabUi(run = AsleepRun(elapsedS = 11 * 60 + 40, level = 58, bpm = 61, mins = mins(11), roll = 62), running = true, results = nights))
    private val keptNight = LabResult(now - 30 * 60_000L, AsleepTest.KEY, 16.0, "sleeping level 58 bpm")
    val asleepResult = rest.copy(lab = LabUi(
        run = AsleepRun(elapsedS = 26 * 60, level = 58, bpm = 56, mins = mins(26), roll = 57, settled = 16, confirmed = true, ended = true),
        results = nights + keptNight, justKept = listOf(keptNight),
    ))
    val night = rest.copy(lab = LabUi(results = nights))

    // A17 with a session running
    val ghostRunning = lab(running, true)

    // A14: a made-up steady 38-minute run whose heart creeps up, laid on the sample's first workout
    private val wStart = CS.ui.history?.workouts?.firstOrNull()?.start?.toEpochMilli() ?: (now - 3 * 3_600_000L)
    private val steady: List<Pt> = run {
        var m = 0.0
        (0..38 * 60).map { s ->
            val v = 2.6 + 0.08 * sin(s / 40.0)
            if (s > 0) m += v
            Pt(wStart + s * 1000L, 46.5 + m / 111_195.0, 9.5, 5f, 412.0 + 1.2 * sin(s / 300.0), v.toFloat(), (138 + 14 * s / 2280.0 + 2 * sin(s / 11.0)).roundToInt())
        }
    }
    private val drifts = listOf(4.1, 6.3, 3.2).mapIndexed { i, v -> LabResult(wStart - (21 - i * 6) * DAY, Drift.KEY, v, "steady 24 min") }
    val drift = CS.ui.copy(workoutTracks = mapOf(wStart to steady), lab = LabUi(results = drifts))
}

/** A host screen's own section alone on a detail frame (Heart now, Workouts and Last night are taller than one render). */
private fun Paparazzi.alone(st: UiState, title: String, body: @Composable (UiState) -> Unit) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72))) {
                Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(st) } }
            }
        }
    }
}

class ClearLabSessionShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val session = listOf("tests", "test:session")
    private val walk = listOf("tests", "test:walk")
    private val asleep = listOf("night", "test:asleep")

    // A10 session + A17 ghost
    @Test fun sessionBefore() = paparazzi.both(LS.lab(null, false), tab = 1, stack = session)
    @Test fun sessionRunning() = paparazzi.both(LS.lab(LS.running, true), tab = 1, stack = session)
    @Test fun sessionAfterPart() = paparazzi.both(LS.lab(LS.after, true), tab = 1, stack = session)
    @Test fun sessionResult() = paparazzi.both(LS.lab(LS.result, false), tab = 1, stack = session)
    @Test fun sessionFirstEver() = paparazzi.both(CS.ui, tab = 1, stack = session)

    // A11 walk test
    @Test fun walkBefore() = paparazzi.both(LS.walkBefore, tab = 1, stack = walk)
    @Test fun walkNoBandWeight() = paparazzi.both(LS.walkNoWeight, tab = 1, stack = walk)
    @Test fun walkWaitingForGps() = paparazzi.both(LS.walkWaiting, tab = 1, stack = walk)
    @Test fun walkWalking() = paparazzi.both(LS.walkWalking, tab = 1, stack = walk)
    @Test fun walkResult() = paparazzi.both(LS.walkResult, tab = 1, stack = walk)
    @Test fun walkNoResult() = paparazzi.both(LS.walkNoResult, tab = 1, stack = walk)

    // A19 fall-asleep timer
    @Test fun asleepBefore() = paparazzi.both(LS.asleepBefore, tab = 3, stack = asleep)
    @Test fun asleepInBed() = paparazzi.both(LS.asleepRunning, tab = 3, stack = asleep)
    @Test fun asleepSettled() = paparazzi.both(LS.asleepResult, tab = 3, stack = asleep)
    @Test fun asleepNoRestingHeart() = paparazzi.both(CS.ui.copy(history = CS.ui.history?.copy(restingHr = null, trends = CS.ui.history!!.trends - Kind.RESTING_HR)), tab = 3, stack = asleep)

    // the sections in their hosts
    @Test fun ghostOnHeartNow() = paparazzi.both(tab = 1, stack = listOf("live"))
    @Test fun ghostWithSessionRunning() = paparazzi.both(LS.ghostRunning, tab = 1, stack = listOf("live"))
    @Test fun driftOnWorkouts() = paparazzi.both(LS.drift, tab = 2, stack = listOf("workouts"))
    @Test fun asleepOnLastNight() = paparazzi.both(LS.night, tab = 3, stack = listOf("night"))

    // the same sections alone (below the fold of their hosts)
    @Test fun ghostAlone() = paparazzi.alone(CS.ui, "Heart now") { GhostLine(it) }
    @Test fun ghostAloneSessionRunning() = paparazzi.alone(LS.ghostRunning, "Heart now") { GhostLine(it) }
    @Test fun driftAlone() = paparazzi.alone(LS.drift, "Workouts") { DriftSection(it) }
    @Test fun asleepAlone() = paparazzi.alone(LS.night, "Last night") { AsleepSection(it) }
}

/** The largest text: the session result at 2x. */
class ClearLabSessionBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun sessionResult() = paparazzi.both(LS.lab(LS.result, false), tab = 1, stack = listOf("tests", "test:session"))
    @Test fun walkResult() = paparazzi.both(LS.walkResult, tab = 1, stack = listOf("tests", "test:walk"))
}
