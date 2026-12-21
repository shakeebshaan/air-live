package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.11 fork E at 200 % text: the threshold result, stand-ups through the day, the best-effort screen, the session picker and the zones choice. */
class ClearEffortBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun thresholdResultBigText() = paparazzi.clearShot("light", false, ES.thResult, 1, listOf("tests", "test:threshold"))
    @Test fun standOnBigText() = paparazzi.clearShot("dark", true, ES.standOn, 1, listOf("tests", "test:standday"))
    @Test fun bestScreenBigText() = paparazzi.clearShot("light", false, ES.bestOn, 1, listOf(X411.ROUTE + "effort/best"))
    @Test fun addOnGoToADayBigText() = paparazzi.afterAlone(ES.addDay, "Go to a day", only = false) { AddSessionSection(it) }
    @Test fun zonesFromTheTestBigText() = paparazzi.afterAlone(ES.zonesTest, "Your body and goals", only = true) { androidx.compose.foundation.layout.Column { ThresholdZonesRow(it) } }
}
