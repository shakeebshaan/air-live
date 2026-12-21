package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/** 4.2 Show, fork A renders: G1, G5, G17, G19, G21 light and dark, with data and without, made-up sensors. */
private object FX {
    /** The made-up sample with the band live in zone 3 or 4. */
    val live: UiState = CS.ui.copy(connected = true, bpm = 148, hrStaleS = 0)
    val calm: UiState = CS.ui.copy(connected = true, bpm = 76, hrStaleS = 0)
    val noBand: UiState = CS.ui.copy(connected = false, bpm = null)
}

/** A Show screen light then dark, with made-up sensor readings and the still frame at [t] seconds. */
private fun Paparazzi.fx(st: UiState, id: String, sample: FxSample? = FxSample(), t: Float = 2.4f) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalFxSample provides sample, LocalShowT provides t,
            ) { ClearApp(st, noop40, 0, listOf("show:$id"), null, null) }
        }
    }
}

class ClearShowFxShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // G1
    @Test fun livingBackground() = paparazzi.fx(FX.live, "living")
    @Test fun livingBackgroundCalm() = paparazzi.fx(FX.calm, "living", t = 7.1f)
    @Test fun livingBackgroundNoBand() = paparazzi.fx(FX.noBand, "living")

    // G5
    @Test fun sparks() = paparazzi.fx(FX.live, "sparks")
    @Test fun sparksPhoneOnItsSide() = paparazzi.fx(FX.calm, "sparks", FxSample(gx = -9.81f, gy = 0f))
    @Test fun sparksNoBand() = paparazzi.fx(FX.noBand, "sparks")

    // G17
    @Test fun musicSoundOff() = paparazzi.fx(FX.live, "music")
    @Test fun musicReady() = paparazzi.fx(FX.live.copy(settings = FX.live.settings.copy(showSound = true), spm = 118), "music", t = 3.9f)
    @Test fun musicNoBand() = paparazzi.fx(FX.noBand, "music")

    // G19
    @Test fun depthCards() = paparazzi.fx(FX.live, "depth")
    @Test fun depthCardsTiltedOtherWay() = paparazzi.fx(FX.calm, "depth", FxSample(pitch = -14f, roll = 18f))
    @Test fun depthCardsNothingYet() = paparazzi.fx(UiState(setup = CS.ui.setup), "depth")

    // G21
    @Test fun cameraBeforeStart() = paparazzi.fx(FX.live, "camera")
    @Test fun cameraOn() = paparazzi.fx(FX.live, "camera", FxSample(camera = true))
    @Test fun cameraOnNoBand() = paparazzi.fx(FX.noBand, "camera", FxSample(camera = true))
}

/** Large text (2x): the screens with the most words on the stage. */
class ClearShowFxBigTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun livingBackgroundBigText() = paparazzi.fx(FX.live, "living")
    @Test fun depthCardsBigText() = paparazzi.fx(FX.live, "depth")
    @Test fun cameraOnBigText() = paparazzi.fx(FX.live, "camera", FxSample(camera = true))
}
