package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/*
 * 4.13 fork D, V10 your day ends when you say: DayClock's day of an instant, start of a day, today and the Health Connect
 * slices at midnight and at 04:00, in DST-free zones and in two zones with summer time (named by their rules, no place);
 * the band's minutes of the day you lived; and each seam routed through DayClock with endMin 0 (exactly as before) and 240.
 */
class DayClockTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val plus530: ZoneId = ZoneOffset.ofHoursMinutes(5, 30)
    private val cet: ZoneId = ZoneId.of("CET")
    private val east: ZoneId = ZoneId.of("EST5EDT")
    private val d = LocalDate.of(2026, 3, 10)

    @After fun midnightAgain() { DayClock.endMin = 0 }

    private fun at(date: LocalDate, h: Int, m: Int, zone: ZoneId): Instant = date.atTime(h, m).atZone(zone).toInstant()

    // ------------------------------------------------------------ dayOf, startOf, today

    @Test fun midnightIsTheLocalDate() {
        for (z in listOf(utc, plus530, cet, east)) {
            assertEquals(d, DayClock.dayOf(at(d, 0, 0, z), z, 0))
            assertEquals(d, DayClock.dayOf(at(d, 23, 59, z), z, 0))
            assertEquals(d.minusDays(1), DayClock.dayOf(at(d, 0, 0, z).minusSeconds(1), z, 0))
            assertEquals(d.atStartOfDay(z).toInstant(), DayClock.startOf(d, z, 0))
            assertEquals(d.atStartOfDay(), DayClock.startLocal(d, 0))
        }
        // the default reads the setting: midnight unless set
        assertEquals(d, DayClock.dayOf(at(d, 1, 0, utc), utc))
    }

    @Test fun fourOClockMovesTheSmallHoursBack() {
        for (z in listOf(utc, plus530, cet, east)) {
            assertEquals(d.minusDays(1), DayClock.dayOf(at(d, 0, 30, z), z, 240))
            assertEquals(d.minusDays(1), DayClock.dayOf(at(d, 3, 59, z).plusSeconds(59), z, 240))
            assertEquals(d, DayClock.dayOf(at(d, 4, 0, z), z, 240))
            assertEquals(d, DayClock.dayOf(at(d, 23, 59, z), z, 240))
            assertEquals(at(d, 4, 0, z), DayClock.startOf(d, z, 240))
        }
        assertEquals(LocalDateTime.of(2026, 3, 10, 4, 0), DayClock.startLocal(d, 240))
        // the global setting
        DayClock.endMin = 240
        assertEquals(d.minusDays(1), DayClock.dayOf(at(d, 2, 0, utc), utc))
        assertEquals(at(d, 4, 0, utc), DayClock.startOf(d, utc))
    }

    @Test fun todayFollowsTheClock() {
        val night = Clock.fixed(at(d, 2, 30, plus530), plus530)
        val evening = Clock.fixed(at(d, 19, 30, plus530), plus530)
        assertEquals(d, DayClock.today(night, 0))
        assertEquals(d.minusDays(1), DayClock.today(night, 240))
        assertEquals(d, DayClock.today(evening, 240))
        assertEquals(d, DayClock.today(night, 120))
    }

    /** Every 10 minutes across both clock changes of each summer-time zone: the instant is inside its day's start and the next's. */
    @Test fun dayOfAndStartOfAgreeAcrossClockChanges() {
        val spans = mapOf(
            cet to listOf(LocalDate.of(2026, 3, 27), LocalDate.of(2026, 10, 23)),
            east to listOf(LocalDate.of(2026, 3, 6), LocalDate.of(2026, 10, 30)),
            utc to listOf(LocalDate.of(2026, 6, 1)),
            plus530 to listOf(LocalDate.of(2026, 6, 1)),
        )
        var checked = 0
        for ((z, starts) in spans) for (s0 in starts) for (end in DayClock.CHOICES) {
            var t = s0.atStartOfDay(z).toInstant()
            val stop = s0.plusDays(5).atStartOfDay(z).toInstant()
            while (t.isBefore(stop)) {
                val day = DayClock.dayOf(t, z, end)
                val a = DayClock.startOf(day, z, end)
                val b = DayClock.startOf(day.plusDays(1), z, end)
                assertTrue("$z $end $t in $day [$a, $b)", !t.isBefore(a) && t.isBefore(b))
                t = t.plusSeconds(600)
                checked++
            }
        }
        assertTrue(checked > 10_000)
        // a day that loses an hour: 23 h from 04:00 to 04:00
        assertEquals(23 * 3_600L, DayClock.startOf(LocalDate.of(2026, 3, 29), cet, 240).epochSecond - DayClock.startOf(LocalDate.of(2026, 3, 28), cet, 240).epochSecond)
    }

    @Test fun settingWordsAndParsing() {
        assertEquals(240, DayClock.parse("240"))
        assertEquals(0, DayClock.parse(null))
        assertEquals(0, DayClock.parse("250"))
        assertEquals(0, DayClock.parse("four"))
        assertEquals("Midnight", DayClock.word(0))
        assertEquals("04:00", DayClock.word(240))
        assertEquals(listOf("Midnight", "01:00", "02:00", "03:00", "04:00", "05:00"), DayClock.CHOICES.map { DayClock.word(it) })
    }

    @Test fun shiftMovesBackOnTheLocalClock() {
        val t = at(d, 2, 15, plus530).toEpochMilli()
        assertEquals(t, DayClock.shiftMs(t, plus530, 0))
        val back = DayClock.shiftMs(t, plus530, 240)
        assertEquals(at(d.minusDays(1), 22, 15, plus530).toEpochMilli(), back)
        // the shifted moment's calendar date is the day the moment belongs to
        for (h in 0 until 24) {
            val x = at(d, h, 30, utc).toEpochMilli()
            assertEquals(DayClock.dayOfMs(x, utc, 240), Instant.ofEpochMilli(DayClock.shiftMs(x, utc, 240)).atZone(utc).toLocalDate())
        }
    }

    // ------------------------------------------------------------ the minutes of the day you lived

    private fun mins(date: LocalDate, zone: ZoneId, base: Int): Minutes {
        val n = Minutes.minutesIn(date, zone)
        return Minutes(date, IntArray(n) { base + it % 50 }, IntArray(n) { it % 7 }, IntArray(n) { base - 1 }, IntArray(n) { base + 60 }, IntArray(n) { 2 })
    }

    @Test fun livedJoinsTwoCalendarDays() {
        val a = mins(d, utc, 60)
        val b = mins(d.plusDays(1), utc, 100)
        val get: (LocalDate) -> Minutes? = { x -> if (x == d) a else if (x == d.plusDays(1)) b else null }
        // midnight: the calendar day itself, the same object
        assertTrue(DayClock.lived(d, utc, get, 0) === a)
        val m = DayClock.lived(d, utc, get, 240)!!
        assertEquals(1440, m.size)
        assertEquals(a.hr[240], m.hr[0])
        assertEquals(a.hr[1439], m.hr[1199])
        assertEquals(b.hr[0], m.hr[1200])
        assertEquals(b.hr[239], m.hr[1439])
        assertEquals(b.steps[10], m.steps[1210])
        assertNotNull(m.lo); assertNotNull(m.n)
        // one day missing: its minutes read 0 (no reading); both missing: nothing
        val onlyA = DayClock.lived(d, utc, { x -> if (x == d) a else null }, 240)!!
        assertEquals(0, onlyA.hr[1300])
        assertEquals(a.hr[300], onlyA.hr[60])
        assertNull(DayClock.lived(d.plusDays(5), utc, get, 240))
        // the day that loses an hour: 23 h of minutes, the next day's first 3 clock hours (00:00 to 04:00 summer time)
        val s = LocalDate.of(2026, 3, 28)
        val ca = mins(s, cet, 60)
        val cb = mins(s.plusDays(1), cet, 100)
        assertEquals(1380, cb.size)
        val cm = DayClock.lived(s, cet, { x -> if (x == s) ca else if (x == s.plusDays(1)) cb else null }, 240)!!
        assertEquals(1380, cm.size)
        assertEquals(cb.hr[179], cm.hr[1379])
    }

    // ------------------------------------------------------------ the seams, at 0 (unchanged) and 240

    @Test fun deriveWithTheDayStartIsTheSameAtMidnight() {
        val m = mins(d, utc, 70)
        val sleep = Sleep(at(d, 1, 0, utc), at(d, 6, 30, utc), 300)
        assertEquals(DayMath.derive(m, 50.0, listOf(sleep), utc), DayMath.derive(m, 50.0, listOf(sleep), utc, DayClock.startOf(d, utc, 0)))
        assertEquals(DayMath.asleepMask(m, utc, listOf(sleep)).toList(), DayMath.asleepMask(m, utc, listOf(sleep), d.atStartOfDay(utc).toInstant()).toList())
        // from 04:00 the sleep's 04:00-06:30 are the first 150 minutes
        val mask = DayMath.asleepMask(m, utc, listOf(sleep), at(d, 4, 0, utc))
        assertEquals(150, mask.count { it })
        assertTrue(mask[0] && mask[149] && !mask[150])
        assertEquals(0 until 150, DayMath.range(m, utc, sleep, at(d, 4, 0, utc)))
    }

    /** Day d: a still, raised heart 02:00-03:00; day d + 1: the same 01:00-02:00 (made-up minutes, resting 55). */
    private fun nightOwl(date: LocalDate): Minutes? {
        val n = 1440
        val hr = IntArray(n)
        when (date) {
            d -> for (i in 120 until 180) hr[i] = 80
            d.plusDays(1) -> for (i in 60 until 120) hr[i] = 90
            else -> return null
        }
        return Minutes(date, hr, IntArray(n))
    }

    private val rests = mapOf(Kind.RESTING_HR to (-1..1).map { DayPoint(d.plusDays(it.toLong()), 55.0) })

    @Test fun dayLinesAtMidnightAreUnchanged() {
        val recs = DayBuild.days(rests, emptyList(), ::nightOwl, d.minusDays(1), d.plusDays(1), utc).associateBy { it.date }
        assertNull(recs.getValue(d.minusDays(1)).wear)
        assertEquals(60, recs.getValue(d).wear)
        assertEquals(80, recs.getValue(d).hrAvg)
        assertEquals(60, recs.getValue(d).stress)
        assertEquals(60, recs.getValue(d.plusDays(1)).wear)
        assertEquals(90, recs.getValue(d.plusDays(1)).hrAvg)
        // and the same as the sums of each calendar day's own minutes
        assertEquals(DayMath.derive(nightOwl(d)!!, 55.0, emptyList(), utc).beats, recs.getValue(d).beats)
    }

    @Test fun dayLinesAtFourOClockBelongToTheDayYouLived() {
        DayClock.endMin = 240
        val recs = DayBuild.days(rests, emptyList(), ::nightOwl, d.minusDays(1), d.plusDays(1), utc).associateBy { it.date }
        // d's 02:00 belongs to d - 1; d + 1's 01:00 belongs to d
        assertEquals(60, recs.getValue(d.minusDays(1)).wear)
        assertEquals(80, recs.getValue(d.minusDays(1)).hrAvg)
        assertEquals(60, recs.getValue(d.minusDays(1)).stress)
        assertEquals(60, recs.getValue(d).wear)
        assertEquals(90, recs.getValue(d).hrAvg)
        assertNull(recs.getValue(d.plusDays(1)).wear)
    }

    @Test fun insightsTodayAndTapsFollowTheSetting() {
        val night = at(d, 2, 0, utc)
        assertEquals(d, InsIn(emptyList(), emptyMap(), night, utc, null).today)
        val alcohol = listOf(at(d, 1, 0, utc).toEpochMilli() to "alcohol")
        val f0 = Insights.habitFactors(alcohol, utc).first { it.first == "alcohol" }.second
        assertEquals(true, f0(DayRec(d) to DayRec(d.plusDays(1))))
        assertNull(f0(DayRec(d.minusDays(1)) to DayRec(d)))
        DayClock.endMin = 240
        assertEquals(d.minusDays(1), InsIn(emptyList(), emptyMap(), night, utc, null).today)
        assertEquals(d, InsIn(emptyList(), emptyMap(), at(d, 4, 0, utc), utc, null).today)
        val f4 = Insights.habitFactors(alcohol, utc).first { it.first == "alcohol" }.second
        assertEquals(true, f4(DayRec(d.minusDays(1)) to DayRec(d)))
        assertNull(f4(DayRec(d) to DayRec(d.plusDays(1))))
    }

    /** ReadingAndroid's split: the screen-on spans moved back by the day's end, then cut at midnights. */
    private fun screen(end: Int): Map<LocalDate, Int> {
        val span = listOf(at(d, 1, 0, utc).toEpochMilli() to at(d, 2, 0, utc).toEpochMilli(), at(d, 21, 0, utc).toEpochMilli() to at(d, 21, 30, utc).toEpochMilli())
        val shifted = span.map { DayClock.shiftMs(it.first, utc, end) to DayClock.shiftMs(it.second, utc, end) }
        val now = at(d.plusDays(1), 12, 0, utc).toEpochMilli()
        return Reading.screenByDay(shifted, utc, DayClock.shiftMs(at(d.minusDays(3), 0, 0, utc).toEpochMilli(), utc, end), DayClock.dayOfMs(now, utc, end))
    }

    @Test fun screenMinutesFollowTheSetting() {
        val zero = screen(0)
        assertEquals(90, zero[d])
        assertEquals(0, zero[d.minusDays(1)])
        // exactly the old call at 0
        assertEquals(zero, Reading.screenByDay(
            listOf(at(d, 1, 0, utc).toEpochMilli() to at(d, 2, 0, utc).toEpochMilli(), at(d, 21, 0, utc).toEpochMilli() to at(d, 21, 30, utc).toEpochMilli()),
            utc, at(d.minusDays(3), 0, 0, utc).toEpochMilli(), d.plusDays(1)))
        val four = screen(240)
        assertEquals(60, four[d.minusDays(1)])
        assertEquals(30, four[d])
    }
}
