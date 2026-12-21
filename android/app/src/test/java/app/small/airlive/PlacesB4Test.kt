package app.small.airlive

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/*
 * 5.2 row B4 (Places): E11's Wi-Fi place log (lines, learning, stays, keeping 62 days, delete and forget), P11's night place
 * from it, and T1's days with no trail placed by it. Made-up times and places only.
 */
class PlacesB4Test {
    private val zone: ZoneId = ZoneId.of("Asia/Kolkata")
    private val day: LocalDate = LocalDate.of(2026, 12, 10)
    private fun at(d: LocalDate, h: Int, m: Int = 0): Long = d.atStartOfDay(zone).toInstant().toEpochMilli() + (h * 60L + m) * 60_000L
    private fun at(h: Int, m: Int = 0) = at(day, h, m)
    private val min = 60_000L

    private val home = Place(1, 17.40000, 78.40000, PlaceKind.HOME)
    private val work = Place(2, 17.45000, 78.38000, PlaceKind.WORK)
    private val named = listOf(home, work)
    private val homeAp = "a4:2b:b0:11:22:33"
    private val workAp = "f0:9f:c2:44:55:66"
    private val map = mapOf(WifiMath.hash(homeAp) to 1, WifiMath.hash(workAp) to 2)

    // ------------------------------------------------------------ the lines

    @Test fun aLineReadsBackAndADashIsNoKnownPlace() {
        assertEquals(WifiSeen(123L, 2), WifiSeen.parse(WifiSeen(123L, 2).line()))
        assertEquals(WifiSeen(5L, null), WifiSeen.parse("5,-"))
        assertNull(WifiSeen.parse("x,1"))
        assertNull(WifiSeen.parse("5"))
        assertNull(WifiSeen.parse("5,home"))
    }

    @Test fun theAddressIsKeptOnlyAsASixByteCode() {
        val h = WifiMath.hash(homeAp)
        assertEquals(12, h.length)
        assertFalse(h.contains(':'))
        assertEquals(h, WifiMath.hash(homeAp))
        assertEquals(map, WifiMath.parseMap(WifiMath.mapText(map).lines()))
    }

    @Test fun aHiddenAddressWritesNothingNoWifiIsALeave() {
        assertNull("location off: where the phone is cannot be told", WifiMath.seen(1L, WifiMath.HIDDEN, map, named))
        assertEquals(WifiSeen(1L, null), WifiMath.seen(1L, null, map, named))
        assertEquals(WifiSeen(1L, 1), WifiMath.seen(1L, homeAp, map, named))
        assertEquals("a Wi-Fi of no named place", WifiSeen(1L, null), WifiMath.seen(1L, "00:11:22:33:44:55", map, named))
        assertEquals("a forgotten place's Wi-Fi", WifiSeen(1L, null), WifiMath.seen(1L, workAp, map, listOf(home)))
    }

    @Test fun theSameValueIsWrittenAtMostEveryTenMinutesAChangeAtOnce() {
        val last = WifiSeen(at(9), 1)
        assertTrue(WifiMath.worth(null, last))
        assertFalse(WifiMath.worth(last, WifiSeen(at(9, 5), 1)))
        assertTrue(WifiMath.worth(last, WifiSeen(at(9, 10), 1)))
        assertTrue(WifiMath.worth(last, WifiSeen(at(9, 1), null)))
        assertTrue(WifiMath.worth(last, WifiSeen(at(9, 1), 2)))
    }

    @Test fun sixtyTwoDaysAreKeptAndTheFileIsRewrittenOnceADayPast() {
        val now = at(12)
        val log = listOf(WifiSeen(now - 62 * 86_400_000L - min, 1), WifiSeen(now - 61 * 86_400_000L, 1), WifiSeen(now - min, 2))
        assertEquals(2, WifiMath.kept(log, now).size)
        assertFalse("under a day past: appended", WifiMath.stale(log, now))
        assertTrue(WifiMath.stale(log, now + 86_400_000L))
        assertFalse(WifiMath.stale(emptyList(), now))
    }

    // ------------------------------------------------------------ learning

    @Test fun aFreshGoodTrailPointAtANamedPlaceTiesTheWifiToIt() {
        val now = at(9)
        val fix = Pt(now - 4 * min, work.lat + 0.0003, work.lon, acc = 20f)
        val m = WifiMath.learn(emptyMap(), workAp, fix, named, now)
        assertEquals(mapOf(WifiMath.hash(workAp) to 2), m)
        assertNull("already tied", WifiMath.learn(m!!, workAp, fix, named, now))
        assertNull("too old", WifiMath.learn(emptyMap(), workAp, fix.copy(t = now - 11 * min), named, now))
        assertNull("too rough", WifiMath.learn(emptyMap(), workAp, fix.copy(acc = 180f), named, now))
        assertNull("no named place there", WifiMath.learn(emptyMap(), workAp, fix.copy(lat = 17.5), named, now))
        assertNull("hidden address", WifiMath.learn(emptyMap(), WifiMath.HIDDEN, fix, named, now))
        assertNull("no Wi-Fi", WifiMath.learn(emptyMap(), null, fix, named, now))
        assertEquals("tied to another place before: now to the one the trail sees", 2, WifiMath.learn(mapOf(WifiMath.hash(workAp) to 1), workAp, fix, named, now)!![WifiMath.hash(workAp)])
    }

