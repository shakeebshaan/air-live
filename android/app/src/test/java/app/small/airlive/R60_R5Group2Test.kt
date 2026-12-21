package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/*
 * 6.0 critic round 5, group 2 (the same quantity, two values): one test per fix, on the helper every page now reads.
 */
class R60_R5Group2Test {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 6)
    private fun at(d: LocalDate, h: Int, m: Int = 0): Instant = d.atTime(h, m).toInstant(zone)

    /** C-105: a kept nap that lies inside the night (the night's second part since 6.0 joins a split night) never comes back. */
    @Test fun c105NapsInsideTheNightAreDropped() {
        val night = Sleep(at(today.minusDays(1), 23), at(today, 7), 420)
        val inside = Sleep(at(today, 3), at(today, 5), 110)
        val after = Sleep(at(today, 14), at(today, 14, 40), 35)
        val old = DayRec(today, naps = listOf(inside, after))
        // a newer read with the night and no naps: its own naps (none), never the older line's "nap" inside the night
        assertEquals(emptyList<Sleep>(), DayRec(today, night = night).over(old).naps)
        // a newer read without a night: the older line's naps, the one inside the night dropped
        val kept = DayRec(today).over(old.copy(night = night)).naps
        assertEquals(listOf(after), kept)
    }

    /** C-106: the widget's background band read never lowers the same day's merged total the app stored. */
    @Test fun c106WidgetKeepsTheMergedTotal() {
        val was = DayClock.endMin
        DayClock.endMin = 0
        try { c106() } finally { DayClock.endMin = was }
    }

    private fun c106() {
        val now = at(today, 18).toEpochMilli()
        val stored = LiveSnap(at = now - 3_600_000L, steps = 9_500, stepsAt = now - 3_600_000L)
        assertEquals(9_500L, stored.withBandSteps(8_800, now, zone).steps)
        assertEquals(10_100L, stored.withBandSteps(10_100, now, zone).steps)
        // yesterday's total never carries into today
        val old = LiveSnap(at = now - 86_400_000L, steps = 12_000, stepsAt = now - 86_400_000L)
        assertEquals(800L, old.withBandSteps(800, now, zone).steps)
    }

    /** C-107: before last night syncs, WEEK's sleep ends on the newest kept night (SLEEP's 7 nights), not on today. */
    @Test fun c107SleepWeekEndsOnTheNewestNight() {
        val night = { d: LocalDate, min: Int -> Sleep(at(d.minusDays(1), 23), at(d.minusDays(1), 23).plusSeconds(min * 60L), min) }
        val year = (1L..14L).map { k -> today.minusDays(k).let { d -> DayRec(d, night = night(d, if (k <= 7) 420 else 400)) } } + DayRec(today, steps = 5_000)
        val by = year.associateBy { it.date }
        assertEquals(today.minusDays(1), RlWeekVs.nightRef(by, today))
        val v = RlWeekVs.ofKey("sleep", today, true, by) { d -> by[d]?.night?.asleep?.let { it / 60.0 } }!!
        assertEquals(7, v.n) // seven nights, not six
        assertEquals(7.0, v.week, 1e-9)
        assertEquals(400 / 60.0, v.prev!!, 1e-9)
        // steps keep their own window (the open day stands apart)
        assertEquals(today, RlWeekVs.nightRef(by + (today to DayRec(today, night = night(today, 400))), today))
    }

    /** C-109 / P-76: the change is worked out from the values as shown, so "7h 0m against 7h 0m" never reads "+0m" or a sign. */
    @Test fun c109ChangeFromTheShownValues() {
        val def = Metrics.byKey.getValue("sleep")
        val r = RlTrend.Row(def, today, emptyList(), 7.004, 7, 6.996, null)
        assertEquals(0.0, r.delta!!, 1e-9)
        val rest = Metrics.byKey.getValue("rest")
        val rr = RlTrend.Row(rest, today, emptyList(), 56.4, 7, 55.6, null)
        assertEquals(RlWeekVs.shown(rest, 56.4) - RlWeekVs.shown(rest, 55.6), rr.delta!!, 1e-9)
    }

    /** P-75: the Steps line: point k = steps by (day start + k) o'clock; a 07:10 walk rises after the 07:00 point; the end is the hero. */
    @Test fun p75StepsLinePointsAreHourEnds() {
        // cum[h] = by (h + 1) o'clock: 1,000 steps in 07:10 to 07:20 -> cum[7] (by 08:00) holds them, cum[6] (by 07:00) not
        val cum = List(24) { h -> if (h >= 7) 1_000 else 0 }.take(12) // a day read up to 12:00
        val pts = StepsNow.line(cum, 4, 1_300) // a 04:00 day start
        assertEquals(25, pts.size)
        assertEquals(0.0, pts[0]!!, 0.0) // 04:00
        assertEquals(0.0, pts[3]!!, 0.0) // 07:00: the walk has not happened yet
        assertEquals(1_000.0, pts[4]!!, 0.0) // 08:00
        assertNull(pts[9]) // 13:00 not read yet
        assertEquals(1_300.0, pts[8]!!, 0.0) // 12:00, the newest point, raised to the hero (the phone's steps added)
        // a midnight day starts at 0
        assertEquals(0.0, StepsNow.line(cum, 0, null)[0]!!, 0.0)
    }

    /** P-74 / C-78: the drop is the one minute rule, with or without live seconds (they read about 7 bpm higher). */
    @Test fun p74OneDropRule() {
        val dayStart = at(today, 0).toEpochMilli()
        val bpm = IntArray(24 * 60).also { it[599] = 160; it[600] = 130; it[601] = 110 }
        val end = dayStart + 600 * 60_000L // the effort ends at 10:00: its last minute is 09:59
        val secs = ByteArray(24 * 3600) { 30 }
        val a = Recovery.at("Run", end - 1_800_000L, end, bpm, null, dayStart, end + 600_000L)
        val b = Recovery.at("Run", end - 1_800_000L, end, bpm, secs, dayStart, end + 600_000L)
        assertEquals(30, a.drop1)
        assertEquals(a.drop1, b.drop1)
        assertEquals(HeartFacts.drop2(160, 110), a.drop2)
        assertEquals(a.drop2, b.drop2)
        // like for like: every band session is "a workout"
        assertEquals("Workout", Recovery.kind("Evening run"))
        assertEquals("Zone 3+ effort", Recovery.kind("Zone 3+ effort"))
    }

    /** P-78: the gap card's burned today is Energy's (HcFresh's day total), its blocks scaled to it. */
    @Test fun p78GapBurnIsEnergysBurn() {
        val st = RedSample.full
        val z = sampleClock.zone
        val d = DayClock.today(sampleClock)
        // round 6 C-120: no guard that lets the check pass without checking: the sample's band total today, and a block
        // burn for today (the sample keeps none), so the scaling is always compared
        val band = HcFresh.day(st, d, z)?.totalKcal
        assertNotNull("the sample's band burn today", band); assertTrue(band!! > 0)
        val mine = PriceDayBurn(d, List(24) { h -> if (h < 19) 60.0 else 0.0 }, 1140, 1140)
        val t = PriceGapMath.todayBurn(st.copy(out = st.out.copy(price = st.out.price.copy(burns = listOf(mine)))), d, z)
        assertNotNull("Energy's burn today", t)
        assertEquals(band, t!!.total, 0.5)
        // a made-up day: blocks of 100 + 300, the band's 800 -> 200 + 600
        val burn = PriceDayBurn(d, listOf(100.0, 300.0), 400, 600)
        val s2 = st.copy(out = st.out.copy(price = st.out.price.copy(burns = listOf(burn))))
        val band2 = HcFresh.day(s2, d, z)?.totalKcal
        val t2 = PriceGapMath.todayBurn(s2, d, z)!!
        if (band2 != null && band2 > 0) assertEquals(band2, t2.total, 1e-6) else assertEquals(400.0, t2.total, 1e-6)
    }

    /** C-116: one busiest hour (the Patterns map's top), and one "N of M" for Your week story and the Your week card. */
    @Test fun c116OneBusiestHourAndOneWeekCount() {
        val med = List(7) { w -> List(24) { h -> if (w == 1 && h == 18) 2_400.0 else if (h in 8..20) 300.0 else if (h == 21) 40.0 else null } }
        val m = HourMap(HourNum.STEPS, med, List(7) { List(24) { 5 } }, 120, today.minusDays(130), today.minusDays(1))
        val (map, top) = Patterns.busiest(PatternsUi(ready = true, maps = listOf(m)))!!
        assertEquals(120, map.days)
        assertEquals(1, top.first)
        assertEquals(18, top.second)
        assertNull(Patterns.busiest(PatternsUi()))
        assertEquals(listOf(21), Patterns.quietHours(m)) // an hour with no cell is not known, never "quiet"
        // the week count: finished days at their own goal; today only once it reaches its goal
        val days = (0L..6L).map { today.minusDays(6 - it) }
        val goalOf = { d: LocalDate -> if (d == today.minusDays(2)) 8_000 else 10_000 }
        val by = mapOf(today.minusDays(6) to 10_500, today.minusDays(2) to 8_200, today.minusDays(1) to 9_900, today to 4_000)
        assertEquals(2 to 6, GoalDays.count(by, days, today, today, goalOf))
        assertEquals(3 to 7, GoalDays.count(by + (today to 10_000), days, today, today, goalOf))
        assertEquals(2 to 7, GoalDays.count(by, days, today, null, goalOf)) // a past day on view: every day counts
    }

    /** P-77 / C-115: the band's night carries the kept day line, so Last night's vitals are Readiness's. */
    @Test fun p77LastNightVitalsAreTheDayLines() {
        val st = RedSample.full
        val d = DayClock.today(sampleClock)
        val p = LastNight.pick(st.day, st.insight!!.year, d, sampleClock.zone)
        // round 6 C-120: the sample has last night and its day line, so this never passes without comparing
        val n = p.night
        assertNotNull("the sample's last night", n)
        val rec = st.insight!!.year.lastOrNull { it.date == n!!.date }
        assertNotNull("its day line", rec)
        assertNotNull(rec!!.hrv)
        assertEquals(rec.hrv, n!!.rec?.hrv)
        assertEquals(rec.breath, n.rec?.breath)
        assertEquals(rec.skin, n.rec?.skin)
        assertFalse(n.date.isAfter(d))
        assertNotNull(n.sleep)
        assertTrue(n.sleep.asleep > 0)
    }
}
