package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.9 fork N at 200 % text: sleep cycles and wake-ups, the night's heart sections, night oxygen, the 30-night screen. */
class ClearCyclesBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun cyclesBigText() = paparazzi.afterAlone(CycSamples.st(CycSamples.full), "Last night", only = false) { CyclesStageSections(it) }
    @Test fun nightHeartBigText() = paparazzi.afterAlone(CycSamples.st(CycSamples.full), "Last night", only = false) { CyclesHeartSections(it) }
    @Test fun nightOxygenBigText() = paparazzi.afterAlone(CycSamples.st(CycSamples.full), "Last night", only = false) { NightOxygenSection(it) }
    @Test fun eachNightBigText() = paparazzi.clearShot("light", false, CycSamples.st(CycSamples.full), tab = 3, stack = listOf("night", X49.ROUTE + "cycles/nights"))
}
