package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14b fork D at 200 % text: the patterns card and screens (the week by hour map as its list) and the zone capture map. */
class ClearPatternsBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun trendsCardBigText() = paparazzi.afterAlone(PatShots.ui, "Trends", only = false) { PatternsTrendsCard(it) }
    @Test fun patternsScreenBigText() = paparazzi.clearShot("light", false, PatShots.ui, 4, PatShots.route("pattern"))
    @Test fun weekByHourListBigText() = paparazzi.clearShot("dark", true, PatShots.ui, 4, PatShots.route("pattern/hours"))
    @Test fun bestDayRecipeBigText() = paparazzi.clearShot("light", false, PatShots.ui, 4, PatShots.route("pattern/best"))
    @Test fun slumpFinderBigText() = paparazzi.clearShot("dark", true, PatShots.ui, 4, PatShots.route("pattern/slumps"))
    @Test fun seasonsBigText() = paparazzi.clearShot("light", false, PatShots.ui, 4, PatShots.route("pattern/seasons"))
    @Test fun zoneCaptureMapBigText() = paparazzi.clearShot("dark", true, CapShots.ui, 2, CapShots.screen)
}
