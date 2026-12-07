package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/** 3.0: each new page whole, top to bottom (a tall screen), with [Sample3]'s made-up run. */
class Air3ShotsTest {
    @get:Rule
    val paparazzi = Paparazzi(deviceConfig = DeviceConfig.PIXEL_5.copy(screenHeight = 6200), useDeviceResolution = true)

    private val noop = object : Actions {
        override fun scan() {}
        override fun connect(f: Found) {}
        override fun disconnect() {}
        override fun toggleRecord() {}
        override fun share() {}
        override fun openMap() {}
        override fun allowHistory() {}
        override fun refreshHistory() {}
    }

    private fun shot(page: Int, s: UiState, t: Float = 3.4f) = paparazzi.snapshot {
        CompositionLocalProvider(
            LocalFxTime provides t, LocalTilt provides remember { mutableStateOf(Offset(5f, -4f)) },
            LocalGravity provides remember { mutableFloatStateOf(0.3f) }, LocalMotion provides remember { Sample3.motion(t) },
        ) { AirApp(s, noop, page) }
    }

    @Test fun liveWhole() = shot(0, Sample3.ui)
    @Test fun liveAskZones() = shot(0, Sample3.askZones)
    @Test fun liveRecovering() = shot(0, Sample3.recovering)
    @Test fun moveWhole() = shot(1, Sample3.ui)
    @Test fun mapWhole() = shot(2, Sample3.ui)
    @Test fun dayWhole() = shot(3, Sample3.ui, 2.2f)
    @Test fun trendsWhole() = shot(5, Sample3.ui)
}
