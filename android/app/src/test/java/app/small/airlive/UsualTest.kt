package app.small.airlive

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 4.6 fork I: N11 chance-link guard, O14 two-night rule, W2 day tags, W7 usual moved, "<1 %". Made-up values only. */
class UsualTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 3, 20)
    private val now: Instant = today.atTime(12, 0).toInstant(zone)
    private fun at(d: LocalDate, min: Int): Instant = d.atStartOfDay(zone).toInstant().plusSeconds(min * 60L)
    private fun night(d: LocalDate, asleep: Int = 460, deep: Int? = 80): Sleep {
        val s = at(d.minusDays(1), 23 * 60)
        return Sleep(s, s.plusSeconds((asleep + 20) * 60L), asleep, deep, deep?.let { asleep - it - 100 }, deep?.let { 100 }, 20)
    }
    /** [n] days up to today, oldest first; [f] gets how many days back and the date. */
    private fun days(n: Int, f: (Int, LocalDate) -> DayRec) = (n - 1 downTo 0).map { val d = today.minusDays(it.toLong()); f(it, d) }
    private fun base(back: Int, d: LocalDate) = DayRec(d, steps = 8000, rest = 60.0 + (back % 3 - 1), hrv = 40.0 + back % 5, night = night(d))
    private fun ins(ds: List<DayRec>, tags: Map<LocalDate, String> = emptyMap()) =
        Insights.compute(InsIn(ds, emptyMap(), now, zone, null, tags = tags))

    // ------------------------------------------------------------ N11

    @Test fun tDistributionMatchesKnownValues() {
        assertEquals(0.0734, Chance.tTwoSided(2.0, 10.0), 1e-3)
        assertEquals(0.0805, Chance.tTwoSided(2.0, 8.0), 1e-3)
        assertEquals(0.05, Chance.tTwoSided(2.228, 10.0), 1e-3)
        assertEquals(0.05, Chance.tTwoSided(1.96, 1e6), 1e-3)
        assertEquals(1.0, Chance.tTwoSided(0.0, 5.0), 1e-9)
        assertEquals(Chance.tTwoSided(2.0, 10.0), Chance.tTwoSided(-2.0, 10.0), 1e-12)
        assertEquals(0.5, Chance.ibeta(0.5, 3.0, 3.0), 1e-9)
        assertEquals(kotlin.math.ln(24.0), Chance.lnGamma(5.0), 1e-9)
    }

    @Test fun welchTest() {
        // means 3 and 5, both variances 2.5: t = -2, df = 8
        assertEquals(0.0805, Chance.welchP(listOf(1.0, 2.0, 3.0, 4.0, 5.0), listOf(3.0, 4.0, 5.0, 6.0, 7.0)), 1e-3)
        assertEquals(1.0, Chance.welchP(listOf(1.0, 2.0, 3.0), listOf(1.0, 2.0, 3.0)), 1e-9)
        assertEquals(0.0, Chance.welchP(List(6) { 80.0 }, List(6) { 60.0 }), 0.0)
        assertEquals(1.0, Chance.welchP(List(6) { 70.0 }, List(6) { 70.0 }), 0.0)
        assertEquals(1.0, Chance.welchP(listOf(1.0), listOf(2.0, 3.0)), 0.0)
    }

    @Test fun benjaminiHochbergStepsUp() {
        // ranks 1-3 pass (0.04 <= 3/4 x 0.1), 0.2 does not
        assertArrayEquals(booleanArrayOf(true, true, true, false), Chance.bh(listOf(0.01, 0.04, 0.03, 0.2), 0.1))
        // step-up: the largest rank that passes carries every smaller p with it
        assertArrayEquals(booleanArrayOf(true, true, true, true), Chance.bh(listOf(0.06, 0.07, 0.08, 0.09), 0.1))
        assertArrayEquals(booleanArrayOf(true, false), Chance.bh(listOf(0.02, 0.5), 0.1))
        assertArrayEquals(booleanArrayOf(false, false, false), Chance.bh(listOf(0.04, 0.5, 0.9), 0.1))
        assertEquals(0, Chance.bh(emptyList()).size)
    }

    @Test fun helpsShowsOnlyLinksThatPass() {
        // a real link: more steps, 20 more minutes of deep sleep the night after (with a little spread)
        val strong = days(31) { b, d -> DayRec(d, steps = if (b % 2 == 0) 12000 else 4000, night = night(d, deep = if ((b + 1) % 2 == 0) 80 + b % 3 else 60 + b % 3)) }
        val h = Insights.helps(strong, emptyMap(), emptyList(), today, zone)
        assertEquals(1, h.tested)
        assertEquals(1, h.links.size)
        assertTrue(h.links.single().p < 0.001)
        // luck only: deep sleep goes up and down with no tie to the steps
        val noise = days(31) { b, d -> DayRec(d, steps = if (b % 2 == 0) 12000 else 4000, night = night(d, deep = listOf(70, 64, 77, 61, 73, 66, 75, 60, 69, 78, 63)[b % 11])) }
        val n = Insights.helps(noise, emptyMap(), emptyList(), today, zone)
        assertEquals(1, n.tested)
        assertTrue(n.links.isEmpty())
        assertEquals("1 link tested, none passed the chance check yet", Chance.line(n))
        assertEquals("1 link tested, it passed the chance check", Chance.line(h))
        assertEquals("24 links tested, 3 passed the chance check", Chance.line(Helps(List(3) { h.links.single() }, 40, 24)))
        assertNull(Chance.line(Helps(emptyList(), 3, 0)))
        assertEquals("p < 0.001", Chance.pWords(0.0002))
        assertEquals("p = 0.034", Chance.pWords(0.0342))
    }

    // ------------------------------------------------------------ O14

    @Test fun oneOddNightStaysNormal() {
        val one = days(25) { b, d -> if (b == 0) DayRec(d, rest = 66.0, hrv = 34.0, night = night(d)) else base(b, d) }
        val i1 = ins(one)
        assertNull(i1.offDay)
        assertNotNull(i1.offFirst)
        assertEquals(today, i1.offFirst!!.date)
        assertNull(Insights.offDayConfirmed(one, today))
        assertNull(Insights.backNormal(one, today))
        // the second night in a row confirms it
        val two = days(25) { b, d -> if (b <= 1) DayRec(d, rest = 66.0, hrv = 34.0, night = night(d)) else base(b, d) }
        val i2 = ins(two)
        assertNotNull(i2.offDay)
        assertNull(i2.offFirst)
        assertEquals("EASY", i2.advice?.call ?: "EASY")
        assertEquals(today.minusDays(1), Insights.backNormal(two, today)!!.since)
    }

    @Test fun beforeTodaySyncsYesterdayIsTheNewestNight() {
        // today has no reading yet: yesterday and the day before decide
        val ds = days(25) { b, d -> when (b) { 0 -> DayRec(d, steps = 300); 1, 2 -> DayRec(d, rest = 66.0, hrv = 34.0); else -> base(b, d) } }
        val i = ins(ds)
        assertEquals(today.minusDays(1), i.offDay!!.date)
        val single = days(25) { b, d -> when (b) { 0 -> DayRec(d, steps = 300); 1 -> DayRec(d, rest = 66.0, hrv = 34.0); else -> base(b, d) } }
        assertNull(ins(single).offDay)
        assertEquals(today.minusDays(1), ins(single).offFirst!!.date)
    }

    // ------------------------------------------------------------ W2

    @Test fun tagFileRoundTrip() {
        val m = DayTags.parse("2026-03-18,sick\nbad line\n2026-03-10,travel\n2026-03-11,unknown\n2026-03-01, bandoff \n")
        assertEquals(mapOf(LocalDate.of(2026, 3, 1) to "bandoff", LocalDate.of(2026, 3, 10) to "travel", LocalDate.of(2026, 3, 18) to "sick"), m)
        assertEquals("2026-03-01,bandoff\n2026-03-10,travel\n2026-03-18,sick\n", DayTags.format(m))
        val m2 = DayTags.set(m, LocalDate.of(2026, 3, 10), null)
        assertEquals(2, m2.size)
        assertEquals("festival", DayTags.set(m2, today, DayTag.FESTIVAL)[today])
        assertEquals("Goal paused: sick day", DayTags.goalPause(LocalDate.of(2026, 3, 18), m))
        assertNull(DayTags.goalPause(today, m))
        assertEquals("1 travel, 1 band off", DayTags.countWords(listOf(LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 10)), m))
        assertNull(DayTags.countWords(listOf(today), m))
        assertEquals(" Frozen on 2 tagged days: they neither break nor extend it.", frozenWords(2))
        assertEquals("", frozenWords(0))
    }

    @Test fun taggedDaysLeaveTheUsual() {
        // 10 sick days with a high resting heart rate and low HRV would hide today's off-day signs in the usual
        val ds = days(22) { b, d ->
            when {
                b == 0 || b == 1 -> DayRec(d, rest = 67.0, hrv = 31.0, night = night(d))
                b in 2..11 -> DayRec(d, rest = 68.0, hrv = 30.0, night = night(d))
                else -> base(b, d)
            }
        }
        val sick = (2..11).associate { today.minusDays(it.toLong()) to "sick" }
        assertNull(Insights.offDay(ds, today))
        assertNotNull(Insights.offDay(ds, today, sick.keys))
        assertNull(ins(ds).offDay)
        assertNotNull(ins(ds, sick).offDay)
        assertEquals(Insights.baseNights(ds, today) - 10, Insights.baseNights(ds, today, sick.keys))
        assertTrue(ins(ds, sick).readiness!!.score < ins(ds).readiness!!.score)
        // the tagged days' own numbers still show
        assertEquals(68.0, ins(ds, sick).year.first { it.date == today.minusDays(5) }.rest!!, 0.0)
    }

    @Test fun historyUsualLeavesTaggedDaysOut() {
        val def = Metrics.byKey.getValue("rest")
        val vals = DoubleArray(31) { if (it in 10..19) 70.0 else 60.0 }
        val sd = SeriesData(def, today.minusDays(30), vals)
        val tagged = (10..19).map { sd.dateAt(it) }.toSet()
        val mixed = sd.usual(30, emptySet())!!
        val clean = sd.usual(30, tagged)!!
        assertEquals(70.0, mixed.second, 0.0)
        assertEquals(60.0, clean.first, 0.0)
        assertEquals(60.0, clean.second, 0.0)
    }

    @Test fun streaksFreezeOverTaggedDays() {
        val steps = listOf(9000, 9000, 1200, 9000, 9500) // 4 days ago .. today; 2 days ago sick
        val ds = days(5) { b, d -> DayRec(d, steps = steps[4 - b]) }
        val plain = Insights.records(ds, today, goal = 8000)!!
        assertEquals(2, plain.current)
        val sick = setOf(today.minusDays(2))
        val frozen = Insights.records(ds, today, sick, 8000)!!
        assertEquals(4, frozen.current)
        assertEquals(1, frozen.frozen)
        assertEquals(4, frozen.streak!!.third)
        // a tagged today neither ends nor adds to it: the run is frozen today
        val t = Insights.records(days(3) { b, d -> DayRec(d, steps = if (b == 0) 100 else 9000) }, today, setOf(today), 8000)!!
        assertEquals(2, t.current)
        assertEquals(1, t.frozen)
        // tagged days at the run's old end are not inside it
        assertEquals(0, Insights.records(days(4) { b, d -> DayRec(d, steps = if (b <= 1) 9000 else 100) }, today, setOf(today.minusDays(2)), 8000)!!.frozen)
    }

    @Test fun floorRunFreezesAndPauses() {
        fun fd(b: Int, met: Boolean?) = FloorDay(today.minusDays(b.toLong()), 5000, 0, null, met, emptyList())
        val ds = listOf(fd(4, true), fd(3, true), fd(2, false), fd(1, true), fd(0, true))
        assertEquals(2, Floor.run(ds, today, emptySet()))
        assertEquals(4, Floor.run(ds, today, setOf(today.minusDays(2))))
        val missed = listOf(fd(1, false), fd(0, null))
        assertTrue(Floor.leads(missed, today, emptySet()))
        assertFalse(Floor.leads(missed, today, setOf(today.minusDays(1))))
        assertFalse(Floor.leads(missed, today, setOf(today)))
    }

    // ------------------------------------------------------------ W7

    @Test fun usualMovedOverSixWeeks() {
        // 6 weeks ago resting 59-61, now 55-57
        val ds = days(75) { b, d -> DayRec(d, rest = if (b in 43..72) 60.0 + (b % 3 - 1) else if (b in 1..30) 56.0 + (b % 3 - 1) else null) }
        val by = ds.associateBy { it.date }
        val def = Metrics.byKey.getValue("rest")
        val c = UsualMoves.check(def, by, today, emptySet())
        assertTrue(c.moved)
        assertEquals(30, c.nowN)
        assertEquals(30, c.thenN)
        assertEquals("Your usual resting heart rate went from 59–61 to 55–57 bpm over 6 weeks", UsualMoves.line(def, c))
        // the same range both times: not moved
        val flat = days(75) { b, d -> DayRec(d, rest = 60.0 + (b % 3 - 1)) }.associateBy { it.date }
        assertFalse(UsualMoves.check(def, flat, today, emptySet()).moved)
        // thin: 13 days in the old window
        val thin = days(75) { b, d -> DayRec(d, rest = if (b in 43..55 || b in 1..30) 60.0 else null) }.associateBy { it.date }
        val ct = UsualMoves.check(def, thin, today, emptySet())
        assertTrue(ct.thin)
        assertFalse(ct.moved)
        assertEquals(13, ct.thenN)
        // tagged days are left out of both windows
        val tagged = (1..20).map { today.minusDays(it.toLong()) }.toSet()
        assertEquals(10, UsualMoves.check(def, by, today, tagged).nowN)
        assertTrue(UsualMoves.check(def, by, today, tagged).thin)
        // the list covers the keys that have a day series
        assertEquals(UsualMoves.KEYS.size, UsualMoves.all(ds, today, emptySet()).size)
    }

    @Test fun usualRangeWords() {
        assertEquals("7 h–7 h 30 m" to "", UsualMoves.range("sleep", Norm(7.2, 7.0, 7.5, 20)).let { it.first.replace(' ', ' ') to it.second })
        assertEquals("6,200–9,400" to "steps", UsualMoves.range("steps", Norm(8000.0, 6200.0, 9400.0, 20)))
        assertEquals("14.1–15.0" to "a minute", UsualMoves.range("breath", Norm(14.5, 14.1, 15.0, 20)))
        val rem = UsualMoves.Check("rem", Norm(90.0, 83.0, 97.0, 20), Norm(95.0, 90.0, 101.0, 20), 20, 20)
        assertEquals("Your usual REM sleep went from 90–101 to 83–97 min over 6 weeks", UsualMoves.line(Metrics.byKey.getValue("rem"), rem))
    }

    // ------------------------------------------------------------ "<1 %"

    @Test fun aShareAboveZeroNeverReadsZero() {
        val thin = Fmt.pct(1).substring(1, 2) // the thin space Fmt puts before %
        assertEquals("0$thin%", Fmt.share(0.0))
        assertEquals("<1$thin%", Fmt.share(0.3))
        assertEquals("1$thin%", Fmt.share(0.5))
        assertEquals("12$thin%", Fmt.share(12.4))
        // 23 minutes in 160 hours: 0.24 %
        assertEquals("<1$thin%", Share.pct(23.0, 160 * 60.0))
        assertEquals("0$thin%", Share.pct(0.0, 160 * 60.0))
        assertEquals("0$thin%", Share.pct(5.0, 0.0))
        assertEquals("less than 1 percent", Share.words(23.0, 160 * 60.0))
        assertEquals("25 percent", Share.words(40.0, 160.0))
    }
}
