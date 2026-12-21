package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.13 fork C at 200 % text: the rank block, What moved, Next milestones, Today as four questions and a reason sheet. */
class ClearRanksBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun rankBigText() = paparazzi.afterAlone(RankShots.ui, "Resting heart rate", only = false) {
        WhereTodayRanks("Resting heart rate", false, { v -> numLine(Metrics.byKey.getValue("rest"), v) }, RankShots.days("rest"), RankShots.today, it)
    }
    @Test fun movedSectionBigText() = paparazzi.afterAlone(RankShots.ui, "Your numbers", only = true) { MovedMonthSection(it) }
    @Test fun movedTodayCardBigText() = paparazzi.afterAlone(RankShots.ui, "Today", only = false) { MovedMonthTodayCard(it) }
    @Test fun milestonesBigText() = paparazzi.afterAlone(RankShots.ui, "Records and streaks", only = false) { MilestonesSection(it) }
    @Test fun fourQuestionsBigText() = paparazzi.clearShot("light", false, RankShots.signs, 0)
    @Test fun fourQuestionsDarkBigText() = paparazzi.clearShot("dark", true, RankShots.questions, 0)
    @Test fun reasonSheetBigText() = paparazzi.clearShot("dark", true, RankShots.questions, 0, info = RankShots.heartReason)
}
