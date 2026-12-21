package app.small.airlive

import org.junit.Rule
import org.junit.Test

/** 4.12 fork R at 200 % text: auto-pause paused now, the pacing of a too-fast start, a photo pin shown bigger, the photo pins screen. */
class ClearOutingBigShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun autoPausePausedBigText() = paparazzi.afterAlone(OutingSamples.livePaused, "Record a route") { Section("Live") { AutoPauseRow(it) } }
    @Test fun pacingTooFastBigText() = paparazzi.afterAlone(OutingSamples.plain, "Record a route") { PacingSection(it, OutingSamples.fastStart) }
    @Test fun photoPinShownBiggerBigText() = paparazzi.afterAlone(OutingSamples.finished, "Record a route") { PhotoPinsBody(it, OutingSamples.route, 1) }
    @Test fun photoPinsScreenBigText() = paparazzi.both(OutingSamples.finishedGone, tab = 2, stack = listOf("record", X412.ROUTE + "outing/photos"))
}
