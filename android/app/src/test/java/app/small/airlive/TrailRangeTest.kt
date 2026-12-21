package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/** 5.1 TRAILS: periods, the simplification that keeps colours, the numbers against the previous range (made-up trails in open sea). */
class TrailRangeTest {
    private val wed = LocalDate.of(2030, 3, 13) // a made-up Wednesday
    private val utc = ZoneOffset.UTC
    private val m = 111_320.0

    @Test fun weekRunsMondayToSundayAndMonthYearAll() {
        val w = TrailRanges.period(TrailRange.WEEK, wed, null, wed)
        assertEquals(LocalDate.of(2030, 3, 11), w.from)
        assertEquals(LocalDate.of(2030, 3, 17), w.to)
        val sun = TrailRanges.period(TrailRange.WEEK, LocalDate.of(2030, 3, 17), null, wed)
        assertEquals(w, sun) // Sunday ends the week, never starts the next
        val mon = TrailRanges.period(TrailRange.WEEK, LocalDate.of(2030, 3, 18), null, wed)
        assertEquals(LocalDate.of(2030, 3, 18), mon.from)
        val mo = TrailRanges.period(TrailRange.MONTH, LocalDate.of(2028, 2, 10), null, wed)
        assertEquals(LocalDate.of(2028, 2, 29), mo.to) // a leap February
        val y = TrailRanges.period(TrailRange.YEAR, wed, null, wed)
        assertEquals(LocalDate.of(2030, 1, 1), y.from); assertEquals(LocalDate.of(2030, 12, 31), y.to)
        val all = TrailRanges.period(TrailRange.ALL, wed, LocalDate.of(2029, 5, 2), wed)
        assertEquals(LocalDate.of(2029, 5, 2), all.from); assertEquals(wed, all.to)
        // days of the open week stop at today: a future day is never "not recorded"
        assertEquals(3, TrailRanges.days(w, wed).size)
        assertEquals(7, TrailRanges.days(w, wed.plusDays(9)).size)
    }

    @Test fun stepAndPrevStayInsideKeptDays() {
        val first = LocalDate.of(2030, 3, 1)
        val w = TrailRanges.period(TrailRange.WEEK, wed, first, wed)
        assertNull(TrailRanges.step(w, 1, first, wed)) // no week after this one yet
        val back = TrailRanges.step(w, -1, first, wed)!!
        assertEquals(LocalDate.of(2030, 3, 4), back.from)
        assertNotNull(TrailRanges.step(back, -1, first, wed)) // 25 Feb - 3 Mar holds the first day
        assertNull(TrailRanges.step(TrailRanges.step(back, -1, first, wed)!!, -1, first, wed)) // nothing before that
        assertNull(TrailRanges.step(TrailRanges.period(TrailRange.ALL, wed, first, wed), -1, first, wed))
        assertEquals(LocalDate.of(2030, 2, 1), TrailRanges.prev(TrailRanges.period(TrailRange.MONTH, wed, null, wed))!!.from)
        assertEquals(LocalDate.of(2030, 2, 28), TrailRanges.prev(TrailRanges.period(TrailRange.MONTH, wed, null, wed))!!.to)
        assertNull(TrailRanges.prev(TrailRanges.period(TrailRange.ALL, wed, first, wed)))
    }

    @Test fun labels() {
        assertEquals("Wed 13 Mar", TrailRanges.label(TrailRanges.period(TrailRange.DAY, wed, null, wed), wed))
        assertEquals("11–17 Mar", TrailRanges.label(TrailRanges.period(TrailRange.WEEK, wed, null, wed), wed))
        assertEquals("25 Feb – 3 Mar", TrailRanges.label(TrailRanges.period(TrailRange.WEEK, LocalDate.of(2030, 3, 1), null, wed), wed))
        assertEquals("Mar 2030", TrailRanges.label(TrailRanges.period(TrailRange.MONTH, wed, null, wed), wed))
        assertEquals("2030", TrailRanges.label(TrailRanges.period(TrailRange.YEAR, wed, null, wed), wed))
    }

    @Test fun dayBoundsInADstZoneAndInIst() {
        val london = ZoneId.of("Europe/London")
        val ist = ZoneId.of("Asia/Kolkata")
        val spring = LocalDate.of(2030, 3, 31) // clocks go forward in London
        val autumn = LocalDate.of(2030, 10, 27) // and back
        fun hours(d: LocalDate, z: ZoneId) = TrailRanges.bounds(d, z).let { (a, b) -> (b - a) / 3_600_000L }
        assertEquals(23, hours(spring, london))
        assertEquals(25, hours(autumn, london))
        assertEquals(24, hours(spring, ist))
        assertEquals(24, hours(autumn, ist))
        // a fix belongs to the local day of its own instant: 23:30 UTC is the next day in India
        val t = spring.atStartOfDay(utc).toInstant().toEpochMilli() + (23 * 60 + 30) * 60_000L
        assertEquals(spring, TrailRanges.dayOf(t, utc))
        assertEquals(spring.plusDays(1), TrailRanges.dayOf(t, ist))
        // after a time-zone change the week is still Monday to Sunday, 7 days
        val w = TrailRanges.period(TrailRange.WEEK, spring, null, autumn)
        assertEquals(7, TrailRanges.days(w, autumn).size)
        assertEquals(java.time.DayOfWeek.MONDAY, w.from.dayOfWeek)
    }

