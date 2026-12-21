package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.13 fork B at 200 % text: the Trends cards, a view of three numbers, New view with picks, the formula editor with an error, an own number's screen and Your numbers. */
class ClearViewsBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    private fun screen(id: String) = listOf(X413.ROUTE + "views" + id)

    @Test fun cardsBigText() = paparazzi.vwAlone(VwSamples.state(), "Trends", only = false) { VwCards(it) }
    @Test fun viewThreeBigText() = paparazzi.clearShot("light", false, VwSamples.state(), tab = 4, stack = screen("/v/2"))
    @Test fun newViewBigText() = paparazzi.vwScreen(VwSamples.state(), only = false) { ViewEditScreen(it, null, listOf("rest", "hrv", "own:3")) }
    @Test fun formulaErrorBigText() = paparazzi.vwScreen(VwSamples.state(), only = false) { OwnEditScreen(it, null, OwnNum(0, "", "steps / sleeep", "", null)) }
    @Test fun ownScreenBigText() = paparazzi.clearShot("light", false, VwSamples.state(), tab = 4, stack = screen("/own/3"))
    @Test fun sectionBigText() = paparazzi.vwAlone(VwSamples.state(), "Numbers", only = false) { OwnNumbersSection(it) }
}
