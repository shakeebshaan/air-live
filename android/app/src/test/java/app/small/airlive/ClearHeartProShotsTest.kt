package app.small.airlive

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/*
 * 4.2b renders: the four professional styles of the all-day heart graph (design/day-chart-pro/HANDOFF.md) from made-up
 * days (SampleHeart), light and dark: each at Day, 5 days and 5 days overlaid at rest, 30 days, mid-motion moments (the
 * open, the range camera, the fold, a scrub snapped to the day high), Remove animations, 200 % text, and the Settings
 * picker. The Clear style keeps its 4.1a renders (ClearDayHeartShotsTest).
 */

private fun Paparazzi.pro(name: String, style: HeartStyle, fx: HrFx?, st: UiState = CS.ui) {
    for (dark in listOf(false, true)) snapshot("$name-${if (dark) "dark" else "light"}") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides (fx == null), LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalHeartDays provides SampleHeart.days, LocalHrFx provides fx?.copy(style = style), LocalPulseAt provides 0.1f,
            ) {
                Box(Modifier.fillMaxSize().background(air.bg).padding(16.dp)) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        T("Heart all day", AirType.titleM)
                        Spacer(Modifier.height(8.dp))
                        DayHeartCard(st.copy(settings = st.settings.copy(heartStyle = style)))
                    }
                }
            }
        }
    }
}

private val d5 = HrPick(HrRange.D5)

/** Where today's day high sits on the Day plot (a fraction), nudged 1 % so the scrub has to snap to it. */
private fun highFrac(): Float {
    val v = HrLoad.view(HrPick(), Sample.now.toEpochMilli(), SampleHeart.zone, CS.ui.zones, SampleHeart::day, null)
    return ((v.stats.highAt - v.win.fromMs).toDouble() / v.win.spanMs).toFloat() + 0.01f
}

class ClearHeartProShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    // A Broadcast
    @Test fun broadcastDay() = paparazzi.pro("a-day", HeartStyle.BROADCAST, HrFx())
    @Test fun broadcastFiveDays() = paparazzi.pro("a-five-days", HeartStyle.BROADCAST, HrFx(pick = d5))
    @Test fun broadcastOverlay() = paparazzi.pro("a-overlay", HeartStyle.BROADCAST, HrFx(pick = d5, overlay = true))
    // B Flight deck
    @Test fun flightDay() = paparazzi.pro("b-day", HeartStyle.FLIGHT, HrFx())
    @Test fun flightFiveDays() = paparazzi.pro("b-five-days", HeartStyle.FLIGHT, HrFx(pick = d5))
    @Test fun flightOverlay() = paparazzi.pro("b-overlay", HeartStyle.FLIGHT, HrFx(pick = d5, overlay = true))
    // C Telemetry
    @Test fun telemetryDay() = paparazzi.pro("c-day", HeartStyle.TELEMETRY, HrFx())
    @Test fun telemetryFiveDays() = paparazzi.pro("c-five-days", HeartStyle.TELEMETRY, HrFx(pick = d5))
    @Test fun telemetryOverlay() = paparazzi.pro("c-overlay", HeartStyle.TELEMETRY, HrFx(pick = d5, overlay = true))
    // D Studio
    @Test fun studioDay() = paparazzi.pro("d-day", HeartStyle.STUDIO, HrFx())
    @Test fun studioFiveDays() = paparazzi.pro("d-five-days", HeartStyle.STUDIO, HrFx(pick = d5))
    @Test fun studioOverlay() = paparazzi.pro("d-overlay", HeartStyle.STUDIO, HrFx(pick = d5, overlay = true))

    // 30 days by the minute, every style
    @Test fun thirtyDays() = HeartStyle.entries.filter { it.pro }.forEach { paparazzi.pro("${it.name.lowercase()}-thirty-days", it, HrFx(pick = HrPick(HrRange.D30))) }

    // motion, pinned: the open draw-in, the camera Day -> 5 days, the fold, a scrub snapped to the day high
    @Test fun broadcastOpen() = paparazzi.pro("a-open-0300", HeartStyle.BROADCAST, HrFx(openMs = 300f))
    @Test fun studioOpen() = paparazzi.pro("d-open-0250", HeartStyle.STUDIO, HrFx(openMs = 250f))
    @Test fun flightOpen() = paparazzi.pro("b-open-0400", HeartStyle.FLIGHT, HrFx(openMs = 400f))
    @Test fun broadcastCamera() = paparazzi.pro("a-camera-day-to-5-days", HeartStyle.BROADCAST, HrFx(pick = d5, prev = HrPick(), change = 0.3f))
    @Test fun telemetryFold() = paparazzi.pro("c-fold", HeartStyle.TELEMETRY, HrFx(pick = d5, overlay = true, fold = 0.4f))
    @Test fun broadcastScrubSnap() = paparazzi.pro("a-scrub-snap", HeartStyle.BROADCAST, HrFx(scrub = highFrac()))
    @Test fun flightScrub() = paparazzi.pro("b-scrub", HeartStyle.FLIGHT, HrFx(scrub = 0.4f))

    // Remove animations: the settled frame
    @Test fun broadcastStill() = paparazzi.pro("a-still", HeartStyle.BROADCAST, null)

    // a past day (no live end) and 6 hours
    @Test fun telemetryYesterday() = paparazzi.pro("c-yesterday", HeartStyle.TELEMETRY, HrFx(pick = HrPick(HrRange.DAY, back = 1)))
    @Test fun flightSixHours() = paparazzi.pro("b-six-hours", HeartStyle.FLIGHT, HrFx(pick = HrPick(HrRange.H6)))

    // Settings > Appearance > Heart graph style
    @Test fun settingsPicker() = paparazzi.both(CS.ui.copy(settings = CS.ui.settings.copy(heartStyle = HeartStyle.TELEMETRY)), stack = listOf("settings"))
}

