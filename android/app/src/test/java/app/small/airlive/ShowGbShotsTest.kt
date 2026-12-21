package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 G-b renders: G1's aurora (AGSL, the stage drawn by the shader as on an Android 13+ phone) and G3's glowing figure
 * in REDLINE, plus the aurora at the top zone in CLEAR light and dark (ClearShowFxShotsTest and ClearShowVizShotsTest hold
 * the CLEAR zone 3, calm, no-band and resting frames; ClearPackShotsTest the bands kept for Android 12, Lite and battery
 * saver). Made-up data, the pinned clock, the still frame at [t] seconds.
 */
private object GB {
    val zone3: UiState = CS.ui.copy(connected = true, bpm = 148, hrStaleS = 0)
    val zone5: UiState = CS.ui.copy(connected = true, bpm = 186, hrStaleS = 0)
    val calm: UiState = CS.ui.copy(connected = true, bpm = 76, hrStaleS = 0)
    val noBand: UiState = CS.ui.copy(connected = false, bpm = null)
}

/** A Show screen in REDLINE (dark only). */
private fun Paparazzi.redline(st: UiState, id: String, t: Float = 2.4f) {
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                    LocalDark provides true, LocalShowT provides t, LocalHeartDays provides SampleHeart.days,
                ) { ClearApp(st, noop40, 0, listOf("show:$id"), null, null) }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

/** A Show screen in CLEAR light then dark. */
private fun Paparazzi.clear(st: UiState, id: String, t: Float = 2.4f) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalShowT provides t,
            ) { ClearApp(st, noop40, 0, listOf("show:$id"), null, null) }
        }
    }
}

class ShowGbShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // G1 aurora
    @Test fun auroraZone3Redline() = paparazzi.redline(GB.zone3, "living")
    @Test fun auroraZone5Redline() = paparazzi.redline(GB.zone5, "living", t = 5.3f)
    @Test fun auroraCalmRedline() = paparazzi.redline(GB.calm, "living", t = 7.1f)
    @Test fun auroraNoBandRedline() = paparazzi.redline(GB.noBand, "living")
    @Test fun auroraZone5() = paparazzi.clear(GB.zone5, "living", t = 5.3f)

    // G3 glowing figure
    @Test fun hologramGlowRedline() = paparazzi.redline(CS.ui, "hologram")
    @Test fun hologramGlowRestingRedline() = paparazzi.redline(CS.ui.copy(connected = false, bpm = null), "hologram")
}