    @Test fun compareCutsThePreviousRangeAtTheSameElapsedTime() {
        val zone = utc
        val now = wed.atStartOfDay(zone).toInstant().toEpochMilli() + (19 * 60 + 30) * 60_000L
        val w = TrailRanges.period(TrailRange.WEEK, wed, null, wed)
        val (days, cut, words) = TrailRanges.compare(w, wed, now, zone)!!
        assertEquals(listOf(LocalDate.of(2030, 3, 4), LocalDate.of(2030, 3, 5), LocalDate.of(2030, 3, 6)), days)
        assertEquals(LocalDate.of(2030, 3, 6).atStartOfDay(zone).toInstant().toEpochMilli() + (19 * 60 + 30) * 60_000L, cut)
        assertEquals("vs the same 3 days last week", words)
        val d = TrailRanges.compare(TrailRanges.period(TrailRange.DAY, wed, null, wed), wed, now, zone)!!
        assertEquals("vs yesterday by 19:30", d.third)
        // a finished week: the whole week before, no cut
        val past = TrailRanges.compare(TrailRanges.period(TrailRange.WEEK, wed.minusDays(7), null, wed), wed, now, zone)!!
        assertNull(past.second); assertEquals(7, past.first.size); assertEquals("vs last week", past.third)
    }

    /** A straight line east at 1.4 m/s, a fix every 5 s, heart [bpm] per point. */
    private fun line(t0: Long, n: Int, lat: Double, lon: Double, bpm: (Int) -> Int?) =
        (0 until n).map { i -> Pt(t0 + i * 5_000L, lat, lon + 7.0 * i / m, 5f, null, null, bpm(i)) }

    @Test fun simplificationKeepsEveryZoneChange() {
        val z = Zones(35, 58)
        val pts = line(0, 400, 0.5, 0.5) { i -> if (i in 150..249) 165 else 100 }
        val key = { i: Int -> trailIndex(z, pts[i].bpm) }
        val keep = TrailSimplify.keep(pts, key, 10.0)
        assertTrue("a straight line collapses: ${keep.size}", keep.size <= 8)
        for (i in 1 until pts.size) if (key(i) != key(i - 1)) {
            assertTrue("change at $i kept", i in keep)
            assertTrue("point before change at $i kept", i - 1 in keep)
        }
        // a gap breaks the line: both sides kept
        val gap = line(0, 50, 0.5, 0.5) { 100 } + line(50 * 5_000L + 600_000L, 50, 0.5, 0.51) { 100 }
        val kg = TrailSimplify.keep(gap, { 0 }, 10.0)
        assertTrue(49 in kg && 50 in kg)
        // a corner survives
        val corner = line(0, 100, 0.5, 0.5) { 100 } + (1..100).map { i -> Pt(500_000L + i * 5_000L, 0.5 + 7.0 * i / m, 0.5 + 693.0 / m, 5f, null, null, 100) }
        val kc = TrailSimplify.keep(corner, { 0 }, 5.0)
        assertTrue(kc.any { it in 98..101 })
    }

    private fun day(d: LocalDate, legs: List<Pair<Doing, Int>>, startH: Int = 8, bpm: Int = 100): DayBase {
        var t = d.atStartOfDay(utc).toInstant().toEpochMilli() + startH * 3_600_000L
        val pts = ArrayList<Pt>(); val marks = ArrayList<DoingMark>()
        var lon = 0.5
        for ((mode, n) in legs) {
            marks += DoingMark(t, mode, 'g')
            val v = when (mode) { Doing.BIKE -> 5.0; Doing.VEHICLE -> 12.0; Doing.RUN -> 3.0; else -> 1.4 }
            repeat(n) { pts += Pt(t, 0.5, lon, 5f, null, null, bpm); t += 5_000L; lon += v * 5 / m }
            marks += DoingMark(t, Doing.STILL, 'g')
            t += 20 * 60_000L
        }
        val dt = TrailMath.day(d, pts, marks, null, utc)
        return DayBase.of(dt, PlaceMath.stays(dt, utc, Long.MAX_VALUE), Zones(35, 58))
    }

