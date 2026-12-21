package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.2 Show hub renders: the Show home, the new Settings sections, G20 skins, G15 sky tints and rain, G23's play button
 * under a chart and under the heart graph. Made-up data only (ClearSample.kt).
 */

/** A render through the skin and sky the state asks for (clearShot draws Clear only). */
internal fun Paparazzi.lookShot(name: String, dark: Boolean, st: UiState, tab: Int = 0, stack: List<String> = emptyList(), sky: SkyPhase? = null) = snapshot(name) {
    AirTheme(dark, st.settings.skin, sky) {
        CompositionLocalProvider(
            LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
            LocalDark provides (dark || st.settings.skin == Skin.BLACK), LocalSky provides sky,
        ) { ClearApp(st, noop40, tab, stack) }
    }
}

internal object ShowSamples {
    val allOn = CS.ui.settings.copy(showMotion = true, showSound = true, moments = true)
    val newSettings = CS.ui.settings.copy(
        appearance = Appearance.SKY, skin = Skin.NEON, rolling = true, buzzLang = true, feelChart = true, hearChart = true,
    )
    fun skin(k: Skin) = CS.ui.copy(settings = CS.ui.settings.copy(skin = k))
    /** Sky with rain falling in the last weather reading, 10 minutes before the sample's now. */
    val raining: UiState = CS.ui.copy(
        settings = CS.ui.settings.copy(appearance = Appearance.SKY),
        trail = CS.ui.trail.copy(wxOn = true, wx = Wx(Sample.now.toEpochMilli() - 600_000L, 14.0, 92.0, 0.0, 30.0, 16.0, rain = 2.8)),
    )
    val hear = CS.ui.copy(settings = CS.ui.settings.copy(hearChart = true, feelChart = true))
}

class ClearShowShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @Test fun showHome() = paparazzi.both(stack = listOf("settings", "show"))
    @Test fun showHomeAllOn() = paparazzi.both(CS.ui.copy(settings = ShowSamples.allOn), stack = listOf("settings", "show"))
    @Test fun settingsNew() = paparazzi.both(CS.ui.copy(settings = ShowSamples.newSettings), stack = listOf("settings"))
    @Test fun settingsBlackSaver() {
        val st = CS.ui.copy(settings = CS.ui.settings.copy(skin = Skin.BLACK, haptics = true, buzzLang = true))
        paparazzi.lookShot("dark", true, st, stack = listOf("settings"))
    }
    /** G23: the play button under a history chart, and the TalkBack action. */
    @Test fun hearUnderChart() = paparazzi.both(CS.hist("rest").copy(settings = ShowSamples.hear.settings), stack = listOf("number:rest"))
    /** G23: the play button under the all-day heart graph. */
    @Test fun hearUnderHeartGraph() = paparazzi.both(ShowSamples.hear, stack = listOf("live"))
}

class ClearShowLookShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun neon() { paparazzi.lookShot("light", false, ShowSamples.skin(Skin.NEON)); paparazzi.lookShot("dark", true, ShowSamples.skin(Skin.NEON)) }
    @Test fun blood() { paparazzi.lookShot("light", false, ShowSamples.skin(Skin.BLOOD)); paparazzi.lookShot("dark", true, ShowSamples.skin(Skin.BLOOD)) }
    @Test fun ice() { paparazzi.lookShot("light", false, ShowSamples.skin(Skin.ICE)); paparazzi.lookShot("dark", true, ShowSamples.skin(Skin.ICE)) }
    @Test fun blackSaver() = paparazzi.lookShot("dark", true, ShowSamples.skin(Skin.BLACK))
    /** A chart in a skin (the zones and the usual band stay CLEAR's). */
    @Test fun neonChart() = paparazzi.lookShot("dark", true, CS.hist("rest").copy(settings = CS.ui.settings.copy(skin = Skin.NEON)), stack = listOf("number:rest"))
    @Test fun bloodHeart() = paparazzi.lookShot("light", false, ShowSamples.skin(Skin.BLOOD), tab = 1)
    /** G15: sunrise warms the light ground, sunset the dark one; rain over the tab's head while it rains outside. */
    @Test fun skyDawnRain() = paparazzi.lookShot("light", false, ShowSamples.raining, sky = SkyPhase.DAWN)
    @Test fun skyDuskRain() = paparazzi.lookShot("dark", true, ShowSamples.raining, sky = SkyPhase.DUSK)
}

class ClearShowLargeTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun showHome() = paparazzi.both(CS.ui.copy(settings = ShowSamples.allOn), stack = listOf("settings", "show"))
    @Test fun settingsNew() = paparazzi.both(CS.ui.copy(settings = ShowSamples.newSettings), stack = listOf("settings"))
}
