package app.small.airlive

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * 5.2 row 13 (B10, V10 part 1): the heart day, its merge, the live store and the graph's axis follow the day's end. The heart
 * stays stored per calendar day; the day you lived (from the day's end to the next) is joined from the two calendar days at
 * read time. Each seam with the end at midnight (exactly as before) and at 04:00, in a fixed zone and across both clock
 * changes of a summer-time zone (named by its rules, no place). Made-up numbers only.
 */
class V10HeartDayTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @After fun midnightAgain() { DayClock.endMin = 0 }

    private val utc: ZoneId = ZoneOffset.UTC
    private val cet: ZoneId = ZoneId.of("CET")
    private val d: LocalDate = LocalDate.of(2026, 3, 10)
    private fun ms(date: LocalDate, h: Int, m: Int = 0, s: Int = 0, zone: ZoneId = utc): Long =
        date.atTime(h, m, s).atZone(zone).toInstant().toEpochMilli()

    /** A calendar day's Health Connect minutes: [hr] per minute of the day (0 = none), 6 readings each. */
    private fun cal(date: LocalDate, zone: ZoneId, hr: Map<Int, Int>): Minutes {
        val n = Minutes.minutesIn(date, zone)
        val a = IntArray(n) { hr[it] ?: 0 }
        return Minutes(date, a, IntArray(n) { if (a[it] > 0) 10 else 0 }, a.copyOf(), a.copyOf(), IntArray(n) { if (a[it] > 0) 6 else 0 })
    }

    // ------------------------------------------------------------ the joins

    @Test fun splitPlacesTheLivedDayInsideTheTwoCalendarDays() {
        val sp = DayClock.split(d, utc, 240)
        assertEquals(240, sp.offA); assertEquals(1200, sp.split); assertEquals(1440, sp.n)
        val mid = DayClock.split(d, utc, 0)
        assertEquals(0, mid.offA); assertEquals(1440, mid.split); assertEquals(1440, mid.n)
        assertEquals(ms(d, 4), DayClock.startMs(d, utc, 240))
        assertEquals(1440, DayClock.minutesIn(d, utc, 240))
    }

    @Test fun clockChangesGiveA23And25HourLivedDay() {
        // summer time starts on 29 Mar 2026 at 02:00 (to 03:00): the day from 28 Mar 04:00 to 29 Mar 04:00 has 23 hours
        val spring = LocalDate.of(2026, 3, 28)
        assertEquals(1380, DayClock.minutesIn(spring, cet, 240))
        DayClock.split(spring, cet, 240).let { assertEquals(240, it.offA); assertEquals(1200, it.split); assertEquals(1380, it.n) }
        // and ends on 25 Oct 2026 at 03:00 (to 02:00): 24 Oct 04:00 to 25 Oct 04:00 has 25 hours
        val autumn = LocalDate.of(2026, 10, 24)
        assertEquals(1500, DayClock.minutesIn(autumn, cet, 240))
        // the change day itself (29 Mar 04:00 to 30 Mar 04:00) is a whole 24 hours again
        assertEquals(1440, DayClock.minutesIn(spring.plusDays(1), cet, 240))
        // the calendar day of the change is still 23 hours at midnight
        assertEquals(1380, DayClock.minutesIn(spring.plusDays(1), cet, 0))
    }

    @Test fun livedSecondsJoinTheTwoCalendarFiles() {
        val a = ByteArray(86_400).also { it[4 * 3600] = 70; it[4 * 3600 - 1] = 55; it[23 * 3600] = 80 }
        val b = ByteArray(86_400).also { it[3600] = 60; it[4 * 3600] = 99 }
        val get = { c: LocalDate -> when (c) { d -> a; d.plusDays(1) -> b; else -> null } }
        val l = DayClock.livedSecs(d, utc, get, 240)!!
        assertEquals(86_400, l.size)
        assertEquals(70, l[0].toInt())              // 04:00:00 on the day
        assertEquals(80, l[19 * 3600].toInt())      // 23:00 on the day
        assertEquals(60, l[21 * 3600].toInt())      // 01:00 the next day
        assertEquals(0, l.last().toInt())           // 03:59:59 the next day (nothing)
        // 03:59:59 on the day belongs to the day before; 04:00 the next day to the day after
        assertEquals(55, DayClock.livedSecs(d.minusDays(1), utc, get, 240)!!.last().toInt())
        assertEquals(99, DayClock.livedSecs(d.plusDays(1), utc, get, 240)!![0].toInt())
        // midnight: the calendar file itself, the same array
        assertTrue(DayClock.livedSecs(d, utc, get, 0) === a)
        // neither day kept anything
        assertNull(DayClock.livedSecs(d.plusDays(5), utc, get, 240))
    }

    @Test fun livedIntsAndFloatsJoinPerUnit() {
        val floorsA = IntArray(1440).also { it[300] = 2; it[200] = 9 }
        val floorsB = IntArray(1440).also { it[30] = 1 }
        val f = DayClock.livedInts(d, utc, { c -> if (c == d) floorsA else if (c == d.plusDays(1)) floorsB else null }, 1, 240)!!
        assertEquals(1440, f.size)
        assertEquals(2, f[60]); assertEquals(1, f[1230]); assertEquals(0, f.sum() - 3)
        val kcalA = FloatArray(24) { it.toFloat() }
        val kcalB = FloatArray(24) { 100f + it }
        val k = DayClock.livedFloats(d, utc, { c -> if (c == d) kcalA else if (c == d.plusDays(1)) kcalB else null }, 60, 240)!!
        assertEquals(24, k.size)
        assertEquals(4f, k[0]); assertEquals(23f, k[19]); assertEquals(100f, k[20]); assertEquals(103f, k[23])
        // the next day not kept yet: its hours read as none
        val k2 = DayClock.livedFloats(d, utc, { c -> if (c == d) kcalA else null }, 60, 240)!!
        assertTrue(k2[20].isNaN())
        // 5-minute HRV: 288 a day, the day's end at bin 48
        val h = DayClock.livedFloats(d, utc, { c -> if (c == d) FloatArray(288) { it.toFloat() } else null }, 5, 240)!!
        assertEquals(288, h.size); assertEquals(48f, h[0]); assertTrue(h[287].isNaN())
        // midnight: the arrays themselves
        assertTrue(DayClock.livedInts(d, utc, { floorsA }, 1, 0) === floorsA)
    }

    @Test fun liveStoreReadsTheLivedDayFromBothFiles() {
        val st = LiveHeartStore(tmp.newFolder("lh"), utc)
        st.onBpm(ms(d, 3, 59, 59), 55)  // the day before's last second
        st.onBpm(ms(d, 5), 70)
        st.onBpm(ms(d.plusDays(1), 2), 90)
        st.flush()
        val l = st.lived(d, 240)!!
        assertEquals(70, l[3600].toInt())
        assertEquals(90, l[22 * 3600].toInt())
        assertEquals(55, st.lived(d.minusDays(1), 240)!!.last().toInt())
        // midnight: the calendar day as before
        assertArrayEquals(st.seconds(d), st.lived(d, 0))
        // a fresh store reads the same from the files
        assertEquals(90, LiveHeartStore(tmp.root.resolve("lh"), utc).lived(d, 240)!![22 * 3600].toInt())
    }

    // ------------------------------------------------------------ the merge

    @Test fun heartDayRunsFromTheDaysEnd() {
        val a = cal(d, utc, mapOf(239 to 50, 240 to 61, 1439 to 62))
        val b = cal(d.plusDays(1), utc, mapOf(0 to 63, 239 to 64, 240 to 99))
        val hc = { c: LocalDate -> when (c) { d -> a; d.plusDays(1) -> b; else -> null } }
        val now = ms(d.plusDays(2), 12)
        val h = HeartMerge.day(d, utc, { null }, hc, null, now, 240)!!
        assertEquals(d, h.date)
        assertEquals(ms(d, 4), h.startMs)
        assertEquals(1440, h.minutes); assertEquals(1440, h.upTo)
        assertEquals(61, h.bpm[0]); assertEquals(62, h.bpm[1199]); assertEquals(63, h.bpm[1200]); assertEquals(64, h.bpm[1439])
        // 03:59 on the day is the day before's; 04:00 the next day is the next day's
        assertFalse(h.bpm.contains(50)); assertFalse(h.bpm.contains(99))
        assertEquals(HrSrc.SYNCED, h.srcAt(0))
        // a minute's time = its start + m minutes, so the graph puts 01:00 the next day at 01:00
        val m63 = h.bpm.indexOf(63)
        assertEquals(ms(d.plusDays(1), 0), h.startMs + m63 * 60_000L)
    }

    @Test fun livedTodayEndsAtNowAndJoinsLiveSeconds() {
        // 02:30 on the 11th with the day ending at 04:00: today is still the 10th, 22 h 30 m into it
        val now = ms(d.plusDays(1), 2, 30)
        val liveB = ByteArray(86_400).also { for (s in 3600 until 3660) it[s] = 101 }  // 01:00 the 11th, a minute live
        val h = HeartMerge.day(d, utc, { c -> if (c == d.plusDays(1)) liveB else null }, { null }, null, now, 240)!!
        assertEquals(22 * 60 + 30, h.upTo)
        assertEquals(101, h.bpm[21 * 60]); assertEquals(HrSrc.LIVE, h.srcAt(21 * 60))
        assertNotNull(h.secs); assertEquals(101, h.secs!![21 * 3600].toInt())
        // the gap before it runs from the day's start (04:00 on the 10th)
        assertEquals(ms(d, 4), h.gaps.first().fromMs)
        assertEquals(DayClock.dayOfMs(now, utc, 240), d)
    }

    @Test fun midnightMergeIsExactlyTheOldOne() {
        val a = cal(d, utc, mapOf(10 to 70, 700 to 90, 1439 to 60))
        val lv = ByteArray(86_400).also { for (s in 700 * 60 until 701 * 60) it[s] = 95 }
        val now = ms(d, 20)
        val old = HeartMerge.merge(d, utc, lv, a, Instant.ofEpochMilli(ms(d, 19)), now, 0)
        val new = HeartMerge.day(d, utc, { if (it == d) lv else null }, { if (it == d) a else null }, Instant.ofEpochMilli(ms(d, 19)), now, 0)!!
        assertEquals(old.startMs, new.startMs)
        assertArrayEquals(old.bpm, new.bpm); assertArrayEquals(old.lo, new.lo); assertArrayEquals(old.hi, new.hi); assertArrayEquals(old.src, new.src)
        assertEquals(old.upTo, new.upTo); assertEquals(old.gaps, new.gaps)
        assertEquals(d.atStartOfDay(utc).toInstant().toEpochMilli(), new.startMs)
        // the default follows the setting (midnight unless it is turned on and set)
        DayClock.endMin = 0
        assertArrayEquals(old.bpm, HeartMerge.merge(d, utc, lv, a, Instant.ofEpochMilli(ms(d, 19)), now).bpm)
    }

    @Test fun mergeAcrossTheSpringChange() {
        val spring = LocalDate.of(2026, 3, 28)
        val next = spring.plusDays(1)
        // the 29th's calendar minutes: 1,380 of them, counted as time passes; 04:00 local on the 29th is minute 180 (02:00-03:00 does not exist)
        val b = cal(next, cet, mapOf(0 to 70, 179 to 75, 180 to 99))
        val h = HeartMerge.day(spring, cet, { null }, { c -> if (c == next) b else null }, null, ms(next, 12, zone = cet), 240)!!
        assertEquals(1380, h.minutes)
        assertEquals(ms(spring, 4, zone = cet), h.startMs)
        assertEquals(70, h.bpm[1200])           // 00:00 on the 29th
        assertEquals(75, h.bpm[1379])           // 03:59 on the 29th, the day's last minute
        assertFalse(h.bpm.contains(99))         // 04:00 on the 29th is the next day
        assertEquals(ms(next, 3, 59, zone = cet), h.startMs + 1379 * 60_000L)
    }

    // ------------------------------------------------------------ the graph's axis

    @Test fun dayWindowRunsFromTheDaysEnd() {
        val now = ms(d.plusDays(1), 2)  // 02:00 on the 11th = still the 10th
        val w = HrRanges.window(HrPick(HrRange.DAY), now, utc, 240)
        assertEquals(ms(d, 4), w.fromMs); assertEquals(ms(d.plusDays(1), 4), w.toMs)
        assertEquals(listOf(d), w.days); assertEquals(240, w.endMin)
        // one back = the 9th, 04:00 to 04:00
        val y = HrRanges.window(HrPick(HrRange.DAY, back = 1), now, utc, 240)
        assertEquals(ms(d.minusDays(1), 4), y.fromMs); assertEquals(listOf(d.minusDays(1)), y.days)
        // three days: the 8th to the 10th
        val w3 = HrRanges.window(HrPick(HrRange.D3), now, utc, 240)
        assertEquals(listOf(d.minusDays(2), d.minusDays(1), d), w3.days)
        assertEquals(ms(d.minusDays(2), 4), w3.fromMs)
        // 6 hours ending 05:00 on the 11th cross the day's end: both days
        val h6 = HrRanges.window(HrPick(HrRange.H6), ms(d.plusDays(1), 5), utc, 240)
        assertEquals(listOf(d, d.plusDays(1)), h6.days)
        // a custom span of whole days
        val c = HrRanges.window(HrPick(HrRange.CUSTOM, from = d.minusDays(1), to = d), now, utc, 240)
        assertEquals(ms(d.minusDays(1), 4), c.fromMs); assertEquals(ms(d.plusDays(1), 4), c.toMs)
        // midnight: as before
        val m = HrRanges.window(HrPick(HrRange.DAY), now, utc, 0)
        assertEquals(ms(d.plusDays(1), 0), m.fromMs); assertEquals(listOf(d.plusDays(1)), m.days); assertEquals(0, m.endMin)
    }

    @Test fun pinchHoldsTheLivedDay() {
        val now = ms(d.plusDays(1), 2)
        // 01:00 on the 11th with the day ending at 04:00 is in today (the 10th): Day, 0 back
        assertEquals(HrPick(HrRange.DAY, 0), HrScale.holding(HrRange.DAY, ms(d.plusDays(1), 1), now, utc, 240))
        // 03:00 on the 10th is in the 9th: 1 back
        assertEquals(HrPick(HrRange.DAY, 1), HrScale.holding(HrRange.DAY, ms(d, 3), now, utc, 240))
        // midnight: 03:00 on the 10th is yesterday from the 11th
        assertEquals(HrPick(HrRange.DAY, 1), HrScale.holding(HrRange.DAY, ms(d, 3), now, utc, 0))
        assertEquals(HrPick(HrRange.DAY, 0), HrScale.holding(HrRange.DAY, ms(d.plusDays(1), 1), now, utc, 0))
    }

    @Test fun viewPutsEachMinuteAtItsTimeAndTheOverlayFromEachDaysStart() {
        val now = ms(d.plusDays(1), 2)
        val a = cal(d, utc, mapOf(300 to 80))           // 05:00 on the 10th
        val b = cal(d.plusDays(1), utc, mapOf(60 to 90)) // 01:00 on the 11th
        val hc = { c: LocalDate -> when (c) { d -> a; d.plusDays(1) -> b; else -> null } }
        val day = { x: LocalDate -> HeartMerge.day(x, utc, { null }, hc, null, now, 240) }
        val v = HrLoad.view(HrPick(HrRange.DAY), now, utc, null, day, null, end = 240)
        assertEquals(ms(d, 4), v.win.fromMs)
        assertEquals(2, v.stats.points)
        val i80 = v.min.v.indexOfFirst { it == 80f }; val i90 = v.min.v.indexOfFirst { it == 90f }
        assertEquals(ms(d, 5), v.min.tAt(i80)); assertEquals(ms(d.plusDays(1), 1), v.min.tAt(i90))
        // 3 days: one overlay line per day, each from that day's 04:00, today marked
        val v3 = HrLoad.view(HrPick(HrRange.D3), now, utc, null, day, null, end = 240)
        assertEquals(3, v3.days.size)
        assertEquals(listOf(ms(d.minusDays(2), 4), ms(d.minusDays(1), 4), ms(d, 4)), v3.days.map { it.series.t0 })
        assertTrue(v3.days.last().today); assertFalse(v3.days.first().today)
        assertEquals(240, v3.win.endMin)
    }

    @Test fun openHourCountsHoursFromTheDaysStart() {
        val now = ms(d.plusDays(1), 2)
        val (p, z) = openHour(d, 20, now, utc, 240)
        assertEquals(HrPick(HrRange.DAY, 0), p)  // the 10th is today until 04:00
        assertEquals(20f / 24f, z!!.first, 1e-6f)
        val (p0, _) = openHour(d, 20, now, utc, 0)
        assertEquals(HrPick(HrRange.DAY, 1), p0)
        // the 23-hour lived day before the spring change
        val (_, zs) = openHour(LocalDate.of(2026, 3, 28), 22, ms(LocalDate.of(2026, 4, 1), 12, zone = cet), cet, 240)
        assertEquals(22f / 23f, zs!!.first, 1e-6f)
    }

    @Test fun hourCellsSay24OnlyWhenTheDayEndsAtMidnight() {
        val c12 = Clock12(true, utc)
        assertEquals("23:00" to "24:00", hourSpan(ms(d, 0), 23, c12))
        assertEquals("03:00" to "04:00", hourSpan(ms(d, 4), 23, c12))
        assertEquals("04:00" to "05:00", hourSpan(ms(d, 4), 0, c12))
        assertEquals("3am" to "4am", hourSpan(ms(d, 4), 23, Clock12(false, utc)).let { (a, b) -> a.replace(":00 ", "") to b.replace(":00 ", "") })
        assertTrue(atMidnight(ms(d, 0), utc)); assertFalse(atMidnight(ms(d, 4), utc))
    }

    @Test fun aStayAcrossMidnightIsOne() {
        val m = ms(d.plusDays(1), 0)
        val j = PlaceSeg.joined(listOf(PlaceSeg(m, ms(d.plusDays(1), 4), "Home"), PlaceSeg(ms(d, 19), m, "Home"), PlaceSeg(ms(d, 9), ms(d, 17), "Work")))
        assertEquals(listOf(PlaceSeg(ms(d, 9), ms(d, 17), "Work"), PlaceSeg(ms(d, 19), ms(d.plusDays(1), 4), "Home")), j)
        // two places, or the same place with time between, stay apart
        assertEquals(2, PlaceSeg.joined(listOf(PlaceSeg(ms(d, 8), ms(d, 9), "Home"), PlaceSeg(ms(d, 10), ms(d, 11), "Home"))).size)
        assertEquals(2, PlaceSeg.joined(listOf(PlaceSeg(ms(d, 8), ms(d, 9), "Home"), PlaceSeg(ms(d, 9), ms(d, 11), null))).size)
    }

    @Test fun phoneMinutesFromAnyStart() {
        val t0 = ms(d, 4)
        val samples = listOf(CounterSample(t0 + 60_000L, 100), CounterSample(t0 + 120_000L, 130), CounterSample(t0 + 21 * 3_600_000L, 200), CounterSample(t0 + 21 * 3_600_000L + 60_000L, 260))
        val m = PhoneMinutes.of(samples, t0, 1440)!!
        assertEquals(1440, m.size)
        assertEquals(30, m[1]); assertEquals(60, m[21 * 60])
        // the calendar form is the same function from local midnight
        assertArrayEquals(PhoneMinutes.of(samples, d, utc), PhoneMinutes.of(samples, ms(d, 0), 1440))
    }
}
