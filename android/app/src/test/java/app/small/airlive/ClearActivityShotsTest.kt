package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.0 CLEAR, fork B: the Activity tab and its details (the map included: tiles are not loaded in a render, so the
 * route sits on the plain grid). Every state: live, no reading, a permission off, the first days, a past day, and the
 * live moments (a circuit, a recording, an outing). Made-up data only (ClearSample.kt, Sample3/31/32/34).
 */

private object TA {
    val noReading: UiState = CS.ui.copy(connected = false, bpm = null, scanning = false, hrHistory = emptyList())
    /** First start, nothing granted: every card shows its Turn on. */
    val needs: UiState = CS.ui.copy(setup = SetupUi(snap = SetupSamples.fresh, seen = true))
    /** Location (and all the time) off, the rest on. */
    val noLocation: UiState = CS.ui.copy(setup = SetupUi(snap = CS.snap.copy(granted = CS.snap.granted - Perm.LOCATION.runtime.toSet() - Perm.LOCATION_ALWAYS.runtime.toSet()), seen = true))
    /** The first day: linked and live, nothing synced, recorded or worked out yet. */
    val firstDays: UiState = CS.ui.copy(
        history = null, ins = null, burn = BurnUi(), trail = TrailUi(cfg = TrailCfg(on = true), allowed = true, bgAllowed = true),
        track = emptyList(), trackStats = null, sessions = emptyList(), shownSession = null, workoutTracks = emptyMap(),
        marks = emptyList(), spm = null, spmHistory = emptyList(), phoneGap = null,
    )
    /** 9 days back, as that day stood. */
    val pastDay: UiState = CS.hist("steps", viewDay = Sample34.today.minusDays(9))
    /** A circuit in its second exercise, and resting before the third. */
    val circuit: UiState = CS.ui.copy(connected = true, bpm = Sample32.circuit.bpm, hrStaleS = 0, burn = Sample32.circuit.burn)
    val resting: UiState = CS.ui.copy(connected = true, bpm = Sample32.resting.bpm, hrStaleS = 0, burn = Sample32.resting.burn)
    /** Recording a run: 26 minutes in. */
    val recording: UiState = CS.ui.copy(
        recording = true, recordS = Sample3.recording.recordS, track = Sample3.recording.track, trackStats = Sample3.recording.trackStats,
        lat = Sample3.recording.lat, lon = Sample3.recording.lon, fixAgeS = 0, bpm = Sample3.recording.bpm, connected = true,
    )
    /** On an outing with a ghost, the turn-around and the safety ask. */
    val outing: UiState = recording.copy(trail = Sample32.onOuting.trail)
    /** The weight history (the 3-year sample has no weigh-ins, so the 3.2 sample's are laid on its days). */
    val weight: UiState = run {
        val w = CS.ui.burn.ins?.weight?.weighs.orEmpty()
        val first = w.firstOrNull()?.date ?: Sample34.today.minusDays(30)
        val n = java.time.temporal.ChronoUnit.DAYS.between(first, Sample34.today).toInt() + 1
        val v = DoubleArray(n) { Double.NaN }
        w.forEach { x -> java.time.temporal.ChronoUnit.DAYS.between(first, x.date).toInt().takeIf { it in 0 until n }?.let { v[it] = x.kg } }
        val data = SeriesData(Metrics.byKey.getValue("weight"), first, v)
        CS.ui.copy(hist = CS.ui.hist.copy(open = "weight", data = data, weeks = Rollups.of(data, Level.WEEK), months = Rollups.of(data, Level.MONTH)))
    }
    /** Two weigh-ins only: no trend yet. */
    val weightFew: UiState = weight.copy(burn = CS.ui.burn.copy(ins = CS.ui.burn.ins?.copy(weight = CS.ui.burn.ins?.weight?.let { it.copy(weighs = it.weighs.takeLast(2)) })))
}

/** Phone sensors need the motion feed, which ClearApp's caller provides: the same frame as clearShot plus a walking phone. */
private fun Paparazzi.sensors(st: UiState) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalMotion provides Sample3.motion(12f),
            ) {
                ClearApp(st, noop40, 2, listOf("sensors"), null, null)
            }
        }
    }
}

/** The tab root at phone height, in each state. */
class ClearActivityTabShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi()

    @Test fun activity() = paparazzi.both(tab = 2)
    @Test fun activityNoReading() = paparazzi.both(TA.noReading, tab = 2)
    @Test fun activityNeeds() = paparazzi.both(TA.needs, tab = 2)
    @Test fun activityFirstDays() = paparazzi.both(TA.firstDays, tab = 2)
    @Test fun activityPastDay() = paparazzi.both(TA.pastDay, tab = 2)
    @Test fun activityCircuit() = paparazzi.both(TA.circuit, tab = 2)
}

