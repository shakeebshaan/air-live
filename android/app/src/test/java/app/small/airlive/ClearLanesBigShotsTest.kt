package app.small.airlive

import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import org.junit.Rule
import org.junit.Test

/** 4.13 fork A at 200 % text: the screen, the readout at a touched minute, Go to a day's section and Today's heart row. */
class ClearLanesBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun fullDayBigText() = paparazzi.clearShot("light", false, LaneSamples.state(LaneSamples.full), tab = 1, stack = listOf(X413.ROUTE + "lanes"))
    @Test fun touchedMinuteBigText() = paparazzi.clearShot("light", false, LaneSamples.state(LaneSamples.full), tab = 1, stack = listOf(X413.ROUTE + "lanes/${LaneSamples.today}/10:20"))
    // the readout under the chart (below the tall frame's end on the screen above): 10:20 and the whole day
    @Test fun readoutBigText() = paparazzi.lanesAlone(LaneSamples.state(LaneSamples.full), "One day, every lane", only = false) {
        LaneReadout(LaneSamples.full, remember { mutableStateOf<Int?>(10 * 60 + 20) })
        LaneReadout(LaneSamples.full, remember { mutableStateOf<Int?>(null) })
    }
    @Test fun goToADayBigText() = paparazzi.lanesAlone(LaneSamples.pastState(), "Go to a day", only = false) { EveryLaneDaySection(it) }
}
