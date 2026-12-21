package app.small.airlive

import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/* 4.9 fork B at twice the text size (tall frame): Sleep debt's wake proof, the wind-down screen, the alarm's mission, Last night's section. */
class ClearBedsideBigShotsTest {
    @get:Rule val paparazzi: Paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    private val now = Sample.now.toEpochMilli()

    @Test fun bedsideAtTwiceTheText() {
        paparazzi.bedShot("light", false, BedSamples.watchingFirst, "Sleep debt") { WakeMissionSection(it) }
        paparazzi.clearShot("dark", true, BedSamples.breathing, 3, listOf("night", "test:winddown"))
        paparazzi.alarmShot("alarm", false, WakeUi(now - 20 * 60_000L, now + 10 * 60_000L, ringing = WakeWhy.END), BedSamples.pending)
        paparazzi.bedShot("section", true, BedSamples.before, "Last night") { WindDownSection(it) }
    }
}
