package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.11 fork T at 200 % text: the morning check's result, the downshift running, the check-up day and its comparison. */
class ClearChecksBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun morningResultBigText() = paparazzi.both(ChecksSamples.morningDone, tab = 1, stack = listOf("tests", "test:morning"))
    @Test fun downshiftRunningBigText() = paparazzi.both(ChecksSamples.downLive, tab = 1, stack = listOf("tests", "test:downshift"))
    @Test fun checkupTodayBigText() = paparazzi.both(ChecksSamples.checkupToday, tab = 1, stack = listOf("tests", "test:checkup"))
    @Test fun checkupCompareBigText() = paparazzi.both(ChecksSamples.compare, tab = 1, stack = listOf("tests", "test:checkup", X411.ROUTE + "checks/compare"))
}
