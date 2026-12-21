package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * Air Live 5.2 row 16, fork B2 renders (CLEAR light, REDLINE for the Heart tab): C-34 the live now-dot no longer covers
 * the scrub readout (Clear and Broadcast styles, live, mid-scrub); P-18 the heart graph's clock in 24 h like every other
 * screen (the Heart tab and the full graph); P-22 the first start (no band connected, no Health Connect): the empty
 * graph says what to turn on, on the Heart tab (CLEAR and REDLINE) and on the full graph.
 */

/** The full heart graph in [style] on a detail frame, light; [days] = the made-up heart days, or none at all. */
private fun Paparazzi.graph(name: String, style: HeartStyle, fx: HrFx?, st: UiState = CS.ui, days: Boolean = true) = snapshot(name) {
    AirTheme(false) {
        CompositionLocalProvider(
            LocalStill provides (fx == null), LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
            LocalDark provides false, LocalHrFx provides fx?.copy(style = style), LocalPulseAt provides 0.1f,
        ) {
            val inner = @androidx.compose.runtime.Composable {
                Box(Modifier.fillMaxSize().background(air.bg).padding(16.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        T("Heart all day", AirType.titleM)
                        Spacer(Modifier.height(8.dp))
                        DayHeartCard(st.copy(settings = st.settings.copy(heartStyle = style)))
                    }
                }
            }
            if (days) CompositionLocalProvider(LocalHeartDays provides SampleHeart.days) { inner() } else inner()
        }
    }
}

class Row16B2ShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    // C-34 + P-18: live, mid-scrub: the readout's words whole, the dot under it, the times in 24 h
    @Test fun clearScrubLive() = paparazzi.graph("clear-scrub-live", HeartStyle.CLEAR, HrFx(scrub = 0.775f))
    @Test fun broadcastScrubLive() = paparazzi.graph("broadcast-scrub-live", HeartStyle.BROADCAST, HrFx(scrub = 0.775f))

    // P-18: the Heart tab's graph in 24 h
    @Test fun heartTab() = paparazzi.clearShot("heart-tab-light", false, CS.ui, tab = 1)

    // P-22: first start, nothing connected or granted
    @Test fun heartTabFirstStart() = paparazzi.clearShot("heart-tab-first-start-light", false, Round1States.firstStart, tab = 1)
    @Test fun heartTabFirstStartRedline() = paparazzi.redShot("heart-tab-first-start-redline", Round1States.firstStart, tab = 1)
    @Test fun fullGraphFirstStart() = paparazzi.graph("full-graph-first-start", HeartStyle.BROADCAST, HrFx(), Round1States.firstStart, days = false)
    @Test fun fullGraphFirstStartClear() = paparazzi.graph("full-graph-first-start-clear", HeartStyle.CLEAR, HrFx(), Round1States.firstStart, days = false)
}