    @Test fun numbersCountKmByWayStreakBestDayAndNewStreets() {
        val mon = LocalDate.of(2030, 3, 11)
        val b = listOf(
            day(mon, listOf(Doing.WALK to 100, Doing.VEHICLE to 60)),
            day(mon.plusDays(1), listOf(Doing.BIKE to 120)),
            day(wed, listOf(Doing.WALK to 200)),
        )
        val walkOn = { d: LocalDate -> b.any { it.date == d && it.walk } }
        val n = RangeMath.nums(b, 3, null, 0.5 to 0.5, emptySet(), walkOn, wed)
        assertEquals(0.7 + 1.4, n.footKm, 0.08) // 100 + 200 fixes at 7 m
        assertEquals(3.0, n.bikeKm, 0.1)
        assertEquals(3.6, n.vehicleKm, 0.1)
        assertEquals(3, n.activeDays)
        assertEquals(2, n.walkDays) // Monday's 8 min walk and Wednesday's 16 min walk pass D9's rule
        assertEquals(1, n.streak) // Tuesday had no walk
        assertEquals(mon.plusDays(1), n.bestDay) // the 3 km ride
        assertTrue((n.newCells ?: 0) > 40)
        assertTrue((n.farthestM ?: 0.0) > 2_000)
        // every cell already lit before: no new streets
        val seen = b.flatMap { it.cells.keys }.toSet()
        assertEquals(0, RangeMath.nums(b, 3, null, 0.5 to 0.5, seen, walkOn, wed).newCells)
        // no home: no "farthest" and no "new streets" (never a guess)
        assertNull(RangeMath.nums(b, 3, null, null, emptySet(), walkOn, wed).farthestM)
    }

    @Test fun theViewLinesUpDaysWeightsAndTiles() {
        val mon = LocalDate.of(2030, 3, 11)
        val b = (0..2).map { day(mon.plusDays(it.toLong()), listOf(Doing.WALK to 120)) }
        val p = TrailRanges.period(TrailRange.WEEK, wed, null, wed)
        val v = RangeMath.view(p, wed, b, emptyList(), null, 0.5 to 0.5, emptySet()) { true }
        assertEquals(3, v.days.size)
        assertEquals(0, v.notRecorded)
        assertEquals(3, v.tiles.size)
        // the same street on 3 days draws thicker (weight class 2: 2-3 days)
        assertTrue(v.weight.all { it == 2 })
        assertEquals(v.line.size, v.dayIx.size)
        assertTrue(v.dayIx.toList() == v.dayIx.sorted())
        // the replay gives each day the same time
        val marks = LineMarks.of(v)
        assertEquals(0, replayIndex(v, marks, 0f))
        assertEquals(marks.starts[1], replayIndex(v, marks, 0.34f))
        assertEquals(v.line.size - 1, replayIndex(v, marks, 1f))
        // the km roll never jumps between days
        assertEquals(v.days.sumOf { it.footKm }, marks.km.last(), 0.1)
        // a pulse each beat with a reading, none without
        assertEquals(1f, beadPulse(0f, 60), 1e-4f)
        assertEquals(0f, beadPulse(0.3f, null))
        // the first week: 2 days with a trail, the rest of the days so far fold into one line
        val two = RangeMath.view(p, wed, b.drop(1), emptyList(), null, null, null) { false }
        // nothing kept in the range it would be set against: no gap at all (not the whole range as a gain)
        val cmp = TrailRanges.compare(p, wed, Long.MAX_VALUE, java.time.ZoneOffset.UTC)
        val firstKept = RangeMath.view(p, wed, b, emptyList(), cmp, null, null, b.first().date) { false }
        assertEquals(null, firstKept.prev)
        assertEquals(null, firstKept.prevWords)
        val withEarlier = RangeMath.view(p, wed, b, emptyList(), cmp, null, null, p.from.minusDays(30)) { false }
        assertTrue(withEarlier.prev != null)
        assertEquals(1, two.notRecorded)
        assertFalse(two.empty)
    }

    /** The point counts the map draws: a year of the made-up town's trails is thinned well under the map's budget. */
    @Test fun aYearOfTrailsIsThinnedForTheMap() {
        for (r in listOf(TrailRange.WEEK, TrailRange.MONTH, TrailRange.YEAR, TrailRange.ALL)) {
            val v = TrailTown.view(r)
            println("5.1 points ${r.name}: ${v.days.size} days, ${v.rawPts} recorded points -> ${v.line.size} drawn")
            assertTrue(v.line.size <= 60_000)
            if (r != TrailRange.WEEK) assertTrue("thinned at least 3x", v.line.size * 3 < v.rawPts)
        }
    }
}