    // ------------------------------------------------------------ stays

    @Test fun arrivalsSightingsAndALeaveMakeOneStay() {
        // joins home Wi-Fi 18:02, the 15-minute look sees it, then no Wi-Fi at 19:20 (last sighting 19:10)
        val log = listOf(WifiSeen(at(18, 2), 1), WifiSeen(at(18, 15), 1), WifiSeen(at(18, 30), 1), WifiSeen(at(19, 10), 1), WifiSeen(at(19, 20), null))
        val v = WifiMath.visits(log, at(23))
        assertEquals(1, v.size)
        assertEquals(WifiVisit(1, at(18, 2), at(19, 15)), v[0])
        assertEquals(73, v[0].minutes)
    }

    @Test fun theTailIsHalfTheGapAtMostEightMinutes() {
        val log = listOf(WifiSeen(at(9), 2), WifiSeen(at(10), 2), WifiSeen(at(10, 40), null))
        assertEquals(at(10, 8), WifiMath.visits(log, at(23))[0].to)
    }

    @Test fun anotherPlaceClosesTheStayAndOpensItsOwn() {
        val log = listOf(WifiSeen(at(7), 1), WifiSeen(at(8, 20), 1), WifiSeen(at(9, 0), 2), WifiSeen(at(12, 0), 2), WifiSeen(at(15, 0), 2), WifiSeen(at(17, 30), 2), WifiSeen(at(17, 36), null))
        val v = WifiMath.visits(log, at(23))
        assertEquals(listOf(WifiVisit(1, at(7), at(8, 28)), WifiVisit(2, at(9), at(17, 33))), v)
    }

    @Test fun aNightPauseWithTheSamePlaceAtBothEndsIsOneStayALongerOneIsTwo() {
        // Android may hold the 15-minute look for hours while the phone sleeps
        val joined = WifiMath.visits(listOf(WifiSeen(at(22), 1), WifiSeen(at(day.plusDays(1), 3), 1), WifiSeen(at(day.plusDays(1), 8), null)), at(day.plusDays(1), 12))
        assertEquals(listOf(WifiVisit(1, at(22), at(day.plusDays(1), 3, 8))), joined)
        val split = WifiMath.visits(listOf(WifiSeen(at(18), 1), WifiSeen(at(day.plusDays(1), 1), 1)), at(day.plusDays(1), 12))
        assertEquals(2, split.size)
        assertEquals(at(18, 8), split[0].to)
        assertEquals(at(day.plusDays(1), 1), split[1].from)
    }

    @Test fun theLastStayEndsEightMinutesOnNeverAfterNow() {
        val log = listOf(WifiSeen(at(9), 1), WifiSeen(at(9, 30), 1))
        assertEquals(at(9, 38), WifiMath.visits(log, at(12)).single().to)
        assertEquals(at(9, 33), WifiMath.visits(log, at(9, 33)).single().to)
        assertTrue(WifiMath.visits(listOf(WifiSeen(at(9), null)), at(12)).isEmpty())
        assertTrue(WifiMath.visits(emptyList(), at(12)).isEmpty())
    }

    @Test fun aDaysStaysAreCutToTheDayAtTheNamedPlacesCentres() {
        val v = listOf(WifiVisit(1, at(day.minusDays(1), 20), at(8, 30)), WifiVisit(2, at(9), at(17)), WifiVisit(7, at(18), at(19)))
        val s = WifiMath.stays(v, named, day, zone)
        assertEquals(2, s.size)
        assertEquals(Stay(home.lat, home.lon, at(0), at(8, 30)), s[0])
        assertEquals(Stay(work.lat, work.lon, at(9), at(17)), s[1])
        assertTrue("another day", WifiMath.stays(v, named, day.plusDays(2), zone).isEmpty())
    }

    @Test fun deleteADayAndForgetAPlace() {
        val log = listOf(WifiSeen(at(day.minusDays(1), 9), 1), WifiSeen(at(9), 2), WifiSeen(at(23, 59), 1), WifiSeen(at(day.plusDays(1), 0, 1), 1))
        assertEquals(listOf(log[0], log[3]), WifiMath.without(log, day, day, zone))
        assertEquals(listOf(log[3]), WifiMath.without(log, day.minusDays(1), day, zone))
        val f = WifiMath.forget(log, 2)
        assertNull(f[1].place)
        assertEquals(1, f[0].place)
        assertEquals(log.size, f.size)
    }

    // ------------------------------------------------------------ P11 where the night began

