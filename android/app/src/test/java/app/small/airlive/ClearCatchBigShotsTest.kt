package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14b fork C at 200 % text: the pace and week cards, the pace screen, the streaks screen and the nudge settings. */
class ClearCatchBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun paceCardBigText() = paparazzi.afterAlone(CatchShots.behind, "Today", only = false) { PaceTodayCard(it) }
    @Test fun weekCardBigText() = paparazzi.afterAlone(CatchShots.onTuesday, "Today", only = true) { AtClock(CatchShots.tuesdayClock) { WeekCatchTodayCard(it) } }
    @Test fun onParCardBigText() = paparazzi.afterAlone(CatchShots.sample, "Trends", only = false) { OnParTrendsCard(it) }
    @Test fun paceScreenBigText() = paparazzi.clearShot("light", false, CatchShots.behind, 0, listOf(X414b.ROUTE + "catch"))
    @Test fun weekScreenBigText() = paparazzi.clearShot("dark", true, CatchShots.sample, 0, listOf(X414b.ROUTE + "catch/week"))
    @Test fun streaksScreenBigText() = paparazzi.clearShot("light", false, CatchShots.sample, 4, listOf(X414b.ROUTE + "catch/streaks"))
    @Test fun nudgeBigText() = paparazzi.afterAlone(CatchShots.nudgeQuiet, "Alerts and reminders", only = false) { CatchNudgeSection(it) }
}
