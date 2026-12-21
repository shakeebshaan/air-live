package app.small.airlive

import org.junit.Rule
import org.junit.Test

/**
 * Air Live 5.2 row 16, fork C2 renders: critic C-43, the sameness of the week and fitness / fatigue / form on today run to
 * yesterday's end (TrainIn.done) and say so ("Whole days only"). Made-up data only (ClearTrainingShotsTest's TS days).
 */
class Row16C2ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val yesterday = TS.today.minusDays(1)

    @Test fun sameToYesterday() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") {
        SameSection(Monotony.week(TS.daily, yesterday), TS.today, live = true)
    }

    @Test fun freshToYesterday() = paparazzi.afterAlone(TS.ui(TS.full), "Workouts") {
        FreshSection(it, FreshMath.fresh(TS.daily, yesterday, emptySet()), TS.today)
    }
}
