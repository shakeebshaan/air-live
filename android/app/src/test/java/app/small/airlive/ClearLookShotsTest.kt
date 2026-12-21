package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Rule
import org.junit.Test

/*
 * 4.13 fork E renders: Settings > Appearance with the language and sunlight settings (Off, Automatic with a made-up light
 * reading, a phone with no light sensor), the full screen, Today / Trends / Settings in sunlight mode, and Today, Settings and
 * a detail screen in Hindi, Telugu and Urdu (light only for the languages; sunlight is one palette). Made-up values only.
 */
internal object LookSamples {
    fun ui(vararg p: Pair<String, String>, look: LookUi = LookUi(ready = true, hasSensor = true), st: UiState = CS.ui): UiState =
        st.copy(out = st.out.copy(prefs = st.out.prefs + p.toMap(), look = look))

    /** Automatic at 20,000 lux, switched on. */
    val auto: UiState get() = ui(Sunlight.MODE to "auto", Sunlight.LUX to "20000", look = LookUi(ready = true, hasSensor = true, autoOn = true))
    /** Automatic at the default 10,000 lux, off. */
    val autoOff: UiState get() = ui(Sunlight.MODE to "auto", look = LookUi(ready = true, hasSensor = true, autoOn = false))
    val noSensor: UiState get() = ui(look = LookUi(ready = true, hasSensor = false))
    val sunOn: UiState get() = ui(Sunlight.MODE to "on")
    fun lang(l: AppLang): UiState = ui(Lang.PREF to l.code)
}

/** A screen as the app draws it with [lang]'s words and, with [sun], the sunlight palette (MainActivity's own rule). */
internal fun Paparazzi.lookShot(
    name: String, st: UiState, tab: Int = 0, stack: List<String> = emptyList(), lang: AppLang = AppLang.EN, dark: Boolean = false,
) = snapshot(name) {
    val sun = Sunlight.on(st.out)
    val d = dark && !sun
    AirTheme(d, sun = sun) {
        CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
            LocalDark provides d, LocalWords provides Lang.words(lang)) {
            ClearApp(st, noop40, tab, stack)
        }
    }
}

internal fun Paparazzi.lookBoth(st: UiState, tab: Int = 0, stack: List<String> = emptyList(), lang: AppLang = AppLang.EN) {
    lookShot("light", st, tab, stack, lang)
    lookShot("dark", st, tab, stack, lang, dark = true)
}

class ClearLookShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun noReading() { LookLive.lux = null }

    // V11 + V12 in Settings > Appearance (English)
    @Test fun settingsAppearance() = paparazzi.lookBoth(LookSamples.ui(), stack = listOf("settings"))
    @Test fun settingsAutomatic() { LookLive.lux = 23_400f; paparazzi.lookBoth(LookSamples.autoOff, stack = listOf("settings")) }
    @Test fun settingsNoLightSensor() = paparazzi.lookBoth(LookSamples.noSensor, stack = listOf("settings"))
    @Test fun lookScreen() { LookLive.lux = 8_100f; paparazzi.lookBoth(LookSamples.autoOff, stack = listOf("settings", X413.ROUTE + "look")) }

    // V12 sunlight mode (one palette: light, dark theme and skins give way)
    @Test fun todaySunlight() = paparazzi.lookShot("sun", LookSamples.sunOn, dark = true)
    @Test fun trendsSunlight() = paparazzi.lookShot("sun", LookSamples.sunOn, tab = 4)
    @Test fun settingsSunlightAutomatic() { LookLive.lux = 31_200f; paparazzi.lookShot("sun", LookSamples.auto, stack = listOf("settings")) }

    // V11 each language: Today, Settings, a detail screen
    @Test fun todayHindi() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), lang = AppLang.HI)
    @Test fun settingsHindi() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), stack = listOf("settings"), lang = AppLang.HI)
    @Test fun detailHindi() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), tab = 1, stack = listOf("readiness"), lang = AppLang.HI)
    @Test fun todayTelugu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.TE), lang = AppLang.TE)
    @Test fun settingsTelugu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.TE), stack = listOf("settings"), lang = AppLang.TE)
    @Test fun detailTelugu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.TE), tab = 1, stack = listOf("readiness"), lang = AppLang.TE)
    @Test fun todayUrdu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.UR), lang = AppLang.UR)
    @Test fun settingsUrdu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.UR), stack = listOf("settings"), lang = AppLang.UR)
    @Test fun detailUrdu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.UR), tab = 1, stack = listOf("readiness"), lang = AppLang.UR)
    @Test fun lookScreenUrdu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.UR), stack = listOf("settings", X413.ROUTE + "look"), lang = AppLang.UR)
    // critic round 1 (P-7 V11 batch 1): the other four tabs in Hindi, the Heart tab in Telugu and Urdu
    @Test fun heartHindi() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), tab = 1, lang = AppLang.HI)
    @Test fun activityHindi() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), tab = 2, lang = AppLang.HI)
    @Test fun sleepHindi() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), tab = 3, lang = AppLang.HI)
    @Test fun trendsHindi() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), tab = 4, lang = AppLang.HI)
    @Test fun heartTelugu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.TE), tab = 1, lang = AppLang.TE)
    @Test fun heartUrdu() = paparazzi.lookShot("light", LookSamples.lang(AppLang.UR), tab = 1, lang = AppLang.UR)
}
