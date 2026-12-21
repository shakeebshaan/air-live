package app.small.airlive

import org.junit.After
import org.junit.Rule
import org.junit.Test

/** 4.13 fork E at 200 % text: the language and sunlight settings (English and Hindi) and the full screen. */
class ClearLookBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @After fun noReading() { LookLive.lux = null }

    @Test fun settingsBigText() { LookLive.lux = 23_400f; paparazzi.lookBoth(LookSamples.autoOff, stack = listOf("settings")) }
    @Test fun settingsHindiBigText() = paparazzi.lookShot("light", LookSamples.lang(AppLang.HI), stack = listOf("settings"), lang = AppLang.HI)
    @Test fun lookScreenBigText() { LookLive.lux = 8_100f; paparazzi.lookBoth(LookSamples.autoOff, stack = listOf("settings", X413.ROUTE + "look")) }
}
