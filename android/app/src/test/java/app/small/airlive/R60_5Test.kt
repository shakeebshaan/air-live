package app.small.airlive

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * 6.0 row 5 (critic round 3: P-35, C-62, C-63, C-73): the Sleep page's numbers add up. Bedtimes on a circular run (a
 * start past noon is late, not early), ONE usual for the board and the score, split nights joined, short nights
 * counted, naps never the night, an edited night everywhere, and the words that say what each number is.
 */
class R60_5Test {
    private val zone: ZoneId = ZoneId.of("UTC")
    private val d = LocalDate.of(2026, 12, 9)
    private fun at(day: LocalDate, h: Int, m: Int = 0): Instant = day.atTime(h, m).atZone(zone).toInstant()

    @After fun midnightAgain() { DayClock.endMin = 0 }

    /** A night that ended on [day] at [endH]:[endM], [len] minutes in bed, 20 min awake. */
    private fun night(day: LocalDate, endH: Int, len: Int, endM: Int = 0): Sleep {
        val end = at(day, endH, endM)
        return Sleep(end.minusSeconds(len * 60L), end, len - 20, 90, len - 20 - 90 - 100, 100, 20)
    }

    /** 30 nights before [d], each to bed at 05:00 and up at 13:00, then [last] as the night of [d]. */
    private fun month(last: Sleep?): List<DayRec> = (30 downTo 1).map { k -> DayRec(d.minusDays(k.toLong()), night = night(d.minusDays(k.toLong()), 13, 480)) } +
        listOfNotNull(last?.let { DayRec(d, night = it) })

    // ---------------------------------------------------------------- C-62: the noon wrap

    @Test fun aBedtimePastNoonIsLateNotTheEarliestOfAll() {
        assertEquals(480, Insights.wrapDiff(780 - 300)) // 13:00 is 8 h after 05:00
        assertEquals(-480, Insights.wrapDiff(300 - 780))
        assertEquals(-60, Insights.wrapDiff(1380)) // the short way round
        // one main sleep from 14:00 to 20:00 among nights at 05:00: the spread stays small and the usual stays 05:00
        val days = (29 downTo 1).map { k -> DayRec(d.minusDays(k.toLong()), night = night(d.minusDays(k.toLong()), 13, 480)) } +
            DayRec(d, night = Sleep(at(d, 14), at(d, 20), 340))
        val r = Insights.rhythm(days, d, zone)!!
        assertEquals("05:00", Fmt.clock(Math.floorMod(r.bedMed + 720, 1440)))
        // the old noon wrap put 14:00 at 16 h before 05:00 (spread ±170 or more); on the run it is 9 h after
        assertTrue("spread ${r.bedSd}", r.bedSd < 110)
        val bed = Insights.bedMin(days.last().night!!, zone)
        assertEquals("9\u00A0h later", vsUsualTime(Insights.wrapDiff(bed - r.bedMed)))
    }

    @Test fun unwrapKeepsAnEveningAndAfterMidnightRunTogether() {
        // 23:30, 00:30 and 01:00 in minutes after noon: 690, 750, 780 (no wrap there); and 11:50 vs 12:10 across noon
        assertEquals(listOf(690, 750, 780), Insights.unwrap(listOf(690, 750, 780)))
        val across = Insights.unwrap(listOf(1430, 10)) // 11:50 and 12:10 in minutes after noon
        assertEquals(20, kotlin.math.abs(across[1] - across[0]))
        assertNull(Insights.usualOf(emptyList()))
    }

    // ---------------------------------------------------------------- C-62: one usual for the board and the score

    @Test fun theBoardAndTheScoreReadOneUsualBedtime() {
        val last = Sleep(at(d, 3, 14), at(d, 10, 58), 446, 80, 226, 100, 18) // to bed 1h 46m before the usual 05:00
        val days = month(last)
        val u = Insights.usualNight(days, d, zone)!!
        assertEquals("05:00", Fmt.clock(Math.floorMod(u.first + 720, 1440)))
        assertEquals("13:00", Fmt.clock(Math.floorMod(u.second + 720, 1440)))
        val bed = Insights.bedMin(last, zone)
        assertEquals("1\u00A0h\u00A046\u00A0m earlier", vsUsualTime(Insights.wrapDiff(bed - u.first)))
        // the score's REGULAR part stands on the same 30 nights before: "106 min off your usual" = the board's 1h 46m
        val prev = Insights.usualNights(days, d).map { Insights.bedMin(it.night!!, zone) }
        assertEquals(30, prev.size)
        val sc = Insights.sleepScore(last, d, 480, prev, null, zone)
        assertEquals("bed 106 min off your usual", sc.parts.first { it.name == "REGULAR" }.text)
        // and the rhythm screen's usual is the same one (the 30 nights before the newest night)
        val r = Insights.rhythm(days, d, zone)!!
        assertEquals(u.first, r.bedMed)
        assertEquals(u.second, r.wakeMed)
        // the night itself never counts in its own usual
        assertTrue(Insights.usualNights(days, d).none { it.date == d })
        assertNull(Insights.usualNight(days.takeLast(3), d, zone)) // 2 nights before: no usual yet
    }

    // ---------------------------------------------------------------- C-63: the night rules

