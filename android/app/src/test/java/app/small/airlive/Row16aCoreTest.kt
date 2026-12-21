package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * 5.2 row 16a (user ask, 15 Dec, the Heart graph "not usable"): the redesigned graph's logic. The readout (the newest
 * reading, the minute under the finger, a gap's reason), the facts line (only values, skin never "−0.0"), the y axis
 * (round lines, 40 bpm or more), the x ticks (true hours, centred, never overlapping at font 1.3), the line's columns
 * (gaps over 10 minutes open), and point f: a band's sleep stage reads at its own instant on their clock.
 */
class Row16aCoreTest {
    private val ist: ZoneId = ZoneId.of("Asia/Kolkata")
    private val day: LocalDate = LocalDate.of(2026, 12, 15)
    private val midnight = day.atStartOfDay(ist).toInstant().toEpochMilli()
    private fun at(h: Int, m: Int): Long = ZonedDateTime.of(day.atTime(h, m), ist).toInstant().toEpochMilli()

    private fun view(vals: FloatArray, nowMs: Long, gaps: List<HrGap> = emptyList(), live: Set<Int> = emptySet()): HrView {
        val src = ByteArray(vals.size) { if (vals[it].isNaN()) 0 else if (it in live) HrSrc.LIVE.ordinal.toByte() else HrSrc.SYNCED.ordinal.toByte() }
        val s = HrSeries(midnight, 60_000L, vals, vals.copyOf(), vals.copyOf(), src, HrSeries.gapFlags(vals, 60_000L))
        val w = HrWindow(midnight, midnight + 1440 * 60_000L, listOf(day), 60_000L)
        return HrView(HrPick(HrRange.DAY), w, s, null, HrBins(midnight, 60_000L, FloatArray(0), FloatArray(0), FloatArray(0)), HrLoad.stats(s, null), gaps, emptyList(), null, nowMs)
    }

    private fun extra(lanes: List<DayLanes>) = DataExtra(
        lanes, emptyList(), 0, null, emptyList(), emptyMap(), null, null, null, emptyMap(),
        emptyList(), emptyList(), null, null, emptyList(), null, emptyList(),
    )

    // ------------------------------------------------------------------------------------------ the readout

    @Test fun noTouchReadsTheNewestReadingAsNow() {
        val v = FloatArray(1440) { Float.NaN }
        for (i in 600..858) v[i] = 70f + i % 7
        val now = at(14, 19)
        val r = HeartRead.latest(view(v, now, live = setOf(858)), Zones.of(35, 60))!!
        assertEquals((70 + 858 % 7), r.bpm)
        assertEquals(at(14, 18), r.atMs)
        assertTrue("fresh minute = now", r.now)
        assertEquals(HrSrc.LIVE, r.src)
        assertEquals("Band live", HeartRead.srcWords(r))
        // an hour later the same reading is no longer "now"
        assertFalse(HeartRead.latest(view(v, at(15, 30)), null)!!.now)
    }

    // sweep: "Now" only while the band is linked (a band that dropped reads its last minute's time), and every minute
    // but today's own carries its calendar weekday (a Monday that ends at 04:00 reads its last minute "Tue 03:59")
    @Test fun readTimeSaysNowOnlyWhileLinkedAndEachMinutesOwnWeekday() {
        val c12 = Clock12(true, ist)
        val fresh = HrRead(80, null, at(14, 18), HrSrc.LIVE, true)
        assertEquals("This minute", readTime(fresh, false, listOf(day), day, c12, live = true)) // 6.0 C-74
        assertEquals("14:18", readTime(fresh, false, listOf(day), day, c12, live = false))
        assertEquals("This minute", readTime(fresh.copy(src = HrSrc.SYNCED), false, listOf(day), day, c12, live = false))
        assertEquals("touched = that minute", "14:18", readTime(fresh, true, listOf(day), day, c12, live = true))
        val night = HrRead(60, null, at(3, 59), HrSrc.SYNCED, false)
        val mon = day.minusDays(1)
        assertEquals("Tue 03:59", readTime(night, false, listOf(mon), day, c12, live = true))
        assertEquals("Mon 10:30", readTime(HrRead(60, null, at(10, 30) - 86_400_000L, HrSrc.SYNCED, false), false, listOf(mon), day, c12, true))
        assertEquals("Wed 01:00", readTime(HrRead(60, null, at(1, 0) + 86_400_000L, HrSrc.SYNCED, false), false, listOf(day), day, c12, true))
        assertEquals("Tue 14:18", readTime(fresh, true, listOf(mon, day), day, c12, true))
    }

    @Test fun aTouchReadsThatMinuteWithItsZoneAndSource() {
        val v = FloatArray(1440) { Float.NaN }
        for (i in 0 until 1440) v[i] = 60f
        v[719] = 131f
        val z = Zones.of(35, 60)!!
        val r = HeartRead.at(view(v, at(23, 0)), at(11, 59) + 30_000L, z)
        assertEquals(131, r.bpm)
        assertEquals(at(11, 59), r.atMs)
        assertEquals(z.zoneOf(131), r.zone)
        assertFalse(r.now)
        assertEquals("Health Connect", HeartRead.srcWords(r))
    }

