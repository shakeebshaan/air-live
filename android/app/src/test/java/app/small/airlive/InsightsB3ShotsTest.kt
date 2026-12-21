package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row B3 (Insights) renders, CLEAR light, CLEAR dark and REDLINE: What helps your sleep with the phone's day among the
 * links (screen time, daylight before noon, a hot day) and tagged nights left out; the Sleep tab's card / row with that top
 * link; Training load with tagged days left out of the usual week; Any two numbers with today's dot ringed, and with the
 * newest pair ringed and why today has no dot. Made-up values only.
 */
private object B3 {
    private val ins: Ins = CS.ui.ins!!

    private val links = listOf(
        Link("under 3h 10m of screen time", "deep sleep", 82.0, 67.0, 21, 22, "min", 0.0008),
        Link("daylight before noon", "HRV next morning", 47.0, 41.0, 12, 19, "ms", 0.004),
        Link("a day over 31 °C", "deep sleep", 63.0, 76.0, 15, 26, "min", 0.003),
        Link("a workout day", "deep sleep", 84.0, 66.0, 14, 31, "min", 0.0004),
    )
    val helps: UiState = CS.ui.copy(ins = ins.copy(helps = Helps(links, 43, 30, tagged = 4)))

    private val baseLoad = ins.load ?: Load(listOf(820, 760, 900, 640, 1180), 1180, 0, null, "STEADY", 35)
    /** The usual week without 5 tagged (sick, low-load) days: a little above the older bars. */
    private val usual = (baseLoad.weeks.dropLast(1).average() * 1.1).toInt().coerceAtLeast(1)
    /**
     * No workouts listed, so Training load is on the first screen. Round 6 P-107 (5): with no band workout there is no
     * recovery time after one either (was "Fills in when your band records a workout" above "After Evening run").
     */
    val load: UiState = CS.ui.copy(
        ins = ins.copy(workouts = null, recover = null, load = baseLoad.copy(chronic = usual, ratio = baseLoad.acute.toDouble() / usual, label = (baseLoad.acute.toDouble() / usual).let { r -> if (r > 1.3) "BUILDING FAST" else if (r < 0.8) "SLIPPING" else "STEADY" }, tagged = 5)),
        history = CS.ui.history?.copy(workouts = emptyList()),
    )

    /** V2: resting heart rate and HRV, both known this morning: today's dot is ringed. */
    val twoToday: UiState = ReadSamples.state(prefs = mapOf("v2.x" to "rest", "v2.y" to "hrv"))
    /** V2: steps as the second number: today's are not complete, so the newest pair is ringed and the line says why. */
    val twoNotToday: UiState = ReadSamples.state(prefs = mapOf("v2.x" to "rest", "v2.y" to "steps"))
}

/** A whole screen: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.b3App(st: UiState, tab: Int, stack: List<String>) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides dark) {
                ClearApp(st, noop40, tab, stack, null, null)
            }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)), LocalDark provides true) {
                    ClearApp(st, noop40, tab, stack, null, null)
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class InsightsB3ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // F10 + W2: the phone's day among the links, tagged nights left out
    @Test fun whatHelpsPhoneDay() = paparazzi.b3App(B3.helps, 3, listOf("helps"))
    @Test fun sleepTabTopLink() = paparazzi.b3App(B3.helps, 3, emptyList())

    // W2: the training load's usual week without the tagged days
    @Test fun trainingLoadTagged() = paparazzi.b3App(B3.load, 2, listOf("workouts"))

    // V2: today's dot
    @Test fun twoNumbersToday() = paparazzi.b3App(B3.twoToday, 4, listOf(X47.ROUTE + "read/two"))
    @Test fun twoNumbersNotToday() = paparazzi.b3App(B3.twoNotToday, 4, listOf(X47.ROUTE + "read/two"))
}
