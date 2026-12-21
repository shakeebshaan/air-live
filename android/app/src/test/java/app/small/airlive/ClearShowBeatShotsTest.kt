package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/**
 * Critic round 1, P-6 (G2): Show > Beating heart on made-up data. Still frames drawn at a fixed moment of the made-up
 * beats: a resting rate, a hard effort (the zone's colour, a bigger squeeze share) and no band (a still heart).
 */
class ClearShowBeatShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun beatingHeartRest() = paparazzi.beatAt(2.4f, CS.ui.copy(bpm = 64, rrMs = 938))
    @Test fun beatingHeartHard() = paparazzi.beatAt(2.25f, CS.ui.copy(bpm = 158, rrMs = 380))
    @Test fun beatingHeartNoBand() = paparazzi.beatAt(2.4f, CS.ui.copy(connected = false, bpm = null, rrMs = null))
}

/** Show > Beating heart light then dark, its still frame drawn at [t] seconds of the made-up beats. */
private fun Paparazzi.beatAt(t: Float, st: UiState) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalShowT provides t,
            ) { ClearApp(st, noop40, 0, listOf("show:heart"), null, null) }
        }
    }
}