    @Test fun aTouchBetweenMinutesTakesTheNearestWithinTwo() {
        val v = FloatArray(1440) { Float.NaN }
        v[700] = 80f
        val r = HeartRead.at(view(v, at(23, 0)), at(11, 42), null)
        assertEquals(80, r.bpm)
        assertEquals(at(11, 40), r.atMs)
    }

    @Test fun aTouchInAGapSaysWhy() {
        val v = FloatArray(1440) { 70f }
        for (i in 780..830) v[i] = Float.NaN
        val g = HrGap(at(13, 0), at(13, 51), GapWhy.BAND_OFF)
        val r = HeartRead.at(view(v, at(23, 0), listOf(g)), at(13, 20), null)
        assertNull(r.bpm)
        assertEquals(GapWhy.BAND_OFF, r.gap)
        assertEquals("No reading · band off", HeartRead.srcWords(r))
    }

    // ------------------------------------------------------------------------------------------ the facts

    @Test fun skinNeverReadsNegativeZero() {
        assertEquals("±0.0", HeartRead.signed1(0.0))
        assertEquals("±0.0", HeartRead.signed1(-0.04))
        assertEquals("±0.0", HeartRead.signed1(0.049))
        assertEquals("−0.3", HeartRead.signed1(-0.3))
        assertEquals("+0.4", HeartRead.signed1(0.4))
    }

    @Test fun factsHoldOnlyValuesInOrder() {
        val steps = IntArray(1440).also { it[602] = 40; it[603] = 76 }
        val d = DayLanes(
            day, midnight, 1440, steps = steps,
            stages = listOf(StageRun(at(0, 40), at(11, 50), 2)),
            night = NightVals(at(0, 40), at(11, 50), 96.04, 14.2, -0.02),
            hrvNight = 52.4,
        )
        val f = HeartRead.facts(extra(listOf(d)), at(10, 3), true)
        assertEquals(listOf("116 steps in 5 min", "Light sleep", "HRV 52 ms", "SpO2 96.0 %", "14.2 breaths/min", "skin ±0.0 °C"), f)
        // awake, no steps, no night: nothing at all (the line shows its hint instead)
        assertTrue(HeartRead.facts(extra(listOf(d)), at(14, 0), true).isEmpty())
        assertTrue(HeartRead.facts(null, at(14, 0), true).isEmpty())
    }

    /** Point f: a stage the band recorded at 06:29 UTC reads at 11:59 on their clock (its own instant), never moved. */
    @Test fun aSleepStageReadsAtItsOwnInstant() {
        val row = HcRow(Kind.LIGHT, "fitbit", Instant.parse("2026-12-15T06:29:00Z"), Instant.parse("2026-12-15T06:31:00Z"), 2.0)
        val runs = Lanes.stages(listOf(row))
        val d = DayLanes(day, midnight, 1440, stages = runs)
        assertEquals(listOf("Light sleep"), HeartRead.facts(extra(listOf(d)), at(11, 59), true))
        // not at 06:29 on their clock, nor at 11:59 UTC
        assertTrue(HeartRead.facts(extra(listOf(d)), at(6, 29), true).isEmpty())
        assertTrue(HeartRead.facts(extra(listOf(d)), Instant.parse("2026-12-15T11:59:00Z").toEpochMilli(), true).isEmpty())
    }

    // ------------------------------------------------------------------------------------------ the y axis

    @Test fun yAxisSpansFortyWithRoundLines() {
        val a = HeartRead.yAxis(58f, 72f)
        assertTrue("span ${a.hi - a.lo}", a.hi - a.lo >= HeartRead.MIN_SPAN)
        assertTrue(a.lines.size in 3..6)
        assertTrue(a.lo <= 53 && a.hi >= 77)
        a.lines.forEach { assertEquals(0, it % a.step) }
        assertTrue(a.step % 5 == 0)
        val b = HeartRead.yAxis(48f, 168f)
        assertTrue(b.lo <= 43 && b.hi >= 173)
        assertTrue(b.lines.size in 3..6)
        val none = HeartRead.yAxis(null, null)
        assertTrue(none.lines.size in 3..6)
    }

    // ------------------------------------------------------------------------------------------ the x ticks

    /** Labels as wide as their characters at [px] px each (a font-1.3 secondary digit is about 11 px at 420 dpi). */
    private fun ticks(a: Long, b: Long, w: Float, short: Boolean, px: Float, multi: Boolean = false): List<HrXTick> {
        val inset = (if (multi) 3 else if (short) 2 else 5) * px / 2f + 6f
        return HeartRead.xTicks(a.toDouble(), b.toDouble(), inset, w - inset, w, ist, short, multi, 22f, 48 * 2.625f) { it.length * px }
    }

