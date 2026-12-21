package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/** 4.2 fork C renders: Monitor mode (G6), Day clock (G7), Day replay (G8), the moments (G12 / G13), the Heart now rows. Made-up data. */
class ClearShowHeartShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    private val noBand = CS.ui.copy(connected = false, bpm = null, rrMs = null)
    private val noDay = CS.ui.copy(history = null, heartToday = null, connected = false, bpm = null)
    private val now = Sample.now.toEpochMilli()
    private fun withMoment(kind: MomentKind, zone: Int, words: String) =
        CS.ui.copy(settings = CS.ui.settings.copy(moments = true), moment = Moment(kind, zone, now, words, 1))

    @Test fun monitor() = paparazzi.heartShowAt(2.4f, CS.ui.copy(rrMs = 812), listOf("show:monitor"))
    @Test fun monitorNoBand() = paparazzi.both(noBand, 0, listOf("show:monitor"))
    @Test fun dayClock() = paparazzi.both(CS.ui, 0, listOf("show:clock"))
    @Test fun dayClockEmpty() = paparazzi.both(noDay, 0, listOf("show:clock"))
    @Test fun replayAfternoon() = paparazzi.heartShowAt(2.4f, CS.ui, listOf("show:replay"), at = 0.72f)
    @Test fun replayNow() = paparazzi.both(CS.ui, 0, listOf("show:replay"))
    @Test fun replayEmpty() = paparazzi.both(noDay, 0, listOf("show:replay"))
    @Test fun momentTopZone() = paparazzi.both(withMoment(MomentKind.TOP_ZONE, 5, "Zone 5 · Max · 176 bpm"), 1)
    @Test fun momentRest() = paparazzi.both(withMoment(MomentKind.REST, 0, "Back to rest · 68 bpm"), 1)
    @Test fun momentZoneUp() = paparazzi.both(withMoment(MomentKind.ZONE_UP, 3, "Zone 3 · Aerobic · 142 bpm"), 1)
    @Test fun momentZoneDown() = paparazzi.both(withMoment(MomentKind.ZONE_DOWN, 2, "Zone 2 · Easy · 128 bpm"), 1)
    @Test fun momentGoal() = paparazzi.both(withMoment(MomentKind.GOAL, 0, "Steps goal · 10,000"), 0)
    @Test fun momentRecord() = paparazzi.both(withMoment(MomentKind.RECORD, 0, "Personal best · 12,210 steps"), 0)
    /** Moments off (the default): a moment in the state draws nothing. */
    @Test fun momentOff() = paparazzi.both(CS.ui.copy(moment = Moment(MomentKind.TOP_ZONE, 5, now, "Zone 5 · Max · 176 bpm", 1)), 1)

    @Test fun heartNowRows() {
        for (dark in listOf(false, true)) paparazzi.snapshot(if (dark) "dark" else "light") {
            AirTheme(dark) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock) {
                    Column(Modifier.fillMaxWidth().background(air.bg).padding(16.dp)) { HeartNowShowRows(CS.ui) }
                }
            }
        }
    }
}

/** Monitor mode at 2x text. */
class ClearShowHeartLargeTextShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun monitor() = paparazzi.heartShowAt(2.4f, CS.ui.copy(rrMs = 812), listOf("show:monitor"))
    @Test fun dayClock() = paparazzi.both(CS.ui, 0, listOf("show:clock"))
}

/** A Show screen light then dark with its still frame drawn at [t] seconds. */
private fun Paparazzi.heartShowAt(t: Float, st: UiState, stack: List<String>, tab: Int = 0, at: Float? = null) {
    for (dark in listOf(false, true)) snapshot(if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalShowT provides t, LocalReplayAt provides at,
            ) { ClearApp(st, noop40, tab, stack, null, null) }
        }
    }
}
