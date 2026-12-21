package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.11 fork R at 200 % text: the blood pressure card and screen, typing a reading, the blood tests screen, the doctor sheet. */
class ClearRecordsBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun bpCardBigText() = paparazzi.afterAlone(RecordsSamples.ui(), "Heart", only = false) { BloodPressureCard(it) }
    @Test fun bpScreenBigText() = paparazzi.clearShot("light", false, RecordsSamples.ui(), tab = 1, stack = listOf(X411.ROUTE + "records/bp"))
    @Test fun bpTypeReadingBigText() = paparazzi.clearShot("light", false, RecordsSamples.ui(), tab = 1, stack = listOf(X411.ROUTE + "records/bp", X411.ROUTE + "records/bp/add"))
    @Test fun labsScreenBigText() = paparazzi.clearShot("light", false, RecordsSamples.ui(), tab = 4, stack = listOf(X411.ROUTE + "records/labs"))
    @Test fun sheetScreenBigText() = paparazzi.clearShot("light", false, RecordsSamples.ui(), tab = 4, stack = listOf(X411.ROUTE + "records/sheet"))
}
