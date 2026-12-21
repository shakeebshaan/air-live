package app.small.airlive

import androidx.compose.runtime.CompositionLocalProvider
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 G-c renders: G10's fly-over (the camera pinned with LocalFlyAt: behind the oldest day, mid flight, landed with today
 * ahead) and G26's sky on Today with Body weather on Today switched on (a clear morning, a clouded one, a storm), in
 * CLEAR light and dark and REDLINE. With the switch off (the default) Today is unchanged: the Today renders elsewhere
 * did not move. Made-up data, the pinned clock, still frames.
 */
private object GC {
    private fun ready(label: String, score: Int, off: Boolean = false): UiState {
        val i = CS.ui.ins!!
        val r = i.readiness!!
        return CS.ui.copy(
            ins = i.copy(readiness = r.copy(score = score, label = label), offDay = if (off) OffDay(r.date, listOf("resting heart rate +7 bpm", "HRV −21 %")) else null),
            out = CS.ui.out.copy(prefs = CS.ui.out.prefs + (BoardKeys.G26_SKY to "1")),
        )
    }
    val clear = ready("READY", 82)
    val cloud = ready("TAKE IT EASY", 44)
    val storm = ready("STEADY", 58, off = true)
}

/** CLEAR light, CLEAR dark and REDLINE of [stack] over [tab], the flight's camera at [flyAt]. */
private fun Paparazzi.three(st: UiState, tab: Int = 0, stack: List<String> = emptyList(), flyAt: Float? = null) {
    for (dark in listOf(false, true)) snapshot(if (dark) "clear-dark" else "clear-light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalHeartDays provides SampleHeart.days, LocalFlyAt provides flyAt,
            ) { ClearApp(st, noop40, tab, stack, null, null) }
        }
    }
    try {
        snapshot("redline") {
            AirTheme(true, look = AirLook.REDLINE) {
                CompositionLocalProvider(
                    LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                    LocalDark provides true, LocalHeartDays provides SampleHeart.days, LocalFlyAt provides flyAt,
                ) { ClearApp(st, noop40, tab, stack, null, null) }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

class ShowGcShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    // G10 fly over
    @Test fun flyStart() = paparazzi.three(CS.ui, stack = listOf("show:landscape"), flyAt = FlyOver.START)
    @Test fun flyMid() = paparazzi.three(CS.ui, stack = listOf("show:landscape"), flyAt = 11.4f)
    @Test fun flyLanded() = paparazzi.three(CS.ui, stack = listOf("show:landscape"), flyAt = FlyOver.end(30))

    // G26 body weather on Today (switched on)
    @Test fun todaySkyClear() = paparazzi.three(GC.clear)
    @Test fun todaySkyCloud() = paparazzi.three(GC.cloud)
    @Test fun todaySkyStorm() = paparazzi.three(GC.storm)
    @Test fun todayLayoutWithTheSwitch() = paparazzi.three(GC.clear, stack = listOf(Daily.ROUTE + "today-layout"))
}
