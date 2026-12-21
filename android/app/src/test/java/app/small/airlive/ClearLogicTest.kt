package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 4.0 CLEAR logic off the phone: the formats of DESIGN.md 2, tones, chart ticks, a number's views and compare line. */
class ClearLogicTest {

    @Test fun formatsFollowTheTable() {
        assertEquals("47\u00A0min", Fmt.dur(47))
        assertEquals("6\u00A0h\u00A027\u00A0m", Fmt.dur(387))
        assertEquals("06:18", Fmt.clock(6 * 60 + 18))
        assertEquals("Mon 16 Nov", Fmt.date(LocalDate.of(2026, 11, 16), LocalDate.of(2026, 12, 8)))
        assertEquals("Fri 18 Jul 2025", Fmt.date(LocalDate.of(2025, 7, 18), LocalDate.of(2026, 12, 8)))
        assertEquals("9,284", Fmt.count(9284))
        assertEquals("58 bpm", Fmt.bpm(58))
        assertEquals("6.9 km", Fmt.dist(6930.0))
        assertEquals("640 m", Fmt.dist(640.0))
        assertEquals("6:50 /km", Fmt.pace(410.0))
        assertEquals("2,140 kcal", Fmt.kcal(2140))
        assertEquals("81.6 kg", Fmt.kg(81.6))
        assertEquals("61\u202F%", Fmt.pct(61)) // round 6 C-149: narrow no-break space
        assertEquals("55–61", Fmt.range(55, 61))
        assertEquals("−0.2 kg", Fmt.change(-0.2, 1, "kg"))
        assertEquals("+3 bpm", Fmt.change(3.0, 0, "bpm"))
    }

    @Test fun vsUsualLine() {
        assertEquals("normal for you (55–61)", Fmt.vsUsual(58.0, 55.0, 61.0))
        assertEquals("4 above your usual (74–84)", Fmt.vsUsual(88.0, 74.0, 84.0))
        assertEquals("3 bpm below your usual (55–61)", Fmt.vsUsual(52.0, 55.0, 61.0, "bpm"))
    }

    @Test fun tonesSayWhichWayIsBetter() {
        assertEquals(Tone.GOOD, toneOf(58.0, 55.0, 61.0, false))
        assertEquals("Normal", toneWord(58.0, 55.0, 61.0, false))
        assertEquals(Tone.WATCH, toneOf(66.0, 55.0, 61.0, false)) // resting heart above usual: watch
        assertEquals(Tone.GOOD, toneOf(52.0, 55.0, 61.0, false))
        assertEquals("Good", toneWord(52.0, 55.0, 61.0, false))
        assertEquals(Tone.NEUTRAL, toneOf(80.0, 70.0, 75.0, null)) // weight: neither way is better
        assertEquals("Higher", toneWord(80.0, 70.0, 75.0, null))
    }

    @Test fun chartTicksAreRoundAndCoverTheData() {
        val t = niceTicks(53.2, 62.7)
        assertTrue(t.size in 3..6)
        assertTrue(t.first() <= 53.2 && t.last() >= 62.7)
        t.forEach { assertEquals(0.0, it % 1.0, 1e-9) }
        val big = niceTicks(0.0, 14_210.0)
        assertTrue(big.first() == 0.0 && big.last() >= 14_210.0 && big.size <= 6)
    }

    @Test fun numbersAreWrittenTheSameEverywhere() {
        assertEquals("6\u00A0h\u00A027\u00A0m" to "", numText(Metrics.byKey.getValue("sleep"), 387 / 60.0))
        assertEquals("58" to "bpm", numText(Metrics.byKey.getValue("rest"), 58.2))
        assertEquals("9,284" to "steps", numText(Metrics.byKey.getValue("steps"), 9284.0))
        assertEquals("+0.3" to "°C", numText(Metrics.byKey.getValue("skin"), 0.3))
        assertEquals("1\u00A0h\u00A020\u00A0m" to "", numText(Metrics.byKey.getValue("debt"), 80.0))
    }

    @Test fun thirtyDaysKeepGapsAndMarkBestAndHardest() {
        val def = Metrics.byKey.getValue("rest")
        val first = LocalDate.of(2026, 1, 1)
        val v = DoubleArray(60) { if (it == 50) Double.NaN else 58.0 + (it % 5) }
        v[40] = 52.0; v[45] = 66.0
        val d = SeriesData(def, first, v)
        val view = buildView(d, 1, 59, 0, emptyList(), emptyList())
        assertEquals(30, view.chart.values.size)
        assertNull(view.chart.values[20]) // day 50: a gap stays a gap
        assertEquals(ChartKind.LINE, view.chart.kind)
        assertEquals(listOf(15 to "Highest", 10 to "Lowest"), view.chart.marks) // round 5 P-83: named by the value
        assertTrue(view.chart.summary.contains("Lowest 52"))
        assertEquals(LocalDate.of(2026, 3, 1), view.dates.last())
    }

    @Test fun countsAreBarsWithTheGoal() {
        val d = SeriesData(Metrics.byKey.getValue("steps"), LocalDate.of(2026, 1, 1), DoubleArray(10) { 8000.0 + it * 300 })
        val view = buildView(d, 0, 9, 0, emptyList(), emptyList())
        assertEquals(ChartKind.BARS, view.chart.kind)
        assertEquals(10_000.0, view.chart.goal!!, 0.0)
        assertEquals("Goal 10,000", view.chart.goalLabel)
    }

    @Test fun compareSaysBetterOrWorse() {
        val rest = Metrics.byKey.getValue("rest")
        assertEquals("On average 2 bpm lower than a year earlier: better.", compareLine(rest, listOf(56.0, 58.0), listOf(58.0, 60.0), 2))
        assertEquals("On average the same as the period before.", compareLine(rest, listOf(58.0), listOf(58.2), 1))
        assertEquals("No days to compare with a year earlier.", compareLine(rest, listOf(58.0), listOf(null), 2))
    }

    @Test fun yearAndAllMergeIntoWeeksAndMonths() {
        val d = SeriesData(Metrics.byKey.getValue("rest"), LocalDate.of(2024, 1, 1), DoubleArray(800) { 58.0 + (it % 7) })
        val months = Rollups.of(d, Level.MONTH)
        val view = buildView(d, 4, 799, 0, Rollups.of(d, Level.WEEK), months)
        assertEquals(ChartKind.RANGE, view.chart.kind)
        assertEquals(months.size, view.chart.values.size)
        assertTrue(view.chart.lows!!.zip(view.chart.highs!!).all { (lo, hi) -> lo!! <= hi!! })
    }

    @Test fun zoneRangesTileTheReserve() {
        val z = Zones(35, 58)
        for (i in 1..4) assertEquals(z.rangeOf(i).last + 1, z.rangeOf(i + 1).first)
        assertEquals(z.max, z.rangeOf(5).last)
    }
}
