package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14b fork B at 200 % text: the Games card, the Games place, raids, a running quest, bingo as lists and the daily target. */
class ClearDayGamesBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    private val gr = X414b.ROUTE
    private val d = DayGamesShots

    @Test fun todayCardBigText() = paparazzi.afterAlone(d.ui(), "Today", only = false) { GamesTodayCard(it) }
    @Test fun gamesPlaceBigText() = paparazzi.clearShot("dark", true, d.ui(), 0, listOf(gr + "games"))
    @Test fun raidsBigText() = paparazzi.clearShot("light", false, d.ui(), 0, listOf(gr + "raid"))
    @Test fun questRunningBigText() = paparazzi.clearShot("light", false, d.ui(bpm = 124), 0, listOf(gr + "quest"))
    @Test fun bingoBigText() = paparazzi.clearShot("dark", true, d.ui(), 0, listOf(gr + "bingo"))
    @Test fun targetBigText() = paparazzi.clearShot("light", false, d.ui(), 0, listOf(gr + "boss"))
}