    private fun assertNoOverlap(t: List<HrXTick>, px: Float, w: Float) {
        val lab = t.filter { it.label != null }
        for (i in 1 until lab.size) {
            val r0 = lab[i - 1].x + lab[i - 1].label!!.length * px / 2f
            val l1 = lab[i].x - lab[i].label!!.length * px / 2f
            assertTrue("${lab[i - 1].label} and ${lab[i].label} overlap", l1 - r0 >= 22f)
        }
        lab.forEach { assertTrue(it.x - it.label!!.length * px / 2f >= 0f && it.x + it.label.length * px / 2f <= w) }
    }

    @Test fun dayTicksSitOnTrueHoursWithoutOverlapAtLargeText() {
        val w = 360 * 2.625f - 2 * 16 * 2.625f   // a 360 dp phone at 420 dpi, card margins off
        val px = 11f * 1.3f
        val t = ticks(midnight, midnight + 86_400_000L, w, true, px)
        assertEquals(listOf("0", "6", "12", "18", "24"), t.mapNotNull { it.label })
        assertNoOverlap(t, px, w)
        // each label sits under its own hour: x proportional to the time
        val inset = 2 * px / 2f + 6f
        t.forEach { assertEquals(inset + (it.ms - midnight) / 86_400_000f * (w - 2 * inset), it.x, 0.5f) }
        t.forEach { assertEquals(0, Instant.ofEpochMilli(it.ms).atZone(ist).minute) }
    }

    @Test fun dayTicksAtNormalTextReadAsClockTimes() {
        val w = 328 * 2.625f
        val px = 11f
        val t = ticks(midnight, midnight + 86_400_000L, w, false, px)
        val labs = t.mapNotNull { it.label }
        assertTrue(labs.toString(), labs.containsAll(listOf("06:00", "12:00", "18:00")))
        assertEquals("24:00", labs.last())
        assertNoOverlap(t, px, w)
    }

    @Test fun sixHourTicksAreOnTheHour() {
        val w = 328 * 2.625f
        val px = 11f * 1.3f
        val t = ticks(at(8, 18), at(14, 18), w, true, px)
        assertTrue(t.isNotEmpty())
        t.forEach { assertEquals(0, Instant.ofEpochMilli(it.ms).atZone(ist).minute) }
        assertNoOverlap(t, px, w)
    }

    @Test fun threeDayTicksNameTheDays() {
        val w = 328 * 2.625f
        val px = 11f * 1.3f
        val t = ticks(midnight - 2 * 86_400_000L, midnight + 86_400_000L, w, true, px, multi = true)
        val labs = t.mapNotNull { it.label }
        assertTrue(labs.toString(), labs.any { it == "Sun" } && labs.any { it == "Mon" })
        assertNoOverlap(t, px, w)
    }

    // ------------------------------------------------------------------------------------------ the line's columns

    @Test fun columnsJoinShortHolesAndOpenLongGaps() {
        val v = FloatArray(120) { 70f }
        for (i in 20..27) v[i] = Float.NaN     // 8 minutes: joined
        for (i in 60..75) v[i] = Float.NaN     // 16 minutes: a gap
        val s = HrSeries(0L, 60_000L, v, v.copyOf(), v.copyOf(), ByteArray(120) { 2 }, HrSeries.gapFlags(v, 60_000L))
        val c = HeartRead.Cols().build(s, 0.0, 120 * 60_000.0, 120)
        assertTrue(c.join[28])
        assertFalse(c.join[76])
        assertEquals(70f, c.mean[10], 0.001f)
        assertTrue(c.mean[22].isNaN())
        // fewer columns than minutes: each column is the mean of its minutes
        val w = FloatArray(4) { 60f + 10 * it }
        val s2 = HrSeries(0L, 60_000L, w, w.copyOf(), w.copyOf(), ByteArray(4) { 2 }, HrSeries.gapFlags(w, 60_000L))
        val c2 = HeartRead.Cols().build(s2, 0.0, 4 * 60_000.0, 2)
        assertEquals(65f, c2.mean[0], 0.001f)
        assertEquals(85f, c2.mean[1], 0.001f)
        assertEquals(60f, c2.lo[0], 0.001f)
        assertEquals(90f, c2.hi[1], 0.001f)
    }

    // ------------------------------------------------------------------------------------------ the layout switch

    @Test fun theNewLayoutDrawsEveryLineViewButTheBeforeRenderAndTheFold() {
        assertTrue(readLayout(null, HrMode.LINE, false, 1))
        assertTrue(readLayout(null, HrMode.LINE, true, 1))
        assertFalse(readLayout(null, HrMode.LINE, true, 3))
        assertTrue(readLayout(null, HrMode.LINE, false, 3))
        assertFalse(readLayout(null, HrMode.HEAT, false, 30))
        assertFalse(readLayout(null, HrMode.RANGES, false, 7))
        assertFalse(readLayout(HrFx(oldLayout = true), HrMode.LINE, false, 1))
        assertNotNull(HrFx().oldLayout)
    }
}
