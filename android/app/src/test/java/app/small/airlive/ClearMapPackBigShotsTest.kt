package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.10 fork M at 200 % text: the offline map screen with a pack ready, the region list with a region picked, the row. */
class ClearMapPackBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    private val screen = listOf(X410.ROUTE + "mappack")

    @Test fun packReadyBigText() = paparazzi.clearShot("light", false, PackSamples.ready, tab = 2, stack = screen)
    @Test fun regionListBigText() = paparazzi.clearShot("light", false, PackSamples.browsing, tab = 2, stack = screen)
    @Test fun offlineMapRowBigText() = paparazzi.afterAlone(PackSamples.downloading, "Record a route", only = false) { MapPackRow(it) }
}
