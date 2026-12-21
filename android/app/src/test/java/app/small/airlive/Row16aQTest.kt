package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 5.2 row 16a fork Q (user ask, 15 Dec, the heart graph "not usable"): the range chips fill the width in as few rows as fit
 * (no scrolling row, no "5 D" cut at the edge), skin temperature never reads "−0.0", two lanes by default (Steps and
 * Sleep) with a lanes line kept before 5.2 read once as that default, and the source key in the Layers sheet.
 */
class Row16aQTest {

    // ------------------------------------------------------------------ range chips: the rows

    /**
     * The chips' natural widths in dp at font 1.3 in CLEAR (Inter 14 sp label plus 6 dp padding a side), as Paparazzi
     * measured them (Row16aQShotsTest checks the real ones in both looks).
     */
    private val at13 = listOf(61f, 36f, 40f, 47f, 71f, 71f, 70f, 83f, 80f)

    @Test fun nineChipsTakeTwoRowsOnA360DpPhoneAtFont13() {
        val avail = 360f - 2 * 16f
        val rows = RangeRows.split(at13, avail, RangePickerGeo.GAP_DP)
        assertEquals(2, rows.size)
        // the rows hold every chip once, in order
        assertEquals((0 until 9).toList(), rows.flatMap { it.toList() })
        // the even split: 3 min, 1 h, 6 h, Day, 3 days | 5 days, 7 days, 30 days, Custom
        assertEquals(listOf(0..4, 5..8), rows)
        for (r in rows) {
            val ws = RangeRows.widths(at13, r, avail, RangePickerGeo.GAP_DP)
            // every chip at least its word's width, and the row exactly fills the width
            r.forEachIndexed { k, i -> assertTrue("chip $i ${ws[k]} < ${at13[i]}", ws[k] >= at13[i] - 0.01f) }
            assertEquals(avail, ws.sum() + RangePickerGeo.GAP_DP * (r.count() - 1), 0.5f)
        }
    }

    @Test fun aWideScreenTakesOneRowAndABigFontMore() {
        assertEquals(listOf(0..8), RangeRows.split(at13, 700f, 6f))
        // font 2: every chip half as wide again: more rows on a 360 dp phone (four), none cut
        val at2 = at13.map { it * 2f / 1.3f }
        val rows = RangeRows.split(at2, 328f, 6f)
        assertEquals(4, rows.size)
        for (r in rows) assertTrue(r.sumOf { at2[it].toDouble() } + 6.0 * (r.count() - 1) <= 328.5)
    }

    @Test fun aChipWiderThanTheRowGetsItsOwnRow() {
        val rows = RangeRows.split(listOf(40f, 500f, 40f), 300f, 6f)
        assertEquals(listOf(0..0, 1..1, 2..2), rows)
        assertEquals(listOf(300f), RangeRows.widths(listOf(40f, 500f, 40f), 1..1, 300f, 6f))
    }

    @Test fun equalWidthsWhenTheWidestWordFitsThem() {
        val ws = RangeRows.widths(listOf(52f, 36f, 36f, 41f), 0..3, 328f, 6f)
        assertEquals(1, ws.toSet().size)
        assertEquals((328f - 18f) / 4f, ws.first(), 0.01f)
    }

    @Test fun talkBackReadsWholeWords() {
        assertEquals("3 minutes", HrRange.LIVE.said)
        assertEquals("1 hour", HrRange.H1.said)
        assertEquals("6 hours", HrRange.H6.said)
        assertEquals("Custom dates", HrRange.CUSTOM.said)
        // the chips keep their words (Heart's own range pills use them too)
        assertEquals(listOf("3 min", "1 h", "6 h", "Day", "3 days", "5 days", "7 days", "30 days", "Custom"), HrRange.entries.map { it.chip })
        for (r in HrRange.entries) assertTrue(r.said.length >= r.chip.length)
    }

    // ------------------------------------------------------------------ skin: never "−0.0"

    @Test fun skinNeverReadsNegativeZero() {
        assertEquals("±0.0", HeartRead.signed1(-0.03))
        assertEquals("±0.0", HeartRead.signed1(-0.0))
        assertEquals("±0.0", HeartRead.signed1(0.04))
        assertEquals("−0.3", HeartRead.signed1(-0.3))
        assertEquals("+0.4", HeartRead.signed1(0.4))
        // the Night lane's scrub line itself (LanePainter needs the Android graphics): Row16aQShotsTest.nightLineSkinZero
    }

    @Test fun numbersThatRoundToZeroCarryNoSign() {
        assertEquals("0.0", Fmt.num(-0.04, 1))
        assertEquals("0.0", Fmt.num(-0.0, 1))
        assertEquals("0.00", Fmt.num(-0.004, 2))
        assertEquals("−0.1", Fmt.num(-0.06, 1))
        assertEquals("−1,234.5", Fmt.num(-1234.5, 1))
        assertEquals("0", Fmt.num(-0.4))
        // a usual range of skin temperature (Sleep's rows) never starts "−0.0"
        assertEquals("0.0–0.3", Fmt.range(-0.02, 0.3, 1))
    }

    // ------------------------------------------------------------------ lanes: two by default, reset once

    @Test fun twoLanesByDefault() {
        assertEquals(setOf(Lane.STEPS, Lane.SLEEP), Lane.DEFAULT_ON)
        assertEquals(listOf(Lane.STEPS, Lane.SLEEP), LaneSet().shown)
        assertTrue(LaneSet().line().startsWith(LaneSet.VERSION + ";"))
    }

    @Test fun aLanesLineKeptBefore52IsReadOnceAsTheNewDefault() {
        // their phone: seven lanes on (the 4.2c line has no version)
        val old = "ACTIVITY+;STEPS+;SLEEP+;HRV+;CALORIES+;PLACES+;NIGHT+"
        assertEquals(listOf(Lane.STEPS, Lane.SLEEP), LaneSet.parse(old).shown)
        // a lane order the user chose stays
        val moved = LaneSet.parse("SLEEP+;NIGHT+;STEPS-;ACTIVITY+;HRV-;CALORIES-;PLACES-")
        assertEquals(listOf(Lane.SLEEP, Lane.NIGHT, Lane.STEPS), moved.order.take(3))
        assertEquals(listOf(Lane.SLEEP, Lane.STEPS), moved.shown)
        // the whole settings line: an old one reads as two lanes
        val oldSettings = AppSettings().line().split(',').toMutableList().also { it[14] = old }.joinToString(",")
        assertEquals(LaneSet(), AppSettings.parse(oldSettings).lanes)
    }

    @Test fun aChoiceMadeAfterThatIsKept() {
        // after the reset the user turns HRV back on and Steps off: the next start reads exactly that
        val now = LaneSet.parse("ACTIVITY+;STEPS+;SLEEP+;HRV+;CALORIES+;PLACES+;NIGHT+").toggle(Lane.HRV).toggle(Lane.STEPS)
        assertEquals(listOf(Lane.SLEEP, Lane.HRV), now.shown)
        val back = LaneSet.parse(now.line())
        assertEquals(now, back)
        val s = AppSettings(lanes = now)
        assertEquals(now, AppSettings.parse(s.line()).lanes)
        assertEquals(now, AppSettings().with(SettingCmd.SetLanes(now)).lanes)
        // all off stays all off (not read as "nothing kept")
        val none = LaneSet(on = emptySet())
        assertEquals(none, LaneSet.parse(none.line()))
    }
}
