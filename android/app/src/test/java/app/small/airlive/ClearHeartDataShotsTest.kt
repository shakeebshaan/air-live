package app.small.airlive

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import app.cash.paparazzi.Paparazzi
import org.junit.Rule
import org.junit.Test

/*
 * 4.2c renders: the heart graph's data cards (design/day-chart-data/HANDOFF.md 3-12) from made-up days (SampleHeart +
 * SampleLanes), light and dark: today, yesterday and 5 days (a long day is shown top and bottom), every card empty,
 * the Layers, Compare with, Note and Share sheets, the gap sheet, and 200 % text. Animations off (the settled frame).
 */

private object DataShots {
    val zone = SampleHeart.zone
    val now: Long = Sample.now.toEpochMilli()
    val c12 = Clock12(true, zone)
    val rests: Map<java.time.LocalDate, Int> = SampleHeart.days.rests()

    /** The view the card builds: the 4.1a view, the 4.2b extras, the 4.2c data. */
    fun view(p: HrPick, cmp: ComparePick = ComparePick()): HrView {
        val w = HrRanges.window(p, now, zone)
        val end = java.time.Instant.ofEpochMilli(w.toMs - 1).atZone(zone).toLocalDate()
        val v = HrLoad.view(p, now, zone, CS.ui.zones, SampleHeart::day, RestPick.pick(end, rests))
        v.pro = HrPro.extra(v, CS.ui.zones, zone, SampleHeart::day, rests)
        v.data = HrDataLoad.extra(v, CS.ui.zones, zone, SampleHeart::day, SampleHeart.days, rests, cmp, { c12.hm(it) }, null)
        return v
    }

    /** Today's view with every data feature empty (no lanes, no recovery, no distribution, no day numbers, no trends). */
    fun empty(): HrView = view(HrPick()).also {
        it.data = DataExtra(
            emptyList(), emptyList(), 0, null, emptyList(), emptyMap(), null, null, null, emptyMap(),
            emptyList(), emptyList(), null, null, emptyList(), null, emptyList(),
        )
    }
}

private fun Paparazzi.frame(name: String? = null, themes: List<Boolean> = listOf(false, true), body: @Composable BoxScope.() -> Unit) {
    for (dark in themes) snapshot((name?.let { "$it-" } ?: "") + if (dark) "dark" else "light") {
        AirTheme(dark) {
            CompositionLocalProvider(
                LocalStill provides true, LocalClock provides sampleClock, LocalDark provides dark, LocalHeartDays provides SampleHeart.days,
            ) {
                Box(Modifier.fillMaxSize().background(air.bg)) { body() }
            }
        }
    }
}

/** The cards as the graph card shows them; [scroll] = how far down the column is scrolled (a big number = the bottom). */
private fun Paparazzi.cards(v: HrView, scroll: Int = 0, themes: List<Boolean> = listOf(false, true)) = frame(null, themes) {
    val tm = rememberTextMeasurer()
    val c = air
    val shown = remember(v) { HrShown().also { it.cur = v; it.openT = 1e9f } }
    val h = remember { HrDataUi() }
    val e = ProEnv(HeartStyle.DEFAULT, CS.ui.zones, c, tm, DataShots.c12, SampleHeart.today, false, NoBeats, false, true)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState(scroll)).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        DataCards(CS.ui, shown, e, h)
    }
}

private fun Paparazzi.sheet(body: @Composable (HrDataUi) -> Unit) = frame {
    val h = remember { HrDataUi() }
    Sheet(visible = true, onClose = {}) { body(h) }
}

private const val BOTTOM = 100_000

class ClearHeartDataShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true)

    // the cards: today (top, middle, bottom), yesterday (top and bottom), 5 days, everything empty
    @Test fun today() = paparazzi.cards(DataShots.view(HrPick()))
    @Test fun todayMiddle() = paparazzi.cards(DataShots.view(HrPick()), 3_400)
    @Test fun todayLower() = paparazzi.cards(DataShots.view(HrPick()), BOTTOM)
    @Test fun yesterday() = paparazzi.cards(DataShots.view(HrPick(HrRange.DAY, back = 1)))
    @Test fun yesterdayLower() = paparazzi.cards(DataShots.view(HrPick(HrRange.DAY, back = 1)), BOTTOM)
    @Test fun fiveDays() = paparazzi.cards(DataShots.view(HrPick(HrRange.D5)))
    @Test fun empty() = paparazzi.cards(DataShots.empty())

    // the sheets
    @Test fun layers() = paparazzi.sheet { h -> LayersSheet(h) {} }
    @Test fun layersMoved() = paparazzi.sheet { h ->
        remember { h.lanes = LaneSet().toggle(Lane.HRV).move(Lane.HRV, -2).toggle(Lane.STEPS); 0 }
        LayersSheet(h) {}
    }
    @Test fun compare() {
        val v = DataShots.view(HrPick(), ComparePick(CompareKind.ACTIVE))
        paparazzi.sheet { h ->
            remember { h.compare = ComparePick(CompareKind.YESTERDAY); 0 }
            CompareSheet(h, SampleHeart.today, SampleHeart.today, SampleHeart.days.first(), v.data?.active) {}
        }
    }
    @Test fun noteNew() = paparazzi.sheet { h ->
        NoteSheet(h, SampleHeart.today.atTime(10, 50).atZone(DataShots.zone).toInstant().toEpochMilli(), null, DataShots.c12, SampleHeart.today) {}
    }
    @Test fun noteCustom() = paparazzi.sheet { h ->
        val at = SampleHeart.today.atTime(15, 5).atZone(DataShots.zone).toInstant().toEpochMilli()
        NoteSheet(h, at, HrNote(at, NoteKind.CUSTOM, "Long call"), DataShots.c12, SampleHeart.today) {}
    }
    @Test fun share() = paparazzi.sheet { h ->
        remember { h.rangeWords = "Today 00:00–19:30"; 0 }
        ShareSheet(1_141, h) {}
    }
    @Test fun gap() = paparazzi.sheet { _ ->
        val a = SampleHeart.today.atTime(15, 45).atZone(DataShots.zone).toInstant().toEpochMilli()
        InfoSheetContent(gapInfo(HrGap(a, a + 75 * 60_000L, GapWhy.BAND_OFF), DataShots.c12)) {}
    }
    @Test fun riseInfoSheet() = paparazzi.sheet { _ -> InfoSheetContent(riseInfo()) {} }
}

/** 200 % text: the cards' rows wrap and the values stay whole. */
class ClearHeartDataLargeTextShotsTest {
    @get:Rule
    val paparazzi = clearPaparazzi(tall = true, fontScale = 2f)

    @Test fun todayLargeText() = paparazzi.cards(DataShots.view(HrPick()), 0, listOf(false))
    @Test fun numbersLargeText() = paparazzi.cards(DataShots.view(HrPick()), 4_000, listOf(true))
}
