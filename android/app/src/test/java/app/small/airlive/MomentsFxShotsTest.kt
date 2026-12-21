package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 G-a renders: the moments in motion, each frame pinned with LocalMomentMs (made-up data, the pinned 19:30 clock):
 * G12's warp tunnel early and late in its run, its calm sea, G13's burst off a goal ring and a record ring. Each frame in
 * CLEAR light, CLEAR dark and REDLINE, on a phone-high screen.
 */
class MomentsFxShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    @Test fun tunnelEarly() = paparazzi.moment(MomentKind.TOP_ZONE, 5, "Zone 5 · Max · 176 bpm", 520f, tab = 1)
    @Test fun tunnelLate() = paparazzi.moment(MomentKind.TOP_ZONE, 5, "Zone 5 · Max · 176 bpm", 1_220f, tab = 1)
    @Test fun calmSea() = paparazzi.moment(MomentKind.REST, 0, "Back to rest · 68 bpm", 1_700f, tab = 1)
    @Test fun goalBurst() = paparazzi.moment(MomentKind.GOAL, 0, "Steps goal · 10,000", 370f)
    @Test fun recordBurst() = paparazzi.moment(MomentKind.RECORD, 0, "Personal best · 12,210 steps", 400f)
}

/** One moment pinned at [ms]: CLEAR light, CLEAR dark, REDLINE. */
private fun Paparazzi.moment(kind: MomentKind, zone: Int, words: String, ms: Float, tab: Int = 0) {
    val at = Sample.now.toEpochMilli()
    fun st(base: UiState) = base.copy(settings = base.settings.copy(moments = true), moment = Moment(kind, zone, at, words, 1))
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(72)),
                LocalDark provides dark, LocalMomentMs provides ms,
            ) { ClearApp(st(CS.ui), noop40, tab, emptyList(), null, null) }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(72)),
                    LocalDark provides true, LocalMomentMs provides ms,
                ) { ClearApp(st(RedSample.full), noop40, tab, emptyList(), null, null) }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}
