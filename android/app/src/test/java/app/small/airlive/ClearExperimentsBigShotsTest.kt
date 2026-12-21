package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.7 fork X at 200 % text: the Today card (test day, your own habit asking), one experiment, the worst night. */
class ClearExperimentsBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)
    private val x = ExpSamples
    private val running by lazy { x.st(x.full) }

    @Test fun todayCardsBigText() = paparazzi.expAlone(running, "Today", only = false) {
        ExperimentTodayCard(running)
        ExperimentTodayCard(x.st(x.ui(x.history + x.ownAsk)))
        ExperimentsTrendsCard(running)
    }

    @Test fun worstNightBigText() = paparazzi.expAlone(running, "Sleep rhythm", only = false) { WorstNightSection(running) }

    @Test fun oneRunningBigText() = paparazzi.clearShot("light", false, running, stack = listOf(X47.ROUTE + "exp", X47.ROUTE + "exp/${x.coffee.id}"))
}