    @Test fun aNightBeganAtThePlaceOfTheStayHoldingItOrEndedInTheThreeHoursBefore() {
        val v = listOf(WifiVisit(2, at(9), at(18)), WifiVisit(1, at(19), at(23, 50)))
        assertEquals(1, WifiMath.at(v, at(23, 10)))
        assertEquals("ended 40 min before sleep", 1, WifiMath.at(v, at(day.plusDays(1), 0, 30)))
        assertNull("over 3 h after the last stay", WifiMath.at(v, at(day.plusDays(1), 3, 0)))
        assertEquals(2, WifiMath.at(v, at(18, 30)))
        assertNull(WifiMath.at(emptyList(), at(23)))
    }

    @Test fun arrivalsCountStaysStartedInTheLastSevenDays() {
        val v = listOf(WifiVisit(1, at(day.minusDays(9), 9), at(day.minusDays(9), 10)), WifiVisit(2, at(9), at(10)), WifiVisit(1, at(19), at(20)))
        assertEquals(2, WifiMath.arrivals(v, at(day.minusDays(7), 0)))
        assertEquals(setOf(day, day.minusDays(1)), WifiMath.dates(listOf(WifiSeen(at(1), 1), WifiSeen(at(day.minusDays(1), 23), null)), zone))
    }

    // ------------------------------------------------------------ T1 days with no trail

    private val homePin = Pin(home.lat, home.lon)
    private val workPin = Pin(work.lat, work.lon)

    @Test fun aDayOnTheHomeWifiIsAHomeDayFromTheWifi() {
        val stays = WifiMath.stays(listOf(WifiVisit(1, at(day.minusDays(1), 18), at(day.plusDays(1), 8))), named, day, zone)
        val k = DayKindMath.fromWifi(day, stays, homePin, workPin, zone, sitBlocks = 5)!!
        assertEquals(DayKind.HOME, k.kind)
        assertTrue(k.wifi && k.trail && k.startsHome && k.endsHome)
        assertEquals(720, k.homeMin)
        assertEquals(5, k.sitBlocks)
    }

    @Test fun twoHoursOnTheWorkWifiIsAnOfficeDayNoneIsNull() {
        val v = listOf(WifiVisit(1, at(0), at(8, 20)), WifiVisit(2, at(9, 5), at(17, 40)), WifiVisit(1, at(18, 30), at(day.plusDays(1), 0)))
        val k = DayKindMath.fromWifi(day, WifiMath.stays(v, named, day, zone), homePin, workPin, zone)!!
        assertEquals(DayKind.OFFICE, k.kind)
        assertEquals(515, k.workMin)
        assertNull("the log placed none of it", DayKindMath.fromWifi(day, emptyList(), homePin, workPin, zone))
    }

    @Test fun aWifiDayIsNotCountedWithTooLittlePlaced() {
        val k = DayKindMath.fromWifi(day, WifiMath.stays(listOf(WifiVisit(1, at(8), at(10))), named, day, zone), homePin, workPin, zone)!!
        assertNull(k.kind)
        assertTrue(k.wifi)
    }

    @Test fun theWifiMarkIsKeptInTheCacheLine() {
        val k = KindDay(day, DayKind.HOME, 0, 700, 720, startsHome = true, endsHome = true, sitBlocks = 4, wifi = true)
        val back = KindDay.parse(k.line())!!
        assertEquals(k, back)
        assertTrue(k.line().contains(",sew,"))
        assertFalse(KindDay.parse(KindDay(day, DayKind.OFFICE, 300, 0, 600).line())!!.wifi)
        assertEquals("an older line reads as before", KindDay(day, null, trail = false), KindDay.parse("2026-12-10,n,0,0,0,,"))
    }

    @Test fun wifiDaysCarryTheDaysAroundThemAndAreNeverCarriedThemselves() {
        val before = KindDay(day.minusDays(1), DayKind.HOME, 0, 700, 720, endsHome = true, wifi = true)
        val gap = KindDay(day, null, trail = false)
        val after = KindDay(day.plusDays(1), DayKind.OFFICE, 480, 0, 600, startsHome = true, wifi = true)
        val unknownWifi = KindDay(day.plusDays(2), null, wifi = true)
        val c = DayKindMath.carry(listOf(before, gap, after, unknownWifi))
        assertTrue(c[1].carried)
        assertEquals(DayKind.HOME, c[1].kind)
        assertFalse("placed by Wi-Fi: not carried", c[3].carried)
        assertNull(c[3].kind)
    }

    @Test fun theComparisonCountsTheDaysTheWifiPlaced() {
        val days = (1..12).map { i ->
            val d = day.minusDays(i.toLong())
            if (i % 2 == 0) KindDay(d, DayKind.OFFICE, 480, 0, 600, wifi = i % 4 == 0) else KindDay(d, DayKind.HOME, 0, 700, 720, wifi = i == 3)
        }
        val recs = days.associateBy({ it.date }) { DayRec(it.date, steps = (if (it.kind == DayKind.OFFICE) 5_000 else 9_000) + it.date.dayOfMonth * 37) }
        val k = DayKindMath.compare(days, recs, emptySet(), workKnown = true, homeKnown = true)
        assertEquals(4, k.byWifi)
        assertEquals(6, k.office)
        assertNotNull(k.lead)
    }
}