    @Test fun aNightTheBandSplitIsOneNight() {
        val a = Sleep(at(d.minusDays(1), 23), at(d, 2), 170, 40, 90, 40, 10)
        val b = Sleep(at(d, 2, 40), at(d, 7), 250, 60, 130, 60, 10) // 40 min later
        val (n, naps) = DayMath.nightAndNaps(d, zone, listOf(a, b))
        assertNotNull(n)
        assertEquals(at(d.minusDays(1), 23), n!!.start)
        assertEquals(at(d, 7), n.end)
        assertEquals(420, n.asleep)
        assertEquals(10 + 10 + 40, n.awake) // the gap counts as awake
        assertEquals(100, n.deep)
        assertTrue(naps.isEmpty())
        // round 7 C-153: night pieces of one day under 3 h apart are still one night, the 2 h up counted awake
        val c = Sleep(at(d, 4), at(d, 9), 280)
        val j = DayMath.nightAndNaps(d, zone, listOf(a, c)).first!!
        assertEquals(at(d.minusDays(1), 23), j.start)
        assertEquals(at(d, 9), j.end)
        assertEquals(170 + 280, j.asleep)
        assertEquals(10 + 120, j.awake)
        // 3 h or more apart: two sleeps, the longer is the night
        val far = Sleep(at(d, 5, 30), at(d, 10, 30), 280)
        assertEquals(far, DayMath.nightAndNaps(d, zone, listOf(a, far)).first)
    }

    @Test fun aShortNightIsAShortNightAndANapIsNeverTheNight() {
        val short = Sleep(at(d, 2), at(d, 4, 20), 130, 30, 60, 30, 10) // 2h 20m in bed, at night
        assertEquals(short, DayMath.nightAndNaps(d, zone, listOf(short)).first)
        // a nap (10 min to 3 h, starting 09:00 to 19:59) is never the night, even as the only sleep
        val nap = Sleep(at(d, 14), at(d, 15, 30), 85)
        val (n, naps) = DayMath.nightAndNaps(d, zone, listOf(nap))
        assertNull(n)
        assertEquals(listOf(nap), naps)
        // an evening doze that ends before midnight is not the night either
        assertNull(DayMath.nightAndNaps(d, zone, listOf(Sleep(at(d, 21), at(d, 21, 40), 35))).first)
        // the debt now counts the short night as it was: 8 h need, 2h 10m asleep = 5h 50m owed that night
        val days = listOf(DayRec(d.minusDays(2), night = night(d.minusDays(2), 7, 500)), DayRec(d.minusDays(1), night = night(d.minusDays(1), 7, 500)), DayRec(d, night = short))
        assertEquals(350, Insights.debt(days, d, 480)!!.owed)
    }

    @Test fun theBandDayJoinsASplitNightAndKeepsANapOut() {
        val src = "com.fitbit.FitbitMobile"
        val rows = listOf(
            HcRow(Kind.SLEEP, src, at(d.minusDays(1), 23), at(d, 2), 170.0),
            HcRow(Kind.SLEEP, src, at(d, 2, 30), at(d, 7), 250.0),
            HcRow(Kind.SLEEP, src, at(d, 14), at(d, 15), 55.0),
        )
        val day = BandHistory.summarize(rows, d.atStartOfDay(zone).toInstant(), at(d, 18), zone = zone)
        assertEquals(420, day.sleepMin)
        assertEquals(at(d, 7), day.sleepEnd)
        // only a nap today: no "last night"
        val napOnly = BandHistory.summarize(listOf(rows[2]), d.atStartOfDay(zone).toInstant(), at(d, 18), zone = zone)
        assertNull(napOnly.sleepMin)
    }

    @Test fun anEditedNightReadsWithItsNewTimesOnTheBoard() {
        val band = BandDay(
            source = "org.example.band", excluded = emptyMap(), readAt = at(d, 12),
            sleepMin = 440, sleepStart = at(d.minusDays(1), 23), sleepEnd = at(d, 7, 0),
        )
        val e = NightEdit(d, at(d.minusDays(1), 23, 30).toEpochMilli(), at(d, 7).toEpochMilli(), at(d.minusDays(1), 23).toEpochMilli(), at(d, 7).toEpochMilli(), 0L)
        val plain = LastNight.pick(band, emptyList(), d, zone).night!!
        assertEquals(at(d.minusDays(1), 23), plain.sleep.start)
        val edited = LastNight.pick(band, emptyList(), d, zone, mapOf(d to e)).night!!
        assertEquals(at(d.minusDays(1), 23, 30), edited.sleep.start)
        assertEquals(450, edited.sleep.inBed)
        // the same night as the day lines read it (Archive applies the edit the same way)
        assertEquals(NightEdits.apply(plain.sleep, e, null).sleep, edited.sleep)
    }

    // ---------------------------------------------------------------- the words (P-35, C-73)

    @Test fun theSleepPageSaysWhatEachNumberIs() {
        val sl = Sleep(at(d, 3, 14), at(d, 10, 58), 446, 80, 226, 100, 18)
        assertEquals("7\u00A0h\u00A026\u00A0m asleep of 7\u00A0h\u00A044\u00A0m in bed", asleepOfInBed(sl))
        val noStages = Sleep(at(d, 3, 14), at(d, 10, 58), 464)
        assertFalse(noStages.staged)
        assertTrue(sl.staged)
        assertTrue(asleepOfInBed(noStages).startsWith("7\u00A0h\u00A044\u00A0m in bed · the band sent no stages"))
        assertEquals("2\u00A0h", aboutDur(121))
        assertEquals("1\u00A0h\u00A030\u00A0m", aboutDur(95))
        assertEquals("35 min", aboutDur(33))
        assertEquals("over the last 14 nights", debtWindow(14))
        assertEquals("over 9 nights in the last 14 days", debtWindow(9))
        assertEquals("good", sleepScoreWord(81))
        assertEquals("very good", sleepScoreWord(90))
        assertEquals("fair", sleepScoreWord(55))
        assertEquals("poor", sleepScoreWord(40))
        assertEquals("on time", vsUsualTime(3))
    }
}
