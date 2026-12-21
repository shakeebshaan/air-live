package app.small.airlive

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 5.2 row B3 (Insights): F10's phone factors (screen time, daylight before noon, rain, a hot day), W2's tagged days left out
 * of the F10 nights and the training load's usual week, and V2's ring on today's dot. Made-up values only.
 */
class InsightsB3Test {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 3, 20)
    private fun at(d: LocalDate, min: Int): Instant = d.atStartOfDay(zone).toInstant().plusSeconds(min * 60L)
    private fun night(d: LocalDate, deep: Int): Sleep {
        val s = at(d.minusDays(1), 23 * 60)
        return Sleep(s, s.plusSeconds(480 * 60L), 460, deep, 460 - deep - 100, 100, 20)
    }
    /** [n] days up to today, oldest first; the night of a day after a [good] day has 85 min deep sleep, else 60. */
    private fun days(n: Int, good: (LocalDate) -> Boolean): List<DayRec> = (n - 1 downTo 0).map { b ->
        val d = today.minusDays(b.toLong())
        DayRec(d, steps = 8000, night = night(d, if (good(d.minusDays(1))) 85 else 60))
    }

    // ------------------------------------------------------------ F10: the phone's day

    @Test fun lowScreenDaysGoWithMoreDeepSleep() {
        val ds = days(31) { it.dayOfMonth % 2 == 0 }
        // even days: 90 min of screen, odd days 300; the night after a 90-minute day has more deep sleep
        val screen = ds.associate { it.date to if (it.date.dayOfMonth % 2 == 0) 90 else 300 }
        val h = Insights.helps(ds, emptyMap(), emptyList(), today, zone, screen = screen)
        val l = h.links.single { it.outcome == "deep sleep" && it.factor.endsWith("of screen time") }
        assertTrue(l.factor, l.factor.startsWith("under "))
        assertEquals(85.0, l.yes, 1e-9)
        assertEquals(60.0, l.no, 1e-9)
        assertTrue(l.nYes >= 5 && l.nNo >= 5)
    }

    @Test fun aDayWithNoReadingIsUnknownNotNo() {
        val ds = days(31) { it.dayOfMonth % 2 == 0 }
        // only the even days have a screen reading: no day can be a "no", so nothing is tested
        val screen = ds.filter { it.date.dayOfMonth % 2 == 0 }.associate { it.date to 60 }
        val h = Insights.helps(ds, emptyMap(), emptyList(), today, zone, screen = screen)
        assertTrue(h.links.none { it.factor.endsWith("of screen time") })
        // no light, no weather: none of those factors is even tried
        val bare = Insights.phoneFactors(ds.map { it.date }, emptyMap(), emptyMap(), emptyMap())
        assertTrue(bare.isEmpty())
    }

    @Test fun daylightRule() {
        assertNull(Insights.daylightFactor(null))
        assertEquals(true, Insights.daylightFactor(DayLight(6, 5)))
        assertEquals(false, Insights.daylightFactor(DayLight(15, 4)))
        assertNull(Insights.daylightFactor(DayLight(14, 0))) // too few minutes sampled to say "no daylight"
    }

    @Test fun lightBeforeNoonByDay() {
        val d = today.minusDays(1)
        fun m(h: Int, mi: Int = 0) = at(d, h * 60 + mi).toEpochMilli() / 60_000L
        val lux = mapOf(m(7) to 1500f, m(7, 1) to 2000f, m(7, 2) to 30f, m(11, 59) to 1000f, m(12) to 5000f, m(19) to 3000f)
        val l = Insights.lightByDay(lux, zone)
        assertEquals(DayLight(4, 3), l[d]) // 12:00 and 19:00 are not before noon
        assertEquals(1, l.size)
    }

    @Test fun weatherByDay() {
        val d = today.minusDays(2)
        val rows = listOf(
            Wx(at(d, 8 * 60).toEpochMilli(), 24.0, null, null, null, 31.0, null),
            Wx(at(d, 14 * 60).toEpochMilli(), 30.0, null, null, null, 32.0, 0.4),
            Wx(at(d.plusDays(1), 9 * 60).toEpochMilli(), 22.0, null, null, null, null, 0.0),
            Wx(at(d.plusDays(1), 10 * 60).toEpochMilli(), 25.0, null, null, null, null, null),
        )
        val w = Insights.wxByDay(rows, zone)
        assertEquals(DayWx(32.0, true), w[d])
        assertEquals(DayWx(25.0, false), w[d.plusDays(1)]) // no forecast top: the warmest reading; rain read as 0
        assertEquals(DayWx(30.0, null), Insights.wxByDay(listOf(Wx(at(d, 60).toEpochMilli(), 30.0, null, null, null, null)), zone)[d])
    }

    @Test fun rainAndAHotDayAreFactors() {
        val ds = days(41) { it.dayOfMonth % 3 == 0 }
        val wx = ds.associate { it.date to DayWx(if (it.date.dayOfMonth % 3 == 0) 35.0 else 28.0, it.date.dayOfMonth % 3 == 0) }
        val names = Insights.phoneFactors(ds.map { it.date }, emptyMap(), emptyMap(), wx).map { it.first }
        assertEquals(listOf("a rainy day", "a day over 28 °C"), names)
        val h = Insights.helps(ds, emptyMap(), emptyList(), today, zone, wx = wx)
        assertNotNull(h.links.firstOrNull { it.factor == "a rainy day" && it.outcome == "deep sleep" && it.yes > it.no })
        assertNotNull(h.links.firstOrNull { it.factor == "a day over 28 °C" && it.outcome == "deep sleep" })
    }

    @Test fun daylightIsAFactor() {
        val ds = days(31) { it.dayOfMonth % 2 == 1 }
        val light = ds.associate { it.date to if (it.date.dayOfMonth % 2 == 1) DayLight(40, 12) else DayLight(40, 0) }
        val h = Insights.helps(ds, emptyMap(), emptyList(), today, zone, light = light)
        val l = h.links.single { it.factor == "daylight before noon" && it.outcome == "deep sleep" }
        assertEquals(85.0, l.yes, 1e-9)
        assertEquals(60.0, l.no, 1e-9)
    }

    // ------------------------------------------------------------ W2: tagged days left out

    @Test fun taggedNightsAreLeftOutOfWhatHelps() {
        val ds = days(31) { it.dayOfMonth % 2 == 0 }
        val screen = ds.associate { it.date to if (it.date.dayOfMonth % 2 == 0) 90 else 300 }
        val all = Insights.helps(ds, emptyMap(), emptyList(), today, zone, screen = screen)
        val sick = setOf(today.minusDays(10), today.minusDays(11))
        val h = Insights.helps(ds, emptyMap(), emptyList(), today, zone, skip = sick, screen = screen)
        // pairs (d, d+1) touching a tagged day: (-12,-11), (-11,-10), (-10,-9)
        assertEquals(3, h.tagged)
        assertEquals(all.nights - 3, h.nights)
        assertEquals(0, all.tagged)
        // a tagged today: only last night's pair goes; a tagged yesterday takes two (the night ending on it, the night after it)
        assertEquals(1, Insights.helps(ds, emptyMap(), emptyList(), today, zone, skip = setOf(today), screen = screen).tagged)
        assertEquals(2, Insights.helps(ds, emptyMap(), emptyList(), today, zone, skip = setOf(today.minusDays(1)), screen = screen).tagged)
    }

    @Test fun taggedNightsAreCountedOut() {
        val ds = days(31) { it.dayOfMonth % 2 == 0 }
        val screen = ds.associate { it.date to if (it.date.dayOfMonth % 2 == 0) 90 else 300 }
        fun link(skip: Set<LocalDate>) = Insights.helps(ds, emptyMap(), emptyList(), today, zone, skip = skip, screen = screen)
            .links.single { it.outcome == "deep sleep" && it.factor.endsWith("of screen time") }
        val all = link(emptySet())
        val some = link(setOf(today.minusDays(10), today.minusDays(11)))
        assertEquals(all.nYes + all.nNo - 3, some.nYes + some.nNo)
    }

    private val z = Zones(35, 60) // zone 3 starts at 148 bpm
    private fun mins(d: LocalDate, hrAt: (Int) -> Int) = Minutes(d, IntArray(1440) { hrAt(it) }, IntArray(1440))
    /** 35 days: 60 minutes at zone 3 a day in the last 7, 30 before (load 180 and 90 a day). */
    private fun loadDays(): Map<LocalDate, Minutes> = (0..34).associate { b ->
        val d = today.minusDays(b.toLong())
        d to mins(d) { if (it < (if (b < 7) 60 else 30)) 150 else 70 }
    }

    @Test fun trainingLoadUsualWeekLeavesTaggedDaysOut() {
        val plain = Insights.trainingLoad(loadDays(), today, z)!!
        assertEquals(788, plain.chronic) // (7 x 180 + 21 x 90) / 4
        assertEquals(0, plain.tagged)
        // a sick week inside the 28 days, all 90-load days: the usual week is the other 21 days' average day x 7
        val sick = (10L..16L).map { today.minusDays(it) }.toSet()
        val t = Insights.trainingLoad(loadDays(), today, z, sick)!!
        assertEquals(840, t.chronic) // (7 x 180 + 14 x 90) x 7 / 21
        assertEquals(7, t.tagged)
        assertEquals(plain.acute, t.acute) // the last 7 days keep every day
        assertEquals(plain.weeks, t.weeks)
        assertEquals(1260.0 / 840, t.ratio!!, 1e-9)
        // a tagged day outside the 28 does not count
        assertEquals(0, Insights.trainingLoad(loadDays(), today, z, setOf(today.minusDays(30)))!!.tagged)
        // under 14 untagged days before today: no card
        assertNull(Insights.trainingLoad(loadDays(), today, z, (1L..25L).map { today.minusDays(it) }.toSet()))
    }

    @Test fun computeCarriesTagsIntoHelpsAndLoad() {
        val ds = days(31) { it.dayOfMonth % 2 == 0 }
        val screen = ds.associate { it.date to if (it.date.dayOfMonth % 2 == 0) 90 else 300 }
        val tags = mapOf(today.minusDays(12) to "sick")
        val ins = Insights.compute(InsIn(ds, loadDays(), at(today, 20 * 60), zone, z, tags = tags, screen = screen))
        assertEquals(2, ins.helps!!.tagged)
        assertEquals(1, ins.load!!.tagged)
        assertTrue(ins.helps!!.links.any { it.factor.endsWith("of screen time") })
    }

    // ------------------------------------------------------------ V2: today's dot

    private fun table(rows: Map<LocalDate, Map<String, Double>>, tags: Map<LocalDate, String> = emptyMap()) = DayTable(today, rows, tags)
    private fun rows(n: Int, f: (Int) -> Map<String, Double>) = (0 until n).associate { today.minusDays(it.toLong()) to f(it) }

    @Test fun ringIsTodayWhenTodayHasBothNumbers() {
        val t = table(rows(25) { mapOf("rest" to 55.0 + it % 4, "hrv" to 40.0 + it % 7) })
        val pts = Reading.pairs(t, "rest", "hrv", 0)
        val r = Reading.ring(t, "rest", "hrv", 0, pts)!!
        assertTrue(r.today)
        assertEquals(today, r.date)
        assertNull(r.why)
        // the next day: yesterday's resting heart rate against today's HRV is today's dot
        val r1 = Reading.ring(t, "rest", "hrv", 1, Reading.pairs(t, "rest", "hrv", 1))!!
        assertTrue(r1.today)
        assertEquals(today.minusDays(1), r1.date)
    }

    @Test fun ringFallsBackToTheNewestPairAndSaysWhy() {
        // today keeps only its morning numbers: no steps today
        val t = table(rows(25) { k -> if (k == 0) mapOf("deep" to 70.0) else mapOf("steps" to 6000.0 + k * 10, "deep" to 70.0 + k % 5) })
        val r = Reading.ring(t, "steps", "deep", 0, Reading.pairs(t, "steps", "deep", 0))!!
        assertFalse(r.today)
        assertEquals(today.minusDays(1), r.date)
        assertEquals("steps not complete until today ends", r.why)
        // at the next day, yesterday's steps and today's deep sleep make today's dot
        assertTrue(Reading.ring(t, "steps", "deep", 1, Reading.pairs(t, "steps", "deep", 1))!!.today)
        // a number missing today, one that is not partial
        val t2 = table(rows(25) { k -> if (k == 0) mapOf("rest" to 55.0) else mapOf("rest" to 55.0, "hrv" to 40.0 + k % 6) })
        assertEquals("no HRV today yet", Reading.ring(t2, "rest", "hrv", 0, Reading.pairs(t2, "rest", "hrv", 0))!!.why)
        // a tagged today
        val t3 = table(rows(25) { mapOf("rest" to 55.0 + it % 3, "hrv" to 40.0 + it % 6) }, mapOf(today to "sick"))
        assertEquals("today is tagged, so it is left out", Reading.ring(t3, "rest", "hrv", 0, Reading.pairs(t3, "rest", "hrv", 0))!!.why)
        // no pairs at all: no ring
        assertNull(Reading.ring(t3, "rest", "hrv", 0, emptyList()))
    }
}