/** The whole tab and every Activity detail, whole (tall). */
class ClearActivityDetailShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    @Test fun activityWhole() = paparazzi.both(tab = 2)
    @Test fun activityWholeNeeds() = paparazzi.both(TA.needs, tab = 2)
    @Test fun activityWholeRecording() = paparazzi.both(TA.recording, tab = 2)
    @Test fun steps() = paparazzi.both(CS.hist("steps"), tab = 2, stack = listOf("steps"))
    @Test fun stepsPastDay() = paparazzi.both(TA.pastDay, tab = 2, stack = listOf("steps"))
    @Test fun stepsNeeds() = paparazzi.both(TA.needs, tab = 2, stack = listOf("steps"))
    @Test fun move() = paparazzi.both(tab = 2, stack = listOf("move"))
    @Test fun moveFirstDays() = paparazzi.both(TA.firstDays, tab = 2, stack = listOf("move"))
    @Test fun circuit() = paparazzi.both(tab = 2, stack = listOf("circuit"))
    @Test fun circuitRun() = paparazzi.both(TA.circuit, tab = 2, stack = listOf("circuit-run"))
    @Test fun circuitRest() = paparazzi.both(TA.resting, tab = 2, stack = listOf("circuit-run"))
    @Test fun circuitRunNone() = paparazzi.both(tab = 2, stack = listOf("circuit-run"))
    @Test fun workouts() = paparazzi.both(tab = 2, stack = listOf("workouts"))
    @Test fun workoutsFirstDays() = paparazzi.both(TA.firstDays, tab = 2, stack = listOf("workouts"))
    @Test fun record() = paparazzi.both(tab = 2, stack = listOf("record"))
    @Test fun recordRecording() = paparazzi.both(TA.recording, tab = 2, stack = listOf("record"))
    @Test fun recordOuting() = paparazzi.both(TA.outing, tab = 2, stack = listOf("record"))
    @Test fun recordNeeds() = paparazzi.both(TA.noLocation, tab = 2, stack = listOf("record"))
    @Test fun recordFirstDays() = paparazzi.both(TA.firstDays, tab = 2, stack = listOf("record"))
    // 5.1: the old PLACES cards live under TRAILS > Places tools (TRAILS itself: TrailsShotsTest)
    @Test fun places() = paparazzi.both(tab = 2, stack = listOf(PLACES_TOOLS_ROUTE))
    @Test fun placesNeeds() = paparazzi.both(TA.noLocation, tab = 2, stack = listOf(PLACES_TOOLS_ROUTE))
    @Test fun placesFirstDays() = paparazzi.both(TA.firstDays, tab = 2, stack = listOf(PLACES_TOOLS_ROUTE))
    @Test fun calories() = paparazzi.both(CS.hist("kcal"), tab = 2, stack = listOf("calories"))
    @Test fun eating() = paparazzi.both(tab = 2, stack = listOf("eating"))
    @Test fun weight() = paparazzi.both(TA.weight, tab = 2, stack = listOf("weight"))
    @Test fun weightFew() = paparazzi.both(TA.weightFew, tab = 2, stack = listOf("weight"))
    @Test fun sensors() = paparazzi.sensors(CS.ui)
    @Test fun sensorsNeeds() = paparazzi.both(TA.needs, tab = 2, stack = listOf("sensors"))
}

/** Large text (font scale 2.0): the tab root whole, and the two screens used mid-workout. */
class ClearActivityBigTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun activity() = paparazzi.both(tab = 2)
    @Test fun circuitRun() = paparazzi.both(TA.circuit, tab = 2, stack = listOf("circuit-run"))
    @Test fun record() = paparazzi.both(TA.recording, tab = 2, stack = listOf("record"))
}

/** The screens longer than the tall frame, whole (light; the tall class above has both themes of their tops). */
class ClearActivityLongShotsTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = clearDevice(tall = true).copy(screenHeight = 12_000), useDeviceResolution = true)

    private fun shot(st: UiState, id: String) = paparazzi.clearShot("light", false, st, 2, listOf(id))

    @Test fun activity() = paparazzi.clearShot("light", false, CS.ui, 2)
    @Test fun steps() = shot(CS.hist("steps"), "steps")
    @Test fun move() = shot(CS.ui, "move")
    @Test fun circuit() = shot(CS.ui, "circuit")
    @Test fun workouts() = shot(CS.ui, "workouts")
    @Test fun record() = shot(CS.ui, "record")
    @Test fun recordOuting() = shot(TA.outing, "record")
    @Test fun places() = shot(CS.ui, PLACES_TOOLS_ROUTE)
    @Test fun calories() = shot(CS.hist("kcal"), "calories")
    @Test fun eating() = shot(CS.ui, "eating")
}
