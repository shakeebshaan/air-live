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
 * 4.2c renders: the heart graph with its synced lanes, source strip, hour strip, rise and recovery tags, notes, the
 * compare day, the rich readout and the several-day modes (design/day-chart-data/HANDOFF.md), from made-up days
 * (SampleHeart + SampleLanes), light and dark. A Broadcast full screen with every lane on; B / C / D and Clear with
 * lanes; Heat map and Day ranges; a tapped hour zoomed in; the compare day; a scrub through every lane. The cards and
 * sheets are ClearHeartDataShotsTest's.
 */

private val ALL = LaneSet(on = Lane.entries.toSet())

private fun Paparazzi.graph(name: String, style: HeartStyle, fx: HrFx, st: UiState = CS.ui) {
    for (dark in listOf(false, true)) snapshot("$name-${if (dark) "dark" else "light"}") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
                LocalDark provides dark, LocalHeartDays provides SampleHeart.days, LocalHrFx provides fx.copy(style = style), LocalPulseAt provides 0.1f,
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

/** Where today's first rise at rest peaks (a fraction of the Day plot), so a scrub there snaps to it. */
private fun riseFrac(): Float {
    val v = LanesShots.view(HrPick())
    val r = v.data!!.rises.firstOrNull { it.cause == RiseCause.REST } ?: v.data!!.rises.first()
    return ((r.atMs - v.win.fromMs).toDouble() / v.win.spanMs).toFloat() + 0.004f
}

internal object LanesShots {
    /** A view as the card loads it: minutes, the pro extras and the 4.2c data. */
    fun view(p: HrPick, cmp: ComparePick = ComparePick()): HrView {
        val day = SampleHeart::day
        val zones = CS.ui.zones
        val rests = SampleHeart.days.rests()
        val c12 = Clock12(true, SampleHeart.zone)
        return HrLoad.view(p, Sample.now.toEpochMilli(), SampleHeart.zone, zones, day, null).also {
            it.pro = HrPro.extra(it, zones, SampleHeart.zone, day, rests)
            it.data = HrDataLoad.extra(it, zones, SampleHeart.zone, day, SampleHeart.days, rests, cmp, { t -> c12.hm(t) }, null)
        }
    }
}

class ClearHeartLanesShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    // A Broadcast, every lane on: the day high on its rail, rise tags, notes, strip, lanes, hour strip
    @Test fun broadcastAllLanes() = paparazzi.graph("a-all-lanes", HeartStyle.BROADCAST, HrFx(lanes = ALL))
    @Test fun broadcastDefaultLanes() = paparazzi.graph("a-default-lanes", HeartStyle.BROADCAST, HrFx())
    // B / C / D and Clear with every lane
    @Test fun flightLanes() = paparazzi.graph("b-all-lanes", HeartStyle.FLIGHT, HrFx(lanes = ALL))
    @Test fun telemetryLanes() = paparazzi.graph("c-all-lanes", HeartStyle.TELEMETRY, HrFx(lanes = ALL))
    @Test fun studioLanes() = paparazzi.graph("d-all-lanes", HeartStyle.STUDIO, HrFx(lanes = ALL))
    @Test fun clearLanes() = paparazzi.graph("clear-all-lanes", HeartStyle.CLEAR, HrFx(lanes = ALL))

    // several days: Heat map (30 days, a tapped cell) and Day ranges (7 days), in A and Clear
    @Test fun broadcastHeat() = paparazzi.graph("a-heat-map", HeartStyle.BROADCAST, HrFx(pick = HrPick(HrRange.D30), mode = HrMode.HEAT, heatSel = 26 to 8))
    @Test fun broadcastRanges() = paparazzi.graph("a-day-ranges", HeartStyle.BROADCAST, HrFx(pick = HrPick(HrRange.D7), mode = HrMode.RANGES, lanes = ALL))
    @Test fun studioRangesThirty() = paparazzi.graph("d-day-ranges-30", HeartStyle.STUDIO, HrFx(pick = HrPick(HrRange.D30), mode = HrMode.RANGES))
    @Test fun clearHeat() = paparazzi.graph("clear-heat-map", HeartStyle.CLEAR, HrFx(pick = HrPick(HrRange.D30), mode = HrMode.HEAT))
    @Test fun clearRanges() = paparazzi.graph("clear-day-ranges", HeartStyle.CLEAR, HrFx(pick = HrPick(HrRange.D7), mode = HrMode.RANGES))

    // the 18:00 hour tapped: outlined with its tooltip, zoomed to the hour (the run's recovery tag fits there)
    @Test fun broadcastHour() = paparazzi.graph("a-hour-18", HeartStyle.BROADCAST, HrFx(lanes = ALL, hourSel = 18, zoom = 18f / 24f to 19f / 24f))
    @Test fun clearHour() = paparazzi.graph("clear-hour-18", HeartStyle.CLEAR, HrFx(hourSel = 18, zoom = 18f / 24f to 19f / 24f))
    // compare with yesterday: the dashed day wipes in, the legend ends with it
    @Test fun broadcastCompare() = paparazzi.graph("a-compare-yesterday", HeartStyle.BROADCAST, HrFx(compare = ComparePick(CompareKind.YESTERDAY)))
    @Test fun clearCompare() = paparazzi.graph("clear-compare-yesterday", HeartStyle.CLEAR, HrFx(compare = ComparePick(CompareKind.YESTERDAY)))
    // the rich readout: snapped to a rise at rest, one line per lane
    @Test fun broadcastScrubRise() = paparazzi.graph("a-scrub-rise", HeartStyle.BROADCAST, HrFx(lanes = ALL, scrub = riseFrac()))
    @Test fun clearScrub() = paparazzi.graph("clear-scrub", HeartStyle.CLEAR, HrFx(scrub = 0.62f))
    // mid-motion: lanes drawing in with the pen
    @Test fun broadcastOpen() = paparazzi.graph("a-open-0350", HeartStyle.BROADCAST, HrFx(openMs = 350f, lanes = ALL))
}

