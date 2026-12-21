package app.small.airlive

import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/*
 * Critic round 7, fork L renders (REDLINE): walk-to-run running with its Pause and the screen-off line (C-161, C-168), the
 * session that started the recording (C-162), paused (C-168), Record a route's row (C-162), a pocket benchmark counting
 * and in its check (C-161, C-166) and one left alone (C-166). Each page's drawn words are asserted too. Made-up data only.
 */
internal object R7LShots {
    private fun walk(st: UiState, f: (WalkRunRun) -> WalkRunRun): UiState = st.copy(lab = st.lab.copy(run = f(st.lab.run as WalkRunRun)))

    /** 18:10 into week 3's second session, the recording started by the session. */
    val walkLive: UiState by lazy { walk(MeasureSamples.walkRunning) { it.copy(stopsRec = true) } }
    val walkPaused: UiState by lazy { walk(MeasureSamples.walkRunning) { it.copy(paused = true, stopsRec = true) } }
    /** Record a route, not recording: the row that runs this week's session with a recording. */
    val recordIdle: UiState by lazy { MeasureSamples.lab(plan = MeasureSamples.plan3) }

    private fun bench(st: UiState, f: (BenchRun) -> BenchRun): UiState = st.copy(lab = st.lab.copy(run = f(st.lab.run as BenchRun)))
    /** Sit-to-stands counting in a pocket. */
    val benchPocketCount: UiState get() = QS.benchSitStand
    /** Pull-ups in the check, counted in a pocket. */
    val benchPocketCheck: UiState by lazy { bench(QS.benchCheck) { it.copy(bench = Bench.PULLUPS, counted = 31, value = 31) } }
    /** Pull-ups counted in a pocket, the check never answered: nothing kept. */
    val benchLeftAlone: UiState by lazy {
        bench(QS.benchLeftOut) { it.copy(counted = 37, value = 37, discarded = true, unchecked = true, leftAlone = true) }
    }
}

class R60_R7LShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val walkrun = listOf("test:walkrun")
    private val bench = listOf("test:bench")

    @Test fun walkRunLive() = paparazzi.redShot("walkRunLive", R7LShots.walkLive, tab = 0, stack = walkrun)
    @Test fun walkRunPaused() = paparazzi.redShot("walkRunPaused", R7LShots.walkPaused, tab = 0, stack = walkrun)
    @Test fun walkRunRecordRow() = paparazzi.redShot("walkRunRecordRow", R7LShots.recordIdle, tab = 2, stack = listOf("record"))
    @Test fun benchPocketCount() = paparazzi.redShot("benchPocketCount", R7LShots.benchPocketCount, tab = 0, stack = bench)
    @Test fun benchPocketCheck() = paparazzi.redShot("benchPocketCheck", R7LShots.benchPocketCheck, tab = 0, stack = bench)
    @Test fun benchLeftAlone() = paparazzi.redShot("benchLeftAlone", R7LShots.benchLeftAlone, tab = 0, stack = bench)
}

/** The same pages' drawn words (paparazzi.shownOf; the dumps land in %TEMP%/airlive-r4-pages). */
class R60_R7LPagesTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private fun has(got: List<String>, w: String) = assertTrue("$w in $got", got.any { it.equals(w, ignoreCase = true) })

    @Test fun walkRunLiveSaysTheScreenCanGoOffAndTheRecordingStopsWithIt() {
        val got = paparazzi.shownOf("r7L_walkRunLive", R7LShots.walkLive, 0, listOf("test:walkrun"))
        has(got, "Turn the screen off: it goes on.")
        has(got, "The recording started with the session and stops with it.")
    }

    @Test fun walkRunPausedSaysTheClockWaits() {
        val got = paparazzi.shownOf("r7L_walkRunPaused", R7LShots.walkPaused, 0, listOf("test:walkrun"))
        has(got, "Paused: the clock waits for you.")
        has(got, "Resume when you go on. After 15 minutes paused, the session ends as a stop.")
    }

    @Test fun theRecordRowSaysTheSessionStopsItsRecording() {
        val got = paparazzi.shownOf("r7L_recordRow", R7LShots.recordIdle, 2, listOf("record"))
        assertTrue(got.toString(), got.any { it.endsWith(" · starts the recording and stops it with the session", ignoreCase = true) })
    }

    @Test fun aPocketBenchSaysTheScreenCanGoOffAndTheCheckWaits5Minutes() {
        has(paparazzi.shownOf("r7L_benchCount", R7LShots.benchPocketCount, 0, listOf("test:bench")), "Turn the screen off: it goes on.")
        has(paparazzi.shownOf("r7L_benchCheck", R7LShots.benchPocketCheck, 0, listOf("test:bench")), "Check it within 5 minutes: a count left unchecked is not kept.")
    }

    @Test fun aBenchLeftAloneSaysNothingWasKept() {
        val got = paparazzi.shownOf("r7L_benchLeftAlone", R7LShots.benchLeftAlone, 0, listOf("test:bench"))
        has(got, "Left alone: nothing kept.")
        has(got, "A count from your pocket is kept only after you check it, so an unchecked count never becomes your best.")
    }
}
