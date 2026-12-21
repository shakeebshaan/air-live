package app.small.airlive

import org.junit.Rule
import org.junit.Test

/*
 * Air Live critic round 7, fork H: the screens whose look the heart numbers changed (made-up sample data, still frames).
 *  - P-108 + P-109: the Heart graph whole: "Usual after a workout" now HEART's median and count (the 1-minute column only
 *    when the same efforts give it), the Night dip row last night's dip against the waking hours of the day before.
 *  - P-108: the Recovery page with the signed usual drop ("usual −20").
 *  - C-156: the HRV page's 7-night status stating the range's real window.
 */
class R60_R7HShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    /** Tall enough that the Day numbers card (the Night dip row) ends inside the frame, below the Recovery card. */
    @Test fun heartGraphWhole() {
        paparazzi.unsafeUpdateConfig(clearDevice(true).copy(screenHeight = 20_000))
        paparazzi.redShot("redline", tab = 1, stack = listOf("heartgraph"))
    }

    @Test fun recoveryPage() = paparazzi.redShot("redline", tab = 1, stack = listOf("recovery"))

    /** C-156: the first week (no 7-night status yet): the empty status states the range's real window and minimum. */
    @Test fun hrvPageFirstWeek() = paparazzi.redShot("redline", R6Shots.open(RedSample.firstWeek, "hrv"), tab = 1, stack = listOf("hrv"))
}
