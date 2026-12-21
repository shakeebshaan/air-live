package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.10 fork P at 200 % text: the air pressure section and screen, phone held low, loud listening, lift or stairs. */
class ClearGaugesBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun pressureBigText() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Your heart in your day", only = false) { PressureSection(it) }
    @Test fun pressureScreenBigText() = paparazzi.clearShot("light", false, GaugesSamples.gauges(), 1, listOf(X410.ROUTE + "gauges/pressure"))
    @Test fun phoneLowBigText() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Phone sensors", only = false) { PhoneLowSection(it) }
    @Test fun loudRowsBigText() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Your heart in your day", only = false) { Section("Calls and headphones") { LoudListeningRows(it) } }
    @Test fun liftStairsBigText() = paparazzi.gaugesAlone(GaugesSamples.gauges(), "Steps", only = false) { LiftStairsSection(it) }
}