/** 200 % text: the gutter labels cut with an ellipsis at 30 % of the width, the lanes keep their rows. */
class ClearHeartLanesLargeTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun broadcastLargeText() = paparazzi.graph("a-all-lanes-font-2", HeartStyle.BROADCAST, HrFx(lanes = ALL))
}

/**
 * JVM draw timings on this PC: one full draw pass of A Broadcast (the busiest: rail, tags, lanes, hour strip) for Day,
 * 7 days and 30 days by the minute, with every lane on against none, 40 passes after 10 to warm up, in Paparazzi's
 * renderer. Lanes draw in the same pass with the line: per pixel column for the line, bins of at least 3 dp for steps
 * and calories, runs for activity, sleep and places.
 */
class ClearHeartLanesSpeedTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    @Test fun lanesDrawPass() {
        val times = LinkedHashMap<String, Double>()
        paparazzi.snapshot("speed-lanes") {
            AirTheme(true) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock) {
                    val tm = rememberTextMeasurer(cacheSize = 200)
                    val c = air
                    val zones = CS.ui.zones
                    val c12 = remember { Clock12(true, SampleHeart.zone) }
                    val picks = listOf("Day" to HrPick(), "7 days" to HrPick(HrRange.D7), "30 days" to HrPick(HrRange.D30))
                    val views = remember { picks.map { (n, p) -> n to LanesShots.view(p) } }
                    val dens = androidx.compose.ui.platform.LocalDensity.current.density
                    val gutter = remember(tm) { LaneGeo.gutter(tm, Lane.entries.map { it.label } + listOf("Zones", "Zone 2 and up", "30 Nov", "Today"), dens) }
                    Canvas(Modifier.fillMaxWidth().height(640.dp).background(c.surface)) {
                        for ((n, v) in views) for ((ln, set) in listOf("all lanes" to ALL, "no lanes" to LaneSet(on = emptySet()))) {
                            val sh = HrShown().also { it.cur = v; it.pin = HrFx(lanes = set); it.openT = 1e9f }
                            val env = ProEnv(HeartStyle.BROADCAST, zones, c, tm, c12, SampleHeart.today, false, NoBeats, false, true, HrMode.LINE, set, gutter)
                            val p = ProPainter()
                            repeat(10) { p.paint(this, sh, env) }
                            val t0 = System.nanoTime()
                            repeat(40) { p.paint(this, sh, env) }
                            times["$n · $ln"] = (System.nanoTime() - t0) / 40 / 1e6
                        }
                        drawRect(c.surface)
                        val v = views.first().second
                        val sh = HrShown().also { it.cur = v; it.pin = HrFx(lanes = ALL); it.openT = 1e9f }
                        ProPainter().paint(this, sh, ProEnv(HeartStyle.BROADCAST, zones, c, tm, c12, SampleHeart.today, false, NoBeats, false, true, HrMode.LINE, ALL, gutter))
                    }
                }
            }
        }
        times.forEach { (k, ms) -> println("LANES DRAW %s: %.2f ms per pass (JVM, Paparazzi renderer, this PC)".format(k, ms)) }
        assertTrue(times.toString(), times.size == 6 && times.values.all { it < 80.0 })
    }
}
