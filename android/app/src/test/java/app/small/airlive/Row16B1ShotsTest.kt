package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/**
 * Air Live 5.2 row 16, fork B1: Show > Beating heart with packets stopped (C-49 (b): a still heart, "no reading for 8 s")
 * and with zones from a threshold heart rate (C-25: the Colour row names that source). The particle heart itself (P-19)
 * is in ClearShowBeatShotsTest's three renders, re-recorded on purpose.
 */
class Row16B1ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun beatingHeartPacketsStopped() = paparazzi.beat16(2.4f, CS.ui.copy(bpm = 64, rrMs = 938, hrStaleS = 8))
    @Test fun beatingHeartThresholdZones() = paparazzi.beat16(2.25f, CS.ui.copy(bpm = 158, rrMs = 380, threshold = 165))
}

/** Show > Beating heart light then dark, its still frame drawn at [t] seconds of the made-up beats. */
private fun Paparazzi.beat16(t: Float, st: UiState) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalShowT provides t,
            ) { ClearApp(st, noop40, 0, listOf("show:heart"), null, null) }
        }
    }
}
