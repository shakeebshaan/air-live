package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * 5.2 row 15 (B12, V10 part 3): the day's end is on (Flags.DAY_END), and the band's 10-minute step blocks and today's heart
 * minutes follow it too: counted from the midnight of the day you lived (an index still reads as its clock time), the
 * blocks before the day's end are the day before's, the day runs on past 24:00 to its end. Each seam at 04:00 and at
 * midnight (exactly as before), in a fixed zone, at 02:30 on the night after (the hour the day's end is for). Made-up numbers.
 */
class V10BlocksTest {
    @After fun midnightAgain() { DayClock.endMin = 0 }

    private val utc: ZoneId = ZoneOffset.UTC
    private val d: LocalDate = LocalDate.of(2026, 3, 10)
    private val band = "com.fitbit.FitbitMobile"
    private fun inst(date: LocalDate, h: Int, m: Int = 0): Instant = date.atTime(h, m).atZone(utc).toInstant()
    private fun steps(date: LocalDate, h: Int, m: Int, n: Int) = HcRow(Kind.STEPS, band, inst(date, h, m), inst(date, h, m + 10), n.toDouble())
    private fun beat(date: LocalDate, h: Int, m: Int, bpm: Int) = HcRow(Kind.HEART_RATE, band, inst(date, h, m), inst(date, h, m), bpm.toDouble())

    // 600 steps at 02:00 on d (the night before d's day), 300 at 10:00, 120 at 01:00 on the night after; beats at the same times
    private val rows = listOf(
        steps(d, 2, 0, 600), steps(d, 10, 0, 300), steps(d.plusDays(1), 1, 0, 120),
        beat(d, 3, 0, 55), beat(d, 10, 5, 80), beat(d.plusDays(1), 1, 5, 100),
        HcRow(Kind.STEPS, "com.phone.other", inst(d, 11, 0), inst(d, 11, 10), 5000.0),
    )
    private val now = inst(d.plusDays(1), 2, 30)

    private fun lived(end: Int): BandDay {
        val origin = d.atStartOfDay(utc).toInstant()
        return BandHistory.livedBins(BandDay(band, emptyMap(), readAt = now), rows, origin, DayClock.startOf(d, utc, end), now)
    }

    // ------------------------------------------------------------ the band's blocks and minutes of today

    @Test fun todaysBlocksRunFromTheDaysMidnightPastMidnight() {
        val b = lived(240)
        assertEquals(159, b.stepBins.size) // 00:00 on d to 02:30 on d + 1, in 10 minutes
        assertTrue(b.stepBins.take(24).all { it == 0 }) // 00:00 to 04:00 on d: the day before's (its 600 steps are not here)
        assertEquals(300, b.stepBins[60]) // 10:00
        assertEquals(120, b.stepBins[150]) // 01:00 on the night after: still this day
        assertEquals(420, b.stepBins.sum()) // the band's only (the phone's 5,000 are not the band's)
        assertNull(b.hrMin[180]) // 03:00 on d: the day before's
        assertEquals(80, b.hrMin[605]); assertEquals(100, b.hrMin[1505])
        assertEquals(80, b.hrBins[60]); assertEquals(100, b.hrBins[150])
        // a block reads as its clock time: 01:00, and the goal passed in the block that ends 01:10
        assertEquals("01:00", Fmt.clock(150 * BandHistory.BIN_MIN))
        assertEquals("01:10", Fmt.clock(RlPace.crossedAt(b.stepBins, 400)!!))
        assertNull(RlPace.crossedAt(b.stepBins, 421))
    }

    @Test fun atMidnightTheBlocksAreTheCalendarDaysAsBefore() {
        val noon = inst(d, 12, 0)
        val origin = d.atStartOfDay(utc).toInstant()
        val b = BandHistory.livedBins(BandDay(band, emptyMap(), readAt = noon), rows, origin, origin, noon)
        val bandRows = rows.filter { it.origin == band }
        assertEquals(BandHistory.stepBins(bandRows.filter { it.kind == Kind.STEPS }, origin, noon), b.stepBins)
        assertEquals(BandHistory.hrBins(bandRows.filter { it.kind == Kind.HEART_RATE }, origin, noon, 1), b.hrMin)
        assertEquals(600, b.stepBins[12]) // 02:00 is today's with midnight set
        assertEquals(72, b.stepBins.size)
    }

    @Test fun aDayRunsUpTo30HoursOfBlocks() {
        // 05:00 set, 04:59 on the night after a clock change that adds an hour: 30 hours from the day's midnight at most
        val far = inst(d.plusDays(2), 12, 0)
        val origin = d.atStartOfDay(utc).toInstant()
        assertEquals(BandHistory.MAX_H * 6, BandHistory.stepBins(listOf(steps(d, 1, 0, 10)), origin, far).size)
    }

    @Test fun aPastDayReadsTheLivedMinutesAndEndsAtTheDaysEnd() {
        val days = mapOf(
            d to Minutes(d, IntArray(1440) { if (it == 180) 55 else if (it == 605) 80 else 0 }, IntArray(1440) { if (it == 120) 600 else if (it == 600) 300 else 0 }),
            d.plusDays(1) to Minutes(d.plusDays(1), IntArray(1440) { if (it == 65) 100 else 0 }, IntArray(1440) { if (it == 60) 120 else 0 }),
        )
        DayClock.endMin = 240
        val p = PastDay.band(null, days[d], band, d, utc, DayClock.padded(d, utc, { days[it] }, 240))
        assertEquals(168, p.stepBins.size) // 00:00 on d to 04:00 on d + 1
        assertEquals(0, p.stepBins[12]); assertEquals(300, p.stepBins[60]); assertEquals(120, p.stepBins[150])
        assertNull(p.hrMin[180]); assertEquals(100, p.hrMin[1505])
        assertEquals(80, p.hrLow); assertEquals(100, p.hrHigh) // 55 at 03:00 was the day before's
        assertTrue(p.todayMin === days[d]) // the calendar day's minutes stay as they were kept
        assertEquals(inst(d.plusDays(1), 3, 59), p.readAt) // the day's last minute: 03:59 on the night after
        // midnight: the calendar day, ending 23:59
        DayClock.endMin = 0
        val m = PastDay.band(null, days[d], band, d, utc)
        assertEquals(144, m.stepBins.size); assertEquals(600, m.stepBins[12]); assertEquals(inst(d, 23, 59), m.readAt)
    }

    // ------------------------------------------------------------ what reads them

    @Test fun theSkylineRunsFromTheDaysStart() {
        val b = lived(240).stepBins.drop(DayClock.padOff(d, utc, 240) / BandHistory.BIN_MIN)
        val t = Skyline.towers(b, (22 * 60 + 30)) // 02:30 = 22 h 30 min into the day
        assertEquals(24, t.size)
        assertEquals(300, t[6].steps) // 10:00 is the day's 7th hour
        assertEquals(120, t[21].steps) // 01:00 on the night after
        assertFalse(t[22].future); assertTrue(t[23].future) // 02:00 is now, 03:00 to come
        assertEquals("01:00", Fmt.clock(240 + t[21].hour * 60))
    }

    @Test fun theHeartNowLineReadsTonightsHoursAfterMidnight() {
        val mins = lived(240).hrMin
        val h = sbHourly(mins, 2, 240)
        assertEquals(100.0, h[1]!!, 0.0) // 01:00 tonight
        assertEquals(80.0, h[10]!!, 0.0) // 10:00 this morning, before midnight in the day's order
        assertNull(h[3]) // 03:00: still to come (the day ends at 04:00)
        assertNull(h[2]) // no reading yet this hour
        // midnight set: 00:00 to the hour, as before
        val cal = List(1440) { if (it == 605) 80 else null }
        val m = sbHourly(cal, 12, 0)
        assertEquals(80.0, m[10]!!, 0.0); assertNull(m[13])
        assertEquals(1500, DayClock.padHour(1, 240)); assertEquals(600, DayClock.padHour(10, 240)); assertEquals(60, DayClock.padHour(1, 0))
    }

    @Test fun phoneAgainstBandCountsHoursFromTheDaysStart() {
        val b = lived(240)
        val off = DayClock.padOff(d, utc, 240)
        val start = DayClock.startMs(d, utc, 240)
        val u = PhoneVsBand.of(b.stepBins.drop(off / BandHistory.BIN_MIN), b.hrMin.drop(off), now.toEpochMilli(), emptyList(), start, now.toEpochMilli())
        assertEquals(23, u.hours.size) // 04:00 to 02:30: 23 hours, the last one under way
        assertEquals(300, u.hours[6].band) // 10:00
        assertEquals(120, u.hours[21].band) // 01:00 on the night after
        assertEquals("05:00–07:00", spans(listOf(1, 2), 240))
        assertEquals("07:00–09:00, 14:00–15:00", spans(listOf(7, 8, 14)))
    }

    // ------------------------------------------------------------ the setting

    @Test fun theDaysEndIsOnAndSaysWhatFollowsIt() {
        assertTrue(Flags.DAY_END)
        assertEquals(240, DayClock.setting("240")); assertEquals(0, DayClock.setting("45")); assertEquals(0, DayClock.setting(null))
        assertEquals(240, DayClock.padOff(d, utc, 240)); assertEquals(0, DayClock.padOff(d, utc, 0))
        assertTrue(DayClock.FOLLOWS.contains("the 10-minute step blocks (the skyline and when the goal was passed too)"))
        assertFalse(DayClock.STAYS.contains("10-minute"))
        assertTrue(DayClock.STAYS.startsWith("The hour-of-day views (body clock, week grid, two days side by side) stay midnight to midnight"))
    }
}