/** The graph at 200 % text (labels stay apart, the stats wrap). */
class ClearHeartProLargeTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun broadcastLargeText() = paparazzi.pro("a-day-font-2", HeartStyle.BROADCAST, HrFx())
    @Test fun studioLargeText() = paparazzi.pro("d-day-font-2", HeartStyle.STUDIO, HrFx())
}

/**
 * JVM draw timings on this PC: one full draw pass of each pro style over 30 days by the minute (43,200 points), 40
 * passes after 10 to warm up, in Paparazzi's renderer. The frame is the last style's.
 */
class ClearHeartProSpeedTest {
    @get:Rule
    val paparazzi = clearPaparazzi()

    @Test fun thirtyDaysDrawPass() {
        val times = LinkedHashMap<String, Double>()
        paparazzi.snapshot("speed-30-days") {
            AirTheme(true) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock) {
                    val tm = rememberTextMeasurer(cacheSize = 160)
                    val c = air
                    val zones = CS.ui.zones
                    val c12 = remember { Clock12(true, SampleHeart.zone) }
                    val shown = remember {
                        val day = SampleHeart::day
                        val views = listOf(HrPick(HrRange.D30), HrPick(HrRange.DAY)).map { p ->
                            HrLoad.view(p, Sample.now.toEpochMilli(), SampleHeart.zone, zones, day, null).also {
                                it.pro = HrPro.extra(it, zones, SampleHeart.zone, day, SampleHeart.days.rests())
                            }
                        }
                        listOf(views[0], views[1]).map { v -> HrShown().also { it.cur = v; it.pin = HrFx(); it.openT = 1e9f } }
                    }
                    Canvas(Modifier.fillMaxWidth().height(260.dp).background(c.surface)) {
                        for ((k, sh) in shown.withIndex()) for (st in HeartStyle.entries.filter { it.pro }) {
                            val env = ProEnv(st, zones, c, tm, c12, SampleHeart.today, false, NoBeats, false, true)
                            val p = ProPainter()
                            repeat(10) { p.paint(this, sh, env) }
                            val t0 = System.nanoTime()
                            repeat(40) { p.paint(this, sh, env) }
                            times["${st.label} · ${if (k == 0) "30 days" else "Day"}"] = (System.nanoTime() - t0) / 40 / 1e6
                        }
                        drawRect(c.surface)
                        ProPainter().paint(this, shown[0], ProEnv(HeartStyle.STUDIO, zones, c, tm, c12, SampleHeart.today, false, NoBeats, false, true))
                    }
                }
            }
        }
        times.forEach { (k, ms) -> println("PRO DRAW %s: %.2f ms per pass (JVM, Paparazzi renderer, this PC)".format(k, ms)) }
        assertTrue(times.toString(), times.size == 8 && times.values.all { it < 60.0 })
    }
}
