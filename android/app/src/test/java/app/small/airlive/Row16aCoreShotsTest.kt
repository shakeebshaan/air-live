package app.small.airlive

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 5.2 row 16a: the Share button's picture of the redesigned heart graph (readPng): the title, the plot with its x axis
 * and the two default lanes, the same painter as the screen. A day with sleep until noon, a walk and a run.
 */
class Row16aCoreShotsTest {
    @get:Rule val paparazzi = clearPaparazzi()

    private val ist: ZoneId = ZoneId.of("Asia/Kolkata")
    private val day: LocalDate = LocalDate.of(2026, 12, 15)
    private val midnight = day.atStartOfDay(ist).toInstant().toEpochMilli()
    private fun at(h: Int, m: Int): Long = ZonedDateTime.of(day.atTime(h, m), ist).toInstant().toEpochMilli()

    private fun view(): HrView {
        val n = 1440
        val v = FloatArray(n) { m ->
            when {
                m > 14 * 60 + 18 -> Float.NaN
                m in 400..440 -> Float.NaN                                   // band off 41 minutes
                m < 12 * 60 -> 58f + 6f * kotlin.math.sin(m / 37f) + (m % 7)  // asleep
                m in 13 * 60..13 * 60 + 25 -> 120f + (m - 13 * 60) * 1.6f      // a run into the zones
                else -> 78f + 8f * kotlin.math.sin(m / 23f) + (m % 5)
            }
        }
        val src = ByteArray(n) { if (v[it].isNaN()) 0 else HrSrc.SYNCED.ordinal.toByte() }
        val s = HrSeries(midnight, 60_000L, v, FloatArray(n) { v[it] - 3f }, FloatArray(n) { v[it] + 3f }, src, HrSeries.gapFlags(v, 60_000L))
        val w = HrWindow(midnight, midnight + n * 60_000L, listOf(day), 60_000L)
        val hv = HrView(HrPick(HrRange.DAY), w, s, null, HrBins(midnight, 60_000L, FloatArray(0), FloatArray(0), FloatArray(0)), HrLoad.stats(s, Zones.of(35, 60)),
            listOf(HrGap(at(6, 40), at(7, 21), GapWhy.BAND_OFF)), emptyList(), null, at(14, 19))
        val steps = IntArray(n).also { for (m in 12 * 60 + 30 until 13 * 60 + 25) it[m] = 90 }
        val lanes = DayLanes(day, midnight, n, steps = steps, stages = listOf(
            StageRun(at(0, 40), at(2, 10), 2), StageRun(at(2, 10), at(3, 30), 3), StageRun(at(3, 30), at(4, 20), 1),
            StageRun(at(4, 20), at(4, 35), 0), StageRun(at(4, 35), at(9, 0), 2), StageRun(at(9, 0), at(10, 10), 1), StageRun(at(10, 10), at(11, 50), 2),
        ))
        hv.data = DataExtra(
            listOf(lanes), emptyList(), 0, null, emptyList(), emptyMap(), null, null, null, emptyMap(),
            emptyList(), emptyList(), null, null, emptyList(), null, emptyList(),
        )
        return hv
    }

    @Test fun sharePicture() = paparazzi.snapshot("share-picture") {
        AirTheme(false) {
            val tm = rememberTextMeasurer()
            val density = LocalDensity.current
            val png = remember {
                val sh = HrShown().also { it.cur = view(); it.pin = HrFx(); it.openT = 1e9f }
                val e = ProEnv(HeartStyle.BROADCAST, Zones.of(35, 60), LightAir, tm, Clock12(true, ist), day, false, SampleBeats(sampleRr(72)), false, true,
                    lanes = LaneSet())
                readPng(sh, e, (328 * density.density).toInt(), density, "Today · Tue 15 Dec", LightAir.series)
            }
            assertTrue("a picture", png != null && png.size > 1000)
            val bmp = BitmapFactory.decodeByteArray(png, 0, png!!.size).asImageBitmap()
            Image(bmp, null, Modifier.fillMaxWidth(), contentScale = ContentScale.FillWidth)
        }
    }
}
