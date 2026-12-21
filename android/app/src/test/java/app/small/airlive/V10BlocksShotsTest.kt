package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row 15 (B12, V10 part 3) renders: the day's end on (Flags.DAY_END) at 04:00 (DayClock.endMin = 240), the band's
 * 10-minute blocks and today's heart minutes as the reader now gives them (counted from the day's midnight, the minutes
 * before 04:00 the day before's). Steps every 10 minutes and the activity by the hour from 04:00, REDLINE's 24 h strip
 * (04 10 16 22 04), the skyline from 04:00 with its night band, phone against band from 04:00, Heart now, and the setting
 * itself. CLEAR light and dark, and REDLINE. Made-up sample days only (CS, SampleHeart, TP).
 */
class V10BlocksShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun midnightAgain() { DayClock.endMin = 0 }

    /**
     * [s] as the reader gives it with the day ending at 04:00 at the sample's 19:30: the blocks and minutes before 04:00 empty,
     * and (for the sample day) the insights worked out with the day ending at 04:00, as row 14's renders do.
     */
    private fun at4(s: UiState): UiState = s.copy(
        ins = if (s.ins !== CS.ui.ins) s.ins else Sample31.mins.let { m ->
            Insights.compute(
                InsIn(
                    Sample31.days, m, Sample.now, java.time.ZoneId.systemDefault(), Zones(35, 58), 480, Sample31.workouts, Sample3.recoveries, Sample31.trends,
                    m.getValue(Sample31.today).steps.sum(), Sample.now.minusSeconds(9 * 60), java.time.LocalDate.of(2026, 10, 1), end = 240,
                ),
            )
        },
        heartToday = if (s.ins !== CS.ui.ins) s.heartToday else SampleHeart.day(SampleHeart.today),
        out = s.out.copy(prefs = s.out.prefs + (DayClock.KEY to "240")),
        history = s.history?.let { h ->
            h.copy(
                stepBins = h.stepBins.mapIndexed { i, v -> if (i < 24) 0 else v },
                hrBins = h.hrBins.mapIndexed { i, v -> if (i < 24) null else v },
                hrMin = h.hrMin.mapIndexed { i, v -> if (i < 240) null else v },
            )
        },
    )

    private fun Paparazzi.three(name: String, st: UiState, tab: Int = 0, stack: List<String> = emptyList()) {
        DayClock.endMin = 240
        try {
            val s = at4(st)
            for (dark in listOf(false, true)) snapshot("$name-clear-${if (dark) "dark" else "light"}") {
                AirTheme(dark) {
                    CompositionLocalProvider(
                        LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(s.bpm ?: 72)),
                        LocalDark provides dark, LocalHeartDays provides SampleHeart.days,
                    ) { ClearApp(s, noop40, tab, stack, null, null) }
                }
            }
            try {
                snapshot("$name-redline") {
                    AirTheme(true, look = AirLook.REDLINE) {
                        CompositionLocalProvider(
                            LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(s.bpm ?: 72)),
                            LocalDark provides true, LocalHeartDays provides SampleHeart.days,
                        ) { ClearApp(s, noop40, tab, stack, null, null) }
                    }
                }
            } finally { LookNow.look = AirLook.CLEAR }
        } finally { DayClock.endMin = 0 }
    }

    /** One block in CLEAR light and dark and REDLINE, with the phone's own step counts ([sample]). */
    private fun Paparazzi.block(name: String, st: UiState, title: String, sample: PhoneSample?, body: @Composable (UiState) -> Unit) {
        DayClock.endMin = 240
        try {
            val s = at4(st)
            for ((look, dark) in listOf(AirLook.CLEAR to false, AirLook.CLEAR to true, AirLook.REDLINE to true)) {
                snapshot("$name-${if (look == AirLook.REDLINE) "redline" else if (dark) "clear-dark" else "clear-light"}") {
                    AirTheme(dark, look = look) {
                        CompositionLocalProvider(
                            LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalPhoneSample provides sample, LocalState provides s,
                        ) { Box(Modifier.fillMaxSize().background(air.bg)) { DetailScreen(title, null) { body(s) } } }
                    }
                }
            }
        } finally { LookNow.look = AirLook.CLEAR; DayClock.endMin = 0 }
    }

    // Steps: every 10 minutes from 04:00 (04:00, 10:00, 16:00, 22:00), the day by activity from 04:00
    @Test fun stepBlocksFrom4am() = paparazzi.three("v10b12-steps", CS.ui, stack = listOf("steps"))
    // REDLINE's 24 h strip from 04:00 (04 10 16 22 04), the heart line on its own hours (the block alone: it sits below the
    // Today frame); in CLEAR it is drawn as REDLINE draws it
    @Test fun todayStripFrom4am() = paparazzi.block("v10b12-strip", CS.ui, "Today", null) { RlDayStrip(it) }
    // the skyline: 24 towers from 04:00, the night band before sunrise and after sunset on that axis
    @Test fun skylineFrom4am() = paparazzi.three("v10b12-skyline", CS.ui, stack = listOf("show:skyline"))
    // Heart now > against your usual for this hour: today's line by the clock hour, the ghost of yesterday (the section alone:
    // it sits below the Heart now frame)
    @Test fun heartNowFrom4am() = paparazzi.block("v10b12-heartnow", CS.ui, "Heart now", null) { NowVsUsual(it) }
    // phone against band, hour by hour from 04:00
    @Test fun phoneAgainstBandFrom4am() = paparazzi.block("v10b12-phone", TP.steps, "Steps", PhoneSample(counter = TP.counter)) { PhoneVsBandSection(it) }
    // the setting, on: what follows the day's end and what stays on the clock
    @Test fun settingOn() = paparazzi.block("v10b12-setting", CS.ui, "Your body and goals", null) { DayEndSection(it) }
}
