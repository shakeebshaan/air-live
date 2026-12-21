package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/*
 * 5.2 row 16a fork Q renders, 360 dp wide at font 1.3 (their phone's width; user ask, 15 Dec: "5 D" cut at the right edge):
 * the range chips in CLEAR (light, Clear and pro colours) and REDLINE, Day and 5 days selected, each checked by
 * measuring its words (every chip whole, two rows); the Heart graph screen's top in both looks; the Layers sheet with
 * two lanes on and the source key under the lanes. Animations off.
 */

private fun narrow13(tall: Boolean): DeviceConfig {
    val d = DeviceConfig.PIXEL_5
    return d.copy(screenWidth = 360 * d.density.dpiValue / 160, screenHeight = if (tall) 4_600 else 2_340, fontScale = 1.3f)
}

/** One frame in CLEAR (light) or REDLINE (dark); the look goes back to CLEAR after, as redShot does. */
private fun Paparazzi.look(name: String, red: Boolean, body: @Composable BoxScope.() -> Unit) {
    try {
        snapshot(name) {
            AirTheme(red, look = if (red) AirLook.REDLINE else AirLook.CLEAR) {
                CompositionLocalProvider(LocalStill provides true, LocalClock provides sampleClock, LocalDark provides red, LocalHeartDays provides SampleHeart.days) {
                    Box(Modifier.fillMaxSize().background(air.bg)) { body() }
                }
            }
        }
    } finally { LookNow.look = AirLook.CLEAR }
}

/** The chips at the screen's side margins, with every chip's words measured against the width it got. */
@Composable
private fun Chips(sel: HrRange, pro: Boolean) {
    val tm = rememberTextMeasurer()
    val d = LocalDensity.current
    val avail = 360f - 2 * Space.side.value
    // each chip's natural width in dp at this font scale: its words in the label style plus the padding a side
    val natural = HrRange.entries.map { r ->
        val shown = if (Caps.on(AirType.label)) Caps.up(r.chip) else r.chip
        with(d) { tm.measure(shown, AirType.label).size.width.toDp().value } + 2 * RangePickerGeo.padDp(LookNow.redline)
    }
    val rows = RangeRows.split(natural, avail, RangePickerGeo.GAP_DP)
    assertTrue("${rows.size} rows at font ${d.fontScale}: $natural", rows.size <= 2)
    for (r in rows) RangeRows.widths(natural, r, avail, RangePickerGeo.GAP_DP).forEachIndexed { k, w ->
        val i = r.first + k
        assertTrue("${HrRange.entries[i].chip} gets $w dp of ${natural[i]}", w >= natural[i] - 0.01f)
    }
    Column(Modifier.padding(horizontal = Space.side).padding(top = 16.dp)) {
        val fill = if (pro) air.accentC else air.series
        val on = if (pro) air.onAccentC else air.bg
        RangePicker(sel, fill, on, pro) {}
        Spacer(Modifier.height(24.dp))
        // the other selection, so both rows show a selected chip once
        RangePicker(if (sel == HrRange.DAY) HrRange.D5 else HrRange.DAY, fill, on, pro) {}
    }
}

class Row16aQShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = narrow13(tall = false), useDeviceResolution = true)

    @Test fun chipsClearLight() = paparazzi.look("chips-clear-light", false) { Chips(HrRange.DAY, pro = false) }
    @Test fun chipsProLight() = paparazzi.look("chips-pro-light", false) { Chips(HrRange.DAY, pro = true) }
    @Test fun chipsRedline() = paparazzi.look("chips-redline", true) { Chips(HrRange.DAY, pro = true) }

    // the screen as the user opens it (Day, Broadcast): the chips above the card
    @Test fun heartGraphTopClear() = paparazzi.clearShot("heart-graph-top-light", false, CS.ui, tab = 1, stack = listOf("heartgraph"))
    @Test fun heartGraphTopRedline() = paparazzi.redShot("heart-graph-top-redline", tab = 1, stack = listOf("heartgraph"))

    /** The Night lane's line under a scrubbed minute (their phone, 15 Dec: "skin −0.0 °C"): ±0.0 now, checked and drawn. */
    @Test fun nightLineSkinZero() = paparazzi.look("night-line-skin-zero", true) {
        val zone = java.time.ZoneId.of("Asia/Kolkata")
        val day = java.time.LocalDate.of(2026, 12, 15)
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val lanes = remember { LanePainter() }
        fun line(skin: Double): String {
            val d = DayLanes(day, start, 1440, night = NightVals(start, start + 7 * 3_600_000L, null, 18.6, skin))
            val data = DataExtra(
                listOf(d), emptyList(), 0, null, emptyList(), emptyMap(), null, null, null, emptyMap(),
                emptyList(), emptyList(), null, null, emptyList(), null, emptyList(),
            )
            return lanes.laneLines(data, listOf(Lane.NIGHT), start + 3 * 3_600_000L, true).single()
        }
        val lines = listOf(-0.02, 0.0, -0.049, -0.4, 0.3).map { line(it) }
        org.junit.Assert.assertEquals("18.6 breaths/min · skin ±0.0 °C", lines[0])
        org.junit.Assert.assertEquals("18.6 breaths/min · skin ±0.0 °C", lines[1])
        org.junit.Assert.assertEquals("18.6 breaths/min · skin ±0.0 °C", lines[2])
        org.junit.Assert.assertEquals("18.6 breaths/min · skin −0.4 °C", lines[3])
        org.junit.Assert.assertEquals("18.6 breaths/min · skin +0.3 °C", lines[4])
        Column(Modifier.padding(horizontal = Space.side).padding(top = 16.dp)) { lines.forEach { T(it, AirType.body) } }
    }
}

class Row16aQSheetShotsTest {
    @get:Rule val paparazzi = Paparazzi(deviceConfig = narrow13(tall = true), useDeviceResolution = true)

    private fun layers(name: String, red: Boolean) = paparazzi.look(name, red) {
        val h = remember { HrDataUi() }
        Sheet(visible = true, onClose = {}) { LayersSheet(h) {} }
    }

    @Test fun layersClear() = layers("layers-light", false)
    @Test fun layersRedline() = layers("layers-redline", true)
}
