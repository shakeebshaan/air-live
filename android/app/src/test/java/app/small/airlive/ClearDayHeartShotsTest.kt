package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test
import java.time.Instant

/*
 * 4.1a renders: the all-day heart graph from made-up days (SampleHeart), light and dark. Day, 3 minutes, 5 days, 5 days
 * overlaid and 30 days at rest; the open at 0, 600, 1500 and 2600 ms on the pinned clock; mid-scrub; a pinch zoom (down
 * to seconds where live readings exist); a range change halfway (Day to 5 days); the overlay fold halfway; and the
 * Band and data screen's "Today in Health Connect".
 */

private fun Paparazzi.heart(name: String, fx: HrFx?, st: UiState = CS.ui) {
    for (dark in listOf(false, true)) snapshot("$name-${if (dark) "dark" else "light"}") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides (fx == null), LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalHeartDays provides SampleHeart.days, LocalHrFx provides fx, LocalPulseAt provides 0.1f,
            ) {
                Box(Modifier.fillMaxSize().background(air.bg).padding(16.dp)) {
                    Column {
                        T("Heart all day", AirType.titleM)
                        Spacer(Modifier.height(8.dp))
                        // the 4.1a look is the Clear style (4.2b: Broadcast is the default; its renders are in ClearHeartProShotsTest)
                        DayHeartCard(st.copy(settings = st.settings.copy(heartStyle = HeartStyle.CLEAR)))
                    }
                }
            }
        }
    }
}

class ClearDayHeartShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi()

    private val d5 = HrPick(HrRange.D5)

    // at rest (the end state)
    @Test fun day() = paparazzi.heart("day", HrFx())
    @Test fun threeMinutes() = paparazzi.heart("three-minutes", HrFx(pick = HrPick(HrRange.LIVE)))
    @Test fun sixHours() = paparazzi.heart("six-hours", HrFx(pick = HrPick(HrRange.H6)))
    @Test fun fiveDays() = paparazzi.heart("five-days", HrFx(pick = d5))
    @Test fun fiveDaysOverlaid() = paparazzi.heart("five-days-overlaid", HrFx(pick = d5, overlay = true))
    @Test fun thirtyDays() = paparazzi.heart("thirty-days", HrFx(pick = HrPick(HrRange.D30)))
    @Test fun customWeekBack() = paparazzi.heart("custom", HrFx(pick = HrPick(HrRange.CUSTOM, from = SampleHeart.today.minusDays(13), to = SampleHeart.today.minusDays(7))))
    @Test fun dayStill() = paparazzi.heart("day-still", null)

    // the open, on the pinned clock
    @Test fun open0() = paparazzi.heart("open-0000", HrFx(openMs = 0f))
    @Test fun open600() = paparazzi.heart("open-0600", HrFx(openMs = 600f))
    @Test fun open1500() = paparazzi.heart("open-1500", HrFx(openMs = 1500f))
    @Test fun open2600() = paparazzi.heart("open-2600", HrFx(openMs = 2600f))

    // mid-motion
    @Test fun scrub() = paparazzi.heart("scrub", HrFx(scrub = 0.775f))
    @Test fun pinchZoom() = paparazzi.heart("zoom", HrFx(zoom = 0.70f to 0.84f))
    @Test fun pinchZoomSeconds() = paparazzi.heart("zoom-seconds", HrFx(zoom = 0.776f to 0.79f, scrub = 0.5f))
    @Test fun rangeChange() = paparazzi.heart("change-day-to-5-days", HrFx(pick = d5, prev = HrPick(), change = 0.5f))
    @Test fun fold() = paparazzi.heart("fold", HrFx(pick = d5, overlay = true, fold = 0.5f))

    // nothing synced today and the band not linked: gaps with their reason, resting from yesterday
    @Test fun notSynced() {
        val day = SampleHeart.today
        val h = HeartMerge.merge(day, SampleHeart.zone, null, Sample34.minutes(day)?.let { m ->
            Minutes(day, IntArray(m.size) { if (it < 9 * 60) m.hr[it] else 0 }, m.steps, m.lo, m.hi, m.n)
        }, Instant.ofEpochMilli(SampleHeart.today.atStartOfDay(SampleHeart.zone).toInstant().toEpochMilli() + 9 * 3_600_000L - 60_000), Sample.now.toEpochMilli())
        paparazzi.heart("not-synced", HrFx(), CS.ui.copy(heartToday = h, connected = false, bpm = null, live3 = null))
    }

    // Band and data: every app that wrote to Health Connect today
    @Test fun todayInHealthConnect() {
        val band = CS.ui.history?.source ?: "com.fitbit.FitbitMobile"
        val st = CS.ui.copy(history = CS.ui.history?.copy(originsToday = linkedMapOf(
            band to sortedMapOf(Kind.STEPS to 96, Kind.HEART_RATE to 4120, Kind.TOTAL_KCAL to 96, Kind.DISTANCE to 96),
            "com.example.phonesteps" to sortedMapOf(Kind.STEPS to 212),
        ), hrNewest = Sample.now.minusSeconds(9 * 60)))
        for (dark in listOf(false, true)) paparazzi.snapshot("origins-${if (dark) "dark" else "light"}") {
            AirTheme(dark) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark) {
                    Box(Modifier.fillMaxSize().background(air.bg).padding(16.dp)) { Column { TodayOrigins(st) } }
                }
            }
        }
    }
}

/** The graph at the largest text size (labels move apart, the stats go two to a row). */
class ClearDayHeartLargeTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun dayLargeText() = paparazzi.heart("day-font-2", HrFx())
}
