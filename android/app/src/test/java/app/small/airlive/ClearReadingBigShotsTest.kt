package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.7 fork R at 200 % text: the four Trends cards, the four screens, Mark a change and the bedtime rule. */
class ClearReadingBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    private fun screen(id: String) = listOf(X47.ROUTE + "read/" + id)

    @Test fun cardsBigText() = paparazzi.readAlone(ReadSamples.state(), "Trends", only = false) { ReadCards(it) }
    @Test fun beforeBigText() = paparazzi.clearShot("light", false, ReadSamples.state(), tab = 4, stack = screen("before"))
    @Test fun sweetBigText() = paparazzi.clearShot("light", false, ReadSamples.state(prefs = ReadSamples.bedDeep), tab = 4, stack = screen("sweet"))
    @Test fun findBigText() = paparazzi.clearShot("light", false, ReadSamples.state(), tab = 4, stack = screen("find"))
    @Test fun twoBigText() = paparazzi.clearShot("light", false, ReadSamples.state(), tab = 4, stack = screen("two"))
    @Test fun markChangeBigText() = paparazzi.readAlone(ReadSamples.state(viewDay = ReadSamples.mattress), "Go to a day", only = false) { MarkChangeSection(it) }
    @Test fun bedtimeBigText() = paparazzi.readAlone(ReadSamples.state(), "What helps your sleep", only = false) { BedtimeSweetSpot(it) }
}
