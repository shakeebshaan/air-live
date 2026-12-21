package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.10 fork B at 200 % text: the office and home card and screen, when to leave, walking speed, what heat costs you. */
class ClearWaysBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun officeHomeCardBigText() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Trends", only = false) { DayKindTrendsCard(it) }
    @Test fun officeHomeScreenBigText() = paparazzi.clearShot("light", false, WaySamples.st(WaySamples.full), tab = 4, stack = listOf(X410.ROUTE + "ways/daykinds"))
    @Test fun whenToLeaveBigText() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Today's trail and places", only = false) { LeaveTimeSection(it) }
    @Test fun walkingSpeedBigText() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Fitness", only = false) { WalkSpeedSection(it, full = true) }
    @Test fun heatCostBigText() = paparazzi.afterAlone(WaySamples.st(WaySamples.full), "Workouts", only = false) { HeatCostSection(it) }
}
