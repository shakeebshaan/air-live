package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14 fork D at 200 % text: the Doors section, the read-only door, the buzz inbox, the charge screen and the Band sheet row. */
class ClearDoorsBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun sectionBigText() = paparazzi.afterAlone(DoorSamples.on, "Outside the app") { DoorsSection(it) }
    @Test fun readDoorBigText() = paparazzi.both(DoorSamples.on, stack = DoorSamples.doors)
    @Test fun autoBigText() = paparazzi.both(DoorSamples.on, stack = DoorSamples.auto)
    @Test fun buzzDoorBigText() = paparazzi.both(DoorSamples.on, stack = DoorSamples.buzz)
    @Test fun chargeScreenBigText() = paparazzi.both(ChargeSamples.ui(ChargeSamples.full, ChargeKeys.REMIND to "1"), stack = ChargeSamples.screen)
    @Test fun bandSheetBigText() = paparazzi.both(ChargeSamples.ui(ChargeSamples.full), sheet = "band")
}
