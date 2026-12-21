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
import org.junit.After
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row 13 (B10, V10 part 1) renders: the heart graph with the day ending at 04:00 (DayClock.endMin = 240; the setting
 * itself stays hidden until row 15 turns it on). Day runs 04:00 to 04:00: today from 04:00, yesterday with the night up to
 * 04:00 this morning joined on, 3 days with the day lines at 04:00, the 30-day heat map's hours from 04:00, and the last
 * hour cell reading 03:00–04:00. CLEAR light and dark, and REDLINE. Made-up sample days only (SampleHeart, SampleLanes).
 */

private val ALL = LaneSet(on = Lane.entries.toSet())

@androidx.compose.runtime.Composable
private fun V10Body(st: UiState, fx: HrFx, dark: Boolean) {
    CompositionLocalProvider(
        LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
        LocalDark provides dark, LocalHeartDays provides SampleHeart.days, LocalHrFx provides fx, LocalPulseAt provides 0.1f,
    ) {
        Box(Modifier.fillMaxSize().background(air.bg).padding(16.dp)) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                T("Heart all day", AirType.titleM)
                Spacer(Modifier.height(8.dp))
                DayHeartCard(st)
            }
        }
    }
}

private fun Paparazzi.v10Graph(name: String, fx: HrFx, base: UiState = CS.ui) {
    DayClock.endMin = 240
    try {
        // today's merged day as the engine hands it over: the day you lived (from 04:00), not the midnight one the sample keeps
        val st = base.copy(heartToday = SampleHeart.day(SampleHeart.today))
        for (dark in listOf(false, true)) snapshot("$name-clear-${if (dark) "dark" else "light"}") { AirTheme(dark) { V10Body(st, fx, dark) } }
        try {
            snapshot("$name-redline") { AirTheme(true, look = AirLook.REDLINE) { V10Body(st, fx, true) } }
        } finally { LookNow.look = AirLook.CLEAR }
    } finally { DayClock.endMin = 0 }
}

class V10HeartShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun midnightAgain() { DayClock.endMin = 0 }

    // today from 04:00 (the small hours belong to yesterday), every lane on
    @Test fun dayFrom4am() = paparazzi.v10Graph("v10-day", HrFx(lanes = ALL))
    // yesterday: 04:00 yesterday to 04:00 this morning, the night joined on
    @Test fun yesterdayWithTheNight() = paparazzi.v10Graph("v10-yesterday", HrFx(pick = HrPick(HrRange.DAY, back = 1), lanes = ALL))
    // three days: each day's line at 04:00
    @Test fun threeDays() = paparazzi.v10Graph("v10-3-days", HrFx(pick = HrPick(HrRange.D3)))
    // the heat map: rows of 24 hours from 04:00
    @Test fun heatMapFrom4am() = paparazzi.v10Graph("v10-heat", HrFx(pick = HrPick(HrRange.D30), mode = HrMode.HEAT, heatSel = 28 to 23))
    // the last hour cell of yesterday tapped: 03:00–04:00, not 24:00
    @Test fun lastHourCell() = paparazzi.v10Graph("v10-hour-23", HrFx(pick = HrPick(HrRange.DAY, back = 1), lanes = ALL, hourSel = 23, zoom = 22f / 24f to 1f))
}
