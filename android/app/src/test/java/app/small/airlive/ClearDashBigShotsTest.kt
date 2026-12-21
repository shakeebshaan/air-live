package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.14b fork E at 200 % text: the dashboard, arranging, the Today card and replay. */
class ClearDashBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun boardBigText() = paparazzi.dash(DashShots.ui, DashShots.route("dash"))
    @Test fun arrangeBigText() = paparazzi.dash(DashShots.ui, DashShots.route("dash/arrange"))
    @Test fun todayCardBigText() = paparazzi.afterAlone(DashShots.ui, "Today", only = false) { DashTodayCard(it) }
    @Test fun replayBigText() = paparazzi.dash(DashShots.replay, DashShots.route("dash/replay/${DashShots.replayDate}"))
}
