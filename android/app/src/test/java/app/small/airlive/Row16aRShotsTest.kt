package app.small.airlive

import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalConfiguration
import app.cash.paparazzi.DeviceConfig
import app.cash.paparazzi.Paparazzi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/*
 * Air Live 5.2 row 16a (heart graph redesign, user ask, 15 Dec: "Redesign this is not usable"): the Heart graph screen on a
 * 360 dp phone (the user's: 1164 x 2560 px = 360 x 792 dp) with a REAL-LIKE day (RealDaySample.kt: Health Connect readings every
 * few seconds with noise, the band off 40 minutes, asleep 05:48 to 12:06, sparse steps, live for the last 3 minutes,
 * now 14:18 on Tue 15 Dec). Font 1.0 and 1.3, CLEAR light and REDLINE, Broadcast style (the user's): no touch (Day), a minute
 * scrubbed at 10:30 (asleep), 6 h and 3 days; the other four styles once each; and a before / after pair from the same
 * data at their phone's size, font 1.3, REDLINE, 11:00 scrubbed, asleep (before = the layout before the redesign with the
 * 7 lanes the user had on, after = the new layout with the default lanes). Not 11:59 as on their screenshot: there the old layout
 * snaps 9 dp to the 12:47 rise and the pair would show two minutes; nothing snaps within an hour of 11:00.
 * The tall renders (the whole card) keep the screen height the layout reads at their phone's 792 dp.
 * Named Row16aR*: "Row16aShotsTest.kt" is the same file as row 16's Row16AShotsTest.kt on Windows (no case in names).
 */

private const val PHONE_H_DP = 792
private val ALL_LANES = LaneSet(on = Lane.entries.toSet())

/** 360 dp wide at the Pixel 5's density; [tall] = room for the whole card, else their phone's 792 dp. */
private fun realDevice(fontScale: Float, tall: Boolean): DeviceConfig {
    val d = DeviceConfig.PIXEL_5
    val px = d.density.dpiValue / 160f
    return d.copy(screenWidth = (360 * px).toInt(), screenHeight = if (tall) 4_600 else (PHONE_H_DP * px).toInt(), fontScale = fontScale)
}

private fun realPaparazzi(fontScale: Float, tall: Boolean = true) = Paparazzi(deviceConfig = realDevice(fontScale, tall), useDeviceResolution = true)

/** The Heart graph screen (Heart → Heart graph) with the real-like day, CLEAR light or REDLINE. */
private fun Paparazzi.realGraph(name: String, fx: HrFx, redline: Boolean, style: HeartStyle = HeartStyle.BROADCAST) {
    val st = RealDay.ui(style)
    val body = @Composable {
        // a tall frame still reads a phone's height (a plot sized from the screen stays their phone's size)
        val cfg = Configuration(LocalConfiguration.current).apply { screenHeightDp = PHONE_H_DP }
        CompositionLocalProvider(
            LocalConfiguration provides cfg,
            LocalStill provides true, LocalClock provides RealDay.clock, LocalBeats provides SampleBeats(sampleRr(st.bpm ?: 72)),
            LocalDark provides redline, LocalHeartDays provides RealDay.days, LocalHrFx provides fx.copy(style = style), LocalPulseAt provides 0.1f,
        ) { ClearApp(st, noop40, 1, listOf("heartgraph"), null, null) }
    }
    try {
        snapshot(name) { if (redline) AirTheme(true, look = AirLook.REDLINE) { body() } else AirTheme(false) { body() } }
    } finally { LookNow.look = AirLook.CLEAR }
}

private val DAY = HrFx(pick = HrPick(HrRange.DAY))
private val SCRUB_1030 = HrFx(pick = HrPick(HrRange.DAY), scrub = RealDay.dayAt(10, 30))
private val H6 = HrFx(pick = HrPick(HrRange.H6))
private val D3 = HrFx(pick = HrPick(HrRange.D3))
/** The pair: Day, 11:00 scrubbed (asleep, light sleep at 11:59 as on their screenshot is in the sample test). */
private val SCRUB_1100 = HrFx(pick = HrPick(HrRange.DAY), scrub = RealDay.dayAt(11, 0))

