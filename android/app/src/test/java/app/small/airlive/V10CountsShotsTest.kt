package app.small.airlive

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import app.cash.paparazzi.Paparazzi
import org.junit.After
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/*
 * 5.2 row 14 (B11, V10 part 2) renders: today's minute counts with the day ending at 04:00 (DayClock.endMin = 240; the setting
 * stays hidden until row 15). The steps forecast and the race against yesterday run from 04:00 (hour marks 04:00, 10:00, 16:00,
 * 22:00), stressed minutes by hour from 04:00, time worn with no false gap from 00:00 to 04:00, REDLINE's Today, and the share
 * card's heart line marked 04:00 to 04:00. CLEAR light and dark, and REDLINE. Made-up sample days only (Sample31, SampleHeart).
 */
class V10CountsShotsTest {
    @get:Rule val paparazzi = clearPaparazzi(tall = true)

    @After fun midnightAgain() { DayClock.endMin = 0 }

    /** The sample's insights worked out with the day ending at 04:00 (as the engine would with the setting at 04:00). */
    private fun st(): UiState {
        val m = Sample31.mins
        val ins = Insights.compute(
            InsIn(
                Sample31.days, m, Sample.now, java.time.ZoneId.systemDefault(), Zones(35, 58), 480, Sample31.workouts, Sample3.recoveries, Sample31.trends,
                m.getValue(Sample31.today).steps.sum(), Sample.now.minusSeconds(9 * 60), LocalDate.of(2026, 10, 1), end = 240,
            ),
        )
        return CS.ui.copy(ins = ins, heartToday = SampleHeart.day(SampleHeart.today))
    }

    private fun Paparazzi.three(name: String, tab: Int = 0, stack: List<String> = emptyList()) {
        DayClock.endMin = 240
        try {
            val s = st()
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

    // the steps forecast by the hour and the race against yesterday, from 04:00
    @Test fun stepsFrom4am() = paparazzi.three("v10b11-steps", stack = listOf("steps"))
    // stressed minutes by hour, from 04:00
    @Test fun stressFrom4am() = paparazzi.three("v10b11-stress", stack = listOf("stress"))
    // time worn: today from 04:00, its gaps at their clock times (the block alone: it sits below a full screen's frame)
    @Test fun wornFrom4am() = block("Band and data") { DataWear(it) }
    // the race against yesterday, every 10 minutes from 04:00 (the block alone, as above)
    @Test fun raceFrom4am() = block("Steps") { RaceSection(it, it.insight, DayClock.today(sampleClock)) }

    private fun block(title: String, body: @androidx.compose.runtime.Composable (UiState) -> Unit) {
        DayClock.endMin = 240
        try { paparazzi.threeLooks(st(), title, body) } finally { DayClock.endMin = 0 }
    }
    // Today (REDLINE's board: at this pace, the goal by)
    @Test fun todayFrom4am() = paparazzi.three("v10b11-today")

    // the share card's heart line, 04:00 to 04:00
    @Test fun shareCardFrom4am() {
        DayClock.endMin = 240
        try {
            val s = st()
            val p = Posters.today(s, SampleHeart.today)
            for (dark in listOf(false, true)) paparazzi.outPart("v10b11-card-${if (dark) "dark" else "light"}", dark, s) {
                val ctx = LocalContext.current
                Image(PosterDraw.bitmap(p, dark, PosterDraw.Fonts.of(ctx)).asImageBitmap(), null, Modifier.fillMaxWidth().aspectRatio(PosterDraw.W.toFloat() / PosterDraw.H))
            }
        } finally { DayClock.endMin = 0 }
    }
}
