package app.small.airlive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.cos

/** 3.1 Insights: the maths of each card, with made-up values only. */
class InsightsTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 3, 20) // a Friday
    private fun at(d: LocalDate, min: Int): Instant = d.atStartOfDay(zone).toInstant().plusSeconds(min * 60L)
    private fun night(d: LocalDate, asleep: Int = 460, bed: Int = 23 * 60, deep: Int? = 80): Sleep {
        val s = at(d.minusDays(1), bed)
        return Sleep(s, s.plusSeconds((asleep + 20) * 60L), asleep, deep, deep?.let { asleep - it - 100 }, deep?.let { 100 }, 20)
    }
    /** [n] days up to today, oldest first; [f] gets how many days back and the date. */
    private fun days(n: Int, f: (Int, LocalDate) -> DayRec) = (n - 1 downTo 0).map { val d = today.minusDays(it.toLong()); f(it, d) }
    private fun base(back: Int, d: LocalDate) = DayRec(d, steps = 8000, rest = 60.0 + (back % 3 - 1), hrv = 40.0 + back % 5, night = night(d))
    private fun mins(d: LocalDate, hr: (Int) -> Int = { 70 }, st: (Int) -> Int = { 0 }) = Minutes(d, IntArray(1440) { hr(it) }, IntArray(1440) { st(it) })

    @Test fun statsBasics() {
        val s = listOf(1.0, 2.0, 3.0, 4.0, 5.0)
        assertEquals(2.0, Stats.pctl(s, 0.25), 1e-9)
        assertEquals(3.0, Stats.median(s.shuffled())!!, 1e-9)
        assertNull(Stats.norm(s, 7))
        val n = Stats.norm(s, 5)!!
        assertEquals(3.0, n.med, 1e-9)
        assertTrue(n.inside(3.5) && !n.inside(4.5))
        assertEquals(2.0, Stats.slope(listOf(0.0, 1.0, 2.0, 3.0), listOf(1.0, 3.0, 5.0, 7.0))!!, 1e-9)
    }

    @Test fun cosinorFindsThePeak() {
        val pts = (0 until 5).flatMap { (0 until 24).map { h -> (h + 0.5) to (70 + 10 * cos(2 * PI * (h + 0.5 - 16.0) / 24)) } }
        val (m, amp, peak) = Stats.cosinor(pts)!!
        assertEquals(70.0, m, 0.01)
        assertEquals(10.0, amp, 0.01)
        assertEquals(16.0, peak, 0.01)
    }

    @Test fun readinessRisesAndFalls() {
        val good = days(21) { b, d -> if (b == 0) DayRec(d, rest = 56.0, hrv = 50.0, night = night(d, 480)) else base(b, d) }
        val r = Insights.readiness(good, today, 480)!!
        assertEquals(100, r.score)
        assertEquals("READY", r.label)
        assertEquals(listOf("HRV", "RESTING HR", "SLEEP"), r.parts.map { it.name })
        val bad = days(21) { b, d -> if (b == 0) DayRec(d, rest = 66.0, hrv = 34.0, night = night(d, 300)) else base(b, d) }
        val r2 = Insights.readiness(bad, today, 480)!!
        assertEquals(27, r2.score) // HRV 10 x 30 %, resting 10 x 25 %, sleep 63 x 25 %, over 80 % of weight
        assertEquals("TAKE IT EASY", r2.label)
        assertNull(Insights.readiness(days(5) { b, d -> base(b, d) }, today, 480))
        assertEquals(4, Insights.baseNights(days(5) { b, d -> base(b, d) }, today))
    }

    @Test fun offDayNeedsHeartUpAndHrvDown() {
        fun with(t: DayRec) = days(21) { b, d -> if (b == 0) t else base(b, d) }
        val o = Insights.offDay(with(DayRec(today, rest = 66.0, hrv = 34.0)), today)!!
        assertEquals(2, o.signs.size)
        assertEquals(3, Insights.offDay(with(DayRec(today, rest = 66.0, hrv = 34.0, skin = 0.7)), today)!!.signs.size)
        assertNull(Insights.offDay(with(DayRec(today, rest = 66.0, hrv = 42.0)), today))
    }

    @Test fun backToNormalCountsTheDays() {
        val ds = days(30) { b, d ->
            when (b) {
                3 -> DayRec(d, rest = 66.0, hrv = 34.0)
                2 -> DayRec(d, rest = 64.0, hrv = 36.0)
                else -> base(b, d)
            }
        }
        val bn = Insights.backNormal(ds, today)!!
        assertEquals(today.minusDays(3), bn.since)
        assertEquals(2, bn.days)
        assertTrue(bn.back)
    }

    @Test fun sleepScoreParts() {
        val n = night(today, 470, deep = 90)
        val bed = Insights.bedMin(n, zone)
        assertEquals(660, bed) // 23:00 = 11 h after noon
        val full = Insights.sleepScore(n, today, 470, listOf(bed, bed, bed), 0.2, zone)
        assertEquals(98, full.score) // all full but 20 min awake: 13 of 15
        assertEquals(listOf(40, 20, 13, 15, 10), full.parts.map { it.points })
        assertEquals(5, full.parts.size)
        val short = Insights.sleepScore(night(today, 300), today, 480, emptyList(), null, zone)
        assertTrue(short.score < 90)
        assertEquals(3, short.parts.size)
    }

    @Test fun debtAddsUpAndIsPaidBack() {
        val five = days(5) { _, d -> DayRec(d, night = night(d, 420)) }
        val d = Insights.debt(five, today, 480)!!
        assertEquals(300, d.owed)
        assertEquals(5, d.early)
        val paid = days(7) { b, d2 -> DayRec(d2, night = night(d2, if (b < 2) 600 else 420)) }
        assertEquals(60, Insights.debt(paid, today, 480)!!.owed)
    }

    @Test fun rhythmSeesTheWeekendShift() {
        val ds = days(14) { _, d ->
            val weekendNight = d.dayOfWeek == DayOfWeek.SATURDAY || d.dayOfWeek == DayOfWeek.SUNDAY
            val s = if (weekendNight) at(d, 30) else at(d.minusDays(1), 23 * 60)
            DayRec(d, night = Sleep(s, s.plusSeconds((if (weekendNight) 510 else 480) * 60L), 460))
        }
        val r = Insights.rhythm(ds, today, zone)!!
        assertTrue(r.shift!! > 60)
        assertEquals("an evening type", r.type)
        assertEquals("FAIRLY REGULAR", r.label)
    }

    @Test fun nightCurveFindsTheLow() {
        val m = mins(today, { if (it in 120 until 180) 45 else if (it < 480) 60 else 75 })
        val c = Insights.nightCurve(Sleep(at(today, 0), at(today, 480), 460), mapOf(today to m), zone, 75)!!
        assertEquals(45, c.low)
        assertTrue(c.frac in 0.25..0.38)
        assertTrue(c.lowAt.isAfter(at(today, 115)) && c.lowAt.isBefore(at(today, 185)))
    }

    @Test fun forecastAddsTheUsualRestOfTheDay() {
        val past = (1..10).associate { val d = today.minusDays(it.toLong()); d to mins(d, st = { m -> if (m / 60 == 18) 100 else 0 }) }
        val f = Insights.forecast(past, today, 3000, 12 * 60, 10_000)!!
        assertEquals(9000, f.projected)
        assertEquals(10, f.walkMin)
    }

    @Test fun raceAgainstYesterday() {
        val m = mapOf(today to mins(today, st = { 10 }), today.minusDays(1) to mins(today.minusDays(1), st = { 5 }))
        val r = Insights.race(m, today, 600)!!
        assertEquals(3000, r.ahead)
        assertEquals(60, r.today.size)
        assertEquals(144, r.yesterday.size)
    }

    private val z = Zones(35, 60) // zone 3 starts at 148 bpm

    private fun loadDays(): Map<LocalDate, Minutes> = (0..34).associate { b ->
        val d = today.minusDays(b.toLong())
        d to mins(d, { if (it < (if (b < 7) 60 else 30)) 150 else 70 })
    }

    @Test fun trainingLoadSeesABuild() {
        val ld = Insights.trainingLoad(loadDays(), today, z)!!
        assertEquals(1260, ld.acute)
        assertEquals(788, ld.chronic)
        assertEquals("BUILDING FAST", ld.label)
        assertNull(Insights.trainingLoad(loadDays(), today, null))
    }

    @Test fun strainAgainstTheUsualDay() {
        val st = Insights.strain(loadDays(), today, z, 1440)!!
        assertEquals(180, st.today)
        assertEquals(109, st.usualDay) // 6 days of 180 and 22 of 90, averaged
        assertNull(Insights.strain(loadDays().filterKeys { it >= today.minusDays(3) }, today, z, 1440)!!.usualDay)
    }

    @Test fun recordsAndStreaks() {
        val steps = listOf(5000, 9000, 9000, 9000, 3000, 8500, 8100, 8200, 8800, 9100)
        // 6.0 row 2: the streak counts days at the step goal (8,000 here)
        val r = Insights.records(days(10) { b, d -> DayRec(d, steps = steps[9 - b]) }, today, goal = 8000)!!
        assertEquals(9000, r.steps!!.second)
        assertEquals(today.minusDays(8), r.steps.first)
        assertEquals(5, r.streak!!.third)
        assertEquals(5, r.current)
    }

    @Test fun weeklyStoryPicksWhatSlipped() {
        // round 6 P-101: WEEK's own week (the 7 finished days to yesterday, Fri 13 to Thu 19 Mar), never the calendar
        // week; its nights are WEEK's 7 ending on the newest night kept (last night, b = 0), so b 0..6 are the short ones
        val ds = days(20) { b, d -> DayRec(d, steps = 8000, rest = 60.0, hrv = 40.0, night = night(d, if (b in 0..6) 400 else 460)) }
        val st = Insights.story(ds, today)!!
        assertEquals(LocalDate.of(2026, 3, 13), st.from)
        assertEquals(LocalDate.of(2026, 3, 19), st.to)
        assertEquals(DayOfWeek.THURSDAY, st.to.dayOfWeek)
        assertTrue(st.tip, st.tip.startsWith("Sleep fell 60 min"))
    }

    @Test fun walkEfficiencyByMonth() {
        val ds = (1..3).map { DayRec(LocalDate.of(2026, 1, it), walkSteps = 7000, walkBeats = 7000) } +
            (1..3).map { DayRec(LocalDate.of(2026, 2, it), walkSteps = 7700, walkBeats = 7000) }
        val w = Insights.walk(ds)!!
        assertEquals(2, w.months.size)
        assertEquals(10.0, w.change!!, 1e-6)
    }

    @Test fun wearFindsGaps() {
        val m = mins(today, { if (it in 300 until 340 || it in 500 until 505) 0 else 70 })
        val w = Insights.wear(mapOf(today to m), today, 600).single()
        assertEquals(listOf(300 until 340), w.gaps)
        assertEquals(600 - 45, w.minutes)
    }

    @Test fun activeMinutesFromHeartRateReserve() {
        val m = mins(today, { if (it < 20) 120 else if (it < 30) 150 else 70 })
        // 6.0 row 2 (C-64): the last 7 finished days; today's minutes stand apart
        assertNull(Insights.active(mapOf(today to m), today, z))
        val a = Insights.active(mapOf(today.minusDays(1) to m, today to m), today, z)!!
        assertEquals(20, a.moderate)
        assertEquals(10, a.vigorous)
        assertEquals(40, a.total)
    }

    @Test fun outliersFindTheSpike() {
        val pts = (0 until 20).map { DayPoint(today.minusDays(it.toLong()), 100.0 + it % 4) } + DayPoint(today.minusDays(25), 300.0)
        val o = Insights.outliers(pts).single()
        assertEquals(300.0, o.value, 0.0)
        assertTrue(o.pct > 150)
    }

    @Test fun whatHelpsNeedsFiveNightsEachSide() {
        val ds = days(21) { b, d -> DayRec(d, steps = if (b % 2 == 0) 12000 else 4000, night = night(d, deep = if ((b + 1) % 2 == 0) 80 else 60)) }
        val h = Insights.helps(ds, emptyMap(), emptyList(), today, zone)
        val l = h.links.single()
        assertTrue(l.factor.endsWith("steps"))
        assertEquals(80.0, l.yes, 1e-9)
        assertEquals(60.0, l.no, 1e-9)
        assertTrue(l.nYes >= 5 && l.nNo >= 5)
        assertTrue(Insights.helps(ds.takeLast(6), emptyMap(), emptyList(), today, zone).links.isEmpty())
    }

    @Test fun aBadNightCosts() {
        val ds = days(14) { b, d -> if (b % 2 == 0) DayRec(d, rest = 64.0, night = night(d, 360)) else DayRec(d, rest = 58.0, night = night(d, 480)) }
        val c = Insights.cost(ds, today, 480)!!
        assertEquals(64.0, c.rest!!.first, 1e-9)
        assertEquals(58.0, c.rest.second, 1e-9)
    }

    @Test fun recoveryTimeScales() {
        val w = Workout("run", null, Instant.parse("2026-03-20T07:00:00Z"), Instant.parse("2026-03-20T08:00:00Z"))
        val rt = Insights.recoverTime(listOf(WorkoutIns(w, null, null, 100)), SleepScore(50, emptyList(), today), List(5) { RecoveryResult(0, 160, 30, 45, false) }, Instant.parse("2026-03-20T18:00:00Z"))!!
        assertEquals(30 * 1.2 * 0.9, rt.hours, 1e-9)
        assertNull(Insights.recoverTime(listOf(WorkoutIns(w, null, null, 100)), null, emptyList(), Instant.parse("2026-03-25T18:00:00Z")))
    }

    @Test fun effortAdviceRules() {
        fun r(score: Int) = Readiness(score, Insights.label(score), emptyList(), today, 20)
        val steady = Load(listOf(1, 1, 1, 1, 1), 100, 100, 1.0, "STEADY", 30)
        assertEquals("PUSH", Insights.advice(r(80), steady, null, null, emptyMap(), today, null)!!.call)
        assertEquals("EASY", Insights.advice(r(45), steady, null, null, emptyMap(), today, null)!!.call)
        assertEquals("STEADY", Insights.advice(r(65), steady, null, null, emptyMap(), today, null)!!.call)
        assertEquals("EASY", Insights.advice(r(80), steady.copy(ratio = 1.7), null, null, emptyMap(), today, null)!!.call)
    }

    @Test fun hrvStatusAgainstTheRange() {
        val ds = days(60) { b, d -> DayRec(d, hrv = if (b < 7) 35.0 else 40.0 + b % 5) }
        val s = Insights.hrvStatus(ds, today)!!
        assertEquals("BELOW YOUR RANGE", s.label)
        assertEquals(35.0, s.avg7, 1e-9)
        assertEquals(7, s.nights)
    }

    @Test fun fitnessAgeAndDirection() {
        val ds = days(20) { b, d -> DayRec(d, vo2 = 40.6 + (19 - b) * 0.01, rest = 60.0) }
        val f = Insights.fitness(ds, today, 40)!!
        assertEquals(45, f.fitAge)
        assertTrue(f.vo2Per30!! > 0)
    }

    @Test fun weekGridFindsTheActiveHour() {
        val m = (1..14).associate { val d = today.minusDays(it.toLong()); d to mins(d, st = { x -> if (x / 60 == 18) 50 else 0 }) }
        val g = Insights.weekGrid(m, today)!!
        assertEquals(18, g.topHour)
        assertTrue(9 in g.dead)
        assertEquals(14, g.days)
    }

    @Test fun bodyClockPeakFromTheHours() {
        val m = (1..7).associate { val d = today.minusDays(it.toLong()); d to mins(d, { x -> (70 + 10 * cos(2 * PI * (x / 60.0 - 15.5) / 24)).toInt() }) }
        val c = Insights.bodyClock(m, today)!!
        assertEquals(15.5, c.peak, 0.3)
        assertEquals(3.5, c.low, 0.3)
    }

    @Test fun computeOnTheMadeUpHistory() {
        val i = Sample31.ins
        assertNotNull(i.readiness)
        assertNotNull(i.sleepScore)
        assertNotNull(i.load)
        assertNotNull(i.records)
        // round 6 P-101: the story reads WEEK's 7 finished days (never "this week so far"), so it ends yesterday
        assertFalse(i.story!!.fresh)
        assertEquals(i.today.minusDays(1), i.story!!.to)
        assertNotNull(i.race)
        assertNotNull(i.forecast)
        assertNotNull(i.clock)
        assertNotNull(i.week)
        assertNotNull(i.onThisDay!!.year)
        assertNotNull(i.backNormal)
        assertTrue(i.beatsSince!! > i.beatsToday!!)
        assertTrue(Kind.STEPS in i.outliers)
        assertTrue(i.helps!!.nights >= 30)
        // 4.6 O14: the sample's off-day signs are on one night only, so the flag waits ("night 1 of 2")
        assertNotNull(Sample31.offDay.ins!!.offFirst)
        assertNull(Sample31.firstWeek.ins!!.readiness)
    }
}