/** Font 1.0, the whole card. */
class Row16aRShotsTest {
    @get:Rule val paparazzi = realPaparazzi(1f)

    @Test fun dayClear() = paparazzi.realGraph("day-clear", DAY, false)
    @Test fun dayRedline() = paparazzi.realGraph("day-redline", DAY, true)
    @Test fun scrubClear() = paparazzi.realGraph("scrub-1030-clear", SCRUB_1030, false)
    @Test fun scrubRedline() = paparazzi.realGraph("scrub-1030-redline", SCRUB_1030, true)
    @Test fun sixHoursClear() = paparazzi.realGraph("6h-clear", H6, false)
    @Test fun sixHoursRedline() = paparazzi.realGraph("6h-redline", H6, true)
    @Test fun threeDaysClear() = paparazzi.realGraph("3d-clear", D3, false)
    @Test fun threeDaysRedline() = paparazzi.realGraph("3d-redline", D3, true)

    // the other four styles, skins over the same layout
    @Test fun styleClear() = paparazzi.realGraph("style-clear", DAY, false, HeartStyle.CLEAR)
    @Test fun styleFlight() = paparazzi.realGraph("style-flight", DAY, false, HeartStyle.FLIGHT)
    @Test fun styleTelemetry() = paparazzi.realGraph("style-telemetry", DAY, false, HeartStyle.TELEMETRY)
    @Test fun styleStudio() = paparazzi.realGraph("style-studio", DAY, false, HeartStyle.STUDIO)
}

/** Font 1.3, the whole card. */
class Row16aRBigShotsTest {
    @get:Rule val paparazzi = realPaparazzi(1.3f)

    @Test fun dayClear() = paparazzi.realGraph("day-clear-13", DAY, false)
    @Test fun dayRedline() = paparazzi.realGraph("day-redline-13", DAY, true)
    @Test fun scrubClear() = paparazzi.realGraph("scrub-1030-clear-13", SCRUB_1030, false)
    @Test fun scrubRedline() = paparazzi.realGraph("scrub-1030-redline-13", SCRUB_1030, true)
    @Test fun sixHoursClear() = paparazzi.realGraph("6h-clear-13", H6, false)
    @Test fun sixHoursRedline() = paparazzi.realGraph("6h-redline-13", H6, true)
    @Test fun threeDaysClear() = paparazzi.realGraph("3d-clear-13", D3, false)
    @Test fun threeDaysRedline() = paparazzi.realGraph("3d-redline-13", D3, true)
}

/** Their phone's size (360 x 792 dp), font 1.3, REDLINE: the before / after pair Small sends, and the screen as it opens. */
class Row16aRPhoneShotsTest {
    @get:Rule val paparazzi = realPaparazzi(1.3f, tall = false)

    @Test fun before() = paparazzi.realGraph("before-1100", SCRUB_1100.copy(oldLayout = true, lanes = ALL_LANES), true)
    @Test fun after() = paparazzi.realGraph("after-1100", SCRUB_1100, true)
    @Test fun opens() = paparazzi.realGraph("opens-day", DAY, true)
}

/** The real-like day is what the renders claim it is (no render). */
class Row16aRSampleTest {
    private val d = RealDay.today
    private val lanes = RealDay.lanes(d)!!
    private val day = RealDay.day(d)!!
    private val hc = RealDay.minutes(d)!!

    @Test fun asleepUntilNoonLightAt1159() {
        assertEquals(2, lanes.stageAt(RealDay.ms(11, 59)))
        assertTrue(lanes.asleepAt(RealDay.ms(10, 30)))
        assertTrue(lanes.asleepAt(RealDay.ms(6, 0)))
        assertTrue(!lanes.asleepAt(RealDay.ms(12, 30)))
        assertTrue(!lanes.asleepAt(RealDay.ms(4, 30)))
        // every stage of the night shows up
        assertEquals(setOf(0, 1, 2, 3), lanes.stages.map { it.stage }.toSet())
    }

