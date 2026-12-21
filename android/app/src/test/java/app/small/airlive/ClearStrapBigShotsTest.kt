package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.11 fork S at 200 % text: the strap's screen linked and comparing, O7 running and its result. */
class ClearStrapBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun strapLinkedBigText() = paparazzi.both(StrapSamples.screenLinked, tab = 4, stack = listOf("settings-data", X411.ROUTE + "strap"))
    @Test fun paceRunningBigText() = paparazzi.both(StrapSamples.running, tab = 1, stack = listOf("tests", "test:pace"))
    @Test fun paceResultBigText() = paparazzi.both(StrapSamples.done, tab = 1, stack = listOf("tests", "test:pace"))
}
