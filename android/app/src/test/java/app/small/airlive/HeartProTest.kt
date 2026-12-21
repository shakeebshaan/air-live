package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

/** 4.2b: the numbers the pro heart graph styles show, on made-up days (no real readings). */
class HeartProTest {
    private val zone = ZoneId.of("UTC")
    private val zones = Zones(35, 58)
    private val z2 = zones.bounds[1]
    private val today = LocalDate.of(2026, 3, 10) // a Tuesday
    private fun start(d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    /** Minutes from (count, bpm) runs; 0 = no reading. */
    private fun runs(vararg r: Pair<Int, Int>): IntArray = r.flatMap { (n, b) -> List(n) { b } }.toIntArray()

    private fun day(d: LocalDate, bpm: IntArray, upTo: Int = 1440): HeartDay {
        val b = IntArray(1440).also { bpm.copyInto(it, 0, 0, minOf(1440, bpm.size)) }
        return HeartDay(d, start(d), b, b.copyOf(), b.copyOf(), ByteArray(1440) { if (b[it] > 0) HrSrc.SYNCED.ordinal.toByte() else 0 }, null, upTo, emptyList())
    }

    private fun view(days: Map<LocalDate, HeartDay>, nowMin: Int, pick: HrPick = HrPick(), rest: Pair<Int, LocalDate>? = null): HrView =
        HrLoad.view(pick, start(today) + nowMin * 60_000L, zone, zones, { days[it] }, rest)

    // ------------------------------------------------------------------ counters

    @Test fun zone2MinutesStreaksAndTheConfirmedHigh() {
        val m = runs(600 to 70, 20 to (z2 + 6), 80 to 80, 16 to (z2 + 2))
        val v = view(mapOf(today to day(today, m, upTo = 716)), nowMin = 716)
        val st = HrPro.stats(v, zones, reachesNow = true, best = null, wholeDay = true, zone = zone)
        assertEquals(36, st.z2)
        assertEquals(20, st.longest)
        assertEquals(16, st.streak)
        assertEquals(z2 + 6, st.high)
        assertEquals(start(today) + 600 * 60_000L, st.highAt) // the first minute at the top
        assertTrue(st.highConfirmed)
        assertTrue(st.events.any { it.kind == ProKind.HIGH && it.label == "Highest minute" })
        // zone 2+ minutes per 6 hours: all 36 fall in 06-12
        assertEquals(listOf(0, 36, 0, 0), st.sectors!!.toList())
    }

    @Test fun theHighIsNotConfirmedWhileItIsTheNewestMinute() {
        val m = runs(700 to 80, 1 to 150)
        val v = view(mapOf(today to day(today, m, upTo = 701)), nowMin = 701)
        val st = HrPro.stats(v, zones, true, null, true, zone)
        assertEquals(150, st.high)
        assertFalse(st.highConfirmed)
        assertTrue(st.events.none { it.kind == ProKind.HIGH })
        // a past day's high always counts
        val past = HrPro.stats(v, zones, reachesNow = false, best = null, wholeDay = true, zone = zone)
        assertTrue(past.highConfirmed)
    }

    @Test fun theCurrentStreakStopsWhenTheNewestReadingIsOld() {
        val m = runs(600 to 70, 16 to (z2 + 2))
        val v = view(mapOf(today to day(today, m, upTo = 616)), nowMin = 640)
        assertEquals(0, HrPro.stats(v, zones, true, null, true, zone).streak)
        // and a range that does not reach now has none at all
        assertNull(HrPro.stats(v, zones, false, null, true, zone).streak)
    }

    @Test fun withoutZonesThereAreNoZoneCounters() {
        val m = runs(600 to 70, 16 to 150)
        val v = HrLoad.view(HrPick(), start(today) + 700 * 60_000L, zone, null, { if (it == today) day(today, m, 616) else null }, null)
        val st = HrPro.stats(v, null, true, null, true, zone)
        assertNull(st.z2); assertNull(st.streak); assertNull(st.longest); assertNull(st.sectors)
        assertEquals(150, st.high)
    }

    // ------------------------------------------------------------------ zone entries

    @Test fun anEntryNeedsTwoMinutesInZoneAfterThreeBelow() {
        val hi = z2 + 10
        val m = runs(
            10 to 100, 1 to hi, 1 to 100,          // a 1-minute blip: no entry
            5 to 100, 3 to hi,                      // 5 below, 3 in: an entry at minute 17
            2 to 100, 3 to hi,                      // only 2 below: no new entry
            4 to 100, 2 to hi, 30 to 90,            // 4 below, 2 in: an entry at minute 29
        )
        val v = view(mapOf(today to day(today, m, upTo = m.size)), nowMin = m.size)
        val e = HrPro.entries(v.min, zones)
        assertEquals(listOf(17, 29), e.map { ((it.atMs - start(today)) / 60_000L).toInt() })
        assertEquals(zones.zoneOf(hi), e.first().zone)
        assertEquals("Entered zone ${zones.zoneOf(hi)} · ${ZONE_WORDS[zones.zoneOf(hi)]}", e.first().label)
    }

    @Test fun aGapCountsAsBelowZone2() {
        val m = runs(3 to (z2 + 1), 3 to 0, 3 to (z2 + 1), 50 to 80)
        val d = day(today, m, upTo = m.size)
        val v = view(mapOf(today to d), nowMin = m.size)
        assertEquals(listOf(0, 6), HrPro.entries(v.min, zones).map { ((it.atMs - start(today)) / 60_000L).toInt() })
    }

    // ------------------------------------------------------------------ personal best (30 days)

    @Test fun theLowestMinuteInThirtyDaysNeedsSevenDaysWithReadings() {
        val days = (0 until 8).associate { k ->
            val d = today.minusDays(k.toLong())
            d to day(d, runs(240 to 60 + k, 1 to 52 + k, 400 to 70))
        }
        val b = HrPro.best30(today, days::get)!!
        assertEquals(52, b.bpm)
        assertEquals(start(today) + 240 * 60_000L, b.atMs)
        assertEquals(8, b.days)
        val six = days.filterKeys { it.isAfter(today.minusDays(6)) }
        assertNull(HrPro.best30(today, six::get))
    }

    @Test fun todaysLowIsAPersonalBestOnlyWhenNothingInThirtyDaysWasLower() {
        val days = (0 until 8).associate { k -> val d = today.minusDays(k.toLong()); d to day(d, runs(240 to 62, 1 to 55 - (if (k == 3) 4 else 0), 400 to 70)) }
        val v = view(mapOf(today to days[today]!!), nowMin = 700)
        val best = HrPro.best30(today, days::get)
        val st = HrPro.stats(v, zones, true, best, true, zone)
        assertTrue(st.events.none { it.kind == ProKind.BEST })
        assertEquals("Low", st.events.first { it.kind == ProKind.LOW }.label)
        val days2 = days + (today.minusDays(3) to day(today.minusDays(3), runs(240 to 62, 1 to 58, 400 to 70)))
        val st2 = HrPro.stats(v, zones, true, HrPro.best30(today, days2::get), true, zone)
        assertEquals("Lowest minute (30 days)", st2.events.single { it.kind == ProKind.BEST }.label)
    }

    // ------------------------------------------------------------------ your usual day

    @Test fun theUsualTuesdayIsTheMedianOfTheLastFour() {
        // four Tuesdays: 70 / 72 / 74 / 90 all day, 30 / 40 / 50 / 60 minutes at zone 2+ from 06:00
        val vals = listOf(70, 72, 74, 90)
        val zm = listOf(30, 40, 50, 60)
        val days = (1..4).associate { k ->
            val d = today.minusWeeks(k.toLong())
            d to day(d, runs(360 to vals[k - 1], zm[k - 1] to (z2 + 4), 1080 - zm[k - 1] to vals[k - 1]))
        }
        val u = HrPro.usual(today, days::get, zones, byMin = 1440, weekday = true)!!
        assertEquals(DayOfWeek.TUESDAY, u.weekday)
        assertEquals("usual Tuesday", u.name)
        assertEquals(4, u.days)
        // 5-minute median at 03:00: 20 readings (5 each of 70, 72, 74, 90): the middle two are 72 and 74
        assertEquals(73f, u.ghost!![36], 0.01f)
        assertEquals(45, u.z2ByNow)  // median of 30, 40, 50, 60
        assertEquals(listOf(0, 45, 0, 0), u.sectors!!.toList())
        // half-hour quartiles at 03:00
        assertEquals(71.5f, u.lo[6], 0.01f)
        assertEquals(78f, u.hi[6], 0.01f)
        // "by now" counts only up to the same time of day
        val at0630 = HrPro.usual(today, days::get, zones, byMin = 390, weekday = true)!!
        assertEquals(30, at0630.z2ByNow)
    }

    @Test fun fewerThanFourTuesdaysFallsBackToTheLastSevenDaysWithoutAGhost() {
        val days = (1..7).associate { k -> val d = today.minusDays(k.toLong()); d to day(d, runs(1440 to 70 + k)) }
        val u = HrPro.usual(today, days::get, zones, 1440, weekday = true)!!
        assertNull(u.weekday)
        assertNull(u.ghost)
        assertNull(u.z2ByNow)
        assertEquals("usual day", u.name)
        assertEquals(7, u.days)
        // under 3 days with 6 hours of readings: no usual at all (never invented)
        val thin = (1..7).associate { k -> val d = today.minusDays(k.toLong()); d to day(d, runs(if (k <= 2) 1440 to 70 else 300 to 70)) }
        assertNull(HrPro.usual(today, thin::get, zones, 1440, weekday = true))
    }

    @Test fun aDayWithUnderSixHoursIsNotPartOfTheUsual() {
        val days = (1..4).associate { k -> val d = today.minusWeeks(k.toLong()); d to day(d, runs(if (k == 4) 359 to 70 else 400 to 70)) }
        val u = HrPro.usual(today, days::get, zones, 1440, weekday = true)
        assertNull(u?.weekday)
    }

    // ------------------------------------------------------------------ resting, maths, snap, words

    /** Round 5 P-30: the Resting pill reads the one usual range HEART and Readiness show (YourUsual), not ±3 of a median. */
    @Test fun restingIsMarkedAgainstTheMedianOfTheLastThirtyDays() {
        val vals = listOf(54, 55, 55, 56, 56, 56, 57, 57, 58, 58)
        val rests = vals.indices.associate { today.minusDays(it + 1L) to vals[it] }
        val n = YourUsual.ofValues(vals.map { it.toDouble() })!!
        val lo = YourUsual.shown(n.lo, 1.0).toInt()
        val hi = YourUsual.shown(n.hi, 1.0).toInt()
        val m = HrPro.restMark(56, rests, today)!!
        assertEquals(RestMark.USUAL, m.mark)
        assertEquals(lo, m.lo)
        assertEquals(hi, m.hi)
        assertEquals(RestMark.USUAL, HrPro.restMark(hi, rests, today)!!.mark)
        assertEquals(RestMark.ABOVE, HrPro.restMark(hi + 1, rests, today)!!.mark) // ±3 of the median would have called it usual
        assertEquals(RestMark.BELOW, HrPro.restMark(lo - 1, rests, today)!!.mark)
        assertEquals(Math.round(n.med).toInt(), m.median)
        assertNull(HrPro.restMark(56, rests.entries.take(6).associate { it.key to it.value }, today))
        // days after the one shown and older than 30 days are not counted
        val odd = rests + (today.plusDays(1) to 90) + (today.minusDays(40) to 90)
        assertEquals(10, HrPro.restMark(56, odd, today)!!.days)
    }

    @Test fun quantilesAndMedians() {
        val a = intArrayOf(1, 2, 3, 4)
        assertEquals(1.75f, HrPro.pct(a, 4, 0.25), 1e-4f)
        assertEquals(2.5f, HrPro.pct(a, 4, 0.5), 1e-4f)
        assertEquals(4f, HrPro.pct(a, 4, 1.0), 1e-4f)
        assertTrue(HrPro.pct(a, 0, 0.5).isNaN())
        assertEquals(45, HrPro.median(listOf(60, 30, 50, 40)))
        assertEquals(40, HrPro.median(listOf(60, 30, 40)))
        assertEquals(0, HrPro.median(emptyList()))
    }

    @Test fun theScrubSnapsToTheNearestEventWithinNinePixels() {
        val ev = listOf(
            ProEvent(1_000_000L, ProKind.ENTRY, 130, 2, "Entered zone 2 · Easy"),
            ProEvent(2_000_000L, ProKind.HIGH, 146, label = "Day high"),
        )
        // 10 000 ms per pixel: 9 px = 90 000 ms
        assertEquals(ProKind.HIGH, HrPro.snap(ev, 2_080_000.0, 10_000.0, 9f)?.kind)
        assertNull(HrPro.snap(ev, 2_100_000.0, 10_000.0, 9f))
        assertEquals(ProKind.ENTRY, HrPro.snap(ev, 1_040_000.0, 10_000.0, 9f)?.kind)
        assertNull(HrPro.snap(emptyList(), 0.0, 1.0, 9f))
    }

    @Test fun deltasUseARealMinusAndNoPlusOnZero() {
        assertEquals("+4 min", HrPro.delta(4))
        assertEquals("−30 min", HrPro.delta(-30))
        assertEquals("0 min", HrPro.delta(0))
    }

    @Test fun everyWhyLineIsOneLineWithoutGameWords() {
        val lines = listOf(ProWhy.z2(zones), ProWhy.z2(null), ProWhy.STREAK, ProWhy.LONGEST, ProWhy.HIGH, ProWhy.LOW, ProWhy.best(null),
            ProWhy.best(ProBest(49, 0L, 30)), ProWhy.usual(null), ProWhy.rest(null), ProWhy.rest(ProRest(RestMark.USUAL, 56, 20))) +
            ProKind.entries.map { ProWhy.event(ProEvent(0L, it, 1, 2, "x"), zones) }
        val never = Regex("(?i)\\b(score|combo|level|world|boss|xp|coins?)\\b|!")
        lines.forEach { l -> assertFalse(l, l.contains('\n')); assertFalse(l, never.containsMatchIn(l)) }
        HeartStyle.entries.forEach { assertFalse(it.line, never.containsMatchIn(it.line + " " + it.label)) }
    }

    // ------------------------------------------------------------------ several days, the whole extra

    @Test fun overlayDaysGetTheirZone2MinutesAndTheExtraHoldsTogether() {
        val days = (0 until 5).associate { k -> val d = today.minusDays(k.toLong()); d to day(d, runs(600 to 70, (10 + k) to (z2 + 3), 830 - k to 75), upTo = if (k == 0) 700 else 1440) }
        val v = view(days, nowMin = 700, pick = HrPick(HrRange.D5))
        val x = HrPro.extra(v, zones, zone, days::get, emptyMap())
        assertEquals(listOf(14, 13, 12, 11, 10), x.dayZ2.map { it.second })
        assertTrue(x.reachesNow)
        assertNull(x.stats.sectors) // several days: no 6-hour sectors
        assertTrue(x.stats.events.none { it.kind == ProKind.ENTRY }) // entries only on a day or less
        assertEquals("High", x.stats.events.first { it.kind == ProKind.HIGH }.label)
        // a past day does not reach now and has its sectors
        val past = view(days, nowMin = 700, pick = HrPick(HrRange.DAY, back = 2))
        val px = HrPro.extra(past, zones, zone, days::get, emptyMap())
        assertFalse(px.reachesNow)
        assertNotNull(px.stats.sectors)
        assertNull(px.stats.streak)
    }

    @Test fun readDaysSaysEachDaysNumbers() {
        val days = (0 until 3).associate { k -> val d = today.minusDays(k.toLong()); d to day(d, runs(600 to 60 + k, 20 to (z2 + 1), 820 to 70)) }
        val v = view(days, nowMin = 1439, pick = HrPick(HrRange.D3))
        assertEquals("Today: lowest 60, highest ${z2 + 1}, average ${((600 * 60 + 20 * (z2 + 1) + 820 * 70) / 1440.0).let { Math.round(it) }} bpm, 20 minutes in zone 2 and up." /* round 6 C-150: one name */,
            proDayWords(v, 2, zone, zones, today))
        assertTrue(proDayWords(v, 0, zone, zones, today).startsWith(Fmt.date(today.minusDays(2), today) + ": lowest 62"))
        assertEquals("Today: lowest 60, highest ${z2 + 1}, average ${((600 * 60 + 20 * (z2 + 1) + 820 * 70) / 1440.0).let { Math.round(it) }} bpm.",
            proDayWords(v, 2, zone, null, today))
    }

    // ------------------------------------------------------------------ the setting

    @Test fun theStyleIsStoredAndBroadcastIsTheDefault() {
        val st = AppSettings(heartStyle = HeartStyle.STUDIO)
        assertEquals(HeartStyle.STUDIO, AppSettings.parse(st.line()).heartStyle)
        assertEquals(HeartStyle.BROADCAST, AppSettings().heartStyle)
        assertEquals(HeartStyle.BROADCAST, AppSettings.parse("SYSTEM,0,0,1").heartStyle) // a line from 4.2
        assertEquals(HeartStyle.BROADCAST, AppSettings.parse(AppSettings().line().replace("BROADCAST", "NOPE")).heartStyle)
        assertEquals(HeartStyle.CLEAR, AppSettings().with(SettingCmd.SetHeartStyle(HeartStyle.CLEAR)).heartStyle)
        // the other settings survive the new field
        val all = AppSettings(rolling = true, moments = true, heartStyle = HeartStyle.FLIGHT)
        assertEquals(all, AppSettings.parse(all.line()))
    }

    @Test fun theChipCyclesThroughAllFiveStyles() {
        var s = HeartStyle.DEFAULT
        val seen = LinkedHashSet<HeartStyle>()
        repeat(5) { seen += s; s = s.next() }
        assertEquals(HeartStyle.entries.toSet(), seen)
        assertEquals(HeartStyle.DEFAULT, s)
        assertFalse(HeartStyle.CLEAR.pro)
        assertTrue(HeartStyle.entries.filter { it.pro }.size == 4)
    }
}