    @Test fun bandOffFortyMinutes() {
        val off = day.gaps.filter { it.why == GapWhy.BAND_OFF }
        assertEquals(1, off.size)
        assertEquals(RealDay.ms(3, 5), off[0].fromMs)
        assertEquals(40L * 60_000L, off[0].toMs - off[0].fromMs)
    }

    @Test fun readingsEveryFewSecondsWithNoise() {
        val awake = (0 until 12 * 60 + 40).filter { hc.hr[it] > 0 && !lanes.asleepAt(RealDay.ms(0, 0) + it * 60_000L) }
        val asleep = (6 * 60 until 12 * 60).filter { hc.hr[it] > 0 }
        // before the walk: a reading every 4 to 9 s awake (7 to 15 a minute), every 10 to 15 s asleep (4 to 6)
        assertTrue(awake.all { hc.n!![it] in 6..16 })
        assertTrue(asleep.all { hc.n!![it] in 3..7 })
        // jagged minute means, a spread inside each minute
        val jump = awake.zipWithNext().filter { (a, b) -> b == a + 1 }.map { (a, b) -> kotlin.math.abs(hc.hr[b] - hc.hr[a]) }
        assertTrue("mean jump ${jump.average()}", jump.average() >= 1.0)
        assertTrue(awake.count { hc.hi!![it] - hc.lo!![it] >= 6 } > awake.size / 2)
        // asleep low, a walk near 120, a run into zone 3 (147 and up at the sample's zones)
        assertTrue(asleep.map { hc.hr[it] }.average() in 56.0..68.0)
        assertTrue((12 * 60 + 50 until 13 * 60 + 5).maxOf { hc.hr[it] } in 112..126)
        assertTrue((13 * 60 + 25 until 13 * 60 + 32).maxOf { hc.hr[it] } >= 150)
    }

    @Test fun stepsSparseNoneAsleep() {
        val steps = lanes.steps!!
        assertEquals(0, (5 * 60 + 48 until 12 * 60 + 6).sumOf { steps[it] })
        val awakeMin = (0 until 13 * 60 + 52).filter { !lanes.asleepAt(RealDay.ms(0, 0) + it * 60_000L) }
        assertTrue(awakeMin.count { steps[it] > 0 } < awakeMin.size / 4)
        assertTrue(lanes.stepsTotal in 3_000..9_000)
    }

    @Test fun liveOnlyTheLastThreeMinutes() {
        val live = (0 until day.minutes).filter { day.srcAt(it) == HrSrc.LIVE }
        assertEquals(listOf(855, 856, 857, 858), live)
        val notSynced = day.gaps.filter { it.why == GapWhy.NOT_SYNCED }
        assertEquals(listOf(RealDay.ms(13, 52)), notSynced.map { it.fromMs })
        assertEquals(180, RealDay.live3.count { it > 0 })
    }

    @Test fun everyRangeLoads() {
        val st = RealDay.ui()
        for (r in listOf(HrRange.DAY, HrRange.H6, HrRange.D3, HrRange.D7)) {
            val v = HrLoad.view(HrPick(r), RealDay.nowMs, RealDay.zone, st.zones, RealDay::day, RestPick.pick(d, RealDay.days.rests()), st.live3, RealDay.days.marks(), 0)
            v.data = HrDataLoad.extra(v, st.zones, RealDay.zone, RealDay::day, RealDay.days, RealDay.days.rests(), ComparePick(), { "" }, null)
            assertTrue("$r has readings", v.min.v.any { it > 0 })
            assertTrue("$r has lanes", v.data!!.lanes.isNotEmpty())
        }
    }
}
